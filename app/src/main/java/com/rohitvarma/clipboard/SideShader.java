package com.rohitvarma.clipboard;

import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.util.Log;

import androidx.annotation.RequiresApi;

/** The openings no moving view can do: the drawn sheet is bent pixel by pixel on the GPU, so the
 *  glass can pleat, pour, spiral, streak, ripple, arrive as flipping tiles, blow out as a soap
 *  bubble, unroll like a scroll or float in like silk. Two closings are drawn here too: the sheet
 *  lifted away like silk on a breeze, and the sheet melting. Each style is a
 *  {@code warp} that says, for a point on screen, which point of the resting sheet shows there and
 *  how much light falls on it. Around it every style shares the colour split, the streak and the
 *  band of light that crosses the glass. */
@RequiresApi(33)
final class SideShader {
 private static final String HEAD = """
  uniform shader content;
  uniform float2 size;    // The whole window.
  uniform float4 rect;    // The sheet at rest: left, top, right, bottom.
  uniform float2 origin;  // The handle's centre, on the screen edge.
  uniform float side;     // 1 on the right edge, -1 on the left.
  uniform float margin;   // Between the screen edge and the resting sheet.
  uniform float spin;     // Which way a turn swings the sheet out past the edge.
  uniform float p;        // Openness.
  uniform float lag;      // Openness minus the trailing mass.
  uniform float amount;   // The style's strength, 0..1.
  uniform float split;    // Colour split, in pixels.
  uniform float streak;   // Length of the zoom streak from the handle, as a fraction.
  uniform float glint;    // Where the band of light is, in sheet widths from the edge.
  uniform float shine;    // How bright the band is.
  uniform float dp;

  half4 take(float2 at) {
   if (at.x < 0.0 || at.y < 0.0 || at.x >= size.x || at.y >= size.y) return half4(0.0);
   return content.eval(at);
  }
  float sq(float v) { return v * v; }
  """;

 private static final String TAIL = """
  half4 main(float2 xy) {
   float4 w = warp4(xy);
   half4 c;
   if (streak > 0.001) {
    // Taps along the line to the handle, red leading and blue trailing. Each pixel starts its
    // taps at its own offset, which turns sixteen ghost copies into one smooth streak.
    half3 sum = half3(0.0), weight = half3(0.0);
    half alpha = 0.0;
    float start = fract(sin(dot(xy, float2(12.9898, 78.233))) * 43758.5453);
    for (int i = 0; i < 16; i++) {
     float t = (float(i) + start) / 16.0;
     half4 s = take(warp(origin + (xy - origin) * (1.0 + streak * (t - 0.5))).xy);
     half3 k = half3(max(0.0, 1.0 - 2.0 * t), 1.0 - abs(2.0 * t - 1.0), max(0.0, 2.0 * t - 1.0)) + 0.2;
     sum += s.rgb * k; weight += k; alpha += s.a;
    }
    c = half4(sum / weight, alpha / 16.0);
    c.a = max(c.a, max(c.r, max(c.g, c.b)));
   } else {
    c = take(w.xy) * half(w.w);
    if (abs(split) > 0.3) {
     float2 d = float2(split, 0.0);
     half4 a = take(warp(xy + d).xy) * half(w.w), b = take(warp(xy - d).xy) * half(w.w);
     c = half4(a.r, c.g, b.b, max(c.a, max(a.a, b.a)));
    }
   }
   half light = half(w.z);
   c.rgb = light < 0.0 ? c.rgb * (1.0 + light) : mix(c.rgb, half3(c.a), light * 0.6);
   if (shine > 0.001) {
    float along = (side > 0.0 ? rect.z - xy.x : xy.x - rect.x) / (rect.z - rect.x);
    float band = (along + 0.3 * (xy.y - rect.y) / (rect.w - rect.y) - glint) / 0.14;
    c.rgb = min(c.rgb + half3(c.a) * half(shine * exp(-band * band)), half3(1.0));
   }
   return finish(xy, c);
  }
  """;

 /** Most styles only bend; Bubble and Scroll also paint light of their own over the result. */
 private static final String BARE = """
  half4 finish(float2 xy, half4 c) { return c; }
  """;

 /** Most styles keep all their glass; the closings also fade it, in a fourth number. */
 private static final String SOLID = """
  float4 warp4(float2 xy) { return float4(warp(xy), 1.0); }
  """;

 private static final String NOISE = """
  // Dice without sine (Dave Hoskins' hash).
  float hash(float2 q) {
   float3 h = fract(float3(q.xyx) * 0.1031);
   h += dot(h, h.yzx + 33.33);
   return fract((h.x + h.y) * h.z);
  }
  float noise(float2 q) {
   float2 i = floor(q), f = fract(q);
   f = f * f * (3.0 - 2.0 * f);
   return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x), mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
  }
  """;

 /** Silk: the sheet as a light cloth. Its edge by the screen is held; the rest is free, so soft
  *  waves roll across it toward the free edge and lift it a little, and a satin sheen slides over
  *  the folds. Opening, it floats in from the edge and the waves die away as it settles; closing
  *  (Breeze), it is lifted back toward the edge, rippling, and fades. */
 private static final String SILK = """
  // The cloth drawn at xy when it has slid out by slide (0 at rest, the sheet's width when tucked
  // away), with waves of height A whose crests have travelled by phase, raised by rise pixels.
  float4 silk(float2 xy, float slide, float A, float phase, float rise) {
   float W = rect.z - rect.x, H = rect.w - rect.y, mid = 0.5 * (rect.y + rect.w);
   float edge = side > 0.0 ? size.x : 0.0;
   float e = (edge - xy.x) * side - margin + slide;
   // How far across the cloth, 0 at the held edge and 1 at the free one; the free side moves most.
   float u = e / W, v = (xy.y - rect.y) / H;
   float c = clamp(u, 0.0, 1.0), free = c * c * (3.0 - 2.0 * c);
   // Long waves run on a slant, slowly bending along the cloth's height.
   float ph = 6.2832 * (1.1 * u + 0.35 * v - phase) + 0.8 * sin(3.1416 * 1.2 * v + 1.7 * phase);
   float h = A * free * sin(ph), slope = A * free * cos(ph);
   // A crest is nearer you, so it draws a little larger and higher; the cloth bunches into its folds.
   float lift = 1.0 + 0.07 * h;
   float y = mid + (xy.y + rise - mid) / lift - h * 20.0 * dp;
   float x = edge - side * (e - h * 0.09 * W + margin);
   // Satin: slopes toward the light are brighter, with a soft bright band where they face it best.
   float s = slope * 1.4;
   float light = clamp(0.6 * s, -0.32, 0.32) + 0.55 * exp(-(s - 0.55) * (s - 0.55) * 7.0) * min(1.0, A * 3.0);
   return float4(x, y, light, 1.0);
  }
  """;

 private static final String SILK_OPEN = SILK + """
  float4 warp4(float2 xy) {
   float o = clamp(p, 0.0, 1.0);
   // It slides in like Glide (and a touch past on an overshoot); the waves calm as it arrives and
   // slosh again with the trailing mass while it settles.
   float A = amount * (1.0 * (1.0 - smoothstep(0.15, 1.0, o)) + 1.8 * abs(lag));
   return silk(xy, (1.0 - p) * (rect.z - rect.x + margin), A, 1.5 * p - 0.6 * lag, 0.0);
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  """;

 /** Closing: the silk is lifted back toward the edge on a breeze, rippling softly, and fades. */
 private static final String BREEZE = SILK + """
  float4 warp4(float2 xy) {
   float t = clamp(p, 0.0, 1.0), drift = t * t;
   float4 c = silk(xy, drift * 0.75 * (rect.z - rect.x + margin), 0.45 * sin(3.1416 * min(1.0, t * 1.3)) + 0.1 * t,
    -1.4 * t, drift * 70.0 * dp);
   c.w = 1.0 - smoothstep(0.35, 1.0, t);
   return c;
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  """;

 /** Closing: the glass goes soft and sags down off the screen, some columns faster than others. */
 private static final String MELT = NOISE + """
  float4 warp4(float2 xy) {
   float t = clamp(p, 0.0, 1.0);
   // One soft wave across the sheet, so neighbouring columns sag together and words bend, not tear.
   float n = noise(float2(xy.x / (90.0 * dp), 1.3));
   float sag = t * t * (0.45 + 0.9 * n);
   float fall = sag * (size.y - rect.y);
   // The top lags and the bottom runs ahead, so the glass stretches as it falls.
   float H = rect.w - rect.y;
   float top = fall * 0.5, bottom = fall * (1.0 + 0.5 * n);
   float y = rect.y + (xy.y - rect.y - top) * H / (H + bottom - top);
   // Light runs down the fastest columns; the stretched glass thins and dims toward the top.
   float light = clamp((n - 0.5) * sag * 1.4, -0.25, 0.4) - 0.25 * sag * clamp((rect.w - y) / H, 0.0, 1.0);
   return float4(xy.x, y, light, 1.0 - smoothstep(0.72, 1.0, t));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  """;

 /** Ink (a closing): the glass as watercolour dropped in water, its edge a soft, slowly turning
  *  bloom with a pearly rim. Bloom, the opening built on it, was removed (2026-10-25): Rohit felt
  *  something sat on top of the glass as it opened. */
 private static final String WATERCOLOUR = NOISE + """
  // The bloom at xy when it has spread by o (0 nothing, 1 the whole sheet), with an edge as alive as
  // wet (0 still) whose shape drifts with drift: where the glass there comes from, its rim, its alpha.
  float4 bloom(float2 xy, float o, float wet, float drift) {
   float far = max(max(length(rect.xy - origin), length(rect.zw - origin)), max(length(rect.xw - origin), length(rect.zy - origin)));
   float feather = (26.0 + 30.0 * amount) * dp;
   float2 away = xy - origin;
   float d = length(away);
   // Two slow layers of noise turn the circle into a bloom whose lobes drift as it spreads.
   float n = 0.65 * noise(xy / (85.0 * dp) + float2(drift, -0.6 * drift)) + 0.35 * noise(xy / (34.0 * dp) - float2(0.7 * drift, drift));
   float wobble = (n - 0.5) * (70.0 + 80.0 * amount) * dp * wet;
   float r = o * (far + 2.0 * feather + 60.0 * dp * wet) - feather;
   float s = (d + wobble - r) / feather;
   // The pigment gathers just inside the edge, lifted toward you, so the glass there swells a little.
   float rim = exp(-(s - 0.15) * (s - 0.15) * 6.0) * wet;
   // A broad, shallow lens, so words near the edge only lean a little and never smear.
   float swell = exp(-(s - 0.3) * (s - 0.3) * 1.2) * wet;
   float2 at = xy - away / max(d, 1.0) * swell * (3.0 + 5.0 * amount) * dp;
   return float4(at, rim, 1.0 - smoothstep(-0.2, 1.0, s));
  }
  // The pearly colour at the rim, a soft sheen that shifts round the bloom.
  half4 pearl(float2 xy, half4 c, float rim, float drift) {
   float n = noise(xy / (60.0 * dp) + drift);
   float3 film = 0.5 + 0.5 * cos(6.2831 * (1.4 * n + 0.3 * drift + float3(0.0, 0.33, 0.67)));
   return glow(c, mix(float3(1.0), film, 0.55) * rim * (0.16 + 0.16 * amount) * float(c.a));
  }
  """;

 /** Closing: the glass draws back into the handle as a soft watercolour blot. */
 private static final String INK = WATERCOLOUR + """
  float4 inked(float2 xy) {
   float t = clamp(p, 0.0, 1.0);
   // Half eased, half steady, so it starts drawing back at once yet arrives softly.
   float o = 1.0 - mix(t, t * t * (3.0 - 2.0 * t), 0.5);
   float4 b = bloom(xy, o, smoothstep(0.0, 0.25, t), 1.4 * t);
   b.w *= 1.0 - smoothstep(0.8, 1.0, t);
   return b;
  }
  float4 warp4(float2 xy) { float4 b = inked(xy); return float4(b.xy, 0.5 * b.z, b.w); }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) { return pearl(xy, c, inked(xy).z, 1.4 * clamp(p, 0.0, 1.0)); }
  """;

 /** Aurora: a curtain of northern lights sweeps in from the edge. Its front sways in long folds,
  *  trailing streaks of teal and violet light, and the glass settles clear behind it. */
 private static final String AURORA = NOISE + """
  // How far ahead of the curtain's front xy is (negative behind it, in the glass), and the fold there.
  float2 curtain(float2 xy) {
   float o = clamp(p, 0.0, 1.0);
   float W = rect.z - rect.x, feather = 30.0 * dp;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float A = (14.0 + 26.0 * amount) * dp * (1.0 - o * o) + min(abs(lag), 0.3) * 60.0 * dp;
   float k = xy.y / dp;
   float fold = A * (sin(k / 95.0 + 5.0 * o) + 0.5 * sin(k / 41.0 - 7.0 * o + 1.3));
   float front = o * (W + margin + 2.0 * feather + 3.0 * A) - margin - feather - 1.5 * A;
   return float2(e - front - fold, fold);
  }
  float strength() {
   return (0.35 + 0.45 * amount) * (1.0 - smoothstep(0.7, 1.0, clamp(p, 0.0, 1.0))) + min(1.5 * abs(lag), 0.4);
  }
  float4 warp4(float2 xy) {
   float2 c = curtain(xy);
   float s = c.x;
   // The glass just behind the front still sways with the folds.
   float sway = c.y * 0.35 * exp(min(s, 0.0) / (90.0 * dp));
   return float4(xy.x + side * sway, xy.y, 0.0, 1.0 - smoothstep(-30.0 * dp, 0.0, s));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float I = strength();
   if (I < 0.001) return c;
   float s = curtain(xy).x;
   // Light trails behind the front and haloes a little ahead of it.
   float g = s < 0.0 ? exp(s / (70.0 * dp)) : 0.5 * exp(-s / (16.0 * dp));
   if (g < 0.003 || xy.y < rect.y - 40.0 * dp || xy.y > rect.w + 40.0 * dp) return c;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side;
   float rays = 0.45 + 0.55 * noise(float2(e / (160.0 * dp), xy.y / (7.0 * dp) + 3.0 * p));
   float h = (xy.y - rect.y) / (rect.w - rect.y) * 1.3 + 0.6 * p + 0.15 * sin(e / (80.0 * dp));
   float3 teal = float3(0.2, 0.95, 0.72), sky = float3(0.32, 0.62, 1.0), violet = float3(0.72, 0.42, 1.0);
   float w = 0.5 + 0.5 * sin(6.2831 * h);
   float3 col = w < 0.5 ? mix(teal, sky, w * 2.0) : mix(sky, violet, w * 2.0 - 1.0);
   // Fades at the top and bottom of the sheet, like the hem of a real curtain.
   float hem = smoothstep(rect.y - 40.0 * dp, rect.y + 30.0 * dp, xy.y) * (1.0 - smoothstep(rect.w - 30.0 * dp, rect.w + 40.0 * dp, xy.y));
   return glow(c, col * g * rays * I * hem);
  }
  """;

 /** Dawn: a line of warm light runs in from the edge across the sheet's middle, then the glass opens
  *  up and down from it like a horizon at sunrise, its two edges glowing gold until it rests. */
 private static final String DAWN = """
  // The horizon: the sheet's middle, so it opens both ways even from a handle near the top.
  float horizon() { return 0.5 * (rect.y + rect.w); }
  // How far the line has run across (0..1) and how far the glass has opened from it (0..1).
  float2 dawn() {
   float o = clamp(p, 0.0, 1.0), a = clamp(o / 0.35, 0.0, 1.0);
   return float2(1.0 - (1.0 - a) * (1.0 - a), smoothstep(0.22, 1.0, o));
  }
  float4 warp4(float2 xy) {
   float2 d = dawn();
   float W = rect.z - rect.x, hy = horizon(), H = max(hy - rect.y, rect.w - hy), feather = 18.0 * dp;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float reach = d.y * (H + 2.0 * feather) - feather, run = d.x * (W + 2.0 * feather) - feather;
   float alpha = (1.0 - smoothstep(reach - feather, reach, abs(xy.y - hy))) * (1.0 - smoothstep(run - feather, run, e));
   // The opening glass starts a little gathered toward the horizon and relaxes as it opens.
   float s = mix(0.72, 1.0, d.y);
   return float4(xy.x, hy + (xy.y - hy) / s, 0.0, alpha);
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float2 d = dawn();
   float fade = 1.0 - smoothstep(0.75, 1.0, d.y);
   if (fade < 0.001) return c;
   float W = rect.z - rect.x, hy = horizon(), H = max(hy - rect.y, rect.w - hy), feather = 18.0 * dp;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float run = d.x * (W + 2.0 * feather) - feather, reach = d.y * (H + 2.0 * feather) - feather;
   if (e > run + 60.0 * dp || abs(xy.y - hy) > reach + 80.0 * dp) return c;
   float dy = abs(xy.y - hy);
   // The line: a bright core in a soft rose haze, brightest at its running tip, fading as the glass opens.
   float along = 1.0 - smoothstep(run - 10.0 * dp, run + 24.0 * dp, e);
   float tip = exp(-sq((e - run) / (26.0 * dp)));
   float line = (exp(-dy / (2.5 * dp)) + 0.45 * exp(-dy / (16.0 * dp))) * (along + 0.8 * tip) * (1.0 - smoothstep(0.0, 0.55, d.y));
   // The two opening edges carry the light up and down.
   float edge = exp(-sq((dy - reach) / (12.0 * dp))) * smoothstep(0.0, 0.08, d.y) * (1.0 - smoothstep(-20.0 * dp, 30.0 * dp, e - run));
   float3 gold = float3(1.0, 0.86, 0.58), rose = float3(1.0, 0.5, 0.56);
   float3 col = mix(rose, gold, exp(-dy / (9.0 * dp)) * 0.8 + 0.2 * edge);
   return glow(c, col * (line + 0.7 * edge) * fade * (0.55 + 0.45 * amount));
  }
  """;

 /** Prism: a slanted front sweeps in from the edge with a thin rainbow along it, and the glass just
  *  behind it is split softly into its colours, like light through a prism, clearing as it rests. */
 private static final String PRISM = """
  float front(float2 xy) {
   float o = clamp(p, 0.0, 1.0);
   float W = rect.z - rect.x, H = rect.w - rect.y, feather = 24.0 * dp, T = 0.12 * H;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float f = o * (W + margin + 2.0 * feather + 2.0 * T) - margin - feather - T;
   return e - f - (xy.y - 0.5 * (rect.y + rect.w)) * 0.24;
  }
  float4 warp4(float2 xy) { return float4(xy, 0.0, 1.0 - smoothstep(-24.0 * dp, 0.0, front(xy))); }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float k = (0.5 + 0.5 * amount) * (1.0 - smoothstep(0.72, 1.0, clamp(p, 0.0, 1.0))) + min(abs(lag) * 1.5, 0.3);
   if (k < 0.001 || xy.y < rect.y - 40.0 * dp || xy.y > rect.w + 40.0 * dp) return c;
   float s = front(xy);
   if (s < -260.0 * dp || s > 60.0 * dp) return c;
   // Behind the front the colours part, red leading and blue trailing, and close up further back.
   // Only a faint fringe, right at the front: a wider split doubled the words (Rohit dislikes glitchy looks).
   float disp = 2.5 * dp * k * exp(min(s, 0.0) / (22.0 * dp));
   if (disp > 0.3) {
    float2 dv = float2(side * disp, 0.0);
    half4 a = take(xy + dv) * half(warp4(xy + dv).w), b = take(xy - dv) * half(warp4(xy - dv).w);
    c = half4(a.r, c.g, b.b, max(c.a, max(a.a, b.a)));
   }
   // The rainbow rides just inside the front.
   float t = clamp((s + 34.0 * dp) / (40.0 * dp), 0.0, 1.0);
   float3 spectrum = 0.5 + 0.5 * cos(6.2832 * (0.8 * t + float3(0.0, 0.33, 0.67)));
   float band = exp(-sq((s + 14.0 * dp) / (15.0 * dp)));
   float hem = smoothstep(rect.y - 30.0 * dp, rect.y + 20.0 * dp, xy.y) * (1.0 - smoothstep(rect.w - 20.0 * dp, rect.w + 30.0 * dp, xy.y));
   // A soft wash of the same colours trails the front, like light still passing through the glass.
   float wash = s < 0.0 ? 0.16 * exp(s / (60.0 * dp)) * float(c.a) : 0.0;
   float3 tint = 0.5 + 0.5 * cos(6.2832 * (0.45 + s / (220.0 * dp) + float3(0.0, 0.33, 0.67)));
   return glow(c, (spectrum * band * 0.7 + tint * wash) * k * hem);
  }
  """;

 /** Halo: a neon line traces the sheet's outline from the handle, up and down at once, meeting on
  *  the far side; then the glass fills in from the outline toward the middle, and the line fades. */
 private static final String HALO = """
  float rounded(float2 q, float2 half_, float r) {
   float2 d = abs(q) - half_ + r;
   return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - r;
  }
  // How far along the outline, from the handle's point, the outline point nearest xy is.
  float trail(float2 xy) {
   float W = rect.z - rect.x, top = rect.y, bot = rect.w;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float hy = clamp(origin.y, top, bot);
   float dn = abs(e), dt = abs(xy.y - top), db = abs(bot - xy.y), df = abs(W - e);
   float m = min(min(dn, df), min(dt, db));
   if (m == dn) return abs(xy.y - hy);
   if (m == dt) return (hy - top) + clamp(e, 0.0, W);
   if (m == db) return (bot - hy) + clamp(e, 0.0, W);
   return min((hy - top) + W + (xy.y - top), (bot - hy) + W + (bot - xy.y));
  }
  // The outline drawn so far (0..1) and the fill (0..1).
  float2 halo() {
   float o = clamp(p, 0.0, 1.0), a = clamp(o / 0.5, 0.0, 1.0);
   return float2(1.0 - (1.0 - a) * (1.0 - a), smoothstep(0.3, 1.0, o));
  }
  float edgeDistance(float2 xy) {
   float2 mid = 0.5 * (rect.xy + rect.zw), half_ = 0.5 * (rect.zw - rect.xy);
   return rounded(xy - mid, half_, 32.0 * dp);
  }
  // The glass glows in from the outline toward the middle as one soft gradient; a sharper fill edge
  // left a hard-cornered hole shrinking in the middle.
  float4 warp4(float2 xy) {
   float inset = 0.5 * min(rect.z - rect.x, rect.w - rect.y);
   float depth = clamp(-edgeDistance(xy) / inset, 0.0, 1.0);
   return float4(xy, 0.0, smoothstep(0.0, 1.0, 2.0 * halo().y - depth));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float2 h = halo();
   float o = clamp(p, 0.0, 1.0);
   float I = (0.6 + 0.4 * amount) * (1.0 - smoothstep(0.62, 1.0, o)) + min(abs(lag), 0.3);
   if (I < 0.001) return c;
   float sd = edgeDistance(xy);
   if (abs(sd) > 50.0 * dp) return c;
   float W = rect.z - rect.x, H = rect.w - rect.y;
   float d = trail(xy), P = h.x * (W + H + 20.0 * dp);
   float drawn = 1.0 - smoothstep(P - 16.0 * dp, P, d);
   float line = exp(-abs(sd) / (2.0 * dp)) + 0.4 * exp(-abs(sd) / (12.0 * dp));
   // A brighter head where the line is being drawn.
   float head = exp(-max(P - d, 0.0) / (36.0 * dp)) * (1.0 - h.x * h.x);
   float t = d / (W + H);
   float3 col = t < 0.5 ? mix(float3(0.45, 0.9, 1.0), float3(0.72, 0.52, 1.0), t * 2.0) : mix(float3(0.72, 0.52, 1.0), float3(1.0, 0.56, 0.82), t * 2.0 - 1.0);
   return glow(c, col * line * drawn * (0.8 + 1.2 * head) * I);
  }
  """;

 /** Tide (a closing): water light. Lagoon, the opening built on it, was removed (2026-10-25: Rohit
  *  disliked the caustic markings over the clips). Caustics are the bright web a sunlit pool throws on its floor: two
  *  slow noises drifting against each other, bright where they meet. */
 private static final String WATER = NOISE + """
  float caustic(float2 xy, float t) {
   float2 q = xy / (46.0 * dp);
   float v = noise(q + float2(0.6 * t, 0.9 * t)) - noise(q * 1.6 + float2(4.0 - 0.8 * t, 1.0 + 0.5 * t));
   return exp(-v * v * 90.0);
  }
  // The water's gentle refraction: a slow, smooth sway of where the glass is seen. Built from
  // sines: the same sway from noise drew nothing at all on Rohit's Pixel (fine on the emulator).
  float2 sway(float2 xy, float t) {
   float2 q = xy / (120.0 * dp);
   float a = sin(1.7 * q.y + 2.0 * t + sin(1.3 * q.x));
   float b = sin(1.9 * q.x - 1.6 * t + sin(1.1 * q.y + 0.7));
   return 0.5 * float2(a, b);
  }
  half4 sunlit(half4 c, float light) {
   return glow(c, float3(0.62, 0.93, 1.0) * light * float(c.a));
  }
  """;

 /** Closing: the glass is drawn back to the edge like a receding wave, a soft line of foam along its front. */
 private static final String TIDE = WATER + """
  // How far ahead of the wave's front xy is (negative in the glass), and how far it has drawn back.
  float2 tide(float2 xy) {
   float t = clamp(p, 0.0, 1.0), go = t * t * (3.0 - 2.0 * t);
   float W = rect.z - rect.x, feather = 26.0 * dp, A = (10.0 + 12.0 * amount) * dp;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float k = xy.y / dp;
   float wave = A * (sin(k / 70.0 + 6.0 * t) + 0.5 * sin(k / 29.0 - 9.0 * t)) * smoothstep(0.0, 0.15, t);
   float front = (1.0 - go) * (W + margin + 2.0 * feather + 2.0 * A) - margin - feather - A;
   return float2(e - front - wave, W - front);
  }
  float4 warp4(float2 xy) {
   float2 d = tide(xy);
   float t = clamp(p, 0.0, 1.0);
   // The glass is carried part of the way with the water, so it slides back as well as uncovers.
   float pull = 0.35 * max(d.y, 0.0);
   float2 at = xy + sway(xy, 1.5 * t) * 6.0 * dp * smoothstep(0.0, 0.3, t);
   return float4(at.x - side * pull, at.y, 0.0, 1.0 - smoothstep(-26.0 * dp, 0.0, d.x));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float t = clamp(p, 0.0, 1.0);
   if (t < 0.001 || xy.y < rect.y - 30.0 * dp || xy.y > rect.w + 30.0 * dp) return c;
   float s = tide(xy).x / (12.0 * dp);
   // Foam only rides on glass, never in the air past the sheet.
   float foam = exp(-(s + 0.8) * (s + 0.8)) * (0.55 + 0.45 * noise(xy / (7.0 * dp) + 3.0 * t)) * smoothstep(0.0, 0.25, float(c.a));
   float wet = caustic(xy, 1.5 * t) * 0.3 * smoothstep(0.0, 0.25, t) * float(c.a);
   float hem = smoothstep(rect.y - 30.0 * dp, rect.y + 20.0 * dp, xy.y) * (1.0 - smoothstep(rect.w - 20.0 * dp, rect.w + 30.0 * dp, xy.y));
   return glow(c, float3(0.9, 0.97, 1.0) * foam * (0.35 + 0.25 * amount) * hem + float3(0.62, 0.93, 1.0) * wet);
  }
  """;

 /** Closing: the glass turns to soft haze and evaporates, the free edge first, rising as it goes. */
 private static final String MIST = NOISE + """
  float4 warp4(float2 xy) {
   float t = clamp(p, 0.0, 1.0);
   float W = rect.z - rect.x;
   float u = clamp((((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin) / W, 0.0, 1.0);
   // Only broad, slow clouds and wide soft edges, so it thins like breath on glass rather than tearing.
   float n = 0.7 * noise(xy / (110.0 * dp) + float2(0.0, 0.8 * t)) + 0.3 * noise(xy / (48.0 * dp) - 0.6 * t);
   float k = 0.5 * n + 0.5 * (1.0 - u);
   float gone = 1.7 * t - 0.45;
   float haze = (1.0 - smoothstep(gone, gone + 0.7, k)) * smoothstep(0.0, 0.25, t);
   // The whole sheet lifts together, so words never bend.
   return float4(xy.x, xy.y + t * t * 40.0 * dp, 0.5 * haze, smoothstep(gone, gone + 0.4, k));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  """;

 /** Pour: the glass fills from the bottom like water poured into a glass, a bright water line
  *  rising, tilted toward the edge it pours from and rippling softly, then level and gone at rest.
  *  Drain (a closing) lets it run out. Only the rows just under the line lift a little. */
 private static final String WATERLINE = """
  // The water line's height on screen at xy, for a fill of o (0 empty, 1 full) and a slosh.
  float line(float2 xy, float o, float slosh) {
   float W = rect.z - rect.x, H = rect.w - rect.y;
   float e = ((side > 0.0 ? size.x : 0.0) - xy.x) * side - margin;
   float A = (6.0 + 8.0 * amount) * dp;
   float tilt = (0.08 + 0.08 * amount) * sin(3.1416 * clamp(o, 0.0, 1.0)) + clamp(slosh, -0.3, 0.3) * 0.5;
   float ripple = A * (0.65 * sin(e / (60.0 * dp) - 7.0 * o) + 0.35 * sin(e / (27.0 * dp) + 11.0 * o)) * sin(3.1416 * clamp(o, 0.0, 1.0));
   float level = rect.w + 2.0 * A + 4.0 * dp - o * (H + 4.0 * A + 8.0 * dp);
   return level - tilt * (0.5 * W - e) + ripple;
  }
  float4 water(float2 xy, float o, float slosh) {
   float d = xy.y - line(xy, o, slosh);
   float calm = 1.0 - smoothstep(0.85, 1.0, o);
   float lift = (4.0 + 5.0 * amount) * dp * exp(-max(d, 0.0) / (26.0 * dp)) * calm;
   return float4(xy.x, xy.y - lift, 0.0, smoothstep(-1.2 * dp, 1.2 * dp, d));
  }
  half4 waterGlow(float2 xy, half4 c, float o, float slosh, float bright) {
   if (bright < 0.001 || xy.x < rect.x - 4.0 * dp || xy.x > rect.z + 4.0 * dp) return c;
   float d = xy.y - line(xy, o, slosh);
   if (d < -30.0 * dp || d > 120.0 * dp) return c;
   // A bright line with a soft glow down into the water and a little halo above it.
   float g = exp(-sq(d / (2.0 * dp))) + 0.35 * exp(-max(d, 0.0) / (24.0 * dp)) * step(0.0, d) + 0.25 * exp(min(d, 0.0) / (7.0 * dp)) * step(d, 0.0);
   float hem = smoothstep(rect.x - 4.0 * dp, rect.x + 14.0 * dp, xy.x) * (1.0 - smoothstep(rect.z - 14.0 * dp, rect.z + 4.0 * dp, xy.x));
   return glow(c, float3(0.74, 0.95, 1.0) * g * hem * bright);
  }
  """;

 private static final String POUR = WATERLINE + """
  float4 warp4(float2 xy) { return water(xy, clamp(p, 0.0, 1.0), lag); }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float o = clamp(p, 0.0, 1.0);
   return waterGlow(xy, c, o, lag, (0.5 + 0.4 * amount) * (1.0 - smoothstep(0.82, 1.0, o)) * smoothstep(0.0, 0.04, o));
  }
  """;

 /** Closing: the water runs out, its line falling through the glass. */
 private static final String DRAIN = WATERLINE + """
  float drained() { float t = clamp(p, 0.0, 1.0); return 1.0 - t * t * (3.0 - 2.0 * t); }
  float4 warp4(float2 xy) { return water(xy, drained(), 0.0); }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float t = clamp(p, 0.0, 1.0);
   return waterGlow(xy, c, drained(), 0.0, (0.5 + 0.4 * amount) * smoothstep(0.0, 0.12, t) * (1.0 - smoothstep(0.88, 1.0, t)));
  }
  """;

 /** Beacon: a lighthouse beam sweeps round from the handle, top to bottom, and the glass is lit
  *  into being where it has passed, drawn round a little with the beam. Sweep (a closing) turns
  *  the beam back up and the glass goes out behind it. */
 private static final String BEAM = """
  // Angle round the handle: 0 straight up the edge, a quarter turn straight in, a half turn down.
  float turn(float2 v) { return atan(-side * v.x, -v.y); }
  // The first and last angles the resting sheet covers, seen from the handle.
  float2 span() {
   float a = turn(rect.xy - origin), b = turn(rect.zy - origin), c = turn(rect.xw - origin), d = turn(rect.zw - origin);
   return float2(max(min(min(a, b), min(c, d)), 0.0) - 0.2, min(max(max(a, b), max(c, d)), 3.1416) + 0.2);
  }
  // How far behind the beam xy is, in pixels along its arc (positive once the beam has passed).
  float behind(float2 xy, float beam) {
   float2 v = xy - origin;
   return (beam - turn(v)) * max(length(v), 1.0);
  }
  float4 lit(float2 xy, float beam, float carry) {
   // The glass is carried round with the beam and eases back into place as the beam goes on.
   float a = -side * carry, c = cos(a), s = sin(a);
   float2 v = xy - origin;
   float2 at = origin + float2(v.x * c - v.y * s, v.x * s + v.y * c);
   return float4(at, 0.0, smoothstep(-12.0 * dp, 50.0 * dp, behind(xy, beam)));
  }
  half4 beamLight(float2 xy, half4 c, float beam, float bright) {
   if (bright < 0.001) return c;
   float s = behind(xy, beam);
   if (s < -40.0 * dp || s > 260.0 * dp) return c;
   float r = length(xy - origin);
   // A bright core along the beam, a warm wash trailing it on the glass and a faint halo ahead.
   // Wide and soft: a thin hard line read as a cut through the glass.
   float core = 0.6 * exp(-sq(s / (9.0 * dp)));
   float wash = 0.4 * exp(-max(s, 0.0) / (70.0 * dp)) * step(0.0, s) * float(c.a);
   float halo = 0.3 * exp(min(s, 0.0) / (22.0 * dp)) * step(s, 0.0);
   float inside = smoothstep(rect.y - 16.0 * dp, rect.y + 8.0 * dp, xy.y) * (1.0 - smoothstep(rect.w - 8.0 * dp, rect.w + 16.0 * dp, xy.y))
    * smoothstep(rect.x - 16.0 * dp, rect.x + 8.0 * dp, xy.x) * (1.0 - smoothstep(rect.z - 8.0 * dp, rect.z + 16.0 * dp, xy.x));
   float fall = 0.65 + 0.35 * exp(-r / (420.0 * dp));
   float3 warm = mix(float3(1.0, 0.82, 0.55), float3(1.0, 0.97, 0.9), core);
   return glow(c, warm * (core + wash + halo) * inside * fall * bright);
  }
  """;

 private static final String BEACON = BEAM + """
  float sweep() { float2 a = span(); float o = clamp(p, 0.0, 1.0); return mix(a.x, a.y, 1.0 - sq(1.0 - o)); }
  float4 warp4(float2 xy) {
   float2 a = span();
   return lit(xy, sweep(), (a.y - sweep()) * (0.03 + 0.04 * amount) - 0.2 * lag);
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float o = clamp(p, 0.0, 1.0);
   return beamLight(xy, c, sweep(), (0.55 + 0.45 * amount) * (1.0 - smoothstep(0.8, 1.0, o)) * smoothstep(0.0, 0.03, o));
  }
  """;

 /** Closing: the beam turns back up to the handle and the glass goes out behind it. */
 private static final String SWEEP = BEAM + """
  float sweep() { float2 a = span(); float t = clamp(p, 0.0, 1.0); return mix(a.y, a.x, t * t * (3.0 - 2.0 * t)); }
  float4 warp4(float2 xy) { return lit(xy, sweep(), 0.0); }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  half4 finish(float2 xy, half4 c) {
   float t = clamp(p, 0.0, 1.0);
   return beamLight(xy, c, sweep(), (0.55 + 0.45 * amount) * smoothstep(0.0, 0.1, t) * (1.0 - smoothstep(0.85, 1.0, t)));
  }
  """;

 /** Focus: the sheet arrives a little larger, soft and glowing, out of focus, and draws back into
  *  sharp focus as it settles, like a camera lens finding it. The blur is added around this by
  *  SideMotion; here the glass grows, glows and fades in. */
 private static final String FOCUS = """
  float4 warp4(float2 xy) {
   float o = clamp(p, 0.0, 1.0);
   float2 mid = 0.5 * (rect.xy + rect.zw);
   float k = 1.0 + (0.06 + 0.08 * amount) * sq(1.0 - o) - 0.05 * max(p - 1.0, 0.0) + 0.06 * clamp(lag, -0.3, 0.3);
   return float4(mid + (xy - mid) / k, 0.5 * (1.0 - o), smoothstep(0.0, 0.45, o));
  }
  float3 warp(float2 xy) { return warp4(xy).xyz; }
  """;

 /** Light added on top of the glass: premultiplied, so where there is no glass it glows on its own. */
 private static final String ADD = """
  half4 glow(half4 c, float3 add) {
   c.rgb = min(c.rgb + half3(add), half3(1.0));
   c.a = max(c.a, max(c.r, max(c.g, c.b)));
   return c;
  }
  """;

 /** The sheet is moved by its views; only the shared light and colour are added. */
 private static final String PLAIN = """
  float3 warp(float2 xy) { return float3(xy, 0.0); }
  """;

 private static final String FOLD = """
  float3 warp(float2 xy) {
   float width = rect.z - rect.x;
   float edge = side > 0.0 ? size.x : 0.0;
   float c = max(p, 0.002);
   // The sine of each pleat's angle; an overshoot bends the pleats the other way.
   float s = p > 1.0 ? -(p - 1.0) * 2.5 : sqrt(1.0 - c * c);
   float from = (edge - xy.x) * side / c;
   float f = (from - margin) / width * 4.0;
   float k = floor(f), t = f - k;
   float facing = mod(k, 2.0) < 0.5 ? 1.0 : -1.0;
   // Valleys sit further away, so they draw smaller.
   float depth = (facing > 0.0 ? t : 1.0 - t) * s;
   float mid = (rect.y + rect.w) * 0.5;
   float y = mid + (xy.y - mid) / (1.0 - 0.1 * amount * depth);
   float crease = (1.0 - smoothstep(0.0, 2.0 * dp, min(t, 1.0 - t) * width / 4.0)) * abs(s);
   return float3(edge - side * from, y, amount * (0.6 * facing * s - 0.35 * crease));
  }
  """;

 private static final String LIQUID = """
  float3 warp(float2 xy) {
   float edge = side > 0.0 ? size.x : 0.0;
   float e = (edge - xy.x) * side;
   float d = (xy.y - origin.y) / (rect.w - rect.y);
   float near = exp(-d * d * 5.0);
   float open = clamp(p, 0.0, 1.0);
   // Rows beside the handle stay under the finger; the rest hangs back, then sloshes level.
   float pull = amount * (1.9 * open * (1.0 - open) + 1.6 * lag);
   float q = p - (1.0 - near) * pull;
   float from = q <= 1.0 ? e + (1.0 - q) * (rect.z - rect.x + margin) : e / q;
   // The bulge's flanks catch the light.
   return float3(edge - side * from, xy.y, clamp(5.0 * d * near * pull, -0.3, 0.3));
  }
  """;

 private static final String VORTEX = """
  float3 warp(float2 xy) {
   float s = p > 1.0 ? 1.0 + (p - 1.0) * 0.5 : max(p, 0.002);
   float2 q = (xy - origin) / s;
   float reach = length(float2(rect.z - rect.x + margin, rect.w - rect.y));
   // The far end of the sheet trails further round, like the arm of a spiral.
   float turn = spin * amount * 2.8 * (1.0 - p) * (0.4 + 0.6 * clamp(length(q) / reach, 0.0, 1.0));
   float cs = cos(turn), sn = sin(turn);
   return float3(origin + float2(q.x * cs - q.y * sn, q.x * sn + q.y * cs), 0.0);
  }
  """;

 private static final String WARP = """
  float3 warp(float2 xy) {
   return float3(xy.x - side * (1.0 - p) * (rect.z - rect.x + margin), xy.y, 0.0);
  }
  """;

 private static final String RIPPLE = """
  float3 warp(float2 xy) {
   float2 away = xy - origin;
   float r = max(length(away), 1.0);
   float swell = amount * (0.45 * (1.0 - clamp(p, 0.0, 1.0)) + 1.5 * lag) * exp(-r / (900.0 * dp));
   // Rings run out from the handle as the sheet opens and slosh back as it settles.
   float phase = r / (20.0 * dp) - p * 15.0;
   float2 at = xy + away / r * sin(phase) * swell * 30.0 * dp;
   return float3(at.x - side * (1.0 - p) * (rect.z - rect.x + margin), at.y, clamp(cos(phase) * swell, -0.35, 0.35));
  }
  """;

 private static final String TILES = """
  float3 warp(float2 xy) {
   float width = rect.z - rect.x, height = rect.w - rect.y;
   // An overshoot swells the whole mosaic a touch.
   float2 mid = (rect.xy + rect.zw) * 0.5;
   xy = mid + (xy - mid) / (1.0 + max(p - 1.0, 0.0) * 0.6);
   float cell = width / 5.0;
   float2 id = floor((xy - rect.xy) / cell);
   float2 centre = rect.xy + (id + 0.5) * cell;
   // Each tile waits for the wave spreading from the handle, with a little luck of its own.
   float wait = length((centre - origin) / float2(width + margin, 1.2 * height));
   float luck = fract(sin(dot(id, float2(12.9898, 78.233))) * 43758.5453);
   float q = clamp((p * 2.0 - wait - 0.12 * luck) / 0.5, 0.0, 1.0);
   float flip = (1.0 - q) * 1.5708;
   float c = max(cos(flip), 0.001), s = sin(flip);
   float2 local = (xy - centre) / (1.0 - 0.3 * amount * s);
   // Neighbours turn about different axes; the far side of a turning tile draws smaller.
   if (mod(id.x + id.y, 2.0) < 0.5) {
    local.x /= c;
    local.y /= 1.0 + 0.5 * amount * s * local.x / cell;
   } else {
    local.y /= c;
    local.x /= 1.0 + 0.5 * amount * s * local.y / cell;
   }
   if (abs(local.x) > cell * 0.5 || abs(local.y) > cell * 0.5) return float3(-1.0, -1.0, 0.0);
   // A turning tile catches the light; some catch more than others.
   return float3(centre + local, amount * 0.6 * sin(flip * 2.0) * luck);
  }
  """;

 private static final String BUBBLE = """
  // Where the bubble comes to rest on the sheet: level with the handle, as far as the sheet allows.
  float2 settled() {
   float reach = 0.5 * (rect.z - rect.x), lo = rect.y + reach, hi = rect.w - reach;
   return float2((rect.x + rect.z) * 0.5, hi < lo ? (rect.y + rect.w) * 0.5 : clamp(origin.y, lo, hi));
  }
  // The bubble's centre and radius, and how far it has popped (0 to 1). Popping, it splashes out
  // into a disc that grows until it covers the whole sheet.
  float4 bubble() {
   float o = clamp(p, 0.0, 1.0);
   float2 rest = settled();
   float R = max(0.5 * o * (rect.z - rect.x + margin), 2.0);
   float2 c = float2((side > 0.0 ? size.x : 0.0) - side * R, mix(origin.y, rest.y, smoothstep(0.1, 0.75, o)));
   float m = smoothstep(0.55, 0.97, o);
   float far = max(max(length(rect.xy - rest), length(rect.zw - rest)), max(length(rect.xw - rest), length(rect.zy - rest))) + 4.0 * dp;
   return float4(mix(c, rest, m), mix(R, far, m * (2.0 - m)), m);
  }
  // A point in the bubble, 1 at its skin. The skin stretches along the pull and wobbles as it lands.
  float2 membrane(float2 xy, float4 b) {
   float wob = clamp(lag * 2.0, -0.4, 0.4) * amount * (1.0 - 0.5 * b.w);
   return (xy - b.xy) / (b.z * float2(1.0 + 0.35 * wob, 1.0 - 0.25 * wob));
  }
  float2 swollen(float2 xy, float4 b) { return b.xy + (xy - b.xy) / (1.0 + max(p - 1.0, 0.0) * 0.5); }

  float3 warp(float2 xy) {
   float4 b = bubble();
   float m = b.w;
   xy = swollen(xy, b);
   float2 local = membrane(xy, b);
   float rho = length(local);
   if (m < 0.999 && rho > 1.0) return float3(-1.0, -1.0, 0.0);
   // The whole sheet shrunk inside the ball, magnified in the middle and crowded at the skin.
   float f = rho <= 1.0 ? asin(rho) / 1.5708 : rho;
   float lens = mix(rho > 0.0001 ? f / rho : 0.6366, 1.0, m);
   float2 away = xy - b.xy;
   float bubbleR = max(0.5 * clamp(p, 0.0, 1.0) * (rect.z - rect.x + margin), 2.0);
   float2 at = settled() + away * mix(0.5 * (rect.z - rect.x) / bubbleR, 1.0, m) * lens;
   // The pop sends rings through the glass that slosh out as it settles.
   float r = max(length(away), 1.0);
   at += away / r * sin(r / (16.0 * dp) - p * 24.0) * clamp(lag, -0.3, 0.3) * m * amount * 40.0 * dp * exp(-r / (600.0 * dp));
   return float3(at, -(1.0 - m) * 0.35 * pow(min(rho, 1.0), 6.0));
  }

  half4 finish(float2 xy, half4 c) {
   float4 b = bubble();
   float m = b.w;
   if (m >= 0.999) return c;
   xy = swollen(xy, b);
   float2 local = membrane(xy, b);
   float rho = length(local), ang = atan(local.y, local.x);
   // Soap film: bands of colour that swirl round the ball, strongest at its skin.
   float t = rho * 1.4 + 0.35 * sin(3.0 * ang + 6.0 * p) + 0.25 * sin(5.0 * ang - 7.0 * rho + 10.0 * p) + 2.0 * p;
   float3 film = 0.5 + 0.5 * cos(6.2831 * (t + float3(0.0, 0.33, 0.67)));
   float inside = clamp((1.0 - rho) * b.z, 0.0, 1.0) * (1.0 - m);
   float3 add = film * (0.1 + 0.8 * pow(rho, 5.0)) * (0.45 + 0.55 * amount) * inside;
   // A window's reflection up top and a small bounce of light below.
   float2 h1 = local - float2(-0.38, -0.42), h2 = local - float2(0.42, 0.5);
   add += (exp(-dot(h1, h1) * 14.0) * 0.8 + exp(-dot(h2, h2) * 70.0) * 0.4) * inside;
   // As it pops, a ring of colour rides the splash out across the glass.
   float d = (length(xy - b.xy) - b.z) / (16.0 * dp);
   add += film * exp(-d * d) * sin(m * 3.14159) * (0.4 + 0.6 * amount) * float(c.a);
   return glow(c, add);
  }
  """;

 private static final String SCROLL = """
  // Where the glass at xy comes from, its light and its gloss. Where there is no glass, x is -1 and z
  // says how far ahead of the roll's middle the point is, in roll radii, for its shadow.
  float4 rolled(float2 xy) {
   float W = rect.z - rect.x, o = clamp(p, 0.0, 1.0);
   float edge = side > 0.0 ? size.x : 0.0;
   float R0 = (24.0 + 40.0 * amount) * dp;
   // The roll comes on from past the edge and travels in, laying the glass flat behind it. It thins
   // as it runs out of glass and is gone exactly at rest.
   float axis = o * (W + 1.5708 * R0) - 1.5708 * R0;
   float R = max(min(R0 * mix(0.6, 1.0, sqrt(1.0 - o)), (W - axis) * 0.5), 0.0);
   float e = (edge - xy.x) * side - margin;
   float s = e - axis;
   float mid = (rect.y + rect.w) * 0.5;
   if (R > 0.5 && abs(s) < R) {
    // The glass runs up over the roll the way it reads and comes down flat behind it, so the roll
    // carries the next stretch of the sheet, crowded where it turns away.
    float phi = 3.14159265 - asin(s / R);
    float u = axis - R + R * (asin(s / R) + 1.5708);
    if (u >= 0.0 && u <= W) {
     float face = -cos(phi);
     float2 normal = float2(sin(phi), face);
     float spec = pow(max(dot(normal, float2(-0.33, 0.944)), 0.0), 40.0);
     // Nearer the eye, so it draws a little taller.
     float lift = 1.0 + (1.0 + face) * R / (1300.0 * dp);
     return float4(edge - side * (u + margin), mid + (xy.y - mid) / lift, -0.55 * (1.0 - face) + 0.12 * face, spec);
    }
   }
   if (s > -R) return float4(-1.0, -1.0, R > 0.5 ? s / R : 9.0, 0.0);
   // The flat glass is shaded just behind the roll.
   return float4(xy, R > 0.5 ? -0.4 * exp((s + R) / (0.8 * R)) : 0.0, 0.0);
  }

  float3 warp(float2 xy) { return rolled(xy).xyz; }

  half4 finish(float2 xy, half4 c) {
   float4 r = rolled(xy);
   if (r.w > 0.0) return glow(c, float3(r.w * (0.45 + 0.4 * amount) * smoothstep(0.0, 0.1, float(c.a))));
   // The roll casts a soft shadow on whatever lies ahead of it.
   if (r.x < 0.0 && r.z > 0.6 && r.z < 1.7 && xy.y > rect.y && xy.y < rect.w) {
    half a = half(0.32 * smoothstep(0.6, 1.0, r.z) * (1.0 - smoothstep(1.0, 1.7, r.z)));
    c += half4(0.0, 0.0, 0.0, a * (1.0 - c.a));
   }
   return c;
  }
  """;

 /** The styles drawn here rather than by moving views. */
 static boolean draws(String style) { return source(style) != null; }

 private static String source(String style) {
  switch (style) {
   case "fold": return FOLD;
   case "liquid": return LIQUID;
   case "vortex": return VORTEX;
   case "warp": return WARP;
   case "ripple": return RIPPLE;
   case "tiles": return TILES;
   case "bubble": return BUBBLE;
   case "scroll": return SCROLL;
   case "silk": return SILK_OPEN;
   case "aurora": return AURORA;
   case "dawn": return DAWN;
   case "prism": return PRISM;
   case "halo": return HALO;
   case "pour": return POUR;
   case "beacon": return BEACON;
   case "focus": return FOCUS;
   // Closings.
   case "drain": return DRAIN;
   case "sweep": return SWEEP;
   case "breeze": return BREEZE;
   case "melt": return MELT;
   case "ink": return INK;
   case "mist": return MIST;
   case "tide": return TIDE;
   default: return null;
  }
 }

 /** The shader for a style, or the plain one for a style its views move; null if the GPU refuses it. */
 static SideShader create(String style) {
  String warp = source(style);
  String body = warp == null ? PLAIN : warp;
  try {
   return new SideShader(new RuntimeShader(HEAD + ADD + body + (body.contains("half4 finish(") ? "" : BARE)
    + (body.contains("float4 warp4(") ? "" : SOLID) + TAIL));
  } catch (RuntimeException e) {
   Log.w("ClipPanel", "side shader " + style + " unavailable", e);
   return null;
  }
 }

 private final RuntimeShader shader;

 private SideShader(RuntimeShader shader) { this.shader = shader; }

 /** Fixed for one opening: the window's size, the resting sheet and the handle, in the window's pixels. */
 void place(float width, float height, RectF sheet, float handleY, boolean left, float density) {
  shader.setFloatUniform("size", width, height);
  shader.setFloatUniform("rect", sheet.left, sheet.top, sheet.right, sheet.bottom);
  shader.setFloatUniform("origin", left ? 0f : width, handleY);
  shader.setFloatUniform("side", left ? -1f : 1f);
  shader.setFloatUniform("margin", left ? sheet.left : width - sheet.right);
  shader.setFloatUniform("spin", (left ? -1f : 1f) * (sheet.centerY() >= handleY ? 1f : -1f));
  shader.setFloatUniform("dp", density);
 }

 /** One frame of the opening. */
 RenderEffect frame(float p, float lag, float amount, float split, float streak, float glint, float shine) {
  shader.setFloatUniform("p", p);
  shader.setFloatUniform("lag", lag);
  shader.setFloatUniform("amount", amount);
  shader.setFloatUniform("split", split);
  shader.setFloatUniform("streak", streak);
  shader.setFloatUniform("glint", glint);
  shader.setFloatUniform("shine", shine);
  return RenderEffect.createRuntimeShaderEffect(shader, "content");
 }
}
