package com.rohitvarma.clipboard;

import android.content.Context;
import android.util.Log;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;

/** Durable clipboard history, newest first with pinned items floating to the top in the order
 *  arranged on this phone. Backed by a single JSONL file rewritten on every mutation; small enough for a phone's history. */
public final class ClipStore {
 private static final String TAG = CaptureUserService.TAG;
 private static final int MAX_ITEMS = 500;
 static final long KEEP_RECEIVED_VIDEO_MILLIS = 3 * 86_400_000L;
 /** Told when a recording leaves history for good, so its copy on this phone can go too. */
 public interface VideoRemoved { void removed(JSONObject video); }
 private volatile VideoRemoved videoRemoved;
 public void onVideoRemoved(VideoRemoved listener) { videoRemoved = listener; }
 private long maxAgeMillis = 0, maxImageBytes = HistorySettings.DEFAULT_IMAGE_MB * 1024L * 1024;

 /** One saved clip. {@code file} is set only for images and names a file under the images dir. */
 public static final class Item {
  public long id, time;
  public String kind, value, file, syncId, source;
  /** The clip's name, shown above its text; null when unnamed. A shared pin's name follows it to every device. */
  public String label;
  public JSONObject image;
  /** A screen recording: what it is, where its video lives on this phone and how far its transfer got.
   *  {@code file} is then its still frame under the images dir. Kind "video". */
  public JSONObject video;
  public boolean pinned, localPinned, syncedPinned;
  /** Place among the pins, lowest first; a new pin starts at the top. Shared pins follow the group's order
   *  ({@link #applyGroupOrder}); pins kept only on this phone stay where they were put. */
  public long pinRank;
  /** When it was last copied: the relay's time for a copy that came through it, this phone's for its own; 0 on clips
   *  saved before deletions. What a website deletion is judged by (a copy made after it stays); never the order shown. */
  public long copiedAt;
 }
 /** {@code relay}: the relay's time of the event a clip came in (0 when it gave none, kept as 1: older than any
  *  deletion); below 0 for a copy made on this phone, now. */
 private static void copied(Item it, long relay) { it.copiedAt = Math.max(it.copiedAt, relay < 0 ? System.currentTimeMillis() : Math.max(1, relay)); }

 private final AtomicFile log;
 private final File imageDir;
 private final List<Item> items = new ArrayList<>();
 private long nextId = 1;
 private List<Item> pendingDeletion = new ArrayList<>();

 public ClipStore(Context context) {
  log = new AtomicFile(new File(context.getFilesDir(), "clips.jsonl"));
  imageDir = new File(context.getFilesDir(), "images");
  imageDir.mkdirs();
  load();
 }

 public File imageDir() { return imageDir; }

 private synchronized void load() {
  items.clear();
  try (BufferedReader r = new BufferedReader(new InputStreamReader(log.openRead(), StandardCharsets.UTF_8))) {
   for (String line; (line = r.readLine()) != null; ) {
    if (line.isBlank()) continue;
    JSONObject o = new JSONObject(line);
    Item it = new Item();
    it.id = o.optLong("id");
    it.time = o.optLong("time");
    it.kind = o.optString("kind");
    it.value = o.has("value") ? o.optString("value") : null;
    it.file = o.has("file") ? o.optString("file") : null;
    it.localPinned = o.has("localPinned") ? o.optBoolean("localPinned") : o.optBoolean("pinned");
    it.syncedPinned = o.optBoolean("syncedPinned");
    it.pinned = it.localPinned || it.syncedPinned;
    it.syncId = o.has("syncId") ? o.optString("syncId") : null;
    it.source = o.has("source") ? o.optString("source") : null;
    it.image = o.optJSONObject("image");
    it.video = o.optJSONObject("video");
    it.pinRank = o.optLong("pinRank");
    it.label = o.has("label") ? o.optString("label") : null;
    it.copiedAt = o.optLong("copiedAt");
    items.add(it);
    nextId = Math.max(nextId, it.id + 1);
   }
  } catch (FileNotFoundException ignored) {
   // First launch has no history yet.
  } catch (Exception e) {
   Log.e(TAG, "store load failed", e);
  }
  // Pins saved before ordering existed share rank 0; fix them in their shown order so a re-copy
  // no longer moves them.
  List<Item> pins = pinnedInOrder();
  for (int i = 0; i < pins.size(); i++) pins.get(i).pinRank = i;
 }

 private synchronized void persist() {
  FileOutputStream out = null;
  try {
   out = log.startWrite();
   Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
   for (Item it : items) {
    JSONObject o = new JSONObject();
    o.put("id", it.id);
    o.put("time", it.time);
    o.put("kind", it.kind);
    if (it.value != null) o.put("value", it.value);
    if (it.file != null) o.put("file", it.file);
    if (it.pinned) o.put("pinned", true).put("pinRank", it.pinRank);
    o.put("localPinned", it.localPinned);
    if (it.syncedPinned) o.put("syncedPinned", true);
    if (it.syncId != null) o.put("syncId", it.syncId);
    if (it.source != null) o.put("source", it.source);
    if (it.label != null) o.put("label", it.label);
    if (it.image != null) o.put("image", it.image);
    if (it.video != null) o.put("video", it.video);
    if (it.copiedAt > 0) o.put("copiedAt", it.copiedAt);
    w.write(o + "\n");
   }
   w.flush();
   log.finishWrite(out);
  } catch (Exception e) {
   log.failWrite(out);
   Log.e(TAG, "store persist failed", e);
   // Restore the last committed state so a failed edit cannot leak into the next save.
   load();
   // Do not acknowledge a remote capture until its local write succeeds.
   throw new IllegalStateException("Could not save clipboard history", e);
  }
 }

 /** Adds a captured clip and returns its assigned id, or -1 if it was ignored as a duplicate. */
 public synchronized long add(String kind, String value, String file) {
  // Content-addressed image filenames also deduplicate a replay after helper/app restart.
  if ("image".equals(kind) && file != null) {
   for (Item it : items) {
    if ("image".equals(it.kind) && file.equals(it.file)) {
     it.time = System.currentTimeMillis(); copied(it, -1);
     persist();
     return it.id;
    }
   }
  }
  // Collapse a re-copy of the most recent text back to the top instead of duplicating it.
  if ("text".equals(kind) && value != null) {
   for (Item it : items) {
    if ("text".equals(it.kind) && value.equals(it.value)) {
     it.time = System.currentTimeMillis(); copied(it, -1);
     persist();
     return it.id;
    }
   }
  }
  Item it = new Item();
  it.id = nextId++;
  it.time = System.currentTimeMillis(); copied(it, -1);
  it.kind = kind;
  it.value = value;
  it.file = file;
  items.add(it);
  List<Item> removed = trim();
  persist();
  for (Item old : removed) deleteFile(old);
  return it.id;
 }

 /** Applies this device's history settings: {@code maxAgeMillis} of 0 keeps clips regardless of
  * age. Returns how many unpinned clips left as a result. */
 public synchronized int setLimits(long maxAgeMillis, long maxImageBytes) {
  this.maxAgeMillis = maxAgeMillis; this.maxImageBytes = maxImageBytes;
  return expire();
 }

 /** Removes clips that have outlived the current limits; saves only when something left. */
 public synchronized int expire() {
  List<Item> removed = trim();
  if (removed.isEmpty()) return 0;
  persist();
  for (Item old : removed) deleteFile(old);
  return removed.size();
 }

 /** Drops unpinned items that are too old or past the cap and deletes their orphaned image files.
  * The image byte budget only evicts images; otherwise text leaves through age or the item cap. */
 private List<Item> trim() {
  List<Item> removed = new ArrayList<>();
  int unpinned = 0; long imageBytes=0;
  long cutoff = maxAgeMillis > 0 ? System.currentTimeMillis() - maxAgeMillis : Long.MIN_VALUE;
  long receivedCutoff = System.currentTimeMillis() - KEEP_RECEIVED_VIDEO_MILLIS;
  items.sort((a,b)->Long.compare(b.time,a.time));
  Iterator<Item> i = items.iterator();
  while (i.hasNext()) {
   Item it = i.next();
   if (it.pinned) continue;
   long size=it.file==null?0:new File(imageDir,it.file).length();
   // A recording received from another device stays three days unless pinned; the sender keeps its original.
   boolean spent = it.video != null && it.video.optBoolean("received") && it.time < receivedCutoff;
   if(!spent&&it.time>=cutoff&&unpinned<MAX_ITEMS&&imageBytes+size<=maxImageBytes){unpinned++;imageBytes+=size;continue;}
   removed.add(it);
   i.remove();
  }
  return removed;
 }

 public synchronized void setPinned(long id, boolean pinned) {
  for (Item it : items) if (it.id == id) { it.localPinned = pinned; updatePinned(it); break; }
  persist();
 }

 /** Names a clip, or removes its name when {@code label} is null. */
 public synchronized void setLabel(long id, String label) {
  Item it = find(id);
  if (it == null) return;
  it.label = label;
  persist();
 }

 /** Moves a pin to {@code index} among the pins, counted from the top, and saves the new order. */
 public synchronized void movePin(long id, int index) {
  List<Item> pins = pinsAfterMove(id, index);
  if (pins == null) return;
  for (int i = 0; i < pins.size(); i++) pins.get(i).pinRank = i;
  persist();
 }

 /** The shared pins' order once pin {@code id} is at {@code index} among the pins, before anything is moved. */
 public synchronized List<String> sharedOrderAfterMove(long id, int index) {
  List<Item> pins = pinsAfterMove(id, index);
  return pins == null ? sharedOrder() : shared(pins);
 }

 private List<Item> pinsAfterMove(long id, int index) {
  List<Item> pins = pinnedInOrder();
  Item moved = null;
  for (Item it : pins) if (it.id == id) moved = it;
  if (moved == null) return null;
  pins.remove(moved);
  pins.add(Math.max(0, Math.min(index, pins.size())), moved);
  return pins;
 }

 /** This phone's shared pins, top first, by their sync ids: the order it would share with the group. */
 public synchronized List<String> sharedOrder() { return shared(pinnedInOrder()); }

 /** Every pin's id, top first. */
 public synchronized List<Long> pinIds() {
  List<Long> ids = new ArrayList<>();
  for (Item it : pinnedInOrder()) ids.add(it.id);
  return ids;
 }

 private static List<String> shared(List<Item> pins) {
  List<String> order = new ArrayList<>();
  for (Item it : pins) if (it.syncedPinned && it.syncId != null) order.add(it.syncId);
  return order;
 }

 public synchronized boolean applyGroupOrder(List<String> order) { return applyGroupOrder(order, null); }
 /** Puts the shared pins this phone has into the group's {@code order}. They swap among the places shared pins
  * already hold, so a pin kept only on this phone stays where it is. Shared pins the order doesn't name yet (pinned
  * after it was made, or by a phone that doesn't send orders) come first, ordered by {@code unnamedFirst} (newest pin
  * first, by the group's clock: the same on every device), so no two devices can keep them in different places.
  * Saves and returns true only when something moved. */
 public synchronized boolean applyGroupOrder(List<String> order, Comparator<String> unnamedFirst) {
  Map<String, Integer> place = new HashMap<>();
  for (int i = 0; i < order.size(); i++) place.putIfAbsent(order.get(i), i);
  List<Item> pins = pinnedInOrder(), named = new ArrayList<>(), moving = new ArrayList<>();
  List<Integer> slots = new ArrayList<>();
  for (int i = 0; i < pins.size(); i++) {
   Item it = pins.get(i);
   if (!it.syncedPinned || it.syncId == null) continue;
   slots.add(i);
   if (place.containsKey(it.syncId)) named.add(it); else moving.add(it);
  }
  if (unnamedFirst != null) moving.sort((a, b) -> unnamedFirst.compare(a.syncId, b.syncId));
  named.sort((a, b) -> Integer.compare(place.get(a.syncId), place.get(b.syncId)));
  moving.addAll(named);
  List<Item> next = new ArrayList<>(pins);
  for (int k = 0; k < slots.size(); k++) next.set(slots.get(k), moving.get(k));
  boolean changed = false;
  for (int i = 0; i < next.size(); i++) if (next.get(i) != pins.get(i) || next.get(i).pinRank != i) changed = true;
  if (!changed) return false;
  for (int i = 0; i < next.size(); i++) next.get(i).pinRank = i;
  persist();
  return true;
 }

 /** Recomputes {@code pinned}; a clip that has just become pinned goes to the top of the pins. */
 private void updatePinned(Item item) {
  boolean was = item.pinned;
  item.pinned = item.localPinned || item.syncedPinned;
  if (!item.pinned || was) return;
  long top = 0;
  for (Item it : items) if (it.pinned && it != item) top = Math.min(top, it.pinRank);
  item.pinRank = top - 1;
 }

 private List<Item> pinnedInOrder() {
  List<Item> pins = new ArrayList<>();
  for (Item it : items) if (it.pinned) pins.add(it);
  pins.sort(DISPLAY_ORDER);
  return pins;
 }

 public synchronized Item find(long id) {
  for (Item it : items) if (it.id == id) return it;
  return null;
 }

 public synchronized String syncId(long id) {
  Item it = find(id);
  if (it == null) throw new IllegalStateException("Clip no longer exists");
  if (it.syncId == null) { it.syncId = UUID.randomUUID().toString(); persist(); }
  return it.syncId;
 }

 public synchronized long addSynced(String syncId, String text, String source) { return addSynced(syncId, text, source, -1); }
 /** {@code copiedAt}: the relay's time of the event it came in (see {@link #copied}). */
 public synchronized long addSynced(String syncId, String text, String source, long copiedAt) {
  for (Item it : items) if (syncId.equals(it.syncId)) {
   if (!Objects.equals(text, it.value)) throw new IllegalStateException("Synced clip content changed");
   it.time = System.currentTimeMillis(); copied(it, copiedAt); it.source = source; persist(); return it.id;
  }
  Item it = new Item(); it.id = nextId++; it.time = System.currentTimeMillis(); copied(it, copiedAt);
  it.kind = "text"; it.value = text; it.syncId = syncId; it.source = source;
  items.add(it); List<Item> removed = trim(); persist();
  for (Item old : removed) deleteFile(old);
  return it.id;
 }

 public synchronized void syncedPin(String syncId, String text, String source, boolean pinned, boolean adoptLocal) {
  syncedPin(syncId, text, source, pinned, adoptLocal, null);
 }
 /** Applies a shared pin. {@code label} is the name it carries: null keeps this phone's name, "" removes it. */
 public synchronized void syncedPin(String syncId, String text, String source, boolean pinned, boolean adoptLocal, String label) {
  syncedPin(syncId, text, source, pinned, adoptLocal, label, -1);
 }
 public synchronized void syncedPin(String syncId, String text, String source, boolean pinned, boolean adoptLocal, String label, long copiedAt) {
  Item item = null;
  for (Item it : items) if (syncId.equals(it.syncId)) { item = it; break; }
  if (item == null && pinned) item = find(addSynced(syncId, text, source, copiedAt));
  if (item == null) return;
  if(!"text".equals(item.kind)||!Objects.equals(item.value,text))throw new IllegalStateException("Synced clip content changed");
  if (adoptLocal) item.localPinned = false;
  if (label != null) item.label = label.isEmpty() ? null : label;
  item.syncedPinned = pinned; updatePinned(item); persist();
 }

 /** Sets a shared clip's name from the group ("" removes it), leaving its pin as it is. */
 public synchronized void syncedLabel(String syncId, String label) {
  for (Item it : items) if (syncId.equals(it.syncId)) { it.label = label.isEmpty() ? null : label; persist(); return; }
 }

 public synchronized void imageMetadata(long id,JSONObject image,String file) {
  Item item=find(id);if(item==null)throw new IllegalStateException("Image no longer exists");
  String previous=item.file;item.image=image;item.file=file;item.value=image.optString("mime");persist();
  if(!Objects.equals(previous,file)){Item orphan=new Item();orphan.file=previous;deleteFile(orphan);}
 }
 public synchronized long addSyncedImage(String syncId,JSONObject image,String file,String source) { return addSyncedImage(syncId,image,file,source,-1); }
 public synchronized long addSyncedImage(String syncId,JSONObject image,String file,String source,long copiedAt) {
  for(Item item:items)if(syncId.equals(item.syncId)) {
   if(!"image".equals(item.kind)||item.image==null||!item.image.optString("sha256").equals(image.optString("sha256")))throw new IllegalStateException("Synced image content changed");
   item.image=image;item.file=file;item.time=System.currentTimeMillis();copied(item,copiedAt);item.source=source;persist();return item.id;
  }
  Item item=new Item();item.id=nextId++;item.time=System.currentTimeMillis();copied(item,copiedAt);item.kind="image";
  item.value=image.optString("mime");item.file=file;item.image=image;item.syncId=syncId;item.source=source;
  items.add(item);List<Item> removed=trim();persist();for(Item old:removed)deleteFile(old);return item.id;
 }
 public synchronized void syncedImagePin(String syncId,JSONObject image,String file,String source,boolean pinned,boolean adoptLocal) {
  syncedImagePin(syncId,image,file,source,pinned,adoptLocal,null);
 }
 public synchronized void syncedImagePin(String syncId,JSONObject image,String file,String source,boolean pinned,boolean adoptLocal,String label) {
  syncedImagePin(syncId,image,file,source,pinned,adoptLocal,label,-1);
 }
 public synchronized void syncedImagePin(String syncId,JSONObject image,String file,String source,boolean pinned,boolean adoptLocal,String label,long copiedAt) {
  Item item=null;for(Item it:items)if(syncId.equals(it.syncId)){item=it;break;}
  if(item==null&&pinned)item=find(addSyncedImage(syncId,image,file,source,copiedAt));
  if(item==null)return;
  if(!"image".equals(item.kind)||item.image==null||!item.image.optString("sha256").equals(image.optString("sha256")))throw new IllegalStateException("Synced image content changed");
  if(adoptLocal)item.localPinned=false;
  if(label!=null)item.label=label.isEmpty()?null:label;
  item.syncedPinned=pinned;updatePinned(item);persist();
 }

 /** A clip deleted on every device: the clip with this sync id, and any unpinned clip here with the same text or the
  * same picture ({@code sha256}). Pins and recordings always stay, and so does a clip copied after the deletion was made
  * ({@code madeAt}, the relay's time; 0 when unknown), even a second after: judged by {@link Item#copiedAt}, so a late
  * catch-up never takes a fresh copy and a clip shown at the top by a catch-up still goes. Returns how many left. */
 public synchronized int deleteEverywhere(String syncId, String text, String sha256, long madeAt) {
  List<Item> removed = new ArrayList<>();
  for (Item it : items) {
   if (it.pinned || it.video != null) continue;
   if (madeAt > 0 && (it.copiedAt > 0 ? it.copiedAt : it.time) > madeAt) continue;
   boolean same = syncId.equals(it.syncId)
    || text != null && !text.isEmpty() && "text".equals(it.kind) && text.equals(it.value)
    || sha256 != null && "image".equals(it.kind) && it.image != null && sha256.equals(it.image.optString("sha256"));
   if (same) removed.add(it);
  }
  if (removed.isEmpty()) return 0;
  items.removeAll(removed);
  persist();
  for (Item old : removed) deleteFile(old);
  return removed.size();
 }
 public synchronized void detachSync() {
  for(Item item:items){item.localPinned=item.pinned;item.syncedPinned=false;item.syncId=null;item.source=null;}
  persist();
 }

 /** Removes history durably while retaining image files for the brief Undo window. */
 public synchronized int deleteWithUndo(Long id) {
  List<Item> removed = new ArrayList<>();
  for (Item it : items) if (id == null ? !it.pinned : it.id == id) removed.add(it);
  if (removed.isEmpty()) return 0;
  items.removeAll(removed);
  persist();
  // Only replace the previous Undo after the new deletion has committed successfully.
  List<Item> previous = pendingDeletion;
  pendingDeletion = removed;
  for (Item old : previous) deleteFile(old);
  return removed.size();
 }

 public synchronized boolean canUndo() { return !pendingDeletion.isEmpty(); }

 public synchronized void undoDeletion() {
  for (Item old : pendingDeletion) {
   Item duplicate = null;
   for (Item current : items) {
    if (Objects.equals(old.kind, current.kind) &&
        ("video".equals(old.kind) ? old.video != null && current.video != null && old.video.optString("blob").equals(current.video.optString("blob"))
         : "image".equals(old.kind) ? Objects.equals(old.file, current.file)
         : Objects.equals(old.value, current.value))) { duplicate = current; break; }
   }
   if (duplicate == null) items.add(old);
   else {
    duplicate.localPinned |= old.localPinned;
    if (duplicate.label == null) duplicate.label = old.label;
    updatePinned(duplicate);
   }
  }
  persist();
  pendingDeletion.clear();
 }

 public synchronized void finishDeletion() {
  List<Item> discarded = pendingDeletion;
  pendingDeletion = new ArrayList<>();
  for (Item it : discarded) deleteFile(it);
 }

 private void deleteFile(Item it) {
  if (it.video != null) {
   for (Item live : items) if (live.video != null && live.video.optString("blob").equals(it.video.optString("blob"))) return;
   for (Item pending : pendingDeletion) if (pending.video != null && pending.video.optString("blob").equals(it.video.optString("blob"))) return;
   VideoRemoved listener = videoRemoved;
   if (listener != null) try { listener.removed(it.video); } catch (RuntimeException e) { Log.e(TAG, "recording cleanup failed", e); }
  }
  if (it.file == null) return;
  for (Item live : items) if (it.file.equals(live.file)) return;
  for (Item pending : pendingDeletion) if (it.file.equals(pending.file)) return;
  new File(imageDir, it.file).delete();
 }

 /** Pins first in their arranged order, then the rest by time, newest first. */
 private static final Comparator<Item> DISPLAY_ORDER = (a, b) -> {
  if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
  if (a.pinned && a.pinRank != b.pinRank) return Long.compare(a.pinRank, b.pinRank);
  return Long.compare(b.time, a.time);
 };

 /** Snapshot ordered for display. */
 public synchronized List<Item> snapshot() {
  List<Item> copy = new ArrayList<>(items);
  copy.sort(DISPLAY_ORDER);
  return copy;
 }

 public synchronized int size() { return items.size(); }

 /** Adds a screen recording, or returns the one already saved with the same transfer id. */
 public synchronized long addVideo(JSONObject video, String syncId, String source) {
  String blob = video.optString("blob");
  for (Item it : items) if (it.video != null && blob.equals(it.video.optString("blob"))) return it.id;
  Item it = new Item(); it.id = nextId++; it.time = System.currentTimeMillis(); it.kind = "video";
  it.value = "video/mp4"; it.video = video; it.syncId = syncId; it.source = source;
  items.add(it); List<Item> removed = trim(); persist();
  for (Item old : removed) deleteFile(old);
  return it.id;
 }
 public synchronized Item video(String blob) {
  for (Item it : items) if (it.video != null && blob.equals(it.video.optString("blob"))) return it;
  return null;
 }
 /** Merges {@code changes} into a recording's details, and sets its still frame when {@code file} is given.
  *  Returns false when the recording has left history. */
 public synchronized boolean updateVideo(String blob, JSONObject changes, String file) {
  Item it = video(blob);
  if (it == null) return false;
  try { for (java.util.Iterator<String> keys = changes.keys(); keys.hasNext(); ) { String key = keys.next(); it.video.put(key, changes.get(key)); } }
  catch (org.json.JSONException e) { throw new IllegalStateException(e); }
  String previous = it.file;
  if (file != null) it.file = file;
  persist();
  if (file != null && previous != null && !previous.equals(file)) new File(imageDir, previous).delete();
  return true;
 }
}
