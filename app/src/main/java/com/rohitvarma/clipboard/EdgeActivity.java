package com.rohitvarma.clipboard;

import android.app.Activity;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.widget.*;

/** This phone's edge handle. Every change applies live to the real handle on the screen edge, whose
 *  touch area is tinted while this screen is open so its reach is visible. */
public final class EdgeActivity extends Activity {
 private static final int TEXT = 0xFFF3F1F8, MUTED = 0xFFAAA3B7, ACCENT = 0xFFAD9AFF;
 private OverlayService.PanelBinder panel;
 private boolean bound, resumed;
 private TextView status, trust, trustButton;
 private final Runnable trustChanged = this::showStatus;
 private SharedPreferences.OnSharedPreferenceChangeListener motionChosen, lookChosen;
 private final ServiceConnection connection = new ServiceConnection() {
  public void onServiceConnected(ComponentName name, IBinder binder) {
   panel = (OverlayService.PanelBinder) binder;
   if (resumed) panel.previewEdge(true);
   showStatus();
  }
  public void onServiceDisconnected(ComponentName name) { panel = null; showStatus(); }
 };

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  EdgeSettings current = EdgeSettings.load(this);
  SharedPreferences prefs = EdgeSettings.prefs(this);
  LinearLayout root = new LinearLayout(this);
  root.setOrientation(LinearLayout.VERTICAL);
  root.setPadding(dp(22), dp(24), dp(22), dp(24));
  TextView back = label("‹ Clipboard", 14, ACCENT);
  back.setPadding(0, 0, 0, dp(20));
  back.setOnClickListener(v -> finish());
  root.addView(back);
  root.addView(label("Edge handle", 27, TEXT));
  TextView subtitle = label("A slim handle on the edge of the screen. Swipe in from it and your clipboard slides out over any app.", 15, MUTED);
  subtitle.setPadding(0, dp(8), 0, 0);
  root.addView(subtitle);

  LinearLayout main = card(root);
  Switch enabled = toggle("Show the edge handle", current.enabled);
  enabled.setOnCheckedChangeListener((v, on) -> { prefs.edit().putBoolean("enabled", on).apply(); showStatus(); });
  main.addView(enabled);
  status = label("", 13, MUTED);
  status.setPadding(0, dp(10), 0, 0);
  main.addView(status);
  trust = label("", 13, MUTED);
  trust.setPadding(0, dp(10), 0, 0);
  main.addView(trust);
  trustButton = label("Open Accessibility settings", 14, ACCENT);
  trustButton.setPadding(0, dp(10), 0, dp(4));
  trustButton.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
  main.addView(trustButton);

  Runnable playOpening = () -> { if (panel != null) panel.previewSide(); };
  LinearLayout opening = motionPicker(root, "Opening", java.util.Arrays.copyOf(SideMotion.STYLES, SideMotion.count()),
   SideMotion.LABELS, SideMotion.HINTS, current.motion, "motion", playOpening);
  // The dials follow the chosen opening: its own first, then the ones every opening shares.
  LinearLayout dials = new LinearLayout(this);
  dials.setOrientation(LinearLayout.VERTICAL);
  opening.addView(dials);
  fillDials(dials, prefs, playOpening);
  prefs.registerOnSharedPreferenceChangeListener(motionChosen = (p, key) -> {
   if ("motion".equals(key)) fillDials(dials, prefs, playOpening);
  });
  Runnable playClosing = () -> { if (panel != null) panel.previewClosing(); };
  LinearLayout closing = motionPicker(root, "Closing", java.util.Arrays.copyOf(SideMotion.CLOSINGS, SideMotion.closingCount()),
   SideMotion.CLOSING_LABELS, SideMotion.CLOSING_HINTS, current.closing, "closing", playClosing);
  LinearLayout closingDials = new LinearLayout(this);
  closingDials.setOrientation(LinearLayout.VERTICAL);
  closingDials.setPadding(0, dp(14), 0, 0);
  closing.addView(closingDials);
  slider(closingDials, "Closing speed", "%", EdgeSettings.MIN_SPEED, EdgeSettings.MAX_SPEED, current.closeSpeed,
   value -> prefs.edit().putInt("close_speed", value).apply(), playClosing);
  closingDials.addView(hint("How quickly the sheet leaves. Reverse starts at the opening's own pace, Speed included."));

  LinearLayout pages = card(root);
  Switch calculator = toggle("Calculator page", CalcPanel.enabled(this));
  pages.addView(calculator);
  pages.addView(hint("Swipe the sheet away from the edge for a calculator; swipe back for your clips. Tap an answer to paste it into the app below. " +
   "With it on, a sideways swipe on a clip in the edge sheet turns the page too, so in Current layout a clip is deleted from its menu instead of by swiping."));
  LinearLayout calcLooks = new LinearLayout(this);
  calcLooks.setOrientation(LinearLayout.VERTICAL);
  choice(calcLooks, "Look", CalcPanel.LOOKS, CalcPanel.LOOK_LABELS, CalcPanel.look(this),
   value -> prefs.edit().putString("calc_look", value).apply());
  TextView lookHint = hint("");
  calcLooks.addView(lookHint);
  choice(calcLooks, "Opens on", CalcPanel.OPENS, CalcPanel.OPEN_LABELS, CalcPanel.opensOnLast(this) ? "last" : "clipboard",
   value -> prefs.edit().putString("calc_opens", value).apply());
  calcLooks.addView(hint("Last used opens the sheet on whichever page you left it on."));
  Runnable describe = () -> {
   String look = CalcPanel.look(this);
   for (int i = 0; i < CalcPanel.LOOKS.length; i++) if (CalcPanel.LOOKS[i].equals(look)) lookHint.setText(CalcPanel.LOOK_HINTS[i]);
  };
  describe.run();
  prefs.registerOnSharedPreferenceChangeListener(lookChosen = (p, key) -> { if ("calc_look".equals(key)) describe.run(); });
  calcLooks.setVisibility(CalcPanel.enabled(this) ? View.VISIBLE : View.GONE);
  pages.addView(calcLooks);
  calculator.setOnCheckedChangeListener((v, on) -> {
   prefs.edit().putBoolean("calc_panel", on).apply();
   calcLooks.setVisibility(on ? View.VISIBLE : View.GONE);
  });

  LinearLayout placement = card(root);
  placement.addView(label("Edge", 16, TEXT));
  RadioGroup sides = new RadioGroup(this);
  sides.setOrientation(RadioGroup.HORIZONTAL);
  RadioButton left = radio("Left"), right = radio("Right");
  sides.addView(left);
  sides.addView(right, new RadioGroup.LayoutParams(-2, -2));
  ((LinearLayout.LayoutParams) right.getLayoutParams()).leftMargin = dp(24);
  sides.check(current.left ? left.getId() : right.getId());
  sides.setOnCheckedChangeListener((g, id) -> prefs.edit().putBoolean("left", id == left.getId()).apply());
  placement.addView(sides);
  placement.addView(hint("Long-press the handle, then drag it up or down to move it."));

  LinearLayout look = card(root);
  colours(look, prefs, current);
  slider(look, "Length", " dp", EdgeSettings.MIN_LENGTH, EdgeSettings.MAX_LENGTH, current.lengthDp,
   value -> prefs.edit().putInt("length", value).apply());
  slider(look, "Width", " dp", EdgeSettings.MIN_WIDTH, EdgeSettings.MAX_WIDTH, current.widthDp,
   value -> prefs.edit().putInt("width", value).apply());
  slider(look, "Transparency", "%", 0, 100, current.transparency,
   value -> prefs.edit().putInt("transparency", value).apply());
  look.addView(hint("At 100% the handle is invisible but still works. It lights up under your finger."));

  LinearLayout behaviour = card(root);
  Switch fullscreen = toggle("Hide in fullscreen apps", current.hideInFullscreen);
  fullscreen.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean("hide_fullscreen", on).apply());
  behaviour.addView(fullscreen);
  behaviour.addView(hint("Videos, games and other apps that hide the status bar."));

  TextView note = label("Taps on the handle reach the app underneath. These settings stay on this phone.", 13, MUTED);
  note.setPadding(0, dp(16), 0, 0);
  root.addView(note);

  ScrollView scroll = new ScrollView(this);
  scroll.addView(root);
  ScreenLayout.show(this, scroll);
  // Only the running panel service can draw the handle; this screen never starts capture itself.
  bound = bindService(new Intent(this, OverlayService.class), connection, 0);
  HandleAccessibility.listen(trustChanged);
  showStatus();
 }

 @Override protected void onResume() {
  super.onResume();
  resumed = true;
  showStatus();
  if (panel != null) panel.previewEdge(true);
 }

 @Override protected void onPause() {
  resumed = false;
  if (panel != null) panel.previewEdge(false);
  super.onPause();
 }

 @Override protected void onDestroy() {
  HandleAccessibility.unlisten(trustChanged);
  if (motionChosen != null) EdgeSettings.prefs(this).unregisterOnSharedPreferenceChangeListener(motionChosen);
  if (lookChosen != null) EdgeSettings.prefs(this).unregisterOnSharedPreferenceChangeListener(lookChosen);
  if (bound) unbindService(connection);
  super.onDestroy();
 }

 /** A list of motions; choosing one saves it and plays it on the real sheet, and Play again repeats. */
 private LinearLayout motionPicker(LinearLayout root, String title, String[] values, String[] labels, String[] hints,
                           String current, String key, Runnable play) {
  Runnable preview = () -> {
   if (panel != null) play.run();
   else Toast.makeText(this, "Start the panel from setup to preview", Toast.LENGTH_SHORT).show();
  };
  LinearLayout box = card(root);
  LinearLayout heading = new LinearLayout(this);
  heading.setGravity(Gravity.CENTER_VERTICAL);
  heading.addView(label(title, 16, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
  TextView again = label("Play again", 14, ACCENT);
  again.setPadding(dp(12), dp(8), 0, dp(8));
  again.setOnClickListener(v -> preview.run());
  heading.addView(again);
  box.addView(heading);
  RadioGroup group = new RadioGroup(this);
  RadioButton[] choices = new RadioButton[values.length];
  for (int i = 0; i < choices.length; i++) {
   choices[i] = radio(labels[i] + "\n" + hints[i]);
   choices[i].setPadding(dp(4), dp(10), 0, dp(10));
   group.addView(choices[i]);
   if (values[i].equals(current)) group.check(choices[i].getId());
  }
  group.setOnCheckedChangeListener((g, id) -> {
   for (int i = 0; i < choices.length; i++) if (choices[i].getId() == id) {
    EdgeSettings.prefs(this).edit().putString(key, values[i]).apply();
    // Let the choice settle on screen, then play it on the real sheet.
    g.postDelayed(preview, 180);
   }
  });
  box.addView(group);
  return box;
 }

 /** Three ready-made feels, then the dials they set. Letting go of a dial plays it on the real sheet. */
 private void fillDials(LinearLayout box, SharedPreferences prefs, Runnable play) {
  box.removeAllViews();
  EdgeSettings now = EdgeSettings.load(this);
  boolean drawn = SideMotion.drawn(now.motion), jelly = "jelly".equals(now.motion);
  LinearLayout feel = new LinearLayout(this);
  feel.setGravity(Gravity.CENTER_VERTICAL);
  feel.setPadding(0, dp(14), 0, 0);
  feel.addView(label("Feel", 16, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
  String[] names = {"Calm", "Lively", "Wild"};
  // Speed, bounce, the opening's own strength, colour split, glint.
  int[][] feels = {{85, 25, 35, 0, 0}, {100, 50, 60, 30, 45}, {115, 80, 100, 80, 90}};
  for (int i = 0; i < names.length; i++) {
   int[] values = feels[i];
   TextView preset = label(names[i], 14, ACCENT);
   preset.setPadding(dp(18), dp(8), 0, dp(8));
   preset.setOnClickListener(v -> {
    SharedPreferences.Editor edit = prefs.edit().putInt("open_speed", values[0]).putInt("open_bounce", values[1])
     .putInt("open_split", values[3]).putInt("open_glint", values[4]);
    if (drawn) edit.putInt(EdgeSettings.strengthKey(now.motion), values[2]);
    if (jelly) edit.putInt("jelly_wobble", values[2]);
    edit.apply();
    box.post(() -> { fillDials(box, prefs, play); play.run(); });
   });
   feel.addView(preset);
  }
  box.addView(feel);
  if (jelly) {
   slider(box, "Wobble", "%", 0, 100, now.wobble, value -> prefs.edit().putInt("jelly_wobble", value).apply(), play);
   box.addView(hint("How far the gel stretches and how long it wobbles. 0 is a plain slide."));
  }
  if (drawn) {
   slider(box, "Strength", "%", 0, 100, now.strength(now.motion),
    value -> prefs.edit().putInt(EdgeSettings.strengthKey(now.motion), value).apply(), play);
   box.addView(hint("How far this opening bends the glass. 0 is its plainest."));
  }
  slider(box, "Speed", "%", EdgeSettings.MIN_SPEED, EdgeSettings.MAX_SPEED, now.speed,
   value -> prefs.edit().putInt("open_speed", value).apply(), play);
  slider(box, "Bounce", "%", 0, 100, now.bounce, value -> prefs.edit().putInt("open_bounce", value).apply(), play);
  box.addView(hint("Speed is how quickly the sheet settles once you let go. Bounce runs from none, through the opening's own at 50%, to springy."));
  if (android.os.Build.VERSION.SDK_INT < 33) return;
  slider(box, "Colour split", "%", 0, 100, now.split, value -> prefs.edit().putInt("open_split", value).apply(), play);
  slider(box, "Glint", "%", 0, 100, now.glint, value -> prefs.edit().putInt("open_glint", value).apply(), play);
  box.addView(hint("Colour split pulls the glass apart into red and blue while it moves. Glint sends a band of light across it as it arrives. Both work with every opening; 0 is off."));
 }

 private void showStatus() {
  if (status == null) return;
  if (!EdgeSettings.load(this).enabled) status.setText("Off on this phone.");
  else if (panel == null) status.setText("The handle appears while the panel is running · start it from setup.");
  else status.setText("On · its touch area is tinted while this screen is open.");
  if (trust == null) return;
  boolean show = EdgeSettings.load(this).enabled && !HandleAccessibility.on();
  trust.setVisibility(show ? View.VISIBLE : View.GONE);
  trustButton.setVisibility(show ? View.VISIBLE : View.GONE);
  trust.setText("While Clipboard's accessibility service is off, Chrome won't let sites ask for permissions (\"This site can't ask for your permission\"). " +
   "Turn on \"Clipboard edge handle\" in Accessibility; it only draws the handle and reads nothing on screen.");
 }

 private LinearLayout card(LinearLayout root) {
  LinearLayout box = new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setPadding(dp(16), dp(16), dp(16), dp(16));
  GradientDrawable background = new GradientDrawable();
  background.setColor(0xFF211B2C);
  background.setCornerRadius(dp(20));
  box.setBackground(background);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
  lp.topMargin = dp(18);
  root.addView(box, lp);
  return box;
 }

 private interface IntSetter { void set(int value); }

 private void slider(LinearLayout box, String name, String unit, int min, int max, int value, IntSetter setter) {
  slider(box, name, unit, min, max, value, setter, null);
 }

 /** {@code released} runs when the finger lets go of the slider. */
 private void slider(LinearLayout box, String name, String unit, int min, int max, int value, IntSetter setter, Runnable released) {
  LinearLayout row = new LinearLayout(this);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(0, box.getChildCount() == 0 ? 0 : dp(14), 0, 0);
  row.addView(label(name, 16, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
  TextView shown = label(value + unit, 14, ACCENT);
  row.addView(shown);
  box.addView(row);
  SeekBar seek = new SeekBar(this);
  seek.setMin(min);
  seek.setMax(max);
  seek.setProgress(value);
  seek.setContentDescription(name);
  seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
  seek.setThumbTintList(ColorStateList.valueOf(ACCENT));
  seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
    shown.setText(progress + unit);
    if (fromUser) setter.set(progress);
   }
   public void onStartTrackingTouch(SeekBar bar) {}
   public void onStopTrackingTouch(SeekBar bar) { if (released != null) released.run(); }
  });
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
  lp.topMargin = dp(6);
  box.addView(seek, lp);
 }

 /** One swatch per colour, applied live to the real handle; Custom opens a hue strip. */
 private void colours(LinearLayout box, SharedPreferences prefs, EdgeSettings current) {
  LinearLayout title = new LinearLayout(this);
  title.setGravity(Gravity.CENTER_VERTICAL);
  title.addView(label("Colour", 16, TEXT), new LinearLayout.LayoutParams(0, -2, 1));
  TextView shown = label("", 14, ACCENT);
  title.addView(shown);
  box.addView(title);

  HorizontalScrollView scroll = new HorizontalScrollView(this);
  scroll.setHorizontalScrollBarEnabled(false);
  LinearLayout row = new LinearLayout(this);
  row.setPadding(0, dp(10), 0, dp(4));
  scroll.addView(row);
  box.addView(scroll);

  SeekBar hue = new SeekBar(this);
  hue.setMax(359);
  hue.setProgress(current.hue);
  hue.setContentDescription("Custom colour hue");
  int[] rainbow = new int[7];
  for (int i = 0; i < rainbow.length; i++) rainbow[i] = Color.HSVToColor(new float[]{i * 60f % 360f, 0.62f, 1f});
  GradientDrawable track = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, rainbow);
  track.setCornerRadius(dp(4));
  hue.setProgressDrawable(track);
  hue.setMinHeight(dp(8));
  hue.setMaxHeight(dp(8));
  hue.setThumbTintList(ColorStateList.valueOf(EdgeSettings.colorFor("custom", current.hue)));
  LinearLayout.LayoutParams hueLp = new LinearLayout.LayoutParams(-1, -2);
  hueLp.topMargin = dp(8);
  box.addView(hue, hueLp);
  LinearLayout matching = matchOptions(prefs, current);
  box.addView(matching);
  // A chosen colour can be a solid line or the same glass rod Match app uses, in that colour.
  String[] look = {prefs.getString("look", "solid")};
  Runnable[] relook = {null};
  View fixedLook = choice(box, "Look", new String[]{"solid", "glass"}, new String[]{"Solid", "Glass"}, look[0], value -> {
   look[0] = value;
   prefs.edit().putString("look", value).apply();
   relook[0].run();
  });
  Switch shimmer = toggle("Light follows tilt", current.shimmer);
  shimmer.setTextSize(15);
  shimmer.setPadding(0, dp(6), 0, 0);
  shimmer.setOnCheckedChangeListener((v, on) -> prefs.edit().putBoolean("tint_shimmer", on).apply());
  box.addView(shimmer);
  TextView matchHint = hint(android.os.Build.VERSION.SDK_INT < 34 ? "Match app needs Android 14 or later; until then the handle stays white."
   : "The handle takes on the colour of the app you're in. Icon reads it from the app's icon, like Quick apps' glow "
    + "(WhatsApp green, YouTube red). Accent picks the most eye-catching colour on screen, such as WhatsApp's green "
    + "buttons. Beside follows the screen right next to the handle. Without a colour (black and white icons, Home, "
    + "grey screens) it follows the screen's main colour. Glass is a rod tinted by the app, with a highlight that "
    + "slides as you tilt the phone; Blend is the app's colour, solid. Shizuku samples a tiny copy of the screen "
    + "about once a second while the handle is showing; nothing is saved or sent.");
  box.addView(matchHint);
  TextView glassHint = hint("Glass is a clear rod in this colour, with a highlight that slides as you tilt the phone.");
  box.addView(glassHint);

  String[] chosen = {current.colorName};
  View[] swatches = new View[EdgeSettings.COLORS.length];
  Runnable show = () -> {
   for (int i = 0; i < swatches.length; i++) {
    boolean selected = EdgeSettings.COLORS[i].equals(chosen[0]);
    swatches[i].setBackground(swatch(EdgeSettings.COLORS[i], selected));
    swatches[i].setSelected(selected);
    if (selected) shown.setText(EdgeSettings.COLOR_LABELS[i]);
   }
   hue.setVisibility("custom".equals(chosen[0]) ? View.VISIBLE : View.GONE);
   boolean adaptive = "adaptive".equals(chosen[0]), fixedGlass = !adaptive && "glass".equals(look[0]);
   matching.setVisibility(adaptive ? View.VISIBLE : View.GONE);
   matchHint.setVisibility(adaptive ? View.VISIBLE : View.GONE);
   fixedLook.setVisibility(adaptive ? View.GONE : View.VISIBLE);
   shimmer.setVisibility(adaptive || fixedGlass ? View.VISIBLE : View.GONE);
   glassHint.setVisibility(fixedGlass ? View.VISIBLE : View.GONE);
  };
  relook[0] = show;
  for (int i = 0; i < swatches.length; i++) {
   String name = EdgeSettings.COLORS[i];
   View swatch = new View(this);
   swatch.setContentDescription(EdgeSettings.COLOR_LABELS[i] + " handle");
   swatch.setOnClickListener(v -> {
    chosen[0] = name;
    prefs.edit().putString("color", name).apply();
    show.run();
   });
   LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(38), dp(38));
   lp.rightMargin = dp(8);
   row.addView(swatch, lp);
   swatches[i] = swatch;
  }
  hue.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
   public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
    if (!fromUser) return;
    hue.setThumbTintList(ColorStateList.valueOf(EdgeSettings.colorFor("custom", progress)));
    prefs.edit().putInt("hue", progress).apply();
   }
   public void onStartTrackingTouch(SeekBar bar) {}
   public void onStopTrackingTouch(SeekBar bar) {}
  });
  show.run();
 }

 /** Match app's choices: which part of the screen to follow, and how the handle wears its colour. */
 private LinearLayout matchOptions(SharedPreferences prefs, EdgeSettings current) {
  LinearLayout box = new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setPadding(0, dp(4), 0, 0);
  choice(box, "Follow", new String[]{"icon", "accent", "beside"}, new String[]{"Icon", "Accent", "Beside"},
   current.follow, value -> prefs.edit().putString("tint_area", value).apply());
  choice(box, "Look", new String[]{"glass", "blend"}, new String[]{"Glass", "Blend"},
   current.blend ? "blend" : "glass", value -> prefs.edit().putString("tint_tone", value).apply());
  return box;
 }

 private interface StringSetter { void set(String value); }

 private View choice(LinearLayout box, String title, String[] values, String[] labels, String current, StringSetter setter) {
  LinearLayout row = new LinearLayout(this);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(0, dp(10), 0, 0);
  row.addView(label(title, 15, TEXT), new LinearLayout.LayoutParams(dp(84), -2));
  RadioGroup group = new RadioGroup(this);
  group.setOrientation(RadioGroup.HORIZONTAL);
  for (int i = 0; i < values.length; i++) {
   RadioButton option = radio(labels[i]);
   String value = values[i];
   group.addView(option, new RadioGroup.LayoutParams(-2, -2));
   if (i > 0) ((LinearLayout.LayoutParams) option.getLayoutParams()).leftMargin = dp(12);
   if (value.equals(current)) group.check(option.getId());
   option.setOnCheckedChangeListener((v, on) -> { if (on) setter.set(value); });
  }
  row.addView(group);
  box.addView(row);
  return row;
 }

 /** A colour dot; the chosen one sits inside a lavender ring. Custom shows the whole hue wheel. */
 private Drawable swatch(String name, boolean selected) {
  GradientDrawable fill;
  if ("aurora".equals(name)) {
   fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFB9ADFF, 0xFFFFA3D8});
  } else if ("adaptive".equals(name)) {
   // Dark to light: it takes whichever colour the app on screen has.
   fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF15131C, 0xFF6B6578, 0xFFEDEAF3});
  } else if ("custom".equals(name)) {
   int[] wheel = new int[7];
   for (int i = 0; i < wheel.length; i++) wheel[i] = Color.HSVToColor(new float[]{i * 60f % 360f, 0.62f, 1f});
   fill = new GradientDrawable();
   fill.setGradientType(GradientDrawable.SWEEP_GRADIENT);
   fill.setColors(wheel);
  } else {
   fill = new GradientDrawable();
   fill.setColor(EdgeSettings.colorFor(name, 0));
  }
  fill.setShape(GradientDrawable.OVAL);
  fill.setStroke(Math.max(1, dp(1)), 0x33FFFFFF);
  GradientDrawable ring = new GradientDrawable();
  ring.setShape(GradientDrawable.OVAL);
  ring.setStroke(dp(2), selected ? ACCENT : 0x00000000);
  LayerDrawable layers = new LayerDrawable(new Drawable[]{ring, fill});
  int inset = dp(selected ? 5 : 3);
  layers.setLayerInset(1, inset, inset, inset, inset);
  return layers;
 }

 private Switch toggle(String text, boolean checked) {
  Switch view = new Switch(this);
  view.setText(text);
  view.setTextColor(TEXT);
  view.setTextSize(16);
  view.setChecked(checked);
  return view;
 }

 private RadioButton radio(String text) {
  RadioButton view = new RadioButton(this);
  view.setId(View.generateViewId());
  view.setText(text);
  view.setTextColor(TEXT);
  view.setTextSize(15);
  view.setButtonTintList(ColorStateList.valueOf(ACCENT));
  return view;
 }

 private TextView hint(String text) {
  TextView view = label(text, 13, MUTED);
  view.setPadding(0, dp(10), 0, 0);
  return view;
 }

 private TextView label(String text, int size, int color) {
  TextView view = new TextView(this);
  view.setText(text);
  view.setTextSize(size);
  view.setTextColor(color);
  return view;
 }

 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
