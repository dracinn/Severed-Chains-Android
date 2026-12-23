package legend.game.submap.fieldparty;

import javafx.application.Application;
import javafx.application.Platform;
import legend.game.debugger.Debugger;
import legend.game.debugger.PoseEditor;
import org.apache.logging.log4j.LogManager;

/** Opens the HD Pose Editor panel once per run when -Dfieldparty.poseEditor=true, using the engine's existing JavaFX debugger toolkit. */
public final class PoseEditorLauncher {
  private static boolean opened;

  private PoseEditorLauncher() { }

  public static synchronized void openOnce() {
    if(opened || !Boolean.getBoolean("fieldparty.poseEditor")) {
      return;
    }
    opened = true;
    final Thread thread = new Thread(() -> {
      try {
        boolean launchedHere = false;
        if(!Debugger.isRunning()) {
          launchedHere = true;
          Platform.setImplicitExit(false);
          new Thread(() -> Application.launch(Debugger.class), "Pose editor toolkit").start();
          for(int i = 0; i < 200 && !Debugger.isRunning(); i++) {
            Thread.sleep(50);
          }
        }
        if(launchedHere && Debugger.getStage() != null) {
          Platform.runLater(() -> Debugger.getStage().hide()); // the toolkit comes from the debugger application; do not leave its window up
        }
        PoseEditor.show();
      } catch(final Exception e) {
        LogManager.getLogger(PoseEditorLauncher.class).warn("HD Pose Editor failed to open", e);
      }
    }, "Pose editor launcher");
    thread.setDaemon(true);
    thread.start();
  }
}
