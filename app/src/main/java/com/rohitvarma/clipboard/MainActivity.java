package com.rohitvarma.clipboard;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import rikka.shizuku.Shizuku;

/** Setup screen: walk the two permissions the panel needs (Shizuku for background capture, overlay for
 *  the floating bubble), then hand off to {@link OverlayService}, which is the actual product surface. */
public final class MainActivity extends Activity {
 private static final int ACCENT = 0xFF9B8CFF;
 private final Handler main = new Handler(Looper.getMainLooper());
 private TextView shizukuState, overlayState, serviceState, pasteState;
 private AppUpdateSettings updates;
 // Setup folds into one line once everything is on; tapping it shows the steps again.
 private LinearLayout steps;
 private View setupDone;
 private boolean stepsShown;

 private final Shizuku.OnBinderReceivedListener received = () -> main.post(this::refresh);
 private final Shizuku.OnBinderDeadListener died = () -> main.post(this::refresh);
 private final Shizuku.OnRequestPermissionResultListener permission = (code, result) -> main.post(this::refresh);

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  int pad = dp(20);
  LinearLayout root = new LinearLayout(this);
  root.setOrientation(LinearLayout.VERTICAL);
  root.setBackgroundColor(0xFF120F18);
  root.setPadding(pad, pad, pad, pad);

  TextView title = new TextView(this);
  title.setText("Clipboard");
  title.setTextColor(0xFFF3F1F8);
  title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
  title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
  root.addView(title);

  TextView sub = new TextView(this);
  sub.setText("Everything you copy, saved to a floating panel you can pull up over any app.");
  sub.setTextColor(0x99FFFFFF);
  sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
  sub.setPadding(0, dp(6), 0, 0);
  root.addView(sub);

  // Setup: what Clipboard needs to work.
  root.addView(SettingsUi.group(this, "Setup", "What Clipboard needs to work."));
  setupDone = SettingsUi.link(this, "All set ✓", "Capture, the floating panel and tap to paste are all on. Tap to see the steps.",
   ACCENT, () -> { stepsShown = true; refresh(); });
  root.addView(setupDone);
  steps = new LinearLayout(this);
  steps.setOrientation(LinearLayout.VERTICAL);
  steps.setPadding(0, dp(10), 0, 0);
  shizukuState = step(steps, "1 · Background capture (Shizuku)", "Allow Shizuku",
   v -> { try { Shizuku.requestPermission(1); } catch (Throwable e) { toast(e.toString()); } });
  overlayState = step(steps, "2 · Floating panel (overlay)", "Allow overlay",
   v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
    Uri.parse("package:" + getPackageName()))));
  serviceState = step(steps, "3 · The panel", "Start panel",
   v -> startPanel());
  pasteState = step(steps, "4 · Tap to paste (Accessibility)", "Open Accessibility",
   v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
  root.addView(steps);

  // Open the panel: the ways to bring it up.
  root.addView(SettingsUi.group(this, "Open the panel", "Ways to bring up your clips over any app."));
  root.addView(SettingsUi.link(this, "Edge handle", "A slim handle on the screen edge. Swipe it to pull the panel out.",
   SettingsUi.TEXT, () -> startActivity(new Intent(this, EdgeActivity.class))));
  Intent gestures = getPackageManager().getLaunchIntentForPackage("com.rohitvarma.gesturecontrol");
  root.addView(SettingsUi.link(this, "From a gesture", "In GestureControl, add a shortcut → “Clipboard Panel”, then bind it to any gesture.",
   SettingsUi.TEXT, gestures == null ? null : () -> startActivity(gestures)));
  Button open = accentButton("Open panel now");
  open.setOnClickListener(v -> {
   startPanel();
   startActivity(new Intent(this, TrampolineActivity.class).setAction(TrampolineActivity.ACTION_OPEN));
  });
  root.addView(open);

  // Look: how the panel looks.
  root.addView(SettingsUi.group(this, "Look", "How the panel looks. Glass styles have more settings inside the panel: ⋮ → Tune glass."));
  section(root, new PanelAppearanceSection(this));
  section(root, new PanelLayoutSection(this));
  section(root, new PanelWidthSection(this));
  section(root, new PanelBlurSection(this));
  section(root, new PanelColorSection(this));
  section(root, new LiquidLightingSection(this));

  // Clips: pasting, and how long clips are kept.
  root.addView(SettingsUi.group(this, "Clips", "Pasting, and how long clips are kept."));
  section(root, new PasteSection(this));
  section(root, new HistorySection(this));

  // Your devices: sync.
  root.addView(SettingsUi.group(this, "Your devices", "Share clips with your Mac and other phones."));
  root.addView(SettingsUi.link(this, "Across your devices", "Pair a Mac or another phone: copy on one, paste on the other. Pins stay in sync.",
   SettingsUi.TEXT, () -> startActivity(new Intent(this, SyncActivity.class))));

  // App: updates and the background service.
  root.addView(SettingsUi.group(this, "App", "Updates and the background service."));
  updates = new AppUpdateSettings(this);
  section(root, updates);
  root.addView(SettingsUi.action(this, "Stop panel service",
   "Stops saving new copies and removes the panel and edge handle, until you start it again in Setup.",
   SettingsUi.DANGER, () -> new android.app.AlertDialog.Builder(this)
    .setTitle("Stop Clipboard?")
    .setMessage("New copies won't be saved, and the panel and edge handle go away until you tap Start panel in Setup.")
    .setPositiveButton("Stop", (dialog, which) -> {
     startService(new Intent(this, OverlayService.class).setAction(OverlayService.ACTION_STOP));
     stepsShown = true;
     main.postDelayed(this::refresh, 300);
    })
    .setNegativeButton("Cancel", null)
    .show()));
  View end = new View(this);
  root.addView(end, new LinearLayout.LayoutParams(1, dp(24)));

  ScrollView scroll = new ScrollView(this);
  scroll.addView(root);
  ScreenLayout.show(this, scroll);

  Shizuku.addBinderReceivedListenerSticky(received);
  Shizuku.addBinderDeadListener(died);
  Shizuku.addRequestPermissionResultListener(permission);
 }

 @Override protected void onResume() {
  super.onResume(); refresh();
  updates.refresh();
  AppUpdates.checkIfDue(this);
 }

 @Override protected void onDestroy() {
  Shizuku.removeBinderReceivedListener(received);
  Shizuku.removeBinderDeadListener(died);
  Shizuku.removeRequestPermissionResultListener(permission);
  main.removeCallbacksAndMessages(null);
  super.onDestroy();
 }

 /** A settings section inside a group: closer to its neighbours than the groups are. */
 private void section(LinearLayout root, View view) {
  root.addView(view);
  SettingsUi.tighten(view);
 }

 private void startPanel() {
  if (Build.VERSION.SDK_INT >= 33 &&
    checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
   requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 7);
  }
  if (!Settings.canDrawOverlays(this)) { toast("Grant overlay permission first"); return; }
  startForegroundService(new Intent(this, OverlayService.class));
  main.postDelayed(this::refresh, 400);
 }

 private void refresh() {
  boolean shizuku = false, granted = false;
  try { shizuku = Shizuku.pingBinder(); granted = shizuku && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
  catch (Throwable ignored) {}
  set(shizukuState, granted ? "Granted" :
   shizuku ? "Shizuku running · tap Allow" : "Start the Shizuku app, then return here", granted);

  boolean overlay = Settings.canDrawOverlays(this);
  set(overlayState, overlay ? "Granted" : "Needed to show the panel over other apps", overlay);

  boolean paste = HandleAccessibility.switchedOn(this);
  set(pasteState, paste ? "On — a tapped clip is pasted into the box you're typing in"
   : "Turn on “Clipboard edge handle”. Until then a tap only copies, and Chrome can't show permission prompts while the edge handle is up", paste);

  boolean running = isServiceRunning();
  set(serviceState, running ? "Running — open it from your gesture or the edge handle" : "Not started", running);
  boolean done = granted && overlay && running && paste;
  if (!done) stepsShown = false;
  boolean folded = done && !stepsShown;
  steps.setVisibility(folded ? View.GONE : View.VISIBLE);
  setupDone.setVisibility(folded ? View.VISIBLE : View.GONE);
 }

 @SuppressWarnings("deprecation")
 private boolean isServiceRunning() {
  ActivityManager am = getSystemService(ActivityManager.class);
  for (ActivityManager.RunningServiceInfo s : am.getRunningServices(50))
   if (OverlayService.class.getName().equals(s.service.getClassName())) return true;
  return false;
 }

 // ----- tiny UI kit -----

 private TextView step(LinearLayout root, String label, String action, View.OnClickListener onTap) {
  LinearLayout box = new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  GradientDrawable bg = new GradientDrawable();
  bg.setColor(0x14FFFFFF);
  bg.setCornerRadius(dp(16));
  box.setBackground(bg);
  box.setPadding(dp(16), dp(14), dp(16), dp(14));
  LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, -2);
  boxLp.bottomMargin = dp(10);
  box.setLayoutParams(boxLp);

  TextView t = new TextView(this);
  t.setText(label);
  t.setTextColor(0xFFF3F1F8);
  t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
  t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
  box.addView(t);

  TextView status = new TextView(this);
  status.setTextColor(0x99FFFFFF);
  status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
  status.setPadding(0, dp(4), 0, dp(10));
  box.addView(status);

  Button b = new Button(this);
  b.setAllCaps(false);
  b.setText(action);
  b.setOnClickListener(onTap);
  box.addView(b, new LinearLayout.LayoutParams(-2, -2));

  root.addView(box);
  return status;
 }

 private Button accentButton(String text) {
  Button b = new Button(this);
  b.setAllCaps(false);
  b.setText(text);
  b.setTextColor(Color.WHITE);
  b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
  GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
   new int[]{0xFF6D5EF0, 0xFF9B7CFF});
  bg.setCornerRadius(dp(16));
  b.setBackground(bg);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
  lp.topMargin = dp(8);
  b.setLayoutParams(lp);
  return b;
 }

 private void set(TextView t, String msg, boolean ok) {
  t.setText(msg);
  t.setTextColor(ok ? ACCENT : 0x99FFFFFF);
 }

 private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

 private int dp(int v) {
  return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
 }
}
