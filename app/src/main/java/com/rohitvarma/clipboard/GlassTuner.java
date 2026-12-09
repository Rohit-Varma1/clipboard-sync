package com.rohitvarma.clipboard;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.SweepGradient;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Glass settings inside the open panel, so the glass changes under your eyes. Pick a Look, set the
 *  light colours, turn Glow up or down and drag the light; every single dial waits under Fine-tune.
 *  Values save when the finger lifts and apply every time the panel opens. */
@SuppressLint("ViewConstructor")
final class GlassTuner extends LinearLayout {
 private final PanelStyle style;
 private final GlassLook look;
 private final Runnable tiltChanged;
 private final float density;
 private final SeekBar[] bars = new SeekBar[GlassLook.Dial.values().length];
 private final TextView[] readouts = new TextView[GlassLook.Dial.values().length];
 private final List<View> tiles = new ArrayList<>();
 private final LinearLayout tileRow, fineTune;
 private final TextView looksHeading, glowValue, fineToggle;
 private final SeekBar glow;
 private final LightPad pad;
 private LinearLayout palettes, swatches, targets;
 private final Runnable textChanged;
 // Painting: which part gets the colour, its swatch and its opacity.
 private GlassLook.Target painting = GlassLook.Target.CARDS;
 private TextView paintHeading, paintValue, targetHint;
 private SeekBar paintAmount;
 // Text inside the glass.
 private SeekBar textUnder, textReflection, textShadow;
 private TextView textUnderValue, textReflectionValue, textShadowValue;
 private android.widget.Switch followTilt;
 private float tiltBefore = .6f;
 private final ScrollView scroll;

 GlassTuner(Context context, PanelStyle style, GlassLook look, Runnable done, Runnable tiltChanged, Runnable textChanged) {
  super(context);
  this.style = style; this.look = look; this.tiltChanged = tiltChanged; this.textChanged = textChanged;
  density = context.getResources().getDisplayMetrics().density;
  setOrientation(VERTICAL);
  setBackground(new GlassSurface(GlassSurface.Role.CARD, density, 22).untinted());
  setPadding(style.dp(14), style.dp(10), style.dp(8), style.dp(6));
  setClickable(true);

  LinearLayout top = new LinearLayout(context);
  top.setGravity(Gravity.CENTER_VERTICAL);
  TextView title = style.text(look.style == GlassLook.Style.LIQUID ? "Liquid Glass" : "Smoked Crystal", 15, PanelStyle.TEXT, 600);
  top.addView(title, new LayoutParams(0, -2, 1));
  TextView reset = style.text("Reset", 13, PanelStyle.MUTED, 500);
  reset.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10));
  reset.setContentDescription("Reset to the first look");
  reset.setOnClickListener(v -> { look.reset(getContext()); afterLookChange(); });
  top.addView(reset);
  TextView finish = style.pill("Done", false, done);
  finish.setContentDescription("Close glass settings");
  top.addView(finish);
  addView(top);

  scroll = new ScrollView(context);
  scroll.setVerticalScrollBarEnabled(false);
  scroll.setVerticalFadingEdgeEnabled(true);
  scroll.setFadingEdgeLength(style.dp(18));
  LinearLayout list = new LinearLayout(context);
  list.setOrientation(VERTICAL);
  list.setPadding(0, style.dp(2), style.dp(6), style.dp(10));
  scroll.addView(list);
  addView(scroll, new LayoutParams(-1, 0, 1));

  // 1. Looks: one tap sets everything.
  looksHeading = heading("LOOKS");
  list.addView(looksHeading);
  list.addView(caption("One tap sets everything below. Change anything and it becomes Custom; Save as mine keeps it."));
  HorizontalScrollView tileScroll = new HorizontalScrollView(context);
  tileScroll.setHorizontalScrollBarEnabled(false);
  tileScroll.setClipToPadding(false);
  tileRow = new LinearLayout(context);
  tileRow.setPadding(0, style.dp(4), style.dp(4), style.dp(4));
  tileScroll.addView(tileRow);
  list.addView(tileScroll);

  // 2. Light: the light shining on the glass.
  list.addView(heading("LIGHT"));
  list.addView(caption("The light shining on the glass: its colours, how bright it is and where it comes from."));
  if (look.style == GlassLook.Style.LIQUID) {
   list.addView(subLabel("Light colours"));
   list.addView(paletteRow(context));
  }
  LinearLayout glowRow = new LinearLayout(context);
  glowRow.setGravity(Gravity.CENTER_VERTICAL);
  glowRow.setPadding(0, style.dp(6), 0, 0);
  LinearLayout glowColumn = new LinearLayout(context);
  glowColumn.setOrientation(VERTICAL);
  LinearLayout glowLabels = new LinearLayout(context);
  glowLabels.addView(style.text("Glow", 13, PanelStyle.TEXT, 500), new LayoutParams(0, -2, 1));
  glowValue = style.text("", 12, PanelStyle.MUTED, 500);
  glowLabels.addView(glowValue);
  glowColumn.addView(glowLabels);
  glowColumn.addView(caption("All the light at once, dim to bright."));
  glow = slider("Glow: all the light at once");
  glow.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
    if (!fromUser) return;
    look.setMaster(progress / 1000f);
    showGlow();
    changed(null, false);
   }
   @Override public void onStartTrackingTouch(SeekBar seek) {}
   @Override public void onStopTrackingTouch(SeekBar seek) { look.save(getContext()); }
  });
  glowColumn.addView(glow, new LayoutParams(-1, style.dp(34)));
  glowRow.addView(glowColumn, new LayoutParams(0, -2, 1));
  pad = new LightPad(context);
  LayoutParams padLp = new LayoutParams(style.dp(64), style.dp(64));
  padLp.leftMargin = style.dp(8);
  glowRow.addView(pad, padLp);
  list.addView(glowRow);
  list.addView(caption("Drag the dot in the circle to move the light. The colours turn with it."));
  // Tilt is optional: off, the light, its colours and the text stay where the pad puts them.
  followTilt = new android.widget.Switch(context);
  followTilt.setText("Follow tilt");
  followTilt.setTextColor(PanelStyle.TEXT);
  followTilt.setTextSize(13);
  followTilt.setMinHeight(style.dp(40));
  followTilt.setOnCheckedChangeListener((v, on) -> {
   boolean was = look.get(GlassLook.Dial.TILT) > 0f;
   if (on == was) return;
   if (!on) tiltBefore = look.get(GlassLook.Dial.TILT);
   look.set(GlassLook.Dial.TILT, on ? Math.max(.2f, tiltBefore) : 0f);
   look.save(getContext());
   readout(GlassLook.Dial.TILT);
   SeekBar bar = bars[GlassLook.Dial.TILT.ordinal()];
   if (bar != null) bar.setProgress(Math.round(look.get(GlassLook.Dial.TILT) * 1000));
   showLook();
   changed(GlassLook.Dial.TILT, false);
   textChanged.run();
  });
  list.addView(followTilt, new LayoutParams(-1, -2));
  list.addView(caption("On: the light, its colours and the text move when you tilt the phone. Off: they stay put."));

  // 3. Colour: colour inside the glass, and where it goes.
  paintHeading = heading("COLOUR");
  list.addView(paintHeading);
  list.addView(caption("Colour inside the glass, not light. Choose where it goes, then pick a colour."));
  targets = new LinearLayout(context);
  targets.setPadding(0, style.dp(4), 0, style.dp(2));
  for (GlassLook.Target target : GlassLook.Target.values()) {
   TextView chip = style.text(target.label, 13, PanelStyle.TEXT, 500);
   chip.setTag(target);
   chip.setGravity(Gravity.CENTER);
   chip.setPadding(style.dp(14), style.dp(7), style.dp(14), style.dp(7));
   chip.setContentDescription("Colour the " + target.label.toLowerCase(Locale.ROOT));
   chip.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); painting = target; showPaint(); });
   LayoutParams lp = new LayoutParams(-2, -2);
   lp.rightMargin = style.dp(6);
   targets.addView(chip, lp);
  }
  list.addView(targets);
  targetHint = caption("");
  list.addView(targetHint);
  list.addView(swatchRow(context));
  paintValue = style.text("", 12, PanelStyle.MUTED, 500);
  paintAmount = slider("Opacity of the colour");
  list.addView(labelled("Opacity", paintValue, paintAmount, "See-through, or solid."));
  paintAmount.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
    if (!fromUser) return;
    look.setPaintAmount(painting, progress / 1000f);
    showPaint();
    painted();
   }
   @Override public void onStartTrackingTouch(SeekBar seek) {}
   @Override public void onStopTrackingTouch(SeekBar seek) { look.savePaint(getContext()); }
  });

  // 4. Text: only the words on the cards.
  list.addView(heading("TEXT"));
  list.addView(caption("The words on the cards, seen through each card's glass. Separate from Colour above."));
  textUnderValue = style.text("", 12, PanelStyle.MUTED, 500);
  textUnder = slider("Depth: the words under the glass");
  list.addView(labelled("Depth", textUnderValue, textUnder, "The words sit under a thick pane of glass, bent at its edges, a touch soft."));
  textReflectionValue = style.text("", 12, PanelStyle.MUTED, 500);
  textReflection = slider("Reflection over the words");
  list.addView(labelled("Reflection", textReflectionValue, textReflection, "The glass's reflection lying over the words."));
  textShadowValue = style.text("", 12, PanelStyle.MUTED, 500);
  textShadow = slider("Text shadow");
  list.addView(labelled("Shadow", textShadowValue, textShadow, "A soft shadow behind the words."));
  SeekBar.OnSeekBarChangeListener textMoved = new SeekBar.OnSeekBarChangeListener() {
   @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
    if (!fromUser) return;
    float v = progress / 1000f;
    if (seek == textUnder) look.setTextUnder(v); else if (seek == textReflection) look.setTextReflection(v); else look.setTextShadow(v);
    showText();
    textChanged.run();
    if (android.os.Build.VERSION.SDK_INT >= 33) GlassOptics.materialChanged(density, false);
    GlassLook.invalidateAll();
   }
   @Override public void onStartTrackingTouch(SeekBar seek) {}
   @Override public void onStopTrackingTouch(SeekBar seek) { look.saveText(getContext()); }
  };
  textUnder.setOnSeekBarChangeListener(textMoved);
  textReflection.setOnSeekBarChangeListener(textMoved);
  textShadow.setOnSeekBarChangeListener(textMoved);

  LinearLayout actions = new LinearLayout(context);
  actions.setPadding(0, style.dp(12), 0, style.dp(2));
  TextView saveMine = style.pill("Save as mine", false, () -> { look.saveMine(getContext()); buildTiles(); refresh(); });
  saveMine.setContentDescription("Save these settings as my look");
  actions.addView(saveMine, new LayoutParams(0, -2, 1));
  fineToggle = style.pill("Fine-tune", false, this::toggleFineTune);
  LayoutParams fineLp = new LayoutParams(0, -2, 1);
  fineLp.leftMargin = style.dp(8);
  actions.addView(fineToggle, fineLp);
  list.addView(actions);

  // 5. Fine-tune: every dial, grouped by the part of the glass it changes.
  fineTune = new LinearLayout(context);
  fineTune.setOrientation(VERTICAL);
  fineTune.setVisibility(GONE);
  String group = null;
  for (GlassLook.Dial dial : GlassLook.Dial.values()) {
   if (!dial.group.equals(group)) {
    group = dial.group;
    fineTune.addView(heading(groupTitle(group)));
    fineTune.addView(caption(groupHint(group)));
   }
   fineTune.addView(dialRow(context, dial));
  }
  list.addView(fineTune);
  // Fine-tune opens the way you left it last time.
  if (PanelTheme.prefs(context).getBoolean(FINE_OPEN, false)) showFineTune(true);
  buildTiles();
  refresh();
  // ...and scrolled to where you were, so your dials are right there.
  int saved = PanelTheme.prefs(context).getInt(SCROLL_AT, 0);
  if (saved > 0) scroll.post(() -> scroll.scrollTo(0, saved));
 }

 private static final String SCROLL_AT = "glass_tuner_scroll";

 @Override protected void onDetachedFromWindow() {
  PanelTheme.prefs(getContext()).edit().putInt(SCROLL_AT, scroll.getScrollY()).apply();
  super.onDetachedFromWindow();
 }

 /** A short plain explanation under a section or a control. */
 private TextView caption(String text) {
  TextView t = style.text(text, 11.5f, PanelStyle.FAINT, 400);
  t.setPadding(0, 0, style.dp(4), style.dp(2));
  t.setLineSpacing(style.dp(1), 1f);
  return t;
 }

 private TextView subLabel(String text) {
  TextView t = style.text(text, 13, PanelStyle.TEXT, 500);
  t.setPadding(0, style.dp(6), 0, 0);
  return t;
 }

 private static String groupTitle(String group) {
  return "Glass".equals(group) ? "GLASS BODY" : group.toUpperCase(Locale.ROOT);
 }

 private static String groupHint(String group) {
  switch (group) {
   case "Glass": return "The glass itself.";
   case "Edges": return "The rims of the panel, cards and buttons.";
   default: return "How the light plays on the glass.";
  }
 }

 private TextView heading(String label) {
  TextView heading = style.text(label, 11, PanelStyle.FAINT, 600);
  heading.setLetterSpacing(0.12f);
  heading.setPadding(0, style.dp(12), 0, style.dp(2));
  return heading;
 }

 private SeekBar slider(String description) {
  SeekBar bar = new SeekBar(getContext());
  bar.setMax(1000);
  bar.setContentDescription(description);
  bar.setProgressTintList(ColorStateList.valueOf(0xE6F2F5FA));
  bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x40FFFFFF));
  bar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
  bar.setPadding(style.dp(10), style.dp(6), style.dp(10), style.dp(6));
  return bar;
 }

 /** One tile per Look, each drawn in its own glass: a slice of sheet with a card on it. */
 private void buildTiles() {
  tileRow.removeAllViews();
  tiles.clear();
  List<GlassLook.Preset> presets = new ArrayList<>(GlassLook.presets(look.style));
  GlassLook.Preset mine = look.mine(getContext());
  if (mine != null) presets.add(mine);
  for (GlassLook.Preset preset : presets) {
   boolean own = GlassLook.MINE.equals(preset.id);
   GlassLook preview = GlassLook.preview(look, preset.values, own ? look.mineMaster(getContext()) : .5f);
   FrameLayout tile = new FrameLayout(getContext());
   tile.setTag(preset.id);
   tile.setBackground(new GlassSurface(GlassSurface.Role.TILE, density, 14, preview));
   View card = new View(getContext());
   card.setBackground(new GlassSurface(GlassSurface.Role.CARD, density, 7, preview));
   FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(-1, style.dp(20), Gravity.BOTTOM);
   cardLp.setMargins(style.dp(9), 0, style.dp(9), style.dp(9));
   tile.addView(card, cardLp);
   TextView name = style.text(preset.label, 12, PanelStyle.TEXT, 600);
   FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
   nameLp.setMargins(style.dp(10), style.dp(8), style.dp(6), 0);
   tile.addView(name, nameLp);
   tile.setContentDescription("Look: " + preset.label);
   tile.setOnClickListener(v -> {
    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    if (own) look.applyMine(getContext()); else look.apply(preset);
    look.save(getContext());
    afterLookChange();
   });
   LayoutParams lp = new LayoutParams(style.dp(92), style.dp(74));
   lp.rightMargin = style.dp(8);
   tileRow.addView(tile, lp);
   tiles.add(tile);
  }
 }

 private View paletteRow(Context context) {
  HorizontalScrollView scroll = new HorizontalScrollView(context);
  scroll.setHorizontalScrollBarEnabled(false);
  palettes = new LinearLayout(context);
  palettes.setPadding(0, style.dp(4), 0, style.dp(4));
  for (LiquidLighting palette : LiquidLighting.values()) {
   TextView chip = style.text(palette.label, 12, PanelStyle.TEXT, 500);
   chip.setTag(palette);
   chip.setPadding(style.dp(12), style.dp(7), style.dp(12), style.dp(7));
   chip.setContentDescription("Light colours: " + palette.label);
   chip.setOnClickListener(v -> {
    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    look.setPalette(palette);
    PanelTheme.prefs(getContext()).edit().putString(LiquidLighting.KEY, palette.id).apply();
    buildTiles();
    refresh();
    changed(GlassLook.Dial.COLOUR, false);
   });
   LayoutParams lp = new LayoutParams(-2, -2);
   lp.rightMargin = style.dp(6);
   palettes.addView(chip, lp);
  }
  scroll.addView(palettes);
  return scroll;
 }

 private View dialRow(Context context, GlassLook.Dial dial) {
  LinearLayout row = new LinearLayout(context);
  row.setOrientation(VERTICAL);
  row.setPadding(0, style.dp(2), 0, 0);
  LinearLayout labels = new LinearLayout(context);
  labels.addView(style.text(dial.label, 13, PanelStyle.TEXT, 500), new LayoutParams(0, -2, 1));
  TextView value = style.text("", 12, PanelStyle.MUTED, 500);
  readouts[dial.ordinal()] = value;
  labels.addView(value);
  row.addView(labels);
  row.addView(caption(dial.hint));
  SeekBar bar = slider(dial.label);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   @Override public void onProgressChanged(SeekBar seek, int progress, boolean fromUser) {
    if (!fromUser) return;
    look.set(dial, progress / 1000f);
    readout(dial);
    showLook();
    if (dial == GlassLook.Dial.ANGLE) pad.invalidate();
    changed(dial, false);
   }
   @Override public void onStartTrackingTouch(SeekBar seek) {}
   @Override public void onStopTrackingTouch(SeekBar seek) { look.save(getContext()); }
  });
  bars[dial.ordinal()] = bar;
  row.addView(bar, new LayoutParams(-1, style.dp(32)));
  return row;
 }

 private View labelled(String label, TextView value, SeekBar bar, String hint) {
  LinearLayout row = new LinearLayout(getContext());
  row.setOrientation(VERTICAL);
  row.setPadding(0, style.dp(4), 0, 0);
  LinearLayout labels = new LinearLayout(getContext());
  labels.addView(style.text(label, 13, PanelStyle.TEXT, 500), new LayoutParams(0, -2, 1));
  labels.addView(value);
  row.addView(labels);
  if (hint != null) row.addView(caption(hint));
  row.addView(bar, new LayoutParams(-1, style.dp(32)));
  return row;
 }

 /** Round swatches: off, the light colours, six glass colours and a mix of them (a rainbow on edges). */
 private View swatchRow(Context context) {
  HorizontalScrollView scroll = new HorizontalScrollView(context);
  scroll.setHorizontalScrollBarEnabled(false);
  swatches = new LinearLayout(context);
  swatches.setGravity(Gravity.CENTER_VERTICAL);
  swatches.setPadding(0, style.dp(6), 0, style.dp(4));
  for (GlassLook.Tint tint : GlassLook.Tint.values()) {
   View dot = new View(context);
   dot.setTag(tint);
   dot.setOnClickListener(v -> {
    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    look.setPaint(painting, tint);
    look.savePaint(getContext());
    showPaint();
    painted();
   });
   LayoutParams lp = new LayoutParams(style.dp(34), style.dp(34));
   lp.rightMargin = style.dp(10);
   swatches.addView(dot, lp);
  }
  scroll.addView(swatches);
  return scroll;
 }

 /** What a swatch means for the part being painted. */
 private String swatchName(GlassLook.Tint tint) {
  if (painting == GlassLook.Target.EDGES) {
   if (tint == GlassLook.Tint.MIX) return "Rainbow";
   if (tint == GlassLook.Tint.OFF) return "White light";
  }
  return tint.label;
 }

 private android.graphics.drawable.Drawable swatch(GlassLook.Tint tint, boolean chosen) {
  int ring = chosen ? 0xFFFFFFFF : 0x55FFFFFF, ringWidth = style.dp(chosen ? 2.5f : 1f);
  if (tint == GlassLook.Tint.MIX || tint == GlassLook.Tint.LIGHT) {
   int[] colors = tint == GlassLook.Tint.MIX
    ? (painting == GlassLook.Target.EDGES
     ? new int[]{0xFFFF4D4D, 0xFFFFD84D, 0xFF4DFF88, 0xFF4DD8FF, 0xFF7A4DFF, 0xFFFF4DD8, 0xFFFF4D4D}
     : new int[]{0xFF2F5BD3, 0xFF0F8C8C, 0xFF2E9A5E, 0xFFB8741E, 0xFFB5487A, 0xFF6A4BC8, 0xFF2F5BD3})
    : new int[]{look.lightColorAt(0f), look.lightColorAt(1f)};
   ShapeDrawable fill = new ShapeDrawable(new OvalShape());
   fill.setShaderFactory(new ShapeDrawable.ShaderFactory() {
    @Override public android.graphics.Shader resize(int w, int h) {
     return tint == GlassLook.Tint.MIX ? new SweepGradient(w / 2f, h / 2f, colors, null)
      : new android.graphics.LinearGradient(0, 0, w, 0, colors[0], colors[1], android.graphics.Shader.TileMode.CLAMP);
    }
   });
   GradientDrawable border = new GradientDrawable();
   border.setShape(GradientDrawable.OVAL);
   border.setColor(0);
   border.setStroke(ringWidth, ring);
   return new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{fill, border});
  }
  GradientDrawable dot = new GradientDrawable();
  dot.setShape(GradientDrawable.OVAL);
  dot.setColor(tint == GlassLook.Tint.OFF ? (painting == GlassLook.Target.EDGES ? 0xFFE8ECF2 : 0x1FFFFFFF) : tint.color);
  dot.setStroke(ringWidth, ring);
  return dot;
 }

 private void showPaint() {
  GlassLook.Tint chosen = look.paint(painting);
  for (int i = 0; i < targets.getChildCount(); i++) {
   TextView chip = (TextView) targets.getChildAt(i);
   boolean on = chip.getTag() == painting;
   chip.setBackground(new GlassSurface(on ? GlassSurface.Role.SELECTED : GlassSurface.Role.CHIP, density, 0));
   chip.setSelected(on);
  }
  for (int i = 0; i < swatches.getChildCount(); i++) {
   View dot = swatches.getChildAt(i);
   GlassLook.Tint tint = (GlassLook.Tint) dot.getTag();
   dot.setBackground(swatch(tint, tint == chosen));
   dot.setSelected(tint == chosen);
   dot.setContentDescription(painting.label + " colour: " + swatchName(tint));
  }
  paintHeading.setText("COLOUR  ·  " + painting.label.toUpperCase(Locale.ROOT) + ": " + swatchName(chosen).toUpperCase(Locale.ROOT));
  targetHint.setText(painting == GlassLook.Target.CARDS ? "Cards: the boxes holding each clip."
   : painting == GlassLook.Target.EDGES ? "Edges: the glowing outline of the panel, cards and buttons."
   : "Sheet: the big panel behind the cards.");
  float amount = look.paintAmount(painting);
  paintAmount.setProgress(Math.round(amount * 1000));
  paintValue.setText(Math.round(amount * 100) + "%");
  // Opacity means nothing for no colour, or for the edges' own light colours.
  boolean on = chosen != GlassLook.Tint.OFF && !(painting == GlassLook.Target.EDGES && chosen == GlassLook.Tint.LIGHT);
  paintAmount.setEnabled(on);
  paintAmount.setAlpha(on ? 1f : .4f);
 }

 private void showText() {
  textUnder.setProgress(Math.round(look.textUnder() * 1000));
  textReflection.setProgress(Math.round(look.textReflection() * 1000));
  textShadow.setProgress(Math.round(look.textShadow() * 1000));
  textUnderValue.setText(Math.round(look.textUnder() * 100) + "%");
  textReflectionValue.setText(Math.round(look.textReflection() * 100) + "%");
  textShadowValue.setText(Math.round(look.textShadow() * 100) + "%");
 }

 /** Edges are light, so their colour is a light uniform; cards and sheet only need redrawing. */
 private void painted() {
  if (painting == GlassLook.Target.EDGES && android.os.Build.VERSION.SDK_INT >= 33) GlassOptics.lightChanged();
  GlassLook.invalidateAll();
  textChanged.run();
 }

 private static final String FINE_OPEN = "glass_tuner_fine_open";

 private void toggleFineTune() {
  boolean open = fineTune.getVisibility() != VISIBLE;
  showFineTune(open);
  PanelTheme.prefs(getContext()).edit().putBoolean(FINE_OPEN, open).apply();
 }

 private void showFineTune(boolean open) {
  fineTune.setVisibility(open ? VISIBLE : GONE);
  fineToggle.setText(open ? "Hide dials" : "Fine-tune");
 }

 private void afterLookChange() {
  refresh();
  changed(null, true);
 }

 private void refresh() {
  for (GlassLook.Dial dial : GlassLook.Dial.values()) {
   SeekBar bar = bars[dial.ordinal()];
   if (bar != null) bar.setProgress(Math.round(look.get(dial) * 1000));
   readout(dial);
  }
  glow.setProgress(Math.round(look.master() * 1000));
  showGlow();
  showLook();
  showPaint();
  showText();
  followTilt.setChecked(look.get(GlassLook.Dial.TILT) > 0f);
  pad.invalidate();
  if (palettes != null) {
   for (int i = 0; i < palettes.getChildCount(); i++) {
    TextView chip = (TextView) palettes.getChildAt(i);
    boolean chosen = chip.getTag() == look.palette();
    chip.setBackground(new GlassSurface(chosen ? GlassSurface.Role.SELECTED : GlassSurface.Role.CHIP, density, 0));
    chip.setSelected(chosen);
   }
  }
 }

 /** Highlights the chosen Look's tile; a dial moved by hand makes the look your own. */
 private void showLook() {
  String id = look.lookId();
  String label = "Custom";
  for (View tile : tiles) {
   boolean chosen = tile.getTag().equals(id);
   GradientDrawable ring = new GradientDrawable();
   ring.setCornerRadius(style.dp(14));
   ring.setColor(0);
   if (chosen) ring.setStroke(style.dp(2), 0xE6FFFFFF);
   tile.setForeground(ring);
   tile.setSelected(chosen);
   if (chosen) label = String.valueOf(tile.getContentDescription()).replace("Look: ", "");
  }
  looksHeading.setText("LOOKS  ·  " + label.toUpperCase(Locale.ROOT));
 }

 private void showGlow() {
  glowValue.setText(Math.round(look.master() * 200) + "%");
  glow.setStateDescription(glowValue.getText());
 }

 private void readout(GlassLook.Dial dial) {
  TextView value = readouts[dial.ordinal()];
  if (value == null) return;
  float v = look.get(dial);
  value.setText(dial == GlassLook.Dial.ANGLE ? Math.round(v * 360) + "°" : Math.round(v * 100) + "%");
  SeekBar bar = bars[dial.ordinal()];
  if (bar != null) bar.setStateDescription(value.getText());
 }

 /** Pushes the change into every glass surface on screen, right now. */
 private void changed(GlassLook.Dial dial, boolean everything) {
  if (android.os.Build.VERSION.SDK_INT < 33) return;
  float d = density;
  if (everything) GlassOptics.materialChanged(d, true);
  else if (dial != null && dial.light()) GlassOptics.lightChanged();
  else GlassOptics.materialChanged(d, dial != null && dial.geometry());
  if (everything || dial == GlassLook.Dial.TILT) tiltChanged.run();
  GlassLook.invalidateAll();
 }

 /** Drag around the disc to move the light; the dot shows where it comes from. */
 private final class LightPad extends View {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

  LightPad(Context context) {
   super(context);
   setBackground(new GlassSurface(GlassSurface.Role.BUTTON, density, 0));
   setContentDescription("Light direction: drag around the circle");
   setClickable(true);
  }

  @Override protected void onDraw(Canvas canvas) {
   float cx = getWidth() / 2f, cy = getHeight() / 2f, ring = Math.min(cx, cy) * .62f;
   paint.setStyle(Paint.Style.STROKE);
   paint.setStrokeWidth(density);
   paint.setColor(0x33FFFFFF);
   canvas.drawCircle(cx, cy, ring, paint);
   double a = look.get(GlassLook.Dial.ANGLE) * Math.PI * 2;
   float x = cx + (float) Math.cos(a) * ring, y = cy + (float) Math.sin(a) * ring;
   paint.setStyle(Paint.Style.FILL);
   paint.setColor(0x40FFFFFF);
   canvas.drawCircle(x, y, 8 * density, paint);
   paint.setColor(0xFFFFFFFF);
   canvas.drawCircle(x, y, 3.5f * density, paint);
  }

  @SuppressLint("ClickableViewAccessibility")
  @Override public boolean onTouchEvent(MotionEvent e) {
   switch (e.getActionMasked()) {
    case MotionEvent.ACTION_DOWN:
     getParent().requestDisallowInterceptTouchEvent(true);
     // fall through
    case MotionEvent.ACTION_MOVE: {
     double a = Math.atan2(e.getY() - getHeight() / 2f, e.getX() - getWidth() / 2f);
     float v = (float) (a / (Math.PI * 2));
     look.set(GlassLook.Dial.ANGLE, v < 0 ? v + 1 : v);
     readout(GlassLook.Dial.ANGLE);
     SeekBar bar = bars[GlassLook.Dial.ANGLE.ordinal()];
     if (bar != null) bar.setProgress(Math.round(look.get(GlassLook.Dial.ANGLE) * 1000));
     showLook();
     invalidate();
     changed(GlassLook.Dial.ANGLE, false);
     return true;
    }
    case MotionEvent.ACTION_UP:
     performClick();
     look.save(getContext());
     return true;
    case MotionEvent.ACTION_CANCEL:
     look.save(getContext());
     return true;
   }
   return super.onTouchEvent(e);
  }

  @Override public boolean performClick() { super.performClick(); return true; }
 }
}
