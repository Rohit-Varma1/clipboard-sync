package com.rohitvarma.clipboard;

/** The colours of the Original panel's living mesh: a deep base, five lights, and the text, accent,
 *  card and capsule colours that go with them. Eleven are hand-tuned; Custom and "From the app" are
 *  grown from one seed colour. Plain Java (no Android types) so the colour maths is unit-tested.
 *
 *  Colours are ARGB ints. A light's alpha is how strongly it shows; the base's alpha is the glass's
 *  opacity over the blurred app behind it. Mixing happens in OKLab, so complementary lights stay
 *  clean instead of going muddy. */
final class PanelPalette {
 /** Pref values in display order. "app" takes its colours from the app the sheet is pulled over. */
 static final String[] NAMES = {"aurora", "nebula", "northern_lights", "peacock", "halo", "deep_sea", "dusk_silk",
  "blossom", "sunset", "saffron", "midnight", "custom", "app"};
 static final String[] LABELS = {"Aurora", "Nebula", "Northern Lights", "Peacock", "Halo", "Deep Sea", "Dusk Silk",
  "Blossom", "Sunset", "Saffron", "Midnight", "Custom", "From the app"};

 /** How strongly meta lines, times and hints are drawn in the secondary text colour. */
 static final int META_ALPHA = 0xC7;

 /** The glass's opacity with window blur on and off. */
 static final int SHELL_ALPHA = 0xD6, SOLID_ALPHA = 0xF5;

 final String name;
 final int base;
 /** Five lights: top-left, top-right, mid-left, mid-right, bottom. */
 final int[] lights;
 final int accent, textPrimary, textSecondary, cardFill;
 /** The title's gradient and the selected filter capsule's two ends. */
 final int titleStart, titleMiddle, titleEnd, capsuleStart, capsuleEnd;

 private PanelPalette(String name, int base, int[] lights, int accent, int textPrimary, int textSecondary, int cardFill,
                      int titleStart, int titleMiddle, int titleEnd, int capsuleStart, int capsuleEnd) {
  this.name = name; this.base = base; this.lights = lights; this.accent = accent; this.textPrimary = textPrimary;
  this.textSecondary = textSecondary; this.cardFill = cardFill; this.titleStart = titleStart; this.titleMiddle = titleMiddle;
  this.titleEnd = titleEnd; this.capsuleStart = capsuleStart; this.capsuleEnd = capsuleEnd;
 }

 /** Older pref values map to their successors, so a saved choice keeps its colour family. */
 static String migrate(String saved) {
  if (saved == null) return "aurora";
  switch (saved) {
   case "ocean": return "deep_sea";
   case "mint": return "northern_lights";
   case "rose": return "blossom";
   case "graphite": return "midnight";
   default:
    for (String name : NAMES) if (name.equals(saved)) return saved;
    return "aurora";
  }
 }

 /** A built-in palette, Custom from a hue (0..359), or Aurora for anything unknown. "app" without a
  *  seed falls back to Aurora; the panel replaces it with {@link #seeded} once it knows the app. */
 static PanelPalette named(String name, int hue) {
  switch (migrate(name)) {
   case "nebula": return tuned("nebula", 0xD6110427, new int[]{0xE68A3FD7, 0xBF0DA6A6, 0xCC3F229A, 0xCCC73996, 0xB31A2C7E}, 0xFFD5B2FE, 0xFFFBF9FF, 0xFFEBE4FA);
   case "northern_lights": return tuned("northern_lights", 0xD600111F, new int[]{0xE614A26B, 0xCC6C4EC8, 0xB30F8076, 0xB3A2419D, 0xCC013A68}, 0xFF7DEABD, 0xFFF5FBFE, 0xFFD3EDF6);
   case "peacock": return tuned("peacock", 0xD6001315, new int[]{0xE6019488, 0xD9325AC2, 0xB3269E5F, 0xBF0A787C, 0xA643368E}, 0xFFF0C551, 0xFFF4FCFC, 0xFFD2EFEE);
   case "halo": return tuned("halo", 0xD616051A, new int[]{0xE6D07332, 0xD9C94258, 0xBF8861C3, 0xB85F6BBF, 0xB3844098}, 0xFFFDB990, 0xFFFDF8FD, 0xFFF4E1F2);
   case "deep_sea": return tuned("deep_sea", 0xD6000F27, new int[]{0xE60E61CA, 0xCC19A0B9, 0xB3423AB7, 0xB3014C97, 0xCC013159}, 0xFF88CDFD, 0xFFF6FBFF, 0xFFD8EBFB);
   case "dusk_silk": return tuned("dusk_silk", 0xD60C0725, new int[]{0xE64B44CA, 0xD9E86154, 0xA62E49B2, 0xC7ED914C, 0xB3632895}, 0xFFFEAE8B, 0xFFFAF9FF, 0xFFE7E5FB);
   case "blossom": return tuned("blossom", 0xD6210617, new int[]{0xE6C13178, 0xCCC57683, 0xB37A349E, 0xB3B2504B, 0xCC5E0E4B}, 0xFFFDB1CE, 0xFFFFF8FB, 0xFFF9E0EB);
   case "sunset": return tuned("sunset", 0xD61B061A, new int[]{0xE6DF6F2A, 0xD9CD345D, 0xB3692D88, 0xB3DC9B2F, 0xCC472077}, 0xFFFFB891, 0xFFFFF8F8, 0xFFFCE0E0);
   case "saffron": return tuned("saffron", 0xD6210508, new int[]{0xE6DB730F, 0xD9CC3C44, 0xB3942464, 0xB3C55633, 0xCC58154D}, 0xFFFEC766, 0xFFFFF9F6, 0xFFFBE2D9);
   case "midnight": return tuned("midnight", 0xD6050A1C, new int[]{0xCC5061B3, 0x99734F99, 0x8C2A7F88, 0x99484381, 0xB3183356}, 0xFFB2C2F9, 0xFFF8FAFF, 0xFFE0E7FD);
   case "custom": return custom(hue);
   default:
    // Aurora keeps today's accent, title gradient and capsule, so it still reads as Aurora.
    return new PanelPalette("aurora", 0xD6140A32, new int[]{0xE68271E6, 0xCCD65997, 0xA616A4B5, 0xB3974DAD, 0xCC3643AE},
     0xFFA99BFF, 0xFFFAF9FF, 0xFFE6E5FB, 0x5C140A32, 0xFFF4F1FA, 0xFFC9BEFF, 0xFFFF8FCF, 0xFFB9ADFF, 0xFFFFA3D8);
  }
 }

 private static final PanelPalette[] CUSTOM = new PanelPalette[360];

 /** Custom grown from a hue, kept once grown (palettes never change after they're made). */
 private static synchronized PanelPalette custom(int hue) {
  int h = ((hue % 360) + 360) % 360;
  if (CUSTOM[h] == null) CUSTOM[h] = seeded("custom", hsv(h, 0.5f, 1f));
  return CUSTOM[h];
 }

 /** A hand-tuned palette. Its capsule runs from the first light to the second, each lifted toward
  *  white, and its title from white through both, as in the approved renders. */
 private static PanelPalette tuned(String name, int base, int[] lights, int accent, int textPrimary, int textSecondary) {
  int capA = toWhite(opaque(lights[0]), 0.28f), capB = toWhite(opaque(lights[1]), 0.30f);
  return new PanelPalette(name, base, lights, accent, textPrimary, textSecondary, (0x5C << 24) | (base & 0xFFFFFF),
   0xFFFFFFFF, toWhite(capA, 0.30f), toWhite(capB, 0.20f), capA, capB);
 }

 /** A whole palette from one colour (an app's icon, a copied colour, Custom's hue), in the shape of
  *  Aurora's own geometry, guarded against olive and brown and checked for readable text. Grey seeds
  *  (chroma below 0.04) give Aurora: there is no colour to grow from. */
 static PanelPalette seeded(String name, int seed) {
  float[] lch = toOklch(seed);
  if (lch[1] < 0.04f) { PanelPalette aurora = named("aurora", 0); return aurora.renamed(name); }
  float h = lch[2], cp = clamp(lch[1], 0.10f, 0.17f);
  boolean warm = h < 75f || h > 300f;
  float[][] spec = { // hue offset, lightness, chroma, alpha
   {0f, 0.62f, cp, 0xE6}, {58f, 0.64f, Math.min(0.16f, 0.95f * cp), 0xCC}, {-77f, 0.66f, Math.min(0.11f, 0.66f * cp), 0xA6},
   {29f, 0.55f, 0.9f * cp, 0xB3}, {-12f, 0.42f, 0.85f * cp, 0xCC}};
  int baseColor = oklch(0.18f, 0.05f, h), base = (SHELL_ALPHA << 24) | (baseColor & 0xFFFFFF);
  float lift = 0f;
  int[] lights = new int[5];
  // Lower the lights a little at a time until white and secondary text both stay readable.
  for (int attempt = 0; attempt < 12; attempt++) {
   for (int i = 0; i < 5; i++) {
    float hue = guard(h + spec[i][0], h, warm);
    lights[i] = ((int) spec[i][3] << 24) | (oklch(spec[i][1] - lift, spec[i][2], hue) & 0xFFFFFF);
   }
   int textSecondary = oklch(0.93f, 0.03f, h);
   if (worstHeaderContrast(base, lights, 0xFFFFFFFF) >= 4.5 && worstHeaderContrast(base, lights, textSecondary) >= 4.5) break;
   lift += 0.02f;
  }
  int accent = oklch(0.80f, Math.min(0.13f, cp), h), textPrimary = oklch(0.985f, 0.008f, h), textSecondary = oklch(0.93f, 0.03f, h);
  int capA = toWhite(opaque(lights[0]), 0.28f), capB = toWhite(opaque(lights[1]), 0.30f);
  return new PanelPalette(name, base, lights, accent, textPrimary, textSecondary, (0x5C << 24) | (base & 0xFFFFFF),
   0xFFFFFFFF, toWhite(capA, 0.30f), toWhite(capB, 0.20f), capA, capB);
 }

 private PanelPalette renamed(String newName) {
  return new PanelPalette(newName, base, lights, accent, textPrimary, textSecondary, cardFill, titleStart, titleMiddle, titleEnd, capsuleStart, capsuleEnd);
 }

 /** Hues between olive and brown look cheap on dark glass: warm seeds turn them coral or rose,
  *  cool seeds swing them well away. */
 private static float guard(float hue, float seedHue, boolean warm) {
  float h = ((hue % 360f) + 360f) % 360f;
  if (h < 55f || h > 135f) return h;
  if (warm) return h < 95f ? 30f : 350f;
  return (seedHue + 140f) % 360f;
 }

 // ---- Readability model -------------------------------------------------------------------
 /** The cap on how strongly the lights show behind the header (the "Calm" strength). */
 static final float HEADER_CAP = 0.62f;
 /** Backdrops behind the glass once blurred and dimmed by 26%: a dark chat, a saturated image and a
  *  white app. */
 private static final int[] BACKDROPS = {0xFF0A0D0F, 0xFF2C1446, 0xFFBDBDBD};

 /** The lowest contrast of {@code text} where the header's words sit (left 6–60% of the width,
  *  5–14% of the height), over a whole drift loop and over every backdrop, at the Calm strength. */
 static double worstHeaderContrast(int base, int[] lights, int text) {
  double worst = Double.MAX_VALUE;
  float alpha = (base >>> 24) / 255f;
  float[] b = toOklab(base);
  float[][] labs = new float[5][];
  float[] alphas = new float[5];
  for (int i = 0; i < 5; i++) { labs[i] = toOklab(lights[i]); alphas[i] = (lights[i] >>> 24) / 255f; }
  for (int step = 0; step < 24; step++) {
   float t = step / 24f;
   for (float y = 0.05f; y <= 0.141f; y += 0.03f)
    for (float x = 0.06f; x <= 0.601f; x += 0.06f) {
     int mixed = field(b, labs, alphas, x, y, t, 0.85f, HEADER_CAP, 0.07f);
     for (int backdrop : BACKDROPS) worst = Math.min(worst, contrast(text, over(mixed, alpha, backdrop)));
    }
  }
  return worst;
 }

 /** The lowest contrast of {@code text} drawn at {@code alpha} on a card in the list (the card's
  *  tint over the mesh, 30–95% down the sheet), over a whole loop and every backdrop. */
 static double worstCardContrast(int base, int[] lights, int cardFill, int text, int alpha) {
  double worst = Double.MAX_VALUE;
  float glass = (base >>> 24) / 255f, card = (cardFill >>> 24) / 255f, a = alpha / 255f;
  float[] b = toOklab(base);
  float[][] labs = new float[5][];
  float[] alphas = new float[5];
  for (int i = 0; i < 5; i++) { labs[i] = toOklab(lights[i]); alphas[i] = (lights[i] >>> 24) / 255f; }
  for (int step = 0; step < 24; step += 2) {
   float t = step / 24f;
   for (float y = 0.30f; y <= 0.951f; y += 0.13f)
    for (float x = 0.08f; x <= 0.921f; x += 0.12f) {
     int mixed = field(b, labs, alphas, x, y, t, 0.85f, HEADER_CAP, 0.07f);
     for (int backdrop : BACKDROPS) {
      int under = over(cardFill | 0xFF000000, card, over(mixed, glass, backdrop));
      worst = Math.min(worst, contrast(over(text | 0xFF000000, a, under), under));
     }
    }
  }
  return worst;
 }

 // ---- The mesh field, exactly as the shader draws it ----------------------------------------
 /** Light homes as fractions of the sheet, and how many turns each makes per loop. */
 static final float[][] HOMES = {{0.10f, 0.04f}, {0.95f, 0.15f}, {0.04f, 0.50f}, {0.94f, 0.68f}, {0.45f, 0.98f}};
 static final int[] TURNS = {1, 2, 1, 2, 1};
 /** The side sheet's size in dp, which the light positions and spread are tuned for. */
 static final float SHEET_W = 350f, SHEET_H = 677f, SIGMA = 158f;

 /** Where light {@code i} is at loop time {@code t} (0..1), as fractions of the sheet. */
 static float[] lightAt(int i, float t) {
  double a = 2 * Math.PI * (t * TURNS[i] + 0.23 * i);
  return new float[]{HOMES[i][0] + 0.10f * (float) Math.sin(a), HOMES[i][1] + 0.05f * (float) Math.cos(a)};
 }

 /** The opaque mesh colour at (x, y) in sheet fractions: Gaussian-weighted lights averaged in OKLab,
  *  shown at most {@code capTop} strong (easing down by {@code capDrop} below the header), and the
  *  veil that darkens the list area by 14%. */
 static int field(int base, int[] lights, float x, float y, float t, float intensity, float capTop, float capDrop) {
  float[][] labs = new float[5][];
  float[] alphas = new float[5];
  for (int i = 0; i < 5; i++) { labs[i] = toOklab(lights[i]); alphas[i] = (lights[i] >>> 24) / 255f; }
  return field(toOklab(base), labs, alphas, x, y, t, intensity, capTop, capDrop);
 }

 private static int field(float[] b, float[][] labs, float[] alphas, float x, float y, float t, float intensity, float capTop, float capDrop) {
  float sw = 0, sa = 0, l = 0, a = 0, bb = 0;
  for (int i = 0; i < 5; i++) {
   float[] p = lightAt(i, t);
   float dx = (x - p[0]) * SHEET_W, dy = (y - p[1]) * SHEET_H;
   float w = (float) Math.exp(-(dx * dx + dy * dy) / (2 * SIGMA * SIGMA));
   float[] lab = labs[i];
   sw += w; sa += w * alphas[i]; l += w * lab[0]; a += w * lab[1]; bb += w * lab[2];
  }
  float ease = smoothstep(0.17f, 0.36f, y);
  float s = Math.min(intensity * sa / sw, capTop - capDrop * ease);
  int c = fromOklab(new float[]{b[0] + (l / sw - b[0]) * s, b[1] + (a / sw - b[1]) * s, b[2] + (bb / sw - b[2]) * s});
  float veil = 1f - 0.14f * ease;
  return 0xFF000000 | (Math.round(((c >> 16) & 255) * veil) << 16) | (Math.round(((c >> 8) & 255) * veil) << 8) | Math.round((c & 255) * veil);
 }

 static float smoothstep(float edge0, float edge1, float x) {
  float t = clamp((x - edge0) / (edge1 - edge0), 0f, 1f);
  return t * t * (3 - 2 * t);
 }

 /** WCAG contrast ratio between two opaque colours. */
 static double contrast(int a, int b) {
  double la = luminance(a), lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
 }

 private static double luminance(int c) {
  return 0.2126 * toLinear((c >> 16) & 255) + 0.7152 * toLinear((c >> 8) & 255) + 0.0722 * toLinear(c & 255);
 }

 /** {@code top} at {@code alpha} composited over an opaque colour. */
 static int over(int top, float alpha, int under) {
  int r = Math.round(((top >> 16) & 255) * alpha + ((under >> 16) & 255) * (1 - alpha));
  int g = Math.round(((top >> 8) & 255) * alpha + ((under >> 8) & 255) * (1 - alpha));
  int b = Math.round((top & 255) * alpha + (under & 255) * (1 - alpha));
  return 0xFF000000 | (r << 16) | (g << 8) | b;
 }

 // ---- OKLab -------------------------------------------------------------------------------
 static float toLinear(int channel) {
  float c = channel / 255f;
  return c <= 0.04045f ? c / 12.92f : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
 }

 static int toChannel(float linear) {
  float c = clamp(linear, 0f, 1f);
  float s = c <= 0.0031308f ? 12.92f * c : 1.055f * (float) Math.pow(c, 1 / 2.4f) - 0.055f;
  return Math.round(s * 255f);
 }

 /** OKLab of a colour's RGB (alpha ignored). */
 static float[] toOklab(int color) {
  float r = toLinear((color >> 16) & 255), g = toLinear((color >> 8) & 255), b = toLinear(color & 255);
  float l = (float) Math.cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b);
  float m = (float) Math.cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b);
  float s = (float) Math.cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b);
  return new float[]{0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s,
   1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s,
   0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s};
 }

 /** An opaque colour from OKLab, clipped to sRGB. */
 static int fromOklab(float[] lab) {
  float l = cube(lab[0] + 0.3963377774f * lab[1] + 0.2158037573f * lab[2]);
  float m = cube(lab[0] - 0.1055613458f * lab[1] - 0.0638541728f * lab[2]);
  float s = cube(lab[0] - 0.0894841775f * lab[1] - 1.2914855480f * lab[2]);
  int r = toChannel(4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s);
  int g = toChannel(-1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s);
  int b = toChannel(-0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s);
  return 0xFF000000 | (r << 16) | (g << 8) | b;
 }

 static float[] toOklch(int color) {
  float[] lab = toOklab(color);
  float h = (float) Math.toDegrees(Math.atan2(lab[2], lab[1]));
  return new float[]{lab[0], (float) Math.hypot(lab[1], lab[2]), (h + 360f) % 360f};
 }

 static int oklch(float l, float c, float hue) {
  double r = Math.toRadians(hue);
  return fromOklab(new float[]{l, (float) (c * Math.cos(r)), (float) (c * Math.sin(r))});
 }

 /** The colour moved toward white by {@code amount} (0..1), opaque. */
 static int toWhite(int color, float amount) {
  int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
  return 0xFF000000 | (Math.round(r + (255 - r) * amount) << 16) | (Math.round(g + (255 - g) * amount) << 8) | Math.round(b + (255 - b) * amount);
 }

 static int opaque(int color) { return color | 0xFF000000; }
 static int withAlpha(int color, int alpha) { return (color & 0xFFFFFF) | (alpha << 24); }

 private static int hsv(int hue, float saturation, float value) {
  float h = ((hue % 360) + 360) % 360 / 60f, c = value * saturation, x = c * (1 - Math.abs(h % 2 - 1)), m = value - c;
  float r, g, b;
  if (h < 1) { r = c; g = x; b = 0; } else if (h < 2) { r = x; g = c; b = 0; } else if (h < 3) { r = 0; g = c; b = x; }
  else if (h < 4) { r = 0; g = x; b = c; } else if (h < 5) { r = x; g = 0; b = c; } else { r = c; g = 0; b = x; }
  return 0xFF000000 | (Math.round((r + m) * 255) << 16) | (Math.round((g + m) * 255) << 8) | Math.round((b + m) * 255);
 }

 private static float cube(float v) { return v * v * v; }
 private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
