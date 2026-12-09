package com.rohitvarma.clipboard;

import android.app.ActivityManager;
import android.content.AttributionSource;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.util.Log;
import java.io.*;
import java.lang.reflect.Method;

/** Reads a granted clipboard URI with shell identity, like Android's `content read` command.
 * A Shizuku UserService is not an app process: its Context's ContentResolver can incorrectly
 * attribute provider access to the app package even though its real UID is shell. */
final class ShellImageReader {
 static byte[] read(Uri uri, int maxBytes) throws Exception {
  String authority = uri.getAuthority();
  if (!"content".equals(uri.getScheme()) || authority == null) {
   throw new IOException("Image is not a content URI");
  }
  int user = Process.myUid() / 100000;
  int separator = authority.indexOf('@');
  if (separator >= 0) {
   user = Integer.parseInt(authority.substring(0, separator));
   authority = authority.substring(separator + 1);
   uri = uri.buildUpon().encodedAuthority(authority).build();
  }
  Object manager = ActivityManager.class.getDeclaredMethod("getService").invoke(null);
  IBinder token = new Binder();
  Object holder = call(manager, "getContentProviderExternal",
   new Class<?>[]{String.class, int.class, IBinder.class, String.class},
   authority, user, token, "Clipboard capture");
  if (holder == null) throw new IOException("Image provider unavailable");
  try {
   Object provider = holder.getClass().getField("provider").get(holder);
   if (provider == null) throw new IOException("Image provider unavailable");
   AttributionSource source = new AttributionSource.Builder(Process.myUid())
    .setPackageName(Process.myUid() == 0 ? "root" : "com.android.shell").build();
   ParcelFileDescriptor descriptor = (ParcelFileDescriptor) call(provider, "openFile",
    new Class<?>[]{AttributionSource.class, Uri.class, String.class,
     Class.forName("android.os.ICancellationSignal")}, source, uri, "r", null);
   if (descriptor == null) throw new IOException("Image provider returned no file");
   try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
    byte[] buffer = new byte[64 << 10];
    for (int n; (n = in.read(buffer)) != -1; ) {
     if (n > maxBytes - out.size()) throw new IOException("Image larger than 32 MB");
     out.write(buffer, 0, n);
    }
    return out.toByteArray();
   }
  } finally {
   try {
    call(manager, "removeContentProviderExternalAsUser",
     new Class<?>[]{String.class, IBinder.class, int.class}, authority, token, user);
   } catch (Exception e) { Log.w(CaptureUserService.TAG, "image provider release failed", e); }
  }
 }

 private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
  Method method = target.getClass().getMethod(name, types);
  method.setAccessible(true);
  return method.invoke(target, args);
 }
}
