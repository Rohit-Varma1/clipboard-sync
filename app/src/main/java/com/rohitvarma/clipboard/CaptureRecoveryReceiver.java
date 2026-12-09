package com.rohitvarma.clipboard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

/** Resume enabled capture after unlock or an update, without opening the panel. */
public final class CaptureRecoveryReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context, Intent intent) {
  String action = intent.getAction();
  if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
  AppUpdates.initialize(context);
  if (!CaptureSettings.isEnabled(context) || !Settings.canDrawOverlays(context)) return;
  try {
   context.startForegroundService(new Intent(context, OverlayService.class));
  } catch (RuntimeException e) {
   Log.w(CaptureUserService.TAG, "Could not resume capture after " + action, e);
  }
 }
}
