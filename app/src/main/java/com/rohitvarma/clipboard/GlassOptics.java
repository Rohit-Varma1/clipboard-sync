package com.rohitvarma.clipboard;

import android.graphics.RuntimeShader;
import android.util.Log;
import androidx.annotation.RequiresApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Glass drawn from its shape instead of a sampled picture: a hairline rim, a second line where the
 *  rounded edge meets the face, light glowing in from the edges, a gloss where the edge faces the
 *  light, a broad sheen on the face, bloom and a soft shadow outside, and a fine grain. Every number
 *  is a uniform, so the tuner and the phone's tilt change it live without rebuilding anything.
 *  Shaders are shared by elements of the same size and role; there is no idle animation. */
@RequiresApi(33)
final class GlassOptics {
 private static final String TAG = "GlassOptics";
 static final String PROGRAM = """
  uniform float2 uSize;
  uniform float uPad;
  uniform float uRadius;
  uniform float2 uKey;
  uniform float2 uSheen;
  uniform float2 uSpinDir;
  uniform float3 uCool;
  uniform float3 uWarm;
  uniform float4 uBody;
  uniform float uLift;
  uniform float uTint;
  uniform float uEdge;
  uniform float uLine;
  uniform float uBevel;
  uniform float uInner;
  uniform float uGlow;
  uniform float uGlowWidth;
  uniform float uGloss;
  uniform float uSharp;
  uniform float uSheenAmt;
  uniform float uBloom;
  uniform float uBloomWidth;
  uniform float uShade;
  uniform float uColor;
  uniform float uFill;
  uniform float uGrain;
  uniform float uFall;
  uniform float uMetal;
  uniform float uRainbow;

  float sq(float x) { return x * x; }
  float maxc(float3 c) { return max(c.r, max(c.g, c.b)); }
  float grain(float2 p) {
   float3 q = fract(float3(p.xyx) * 0.1031);
   q += dot(q, q.yzx + 33.33);
   return fract((q.x + q.y) * q.z);
  }

  half4 main(float2 xy) {
   float2 p = xy - uPad - uSize * 0.5;
   float2 h = uSize * 0.5 - 0.75;
   float r = min(uRadius, min(h.x, h.y));
   float2 q = abs(p) - h + r;
   float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
   // Glass that neither blooms nor casts a shadow draws nothing outside its outline.
   if (d > 0.5 && uPad <= 0.0) return half4(0.0);

   float2 sg = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
   float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(q) * sg
    : (q.x > q.y ? float2(sg.x, 0.0) : float2(0.0, sg.y));
   // Cool light from one side, warm from the other, as a smooth gradient with no seam.
   float2 e = p / max(h, float2(1.0));
   float3 tintHue = mix(uCool, uWarm, smoothstep(-0.85, 0.85, dot(e, uSpinDir)));
   float3 hue = tintHue;
   if (uRainbow > 0.0) {
    // Rainbow edges: the colour runs round the glass and turns as the phone tilts.
    float2 r2 = float2(e.x * uSpinDir.x + e.y * uSpinDir.y, e.y * uSpinDir.x - e.x * uSpinDir.y);
    float3 bow = 0.5 + 0.5 * cos(6.2831853 * (atan(r2.y, r2.x) / 6.2831853 + float3(0.0, 0.33, 0.67)));
    hue = mix(hue, bow / max(maxc(bow), 0.001), uRainbow);
   }
   float3 light = mix(float3(1.0), hue, uColor);
   float key = max(dot(n, uKey), 0.0);
   float away = max(-dot(n, uKey), 0.0);

   // Outside: bloom over a soft shadow, both reaching zero before the drawn area ends.
   float3 outC = float3(0.0);
   float outA = 0.0;
   if (d > -0.5 && uPad > 0.0) {
    float beyond = max(d, 0.0);
    float fade = 1.0 - smoothstep(uPad * 0.4, uPad * 0.92, beyond);
    float bloom = uBloom * fade * (exp(-beyond / uBloomWidth) * (0.35 + 0.65 * max(key * key, away))
     + 0.9 * uGloss * pow(key, uSharp * 0.5) * exp(-beyond / (uBloomWidth * 0.6)));
    float shade = uShade * fade * exp(-beyond / (uBloomWidth * 1.7));
    outC = light * bloom;
    outA = clamp(shade * 0.55 + bloom * 0.2, 0.0, 1.0);
   }
   if (d > 0.5) return half4(half3(outC), half(outA));

   float t = max(-d, 0.0);
   float lw = max(uLine, 0.6);
   float3 white = mix(float3(1.0), light, 0.4);
   float3 emit = light * (uGlow * (0.22 + 0.5 * key + 0.9 * away) * exp(-t / uGlowWidth));
   // The rim: a hairline at the edge, a second line where the curve meets the face, and gloss.
   if (t < uBevel * 2.2 + lw * 4.0) {
    float hair = exp(-sq((t - 0.5 * lw) / (0.62 * lw)));
    float inner = exp(-sq((t - uBevel) / (0.7 * lw)));
    float lineI = uEdge * (0.14 + 1.3 * key * key * key + 0.8 * pow(away, 2.5));
    float innerI = uInner * (0.2 + 0.8 * key * key + 0.6 * away);
    float glossBand = exp(-sq((t - uBevel * 0.45) / (uBevel * 0.55 + lw)));
    emit += white * (lineI * hair + uGloss * pow(key, uSharp) * glossBand) + light * (innerI * inner);
   }
   // A broad reflection of the light across the face, moved by tilt.
   float2 sd = (e - (uKey * 0.9 + uSheen)) * float2(1.0, h.y / max(h.x, 1.0));
   float s2 = dot(sd, sd);
   emit += light * (uSheenAmt * (exp(-s2 * 1.6) + 0.35 * exp(-s2 * 0.35)));
   // Frosted glass catches more light near its top; the bottom sinks into shadow.
   float3 body = (uBody.rgb + uLift + uTint * tintHue * 0.22) * (1.0 - uFall * e.y * 0.5);
   float alpha = uBody.a;
   if (uFill > 0.0) {
    float3 fill = mix(uCool, float3(1.0), 0.18) * (0.78 + 0.32 * (0.5 - 0.5 * e.y));
    if (uMetal > 0.0) {
     // Polished metal: bright band near the top, dark band below the middle, light at the
     // lower edge, and faint irregular satin brushing.
     float v = e.y;
     float chrome = 0.62 + 0.36 * exp(-sq((v + 0.62) / 0.22)) - 0.24 * exp(-sq((v - 0.38) / 0.28))
      + 0.22 * exp(-sq((v - 0.86) / 0.1));
     float bx = xy.x * 0.35;
     float brush = mix(grain(float2(floor(bx), 7.0)), grain(float2(floor(bx) + 1.0, 7.0)), smoothstep(0.0, 1.0, fract(bx)));
     fill = mix(fill, float3(0.93, 0.95, 0.99) * (chrome + (brush - 0.5) * 0.035), uMetal);
    }
    body = mix(body, fill, uFill);
    alpha = mix(alpha, 0.94, uFill);
   }

   float3 c = body * alpha + emit;
   c = clamp(c + max(maxc(c) - 1.0, 0.0) * 0.5, 0.0, 1.0);
   float a = alpha + 0.5 * maxc(emit);
   a = clamp(a, 0.0, 1.0);
   c = max(c + (grain(xy) - 0.5) * uGrain * a, 0.0);
   float coverage = clamp(0.5 - d, 0.0, 1.0);
   return half4(half3(mix(outC, c, coverage)), half(mix(outA, a, coverage)));
  }
  """;

 /** One compiled shader per element size and role; its uniforms follow the light and the dials. */
 private static final class Entry {
  final RuntimeShader shader; final GlassSurface.Role role; final float density;
  Entry(RuntimeShader shader, GlassSurface.Role role, float density) { this.shader = shader; this.role = role; this.density = density; }
 }

 private static final Map<String, Entry> CACHE = new HashMap<>();
 private static boolean unavailable;
 private static int generation, version;

 /** Changes whenever any glass uniform changed (light, dials or a new panel). */
 static synchronized int version() { return version; }

 /** A compiled glass shader of its own, for glass whose size changes every frame. */
 static synchronized RuntimeShader createRaw() {
  if (unavailable) return null;
  try { return new RuntimeShader(PROGRAM); }
  catch (RuntimeException e) { unavailable = true; Log.e(TAG, "glass shader unavailable", e); return null; }
 }

 /** Changes whenever cached shaders were dropped, so surfaces know to fetch new ones. */
 static synchronized int generation() { return generation; }

 static synchronized RuntimeShader get(GlassSurface.Role role, int width, int height, float density, float requestedRadius) {
  if (unavailable || width < 1 || height < 1) return null;
  GlassLook look = GlassLook.current();
  if (look == null) return null;
  float radius = look.radius(role, width, height, density, requestedRadius);
  float pad = look.pad(role, density);
  String key = role + ":" + width + ":" + height + ":" + radius + ":" + pad;
  Entry found = CACHE.get(key);
  if (found != null) return found.shader;
  try {
   RuntimeShader shader = new RuntimeShader(PROGRAM);
   Entry entry = new Entry(shader, role, density);
   shader.setFloatUniform("uSize", width, height);
   shader.setFloatUniform("uPad", pad);
   shader.setFloatUniform("uRadius", radius);
   look.applyMaterial(shader, role, density);
   look.applyLight(shader);
   if (CACHE.size() > 96) { CACHE.clear(); generation++; }
   CACHE.put(key, entry);
   return shader;
  } catch (RuntimeException e) {
   unavailable = true;
   Log.e(TAG, "glass shader unavailable", e);
   return null;
  }
 }

 /** The light moved (tilt): only its few uniforms change. */
 static synchronized void lightChanged() {
  version++;
  GlassLook look = GlassLook.current();
  if (look == null) return;
  for (Entry entry : CACHE.values()) look.applyLight(entry.shader);
 }

 /** A dial moved: every material uniform is rewritten. Geometry (size, pad, radius) stays cached,
  *  so a dial that changes the corner or the bloom's reach drops the cache instead. */
 static synchronized void materialChanged(float density, boolean geometry) {
  version++;
  GlassLook look = GlassLook.current();
  if (look == null) return;
  if (geometry) { CACHE.clear(); generation++; return; }
  for (Entry entry : CACHE.values()) { look.applyMaterial(entry.shader, entry.role, density); look.applyLight(entry.shader); }
 }

 static synchronized void clear() { CACHE.clear(); generation++; version++; }

 /** A shader of its own for a preview tile: drawn with that look, outside the shared cache. */
 static RuntimeShader create(GlassLook look, GlassSurface.Role role, int width, int height, float density, float requestedRadius) {
  if (unavailable || width < 1 || height < 1) return null;
  try {
   RuntimeShader shader = new RuntimeShader(PROGRAM);
   shader.setFloatUniform("uSize", width, height);
   shader.setFloatUniform("uPad", look.pad(role, density));
   shader.setFloatUniform("uRadius", look.radius(role, width, height, density, requestedRadius));
   look.applyMaterial(shader, role, density);
   look.applyLight(shader);
   return shader;
  } catch (RuntimeException e) {
   Log.e(TAG, "preview shader unavailable", e);
   return null;
  }
 }

 /** A new panel opened with this look: compiled shaders are kept and only their uniforms change,
  *  so opening again doesn't recompile anything for elements it has drawn before. */
 static synchronized void rebind() {
  version++;
  GlassLook look = GlassLook.current();
  if (look == null) return;
  for (Entry entry : CACHE.values()) { look.applyMaterial(entry.shader, entry.role, entry.density); look.applyLight(entry.shader); }
 }

 static synchronized boolean available() { return !unavailable; }

 /** For tests and diagnostics: how many distinct glass shaders are alive. */
 static synchronized List<String> describe() { return new ArrayList<>(CACHE.keySet()); }

 private GlassOptics() {}
}
