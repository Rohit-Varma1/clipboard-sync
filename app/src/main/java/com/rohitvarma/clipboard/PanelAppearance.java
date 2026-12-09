package com.rohitvarma.clipboard;

import android.content.Context;

/** Panel material is independent of the existing colour and opening/closing choices. */
final class PanelAppearance {
 static final String ORIGINAL = "original", SMOKED = "smoked_crystal", LIQUID = "optical_liquid_glass", RAIN = "rain";
 /** City lights out of focus, drawn by {@link SceneSurface}. */
 static final String LENS = "lens";
 /** Calmer moving scenes than Rain, also drawn by {@link SceneSurface}: snowfall past city lights,
  *  shot silk in slow folds, smoke through coloured light. */
 static final String SNOW = "snow", SATIN = "satin", HAZE = "haze";
 static final String KEY = "appearance";
 static String load(Context context) {
  String saved=PanelTheme.prefs(context).getString(KEY, ORIGINAL);
  return LIQUID.equals(saved) ? LIQUID : SMOKED.equals(saved) ? SMOKED : RAIN.equals(saved) ? RAIN : scene(saved) ? saved : ORIGINAL;
 }
 static boolean scene(String name) {
  return LENS.equals(name) || SNOW.equals(name) || SATIN.equals(name) || HAZE.equals(name);
 }
 /** The calm scenes hold their picture under a brightness ceiling and take darker cards, so words
  *  read anywhere on the sheet. Lens keeps the look it was released with. */
 static boolean calm(String name) {
  return scene(name) && !LENS.equals(name);
 }
 private PanelAppearance() {}
}
