package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Width controls for the edge sheet; changing the slider never changes a clip or motion setting. */
@android.annotation.SuppressLint("ViewConstructor")
final class PanelWidthSection extends LinearLayout {
 private final Activity activity;
 private final SharedPreferences prefs;
 private final SeekBar width;
 private final TextView shown, reset;
 private final SharedPreferences.OnSharedPreferenceChangeListener changed = (p, key) -> {
  if (PanelWidth.KEY.equals(key) || PanelAppearance.KEY.equals(key)) refresh();
 };

 PanelWidthSection(Activity activity) {
  super(activity); this.activity = activity; prefs = PanelTheme.prefs(activity);
  setOrientation(VERTICAL); setPadding(dp(16), dp(16), dp(16), dp(14));
  GradientDrawable background = new GradientDrawable();
  background.setColor(0x14FFFFFF); background.setCornerRadius(dp(16)); setBackground(background);
  LayoutParams box = new LayoutParams(-1, -2); box.topMargin = dp(20); setLayoutParams(box);
  LinearLayout heading = new LinearLayout(activity); heading.setGravity(Gravity.CENTER_VERTICAL);
  TextView title = text("Edge panel width", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  heading.addView(title, new LayoutParams(0, -2, 1));
  shown = text("", 14, 0xFFB9C3D9); heading.addView(shown); addView(heading);
  addView(SettingsUi.subtitle(activity, "How wide the panel is when you pull it from the edge handle."));

  width = new SeekBar(activity); width.setMax(PanelWidth.MAX - PanelWidth.MIN);
  width.setContentDescription("Edge panel width");
  width.setProgressTintList(ColorStateList.valueOf(0xFF9B8CFF));
  width.setThumbTintList(ColorStateList.valueOf(0xFF9B8CFF));
  LayoutParams slider = new LayoutParams(-1, -2); slider.topMargin = dp(10); addView(width, slider);
  width.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
    if (fromUser) { prefs.edit().putInt(PanelWidth.KEY, PanelWidth.MIN + progress).apply(); refresh(); }
   }
   public void onStartTrackingTouch(SeekBar bar) {}
   public void onStopTrackingTouch(SeekBar bar) {}
  });
  LinearLayout actions = new LinearLayout(activity);
  TextView original = button("Original · 80%");
  original.setContentDescription("Use original panel width, 80 percent");
  original.setOnClickListener(v -> { prefs.edit().putInt(PanelWidth.KEY, 80).apply(); refresh(); });
  actions.addView(original, new LayoutParams(0, -2, 1));
  reset = button(""); reset.setContentDescription("Reset edge panel width to style default");
  reset.setOnClickListener(v -> { prefs.edit().remove(PanelWidth.KEY).apply(); refresh(); });
  LayoutParams resetLp = new LayoutParams(0, -2, 1); resetLp.leftMargin = dp(8); actions.addView(reset, resetLp);
  addView(actions);
  TextView hint = text("60–94% of the screen. The bottom panel keeps its usual size.", 12, 0xB3FFFFFF);
  hint.setPadding(0, dp(10), 0, 0); addView(hint); refresh();
 }
 private void refresh() {
  int percent = PanelWidth.percent(activity);
  shown.setText(percent + "%"); width.setProgress(percent - PanelWidth.MIN);
  width.setStateDescription(percent + " percent");
  reset.setText("Reset · " + PanelWidth.defaultPercent(activity) + "%");
 }
 @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); prefs.registerOnSharedPreferenceChangeListener(changed); refresh(); }
 @Override protected void onDetachedFromWindow() { prefs.unregisterOnSharedPreferenceChangeListener(changed); super.onDetachedFromWindow(); }
 private TextView button(String value) {
  TextView t = text(value, 13, 0xFFF3F1F8); t.setGravity(Gravity.CENTER); t.setMinHeight(dp(44));
  t.setPadding(dp(8), dp(8), dp(8), dp(8));
  GradientDrawable bg = new GradientDrawable(); bg.setColor(0x16FFFFFF); bg.setCornerRadius(dp(12)); t.setBackground(bg);
  return t;
 }
 private TextView text(String value, int size, int color) { TextView t = new TextView(activity); t.setText(value); t.setTextSize(size); t.setTextColor(color); return t; }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
