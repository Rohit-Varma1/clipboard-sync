package com.rohitvarma.clipboard;

import android.app.KeyguardManager;
import android.content.*;
import android.net.*;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.ToIntFunction;
import okhttp3.*;
import org.json.*;

/** Encrypted text/image sync, durable outbox, and shared pin metadata. Networking never runs on the UI or
 * capture-drain thread. The relay only routes authenticated opaque envelopes. */
final class SyncEngine {
 interface Host { void changed(); boolean writeRemote(String text) throws Exception;
  default boolean writeRemoteImage(File file,String mime) throws Exception {return false;}
 }
 interface Result { void done(String value, String error); }
 private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
 private static final class RelayException extends IOException {
  final int code;
  RelayException(int code,String reason){super("Relay "+code+": "+reason);this.code=code;}
 }
 private final Runnable imageRetry=this::flush;
 private final Context context;
 private final ClipStore store;
 private final Host host;
 private final java.util.function.BooleanSupplier canPaste;
 private final SyncVault vault;
 private final SyncJournal journal;
 private final SyncImages images;
 private final SyncVideos videos;
 private final SharedPreferences prefs;
 private final HandlerThread thread = new HandlerThread("clipboard-sync");
 private final Handler work, main = new Handler(Looper.getMainLooper());
 private final OkHttpClient http = new OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
  .readTimeout(30, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).pingInterval(90, TimeUnit.SECONDS)
  .followRedirects(false).followSslRedirects(false).build();
 private volatile JSONObject identity;
 private volatile JSONArray devices = new JSONArray();
 private volatile String status = "Sync is off";
 private volatile long lastLocalElapsed;
 private final Object localState = new Object();
 /** Held while the pins' order changes, here or from the group, so a drop and an arriving order or pin never interleave.
  * Taken on the main thread by a drop: nothing slow (no network, no image work) runs under it, and it is never held
  * while waiting for {@link #localState}. */
 private final Object orderLock = new Object();
 /** When the pins were last rearranged here (elapsed time); 0 when not since the app started. */
 private long lastMoveElapsed;
 private volatile boolean needsPairing;
 private WebSocket socket;
 private volatile boolean stopped;
 private boolean ready, flushing;
 /** The relay said, on this connection, that it keeps the group's pin order. */
 private boolean relayOrder;
 private static final String TAG = "ClipboardSync";
 private int generation, failures;
 private long sessionStarted, serverAnchor;
 private final Runnable reconnect = this::connect;
 private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
  @Override public void onAvailable(Network n) { work.post(() -> { if (socket == null) connect(); }); }
 };

 SyncEngine(Context context, ClipStore store, Host host) throws Exception {
  this(context,store,host,()->!context.getSystemService(KeyguardManager.class).isDeviceLocked()&&context.getSystemService(PowerManager.class).isInteractive());
 }
 SyncEngine(Context context, ClipStore store, Host host, java.util.function.BooleanSupplier canPaste) throws Exception {
  this.context = context.getApplicationContext(); this.store = store; this.host = host;
  this.canPaste=canPaste;
  vault = new SyncVault(context); journal = new SyncJournal(context);
  images=new SyncImages(context,store);
  prefs = context.getSharedPreferences("sync-options", Context.MODE_PRIVATE);
  identity = vault.load(); thread.start(); work = new Handler(thread.getLooper());
  // A drop whose order was saved but whose pins weren't (the app stopped in between) is put right before anything else
  // can share the old list.
  try { if (journal.orderPending()) applyKnownOrder(); } catch (Exception e) { Log.w(TAG, "known order not applied", e); }
  videos = new SyncVideos(context, store, new SyncVideos.Engine() {
   public JSONObject identity() { return configured() ? identity : null; }
   public boolean usable() { return !stopped && configured() && enabled() && !pinsOnly(); }
   public Request.Builder request(JSONObject config, String path) throws Exception { return SyncEngine.this.request(config, path); }
   public JSONObject seal(JSONObject config, String clip, JSONObject payload) throws Exception {
    synchronized (localState) { return envelope(config, UUID.randomUUID().toString(), clip, "copy", journal.nextClock(), payload); }
   }
   public void post(JSONObject config, JSONObject envelope) throws Exception { SyncEngine.this.post(config, "/v1/events", new JSONObject().put("envelope", envelope).put("live", false)); }
   public void changed() { main.post(host::changed); }
   public void status(String text) { SyncEngine.this.status(text); }
  });
  context.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
  work.post(this::connect);
 }
 boolean configured() { return identity != null && !identity.optBoolean("pending"); }
 boolean enabled() { return prefs.getBoolean("enabled", false); }
 boolean pinsOnly() { return prefs.getBoolean("pinsOnly", false); }
 String status() { return status; }
 SyncVideos videos() { return videos; }
 int pending() { return journal.pending(); }
 String name() { return identity == null ? android.os.Build.MODEL : identity.optString("name"); }
 String deviceId() { return identity == null ? "" : identity.optString("id"); }
 boolean owner() { return identity != null && identity.optBoolean("owner"); }
 boolean needsPairing() { return needsPairing; }
 boolean pendingReset() { return identity!=null&&identity.has("previous"); }
 /** The group's devices as the relay lists them: id, name, kind ("app" or "web") and whether it created the group. */
 JSONArray devices() { return devices; }
 /** Removes another device (from the phone that created the group): it is signed out at once and its slot frees. */
 void removeDevice(String id, Result callback) {
  work.post(() -> {
   try {
    if(!configured())throw new IllegalStateException("Set up this phone first");
    JSONObject reply=post(identity,"/v1/devices/remove",new JSONObject().put("id",id));
    if(reply.has("devices"))devices=reply.getJSONArray("devices");
    result(callback,"Removed",null);main.post(host::changed);
   }catch(Exception e){result(callback,null,e instanceof RelayException&&((RelayException)e).code==403?"Only the phone that created your clipboard can remove devices":friendly(e));}
  });
 }
 String deviceSummary() {
  List<String> names = new ArrayList<>(); JSONArray list = devices;
  for (int i = 0; i < list.length(); i++) names.add(list.optJSONObject(i).optString("name"));
  return String.join(" · ", names);
 }
 void options(boolean enabled, boolean pinsOnly) {
  prefs.edit().putBoolean("enabled", enabled).putBoolean("pinsOnly", pinsOnly).apply();
  work.post(() -> { disconnect(); connect(); });
  videos.kick();
 }
 void stop() {
  stopped = true;
  videos.stop();
  try { context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network); } catch (RuntimeException ignored) {}
  work.post(() -> { disconnect(); http.dispatcher().cancelAll(); http.connectionPool().evictAll(); thread.quitSafely(); });
 }
 private void status(String text) { status = text; main.post(host::changed); }
 private static String server(String value) {
  HttpUrl parsed = HttpUrl.parse(value.trim());
  if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty() || parsed.query() != null || parsed.fragment() != null)
   throw new IllegalArgumentException("Enter an HTTPS relay address");
  boolean local = BuildConfig.DEBUG && (parsed.host().equals("127.0.0.1") || parsed.host().equals("localhost") || parsed.host().equals("10.0.2.2"));
  if (!parsed.isHttps() && !local) throw new IllegalArgumentException("The relay must use HTTPS");
  return parsed.newBuilder().encodedPath("/").build().toString().replaceAll("/$", "");
 }
 private Request.Builder request(JSONObject config, String path) throws Exception {
  return new Request.Builder().url(config.getString("url") + path)
   .header("Authorization", "Bearer " + config.getString("token"))
   .header("X-Device", config.getString("id")).header("X-Group", config.getString("group"));
 }
 private JSONObject execute(Request request) throws Exception {
  try (Response response = http.newCall(request).execute()) {
   String raw = response.body() == null ? "{}" : response.body().string();
   if (raw.length() > 500_000) throw new IOException("Relay response too large");
   JSONObject result = new JSONObject(raw);
   if (!response.isSuccessful()) throw new RelayException(response.code(),result.optString("error", "unavailable"));
   return result;
  }
 }
 private JSONObject post(JSONObject config, String path, JSONObject body) throws Exception {
  return execute(request(config,path).post(RequestBody.create(body.toString(), JSON)).build());
 }
 private void result(Result callback, String value, String error) { main.post(() -> callback.done(value,error)); }
 void create(String address, String setupCode, String name, Result callback) {
  work.post(() -> {
   try {
    if(configured()||pendingReset())throw new IllegalArgumentException("Finish the existing device setup first");
    String url = server(address);
    JSONObject config = identity != null && identity.optBoolean("pending") && url.equals(identity.optString("url"))
     ? new JSONObject(identity.toString()) : new JSONObject().put("id",UUID.randomUUID().toString()).put("token",SyncCrypto.token())
      .put("group",UUID.randomUUID().toString()).put("key",SyncCrypto.token());
    config.put("url",url).put("name",cleanName(name)).put("pending",true).put("owner",true);
    vault.save(config); identity = config;
    JSONObject body = new JSONObject(config.toString()); body.remove("key");body.remove("url");body.remove("pending");
    JSONObject reply = execute(new Request.Builder().url(url+"/v1/create").header("Authorization","Bearer "+setupCode.trim())
     .post(RequestBody.create(body.toString(),JSON)).build());
    finishPair(config,reply); result(callback,"Clipboard created",null);
   } catch (Exception e) { status("Setup needs attention"); result(callback,null,friendly(e)); }
  });
 }
 void join(String code, String name, Result callback) {
  work.post(() -> {
   try {
    if(configured()||pendingReset())throw new IllegalArgumentException("Finish the existing device setup first");
    String raw=code.trim(); int marker=raw.indexOf('#'); if(marker>=0)raw=raw.substring(marker+1);
    JSONObject invite=new JSONObject(new String(SyncCrypto.decode(raw),StandardCharsets.UTF_8));
    if(invite.getInt("v")!=1 || SyncCrypto.decode(invite.getString("key")).length!=32 || invite.getLong("expires")<System.currentTimeMillis())
     throw new IllegalArgumentException("Pairing code expired; make a new one");
    String url=server(invite.getString("url")), group=invite.getString("group"); UUID.fromString(group);
    JSONObject config=identity!=null && identity.optBoolean("pending") && group.equals(identity.optString("group"))
     ? new JSONObject(identity.toString()) : new JSONObject().put("id",UUID.randomUUID().toString()).put("token",SyncCrypto.token());
    config.put("url",url).put("group",group).put("key",invite.getString("key")).put("name",cleanName(name)).put("pending",true).put("owner",false);
    vault.save(config);identity=config;
    JSONObject body=new JSONObject().put("id",config.getString("id")).put("token",config.getString("token"))
     .put("name",config.getString("name")).put("group",group).put("invite",invite.getString("invite"));
    JSONObject reply=execute(new Request.Builder().url(url+"/v1/join").header("Authorization","Invite "+invite.getString("secret"))
     .post(RequestBody.create(body.toString(),JSON)).build());
    finishPair(config,reply);result(callback,"Device paired",null);
   } catch(Exception e){status("Pairing needs attention");result(callback,null,friendly(e));}
  });
 }
 private String cleanName(String name) { String value=name.trim(); if(value.isEmpty()||value.length()>60)throw new IllegalArgumentException("Use a device name between 1 and 60 characters");return value; }
 private void finishPair(JSONObject config,JSONObject reply) throws Exception {
  synchronized(localState) {synchronized(orderLock) {
   journal.reset();lastMoveElapsed=0;
   JSONObject paired=new JSONObject(config.toString());paired.remove("pending");paired.remove("previous");vault.save(paired);identity=paired;
   devices=reply.getJSONArray("devices");needsPairing=false;
   prefs.edit().putBoolean("enabled",true).putBoolean("pinsOnly",false).apply();
  }}
  disconnect();connect();
 }
 void invite(Result callback) {
  work.post(() -> {
   try {
    if(!configured())throw new IllegalStateException("Set up this phone first");
    JSONObject config=identity;String id=UUID.randomUUID().toString(),secret=SyncCrypto.token();
    JSONObject reply=post(config,"/v1/invite",new JSONObject().put("id",id).put("token",secret));
    JSONObject invite=new JSONObject().put("v",1).put("url",config.getString("url")).put("group",config.getString("group"))
     .put("key",config.getString("key")).put("invite",id).put("secret",secret).put("expires",reply.getLong("expires"));
    result(callback,"clipboard://pair#"+SyncCrypto.encode(invite.toString().getBytes(StandardCharsets.UTF_8)),null);
   } catch(Exception e){result(callback,null,friendly(e));}
  });
 }
 void captured(long localId, String text, String session, long captureId, boolean recovered, long createdElapsed) throws Exception {
  synchronized(localState) {
  if(!configured()||!enabled()||recovered)return;
  if(journal.seenCapture(session,captureId))return;
  localCopy(localId,text,session,captureId,createdElapsed);
  }
 }
 void capturedImage(long localId,String session,long captureId,boolean recovered,long createdElapsed) throws Exception {
  synchronized(localState) {
   if(!configured()||!enabled()||recovered||journal.seenCapture(session,captureId))return;
   localImage(localId,session,captureId,createdElapsed);
  }
 }
 void userCopyImage(ClipStore.Item item) throws Exception {
  synchronized(localState) {
   long id=store.add("image",item.value,item.file);
   if(configured()&&enabled())localImage(id,null,0,SystemClock.elapsedRealtime());
  }
 }
 private void localImage(long localId,String session,long captureId,long elapsed) throws Exception {
  lastLocalElapsed=Math.max(lastLocalElapsed,elapsed);long clock=journal.nextClock();JSONObject config=identity;
  journal.clipboard(clock,config.getString("id"));if(pinsOnly())return;
  JSONObject image;
  try { image=images.prepare(store.find(localId),config); }
  catch(IllegalArgumentException limit){status(limit.getMessage());cleanUnpreparedImage(config);return;}
  catch(Exception unprepared){status("Image saved on this phone · it couldn't be prepared for sync");cleanUnpreparedImage(config);return;}
  // Preparation is optional once capture is saved locally. Durable journal writes are not:
  // propagate their failures so the helper keeps the capture available for retry.
  try {
   String id=session==null?UUID.randomUUID().toString():UUID.nameUUIDFromBytes((session+":"+captureId).getBytes(StandardCharsets.UTF_8)).toString();
   JSONObject payload=new JSONObject().put("text","").put("name",config.getString("name")).put("image",image);
   journal.enqueue(envelope(config,id,store.syncId(localId),"copy",clock,payload),session,captureId,elapsed);
   work.post(this::flush);
  }catch(IllegalArgumentException|SyncJournal.FullException limit){status(limit.getMessage());cleanUnpreparedImage(config);}
 }
 private void cleanUnpreparedImage(JSONObject config) {
  // Cache cleanup can be retried by a later flush; it must not block capture recovery.
  try { images.clean(config,journal.outbox()); } catch(Exception|OutOfMemoryError ignored) {}
 }
 void userCopy(String text) throws Exception {
  synchronized(localState) {
  long id=store.add("text",text,null);
  if(configured()&&enabled())localCopy(id,text,null,0,SystemClock.elapsedRealtime());
  }
 }
 private void localCopy(long localId,String text,String session,long captureId,long createdElapsed) throws Exception {
  lastLocalElapsed=Math.max(lastLocalElapsed,createdElapsed);
  long clock=journal.nextClock();JSONObject config=identity;
  journal.clipboard(clock,config.getString("id"));
  if(pinsOnly())return;
  if(text.getBytes(StandardCharsets.UTF_8).length>SyncCrypto.MAX_TEXT_BYTES){status("Saved locally · text exceeds sync limit");return;}
  String eventId=session==null?UUID.randomUUID().toString():UUID.nameUUIDFromBytes((session+":"+captureId).getBytes(StandardCharsets.UTF_8)).toString();
  JSONObject envelope;
  try { envelope=envelope(config,eventId,store.syncId(localId),"copy",clock,text); }
  catch(IllegalArgumentException tooLarge){status("Saved locally · text exceeds sync limit");return;}
  try { journal.enqueue(envelope,session,captureId,createdElapsed); }
  catch(SyncJournal.FullException full) { status("Saved locally · sync queue is full");return; }
  work.post(this::flush);
 }
 void localClipboardChanged(long createdElapsed) throws Exception {
  synchronized(localState) {
   if(!configured()||!enabled())return;
   lastLocalElapsed=Math.max(lastLocalElapsed,createdElapsed);
   journal.clipboard(journal.nextClock(),identity.getString("id"));
  }
 }
 void pin(ClipStore.Item item, boolean pinned, Result callback) {
  work.post(() -> {
   try {
    if(!shareable(item)) {
     synchronized(orderLock){store.setPinned(item.id,pinned);}result(callback,"",null);main.post(host::changed);return;
    }
    ClipStore.Item current=store.find(item.id);
    publishPin(item,pinned,current==null?item.label:current.label);
    flush();result(callback,"",null);main.post(host::changed);
   }catch(Exception e){result(callback,null,friendly(e));}
  });
 }
 /** Sends a shared pin's new name, or its removal, to every device. Other clips keep their names here. */
 void shareName(ClipStore.Item item, Result callback) {
  work.post(() -> {
   try {
    ClipStore.Item current=store.find(item.id);
    if(current!=null&&current.syncedPinned&&shareable(current)){publishPin(current,true,current.label==null?"":current.label);flush();}
    result(callback,"",null);main.post(host::changed);
   }catch(Exception e){result(callback,null,friendly(e));}
  });
 }
 private boolean shareable(ClipStore.Item item) {
  return configured()&&!"video".equals(item.kind)&&!("text".equals(item.kind)&&item.value.getBytes(StandardCharsets.UTF_8).length>SyncCrypto.MAX_TEXT_BYTES);
 }
 /** Queues a pin or unpin. A non-null {@code label} carries the clip's name ("" removes it on every
  * device); null leaves every device's name as it is, as older versions did. */
 private void publishPin(ClipStore.Item item,boolean pinned,String label) throws Exception {
  synchronized(localState) {
   String id=store.syncId(item.id);long clock=journal.nextClock();JSONObject config=identity;
   JSONObject payload=new JSONObject().put("text","image".equals(item.kind)?"":item.value).put("name",config.getString("name"));
   if(label!=null)payload.put("label",label);
   if("image".equals(item.kind))payload.put("image",!pinned&&item.image!=null?item.image:images.prepare(item,config));
   JSONObject event=envelope(config,UUID.randomUUID().toString(),id,pinned?"pin":"unpin",clock,payload);
   journal.enqueue(event,null,0);
   synchronized(orderLock) {
    applyPin(event,payload,true,false,-1);
    // A new pin sits at the top here; the group's order says so too, so a clip pinned again doesn't go back to
    // its old place on the other devices.
    if(pinned)shareOrder(store.sharedOrder(),false);
   }
  }
 }
 /** Moves a pin and shares the new order of shared pins with every device. {@code place} says where among the pins (top
  * first) it belongs, asked once nothing else can change them. Runs on the main thread, at the drop: the order is saved
  * (with its place in the send queue) first and the pins second, so whatever the sync thread handles next already knows
  * it, and a stop in between is put right at the next start. Sync being paused or offline only delays the sending. A
  * move among pins kept only on this phone sends nothing. When it can't be saved, nothing moves. */
 void movePin(long id,ToIntFunction<List<Long>> place) {
  long began=SystemClock.elapsedRealtime();
  synchronized(orderLock) {
   try {
    if(journal.orderPending())applyKnownOrder();
    int index=place.applyAsInt(store.pinIds());
    List<String> was=store.sharedOrder(),mine=store.sharedOrderAfterMove(id,index);
    boolean shared=!mine.equals(was);
    if(shared&&configured())shareOrder(mine,true);
    store.movePin(id,index);
    journal.orderApplied();
    // Only a move that changes the shared pins' order is a rearrangement the group's orders are weighed against.
    if(shared)lastMoveElapsed=SystemClock.elapsedRealtime();
   }catch(IllegalStateException e){throw e;}
   catch(Exception e){throw new IllegalStateException("Could not save the new order",e);}
  }
  Log.i(TAG,"pin moved and saved in "+(SystemClock.elapsedRealtime()-began)+" ms");
  work.post(this::flush);
 }
 void movePin(long id,int index) { movePin(id,pins->index); }
 /** Shares {@code mine}, this phone's order of shared pins, when it differs from the group's. {@code moved}: the pins
  * were rearranged here, so the order goes even before the group has one; a pin or rename only refreshes an order the
  * group already has, so an updated phone never replaces the first order (the creating phone's) by accident. */
 private void shareOrder(List<String> mine,boolean moved) throws Exception {
  synchronized(orderLock) {
   JSONObject group=journal.order();
   if(group==null&&!moved)return;
   if(group==null?mine.size()<2:sameOrder(mine,strings(group.getJSONArray("list"))))return;
   publishOrder(mine);
   // Called with the order the pins are in already, or are put in right after (a drop): see movePin.
   if(mine.equals(store.sharedOrder()))journal.orderApplied();
  }
 }
 /** Whether {@code mine} lists its pins in the order {@code group} names them (pins the group doesn't name, or
  * this phone doesn't have, aside: those must be told apart, so a pin the group lacks counts as a difference). */
 static boolean sameOrder(List<String> mine,List<String> group) {
  Set<String> have=new HashSet<>(mine);List<String> named=new ArrayList<>();
  for(String id:group)if(have.contains(id)&&!named.contains(id))named.add(id);
  return named.equals(mine);
 }
 static List<String> strings(JSONArray list) throws Exception {
  List<String> out=new ArrayList<>();for(int i=0;i<list.length();i++)out.add(list.getString(i));return out;
 }
 /** Queues {@code order} as the group's order (replacing any order still waiting to go) and keeps it as this
  * phone's known order, so its own echo and older orders change nothing. */
 private void publishOrder(List<String> order) throws Exception {
  synchronized(orderLock) {
   JSONObject config=identity;
   JSONArray list=new JSONArray();for(int i=0;i<Math.min(order.size(),SyncCrypto.MAX_ORDER);i++)list.put(order.get(i));
   JSONObject payload=new JSONObject().put("text","").put("name",config.getString("name")).put("order",list);
   journal.recordOrder(config.getString("id"),list,clock->envelope(config,UUID.randomUUID().toString(),config.getString("group"),"order",clock,payload));
   Log.i(TAG,"order shared: "+list.length()+" pins");
  }
 }
 /** A pin order from the group, received at {@code receivedAt} (elapsed time): kept and applied when it is newer than
  * the one this phone knows. */
 private void receivedOrder(JSONObject event,JSONObject payload,long receivedAt) throws Exception {
  long clock=event.getLong("clock");String origin=event.getString("origin");
  synchronized(orderLock) {
   JSONObject old=journal.order();
   boolean newer=old==null||SyncPolicy.newerOrder(clock,origin,old.getLong("clock"),old.getString("origin"));
   if(newer) {
    journal.observe(clock);
    // This order had already reached the phone when a pin was dropped here, and only waited for this thread: the drop is
    // the later rearrangement, so it is put above this order. One that arrives after the drop goes by the group's clock.
    boolean droppedSince=lastMoveElapsed>0&&receivedAt<=lastMoveElapsed;
    List<String> mine=store.sharedOrder();
    // One save either way, so a stop here leaves the drop's order or the arrived one, never a lost drop.
    if(droppedSince&&!sameOrder(mine,strings(payload.getJSONArray("order")))){publishOrder(mine);journal.orderApplied();work.post(this::flush);}
    else journal.order(new JSONObject().put("clock",clock).put("origin",origin).put("list",payload.getJSONArray("order")));
   }
   // An order that isn't newer changes nothing, unless the known one was saved and never applied (the app stopped).
   boolean moved=(newer||journal.orderPending())&&applyKnownOrder();
   Log.i(TAG,"order received: clock "+clock+(newer?"":" (kept)")+(moved?", pins moved":", already in order"));
  }
 }
 /** Puts the pins in the order this phone knows; true when one moved. */
 private boolean applyKnownOrder() throws Exception {
  synchronized(orderLock) {
   JSONObject known=journal.order();
   boolean moved=known!=null&&store.applyGroupOrder(strings(known.getJSONArray("list")),newestPinFirst());
   journal.orderApplied();
   return moved;
  }
 }
 /** Sends names given before names synced (or replaced by an older version's pin) once the group's
  * pins have arrived. A pin whose latest version already carries a name is left alone. */
 private void shareMissingNames() {
  if(!configured()||!enabled())return;
  for(ClipStore.Item item:store.snapshot()) {
   if(!item.syncedPinned||item.label==null||item.syncId==null)continue;
   JSONObject version=journal.pin(item.syncId);
   if(version==null||version.optBoolean("named"))continue;
   try{publishPin(item,true,item.label);}catch(Exception skipped){/* Retried on the next connection. */}
  }
 }
 /** The name a pin event carries: null when it carries none, "" to remove it, else at most 60 characters. */
 static String receivedLabel(JSONObject payload) {
  if(!payload.has("label"))return null;
  String value=payload.optString("label").strip();
  if(value.length()>60)value=value.substring(0,Character.isHighSurrogate(value.charAt(59))?59:60).strip();
  return value;
 }
 private JSONObject envelope(JSONObject config,String id,String clip,String kind,long clock,String text) throws Exception {
  return envelope(config,id,clip,kind,clock,new JSONObject().put("text",text).put("name",config.getString("name")));
 }
 private JSONObject envelope(JSONObject config,String id,String clip,String kind,long clock,JSONObject payload) throws Exception {
  JSONObject header=new JSONObject().put("v",1).put("group",config.getString("group")).put("origin",config.getString("id"))
   .put("id",id).put("clip",clip).put("kind",kind).put("clock",clock);
  if(payload.has("image"))header.put("v",2).put("blob",payload.getJSONObject("image").getString("blob"));
  if(payload.has("video"))header.put("v",3).put("blob",payload.getJSONObject("video").getString("blob"));
  if(payload.has("order"))header.put("v",4);
  return SyncCrypto.seal(SyncCrypto.decode(config.getString("key")),header,payload);
 }
 /** {@code arrange}: a pin from the group takes its place in the group's order (a pin made here stays on top).
  * {@code copiedAt}: the relay's time of the event (0 when it gave none); below 0 for one made on this phone. */
 private void applyPin(JSONObject event,JSONObject payload,boolean local,boolean arrange,long copiedAt) throws Exception {
  String clip=event.getString("clip"),origin=event.getString("origin");long clock=event.getLong("clock");boolean pinned="pin".equals(event.getString("kind"));
  JSONObject old=journal.pin(clip);String label=receivedLabel(payload);
  if(old!=null && !SyncPolicy.newerPin(clock,pinned,origin,old.getLong("clock"),old.getBoolean("pinned"),old.getString("origin"))) {
   // The same version, saved before names synced: take only the name it carries.
   if(!old.has("named")&&clock==old.getLong("clock")&&pinned==old.getBoolean("pinned")&&origin.equals(old.getString("origin"))) {
    if(label!=null)store.syncedLabel(clip,label);
    journal.pin(clip,old.put("named",label!=null));
   }
   return;
  }
  synchronized(orderLock) {
   if(payload.has("image"))store.syncedImagePin(clip,payload.getJSONObject("image"),images.filename(payload.getJSONObject("image")),payload.optString("name","Another device"),pinned,local,label,copiedAt);
   else store.syncedPin(clip,payload.getString("text"),payload.optString("name","Another phone"),pinned,local,label,copiedAt);
   journal.pin(clip,new JSONObject().put("clock",clock).put("pinned",pinned).put("origin",origin).put("named",label!=null));
   if(arrange&&pinned)applyKnownOrder();
  }
 }
 /** Shared pins the group's order doesn't name yet: the newest pin first, by its group clock, ties by device id. */
 private Comparator<String> newestPinFirst() {
  return (a,b)->{
   JSONObject x=journal.pin(a),y=journal.pin(b);
   long cx=x==null?0:x.optLong("clock"),cy=y==null?0:y.optLong("clock");
   if(cx!=cy)return Long.compare(cy,cx);
   return (y==null?"":y.optString("origin")).compareTo(x==null?"":x.optString("origin"));
  };
 }
 private void disconnect() {
  generation++;ready=false;work.removeCallbacks(reconnect);
  if(socket!=null){socket.cancel();socket=null;}
 }
 private void connect() {
  if(stopped||socket!=null)return;
  if(identity!=null&&identity.optBoolean("pending")) {
   try {
    JSONObject reply;
    try { reply=execute(request(identity,"/v1/devices").get().build()); }
    catch(Exception incomplete) {
     if(!identity.has("previous"))throw incomplete;
     JSONObject body=new JSONObject().put("id",identity.getString("id")).put("name",identity.getString("name"))
      .put("token",identity.getString("token")).put("group",identity.getString("group"));
     reply=post(identity.getJSONObject("previous"),"/v1/reset",body);
    }
    if(identity.has("previous"))store.detachSync();
    finishPair(identity,reply);return;
   }catch(Exception ignored){/* User can retry the original setup without losing its device keys. */}
  }
  if(!configured()){status(identity==null?"Pair devices to start":"Finish device setup");return;}
  if(!enabled()){status("Sync paused");return;}
  final int attempt=++generation;status("Connecting to your devices…");
  sessionStarted=SystemClock.elapsedRealtime();serverAnchor=0;
  try {
   // Once after names began to sync, ask for every pin again so names sent while this phone ran an
   // older version arrive before it shares its own.
   long after=prefs.getBoolean("namesResynced",false)?journal.cursor():0;
   Request request=request(identity,"/v1/socket?images=1&videos=1&order=1&deletes=1&after="+after).build();
   socket=http.newWebSocket(request,new WebSocketListener(){
    @Override public void onMessage(WebSocket ws,String text){long receivedAt=SystemClock.elapsedRealtime();work.post(()->{
     if(attempt!=generation||stopped)return;
     try{message(new JSONObject(text),receivedAt);}catch(Exception e){status("Sync needs attention · message could not be saved");retry(attempt);}
    });}
    @Override public void onFailure(WebSocket ws,Throwable error,Response response){work.post(()->{
     if(attempt!=generation)return;
     if(response!=null && (response.code()==401||response.code()==403)){disconnect();needsPairing=true;status("Pairing is no longer authorized");return;}
     status("Waiting for connection");retry(attempt);
    });}
    @Override public void onClosed(WebSocket ws,int code,String reason){work.post(()->retry(attempt));}
    @Override public void onClosing(WebSocket ws,int code,String reason){ws.close(code,reason);work.post(()->retry(attempt));}
   });
  }catch(Exception e){status("Connection needs attention");retry(attempt);}
 }
 private void retry(int attempt) {
  if(attempt!=generation||stopped)return;disconnect();
  if(enabled())work.postDelayed(reconnect,Math.min(60_000,1000L<<Math.min(failures++,6)));
 }
 private void message(JSONObject message,long receivedAt) throws Exception {
  String type=message.getString("type");
  if("devices".equals(type)){devices=message.getJSONArray("devices");if(ready&&status.startsWith("Connected"))status(connectedStatus());else main.post(host::changed);return;}
  if("ready".equals(type)){journal.cursor(message.getLong("head"));serverAnchor=message.optLong("serverTime");ready=true;failures=0;status(connectedStatus());shareMissingNames();prefs.edit().putBoolean("namesResynced",true).apply();relayOrder=message.optInt("order")==1;seedOrder();flush();acknowledge();videos.kick();return;}
  if("batch".equals(type)||"snapshot".equals(type)) {
   JSONArray list=message.getJSONArray("events");
   for(int i=0;i<list.length();i++)receive(list.getJSONObject(i),false,"snapshot".equals(type),receivedAt);
   return;
  }
  if("event".equals(type)){receive(message,ready&&message.optBoolean("live")&&SystemClock.elapsedRealtime()-receivedAt<=SyncPolicy.LIVE_MILLIS
   &&SyncPolicy.liveFromRelay(message.optLong("sentAt"),serverAnchor,sessionStarted,SystemClock.elapsedRealtime()),false,receivedAt);acknowledge();}
 }
 /** The group's first pin order is the creating phone's (Rohit's Pixel): it shares its order once the relay says it
  * keeps orders and has none (any saved order arrived just before "ready"). Other devices never start one by
  * themselves; they wait for it, or for a rearrangement. */
 private void seedOrder() {
  try {synchronized(orderLock) {
   if(journal.orderPending())applyKnownOrder();
   if(journal.order()!=null)return;
   if(!relayOrder)return;
   if(!owner()){Log.i(TAG,"order: waiting for the group's order (not the creating phone)");return;}
   List<String> mine=store.sharedOrder();
   if(mine.isEmpty())return;
   publishOrder(mine);journal.orderApplied();Log.i(TAG,"order: first order shared by the creating phone");
  }}catch(Exception e){Log.w(TAG,"order not seeded",e);}
 }
 private String connectedStatus(){int count=devices.length();return "Connected · "+count+(count==1?" device":" devices");}

 void resetPairing(Result callback) {
  work.post(() -> {
   try {
    if(identity==null||!identity.optBoolean("owner"))throw new IllegalArgumentException("Reset pairing from the phone that created the clipboard");
    JSONObject previous=identity.has("previous")?identity.getJSONObject("previous"):new JSONObject(identity.toString());
    JSONObject next=identity.has("previous")?identity:new JSONObject().put("url",previous.getString("url"))
     .put("id",previous.getString("id")).put("name",previous.getString("name")).put("owner",true)
     .put("group",UUID.randomUUID().toString()).put("token",SyncCrypto.token()).put("key",SyncCrypto.token()).put("pending",true).put("previous",previous);
    disconnect();synchronized(localState){vault.save(next);identity=next;}
    JSONObject body=new JSONObject().put("id",next.getString("id")).put("name",next.getString("name")).put("token",next.getString("token")).put("group",next.getString("group"));
    JSONObject reply;
    try{reply=execute(request(next,"/v1/devices").get().build());}
    catch(Exception ignored){reply=post(previous,"/v1/reset",body);}
    store.detachSync();videos.reset();finishPair(next,reply);result(callback,"Pairing reset · add your remaining devices again",null);
   }catch(Exception e){status("Pairing reset needs attention");result(callback,null,friendly(e));}
  });
 }
 void pairAgain(Result callback) {
  work.post(() -> {
   try {
    if(!needsPairing)throw new IllegalArgumentException("This phone is still paired");
    disconnect();
    synchronized(localState) {synchronized(orderLock) {
     store.detachSync();videos.reset();journal.reset();vault.clear();identity=null;needsPairing=false;devices=new JSONArray();
     prefs.edit().putBoolean("enabled",false).apply();
    }}
    status("Pair devices to start");result(callback,"Saved clips kept · pair this phone again",null);
   }catch(Exception e){result(callback,null,friendly(e));}
  });
 }
 private void receive(JSONObject message,boolean live,boolean snapshot,long receivedAt) throws Exception {
  long seq=message.getLong("seq");if(!snapshot&&seq<=journal.cursor())return;
  JSONObject event=message.getJSONObject("envelope"),config=identity;
  if(!config.getString("group").equals(event.getString("group")))throw new IOException("Wrong clipboard group");
  JSONObject payload=SyncCrypto.open(SyncCrypto.decode(config.getString("key")),event);
  long clock=event.getLong("clock");journal.observe(clock);
  String origin=event.getString("origin"),kind=event.getString("kind"),text=payload.getString("text");
  boolean available=true;JSONObject image=payload.optJSONObject("image");
  boolean remoteCopy="copy".equals(kind)&&!origin.equals(config.getString("id"))&&!pinsOnly();
  if(payload.has("video")) {
   // A recording moves on its own queue; the clipboard itself is left alone.
   if(remoteCopy&&enabled()&&identity==config)videos.received(event,payload);
   if(!snapshot)journal.cursor(seq);
   main.post(host::changed);return;
  }
  if("order".equals(kind)) {
   if(enabled()&&identity==config)receivedOrder(event,payload,receivedAt);
   if(!snapshot)journal.cursor(seq);
   main.post(host::changed);return;
  }
  if("delete".equals(kind)) {
   // Deleted on every device (from the website). Pins stay, and so does the phone's current clipboard.
   if(enabled()&&identity==config) {
    int gone=store.deleteEverywhere(event.getString("clip"),text,payload.has("sha256")?payload.getString("sha256"):null,message.optLong("time"));
    Log.i(TAG,"deleted everywhere: "+gone+" clip(s) left this phone");
   }
   if(!snapshot)journal.cursor(seq);
   main.post(host::changed);return;
  }
  JSONObject old=journal.pin(event.getString("clip"));
  boolean newPin="pin".equals(kind)&&(old==null||SyncPolicy.newerPin(clock,true,origin,old.getLong("clock"),old.getBoolean("pinned"),old.getString("origin")));
  if(image!=null&&(remoteCopy||newPin))available=downloadImage(config,image);
  if(stopped||!enabled()||identity!=config)return;
  if(image!=null&&live)live=SyncPolicy.liveFromRelay(message.optLong("sentAt"),serverAnchor,sessionStarted,SystemClock.elapsedRealtime());
  long relayTime=message.optLong("time");
  if(!"copy".equals(kind))applyPin(event,payload,origin.equals(config.getString("id")),true,relayTime);
  else if(remoteCopy) {
   if(image!=null)store.addSyncedImage(event.getString("clip"),image,images.filename(image),payload.optString("name","Another device"),relayTime);
   else store.addSynced(event.getString("clip"),text,payload.optString("name","Another phone"),relayTime);
   synchronized(localState) {
   boolean unlocked=canPaste.getAsBoolean();
   if(available&&SyncPolicy.shouldApply(live,unlocked,clock,origin,journal.clipboardClock(),journal.clipboardOrigin(),lastLocalElapsed,SystemClock.elapsedRealtime())) {
    if(image==null?host.writeRemote(text):host.writeRemoteImage(images.file(image),image.getString("mime"))){journal.clipboard(clock,origin);status("Ready to paste · from "+payload.optString("name","another phone"));}
    else status("Received · clipboard capture is unavailable or busy");
   } else if(!available)status("Image unavailable on this phone · other copies still sync");
   else if(!live)status("History caught up · current clipboard kept");
   }
  }
  if(!snapshot)journal.cursor(seq);
  main.post(host::changed);
 }
 private boolean downloadImage(JSONObject config,JSONObject image) throws Exception {
  if(images.contains(image))return true;
  status("Receiving image…");
  byte[] encrypted;
  try(Response response=http.newCall(request(config,"/v1/images/"+image.getString("blob")).get().build()).execute()) {
   if(response.code()==404)return false;
   if(!response.isSuccessful()||response.body()==null)throw new RelayException(response.code(),"image_download");
   try(InputStream in=response.body().byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
    byte[] buffer=new byte[65536];int limit=image.getInt("size")+28;
    for(int n;(n=in.read(buffer))!=-1;){if(n>limit-out.size())return false;out.write(buffer,0,n);}
    encrypted=out.toByteArray();
   }
  }
  // Bytes that fail authentication or decoding never will. Treat them like an expired image so
  // the event still advances the cursor instead of replaying on every reconnect.
  byte[] plain;
  try{plain=SyncCrypto.openImage(SyncCrypto.decode(config.getString("key")),config.getString("group"),image,encrypted);SyncImages.verify(image,plain);}
  catch(java.security.GeneralSecurityException|IllegalArgumentException invalid){return false;}
  images.save(image,plain);return true;
 }
 private void uploadImage(JSONObject config,JSONObject event) throws Exception {
  if(event.optInt("v")!=2||"unpin".equals(event.getString("kind")))return;
  String blob=event.getString("blob"),path="/v1/images/"+blob;
  try(Response response=http.newCall(request(config,path).head().build()).execute()) {
   if(response.isSuccessful())return;
   if(response.code()!=404)throw new RelayException(response.code(),"image_upload");
  }
  File file=images.encrypted(config,blob);
  if(!file.isFile())images.queue(SyncCrypto.open(SyncCrypto.decode(config.getString("key")),event).getJSONObject("image"),config);
  status("Sending image…");
  try{execute(request(config,path).put(RequestBody.create(file,MediaType.get("application/octet-stream"))).build());}
  catch(RelayException e){
   if(e.code==409)try(Response head=http.newCall(request(config,path).head().build()).execute()){if(head.isSuccessful())return;}
   throw e;
  }
 }
 private void acknowledge() {
  try{post(identity,"/v1/ack",new JSONObject().put("cursor",journal.cursor()));}catch(Exception ignored){/* Cursor is durable and will be acknowledged after reconnect. */}
 }
 private void flush() {
  if(stopped||!ready||flushing||!enabled()||!configured())return;flushing=true;
  try {
   JSONArray pending=journal.outbox();int blocked=0;
   for(int i=0;i<pending.length();i++) {
    if(stopped||!enabled())break;
    JSONObject item=pending.getJSONObject(i),event=item.getJSONObject("envelope");
    try{
     uploadImage(identity,event);
     post(identity,"/v1/events",new JSONObject().put("envelope",event).put("live",journal.isFresh(item)));
     journal.sent(event.getString("id"));
    }catch(Exception e){
     // An order the relay refuses will never go (a relay without orders): drop it, the copies behind it still go.
     if(event.optInt("v")==4&&e instanceof RelayException&&((RelayException)e).code==400){journal.sent(event.getString("id"));continue;}
     if(event.optInt("v")!=2 || e instanceof RelayException && (((RelayException)e).code==401||((RelayException)e).code==403))throw e;
     blocked++;
    }
   }
   synchronized(localState){images.clean(identity,journal.outbox());}
   if(blocked>0){status("Connected · "+blocked+" image changes queued; text still syncs");work.removeCallbacks(imageRetry);work.postDelayed(imageRetry,60_000);}
   else if(pending.length()>0)status("Sent to your devices");
  }catch(Exception e){status("Queued · waiting for connection");retry(generation);}
  finally{flushing=false;}
 }
 private static String friendly(Exception e) {
  if(e instanceof IllegalArgumentException)return e.getMessage();
  String value=e.getMessage();
  if(value!=null&&value.startsWith("Relay "))return value;
  return "Couldn't complete this step. Your local clips are safe; try again.";
 }
}
