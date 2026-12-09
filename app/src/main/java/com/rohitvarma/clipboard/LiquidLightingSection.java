package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.SeekBar;
import android.content.res.ColorStateList;

/** Premade light pairs with previews of the actual glass material. */
@android.annotation.SuppressLint("ViewConstructor")
final class LiquidLightingSection extends LinearLayout {
 private final Activity activity;
 private final SharedPreferences prefs;
 private SeekBar edge,reflections;
 private TextView edgeLabel,reflectionLabel;
 private final TextView[] choices=new TextView[LiquidLighting.values().length];
 private final SharedPreferences.OnSharedPreferenceChangeListener changed=(p,key)->{
  if(LiquidLighting.KEY.equals(key)||LiquidLighting.EDGE_KEY.equals(key)||LiquidLighting.REFLECTION_KEY.equals(key)||PanelAppearance.KEY.equals(key)||GlassLook.ENABLED_KEY.equals(key))refresh();
 };
 LiquidLightingSection(Activity activity){
  super(activity);this.activity=activity;prefs=PanelTheme.prefs(activity);
  setOrientation(VERTICAL);setPadding(dp(16),dp(16),dp(16),dp(14));
  GradientDrawable background=new GradientDrawable();background.setColor(0x14FFFFFF);background.setCornerRadius(dp(16));setBackground(background);
  LayoutParams box=new LayoutParams(-1,-2);box.topMargin=dp(20);setLayoutParams(box);
  TextView title=text("Liquid Glass lighting",18,0xFFF3F1F8);title.setTypeface(title.getTypeface(),Typeface.BOLD);addView(title);
  addView(SettingsUi.subtitle(activity,"Light colours for Liquid Glass's older finish (drawn glass off)."));
  for(LiquidLighting palette:LiquidLighting.values()){
   TextView choice=text(palette.label+"\n"+palette.detail,14,0xFFF3F1F8);
   choice.setPadding(dp(16),dp(14),dp(16),dp(14));choice.setMinHeight(dp(64));choices[palette.ordinal()]=choice;
   choice.setOnClickListener(v->{prefs.edit().putString(LiquidLighting.KEY,palette.id).apply();refresh();});
   LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=dp(10);addView(choice,lp);
  }
  edgeLabel=text("",14,0xFFF3F1F8);edgeLabel.setPadding(0,dp(18),0,0);addView(edgeLabel);
  edge=slider("Edge lighting",LiquidLighting.EDGE_KEY);
  reflectionLabel=text("",14,0xFFF3F1F8);reflectionLabel.setPadding(0,dp(8),0,0);addView(reflectionLabel);
  reflections=slider("Surface reflections",LiquidLighting.REFLECTION_KEY);
  TextView reset=text("Reset lighting strength",13,0xFFF3F1F8);reset.setMinHeight(dp(44));reset.setGravity(android.view.Gravity.CENTER);
  GradientDrawable resetBg=new GradientDrawable();resetBg.setColor(0x16FFFFFF);resetBg.setCornerRadius(dp(12));reset.setBackground(resetBg);
  reset.setOnClickListener(v->prefs.edit().putInt(LiquidLighting.EDGE_KEY,100).putInt(LiquidLighting.REFLECTION_KEY,100).apply());addView(reset);
  TextView hint=text("Lower edge lighting for softer rims. Lower surface reflections for a calmer, darker finish. Applies the next time Liquid Glass opens.",12,0xB3FFFFFF);
  hint.setPadding(0,dp(10),0,0);addView(hint);
  refresh();
 }
 private void refresh(){
  // With drawn glass on, the light colours live in the panel (⋮ → Tune glass), next to their effect.
  boolean visible=PanelAppearance.LIQUID.equals(PanelAppearance.load(activity))&&!GlassLook.enabled(activity);
  setVisibility(visible?VISIBLE:GONE);
  if(!visible)return;
  int edgeValue=LiquidLighting.edge(activity),reflectionValue=LiquidLighting.reflections(activity);
  if(edge!=null){edge.setProgress(edgeValue);edgeLabel.setText(String.format(java.util.Locale.ROOT,"Edge lighting · %d%%",edgeValue));edge.setStateDescription(edgeValue+" percent");}
  if(reflections!=null){reflections.setProgress(reflectionValue);reflectionLabel.setText(String.format(java.util.Locale.ROOT,"Surface reflections · %d%%",reflectionValue));reflections.setStateDescription(reflectionValue+" percent");}
  LiquidGlassSurface.prepare(activity);LiquidLighting selected=LiquidLighting.load(activity);
  for(LiquidLighting palette:LiquidLighting.values()){
   boolean chosen=selected==palette;TextView choice=choices[palette.ordinal()];choice.setSelected(chosen);
   choice.setContentDescription("Liquid lighting: "+palette.label+(chosen?", selected":"")+". "+palette.detail);
   GradientDrawable outline=new GradientDrawable();outline.setColor(0);outline.setCornerRadius(dp(16));
   if(chosen)outline.setStroke(dp(1),0xFFE3EAF2);
   choice.setBackground(new LayerDrawable(new Drawable[]{new LiquidGlassSurface(LiquidGlassSurface.CARD,getResources().getDisplayMetrics().density,true,palette,LiquidLighting.edge(activity),LiquidLighting.reflections(activity)),outline}));
  }
 }
 private SeekBar slider(String description,String key){
  SeekBar bar=new SeekBar(activity);bar.setMax(100);bar.setContentDescription(description);
  bar.setProgressTintList(ColorStateList.valueOf(0xFF80BCA8));bar.setThumbTintList(ColorStateList.valueOf(0xFFA0D5C2));
  LayoutParams lp=new LayoutParams(-1,dp(42));addView(bar,lp);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
   public void onProgressChanged(SeekBar seek,int progress,boolean fromUser){
    if(fromUser){TextView label=LiquidLighting.EDGE_KEY.equals(key)?edgeLabel:reflectionLabel;
     label.setText(String.format(java.util.Locale.ROOT,"%s · %d%%",description,progress));seek.setStateDescription(progress+" percent");}
   }
   public void onStartTrackingTouch(SeekBar seek){}
   public void onStopTrackingTouch(SeekBar seek){prefs.edit().putInt(key,seek.getProgress()).apply();}
  });return bar;
 }
 @Override protected void onAttachedToWindow(){super.onAttachedToWindow();prefs.registerOnSharedPreferenceChangeListener(changed);refresh();}
 @Override protected void onDetachedFromWindow(){prefs.unregisterOnSharedPreferenceChangeListener(changed);super.onDetachedFromWindow();}
 private TextView text(String value,int size,int color){TextView t=new TextView(activity);t.setText(value);t.setTextSize(size);t.setTextColor(color);return t;}
 private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
}
