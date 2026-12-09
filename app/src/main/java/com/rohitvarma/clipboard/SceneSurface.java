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
import java.util.HashMap;
import java.util.Map;

/** A panel whose sheet is a slow, real-looking scene: city lights far out of focus (Lens), snowfall
 *  (Snow), shot silk (Satin) or coloured smoke (Haze). One
 *  full-sheet shader per scene on Android 13 and later (compiled once per
 *  process); a plain gradient before that and on software canvases. The scenes are soft, so the
 *  shader runs at half size on its own layer and is stretched: a quarter of the pixels to work out.
 *  It moves only while {@link #setPhase} is called. */
final class SceneSurface extends Drawable implements PanelDrawables.Drifting {
 private static final String TAG = "SceneSurface";
 /** Seconds in one turn of the panel's light loop (see OverlayService.startAurora). */
 private static final float LOOP_SECONDS = 16f;
 /** The shader is drawn at this fraction of the sheet's size. */
 private static final float SCALE = .5f;
 private static final String HEAD = """
  uniform float2 uSize;
  uniform float uRadius;
  uniform float uDp;
  uniform float uT;
  uniform float uAlpha;
  uniform float uCalm;
  """;
 private static final String TAIL = """
  float box(float2 p, float2 hs, float r) {
   float2 q = abs(p) - hs + r;
   return length(max(q, 0.)) + min(max(q.x, q.y), 0.) - r;
  }
  half4 main(float2 xy) {
   float cover = clamp(.5 - box(xy - uSize * .5, uSize * .5, uRadius), 0., 1.);
   float2 uv = xy / (390. * uDp);
   float tall = uSize.y / (390. * uDp);
   float3 col = clamp(scene(uv, uv.y / tall, tall, uT), 0., 1.);
   if (uCalm > 0.) {
    // The words come first. Some sit on cards and some straight on the picture (the title, the
    // calculator), so no part of the picture may be brighter than white text can stand on at 7:1:
    // brightness above a knee is pressed under that ceiling, keeping its colour.
    float lum = dot(col * col, float3(.2126, .7152, .0722));
    float knee = .045, top = .082;
    if (lum > knee) col *= sqrt((knee + (top - knee) * (1. - exp(-(lum - knee) / (top - knee)))) / lum);
   }
   float a = uAlpha * cover;
   return half4(col * a, a);
  }
  """;

 private static final Map<String, RuntimeShader> PROGRAMS = new HashMap<>();

 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG), plain = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Path clip = new Path();
 private final RectF rect = new RectF();
 private final String scene;
 private final float cornerPx;
 private final boolean blurred;
 private final android.graphics.RenderNode layer = Build.VERSION.SDK_INT >= 33 ? new android.graphics.RenderNode("scene") : null;
 private RuntimeShader shader;
 private float last = -1f, seconds = 30f;

 /** @param scene a {@link PanelAppearance} scene name
  *  @param blurred true when the app behind is blurred, so a little of it may show through. */
 SceneSurface(String scene, float cornerPx, float density, boolean blurred) {
  this.scene = scene; this.cornerPx = cornerPx; this.blurred = blurred;
  if (Build.VERSION.SDK_INT >= 33) shader = program(scene);
  if (shader != null && Build.VERSION.SDK_INT >= 33) {
   shader.setFloatUniform("uRadius", cornerPx * SCALE);
   shader.setFloatUniform("uDp", density * SCALE);
   layer.setUseCompositingLayer(true, new Paint(Paint.FILTER_BITMAP_FLAG));
   layer.setPivotX(0f); layer.setPivotY(0f);
   shader.setFloatUniform("uAlpha", blurred ? .93f : 1f);
   shader.setFloatUniform("uT", seconds);
   shader.setFloatUniform("uCalm", PanelAppearance.calm(scene) ? 1f : 0f);
   paint.setShader(shader);
  }
 }

 private static String body(String scene) {
  return switch (scene) {
   case PanelAppearance.SNOW -> ScenePrograms.SNOW;
   case PanelAppearance.SATIN -> ScenePrograms.SATIN;
   case PanelAppearance.HAZE -> ScenePrograms.HAZE;
   default -> ScenePrograms.LENS;
  };
 }

 @androidx.annotation.RequiresApi(33)
 private static synchronized RuntimeShader program(String scene) {
  if (!PROGRAMS.containsKey(scene)) {
   RuntimeShader made = null;
   try { made = new RuntimeShader(HEAD + (PanelAppearance.calm(scene) ? ScenePrograms.PRELUDE2 : ScenePrograms.PRELUDE) + body(scene) + TAIL); }
   catch (RuntimeException e) { Log.w(TAG, scene + " shader did not compile", e); }
   PROGRAMS.put(scene, made);
  }
  return PROGRAMS.get(scene);
 }

 /** 0..1 around the panel's light loop; each step adds to a running clock, so nothing repeats. */
 @Override public void setPhase(float value) {
  if (last >= 0f) { float step = value - last; if (step < 0f) step += 1f; seconds += step * LOOP_SECONDS; }
  last = value;
  if (shader != null && Build.VERSION.SDK_INT >= 33) shader.setFloatUniform("uT", seconds);
  invalidateSelf();
 }

 @Override protected void onBoundsChange(Rect bounds) {
  rect.set(bounds);
  clip.reset();
  clip.addRoundRect(rect, cornerPx, cornerPx, Path.Direction.CW);
  plain.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom, 0xFF161D55, 0xFF3A1552, Shader.TileMode.CLAMP));
  plain.setAlpha(blurred ? 0xED : 0xFF);
  if (shader != null && Build.VERSION.SDK_INT >= 33) {
   int w = Math.max(1, Math.round(bounds.width() * SCALE)), h = Math.max(1, Math.round(bounds.height() * SCALE));
   shader.setFloatUniform("uSize", w, h);
   layer.setPosition(0, 0, w, h);
   layer.setScaleX(bounds.width() / (float) w); layer.setScaleY(bounds.height() / (float) h);
  }
 }

 @Override public void draw(Canvas canvas) {
  Rect b = getBounds();
  if (b.isEmpty()) return;
  if (shader != null && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()) {
   int saved = canvas.save();
   canvas.translate(b.left, b.top);
   layer.beginRecording().drawRect(0, 0, layer.getWidth(), layer.getHeight(), paint);
   layer.endRecording();
   canvas.drawRenderNode(layer);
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
