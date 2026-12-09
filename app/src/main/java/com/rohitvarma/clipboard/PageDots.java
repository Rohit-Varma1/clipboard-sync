package com.rohitvarma.clipboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Two dots at the foot of the edge sheet, one per page. The lit one stretches into a short bar of
 *  the accent and slides across with the pages; a tap goes to the other page. */
final class PageDots extends View {
 private static final int PAGES = 2;
 private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
 private final int lit, dim;
 private final float density;
 private final RectF shape = new RectF();
 private float position;

 PageDots(Context context, int lit, int dim, Runnable tapped) {
  super(context);
  this.lit = lit | 0xFF000000; this.dim = dim;
  density = context.getResources().getDisplayMetrics().density;
  setOnClickListener(v -> tapped.run());
  setContentDescription("Switch between Clipboard and Calculator");
 }

 void setPosition(float at) {
  // -1 to PAGES: the pages go round in a loop either way.
  float clamped = Math.max(-1f, Math.min(PAGES, at));
  if (clamped == position) return;
  position = clamped;
  boolean onClipboard = ((Math.round(position) % PAGES) + PAGES) % PAGES == 0;
  setContentDescription(onClipboard ?"Clipboard page · tap for Calculator" : "Calculator page · tap for Clipboard");
  invalidate();
 }

 @Override protected void onDraw(Canvas canvas) {
  float dot = 6f * density, bar = 18f * density, gap = 8f * density;
  float cy = getHeight() / 2f;
  // Each slot is as wide as the bar it may become; the lit one fills with how close the pages are to it.
  float total = PAGES * bar + (PAGES - 1) * gap;
  float x = (getWidth() - total) / 2f;
  for (int i = 0; i < PAGES; i++) {
   float near = 0f;
   for (int turn = -1; turn <= 1; turn++) near = Math.max(near, 1f - Math.abs(position - i - turn * PAGES));
   float w = dot + (bar - dot) * near;
   float cx = x + bar / 2f;
   shape.set(cx - w / 2f, cy - dot / 2f, cx + w / 2f, cy + dot / 2f);
   paint.setColor(blend(dim, lit, near));
   canvas.drawRoundRect(shape, dot / 2f, dot / 2f, paint);
   x += bar + gap;
  }
 }

 private static int blend(int a, int b, float t) {
  int aa = a >>> 24, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
  int ba = b >>> 24, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
  return Math.round(aa + (ba - aa) * t) << 24 | Math.round(ar + (br - ar) * t) << 16
   | Math.round(ag + (bg - ag) * t) << 8 | Math.round(ab + (bb - ab) * t);
 }
}
