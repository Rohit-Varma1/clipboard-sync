package com.rohitvarma.clipboard;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Material selection; existing users keep their current panel until they choose another. */
@android.annotation.SuppressLint("ViewConstructor")
final class PanelAppearanceSection extends LinearLayout {
 private Runnable repaint;
 private final android.content.SharedPreferences.OnSharedPreferenceChangeListener changed=(prefs,key)->{
  if(repaint!=null&&(LiquidLighting.KEY.equals(key)||LiquidLighting.EDGE_KEY.equals(key)||LiquidLighting.REFLECTION_KEY.equals(key)||PanelAppearance.KEY.equals(key)))repaint.run();
 };
 PanelAppearanceSection(Activity activity) {
  super(activity);
  setOrientation(VERTICAL); setPadding(dp(16),dp(16),dp(16),dp(14));
  GradientDrawable bg=new GradientDrawable();bg.setColor(0x14FFFFFF);bg.setCornerRadius(dp(16));setBackground(bg);
  LayoutParams box=new LayoutParams(-1,-2);box.topMargin=dp(20);setLayoutParams(box);
  TextView title=text("Panel style",18,0xFFF3F1F8);title.setTypeface(title.getTypeface(),Typeface.BOLD);addView(title);
  addView(SettingsUi.subtitle(activity,"What the panel is made of."));
  String[] names={PanelAppearance.ORIGINAL,PanelAppearance.SMOKED,PanelAppearance.LIQUID,PanelAppearance.RAIN,PanelAppearance.LENS,PanelAppearance.SNOW,PanelAppearance.SATIN,PanelAppearance.HAZE};
  String[] labels={"Original", "Smoked Crystal", "Optical Liquid Glass", "Rain", "Lens", "Snow", "Satin", "Haze"};
  String[] details={"Coloured glow and frosted cards", "Dark glass, silver edges and clip actions", "Rolled light, selectable lighting, circular actions", "A misted window at night with running drops", "City lights far out of focus", "Slow snowfall past city lights that change colour", "Two-colour silk in slow folds", "Smoke drifting through deep coloured light"};
  TextView[] choices=new TextView[names.length];
  Runnable refresh=()->{
   String selected=PanelAppearance.load(activity);
   for(int i=0;i<names.length;i++) {
    boolean chosen=names[i].equals(selected);
    GradientDrawable outline=new GradientDrawable();outline.setColor(0x00000000);outline.setCornerRadius(dp(16));
    if(chosen)outline.setStroke(dp(1),0xFFCAD3E6);
    if(i==2)choices[i].setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
     new LiquidGlassSurface(LiquidGlassSurface.CHIP,getResources().getDisplayMetrics().density,true,LiquidLighting.load(activity),LiquidLighting.edge(activity),LiquidLighting.reflections(activity)),outline}));
    else if(i==1)choices[i].setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
     new CrystalSurface(CrystalSurface.Kind.CONTROL,getResources().getDisplayMetrics().density,16,true,false),outline}));
    else {outline.setColor(0x14A99BFF);choices[i].setBackground(outline);}
    choices[i].setSelected(chosen);choices[i].setContentDescription(labels[i]+(chosen?", selected":"")+". "+details[i]);
   }
  };
  repaint=refresh;
  for(int i=0;i<names.length;i++) {
   final String value=names[i];TextView choice=text(labels[i]+"\n"+details[i],14,0xFFF3F1F8);
   choice.setPadding(dp(14),dp(12),dp(14),dp(12));choice.setGravity(Gravity.CENTER_VERTICAL);
   choice.setMinHeight(dp(64));choices[i]=choice;
   choice.setOnClickListener(v->{PanelTheme.prefs(activity).edit().putString(PanelAppearance.KEY,value).apply();refresh.run();});
   LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=dp(10);addView(choice,lp);
  }
  TextView hint=text("Applies the next time the panel opens.",12,0xB3FFFFFF);
  hint.setPadding(0,dp(10),0,0);addView(hint);
  if(android.os.Build.VERSION.SDK_INT>=33){
   android.widget.Switch drawn=new android.widget.Switch(activity);
   drawn.setText("Drawn glass with live light");drawn.setTextColor(0xFFF3F1F8);drawn.setTextSize(15);drawn.setMinHeight(dp(48));
   drawn.setChecked(PanelTheme.prefs(activity).getBoolean(GlassLook.ENABLED_KEY,true));
   drawn.setOnCheckedChangeListener((v,on)->PanelTheme.prefs(activity).edit().putBoolean(GlassLook.ENABLED_KEY,on).apply());
   LayoutParams dl=new LayoutParams(-1,-2);dl.topMargin=dp(12);addView(drawn,dl);
   TextView drawnHint=text("Smoked Crystal and Optical Liquid Glass: crisp edges, light that follows your tilt, and every glass setting inside the panel (⋮ → Tune glass). Off brings back the older finish.",12,0xB3FFFFFF);
   drawnHint.setPadding(0,dp(4),0,0);addView(drawnHint);
  }
  refresh.run();
 }
 @Override protected void onAttachedToWindow(){super.onAttachedToWindow();PanelTheme.prefs(getContext()).registerOnSharedPreferenceChangeListener(changed);if(repaint!=null)repaint.run();}
 @Override protected void onDetachedFromWindow(){PanelTheme.prefs(getContext()).unregisterOnSharedPreferenceChangeListener(changed);super.onDetachedFromWindow();}
 private TextView text(String value,int size,int color) {TextView t=new TextView(getContext());t.setText(value);t.setTextSize(size);t.setTextColor(color);return t;}
 private int dp(int value) {return Math.round(value*getResources().getDisplayMetrics().density);}
}
