using System.Net;
using System.Net.Http.Headers;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace Clipboard.Windows.Core;

/// <summary>The system clipboard, as the sync client needs it. Writes mark themselves as this app's own.</summary>
public interface IClipboardPort
{
    /// <summary>Changes whenever anything is copied (Windows' clipboard sequence number).</summary>
    long Version { get; }
    /// <summary>False while the session is locked or the PC is going to sleep.</summary>
    bool Available { get; }
    bool WriteText(string text);
    bool WriteImage(byte[] data, string mime);
}

public sealed class EventRow
{
    [JsonPropertyName("seq")] public long Seq { get; set; }
    [JsonPropertyName("envelope")] public Envelope Envelope { get; set; } = new();
    /// <summary>When the relay got it (missing on a pin snapshot).</summary>
    [JsonPropertyName("time")] public long? Time { get; set; }
}

internal sealed class RelayMessage
{
    [JsonPropertyName("type")] public string Type { get; set; } = "";
    [JsonPropertyName("devices")] public List<Peer>? Devices { get; set; }
    [JsonPropertyName("events")] public List<EventRow>? Events { get; set; }
    [JsonPropertyName("seq")] public long? Seq { get; set; }
    [JsonPropertyName("envelope")] public Envelope? Envelope { get; set; }
    [JsonPropertyName("head")] public long? Head { get; set; }
    [JsonPropertyName("serverTime")] public long? ServerTime { get; set; }
    [JsonPropertyName("sentAt")] public long? SentAt { get; set; }
    [JsonPropertyName("live")] public bool? Live { get; set; }
    [JsonPropertyName("time")] public long? Time { get; set; }
}

internal sealed class Reply
{
    [JsonPropertyName("devices")] public List<Peer>? Devices { get; set; }
    [JsonPropertyName("group")] public string? Group { get; set; }
}

/// <summary>
/// Joins the existing group and receives from it. This PC is receive only: it never sends a copy,
/// a pin or an image, so nothing copied on it leaves it. The only requests it makes are joining,
/// listing devices, the live connection, downloading images and acknowledging what it received.
/// </summary>
public sealed class SyncClient : IDisposable
{
    private readonly DiskStore _store;
    private readonly IIdentityVault _vault;
    private readonly IClipboardPort _clipboard;
    private readonly HttpClient _http;
    private readonly object _gate = new();
    private readonly SemaphoreSlim _receiveLock = new(1, 1);
    private long _observed;
    private double _localAt, _sessionStart;
    private long _serverAnchor;
    private int _generation, _failures;
    private bool _suspended, _stopped;
    private CancellationTokenSource? _connection;
    private Identity? _identity;

    public event Action? Changed;

    public StoreState State => _store.State;
    public Identity? Identity => _identity?.Copy();
    public IReadOnlyList<Peer> Peers { get; private set; } = [];
    public string Status { get; private set; } = "Join your clipboard";
    public bool Connected { get; private set; }
    public bool NeedsPairing { get; private set; }
    public bool Joining { get; private set; }
    public string? Notice { get; set; }
    public bool Configured => _identity is { Pending: false };
    public string Name => _identity?.Name ?? Environment.MachineName;
    public DiskStore Store => _store;

    /// <summary>Requests the client has made, by path. Tests read it to prove nothing was sent.</summary>
    public List<string> RequestLog { get; } = [];

    public SyncClient(DiskStore store, IIdentityVault vault, IClipboardPort clipboard, HttpMessageHandler? handler = null)
    {
        _store = store; _vault = vault; _clipboard = clipboard;
        _identity = vault.Load();
        _observed = clipboard.Version;
        _http = new HttpClient(handler ?? new SocketsHttpHandler { AllowAutoRedirect = false, UseCookies = false, ConnectTimeout = TimeSpan.FromSeconds(20) })
        { Timeout = TimeSpan.FromSeconds(45) };
        if (_identity is { Pending: false }) Status = "Connecting…";
        ExpireHistory();
    }

    private void Notify() { try { Changed?.Invoke(); } catch { /* A listener's failure must not stop sync. */ } }
    private void Commit(Action<StoreState> change) { _store.Update(change); }
    private static string Describe(Exception error) => error is ClipboardException c ? c.Message : "Couldn't complete this step. Saved clips are safe; try again.";

    private HttpRequestMessage Request(HttpMethod method, string path, Identity config, string? authorization = null, object? body = null)
    {
        var request = new HttpRequestMessage(method, config.Url + path);
        request.Headers.TryAddWithoutValidation("Authorization", authorization ?? "Bearer " + config.Token);
        request.Headers.TryAddWithoutValidation("X-Device", config.Id);
        request.Headers.TryAddWithoutValidation("X-Group", config.Group);
        if (body is not null) request.Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json");
        lock (RequestLog) RequestLog.Add(method.Method + " " + path);
        return request;
    }

    private async Task<Reply> Send(HttpRequestMessage request, CancellationToken token)
    {
        using var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token);
        var bytes = await ReadLimited(response, 500_000, token);
        if (!response.IsSuccessStatusCode)
        {
            string reason = "unavailable";
            try { reason = JsonNode.Parse(bytes)?["error"]?.GetValue<string>() ?? reason; } catch (JsonException) { }
            throw ClipboardException.Relay((int)response.StatusCode, reason);
        }
        return JsonSerializer.Deserialize<Reply>(bytes) ?? throw ClipboardException.InvalidEnvelope();
    }

    private static async Task<byte[]> ReadLimited(HttpResponseMessage response, int limit, CancellationToken token)
    {
        if (response.Content.Headers.ContentLength > limit) throw ClipboardException.InvalidEnvelope();
        await using var stream = await response.Content.ReadAsStreamAsync(token);
        using var buffer = new MemoryStream();
        var chunk = new byte[81920];
        int read;
        while ((read = await stream.ReadAsync(chunk, token)) > 0)
        {
            if (buffer.Length + read > limit) throw ClipboardException.InvalidEnvelope();
            buffer.Write(chunk, 0, read);
        }
        return buffer.ToArray();
    }

    // ---- Pairing ----

    public async Task JoinAsync(string code, string name, bool allowLocal = false)
    {
        if (Joining || Configured) return;
        Joining = true; Notify();
        try
        {
            var invite = Invitation.Parse(code, allowLocal);
            name = name.Trim();
            if (name.Length == 0 || name.Length > 60) { Notice = "Use a device name between 1 and 60 characters."; return; }
            var config = _identity is { Pending: true } pending && pending.Group == invite.Group ? pending.Copy()
                : new Identity { Url = invite.Url.TrimEnd('/'), Group = invite.Group, Key = invite.Key, Id = Ids.New(), Token = SyncCrypto.Token(), Name = name };
            config.Name = name; config.Key = invite.Key;
            _vault.Save(config); _identity = config.Copy();
            var reply = await Send(Request(HttpMethod.Post, "/v1/join", config, "Invite " + invite.Secret,
                new Dictionary<string, string> { ["id"] = config.Id, ["token"] = config.Token, ["name"] = name, ["group"] = config.Group, ["invite"] = invite.Invite }), CancellationToken.None);
            FinishPair(config, reply);
            Connect();
        }
        catch (Exception error) { Status = "Pairing needs attention"; Notice = Describe(error); }
        finally { Joining = false; Notify(); }
    }

    private void FinishPair(Identity config, Reply reply)
    {
        if (reply.Group != config.Group) throw ClipboardException.InvalidEnvelope();
        // Reset before promoting the pending credentials, so a crash in between can safely retry.
        Commit(s => { s.Pins = []; s.Order = null; s.Cursor = 0; s.Clock = 0; s.ClipboardClock = 0; s.ClipboardOrigin = ""; s.Enabled = true; });
        config.Pending = false;
        _vault.Save(config); _identity = config.Copy();
        Peers = reply.Devices ?? []; NeedsPairing = false; _observed = _clipboard.Version; _localAt = Ids.MonotonicMs();
    }

    /// <summary>Forgets the pairing but keeps history. Shared pins stay as this PC's own pins.</summary>
    public void Leave()
    {
        Disconnect();
        Commit(s => s.Detach());
        _vault.Clear(); _identity = null; Peers = []; NeedsPairing = false; Status = "Join your clipboard";
        Notify();
    }

    // ---- Settings and history ----

    public void Settings(Action<StoreState> change)
    {
        try { Commit(s => { change(s); s.Trim(); }); _store.PruneImages(); }
        catch (Exception) { Notice = "Couldn't save that setting."; }
        Notify();
    }

    public void ExpireHistory()
    {
        var next = State.Copy(); next.Trim();
        if (next.Clips.Count == State.Clips.Count) return;
        try { Commit(s => s.Trim()); _store.PruneImages(); } catch (Exception) { Notice = "Couldn't save that change."; }
    }

    /// <summary>A copy made on this PC. It joins this PC's history and is never sent.</summary>
    public void LocalText(string text, long version)
    {
        _observed = version; _localAt = Ids.MonotonicMs();
        if (!State.KeepLocal || text.Length == 0) return;
        try
        {
            var id = State.Clips.Find(c => c.Image is null && c.Text == text)?.Id ?? Ids.New();
            var existing = State.Clips.Find(c => c.Id == id);
            Commit(s => s.Insert(id, text, existing?.Source ?? Name, local: existing?.Local ?? true));
        }
        catch (Exception error) { Notice = Describe(error); }
        Notify();
    }

    /// <summary>Something copied on this PC that isn't kept (a file, or content an app marked private).
    /// It still counts as Rohit's latest copy, so a received copy doesn't replace it straight away.</summary>
    public void LocalOther(long version) { _observed = version; _localAt = Ids.MonotonicMs(); }

    /// <summary>An image copied on this PC (PNG or JPEG bytes). Kept here only.</summary>
    public void LocalImage(byte[] bytes, long version)
    {
        _observed = version; _localAt = Ids.MonotonicMs();
        if (!State.KeepLocal) return;
        try
        {
            var probe = ImageProbe.Read(bytes);
            if (probe is null || bytes.Length > SyncCrypto.MaxImage) return;
            var info = new ImageInfo { Blob = Ids.New(), Mime = probe.Value.Mime, Size = bytes.Length, Sha256 = SyncCrypto.Sha256(bytes), Width = probe.Value.Width, Height = probe.Value.Height };
            info.Validate();
            var existing = State.Clips.Find(c => c.Image?.Sha256 == info.Sha256);
            var image = existing?.Image ?? info;
            _store.SaveImage(bytes, image);
            Commit(s => s.Insert(existing?.Id ?? Ids.New(), "", existing?.Source ?? Name, image, existing?.Local ?? true));
            _store.PruneImages();
        }
        catch (Exception) { /* Too large or an unsupported format: it simply isn't kept. */ }
        Notify();
    }

    /// <summary>Puts a clip on the Windows clipboard, for pasting. Returns false if it couldn't.</summary>
    public bool Copy(Clip clip)
    {
        bool written;
        try
        {
            written = clip.Image is { } image ? _clipboard.WriteImage(_store.ImageData(image), image.Mime) : clip.Text.Length > 0 && _clipboard.WriteText(clip.Text);
        }
        catch (Exception error) { Notice = Describe(error); Notify(); return false; }
        if (!written) { Notice = "Couldn't put this on the Windows clipboard. Try again."; Notify(); return false; }
        _observed = _clipboard.Version; _localAt = Ids.MonotonicMs();
        try { Commit(s => { var c = s.Clips.Find(x => x.Id == clip.Id); if (c is not null) { c.Time = Ids.WallMs(); s.Trim(); } }); } catch (Exception) { }
        Notify();
        return true;
    }

    /// <summary>Pins or unpins on this PC only. A pin made on another device can't be changed here.</summary>
    public void TogglePin(Clip clip)
    {
        if (clip.SharedPinned) { Notice = "Pinned on your other devices. Unpin it there."; Notify(); return; }
        try { Commit(s => { var c = s.Clips.Find(x => x.Id == clip.Id); if (c is not null) s.SetLocalPinned(c.Id, !c.LocalPinned); s.Trim(); }); _store.PruneImages(); }
        catch (Exception) { Notice = "Couldn't save that change."; }
        Notify();
    }

    public void Remove(Clip clip)
    {
        if (clip.Pinned) { Notice = "Unpin this item before removing it."; Notify(); return; }
        try { Commit(s => s.Clips.RemoveAll(c => c.Id == clip.Id)); _store.PruneImages(); }
        catch (Exception) { Notice = "Couldn't save that change."; }
        Notify();
    }

    // ---- Connection ----

    public void Disconnect()
    {
        lock (_gate)
        {
            _generation++;
            _connection?.Cancel(); _connection?.Dispose(); _connection = null;
            Connected = false; _serverAnchor = 0;
        }
    }

    public void Suspend(bool value)
    {
        _suspended = value; Disconnect();
        if (value) Status = "Resting · copies arrive when this PC wakes";
        else { _localAt = Ids.MonotonicMs(); Connect(); }
        Notify();
    }

    public void NetworkChanged() { if (Configured && !_suspended) { Disconnect(); Connect(); } }

    public void Connect()
    {
        CancellationToken token; int attempt; Identity config;
        lock (_gate)
        {
            if (_stopped || _suspended || _connection is not null || NeedsPairing) return;
            if (_identity is null) { Status = "Join your clipboard"; return; }
            // Nothing on this PC pauses sync, so a paired PC that is paused lost its saved history (a damaged or deleted
            // file, 2026-12-09): it syncs again, catching up from the start.
            if (!_identity.Pending && !State.Enabled)
            {
                try { Commit(s => { s.Enabled = true; s.Cursor = 0; }); }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException)
                {
                    Status = "Can't save on this PC (disk full or busy) · trying again";
                    var next = _generation;
                    _ = Task.Delay(TimeSpan.FromSeconds(15)).ContinueWith(_ => { if (next == _generation) Connect(); });
                    return;
                }
            }
            config = _identity.Copy();
            _generation++; attempt = _generation;
            _connection = new CancellationTokenSource();
            token = _connection.Token;
            Status = "Connecting…";
        }
        Notify();
        _ = Task.Run(() => Run(config, attempt, token));
    }

    private async Task Run(Identity config, int attempt, CancellationToken token)
    {
        try
        {
            var reply = await Send(Request(HttpMethod.Get, "/v1/devices", config), token);
            if (attempt != _generation) return;
            if (config.Pending) { FinishPair(config, reply); config = _identity!.Copy(); }
            Peers = reply.Devices ?? [];
            var socketUrl = new UriBuilder(config.Url + "/v1/socket") { Query = $"after={State.Cursor}&images=1&order=1&deletes=1" };
            socketUrl.Scheme = socketUrl.Scheme == "https" ? "wss" : "ws";
            using var socket = new ClientWebSocket();
            socket.Options.SetRequestHeader("Authorization", "Bearer " + config.Token);
            socket.Options.SetRequestHeader("X-Device", config.Id);
            socket.Options.SetRequestHeader("X-Group", config.Group);
            socket.Options.KeepAliveInterval = TimeSpan.Zero;
            lock (RequestLog) RequestLog.Add("SOCKET /v1/socket");
            // Start the session clock before connecting, as the Mac app does: the relay's `ready` time is
            // taken during the upgrade, so a start taken afterwards makes fresh events look older than zero.
            _sessionStart = Ids.MonotonicMs();
            await socket.ConnectAsync(socketUrl.Uri, token);
            _ = Ping(socket, attempt, token);
            var buffer = new byte[64 * 1024];
            using var message = new MemoryStream();
            while (!token.IsCancellationRequested)
            {
                var result = await socket.ReceiveAsync(buffer, token);
                if (result.MessageType == WebSocketMessageType.Close) throw new WebSocketException("Closed: " + result.CloseStatus + " " + result.CloseStatusDescription);
                if (message.Length + result.Count > 3_000_000) throw ClipboardException.InvalidEnvelope();
                message.Write(buffer, 0, result.Count);
                if (!result.EndOfMessage) continue;
                var bytes = message.ToArray(); message.SetLength(0);
                if (attempt != _generation) return;
                if (bytes.AsSpan().SequenceEqual("pong"u8)) continue;
                var received = Ids.MonotonicMs();
                var parsed = JsonSerializer.Deserialize<RelayMessage>(bytes) ?? throw ClipboardException.InvalidEnvelope();
                await Handle(parsed, received, config, token);
            }
        }
        catch (Exception error) when (!token.IsCancellationRequested)
        {
            Failed(error, attempt);
        }
        catch (Exception) { /* Cancelled on purpose. */ }
    }

    private async Task Ping(ClientWebSocket socket, int attempt, CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                await Task.Delay(TimeSpan.FromSeconds(45), token);
                await socket.SendAsync("ping"u8.ToArray(), WebSocketMessageType.Text, true, token);
            }
        }
        catch (Exception error) when (!token.IsCancellationRequested) { Failed(error, attempt); }
        catch (Exception) { }
    }

    private void Failed(Exception error, int attempt)
    {
        if (attempt != _generation) return;
        Disconnect();
        if (error is ClipboardException { Kind: "relay", Status: 401 or 403 })
        {
            if (_identity?.Pending == true) { Status = "Finish pairing with a fresh code"; Notify(); return; }
            NeedsPairing = true; Status = "Pair this PC again"; Notify(); return;
        }
        Status = "Waiting for connection";
        var delay = Math.Min(60, 1 << Math.Min(_failures, 6)); _failures++;
        Notify();
        var next = _generation;
        _ = Task.Delay(TimeSpan.FromSeconds(delay)).ContinueWith(_ => { if (next == _generation) Connect(); });
    }

    private async Task Handle(RelayMessage message, double received, Identity config, CancellationToken token)
    {
        switch (message.Type)
        {
            case "devices":
                Peers = message.Devices ?? [];
                if (Connected) Status = $"Connected · {Peers.Count} devices";
                Notify();
                break;
            case "ready":
                if (message.Head is not { } head || message.ServerTime is not { } anchor) throw ClipboardException.InvalidEnvelope();
                Commit(s => s.Cursor = Math.Max(s.Cursor, head));
                _serverAnchor = anchor; Connected = true; _failures = 0;
                Status = $"Connected · {Peers.Count} devices";
                Notify(); Acknowledge(config);
                break;
            case "batch":
            case "snapshot":
                foreach (var row in message.Events ?? []) await Receive(row, false, message.Type == "snapshot", 0, config, token);
                Notify();
                break;
            case "event":
                if (message.Seq is not { } seq || message.Envelope is null) throw ClipboardException.InvalidEnvelope();
                var live = Connected && message.Live == true && Ids.MonotonicMs() - received <= 10_000
                    && SyncPolicy.Live(message.SentAt ?? 0, _serverAnchor, _sessionStart, Ids.MonotonicMs());
                var deadline = _sessionStart + ((message.SentAt ?? 0) - _serverAnchor) + 10_000;
                await Receive(new EventRow { Seq = seq, Envelope = message.Envelope, Time = message.Time }, live, false, deadline, config, token);
                Notify(); Acknowledge(config);
                break;
            default:
                throw ClipboardException.InvalidEnvelope();
        }
    }

    internal async Task Receive(EventRow row, bool live, bool snapshot, double deadline, Identity config, CancellationToken token)
    {
        await _receiveLock.WaitAsync(token);
        try
        {
            if (!snapshot && row.Seq <= State.Cursor) return;
            var e = row.Envelope;
            if (e.Group != config.Group) throw ClipboardException.InvalidEnvelope();
            var payload = SyncCrypto.Open(e, config.Key);
            if (e.Kind == "order")
            {
                // The group's pin order: kept and applied when newer than the one this PC knows.
                if (_identity?.Group != config.Group) return;
                var incoming = new PinOrder { Clock = e.Clock, Origin = e.Origin, List = payload.Order! };
                Commit(s =>
                {
                    s.Clock = Math.Max(s.Clock, e.Clock);
                    if (s.Enabled && (s.Order is null || incoming.IsNewerThan(s.Order))) { s.Order = incoming; s.ApplyGroupOrder(incoming.List); }
                    if (!snapshot) s.Cursor = Math.Max(s.Cursor, row.Seq);
                });
                return;
            }
            if (e.Kind == "delete")
            {
                // Deleted on every device (from the website). Pins stay, and so does what is on the clipboard now.
                if (_identity?.Group != config.Group) return;
                Commit(s =>
                {
                    s.Clock = Math.Max(s.Clock, e.Clock);
                    if (s.Enabled) s.DeleteEverywhere(e.Clip, payload.Text, payload.Sha256, row.Time ?? 0);
                    if (!snapshot) s.Cursor = Math.Max(s.Cursor, row.Seq);
                });
                _store.PruneImages();
                return;
            }
            var clipboardAtReceipt = _clipboard.Version;
            var remoteCopy = e.Kind == "copy" && e.Origin != config.Id;
            var pin = new PinVersion { Clock = e.Clock, Pinned = e.Kind == "pin", Origin = e.Origin };
            var needsPin = e.Kind == "pin" && (!State.Pins.TryGetValue(e.Clip, out var old) || pin.IsNewerThan(old));
            byte[]? imageBytes = null;
            if (payload.Image is { } image && (remoteCopy || needsPin))
            {
                imageBytes = await DownloadImage(image, config, token);
                // An expired or unreadable image can't become a clip; skip it so the cursor still moves on.
                if (imageBytes is null) { if (!snapshot) Commit(s => s.Cursor = Math.Max(s.Cursor, row.Seq)); return; }
            }
            token.ThrowIfCancellationRequested();
            if (_identity?.Group != config.Group || !State.Enabled) return;
            var fresh = live && (payload.Image is null || Ids.MonotonicMs() <= deadline);
            var version = _clipboard.Version;
            var apply = remoteCopy && State.AutoClipboard && version == clipboardAtReceipt && version == _observed
                && SyncPolicy.Apply(fresh, _clipboard.Available, e.Clock, e.Origin, State.ClipboardClock, State.ClipboardOrigin, _localAt, Ids.MonotonicMs());
            Commit(s =>
            {
                s.Clock = Math.Max(s.Clock, e.Clock);
                if (e.Kind != "copy") s.ApplyPin(e, payload, arrange: true, copiedAt: row.Time ?? 0);
                else if (remoteCopy) s.Insert(e.Clip, payload.Text, payload.Name, payload.Image, copiedAt: row.Time ?? 0);
                if (!snapshot) s.Cursor = Math.Max(s.Cursor, row.Seq);
            });
            var written = apply && (payload.Image is null ? _clipboard.WriteText(payload.Text) : _clipboard.WriteImage(imageBytes!, payload.Image.Mime));
            if (written)
            {
                _observed = _clipboard.Version;
                Commit(s => { s.ClipboardClock = e.Clock; s.ClipboardOrigin = e.Origin; });
                Status = "Ready to paste · from " + payload.Name;
            }
            else if (remoteCopy) Status = live ? "Received · saved to history" : "History caught up";
            if (payload.Image is not null) _store.PruneImages();
        }
        finally { _receiveLock.Release(); }
    }

    private async Task<byte[]?> DownloadImage(ImageInfo image, Identity config, CancellationToken token)
    {
        if (_store.HasImage(image)) return _store.ImageData(image);
        Status = "Receiving image…"; Notify();
        using var response = await _http.SendAsync(Request(HttpMethod.Get, "/v1/images/" + image.Blob, config), HttpCompletionOption.ResponseHeadersRead, token);
        if (response.StatusCode == HttpStatusCode.NotFound) return null;
        if (response.StatusCode != HttpStatusCode.OK) throw ClipboardException.Relay((int)response.StatusCode, "image_download");
        byte[] encrypted;
        try { encrypted = await ReadLimited(response, image.Size + 28, token); }
        catch (ClipboardException) { return null; }
        try
        {
            var plain = SyncCrypto.OpenImage(encrypted, image, config.Group, config.Key);
            _store.SaveImage(plain, image);
            return plain;
        }
        catch (ClipboardException) { return null; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            // Pictures can't be saved on this PC (the images folder is missing or refused): this one is skipped like an
            // expired one, so the text behind it still arrives instead of waiting on it at every reconnect.
            Status = "A picture couldn't be saved on this PC · text still syncs"; Notify();
            return null;
        }
    }

    private void Acknowledge(Identity config)
    {
        var cursor = State.Cursor;
        _ = Task.Run(async () =>
        {
            try { await Send(Request(HttpMethod.Post, "/v1/ack", config, body: new Dictionary<string, long> { ["cursor"] = cursor }), CancellationToken.None); }
            catch (Exception) { /* The next acknowledgement covers it. */ }
        });
    }

    public void Stop() { _stopped = true; Disconnect(); }

    public void Dispose() { Stop(); _http.Dispose(); _receiveLock.Dispose(); }
}
