package legend.game.posestudio;

import javafx.application.Application;

/**
 * Entry point of the HD Pose Studio. Kept apart from {@link PoseStudioApp} so it can start from a plain classpath (the JavaFX launcher
 * refuses a main class that extends Application when the JavaFX modules are not on the module path).
 * <p>
 * System properties: posestudio.rig (folder with bind.json, native-weights.bin, mesh.trls, basecolor.png), posestudio.character, posestudio.saveDir.
 */
public final class PoseStudioMain {
  private PoseStudioMain() { }

  public static void main(final String[] args) {
    Application.launch(PoseStudioApp.class, args);
  }
}
