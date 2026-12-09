package com.rohitvarma.clipboard;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.util.Log;
import android.util.LruCache;
import androidx.annotation.RequiresApi;

/** Words under the glass. Each card, as drawn (its glass floor and its words), becomes the layer
 *  below a thick pane: the pane's edge pulls in what lies beyond it (so the card's edge shows twice),
 *  the middle is magnified a little, the layer below is a touch soft and dim, the edges facing the
 *  light shade it, and the pane's face carries a reflection over its upper part, a bright lip and a
 *  corner glint. It runs as the card's RenderEffect, so the card is only redrawn when it changes. */
@RequiresApi(33)
final class GlassPane {
 private static final String TAG = "GlassPane";
 static final String PROGRAM = """
  uniform shader content;
  uniform float2 uSize;
  uniform float uRadius;
  uniform float uDp;
  uniform float uRim;
  uniform float uBend;
  uniform float uLens;
  uniform float2 uReach;
  uniform float uSoft;
  uniform float uDim;
  uniform float3 uTint;
  uniform float uShade;
  uniform float2 uShadeReach;
  uniform float uGloss;
  uniform float uLip;
  uniform float uGlint;

  float sq(float x) { return x * x; }

  // The layer below, a touch soft: a small 3x3 Gaussian.
  half4 below(float2 s) {
   if (uSoft < 0.15) return content.eval(s);
   float o = uSoft;
   half4 c = content.eval(s) * 0.25;
   c += (content.eval(s + float2(o, 0.0)) + content.eval(s - float2(o, 0.0))
    + content.eval(s + float2(0.0, o)) + content.eval(s - float2(0.0, o))) * 0.125;
   c += (content.eval(s + float2(o, o)) + content.eval(s - float2(o, o))
    + content.eval(s + float2(o, -o)) + content.eval(s + float2(-o, o))) * 0.0625;
   return c;
  }

  half4 main(float2 xy) {
   float2 c = uSize * 0.5;
   float2 p = xy - c;
   float2 h = c - 0.5;
   float r = min(uRadius, min(h.x, h.y));
   float2 q = abs(p) - h + r;
   float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
   if (d > 0.5) return half4(0.0);
   float t = max(-d, 0.0);
   float2 sg = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);
   float2 n = (q.x > 0.0 && q.y > 0.0) ? normalize(max(q, float2(0.0001))) * sg
    : (q.x > q.y ? float2(sg.x, 0.0) : float2(0.0, sg.y));

   // The lens: each axis is magnified by its own coordinate, so upright strokes stay upright.
   float tx = min(xy.x, uSize.x - xy.x);
   float ty = min(xy.y, uSize.y - xy.y);
   float kx = 1.0 / (1.0 + uLens * smoothstep(0.0, uReach.x, tx));
   float ky = 1.0 / (1.0 + uLens * smoothstep(0.0, uReach.y, ty));
   float2 s = c + (xy - c) * float2(kx, ky);
   // The pane's thick edge pulls in what lies beyond it, so the card's own edge shows again.
   if (t > 3.0 && t < uRim) s += n * (uBend * sq(1.0 - t / uRim));

   half4 lower = below(s);
   float3 rgb = lower.rgb;
   float a = lower.a;
   // Seen through the pane: a little dimmer and bluer.
   rgb = uTint * (1.0 - uDim) + rgb * uDim;
   a = (1.0 - uDim) + a * uDim;
   // The pane's top and left edges shade the layer below them.
   float top = xy.y > uRim * 0.6 ? pow(1.0 - clamp((xy.y - uRim) / uShadeReach.x, 0.0, 1.0), 1.6) : 0.0;
   float left = xy.x > uRim * 0.6 ? 0.6 * pow(1.0 - clamp((xy.x - uRim) / uShadeReach.y, 0.0, 1.0), 1.6) : 0.0;
   float shade = 1.0 - uShade * max(top, left);
   rgb *= shade;
   a = 1.0 - (1.0 - a) * shade;

   // The pane's face: a reflection over its upper part, a bright lip where it faces the light,
   // and a glint at the corner. Light on glass brightens whatever is seen through it.
   float2 uv = xy / uSize;
   float edge = 0.46 + 0.10 * cos((uv.x - 0.35) * 2.4);
   float refl = uGloss * smoothstep(edge + 0.05, edge - 0.03, uv.y) * (0.55 + 0.45 * (1.0 - uv.y));
   float key = clamp(-(n.x * 0.7 + n.y * 0.7), 0.0, 1.0);
   float lip = uLip * exp(-sq((t - 1.6) / 1.3)) * (0.25 + 0.75 * key * key);
   float glint = uGlint * exp(-(sq((xy.x - r * 0.7) / (6.9 * uDp)) + sq((xy.y - r * 0.5) / (3.8 * uDp))));
   float w = clamp(refl + lip + glint, 0.0, 1.0);
   rgb = rgb + w * (1.0 - rgb);
   a = a + w * (1.0 - a);

   float coverage = clamp(0.5 - d, 0.0, 1.0);
   return half4(half3(rgb * coverage), half(a * coverage));
  }
  """;

 private static final LruCache<String, RuntimeShader> CACHE = new LruCache<>(24);
 private static boolean unavailable;

 /** The pane for a card of this size; null if the shader can't run here. */
 static synchronized RenderEffect effect(int width, int height, float radiusPx, float density, float depth, float reflection) {
  if (unavailable || width < 1 || height < 1) return null;
  String key = width + ":" + height + ":" + radiusPx + ":" + density + ":" + depth + ":" + reflection;
  RuntimeShader shader = CACHE.get(key);
  if (shader == null) {
   try {
    shader = new RuntimeShader(PROGRAM);
   } catch (RuntimeException e) {
    unavailable = true;
    Log.e(TAG, "pane shader unavailable", e);
    return null;
   }
   float dp = density;
   shader.setFloatUniform("uSize", width, height);
   shader.setFloatUniform("uRadius", radiusPx);
   shader.setFloatUniform("uDp", dp);
   // At 100% depth these are the values of the approved picture ("F · Under the pane").
   shader.setFloatUniform("uRim", 15 * dp);
   shader.setFloatUniform("uBend", 10 * dp * depth);
   shader.setFloatUniform("uLens", 0.05f * depth);
   shader.setFloatUniform("uReach", 34 * dp, 27 * dp);
   shader.setFloatUniform("uSoft", 0.42f * dp * depth);
   shader.setFloatUniform("uDim", 1f - 0.10f * depth);
   shader.setFloatUniform("uTint", 20 / 255f, 34 / 255f, 70 / 255f);
   shader.setFloatUniform("uShade", 0.45f * depth);
   shader.setFloatUniform("uShadeReach", 22 * dp, 16 * dp);
   // Reflection 50% is the light version that was approved, 100% the strong one.
   shader.setFloatUniform("uGloss", 0.17f * reflection);
   shader.setFloatUniform("uLip", 0.8f * Math.min(1f, depth * 2f));
   shader.setFloatUniform("uGlint", 0.9f * Math.min(1f, depth * 2f));
   CACHE.put(key, shader);
  }
  return RenderEffect.createRuntimeShaderEffect(shader, "content");
 }

 static synchronized void clear() { CACHE.evictAll(); }

 private GlassPane() {}
}
