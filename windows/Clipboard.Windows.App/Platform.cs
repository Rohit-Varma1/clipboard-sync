using System;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows.Interop;
using Clipboard.Windows.Core;
using Microsoft.Win32;

namespace Clipboard.Windows.App;

/// <summary>Keeps the pairing encrypted with Windows' per-user protection (DPAPI), so only this
/// Windows account on this PC can read it.</summary>
internal sealed class DpapiVault : IIdentityVault
{
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("com.rohitvarma.clipboard.windows.identity");
    private readonly string _file;
    public DpapiVault(string directory) { _file = Path.Combine(directory, "pairing.bin"); }

    /// <summary>Set when pairing.bin couldn't be read: the PC asks to be paired again, and the file is kept beside it.</summary>
    public string? Unreadable { get; private set; }

    public Identity? Load()
    {
        if (!File.Exists(_file)) return null;
        var bytes = DiskStore.Busy(() => File.ReadAllBytes(_file));
        try
        {
            var identity = JsonSerializer.Deserialize<Identity>(ProtectedData.Unprotect(bytes, Entropy, DataProtectionScope.CurrentUser));
            if (identity is null || string.IsNullOrEmpty(identity.Group) || string.IsNullOrEmpty(identity.Key) || string.IsNullOrEmpty(identity.Token)) throw new InvalidDataException("incomplete");
            return identity;
        }
        catch (Exception error) when (error is CryptographicException or JsonException or InvalidDataException or NotSupportedException)
        {
            // Damaged, or protected for another Windows account: pair again (a new pairing would replace this file).
            Unreadable = error.GetType().Name;
            try { File.Copy(_file, Path.Combine(Path.GetDirectoryName(_file)!, $"pairing.unreadable-{DateTime.Now:yyyyMMdd-HHmmss}.bin"), overwrite: true); } catch (Exception) { }
            return null;
        }
    }

    public void Save(Identity identity)
    {
        var bytes = ProtectedData.Protect(JsonSerializer.SerializeToUtf8Bytes(identity), Entropy, DataProtectionScope.CurrentUser);
        var temp = _file + ".tmp";
        File.WriteAllBytes(temp, bytes);
        File.Move(temp, _file, overwrite: true);
    }

    public void Clear() { if (File.Exists(_file)) File.Delete(_file); }
}

/// <summary>The shortcut that opens the flyout. Win+Alt+V by default, since Ctrl+Shift+V pastes
/// plain text in many apps (Chrome, Teams, Outlook) and Ctrl+Alt+V is Office's Paste Special.</summary>
internal sealed class HotKey : IDisposable
{
    public static readonly (string Id, string Label, uint Modifiers)[] Choices =
    [
        ("win+alt+v", "Win + Alt + V", Native.MOD_WIN | Native.MOD_ALT),
        ("ctrl+shift+v", "Ctrl + Shift + V", Native.MOD_CONTROL | Native.MOD_SHIFT),
        ("ctrl+alt+v", "Ctrl + Alt + V", Native.MOD_CONTROL | Native.MOD_ALT),
    ];

    private const int Id = 0x4356;
    private readonly HwndSource _window;
    private readonly Action _pressed;
    private bool _registered;
    public string Label { get; private set; } = "";
    public bool Registered => _registered;

    public HotKey(Action pressed)
    {
        _pressed = pressed;
        _window = new HwndSource(new HwndSourceParameters("Clipboard shortcut") { ParentWindow = new IntPtr(-3) });
        _window.AddHook((IntPtr hwnd, int message, IntPtr wParam, IntPtr lParam, ref bool handled) =>
        {
            if (message == Native.WM_HOTKEY && wParam.ToInt32() == Id) { handled = true; _pressed(); }
            return IntPtr.Zero;
        });
    }

    public static string LabelFor(string id) => Array.Find(Choices, c => c.Id == id).Label ?? Choices[0].Label;

    /// <summary>Registers the chosen shortcut. Returns false if another app already uses it.</summary>
    public bool Set(string id)
    {
        if (_registered) { Native.UnregisterHotKey(_window.Handle, Id); _registered = false; }
        var choice = Array.Find(Choices, c => c.Id == id);
        if (choice.Id is null) choice = Choices[0];
        Label = choice.Label;
        _registered = Native.RegisterHotKey(_window.Handle, Id, choice.Modifiers | Native.MOD_NOREPEAT, Native.VK_V);
        return _registered;
    }

    public void Dispose()
    {
        if (_registered) Native.UnregisterHotKey(_window.Handle, Id);
        _window.Dispose();
    }
}

/// <summary>Remembers the last app window Rohit was in, so a clip can be pasted back into it after
/// the flyout (opened from the shortcut or the tray) closes.</summary>
internal sealed class ForegroundTracker : IDisposable
{
    private readonly Native.WinEventProc _callback;
    private readonly IntPtr _hook;
    private readonly uint _ownProcess = (uint)Environment.ProcessId;
    public IntPtr Last { get; private set; }

    public ForegroundTracker()
    {
        _callback = (_, _, hwnd, _, _, _, _) => Consider(hwnd);
        _hook = Native.SetWinEventHook(Native.EVENT_SYSTEM_FOREGROUND, Native.EVENT_SYSTEM_FOREGROUND, IntPtr.Zero, _callback, 0, 0, Native.WINEVENT_OUTOFCONTEXT);
        Consider(Native.GetForegroundWindow());
    }

    private void Consider(IntPtr hwnd)
    {
        if (hwnd == IntPtr.Zero) return;
        Native.GetWindowThreadProcessId(hwnd, out var process);
        if (process == _ownProcess) return;
        var name = Native.ClassName(hwnd);
        // The taskbar, its overflow, Start and the desktop can't take a paste.
        if (name is "Shell_TrayWnd" or "Shell_SecondaryTrayWnd" or "NotifyIconOverflowWindow" or "TopLevelWindowForOverflowXamlIsland"
            or "Windows.UI.Core.CoreWindow" or "Progman" or "WorkerW" or "XamlExplorerHostIslandWindow") return;
        Last = hwnd;
    }

    public IntPtr Target => Last != IntPtr.Zero && Native.IsWindow(Last) && Native.IsWindowVisible(Last) ? Last : IntPtr.Zero;

    public void Dispose() { if (_hook != IntPtr.Zero) Native.UnhookWinEvent(_hook); }
}

internal static class SignIn
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string Name = "Clipboard";

    public static bool Enabled
    {
        get { using var key = Registry.CurrentUser.OpenSubKey(RunKey); return key?.GetValue(Name) is string; }
    }

    public static bool EnabledSafe()
    {
        try { return Enabled; } catch (Exception) { return false; }
    }

    public static void Set(bool on)
    {
        using var key = Registry.CurrentUser.CreateSubKey(RunKey);
        if (on) key.SetValue(Name, "\"" + Environment.ProcessPath + "\" --background");
        else key.DeleteValue(Name, throwOnMissingValue: false);
    }
}

internal static class SystemTheme
{
    public static bool Dark
    {
        get
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            return key?.GetValue("AppsUseLightTheme") is int light && light == 0;
        }
    }

    /// <summary>Windows 11 22H2 or later draws the acrylic backdrop behind the flyout.</summary>
    public static bool Acrylic => Environment.OSVersion.Version.Build >= 22621;
}
