using System;
using System.Collections.Generic;
using System.Windows;
using System.Windows.Media;

namespace Clipboard.Windows.App;

/// <summary>Colours from the approved mockup (Flyout by the clock), dark and light.</summary>
internal static class Theme
{
    private static Color C(string hex, double alpha = 1)
    {
        var c = (Color)ColorConverter.ConvertFromString(hex);
        c.A = (byte)Math.Round(alpha * 255);
        return c;
    }

    /// <summary>How the panel's own tint is drawn: over Windows' acrylic, solid (no acrylic), or as in
    /// the mockup over a simulated blur (previews only).</summary>
    public enum Backdrop { Acrylic, Solid, MockupBlur }

    private static Dictionary<string, Color> Dark(Backdrop backdrop) => new()
    {
        // Over Windows' acrylic the tint is lighter, since acrylic already darkens and blurs.
        ["Panel"] = C("#1E1B2E", backdrop switch { Backdrop.Acrylic => 0.50, Backdrop.MockupBlur => 0.62, _ => 0.97 }),
        ["PanelBorder"] = C("#FFFFFF", 0.16),
        ["PanelHighlight"] = C("#FFFFFF", 0.12),
        ["Card"] = C("#FFFFFF", 0.055),
        ["CardBorder"] = C("#FFFFFF", 0.10),
        ["CardHover"] = C("#FFFFFF", 0.11),
        ["Text"] = C("#F5F3FF"),
        ["Sub"] = C("#ECE9FF", 0.74),
        ["Faint"] = C("#ECE9FF", 0.60),
        ["Accent"] = C("#B3A8FF"),
        ["AccentInk"] = C("#17122E"),
        ["AccentSoft"] = C("#B3A8FF", 0.18),
        ["Input"] = C("#000000", 0.22),
        ["TextKindBg"] = C("#B3A8FF", 0.18), ["TextKindFg"] = C("#CFC8FF"),
        ["LinkKindBg"] = C("#5BC0FF", 0.18), ["LinkKindFg"] = C("#9BD8FF"),
        ["CodeKindBg"] = C("#6EE7AA", 0.16), ["CodeKindFg"] = C("#9EF0C4"),
        ["ImageKindBg"] = C("#FFAA78", 0.18), ["ImageKindFg"] = C("#FFC39E"),
        ["DevPixel"] = C("#5BC0FF"), ["DevMac"] = C("#FFB86B"), ["DevFold"] = C("#FF8AAE"), ["DevLocal"] = C("#8EE3B0"),
        ["DevOther1"] = C("#C9A8FF"), ["DevOther2"] = C("#7FE0D8"), ["DevOther3"] = C("#F5D76E"),
        ["Danger"] = C("#FF9AA8"),
    };

    private static Dictionary<string, Color> Light(Backdrop backdrop) => new()
    {
        ["Panel"] = C("#F8F7FF", backdrop switch { Backdrop.Acrylic => 0.62, Backdrop.MockupBlur => 0.68, _ => 0.98 }),
        ["PanelBorder"] = C("#FFFFFF", 0.80),
        ["PanelHighlight"] = C("#FFFFFF", 0.95),
        ["Card"] = C("#FFFFFF", 0.62),
        ["CardBorder"] = C("#1E1450", 0.10),
        ["CardHover"] = C("#FFFFFF", 0.92),
        ["Text"] = C("#15122A"),
        ["Sub"] = C("#45405E"),
        ["Faint"] = C("#5A5574"),
        ["Accent"] = C("#5A47E0"),
        ["AccentInk"] = C("#FFFFFF"),
        ["AccentSoft"] = C("#5A47E0", 0.13),
        ["Input"] = C("#FFFFFF", 0.72),
        ["TextKindBg"] = C("#5A47E0", 0.12), ["TextKindFg"] = C("#4A39C4"),
        ["LinkKindBg"] = C("#0A6FB0", 0.12), ["LinkKindFg"] = C("#0A5F98"),
        ["CodeKindBg"] = C("#148250", 0.12), ["CodeKindFg"] = C("#14704A"),
        ["ImageKindBg"] = C("#BE5A1E", 0.12), ["ImageKindFg"] = C("#9A4A12"),
        ["DevPixel"] = C("#0A6FB0"), ["DevMac"] = C("#A35A00"), ["DevFold"] = C("#B4234A"), ["DevLocal"] = C("#1E7A48"),
        ["DevOther1"] = C("#6B3FC4"), ["DevOther2"] = C("#0E7C74"), ["DevOther3"] = C("#8A6A00"),
        ["Danger"] = C("#B4233C"),
    };

    public static bool IsDark { get; private set; } = true;

    /// <summary>Fills (or refreshes) brushes in <paramref name="resources"/>; the XAML uses them as DynamicResource.</summary>
    public static void Apply(ResourceDictionary resources, bool dark, Backdrop backdrop)
    {
        IsDark = dark;
        foreach (var (name, color) in dark ? Dark(backdrop) : Light(backdrop))
        {
            var brush = new SolidColorBrush(color);
            brush.Freeze();
            resources[name] = brush;
        }
    }

    public static Brush Brush(ResourceDictionary resources, string name) => resources[name] as Brush ?? Brushes.Gray;

    /// <summary>A steady colour per device: the mockup's for Pixel, Mac and Fold, then a few more.</summary>
    public static string DeviceKey(string name, bool local)
    {
        if (local) return "DevLocal";
        var n = name.ToLowerInvariant();
        if (n.Contains("pixel")) return "DevPixel";
        if (n.Contains("mac")) return "DevMac";
        if (n.Contains("fold")) return "DevFold";
        var hash = 0;
        foreach (var ch in n) hash = (hash * 31 + ch) & 0x7FFFFFFF;
        return "DevOther" + (hash % 3 + 1);
    }
}
