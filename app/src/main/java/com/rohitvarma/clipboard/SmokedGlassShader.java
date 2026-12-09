package com.rohitvarma.clipboard;

import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.util.Log;
import android.util.LruCache;
import androidx.annotation.RequiresApi;

/** A rounded glass cross-section, shaded in surface-normal space rather than a flat border.
 *  Instances in the bounded cache have immutable uniforms and can be shared by equal-sized views. */
@RequiresApi(33)
final class SmokedGlassShader {
 private static final LruCache<String, RuntimeShader> CACHE = new LruCache<>(64);
 private static boolean unavailable;
 private static final String PROGRAM = """
  uniform float2 size;
  uniform float radius;
  uniform float dp;
  uniform float kind;
  uniform float opacity;
  uniform float current;
  uniform float variation;

  float gaussian(float x, float width) { float t=x/width; return exp(-t*t); }
  float spot(float2 uv, float2 centre, float2 spread) {
   float2 t=(uv-centre)/spread; return exp(-dot(t,t));
  }
  float hash(float2 p) { return fract(sin(dot(p,float2(127.1,311.7)))*43758.5453); }
  float cloudNoise(float2 p) {
   float2 i=floor(p), f=fract(p); f=f*f*(3.0-2.0*f);
   return mix(mix(hash(i),hash(i+float2(1.0,0.0)),f.x),
    mix(hash(i+float2(0.0,1.0)),hash(i+float2(1.0,1.0)),f.x),f.y);
  }
  float roundedDistance(float2 p, float2 halfSize, float r) {
   float2 q=abs(p)-(halfSize-float2(r));
   return length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;
  }
  float2 edgeNormal(float2 p, float2 halfSize, float r) {
   float2 q=abs(p)-(halfSize-float2(r));
   float2 n=q.x>0.0 && q.y>0.0 ? normalize(max(q,float2(0.0001)))
    : q.x>q.y ? float2(1.0,0.0) : float2(0.0,1.0);
   return n*sign(p);
  }
  // Large studio lights seen in a curved, dark glass edge. Narrow white sources sit inside
  // broad soft sources; a blue and a burgundy source colour only the grazing reflections.
  float3 environment(float3 r) {
   float white=gaussian(r.x+0.42,0.25)*gaussian(r.y+0.30,0.85);
   float soft=gaussian(r.x+0.57,0.50)*gaussian(r.y+0.46,0.70);
   float strip=gaussian(r.x-0.66,0.11)*gaussian(r.y-0.05,0.85);
   float blue=gaussian(r.x+0.82,0.22)*gaussian(r.y-0.25,0.8);
   float rose=gaussian(r.x-0.80,0.23)*gaussian(r.y+0.30,0.55);
   return float3(0.025,0.032,0.047)+white*float3(1.2,1.22,1.27)
    +soft*float3(0.33,0.36,0.43)+strip*float3(0.48,0.52,0.62)
    +blue*float3(0.05,0.20,0.42)+rose*float3(0.25,0.07,0.14);
  }
  half4 main(float2 xy) {
   float2 centre=size*0.5;
   float2 p=xy-centre;
   float r=min(radius,min(centre.x,centre.y)-0.8*dp);
   float d=roundedDistance(p,centre-float2(0.7*dp),r);
   float coverage=1.0-smoothstep(-0.65,0.65,d);
   if(coverage<=0.0)return half4(0.0);
   float2 uv=xy/size;
   float2 normal=edgeNormal(p,centre-float2(0.7*dp),r);
   float inward=max(-d,0.0)/dp;
   float shell=1.0-step(0.5,kind);
   float card=step(0.5,kind)*(1.0-step(1.5,kind));
   float control=step(1.5,kind)*(1.0-step(2.5,kind));
   float silver=step(2.5,kind);
   float bevel=shell>0.5?6.0:0.8;
   float curve=clamp(inward/bevel,0.0,1.0);
   float angle=curve*1.5707963;
   float3 n=float3(normal*cos(angle),sin(angle));
   float3 reflected=float3(2.0*n.x*n.z,2.0*n.y*n.z,2.0*n.z*n.z-1.0);
   float fresnel=0.10+0.90*pow(1.0-n.z,2.4);
   float3 reflection=environment(reflected);
   float leftTop=clamp(dot(normal,normalize(float2(-0.66,-0.75)))*0.5+0.5,0.0,1.0);
   float edgeZone=1.0-smoothstep(bevel-0.1,bevel+0.6,inward);
   float3 colour;
   float a;

   if(shell>0.5) {
    // The face stays near black. Light lives in the rolled lip and localized room reflections.
    colour=float3(0.015,0.019,0.027);
    colour+=spot(uv,float2(0.06,0.01),float2(0.32,0.17))*float3(0.021,0.025,0.034);
    colour+=spot(uv,float2(0.96,0.015),float2(0.24,0.14))*float3(0.092,0.049,0.068);
    colour+=spot(uv,float2(1.02,1.02),float2(0.22,0.17))*float3(0.047,0.074,0.121);
    colour+=spot(uv,float2(-0.06,0.90),float2(0.16,0.25))*float3(0.011,0.026,0.047);
    // Light is localized around the perimeter. A dark valley separates the outside
    // polished cap from the broad reflection inside the glass cross-section.
    float left=1.0-smoothstep(0.0,0.14,uv.x);
    float right=smoothstep(0.86,1.0,uv.x);
    float white=spot(uv,float2(0.015,0.018),float2(0.22,0.075))
     +spot(uv,float2(0.015,0.985),float2(0.20,0.055))*0.42;
    float blue=left*gaussian(uv.y-0.56,0.22)+right*gaussian(uv.y-0.95,0.11);
    float rose=left*gaussian(uv.y-0.77,0.085)+right*gaussian(uv.y-0.01,0.055)*0.48;
    float3 light=white*float3(0.95,0.98,1.0)+blue*float3(0.07,0.24,0.49)
     +rose*float3(0.65,0.28,0.42);
    float cap=0.20+0.11*left+0.42*white;
    float3 rolled=float3(0.012,0.016,0.026);
    rolled+=gaussian(inward-0.25,0.25)*float3(cap)*float3(0.93,0.95,1.0);
    rolled+=gaussian(inward-4.4,1.05)*(float3(0.13,0.14,0.17)+light*0.72);
    rolled+=gaussian(inward-5.8,0.3)*light*0.12;
    colour=mix(colour,rolled,edgeZone);
    colour+=gaussian(inward-7.0,3.5)*light*0.12;
    float faceVeil=gaussian(uv.x-0.34+uv.y*0.27+sin(uv.y*17.0)*0.02,0.07)*gaussian(uv.y-0.32,0.55);
    colour+=faceVeil*float3(0.014,0.023,0.038);
    a=mix(opacity,1.0,edgeZone);
   } else if(silver>0.5) {
    float dome=0.65+0.25*gaussian(uv.y-0.07,0.20)-0.10*gaussian(uv.y-0.60,0.15)
     +0.12*gaussian(uv.y-0.93,0.13);
    float brushed=(sin(xy.x*0.85)+sin(xy.x*1.73))*0.003;
    colour=float3(dome+brushed)*float3(0.95,0.97,1.0);
    colour+=spot(uv,float2(0.16,0.06),float2(0.4,0.4))*float3(0.15);
    colour+=edgeZone*reflection*0.10;
    colour+=gaussian(inward-0.45,0.38)*float3(0.25)*(0.25+0.75*leftTop);
    a=1.0;
   } else {
    float cloud=cloudNoise(uv*float2(6.0,4.0)+float2(3.0+variation*2.0))*0.6
     +cloudNoise(uv*float2(13.0,9.0)+float2(8.0))*0.4;
    float wave=sin(uv.y*11.0+variation)*0.018+sin(uv.y*23.0)*0.006;
    float leftBand=exp(-max(uv.x+wave,0.0)/0.085);
    float rightBand=exp(-max(1.0-uv.x-wave,0.0)/0.065);
    float topSheen=spot(uv,float2(-0.015,-0.035),float2(0.13,0.22));
    float cornerSheen=spot(uv,float2(1.02,-0.035),float2(0.12,0.21));
    float low=spot(uv,float2(-0.015,1.07),float2(0.17,0.28));
    float lowerRight=spot(uv,float2(1.02,1.08),float2(0.14,0.31));
    // A dark face with narrow, cloudy reflected light near its edges. The centre stays
    // quiet so the card reads as smoked glass rather than a broad grey gradient.
    colour=card>0.5?float3(0.052,0.056,0.068):float3(0.057,0.062,0.077);
    colour+=gaussian(uv.y,0.24)*float3(0.016,0.017,0.021);
    colour+=leftBand*float3(0.061,0.070,0.090)*(0.65+cloud*0.7);
    colour+=rightBand*float3(0.038,0.044,0.057)*(0.65+cloud*0.7);
    colour+=topSheen*float3(0.11,0.115,0.13)*(variation<1.5?1.0:0.55);
    colour+=cornerSheen*float3(0.105,0.112,0.133)*(variation>1.5?1.8:0.85);
    colour+=low*float3(0.093,0.100,0.119)+lowerRight*float3(0.040,0.052,0.077);
    float veil=gaussian(uv.x-0.075-wave,0.045)*(0.3+0.7*cloud);
    colour+=veil*float3(0.023,0.029,0.044);
    colour+=(cloud-0.5)*float3(0.026,0.030,0.038);
    float perimeter=0.055+0.64*topSheen+0.40*cornerSheen+0.27*low+0.14*lowerRight
     +gaussian(uv.y,0.06)*0.14;
    float hairline=gaussian(inward-0.20,0.42);
    colour=mix(colour,float3(perimeter)*float3(0.96,0.97,1.0),hairline);
    colour+=current*hairline*float3(0.06,0.07,0.09);
    a=card>0.5?0.88:0.85;
    a=mix(a,0.98,gaussian(inward-0.2,0.6));
   }
   a*=coverage;
   colour=clamp(colour,0.0,1.0);
   return half4(half3(colour*a),half(a));
  }
  """;

 static synchronized Shader get(int width,int height,float density,float radius,int kind,boolean blurred,boolean current,float variation) {
  if(unavailable||width<1||height<1)return null;
  String key=width+":"+height+":"+density+":"+radius+":"+kind+":"+blurred+":"+current+":"+variation;
  RuntimeShader found=CACHE.get(key);
  if(found!=null)return found;
  try {
   RuntimeShader shader=new RuntimeShader(PROGRAM);
   shader.setFloatUniform("size",width,height);shader.setFloatUniform("radius",radius);
   shader.setFloatUniform("dp",density);shader.setFloatUniform("kind",kind);
   shader.setFloatUniform("variation",variation);shader.setFloatUniform("opacity",blurred?.92f:1f);shader.setFloatUniform("current",current?1f:0f);
   CACHE.put(key,shader);return shader;
  }catch(RuntimeException e){unavailable=true;Log.e("SmokedCrystal","Glass shader unavailable; using compatibility surface",e);return null;}
 }
 private SmokedGlassShader(){}
}
