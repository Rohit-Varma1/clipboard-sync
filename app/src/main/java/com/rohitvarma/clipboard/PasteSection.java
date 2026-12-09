package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** The setup screen's paste section: whether tapping a clip also pastes it into the text box you were
 *  typing in. {@link HandleAccessibility} does the pasting, so it says when that service is off. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in code; requires the owning Activity.
final class PasteSection extends LinearLayout {
 private final Activity activity;
 private final TextView off, offButton;
 private final Runnable serviceChanged = this::refresh;

 static SharedPreferences prefs(Context context) {
  return context.getSharedPreferences("paste", Context.MODE_PRIVATE);
 }

 /** On unless turned off: a tapped clip goes straight into the focused text box. */
 static boolean enabled(Context context) { return prefs(context).getBoolean("auto", true); }

 PasteSection(Activity activity) {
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

  TextView title = text("Tap to paste", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  addView(title);
  addView(SettingsUi.subtitle(activity, "Tap a clip in the panel and it goes straight into the box you were typing in."));
  Switch auto = new Switch(activity);
  auto.setText("Paste when I tap a clip");
  auto.setTextColor(0xFFF3F1F8);
  auto.setTextSize(15);
  auto.setMinHeight(dp(48));
  auto.setChecked(enabled(activity));
  auto.setOnCheckedChangeListener((v, on) -> { prefs(activity).edit().putBoolean("auto", on).apply(); refresh(); });
  addView(auto, new LayoutParams(-1, -2));
  TextView hint = text("With no text box focused, a tap only copies.", 12, 0x88FFFFFF);
  hint.setPadding(0, dp(6), 0, 0);
  addView(hint);
  off = text("Needs Clipboard's accessibility service (\"Clipboard edge handle\"). It looks only for the box you're typing in.", 13, 0x99FFFFFF);
  off.setPadding(0, dp(10), 0, 0);
  addView(off);
  offButton = text("Open Accessibility settings", 14, 0xFF9B8CFF);
  offButton.setPadding(0, dp(10), 0, dp(4));
  offButton.setOnClickListener(v -> activity.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
  addView(offButton);
  refresh();
 }

 @Override protected void onAttachedToWindow() {
  super.onAttachedToWindow();
  HandleAccessibility.listen(serviceChanged);
  refresh();
 }

 @Override protected void onDetachedFromWindow() {
  HandleAccessibility.unlisten(serviceChanged);
  super.onDetachedFromWindow();
 }

 void refresh() {
  int show = enabled(activity) && !HandleAccessibility.on() ? View.VISIBLE : View.GONE;
  off.setVisibility(show);
  offButton.setVisibility(show);
 }

 private TextView text(String value, int size, int color) {
  TextView view = new TextView(activity); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
 }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
