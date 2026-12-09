package com.rohitvarma.clipboard;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Persisted outbox and receive progress. Content in the outbox is already encrypted. */
final class SyncJournal {
 static final class FullException extends IOException { FullException() { super("Sync queue is full"); } }
 private final AtomicFile file;
 private JSONObject state;
 private final int boot;
 SyncJournal(Context context) throws Exception {
  file = new AtomicFile(new File(context.getFilesDir(), "sync-journal.json"));
  boot = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
  state = read();
 }
 private JSONObject read() throws Exception {
  if (!file.getBaseFile().exists()) return new JSONObject().put("outbox", new JSONArray()).put("pins", new JSONObject());
  return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
 }
 private void persist() throws Exception {
  FileOutputStream out = null;
  try { out = file.startWrite(); out.write(state.toString().getBytes(StandardCharsets.UTF_8)); file.finishWrite(out); }
  catch (Exception error) { file.failWrite(out); state = read(); throw error; }
 }
 synchronized long nextClock() throws Exception { long clock = state.optLong("clock") + 1; state.put("clock", clock); persist(); return clock; }
 synchronized void observe(long clock) throws Exception { if (clock > state.optLong("clock")) { state.put("clock", clock); persist(); } }
 synchronized long cursor() { return state.optLong("cursor"); }
 synchronized void cursor(long value) throws Exception { state.put("cursor", Math.max(value, cursor())); persist(); }
 synchronized int pending() { return state.optJSONArray("outbox").length(); }
 synchronized JSONArray outbox() throws Exception { return new JSONArray(state.getJSONArray("outbox").toString()); }
 synchronized boolean seenCapture(String session, long id) {
  return session.equals(state.optString("captureSession")) && id <= state.optLong("captureId");
 }
 synchronized void enqueue(JSONObject envelope, String session, long captureId) throws Exception {
  enqueue(envelope,session,captureId,SystemClock.elapsedRealtime());
 }
 synchronized void enqueue(JSONObject envelope, String session, long captureId, long createdElapsed) throws Exception {
  JSONArray outbox = state.getJSONArray("outbox");
  for (int i = 0; i < outbox.length(); i++) if (outbox.getJSONObject(i).getJSONObject("envelope").getString("id").equals(envelope.getString("id"))) return;
  if (outbox.length() >= 500) throw new FullException();
  outbox.put(new JSONObject().put("envelope", envelope).put("elapsed", createdElapsed).put("boot", boot));
  if (session != null) { state.put("captureSession", session); state.put("captureId", captureId); }
  persist();
 }
 synchronized void sent(String id) throws Exception {
  JSONArray old = state.getJSONArray("outbox"), next = new JSONArray();
  for (int i = 0; i < old.length(); i++) if (!id.equals(old.getJSONObject(i).getJSONObject("envelope").getString("id"))) next.put(old.getJSONObject(i));
  state.put("outbox", next); persist();
 }
 synchronized boolean isFresh(JSONObject item) { return SyncPolicy.fresh(item.optLong("elapsed"), SystemClock.elapsedRealtime(), item.optInt("boot", -2), boot); }
 synchronized JSONObject pin(String clip) { return state.optJSONObject("pins").optJSONObject(clip); }
 synchronized void pin(String clip, JSONObject version) throws Exception { state.getJSONObject("pins").put(clip, version); persist(); }
 /** The group's newest pin order this phone knows: {clock, origin, list of shared pins}; null before the first. */
 synchronized JSONObject order() throws Exception { JSONObject value = state.optJSONObject("order"); return value == null ? null : new JSONObject(value.toString()); }
 synchronized void order(JSONObject value) throws Exception { state.put("order", value).put("orderPending", true); persist(); }
 /** The known order was saved but the pins may not be in it yet (the app stopped, or is just about to move them). */
 synchronized boolean orderPending() { return state.optBoolean("orderPending"); }
 synchronized void orderApplied() throws Exception { if (state.remove("orderPending") != null) persist(); }
 /** Seals a pin order for the clock it is given. */
 interface OrderSeal { JSONObject seal(long clock) throws Exception; }
 /** Saves a pin order made here in one write: the group's clock, the order itself, and its place in the send queue,
  * where it replaces any order still waiting (only the newest matters, so it is never refused by a full queue). */
 synchronized void recordOrder(String origin, JSONArray list, OrderSeal sealer) throws Exception {
  long clock = state.optLong("clock") + 1;
  JSONObject envelope = sealer.seal(clock);
  JSONArray old = state.getJSONArray("outbox"), next = new JSONArray();
  for (int i = 0; i < old.length(); i++) if (old.getJSONObject(i).getJSONObject("envelope").optInt("v") != 4) next.put(old.getJSONObject(i));
  next.put(new JSONObject().put("envelope", envelope).put("elapsed", SystemClock.elapsedRealtime()).put("boot", boot));
  state.put("clock", clock).put("outbox", next).put("order", new JSONObject().put("clock", clock).put("origin", origin).put("list", list)).put("orderPending", true);
  persist();
 }
 synchronized long clipboardClock() { return state.optLong("clipboardClock"); }
 synchronized String clipboardOrigin() { return state.optString("clipboardOrigin"); }
 synchronized void clipboard(long clock, String origin) throws Exception { state.put("clipboardClock", clock).put("clipboardOrigin", origin); persist(); }
 synchronized void reset() throws Exception { state = new JSONObject().put("outbox",new JSONArray()).put("pins",new JSONObject()); persist(); }
}
