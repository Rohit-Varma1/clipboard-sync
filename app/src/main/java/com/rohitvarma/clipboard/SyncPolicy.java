package com.rohitvarma.clipboard;

/** Ordering and freshness are independent of the sender's wall clock. */
final class SyncPolicy {
 static final long LIVE_MILLIS = 10_000, LOCAL_GUARD_MILLIS = 1_500;
 static boolean fresh(long createdElapsed, long nowElapsed, int createdBoot, int currentBoot) {
  return createdBoot == currentBoot && createdElapsed > 0 && nowElapsed >= createdElapsed &&
   nowElapsed - createdElapsed <= LIVE_MILLIS;
 }
 /** The session request began before the relay sent its clock anchor, so this overestimates
  * transit age. Delayed socket frames cannot become fresh merely because the phone woke up. */
 static boolean liveFromRelay(long sentAt,long serverAnchor,long sessionStart,long nowElapsed) {
  if(sentAt<=0||serverAnchor<=0||sessionStart<=0||nowElapsed<sessionStart)return false;
  long age=nowElapsed-sessionStart-(sentAt-serverAnchor);
  return age>=0&&age<=LIVE_MILLIS;
 }
 static boolean shouldApply(boolean live, boolean unlocked, long eventClock, String eventOrigin,
   long currentClock, String currentOrigin, long lastLocalElapsed, long nowElapsed) {
  if (!live || !unlocked) return false;
  if (lastLocalElapsed > 0 && nowElapsed >= lastLocalElapsed && nowElapsed - lastLocalElapsed < LOCAL_GUARD_MILLIS) return false;
  return eventClock > currentClock || (eventClock == currentClock && eventOrigin.compareTo(currentOrigin) > 0);
 }
 /** Whether a pin order replaces the one saved: the later clock wins, a tie goes to the larger device id. */
 static boolean newerOrder(long clock, String origin, long oldClock, String oldOrigin) {
  return clock > oldClock || (clock == oldClock && origin.compareTo(oldOrigin) > 0);
 }
 static boolean newerPin(long clock, boolean pinned, String origin, long oldClock, boolean oldPinned, String oldOrigin) {
  return clock > oldClock || (clock == oldClock && (pinned && !oldPinned ||
   pinned == oldPinned && origin.compareTo(oldOrigin) > 0));
 }
}
