package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;

/** How long this phone keeps unpinned history and how much room its images get. Each device
 *  chooses its own; pins are never affected, and the 500-clip cap still applies. */
final class HistorySettings {
 static final int[] KEEP_DAYS = {0, 365, 90, 30, 7, 1};
 static final String[] KEEP_LABELS = {"Forever", "1 year", "3 months", "1 month", "1 week", "1 day"};
 static final int[] IMAGE_MB = {128, 256, 512, 1024};
 static final String[] IMAGE_LABELS = {"128 MB", "256 MB", "512 MB", "1 GB"};
 static final int DEFAULT_IMAGE_MB = 256;
 /** 0 keeps clips until the item cap or image budget removes them. */
 final int keepDays, imageMb;

 private HistorySettings(SharedPreferences p) {
  keepDays = valid(KEEP_DAYS, p.getInt("keep_days", 0), 0);
  imageMb = valid(IMAGE_MB, p.getInt("image_mb", DEFAULT_IMAGE_MB), DEFAULT_IMAGE_MB);
 }

 long maxAgeMillis() { return keepDays * 86_400_000L; }
 long imageBytes() { return imageMb * 1024L * 1024; }
 String keepLabel() { return KEEP_LABELS[indexOf(KEEP_DAYS, keepDays)]; }
 String imageLabel() { return IMAGE_LABELS[indexOf(IMAGE_MB, imageMb)]; }

 /** Whether moving to {@code next} days can delete clips the current setting keeps. */
 static boolean shorter(int current, int next) { return next != 0 && (current == 0 || next < current); }

 static SharedPreferences prefs(Context context) {
  return context.getSharedPreferences("history", Context.MODE_PRIVATE);
 }

 static HistorySettings load(Context context) { return new HistorySettings(prefs(context)); }

 static int indexOf(int[] values, int value) {
  for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
  return 0;
 }

 private static int valid(int[] values, int value, int fallback) {
  for (int v : values) if (v == value) return value;
  return fallback;
 }
}
