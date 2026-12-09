package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

/** How the side sheet arrives and leaves. Every opening is a pose of one number, the sheet's
 *  openness (0 tucked past the edge, 1 at rest, beyond either end while a spring overshoots), so a
 *  finger can drive any of them directly and the release spring plays the rest. A closing is its
 *  own pose of a 0..1 time, played when the sheet is dismissed rather than pushed away by a finger,
 *  which runs the opening backwards.
 *
 *  The first six openings move views. The rest are drawn: the sheet stays where it rests and
 *  {@link SideShader} bends its pixels, which needs Android 13. Any opening can also wear a colour
 *  split and a band of light, drawn the same way over the moving views. */
final class SideMotion {
 // Curtain and Genie were removed (2026-10-08), Ember (2026-10-24, "weird and cheap") and Shards
 // (2026-10-24, "harsh even at 0 strength": Rohit wants beautiful and gentle), Bloom and Lagoon
 // (2026-10-25: something seemed to sit on top of Bloom; he disliked Lagoon's markings) and Swing (2026-10-30);
 // a stored one opens as Glide.
 static final String[] STYLES = {"glide", "door", "morph", "deal", "jelly", "flip",
  "fold", "liquid", "vortex", "warp", "ripple", "tiles", "bubble", "scroll", "silk", "aurora", "dawn", "prism", "halo",
  "pour", "beacon", "focus"};
 static final String[] LABELS = {"Glide", "Door", "Morph", "Deal", "Jelly", "Flip",
  "Fold", "Liquid", "Vortex", "Warp", "Ripple", "Tiles", "Bubble", "Scroll", "Silk", "Aurora", "Dawn", "Prism", "Halo",
  "Pour", "Beacon", "Focus"};
 private static final int FIRST_DRAWN = 6;
 static final String[] HINTS = {
  "Slides in with its clips fanning after it.",
  "Swings open from the edge like a glass door.",
  "A glass tongue follows your finger out of the handle, then balloons into the panel.",
  "The glass slides in, then everything on it is dealt in, one piece at a time.",
  "A soft gel that stretches as it moves and settles with a wobble.",
  "Each clip flaps down into place after the one above, like a departure board.",
  "Unfolds from the edge in glass pleats that catch the light.",
  "Pours out of the handle as a bulge of liquid glass, then sloshes level.",
  "Spirals out of the handle and unwinds into place.",
  "Arrives at light speed: streaks of colour that snap into focus.",
  "Comes in under water: rings roll out from the handle and settle.",
  "A wave of glass tiles flips into place, spreading from the handle.",
  "Blows out of the handle as a soap bubble swirling with colour, then pops flat into the panel.",
  "Unrolls from the edge like a glass scroll, light rolling over the curl.",
  "Floats in like a silk sheet on a breeze: soft waves roll across it and a satin sheen glides over the folds as it settles.",
  "A curtain of northern lights sweeps in from the edge in slow folds and leaves the glass clear behind it.",
  "A line of warm golden light runs across the middle, then the glass opens up and down from it like a sunrise.",
  "Sweeps in behind a thin rainbow, the glass softly split into its colours until it settles clear.",
  "A neon line traces the panel's outline from the handle, then the glass fills in from the edges.",
  "Fills from the bottom like water poured into a glass, a bright water line rising and gently sloshing.",
  "A lighthouse beam sweeps round from the handle and lights the glass into being as it passes.",
  "Arrives soft and glowing, out of focus, and draws into sharp focus like a camera lens finding it."};
 // Stiffness and damping ratio of each opening's release spring. The slower ones are the ones whose
 // character is in the arrival: at the old shared speed Morph and Deal were over in about 100 ms.
 private static final float[][] SPRINGS = {
  {400f, 0.64f}, {400f, 0.64f}, {170f, 0.62f}, {190f, 0.8f}, {380f, 0.62f}, {210f, 0.82f},
  {230f, 0.6f}, {200f, 0.72f}, {150f, 0.66f}, {230f, 0.85f}, {210f, 0.7f}, {140f, 0.9f},
  {150f, 0.55f}, {170f, 0.85f}, {120f, 0.78f}, {140f, 0.85f}, {140f, 0.88f}, {150f, 0.85f}, {120f, 0.88f},
  {120f, 0.8f}, {110f, 0.9f}, {120f, 0.85f}};

 // The closings from Breeze on are drawn by SideShader, like the drawn openings, and need Android 13.
 // Shatter (2026-10-24, too harsh) and Swing away (2026-10-30) were removed; a stored one plays Reverse.
 static final String[] CLOSINGS = {"reverse", "handle", "drop", "dissolve", "tv", "breeze", "melt", "ink", "mist", "tide", "drain", "sweep"};
 static final String[] CLOSING_LABELS = {"Reverse", "Into the handle", "Drop", "Dissolve", "Switch off", "Breeze", "Melt", "Ink", "Mist", "Tide", "Drain", "Sweep"};
 private static final int FIRST_DRAWN_CLOSING = 5;
 static final String[] CLOSING_HINTS = {
  "Plays the opening backwards, at the pace it came in.",
  "Shrinks into the handle, which glows as it swallows it.",
  "Falls away with a slight spin.",
  "Drifts toward you out of focus and fades.",
  "Squeezes into a bright line like an old TV, then zips into the edge.",
  "Lifts away like silk on a breeze, rippling softly as it fades.",
  "Goes soft like hot glass and sags down off the screen in a slow wave.",
  "Draws back into the handle like a drop of watercolour, its edge soft and pearly.",
  "Turns to soft haze and drifts away, the far edge first.",
  "Drawn back to the edge like a receding wave, a soft line of foam along its front.",
  "The glass runs out like water, its bright line falling to the bottom.",
  "A lighthouse beam turns back up to the handle and the glass goes out behind it."};
 private static final long[] CLOSING_MS = {0, 400, 460, 440, 480, 820, 760, 700, 900, 720, 820, 760};

 private final float density;
 private final Spring trail;
 private String style = STYLES[0];
 /** The sheet's corner in dp, which Morph's outline must match (34 for living colour, else 32). */
 float cornerDp = 32f;
 /** Door with an echo (the living sheet): each row swings in a beat after the one above, by turning
  *  and growing only, since a sideways shift would cut rows flat at the list's edge. */
 boolean echo;
 // Jelly's wobble, 0 (none: a plain slide) to 1 (the first Jelly, which Rohit found too intense).
 private float wobble = EdgeSettings.DEFAULT_WOBBLE / 100f;
 // The dials every opening shares, each 0..1 except speed, which multiplies the spring's pace.
 private float amount, split, glint, speed = 1f, bounce = 0.5f, closeSpeed = 1f;
 // Compiled once per style; null while nothing is drawn over the sheet.
 private final java.util.Map<String, SideShader> shaders = new java.util.HashMap<>();
 private SideShader shader;
 private View stage;
 private boolean lit;
 // The window the sheet sits in, kept for a drawn closing even when the opening draws nothing, and
 // whether a drawn closing has taken it over (the opening's light must then stay off).
 private View window;
 private boolean closingDrawn;
 // The closing this sheet will play, and the drawn closings whose GPU program has been built once.
 private String closingName = CLOSINGS[0];
 private final java.util.Set<String> warmed = new java.util.HashSet<>();
 private View card;
 private View[] lead = new View[0];
 private ViewGroup rows;
 private boolean left;
 private float lastOpenness;
 // Where the handle's line and the resting sheet sit on screen, and the glass clip for the shape
 // that reveals rather than moves it (Morph).
 private final RectF handle = new RectF(), sheet = new RectF(), clip = new RectF();
 private float clipRadius;

 SideMotion(Context context) {
  density = context.getResources().getDisplayMetrics().density;
  // A second mass tied to the sheet by a loose spring: it lags on the way in and wobbles on.
  // Jelly stretches by it, Liquid, Ripple, Bubble and Silk slosh by it, and the colour split follows it.
  trail = new Spring(0f, 0.0005f, v -> { if (trails() && card != null) pose(lastOpenness); });
 }

 /** A stored opening that this phone can play; the drawn ones need Android 13. */
 static String valid(String style) {
  String known = pick(STYLES, style);
  return drawn(known) && Build.VERSION.SDK_INT < 33 ? STYLES[0] : known;
 }

 /** Drawn by bending the sheet's pixels rather than by moving its views. */
 static boolean drawn(String style) { return index(STYLES, style) >= FIRST_DRAWN; }

 /** How many openings this phone can play, counted from the start of {@link #STYLES}. */
 static int count() { return Build.VERSION.SDK_INT >= 33 ? STYLES.length : FIRST_DRAWN; }

 /** A stored closing this phone can play; the drawn ones need Android 13. */
 static String validClosing(String closing) {
  int i = index(CLOSINGS, closing);
  return i >= FIRST_DRAWN_CLOSING && Build.VERSION.SDK_INT < 33 ? CLOSINGS[0] : CLOSINGS[i];
 }

 /** How many closings this phone can play, counted from the start of {@link #CLOSINGS}. */
 static int closingCount() { return Build.VERSION.SDK_INT >= 33 ? CLOSINGS.length : FIRST_DRAWN_CLOSING; }

 /** The release spring for an opening: {stiffness, damping ratio}. */
 static float[] spring(String style) { return SPRINGS[index(STYLES, style)]; }

 static long closingMillis(String closing) { return CLOSING_MS[index(CLOSINGS, closing)]; }

 /** The release spring of the opening this sheet began with; Jelly's overshoot follows its wobble.
  *  Speed quickens or slows it, and Bounce runs from no overshoot, through the style's own, to
  *  about twice as springy. */
 float[] openSpring() {
  float[] spring = spring(style).clone();
  if ("jelly".equals(style)) spring[1] = lerp(0.9f, spring[1], wobble);
  spring[0] *= speed * speed;
  spring[1] = bounce <= 0.5f ? lerp(1f, spring[1], bounce * 2f)
   : lerp(spring[1], Math.max(0.3f, spring[1] * 0.55f), bounce * 2f - 1f);
  return spring;
 }

 /** The stiffness Reverse closes with: the opening's own spring at the opening's Speed, so it plays
  *  back at the pace it came in, then quickened or slowed by Closing speed. It used to be a fixed 380
  *  for every opening, which ran Scroll at Speed 50% back about four times faster than it opened
  *  (Pixel, 2026-10-25: roll gone in 115 ms against about 500 ms in). */
 float reverseStiffness() {
  return spring(style)[0] * speed * speed * closeSpeed * closeSpeed;
 }

 /** Called on the sheet's first frame, once its size is known. {@code stage} is the window the
  *  sheet sits in, which the drawn openings paint across; {@code handleLine} is the handle's
  *  visible line on screen, where Morph, the drawn openings and the Into-the-handle closing start. */
 void begin(EdgeSettings settings, View stage, View card, boolean left, RectF handleLine, View[] lead, ViewGroup rows) {
  style = valid(settings.motion);
  closingName = settings.closing;
  wobble = settings.wobble / 100f;
  amount = settings.strength(style) / 100f;
  split = settings.split / 100f;
  glint = settings.glint / 100f;
  speed = settings.speed / 100f;
  closeSpeed = settings.closeSpeed / 100f;
  speed = speed / settings.debugSlow;
  bounce = settings.bounce / 100f;
  this.card = null;
  trail.snap(0f);
  lastOpenness = 0f;
  this.card = card; this.left = left; this.lead = lead; this.rows = rows;
  window = stage;
  closingDrawn = false;
  card.setPivotX(left ? 0f : card.getWidth());
  card.setPivotY(card.getHeight() / 2f);
  card.setCameraDistance(9000 * density);
  int[] at = new int[2];
  card.getLocationOnScreen(at);
  sheet.set(at[0] - card.getTranslationX(), at[1] - card.getTranslationY(),
   at[0] - card.getTranslationX() + card.getWidth(), at[1] - card.getTranslationY() + card.getHeight());
  handle.set(handleLine != null ? handleLine : new RectF(left ? sheet.left - dp(12) : sheet.right + dp(6),
   sheet.centerY() - dp(60), left ? sheet.left - dp(6) : sheet.right + dp(12), sheet.centerY() + dp(60)));
  clip.set(0, 0, card.getWidth(), card.getHeight());
  clipRadius = cornerDp * density;
  if ("morph".equals(this.style)) {
   card.setOutlineProvider(new ViewOutlineProvider() {
    @Override public void getOutline(View view, Outline outline) {
     outline.setRoundRect(Math.round(clip.left), Math.round(clip.top), Math.round(clip.right), Math.round(clip.bottom), clipRadius);
    }
   });
   card.setClipToOutline(true);
  }
  shader = null;
  this.stage = null;
  if (Build.VERSION.SDK_INT >= 33 && (drawn(style) || split > 0f || glint > 0f)) {
   shader = shaders.computeIfAbsent(drawn(style) ? style : "", SideShader::create);
   if (shader != null) {
    this.stage = stage;
    stage.getLocationOnScreen(at);
    RectF rest = new RectF(sheet);
    rest.offset(-at[0], -at[1]);
    shader.place(stage.getWidth(), stage.getHeight(), rest, handle.centerY() - at[1], left, density);
   } else if (drawn(style)) style = STYLES[0];
  }
 }

 void end() {
  trail.cancel();
  unlight();
  if (closingDrawn && window != null) window.setRenderEffect(null);
  closingDrawn = false;
  card = null; rows = null; stage = null; window = null; shader = null; lead = new View[0];
 }

 private boolean trails() { return "jelly".equals(style) || shader != null; }

 /** Also re-run after cards are added, so late cards join the pose. */
 void pose(float p) {
  if (card == null) return;
  lastOpenness = p;
  float travel = card.getWidth() + 10 * density, sign = left ? -1f : 1f, rest = clamp(p, 0f, 1f);
  float lag = 0f;
  if (trails()) {
   // Jelly's mass settles faster as its wobble comes down; Liquid, Ripple, Bubble and Silk keep sloshing.
   if (trail.value() != p) {
    if ("jelly".equals(style)) trail.chase(p, 260f, lerp(0.95f, 0.4f, wobble));
    else if ("liquid".equals(style)) trail.chase(p, 140f, 0.45f);
    else if ("ripple".equals(style)) trail.chase(p, 150f, 0.3f);
    else if ("bubble".equals(style)) trail.chase(p, 160f, 0.3f);
    else if ("silk".equals(style)) trail.chase(p, 110f, 0.4f);
    else if ("pour".equals(style)) trail.chase(p, 110f, 0.3f);
    else trail.chase(p, 220f, 0.75f);
   }
   lag = p - trail.value();
  }
  switch (style) {
   case "door": {
    // Hinged on the screen edge; the free edge stays under the finger (its width times cos).
    float angle = p >= 1f ? -(p - 1f) * 60f : p <= 0f ? 90f : (float) Math.toDegrees(Math.acos(p));
    card.setTranslationX(0f);
    card.setRotationY(-sign * angle);
    card.setAlpha(p <= 0.004f ? 0f : 1f);
    if (echo) {
     int depth = 0;
     for (View v : content()) {
      float delay = 0.05f * Math.min(depth++, 8);
      float q = p >= 1f ? 1f : clamp((p - delay) / Math.max(0.2f, 1f - delay), 0f, 1f);
      v.setTranslationX(0f);
      v.setCameraDistance(9000 * density);
      v.setPivotX(left ? 0f : v.getWidth());
      v.setPivotY(v.getHeight() / 2f);
      v.setRotationY(-sign * (1f - q) * 38f);
      v.setScaleX(0.94f + 0.06f * q);
      v.setScaleY(0.94f + 0.06f * q);
     }
    } else for (View v : content()) v.setTranslationX(sign * (1f - p) * dp(10));
    break;
   }
   case "morph": {
    morph(p);
    // Content surfaces once the glass has room for it. The stagger stops after eight rows, so every
    // row is fully shown at rest (it used to keep growing, fading clips further down the list).
    float shown = clamp((p - 0.5f) / 0.4f, 0f, 1f);
    int depth = 0;
    for (View v : content()) {
     float own = clamp(shown * 1.5f - 0.06f * Math.min(depth++, 8), 0f, 1f);
     v.setAlpha(own);
     v.setTranslationY((1f - own) * dp(16));
    }
    break;
   }
   case "deal": {
    // The glass runs slightly ahead; then header, search, filters and every clip are dealt from
    // well past the edge, each waiting a little longer than the one before.
    card.setTranslationX(sign * (1f - (p >= 1f ? p : Math.min(1f, p * 1.3f))) * travel);
    View[] all = content();
    for (int i = 0; i < all.length; i++) {
     float delay = 0.075f * Math.min(i, 9), q = (p - delay) / (1f - delay);
     View v = all[i];
     v.setPivotX(left ? 0f : v.getWidth());
     v.setPivotY(v.getHeight());
     v.setTranslationX(sign * (1f - q) * travel * 1.1f);
     v.setRotation(sign * (1f - q) * 16f);
     v.setAlpha(clamp(q * 3f, 0f, 1f));
    }
    break;
   }
   case "jelly": {
    card.setTranslationX(sign * (1f - p) * travel);
    // Leading the jelly stretches it along the pull and thins it; overshooting squashes it.
    card.setScaleX(clamp(1f + 0.5f * wobble * lag, 1f - 0.07f * wobble, 1f + 0.1f * wobble));
    card.setScaleY(clamp(1f - 0.22f * wobble * lag, 1f - 0.035f * wobble, 1f + 0.035f * wobble));
    break;
   }
   case "flip": {
    card.setTranslationX(sign * (1f - p) * travel);
    View[] all = content();
    for (int i = 0; i < all.length; i++) {
     // Each flap hangs from its top edge and falls into place after the one above.
     float delay = 0.07f * Math.min(i, 9), q = (p - delay) / (1f - delay);
     View v = all[i];
     v.setCameraDistance(6000 * density);
     v.setPivotX(v.getWidth() / 2f);
     v.setPivotY(0f);
     v.setRotationX(q >= 1f ? -(q - 1f) * 45f : (1f - clamp(q, 0f, 1f)) * 90f);
     v.setAlpha(q <= 0.02f ? 0f : 1f);
    }
    break;
   }
   case "fold": case "liquid": case "vortex": case "warp": case "ripple": case "tiles":
   case "bubble": case "scroll": case "silk": case "aurora": case "dawn": case "prism": case "halo":
   case "pour": case "beacon": case "focus": {
    // The sheet sits where it rests and the shader draws it wherever the opening has it.
    card.setTranslationX(0f);
    card.setAlpha(p <= 0.004f ? 0f : 1f);
    break;
   }
   default: {
    card.setTranslationX(sign * (1f - p) * travel);
    float scale = 0.94f + 0.06f * rest;
    card.setScaleX(scale);
    card.setScaleY(scale);
    // Content trails the glass, more the further down it sits, fanning in as the sheet arrives
    // and following through past rest when the spring overshoots.
    int depth = 0;
    for (View v : content()) v.setTranslationX(sign * (1f - p) * dp(16) * Math.min(++depth, 9));
   }
  }
  light(p, lag);
  if (Math.abs(p - 1f) < 0.0005f && Math.abs(lag) < 0.0005f) warmClosing();
 }

 /** Draws this frame's bend, colour split and band of light across the window, and nothing at all
  *  once the sheet is at rest, so an open panel costs what it did before. */
 private void light(float p, float lag) {
  if (shader == null || stage == null || closingDrawn || Build.VERSION.SDK_INT < 33) return;
  boolean bent = drawn(style) && (Math.abs(p - 1f) > 0.0005f || Math.abs(lag) > 0.0005f) && p > 0.004f;
  // The split opens with the sheet's speed and closes as it rests; Vortex also splits by its twist.
  float fringe = split * clamp(lag * 3.2f, -1f, 1f) * dp(16);
  if ("vortex".equals(style)) fringe += amount * clamp(1f - p, -1f, 1f) * dp(10);
  float streak = "warp".equals(style) ? amount * Math.min(1.2f, 0.6f * (1f - clamp(p, 0f, 1f)) + 2.2f * Math.abs(lag)) : 0f;
  // The band of light rides the trailing mass across the glass and is gone before it rests.
  float band = (p - lag - 0.3f) / 0.55f * 1.9f - 0.3f;
  float shine = band > -0.4f && band < 1.7f && p > 0.004f ? glint * 0.6f : 0f;
  if (!bent && Math.abs(fringe) < 0.3f && shine == 0f) { unlight(); return; }
  RenderEffect effect = shader.frame(p, lag, amount, fringe, streak, band, shine);
  if ("focus".equals(style)) {
   // Focus: the glass is blurred first, then grown and lit by its shader.
   float soft = dp(26) * (0.4f + amount) * (1f - clamp(p, 0f, 1f)) * (1f - clamp(p, 0f, 1f)) + dp(10) * Math.abs(lag);
   if (soft > 0.5f) effect = RenderEffect.createChainEffect(effect, RenderEffect.createBlurEffect(soft, soft, Shader.TileMode.DECAL));
  }
  stage.setRenderEffect(effect);
  lit = true;
 }

 private void unlight() {
  if (lit && stage != null) stage.setRenderEffect(null);
  lit = false;
 }

 /** A dismissal of its own, {@code t} running 0 to 1 over {@link #closingMillis}. It starts from the
  *  sheet at rest, so every opening can pair with every closing. */
 void closePose(String closing, float t) {
  if (card == null) return;
  float sign = left ? -1f : 1f;
  if (!"reverse".equals(closing)) unlight();
  switch (closing) {
   case "breeze": case "melt": case "ink": case "mist": case "tide":
   case "drain": case "sweep": {
    if (drawClosing(closing, t)) break;
    card.setAlpha(1f - t); // The GPU refused the closing: a plain fade.
    break;
   }
   case "handle": {
    float pull = easeIn(t);
    card.setPivotX(handle.centerX() - sheet.left);
    card.setPivotY(handle.centerY() - sheet.top);
    card.setScaleX(lerp(1f, 0.02f, pull));
    card.setScaleY(lerp(1f, 0.08f, easeIn(clamp(t * 1.1f, 0f, 1f))));
    card.setAlpha(1f - clamp((t - 0.7f) / 0.3f, 0f, 1f));
    break;
   }
   case "drop": {
    float fall = t * t;
    card.setPivotX(card.getWidth() / 2f);
    card.setPivotY(card.getHeight() / 2f);
    card.setTranslationY(fall * (sheet.height() + dp(260)));
    card.setRotation(-sign * fall * 12f);
    card.setAlpha(1f - clamp((t - 0.65f) / 0.35f, 0f, 1f));
    break;
   }
   case "dissolve": {
    // It goes out of focus while drifting toward you, and only then fades; fading first hid the blur.
    float soft = 1f - (1f - t) * (1f - t);
    card.setPivotX(card.getWidth() / 2f);
    card.setPivotY(card.getHeight() / 2f);
    card.setScaleX(1f + 0.1f * soft);
    card.setScaleY(1f + 0.1f * soft);
    float blur = dp(30) * soft;
    card.setRenderEffect(blur < 0.5f ? null : RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL));
    card.setAlpha(1f - t * t * t);
    break;
   }
   case "tv": {
    // First the picture squeezes into a glowing line, then the line zips into the edge.
    float squeeze = clamp(t / 0.55f, 0f, 1f), zip = clamp((t - 0.55f) / 0.45f, 0f, 1f);
    float s = squeeze * squeeze * (3f - 2f * squeeze);
    card.setPivotY(card.getHeight() / 2f);
    card.setPivotX(left ? 0f : card.getWidth());
    card.setScaleY(lerp(1f, 0.012f, s));
    card.setScaleX(lerp(1f + 0.04f * s, 0.02f, easeIn(zip)));
    ColorMatrix glow = new ColorMatrix();
    float lift = 255f * 0.9f * s;
    glow.set(new float[]{1, 0, 0, 0, lift, 0, 1, 0, 0, lift, 0, 0, 1, 0, lift, 0, 0, 0, 1, 0});
    card.setRenderEffect(s < 0.01f ? null : RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(glow)));
    card.setAlpha(1f - clamp((zip - 0.7f) / 0.3f, 0f, 1f));
    break;
   }
   default: pose(1f - t);
  }
 }

 /** A drawn closing's first frame builds its GPU program, which took about 130 ms on Rohit's Pixel
  *  and stuttered the start of the first one after the app started. Once the sheet has come to
  *  rest, draw one frame of it before it begins (it looks exactly like the resting sheet), so the
  *  real one starts smoothly. */
 private void warmClosing() {
  if (Build.VERSION.SDK_INT < 33 || window == null || closingDrawn || lit || warmed.contains(closingName)
   || index(CLOSINGS, closingName) < FIRST_DRAWN_CLOSING) return;
  SideShader drawn = shaders.computeIfAbsent(closingName, SideShader::create);
  warmed.add(closingName);
  if (drawn == null) return;
  int[] at = new int[2];
  window.getLocationOnScreen(at);
  RectF rest = new RectF(sheet);
  rest.offset(-at[0], -at[1]);
  drawn.place(window.getWidth(), window.getHeight(), rest, handle.centerY() - at[1], left, density);
  View warming = window;
  warming.setRenderEffect(drawn.frame(-1f, 0f, 0.7f, 0f, 0f, 0f, 0f));
  // Cleared a frame later, once that frame has been drawn with it.
  Runnable clear = () -> { if (warming == window && !closingDrawn && !lit) warming.setRenderEffect(null); };
  warming.postOnAnimation(() -> warming.postOnAnimation(clear));
 }

 /** Breeze and Melt: the sheet stays at rest and its window is drawn lifting away or melting over it. */
 private boolean drawClosing(String closing, float t) {
  if (Build.VERSION.SDK_INT < 33 || window == null) return false;
  SideShader drawn = shaders.computeIfAbsent(closing, SideShader::create);
  if (drawn == null) return false;
  if (!closingDrawn) {
   // The opening's trailing mass would redraw the opening's light over the closing.
   trail.cancel();
   closingDrawn = true;
   int[] at = new int[2];
   window.getLocationOnScreen(at);
   RectF rest = new RectF(sheet);
   rest.offset(-at[0], -at[1]);
   drawn.place(window.getWidth(), window.getHeight(), rest, handle.centerY() - at[1], left, density);
  }
  window.setRenderEffect(drawn.frame(t, 0f, 0.7f, 0f, 0f, 0f, 0f));
  // Gone by the end: the effect is cleared as the window goes, which would show the sheet for a frame.
  card.setAlpha(t >= 1f ? 0f : 1f);
  return true;
 }

 /** The glass grows from the handle's line: first a tongue pulled inward along the handle's
  *  height, then it balloons to the sheet's full height. Its inner edge stays under the finger. */
 private void morph(float p) {
  float across = clamp(p, 0f, 1f), tall = ease(clamp((p - 0.3f) / 0.6f, 0f, 1f));
  float outer = left ? lerp(handle.left, sheet.left, across) : lerp(handle.right, sheet.right, across);
  float inner = left ? lerp(handle.right, sheet.right, across) : lerp(handle.left, sheet.left, across);
  float top = lerp(handle.top, sheet.top, tall), bottom = lerp(handle.bottom, sheet.bottom, tall);
  float width = Math.abs(inner - outer), height = bottom - top;
  // The card moves so that the growing shape sits centred inside it, then settles at rest.
  float centreX = (inner + outer) / 2f, centreY = (top + bottom) / 2f;
  card.setTranslationX(centreX - sheet.centerX());
  card.setTranslationY(centreY - sheet.centerY());
  float w = card.getWidth(), h = card.getHeight();
  clip.set((w - width) / 2f, (h - height) / 2f, (w + width) / 2f, (h + height) / 2f);
  clipRadius = Math.min(Math.min(width, height) / 2f, lerp(Math.min(width, height) / 2f, cornerDp * density, tall));
  // A spring overshoot swells the drop before it rests.
  float swell = p > 1f ? 1f + (p - 1f) * 1.1f : 1f;
  card.setScaleX(swell);
  card.setScaleY(swell);
  card.setAlpha(p <= 0.004f ? 0f : 1f);
  card.invalidateOutline();
 }

 private View[] content() {
  int count = rows == null ? 0 : rows.getChildCount();
  View[] all = new View[lead.length + count];
  System.arraycopy(lead, 0, all, 0, lead.length);
  for (int i = 0; i < count; i++) all[lead.length + i] = rows.getChildAt(i);
  int n = 0;
  for (View v : all) if (v != null) all[n++] = v;
  return java.util.Arrays.copyOf(all, n);
 }

 private static String pick(String[] names, String name) { return names[index(names, name)]; }

 private static int index(String[] names, String name) {
  for (int i = 0; i < names.length; i++) if (names[i].equals(name)) return i;
  return 0;
 }

 private float dp(float v) { return v * density; }
 private static float clamp(float v, float min, float max) { return Math.max(min, Math.min(max, v)); }
 private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
 private static float ease(float t) { float u = 1f - t; return 1f - u * u * u; }
 private static float easeIn(float t) { return t * t * t; }
}
