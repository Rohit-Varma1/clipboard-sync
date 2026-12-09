package com.rohitvarma.clipboard;

import android.content.*;
import android.graphics.Bitmap;
import android.os.*;
import java.io.*;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Actual drain -> image preparation -> durable outbox -> helper acknowledgement, using only
 * synthetic files and an offline engine. Faults are injected; the phone is never exhausted. */
final class CaptureFailureChecks {
 private int checks;
 private void check(boolean value,String label){if(!value)throw new AssertionError(label);checks++;}
 static int run(Context target) throws Exception {
  CaptureFailureChecks test=new CaptureFailureChecks();
  for(String fault:new String[]{"read-oom","upload-read-oom","read-io","healthy","journal-write"})test.scenario(target,fault);
  return test.checks;
 }
 private static Object field(Object object,String name) throws Exception {
  Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);
 }
 private static void field(Object object,String name,Object value) throws Exception {
  Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);
 }
 private void scenario(Context target,String fault) throws Exception {
  File root=new File(target.getCacheDir(),"capture-failure-"+fault+"-"+System.nanoTime());root.mkdirs();
  Set<String> preferences=new HashSet<>();
  Context context=new ContextWrapper(target) {
   @Override public Context getApplicationContext(){return this;}
   @Override public File getFilesDir(){return root;}
   @Override public SharedPreferences getSharedPreferences(String name,int mode){String full=root.getName()+"-"+name;preferences.add(full);return super.getSharedPreferences(full,mode);}
  };
  SyncEngine engine=null;
  try {
   ClipStore store=new ClipStore(context);
   engine=new SyncEngine(context,store,new SyncEngine.Host(){public void changed(){}public boolean writeRemote(String text){throw new AssertionError("No system clipboard writes in this check");}},()->false);
   // Stop networking before supplying a synthetic identity. Capture methods and persistence
   // remain real; posting a flush simply waits for a future connection, as when offline.
   engine.stop();HandlerThread worker=(HandlerThread)field(engine,"thread");worker.join(5000);
   check(!worker.isAlive(),"Offline fixture stopped its worker");
   JSONObject config=new JSONObject().put("id",UUID.randomUUID().toString()).put("group",UUID.randomUUID().toString())
    .put("key",SyncCrypto.token()).put("token",SyncCrypto.token()).put("url","http://127.0.0.1:1").put("name","Capture fixture").put("pending",false);
   field(engine,"identity",config);context.getSharedPreferences("sync-options",0).edit().putBoolean("enabled",true).commit();
   File blocked=new File(root,"sync-journal.json.new");int[] reads={0};
   SyncImages images=new SyncImages(context,store,file->{
    int read=++reads[0];
    if(fault.equals("read-oom")&&read==1||fault.equals("upload-read-oom")&&read==3)throw new OutOfMemoryError("Injected image allocation failure");
    if(fault.equals("read-io")&&read==1)throw new IOException("Injected image read failure");
    if(fault.equals("journal-write")&&read==3){blocked.mkdir();Files.write(new File(blocked,"keep").toPath(),new byte[]{1});}
    return Files.readAllBytes(file.toPath());
   });
   field(engine,"images",images);
   File input=new File(root,"source.png");Bitmap bitmap=Bitmap.createBitmap(4,3,Bitmap.Config.ARGB_8888);bitmap.eraseColor(0xFF2468AC);
   try(OutputStream output=new FileOutputStream(input)){bitmap.compress(Bitmap.CompressFormat.PNG,100,output);}finally{bitmap.recycle();}
   byte[] original=Files.readAllBytes(input.toPath());
   Helper helper=new Helper(input);OverlayService overlay=new OverlayService();field(overlay,"store",store);field(overlay,"sync",engine);
   if(fault.equals("journal-write")) {
    boolean failed=false;try{overlay.drainCaptures(helper);}catch(IOException expected){failed=true;}
    check(failed&&helper.acknowledged==0&&helper.events.size()==2,"Journal failure preserves both pending captures");
    check(store.snapshot().stream().noneMatch(i->"Text after image failure".equals(i.value)),"Journal failure is not reported as a handled image");
    new File(blocked,"keep").delete();blocked.delete();
   }
   check(overlay.drainCaptures(helper),"The production drain handles the batch");
   check(helper.acknowledged==2&&helper.events.isEmpty(),"Failed image does not prevent acknowledgement of following text");
   ClipStore reopened=new ClipStore(context);
   ClipStore.Item kept=reopened.snapshot().stream().filter(i->"image".equals(i.kind)).findFirst().orElseThrow();
   check(Arrays.equals(original,Files.readAllBytes(new File(reopened.imageDir(),kept.file).toPath())),"The original image remains saved locally");
   check(reopened.snapshot().stream().anyMatch(i->"Text after image failure".equals(i.value)),"The next text is durably captured");
   SyncJournal journal=new SyncJournal(context);JSONArray outgoing=journal.outbox();
   boolean prepared=fault.equals("healthy")||fault.equals("journal-write");
   check(outgoing.length()==(prepared?2:1)&&journal.seenCapture("failure-fixture",2),"The next text reaches the durable sync outbox");
   JSONObject last=outgoing.getJSONObject(outgoing.length()-1).getJSONObject("envelope");
   check(SyncCrypto.open(SyncCrypto.decode(config.getString("key")),last).getString("text").equals("Text after image failure"),"Queued text preserves exact content");
   if(fault.equals("upload-read-oom"))check(kept.image!=null&&reads[0]==3,"Memory fault occurred after metadata, during upload preparation");
   if(fault.endsWith("oom"))check(engine.status().contains("memory"),"Memory fallback is visible");
  } finally {
   if(engine!=null)engine.stop();
   for(String name:preferences)target.deleteSharedPreferences(name);
   remove(root);
  }
 }
 private static final class Helper extends ICaptureService.Stub {
  final List<Bundle> events=new ArrayList<>();final File image;long acknowledged;
  Helper(File image){this.image=image;events.add(event(1,"image","image/png"));events.add(event(2,"text","Text after image failure"));}
  private static Bundle event(long id,String kind,String value){Bundle b=new Bundle();b.putLong("id",id);b.putString("kind",kind);b.putString("value",value);b.putString("session","failure-fixture");b.putLong("elapsed",SystemClock.elapsedRealtime());return b;}
  public Bundle status(){return new Bundle();}
  public List<Bundle> pending(){return new ArrayList<>(events);}
  public ParcelFileDescriptor openImage(long id){try{return ParcelFileDescriptor.open(image,ParcelFileDescriptor.MODE_READ_ONLY);}catch(FileNotFoundException error){throw new IllegalStateException(error);}}
  public void acknowledge(long id){acknowledged=id;events.removeIf(b->b.getLong("id")<=id);}
  public void setText(String text){throw new AssertionError("No clipboard writes");}
  public void setImage(String uri,String mime){throw new AssertionError("No clipboard writes");}
  public void setVideo(String uri,String mime){throw new AssertionError("No clipboard writes");}
  public void tap(float x,float y){throw new AssertionError("No input");}
  public int[] sampleColors(int[] areas){throw new AssertionError("No screen capture");}
  public String focusedApp(){return null;}
  public boolean onHome(){return false;}
  public void paste(){throw new AssertionError("No input");}
  public void destroy(){}
 }
 private static void remove(File file){File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child);file.delete();}
}
