using System.Text.Json;
using System.Text.Json.Nodes;
using Clipboard.Windows.Core;

namespace Clipboard.Windows.Tests;

/// <summary>
/// Plain checks with no test framework, like FoldBridge's. `dotnet run` runs them all;
/// `dotnet run -- e2e BASE INVITE_FILE` joins a local relay for relay-e2e.mjs.
/// </summary>
internal static class Program
{
    private static int _passed, _failed;

    private static async Task<int> Main(string[] args)
    {
        if (args.Length >= 3 && args[0] == "e2e") return await EndToEnd.Run(args[1], args[2]);
        var checks = typeof(Checks).GetMethods(System.Reflection.BindingFlags.Public | System.Reflection.BindingFlags.Static);
        foreach (var check in checks.OrderBy(m => m.MetadataToken))
        {
            try
            {
                var result = check.Invoke(null, null);
                if (result is Task task) await task;
                _passed++; Console.WriteLine("PASS " + check.Name);
            }
            catch (Exception error)
            {
                _failed++;
                var inner = error is System.Reflection.TargetInvocationException { InnerException: { } e } ? e : error;
                Console.WriteLine("FAIL " + check.Name + ": " + inner.Message);
            }
        }
        Console.WriteLine($"{_passed} passed, {_failed} failed");
        return _failed == 0 ? 0 : 1;
    }
}

internal static class Assert
{
    public static void True(bool value, string what) { if (!value) throw new Exception(what); }
    public static void Equal<T>(T expected, T actual, string what) { if (!EqualityComparer<T>.Default.Equals(expected, actual)) throw new Exception($"{what}: expected {expected}, got {actual}"); }
    public static void Throws(Action action, string what)
    {
        try { action(); } catch (ClipboardException) { return; }
        throw new Exception(what + " did not throw");
    }
}

/// <summary>A clipboard in memory. Version moves on every write, as Windows' sequence number does.</summary>
internal sealed class FakeClipboard : IClipboardPort
{
    public long Version { get; set; } = 1;
    public bool Available { get; set; } = true;
    public string? Text;
    public byte[]? Image;
    public int Writes;
    public bool WriteText(string text) { Text = text; Image = null; Version++; Writes++; return true; }
    public bool WriteImage(byte[] data, string mime) { Image = data; Text = null; Version++; Writes++; return true; }
    /// <summary>Someone copies in another app.</summary>
    public void External(string text) { Text = text; Version++; }
}

internal static class Rig
{
    public static readonly string Key = SyncCrypto.Encode(Enumerable.Range(0, 32).Select(i => (byte)i).ToArray());
    public const string Group = "00000000-0000-4000-8000-000000000001";
    public const string Me = "00000000-0000-4000-8000-0000000000aa";
    public const string Phone = "00000000-0000-4000-8000-0000000000bb";
    public const string Mac = "00000000-0000-4000-8000-0000000000cc";

    public static (SyncClient Client, FakeClipboard Board, Identity Config, string Dir) Client()
    {
        var dir = Path.Combine(Path.GetTempPath(), "clipwin-" + Guid.NewGuid().ToString("N"));
        var vault = new MemoryVault();
        var config = new Identity { Url = "http://127.0.0.1:1", Group = Group, Key = Key, Id = Me, Token = SyncCrypto.Token(), Name = "Office PC", Pending = false };
        vault.Save(config);
        var store = new DiskStore(dir);
        store.Update(s => s.Enabled = true);
        var board = new FakeClipboard();
        return (new SyncClient(store, vault, board), board, config, dir);
    }

    public static Envelope Text(string text, string origin = Phone, string kind = "copy", long clock = 5, string? clip = null, string? label = null, string name = "Pixel") =>
        SyncCrypto.Seal(new Payload { Text = text, Name = name, Label = label },
            new Envelope { V = 1, Group = Group, Id = Ids.New(), Origin = origin, Clip = clip ?? Ids.New(), Kind = kind, Clock = clock }, Key);

    /// <summary>The group's pin order, as a phone or the Mac sends it.</summary>
    public static Envelope Order(List<string> order, long clock, string origin = Phone) =>
        SyncCrypto.Seal(new Payload { Text = "", Name = "Pixel", Order = order },
            new Envelope { V = 4, Group = Group, Id = Ids.New(), Origin = origin, Clip = Group, Kind = "order", Clock = clock }, Key);

    public static Envelope Delete(string clip, string text, string? sha256 = null, long clock = 50) =>
        SyncCrypto.Seal(new Payload { Text = text, Name = "Chrome", Sha256 = sha256 },
            new Envelope { V = 5, Group = Group, Id = Ids.New(), Origin = Mac, Clip = clip, Kind = "delete", Clock = clock }, Key);

    public static string Pins(StoreState state) => string.Join(",", state.PinnedInOrder().Select(c => c.Text));
}

public static class Checks
{
    private static JsonNode Fixture() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "image-wire.json")))!;

    public static void SharedFixtureEnvelopeOpens()
    {
        var f = Fixture();
        var envelope = f["envelope"].Deserialize<Envelope>()!;
        var payload = SyncCrypto.Open(envelope, f["key"]!.GetValue<string>());
        Assert.Equal(f["image"]!["sha256"]!.GetValue<string>(), payload.Image!.Sha256, "image sha");
        Assert.Equal(f["image"]!["blob"]!.GetValue<string>(), payload.Image.Blob, "blob");
        Assert.Equal("", payload.Text, "image clips carry no text");
    }

    public static void SharedFixtureImageDecrypts()
    {
        var f = Fixture();
        var info = f["image"].Deserialize<ImageInfo>()!;
        var plain = SyncCrypto.OpenImage(SyncCrypto.Decode(f["encrypted"]!.GetValue<string>())!, info, f["group"]!.GetValue<string>(), f["key"]!.GetValue<string>());
        Assert.True(plain.SequenceEqual(SyncCrypto.Decode(f["png"]!.GetValue<string>())!), "decrypted bytes match the PNG");
        ImageProbe.Validate(plain, info);
        var resealed = SyncCrypto.SealImage(plain, info, f["group"]!.GetValue<string>(), f["key"]!.GetValue<string>(), SyncCrypto.Decode(f["encrypted"]!.GetValue<string>())![..12]);
        Assert.Equal(f["encrypted"]!.GetValue<string>(), SyncCrypto.Encode(resealed), "same nonce gives the fixture's bytes");
    }

    public static void TamperedEnvelopesAreRejected()
    {
        var e = Rig.Text("hello");
        Assert.Equal("hello", SyncCrypto.Open(e, Rig.Key).Text, "round trip");
        var clock = Rig.Text("hello"); clock.Clock = 6;
        Assert.Throws(() => SyncCrypto.Open(new Envelope { V = e.V, Group = e.Group, Id = e.Id, Origin = e.Origin, Clip = e.Clip, Kind = e.Kind, Clock = e.Clock + 1, Nonce = e.Nonce, Data = e.Data }, Rig.Key), "changed clock");
        var data = SyncCrypto.Decode(e.Data)!; data[0] ^= 1;
        Assert.Throws(() => SyncCrypto.Open(new Envelope { V = e.V, Group = e.Group, Id = e.Id, Origin = e.Origin, Clip = e.Clip, Kind = e.Kind, Clock = e.Clock, Nonce = e.Nonce, Data = SyncCrypto.Encode(data) }, Rig.Key), "flipped byte");
        Assert.Throws(() => SyncCrypto.Open(e, SyncCrypto.Token()), "wrong key");
        Assert.Equal("ü 中文 🎉", SyncCrypto.Open(Rig.Text("ü 中文 🎉"), Rig.Key).Text, "unicode");
    }

    public static void InvitationsAreChecked()
    {
        string Code(object o) => "clipboard://pair#" + SyncCrypto.Encode(JsonSerializer.SerializeToUtf8Bytes(o));
        var good = new { v = 1, url = "https://relay.example.workers.dev", group = Rig.Group, key = Rig.Key, invite = Ids.New(), secret = SyncCrypto.Token(), expires = Ids.WallMs() + 60_000 };
        Assert.Equal(Rig.Group, Invitation.Parse(Code(good)).Group, "valid code");
        Assert.Equal(Rig.Group, Invitation.Parse("  " + Code(good) + "\n").Group, "pasted with spaces");
        Assert.Throws(() => Invitation.Parse(Code(good with { expires = Ids.WallMs() - 1 })), "expired");
        Assert.Throws(() => Invitation.Parse(Code(good with { url = "http://relay.example.workers.dev" })), "plain http");
        Assert.Throws(() => Invitation.Parse(Code(good with { url = "https://relay.example.workers.dev/x" })), "path");
        Assert.Throws(() => Invitation.Parse(Code(good with { url = "https://u:p@relay.example.workers.dev" })), "credentials in url");
        Assert.Throws(() => Invitation.Parse(Code(good with { key = "short" })), "short key");
        Assert.Throws(() => Invitation.Parse("hello"), "junk");
        Assert.Throws(() => Invitation.Parse(Code(good with { url = "http://127.0.0.1:8787" })), "local without permission");
        Assert.Equal(Rig.Group, Invitation.Parse(Code(good with { url = "http://127.0.0.1:8787" }), allowLocal: true).Group, "local for tests");
    }

    public static void HistoryKeepsPinsAndCaps()
    {
        var s = new StoreState();
        for (var i = 0; i < 510; i++) s.Clips.Add(new Clip { Id = Ids.New(), Text = "t" + i, Time = 1000 + i });
        s.Clips[0].LocalPinned = true; // the oldest
        s.Trim();
        Assert.Equal(501, s.Clips.Count, "500 ordinary plus the pin");
        Assert.True(s.Clips.Any(c => c.Text == "t0"), "pin kept although oldest");
        s.KeepDays = 1;
        s.Trim(now: 1000 + 86_400_000L + 600);
        Assert.Equal(1, s.Clips.Count, "only the pin outlives a day");
        var img = new StoreState { ImageMb = 128 };
        for (var i = 0; i < 20; i++) img.Clips.Add(new Clip { Id = Ids.New(), Time = 1000 + i, Image = new ImageInfo { Blob = Ids.New(), Mime = "image/png", Size = 8 * 1024 * 1024, Sha256 = new string('a', 64), Width = 1, Height = 1 } });
        img.Trim();
        Assert.Equal(16, img.Clips.Count, "128 MB holds sixteen 8 MB images");
    }

    public static void PinsFollowTheNewestVersionAndNames()
    {
        var s = new StoreState();
        var clip = Ids.New();
        var pin = Rig.Text("pinned text", kind: "pin", clock: 5, clip: clip, label: "Standup");
        s.ApplyPin(pin, SyncCrypto.Open(pin, Rig.Key));
        Assert.True(s.Clips.Single().SharedPinned, "pinned");
        Assert.Equal("Standup", s.Clips.Single().Label, "name arrives with the pin");
        var older = Rig.Text("pinned text", kind: "unpin", clock: 4, clip: clip);
        s.ApplyPin(older, SyncCrypto.Open(older, Rig.Key));
        Assert.True(s.Clips.Single().SharedPinned, "older unpin ignored");
        var rename = Rig.Text("pinned text", kind: "pin", clock: 6, clip: clip, label: "");
        s.ApplyPin(rename, SyncCrypto.Open(rename, Rig.Key));
        Assert.Equal(null, s.Clips.Single().Label, "empty name removes it");
        var unpin = Rig.Text("pinned text", kind: "unpin", clock: 7, clip: clip);
        s.ApplyPin(unpin, SyncCrypto.Open(unpin, Rig.Key));
        Assert.True(!s.Clips.Single().Pinned, "newer unpin applies");
        var changed = Rig.Text("other text", kind: "pin", clock: 8, clip: clip);
        Assert.Throws(() => s.ApplyPin(changed, SyncCrypto.Open(changed, Rig.Key)), "same clip id with different text");
    }

    public static void LabelsAreTrimmedTo60()
    {
        Assert.Equal("abc", StoreState.CleanLabel("  abc  "), "trim");
        Assert.Equal(60, StoreState.CleanLabel(new string('x', 80)).Length, "cap");
    }

    public static void ImageProbeReadsJpegAndPng()
    {
        byte[] jpeg = [0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x04, 0x00, 0x00, 0xFF, 0xC0, 0x00, 0x0B, 0x08, 0x01, 0x2C, 0x00, 0xC8, 0x01, 0x01, 0x11, 0x00];
        Assert.Equal(("image/jpeg", 200, 300), ImageProbe.Read(jpeg)!.Value, "jpeg 200x300");
        Assert.Equal(null, ImageProbe.Read([1, 2, 3, 4, 5]), "junk");
    }

    public static async Task LiveCopyLandsOnTheClipboard()
    {
        var (client, board, config, _) = Rig.Client();
        var row = new EventRow { Seq = 1, Envelope = Rig.Text("from phone", clock: 3) };
        await client.Receive(row, live: true, snapshot: false, deadline: 0, config, CancellationToken.None);
        Assert.Equal("from phone", board.Text, "on the clipboard");
        Assert.Equal("Pixel", client.State.Clips.Single().Source, "source");
        Assert.True(!client.State.Clips.Single().Local, "not local");
        Assert.Equal(1L, client.State.Cursor, "cursor moved");
        await client.Receive(row, live: true, snapshot: false, deadline: 0, config, CancellationToken.None);
        Assert.Equal(1, board.Writes, "a replayed event is ignored");
    }

    public static async Task HistoryNeverReplacesTheClipboard()
    {
        var (client, board, config, _) = Rig.Client();
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("old") }, live: false, snapshot: false, 0, config, CancellationToken.None);
        Assert.Equal(null, board.Text, "catch-up only saves");
        Assert.Equal(1, client.State.Clips.Count, "saved to history");
    }

    public static async Task ALocalCopyWinsForAMoment()
    {
        var (client, board, config, _) = Rig.Client();
        board.External("typed here");
        client.LocalText("typed here", board.Version);
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("from phone", clock: 9) }, live: true, snapshot: false, 0, config, CancellationToken.None);
        Assert.Equal("typed here", board.Text, "a copy made here in the last 1.5 s stays");
        Assert.Equal(2, client.State.Clips.Count, "both are in history");
        Assert.True(client.State.Clips.Single(c => c.Text == "typed here").Local, "marked local");
    }

    public static async Task ACopyDuringReceiptIsKept()
    {
        var (client, board, config, _) = Rig.Client();
        board.External("copied but not yet seen");
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("from phone") }, live: true, snapshot: false, 0, config, CancellationToken.None);
        Assert.Equal("copied but not yet seen", board.Text, "an unseen local copy is never overwritten");
    }

    public static async Task OlderGroupCopiesDontOverwriteNewer()
    {
        var (client, board, config, _) = Rig.Client();
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("newer", clock: 10) }, true, false, 0, config, CancellationToken.None);
        await client.Receive(new EventRow { Seq = 2, Envelope = Rig.Text("late older", origin: Rig.Mac, clock: 8, name: "Mac") }, true, false, 0, config, CancellationToken.None);
        Assert.Equal("newer", board.Text, "clock order");
    }

    public static async Task AutoClipboardOffOnlySaves()
    {
        var (client, board, config, _) = Rig.Client();
        client.Settings(s => s.AutoClipboard = false);
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("from phone") }, true, false, 0, config, CancellationToken.None);
        Assert.Equal(null, board.Text, "left alone");
        Assert.Equal(1, client.State.Clips.Count, "saved");
    }

    public static async Task LockedSessionOnlySaves()
    {
        var (client, board, config, _) = Rig.Client();
        board.Available = false;
        await client.Receive(new EventRow { Seq = 1, Envelope = Rig.Text("from phone") }, true, false, 0, config, CancellationToken.None);
        Assert.Equal(null, board.Text, "not written while locked");
    }

    public static async Task PinSnapshotBringsNamedPins()
    {
        var (client, _, config, _) = Rig.Client();
        await client.Receive(new EventRow { Seq = 4, Envelope = Rig.Text("./gradlew build", origin: Rig.Mac, kind: "pin", clock: 2, label: "Build", name: "Mac") }, false, snapshot: true, 0, config, CancellationToken.None);
        var clip = client.State.Clips.Single();
        Assert.True(clip.SharedPinned, "shared pin");
        Assert.Equal("Build", clip.Label, "name");
        Assert.Equal(0L, client.State.Cursor, "a snapshot doesn't move the cursor");
        client.TogglePin(clip);
        Assert.True(client.State.Clips.Single().SharedPinned, "can't unpin a shared pin here");
    }

    public static void LocalPinsAndCopiesStayLocal()
    {
        var (client, board, _, _) = Rig.Client();
        board.External("secret office text");
        client.LocalText("secret office text", board.Version);
        var clip = client.State.Clips.Single();
        client.TogglePin(clip);
        Assert.True(client.State.Clips.Single().LocalPinned, "pinned here");
        Assert.True(client.Copy(client.State.Clips.Single()), "copied back");
        client.Remove(client.State.Clips.Single());
        Assert.Equal(1, client.State.Clips.Count, "a pinned clip can't be removed");
        lock (client.RequestLog) Assert.Equal(0, client.RequestLog.Count, "no request was made at all");
    }

    public static void KeepLocalOffSkipsLocalCopies()
    {
        var (client, board, _, _) = Rig.Client();
        client.Settings(s => s.KeepLocal = false);
        board.External("x");
        client.LocalText("x", board.Version);
        Assert.Equal(0, client.State.Clips.Count, "not kept");
    }

    public static async Task PinOrderFromTheGroupArrangesPins()
    {
        var (client, board, config, dir) = Rig.Client();
        string a = Ids.New(), b = Ids.New(), c = Ids.New(), d = Ids.New();
        long seq = 0;
        async Task Get(Envelope e, bool snapshot = false) => await client.Receive(new EventRow { Seq = ++seq, Envelope = e }, false, snapshot, 0, config, CancellationToken.None);
        await Get(Rig.Text("A", kind: "pin", clock: 1, clip: a));
        await Get(Rig.Text("B", kind: "pin", clock: 2, clip: b));
        await Get(Rig.Text("C", kind: "pin", clock: 3, clip: c));
        Assert.Equal("C,B,A", Rig.Pins(client.State), "new pins on top, as on the phones");
        board.External("mine"); client.LocalText("mine", board.Version);
        client.TogglePin(client.State.Clips.First(x => x.Text == "mine"));
        Assert.Equal("mine,C,B,A", Rig.Pins(client.State), "this PC's own pin starts on top");
        await Get(Rig.Order([a, Ids.New(), b, c], 10));
        Assert.Equal("mine,A,B,C", Rig.Pins(client.State), "shared pins take the group's order around this PC's own pin");
        await Get(Rig.Order([c, b, a], 5));
        Assert.Equal("mine,A,B,C", Rig.Pins(client.State), "an older order arriving late changes nothing");
        await Get(Rig.Order([b, d, a, c], 20), snapshot: true);
        Assert.Equal("mine,B,A,C", Rig.Pins(client.State), "the saved order sent on connecting applies");
        await Get(Rig.Text("D", kind: "pin", clock: 21, clip: d));
        Assert.Equal("B,mine,D,A,C", Rig.Pins(client.State), "a pin arriving after the order takes its place in it");
        Assert.Equal("B,mine,D,A,C", Rig.Pins(new DiskStore(dir).State), "the order survives a restart");
        await Get(Rig.Text("A", kind: "unpin", clock: 22, clip: a));
        Assert.Equal("B,mine,D,C", Rig.Pins(client.State), "an unpin leaves the rest in order");
        string f = Ids.New(), g = Ids.New();
        await Get(Rig.Text("G", kind: "pin", clock: 31, clip: g));
        await Get(Rig.Text("F", kind: "pin", clock: 30, clip: f));
        await Get(Rig.Order([b, d, c], 32));
        Assert.Equal("G,F,B,mine,D,C", Rig.Pins(client.State), "pins the order doesn't name come first, newest by the group's clock");
        lock (client.RequestLog) Assert.Equal(0, client.RequestLog.Count, "this PC never sends anything");
    }

    public static void PinOrderIsOnlyAnOrder()
    {
        var order = Rig.Order(Enumerable.Range(0, SyncCrypto.MaxOrder).Select(_ => Ids.New()).ToList(), 3);
        Assert.True(order.Data.Length <= 45000, "500 pins fit the relay's limit");
        Assert.Equal(SyncCrypto.MaxOrder, SyncCrypto.Open(order, Rig.Key).Order!.Count, "opens");
        var moved = order.Copy(); moved.Kind = "pin";
        Assert.Throws(() => SyncCrypto.Open(moved, Rig.Key), "an order can't pose as a pin");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "", Name = "Pixel", Order = [Ids.New()] }, new Envelope { V = 1, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Ids.New(), Kind = "copy", Clock = 1 }, Rig.Key), "an order in a copy");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "", Name = "Pixel", Order = ["../x"] }, new Envelope { V = 4, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Rig.Group, Kind = "order", Clock = 1 }, Rig.Key), "an order naming something else");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "", Name = "Pixel" }, new Envelope { V = 4, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Rig.Group, Kind = "order", Clock = 1 }, Rig.Key), "an order without a list");
    }

    public static void StateSurvivesARestart()
    {
        var (client, board, _, dir) = Rig.Client();
        board.External("keep me");
        client.LocalText("keep me", board.Version);
        var reopened = new DiskStore(dir);
        Assert.Equal("keep me", reopened.State.Clips.Single().Text, "saved to disk");
    }

    /// <summary>A save cut off by a power loss (seen 2026-12-09 on the Windows laptop: the file was all zero bytes and the
    /// app never started): the backup is used, or a fresh start that still syncs; the unreadable file is kept.</summary>
    /// <summary>Deleted on every device from the website: the clip and its unpinned twins leave, live or caught up; pins,
    /// the clipboard and copies made after the deletion stay, judged by the relay's time, not by when this PC saw them.</summary>
    public static async Task WebsiteDeletionsApply()
    {
        var (client, board, config, dir) = Rig.Client();
        long now = Ids.WallMs(), seq = 0;
        Task Get(Envelope e, long time, bool snapshot = false) => client.Receive(new EventRow { Seq = ++seq, Envelope = e, Time = time }, false, snapshot, 0, config, CancellationToken.None);
        string a = Ids.New(), pinned = Ids.New();
        await Get(Rig.Text("delete me", clip: a), now - 5000);
        await Get(Rig.Text("keep me"), now - 5000);
        await Get(Rig.Text("pinned stays", clip: pinned), now - 5000);
        await Get(Rig.Text("pinned stays", clip: pinned, kind: "pin", clock: 6), now - 4000);
        board.External("delete me"); client.LocalText("delete me", board.Version);
        var clipboard = board.Version;
        await Get(Rig.Delete(a, "delete me"), Ids.WallMs());
        Assert.True(!client.State.Clips.Any(c => c.Text == "delete me"), "the clip and the same text copied here both go");
        Assert.Equal(clipboard, board.Version, "the clipboard is left alone");
        Assert.True(client.State.Clips.Any(c => c.Text == "keep me"), "others stay");
        await Get(Rig.Delete(pinned, "pinned stays"), now);
        Assert.True(client.State.Clips.Any(c => c.Text == "pinned stays" && c.Pinned), "pins stay");
        board.External("copied 30 s after"); client.LocalText("copied 30 s after", board.Version);
        await Get(Rig.Delete(Ids.New(), "copied 30 s after"), Ids.WallMs() - 30_000);
        Assert.True(client.State.Clips.Any(c => c.Text == "copied 30 s after"), "a copy made 30 s after the deletion stays");
        string away = Ids.New(); long t0 = now - 180_000;
        await Get(Rig.Text("pinned while away", clip: away, kind: "pin", clock: 20), t0);
        await Get(Rig.Text("pinned while away", clip: away, kind: "unpin", clock: 21), t0 + 10_000);
        await Get(Rig.Delete(away, "pinned while away", clock: 22), t0 + 60_000);
        Assert.True(!client.State.Clips.Any(c => c.Text == "pinned while away"), "pinned, unpinned and deleted while away: gone after the catch-up");
        Assert.Equal(seq, client.State.Cursor, "the cursor moves past deletions");
        Assert.True(!new DiskStore(dir).State.Clips.Any(c => c.Text == "delete me" || c.Text == "pinned while away"), "and it lasts after a restart");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "x", Name = "n", Sha256 = new string('a', 64) }, new Envelope { V = 1, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Mac, Clip = Ids.New(), Kind = "copy", Clock = 1 }, Rig.Key), "a checksum outside a deletion");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "x", Name = "n", Label = "l" }, new Envelope { V = 5, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Mac, Clip = Ids.New(), Kind = "delete", Clock = 1 }, Rig.Key), "a deletion with a name");
        Assert.Throws(() => SyncCrypto.Seal(new Payload { Text = "x", Name = "n" }, new Envelope { V = 1, Group = Rig.Group, Id = Ids.New(), Origin = Rig.Mac, Clip = Ids.New(), Kind = "delete", Clock = 1 }, Rig.Key), "a deletion outside version 5");
    }

    /// <summary>With no usable images folder, a picture is skipped and the text after it still arrives (review 2026-12-09).
    /// The picture is served by a small local stand-in for the relay.</summary>
    public static async Task APictureThatCantBeSavedNeverHoldsUpText()
    {
        var fixture = Fixture();
        var image = JsonSerializer.Deserialize<ImageInfo>(fixture["image"]!.ToJsonString())!;
        var encrypted = SyncCrypto.Decode(fixture["encrypted"]!.GetValue<string>())!;
        var listener = new System.Net.HttpListener(); var port = new Random().Next(20000, 60000);
        listener.Prefixes.Add($"http://127.0.0.1:{port}/"); listener.Start();
        _ = Task.Run(async () => { while (listener.IsListening) { try { var c = await listener.GetContextAsync(); c.Response.StatusCode = 200; await c.Response.OutputStream.WriteAsync(encrypted); c.Response.Close(); } catch { break; } } });
        try
        {
            var dir = Path.Combine(Path.GetTempPath(), "clipwin-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(dir); File.WriteAllText(Path.Combine(dir, "images"), "a file where the folder should be");
            var vault = new MemoryVault();
            var config = new Identity { Url = $"http://127.0.0.1:{port}", Group = fixture["group"]!.GetValue<string>(), Key = fixture["key"]!.GetValue<string>(), Id = Rig.Me, Token = SyncCrypto.Token(), Name = "Office PC", Pending = false };
            vault.Save(config);
            var store = new DiskStore(dir); store.Update(s => s.Enabled = true);
            var client = new SyncClient(store, vault, new FakeClipboard());
            var picture = SyncCrypto.Seal(new Payload { Text = "", Name = "Pixel", Image = image }, new Envelope { V = 2, Group = config.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Ids.New(), Kind = "copy", Clock = 5, Blob = image.Blob }, config.Key);
            var text = SyncCrypto.Seal(new Payload { Text = "after the picture", Name = "Pixel" }, new Envelope { V = 1, Group = config.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Ids.New(), Kind = "copy", Clock = 6 }, config.Key);
            await client.Receive(new EventRow { Seq = 1, Envelope = picture, Time = Ids.WallMs() }, false, false, 0, config, CancellationToken.None);
            await client.Receive(new EventRow { Seq = 2, Envelope = text, Time = Ids.WallMs() }, false, false, 0, config, CancellationToken.None);
            Assert.Equal(2L, client.State.Cursor, "the cursor moved past the picture");
            Assert.True(client.State.Clips.Any(c => c.Text == "after the picture"), "the text behind it arrived");
            // A website deletion in a catch-up snapshot, then text: the image clean-up after it must not throw either.
            var gone = SyncCrypto.Seal(new Payload { Text = "after the picture", Name = "Chrome" }, new Envelope { V = 5, Group = config.Group, Id = Ids.New(), Origin = Rig.Mac, Clip = Ids.New(), Kind = "delete", Clock = 7 }, config.Key);
            await client.Receive(new EventRow { Seq = 1, Envelope = gone, Time = Ids.WallMs() }, false, true, 0, config, CancellationToken.None);
            var later = SyncCrypto.Seal(new Payload { Text = "after the deletion", Name = "Pixel" }, new Envelope { V = 1, Group = config.Group, Id = Ids.New(), Origin = Rig.Phone, Clip = Ids.New(), Kind = "copy", Clock = 8 }, config.Key);
            await client.Receive(new EventRow { Seq = 3, Envelope = later, Time = Ids.WallMs() }, false, false, 0, config, CancellationToken.None);
            Assert.True(!client.State.Clips.Any(c => c.Text == "after the picture") && client.State.Clips.Any(c => c.Text == "after the deletion") && client.State.Cursor == 3, "a deletion snapshot and the text after it go through");
            client.Dispose();
        }
        finally { listener.Stop(); }
    }

    /// <summary>An images folder deleted while the app runs is made again for the next picture.</summary>
    public static void AMissingImagesFolderComesBack()
    {
        var fixture = Fixture();
        var image = JsonSerializer.Deserialize<ImageInfo>(fixture["image"]!.ToJsonString())!;
        var dir = Path.Combine(Path.GetTempPath(), "clipwin-" + Guid.NewGuid().ToString("N"));
        var store = new DiskStore(dir);
        Directory.Delete(Path.Combine(dir, "images"), true);
        store.SaveImage(SyncCrypto.Decode(fixture["png"]!.GetValue<string>())!, image);
        Assert.True(store.HasImage(image), "saved into a fresh images folder");
    }

    /// <summary>The website's own sealed envelopes (test-fixtures/web-envelopes.json) open here.</summary>
    public static void WebsiteEnvelopesOpen()
    {
        var fixture = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "web-envelopes.json")))!;
        var key = fixture["key"]!.GetValue<string>();
        Envelope Env(string name) => JsonSerializer.Deserialize<Envelope>(fixture[name]!.ToJsonString())!;
        Assert.Equal("From the browser नमस्ते 🌍\nline 2", SyncCrypto.Open(Env("copy"), key).Text, "a copy");
        Assert.Equal("Named in browser", SyncCrypto.Open(Env("pin"), key).Label, "a named pin");
        Assert.Equal(new string('a', 64), SyncCrypto.Open(Env("del"), key).Sha256, "a deletion");
    }

    /// <summary>A paired PC whose save was lost (it starts paused) syncs again by itself: nothing here pauses sync.</summary>
    public static void APairedPcNeverStaysPaused()
    {
        var (client, _, _, _) = Rig.Client();
        var dir = Path.Combine(Path.GetTempPath(), "clipwin-" + Guid.NewGuid().ToString("N"));
        var vault = new MemoryVault(); vault.Save(new Identity { Url = "http://127.0.0.1:1", Group = Rig.Group, Key = Rig.Key, Id = Rig.Me, Token = SyncCrypto.Token(), Name = "Office PC", Pending = false });
        var paused = new SyncClient(new DiskStore(dir), vault, new FakeClipboard());
        paused.Connect();
        Assert.True(paused.State.Enabled, "sync is on again");
        Assert.True(paused.Status != "Sync paused", "and it doesn't say paused");
        paused.Dispose(); client.Dispose();
    }

    public static void AnUnreadableSaveNeverStopsTheApp()
    {
        var (client, board, _, dir) = Rig.Client();
        board.External("first"); client.LocalText("first", board.Version);
        board.External("second"); client.LocalText("second", board.Version);
        var file = Path.Combine(dir, "clipboard-state.json");
        File.WriteAllBytes(file, new byte[4096]);
        var fromBackup = new DiskStore(dir);
        Assert.True(fromBackup.Recovered is not null, "says it recovered");
        Assert.True(fromBackup.State.Clips.Any(c => c.Text == "first"), "the backup's history is back");
        Assert.True(Directory.GetFiles(dir, "clipboard-state.unreadable-*").Length == 1, "the zeroed file is kept aside");
        fromBackup.Update(s => s.KeepDays = 7);
        Assert.Equal(7, new DiskStore(dir).State.KeepDays, "and it saves normally again");
        File.WriteAllBytes(file, new byte[4096]); File.WriteAllBytes(file + ".bak", Array.Empty<byte>());
        var fresh = new DiskStore(dir);
        Assert.True(fresh.Recovered is not null && fresh.State.Clips.Count == 0, "both unreadable: starts empty");
        Assert.True(fresh.State.Enabled, "still syncing, so it catches up from the relay");
        // Valid JSON that is still wrong is unreadable too, and the good backup survives the repair.
        foreach (var wrong in new[] { "{\"clips\":null}", "{\"clips\":[null]}", "{\"pins\":{\"x\":null}}", "null", "" })
        {
            var d = Path.Combine(Path.GetTempPath(), "clipwin-" + Guid.NewGuid().ToString("N"));
            var good = new DiskStore(d); good.Update(s => { s.Enabled = true; s.KeepDays = 30; }); good.Update(s => s.KeepDays = 90);
            File.WriteAllText(Path.Combine(d, "clipboard-state.json"), wrong);
            var back = new DiskStore(d);
            Assert.True(back.Recovered is not null && back.State.KeepDays == 30, "recovered from the backup: " + wrong);
            back.Update(s => s.KeepDays = 7);
            Assert.Equal(30, JsonSerializer.Deserialize<StoreState>(File.ReadAllBytes(Path.Combine(d, "clipboard-state.json.bak")))!.KeepDays, "the backup is still the good one after the next save: " + wrong);
        }
        var clean = Path.Combine(Path.GetTempPath(), Ids.New());
        Assert.True(new DiskStore(clean).Recovered is null && !new DiskStore(clean).State.Enabled, "a first start is not a recovery");
    }
}
