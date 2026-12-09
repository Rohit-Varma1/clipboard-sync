package com.rohitvarma.clipboard;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Custom surfaces the stock GradientDrawable cannot draw: drifting light inside the glass and
 *  card rims lit by a gradient. */
final class PanelDrawables {
 private PanelDrawables() {}

 /** Light inside the glass that moves on a seamless loop while the panel is open. */
 interface Drifting { void setPhase(float value); }

 /** Three soft light pools that drift slowly across the upper part of the panel. */
 static final class Aurora extends Drawable implements Drifting {
  // Per pool: home x/y, drift x/y (fractions of the panel), radius (fraction of width), speed, offset.
  private static final float[][] MOTION = {
   {0.18f, 0.02f, 0.16f, 0.06f, 0.62f, 1f, 0.00f},
   {0.86f, 0.10f, 0.12f, 0.08f, 0.50f, 2f, 0.35f},
   {0.52f, 0.30f, 0.22f, 0.07f, 0.46f, 1f, 0.70f},
  };
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RadialGradient[] pools = new RadialGradient[MOTION.length];
  private final Matrix matrix = new Matrix();
  private final Path clip = new Path();
  private final float corner;
  private float phase;

  /** @param colors one translucent colour per pool, as {@link PanelTheme#pools}. */
  Aurora(float cornerPx, int[] colors) {
   corner = cornerPx;
   for (int i = 0; i < pools.length; i++)
    pools[i] = new RadialGradient(0, 0, 1, new int[]{colors[i], colors[i] & 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
  }

  /** 0..1 around one full loop; every pool returns to its start, so the loop is seamless. */
  @Override public void setPhase(float value) { phase = value; invalidateSelf(); }

  @Override protected void onBoundsChange(Rect bounds) {
   clip.reset();
   clip.addRoundRect(new RectF(bounds), corner, corner, Path.Direction.CW);
  }

  @Override public void draw(Canvas canvas) {
   Rect b = getBounds();
   if (b.isEmpty()) return;
   float w = b.width(), h = b.height();
   canvas.save();
   canvas.clipPath(clip);
   for (int i = 0; i < pools.length; i++) {
    float[] m = MOTION[i];
    double angle = 2 * Math.PI * (phase * m[5] + m[6]);
    float cx = b.left + w * (m[0] + m[2] * (float) Math.sin(angle));
    float cy = b.top + Math.min(h, w * 1.6f) * (m[1] + m[3] * (float) Math.cos(angle * 0.5 + i));
    float r = w * m[4];
    matrix.setScale(r, r);
    matrix.postTranslate(cx, cy);
    pools[i].setLocalMatrix(matrix);
    paint.setShader(pools[i]);
    canvas.drawCircle(cx, cy, r, paint);
   }
   canvas.restore();
  }

  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** Translucent card with a hairline rim. Ordinary cards catch light on their top edge;
  *  pinned cards have a rim in the theme's lights; the item on the clipboard glows brighter. */
 static final class Card extends Drawable {
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final float corner, stroke;
  private final int[] rimColors;
  private final boolean diagonal;

  Card(int fillColor, float cornerPx, float strokePx, int[] rimColors, boolean diagonal) {
   corner = cornerPx; stroke = strokePx; this.rimColors = rimColors; this.diagonal = diagonal;
   fill.setColor(fillColor);
   rim.setStyle(Paint.Style.STROKE);
   rim.setStrokeWidth(strokePx);
  }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   rect.inset(stroke / 2f, stroke / 2f);
   rim.setShader(diagonal
    ? new LinearGradient(b.left, b.top, b.right, b.bottom, rimColors, null, Shader.TileMode.CLAMP)
    : new LinearGradient(0, b.top, 0, b.bottom, rimColors, null, Shader.TileMode.CLAMP));
  }

  @Override public void draw(Canvas canvas) {
   canvas.drawRoundRect(rect, corner, corner, fill);
   canvas.drawRoundRect(rect, corner, corner, rim);
  }

  @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(), corner); }
  @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); rim.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { fill.setColorFilter(filter); rim.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** The living sheet's edge: a hairline that catches light along the top and fades down the sides. */
 static final class Rim extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final float corner, stroke;

  Rim(float cornerPx, float strokePx) {
   corner = cornerPx; stroke = strokePx;
   paint.setStyle(Paint.Style.STROKE);
   paint.setStrokeWidth(strokePx);
  }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   rect.inset(stroke / 2f, stroke / 2f);
   paint.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[]{0x59FFFFFF, 0x24FFFFFF, 0x10FFFFFF, 0x08FFFFFF},
    new float[]{0f, 0.15f, 0.55f, 1f}, Shader.TileMode.CLAMP));
  }

  @Override public void draw(Canvas canvas) { canvas.drawRoundRect(rect, corner, corner, paint); }
  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** A card of tinted glass lit from above, for the living sheet: the palette's deep tint lets about
  *  two thirds of the colour behind it through, a sheen brightens its top, and a hairline catches
  *  light along its top edge. A pinned card lights only its top-left corner; the clip on the
  *  clipboard right now is clear glass with a coloured ring and a soft glow beneath it. */
 static final class Platter extends Drawable {
  private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG),
   rim = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF(), inner = new RectF(), glowRect = new RectF(), ring = new RectF();
  private final Path outline = new Path();
  private final float corner, density;
  private final int accent, second, first;
  private final boolean pinned, current;

  Platter(float density, float cornerPx, int tint, int accent, int second, int first, boolean pinned, boolean current) {
   this.density = density; this.corner = cornerPx; this.accent = accent; this.second = second; this.first = first;
   this.pinned = pinned; this.current = current;
   // The clip on the clipboard keeps the same tinted glass (clear glass made its text hard to read
   // over light apps); its ring and glow mark it.
   fill.setColor(tint);
   rim.setStyle(Paint.Style.STROKE);
   rim.setStrokeWidth(density);
   mark.setStyle(Paint.Style.STROKE);
   mark.setStrokeWidth((current ? 1.5f : 1.2f) * density);
   // The glow reaches zero within the 14 dp the list leaves beside each card: an 8 dp blur
   // (about 5 dp sigma), offset 4 dp down.
   glow.setColor((accent & 0xFFFFFF) | 0x66000000);
   glow.setMaskFilter(new BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL));
  }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   outline.reset();
   outline.addRoundRect(rect, corner, corner, Path.Direction.CW);
   inner.set(rect);
   inner.inset(density / 2f, density / 2f);
   glowRect.set(rect);
   glowRect.offset(0, 4f * density);
   ring.set(rect);
   ring.inset(mark.getStrokeWidth() / 2f, mark.getStrokeWidth() / 2f);
   sheen.setShader(new LinearGradient(0, b.top, 0, b.bottom, 0x14FFFFFF, 0x04FFFFFF, Shader.TileMode.CLAMP));
   rim.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[]{0x4DFFFFFF, 0x0FFFFFFF, 0x08FFFFFF},
    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
   // Both run on a 45° line as long as the card's half-perimeter, as CSS's 135° gradient does.
   float reach = (b.width() + b.height()) / 2f;
   if (current) mark.setShader(new LinearGradient(b.left, b.top, b.left + reach, b.top + reach,
    new int[]{PanelPalette.toWhite(PanelPalette.opaque(first), 0.28f), PanelPalette.toWhite(PanelPalette.opaque(second), 0.30f), (accent & 0xFFFFFF) | 0x66000000},
    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
   else if (pinned) mark.setShader(new LinearGradient(b.left, b.top, b.left + reach, b.top + reach,
    new int[]{(accent & 0xFFFFFF) | 0xB3000000, accent & 0xFFFFFF}, new float[]{0f, 0.35f}, Shader.TileMode.CLAMP));
  }

  @Override public void draw(Canvas canvas) {
   if (current && canvas.isHardwareAccelerated()) {
    // The glow sits under the card only, so the glass itself is never tinted. Not in drawings
    // made in software (a drag shadow), which are cut to the card's rectangle.
    int saved = canvas.save();
    canvas.clipOutPath(outline);
    canvas.drawRoundRect(glowRect, corner, corner, glow);
    canvas.restoreToCount(saved);
   }
   canvas.drawRoundRect(rect, corner, corner, fill);
   canvas.drawRoundRect(rect, corner, corner, sheen);
   canvas.drawRoundRect(inner, corner, corner, rim);
   if (current || pinned) canvas.drawRoundRect(ring, corner, corner, mark);
  }

  @Override public void getOutline(Outline o) { o.setRoundRect(getBounds(), corner); o.setAlpha(0f); }
  @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); sheen.setAlpha(alpha); rim.setAlpha(alpha); mark.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { fill.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** A pinned card's mark: an accent strip down the left edge, cut to the card's corners, over a
  *  faint wash of the accent. Drawn as the card's foreground, so it works over every glass. */
 static final class PinMark extends Drawable {
  private final Paint wash = new Paint(Paint.ANTI_ALIAS_FLAG), strip = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path outline = new Path();
  private final RectF rect = new RectF();
  private final float corner, width;

  PinMark(float density, float cornerPx, int accent) {
   corner = cornerPx; width = 6f * density;
   wash.setColor((accent & 0xFFFFFF) | 0x38000000);
   strip.setColor(accent | 0xFF000000);
  }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   outline.reset();
   outline.addRoundRect(rect, corner, corner, Path.Direction.CW);
  }

  @Override public void draw(Canvas canvas) {
   int saved = canvas.save();
   canvas.clipPath(outline);
   canvas.drawRect(rect, wash);
   canvas.drawRect(rect.left, rect.top, rect.left + width, rect.bottom, strip);
   canvas.restoreToCount(saved);
  }

  @Override public void setAlpha(int alpha) { wash.setAlpha(alpha * 0x38 / 255); strip.setAlpha(alpha); }
  @Override public void setColorFilter(ColorFilter filter) { wash.setColorFilter(filter); strip.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** Light under the finger for the living sheet's cards and rows: a soft glow in the palette's
  *  colours where the touch is, fading in on press and out on release. No ripple. */
 static final class TouchLight extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final Path clip = new Path();
  private final int first, second;
  private final float radius, corner;
  private float x, y, level;
  private boolean pressed;
  private android.animation.ValueAnimator fade;

  TouchLight(float density, float cornerPx, int first, int second) {
   this.first = first; this.second = second; corner = cornerPx; radius = 110f * density;
  }

  /** At once to the pressed or resting light, with no fade (a row drawn for the long-press menu). */
  @Override public void jumpToCurrentState() {
   if (fade != null) fade.cancel();
   level = pressed ? 1f : 0f;
   invalidateSelf();
  }

  @Override public boolean isStateful() { return true; }

  @Override protected boolean onStateChange(int[] state) {
   boolean now = false;
   for (int s : state) if (s == android.R.attr.state_pressed) now = true;
   if (now == pressed) return false;
   pressed = now;
   if (fade != null) fade.cancel();
   fade = android.animation.ValueAnimator.ofFloat(level, now ? 1f : 0f).setDuration(now ? 90 : 320);
   fade.addUpdateListener(a -> { level = (float) a.getAnimatedValue(); invalidateSelf(); });
   fade.start();
   return true;
  }

  @Override public void setHotspot(float x, float y) { this.x = x; this.y = y; if (level > 0f) invalidateSelf(); }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   clip.reset();
   clip.addRoundRect(rect, corner, corner, Path.Direction.CW);
  }

  @Override public void draw(Canvas canvas) {
   if (level <= 0.01f || getBounds().isEmpty()) return;
   if (corner <= 0f) {
    // A row in a list (a line of the long-press menu) lights evenly from edge to edge, as on
    // iPhone; a pool of light from the finger would be cut flat at its top and bottom.
    paint.setShader(null);
    paint.setColor((first & 0xFFFFFF) | 0x2E000000);
    paint.setAlpha(Math.round(0x2E * level));
    canvas.drawRect(rect, paint);
    return;
   }
   paint.setShader(new RadialGradient(x, y, radius, new int[]{(first & 0xFFFFFF) | 0x52000000, (second & 0xFFFFFF) | 0x1F000000, second & 0xFFFFFF},
    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
   paint.setAlpha(Math.round(255 * level));
   int saved = canvas.save();
   canvas.clipPath(clip);
   canvas.drawRect(rect, paint);
   canvas.restoreToCount(saved);
  }

  @Override public void setAlpha(int alpha) {}
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }

 /** The living side sheet's hinge, lit in the edge handle's colour while the sheet swings open:
  *  a bright seam on the handle's side that floods out and fades as the sheet arrives, so the sheet
  *  seems to grow out of the handle. Nothing shows at rest. */
 static final class Seam extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private final Path clip = new Path();
  private final float corner, reach;
  private final boolean left;
  private final int color;
  private float strength;

  Seam(float density, float cornerPx, int color, boolean left) {
   this.corner = cornerPx; this.color = color; this.left = left; reach = 42f * density;
  }

  /** {@code openness} 0..1 (more past 1 while overshooting). */
  void setOpenness(float openness) {
   float t = Math.max(0f, Math.min(1f, (openness - 0.12f) / 0.6f));
   float next = 0.85f * (1f - t * t * (3 - 2 * t));
   if (Math.abs(next - strength) > 0.004f) { strength = next; invalidateSelf(); }
  }

  @Override protected void onBoundsChange(Rect b) {
   rect.set(b);
   clip.reset();
   clip.addRoundRect(rect, corner, corner, Path.Direction.CW);
   float edge = left ? b.left : b.right, inner = left ? b.left + reach : b.right - reach;
   paint.setShader(new LinearGradient(edge, 0, inner, 0, new int[]{color | 0xFF000000, (color & 0xFFFFFF) | 0x59000000, color & 0xFFFFFF},
    new float[]{0f, 0.18f, 1f}, Shader.TileMode.CLAMP));
  }

  @Override public void draw(Canvas canvas) {
   if (strength <= 0.01f || getBounds().isEmpty()) return;
   paint.setAlpha(Math.round(255 * strength));
   int saved = canvas.save();
   canvas.clipPath(clip);
   canvas.drawRect(rect, paint);
   canvas.restoreToCount(saved);
  }

  @Override public void setAlpha(int alpha) {}
  @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
 }
}
