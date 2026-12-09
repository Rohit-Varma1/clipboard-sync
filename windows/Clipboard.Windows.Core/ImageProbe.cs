namespace Clipboard.Windows.Core;

/// <summary>Reads a PNG or JPEG's type and size from its header, so a received image can be checked
/// against what its sender declared before it is saved or put on the clipboard.</summary>
public static class ImageProbe
{
    public static (string Mime, int Width, int Height)? Read(ReadOnlySpan<byte> bytes)
    {
        ReadOnlySpan<byte> png = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
        if (bytes.Length >= 24 && bytes[..8].SequenceEqual(png) && bytes.Slice(12, 4).SequenceEqual("IHDR"u8))
            return ("image/png", BigEndian(bytes.Slice(16, 4)), BigEndian(bytes.Slice(20, 4)));
        if (bytes.Length >= 4 && bytes[0] == 0xFF && bytes[1] == 0xD8)
        {
            var i = 2;
            while (i + 4 <= bytes.Length)
            {
                if (bytes[i] != 0xFF) return null;
                var marker = bytes[i + 1];
                if (marker == 0xFF) { i++; continue; }
                if (marker is 0xD8 or 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { i += 2; continue; }
                var length = (bytes[i + 2] << 8) | bytes[i + 3];
                if (length < 2 || i + 2 + length > bytes.Length) return null;
                // SOF0–SOF15 carry the frame size, except DHT (C4), JPG (C8) and DAC (CC).
                if (marker >= 0xC0 && marker <= 0xCF && marker is not (0xC4 or 0xC8 or 0xCC))
                {
                    if (length < 7) return null;
                    var height = (bytes[i + 5] << 8) | bytes[i + 6];
                    var width = (bytes[i + 7] << 8) | bytes[i + 8];
                    return ("image/jpeg", width, height);
                }
                i += 2 + length;
            }
        }
        return null;
    }

    public static void Validate(byte[] bytes, ImageInfo info)
    {
        info.Validate();
        var probe = Read(bytes);
        if (bytes.Length != info.Size || SyncCrypto.Sha256(bytes) != info.Sha256 || probe is null
            || probe.Value.Mime != info.Mime || probe.Value.Width != info.Width || probe.Value.Height != info.Height)
            throw ClipboardException.InvalidEnvelope();
    }

    private static int BigEndian(ReadOnlySpan<byte> b) => (b[0] << 24) | (b[1] << 16) | (b[2] << 8) | b[3];
}
