package com.rohitvarma.clipboard;

import android.os.Build;
import android.view.*;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

/** Horizontal swipe on a history card: right toggles the pin, left deletes. Vertical drags stay with
 *  the list, and taps/long-presses still reach the card until a horizontal drag is recognised.
 *  In the edge side sheet a swipe toward the sheet's edge is the natural way to push it shut, so that
 *  direction is handed to the sheet's own drag instead (it used to unpin clips by accident). */
final class SwipeActions implements View.OnTouchListener {
 private final View pinHint, deleteHint;
 private final boolean deletable;
 private final Runnable onPin, onDelete, onDeleteBlocked;
 private final View.OnTouchListener edgeDrag;
 private final int edgeSign;
 private final int slop;
 private float downX, downY, offset;
 private boolean dragging, armed, closing;

 SwipeActions(View card, View pinHint, View deleteHint, boolean deletable,
              Runnable onPin, Runnable onDelete, Runnable onDeleteBlocked) {
  this(card, pinHint, deleteHint, deletable, onPin, onDelete, onDeleteBlocked, null, 0);
 }

 /** @param edgeSign +1 when the sheet closes toward the right edge, -1 toward the left, 0 for none. */
 SwipeActions(View card, View pinHint, View deleteHint, boolean deletable,
              Runnable onPin, Runnable onDelete, Runnable onDeleteBlocked,
              View.OnTouchListener edgeDrag, int edgeSign) {
  this.pinHint = pinHint; this.deleteHint = deleteHint; this.deletable = deletable;
  this.onPin = onPin; this.onDelete = onDelete; this.onDeleteBlocked = onDeleteBlocked;
  this.edgeDrag = edgeSign == 0 ? null : edgeDrag; this.edgeSign = edgeSign;
  slop = ViewConfiguration.get(card.getContext()).getScaledTouchSlop();
 }

 // Taps are never consumed here, so the card's own click and long-click (and their accessibility
 // actions) still run. Swipes are shortcuts: the star button and Preview offer pin and delete.
 @android.annotation.SuppressLint("ClickableViewAccessibility")
 @Override public boolean onTouch(View card, MotionEvent e) {
  switch (e.getActionMasked()) {
   case MotionEvent.ACTION_DOWN:
    downX = e.getRawX(); downY = e.getRawY(); dragging = false; armed = false; closing = false; offset = 0;
    card.animate().cancel();
    // The sheet's drag measures from the finger-down point, so it sees every gesture's start.
    if (edgeDrag != null) edgeDrag.onTouch(card, e);
    return false;
   case MotionEvent.ACTION_MOVE: {
    if (closing) return edgeDrag.onTouch(card, e);
    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
    if (!dragging) {
     if (Math.abs(dx) < slop * 1.5f || Math.abs(dx) < Math.abs(dy) * 1.4f) return false;
     card.getParent().requestDisallowInterceptTouchEvent(true);
     // Withdraw the pending tap/long-press the card already started tracking.
     MotionEvent cancel = MotionEvent.obtain(e);
     cancel.setAction(MotionEvent.ACTION_CANCEL);
     card.onTouchEvent(cancel);
     cancel.recycle();
     if (edgeDrag != null && Math.signum(dx) == edgeSign) { closing = true; return edgeDrag.onTouch(card, e); }
     dragging = true;
    }
    offset = dx;
    card.setTranslationX(dx);
    float threshold = threshold(card);
    float progress = Math.min(1f, Math.abs(dx) / threshold);
    pinHint.setAlpha(dx > 0 ? progress : 0f);
    deleteHint.setAlpha(dx < 0 ? progress : 0f);
    boolean nowArmed = Math.abs(dx) >= threshold;
    if (nowArmed != armed) {
     armed = nowArmed;
     int tick = Build.VERSION.SDK_INT >= 34
      ? (armed ? HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE : HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
      : HapticFeedbackConstants.CLOCK_TICK;
     card.performHapticFeedback(tick);
    }
    return true;
   }
   case MotionEvent.ACTION_UP:
   case MotionEvent.ACTION_CANCEL:
    if (closing) {
     closing = false;
     card.getParent().requestDisallowInterceptTouchEvent(false);
     return edgeDrag.onTouch(card, e);
    }
    if (!dragging) return false;
    dragging = false;
    card.getParent().requestDisallowInterceptTouchEvent(false);
    boolean commit = armed && e.getActionMasked() == MotionEvent.ACTION_UP;
    if (commit && offset < 0 && deletable) {
     card.animate().translationX(-card.getWidth()).alpha(0f).setDuration(200)
      .setInterpolator(new PathInterpolator(0.4f, 0f, 1f, 1f)).withEndAction(onDelete).start();
     return true;
    }
    settle(card);
    if (commit && offset > 0) onPin.run();
    else if (commit) onDeleteBlocked.run();
    return true;
  }
  return false;
 }

 private float threshold(View card) { return Math.max(card.getWidth() * 0.32f, 1f); }

 private void settle(View card) {
  card.animate().translationX(0f).setDuration(320).setInterpolator(new OvershootInterpolator(1.1f)).start();
  pinHint.animate().alpha(0f).setDuration(200).start();
  deleteHint.animate().alpha(0f).setDuration(200).start();
 }
}
