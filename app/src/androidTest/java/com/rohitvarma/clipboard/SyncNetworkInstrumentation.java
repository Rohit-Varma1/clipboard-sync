package com.rohitvarma.clipboard;

import android.app.Instrumentation;
import android.content.*;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Three isolated Android clients against a local relay. Does not read or alter real history,
 * pairing, system clipboard, or settings. ADB reverse supplies only a localhost test endpoint. */
public class SyncNetworkInstrumentation extends Instrumentation {
 private int checks;
 private final List<SyncEngine> engines = new ArrayList<>();
 private final List<File> roots = new ArrayList<>();
 private final List<String> preferenceNames = new ArrayList<>();
 private static final class Host implements SyncEngine.Host {
  final AtomicReference<String> clipboard = new AtomicReference<>("Original local copy");
  final AtomicReference<String> image = new AtomicReference<>("");
  final AtomicInteger writes = new AtomicInteger(); volatile boolean available = true, unlocked = true;
  public void changed() {}
  public boolean writeRemote(String text) { if(!available)return false; clipboard.set(text);writes.incrementAndGet();return true; }
  public boolean writeRemoteImage(File file,String mime) throws Exception {if(!available)return false;image.set(SyncCrypto.sha256(Files.readAllBytes(file.toPath())));writes.incrementAndGet();return true;}
 }
 private Context isolated(String name) {
  File root = new File(getTargetContext().getCacheDir(), "sync-network-" + name + "-" + System.nanoTime());root.mkdirs();roots.add(root);
  String prefix = root.getName();
  return new ContextWrapper(getTargetContext()) {
   @Override public Context getApplicationContext() { return this; }
   @Override public File getFilesDir() { return root; }
   @Override public SharedPreferences getSharedPreferences(String name,int mode) {
    String full=prefix+"-"+name;preferenceNames.add(full);return super.getSharedPreferences(full,mode);
   }
  };
 }
 private SyncEngine engine(Context context,ClipStore store,Host host) throws Exception { SyncEngine e=new SyncEngine(context,store,host,()->host.unlocked);engines.add(e);return e; }
 private interface Async { void run(SyncEngine.Result result); }
 private String await(Async task) throws Exception {
  CountDownLatch latch=new CountDownLatch(1);AtomicReference<String> value=new AtomicReference<>(),error=new AtomicReference<>();
  task.run((v,e)->{value.set(v);error.set(e);latch.countDown();});
  if(!latch.await(25,TimeUnit.SECONDS))throw new AssertionError("Operation timed out");
  if(error.get()!=null)throw new AssertionError(error.get());return value.get();
 }
 private void until(BooleanSupplier condition,String label) throws Exception {
  long end=System.currentTimeMillis()+15000;while(!condition.getAsBoolean()){if(System.currentTimeMillis()>end)throw new AssertionError(label);Thread.sleep(30);}checks++;
 }
 private void check(boolean value,String label){if(!value)throw new AssertionError(label);checks++;}
 /** Holds the phone's sync thread, as an image transfer does, until released. */
 private static CountDownLatch hold(SyncEngine engine) throws Exception {
  java.lang.reflect.Field field=SyncEngine.class.getDeclaredField("work");field.setAccessible(true);
  CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
  ((android.os.Handler)field.get(engine)).post(()->{held.countDown();try{release.await(20,TimeUnit.SECONDS);}catch(InterruptedException ignored){}});
  held.await(10,TimeUnit.SECONDS);return release;
 }
 /** Drops the top pin at {@code to}, as the panel does; returns the arrangement the person sees. */
 private static List<String> drop(SyncEngine engine,ClipStore store,int to) {
  engine.movePin(item(store,sharedValues(store).get(0)).id,to);return sharedValues(store);
 }
 private final List<String> dropFailures=new ArrayList<>();
 private long slowestDrop;
 private void settles(String label,List<String> wanted,ClipStore sa,ClipStore sc,ClipStore sb) throws Exception {
  long end=System.currentTimeMillis()+6000;
  while(System.currentTimeMillis()<end&&!(sharedValues(sa).equals(wanted)&&sameEverywhere(sa,sc,sb)))Thread.sleep(30);
  Thread.sleep(300);
  if(sharedValues(sa).equals(wanted)&&sameEverywhere(sa,sc,sb)){checks++;return;}
  dropFailures.add(label+": wanted "+wanted+" A="+sharedValues(sa)+" C="+sharedValues(sc)+" B="+sharedValues(sb));
 }
 /** A dropped pin never snaps back, whatever reaches the phone between the drop and its sending. */
 private void dropChecks(SyncEngine a,ClipStore sa,Context ca,SyncEngine c,ClipStore sc,Context cc,ClipStore sb) throws Exception {
  // An older order comes back: the phone's own last one, waiting behind a busy sync thread.
  CountDownLatch go=hold(a);JSONObject known=journalOrder(ca);
  java.lang.reflect.Method received=SyncEngine.class.getDeclaredMethod("receivedOrder",JSONObject.class,JSONObject.class,long.class);received.setAccessible(true);
  java.lang.reflect.Field work=SyncEngine.class.getDeclaredField("work");work.setAccessible(true);
  ((android.os.Handler)work.get(a)).post(()->{try{received.invoke(a,new JSONObject().put("clock",known.getLong("clock")).put("origin",known.getString("origin")),new JSONObject().put("order",known.getJSONArray("list")),0L);}catch(Exception e){throw new RuntimeException(e);}});
  List<String> wanted=drop(a,sa,2);go.countDown();
  settles("An older order behind the drop",wanted,sa,sc,sb);
  // A newer order from another phone is waiting when the pin is dropped: the drop came later, so it wins.
  go=hold(a);drop(c,sc,3);until(()->c.pending()==0,"Other phone's order sent");Thread.sleep(500);
  wanted=drop(a,sa,1);go.countDown();
  settles("Another phone's newer order behind the drop",wanted,sa,sc,sb);
  // A rename from another phone is waiting.
  go=hold(a);ClipStore.Item renamed=item(sc,sharedValues(sc).get(3));sc.setLabel(renamed.id,"Renamed while dropping");await(done->c.shareName(sc.find(renamed.id),done));Thread.sleep(500);
  wanted=drop(a,sa,2);go.countDown();
  settles("A rename behind the drop",wanted,sa,sc,sb);
  // A new pin from another phone is waiting: it goes on top, the dropped pin keeps its place among the rest.
  c.userCopy("DROP new pin "+System.nanoTime());Thread.sleep(50);ClipStore.Item fresh=sc.snapshot().stream().filter(i->!i.pinned&&i.value!=null&&i.value.startsWith("DROP new pin")).findFirst().get();
  go=hold(a);await(done->c.pin(fresh,true,done));Thread.sleep(500);
  List<String> rest=drop(a,sa,2);go.countDown();wanted=new ArrayList<>(rest);wanted.add(0,fresh.value);
  settles("A new pin behind the drop",wanted,sa,sc,sb);
  // An order that had reached the phone before the drop is handled only after the drop was sent: the drop goes again.
  wanted=drop(a,sa,2);settles("Drop before the late order",wanted,sa,sc,sb);JSONObject sentOrder=journalOrder(ca);long lateClock=sentOrder.getLong("clock")+5;
  org.json.JSONArray reversed=new org.json.JSONArray();for(int i=sentOrder.getJSONArray("list").length()-1;i>=0;i--)reversed.put(sentOrder.getJSONArray("list").getString(i));
  ((android.os.Handler)work.get(a)).post(()->{try{received.invoke(a,new JSONObject().put("clock",lateClock).put("origin",c.deviceId()),new JSONObject().put("order",reversed),0L);}catch(Exception e){throw new RuntimeException(e);}});
  long sentBy=System.currentTimeMillis()+5000;while(System.currentTimeMillis()<sentBy&&(journalOrder(cc)==null||journalOrder(cc).getLong("clock")<=lateClock))Thread.sleep(30);
  if(journalOrder(cc).getLong("clock")<=lateClock||a.pending()!=0)dropFailures.add("A drop put above a late order is never sent");else checks++;
  settles("A late order handled after the drop was sent",wanted,sa,sc,sb);
  // Two drops in quick succession while the thread is busy.
  go=hold(a);drop(a,sa,2);wanted=drop(a,sa,3);go.countDown();
  settles("Two quick drops",wanted,sa,sc,sb);
  // The drop itself is quick however long the sync thread is held.
  go=hold(a);long began=SystemClock.elapsedRealtimeNanos();wanted=drop(a,sa,1);slowestDrop=Math.max(slowestDrop,SystemClock.elapsedRealtimeNanos()-began);go.countDown();
  check(slowestDrop<1_000_000_000L,"A drop does not wait for the sync thread");
  settles("A drop while the sync thread is busy",wanted,sa,sc,sb);
  // Rearranged while sync is paused: kept, and sent on resume.
  a.options(false,false);Thread.sleep(400);wanted=drop(a,sa,2);Thread.sleep(400);a.options(true,false);
  settles("Rearranged while paused",wanted,sa,sc,sb);
  // Another phone's newer order is waiting while only a pin of this phone's own is moved: that order still applies.
  long own=sa.add("text","DROP own pin",null);sa.setPinned(own,true);
  go=hold(a);wanted=drop(c,sc,3);until(()->c.pending()==0,"Other phone's order sent");Thread.sleep(500);
  a.movePin(own,sa.pinIds().size()-1);go.countDown();
  settles("A move of an own pin in front of a waiting order",wanted,sa,sc,sb);
  // Rearranged while paused, then later (twice, so later by the group's clock too) on another phone: the later one wins.
  a.options(false,false);Thread.sleep(400);drop(a,sa,2);Thread.sleep(300);drop(c,sc,3);wanted=drop(c,sc,1);until(()->c.pending()==0,"The other phone's later order sent");Thread.sleep(400);a.options(true,false);
  settles("Another phone rearranged after a paused move",wanted,sa,sc,sb);
  // A pin dropped under another one stays under it when a new pin lands on top during the drag.
  List<Long> drawn=sa.pinIds();long moving=item(sa,sharedValues(sa).get(3)).id;
  c.userCopy("DROP mid-drag "+System.nanoTime());Thread.sleep(50);ClipStore.Item midDrag=sc.snapshot().stream().filter(i->!i.pinned&&i.value!=null&&i.value.startsWith("DROP mid-drag")).findFirst().get();
  List<String> seen=sharedValues(sa);await(done->c.pin(midDrag,true,done));until(()->sharedValues(sa).contains(midDrag.value),"The mid-drag pin arrives");
  a.movePin(moving,now->PinReorder.place(drawn,moving,1,now));
  wanted=new ArrayList<>(seen);wanted.add(1,wanted.remove(3));wanted.add(0,midDrag.value);
  settles("A pin landing on top during the drag",wanted,sa,sc,sb);
  if(!dropFailures.isEmpty())throw new AssertionError(dropFailures.size()+" drop checks failed: "+String.join(" || ",dropFailures));
 }
 /** Shared pins top first, by their text (an image by its checksum). */
 private static List<String> sharedValues(ClipStore store){List<String> out=new ArrayList<>();for(ClipStore.Item i:store.snapshot())if(i.pinned&&i.syncedPinned)out.add(i.image!=null?i.image.optString("sha256"):i.value);return out;}
 private static List<String> pinValues(ClipStore store){List<String> out=new ArrayList<>();for(ClipStore.Item i:store.snapshot())if(i.pinned)out.add(i.image!=null?i.image.optString("sha256"):i.value);return out;}
 private static String last(List<String> list){return list.get(list.size()-1);}
 private static ClipStore.Item item(ClipStore store,String value){for(ClipStore.Item i:store.snapshot())if(value.equals(i.value))return i;throw new AssertionError("No clip "+value);}
 /** The three phones show the same shared pins in the same order. Each is read through its engine's own store: a second
  * store reading the file while the engine writes it makes Android's AtomicFile drop that write (a test-only hazard;
  * the app keeps one store). */
 private static boolean sameEverywhere(ClipStore a,ClipStore c,ClipStore b){List<String> order=sharedValues(a);return !order.isEmpty()&&order.equals(sharedValues(c))&&order.equals(sharedValues(b));}
 private static JSONObject journalOrder(Context context){
  try{return new JSONObject(new String(Files.readAllBytes(new File(context.getFilesDir(),"sync-journal.json").toPath()),java.nio.charset.StandardCharsets.UTF_8)).optJSONObject("order");}
  catch(Exception unreadable){return null;}
 }
 private static String pinVersion(Context context,String clip){
  try{return String.valueOf(new JSONObject(new String(Files.readAllBytes(new File(context.getFilesDir(),"sync-journal.json").toPath()),java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("pins").optJSONObject(clip));}
  catch(Exception unreadable){return "unreadable";}
 }
 private static boolean orderFrom(Context context,String origin){JSONObject order=journalOrder(context);return order!=null&&origin.equals(order.optString("origin"));}
 private static boolean named(ClipStore store,String label){return store.snapshot().stream().anyMatch(i->i.syncedPinned&&java.util.Objects.equals(i.label,label));}
 private ClipStore.Item image(ClipStore store,int color) throws Exception {
  android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(4,3,android.graphics.Bitmap.Config.ARGB_8888);bitmap.eraseColor(color);
  File file=new File(store.imageDir(),UUID.randomUUID()+".png");try(FileOutputStream out=new FileOutputStream(file)){bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}finally{bitmap.recycle();}
  return store.find(store.add("image","image/png",file.getName()));
 }
 @Override public void onCreate(Bundle arguments){super.onCreate(arguments);start();}
 @Override public void onStart(){
  Bundle result=new Bundle();File configFile=new File(getTargetContext().getCacheDir(),"sync-network-test.json");
  try {
   JSONObject config=new JSONObject(new String(Files.readAllBytes(configFile.toPath()),java.nio.charset.StandardCharsets.UTF_8));configFile.delete();
   String url=config.getString("url");if(!url.startsWith("http://127.0.0.1:"))throw new AssertionError("Only a local test relay is allowed");
   Context ca=isolated("a"),cb=isolated("b"),cc=isolated("c");ClipStore sa=new ClipStore(ca),sb=new ClipStore(cb),sc=new ClipStore(cc);
   Host ha=new Host(),hb=new Host(),hc=new Host();SyncEngine a=engine(ca,sa,ha),b=engine(cb,sb,hb),c=engine(cc,sc,hc);
   await(done->a.create(url,config.optString("setup"),"Android Pixel test",done));
   String inviteB=await(a::invite);await(done->b.join(inviteB,"Android Fold test",done));
   String inviteC=await(a::invite);await(done->c.join(inviteC,"Android Oppo test",done));
   until(()->b.status().startsWith("Connected")&&c.status().startsWith("Connected"),"All three clients connect");
   a.userCopy("SYNC_TEST first\nनमस्ते 🌍");
   until(()->hb.clipboard.get().equals("SYNC_TEST first\nनमस्ते 🌍")&&hc.clipboard.get().equals(hb.clipboard.get()),"Exact Unicode copy reaches both phones");
   int firstWrites=hb.writes.get();Thread.sleep(1700);a.userCopy("SYNC_TEST first\nनमस्ते 🌍");
   until(()->hb.writes.get()==firstWrites+1,"Intentional identical copy syncs again");Thread.sleep(300);
   check(hb.writes.get()==firstWrites+1,"Remote writes do not loop");
   ClipStore.Item first=sb.snapshot().stream().filter(i->i.value.startsWith("SYNC_TEST first")).findFirst().get();
   await(done->b.pin(first,true,done));until(()->sa.snapshot().stream().anyMatch(i->i.syncedPinned)&&sc.snapshot().stream().anyMatch(i->i.syncedPinned),"Pin on receiving phone reaches the group");
   ClipStore.Item firstOnC=sc.snapshot().stream().filter(i->i.syncedPinned).findFirst().get();
   sc.setLabel(firstOnC.id,"Greeting 🌍");await(done->c.shareName(sc.find(firstOnC.id),done));
   until(()->named(sa,"Greeting 🌍")&&named(sb,"Greeting 🌍"),"A shared pin's name reaches every phone");
   sa.setLabel(sa.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,null);
   await(done->a.shareName(sa.snapshot().stream().filter(i->i.syncedPinned).findFirst().get(),done));
   until(()->named(sb,null)&&named(sc,null),"Removing a shared pin's name removes it everywhere");
   // A name given before names synced goes out when the phone next connects; unnamed pin changes keep names.
   sb.setLabel(sb.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,"Old name");
   await(done->b.pin(sb.snapshot().stream().filter(i->i.syncedPinned).findFirst().get(),true,done));
   until(()->named(sa,"Old name")&&named(sc,"Old name"),"Pinning a named clip carries its name");
   sa.setLabel(sa.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,"Name before sync");
   sc.setLabel(sc.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,null);
   await(done->c.pin(sc.snapshot().stream().filter(i->i.syncedPinned).findFirst().get(),true,done));Thread.sleep(500);
   check(named(sa,"Name before sync")&&named(sb,"Old name"),"A pin change without a name keeps every phone's name");
   // The first pin order is the creating phone's own arrangement (Rohit's Pixel), even where the other phones list
   // the pins differently: here the other phones pin two clips and the creating phone moves its oldest pin to the top
   // on its own, as an older version would have.
   b.userCopy("SEED x");until(()->sb.snapshot().stream().anyMatch(i->"SEED x".equals(i.value))&&b.pending()==0,"Seed copy saved");
   await(done->b.pin(item(sb,"SEED x"),true,done));Thread.sleep(30);
   c.userCopy("SEED y");until(()->sc.snapshot().stream().anyMatch(i->"SEED y".equals(i.value))&&c.pending()==0,"Seed copy saved");
   await(done->c.pin(item(sc,"SEED y"),true,done));
   until(()->sharedValues(sa).size()==3&&sharedValues(sb).size()==3&&sharedValues(sc).size()==3,"Seed pins reach every phone");
   check(journalOrder(ca)==null&&journalOrder(cb)==null&&journalOrder(cc)==null,"No phone starts a pin order by pinning");
   String oldest=last(sharedValues(sa));sa.movePin(item(sa,oldest).id,0);
   List<String> arranged=sharedValues(sa);
   check(arranged.get(0).equals(oldest)&&!arranged.equals(sharedValues(sb)),"The creating phone's own arrangement differs from the others'");
   a.options(true,false);until(()->named(sb,"Name before sync")&&named(sc,"Name before sync"),"Existing names are shared on reconnect");
   until(()->orderFrom(cb,a.deviceId())&&orderFrom(cc,a.deviceId()),"The creating phone shares the first pin order once the relay keeps orders");
   until(()->sharedValues(sb).equals(arranged)&&sharedValues(sc).equals(arranged)&&sharedValues(sa).equals(arranged),"Every phone takes the creating phone's arrangement");
   await(done->b.pin(item(sb,"SEED x"),false,done));await(done->c.pin(item(sc,"SEED y"),false,done));
   until(()->sharedValues(sa).size()==1&&sharedValues(sb).size()==1&&sharedValues(sc).size()==1,"Seed pins unpinned everywhere");
   sb.setLabel(sb.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,"Kept on B");
   b.options(true,false);until(()->b.status().startsWith("Connected"),"Phone whose pin name is already shared reconnects");
   Thread.sleep(800);check(named(sa,"Name before sync")&&named(sc,"Name before sync"),"A pin that already carries a name is not overwritten on reconnect");
   // A phone updated from a version without names: its saved pin versions have no "named" mark and it
   // may hold an older name of its own. It must take the group's name, not send its own.
   Context cd=isolated("d");ClipStore sd=new ClipStore(cd);SyncEngine d=engine(cd,sd,new Host());
   String inviteD=await(a::invite);await(done->d.join(inviteD,"Android Samsung test",done));
   until(()->named(sd,"Name before sync"),"A newly paired phone receives pin names");
   d.stop();Thread.sleep(400);
   sd.setLabel(sd.snapshot().stream().filter(i->i.syncedPinned).findFirst().get().id,"Stale on D");
   File journalFile=new File(cd.getFilesDir(),"sync-journal.json");JSONObject journal=new JSONObject(new String(Files.readAllBytes(journalFile.toPath()),java.nio.charset.StandardCharsets.UTF_8));
   for(Iterator<String> keys=journal.getJSONObject("pins").keys();keys.hasNext();)journal.getJSONObject("pins").getJSONObject(keys.next()).remove("named");
   Files.write(journalFile.toPath(),journal.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
   check(cd.getSharedPreferences("sync-options",Context.MODE_PRIVATE).edit().putBoolean("namesResynced",false).commit(),"Older-version state prepared");
   ClipStore sd2=new ClipStore(cd);SyncEngine d2=engine(cd,sd2,new Host());
   until(()->named(sd2,"Name before sync"),"An updated phone takes the group's name from the pin list");
   Thread.sleep(800);check(named(sa,"Name before sync")&&named(sc,"Name before sync"),"An updated phone does not send its older name");
   d2.stop();
   await(done->b.pin(first,false,done));until(()->sa.snapshot().stream().noneMatch(i->i.syncedPinned)&&sc.snapshot().stream().noneMatch(i->i.syncedPinned),"Unpin reaches the group");
   ClipStore.Item screenshot=image(sa,0x80FF8800);a.userCopyImage(screenshot);
   until(()->!hb.image.get().isEmpty()&&hb.image.get().equals(hc.image.get()),"Encrypted PNG reaches both clipboard adapters");
   String imageHash=hb.image.get();check(sa.find(screenshot.id).image.getString("sha256").equals(imageHash),"Remote PNG bytes match the original");
   ClipStore.Item receivedImage=sb.snapshot().stream().filter(i->i.image!=null).findFirst().get();
   int imageWrites=hc.writes.get();Thread.sleep(1700);b.userCopyImage(receivedImage);
   until(()->hc.writes.get()==imageWrites+1&&ha.image.get().equals(imageHash),"Identical image intentionally recopied on receiver reaches other peers");
   await(done->b.pin(receivedImage,true,done));until(()->sa.snapshot().stream().anyMatch(i->i.image!=null&&i.syncedPinned)&&sc.snapshot().stream().anyMatch(i->i.image!=null&&i.syncedPinned),"Shared image pin reaches every client");
   await(done->b.pin(receivedImage,false,done));until(()->sa.snapshot().stream().noneMatch(i->i.image!=null&&i.syncedPinned),"Image unpin propagates");
   c.options(true,true);until(()->c.status().startsWith("Connected"),"Image pins-only receiver reconnects");
   ClipStore.Item secondImage=image(sa,0xFF2488CC);a.userCopyImage(secondImage);until(()->a.pending()==0,"Second image upload drains");Thread.sleep(200);
   check(sc.snapshot().stream().filter(i->i.image!=null).count()==1,"Pins-only receiver skips ordinary images");
   await(done->a.pin(secondImage,true,done));until(()->sc.snapshot().stream().filter(i->i.image!=null).count()==2,"Pin fetches previously skipped image bytes");
   check(hc.image.get().equals(imageHash),"Image pins never replace the live clipboard");
   await(done->a.pin(secondImage,false,done));c.options(true,false);until(()->c.status().startsWith("Connected"),"Image mode returns to all copies");
   a.options(true,true);until(()->a.status().startsWith("Connected"),"Pinned-only mode connects");
   a.userCopy("SYNC_TEST local only");Thread.sleep(400);check(!hb.clipboard.get().equals("SYNC_TEST local only"),"Pinned-only ordinary copy stays local");
   ClipStore.Item local=sa.snapshot().stream().filter(i->i.value.equals("SYNC_TEST local only")).findFirst().get();
   await(done->a.pin(local,true,done));until(()->sb.snapshot().stream().anyMatch(i->i.value.equals("SYNC_TEST local only")&&i.syncedPinned),"Pin publishes an older local item");
   check(!hb.clipboard.get().equals("SYNC_TEST local only"),"Pin changes retention, not current clipboard");
   b.stop();Thread.sleep(200);a.options(true,false);until(()->a.status().startsWith("Connected"),"Automatic mode reconnects");
   a.userCopy("SYNC_TEST while offline");until(()->hc.clipboard.get().equals("SYNC_TEST while offline"),"Online peer still receives while another is offline");
   ClipStore.Item offlineImage=image(sa,0xFF39CC71);a.userCopyImage(offlineImage);until(()->a.pending()==0,"Image copied while receiver offline uploads");
   ClipStore.Item offline=sa.snapshot().stream().filter(i->i.value.equals("SYNC_TEST while offline")).findFirst().get();
   await(done->a.pin(offline,true,done));
   Host hb2=new Host();ClipStore sb2=new ClipStore(cb);SyncEngine b2=engine(cb,sb2,hb2);
   until(()->b2.status().startsWith("Connected"),"Offline client reconnects with persisted credentials");
   check(hb2.writes.get()==0,"Backlog never replays onto the current clipboard");
   check(sb2.snapshot().stream().filter(i->i.image!=null).count()==3,"Offline images catch up to durable history without a live write");
   check(sb2.snapshot().stream().anyMatch(i->i.value.equals("SYNC_TEST while offline")&&i.syncedPinned),"Offline history and pin catch up durably");
   Thread.sleep(1700);a.userCopy("SYNC_TEST fresh after reconnect");until(()->hb2.clipboard.get().equals("SYNC_TEST fresh after reconnect"),"Fresh copies work after catch-up");
   hb2.available=false;Thread.sleep(1700);a.userCopy("SYNC_TEST helper unavailable");
   until(()->sb2.snapshot().stream().anyMatch(i->i.value.equals("SYNC_TEST helper unavailable")),"Receiving history survives unavailable clipboard access");
   check(!hb2.clipboard.get().equals("SYNC_TEST helper unavailable"),"Unavailable write is not claimed as paste-ready");
   hc.unlocked=false;a.userCopy("SYNC_TEST locked receiver");
   until(()->sc.snapshot().stream().anyMatch(i->i.value.equals("SYNC_TEST locked receiver")),"Locked receiver saves history");
   check(!hc.clipboard.get().equals("SYNC_TEST locked receiver"),"Locked receiver keeps its current clipboard");hc.unlocked=true;
   c.options(true,true);until(()->c.status().startsWith("Connected"),"Receiver pinned-only mode connects");
   a.userCopy("SYNC_TEST ignored in pinned-only");until(()->a.pending()==0,"Copy upload completes in automatic mode");Thread.sleep(200);
   check(sc.snapshot().stream().noneMatch(i->i.value.equals("SYNC_TEST ignored in pinned-only")),"Pinned-only receiver ignores ordinary copies");
   // Pin order (2026-11-29): rearranging on any phone puts the shared pins in the same order on every phone.
   List<String> names=List.of("ORDER one","ORDER two","ORDER three");
   for(String n:names){a.userCopy(n);Thread.sleep(30);}
   until(()->a.pending()==0,"Order test copies sent");
   for(String n:names)await(done->a.pin(item(sa,n),true,done));
   until(()->sharedValues(sc).containsAll(names)&&sharedValues(sb2).containsAll(names),"Order test pins reach every phone");
   until(()->sameEverywhere(sa,sc,sb2),"New pins sit on top in the same order on every phone");
   check(sharedValues(sa).subList(0,3).equals(List.of("ORDER three","ORDER two","ORDER one")),"The newest pin is first");
   long kept=sc.add("text","ORDER kept on C",null);sc.setPinned(kept,true);
   check(pinValues(sc).get(0).equals("ORDER kept on C"),"A pin of C's own sits on top there");
   String bottom=last(sharedValues(sa));
   a.movePin(item(sa,bottom).id,0);
   check(sharedValues(sa).get(0).equals(bottom),"The moved pin is first on the phone that moved it");
   until(()->sameEverywhere(sa,sc,sb2),"A rearrangement reaches every phone");
   check(pinValues(sc).get(0).equals("ORDER kept on C"),"C's own pin keeps its place while the shared pins rearrange around it");
   String second=sharedValues(sc).get(1);
   c.movePin(item(sc,second).id,pinValues(sc).size()-1);
   until(()->sameEverywhere(sa,sc,sb2)&&last(sharedValues(sa)).equals(second),"A rearrangement on another phone comes back to the first");
   long clockA=journalOrder(ca).getLong("clock"),clockC=journalOrder(cc).getLong("clock");
   c.movePin(kept,pinValues(sc).size()-1);Thread.sleep(800);
   check(journalOrder(ca).getLong("clock")==clockA&&journalOrder(cc).getLong("clock")==clockC,"Moving only a pin kept on one phone sends nothing");
   check(last(pinValues(sc)).equals("ORDER kept on C"),"That pin stays where it was put");
   String repin=last(sharedValues(sa));
   await(done->a.pin(item(sa,repin),false,done));
   {long end=System.currentTimeMillis()+15000;while(sharedValues(sc).contains(repin)||sharedValues(sb2).contains(repin)){
    if(System.currentTimeMillis()>end){String clip=item(sa,repin).syncId;throw new AssertionError("Unpin reaches every phone: "+repin+" A="+sharedValues(sa)+" B="+sharedValues(sb2)+" C="+sharedValues(sc)
     +" versions A="+pinVersion(ca,clip)+" B="+pinVersion(cb,clip)+" C="+pinVersion(cc,clip)+" pendingA="+a.pending());}
    Thread.sleep(30);}checks++;}
   await(done->a.pin(item(sa,repin),true,done));
   until(()->sharedValues(sa).get(0).equals(repin)&&sameEverywhere(sa,sc,sb2),"A clip pinned again goes to the top on every phone");
   c.stop();Thread.sleep(400);
   a.movePin(item(sa,sharedValues(sa).get(0)).id,2);until(()->a.pending()==0,"Rearrangement sent while C is away");
   ClipStore sc2=new ClipStore(cc);SyncEngine c2=engine(cc,sc2,hc);
   until(()->c2.status().startsWith("Connected")&&sharedValues(sc2).equals(sharedValues(sa)),"A phone that was away takes the order it missed");
   c2.stop();Thread.sleep(400);
   // As a phone that just updated: its cursor is past order events it was never sent, it has no order, and its pins
   // are in an order of its own.
   File journalC=new File(cc.getFilesDir(),"sync-journal.json");
   JSONObject stateC=new JSONObject(new String(Files.readAllBytes(journalC.toPath()),java.nio.charset.StandardCharsets.UTF_8));stateC.remove("order");
   Files.write(journalC.toPath(),stateC.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
   ClipStore scrambled=new ClipStore(cc);scrambled.movePin(item(scrambled,sharedValues(scrambled).get(0)).id,pinValues(scrambled).size()-1);
   check(!sharedValues(new ClipStore(cc)).equals(sharedValues(sa)),"Updated-phone state prepared");
   ClipStore sc3=new ClipStore(cc);SyncEngine c3=engine(cc,sc3,hc);
   until(()->c3.status().startsWith("Connected")&&sharedValues(sc3).equals(sharedValues(sa)),"A phone whose cursor is past the order still gets it when it connects");
   Thread.sleep(600);check(sharedValues(sa).equals(sharedValues(sc3)),"The updated phone does not push its own order");
   List<String> now=sharedValues(sa);
   a.movePin(item(sa,now.get(0)).id,1);c3.movePin(item(sc3,now.get(1)).id,pinValues(sc3).size()-1);
   try{until(()->sameEverywhere(sa,sc3,sb2),"Two phones rearranging at once settle on one order");}
   catch(AssertionError apart){throw new AssertionError(apart.getMessage()+" A="+sharedValues(sa)+journalOrder(ca)+" C="+sharedValues(sc3)+journalOrder(cc)+" B="+sharedValues(sb2)+journalOrder(cb)+" ids="+a.deviceId()+" "+c3.deviceId()+" pending="+a.pending()+","+c3.pending()+" status="+a.status()+"|"+c3.status()+"|"+b2.status()+" before="+now);}
   // Two phones each pin a different clip at the same moment: each one's order lacks the other's pin.
   a.userCopy("ORDER x from A");c3.userCopy("ORDER y from C");until(()->a.pending()==0,"Concurrent-pin copies saved");
   a.pin(item(sa,"ORDER x from A"),true,(v,err)->{});c3.pin(item(sc3,"ORDER y from C"),true,(v,err)->{});
   until(()->sharedValues(sa).containsAll(List.of("ORDER x from A","ORDER y from C"))&&sameEverywhere(sa,sc3,sb2),"Two phones pinning at once settle on one order");
   Thread.sleep(1200);check(sameEverywhere(sa,sc3,sb2),"They stay settled");
   dropChecks(a,sa,ca,c3,sc3,cc,sb2);
   Context ce=isolated("e");ClipStore se=new ClipStore(ce);SyncEngine e=engine(ce,se,new Host());
   String inviteE=await(a::invite);await(done->e.join(inviteE,"Android tablet test",done));
   until(()->sharedValues(se).equals(sharedValues(sa))&&sharedValues(se).size()>=5,"A newly paired phone gets every pin in the group's order");
   // Stopped right after a drop, before anything was sent: the move survives and is sent after the restart.
   File clipsE=new File(ce.getFilesDir(),"clips.jsonl");CountDownLatch goE=hold(e);
   List<String> lateDrop=drop(e,se,2);e.stop();goE.countDown();Thread.sleep(500);
   check(!sharedValues(sa).equals(lateDrop),"Stopped before the drop was sent");
   ClipStore se2=new ClipStore(ce);check(sharedValues(se2).equals(lateDrop),"A drop survives a stop right after it");
   SyncEngine e2=engine(ce,se2,new Host());
   until(()->sharedValues(se2).equals(lateDrop)&&sharedValues(sa).equals(lateDrop)&&sameEverywhere(sa,sc3,sb2),"A drop made just before a stop reaches the others after the restart");
   // Stopped between the two saves of a drop (the order saved, the pins not): put right on the next connection.
   CountDownLatch goE2=hold(e2);byte[] before=Files.readAllBytes(clipsE.toPath());
   List<String> halfDrop=drop(e2,se2,1);e2.stop();goE2.countDown();Thread.sleep(500);Files.write(clipsE.toPath(),before);
   File journalE=new File(ce.getFilesDir(),"sync-journal.json");JSONObject stateE=new JSONObject(new String(Files.readAllBytes(journalE.toPath()),java.nio.charset.StandardCharsets.UTF_8));
   check(!stateE.has("orderPending"),"A finished drop leaves nothing to put right");
   Files.write(journalE.toPath(),stateE.put("orderPending",true).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
   ClipStore se3=new ClipStore(ce);check(!sharedValues(se3).equals(halfDrop),"Half-saved drop prepared");
   SyncEngine e3=engine(ce,se3,new Host());
   until(()->sharedValues(se3).equals(halfDrop)&&sharedValues(sa).equals(halfDrop)&&sameEverywhere(sa,sc3,sb2),"A half-saved drop is put right after the restart, everywhere");
   e3.stop();
   result.putString("drop","slowest drop with the sync thread held: "+slowestDrop/1_000_000+" ms");
   // Delete everywhere (2026-12-09, from the website): a browser joins with a code, deletes a clip, and every phone
   // drops it, including one that was offline at the time. Pins, a phone's own pin and recordings stay.
   c3.options(true,false);until(()->c3.status().startsWith("Connected"),"C back to all copies for the deletion checks");Thread.sleep(300);
   a.userCopy("DELETE me everywhere");a.userCopy("DELETE kept as a pin on B");
   until(()->a.pending()==0&&sb2.snapshot().stream().anyMatch(i->"DELETE me everywhere".equals(i.value))&&sc3.snapshot().stream().anyMatch(i->"DELETE me everywhere".equals(i.value)),"Copies to delete reach every phone");
   sb2.setPinned(item(sb2,"DELETE kept as a pin on B").id,true);
   ClipStore.Item pictureToDelete=image(sa,0xFF5522AA);a.userCopyImage(pictureToDelete);
   until(()->a.pending()==0&&sb2.snapshot().stream().filter(i->i.image!=null).count()==4,"Picture to delete reaches B");
   String pictureSha=sa.find(pictureToDelete.id).image.getString("sha256");
   c3.stop();Thread.sleep(400);
   JSONObject web=webJoin(url,await(a::invite));
   check(a.devices().length()>0,"Device list is known");
   until(()->{for(int i=0;i<a.devices().length();i++)if("web".equals(a.devices().optJSONObject(i).optString("kind")))return true;return false;},"The creating phone lists the browser as a browser");
   webDelete(url,web,item(sa,"DELETE me everywhere").syncId,"DELETE me everywhere",null,900_000);
   webDelete(url,web,item(sa,"DELETE kept as a pin on B").syncId,"DELETE kept as a pin on B",null,900_001);
   webDelete(url,web,sa.find(pictureToDelete.id).syncId,"",pictureSha,900_002);
   until(()->sa.snapshot().stream().noneMatch(i->"DELETE me everywhere".equals(i.value))&&sb2.snapshot().stream().noneMatch(i->"DELETE me everywhere".equals(i.value)),"A deletion from the browser leaves every online phone");
   until(()->sb2.snapshot().stream().noneMatch(i->i.image!=null&&pictureSha.equals(i.image.optString("sha256"))),"A deleted picture leaves too");
   check(sb2.snapshot().stream().anyMatch(i->"DELETE kept as a pin on B".equals(i.value)&&i.pinned),"A clip pinned on that phone stays");
   check(sa.snapshot().stream().noneMatch(i->"DELETE kept as a pin on B".equals(i.value)),"but leaves the phones where it isn't pinned");
   ClipStore sc4=new ClipStore(cc);SyncEngine c4=engine(cc,sc4,hc);
   until(()->c4.status().startsWith("Connected")&&sc4.snapshot().stream().noneMatch(i->"DELETE me everywhere".equals(i.value)),"A phone that was offline drops the deleted clip when it reconnects");
   check(sc4.snapshot().stream().noneMatch(i->i.image!=null&&pictureSha.equals(i.image.optString("sha256"))),"and the deleted picture");
   // A deletion made a while ago and caught up late (a phone updated after it) leaves a clip copied again since then.
   long fresh=sb2.add("text","DELETE copied again later",null);
   check(sb2.deleteEverywhere("00000000-0000-4000-8000-000000000000","DELETE copied again later",null,System.currentTimeMillis()-5*60_000)==0&&sb2.find(fresh)!=null,"A late deletion leaves a clip copied again since");
   check(sb2.deleteEverywhere("00000000-0000-4000-8000-000000000000","DELETE copied again later",null,System.currentTimeMillis())==1,"A current one removes it");
   // Copied here again only 30 seconds after the deletion, before this phone heard of it: the fresh copy stays (review 2026-12-09).
   long thirty=sb2.add("text","DELETE copied 30 s after",null);
   check(sb2.deleteEverywhere("00000000-0000-4000-8000-000000000000","DELETE copied 30 s after",null,System.currentTimeMillis()-30_000)==0&&sb2.find(thirty)!=null,"A deletion from 30 s ago leaves a copy made since");
   // Away while a clip was pinned, unpinned and deleted: the catch-up saves it now, but it is judged by the relay's times.
   long t0=System.currentTimeMillis()-180_000;String away=UUID.randomUUID().toString(),caught=UUID.randomUUID().toString();
   sb2.syncedPin(away,"DELETE pinned while away","Pixel",true,false,null,t0);sb2.syncedPin(away,"DELETE pinned while away","Pixel",false,false,null,t0+10_000);
   sb2.addSynced(caught,"DELETE caught up copy","Pixel",t0);
   check(sb2.deleteEverywhere(away,"DELETE pinned while away",null,t0+60_000)==1,"A clip pinned, unpinned and deleted while away goes after the catch-up");
   check(sb2.deleteEverywhere(caught,"DELETE caught up copy",null,t0+60_000)==1,"A copy caught up after its deletion goes");
   check(new ClipStore(cb).snapshot().stream().filter(i->"DELETE copied 30 s after".equals(i.value)).allMatch(i->i.copiedAt>0),"When it was copied is saved");
   String webId=web.getString("id");
   {String refused=null;try{await(done->b2.removeDevice(webId,done));}catch(AssertionError expected){refused=expected.getMessage();}
    check(refused!=null&&refused.contains("Only the phone that created"),"A phone that didn't create the group can't remove a device");}
   await(done->a.removeDevice(webId,done));
   until(()->{for(int i=0;i<a.devices().length();i++)if(webId.equals(a.devices().optJSONObject(i).optString("id")))return false;return true;},"The creating phone removes the browser");
   await(a::resetPairing);until(()->b2.needsPairing()&&c4.needsPairing(),"Reset disconnects former Android clients");
   await(b2::pairAgain);check(!b2.configured()&&new ClipStore(cb).size()>0,"Re-pairing keeps local history");
   String renewed=await(a::invite);await(done->b2.join(renewed,"Android Fold renewed",done));
   until(()->b2.status().startsWith("Connected"),"Former device can join the rotated group");
   result.putString("stream","PASS: "+checks+" Android sync checks across 3 isolated clients; "+result.getString("drop")+"\n");finish(-1,result);
  }catch(Throwable error){result.putString("stream","FAIL: "+android.util.Log.getStackTraceString(error));finish(0,result);}
  finally{
   for(SyncEngine engine:engines)engine.stop();
   try{Thread.sleep(300);}catch(InterruptedException ignored){}
   for(File root:roots)remove(root);
   for(String name:new HashSet<>(preferenceNames))getTargetContext().deleteSharedPreferences(name);
   configFile.delete();
  }
 }
 /** A browser's join, as the website does it: a fresh device of kind "web" using a phone's pairing code. */
 private static JSONObject webJoin(String url,String code) throws Exception {
  JSONObject invite=new JSONObject(new String(SyncCrypto.decode(code.substring(code.indexOf('#')+1)),java.nio.charset.StandardCharsets.UTF_8));
  JSONObject me=new JSONObject().put("id",UUID.randomUUID().toString()).put("token",SyncCrypto.token()).put("name","Browser test").put("group",invite.getString("group")).put("key",invite.getString("key"));
  http(url+"/v1/join","Invite "+invite.getString("secret"),null,null,new JSONObject().put("id",me.getString("id")).put("token",me.getString("token")).put("name","Browser test").put("group",me.getString("group")).put("invite",invite.getString("invite")).put("kind","web"));
  return me;
 }
 /** The website's Delete everywhere: a version-5 envelope with the clip's text, or a picture's checksum. */
 private static void webDelete(String url,JSONObject web,String clip,String text,String sha256,long clock) throws Exception {
  JSONObject header=new JSONObject().put("v",5).put("group",web.getString("group")).put("origin",web.getString("id")).put("id",UUID.randomUUID().toString()).put("clip",clip).put("kind","delete").put("clock",clock);
  JSONObject payload=new JSONObject().put("text",text).put("name","Browser test");if(sha256!=null)payload.put("sha256",sha256);
  JSONObject envelope=SyncCrypto.seal(SyncCrypto.decode(web.getString("key")),header,payload);
  http(url+"/v1/events","Bearer "+web.getString("token"),web.getString("id"),web.getString("group"),new JSONObject().put("envelope",envelope).put("live",true));
 }
 private static JSONObject http(String address,String authorization,String device,String group,JSONObject body) throws Exception {
  java.net.HttpURLConnection connection=(java.net.HttpURLConnection)new java.net.URL(address).openConnection();
  connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("Authorization",authorization);
  if(device!=null){connection.setRequestProperty("X-Device",device);connection.setRequestProperty("X-Group",group);}
  try(OutputStream out=connection.getOutputStream()){out.write(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  int code=connection.getResponseCode();
  try(InputStream in=code<400?connection.getInputStream():connection.getErrorStream()){String reply=new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
   if(code>=300)throw new AssertionError(address+" "+code+" "+reply);return new JSONObject(reply);}
 }
 private void remove(File file){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);file.delete();}
}
