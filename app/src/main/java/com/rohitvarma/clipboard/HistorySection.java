package com.rohitvarma.clipboard;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The setup screen's history section: how long unpinned clips stay and how much room images get.
 *  Choices are saved for {@link OverlayService}, which applies them to the store. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in code; requires the owning Activity.
final class HistorySection extends LinearLayout {
 private final Activity activity;
 private final TextView keep, images;

 HistorySection(Activity activity) {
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

  TextView title = text("History", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  addView(title);
  addView(SettingsUi.subtitle(activity, "How long clips are kept, and how much room images get."));
  keep = row("Keep unpinned clips", this::chooseKeep);
  images = row("Image storage", this::chooseImages);
  TextView hint = text("Pinned clips are always kept. Up to 500 recent clips; older images leave first when "
   + "storage is full. Applies to this phone only.", 12, 0x88FFFFFF);
  hint.setPadding(0, dp(6), 0, 0);
  addView(hint);
  refresh();
 }

 void refresh() {
  HistorySettings current = HistorySettings.load(activity);
  keep.setText(current.keepLabel() + "  ›");
  images.setText(current.imageLabel() + "  ›");
 }

 private void chooseKeep() {
  HistorySettings current = HistorySettings.load(activity);
  new AlertDialog.Builder(activity).setTitle("Keep unpinned clips")
   .setSingleChoiceItems(HistorySettings.KEEP_LABELS, HistorySettings.indexOf(HistorySettings.KEEP_DAYS, current.keepDays), (dialog, which) -> {
    dialog.dismiss();
    int days = HistorySettings.KEEP_DAYS[which];
    if (days == current.keepDays) return;
    Runnable save = () -> { HistorySettings.prefs(activity).edit().putInt("keep_days", days).apply(); refresh(); };
    if (!HistorySettings.shorter(current.keepDays, days)) { save.run(); return; }
    confirm("Unpinned clips older than " + HistorySettings.KEEP_LABELS[which].toLowerCase(java.util.Locale.ROOT)
     + " will be deleted from this phone. Pinned clips stay.", save);
   }).setNegativeButton("Cancel", null).show();
 }

 private void chooseImages() {
  HistorySettings current = HistorySettings.load(activity);
  new AlertDialog.Builder(activity).setTitle("Image storage")
   .setSingleChoiceItems(HistorySettings.IMAGE_LABELS, HistorySettings.indexOf(HistorySettings.IMAGE_MB, current.imageMb), (dialog, which) -> {
    dialog.dismiss();
    int mb = HistorySettings.IMAGE_MB[which];
    if (mb == current.imageMb) return;
    Runnable save = () -> { HistorySettings.prefs(activity).edit().putInt("image_mb", mb).apply(); refresh(); };
    if (mb > current.imageMb) { save.run(); return; }
    confirm("The oldest unpinned images beyond " + HistorySettings.IMAGE_LABELS[which]
     + " will be deleted from this phone. Pinned images stay.", save);
   }).setNegativeButton("Cancel", null).show();
 }

 private void confirm(String message, Runnable save) {
  new AlertDialog.Builder(activity).setTitle("Delete older clips?").setMessage(message)
   .setPositiveButton("Delete", (dialog, which) -> save.run()).setNegativeButton("Cancel", null).show();
 }

 private TextView row(String label, Runnable onTap) {
  LinearLayout row = new LinearLayout(activity);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setMinimumHeight(dp(48));
  row.setBackgroundResource(android.R.drawable.list_selector_background);
  TextView name = text(label, 15, 0xFFF3F1F8);
  row.addView(name, new LayoutParams(0, -2, 1));
  TextView value = text("", 14, 0xFF9B8CFF);
  row.addView(value);
  row.setOnClickListener(v -> onTap.run());
  row.setContentDescription(label);
  addView(row, new LayoutParams(-1, -2));
  return value;
 }

 private TextView text(String value, int size, int color) {
  TextView view = new TextView(activity); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
 }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
