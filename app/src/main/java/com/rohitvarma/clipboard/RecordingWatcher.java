package com.rohitvarma.clipboard;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Notices each screen recording that Gesture Control's Quick Controls finishes, and hands it over once
 *  the file is whole. Only its own recordings count: Movies/Screen_recording_yyyyMMdd_HHmmss.mp4 written by the
 *  shell (Pixel and Fold, where Gesture Control records through it) or by Gesture Control itself (Oppo).
 *  Camera videos, downloads, chat videos and the phone's own recorder are never touched. */
final class RecordingWatcher {
 /** {@code recorded} returns once the recording is safely queued (true), or false to be offered again later. */
 interface Sink { boolean wanted(); boolean recorded(Uri uri, String name, long size, long duration, int width, int height); }

 private static final String TAG = "ClipboardRecordings";
 static final Pattern NAME = Pattern.compile("Screen_recording_\\d{8}_\\d{6}\\.mp4");
 static final String[] OWNERS = {"com.android.shell", "com.rohitvarma.gesturecontrol"};
 private static final long CHECK_MILLIS = 2_000, GIVE_UP_MILLIS = 6 * 3_600_000L;
 private final Uri VIDEOS = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

 /** Whether a gallery row is one of Gesture Control's recordings. */
 static boolean ours(String name, String path, String owner) {
  if (name == null || !NAME.matcher(name).matches() || !"Movies/".equals(path)) return false;
  for (String o : OWNERS) if (o.equals(owner)) return true;
  return false;
 }

 private static final class Waiting { long since, size = -1, retryAt; int failures; }

 private final Context context;
 private final ContentResolver resolver;
 private final Sink sink;
 private final SharedPreferences prefs;
 private final HandlerThread thread = new HandlerThread("clipboard-recordings");
 private final Handler work;
 private final Map<Long, Waiting> waiting = new HashMap<>();
 private boolean watching;
 private final Runnable scan = this::scan;
 private final ContentObserver observer;

 RecordingWatcher(Context context, Sink sink) {
  this.context = context.getApplicationContext(); this.sink = sink;
  resolver = this.context.getContentResolver();
  prefs = this.context.getSharedPreferences("recordings", Context.MODE_PRIVATE);
  thread.start(); work = new Handler(thread.getLooper());
  observer = new ContentObserver(work) {
   @Override public void onChange(boolean self) { work.removeCallbacks(scan); work.postDelayed(scan, 500); }
  };
 }

 static boolean allowed(Context context) {
  return context.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
 }
 /** Android 13 split video access out; before it, reading other apps' media takes storage access. */
 static String permission() {
  return android.os.Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_EXTERNAL_STORAGE;
 }

 /** Starts or stops watching to match the permission; safe to call again at any time. */
 void sync() {
  work.post(() -> {
   boolean want = allowed(context);
   if (want == watching) { if (want) scan(); return; }
   watching = want;
   if (want) {
    try { resolver.registerContentObserver(VIDEOS, true, observer); } catch (RuntimeException e) { watching = false; Log.w(TAG, "can't watch recordings", e); return; }
    arm();
    scan();
   } else { resolver.unregisterContentObserver(observer); waiting.clear(); }
   Log.i(TAG, "watching=" + watching);
  });
 }

 void stop() { work.post(() -> { if (watching) resolver.unregisterContentObserver(observer); watching = false; work.removeCallbacksAndMessages(null); thread.quitSafely(); }); }

 /** On the first start, notes the newest video already here, so nothing recorded before is ever sent.
  *  Until that worked, nothing is sent at all. (A sort order with LIMIT is refused by the gallery on new
  *  Android, which once made every recording of the last hours look new.) */
 private boolean arm() {
  if (prefs.contains("floor")) {
   // Builds from before armedAt existed: count from now, never from before.
   if (!prefs.contains("armedAt")) prefs.edit().putLong("armedAt", System.currentTimeMillis() / 1000).apply();
   return true;
  }
  try (Cursor c = resolver.query(VIDEOS, new String[]{MediaStore.Video.Media._ID}, null, null, null)) {
   if (c == null) return false;
   long newest = 0;
   while (c.moveToNext()) newest = Math.max(newest, c.getLong(0));
   prefs.edit().putLong("floor", newest).putLong("armedAt", System.currentTimeMillis() / 1000).apply();
   Log.i(TAG, "armed after id=" + newest);
   return true;
  } catch (RuntimeException e) { Log.w(TAG, "couldn't read the newest video; sending nothing yet", e); return false; }
 }
 /** A recording counts only if its file was written after Clipboard began watching (a minute's grace for a
  *  recording already running then). So nothing from before ever goes, and one finished while Clipboard was
  *  asleep or suspended still goes when it wakes. */
 static boolean counts(long armedAtSeconds, long writtenSeconds) { return writtenSeconds >= armedAtSeconds - 60; }

 private void scan() {
  if (!watching || !arm()) return;
  long floor = prefs.getLong("floor", 0), low = floor;
  for (long id : waiting.keySet()) low = Math.min(low, id - 1); // a longer recording still open below a finished one
  String[] columns = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH,
   MediaStore.Video.Media.OWNER_PACKAGE_NAME, MediaStore.Video.Media.IS_PENDING, MediaStore.Video.Media.DATE_ADDED,
   MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT,
   MediaStore.Video.Media.DATE_MODIFIED};
  long now = System.currentTimeMillis();
  boolean more = false;
  try (Cursor c = resolver.query(VIDEOS, columns, MediaStore.Video.Media._ID + ">?", new String[]{String.valueOf(low)}, MediaStore.Video.Media._ID)) {
   while (c != null && c.moveToNext()) {
    long id = c.getLong(0);
    if (id <= floor && !waiting.containsKey(id)) continue;
    if (!ours(c.getString(1), c.getString(2), c.getString(3))) continue;
    if (!waiting.containsKey(id) && !counts(prefs.getLong("armedAt", now / 1000), Math.max(Math.max(c.getLong(5), c.getLong(10)), written(id)))) { advance(id); Log.i(TAG, "skipped video from before watching, id=" + id); continue; }
    Waiting w = waiting.get(id);
    if (w == null) { w = new Waiting(); w.since = now; waiting.put(id, w); Log.i(TAG, "new recording id=" + id); }
    if (c.getInt(4) != 0 || !finished(id, w)) {
     if (now - w.since > GIVE_UP_MILLIS) { waiting.remove(id); advance(id); Log.w(TAG, "gave up waiting for id=" + id); }
     else more = true;
     continue;
    }
    Uri uri = ContentUris.withAppendedId(VIDEOS, id);
    long size = w.size;
    if (!sink.wanted()) { waiting.remove(id); advance(id); Log.i(TAG, "recording id=" + id + " finished; sending is off"); continue; }
    if (now < w.retryAt) { more = true; continue; }
    Log.i(TAG, "recording id=" + id + " finished, " + size + " bytes");
    // The marker moves on only once the recording is saved in the send queue, so a restart can't lose it.
    if (sink.recorded(uri, c.getString(1), size, c.getLong(7), c.getInt(8), c.getInt(9))) { waiting.remove(id); advance(id); }
    else {
     // Never given up on (that would lose it); tried again later, less often each time.
     w.failures++; w.retryAt = now + Math.min(600_000L, 15_000L << Math.min(w.failures, 6)); more = true;
     Log.w(TAG, "recording id=" + id + " not queued yet; trying again later");
    }
   }
  } catch (RuntimeException e) { Log.w(TAG, "recording scan failed", e); more = true; }
  // Shell writes land without a gallery update until the file closes, so look again while one is open.
  if (more) { work.removeCallbacks(scan); work.postDelayed(scan, CHECK_MILLIS); }
 }

 /** Whole once its boxes add up and its size held still since the last look. */
 private boolean finished(long id, Waiting w) {
  Uri uri = ContentUris.withAppendedId(VIDEOS, id);
  try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "r"); FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
   FileChannel channel = in.getChannel();
   long size = channel.size();
   boolean steady = size > 0 && size == w.size;
   w.size = size;
   return steady && Mp4.complete(new Mp4.Source() {
    public long length() { return size; }
    public int read(long at, byte[] into, int count) throws IOException { return channel.read(ByteBuffer.wrap(into, 0, count), at); }
   });
  } catch (IOException | RuntimeException e) { return false; }
 }

 /** When the file itself was last written, in seconds; the gallery's own date can lag during a long recording. */
 private long written(long id) {
  try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(ContentUris.withAppendedId(VIDEOS, id), "r")) {
   return pfd == null ? 0 : android.system.Os.fstat(pfd.getFileDescriptor()).st_mtime;
  } catch (Exception e) { return 0; }
 }

 private void advance(long id) { if (id > prefs.getLong("floor", 0)) prefs.edit().putLong("floor", id).apply(); }
}
