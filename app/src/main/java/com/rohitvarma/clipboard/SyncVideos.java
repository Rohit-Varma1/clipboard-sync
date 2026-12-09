package com.rohitvarma.clipboard;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.AtomicFile;
import android.util.Log;
import android.util.Size;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.*;

/** Screen recordings to and from the other devices, beside the clipboard's own queue so a large video
 *  never holds up text or images. The recording phone sends its original once, in encrypted parts, through
 *  the relay; every other device saves its own copy in Movies/Clipboard, checks it whole and then says so,
 *  and the relay lets go of it when they all have. Copies received here leave after three days unless
 *  pinned. Transfers wait for Wi-Fi unless mobile data is allowed. */
final class SyncVideos {
 interface Engine {
  /** The paired identity, or null; and whether ordinary copies sync now (on, not pins-only). */
  JSONObject identity(); boolean usable();
  Request.Builder request(JSONObject config, String path) throws Exception;
  JSONObject seal(JSONObject config, String clip, JSONObject payload) throws Exception;
  void post(JSONObject config, JSONObject envelope) throws Exception;
  void changed(); void status(String text);
 }
 static final class RelayError extends IOException { final int code; RelayError(int code, String what) { super("Relay " + code + ": " + what); this.code = code; } }

 private static final String TAG = "ClipboardVideos";
 private static final MediaType BYTES = MediaType.get("application/octet-stream");
 private static final long RETRY_MIN = 30_000, RETRY_MAX = 600_000;
 private final Context context;
 private final ContentResolver resolver;
 private final ClipStore store;
 private final Engine engine;
 private final SharedPreferences prefs;
 private final AtomicFile queueFile;
 private final HandlerThread thread = new HandlerThread("clipboard-videos");
 private final Handler work;
 private final OkHttpClient http = new OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
  .writeTimeout(120, TimeUnit.SECONDS).callTimeout(5, TimeUnit.MINUTES).followRedirects(false).followSslRedirects(false).build();
 /** Guards out, in and every entry in them: the watcher and sync threads add, this thread works through them. */
 private final Object queue = new Object();
 private JSONArray out = new JSONArray(), in = new JSONArray();
 private long retryDelay = RETRY_MIN;
 private volatile boolean stopped, wifi;
 private final Runnable pump = this::pump;
 private byte[] buffer;
 private final ConnectivityManager.NetworkCallback wifiWatch = new ConnectivityManager.NetworkCallback() {
  private final Set<Network> up = new HashSet<>();
  @Override public void onAvailable(Network n) { synchronized (up) { up.add(n); wifi = true; } kick(); }
  @Override public void onLost(Network n) { synchronized (up) { up.remove(n); wifi = !up.isEmpty(); } }
 };

 SyncVideos(Context context, ClipStore store, Engine engine) {
  this.context = context.getApplicationContext(); this.store = store; this.engine = engine;
  resolver = this.context.getContentResolver();
  prefs = this.context.getSharedPreferences("sync-videos", Context.MODE_PRIVATE);
  queueFile = new AtomicFile(new File(this.context.getFilesDir(), "video-queue.json"));
  load();
  thread.start(); work = new Handler(thread.getLooper());
  NetworkRequest unmetered = new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
   .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
   .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
   .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build();
  try { this.context.getSystemService(ConnectivityManager.class).registerNetworkCallback(unmetered, wifiWatch); } catch (RuntimeException e) { Log.w(TAG, "can't watch Wi-Fi", e); }
  store.onVideoRemoved(this::removed);
  work.post(this::sweep);
  kick();
 }

 /** Whether this phone sends its own Quick Controls recordings to the other devices (on by default). */
 static boolean sending(Context context) { return context.getSharedPreferences("sync-videos", Context.MODE_PRIVATE).getBoolean("send", true); }
 static void sending(Context context, boolean on) { context.getSharedPreferences("sync-videos", Context.MODE_PRIVATE).edit().putBoolean("send", on).apply(); }
 /** Whether recordings may move over mobile data too (off by default: they wait for Wi-Fi). */
 static boolean mobileData(Context context) { return context.getSharedPreferences("sync-videos", Context.MODE_PRIVATE).getBoolean("mobileData", false); }
 void mobileData(boolean on) { prefs.edit().putBoolean("mobileData", on).apply(); kick(); }

 void kick() { if (!stopped) { work.removeCallbacks(pump); work.post(pump); } }
 void stop() {
  stopped = true;
  try { context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(wifiWatch); } catch (RuntimeException ignored) {}
  work.post(() -> { work.removeCallbacksAndMessages(null); http.dispatcher().cancelAll(); thread.quitSafely(); });
 }
 /** After a pairing reset nothing in flight belongs to the new group. Saved copies stay. */
 void reset() {
  work.post(() -> {
   synchronized (queue) {
    for (int i = 0; i < in.length(); i++) { String media = in.optJSONObject(i).optString("media", null); if (media != null) removeMedia(Uri.parse(media)); }
    out = new JSONArray(); in = new JSONArray();
    try { saveLocked(); } catch (IllegalStateException e) { /* empty in memory; the next save writes it */ }
   }
  });
 }
 /** A short line for the sync screen: what is moving or waiting now, or null. */
 String summary() {
  int sending, receiving;
  synchronized (queue) { sending = out.length(); receiving = in.length(); }
  if (sending + receiving == 0) return null;
  String what = (sending > 0 ? sending + (sending == 1 ? " recording to send" : " recordings to send") : "")
   + (sending > 0 && receiving > 0 ? " · " : "") + (receiving > 0 ? receiving + (receiving == 1 ? " recording to receive" : " recordings to receive") : "");
  return what + (!wifi && !mobileData(context) ? " · waiting for Wi-Fi" : "");
 }

 // ----- Queue -----

 private void load() {
  try (InputStream input = queueFile.openRead()) {
   JSONObject saved = new JSONObject(new String(readAll(input), StandardCharsets.UTF_8));
   out = saved.optJSONArray("out") == null ? new JSONArray() : saved.getJSONArray("out");
   in = saved.optJSONArray("in") == null ? new JSONArray() : saved.getJSONArray("in");
  } catch (FileNotFoundException none) { /* nothing queued yet */ }
  catch (Exception e) { Log.e(TAG, "recording queue unreadable; starting empty", e); }
 }
 private void save() {
  synchronized (queue) { saveLocked(); }
 }
 private void saveLocked() {
  FileOutputStream stream = null;
  try {
   stream = queueFile.startWrite();
   stream.write(new JSONObject().put("out", out).put("in", in).toString().getBytes(StandardCharsets.UTF_8));
   queueFile.finishWrite(stream);
  } catch (Exception e) {
   if (stream != null) queueFile.failWrite(stream);
   Log.e(TAG, "recording queue not saved", e);
   throw new IllegalStateException("Recording queue not saved", e); // callers keep the work for another try
  }
 }
 private static void drop(JSONArray list, String blob) {
  for (int i = list.length() - 1; i >= 0; i--) if (blob.equals(list.optJSONObject(i).optString("blob"))) list.remove(i);
 }
 private static byte[] readAll(InputStream input) throws IOException {
  ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] chunk = new byte[16384];
  for (int n; (n = input.read(chunk)) != -1; ) bytes.write(chunk, 0, n);
  return bytes.toByteArray();
 }

 /** Only what every device needs to know about a recording; where it lives here stays here. */
 static JSONObject shared(JSONObject video) throws JSONException {
  JSONObject copy = new JSONObject();
  for (String key : new String[]{"blob", "name", "mime", "size", "sha256", "parts", "duration", "width", "height"}) copy.put(key, video.get(key));
  return copy;
 }

 // ----- Sending -----

 /** A recording just finished on this phone (on the watcher's thread). Returns once it is saved in the send
  *  queue, so the watcher only then moves past it; false when it couldn't be (offered again later). */
 boolean recorded(Uri media, String name, long size, long duration, int width, int height) {
   try {
    if (!engine.usable() || !sending(context)) return true;
    synchronized (queue) {
     for (int i = 0; i < out.length(); i++) if (media.toString().equals(out.getJSONObject(i).optString("uri"))) return true;
    }
    for (ClipStore.Item it : store.snapshot()) {
     if (it.video == null || it.video.optBoolean("received") || !media.toString().equals(it.video.optString("uri"))) continue;
     // Its card was saved but the process stopped before its send job was: rebuild the job from the card.
     if ("sending".equals(it.video.optString("state"))) queueOut(it.video.optString("blob"), it.syncId, media, shared(it.video));
     return true;
    }
    String blob = UUID.randomUUID().toString();
    if (size > (long) SyncCrypto.VIDEO_PART * SyncCrypto.MAX_VIDEO_PARTS) {
     // Over the 2 GiB a recording can travel as: never read or retried, and its card says why.
     JSONObject big = new JSONObject().put("blob", blob).put("name", SyncCrypto.VIDEO_NAME.matcher(name).matches() ? name : "Screen_recording.mp4")
      .put("mime", "video/mp4").put("size", size).put("duration", Math.max(0, duration)).put("width", Math.max(0, width)).put("height", Math.max(0, height))
      .put("uri", media.toString()).put("received", false).put("state", "toolarge");
     VideoProvider.remember(context, blob, media, big.getString("name"), size);
     store.addVideo(big, UUID.randomUUID().toString(), null);
     store.updateVideo(blob, new JSONObject(), still(media, blob));
     engine.changed();
     Log.i(TAG, "recording too large to send: " + size + " bytes");
     return true;
    }
    long[] length = {0};
    String sha = sha256(media, length);
    if (length[0] < 1) return false;
    JSONObject video = new JSONObject().put("blob", blob).put("name", SyncCrypto.VIDEO_NAME.matcher(name).matches() ? name : "Screen_recording.mp4")
     .put("mime", "video/mp4").put("size", length[0]).put("sha256", sha).put("parts", SyncCrypto.videoParts(length[0]))
     .put("duration", Math.max(0, duration)).put("width", Math.max(0, width)).put("height", Math.max(0, height));
    try { SyncCrypto.validateVideo(video); }
    catch (IllegalArgumentException never) { Log.w(TAG, "recording can't be sent: " + never.getMessage()); return true; } // permanent: not retried
    JSONObject local = new JSONObject(video.toString()).put("uri", media.toString()).put("received", false).put("state", "sending").put("progress", 0);
    String clip = UUID.randomUUID().toString();
    VideoProvider.remember(context, blob, media, video.getString("name"), length[0]);
    store.addVideo(local, clip, null);
    store.updateVideo(blob, new JSONObject(), still(media, blob));
    queueOut(blob, clip, media, video);
    engine.changed();
    Log.i(TAG, "queued recording " + blob + " (" + length[0] + " bytes, " + video.getInt("parts") + " parts)");
    kick();
    return true;
   } catch (Exception e) { Log.e(TAG, "recording could not be queued", e); engine.status("A recording couldn't be prepared to send"); return false; }
 }

 /** Adds a send job and saves it; on a failed write it is taken back out, so a retry can't mistake it for saved. */
 private void queueOut(String blob, String clip, Uri media, JSONObject video) throws JSONException {
  synchronized (queue) {
   for (int i = 0; i < out.length(); i++) if (blob.equals(out.optJSONObject(i).optString("blob"))) return; // already queued
   JSONObject entry = new JSONObject().put("blob", blob).put("clip", clip).put("uri", media.toString()).put("video", video);
   out.put(entry);
   try { saveLocked(); } catch (IllegalStateException failed) { drop(out, blob); throw failed; }
  }
  kick();
 }

 private String sha256(Uri media, long[] length) throws Exception {
  MessageDigest digest = MessageDigest.getInstance("SHA-256");
  try (InputStream input = resolver.openInputStream(media)) {
   byte[] chunk = new byte[1 << 16];
   for (int n; (n = input.read(chunk)) != -1; ) { digest.update(chunk, 0, n); length[0] += n; }
  }
  return hex(digest.digest());
 }
 private static String hex(byte[] bytes) { StringBuilder b = new StringBuilder(); for (byte x : bytes) b.append(String.format(Locale.ROOT, "%02x", x & 255)); return b.toString(); }

 private boolean send(JSONObject config, JSONObject entry) throws Exception {
  JSONObject video = entry.getJSONObject("video");
  String blob = video.getString("blob"); int parts = video.getInt("parts"); long size = video.getLong("size");
  Set<Integer> uploaded = new HashSet<>();
  try (Response r = http.newCall(engine.request(config, "/v1/videos/" + blob).get().build()).execute()) {
   if (r.isSuccessful() && r.body() != null) { JSONArray done = new JSONObject(r.body().string()).getJSONArray("uploaded"); for (int i = 0; i < done.length(); i++) uploaded.add(done.getInt(i)); }
   else if (r.code() != 404) throw new RelayError(r.code(), "video_status");
  }
  if (uploaded.size() < parts) {
   byte[] key = SyncCrypto.decode(config.getString("key"));
   try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(Uri.parse(entry.getString("uri")), "r"); FileInputStream file = new FileInputStream(pfd.getFileDescriptor())) {
    FileChannel channel = file.getChannel();
    if (channel.size() != size) throw new FileNotFoundException("Recording changed after it was queued");
    if (buffer == null) buffer = new byte[SyncCrypto.VIDEO_PART];
    for (int i = 0; i < parts; i++) {
     if (uploaded.contains(i)) continue;
     if (stopped || !engine.usable() || !network() || !sending(context)) return false;
     long offset = (long) i * SyncCrypto.VIDEO_PART; int length = (int) Math.min(SyncCrypto.VIDEO_PART, size - offset);
     ByteBuffer target = ByteBuffer.wrap(buffer, 0, length);
     while (target.hasRemaining()) if (channel.read(target, offset + target.position()) < 0) throw new FileNotFoundException("Recording shorter than expected");
     byte[] sealed = SyncCrypto.sealPart(key, config.getString("group"), blob, i, parts, buffer, length);
     try (Response r = http.newCall(engine.request(config, "/v1/videos/" + blob + "/" + i + "?parts=" + parts).put(RequestBody.create(sealed, BYTES)).build()).execute()) {
      if (!r.isSuccessful()) throw new RelayError(r.code(), r.code() == 507 ? "video_storage_full" : "video_upload");
     }
     uploaded.add(i);
     progress(blob, "sending", uploaded.size() * 100 / parts);
    }
   }
  }
  if (!entry.has("envelope")) {
   JSONObject payload = new JSONObject().put("text", "").put("name", config.getString("name")).put("video", video);
   JSONObject sealed = engine.seal(config, entry.getString("clip"), payload);
   synchronized (queue) { entry.put("envelope", sealed); saveLocked(); }
  }
  // Switched off during the last part: the parts expire on the relay unannounced, so no device gets it.
  if (!sending(context)) return false;
  engine.post(config, entry.getJSONObject("envelope"));
  store.updateVideo(blob, new JSONObject().put("state", "sent").put("progress", 100), null);
  Log.i(TAG, "sent recording " + blob);
  engine.status("Recording sent to your devices");
  return true;
 }

 // ----- Receiving -----

 /** Another device announced a recording (on the sync thread). It is saved in the receive queue before this
  *  returns, so the sync cursor moves past it only once it can't be lost. Throws when it couldn't be saved. */
 void received(JSONObject envelope, JSONObject payload) throws Exception {
  JSONObject video = payload.getJSONObject("video");
  String blob = video.getString("blob");
  synchronized (queue) {
   for (int i = 0; i < in.length(); i++) if (blob.equals(in.getJSONObject(i).optString("blob"))) return;
   ClipStore.Item card = store.video(blob);
   // A card already here is done with, unless the process stopped before its download job was saved.
   if (card != null && !"receiving".equals(card.video.optString("state"))) return;
   if (card == null) {
    JSONObject local = new JSONObject(video.toString()).put("received", true).put("state", "receiving").put("progress", 0);
    store.addVideo(local, envelope.getString("clip"), payload.optString("name", "Another device"));
   }
   in.put(new JSONObject().put("blob", blob).put("video", video));
   try { saveLocked(); } catch (IllegalStateException failed) { drop(in, blob); throw failed; }
  }
  engine.changed();
  Log.i(TAG, "recording " + blob + " announced by " + payload.optString("name"));
  kick();
 }

 /** Downloads, checks and saves one recording. False when it must wait (network, sync paused). */
 private boolean fetch(JSONObject config, JSONObject entry) throws Exception {
  JSONObject video = entry.getJSONObject("video");
  String blob = video.getString("blob"), name = video.getString("name"); int parts = video.getInt("parts"); long size = video.getLong("size");
  if (entry.optBoolean("saved")) return confirm(config, blob);
  if (store.video(blob) == null) { confirm(config, blob); return true; } // deleted here before it arrived
  Uri media = entry.has("media") ? Uri.parse(entry.getString("media")) : null;
  if (media == null) {
   ContentValues values = new ContentValues();
   values.put(MediaStore.Video.Media.DISPLAY_NAME, name); values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
   values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Clipboard"); values.put(MediaStore.Video.Media.IS_PENDING, 1);
   media = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
   if (media == null) throw new IOException("The gallery gave no file");
   synchronized (queue) { entry.put("media", media.toString()); saveLocked(); }
  }
  byte[] key = SyncCrypto.decode(config.getString("key"));
  MessageDigest digest = MessageDigest.getInstance("SHA-256"); long written = 0;
  if (buffer == null) buffer = new byte[SyncCrypto.VIDEO_PART];
  byte[] sealed = new byte[SyncCrypto.VIDEO_PART + 28];
  try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(media, "wt"); FileOutputStream file = new FileOutputStream(pfd.getFileDescriptor())) {
   for (int i = 0; i < parts; i++) {
    if (stopped || !engine.usable() || !network()) return false;
    int length = 0;
    try (Response r = http.newCall(engine.request(config, "/v1/videos/" + blob + "/" + i).get().build()).execute()) {
     if (r.code() == 404) { gone(entry, media, blob, "expired"); return true; }
     if (!r.isSuccessful() || r.body() == null) throw new RelayError(r.code(), "video_download");
     try (InputStream body = r.body().byteStream()) {
      for (int n; (n = body.read(sealed, length, sealed.length - length)) > 0; ) length += n;
      if (body.read() != -1) { gone(entry, media, blob, "failed"); return true; }
     }
    }
    byte[] plain;
    try { plain = SyncCrypto.openPart(key, config.getString("group"), blob, i, parts, sealed, length); }
    catch (java.security.GeneralSecurityException | IllegalArgumentException bad) { gone(entry, media, blob, "failed"); return true; }
    file.write(plain); digest.update(plain); written += plain.length;
    progress(blob, "receiving", (i + 1) * 100 / parts);
   }
   file.getFD().sync();
  }
  if (written != size || !hex(digest.digest()).equals(video.getString("sha256"))) { gone(entry, media, blob, "failed"); return true; }
  ContentValues publish = new ContentValues(); publish.put(MediaStore.Video.Media.IS_PENDING, 0);
  resolver.update(media, publish, null, null);
  VideoProvider.remember(context, blob, media, name, size);
  if (!store.updateVideo(blob, new JSONObject().put("state", "ready").put("progress", 100).put("uri", media.toString()), still(media, blob))) {
   removeMedia(media); VideoProvider.forget(context, blob); // its card was deleted while it arrived
  }
  synchronized (queue) { entry.remove("media"); entry.put("saved", true); saveLocked(); }
  engine.changed();
  Log.i(TAG, "received recording " + blob + " (" + written + " bytes, checked)");
  engine.status("Recording received · " + name);
  return confirm(config, blob);
 }

 /** Tells the relay this device has the recording, so it can let go once every device does. */
 private boolean confirm(JSONObject config, String blob) throws Exception {
  try (Response r = http.newCall(engine.request(config, "/v1/videos/" + blob + "/received").post(RequestBody.create("{}", MediaType.get("application/json"))).build()).execute()) {
   if (!r.isSuccessful() && r.code() != 404) throw new RelayError(r.code(), "video_received");
  }
  return true;
 }

 /** The recording can't arrive (expired on the relay, or it didn't check out): say so on its card. */
 private void gone(JSONObject entry, Uri media, String blob, String state) throws Exception {
  removeMedia(media); synchronized (queue) { entry.remove("media"); saveLocked(); }
  store.updateVideo(blob, new JSONObject().put("state", state), null);
  Log.w(TAG, "recording " + blob + " " + state);
 }
 private void removeMedia(Uri media) { try { resolver.delete(media, null, null); } catch (RuntimeException e) { Log.w(TAG, "couldn't remove " + media, e); } }

 /** A recording left history: a copy received here goes with it, an original recorded here stays. */
 private void removed(JSONObject video) {
  String blob = video.optString("blob");
  work.post(() -> {
   synchronized (queue) {
    // A download cut short leaves an unfinished gallery file; it goes with the card.
    for (int i = 0; i < in.length(); i++) {
     JSONObject entry = in.optJSONObject(i);
     if (blob.equals(entry.optString("blob")) && entry.has("media")) removeMedia(Uri.parse(entry.optString("media")));
    }
    drop(out, blob); drop(in, blob);
    try { saveLocked(); } catch (IllegalStateException e) { /* dropped in memory; the next save writes it */ }
   }
   if (video.optBoolean("received") && video.has("uri")) removeMedia(Uri.parse(video.optString("uri")));
   VideoProvider.forget(context, blob);
  });
 }

 // ----- The loop -----

 private boolean network() {
  return wifi || mobileData(context);
 }

 private void pump() {
  if (stopped) return;
  work.removeCallbacks(pump);
  synchronized (queue) { if (out.length() + in.length() == 0) return; }
  JSONObject config = engine.identity();
  if (config == null || !engine.usable()) return; // kicked again when sync connects
  if (!network()) { Log.i(TAG, "recordings wait for Wi-Fi"); engine.changed(); return; }
  try {
   for (JSONObject entry; (entry = first(out)) != null; ) {
    if (!sending(context)) {
     // Sending was switched off after it was queued: it stays here, unsent, and its card says so.
     store.updateVideo(entry.getString("blob"), new JSONObject().put("state", "held"), null);
     Log.i(TAG, "recording " + entry.getString("blob") + " not sent: sending is off");
     synchronized (queue) { drop(out, entry.getString("blob")); saveLocked(); }
     engine.changed(); continue;
    }
    try { if (!send(config, entry)) { if (!sending(context)) { kick(); } return; } }
    catch (FileNotFoundException | SecurityException missing) {
     store.updateVideo(entry.getString("blob"), new JSONObject().put("state", "failed"), null);
     Log.w(TAG, "recording " + entry.getString("blob") + " is gone from this phone", missing);
    }
    synchronized (queue) { drop(out, entry.getString("blob")); saveLocked(); }
    engine.changed();
   }
   for (JSONObject entry; (entry = first(in)) != null; ) {
    if (!fetch(config, entry)) return;
    synchronized (queue) { drop(in, entry.getString("blob")); saveLocked(); }
    engine.changed();
   }
   retryDelay = RETRY_MIN;
  } catch (Exception e) {
   boolean full = e instanceof RelayError && ((RelayError) e).code == 507;
   Log.w(TAG, "recording transfer paused: " + e.getMessage());
   if (e instanceof RelayError && (((RelayError) e).code == 401 || ((RelayError) e).code == 403)) return;
   if (full) engine.status("Recordings wait for room on the relay");
   work.postDelayed(pump, full ? RETRY_MAX : retryDelay);
   retryDelay = Math.min(RETRY_MAX, retryDelay * 2);
  }
 }

 private JSONObject first(JSONArray list) { synchronized (queue) { return list.length() == 0 ? null : list.optJSONObject(0); } }

 /** Deletes Clipboard's own files in Movies/Clipboard that no card and no transfer uses any more: a copy whose
  *  card left before this started (history trimmed at start-up), or a download cut short by a crash. */
 private void sweep() {
  // A "sending" card with no send job: its job was never saved (the watcher may already be past it). Rebuild it.
  for (ClipStore.Item it : store.snapshot()) {
   if (it.video == null || it.video.optBoolean("received") || !"sending".equals(it.video.optString("state")) || !it.video.has("uri")) continue;
   boolean queued = false;
   synchronized (queue) { for (int i = 0; i < out.length(); i++) queued |= it.video.optString("blob").equals(out.optJSONObject(i).optString("blob")); }
   if (queued || it.syncId == null) continue;
   try { queueOut(it.video.optString("blob"), it.syncId, Uri.parse(it.video.optString("uri")), shared(it.video)); Log.i(TAG, "rebuilt the send job for " + it.video.optString("blob")); }
   catch (Exception e) { Log.w(TAG, "couldn't rebuild a send job; trying at the next start", e); }
  }
  Set<String> keep = new HashSet<>();
  for (ClipStore.Item it : store.snapshot()) if (it.video != null && it.video.has("uri")) keep.add(it.video.optString("uri"));
  synchronized (queue) { for (int i = 0; i < in.length(); i++) { String m = in.optJSONObject(i).optString("media", null); if (m != null) keep.add(m); } }
  Uri collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
  android.os.Bundle args = new android.os.Bundle();
  args.putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.Video.Media.OWNER_PACKAGE_NAME + "=? AND " + MediaStore.Video.Media.RELATIVE_PATH + "=?");
  args.putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[]{context.getPackageName(), "Movies/Clipboard/"});
  args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
  int removed = 0;
  try (android.database.Cursor c = resolver.query(collection, new String[]{MediaStore.Video.Media._ID}, args, null)) {
   while (c != null && c.moveToNext()) {
    Uri uri = android.content.ContentUris.withAppendedId(collection, c.getLong(0));
    if (!keep.contains(uri.toString())) { removeMedia(uri); removed++; }
   }
  } catch (RuntimeException e) { Log.w(TAG, "couldn't tidy Movies/Clipboard", e); }
  if (removed > 0) Log.i(TAG, "removed " + removed + " copies no card uses any more");
 }

 private void progress(String blob, String state, int percent) {
  try { store.updateVideo(blob, new JSONObject().put("state", state).put("progress", percent), null); engine.changed(); }
  catch (JSONException e) { throw new IllegalStateException(e); }
 }

 /** A still frame from the recording for its card, saved beside the image clips; null when none. */
 private String still(Uri media, String blob) {
  Bitmap frame = null;
  try { frame = resolver.loadThumbnail(media, new Size(540, 540), null); }
  catch (Exception e) {
   try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
    retriever.setDataSource(context, media); frame = retriever.getScaledFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 540, 540);
   } catch (Exception ignored) {}
  }
  if (frame == null) return null;
  String name = "video-" + blob + ".jpg";
  try (FileOutputStream file = new FileOutputStream(new File(store.imageDir(), name))) {
   frame.compress(Bitmap.CompressFormat.JPEG, 86, file); return name;
  } catch (IOException e) { return null; }
  finally { frame.recycle(); }
 }
}
