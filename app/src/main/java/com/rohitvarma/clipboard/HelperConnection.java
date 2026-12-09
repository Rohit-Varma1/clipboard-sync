package com.rohitvarma.clipboard;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** One main-thread-owned helper connection. Mirrors GestureControl's connection lifecycle. */
final class HelperConnection<T> {
 enum State { IDLE, CONNECTING, READY, RETRYING }
 interface Callback<T> {
  void connected(T service);
  void disconnected();
 }

 private static final long BIND_TIMEOUT_MS = 10_000;
 private static final long INITIAL_RETRY_MS = 250;
 private static final long MAX_RETRY_MS = 30_000;
 private final BiConsumer<Runnable, Long> schedule;
 private final Consumer<Runnable> cancel;
 private final Consumer<Callback<T>> bind;
 private final Runnable unbind;
 private final Predicate<T> isAlive;
 private final Consumer<State> onStateChanged;
 private boolean active;
 private Callback<T> attempt;
 private T service;
 private State state = State.IDLE;
 private long retryDelay = INITIAL_RETRY_MS;
 private final Runnable retry = this::startAttempt;
 private final Runnable timeout = () -> failed(attempt);

 HelperConnection(BiConsumer<Runnable, Long> schedule, Consumer<Runnable> cancel,
   Consumer<Callback<T>> bind, Runnable unbind, Predicate<T> isAlive,
   Consumer<State> onStateChanged) {
  this.schedule = schedule;
  this.cancel = cancel;
  this.bind = bind;
  this.unbind = unbind;
  this.isAlive = isAlive;
  this.onStateChanged = onStateChanged;
 }

 T service() { return service; }
 State state() { return state; }

 void connect() {
  active = true;
  if (alive(service)) return;
  // Periodic health checks must not bypass retry backoff.
  if (state == State.CONNECTING || state == State.RETRYING) return;
  startAttempt();
 }

 void stop() {
  active = false;
  cancel.accept(retry);
  detach();
  retryDelay = INITIAL_RETRY_MS;
  updateState(State.IDLE);
 }

 /** An asynchronous operation on an old helper must not disconnect its replacement. */
 void failedService(T expected) {
  if (expected != null && service == expected) failed(attempt);
 }

 private void startAttempt() {
  if (!active) return;
  cancel.accept(retry);
  detach();
  Callback<T> candidate = new Callback<>() {
   @Override public void connected(T value) {
    if (!active || attempt != this || state != State.CONNECTING) return;
    if (!alive(value)) { failed(this); return; }
    cancel.accept(timeout);
    service = value;
    retryDelay = INITIAL_RETRY_MS;
    updateState(State.READY);
   }
   @Override public void disconnected() { failed(this); }
  };
  attempt = candidate;
  updateState(State.CONNECTING);
  schedule.accept(timeout, BIND_TIMEOUT_MS);
  try { bind.accept(candidate); }
  catch (RuntimeException e) { failed(candidate); }
 }

 private boolean alive(T value) {
  try { return value != null && isAlive.test(value); }
  catch (RuntimeException e) { return false; }
 }

 private void failed(Callback<T> candidate) {
  if (!active || candidate == null || attempt != candidate) return;
  detach();
  updateState(State.RETRYING);
  schedule.accept(retry, retryDelay);
  retryDelay = Math.min(retryDelay * 2, MAX_RETRY_MS);
 }

 private void detach() {
  cancel.accept(timeout);
  boolean wasBound = attempt != null;
  // Invalidate first, since unbinding can deliver callbacks synchronously or later.
  attempt = null;
  service = null;
  if (wasBound) {
   try { unbind.run(); } catch (RuntimeException ignored) {}
  }
 }

 private void updateState(State value) {
  if (state == value) return;
  state = value;
  onStateChanged.accept(value);
 }
}
