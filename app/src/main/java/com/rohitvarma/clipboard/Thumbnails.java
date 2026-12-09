package com.rohitvarma.clipboard;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.LruCache;
import java.io.File;
import java.util.*;

/** Image thumbnails decoded off the main thread and kept, so the panel opens without decoding.
 *  Decoding every saved image each time the panel opened used to freeze the opening for ~250 ms. */
final class Thumbnails {
 interface Target { void loaded(Bitmap bitmap); }

 static final int MAX_SIDE = 640, BUDGET = 16 << 20;
 private final HandlerThread thread = new HandlerThread("clip-thumbs");
 private final Handler worker, main = new Handler(Looper.getMainLooper());
 private final LruCache<String, Bitmap> cache = new LruCache<>(BUDGET) {
  @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
 };
 // Main thread only: requests waiting on a decode already queued for the same file.
 private final Map<String, List<Target>> waiting = new HashMap<>();

 Thumbnails() {
  thread.start();
  worker = new Handler(thread.getLooper());
 }

 /** Delivers at once when the thumbnail is kept, otherwise on the main thread once decoded. */
 void load(File file, Target target) {
  Bitmap kept = cache.get(file.getName());
  if (kept != null) { target.loaded(kept); return; }
  List<Target> targets = waiting.get(file.getName());
  if (targets != null) { targets.add(target); return; }
  targets = new ArrayList<>();
  targets.add(target);
  waiting.put(file.getName(), targets);
  worker.post(() -> {
   Bitmap bitmap = decodeKept(file);
   main.post(() -> {
    List<Target> done = waiting.remove(file.getName());
    if (done != null && bitmap != null) for (Target t : done) t.loaded(bitmap);
   });
  });
 }

 /** Decodes ahead of time, newest first, so even the first opening finds its images ready. */
 void warm(List<File> files) {
  List<File> copy = new ArrayList<>(files);
  worker.post(() -> {
   long bytes = 0;
   for (File file : copy) {
    Bitmap bitmap = decodeKept(file);
    if (bitmap != null && (bytes += bitmap.getAllocationByteCount()) >= BUDGET) break;
   }
  });
 }

 void clear() { cache.evictAll(); }

 void stop() { thread.quitSafely(); }

 private Bitmap decodeKept(File file) {
  Bitmap kept = cache.get(file.getName());
  if (kept != null) return kept;
  Bitmap bitmap;
  try { bitmap = decode(file, MAX_SIDE); } catch (OutOfMemoryError e) { cache.evictAll(); return null; }
  if (bitmap != null) cache.put(file.getName(), bitmap);
  return bitmap;
 }

 /** Width and height from the file header alone, or null when it isn't a readable image. */
 static int[] bounds(File file) {
  BitmapFactory.Options size = new BitmapFactory.Options();
  size.inJustDecodeBounds = true;
  BitmapFactory.decodeFile(file.getPath(), size);
  return size.outWidth < 1 || size.outHeight < 1 ? null : new int[]{size.outWidth, size.outHeight};
 }

 /** Bytes a {@link #MAX_SIDE} thumbnail of this size will take, for the panel's memory budget. */
 static long estimate(int[] bounds) {
  int sample = sampleFor(bounds, MAX_SIDE);
  return 4L * (bounds[0] / sample) * (bounds[1] / sample);
 }

 static Bitmap decode(File file, int maxSide) {
  int[] bounds = bounds(file);
  if (bounds == null) return null;
  BitmapFactory.Options decode = new BitmapFactory.Options();
  decode.inSampleSize = sampleFor(bounds, maxSide);
  return BitmapFactory.decodeFile(file.getPath(), decode);
 }

 private static int sampleFor(int[] bounds, int maxSide) {
  int sample = 1;
  while (Math.max(bounds[0], bounds[1]) / sample > maxSide) sample *= 2;
  return sample;
 }
}
