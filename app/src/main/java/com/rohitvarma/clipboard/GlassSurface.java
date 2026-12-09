package com.rohitvarma.clipboard;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;

/** One piece of drawn glass: the panel's sheet, a card, a button or a chip. The sheet's bloom and
 *  shadow reach past its bounds, so its parent must not clip children. Software canvases and
 *  Android 12 get a plain rounded fill instead of the shader. */
final class GlassSurface extends Drawable {
 enum Role { SHELL, CARD, CONTROL, BUTTON, CHIP, SELECTED, TILE }

 private final Role role;
 private final float density, requestedRadius;
 /** A preview's own look; null follows the open panel's look. */
 private final GlassLook fixed;
 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final RectF rect = new RectF();
 private RuntimeShader shader;
 private int generation = -1;
 private int alpha = 255;
 // Touch light: where the finger is and how strongly the glass is lit there (0..1).
 private final Paint touch = new Paint(Paint.ANTI_ALIAS_FLAG);
 private float hotX = Float.NaN, hotY = Float.NaN, press;
 private boolean pressed;
 private ValueAnimator pressing;
 // Colour inside the glass: which card this is (for Mix) and the cached gradient.
 private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private int tintIndex, tintKey;
 private boolean untinted;
 private Shader tintShader;

 /** @param radiusDp corner radius, or 0 for the role's own (capsules for buttons and chips). */
 GlassSurface(Role role, float density, float radiusDp) { this(role, density, radiusDp, null); }

 /** A preview drawn with {@code look} instead of the panel's own. */
 GlassSurface(Role role, float density, float radiusDp, GlassLook look) {
  this.role = role; this.density = density; this.requestedRadius = radiusDp * density; this.fixed = look;
 }

 Role role() { return role; }

 /** This card's place in the list, so Mix can give neighbouring cards different colours. */
 GlassSurface tintIndex(int index) { tintIndex = index; return this; }

 int tintIndex() { return tintIndex; }

 /** Glass that is a control surface, not a clip card: painted card colour doesn't apply to it. */
 GlassSurface untinted() { untinted = true; return this; }

 @Override protected void onBoundsChange(Rect bounds) { shader = null; }

 @Override public void draw(Canvas canvas) {
  Rect b = getBounds();
  if (b.isEmpty()) return;
  GlassLook.track(this);
  if (!untinted) drawTint(canvas, b);
  boolean drawn = Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated() && drawShader(canvas, b);
  if (drawn) {
   if (press > 0.003f) drawTouchLight(canvas, b);
   return;
  }
  // Without the shader: a translucent fill and a hairline, enough to keep text readable.
  float r = radius(b);
  rect.set(b); rect.inset(density * .5f, density * .5f);
  paint.setShader(null); paint.setStyle(Paint.Style.FILL);
  paint.setColor(role == Role.SHELL ? 0xF00B0F17 : role == Role.SELECTED ? 0xFF6E8FB8 : 0x5A1C2230);
  paint.setAlpha(Math.round(paint.getAlpha() * alpha / 255f));
  canvas.drawRoundRect(rect, r, r, paint);
  paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(density);
  paint.setColor(0x66DCE6F5); paint.setAlpha(Math.round(paint.getAlpha() * alpha / 255f));
  canvas.drawRoundRect(rect, r, r, paint);
 }

 @androidx.annotation.RequiresApi(33)
 private boolean drawShader(Canvas canvas, Rect b) {
  if (fixed != null) {
   if (shader == null) shader = GlassOptics.create(fixed, role, b.width(), b.height(), density, requestedRadius);
  } else if (shader == null || generation != GlassOptics.generation()) {
   generation = GlassOptics.generation();
   shader = GlassOptics.get(role, b.width(), b.height(), density, requestedRadius);
  }
  if (shader == null) return false;
  float pad = pad();
  paint.setStyle(Paint.Style.FILL);
  paint.setShader(shader);
  paint.setAlpha(alpha);
  int saved = canvas.save();
  canvas.translate(b.left - pad, b.top - pad);
  canvas.drawRect(0, 0, b.width() + 2 * pad, b.height() + 2 * pad, paint);
  canvas.restoreToCount(saved);
  return true;
 }

 /** Colour inside the glass, drawn first so the glass, its edges and its light sit on top.
  *  Previews use the panel's own colour, since a Look keeps your colour. */
 private void drawTint(Canvas canvas, Rect b) {
  GlassLook look = GlassLook.current() != null ? GlassLook.current() : fixed;
  if (look == null) return;
  float a = look.tintAlpha(role);
  if (a <= .003f) return;
  int[] c = look.tintColors(role, tintIndex);
  int direction = look.tintDirection(role);
  int al = Math.round(255 * a);
  int key = java.util.Arrays.hashCode(new int[]{b.left, b.top, b.right, b.bottom, java.util.Arrays.hashCode(c), direction, al});
  if (tintShader == null || key != tintKey) {
   tintKey = key;
   int[] colors = new int[c.length];
   for (int i = 0; i < c.length; i++) colors[i] = (c[i] & 0xFFFFFF) | (al << 24);
   tintShader = direction == 1 ? new LinearGradient(b.left, 0, b.right, 0, colors, null, Shader.TileMode.CLAMP)
    : direction == 2 ? new LinearGradient(b.left, b.top, b.right, b.bottom, colors, null, Shader.TileMode.CLAMP)
    : new LinearGradient(0, b.top, 0, b.bottom, colors, null, Shader.TileMode.CLAMP);
  }
  float r = radius(b);
  rect.set(b); rect.inset(1f, 1f);
  tintPaint.setShader(tintShader);
  tintPaint.setAlpha(alpha);
  canvas.drawRoundRect(rect, r, r, tintPaint);
 }

 /** Light gathers inside the glass under the finger, and the rim nearest it catches the light. */
 private void drawTouchLight(Canvas canvas, Rect b) {
  float x = Float.isNaN(hotX) ? b.exactCenterX() : Math.max(b.left, Math.min(b.right, hotX));
  float y = Float.isNaN(hotY) ? b.exactCenterY() : Math.max(b.top, Math.min(b.bottom, hotY));
  GlassLook look = fixed != null ? fixed : GlassLook.current();
  int c = (look == null ? 0xFFFFFFFF : look.lightColorAt((x - b.left) / Math.max(1f, b.width()))) & 0x00FFFFFF;
  float reach = Math.max(b.width(), b.height()) * (role == Role.CARD ? .62f : 1.05f);
  float r = radius(b);
  rect.set(b); rect.inset(density * .6f, density * .6f);
  touch.setStyle(Paint.Style.FILL);
  // Cards are mostly under the thumb, so their light reaches further and stays visible around it.
  boolean card = role == Role.CARD;
  touch.setShader(new RadialGradient(x, y, reach,
   new int[]{c | (Math.round((card ? 150 : 92) * press) << 24), c | (Math.round((card ? 66 : 30) * press) << 24),
    c | (Math.round((card ? 18 : 6) * press) << 24), c},
   new float[]{0f, .3f, .7f, 1f}, Shader.TileMode.CLAMP));
  touch.setAlpha(alpha);
  canvas.drawRoundRect(rect, r, r, touch);
  touch.setStyle(Paint.Style.STROKE);
  touch.setStrokeWidth(density * (card ? 1.6f : 1.3f));
  int rim = (((c >> 1) & 0x7F7F7F) + 0x808080) & 0xFFFFFF; // the light's colour, paler
  touch.setShader(new RadialGradient(x, y, reach * 1.25f,
   new int[]{rim | (Math.round(235 * press) << 24), rim}, null, Shader.TileMode.CLAMP));
  canvas.drawRoundRect(rect, r, r, touch);
 }

 // Only glass you can press reacts to the finger.
 @Override public boolean isStateful() {
  return role == Role.CARD || role == Role.CONTROL || role == Role.BUTTON || role == Role.CHIP;
 }

 @Override protected boolean onStateChange(int[] state) {
  boolean now = false;
  for (int s : state) if (s == android.R.attr.state_pressed) { now = true; break; }
  if (now == pressed) return false;
  pressed = now;
  if (pressing != null) pressing.cancel();
  if (!ValueAnimator.areAnimatorsEnabled()) { press = now ? 1f : 0f; invalidateSelf(); return true; }
  // Lights up quickly under the finger; fades slowly once it lifts, like light leaving glass.
  pressing = ValueAnimator.ofFloat(press, now ? 1f : 0f).setDuration(now ? 140 : 560);
  pressing.setInterpolator(now ? new DecelerateInterpolator() : new PathInterpolator(.3f, 0f, .2f, 1f));
  pressing.addUpdateListener(a -> { press = (float) a.getAnimatedValue(); invalidateSelf(); });
  pressing.start();
  return true;
 }

 @Override public void setHotspot(float x, float y) {
  hotX = x; hotY = y;
  if (press > 0f) invalidateSelf();
 }

 @Override public void jumpToCurrentState() {
  if (pressing != null) pressing.cancel();
  press = pressed ? 1f : 0f;
 }

 @Override public void getOutline(Outline outline) {
  Rect b = getBounds();
  outline.setRoundRect(b, radius(b));
  outline.setAlpha(0f);
 }

 @Override public Rect getDirtyBounds() {
  Rect b = new Rect(getBounds());
  int pad = (int) Math.ceil(pad());
  b.inset(-pad, -pad);
  return b;
 }

 private float radius(Rect b) {
  return fixed != null ? fixed.radius(role, b.width(), b.height(), density, requestedRadius)
   : GlassLook.radiusFor(role, b.width(), b.height(), density, requestedRadius);
 }

 private float pad() { return fixed != null ? fixed.pad(role, density) : GlassLook.padFor(role, density); }

 @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
 @Override public int getAlpha() { return alpha; }
 @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
 @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
