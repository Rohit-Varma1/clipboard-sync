package com.rohitvarma.clipboard;

import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** The selected filter's lit glass, drawn once behind the whole chip row so it can flow from chip to
 *  chip like a drop of liquid: the edge in front springs ahead, the tail follows, and the drop thins
 *  a little while it is stretched. The chips' text turns as the drop passes over them. */
final class ChipDroplet extends Drawable {
 private final float density;
 private int idleText, liveText;
 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final Spring left, right;
 private ViewGroup row;
 private RuntimeShader shader;
 private int version = -1;
 private float top, bottom, restWidth;
 private boolean placed;
 // Plain capsule (Original's living colour): a gradient with a lit top edge and a soft glow.
 private final boolean plain;
 private int capsuleStart, capsuleEnd;
 private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG), highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final RectF capsule = new RectF();

 /** @param idleText text colour of a chip the drop isn't on; {@code liveText} of the one it is on. */
 ChipDroplet(float density, int idleText, int liveText) { this(density, idleText, liveText, false, 0, 0, 0); }

 /** A plain gradient capsule that flows the same way, drawn without the glass shader. */
 ChipDroplet(float density, int idleText, int liveText, int capsuleStart, int capsuleEnd, int glowColor) {
  this(density, idleText, liveText, true, capsuleStart, capsuleEnd, glowColor);
 }

 private ChipDroplet(float density, int idleText, int liveText, boolean plain, int capsuleStart, int capsuleEnd, int glowColor) {
  this.density = density; this.idleText = idleText; this.liveText = liveText;
  this.plain = plain; this.capsuleStart = capsuleStart; this.capsuleEnd = capsuleEnd;
  left = new Spring(0f, 0.5f, v -> moved());
  right = new Spring(0f, 0.5f, v -> moved());
  glow.setColor(glowColor);
  glow.setMaskFilter(new BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL));
  highlight.setStyle(Paint.Style.STROKE);
  highlight.setStrokeWidth(density);
 }

 void attach(ViewGroup row) { this.row = row; }

 /** Sends the drop to the selected chip: a jump the first time, a flow after that. */
 void follow(View chip) {
  // A chip from a list rebuilt again before it was ever laid out has no place yet (0, 0).
  if (chip == null || !chip.isAttachedToWindow() || chip.getWidth() <= 0) return;
  float l = chip.getLeft(), r = chip.getRight();
  top = chip.getTop(); bottom = chip.getBottom(); restWidth = r - l;
  if (!placed) {
   placed = true;
   left.snap(l); right.snap(r);
   return;
  }
  if (Math.abs(left.value() - l) < 0.5f && Math.abs(right.value() - r) < 0.5f) { moved(); return; }
  boolean toRight = l > left.value();
  // The leading edge is quick and a little bouncy; the tail is slower, so the drop stretches.
  (toRight ? right : left).chase(toRight ? r : l, 760f, 0.6f);
  (toRight ? left : right).chase(toRight ? l : r, 250f, 0.8f);
 }

 void stop() { left.cancel(); right.cancel(); }

 /** New colours for the plain capsule (a palette change), keeping where it is. */
 void setColours(int idle, int live, int start, int end, int glowColor) {
  idleText = idle; liveText = live; capsuleStart = start; capsuleEnd = end;
  glow.setColor(glowColor);
  moved();
 }

 private void moved() {
  invalidateSelf();
  if (row == null) return;
  float l = left.value(), r = right.value();
  for (int i = 0; i < row.getChildCount(); i++) {
   View child = row.getChildAt(i);
   if (!(child instanceof TextView) || child.getWidth() <= 0) continue;
   float overlap = Math.max(0f, Math.min(r, child.getRight()) - Math.max(l, child.getLeft()));
   float covered = Math.min(1f, overlap / child.getWidth());
   // The chip's own glass gives way to the drop as it arrives, and returns as it leaves.
   if (child.getBackground() != null) child.getBackground().setAlpha(Math.round(255 * (1f - covered)));
   if (idleText != liveText) ((TextView) child).setTextColor(blend(idleText, liveText, covered));
  }
 }

 @Override public void draw(Canvas canvas) {
  if (!placed) return;
  if (!plain && (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated())) return;
  if (!plain) GlassLook.track(this);
  float l = left.value(), r = right.value(), w = r - l, h = bottom - top;
  if (w < 1f || h < 1f) return;
  // Stretched, it thins a little, as a drop of liquid keeps its volume.
  float stretch = Math.max(0f, w - restWidth) / Math.max(1f, restWidth);
  float drawn = h * (1f - Math.min(0.16f, stretch * 0.22f));
  if (plain) drawPlain(canvas, l, (top + bottom - drawn) / 2f, w, drawn);
  else drawShader(canvas, l, (top + bottom - drawn) / 2f, w, drawn);
 }

 private void drawPlain(Canvas canvas, float x, float y, float w, float h) {
  capsule.set(x, y, x + w, y + h);
  float r = h / 2f;
  // The glow sits 3 dp low and fades out within the row's padding.
  capsule.offset(0, 3f * density);
  canvas.drawRoundRect(capsule, r, r, glow);
  capsule.offset(0, -3f * density);
  paint.setShader(new LinearGradient(x, y, x + w, y + h, capsuleStart, capsuleEnd, Shader.TileMode.CLAMP));
  canvas.drawRoundRect(capsule, r, r, paint);
  highlight.setShader(new LinearGradient(0, y, 0, y + h, new int[]{0x66FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.45f}, Shader.TileMode.CLAMP));
  capsule.inset(density / 2f, density / 2f);
  canvas.drawRoundRect(capsule, r, r, highlight);
 }

 @androidx.annotation.RequiresApi(33)
 private void drawShader(Canvas canvas, float x, float y, float w, float h) {
  GlassLook look = GlassLook.current();
  if (look == null) return;
  if (shader == null) shader = GlassOptics.createRaw();
  if (shader == null) return;
  if (version != GlassOptics.version()) {
   version = GlassOptics.version();
   look.applyMaterial(shader, GlassSurface.Role.SELECTED, density);
   look.applyLight(shader);
  }
  shader.setFloatUniform("uSize", w, h);
  shader.setFloatUniform("uPad", 0f);
  shader.setFloatUniform("uRadius", h / 2f);
  paint.setShader(shader);
  int saved = canvas.save();
  canvas.translate(x, y);
  canvas.drawRect(0, 0, w, h, paint);
  canvas.restoreToCount(saved);
 }

 private static int blend(int a, int b, float t) {
  int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255, aa = a >>> 24;
  int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255, ba = b >>> 24;
  return (Math.round(aa + (ba - aa) * t) << 24) | (Math.round(ar + (br - ar) * t) << 16)
   | (Math.round(ag + (bg - ag) * t) << 8) | Math.round(ab + (bb - ab) * t);
 }

 @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
 @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
 @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
