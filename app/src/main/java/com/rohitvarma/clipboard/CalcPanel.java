package com.rohitvarma.clipboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The edge sheet's calculator page, worn in the panel's own glass. Two layouts:
 *  Keys, a big answer over large round glass keys; and Tape, a printing calculator's roll of past
 *  sums over a slim flat keypad. Tapping an answer pastes it into the app below (or copies it), the
 *  same as tapping a clip. What was typed and the tape stay between openings. */
final class CalcPanel {
 static final String[] LOOKS = {"keys", "tape"};
 static final String[] LOOK_LABELS = {"Keys", "Tape"};
 static final String[] LOOK_HINTS = {
  "A big answer over large round glass keys.",
  "A running roll of your sums over a slim, flat keypad. Tap any line on the roll to paste its answer."};

 interface Host {
  /** Pastes (or copies) an answer, as a tapped clip would, and closes the sheet. */
  void useAnswer(String answer);
  /** The header shared with the clipboard page, with this page's title and line under it. */
  View header(String title, String subtitle);
  /** Recent text clips, newest first. */
  List<String> recentTexts();
 }

 private static final String[][] KEYS = {
  {"AC", "()", "%", "÷"},
  {"7", "8", "9", "×"},
  {"4", "5", "6", "−"},
  {"1", "2", "3", "+"},
  {"0", ".", "⌫", "="}};
 private enum Kind { DIGIT, FUNCTION, OPERATOR, EQUALS }
 private static final int TAPE_LIMIT = 40;

 private final Context context;
 private final PanelStyle style;
 private final Host host;
 private final SharedPreferences prefs;
 private final boolean tape;
 private final Calc.Entry entry;
 private final List<String[]> rolls = new ArrayList<>();
 private TextView expression, answer;
 private LinearLayout roll;
 private ScrollView rollScroll;
 private String failure;
 final View view;

 static String look(Context context) {
  String look = EdgeSettings.prefs(context).getString("calc_look", LOOKS[0]);
  return java.util.Arrays.asList(LOOKS).contains(look) ? look : LOOKS[0];
 }

 static boolean enabled(Context context) { return EdgeSettings.prefs(context).getBoolean("calc_panel", true); }

 /** "Opens on": the clipboard every time (the default), or the page the sheet was left on. */
 static final String[] OPENS = {"clipboard", "last"};
 static final String[] OPEN_LABELS = {"Clipboard", "Last used"};
 static boolean opensOnLast(Context context) { return "last".equals(EdgeSettings.prefs(context).getString("calc_opens", "clipboard")); }
 static int lastPage(Context context) { return EdgeSettings.prefs(context).getInt("last_page", 0); }
 static void rememberPage(Context context, int page) {
  if (lastPage(context) != page) EdgeSettings.prefs(context).edit().putInt("last_page", page).apply();
 }

 CalcPanel(Context context, PanelStyle style, String look, Host host) {
  this.context = context; this.style = style; this.host = host;
  tape = "tape".equals(look);
  prefs = context.getSharedPreferences("calc", Context.MODE_PRIVATE);
  entry = new Calc.Entry(prefs.getString("expr", ""), prefs.getBoolean("fresh", false));
  String saved = prefs.getString("tape", "");
  for (String line : saved.split("\n")) {
   int split = line.indexOf('\u001F');
   if (split > 0) rolls.add(new String[]{line.substring(0, split), line.substring(split + 1)});
  }
  view = tape ? buildTape() : buildKeys();
  show();
 }

 // ----- Layouts -----

 private View buildKeys() {
  LinearLayout page = column();
  page.addView(host.header("Calculator", "Tap the answer to paste it"));
  View numbers = clipNumbers();
  if (numbers != null) page.addView(numbers);

  LinearLayout display = new LinearLayout(context);
  display.setOrientation(LinearLayout.VERTICAL);
  display.setGravity(Gravity.BOTTOM);
  display.setPadding(dp(8), 0, dp(8), dp(10));
  expression = autoText(15, 26, style.ink(PanelStyle.MUTED), 400, 2);
  display.addView(expression, new LinearLayout.LayoutParams(-1, dp(50)));
  answer = autoText(26, 56, style.ink(PanelStyle.TEXT), 600, 1);
  answer.setOnClickListener(v -> useShown());
  answer.setBackground(style.ripple(null, 18));
  LinearLayout.LayoutParams answerLp = new LinearLayout.LayoutParams(-1, dp(68));
  answerLp.topMargin = dp(2);
  display.addView(answer, answerLp);
  page.addView(display, new LinearLayout.LayoutParams(-1, 0, 1));

  // The keys give way so the sum and its answer always keep their two lines.
  KeyGrid grid = new KeyGrid(context, dp(10), dp(76), false, 0, dp(130));
  for (String[] row : KEYS) for (String key : row) grid.addView(bubble(key));
  page.addView(grid, new LinearLayout.LayoutParams(-1, -2));
  return page;
 }

 private View buildTape() {
  LinearLayout page = column();
  page.addView(host.header("Calculator", "Tap an answer to paste it"));

  rollScroll = new ScrollView(context);
  rollScroll.setVerticalScrollBarEnabled(false);
  rollScroll.setFillViewport(true);
  rollScroll.setVerticalFadingEdgeEnabled(true);
  rollScroll.setFadingEdgeLength(dp(36));
  rollScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
  LinearLayout paper = new LinearLayout(context);
  paper.setOrientation(LinearLayout.VERTICAL);
  paper.setGravity(Gravity.BOTTOM);
  roll = new LinearLayout(context);
  roll.setOrientation(LinearLayout.VERTICAL);
  paper.addView(roll, new LinearLayout.LayoutParams(-1, -2));
  // The line being typed sits at the foot of the roll, like the next line of paper.
  LinearLayout current = new LinearLayout(context);
  current.setOrientation(LinearLayout.VERTICAL);
  current.setPadding(dp(14), dp(10), dp(14), dp(10));
  current.setBackground(style.ripple(style.rounded(PanelPalette.withAlpha(style.accent(), 0x1F), 16, PanelPalette.withAlpha(style.accent(), 0x40), 0.75f), 16));
  expression = autoText(16, 24, style.ink(PanelStyle.TEXT), 500, 2);
  current.addView(expression, new LinearLayout.LayoutParams(-1, dp(52)));
  answer = autoText(20, 40, style.accent(), 600, 1);
  current.addView(answer, new LinearLayout.LayoutParams(-1, dp(46)));
  current.setOnClickListener(v -> useShown());
  LinearLayout.LayoutParams currentLp = new LinearLayout.LayoutParams(-1, -2);
  currentLp.topMargin = dp(6);
  paper.addView(current, currentLp);
  rollScroll.addView(paper);
  page.addView(rollScroll, new LinearLayout.LayoutParams(-1, 0, 1));

  View numbers = clipNumbers();
  if (numbers != null) page.addView(numbers);
  KeyGrid grid = new KeyGrid(context, 0, dp(54), true, PanelPalette.withAlpha(style.ink(PanelStyle.TEXT), 0x26), dp(150));
  for (String[] row : KEYS) for (String key : row) grid.addView(flatKey(key));
  LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(-1, -2);
  gridLp.topMargin = dp(10);
  page.addView(grid, gridLp);
  fillRoll();
  return page;
 }

 private LinearLayout column() {
  LinearLayout page = new LinearLayout(context);
  page.setOrientation(LinearLayout.VERTICAL);
  return page;
 }

 /** Up to three numbers from recent clips, each typed in with a tap. */
 private View clipNumbers() {
  List<String> found = new ArrayList<>();
  for (String clip : host.recentTexts()) {
   String n = Calc.numberIn(clip);
   if (n != null && !found.contains(n)) found.add(n);
   if (found.size() == 3) break;
  }
  if (found.isEmpty()) return null;
  LinearLayout row = new LinearLayout(context);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(dp(2), 0, 0, dp(6));
  TextView label = style.text("From clips", 12, PanelStyle.MUTED, 500);
  row.addView(label);
  for (String n : found) {
   TextView chip = style.chip(Calc.group(n), false, () -> { entry.insert(n); failure = null; show(); });
   chip.setContentDescription("Type " + n + " from your clips");
   chip.setSingleLine(true);
   chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
   LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
   lp.leftMargin = dp(8);
   row.addView(chip, lp);
  }
  // Keep the row's width for three chips, so one or two don't stretch across the sheet.
  for (int i = found.size(); i < 3; i++) row.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1));
  return row;
 }

 private TextView autoText(int minSp, int maxSp, int color, int weight, int lines) {
  TextView t = style.text("", maxSp, color, weight);
  t.setGravity(Gravity.END | Gravity.BOTTOM);
  t.setMaxLines(lines);
  t.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
  return t;
 }

 // ----- Keys -----

 private static Kind kind(String key) {
  if ("=".equals(key)) return Kind.EQUALS;
  if ("÷×−+".contains(key)) return Kind.OPERATOR;
  if ("AC".equals(key) || "()".equals(key) || "%".equals(key)) return Kind.FUNCTION;
  return Kind.DIGIT;
 }

 /** Keys: a round glass key. */
 private View bubble(String key) {
  Kind kind = kind(key);
  TextView t = keyText(key, kind, kind == Kind.DIGIT || kind == Kind.EQUALS ? 28 : 24);
  int accent = style.accent();
  Drawable face;
  if (style.living) {
   PanelPalette p = style.palette;
   face = kind == Kind.EQUALS ? gradient(p.capsuleStart, p.capsuleEnd)
    : kind == Kind.OPERATOR ? style.rounded(PanelPalette.withAlpha(accent, 0x38), 999, PanelPalette.withAlpha(accent, 0x66), 0.75f)
    : kind == Kind.FUNCTION ? style.rounded(0x14FFFFFF, 999, 0x1AFFFFFF, 0.75f)
    : style.rounded(0x26FFFFFF, 999, 0x2EFFFFFF, 0.75f);
   if (kind != Kind.EQUALS) face = new android.graphics.drawable.LayerDrawable(new Drawable[]{face, style.touchLight(999)});
  } else if (style.optics) {
   face = style.drawn(kind == Kind.EQUALS ? GlassSurface.Role.SELECTED : kind == Kind.DIGIT ? GlassSurface.Role.BUTTON : GlassSurface.Role.CONTROL, 38);
  } else if (style.smoked) {
   face = style.crystal(kind == Kind.EQUALS ? CrystalSurface.Kind.SILVER : CrystalSurface.Kind.CONTROL, 38, true, false);
   if (kind == Kind.EQUALS && !style.liquid) t.setTextColor(0xFF121722);
  } else {
   face = kind == Kind.EQUALS ? gradient(style.theme.buttonStart, style.theme.buttonEnd)
    : style.rounded(kind == Kind.OPERATOR ? style.tint(0x2E) : PanelStyle.CONTROL, 999, 0, 0);
  }
  t.setBackground(style.ripple(face, 38));
  quickPress(t);
  return t;
 }

 /** Keys sink fast and come straight back, so quick typing never waits on a bounce. (Cards use the
  *  slower, springier {@link PanelStyle#pressable}.) */
 private static void quickPress(View view) {
  android.animation.StateListAnimator states = new android.animation.StateListAnimator();
  states.addState(new int[]{android.R.attr.state_pressed}, android.animation.ObjectAnimator.ofPropertyValuesHolder(view,
   android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f)).setDuration(45));
  android.animation.ObjectAnimator release = android.animation.ObjectAnimator.ofPropertyValuesHolder(view,
   android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f)).setDuration(170);
  release.setInterpolator(new android.view.animation.DecelerateInterpolator());
  states.addState(new int[]{}, release);
  view.setStateListAnimator(states);
 }

 /** Tape: a flat key between hairlines; only = is filled. */
 private View flatKey(String key) {
  Kind kind = kind(key);
  TextView t = keyText(key, kind, kind == Kind.DIGIT ? 22 : 20);
  Drawable face = null;
  if (kind == Kind.EQUALS) {
   GradientDrawable fill = style.living ? gradient(style.palette.capsuleStart, style.palette.capsuleEnd)
    : gradient(style.tint(0xFF), style.tint(0xC0));
   fill.setCornerRadius(dp(14));
   face = new android.graphics.drawable.InsetDrawable(fill, dp(6));
  }
  t.setBackground(style.ripple(face, 14));
  return t;
 }

 private TextView keyText(String key, Kind kind, int sp) {
  int color = kind == Kind.OPERATOR ? style.accent()
   : kind == Kind.FUNCTION ? style.ink(PanelStyle.MUTED)
   : kind == Kind.EQUALS ? (style.living ? style.onCapsule() : style.smoked ? PanelStyle.TEXT : PanelStyle.ON_ACCENT)
   : style.ink(PanelStyle.TEXT);
  TextView t = style.text(key, sp, color, kind == Kind.DIGIT ? 500 : 600);
  t.setGravity(Gravity.CENTER);
  t.setContentDescription(spoken(key));
  // The tick comes as the finger lands, as on a keyboard; the key itself still counts on lift, so a
  // swipe to the next page that starts on the keys types nothing.
  t.setOnTouchListener((v, e) -> {
   if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
   return false;
  });
  t.setOnClickListener(v -> press(key));
  if ("⌫".equals(key)) t.setOnLongClickListener(v -> {
   v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
   press("AC");
   return true;
  });
  return t;
 }

 private static String spoken(String key) {
  switch (key) {
   case "+": return "Plus";
   case "−": return "Minus";
   case "×": return "Times";
   case "÷": return "Divided by";
   case "%": return "Percent";
   case "()": return "Bracket";
   case "⌫": return "Delete, hold to clear";
   case "AC": return "Clear";
   case "=": return "Equals";
   case ".": return "Point";
   default: return key;
  }
 }

 private GradientDrawable gradient(int start, int end) {
  GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{start, end});
  g.setCornerRadius(dp(999));
  return g;
 }

 // ----- Behaviour -----

 private void press(String key) {
  failure = null;
  if ("=".equals(key)) { equals(); return; }
  entry.press(key);
  save();
  show();
 }

 private void equals() {
  String typed = entry.text;
  if (typed.isEmpty() || entry.fresh) return;
  String result;
  try { result = Calc.format(Calc.evaluate(typed)); }
  catch (Calc.Failure e) { failure = "Empty".equals(e.getMessage()) ? null : e.getMessage(); show(); return; }
  catch (ArithmeticException e) { failure = "Too big to work out"; show(); return; }
  if (!Calc.typed(result).equals(typed)) {
   rolls.add(new String[]{typed, result});
   while (rolls.size() > TAPE_LIMIT) rolls.remove(0);
   if (tape) fillRoll();
  }
  entry.text = Calc.typed(result);
  entry.fresh = true;
  save();
  show();
 }

 /** The answer on show (the live one, or the last result) goes into the app below. */
 private void useShown() {
  String shown = Calc.answer(entry.text);
  if (shown == null) return;
  if (!entry.fresh && !Calc.typed(shown).equals(entry.text)) {
   rolls.add(new String[]{entry.text, shown});
   while (rolls.size() > TAPE_LIMIT) rolls.remove(0);
   entry.text = Calc.typed(shown);
   entry.fresh = true;
   save();
  }
  host.useAnswer(shown);
 }

 private void show() {
  String typed = entry.text;
  String live = failure != null ? failure : Calc.answer(typed);
  // A bare number is its own answer: show it once.
  boolean bare = failure == null && live != null && !entry.fresh && Calc.typed(live).equals(typed);
  if (tape) {
   expression.setText(typed.isEmpty() ? "0" : Calc.group(typed));
   answer.setText(failure != null ? failure : live == null || entry.fresh || bare ? "" : "= " + Calc.group(live));
  } else {
   // Keys: once worked out, the answer takes the big line and the sum steps up above it.
   if (entry.fresh) {
    String[] last = rolls.isEmpty() ? null : rolls.get(rolls.size() - 1);
    expression.setText(last != null && Calc.typed(last[1]).equals(typed) ? Calc.group(last[0]) + " =" : "");
    answer.setText(Calc.group(live == null ? typed : live));
   } else {
    expression.setText(typed.isEmpty() || bare ? "" : Calc.group(typed));
    answer.setText(failure != null ? failure : typed.isEmpty() ? "0" : live == null ? "" : Calc.group(live));
   }
  }
  answer.setTextColor(failure != null ? PanelStyle.DANGER : tape ? style.accent() : style.ink(PanelStyle.TEXT));
  answer.setContentDescription(answer.getText() + (live != null && failure == null ? ", tap to paste" : ""));
 }

 private void fillRoll() {
  if (roll == null) return;
  roll.removeAllViews();
  int line = PanelPalette.withAlpha(style.ink(PanelStyle.TEXT), 0x1F);
  for (String[] sum : rolls) {
   LinearLayout row = new LinearLayout(context);
   row.setOrientation(LinearLayout.VERTICAL);
   row.setPadding(dp(14), dp(8), dp(14), dp(9));
   TextView what = style.text(Calc.group(sum[0]), 14, PanelStyle.MUTED, 400);
   what.setGravity(Gravity.END);
   what.setSingleLine(true);
   what.setEllipsize(android.text.TextUtils.TruncateAt.START);
   row.addView(what, new LinearLayout.LayoutParams(-1, -2));
   TextView result = style.text("= " + Calc.group(sum[1]), 22, PanelStyle.TEXT, 600);
   result.setGravity(Gravity.END);
   result.setSingleLine(true);
   result.setPadding(0, dp(4), 0, 0);
   row.addView(result, new LinearLayout.LayoutParams(-1, -2));
   row.setBackground(style.ripple(new RuleBelow(line, Math.max(1, dp(0.75f))), 12));
   row.setContentDescription(sum[0] + " equals " + sum[1] + ", tap to paste, hold to use in a new sum");
   String value = sum[1];
   row.setOnClickListener(v -> host.useAnswer(value));
   row.setOnLongClickListener(v -> {
    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    entry.insert(value); failure = null; save(); show();
    return true;
   });
   roll.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }
  if (rolls.isEmpty()) {
   TextView empty = style.text("Your sums roll up here", 14, PanelStyle.FAINT, 400);
   empty.setGravity(Gravity.CENTER);
   empty.setPadding(0, dp(12), 0, dp(12));
   roll.addView(empty, new LinearLayout.LayoutParams(-1, -2));
  }
  rollScroll.post(() -> rollScroll.fullScroll(View.FOCUS_DOWN));
 }

 private void save() {
  StringBuilder lines = new StringBuilder();
  for (String[] sum : rolls) {
   if (lines.length() > 0) lines.append('\n');
   lines.append(sum[0]).append('\u001F').append(sum[1]);
  }
  prefs.edit().putString("expr", entry.text).putBoolean("fresh", entry.fresh).putString("tape", lines.toString()).apply();
 }

 private int dp(float value) { return style.dp(value); }

 /** A hairline under a tape line. */
 private static final class RuleBelow extends Drawable {
  private final Paint paint = new Paint();
  private final int thickness;
  RuleBelow(int color, int thickness) { paint.setColor(color); this.thickness = thickness; }
  @Override public void draw(Canvas canvas) {
   android.graphics.Rect b = getBounds();
   canvas.drawRect(b.left, b.bottom - thickness, b.right, b.bottom, paint);
  }
  @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
  @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
  @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
 }

 /** Four columns by five rows. Cells are as wide as the row allows and at most {@code maxCell} tall
  *  (shorter when the page has less room); Tape draws hairlines between them. */
 static final class KeyGrid extends ViewGroup {
  private static final int COLUMNS = 4, ROWS = 5;
  private final int gap, maxCell, reserve;
  private final boolean lines;
  private final Paint rule = new Paint();
  private int cellW, cellH;

  /** {@code reserve} is height left over for the page's flexible part above the keys. */
  KeyGrid(Context context, int gap, int maxCell, boolean lines, int lineColor, int reserve) {
   super(context);
   this.gap = gap; this.maxCell = maxCell; this.lines = lines; this.reserve = reserve;
   rule.setColor(lineColor);
   rule.setStrokeWidth(Math.max(1f, context.getResources().getDisplayMetrics().density * 0.75f));
   setWillNotDraw(!lines);
   setClipChildren(false);
  }

  // The grid never scrolls, so a key lights up the moment a finger lands. A plain ViewGroup says it
  // might, which makes Android hold every key's press back by its 100 ms tap timeout.
  @Override public boolean shouldDelayChildPressedState() { return false; }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
   int width = MeasureSpec.getSize(widthSpec);
   cellW = (width - gap * (COLUMNS - 1)) / COLUMNS;
   cellH = Math.min(cellW, maxCell);
   if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED)
    cellH = Math.max(1, Math.min(cellH, (MeasureSpec.getSize(heightSpec) - reserve - gap * (ROWS - 1)) / ROWS));
   int w = MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY), h = MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY);
   for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(w, h);
   setMeasuredDimension(width, cellH * ROWS + gap * (ROWS - 1));
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
   for (int i = 0; i < getChildCount(); i++) {
    int col = i % COLUMNS, row = i / COLUMNS;
    int x = col * (cellW + gap), y = row * (cellH + gap);
    getChildAt(i).layout(x, y, x + cellW, y + cellH);
   }
  }

  @Override protected void onDraw(Canvas canvas) {
   if (!lines) return;
   for (int c = 1; c < COLUMNS; c++) {
    float x = c * (cellW + gap) - gap / 2f;
    canvas.drawLine(x, cellH * 0.18f, x, getHeight() - cellH * 0.18f, rule);
   }
   for (int r = 1; r < ROWS; r++) {
    float y = r * (cellH + gap) - gap / 2f;
    canvas.drawLine(cellW * 0.12f, y, getWidth() - cellW * 0.12f, y, rule);
   }
  }
 }
}
