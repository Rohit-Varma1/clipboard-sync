package com.rohitvarma.clipboard;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Static smoked glass. Shaders are sized once per bounds change, with no idle animation,
 *  offscreen bitmap or per-frame allocation. The real window blur supplies the backdrop. */
final class CrystalSurface extends Drawable {
 enum Kind { SHELL, CARD, CONTROL, SILVER }
 private final Kind kind;
 private final float density, radius, variation;
 private final boolean blurred, current;
 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final RectF outer = new RectF(), inner = new RectF(), line = new RectF();
 private final Path clip = new Path(), bevel = new Path();
 private Shader body, rim, sheen, cool, warm, innerRim, optical;
 private int alpha = 255;

 CrystalSurface(Kind kind, float density, float radiusDp, boolean blurred, boolean current) {
  this(kind, density, radiusDp, blurred, current, 0);
 }

 CrystalSurface(Kind kind, float density, float radiusDp, boolean blurred, boolean current, int variation) {
  this.variation = variation;
  this.kind = kind; this.density = density; this.radius = radiusDp * density;
  this.blurred = blurred; this.current = current;
 }

 @Override protected void onBoundsChange(Rect b) {
  outer.set(b); outer.inset(density * 0.5f, density * 0.5f);
  inner.set(outer); inner.inset(density * (kind == Kind.SHELL ? 2f : 0.9f), density * (kind == Kind.SHELL ? 2f : 0.9f));
  line.set(inner); line.inset(density * 0.6f, density * 0.6f);
  float w = b.width(), h = b.height();
  if (w <= 0 || h <= 0) return;
  if (android.os.Build.VERSION.SDK_INT >= 33) {
   optical = kind == Kind.SHELL ? ReferenceRimShader.get(b.width(), b.height(), density, blurred)
    : kind == Kind.CARD ? ReferenceCardShader.get(b.width(), b.height(), density, variation)
    : kind == Kind.CARD ? ReferenceCardShader.get(b.width(), b.height(), density, variation)
    : ReferenceControlShader.get(b.width(), b.height(), density, kind == Kind.SILVER);
   if (optical == null) optical = SmokedGlassShader.get(b.width(), b.height(), density, radius, kind.ordinal(), blurred, current, variation);
  }
  if (kind == Kind.SHELL) {
   body = vertical(b, blurred ? new int[]{0xDB0F1219, 0xED090C11, 0xE70B0E14} : new int[]{0xFF10131A, 0xFF090C11, 0xFF0C1017});
   rim = new LinearGradient(b.left, b.top, b.right, b.bottom,
    new int[]{0xFFB9C2D3, 0xFF536078, 0xFF202838, 0xFF493744, 0xFF6C86AA, 0xFF202A3C},
    new float[]{0, .13f, .35f, .63f, .84f, 1}, Shader.TileMode.CLAMP);
   innerRim = vertical(b, new int[]{0xB6D4DAE8, 0x202C3549, 0x407589AB, 0xB4B0C2DF});
   cool = new RadialGradient(b.left, b.top + h * .83f, Math.max(1, w * .8f),
    new int[]{0x1D49729F, 0x0049729F}, null, Shader.TileMode.CLAMP);
   warm = new RadialGradient(b.right, b.top + h * .08f, Math.max(1, w * .8f),
    new int[]{0x104E283E, 0x004E283E}, null, Shader.TileMode.CLAMP);
   sheen = new RadialGradient(b.left + w * .1f, b.top, Math.max(1, w * .85f),
    new int[]{0x235F6D88, 0x005F6D88}, null, Shader.TileMode.CLAMP);
  } else if (kind == Kind.SILVER) {
   body = vertical(b, new int[]{0xFFF1F2F6, 0xFFC9CDD8, 0xFFA0A6B4, 0xFFD8DCE6});
   rim = vertical(b, new int[]{0xFFF8FAFF, 0xFF929AAA, 0xFFE7EBF3});
   sheen = new RadialGradient(b.left + w * .28f, b.top, Math.max(1, w * .8f),
    new int[]{0x80FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP);
  } else {
   body = vertical(b, kind == Kind.CARD
    ? new int[]{current ? 0xDD292E38 : 0xC11D222B, 0xA50D1117, 0xD2161B23}
    : new int[]{0xC6242933, 0xA3151821, 0xBF1A1D26});
   rim = vertical(b, new int[]{current ? 0xD2DBE4F5 : 0x8999A4B8, 0x17323B4C, 0x20465066, 0x6B8993A7});
   innerRim = vertical(b, new int[]{0x186A7486, 0x001A2030, 0x1030394C});
   sheen = new RadialGradient(b.left + w * .12f, b.top, Math.max(1, w * .9f),
    new int[]{kind == Kind.CARD ? 0x2C9FAABD : 0x1E9FAABD, 0x009FAABD}, null, Shader.TileMode.CLAMP);
  }
  bevel.reset(); bevel.setFillType(Path.FillType.EVEN_ODD);
  bevel.addRoundRect(outer, radius, radius, Path.Direction.CW);
  bevel.addRoundRect(inner, radius-density*2, radius-density*2, Path.Direction.CW);
  clip.reset(); clip.addRoundRect(inner, Math.max(0, radius-density*2), Math.max(0, radius-density*2), Path.Direction.CW);
 }

 private Shader vertical(Rect b, int[] colors) {
  return new LinearGradient(0, b.top, 0, b.bottom, colors, null, Shader.TileMode.CLAMP);
 }

 @Override public void draw(Canvas canvas) {
  if (getBounds().isEmpty()) return;
  paint.setAlpha(alpha); paint.setStyle(Paint.Style.FILL);
  if (optical != null && canvas.isHardwareAccelerated()) {
   int saved = canvas.save(); canvas.translate(getBounds().left, getBounds().top);
   paint.setShader(optical); canvas.drawRect(0, 0, getBounds().width(), getBounds().height(), paint);
   canvas.restoreToCount(saved); return;
  }
  if (kind == Kind.SHELL) {
   paint.setShader(rim); canvas.drawPath(bevel, paint);
   paint.setShader(body); canvas.drawRoundRect(inner, radius-density*2, radius-density*2, paint);
   canvas.save(); canvas.clipPath(clip);
   paint.setShader(cool); canvas.drawRect(inner, paint);
   paint.setShader(warm); canvas.drawRect(inner, paint);
   paint.setShader(sheen); canvas.drawRect(inner, paint);
   canvas.restore();
   paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(density * .65f);
   paint.setShader(innerRim); canvas.drawRoundRect(line, radius-density*3, radius-density*3, paint);
   paint.setShader(rim); canvas.drawRoundRect(outer, radius, radius, paint);
  } else {
   paint.setShader(body); canvas.drawRoundRect(outer, radius, radius, paint);
   paint.setShader(sheen); canvas.drawRoundRect(outer, radius, radius, paint);
   paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(density * .7f);
   paint.setShader(rim); canvas.drawRoundRect(outer, radius, radius, paint);
   if (innerRim != null) {
    paint.setStrokeWidth(density * .5f); paint.setShader(innerRim);
    canvas.drawRoundRect(inner, radius-density, radius-density, paint);
   }
  }
 }

 @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(), kind == Kind.SHELL && android.os.Build.VERSION.SDK_INT >= 33 ? getBounds().width()*52f/622f : radius); }
 @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
 @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
 @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
