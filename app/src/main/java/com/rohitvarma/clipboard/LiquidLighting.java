package com.rohitvarma.clipboard;

import android.content.Context;

/** Fixed light pairs for Liquid Glass, independent of material geometry and panel colour. */
enum LiquidLighting {
 BLUE_SILVER("blue_silver","Blue & Silver","Cool blue with steel reflections",0xFF287ACF,0xFFB9CADC),
 GRAPHITE("graphite_silver","Graphite & Silver","Quiet slate with silver reflections",0xFF53687C,0xFFB9C5CF),
 BLUE_AMBER("blue_amber","Blue & Amber","Deep blue with warm amber reflections",0xFF287ACF,0xFFE7A43C),
 EMERALD_GOLD("emerald_gold","Emerald & Gold","Deep green with muted gold reflections",0xFF229B78,0xFFC9AD55),
 COBALT_COPPER("cobalt_copper","Cobalt & Copper","Saturated blue against warm copper",0xFF2459D8,0xFFD88437),
 TEAL_EMBER("teal_ember","Teal & Ember","Deep teal with bright orange light",0xFF0A9D92,0xFFED7626),
 FOREST_LIME("forest_lime","Forest & Lime","Dark forest green with sharp lime highlights",0xFF1A714D,0xFFC0D94D),
 ARCTIC_COBALT("arctic_cobalt","Arctic & Cobalt","Icy cyan against rich cobalt blue",0xFF59C9D8,0xFF3F64D8),
 OBSIDIAN_GOLD("obsidian_gold","Obsidian & Gold","Charcoal reflections with strong antique gold",0xFF34434B,0xFFD5AC4E),
 PETROL_CITRUS("petrol_citrus","Petrol & Citrus","Dark petrol blue with vivid citrus light",0xFF156578,0xFFE9C344),
 DRAFT("draft_rose","Original draft","The approved blue and rose lighting",0xFF287ACF,0xFFD47799);

 static final String KEY="liquid_lighting", EDGE_KEY="liquid_edge_light", REFLECTION_KEY="liquid_reflections";
 static int edge(Context context){return Math.max(0,Math.min(100,PanelTheme.prefs(context).getInt(EDGE_KEY,100)));}
 static int reflections(Context context){return Math.max(0,Math.min(100,PanelTheme.prefs(context).getInt(REFLECTION_KEY,100)));}
 static int strength(int c,float strength){
  int out=c&0xFF000000;
  for(int i=0;i<3;i++){int channel=(c>>(16-i*8))&255;out|=Math.round(6+(channel-6)*strength)<<(16-i*8);}
  return out;
 }
 final String id,label,detail;
 final int cool,warm;
 LiquidLighting(String id,String label,String detail,int cool,int warm){this.id=id;this.label=label;this.detail=detail;this.cool=cool;this.warm=warm;}
 static LiquidLighting load(Context context){
  String saved=PanelTheme.prefs(context).getString(KEY,DRAFT.id);
  for(LiquidLighting value:values())if(value.id.equals(saved))return value;
  return DRAFT;
 }
 int accent(){return this==DRAFT?0xFF94E6FF:0xFF000000|((((cool>>16)&255)+255)/2<<16)|((((cool>>8)&255)+255)/2<<8)|(((cool&255)+255)/2);}
 float[] coolRgb(){return rgb(cool);}
 float[] warmRgb(){return rgb(warm);}
 private static float[] rgb(int c){return new float[]{((c>>16)&255)/255f,((c>>8)&255)/255f,(c&255)/255f};}

 /** Same luminance-preserving light mapping as the shader, used by the compatibility material. */
 int map(int color){
  if(this==DRAFT)return color;
  float r=((color>>16)&255)/255f,g=((color>>8)&255)/255f,b=(color&255)/255f;
  float low=Math.min(r,Math.min(g,b)),y=.2126f*r+.7152f*g+.0722f*b;
  float t=Math.max(0,Math.min(1,(r-b+.06f)/.12f));t=t*t*(3-2*t);
  float[] a=coolRgb(),z=warmRgb();float[] hue=new float[3];for(int i=0;i<3;i++)hue[i]=a[i]+(z[i]-a[i])*t;
  float gain=(y-low)/(.2126f*hue[0]+.7152f*hue[1]+.0722f*hue[2]);
  float peak=low+Math.max(hue[0],Math.max(hue[1],hue[2]))*gain;
  float gamut=peak>1?(1-y)/Math.max(.0001f,peak-y):1;
  int out=color&0xFF000000;
  for(int i=0;i<3;i++){float c=y+(low+hue[i]*gain-y)*gamut;out|=Math.round(Math.max(0,Math.min(1,c))*255)<<(16-i*8);}
  return out;
 }
}
