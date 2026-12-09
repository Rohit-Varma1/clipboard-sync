package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** The setup screen's panel colour for the Original style. Living colour (the default) fills the
 *  whole sheet with one of the {@link PanelPalette}s, Custom, or the colours of the app it is pulled
 *  over, at a Calm or Rich strength; Aurora Classic keeps the earlier drifting glow and its seven
 *  colours. The panel reads the choice each time it opens. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in code; requires the owning Activity.
final class PanelColorSection extends LinearLayout {
 private final Activity activity;
 private final SharedPreferences prefs;
 private final TextView shown, hint;
 private final LinearLayout row, fillRow, strengthRow;
 private final View strengthBox;
 private final SeekBar hue;
 private View customSwatch;

 PanelColorSection(Activity activity) {
  super(activity);
  this.activity = activity;
  prefs = PanelTheme.prefs(activity);
  setOrientation(VERTICAL);
  setPadding(dp(16), dp(16), dp(16), dp(14));
  GradientDrawable background = new GradientDrawable();
  background.setColor(0x14FFFFFF);
  background.setCornerRadius(dp(16));
  setBackground(background);
  LayoutParams params = new LayoutParams(-1, -2);
  params.topMargin = dp(20);
  setLayoutParams(params);

  LinearLayout heading = new LinearLayout(activity);
  heading.setGravity(Gravity.CENTER_VERTICAL);
  TextView title = text("Panel colour", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  heading.addView(title, new LayoutParams(0, -2, 1));
  shown = text("", 14, 0xFF9B8CFF);
  heading.addView(shown);
  addView(heading);
  addView(SettingsUi.subtitle(activity, "Only for the Original style: the colour of its glass, cards and buttons."));

  fillRow = segmented(new String[]{"Living colour", "Aurora Classic"}, i -> {
   prefs.edit().putString(PanelTheme.FILL, i == 0 ? "living" : "classic").apply();
   show();
  });
  LayoutParams fillLp = new LayoutParams(-1, -2);
  fillLp.topMargin = dp(12);
  addView(fillRow, fillLp);

  LinearLayout strengthLine = new LinearLayout(activity);
  strengthLine.setGravity(Gravity.CENTER_VERTICAL);
  strengthLine.addView(text("Strength", 14, 0xD9FFFFFF), new LayoutParams(0, -2, 1));
  strengthRow = segmented(new String[]{"Calm", "Rich"}, i -> {
   prefs.edit().putString(PanelTheme.STRENGTH, i == 0 ? "calm" : "rich").apply();
   show();
  });
  strengthLine.addView(strengthRow, new LayoutParams(dp(180), -2));
  strengthBox = strengthLine;
  LayoutParams strengthLp = new LayoutParams(-1, -2);
  strengthLp.topMargin = dp(10);
  addView(strengthLine, strengthLp);

  HorizontalScrollView scroll = new HorizontalScrollView(activity);
  scroll.setHorizontalScrollBarEnabled(false);
  row = new LinearLayout(activity);
  row.setPadding(0, dp(12), 0, dp(4));
  scroll.addView(row);
  addView(scroll);

  hue = new SeekBar(activity);
  hue.setMax(359);
  hue.setProgress(prefs.getInt("hue", 200));
  hue.setContentDescription("Custom panel colour hue");
  int[] rainbow = new int[7];
  for (int i = 0; i < rainbow.length; i++) rainbow[i] = Color.HSVToColor(new float[]{i * 60f % 360f, 0.5f, 1f});
  GradientDrawable track = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, rainbow);
  track.setCornerRadius(dp(4));
  hue.setProgressDrawable(track);
  hue.setMinHeight(dp(8));
  hue.setMaxHeight(dp(8));
  LayoutParams hueLp = new LayoutParams(-1, -2);
  hueLp.topMargin = dp(10);
  addView(hue, hueLp);
  hue.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
    if (!fromUser) return;
    prefs.edit().putInt("hue", progress).apply();
    // While dragging, only Custom's own swatch and the thumb change.
    hue.setThumbTintList(ColorStateList.valueOf(PanelTheme.of("custom", progress).primary));
    if (customSwatch != null) customSwatch.setBackground(living()
     ? meshSwatch("custom", true, "rich".equals(prefs.getString(PanelTheme.STRENGTH, "calm"))) : classicSwatch("custom", true));
   }
   public void onStartTrackingTouch(SeekBar bar) {}
   public void onStopTrackingTouch(SeekBar bar) {}
  });

  hint = text("", 12, 0x88FFFFFF);
  hint.setPadding(0, dp(8), 0, 0);
  addView(hint);
  show();
  showForStyle();
 }

 private boolean living() { return !"classic".equals(prefs.getString(PanelTheme.FILL, "living")); }

 private String chosen() {
  return living() ? PanelPalette.migrate(prefs.getString(PanelTheme.PALETTE, prefs.getString("theme", "aurora")))
   : prefs.getString("theme", "aurora");
 }

 /** Repaints every control for the saved choices. */
 private void show() {
  boolean living = living();
  select(fillRow, living ? 0 : 1);
  boolean rich = "rich".equals(prefs.getString(PanelTheme.STRENGTH, "calm"));
  select(strengthRow, rich ? 1 : 0);
  strengthBox.setVisibility(living ? VISIBLE : GONE);
  String current = chosen();
  String[] names = living ? PanelPalette.NAMES : PanelTheme.NAMES;
  String[] labels = living ? PanelPalette.LABELS : PanelTheme.LABELS;
  row.removeAllViews();
  for (int i = 0; i < names.length; i++) {
   String name = names[i];
   boolean selected = name.equals(current);
   View swatch = new View(activity);
   swatch.setBackground(living ? meshSwatch(name, selected, rich) : classicSwatch(name, selected));
   swatch.setSelected(selected);
   swatch.setContentDescription(labels[i] + " panel colour" + (selected ? ", selected" : ""));
   swatch.setOnClickListener(v -> {
    prefs.edit().putString(living ? PanelTheme.PALETTE : "theme", name).apply();
    show();
   });
   LayoutParams lp = new LayoutParams(dp(40), dp(40));
   lp.rightMargin = dp(8);
   row.addView(swatch, lp);
   if ("custom".equals(name)) customSwatch = swatch;
   if (selected) shown.setText(labels[i]);
  }
  hue.setVisibility("custom".equals(current) ? VISIBLE : GONE);
  hue.setThumbTintList(ColorStateList.valueOf(PanelTheme.of("custom", hue.getProgress()).primary));
  String note = !living ? "The drifting glow from before. Applies the next time the panel opens."
   : "app".equals(current) ? "Takes the colours of the app you pull the panel over. Apps with black-and-white icons keep Aurora."
   : rich ? "Rich shows more colour behind the title; the small line under it is a little harder to read on some colours."
   : "Applies the next time the panel opens, on this phone only.";
  hint.setText(note);
 }

 /** A small living mesh in a circle, ringed in white when chosen. From the app shows a colour wheel. */
 private Drawable meshSwatch(String name, boolean selected, boolean rich) {
  GradientDrawable ring = new GradientDrawable();
  ring.setShape(GradientDrawable.OVAL);
  ring.setColor(0x00000000);
  ring.setStroke(dp(selected ? 2 : 1), selected ? 0xE6FFFFFF : 0x33FFFFFF);
  Drawable fill;
  if ("app".equals(name)) {
   GradientDrawable wheel = new GradientDrawable();
   wheel.setShape(GradientDrawable.OVAL);
   wheel.setGradientType(GradientDrawable.SWEEP_GRADIENT);
   wheel.setColors(new int[]{0xFF25D366, 0xFF229ED9, 0xFF9B8CFF, 0xFFE1306C, 0xFFD97757, 0xFF25D366});
   fill = wheel;
  } else {
   fill = new PanelMesh(dp(20), PanelPalette.named(name, prefs.getInt("hue", 200)),
    rich ? PanelMesh.Strength.RICH : PanelMesh.Strength.CALM, true, true);
  }
  LayerDrawable layers = new LayerDrawable(new Drawable[]{fill, ring});
  if (selected) layers.setLayerInset(0, dp(4), dp(4), dp(4), dp(4));
  return layers;
 }

 /** Aurora Classic's swatch: the theme's three lights, with a white ring when chosen. */
 private GradientDrawable classicSwatch(String name, boolean selected) {
  PanelTheme theme = PanelTheme.of(name, hue.getProgress());
  GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
   new int[]{theme.primary, theme.secondary, theme.tertiary});
  fill.setShape(GradientDrawable.OVAL);
  fill.setStroke(dp(selected ? 3 : 1), selected ? 0xFFFFFFFF : 0x33FFFFFF);
  return fill;
 }

 private interface Pick { void chosen(int index); }

 /** Two or more choices side by side; the chosen one is lit. */
 private LinearLayout segmented(String[] labels, Pick pick) {
  LinearLayout box = new LinearLayout(activity);
  GradientDrawable track = new GradientDrawable();
  track.setColor(0x1FFFFFFF);
  track.setCornerRadius(dp(12));
  box.setBackground(track);
  box.setPadding(dp(3), dp(3), dp(3), dp(3));
  for (int i = 0; i < labels.length; i++) {
   int index = i;
   TextView option = text(labels[i], 14, 0xFFF3F1F8);
   option.setGravity(Gravity.CENTER);
   option.setMinHeight(dp(40));
   option.setOnClickListener(v -> pick.chosen(index));
   box.addView(option, new LayoutParams(0, -2, 1));
  }
  return box;
 }

 private void select(LinearLayout box, int index) {
  for (int i = 0; i < box.getChildCount(); i++) {
   TextView option = (TextView) box.getChildAt(i);
   boolean on = i == index;
   GradientDrawable lit = new GradientDrawable();
   lit.setColor(on ? 0x40FFFFFF : 0x00000000);
   lit.setCornerRadius(dp(9));
   option.setBackground(lit);
   option.setTypeface(Typeface.create(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL));
   option.setSelected(on);
   option.setContentDescription(option.getText() + (on ? ", selected" : ""));
  }
 }

 // Shown only while the Original style is chosen; the glass styles have their own colours.
 private final SharedPreferences.OnSharedPreferenceChangeListener styleChanged = (p, key) -> {
  if (PanelAppearance.KEY.equals(key)) showForStyle();
 };

 private void showForStyle() {
  setVisibility(PanelAppearance.ORIGINAL.equals(PanelAppearance.load(activity)) ? VISIBLE : GONE); // Rain has its own colours
 }

 @Override protected void onAttachedToWindow() {
  super.onAttachedToWindow();
  prefs.registerOnSharedPreferenceChangeListener(styleChanged);
  showForStyle();
 }

 @Override protected void onDetachedFromWindow() {
  prefs.unregisterOnSharedPreferenceChangeListener(styleChanged);
  super.onDetachedFromWindow();
 }

 private TextView text(String value, int size, int color) {
  TextView view = new TextView(activity); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
 }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
