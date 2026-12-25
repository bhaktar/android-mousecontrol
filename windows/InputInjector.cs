using System.Runtime.InteropServices;

namespace WlanTouchpad;

internal interface IInputSink
{
    void Move(int dx, int dy);
    void Button(int button, bool down);
    void Scroll(int vertical, int horizontal);
    void Volume(int action);
}

/// <summary>Erzeugt echte Maus- und Tastaturereignisse.</summary>
internal sealed class SendInputSink : IInputSink
{
    [StructLayout(LayoutKind.Sequential)]
    private struct MouseInput { public int Dx, Dy; public uint Data, Flags, Time; public nint Extra; }

    [StructLayout(LayoutKind.Sequential)]
    private struct KeyInput { public ushort Key, Scan; public uint Flags, Time; public nint Extra; }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        [FieldOffset(0)] public MouseInput Mouse;
        [FieldOffset(0)] public KeyInput Key;
    }

    // Die Union ist eigenständig, damit sie auf x64 korrekt bei Offset 8 beginnt.
    [StructLayout(LayoutKind.Sequential)]
    private struct Input { public uint Type; public InputUnion U; }

    private const uint KeyUp = 0x0002, ExtendedKey = 0x0001;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint count, Input[] inputs, int size);

    private static void Send(params Input[] inputs) =>
        SendInput((uint)inputs.Length, inputs, Marshal.SizeOf<Input>());

    private static Input Mouse(uint flags, int dx = 0, int dy = 0, int data = 0) => new()
    {
        Type = 0,
        U = new InputUnion { Mouse = new MouseInput { Dx = dx, Dy = dy, Data = unchecked((uint)data), Flags = flags } }
    };

    private static Input Key(ushort key, uint flags) => new()
    {
        Type = 1,
        U = new InputUnion { Key = new KeyInput { Key = key, Flags = flags } }
    };

    public void Move(int dx, int dy) => Send(Mouse(0x0001, dx, dy));

    public void Button(int button, bool down) =>
        Send(Mouse(button == 1 ? (down ? 0x0002u : 0x0004u) : (down ? 0x0008u : 0x0010u)));

    public void Scroll(int vertical, int horizontal)
    {
        if (vertical != 0) Send(Mouse(0x0800, data: vertical));
        if (horizontal != 0) Send(Mouse(0x1000, data: horizontal));
    }

    public void Volume(int action)
    {
        ushort key = action switch { 1 => 0xAF, 2 => 0xAE, _ => 0xAD };
        Send(Key(key, ExtendedKey), Key(key, ExtendedKey | KeyUp));
    }
}

/// <summary>Schreibt Ereignisse nur in eine Datei (--dry-run, für Tests).</summary>
internal sealed class LogSink(string file) : IInputSink
{
    private void Log(string line) => File.AppendAllText(file, line + "\n");
    public void Move(int dx, int dy) => Log($"move {dx} {dy}");
    public void Button(int button, bool down) => Log($"button {button} {(down ? 1 : 0)}");
    public void Scroll(int vertical, int horizontal) => Log($"scroll {vertical} {horizontal}");
    public void Volume(int action) => Log($"volume {action}");
}
