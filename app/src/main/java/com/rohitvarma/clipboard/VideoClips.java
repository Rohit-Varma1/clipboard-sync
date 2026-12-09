package com.rohitvarma.clipboard;

import java.util.Locale;

/** How a screen recording reads on its card: whether it can be pasted yet, and the one line that says
 *  what it is or how far it got. */
final class VideoClips {
 private VideoClips() {}
 static boolean is(ClipStore.Item it) { return it != null && "video".equals(it.kind) && it.video != null; }
 /** True once there is a whole video on this phone to paste: the original here, or a checked copy. */
 static boolean ready(ClipStore.Item it) {
  if (!is(it) || !it.video.has("uri")) return false;
  return !it.video.optBoolean("received") || "ready".equals(it.video.optString("state"));
 }
 static String duration(long millis) {
  long seconds = Math.max(0, Math.round(millis / 1000.0));
  return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
   : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
 }
 static String size(long bytes) {
  return bytes >= 1024L * 1024 * 1024 ? String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
   : String.format(Locale.ROOT, "%.0f MB", Math.max(1, bytes / (1024.0 * 1024)));
 }
 /** "0:23 · 54 MB", or what is happening to it: "Receiving · 40%", "Sending · 40%", "Expired before it arrived". */
 static String line(ClipStore.Item it) {
  String state = it.video.optString("state"), basics = duration(it.video.optLong("duration")) + " · " + size(it.video.optLong("size"));
  int progress = it.video.optInt("progress");
  boolean received = it.video.optBoolean("received");
  switch (state) {
   case "receiving": return "Receiving · " + progress + "%";
   case "sending": return basics + " · sending " + progress + "%";
   case "held": return basics + " · not sent: sending is off";
   case "toolarge": return basics + " · too large to sync (over 2 GB)";
   case "expired": return "Expired before it reached this phone";
   case "failed": return received ? "Didn't arrive whole · ask for it again" : basics + " · couldn't be sent";
   default: return basics;
  }
 }
 static String waiting(ClipStore.Item it) {
  String state = it.video.optString("state");
  if ("expired".equals(state)) return "This recording expired before it reached this phone";
  if ("failed".equals(state)) return "This recording didn't arrive whole";
  return "Still arriving · " + it.video.optInt("progress") + "%";
 }
}
