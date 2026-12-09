package com.rohitvarma.clipboard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.FileNotFoundException;
import java.util.List;
import org.json.JSONObject;

/** Hands a saved screen recording to the app it is pasted, shared or dropped into, for reading only.
 *  Not exported: an app can open a recording only through the one-time grant that comes with that clip.
 *  Addresses look like content://com.rohitvarma.clipboard.videos/{transfer id}/{file name}. */
public final class VideoProvider extends ContentProvider {
 static String authority(Context context) { return context.getPackageName() + ".videos"; }
 static Uri uri(Context context, String blob, String name) {
  return new Uri.Builder().scheme("content").authority(authority(context)).appendPath(blob).appendPath(name).build();
 }
 private static SharedPreferences files(Context context) { return context.getSharedPreferences("video-files", Context.MODE_PRIVATE); }
 /** Where on this phone the recording {@code blob} lives. */
 static void remember(Context context, String blob, Uri media, String name, long size) {
  try { files(context).edit().putString(blob, new JSONObject().put("uri", media.toString()).put("name", name).put("size", size).toString()).apply(); }
  catch (org.json.JSONException e) { throw new IllegalStateException(e); }
 }
 static void forget(Context context, String blob) { files(context).edit().remove(blob).apply(); }
 private JSONObject entry(Uri uri) throws FileNotFoundException {
  List<String> segments = uri.getPathSegments();
  if (segments.size() != 2) throw new FileNotFoundException("No such recording");
  String saved = files(getContext()).getString(segments.get(0), null);
  try { if (saved != null) return new JSONObject(saved); } catch (org.json.JSONException ignored) {}
  throw new FileNotFoundException("Recording is no longer on this phone");
 }

 @Override public boolean onCreate() { return true; }
 @Override public String getType(Uri uri) { return "video/mp4"; }
 @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
  if (!"r".equals(mode)) throw new FileNotFoundException("Recordings are read-only");
  ParcelFileDescriptor file = getContext().getContentResolver().openFileDescriptor(Uri.parse(entry(uri).optString("uri")), "r");
  if (file == null) throw new FileNotFoundException("Recording is no longer on this phone");
  return file;
 }
 @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
  JSONObject entry;
  try { entry = entry(uri); } catch (FileNotFoundException e) { return null; }
  String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
  MatrixCursor cursor = new MatrixCursor(columns, 1);
  Object[] row = new Object[columns.length];
  for (int i = 0; i < columns.length; i++)
   row[i] = OpenableColumns.DISPLAY_NAME.equals(columns[i]) ? entry.optString("name") : OpenableColumns.SIZE.equals(columns[i]) ? entry.optLong("size") : null;
  cursor.addRow(row);
  return cursor;
 }
 @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException("Read-only"); }
 @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException("Read-only"); }
 @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException("Read-only"); }
}
