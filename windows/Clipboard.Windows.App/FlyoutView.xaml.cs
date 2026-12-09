using System;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Data;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using Clipboard.Windows.Core;

namespace Clipboard.Windows.App;

internal sealed class Not : IValueConverter
{
    public static readonly Not Instance = new();
    public object Convert(object value, Type targetType, object parameter, CultureInfo culture) => value is not true;
    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => value is not true;
}

/// <summary>Visible when a string is empty: the search box's placeholder.</summary>
internal sealed class Blank : IValueConverter
{
    public static readonly Blank Instance = new();
    public object Convert(object value, Type targetType, object parameter, CultureInfo culture) => string.IsNullOrEmpty(value as string) ? Visibility.Visible : Visibility.Collapsed;
    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => throw new NotSupportedException();
}

/// <summary>What the flyout asks the app to do. The view itself never touches the clipboard or the network.</summary>
internal interface IFlyoutActions
{
    void Paste(Clip clip);
    void CopyOnly(Clip clip);
    void TogglePin(Clip clip);
    void Remove(Clip clip);
    void Join(string code, string name);
    void Close();
    void ChangeSetting(Action<StoreState> change);
    void SetShortcut(string id);
    void SetSignIn(bool on);
    void Leave();
    void DismissNotice();
}

public partial class FlyoutView : UserControl
{
    internal FlyoutModel Model { get; } = new();
    internal IFlyoutActions? Actions { get; set; }
    private bool _settingsFilling;

    public FlyoutView()
    {
        InitializeComponent();
        DataContext = Model;
        PreviewKeyDown += OnKey;
        VersionText.Text = "Clipboard for Windows " + (typeof(FlyoutView).Assembly.GetName().Version?.ToString(3) ?? "") + "-dev · receive only";
    }

    /// <summary>Plays the opening: the content lifts 10 px and fades in, about a fifth of a second.</summary>
    public void PlayOpen(bool reduceMotion)
    {
        if (reduceMotion) { Body.Opacity = 1; Lift.Y = 0; return; }
        var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
        Body.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(170)) { EasingFunction = ease });
        Lift.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(10, 0, TimeSpan.FromMilliseconds(220)) { EasingFunction = ease });
    }

    public void FocusSearch()
    {
        if (Model.ShowList) { Search.Focus(); Search.SelectAll(); }
        else if (Model.ShowPairing) CodeBox.Focus();
    }

    public void Reset()
    {
        Model.ShowSettings = false;
        Model.ClearSelection();
        if (Model.Query.Length > 0) Model.Query = "";
        ScrollToTop();
    }

    private void ScrollToTop()
    {
        if (VisualTreeHelper.GetChildrenCount(List) > 0 && VisualTreeHelper.GetChild(List, 0) is ScrollViewer scroller) scroller.ScrollToTop();
    }

    private void OnKey(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            if (Model.ShowSettings) Model.ShowSettings = false;
            else Actions?.Close();
            e.Handled = true;
        }
    }

    private void Search_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        switch (e.Key)
        {
            case Key.Down: Reveal(Model.Move(1)); e.Handled = true; break;
            case Key.Up: Reveal(Model.Move(-1)); e.Handled = true; break;
            case Key.Enter:
                var row = Model.Selected ?? Model.Rows.OfType<ClipRow>().FirstOrDefault();
                if (row is not null)
                {
                    if ((Keyboard.Modifiers & ModifierKeys.Control) != 0) Actions?.CopyOnly(row.Clip); else Actions?.Paste(row.Clip);
                }
                e.Handled = true;
                break;
        }
    }

    private void Reveal(ClipRow? row)
    {
        if (row is null) return;
        var index = Model.Rows.IndexOf(row);
        if (index < 0) return;
        if (List.ItemContainerGenerator.ContainerFromIndex(index) is FrameworkElement element) element.BringIntoView();
        else if (VisualTreeHelper.GetChildrenCount(List) > 0 && VisualTreeHelper.GetChild(List, 0) is ScrollViewer scroller)
        {
            // Not realised yet: scroll roughly there, then bring it in.
            scroller.ScrollToVerticalOffset(index * 70);
            Dispatcher.BeginInvoke(() => (List.ItemContainerGenerator.ContainerFromIndex(index) as FrameworkElement)?.BringIntoView(), System.Windows.Threading.DispatcherPriority.Loaded);
        }
    }

    private static Clip? ClipOf(object sender) => (sender as FrameworkElement)?.Tag is ClipRow row ? row.Clip : null;

    private void Card_Click(object sender, RoutedEventArgs e)
    {
        if (ClipOf(sender) is not { } clip) return;
        if ((Keyboard.Modifiers & ModifierKeys.Control) != 0) Actions?.CopyOnly(clip); else Actions?.Paste(clip);
    }

    private void MenuPaste_Click(object sender, RoutedEventArgs e) { if (ClipOf(sender) is { } c) Actions?.Paste(c); }
    private void MenuCopy_Click(object sender, RoutedEventArgs e) { if (ClipOf(sender) is { } c) Actions?.CopyOnly(c); }
    private void MenuRemove_Click(object sender, RoutedEventArgs e) { if (ClipOf(sender) is { } c) Actions?.Remove(c); }
    private void Pin_Click(object sender, RoutedEventArgs e) { if (ClipOf(sender) is { } c) Actions?.TogglePin(c); }

    private void Chip_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { Tag: string id }) { Model.Pick(id); ScrollToTop(); }
    }

    private void Chips_PreviewMouseWheel(object sender, MouseWheelEventArgs e)
    {
        // A mouse wheel over the chips scrolls them sideways.
        ChipScroller.ScrollToHorizontalOffset(ChipScroller.HorizontalOffset - e.Delta / 2.0);
        e.Handled = true;
    }

    private void DismissNotice_Click(object sender, RoutedEventArgs e) => Actions?.DismissNotice();

    private void Join_Click(object sender, RoutedEventArgs e) => Actions?.Join(CodeBox.Text, NameBox.Text);

    private void Settings_Click(object sender, RoutedEventArgs e)
    {
        if (!Model.Paired && !Model.ShowSettings) return;
        Model.ShowSettings = !Model.ShowSettings;
        if (Model.ShowSettings) FillSettings(Model.Current, SignIn.EnabledSafe());
    }

    internal void FillSettings(Snapshot s, bool signIn)
    {
        _settingsFilling = true;
        AutoClipboard.IsChecked = s.State.AutoClipboard;
        KeepLocal.IsChecked = s.State.KeepLocal;
        StartAtSignIn.IsChecked = signIn;
        Choices(ShortcutChoices, HotKey.Choices.Select(c => (c.Id, c.Label)), s.State.Hotkey, id => Actions?.SetShortcut(id));
        Choices(KeepChoices, HistoryLimits.KeepDays.Select(k => (k.Days.ToString(CultureInfo.InvariantCulture), k.Label)), s.State.KeepDays.ToString(CultureInfo.InvariantCulture), id =>
        {
            var days = int.Parse(id, CultureInfo.InvariantCulture);
            if (HistoryLimits.Shorter(Model.Current.State.KeepDays, days) && !Confirm("Clips older than this are removed from this PC now. Pins stay.")) { FillSettings(Model.Current, SignIn.EnabledSafe()); return; }
            Actions?.ChangeSetting(st => st.KeepDays = days);
        });
        Choices(ImageChoices, HistoryLimits.ImageMb.Select(k => (k.Mb.ToString(CultureInfo.InvariantCulture), k.Label)), s.State.ImageMb.ToString(CultureInfo.InvariantCulture), id =>
        {
            var mb = int.Parse(id, CultureInfo.InvariantCulture);
            if (mb < Model.Current.State.ImageMb && !Confirm("Older images beyond this space are removed from this PC now. Pins stay.")) { FillSettings(Model.Current, SignIn.EnabledSafe()); return; }
            Actions?.ChangeSetting(st => st.ImageMb = mb);
        });
        var me = s.MyId;
        DeviceList.Text = s.Peers.Count == 0 ? "Not connected yet." : string.Join("\n", s.Peers.Select(p => "•  " + p.Name + (p.Id == me ? "  (this PC)" : "")));
        _settingsFilling = false;
    }

    private bool Confirm(string message)
    {
        // The question takes focus from the flyout; keep the flyout open behind it.
        FlyoutWindow.HoldOpen = true;
        try { return MessageBox.Show(Window.GetWindow(this), message, "Clipboard", MessageBoxButton.OKCancel, MessageBoxImage.Question) == MessageBoxResult.OK; }
        finally { FlyoutWindow.HoldOpen = false; Window.GetWindow(this)?.Activate(); }
    }

    private void Choices(WrapPanel panel, System.Collections.Generic.IEnumerable<(string Id, string Label)> items, string current, Action<string> pick)
    {
        panel.Children.Clear();
        var group = panel.Name;
        foreach (var (id, label) in items)
        {
            var chip = new RadioButton { Style = (Style)FindResource("Chip"), Content = label, GroupName = group, IsChecked = id == current, Margin = new Thickness(0, 0, 6, 6) };
            chip.Click += (_, _) => { if (!_settingsFilling) pick(id); };
            panel.Children.Add(chip);
        }
    }

    private void Setting_Click(object sender, RoutedEventArgs e)
    {
        if (_settingsFilling) return;
        if (sender == AutoClipboard) Actions?.ChangeSetting(s => s.AutoClipboard = AutoClipboard.IsChecked == true);
        else if (sender == KeepLocal) Actions?.ChangeSetting(s => s.KeepLocal = KeepLocal.IsChecked == true);
        else if (sender == StartAtSignIn) Actions?.SetSignIn(StartAtSignIn.IsChecked == true);
    }

    private void Leave_Click(object sender, RoutedEventArgs e)
    {
        if (Confirm("This PC stops receiving clips. Its history stays here. To join again you need a new pairing code.")) Actions?.Leave();
    }

    /// <summary>Puts pairing fields in a state for previews and for a failed join.</summary>
    internal void SetPairingFields(string code, string name, bool busy)
    {
        CodeBox.Text = code; NameBox.Text = name; JoinButton.IsEnabled = !busy; JoinButton.Content = busy ? "Joining…" : "Join";
    }
}
