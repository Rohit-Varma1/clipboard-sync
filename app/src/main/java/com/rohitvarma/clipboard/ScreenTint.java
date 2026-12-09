package com.rohitvarma.clipboard;

/** Colour arithmetic for the "Match app" edge handle, kept free of Android classes so it runs the
 *  same in the shell helper, the app and unit tests. Colours are opaque ARGB ints; 0 means unknown. */
final class ScreenTint {
 private ScreenTint() {}

 /** The most common colour among {@code pixels}, from coarse 3-bit-per-channel buckets so that soft
  *  gradients and anti-aliased text still count as one colour; the bucket's average is returned. */
 static int dominant(int[] pixels) { return colors(pixels)[1]; }

 /** The accent and the most common colour among {@code pixels}, from the same buckets. The accent
  *  is the most eye-catching bright colour that covers at least 1/250 of them, such as WhatsApp's
  *  green buttons on its dark lists, or 0 when nothing qualifies. Solid buttons fill one bucket while
  *  a photo's colours scatter, and a dim photo tone is not bright enough to count. */
 static int[] colors(int[] pixels) {
  int[] counts = new int[512];
  long[] red = new long[512], green = new long[512], blue = new long[512];
  int best = -1, total = 0;
  for (int p : pixels) {
   if ((p >>> 24) < 0x80) continue;
   int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
   int key = (r >> 5) << 6 | (g >> 5) << 3 | (b >> 5);
   counts[key]++; red[key] += r; green[key] += g; blue[key] += b; total++;
   if (best < 0 || counts[key] > counts[best]) best = key;
  }
  if (best < 0) return new int[]{0, 0};
  int accent = 0;
  float score = 0f;
  for (int key = 0; key < 512; key++) {
   int n = counts[key];
   if (n == 0 || n * 250 < total) continue;
   int c = rgb((int) (red[key] / n), (int) (green[key] / n), (int) (blue[key] / n));
   int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255, max = Math.max(r, Math.max(g, b));
   float chroma = (max - Math.min(r, Math.min(g, b))) / 255f;
   if (chroma < 0.3f || max < 128) continue;
   if (n * chroma * chroma > score) { score = n * chroma * chroma; accent = c; }
  }
  int n = counts[best];
  return new int[]{accent, rgb((int) (red[best] / n), (int) (green[best] / n), (int) (blue[best] / n))};
 }

 /** An app's signature colour from its icon's {@code pixels}, as GestureControl's Quick apps glow
  *  reads it: the most prominent vivid hue family, evened out to a bright tone, or 0 when too little
  *  of the icon carries colour (black and white icons such as X). {@code minWeight} is roughly how
  *  many fully vivid pixels that takes. */
 static int iconColor(int[] pixels, float minWeight) {
  final int buckets = 24;
  float[] weights = new float[buckets], hues = new float[buckets], saturations = new float[buckets];
  for (int p : pixels) {
   if ((p >>> 24) < 0x80) continue;
   float[] c = hsv(p);
   if (c[1] < 0.28f || c[2] < 0.22f) continue;
   float weight = c[1] * c[2];
   int bucket = Math.min(buckets - 1, (int) (c[0] / (360f / buckets)));
   weights[bucket] += weight; hues[bucket] += c[0] * weight; saturations[bucket] += c[1] * weight;
  }
  int best = 0;
  for (int i = 1; i < buckets; i++) if (weights[i] > weights[best]) best = i;
  float weight = weights[best];
  if (weight < minWeight || weight <= 0f) return 0;
  return fromHsv(new float[]{hues[best] / weight, clamp(saturations[best] / weight, 0.42f, 0.72f), 0.93f});
 }

 /** The home screen's colour from the wallpaper's own colours (most prominent first), exactly as
  *  GestureControl's panels take it there ({@code WallpaperTheme} and {@code ColorPick.wallpaperHues}):
  *  the first one with real colour in it, evened out to a bright tone, or 0 for a grey or black
  *  wallpaper. */
 static int wallpaperColor(int... candidates) {
  for (int c : candidates) {
   if (c == 0) continue;
   float[] hsv = hsv(c);
   if (hsv[1] >= 0.22f && hsv[2] >= 0.15f) return fromHsv(new float[]{hsv[0], clamp(hsv[1], 0.40f, 0.70f), 0.95f});
  }
  return 0;
 }

 /** Whether two colours differ by more than a shade or two, the wobble of sampling one screen. */
 static boolean noticeablyDifferent(int a, int b) {
  return Math.abs(((a >> 16) & 255) - ((b >> 16) & 255)) + Math.abs(((a >> 8) & 255) - ((b >> 8) & 255))
   + Math.abs((a & 255) - (b & 255)) > 18;
 }

 /** Perceived lightness from 0 (black) to 1 (white). */
 static float lightness(int color) {
  return (0.2126f * ((color >> 16) & 255) + 0.7152f * ((color >> 8) & 255) + 0.0722f * (color & 255)) / 255f;
 }

 static boolean dark(int color) { return lightness(color) < 0.5f; }

 /** The handle's colour for an app whose main colour is {@code app}, over a backdrop that is
  *  {@code dark} right behind the handle. Glass keeps the app's hue but lifts it over dark backdrops
  *  and deepens it over light ones, so it never vanishes; Blend wears the app's own colour with only
  *  a hint of separation. */
 static int handle(int app, boolean glass, boolean dark) {
  float[] hsv = hsv(app);
  if (glass) {
   if (dark) { hsv[1] *= 0.8f; hsv[2] = clamp(hsv[2] + 0.45f, 0.5f, 0.95f); }
   else { hsv[1] = Math.min(1f, hsv[1] * 1.1f); hsv[2] = clamp(hsv[2] - 0.42f, 0.2f, 0.6f); }
  } else {
   hsv[2] = clamp(hsv[2] + (dark ? 0.1f : -0.1f), 0f, 1f);
  }
  return fromHsv(hsv);
 }

 /** {@code a} moved toward {@code b} by {@code amount} (0 to 1). */
 static int mix(int a, int b, float amount) {
  return rgb(Math.round(((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * amount),
   Math.round(((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * amount),
   Math.round((a & 255) + ((b & 255) - (a & 255)) * amount));
 }

 /** Where a highlight sits along a vertical glass rod, 0 at its top and 1 at its bottom, for a
  *  light overhead: near the top while the phone stands upright, sliding down as it tips back. */
 static float lightAlong(float upright) {
  return Math.max(0.1f, Math.min(0.9f, 0.12f + 0.76f * (1f - upright)));
 }

 /** Moves {@code color} toward white by {@code amount} (0 to 1). */
 static int lighten(int color, float amount) {
  int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
  return rgb(Math.round(r + (255 - r) * amount), Math.round(g + (255 - g) * amount), Math.round(b + (255 - b) * amount));
 }

 static float[] hsv(int color) {
  float r = ((color >> 16) & 255) / 255f, g = ((color >> 8) & 255) / 255f, b = (color & 255) / 255f;
  float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b)), range = max - min;
  float hue = 0f;
  if (range > 0f) {
   if (max == r) hue = 60f * (((g - b) / range) % 6f);
   else if (max == g) hue = 60f * ((b - r) / range + 2f);
   else hue = 60f * ((r - g) / range + 4f);
  }
  if (hue < 0f) hue += 360f;
  return new float[]{hue, max == 0f ? 0f : range / max, max};
 }

 static int fromHsv(float[] hsv) {
  float c = hsv[2] * hsv[1], x = c * (1 - Math.abs((hsv[0] / 60f) % 2f - 1)), m = hsv[2] - c;
  float r, g, b;
  int sector = (int) (hsv[0] / 60f) % 6;
  switch (sector) {
   case 0: r = c; g = x; b = 0; break;
   case 1: r = x; g = c; b = 0; break;
   case 2: r = 0; g = c; b = x; break;
   case 3: r = 0; g = x; b = c; break;
   case 4: r = x; g = 0; b = c; break;
   default: r = c; g = 0; b = x; break;
  }
  return rgb(Math.round((r + m) * 255), Math.round((g + m) * 255), Math.round((b + m) * 255));
 }

 private static int rgb(int r, int g, int b) { return 0xFF000000 | clamp8(r) << 16 | clamp8(g) << 8 | clamp8(b); }
 private static int clamp8(int v) { return Math.max(0, Math.min(255, v)); }
 private static float clamp(float v, float min, float max) { return Math.max(min, Math.min(max, v)); }
}
