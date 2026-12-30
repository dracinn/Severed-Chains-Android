package legend.core.platform;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.util.Log;
import android.view.Surface;
import legend.core.platform.input.InputClass;
import legend.core.platform.input.InputMod;
import legend.core.renderer.RenderApi;
import legend.core.renderer.opengles.GlesApi;
import legend.game.android.AndroidEnv;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;

/**
 * Android Window: wraps the SurfaceView's Surface plus a self-managed EGL
 * context (created on the game thread which owns the upstream render loop).
 * Mirrors SdlWindow's contract: tick() = swapBuffers + onDraw.
 */
public class AndroidWindow extends Window {
  private static final String TAG = "SC-Window";

  private final AndroidPlatformManager manager;
  private final RenderApi renderApi;
  private final Action render;

  private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
  private EGLContext context = EGL14.EGL_NO_CONTEXT;
  private EGLConfig config;
  private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
  private EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
  private Surface surface;
  private long boundGeneration = -1;
  private int width;
  private int height;

  /** True while the GL context is owned by ANGLE (GLES-over-Vulkan). */
  private boolean angle;
  private boolean angleAttempted;

  private boolean shouldClose;
  boolean hasFocus = true;

  /** Currently-held mods */
  final Set<InputMod> mods = EnumSet.noneOf(InputMod.class);
  /** The last way the user interacted with this window */
  InputClass currentInputClass = InputClass.KEYBOARD;

  public AndroidWindow(final AndroidPlatformManager manager) {
    this.manager = manager;

    // The Surface can be destroyed between the Activity callback and us
    // reaching eglCreateWindowSurface; keep retrying with the next valid one.
    while(true) {
      this.surface = AndroidEnv.awaitSurface();
      try {
        this.createEglContext();
        break;
      } catch(final RuntimeException e) {
        this.teardownEgl();
        Log.w(TAG, "Surface went stale before eglCreateWindowSurface; waiting for the next one");
      }
    }

    final AndroidEnv.Pending pending = AndroidEnv.peekPendingSurface();
    this.boundGeneration = pending != null ? pending.generation : -1;

    this.renderApi = new GlesApi();

    this.render = this.manager.addAction(new Action(this::tick, 60));
  }

  private void createEglContext() {
    // If the process dies before the first frame lands (native driver
    // crash), the marker survives and GlesCompat escalates the fallback
    // level on next launch.
    legend.game.android.GlesCompat.markGlInit();

    // Backend selection: the Vulkan preference (or AUTO with ANGLE present)
    // attempts GLES-over-Vulkan once; any failure falls back to the system
    // GLES driver for the rest of this boot.
    final boolean wantAngle = !this.angleAttempted && "vulkan".equals(AndroidEnv.effectiveBackend());
    if(wantAngle) {
      this.angleAttempted = true;
      AndroidEnv.markGlBackend("vulkan");
      if(this.createAngleContext()) {
        this.angle = true;
        this.dumpGlInfo(true);
        legend.game.android.diagnostics.capture.GraphicsDiagnostics.onContextCreated(true);
        return;
      }
      Log.w(TAG, "ANGLE init failed — falling back to system GLES driver");
    }

    AndroidEnv.markGlBackend("gles");
    final String glErr = legend.game.android.GlNative.init("", false);
    if(glErr != null) {
      throw new RuntimeException("GL dispatch init failed: " + glErr);
    }
    this.display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
    if(this.display == EGL14.EGL_NO_DISPLAY) {
      throw new RuntimeException("eglGetDisplay failed");
    }

    final int[] version = new int[2];
    if(!EGL14.eglInitialize(this.display, version, 0, version, 1)) {
      throw new RuntimeException("eglInitialize failed: " + EGL14.eglGetError());
    }
    Log.i(TAG, "EGL " + version[0] + "." + version[1]);

    final int[] configAttribs = {
      EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES3_BIT_KHR
      EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
      EGL14.EGL_RED_SIZE, 8,
      EGL14.EGL_GREEN_SIZE, 8,
      EGL14.EGL_BLUE_SIZE, 8,
      EGL14.EGL_ALPHA_SIZE, 8,
      EGL14.EGL_DEPTH_SIZE, 24,
      EGL14.EGL_STENCIL_SIZE, 8,
      EGL14.EGL_NONE,
    };

    final EGLConfig[] configs = new EGLConfig[1];
    final int[] numConfigs = new int[1];
    if(!EGL14.eglChooseConfig(this.display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
      throw new RuntimeException("eglChooseConfig failed: " + EGL14.eglGetError());
    }
    this.config = configs[0];

    // Request ES 3.2; fall back to a generic ES 3.x context. Debug builds ask
    // for a debug context so upstream's GL debug callback (GlesApi.init) runs.
    final boolean debuggable = (AndroidEnv.context().getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    final int[] ctx32Attribs = debuggable
      ? new int[] {
        EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
        0x30FB /* EGL_CONTEXT_MINOR_VERSION */, 2,
        0x30FC /* EGL_CONTEXT_FLAGS_KHR */, 0x1 /* EGL_CONTEXT_OPENGL_DEBUG_BIT_KHR */,
        EGL14.EGL_NONE,
      }
      : new int[] {
        EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
        0x30FB /* EGL_CONTEXT_MINOR_VERSION */, 2,
        EGL14.EGL_NONE,
      };
    this.context = EGL14.eglCreateContext(this.display, this.config, EGL14.EGL_NO_CONTEXT, ctx32Attribs, 0);
    if(this.context == EGL14.EGL_NO_CONTEXT) {
      this.context = EGL14.eglCreateContext(this.display, this.config, EGL14.EGL_NO_CONTEXT, new int[] {
        EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
        0x30FB /* EGL_CONTEXT_MINOR_VERSION */, 2,
        EGL14.EGL_NONE,
      }, 0);
    }
    if(this.context == EGL14.EGL_NO_CONTEXT) {
      this.context = EGL14.eglCreateContext(this.display, this.config, EGL14.EGL_NO_CONTEXT, new int[] {
        EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
        EGL14.EGL_NONE,
      }, 0);
    }
    if(this.context == EGL14.EGL_NO_CONTEXT) {
      throw new RuntimeException("eglCreateContext failed: " + EGL14.eglGetError());
    }

    // Stand-in surface so the context stays valid while no window exists
    this.pbuffer = EGL14.eglCreatePbufferSurface(this.display, this.config, new int[] {
      EGL14.EGL_WIDTH, 1,
      EGL14.EGL_HEIGHT, 1,
      EGL14.EGL_NONE,
    }, 0);
    if(this.pbuffer == EGL14.EGL_NO_SURFACE) {
      throw new RuntimeException("eglCreatePbufferSurface failed: " + EGL14.eglGetError());
    }

    this.createWindowSurface(this.surface, AndroidEnv.surfaceWidth(), AndroidEnv.surfaceHeight());

    // VSync-aligned FIFO — interval 0 let buffers pile up mid-scan and
    // jittered presentation; 1 paces the queue to display refresh.
    EGL14.eglSwapInterval(this.display, 1);
    this.dumpGlInfo(false);
    legend.game.android.diagnostics.capture.GraphicsDiagnostics.onContextCreated(false);
  }

  /**
   * ANGLE GLES-over-Vulkan context. EGL objects live in gl_jni.cpp statics —
   * the app is single-window so no handles need to round-trip through Java.
   * Returns false on any failure so the caller can fall back to the system
   * driver.
   */
  private boolean createAngleContext() {
    final java.io.File angleDir = legend.game.android.AngleLibs.dir();
    if(angleDir == null) {
      Log.w(TAG, "ANGLE libs not bundled in this build");
      return false;
    }

    try {
      // Driver selection for the libscvk shim: "system" → stock vendor
      // Vulkan; anything else resolves to a vulkan.*.so filename under
      // files/turnip (bundled + user-dropped builds for other Adreno SoCs).
      final java.io.File turnipDir = legend.game.android.TurnipLibs.dir();
      final String driver = legend.game.android.TurnipLibs.resolve(AndroidEnv.vulkanDriver());
      android.system.Os.setenv("SC_TURNIP_DIR", turnipDir.getAbsolutePath() + "/", true);
      android.system.Os.setenv("SC_TURNIP_NAME", driver, true);
      Log.i(TAG, "vulkan driver: " + AndroidEnv.vulkanDriver() + " -> " + driver);
    } catch(final Exception ignored) { }

    final String err = legend.game.android.GlNative.init(angleDir.getAbsolutePath(), true);
    if(err != null) {
      Log.w(TAG, "ANGLE lib load failed: " + err);
      return false;
    }

    final boolean debuggable = (AndroidEnv.context().getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    final int initErr = legend.game.android.GlNative.eglInitAngle(debuggable);
    if(initErr != 0) {
      Log.w(TAG, "ANGLE eglInit failed: 0x" + Integer.toHexString(initErr));
      legend.game.android.GlNative.eglTerminate();
      return false;
    }
    Log.i(TAG, "ANGLE EGL initialized (GLES-over-Vulkan)");
    this.angle = true;

    try {
      this.createWindowSurface(this.surface, AndroidEnv.surfaceWidth(), AndroidEnv.surfaceHeight());
    } catch(final RuntimeException e) {
      legend.game.android.GlNative.eglTerminate();
      this.angle = false;
      return false;
    }
    legend.game.android.GlNative.eglSwapInterval(1);
    return true;
  }

  private void dumpGlInfo(final boolean angle) {
    // ES feature level (e.g. Mali Midgard tops out at ES 3.1 - no geometry
    // shaders); GlesCompat drives shader variants and mesh adaptation. ANGLE
    // always reports full ES 3.2.
    final String glVersion = legend.game.android.GlNative.glGetString(android.opengl.GLES20.GL_VERSION);
    legend.game.android.GlesCompat.detect(glVersion);

    // Dump GL/EGL caps into the support log - the key data for triaging
    // unsupported GPUs.
    legend.game.android.GameLog.logGlInfo(
      legend.game.android.GlNative.glGetString(android.opengl.GLES20.GL_VENDOR),
      legend.game.android.GlNative.glGetString(android.opengl.GLES20.GL_RENDERER),
      glVersion,
      legend.game.android.GlNative.glGetString(android.opengl.GLES20.GL_SHADING_LANGUAGE_VERSION),
      legend.game.android.GlNative.glGetString(android.opengl.GLES20.GL_EXTENSIONS),
      angle ? legend.game.android.GlNative.eglQueryString(EGL14.EGL_VENDOR) : EGL14.eglQueryString(this.display, EGL14.EGL_VENDOR),
      angle ? legend.game.android.GlNative.eglQueryString(EGL14.EGL_VERSION) : EGL14.eglQueryString(this.display, EGL14.EGL_VERSION),
      angle ? legend.game.android.GlNative.eglQueryString(EGL14.EGL_CLIENT_APIS) : EGL14.eglQueryString(this.display, EGL14.EGL_CLIENT_APIS),
      angle ? legend.game.android.GlNative.eglQueryString(EGL14.EGL_EXTENSIONS) : EGL14.eglQueryString(this.display, EGL14.EGL_EXTENSIONS));
  }

  /** (Re)create the window EGL surface for the given Android surface. */
  private void createWindowSurface(final Surface surface, final int w, final int h) {
    // Unbind before destroying: destroying a still-current EGLSurface defers
    // the destroy, leaving the native window connected so a re-create on the
    // same Surface fails with EGL_BAD_ALLOC.
    this.releaseWindowSurface();

    this.surface = surface;
    if(this.angle) {
      if(!legend.game.android.GlNative.eglCreateWindowSurface(surface)) {
        legend.game.android.GlNative.eglMakeCurrentPbuffer();
        throw new RuntimeException("ANGLE eglCreateWindowSurface failed");
      }
      if(!legend.game.android.GlNative.eglMakeCurrentWindow()) {
        throw new RuntimeException("ANGLE eglMakeCurrent failed");
      }
    } else {
      this.eglSurface = EGL14.eglCreateWindowSurface(this.display, this.config, surface, new int[] {EGL14.EGL_NONE}, 0);
      if(this.eglSurface == EGL14.EGL_NO_SURFACE) {
        // Leave the context current on the pbuffer so GL calls stay valid
        EGL14.eglMakeCurrent(this.display, this.pbuffer, this.pbuffer, this.context);
        throw new RuntimeException("eglCreateWindowSurface failed: " + EGL14.eglGetError());
      }

      if(!EGL14.eglMakeCurrent(this.display, this.eglSurface, this.eglSurface, this.context)) {
        throw new RuntimeException("eglMakeCurrent failed: " + EGL14.eglGetError());
      }
    }

    if(w != this.width || h != this.height) {
      this.width = w;
      this.height = h;
      this.events().onResize(w, h);
    }
    legend.game.android.diagnostics.capture.GraphicsDiagnostics.onSurfaceBound(w, h);
  }

  /** Destroy the window EGL surface, keeping the context alive on the pbuffer. */
  private void releaseWindowSurface() {
    legend.game.android.diagnostics.capture.GraphicsDiagnostics.onSurfaceReleased();
    if(this.angle) {
      legend.game.android.GlNative.eglMakeCurrentPbuffer();
      legend.game.android.GlNative.eglDestroyWindowSurface();
      this.boundGeneration = -1;
      Log.i(TAG, "Released ANGLE window surface; context parked on pbuffer");
      return;
    }
    if(this.eglSurface != EGL14.EGL_NO_SURFACE) {
      EGL14.eglMakeCurrent(this.display, this.pbuffer, this.pbuffer, this.context);
      EGL14.eglDestroySurface(this.display, this.eglSurface);
      this.eglSurface = EGL14.EGL_NO_SURFACE;
      this.boundGeneration = -1;
      Log.i(TAG, "Released window EGL surface; context parked on pbuffer");
    }
  }

  @Override
  public RenderApi getRenderApi() {
    return this.renderApi;
  }

  @Override
  protected void destroy() {
    this.manager.removeAction(this.render);
    this.events().onClose();

    this.teardownEgl();
  }

  private void teardownEgl() {
    if(this.angle) {
      legend.game.android.GlNative.eglTerminate();
      this.angle = false;
      return;
    }
    if(this.display != EGL14.EGL_NO_DISPLAY) {
      EGL14.eglMakeCurrent(this.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
      if(this.eglSurface != EGL14.EGL_NO_SURFACE) {
        EGL14.eglDestroySurface(this.display, this.eglSurface);
        this.eglSurface = EGL14.EGL_NO_SURFACE;
      }
      if(this.pbuffer != EGL14.EGL_NO_SURFACE) {
        EGL14.eglDestroySurface(this.display, this.pbuffer);
        this.pbuffer = EGL14.EGL_NO_SURFACE;
      }
      if(this.context != EGL14.EGL_NO_CONTEXT) {
        EGL14.eglDestroyContext(this.display, this.context);
        this.context = EGL14.EGL_NO_CONTEXT;
      }
      EGL14.eglTerminate(this.display);
      this.display = EGL14.EGL_NO_DISPLAY;
    }
  }

  @Override
  protected boolean shouldClose() {
    return this.shouldClose;
  }

  @Override
  public void show() {
    this.events().onResize(AndroidEnv.surfaceWidth(), AndroidEnv.surfaceHeight());
  }

  @Override
  public void close() {
    this.shouldClose = true;
  }

  @Override
  public void updateMonitor() {
  }

  @Override
  public void makeFullscreen() {
    // Android is always fullscreen
  }

  @Override
  public void makeWindowed() {
  }

  @Override
  public void centerWindow() {
  }

  @Override
  public void setTitle(final String title) {
  }

  @Override
  public int getWidth() {
    return AndroidEnv.surfaceWidth();
  }

  @Override
  public int getHeight() {
    return AndroidEnv.surfaceHeight();
  }

  @Override
  public boolean hasFocus() {
    return this.hasFocus;
  }

  @Override
  public InputClass getInputClass() {
    return this.currentInputClass;
  }

  @Override
  public void startTextInput() {
    AndroidEnv.showIme();
  }

  @Override
  public void stopTextInput() {
    AndroidEnv.hideIme();
  }

  @Override
  public void disableCursor() {
  }

  @Override
  public void showCursor() {
  }

  @Override
  public void hideCursor() {
  }

  @Override
  public void useNormalCursor() {
  }

  @Override
  public void usePointerCursor() {
  }

  @Override
  public void setWindowIcon(final Path path) {
  }

  @Override
  public void setFpsLimit(final int limit) {
    this.render.setExpectedFps(limit);
  }

  @Override
  public int getFpsLimit() {
    return this.render.getExpectedFps();
  }

  /**
   * Upstream frame contract: swap, then fire the draw event.
   * Also owns the surface-loss handshake: a destroyed surface is released
   * (the context parks on the pbuffer) and a newly-published surface is
   * bound. With no window surface the frame is skipped entirely, which
   * effectively pauses the game while backgrounded.
   */
  private long lastFrameNs;

  private void tick() {
    final long now = System.nanoTime();
    if(this.lastFrameNs != 0) {
      legend.game.android.diagnostics.capture.PerformanceDiagnostics.frame(now - this.lastFrameNs);
    }
    this.lastFrameNs = now;

    // Dynamic-resolution step? Re-fire the resize event between frames so
    // RenderEngine reallocates buffers at the new rung.
    if(legend.game.android.DynamicResolution.pollFrame()) {
      this.events().onResize(this.getWidth(), this.getHeight());
    }

    if(AndroidEnv.isReleaseRequested()) {
      this.releaseWindowSurface();
      AndroidEnv.ackRelease();
    }

    final AndroidEnv.Pending pending = AndroidEnv.peekPendingSurface();
    if(pending != null && pending.generation != this.boundGeneration && pending.surface.isValid()) {
      try {
        this.createWindowSurface(pending.surface, pending.width, pending.height);
        this.boundGeneration = pending.generation;
        Log.i(TAG, "Bound window surface gen " + pending.generation + " " + pending.width + "x" + pending.height);
      } catch(final RuntimeException e) {
        Log.w(TAG, "Pending surface unusable", e);
      }
    }

    final long swapStart = System.nanoTime();
    if(this.angle) {
      if(!legend.game.android.GlNative.eglSwapBuffers()) {
        return;
      }
    } else {
      if(this.eglSurface == EGL14.EGL_NO_SURFACE) {
        return;
      }
      EGL14.eglSwapBuffers(this.display, this.eglSurface);
    }
    final long swapNs = System.nanoTime() - swapStart;
    AndroidEnv.glBackendOk();
    legend.game.android.GlesCompat.glInitOk();
    this.events().onDraw();
    legend.game.android.LiveParty.tick();
    legend.game.android.PerfLog.phase(swapNs, System.nanoTime() - swapStart - swapNs);
    this.manager.clearPressed();
  }
}
