using System;
using System.IO;
using System.Net.NetworkInformation;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Threading;
using Clipboard.Windows.Core;
using Microsoft.Win32;
using Forms = System.Windows.Forms;

namespace Clipboard.Windows.App;

/// <summary>Wires the sync client to Windows: the clipboard, the shortcut, the tray icon, the flyout and pasting.</summary>
internal sealed class AppHost : IFlyoutActions, IDisposable
{
    private readonly Application _app;
    private readonly EventWaitHandle _openSignal;
    private readonly bool _background;
    private readonly Dispatcher _ui;
    private readonly string _dir;
    private WindowsClipboard? _board;
    private SyncClient? _client;
    private FlyoutWindow? _window;
    private HotKey? _hotkey;
    private ForegroundTracker? _tracker;
    private Forms.NotifyIcon? _tray;
    private bool _refreshQueued;
    private DispatcherTimer? _networkSettle;
    private RegisteredWaitHandle? _openWait;

    public AppHost(Application app, EventWaitHandle openSignal, bool background)
    {
        _app = app; _openSignal = openSignal; _background = background;
        _ui = app.Dispatcher;
        _dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Clipboard");
    }

    private static Theme.Backdrop Backdrop => SystemTheme.Acrylic ? Theme.Backdrop.Acrylic : Theme.Backdrop.Solid;

    public void Start()
    {
        Directory.CreateDirectory(_dir);
        Log.Directory = _dir;
        _board = new WindowsClipboard(_ui);
        _board.Start();
        var disk = new DiskStore(_dir);
        var vault = new DpapiVault(_dir);
        _client = new SyncClient(disk, vault, _board);
        if (vault.Unreadable is not null)
        {
            Log.Write("pairing unreadable: " + vault.Unreadable);
            _client.Notice = "This PC's pairing couldn't be read, so it needs pairing again. Your saved clips are kept.";
        }
        if (disk.Recovered is not null)
        {
            Log.Write("recovered: " + disk.Recovered);
            _client.Notice = "This PC's saved history was damaged (likely a power cut mid-save). Pins and recent clips are coming back from your devices.";
        }
        _client.Changed += QueueRefresh;
        _board.Copied += OnLocalCopy;

        var view = new FlyoutView { Actions = this };
        Theme.Apply(view.Resources, SystemTheme.Dark, Backdrop);
        _window = new FlyoutWindow(view, SystemTheme.Acrylic);

        _tracker = new ForegroundTracker();
        _hotkey = new HotKey(Toggle);
        ApplyShortcut(_client.State.Hotkey);

        _tray = new Forms.NotifyIcon
        {
            Text = "Clipboard",
            Icon = LoadIcon(),
            Visible = true,
            ContextMenuStrip = new Forms.ContextMenuStrip(),
        };
        _tray.ContextMenuStrip.Items.Add("Open Clipboard", null, (_, _) => Open());
        _tray.ContextMenuStrip.Items.Add("Settings", null, (_, _) => { Open(); view.Model.ShowSettings = view.Model.Paired; if (view.Model.ShowSettings) view.FillSettings(view.Model.Current, SignIn.EnabledSafe()); });
        _tray.ContextMenuStrip.Items.Add(new Forms.ToolStripSeparator());
        _tray.ContextMenuStrip.Items.Add("Quit", null, (_, _) => Quit());
        _tray.MouseUp += (_, e) => { if (e.Button == Forms.MouseButtons.Left) Toggle(); };

        SystemEvents.SessionSwitch += OnSessionSwitch;
        SystemEvents.PowerModeChanged += OnPower;
        SystemEvents.UserPreferenceChanged += OnPreference;
        NetworkChange.NetworkAddressChanged += OnNetwork;
        _networkSettle = new DispatcherTimer(TimeSpan.FromSeconds(2), DispatcherPriority.Background, (_, _) => { _networkSettle!.Stop(); _client?.NetworkChanged(); }, _ui);
        // Starting Clipboard again (from Start or a shortcut) opens the flyout of the one already running.
        _openWait = ThreadPool.RegisterWaitForSingleObject(_openSignal, (_, _) => _ui.BeginInvoke(Open), null, Timeout.Infinite, false);

        Refresh();
        _client.Connect();
        if (!_background || !_client.Configured) Open();
    }

    private static System.Drawing.Icon LoadIcon()
    {
        var resource = Application.GetResourceStream(new Uri("pack://application:,,,/Assets/Clipboard.ico"));
        return resource is null ? System.Drawing.SystemIcons.Application : new System.Drawing.Icon(resource.Stream, Forms.SystemInformation.SmallIconSize);
    }

    private void ApplyShortcut(string id)
    {
        if (_hotkey is null || _window is null) return;
        var ok = _hotkey.Set(id);
        _window.View.Model.Shortcut = _hotkey.Label;
        if (!ok) _client!.Notice = _hotkey.Label + " is already used by another app. Pick another shortcut in Settings.";
    }

    private void OnLocalCopy(string? text, byte[]? image, long version)
    {
        if (_client is null) return;
        if (text is not null) _client.LocalText(text, version);
        else if (image is not null) _client.LocalImage(image, version);
        else _client.LocalOther(version);
    }

    private void QueueRefresh()
    {
        if (_refreshQueued) return;
        _refreshQueued = true;
        _ui.BeginInvoke(() => { _refreshQueued = false; Refresh(); }, DispatcherPriority.Background);
    }

    private void Refresh()
    {
        if (_client is null || _window is null) return;
        var c = _client;
        _window.View.Model.Update(new Snapshot
        {
            State = c.State,
            Peers = c.Peers,
            MyId = c.Identity?.Id ?? "",
            MyName = c.Name,
            Status = c.Status,
            Connected = c.Connected,
            Paired = c.Configured,
            NeedsPairing = c.NeedsPairing,
            Joining = c.Joining,
            Notice = c.Notice,
            ImagePath = c.Store.ImagePath,
        });
        if (_tray is not null) _tray.Text = c.Configured ? (c.Connected ? "Clipboard · receiving" : "Clipboard · " + Trim(c.Status, 50)) : "Clipboard · not paired";
    }

    private static string Trim(string s, int max) => s.Length > max ? s[..max] : s;

    private static bool ReduceMotion => !SystemParameters.ClientAreaAnimation;

    public void Open()
    {
        if (_window is null) return;
        if (_window.IsVisible) { _window.Activate(); _window.View.FocusSearch(); return; }
        _client?.ExpireHistory();
        Refresh();
        _window.ShowNear(ReduceMotion);
    }

    private void Toggle()
    {
        if (_window is null) return;
        // A tray click first takes focus from the flyout (which hides it); don't reopen straight away.
        if (_window.IsVisible) _window.HideNow();
        else if ((DateTime.UtcNow - _window.HiddenAt).TotalMilliseconds > 300) Open();
    }

    public void Paste(Clip clip)
    {
        if (_client is null || _window is null || _tracker is null) return;
        var target = _tracker.Target;
        if (!_client.Copy(clip)) { Refresh(); return; }
        // Hand focus back while the flyout still owns it (Windows only lets the foreground app do that).
        if (target != IntPtr.Zero) Native.SetForegroundWindow(target);
        _window.HideNow();
        if (target == IntPtr.Zero) return;
        _ = PasteSoon();
    }

    private async Task PasteSoon()
    {
        // Give the app a moment to take focus back before the paste key arrives.
        await Task.Delay(90);
        if (!Native.SendPaste()) Log.Write("paste: SendInput was blocked (the app may be running as administrator)");
    }

    public void CopyOnly(Clip clip)
    {
        if (_client?.Copy(clip) == true) _window?.HideNow();
        else Refresh();
    }

    public void TogglePin(Clip clip) => _client?.TogglePin(clip);
    public void Remove(Clip clip) => _client?.Remove(clip);
    public void Close() => _window?.HideNow();
    public void DismissNotice() { if (_client is not null) { _client.Notice = null; Refresh(); } }

    public void Join(string code, string name)
    {
        if (_client is null || _window is null) return;
        _window.View.SetPairingFields(code, name, busy: true);
        _ = Task.Run(async () =>
        {
            await _client.JoinAsync(code, name);
            await _ui.InvokeAsync(() =>
            {
                _window.View.SetPairingFields(_client.Configured ? "" : code, name, busy: false);
                Refresh();
                _window.View.FocusSearch();
            });
        });
    }

    public void ChangeSetting(Action<StoreState> change) => _client?.Settings(change);

    public void SetShortcut(string id)
    {
        _client?.Settings(s => s.Hotkey = id);
        ApplyShortcut(id);
        Refresh();
    }

    public void SetSignIn(bool on)
    {
        try { SignIn.Set(on); }
        catch (Exception) { if (_client is not null) _client.Notice = "Windows didn't allow changing sign-in apps."; }
        Refresh();
    }

    public void Leave() { _client?.Leave(); if (_window is not null) _window.View.Model.ShowSettings = false; Refresh(); }

    private void OnSessionSwitch(object sender, SessionSwitchEventArgs e)
    {
        if (_board is null) return;
        if (e.Reason is SessionSwitchReason.SessionLock or SessionSwitchReason.ConsoleDisconnect or SessionSwitchReason.RemoteDisconnect) _board.Locked = true;
        if (e.Reason is SessionSwitchReason.SessionUnlock or SessionSwitchReason.ConsoleConnect or SessionSwitchReason.RemoteConnect) _board.Locked = false;
    }

    private void OnPower(object sender, PowerModeChangedEventArgs e)
    {
        if (e.Mode == PowerModes.Suspend) _client?.Suspend(true);
        else if (e.Mode == PowerModes.Resume) _client?.Suspend(false);
    }

    private void OnPreference(object sender, UserPreferenceChangedEventArgs e)
    {
        if (e.Category is not (UserPreferenceCategory.General or UserPreferenceCategory.Color or UserPreferenceCategory.VisualStyle)) return;
        _ui.BeginInvoke(() =>
        {
            if (_window is null) return;
            Theme.Apply(_window.View.Resources, SystemTheme.Dark, Backdrop);
            _window.ApplyBackdrop(SystemTheme.Dark);
        });
    }

    private void OnNetwork(object? sender, EventArgs e) => _ui.BeginInvoke(() => { _networkSettle?.Stop(); _networkSettle?.Start(); });

    private void Quit()
    {
        Dispose();
        _app.Shutdown();
    }

    public void Dispose()
    {
        SystemEvents.SessionSwitch -= OnSessionSwitch;
        SystemEvents.PowerModeChanged -= OnPower;
        SystemEvents.UserPreferenceChanged -= OnPreference;
        NetworkChange.NetworkAddressChanged -= OnNetwork;
        _openWait?.Unregister(null);
        if (_tray is not null) { _tray.Visible = false; _tray.Dispose(); }
        _hotkey?.Dispose();
        _tracker?.Dispose();
        _client?.Dispose();
        _board?.Dispose();
    }
}

/// <summary>A small log for diagnosing problems. Never holds clip contents.</summary>
internal static class Log
{
    public static string? Directory { get; set; }
    public static void Write(string line)
    {
        try
        {
            if (Directory is null) return;
            var file = Path.Combine(Directory, "log.txt");
            if (File.Exists(file) && new FileInfo(file).Length > 256 * 1024) File.Delete(file);
            File.AppendAllText(file, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss ") + line + Environment.NewLine);
        }
        catch (Exception) { }
    }
}
