package com.rohitvarma.clipboard;

import org.junit.Test;
import static org.junit.Assert.*;

public class SyncPolicyTest {
 @Test public void backlogNeverReplacesClipboard() { assertFalse(SyncPolicy.shouldApply(false,true,100,"b",1,"a",0,10000)); }
 @Test public void lockAndRecentLocalCopyGuardWrites() {
  assertFalse(SyncPolicy.shouldApply(true,false,2,"b",1,"a",0,10000));
  assertFalse(SyncPolicy.shouldApply(true,true,2,"b",1,"a",9900,10000));
  assertTrue(SyncPolicy.shouldApply(true,true,2,"b",1,"a",8000,10000));
 }
 @Test public void olderAndConcurrentCopiesHaveStableOrdering() {
  assertFalse(SyncPolicy.shouldApply(true,true,1,"z",2,"a",0,10000));
  assertTrue(SyncPolicy.shouldApply(true,true,2,"b",2,"a",0,10000));
  assertFalse(SyncPolicy.shouldApply(true,true,2,"a",2,"b",0,10000));
 }
 @Test public void freshNeedsSameBootAndBoundedMonotonicAge() {
  assertTrue(SyncPolicy.fresh(1000,11000,3,3));
  assertFalse(SyncPolicy.fresh(1000,11001,3,3));
  assertFalse(SyncPolicy.fresh(1000,2000,2,3));
  assertFalse(SyncPolicy.fresh(2000,1000,3,3));
 }
 @Test public void laterPinOrderWinsAndTiesSettleTheSameEverywhere() {
  assertTrue(SyncPolicy.newerOrder(3,"a",2,"z"));
  assertFalse(SyncPolicy.newerOrder(2,"z",3,"a"));
  assertTrue(SyncPolicy.newerOrder(2,"b",2,"a"));
  assertFalse(SyncPolicy.newerOrder(2,"a",2,"b"));
  assertFalse("its own echo changes nothing",SyncPolicy.newerOrder(2,"a",2,"a"));
 }
 @Test public void sameOrderComparesOnlyThePinsBothKnow() {
  java.util.List<String> mine=java.util.List.of("b","a","c");
  assertTrue(SyncEngine.sameOrder(mine,java.util.List.of("x","b","a","y","c")));
  assertFalse(SyncEngine.sameOrder(mine,java.util.List.of("a","b","c")));
  assertFalse("a pin the group's order lacks is a difference",SyncEngine.sameOrder(mine,java.util.List.of("b","a")));
  assertTrue(SyncEngine.sameOrder(java.util.List.of(),java.util.List.of("a")));
 }
 @Test public void concurrentPinWinsAndLaterUnpinWins() {
  assertTrue(SyncPolicy.newerPin(2,true,"a",2,false,"z"));
  assertFalse(SyncPolicy.newerPin(2,false,"z",2,true,"a"));
  assertTrue(SyncPolicy.newerPin(3,false,"a",2,true,"z"));
  assertFalse(SyncPolicy.newerPin(1,true,"z",2,false,"a"));
 }
 @Test public void delayedSocketFramesStayOldAfterWake() {
  assertTrue(SyncPolicy.liveFromRelay(1_005_000,1_000_000,1000,6500));
  assertFalse(SyncPolicy.liveFromRelay(1_005_000,1_000_000,1000,26000));
  assertFalse(SyncPolicy.liveFromRelay(0,1_000_000,1000,6500));
  assertFalse(SyncPolicy.liveFromRelay(2_000_000,1_000_000,1000,6500));
 }
}
