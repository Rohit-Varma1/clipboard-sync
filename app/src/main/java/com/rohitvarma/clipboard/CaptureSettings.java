package com.rohitvarma.clipboard;

import android.content.Context;

/** Remember a deliberate start/stop across app updates and Android restarts. */
final class CaptureSettings {
 static boolean isEnabled(Context context) {
  return context.getSharedPreferences("capture", Context.MODE_PRIVATE).getBoolean("enabled", false);
 }

 static void setEnabled(Context context, boolean enabled) {
  context.getSharedPreferences("capture", Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply();
 }
}
