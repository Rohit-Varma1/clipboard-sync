package com.rohitvarma.clipboard;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;

/** "Copied", the way an iPhone's Dynamic Island says it: after a tap copies a clip, a black pill
 *  grows out of the camera hole with a tick drawn on a coloured disc, holds for about a second and
 *  shrinks back. If the clip also went into the box you were typing in, the word turns to "Pasted".
 *  It never shows the clip itself (the pill sits above every app and in screenshots).
 *
 *  With the accessibility service on, the pill is a trusted overlay that can sit on the status bar
 *  around the camera hole; without it, it shows just under the status bar. Either way the window
 *  never takes focus or touches, so the app below keeps its keyboard and the paste still lands. */
final class CopiedIsland {
 private static final String TAG = "CopiedIsland";
 private static final long HOLD = 1100;
 private final Context context;
 private final WindowManager own;
 private final Handler main = new Handler(Looper.getMainLooper());
 private final float density;
 private WindowManager host;
 private Pill pill;
 private ValueAnimator timeline;

 CopiedIsland(Context context, WindowManager own) {
  this.context = context; this.own = own;
  density = context.getResources().getDisplayMetrics().density;
 }

 /** Shows "Copied" in the colours of {@code start} → {@code end} (the disc behind the tick). */
 void copied(int start, int end) {
  if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return;
  try { attach(start, end); } catch (RuntimeException e) { Log.w(TAG, "island unavailable", e); release(); return; }
  Pill p = pill;
  p.rolled = 0f;
  if (timeline != null) timeline.cancel();
  // One timeline: grow (0–380 ms), tick (90–350), word (120–420), hold, shrink (last 420 ms).
  long total = 380 + HOLD + 420;
  timeline = ValueAnimator.ofFloat(0f, total).setDuration(total);
  timeline.setInterpolator(null);
  PathInterpolator grow = new PathInterpolator(0.34f, 1.3f, 0.64f, 1f), ease = new PathInterpolator(0.3f, 0f, 0f, 1f),
   shrink = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
  timeline.addUpdateListener(a -> {
   float t = (float) a.getAnimatedValue();
   float out = Math.max(0f, (t - 380 - HOLD) / 420f);
   p.open = out > 0 ? 1f - shrink.getInterpolation(out) : grow.getInterpolation(Math.min(1f, t / 380f));
   p.tick = ease.getInterpolation(clamp((t - 90) / 260f));
   p.word = out > 0 ? clamp(1f - out * 3.5f) : ease.getInterpolation(clamp((t - 120) / 300f));
   p.invalidate();
  });
  timeline.addListener(new android.animation.AnimatorListenerAdapter() {
   boolean cancelled;
   @Override public void onAnimationCancel(android.animation.Animator animation) { cancelled = true; }
   @Override public void onAnimationEnd(android.animation.Animator animation) { if (!cancelled) release(); }
  });
  timeline.start();
 }

 /** The clip went into the box you were typing in: the word rolls to "Pasted" while it's showing. */
 void pasted() {
  Pill p = pill;
  if (p == null || timeline == null || !timeline.isRunning()) return;
  ValueAnimator roll = ValueAnimator.ofFloat(0f, 1f).setDuration(260);
  roll.setInterpolator(new PathInterpolator(0.3f, 0f, 0f, 1f));
  roll.addUpdateListener(a -> { p.rolled = (float) a.getAnimatedValue(); p.invalidate(); });
  roll.start();
 }

 @android.annotation.SuppressLint("RtlHardcoded") // Screen coordinates: the camera hole is where it is.
 private void attach(int start, int end) {
  if (pill != null) { pill.setColours(start, end); return; }
  WindowManager trusted = HandleAccessibility.windows();
  host = trusted != null ? trusted : own;
  int w = Math.round(220 * density), h = Math.round(64 * density);
  WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
   trusted != null ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
   WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
   PixelFormat.TRANSLUCENT);
  lp.gravity = Gravity.TOP | Gravity.LEFT;
  lp.setFitInsetsTypes(0);
  lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
  lp.windowAnimations = 0;
  lp.setTitle("ClipboardCopiedIsland");
  // An ordinary overlay above 80% opacity would swallow taps meant for the app below.
  if (trusted == null) lp.alpha = 0.8f;
  // The hole and the status bar come from this app's own window metrics: an accessibility
  // overlay's insets leave the status bar out.
  WindowInsets insets = own.getCurrentWindowMetrics().getWindowInsets();
  Rect bounds = own.getCurrentWindowMetrics().getBounds();
  DisplayCutout cutout = insets.getDisplayCutout();
  Rect hole = cutout == null ? null : cutout.getBoundingRectTop();
  boolean onHole = trusted != null && hole != null && !hole.isEmpty();
  float holeSize = onHole ? Math.min(hole.width(), hole.height()) : 0f;
  int centreX = onHole ? hole.centerX() : bounds.centerX();
  int centreY = onHole ? hole.centerY() : insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top + Math.round(6 * density) + h / 2;
  // The window stays on screen; a hole off to one side is where the pill starts, and it glides to
  // the window's middle as it grows.
  int margin = Math.round(4 * density);
  lp.x = Math.max(bounds.left + margin, Math.min(bounds.right - w - margin, centreX - w / 2));
  lp.y = centreY - h / 2;
  pill = new Pill(context, density, holeSize, centreX - lp.x);
  pill.setColours(start, end);
  host.addView(pill, lp);
 }

 void release() {
  if (timeline != null) { timeline.cancel(); timeline = null; }
  Pill p = pill;
  pill = null;
  if (p != null && host != null) {
   try { host.removeViewImmediate(p); } catch (IllegalArgumentException | IllegalStateException ignored) {}
  }
  host = null;
 }

 private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

 /** The pill itself, drawn in the middle of its window. */
 private static final class Pill extends View {
  private final float density, hole, holeX;
  private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG),
   disc = new Paint(Paint.ANTI_ALIAS_FLAG), check = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
  private final RectF rect = new RectF(), dot = new RectF();
  private final Path tickPath = new Path(), drawn = new Path();
  private final android.graphics.Matrix across = new android.graphics.Matrix();
  // Unit-width gradients, stretched to the pill each frame with a matrix (no allocation while drawing).
  private LinearGradient glowShade, rimShade, discShade;
  private final PathMeasure measure = new PathMeasure();
  float open, tick, word, rolled;

  /** @param holeX the camera hole's centre within this window, where the pill starts. */
  Pill(Context context, float density, float hole, float holeX) {
   super(context);
   this.density = density; this.hole = hole; this.holeX = holeX;
   body.setColor(0xFF000000);
   rim.setStyle(Paint.Style.STROKE);
   rim.setStrokeWidth(Math.max(1f, 0.75f * density));
   glow.setMaskFilter(new BlurMaskFilter(7f * density, BlurMaskFilter.Blur.NORMAL));
   check.setStyle(Paint.Style.STROKE);
   check.setStrokeCap(Paint.Cap.ROUND);
   check.setStrokeJoin(Paint.Join.ROUND);
   check.setStrokeWidth(2.2f * density);
   check.setColor(0xFF17121F);
   text.setColor(0xFFFFFFFF);
   text.setTextSize(14f * density);
   text.setTypeface(Typeface.create(Typeface.create("google-sans-flex", Typeface.NORMAL), 620, false));
   setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
  }

  void setColours(int start, int end) {
   glowShade = new LinearGradient(0, 0, 1, 0, start & 0x66FFFFFF, end & 0x66FFFFFF, Shader.TileMode.CLAMP);
   rimShade = new LinearGradient(0, 0, 1, 0, (start & 0xFFFFFF) | 0x59000000, (end & 0xFFFFFF) | 0x40000000, Shader.TileMode.CLAMP);
   discShade = new LinearGradient(0, 0, 1, 1, start, end, Shader.TileMode.CLAMP);
   glow.setShader(glowShade); rim.setShader(rimShade); disc.setShader(discShade);
   invalidate();
  }

  private void stretch(LinearGradient shade, float left, float top, float width, float height) {
   across.setScale(width, height);
   across.postTranslate(left, top);
   shade.setLocalMatrix(across);
  }

  @Override protected void onDraw(Canvas canvas) {
   if (open <= 0.001f) return;
   float cy = getHeight() / 2f, cx = holeX + (getWidth() / 2f - holeX) * Math.min(1f, open);
   float fullW = 132f * density, fullH = 36f * density;
   float startW = hole > 0 ? hole : 14f * density, startH = hole > 0 ? hole : 14f * density;
   float w = startW + (fullW - startW) * open, h = startH + (fullH - startH) * Math.min(1f, open);
   rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
   float r = h / 2f;
   // A soft glow in the disc's colours, fading out well inside the window.
   stretch(glowShade, rect.left, 0, rect.width(), 1f);
   glow.setAlpha(Math.round(255 * Math.min(1f, open)));
   canvas.drawRoundRect(rect, r, r, glow);
   canvas.drawRoundRect(rect, r, r, body);
   stretch(rimShade, rect.left, 0, rect.width(), 1f);
   canvas.drawRoundRect(rect, r, r, rim);
   float d = 20f * density, left = rect.left + 9f * density;
   if (tick > 0f && w > d + 18f * density) {
    dot.set(left, cy - d / 2f, left + d, cy + d / 2f);
    stretch(discShade, dot.left, dot.top, dot.width(), dot.height());
    disc.setAlpha(Math.round(255 * Math.min(1f, tick * 2f)));
    canvas.drawOval(dot, disc);
    tickPath.reset();
    tickPath.moveTo(dot.left + d * 0.27f, dot.top + d * 0.52f);
    tickPath.lineTo(dot.left + d * 0.44f, dot.top + d * 0.69f);
    tickPath.lineTo(dot.left + d * 0.74f, dot.top + d * 0.34f);
    measure.setPath(tickPath, false);
    drawn.reset();
    measure.getSegment(0f, measure.getLength() * tick, drawn, true);
    canvas.drawPath(drawn, check);
   }
   if (word > 0f) {
    int saved = canvas.save();
    canvas.clipRect(rect);
    float x = left + d + 8f * density, base = cy - (text.ascent() + text.descent()) / 2f;
    float slide = (1f - word) * 6f * density;
    text.setAlpha(Math.round(255 * word * (1f - rolled)));
    canvas.drawText("Copied", x + slide, base - rolled * 10f * density, text);
    if (rolled > 0f) {
     text.setAlpha(Math.round(255 * word * rolled));
     canvas.drawText("Pasted", x + slide, base + (1f - rolled) * 10f * density, text);
    }
    canvas.restoreToCount(saved);
   }
  }
 }
}
