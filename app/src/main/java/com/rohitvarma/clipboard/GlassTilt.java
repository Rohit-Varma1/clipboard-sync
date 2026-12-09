package com.rohitvarma.clipboard;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.view.Choreographer;

/** Moves the glass light as the phone tilts, measured from how the phone was held when the panel
 *  opened. Runs only while a panel with drawn glass is open. Small hand tremor is ignored and the
 *  light stops redrawing as soon as it has caught up, so a still phone costs nothing. */
final class GlassTilt implements SensorEventListener, Choreographer.FrameCallback {
 private static final float DEAD_BAND = 0.0045f;  // radians the target must move (~0.26°)
 private static final float APPLY_STEP = 0.0012f; // radians the light must move to redraw
 private static final float SMOOTH_SECONDS = 0.085f;

 private final SensorManager sensors;
 private final Sensor sensor;
 private final boolean raw;
 private boolean listening, framing, primed, haveReference;
 private float gx, gy, gz, refRoll, refPitch;
 private float targetX, targetY, x, y, appliedX, appliedY;
 private long lastFrame;
 /** Told whenever the tilt it applied changed, for anything else that follows tilt (text depth). */
 interface Listener { void tilted(float x, float y); }
 private Listener listener;

 void setListener(Listener value) { listener = value; }

 GlassTilt(Context context) {
  sensors = context.getSystemService(SensorManager.class);
  Sensor gravity = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
  raw = gravity == null;
  sensor = gravity != null ? gravity : sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
 }

 void start() {
  if (listening || sensor == null || Build.VERSION.SDK_INT < 33) return;
  GlassLook look = GlassLook.current();
  if (look == null || look.get(GlassLook.Dial.TILT) <= 0f) return;
  // Remove animations (accessibility) also keeps the light still.
  if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return;
  primed = false; haveReference = false;
  targetX = targetY = x = y = appliedX = appliedY = 0f;
  listening = sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
 }

 void stop() {
  if (listening) sensors.unregisterListener(this);
  listening = false;
  if (framing) Choreographer.getInstance().removeFrameCallback(this);
  framing = false;
 }

 /** Turned on or off from the tuner while the panel is open. */
 void restartIfWanted() {
  GlassLook look = GlassLook.current();
  boolean want = look != null && look.get(GlassLook.Dial.TILT) > 0f;
  if (want && !listening) start();
  else if (!want && listening) {
   stop();
   if (look != null && Build.VERSION.SDK_INT >= 33) { look.setTilt(0f, 0f); GlassOptics.lightChanged(); GlassLook.invalidateAll(); }
   if (listener != null) listener.tilted(0f, 0f);
  }
 }

 @Override public void onSensorChanged(SensorEvent event) {
  float[] v = event.values;
  if (!primed || !raw) { gx = v[0]; gy = v[1]; gz = v[2]; primed = true; }
  else { gx += (v[0] - gx) * 0.18f; gy += (v[1] - gy) * 0.18f; gz += (v[2] - gz) * 0.18f; }
  // Sideways tilt and forward/back tilt, both measured from the pose at opening.
  float roll = (float) Math.atan2(gx, Math.hypot(gy, gz));
  float pitch = (float) Math.atan2(gz, gy);
  if (!haveReference) { refRoll = roll; refPitch = pitch; haveReference = true; return; }
  float nx = roll - refRoll, ny = wrap(pitch - refPitch);
  if (Math.abs(nx - targetX) < DEAD_BAND && Math.abs(ny - targetY) < DEAD_BAND) return;
  targetX = nx; targetY = ny;
  if (!framing) { framing = true; lastFrame = 0; Choreographer.getInstance().postFrameCallback(this); }
 }

 @Override public void doFrame(long frameTimeNanos) {
  framing = false;
  float dt = lastFrame == 0 ? 1f / 60f : Math.min(0.05f, (frameTimeNanos - lastFrame) / 1e9f);
  lastFrame = frameTimeNanos;
  float k = 1f - (float) Math.exp(-dt / SMOOTH_SECONDS);
  x += (targetX - x) * k; y += (targetY - y) * k;
  if (Math.abs(x - appliedX) > APPLY_STEP || Math.abs(y - appliedY) > APPLY_STEP) {
   appliedX = x; appliedY = y;
   GlassLook look = GlassLook.current();
   if (look != null && Build.VERSION.SDK_INT >= 33) { look.setTilt(x, y); GlassOptics.lightChanged(); GlassLook.invalidateAll(); }
   if (listener != null) listener.tilted(x, y);
  }
  if (Math.abs(targetX - x) > APPLY_STEP * 0.5f || Math.abs(targetY - y) > APPLY_STEP * 0.5f) {
   framing = true; Choreographer.getInstance().postFrameCallback(this);
  }
 }

 @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

 private static float wrap(float a) {
  while (a > Math.PI) a -= (float) (2 * Math.PI);
  while (a < -Math.PI) a += (float) (2 * Math.PI);
  return a;
 }
}
