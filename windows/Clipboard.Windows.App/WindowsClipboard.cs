using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Clipboard.Windows.Core;
using WpfClipboard = System.Windows.Clipboard;

namespace Clipboard.Windows.App;

/// <summary>
/// The Windows clipboard. Writes are tagged with <see cref="OwnFormat"/> so the watcher can tell this
/// app's own writes from copies made in other apps. All clipboard calls run on the UI thread, which
/// Windows requires.
/// </summary>
internal sealed class WindowsClipboard : IClipboardPort, IDisposable
{
    public const string OwnFormat = "com.rohitvarma.clipboard.received";
    // Formats password managers and other apps set to ask clipboard tools to look away.
    private static readonly string[] Private = ["ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore"];

    private readonly Dispatcher _ui;
    private HwndSource? _listener;
    private DispatcherTimer? _settle;
    private volatile bool _locked;

    /// <summary>A copy made in another app: text, or image bytes (PNG or JPEG), with the clipboard version read.</summary>
    public event Action<string?, byte[]?, long>? Copied;

    public WindowsClipboard(Dispatcher ui) { _ui = ui; }

    public long Version => Native.GetClipboardSequenceNumber();
    public bool Available => !_locked;
    public bool Locked { get => _locked; set => _locked = value; }

    public void Start()
    {
        var parameters = new HwndSourceParameters("Clipboard listener") { ParentWindow = new IntPtr(-3) }; // HWND_MESSAGE
        _listener = new HwndSource(parameters);
        _listener.AddHook(Hook);
        Native.AddClipboardFormatListener(_listener.Handle);
        // Apps often write a copy in several steps; read once it settles.
        _settle = new DispatcherTimer(TimeSpan.FromMilliseconds(120), DispatcherPriority.Background, (_, _) => { _settle!.Stop(); ReadCopy(); }, _ui);
    }

    private IntPtr Hook(IntPtr hwnd, int message, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (message == Native.WM_CLIPBOARDUPDATE) { _settle?.Stop(); _settle?.Start(); }
        return IntPtr.Zero;
    }

    private void ReadCopy()
    {
        var version = Version;
        IDataObject? data = null;
        for (var attempt = 0; attempt < 5 && data is null; attempt++)
        {
            try { data = WpfClipboard.GetDataObject(); }
            catch (COMException) { Thread.Sleep(40); } // Another app has the clipboard open.
        }
        if (data is null) return;
        try
        {
            // This app's own write: the sync client already knows about it.
            if (data.GetDataPresent(OwnFormat)) return;
            if (Array.Exists(Private, data.GetDataPresent) || IsHiddenFromHistory(data)) { Copied?.Invoke(null, null, version); return; }
            if (data.GetDataPresent(DataFormats.FileDrop)) { Copied?.Invoke(null, null, version); return; }
            var image = ReadImage(data);
            if (image is not null) { Copied?.Invoke(null, image, version); return; }
            if (data.GetDataPresent(DataFormats.UnicodeText) && data.GetData(DataFormats.UnicodeText) is string text
                && text.Length > 0 && text.Length <= 1_048_576 && !text.TrimStart().StartsWith("clipboard://pair#", StringComparison.Ordinal))
            {
                Copied?.Invoke(text, null, version);
                return;
            }
            Copied?.Invoke(null, null, version);
        }
        catch (Exception) { Copied?.Invoke(null, null, version); }
    }

    /// <summary>Windows' own "don't keep this in clipboard history" marker, set by password managers.</summary>
    private static bool IsHiddenFromHistory(IDataObject data)
    {
        if (!data.GetDataPresent("CanIncludeInClipboardHistory")) return false;
        return data.GetData("CanIncludeInClipboardHistory") is MemoryStream stream && stream.Length >= 4 && BitConverter.ToInt32(stream.ToArray(), 0) == 0;
    }

    private static byte[]? ReadImage(IDataObject data)
    {
        if (data.GetDataPresent("PNG") && data.GetData("PNG") is MemoryStream png && png.Length > 0 && png.Length <= SyncCrypto.MaxImage)
            return png.ToArray();
        if (!data.GetDataPresent(DataFormats.Bitmap)) return null;
        BitmapSource? source = null;
        try { source = WpfClipboard.GetImage(); } catch (COMException) { }
        if (source is null || source.PixelWidth * (long)source.PixelHeight > 32_000_000) return null;
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(source));
        using var stream = new MemoryStream();
        encoder.Save(stream);
        return stream.Length <= SyncCrypto.MaxImage ? stream.ToArray() : null;
    }

    public bool WriteText(string text) => OnUi(() =>
    {
        var data = new DataObject();
        data.SetData(DataFormats.UnicodeText, text);
        data.SetData(OwnFormat, "1");
        return Set(data);
    });

    public bool WriteImage(byte[] bytes, string mime) => OnUi(() =>
    {
        var decoder = BitmapDecoder.Create(new MemoryStream(bytes), BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad);
        var frame = decoder.Frames[0];
        var data = new DataObject();
        data.SetImage(frame);
        byte[] png = bytes;
        if (mime != "image/png")
        {
            var encoder = new PngBitmapEncoder();
            encoder.Frames.Add(BitmapFrame.Create(frame));
            using var stream = new MemoryStream();
            encoder.Save(stream);
            png = stream.ToArray();
        }
        data.SetData("PNG", new MemoryStream(png));
        data.SetData(OwnFormat, "1");
        return Set(data);
    });

    private bool Set(DataObject data)
    {
        if (_locked) return false;
        for (var attempt = 0; attempt < 6; attempt++)
        {
            try { WpfClipboard.SetDataObject(data, true); return true; }
            catch (COMException) { Thread.Sleep(50); }
        }
        return false;
    }

    private bool OnUi(Func<bool> action)
    {
        try { return _ui.CheckAccess() ? action() : _ui.Invoke(action); }
        catch (Exception) { return false; }
    }

    public void Dispose()
    {
        _settle?.Stop();
        if (_listener is not null) { Native.RemoveClipboardFormatListener(_listener.Handle); _listener.Dispose(); }
    }
}
