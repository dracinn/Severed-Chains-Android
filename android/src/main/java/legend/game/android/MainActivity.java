package legend.game.android;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;

import legend.core.platform.AndroidInput;
import org.lwjgl.openal.AL10;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystems;
import java.nio.file.Path;

/**
 * Entry point. Sets up the app working directory (gfx extraction + isos/),
 * owns the SurfaceView whose Surface backs the EGL window, and starts the
 * upstream engine on a dedicated game thread (which owns the GL context and
 * runs the upstream render loop).
 */
public final class MainActivity extends Activity {
  private static final String TAG = "SC-Main";
  private static final int REQ_LOG_STORAGE = 1;

  private SurfaceView surfaceView;
  private FrameLayout gameRoot;
  private TouchControlsView touchControls;
  private PerfOverlayView perfOverlay;
  private LauncherView launcherView;
  private boolean gameUi;
  private SecondaryDisplayController secondScreen;
  private PartyDashboard foldDashboard;
  private boolean touchControlsSuppressed;
  private boolean secondScreenEnabled = true;
  private boolean folded;
  private android.hardware.Sensor hingeSensor;
  private android.hardware.SensorEventListener hingeListener;
  private int mousePointerId = -1;
  private final int[] viewLoc = new int[2];
  private final int[] dashLoc = new int[2];

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    // Keep the screen on while running; over-keyguard visibility is
    // applied after AndroidEnv.init below (it's pref-gated).
    this.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

    // Extend content under the hidden bars — but keep the display cutout
    // letterbox at the top (default mode, no draw under the notch). Nav and
    // status bars are made transparent so their hidden surfaces don't
    // composite black over our content.
    if(android.os.Build.VERSION.SDK_INT >= 30) {
      this.getWindow().setDecorFitsSystemWindows(false);
    }
    // decorFits(false) alone is ignored in this compat-letterboxed window —
    // the legacy layout flags drive the same inset bypass
    this.getWindow().getDecorView().setSystemUiVisibility(
      android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    // Full-bleed window incl. the cutout; the portrait content root is
    // pushed below the status area in applySurfaceLayout() instead.
    // FLAG_LAYOUT_NO_LIMITS is required on this device (moto g play) —
    // without it all rendering is confined to appBounds and the bottom
    // nav-inset region (84px) can never be painted, even by surfaces.
    this.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
      | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
    if(android.os.Build.VERSION.SDK_INT >= 28) {
      final android.view.WindowManager.LayoutParams lp = this.getWindow().getAttributes();
      lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
      this.getWindow().setAttributes(lp);
    }
    this.getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
    this.getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
    if(android.os.Build.VERSION.SDK_INT >= 29) {
      this.getWindow().setStatusBarContrastEnforced(false);
      this.getWindow().setNavigationBarContrastEnforced(false);
    }

    this.secondScreen = new SecondaryDisplayController(this);
    // Foldables report a hinge angle — a half-opened device (tabletop/book
    // posture) treats its lower half like the second-screen dashboard.
    if(android.os.Build.VERSION.SDK_INT >= 30) {
      this.hingeSensor = ((android.hardware.SensorManager)this.getSystemService(SENSOR_SERVICE))
        .getDefaultSensor(android.hardware.Sensor.TYPE_HINGE_ANGLE);
      if(this.hingeSensor != null) {
        this.hingeListener = new android.hardware.SensorEventListener() {
          @Override public void onSensorChanged(final android.hardware.SensorEvent event) {
            // ~0° closed, ~180° flat open (some devices report up to 360)
            MainActivity.this.setFolded(event.values[0] > 30.0f && event.values[0] < 160.0f);
          }
          @Override public void onAccuracyChanged(final android.hardware.Sensor sensor, final int accuracy) {}
        };
      }
    }
    DashboardPrefs.load(this);
    AndroidEnv.init(this);
    AndroidEnv.setActivity(this);

    // Opt-in (Options > Other > Show over lockscreen): game window stays
    // visible above the keyguard and wakes it at launch. Off by default.
    if(AndroidEnv.showOverLockscreen()) {
      if(android.os.Build.VERSION.SDK_INT >= 27) {
        this.setShowWhenLocked(true);
        this.setTurnScreenOn(true);
      } else {
        this.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
          | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
      }
    }

    // Shared logs in Documents/Severed Chains/logs: crash logs in every build,
    // verbose engine logs in debug builds. API 26-28 need WRITE_EXTERNAL_STORAGE
    // at runtime; MediaStore covers 29+. If the user denies, logging is a no-op.
    if(GameLog.needsPermission(this)) {
      this.requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_LOG_STORAGE);
    }
    GameLog.init(this);
    GameLog.installCrashHandler();
    CrashReporter.init(this);
    // Session-scoped diagnostics: async event drain into
    // Documents/Severed Chains/logs/sessions/, ANR watchdog and the
    // native-crash tombstone handler.
    legend.game.android.diagnostics.DiagnosticsManager.init(this);
    if(this.getIntent().getBooleanExtra("diagnostics", false)) {
      this.startActivity(new android.content.Intent(this,
        legend.game.android.diagnostics.ui.DiagnosticsActivity.class));
    }
    // Loopback screen-inspection endpoint for debugging/automation —
    // debuggable builds only, bound to 127.0.0.1 so it can't leave the device.
    if((this.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      GameInspector.startServer();
    }
    // Escalates the persisted GL fallback level if the previous run died
    // during GL init (native driver crashes never reach the Java handler).
    GlesCompat.init(this);

    // Test hook: --ez force_es31 true exercises the GS-less ES 3.1 render
    // path on hardware that supports ES 3.2 (e.g. for Mali testing).
    GlesCompat.forceEs31 = this.getIntent().getBooleanExtra("force_es31", false);

    // Upstream log4j2.xml uses fileName="debug.log", staged with the Android
    // rewrite to ${sys:legend.baseDir}/debug.log (relative paths resolve
    // against /, which is read-only on Android).
    System.setProperty("legend.baseDir", this.getFilesDir().getAbsolutePath());

    // Upstream resolves everything relative to the working directory
    // (files/, isos/, saves/, gfx/, config.dcnf). Android locks user.dir to /,
    // so make the real process cwd the app dir. user.dir must be set BEFORE
    // the default filesystem initializes: it bakes user.dir in at
    // construction and uses it for toAbsolutePath() (which Files APIs like
    // createDirectories call internally). Set early, relative paths resolve
    // via baked user.dir; if the FS was already initialized in kernel-cwd
    // mode, the chdir below keeps them resolving through the kernel. Either
    // way they land in the app dir.
    System.setProperty("user.dir", this.getFilesDir().getAbsolutePath());
    FileSystems.getDefault();
    Path.of("init").getFileSystem();
    try {
      NativeOs.chdir(this.getFilesDir().getAbsolutePath());
    } catch(final IOException e) {
      throw new RuntimeException("Failed to set working directory", e);
    }
    JdkCompat.setBaseDir(this.getFilesDir().toPath());



    try {
      this.extractAssets();
    } catch(final IOException e) {
      Log.e(TAG, "Failed to extract assets", e);
    }

    new File(this.getFilesDir(), "isos").mkdirs();
    new File(this.getFilesDir(), "saves").mkdirs();

    // Soft keyboard must never resize/pan the surface: a resize would churn
    // the EGL surface handshake every time the IME opens.
    this.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);

    // A game-data location change queues a move of the multi-GB files/
    // tree — run it before deciding which screen to show so the engine
    // never boots on a half-moved install.
    if(AndroidEnv.pendingDataMigration() != null) {
      this.showDataMigration();
    } else {
      this.proceedToGameOrSetup();
    }

    // Track physical gamepad hotplug
    final InputManager inputManager = (InputManager)this.getSystemService(INPUT_SERVICE);
    inputManager.registerInputDeviceListener(new InputManager.InputDeviceListener() {
      @Override
      public void onInputDeviceAdded(final int deviceId) {
        if(AndroidInput.isGamepad(InputDevice.getDevice(deviceId))) {
          AndroidInput.gamepadAdded(deviceId);
        }
      }

      @Override
      public void onInputDeviceRemoved(final int deviceId) {
        AndroidInput.gamepadRemoved(deviceId);
      }

      @Override
      public void onInputDeviceChanged(final int deviceId) {
      }
    }, null);
  }

  private void proceedToGameOrSetup() {
    // First run (or a rerun after an incomplete unpack): the launcher opens
    // in setup mode to stage disc images before the engine starts.
    // -e force_setup 1 reopens setup mode to manage discs on an unpacked
    // install.
    if(this.isUnpacked() && !this.getIntent().getBooleanExtra("force_setup", false)) {
      this.showLauncherOrGame();
    } else {
      this.launcherView = new LauncherView(this, this::showGame, true);
      this.setContentView(this.launcherView);
    }
  }

  /** Renderer/driver pre-launch screen unless the user turned it off;
   *  -e force_launcher 1 reopens it. */
  private void showLauncherOrGame() {
    if(!AndroidEnv.skipLauncher() || this.getIntent().getBooleanExtra("force_launcher", false)) {
      this.launcherView = new LauncherView(this, this::showGame, false);
      this.setContentView(this.launcherView);
    } else {
      this.showGame();
    }
  }

  private boolean isUnpacked() {
    return new File(AndroidEnv.gameFilesDir().toFile(), "version").isFile();
  }

  /**
   * Move files/ to the newly selected storage root with a progress screen.
   * Destination unavailable (card pulled) → revert the pref and boot from
   * the old root. Any copy failure → partial destination is cleaned up by
   * DataMigration, the pref reverts, and the old install keeps working.
   */
  private void showDataMigration() {
    final String from = AndroidEnv.pendingDataMigration();
    final String to = AndroidEnv.gameDataLocation();
    final File srcRoot = AndroidEnv.dataRootFor(from);
    final File dstRoot = AndroidEnv.dataRootFor(to);

    if(srcRoot == null || dstRoot == null) {
      Log.w(TAG, "Data migration aborted: root unavailable (from=" + from + " to=" + to + ")");
      AndroidEnv.revertDataMigration(from);
      this.proceedToGameOrSetup();
      return;
    }

    final java.io.File src = new java.io.File(srcRoot, "files");
    if(!src.isDirectory()) {
      // Nothing to move — selection just applies going forward.
      AndroidEnv.clearDataMigration();
      this.proceedToGameOrSetup();
      return;
    }

    final android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
    layout.setOrientation(android.widget.LinearLayout.VERTICAL);
    layout.setGravity(android.view.Gravity.CENTER);
    final int pad = this.getResources().getDisplayMetrics().density > 0
      ? (int)(24 * this.getResources().getDisplayMetrics().density) : 24;
    layout.setPadding(pad, pad, pad, pad);
    layout.setBackgroundColor(0xff151210);

    final android.widget.TextView title = new android.widget.TextView(this);
    title.setText("Moving game data");
    title.setTextColor(0xffe8ddc9);
    title.setTextSize(18);
    layout.addView(title);

    final android.widget.TextView status = new android.widget.TextView(this);
    status.setText(src.getAbsolutePath() + "  →  " + new java.io.File(dstRoot, "files").getAbsolutePath());
    status.setTextColor(0xff9a8f80);
    status.setTextSize(12);
    status.setPadding(0, pad / 3, 0, 0);
    layout.addView(status);

    final android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(1000);
    layout.addView(bar, new android.widget.LinearLayout.LayoutParams(
      android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
      android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

    final android.widget.TextView pct = new android.widget.TextView(this);
    pct.setTextColor(0xff9a8f80);
    pct.setTextSize(12);
    pct.setPadding(0, pad / 3, 0, 0);
    layout.addView(pct);

    this.setContentView(layout);

    new Thread(() -> {
      try {
        DataMigration.moveTree(src.toPath(), new java.io.File(dstRoot, "files").toPath(), (done, total) -> this.runOnUiThread(() -> {
          final int p = total > 0 ? (int)(done * 1000 / total) : 0;
          bar.setProgress(p);
          pct.setText(String.format(java.util.Locale.US, "%.1f / %.1f GB", done / 1e9, total / 1e9));
        }));
        AndroidEnv.clearDataMigration();
      } catch(final java.io.IOException e) {
        Log.e(TAG, "Game data migration failed", e);
        this.runOnUiThread(() -> android.widget.Toast.makeText(this,
          "Couldn't move game data — keeping " + ("sd".equals(from) ? "SD card" : "internal") + " storage",
          android.widget.Toast.LENGTH_LONG).show());
        AndroidEnv.revertDataMigration(from);
      }
      this.runOnUiThread(this::proceedToGameOrSetup);
    }, "data-migration").start();
  }

  private void showGame() {
    this.launcherView = null;
    this.gameUi = true;

    this.surfaceView = new SurfaceView(this);
    this.touchControls = new TouchControlsView(this);
    this.touchControls.setVisibility(this.touchControlsSuppressed ? android.view.View.GONE : android.view.View.VISIBLE);
    this.perfOverlay = new PerfOverlayView(this);
    // Virtual a11y nodes mirroring the engine-drawn text (menus/dialogue)
    GameInspector.attach(this.surfaceView, GameInspector::injectTap);

    final ImeTargetView imeView = new ImeTargetView(this);
    AndroidEnv.setImeView(imeView);

    final FrameLayout root = new FrameLayout(this);
    this.gameRoot = root;
    // The decor's theme background only paints the appBounds region — set
    // the window background itself so the band covers the nav-bar area too
    this.getWindow().setBackgroundDrawable(new android.graphics.drawable.GradientDrawable(
      android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
      new int[] {0xff151210, 0xff302a24}));
    root.addView(this.surfaceView, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    root.addView(imeView, new FrameLayout.LayoutParams(1, 1));
    root.addView(this.touchControls, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    root.addView(this.perfOverlay, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    this.setContentView(root);
    this.applySurfaceLayout();
    // The hinge may already report half-opened from the launcher screen —
    // gameUi only flips here, so re-evaluate the fold layout now.
    this.updateFoldMode();

    this.surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
      @Override
      public void surfaceCreated(final SurfaceHolder holder) {
        Log.i(TAG, "surfaceCreated: valid=" + holder.getSurface().isValid());
      }

      @Override
      public void surfaceChanged(final SurfaceHolder holder, final int format, final int width, final int height) {
        Log.i(TAG, "surfaceChanged: " + width + "x" + height + " valid=" + holder.getSurface().isValid());
        AndroidEnv.setSurface(holder.getSurface(), width, height);
        AndroidEnv.startGameOnce();
      }

      @Override
      public void surfaceDestroyed(final SurfaceHolder holder) {
        Log.i(TAG, "surfaceDestroyed");
        // Blocks until the game thread releases the EGL surface (or ~2s)
        AndroidEnv.surfaceDestroyed();
      }
    });
  }

  /** In portrait the game surface is a 4:3 band across the top of the screen;
   *  the touch controls own the space below it. Landscape keeps fullscreen. */
  private void applySurfaceLayout() {
    if(this.surfaceView == null) {
      return;
    }
    final boolean foldMode = this.foldDashboard != null;
    final boolean portrait = !foldMode && this.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    if(foldMode) {
      // Top half is the game surface; the dashboard sits centred 4:3 in the
      // bottom half and the touch controls split into the side strips.
      final android.util.DisplayMetrics m = this.getResources().getDisplayMetrics();
      final int bandH = m.heightPixels - m.heightPixels / 2;
      this.surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, m.heightPixels / 2, Gravity.TOP));
      final int dashW = Math.min(m.widthPixels, Math.round(bandH * 4f / 3f));
      final int dashH = Math.round(dashW * 3f / 4f);
      this.foldDashboard.setLayoutParams(new FrameLayout.LayoutParams(
        dashW, dashH, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));
    } else if(portrait) {
      final int widthPx = this.getResources().getDisplayMetrics().widthPixels;
      this.surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, Math.round(widthPx * 0.75f), Gravity.TOP));
    } else {
      this.surfaceView.setLayoutParams(new FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    // Portrait keeps content below the status bar/cutout while still filling
    // the nav area — a plain margin on the full-bleed root does both.
    if(this.gameRoot != null && this.gameRoot.getLayoutParams() instanceof FrameLayout.LayoutParams rlp) {
      rlp.topMargin = portrait ? this.statusBarHeightPx() : 0;
      this.gameRoot.setLayoutParams(rlp);
    }
  }

  private int statusBarHeightPx() {
    final int id = this.getResources().getIdentifier("status_bar_height", "dimen", "android");
    return id != 0 ? this.getResources().getDimensionPixelSize(id) : Math.round(48 * this.getResources().getDisplayMetrics().density);
  }


  @Override
  public void onConfigurationChanged(final Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    // Rotating out of laptop posture while half-folded drops the fold layout
    this.updateFoldMode();
    this.applySurfaceLayout();
  }

  // ------------------------------------------------------------------
  // Input routing -> AndroidInput queue (consumed by tickInput on the game thread)
  // ------------------------------------------------------------------

  @Override
  public boolean dispatchKeyEvent(final KeyEvent event) {
    final int keyCode = event.getKeyCode();
    if(keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
      return super.dispatchKeyEvent(event);
    }

    // While the setup view is showing, keys/d-pad belong to the UI toolkit
    if(!this.gameUi) {
      return super.dispatchKeyEvent(event);
    }

    if(AndroidInput.handleKeyEvent(event)) {
      return true;
    }

    return super.dispatchKeyEvent(event);
  }

  @Override
  public boolean dispatchGenericMotionEvent(final MotionEvent event) {
    if(!this.gameUi) {
      return super.dispatchGenericMotionEvent(event);
    }

    if(AndroidInput.handleGenericMotionEvent(event)) {
      return true;
    }

    return super.dispatchGenericMotionEvent(event);
  }

  @Override
  public boolean dispatchTouchEvent(final MotionEvent event) {
    if(!this.gameUi) {
      return super.dispatchTouchEvent(event);
    }

    // A folded dashboard owns its rect — it is touch-interactive (items,
    // tabs, pages), so route its touches in view-local coords before the
    // controls/mouse path sees them.
    if(this.foldDashboard != null && this.foldDashboard.isShown()) {
      this.foldDashboard.getLocationInWindow(this.dashLoc);
      if(event.getX() >= this.dashLoc[0] && event.getX() < this.dashLoc[0] + this.foldDashboard.getWidth()
        && event.getY() >= this.dashLoc[1] && event.getY() < this.dashLoc[1] + this.foldDashboard.getHeight()) {
        event.offsetLocation(-this.dashLoc[0], -this.dashLoc[1]);
        try {
          return this.foldDashboard.dispatchTouchEvent(event);
        } finally {
          event.offsetLocation(this.dashLoc[0], this.dashLoc[1]);
        }
      }
    }

    // Events arrive in window coordinates but hit-testing and the mouse path
    // both expect view-local space — translate for the portrait top margin.
    // The surface is the stable anchor: the controls view may be GONE while a
    // second screen is attached, where getLocationInWindow can go stale.
    this.surfaceView.getLocationInWindow(this.viewLoc);
    event.offsetLocation(-this.viewLoc[0], -this.viewLoc[1]);

    try {
      if(!this.touchControlsSuppressed && this.touchControls.handleTouch(event)) {
        // The overlay can swallow the release of a gesture the mouse path
        // started (second finger claimed a control first) — a held click
        // would never see its up.
        if(this.mousePointerId != -1) {
          final int masked = event.getActionMasked();
          if(masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL
              || (masked == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == this.mousePointerId)) {
            AndroidInput.mouseButton(1, false);
            this.mousePointerId = -1;
          }
        }
        return true;
      }

      this.handleMouseTouch(event);
      return true;
    } finally {
      event.offsetLocation(this.viewLoc[0], this.viewLoc[1]);
    }
  }

  /** Single-finger touch on the game surface acts as mouse move + button 1. */
  private void handleMouseTouch(final MotionEvent event) {
    switch(event.getActionMasked()) {
      case MotionEvent.ACTION_DOWN -> {
        this.mousePointerId = event.getPointerId(0);
        AndroidInput.mouseMove(event.getX(), event.getY());
        AndroidInput.mouseButton(1, true);
      }

      case MotionEvent.ACTION_MOVE -> {
        if(this.mousePointerId != -1) {
          final int idx = event.findPointerIndex(this.mousePointerId);
          if(idx >= 0) {
            AndroidInput.mouseMove(event.getX(idx), event.getY(idx));
          }
        }
      }

      case MotionEvent.ACTION_UP -> {
        if(this.mousePointerId != -1) {
          final int idx = event.findPointerIndex(this.mousePointerId);
          if(idx >= 0) {
            AndroidInput.mouseMove(event.getX(idx), event.getY(idx));
          }
          AndroidInput.mouseButton(1, false);
          this.mousePointerId = -1;
        }
      }

      case MotionEvent.ACTION_POINTER_UP -> {
        if(event.getPointerId(event.getActionIndex()) == this.mousePointerId) {
          AndroidInput.mouseButton(1, false);
          this.mousePointerId = -1;
        }
      }

      case MotionEvent.ACTION_CANCEL -> {
        if(this.mousePointerId != -1) {
          AndroidInput.mouseButton(1, false);
          this.mousePointerId = -1;
        }
      }
    }
  }

  @Override
  public void onWindowFocusChanged(final boolean hasFocus) {
    super.onWindowFocusChanged(hasFocus);
    AndroidInput.focus(hasFocus);
    if(hasFocus && android.os.Build.VERSION.SDK_INT >= 30 && this.getWindow().getInsetsController() != null) {
      this.getWindow().getInsetsController().setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
      this.getWindow().getInsetsController().hide(android.view.WindowInsets.Type.systemBars());
      // hide() rewrites the legacy visibility flags — re-assert the layout
      // flags so the decor still fills the stable (full) frame
      this.getWindow().getDecorView().setSystemUiVisibility(
        android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
          | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
          | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    } else if(hasFocus && android.os.Build.VERSION.SDK_INT < 30) {
      // No WindowInsetsController before API 30 — hide via legacy flags
      this.getWindow().getDecorView().setSystemUiVisibility(
        android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
          | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
          | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
          | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
          | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
          | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
  }

  /** Called on the UI thread via AndroidEnv.setSecondScreen — the config
   *  toggle lives on the game thread. */
  void setSecondScreen(final boolean enabled) {
    this.secondScreenEnabled = enabled;
    this.secondScreen.setEnabled(enabled);
    this.updateFoldMode();
  }

  /** Called by the hinge-angle listener on the UI thread. */
  private void setFolded(final boolean folded) {
    if(this.folded != folded) {
      this.folded = folded;
      this.updateFoldMode();
    }
  }

  /** Half-opened foldable: embed the party dashboard in the bottom half of
   *  the window and split the touch controls into the side strips. The
   *  same PartyFeed pipeline feeds it — PartyFeed.connected() goes true,
   *  so all dashboard semantics (turn routing, HUD hiding) apply. */
  private void updateFoldMode() {
    // Book-style foldables only, laptop posture: the window must be landscape
    // (each half is a landscape region) and the panel must be near-square —
    // book folds are ~1.0-1.3:1 (Fold/Pixel Fold/Duo) while flip-style
    // devices unfold to ~2.4:1 portrait. The aspect check additionally
    // excludes a flip held sideways while half-opened (landscape window but
    // a vertical fold the layout would straddle).
    final boolean landscape = this.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    final boolean active = this.folded && landscape && this.isBookFoldPanel() && this.secondScreenEnabled && this.gameUi;
    if(active && this.foldDashboard == null) {
      this.foldDashboard = new PartyDashboard(this);
      this.foldDashboard.addOnAttachStateChangeListener(new PartyFeed(this.foldDashboard));
      this.gameRoot.addView(this.foldDashboard);
    } else if(!active && this.foldDashboard != null) {
      this.gameRoot.removeView(this.foldDashboard);
      this.foldDashboard = null;
    }
    if(this.touchControls != null) {
      this.touchControls.setFolded(active);
    }
    this.applySurfaceLayout();
  }

  /** Book-style panel check: the display in its natural (portrait) aspect
   *  is near-square on book foldables, tall on flips. */
  private boolean isBookFoldPanel() {
    final android.view.Display display = this.getDisplay();
    if(display == null) {
      return false;
    }
    final android.graphics.Point p = new android.graphics.Point();
    display.getRealSize(p);
    // Normalize to the panel's natural portrait aspect — book foldables are
    // near-square (~1.0-1.3:1), flips are tall (~2.4:1)
    final int naturalW = Math.min(p.x, p.y);
    final int naturalH = Math.max(p.x, p.y);
    return (float)naturalH / naturalW < 1.6f;
  }

  /** Dual-screen attach hides the overlay — the device has physical controls
   *  and the lower panel takes over the second display. UI thread only. */
  void setTouchControlsSuppressed(final boolean suppressed) {
    this.touchControlsSuppressed = suppressed;
    if(this.touchControls != null) {
      this.touchControls.setVisibility(suppressed ? android.view.View.GONE : android.view.View.VISIBLE);
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    this.secondScreen.start();
    if(this.hingeListener != null) {
      ((android.hardware.SensorManager)this.getSystemService(SENSOR_SERVICE))
        .registerListener(this.hingeListener, this.hingeSensor, android.hardware.SensorManager.SENSOR_DELAY_UI);
    }
  }

  @Override
  protected void onStop() {
    if(this.hingeListener != null) {
      ((android.hardware.SensorManager)this.getSystemService(SENSOR_SERVICE))
        .unregisterListener(this.hingeListener);
    }
    this.secondScreen.stop();
    super.onStop();
  }

  @Override
  protected void onPause() {
    super.onPause();
    AL10.pauseAll();
  }

  @Override
  protected void onResume() {
    super.onResume();
    this.secondScreen.refresh();
    AL10.resumeAll();
  }

  @Override
  protected void onActivityResult(final int requestCode, final int resultCode, final Intent data) {
    if(this.launcherView != null) {
      this.launcherView.onPickerResult(requestCode, resultCode, data);
    }
  }

  /** Extract bundled assets (gfx/) to the working directory once per install. */
  private void extractAssets() throws IOException {
    final String version;
    try {
      // Same-versionCode updates (dispatch/dev builds) still change
      // lastUpdateTime, so bundled assets can never go stale.
      final android.content.pm.PackageInfo info = this.getPackageManager().getPackageInfo(this.getPackageName(), 0);
      final long code = android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
      version = code + "-" + info.lastUpdateTime;
    } catch(final android.content.pm.PackageManager.NameNotFoundException e) {
      throw new IOException(e);
    }

    final File marker = new File(this.getFilesDir(), ".assets-" + version);
    if(marker.exists()) {
      return;
    }

    this.extractAssetDir("gfx");
    this.extractAssetDir("lang");
    this.extractAssetDir("patches");
    // mods/ mirrors APK assets exactly; wipe it first so files from mods
    // removed in a newer build don't linger on upgraded installs.
    deleteRecursively(new File(this.getFilesDir(), "mods"));
    this.extractAssetDir("mods");
    this.extractAssetDir("log4j2.xml");
    marker.createNewFile();
  }

  private static void deleteRecursively(final File file) {
    final File[] children = file.listFiles();
    if(children != null) {
      for(final File child : children) {
        deleteRecursively(child);
      }
    }
    //noinspection ResultOfMethodCallIgnored
    file.delete();
  }

  private void extractAssetDir(final String path) throws IOException {
    final String[] children = this.getAssets().list(path);
    if(children == null) {
      return;
    }
    if(children.length == 0) {
      // file
      final File out = new File(this.getFilesDir(), path);
      out.getParentFile().mkdirs();
      try(final InputStream in = this.getAssets().open(path); final OutputStream os = new FileOutputStream(out)) {
        in.transferTo(os);
      }
      return;
    }
    for(final String child : children) {
      this.extractAssetDir(path + "/" + child);
    }
  }
}
