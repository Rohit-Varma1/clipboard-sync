package com.rohitvarma.clipboard;

import android.content.Context;

/** The edge sheet's width on this device. An unset override preserves each material's defaults. */
final class PanelWidth {
 static final String KEY = "edge_width_percent";
 static final int MIN = 60, MAX = 94;
 static int defaultPercent(Context context) {
  return PanelAppearance.SMOKED.equals(PanelAppearance.load(context)) ? 74 : 80;
 }
 static int percent(Context context) {
  return Math.max(MIN, Math.min(MAX, PanelTheme.prefs(context).getInt(KEY, defaultPercent(context))));
 }
 static int pixels(Context context, int screenWidth) {
  float density = context.getResources().getDisplayMetrics().density;
  int requested = Math.round(screenWidth * (percent(context) / 100f));
  if (!PanelTheme.prefs(context).contains(KEY)) return Math.min(Math.round(360 * density), requested);
  return Math.max(1, Math.min(screenWidth - 2 * Math.round(10 * density), requested));
 }
 private PanelWidth() {}
}
