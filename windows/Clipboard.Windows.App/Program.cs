using System;
using System.IO;
using System.Linq;
using System.Threading;
using System.Windows;

namespace Clipboard.Windows.App;

internal static class Program
{
    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr context);

    [STAThread]
    private static int Main(string[] args)
    {
        // Sharp on every monitor, at each monitor's own scale (per-monitor v2).
        SetProcessDpiAwarenessContext(new IntPtr(-4));
        // Design review on CI: render the flyout in sample states, or show it for real and capture the screen.
        if (args.Length >= 2 && args[0] == "--render-preview") return Guarded(args[1], () => Preview.Render(args[1], args.ElementAtOrDefault(2), args.ElementAtOrDefault(3)));
        if (args.Length >= 3 && args[0] == "--screen-demo") return Guarded(args[1], () => Preview.ScreenDemo(args[1], args[2], args.ElementAtOrDefault(3) != "light"));

        using var single = new Mutex(true, @"Local\Clipboard.Windows.App", out var first);
        using var open = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\Clipboard.Windows.Open");
        if (!first) { open.Set(); return 0; }

        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        var host = new AppHost(app, open, background: args.Contains("--background"));
        app.Startup += (_, _) =>
        {
            // A start that fails must not linger without a tray icon, holding the one-copy lock so that every later
            // double-click only signals it (2026-12-09: the Windows laptop's damaged save did exactly that).
            try { host.Start(); }
            catch (Exception error)
            {
                Log.Write("startup failed: " + error);
                MessageBox.Show("Clipboard couldn't start:\n\n" + error.Message + "\n\nDetails are in %LOCALAPPDATA%\\Clipboard\\log.txt. Start it again to retry.",
                    "Clipboard", MessageBoxButton.OK, MessageBoxImage.Error);
                app.Shutdown(1);
            }
        };
        app.DispatcherUnhandledException += (_, e) =>
        {
            Log.Write("error: " + e.Exception.GetType().Name + ": " + e.Exception.Message);
            e.Handled = true;
        };
        return app.Run();
    }

    private static int Guarded(string directory, Action action)
    {
        try { action(); return 0; }
        catch (Exception error)
        {
            // A windowless run has no console; leave the failure where CI collects it.
            Directory.CreateDirectory(directory);
            File.WriteAllText(Path.Combine(directory, "render-error.txt"), error.ToString());
            return 3;
        }
    }
}
