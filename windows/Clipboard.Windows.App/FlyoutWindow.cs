using System;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Shell;

namespace Clipboard.Windows.App;

/// <summary>
/// The borderless window that holds the flyout, above the notification area. On Windows 11 22H2
/// and later Windows draws acrylic (blurred glass) behind it; elsewhere the panel is solid.
/// It closes when Rohit clicks anywhere else.
/// </summary>
internal sealed class FlyoutWindow : Window
{
    public FlyoutView View { get; }
    private readonly bool _acrylic;
    public static bool HoldOpen { get; set; }
    public DateTime HiddenAt { get; private set; }

    public FlyoutWindow(FlyoutView view, bool acrylic)
    {
        View = view; _acrylic = acrylic;
        Title = "Clipboard";
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.NoResize;
        ShowInTaskbar = false;
        Topmost = true;
        SizeToContent = SizeToContent.WidthAndHeight;
        WindowStartupLocation = WindowStartupLocation.Manual;
        Content = view;
        Background = Brushes.Transparent;
        WindowChrome.SetWindowChrome(this, new WindowChrome
        {
            CaptionHeight = 0,
            GlassFrameThickness = acrylic ? new Thickness(-1) : new Thickness(0),
            ResizeBorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(0),
            UseAeroCaptionButtons = false,
        });
        SourceInitialized += (_, _) => ApplyBackdrop(Theme.IsDark);
        Deactivated += (_, _) => { if (!HoldOpen) HideNow(); };
    }

    public void ApplyBackdrop(bool dark)
    {
        var hwnd = new WindowInteropHelper(this).Handle;
        if (hwnd == IntPtr.Zero) return;
        var dwm = HwndSource.FromHwnd(hwnd)?.CompositionTarget;
        if (_acrylic)
        {
            if (dwm is not null) dwm.BackgroundColor = Colors.Transparent;
            var margins = new Native.MARGINS { Left = -1, Right = -1, Top = -1, Bottom = -1 };
            Native.DwmExtendFrameIntoClientArea(hwnd, ref margins);
            var backdrop = Native.DWMSBT_TRANSIENTWINDOW;
            Native.DwmSetWindowAttribute(hwnd, Native.DWMWA_SYSTEMBACKDROP_TYPE, ref backdrop, sizeof(int));
        }
        else Background = new SolidColorBrush(dark ? Color.FromRgb(0x1E, 0x1B, 0x2E) : Color.FromRgb(0xF8, 0xF7, 0xFF));
        var darkMode = dark ? 1 : 0;
        Native.DwmSetWindowAttribute(hwnd, Native.DWMWA_USE_IMMERSIVE_DARK_MODE, ref darkMode, sizeof(int));
        var corner = Native.DWMWCP_ROUND;
        Native.DwmSetWindowAttribute(hwnd, Native.DWMWA_WINDOW_CORNER_PREFERENCE, ref corner, sizeof(int));
    }

    /// <summary>Opens above the notification area of the screen the pointer is on.</summary>
    public void ShowNear(bool reduceMotion)
    {
        Native.GetCursorPos(out var cursor);
        var screen = System.Windows.Forms.Screen.FromPoint(new System.Drawing.Point(cursor.X, cursor.Y));
        var area = screen.WorkingArea;
        var monitor = MonitorFromPoint(cursor, 2);
        var scale = GetDpiForMonitor(monitor, 0, out var dpiX, out _) == 0 ? dpiX / 96.0 : 1.0;
        var width = (int)Math.Round(392 * scale);
        var height = (int)Math.Round(664 * scale);
        var margin = (int)Math.Round(12 * scale);
        var x = area.Right - width - margin;
        var y = area.Bottom - height - margin;
        // A first guess in DIPs avoids a flash elsewhere; the exact place is set in pixels below.
        Left = x / scale; Top = y / scale;
        View.Body.Opacity = reduceMotion ? 1 : 0;
        Show();
        var hwnd = new WindowInteropHelper(this).Handle;
        SetWindowPos(hwnd, new IntPtr(-1), x, y, 0, 0, 0x0001 | 0x0010); // HWND_TOPMOST, NOSIZE | NOACTIVATE
        Activate();
        View.FocusSearch();
        View.PlayOpen(reduceMotion);
    }

    public void HideNow()
    {
        if (!IsVisible) return;
        HiddenAt = DateTime.UtcNow;
        Hide();
        View.Reset();
    }

    [DllImport("user32.dll")] private static extern IntPtr MonitorFromPoint(Native.POINT point, uint flags);
    [DllImport("shcore.dll")] private static extern int GetDpiForMonitor(IntPtr monitor, int type, out uint dpiX, out uint dpiY);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int cx, int cy, uint flags);
}
