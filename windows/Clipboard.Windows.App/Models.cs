using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.CompilerServices;
using System.Text.RegularExpressions;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Clipboard.Windows.Core;

namespace Clipboard.Windows.App;

internal abstract class Observable : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    protected void Set<T>(ref T field, T value, [CallerMemberName] string? name = null)
    {
        if (EqualityComparer<T>.Default.Equals(field, value)) return;
        field = value;
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    protected void Raise(string? name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

internal abstract class Row { }

internal sealed class HeaderRow : Row
{
    public string Title { get; init; } = "";
    public bool First { get; init; }
}

internal sealed class EmptyRow : Row
{
    public string Message { get; init; } = "";
}

internal enum ClipKind { Text, Link, Code, Image }

internal sealed class ClipRow : Row, INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    public Clip Clip { get; init; } = new();
    public ClipKind Kind { get; init; }
    public string? Label => Clip.Label;
    public bool HasLabel => Clip.Label is not null;
    public bool IsImage => Kind == ClipKind.Image;
    public bool IsText => Kind == ClipKind.Text;
    public bool IsLink => Kind == ClipKind.Link;
    public bool IsCode => Kind == ClipKind.Code;
    public string Text { get; init; } = "";
    public string Meta { get; init; } = "";
    public string DeviceKey { get; init; } = "DevOther1";
    public string KindBgKey => Kind + "KindBg";
    public string KindFgKey => Kind + "KindFg";
    public bool Local => Clip.Local;
    public bool Pinned => Clip.Pinned;
    public bool SharedPin => Clip.SharedPinned;
    public string PinTip => Clip.SharedPinned ? "Pinned on your other devices" : Clip.LocalPinned ? "Unpin" : "Pin";
    public ImageSource? Thumbnail { get; init; }
    public string ImageCaption { get; init; } = "";

    private bool _selected;
    public bool Selected
    {
        get => _selected;
        set { if (_selected == value) return; _selected = value; PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Selected))); }
    }
}

internal sealed class ChipItem : Observable
{
    public string Id { get; init; } = "";
    public string Label { get; init; } = "";
    private bool _on;
    public bool On { get => _on; set => Set(ref _on, value); }
}

/// <summary>What the flyout shows. Built from the sync client's state, or from sample data for previews.</summary>
internal sealed class Snapshot
{
    public StoreState State { get; init; } = new();
    public IReadOnlyList<Peer> Peers { get; init; } = [];
    public string MyId { get; init; } = "";
    public string MyName { get; init; } = "";
    public string Status { get; init; } = "";
    public bool Connected { get; init; }
    public bool Paired { get; init; }
    public bool NeedsPairing { get; init; }
    public bool Joining { get; init; }
    public string? Notice { get; init; }
    public Func<ImageInfo, string?> ImagePath { get; init; } = _ => null;
    public long Now { get; init; } = Ids.WallMs();
}

internal static class Format
{
    private static readonly Regex Url = new(@"^https?://\S+$", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    private static readonly Regex CodeHints = new(@"(^\s*(\$|>|#!|\./|sudo |git |adb |npm |dotnet |gradle))|[{};]\s*$|=>|\(\)|::|</?\w+>|^\s*(def|class|function|const|let|var|import|public|private)\b", RegexOptions.Compiled | RegexOptions.Multiline);

    public static ClipKind KindOf(Clip clip)
    {
        if (clip.Image is not null) return ClipKind.Image;
        var t = clip.Text.Trim();
        if (!t.Contains('\n') && Url.IsMatch(t)) return ClipKind.Link;
        return CodeHints.IsMatch(clip.Text) ? ClipKind.Code : ClipKind.Text;
    }

    public static string Ago(long time, long now)
    {
        var seconds = Math.Max(0, (now - time) / 1000);
        if (seconds < 60) return "now";
        if (seconds < 3600) return $"{seconds / 60} min";
        if (seconds < 86400) return $"{seconds / 3600} h";
        return DateTimeOffset.FromUnixTimeMilliseconds(time).ToLocalTime().ToString("d MMM", CultureInfo.CurrentCulture);
    }

    /// <summary>"Pixel", "Pixel and Mac", "Pixel, Mac and Fold".</summary>
    public static string Names(IReadOnlyList<string> names) => names.Count switch
    {
        0 => "",
        1 => names[0],
        _ => string.Join(", ", names.Take(names.Count - 1)) + " and " + names[^1],
    };

    public static string OneLine(string text, int max = 400)
    {
        var t = text.Replace("\r\n", "\n").Trim();
        return t.Length > max ? t[..max] + "…" : t;
    }
}

internal static class Thumbnails
{
    private static readonly Dictionary<string, ImageSource> Cache = [];

    public static ImageSource? For(ImageInfo image, string? path)
    {
        if (path is null) return null;
        if (Cache.TryGetValue(image.Sha256, out var cached)) return cached;
        try
        {
            if (!File.Exists(path)) return null;
            var bitmap = new BitmapImage();
            bitmap.BeginInit();
            bitmap.CacheOption = BitmapCacheOption.OnLoad;
            bitmap.DecodePixelWidth = 640;
            bitmap.UriSource = new Uri(path);
            bitmap.EndInit();
            bitmap.Freeze();
            if (Cache.Count > 300) Cache.Clear();
            Cache[image.Sha256] = bitmap;
            return bitmap;
        }
        catch (Exception) { return null; }
    }
}

internal sealed class FlyoutModel : Observable
{
    public ObservableCollection<Row> Rows { get; } = [];
    public ObservableCollection<ChipItem> Chips { get; } = [];
    private Snapshot _snapshot = new();
    private string _query = "";
    private string _filter = "all";
    private string _statusLine = "";
    private bool _paired, _showSettings;
    private string? _notice;
    private string _shortcut = HotKey.LabelFor("win+alt+v");

    public string StatusLine { get => _statusLine; private set => Set(ref _statusLine, value); }
    public bool Paired { get => _paired; private set { Set(ref _paired, value); Raise(); } }
    public bool ShowSettings { get => _showSettings; set { Set(ref _showSettings, value); Raise(); } }
    public bool ShowList => Paired && !ShowSettings;
    public bool ShowPairing => !Paired && !ShowSettings;
    public string? Notice { get => _notice; set { Set(ref _notice, value); OnPropertyChanged(nameof(HasNotice)); } }
    public bool HasNotice => !string.IsNullOrEmpty(_notice);
    public string Shortcut { get => _shortcut; set => Set(ref _shortcut, value); }
    public Snapshot Current => _snapshot;
    public string Query { get => _query; set { if (_query == value) return; _query = value; OnPropertyChanged(); Rebuild(); } }

    private void Raise()
    {
        OnPropertyChanged(nameof(ShowList));
        OnPropertyChanged(nameof(ShowPairing));
    }

    private void OnPropertyChanged([CallerMemberName] string? name = null) => Raise(name);

    public void Pick(string filter) { _filter = filter; Rebuild(); }

    public void Update(Snapshot snapshot)
    {
        _snapshot = snapshot;
        Paired = snapshot.Paired;
        Notice = snapshot.Notice;
        var others = snapshot.Peers.Where(p => p.Id != snapshot.MyId).Select(p => p.Name).Distinct().ToList();
        StatusLine = !snapshot.Paired ? (snapshot.NeedsPairing ? "Pair this PC again" : "Not paired yet")
            : snapshot.Connected ? (others.Count == 0 ? "Connected · no other devices yet" : "Receiving from " + Format.Names(others))
            : snapshot.Status;
        Rebuild();
    }

    private bool Matches(Clip c, ClipKind kind)
    {
        var q = _query.Trim();
        if (q.Length > 0 && !((c.Label ?? "") + " " + c.Text + " " + c.Source).Contains(q, StringComparison.CurrentCultureIgnoreCase)) return false;
        return _filter switch
        {
            "all" => true,
            "pinned" => c.Pinned,
            "text" => kind == ClipKind.Text,
            "link" => kind == ClipKind.Link,
            "code" => kind == ClipKind.Code,
            "image" => kind == ClipKind.Image,
            "local" => c.Local,
            _ => !c.Local && c.Source == _filter,
        };
    }

    public void Rebuild()
    {
        var s = _snapshot;
        // Chips: kinds always, then each device that has clips here, then This PC.
        var devices = s.State.Clips.Where(c => !c.Local).Select(c => c.Source).Where(n => n.Length > 0).Distinct().OrderBy(n => n).ToList();
        var chipDefs = new List<(string, string)> { ("all", "All"), ("pinned", "Pinned"), ("text", "Text"), ("link", "Links"), ("code", "Code"), ("image", "Images") };
        chipDefs.AddRange(devices.Select(d => (d, d)));
        if (s.State.Clips.Any(c => c.Local)) chipDefs.Add(("local", "This PC"));
        if (!chipDefs.Any(c => c.Item1 == _filter)) _filter = "all";
        if (Chips.Count != chipDefs.Count || Chips.Select(c => c.Id).Where((id, i) => id != chipDefs[i].Item1).Any())
        {
            Chips.Clear();
            foreach (var (id, label) in chipDefs) Chips.Add(new ChipItem { Id = id, Label = label });
        }
        foreach (var chip in Chips) chip.On = chip.Id == _filter;

        var selectedId = Rows.OfType<ClipRow>().FirstOrDefault(r => r.Selected)?.Clip.Id;
        Rows.Clear();
        var rows = s.State.Clips.OrderByDescending(c => c.Time).Select(c => (Clip: c, Kind: Format.KindOf(c))).Where(x => Matches(x.Clip, x.Kind)).ToList();
        // Pins in their arranged order, the same as on the phones and the Mac.
        var rank = StoreState.InPinOrder(rows.Where(x => x.Clip.Pinned).Select(x => x.Clip)).Select((c, i) => (c.Id, i)).ToDictionary(p => p.Id, p => p.i);
        var pinned = rows.Where(x => x.Clip.Pinned).OrderBy(x => rank[x.Clip.Id]).ToList();
        var recent = rows.Where(x => !x.Clip.Pinned).ToList();
        if (pinned.Count > 0)
        {
            Rows.Add(new HeaderRow { Title = "PINNED", First = true });
            foreach (var x in pinned) Rows.Add(Make(x.Clip, x.Kind, s));
        }
        if (recent.Count > 0)
        {
            Rows.Add(new HeaderRow { Title = "RECENT", First = pinned.Count == 0 });
            foreach (var x in recent) Rows.Add(Make(x.Clip, x.Kind, s));
        }
        if (rows.Count == 0)
            Rows.Add(new EmptyRow { Message = s.State.Clips.Count == 0 ? "Copy something on your phone or Mac.\nIt shows up here, ready to paste." : "No clips match" });
        var keep = Rows.OfType<ClipRow>().FirstOrDefault(r => r.Clip.Id == selectedId);
        if (keep is not null) keep.Selected = true;
    }

    private static ClipRow Make(Clip c, ClipKind kind, Snapshot s)
    {
        var device = c.Local ? "This PC" : (c.Source.Length > 0 ? c.Source : "Another device");
        var when = c.Pinned && c.SharedPinned ? "pinned " + Format.Ago(c.Time, s.Now) : Format.Ago(c.Time, s.Now);
        if (when == "pinned now") when = "pinned";
        return new ClipRow
        {
            Clip = c,
            Kind = kind,
            // Windows won't break a line before ':' even after a space (Unicode rule LB13), so
            // "./gradlew :app:x :app:y" could only break after "./". A zero-width space after each
            // space restores those breaks, as in the mockup. Display only: copying uses the clip's text.
            Text = kind == ClipKind.Image ? $"Image · {c.Image!.Width} × {c.Image.Height}"
                : kind == ClipKind.Code ? Format.OneLine(c.Text).Replace(" ", " ​") : Format.OneLine(c.Text),
            Meta = device + " · " + when,
            DeviceKey = Theme.DeviceKey(c.Source, c.Local),
            Thumbnail = c.Image is null ? null : Thumbnails.For(c.Image, s.ImagePath(c.Image)),
        };
    }

    public ClipRow? Selected => Rows.OfType<ClipRow>().FirstOrDefault(r => r.Selected);

    public ClipRow? Move(int delta)
    {
        var list = Rows.OfType<ClipRow>().ToList();
        if (list.Count == 0) return null;
        var i = list.FindIndex(r => r.Selected);
        var next = i < 0 ? (delta > 0 ? 0 : list.Count - 1) : Math.Clamp(i + delta, 0, list.Count - 1);
        foreach (var r in list) r.Selected = false;
        list[next].Selected = true;
        return list[next];
    }

    public void ClearSelection() { foreach (var r in Rows.OfType<ClipRow>()) r.Selected = false; }
}
