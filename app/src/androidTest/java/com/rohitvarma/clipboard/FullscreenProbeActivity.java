package com.rohitvarma.clipboard;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** A plain screen that hides the status and navigation bars, like a video or game, for checking
 *  that the edge handle steps aside in fullscreen apps and returns when the bars come back. */
public final class FullscreenProbeActivity extends Activity {
 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  View root = new View(this);
  root.setBackgroundColor(0xFF120F18);
  setContentView(root);
  getWindow().setDecorFitsSystemWindows(false);
  WindowInsetsController bars = getWindow().getInsetsController();
  bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
  bars.hide(WindowInsets.Type.systemBars());
 }
}
