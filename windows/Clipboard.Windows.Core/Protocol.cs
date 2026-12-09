using System.Diagnostics;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Clipboard.Windows.Core;

/// <summary>Failures with a message Rohit can act on. Mirrors the Mac app's ClipboardError.</summary>
public sealed class ClipboardException : Exception
{
    public string Kind { get; }
    public int Status { get; }
    public string Reason { get; }

    private ClipboardException(string kind, string message, int status = 0, string reason = "") : base(message)
    {
        Kind = kind; Status = status; Reason = reason;
    }

    public static ClipboardException InvalidInvitation() => new("invalidInvitation", "Use a fresh pairing code from one of your devices.");
    public static ClipboardException InvalidEnvelope() => new("invalidEnvelope", "A received item could not be verified.");
    public static ClipboardException MissingImage() => new("missingImage", "This image is no longer available. Copy it again from a device that still has it.");
    public static ClipboardException ChangedClip() => new("changedClip", "A received item reused an existing identity with different content.");
    public static ClipboardException Relay(int status, string reason)
    {
        var message = status == 401 ? "Pairing is no longer authorized. Join again with a new code."
            : reason is "invite_expired" or "invite_used" ? "That code has expired or was used. Make a new one on your paired device."
            : reason == "device_limit" ? "All 25 device slots are taken. Remove a device on the Pixel first."
            : $"The relay couldn't complete this step ({status}). Try again.";
        return new ClipboardException("relay", message, status, reason);
    }
}

public static class Ids
{
    public static string New() => Guid.NewGuid().ToString("D");
    public static bool IsUuid(string? value) => value is not null && Guid.TryParseExact(value, "D", out _);
    private static readonly Stopwatch Clock = Stopwatch.StartNew();
    /// <summary>Milliseconds on a clock that never jumps; only differences mean anything.</summary>
    public static double MonotonicMs() => Clock.Elapsed.TotalMilliseconds + 1;
    public static long WallMs() => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
}

public sealed class Peer
{
    [JsonPropertyName("id")] public string Id { get; set; } = "";
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("cursor")] public long Cursor { get; set; }
}

/// <summary>This PC's credentials in the group. Saved only through an <see cref="IIdentityVault"/>.</summary>
public sealed class Identity
{
    [JsonPropertyName("url")] public string Url { get; set; } = "";
    [JsonPropertyName("group")] public string Group { get; set; } = "";
    [JsonPropertyName("key")] public string Key { get; set; } = "";
    [JsonPropertyName("id")] public string Id { get; set; } = "";
    [JsonPropertyName("token")] public string Token { get; set; } = "";
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("pending")] public bool Pending { get; set; } = true;
    public Identity Copy() => (Identity)MemberwiseClone();
}

public sealed class Invitation
{
    [JsonPropertyName("v")] public int V { get; set; }
    [JsonPropertyName("url")] public string Url { get; set; } = "";
    [JsonPropertyName("group")] public string Group { get; set; } = "";
    [JsonPropertyName("key")] public string Key { get; set; } = "";
    [JsonPropertyName("invite")] public string Invite { get; set; } = "";
    [JsonPropertyName("secret")] public string Secret { get; set; } = "";
    [JsonPropertyName("expires")] public long Expires { get; set; }

    /// <summary>Accepts a pasted code (clipboard://pair#…) or its bare data, like the Mac app.</summary>
    public static Invitation Parse(string input, bool allowLocal = false)
    {
        var value = input.Trim();
        if (Encoding.UTF8.GetByteCount(value) >= 10_000) throw ClipboardException.InvalidInvitation();
        var hash = value.IndexOf('#');
        var raw = hash >= 0 ? value[(hash + 1)..] : value;
        var data = SyncCrypto.Decode(raw) ?? throw ClipboardException.InvalidInvitation();
        Invitation? invite;
        try { invite = JsonSerializer.Deserialize<Invitation>(data); }
        catch (JsonException) { throw ClipboardException.InvalidInvitation(); }
        if (invite is null || invite.V != 1 || invite.Expires <= Ids.WallMs() || !Ids.IsUuid(invite.Group) || !Ids.IsUuid(invite.Invite)
            || SyncCrypto.Decode(invite.Key)?.Length != 32 || SyncCrypto.Decode(invite.Secret)?.Length != 32
            || !Uri.TryCreate(invite.Url, UriKind.Absolute, out var uri) || !string.IsNullOrEmpty(uri.UserInfo)
            || !string.IsNullOrEmpty(uri.Query) || !string.IsNullOrEmpty(uri.Fragment) || invite.Url.Contains('?') || invite.Url.Contains('#')
            || uri.AbsolutePath is not ("/" or "") || !(uri.Scheme == "https" || (allowLocal && uri.Scheme == "http" && uri.Host == "127.0.0.1")))
            throw ClipboardException.InvalidInvitation();
        return invite;
    }
}

public sealed class ImageInfo
{
    [JsonPropertyName("blob")] public string Blob { get; set; } = "";
    [JsonPropertyName("mime")] public string Mime { get; set; } = "";
    [JsonPropertyName("size")] public int Size { get; set; }
    [JsonPropertyName("sha256")] public string Sha256 { get; set; } = "";
    [JsonPropertyName("width")] public int Width { get; set; }
    [JsonPropertyName("height")] public int Height { get; set; }

    private static readonly Regex Hex64 = new("^[a-f0-9]{64}$", RegexOptions.Compiled);

    public void Validate()
    {
        if (!Ids.IsUuid(Blob) || Mime is not ("image/png" or "image/jpeg") || Size <= 0 || Size > SyncCrypto.MaxImage
            || Width <= 0 || Height <= 0 || Width > 16384 || Height > 16384 || (long)Width * Height > 32_000_000 || !Hex64.IsMatch(Sha256))
            throw ClipboardException.InvalidEnvelope();
    }

    [JsonIgnore] public string FileName => Sha256 + (Mime == "image/png" ? ".png" : ".jpeg");
}

/// <summary>The encrypted content. <c>label</c> is a pin's name: absent keeps names, "" removes it.</summary>
public sealed class Payload
{
    [JsonPropertyName("text")] public string Text { get; set; } = "";
    [JsonPropertyName("name")] public string Name { get; set; } = "";
    [JsonPropertyName("image"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public ImageInfo? Image { get; set; }
    [JsonPropertyName("label"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Label { get; set; }
    /// <summary>Only in a version-4 envelope: the group's shared pins, top first, by clip id.</summary>
    [JsonPropertyName("order"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public List<string>? Order { get; set; }
    /// <summary>Only in a version-5 deletion of a picture: the picture's checksum, so every copy of it goes.</summary>
    [JsonPropertyName("sha256"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Sha256 { get; set; }
}

public sealed class Envelope
{
    [JsonPropertyName("v")] public int V { get; set; } = 1;
    [JsonPropertyName("group")] public string Group { get; set; } = "";
    [JsonPropertyName("id")] public string Id { get; set; } = "";
    [JsonPropertyName("origin")] public string Origin { get; set; } = "";
    [JsonPropertyName("clip")] public string Clip { get; set; } = "";
    [JsonPropertyName("kind")] public string Kind { get; set; } = "";
    [JsonPropertyName("clock")] public long Clock { get; set; }
    [JsonPropertyName("nonce")] public string Nonce { get; set; } = "";
    [JsonPropertyName("data")] public string Data { get; set; } = "";
    [JsonPropertyName("blob"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Blob { get; set; }

    [JsonIgnore]
    public byte[] Aad => Encoding.UTF8.GetBytes($"{V}|{Group}|{Id}|{Origin}|{Clip}|{Kind}|{Clock}" + (V == 2 ? "|" + (Blob ?? "") : ""));
}

public static class SyncCrypto
{
    public const int MaxText = 24 * 1024;
    public const int MaxImage = 8 * 1024 * 1024;
    /// <summary>The most shared pins one order names; the relay keeps at most this many pins.</summary>
    public const int MaxOrder = 500;

    public static string Sha256(byte[] data) => Convert.ToHexString(SHA256.HashData(data)).ToLowerInvariant();

    public static string Encode(byte[] data) => Convert.ToBase64String(data).Replace('+', '-').Replace('/', '_').TrimEnd('=');

    public static byte[]? Decode(string text)
    {
        var value = text.Replace('-', '+').Replace('_', '/');
        value += new string('=', (4 - value.Length % 4) % 4);
        try { return Convert.FromBase64String(value); }
        catch (FormatException) { return null; }
    }

    public static string Token() => Encode(RandomNumberGenerator.GetBytes(32));

    private static void Validate(Payload payload, Envelope envelope)
    {
        if (Encoding.UTF8.GetByteCount(payload.Text) > MaxText) throw ClipboardException.InvalidEnvelope();
        // Version 4 is the group's pin order: a list of shared pins, nothing else.
        if (envelope.V == 4)
        {
            if (envelope.Kind != "order" || envelope.Blob is not null || payload.Image is not null || payload.Text.Length != 0
                || payload.Order is not { } order || order.Count > MaxOrder || !order.All(Ids.IsUuid)) throw ClipboardException.InvalidEnvelope();
            return;
        }
        if (envelope.Kind == "order" || payload.Order is not null) throw ClipboardException.InvalidEnvelope();
        // Version 5 is a clip deleted on every device (from the website): its text or a picture's checksum, nothing else.
        if (envelope.V == 5)
        {
            if (envelope.Kind != "delete" || envelope.Blob is not null || payload.Image is not null || payload.Label is not null
                || (payload.Sha256 is { } sum && !System.Text.RegularExpressions.Regex.IsMatch(sum, "^[a-f0-9]{64}$"))) throw ClipboardException.InvalidEnvelope();
            return;
        }
        if (envelope.Kind == "delete" || payload.Sha256 is not null) throw ClipboardException.InvalidEnvelope();
        if (envelope.V == 2)
        {
            if (payload.Image is null || payload.Image.Blob != envelope.Blob || payload.Text.Length != 0) throw ClipboardException.InvalidEnvelope();
            payload.Image.Validate();
        }
        else if (payload.Image is not null || envelope.Blob is not null) throw ClipboardException.InvalidEnvelope();
    }

    /// <summary>Encrypts a payload. This PC never sends; tests use it to stand in for a phone.</summary>
    public static Envelope Seal(Payload payload, Envelope header, string key, byte[]? nonce = null)
    {
        var keyBytes = Decode(key);
        if (keyBytes is not { Length: 32 }) throw ClipboardException.InvalidEnvelope();
        Validate(payload, header);
        var plain = JsonSerializer.SerializeToUtf8Bytes(payload);
        var iv = nonce ?? RandomNumberGenerator.GetBytes(12);
        var cipher = new byte[plain.Length];
        var tag = new byte[16];
        using (var aes = new AesGcm(keyBytes, 16)) aes.Encrypt(iv, plain, cipher, tag, header.Aad);
        var result = header.Copy();
        result.Nonce = Encode(iv);
        result.Data = Encode([.. cipher, .. tag]);
        return result;
    }

    public static Payload Open(Envelope envelope, string key)
    {
        if (envelope.V is not (1 or 2 or 4 or 5) || envelope.Kind is not ("copy" or "pin" or "unpin" or "order" or "delete") || envelope.Clock <= 0 || envelope.Clock > 1_000_000_000_000
            || !Ids.IsUuid(envelope.Group) || !Ids.IsUuid(envelope.Id) || !Ids.IsUuid(envelope.Origin) || !Ids.IsUuid(envelope.Clip))
            throw ClipboardException.InvalidEnvelope();
        var keyBytes = Decode(key);
        var iv = Decode(envelope.Nonce);
        var data = Decode(envelope.Data);
        if (keyBytes is not { Length: 32 } || iv is not { Length: 12 } || data is null || data.Length < 16 || data.Length > MaxText + 1040)
            throw ClipboardException.InvalidEnvelope();
        var plain = new byte[data.Length - 16];
        try
        {
            using var aes = new AesGcm(keyBytes, 16);
            aes.Decrypt(iv, data.AsSpan(0, data.Length - 16), data.AsSpan(data.Length - 16), plain, envelope.Aad);
        }
        catch (CryptographicException) { throw ClipboardException.InvalidEnvelope(); }
        Payload? payload;
        try { payload = JsonSerializer.Deserialize<Payload>(plain); }
        catch (JsonException) { throw ClipboardException.InvalidEnvelope(); }
        if (payload is null) throw ClipboardException.InvalidEnvelope();
        Validate(payload, envelope);
        return payload;
    }

    private static byte[] ImageAad(string group, string blob) => Encoding.UTF8.GetBytes($"clipboard-image-v1|{group}|{blob}");

    public static byte[] SealImage(byte[] plain, ImageInfo image, string group, string key, byte[]? nonce = null)
    {
        image.Validate();
        var keyBytes = Decode(key);
        if (plain.Length != image.Size || Sha256(plain) != image.Sha256 || keyBytes is not { Length: 32 }) throw ClipboardException.InvalidEnvelope();
        var iv = nonce ?? RandomNumberGenerator.GetBytes(12);
        var cipher = new byte[plain.Length];
        var tag = new byte[16];
        using (var aes = new AesGcm(keyBytes, 16)) aes.Encrypt(iv, plain, cipher, tag, ImageAad(group, image.Blob));
        return [.. iv, .. cipher, .. tag];
    }

    public static byte[] OpenImage(byte[] encrypted, ImageInfo image, string group, string key)
    {
        image.Validate();
        var keyBytes = Decode(key);
        if (encrypted.Length != image.Size + 28 || keyBytes is not { Length: 32 }) throw ClipboardException.InvalidEnvelope();
        var plain = new byte[image.Size];
        try
        {
            using var aes = new AesGcm(keyBytes, 16);
            aes.Decrypt(encrypted.AsSpan(0, 12), encrypted.AsSpan(12, image.Size), encrypted.AsSpan(encrypted.Length - 16), plain, ImageAad(group, image.Blob));
        }
        catch (CryptographicException) { throw ClipboardException.InvalidEnvelope(); }
        if (Sha256(plain) != image.Sha256) throw ClipboardException.InvalidEnvelope();
        return plain;
    }
}

internal static class EnvelopeExtensions
{
    public static Envelope Copy(this Envelope e) => new()
    {
        V = e.V, Group = e.Group, Id = e.Id, Origin = e.Origin, Clip = e.Clip, Kind = e.Kind, Clock = e.Clock, Nonce = e.Nonce, Data = e.Data, Blob = e.Blob,
    };
}

/// <summary>The group's newest pin order. The later clock wins; a tie goes to the larger device id.</summary>
public sealed class PinOrder
{
    [JsonPropertyName("clock")] public long Clock { get; set; }
    [JsonPropertyName("origin")] public string Origin { get; set; } = "";
    [JsonPropertyName("list")] public List<string> List { get; set; } = [];
    public bool IsNewerThan(PinOrder old) => Clock > old.Clock || (Clock == old.Clock && string.CompareOrdinal(Origin, old.Origin) > 0);
}

public sealed class PinVersion
{
    [JsonPropertyName("clock")] public long Clock { get; set; }
    [JsonPropertyName("pinned")] public bool Pinned { get; set; }
    [JsonPropertyName("origin")] public string Origin { get; set; } = "";
    [JsonPropertyName("named")] public bool Named { get; set; }

    public bool IsNewerThan(PinVersion old) =>
        Clock > old.Clock || (Clock == old.Clock && ((Pinned && !old.Pinned) || (Pinned == old.Pinned && string.CompareOrdinal(Origin, old.Origin) > 0)));
}

public static class SyncPolicy
{
    /// <summary>Whether an event was sent within the last 10 seconds, judged on the relay's clock.</summary>
    public static bool Live(long sentAt, long anchor, double sessionStart, double now)
    {
        if (sentAt <= 0 || anchor <= 0 || now < sessionStart) return false;
        var age = now - sessionStart - (sentAt - anchor);
        return age >= 0 && age <= 10_000;
    }

    /// <summary>
    /// Whether a received copy becomes the Windows clipboard. This PC never sends, so its own copies
    /// can't take part in the group's clock; a copy made here in the last 1.5 s wins by time instead,
    /// and among received copies the newer group clock wins.
    /// </summary>
    public static bool Apply(bool live, bool available, long clock, string origin, long currentClock, string currentOrigin, double localAt, double now) =>
        live && available && (localAt == 0 || now - localAt >= 1500)
        && (clock > currentClock || (clock == currentClock && string.CompareOrdinal(origin, currentOrigin) > 0));
}
