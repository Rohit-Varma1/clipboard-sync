package com.rohitvarma.clipboard;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.concurrent.CopyOnWriteArraySet;

/** Gives the edge handle a trusted window, and pastes a tapped clip into the text box you were typing in.
 *
 *  Trusted window: Chrome won't let a site ask for a permission while an
 *  ordinary overlay ("draw over other apps") is on screen, and the handle is on screen over every
 *  app; Android treats an accessibility service's overlay as trusted, so Chrome lets those through
 *  (proven on the Pixel, 2026-10-08: hiding the handle let permission.site ask). While it is off the
 *  handle falls back to an ordinary overlay.
 *
 *  Paste: when the panel opens it notes the text box you're typing in, in the app below, and after a
 *  tap pastes into that box once its app has focus again. It looks for text boxes, and reads only the
 *  chosen box's own text, to insert a clip at its cursor when the app ignores paste.
 *  It listens to no events. */
public final class HandleAccessibility extends AccessibilityService {
 private static final Handler MAIN = new Handler(Looper.getMainLooper());
 private static final CopyOnWriteArraySet<Runnable> listeners = new CopyOnWriteArraySet<>();
 private static volatile HandleAccessibility connected;

 /** The window manager that draws trusted overlays, or null while the service is off. */
 static WindowManager windows() {
  HandleAccessibility service = connected;
  return service == null ? null : service.getSystemService(WindowManager.class);
 }

 static boolean on() { return connected != null; }

 /** Whether the service is switched on in Accessibility settings, even if it has yet to connect
  *  (it reconnects a moment after an update). */
 static boolean switchedOn(android.content.Context context) {
  String enabled = android.provider.Settings.Secure.getString(context.getContentResolver(),
   android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
  if (enabled == null) return false;
  // Android stores either the full class name or the short ".HandleAccessibility" form.
  android.content.ComponentName mine = new android.content.ComponentName(context, HandleAccessibility.class);
  for (String entry : enabled.split(":")) {
   if (mine.equals(android.content.ComponentName.unflattenFromString(entry.trim()))) return true;
  }
  return false;
 }

 /** The text box you're typing in, in the app on screen, or null. Asked while the panel opens: the
  *  app's window stays listed under the translucent panel host. */
 static AccessibilityNodeInfo focusedField() {
  HandleAccessibility service = connected;
  if (service == null) return null;
  try {
   fresh(service);
   AccessibilityWindowInfo app = null;
   // Listed from the top: the focused app window if it isn't ours, else the topmost app below ours.
   for (AccessibilityWindowInfo window : service.getWindows()) {
    if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
    AccessibilityNodeInfo root = window.getRoot();
    if (root == null || service.getPackageName().equals(String.valueOf(root.getPackageName()))) continue;
    if (app == null || window.isFocused()) app = window;
    if (window.isFocused()) break;
   }
   return app == null ? null : fieldIn(app.getRoot());
  } catch (RuntimeException e) {
   return null;
  }
 }

 /** The package of the app on screen under the panel (not this app), or null. */
 static String foregroundPackage() {
  HandleAccessibility service = connected;
  if (service == null) return null;
  try {
   String found = null;
   for (AccessibilityWindowInfo window : service.getWindows()) {
    if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
    AccessibilityNodeInfo root = window.getRoot();
    if (root == null || service.getPackageName().equals(String.valueOf(root.getPackageName()))) continue;
    if (found == null || window.isFocused()) found = String.valueOf(root.getPackageName());
    if (window.isFocused()) break;
   }
   return found;
  } catch (RuntimeException e) {
   return null;
  }
 }

 /** The focused text box in a window; failing that, its only visible one. Telegram opens a chat with
  *  a blinking cursor in the message box that Android doesn't count as focus until it's tapped. */
 private static AccessibilityNodeInfo fieldIn(AccessibilityNodeInfo root) {
  if (root == null) return null;
  AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
  if (focused != null && focused.isEditable()) return focused;
  AccessibilityNodeInfo only = null;
  java.util.ArrayDeque<AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
  queue.add(root);
  for (int seen = 0; !queue.isEmpty() && seen < 600; seen++) {
   AccessibilityNodeInfo node = queue.poll();
   if (node.isEditable() && node.isVisibleToUser()) {
    if (only != null) return null; // Two boxes: no way to know which one was meant.
    only = node;
   }
   for (int i = 0; i < node.getChildCount(); i++) {
    AccessibilityNodeInfo child = node.getChild(i);
    if (child != null) queue.add(child);
   }
  }
  return only;
 }

 /** How a paste into a noted text box ended. */
 enum Paste { DONE, REFUSED, GONE }

 /** Waits, up to {@code timeoutMillis}, for the field's window to take focus back from the panel,
  *  then pastes: the paste action, or for text the clip written in at the cursor, for apps that
  *  ignore paste. REFUSED means the box was there but took neither; GONE means it went away or its
  *  app never got focus back. Blocks, so it runs off the main thread. */
 static Paste pasteInto(AccessibilityNodeInfo field, String text, long timeoutMillis) {
  long deadline = SystemClock.uptimeMillis() + timeoutMillis;
  while (true) {
   HandleAccessibility service = connected;
   if (service == null) return Paste.GONE;
   try {
    fresh(service);
    AccessibilityWindowInfo window = window(service, field.getWindowId());
    if (window != null && window.isFocused()) return paste(window, field, text);
   } catch (RuntimeException e) {
    trace("paste failed: " + e);
    return Paste.GONE;
   }
   if (SystemClock.uptimeMillis() > deadline) { trace("app never got focus back"); return Paste.GONE; }
   SystemClock.sleep(30);
  }
 }

 private static Paste paste(AccessibilityWindowInfo window, AccessibilityNodeInfo field, String text) {
  // The app may have rebuilt the box while the panel was up; find it again in the same window.
  AccessibilityNodeInfo target = field.refresh() && field.isEditable() ? field : fieldIn(window.getRoot());
  if (target == null) { trace("text box gone"); return Paste.GONE; }
  if (!target.isFocused()) {
   boolean took = target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
   trace("box not focused; focus " + took);
   target.refresh();
  }
  if (target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return Paste.DONE;
  trace("paste action refused");
  if (text != null && insert(target, text)) return Paste.DONE;
  return Paste.REFUSED;
 }

 /** Writes the clip in at the cursor, replacing any selection, and puts the cursor after it. */
 private static boolean insert(AccessibilityNodeInfo field, String clip) {
  CharSequence shown = field.isShowingHintText() ? "" : field.getText();
  String current = shown == null ? "" : shown.toString();
  int start = field.getTextSelectionStart(), end = field.getTextSelectionEnd();
  if (start < 0 || end < 0 || start > current.length() || end > current.length()) start = end = current.length();
  if (start > end) { int swap = start; start = end; end = swap; }
  Bundle args = new Bundle();
  args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
   current.substring(0, start) + clip + current.substring(end));
  if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { trace("set text refused"); return false; }
  Bundle cursor = new Bundle();
  cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start + clip.length());
  cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + clip.length());
  field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor);
  trace("wrote the clip in at the cursor");
  return true;
 }

 private static void trace(String step) { if (BuildConfig.DEBUG) Log.d("ClipPanel", "paste: " + step); }

 private static AccessibilityWindowInfo window(HandleAccessibility service, int windowId) {
  List<AccessibilityWindowInfo> windows = service.getWindows();
  for (AccessibilityWindowInfo window : windows) if (window.getId() == windowId) return window;
  return null;
 }

 /** The service hears no events, so its node cache can't know what changed; read afresh each time. */
 private static void fresh(HandleAccessibility service) {
  if (Build.VERSION.SDK_INT >= 33) service.clearCache();
 }

 /** Runs on the main thread whenever the service connects or goes away. */
 static void listen(Runnable listener) { listeners.add(listener); }
 static void unlisten(Runnable listener) { listeners.remove(listener); }

 @Override protected void onServiceConnected() {
  connected = this;
  notifyChanged();
 }

 @Override public boolean onUnbind(Intent intent) {
  gone();
  return super.onUnbind(intent);
 }

 @Override public void onDestroy() {
  gone();
  super.onDestroy();
 }

 private void gone() {
  if (connected != this) return;
  connected = null;
  notifyChanged();
 }

 private static void notifyChanged() {
  MAIN.post(() -> { for (Runnable listener : listeners) listener.run(); });
 }

 @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
 @Override public void onInterrupt() {}
}
