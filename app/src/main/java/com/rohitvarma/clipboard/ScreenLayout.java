package com.rohitvarma.clipboard;

import android.app.Activity;
import android.graphics.Insets;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.ScrollView;

/** Keeps custom settings headers and inputs clear of system bars, cutouts and the keyboard. */
final class ScreenLayout {
 private ScreenLayout() {}
 static void show(Activity activity, ScrollView scroll) {
  if (activity.getActionBar() != null) activity.getActionBar().hide();
  activity.getWindow().setDecorFitsSystemWindows(false);
  scroll.setBackgroundColor(0xFF120F18);
  scroll.setFillViewport(true);
  scroll.setOnApplyWindowInsetsListener((view, windowInsets) -> {
   Insets insets = windowInsets.getInsets(WindowInsets.Type.systemBars()
    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
   view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
   return windowInsets;
  });
  activity.setContentView(scroll);
  activity.getWindow().getInsetsController().setSystemBarsAppearance(0,
   WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
  scroll.requestApplyInsets();
 }
}
