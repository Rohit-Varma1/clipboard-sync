package com.rohitvarma.clipboard;

import org.junit.Test;
import static org.junit.Assert.*;

public class HistorySettingsTest {
 @Test public void onlyAShorterPeriodAsksBeforeDeleting() {
  assertTrue(HistorySettings.shorter(0, 365));
  assertTrue(HistorySettings.shorter(30, 7));
  assertFalse(HistorySettings.shorter(7, 30));
  assertFalse(HistorySettings.shorter(7, 0));
  assertFalse(HistorySettings.shorter(0, 0));
 }
 @Test public void choicesLineUpWithTheirLabels() {
  assertEquals(HistorySettings.KEEP_DAYS.length, HistorySettings.KEEP_LABELS.length);
  assertEquals(HistorySettings.IMAGE_MB.length, HistorySettings.IMAGE_LABELS.length);
  assertEquals(0, HistorySettings.KEEP_DAYS[0]);
  assertEquals(1, HistorySettings.indexOf(HistorySettings.IMAGE_MB, HistorySettings.DEFAULT_IMAGE_MB));
 }
}
