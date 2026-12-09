package com.rohitvarma.clipboard;

import java.nio.file.*;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SyncImageTest {
 private JSONObject fixture() throws Exception {return new JSONObject(Files.readString(Path.of("../test-fixtures/image-wire.json")));}
 @Test public void decryptsIndependentNodeImageAndDescriptor() throws Exception {
  JSONObject f=fixture();byte[] key=SyncCrypto.decode(f.getString("key"));
  JSONObject payload=SyncCrypto.open(key,f.getJSONObject("envelope"));
  assertEquals(f.getJSONObject("image").toString(),payload.getJSONObject("image").toString());
  assertArrayEquals(SyncCrypto.decode(f.getString("png")),SyncCrypto.openImage(key,f.getString("group"),payload.getJSONObject("image"),SyncCrypto.decode(f.getString("encrypted"))));
 }
 @Test public void imageAuthenticatesBytesGroupAndReference() throws Exception {
  JSONObject f=fixture(),image=f.getJSONObject("image");byte[] key=SyncCrypto.decode(f.getString("key")),plain=SyncCrypto.decode(f.getString("png"));
  byte[] encrypted=SyncCrypto.sealImage(key,f.getString("group"),image.getString("blob"),plain);
  assertArrayEquals(plain,SyncCrypto.openImage(key,f.getString("group"),image,encrypted));
  encrypted[17]^=1;assertThrows(Exception.class,()->SyncCrypto.openImage(key,f.getString("group"),image,encrypted));
  byte[] known=SyncCrypto.decode(f.getString("encrypted"));
  assertThrows(Exception.class,()->SyncCrypto.openImage(key,"another-group",image,known));
  JSONObject other=new JSONObject(image.toString()).put("blob","00000000-0000-4000-8000-000000000099");
  assertThrows(Exception.class,()->SyncCrypto.openImage(key,f.getString("group"),other,known));
  JSONObject moved=new JSONObject(f.getJSONObject("envelope").toString()).put("blob",other.getString("blob"));
  assertThrows(Exception.class,()->SyncCrypto.open(key,moved));
 }
 @Test public void rejectsOversizeTraversalAndInvalidMetadata() throws Exception {
  JSONObject image=fixture().getJSONObject("image");
  assertThrows(Exception.class,()->SyncCrypto.validateImage(new JSONObject(image.toString()).put("size",SyncCrypto.MAX_IMAGE_BYTES+1)));
  assertThrows(Exception.class,()->SyncCrypto.validateImage(new JSONObject(image.toString()).put("width",32000)));
  assertThrows(Exception.class,()->SyncCrypto.validateImage(new JSONObject(image.toString()).put("sha256","../../private")));
  assertThrows(Exception.class,()->SyncCrypto.validateImage(new JSONObject(image.toString()).put("blob","../../private")));
  assertThrows(Exception.class,()->SyncCrypto.validateImage(new JSONObject(image.toString()).put("mime","text/html")));
 }
}
