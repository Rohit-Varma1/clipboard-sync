package com.rohitvarma.clipboard;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.Calendar;

/** The panel's visual language: dark frosted glass, drifting light in the chosen {@link PanelTheme},
 *  Google Sans, one icon set.
 *  Kept apart from OverlayService so layout code reads as structure, not styling. */
final class PanelStyle {
 // Surfaces sit on a blurred backdrop, so they can stay translucent. Without blur they go solid.
 static final int SURFACE_BLUR = 0xB8131019, SURFACE_SOLID = 0xF5131019;
 static final int EDGE = 0x24FFFFFF;
 static final int CARD = 0x0FFFFFFF;
 static final int CONTROL = 0x14FFFFFF;
 // The setup screens' accent; the panel itself uses its theme's accent().
 static final int ACCENT = 0xFFA99BFF, ON_ACCENT = 0xFF17121F;
 static final int TEXT = 0xFFF4F1FA, MUTED = 0x8CFFFFFF, FAINT = 0x52FFFFFF;
 static final int DANGER = 0xFFFF8A8A, TEAL = 0xFF7FE0EE;
 static final int INSET = 0x33000000;

 private final Context context;
 private final Typeface regular, medium, semibold, mono;
 final PanelTheme theme;
 final PanelLayout layout;
 final boolean smoked, liquid;
 /** Rain and the scenes (Lens, Snow, Satin, Haze): a drawn picture for the sheet, dark panes for the cards. */
 final boolean rain;
 /** Drawn glass with live light and dials (both glass styles, Android 13 and later). */
 final boolean optics;
 final GlassLook look;
 final LiquidLighting lighting;
 final int edgeLighting, surfaceReflections;
 /** Original drawn with the living colour mesh (the default); false keeps the classic drifting
  *  pools ("Aurora Classic" with the Aurora palette). */
 final boolean living;
 /** The living sheet's colours; "From the app" starts as Aurora and is replaced once the app is known. */
 PanelPalette palette;
 final PanelMesh.Strength strength;
 /** True when the palette should follow the app the sheet is pulled over. */
 final boolean fromApp;

 PanelStyle(Context context) {
  this.context = context;
  theme = PanelTheme.load(context);
  liquid = PanelAppearance.LIQUID.equals(PanelAppearance.load(context));
  lighting = LiquidLighting.load(context);
  edgeLighting=LiquidLighting.edge(context);surfaceReflections=LiquidLighting.reflections(context);
  smoked = liquid || PanelAppearance.SMOKED.equals(PanelAppearance.load(context));
  layout = PanelLayout.load(context);
  optics = smoked && GlassLook.enabled(context);
  android.content.SharedPreferences prefs = PanelTheme.prefs(context);
  rain = PanelAppearance.RAIN.equals(PanelAppearance.load(context)) || PanelAppearance.scene(PanelAppearance.load(context));
  living = !smoked && !rain && !"classic".equals(prefs.getString(PanelTheme.FILL, "living"));
  String paletteName = PanelPalette.migrate(prefs.getString(PanelTheme.PALETTE, prefs.getString("theme", "aurora")));
  fromApp = "app".equals(paletteName);
  palette = PanelPalette.named(paletteName, prefs.getInt("hue", 200));
  strength = PanelMesh.Strength.of(prefs.getString(PanelTheme.STRENGTH, "calm"));
  look = optics ? GlassLook.begin(context, liquid ? GlassLook.Style.LIQUID : GlassLook.Style.SMOKED, layout) : null;
  if (liquid && !optics) LiquidGlassSurface.prepare(context);
  if (smoked && !liquid && !optics && android.os.Build.VERSION.SDK_INT >= 33) { ReferenceRimShader.prepare(context); ReferenceCardShader.prepare(context); ReferenceControlShader.prepare(context); }
  // Pixel ships Google Sans Flex as a system family; elsewhere this resolves to the default sans.
  Typeface base = Typeface.create(smoked ? "sans-serif" : "google-sans-flex", Typeface.NORMAL);
  regular = Typeface.create(base, 400, false);
  medium = Typeface.create(base, 500, false);
  semibold = Typeface.create(base, 620, false);
  mono = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL);
 }

 int dp(float value) {
  return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
 }

 TextView text(CharSequence value, float sp, int color, int weight) {
  TextView t = new TextView(context);
  t.setText(value);
  t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
  // Drawn glass lets light apps show through, so its quieter text is a little brighter to stay readable.
  if (optics || rain) color = color == TEXT ? 0xFFF4F5F9 : color == MUTED ? 0xFFC6CBD6 : color == FAINT ? 0xFFA3AAB8 : color;
  else if (smoked) color = color == TEXT ? 0xFFF1F3F8 : color == MUTED ? 0xFFA8ADBA : color == FAINT ? 0xFF818998 : color;
  else if (living) color = livingText(color);
  t.setTextColor(color);
  t.setTypeface(font(weight));
  t.setIncludeFontPadding(false);
  return t;
 }

 /** A text or icon colour token as this style draws it (palette-tinted on the living sheet). */
 int ink(int color) { return living ? livingText(color) : color; }

 /** The palette's text colours in place of grey: white tinted by the palette, then the secondary
  *  label, then the secondary label a little dimmer for meta lines and hints. */
 int livingText(int color) {
  if (color == TEXT) return palette.textPrimary;
  if (color == MUTED) return palette.textSecondary;
  if (color == FAINT) return PanelPalette.withAlpha(palette.textSecondary, PanelPalette.META_ALPHA);
  return color;
 }

 Typeface mono() { return mono; }

 int accent() { return liquid ? lighting.accent() : smoked ? 0xFFD2D9E7 : living ? palette.accent : theme.accent; }

 /** The theme's main light at {@code alpha} (0..255), for washes, highlights and badges. */
 int tint(int alpha) { return PanelTheme.alpha(liquid ? (lighting==LiquidLighting.DRAFT?0xFF76CDFF:lighting.cool) : smoked ? 0xFFBFCBDD : living ? palette.accent : theme.primary, alpha); }

 /** The living sheet's drifting colour, or the classic pools; null for the glass styles. */
 PanelDrawables.Drifting light(float cornerPx, boolean blurred) {
  if (smoked) return null;
  if (PanelAppearance.scene(PanelAppearance.load(context))) return new SceneSurface(PanelAppearance.load(context), cornerPx, context.getResources().getDisplayMetrics().density, blurred);
  if (rain) return new RainSurface(cornerPx, context.getResources().getDisplayMetrics().density, blurred);
  if (living) return new PanelMesh(cornerPx, palette, strength, blurred, false);
  return new PanelDrawables.Aurora(cornerPx, theme.pools);
 }

 /** The living sheet's corner; the classic sheet keeps 32 dp. */
 float shellCorner() { return living ? 34 : 32; }

 Drawable crystal(CrystalSurface.Kind kind, float radius, boolean blurred, boolean current) {
  if (optics) return drawn(kind == CrystalSurface.Kind.SHELL ? GlassSurface.Role.SHELL : kind == CrystalSurface.Kind.CARD ? GlassSurface.Role.CARD
   : kind == CrystalSurface.Kind.SILVER ? GlassSurface.Role.SELECTED : GlassSurface.Role.CONTROL,
   kind == CrystalSurface.Kind.SHELL || kind == CrystalSurface.Kind.CARD ? 0 : radius);
  if(liquid) return liquid(kind==CrystalSurface.Kind.SHELL?LiquidGlassSurface.SHELL:kind==CrystalSurface.Kind.SILVER?LiquidGlassSurface.SELECTED:LiquidGlassSurface.CONTROL,blurred);
  return new CrystalSurface(kind, context.getResources().getDisplayMetrics().density, radius, blurred, current);
 }

 /** Drawn glass for one element; {@code radiusDp} 0 keeps the role's own corner. */
 Drawable drawn(GlassSurface.Role role, float radiusDp) {
  return new GlassSurface(role, context.getResources().getDisplayMetrics().density, radiusDp);
 }

 Drawable liquid(int material,boolean blurred) {
  if (optics) return drawn(material == LiquidGlassSurface.SHELL ? GlassSurface.Role.SHELL
   : material >= LiquidGlassSurface.CARD && material < LiquidGlassSurface.CONTROL ? GlassSurface.Role.CARD
   : material == LiquidGlassSurface.CHIP ? GlassSurface.Role.CHIP : material == LiquidGlassSurface.SELECTED ? GlassSurface.Role.SELECTED
   : material == LiquidGlassSurface.ACTION || material == LiquidGlassSurface.WARM_ACTION ? GlassSurface.Role.BUTTON : GlassSurface.Role.CONTROL, 0);
  return new LiquidGlassSurface(material,context.getResources().getDisplayMetrics().density,blurred,lighting,edgeLighting,surfaceReflections,layout.concise()&&material>=LiquidGlassSurface.CARD&&material<LiquidGlassSurface.CONTROL?(layout==PanelLayout.COMPACT?14:16):0);
 }

 Drawable control(float radius) {
  if (living) return rounded(0x24FFFFFF, radius, 0x1FFFFFFF, 0.75f);
  return smoked ? crystal(CrystalSurface.Kind.CONTROL, radius, true, false) : rounded(CONTROL, radius, 0, 0);
 }

 Typeface font(int weight) { return weight >= 600 ? semibold : weight >= 500 ? medium : regular; }

 /** A 40dp round touch target around a 20dp glyph. */
 ImageView icon(int drawable, int tint, String description, Runnable onTap) {
  ImageView v = plainIcon(drawable, tint, description, onTap);
  if (optics) pressable(v);
  return v;
 }

 private ImageView plainIcon(int drawable, int tint, String description, Runnable onTap) {
  ImageView v = new ImageView(context);
  v.setImageResource(drawable);
  v.setImageTintList(ColorStateList.valueOf(ink(tint)));
  v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
  v.setPadding(dp(10), dp(10), dp(10), dp(10));
  v.setContentDescription(description);
  v.setBackground(ripple(null, 20));
  v.setOnClickListener(view -> onTap.run());
  v.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
  return v;
 }

 /** Primary pills are filled with the theme's button gradient; secondary ones are quiet glass. */
 TextView pill(String label, boolean primary, Runnable onTap) {
  TextView t = text(label, 14, primary ? ON_ACCENT : TEXT, 500);
  t.setGravity(Gravity.CENTER);
  t.setPadding(dp(16), dp(10), dp(16), dp(10));
  GradientDrawable surface = primary
   ? new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, living ? new int[]{palette.capsuleStart, palette.capsuleEnd} : new int[]{theme.buttonStart, theme.buttonEnd})
   : rounded(living ? 0x24FFFFFF : CONTROL, 20, 0, 0);
  surface.setCornerRadius(dp(20));
  t.setBackground(ripple(smoked ? crystal(primary ? CrystalSurface.Kind.SILVER : CrystalSurface.Kind.CONTROL, 20, true, false) : surface, 20));
  if (smoked && primary) t.setTextColor(liquid ? TEXT : 0xFF121722);
  t.setOnClickListener(v -> onTap.run());
  return t;
 }

 GradientDrawable rounded(int fill, float radiusDp, int stroke, float strokeDp) {
  GradientDrawable d = new GradientDrawable();
  d.setColor(fill);
  d.setCornerRadius(dp(radiusDp));
  if (strokeDp > 0) d.setStroke(Math.max(1, dp(strokeDp)), stroke);
  return d;
 }

 /** Panel glass: tinted fill, drifting light, a soft glow from the top edge and a hairline rim. */
 Drawable glass(boolean blurred, Drawable light) {
  if (optics) {
   look.setBlurred(blurred);
   if (android.os.Build.VERSION.SDK_INT >= 33) GlassOptics.materialChanged(context.getResources().getDisplayMetrics().density, false);
   return drawn(GlassSurface.Role.SHELL, 0);
  }
  if (smoked) return crystal(CrystalSurface.Kind.SHELL, 30, blurred, false);
  if (living && light instanceof PanelMesh) {
   ((PanelMesh) light).setBlurred(blurred);
   return new LayerDrawable(new Drawable[]{light, new PanelDrawables.Rim(dp(34), Math.max(1f, dp(1)))});
  }
  if (light instanceof RainSurface || light instanceof SceneSurface) return new LayerDrawable(new Drawable[]{light, rounded(0x00000000, 32, EDGE, 1)});
  GradientDrawable fill = rounded(blurred ? SURFACE_BLUR : SURFACE_SOLID, 32, 0, 0);
  GradientDrawable glow = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{tint(0x2E), 0x00000000, 0x00000000});
  glow.setCornerRadius(dp(32));
  GradientDrawable rim = rounded(0x00000000, 32, EDGE, 1);
  return new LayerDrawable(new Drawable[]{fill, light, glow, rim});
 }

 /** Corner of a clip card, as {@link #card} draws it. */
 int cardCorner() {
  if (optics) return dp(layout.concise() ? 18 : 26);
  if (liquid) return dp(24);
  if (smoked) return dp(18);
  return dp(living ? 20 : 22);
 }

 /** Laid over a pinned card or row so pins stand out in mixed lists: a strip of the accent down
  *  the left edge and a faint wash of it over the card. */
 Drawable pinMark(boolean card) {
  return new PanelDrawables.PinMark(context.getResources().getDisplayMetrics().density, card ? cardCorner() : dp(12), accent());
 }

 Drawable card(boolean pinned, boolean current, long identity) {
  if (optics) {
   int corner = layout.concise() ? 18 : 26;
   GlassSurface glass = new GlassSurface(GlassSurface.Role.CARD, context.getResources().getDisplayMetrics().density, corner)
    .tintIndex((int) Math.floorMod(identity, 1000));
   return ripple(glass, corner);
  }
  if (liquid) return ripple(liquid(LiquidGlassSurface.CARD+(int)Math.floorMod(identity,3),true),24);
  if (smoked) return ripple(new CrystalSurface(CrystalSurface.Kind.CARD, context.getResources().getDisplayMetrics().density, 18, true, current, (int)Math.floorMod(identity, 3)), 18);
  if (living) {
   float density = context.getResources().getDisplayMetrics().density;
   // No ink ripple: it clips to the card's rectangle, which would cut the glow flat. Living cards
   // sink under the finger instead (pressable).
   return new LayerDrawable(new Drawable[]{new PanelDrawables.Platter(density, dp(20), palette.cardFill, palette.accent,
    PanelPalette.opaque(palette.lights[1]), PanelPalette.opaque(palette.lights[0]), pinned, current), touchLight(20)});
  }
  float corner = dp(22);
  // Rain: every card is a darker pane, so words stay readable over the drops and lights.
  // The calm scenes take a darker pane still: their picture runs under every word.
  boolean calm = PanelAppearance.calm(PanelAppearance.load(context));
  if (rain) return ripple(new PanelDrawables.Card(calm ? (current ? 0x9C060A18 : 0x8C060A18) : current ? 0x84060A18 : 0x70060A18, corner, dp(1),
   current ? new int[]{tint(0xB3), 0x1FFFFFFF} : new int[]{0x30FFFFFF, 0x12FFFFFF}, false), 22);
  PanelDrawables.Card surface;
  PanelTheme t = theme;
  if (current) surface = new PanelDrawables.Card(tint(0x1A), corner, dp(1.5f),
   new int[]{PanelTheme.alpha(t.currentTop, 0xE6), PanelTheme.alpha(t.secondary, 0xB3), tint(0x80)}, true);
  else if (pinned) surface = new PanelDrawables.Card(CARD, corner, dp(1.2f),
   new int[]{tint(0xB3), PanelTheme.alpha(t.secondary, 0x80), PanelTheme.alpha(t.tertiary, 0x33)}, true);
  else surface = new PanelDrawables.Card(CARD, corner, dp(1), new int[]{0x33FFFFFF, 0x0DFFFFFF}, false);
  return ripple(surface, 22);
 }

 /** Paints a title with the theme's gradient (lavender to rose in Aurora) once its width is known. */
 void gradientText(TextView view) {
  if (smoked) { view.getPaint().setShader(null); view.setTextColor(0xFFF1F3F8); return; }
  view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
   if (r - l == or - ol) return;
   paintGradient(view);
  });
 }

 /** Applies the gradient now, for a palette that changed after the title was laid out. */
 void paintGradient(TextView view) {
  if (smoked) return;
  float width = view.getPaint().measureText(view.getText().toString());
  int[] stops = living ? new int[]{palette.titleStart, palette.titleMiddle, palette.titleEnd} : new int[]{0xFFF4F1FA, theme.titleMiddle, theme.secondary};
  view.getPaint().setShader(new LinearGradient(0, 0, Math.max(1f, width), 0, stops, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
  view.invalidate();
 }

 /** Chip text: on the lit drop, and off it. Smoked Crystal's chrome needs dark text. */
 int chipText(boolean selected) {
  if (living) return selected ? onCapsule() : livingText(MUTED);
  if (!smoked) return selected ? ON_ACCENT : TEXT;
  return liquid ? TEXT : selected ? 0xFF10151F : 0xFFE2E5ED;
 }

 /** Dark text on the gradient capsule: the palette's own base, fully opaque. */
 int onCapsule() { return "aurora".equals(palette.name) ? ON_ACCENT : PanelPalette.opaque(palette.base); }

 /** Filter chip: selected chips are lit in the accent, others are quiet glass. */
 TextView chip(String label, boolean selected, Runnable onTap) {
  TextView t = text(label, 13, selected ? ON_ACCENT : TEXT, 500);
  t.setGravity(Gravity.CENTER);
  t.setPadding(dp(14), dp(8), dp(14), dp(8));
  t.setBackground(smoked
   ? ripple(liquid ? liquid(selected ? LiquidGlassSurface.SELECTED : LiquidGlassSurface.CHIP,true) : crystal(selected ? CrystalSurface.Kind.SILVER : CrystalSurface.Kind.CONTROL, 20, true, false), 20)
   : ripple(rounded(selected ? accent() : CONTROL, 16, selected ? 0 : 0x14FFFFFF, selected ? 0 : 1), 16));
  if (smoked) {
   t.setTextColor(liquid ? TEXT : selected ? 0xFF10151F : 0xFFE2E5ED);
   t.setPadding(dp(15), dp(10), dp(15), dp(10));
   t.setMinWidth(dp(50));
  }
  if(layout.concise()){t.setPadding(dp(13),dp(8),dp(13),dp(8));t.setMinHeight(dp(36));}
  // Living colour: every chip is quiet glass; the selected one's capsule is one gradient drop
  // behind the row (ChipDroplet) that flows from chip to chip.
  if (living) {
   t.setBackground(rounded(0x1AFFFFFF, 16, 0x1FFFFFFF, 0.5f));
   t.setTextColor(chipText(selected));
   t.setMinHeight(dp(32));
   t.setPadding(dp(13), dp(6), dp(13), dp(6));
  }
  // With drawn glass every chip is plain glass: the selected chip's light is one drop behind the
  // row (ChipDroplet) that flows between chips and fades each chip's own glass as it covers it.
  if (optics) { t.setBackground(drawn(GlassSurface.Role.CHIP, 0)); pressable(t); }
  t.setSelected(selected);
  t.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onTap.run(); });
  return t;
 }

 /** The living sheet's light under the finger, clipped to a corner of {@code radiusDp}. */
 Drawable touchLight(float radiusDp) {
  return new PanelDrawables.TouchLight(context.getResources().getDisplayMetrics().density, dp(radiusDp), palette.accent, PanelPalette.opaque(palette.lights[1]));
 }

 /** Cards sink slightly under the finger. Drawn glass and the living sheet give a little more and
  *  spring back. */
 void pressable(View view) {
  StateListAnimator states = new StateListAnimator();
  if (optics || living) {
   states.addState(new int[]{android.R.attr.state_pressed}, ObjectAnimator.ofPropertyValuesHolder(view,
    PropertyValuesHolder.ofFloat(View.SCALE_X, 0.965f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.965f)).setDuration(130));
   ObjectAnimator release = ObjectAnimator.ofPropertyValuesHolder(view,
    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f)).setDuration(460);
   release.setInterpolator(new android.view.animation.OvershootInterpolator(2.2f));
   states.addState(new int[]{}, release);
   view.setStateListAnimator(states);
   return;
  }
  states.addState(new int[]{android.R.attr.state_pressed}, ObjectAnimator.ofPropertyValuesHolder(view,
   PropertyValuesHolder.ofFloat(View.SCALE_X, 0.975f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.975f)).setDuration(110));
  states.addState(new int[]{}, ObjectAnimator.ofPropertyValuesHolder(view,
   PropertyValuesHolder.ofFloat(View.SCALE_X, 1f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f)).setDuration(220));
  view.setStateListAnimator(states);
 }

 Drawable ripple(Drawable content, float radiusDp) {
  // Drawn glass lights up under the finger itself, so it needs no ink ripple on top.
  if (optics && content instanceof GlassSurface) return content;
  GradientDrawable mask = rounded(0xFFFFFFFF, radiusDp, 0, 0);
  return new RippleDrawable(ColorStateList.valueOf(tint(0x33)), content, mask);
 }

 /** Rounds a view's own drawing, used for image thumbnails. */
 void clip(View view, float radiusDp) {
  view.setOutlineProvider(new ViewOutlineProvider() {
   @Override public void getOutline(View v, Outline outline) {
    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(radiusDp));
   }
  });
  view.setClipToOutline(true);
 }

 /** "now", "5m", "3h", "Yesterday", then a short date. */
 String ago(long time, long now) {
  long minutes = Math.max(0, (now - time) / 60_000);
  if (minutes < 1) return "now";
  if (minutes < 60) return minutes + "m";
  if (minutes < 12 * 60) return (minutes / 60) + "h";
  Calendar then = Calendar.getInstance(), today = Calendar.getInstance();
  then.setTimeInMillis(time); today.setTimeInMillis(now);
  if (then.get(Calendar.YEAR) == today.get(Calendar.YEAR) && then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR))
   return DateFormat.getTimeFormat(context).format(then.getTime());
  today.add(Calendar.DAY_OF_YEAR, -1);
  if (then.get(Calendar.YEAR) == today.get(Calendar.YEAR) && then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR))
   return "Yesterday";
  return DateFormat.format(then.get(Calendar.YEAR) == today.get(Calendar.YEAR) ? "MMM d" : "MMM d, yyyy", then).toString();
 }
}
