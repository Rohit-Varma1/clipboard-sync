package com.rohitvarma.clipboard;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.Random;
import static org.junit.Assert.*;

/** The edge handle's runaway tap loop (2026-12-04): an agent's shell tap on the handle was
 *  replayed by the helper, the replayed tap landed on the handle again and was replayed again,
 *  every 3 to 10 s, until the helper was killed. The helper's delay varies, so every order of
 *  events is driven here. */
public class TapReplayGateTest {
 private static final float X = 1060f, Y = 300f;

 @Test public void echoOfSlowReplayIsNotReplayedAgain() {
  TapReplayGate gate = new TapReplayGate();
  assertTrue("the agent's own tap is handed on once", gate.begin(X, Y, true, 0));
  // The helper's call took 3 s (queued behind a capture) and the echo hit the handle again.
  gate.landed(3_000);
  assertFalse("the replay's echo is never replayed", gate.begin(X, Y, true, 3_010));
  assertFalse(gate.begin(X + 0.5f, Y - 1f, true, 3_400));
 }

 @Test public void tapsWhileReplayInFlightAreNotReplayed() {
  TapReplayGate gate = new TapReplayGate();
  assertTrue(gate.begin(X, Y, false, 0));
  assertTrue(gate.pending(500));
  assertFalse(gate.begin(X, Y, true, 800));
  assertFalse("even a finger elsewhere waits for the replay in flight", gate.begin(X, 700f, false, 900));
  gate.landed(1_000);
  assertFalse(gate.pending(1_000));
 }

 @Test public void realFingerAtTheSameSpotIsStillReplayed() {
  TapReplayGate gate = new TapReplayGate();
  assertTrue(gate.begin(X, Y, false, 0));
  gate.landed(30);
  // A quick second tap on the same button under the handle (a double tap) still goes through.
  assertTrue(gate.begin(X, Y, false, 300));
 }

 @Test public void injectedTapElsewhereOrLaterIsReplayed() {
  TapReplayGate gate = new TapReplayGate();
  assertTrue(gate.begin(X, Y, true, 0));
  gate.landed(30);
  assertTrue("another spot is a new tap", gate.begin(X, Y + 80f, true, 500));
  gate.landed(530);
  assertTrue("the same spot after the echo window is a new tap",
   gate.begin(X, Y + 80f, true, 530 + TapReplayGate.ECHO_MS + 1));
 }

 @Test public void stuckHelperFreesTheHandleButItsLateEchoStaysBlocked() {
  TapReplayGate gate = new TapReplayGate();
  assertTrue(gate.begin(X, Y, true, 0));
  assertTrue(gate.pending(TapReplayGate.STUCK_MS - 1));
  assertFalse("the handle works again after the watchdog", gate.pending(TapReplayGate.STUCK_MS));
  assertTrue(gate.begin(X, 900f, false, TapReplayGate.STUCK_MS + 5));
  // The stuck call finally sends its tap: its echo must not start a loop.
  gate.landed(TapReplayGate.STUCK_MS + 20);
  gate.landed(TapReplayGate.STUCK_MS + 4_000);
  assertFalse(gate.begin(X, 900f, true, TapReplayGate.STUCK_MS + 4_010));
 }

 /** The incident replayed for a minute: every replayed tap comes back to the handle as an
  *  injected tap after the helper's delay (0 to 9 s, as in the logs). One tap gives one replay. */
 @Test public void oneTapGivesExactlyOneReplayOverAMinute() {
  Random random = new Random(42);
  for (int run = 0; run < 200; run++) {
   TapReplayGate gate = new TapReplayGate();
   ArrayDeque<long[]> echoes = new ArrayDeque<>();
   int replays = 0;
   if (gate.begin(X, Y, true, 0)) {
    replays++;
    long sent = random.nextInt(9_000);
    gate.landed(sent);
    echoes.add(new long[]{sent + random.nextInt(40)});
   }
   while (!echoes.isEmpty()) {
    long at = echoes.poll()[0];
    if (at > 60_000) break;
    if (gate.begin(X, Y, true, at)) {
     replays++;
     long sent = at + random.nextInt(9_000);
     gate.landed(sent);
     echoes.add(new long[]{sent + random.nextInt(40)});
    }
   }
   assertEquals("run " + run, 1, replays);
  }
 }
}
