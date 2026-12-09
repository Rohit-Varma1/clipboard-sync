package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.util.LruCache;
import java.io.DataInputStream;

/** Optical Liquid Glass. Native geometry with measured rim light and foreground-free face fields. */
final class LiquidGlassSurface extends Drawable {
 static final int SHELL=0, CARD=1, CONTROL=4, CLOSE=5, CHIP=6, SELECTED=7, ACTION=8, WARM_ACTION=9;
 private final int material;
 private final float density;
 private final boolean blurred;
 private final LiquidLighting lighting;
 private final int edgeLevel,reflectionLevel;
 private final float cornerDp;
 private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
 private Shader optical;
 private int alpha=255;

 LiquidGlassSurface(int material,float density,boolean blurred){this(material,density,blurred,LiquidLighting.DRAFT);}
 LiquidGlassSurface(int material,float density,boolean blurred,LiquidLighting lighting){this(material,density,blurred,lighting,100,100);}
 LiquidGlassSurface(int material,float density,boolean blurred,LiquidLighting lighting,int edgeLevel,int reflectionLevel){this(material,density,blurred,lighting,edgeLevel,reflectionLevel,0);}
 LiquidGlassSurface(int material,float density,boolean blurred,LiquidLighting lighting,int edgeLevel,int reflectionLevel,float cornerDp){this.material=material;this.density=density;this.blurred=blurred;this.lighting=lighting;this.edgeLevel=edgeLevel;this.reflectionLevel=reflectionLevel;this.cornerDp=cornerDp;}
 static void prepare(Context context){if(android.os.Build.VERSION.SDK_INT>=33)Optics.prepare(context);}

 @Override protected void onBoundsChange(Rect b){
  if(android.os.Build.VERSION.SDK_INT>=33)optical=Optics.get(b.width(),b.height(),density,material,blurred,lighting,edgeLevel,reflectionLevel,cornerDp);
 }
 @Override public void draw(Canvas canvas){
  Rect b=getBounds();if(b.isEmpty())return;
  paint.setAlpha(alpha);paint.setStyle(Paint.Style.FILL);
  if(optical!=null&&canvas.isHardwareAccelerated()){
   int save=canvas.save();canvas.translate(b.left,b.top);paint.setShader(optical);
   canvas.drawRect(0,0,b.width(),b.height(),paint);canvas.restoreToCount(save);return;
  }
  // Android 12 / non-hardware fallback retains readable native controls.
  paint.setShader(new LinearGradient(b.left,b.top,b.right,b.bottom,
   material==SELECTED?new int[]{LiquidLighting.strength(lighting.map(0xFF96F2FF),(material==SELECTED?.25f+.75f*reflectionLevel/100f:reflectionLevel/100f)),LiquidLighting.strength(lighting.map(0xFF3684DA),(material==SELECTED?.25f+.75f*reflectionLevel/100f:reflectionLevel/100f))}:new int[]{LiquidLighting.strength(lighting.map(0xE7446488),(material==SELECTED?.25f+.75f*reflectionLevel/100f:reflectionLevel/100f)),LiquidLighting.strength(lighting.map(0xED17283F),(material==SELECTED?.25f+.75f*reflectionLevel/100f:reflectionLevel/100f)),LiquidLighting.strength(lighting.map(0xE65C394D),(material==SELECTED?.25f+.75f*reflectionLevel/100f:reflectionLevel/100f))},null,Shader.TileMode.CLAMP));
  float radius=radius();canvas.drawRoundRect(new RectF(b),radius,radius,paint);
  paint.setShader(null);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(density);
  paint.setColor(LiquidLighting.strength(lighting.map(0xB3DBEFFF),edgeLevel/100f));RectF line=new RectF(b);line.inset(density,density);canvas.drawRoundRect(line,radius,radius,paint);
 }
 private float radius(){Rect b=getBounds();return cornerDp>0?cornerDp*density:material==SHELL?b.width()*70f/614f:material<4?b.width()*46f/553f:Math.min(b.width(),b.height())*.5f;}
 @Override public void getOutline(Outline outline){outline.setRoundRect(getBounds(),radius());}
 @Override public void setAlpha(int value){alpha=value;invalidateSelf();}
 @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
 @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}

 @androidx.annotation.RequiresApi(33)
 private static final class Optics {
  private static BitmapShader edge,face;
  private static boolean unavailable;
  private static final LruCache<String,RuntimeShader> CACHE=new LruCache<>(64);
  private static final String PROGRAM="""
   uniform float2 size;
   uniform float density;
   uniform float variant;
   uniform float translucent;
   uniform float cornerRadius;
   uniform float edgeStrength;
   uniform float reflectionStrength;
   uniform float remapLighting;
   uniform float3 coolLight;
   uniform float3 warmLight;
   float3 recolour(float3 c){
    float low=min(c.r,min(c.g,c.b));
    float y=dot(c,float3(.2126,.7152,.0722));
    float warm=smoothstep(-.06,.06,c.r-c.b);
    float3 hue=mix(coolLight,warmLight,warm);
    float gain=(y-low)/dot(hue,float3(.2126,.7152,.0722));
    float3 mapped=float3(low)+hue*gain;
    float peak=max(mapped.r,max(mapped.g,mapped.b));
    float gamut=peak>1.0?(1.0-y)/max(.0001,peak-y):1.0;
    return mix(c,float3(y)+(mapped-float3(y))*gamut,remapLighting);
   }
   uniform shader edgeLight;
   uniform shader faceLight;
   half4 main(float2 xy){
    float scale=variant<0.5?size.x/614.0:variant<3.5?size.x/553.0:size.y/(variant<4.5?95.0:variant<5.5?75.0:variant<7.5?73.0:70.0);
    float pad=0.7*density;
    float r=variant<0.5?70.0*scale:variant<3.5?46.0*scale:min(size.x,size.y)*0.5-pad;
    if(cornerRadius>0.0)r=cornerRadius;
    r=min(r,min(size.x,size.y)*0.5-pad-0.5);
    float2 h=size*.5-float2(pad),p=xy-size*.5;
    float2 q=abs(p)-(h-float2(r));
    float d=length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;
    float coverage=1.0-smoothstep(-0.65,0.65,d);
    if(coverage<=0.0)return half4(0.0);
    float2 uv=clamp(xy/size,0.0,1.0);
    float3 c=faceLight.eval(float2(uv.x*63.0+.5,variant*64.0+uv.y*63.0+.5)).rgb;
    float faceAmount=variant==7.0?.25+.75*reflectionStrength:reflectionStrength;
    c=mix(float3(.025),c,faceAmount);
    float lightScale=cornerRadius>0.0&&variant>.5&&variant<3.5?min(scale,size.y/(variant==2.0?297.0:337.0)):scale;
    float depth=max(-d,0.0)/lightScale;
    float maxDepth=variant<3.5?32.0:8.0;
    float fade=smoothstep(maxDepth*.75,maxDepth+12.0,depth);
    if(depth<maxDepth+12.0){
     float segment,t;
     if(q.x>0.0&&q.y>0.0){
      float2 n=normalize(max(q,float2(.0001)));
      if(p.x<0.0&&p.y<0.0){segment=4.0;t=atan(n.y,n.x)*.63661977;}
      else if(p.x>0.0&&p.y<0.0){segment=5.0;t=atan(n.x,n.y)*.63661977;}
      else if(p.x>0.0){segment=6.0;t=atan(n.y,n.x)*.63661977;}
      else{segment=7.0;t=atan(n.x,n.y)*.63661977;}
     }else if(q.x>q.y){segment=p.x<0.0?0.0:1.0;t=clamp((xy.y-pad-r)/max(.001,size.y-2.0*(pad+r)),0.0,1.0);}
     else{segment=p.y<0.0?2.0:3.0;t=clamp((xy.x-pad-r)/max(.001,size.x-2.0*(pad+r)),0.0,1.0);}
     float3 rim=edgeLight.eval(float2(clamp(depth/maxDepth*32.0,0.0,32.0)+.5,(variant*8.0+segment)*96.0+t*95.0+.5)).rgb;
     float edgeAmount=variant==7.0?.25+.75*edgeStrength:edgeStrength;
     rim=mix(float3(.025),rim,edgeAmount);
     c=mix(rim,c,fade);
    }
    c=recolour(c);
    float opacity=mix(1.0,translucent,fade)*coverage;
    return half4(half3(clamp(c,0.0,1.0)*opacity),half(opacity));
   }
   """;
  private static BitmapShader load(Context context,String name,int w,int h)throws java.io.IOException{
   try(DataInputStream in=new DataInputStream(new java.io.BufferedInputStream(context.getAssets().open(name),32768))){
    if(in.readInt()!=w||in.readInt()!=h)throw new java.io.IOException("Invalid liquid material "+name);
    int[] pixels=new int[w*h];for(int i=0;i<pixels.length;i++)pixels[i]=in.readInt();
    BitmapShader shader=new BitmapShader(Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888),Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
    shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);return shader;
   }
  }
  static synchronized void prepare(Context context){
   if(face!=null||unavailable)return;
   try{edge=load(context,"liquid-edge.bin",33,7680);face=load(context,"liquid-face.bin",64,640);}
   catch(java.io.IOException|RuntimeException e){unavailable=true;Log.e("OpticalLiquid","Material lookup unavailable",e);}
  }
  static synchronized Shader get(int w,int h,float density,int material,boolean blurred,LiquidLighting lighting,int edgeLevel,int reflectionLevel,float cornerDp){
   if(unavailable||face==null||edge==null||w<1||h<1)return null;
   // The close circle and search pill share a control API but have separate measured optics.
   int variant=material==CONTROL&&w/(float)h<1.2f?CLOSE:material;
   String key=w+":"+h+":"+density+":"+variant+":"+blurred+":"+lighting.id+":"+edgeLevel+":"+reflectionLevel+":"+cornerDp;
   RuntimeShader shader=CACHE.get(key);if(shader!=null)return shader;
   try{
    shader=new RuntimeShader(PROGRAM);shader.setInputShader("edgeLight",edge);shader.setInputShader("faceLight",face);
    shader.setFloatUniform("size",w,h);shader.setFloatUniform("density",density);shader.setFloatUniform("variant",variant);
    shader.setFloatUniform("translucent",blurred?(variant==SHELL?.84f:variant<4?.94f:.96f):1f);
    shader.setFloatUniform("cornerRadius",cornerDp*density);
    shader.setFloatUniform("edgeStrength",edgeLevel/100f);shader.setFloatUniform("reflectionStrength",reflectionLevel/100f);
    shader.setFloatUniform("remapLighting",lighting==LiquidLighting.DRAFT?0f:1f);
    shader.setFloatUniform("coolLight",lighting.coolRgb());shader.setFloatUniform("warmLight",lighting.warmRgb());
    CACHE.put(key,shader);return shader;
   }catch(RuntimeException e){unavailable=true;Log.e("OpticalLiquid","Material shader unavailable",e);return null;}
  }
 }
}
