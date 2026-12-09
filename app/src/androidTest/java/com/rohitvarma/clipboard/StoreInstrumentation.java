package com.rohitvarma.clipboard;

import android.app.Instrumentation;
import android.content.ContextWrapper;
import android.os.Bundle;
import java.io.File;
import java.nio.file.Files;

/** Device-side persistence tests in an isolated directory; never reads the user's history. */
public final class StoreInstrumentation extends SyncNetworkInstrumentation {
 private int checks;
 private boolean network, pinGestures, videos;
 private void check(boolean ok, String message) {
  if (!ok) throw new AssertionError(message);
  checks++;
 }
 @Override public void onCreate(Bundle arguments) { network=arguments!=null&&"sync".equals(arguments.getString("suite"));pinGestures=arguments!=null&&"pinGestures".equals(arguments.getString("suite"));videos=arguments!=null&&"videos".equals(arguments.getString("suite"));super.onCreate(arguments); }
 @Override public void onStart() {
  if(network){super.onStart();return;}
  if(videos){Bundle out=new Bundle();try{out.putString("stream","PASS: "+VideoStoreChecks.run(getTargetContext())+" recording store checks\n");finish(-1,out);}catch(Throwable error){out.putString("stream","FAIL: "+android.util.Log.getStackTraceString(error));finish(0,out);}return;}
  if(pinGestures){Bundle out=new Bundle();try{out.putString("stream","PASS: "+PinGestureChecks.run(this)+" pin gesture checks\n");finish(-1,out);}catch(Throwable error){out.putString("stream","FAIL: "+android.util.Log.getStackTraceString(error));finish(0,out);}return;}
  Bundle result = new Bundle();
  File root = new File(getTargetContext().getCacheDir(), "store-test-" + System.nanoTime());
  root.mkdirs();
  try {
   ContextWrapper context = new ContextWrapper(getTargetContext()) {
    @Override public File getFilesDir() { return root; }
   };
   ClipStore store = new ClipStore(context);
   long pin = store.add("text", "Pinned", null);
   store.setPinned(pin, true);
   store.add("text", "Original", null);
   File image = new File(store.imageDir(), "test.png");
   Files.write(image.toPath(), new byte[]{1, 2, 3});
   store.add("image", "image/png", image.getName());
   check(store.deleteWithUndo(null) == 2, "Clear keeps pins");
   check(store.size() == 1 && image.exists(), "Pending image retained");
   check(new ClipStore(context).size() == 1, "Deletion committed to disk");
   store.add("text", "New capture", null);
   store.undoDeletion();
   check(store.size() == 4, "Undo preserves concurrent capture");
   check(image.exists() && !store.canUndo(), "Image restored and Undo consumed");
   check(new ClipStore(context).size() == 4, "Undo persisted");
   store.deleteWithUndo(pin);
   store.add("text", "Pinned", null);
   store.undoDeletion();
   check(store.size() == 4 && store.snapshot().get(0).pinned, "Recapture deduplicates and restores pin");
   long imageId = store.snapshot().stream().filter(i -> "image".equals(i.kind)).findFirst().get().id;
   store.deleteWithUndo(imageId);
   long recaptured = store.add("image", "image/png", image.getName());
   store.deleteWithUndo(recaptured);
   check(image.exists(), "Replacing Undo keeps newly pending shared image");
   store.undoDeletion();
   check(image.exists(), "Second image deletion undo works");
   store.deleteWithUndo(recaptured);
   store.finishDeletion();
   check(!image.exists() && !store.canUndo(), "Expiry cleans unused image");
   check(store.deleteWithUndo(-1L) == 0, "Missing ID is harmless");
   store.deleteWithUndo(null);
   check(store.deleteWithUndo(null) == 0 && store.canUndo(), "Empty clear preserves prior Undo");
   store.undoDeletion();
   // Force AtomicFile startWrite to fail, then verify committed history and Undo survive.
   store.deleteWithUndo(null);
   int before = store.size();
   File blocked = new File(root, "clips.jsonl.new");
   blocked.mkdir();
   Files.write(new File(blocked, "block").toPath(), new byte[]{1});
   boolean failed = false;
   try { store.undoDeletion(); } catch (IllegalStateException expected) { failed = true; }
   check(failed && store.size() == before && store.canUndo(), "Failed Undo rolls back and stays retryable");
   new File(blocked, "block").delete(); blocked.delete();
   store.undoDeletion();
   check(store.size() > before, "Undo retries after storage failure");
   check(new ClipStore(context).snapshot().stream().anyMatch(i -> "Pinned".equals(i.value) && i.localPinned && i.pinned), "Local pin migrates without publishing");
   String shared = java.util.UUID.randomUUID().toString();
   long sharedId = store.addSynced(shared, "Shared test", "Fold test");
   check(store.addSynced(shared, "Shared test", "Fold test") == sharedId, "Repeated delivery deduplicates by sync identity");
   store.syncedPin(shared, "Shared test", "Fold test", true, false);
   check(new ClipStore(context).find(sharedId).syncedPinned, "Shared pin persists");
   store.deleteWithUndo(null);
   check(store.find(sharedId) != null, "Clear keeps shared pins");
   store.syncedPin(shared, "Shared test", "Fold test", false, false);
   check(!store.find(sharedId).pinned, "Shared unpin is applied");
   store.setPinned(sharedId, true);
   store.syncedPin(shared, "Shared test", "Fold test", false, false);
   check(store.find(sharedId).pinned, "Remote unpin preserves an independent local pin");
   store.detachSync();
   check(store.find(sharedId).syncId == null && store.find(sharedId).pinned, "Pairing reset preserves local content and pins");
   SyncJournal journal = new SyncJournal(context);
   long clock = journal.nextClock();
   org.json.JSONObject event = new org.json.JSONObject().put("id", "test-event").put("data", "ciphertext");
   journal.enqueue(event, "test-session", 1);
   SyncJournal reopened = new SyncJournal(context);
   check(reopened.pending() == 1 && reopened.seenCapture("test-session", 1), "Outbox and capture acknowledgement persist together");
   reopened.cursor(7); reopened.cursor(2);
   check(new SyncJournal(context).cursor() == 7, "Receive cursor never moves backward");
   reopened.observe(clock + 10);
   check(reopened.nextClock() == clock + 11, "Logical clocks follow observed events");
   reopened.sent("test-event");
   check(new SyncJournal(context).pending() == 0, "Server acknowledgement durably removes the outbox item");
   android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(4,3,android.graphics.Bitmap.Config.ARGB_8888);
   bitmap.eraseColor(0x80FF8800);java.io.ByteArrayOutputStream encoded=new java.io.ByteArrayOutputStream();bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,encoded);bitmap.recycle();
   byte[] plain=encoded.toByteArray();File captured=new File(store.imageDir(),"fixture.png");Files.write(captured.toPath(),plain);
   long capturedId=store.add("image","image/png",captured.getName());
   org.json.JSONObject config=new org.json.JSONObject().put("key",SyncCrypto.token()).put("group",java.util.UUID.randomUUID().toString());
   SyncImages images=new SyncImages(context,store);org.json.JSONObject info=images.prepare(store.find(capturedId),config);
   check(images.contains(info),"Native PNG validation preserves original bytes");
   check(java.util.Arrays.equals(plain,Files.readAllBytes(images.file(info).toPath())),"PNG is transferred without recompression");
   check(new ClipStore(context).find(capturedId).image.getString("sha256").equals(info.getString("sha256")),"Image metadata survives restart");
   byte[] encrypted=Files.readAllBytes(images.encrypted(config,info.getString("blob")).toPath());
   check(java.util.Arrays.equals(plain,SyncCrypto.openImage(SyncCrypto.decode(config.getString("key")),config.getString("group"),info,encrypted)),"Encrypted image outbox decrypts exactly");
   String imageClip=java.util.UUID.randomUUID().toString();long remote=store.addSyncedImage(imageClip,info,images.filename(info),"Mac test");
   store.syncedImagePin(imageClip,info,images.filename(info),"Mac test",true,false);
   store.deleteWithUndo(null);store.finishDeletion();
   check(store.find(remote).pinned&&images.contains(info),"Shared image pin keeps the original image through clear");
   store.syncedImagePin(imageClip,info,images.filename(info),"Mac test",false,false);
   store.deleteWithUndo(remote);store.finishDeletion();
   check(!images.file(info).exists()&&images.encrypted(config,info.getString("blob")).isFile(),"History cleanup preserves a pending encrypted upload");
   images.clean(config,new org.json.JSONArray());check(!images.encrypted(config,info.getString("blob")).exists(),"Acknowledged image ciphertext is cleaned up");
   File budgetRoot=new File(root,"budget");budgetRoot.mkdirs();
   ClipStore budget=new ClipStore(new ContextWrapper(getTargetContext()){@Override public File getFilesDir(){return budgetRoot;}});
   long older=budget.add("text","Older than every image",null);Thread.sleep(5);
   // Sparse 9 MiB files: 30 of them exceed the 256 MiB image budget without writing it.
   for(int i=0;i<30;i++){File big=new File(budget.imageDir(),"big-"+i+".png");try(java.io.RandomAccessFile raf=new java.io.RandomAccessFile(big,"rw")){raf.setLength(9L<<20);}budget.add("image","image/png",big.getName());Thread.sleep(2);}
   int keptImages=0;for(ClipStore.Item it:budget.snapshot())if("image".equals(it.kind))keptImages++;
   check(budget.find(older)!=null,"The image budget never evicts text");
   check(keptImages==28&&!new File(budget.imageDir(),"big-0.png").exists(),"Oldest images leave once the image budget is exceeded");
   File ageRoot=new File(root,"age");ageRoot.mkdirs();
   ContextWrapper ageContext=new ContextWrapper(getTargetContext()){@Override public File getFilesDir(){return ageRoot;}};
   ClipStore aged=new ClipStore(ageContext);
   long stale=aged.add("text","Stale",null),fresh=aged.add("text","Fresh",null),pinnedOld=aged.add("text","Pinned and old",null);
   aged.setPinned(pinnedOld,true);
   long eightDaysAgo=System.currentTimeMillis()-8*86_400_000L;aged.find(stale).time=eightDaysAgo;aged.find(pinnedOld).time=eightDaysAgo;
   check(aged.setLimits(0,256L<<20)==0&&aged.find(stale)!=null,"Forever keeps old clips");
   check(aged.setLimits(7*86_400_000L,256L<<20)==1&&aged.find(stale)==null&&aged.find(fresh)!=null&&aged.find(pinnedOld)!=null,"A week's limit removes only older unpinned clips");
   check(new ClipStore(ageContext).find(stale)==null,"Expiry is saved");
   for(int i=0;i<3;i++){File big=new File(aged.imageDir(),"small-budget-"+i+".png");try(java.io.RandomAccessFile raf=new java.io.RandomAccessFile(big,"rw")){raf.setLength(9L<<20);}aged.add("image","image/png",big.getName());Thread.sleep(2);}
   check(aged.setLimits(0,20L<<20)==1&&!new File(aged.imageDir(),"small-budget-0.png").exists()&&aged.find(fresh)!=null,"A smaller image budget removes the oldest images, not text");
   File orderRoot=new File(root,"order");orderRoot.mkdirs();
   ContextWrapper orderContext=new ContextWrapper(getTargetContext()){@Override public File getFilesDir(){return orderRoot;}};
   ClipStore order=new ClipStore(orderContext);
   long a=order.add("text","A",null);Thread.sleep(2);long b=order.add("text","B",null);Thread.sleep(2);long c=order.add("text","C",null);Thread.sleep(2);long d=order.add("text","D",null);
   order.setPinned(a,true);order.setPinned(b,true);order.setPinned(c,true);
   check(pins(order).equals(java.util.List.of(c,b,a)),"A new pin starts at the top");
   order.movePin(c,2);
   check(pins(order).equals(java.util.List.of(b,a,c)),"A dragged pin keeps its new place");
   order.add("text","C",null);
   check(pins(order).equals(java.util.List.of(b,a,c)),"Copying a pin again does not move it");
   check(pins(new ClipStore(orderContext)).equals(java.util.List.of(b,a,c)),"Pin order survives restart");
   order.setPinned(d,true);order.movePin(d,99);
   check(pins(order).equals(java.util.List.of(b,a,c,d)),"A move past the end lands last");
   order.setPinned(a,false);order.setPinned(a,true);
   check(pins(order).equals(java.util.List.of(a,b,c,d)),"Re-pinning puts the clip back on top");
   order.setLabel(b,"Greeting");
   check("Greeting".equals(new ClipStore(orderContext).find(b).label),"A clip's name survives restart");
   order.add("text","B",null);
   check("Greeting".equals(order.find(b).label)&&"B".equals(order.find(b).value),"Copying a named clip again keeps its name and content");
   order.setLabel(b,null);
   check(new ClipStore(orderContext).find(b).label==null,"Clearing a name is saved");
   // The group's pin order: shared pins swap among the places shared pins hold; a pin kept on this phone, and a
   // shared pin the order doesn't name yet, stay where they are.
   File groupRoot=new File(root,"group");groupRoot.mkdirs();
   ContextWrapper groupContext=new ContextWrapper(getTargetContext()){@Override public File getFilesDir(){return groupRoot;}};
   ClipStore group=new ClipStore(groupContext);
   String s1=java.util.UUID.randomUUID().toString(),s2=java.util.UUID.randomUUID().toString(),s3=java.util.UUID.randomUUID().toString(),s4=java.util.UUID.randomUUID().toString();
   group.syncedPin(s1,"S1","Pixel",true,false);Thread.sleep(2);group.syncedPin(s2,"S2","Pixel",true,false);Thread.sleep(2);group.syncedPin(s3,"S3","Pixel",true,false);
   long mine=group.add("text","Kept here",null);group.setPinned(mine,true);
   long g1=idOf(group,"S1"),g2=idOf(group,"S2"),g3=idOf(group,"S3");
   group.movePin(mine,2);
   check(pins(group).equals(java.util.List.of(g3,g2,mine,g1)),"Group order setup");
   check(group.sharedOrder().equals(java.util.List.of(s3,s2,s1)),"The shared order leaves out a pin kept here");
   check(group.applyGroupOrder(java.util.List.of(s1,s2,s3)),"A new group order moves pins");
   check(pins(group).equals(java.util.List.of(g1,g2,mine,g3)),"Shared pins take the group's order around a pin kept here");
   check(!group.applyGroupOrder(java.util.List.of(s1,s2,s3)),"The same order again changes nothing");
   group.syncedPin(s4,"S4","Pixel",true,false);long g4=idOf(group,"S4");
   check(group.applyGroupOrder(java.util.List.of(s3,java.util.UUID.randomUUID().toString(),s2,s1)),"An order naming pins this phone lacks still applies");
   check(pins(group).equals(java.util.List.of(g4,g3,g2,mine,g1)),"A shared pin the order doesn't name stays on top");
   check(pins(new ClipStore(groupContext)).equals(java.util.List.of(g4,g3,g2,mine,g1)),"The group order survives restart");
   group.syncedPin(s3,"S3","Pixel",false,false);
   check(group.applyGroupOrder(java.util.List.of(s1,s2,s3))&&pins(group).equals(java.util.List.of(g4,g1,mine,g2)),"An unpinned clip in the order is skipped");
   String s5=java.util.UUID.randomUUID().toString();group.syncedPin(s5,"S5","Pixel",true,false);long g5=idOf(group,"S5");
   check(pins(group).equals(java.util.List.of(g5,g4,g1,mine,g2)),"Two pins the order doesn't name, newest on top here");
   java.util.Comparator<String> s4First=(x,y)->Boolean.compare(!x.equals(s4),!y.equals(s4));
   check(group.applyGroupOrder(java.util.List.of(s1,s2),s4First)&&pins(group).equals(java.util.List.of(g4,g5,g1,mine,g2)),"Pins the order doesn't name come first, in the group's sequence, not this phone's");
   check(group.sharedOrderAfterMove(g4,99).get(0).equals(s5)&&pins(group).get(0)==g4,"Asking for the order after a move moves nothing");
   // An order is saved in one write, replaces one still waiting, and is never refused by a full queue.
   File queueRoot=new File(root,"queue");queueRoot.mkdirs();
   ContextWrapper queueContext=new ContextWrapper(getTargetContext()){@Override public File getFilesDir(){return queueRoot;}};
   SyncJournal queue=new SyncJournal(queueContext);
   for(int i=0;i<500;i++)queue.enqueue(new org.json.JSONObject().put("v",1).put("id","copy-"+i).put("data","x".repeat(2000)),null,0);
   SyncJournal.OrderSeal seal=at->new org.json.JSONObject().put("v",4).put("id","order-"+at);
   long started=System.nanoTime();queue.recordOrder("me",new org.json.JSONArray().put(s1),seal);long fullQueueMillis=(System.nanoTime()-started)/1_000_000;
   check(queue.pending()==501,"A full queue still takes an order");
   queue.recordOrder("me",new org.json.JSONArray().put(s2),seal);
   check(queue.pending()==501&&queue.order().getLong("clock")==2,"A newer order replaces the one still waiting");
   check(new SyncJournal(queueContext).order().getJSONArray("list").getString(0).equals(s2),"The order and its place in the queue survive a restart");
   checks+=CaptureFailureChecks.run(getTargetContext());
   result.putString("stream", "PASS: " + checks + " isolated store checks; saving an order with a full 1 MB queue took " + fullQueueMillis + " ms\n");
   finish(-1, result);
  } catch (Throwable error) {
   result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
   finish(0, result);
  } finally { remove(root); }
 }
 private static long idOf(ClipStore store,String value){for(ClipStore.Item it:store.snapshot())if(value.equals(it.value))return it.id;throw new AssertionError("No clip "+value);}
 private static java.util.List<Long> pins(ClipStore store) {
  java.util.List<Long> ids = new java.util.ArrayList<>();
  for (ClipStore.Item it : store.snapshot()) if (it.pinned) ids.add(it.id);
  return ids;
 }
 private void remove(File file) {
  File[] children = file.listFiles();
  if (children != null) for (File child : children) remove(child);
  file.delete();
 }
}
