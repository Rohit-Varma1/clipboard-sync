package com.rohitvarma.clipboard;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;

/** One-time pairing and one sync preference. Copy and Pin remain the everyday interaction. */
public final class SyncActivity extends Activity {
 private static final int TEXT=0xFFF3F1F8,MUTED=0xFFAAA3B7,ACCENT=0xFFAD9AFF;
 private final Handler main=new Handler(Looper.getMainLooper());
 private SyncEngine engine;
 private OverlayService.PanelBinder service;
 private boolean bound,shownConfigured,shownNeedsPairing;
 private LinearLayout root;
 private TextView status;
 private LinearLayout deviceRows;
 private String shownDevices="";
 private EditText deviceName,joinCode;
 private String incoming="";
 private final Runnable pulse=new Runnable(){public void run(){refresh();main.postDelayed(this,1000);}};
 private final ServiceConnection connection=new ServiceConnection(){
  public void onServiceConnected(ComponentName name,IBinder binder){service=(OverlayService.PanelBinder)binder;engine=service.sync();build();}
  public void onServiceDisconnected(ComponentName name){engine=null;refresh();}
 };
 @Override protected void onCreate(Bundle state){
  super.onCreate(state);incoming=getIntent().getDataString()==null?"":getIntent().getDataString();
  build();Intent service=new Intent(this,OverlayService.class);startForegroundService(service);
  bound=bindService(service,connection,BIND_AUTO_CREATE);
 }
 @Override protected void onResume(){super.onResume();main.post(pulse);}
 @Override protected void onPause(){main.removeCallbacks(pulse);super.onPause();}
 @Override protected void onDestroy(){if(bound)unbindService(connection);main.removeCallbacksAndMessages(null);super.onDestroy();}
 @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);incoming=intent.getDataString()==null?"":intent.getDataString();build();}
 private void build(){
  root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(22),dp(24),dp(22),dp(24));root.setBackgroundColor(0xFF120F18);
  TextView back=label("‹ Clipboard",14,ACCENT);back.setPadding(0,0,0,dp(20));back.setOnClickListener(v->finish());root.addView(back);
  root.addView(label("Across your devices",27,TEXT));
  TextView subtitle=label("Copy once. Paste on any phone.\nPin once. Keep it everywhere.",15,MUTED);subtitle.setPadding(0,dp(8),0,dp(20));root.addView(subtitle);
  status=label(engine==null?"Starting…":engine.status(),14,ACCENT);root.addView(status);
  shownConfigured=engine!=null&&engine.configured();
  shownNeedsPairing=engine!=null&&engine.needsPairing();
  if(shownConfigured)configured();else setup();
  ScrollView scroll=new ScrollView(this);scroll.addView(root);ScreenLayout.show(this,scroll);refresh();
 }
 private void configured(){
  if(engine.needsPairing()) {
   root.addView(button("Pair this phone again",()->new AlertDialog.Builder(this).setTitle("Pair this phone again?")
    .setMessage("Your saved clips and pins stay on this phone. Pending transfers are canceled so you can join using a new pairing code.")
    .setNegativeButton("Cancel",null).setPositiveButton("Continue",(d,w)->engine.pairAgain(this::paired)).show()));
  }
  LinearLayout card=card();Switch enabled=new Switch(this);enabled.setText("Sync enabled");enabled.setTextColor(TEXT);enabled.setChecked(engine.enabled());card.addView(enabled);
  RadioGroup mode=new RadioGroup(this);RadioButton all=radio("All copies","Copy on any paired phone and paste on the others."),pins=radio("Pinned items only","This phone sends and receives pins. Ordinary copies stay local.");
  all.setId(View.generateViewId());pins.setId(View.generateViewId());mode.addView(all);mode.addView(pins);mode.check(engine.pinsOnly()?pins.getId():all.getId());card.addView(mode);
  enabled.setOnCheckedChangeListener((v,on)->engine.options(on,mode.getCheckedRadioButtonId()==pins.getId()));
  mode.setOnCheckedChangeListener((g,id)->engine.options(enabled.isChecked(),id==pins.getId()));
  root.addView(card);
  root.addView(recordingsCard());
  LinearLayout linked=card();linked.addView(label("Your devices",17,TEXT));
  deviceRows=new LinearLayout(this);deviceRows.setOrientation(LinearLayout.VERTICAL);deviceRows.setPadding(0,dp(6),0,dp(6));linked.addView(deviceRows);shownDevices="";fillDevices();
  linked.addView(button("Add a device",()->engine.invite((value,error)->{if(!usable())return;if(error!=null)toast(error);else showInvite(value);})));
  linked.addView(button("Add a browser",()->engine.invite((value,error)->{if(!usable())return;if(error!=null)toast(error);else showBrowserInvite(value);})));
  root.addView(linked);
  TextView note=label("Text, links and images sync with end-to-end encryption. Clips marked sensitive are excluded. Images over 8 MB stay on this phone.\n\nOld copies received after a phone reconnects go into history. They don't replace its current clipboard.",13,MUTED);note.setPadding(0,dp(12),0,0);root.addView(note);
  if(engine.owner())root.addView(button("Reset device pairing…",()->new AlertDialog.Builder(this)
   .setTitle("Reset all device pairing?")
   .setMessage("This disconnects every other phone and replaces the encryption key. Add your remaining devices again afterward. Saved clips and pins stay on this phone; pending transfers are canceled.")
   .setNegativeButton("Cancel",null).setPositiveButton("Reset pairing",(d,w)->engine.resetPairing(this::paired)).show()));
 }
 /** Quick Controls recordings reach the other devices by themselves; this is where to say no, or allow mobile data. */
 private LinearLayout recordingsCard(){
  LinearLayout box=card();box.addView(label("Screen recordings",17,TEXT));
  TextView what=label("When you stop a Quick Controls recording, it lands on your other devices: the Mac and the other phones. Each keeps its copy 3 days, or for good if you pin it. Your original stays here.",13,MUTED);
  what.setPadding(0,dp(8),0,dp(4));box.addView(what);
  Switch send=new Switch(this);send.setText("Send my recordings to my devices");send.setTextColor(TEXT);send.setChecked(SyncVideos.sending(this));
  send.setOnCheckedChangeListener((v,on)->{SyncVideos.sending(this,on);if(on&&!RecordingWatcher.allowed(this))requestPermissions(new String[]{RecordingWatcher.permission()},7);});box.addView(send);
  Switch data=new Switch(this);data.setText("Also over mobile data");data.setTextColor(TEXT);data.setChecked(SyncVideos.mobileData(this));
  data.setOnCheckedChangeListener((v,on)->{if(engine!=null)engine.videos().mobileData(on);});box.addView(data);
  TextView dataNote=label("Off: recordings wait for Wi-Fi, sending and receiving.",12,MUTED);dataNote.setPadding(0,0,0,dp(6));box.addView(dataNote);
  if(!RecordingWatcher.allowed(this)){
   TextView need=label("To send them, Clipboard needs to see your videos. It only ever reads Gesture Control's recordings.",13,ACCENT);need.setPadding(0,dp(8),0,0);box.addView(need);
   box.addView(button("Allow access to recordings",()->requestPermissions(new String[]{RecordingWatcher.permission()},7)));
  }
  return box;
 }
 @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
  super.onRequestPermissionsResult(code,permissions,results);
  if(code!=7)return;
  if(service!=null)service.recordingsChanged();
  build();
 }
 private void setup(){
  if(engine!=null&&engine.pendingReset()) {
   root.addView(label("Device pairing reset is unfinished. Reconnect to complete it; your saved clips remain on this phone.",15,MUTED));
   root.addView(button("Finish pairing reset",()->engine.resetPairing(this::paired)));return;
  }
  LinearLayout pair=card();pair.addView(label("Join your clipboard",18,TEXT));
  deviceName=field("This phone's name",engine==null?Build.MODEL:engine.name(),false);pair.addView(deviceName);
  joinCode=field("Pairing code from another phone",incoming,false);joinCode.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);joinCode.setMinLines(2);joinCode.setMaxLines(4);pair.addView(joinCode);
  pair.addView(label("On your paired phone, open Across your devices → Add a device. Scan its code or paste it here.",13,MUTED));
  pair.addView(button("Pair this phone",()->{if(engine!=null)engine.join(joinCode.getText().toString(),deviceName.getText().toString(),this::paired);}));root.addView(pair);
  LinearLayout create=card();create.addView(label("First phone?",18,TEXT));
  create.addView(label("Start a private clipboard using your relay's one-time setup code. Pairing enables All copies; existing history is kept local.",13,MUTED));
  EditText url=field("Relay address",BuildConfig.SYNC_RELAY_URL,false),secret=field("Private setup code","",true);create.addView(url);create.addView(secret);
  create.addView(button("Create my clipboard",()->{if(engine!=null)engine.create(url.getText().toString(),secret.getText().toString(),deviceName.getText().toString(),(value,error)->{secret.setText("");paired(value,error);});}));root.addView(create);
 }
 private void paired(String value,String error){if(!usable())return;if(error!=null){toast(error);refresh();}else{incoming="";toast(value);build();}}
 private boolean usable(){return !isFinishing()&&!isDestroyed();}
 private void refresh(){
  if(!usable()||status==null)return;
  if(engine==null){status.setText("Sync is unavailable · reopen this screen");return;}
  if(shownConfigured!=engine.configured()||shownNeedsPairing!=engine.needsPairing()){build();return;}
  String videos=engine.videos().summary();
  status.setText(engine.status()+(engine.pending()>0?" · "+engine.pending()+" queued":"")+(videos==null?"":"\n"+videos));
  fillDevices();
 }
 /** One row per paired device; the phone that created the group can remove any other (a lost phone, an old browser). */
 private void fillDevices(){
  if(deviceRows==null||engine==null)return;
  org.json.JSONArray list=engine.devices();String now=list.toString();
  if(now.equals(shownDevices))return;shownDevices=now;deviceRows.removeAllViews();
  int count=list.length();
  TextView total=label(count+" of 25 device slots used",13,MUTED);total.setPadding(0,0,0,dp(4));deviceRows.addView(total);
  for(int i=0;i<count;i++){
   org.json.JSONObject d=list.optJSONObject(i);if(d==null)continue;
   String id=d.optString("id"),name=d.optString("name");boolean web="web".equals(d.optString("kind")),self=id.equals(engine.deviceId()),creator=d.optBoolean("owner");
   LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(6),0,dp(6));
   TextView text=label(name+"\n"+(web?"Browser":"App")+(self?" · this phone":creator?" · created your clipboard":""),15,TEXT);
   row.addView(text,new LinearLayout.LayoutParams(0,-2,1));
   if(engine.owner()&&!self&&!creator){
    Button remove=button("Remove",()->new AlertDialog.Builder(this).setTitle("Remove "+name+"?")
     .setMessage((web?"This browser is signed out at once and forgets every clip it showed.":"This device stops syncing at once. Its saved clips stay on it.")+" To use it again, pair it with a new code.")
     .setNegativeButton("Cancel",null).setPositiveButton("Remove",(dialog,w)->engine.removeDevice(id,(value,error)->{if(!usable())return;toast(error!=null?error:name+" removed");refresh();})).show());
    remove.setContentDescription("Remove "+name);row.addView(remove);
   }
   deviceRows.addView(row);
  }
 }
 /** A browser pairs from a link: scanning this with a phone's camera opens the website with the code, which never
  * reaches the relay (it stays after the #). The copied link pastes into a computer's browser. */
 private void showBrowserInvite(String code){
  String link=BuildConfig.SYNC_RELAY_URL.replaceAll("/$","")+"/#pair="+code.substring(code.indexOf('#')+1);
  try{
   LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(22),dp(12),dp(22),dp(12));
   BitMatrix matrix=new MultiFormatWriter().encode(link,BarcodeFormat.QR_CODE,720,720);
   Bitmap bitmap=Bitmap.createBitmap(720,720,Bitmap.Config.ARGB_8888);
   int[] pixels=new int[720*720];for(int y=0;y<720;y++)for(int x=0;x<720;x++)pixels[y*720+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;bitmap.setPixels(pixels,0,720,0,0,720,720);
   ImageView image=new ImageView(this);image.setImageBitmap(bitmap);image.setContentDescription("Private browser pairing QR code");image.setAdjustViewBounds(true);box.addView(image,new LinearLayout.LayoutParams(-1,-2));
   TextView note=label("On a phone: scan this with its camera; the website opens and pairs.\nOn a computer: copy the link and open it there, or open the website and paste the code.\nExpires in 10 minutes. Anyone with it can see your clips.",14,MUTED);note.setPadding(0,dp(14),0,0);box.addView(note);
   AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Pair a browser").setView(box)
    .setPositiveButton("Done",null).setNeutralButton("Copy link",(d,w)->{
     ClipData clip=ClipData.newPlainText("Private Clipboard browser pairing",link);PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(extras);
     getSystemService(ClipboardManager.class).setPrimaryClip(clip);toast("Pairing link copied");
    }).create();
   dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
  }catch(Exception e){toast("Couldn't display the pairing code");}
 }
 private void showInvite(String code){
  try{
   LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(22),dp(12),dp(22),dp(12));
   BitMatrix matrix=new MultiFormatWriter().encode(code,BarcodeFormat.QR_CODE,720,720);
   Bitmap bitmap=Bitmap.createBitmap(720,720,Bitmap.Config.ARGB_8888);
   int[] pixels=new int[720*720];for(int y=0;y<720;y++)for(int x=0;x<720;x++)pixels[y*720+x]=matrix.get(x,y)?Color.BLACK:Color.WHITE;bitmap.setPixels(pixels,0,720,0,0,720,720);
   ImageView image=new ImageView(this);image.setImageBitmap(bitmap);image.setContentDescription("Private pairing QR code");image.setAdjustViewBounds(true);box.addView(image,new LinearLayout.LayoutParams(-1,-2));
   TextView note=label("Scan with your other phone's camera.\nExpires in 10 minutes. Anyone with this code can join your clipboard.",14,MUTED);note.setPadding(0,dp(14),0,0);box.addView(note);
   AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Pair your other phone").setView(box)
    .setPositiveButton("Done",null).setNeutralButton("Copy pairing code",(d,w)->{
     ClipData clip=ClipData.newPlainText("Private Clipboard pairing",code);PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(extras);
     getSystemService(ClipboardManager.class).setPrimaryClip(clip);toast("Pairing code copied");
    }).create();
   dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
  }catch(Exception e){toast("Couldn't display the pairing code");}
 }
 private LinearLayout card(){
  LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(16),dp(16),dp(16),dp(16));
  GradientDrawable background=new GradientDrawable();background.setColor(0xFF211B2C);background.setCornerRadius(dp(20));box.setBackground(background);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(18);box.setLayoutParams(lp);return box;
 }
 private TextView label(String text,int size,int color){TextView view=new TextView(this);view.setText(text);view.setTextSize(size);view.setTextColor(color);return view;}
 private EditText field(String hint,String value,boolean secret){
  EditText input=new EditText(this);input.setTextColor(TEXT);input.setHintTextColor(MUTED);input.setHint(hint);input.setText(value);input.setTextSize(15);input.setSingleLine(true);
  input.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(10);lp.bottomMargin=dp(10);input.setLayoutParams(lp);return input;
 }
 private Button button(String text,Runnable action){Button button=new Button(this);button.setAllCaps(false);button.setText(text);button.setOnClickListener(v->action.run());return button;}
 private RadioButton radio(String title,String description){RadioButton view=new RadioButton(this);view.setText(title+"\n"+description);view.setTextColor(TEXT);view.setTextSize(14);view.setPadding(0,dp(12),0,dp(12));return view;}
 private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
 private void toast(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
}
