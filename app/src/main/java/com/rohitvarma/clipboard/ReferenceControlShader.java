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

/** Native card materials derived from the reference control surfaces.
 *  Controls, text and actions are separate Android views, never painted into the material. */
@RequiresApi(33)
final class ReferenceControlShader {
 private static final LruCache<String,RuntimeShader> CACHE=new LruCache<>(48);
 private static BitmapShader edge,face;
 private static boolean unavailable;
 private static final String PROGRAM="""
 uniform float2 cardSize;
 uniform float density;
 uniform float variant;
 uniform float baseHeight;
 uniform shader edgeLight;
 uniform shader faceLight;
 half4 main(float2 xy){
  float scale=cardSize.y/baseHeight,pad=0.7*density;
  float r=min(cardSize.x,cardSize.y)*0.5-pad-0.8*density;
  float2 h=cardSize*0.5-float2(pad),p=xy-cardSize*0.5;
  float2 q=abs(p)-(h-float2(r));
  float d=length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;
  float coverage=1.0-smoothstep(-0.65,0.65,d);
  if(coverage<=0.0)return half4(0.0);
  float2 uv=clamp(xy/cardSize,0.0,1.0);
  float3 colour=faceLight.eval(float2(uv.x*31.0+0.5,variant*32.0+uv.y*31.0+0.5)).rgb;
  float depth=max(-d,0.0)/scale;
  if(depth<20.0){
   float segment,t;
   if(q.x>0.0&&q.y>0.0){
    float2 n=normalize(max(q,float2(0.0001)));
    if(p.x<0.0&&p.y<0.0){segment=4.0;t=atan(n.y,n.x)*0.63661977;}
    else if(p.x>0.0&&p.y<0.0){segment=5.0;t=atan(n.x,n.y)*0.63661977;}
    else if(p.x>0.0){segment=6.0;t=atan(n.y,n.x)*0.63661977;}
    else{segment=7.0;t=atan(n.x,n.y)*0.63661977;}
   }else if(q.x>q.y){segment=p.x<0.0?0.0:1.0;t=clamp((xy.y-pad-r)/max(0.001,cardSize.y-2.0*(pad+r)),0.0,1.0);}
   else{segment=p.y<0.0?2.0:3.0;t=clamp((xy.x-pad-r)/max(0.001,cardSize.x-2.0*(pad+r)),0.0,1.0);}
   float3 rim=edgeLight.eval(float2(clamp(depth,0.0,8.0)+0.5,(variant*8.0+segment)*128.0+t*127.0+0.5)).rgb;
   colour=mix(rim,colour,smoothstep(5.0,20.0,depth));
  }
  return half4(half3(clamp(colour,0.0,1.0)*coverage),half(coverage));
 }
 """;
 private static BitmapShader load(Context context,String name,int expectedWidth,int expectedHeight)throws java.io.IOException{
  try(DataInputStream input=new DataInputStream(new java.io.BufferedInputStream(context.getAssets().open(name),32768))){
   int width=input.readInt(),height=input.readInt();
   if(width!=expectedWidth||height!=expectedHeight)throw new java.io.IOException("Invalid card light samples");
   int[] colors=new int[width*height];for(int i=0;i<colors.length;i++)colors[i]=input.readInt();
   BitmapShader shader=new BitmapShader(Bitmap.createBitmap(colors,width,height,Bitmap.Config.ARGB_8888),Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
   shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);return shader;
  }
 }
 static synchronized void prepare(Context context){
  if(edge!=null||unavailable)return;
  try{edge=load(context,"crystal-control-edge.bin",9,4096);face=load(context,"crystal-control-face.bin",32,128);}
  catch(java.io.IOException|RuntimeException e){unavailable=true;Log.e("SmokedCrystal","Reference card samples unavailable",e);}
 }
 static synchronized Shader get(int width,int height,float density,boolean silver){
  float aspect=width/(float)height;float variant=silver?3:aspect>3?0:aspect<1.2?1:2;
  if(unavailable||edge==null||face==null||width<1||height<1)return null;
  String key=width+":"+height+":"+density+":"+variant;
  RuntimeShader found=CACHE.get(key);if(found!=null)return found;
  try{
   RuntimeShader shader=new RuntimeShader(PROGRAM);shader.setInputShader("edgeLight",edge);shader.setInputShader("faceLight",face);
   shader.setFloatUniform("cardSize",width,height);shader.setFloatUniform("density",density);shader.setFloatUniform("variant",variant);shader.setFloatUniform("baseHeight",variant==0?96:variant==2?70:72);
   CACHE.put(key,shader);return shader;
  }catch(RuntimeException e){unavailable=true;Log.e("SmokedCrystal","Reference card shader unavailable",e);return null;}
 }
 private ReferenceControlShader(){}
}
