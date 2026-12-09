package com.rohitvarma.clipboard;

import android.graphics.Canvas;
import android.graphics.Point;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/** Long-press on a history card, then: lift the finger for the preview, or move it to drag the clip
 *  out of the panel and drop it into a text box in the app below. Everything before the long-press
 *  goes to the card's swipe actions untouched. */
final class DragOut implements View.OnTouchListener {
 private final View.OnTouchListener swipe;
 private final Runnable preview, drag;
 private final float slop;
 private float x, y, heldX, heldY;
 private boolean touching, held;

 DragOut(View card, View.OnTouchListener swipe, Runnable preview, Runnable drag) {
  this.swipe = swipe; this.preview = preview; this.drag = drag;
  slop = ViewConfiguration.get(card.getContext()).getScaledTouchSlop();
 }

 /** The card's long-click. Without a finger down (an accessibility long-click) it previews at once. */
 boolean longPressed(View card) {
  if (!touching) { preview.run(); return true; }
  held = true; heldX = x; heldY = y;
  // The list must not take the gesture back as a scroll while the clip is held.
  card.getParent().requestDisallowInterceptTouchEvent(true);
  card.animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start();
  return true;
 }

 // Taps are never consumed here; see SwipeActions.onTouch.
 @android.annotation.SuppressLint("ClickableViewAccessibility")
 @Override public boolean onTouch(View card, MotionEvent e) {
  x = e.getRawX(); y = e.getRawY();
  switch (e.getActionMasked()) {
   case MotionEvent.ACTION_DOWN:
    touching = true; held = false;
    break;
   case MotionEvent.ACTION_MOVE:
    if (!held) break;
    if (Math.hypot(x - heldX, y - heldY) > slop) { release(card); drag.run(); }
    return true;
   case MotionEvent.ACTION_UP:
   case MotionEvent.ACTION_CANCEL:
    touching = false;
    if (!held) break;
    release(card);
    if (e.getActionMasked() == MotionEvent.ACTION_UP) preview.run();
    break;
  }
  return swipe.onTouch(card, e);
 }

 private void release(View card) {
  held = false;
  card.getParent().requestDisallowInterceptTouchEvent(false);
  card.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
 }

 /** The card at 60% of its size, held by its middle, so the text box under it stays in view. */
 static View.DragShadowBuilder shadow(View card) {
  final float scale = 0.6f;
  return new View.DragShadowBuilder(card) {
   @Override public void onProvideShadowMetrics(Point size, Point touch) {
    size.set(Math.max(1, Math.round(card.getWidth() * scale)), Math.max(1, Math.round(card.getHeight() * scale)));
    touch.set(size.x / 2, size.y / 2);
   }
   @Override public void onDrawShadow(Canvas canvas) {
    canvas.scale(scale, scale);
    // Only the card itself: a glow drawn around it (the clip on the clipboard) would be cut to
    // the shadow's rectangle and leave lit corners.
    android.graphics.Outline outline = new android.graphics.Outline();
    android.graphics.Rect bounds = new android.graphics.Rect();
    if (card.getOutlineProvider() != null) card.getOutlineProvider().getOutline(card, outline);
    if (outline.getRect(bounds) && !bounds.isEmpty()) {
     android.graphics.Path round = new android.graphics.Path();
     float r = Math.max(0f, outline.getRadius());
     round.addRoundRect(new android.graphics.RectF(bounds), r, r, android.graphics.Path.Direction.CW);
     canvas.clipPath(round);
    }
    card.draw(canvas);
   }
  };
 }
}
