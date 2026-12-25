using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace WlanTouchpad;

/// <summary>Kryptografie und Nachrichtenformat, siehe docs/PROTOCOL.md.</summary>
internal static class Protocol
{
    public const int Port = 47800;
    public const int NonceSize = 16;
    public const int HelloSize = 52;
    public const int FrameSize = 13;
    public const int CodeLength = 8;
    private const string Alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    public static string NewCode() => RandomNumberGenerator.GetString(Alphabet, CodeLength);

    public static string NormalizeCode(string raw) =>
        new(raw.ToUpperInvariant().Where(c => Alphabet.Contains(c)).ToArray());

    public static string FormatCode(string code) => code[..4] + "-" + code[4..];

    public static byte[] DeriveKey(string code) => Rfc2898DeriveBytes.Pbkdf2(
        Encoding.ASCII.GetBytes(code), Encoding.ASCII.GetBytes("WlanTouchpad-v1"),
        100_000, HashAlgorithmName.SHA256, 32);

    /// <summary>HMAC(key, label + serverNonce + clientNonce) für "client", "server" und "session".</summary>
    public static byte[] Mac(byte[] key, string label, byte[] serverNonce, byte[] clientNonce) =>
        HMACSHA256.HashData(key, (byte[])[.. Encoding.ASCII.GetBytes(label), .. serverNonce, .. clientNonce]);

    public static bool VerifyFrame(byte[] sessionKey, uint counter, ReadOnlySpan<byte> frame)
    {
        Span<byte> data = stackalloc byte[9];
        BinaryPrimitives.WriteUInt32BigEndian(data, counter);
        frame[..5].CopyTo(data[4..]);
        Span<byte> mac = stackalloc byte[32];
        HMACSHA256.HashData(sessionKey, data, mac);
        return CryptographicOperations.FixedTimeEquals(mac[..8], frame.Slice(5, 8));
    }
}
