package com.rohitvarma.clipboard;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ClipKindTest {
 private static ClipKind.Type type(String s) { return ClipKind.of(s).type; }

 @Test public void recognisesLinksAndShowsTheirHost() {
  assertEquals(ClipKind.Type.LINK, type("https://www.example.com/path?q=1"));
  assertEquals("example.com", ClipKind.of("https://www.example.com/path?q=1").host);
  assertEquals("rohit-downloads.pages.dev", ClipKind.of("  https://rohit-downloads.pages.dev/  ").host);
  assertEquals(ClipKind.Type.LINK, type("www.google.com"));
  // A filename or prose that merely contains a dot stays text.
  assertEquals(ClipKind.Type.TEXT, type("keyevent.sh"));
  assertEquals(ClipKind.Type.TEXT, type("see https://example.com for more"));
 }

 @Test public void recognisesColours() {
  assertEquals(ClipKind.Type.COLOR, type("#7c3aed"));
  assertEquals(0xFF7C3AED, ClipKind.of("#7c3aed").color);
  assertEquals(0xFFAABBCC, ClipKind.of("#abc").color);
  assertEquals(0x80FF0000, ClipKind.of("#80FF0000").color);
  assertEquals(0xFF0A141E, ClipKind.of("rgb(10, 20, 30)").color);
  assertEquals(ClipKind.Type.TEXT, type("rgb(300, 20, 30)"));
  assertEquals(ClipKind.Type.TEXT, type("#hashtag"));
 }

 @Test public void recognisesOneTimeCodesAndNumbersButNotShortOnes() {
  assertEquals(ClipKind.Type.NUMBER, type("482913"));
  assertEquals(ClipKind.Type.NUMBER, type("482 913"));
  assertEquals(ClipKind.Type.TEXT, type("42"));
  assertEquals(ClipKind.Type.TEXT, type("12345678901234"));
 }

 @Test public void recognisesCommandsAndCodeButNotProse() {
  assertEquals(ClipKind.Type.CODE, type("/system/bin/sh /sdcard/Android/data/flar2.homebutton/keyevent.sh"));
  assertEquals(ClipKind.Type.CODE, type("adb shell pm list packages"));
  assertEquals(ClipKind.Type.CODE, type("function f() {\n  return 1;\n}"));
  assertEquals(ClipKind.Type.TEXT, type("Good evening\nSee you soon\nTake care"));
  assertEquals(ClipKind.Type.TEXT, type("Thank you 🙏🙏 Good morning"));
  assertEquals(ClipKind.Type.TEXT, type("I had Codex finish the remaining Android capture fix; it works {mostly}."));
 }
 @Test public void textFilterKeepsEverythingButLinksAndCode() {
  assertTrue(ClipKind.of("Good evening\nSee you soon").plainText());
  assertTrue(ClipKind.of("482913").plainText());
  assertTrue(ClipKind.of("#7c3aed").plainText());
  assertTrue(ClipKind.of("see https://example.com for more").plainText());
  assertFalse(ClipKind.of("https://www.example.com/path").plainText());
  assertFalse(ClipKind.of("adb shell pm list packages").plainText());
 }
 @Test public void recognisesOneLineCodeHtmlPromptsAndBuildOutput() {
  assertEquals(ClipKind.Type.CODE, type("id = input.required("));
  assertEquals(ClipKind.Type.CODE, type("const user = toSignal(this.route.paramMap);"));
  assertEquals(ClipKind.Type.CODE, type("console.log(value);"));
  assertEquals(ClipKind.Type.CODE, type("<input type=\"text\" name=\"name\" />"));
  assertEquals(ClipKind.Type.CODE, type("<input\n  type=\"text\"\n  [(ngModel)]=\"model.name\"\n/>"));
  assertEquals(ClipKind.Type.CODE, type("PS C:\\Users\\me> cd .\\Downloads\nPS C:\\Users\\me\\Downloads> npm pack"));
  assertEquals(ClipKind.Type.CODE, type("C:\\Projects> dir"));
  assertEquals(ClipKind.Type.CODE, type("RUN TOKEN=$(cat /run/secrets/token) \\\n    && npm ci"));
  assertEquals(ClipKind.Type.CODE, type("[ERROR] TS2532: Object is possibly 'undefined'.\n\n    /Users/me/app/src/main.ts:12:5:"));
 }

 @Test public void proseAndNamesStayText() {
  assertEquals(ClipKind.Type.TEXT, type("canDeactivate"));
  assertEquals(ClipKind.Type.TEXT, type("x = 5 apples (roughly)"));
  assertEquals(ClipKind.Type.TEXT, type("Use the following for a base64 representation of \"user:password\""));
  assertEquals(ClipKind.Type.TEXT, type("Tom && Jerry\nare back tonight"));
  assertEquals(ClipKind.Type.TEXT, type("It posts one notification (\"2 app updates are ready\") with Update all."));
  assertEquals(ClipKind.Type.TEXT, type("<3 see you soon"));
 }
}
