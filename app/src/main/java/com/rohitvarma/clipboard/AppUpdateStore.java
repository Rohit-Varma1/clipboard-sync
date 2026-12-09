package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;

/** Separate from clipboard, pairing and edge settings; network checks never touch those stores. */
final class AppUpdateStore {
 final SharedPreferences prefs;
 AppUpdateStore(Context context) { prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE); }
 long checkedAt() { return prefs.getLong("checked_at", 0); }
 long attemptedAt() { return prefs.getLong("attempted_at", 0); }
 long notifiedCode() { return prefs.getLong("notified_code", 0); }
 boolean notificationsEnabled() { return prefs.getBoolean("notifications_enabled", true); }
 void notificationsEnabled(boolean enabled) { prefs.edit().putBoolean("notifications_enabled", enabled).apply(); }
 void attempted(long now) { prefs.edit().putLong("attempted_at", now).apply(); }
 void notified(long code) { prefs.edit().putLong("notified_code", code).apply(); }
 AppUpdateChecker.Update cached(long installedCode) {
  AppUpdateChecker.Result result = AppUpdateChecker.parse(prefs.getString("update", ""), installedCode);
  return result.update;
 }
 void save(AppUpdateChecker.Result result, long now) {
  if (result.outcome == AppUpdateChecker.Outcome.FAILED) return;
  SharedPreferences.Editor editor = prefs.edit().putLong("checked_at", now)
   .putString("outcome", result.outcome.name());
  if (result.versionName != null) editor.putString("latest_version", result.versionName);
  if (result.update != null) editor.putString("update", result.update.json());
  else if (result.outcome == AppUpdateChecker.Outcome.CURRENT) {
   editor.remove("update").remove("notified_code");
  }
  // Missing/offline feeds keep the last known offer; only a valid current feed retires it.
  editor.apply();
 }
 String status() {
  AppUpdateChecker.Update update = cached(BuildConfig.VERSION_CODE);
  if (update != null) return "Clipboard " + update.versionName + " is ready to download";
  if (checkedAt() == 0) return "Check for a newer version on Rohit Downloads";
  if (AppUpdateChecker.Outcome.UNPUBLISHED.name().equals(prefs.getString("outcome", "")))
   return "The Clipboard update feed is not published yet";
  String latest = prefs.getString("latest_version", "");
  return "You're up to date · latest release " + latest;
 }
}
