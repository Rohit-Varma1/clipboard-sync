package com.rohitvarma.clipboard;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class HelperConnectionTest {
 @Test public void healthyConnectionIsReused() {
  Fixture f = new Fixture();
  f.connection.connect();
  Service service = new Service();
  f.latest().connected(service);
  for (int i = 0; i < 5; i++) f.connection.connect();
  f.advance(60_000);
  assertSame(service, f.connection.service());
  assertEquals(1, f.callbacks.size());
  assertTrue(f.tasks.isEmpty());
 }

 @Test public void helperDeathRecoversWithoutOpeningPanel() {
  Fixture f = new Fixture();
  f.connection.connect();
  f.latest().connected(new Service());
  f.latest().disconnected();
  assertNull(f.connection.service());
  f.advance(250);
  Service replacement = new Service();
  f.latest().connected(replacement);
  assertSame(replacement, f.connection.service());
  assertEquals(HelperConnection.State.READY, f.connection.state());
 }

 @Test public void unansweredBindTimesOutAndRetries() {
  Fixture f = new Fixture();
  f.connection.connect();
  f.advance(10_000);
  assertEquals(HelperConnection.State.RETRYING, f.connection.state());
  assertEquals(1, f.unbinds);
  f.advance(250);
  assertEquals(2, f.callbacks.size());
 }

 @Test public void oldRepliesAndDeathsCannotReplaceNewConnection() {
  Fixture f = new Fixture();
  f.connection.connect();
  HelperConnection.Callback<Service> old = f.latest();
  f.advance(10_250);
  Service replacement = new Service();
  f.latest().connected(replacement);
  old.connected(new Service());
  old.disconnected();
  assertSame(replacement, f.connection.service());
  assertTrue(f.tasks.isEmpty());
 }

 @Test public void stoppingDuringBindCancelsAndIgnoresLateConnection() {
  Fixture f = new Fixture();
  f.connection.connect();
  HelperConnection.Callback<Service> old = f.latest();
  f.connection.stop();
  old.connected(new Service());
  old.disconnected();
  f.advance(60_000);
  assertNull(f.connection.service());
  assertEquals(1, f.unbinds);
  assertEquals(1, f.callbacks.size());
  assertTrue(f.tasks.isEmpty());
 }

 @Test public void shizukuDeathDuringBindCanReconnectWhenItReturns() {
  Fixture f = new Fixture();
  f.connection.connect();
  f.connection.stop();
  f.advance(60_000);
  assertEquals(1, f.callbacks.size());
  f.connection.connect();
  Service replacement = new Service();
  f.latest().connected(replacement);
  assertSame(replacement, f.connection.service());
 }

 @Test public void retriesBackOffAndPollingDoesNotBypassTheDelay() {
  Fixture f = new Fixture();
  f.failBind = true;
  f.connection.connect();
  for (int i = 0; i < 10; i++) {
   long delay = f.tasks.values().iterator().next() - f.now;
   assertTrue(delay >= 250 && delay <= 30_000);
   int attempts = f.callbacks.size();
   f.connection.connect();
   assertEquals(attempts, f.callbacks.size());
   f.advance(delay);
  }
  assertEquals(30_000L, f.tasks.values().iterator().next() - f.now);
  f.failBind = false;
  f.advance(30_000);
  f.latest().connected(new Service());
  assertTrue(f.tasks.isEmpty());
 }

 @Test public void deadCachedBinderIsReplacedWhenDeathCallbackWasMissed() {
  Fixture f = new Fixture();
  f.connection.connect();
  Service service = new Service();
  f.latest().connected(service);
  service.alive = false;
  f.connection.connect();
  assertNull(f.connection.service());
  assertEquals(2, f.callbacks.size());
 }

 @Test public void nullAndDeadBindersAreNeverReady() {
  Fixture f = new Fixture();
  f.connection.connect();
  f.latest().connected(null);
  f.advance(250);
  Service dead = new Service();
  dead.alive = false;
  f.latest().connected(dead);
  assertEquals(HelperConnection.State.RETRYING, f.connection.state());
  assertNull(f.connection.service());
 }

 @Test public void availabilityLostAtBindTimeCancelsAllTimers() {
  Fixture f = new Fixture();
  f.onBind = f.connection::stop;
  f.connection.connect();
  assertEquals(HelperConnection.State.IDLE, f.connection.state());
  assertTrue(f.tasks.isEmpty());
 }

 @Test public void delayedIoFailureCannotDisconnectAReplacement() {
  Fixture f = new Fixture();
  f.connection.connect();
  Service old = new Service();
  f.latest().connected(old);
  f.latest().disconnected();
  f.advance(250);
  Service replacement = new Service();
  f.latest().connected(replacement);
  f.connection.failedService(old);
  assertSame(replacement, f.connection.service());
  f.connection.failedService(replacement);
  assertEquals(HelperConnection.State.RETRYING, f.connection.state());
 }

 @Test public void unbindCallbackCannotReviveAbandonedAttempt() {
  Fixture f = new Fixture();
  f.connection.connect();
  HelperConnection.Callback<Service> old = f.latest();
  f.onUnbind = () -> { old.connected(new Service()); old.disconnected(); };
  f.connection.stop();
  assertNull(f.connection.service());
  assertTrue(f.tasks.isEmpty());
 }

 private static class Service { boolean alive = true; }
 private static class Fixture {
  long now;
  int unbinds;
  boolean failBind;
  Runnable onBind = () -> {};
  Runnable onUnbind = () -> {};
  final Map<Runnable, Long> tasks = new LinkedHashMap<>();
  final List<HelperConnection.Callback<Service>> callbacks = new ArrayList<>();
  final HelperConnection<Service> connection = new HelperConnection<>(
   (task, delay) -> tasks.put(task, now + delay), tasks::remove,
   callback -> {
    callbacks.add(callback);
    onBind.run();
    if (failBind) throw new IllegalStateException("Simulated bind failure");
   }, () -> { unbinds++; onUnbind.run(); }, service -> service.alive, state -> {});
  HelperConnection.Callback<Service> latest() { return callbacks.get(callbacks.size() - 1); }
  void advance(long duration) {
   long end = now + duration;
   while (!tasks.isEmpty()) {
    Map.Entry<Runnable, Long> next = Collections.min(tasks.entrySet(), Map.Entry.comparingByValue());
    if (next.getValue() > end) break;
    now = next.getValue();
    Runnable task = next.getKey();
    tasks.remove(task);
    task.run();
   }
   now = end;
  }
 }
}
