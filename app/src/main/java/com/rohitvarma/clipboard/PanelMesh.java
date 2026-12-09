package com.rohitvarma.clipboard;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Log;
import androidx.annotation.RequiresApi;

/** The Original panel's living colour: five lights of a {@link PanelPalette} drifting behind the
 *  glass, weighted like soft spotlights and averaged in OKLab, shown no stronger than a cap that
 *  keeps text readable, with a veil that deepens the list area. One full-sheet shader on Android 13
 *  and later (compiled once per process and kept across opens); five radial gradients before that.
 *  It moves only while {@link #setPhase} is called. */
final class PanelMesh extends Drawable implements PanelDrawables.Drifting {
 private static final String TAG = "PanelMesh";
 static final String PROGRAM = """
  uniform float2 uSize;
  uniform float uRadius;
  uniform float2 uP0;
  uniform float2 uP1;
  uniform float2 uP2;
  uniform float2 uP3;
  uniform float2 uP4;
  uniform float3 uL0;
  uniform float3 uL1;
  uniform float3 uL2;
  uniform float3 uL3;
  uniform float3 uL4;
  uniform float4 uA03;
  uniform float uA4;
  uniform float3 uBase;
  uniform float uSigma;
  uniform float uIntensity;
  uniform float uCapTop;
  uniform float uCapDrop;
  uniform float uAlpha;
  uniform float uWarp;
  uniform float uT;
  uniform float uShift;

  float enc(float c) {
   c = clamp(c, 0.0, 1.0);
   return c <= 0.0031308 ? 12.92 * c : 1.055 * pow(c, 1.0 / 2.4) - 0.055;
  }
  float hash(float2 p) {
   float3 q = fract(float3(p.xyx) * 0.1031);
   q += dot(q, q.yzx + 33.33);
   return fract((q.x + q.y) * q.z);
  }
  float wt(float2 p, float2 c, float inv) { float2 d = p - c; return exp(-dot(d, d) * inv); }

  half4 main(float2 xy) {
   float2 h = uSize * 0.5;
   float2 q = abs(xy - h) - h + uRadius;
   float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
   float cov = clamp(0.5 - d, 0.0, 1.0);
   if (cov <= 0.0) return half4(0.0);
   float2 uv = xy / uSize;
   // A gentle swirl so the light reads as liquid rather than five round spots.
   float2 warped = uv + uWarp * float2(sin(5.1 * uv.y + 6.2831853 * uT), cos(4.3 * uv.x + 6.2831853 * uT));
   float2 p = warped * uSize + float2(0.0, uShift);
   float inv = 1.0 / (2.0 * uSigma * uSigma);
   float w0 = wt(p, uP0, inv), w1 = wt(p, uP1, inv), w2 = wt(p, uP2, inv), w3 = wt(p, uP3, inv), w4 = wt(p, uP4, inv);
   float sw = w0 + w1 + w2 + w3 + w4 + 1e-5;
   float3 f = (w0 * uL0 + w1 * uL1 + w2 * uL2 + w3 * uL3 + w4 * uL4) / sw;
   float sa = (w0 * uA03.x + w1 * uA03.y + w2 * uA03.z + w3 * uA03.w + w4 * uA4) / sw;
   float ease = smoothstep(0.17, 0.36, uv.y);
   float s = min(uIntensity * sa, uCapTop - uCapDrop * ease);
   float3 lab = mix(uBase, f, s);
   float l = lab.x + 0.3963377774 * lab.y + 0.2158037573 * lab.z;
   float m = lab.x - 0.1055613458 * lab.y - 0.0638541728 * lab.z;
   float k = lab.x - 0.0894841775 * lab.y - 1.2914855480 * lab.z;
   l = l * l * l; m = m * m * m; k = k * k * k;
   float3 lin = float3(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * k,
    -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * k,
    -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * k);
   float3 rgb = float3(enc(lin.r), enc(lin.g), enc(lin.b)) * (1.0 - 0.14 * ease);
   // Half a step of noise keeps the long dark gradients from banding.
   rgb = clamp(rgb + (hash(xy) - 0.5) / 255.0, 0.0, 1.0);
   float a = uAlpha * cov;
   return half4(half3(rgb * a), half(a));
  }
  """;

 /** How strongly the lights show: Calm keeps every palette's text at 4.5:1 or better; Rich lets
  *  more colour through behind the header. */
 enum Strength {
  CALM(0.85f, 0.62f, 0.07f), RICH(1.0f, 0.80f, 0.10f);
  final float intensity, capTop, capDrop;
  Strength(float intensity, float capTop, float capDrop) { this.intensity = intensity; this.capTop = capTop; this.capDrop = capDrop; }
  static Strength of(String saved) { return "rich".equals(saved) ? RICH : CALM; }
 }

 private static RuntimeShader shared;
 private static boolean unavailable;

 private final float cornerPx;
 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Path clip = new Path();
 private final RectF rect = new RectF();
 private final Matrix matrix = new Matrix();
 private final RuntimeShader shader;
 private PanelPalette palette;
 private Strength strength;
 private boolean blurred;
 private float phase = 0.15f, shift, slosh;
 // Fallback (Android 12): base fill plus one radial gradient per light.
 private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG), poolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final RadialGradient[] pools = new RadialGradient[5];

 /** @param swatch a small settings swatch: drawn with the gradients only, so a row of them never
  *  compiles a shader each. */
 PanelMesh(float cornerPx, PanelPalette palette, Strength strength, boolean blurred, boolean swatch) {
  this.cornerPx = cornerPx; this.palette = palette; this.strength = strength; this.blurred = blurred;
  paint.setDither(true);
  basePaint.setDither(true);
  shader = Build.VERSION.SDK_INT >= 33 && !swatch ? shared() : null;
  applyPalette();
 }

 /** The panel's shader, compiled the first time and reused by every later open. */
 @RequiresApi(33)
 private static synchronized RuntimeShader shared() {
  if (shared == null && !unavailable) shared = create();
  return shared;
 }

 @RequiresApi(33)
 private static RuntimeShader create() {
  if (unavailable) return null;
  try { return new RuntimeShader(PROGRAM); }
  catch (RuntimeException e) { unavailable = true; Log.e(TAG, "mesh shader unavailable", e); return null; }
 }


 /** Compiles the shader ahead of the first open (called off the open path). */
 static void prepare() { if (Build.VERSION.SDK_INT >= 33) shared(); }

 /** Changes the colours (a new palette, or the app's colours arriving), keeping the motion. */
 void setPalette(PanelPalette palette) { this.palette = palette; applyPalette(); invalidateSelf(); }

 void setBlurred(boolean blurred) { if (this.blurred != blurred) { this.blurred = blurred; applyPalette(); invalidateSelf(); } }

 /** 0..1 around one loop; every light returns to its start, so the loop is seamless. */
 @Override public void setPhase(float value) { phase = value; positions(); invalidateSelf(); }

 /** Moves the colour field up or down by {@code px}, for depth while the list scrolls. */
 void setShift(float px) {
  if (shift == px) return;
  shift = px;
  moveField();
 }

 /** The colour arriving a little behind the glass as the sheet opens: {@code px} below where it
  *  rests, added to the scroll's depth shift. */
 void setSlosh(float px) {
  if (Math.abs(slosh - px) < 0.5f) return;
  slosh = px;
  moveField();
 }

 private void moveField() {
  if (shader != null && Build.VERSION.SDK_INT >= 33) shader.setFloatUniform("uShift", shift + slosh);
  invalidateSelf();
 }

 private float alpha() { return (blurred ? PanelPalette.SHELL_ALPHA : PanelPalette.SOLID_ALPHA) / 255f; }

 private void applyPalette() {
  if (shader != null && Build.VERSION.SDK_INT >= 33) {
   setLab(shader, "uBase", palette.base);
   String[] names = {"uL0", "uL1", "uL2", "uL3", "uL4"};
   for (int i = 0; i < 5; i++) setLab(shader, names[i], palette.lights[i]);
   float[] a = new float[5];
   for (int i = 0; i < 5; i++) a[i] = (palette.lights[i] >>> 24) / 255f;
   shader.setFloatUniform("uA03", a[0], a[1], a[2], a[3]);
   shader.setFloatUniform("uA4", a[4]);
   shader.setFloatUniform("uIntensity", strength.intensity);
   shader.setFloatUniform("uCapTop", strength.capTop);
   shader.setFloatUniform("uCapDrop", strength.capDrop);
   shader.setFloatUniform("uAlpha", alpha());
   shader.setFloatUniform("uWarp", 0.035f);
   shader.setFloatUniform("uShift", shift + slosh);
   paint.setShader(shader);
  }
  // The gradients are also kept with the shader: a window can draw a frame in software, where
  // shaders are not allowed.
  {
   basePaint.setColor(PanelPalette.withAlpha(palette.base, Math.round(alpha() * 255)));
   for (int i = 0; i < 5; i++) {
    int light = palette.lights[i];
    int strong = Math.round(255 * Math.min(strength.intensity * (light >>> 24) / 255f, strength.capTop) * 0.8f);
    pools[i] = new RadialGradient(0, 0, 1, new int[]{PanelPalette.withAlpha(light, strong), PanelPalette.withAlpha(light, strong / 2), light & 0xFFFFFF},
     new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
   }
  }
  positions();
 }

 @RequiresApi(33)
 private static void setLab(RuntimeShader shader, String name, int color) {
  float[] lab = PanelPalette.toOklab(color);
  shader.setFloatUniform(name, lab[0], lab[1], lab[2]);
 }

 private void positions() {
  Rect b = getBounds();
  if (b.isEmpty() || shader == null || Build.VERSION.SDK_INT < 33) return;
  String[] names = {"uP0", "uP1", "uP2", "uP3", "uP4"};
  for (int i = 0; i < 5; i++) {
   float[] p = PanelPalette.lightAt(i, phase);
   shader.setFloatUniform(names[i], p[0] * b.width(), p[1] * b.height());
  }
  shader.setFloatUniform("uT", phase);
 }

 @Override protected void onBoundsChange(Rect bounds) {
  rect.set(bounds);
  clip.reset();
  clip.addRoundRect(rect, cornerPx, cornerPx, Path.Direction.CW);
  if (shader != null && Build.VERSION.SDK_INT >= 33) {
   shader.setFloatUniform("uSize", bounds.width(), bounds.height());
   shader.setFloatUniform("uRadius", cornerPx);
   shader.setFloatUniform("uSigma", PanelPalette.SIGMA / PanelPalette.SHEET_W * bounds.width());
  }
  positions();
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
  int saved = canvas.save();
  canvas.clipPath(clip);
  canvas.drawRect(rect, basePaint);
  float r = b.width() * 0.85f;
  for (int i = 0; i < 5; i++) {
   float[] p = PanelPalette.lightAt(i, phase);
   float cx = b.left + p[0] * b.width(), cy = b.top + p[1] * b.height() - shift - slosh;
   matrix.setScale(r, r);
   matrix.postTranslate(cx, cy);
   pools[i].setLocalMatrix(matrix);
   poolPaint.setShader(pools[i]);
   canvas.drawCircle(cx, cy, r, poolPaint);
  }
  canvas.restoreToCount(saved);
 }

 @Override public void getOutline(android.graphics.Outline outline) { outline.setRoundRect(getBounds(), cornerPx); outline.setAlpha(0f); }
 @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); basePaint.setAlpha(alpha); invalidateSelf(); }
 @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
 @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
