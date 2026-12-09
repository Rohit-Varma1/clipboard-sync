package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ImageView;
import android.graphics.BitmapFactory;
import java.security.MessageDigest;
import java.io.File;
import java.nio.file.Files;
import org.json.JSONObject;

/** Foreground clipboard fixture in the separate test APK. Exercises the real Android clipboard,
 * Shizuku capture and remote writes. Commands and private pairing handoffs stay in app-private
 * files; ordinary reads return only an exact-match result, never unrelated clipboard content. */
public final class SystemClipboardProbeActivity extends Activity {
 private TextView status;
 private LinearLayout root;
 private ImageView preview;
 @Override public void onCreate(Bundle state) {
  super.onCreate(state);
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
  int pad=Math.round(24*getResources().getDisplayMetrics().density);root.setPadding(pad,pad*3,pad,pad);
  root.setBackgroundColor(0xFF120F18);
  TextView title=new TextView(this);title.setText("Cross-phone clipboard test");title.setTextSize(24);title.setTextColor(0xFFF3F1F8);root.addView(title);
  status=new TextView(this);status.setText("Waiting for a private test command");status.setTextSize(18);status.setTextColor(0xFFAD9AFF);status.setPadding(0,pad,0,0);root.addView(status);
  setContentView(root);
 }
 @Override public void onNewIntent(Intent intent) {super.onNewIntent(intent);setIntent(intent);if(hasWindowFocus())runCommand();}
 @Override public void onWindowFocusChanged(boolean focused) {super.onWindowFocusChanged(focused);if(focused)runCommand();}
 private void runCommand() {
  File commandFile=new File(getFilesDir(),"clipboard-probe.json");
  if(!commandFile.isFile())return;
  getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  JSONObject result=new JSONObject();
  try {
   JSONObject command=new JSONObject(new String(Files.readAllBytes(commandFile.toPath()), java.nio.charset.StandardCharsets.UTF_8));
   Files.delete(commandFile.toPath());
   ClipboardManager clipboard=getSystemService(ClipboardManager.class);
   String action=command.getString("action");
   if("copy".equals(action)) {
    String text=command.getString("text");boolean sensitive=command.optBoolean("sensitive");
    if(!sensitive&&!text.startsWith("CLIPBOARD_CROSS_TEST "))throw new IllegalArgumentException("Synthetic test text required");
    ClipData clip=ClipData.newPlainText(sensitive?"Private pairing handoff":"Cross-phone test",text);
    if(sensitive){PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(extras);}
    clipboard.setPrimaryClip(clip);result.put("ok",true);
    status.setText(sensitive?"Private pairing handoff copied":"Copied on this phone:\n\n"+text);
   }else if("copyImage".equals(action)||"expectImage".equals(action)) {
    String expected=command.getString("sha256");
    if(!expected.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Expected fixture checksum required");
    byte[] bytes;
    if("copyImage".equals(action)) {
     File fixture=new File(getFilesDir(),"image-fixtures/test.png");bytes=Files.readAllBytes(fixture.toPath());
    } else {
     ClipData clip=clipboard.getPrimaryClip();
     if(clip==null||clip.getItemCount()!=1||clip.getItemAt(0).getUri()==null||!clip.getDescription().hasMimeType("image/*"))throw new IllegalStateException("No image on clipboard");
     try(java.io.InputStream in=getContentResolver().openInputStream(clip.getItemAt(0).getUri());java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()) {
      byte[] buffer=new byte[65536];for(int n;(n=in.read(buffer))!=-1;){if(out.size()+n>8*1024*1024)throw new IllegalArgumentException("Image too large");out.write(buffer,0,n);}bytes=out.toByteArray();
     }
    }
    StringBuilder digest=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))digest.append(String.format("%02x",b));
    boolean match=expected.equals(digest.toString());result.put("ok",match);result.put("matches",match);
    if(match){
     if("copyImage".equals(action))clipboard.setPrimaryClip(ClipData.newUri(getContentResolver(),"CLIPBOARD_CROSS_TEST image",TestImageProvider.URI));
     status.setText(("copyImage".equals(action)?"Copied":"Pasted")+" image · exact bytes match");
     if(preview!=null)root.removeView(preview);preview=new ImageView(this);preview.setAdjustViewBounds(true);preview.setImageBitmap(BitmapFactory.decodeByteArray(bytes,0,bytes.length));root.addView(preview);
     getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }else status.setText("Image did not match the expected fixture");
   }else if("expect".equals(action)||"readPairing".equals(action)) {
    ClipData clip=clipboard.getPrimaryClip();
    CharSequence raw=clip!=null&&clip.getItemCount()>0?clip.getItemAt(0).getText():null;
    String text=raw==null?"":raw.toString();
    if("readPairing".equals(action)) {
     if(!text.startsWith("clipboard://pair#")||text.length()>10000)throw new IllegalArgumentException("No pairing code copied");
     result.put("pairing",text);result.put("ok",true);status.setText("Private pairing code ready for the other phone");
    }else {
     String expected=command.getString("text");
     if(!expected.startsWith("CLIPBOARD_CROSS_TEST "))throw new IllegalArgumentException("Synthetic test text required");
     boolean matches=expected.equals(text);result.put("matches",matches);result.put("ok",matches);
     status.setText(matches?"Paste matches exactly:\n\n"+expected:"Paste did not match the expected test text");
     getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
   }else throw new IllegalArgumentException("Unknown test action");
  }catch(Exception error) {
   try{result.put("ok",false);result.put("error",error.getClass().getSimpleName());}catch(Exception ignored){}
   status.setText("Test command failed");
  }
  try{Files.write(new File(getFilesDir(),"clipboard-probe-result.json").toPath(),result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
  catch(Exception ignored){status.setText("Could not save test result");}
 }
}
