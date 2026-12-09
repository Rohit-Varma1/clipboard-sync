package com.rohitvarma.clipboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class CalcTest {
 private static String keys(String... presses) {
  Calc.Entry entry = new Calc.Entry();
  for (String key : presses) entry.press(key);
  return entry.text;
 }

 @Test public void precedenceAndBrackets() {
  assertEquals("14", Calc.answer("2+3×4"));
  assertEquals("20", Calc.answer("(2+3)×4"));
  assertEquals("2.5", Calc.answer("10÷4"));
  assertEquals("-1", Calc.answer("2−3"));
  assertEquals("10", Calc.answer("−2×−5"));
  assertEquals("6", Calc.answer("2(3)"));
  assertEquals("21", Calc.answer("(1+2)(3+4)"));
  // Unclosed brackets close themselves; a trailing operator is ignored for the preview.
  assertEquals("14", Calc.answer("(2+3×4"));
  assertEquals("14", Calc.answer("2×(3+4"));
  assertEquals("5", Calc.answer("2+3×"));
 }

 @Test public void percentages() {
  assertEquals("220", Calc.answer("200+10%"));
  assertEquals("180", Calc.answer("200−10%"));
  assertEquals("20", Calc.answer("200×10%"));
  assertEquals("0.5", Calc.answer("50%"));
  assertEquals("204", Calc.answer("200+2×2%×100"));
 }

 @Test public void formatting() {
  assertEquals("0.333333333333", Calc.answer("1÷3"));
  assertEquals("0.666666666667", Calc.answer("2÷3"));
  assertEquals("0.3", Calc.answer("0.1+0.2"));
  assertEquals("1000000", Calc.answer("1000×1000"));
  assertEquals("1e18", Calc.answer("1000000000×1000000000"));
  assertEquals("0", Calc.answer("5−5"));
  assertNull(Calc.answer("5÷0"));
  assertNull(Calc.answer(""));
  assertNull(Calc.answer("×"));
 }

 @Test public void grouping() {
  assertEquals("1,234,567.891", Calc.group("1234567.891"));
  assertEquals("12,000+3×1,000", Calc.group("12000+3×1000"));
  assertEquals("999", Calc.group("999"));
  assertEquals("1.5e20", Calc.group("1.5e20"));
 }

 @Test public void keysBuildExpressions() {
  assertEquals("12+3", keys("1", "2", "+", "3"));
  assertEquals("12×", keys("1", "2", "+", "×"));
  assertEquals("6×−", keys("6", "×", "−"));
  assertEquals("−", keys("−"));
  assertEquals("", keys("×"));
  assertEquals("0.5", keys(".", "5"));
  assertEquals("1.5", keys("1", ".", ".", "5"));
  assertEquals("5", keys("0", "5"));
  assertEquals("(2+3)×4", keys("()", "2", "+", "3", "()", "×", "4"));
  assertEquals("2×(3", keys("2", "()", "3"));
  assertEquals("50%", keys("5", "0", "%", "%"));
  assertEquals("1", keys("1", "2", "⌫"));
  assertEquals("", keys("1", "2", "AC"));
 }

 @Test public void carryingOnFromAnAnswer() {
  Calc.Entry entry = new Calc.Entry(Calc.typed("-4"), true);
  entry.press("+");
  entry.press("1");
  assertEquals("−4+1", entry.text);
  assertEquals("-3", Calc.answer(entry.text));
  Calc.Entry fresh = new Calc.Entry("42", true);
  fresh.press("7");
  assertEquals("7", fresh.text);
 }

 @Test public void numbersFromClips() {
  assertEquals("1250.50", Calc.numberIn("₹1,250.50 paid to Ravi"));
  assertEquals("42", Calc.numberIn("Table 42"));
  assertNull(Calc.numberIn("no digits here"));
  assertNull(Calc.numberIn("4111 1111 1111 1111".replace(" ", "")));
  Calc.Entry entry = new Calc.Entry("10+", false);
  entry.insert("1250.50");
  assertEquals("10+1250.50", entry.text);
  entry.insert("3");
  assertEquals("10+3", entry.text);
 }
}
