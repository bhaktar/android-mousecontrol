namespace WlanTouchpad;

internal static class Program
{
    [STAThread]
    private static void Main(string[] args)
    {
        string? configDir = null;
        bool dryRun = false, minimized = false;
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--dry-run") dryRun = true;
            else if (args[i] == "--minimized") minimized = true;
            else if (args[i] == "--config-dir" && i + 1 < args.Length) configDir = args[++i];
        }

        ApplicationConfiguration.Initialize();

        // Mit eigenem Konfigurationsordner (Tests) darf eine zweite Instanz laufen.
        using var mutex = configDir == null ? new Mutex(false, @"Local\WlanTouchpad") : null;
        if (mutex != null)
        {
            bool owned;
            try { owned = mutex.WaitOne(0); }
            catch (AbandonedMutexException) { owned = true; }
            if (!owned)
            {
                MessageBox.Show("WLAN Touchpad läuft bereits. Du findest es als Symbol neben der Uhr.",
                    "WLAN Touchpad", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
        }

        try
        {
            var config = new AppConfig(configDir);
            IInputSink sink = dryRun ? new LogSink(Path.Combine(config.Directory, "events.log")) : new SendInputSink();
            Application.Run(new MainForm(config, sink, minimized));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            MessageBox.Show("Die Einstellungen konnten nicht gespeichert werden:\n" + ex.Message,
                "WLAN Touchpad", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }
}
