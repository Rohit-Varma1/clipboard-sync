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

/** The setup screen's background blur: how strongly the screen behind the panel is blurred.
 *  Phones draw the same radius differently, so each one sets its own. The panel reads the choice
 *  each time it opens. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in code; requires the owning Activity.
final class PanelBlurSection extends LinearLayout {
 private static final int STEP = 10;
 private final Activity activity;

 PanelBlurSection(Activity activity) {
  super(activity);
  this.activity = activity;
  setOrientation(VERTICAL);
  setPadding(dp(16), dp(16), dp(16), dp(14));
  GradientDrawable background = new GradientDrawable();
  background.setColor(0x14FFFFFF);
  background.setCornerRadius(dp(16));
  setBackground(background);
  LayoutParams params = new LayoutParams(-1, -2);
  params.topMargin = dp(20);
  setLayoutParams(params);

  SharedPreferences prefs = PanelTheme.prefs(activity);
  LinearLayout heading = new LinearLayout(activity);
  heading.setGravity(Gravity.CENTER_VERTICAL);
  TextView title = text("Background blur", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  heading.addView(title, new LayoutParams(0, -2, 1));
  TextView shown = text(label(PanelTheme.blur(activity)), 14, 0xFF9B8CFF);
  heading.addView(shown);
  addView(heading);
  addView(SettingsUi.subtitle(activity, "How much the app behind the panel is blurred."));

  SeekBar strength = new SeekBar(activity);
  strength.setMax(PanelTheme.BLUR_MAX / STEP);
  strength.setProgress(PanelTheme.blur(activity) / STEP);
  strength.setContentDescription("Background blur strength");
  strength.setProgressTintList(ColorStateList.valueOf(0xFF9B8CFF));
  strength.setThumbTintList(ColorStateList.valueOf(0xFF9B8CFF));
  LayoutParams strengthLp = new LayoutParams(-1, -2);
  strengthLp.topMargin = dp(10);
  addView(strength, strengthLp);

  TextView hint = text("100% is the standard amount; raise it if the blur looks weak. Off shows a darker, solid "
   + "panel. Applies the next time it opens.", 12, 0x88FFFFFF);
  hint.setPadding(0, dp(8), 0, 0);
  addView(hint);

  strength.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
    if (!fromUser) return;
    prefs.edit().putInt("blur", progress * STEP).apply();
    shown.setText(label(progress * STEP));
   }
   public void onStartTrackingTouch(SeekBar bar) {}
   public void onStopTrackingTouch(SeekBar bar) {}
  });
 }

 private static String label(int percent) { return percent == 0 ? "Off" : percent + "%"; }

 private TextView text(String value, int size, int color) {
  TextView view = new TextView(activity); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
 }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
