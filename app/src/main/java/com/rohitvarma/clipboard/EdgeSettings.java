package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/** This phone's edge handle. Settings stay on the device: each phone chooses whether it wants a
 *  handle, on which edge, and where along it. */
final class EdgeSettings {
 static final int MIN_LENGTH = 60, MAX_LENGTH = 200, MIN_WIDTH = 2, MAX_WIDTH = 16;
 /** Jelly's wobble by default: half the first Jelly's, which was too intense. */
 static final int DEFAULT_WOBBLE = 45;
 /** How strongly a drawn opening bends the glass by default; 0 is its plainest, 100 its wildest. */
 static final int DEFAULT_STRENGTH = 60;
 static final int MIN_SPEED = 50, MAX_SPEED = 200;
 // Match app follows the app on screen; then GestureControl's handle colours, the panel's own Aurora
 // gradient and a custom hue.
 static final String[] COLORS = {"adaptive", "white", "aurora", "purple", "blue", "cyan", "pink", "orange", "custom"};
 static final String[] COLOR_LABELS = {"Match app", "White", "Aurora", "Purple", "Blue", "Cyan", "Pink", "Orange", "Custom"};
 private static final int[] COLOR_VALUES = {0xFFF2F6FA, 0xFFF2F6FA, 0xFFB9ADFF, 0xFF9C6ADE, 0xFF5C7CFA, 0xFF23C6D9, 0xFFF06292, 0xFFFF9F43, 0};
 final boolean enabled, left, hideInFullscreen;
 /** For Match app, where its colour comes from: the focused app's icon ("icon", as Quick apps' glow),
  *  the most eye-catching colour on screen ("accent"), or the strip beside the handle ("beside"). */
 final String follow;
 /** For Match app: only the strip beside the handle is sampled, rather than the whole app. */
 final boolean besideHandle;
 /** For Match app: wear the app's own colour (blend) rather than a lifted or deepened shade of it (glass). */
 final boolean blend;
 /** Glass rather than a solid line: Match app's Look, or the Look chosen for a fixed colour. */
 final boolean glass;
 /** Glass's highlight slides along the handle as the phone tilts. */
 final boolean shimmer;
 /** Centre of the handle as a fraction of the screen height, so it keeps its place on rotation. */
 final float position;
 final int lengthDp, widthDp, transparency, hue;
 /** How much the Jelly opening stretches and wobbles, 0 to 100. */
 final int wobble;
 /** The opening's pace as a percentage of its own, and its bounce: 0 none, 50 its own, 100 springy. */
 final int speed, bounce;
 /** The closing's pace as a percentage of its own. Reverse's own pace is the opening's. */
 final int closeSpeed;
 /** Debug builds only: plays every opening and closing this many times slower, for frame checks. */
 final int debugSlow;
 /** Dressing any opening can wear, 0 (none) to 100: colours pulling apart while the sheet moves,
  *  and a band of light crossing the glass as it arrives. */
 final int split, glint;
 private final int strength;
 final String colorName, motion, closing;
 /** The handle's colour; for Aurora, the lavender its gradient starts from. */
 final int color;

 private EdgeSettings(SharedPreferences p) {
  enabled = p.getBoolean("enabled", false);
  left = p.getBoolean("left", false);
  hideInFullscreen = p.getBoolean("hide_fullscreen", true);
  position = Math.max(0f, Math.min(1f, p.getFloat("position", 0.15f)));
  lengthDp = clamp(p.getInt("length", 120), MIN_LENGTH, MAX_LENGTH);
  widthDp = clamp(p.getInt("width", 6), MIN_WIDTH, MAX_WIDTH);
  transparency = clamp(p.getInt("transparency", 40), 0, 100);
  hue = clamp(p.getInt("hue", 200), 0, 359);
  wobble = clamp(p.getInt("jelly_wobble", DEFAULT_WOBBLE), 0, 100);
  String name = p.getString("color", "white");
  colorName = java.util.Arrays.asList(COLORS).contains(name) ? name : "white";
  color = colorFor(colorName, hue);
  motion = SideMotion.valid(p.getString("motion", SideMotion.STYLES[0]));
  closing = SideMotion.validClosing(p.getString("closing", SideMotion.CLOSINGS[0]));
  speed = clamp(p.getInt("open_speed", 100), MIN_SPEED, MAX_SPEED);
  bounce = clamp(p.getInt("open_bounce", 50), 0, 100);
  closeSpeed = clamp(p.getInt("close_speed", 100), MIN_SPEED, MAX_SPEED);
  debugSlow = BuildConfig.DEBUG ? clamp(p.getInt("debug_slow", 1), 1, 40) : 1;
  split = clamp(p.getInt("open_split", 0), 0, 100);
  glint = clamp(p.getInt("open_glint", 0), 0, 100);
  strength = clamp(p.getInt(strengthKey(motion), DEFAULT_STRENGTH), 0, 100);
  // Before Icon and Accent existed, "app" meant the whole app's main colour; Icon took its place.
  String area = p.getString("tint_area", "icon");
  follow = "beside".equals(area) || "accent".equals(area) ? area : "icon";
  besideHandle = "beside".equals(follow);
  blend = "blend".equals(p.getString("tint_tone", "glass"));
  shimmer = p.getBoolean("tint_shimmer", true);
  glass = adaptive() ? !blend : "glass".equals(p.getString("look", "solid"));
 }

 /** Each drawn opening remembers its own strength. */
 static String strengthKey(String style) { return "strength_" + style; }

 /** The strength of the chosen opening; the sheet asks by name because a stored opening this
  *  phone cannot play falls back to another. */
 int strength(String style) { return style.equals(motion) ? strength : DEFAULT_STRENGTH; }

 boolean aurora() { return "aurora".equals(colorName); }
 boolean adaptive() { return "adaptive".equals(colorName); }

 static int colorFor(String name, int hue) {
  if ("custom".equals(name)) return Color.HSVToColor(new float[]{hue, 0.62f, 1f});
  for (int i = 0; i < COLORS.length; i++) if (COLORS[i].equals(name)) return COLOR_VALUES[i];
  return COLOR_VALUES[0];
 }

 static SharedPreferences prefs(Context context) {
  return context.getSharedPreferences("edge", Context.MODE_PRIVATE);
 }

 static EdgeSettings load(Context context) { return new EdgeSettings(prefs(context)); }

 private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
