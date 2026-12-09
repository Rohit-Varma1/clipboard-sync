package com.rohitvarma.clipboard;

import android.content.*;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.*;
import android.os.Process;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.*;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.*;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

/** Shell-owned capture service. Shell holds READ_CLIPBOARD_IN_BACKGROUND, so it can observe every
 *  copy, and it can write the clipboard for any foreground app without the usual restriction. */
public final class CaptureUserService extends ICaptureService.Stub {
 static final String TAG = "ClipProbe";
 private static final String SHELL = "com.android.shell";
 private static final int MAX_IMAGE = 32 << 20;
 private final List<Bundle> pending = new ArrayList<>();
 private final Map<Long, byte[]> images = new HashMap<>();
 private Context shell;
 private Object clipboard, input, windowManager, taskManager;
 private Method captureDisplay;
 private long nextId = 1, lastChange;
 private int changes;
 private String error = "Capture not initialized", lastSignature = "";
 private final String session = UUID.randomUUID().toString();
 private final Set<String> ownWrites = new HashSet<>();
 private static final String WRITE_MARKER = "com.rohitvarma.clipboard.WRITE";
 /** SystemUI skips its copy preview overlay for shell-sourced clips carrying this extra (Android 13+). */
 private static final String SUPPRESS_OVERLAY = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY";

 public CaptureUserService() {}

 public CaptureUserService(Context context) {
  HiddenApiBypass.addHiddenApiExemptions("L");
  try {
   shell = context.createPackageContext(SHELL, Context.CONTEXT_IGNORE_SECURITY);
   IBinder binder = (IBinder) HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"), null, "getService", "clipboard");
   clipboard = HiddenApiBypass.invoke(Class.forName("android.content.IClipboard$Stub"), null, "asInterface", binder);
   invoke("addPrimaryClipChangedListener", new IOnPrimaryClipChangedListener.Stub() {
    @Override public void dispatchPrimaryClipChanged() { capture(false); }
   });
   error = "";
   Log.i(TAG, "listener registered");
   // Recover the current copy if it happened while Shizuku was down or we were reconnecting.
   new Handler(Looper.getMainLooper()).post(() -> capture(true));
  } catch (Throwable e) {
   error = root(e);
   Log.e(TAG, "setup failed", e);
  }
 }

 /** Calls an IClipboard method, matching each supplied extra (listener, ClipData) to a parameter by
  *  type and filling the remaining package, attribution tag, user and device arguments by position. */
 private Object invoke(String name, Object... extras) throws Exception {
  for (Executable e : HiddenApiBypass.getDeclaredMethods(clipboard.getClass())) {
   if (!(e instanceof Method m)) continue;
   if (!m.getName().equals(name)) continue;
   Class<?>[] types = m.getParameterTypes();
   Object[] args = new Object[types.length];
   int strings = 0, ints = 0;
   outer:
   for (int i = 0; i < types.length; i++) {
    for (Object extra : extras) {
     if (extra != null && types[i].isInstance(extra)) { args[i] = extra; continue outer; }
    }
    if (types[i] == String.class) args[i] = strings++ == 0 ? SHELL : null;
    else if (types[i] == int.class) args[i] = ints++ == 0 ? Process.myUid() / 100000 : 0;
    else throw new IllegalStateException("Unexpected " + name + Arrays.toString(types));
   }
   m.setAccessible(true);
   return m.invoke(clipboard, args);
  }
  throw new NoSuchMethodException(name);
 }

 private synchronized void capture(boolean recovered) {
  long identity = Binder.clearCallingIdentity();
  try {
   changes++;
   lastChange = System.currentTimeMillis();
   ClipData clip = (ClipData) invoke("getPrimaryClip");
   if (clip == null || clip.getItemCount() == 0) { add(bundle("empty", null)); return; }
   ClipDescription description = clip.getDescription();
   PersistableBundle extras = description.getExtras();
   if (extras != null && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)) { add(bundle("sensitive", null)); return; }
   if (extras != null && ownWrites.remove(extras.getString(WRITE_MARKER))) {
    lastSignature = "text:" + description.getTimestamp() + ":" + clip.getItemAt(0).getText();
    return;
   }
   ClipData.Item item = clip.getItemAt(0);
   Uri uri = item.getUri();
   String mime = null;
   if (uri != null) {
    for (int i = 0; i < description.getMimeTypeCount(); i++) {
     String type = description.getMimeType(i);
     if (type.startsWith("image/") && !type.equals("image/*")) { mime = type; break; }
    }
    if (mime == null) mime = shell.getContentResolver().getType(uri);
   }
   if (uri != null && mime != null && mime.startsWith("image/")) {
    byte[] bytes = ShellImageReader.read(uri, MAX_IMAGE);
    String signature = "image:" + description.getTimestamp() + ":" + bytes.length + ":" + Arrays.hashCode(bytes);
    if (signature.equals(lastSignature)) return;
    lastSignature = signature;
    Bundle b = bundle("image", mime);
    b.putInt("size", bytes.length);
    b.putBoolean("recovered", recovered);
    images.put(b.getLong("id"), bytes);
    add(b);
    return;
   }
   CharSequence text = item.getText();
   // A video or file clip (another app's, or a recording) has no text: saving it would leave a blank card.
   if (text == null && uri != null && !description.hasMimeType("text/*")) { Log.i(TAG, "skipped a non-image file clip"); return; }
   if (text == null) text = item.coerceToText(shell);
   // A new OS timestamp distinguishes intentionally copying identical text again.
   String signature = "text:" + description.getTimestamp() + ":" + text;
   if (signature.equals(lastSignature)) return;
   lastSignature = signature;
   Bundle event = bundle("text", text.toString());
   event.putBoolean("recovered", recovered);
   add(event);
  } catch (Throwable e) {
   Log.e(TAG, "capture failed", e);
   add(bundle("error", root(e)));
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 private Bundle bundle(String kind, String value) {
  Bundle b = new Bundle();
  b.putLong("id", nextId++);
  b.putLong("time", System.currentTimeMillis());
  b.putLong("elapsed", SystemClock.elapsedRealtime());
  b.putString("kind", kind);
  b.putString("value", value);
  b.putString("session", session);
  return b;
 }

 private void add(Bundle b) {
  pending.add(b);
  Log.i(TAG, "captured #" + b.getLong("id") + " " + b.getString("kind"));
 }

 @Override public synchronized Bundle status() {
  Bundle b = new Bundle();
  b.putBoolean("listening", error.isEmpty());
  b.putString("error", error);
  b.putInt("changes", changes);
  b.putInt("pending", pending.size());
  b.putLong("lastChange", lastChange);
  b.putInt("pid", Process.myPid());
  return b;
 }

 @Override public synchronized List<Bundle> pending() { return new ArrayList<>(pending); }

 @Override public synchronized ParcelFileDescriptor openImage(long id) {
  byte[] bytes = images.get(id);
  if (bytes == null) return null;
  try {
   ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
   new Thread(() -> {
    try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) { out.write(bytes); }
    catch (IOException e) { Log.e(TAG, "image pipe failed", e); }
   }).start();
   return pipe[0];
  } catch (IOException e) {
   return null;
  }
 }

 @Override public synchronized void acknowledge(long upToId) {
  pending.removeIf(b -> b.getLong("id") <= upToId);
  images.keySet().removeIf(id -> id <= upToId);
 }

 @Override public synchronized void setText(String text) {
  writeClip(ClipData.newPlainText("Clipboard", text));
 }
 @Override public synchronized void setImage(String uri,String mime) {
  Uri value=Uri.parse(uri);
  if(!"content".equals(value.getScheme())||!"com.rohitvarma.clipboard.files".equals(value.getAuthority())||mime==null||!mime.startsWith("image/")||mime.length()>100)
   throw new IllegalArgumentException("Invalid clipboard image");
  writeClip(new ClipData("Clipboard image",new String[]{mime},new ClipData.Item(value)));
 }
 @Override public synchronized void setVideo(String uri,String mime) {
  Uri value=Uri.parse(uri);
  if(!"content".equals(value.getScheme())||!"com.rohitvarma.clipboard.videos".equals(value.getAuthority())||!"video/mp4".equals(mime))
   throw new IllegalArgumentException("Invalid clipboard recording");
  writeClip(new ClipData("Screen recording",new String[]{mime},new ClipData.Item(value)));
 }
 private void writeClip(ClipData clip) {
  long identity = Binder.clearCallingIdentity();
  try {
   String marker = UUID.randomUUID().toString();
   PersistableBundle extras = new PersistableBundle(); extras.putString(WRITE_MARKER, marker);
   extras.putBoolean(SUPPRESS_OVERLAY, true);
   clip.getDescription().setExtras(extras);
   if (ownWrites.size() > 64) ownWrites.clear();
   ownWrites.add(marker);
   // Suppress only our tagged write. User actions are emitted explicitly by the app, while remote
   // writes never echo. Another copy of the same text has a new timestamp and is still captured.
   invoke("setPrimaryClip", clip);
  } catch (Throwable e) {
   Log.e(TAG, "setText failed", e);
   throw new IllegalStateException("Could not write clipboard", e);
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 /** Shell may inject input, so a tap on the edge handle can still reach the app beneath it. */
 @Override public void tap(float x, float y) {
  long identity = Binder.clearCallingIdentity();
  try {
   long down = SystemClock.uptimeMillis();
   inject(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0));
   SystemClock.sleep(24);
   inject(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0));
  } catch (Throwable e) {
   Log.e(TAG, "tap failed", e);
   throw new IllegalStateException("Could not replay tap", e);
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 /** Shell may inject keys too: a Paste key for the text box that has focus, for the apps that
  *  don't offer paste to accessibility services. */
 @Override public void paste() {
  long identity = Binder.clearCallingIdentity();
  try {
   long down = SystemClock.uptimeMillis();
   inject(new KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0, 0,
    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
   inject(new KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0, 0,
    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD));
  } catch (Throwable e) {
   Log.e(TAG, "paste failed", e);
   throw new IllegalStateException("Could not press Paste", e);
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 private void inject(InputEvent event) throws Exception {
  try {
   if (event instanceof MotionEvent motion) {
    motion.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    HiddenApiBypass.invoke(MotionEvent.class, motion, "setDisplayId", 0);
   }
   if (input == null) {
    IBinder binder = (IBinder) HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"), null, "getService", "input");
    input = HiddenApiBypass.invoke(Class.forName("android.hardware.input.IInputManager$Stub"), null, "asInterface", binder);
   }
   for (Executable e : HiddenApiBypass.getDeclaredMethods(input.getClass())) {
    if (e instanceof Method m && m.getName().equals("injectInputEvent") && m.getParameterCount() == 2) {
     m.setAccessible(true);
     m.invoke(input, event, 0); // INJECT_INPUT_EVENT_MODE_ASYNC
     return;
    }
   }
   throw new NoSuchMethodException("injectInputEvent");
  } finally {
   if (event instanceof MotionEvent motion) motion.recycle();
  }
 }

 /** Shell may read the frame buffer. Android 17 names the capture classes ScreenCaptureInternal;
  *  Android 14 to 16 call them ScreenCapture, with the same builder, listener and buffer. */
 @Override public int[] sampleColors(int[] areas) {
  long identity = Binder.clearCallingIdentity();
  try {
   Class<?> capture;
   try { capture = Class.forName("android.window.ScreenCaptureInternal"); }
   catch (ClassNotFoundException older) { capture = Class.forName("android.window.ScreenCapture"); }
   if (captureDisplay == null) {
    IBinder binder = (IBinder) HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"), null, "getService", "window");
    windowManager = HiddenApiBypass.invoke(Class.forName("android.view.IWindowManager$Stub"), null, "asInterface", binder);
    for (Method m : windowManager.getClass().getMethods())
     if (m.getName().equals("captureDisplay") && m.getParameterCount() == 3) captureDisplay = m;
    if (captureDisplay == null) throw new NoSuchMethodException("captureDisplay");
   }
   if (areas.length == 0 || areas.length % 4 != 0) throw new IllegalArgumentException("Areas come in fours");
   Rect crop = new Rect(areas[0], areas[1], areas[2], areas[3]);
   for (int i = 4; i < areas.length; i += 4) crop.union(areas[i], areas[i + 1], areas[i + 2], areas[i + 3]);
   // About 96 pixels on the long side: enough for a strip beside the handle, nearly free to compose.
   float scale = Math.min(1f, 96f / Math.max(1, Math.max(crop.width(), crop.height())));
   Class<?> builderType = Class.forName(capture.getName() + "$CaptureArgs$Builder");
   Object builder = builderType.getConstructor().newInstance();
   builderType.getMethod("setSourceCrop", Rect.class).invoke(builder, crop);
   builderType.getMethod("setFrameScale", float.class).invoke(builder, scale);
   Object args = builderType.getMethod("build").invoke(builder);
   Object listener = capture.getMethod("createSyncCaptureListener").invoke(null);
   captureDisplay.invoke(windowManager, 0, args, listener);
   Object shot = listener.getClass().getMethod("getBuffer").invoke(listener);
   if (shot == null) throw new IllegalStateException("No frame");
   Bitmap hardware = (Bitmap) shot.getClass().getMethod("asBitmap").invoke(shot);
   Bitmap pixels = hardware.copy(Bitmap.Config.ARGB_8888, false);
   hardware.recycle();
   ((HardwareBuffer) shot.getClass().getMethod("getHardwareBuffer").invoke(shot)).close();
   int w = pixels.getWidth(), h = pixels.getHeight();
   int[] colors = new int[areas.length / 2];
   for (int i = 0; i < areas.length / 4; i++) {
    int x0 = clampPixel((areas[i * 4] - crop.left) * scale, w), y0 = clampPixel((areas[i * 4 + 1] - crop.top) * scale, h);
    int x1 = Math.max(x0 + 1, clampPixel((areas[i * 4 + 2] - crop.left) * scale, w + 1));
    int y1 = Math.max(y0 + 1, clampPixel((areas[i * 4 + 3] - crop.top) * scale, h + 1));
    int[] part = new int[(x1 - x0) * (y1 - y0)];
    pixels.getPixels(part, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0);
    System.arraycopy(ScreenTint.colors(part), 0, colors, i * 2, 2);
   }
   pixels.recycle();
   return colors;
  } catch (Throwable e) {
   throw new IllegalStateException("Could not sample the screen: " + root(e));
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 /** Shell may read the task list. Home and Recents have no app colour of their own, so they report
  *  none and the handle follows the screen there. */
 @Override public String focusedApp() {
  Object task = focusedTask();
  if (task == null) return null;
  try {
   int type = task.getClass().getField("topActivityType").getInt(task);
   if (type == 2 || type == 3) return null; // ACTIVITY_TYPE_HOME, ACTIVITY_TYPE_RECENTS
   ComponentName top = (ComponentName) task.getClass().getField("topActivity").get(task);
   return top == null ? null : top.getPackageName();
  } catch (ReflectiveOperationException e) {
   throw new IllegalStateException("Could not read the focused app: " + root(e));
  }
 }

 @Override public boolean onHome() {
  Object task = focusedTask();
  if (task == null) return false;
  try { return task.getClass().getField("topActivityType").getInt(task) == 2; } // ACTIVITY_TYPE_HOME
  catch (ReflectiveOperationException e) { throw new IllegalStateException("Could not read the focused task: " + root(e)); }
 }

 private Object focusedTask() {
  long identity = Binder.clearCallingIdentity();
  try {
   if (taskManager == null) {
    IBinder binder = (IBinder) HiddenApiBypass.invoke(Class.forName("android.os.ServiceManager"), null, "getService", "activity_task");
    taskManager = HiddenApiBypass.invoke(Class.forName("android.app.IActivityTaskManager$Stub"), null, "asInterface", binder);
   }
   return taskManager.getClass().getMethod("getFocusedRootTaskInfo").invoke(taskManager);
  } catch (Throwable e) {
   throw new IllegalStateException("Could not read the focused app: " + root(e));
  } finally {
   Binder.restoreCallingIdentity(identity);
  }
 }

 private static int clampPixel(float value, int limit) { return Math.max(0, Math.min(limit - 1, Math.round(value))); }

 @Override public void destroy() { System.exit(0); }

 private static String root(Throwable e) {
  while (e.getCause() != null) e = e.getCause();
  return e.getClass().getSimpleName() + ": " + e.getMessage();
 }
}
