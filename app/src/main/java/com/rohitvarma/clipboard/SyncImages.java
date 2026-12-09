package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.json.*;

/** Image files stay outside JSON history and the encrypted metadata outbox. */
final class SyncImages {
 interface Reader { byte[] read(File file) throws IOException; }
 private final File outgoing;
 private final ClipStore store;
 private final Reader reader;
 SyncImages(Context context,ClipStore store) {this(context,store,file->Files.readAllBytes(file.toPath()));}
 SyncImages(Context context,ClipStore store,Reader reader) {this.store=store;this.reader=reader;outgoing=new File(context.getFilesDir(),"sync-image-outbox");outgoing.mkdirs();}
 static BitmapFactory.Options bounds(byte[] data) {
  BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,options);
  if(options.outWidth<1||options.outHeight<1||options.outWidth>16384||options.outHeight>16384||(long)options.outWidth*options.outHeight>SyncCrypto.MAX_IMAGE_PIXELS)
   throw new IllegalArgumentException("Image dimensions exceed sync limits");
  return options;
 }
 JSONObject prepare(ClipStore.Item item,JSONObject identity) throws Exception {
  // Every large allocation belongs inside this boundary: reading, decoding, conversion,
  // hashing and encrypted-upload preparation. The capture is already saved locally.
  try { return prepareImage(item,identity); }
  catch(OutOfMemoryError unavailable){throw new IllegalArgumentException("Image saved on this phone · not enough memory to sync");}
 }
 private JSONObject prepareImage(ClipStore.Item item,JSONObject identity) throws Exception {
  if(item.image!=null){SyncCrypto.validateImage(item.image);queue(item.image,identity);return item.image;}
  File original=new File(store.imageDir(),item.file);
  if(original.length()>SyncCrypto.MAX_IMAGE_BYTES)throw new IllegalArgumentException("Images over 8 MB stay on this phone");
  byte[] bytes=reader.read(original);BitmapFactory.Options bounds=bounds(bytes);
  String mime=bounds.outMimeType;
  if(!"image/png".equals(mime)&&!"image/jpeg".equals(mime)) {
   Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
   if(bitmap==null)throw new IllegalArgumentException("This image format cannot sync");
   try(ByteArrayOutputStream output=new ByteArrayOutputStream()) {
    if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,output))throw new IOException("Could not encode image");bytes=output.toByteArray();mime="image/png";
   }finally{bitmap.recycle();}
  }
  if(bytes.length>SyncCrypto.MAX_IMAGE_BYTES)throw new IllegalArgumentException("Images over 8 MB stay on this phone");
  JSONObject image=new JSONObject().put("blob",UUID.randomUUID().toString()).put("mime",mime).put("size",bytes.length)
   .put("width",bounds.outWidth).put("height",bounds.outHeight).put("sha256",SyncCrypto.sha256(bytes));
  String file=save(image,bytes);store.imageMetadata(item.id,image,file);
  queue(image,identity);return image;
 }
 String filename(JSONObject image) throws Exception {SyncCrypto.validateImage(image);return image.getString("sha256")+("image/png".equals(image.getString("mime"))?".png":".jpeg");}
 File file(JSONObject image) throws Exception {return new File(store.imageDir(),filename(image));}
 boolean contains(JSONObject image) throws Exception {File file=file(image);return file.isFile()&&file.length()==image.getLong("size")&&SyncCrypto.sha256(reader.read(file)).equals(image.getString("sha256"));}
 /** Throws IllegalArgumentException when the bytes can never match their metadata on this device. */
 static void verify(JSONObject image,byte[] data) throws Exception {
  SyncCrypto.validateImage(image);
  if(data.length!=image.getInt("size")||!SyncCrypto.sha256(data).equals(image.getString("sha256")))throw new IllegalArgumentException("Image checksum mismatch");
  BitmapFactory.Options actual=bounds(data);
  if(actual.outWidth!=image.getInt("width")||actual.outHeight!=image.getInt("height")||!image.getString("mime").equals(actual.outMimeType))throw new IllegalArgumentException("Invalid image metadata");
 }
 String save(JSONObject image,byte[] data) throws Exception {
  verify(image,data);
  File dest=file(image);if(!dest.isFile()||dest.length()!=data.length||!SyncCrypto.sha256(reader.read(dest)).equals(image.getString("sha256")))write(dest,data);return dest.getName();
 }
 File encrypted(JSONObject identity,String blob) throws Exception {
  UUID.fromString(blob);UUID.fromString(identity.getString("group"));return new File(outgoing,identity.getString("group")+"-"+blob+".bin");
 }
 void queue(JSONObject image,JSONObject identity) throws Exception {
  File dest=encrypted(identity,image.getString("blob"));if(dest.isFile())return;
  long total=0;File[] files=outgoing.listFiles();if(files!=null)for(File f:files)total+=f.length();
  if(total+image.getLong("size")+28>128L*1024*1024)throw new IllegalArgumentException("Image queue is full · saved locally");
  byte[] plain=reader.read(file(image));
  write(dest,SyncCrypto.sealImage(SyncCrypto.decode(identity.getString("key")),identity.getString("group"),image.getString("blob"),plain));
 }
 void clean(JSONObject identity,JSONArray pending) throws Exception {
  Set<String> keep=new HashSet<>();
  for(int i=0;i<pending.length();i++){JSONObject event=pending.getJSONObject(i).getJSONObject("envelope");if(event.optInt("v")==2)keep.add(encrypted(identity,event.getString("blob")).getName());}
  File[] files=outgoing.listFiles();if(files!=null)for(File file:files)if(!keep.contains(file.getName()))file.delete();
 }
 private static void write(File dest,byte[] data) throws Exception {
  AtomicFile atomic=new AtomicFile(dest);FileOutputStream out=null;
  try{out=atomic.startWrite();out.write(data);atomic.finishWrite(out);}catch(Exception error){atomic.failWrite(out);throw error;}
 }
}
