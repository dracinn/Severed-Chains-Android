package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What Studio shows when it has been unzipped but the Starter Assets have not been extracted into it yet. Only the default rig is
 * excused: a rig chosen with -Dposestudio.rig and every self-test still fail loudly.
 */
final class StudioFirstRun {
  private StudioFirstRun() { }

  /** The rig the packaged Studio opens first, inside its library folder. */
  static final String DEFAULT_RIG = "AI_Models/Kongol/Field/Derivatives/runtime-rig-v3";

  static boolean needsStarterAssets(final Path rigDir, final String rigProperty, final String libraryProperty, final String selftest) {
    if(selftest != null || Files.isDirectory(rigDir)) {
      return false;
    }
    // The packaged launcher always passes the rig, so "default" also means the library's own path.
    return rigProperty == null
      || libraryProperty != null && rigDir.equals(Path.of(libraryProperty).resolve(DEFAULT_RIG).toAbsolutePath().normalize());
  }

  static void show(final Stage stage, final Path studioFolder, final Path rigDir, final Runnable open) {
    stage.setTitle("LOD Character Studio - setup");
    stage.setScene(new Scene(pane(studioFolder, rigDir, open, stage::close), 640, 320));
    stage.show();
  }

  static Parent pane(final Path studioFolder, final Path rigDir, final Runnable open, final Runnable close) {
    final Label heading = new Label("One more step: add the Starter Assets");
    heading.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");
    final Label steps = new Label("Extract the Studio Starter Assets ZIP into the folder below (the one that contains \"LOD Character Studio.exe\"), "
      + "so that the \"library\" folder sits beside it. Then choose Check again.");
    steps.setWrapText(true);
    final TextField folder = new TextField(studioFolder.toString());
    folder.setEditable(false);
    final Label status = new Label();
    status.setId("first-run-status");
    status.setWrapText(true);
    final Button check = new Button("Check again");
    check.setId("first-run-check");
    check.setDefaultButton(true);
    check.setOnAction(e -> {
      if(Files.isDirectory(rigDir)) {
        open.run();
      } else {
        status.setText("Still not found: " + rigDir);
      }
    });
    final Button quit = new Button("Close");
    quit.setOnAction(e -> close.run());
    final VBox box = new VBox(12, heading, steps, folder, new HBox(8, check, quit), status);
    box.setPadding(new Insets(20));
    return box;
  }
}
