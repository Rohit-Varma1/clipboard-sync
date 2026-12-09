package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.Outline;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.AbsSeekBar;
import android.widget.FrameLayout;

/** The edge sheet's pages (Clipboard, then Calculator), side by side inside one pane of glass, as on
 *  Samsung's edge panels. A swipe away from the edge anywhere on the sheet brings in the next page;
 *  a swipe toward the edge goes back. The pages go round in a loop, so either way always leads to
 *  another page: past the last comes the first, before the first comes the last. Vertical drags stay
 *  with the lists, and touches that start on something that scrolls or slides sideways (a slider, a
 *  scrolling row) are left to it. With one page there is nothing to switch to: a push toward the
 *  edge shuts the whole sheet (handed to {@link Host}), and card swipes keep the other way. */
final class SheetPager extends FrameLayout {
 interface Host {
  /** With one page, a push toward the edge began, moved {@code toward} px, or ended. */
  void pushStarted();
  void pushed(float toward);
  void pushEnded(float inwardVelocity);
  /** Called as a finger lands, so a page that is built on demand is ready before it is seen. */
  void touched();
  /** Where the pages are, 0 on the first, 1 on the second, in between while sliding. */
  void moved(float position);
  void pageChanged(int page);
 }

 private final Host host;
 private final boolean left;
 /** Pages the sheet will hold; a page built on demand may not have been added yet. */
 private final int pages;
 private final int slop;
 private final float density;
 private final Spring spring;
 private float position, startPosition, downX, downY, peak;
 private boolean dragging, pushing, blocked;
 private VelocityTracker velocity;
 private int settledPage;
 /** The finger the pages follow: the first one down. Others (a second thumb typing) never move them. */
 private int activeId = MotionEvent.INVALID_POINTER_ID;
 private float lastRawX, lastRawY;

 SheetPager(Context context, boolean left, float cornerPx, int pages, Host host) {
  super(context);
  this.host = host; this.left = left; this.pages = Math.max(1, pages);
  slop = ViewConfiguration.get(context).getScaledTouchSlop();
  density = context.getResources().getDisplayMetrics().density;
  spring = new Spring(0f, 0.0008f, this::place);
  // Pages slide under the glass's rounded edge rather than past its corners.
  setOutlineProvider(new ViewOutlineProvider() {
   @Override public void getOutline(View v, Outline outline) { outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), cornerPx); }
  });
  setClipToOutline(true);
 }

 int page() { return settledPage; }

 // A tap on bare glass is a click on the pager, for accessibility; it has no action of its own.
 @Override public boolean performClick() { return super.performClick(); }

 /** Starts on a page, without sliding there or reporting a change (the sheet opening on it). */
 void jump(int page) {
  int target = Math.max(0, Math.min(pages - 1, page));
  spring.snap(target);
  settledPage = target;
 }

 /** Moves to a page with the same spring a swipe settles with. */
 void go(int page) {
  int target = Math.max(0, Math.min(pages - 1, page));
  host.touched();
  settle(target, 0f);
 }

 @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
  super.onSizeChanged(w, h, ow, oh);
  place(position);
 }

 /** Page i sits i widths away from the edge, so the next page comes in from the edge side. Past the
  *  last page (position up to {@link #pages}) the first page follows it round, from the edge side;
  *  before the first (position down to -1) the last page comes in from the other side. */
 private void place(float at) {
  position = at;
  int width = getWidth();
  float away = left ? -1f : 1f;
  for (int i = 0; i < getChildCount(); i++) {
   View page = getChildAt(i);
   float offset = i - at;
   if (i == 0 && pages > 1 && at > pages - 1) offset += pages;
   if (i == pages - 1 && pages > 1 && at < 0f) offset -= pages;
   page.setTranslationX(offset * width * away);
   // Pages fully out of sight are skipped when drawing.
   page.setVisibility(Math.abs(offset) < 0.999f ? VISIBLE : INVISIBLE);
  }
  host.moved(at);
 }

 /** How far the finger has moved away from the edge (negative toward it). */
 private float away(MotionEvent e) { float x = rawX(e); return left ? x - downX : downX - x; }

 /** Where the followed finger is on screen; where it was last seen if this event lacks it. */
 private float rawX(MotionEvent e) {
  int i = e.findPointerIndex(activeId);
  if (i >= 0) lastRawX = e.getRawX(i);
  return lastRawX;
 }

 private float rawY(MotionEvent e) {
  int i = e.findPointerIndex(activeId);
  if (i >= 0) lastRawY = e.getRawY(i);
  return lastRawY;
 }

 /** Fast typing rolls from one thumb to the next, so a second finger lands while the first is still
  *  down. Pages only ever follow the first finger: a second finger before any slide means typing,
  *  and the pages stay put for the rest of the touch. When the followed finger lifts mid-slide, the
  *  slide carries on from another finger still down, from where that finger is. */
 private void pointerChanged(MotionEvent e) {
  int action = e.getActionMasked();
  if (action == MotionEvent.ACTION_POINTER_DOWN) { if (!dragging) blocked = true; return; }
  if (action != MotionEvent.ACTION_POINTER_UP || e.getPointerId(e.getActionIndex()) != activeId) return;
  if (!dragging) { blocked = true; return; }
  int next = e.getActionIndex() == 0 ? 1 : 0;
  activeId = e.getPointerId(next);
  startPosition = position;
  peak = 0f;
  downX = e.getRawX(next); downY = e.getRawY(next);
  lastRawX = downX; lastRawY = downY;
 }

 @Override public boolean onInterceptTouchEvent(MotionEvent e) {
  switch (e.getActionMasked()) {
   case MotionEvent.ACTION_DOWN:
    begin(e);
    // A finger landing on a page still sliding catches it.
    if (Math.abs(position - Math.round(position)) > 0.002f) { spring.cancel(); startDrag(e, false); return true; }
    return false;
   case MotionEvent.ACTION_POINTER_DOWN:
   case MotionEvent.ACTION_POINTER_UP:
    pointerChanged(e);
    return dragging;
   case MotionEvent.ACTION_MOVE:
    track(e);
    if (blocked || dragging) return dragging;
    if (wantsDrag(e)) { startDrag(e, true); return true; }
    return false;
   case MotionEvent.ACTION_UP:
   case MotionEvent.ACTION_CANCEL:
    recycle();
    return false;
  }
  return false;
 }

 @Override public boolean onTouchEvent(MotionEvent e) {
  switch (e.getActionMasked()) {
   case MotionEvent.ACTION_DOWN:
    if (!dragging) begin(e);
    return true;
   case MotionEvent.ACTION_POINTER_DOWN:
   case MotionEvent.ACTION_POINTER_UP:
    pointerChanged(e);
    return true;
   case MotionEvent.ACTION_MOVE:
    track(e);
    if (!dragging) {
     if (blocked || !wantsDrag(e)) return true;
     startDrag(e, true);
    }
    follow(e);
    return true;
   case MotionEvent.ACTION_UP:
   case MotionEvent.ACTION_CANCEL:
    track(e);
    boolean tap = !dragging && e.getActionMasked() == MotionEvent.ACTION_UP;
    release(e.getActionMasked() == MotionEvent.ACTION_UP);
    if (tap) performClick();
    return true;
  }
  return false;
 }

 private void begin(MotionEvent e) {
  activeId = e.getPointerId(0);
  downX = lastRawX = e.getRawX(); downY = lastRawY = e.getRawY();
  dragging = false; pushing = false; peak = 0f;
  blocked = slidesSideways(this, e.getRawX(), e.getRawY());
  if (velocity != null) velocity.recycle();
  velocity = VelocityTracker.obtain();
  track(e);
  host.touched();
 }

 private boolean wantsDrag(MotionEvent e) {
  float dx = rawX(e) - downX, dy = rawY(e) - downY;
  if (Math.abs(dx) <= slop || Math.abs(dx) < Math.abs(dy) * 1.2f) return false;
  float away = away(e);
  // One page: only the push toward the edge is the sheet's; a card's own swipe keeps the other way.
  return pages > 1 || away < 0;
 }

 private void startDrag(MotionEvent e, boolean fromSlop) {
  dragging = true;
  spring.cancel();
  startPosition = position;
  float away = away(e);
  pushing = pages == 1 && fromSlop && away < 0 && Math.abs(position) < 0.002f;
  if (pushing) host.pushStarted(); else layers(true);
  if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
  // Measure from where the drag was recognised, so the page doesn't jump by the slop.
  if (fromSlop) downX += left ? (away > 0 ? slop : -slop) : (away > 0 ? -slop : slop);
 }

 private void follow(MotionEvent e) {
  float away = away(e);
  if (pushing) { host.pushed(Math.max(0f, -away)); return; }
  float width = Math.max(1f, getWidth());
  float at = startPosition + away / width;
  float start = start(), end = end();
  // Beyond one full turn either way the glass gives a little, like a rubber band.
  if (at < start) at = start - 0.12f * (1f - (float) Math.exp((at - start) * 4f));
  else if (at > end) at = end + 0.12f * (1f - (float) Math.exp(-(at - end) * 4f));
  if (Math.abs(at - startPosition) > Math.abs(peak)) peak = at - startPosition;
  place(at);
 }

 private void release(boolean lifted) {
  float speed = 0f;
  if (velocity != null) {
   velocity.computeCurrentVelocity(1000);
   float vx = velocity.getXVelocity(activeId);
   speed = left ? vx : -vx; // away from the edge, px/s
  }
  recycle();
  if (!dragging) return;
  dragging = false;
  if (pushing) { pushing = false; host.pushEnded(-speed); return; }
  float width = Math.max(1f, getWidth());
  float moved = position - startPosition;
  int from = Math.round(startPosition);
  int target = from;
  // Settle the way the swipe was heading, however short, unless the finger came well back
  // (40% of the way and about 24 dp) or barely moved; a fast flick always counts.
  boolean retreated = Math.abs(peak) - Math.abs(moved) > 0.4f * Math.abs(peak)
   && (Math.abs(peak) - Math.abs(moved)) * width > 24 * density;
  if (lifted && Math.abs(speed) > 600 * density) target = from + (speed > 0 ? 1 : -1);
  else if (lifted && !retreated && Math.abs(moved) * width > 18 * density) target = from + (moved > 0 ? 1 : -1);
  else target = Math.round(position);
  settle(Math.max((int) start(), Math.min((int) end(), target)), speed / width);
 }

 /** The furthest a swipe can take the pages: the first page again, come round after the last. */
 private float end() { return pages > 1 ? pages : 0f; }
 /** The other way: the last page, come round before the first. */
 private float start() { return pages > 1 ? -1f : 0f; }

 private void settle(int target, float startVelocity) {
  // Keep the finger's speed only when it agrees with where the page is going.
  float v = Math.signum(target - position) == Math.signum(startVelocity) ? Math.min(6f, Math.abs(startVelocity)) * Math.signum(startVelocity) : 0f;
  layers(true);
  spring.animateTo(target, v, 320f, 0.86f, this::rest);
  int page = ((target % pages) + pages) % pages;
  if (page != settledPage) { settledPage = page; host.pageChanged(page); }
 }

 /** At rest: back to normal drawing, and a page come round the loop takes its own number again (it
  *  is already drawn in the same place, so nothing moves). */
 private void rest() {
  layers(false);
  if (pages > 1 && position > pages - 0.5f) spring.snap(position - pages);
  else if (pages > 1 && position < -0.5f) spring.snap(position + pages);
 }

 /** While pages slide, each is drawn once into a layer and moved as a picture, rather than redrawn
  *  card by card every frame. At rest they draw normally again, so live content stays live. */
 private void layers(boolean on) {
  int type = on ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE;
  for (int i = 0; i < getChildCount(); i++) {
   View page = getChildAt(i);
   if (page.getLayerType() != type) page.setLayerType(type, null);
  }
 }

 @Override public void onViewAdded(View child) {
  super.onViewAdded(child);
  if (dragging || Math.abs(position - Math.round(position)) > 0.002f) child.setLayerType(LAYER_TYPE_HARDWARE, null);
  place(position);
 }

 private void recycle() { if (velocity != null) { velocity.recycle(); velocity = null; } }

 /** Speed is measured in screen coordinates: the pages move under the finger. */
 private void track(MotionEvent e) {
  if (velocity == null) return;
  MotionEvent copy = MotionEvent.obtain(e);
  copy.setLocation(e.getRawX(), e.getRawY());
  velocity.addMovement(copy);
  copy.recycle();
 }

 /** Whether the touch landed on a slider or a row that scrolls sideways, which own sideways drags. */
 private static boolean slidesSideways(View view, float x, float y) {
  if (view.getVisibility() != VISIBLE) return false;
  int[] at = new int[2];
  view.getLocationOnScreen(at);
  if (x < at[0] || y < at[1] || x >= at[0] + view.getWidth() * Math.max(0.01f, view.getScaleX()) || y >= at[1] + view.getHeight()) return false;
  if (view instanceof AbsSeekBar) return true;
  if (view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)) return true;
  if (view instanceof ViewGroup) {
   ViewGroup group = (ViewGroup) view;
   for (int i = group.getChildCount() - 1; i >= 0; i--) if (slidesSideways(group.getChildAt(i), x, y)) return true;
  }
  return false;
 }
}
