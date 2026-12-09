package com.rohitvarma.clipboard;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recognises what a text clip is, so the panel can present links, code, colours and one-time
 *  codes in a form that suits them. Conservative on purpose: anything uncertain stays plain text. */
final class ClipKind {
 enum Type { TEXT, LINK, CODE, COLOR, NUMBER }

 final Type type;
 /** LINK: host without "www."; COLOR: the ARGB value; otherwise unused. */
 final String host;
 final int color;

 private ClipKind(Type type, String host, int color) { this.type = type; this.host = host; this.color = color; }

 private static final Pattern LINK = Pattern.compile("(?i)^(?:https?://|www\\.)([a-z0-9.-]+\\.[a-z]{2,})(?::\\d+)?(?:[/?#]\\S*)?$");
 private static final Pattern HEX = Pattern.compile("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$");
 private static final Pattern RGB = Pattern.compile("(?i)^rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*(?:,\\s*(0|1|0?\\.\\d+)\\s*)?\\)$");
 private static final Pattern NUMBER = Pattern.compile("^\\d[\\d -]{2,12}\\d$");
 // A shell prompt: PowerShell "PS C:\\>" or cmd "C:\\Users>".
 private static final Pattern PROMPT = Pattern.compile("^(?:PS )?[A-Za-z]:\\\\[^\\n>]*>");
 // One line of code: "x = call(" / "const x = a.b(c);", "call(arg);", or a lone HTML tag like <input ... />.
 private static final Pattern ASSIGNMENT = Pattern.compile("^(?:(?:const|let|var|val|final|readonly|private|public)\\s+)?[A-Za-z_$][\\w$.]*\\s*=\\s*[A-Za-z_$][\\w$.]*\\(.*");
 private static final Pattern CALL = Pattern.compile("^[A-Za-z_$][\\w$.]*\\(.*\\);$");
 private static final Pattern TAG = Pattern.compile("^<[A-Za-z][\\w-]*(?:\\s[^<>]*)?/?>.*");
 // A line that is only an absolute path, as in compiler and stack-trace output.
 private static final Pattern PATH_LINE = Pattern.compile("(?m)^\\s*/[\\w.@-]+/[\\w./@:-]+$");
 private static final String[] COMMANDS = {"$ ", "./", "~/", "#!", "adb ", "git ", "npm ", "npx ", "cd ", "sudo ",
  "curl ", "ssh ", "brew ", "pip ", "python ", "python3 ", "java ", "kubectl ", "docker ", "wrangler "};

 static ClipKind of(String value) {
  if (value == null) return text();
  String s = value.strip();
  if (s.isEmpty() || s.length() > 4000) return text();
  boolean singleLine = s.indexOf('\n') < 0;
  if (singleLine) {
   Matcher link = LINK.matcher(s);
   if (link.matches()) {
    String host = link.group(1).toLowerCase(Locale.ROOT);
    return new ClipKind(Type.LINK, host.startsWith("www.") ? host.substring(4) : host, 0);
   }
   Integer color = color(s);
   if (color != null) return new ClipKind(Type.COLOR, null, color);
   if (NUMBER.matcher(s).matches()) {
    int digits = s.replaceAll("\\D", "").length();
    if (digits >= 4 && digits <= 10) return new ClipKind(Type.NUMBER, null, 0);
   }
  }
  if (looksLikeCode(s, singleLine)) return new ClipKind(Type.CODE, null, 0);
  return text();
 }

 private static ClipKind text() { return new ClipKind(Type.TEXT, null, 0); }

 /** What the Text filter shows: every text clip that isn't a link or code (numbers and colours too). */
 boolean plainText() { return type != Type.LINK && type != Type.CODE; }

 static Integer color(String s) {
  Matcher hex = HEX.matcher(s);
  if (hex.matches()) {
   String h = hex.group(1);
   if (h.length() == 3) h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
   long v = Long.parseLong(h, 16);
   return (int) (h.length() == 6 ? 0xFF000000L | v : v);
  }
  Matcher rgb = RGB.matcher(s);
  if (rgb.matches()) {
   int r = Integer.parseInt(rgb.group(1)), g = Integer.parseInt(rgb.group(2)), b = Integer.parseInt(rgb.group(3));
   if (r > 255 || g > 255 || b > 255) return null;
   int a = rgb.group(4) == null ? 255 : Math.round(Float.parseFloat(rgb.group(4)) * 255);
   return (a << 24) | (r << 16) | (g << 8) | b;
  }
  return null;
 }

 private static boolean looksLikeCode(String s, boolean singleLine) {
  String lower = s.toLowerCase(Locale.ROOT);
  for (String prefix : COMMANDS) if (lower.startsWith(prefix)) return true;
  if (PROMPT.matcher(s).find()) return true;
  // An absolute path or path-like command with no prose around it.
  if (singleLine && s.startsWith("/") && s.length() > 3 && s.indexOf("  ") < 0 && s.split(" ").length <= 6) return true;
  if (singleLine) return ASSIGNMENT.matcher(s).matches() || CALL.matcher(s).matches() || TAG.matcher(s).matches();
  int signals = 0;
  for (String token : new String[]{"{", "}", ";\n", "=>", "();", "</", "/>", "=\"", "$(", "&&", "\\\n", "[ERROR]",
   "import ", "def ", "fun ", "const ", "return "})
   if (s.contains(token)) signals++;
  if (PATH_LINE.matcher(s).find()) signals++;
  return signals >= 2;
 }
}
