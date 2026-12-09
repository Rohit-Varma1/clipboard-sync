package com.rohitvarma.clipboard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.json.JSONObject;

/** RohitDownloads' Android feed. Run network checks off the UI/capture threads. */
final class AppUpdateChecker {
 static final long CHECK_INTERVAL = 24L * 60 * 60 * 1000;
 static final long RETRY_INTERVAL = 60L * 60 * 1000;
 static final int MAX_BYTES = 64 * 1024;
 enum Outcome { AVAILABLE, CURRENT, UNPUBLISHED, FAILED }
 static final class Update {
  final long versionCode;
  final String versionName, commit, downloadUrl, sha256;
  Update(long code, String name, String commit, String url, String sha) {
   versionCode = code; versionName = name; this.commit = commit; downloadUrl = url; sha256 = sha;
  }
  String json() {
   try {
    return new JSONObject().put("versionCode", versionCode).put("versionName", versionName)
     .put("commit", commit).put("downloadUrl", downloadUrl).put("sha256", sha256).toString();
   } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
  }
 }
 static final class Result {
  final Outcome outcome;
  final Update update;
  final String versionName, error;
  Result(Outcome outcome, Update update, String name, String error) {
   this.outcome = outcome; this.update = update; versionName = name; this.error = error;
  }
  static Result failed(String error) {
   return new Result(Outcome.FAILED, null, null, error.substring(0, Math.min(140, error.length())));
  }
 }

 static Result check(long installedCode, String manifestUrl) {
  HttpURLConnection connection = null;
  try {
   connection = (HttpURLConnection) new URL(manifestUrl).openConnection();
   connection.setConnectTimeout(8000);
   connection.setReadTimeout(8000);
   connection.setUseCaches(false);
   connection.setRequestProperty("Accept", "application/json");
   connection.setRequestProperty("Cache-Control", "no-cache");
   connection.setRequestProperty("User-Agent", "Clipboard update checker");
   int status = connection.getResponseCode();
   String body = null;
   if (status >= 200 && status < 300) {
    try (InputStream input = connection.getInputStream()) { body = readCapped(input); }
   }
   return classify(status, connection.getContentType(), body, installedCode);
  } catch (IOException e) {
   return Result.failed("No connection to Rohit Downloads");
  } catch (Exception e) {
   return Result.failed(e.getMessage() == null ? "Could not read the update feed" : e.getMessage());
  } finally { if (connection != null) connection.disconnect(); }
 }

 static String readCapped(InputStream input) throws IOException {
  ByteArrayOutputStream output = new ByteArrayOutputStream();
  byte[] buffer = new byte[8192];
  int count;
  while ((count = input.read(buffer)) != -1) {
   if (output.size() + count > MAX_BYTES) throw new IllegalArgumentException("The update feed is too large");
   output.write(buffer, 0, count);
  }
  return output.toString(StandardCharsets.UTF_8.name());
 }

 static Result classify(int status, String contentType, String body, long installedCode) {
  // Pages answers missing files with the homepage, often with status 200.
  if (status == 404 || status == 410 || (status >= 200 && status < 300 &&
    ((contentType != null && contentType.toLowerCase(Locale.ROOT).contains("html")) ||
     (body != null && body.trim().startsWith("<")))))
   return new Result(Outcome.UNPUBLISHED, null, null, null);
  if (status < 200 || status >= 300) return Result.failed("Rohit Downloads returned HTTP " + status);
  return parse(body == null ? "" : body, installedCode);
 }

 static Result parse(String json, long installedCode) {
  try {
   JSONObject root = new JSONObject(json);
   Object code = root.get("versionCode");
   if (!(code instanceof Integer || code instanceof Long) || ((Number) code).longValue() <= 0)
    return Result.failed("The update feed has no valid version code");
   long versionCode = ((Number) code).longValue();
   String versionName = text(root, "versionName");
   String url = text(root, "downloadUrl");
   URI uri = URI.create(url);
   if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null ||
     !uri.getPath().startsWith("/releases/clipboard/") || !uri.getPath().endsWith("-Android.apk"))
    return Result.failed("The update feed has no valid Clipboard Android download");
   String sha = text(root, "sha256").toLowerCase(Locale.ROOT);
   if (!sha.matches("[0-9a-f]{64}")) return Result.failed("The update feed has no valid SHA-256 checksum");
   String commit = root.optString("commit", "").trim();
   Update update = new Update(versionCode, versionName, commit, url, sha);
   return new Result(versionCode > installedCode ? Outcome.AVAILABLE : Outcome.CURRENT,
    versionCode > installedCode ? update : null, versionName, null);
  } catch (Exception e) { return Result.failed("The update feed is not valid: " + e.getMessage()); }
 }

 private static String text(JSONObject root, String key) throws org.json.JSONException {
  Object value = root.get(key);
  if (!(value instanceof String) || ((String) value).trim().isEmpty())
   throw new IllegalArgumentException("Missing " + key);
  return ((String) value).trim();
 }

 static boolean due(long checkedAt, long attemptedAt, long now) {
  return elapsed(checkedAt, now, CHECK_INTERVAL) && elapsed(attemptedAt, now, RETRY_INTERVAL);
 }
 private static boolean elapsed(long since, long now, long interval) {
  return since <= 0 || now < since || now - since >= interval;
 }
 static boolean shouldNotify(long published, long installed, long notified) {
  return published > installed && published > notified;
 }
}
