package com.rohitvarma.clipboard;

import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class SyncCryptoTest {
 private JSONObject header() throws Exception { return new JSONObject().put("v",1).put("group",UUID.randomUUID()).put("id",UUID.randomUUID()).put("clip",UUID.randomUUID()).put("origin",UUID.randomUUID()).put("kind","copy").put("clock",1); }
 @Test public void exactTextRoundTripAndRandomNonce() throws Exception {
  byte[] key=SyncCrypto.random(32); JSONObject payload=new JSONObject().put("text","  नमस्ते 🌍\ncode\t ");
  JSONObject first=SyncCrypto.seal(key,header(),payload), second=SyncCrypto.seal(key,header(),payload);
  assertEquals(payload.getString("text"),SyncCrypto.open(key,first).getString("text"));
  assertNotEquals(first.getString("nonce"),second.getString("nonce"));
  assertFalse(first.toString().contains("नमस्ते"));
 }
 @Test public void routingAndContentTamperingAreRejected() throws Exception {
  byte[] key=SyncCrypto.random(32);JSONObject envelope=SyncCrypto.seal(key,header(),new JSONObject().put("text","private"));
  for(String field:new String[]{"group","id","origin","clip","kind","clock"}) {
   JSONObject changed=new JSONObject(envelope.toString());changed.put(field,field.equals("clock")?2:"changed");
   assertThrows(Exception.class,()->SyncCrypto.open(key,changed));
  }
  byte[] data=SyncCrypto.decode(envelope.getString("data"));data[0]^=1;envelope.put("data",SyncCrypto.encode(data));
  assertThrows(Exception.class,()->SyncCrypto.open(key,envelope));
 }
 /** Envelopes sealed by the website (relay/web/crypto.js) open here exactly. */
 @Test public void websiteEnvelopesOpen() throws Exception {
  JSONObject fixture=new JSONObject(java.nio.file.Files.readString(java.nio.file.Path.of("../test-fixtures/web-envelopes.json")));
  byte[] key=SyncCrypto.decode(fixture.getString("key"));
  assertEquals("From the browser नमस्ते 🌍\nline 2",SyncCrypto.open(key,fixture.getJSONObject("copy")).getString("text"));
  assertEquals("Named in browser",SyncCrypto.open(key,fixture.getJSONObject("pin")).getString("label"));
  JSONObject deletion=SyncCrypto.open(key,fixture.getJSONObject("del"));
  assertEquals("a".repeat(64),deletion.getString("sha256"));assertEquals("",deletion.getString("text"));
 }
 @Test public void deletionIsOnlyVersionFive() throws Exception {
  byte[] key=SyncCrypto.random(32);JSONObject del=header().put("v",5).put("kind","delete");
  JSONObject sealed=SyncCrypto.seal(key,del,new JSONObject().put("text","gone").put("name","Browser"));
  assertEquals("gone",SyncCrypto.open(key,sealed).getString("text"));
  assertThrows(Exception.class,()->SyncCrypto.seal(key,header().put("kind","delete"),new JSONObject().put("text","x")));
  assertThrows(Exception.class,()->SyncCrypto.seal(key,header().put("v",5),new JSONObject().put("text","x")));
  assertThrows(Exception.class,()->SyncCrypto.seal(key,header().put("v",5).put("kind","delete"),new JSONObject().put("text","x").put("label","n")));
  assertThrows(Exception.class,()->SyncCrypto.seal(key,header().put("v",5).put("kind","delete"),new JSONObject().put("text","x").put("sha256","not-hex")));
  assertThrows(Exception.class,()->SyncCrypto.seal(key,header(),new JSONObject().put("text","x").put("sha256","a".repeat(64))));
 }
 private JSONObject orderHeader() throws Exception { return header().put("v",4).put("kind","order"); }
 private JSONObject order(int count) throws Exception {
  org.json.JSONArray list=new org.json.JSONArray();for(int i=0;i<count;i++)list.put(UUID.randomUUID().toString());
  return new JSONObject().put("text","").put("name","Pixel").put("order",list);
 }
 @Test public void pinOrderRoundTripsAsVersionFour() throws Exception {
  byte[] key=SyncCrypto.random(32);JSONObject payload=order(3);
  JSONObject envelope=SyncCrypto.seal(key,orderHeader(),payload);
  assertEquals(payload.getJSONArray("order").toString(),SyncCrypto.open(key,envelope).getJSONArray("order").toString());
  assertFalse(envelope.has("blob"));
  JSONObject moved=new JSONObject(envelope.toString()).put("kind","pin");
  assertThrows(Exception.class,()->SyncCrypto.open(key,moved));
 }
 @Test public void fiveHundredPinsFitOneOrder() throws Exception {
  byte[] key=SyncCrypto.random(32);JSONObject envelope=SyncCrypto.seal(key,orderHeader(),order(SyncCrypto.MAX_ORDER));
  assertTrue("fits the relay's 45000-character limit",envelope.getString("data").length()<=45000);
  assertEquals(SyncCrypto.MAX_ORDER,SyncCrypto.open(key,envelope).getJSONArray("order").length());
  assertThrows(Exception.class,()->SyncCrypto.seal(key,orderHeader(),order(SyncCrypto.MAX_ORDER+1)));
 }
 @Test public void anOrderIsOnlyAnOrder() throws Exception {
  byte[] key=SyncCrypto.random(32);
  assertThrows("an order in a version-1 envelope",Exception.class,()->SyncCrypto.seal(key,header(),order(2)));
  assertThrows("version 4 that isn't an order",Exception.class,()->SyncCrypto.seal(key,header().put("v",4),order(2)));
  assertThrows("an order kind without a list",Exception.class,()->SyncCrypto.seal(key,orderHeader(),new JSONObject().put("text","")));
  assertThrows("an order with text",Exception.class,()->SyncCrypto.seal(key,orderHeader(),order(1).put("text","x")));
  assertThrows("an order naming something that isn't a clip id",Exception.class,()->SyncCrypto.seal(key,orderHeader(),new JSONObject().put("text","").put("order",new org.json.JSONArray().put("../x"))));
  assertThrows("a copy in a version-1 envelope with kind order",Exception.class,()->SyncCrypto.seal(key,header().put("kind","order"),new JSONObject().put("text","x")));
 }
 @Test public void wrongKeyRejected() throws Exception {
  JSONObject envelope=SyncCrypto.seal(SyncCrypto.random(32),header(),new JSONObject().put("text","private"));
  assertThrows(Exception.class,()->SyncCrypto.open(SyncCrypto.random(32),envelope));
 }
}
