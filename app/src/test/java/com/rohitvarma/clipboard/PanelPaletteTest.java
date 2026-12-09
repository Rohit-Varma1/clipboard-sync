package com.rohitvarma.clipboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PanelPaletteTest {
 @Test public void oklabRoundTripsSrgb() {
  int[] colours = {0xFF000000, 0xFFFFFFFF, 0xFF8271E6, 0xFFD65997, 0xFF16A4B5, 0xFF25D366, 0xFFE1306C};
  for (int c : colours) {
   int back = PanelPalette.fromOklab(PanelPalette.toOklab(c));
   for (int shift = 0; shift <= 16; shift += 8)
    assertTrue(Integer.toHexString(c), Math.abs(((c >> shift) & 255) - ((back >> shift) & 255)) <= 1);
  }
 }

 @Test public void oldChoicesKeepTheirColourFamily() {
  assertEquals("deep_sea", PanelPalette.migrate("ocean"));
  assertEquals("northern_lights", PanelPalette.migrate("mint"));
  assertEquals("blossom", PanelPalette.migrate("rose"));
  assertEquals("midnight", PanelPalette.migrate("graphite"));
  assertEquals("sunset", PanelPalette.migrate("sunset"));
  assertEquals("aurora", PanelPalette.migrate("aurora"));
  assertEquals("custom", PanelPalette.migrate("custom"));
  assertEquals("app", PanelPalette.migrate("app"));
  assertEquals("aurora", PanelPalette.migrate("something-old"));
  assertEquals("aurora", PanelPalette.migrate(null));
 }

 @Test public void auroraKeepsTodaysAccentAndTitle() {
  PanelPalette aurora = PanelPalette.named("aurora", 0);
  assertEquals(0xFFA99BFF, aurora.accent);
  assertEquals(0xFFF4F1FA, aurora.titleStart);
  assertEquals(0xFFC9BEFF, aurora.titleMiddle);
  assertEquals(0xFFFF8FCF, aurora.titleEnd);
 }

 @Test public void everyBuiltInPaletteKeepsHeaderTextReadable() {
  for (String name : PanelPalette.NAMES) {
   if ("custom".equals(name) || "app".equals(name)) continue;
   PanelPalette p = PanelPalette.named(name, 0);
   assertEquals(name, 5, p.lights.length);
   double white = PanelPalette.worstHeaderContrast(p.base, p.lights, p.textPrimary);
   double secondary = PanelPalette.worstHeaderContrast(p.base, p.lights, p.textSecondary);
   assertTrue(name + " title " + white, white >= 4.5);
   assertTrue(name + " secondary " + secondary, secondary >= 4.5);
  }
 }

 @Test public void cardTextStaysReadableAsDrawn() {
  for (String name : PanelPalette.NAMES) {
   if ("app".equals(name)) continue;
   PanelPalette p = PanelPalette.named(name, 200);
   double title = PanelPalette.worstCardContrast(p.base, p.lights, p.cardFill, p.textPrimary, 0xFF);
   double excerpt = PanelPalette.worstCardContrast(p.base, p.lights, p.cardFill, p.textSecondary, 0xFF);
   double meta = PanelPalette.worstCardContrast(p.base, p.lights, p.cardFill, p.textSecondary, PanelPalette.META_ALPHA);
   assertTrue(name + " card title " + title, title >= 7.0);
   assertTrue(name + " excerpt " + excerpt, excerpt >= 4.5);
   assertTrue(name + " meta " + meta, meta >= 4.5);
  }
 }

 @Test public void customPalettesAreKept() {
  assertTrue(PanelPalette.named("custom", 123) == PanelPalette.named("custom", 123));
 }

 @Test public void palettesGrownFromAnyHueStayReadable() {
  for (int hue = 0; hue < 360; hue += 15) {
   PanelPalette p = PanelPalette.named("custom", hue);
   assertTrue("hue " + hue, PanelPalette.worstHeaderContrast(p.base, p.lights, 0xFFFFFFFF) >= 4.5);
   assertTrue("hue " + hue, PanelPalette.worstHeaderContrast(p.base, p.lights, p.textSecondary) >= 4.5);
  }
  int[] apps = {0xFF25D366, 0xFFE1306C, 0xFFD97757, 0xFF229ED9, 0xFFFF0000, 0xFFFFC107, 0xFF4285F4};
  for (int seed : apps) {
   PanelPalette p = PanelPalette.seeded("app", seed);
   assertTrue(Integer.toHexString(seed), PanelPalette.worstHeaderContrast(p.base, p.lights, 0xFFFFFFFF) >= 4.5);
   assertTrue(Integer.toHexString(seed), PanelPalette.worstHeaderContrast(p.base, p.lights, p.textSecondary) >= 4.5);
  }
 }

 @Test public void seededPalettesAvoidOliveAndBrown() {
  int[] seeds = {0xFFFFC107, 0xFFD97757, 0xFF8BC34A, 0xFFFF5722};
  for (int seed : seeds) {
   PanelPalette p = PanelPalette.seeded("app", seed);
   for (int i = 1; i < 4; i++) {
    float[] lch = PanelPalette.toOklch(p.lights[i]);
    boolean olive = lch[1] > 0.05f && lch[2] > 60f && lch[2] < 130f;
    assertTrue(Integer.toHexString(seed) + " light " + i + " hue " + lch[2], !olive);
   }
  }
 }

 @Test public void growingAPaletteIsQuick() {
  long start = System.nanoTime();
  for (int hue = 0; hue < 360; hue += 30) PanelPalette.named("custom", hue);
  long perPalette = (System.nanoTime() - start) / 12 / 1_000_000;
  assertTrue("ms per palette " + perPalette, perPalette < 40);
 }

 @Test public void fieldMatchesTheMockupMaths() {
  // As in the approved mockup: Aurora's top-left reads violet and the list area sits darker.
  PanelPalette aurora = PanelPalette.named("aurora", 0);
  int top = PanelPalette.field(aurora.base, aurora.lights, 0.10f, 0.04f, 0.15f, 0.85f, 0.62f, 0.07f);
  int list = PanelPalette.field(aurora.base, aurora.lights, 0.5f, 0.7f, 0.15f, 0.85f, 0.62f, 0.07f);
  assertTrue("header lighter than list", luminance(top) > luminance(list));
  float[] lch = PanelPalette.toOklch(top);
  assertTrue("top-left reads violet, hue " + lch[2], lch[2] > 260f && lch[2] < 320f);
 }

 private static double luminance(int c) { return ((c >> 16) & 255) * 0.2126 + ((c >> 8) & 255) * 0.7152 + (c & 255) * 0.0722; }

 @Test public void greySeedsFallBackToAurora() {
  PanelPalette p = PanelPalette.seeded("app", 0xFF808080);
  assertEquals(PanelPalette.named("aurora", 0).lights[0], p.lights[0]);
  assertEquals("app", p.name);
  assertNotEquals(PanelPalette.named("nebula", 0).base, p.base);
 }
}
