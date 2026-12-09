using System.Text.Json;
using System.Text.Json.Serialization;

namespace Clipboard.Windows.Core;

public sealed class Clip
{
    [JsonPropertyName("id")] public string Id { get; set; } = "";
    [JsonPropertyName("text")] public string Text { get; set; } = "";
    [JsonPropertyName("time")] public long Time { get; set; }
    /// <summary>When it was last copied: the relay's time for a copy that came through it, this PC's for its own. What a
    /// website deletion is judged by (a copy made after it stays); never the order shown. Unset on older saves.</summary>
    [JsonPropertyName("copiedAt"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? CopiedAt { get; set; }
    /// <summary>The device it came from, by name.</summary>
    [JsonPropertyName("source")] public string Source { get; set; } = "";
    /// <summary>Copied on this PC. Local clips never leave it.</summary>
    [JsonPropertyName("local")] public bool Local { get; set; }
    [JsonPropertyName("localPinned")] public bool LocalPinned { get; set; }
    /// <summary>Pinned by the group. This PC can't change a shared pin, since it never sends.</summary>
    [JsonPropertyName("sharedPinned")] public bool SharedPinned { get; set; }
    [JsonPropertyName("image"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public ImageInfo? Image { get; set; }
    [JsonPropertyName("label"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Label { get; set; }
    /// <summary>Place among the pins, lowest first; a new pin starts at the top. Unset (saved before ordering) counts as
    /// 0, so those keep their newest-first order. Shared pins follow the group's order; this PC's own stay put.</summary>
    [JsonPropertyName("pinRank"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public long? PinRank { get; set; }

    [JsonIgnore] public bool Pinned => LocalPinned || SharedPinned;

    public Clip Copy() => (Clip)MemberwiseClone();
}

public static class HistoryLimits
{
    public static readonly (int Days, string Label)[] KeepDays = [(0, "Forever"), (365, "1 year"), (90, "3 months"), (30, "1 month"), (7, "1 week"), (1, "1 day")];
    public static readonly (int Mb, string Label)[] ImageMb = [(128, "128 MB"), (256, "256 MB"), (512, "512 MB"), (1024, "1 GB")];
    public const int DefaultImageMb = 256;
    public static bool Shorter(int current, int next) => next != 0 && (current == 0 || next < current);
}

/// <summary>Everything this PC keeps, saved as one JSON file. History is plaintext, like any clipboard manager.</summary>
public sealed class StoreState
{
    [JsonPropertyName("clips")] public List<Clip> Clips { get; set; } = [];
    [JsonPropertyName("pins")] public Dictionary<string, PinVersion> Pins { get; set; } = [];
    [JsonPropertyName("cursor")] public long Cursor { get; set; }
    [JsonPropertyName("clock")] public long Clock { get; set; }
    /// <summary>The group clock and origin of the last received copy put on the Windows clipboard.</summary>
    [JsonPropertyName("clipboardClock")] public long ClipboardClock { get; set; }
    [JsonPropertyName("clipboardOrigin")] public string ClipboardOrigin { get; set; } = "";
    [JsonPropertyName("enabled")] public bool Enabled { get; set; }
    /// <summary>Put a fresh copy from another device straight onto the Windows clipboard.</summary>
    [JsonPropertyName("autoClipboard")] public bool AutoClipboard { get; set; } = true;
    /// <summary>Keep copies made on this PC in its history (they are never sent).</summary>
    [JsonPropertyName("keepLocal")] public bool KeepLocal { get; set; } = true;
    [JsonPropertyName("keepDays")] public int KeepDays { get; set; }
    [JsonPropertyName("imageMb")] public int ImageMb { get; set; } = HistoryLimits.DefaultImageMb;
    [JsonPropertyName("hotkey")] public string Hotkey { get; set; } = "win+alt+v";
    /// <summary>The group's newest pin order this PC knows; null before the first.</summary>
    [JsonPropertyName("order"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public PinOrder? Order { get; set; }

    public StoreState Copy() => JsonSerializer.Deserialize<StoreState>(JsonSerializer.SerializeToUtf8Bytes(this))!;

    public void Trim(long? now = null)
    {
        Clips.Sort((a, b) => b.Time.CompareTo(a.Time));
        long budget = (long)(ImageMb <= 0 ? HistoryLimits.DefaultImageMb : ImageMb) * 1024 * 1024;
        var cutoff = KeepDays > 0 ? (now ?? Ids.WallMs()) - KeepDays * 86_400_000L : long.MinValue;
        int ordinary = 0; long imageBytes = 0;
        Clips.RemoveAll(item =>
        {
            if (item.Pinned) return false;
            var size = item.Image?.Size ?? 0;
            if (item.Time < cutoff || ordinary >= 500 || imageBytes + size > budget) return true;
            ordinary++; imageBytes += size; return false;
        });
    }

    /// <param name="copiedAt">The relay's time of the event it came in (0 when it gave none); null for a copy made here.</param>
    public void Insert(string id, string text, string source, ImageInfo? image = null, bool local = false, long? copiedAt = null)
    {
        var moment = copiedAt ?? Ids.WallMs();
        var existing = Clips.Find(c => c.Id == id);
        if (existing is not null)
        {
            if (existing.Text != text || existing.Image?.Sha256 != image?.Sha256) throw ClipboardException.ChangedClip();
            existing.Source = source; existing.Time = Ids.WallMs(); existing.Image = image; existing.Local = local;
            existing.CopiedAt = Math.Max(existing.CopiedAt ?? 0, moment);
        }
        else Clips.Add(new Clip { Id = id, Text = text, Time = Ids.WallMs(), Source = source, Image = image, Local = local, CopiedAt = moment });
        Trim();
    }

    /// <summary>A clip deleted on every device (from the website): that clip, and any unpinned clip here with the same
    /// text or picture. Pins always stay, and so does a clip copied after the deletion was made (<paramref name="madeAt"/>,
    /// the relay's time), even a second after. True when one left.</summary>
    public bool DeleteEverywhere(string clip, string text, string? sha256, long madeAt)
    {
        return Clips.RemoveAll(c => !c.Pinned && !(madeAt > 0 && (c.CopiedAt ?? c.Time) > madeAt)
            && (c.Id == clip || (text.Length > 0 && c.Image is null && c.Text == text) || (sha256 is not null && c.Image?.Sha256 == sha256))) > 0;
    }

    /// <summary>Pins top first, in their arranged order (the same order as on the phones and the Mac).</summary>
    public static List<Clip> InPinOrder(IEnumerable<Clip> pins) => pins.OrderBy(c => c.PinRank ?? 0).ThenByDescending(c => c.Time).ToList();
    public List<Clip> PinnedInOrder() => InPinOrder(Clips.Where(c => c.Pinned));

    /// <summary>Puts the shared pins this PC has into the group's order. They swap among the places shared pins hold, so
    /// a pin of this PC's own stays where it is. Shared pins the order doesn't name yet come first, newest pin first by the
    /// group's clock (ties by device id), the same on every device. True when one moved.</summary>
    public bool ApplyGroupOrder(List<string> order)
    {
        var place = new Dictionary<string, int>();
        for (var i = 0; i < order.Count; i++) place.TryAdd(order[i], i);
        var pins = PinnedInOrder();
        var slots = Enumerable.Range(0, pins.Count).Where(i => pins[i].SharedPinned).ToList();
        var shared = slots.Select(i => pins[i]).ToList();
        long Clock(Clip c) => Pins.TryGetValue(c.Id, out var v) ? v.Clock : 0;
        string Origin(Clip c) => Pins.TryGetValue(c.Id, out var v) ? v.Origin : "";
        var unnamed = shared.Where(c => !place.ContainsKey(c.Id)).OrderByDescending(Clock).ThenByDescending(Origin, StringComparer.Ordinal);
        var moving = unnamed.Concat(shared.Where(c => place.ContainsKey(c.Id)).OrderBy(c => place[c.Id])).ToList();
        var next = pins.ToList();
        for (var k = 0; k < slots.Count; k++) next[slots[k]] = moving[k];
        var moved = next.Where((c, i) => c.Id != pins[i].Id).Any();
        for (var i = 0; i < next.Count; i++) next[i].PinRank = i;
        return moved;
    }

    /// <summary>The rank that puts a pin above every other pin.</summary>
    private long TopRank(string id) => (Clips.Where(c => c.Pinned && c.Id != id).Select(c => c.PinRank ?? 0).DefaultIfEmpty(1).Min()) - 1;

    /// <summary>Pins or unpins a clip on this PC only; a clip that has just become pinned goes to the top.</summary>
    public void SetLocalPinned(string id, bool value)
    {
        var clip = Clips.Find(c => c.Id == id);
        if (clip is null) return;
        var was = clip.Pinned; clip.LocalPinned = value;
        if (!was && clip.Pinned) clip.PinRank = TopRank(id);
    }

    /// <summary>Applies a pin change. <paramref name="arrange"/>: a pin from the group takes its place in the group's order.</summary>
    public void ApplyPin(Envelope e, Payload payload, bool arrange = false, long? copiedAt = null)
    {
        var version = new PinVersion { Clock = e.Clock, Pinned = e.Kind == "pin", Origin = e.Origin, Named = payload.Label is not null };
        if (Pins.TryGetValue(e.Clip, out var old) && !version.IsNewerThan(old)) return;
        var clip = Clips.Find(c => c.Id == e.Clip);
        if (clip is null && !version.Pinned) { Pins[e.Clip] = version; return; }
        if (clip is not null)
        {
            if (clip.Text != payload.Text || clip.Image?.Sha256 != payload.Image?.Sha256) throw ClipboardException.ChangedClip();
        }
        else
        {
            Insert(e.Clip, payload.Text, payload.Name, payload.Image, copiedAt: copiedAt);
            clip = Clips.Find(c => c.Id == e.Clip);
        }
        if (clip is not null)
        {
            var was = clip.Pinned;
            if (payload.Label is not null) { var label = CleanLabel(payload.Label); clip.Label = label.Length == 0 ? null : label; }
            clip.SharedPinned = version.Pinned;
            if (!was && clip.Pinned) clip.PinRank = TopRank(clip.Id);
        }
        Pins[e.Clip] = version;
        Trim();
        if (arrange && version.Pinned && Order is not null) ApplyGroupOrder(Order.List);
    }

    /// <summary>A name as saved: trimmed and at most 60 characters.</summary>
    public static string CleanLabel(string typed)
    {
        var value = typed.Trim();
        var info = new System.Globalization.StringInfo(value);
        if (info.LengthInTextElements > 60) value = info.SubstringByTextElements(0, 60);
        return value.Trim();
    }

    /// <summary>Leaves the group but keeps history: shared pins become this PC's own pins.</summary>
    public void Detach()
    {
        foreach (var c in Clips) { c.LocalPinned = c.Pinned; c.SharedPinned = false; c.Id = Ids.New(); }
        Pins = []; Order = null; Cursor = 0; Clock = 0; ClipboardClock = 0; ClipboardOrigin = ""; Enabled = false;
    }
}

public interface IIdentityVault
{
    Identity? Load();
    void Save(Identity identity);
    void Clear();
}

public sealed class MemoryVault : IIdentityVault
{
    private Identity? _identity;
    public Identity? Load() => _identity?.Copy();
    public void Save(Identity identity) => _identity = identity.Copy();
    public void Clear() => _identity = null;
}

/// <summary>Keeps <see cref="StoreState"/> and image files in one private folder.</summary>
public sealed class DiskStore
{
    private readonly object _gate = new();
    private readonly string _file;
    private readonly string _images;
    public StoreState State { get; private set; }
    public string Directory { get; }

    public DiskStore(string directory)
    {
        Directory = directory;
        System.IO.Directory.CreateDirectory(directory);
        _images = Path.Combine(directory, "images");
        // Pictures are extra: a folder that can't be made leaves text history working (saving a picture fails alone).
        try { System.IO.Directory.CreateDirectory(_images); } catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        _file = Path.Combine(directory, "clipboard-state.json");
        State = Load(_file) ?? Load(_file + ".bak") ?? Fresh();
        // Repaired at once, without touching the backup: the next ordinary save would otherwise rotate the unreadable
        // file into clipboard-state.json.bak, over the last good copy.
        if (Recovered is not null) Write(State, replaceBackup: false);
    }

    /// <summary>Set when the saved history couldn't be read (a save cut off by a power loss leaves it full of zero
    /// bytes) and this start used the backup or began afresh. The unreadable file is kept beside it.</summary>
    public string? Recovered { get; private set; }

    private static StoreState? Read(string path)
    {
        if (!File.Exists(path)) return null;
        var state = JsonSerializer.Deserialize<StoreState>(Busy(() => File.ReadAllBytes(path))) ?? throw new InvalidDataException("empty");
        // Valid JSON can still be wrong ({"clips":null}, {"clips":[null]}): that is unreadable too, not a crash.
        if (state.Clips is null || state.Pins is null || state.Clips.Any(c => c is null || c.Id is null || c.Text is null || c.Source is null)
            || state.Pins.Values.Any(p => p is null) || state.ClipboardOrigin is null || state.Hotkey is null
            || (state.Order is not null && (state.Order.List is null || state.Order.List.Any(id => id is null))))
            throw new InvalidDataException("incomplete");
        foreach (var clip in state.Clips) clip.Image?.Validate();
        return state;
    }

    /// <summary>A file another program holds for a moment (antivirus, backup, indexing) is waited for, up to about two
    /// seconds; still held, it fails as busy, never as broken, so a good save is never set aside for being locked.</summary>
    public static T Busy<T>(Func<T> work)
    {
        for (var attempt = 0; ; attempt++)
        {
            try { return work(); }
            catch (IOException error) when (attempt < 10 && error is not FileNotFoundException and not DirectoryNotFoundException) { Thread.Sleep(200); }
        }
    }
    public static void Busy(Action work) => Busy(() => { work(); return 0; });

    private StoreState? Load(string path)
    {
        try { return Read(path); }
        catch (Exception error) when (error is JsonException or InvalidDataException or ClipboardException or NotSupportedException)
        {
            var kept = Path.Combine(Directory, $"clipboard-state.unreadable-{DateTime.Now:yyyyMMdd-HHmmss}{Path.GetExtension(path)}");
            // Copied, not moved: the repair right after replaces it anyway, and a copy can't fail half-way into a loss.
            try { File.Copy(path, kept, overwrite: true); } catch (Exception copy) when (copy is IOException or UnauthorizedAccessException) { }
            Recovered = (Recovered is null ? "" : Recovered + "; ") + Path.GetFileName(path) + " was unreadable (" + error.GetType().Name + ")";
            return null;
        }
    }

    /// <summary>Neither the history nor its backup could be read: start empty but still syncing (a paired PC that
    /// stays paused has no way back), and catch up from the relay from the start.</summary>
    private StoreState Fresh() => Recovered is null ? new StoreState() : new StoreState { Enabled = true };

    /// <summary>Applies a change and saves it atomically; the state only changes if the save succeeds.</summary>
    public void Update(Action<StoreState> change)
    {
        lock (_gate)
        {
            var next = State.Copy();
            change(next);
            Write(next, replaceBackup: true);
            State = next;
        }
    }

    /// <summary>On disk before it replaces the old file, and (normally) the old one kept as the backup: a power loss
    /// mid-save leaves one of the two readable.</summary>
    private void Write(StoreState next, bool replaceBackup)
    {
        var temp = _file + ".tmp";
        Busy(() =>
        {
            using var stream = new FileStream(temp, FileMode.Create, FileAccess.Write, FileShare.None);
            stream.Write(JsonSerializer.SerializeToUtf8Bytes(next));
            stream.Flush(flushToDisk: true);
        });
        if (replaceBackup && File.Exists(_file)) Busy(() => File.Replace(temp, _file, _file + ".bak", ignoreMetadataErrors: true));
        else Busy(() => File.Move(temp, _file, overwrite: true));
    }

    public string ImagePath(ImageInfo image) => Path.Combine(_images, image.FileName);

    public byte[] ImageData(ImageInfo image)
    {
        image.Validate();
        var path = ImagePath(image);
        if (!File.Exists(path)) throw ClipboardException.MissingImage();
        var bytes = File.ReadAllBytes(path);
        if (bytes.Length != image.Size || SyncCrypto.Sha256(bytes) != image.Sha256) throw ClipboardException.MissingImage();
        return bytes;
    }

    public bool HasImage(ImageInfo image)
    {
        // A saved picture that can't be read just now (held by another program) counts as missing: it is fetched again.
        try { ImageData(image); return true; } catch (Exception error) when (error is ClipboardException or IOException or UnauthorizedAccessException) { return false; }
    }

    public void SaveImage(byte[] bytes, ImageInfo info)
    {
        ImageProbe.Validate(bytes, info);
        var path = ImagePath(info);
        // A folder removed while the app runs (a clean-up tool) comes back; only one Windows refuses stays a failure.
        System.IO.Directory.CreateDirectory(_images);
        var temp = path + ".tmp";
        File.WriteAllBytes(temp, bytes);
        File.Move(temp, path, overwrite: true);
    }

    /// <summary>Deletes image files no clip refers to any more.</summary>
    /// <summary>Best effort: a missing, refused or busy images folder or file is left for the next time, never an error
    /// (it runs after deletions and pictures, and a throw there would drop the connection before the cursor is saved).</summary>
    public void PruneImages()
    {
        lock (_gate)
        {
            var keep = State.Clips.Where(c => c.Image is not null).Select(c => c.Image!.FileName).ToHashSet();
            string[] files;
            try { files = System.IO.Directory.GetFiles(_images); } catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return; }
            foreach (var path in files)
                if (!keep.Contains(Path.GetFileName(path)))
                    try { File.Delete(path); } catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
    }
}
