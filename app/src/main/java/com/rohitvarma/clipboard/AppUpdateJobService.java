package com.rohitvarma.clipboard;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Independent of capture and sync; Android chooses when network/battery conditions allow it. */
public final class AppUpdateJobService extends JobService {
 private AppUpdates.Callback callback;
 private int generation;
 @Override public boolean onStartJob(JobParameters params) {
  if (!new AppUpdateStore(this).notificationsEnabled()) return false;
  int token = ++generation;
  callback = result -> {
   if (token != generation) return;
   callback = null; jobFinished(params, false);
  };
  boolean started = AppUpdates.check(this, true, callback);
  if (!started) callback = null;
  return started;
 }
 @Override public boolean onStopJob(JobParameters params) {
  // A bounded fetch may finish for the settings screen; the stopped job has no completion callback.
  if (callback != null) AppUpdates.removeCallback(callback);
  generation++;
  callback = null;
  return false;
 }
}
