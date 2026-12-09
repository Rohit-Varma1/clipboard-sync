using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Clipboard.Windows.Core;

namespace Clipboard.Windows.App;

/// <summary>
/// Design review without a person at a Windows PC.
/// `--render-preview DIR [BACKDROP_DARK] [BACKDROP_LIGHT]` draws the flyout in sample states. With a
/// backdrop (the mockup's desktop without its panel) it also draws it in the mockup's place, over a
/// simulated blur, for a side-by-side check; Windows' real acrylic can't be captured this way.
/// `--screen-demo DIR BACKDROP [dark|light]` opens the real flyout over the backdrop and captures the
/// screen, which does include Windows' own acrylic where the PC supports it.
/// </summary>
internal static class Preview
{
    // Where the mockup draws the panel on its 1280 × 800 desktop: 16 px from the right, 60 px from the bottom.
    private const int SceneW = 1280, SceneH = 800, PanelX = 1280 - 16 - 392, PanelY = 800 - 60 - 664;

    public static void Render(string dir, string? backdropDark, string? backdropLight)
    {
        Directory.CreateDirectory(dir);
        var image = SampleImage();
        var states = new List<(string Name, bool Dark, Func<Snapshot> Data, Action<FlyoutView>? Setup)>
        {
            ("flyout", true, () => Sample(image), null),
            ("flyout", false, () => Sample(image), null),
            ("selected", true, () => Sample(image), v => { v.Model.Move(1); v.Model.Move(1); v.Model.Move(1); }),
            ("search-parcel", true, () => Sample(image), v => v.Model.Query = "parcel"),
            ("filter-code", true, () => Sample(image), v => v.Model.Pick("code")),
            ("filter-this-pc", false, () => Sample(image), v => v.Model.Pick("local")),
            ("filter-images", true, () => Sample(image), v => v.Model.Pick("image")),
            ("filter-images", false, () => Sample(image), v => v.Model.Pick("image")),
            ("no-match", true, () => Sample(image), v => v.Model.Query = "zzz"),
            ("empty", true, () => Sample(image, clips: false), null),
            ("offline", true, () => Sample(image, connected: false), null),
            ("notice", true, () => Sample(image, notice: "Win + Alt + V is already used by another app. Pick another shortcut in Settings."), null),
            ("pairing", true, () => Sample(image, paired: false), null),
            ("pairing", false, () => Sample(image, paired: false), null),
            ("settings", true, () => Sample(image), v => { v.Model.ShowSettings = true; v.FillSettings(v.Model.Current, signIn: true); }),
            ("settings", false, () => Sample(image), v => { v.Model.ShowSettings = true; v.FillSettings(v.Model.Current, signIn: false); }),
        };
        foreach (var (name, dark, data, setup) in states)
        {
            var backdrop = dark ? backdropDark : backdropLight;
            var view = Build(dark, data(), setup);
            var file = $"{name}-{(dark ? "dark" : "light")}";
            Save(view, 392, 664, Path.Combine(dir, file + ".png"));
            if (backdrop is not null && File.Exists(backdrop))
            {
                var fresh = Build(dark, data(), setup);
                Save(Scene(fresh, backdrop), SceneW, SceneH, Path.Combine(dir, "scene-" + file + ".png"));
            }
        }
    }

    private static FlyoutView Build(bool dark, Snapshot data, Action<FlyoutView>? setup)
    {
        var view = new FlyoutView();
        Theme.Apply(view.Resources, dark, Theme.Backdrop.MockupBlur);
        view.Model.Shortcut = HotKey.LabelFor("win+alt+v");
        view.Model.Update(data);
        setup?.Invoke(view);
        return view;
    }

    /// <summary>The mockup's desktop with the flyout in its place, over a blur of what's behind it.</summary>
    private static FrameworkElement Scene(FlyoutView view, string backdrop)
    {
        var picture = new BitmapImage(new Uri(Path.GetFullPath(backdrop)));
        var canvas = new Canvas { Width = SceneW, Height = SceneH };
        canvas.Children.Add(new Image { Source = picture, Width = SceneW, Height = SceneH });
        var glass = new Canvas { Width = 392, Height = 664, ClipToBounds = true };
        var blurred = new Image { Source = picture, Width = SceneW, Height = SceneH, Effect = new BlurEffect { Radius = 40, KernelType = KernelType.Gaussian } };
        Canvas.SetLeft(blurred, -PanelX); Canvas.SetTop(blurred, -PanelY);
        glass.Children.Add(blurred);
        glass.Children.Add(view);
        glass.Clip = new RectangleGeometry(new Rect(0, 0, 392, 664), 8, 8);
        Canvas.SetLeft(glass, PanelX); Canvas.SetTop(glass, PanelY);
        canvas.Children.Add(glass);
        return canvas;
    }

    private static void Save(FrameworkElement element, int width, int height, string path)
    {
        element.Measure(new Size(width, height));
        element.Arrange(new Rect(0, 0, width, height));
        element.UpdateLayout();
        // Let bindings, triggers and the list finish before drawing.
        Dispatcher.CurrentDispatcher.Invoke(() => { }, DispatcherPriority.ContextIdle);
        element.UpdateLayout();
        var bitmap = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(element);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(bitmap));
        using var stream = File.Create(path);
        encoder.Save(stream);
    }

    /// <summary>A stand-in phone screenshot (1080 × 2400) whose top looks like the mockup's thumbnail.</summary>
    private static string SampleImage()
    {
        var visual = new DrawingVisual();
        using (var g = visual.RenderOpen())
        {
            var gradient = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 0.29) };
            gradient.GradientStops.Add(new GradientStop((Color)ColorConverter.ConvertFromString("#2f4a8a"), 0));
            gradient.GradientStops.Add(new GradientStop((Color)ColorConverter.ConvertFromString("#7a4fa3"), 0.55));
            gradient.GradientStops.Add(new GradientStop((Color)ColorConverter.ConvertFromString("#d0739a"), 1));
            g.DrawRectangle(gradient, null, new Rect(0, 0, 1080, 2400));
            g.DrawRoundedRectangle(new SolidColorBrush(Color.FromArgb(140, 255, 255, 255)), null, new Rect(48, 41, 605, 31), 16, 16);
            g.DrawRoundedRectangle(new SolidColorBrush(Color.FromArgb(89, 255, 255, 255)), null, new Rect(48, 103, 410, 24), 12, 12);
            g.DrawRoundedRectangle(new SolidColorBrush(Color.FromArgb(56, 255, 255, 255)), null, new Rect(48, 172, 984, 103), 28, 28);
        }
        var bitmap = new RenderTargetBitmap(1080, 2400, 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(visual);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(bitmap));
        var path = Path.Combine(Path.GetTempPath(), "clipboard-preview-screenshot.png");
        using (var stream = File.Create(path)) encoder.Save(stream);
        return path;
    }

    /// <summary>The mockup's clips, devices and times.</summary>
    private static Snapshot Sample(string imagePath, bool clips = true, bool connected = true, bool paired = true, string? notice = null)
    {
        var now = Ids.WallMs();
        long Ago(double minutes) => now - (long)(minutes * 60_000);
        long On(int month, int day) => new DateTimeOffset(DateTime.Now.Year, month, day, 12, 0, 0, TimeSpan.Zero).ToUnixTimeMilliseconds();
        var bytes = File.ReadAllBytes(imagePath);
        var image = new ImageInfo { Blob = Ids.New(), Mime = "image/png", Size = bytes.Length, Sha256 = SyncCrypto.Sha256(bytes), Width = 1080, Height = 2400 };
        var state = new StoreState { Enabled = true };
        if (clips)
        {
            state.Clips.AddRange(
            [
                new Clip { Id = Ids.New(), Text = "https://meet.example.com/team-standup", Label = "Standup call", Source = "Pixel", SharedPinned = true, Time = On(10, 3) },
                new Clip { Id = Ids.New(), Text = "./gradlew :app:assembleDebug :app:lintDebug", Label = "Debug build + lint", Source = "Mac", SharedPinned = true, Time = On(10, 28) },
                new Clip { Id = Ids.New(), Text = "Can we move the review to 3:30? Room 4B is free after lunch.", Source = "Pixel", Time = Ago(1) },
                new Clip { Id = Ids.New(), Image = image, Source = "Pixel", Time = Ago(4) },
                new Clip { Id = Ids.New(), Text = "https://learn.microsoft.com/windows/apps/design/style/mica", Source = "Mac", Time = Ago(12) },
                new Clip { Id = Ids.New(), Text = "adb install -r app/build/outputs/apk/debug/app-debug.apk", Source = "Mac", Time = Ago(25) },
                new Clip { Id = Ids.New(), Text = "Pick up the parcel from reception before 6", Source = "Fold", Time = Ago(60) },
                new Clip { Id = Ids.New(), Text = "Q4 plan, section 2: rollout dates and owners", Source = "Windows laptop", Local = true, Time = Ago(120) },
            ]);
        }
        var me = Ids.New();
        return new Snapshot
        {
            State = state,
            Peers = [new Peer { Id = Ids.New(), Name = "Pixel" }, new Peer { Id = Ids.New(), Name = "Mac" }, new Peer { Id = Ids.New(), Name = "Fold" }, new Peer { Id = me, Name = "Windows laptop" }],
            MyId = me,
            MyName = "Windows laptop",
            Status = connected ? "Connected · 4 devices" : "Waiting for connection",
            Connected = connected,
            Paired = paired,
            Notice = notice,
            ImagePath = info => info.Sha256 == image.Sha256 ? imagePath : null,
            Now = now,
        };
    }

    /// <summary>Shows the real flyout over the backdrop, full screen, and saves a screen capture.</summary>
    public static void ScreenDemo(string dir, string backdrop, bool dark)
    {
        Directory.CreateDirectory(dir);
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Startup += (_, _) =>
        {
            var desk = new Window
            {
                WindowStyle = WindowStyle.None, ResizeMode = ResizeMode.NoResize, WindowState = WindowState.Maximized, ShowInTaskbar = false,
                Content = new Image { Source = new BitmapImage(new Uri(Path.GetFullPath(backdrop))), Stretch = Stretch.UniformToFill },
            };
            desk.Show();
            var view = new FlyoutView();
            var acrylic = SystemTheme.Acrylic;
            Theme.Apply(view.Resources, dark, acrylic ? Theme.Backdrop.Acrylic : Theme.Backdrop.Solid);
            view.Model.Update(Sample(SampleImage()));
            var window = new FlyoutWindow(view, acrylic);
            FlyoutWindow.HoldOpen = true;
            window.ShowNear(reduceMotion: false);
            var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
            timer.Tick += (_, _) =>
            {
                timer.Stop();
                var bounds = System.Windows.Forms.Screen.PrimaryScreen!.Bounds;
                using var shot = new System.Drawing.Bitmap(bounds.Width, bounds.Height);
                using (var g = System.Drawing.Graphics.FromImage(shot)) g.CopyFromScreen(bounds.Location, System.Drawing.Point.Empty, bounds.Size);
                shot.Save(Path.Combine(dir, $"screen-{(dark ? "dark" : "light")}.png"), System.Drawing.Imaging.ImageFormat.Png);
                File.WriteAllText(Path.Combine(dir, $"screen-{(dark ? "dark" : "light")}.txt"),
                    $"Windows {Environment.OSVersion.Version}; acrylic {(acrylic ? "requested" : "not available (solid panel)")}; screen {bounds.Width}x{bounds.Height}");
                app.Shutdown();
            };
            timer.Start();
        };
        app.Run();
    }
}
