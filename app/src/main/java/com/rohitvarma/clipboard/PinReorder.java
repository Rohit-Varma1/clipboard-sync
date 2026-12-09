package com.rohitvarma.clipboard;

import android.os.Build;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.List;

/** Dragging a pinned card by its grip moves it among the pins. The pinned rows are the list's first
 *  children and carry their clip as the tag; the others slide aside to show where it will land, and
 *  the list scrolls when the finger nears its top or bottom. Only the drop is saved. */
final class PinReorder implements View.OnTouchListener {
 interface Listener {
  /** {@code shown}: the pins' clip ids as drawn, top first. */
  void started(List<Long> shown);
  /** {@code to} is the drop's place among the pins; equal to {@code from} when nothing moved. */
  void dropped(long id, int from, int to);
 }

 /** Where a pin dropped at {@code to} among the pins {@code shown} belongs among the pins there are {@code now} (some may
  * have come, gone or moved during the drag): right below the pin it was dropped under, or on top. */
 static int place(List<Long> shown, long id, int to, List<Long> now) {
  List<Long> dropped = new ArrayList<>(shown), others = new ArrayList<>(now);
  dropped.remove(id); others.remove(id);
  for (int i = Math.min(to, dropped.size()) - 1; i >= 0; i--) {
   int above = others.indexOf(dropped.get(i));
   if (above >= 0) return above + 1;
  }
  return 0;
 }

 private final ScrollView scroll;
 private final LinearLayout list;
 private final View row;
 private final long id;
 private final Listener listener;
 private final float edge, maxSpeed, slop;
 private final List<View> rows = new ArrayList<>();
 private float startY, lastY, gap;
 private int startScroll, from, target;
 private boolean dragging;

 PinReorder(ScrollView scroll, LinearLayout list, View row, long id, Listener listener) {
  this.scroll = scroll; this.list = list; this.row = row; this.id = id; this.listener = listener;
  float density = row.getResources().getDisplayMetrics().density;
  edge = 56 * density; maxSpeed = 14 * density;
  slop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop();
 }

 @android.annotation.SuppressLint("ClickableViewAccessibility") // Move up/down are accessibility actions on the card.
 @Override public boolean onTouch(View grip, MotionEvent e) {
  switch (e.getActionMasked()) {
   case MotionEvent.ACTION_DOWN: return start(grip, e);
   case MotionEvent.ACTION_MOVE:
    if (!dragging) return false;
    lastY = e.getRawY();
    follow();
    return true;
   case MotionEvent.ACTION_UP:
    if (!dragging) return false;
    drop(true);
    return true;
   case MotionEvent.ACTION_CANCEL:
    if(!dragging)return false;
    drop(false);
    return true;
  }
  return false;
 }

 private boolean start(View grip, MotionEvent e) {
  rows.clear();
  for (int i = 0; i < list.getChildCount(); i++) {
   View child = list.getChildAt(i);
   if (child.getTag() instanceof ClipStore.Item && ((ClipStore.Item) child.getTag()).pinned) rows.add(child);
  }
  from = target = rows.indexOf(row);
  if (from < 0 || rows.size() < 2) return false;
  dragging = true;
  grip.getParent().requestDisallowInterceptTouchEvent(true);
  startY = lastY = e.getRawY();
  startScroll = scroll.getScrollY();
  // A neighbour moves aside by one card plus the gap above it.
  gap = row.getHeight() + ((ViewGroup.MarginLayoutParams) row.getLayoutParams()).topMargin;
  for (View v : rows) v.animate().cancel();
  row.animate().scaleX(1.02f).scaleY(1.02f).translationZ(8 * row.getResources().getDisplayMetrics().density)
   .setDuration(150).start();
  row.performHapticFeedback(Build.VERSION.SDK_INT >= 34 ? HapticFeedbackConstants.DRAG_START : HapticFeedbackConstants.LONG_PRESS);
  List<Long> shown = new ArrayList<>();
  for (View v : rows) shown.add(((ClipStore.Item) v.getTag()).id);
  listener.started(shown);
  Choreographer.getInstance().postFrameCallback(autoScroll);
  return true;
 }

 private final Choreographer.FrameCallback autoScroll = new Choreographer.FrameCallback() {
  @Override public void doFrame(long frameTimeNanos) {
   if (!dragging || !row.isAttachedToWindow()) return;
   int[] at = new int[2];
   scroll.getLocationOnScreen(at);
   // Only a finger heading toward an edge scrolls, so a grip that starts near one stays put.
   float above = lastY - at[1], below = at[1] + scroll.getHeight() - lastY, moved = lastY - startY;
   float speed = above < edge && moved < -slop ? -maxSpeed * (1 - Math.max(0, above) / edge)
    : below < edge && moved > slop ? maxSpeed * (1 - Math.max(0, below) / edge) : 0;
   // Scrolling stops once the first or last pin is in full view; there is nowhere further to go.
   int top = list.getTop() + rows.get(0).getTop() - Math.round(edge / 2) - scroll.getScrollY();
   int bottom = list.getTop() + rows.get(rows.size() - 1).getBottom() + Math.round(edge / 2)
    - scroll.getHeight() - scroll.getScrollY();
   int step = speed > 0 ? Math.min(Math.round(speed), Math.max(0, bottom)) : Math.max(Math.round(speed), Math.min(0, top));
   if (step != 0) { scroll.scrollBy(0, step); follow(); }
   Choreographer.getInstance().postFrameCallback(this);
  }
 };

 private void follow() {
  View first = rows.get(0), last = rows.get(rows.size() - 1);
  float dy = lastY - startY + scroll.getScrollY() - startScroll;
  dy = Math.max(first.getTop() - row.getTop(), Math.min(last.getBottom() - row.getBottom(), dy));
  row.setTranslationY(dy);
  // A neighbour gives way once the card's leading edge passes its middle. Edges rather than the
  // card's centre, so a tall card can still reach a short one's place at either end.
  float top = row.getTop() + dy, bottom = top + row.getHeight();
  int next = from;
  for (int i = 0; i < rows.size(); i++) {
   View v = rows.get(i);
   float middle = v.getTop() + v.getHeight() / 2f;
   if (i < from && top < middle) next = Math.min(next, i);
   if (i > from && bottom > middle) next = Math.max(next, i);
  }
  if (next == target) return;
  target = next;
  row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
  for (int i = 0; i < rows.size(); i++) {
   if (i == from) continue;
   float shift = from < i && i <= target ? -gap : target <= i && i < from ? gap : 0;
   rows.get(i).animate().translationY(shift).setDuration(180)
    .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f)).start();
  }
 }

 private void drop(boolean commit) {
  dragging = false;
  if(!commit)target=from;
  if(row.getParent()!=null)row.getParent().requestDisallowInterceptTouchEvent(false);
  float rest = target > from ? rows.get(target).getBottom() - row.getBottom()
   : target < from ? rows.get(target).getTop() - row.getTop() : 0;
  int moved = target;
  row.animate().translationY(rest).scaleX(1f).scaleY(1f).translationZ(0f).setDuration(180)
   .setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f))
   // A row taken off screen (the panel closed) no longer has a place worth saving.
   .withEndAction(() -> listener.dropped(id, from, row.isAttachedToWindow() ? moved : from)).start();
  if (moved != from) row.performHapticFeedback(HapticFeedbackConstants.GESTURE_END);
 }
}
