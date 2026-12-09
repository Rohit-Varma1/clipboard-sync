package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** The update section uses the setup screen's existing spacing and colours. */
@android.annotation.SuppressLint("ViewConstructor") // Created only in code; requires the owning Activity.
final class AppUpdateSettings extends LinearLayout {
 private final Activity activity;
 private final AppUpdateStore store;
 private final TextView status, hint;
 private final Button check, download;
 private final Switch notifications;
 private boolean checking;
 private String message;
 private final SharedPreferences.OnSharedPreferenceChangeListener changed = (prefs, key) -> refresh();
 private final AppUpdates.Callback completed = result -> {
  if (!isAttachedToWindow()) return;
  checking = false;
  message = result.outcome == AppUpdateChecker.Outcome.FAILED ? "Couldn't check · " + result.error : null;
  refresh();
 };

 AppUpdateSettings(Activity activity) {
  super(activity);
  this.activity = activity;
  store = new AppUpdateStore(activity);
  setOrientation(VERTICAL);
  setPadding(dp(16), dp(16), dp(16), dp(14));
  GradientDrawable background = new GradientDrawable();
  background.setColor(0x14FFFFFF);
  background.setCornerRadius(dp(16));
  setBackground(background);
  LayoutParams params = new LayoutParams(-1, -2);
  params.topMargin = dp(20);
  setLayoutParams(params);

  TextView title = text("App updates", 18, 0xFFF3F1F8);
  title.setTypeface(title.getTypeface(), Typeface.BOLD);
  addView(title);
  addView(SettingsUi.subtitle(activity, "New versions of Clipboard from Rohit Downloads."));
  TextView installed = text("Installed: Clipboard " + BuildConfig.VERSION_NAME, 13, 0x99FFFFFF);
  installed.setPadding(0, dp(2), 0, dp(12));
  addView(installed);
  status = text("", 14, 0x99FFFFFF);
  status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
  addView(status);

  LinearLayout actions = new LinearLayout(activity);
  actions.setPadding(0, dp(8), 0, dp(8));
  check = button("Check for updates");
  check.setOnClickListener(v -> {
   checking = true;
   message = null;
   refresh();
   AppUpdates.check(activity, true, completed);
  });
  actions.addView(check, new LayoutParams(0, -2, 1));
  download = button("Get update");
  download.setOnClickListener(v -> {
   AppUpdateChecker.Update update = store.cached(BuildConfig.VERSION_CODE);
   if (update != null) open(AppUpdates.downloadIntent(update));
  });
  LayoutParams downloadParams = new LayoutParams(0, -2, 1);
  downloadParams.leftMargin = dp(8);
  actions.addView(download, downloadParams);
  addView(actions);

  notifications = new Switch(activity);
  notifications.setText("Update notifications");
  notifications.setTextSize(14);
  notifications.setTextColor(0xFFF3F1F8);
  notifications.setMinHeight(dp(48));
  notifications.setChecked(store.notificationsEnabled());
  notifications.setOnCheckedChangeListener((button, enabled) -> {
   store.notificationsEnabled(enabled);
   AppUpdates.schedule(activity);
   if (!enabled) AppUpdates.cancelNotification(activity);
   else if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
     != PackageManager.PERMISSION_GRANTED)
    activity.requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 8);
   refresh();
  });
  addView(notifications);
  hint = text("", 12, 0x88FFFFFF);
  addView(hint);
  TextView notes = text("Release notes ↗", 13, 0xFF9B8CFF);
  notes.setPadding(0, dp(12), 0, 0);
  notes.setMinHeight(dp(48));
  notes.setOnClickListener(v -> open(new Intent(Intent.ACTION_VIEW,
   Uri.parse("https://rohit-downloads.pages.dev/clipboard-release-notes"))));
  addView(notes);
  refresh();
 }

 @Override protected void onAttachedToWindow() {
  super.onAttachedToWindow();
  store.prefs.registerOnSharedPreferenceChangeListener(changed);
  AppUpdates.initialize(activity);
  AppUpdates.checkIfDue(activity);
  refresh();
 }
 @Override protected void onDetachedFromWindow() {
  store.prefs.unregisterOnSharedPreferenceChangeListener(changed);
  AppUpdates.removeCallback(completed);
  checking = false;
  super.onDetachedFromWindow();
 }
 void refresh() {
  if (status == null) return;
  AppUpdateChecker.Update update = store.cached(BuildConfig.VERSION_CODE);
  status.setText(checking ? "Checking Rohit Downloads…" : message != null ? message : store.status());
  status.setTextColor(update != null && message == null ? 0xFF9B8CFF : 0x99FFFFFF);
  check.setEnabled(!checking);
  check.setText(checking ? "Checking…" : "Check for updates");
  download.setVisibility(update == null ? GONE : VISIBLE);
  boolean allowed = Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
   == PackageManager.PERMISSION_GRANTED;
  hint.setText(!store.notificationsEnabled() ? "Off · you can still check here anytime" : !allowed ?
   "Allow Clipboard notifications in Android settings to receive update alerts" :
   "Checks twice a day · one quiet alert per version");
 }
 private void open(Intent intent) {
  try { activity.startActivity(intent); }
  catch (ActivityNotFoundException e) { Toast.makeText(activity, "No browser could open this link", Toast.LENGTH_SHORT).show(); }
 }
 private TextView text(String value, int size, int color) {
  TextView view = new TextView(activity); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
 }
 private Button button(String value) {
  Button button = new Button(activity); button.setAllCaps(false); button.setText(value); return button;
 }
 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
