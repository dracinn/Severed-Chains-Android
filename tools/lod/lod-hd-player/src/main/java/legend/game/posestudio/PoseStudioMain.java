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
    if(args.length > 0 && "--analyze-npc".equals(args[0])) {
      try {
        StudioNpcAnalysisCommand.run(args);
      } catch(final java.io.IOException | IllegalArgumentException | com.google.gson.JsonParseException e) {
        System.err.println(e.getMessage());
        System.exit(2);
      }
      return;
    }
    Application.launch(PoseStudioApp.class, args);
  }
}
