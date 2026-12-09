package com.rohitvarma.clipboard;

import org.junit.Test;
import static org.junit.Assert.*;

public class ScreenTintTest {
 private static int[] fill(int count, int color) { int[] p = new int[count]; java.util.Arrays.fill(p, color); return p; }

 @Test public void mostCommonColourWinsOverText() {
  int[] pixels = fill(100, 0xFF101010);
  for (int i = 0; i < 30; i++) pixels[i] = 0xFFF0F0F0; // light text on a dark app
  assertEquals(0xFF101010, ScreenTint.dominant(pixels));
 }
 @Test public void softGradientCountsAsOneColour() {
  int[] pixels = new int[90];
  for (int i = 0; i < 60; i++) pixels[i] = 0xFF2040C0 + (i % 6); // a slightly varying blue
  for (int i = 60; i < 90; i++) pixels[i] = 0xFFFFFFFF;
  int blue = ScreenTint.dominant(pixels);
  assertTrue(((blue & 255) > 0xB0) && ((blue >> 16 & 255) < 0x40));
 }
 @Test public void transparentOrEmptyIsUnknown() {
  assertEquals(0, ScreenTint.dominant(new int[0]));
  assertEquals(0, ScreenTint.dominant(fill(10, 0x00FFFFFF)));
  assertEquals(0xFF000000, ScreenTint.dominant(fill(10, 0xFF000000)));
 }
 @Test public void accentIsTheBrightButtonOnADarkList() {
  int[] screen = fill(3600, 0xFF0B1014); // WhatsApp's dark chat list
  for (int i = 0; i < 400; i++) screen[i] = 0xFFE9EDEF; // text
  for (int i = 400; i < 430; i++) screen[i] = 0xFF21C463; // its green button and badges
  int[] colors = ScreenTint.colors(screen);
  assertEquals(0xFF21C463, colors[0]);
  assertEquals(0xFF0B1014, colors[1]);
 }
 @Test public void dimOrScatteredColourIsNoAccent() {
  int[] screen = fill(3600, 0xFF060606);
  for (int i = 0; i < 200; i++) screen[i] = 0xFF633005; // a dim thumbnail tone
  for (int i = 200; i < 210; i++) screen[i] = 0xFFFF0000; // a few red pixels, under 1/250
  assertEquals(0, ScreenTint.colors(screen)[0]);
  assertEquals(0, ScreenTint.colors(fill(10, 0xFF777777))[0]);
 }
 @Test public void iconColourIsItsVividHue() {
  int[] icon = fill(32 * 32, 0xFFFFFFFF); // a white glyph on a green tile, like WhatsApp's
  for (int i = 0; i < 600; i++) icon[i] = 0xFF25D366;
  float[] hsv = ScreenTint.hsv(ScreenTint.iconColor(icon, 18f));
  assertEquals(ScreenTint.hsv(0xFF25D366)[0], hsv[0], 4f);
  assertEquals(0.93f, hsv[2], 0.01f);
 }
 @Test public void blackAndWhiteIconsHaveNoColour() {
  int[] icon = fill(32 * 32, 0xFF000000); // X's icon
  for (int i = 0; i < 300; i++) icon[i] = 0xFFFFFFFF;
  assertEquals(0, ScreenTint.iconColor(icon, 18f));
  for (int i = 0; i < 10; i++) icon[i] = 0xFFFF0000; // a speck of colour is not enough
  assertEquals(0, ScreenTint.iconColor(icon, 18f));
 }
 @Test public void glassStaysVisibleOnBlackAndWhite() {
  assertTrue(ScreenTint.lightness(ScreenTint.handle(0xFF000000, true, true)) >= 0.45f);
  assertTrue(ScreenTint.lightness(ScreenTint.handle(0xFFFFFFFF, true, false)) <= 0.65f);
 }
 @Test public void glassKeepsTheAppsHue() {
  float[] app = ScreenTint.hsv(0xFF0B2A6B), handle = ScreenTint.hsv(ScreenTint.handle(0xFF0B2A6B, true, true));
  assertEquals(app[0], handle[0], 3f);
  assertTrue(handle[2] > app[2]);
 }
 @Test public void blendStaysCloseToTheApp() {
  float[] app = ScreenTint.hsv(0xFF1E1E2E), handle = ScreenTint.hsv(ScreenTint.handle(0xFF1E1E2E, false, true));
  assertEquals(app[2] + 0.1f, handle[2], 0.02f);
 }
 @Test public void hsvRoundTrips() {
  for (int c : new int[]{0xFF123456, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFABCDEF, 0xFF777777})
   assertEquals(c, ScreenTint.fromHsv(ScreenTint.hsv(c)));
 }
 @Test public void mixMovesBetweenColours() {
  assertEquals(0xFF808080, ScreenTint.mix(0xFF000000, 0xFFFFFFFF, 0.502f));
  assertEquals(0xFF123456, ScreenTint.mix(0xFF123456, 0xFFFFFFFF, 0f));
 }
 @Test public void highlightSlidesDownAsThePhoneTipsBack() {
  assertTrue(ScreenTint.lightAlong(1f) < ScreenTint.lightAlong(0.6f));
  assertTrue(ScreenTint.lightAlong(0.6f) < ScreenTint.lightAlong(0f));
  assertEquals(0.1f, ScreenTint.lightAlong(2f), 0f);
  assertEquals(0.9f, ScreenTint.lightAlong(-1f), 0f);
 }
 @Test public void samplingWobbleIsNotAChange() {
  assertFalse(ScreenTint.noticeablyDifferent(0xFF151515, 0xFF171614));
  assertTrue(ScreenTint.noticeablyDifferent(0xFF151515, 0xFF0B2A6B));
 }
 @Test public void theBackdropDecidesLightOrShade() {
  // A dark app's colour over a white strip is deepened, not lifted, so the glass shows there.
  assertTrue(ScreenTint.lightness(ScreenTint.handle(0xFF202020, true, false)) < 0.3f);
  assertTrue(ScreenTint.lightness(ScreenTint.handle(0xFF202020, true, true)) > 0.45f);
 }
 @Test public void homeTakesTheWallpapersFirstRealColour() {
  // A dark grey sky first, then a green field: green wins, evened out as GestureControl does it.
  int green = ScreenTint.wallpaperColor(0xFF202326, 0xFF2E6B2A, 0xFFB03020);
  float[] hsv = ScreenTint.hsv(green);
  assertTrue(hsv[0] > 100f && hsv[0] < 130f);
  assertEquals(0.95f, hsv[2], 0.01f);
  assertTrue(hsv[1] >= 0.40f && hsv[1] <= 0.70f);
  assertEquals(0, ScreenTint.wallpaperColor(0xFF777777, 0xFF101010, 0));
 }
}
