using System.Drawing.Drawing2D;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace WlanTouchpad;

internal sealed class MainForm : Form
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run", RunValue = "WlanTouchpad";

    private readonly AppConfig _config;
    private readonly Server _server;
    private readonly NotifyIcon _tray;
    private readonly nint _iconHandle;
    private readonly Label _code, _addresses, _status;
    private readonly CheckBox _autostart;
    private bool _mayShow, _exiting;

    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(nint handle);

    public MainForm(AppConfig config, IInputSink sink, bool startMinimized)
    {
        _config = config;
        _mayShow = !startMinimized;

        using (var bitmap = DrawIcon()) _iconHandle = bitmap.GetHicon();
        Icon = Icon.FromHandle(_iconHandle);
        Text = "WLAN Touchpad";
        Font = new Font("Segoe UI", 10f);
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96, 96);
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;

        _code = new Label { AutoSize = true, Font = new Font("Consolas", 30f, FontStyle.Bold), Text = Protocol.FormatCode(config.Code) };
        _addresses = new Label { AutoSize = true, Font = new Font("Segoe UI", 12f, FontStyle.Bold) };
        _status = new Label { AutoSize = true, MaximumSize = new Size(400, 0), Text = "Startet …", Margin = new Padding(3, 14, 3, 10) };
        var newCode = new Button { AutoSize = true, Text = "Neuen Code erzeugen", Padding = new Padding(8, 3, 8, 3), Margin = new Padding(3, 3, 3, 14) };
        newCode.Click += (_, _) => RegenerateCode();
        _autostart = new CheckBox { AutoSize = true, Text = "Mit Windows starten", Checked = AutostartEnabled() };
        _autostart.Click += (_, _) => SaveAutostart();

        var layout = new FlowLayoutPanel
        {
            FlowDirection = FlowDirection.TopDown,
            WrapContents = false,
            AutoSize = true,
            AutoSizeMode = AutoSizeMode.GrowAndShrink,
            Padding = new Padding(20),
            MinimumSize = new Size(420, 0)
        };
        layout.Controls.AddRange([
            new Label { AutoSize = true, Text = "Kopplungscode für das Handy:" }, _code, newCode,
            new Label { AutoSize = true, Text = "IP-Adresse dieses Computers:" }, _addresses,
            _status, _autostart,
            new Label { AutoSize = true, ForeColor = SystemColors.GrayText, Margin = new Padding(3, 12, 3, 0),
                Text = "Schließen verkleinert das Programm neben die Uhr." }
        ]);
        Controls.Add(layout);

        var menu = new ContextMenuStrip();
        menu.Items.Add("Öffnen", null, (_, _) => ShowWindow());
        menu.Items.Add("Beenden", null, (_, _) => { _exiting = true; Close(); });
        _tray = new NotifyIcon { Icon = Icon, Text = "WLAN Touchpad", ContextMenuStrip = menu, Visible = true };
        _tray.DoubleClick += (_, _) => ShowWindow();

        _ = Handle; // Fenster-Handle anlegen, damit BeginInvoke auch bei verstecktem Fenster geht
        UpdateAddresses();
        NetworkChange.NetworkAddressChanged += OnNetworkChanged;

        _server = new Server(sink, config.Code);
        _server.StatusChanged += text => OnUi(() =>
        {
            _status.Text = "Status: " + text;
            string tip = "WLAN Touchpad – " + text;
            _tray.Text = tip.Length > 120 ? tip[..120] : tip;
        });
        _server.Start();
    }

    private void OnUi(Action action)
    {
        try { if (IsHandleCreated && !IsDisposed) BeginInvoke(action); }
        catch (InvalidOperationException) { } // Fenster wurde gerade geschlossen
    }

    private void OnNetworkChanged(object? sender, EventArgs e) => OnUi(UpdateAddresses);

    // Verhindert, dass das Fenster beim Start mit --minimized kurz aufblitzt.
    protected override void SetVisibleCore(bool value) => base.SetVisibleCore(value && _mayShow);

    private void ShowWindow()
    {
        _mayShow = true;
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (e.CloseReason == CloseReason.UserClosing && !_exiting)
        {
            e.Cancel = true;
            Hide();
        }
        base.OnFormClosing(e);
    }

    protected override void OnFormClosed(FormClosedEventArgs e)
    {
        NetworkChange.NetworkAddressChanged -= OnNetworkChanged;
        _server.Dispose();
        _tray.Visible = false;
        _tray.Dispose();
        base.OnFormClosed(e);
        DestroyIcon(_iconHandle);
        Application.ExitThread();
    }

    private void RegenerateCode()
    {
        if (MessageBox.Show(this, "Das Handy muss danach mit dem neuen Code gekoppelt werden. Fortfahren?",
            "Neuen Code erzeugen", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
        try { _config.RegenerateCode(); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            MessageBox.Show(this, "Der Code konnte nicht gespeichert werden:\n" + ex.Message, Text,
                MessageBoxButtons.OK, MessageBoxIcon.Error);
            return;
        }
        _code.Text = Protocol.FormatCode(_config.Code);
        _server.SetCode(_config.Code);
    }

    private void UpdateAddresses()
    {
        try
        {
            var found = NetworkInterface.GetAllNetworkInterfaces()
                .Where(n => n.OperationalStatus == OperationalStatus.Up)
                .Select(n => n.GetIPProperties())
                .Where(p => p.GatewayAddresses.Count > 0)
                .SelectMany(p => p.UnicastAddresses)
                .Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork)
                .Select(a => a.Address.ToString())
                .Distinct().ToArray();
            _addresses.Text = found.Length > 0 ? string.Join("\n", found) : "Kein Netzwerk verbunden";
        }
        catch (NetworkInformationException) { _addresses.Text = "Nicht ermittelbar"; }
    }

    private static bool AutostartEnabled()
    {
        using var key = Registry.CurrentUser.OpenSubKey(RunKey);
        return key?.GetValue(RunValue) != null;
    }

    private void SaveAutostart()
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            if (_autostart.Checked) key.SetValue(RunValue, $"\"{Environment.ProcessPath}\" --minimized");
            else key.DeleteValue(RunValue, false);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException)
        {
            _autostart.Checked = !_autostart.Checked;
            MessageBox.Show(this, "Der Autostart konnte nicht geändert werden:\n" + ex.Message, Text,
                MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }

    private static Bitmap DrawIcon()
    {
        var bitmap = new Bitmap(32, 32);
        using var g = Graphics.FromImage(bitmap);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        using var body = new SolidBrush(Color.FromArgb(0, 120, 215));
        using var line = new Pen(Color.White, 2.5f);
        g.FillRectangle(body, 3, 2, 26, 28);
        g.DrawLine(line, 3, 21, 29, 21);
        g.DrawLine(line, 16, 21, 16, 30);
        return bitmap;
    }
}
