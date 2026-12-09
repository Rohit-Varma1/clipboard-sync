package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Recordings in the real history store, in an isolated directory: received copies leave after three days
 *  unless pinned, the original never does, and each one that leaves is reported once so its file can go. */
final class VideoStoreChecks {
 private static int checks;
 private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); checks++; }
 private static JSONObject video(String blob, boolean received) throws Exception {
  return new JSONObject().put("blob", blob).put("name", "Screen_recording_20261125_175910.mp4").put("size", 10).put("received", received).put("uri", "content://media/external/video/media/1");
 }
 static int run(Context target) throws Exception {
  checks = 0;
  File root = new File(target.getCacheDir(), "video-store-test-" + System.nanoTime()); root.mkdirs();
  ContextWrapper context = new ContextWrapper(target) { @Override public File getFilesDir() { return root; } };
  ClipStore store = new ClipStore(context);
  List<String> gone = new ArrayList<>();
  store.onVideoRemoved(v -> gone.add(v.optString("blob")));
  long original = store.addVideo(video("a", false), "clip-a", null);
  long received = store.addVideo(video("b", true), "clip-b", "Pixel");
  long kept = store.addVideo(video("c", true), "clip-c", "Pixel");
  check(store.addVideo(video("b", true), "clip-b", "Pixel") == received, "The same recording is saved once");
  store.setPinned(kept, true);
  long old = System.currentTimeMillis() - ClipStore.KEEP_RECEIVED_VIDEO_MILLIS - 1;
  store.find(original).time = old; store.find(received).time = old; store.find(kept).time = old;
  check(store.expire() == 1, "Only the unpinned received copy leaves after three days");
  check(store.find(received) == null && store.find(original) != null && store.find(kept) != null, "Original and pinned copy stay");
  check(gone.size() == 1 && gone.get(0).equals("b"), "The copy that left is reported for its file");
  check(store.updateVideo("a", new JSONObject().put("state", "sent").put("progress", 100), null), "Progress saved");
  check("sent".equals(new ClipStore(context).video("a").video.optString("state")), "Recording details survive a restart");
  check(!store.updateVideo("b", new JSONObject().put("state", "ready"), null), "A recording that left can't be updated");
  store.setPinned(kept, false);
  store.deleteWithUndo(kept);
  check(gone.size() == 1, "Nothing is removed during the Undo window");
  store.undoDeletion();
  check(store.find(kept) != null && store.size() == 2, "Undo brings the recording back, distinct from the other");
  store.deleteWithUndo(kept); store.finishDeletion();
  check(gone.size() == 2 && gone.get(1).equals("c"), "Deleting a recording reports it once Undo is over");
  return checks;
 }
}
