package com.rohitvarma.clipboard;

/** Decides whether a tap on the edge handle is handed on to the app underneath.
 *
 *  <p>A replayed tap is injected by the shell helper at the very spot the handle was tapped. If it
 *  lands on the handle again (seen 2026-12-04: it was injected before the handle's untouchable
 *  window had reached the input system), replaying it once more starts an endless loop of
 *  injected taps (one every 3 to 10 s until the helper was killed). So:
 *  <ul>
 *   <li>Only one replay is in flight at a time; taps on the handle meanwhile are not replayed.</li>
 *   <li>An injected tap at the spot just replayed, shortly after the helper sent it, is the echo
 *       of that replay and is never replayed. A real finger is never taken for an echo.</li>
 *  </ul>
 *  Pure logic with times passed in, so the unit test can drive every order of events. */
final class TapReplayGate {
 /** How long after the helper sent a replay an injected tap at the same spot counts as its echo.
  *  Injection is asynchronous, so the echo arrives within milliseconds; this leaves a wide margin. */
 static final long ECHO_MS = 2_000;
 /** If the helper never reports back (its thread stuck), the handle works again after this. */
 static final long STUCK_MS = 10_000;
 /** Raw coordinates of the injected tap can differ from the original by rounding. */
 static final float SAME_SPOT_PX = 2f;

 private boolean pending;
 private long pendingSince;
 private boolean replayed;
 private float lastX, lastY;
 private long lastSent;

 /** A tap on the handle at raw screen ({@code x}, {@code y}); {@code injected} when it came from
  *  a virtual input device (shell {@code input}, a replay) rather than the touchscreen. Returns
  *  whether to replay it; if so, {@link #landed} must follow once the helper's call returns. */
 synchronized boolean begin(float x, float y, boolean injected, long now) {
  if (pending && now - pendingSince < STUCK_MS) return false;
  if (injected && replayed && now - lastSent < ECHO_MS
   && Math.abs(x - lastX) <= SAME_SPOT_PX && Math.abs(y - lastY) <= SAME_SPOT_PX) return false;
  pending = true;
  pendingSince = now;
  replayed = true;
  lastX = x; lastY = y;
  lastSent = now;
  return true;
 }

 /** The helper's call returned (sent, or failed): the replay's events are out. */
 synchronized void landed(long now) {
  pending = false;
  lastSent = Math.max(lastSent, now);
 }

 /** Whether a replay is still waiting for the helper, so the handle must stay untouchable. */
 synchronized boolean pending(long now) { return pending && now - pendingSince < STUCK_MS; }
}
