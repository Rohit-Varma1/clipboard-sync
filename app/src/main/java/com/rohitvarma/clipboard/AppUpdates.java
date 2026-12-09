package com.rohitvarma.clipboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One in-flight fetch shared by the launcher, Settings and the background job. */
final class AppUpdates {
 static final int JOB_ID = 73100, NOTIFICATION_ID = 73101;
 private static final String CHANNEL = "app_updates";
 private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "ClipboardUpdates"));
 private static final Handler main = new Handler(Looper.getMainLooper());
 private static final List<Callback> callbacks = new ArrayList<>();
 private static boolean checking;
 interface Callback { void complete(AppUpdateChecker.Result result); }

 static void initialize(Context context) {
  schedule(context);
  if (new AppUpdateStore(context).cached(BuildConfig.VERSION_CODE) == null) cancelNotification(context);
 }
 static void checkIfDue(Context context) {
  check(context, false, null);
 }
 static synchronized boolean check(Context context, boolean manual, Callback callback) {
  if (checking) {
   if (callback != null) callbacks.add(callback);
   return true;
  }
  Context app = context.getApplicationContext();
  AppUpdateStore store = new AppUpdateStore(app);
  long now = System.currentTimeMillis();
  if (!manual && !AppUpdateChecker.due(store.checkedAt(), store.attemptedAt(), now)) return false;
  checking = true;
  if (callback != null) callbacks.add(callback);
  store.attempted(now);
  worker.execute(() -> {
   AppUpdateChecker.Result result = AppUpdateChecker.check(BuildConfig.VERSION_CODE, BuildConfig.UPDATE_MANIFEST_URL);
   try {
    store.save(result, System.currentTimeMillis());
    if (result.outcome == AppUpdateChecker.Outcome.CURRENT) cancelNotification(app);
    if (result.update != null && store.notificationsEnabled() &&
      AppUpdateChecker.shouldNotify(result.update.versionCode, BuildConfig.VERSION_CODE, store.notifiedCode()) &&
      notifyUpdate(app, result.update)) store.notified(result.update.versionCode);
   } catch (RuntimeException e) { Log.w("ClipboardUpdates", "Could not save or notify update", e); }
   List<Callback> delivered;
   synchronized (AppUpdates.class) {
    checking = false;
    delivered = new ArrayList<>(callbacks);
    callbacks.clear();
   }
   main.post(() -> { for (Callback cb : delivered) cb.complete(result); });
  });
  return true;
 }
 static synchronized void removeCallback(Callback callback) { callbacks.remove(callback); }

 static void schedule(Context context) {
  JobScheduler scheduler = context.getSystemService(JobScheduler.class);
  if (scheduler == null) return;
  if (!new AppUpdateStore(context).notificationsEnabled()) { scheduler.cancel(JOB_ID); return; }
  if (scheduler.getPendingJob(JOB_ID) != null) return;
  scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, AppUpdateJobService.class))
   .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setPersisted(true)
   .setPeriodic(12L * 60 * 60 * 1000).build());
 }
 static void cancelNotification(Context context) {
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  if (manager != null) manager.cancel(NOTIFICATION_ID);
 }
 static Intent downloadIntent(AppUpdateChecker.Update update) {
  return new Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
 }
 private static boolean notifyUpdate(Context context, AppUpdateChecker.Update update) {
  if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
    != PackageManager.PERMISSION_GRANTED) return false;
  NotificationManager manager = context.getSystemService(NotificationManager.class);
  if (manager == null || !manager.areNotificationsEnabled()) return false;
  NotificationChannel channel = new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT);
  channel.setDescription("New Clipboard versions on Rohit Downloads");
  channel.setSound(null, null);
  channel.enableVibration(false);
  manager.createNotificationChannel(channel);
  if (manager.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
  PendingIntent download = PendingIntent.getActivity(context, 73102, downloadIntent(update),
   PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  PendingIntent settings = PendingIntent.getActivity(context, 73103,
   new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP),
   PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  String body = "You have " + BuildConfig.VERSION_NAME + ". Tap to download from Rohit Downloads.";
  Notification notification = new Notification.Builder(context, CHANNEL)
   .setSmallIcon(R.drawable.ic_update).setContentTitle("Clipboard " + update.versionName + " is available")
   .setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body))
   .setContentIntent(download).setCategory(Notification.CATEGORY_RECOMMENDATION)
   .setOnlyAlertOnce(true).setAutoCancel(true)
   .addAction(new Notification.Action.Builder(null, "Get update", download).build())
   .addAction(new Notification.Action.Builder(null, "Open settings", settings).build()).build();
  manager.notify(NOTIFICATION_ID, notification);
  return true;
 }
}
