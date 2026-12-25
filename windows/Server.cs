using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace WlanTouchpad;

/// <summary>Nimmt Verbindungen vom Handy an und gibt die Eingaben weiter.</summary>
internal sealed class Server : IDisposable
{
    private const int MaxPending = 8, MaxFailures = 5;
    private static readonly TimeSpan HandshakeTimeout = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan IdleTimeout = TimeSpan.FromSeconds(6);
    private static readonly TimeSpan BlockTime = TimeSpan.FromSeconds(60);

    private sealed class Session(TcpClient client, string ip, byte[] key)
    {
        public readonly byte[] Key = key;
        public readonly TcpClient Client = client;
        public readonly string Ip = ip;
        public readonly bool[] Held = new bool[3];
    }

    private readonly IInputSink _sink;
    private readonly CancellationTokenSource _stop = new();
    private readonly object _gate = new(); // schützt alle Felder darunter
    private readonly Dictionary<IPAddress, List<DateTime>> _failures = [];
    private byte[] _key;
    private Session? _active;
    private int _pending;

    private TcpListener? _tcp;
    private UdpClient? _udp;

    /// <summary>Statustext; wird auf Hintergrund-Threads ausgelöst.</summary>
    public event Action<string>? StatusChanged;

    public Server(IInputSink sink, string code)
    {
        _sink = sink;
        _key = Protocol.DeriveKey(code);
    }

    public void Start()
    {
        try
        {
            _tcp = new TcpListener(IPAddress.Any, Protocol.Port);
            _tcp.Server.ExclusiveAddressUse = true;
            _tcp.Start();
        }
        catch (SocketException)
        {
            StatusChanged?.Invoke($"Fehler: Port {Protocol.Port} ist belegt oder gesperrt");
            return;
        }
        _ = AcceptLoop(_tcp);

        try
        {
            _udp = new UdpClient(new IPEndPoint(IPAddress.Any, Protocol.Port));
            const int SioUdpConnReset = unchecked((int)0x9800000C);
            _udp.Client.IOControl(SioUdpConnReset, [0, 0, 0, 0], null);
            _ = DiscoveryLoop(_udp);
            StatusChanged?.Invoke("Warte auf Verbindung");
        }
        catch (SocketException)
        {
            StatusChanged?.Invoke("Warte auf Verbindung (automatische Suche nicht möglich, IP am Handy eingeben)");
        }
    }

    public void SetCode(string code)
    {
        byte[] key = Protocol.DeriveKey(code);
        lock (_gate)
        {
            _key = key;
            _failures.Clear();
            EndActive();
        }
        StatusChanged?.Invoke("Warte auf Verbindung");
    }

    private async Task AcceptLoop(TcpListener listener)
    {
        while (!_stop.IsCancellationRequested)
        {
            TcpClient client;
            try { client = await listener.AcceptTcpClientAsync(_stop.Token).ConfigureAwait(false); }
            catch (SocketException) { await Task.Delay(200).ConfigureAwait(false); continue; }
            catch (Exception ex) when (ex is OperationCanceledException or ObjectDisposedException or InvalidOperationException) { return; }
            _ = Task.Run(() => Handle(client));
        }
    }

    private async Task Handle(TcpClient client)
    {
        Session? session = null;
        using (client)
        {
            try
            {
                session = await Authenticate(client).ConfigureAwait(false);
                if (session != null) await ReadFrames(session).ConfigureAwait(false);
            }
            catch (Exception ex) when (ex is IOException or SocketException or OperationCanceledException
                or ObjectDisposedException or InvalidOperationException)
            {
                // Verbindung beendet oder Zeit abgelaufen.
            }
        }

        bool ended = false;
        lock (_gate)
        {
            if (session != null && _active == session) { EndActive(); ended = true; }
        }
        if (ended && !_stop.IsCancellationRequested) StatusChanged?.Invoke("Warte auf Verbindung");
    }

    private async Task<Session?> Authenticate(TcpClient client)
    {
        var ip = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
        byte[] key;
        lock (_gate)
        {
            if (_pending >= MaxPending || IsBlocked(ip)) return null;
            _pending++;
            key = _key;
        }

        try
        {
            client.NoDelay = true;
            var stream = client.GetStream();
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            timeout.CancelAfter(HandshakeTimeout);

            byte[] serverNonce = RandomNumberGenerator.GetBytes(Protocol.NonceSize);
            await stream.WriteAsync(serverNonce, timeout.Token).ConfigureAwait(false);

            byte[] hello = new byte[Protocol.HelloSize];
            await stream.ReadExactlyAsync(hello, timeout.Token).ConfigureAwait(false);
            byte[] clientNonce = hello[4..20];

            bool valid = hello.AsSpan(0, 4).SequenceEqual("WTP1"u8)
                && CryptographicOperations.FixedTimeEquals(Protocol.Mac(key, "client", serverNonce, clientNonce), hello.AsSpan(20));

            var session = new Session(client, ip.ToString(), Protocol.Mac(key, "session", serverNonce, clientNonce));
            lock (_gate)
            {
                // Parallele Versuche derselben Adresse dürfen die Sperre nicht umgehen.
                if (IsBlocked(ip)) return null;
                if (!valid)
                {
                    if (!_failures.TryGetValue(ip, out var list)) _failures[ip] = list = [];
                    list.Add(DateTime.UtcNow);
                }
            }
            if (!valid)
            {
                await stream.WriteAsync(new byte[] { 0 }, timeout.Token).ConfigureAwait(false);
                return null;
            }

            byte[] answer = [1, .. Protocol.Mac(key, "server", serverNonce, clientNonce)];
            await stream.WriteAsync(answer, timeout.Token).ConfigureAwait(false);

            lock (_gate)
            {
                // Code wurde während der Anmeldung geändert oder das Programm wird beendet.
                if (key != _key || _stop.IsCancellationRequested) return null;
                _failures.Remove(ip);
                EndActive();
                _active = session;
            }
            StatusChanged?.Invoke("Verbunden mit " + session.Ip);
            return session;
        }
        finally
        {
            lock (_gate) _pending--;
        }
    }

    private async Task ReadFrames(Session session)
    {
        var stream = session.Client.GetStream();
        byte[] frame = new byte[Protocol.FrameSize];
        byte[] pong = [5];
        using var idle = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);

        for (uint counter = 0; ; counter++)
        {
            idle.CancelAfter(IdleTimeout);
            await stream.ReadExactlyAsync(frame, idle.Token).ConfigureAwait(false);
            if (!Protocol.VerifyFrame(session.Key, counter, frame)) return;

            int type = frame[0];
            int a = BinaryPrimitives.ReadInt16BigEndian(frame.AsSpan(1));
            int b = BinaryPrimitives.ReadInt16BigEndian(frame.AsSpan(3));
            if (type == 5) await stream.WriteAsync(pong, idle.Token).ConfigureAwait(false);
            else if (!Apply(session, type, a, b)) return;
        }
    }

    private bool Apply(Session session, int type, int a, int b)
    {
        lock (_gate)
        {
            if (_active != session) return false;
            switch (type)
            {
                case 1:
                    _sink.Move(a, b);
                    return true;
                case 2 when a is 1 or 2 && b is 0 or 1:
                    if (session.Held[a] != (b == 1))
                    {
                        session.Held[a] = b == 1;
                        _sink.Button(a, b == 1);
                    }
                    return true;
                case 3:
                    _sink.Scroll(a, b);
                    return true;
                case 4 when a is >= 1 and <= 3:
                    _sink.Volume(a);
                    return true;
                default:
                    return false;
            }
        }
    }

    /// <summary>Beendet die aktive Verbindung und lässt gehaltene Tasten los. Nur unter _gate aufrufen.</summary>
    private void EndActive()
    {
        if (_active is not { } old) return;
        _active = null;
        for (int button = 1; button <= 2; button++)
            if (old.Held[button]) _sink.Button(button, false);
        old.Client.Close();
    }

    /// <summary>Nur unter _gate aufrufen.</summary>
    private bool IsBlocked(IPAddress ip)
    {
        if (!_failures.TryGetValue(ip, out var list)) return false;
        list.RemoveAll(t => DateTime.UtcNow - t > BlockTime);
        if (list.Count == 0) _failures.Remove(ip);
        return list.Count >= MaxFailures;
    }

    private async Task DiscoveryLoop(UdpClient udp)
    {
        byte[] reply = Encoding.UTF8.GetBytes("WTPD1!" + Environment.MachineName);
        while (!_stop.IsCancellationRequested)
        {
            try
            {
                var request = await udp.ReceiveAsync(_stop.Token).ConfigureAwait(false);
                if (request.Buffer.AsSpan().SequenceEqual("WTPD1?"u8))
                    await udp.SendAsync(reply, request.RemoteEndPoint, _stop.Token).ConfigureAwait(false);
            }
            catch (SocketException) { await Task.Delay(100).ConfigureAwait(false); }
            catch (Exception ex) when (ex is OperationCanceledException or ObjectDisposedException) { return; }
        }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            _stop.Cancel();
            EndActive();
        }
        _tcp?.Stop();
        _udp?.Dispose();
    }
}
