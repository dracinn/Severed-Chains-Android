package legend.game.posestudio;

import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The HD Pose Studio window.
 * <p>
 * Properties: posestudio.rig, posestudio.character, posestudio.saveDir; posestudio.selftest=&lt;png&gt; builds the window off-screen, writes a screenshot and exits
 * (used to check a packaged copy on a machine nobody is watching). Any start-up failure is shown in a dialog and written next to the poses.
 */
public final class PoseStudioApp extends Application {
  /** The active editor of the main window. */
  private static PoseStudioView current;

  /** Phase 13: one Scene Explorer window for the whole application. It outlives a context switch (the editor view is replaced, the explorer is not) and always talks to the current view. */
  private static SceneExplorerPanel explorer;
  private static NativeActorInspector nativeActors;
  private PauseTransition selftestWait;

  static void showNativeActors(final PoseStudioView from) {
    if(from.isDisposed()) {
      return;
    }
    if(nativeActors == null) {
      final var owner = from.root().getScene() == null ? null : from.root().getScene().getWindow();
      nativeActors = new NativeActorInspector(owner, () -> current == null ? null : current.explorerLive(),
        () -> current == null ? ExperienceMode.defaultMode() : current.experienceMode());
    }
    nativeActors.show();
  }

  static synchronized void showSceneExplorer(final PoseStudioView from) {
    if(from.isDisposed()) {
      return;
    }
    if(explorer == null) {
      final Path ws = from.explorerWorkspace();
      final javafx.stage.Window owner = from.root().getScene() == null ? null : from.root().getScene().getWindow();
      explorer = new SceneExplorerPanel(new SceneExplorerPanel.Host() {
        @Override
        public ExperienceMode mode() {
          return current == null ? ExperienceMode.defaultMode() : current.experienceMode();
        }

        @Override
        public boolean open(final ExplorerOpen.Plan plan) {
          return current != null && current.explorerOpen(plan);
        }

        @Override
        public LiveSnapshot live() {
          return current == null ? null : current.explorerLive();
        }

        @Override
        public String contextNotice(final ExplorerOpen.Plan plan) {
          return current == null ? "" : current.explorerContextNotice(plan);
        }

        @Override
        public void captureLive(final String instanceId) {
          if(current != null) {
            current.explorerCapture(instanceId);
          }
        }

        @Override
        public Path workspace() {
          return ws;
        }

        @Override
        public javafx.stage.Window owner() {
          return owner;
        }

        @Override
        public void say(final String text) {
          if(current != null) {
            current.explorerSay(text);
          }
        }
      }, ExplorerIndexBuilder.Roots.defaults(ws), ExplorerStore.defaultCache(ws));
    }
    explorer.show();
  }

  /** Test and screenshot hook. */
  static synchronized SceneExplorerPanel sceneExplorer() {
    return explorer;
  }

  @Override
  public void start(final Stage stage) {
    final Path saveDir = Path.of(System.getProperty("posestudio.saveDir", "../AI_Models/Kongol/Field/Derivatives/pose-studio-v1")).toAbsolutePath().normalize();
    try {
      final Path rigDir = Path.of(System.getProperty("posestudio.rig", "../AI_Models/Kongol/Field/Derivatives/runtime-rig-v3")).toAbsolutePath().normalize();
      final String character = System.getProperty("posestudio.character", "kongol");
      final String selftest = System.getProperty("posestudio.selftest");
      if(StudioFirstRun.needsStarterAssets(rigDir, System.getProperty("posestudio.rig"), System.getProperty("posestudio.library"), selftest)) {
        final Path home = Path.of(System.getProperty("posestudio.home", "")).toAbsolutePath().normalize();
        StudioFirstRun.show(stage, home, rigDir, () -> this.start(stage));
        return;
      }
      final String weaponProp = System.getProperty("posestudio.weapon", "");
      final String animProp = System.getProperty("posestudio.anim", "");
      final StudioRig rig = new StudioRig(rigDir, character);
      final StudioWeapon weapon = weaponProp.isBlank() ? null : new StudioWeapon(Path.of(weaponProp).toAbsolutePath().normalize(), rigDir, selftest != null);
      final Path animFile = animProp.isBlank() ? null : Path.of(animProp).toAbsolutePath().normalize();
      final PoseStudioView view = new PoseStudioView(rig, StudioRig.textureFile(rigDir), saveDir, selftest != null, weapon, animFile);
      current = view;
      final String selftestTask = System.getProperty("posestudio.selftestTask");
      if(selftest != null && selftestTask != null && !selftestTask.isBlank()) {
        view.startGuidedTask(PoseStudioView.GuidedTask.valueOf(selftestTask.trim()));
      }
      final String selftestContacts = System.getProperty("posestudio.selftestContacts");
      if(selftest != null && selftestContacts != null && !selftestContacts.isBlank()) {
        view.selftestContacts(selftestContacts, Float.parseFloat(System.getProperty("posestudio.selftestRootDy", "0")), Boolean.parseBoolean(System.getProperty("posestudio.selftestPlane", "false")));
      }
      if(selftest != null && Boolean.getBoolean("posestudio.selftestLive")) {
        view.selftestLive();
      }
      final StudioLayoutPrefs prefs = selftest != null ? StudioLayoutPrefs.defaults() : StudioLayoutPrefs.load();
      final Rectangle2D vb = Screen.getPrimary().getVisualBounds();
      final double initW = selftest != null ? 1500 : Math.max(820, Math.min(prefs.windowWidth, vb.getWidth() * 0.96));
      final double initH = selftest != null ? 900 : Math.max(560, Math.min(prefs.windowHeight, vb.getHeight() * 0.94));
      final Scene scene = new Scene(view.root(), initW, initH);
      this.installInitialView(stage, scene, view, saveDir, prefs, selftest != null);
      stage.setMinWidth(820);
      stage.setMinHeight(560);
      if(selftest != null) {
        stage.setX(-4000);
      } else if(prefs.maximized) {
        stage.setMaximized(true);
      }
      stage.show();
      applyMountedView(view, selftest == null ? prefs : null, weapon);
      if(selftest == null) {
        installCloseHandler(stage, () -> current, active -> {
          final StudioLayoutPrefs out = active.captureLayoutPrefs();
          out.maximized = stage.isMaximized();
          if(!stage.isMaximized()) {
            out.windowWidth = stage.getWidth();
            out.windowHeight = stage.getHeight();
          } else {
            out.windowWidth = prefs.windowWidth;
            out.windowHeight = prefs.windowHeight;
          }
          StudioLayoutPrefs.save(out);
        });
      }
      if(selftest != null) {
        this.selftestWait = new PauseTransition(Duration.seconds(2));
        this.selftestWait.setOnFinished(e -> {
          try {
            view.flush();
            final WritableImage image = scene.snapshot(null);
            final int w = (int)image.getWidth();
            final int h = (int)image.getHeight();
            final BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            final int[] row = new int[w];
            for(int y = 0; y < h; y++) {
              image.getPixelReader().getPixels(0, y, w, 1, PixelFormat.getIntArgbInstance(), row, 0, w);
              bi.setRGB(0, y, w, 1, row, 0, w);
            }
            ImageIO.write(bi, "png", Path.of(selftest).toAbsolutePath().toFile());
            System.out.println("selftest ok " + w + "x" + h);
            Platform.exit();
          } catch(final Exception ex) {
            fail(saveDir, ex, true);
          }
        });
        this.selftestWait.play();
      }
    } catch(final Throwable t) {
      this.stop();
      fail(saveDir, t, System.getProperty("posestudio.selftest") != null);
    }
  }

  void installInitialView(final Stage stage, final Scene scene, final PoseStudioView view,
                          final Path saveDir, final StudioLayoutPrefs prefs, final boolean headless) {
    current = view;
    configureContextSwitcher(stage, scene, view, saveDir, prefs, headless);
    stage.titleProperty().bind(view.documentTitleProperty());
    stage.setScene(scene);
    stage.setOnHidden(e -> {
      this.stop();
      stage.titleProperty().unbind();
      stage.setScene(null);
    });
  }

  private static void configureContextSwitcher(final Stage stage, final Scene scene, final PoseStudioView view,
                                               final Path saveDir, final StudioLayoutPrefs prefs, final boolean headless) {
    view.setContextSwitcher(new PoseStudioView.ContextSwitcher() {
      @Override
      public void switchTo(final Path r, final Path w, final Path a, final String c) throws Exception {
        switchContext(stage, scene, saveDir, prefs, r, w, a, c, headless);
      }

      @Override
      public void switchToWithCorrection(final Path r, final Path w, final Path a, final String c, final Path corr, final String disp, final BattleTimelineResolver.CorrectionState st) throws Exception {
        switchContext(stage, scene, saveDir, prefs, r, w, a, c, headless, corr, disp, st);
      }

      @Override
      public void switchDocument(final StudioRig rig, final StudioWeapon weapon, final java.util.function.Consumer<PoseStudioView> install) {
        mountContext(stage, scene, saveDir, prefs, rig, weapon, headless, install);
      }
    });
  }

  static PoseStudioView activeView() {
    return current;
  }

  @Override
  public void stop() {
    if(this.selftestWait != null) {
      this.selftestWait.stop();
      this.selftestWait.setOnFinished(null);
      this.selftestWait = null;
    }
    if(explorer != null) {
      explorer.dispose();
      explorer = null;
    }
    if(nativeActors != null) {
      nativeActors.close();
      nativeActors = null;
    }
    if(current != null) {
      current.dispose();
      current = null;
    }
  }

  static void installCloseHandler(final Stage stage, final java.util.function.Supplier<PoseStudioView> activeView,
                                  final java.util.function.Consumer<PoseStudioView> onClose) {
    stage.setOnCloseRequest(event -> {
      final PoseStudioView active = activeView.get();
      if(active == null) {
        return;
      }
      if(!active.allowDocumentReplacement("close LOD Character Studio")) {
        event.consume();
        return;
      }
      try {
        onClose.accept(active);
      } finally {
        active.retireAfterTransition();
      }
    });
  }

  private static void fail(final Path saveDir, final Throwable t, final boolean quiet) {
    final StringWriter text = new StringWriter();
    t.printStackTrace(new PrintWriter(text));
    System.err.println(text);
    try {
      Files.createDirectories(saveDir);
      Files.writeString(saveDir.resolve("pose-studio-error.txt"), text.toString());
    } catch(final Exception ignored) {
      // the dialog below still tells the user
    }
    if(quiet) {
      System.exit(1);
    }
    final Alert alert = new Alert(Alert.AlertType.ERROR, "LOD Character Studio could not start:\n" + t + "\n\nDetails were written to pose-studio-error.txt next to the poses.", ButtonType.CLOSE);
    alert.showAndWait();
    Platform.exit();
  }

  static void switchContext(
    final Stage stage,
    final Scene scene,
    final Path saveDir,
    final StudioLayoutPrefs prefs,
    final Path rigDir,
    final Path weaponDir,
    final Path animFile,
    final String character,
    final boolean headless
  ) throws Exception {
    switchContext(stage, scene, saveDir, prefs, rigDir, weaponDir, animFile, character, headless, null, "", BattleTimelineResolver.CorrectionState.NONE);
  }

  static void switchContext(
    final Stage stage,
    final Scene scene,
    final Path saveDir,
    final StudioLayoutPrefs prefs,
    final Path rigDir,
    final Path weaponDir,
    final Path animFile,
    final String character,
    final boolean headless,
    final Path correctionFile,
    final String displayName,
    final BattleTimelineResolver.CorrectionState correctionState
  ) throws Exception {
    final StudioRig newRig = new StudioRig(rigDir, character);
    final StudioWeapon newWeapon = weaponDir == null ? null : new StudioWeapon(weaponDir, rigDir, headless);
    final StudioClip newClip = animFile == null ? null : PoseStudioView.readClip(newRig, newWeapon, animFile);
    mountContext(stage, scene, saveDir, prefs, newRig, newWeapon, headless, newView -> {
      if(newClip != null) {
        newView.installClipFile(animFile, newClip);
      }
      if(correctionFile != null && newClip != null) {
        newView.applyInstalledCorrection(correctionFile, displayName, correctionState);
      }
    });
  }

  private static void mountContext(final Stage stage, final Scene scene, final Path saveDir, final StudioLayoutPrefs prefs,
                                   final StudioRig newRig, final StudioWeapon newWeapon, final boolean headless,
                                   final java.util.function.Consumer<PoseStudioView> install) {
    final PoseStudioView previous = current != null && current.root() == scene.getRoot() ? current : null;
    final StudioLayoutPrefs layout = previous == null ? prefs : previous.captureLayoutPrefs();
    final PoseStudioView newView = new PoseStudioView(newRig, StudioRig.textureFile(newRig.rigDir), saveDir, headless, newWeapon, null);
    try {
      install.accept(newView);
      configureContextSwitcher(stage, scene, newView, saveDir, prefs, headless);
      scene.setRoot(newView.root());
    } catch(final RuntimeException | Error failure) {
      newView.dispose();
      throw failure;
    }
    current = newView;
    stage.titleProperty().unbind();
    stage.titleProperty().bind(newView.documentTitleProperty());
    if(previous != null) {
      final boolean wasLive = previous.hasLiveConnection();
      previous.retireAfterTransition();
      if(wasLive) {
        newView.reconnectLiveContext(previous);
      }
    }
    if(explorer != null) {
      explorer.refreshLive();
      explorer.refreshDetails();
    }
    applyMountedView(newView, layout, newWeapon);
  }

  private static void applyMountedView(final PoseStudioView view, final StudioLayoutPrefs prefs, final StudioWeapon weapon) {
    Platform.runLater(() -> {
      if(current == view && !view.isDisposed()) {
        view.applyLayoutPrefs(prefs);
        if(weapon != null && weapon.imported) {
          view.attachImportedWeapon();
        }
      }
    });
  }
}
