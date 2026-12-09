package com.rohitvarma.clipboard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Whether an MP4 file is finished. A recorder writes the movie index ("moov") only when it stops, and
 *  until then its top-level boxes don't add up to the file's length, or the media box says "to the end". */
final class Mp4 {
 interface Source { long length() throws IOException; int read(long at, byte[] into, int count) throws IOException; }

 static boolean complete(Source file) throws IOException {
  long length = file.length(), at = 0;
  boolean moov = false, mdat = false;
  byte[] header = new byte[16];
  for (int boxes = 0; at < length; boxes++) {
   if (boxes > 1000 || length - at < 8 || file.read(at, header, 8) < 8) return false;
   long size = ((header[0] & 0xFFL) << 24) | ((header[1] & 0xFFL) << 16) | ((header[2] & 0xFFL) << 8) | (header[3] & 0xFFL);
   String type = new String(header, 4, 4, StandardCharsets.US_ASCII);
   if (size == 1) {
    if (length - at < 16 || file.read(at + 8, header, 8) < 8) return false;
    size = 0;
    for (int i = 0; i < 8; i++) size = (size << 8) | (header[i] & 0xFFL);
    if (size < 16) return false;
   } else if (size == 0 || size < 8) return false; // "until the end" is how an unfinished recorder leaves its media box
   if (at == 0 && !"ftyp".equals(type)) return false;
   moov |= "moov".equals(type);
   mdat |= "mdat".equals(type);
   at += size;
  }
  return at == length && moov && mdat;
 }
}
