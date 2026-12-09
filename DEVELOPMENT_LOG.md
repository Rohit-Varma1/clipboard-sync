# Development log

Written during development in the private repository this copy comes from. Links to its CI runs and releases point there and are not public.

## Clipboard

Clipboard history and encrypted text and image sync for Android and macOS. Android has a floating panel, pinned items, and local text and image storage; Shizuku supplies background clipboard access. The native [Mac companion](macos/README.md) lives in the menu bar and joins the same device group.

### Use

Requires Android 12 or later, Shizuku running with Clipboard authorized, and permission to display over other apps. Open Clipboard and use its setup screen to grant access. The launcher icon, notification, or a GestureControl app-launch action opens the panel. A legacy Android `CREATE_SHORTCUT` entry is also available.

- Copies are saved while the capture service is running, including Chrome image copies.
- Tap an entry to copy it again; star it to pin it. Clear removes unpinned history.
- **Paste** (setup screen, on by default): if you were typing in a text box when the panel opened, a tapped clip is also pasted into it. It needs the **Clipboard edge handle** accessibility service: when the panel opens, the service notes the focused text box (or the app's only visible one, since Telegram shows a cursor without real focus). After the tap it focuses that box if needed and pastes. Where an app refuses the paste, text is written in at the cursor and images get a Paste key press from the Shizuku helper. With no text box, a tap only copies. Rohit confirmed WhatsApp, Telegram and the Claude app on the Pixel (2026-10-08). While the service is off, the setup screen's step 4 and a row at the bottom of the panel (**Turn on** / **Hide**) say so, since a tap would otherwise silently only copy.
- **Background blur** (setup screen): how strongly the screen behind the panel is blurred, from Off to 300% of the standard radius. Phones draw the same radius differently (ColorOS noticeably tighter than the Pixel), so each phone sets its own. Off shows the solid, darker panel used when blur is unavailable. Applies the next time the panel opens.
- Copies made from the panel, and synced arrivals, don't show Android's bottom-left clipboard preview. Copies made in other apps still do, as does the fallback copy used while Shizuku is unavailable.
- Use Search to filter saved text (case-insensitive); tap Search again to clear and collapse it.
- Filter chips under Search narrow the list: All, Pinned, Text (everything that isn't a link or code, numbers and colours included), Images, Links, Code, then one per device. A chip shows only when the history has something for it.
- Preview (or long-press a card and lift) opens full text or a larger image. Text can be edited before copying all or only a selection; the saved original is unchanged. Back discards the draft and returns to the current search.
- **Drag a clip out**: long-press a card, then move your finger. The clip lifts out as a small card, the panel fades away, and it drops into a text box in the app below (a standard Android drag, so it lands wherever the app accepts dropped text; image clips need an app that accepts dropped images). Dropped anywhere else, the panel just closes.
- Delete and Clear offer Undo for eight seconds (longer when requested by Android accessibility settings). Undo restores pins and images without removing new captures. A newer deletion replaces the previous Undo; restarting the service ends the Undo window.
- The panel adjusts to the keyboard so preview navigation and copy actions remain reachable.
- The panel opens with a 520 ms lift and fade and closes with a 320 ms fade. Outside taps and Back close it; Home, Recents, and screen-off dismiss it immediately. Home and Recents use the early system navigation broadcast, with the transparent Activity's lifecycle as a fallback for launchers that omit it, including when opened over the home screen. The host's system-bar backgrounds are transparent to avoid black strips during transitions. Android's disabled-animation setting is respected.
- History and image files stay in the app's private storage. Clips marked sensitive are skipped.
- Settings → **History** chooses how long unpinned clips stay (Forever by default, or 1 year, 3 months, 1 month, 1 week, 1 day) and how much room images get (128 MB, 256 MB by default, 512 MB or 1 GB). Pins are never affected and the 500-clip cap still applies. Choosing a shorter period or a smaller budget asks first, then deletes the older unpinned clips from this phone only; expired clips also leave on each capture and whenever the panel opens.
- A foreground notification shows whether capture is active or waiting for Shizuku.

#### Edge handle

An optional slim handle on the screen edge, like Samsung's Edge panel handle. Turn it on in Settings → **Edge handle**; it is off by default and each phone keeps its own settings.

- Swipe in from the handle and the panel slides out as a tall side sheet under your finger, with the backdrop blurring as it comes. Any inward swipe opens it, however short or slow; to cancel, bring your finger back to the edge or flick it back out. The sheet has the same search, filters, cards, preview and undo as the bottom panel.
- Close it with Back, an outside tap, a copy, or by pushing its header back toward the edge (any push closes it unless you flick it back in). Home, Recents and screen-off dismiss it as they do the bottom panel.
- Taps on the handle reach the app underneath (replayed through the Shizuku helper), so buttons beneath it keep working. Long-press the handle, then drag, to move it along the edge.
- Opening styles, each following the finger and finished by its own release spring: **Glide** (slides in, clips fanning after it), **Door** (swings open from the edge in 3D), **Morph** (a glass tongue follows the finger out of the handle, then balloons into the panel), **Deal** (the glass arrives, then header, search, filters and clips are dealt in one by one), **Jelly** (stretches as it moves, settles with a wobble; its Wobble dial sets how much, 0 is a plain slide) and **Flip** (clips flap down like a departure board).
- Six more openings bend the drawn sheet itself on the GPU instead of moving its views (Android 13 or later): **Fold** (unfolds from the edge in glass pleats that catch the light), **Liquid** (pours out of the handle as a bulge, then sloshes level), **Vortex** (spirals out of the handle and unwinds), **Warp** (arrives as streaks of colour that snap into focus), **Ripple** (comes in under water, rings rolling out from the handle) and **Tiles** (a wave of glass tiles flips into place). Each has a **Strength** dial of its own; 0 is its plainest.
- Every opening shares four dials: **Speed** (50–200% of the opening's own pace once you let go), **Bounce** (none, through the opening's own at 50%, to springy), **Colour split** (the glass pulls apart into red and blue while it moves) and **Glint** (a band of light crosses the glass as it arrives). Colour split and Glint are off at 0, their default. **Calm**, **Lively** and **Wild** set all of them at once. Letting go of a dial plays the opening on the real sheet. Once the sheet is at rest nothing extra is drawn.
- Closing styles for Back, outside taps and copies: **Reverse** (the opening backwards), **Into the handle** (shrinks into the handle, which glows as it swallows it), **Drop** (falls away with a slight spin), **Dissolve** (drifts toward you out of focus and fades) and **Switch off** (squeezes into a bright line like an old TV, then zips into the edge). Pushing the sheet away by its header always runs the opening backwards, since the finger is holding it. Choosing any style in settings plays it on the real sheet.
- **Match app** colour: the handle takes on the colour of the app you're in and fades as you switch apps. Follow **Icon** (default), which reads the focused app's icon the way GestureControl's Quick apps glow does (WhatsApp green, YouTube red); **Accent**, the most eye-catching bright colour on screen (WhatsApp's green buttons, the Play Store's blue); or **Beside**, just the strip of screen next to the handle. Without a colour (black and white icons, Home, grey screens) the handle follows the screen's main colour. **Glass** (default) is a rod whose rim, body and soft glow carry the app's colour (strongly for a colourful app, barely for a neutral one, so those get clean crystal), with a highlight running along it. Whether the glass is lit (over dark backdrops) or shaded (over light ones) follows what is directly behind the handle, so a dark header on a white app still shows it. With **Light follows tilt** on, the highlight slides as the phone tips, like a glass rod under a ceiling light; a dead band keeps a resting hand from redrawing, so the display can still idle. Under a finger the glass brightens and blooms. The rod deliberately has no background blur: on the Pixel a blurred overlay that keeps redrawing left SurfaceFlinger showing a stale frame of the app below it. **Blend** wears the app's own colour instead. Once a second while the handle is showing and the screen is on, the Shizuku helper names the focused app and captures one tiny scaled-down frame (about 96 px on its long side); only the app's name and the resulting colours reach the app, and nothing is saved or sent. On the Pixel 11 Pro this costs about 2% of one core for the app and 0.5% for the helper. Needs Android 14 or later.
- Settings: left or right edge, colour (Match app, GestureControl's six handle colours, the panel's Aurora gradient, or any hue), length, width, transparency (at 100% it is invisible but still works), and hiding while an app hides the status bar (videos, games). Under a finger the handle brightens and glows in its colour; White glows lavender-to-rose. Any chosen colour can also be **Glass** instead of **Solid**: the same rod as Match app's, tinted, rimmed and glowing in that colour (Aurora keeps its gradient), with the same tilt highlight. It never samples the screen and is always lit glass, so it is pastel over white apps.
- Turn on **Clipboard edge handle** under Settings → Accessibility. Chrome won't let a site ask for a permission (location, camera, notifications) while an ordinary "draw over other apps" window is on screen, and shows "This site can't ask for your permission" instead. With the service on, the handle is drawn as an accessibility overlay, which Android trusts, so prompts work with the handle showing. The service receives no events; besides drawing the handle, it only looks for the text box you're typing in, for Paste. While it is off, the handle falls back to an ordinary overlay and Edge handle settings says so, with a button to Accessibility. Accessibility overlays aren't told whether the status bar is showing, so an invisible, untouchable one-pixel window watches it for "Hide in fullscreen apps". Checked on the Pixel 11 Pro with https://permission.site (2026-10-08).
- The handle tucks away while any panel is open and springs back afterwards. Where Android's edge Back gesture is on, the handle asks Android to exclude it (Android allows up to 200 dp per edge); no system setting is changed.
- Opening the panel now takes about 20–60 ms instead of 220–320 ms: image thumbnails are decoded in the background and kept (up to 16 MB, released under memory pressure) instead of being decoded on every opening.

The connection recovers after helper loss or Shizuku returning, with bounded retries and protection against stale callbacks. Enabled capture resumes after app updates and requests recovery after boot; an explicit stop remains stopped. Shizuku itself must still be running and authorized. On reconnection, the app reads the current clipboard; it cannot recover intermediate copies made and replaced while capture was unavailable.

### Panel design backlog

The next unimplemented material drafts are **#3 Layered Frost**, then **#6 Fluid Sculpture**.
Further **#4 Smoked Crystal** polishing is deferred separately. **#1 Optical Liquid Glass** is
implemented; A/B/C UI layouts and lighting controls are configurable. **#2 Soft Satin** and
**#5 Pearl Ceramic** remain rejected. The pending materials are concepts, not part of this release.

### More palettes and deliberate pin arrangement (0.5.28 development)

**Liquid Glass lighting** adds six non-pink pairs: **Cobalt & Copper**, **Teal & Ember**,
**Forest & Lime**, **Arctic & Cobalt**, **Obsidian & Gold**, and **Petrol & Citrus**. Existing palette
IDs and Emerald & Gold remain available. These options apply to Optical Liquid Glass; Smoked
Crystal keeps its own material. Palette selection preserves the independent edge/reflection
strength sliders, width, layout and blur. No material assets or idle animations were added.

Pin grips are hidden during normal browsing in Current and layouts A/B/C. **More options →
Arrange pins** opens the full pinned list with a visible instruction bar, larger 44 dp grips and
**Done**. Clip-copy, swipe and drag-out actions are disabled on those rows while arranging.
Done, closing/reopening, a different filter or entering a search returns to locked browsing.
Intentional Move pin up/down commands remain in the clip overflow menu. `PinReorder` now treats
Android ACTION_CANCEL as a cancelled drop instead of committing its provisional destination.

The emulator exercised locked browsing, explicit entry, disabled accidental row copies, drag down
and back, Done, reopening, and the ordinary Pinned filter across all four layouts. Every fixture's
content, source, timestamp and final pin rank was retained. A strict raw-JSON fixture comparison
initially failed because existing persistence omits unused pinRank fields on unpinned records;
a canonical comparison against the original 308 generated fixtures verified preservation. Four
isolated native gesture assertions also passed: attached synthetic rows commit on ACTION_UP and
return to the original place on ACTION_CANCEL. A complete reorder-and-restore recording was
inspected across the full cycle. Original emulator data/preferences were restored afterward.

On Pixel, fresh native UI checks verified hidden normal grips, explicit Arrange pins/Done,
relocking and reopening. All six new palettes were selected through Settings, reopened, rendered
and captured with width/layout/strength checks. An initial accessibility check used a stale
pre-update dump; the harness now requires a fresh successful dump. The remote ADB connection went
offline; the locally advertised Pixel was identified by model, serial and its matching encrypted
pairing identity before installation continued. Palette navigation initially found no options
because the Pixel's active material was Smoked Crystal. Verification temporarily selected Liquid
Glass and finally restored Smoked Crystal. One edge swipe after returning Home from Settings
missed; a retry opened correctly, and five subsequent measured openings were verified. This
single miss is recorded rather than declared fixed or attributed to a particular cause.

The latest saved lighting values during the live pass were **25% edge / 46% reflections**, compared
with 53% / 63% in the earlier snapshot. The final pass retained the latest values rather than
restoring the older snapshot. At these lower strengths palette differences are restrained.
All **507 clip content hashes and pin ranks**, seven pins, pairing, sync/edge options, 80% width,
Compact Cards, colour/blur settings and rotation off were preserved. Emerald & Gold remains the
saved Liquid Glass palette; Smoked Crystal is the final active material.

The final Liquid Glass Compact Cards short sample, five verified open/close cycles without
recording, produced **1,466 frames, 20 janky (1.36%), frame p95 7 ms and GPU p95 2 ms**. A separate
complete open/close recording was inspected. These samples include app windows and the handle;
sustained CPU, battery cost and isolated cold-first-open cost remain unmeasured. Focused runtime
and shader error logs were empty. 61 unit tests pass; lint has zero errors and 44 warnings.

The installed APK is **8,671,685 bytes (8.27 MiB)**, SHA-256
`edab5d960a10530eb26f821495240af48295f1b065bdd86fd1a8c2ee72dc0e38`.
Native captures, logs and validation are in the task workspace `output/contrast-qa`. Long-press
clip drag-out remains enabled during normal browsing; this pass protects pin order. Rohit's
physical acceptance of the new palettes and movement flow is still pending. No commit, push,
release or website publication was performed.

### Concise panel layouts (0.5.27 development)

Rohit approved all three UI drafts as independently selectable options. Settings → **Panel
layout** offers **Current layout**, **A · Compact Cards**, **B · Continuous List**, and
**C · Pinned Workspace**. The choice applies on the next opening and keeps material, lighting,
width, blur, motion and existing clip storage independent.

A uses short glass cards with one trailing Copy button; B uses continuous rows and dividers;
C shows two pinned previews and a **See all** route to the full pinned list above search and
recent clips. Search, filters and the keyboard hide C's pinned shelf when appropriate. All pins
are excluded from Recent while that shelf is visible. Overflow menus retain Preview & edit,
Share, Pin/Unpin, Delete and accessible pin moves. Existing swipe actions, drag out, image
thumbnails, pin grips and Undo remain wired to the existing behavior. The saved original text
is unchanged by its single-line display excerpt. The previous large-card layout remains available.

`PanelLayout`, `PanelLayoutSection` and `ConciseClipViews` hold the new choices and native views.
Short Liquid Glass cards use a smaller corner radius and height-scaled rim depth; the Current
layout retains the old material geometry. C adds one glass background to its recent-list
viewport. This change adds no texture assets or idle animation.

Validation used an isolated API 36 emulator and the physical Pixel at its saved **80%** width,
**Emerald & Gold**, **64% edge lighting**, **61% surface reflections**, and existing blur/motion.
38 Pixel interaction checks covered all three choices, exact stored-text preview, search with
keyboard, images/full image preview, overflow, Android share chooser without sending, scrolling,
C's complete pinned list and shelf restoration. A later focused pass verified the refined C tile
geometry and the image preview's native back arrow. An earlier scripted arrow tap did not return;
Android Back worked, and the explicit native-arrow retest passed. The launch test also initially
toggled an already-open panel closed; opening through the edge handle corrected that test setup.

Emulator fixtures additionally verified exact Unicode/newline copies for A/B/C on the final
build, Delete/Undo, workspace pin moves and drag-grip ordering, plus all three layouts rendering
with Original and Smoked Crystal. Original emulator data/preferences were backed up before
seeding fixtures and restored after verification. 61 unit tests pass; lint has zero errors and
44 warnings; `git diff --check` passes.

One complete open/close cycle per new layout was recorded and inspected across the whole cycle.
Five further cycles per layout were measured without recording on the Pixel:

| Layout | Rendered frames | Janky frames | Frame p95 | GPU p95 |
| --- | ---: | ---: | ---: | ---: |
| Current | 1,546 | 19 (1.23%) | 7 ms | 3 ms |
| A | 1,517 | 16 (1.05%) | 7 ms | 3 ms |
| B | 1,537 | 16 (1.04%) | 7 ms | 3 ms |
| C | 1,530 | 17 (1.11%) | 7 ms | 3 ms |

These short samples include app windows and the edge handle; they do not establish sustained CPU,
battery or isolated cold-first-open cost. The emulator used ANGLE/SwiftShader and showed 86–88%
jank, so its motion was visibly uneven. No shader/runtime errors appeared in the focused logs.

The Pixel before/after comparison retained all **507 clip content/pin hashes**, **seven pins and
their ranks**, pairing, sync/edge options, all unrelated theme settings, and rotation off.
Compact Cards is selected for Rohit's review. Draft/Pixel comparisons and recordings are saved in
the task workspace `output/layout-qa`. Native font metrics, control dimensions, proportions,
existing pin order and additional available filters differ from the concept images. The saved
lower lighting levels also differ from the stronger draft lighting. This is not declared a
pixel-identical reproduction or Rohit's physical visual acceptance. Other material drafts stay
in the backlog.

The final APK is **9,190,943 bytes (8.77 MiB)**, SHA-256
`3f2469b4fc8a1c9d22a3c9188a1f7e0ec892732943a60ffaa771613496b6200f`.
No commit, push, release or website publication was performed.

### Liquid Glass lighting (0.5.26 development)

Rohit accepted the base Liquid Glass UI as complete on 2026-10-23, then requested alternatives
to the pink/rose lighting. **Liquid Glass lighting** in Settings offers Blue & Silver,
Graphite & Silver, Blue & Amber, Emerald & Gold, and the original draft lighting.
Rohit preferred Emerald & Gold and requested control over the amount of light/glass reflection.

Two independent 0–100% sliders adjust **Edge lighting** and **Surface reflections**.
Lower edge lighting softens the bright rims; lower surface reflections blends the face towards
dark charcoal for a calmer finish. The selected filter retains a minimum visual cue at zero.
**Reset lighting strength** restores both to 100%, preserving the approved material at full
strength. Changes apply on the next panel opening. Palette and levels are saved separately from
panel colour, width, blur and motion. Preview materials follow the selected palette/levels.

Palette mapping preserves the sampled luminance and neutral highlights while changing the cool
and warm light hues, with gamut compression. No texture, geometry, layer or idle-animation
changes were added. Every palette was selected, reopened and captured on the real Pixel in
0.5.25; all choices persisted and retained its current 80% width. Four-palette captures are in
the task workspace `output/liquid-lighting-qa`. A numerical check covered 253,440 rim samples
per palette and preserved computed luminance before quantization.

0.5.26 installs successfully; build/unit checks passed (61 unit tests, no failures), and lint
has zero errors and 44 warnings. **The new sliders, reset, reduced-strength rendering and
updated thumbnail refresh have not been verified on-device yet.** Clipboard launched correctly
in the startup diagnostic, but the phone switched away between later test steps. Rohit explicitly
chose to try the installed controls himself, so automated phone interaction stopped. The task
did not select Emerald or alter the new sliders on his behalf. Suggested starting values were
Emerald & Gold, edge lighting 65%, surface reflections 80%.

The final APK is about 8.71 MiB. Palette/level frame cost, sustained CPU, battery and cold-open
cost are not measured for this revision; earlier motion results below describe the earlier
renderer. No release, commit, push or website publication has been performed.

### Optical Liquid Glass (0.5.24 development)

Rohit deferred further Smoked Crystal polishing and authorized draft #1 next. Settings →
**Panel style** now offers **Original**, **Smoked Crystal**, and **Optical Liquid Glass**.
The new style has its own rolled rim, translucent blue/rose face reflections, luminous blue
selected filter, pin badge, and four separate circular Copy/Share/Edit/Delete actions.
The earlier Smoked Crystal material and its three-action layout remain selectable.

`LiquidGlassSurface` uses native rounded geometry, cached runtime shaders, and ten measured
material profiles. Text, icons and hit targets remain Android views. Foreground masks and
harmonic interpolation reconstruct the reference's face lighting without baking clip text into
the material; this estimation still differs from the raster. Android supplies live backdrop blur;
the reference reflection fields are static. API 31/32 and shader failures use a readable gradient
fallback. The two lookups occupy 1,177,600 bytes of shared pixel data. There is no idle animation.
Provenance is in `app/src/main/assets/liquid-materials.json`; regenerate with
`python3 scripts/build-liquid-materials.py /path/to/approved-reference.png` (Pillow and NumPy).

Physical Pixel checks passed search with keyboard, pinned filtering, exact stored-text preview,
the share chooser without sending, scrolling, independent circular edit actions, native close
touch, empty search, and persistent style selection. Unit tests: 61 passing; lint: zero errors,
44 warnings. Two complete Jelly/Into-the-handle cycles were recorded and inspected. Five more
cycles without recording produced 1,526 frames, 21 janky frames (1.38%), frame p95 7 ms and GPU
p95 3 ms. This short sample includes the app windows/edge handle; sustained CPU, battery,
isolated cold first-open cost and Original-style A/B performance were not measured.

Before this pass, the Pixel already had **83%** saved; testing preserved it. All 507 clip records,
seven pinned records, pairing, sync/edge options, unrelated colour settings, and rotation off
were identical before/after this pass. No emulator, release, push or publication was used.

Visual approval remains pending. The side-by-side inspection shows remaining differences in
fine reflection detail, native typography, extra existing controls, and proportions at the saved
width/live content. This is not a pixel-identical or verified under-2% reproduction. Smoked
Crystal is deferred for Rohit's later review; it has not been declared visually complete.

### Smoked Crystal pass (0.5.23 development)


Settings → **Panel style** offers **Original** and **Smoked Crystal**. Existing installations retain
Original until another material is selected. The material stays independent of edge motion,
background blur and the Original panel's saved colour.

**Edge panel width** is configurable from 60–94% of the screen. **Original · 80%** selects the old
width; Reset restores the selected style's default (74% for Smoked Crystal, 80% for Original).
Changes apply when the edge panel next opens; the bottom panel keeps its usual width. The Pixel's
saved override is **80%** and was retained through the final updates. Width sweeps stopped at
Rohit's request; no further test changes its saved width.

Smoked Crystal has native text, controls and clip actions over static glass material shaders.
Its rim and corner lighting are sampled from the approved reference; card/control face fields
estimate the material behind the concept's text and glyphs. The five binary color lookup datasets
contain material radiance rather than a screenshot of the UI. Their provenance and encoding are
recorded in `app/src/main/assets/crystal-materials.json`. They have about 1.79 MiB of shared pixel
data. Shaders are cached by geometry and material variant; card variants follow visible row order.
Android's cross-window blur supplies the live backdrop. API 31/32 and renderer failures use the
compatibility material. There is no new idle animation; the Aurora loop and current-badge pulse
are disabled for this style.

Each clip has Copy, Share and Delete actions. Sharing opens Android's chooser; shared-pin deletion
protection and Undo still apply. More and long press open the existing full preview. Compact
multiline reading previews use middle dots; copying/sharing/editing retain the original text.
Rich rows are prefetched near the scroll position, while search covers all history.

The current build passed 61 unit tests and lint with zero errors (44 warnings). Real Pixel tests
exercised search with the keyboard, exact original text in full preview, and retained 80% width.
Earlier Pixel checks also exercised filters, the share chooser and loading further history.
The width control rendered 60%=648 px, 74%=799 px, 80%=864 px and 94%=1015 px; its shortcut and
Reset were exercised before Rohit asked to retain 80%. No emulator was used for this revision.

Two complete Jelly/Into-the-handle cycles were recorded and inspected. Five additional cycles
without screen recording produced 1,524 frames and 19 janky frames (1.25%), with a 7 ms frame
95th percentile and 3 ms GPU 95th percentile. This is a short sample, not an Original-style
performance comparison. Battery, sustained CPU and isolated cold-first-open cost are not measured.

Visual acceptance remains pending. Reference resampling, estimated face fields, native fonts,
existing extra controls, live content and the chosen panel proportions still differ from the
raster concept. There is no claim of pixel identity or a verified less-than-2% overall difference.
Nothing has been released or published.

The width/material update preserved all seven pins, pairing, sync/edge options and unrelated
colour/blur settings. A new live MacBook clip reached the existing 500-unpinned limit and retired
one old unpinned entry (id 677), leaving 507 records. The rotation setting was observed changing
from 1 to 0 during the session; the task issued no rotation-setting command, its cause was not
verified, and the current Off setting was retained.

### In-app update check (Android)

Settings → **App updates** shows the installed version and checks RohitDownloads with **Check for updates**. A newer Android `versionCode` offers **Get update**, which opens the published APK in the browser. Install it over Clipboard to preserve history, pins, pairing and settings. Equal or older releases never offer a downgrade; the Mac download is not part of this feed.

Opening Clipboard checks silently at most once a day, with an hour between failed attempts. **Update notifications** is on by default, checks in the background about every 12 hours when Android permits network/battery conditions, and alerts quietly once per newer version. Turning it off cancels that job and notification; manual checks and checks when opening the app still work. Android notification permission is required for alerts. Update work has its own worker and preferences and never runs in clipboard capture or sync.

The production feed is `https://rohit-downloads.pages.dev/clipboard-latest.json`. Missing feeds (including the Pages homepage fallback) and connection failures are displayed accurately and retain a previously found update. For local checks only, override with `-PupdateManifestUrl=http://127.0.0.1:PORT/clipboard-latest.json` and use `adb reverse`; restore the production URL before shipping.

When publishing an accepted Android release, follow the canonical [RELEASING.md](https://github.com/Rohit-Varma1/RohitDownloads/blob/main/RELEASING.md), then run `scripts/write-update-manifest.sh APK IMMUTABLE_R2_URL`. Commit the resulting `clipboard-latest.json` with Clipboard's site release notes, validate the site, deploy through its script, and verify the live JSON. Never publish a test feed or an unaccepted build.

### Build

Open this directory in Android Studio, or configure the Android SDK in `local.properties` and use the Gradle wrapper. The project compiles and targets SDK 37; minimum SDK is 31.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

On macOS, Android Studio's bundled JDK can be selected with:

```sh
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install updates with `adb install -r` to preserve history and settings.

### Validation

The initial repository version passed 12 helper-lifecycle unit tests, lint with zero errors, and debug assembly. Pixel checks verified helper reconnection, automatic recovery after an APK update, two separate Chrome images saved and displayed, and preservation of pinned history. Separate storage probes verified interrupted-write recovery and rollback after failed edits. Boot recovery is implemented but was not tested by deliberately rebooting the phone.

History uses atomic writes. Image files are retained until their removal from history is committed, and image content hashes prevent duplicate captures after reconnecting.

### Universal clipboard (development)

Open setup → **Across your devices**. Each participating phone needs this app, with Shizuku running and Clipboard authorized for background capture and clipboard writes. Pair once, then use Copy and the existing star:

- **All copies:** new text, link and image copies are sent automatically to the paired group. A fresh arrival can become the current clipboard on an unlocked, awake phone with clipboard access.
- **Pinned items only:** this phone sends and receives shared pins; ordinary copies stay local. Pinning an older item shares it without replacing anyone's current clipboard.
- Received items appear in the existing history with a device label. Search, preview and copying work as before.
- Pin/unpin synchronizes. Existing local pins are retained locally during migration; enabling sync does not upload old history.
- Pausing sync keeps pairing and queued operations. Future copies made while paused stay local; pin changes made while paused queue until resumed. Stopping the panel service currently stops both capture and network delivery.
- Reconnection restores retained history and pins, without replaying backlog into the current clipboard. Locked/asleep receivers save history; those arrivals are not pasted automatically on unlock. Delayed socket frames, old helper captures and previous-boot outbox entries also remain history-only.
- Clips marked sensitive are skipped. This relies on the source app's flag and cannot identify every secret. Oversized text and images remain local.

Pairing survives app restarts, normal APK updates, phone restarts and network changes. Clearing app data, reinstalling, losing the protected pairing data or resetting device pairing requires pairing again. Shizuku may need starting again after a reboot; that is separate from the saved device pairing.

The first transport is a private Cloudflare Worker with one SQLite Durable Object, authenticated device credentials and hibernating WebSockets. The app encrypts payloads using AES-256-GCM; the relay sees routing metadata and device names, never the group key or plaintext clip content. Pairing credentials are wrapped with Android Keystore. HTTPS is mandatory outside debug loopback testing.

An invitation contains the group key and a one-use authorization secret, so treat its QR/code as private. Codes expire after ten minutes; the QR window blocks screenshots. The original phone can **Reset device pairing** to invalidate all other credentials and replace the group key. Former devices can choose **Pair this phone again**, keeping saved local clips and pins. This first version has no individual-device removal, end-to-end delivery receipts in the UI, delete-everywhere, LAN transport or Wi-Fi Direct.

Limits: 25 devices (browsers count too), 24 KiB text payloads (JSON overhead can reduce this), 500 queued outgoing operations, 2,000 retained relay operations, and 500 pin records including unpin tombstones. A full outgoing queue keeps additional ordinary copies only on the local phone; it does not block local capture. Pin failures are reported. A relay pin-limit error leaves the operation queued and needs operator attention. Doze/OEM battery restrictions, force-stop, absent Shizuku and disconnected networks can delay delivery. No instant background-delivery guarantee is made.

See [relay setup](relay/README.md).

#### Screen recordings (Android 0.5.41-dev, Mac 0.5.0)

When a Gesture Control Quick Controls recording finishes on a paired phone, it lands by itself on the Mac and every other paired phone, in its original quality. Settings → Across your devices → **Screen recordings** turns sending off or allows mobile data (off by default: transfers wait for Wi-Fi).

- Clipboard watches the gallery for Gesture Control's own recordings only (Movies/Screen_recording_*.mp4 written by the shell or by Gesture Control) and needs video access (Android 13+: READ_MEDIA_VIDEO). It sends a recording once the file is finished, and only if it was written after Clipboard began watching (nothing from before ever goes; one finished while Clipboard was asleep still goes).
- The recording phone uploads the original once, encrypted with the group key in 8 MiB parts (AES-256-GCM, each part bound to its recording, index and count), to the private R2 bucket through the relay (`/v1/videos/{id}/{part}`). Only clients that ask with `videos=1` receive the version-3 announcement.
- Each receiver downloads the parts, checks the whole file's SHA-256, saves it (phones: Movies/Clipboard; Mac: ~/Movies/Clipboard) and confirms with `POST /v1/videos/{id}/received`. The relay deletes the parts once every device paired at send time confirmed, or after 3 days, within a 4 GiB budget.
- Cards show a still frame, the length and size. Tap (phone) copies the video through Clipboard's read-only provider and pastes where the box takes it; Share and Play are in the menu and preview. Click (Mac) puts the file on the clipboard like a Finder copy. Received copies leave after 3 days unless pinned; the original stays on the recording phone.

#### Image sync (0.3.0 development)

Screenshots already placed on the Mac clipboard, including Rohit's configured **Cmd+Shift+4**, are detected automatically. No extra Share action is needed. Incoming images have thumbnails and previews, and copying a history image puts real image data back on the system clipboard. Android image copies use the same group and shared pins; no re-pairing is required when updating.

- PNG and JPEG original bytes are preserved. Mac TIFF screenshots and other supported decoded formats become lossless PNG. This version supports static images; it does not promise animated GIF/video or file/folder transfer.
- Transfer limit: **8 MiB**, **32 million pixels**, and at most 16,384 pixels on either side. Oversized images are not uploaded; the current system clipboard remains available. Android retains its ordinary local capture, while oversized Mac images are not added to image history.
- Image bytes are encrypted on the device with AES-256-GCM and stored in a **private** R2 bucket. Dimensions, format and plaintext checksum live inside the encrypted event payload. The relay sees ciphertext size, blob IDs and routing metadata. Local history remains plaintext inside private app storage.
- Unpinned relay images expire after seven days, or earlier when the 512 MiB / 2,000-image retention budget requires cleanup. Shared image pins are retained until unpinned. If retained pins fill the budget, new image changes stay queued and text can continue syncing. Local ordinary image history is capped at 256 MiB by default (adjustable under History); encrypted pending uploads at 128 MiB. Local history deletion does not erase another device's copy.
- Fresh images may become the current clipboard. Slow downloads, missed history, pin changes and old queued copies only update history. A newer local copy wins while an image downloads. Expired remote images show as unavailable without blocking later events.
- Older text-only clients keep receiving text. Install the image-capable build on each device to receive images.

Mac 0.3.0 and Android 0.3.0-dev are installed locally on MacBook, Pixel and Oppo. The image-enabled relay is deployed, with public R2 access disabled and no custom domains. Rohit confirmed that his real screenshot flow worked. Read-only checks found the same original PNG checksum on both phones, empty outboxes and preserved original pins. Checks passed: 24 Android unit tests, lint/build, 32 isolated on-device storage assertions, 39 network assertions across three isolated Android clients, 13 Mac checks plus release build/signature verification, and 14 relay/retention tests. The native Mac image preview was inspected, and the standalone foreground fixture pasted the exact received PNG through Oppo's real system clipboard URI. Pixel's later probe did not find an image on the current clipboard after instrumentation; its stored image checksum still matched. Prolonged sleep and every third-party paste target remain separate scenarios.

The subsequent failure-path fixes keep older text when the image byte budget is reached and allow permanently unreadable received images to enter history without blocking later events. Android image preparation handles memory failures across reading, conversion and encrypted-upload preparation, retaining the original locally. Journal-write failures keep captures pending for retry. The new capture regression failed with the previous memory handling and passed after the fix: **74 isolated Pixel storage/capture assertions**, including following-text delivery to the outbox after injected image read/upload-memory and I/O failures, plus durable retry after a journal-write failure. The 24 Android unit checks, lint and build also pass; the Mac check runner has 14 passing checks. These fault-injection checks do not exhaust the phone's real memory or establish physical acceptance of every paste target.

#### QoL validation

The search/preview/Undo update passes unit tests, lint, and debug assembly. The Pixel 11 Pro passed 14 isolated on-device store assertions covering durable deletion/restoration, pins, concurrent captures, image recapture and expiry, and failed-write rollback/retry. UI checks verified case-insensitive search, preview editing with the keyboard visible, exact copy/paste round-trip, and deletion/Undo with all original pins preserved. Image-preview UI and manual user acceptance remain to be checked.

Run the isolated store checks after installing the debug and androidTest APKs:

```sh
adb shell am instrument -w com.rohitvarma.clipboard.test/com.rohitvarma.clipboard.StoreInstrumentation
```

#### Universal clipboard validation (26 September 2026)

The development build passes 21 unit tests, lint, debug/test APK assembly and nine Node relay tests. On Pixel 11 Pro, 25 isolated storage checks and 26 checks across three isolated Android sync clients passed. These cover exact Unicode content, intentional re-copy, shared pin/unpin, pinned-only sending/receiving, restart/catch-up, simulated lock/access denial, pairing reset and re-pairing. The final update preserved all eight existing clips and three pins; auto-rotate remained off.

The internet relay is deployed at `https://rohit-clipboard-sync.your-subdomain.workers.dev`; its health route returns HTTP 200 and unauthenticated device access returns 401. Cloudflare Workers Free was confirmed in the account dashboard. See [hosting cost and quotas](relay/README.md#hosting-cost).

Pixel 11 Pro and Oppo CPH2797 are paired through the real app. Automated checks using a foreground fixture in the separate test APK exercised the actual Android clipboard, background Shizuku capture and encrypted internet relay:

- Pixel → Oppo and Oppo → Pixel delivered exact text, Hindi, emoji and line breaks to history and the current system clipboard. The two initial arrivals were observed in approximately one second; this is a test observation, not a latency guarantee.
- Tapping the star on Oppo pinned the received item on Pixel; unpinning it on Pixel removed the shared pin on Oppo.
- Pausing Oppo, copying locally there and sending a new Pixel copy, then resuming recovered history without replacing Oppo's newer current clipboard. An intentional identical re-copy afterward became paste-ready.
- Installing an APK update with `-r` and restarting both apps preserved their encrypted pairing files and reconnected both phones without another pairing step.
- With Pixel Wi-Fi disabled, its validated mobile-data/VPN connection delivered a fresh copy to Oppo on Wi-Fi, including the current system clipboard. Pixel Wi-Fi was restored afterward.
- All eight original Pixel clips and three pins, and Oppo's original clip, remained intact. Auto-rotate remained off on both phones. No setup secret or pairing code entered saved history; both outboxes drained.

The settings/pairing layouts were inspected on both phones, and custom headers now stay clear of system bars and the keyboard. Fold pairing, prolonged sleep/Doze and deliberate phone reboot recovery remain pending. These automated and UI checks are separate from Rohit's physical acceptance of each scenario.

#### Native Mac companion (26 September 2026)

The [macOS companion](macos/README.md) is a native menu-bar app with a dark glass panel, device chips, searchable clip cards, shared pins, selectable full-text previews, pause and pins-only controls. It uses the same encrypted relay and joins through an existing device's invitation. The icon and UI use native SF Symbols; hover transitions respect Reduce Motion. Pinning preserves an existing clip's source and copy time.

The locally installed development app at `~/Applications/Clipboard.app` joined the real Pixel/Oppo group as **MacBook**, bringing the group to three devices. Nine isolated Mac protocol, persistence and policy checks passed, along with the release build and ad-hoc signature verification. Live checks verified:

- Real TextEdit Cmd+C on Mac → the actual Pixel and Oppo system clipboards, including exact Hindi, emoji and line breaks.
- Pixel → Mac and Oppo → Mac through ordinary Cmd+V in TextEdit.
- Mac pin → both phones, and an Oppo unpin → Mac. Pins-only mode kept ordinary Mac copies local, shared an item when pinned, ignored an ordinary incoming Pixel copy, and accepted its later pin.
- Pause/resume recovered missed history while keeping the newer Mac clipboard. An intentional identical re-copy on Pixel subsequently became paste-ready on Mac.
- App restart and local bundle updates reopened the same three-device group without another pairing step. History, mode preferences and the saved Keychain identity survived; the Mac outbox drained.
- The final panel, device settings and preview were exercised in the native UI. Original Pixel pins and Oppo's original clip remained. Rohit confirmed that older unpinned Pixel history had been cleared intentionally; it was left unchanged.

The Mac is left in **All copies + pins** mode. Open at login is available but starts disabled. Rohit approved publishing this development version after reviewing the app. This is an ad-hoc-signed development build; notarized distribution, actual Mac lock/wake and overnight checks, and Fold/tablet pairing remain separate follow-ups.

### Downloads

Android APK and macOS DMG releases are listed together on [RohitDownloads](https://rohit-downloads.pages.dev/clipboard-release-notes.html), with immutable filenames and SHA-256 checksums. Android updates retain the existing development signing identity. The Mac download is for Apple Silicon and macOS 15 or later. The published 0.2.0 DMG is ad-hoc signed; new local builds use a [persistent signing identity and unchanged Keychain helper](macos/README.md#persistent-signing-and-keychain-access) to preserve Keychain approval across ordinary app updates. Neither is Apple notarized. See [Mac packaging](macos/README.md#package-a-dmg) to reproduce the installer.
