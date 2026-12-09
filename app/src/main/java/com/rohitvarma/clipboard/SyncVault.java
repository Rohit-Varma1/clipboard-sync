package com.rohitvarma.clipboard;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Pairing credentials are wrapped by a non-exportable Android Keystore key. No Android backup. */
final class SyncVault {
 private static final String ALIAS = "clipboard-sync-v1";
 private final AtomicFile file;
 SyncVault(Context context) { file = new AtomicFile(new File(context.getFilesDir(), "sync-identity.enc")); }
 private SecretKey key() throws Exception {
  KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
  if (!store.containsAlias(ALIAS)) {
   KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
   generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
   generator.generateKey();
  }
  return (SecretKey) store.getKey(ALIAS, null);
 }
 synchronized JSONObject load() throws Exception {
  if (!file.getBaseFile().exists()) return null;
  byte[] data = file.readFully(); if (data.length < 29) throw new IOException("Pairing data is damaged");
  Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
  cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, java.util.Arrays.copyOf(data, 12)));
  return new JSONObject(new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8));
 }
 synchronized void save(JSONObject value) throws Exception {
  Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key());
  byte[] encrypted = cipher.doFinal(value.toString().getBytes(StandardCharsets.UTF_8));
  FileOutputStream out = null;
  try { out = file.startWrite(); out.write(cipher.getIV()); out.write(encrypted); file.finishWrite(out); }
  catch (Exception e) { file.failWrite(out); throw e; }
 }
 synchronized void clear() { file.delete(); }
}
