package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.RuntimeShader;
import android.os.Build;
import androidx.annotation.RequiresApi;
import android.graphics.drawable.Drawable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** The look of the drawn glass while a panel is open: which style, the value of every dial, the
 *  light colours and where the light is (tilt moves it). Looks are ready-made sets of dial values;
 *  Glow scales all the light at once; the dials themselves are saved per style. */
final class GlassLook {
 enum Style { LIQUID("liquid"), SMOKED("smoked"); final String id; Style(String id) { this.id = id; } }

 /** Every dial the tuner shows under Fine-tune. Defaults come from each style's first look. */
 enum Dial {
  SMOKE("smoke", "Darkness", "Glass", "How dark the glass is. Lower shows more of the app behind."),
  FROST("frost", "Frost glow", "Glass", "Milky light inside the glass."),
  BODY_COLOUR("body_colour", "Colour in the glass", "Glass", "A wash of the light colours inside the glass."),
  GRAIN("grain", "Grain", "Glass", "Fine frosted texture on the glass."),
  EDGE("edge", "Edge line", "Edges", "The bright hairline around each piece of glass."),
  RIM("rim", "Edge thickness", "Edges", "How wide the rounded edge looks."),
  GLOW("glow", "Edge glow", "Edges", "Light glowing in from the edges."),
  DEPTH("depth", "Glow depth", "Edges", "How far that glow reaches inward."),
  BLOOM("bloom", "Bloom", "Edges", "Glow spilling outside the panel."),
  CORNER("corner", "Roundness", "Edges", "How round the corners are."),
  INNER("inner", "Light on cards & buttons", "Light", "Cards' and buttons' share of the light. The panel's edge always gets it all."),
  GLOSS("gloss", "Gloss", "Light", "The bright shine where an edge faces the light."),
  GLOSS_SIZE("gloss_size", "Gloss size", "Light", "A small sharp shine, or a long soft one."),
  SHEEN("sheen", "Face reflection", "Light", "A soft reflection across the glass surface."),
  COLOUR("colour", "Light colour", "Light", "White light, or the full light colours."),
  ANGLE("angle", "Light direction", "Light", "Where the light comes from (same as the round pad)."),
  TILT("tilt", "Tilt response", "Light", "How far tilting the phone moves the light.");
  final String key, label, group, hint;
  Dial(String key, String label, String group, String hint) { this.key = key; this.label = label; this.group = group; this.hint = hint; }
  float defaultFor(Style style) { return presets(style).get(0).values[ordinal()]; }
  /** Dials that change the outline itself; their shaders are rebuilt instead of updated. */
  boolean geometry() { return this == CORNER; }
  /** Dials that only move the light. */
  boolean light() { return this == ANGLE || this == TILT || this == COLOUR; }
 }

 /** A ready-made look: a value for every dial, in {@link Dial} order. */
 static final class Preset {
  final String id, label; final float[] values;
  Preset(String id, String label, float... values) {
   if (values.length != Dial.values().length) throw new IllegalArgumentException(id);
   this.id = id; this.label = label; this.values = values;
  }
 }

 //                          smoke frost body grain edge  rim  glow depth bloom corner inner gloss gsize sheen colour angle tilt
 private static final List<Preset> LIQUID_LOOKS = List.of(
  new Preset("calm", "Calm",       .45f, .40f, .15f, .40f, .55f, .45f, .40f, .50f, .35f, .50f, .22f, .50f, .30f, .30f, .75f, .625f, .60f),
  new Preset("clear", "Clear",     .05f, .05f, 0f,   .90f, .60f, .50f, .40f, .45f, .40f, .50f, .22f, .65f, .30f, .35f, .80f, .625f, .60f),
  new Preset("studio", "Studio",   .50f, .55f, .30f, .25f, .70f, .50f, .65f, .60f, .55f, .50f, .60f, .60f, .35f, .50f, .85f, .625f, .60f),
  new Preset("neon", "Neon",       .78f, .15f, .20f, .30f, .95f, .45f, 1f,   .65f, 1f,   .50f, 1f,   .60f, .30f, .30f, 1f,   .625f, .60f),
  new Preset("frost", "Frost",     .40f, 1f,   .20f, .70f, .40f, .40f, .45f, .80f, .25f, .50f, .30f, .35f, .70f, .70f, .60f, .625f, .60f),
  new Preset("midnight", "Midnight", .90f, .08f, .10f, .35f, .45f, .35f, .25f, .40f, .15f, .50f, .12f, .50f, .25f, .15f, .60f, .625f, .60f));
 private static final List<Preset> SMOKED_LOOKS = List.of(
  new Preset("smoke", "Smoke",     .86f, .12f, 0f,   .30f, .55f, .35f, .18f, .30f, .10f, .50f, .30f, .55f, .30f, .22f, .18f, .625f, .60f),
  new Preset("onyx", "Onyx",       .97f, .02f, 0f,   .35f, .35f, .30f, .08f, .25f, 0f,   .50f, .15f, .45f, .25f, .12f, .10f, .625f, .60f),
  new Preset("silver", "Silver",   .80f, .20f, 0f,   .25f, .85f, .50f, .30f, .35f, .20f, .50f, .60f, .85f, .45f, .35f, .15f, .625f, .60f),
  new Preset("clear", "Clear",     .50f, .08f, 0f,   .60f, .60f, .40f, .20f, .30f, .10f, .50f, .30f, .65f, .30f, .30f, .25f, .625f, .60f));

 static List<Preset> presets(Style style) { return style == Style.LIQUID ? LIQUID_LOOKS : SMOKED_LOOKS; }

 /** Colour inside the glass (not light): a tint for the cards and, optionally, the sheet. */
 enum Tint {
  OFF("off", "Off", 0), LIGHT("light", "Light colours", 0), BLUE("blue", "Blue", 0xFF2F5BD3),
  TEAL("teal", "Teal", 0xFF0F8C8C), VIOLET("violet", "Violet", 0xFF6A4BC8), ROSE("rose", "Rose", 0xFFB5487A),
  AMBER("amber", "Amber", 0xFFB8741E), GREEN("green", "Green", 0xFF2E9A5E), MIX("mix", "Mix", 0);
  final String id, label; final int color;
  Tint(String id, String label, int color) { this.id = id; this.label = label; this.color = color; }
  static Tint of(String id) { for (Tint t : values()) if (t.id.equals(id)) return t; return OFF; }
 }
 /** Mix gives each card the next of these, so neighbours always differ. */
 private static final Tint[] MIX_ORDER = {Tint.BLUE, Tint.TEAL, Tint.GREEN, Tint.AMBER, Tint.ROSE, Tint.VIOLET};

 static final String ENABLED_KEY = "glass_optics";
 static final String CUSTOM = "custom", MINE = "mine";
 private static GlassLook current;
 private static final Set<Drawable> LIVE = Collections.newSetFromMap(new WeakHashMap<>());

 final Style style;
 final PanelLayout layout;
 private final float[] values = new float[Dial.values().length];
 private final float[] cool = new float[3], warm = new float[3];
 private LiquidLighting palette;
 private float tiltX, tiltY, master = .5f;
 private boolean blurred = true;
 private String lookId;
 /** Where colour can be painted: inside the cards, on the edges' light, or inside the sheet. */
 enum Target {
  CARDS("cards", "Cards", .45f), EDGES("edges", "Edges", .7f), SHEET("sheet", "Sheet", .3f);
  final String id, label; final float start;
  Target(String id, String label, float start) { this.id = id; this.label = label; this.start = start; }
 }
 // Edges start with the light's own colours; Off on the edges means plain white light.
 private final Tint[] paint = {Tint.OFF, Tint.LIGHT, Tint.OFF};
 private final float[] paintAmount = {Target.CARDS.start, Target.EDGES.start, Target.SHEET.start};
 /** Words under the glass: how deep below the pane they sit, the pane's reflection over them, and
  *  their own shadow. */
 private float textUnder, textReflection, textShadow;

 private GlassLook(Style style, PanelLayout layout) { this.style = style; this.layout = layout; }

 static boolean enabled(Context context) {
  return Build.VERSION.SDK_INT >= 33 && PanelTheme.prefs(context).getBoolean(ENABLED_KEY, true);
 }

 /** Loads the saved dials for this style and makes it the look every glass surface draws. */
 static GlassLook begin(Context context, Style style, PanelLayout layout) {
  GlassLook look = new GlassLook(style, layout);
  SharedPreferences prefs = PanelTheme.prefs(context);
  boolean saved = false;
  for (Dial dial : Dial.values()) {
   String key = prefKey(style, dial);
   saved |= prefs.contains(key);
   look.values[dial.ordinal()] = clamp(prefs.getFloat(key, dial.defaultFor(style)));
  }
  look.master = clamp(prefs.getFloat(masterKey(style), .5f));
  for (Target t : Target.values()) {
   look.paint[t.ordinal()] = Tint.of(prefs.getString(paintKey(style, t), (t == Target.EDGES ? Tint.LIGHT : Tint.OFF).id));
   look.paintAmount[t.ordinal()] = clamp(prefs.getFloat(paintKey(style, t) + "_amount", t.start));
  }
  // Liquid Glass starts with the approved "under the pane" look; Smoked Crystal starts as it was.
  boolean liquid = style == Style.LIQUID;
  look.textUnder = clamp(prefs.getFloat(textKey(style, "under"), liquid ? 1f : 0f));
  look.textReflection = clamp(prefs.getFloat(textKey(style, "reflection"), liquid ? .5f : 0f));
  look.textShadow = clamp(prefs.getFloat(textKey(style, "shadow"), 0f));
  // Dials saved before Looks existed count as a look of your own.
  look.lookId = prefs.getString(lookKey(style), saved ? CUSTOM : presets(style).get(0).id);
  look.setPalette(LiquidLighting.load(context));
  synchronized (GlassOptics.class) { current = look; }
  if (Build.VERSION.SDK_INT >= 33) GlassOptics.rebind();
  return look;
 }

 /** A look that is never the panel's own: for the tiles that preview each Look. */
 static GlassLook preview(GlassLook from, float[] values, float master) {
  GlassLook look = new GlassLook(from.style, from.layout);
  System.arraycopy(values, 0, look.values, 0, look.values.length);
  look.master = master;
  look.setPalette(from.palette);
  look.blurred = from.blurred;
  System.arraycopy(from.paint, 0, look.paint, 0, look.paint.length);
  System.arraycopy(from.paintAmount, 0, look.paintAmount, 0, look.paintAmount.length);
  return look;
 }

 static GlassLook current() { synchronized (GlassOptics.class) { return current; } }

 static void end(GlassLook look) {
  synchronized (GlassOptics.class) { if (current == look) current = null; }
  LIVE.clear();
 }

 static String prefKey(Style style, Dial dial) { return "glass_" + style.id + "_" + dial.key; }
 private static String masterKey(Style style) { return "glass_" + style.id + "_master"; }
 private static String lookKey(Style style) { return "glass_" + style.id + "_look"; }
 private static String mineKey(Style style, Dial dial) { return "glass_" + style.id + "_mine_" + dial.key; }
 private static String mineMasterKey(Style style) { return "glass_" + style.id + "_mine_master"; }
 private static String paintKey(Style style, Target t) { return "glass_" + style.id + "_paint_" + t.id; }
 private static String textKey(Style style, String what) { return "glass_" + style.id + "_text_" + what; }

 Tint paint(Target t) { return paint[t.ordinal()]; }
 float paintAmount(Target t) { return paintAmount[t.ordinal()]; }

 /** Picking a colour whose amount is at zero would show nothing, so it starts at that target's default. */
 void setPaint(Target t, Tint value) {
  paint[t.ordinal()] = value;
  if (value != Tint.OFF && paintAmount[t.ordinal()] < .05f) paintAmount[t.ordinal()] = t.start;
 }
 void setPaintAmount(Target t, float value) { paintAmount[t.ordinal()] = clamp(value); }

 void savePaint(Context context) {
  SharedPreferences.Editor edit = PanelTheme.prefs(context).edit();
  for (Target t : Target.values())
   edit.putString(paintKey(style, t), paint[t.ordinal()].id).putFloat(paintKey(style, t) + "_amount", paintAmount[t.ordinal()]);
  edit.apply();
 }

 float textUnder() { return textUnder; }
 float textReflection() { return textReflection; }
 float textShadow() { return textShadow; }
 void setTextUnder(float v) { textUnder = clamp(v); }
 void setTextReflection(float v) { textReflection = clamp(v); }
 void setTextShadow(float v) { textShadow = clamp(v); }

 void saveText(Context context) {
  PanelTheme.prefs(context).edit().putFloat(textKey(style, "under"), textUnder)
   .putFloat(textKey(style, "reflection"), textReflection).putFloat(textKey(style, "shadow"), textShadow).apply();
 }

 private static Target target(GlassSurface.Role role) {
  return role == GlassSurface.Role.CARD ? Target.CARDS
   : role == GlassSurface.Role.SHELL || role == GlassSurface.Role.TILE ? Target.SHEET : null;
 }

 /** How opaque the colour inside this glass is (0 for none). */
 float tintAlpha(GlassSurface.Role role) {
  Target t = target(role);
  if (t == null || paint[t.ordinal()] == Tint.OFF) return 0f;
  return paintAmount[t.ordinal()] * (t == Target.CARDS ? .6f : .5f);
 }

 /** The colours of the tint's gradient. Light colours run across from the cool light to the warm
  *  one, like the edges; Mix gives each card its own colour, or runs all of them across the sheet;
  *  a single colour deepens a little toward the bottom. */
 int[] tintColors(GlassSurface.Role role, int index) {
  Target t = target(role);
  Tint tint = t == null ? Tint.OFF : paint[t.ordinal()];
  if (tint == Tint.LIGHT) return new int[]{deep(cool), deep(warm)};
  if (tint == Tint.MIX && t == Target.SHEET) {
   int[] all = new int[MIX_ORDER.length];
   for (int i = 0; i < all.length; i++) all[i] = MIX_ORDER[i].color;
   return all;
  }
  int base = tint == Tint.MIX ? MIX_ORDER[Math.floorMod(index, MIX_ORDER.length)].color : tint.color;
  return new int[]{shade(base, 1.12f), shade(base, .82f)};
 }

 /** 0: top to bottom, 1: left to right, 2: corner to corner. */
 int tintDirection(GlassSurface.Role role) {
  Target t = target(role);
  Tint tint = t == null ? Tint.OFF : paint[t.ordinal()];
  return tint == Tint.LIGHT ? 1 : tint == Tint.MIX && t == Target.SHEET ? 2 : 0;
 }

 /** A light colour as glass colour: same hue, deep enough for white text. */
 private static int deep(float[] c) {
  return 0xFF000000 | (Math.round(c[0] * 160) << 16) | (Math.round(c[1] * 160) << 8) | Math.round(c[2] * 160);
 }

 private static int shade(int c, float k) {
  int r = Math.min(255, Math.round(((c >> 16) & 255) * k)), g = Math.min(255, Math.round(((c >> 8) & 255) * k)), b = Math.min(255, Math.round((c & 255) * k));
  return 0xFF000000 | (r << 16) | (g << 8) | b;
 }

 float get(Dial dial) { return values[dial.ordinal()]; }

 /** Moves one dial; the look becomes your own. The caller saves once the finger lifts. */
 void set(Dial dial, float value) { values[dial.ordinal()] = clamp(value); lookId = CUSTOM; }

 float master() { return master; }

 /** Glow: 50% is the look as designed; lower dims every light, higher brightens it. */
 void setMaster(float value) { master = clamp(value); }

 String lookId() { return lookId; }

 float[] values() { return values.clone(); }

 void apply(Preset preset) {
  System.arraycopy(preset.values, 0, values, 0, values.length);
  master = .5f;
  lookId = preset.id;
 }

 void save(Context context) {
  SharedPreferences.Editor edit = PanelTheme.prefs(context).edit();
  for (Dial dial : Dial.values()) edit.putFloat(prefKey(style, dial), values[dial.ordinal()]);
  edit.putFloat(masterKey(style), master).putString(lookKey(style), lookId);
  edit.apply();
 }

 /** Back to the style's first look; a saved look of your own is kept. */
 void reset(Context context) {
  apply(presets(style).get(0));
  SharedPreferences.Editor edit = PanelTheme.prefs(context).edit();
  for (Dial dial : Dial.values()) edit.remove(prefKey(style, dial));
  edit.remove(masterKey(style)).remove(lookKey(style));
  edit.apply();
 }

 /** Your own look, if you've saved one. */
 Preset mine(Context context) {
  SharedPreferences prefs = PanelTheme.prefs(context);
  if (!prefs.contains(mineKey(style, Dial.SMOKE))) return null;
  float[] saved = new float[Dial.values().length];
  for (Dial dial : Dial.values()) saved[dial.ordinal()] = clamp(prefs.getFloat(mineKey(style, dial), dial.defaultFor(style)));
  return new Preset(MINE, "My look", saved);
 }

 float mineMaster(Context context) { return clamp(PanelTheme.prefs(context).getFloat(mineMasterKey(style), .5f)); }

 void saveMine(Context context) {
  SharedPreferences.Editor edit = PanelTheme.prefs(context).edit();
  for (Dial dial : Dial.values()) edit.putFloat(mineKey(style, dial), values[dial.ordinal()]);
  edit.putFloat(mineMasterKey(style), master);
  edit.apply();
  lookId = MINE;
  save(context);
 }

 void applyMine(Context context) {
  Preset preset = mine(context);
  if (preset == null) return;
  apply(preset);
  master = mineMaster(context);
  lookId = MINE;
 }

 LiquidLighting palette() { return palette; }

 void setPalette(LiquidLighting value) {
  palette = value;
  if (style == Style.SMOKED) {
   // Smoked Crystal is lit by silver; Light colour only warms or cools it a little.
   set3(cool, 0.74f, 0.80f, 0.92f); set3(warm, 0.90f, 0.82f, 0.86f);
  } else {
   int c = value == LiquidLighting.DRAFT ? 0xFF2F86E8 : value.cool, w = value == LiquidLighting.DRAFT ? 0xFFE4789E : value.warm;
   lightColour(cool, c); lightColour(warm, w);
  }
 }

 /** The light's colour near one side of the glass (0 left/cool .. 1 right/warm), for touch light. */
 int lightColorAt(float warmth) {
  float t = clamp(warmth), c = get(Dial.COLOUR);
  int r = Math.round(255 * (1 - c + c * (cool[0] + (warm[0] - cool[0]) * t)));
  int g = Math.round(255 * (1 - c + c * (cool[1] + (warm[1] - cool[1]) * t)));
  int b = Math.round(255 * (1 - c + c * (cool[2] + (warm[2] - cool[2]) * t)));
  return 0xFF000000 | (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
 }

 /** Without the system blur behind it the sheet must stay nearly opaque, or apps show through. */
 void setBlurred(boolean value) { blurred = value; }

 /** The phone's tilt from where it was when the panel opened, in radians (x: roll, y: pitch). */
 void setTilt(float x, float y) { tiltX = x; tiltY = y; }
 float tiltX() { return tiltX; }
 float tiltY() { return tiltY; }

 // ----- what each element looks like -----

 /** The sheet's bloom reach in px for whatever look is open; safe on any Android version. */
 static float padFor(GlassSurface.Role role, float density) {
  GlassLook look = current();
  return look == null ? 0f : look.pad(role, density);
 }

 /** Corner radius in px for whatever look is open; safe on any Android version. */
 static float radiusFor(GlassSurface.Role role, int width, int height, float density, float requestedPx) {
  GlassLook look = current();
  float max = Math.min(width, height) / 2f;
  return look == null ? (requestedPx > 0 ? Math.min(requestedPx, max) : max) : look.radius(role, width, height, density, requestedPx);
 }

 float pad(GlassSurface.Role role, float density) {
  return role == GlassSurface.Role.SHELL ? 30 * density : 0f;
 }

 /** Corner radius in px. Capsules and circles stay fully round whatever Roundness says. */
 float radius(GlassSurface.Role role, int width, int height, float density, float requestedPx) {
  float round = 0.45f + 1.1f * get(Dial.CORNER);
  float max = Math.min(width, height) / 2f;
  switch (role) {
   case SHELL: return Math.min(max, Math.min(34 * density, width * 0.115f) * round);
   case CARD: return Math.min(max, (requestedPx > 0 ? requestedPx : (layout.concise() ? 18 : 26) * density) * round);
   case TILE: return Math.min(max, (requestedPx > 0 ? requestedPx : 16 * density) * round);
   default: return requestedPx > 0 ? Math.min(max, requestedPx) : max;
  }
 }

 @RequiresApi(33)
 void applyMaterial(RuntimeShader s, GlassSurface.Role role, float dp) {
  float smoke = get(Dial.SMOKE), frost = get(Dial.FROST), tint = get(Dial.BODY_COLOUR), grain = get(Dial.GRAIN);
  float edge = get(Dial.EDGE), rim = get(Dial.RIM), glow = get(Dial.GLOW), depth = get(Dial.DEPTH), bloom = get(Dial.BLOOM);
  float gloss = get(Dial.GLOSS), glossSize = get(Dial.GLOSS_SIZE), sheen = get(Dial.SHEEN);
  boolean liquid = style == Style.LIQUID;
  float[] body;
  float alpha, lift, tintAmt, edgeAmt, line, bevel, inner, glowAmt, glowWidth, glossAmt, sheenAmt, bloomAmt, bloomWidth, shade, fill = 0f, fall = 0f, metal = 0f;
  switch (role) {
   case SHELL:
   case TILE:
    body = liquid ? new float[]{.030f, .042f, .075f} : new float[]{.026f, .030f, .040f};
    alpha = lerp(liquid ? .40f : .50f, .97f, smoke);
    lift = frost * (liquid ? .05f : .035f); tintAmt = tint * .7f;
    edgeAmt = edge * (liquid ? 1.5f : 1.1f); line = (liquid ? 1.3f : 1.0f) * dp;
    bevel = lerp(3, liquid ? 16 : 12, rim) * dp; inner = edgeAmt * (liquid ? .2f : .22f);
    glowAmt = glow * (liquid ? .6f : .35f); glowWidth = lerp(6, liquid ? 64 : 40, depth) * dp;
    glossAmt = gloss * (liquid ? 2.4f : 1.8f); sheenAmt = sheen * (liquid ? .22f : .10f);
    bloomAmt = bloom * (liquid ? .85f : .3f); bloomWidth = (liquid ? 18 : 12) * dp; shade = .22f + .25f * bloom; fall = .35f;
    if (role == GlassSurface.Role.TILE) {
     // A small preview of the sheet: its light, thinner and with nothing drawn outside it.
     bevel *= .45f; glowWidth *= .4f; bloomAmt = 0f; shade = 0f;
    }
    break;
   case CARD:
    body = liquid ? new float[]{.10f, .12f, .18f} : new float[]{.085f, .092f, .11f};
    alpha = lerp(liquid ? .16f : .24f, liquid ? .70f : .84f, smoke);
    lift = frost * (liquid ? .20f : .10f); tintAmt = tint * .9f;
    edgeAmt = edge * 1.05f; line = 1.0f * dp; bevel = lerp(1.5f, 8, rim) * dp; inner = edgeAmt * .10f; fall = .9f;
    glowAmt = glow * .42f; glowWidth = lerp(3, 30, depth) * dp;
    glossAmt = gloss * 1.7f; sheenAmt = sheen * .11f; bloomAmt = 0f; bloomWidth = 4 * dp; shade = 0f;
    break;
   case SELECTED:
    body = liquid ? new float[]{.10f, .12f, .18f} : new float[]{.80f, .82f, .86f};
    alpha = .9f; lift = 0f; tintAmt = 0f; fill = liquid ? .85f : 1f; metal = liquid ? 0f : 1f;
    edgeAmt = edge * (liquid ? 1.6f : .8f); line = .9f * dp; bevel = lerp(1.2f, 5, rim) * dp; inner = 0f; fall = .5f;
    glowAmt = glow * .5f; glowWidth = lerp(2, 14, depth) * dp;
    glossAmt = gloss * 1.8f; sheenAmt = sheen * .25f; bloomAmt = 0f; bloomWidth = 4 * dp; shade = 0f;
    break;
   default: // CONTROL, BUTTON, CHIP
    body = liquid ? new float[]{.10f, .12f, .18f} : new float[]{.10f, .108f, .125f};
    alpha = lerp(liquid ? .08f : .18f, liquid ? .5f : .72f, smoke);
    lift = frost * (liquid ? .12f : .07f); tintAmt = tint * .6f;
    edgeAmt = edge * .9f; line = .9f * dp; bevel = lerp(1.2f, 5, rim) * dp; inner = 0f; fall = .8f;
    glowAmt = glow * .35f; glowWidth = lerp(2, 16, depth) * dp;
    glossAmt = gloss * 1.4f; sheenAmt = sheen * .10f; bloomAmt = 0f; bloomWidth = 4 * dp; shade = 0f;
  }
  // Light lives mainly on the sheet's edge and the selected chip; cards and buttons get a share.
  boolean quiet = role == GlassSurface.Role.CARD || role == GlassSurface.Role.CONTROL
   || role == GlassSurface.Role.BUTTON || role == GlassSurface.Role.CHIP;
  float share = quiet ? lerp(.1f, 1.2f, get(Dial.INNER)) : 1f;
  float glowAll = master <= .5f ? master * 2f : 1f + (master - .5f) * 1.4f;
  edgeAmt *= share * glowAll; inner *= share * glowAll; glowAmt *= share * glowAll;
  glossAmt *= share * glowAll; sheenAmt *= share * glowAll; bloomAmt *= glowAll;
  if (!blurred && role == GlassSurface.Role.SHELL) alpha = Math.max(alpha, .95f);
  s.setFloatUniform("uBody", body[0], body[1], body[2], alpha);
  s.setFloatUniform("uLift", lift);
  s.setFloatUniform("uTint", tintAmt);
  s.setFloatUniform("uEdge", edgeAmt);
  s.setFloatUniform("uLine", line);
  s.setFloatUniform("uBevel", bevel);
  s.setFloatUniform("uInner", inner);
  s.setFloatUniform("uGlow", glowAmt);
  s.setFloatUniform("uGlowWidth", Math.max(1f, glowWidth));
  s.setFloatUniform("uGloss", glossAmt);
  s.setFloatUniform("uSharp", lerp(56f, 3f, glossSize));
  s.setFloatUniform("uSheenAmt", sheenAmt);
  s.setFloatUniform("uBloom", bloomAmt);
  s.setFloatUniform("uBloomWidth", Math.max(1f, bloomWidth));
  s.setFloatUniform("uShade", shade);
  s.setFloatUniform("uFill", fill);
  s.setFloatUniform("uGrain", grain * .035f);
  s.setFloatUniform("uFall", fall);
  s.setFloatUniform("uMetal", metal);
 }

 /** Light direction and colour: the dials set where it starts, tilt swings it around. */
 @RequiresApi(33)
 void applyLight(RuntimeShader s) {
  float gain = get(Dial.TILT);
  float swing = clampAbs(tiltX * 2.4f * gain, 1.25f);
  float azimuth = (float) (get(Dial.ANGLE) * Math.PI * 2) + swing;
  // The colours turn with the light: drag the light pad (or tilt) and cool, warm and rainbow follow.
  float spin = (float) ((get(Dial.ANGLE) - .625f) * Math.PI * 2) + swing * .8f;
  s.setFloatUniform("uKey", (float) Math.cos(azimuth), (float) Math.sin(azimuth));
  s.setFloatUniform("uSheen", clampAbs(tiltX * 1.6f * gain, .7f), clampAbs(tiltY * 1.6f * gain, .7f));
  s.setFloatUniform("uSpinDir", (float) Math.cos(spin), (float) Math.sin(spin));
  // Painted edges: a colour of your own replaces the light's colours by its amount; Mix turns the
  // edges into a rainbow; Off and Light colours keep the light's own colours.
  Tint edge = paint[Target.EDGES.ordinal()];
  float amount = paintAmount[Target.EDGES.ordinal()];
  float[] c0 = cool, c1 = warm;
  if (edge.color != 0) {
   float[] own = new float[3];
   lightColour(own, edge.color);
   c0 = mix3(cool, own, amount); c1 = mix3(warm, own, amount);
  }
  boolean painted = edge.color != 0 || edge == Tint.MIX;
  s.setFloatUniform("uCool", c0[0], c0[1], c0[2]);
  s.setFloatUniform("uWarm", c1[0], c1[1], c1[2]);
  s.setFloatUniform("uColor", edge == Tint.OFF ? 0f : painted ? Math.max(get(Dial.COLOUR), amount) : get(Dial.COLOUR));
  s.setFloatUniform("uRainbow", edge == Tint.MIX ? amount : 0f);
 }

 // ----- live surfaces -----

 static void track(Drawable surface) { LIVE.add(surface); }

 /** Redraws every glass surface on screen after the light or a dial changed. */
 static void invalidateAll() {
  for (Drawable surface : new ArrayList<>(LIVE)) surface.invalidateSelf();
 }

 static List<Drawable> live() { return new ArrayList<>(LIVE); }

 // ----- helpers -----

 private static void set3(float[] out, float r, float g, float b) { out[0] = r; out[1] = g; out[2] = b; }

 /** A light's colour at full strength: its hue and saturation, brightest channel at 1. */
 private static void lightColour(float[] out, int color) {
  float r = ((color >> 16) & 255) / 255f, g = ((color >> 8) & 255) / 255f, b = (color & 255) / 255f;
  float max = Math.max(.001f, Math.max(r, Math.max(g, b)));
  set3(out, r / max, g / max, b / max);
 }

 private static float[] mix3(float[] a, float[] b, float t) {
  return new float[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t};
 }

 private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
 private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
 private static float clampAbs(float v, float max) { return Math.max(-max, Math.min(max, v)); }
}
