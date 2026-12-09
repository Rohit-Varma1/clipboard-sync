package com.rohitvarma.clipboard;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** The edge calculator's arithmetic: an expression typed on its keys, as the keys write it
 *  (digits, '.', '+', '−', '×', '÷', '%', brackets), worked out with phone-calculator rules.
 *  Multiplication and division bind tighter than plus and minus; "a + b%" adds b percent of a (as
 *  Samsung's and Apple's calculators do), any other % is a hundredth; missing closing brackets are
 *  closed at the end and "2(3)" multiplies. Pure Java, so it is unit tested off the device. */
final class Calc {
 static final char PLUS = '+', MINUS = '−', TIMES = '×', DIVIDE = '÷';
 private static final MathContext WORK = MathContext.DECIMAL64;
 /** Answers are shown, copied and pasted with at most this many significant digits. */
 private static final int SHOWN_DIGITS = 12;

 /** Why an expression has no answer. */
 static final class Failure extends Exception {
  Failure(String message) { super(message); }
 }

 /** What the keys have typed so far. {@code fresh} means it holds the last answer: a digit starts a
  *  new sum, an operator carries on from the answer. */
 static final class Entry {
  static final int LIMIT = 80;
  String text = "";
  boolean fresh;

  Entry() {}
  Entry(String text, boolean fresh) { this.text = text == null ? "" : text; this.fresh = fresh; }

  /** Applies one key: "0".."9", ".", "+", "−", "×", "÷", "%", "()", "⌫" or "AC". */
  void press(String key) {
   if ("AC".equals(key)) { text = ""; fresh = false; return; }
   if ("⌫".equals(key)) { if (!text.isEmpty()) text = text.substring(0, text.length() - 1); fresh = false; return; }
   char k = key.charAt(0);
   if (Character.isDigit(k)) digit(k);
   else if (k == '.') point();
   else if (operator(k)) operate(k);
   else if (k == '%') percentKey();
   else if ("()".equals(key)) bracket();
   if (text.length() > LIMIT) text = text.substring(0, LIMIT);
  }

  /** Puts a number in: after an operator it is appended, otherwise it takes the place of the
   *  number being typed (or of the last answer). */
  void insert(String number) {
   String n = typed(number);
   if (fresh || text.isEmpty()) { text = n; fresh = false; return; }
   char last = last();
   if (Character.isDigit(last) || last == '.') { text = text.substring(0, numberStart()) + n; return; }
   if (last == ')' || last == '%') text += TIMES;
   text += n;
  }

  private void digit(char d) {
   if (fresh) { text = String.valueOf(d); fresh = false; return; }
   String current = text.substring(numberStart());
   if (current.equals("0")) { text = text.substring(0, text.length() - 1) + d; return; }
   if (!text.isEmpty() && (last() == ')' || last() == '%')) text += TIMES;
   text += d;
  }

  private void point() {
   if (fresh) { text = "0."; fresh = false; return; }
   String current = text.substring(numberStart());
   if (current.indexOf('.') >= 0) return;
   if (current.isEmpty()) {
    if (!text.isEmpty() && (last() == ')' || last() == '%')) text += TIMES;
    text += "0.";
   } else text += '.';
  }

  private void operate(char op) {
   fresh = false;
   if (text.isEmpty()) { if (op == MINUS) text = String.valueOf(MINUS); return; }
   char last = last();
   if (last == '(') { if (op == MINUS) text += MINUS; return; }
   if (operator(last)) {
    // "6×−2": a minus after × or ÷ makes the next number negative; otherwise the new operator wins.
    if (op == MINUS && (last == TIMES || last == DIVIDE)) { text += MINUS; return; }
    text = text.substring(0, text.length() - 1);
    while (!text.isEmpty() && operator(last())) text = text.substring(0, text.length() - 1);
    if (text.isEmpty() || last() == '(') { if (op == MINUS) text += MINUS; return; }
    text += op;
    return;
   }
   if (last == '.') text = text.substring(0, text.length() - 1);
   text += op;
  }

  private void percentKey() {
   fresh = false;
   if (text.isEmpty()) return;
   char last = last();
   if (Character.isDigit(last) || last == ')') text += '%';
  }

  private void bracket() {
   if (fresh) { text = "("; fresh = false; return; }
   int open = 0;
   for (int i = 0; i < text.length(); i++) {
    if (text.charAt(i) == '(') open++;
    else if (text.charAt(i) == ')') open--;
   }
   char last = text.isEmpty() ? '(' : last();
   boolean ends = Character.isDigit(last) || last == ')' || last == '%';
   if (open > 0 && ends) text += ')';
   else text += ends ? TIMES + "(" : "(";
  }

  private char last() { return text.charAt(text.length() - 1); }

  /** Where the number at the end begins (the end itself when it doesn't end in a number). */
  private int numberStart() {
   int i = text.length();
   while (i > 0 && (Character.isDigit(text.charAt(i - 1)) || text.charAt(i - 1) == '.')) i--;
   return i;
  }
 }

 private final String text;
 private int at;

 private Calc(String text) { this.text = text; }

 /** The value of a whole expression; a trailing operator or open bracket is ignored, so a live
  *  preview can show the answer so far. */
 static BigDecimal evaluate(String expression) throws Failure {
  String trimmed = trimTail(expression);
  if (trimmed.isEmpty()) throw new Failure("Empty");
  Calc calc = new Calc(trimmed);
  BigDecimal value = calc.sum();
  if (calc.at < trimmed.length()) throw new Failure("Can't work that out");
  return value;
 }

 /** The answer as it is shown and pasted: plain digits, no grouping, at most 12 significant digits,
  *  and scientific notation only for the very large and very small. */
 static String format(BigDecimal value) {
  BigDecimal rounded = value.round(new MathContext(SHOWN_DIGITS, RoundingMode.HALF_EVEN));
  if (rounded.signum() == 0) return "0";
  rounded = rounded.stripTrailingZeros();
  BigDecimal size = rounded.abs();
  if (size.compareTo(new BigDecimal("1e15")) >= 0 || size.compareTo(new BigDecimal("1e-9")) < 0)
   return rounded.toString().replace("E+", "e").replace("E", "e");
  return rounded.toPlainString();
 }

 /** The answer, or null while the expression has none (still empty, or no number yet). */
 static String answer(String expression) {
  try { return format(evaluate(expression)); } catch (Failure | ArithmeticException e) { return null; }
 }

 /** Digit runs get thousands separators for reading; the decimals and everything else stay as typed. */
 static String group(String expression) {
  StringBuilder out = new StringBuilder(expression.length() + 8);
  int i = 0, n = expression.length();
  while (i < n) {
   char c = expression.charAt(i);
   if (!Character.isDigit(c)) { out.append(c); i++; continue; }
   int start = i;
   while (i < n && Character.isDigit(expression.charAt(i))) i++;
   boolean decimals = start > 0 && expression.charAt(start - 1) == '.';
   boolean exponent = start > 0 && (expression.charAt(start - 1) == 'e' || expression.charAt(start - 1) == '-'
    && start > 1 && expression.charAt(start - 2) == 'e');
   String digits = expression.substring(start, i);
   if (decimals || exponent || digits.length() <= 3) { out.append(digits); continue; }
   int lead = digits.length() % 3;
   if (lead > 0) out.append(digits, 0, lead);
   for (int g = lead; g < digits.length(); g += 3) {
    if (g > 0) out.append(',');
    out.append(digits, g, g + 3);
   }
  }
  return out.toString();
 }

 /** The first number in a clip, cleaned for the calculator: "₹1,250.50 paid" gives "1250.50".
  *  Null when there is none, or it is too long to be a sum (card and phone numbers). */
 static String numberIn(String clip) {
  if (clip == null) return null;
  java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<![\\d.])-?\\d[\\d,]*(?:\\.\\d+)?").matcher(clip);
  while (m.find()) {
   String found = m.group().replace(",", "");
   if (found.startsWith("-")) found = found.substring(1);
   String digits = found.replace(".", "");
   if (digits.length() > 0 && digits.length() <= 12) return found;
  }
  return null;
 }

 /** An answer turned back into something the keys could have typed, to keep calculating with it. */
 static String typed(String answer) {
  String plain = answer.indexOf('e') >= 0 ? new BigDecimal(answer).toPlainString() : answer;
  return plain.replace('-', MINUS);
 }

 static boolean operator(char c) { return c == PLUS || c == MINUS || c == TIMES || c == DIVIDE; }

 private static String trimTail(String expression) {
  String s = expression.trim();
  while (!s.isEmpty()) {
   char last = s.charAt(s.length() - 1);
   if (operator(last) || last == '(' || last == '.') s = s.substring(0, s.length() - 1);
   else break;
  }
  return s;
 }

 // sum := product (('+' | '−') product)*
 private BigDecimal sum() throws Failure {
  BigDecimal value = product();
  while (at < text.length()) {
   char op = text.charAt(at);
   if (op != PLUS && op != MINUS) break;
   at++;
   int start = at;
   BigDecimal right = product();
   // "200 + 10%" is 220: a percentage standing alone on the right is a share of the left.
   if (endsInLonePercent(start)) right = value.multiply(right, WORK);
   value = op == PLUS ? value.add(right, WORK) : value.subtract(right, WORK);
  }
  return value;
 }

 /** The product just read was a single percentage, such as "10%" (not "2×10%"). */
 private boolean endsInLonePercent(int start) {
  if (at <= start || text.charAt(at - 1) != '%') return false;
  for (int i = start; i < at - 1; i++) {
   char c = text.charAt(i);
   if (!(Character.isDigit(c) || c == '.')) return false;
  }
  return true;
 }

 // product := signed (('×' | '÷') signed | implied ×)*
 private BigDecimal product() throws Failure {
  BigDecimal value = signed();
  while (at < text.length()) {
   char op = text.charAt(at);
   if (op == TIMES || op == DIVIDE) {
    at++;
    BigDecimal right = signed();
    if (op == TIMES) value = value.multiply(right, WORK);
    else {
     if (right.signum() == 0) throw new Failure("Can't divide by 0");
     value = value.divide(right, WORK);
    }
   } else if (op == '(' || Character.isDigit(op) || op == '.') {
    value = value.multiply(signed(), WORK); // "2(3)" and "(2)(3)"
   } else break;
  }
  return value;
 }

 // signed := '−'* percent
 private BigDecimal signed() throws Failure {
  boolean negative = false;
  while (at < text.length() && (text.charAt(at) == MINUS || text.charAt(at) == PLUS)) {
   if (text.charAt(at) == MINUS) negative = !negative;
   at++;
  }
  BigDecimal value = percent();
  return negative ? value.negate() : value;
 }

 // percent := atom '%'*
 private BigDecimal percent() throws Failure {
  BigDecimal value = atom();
  while (at < text.length() && text.charAt(at) == '%') {
   at++;
   value = value.divide(new BigDecimal(100), WORK);
  }
  return value;
 }

 // atom := number | '(' sum ')'?
 private BigDecimal atom() throws Failure {
  if (at >= text.length()) throw new Failure("Unfinished");
  char c = text.charAt(at);
  if (c == '(') {
   at++;
   BigDecimal inside = sum();
   if (at < text.length() && text.charAt(at) == ')') at++;
   return inside;
  }
  int start = at;
  while (at < text.length() && (Character.isDigit(text.charAt(at)) || text.charAt(at) == '.')) at++;
  String number = text.substring(start, at);
  if (number.isEmpty() || number.equals(".") || number.indexOf('.') != number.lastIndexOf('.'))
   throw new Failure("Can't work that out");
  return new BigDecimal(number.startsWith(".") ? "0" + number : number);
 }
}
