package com.rohitvarma.clipboard;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The iPhone-style menu for a held clip on the living sheet: the clip lifts toward you, the rest
 *  of the sheet goes soft and dim, and a glass menu springs out beside it. Lifting the finger
 *  without moving opens it; moving still drags the clip out of the panel. */
final class ClipMenu {
 interface Actions {
  void copy(); void preview(); void share(); void pin(); boolean move(int step); void delete();
 }

 private final Context context;
 private final PanelStyle style;
 private final FrameLayout stage;
 private final View sheet, row;
 private final ClipStore.Item item;
 private final Actions actions;
 private final Runnable closed;
 private FrameLayout layer;
 private View lifted, glow, menu, dim;
 private ValueAnimator blur;
 private boolean closing;

 private ClipMenu(Context context, PanelStyle style, FrameLayout stage, View sheet, View row, ClipStore.Item item, Actions actions, Runnable closed) {
  this.context = context; this.style = style; this.stage = stage; this.sheet = sheet; this.row = row; this.item = item;
  this.actions = actions; this.closed = closed;
 }

 /** Opens the menu for {@code row} (a card inside {@code sheet}), drawn on {@code stage} above it. */
 static ClipMenu show(Context context, PanelStyle style, FrameLayout stage, View sheet, View row, ClipStore.Item item, Actions actions, Runnable closed) {
  ClipMenu menu = new ClipMenu(context, style, stage, sheet, row, item, actions, closed);
  menu.open();
  return menu.isOpen() ? menu : null;
 }

 boolean isOpen() { return layer != null && !closing; }

 private void open() {
  if (row.getWidth() <= 0 || row.getHeight() <= 0) return;
  row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
  // At rest first: no press light, and neither DragOut's 3% lift nor the press shrink, so the copy
  // is drawn as the row is and sits exactly over it.
  row.animate().cancel();
  row.setPressed(false);
  row.jumpDrawablesToCurrentState();
  row.setScaleX(1f);
  row.setScaleY(1f);
  layer = new FrameLayout(context);
  layer.setClickable(true);
  layer.setOnClickListener(v -> close(null));
  dim = new View(context);
  dim.setBackgroundColor(0x4D000000);
  dim.setAlpha(0f);
  layer.addView(dim, new FrameLayout.LayoutParams(-1, -1));
  stage.addView(layer, new FrameLayout.LayoutParams(-1, -1));

  // The row's place from its parent's, so the row's own scale never shifts it.
  int[] at = new int[2], base = new int[2];
  ((View) row.getParent()).getLocationInWindow(at);
  stage.getLocationInWindow(base);
  float x = at[0] + row.getLeft() + row.getTranslationX() - base[0], y = at[1] + row.getTop() + row.getTranslationY() - base[1];
  restY = y;
  int w = row.getWidth(), h = row.getHeight();

  lifted = snapshot(w, h);
  float corner = liftCorner;

  menu = buildMenu();
  int menuWidth = style.dp(230);
  menu.measure(View.MeasureSpec.makeMeasureSpec(menuWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
  int menuHeight = menu.getMeasuredHeight();
  int gap = style.dp(10);
  float lift = h * 0.0225f; // how far the copy grows past the row on each side at 1.045
  float top = style.dp(24), bottom = stage.getHeight() - stage.getPaddingBottom() - style.dp(24); // above the keyboard, when it's up
  boolean below = y + h + lift + gap + menuHeight <= bottom, above = y - lift - gap - menuHeight >= top;
  float liftY = y;
  if (!below && !above) {
   below = true;
   if (h + 2 * lift + gap + menuHeight <= bottom - top) {
    // Neither side has room: the clip moves up (as on iPhone) so it and the menu both fit.
    liftY = Math.max(top + lift, Math.min(y, bottom - menuHeight - gap - lift - h));
   } else {
    // Too little room for both: the menu scrolls, on the side with more room.
    below = bottom - (y + h + lift) >= y - lift - top;
    menuHeight = Math.max(style.dp(140), Math.round(below ? bottom - (y + h + lift) - gap : y - lift - gap - top));
    liftY = below ? Math.max(top + lift, Math.min(y, bottom - menuHeight - gap - lift - h))
     : Math.min(Math.max(y, top + menuHeight + gap + lift), bottom - h - lift);
    ScrollView scroll = new ScrollView(context);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
    scroll.addView(menu);
    rounded(scroll, style.dp(16));
    menu = scroll;
   }
  }

  // A soft coloured shadow under the lifted clip, drawn by hand (an elevation shadow smudges
  // through translucent glass). It fades out within its own bounds, never under the clip's own
  // glass, and grows with the clip.
  int reach = style.dp(28), drop = style.dp(8);
  glow = new View(context);
  glow.setBackground(new Glow(corner, PanelPalette.withAlpha(style.palette.accent, 0x59), style.dp(14), drop));
  glow.setLayoutParams(new FrameLayout.LayoutParams(w + 2 * reach, h + 2 * reach));
  glow.setTranslationX(x - reach);
  glow.setTranslationY(y - reach + drop);
  glow.setPivotX(reach + w / 2f);
  glow.setPivotY(reach - drop + h / 2f);
  glow.setAlpha(0f);
  layer.addView(glow);

  lifted.setTranslationX(x);
  lifted.setTranslationY(y);
  lifted.setPivotX(w / 2f);
  lifted.setPivotY(h / 2f);
  layer.addView(lifted, new FrameLayout.LayoutParams(w, h));
  row.setAlpha(0f);

  // The menu lines up with the clip's trailing edge and stays on the sheet's glass.
  int[] glass = new int[2];
  sheet.getLocationInWindow(glass);
  float sheetLeft = glass[0] - base[0] + style.dp(8), sheetRight = glass[0] - base[0] + sheet.getWidth() - style.dp(8);
  float menuX = x + w - menuWidth;
  if (menuX < sheetLeft) menuX = Math.min(x, sheetRight - menuWidth);
  menuX = Math.max(Math.max(style.dp(12), sheetLeft), Math.min(menuX, Math.min(stage.getWidth() - style.dp(12), sheetRight) - menuWidth));
  float menuY = below ? liftY + h + lift + gap : liftY - lift - gap - menuHeight;
  menu.setTranslationX(menuX);
  menu.setTranslationY(menuY);
  menu.setPivotX(menuX + menuWidth / 2f < x + w / 2f ? menuWidth : 0f);
  menu.setPivotY(below ? 0f : menuHeight);
  menu.setScaleX(0.5f); menu.setScaleY(0.5f); menu.setAlpha(0f);
  layer.addView(menu, new FrameLayout.LayoutParams(menuWidth, menuHeight));

  PathInterpolator spring = new PathInterpolator(0.34f, 1.4f, 0.64f, 1f);
  lifted.animate().scaleX(1.045f).scaleY(1.045f).translationY(liftY).setDuration(320).setInterpolator(spring).start();
  glow.animate().alpha(1f).scaleX(1.045f).scaleY(1.045f).translationY(liftY - reach + drop).setDuration(320).setInterpolator(spring).start();
  dim.animate().alpha(1f).setDuration(240).start();
  menu.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(40).setDuration(300).setInterpolator(new PathInterpolator(0.34f, 1.3f, 0.64f, 1f)).start();
  animateBlur(0f, style.dp(12), 240);
 }

 private float restY, liftCorner;

 /** A copy of the row to lift, so it stays sharp while the sheet behind it blurs. It is drawn from
  *  the row's own display lists on the GPU, so rounded thumbnails stay rounded, and clipped to the
  *  row's outline, so the glow of the clip on the clipboard is not cut into corners. A row without
  *  its own glass (a Continuous List or Pinned Workspace row) is lifted on a pane of the sheet's glass. */
 private View snapshot(int w, int h) {
  RenderNode node = new RenderNode("lifted clip");
  node.setPosition(0, 0, w, h);
  RecordingCanvas recording = node.beginRecording(w, h);
  try { row.draw(recording); } finally { node.endRecording(); }
  // Drawing the row by hand marks it clean; it must still redraw itself at rest for when it shows again.
  row.invalidate();
  View copy = new View(context) {
   @Override protected void onDraw(Canvas canvas) { if (canvas.isHardwareAccelerated()) canvas.drawRenderNode(node); }
  };
  copy.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
  // Cards have their own glass; a list row's background is only its tap ripple (a LayerDrawable too).
  boolean glassy = !style.layout.rows();
  if (glassy) {
   Outline shape = new Outline();
   if (row.getOutlineProvider() != null) row.getOutlineProvider().getOutline(row, shape);
   liftCorner = shape.getRadius() > 0f ? shape.getRadius() : style.dp(20);
   if (!shape.isEmpty() && shape.canClip()) {
    copy.setOutlineProvider(new ViewOutlineProvider() {
     @Override public void getOutline(View view, Outline outline) { outline.set(shape); }
    });
    copy.setClipToOutline(true);
   }
   return copy;
  }
  FrameLayout pane = new FrameLayout(context);
  pane.setBackground(new PanelDrawables.Platter(context.getResources().getDisplayMetrics().density, style.dp(18),
   PanelPalette.withAlpha(style.palette.base, 0xE6), style.palette.accent, PanelPalette.opaque(style.palette.lights[1]),
   PanelPalette.opaque(style.palette.lights[0]), false, false));
  rounded(pane, style.dp(18));
  liftCorner = style.dp(18);
  pane.addView(copy, new FrameLayout.LayoutParams(w, h));
  return pane;
 }

 private static void rounded(View view, float corner) {
  view.setOutlineProvider(new ViewOutlineProvider() {
   @Override public void getOutline(View v, Outline outline) { outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), corner); outline.setAlpha(0f); }
  });
  view.setClipToOutline(true);
 }

 private View buildMenu() {
  LinearLayout box = new LinearLayout(context);
  box.setOrientation(LinearLayout.VERTICAL);
  GradientDrawable glass = new GradientDrawable();
  glass.setColor(PanelPalette.withAlpha(style.palette.base, 0xEB));
  glass.setCornerRadius(style.dp(16));
  glass.setStroke(Math.max(1, style.dp(1) / 2), 0x33FFFFFF);
  box.setBackground(glass);
  box.setClipToOutline(true);
  boolean image = "image".equals(item.kind);
  group(box, new Object[][]{
   {image ? "Copy image" : "Copy", R.drawable.ic_copy, (Runnable) actions::copy},
   {"Preview & edit", R.drawable.ic_edit, (Runnable) actions::preview},
   {"Share", R.drawable.ic_share, (Runnable) actions::share}}, false);
  if (item.pinned) group(box, new Object[][]{
   {"Unpin", R.drawable.ic_pin_outline, (Runnable) actions::pin},
   {"Move up", null, (Runnable) () -> actions.move(-1)},
   {"Move down", null, (Runnable) () -> actions.move(1)}}, true);
  else group(box, new Object[][]{{"Pin", R.drawable.ic_pin, (Runnable) actions::pin}}, true);
  group(box, new Object[][]{{"Delete", R.drawable.ic_delete, (Runnable) actions::delete}}, true);
  return box;
 }

 private void group(LinearLayout box, Object[][] rows, boolean gapBefore) {
  if (gapBefore) {
   View gap = new View(context);
   gap.setBackgroundColor(0x33000000);
   box.addView(gap, new LinearLayout.LayoutParams(-1, style.dp(8)));
  }
  for (int i = 0; i < rows.length; i++) {
   if (i > 0) {
    View rule = new View(context);
    rule.setBackgroundColor(0x1AFFFFFF);
    box.addView(rule, new LinearLayout.LayoutParams(-1, Math.max(1, style.dp(1) / 2)));
   }
   String label = (String) rows[i][0];
   Integer icon = (Integer) rows[i][1];
   Runnable action = (Runnable) rows[i][2];
   boolean danger = "Delete".equals(label);
   LinearLayout line = new LinearLayout(context);
   line.setGravity(Gravity.CENTER_VERTICAL);
   line.setPadding(style.dp(16), 0, style.dp(14), 0);
   line.setMinimumHeight(style.dp(44));
   line.setBackground(style.touchLight(0));
   TextView text = style.text(label, 16, danger ? 0xFFFF6B6B : PanelStyle.TEXT, 500);
   line.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
   if (icon != null) {
    ImageView glyph = new ImageView(context);
    glyph.setImageResource(icon);
    glyph.setImageTintList(ColorStateList.valueOf(danger ? 0xFFFF6B6B : style.ink(PanelStyle.TEXT)));
    line.addView(glyph, new LinearLayout.LayoutParams(style.dp(18), style.dp(18)));
   } else {
    TextView arrow = style.text("Move up".equals(label) ? "↑" : "↓", 16, PanelStyle.MUTED, 500);
    line.addView(arrow);
   }
   line.setContentDescription(label);
   line.setOnClickListener(v -> { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); close(action); });
   box.addView(line, new LinearLayout.LayoutParams(-1, -2));
  }
 }

 /** Removes the menu at once (the panel is going away): no animation, the sheet sharp again. */
 void dismissNow() {
  if (layer == null) return;
  closing = true;
  if (blur != null) blur.cancel();
  sheet.setRenderEffect(null);
  row.setAlpha(1f);
  stage.removeView(layer);
  layer = null;
 }

 /** Closes the menu, then runs {@code then} (null: just close) once the clip is back in its row, as
  *  on iPhone. It runs even if the panel goes away meanwhile, since the menu's own animation does. */
 void close(Runnable then) {
  if (layer == null || closing) return;
  closing = true;
  FrameLayout gone = layer;
  PathInterpolator settle = new PathInterpolator(0.3f, 0f, 0f, 1f);
  menu.animate().cancel();
  menu.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setStartDelay(0).setDuration(150).start();
  glow.animate().alpha(0f).scaleX(1f).scaleY(1f).translationY(glow.getTranslationY() - lifted.getTranslationY() + restY)
   .setDuration(200).setInterpolator(settle).start();
  dim.animate().alpha(0f).setDuration(200).start();
  lifted.animate().scaleX(1f).scaleY(1f).translationY(restY).setDuration(200).setInterpolator(settle).withEndAction(() -> {
   row.setAlpha(1f);
   stage.removeView(gone);
   if (layer == gone) layer = null;
   // The action first, then the list catches up on anything held while the menu was open (a pin or
   // delete rebuilds it anyway, gliding from the list as shown).
   if (then != null) then.run();
   closed.run();
  }).start();
  animateBlur(currentBlur, 0f, 200);
 }

 private float currentBlur;

 private void animateBlur(float from, float to, long ms) {
  if (blur != null) blur.cancel();
  blur = ValueAnimator.ofFloat(from, to).setDuration(ms);
  blur.addUpdateListener(a -> {
   currentBlur = (float) a.getAnimatedValue();
   sheet.setRenderEffect(currentBlur < 0.5f ? null : RenderEffect.createBlurEffect(currentBlur, currentBlur, Shader.TileMode.CLAMP));
  });
  blur.start();
 }

 /** A rounded rectangle blurred into a soft shadow that ends inside its own bounds. It sits
  *  {@code drop} below the clip and leaves the clip's own shape out, so translucent glass over it
  *  keeps its colour. */
 private static final class Glow extends Drawable {
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF(), cut = new RectF();
  private final Path hole = new Path();
  private final float inset, corner, drop;

  Glow(float corner, int color, float blur, float drop) {
   this.corner = corner; this.drop = drop; inset = blur * 2f;
   paint.setColor(color);
   paint.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
  }

  @Override protected void onBoundsChange(android.graphics.Rect bounds) {
   rect.set(bounds);
   rect.inset(inset, inset);
   cut.set(rect);
   cut.offset(0f, -drop);
   hole.reset();
   hole.addRoundRect(cut, corner, corner, Path.Direction.CW);
  }

  @Override public void draw(Canvas canvas) {
   int saved = canvas.save();
   canvas.clipOutPath(hole);
   canvas.drawRoundRect(rect, corner, corner, paint);
   canvas.restoreToCount(saved);
  }
  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
 }
}
