package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.widget.LinearLayout;
import android.widget.TextView;

@android.annotation.SuppressLint("ViewConstructor")
final class PanelLayoutSection extends LinearLayout {
 private final Activity activity;
 private final TextView[] choices=new TextView[PanelLayout.values().length];
 private final SharedPreferences.OnSharedPreferenceChangeListener changed=(p,key)->{if(PanelLayout.KEY.equals(key))refresh();};
 PanelLayoutSection(Activity activity){
  super(activity);this.activity=activity;setOrientation(VERTICAL);setPadding(dp(16),dp(16),dp(16),dp(14));
  GradientDrawable bg=new GradientDrawable();bg.setColor(0x14FFFFFF);bg.setCornerRadius(dp(16));setBackground(bg);
  LayoutParams box=new LayoutParams(-1,-2);box.topMargin=dp(20);setLayoutParams(box);
  TextView title=text("Panel layout",18);title.setTypeface(title.getTypeface(),Typeface.BOLD);addView(title);
  addView(SettingsUi.subtitle(activity,"How your clips are arranged."));
  for(PanelLayout layout:PanelLayout.values()){
   TextView choice=text(layout.label+"\n"+layout.detail,14);choice.setPadding(dp(14),dp(12),dp(14),dp(12));choice.setMinHeight(dp(64));
   choice.setOnClickListener(v->PanelTheme.prefs(activity).edit().putString(PanelLayout.KEY,layout.id).apply());choices[layout.ordinal()]=choice;
   LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=dp(10);addView(choice,lp);
  }
  TextView hint=text("Applies the next time the panel opens.",12);hint.setTextColor(0xB3FFFFFF);hint.setPadding(0,dp(10),0,0);addView(hint);refresh();
 }
 private void refresh(){for(PanelLayout layout:PanelLayout.values()){
  boolean chosen=layout==PanelLayout.load(activity);TextView choice=choices[layout.ordinal()];choice.setSelected(chosen);
  choice.setContentDescription("Panel layout: "+layout.label+(chosen?", selected":"")+". "+layout.detail);
  GradientDrawable bg=new GradientDrawable();bg.setCornerRadius(dp(14));bg.setColor(chosen?0x266D9E90:0x10FFFFFF);
  if(chosen)bg.setStroke(dp(1),0xFFBBCFD0);choice.setBackground(bg);
 }}
 @Override protected void onAttachedToWindow(){super.onAttachedToWindow();PanelTheme.prefs(activity).registerOnSharedPreferenceChangeListener(changed);refresh();}
 @Override protected void onDetachedFromWindow(){PanelTheme.prefs(activity).unregisterOnSharedPreferenceChangeListener(changed);super.onDetachedFromWindow();}
 private TextView text(String value,int size){TextView t=new TextView(activity);t.setText(value);t.setTextSize(size);t.setTextColor(0xFFF3F1F8);return t;}
 private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
}
