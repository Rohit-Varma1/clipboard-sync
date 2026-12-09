package com.rohitvarma.clipboard;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.util.Log;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.animation.PathInterpolator;
import android.widget.*;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import rikka.shizuku.Shizuku;
import static com.rohitvarma.clipboard.PanelStyle.*;

/** Foreground service that owns the whole product: it keeps the shell capture daemon bound and drained
 *  into {@link ClipStore} even with no screen open, and on request expands a floating panel over
 *  whatever app is in front so a saved clip can be tapped straight back onto the clipboard. Only the
 *  optional edge handle sits on screen otherwise; the panel rises from the bottom when summoned from the
 *  notification or a gesture, and slides in from the side when pulled out by the handle. */
public final class OverlayService extends Service {
 private static final String TAG = CaptureUserService.TAG;
 private static final String CHANNEL = "clipboard_panel";
 private static final int NOTIFICATION = 1;
 static final String ACTION_STOP = "com.rohitvarma.clipboard.STOP";

 private final Handler main = new Handler(Looper.getMainLooper());
 private final HandlerThread ioThread = new HandlerThread("clip-io");
 /** "From the app" looks the app up here, so it never waits in line ahead of a replayed tap or a paste. */
 private final HandlerThread colourThread = new HandlerThread("clip-colour");
 private Handler colour;
 private Handler io;
 /** Replayed taps from the edge handle go out here, never queued for seconds behind a screen
  *  capture or a paste on the io thread. */
 private final HandlerThread tapThread = new HandlerThread("clip-tap");
 private Handler taps;
 private final TapReplayGate tapGate = new TapReplayGate();

 private WindowManager windows;
 /** The "Copied" pill at the camera hole (Original style). */
 private CopiedIsland island;
 /** The iPhone-style menu of a held clip, while it's open. */
 private ClipMenu clipMenu;
 private boolean menuHeldRefresh;
 /** Set before a refresh that should glide (pin, delete, filter, search, undo): cards that stay slide
  *  from where they were and new ones rise in. Living sheet only. */
 private boolean glideNext;
 /** The living side sheet's hinge light in the handle's colour, while it opens. */
 private PanelDrawables.Seam seam;
 private ClipStore store;
 private SyncEngine sync;
 private volatile ICaptureService syncCapture;
 private Shizuku.UserServiceArgs args;
 private RecordingWatcher recordings;
 private HelperConnection<ICaptureService> capture;
 private ServiceConnection bindingConnection;
 private boolean active, draining;
 private String captureStatus = "Connecting to Shizuku…";

 private View panel, panelCard;
 private TrampolineActivity panelOwner;
 private final PanelBinder panelBinder = new PanelBinder();
 private boolean panelClosing, systemDismissRegistered;
 private LinearLayout listColumn;
 private TextView countLabel, undoLabel, titleView;
 /** Header and search pieces that wear the palette, for a recolour. */
 private ImageView moreButton, closeButton, searchGlass;
 private volatile String homePackage;
 /** "From the app": the palette grown from the app under the handle at Match app's last sample
  *  (main thread), and the io-only cache of palettes grown per colour. */
 private PanelPalette appPalette;
 private long appPaletteAt;
 private volatile int colourLookup;
 private final Map<Integer, PanelPalette> grown = new java.util.LinkedHashMap<Integer, PanelPalette>(16, 0.75f, true) {
  @Override protected boolean removeEldestEntry(Map.Entry<Integer, PanelPalette> eldest) { return size() > 64; }
 };
 private EditText searchBox;
 private View historyHeader, menuRow, searchField;
 private LinearLayout workspaceShelf;
 private TextView recentHeading;
 private boolean workspaceIme;
 /** Whether the open panel reacts to the keyboard. A side sheet waits until its search is used. */
 private boolean panelKeyboard;
 private ScrollView historyScroll;
 /** Where the clipboard's own pieces sit: the card itself, or the side sheet's first page. */
 private LinearLayout panelColumn;
 /** The side sheet's pages, its calculator (built on first touch) and the dots that show the page. */
 private SheetPager sidePager;
 private CalcPanel calcPanel;
 private PageDots pageDots;
 private int[] pagePadding = new int[4];
 private LinearLayout previewColumn, undoRow;
 private boolean previewing, animateCards, blurred, blurListening;
 /** Pin grips appear only during explicit Arrange pins mode in a single-column list. */
 private boolean reorderPins, reordering, arrangingPins;
 private View arrangeBar;
 /** Saves the name typed on the preview screen; run when the preview closes, however it closes. */
 private Runnable pendingName;
 private PanelStyle style;
 private GlassTilt glassTilt;
 private GlassTuner glassTuner;
 private ChipDroplet chipDroplet;
 // Cards whose text can sit inside the glass, and the tilt that shifts it.
 private final List<View> depthCards = new ArrayList<>();
 private float depthX, depthY;
 private PanelDrawables.Drifting aurora;
 private ValueAnimator auroraLoop;
 private LinearLayout chipRow;
 private View chipScroll;
 /** "pinned" (what the panel opens on) shows pins only; "recent" shows the unpinned clips. */
 private String filter = "recent";
 // What the system clipboard holds, as far as this app knows, so its card can be marked.
 private volatile String currentText, currentFile;
 private ValueAnimator backdrop;
 private float backdropLevel;
 /** The backdrop blur's strength as a fraction of the standard radius; 0 means no blur. */
 private float blurStrength = 1f;
 private String searchQuery = "";
 private int thumbnailBytes, listGeneration;
 private final Runnable expireUndo = () -> { store.finishDeletion(); updateUndo(); };

 // The edge handle and the side sheet it pulls out. The sheet's openness runs from 0, tucked past
 // the edge, to 1 at rest; a finger sets it directly and the spring carries it on release.
 private Thumbnails thumbnails;
 private EdgeHandle edge;
 private SharedPreferences edgePrefs, historyPrefs;
 private boolean side, sideLeft, pulling, warming;
 private float pullDistance, pullTravel, earlyRelease = Float.NaN;
 // The furthest out a pull reached, and the furthest in a header push reached, since the finger landed.
 private float pullPeak, pushLow = 1f;
 private Spring slide;
 private SideMotion motion;
 private ValueAnimator dismissal;
 private int tapReplay;
 /** The text box that had focus in the app below when the panel opened; a tapped clip is pasted
  *  into it. Written on the io thread, which also does the pasting. */
 private volatile android.view.accessibility.AccessibilityNodeInfo pasteTarget;
 private volatile int pasteLookup;
 private final SharedPreferences.OnSharedPreferenceChangeListener edgeChanged = (prefs, key) -> {
  if (active && edge != null) { edge.apply(EdgeSettings.load(this)); sampleTint(); }
 };
 /** Match app samples about once a second, and backs off while the helper can't capture. */
 private static final long TINT_INTERVAL = 1000, TINT_RETRY = 5000;
 private boolean tintSampling, tintFailing;
 /** Icon colours by package, touched only on the io thread. */
 private final Map<String, Integer> appColors = new java.util.concurrent.ConcurrentHashMap<>();
 private final Runnable tintTick = this::sampleTint;
 private final SharedPreferences.OnSharedPreferenceChangeListener historyChanged = (prefs, key) -> {
  if (active) applyHistorySettings();
 };

 private final BroadcastReceiver systemDismiss = new BroadcastReceiver() {
  @Override public void onReceive(Context context, Intent intent) {
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "system dismiss " + intent.getAction() +
    " reason=" + intent.getStringExtra("reason"));
   if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) ||
       Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(intent.getAction())) {
    // Navigation broadcasts arrive before the launcher's Home animation completes. Keep the
    // Activity lifecycle as a fallback for launchers that omit them, not as the only signal.
    removePanelImmediately();
   }
  }
 };

 private final Shizuku.OnBinderReceivedListener received = () -> main.post(this::connect);
 private final Shizuku.OnBinderDeadListener died = () -> main.post(() -> {
  if (!active) return;
  capture.stop();
  connect();
 });
 private final Shizuku.OnRequestPermissionResultListener permission = (code, result) -> main.post(this::connect);
 private final Runnable pulse = new Runnable() {
  public void run() {
   if (!active) return;
   connect();
   drain();
   main.postDelayed(this, 1400);
  }
 };

 @Override public void onCreate() {
  super.onCreate();
  windows = getSystemService(WindowManager.class);
  island = new CopiedIsland(this, windows);
  store = new ClipStore(this);
  applyHistorySettings();
  historyPrefs = HistorySettings.prefs(this);
  historyPrefs.registerOnSharedPreferenceChangeListener(historyChanged);
  ioThread.start();
  io = new Handler(ioThread.getLooper());
  colourThread.start();
  colour = new Handler(colourThread.getLooper());
  tapThread.start();
  taps = new Handler(tapThread.getLooper());
  // Compile the living colour shader now, so the first pull doesn't pay for it.
  io.post(PanelMesh::prepare);

  long version = 1;
  try { version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime / 1000; }
  catch (PackageManager.NameNotFoundException ignored) {}
  args = new Shizuku.UserServiceArgs(new ComponentName(this, CaptureUserService.class))
   .tag("clipboard_probe").daemon(true).processNameSuffix("capture")
   .debuggable(BuildConfig.DEBUG).version((int) version);

  capture = new HelperConnection<>((task, delay) -> main.postDelayed(task, delay),
   main::removeCallbacks, this::bindCapture, this::unbindCapture,
   s -> s.asBinder().pingBinder(), this::captureStateChanged);
  active = true;

  startForeground(NOTIFICATION, notification());
  try {
   sync = new SyncEngine(this, store, new SyncEngine.Host() {
    public void changed() { if (active && panel != null) refreshList(); }
    public boolean writeRemote(String text) throws Exception {
     ICaptureService service = syncCapture;
     if (service == null) return false;
     // The helper may have observed a local copy that our drain loop has not processed yet.
     // Preserve it rather than replacing it during that small window.
     try {
      for (Bundle event : service.pending())
       if (!"error".equals(event.getString("kind")) && !event.getBoolean("recovered")) return false;
      service.setText(text); currentText = text; currentFile = null; return true;
     } catch (RemoteException | RuntimeException unavailable) {
      syncCapture=null;main.post(()->{if(active)capture.failedService(service);});return false;
     }
    }
    public boolean writeRemoteImage(File file,String mime) throws Exception {
     ICaptureService service=syncCapture;if(service==null)return false;
     try {
      for(Bundle event:service.pending())if(!"error".equals(event.getString("kind"))&&!event.getBoolean("recovered"))return false;
      putImage(service,file,mime);currentFile=file.getName();currentText=null;return true;
     }catch(RemoteException|RuntimeException unavailable){syncCapture=null;main.post(()->{if(active)capture.failedService(service);});return false;}
    }
   });
  } catch (Exception e) { Log.e(TAG, "Sync storage could not be opened", e); }
  if (sync != null) {
   SyncEngine engine = sync;
   recordings = new RecordingWatcher(this, new RecordingWatcher.Sink() {
    public boolean wanted() { return engine.configured() && engine.enabled() && !engine.pinsOnly() && SyncVideos.sending(OverlayService.this); }
    public boolean recorded(Uri uri, String name, long size, long duration, int width, int height) { return engine.videos().recorded(uri, name, size, duration, width, height); }
   });
   main.post(recordingCheck);
  }
  Shizuku.addBinderReceivedListenerSticky(received);
  Shizuku.addBinderDeadListener(died);
  Shizuku.addRequestPermissionResultListener(permission);
  main.post(pulse);

  thumbnails = new Thumbnails();
  main.postDelayed(this::warmThumbnails, 2000);
  slide = new Spring(0f, 0.001f, this::slideMoved);
  motion = new SideMotion(this);
  edge = new EdgeHandle(this, windows, edgeHost);
  hostEdge();
  HandleAccessibility.listen(edgeHostChanged);
  edgePrefs = EdgeSettings.prefs(this);
  edgePrefs.registerOnSharedPreferenceChangeListener(edgeChanged);
  edge.apply(EdgeSettings.load(this));
  sampleTint();
 }

 /** Keeps a Match app handle in the colour of the app on screen: its icon's colour as Quick apps' glow
  *  uses (Icon; on the home screen the wallpaper's colour, as GestureControl's panels) or the accent
  *  on screen (Accent), else the screen's main colour. The shell helper names
  *  the focused app and captures a tiny scaled-down frame, so pixels never reach this process. Nothing is captured while the handle
  *  is hidden, the panel covers it or the screen is off, and the loop ends when Match app is off. */
 private void sampleTint() {
  main.removeCallbacks(tintTick);
  if (!active || edge == null || !edge.adaptive()) return;
  main.postDelayed(tintTick, tintFailing ? TINT_RETRY : TINT_INTERVAL);
  int[] areas = edge.sampleAreas();
  ICaptureService service = capture.service();
  if (areas == null || service == null || tintSampling || !getSystemService(PowerManager.class).isInteractive()) return;
  tintSampling = true;
  String follow = edge.settings().follow;
  io.post(() -> {
   int brand = 0;
   int[] colors = null;
   // Without the focused app (an older helper or Android) the screen's colour still works.
   try {
    String app = "icon".equals(follow) ? service.focusedApp() : null;
    if (app != null) brand = appColor(app);
    else if ("icon".equals(follow) && service.onHome()) brand = wallpaperColor();
   } catch (RemoteException | RuntimeException e) { if (BuildConfig.DEBUG) Log.d(TAG, "focused app unknown", e); }
   try {
    // With the app's own colour known, only the strip behind the handle is still needed.
    colors = service.sampleColors(brand != 0 && areas.length > 4 ? Arrays.copyOfRange(areas, areas.length - 4, areas.length) : areas);
   } catch (RemoteException | RuntimeException e) { if (!tintFailing) Log.w(TAG, "handle colour sample failed", e); }
   int[] sampled = colors;
   int appColor = brand;
   PanelPalette grownPalette = brand != 0 ? grow(brand) : null;
   main.post(() -> {
    tintSampling = false;
    if (grownPalette != null) { appPalette = grownPalette; appPaletteAt = SystemClock.uptimeMillis(); }
    tintFailing = sampled == null || sampled.length == 0;
    if (!active || edge == null || tintFailing) return;
    // Each area reports its accent, then its most common colour; the last area is behind the handle.
    int accent = "accent".equals(follow) ? sampled[0] : 0;
    edge.tint(appColor != 0 ? appColor : accent != 0 ? accent : sampled[1], sampled[sampled.length - 1]);
   });
  });
 }

 /** A palette grown from an app's colour, cached per colour (io and colour threads). */
 private synchronized PanelPalette grow(int color) {
  PanelPalette known = grown.get(color);
  if (known == null) { known = PanelPalette.seeded("app", color); grown.put(color, known); }
  return known;
 }

 /** "From the app": finds the app under the sheet and its colour off the main thread. The answer
  *  recolours this sheet only while it is not yet in sight (parked, or about to rise); otherwise it
  *  is kept for the next open, so the sheet never changes colour in front of you. Apps with
  *  black-and-white icons keep Aurora; the home screen takes the wallpaper's colour. */
 private void lookupAppPalette() {
  int lookup = ++colourLookup;
  colour.post(() -> {
   if (lookup != colourLookup) return;
   Integer color = null;
   String pkg = HandleAccessibility.foregroundPackage();
   ICaptureService service = capture.service();
   try {
    if (pkg == null && service != null) pkg = service.focusedApp();
    // Our own panel host in front says nothing about the app below.
    if (pkg != null && pkg.equals(getPackageName())) pkg = null;
    if (pkg != null && pkg.equals(home())) color = wallpaperColor();
    else if (pkg != null) color = appColor(pkg);
    else if (service != null && service.onHome()) color = wallpaperColor();
   } catch (RemoteException | RuntimeException e) { if (BuildConfig.DEBUG) Log.d(TAG, "app colour unknown", e); }
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "app colour " + pkg + " " + (color == null ? "unknown" : Integer.toHexString(color)));
   if (color == null) return;
   PanelPalette found = grow(color);
   main.post(() -> {
    if (lookup != colourLookup) return;
    if (panel == null || panelClosing || style == null || !style.living || !style.fromApp) return;
    if (found.base == style.palette.base && found.lights[0] == style.palette.lights[0]) return;
    boolean unseen = warming || (side ? slide.value() < 0.05f : panelCard != null && panelCard.getAlpha() < 0.1f);
    if (unseen && !reordering) retint(found);
   });
  });
 }

 /** The default home app's package, looked up once (io thread). */
 private String home() {
  if (homePackage == null) {
   android.content.pm.ResolveInfo info = getPackageManager().resolveActivity(
    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
   homePackage = info == null || info.activityInfo == null ? "" : info.activityInfo.packageName;
  }
  return homePackage;
 }

 /** Gives the not-yet-seen living sheet a new palette: the glass, the filter capsule, the title, the
  *  header and search, and every card take the new colours. */
 private void retint(PanelPalette palette) {
  style.palette = palette;
  if (aurora instanceof PanelMesh) ((PanelMesh) aurora).setPalette(palette);
  if (titleView != null) style.paintGradient(titleView);
  if (countLabel != null) countLabel.setTextColor(style.ink(MUTED));
  if (moreButton != null) moreButton.setImageTintList(ColorStateList.valueOf(style.ink(MUTED)));
  if (closeButton != null) closeButton.setImageTintList(ColorStateList.valueOf(style.ink(TEXT)));
  if (searchGlass != null) searchGlass.setImageTintList(ColorStateList.valueOf(style.ink(FAINT)));
  if (searchBox != null) { searchBox.setTextColor(style.ink(TEXT)); searchBox.setHintTextColor(style.ink(FAINT)); searchBox.setHighlightColor(style.tint(0x55)); }
  if (chipDroplet != null) chipDroplet.setColours(style.chipText(false), style.chipText(true), palette.capsuleStart, palette.capsuleEnd,
   PanelPalette.withAlpha(palette.accent, 0x66));
  if (!previewing) refreshList();
 }

 /** Home's colour from the wallpaper, the one GestureControl's panels take there, so every home page
  *  shows the same colour instead of whatever widget or icons fill that page; 0 for a grey wallpaper. */
 private int wallpaperColor() {
  WallpaperColors colors = WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM);
  if (colors == null) return 0;
  return ScreenTint.wallpaperColor(colors.getPrimaryColor().toArgb(),
   colors.getSecondaryColor() == null ? 0 : colors.getSecondaryColor().toArgb(),
   colors.getTertiaryColor() == null ? 0 : colors.getTertiaryColor().toArgb());
 }

 /** An app's signature colour from its icon, or 0 for black and white icons; read once per app on
  *  the io thread. */
 private int appColor(String pkg) {
  Integer known = appColors.get(pkg);
  if (known != null) return known;
  int color = 0;
  try {
   Drawable icon = getPackageManager().getApplicationIcon(pkg);
   Bitmap bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
   icon.setBounds(0, 0, 32, 32);
   icon.draw(new Canvas(bitmap));
   int[] pixels = new int[32 * 32];
   bitmap.getPixels(pixels, 0, 32, 0, 0, 32, 32);
   bitmap.recycle();
   color = ScreenTint.iconColor(pixels, 18f);
  } catch (PackageManager.NameNotFoundException | RuntimeException e) {
   if (BuildConfig.DEBUG) Log.d(TAG, "no icon colour for " + pkg, e);
  }
  if (BuildConfig.DEBUG) Log.d(TAG, "icon colour " + pkg + " " + Integer.toHexString(color));
  appColors.put(pkg, color);
  return color;
 }

 private void applyHistorySettings() {
  HistorySettings history = HistorySettings.load(this);
  try { if (store.setLimits(history.maxAgeMillis(), history.imageBytes()) > 0 && panel != null) refreshList(); }
  catch (IllegalStateException e) { Log.e(TAG, "history limits could not be saved", e); }
 }

 /** Lets clips that outlived the chosen period leave before the panel shows them. */
 private void expireHistory() {
  try { store.expire(); } catch (IllegalStateException e) { Log.e(TAG, "expired history could not be saved", e); }
 }

 private void warmThumbnails() {
  if (!active) return;
  List<File> files = new ArrayList<>();
  for (ClipStore.Item it : store.snapshot())
   if (("image".equals(it.kind) || VideoClips.is(it)) && it.file != null) files.add(new File(store.imageDir(), it.file));
  thumbnails.warm(files);
 }

 @Override public void onTrimMemory(int level) {
  super.onTrimMemory(level);
  // Hiding the panel's host also reports a trim level; only real memory pressure drops the images.
  if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND)
   thumbnails.clear();
 }

 @Override public void onConfigurationChanged(android.content.res.Configuration config) {
  super.onConfigurationChanged(config);
  if (edge != null) edge.relayout();
 }

 @Override public int onStartCommand(Intent intent, int flags, int startId) {
  String action = intent == null ? null : intent.getAction();
  if (ACTION_STOP.equals(action)) {
   CaptureSettings.setEnabled(this, false);
   active = false;
   capture.stop();
   // An explicit stop also stops capture; an ordinary service recreation only detaches.
   try { Shizuku.unbindUserService(args, null, true); } catch (Throwable ignored) {}
   stopSelf();
   return START_NOT_STICKY;
  }
  CaptureSettings.setEnabled(this, true);
  return START_STICKY;
 }

 /** The handle lives in the accessibility service's trusted window while that service is on. */
 private final Runnable edgeHostChanged = () -> { if (active) hostEdge(); };

 private void hostEdge() {
  WindowManager trusted = HandleAccessibility.windows();
  edge.host(trusted != null ? trusted : windows, trusted != null);
 }

 @Override public void onDestroy() {
  if (island != null) { island.release(); island = null; }
  active = false;
  HandleAccessibility.unlisten(edgeHostChanged);
  main.removeCallbacksAndMessages(null);
  Shizuku.removeBinderReceivedListener(received);
  Shizuku.removeBinderDeadListener(died);
  Shizuku.removeRequestPermissionResultListener(permission);
  capture.stop();
  syncCapture = null;
  if (recordings != null) recordings.stop();
  if (sync != null) sync.stop();
  removePanelImmediately();
  edgePrefs.unregisterOnSharedPreferenceChangeListener(edgeChanged);
  historyPrefs.unregisterOnSharedPreferenceChangeListener(historyChanged);
  edge.release();
  thumbnails.stop();
  store.finishDeletion();
  ioThread.quitSafely();
  colourThread.quitSafely();
  tapThread.quitSafely();
  super.onDestroy();
 }

 @Override public IBinder onBind(Intent intent) { return panelBinder; }

 /** The visible Activity owns dismissal, while this service keeps capture running independently. */
 /** Watching follows the video permission, which can be granted at any time (Settings, the sync screen). */
 private final Runnable recordingCheck = new Runnable() { public void run() { if (!active || recordings == null) return; recordings.sync(); main.postDelayed(this, 60_000); } };
 final class PanelBinder extends Binder {
  SyncEngine sync() { return sync; }
  void recordingsChanged() { if (recordings != null) recordings.sync(); }
  void toggleFor(TrampolineActivity owner) {
   if (!active || !owner.wantsPanel()) return;
   if (warming) removePanelImmediately(); // Only built under a finger, never shown.
   if (panelOwner != null && panelOwner != owner) removePanelImmediately();
   if (panelClosing) {
    // Reopening the same host cancels the old exit without finishing that host.
    panelOwner = null;
    removePanelImmediately();
   } else if (panel != null) {
    removePanel();
    return;
   }
   panelOwner = owner;
   side = false;
   showPanel();
  }

  /** A side sheet opens under the finger at once; its host Activity arrives a moment later and
   *  takes over dismissal, exactly as it does for the bottom sheet. */
  void adopt(TrampolineActivity owner) {
   if (!active || !owner.wantsPanel() || panelOwner == owner) return;
   if (panel != null && side && !warming && !panelClosing && panelOwner == null) panelOwner = owner;
   else owner.finish(); // The pull was released closed before the host was ready.
  }

  void previewEdge(boolean on) { if (edge != null) edge.setPreview(on); }

  /** Plays the side sheet's opening from the settings screen, so each style can be seen for real. */
  void previewSide() { if (active && panel == null) openSide(false); }

  /** Opens the sheet, lets it rest a moment, then dismisses it with the chosen closing. */
  void previewClosing() {
   if (!active || panel != null) return;
   openSide(false);
   View opened = panel;
   main.postDelayed(() -> { if (panel == opened && opened != null && !panelClosing) removePanel(); }, 1300);
  }

  void ownerLeft(TrampolineActivity owner) {
   // Late lifecycle callbacks from an older Activity cannot close a newer panel.
   if (panelOwner == owner) removePanelImmediately();
  }
 }

 // ----- Edge handle -----

 private final EdgeHandle.Host edgeHost = new EdgeHandle.Host() {
  public void pressed() { warmSide(); }
  public void abandoned() { if (warming) removePanelImmediately(); }
  public void pullStarted() {
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "edge pull started warming=" + warming);
   openSide(true);
  }
  public void pulled(float fromEdge) {
   if (!pulling || panel == null || panelClosing) return;
   pullDistance = fromEdge;
   if (panelCard.isLaidOut()) followPull(pullOpenness(fromEdge));
  }
  public void released(float inwardVelocity, float travelled) {
   pullTravel = travelled;
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "edge release v=" + inwardVelocity + " open=" + slide.value() +
    " peak=" + pullPeak + " pulling=" + pulling + " laid=" + (panelCard != null && panelCard.isLaidOut()));
   if (!pulling) return;
   pulling = false;
   if (panel == null || panelClosing) return;
   // A flick can end before the sheet's first frame; it settles from there instead.
   if (panelCard.isLaidOut()) settleSide(inwardVelocity, true); else earlyRelease = inwardVelocity;
  }
  public void tapped(float x, float y, boolean injected) { replayTap(x, y, injected); }
  public void activated() { openSide(false); }
 };

 /** Builds the side sheet, parked past the edge, the moment a finger lands on the handle. By the
  *  time the swipe is recognised its window has drawn and the blur behind it is live, so the blur
  *  ramps with the pull instead of snapping in a few frames late. */
 private void warmSide() {
  if (!active || panel != null || edge.settings() == null) return;
  side = true;
  sideLeft = edge.settings().left;
  pulling = false;
  pullDistance = 0f;
  pullPeak = 0f;
  earlyRelease = Float.NaN;
  warming = true;
  showPanel();
 }

 private void openSide(boolean interactive) {
  if (!active || edge.settings() == null) return;
  pulling = interactive;
  if (panel != null && warming) {
   warming = false;
   presentPanel();
  } else if (panel == null) {
   side = true;
   sideLeft = edge.settings().left;
   pullDistance = 0f;
   pullPeak = 0f;
   earlyRelease = Float.NaN;
   showPanel();
  } else { pulling = false; return; }
  if (panel == null) { pulling = false; return; }
  try {
   startActivity(new Intent(this, TrampolineActivity.class).setAction(TrampolineActivity.ACTION_OPEN)
    .putExtra(TrampolineActivity.EXTRA_ADOPT, true)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
  } catch (RuntimeException e) {
   // Without a host the panel still closes on Back, outside taps and the system dismiss broadcast.
   Log.w(TAG, "panel host unavailable", e);
  }
 }

 /** The sheet's inner edge stays under the finger; past fully open it resists like a rubber band. */
 private float pullOpenness(float fromEdge) {
  float p = fromEdge / sideTravel();
  return p <= 1f ? p : 1f + 0.07f * (1f - (float) Math.exp(-(p - 1f) * 2.5f));
 }

 private float sideTravel() { return panelCard == null ? 1f : Math.max(1f, panelCard.getWidth() + dp(10)); }

 private void followPull(float p) {
  pullPeak = Math.max(pullPeak, p);
  slide.snap(p);
 }

 /** Settles the way the gesture was heading: a pull from the handle opens and a push back by the
  *  header closes, however short or slow, unless the finger really came back (40% of the way and
  *  about 24 dp) or returned to where it started. Neither distance nor lift-off speed can decide:
  *  thumbs slow down before lifting, so a threshold made short, lazy pulls snap back (Pixel,
  *  2026-09-28: 14% out at 52 dp/s), and a flicking thumb rolls back as it leaves the glass, so
  *  its last sample often points the wrong way (21-32% out, lifting at 430-750 dp/s outward). */
 private void settleSide(float inwardVelocity, boolean opening) {
  float p = slide.value();
  boolean open;
  if (opening) {
   // "Back where it started" is measured from the touch, not the screen edge: a short flick
   // begun right at the edge lifted 10 dp in and read as a return (Pixel, 2026-09-28).
   float back = pullPeak - p;
   open = pullTravel > dp(4) && !(back > 0.07f && back > 0.4f * pullPeak);
  } else {
   float back = p - pushLow;
   open = p > 0.97f || (back > 0.07f && back > 0.4f * (1f - pushLow));
  }
  // Keep the finger's speed only when it agrees with the way the sheet is going.
  float velocity = inwardVelocity / sideTravel();
  velocity = open ? Math.min(4.5f, Math.max(0f, velocity)) : Math.max(-8f, Math.min(0f, velocity));
  float[] spring = motion.openSpring();
  if (open) slide.animateTo(1f, velocity, spring[0], spring[1], null);
  else closeSide(velocity, 380f);
 }

 /** A finger pushing the sheet shut closes at 380, quick enough to keep up with the push; Reverse
  *  closes at the opening's pace ({@link SideMotion#reverseStiffness}). */
 private void closeSide(float velocity, float stiffness) {
  closeClipMenu();
  View closing = panel;
  panelClosing = true;
  hideKeyboard();
  // Aimed a little past the edge so the sheet leaves with momentum instead of creeping out.
  slide.animateTo(-0.12f, Math.min(0f, velocity), stiffness, 1f, () -> { if (panel == closing) removePanelImmediately(); });
 }

 /** The panel is closing: the clip menu leaves with it rather than staying up over the closing sheet. */
 private void closeClipMenu() {
  if (clipMenu != null && clipMenu.isOpen()) clipMenu.close(null);
 }

 /** A dismissal (Back, an outside tap, a copy) plays the chosen closing. A finger pushing the sheet
  *  away runs the opening backwards instead, since the finger is holding it. */
 private void dismissSide() {
  EdgeSettings settings = edge.settings();
  String closing = settings == null ? SideMotion.CLOSINGS[0] : settings.closing;
  if (SideMotion.CLOSINGS[0].equals(closing)) { closeSide(0f, motion.reverseStiffness()); return; }
  float pace = settings == null ? 1f : settings.closeSpeed / 100f / settings.debugSlow;
  View closingPanel = panel;
  panelClosing = true;
  hideKeyboard();
  slide.cancel();
  dismissal = ValueAnimator.ofFloat(0f, 1f).setDuration(Math.round(SideMotion.closingMillis(closing) / pace));
  dismissal.setInterpolator(new android.view.animation.LinearInterpolator());
  dismissal.addUpdateListener(a -> {
   float t = (float) a.getAnimatedValue();
   motion.closePose(closing, t);
   applyBackdrop(1f - t * t * (3f - 2f * t));
  });
  dismissal.addListener(new android.animation.AnimatorListenerAdapter() {
   @Override public void onAnimationEnd(android.animation.Animator animation) {
    if (panel != closingPanel) return;
    removePanelImmediately();
    if ("handle".equals(closing)) edge.swallow();
   }
  });
  dismissal.start();
 }

 private void slideMoved(float openness) {
  applyOpenness(openness);
  // The last few pixels of a critically damped close are invisible; don't wait them out.
  if (panelClosing && side && openness < 0.006f) removePanelImmediately();
 }

 /** Glass, blur and content all follow one number, so every frame of a pull stays coherent. */
 /** The sheet's glass, with the hinge light on top while a living side sheet opens. */
 private Drawable shell(boolean blurred) {
  Drawable glass = style.glass(blurred, (Drawable) aurora);
  return seam == null ? glass : new android.graphics.drawable.LayerDrawable(new Drawable[]{glass, seam});
 }

 private void applyOpenness(float p) {
  if (panelCard == null || !side) return;
  if (seam != null) seam.setOpenness(p);
  // The colour sits deeper than the glass: it lags the opening a little and settles with the spring
  // (overshooting a touch past open sends it the other way).
  if (aurora instanceof PanelMesh) ((PanelMesh) aurora).setSlosh(-(1f - Math.max(-0.2f, Math.min(1.15f, p))) * dp(70));
  motion.pose(p);
  applyBackdrop(Math.max(0f, Math.min(1f, p)));
 }

 /** Cards added after the first frame join the sheet's current pose. */
 private void applyParallax(float p) {
  if (side && panelCard != null) motion.pose(p);
 }

 /** Hands a tap on the handle to the app underneath through the shell helper. The handle stops
  *  taking touches until the injected tap has been sent and dispatched below it, and
  *  {@link TapReplayGate} never replays a tap that is itself a replay, so one tap is one tap. */
 private void replayTap(float x, float y, boolean injected) {
  ICaptureService service = capture.service();
  if (service == null) return;
  if (!tapGate.begin(x, y, injected, SystemClock.uptimeMillis())) {
   Log.i(TAG, "edge tap not replayed: a replay is in flight or this is its echo");
   return;
  }
  int token = ++tapReplay;
  long asked = SystemClock.uptimeMillis();
  Runnable restore = () -> {
   if (token == tapReplay && !tapGate.pending(SystemClock.uptimeMillis())) edge.passTap(false, null);
  };
  // The tap goes out only once the handle's untouchable window has reached the input system.
  edge.passTap(true, () -> taps.post(() -> {
   try { service.tap(x, y); } catch (RemoteException | RuntimeException e) { Log.w(TAG, "tap replay failed", e); }
   finally { tapGate.landed(SystemClock.uptimeMillis()); }
   Log.i(TAG, "edge tap replayed " + (SystemClock.uptimeMillis() - asked) + " ms after the handle let go");
   // Injection is asynchronous: give the up event time to be dispatched before touches return.
   main.postDelayed(restore, 150);
  }));
  main.postDelayed(restore, TapReplayGate.STUCK_MS); // Watchdog if the helper never answers.
 }

 // ----- Shizuku capture wiring -----

 private void connect() {
  if (!active || !canCapture()) return;
  capture.connect();
 }

 private boolean canCapture() {
  try {
   if (!Shizuku.pingBinder()) {
    capture.stop();
    setCaptureStatus("Capture paused · start Shizuku");
    return false;
   }
   if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
    capture.stop();
    setCaptureStatus("Capture paused · allow Shizuku access");
    return false;
   }
   return true;
  } catch (RuntimeException e) {
   capture.stop();
   setCaptureStatus("Capture paused · waiting for Shizuku");
   return false;
  }
 }

 private void bindCapture(HelperConnection.Callback<ICaptureService> callback) {
  // Availability may have changed since a retry was scheduled.
  if (!active || !canCapture()) { capture.stop(); return; }
  ServiceConnection candidate = new ServiceConnection() {
   public void onServiceConnected(ComponentName n, IBinder binder) {
    if (!active || bindingConnection != this) return;
    ICaptureService remote = ICaptureService.Stub.asInterface(binder);
    io.post(() -> {
     boolean listening = false;
     try {
      listening = remote != null && remote.status().getBoolean("listening");
      if (!listening && remote != null) {
       // A process that failed to register its listener must be replaced, not reused forever.
       try { remote.destroy(); } catch (RemoteException ignored) {}
      }
     } catch (Exception e) { Log.w(TAG, "capture health check failed", e); }
     boolean ready = listening;
     main.post(() -> callback.connected(ready ? remote : null));
    });
   }
   public void onServiceDisconnected(ComponentName n) { callback.disconnected(); }
  };
  bindingConnection = candidate;
  Shizuku.bindUserService(args, candidate);
 }

 private void unbindCapture() {
  ServiceConnection old = bindingConnection;
  bindingConnection = null;
  if (old != null) Shizuku.unbindUserService(args, old, false);
 }

 private void captureStateChanged(HelperConnection.State state) {
  syncCapture = state == HelperConnection.State.READY ? capture.service() : null;
  Log.i(TAG, "capture " + state);
  if (!active) return;
  switch (state) {
   case READY -> { setCaptureStatus("Capturing copies"); drain(); }
   case CONNECTING -> setCaptureStatus("Connecting to Shizuku…");
   case RETRYING -> setCaptureStatus("Capture paused · reconnecting…");
   case IDLE -> setCaptureStatus("Capture paused");
  }
 }

 private void setCaptureStatus(String value) {
  if (value.equals(captureStatus)) return;
  captureStatus = value;
  if (active) getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
 }

 private void drain() {
  ICaptureService s = capture.service();
  if (!active || s == null || draining) return;
  draining = true;
  io.post(() -> {
   try {
    boolean added = drainCaptures(s);
    if (added) main.post(() -> { if (active && panel != null) refreshList(); });
   } catch (Throwable e) {
    Log.e(TAG, "drain failed", e);
    if (e instanceof RemoteException) main.post(() -> { if (active) capture.failedService(s); });
   } finally {
    main.post(() -> draining = false);
   }
  });
 }

 /** One production batch, also exercised with an isolated helper in device failure checks. */
 boolean drainCaptures(ICaptureService s) throws Exception {
  List<Bundle> items = s.pending();
  long last = 0;
  boolean added = false;
  for (Bundle b : items) {
   long id = b.getLong("id");
   String kind = b.getString("kind");
   if ("text".equals(kind) || "image".equals(kind)) {
    String file = "image".equals(kind) ? saveImage(s, id, b.getString("value")) : null;
    long storedId = store.add(kind, b.getString("value"), file);
    // Failure checks drive this method on a service that never ran onCreate.
    if (file != null && thumbnails != null) thumbnails.warm(List.of(new File(store.imageDir(), file)));
    currentText = "text".equals(kind) ? b.getString("value") : null;
    currentFile = file;
    if (sync != null && "text".equals(kind))
     sync.captured(storedId, b.getString("value"), b.getString("session", "legacy"), id, b.getBoolean("recovered"), b.getLong("elapsed"));
    if(sync!=null&&"image".equals(kind))sync.capturedImage(storedId,b.getString("session","legacy"),id,b.getBoolean("recovered"),b.getLong("elapsed"));
    added = true;
   }
   if ("sensitive".equals(kind) || "empty".equals(kind)) { currentText = null; currentFile = null; }
   if (sync != null && ("sensitive".equals(kind) || "empty".equals(kind)))
    sync.localClipboardChanged(b.getLong("elapsed"));
   last = id;
  }
  if (last > 0) s.acknowledge(last);
  return added;
 }

 private String saveImage(ICaptureService s, long id, String mime) throws Exception {
  String ext = mime == null ? "bin" : mime.substring(mime.indexOf('/') + 1).replaceAll("[^a-zA-Z0-9.+-]", "_");
  File file = File.createTempFile("capture-", ".tmp", store.imageDir());
  MessageDigest digest = MessageDigest.getInstance("SHA-256");
  try (ParcelFileDescriptor pfd = s.openImage(id);
       InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
       OutputStream out = new FileOutputStream(file)) {
   byte[] buffer = new byte[64 << 10];
   for (int n; (n = in.read(buffer)) != -1; ) {
    out.write(buffer, 0, n);
    digest.update(buffer, 0, n);
   }
  } catch (Exception e) {
   file.delete();
   throw e;
  }
  StringBuilder hash = new StringBuilder();
  for (byte b : digest.digest()) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
  File saved = new File(store.imageDir(), hash + "." + ext);
  if (saved.exists()) file.delete();
  else if (!file.renameTo(saved)) { file.delete(); throw new IOException("Could not save image"); }
  return saved.getName();
 }

 // ----- Floating panel -----

 // The drag-to-close handle is a shortcut; the close button offers the same action to every user.
 // A side sheet sits on the physical screen edge its handle uses, whatever the reading direction.
 @android.annotation.SuppressLint({"ClickableViewAccessibility", "RtlHardcoded"})
 private void showPanel() {
  expireHistory();
  notePasteTarget();
  boolean sideSheet = side;
  panelKeyboard = !sideSheet;
  searchQuery = "";
  previewing = false;workspaceIme=false;arrangingPins=false;glideNext=false;
  if (clipMenu != null) { clipMenu.dismissNow(); clipMenu = null; }
  menuHeldRefresh = false;
  // A side sheet fans its content in with the pull instead of the bottom sheet's staggered rise.
  animateCards = !sideSheet;
  style = new PanelStyle(this);
  // The panel opens on your pins; Pinned Workspace already shows them above its Recent list.
  filter = style.layout == PanelLayout.WORKSPACE ? "recent" : "pinned";
  if (style.living && style.fromApp) {
   // Match app sampled the app under the handle a moment ago: open in its colours straight away.
   if (appPalette != null && SystemClock.uptimeMillis() - appPaletteAt < 1500) style.palette = appPalette;
   lookupAppPalette();
  }
  depthCards.clear(); depthX = depthY = 0f;
  if (style.optics) {
   if (glassTilt == null) glassTilt = new GlassTilt(this);
   glassTilt.setListener((x, y) -> { depthX = x; depthY = y; for (View card : depthCards) shiftText(card); });
   glassTilt.start();
  }
  blurStrength = PanelTheme.blur(this) / 100f;
  blurred = blurStrength > 0f && windows.isCrossWindowBlurEnabled();
  backdropLevel = 0f;
  int sideHeight = (int) (getResources().getDisplayMetrics().heightPixels * (style.smoked ? 0.80f : 0.74f));
  FrameLayout scrim = new FrameLayout(this) {
   @Override protected void onMeasure(int widthSpec, int heightSpec) {
    if (panelCard != null) {
     int available = Math.max(dp(160), MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom() - dp(28));
     int maximum = (int) (getResources().getDisplayMetrics().heightPixels * 0.66f);
     // The side sheet keeps one tall size and only gives way to the keyboard.
     panelCard.getLayoutParams().height = sideSheet ? Math.min(available, sideHeight)
      : previewing ? Math.min(available, maximum) : ViewGroup.LayoutParams.WRAP_CONTENT;
    }
    super.onMeasure(widthSpec, heightSpec);
   }
   @Override public boolean dispatchKeyEvent(KeyEvent event) {
    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP && clipMenu != null && clipMenu.isOpen()) {
     clipMenu.close(null);
     return true;
    }
    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
     if (previewing) closePreview(); else removePanel();
     return true;
    }
    return super.dispatchKeyEvent(event);
   }
   @Override public boolean onInterceptTouchEvent(MotionEvent event) {
    // Keep a closing card from accepting a second copy/delete tap.
    return panelClosing || super.onInterceptTouchEvent(event);
   }
  };
  scrim.setOnClickListener(v -> removePanel()); // tap outside the card closes
  // Drawn glass glows a little past the sheet's edge.
  if (style.optics) scrim.setClipChildren(false);
  scrim.setFocusableInTouchMode(true);
  scrim.setOnKeyListener((v, code, ev) -> {
   if (code == KeyEvent.KEYCODE_BACK && ev.getAction() == KeyEvent.ACTION_UP) { removePanel(); return true; }
   return false;
  });

  LinearLayout card = new LinearLayout(this) {
   @Override protected void onMeasure(int widthSpec, int heightSpec) {
    int maximum = sideSheet ? Integer.MAX_VALUE : (int) (getResources().getDisplayMetrics().heightPixels * 0.66f);
    int limit = Math.min(MeasureSpec.getSize(heightSpec), maximum);
    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.getMode(heightSpec)));
   }
  };
  card.setOrientation(LinearLayout.VERTICAL);
  aurora = style.light(style.dp(style.shellCorner()), blurred);
  int handleColour = sideSheet && style.living && edge != null ? edge.color() : 0;
  seam = handleColour != 0 ? new PanelDrawables.Seam(getResources().getDisplayMetrics().density, dp(34), handleColour, sideLeft) : null;
  card.setBackground(shell(blurred));
  card.setClickable(true); // swallow taps so they don't fall through to the scrim
  if (style.smoked && !style.optics) card.setElevation(dp(16));
  card.setPadding(dp(style.smoked ? 18 : 16), dp(8), dp(style.smoked ? 18 : 16), dp(12));
  // The list reaches into this padding so the glow under the clip on the clipboard can fade out.
  if (style.living) {
   card.setClipToPadding(false);
   // ...but nothing (a swiped card, a glow) draws past the glass's rounded edge. Morph sets its own
   // outline when it runs.
   float corner = style.dp(style.shellCorner());
   card.setOutlineProvider(new ViewOutlineProvider() {
    @Override public void getOutline(View v, android.graphics.Outline outline) { outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), corner); }
   });
   card.setClipToOutline(true);
  }
  int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.66f);
  FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
   ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
  cardLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
  cardLp.setMargins(dp(10), dp(12), dp(10), dp(14));
  // On a Fold's inner screen or a tablet the panel stays a comfortable width, in two columns.
  int screenDp = getResources().getConfiguration().screenWidthDp;
  if (screenDp > 880) cardLp.width = dp(860);
  if (sideSheet) {
   cardLp.width = PanelWidth.pixels(this, getResources().getDisplayMetrics().widthPixels);
   cardLp.height = sideHeight;
   cardLp.gravity = Gravity.CENTER_VERTICAL | (sideLeft ? Gravity.LEFT : Gravity.RIGHT);
   cardLp.setMargins(dp(10), dp(12), dp(10), dp(12));
  }

  // The side sheet holds pages (Clipboard, then Calculator) that slide inside the one pane of glass;
  // the clipboard's pieces go in its first page, which takes over the glass's padding.
  LinearLayout column = card;
  sidePager = null; calcPanel = null; pageDots = null;
  if (sideSheet) {
   boolean calculator = CalcPanel.enabled(this);
   column = new LinearLayout(this);
   column.setOrientation(LinearLayout.VERTICAL);
   column.setPadding(card.getPaddingLeft(), card.getPaddingTop(), card.getPaddingRight(), card.getPaddingBottom() + (calculator ? dp(14) : 0));
   if (style.living) column.setClipToPadding(false);
   pagePadding = new int[]{column.getPaddingLeft(), column.getPaddingTop(), column.getPaddingRight(), column.getPaddingBottom()};
   card.setPadding(0, 0, 0, 0);
   FrameLayout stage = new FrameLayout(this);
   SheetPager pager = new SheetPager(this, sideLeft, style.dp(style.shellCorner()), calculator ? 2 : 1, pagerHost);
   pager.addView(column, new FrameLayout.LayoutParams(-1, -1));
   stage.addView(pager, new FrameLayout.LayoutParams(-1, -1));
   if (calculator) {
    pageDots = new PageDots(this, style.accent(), style.ink(FAINT), () -> pager.go(pager.page() == 0 ? 1 : 0));
    FrameLayout.LayoutParams dotsLp = new FrameLayout.LayoutParams(dp(72), dp(22), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    dotsLp.bottomMargin = dp(5);
    stage.addView(pageDots, dotsLp);
   }
   card.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
   sidePager = pager;
   // "Opens on: Last used" starts on the calculator when that's where the sheet was left. It is
   // built now, while the sheet is still parked under the finger, rather than on first touch.
   if (calculator && CalcPanel.opensOnLast(this) && CalcPanel.lastPage(this) == 1) {
    addCalcPage(pager);
    pager.jump(1);
   }
  }
  panelColumn = column;
  FrameLayout grab = new FrameLayout(this);
  if (!sideSheet || (style.smoked && !style.liquid)) {
   View handle = new View(this);
   if (style.smoked) {
    GradientDrawable finish = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
     new int[]{0xFF8F929E,0xFF898B98,0xFF616372,0xFF5B5D6C,0xFF565966,0xFF575965,0xFF545562,0xFF222530});
    finish.setCornerRadius(dp(3)); handle.setBackground(finish);
   } else handle.setBackground(style.rounded(0x4DFFFFFF, 3, 0, 0));
   grab.addView(handle, new FrameLayout.LayoutParams(dp(style.smoked ? 44 : 40), dp(style.smoked ? 4 : 5), Gravity.CENTER));
  }
  grab.setContentDescription(sideSheet ? "Drag toward the edge to close" : "Drag down to close");
  column.addView(grab, new LinearLayout.LayoutParams(-1, dp(style.layout.concise()?6:sideSheet ? 16 : 22)));
  historyHeader = header();
  if (sideSheet) historyHeader.setContentDescription("Clipboard header · drag toward the edge to close");
  column.addView(historyHeader);
  // The side sheet's pager takes its sideways drags (pages, and the push shut toward the edge).
  if (!sideSheet) {
   View.OnTouchListener drag = dismissDrag();
   grab.setOnTouchListener(drag);
   historyHeader.setOnTouchListener(drag);
  }
  menuRow = menu();
  column.addView(menuRow);
  arrangeBar=arrangeBar();column.addView(arrangeBar);
  workspaceShelf=new LinearLayout(this);workspaceShelf.setOrientation(LinearLayout.VERTICAL);workspaceShelf.setVisibility(View.GONE);column.addView(workspaceShelf);
  searchField = searchField();
  column.addView(searchField);
  HorizontalScrollView chips = new HorizontalScrollView(this);
  chips.setHorizontalScrollBarEnabled(false);
  chips.setOverScrollMode(View.OVER_SCROLL_NEVER);
  chips.setHorizontalFadingEdgeEnabled(true);
  chips.setFadingEdgeLength(dp(20));
  chipRow = new LinearLayout(this);
  chipRow.setOrientation(LinearLayout.HORIZONTAL);
  // Drawn glass: the selected filter's light is one drop that flows between chips.
  chipDroplet = style.optics ? new ChipDroplet(getResources().getDisplayMetrics().density, style.chipText(false), style.chipText(true))
   : style.living ? new ChipDroplet(getResources().getDisplayMetrics().density, style.chipText(false), style.chipText(true),
     style.palette.capsuleStart, style.palette.capsuleEnd, PanelPalette.withAlpha(style.palette.accent, 0x66)) : null;
  if (chipDroplet != null) { chipDroplet.attach(chipRow); chipRow.setBackground(chipDroplet); }
  // The capsule's glow needs room around the chips (it reaches about 17 dp below a chip and 12 dp
  // above): the strip reaches into the sheet's padding on every side and pads itself back, so the
  // chips keep their place and the glow fades out before the strip's edge.
  if (style.living) chipRow.setPadding(dp(14), dp(12), dp(24 + 14), dp(18));
  chips.addView(chipRow);
  LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(-1, -2);
  chipsLp.topMargin = dp(style.living ? -2 : style.layout.concise()?8:style.smoked ? 12 : 4);
  if (style.living) chipsLp.leftMargin = chipsLp.rightMargin = -dp(14);
  chipsLp.bottomMargin = dp(style.living ? -16 : style.liquid ? 8 : 2);
  column.addView(chips, chipsLp);
  chipScroll = chips;
  recentHeading=style.text("Recent",13,MUTED,500);recentHeading.setPadding(dp(2),dp(12),0,dp(6));recentHeading.setVisibility(View.GONE);column.addView(recentHeading);

  ScrollView scroll = new ScrollView(this);
  historyScroll = scroll;
  if(style.layout==PanelLayout.WORKSPACE){scroll.setBackground(style.card(false,false,1));style.clip(scroll,18);}
  scroll.setVerticalScrollBarEnabled(false);
  // The living sheet's list stretches at its ends (Android 12's own stretch); the others stop dead.
  scroll.setOverScrollMode(style.living ? View.OVER_SCROLL_IF_CONTENT_SCROLLS : View.OVER_SCROLL_NEVER);
  if (style.living && aurora instanceof PanelMesh) {
   // The colour sits deeper than the glass: it drifts the other way, more slowly, as the list scrolls.
   PanelMesh depth = (PanelMesh) aurora;
   int reach = Math.round(getResources().getDisplayMetrics().heightPixels * 0.12f);
   scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> depth.setShift(-Math.min(reach, y * 0.12f)));
  }
  // Cards dissolve into the glass at the edges instead of being cut by the panel's corner.
  scroll.setVerticalFadingEdgeEnabled(true);
  scroll.setFadingEdgeLength(dp(28));
  scroll.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
  listColumn = new LinearLayout(this);
  listColumn.setOrientation(LinearLayout.VERTICAL);
  scroll.addView(listColumn);
  LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
  if (style.living && style.layout != PanelLayout.WORKSPACE) {
   // The list reaches 14 dp into the sheet's padding and pads itself back, so the glow under the
   // clip on the clipboard fades out instead of being cut flat at the list's edge.
   scrollLp.leftMargin = scrollLp.rightMargin = -dp(14);
   listColumn.setPadding(dp(14), 0, dp(14), 0);
   listColumn.setClipToPadding(false);
   listColumn.setClipChildren(false);
  } else if (style.living) {
   // Pinned Workspace keeps its glass list box, but a gliding row may still leave its own slot.
   listColumn.setClipChildren(false);
  }
  column.addView(scroll, scrollLp);
  previewColumn = new LinearLayout(this);
  previewColumn.setOrientation(LinearLayout.VERTICAL);
  previewColumn.setVisibility(View.GONE);
  column.addView(previewColumn, new LinearLayout.LayoutParams(-1, 0, 1));
  undoRow = new LinearLayout(this);
  undoRow.setGravity(Gravity.CENTER_VERTICAL);
  undoRow.setBackground(style.rounded(0x1FFFFFFF, 18, 0, 0));
  undoRow.setPadding(dp(16), dp(4), dp(4), dp(4));
  undoLabel = style.text("Clips deleted", 14, TEXT, 400);
  undoRow.addView(undoLabel, new LinearLayout.LayoutParams(0, -2, 1));
  TextView undo = style.text("Undo", 14, style.accent(), 600);
  undo.setPadding(dp(16), dp(12), dp(16), dp(12));
  undo.setBackground(style.ripple(null, 14));
  undo.setOnClickListener(v -> {
   try {
    store.undoDeletion(); main.removeCallbacks(expireUndo); updateUndo(); glideNext = true; refreshList();
   } catch (IllegalStateException e) { toast("Could not restore history · try again"); }
  });
  undoRow.addView(undo);
  LinearLayout.LayoutParams undoLp = new LinearLayout.LayoutParams(-1, -2);
  undoLp.topMargin = dp(8);
  column.addView(undoRow, undoLp);
  if (PasteSection.enabled(this) && !HandleAccessibility.switchedOn(this)
    && !PasteSection.prefs(this).getBoolean("nudge_dismissed", false)) {
   LinearLayout.LayoutParams nudgeLp = new LinearLayout.LayoutParams(-1, -2);
   nudgeLp.topMargin = dp(8);
   column.addView(pasteNudge(), nudgeLp);
  }
  updateUndo();
  card.setLayoutParams(cardLp);
  if (!sideSheet) card.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
  card.setMinimumHeight(0);

  scrim.addView(card);
  boolean animate = ValueAnimator.areAnimatorsEnabled();
  if (sideSheet) {
   // Parked past the edge until its width is known on the first frame.
   card.setTranslationX((sideLeft ? -1 : 1) * getResources().getDisplayMetrics().widthPixels);
  } else {
   card.setAlpha(animate ? 0f : 1f);
   card.setTranslationY(animate ? dp(40) : 0f);
   card.setScaleX(animate ? 0.94f : 1f);
   card.setScaleY(animate ? 0.94f : 1f);
  }
  scrim.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
   @Override public boolean onPreDraw() {
    if (panel != scrim || panelClosing) {
     scrim.getViewTreeObserver().removeOnPreDrawListener(this);
     return true;
    }
    if (sideSheet) {
     scrim.getViewTreeObserver().removeOnPreDrawListener(this);
     motion.cornerDp = style.shellCorner();
     motion.echo = style.living;
     motion.begin(edge.settings(), scrim, card, sideLeft, edge.line(),
      new View[]{historyHeader, searchField, chipScroll}, listColumn);
     // Still under the finger: pick up wherever the pull has reached. Otherwise glide in.
     if (warming) slide.snap(0f);
     else if (pulling) followPull(pullOpenness(pullDistance));
     else if (!Float.isNaN(earlyRelease)) { followPull(pullOpenness(pullDistance)); settleSide(earlyRelease, true); }
     else { float[] spring = motion.openSpring(); slide.snap(0f); slide.animateTo(1f, 0f, spring[0], spring[1], null); }
     return true;
    }
    // Set the final height before the first visible frame, so a long history does not jump.
    if (card.getHeight() > maxH) {
     card.getLayoutParams().height = maxH;
     card.requestLayout();
     return false;
    }
    scrim.getViewTreeObserver().removeOnPreDrawListener(this);
    // Hold the opening height so filtering or searching never makes the panel jump.
    card.setMinimumHeight(card.getHeight());
    card.setPivotX(card.getWidth() / 2f);
    card.setPivotY(card.getHeight());
    if (animate) {
     // A soft spring: the sheet rises, settles a hair past full size, then rests.
     card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
      .setDuration(560).setInterpolator(new PathInterpolator(0.16f, 1.12f, 0.3f, 1f))
      .withLayer().start();
    }
    animateBackdrop(1f, 420);
    return true;
   }
  });

  WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
   ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
   WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
   WindowManager.LayoutParams.FLAG_DIM_BEHIND,
   PixelFormat.TRANSLUCENT);
  // The app behind softens into frosted glass while the panel is open. The blur and dim ramp in
  // from zero with the card; devices without cross-window blur get a deeper dim instead.
  // A side sheet is sized before anyone knows whose keyboard is up: pulled over a chat, resizing
  // for the chat's keyboard left it squashed (and Morph's outline stuck at that size). It gives
  // way through its padding instead, and only to its own search.
  lp.softInputMode = sideSheet ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
   : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
  lp.dimAmount = 0f;
  lp.windowAnimations = 0;
  lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;

  scrim.setOnApplyWindowInsetsListener((v, insets) -> {
   int ime = panelKeyboard ? insets.getInsets(WindowInsets.Type.ime()).bottom : 0;
   int bars = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
   scrim.setPadding(0, 0, 0, Math.max(0, ime - bars));
   if(style.layout==PanelLayout.WORKSPACE&&workspaceIme!=(ime>bars)){
    workspaceIme=ime>bars;main.post(()->{if(panel==scrim&&!previewing)refreshList();});
   }
   return insets;
  });
  panel = scrim;
  panelCard = card;
  panelClosing = false;
  // A warming sheet must not take the keyboard's focus or touches meant for the app below.
  if (warming) lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
  long started = SystemClock.uptimeMillis();
  try {
   windows.addView(panel, lp);
   // Battery Saver and similar modes can switch blur off while the panel is open.
   windows.addCrossWindowBlurEnabledListener(getMainExecutor(), blurChanged);
   blurListening = true;
   startAurora();
   refreshList();
   if (!warming) presentPanel();
  } catch (RuntimeException e) { Log.e(TAG, "panel add failed", e); removePanelImmediately(); }
  if (BuildConfig.DEBUG) Log.d("ClipPanel", "built " + (sideSheet ? "side" : "bottom") + " in " + (SystemClock.uptimeMillis() - started) + " ms");
 }

 /** Makes a built panel the live one: it takes focus and touches and closes with the system. */
 private void presentPanel() {
  IntentFilter dismiss = new IntentFilter(Intent.ACTION_SCREEN_OFF);
  dismiss.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
  ContextCompat.registerReceiver(this, systemDismiss, dismiss, ContextCompat.RECEIVER_EXPORTED);
  systemDismissRegistered = true;
  WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
  int flags = lp.flags & ~(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
  // Pulled over a chat, the side sheet leaves the app's keyboard where it is, blurred behind the
  // glass and still up for pasting once the sheet closes. Taking it lifted the keyboard above the
  // sheet and slid it away across the glass. (Set only once focusable: together with
  // NOT_FOCUSABLE this flag means the opposite.)
  if (!panelKeyboard) flags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
  if (flags != lp.flags) {
   lp.flags = flags;
   windows.updateViewLayout(panel, lp);
  }
  panel.requestFocus();
  edge.setPanelOpen(true);
 }

 private final java.util.function.Consumer<Boolean> blurChanged = available -> {
  boolean enabled = available && blurStrength > 0f;
  if (panelCard == null || blurred == enabled) return;
  blurred = enabled;
  panelCard.setBackground(shell(enabled));
  applyBackdrop(backdropLevel);
 };

 /** The light inside the glass drifts on a slow, seamless loop while the panel is open. */
 private void startAurora() {
  if (aurora == null) return;
  if (!ValueAnimator.areAnimatorsEnabled()) { aurora.setPhase(0.15f); return; }
  // The living mesh takes a slower 24 s loop; its lights move about 0.2 dp a frame, so 30 frames a
  // second look the same as every vsync and cost half as much.
  boolean mesh = aurora instanceof PanelMesh;
  auroraLoop = ValueAnimator.ofFloat(0f, 1f).setDuration(mesh ? 24_000 : 16_000);
  auroraLoop.setRepeatCount(ValueAnimator.INFINITE);
  auroraLoop.setInterpolator(new android.view.animation.LinearInterpolator());
  long[] drawn = {0L};
  auroraLoop.addUpdateListener(a -> {
   if (aurora == null) return;
   // Held still under a clip's menu: the blurred, dimmed sheet would be re-drawn for nothing.
   if (clipMenu != null && clipMenu.isOpen()) return;
   if (mesh) { long now = SystemClock.uptimeMillis(); if (now - drawn[0] < 30) return; drawn[0] = now; }
   aurora.setPhase((float) a.getAnimatedValue());
  });
  auroraLoop.start();
 }

 /** Pull the panel down by its handle or header to close it; a short pull springs back. */
 @android.annotation.SuppressLint("ClickableViewAccessibility")
 private View.OnTouchListener dismissDrag() {
  int slop = ViewConfiguration.get(this).getScaledTouchSlop();
  return new View.OnTouchListener() {
   float startY;
   boolean dragging;
   VelocityTracker velocity;
   @Override public boolean onTouch(View v, MotionEvent e) {
    View card = panelCard;
    if (card == null || panelClosing) return false;
    switch (e.getActionMasked()) {
     case MotionEvent.ACTION_DOWN:
      startY = e.getRawY(); dragging = false;
      velocity = VelocityTracker.obtain(); velocity.addMovement(e);
      return true;
     case MotionEvent.ACTION_MOVE: {
      if (velocity != null) velocity.addMovement(e);
      float dy = e.getRawY() - startY;
      if (!dragging && dy > slop) { dragging = true; card.animate().cancel(); }
      if (dragging) {
       float pull = Math.max(0f, dy - slop);
       card.setTranslationY(pull);
       applyBackdrop(Math.max(0f, 1f - pull / Math.max(1f, card.getHeight())));
      }
      return true;
     }
     case MotionEvent.ACTION_UP:
     case MotionEvent.ACTION_CANCEL: {
      float speed = 0f;
      if (velocity != null) { velocity.addMovement(e); velocity.computeCurrentVelocity(1000); speed = velocity.getYVelocity(); velocity.recycle(); velocity = null; }
      if (!dragging) return true;
      dragging = false;
      if (card.getTranslationY() > dp(110) || speed > dp(900)) removePanel();
      else {
       card.animate().translationY(0f).setDuration(360).setInterpolator(new android.view.animation.OvershootInterpolator(1.2f)).start();
       animateBackdrop(1f, 260);
      }
      return true;
     }
    }
    return false;
   }
  };
 }

 // ----- Side sheet pages -----

 /** The pages' sideways drags: with the calculator on, a swipe either way switches pages (they loop);
  *  with Clipboard alone, a push toward the edge closes the sheet the way the header push always did. */
 private final SheetPager.Host pagerHost = new SheetPager.Host() {
  public void pushStarted() { if (panelCard == null || panelClosing) return; slide.cancel(); pushLow = 1f; }
  public void pushed(float toward) {
   if (panelCard == null || panelClosing) return;
   float p = pullOpenness(sideTravel() - toward);
   pushLow = Math.min(pushLow, p);
   slide.snap(p);
  }
  public void pushEnded(float inwardVelocity) { if (panelCard != null && !panelClosing) settleSide(inwardVelocity, false); }
  public void touched() { if (calcPanel == null && sidePager != null && CalcPanel.enabled(OverlayService.this)) main.post(OverlayService.this::buildCalcPage); }
  public void moved(float position) { if (pageDots != null) pageDots.setPosition(position); }
  public void pageChanged(int page) {
   if (panelCard != null) panelCard.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
   if (page != 0) { hideKeyboard(); closeClipMenu(); }
   CalcPanel.rememberPage(OverlayService.this, page);
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "page " + page);
  }
 };

 /** The calculator page is built the first time a finger lands on the sheet, not while it opens. */
 private void buildCalcPage() {
  SheetPager pager = sidePager;
  if (pager == null || calcPanel != null || panel == null || panelClosing) return;
  addCalcPage(pager);
 }

 private void addCalcPage(SheetPager pager) {
  long started = SystemClock.uptimeMillis();
  calcPanel = new CalcPanel(this, style, CalcPanel.look(this), new CalcPanel.Host() {
   public void useAnswer(String answer) { copyText(answer); }
   public View header(String title, String subtitle) { return pageHeader(title, subtitle); }
   public List<String> recentTexts() {
    List<ClipStore.Item> items = new ArrayList<>();
    for (ClipStore.Item it : store.snapshot()) if ("text".equals(it.kind) && it.value != null) items.add(it);
    items.sort((a, b) -> Long.compare(b.time, a.time));
    List<String> texts = new ArrayList<>();
    for (ClipStore.Item it : items) { texts.add(it.value); if (texts.size() == 30) break; }
    return texts;
   }
  });
  View page = calcPanel.view;
  page.setPadding(pagePadding[0], pagePadding[1], pagePadding[2], pagePadding[3]);
  pager.addView(page, new FrameLayout.LayoutParams(-1, -1));
  if (BuildConfig.DEBUG) Log.d("ClipPanel", "calculator built in " + (SystemClock.uptimeMillis() - started) + " ms");
 }

 /** A page's title row, laid out as the clipboard's header (with its top spacer) so the titles line up. */
 private View pageHeader(String title, String subtitle) {
  LinearLayout block = new LinearLayout(this);
  block.setOrientation(LinearLayout.VERTICAL);
  block.addView(new View(this), new LinearLayout.LayoutParams(-1, dp(style.layout.concise() ? 6 : 16)));
  LinearLayout row = new LinearLayout(this);
  row.setOrientation(LinearLayout.HORIZONTAL);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(dp(6), dp(style.layout.concise() ? 22 : style.liquid ? 36 : style.smoked ? 22 : 0), 0, dp(14));
  LinearLayout titles = new LinearLayout(this);
  titles.setOrientation(LinearLayout.VERTICAL);
  TextView name = style.text(title, style.living ? 30 : style.layout.concise() ? 24 : style.liquid ? 28 : style.smoked ? 27 : 28, TEXT, style.living ? 700 : style.smoked ? 400 : 620);
  name.setLetterSpacing(style.living ? -0.025f : -0.02f);
  style.gradientText(name);
  titles.addView(name);
  TextView line = style.text(subtitle, style.living ? 13 : style.layout.concise() ? 12 : 13, MUTED, style.smoked ? 400 : 500);
  line.setPadding(0, dp(5), 0, 0);
  titles.addView(line);
  row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
  ImageView close = style.icon(style.smoked ? R.drawable.ic_crystal_close : R.drawable.ic_close, TEXT, "Close panel", this::removePanel);
  close.setBackground(style.ripple(style.control(20), 20));
  if (style.living) {
   close.setBackground(style.ripple(style.control(18), 18));
   close.setPadding(dp(9), dp(9), dp(9), dp(9));
   LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) close.getLayoutParams();
   lp.width = lp.height = dp(36);
  }
  if (style.liquid && !style.layout.concise()) close.setTranslationY(-dp(27));
  row.addView(close);
  block.addView(row);
  return block;
 }

 private void animateBackdrop(float to, long duration) {
  if (backdrop != null) backdrop.cancel();
  if (!ValueAnimator.areAnimatorsEnabled()) { applyBackdrop(to); return; }
  backdrop = ValueAnimator.ofFloat(backdropLevel, to).setDuration(duration);
  backdrop.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
  backdrop.addUpdateListener(a -> applyBackdrop((float) a.getAnimatedValue()));
  backdrop.start();
 }

 private void applyBackdrop(float level) {
  backdropLevel = level;
  if (panel == null || !panel.isAttachedToWindow()) return;
  WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
  if (blurred) {
   lp.flags |= WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
   lp.setBlurBehindRadius(Math.round(dp(26) * blurStrength * level));
  } else lp.flags &= ~WindowManager.LayoutParams.FLAG_BLUR_BEHIND;
  lp.dimAmount = (blurred ? 0.26f : 0.5f) * level;
  try { windows.updateViewLayout(panel, lp); } catch (IllegalArgumentException ignored) {}
 }

 private View header() {
  LinearLayout row = new LinearLayout(this);
  if(style.liquid){row.setClipChildren(false);row.setClipToPadding(false);}
  row.setOrientation(LinearLayout.HORIZONTAL);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(dp(6), dp(style.layout.concise()?(side?22:6):style.liquid && side ? 36 : style.smoked && side ? 22 : 0), 0, dp(14));
  row.setContentDescription("Clipboard header · drag down to close");

  LinearLayout titles = new LinearLayout(this);
  titles.setOrientation(LinearLayout.VERTICAL);
  TextView title = style.text("Clipboard", style.living ? 30 : style.layout.concise()?24:style.liquid ? 28 : style.smoked ? 27 : 28, TEXT, style.living ? 700 : style.smoked ? 400 : 620);
  title.setLetterSpacing(style.living ? -0.025f : -0.02f);
  style.gradientText(title);
  titleView = title;
  titles.addView(title);
  countLabel = style.text("", style.living ? 13 : style.layout.concise()?12:13, MUTED, style.smoked ? 400 : 500);
  countLabel.setPadding(0, dp(5), 0, 0);
  titles.addView(countLabel);
  row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));

  ImageView more = style.icon(R.drawable.ic_more, MUTED, "More options", this::toggleMenu);
  moreButton = more;
  row.addView(more);
  ImageView close = style.icon(style.smoked ? R.drawable.ic_crystal_close : R.drawable.ic_close, TEXT, "Close panel", this::removePanel);
  closeButton = close;
  close.setBackground(style.ripple(style.control(20), 20));
  ((LinearLayout.LayoutParams) close.getLayoutParams()).leftMargin = dp(6);
  if (style.living) {
   // Living colour: both header buttons are 36 dp glass circles, 8 dp apart.
   for (ImageView button : new ImageView[]{more, close}) {
    button.setBackground(style.ripple(style.control(18), 18));
    button.setPadding(dp(9), dp(9), dp(9), dp(9));
    LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
    lp.width = lp.height = dp(36);
   }
   ((LinearLayout.LayoutParams) close.getLayoutParams()).leftMargin = dp(8);
  }
  if(style.liquid&&!style.layout.concise())close.setTranslationY(-dp(27));
  row.addView(close);
  return row;
 }

 /** Rarely used and destructive actions live one tap away instead of in the header. */
 private View menu() {
  LinearLayout row = new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);
  row.setPadding(0,0,0,dp(12));row.setVisibility(View.GONE);
  LinearLayout actions=new LinearLayout(this);
  TextView clear=style.pill("Clear unpinned",false,()->{toggleMenu();deleteHistory(null);});clear.setTextColor(DANGER);actions.addView(clear);
  TextView settings=style.pill("Settings",false,()->{startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));removePanel();});
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=dp(8);actions.addView(settings,lp);row.addView(actions);
  TextView arrange=style.pill("Arrange pins",false,this::beginArrangePins);arrange.setContentDescription("Arrange pins");
  LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,-2);ap.topMargin=dp(8);row.addView(arrange,ap);
  if (style.optics) {
   TextView tune = style.pill("Tune glass", false, () -> { toggleMenu(); toggleTuner(); });
   tune.setContentDescription("Tune glass: every glass dial, live");
   LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2); tp.topMargin = dp(8); row.addView(tune, tp);
  }
  return row;
 }

 private View arrangeBar(){
  LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(10),dp(6),dp(6),dp(8));
  bar.setBackground(style.control(12));bar.setVisibility(View.GONE);
  LinearLayout words=new LinearLayout(this);words.setOrientation(LinearLayout.VERTICAL);
  words.addView(style.text("Arrange pins",14,TEXT,600));words.addView(style.text("Drag a grip, then tap Done to lock.",11,MUTED,400));
  bar.addView(words,new LinearLayout.LayoutParams(0,-2,1));
  TextView done=style.pill("Done",true,()->{arrangingPins=false;refreshList();});done.setContentDescription("Finish arranging pins");bar.addView(done);return bar;
 }

 private void beginArrangePins(){
  int pins=0;for(ClipStore.Item it:store.snapshot())if(it.pinned)pins++;
  if(pins<2){toast("Pin at least two clips to arrange them");return;}
  if(!side&&getResources().getConfiguration().screenWidthDp>=600){toast("Open the edge panel to arrange pins");return;}
  hideKeyboard();searchBox.setText("");filter="pinned";arrangingPins=true;menuRow.setVisibility(View.GONE);
  refreshList();historyScroll.scrollTo(0,0);
 }

 /** During explicit arrangement only the grip responds; taps/swipes cannot copy or alter a pin. */
 private void restrictToReorderGrip(View view){
  if("pin-reorder-grip".equals(view.getTag()))return;
  if(view instanceof ImageView&&view.isClickable()){view.setVisibility(View.INVISIBLE);view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);}
  view.setOnClickListener(null);view.setOnLongClickListener(null);view.setOnTouchListener(null);view.setClickable(false);view.setLongClickable(false);
  if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)restrictToReorderGrip(group.getChildAt(i));}
 }

 private void toggleMenu() {
  if (menuRow == null) return;
  boolean show = menuRow.getVisibility() != View.VISIBLE;
  menuRow.setVisibility(show ? View.VISIBLE : View.GONE);
  if (show && ValueAnimator.areAnimatorsEnabled()) {
   menuRow.setAlpha(0f); menuRow.setTranslationY(-dp(6));
   menuRow.animate().alpha(1f).translationY(0f).setDuration(200).start();
  }
 }

 /** Words under the glass: a card joins the text effects (the pane over it, its words' shadow,
  *  and the tilt shift). */
 private void deepen(View card) {
  if (style == null || style.look == null) return;
  depthCards.add(card);
  styleText(card);
  shiftText(card);
  pane(card);
  // The pane is shaped to the card, so it follows the card's size (cards grow as they fill in).
  card.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol || b - t != ob - ot) pane(v); });
 }

 /** The card's words cast a soft shadow away from the light. */
 private void styleText(View card) {
  GlassLook look = style.look;
  float s = look.textShadow();
  double light = look.get(GlassLook.Dial.ANGLE) * Math.PI * 2;
  float reach = dp(1) * (0.6f + 2.6f * s);
  float dx = (float) -Math.cos(light) * reach, dy = (float) -Math.sin(light) * reach;
  int shadow = (Math.round(255 * (0.25f + 0.45f * s)) << 24);
  shadowText(card, s > 0.01f ? dp(1) * (1f + 3f * s) : 0f, dx, dy, shadow);
 }

 /** The pane over a card: its words seen through thick glass (Depth) under its reflection. */
 private void pane(View card) {
  if (Build.VERSION.SDK_INT < 33 || style == null || style.look == null) return;
  GlassLook look = style.look;
  float depth = look.textUnder(), reflection = look.textReflection();
  int w = card.getWidth(), h = card.getHeight();
  if (depth < 0.01f && reflection < 0.01f) { card.setRenderEffect(null); return; }
  if (w < 1 || h < 1) return; // laid out later: the layout listener comes back here
  float density = getResources().getDisplayMetrics().density;
  float radius = GlassLook.radiusFor(GlassSurface.Role.CARD, w, h, density, (style.layout.concise() ? 18 : 26) * density);
  card.setRenderEffect(GlassPane.effect(w, h, radius, density, depth, reflection));
 }

 private void shadowText(View view, float radius, float dx, float dy, int color) {
  if (view instanceof TextView) ((TextView) view).setShadowLayer(radius, radius > 0 ? dx : 0, radius > 0 ? dy : 0, radius > 0 ? color : 0);
  else if (view instanceof ViewGroup) {
   ViewGroup group = (ViewGroup) view;
   for (int i = 0; i < group.getChildCount(); i++) shadowText(group.getChildAt(i), radius, dx, dy, color);
  }
 }

 /** Words under the pane shift a little against it as the phone tilts: parallax. Only with Follow
  *  tilt on; with it off they stay put. */
 private void shiftText(View card) {
  if (!(card instanceof ViewGroup) || style == null || style.look == null) return;
  float depth = style.look.textUnder() * Math.min(1f, style.look.get(GlassLook.Dial.TILT) / .6f);
  float px = depth <= 0f ? 0f : Math.max(-.6f, Math.min(.6f, -depthX)) * dp(9) * depth;
  float py = depth <= 0f ? 0f : Math.max(-.6f, Math.min(.6f, -depthY)) * dp(9) * depth;
  ViewGroup group = (ViewGroup) card;
  for (int i = 0; i < group.getChildCount(); i++) { View child = group.getChildAt(i); child.setTranslationX(px); child.setTranslationY(py); }
 }

 private void textLookChanged() {
  for (View card : depthCards) { styleText(card); shiftText(card); pane(card); }
  if (glassTilt != null) glassTilt.restartIfWanted();
 }

 /** The glass dials open inside the panel, under the first cards, so the glass stays in view. */
 private void toggleTuner() {
  if (panelColumn == null || style == null || style.look == null) return;
  LinearLayout shell = panelColumn;
  if (glassTuner != null) { shell.removeView(glassTuner); glassTuner = null; return; }
  if (previewing) closePreview();
  hideKeyboard();
  glassTuner = new GlassTuner(this, style, style.look, this::toggleTuner,
   () -> { if (glassTilt != null) glassTilt.restartIfWanted(); }, this::textLookChanged);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(dp(240), Math.round(shell.getHeight() * 0.52f)));
  lp.topMargin = dp(8);
  int at = undoRow != null ? shell.indexOfChild(undoRow) : -1;
  shell.addView(glassTuner, at >= 0 ? at : shell.getChildCount(), lp);
 }

 private View searchField() {
  LinearLayout field = new LinearLayout(this);
  field.setOrientation(LinearLayout.HORIZONTAL);
  field.setGravity(Gravity.CENTER_VERTICAL);
  field.setBackground(style.control(style.smoked ? 25 : style.living ? 12 : 18));
  field.setPadding(dp(14), 0, dp(2), 0);
  ImageView glass = new ImageView(this);
  searchGlass = glass;
  glass.setImageResource(R.drawable.ic_search);
  glass.setImageTintList(ColorStateList.valueOf(style.smoked ? 0xFFADB2BF : style.ink(FAINT)));
  field.addView(glass, new LinearLayout.LayoutParams(dp(19), dp(19)));

  searchBox = new EditText(this);
  searchBox.setBackground(null);
  searchBox.setSingleLine(true);
  searchBox.setHint(style.smoked ? "Search clipboard" : "Search clips");
  searchBox.setTextColor(style.ink(TEXT));
  searchBox.setHintTextColor(style.smoked ? 0xFFADB2BF : style.ink(FAINT));
  searchBox.setHighlightColor(style.tint(0x55));
  searchBox.setTypeface(style.font(400));
  searchBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
  int searchPad = style.living ? 9 : style.layout.concise() ? 10 : style.smoked ? 14 : 12;
  searchBox.setPadding(dp(10), dp(searchPad), dp(4), dp(searchPad));
  GradientDrawable cursor = style.rounded(style.accent(), 1, 0, 0);
  cursor.setSize(dp(2), dp(20));
  searchBox.setTextCursorDrawable(cursor);
  searchBox.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
   android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
  searchBox.setOnTouchListener((v, event) -> {
   if (event.getActionMasked() == MotionEvent.ACTION_DOWN) claimKeyboard();
   return false;
  });
  field.addView(searchBox, new LinearLayout.LayoutParams(0, -2, 1));

  ImageView clear = style.icon(R.drawable.ic_close, MUTED, "Clear search", () -> searchBox.setText(""));
  clear.setVisibility(View.GONE);
  field.addView(clear);
  searchBox.addTextChangedListener(new TextWatcher() {
   public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
   public void onTextChanged(CharSequence s, int start, int before, int count) {
    searchQuery = s.toString();
    clear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
    glideNext = true;
    refreshList();
   }
   public void afterTextChanged(Editable s) {}
  });
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
  lp.bottomMargin = dp(6);
  field.setLayoutParams(lp);
  return field;
 }

 private void refreshList() {
  // A pin being dragged keeps its list; the drop rebuilds it.
  if (listColumn == null || panelClosing || previewing || reordering) return;
  // A sync or a new copy while a clip's menu is open waits, so the menu's clip stays the one shown.
  if (clipMenu != null && clipMenu.isOpen()) { menuHeldRefresh = true; return; }
  menuHeldRefresh = false; // this rebuild is the one that was held
  Map<Long, Place> before = glideNext && style.living && ValueAnimator.areAnimatorsEnabled() ? drawnPlaces() : null;
  List<View> ghosts = before != null ? ghostRows() : null;
  // Where the list sat on screen: a rebuild can scroll it back or move it (Pinned Workspace's shelf).
  int[] listBefore = new int[2];
  listColumn.getLocationInWindow(listBefore);
  glideNext = false;
  listGeneration++; // Any cards still being added belong to the previous list.
  listColumn.removeAllViews();
  depthCards.clear();
  thumbnailBytes=0;
  List<ClipStore.Item> all = store.snapshot();
  int total = all.size(), pinned = 0;
  for (ClipStore.Item it : all) if (it.pinned) pinned++;
  buildChips(all);
  String query = searchQuery.strip().toLowerCase(Locale.ROOT);
  // Searching from Pinned or Recent looks through every clip.
  boolean everything = !query.isEmpty() && ("recent".equals(filter) || "pinned".equals(filter));
  List<ClipStore.Item> rows = new ArrayList<>();
  for (ClipStore.Item it : all) if (everything || matchesFilter(it)) rows.add(it);
  if (!query.isEmpty()) rows.removeIf(it -> !(String.valueOf(it.value)+" "+String.valueOf(it.source)+" "+(it.label==null?"":it.label)+("image".equals(it.kind)?" image screenshot":"")+(VideoClips.is(it)?" video recording screen "+it.video.optString("name"):"")).toLowerCase(Locale.ROOT).contains(query));
  boolean workspacePins=refreshWorkspace(all,query);
  if(workspacePins)rows.removeIf(it->it.pinned);
  boolean narrowed = !query.isEmpty() || !("recent".equals(filter) || "pinned".equals(filter));
  // Wide screens get two columns; each card joins the shorter one, estimated from its content.
  boolean twoColumns = !side && getResources().getConfiguration().screenWidthDp >= 600;
  if(arrangingPins&&(pinned<2||twoColumns||!query.isEmpty()||!"pinned".equals(filter)))arrangingPins=false;
  if(arrangeBar!=null)arrangeBar.setVisibility(arrangingPins?View.VISIBLE:View.GONE);
  reorderPins = arrangingPins && pinned > 1 && !twoColumns && query.isEmpty() && "pinned".equals(filter);
  countLabel.setText(narrowed ? rows.size() + " of " + total
   : (total == 1 ? "1 clip" : total + " clips") + (pinned > 0 ? "  ·  " + pinned + " pinned" : ""));
  if (rows.isEmpty()) {
   if (ghosts != null) fadeGhosts(listColumn, ghosts, java.util.Collections.emptySet(), 0, 0);
   if(workspacePins){TextView hint=style.text("Your saved clips are in Pinned. Tap See all to open them.",14,MUTED,400);hint.setPadding(dp(8),dp(20),dp(8),dp(20));listColumn.addView(hint);}
   else listColumn.addView(emptyState(total == 0, query.isEmpty() && "recent".equals(filter)));
   applyParallax(slide.value());
   return;
  }
  long now = System.currentTimeMillis();
  boolean stagger = animateCards && ValueAnimator.areAnimatorsEnabled();
  animateCards = false;
  LinearLayout[] columns = {listColumn};
  int[] heights = {0, 0};
  if (twoColumns) {
   LinearLayout pair = new LinearLayout(this);
   pair.setOrientation(LinearLayout.HORIZONTAL);
   columns = new LinearLayout[]{new LinearLayout(this), new LinearLayout(this)};
   if (style.living) pair.setClipChildren(false);
   for (int c = 0; c < 2; c++) {
    columns[c].setOrientation(LinearLayout.VERTICAL);
    if (style.living) columns[c].setClipChildren(false);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
    if (c == 1) lp.leftMargin = dp(8);
    pair.addView(columns[c], lp);
   }
   listColumn.addView(pair);
  }
  LinearLayout[] target = columns;
  int[] next = {0};
  Runnable addRow = () -> {
   int i = next[0]++;
   ClipStore.Item it = rows.get(i);
   View row = itemCard(it, now, i);
   if (stagger && i < 10) {
    row.setAlpha(0f);
    row.setTranslationY(dp(18));
    row.animate().alpha(1f).translationY(0f).setStartDelay(120 + 40L * i).setDuration(380)
     .setInterpolator(new PathInterpolator(0.16f, 1f, 0.3f, 1f)).start();
   }
   int column = twoColumns && heights[1] < heights[0] ? 1 : 0;
   heights[column] += estimateHeight(it);
   target[column].addView(row);
  };
  // Only cards that can be on screen are built before the first frame; the rest follow a few per
  // frame, so opening never waits on a long history.
  int upFront = Math.round(getResources().getConfiguration().screenHeightDp * 1.1f);
  while (next[0] < rows.size() && Math.min(heights[0], twoColumns ? heights[1] : heights[0]) < upFront) addRow.run();
  applyParallax(slide.value());
  if (before != null) glideFrom(before, ghosts, listBefore);
  if (next[0] < rows.size()) fillLater(++listGeneration, () -> next[0] < rows.size(), addRow);
 }

 /** Where a clip's card is drawn just before a rebuild, in the list's pixels. It counts any glide
  *  still running, so a rebuild mid-glide carries on from where the cards are. */
 private static final class Place {
  final float x, y, alpha;
  Place(float x, float y, float alpha) { this.x = x; this.y = y; this.alpha = alpha; }
 }

 private Map<Long, Place> drawnPlaces() {
  Map<Long, Place> places = new HashMap<>();
  forEachRow(listColumn, (row, card) -> {
   if (card.getWidth() <= 0) return; // built but never laid out (two rebuilds in one frame)
   float[] at = drawnIn(card);
   places.put(((ClipStore.Item) row.getTag()).id, new Place(at[0], at[1], at[2]));
  });
  return places;
 }

 private interface RowVisit { void visit(View row, View card); }

 /** Every clip row under {@code top} (the list, or the pair of columns on a wide screen), with the
  *  card the glide moves: a row's tallest last child (a list row ends with a thin divider). */
 private void forEachRow(View top, RowVisit visit) {
  java.util.ArrayDeque<View> queue = new java.util.ArrayDeque<>();
  queue.add(top);
  while (!queue.isEmpty()) {
   View v = queue.poll();
   if (v != top && v.getTag() instanceof ClipStore.Item && v instanceof ViewGroup) {
    View card = null;
    for (int c = ((ViewGroup) v).getChildCount() - 1; c >= 0 && card == null; c--) {
     View child = ((ViewGroup) v).getChildAt(c);
     if (child.getHeight() > dp(8)) card = child;
    }
    if (card != null) visit.visit(v, card);
   } else if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) queue.add(((ViewGroup) v).getChildAt(i));
  }
 }

 /** {x, y, opacity} of a view as drawn in the list: its place plus every translation between it and
  *  the list, and the product of their opacities. */
 private float[] drawnIn(View v) {
  float x = 0f, y = 0f, alpha = 1f;
  for (View at = v; at != null && at != listColumn; at = at.getParent() instanceof View ? (View) at.getParent() : null) {
   x += at.getLeft() + at.getTranslationX();
   y += at.getTop() + at.getTranslationY();
   alpha *= at.getAlpha();
  }
  return new float[]{x, y, alpha};
 }

 /** After a rebuild, cards that stayed slide from where they were on screen, new cards on screen rise
  *  in from the top down, and the rows that left fade out. A list row's thin divider moves with its
  *  card. The motion is on each row's card, not the row, so the side sheet's own poses never fight
  *  it, and each card has its own animator, which a finger on the card settles at once (see
  *  settlesGlide). {@code listBefore} is where the list sat on screen before the rebuild: a shorter
  *  list scrolls back and Pinned Workspace's shelf comes and goes, and everything still starts from
  *  where it was on screen. */
 private void glideFrom(Map<Long, Place> before, List<View> ghosts, int[] listBefore) {
  LinearLayout column = listColumn;
  ScrollView scroller = historyScroll;
  column.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
   @Override public boolean onPreDraw() {
    column.getViewTreeObserver().removeOnPreDrawListener(this);
    int[] listAfter = new int[2];
    column.getLocationInWindow(listAfter);
    int shiftX = listAfter[0] - listBefore[0], shift = listAfter[1] - listBefore[1];
    Set<Long> kept = new HashSet<>();
    forEachRow(column, (row, card) -> kept.add(((ClipStore.Item) row.getTag()).id));
    fadeGhosts(column, ghosts, kept, shiftX, shift);
    if (column != listColumn) return true;
    PathInterpolator glide = new PathInterpolator(0.3f, 1.1f, 0.5f, 1f);
    float top = scroller == null ? 0f : scroller.getScrollY();
    float bottom = top + (scroller == null ? column.getHeight() : scroller.getHeight());
    List<Arrival> arrivals = new ArrayList<>();
    forEachRow(column, (row, card) -> {
     Place was = before.get(((ClipStore.Item) row.getTag()).id);
     View rule = ruleOf(row, card);
     float[] now = drawnIn(card);
     if (was != null) {
      float dx = was.x - shiftX - now[0] + card.getTranslationX(), dy = was.y - shift - now[1] + card.getTranslationY();
      if (Math.abs(dx) > 1f || Math.abs(dy) > 1f || was.alpha < 0.99f) {
       slide(card, card, dx, dy, was.alpha, glide);
       if (rule != null) slide(card, rule, dx, dy, was.alpha, glide);
      }
     } else if (now[1] + card.getHeight() >= top && now[1] <= bottom) arrivals.add(new Arrival(card, rule, now[0], now[1]));
    });
    // New cards rise from the top of the screen down, left before right on a wide screen.
    arrivals.sort((a, b) -> Math.abs(a.y - b.y) > 1f ? Float.compare(a.y, b.y) : Float.compare(a.x, b.x));
    for (int n = 0; n < Math.min(12, arrivals.size()); n++) {
     Arrival a = arrivals.get(n);
     rise(a.card, a.card, 22L * n, glide);
     if (a.rule != null) rise(a.card, a.rule, 22L * n, glide);
    }
    return true;
   }
  });
 }

 /** A new card on screen after a rebuild, with its divider (if any) and where it sits. */
 private static final class Arrival {
  final View card, rule; final float x, y;
  Arrival(View card, View rule, float x, float y) { this.card = card; this.rule = rule; this.x = x; this.y = y; }
 }

 /** A list row's thin divider (Continuous List, Pinned Workspace), which glides with its card. */
 private View ruleOf(View row, View card) {
  if (!(row instanceof ViewGroup)) return null;
  for (int c = 0; c < ((ViewGroup) row).getChildCount(); c++) {
   View child = ((ViewGroup) row).getChildAt(c);
   if (child != card && child.getHeight() > 0 && child.getHeight() <= dp(2)) return child;
  }
  return null;
 }

 /** Each gliding card's animators (its own and its divider's), so a touch can settle them. */
 private final java.util.WeakHashMap<View, List<ValueAnimator>> glides = new java.util.WeakHashMap<>();

 private void track(View card, ValueAnimator animator) {
  List<ValueAnimator> running = glides.get(card);
  if (running == null) glides.put(card, running = new ArrayList<>());
  running.add(animator);
  List<ValueAnimator> list = running;
  animator.addListener(new android.animation.AnimatorListenerAdapter() {
   @Override public void onAnimationEnd(android.animation.Animator a) { list.remove(animator); }
  });
 }

 /** A finger on a gliding card puts it (and its divider) in place at once, so a swipe, drag or
  *  hold starts from where the card rests instead of fighting the glide. */
 @android.annotation.SuppressLint("ClickableViewAccessibility") // the wrapped listener handles clicks (see SwipeActions.onTouch)
 private View.OnTouchListener settlesGlide(View.OnTouchListener next) {
  return (v, e) -> {
   if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
    List<ValueAnimator> running = glides.remove(v);
    if (running != null) for (ValueAnimator a : new ArrayList<>(running)) a.end();
   }
   return next.onTouch(v, e);
  };
 }

 /** The rows on screen just before a rebuild, lifted into the list's overlay where they keep being
  *  drawn, so the ones that leave can fade out instead of vanishing. */
 private List<View> ghostRows() {
  List<View> shown = new ArrayList<>();
  float top = historyScroll == null ? 0f : historyScroll.getScrollY();
  float bottom = top + (historyScroll == null ? listColumn.getHeight() : historyScroll.getHeight());
  forEachRow(listColumn, (row, card) -> {
   float y = drawnIn(row)[1];
   if (row.getWidth() > 0 && y + row.getHeight() >= top && y <= bottom && shown.size() < 24) shown.add(row);
  });
  for (View row : shown) listColumn.getOverlay().add(row);
  return shown;
 }

 /** Drops the lifted rows whose clips are still listed (their new rows glide from the same place)
  *  and fades out the rest. */
 private void fadeGhosts(LinearLayout column, List<View> ghosts, Set<Long> kept, int shiftX, int shift) {
  if (ghosts == null) return;
  for (View ghost : ghosts) {
   if (kept.contains(((ClipStore.Item) ghost.getTag()).id)) { column.getOverlay().remove(ghost); continue; }
   // Where it was on screen, though the list itself has moved.
   if (shiftX != 0) ghost.offsetLeftAndRight(-shiftX);
   if (shift != 0) ghost.offsetTopAndBottom(-shift);
   // Gone fast (most of the way in the first 60 ms), so moving rows hardly ever cross its words.
   ValueAnimator out = ValueAnimator.ofFloat(1f, 0f).setDuration(150);
   out.setInterpolator(new android.view.animation.LinearInterpolator());
   float alpha = ghost.getAlpha();
   ghost.setAlpha(alpha * 0.7f);
   out.addUpdateListener(a -> {
    float f = (float) a.getAnimatedValue();
    ghost.setAlpha(alpha * 0.7f * f * f);
    ghost.setScaleX(0.97f + 0.03f * f);
    ghost.setScaleY(0.97f + 0.03f * f);
   });
   out.addListener(new android.animation.AnimatorListenerAdapter() {
    @Override public void onAnimationEnd(android.animation.Animator a) { column.getOverlay().remove(ghost); }
   });
   out.start();
  }
  ghosts.clear();
 }

 /** Moves {@code v} from an offset (and opacity) back to its place, as part of {@code card}'s glide.
  *  Only the axes that move are written, so a vertical glide never holds a sideways swipe. */
 private void slide(View card, View v, float dx, float dy, float alpha, android.animation.TimeInterpolator glide) {
  boolean across = Math.abs(dx) > 0.5f, fade = alpha < 0.99f;
  if (across) v.setTranslationX(dx);
  v.setTranslationY(dy);
  if (fade) v.setAlpha(alpha);
  ValueAnimator move = ValueAnimator.ofFloat(1f, 0f).setDuration(380);
  move.setInterpolator(glide);
  move.addUpdateListener(a -> {
   float f = (float) a.getAnimatedValue();
   if (across) v.setTranslationX(dx * f);
   v.setTranslationY(dy * f);
   if (fade) v.setAlpha(1f - (1f - alpha) * Math.max(0f, Math.min(1f, f)));
  });
  track(card, move);
  move.start();
 }

 /** A new card (or its divider) rises 14 dp into place as it appears. */
 private void rise(View card, View v, long delay, android.animation.TimeInterpolator glide) {
  float rise = dp(14);
  v.setAlpha(0f);
  v.setTranslationY(rise);
  ValueAnimator in = ValueAnimator.ofFloat(0f, 1f).setDuration(300);
  in.setStartDelay(delay);
  in.setInterpolator(glide);
  in.addUpdateListener(a -> { float f = (float) a.getAnimatedValue(); v.setAlpha(Math.min(1f, Math.max(0f, f))); v.setTranslationY(rise * (1f - f)); });
  track(card, in);
  in.start();
 }

 /** Opens the held clip's menu over the living sheet. */
 private void openMenu(View body, ClipStore.Item it) {
  if (panel == null || panelCard == null || panelClosing || clipMenu != null) return;
  View sheetPanel = panel;
  ClipMenu[] self = {null};
  // An action runs once the clip is back in its row; by then the panel may have gone (Home), and
  // the ones that show something in it only run if it is still the same panel.
  ClipMenu shown = ClipMenu.show(this, style, (FrameLayout) panel, panelCard, body, it, new ClipMenu.Actions() {
   public void copy() { copyClip(it); }
   public void preview() { if (panel == sheetPanel && !panelClosing) showPreview(it); }
   public void share() { shareClip(it); }
   public void pin() { togglePin(it); }
   public boolean move(int step) { return movePin(it.id, step); }
   public void delete() { deleteClip(it); }
  }, () -> {
   if (clipMenu != self[0]) return; // an older menu, finishing after the panel was replaced
   clipMenu = null;
   // The list waited while the menu was open; catch up now.
   if (menuHeldRefresh) { menuHeldRefresh = false; refreshList(); }
  });
  self[0] = shown;
  clipMenu = shown != null && shown.isOpen() ? shown : null;
 }

 private void fillLater(int generation, java.util.function.BooleanSupplier more, Runnable addRow) {
  if (style.smoked) {
   // Rich cards have more controls. Keep a screenful ahead of the finger instead of building
   // hundreds of offscreen rows whenever the panel opens or a pin changes.
   Runnable prefetch = new Runnable() {
    boolean queued;
    @Override public void run() {
     if (queued || generation != listGeneration || listColumn == null || historyScroll == null || panelClosing || !more.getAsBoolean()) return;
     queued = true;
     Choreographer.getInstance().postFrameCallback(time -> {
      queued = false;
      if (generation != listGeneration || listColumn == null || historyScroll == null || panelClosing || !more.getAsBoolean()) return;
      int ahead = listColumn.getHeight() - historyScroll.getScrollY() - historyScroll.getHeight();
      if (ahead > dp(600)) return;
      for (int n = 0; n < 3 && more.getAsBoolean(); n++) addRow.run();
      applyParallax(slide.value());
      run();
     });
    }
   };
   historyScroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> prefetch.run());
   prefetch.run();
   return;
  }
  Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
   @Override public void doFrame(long frameTimeNanos) {
    if (generation != listGeneration || listColumn == null || panelClosing) return;
    for (int n = 0; n < 3 && more.getAsBoolean(); n++) addRow.run();
    applyParallax(slide.value());
    if (more.getAsBoolean()) Choreographer.getInstance().postFrameCallback(this);
   }
  });
 }

 private int estimateHeight(ClipStore.Item it) {
  if(style.layout.concise())return style.layout==PanelLayout.COMPACT?104:92;
  if ("image".equals(it.kind) || VideoClips.is(it)) return style.smoked ? 270 : 220;
  String v = it.value == null ? "" : it.value;
  int lines = 1;
  for (int i = 0; i < v.length() && lines < 4; i++) if (v.charAt(i) == '\n') lines++;
  return (style.smoked ? 110 : 60) + 22 * Math.min(4, Math.max(lines, v.length() / 34 + 1));
 }

 private boolean matchesFilter(ClipStore.Item it) {
  switch (filter) {
   case "recent": return !it.pinned;
   case "pinned": return it.pinned;
   case "text": return "text".equals(it.kind) && ClipKind.of(it.value).plainText();
   case "image": return "image".equals(it.kind);
   case "video": return VideoClips.is(it);
   case "link": return "text".equals(it.kind) && ClipKind.of(it.value).type == ClipKind.Type.LINK;
   case "code": return "text".equals(it.kind) && ClipKind.of(it.value).type == ClipKind.Type.CODE;
   case "local": return it.source == null;
   default: return filter.startsWith("from:") && filter.substring(5).equals(it.source);
  }
 }

 /** Chips appear only for what the history actually contains: kinds first, then devices. */
 private void buildChips(List<ClipStore.Item> all) {
  if (chipRow == null) return;
  boolean pins = false, text = false, images = false, videos = false, links = false, code = false, local = false;
  Set<String> sources = new LinkedHashSet<>();
  for (ClipStore.Item it : all) {
   pins |= it.pinned;
   images |= "image".equals(it.kind);
   videos |= VideoClips.is(it);
   if ("text".equals(it.kind)) {
    ClipKind kind = ClipKind.of(it.value);
    text |= kind.plainText();
    links |= kind.type == ClipKind.Type.LINK;
    code |= kind.type == ClipKind.Type.CODE;
   }
   if (it.source == null) local = true; else sources.add(it.source);
  }
  List<String[]> chips = new ArrayList<>();
  chips.add(new String[]{"recent", "Recent"});
  if (pins) chips.add(new String[]{"pinned", "Pinned"});
  if (text) chips.add(new String[]{"text", "Text"});
  if (images) chips.add(new String[]{"image", "Images"});
  if (videos) chips.add(new String[]{"video", "Recordings"});
  if (links) chips.add(new String[]{"link", "Links"});
  if (code) chips.add(new String[]{"code", "Code"});
  if (!sources.isEmpty() && local) chips.add(new String[]{"local", "This phone"});
  for (String source : sources) chips.add(new String[]{"from:" + source, source});
  boolean known = false;
  for (String[] chip : chips) known |= chip[0].equals(filter);
  if (!known) filter = "recent";
  chipRow.removeAllViews();
  for (String[] chip : chips) {
   TextView view = style.chip(chip[1], chip[0].equals(filter), () -> { filter = chip[0]; glideNext = true; refreshList(); });
   LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
   lp.rightMargin = dp(6);
   chipRow.addView(view, lp);
  }
  if (chipScroll != null) chipScroll.setVisibility(chips.size() > 1 && !previewing ? View.VISIBLE : View.GONE);
  if (chipDroplet != null) {
   View chosen = null;
   for (int i = 0; i < chipRow.getChildCount(); i++) if (chipRow.getChildAt(i).isSelected()) chosen = chipRow.getChildAt(i);
   View target = chosen;
   LinearLayout row = chipRow;
   ChipDroplet drop = chipDroplet;
   // The new chips have positions only after layout; the drop flows there on the next frame.
   row.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
    @Override public boolean onPreDraw() {
     row.getViewTreeObserver().removeOnPreDrawListener(this);
     if (chipDroplet == drop) drop.follow(target);
     return true;
    }
   });
  }
 }

 private View emptyState(boolean nothingSaved, boolean allPinned) {
  LinearLayout box = new LinearLayout(this);
  box.setOrientation(LinearLayout.VERTICAL);
  box.setGravity(Gravity.CENTER_HORIZONTAL);
  box.setPadding(dp(20), dp(36), dp(20), dp(36));
  ImageView icon = new ImageView(this);
  icon.setImageResource(nothingSaved || allPinned ? R.drawable.ic_content_paste : R.drawable.ic_search);
  icon.setImageTintList(ColorStateList.valueOf(style.ink(FAINT)));
  box.addView(icon, new LinearLayout.LayoutParams(dp(34), dp(34)));
  TextView title = style.text(nothingSaved ? "Nothing saved yet" : allPinned ? "No recent clips" : "No matching clips", 16, TEXT, 500);
  title.setPadding(0, dp(14), 0, dp(6));
  box.addView(title);
  TextView detail = style.text(nothingSaved ? "Copy something and it lands here."
   : allPinned ? "Everything you've copied is pinned. Tap Pinned to see it." : "Try another word or a device name.", 13, MUTED, 400);
  detail.setGravity(Gravity.CENTER);
  box.addView(detail);
  return box;
 }

 private ConciseClipViews conciseViews(){
  return new ConciseClipViews(this,style,new ConciseClipViews.Actions(){
   public void thumbnail(ClipStore.Item it,ImageView image){
    File file=new File(store.imageDir(),it.file);if(!file.isFile())return;
    thumbnails.load(file,bitmap->{image.setImageBitmap(bitmap);});
   }
   public void copy(ClipStore.Item it){copyClip(it);}
   public void pin(ClipStore.Item it){togglePin(it);}public void preview(ClipStore.Item it){showPreview(it);}
   public void share(ClipStore.Item it){shareClip(it);}public void delete(ClipStore.Item it){deleteClip(it);}
   public boolean move(long id,int step){return movePin(id,step);}
  });
 }

 /** Two pinned previews remain available without duplicating pins in the Recent list. */
 private boolean refreshWorkspace(List<ClipStore.Item> all,String query){
  if(workspaceShelf==null)return false;
  workspaceShelf.removeAllViews();
  boolean show=style.layout==PanelLayout.WORKSPACE&&query.isEmpty()&&"recent".equals(filter)&&!previewing&&!workspaceIme;
  List<ClipStore.Item> pins=new ArrayList<>();for(ClipStore.Item it:all)if(it.pinned)pins.add(it);
  show&=!pins.isEmpty();workspaceShelf.setVisibility(show?View.VISIBLE:View.GONE);
  if(recentHeading!=null)recentHeading.setVisibility(style.layout==PanelLayout.WORKSPACE&&"recent".equals(filter)&&query.isEmpty()&&!previewing?View.VISIBLE:View.GONE);
  if(!show)return false;
  LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);
  TextView label=style.text("Pinned",13,MUTED,500);heading.addView(label,new LinearLayout.LayoutParams(0,-2,1));
  TextView see=style.text("See all ›",12,MUTED,500);see.setContentDescription("See all pinned clips");see.setPadding(dp(12),dp(7),dp(2),dp(7));
  see.setOnClickListener(v->{filter="pinned";refreshList();});heading.addView(see);workspaceShelf.addView(heading);
  LinearLayout tiles=new LinearLayout(this);ConciseClipViews views=conciseViews();
  for(int i=0;i<Math.min(2,pins.size());i++){
   LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);if(i>0)lp.leftMargin=dp(8);tiles.addView(views.tile(pins.get(i),i),lp);
  }
  workspaceShelf.addView(tiles);workspaceShelf.setPadding(0,0,0,dp(12));return true;
 }

 @android.annotation.SuppressLint("ClickableViewAccessibility")
 private View conciseItem(ClipStore.Item it,long now,int index){
  FrameLayout track=new FrameLayout(this);track.setTag(it);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(style.layout==PanelLayout.COMPACT?8:0);track.setLayoutParams(lp);
  ImageView pinHint=swipeHint(it.pinned?R.drawable.ic_star_outline:R.drawable.ic_star,style.accent(),Gravity.START);
  ImageView deleteHint=swipeHint(R.drawable.ic_delete,DANGER,Gravity.END);track.addView(pinHint);track.addView(deleteHint);
  boolean onClipboard=onClipboard(it);
  LinearLayout body=conciseViews().item(it,now,index,style.layout==PanelLayout.COMPACT,onClipboard);
  track.addView(body,new FrameLayout.LayoutParams(-1,-2));
  if(style.living)track.setClipChildren(false);
  if((style.optics||style.living)&&style.layout==PanelLayout.COMPACT)style.pressable(body);
  if(body.getBackground() instanceof GlassSurface)deepen(body);
  if(style.layout.rows()){
   View rule=new View(this);rule.setBackgroundColor(0x20BECBD0);FrameLayout.LayoutParams line=new FrameLayout.LayoutParams(-1,Math.max(1,style.dp(.5f)),Gravity.BOTTOM);line.leftMargin=dp(10);line.rightMargin=dp(10);track.addView(rule,line);
  }
  if(reorderPins&&it.pinned){
   ImageView grip=style.icon(R.drawable.ic_drag,FAINT,"Drag to reorder pin",()->{});grip.setPadding(dp(5),dp(5),dp(5),dp(5));grip.setOnClickListener(null);
   grip.setTag("pin-reorder-grip");grip.setFocusable(true);grip.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
   grip.setOnTouchListener(new PinReorder(historyScroll,listColumn,track,it.id,pinDrag));
   LinearLayout meta=body.findViewWithTag("clip-meta");if(meta!=null)meta.addView(grip,new LinearLayout.LayoutParams(dp(44),dp(44)));
   ViewCompat.addAccessibilityAction(body,"Move pin up",(v,args)->movePin(it.id,-1));ViewCompat.addAccessibilityAction(body,"Move pin down",(v,args)->movePin(it.id,1));
  }
  boolean current=onClipboard(it);
  if(current){body.setStateDescription("On clipboard");if(style.layout.rows())body.setBackground(style.ripple(style.rounded(style.tint(0x18),4,0,0),4));}
  // Living sheet: a long-press lifted without moving opens the clip's menu instead of its preview.
  Runnable held=style.living?()->openMenu(body,it):()->showPreview(it);
  DragOut dragOut=new DragOut(body,new SwipeActions(body,pinHint,deleteHint,!it.syncedPinned,()->togglePin(it),()->deleteHistory(it.id),()->toast("Unpin across your devices before deleting this clip"),null,0),held,()->dragOut(body,it));
  body.setOnLongClickListener(dragOut::longPressed);body.setOnTouchListener(settlesGlide(dragOut));if(arrangingPins)restrictToReorderGrip(body);return track;
 }

 @android.annotation.SuppressLint("ClickableViewAccessibility") // see SwipeActions.onTouch
 private View itemCard(ClipStore.Item it, long now, int materialIndex) {
  if(style.layout.concise())return conciseItem(it,now,materialIndex);
  // A track holds the swipe hints; the card slides over it.
  FrameLayout track = new FrameLayout(this);
  if (style.living) track.setClipChildren(false);
  LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(-1, -2);
  trackLp.topMargin = dp(style.smoked ? 12 : 8);
  track.setLayoutParams(trackLp);
  track.setTag(it);
  ImageView pinHint = swipeHint(it.pinned ? R.drawable.ic_star_outline : R.drawable.ic_star, style.accent(), Gravity.START);
  ImageView deleteHint = swipeHint(R.drawable.ic_delete, DANGER, Gravity.END);
  track.addView(pinHint);
  track.addView(deleteHint);

  boolean video = VideoClips.is(it);
  boolean image = !video && "image".equals(it.kind) && it.file != null;
  boolean current = onClipboard(it);
  ClipKind kind = image || video ? null : ClipKind.of(it.value);
  LinearLayout card = new LinearLayout(this);
  card.setOrientation(LinearLayout.VERTICAL);
  card.setBackground(style.card(it.pinned, current, materialIndex));
  if (it.pinned) card.setForeground(style.pinMark(true));
  if (style.smoked && !style.optics) card.setElevation(dp(2));
  if (card.getBackground() instanceof GlassSurface) deepen(card);
  card.setPadding(dp(16), dp(style.liquid ? 14 : style.smoked ? 22 : 14), dp(style.smoked ? 16 : 6), dp(style.smoked ? 6 : 2));
  style.pressable(card);
  track.addView(card, new FrameLayout.LayoutParams(-1, -2));

  LinearLayout content = card;
  if (style.liquid) {
   LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
   ImageView pin=style.icon(it.pinned?R.drawable.ic_pin:R.drawable.ic_pin_outline,
    it.pinned?style.accent():0xFFD9E9FF,it.pinned?"Unpin":"Pin",()->togglePin(it));
   pin.setBackground(style.ripple(style.liquid(materialIndex%3==2?LiquidGlassSurface.WARM_ACTION:LiquidGlassSurface.ACTION,true),20));
   pin.setLayoutParams(new LinearLayout.LayoutParams(dp(32),dp(28)));pin.setPadding(dp(8),dp(5),dp(8),dp(5));
   top.addView(pin);top.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
   ImageView more=style.icon(R.drawable.ic_more,TEXT,"Preview and edit clip",()->showPreview(it));
   more.setLayoutParams(new LinearLayout.LayoutParams(dp(28),dp(28)));more.setPadding(dp(5),dp(5),dp(5),dp(5));
   top.addView(more);card.addView(top);
  }
  if (style.smoked && !style.liquid) {
   LinearLayout row = new LinearLayout(this);
   row.setGravity(Gravity.TOP);
   content = new LinearLayout(this);
   content.setOrientation(LinearLayout.VERTICAL);
   row.addView(content, new LinearLayout.LayoutParams(0, -2, 1));
   ImageView pin = style.icon(it.pinned ? R.drawable.ic_pin : R.drawable.ic_pin_outline,
    it.pinned ? style.accent() : FAINT, it.pinned ? "Unpin" : "Pin", () -> togglePin(it));
   pin.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
   row.addView(pin);
   card.addView(row);
  }
  if (it.label != null) content.addView(nameTitle(it.label));
  if (video) {
   content.addView(videoBody(it));
   card.setOnClickListener(v -> copyVideo(it));
  } else if (image) {
   content.addView(imageBody(it));
   card.setOnClickListener(v -> copyImage(it));
  } else {
   String value = it.value == null ? "" : it.value;
   content.addView(it.label != null ? namedPreview(value, kind) : textBody(value, kind));
   card.setOnClickListener(v -> copyText(it.value));
  }

  LinearLayout meta = new LinearLayout(this);
  meta.setGravity(Gravity.CENTER_VERTICAL);
  if (current) meta.addView(onClipboardBadge());
  if (style.smoked && !current && it.source != null) {
   ImageView device = new ImageView(this);
   device.setImageResource(it.source.toLowerCase(Locale.ROOT).contains("mac") ? R.drawable.ic_device_desktop : R.drawable.ic_device_phone);
   device.setImageTintList(ColorStateList.valueOf(0xFFA8ADBA));
   device.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
   LinearLayout.LayoutParams deviceLp = new LinearLayout.LayoutParams(dp(16), dp(16));
   deviceLp.rightMargin = dp(8);
   meta.addView(device, deviceLp);
  }
  StringBuilder info = new StringBuilder();
  String label = video ? "Recording" : image ? "Image" : kind.type == ClipKind.Type.LINK ? "Link" : kind.type == ClipKind.Type.CODE ? "Code"
   : kind.type == ClipKind.Type.COLOR ? "Colour" : kind.type == ClipKind.Type.NUMBER ? "Number" : null;
  if (label != null) info.append(label).append("  ·  ");
  if (it.source != null) info.append(it.source).append("  ·  ");
  info.append(style.ago(it.time, now));
  meta.addView(style.text(info, 12, MUTED, style.smoked ? 400 : 500), new LinearLayout.LayoutParams(0, -2, 1));
  ImageView star = style.icon(it.pinned ? R.drawable.ic_star : R.drawable.ic_star_outline,
   it.pinned ? style.accent() : FAINT, it.pinned ? "Unpin" : "Pin", () -> {});
  star.setOnClickListener(v -> {
   v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
   if (!ValueAnimator.areAnimatorsEnabled()) { togglePin(it); return; }
   ((ImageView) v).setImageResource(it.pinned ? R.drawable.ic_star_outline : R.drawable.ic_star);
   ((ImageView) v).setImageTintList(ColorStateList.valueOf(style.accent()));
   v.animate().scaleX(1.45f).scaleY(1.45f).rotation(it.pinned ? -30f : 72f).setDuration(150)
    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).rotation(0f).setDuration(220)
     .setInterpolator(new android.view.animation.OvershootInterpolator(2f)).withEndAction(() -> togglePin(it)).start())
    .start();
  });
  star.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
  star.setPadding(dp(9), dp(9), dp(9), dp(9));
  if (reorderPins && it.pinned) {
   ImageView grip = style.icon(R.drawable.ic_drag, FAINT, "Drag to reorder pin", () -> {});
   grip.setOnClickListener(null);
   grip.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
   grip.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
   grip.setPadding(dp(8), dp(8), dp(8), dp(8));
   grip.setTag("pin-reorder-grip");grip.setFocusable(true);grip.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
   grip.setOnTouchListener(new PinReorder(historyScroll, listColumn, track, it.id, pinDrag));
   meta.addView(grip);
   ViewCompat.addAccessibilityAction(card, "Move pin up", (v, args) -> movePin(it.id, -1));
   ViewCompat.addAccessibilityAction(card, "Move pin down", (v, args) -> movePin(it.id, 1));
  }
  if (style.smoked && !style.liquid) {
   ImageView more = style.icon(R.drawable.ic_more, MUTED, "Preview and edit clip", () -> showPreview(it));
   more.setRotation(90); meta.addView(more);
  }
  else if (!style.liquid) meta.addView(star);
  LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
  metaLp.topMargin = dp(style.liquid ? 8 : style.smoked ? 14 : 2);
  card.addView(meta, metaLp);
  if (style.smoked) card.addView(style.liquid ? liquidActions(it,image,materialIndex) : crystalActions(it, image));

  DragOut dragOut = new DragOut(card, new SwipeActions(card, pinHint, deleteHint, !it.syncedPinned,
   () -> togglePin(it), () -> deleteHistory(it.id),
   () -> toast("Unpin across your devices before deleting this clip"),
   null, 0),
   style.living ? () -> openMenu(card, it) : () -> showPreview(it), () -> dragOut(card, it));
  card.setOnLongClickListener(dragOut::longPressed);
  card.setOnTouchListener(settlesGlide(dragOut));
  if(arrangingPins)restrictToReorderGrip(card);
  return track;
 }

 /** A named clip leads with its name; tapping still copies the content. */
 private TextView nameTitle(String name) {
  TextView title = style.text(name, 17, TEXT, 600);
  title.setSingleLine(true);
  title.setEllipsize(android.text.TextUtils.TruncateAt.END);
  title.setPadding(0, 0, dp(8), dp(6));
  return title;
 }

 /** Under a name, a quiet two-line glimpse of what the clip holds. */
 private TextView namedPreview(String value, ClipKind kind) {
  TextView glimpse = style.text(value.strip(), 13, MUTED, 400);
  if (kind.type == ClipKind.Type.CODE) glimpse.setTypeface(style.mono());
  glimpse.setMaxLines(2);
  glimpse.setEllipsize(android.text.TextUtils.TruncateAt.END);
  glimpse.setLineSpacing(dp(2), 1f);
  glimpse.setPadding(0, 0, dp(8), 0);
  return glimpse;
 }

 private View imageBody(ClipStore.Item it) {
  File saved = new File(store.imageDir(), it.file);
  int[] bounds = Thumbnails.bounds(saved);
  long bytes = bounds == null ? 0 : Thumbnails.estimate(bounds);
  if (bounds != null && thumbnailBytes + bytes <= Thumbnails.BUDGET) {
   thumbnailBytes += bytes;
   float ratio = bounds[1] / (float) bounds[0];
   // Sized from the file header, so the card holds its final height while the thumbnail loads.
   ImageView view = new ImageView(this) {
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
     int width = MeasureSpec.getSize(widthSpec);
     setMeasuredDimension(width, Math.min(dp(200), Math.round(width * ratio)));
    }
   };
   view.setScaleType(ImageView.ScaleType.CENTER_CROP);
   view.setContentDescription("Saved image");
   view.setBackground(style.rounded(0x0AFFFFFF, 14, 0, 0));
   style.clip(view, 14);
   LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
   lp.rightMargin = dp(10);
   view.setLayoutParams(lp);
   boolean[] building = {true};
   thumbnails.load(saved, bitmap -> {
    view.setImageBitmap(bitmap);
    // Kept thumbnails appear with the card; one that had to be decoded fades in.
    if (!building[0] && ValueAnimator.areAnimatorsEnabled())
     ObjectAnimator.ofInt(view, "imageAlpha", 0, 255).setDuration(220).start();
   });
   building[0] = false;
   return view;
  }
  LinearLayout missing = new LinearLayout(this);
  missing.setGravity(Gravity.CENTER_VERTICAL);
  missing.setPadding(0, dp(4), 0, dp(4));
  ImageView icon = new ImageView(this);
  icon.setImageResource(R.drawable.ic_image);
  icon.setImageTintList(ColorStateList.valueOf(style.ink(FAINT)));
  missing.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
  TextView label = style.text(saved.isFile() ? "Image · hold to preview" : "Image no longer available", 15, MUTED, 400);
  label.setPadding(dp(10), 0, 0, 0);
  missing.addView(label);
  return missing;
 }

 /** Each kind of text gets a presentation that suits it. */
 private View textBody(String value, ClipKind kind) {
  switch (kind.type) {
   case LINK: {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, 0, dp(8), 0);
    ImageView icon = new ImageView(this);
    icon.setImageResource(R.drawable.ic_link);
    icon.setImageTintList(ColorStateList.valueOf(TEAL));
    icon.setBackground(style.rounded(0x1F7FE0EE, 12, 0, 0));
    icon.setPadding(dp(9), dp(9), dp(9), dp(9));
    row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
    LinearLayout words = new LinearLayout(this);
    words.setOrientation(LinearLayout.VERTICAL);
    words.setPadding(dp(12), 0, 0, 0);
    TextView host = style.text(kind.host, 16, TEXT, 600);
    host.setSingleLine(true);
    host.setEllipsize(android.text.TextUtils.TruncateAt.END);
    words.addView(host);
    TextView url = style.text(value.strip().replaceFirst("(?i)^https?://", ""), 12, MUTED, 400);
    url.setSingleLine(true);
    url.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
    url.setPadding(0, dp(4), 0, 0);
    words.addView(url);
    row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    return row;
   }
   case CODE: {
    TextView code = style.text(value.strip(), 13.5f, 0xFFE7E2FF, 400);
    code.setTypeface(style.mono());
    code.setMaxLines(5);
    code.setEllipsize(android.text.TextUtils.TruncateAt.END);
    code.setLineSpacing(dp(3), 1f);
    code.setBackground(style.rounded(INSET, 12, 0x0FFFFFFF, 1));
    code.setPadding(dp(12), dp(10), dp(12), dp(10));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.rightMargin = dp(10);
    code.setLayoutParams(lp);
    return code;
   }
   case COLOR: {
    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    View swatch = new View(this);
    GradientDrawable dot = new GradientDrawable();
    dot.setShape(GradientDrawable.OVAL);
    dot.setColor(kind.color);
    dot.setStroke(dp(2), 0x33FFFFFF);
    swatch.setBackground(dot);
    row.addView(swatch, new LinearLayout.LayoutParams(dp(40), dp(40)));
    TextView hex = style.text(value.strip(), 18, TEXT, 600);
    hex.setPadding(dp(14), 0, 0, 0);
    row.addView(hex);
    return row;
   }
   case NUMBER: {
    TextView digits = style.text(value.strip(), 30, TEXT, 600);
    digits.setLetterSpacing(0.12f);
    digits.setPadding(0, dp(2), 0, dp(2));
    return digits;
   }
   default: {
    if (style.smoked) return crystalText(value);
    // Short phrases read larger; longer text keeps a comfortable body size.
    boolean brief = value.length() <= 32 && value.indexOf('\n') < 0;
    TextView body = style.text(value, brief ? 19 : 16, TEXT, brief ? 500 : 400);
    body.setMaxLines(4);
    body.setEllipsize(android.text.TextUtils.TruncateAt.END);
    body.setLineSpacing(dp(3), 1f);
    body.setPadding(0, 0, dp(8), 0);
    return body;
   }
  }
 }

 /** A clear headline and a quieter body for multiline text, without changing the copied value. */
 private View crystalText(String value) {
  String text = value.strip();
  int newline = text.indexOf('\n');
  if (newline > 0 && newline <= 56) {
   LinearLayout words = new LinearLayout(this);
   words.setOrientation(LinearLayout.VERTICAL);
   TextView title = style.text(text.substring(0, newline), style.liquid?18:16, TEXT, 500);
   title.setLetterSpacing(-0.015f);
   title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
   words.addView(title);
   // A compact reading preview; copy, share and full preview retain the original line breaks.
   String summary = text.substring(newline + 1).strip().replaceAll("\\s*\\n\\s*", " · ");
   TextView body = style.text(summary, 14, MUTED, 400);
   body.setMaxLines(2); body.setEllipsize(android.text.TextUtils.TruncateAt.END);
   body.setLineSpacing(dp(2), 1f); body.setPadding(0, dp(7), 0, dp(3));
   words.addView(body);
   return words;
  }
  TextView body = style.text(value, text.length() <= 56 ? 17 : 15, TEXT, text.length() <= 56 ? 500 : 400);
  body.setMaxLines(4); body.setEllipsize(android.text.TextUtils.TruncateAt.END);
  body.setLineSpacing(dp(3), 1f); body.setPadding(0, dp(3), 0, dp(3));
  return body;
 }

 private View crystalActions(ClipStore.Item it, boolean image) {
  LinearLayout column = new LinearLayout(this);
  column.setOrientation(LinearLayout.VERTICAL);
  View rule = new View(this); rule.setBackgroundColor(0x23AEBACA);
  LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(-1, dp(1));
  ruleLp.topMargin = dp(3); column.addView(rule, ruleLp);
  LinearLayout actions = new LinearLayout(this);
  actions.setGravity(Gravity.CENTER_VERTICAL);
  int[] icons = {R.drawable.ic_copy, R.drawable.ic_share, R.drawable.ic_delete_outline};
  String[] descriptions = {image ? "Copy image" : VideoClips.is(it) ? "Copy recording" : "Copy clip", "Share clip", "Delete clip"};
  Runnable[] taps = {() -> copyClip(it), () -> shareClip(it), () -> deleteClip(it)};
  for (int i = 0; i < icons.length; i++) {
   if (i > 0) {
    View divider = new View(this); divider.setBackgroundColor(0x1CAEBACA);
    actions.addView(divider, new LinearLayout.LayoutParams(dp(1), dp(14)));
   }
   ImageView action = style.icon(icons[i], 0xFFD2D9E7, descriptions[i], taps[i]);
   action.setPadding(dp(12), dp(13), dp(12), dp(13));
   actions.addView(action, new LinearLayout.LayoutParams(0, dp(44), 1));
  }
  column.addView(actions);
  return column;
 }

 private View liquidActions(ClipStore.Item it,boolean image,int materialIndex) {
  LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
  row.setPadding(0,dp(12),0,dp(8));
  int[] icons={R.drawable.ic_copy,R.drawable.ic_share,R.drawable.ic_edit,R.drawable.ic_delete_outline};
  String[] labels={image?"Copy image":VideoClips.is(it)?"Copy recording":"Copy clip","Share clip","Edit clip","Delete clip"};
  Runnable[] taps={()->copyClip(it),()->shareClip(it),()->showPreview(it),()->deleteClip(it)};
  for(int i=0;i<icons.length;i++) {
   if(i>0)row.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
   ImageView action=style.icon(icons[i],TEXT,labels[i],taps[i]);
   action.setBackground(style.ripple(style.liquid(materialIndex%3==2||i==3?LiquidGlassSurface.WARM_ACTION:LiquidGlassSurface.ACTION,true),24));
   action.setPadding(dp(11),dp(11),dp(11),dp(11));
   row.addView(action,new LinearLayout.LayoutParams(dp(44),dp(44)));
  }
  return row;
 }

 private void shareClip(ClipStore.Item it) {
  Intent send = new Intent(Intent.ACTION_SEND);
  if (VideoClips.is(it)) {
   if (!VideoClips.ready(it)) { toast(VideoClips.waiting(it)); return; }
   Uri uri = videoUri(it);
   send.setType("video/mp4");
   send.putExtra(Intent.EXTRA_STREAM, uri);
   send.setClipData(new ClipData("Screen recording", new String[]{"video/mp4"}, new ClipData.Item(uri)));
   send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  } else if ("image".equals(it.kind) && it.file != null) {
   File file = new File(store.imageDir(), it.file);
   if (!file.isFile()) { toast("Image no longer available"); return; }
   Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
   send.setType(it.value != null && it.value.startsWith("image/") ? it.value : "image/*");
   send.putExtra(Intent.EXTRA_STREAM, uri);
   send.setClipData(ClipData.newUri(getContentResolver(), "Clipboard image", uri));
   send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  } else {
   send.setType("text/plain"); send.putExtra(Intent.EXTRA_TEXT, it.value);
  }
  try {
   startActivity(Intent.createChooser(send, "Share clip").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   removePanel();
  } catch (ActivityNotFoundException e) { toast("No app available to share this clip"); }
 }

 private View onClipboardBadge() {
  LinearLayout badge = new LinearLayout(this);
  badge.setGravity(Gravity.CENTER_VERTICAL);
  badge.setBackground(style.rounded(style.tint(0x2E), 10, 0, 0));
  badge.setPadding(dp(8), dp(4), dp(10), dp(4));
  View dot = new View(this);
  GradientDrawable glow = new GradientDrawable();
  glow.setShape(GradientDrawable.OVAL);
  glow.setColor(style.accent());
  dot.setBackground(glow);
  badge.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(6)));
  if (!style.smoked && ValueAnimator.areAnimatorsEnabled()) {
   ObjectAnimator pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f);
   pulse.setDuration(900);
   pulse.setRepeatMode(ValueAnimator.REVERSE);
   pulse.setRepeatCount(ValueAnimator.INFINITE);
   dot.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
    public void onViewAttachedToWindow(View v) { pulse.start(); }
    public void onViewDetachedFromWindow(View v) { pulse.cancel(); }
   });
  }
  TextView label = style.text("On clipboard", 11, style.accent(), 600);
  label.setPadding(dp(6), 0, 0, 0);
  badge.addView(label);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
  lp.rightMargin = dp(8);
  badge.setLayoutParams(lp);
  return badge;
 }

 private ImageView swipeHint(int icon, int tint, int side) {
  ImageView v = new ImageView(this);
  v.setImageResource(icon);
  v.setImageTintList(ColorStateList.valueOf(tint));
  v.setAlpha(0f);
  v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
  FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(24), dp(24), side | Gravity.CENTER_VERTICAL);
  lp.setMarginStart(dp(24));
  lp.setMarginEnd(dp(24));
  v.setLayoutParams(lp);
  return v;
 }

 private void togglePin(ClipStore.Item it) {
  glideNext = true;
  if (sync == null) editHistory(() -> store.setPinned(it.id, !it.pinned));
  else sync.pin(it, !it.pinned, (value, error) -> { if (error != null) toast(error); glideNext = true; refreshList(); });
 }

 private final PinReorder.Listener pinDrag = new PinReorder.Listener() {
  /** The pins as drawn when the drag began: a pin or order arriving meanwhile waits for the drop to be drawn. */
  private List<Long> shown = List.of();
  @Override public void started(List<Long> drawn) { reordering = true; shown = drawn; }
  @Override public void dropped(long id, int from, int to) {
   reordering = false;
   List<Long> drawn = shown;
   if (arrangingPins && to != from) rearrange(id, now -> PinReorder.place(drawn, id, to, now));
   else refreshList();
  }
 };

 /** Moves a pin one place up ({@code -1}) or down ({@code 1}); for TalkBack and Switch Access. */
 private boolean movePin(long id, int step) {
  int index = 0, count = 0;
  for (ClipStore.Item it : store.snapshot()) {
   if (!it.pinned) break;
   if (it.id == id) index = count;
   count++;
  }
  int to = index + step;
  if (to < 0 || to >= count) return false;
  List<Long> listed = store.pinIds();
  rearrange(id, now -> PinReorder.place(listed, id, to, now));
  return true;
 }

 /** Moves a pin to where {@code place} says among the pins there are now, and shares the new order of shared pins with
  * every device. */
 private void rearrange(long id, java.util.function.ToIntFunction<List<Long>> place) {
  SyncEngine engine = sync;
  try {
   if (engine == null) store.movePin(id, place.applyAsInt(store.pinIds()));
   else engine.movePin(id, place);
  } catch (IllegalStateException e) { toast("Could not save the new order · check free storage"); }
  refreshList();
 }

 private void deleteClip(ClipStore.Item it) {
  if (it.syncedPinned) toast("Unpin across your devices before deleting this clip");
  else deleteHistory(it.id);
 }

 /** Lets the side sheet's search use the keyboard, taking it over from the app below. */
 private void claimKeyboard() {
  if (panel == null || panelKeyboard) return;
  panelKeyboard = true;
  WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
  lp.flags &= ~WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
  windows.updateViewLayout(panel, lp);
  View box = searchBox;
  // The window starts talking to the keyboard on its next traversal; ask once it has.
  panel.post(() -> { if (searchBox == box && box.hasFocus())
   getSystemService(InputMethodManager.class).showSoftInput(box, 0); });
 }

 private void hideKeyboard() {
  if (panel != null) getSystemService(InputMethodManager.class)
   .hideSoftInputFromWindow(panel.getWindowToken(), 0);
 }

 private void showPreview(ClipStore.Item it) {
  hideKeyboard();
  previewing = true;
  historyHeader.setVisibility(View.GONE);
  if(workspaceShelf!=null)workspaceShelf.setVisibility(View.GONE);if(recentHeading!=null)recentHeading.setVisibility(View.GONE);
  menuRow.setVisibility(View.GONE);
  searchField.setVisibility(View.GONE);
  chipScroll.setVisibility(View.GONE);
  historyScroll.setVisibility(View.GONE);
  previewColumn.removeAllViews();
  previewColumn.setVisibility(View.VISIBLE);
  if (!side) {
   panelCard.getLayoutParams().height = (int) (getResources().getDisplayMetrics().heightPixels * 0.66f);
   panelCard.requestLayout();
  }
  boolean image = "image".equals(it.kind) && it.file != null;
  LinearLayout toolbar = new LinearLayout(this);
  toolbar.setGravity(Gravity.CENTER_VERTICAL);
  toolbar.setPadding(0, 0, 0, dp(12));
  toolbar.addView(style.icon(R.drawable.ic_back, TEXT, "Back", this::closePreview));
  boolean video = VideoClips.is(it);
  TextView title = style.text(video ? "Screen recording" : image ? "Image" : "Preview & edit", 18, TEXT, 600);
  title.setPadding(dp(8), 0, 0, 0);
  toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
  toolbar.addView(style.icon(it.pinned ? R.drawable.ic_star : R.drawable.ic_star_outline,
   it.pinned ? style.accent() : MUTED, it.pinned ? "Unpin" : "Pin", () -> { togglePin(it); closePreview(); }));
  toolbar.addView(style.icon(R.drawable.ic_delete, MUTED, "Delete", () -> {
   if (it.syncedPinned) { deleteClip(it); return; }
   closePreview(); deleteClip(it);
  }));
  previewColumn.addView(toolbar);
  EditText name = nameField(it);
  LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
  nameLp.bottomMargin = dp(10);
  previewColumn.addView(name, nameLp);
  pendingName = () -> rename(it, name.getText().toString());
  if (video) {
   View body = videoBody(it);
   body.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
   previewColumn.addView(body);
   TextView where = style.text(it.video.optBoolean("received") ? "Saved in Movies/Clipboard on this phone for 3 days, or for good if pinned."
    : "The original stays in Movies on this phone.", 13, MUTED, 400);
   where.setPadding(0, dp(10), 0, 0);
   previewColumn.addView(where);
   previewColumn.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
   LinearLayout buttons = new LinearLayout(this);
   TextView play = style.pill("Play", false, () -> playVideo(it));
   TextView copy = style.pill("Copy recording", true, () -> copyVideo(it));
   LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, -2, 1);
   buttons.addView(play, half);
   LinearLayout.LayoutParams other = new LinearLayout.LayoutParams(0, -2, 1); other.leftMargin = dp(10);
   buttons.addView(copy, other);
   LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(-1, -2);
   buttonsLp.topMargin = dp(12);
   previewColumn.addView(buttons, buttonsLp);
  } else if (image) {
   ImageView view = new ImageView(this);
   view.setContentDescription("Saved image preview");
   view.setScaleType(ImageView.ScaleType.FIT_CENTER);
   view.setBackground(style.rounded(0x0AFFFFFF, 18, 0, 0));
   style.clip(view, 18);
   view.setImageBitmap(Thumbnails.decode(new File(store.imageDir(), it.file), 1600));
   previewColumn.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
   TextView copy = style.pill("Copy image", true, () -> copyImage(it));
   LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-1, -2);
   copyLp.topMargin = dp(12);
   previewColumn.addView(copy, copyLp);
  } else {
   EditText editor = new EditText(this);
   editor.setTextColor(style.ink(TEXT));
   editor.setTypeface(style.font(400));
   editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
   editor.setLineSpacing(dp(3), 1f);
   editor.setHighlightColor(style.tint(0x55));
   GradientDrawable cursor = style.rounded(style.accent(), 1, 0, 0);
   cursor.setSize(dp(2), dp(20));
   editor.setTextCursorDrawable(cursor);
   editor.setGravity(Gravity.TOP);
   editor.setBackground(style.rounded(0x0AFFFFFF, 18, 0x12FFFFFF, 1));
   editor.setPadding(dp(16), dp(14), dp(16), dp(14));
   editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE |
    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
   editor.setText(it.value == null ? "" : it.value);
   previewColumn.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));
   TextView hint = style.text("Edit or select text. Your original stays saved.", 12, FAINT, 400);
   hint.setPadding(dp(4), dp(10), 0, 0);
   previewColumn.addView(hint);
   LinearLayout actions = new LinearLayout(this);
   actions.setPadding(0, dp(12), 0, 0);
   actions.addView(style.pill("Copy all", true, () -> copyText(editor.getText().toString())),
    new LinearLayout.LayoutParams(0, -2, 1));
   LinearLayout.LayoutParams selectionLp = new LinearLayout.LayoutParams(0, -2, 1);
   selectionLp.leftMargin = dp(8);
   actions.addView(style.pill("Copy selection", false, () -> {
    int start = Math.min(editor.getSelectionStart(), editor.getSelectionEnd());
    int end = Math.max(editor.getSelectionStart(), editor.getSelectionEnd());
    if (start < 0 || start == end) toast("Select some text first");
    else copyText(editor.getText().subSequence(start, end).toString());
   }), selectionLp);
   previewColumn.addView(actions);
  }
  panel.requestFocus();
 }

 /** One line for the clip's name. Done saves it and returns to the list. */
 @android.annotation.SuppressLint("ClickableViewAccessibility") // Touch only claims the keyboard; taps still focus.
 private EditText nameField(ClipStore.Item it) {
  EditText field = new EditText(this);
  field.setSingleLine(true);
  field.setTextColor(style.ink(TEXT));
  field.setHintTextColor(style.ink(FAINT));
  field.setHint(it.label == null ? "Name this clip · pins it" : "Name");
  field.setTypeface(style.font(500));
  field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
  field.setHighlightColor(style.tint(0x55));
  GradientDrawable cursor = style.rounded(style.accent(), 1, 0, 0);
  cursor.setSize(dp(2), dp(18));
  field.setTextCursorDrawable(cursor);
  field.setBackground(style.rounded(0x0AFFFFFF, 14, 0x12FFFFFF, 1));
  field.setPadding(dp(14), dp(11), dp(14), dp(11));
  field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(60)});
  field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
  field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
  field.setContentDescription("Clip name");
  if (it.label != null) field.setText(it.label);
  field.setOnTouchListener((v, event) -> {
   if (event.getActionMasked() == MotionEvent.ACTION_DOWN) claimKeyboard();
   return false;
  });
  field.setOnEditorActionListener((v, action, event) -> {
   if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
   closePreview();
   return true;
  });
  return field;
 }

 /** Saves a clip's name; naming an unpinned clip pins it, and an empty name removes the name. */
 private void rename(ClipStore.Item it, String typed) {
  String label = typed.strip().isEmpty() ? null : typed.strip();
  if (Objects.equals(label, it.label)) return;
  try { store.setLabel(it.id, label); }
  catch (IllegalStateException e) { toast("Could not save the name · check free storage"); return; }
  if (label != null && !it.pinned) togglePin(it);
  else if (sync != null && it.syncedPinned) sync.shareName(it, (value, error) -> { if (error != null) toast(error); refreshList(); });
 }

 private void commitName() {
  Runnable save = pendingName;
  pendingName = null;
  if (save != null) save.run();
 }

 private void closePreview() {
  hideKeyboard();
  commitName();
  previewing = false;
  previewColumn.removeAllViews();
  previewColumn.setVisibility(View.GONE);
  historyHeader.setVisibility(View.VISIBLE);
  searchField.setVisibility(View.VISIBLE);
  chipScroll.setVisibility(View.VISIBLE);
  historyScroll.setVisibility(View.VISIBLE);
  refreshList();
  panel.requestFocus();
 }

 private void deleteHistory(Long id) {
  try {
   int removed = store.deleteWithUndo(id);
   if (removed == 0) { toast("No unpinned clips to clear"); return; }
   // A clip menu's Delete can land after the panel has gone (Home during the menu's close).
   if (undoLabel != null) undoLabel.setText(removed == 1 ? "Clip deleted" : removed + " clips deleted");
   main.removeCallbacks(expireUndo);
   int timeout = getSystemService(android.view.accessibility.AccessibilityManager.class)
    .getRecommendedTimeoutMillis(8000, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT |
     android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
   main.postDelayed(expireUndo, timeout);
   updateUndo(); glideNext = true; refreshList();
  } catch (IllegalStateException e) { toast("Could not save history · check free storage"); }
 }

 private void updateUndo() {
  if (undoRow != null) undoRow.setVisibility(store.canUndo() ? View.VISIBLE : View.GONE);
 }

 private void copyText(String value) {
  if (value == null) return;
  if (panel != null) panel.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
  Runnable copied = copiedPill();
  currentText = value; currentFile = null;
  boolean paste = takesPaste();
  ICaptureService s = capture.service();
  if (s != null) {
   io.post(() -> {
    try {
     s.setText(value);
     if (copied != null) main.post(copied);
     if (paste) pasteNoted(s, value);
    }
    catch (Throwable e) { main.post(() -> {
     if (active) { capture.failedService(s); toast("Copy failed · try again"); }
    }); return; }
    try {
     if (sync != null) sync.userCopy(value);
    } catch (Exception e) { main.post(() -> toast("Copied locally · sync needs attention")); }
   });
  } else {
   // Fallback if the shell daemon isn't up: works while our focusable panel holds focus.
   getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Clipboard", value));
   if (copied != null) copied.run();
   io.post(() -> {
    if (paste) pasteNoted(null, value);
    if (sync != null) {
     try { sync.userCopy(value); } catch (Exception e) { main.post(() -> toast("Copied locally · sync needs attention")); }
    }
   });
  }
  if (paste) giveBackFocus();
  removePanel();
 }

 private void copyClip(ClipStore.Item it) {
  if (VideoClips.is(it)) copyVideo(it);
  else if ("image".equals(it.kind) && it.file != null) copyImage(it);
  else copyText(it.value);
 }
 private boolean onClipboard(ClipStore.Item it) {
  if (VideoClips.is(it) || "image".equals(it.kind)) return it.file != null && it.file.equals(currentFile);
  return it.value != null && it.value.equals(currentText);
 }
 private void playVideo(ClipStore.Item it) {
  if (!VideoClips.ready(it)) { toast(VideoClips.waiting(it)); return; }
  Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(videoUri(it), "video/mp4")
   .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
  try { startActivity(Intent.createChooser(view, "Play recording").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); removePanel(); }
  catch (RuntimeException e) { toast("No app here plays videos"); }
 }
 private Uri videoUri(ClipStore.Item it) { return VideoProvider.uri(this, it.video.optString("blob"), it.video.optString("name")); }

 /** Puts the recording on the clipboard, as a video any app that takes one can paste, and pastes it
  *  where the box below takes it. It never goes back out to the other devices: they have it already. */
 private void copyVideo(ClipStore.Item it) {
  if (!VideoClips.ready(it)) { toast(VideoClips.waiting(it)); return; }
  if (panel != null) panel.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
  Runnable copied = copiedPill();
  currentFile = it.file; currentText = null;
  boolean paste = takesPaste();
  Uri uri = videoUri(it);
  ICaptureService service = capture.service();
  if (service != null) io.post(() -> {
   try {
    grantUriPermission("com.android.shell", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
    service.setVideo(uri.toString(), "video/mp4");
    if (copied != null) main.post(copied);
    if (paste) pasteNoted(service, null);
   } catch (Exception error) { Log.w(TAG, "recording copy failed", error); main.post(() -> toast("Recording copy needs attention · try again")); }
  });
  else try {
   getSystemService(ClipboardManager.class).setPrimaryClip(new ClipData("Screen recording", new String[]{"video/mp4"}, new ClipData.Item(uri)));
   if (copied != null) copied.run();
   if (paste) io.post(() -> pasteNoted(null, null));
  } catch (Exception error) { toast("Recording copy failed"); }
  if (paste) giveBackFocus();
  removePanel();
 }

 /** The recording's still frame with its length over it, or what is still happening to it. */
 private View videoBody(ClipStore.Item it) {
  FrameLayout frame = new FrameLayout(this);
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
  lp.rightMargin = dp(10);
  frame.setLayoutParams(lp);
  File still = it.file == null ? null : new File(store.imageDir(), it.file);
  if (still != null && still.isFile()) {
   int[] bounds = Thumbnails.bounds(still);
   float ratio = bounds == null ? 1f : bounds[1] / (float) bounds[0];
   ImageView view = new ImageView(this) {
    @Override protected void onMeasure(int widthSpec, int heightSpec) {
     int width = MeasureSpec.getSize(widthSpec);
     setMeasuredDimension(width, Math.min(dp(200), Math.round(width * ratio)));
    }
   };
   view.setScaleType(ImageView.ScaleType.CENTER_CROP);
   view.setContentDescription("Screen recording still");
   view.setBackground(style.rounded(0x0AFFFFFF, 14, 0, 0));
   style.clip(view, 14);
   thumbnails.load(still, view::setImageBitmap);
   frame.addView(view, new FrameLayout.LayoutParams(-1, -2));
   ImageView play = new ImageView(this);
   play.setImageResource(R.drawable.ic_play);
   play.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
   play.setBackground(style.rounded(0x99000000, 22, 0, 0));
   play.setPadding(dp(10), dp(10), dp(10), dp(10));
   play.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
   frame.addView(play, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
  }
  TextView line = style.text(VideoClips.line(it), 13, still != null && still.isFile() ? TEXT : MUTED, 500);
  if (still != null && still.isFile()) {
   line.setTextColor(0xFFFFFFFF);
   line.setBackground(style.rounded(0xA6000000, 10, 0, 0));
   line.setPadding(dp(8), dp(3), dp(8), dp(3));
   FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
   at.setMargins(0, 0, dp(8), dp(8));
   frame.addView(line, at);
  } else {
   LinearLayout row = new LinearLayout(this);
   row.setGravity(Gravity.CENTER_VERTICAL);
   row.setPadding(0, dp(4), 0, dp(4));
   ImageView icon = new ImageView(this);
   icon.setImageResource(R.drawable.ic_play);
   icon.setImageTintList(ColorStateList.valueOf(style.ink(FAINT)));
   row.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
   line.setPadding(dp(10), 0, 0, 0);
   row.addView(line);
   frame.addView(row);
  }
  return frame;
 }

 private void copyImage(ClipStore.Item it) {
  File file=new File(store.imageDir(),it.file);
  if(!file.isFile()){toast("Image is no longer available · copy it again from another device");return;}
  if (panel != null) panel.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
  Runnable copied = copiedPill();
  currentFile = it.file; currentText = null;
  boolean paste = takesPaste();
  ICaptureService service=capture.service();
  if(service!=null)io.post(()->{
   try{putImage(service,file,it.value);if(copied!=null)main.post(copied);if(paste)pasteNoted(service,null);if(sync!=null)sync.userCopyImage(it);}
   catch(Exception error){main.post(()->toast("Image copy needs attention · try again"));}
  });
  else try {
   Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",file);
   getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newUri(getContentResolver(),"Image",uri));
   if(copied!=null)copied.run();
   io.post(()->{
    if(paste)pasteNoted(null,null);
    if(sync!=null)try{sync.userCopyImage(it);}catch(Exception error){main.post(()->toast("Copied locally · image sync needs attention"));}
   });
  }catch(Exception error){toast("Image copy failed");}
  if (paste) giveBackFocus();
  removePanel();
 }
 private void putImage(ICaptureService service,File file,String mime) throws Exception {
  Uri uri=FileProvider.getUriForFile(this,getPackageName()+".files",file);
  grantUriPermission("com.android.shell",uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
  service.setImage(uri.toString(),mime);
 }

 // ----- Paste into the focused text box -----

 /** Notes the text box focused in the app below, off the main thread so opening never waits on it.
  *  A tap can't arrive before this runs: the io thread takes the copy's work in order after it. */
 private void notePasteTarget() {
  int lookup = ++pasteLookup;
  boolean wanted = PasteSection.enabled(this) && HandleAccessibility.on();
  io.post(() -> {
   pasteTarget = null;
   if (!wanted || lookup != pasteLookup) return;
   pasteTarget = HandleAccessibility.focusedField();
   if (BuildConfig.DEBUG) Log.d("ClipPanel", "paste target " + (pasteTarget == null ? "none" :
    pasteTarget.getPackageName() + " " + pasteTarget.getClassName()));
  });
 }

 /** Whether this tap pastes: only from the history or preview of a panel opened over a focused box.
  *  Settings previews and the panel's own search never count, since the lookup skips this app. */
 private boolean takesPaste() { return panel != null && !warming && PasteSection.enabled(this); }

 /** Runs on the io thread once the clipboard holds the clip. The accessibility paste works in
  *  views, Compose, WebView and Flutter; text goes in at the cursor where an app refuses it, and
  *  an image refused that way gets a Paste key from the shell. */
 private void pasteNoted(ICaptureService shell, String text) {
  android.view.accessibility.AccessibilityNodeInfo field = pasteTarget;
  pasteTarget = null;
  if (field == null) return;
  HandleAccessibility.Paste result = HandleAccessibility.pasteInto(field, text, 2000);
  if (result == HandleAccessibility.Paste.REFUSED && shell != null) {
   try { shell.paste(); result = HandleAccessibility.Paste.DONE; }
   catch (RemoteException | RuntimeException e) { Log.w(TAG, "paste key failed", e); }
  }
  if (BuildConfig.DEBUG) Log.d("ClipPanel", "paste " + result + " into " + field.getPackageName());
  CopiedIsland pill = island;
  if (result == HandleAccessibility.Paste.DONE && pill != null) main.post(() -> { if (island == pill) pill.pasted(); });
 }

 /** The Original style says "Copied" at the camera hole, in its palette's colours, once the copy
  *  has landed (a failed copy shows its own message instead). Null for the other styles. */
 private Runnable copiedPill() {
  if (island == null || style == null || !style.living || panel == null) return null;
  CopiedIsland pill = island;
  int start = style.palette.accent, end = style.palette.titleEnd;
  return () -> { if (island == pill) pill.copied(start, end); };
 }

 /** Hands focus straight back to the app below while the panel plays its closing, so the clip lands
  *  in the text box as the panel leaves rather than after it. */
 private void giveBackFocus() {
  if (panel == null || pasteTarget == null) return;
  WindowManager.LayoutParams lp = (WindowManager.LayoutParams) panel.getLayoutParams();
  lp.flags = (lp.flags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
   & ~WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
  try { windows.updateViewLayout(panel, lp); } catch (IllegalArgumentException ignored) {}
  TrampolineActivity owner = panelOwner;
  panelOwner = null;
  if (owner != null && !owner.isFinishing()) owner.finish();
 }

 /** Shown while tap-to-paste is wanted but its accessibility service was never switched on, which
  *  is easy to forget on a second phone: a tap would silently only copy. */
 private View pasteNudge() {
  LinearLayout row = new LinearLayout(this);
  row.setGravity(Gravity.CENTER_VERTICAL);
  row.setBackground(style.rounded(0x1FFFFFFF, 18, 0, 0));
  row.setPadding(dp(16), dp(4), dp(4), dp(4));
  row.addView(style.text("Tap to paste is off on this phone", 14, TEXT, 400), new LinearLayout.LayoutParams(0, -2, 1));
  TextView later = style.text("Hide", 14, MUTED, 600);
  later.setPadding(dp(12), dp(12), dp(12), dp(12));
  later.setBackground(style.ripple(null, 14));
  later.setOnClickListener(v -> {
   PasteSection.prefs(this).edit().putBoolean("nudge_dismissed", true).apply();
   row.setVisibility(View.GONE);
  });
  row.addView(later);
  TextView turnOn = style.text("Turn on", 14, style.accent(), 600);
  turnOn.setPadding(dp(12), dp(12), dp(16), dp(12));
  turnOn.setBackground(style.ripple(null, 14));
  turnOn.setContentDescription("Turn on Clipboard edge handle in Accessibility settings");
  turnOn.setOnClickListener(v -> {
   try {
    startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   } catch (RuntimeException e) { toast("Open Settings → Accessibility → Clipboard edge handle"); }
   removePanelImmediately();
  });
  row.addView(turnOn);
  return row;
 }

 /** Starts a system drag of the clip and gets the panel out of the way, so it can be dropped into a
  *  text box in the app below. The window stays, unseen and untouchable, until the drag ends: it is
  *  the drag's source. */
 private void dragOut(View card, ClipStore.Item it) {
  if (panel == null || panelClosing) return;
  ClipData clip;
  int flags = View.DRAG_FLAG_GLOBAL;
  if (VideoClips.is(it)) {
   if (!VideoClips.ready(it)) { toast(VideoClips.waiting(it)); return; }
   clip = new ClipData("Screen recording", new String[]{"video/mp4"}, new ClipData.Item(videoUri(it)));
   flags |= View.DRAG_FLAG_GLOBAL_URI_READ;
  } else if ("image".equals(it.kind) && it.file != null) {
   File file = new File(store.imageDir(), it.file);
   if (!file.isFile()) { toast("Image is no longer available · copy it again from another device"); return; }
   Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", file);
   clip = new ClipData("Image", new String[]{it.value == null ? "image/png" : it.value}, new ClipData.Item(uri));
   flags |= View.DRAG_FLAG_GLOBAL_URI_READ;
  } else if (it.value != null) clip = ClipData.newPlainText("Clipboard", it.value);
  else return;
  View source = panel;
  source.setOnDragListener((v, event) -> {
   if (event.getAction() == DragEvent.ACTION_DRAG_ENDED && panel == source) removePanelImmediately();
   return true;
  });
  if (!card.startDragAndDrop(clip, DragOut.shadow(card), null, flags)) { source.setOnDragListener(null); return; }
  panelClosing = true;
  hideKeyboard();
  WindowManager.LayoutParams lp = (WindowManager.LayoutParams) source.getLayoutParams();
  lp.flags = (lp.flags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
   & ~WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
  try { windows.updateViewLayout(source, lp); } catch (IllegalArgumentException ignored) {}
  // The host Activity sits above the app and would take the drop.
  TrampolineActivity owner = panelOwner;
  panelOwner = null;
  if (owner != null && !owner.isFinishing()) owner.finish();
  animateBackdrop(0f, 180);
  panelCard.animate().cancel();
  panelCard.animate().alpha(0f).setDuration(160).start();
 }

 private void removePanel() {
  if (panel == null || panelClosing) return;
  closeClipMenu();
  View closing = panel;
  View card = panelCard;
  if (!active || card == null || !card.isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) {
   removePanelImmediately();
   return;
  }
  if (side) { dismissSide(); return; }
  panelClosing = true;
  hideKeyboard();
  animateBackdrop(0f, 300);
  card.animate().cancel();
  card.animate().alpha(0f).translationY(card.getTranslationY() + dp(28)).scaleX(0.97f).scaleY(0.97f)
   .setDuration(320).setInterpolator(new PathInterpolator(0.4f, 0f, 0.6f, 1f))
   .withLayer().withEndAction(() -> {
    if (panel == closing) removePanelImmediately();
   }).start();
 }

 private void removePanelImmediately() {
  if (clipMenu != null) { clipMenu.dismissNow(); clipMenu = null; }
  menuHeldRefresh = false;
  TrampolineActivity owner = panelOwner;
  panelOwner = null;
  commitName(); // A copy from the preview closes the panel; keep what was typed.
  if (systemDismissRegistered) {
   unregisterReceiver(systemDismiss);
   systemDismissRegistered = false;
  }
  hideKeyboard();
  if (backdrop != null) { backdrop.cancel(); backdrop = null; }
  if (auroraLoop != null) { auroraLoop.cancel(); auroraLoop = null; }
  if (slide != null) slide.cancel();
  if (dismissal != null) { ValueAnimator old = dismissal; dismissal = null; old.removeAllListeners(); old.cancel(); }
  // removeView takes effect a frame later. A drawn opening keeps the card at rest and lets its
  // shader place it, so clearing the shader first flashed the whole sheet for that frame.
  if (panel != null) panel.setAlpha(0f);
  if (motion != null) motion.end();
  pulling = false;
  warming = false;
  if (glassTilt != null) { glassTilt.stop(); glassTilt.setListener(null); }
  depthCards.clear();
  glassTuner = null;
  if (style != null && style.look != null) GlassLook.end(style.look);
  if (chipDroplet != null) chipDroplet.stop();
  chipDroplet = null;
  aurora = null; chipRow = null; chipScroll = null;
  if (blurListening) { windows.removeCrossWindowBlurEnabledListener(blurChanged); blurListening = false; }
  View old = panel;
  View oldCard = panelCard;
  searchBox = null; previewColumn = null; undoRow = null; undoLabel = null;
  workspaceShelf=null;recentHeading=null;
  historyHeader = null; menuRow = null; arrangeBar=null; searchField = null; historyScroll = null; previewing = false; reordering = false; arrangingPins=false;
  panel = null; panelCard = null; listColumn = null; countLabel = null; panelClosing = false;
  if (oldCard != null) oldCard.animate().cancel();
  if (old != null) {
   try { windows.removeView(old); } catch (IllegalArgumentException ignored) {}
  }
  if (owner != null && !owner.isFinishing()) owner.finish();
  if (edge != null) edge.setPanelOpen(false);
 }

 // ----- helpers -----

 private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

 private void editHistory(Runnable edit) {
  try { edit.run(); refreshList(); }
  catch (IllegalStateException e) { toast("Could not save history · check free storage"); }
 }

 private int dp(int v) {
  return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
 }


 private Notification notification() {
  NotificationManager nm = getSystemService(NotificationManager.class);
  if (nm.getNotificationChannel(CHANNEL) == null) {
   NotificationChannel ch = new NotificationChannel(CHANNEL, "Clipboard panel", NotificationManager.IMPORTANCE_LOW);
   ch.setShowBadge(false);
   nm.createNotificationChannel(ch);
  }
  PendingIntent toggle = PendingIntent.getActivity(this, 1,
   new Intent(this, TrampolineActivity.class).setAction(TrampolineActivity.ACTION_OPEN)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
   PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  PendingIntent open = PendingIntent.getActivity(this, 2,
   new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
  return new Notification.Builder(this, CHANNEL)
   .setContentTitle("Clipboard panel active")
   .setContentText(captureStatus + " · tap to open the panel")
   .setSmallIcon(android.R.drawable.ic_menu_edit)
   .setContentIntent(toggle)
   .setOngoing(true)
   .addAction(new Notification.Action.Builder(null, "Settings", open).build())
   .build();
 }
}
