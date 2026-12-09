package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/** The panel's colours: three lights for the drifting glow, pinned rims and title gradient, and an
 *  accent for controls. Aurora is the original lavender, rose and teal; the rest are picked on the
 *  setup screen and apply the next time the panel opens, on this phone only. */
final class PanelTheme {
 static final String[] NAMES = {"aurora", "ocean", "mint", "sunset", "rose", "graphite", "custom"};
 static final String[] LABELS = {"Aurora", "Ocean", "Mint", "Sunset", "Rose", "Graphite", "Custom"};

 final String name;
 /** Opaque colours: the main light, the second and third lights, and the accent for controls. */
 final int primary, secondary, tertiary, accent;
 /** The title gradient's middle stop, the brightest stop of the card on the clipboard, and the two
  *  ends of a primary button. */
 final int titleMiddle, currentTop, buttonStart, buttonEnd;
 /** The three drifting light pools, already translucent. */
 final int[] pools;

 private PanelTheme(String name, int primary, int secondary, int tertiary, int accent, int titleMiddle,
                    int currentTop, int buttonStart, int buttonEnd, int[] pools) {
  this.name = name; this.primary = primary; this.secondary = secondary; this.tertiary = tertiary;
  this.accent = accent; this.titleMiddle = titleMiddle; this.currentTop = currentTop;
  this.buttonStart = buttonStart; this.buttonEnd = buttonEnd; this.pools = pools;
 }

 static SharedPreferences prefs(Context context) { return context.getSharedPreferences("panel_theme", Context.MODE_PRIVATE); }

 /** Original's fill: "living" (the colour mesh, default) or "classic" (drifting pools as before). */
 static final String FILL = "original_fill";
 /** How strongly the living colour shows: "calm" (default) or "rich". */
 static final String STRENGTH = "original_strength";
 /** The living palette (PanelPalette.NAMES). Kept apart from "theme", which stays Aurora Classic's
  *  colour; when unset it follows "theme" through PanelPalette.migrate. */
 static final String PALETTE = "palette";

 /** The most the backdrop blur can be turned up, as a percentage of the standard radius. */
 static final int BLUR_MAX = 300;

 /** The backdrop blur's strength as a percentage of the standard radius; 0 turns it off. */
 static int blur(Context context) { return Math.max(0, Math.min(BLUR_MAX, prefs(context).getInt("blur", 100))); }

 static PanelTheme load(Context context) {
  SharedPreferences p = prefs(context);
  return of(p.getString("theme", "aurora"), p.getInt("hue", 200));
 }

 static PanelTheme of(String name, int hue) {
  switch (name) {
   case "ocean": return derived(name, 0xFF5C8DFF, 0xFF23C6D9, 0xFF3DDBB0);
   case "mint": return derived(name, 0xFF3DDB8F, 0xFF7FE0EE, 0xFFC6F36B);
   case "sunset": return derived(name, 0xFFFF9F43, 0xFFFF6F91, 0xFFFFD166);
   case "rose": return derived(name, 0xFFF472B6, 0xFFC084FC, 0xFFFFB4A2);
   case "graphite": return derived(name, 0xFFB8C0CC, 0xFFE2E8F0, 0xFF8A94A6);
   case "custom": return derived(name, hsv(hue, 0.5f, 1f), hsv(hue + 40, 0.45f, 1f), hsv(hue - 50, 0.4f, 0.95f));
   case "nebula": case "northern_lights": case "peacock": case "halo": case "deep_sea": case "dusk_silk":
   case "blossom": case "saffron": case "midnight": return fromPalette(PanelPalette.named(name, hue));
   default: return new PanelTheme("aurora", 0xFF9B8CFF, 0xFFFF8FCF, 0xFF5FD4E8, 0xFFA99BFF, 0xFFC9BEFF, 0xFFB3A6FF,
    0xFFB9ADFF, 0xFFFFA3D8, new int[]{0x668B7CFF, 0x3DFF6FB5, 0x335FD4E8});
  }
 }

 /** The classic pools for one of the living palettes: its first three lights, lifted. */
 static PanelTheme fromPalette(PanelPalette p) {
  return derived(p.name, PanelPalette.toWhite(PanelPalette.opaque(p.lights[0]), 0.25f),
   PanelPalette.toWhite(PanelPalette.opaque(p.lights[1]), 0.25f), PanelPalette.toWhite(PanelPalette.opaque(p.lights[2]), 0.25f));
 }

 /** A theme from three lights, with the accent and highlights lifted toward white. */
 private static PanelTheme derived(String name, int primary, int secondary, int tertiary) {
  return new PanelTheme(name, primary, secondary, tertiary, mix(primary, 0.12f), mix(primary, 0.45f), mix(primary, 0.25f),
   mix(primary, 0.25f), mix(secondary, 0.3f), new int[]{alpha(primary, 0x66), alpha(secondary, 0x3D), alpha(tertiary, 0x33)});
 }

 /** The colour with a new alpha, 0..255. */
 static int alpha(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }

 private static int mix(int color, float white) {
  int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
  return Color.rgb(Math.round(r + (255 - r) * white), Math.round(g + (255 - g) * white), Math.round(b + (255 - b) * white));
 }

 private static int hsv(int hue, float saturation, float value) {
  return Color.HSVToColor(new float[]{((hue % 360) + 360) % 360, saturation, value});
 }
}
