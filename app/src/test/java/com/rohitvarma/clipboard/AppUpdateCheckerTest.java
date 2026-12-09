package com.rohitvarma.clipboard;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class AppUpdateCheckerTest {
 private String manifest(Object code, String url, String sha) throws Exception {
  return new JSONObject().put("versionCode", code).put("versionName", "0.5.3-dev")
   .put("commit", "abc1234").put("downloadUrl", url).put("sha256", sha).toString();
 }
 private static final String URL = "https://example.com/releases/clipboard/v0.5.3-dev.abc1234/Clipboard-v0.5.3-dev.abc1234-Android.apk";
 private static final String SHA = "abcdef0123456789".repeat(4);
 private AppUpdateChecker.Result check(Object code, long installed) throws Exception {
  return AppUpdateChecker.parse(manifest(code, URL, SHA), installed);
 }
 @Test public void newerOffersExactPublishedArtifact() throws Exception {
  AppUpdateChecker.Result result = check(11, 10);
  assertEquals(AppUpdateChecker.Outcome.AVAILABLE, result.outcome);
  assertEquals(11, result.update.versionCode);
  assertEquals("0.5.3-dev", result.update.versionName);
  assertEquals(URL, result.update.downloadUrl);
  assertEquals(SHA, result.update.sha256);
  assertEquals("abc1234", result.update.commit);
  assertEquals(URL, AppUpdateChecker.parse(result.update.json(), 10).update.downloadUrl);
 }
 @Test public void equalAndOlderNeverOfferDowngrade() throws Exception {
  assertEquals(AppUpdateChecker.Outcome.CURRENT, check(10, 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.CURRENT, check(9, 10).outcome);
  assertNull(check(9, 10).update);
 }
 @Test public void rejectsInvalidVersionCodes() throws Exception {
  for (Object code : Arrays.asList("11", 11.5, 0, -1, true))
   assertEquals(String.valueOf(code), AppUpdateChecker.Outcome.FAILED, check(code, 10).outcome);
 }
 @Test public void acceptsLargeWholeVersionCodesWithoutOverflow() throws Exception {
  assertEquals(3_000_000_000L, check(3_000_000_000L, 10).update.versionCode);
 }
 @Test public void rejectsMacWrongAppAndUnsafeDownloads() throws Exception {
  for (String url : Arrays.asList(URL.replace("https:", "http:"), URL.replace("-Android.apk", "-macOS-arm64.dmg"),
    URL.replace("/clipboard/", "/alarmy/"), URL.replace("example.com", "user@example.com"), "https://", "javascript:alert(1)"))
   assertEquals(url, AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.parse(manifest(11, url, SHA), 10).outcome);
 }
 @Test public void rejectsBrokenJsonMissingNamesAndChecksumsEvenForOlderBuild() throws Exception {
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.parse("broken", 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.parse("{}", 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.parse(manifest(9, URL, "bad"), 10).outcome);
  String emptyName = new JSONObject(manifest(11, URL, SHA)).put("versionName", " ").toString();
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.parse(emptyName, 10).outcome);
 }
 @Test public void normalizesUppercaseChecksum() throws Exception {
  assertEquals(SHA, AppUpdateChecker.parse(manifest(11, URL, SHA.toUpperCase()), 10).update.sha256);
 }
 @Test public void missingFeedAndPagesHtmlFallbackAreUnpublished() {
  assertEquals(AppUpdateChecker.Outcome.UNPUBLISHED, AppUpdateChecker.classify(404, null, null, 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.UNPUBLISHED, AppUpdateChecker.classify(410, null, null, 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.UNPUBLISHED, AppUpdateChecker.classify(200, "text/html", "home", 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.UNPUBLISHED, AppUpdateChecker.classify(200, null, "\n <!DOCTYPE html>", 10).outcome);
 }
 @Test public void serverErrorsAndInvalidJsonRemainFailures() {
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.classify(503, "text/html", "error", 10).outcome);
  assertEquals(AppUpdateChecker.Outcome.FAILED, AppUpdateChecker.classify(200, "application/json", "{}", 10).outcome);
 }
 @Test public void capsFeedBytes() throws Exception {
  assertEquals(AppUpdateChecker.MAX_BYTES, AppUpdateChecker.readCapped(new ByteArrayInputStream(new byte[AppUpdateChecker.MAX_BYTES])).length());
  try {
   AppUpdateChecker.readCapped(new ByteArrayInputStream(new byte[AppUpdateChecker.MAX_BYTES + 1]));
   fail("oversized feed should fail");
  } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("too large")); }
 }
 @Test public void dailyCheckRetryAndBackwardClockPolicy() {
  long now = 100 * AppUpdateChecker.CHECK_INTERVAL;
  assertTrue(AppUpdateChecker.due(0, 0, now));
  assertFalse(AppUpdateChecker.due(now - 23 * AppUpdateChecker.RETRY_INTERVAL, 0, now));
  assertTrue(AppUpdateChecker.due(now - AppUpdateChecker.CHECK_INTERVAL, now - AppUpdateChecker.RETRY_INTERVAL, now));
  assertFalse(AppUpdateChecker.due(0, now - AppUpdateChecker.RETRY_INTERVAL / 2, now));
  assertTrue(AppUpdateChecker.due(now + 100, now + 100, now));
 }
 @Test public void notificationsOncePerNewerVersion() {
  assertTrue(AppUpdateChecker.shouldNotify(11, 10, 0));
  assertFalse(AppUpdateChecker.shouldNotify(11, 10, 11));
  assertTrue(AppUpdateChecker.shouldNotify(12, 10, 11));
  assertFalse(AppUpdateChecker.shouldNotify(10, 10, 0));
  assertFalse(AppUpdateChecker.shouldNotify(9, 10, 0));
 }
}
