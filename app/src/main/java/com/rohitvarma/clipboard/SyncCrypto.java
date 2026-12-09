package com.rohitvarma.clipboard;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/** AES-256-GCM envelopes. The group key is exchanged in a one-use pairing invitation, never with
 * the relay. Authenticated routing fields prevent ciphertext being transplanted between events. */
final class SyncCrypto {
 static final int MAX_TEXT_BYTES = 24 * 1024;
 /** The most shared pins one order names; the relay keeps at most this many pins. */
 static final int MAX_ORDER = 500;
 static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024, MAX_IMAGE_PIXELS = 32_000_000;
 private static final SecureRandom RANDOM = new SecureRandom();
 static byte[] random(int size) { byte[] bytes = new byte[size]; RANDOM.nextBytes(bytes); return bytes; }
 static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
 static byte[] decode(String text) { return Base64.getUrlDecoder().decode(text); }
 static String token() { return encode(random(32)); }
 static byte[] aad(JSONObject e) throws Exception {
  return (e.getInt("v") + "|" + e.getString("group") + "|" + e.getString("id") + "|" +
   e.getString("origin") + "|" + e.getString("clip") + "|" + e.getString("kind") + "|" + e.getLong("clock") +
   (e.getInt("v") == 2 || e.getInt("v") == 3 ? "|" + e.getString("blob") : ""))
   .getBytes(StandardCharsets.UTF_8);
 }
 static JSONObject seal(byte[] key, JSONObject header, JSONObject payload) throws Exception {
  if (key.length != 32) throw new IllegalArgumentException("Invalid sync key");
  validatePayload(header,payload);
  byte[] plain = payload.toString().getBytes(StandardCharsets.UTF_8);
  if (plain.length > MAX_TEXT_BYTES + 1024) throw new IllegalArgumentException("Text is too large to sync");
  JSONObject result = new JSONObject(header.toString());
  byte[] nonce = random(12);
  Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
  cipher.updateAAD(aad(result));
  result.put("nonce", encode(nonce)); result.put("data", encode(cipher.doFinal(plain)));
  return result;
 }
 static JSONObject open(byte[] key, JSONObject envelope) throws Exception {
  int v = envelope.getInt("v");
  if (key.length != 32 || v < 1 || v > 5) throw new IllegalArgumentException("Unsupported envelope");
  byte[] nonce = decode(envelope.getString("nonce")), data = decode(envelope.getString("data"));
  if (nonce.length != 12 || data.length > MAX_TEXT_BYTES + 1040) throw new IllegalArgumentException("Invalid envelope size");
  Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
  cipher.updateAAD(aad(envelope));
  JSONObject payload = new JSONObject(new String(cipher.doFinal(data), StandardCharsets.UTF_8));
  validatePayload(envelope,payload);
  return payload;
 }
 static void validatePayload(JSONObject envelope,JSONObject payload) throws Exception {
  if(payload.getString("text").getBytes(StandardCharsets.UTF_8).length>MAX_TEXT_BYTES)throw new IllegalArgumentException("Text is too large to sync");
  int v=envelope.getInt("v");
  // Version 4 is the group's pin order: a list of shared pins, nothing else.
  if(v==4) {
   if(!"order".equals(envelope.getString("kind"))||envelope.has("blob")||payload.has("image")||payload.has("video")||!payload.getString("text").isEmpty())throw new IllegalArgumentException("Invalid pin order");
   JSONArray order=payload.getJSONArray("order");
   if(order.length()>MAX_ORDER)throw new IllegalArgumentException("Pin order is too long");
   for(int i=0;i<order.length();i++)java.util.UUID.fromString(order.getString(i));
   return;
  } else if("order".equals(envelope.getString("kind"))||payload.has("order"))throw new IllegalArgumentException("Invalid pin order");
  // Version 5 deletes a clip on every device (sent by the website): its text, or a picture's checksum, and nothing else.
  if(v==5) {
   if(!"delete".equals(envelope.getString("kind"))||envelope.has("blob")||payload.has("image")||payload.has("video")||payload.has("label")||
    payload.has("sha256")&&!payload.getString("sha256").matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid deletion");
   return;
  } else if("delete".equals(envelope.getString("kind"))||payload.has("sha256"))throw new IllegalArgumentException("Invalid deletion");
  if(v==3) {
   JSONObject video=payload.getJSONObject("video");validateVideo(video);
   if(payload.has("image")||!payload.getString("text").isEmpty()||!"copy".equals(envelope.getString("kind"))||!video.getString("blob").equals(envelope.getString("blob")))throw new IllegalArgumentException("Invalid recording reference");
  } else if(payload.has("video"))throw new IllegalArgumentException("Invalid recording version");
  else if(v==2) {
   JSONObject image=payload.getJSONObject("image");validateImage(image);
   if(!payload.getString("text").isEmpty()||!image.getString("blob").equals(envelope.getString("blob")))throw new IllegalArgumentException("Invalid image reference");
  } else if(payload.has("image")||envelope.has("blob"))throw new IllegalArgumentException("Invalid image version");
 }
 static void validateImage(JSONObject image) throws Exception {
  java.util.UUID.fromString(image.getString("blob"));
  long size=image.getLong("size"),width=image.getLong("width"),height=image.getLong("height");
  String mime=image.getString("mime");
  if(size<1||size>MAX_IMAGE_BYTES||width<1||height<1||width>16384||height>16384||width*height>MAX_IMAGE_PIXELS||
   !("image/png".equals(mime)||"image/jpeg".equals(mime))||!image.getString("sha256").matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Image exceeds sync limits");
 }
 static String sha256(byte[] bytes) throws Exception {
  StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))out.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return out.toString();
 }
 private static byte[] imageAad(String group,String blob) {return ("clipboard-image-v1|"+group+"|"+blob).getBytes(StandardCharsets.UTF_8);}
 static byte[] sealImage(byte[] key,String group,String blob,byte[] plain) throws Exception {
  if(key.length!=32||plain.length==0||plain.length>MAX_IMAGE_BYTES)throw new IllegalArgumentException("Image exceeds sync limits");
  byte[] nonce=random(12);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(imageAad(group,blob));
  byte[] encrypted=cipher.doFinal(plain),result=Arrays.copyOf(nonce,encrypted.length+12);System.arraycopy(encrypted,0,result,12,encrypted.length);return result;
 }
 static byte[] openImage(byte[] key,String group,JSONObject image,byte[] encrypted) throws Exception {
  validateImage(image);
  if(key.length!=32||encrypted.length!=image.getInt("size")+28)throw new IllegalArgumentException("Invalid image size");
  Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,Arrays.copyOf(encrypted,12)));
  cipher.updateAAD(imageAad(group,image.getString("blob")));
  byte[] plain=cipher.doFinal(encrypted,12,encrypted.length-12);
  if(!sha256(plain).equals(image.getString("sha256")))throw new IllegalArgumentException("Image checksum mismatch");return plain;
 }

 /** A screen recording travels in parts of {@link #VIDEO_PART} bytes, each sealed on its own. */
 static final int VIDEO_PART = 8 * 1024 * 1024, MAX_VIDEO_PARTS = 256;
 static final java.util.regex.Pattern VIDEO_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9_.-]{1,80}\\.mp4");
 static int videoParts(long size) { return (int) ((size + VIDEO_PART - 1) / VIDEO_PART); }
 static void validateVideo(JSONObject video) throws Exception {
  java.util.UUID.fromString(video.getString("blob"));
  long size=video.getLong("size"),duration=video.getLong("duration"),width=video.getLong("width"),height=video.getLong("height");int parts=video.getInt("parts");
  if(size<1||parts<1||parts>MAX_VIDEO_PARTS||parts!=videoParts(size)||duration<0||duration>86_400_000L||width<0||height<0||width>16384||height>16384||
   !"video/mp4".equals(video.getString("mime"))||!VIDEO_NAME.matcher(video.getString("name")).matches()||!video.getString("sha256").matches("[a-f0-9]{64}"))
   throw new IllegalArgumentException("Recording exceeds sync limits");
 }
 private static byte[] partAad(String group,String blob,int index,int parts) {return ("clipboard-video-v1|"+group+"|"+blob+"|"+index+"|"+parts).getBytes(StandardCharsets.UTF_8);}
 static byte[] sealPart(byte[] key,String group,String blob,int index,int parts,byte[] plain,int length) throws Exception {
  if(key.length!=32||length<1||length>VIDEO_PART||index<0||index>=parts)throw new IllegalArgumentException("Invalid recording part");
  byte[] nonce=random(12);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));cipher.updateAAD(partAad(group,blob,index,parts));
  byte[] result=new byte[length+28];System.arraycopy(nonce,0,result,0,12);cipher.doFinal(plain,0,length,result,12);return result;
 }
 /** The plain bytes of one part; throws when it was altered, moved to another place or another recording. */
 static byte[] openPart(byte[] key,String group,String blob,int index,int parts,byte[] encrypted,int length) throws Exception {
  if(key.length!=32||length<29||length>VIDEO_PART+28||index<0||index>=parts)throw new IllegalArgumentException("Invalid recording part");
  Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,encrypted,0,12));cipher.updateAAD(partAad(group,blob,index,parts));
  return cipher.doFinal(encrypted,12,length-12);
 }
}
