package com.rohitvarma.clipboard;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class SyncVideoTest {
 private static final String GROUP = "11111111-2222-3333-4444-555555555555", BLOB = "66666666-7777-8888-9999-000000000000";

 private static JSONObject video(long size) throws Exception {
  return new JSONObject().put("blob", BLOB).put("name", "Screen_recording_20261125_175910.mp4").put("mime", "video/mp4").put("size", size)
   .put("sha256", "a".repeat(64)).put("parts", SyncCrypto.videoParts(size)).put("duration", 17352).put("width", 1080).put("height", 2410);
 }

 @Test public void partsRoundTripAndAreBoundToTheirPlace() throws Exception {
  byte[] key = SyncCrypto.random(32), plain = "eight megabytes, give or take".getBytes(StandardCharsets.UTF_8);
  byte[] sealed = SyncCrypto.sealPart(key, GROUP, BLOB, 2, 5, plain, plain.length);
  assertEquals(plain.length + 28, sealed.length);
  assertArrayEquals(plain, SyncCrypto.openPart(key, GROUP, BLOB, 2, 5, sealed, sealed.length));
  assertThrows(Exception.class, () -> SyncCrypto.openPart(key, GROUP, BLOB, 1, 5, sealed, sealed.length));
  assertThrows(Exception.class, () -> SyncCrypto.openPart(key, GROUP, BLOB, 2, 6, sealed, sealed.length));
  assertThrows(Exception.class, () -> SyncCrypto.openPart(key, GROUP, UUID.randomUUID().toString(), 2, 5, sealed, sealed.length));
  assertThrows(Exception.class, () -> SyncCrypto.openPart(SyncCrypto.random(32), GROUP, BLOB, 2, 5, sealed, sealed.length));
  byte[] changed = sealed.clone(); changed[20] ^= 1;
  assertThrows(Exception.class, () -> SyncCrypto.openPart(key, GROUP, BLOB, 2, 5, changed, changed.length));
 }

 /** The same bytes Node's AES-GCM makes, so the Mac and the relay tests share one vector. */
 @Test public void partMatchesTheSharedVector() throws Exception {
  byte[] key = new byte[32]; Arrays.fill(key, (byte) 7);
  byte[] sealed = SyncCrypto.decode("CQkJCQkJCQkJCQkJVeDn-8yUqA_HQrtZlJ6DsLrVQxGofVQiv8qV8sdL_iFQDGdH5jM");
  assertEquals("recording part one ✓", new String(SyncCrypto.openPart(key, GROUP, BLOB, 1, 3, sealed, sealed.length), StandardCharsets.UTF_8));
 }

 @Test public void recordingEnvelopeOpensAndOnlyAsACopy() throws Exception {
  byte[] key = SyncCrypto.random(32);
  JSONObject header = new JSONObject().put("v", 3).put("group", GROUP).put("id", UUID.randomUUID()).put("clip", UUID.randomUUID())
   .put("origin", UUID.randomUUID()).put("kind", "copy").put("clock", 4).put("blob", BLOB);
  JSONObject payload = new JSONObject().put("text", "").put("name", "Pixel").put("video", video(20_000_000));
  JSONObject sealed = SyncCrypto.seal(key, header, payload);
  assertEquals(3, SyncCrypto.open(key, sealed).getJSONObject("video").getInt("parts"));
  JSONObject moved = new JSONObject(sealed.toString()).put("blob", UUID.randomUUID().toString());
  assertThrows(Exception.class, () -> SyncCrypto.open(key, moved));
  assertThrows(Exception.class, () -> SyncCrypto.seal(key, new JSONObject(header.toString()).put("kind", "pin"), payload));
  JSONObject plain = new JSONObject(header.toString()).put("v", 1); plain.remove("blob");
  assertThrows("a recording never rides in a text envelope", Exception.class, () -> SyncCrypto.seal(key, plain, payload));
 }

 @Test public void recordingDetailsAreBounded() throws Exception {
  SyncCrypto.validateVideo(video(1));
  SyncCrypto.validateVideo(video(127_476_781));
  assertThrows(Exception.class, () -> SyncCrypto.validateVideo(video(10).put("parts", 2)));
  assertThrows(Exception.class, () -> SyncCrypto.validateVideo(video(10).put("name", "../../evil.mp4")));
  assertThrows(Exception.class, () -> SyncCrypto.validateVideo(video(10).put("mime", "video/webm")));
  assertThrows(Exception.class, () -> SyncCrypto.validateVideo(video((long) SyncCrypto.VIDEO_PART * 257)));
 }

 @Test public void onlyGestureControlsRecordingsCount() {
  assertTrue(RecordingWatcher.ours("Screen_recording_20261125_175910.mp4", "Movies/", "com.android.shell"));
  assertTrue(RecordingWatcher.ours("Screen_recording_20261125_122917.mp4", "Movies/", "com.rohitvarma.gesturecontrol"));
  assertFalse("the phone's own recorder", RecordingWatcher.ours("Screen_recording_20261125_175910.mp4", "Movies/", "com.android.systemui"));
  assertFalse("a chat video", RecordingWatcher.ours("VID-20261124-WA0001.mp4", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/", "com.whatsapp"));
  assertFalse("a camera video", RecordingWatcher.ours("PXL_20261125_101010.mp4", "DCIM/Camera/", "com.google.android.GoogleCamera"));
  assertFalse("a received copy", RecordingWatcher.ours("Screen_recording_20261125_175910.mp4", "Movies/Clipboard/", "com.rohitvarma.clipboard"));
  assertFalse(RecordingWatcher.ours("screen-20261003-115008-1791042528280.mp4", "Movies/", "com.android.shell"));
 }

 @Test public void onlyRecordingsWrittenSinceClipboardStartedWatchingCount() {
  long armed = 1_795_650_000L;
  assertTrue("finished an hour after watching began", RecordingWatcher.counts(armed, armed + 3600));
  assertTrue("finished while Clipboard was suspended, found two days later", RecordingWatcher.counts(armed, armed + 2 * 86400));
  assertTrue("already running when watching began", RecordingWatcher.counts(armed, armed - 30));
  assertFalse("recorded earlier the same day", RecordingWatcher.counts(armed, armed - 2 * 3600));
  assertFalse("restored or moved in with an old date", RecordingWatcher.counts(armed, armed - 30L * 86400));
 }

 private static byte[] box(String type, int size) {
  byte[] b = new byte[size];
  b[0] = (byte) (size >>> 24); b[1] = (byte) (size >>> 16); b[2] = (byte) (size >>> 8); b[3] = (byte) size;
  System.arraycopy(type.getBytes(StandardCharsets.US_ASCII), 0, b, 4, 4);
  return b;
 }
 private static Mp4.Source source(byte[] file) {
  return new Mp4.Source() {
   public long length() { return file.length; }
   public int read(long at, byte[] into, int count) { int n = (int) Math.min(count, file.length - at); System.arraycopy(file, (int) at, into, 0, n); return n; }
  };
 }
 private static byte[] join(byte[]... parts) { ByteArrayOutputStream out = new ByteArrayOutputStream(); for (byte[] p : parts) out.write(p, 0, p.length); return out.toByteArray(); }

 @Test public void anMp4IsWholeOnlyOnceItsIndexIsWritten() throws Exception {
  byte[] finished = join(box("ftyp", 24), box("mdat", 4000), box("moov", 900));
  assertTrue(Mp4.complete(source(finished)));
  assertFalse("still recording: no index yet", Mp4.complete(source(join(box("ftyp", 24), box("mdat", 4000)))));
  byte[] open = join(box("ftyp", 24), box("mdat", 8)); open[24] = 0; open[25] = 0; open[26] = 0; open[27] = 0;
  assertFalse("media box running to the end", Mp4.complete(source(join(open, new byte[3000]))));
  assertFalse("cut short", Mp4.complete(source(Arrays.copyOf(finished, finished.length - 10))));
  assertFalse("not an mp4", Mp4.complete(source(join(box("free", 24), box("mdat", 40), box("moov", 40)))));
  byte[] large = join(box("ftyp", 24), new byte[16], box("moov", 60));
  large[24] = 0; large[25] = 0; large[26] = 0; large[27] = 1; System.arraycopy("mdat".getBytes(StandardCharsets.US_ASCII), 0, large, 28, 4); large[39] = 16;
  assertTrue("64-bit media box", Mp4.complete(source(large)));
 }

 @Test public void cardLineSaysWhatIsHappening() throws Exception {
  ClipStore.Item it = new ClipStore.Item(); it.kind = "video";
  it.video = video(54_000_000).put("state", "ready").put("received", true).put("uri", "content://media/1");
  assertEquals("0:17 · 51 MB", VideoClips.line(it)); assertTrue(VideoClips.ready(it));
  it.video.put("state", "receiving").put("progress", 40); assertEquals("Receiving · 40%", VideoClips.line(it)); assertFalse(VideoClips.ready(it));
  it.video.put("state", "expired"); assertFalse(VideoClips.ready(it));
  it.video.put("received", false).put("state", "toolarge"); assertTrue(VideoClips.line(it).endsWith("too large to sync (over 2 GB)"));
  it.video.put("received", false).put("state", "held"); assertTrue(VideoClips.line(it).endsWith("not sent: sending is off"));
  it.video.put("received", false).put("state", "sending").put("progress", 25);
  assertTrue("the original can be pasted while it uploads", VideoClips.ready(it));
  assertEquals("1:01:01", VideoClips.duration(3_661_000));
 }
}
