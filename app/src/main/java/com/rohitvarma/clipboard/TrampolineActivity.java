package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.Settings;
import android.util.TypedValue;
import android.util.Log;

/** The app's launcher entry and cross-app entry point rolled into one. Tapping the icon, a GestureControl
 *  "Launch app → Clipboard" gesture, the notification, or the created shortcut all land here: if the panel
 *  is set up it hosts the floating panel's lifetime; on first run (no overlay permission yet) it
 *  sends the user to setup instead. Launched with {@code ACTION_CREATE_SHORTCUT} it hands back a bindable
 *  "Clipboard Panel" shortcut so the gesture can also be wired through GestureControl's shortcut picker. */
public final class TrampolineActivity extends Activity {
 static final String ACTION_OPEN = "com.rohitvarma.clipboard.OPEN_PANEL";
 /** Set when the edge handle already opened a side sheet, which this host only adopts. */
 static final String EXTRA_ADOPT = "com.rohitvarma.clipboard.ADOPT_PANEL";
 private boolean wantsPanel, resumed, bound, opened;
 private OverlayService.PanelBinder panel;
 private final ServiceConnection connection = new ServiceConnection() {
  @Override public void onServiceConnected(ComponentName name, IBinder binder) {
   trace("service connected");
   panel = (OverlayService.PanelBinder) binder;
   openWhenReady();
  }
  @Override public void onServiceDisconnected(ComponentName name) {
   panel = null;
   finish();
  }
 };

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  trace("create");
  AppUpdates.initialize(this);
  if (Intent.ACTION_CREATE_SHORTCUT.equals(getIntent().getAction())) {
   returnShortcut();
   finish();
  } else if (!Settings.canDrawOverlays(this)) {
   startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   finish();
  } else {
   AppUpdates.checkIfDue(this);
   getWindow().setWindowAnimations(0);
   wantsPanel = true;
   Intent service = new Intent(this, OverlayService.class);
   startForegroundService(service);
   bound = bindService(service, connection, BIND_AUTO_CREATE);
   if (!bound) finish();
  }
 }

 @Override protected void onResume() {
  super.onResume();
  resumed = true;
  trace("resume");
  openWhenReady();
 }

 @Override protected void onNewIntent(Intent intent) {
  super.onNewIntent(intent);
  trace("new intent");
  setIntent(intent);
  if (Intent.ACTION_CREATE_SHORTCUT.equals(intent.getAction())) { returnShortcut(); return; }
  if (intent.getBooleanExtra(EXTRA_ADOPT, false)) {
   // Before binding, openWhenReady adopts from the updated intent.
   if (opened && wantsPanel() && panel != null) panel.adopt(this);
   return;
  }
  if (opened && wantsPanel() && panel != null) panel.toggleFor(this);
  else leavePanel(); // A second launch before binding cancels the pending open.
 }

 private void openWhenReady() {
  if (!opened && resumed && wantsPanel() && panel != null) {
   opened = true;
   trace("open");
   if (getIntent().getBooleanExtra(EXTRA_ADOPT, false)) panel.adopt(this);
   else panel.toggleFor(this);
  }
 }

 boolean wantsPanel() { return wantsPanel && !isFinishing() && !isDestroyed(); }

 @Override protected void onUserLeaveHint() {
  super.onUserLeaveHint();
  trace("user left");
  // Home/Recents notify the foreground Activity even when an overlay misses their broadcast.
  leavePanel();
 }

 @Override protected void onStop() {
  resumed = false;
  trace("stop");
  if (panel != null) panel.ownerLeft(this);
  if (wantsPanel && !isChangingConfigurations()) leavePanel();
  super.onStop();
 }

 @Override protected void onDestroy() {
  wantsPanel = false;
  trace("destroy");
  if (panel != null) panel.ownerLeft(this);
  if (bound) { unbindService(connection); bound = false; }
  panel = null;
  super.onDestroy();
 }

 private void leavePanel() {
  wantsPanel = false;
  if (panel != null) panel.ownerLeft(this);
  if (!isFinishing()) finish();
 }

 private void trace(String event) {
  if (BuildConfig.DEBUG) Log.d("ClipPanel", "host=" + System.identityHashCode(this) + " " + event +
   " requested=" + wantsPanel + " resumed=" + resumed + " opened=" + opened + " finishing=" + isFinishing());
 }

 @Override public void finish() {
  super.finish();
  overridePendingTransition(0, 0);
 }

 private void returnShortcut() {
  Intent open = new Intent(this, TrampolineActivity.class)
   .setAction(ACTION_OPEN)
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
  Intent result = new Intent()
   .putExtra(Intent.EXTRA_SHORTCUT_INTENT, open)
   .putExtra(Intent.EXTRA_SHORTCUT_NAME, "Clipboard Panel")
   .putExtra(Intent.EXTRA_SHORTCUT_ICON, icon());
  setResult(RESULT_OK, result);
 }

 /** Draws the launcher-style violet tile with a clipboard glyph so the gesture has a recognisable icon. */
 private Bitmap icon() {
  int s = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 48, getResources().getDisplayMetrics());
  Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
  Canvas c = new Canvas(bmp);
  Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
  p.setShader(new LinearGradient(0, 0, s, s, 0xFF6D5EF0, 0xFF9B7CFF, Shader.TileMode.CLAMP));
  float r = s * 0.24f;
  c.drawRoundRect(0, 0, s, s, r, r, p);
  p.setShader(null);
  p.setColor(0xFFFFFFFF);
  p.setTextAlign(Paint.Align.CENTER);
  p.setTextSize(s * 0.5f);
  Paint.FontMetrics fm = p.getFontMetrics();
  c.drawText("📋", s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, p);
  return bmp;
 }
}
