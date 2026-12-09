package com.rohitvarma.clipboard;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface ICaptureService {
 Bundle status() = 0;
 List<Bundle> pending() = 1;
 ParcelFileDescriptor openImage(long id) = 2;
 void acknowledge(long upToId) = 3;
 // Writes the clipboard from the shell process, which holds clipboard-write power
 // regardless of which app is in the foreground.
 void setText(String text) = 4;
 void setImage(String uri, String mime) = 5;
 // Replays a tap at screen coordinates for the app underneath the edge handle.
 void tap(float x, float y) = 6;
 // The colours of each screen area (left, top, right, bottom quads), from one tiny scaled-down
 // capture; the pixels never leave the shell helper. Returns two opaque ARGB values per area: its
 // accent (0 when none stands out) and its most common colour.
 int[] sampleColors(in int[] areas) = 7;
 // The package of the app in the focused task, or null on Home, Recents or when unknown.
 String focusedApp() = 8;
 // Whether the focused task is the home screen.
 boolean onHome() = 9;
 // Presses Paste for whichever text box has focus.
 void paste() = 10;
 // Writes a screen recording served by Clipboard's own read-only provider.
 void setVideo(String uri, String mime) = 11;
 // Shizuku calls this reserved transaction when retiring/replacing a helper.
 void destroy() = 16777114;
}
