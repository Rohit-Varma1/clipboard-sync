package com.rohitvarma.clipboard;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.*;
import java.util.Collections;
import java.util.List;

/** The slim handle on the screen edge that pulls the panel out, like the handle of Samsung's Edge
 *  panel. It lives in its own small overlay window owned by {@link OverlayService}: a swipe inward
 *  hands the finger to the panel, a tap is replayed to the app underneath, and a long press moves
 *  the handle along the edge. */
final class EdgeHandle {
 interface Host {
  /** A finger landed on the handle; the panel may be prepared out of sight in case it pulls. */
  void pressed();
  /** The touch turned out not to be a pull, so anything prepared for one can go. */
  void abandoned();
  /** A swipe inward began. The panel follows {@link #pulled} until {@link #released}. */
  void pullStarted();
  /** How far the finger is from the handle's screen edge, in pixels. */
  void pulled(float fromEdge);
  /** Positive velocity, in pixels per second, points inward (opening); {@code travelled} is how
   *  far inward the finger ended from where it first touched. */
  void released(float inwardVelocity, float travelled);
  /** An ordinary tap, in screen coordinates, meant for the app underneath. {@code injected} when
   *  it came from a virtual device (shell input, or a replayed tap) rather than the touchscreen. */
  void tapped(float x, float y, boolean injected);
  /** Accessibility services open the panel with a click instead of a swipe. */
  void activated();
 }

 private static final String TAG = "ClipEdge";
 private static final int IDLE = 0, PRESSED = 1, PULLING = 2, MOVING = 3, IGNORED = 4;
 private final Context context;
 /** Where the handle's window lives: the accessibility service's window manager while it runs
  *  (a trusted overlay, which Chrome's permission prompts accept), else the app's own. */
 private WindowManager windows;
 private boolean trusted;
 /** The app's own window manager. Screen sizes and insets are read from it: Android leaves the
  *  status bar out of an accessibility overlay's insets, since such windows sit above it. */
 private final WindowManager own;
 /** While the handle is a trusted overlay, an invisible, untouchable pixel in an ordinary window
  *  tells it whether the app on screen hides the status bar. Chrome ignores windows like that. */
 private View probe;
 private final Host host;
 private EdgeSettings settings;
 private Knob knob;
 private WindowManager.LayoutParams lp;
 private boolean panelOpen, fullscreen, preview, passingTap;
 /** When the handle last stopped taking touches for a replayed tap, and when a frame with that
  *  change was committed (0 until then): a touch that still reaches it is logged with both. */
 private long passSince, passCommitted;
 /** Longest wait for that frame; a hidden or idle window may draw none. */
 private static final long PASS_FRAME_MS = 120;
 /** After the frame, the time Android needs to hand the new window flags to the input system. */
 private static final long PASS_SETTLE_MS = 32;
 /** Match app: the last main colour sampled from the app and from right behind the handle (0 until
  *  they arrive), and the colour the handle wears for them, which fades rather than jumps. The app
  *  gives the handle its hue; what is directly behind decides whether the glass is lit or shaded. */
 private int appColor, behindColor, tint = 0xFFF2F6FA;
 private ValueAnimator tintFade;

 EdgeHandle(Context context, WindowManager windows, Host host) {
  this.context = context; this.windows = windows; this.own = windows; this.host = host;
 }

 EdgeSettings settings() { return settings; }

 /** Moves the handle into {@code next}'s windows, as a trusted accessibility overlay or as an
  *  ordinary one. The old window is removed with the window manager that added it. */
 void host(WindowManager next, boolean nextTrusted) {
  if (next == windows && nextTrusted == trusted) return;
  boolean shown = knob != null;
  release();
  windows = next; trusted = nextTrusted;
  if (shown || (settings != null && settings.enabled)) attach();
 }

 /** Shows, updates or removes the handle to match the saved settings. */
 void apply(EdgeSettings next) {
  settings = next;
  if (!next.enabled) { release(); return; }
  if (next.adaptive() && appColor != 0) { stopFade(); tint = ScreenTint.handle(appColor, !next.blend, ScreenTint.dark(behindColor)); }
  if (knob == null) { attach(); return; }
  place();
  update();
  knob.recolor();
 }

 /** Whether the handle follows the colour of the app on screen. */
 boolean adaptive() { return settings != null && settings.enabled && settings.adaptive(); }

 /** The colour the handle wears now: the app's when it matches the app, else the chosen one. */
 int color() { return settings == null ? 0 : settings.adaptive() ? tint : settings.color; }

 /** The screen areas to sample as left, top, right, bottom quads: the app (all of it, or only the
  *  strip beside the handle) and then that strip, which is what the glass sits on. Null while there
  *  is nothing to match: off, hidden, or tucked under the open panel. Neither includes the handle. */
 int[] sampleAreas() {
  if (!adaptive() || knob == null || !wanted()) return null;
  Rect bounds = screen();
  int near = dp(36), far = dp(92), top = lp.y + pad(), bottom = lp.y + lp.height - pad();
  int[] beside = settings.left ? new int[]{near, top, far, bottom}
   : new int[]{bounds.width() - far, top, bounds.width() - near, bottom};
  if (settings.besideHandle) return beside;
  Insets bars = own.getCurrentWindowMetrics().getWindowInsets()
   .getInsets(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
  Rect app = new Rect(dp(40), bars.top, bounds.width() - dp(40), bounds.height() - bars.bottom);
  if (app.width() <= 0 || app.height() <= 0) return beside;
  return new int[]{app.left, app.top, app.right, app.bottom, beside[0], beside[1], beside[2], beside[3]};
 }

 /** Freshly sampled colours of the app and of the strip behind the handle; the handle fades to its
  *  shade of them. */
 void tint(int app, int behind) {
  // Successive samples of an unchanged screen wobble by a shade; only a visible change repaints.
  if (app == 0 || behind == 0 || !adaptive()) return;
  if (appColor != 0 && !ScreenTint.noticeablyDifferent(app, appColor) && !ScreenTint.noticeablyDifferent(behind, behindColor)) return;
  appColor = app; behindColor = behind;
  if (BuildConfig.DEBUG) Log.d(TAG, "tint app=" + Integer.toHexString(app) + " behind=" + Integer.toHexString(behind));
  int target = ScreenTint.handle(app, !settings.blend, ScreenTint.dark(behind));
  stopFade();
  if (knob == null) { tint = target; return; }
  tintFade = ValueAnimator.ofArgb(tint, target);
  tintFade.setDuration(450);
  tintFade.addUpdateListener(a -> { tint = (int) a.getAnimatedValue(); if (knob != null) knob.recolor(); });
  tintFade.start();
 }

 private void stopFade() {
  if (tintFade != null) { tintFade.cancel(); tintFade = null; }
 }

 /** The panel covers the screen while open, so the handle tucks away and springs back after. */
 void setPanelOpen(boolean open) {
  if (panelOpen == open) return;
  panelOpen = open;
  refresh();
 }

 /** While the handle's settings are open, its whole touch area is tinted so its reach is visible. */
 void setPreview(boolean on) {
  preview = on;
  if (knob != null) knob.invalidate();
 }

 /** A brief glow as the handle takes the panel back in (the Into-the-handle closing). */
 void swallow() {
  if (knob != null) knob.swell.animateTo(0f, 7f, 240f, 0.42f, null);
 }

 /** Lets one replayed tap through to the app underneath, then takes touches back. With
  *  {@code ready}, it runs once the untouchable window is really in place: a frame with the change
  *  was committed and Android had a moment to pass it to the input system (or after
  *  {@link #PASS_FRAME_MS} if no frame comes). Injecting earlier lands the tap on the handle itself
  *  (seen 2026-12-04 after a fixed 24 ms wait). */
 void passTap(boolean passing, Runnable ready) {
  if (passingTap != passing) {
   passingTap = passing;
   passSince = SystemClock.uptimeMillis();
   passCommitted = 0;
   update();
  }
  if (!passing || ready == null) return;
  Knob view = knob;
  if (view == null) { ready.run(); return; }
  boolean[] done = {false};
  Runnable once = () -> { if (!done[0]) { done[0] = true; ready.run(); } };
  view.getViewTreeObserver().registerFrameCommitCallback(() -> {
   if (passingTap && passCommitted == 0) passCommitted = SystemClock.uptimeMillis();
   view.postDelayed(once, PASS_SETTLE_MS);
  });
  view.invalidate();
  view.postDelayed(once, PASS_FRAME_MS);
 }

 /** Where the handle's visible line rests on screen; the Morph opening grows out of it. */
 RectF line() {
  if (knob == null || lp == null) return null;
  float width = dp(settings.widthDp), gap = dp(2);
  float windowX = settings.left ? 0 : screen().width() - lp.width;
  float outer = settings.left ? gap : lp.width - gap, inner = settings.left ? outer + width : outer - width;
  return new RectF(windowX + Math.min(outer, inner), lp.y + pad(), windowX + Math.max(outer, inner), lp.y + lp.height - pad());
 }

 void relayout() {
  if (knob == null) return;
  place();
  update();
 }

 void release() {
  stopFade();
  if (knob == null) return;
  knob.stop();
  try { windows.removeViewImmediate(knob); } catch (IllegalArgumentException ignored) {}
  if (probe != null) {
   try { own.removeViewImmediate(probe); } catch (IllegalArgumentException ignored) {}
   probe = null;
  }
  knob = null; lp = null; passingTap = false; fullscreen = false;
 }

 private void attach() {
  knob = new Knob(context);
  int type = trusted ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
  lp = new WindowManager.LayoutParams(1, 1, type,
   WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS |
    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
  lp.setTitle("ClipboardEdgeHandle");
  lp.windowAnimations = 0;
  lp.setFitInsetsTypes(0);
  lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
  place();
  // Videos, games and readers hide the status bar; the handle steps aside with it.
  View.OnApplyWindowInsetsListener watchBars = (v, insets) -> {
   boolean full = !insets.isVisible(WindowInsets.Type.statusBars());
   if (full != fullscreen) { fullscreen = full; refresh(); }
   return insets;
  };
  if (trusted) attachProbe(watchBars); else knob.setOnApplyWindowInsetsListener(watchBars);
  try {
   windows.addView(knob, lp);
  } catch (RuntimeException e) {
   Log.w(TAG, "edge handle unavailable", e);
   knob = null; lp = null;
   return;
  }
  refresh();
 }

 @SuppressLint("RtlHardcoded")
 private void attachProbe(View.OnApplyWindowInsetsListener watchBars) {
  probe = new View(context);
  probe.setOnApplyWindowInsetsListener(watchBars);
  WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
   WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE |
    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
  p.setTitle("ClipboardEdgeProbe");
  // Fully transparent and untouchable: Android doesn't count it as covering the app below.
  p.alpha = 0f;
  p.gravity = Gravity.TOP | Gravity.LEFT;
  p.windowAnimations = 0;
  p.setFitInsetsTypes(0);
  try { own.addView(probe, p); } catch (RuntimeException e) { Log.w(TAG, "fullscreen probe unavailable", e); probe = null; }
 }

 private boolean wanted() {
  return settings != null && settings.enabled && !panelOpen && !(settings.hideInFullscreen && fullscreen);
 }

 private void refresh() {
  if (knob == null) return;
  boolean shown = wanted();
  // A pull already tucked the handle away; it returns once the panel closes.
  if (knob.state != PULLING) {
   if (shown) knob.presence.animateTo(1f, 0f, 240f, 0.52f, null);
   else knob.presence.animateTo(0f, 0f, 700f, 1f, this::update);
  }
  update();
  knob.listenTilt();
 }

 /** Window flags follow what the handle is doing. A hidden handle must never block the app below:
  *  Android lets touches pass through another app's window only while it is at most 80% opaque. */
 private void update() {
  if (knob == null) return;
  boolean busy = knob.state != IDLE;
  boolean touchable = (wanted() || busy) && !passingTap;
  boolean drawn = wanted() || busy || knob.presence.value() > 0.002f;
  int flags = touchable ? lp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
   : lp.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
  float alpha = passingTap ? 0.8f : drawn ? 1f : 0f;
  if (flags != lp.flags || alpha != lp.alpha) {
   lp.flags = flags; lp.alpha = alpha;
   try { windows.updateViewLayout(knob, lp); } catch (IllegalArgumentException ignored) {}
  }
  // Where Android's edge Back is on, it yields to at most 200 dp of an app's windows per edge.
  int protect = Math.min(lp.height, dp(196));
  int top = (lp.height - protect) / 2;
  knob.setSystemGestureExclusionRects(touchable
   ? List.of(new Rect(0, top, lp.width, top + protect)) : Collections.emptyList());
  knob.setImportantForAccessibility(touchable ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
   : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
 }

 // Left and right are physical screen edges here, whatever the reading direction.
 @SuppressLint("RtlHardcoded")
 private void place() {
  int length = dp(settings.lengthDp) + 2 * pad();
  lp.width = Math.max(dp(28), dp(settings.widthDp + 16));
  lp.height = length;
  lp.gravity = Gravity.TOP | (settings.left ? Gravity.LEFT : Gravity.RIGHT);
  lp.x = 0;
  lp.y = clampTop(Math.round(settings.position * screen().height() - length / 2f));
  if (knob != null && knob.isAttachedToWindow()) {
   try { windows.updateViewLayout(knob, lp); } catch (IllegalArgumentException ignored) {}
  }
 }

 /** Keeps the handle clear of the status bar, camera cutout and gesture bar. */
 private int clampTop(int top) {
  WindowMetrics metrics = own.getCurrentWindowMetrics();
  Insets safe = metrics.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.statusBars() |
   WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
  int max = metrics.getBounds().height() - safe.bottom - lp.height;
  return Math.max(safe.top, Math.min(max, top));
 }

 private Rect screen() { return own.getCurrentWindowMetrics().getBounds(); }

 /** Room above and below the visible line for its glow and its growth under a finger. */
 private int pad() { return dp(12); }

 private static int lighten(int color, float amount) {
  int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
  return Color.rgb(Math.round(r + (255 - r) * amount), Math.round(g + (255 - g) * amount), Math.round(b + (255 - b) * amount));
 }

 private int dp(float value) {
  return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
 }

 // Taps belong to the app underneath and are replayed there; accessibility's click opens the panel.
 @SuppressLint({"ViewConstructor", "ClickableViewAccessibility"})
 private final class Knob extends View {
  final Spring presence = new Spring(0f, 0.002f, v -> invalidate());
  final Spring swell = new Spring(0f, 0.002f, v -> invalidate());
  final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), rim = new Paint(Paint.ANTI_ALIAS_FLAG);
  final Paint lit = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
  final Paint area = new Paint(), areaEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
  final Paint edgeLight = new Paint(Paint.ANTI_ALIAS_FLAG), shine = new Paint(Paint.ANTI_ALIAS_FLAG);
  final Paint spark = new Paint(Paint.ANTI_ALIAS_FLAG), bloom = new Paint(Paint.ANTI_ALIAS_FLAG), wash = new Paint(Paint.ANTI_ALIAS_FLAG);
  final RectF pill = new RectF(), streak = new RectF();
  final Matrix lightAt = new Matrix();
  float band = 1f, colourful;
  /** Over a light backdrop the glass is shaded: darker refracting edges and a greyer body, against
   *  which the white highlight still shows. */
  boolean shaded;
  /** How strongly the glass wears its colour, 0 (clear crystal) to 1: fully for a colour the user
   *  chose or an app's signature colour such as WhatsApp's green, barely for a neutral app. */
  float tinted;
  /** Where the glass catches the light along its length (0 top, 1 bottom), following the phone's
   *  tilt, and how far it leans across; both drift instead of jumping. */
  final Spring light = new Spring(0.32f, 0.001f, v -> invalidate());
  float lightTarget = 0.32f, across;
  final float[] gravity = new float[3];
  boolean tilting, screenOn = true;
  final SensorEventListener tilt = new SensorEventListener() {
   @Override public void onSensorChanged(SensorEvent event) {
    for (int i = 0; i < 3; i++) gravity[i] += 0.2f * (event.values[i] - gravity[i]);
    float g = (float) Math.sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]);
    if (g < 1f) return;
    // Gravity in screen terms, whichever way the display is turned.
    float x = gravity[0], y = gravity[1];
    Display display = getDisplay();
    switch (display == null ? Surface.ROTATION_0 : display.getRotation()) {
     case Surface.ROTATION_90: x = -gravity[1]; y = gravity[0]; break;
     case Surface.ROTATION_180: x = -gravity[0]; y = -gravity[1]; break;
     case Surface.ROTATION_270: x = gravity[1]; y = -gravity[0]; break;
     default: break;
    }
    float along = ScreenTint.lightAlong(y / g), lean = Math.max(-1f, Math.min(1f, -x / g));
    // A dead band keeps a resting hand from redrawing every frame, so the display can idle.
    if (Math.abs(along - lightTarget) < 0.015f && Math.abs(lean - across) < 0.05f) return;
    lightTarget = along; across = lean;
    light.chase(along, 90f, 0.9f);
   }
   @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
  };
  final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
  int state = IDLE, downTop;
  float downX, downY, screenWidth;
  /** Whether the touch in progress came from a virtual device rather than the touchscreen. */
  boolean downInjected;
  VelocityTracker tracker;

  // A quick tap is meant for the app underneath, so the handle only lights up for a real hold.
  final Runnable lightUp = () -> swell.animateTo(1f, 0f, 520f, 0.55f, null);
  final Runnable longPress = () -> {
   if (state != PRESSED) return;
   state = MOVING;
   host.abandoned();
   performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
   swell.animateTo(1.3f, 0f, 520f, 0.5f, null);
  };

  Knob(Context context) {
   super(context);
   rim.setColor(0xFF000000);
   rim.setStyle(Paint.Style.STROKE);
   rim.setStrokeWidth(Math.max(1f, dp(0.75f)));
   area.setColor(0x33A99BFF);
   areaEdge.setColor(0xAAA99BFF);
   areaEdge.setStyle(Paint.Style.STROKE);
   areaEdge.setStrokeWidth(dp(1.5f));
   setContentDescription("Clipboard handle · swipe in to open the clipboard");
   setOnClickListener(v -> host.activated());
  }

  @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
   super.onSizeChanged(w, h, oldw, oldh);
   recolor();
  }

  /** At rest the line wears the chosen colour; under a finger it brightens into a gradient of the
   *  same colour and glows with it. White keeps the panel's lavender-to-rose light. */
  void recolor() {
   int h = Math.max(1, getHeight());
   boolean matching = settings.adaptive();
   int base = matching ? tint : settings.color;
   fill.setShader(null);
   fill.setColor(base);
   // Over a dark app the hairline turns light, so smoky glass still has an edge.
   rim.setColor(matching && behindColor != 0 && ScreenTint.dark(behindColor) ? 0xFFFFFFFF : 0xFF000000);
   if (matching) {
    lit.setShader(new LinearGradient(0, 0, 0, h, lighten(base, 0.45f), base, Shader.TileMode.CLAMP));
   } else if (settings.aurora()) {
    fill.setShader(new LinearGradient(0, 0, 0, h, 0xFFB9ADFF, 0xFFFFA3D8, Shader.TileMode.CLAMP));
    lit.setShader(new LinearGradient(0, 0, 0, h, lighten(0xFFB9ADFF, 0.3f), lighten(0xFFFFA3D8, 0.3f), Shader.TileMode.CLAMP));
   } else if ("white".equals(settings.colorName)) {
    lit.setShader(new LinearGradient(0, 0, 0, h, 0xFFB9ADFF, 0xFFFFA3D8, Shader.TileMode.CLAMP));
   } else {
    lit.setShader(new LinearGradient(0, 0, 0, h, lighten(base, 0.45f), base, Shader.TileMode.CLAMP));
   }
   glow.setColor(!matching && ("white".equals(settings.colorName) || settings.aurora()) ? 0xFF9B8CFF : base);
   if (glass()) {
    // The rim picks up the app's colour. Light catches a glass rod at its ends; over light apps
    // the rim is a soft tinted shadow instead, since white light would vanish there. A chosen colour
    // never samples the screen, so its glass is always lit. The more colourful the app or colour, the
    // more of its hue the rim, body and glow carry.
    boolean dark = !matching || behindColor == 0 || ScreenTint.dark(behindColor);
    shaded = !dark;
    // Only a colourful app or colour glows through the glass at rest; grey haze on a neutral one looks muddy.
    int hue = matching ? appColor : base;
    colourful = hue == 0 ? 0f : Math.min(1f, ScreenTint.hsv(hue)[1] * ScreenTint.hsv(hue)[2] * 2.5f);
    tinted = matching ? colourful : 1f;
    int edge = (dark ? ScreenTint.mix(0xFFFFFFFF, base, 0.25f + 0.45f * tinted)
     : ScreenTint.mix(0xFF000000, base, 0.3f + 0.45f * tinted)) & 0xFFFFFF;
    float[] strength = dark ? new float[]{0.85f, 0.3f, 0.18f, 0.55f} : new float[]{0.75f, 0.38f, 0.28f, 0.6f};
    int[] stops = new int[4];
    for (int i = 0; i < 4; i++) stops[i] = Math.round(255 * strength[i]) << 24 | edge;
    float stroke = Math.max(1f, dp(1));
    edgeLight.setShader(new LinearGradient(0, 0, 0, h, stops, new float[]{0f, 0.3f, 0.7f, 1f}, Shader.TileMode.CLAMP));
    edgeLight.setStyle(Paint.Style.STROKE);
    edgeLight.setStrokeWidth(stroke);
    // The specular highlight and inner shine are bands centred on zero, slid to the light each frame.
    band = Math.max(dp(24), h * 0.34f);
    spark.setShader(new LinearGradient(0, -band / 2f, 0, band / 2f, new int[]{0x00FFFFFF, 0xF5FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
    spark.setStyle(Paint.Style.STROKE);
    spark.setStrokeWidth(stroke * 1.25f);
    shine.setShader(new LinearGradient(0, -band * 0.7f, 0, band * 0.7f, new int[]{0x00FFFFFF, 0xB3FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
    bloom.setColor(dark ? ScreenTint.lighten(base, 0.35f) : base);
    bloom.setShader(settings.aurora() ? new LinearGradient(0, 0, 0, h, ScreenTint.lighten(0xFFB9ADFF, 0.35f),
     ScreenTint.lighten(0xFFFFA3D8, 0.35f), Shader.TileMode.CLAMP) : null);
    wash.setColor(0xFFFFFFFF);
   }
   listenTilt();
   invalidate();
  }

  @Override protected void onDraw(Canvas canvas) {
   if (preview) {
    canvas.drawRect(0, 0, getWidth(), getHeight(), area);
    float inset = areaEdge.getStrokeWidth() / 2f;
    canvas.drawRect(inset, inset, getWidth() - inset, getHeight() - inset, areaEdge);
   }
   float shown = presence.value();
   if (shown <= 0.002f || settings == null) return;
   float s = Math.max(0f, swell.value()), lift = Math.min(1f, s), fade = Math.min(1f, shown);
   // Under a finger the line widens and lengthens so it stays visible around the thumb.
   float width = dp(settings.widthDp) + dp(5) * s, grow = dp(5) * s, gap = dp(2);
   float slide = (1f - shown) * (width + gap + dp(6));
   float outer = settings.left ? gap - slide : getWidth() - gap + slide;
   float inner = settings.left ? outer + width : outer - width;
   pill.set(Math.min(outer, inner), pad() - grow, Math.max(outer, inner), getHeight() - pad() + grow);
   float radius = width / 2f;
   if (glass()) { drawGlass(canvas, fade, lift, radius); return; }
   if (lift > 0f) {
    // A soft halo from stacked translucent shapes; a blur mask would rasterise on the CPU each frame.
    for (int ring = 3; ring >= 1; ring--) {
     float g = dp(2.5f) * ring;
     glow.setAlpha(Math.round(255 * 0.14f * lift * fade / ring));
     canvas.drawRoundRect(pill.left - g, pill.top - g, pill.right + g, pill.bottom + g, radius + g, radius + g, glow);
    }
   }
   float rest = (100 - settings.transparency) / 100f * (1f - lift) * fade;
   if (rest > 0f) {
    fill.setAlpha(Math.round(255 * rest));
    canvas.drawRoundRect(pill, radius, radius, fill);
    // A hairline keeps the white line readable on white pages.
    rim.setAlpha(Math.round(0x40 * rest));
    canvas.drawRoundRect(pill, radius, radius, rim);
   }
   if (lift > 0f) {
    lit.setAlpha(Math.round(255 * lift * fade));
    canvas.drawRoundRect(pill, radius, radius, lit);
   }
  }

  boolean glass() { return settings.glass; }

  /** Liquid glass: the app's (or the chosen) colour glowing faintly around a nearly clear rod, light
   *  along its rim, and a highlight that slides with the phone's tilt. Under a finger the glass brightens
   *  and blooms rather than turning solid. Transparency scales the resting effect. */
  private void drawGlass(Canvas canvas, float fade, float lift, float radius) {
   float base = (100 - settings.transparency) / 100f * fade;
   float strength = Math.min(1f, base / 0.55f), bright = Math.min(1f, strength + lift * fade);
   if (bright <= 0.002f) return;
   float glowing = ((0.05f + 0.06f * tinted) * colourful + 0.16f * lift) * bright;
   if (glowing > 0.004f) {
    // Many faint layers, each a little wider, fall off smoothly where a few would show steps.
    for (int ring = 6; ring >= 1; ring--) {
     float g = dp(1.25f) * ring * (1f + 0.5f * lift), falloff = 1f - (ring - 1) / 6f;
     bloom.setAlpha(Math.round(255 * glowing * falloff * falloff * 0.45f));
     canvas.drawRoundRect(pill.left - g, pill.top - g, pill.right + g, pill.bottom + g, radius + g, radius + g, bloom);
    }
   }
   // No background blur behind the rod. A blur region makes SurfaceFlinger compose the app below on
   // the GPU, and with this handle redrawing as the phone tilts, the Pixel's layer cache kept showing
   // a stale frame of that app (Alarmy's voice screen stayed on Listening after it had changed).
   fill.setAlpha(Math.round(255 * ((shaded ? 0.4f : 0.22f + 0.18f * tinted) * base + 0.2f * lift * fade)));
   canvas.drawRoundRect(pill, radius, radius, fill);
   if (lift > 0f) {
    wash.setAlpha(Math.round(255 * 0.18f * lift * fade));
    canvas.drawRoundRect(pill, radius, radius, wash);
   }
   float inset = edgeLight.getStrokeWidth() / 2f;
   edgeLight.setAlpha(Math.round(255 * bright));
   canvas.drawRoundRect(pill.left + inset, pill.top + inset, pill.right - inset, pill.bottom - inset, radius, radius, edgeLight);
   float y = pill.top + pill.height() * light.value();
   lightAt.setTranslate(0, y);
   spark.getShader().setLocalMatrix(lightAt);
   spark.setAlpha(Math.round(255 * bright));
   canvas.drawRoundRect(pill.left + inset, pill.top + inset, pill.right - inset, pill.bottom - inset, radius, radius, spark);
   // The inner shine runs down the side away from the screen edge and leans with the phone.
   float sheen = Math.max(dp(1), pill.width() * 0.28f), offset = pill.width() * (0.2f + 0.08f * across * (settings.left ? -1 : 1));
   float x = settings.left ? pill.right - offset - sheen : pill.left + offset;
   float top = Math.max(pill.top + radius, y - band * 0.7f), bottom = Math.min(pill.bottom - radius, y + band * 0.7f);
   if (bottom > top) {
    streak.set(x, top, x + sheen, bottom);
    shine.getShader().setLocalMatrix(lightAt);
    shine.setAlpha(Math.round(255 * bright));
    canvas.drawRoundRect(streak, sheen / 2f, sheen / 2f, shine);
   }
  }

  /** The tilt sensor runs only while a glass handle with moving light is on screen. */
  void listenTilt() {
   boolean want = settings != null && glass() && settings.shimmer && screenOn && isAttachedToWindow() && wanted();
   if (want == tilting) return;
   tilting = want;
   SensorManager sensors = context.getSystemService(SensorManager.class);
   Sensor accelerometer = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
   if (accelerometer == null) { tilting = false; return; }
   if (want) sensors.registerListener(tilt, accelerometer, SensorManager.SENSOR_DELAY_UI);
   else { sensors.unregisterListener(tilt); light.chase(0.32f, 90f, 0.9f); lightTarget = 0.32f; across = 0f; }
  }

  @Override public void onScreenStateChanged(int state) {
   super.onScreenStateChanged(state);
   screenOn = state == SCREEN_STATE_ON;
   listenTilt();
  }

  @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); listenTilt(); }

  @Override public boolean onTouchEvent(MotionEvent e) {
   float x = e.getRawX(), y = e.getRawY();
   switch (e.getActionMasked()) {
    case MotionEvent.ACTION_DOWN:
     if (passingTap) {
      long now = SystemClock.uptimeMillis();
      Log.i(TAG, "touch reached the handle while it lets a tap through: untouchable " + (now - passSince) +
       " ms ago, frame " + (passCommitted == 0 ? "not committed" : (now - passCommitted) + " ms ago"));
     }
     state = PRESSED; downX = x; downY = y; downTop = lp.y;
     downInjected = injected(e);
     screenWidth = screen().width();
     track(e, true);
     postDelayed(lightUp, 90);
     postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
     host.pressed();
     return true;
    case MotionEvent.ACTION_MOVE: {
     track(e, false);
     float inward = settings.left ? x - downX : downX - x, along = y - downY;
     if (state == PRESSED) {
      if (inward > slop && inward >= Math.abs(along) * 0.7f) {
       state = PULLING;
       removeCallbacks(longPress); removeCallbacks(lightUp);
       performHapticFeedback(HapticFeedbackConstants.GESTURE_START);
       // The handle tucks into the edge as the panel it pulled takes over.
       presence.animateTo(0f, 0f, 900f, 1f, null);
       host.pullStarted();
      } else if (Math.hypot(inward, along) > slop) {
       // Along the edge or outward is not a pull; the handle just settles back.
       state = IGNORED;
       removeCallbacks(longPress); removeCallbacks(lightUp);
       host.abandoned();
       relax();
      }
     }
     if (state == PULLING) host.pulled(settings.left ? x : screenWidth - x);
     else if (state == MOVING) moveTo(downTop + Math.round(along));
     return true;
    }
    case MotionEvent.ACTION_UP:
    case MotionEvent.ACTION_CANCEL: {
     boolean lifted = e.getActionMasked() == MotionEvent.ACTION_UP;
     track(e, false);
     float velocity = 0f;
     if (tracker != null) {
      tracker.computeCurrentVelocity(1000);
      velocity = settings.left ? tracker.getXVelocity() : -tracker.getXVelocity();
      tracker.recycle(); tracker = null;
     }
     removeCallbacks(longPress); removeCallbacks(lightUp);
     int was = state;
     state = IDLE;
     // A cancelled pull (Android took the touch away) closes rather than leaving a half-open panel.
     if (was == PULLING) {
      // Decide from where the finger actually let go, even if a slow frame skipped some moves.
      if (lifted) host.pulled(settings.left ? x : screenWidth - x);
      host.released(lifted ? velocity : -1e6f, lifted ? (settings.left ? x - downX : downX - x) : 0f);
     }
     else {
      host.abandoned();
      if (was == PRESSED && lifted) host.tapped(x, y, downInjected);
      else if (was == MOVING) savePosition();
     }
     relax();
     update();
     return true;
    }
   }
   return false;
  }

  private void relax() { swell.animateTo(0f, 0f, 380f, 0.85f, null); }

  /** Shell input and replayed taps arrive from a virtual device (id -1 on the Pixel); a finger
   *  arrives from the touchscreen, a real device. */
  private boolean injected(MotionEvent e) {
   InputDevice device = e.getDevice();
   return device == null || device.isVirtual();
  }

  /** Velocity is tracked in screen coordinates because a long press moves the window itself. */
  private void track(MotionEvent e, boolean start) {
   if (start) { if (tracker != null) tracker.recycle(); tracker = VelocityTracker.obtain(); }
   if (tracker == null) return;
   MotionEvent raw = MotionEvent.obtain(e);
   raw.setLocation(e.getRawX(), e.getRawY());
   tracker.addMovement(raw);
   raw.recycle();
  }

  private void moveTo(int top) {
   int clamped = clampTop(top);
   if (clamped == lp.y) return;
   lp.y = clamped;
   try { windows.updateViewLayout(this, lp); } catch (IllegalArgumentException ignored) {}
  }

  private void savePosition() {
   float centre = (lp.y + lp.height / 2f) / screen().height();
   EdgeSettings.prefs(context).edit().putFloat("position", centre).apply();
  }

  void stop() {
   presence.cancel(); swell.cancel(); light.cancel();
   if (tilting) { context.getSystemService(SensorManager.class).unregisterListener(tilt); tilting = false; }
   removeCallbacks(longPress); removeCallbacks(lightUp);
   if (tracker != null) { tracker.recycle(); tracker = null; }
   state = IDLE;
  }
 }
}
