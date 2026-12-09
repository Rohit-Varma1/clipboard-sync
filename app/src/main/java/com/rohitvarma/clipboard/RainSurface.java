package com.rohitvarma.clipboard;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Log;

/** The Rain panel: a misted window at night. Soft coloured lights sit far behind the mist; drops
 *  run down the glass, show the lights sharply through themselves and leave clear trails that mist
 *  over again. One full-sheet shader on Android 13 and later (compiled once per process); a plain
 *  night gradient before that and on software canvases. It moves only while {@link #setPhase} is
 *  called. The drop layers follow the method of Martijn Steinrucken's "Heartfelt" shader. */
final class RainSurface extends Drawable implements PanelDrawables.Drifting {
 private static final String TAG = "RainSurface";
 /** Seconds of rain in one turn of the panel's light loop (see OverlayService.startAurora). */
 private static final float LOOP_SECONDS = 16f;
 static final String PROGRAM = """
  uniform float2 uSize;
  uniform float uRadius;
  uniform float uDp;
  uniform float uT;
  uniform float uAlpha;

  float h21(float2 p) { p = fract(p * float2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
  float3 n13(float p) {
   float3 p3 = fract(float3(p) * float3(.1031, .11369, .13787));
   p3 += dot(p3, p3.yzx + 19.19);
   return fract(float3((p3.x + p3.y) * p3.z, (p3.x + p3.z) * p3.y, (p3.y + p3.z) * p3.x));
  }
  float saw(float b, float t) { return smoothstep(0., b, t) * smoothstep(1., b, t); }
  // One sheet of running drops: x = the drops, y = the clear trail above each.
  float2 running(float2 uv, float t) {
   float2 UV = uv; uv.y -= t * .75;
   float2 a = float2(6., 1.), grid = a * 2.;
   float2 id = floor(uv * grid);
   uv.y += h21(float2(id.x, 7.3));
   id = floor(uv * grid);
   float3 n = n13(id.x * 35.2 + id.y * 2376.1);
   float2 st = fract(uv * grid) - float2(.5, 0.);
   float x = n.x - .5;
   float y = UV.y * 20.;
   x += sin(y + sin(y)) * (.5 - abs(x)) * (n.z - .5); x *= .7;
   float ti = fract(t + n.z);
   y = .5 - (saw(.85, ti) - .5) * .9;
   float dd = length((st - float2(x, y)) * a.yx);
   float drop = smoothstep(.34, 0., dd);
   float r = sqrt(smoothstep(0., y, st.y));
   float cd = abs(st.x - x);
   float trail = smoothstep(.23 * r, .15 * r * r, cd);
   float front = smoothstep(.02, -.02, st.y - y);
   trail *= front * r * r;
   float yy = fract(UV.y * 10.) + (st.y - .5);
   float small = smoothstep(.3, 0., length(st - float2(x, yy)));
   return float2(drop + small * r * front, trail);
  }
  float resting(float2 uv, float t) {
   uv *= 34.; float2 id = floor(uv); uv = fract(uv) - .5;
   float3 n = n13(id.x * 107.45 + id.y * 3543.654);
   float d = length(uv - (n.xy - .5) * .7);
   return smoothstep(.3, 0., d) * fract(n.z * 10.) * saw(.025, fract(t + n.z));
  }
  float2 drops(float2 uv, float t) {
   float2 m1 = running(uv, t), m2 = running(uv * 1.7 + 3.1, t);
   float c = resting(uv, t) * .2 + m1.x + m2.x * .35;
   return float2(smoothstep(.3, 1., c), max(m1.y, m2.y * .35));
  }
  // The night behind the window; mist spreads each light out and greys it a little.
  float3 night(float2 uv, float mist) {
   float3 c = mix(float3(.075, .12, .38), float3(.28, .075, .33), clamp(uv.y * .55, 0., 1.));
   float2 g = uv * 3.6; float2 id = floor(g);
   for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
    float2 ci = id + float2(float(x), float(y));
    float s = h21(ci + .7);
    float2 c0 = ci + .5 + (float2(h21(ci + 3.1), h21(ci + 9.4)) - .5) * .8;
    float r = mix(.14, .30, h21(ci + 5.5)), soft = mix(.04, .42, mist);
    float m = smoothstep(r + soft, r - soft, length(g - c0)) * step(.22, h21(ci + 1.9));
    float3 lc = s < .33 ? float3(1., .56, .16) : (s < .66 ? float3(.96, .22, .48) : float3(.14, .72, .82));
    c += lc * m * mix(.72, .60, mist);
   }
   return mix(c, float3(.20, .20, .30), mist * .17);
  }
  float box(float2 p, float2 hs, float r) {
   float2 q = abs(p) - hs + r;
   return length(max(q, 0.)) + min(max(q.x, q.y), 0.) - r;
  }
  half4 main(float2 xy) {
   float edge = box(xy - uSize * .5, uSize * .5, uRadius);
   float cover = clamp(.5 - edge, 0., 1.);
   float2 uv = xy / (390. * uDp);
   float2 du = uv * .62;
   float2 c = drops(du, uT);
   float2 n = float2(drops(du + float2(.0016, 0.), uT).x - c.x, drops(du + float2(0., .0016), uT).x - c.x);
   float mist = clamp(1. - c.y * .9, 0., 1.);
   mist = mix(mist, .34, smoothstep(.1, .25, c.x));
   float3 col = night(uv + n * 1.4, mist);
   col *= 1. + .16 * c.x;
   col += .10 * c.x * smoothstep(0., .004, -n.y - n.x);
   float a = uAlpha * cover;
   return half4(clamp(col, 0., 1.) * a, a);
  }
  """;

 private static RuntimeShader program;
 private static boolean failed;

 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), plain = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Path clip = new Path();
 private final RectF rect = new RectF();
 private final float cornerPx, density;
 private final boolean blurred;
 private RuntimeShader shader;
 private float last = -1f, seconds;

 /** @param blurred true when the app behind is blurred, so a little of it may show through. */
 RainSurface(float cornerPx, float density, boolean blurred) {
  this.cornerPx = cornerPx; this.density = density; this.blurred = blurred;
  if (Build.VERSION.SDK_INT >= 33) shader = program();
  if (shader != null && Build.VERSION.SDK_INT >= 33) {
   shader.setFloatUniform("uRadius", cornerPx);
   shader.setFloatUniform("uDp", density);
   shader.setFloatUniform("uAlpha", blurred ? .93f : 1f);
   shader.setFloatUniform("uT", time());
   paint.setShader(shader);
  }
 }

 @androidx.annotation.RequiresApi(33)
 private static synchronized RuntimeShader program() {
  if (program == null && !failed) {
   try { program = new RuntimeShader(PROGRAM); }
   catch (RuntimeException e) { failed = true; Log.w(TAG, "rain shader did not compile", e); }
  }
  return program;
 }

 /** 0..1 around the panel's light loop. Rain never repeats, so each step adds to a running clock. */
 @Override public void setPhase(float value) {
  if (last >= 0f) { float step = value - last; if (step < 0f) step += 1f; seconds += step * LOOP_SECONDS; }
  last = value;
  if (shader != null && Build.VERSION.SDK_INT >= 33) shader.setFloatUniform("uT", time());
  invalidateSelf();
 }

 // Starts partway in, so drops and trails are already on the glass when the panel opens.
 private float time() { return 4.4f + seconds * .11f; }

 @Override protected void onBoundsChange(Rect bounds) {
  rect.set(bounds);
  clip.reset();
  clip.addRoundRect(rect, cornerPx, cornerPx, Path.Direction.CW);
  plain.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom, 0xFF1B2452, 0xFF3A1B48, Shader.TileMode.CLAMP));
  plain.setAlpha(blurred ? 0xED : 0xFF);
  if (shader != null && Build.VERSION.SDK_INT >= 33) shader.setFloatUniform("uSize", bounds.width(), bounds.height());
 }

 @Override public void draw(Canvas canvas) {
  Rect b = getBounds();
  if (b.isEmpty()) return;
  if (shader != null && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()) {
   int saved = canvas.save();
   canvas.translate(b.left, b.top);
   canvas.drawRect(0, 0, b.width(), b.height(), paint);
   canvas.restoreToCount(saved);
   return;
  }
  canvas.drawPath(clip, plain);
 }

 @Override public void getOutline(android.graphics.Outline outline) { outline.setRoundRect(getBounds(), cornerPx); outline.setAlpha(0f); }
 @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); plain.setAlpha(alpha); invalidateSelf(); }
 @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
 @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
