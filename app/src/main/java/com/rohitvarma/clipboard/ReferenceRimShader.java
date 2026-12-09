package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Log;
import android.util.LruCache;
import androidx.annotation.RequiresApi;
import java.io.DataInputStream;


/** Native rounded glass with measured reference radiance, independent of clip content.
 *  The shared lookup contains only perimeter light samples, never UI text, controls or wallpaper. */
@RequiresApi(33)
final class ReferenceRimShader {
 private static final LruCache<String,RuntimeShader> CACHE=new LruCache<>(16);
 private static BitmapShader radiance;
 private static boolean unavailable;
 private static final String PROGRAM="""
 uniform float2 frameSize;
 uniform float density;
 uniform float opacity;
 uniform shader radiance;
 float haze(float x,float w){float t=x/w;return exp(-t*t);}
half4 main(float2 xy){
 float scale=frameSize.x/622.0;
 float pad=0.7*density;
 float r=min(52.0*scale,min(frameSize.x,frameSize.y)*0.5-pad-0.8*density);
 float2 h=frameSize*0.5-float2(pad),p=xy-frameSize*0.5;
 float2 q=abs(p)-(h-float2(r));
 float d=length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;
 float coverage=1.0-smoothstep(-0.65,0.65,d);
 if(coverage<=0.0)return half4(0.0);
 float depth=max(-d,0.0)/scale;
 float2 uv=xy/frameSize;
 float3 face=float3(0.015,0.019,0.027);
 face+=haze(uv.x-0.34+uv.y*0.27+sin(uv.y*17.0)*0.02,0.07)*haze(uv.y-0.32,0.55)*float3(0.014,0.023,0.038);
 float a=opacity;float3 c=face;
 if(depth<48.0){
  float segment,t;
  if(q.x>0.0&&q.y>0.0){
   float2 n=normalize(max(q,float2(0.0001)));
   if(p.x<0.0&&p.y<0.0){segment=4.0;t=atan(n.y,n.x)*0.63661977;}
   else if(p.x>0.0&&p.y<0.0){segment=5.0;t=atan(n.x,n.y)*0.63661977;}
   else if(p.x>0.0){segment=6.0;t=atan(n.y,n.x)*0.63661977;}
   else{segment=7.0;t=atan(n.x,n.y)*0.63661977;}
  }else if(q.x>q.y){
   segment=p.x<0.0?0.0:1.0;t=clamp((xy.y-pad-r)/(frameSize.y-2.0*(pad+r)),0.0,1.0);
  }else{
   segment=p.y<0.0?2.0:3.0;t=clamp((xy.x-pad-r)/(frameSize.x-2.0*(pad+r)),0.0,1.0);
  }
  float3 light=radiance.eval(float2(clamp(depth,0.0,32.0)+0.5,segment*1024.0+t*1023.0+0.5)).rgb;
  float fade=smoothstep(28.0,48.0,depth);c=mix(light,face,fade);a=mix(1.0,opacity,fade);
 }
 a*=coverage;return half4(half3(clamp(c,0.0,1.0)*a),half(a));
}

 """;
 static synchronized void prepare(Context context){
  if(radiance!=null||unavailable)return;
  try(DataInputStream input=new DataInputStream(new java.io.BufferedInputStream(context.getAssets().open("crystal-rim-radiance.bin"),32768))){
   int width=input.readInt(),height=input.readInt();
   if(width!=33||height!=8192)throw new java.io.IOException("Invalid rim light samples");
   int[] colors=new int[width*height];for(int i=0;i<colors.length;i++)colors[i]=input.readInt();
   Bitmap bitmap=Bitmap.createBitmap(colors,width,height,Bitmap.Config.ARGB_8888);
   radiance=new BitmapShader(bitmap,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
   radiance.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
  }catch(java.io.IOException|RuntimeException e){unavailable=true;Log.e("SmokedCrystal","Reference rim samples unavailable",e);}
 }
 static synchronized Shader get(int width,int height,float density,boolean blurred){
  if(unavailable||radiance==null||width<1||height<1)return null;
  String key=width+":"+height+":"+density+":"+blurred;
  RuntimeShader found=CACHE.get(key);if(found!=null)return found;
  try{
   RuntimeShader shader=new RuntimeShader(PROGRAM);shader.setInputShader("radiance",radiance);
   shader.setFloatUniform("frameSize",width,height);shader.setFloatUniform("density",density);
   shader.setFloatUniform("opacity",blurred?.92f:1f);CACHE.put(key,shader);return shader;
  }catch(RuntimeException e){unavailable=true;Log.e("SmokedCrystal","Reference rim shader unavailable",e);return null;}
 }
 private ReferenceRimShader(){}
}
