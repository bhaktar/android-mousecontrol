using System.Text.Json;

namespace WlanTouchpad;

internal sealed class AppConfig
{
    private readonly string _file;

    public string Directory { get; }
    public string Code { get; private set; } = "";

    public AppConfig(string? directory)
    {
        Directory = Path.GetFullPath(directory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "WlanTouchpad"));
        System.IO.Directory.CreateDirectory(Directory);
        _file = Path.Combine(Directory, "config.json");
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(_file));
            Code = Protocol.NormalizeCode(doc.RootElement.GetProperty("code").GetString() ?? "");
        }
        catch (Exception ex) when (ex is IOException or JsonException or KeyNotFoundException
            or InvalidOperationException or UnauthorizedAccessException)
        {
            // Datei fehlt oder ist beschädigt: unten wird ein neuer Code erzeugt.
        }
        if (Code.Length != Protocol.CodeLength) RegenerateCode();
    }

    public void RegenerateCode()
    {
        string code = Protocol.NewCode();
        File.WriteAllText(_file, JsonSerializer.Serialize(new { code }));
        Code = code;
    }
}
