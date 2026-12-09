package com.rohitvarma.clipboard;

import android.animation.TimeAnimator;
import android.animation.ValueAnimator;

/** A damped spring stepped once per frame. While a finger drives the value it simply follows; on
 *  release the spring keeps the finger's velocity, so a fling and a slow pull both settle naturally. */
final class Spring {
 interface Listener { void update(float value); }

 private static final float SUBSTEP = 0.004f, MAX_STEP = 0.05f;
 private final TimeAnimator clock = new TimeAnimator();
 private final Listener listener;
 private final float tolerance;
 private float value, velocity, target, stiffness, damping;
 private Runnable settled;

 /** {@code tolerance} is how close to the target counts as settled, in the value's own units. */
 Spring(float value, float tolerance, Listener listener) {
  this.value = value; this.tolerance = tolerance; this.listener = listener;
  clock.setTimeListener((animation, total, delta) -> step(delta / 1000f));
 }

 float value() { return value; }

 /** Places the value directly, as a finger does; any running motion stops. */
 void snap(float to) {
  clock.cancel(); settled = null;
  value = to; velocity = 0f;
  listener.update(to);
 }

 /** Moves toward {@code to} from the current value, starting at {@code startVelocity} units per
  *  second. A damping ratio of 1 settles without overshoot; lower ratios overshoot and settle. */
 void animateTo(float to, float startVelocity, float stiffness, float dampingRatio, Runnable settled) {
  target = to; velocity = startVelocity; this.stiffness = stiffness;
  damping = 2f * dampingRatio * (float) Math.sqrt(stiffness);
  this.settled = settled;
  if (!ValueAnimator.areAnimatorsEnabled()) { finish(); return; }
  if (!clock.isStarted()) clock.start();
 }

 /** Follows a target that keeps moving, carrying the current velocity instead of restarting. */
 void chase(float to, float stiffness, float dampingRatio) {
  target = to; this.stiffness = stiffness;
  damping = 2f * dampingRatio * (float) Math.sqrt(stiffness);
  settled = null;
  if (!ValueAnimator.areAnimatorsEnabled()) { finish(); return; }
  if (!clock.isStarted()) clock.start();
 }

 void cancel() { clock.cancel(); settled = null; }

 private void step(float seconds) {
  // Small fixed substeps keep the integration stable at 60 and 120 Hz alike.
  for (float left = Math.min(seconds, MAX_STEP); left > 0f; left -= SUBSTEP) {
   float h = Math.min(left, SUBSTEP);
   velocity += (stiffness * (target - value) - damping * velocity) * h;
   value += velocity * h;
  }
  if (Math.abs(target - value) < tolerance && Math.abs(velocity) < tolerance * 10f) finish();
  else listener.update(value);
 }

 private void finish() {
  clock.cancel();
  value = target; velocity = 0f;
  listener.update(value);
  Runnable done = settled;
  settled = null;
  if (done != null) done.run();
 }
}
