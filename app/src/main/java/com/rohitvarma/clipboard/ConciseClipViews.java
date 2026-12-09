package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.Locale;
import static com.rohitvarma.clipboard.PanelStyle.*;

/** Native views shared by the three approved concise layouts. No clip content is changed. */
final class ConciseClipViews {
 interface Actions {
  void thumbnail(ClipStore.Item item,ImageView image);
  void copy(ClipStore.Item item);void pin(ClipStore.Item item);void preview(ClipStore.Item item);
  void share(ClipStore.Item item);void delete(ClipStore.Item item);boolean move(long id,int step);
 }
 private final Context context;private final PanelStyle style;private final Actions actions;
 ConciseClipViews(Context context,PanelStyle style,Actions actions){this.context=context;this.style=style;this.actions=actions;}
 LinearLayout item(ClipStore.Item it,long now,int index,boolean card,boolean current){
  LinearLayout root=column();root.setPadding(dp(card?14:8),dp(card?10:9),dp(card?10:4),dp(card?6:9));
  // Living colour marks the clip on the clipboard; the other styles keep their look.
  root.setBackground(card?style.card(it.pinned,style.living&&current,index):style.ripple(null,4));
  if(it.pinned)root.setForeground(style.pinMark(card));
  if(card){
   root.setPadding(dp(14),dp(9),dp(9),dp(6));
   FrameLayout frame=new FrameLayout(context);frame.setMinimumHeight(dp(70));LinearLayout words=column();words.setPadding(0,0,dp(42),0);
   TextView title=title(it,17);title.setPadding(0,0,dp(it.pinned?28:0),0);words.addView(title);
   TextView excerpt=excerpt(it,14);if(excerpt.length()>0){excerpt.setPadding(0,dp(3),0,dp(3));words.addView(excerpt);}
   LinearLayout meta=metadata(it,now);meta.setMinimumHeight(dp(27));words.addView(meta);frame.addView(words,new FrameLayout.LayoutParams(-1,-2));
   if(visual(it)){ImageView image=thumbnail(it);FrameLayout.LayoutParams imageLp=new FrameLayout.LayoutParams(dp(30),dp(30),Gravity.END|Gravity.TOP);imageLp.rightMargin=dp(it.pinned?70:38);frame.addView(image,imageLp);title.setPadding(0,0,dp(it.pinned?62:30),0);}
   if(it.pinned){FrameLayout.LayoutParams pinLp=new FrameLayout.LayoutParams(dp(28),dp(28),Gravity.END|Gravity.TOP);pinLp.rightMargin=dp(36);frame.addView(pin(it),pinLp);}
   frame.addView(more(it),new FrameLayout.LayoutParams(dp(36),dp(36),Gravity.END|Gravity.TOP));
   frame.addView(copy(it,true),new FrameLayout.LayoutParams(dp(36),dp(36),Gravity.END|Gravity.BOTTOM));
   root.addView(frame,new LinearLayout.LayoutParams(-1,-2));
  }else{
   LinearLayout line=row();
   if(visual(it))line.addView(thumbnail(it),thumbParams(44));
   else if(it.pinned)line.addView(pin(it),new LinearLayout.LayoutParams(dp(24),dp(40)));
   else line.addView(new View(context),new LinearLayout.LayoutParams(dp(24),1));
   LinearLayout words=column();words.addView(title(it,17));TextView excerpt=excerpt(it,13);
   if(excerpt.length()>0){excerpt.setPadding(0,dp(3),0,0);words.addView(excerpt);}
   View meta=metadata(it,now);LinearLayout.LayoutParams mlp=new LinearLayout.LayoutParams(-1,-2);mlp.topMargin=dp(5);words.addView(meta,mlp);
   line.addView(words,new LinearLayout.LayoutParams(0,-2,1));
   line.addView(copy(it,false),new LinearLayout.LayoutParams(dp(40),dp(44)));
   line.addView(more(it),new LinearLayout.LayoutParams(dp(32),dp(44)));root.addView(line);
  }
  root.setOnClickListener(v->actions.copy(it));return root;
 }
 LinearLayout tile(ClipStore.Item it,int index){
  LinearLayout root=column();root.setPadding(dp(10),dp(5),dp(6),dp(6));root.setBackground(style.card(true,false,index));root.setForeground(style.pinMark(true));
  LinearLayout top=row();ImageView badge=pin(it);badge.setPadding(dp(5),dp(6),dp(5),dp(6));badge.setBackground(style.ripple(style.control(14),14));top.addView(badge,new LinearLayout.LayoutParams(dp(28),dp(28)));top.addView(new View(context),new LinearLayout.LayoutParams(0,1,1));top.addView(more(it),new LinearLayout.LayoutParams(dp(28),dp(28)));root.addView(top);
  TextView title=title(it,14);root.addView(title);
  LinearLayout bottom=row();TextView excerpt=excerpt(it,11);bottom.addView(excerpt,new LinearLayout.LayoutParams(0,-2,1));ImageView copy=copy(it,false);copy.setPadding(dp(4),dp(4),dp(4),dp(4));bottom.addView(copy,new LinearLayout.LayoutParams(dp(28),dp(28)));root.addView(bottom);
  root.setOnClickListener(v->actions.copy(it));root.setOnLongClickListener(v->{actions.preview(it);return true;});return root;
 }
 private ImageView thumbnail(ClipStore.Item it){ImageView image=new ImageView(context);image.setImageResource(R.drawable.ic_image);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setContentDescription(VideoClips.is(it)?"Screen recording still":"Saved image thumbnail");style.clip(image,6);actions.thumbnail(it,image);return image;}
 private LinearLayout.LayoutParams thumbParams(int size){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(size),dp(size));lp.rightMargin=dp(8);return lp;}
 private TextView title(ClipStore.Item it,int size){TextView t=style.text(headline(it),size,TEXT,500);t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);t.setLetterSpacing(-.015f);return t;}
 private TextView excerpt(ClipStore.Item it,int size){TextView t=style.text(summary(it),size,MUTED,400);t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);return t;}
 private LinearLayout metadata(ClipStore.Item it,long now){
  LinearLayout row=row();row.setTag("clip-meta");ImageView device=new ImageView(context);device.setImageResource(it.source!=null&&it.source.toLowerCase(Locale.ROOT).contains("mac")?R.drawable.ic_device_desktop:R.drawable.ic_device_phone);
  device.setImageTintList(ColorStateList.valueOf(style.living?style.livingText(FAINT):MUTED));device.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(14),dp(14));lp.rightMargin=dp(7);row.addView(device,lp);
  TextView text=style.text((it.source==null?"This phone":it.source)+" · "+style.ago(it.time,now),11,style.living?FAINT:MUTED,400);text.setSingleLine(true);text.setEllipsize(TextUtils.TruncateAt.END);row.addView(text,new LinearLayout.LayoutParams(0,-2,1));return row;
 }
 private ImageView pin(ClipStore.Item it){ImageView pin=style.icon(R.drawable.ic_pin,style.accent(),"Unpin",()->actions.pin(it));pin.setPadding(dp(7),dp(8),dp(7),dp(8));return pin;}
 private ImageView copy(ClipStore.Item it,boolean glass){
  ImageView copy=style.icon(R.drawable.ic_copy,TEXT,"image".equals(it.kind)?"Copy image":VideoClips.is(it)?"Copy recording":"Copy clip",()->actions.copy(it));copy.setPadding(dp(10),dp(8),dp(10),dp(8));
  if(glass)copy.setBackground(style.ripple(style.control(20),20));return copy;
 }
 private ImageView more(ClipStore.Item it){ImageView more=style.icon(R.drawable.ic_more,MUTED,"Clip actions",()->{});more.setPadding(dp(9),dp(8),dp(9),dp(8));more.setOnClickListener(v->menu(v,it));return more;}
 private void menu(View anchor,ClipStore.Item it){
  PopupMenu popup=new PopupMenu(context,anchor,Gravity.END);
  popup.getMenu().add("Preview & edit").setOnMenuItemClickListener(m->{actions.preview(it);return true;});
  popup.getMenu().add("Share clip").setOnMenuItemClickListener(m->{actions.share(it);return true;});
  popup.getMenu().add(it.pinned?"Unpin":"Pin").setOnMenuItemClickListener(m->{actions.pin(it);return true;});
  if(it.pinned){popup.getMenu().add("Move pin up").setOnMenuItemClickListener(m->{actions.move(it.id,-1);return true;});popup.getMenu().add("Move pin down").setOnMenuItemClickListener(m->{actions.move(it.id,1);return true;});}
  popup.getMenu().add("Delete clip").setOnMenuItemClickListener(m->{actions.delete(it);return true;});popup.show();
 }
 private String headline(ClipStore.Item it){
  if(it.label!=null&&!it.label.isBlank())return it.label;
  if("image".equals(it.kind))return "Saved image";
  if(VideoClips.is(it))return "Screen recording";
  String text=it.value==null?"":it.value.strip();int end=text.indexOf('\n');return end>0?text.substring(0,end):text;
 }
 private String summary(ClipStore.Item it){
  if("image".equals(it.kind))return "Image · tap to copy";
  if(VideoClips.is(it))return VideoClips.line(it);
  String text=it.value==null?"":it.value.strip();if(it.label!=null&&!it.label.isBlank())return text.replaceAll("\\s*\\n\\s*"," · ");
  int end=text.indexOf('\n');return end>0?text.substring(end+1).strip().replaceAll("\\s*\\n\\s*"," · "):"";
 }
 private static boolean visual(ClipStore.Item it){return it.file!=null&&("image".equals(it.kind)||VideoClips.is(it));}
 private LinearLayout column(){LinearLayout box=new LinearLayout(context);box.setOrientation(LinearLayout.VERTICAL);return box;}
 private LinearLayout row(){LinearLayout box=new LinearLayout(context);box.setGravity(Gravity.CENTER_VERTICAL);return box;}
 private int dp(int v){return style.dp(v);}
}
