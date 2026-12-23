package legend.game.debugger;

import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import legend.game.submap.fieldparty.PoseCorrections;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * HD Pose Editor (first milestone, Lavitz lowered spear carry). Sliders write the live corrections JSON atomically; the running game
 * re-reads it a few times a second, so the HD character updates without a rebuild or restart. "Working" file = what the game reads;
 * "Saved" file = the explicitly saved settings (Load restores them, and the launcher copies them back in on the next run).
 */
public final class PoseEditor {
  private static final Logger LOGGER = LogManager.getLogger(PoseEditor.class);
  // Subject of the editor (default: Lavitz's lowered spear carry). Other subjects are chosen by the launcher: -Dfieldparty.poseEditorSpec/Sha/Pose/Title, and
  // -Dfieldparty.poseEditorWeapon=false hides the spear controls for subjects without a slidable weapon. Corrections are keyed to spec + native sha + native animation indices.
  private static final String SPEC = System.getProperty("fieldparty.poseEditorSpec", "lavitz112");
  private static final String NATIVE_SHA = System.getProperty("fieldparty.poseEditorSha", "e983bf43b39de15de116320f66bf5a2f29e2195435c49ae722027b45352c5c0e");
  private static final String POSE = System.getProperty("fieldparty.poseEditorPose", "lowered-carry");
  private static final String TITLE = System.getProperty("fieldparty.poseEditorTitle", "Character: Lavitz (lavitz112)      Pose: Lowered spear carry");
  private static final boolean WEAPON = !"false".equals(System.getProperty("fieldparty.poseEditorWeapon", "true"));

  private static PoseEditor instance;
  private final Stage stage = new Stage();
  private final List<Control> controls = new ArrayList<>();
  private final TextField animations = new TextField();
  private final CheckBox enabled = new CheckBox("Corrections enabled");
  private final CheckBox slide = new CheckBox("Slide spear to grip position");
  private final CheckBox lockAfter = new CheckBox("Lock spear to hand after the reference animation (keeps the corrections on for later animations)");
  private final Label live = new Label("Native animation (live): -");
  private final Label status = new Label("");
  private final PauseTransition writeDelay = new PauseTransition(Duration.millis(60));
  private final Path working;
  private final Path saved;
  private boolean suppress;

  private record Control(String key, Slider slider, Spinner<Double> spinner, double neutral) { }

  public static void show() {
    Platform.runLater(() -> {
      if(instance == null) {
        instance = new PoseEditor();
      }
      instance.stage.show();
      instance.stage.toFront();
    });
  }

  private PoseEditor() {
    final Path p = PoseCorrections.path();
    this.working = p != null ? p : Path.of("pose-corrections.working.json");
    final String savedProperty = System.getProperty("fieldparty.poseCorrectionsSaved");
    this.saved = savedProperty != null ? Path.of(savedProperty) : this.working.resolveSibling(this.working.getFileName().toString().replace(".working.", ".saved."));

    final VBox root = new VBox(8);
    root.setPadding(new Insets(10));
    final Label title = new Label("Severed Chains - HD Pose Editor");
    title.setStyle("-fx-font-weight: bold; -fx-font-size: 15px;");
    root.getChildren().addAll(title, new Label(TITLE), this.live);

    final HBox animRow = new HBox(6, new Label("Native animations:"), this.animations);
    final Button useCurrent = new Button("Use current");
    useCurrent.setOnAction(e -> this.useCurrentAnimation());
    animRow.getChildren().add(useCurrent);
    this.animations.setPrefColumnCount(10);
    this.animations.setOnAction(e -> this.scheduleWrite());
    this.animations.focusedProperty().addListener((o, a, b) -> { if(!b) { this.scheduleWrite(); } });
    this.enabled.setSelected(true);
    this.enabled.setOnAction(e -> this.scheduleWrite());
    root.getChildren().addAll(animRow, this.enabled);

    final GridPane grid = new GridPane();
    grid.setHgap(8);
    grid.setVgap(3);
    int row = 0;
    row = this.armSection(grid, row, "Right arm", "right");
    row = this.armSection(grid, row, "Left arm", "left");
    this.slide.setOnAction(e -> this.scheduleWrite());
    this.lockAfter.setOnAction(e -> this.scheduleWrite());
    if(WEAPON) {
      row = this.header(grid, row, "Weapon attachment");
      grid.add(this.slide, 0, row++, 3, 1);
      grid.add(this.lockAfter, 0, row++, 3, 1);
    }
    // the weapon controls always exist (the snapshot reads them); they are only shown for subjects with a slidable weapon
    final GridPane hidden = new GridPane();
    row = this.addRow(WEAPON ? grid : hidden, row, "Grip position (fraction from butt)", "weapon.gripFraction", 0, 1, 0.2, 0.01);
    row = this.addRow(WEAPON ? grid : hidden, row, "Pitch", "weapon.pitch", -180, 180, 0, 1);
    row = this.addRow(WEAPON ? grid : hidden, row, "Yaw", "weapon.yaw", -180, 180, 0, 1);
    row = this.addRow(WEAPON ? grid : hidden, row, "Roll", "weapon.roll", -180, 180, 0, 1);
    root.getChildren().add(grid);

    final Button reset = new Button("Reset all");
    reset.setOnAction(e -> { this.setAll(this.baseline()); this.say("Reset to baseline (checkpoint pose)"); });
    final Button save = new Button("Save");
    save.setOnAction(e -> this.save(false));
    final Button load = new Button("Load saved");
    load.setOnAction(e -> this.loadSaved());
    final Button export = new Button("Export settings");
    export.setOnAction(e -> this.save(true));
    root.getChildren().addAll(new HBox(6, reset, save, load, export), this.status);

    this.writeDelay.setOnFinished(e -> this.write());
    this.stage.setTitle("HD Pose Editor");
    this.stage.setScene(new Scene(root));
    this.stage.setAlwaysOnTop(true);

    new AnimationTimer() {
      @Override
      public void handle(final long now) {
        PoseEditor.this.live.setText("Native animation (live): " + PoseCorrections.liveAnimation + "   spec: " + PoseCorrections.liveSpec + (WEAPON ? "   " + (PoseCorrections.liveLowered ? "lowered carry" : "upright carry") : ""));
      }
    }.start();

    // Start from the saved settings when they exist, otherwise the baseline, and publish immediately.
    final PoseCorrections.Snapshot start = this.readSavedOrBaseline();
    this.setAll(start);
  }

  // ---- UI building

  private int header(final GridPane grid, final int row, final String text) {
    final Label l = new Label(text);
    l.setStyle("-fx-font-weight: bold; -fx-padding: 8 0 0 0;");
    grid.add(l, 0, row, 3, 1);
    return row + 1;
  }

  private int armSection(final GridPane grid, int row, final String title, final String side) {
    row = this.header(grid, row, title);
    row = this.addRow(grid, row, "Shoulder abduction", side + ".abduction", -180, 180, 0, 1);
    row = this.addRow(grid, row, "Shoulder flexion", side + ".flexion", -180, 180, 0, 1);
    row = this.addRow(grid, row, "Shoulder rotation", side + ".rotation", -180, 180, 0, 1);
    row = this.addRow(grid, row, "Elbow flexion", side + ".elbowFlexion", -180, 180, 0, 1);
    row = this.addRow(grid, row, "Wrist rotation", side + ".wristRotation", -180, 180, 0, 1);
    row = this.addRow(grid, row, "Wrist flexion", side + ".wristFlexion", -180, 180, 0, 1);
    return row;
  }

  private int addRow(final GridPane grid, final int row, final String label, final String key, final double min, final double max, final double neutral, final double step) {
    final Slider slider = new Slider(min, max, neutral);
    slider.setPrefWidth(300);
    final Spinner<Double> spinner = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(min, max, neutral, step));
    spinner.setEditable(true);
    spinner.setPrefWidth(90);
    final Control c = new Control(key, slider, spinner, neutral);
    final boolean[] sync = { false };
    slider.valueProperty().addListener((o, a, b) -> {
      if(sync[0]) { return; }
      sync[0] = true;
      spinner.getValueFactory().setValue(Math.round(b.doubleValue() * 100.0) / 100.0);
      sync[0] = false;
      if(!this.suppress) { this.scheduleWrite(); }
    });
    spinner.valueProperty().addListener((o, a, b) -> {
      if(sync[0] || b == null) { return; }
      sync[0] = true;
      slider.setValue(b);
      sync[0] = false;
      if(!this.suppress) { this.scheduleWrite(); }
    });
    grid.add(new Label(label), 0, row);
    grid.add(slider, 1, row);
    grid.add(spinner, 2, row);
    this.controls.add(c);
    return row + 1;
  }

  // ---- model <-> controls

  private double value(final String key) {
    for(final Control c : this.controls) {
      if(c.key.equals(key)) {
        return c.slider.getValue();
      }
    }
    throw new IllegalArgumentException(key);
  }

  private PoseCorrections.Arm arm(final String side) {
    return new PoseCorrections.Arm((float)this.value(side + ".abduction"), (float)this.value(side + ".flexion"), (float)this.value(side + ".rotation"), (float)this.value(side + ".elbowFlexion"), (float)this.value(side + ".wristRotation"), (float)this.value(side + ".wristFlexion"));
  }

  private int[] parseAnimations() {
    final List<Integer> list = new ArrayList<>();
    for(final String part : this.animations.getText().split("[ ,;]+")) {
      if(!part.isBlank()) {
        try {
          list.add(Integer.parseInt(part.trim()));
        } catch(final NumberFormatException ignored) { }
      }
    }
    return list.stream().mapToInt(Integer::intValue).toArray();
  }

  private PoseCorrections.Snapshot snapshot() {
    return new PoseCorrections.Snapshot(this.enabled.isSelected(), SPEC, NATIVE_SHA, this.parseAnimations(), POSE, this.arm("left"), this.arm("right"),
      new PoseCorrections.Weapon(this.slide.isSelected(), (float)this.value("weapon.gripFraction"), (float)this.value("weapon.pitch"), (float)this.value("weapon.yaw"), (float)this.value("weapon.roll"), this.lockAfter.isSelected()));
  }

  private PoseCorrections.Snapshot baseline() {
    return new PoseCorrections.Snapshot(true, SPEC, NATIVE_SHA, this.parseAnimations(), POSE, PoseCorrections.Arm.ZERO, PoseCorrections.Arm.ZERO, PoseCorrections.Weapon.NONE);
  }

  private void setAll(final PoseCorrections.Snapshot s) {
    this.suppress = true;
    try {
      this.enabled.setSelected(s.enabled());
      final StringBuilder sb = new StringBuilder();
      for(final int a : s.animations()) { sb.append(sb.isEmpty() ? "" : ",").append(a); }
      this.animations.setText(sb.toString());
      this.slide.setSelected(s.weapon().slide());
      this.lockAfter.setSelected(s.weapon().lockAfter());
      final Consumer<String[]> set = kv -> { for(final Control c : this.controls) { if(c.key.equals(kv[0])) { c.slider.setValue(Double.parseDouble(kv[1])); } } };
      for(int side = 0; side < 2; side++) {
        final PoseCorrections.Arm a = side == 0 ? s.left() : s.right();
        final String p = side == 0 ? "left." : "right.";
        set.accept(new String[] { p + "abduction", Float.toString(a.abduction()) });
        set.accept(new String[] { p + "flexion", Float.toString(a.flexion()) });
        set.accept(new String[] { p + "rotation", Float.toString(a.rotation()) });
        set.accept(new String[] { p + "elbowFlexion", Float.toString(a.elbowFlexion()) });
        set.accept(new String[] { p + "wristRotation", Float.toString(a.wristRotation()) });
        set.accept(new String[] { p + "wristFlexion", Float.toString(a.wristFlexion()) });
      }
      set.accept(new String[] { "weapon.gripFraction", Float.toString(s.weapon().gripFraction()) });
      set.accept(new String[] { "weapon.pitch", Float.toString(s.weapon().pitch()) });
      set.accept(new String[] { "weapon.yaw", Float.toString(s.weapon().yaw()) });
      set.accept(new String[] { "weapon.roll", Float.toString(s.weapon().roll()) });
    } finally {
      this.suppress = false;
    }
    this.write();
  }

  private PoseCorrections.Snapshot readSavedOrBaseline() {
    try {
      if(Files.exists(this.saved)) {
        final PoseCorrections.Snapshot s = PoseCorrections.parse(Files.readString(this.saved));
        if(s.spec().equals(SPEC) && s.nativeSha().equals(NATIVE_SHA)) {
          this.say("Loaded saved settings");
          return s;
        }
      }
    } catch(final Exception e) {
      LOGGER.warn("Saved pose settings unusable, using baseline", e);
    }
    return this.baseline();
  }

  // ---- actions

  private void scheduleWrite() {
    this.writeDelay.playFromStart();
  }

  private void write() {
    try {
      PoseCorrections.write(this.working, this.snapshot());
    } catch(final Exception e) {
      LOGGER.warn("Could not write the live pose file", e);
      this.say("Write failed: " + e.getMessage());
    }
  }

  private void useCurrentAnimation() {
    final int a = PoseCorrections.liveAnimation;
    if(a < 0) { return; }
    for(final int existing : this.parseAnimations()) {
      if(existing == a) { this.say("Animation " + a + " already listed"); return; }
    }
    final String text = this.animations.getText().trim();
    this.animations.setText(text.isEmpty() ? Integer.toString(a) : text + "," + a);
    this.scheduleWrite();
    this.say("Added native animation " + a);
  }

  private void save(final boolean export) {
    try {
      this.write();
      Files.createDirectories(this.saved.toAbsolutePath().getParent());
      Files.copy(this.working, this.saved, StandardCopyOption.REPLACE_EXISTING);
      if(export) {
        final Path dir = this.saved.resolveSibling("exports");
        Files.createDirectories(dir);
        final Path out = dir.resolve(SPEC + "." + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".pose.json");
        Files.copy(this.working, out, StandardCopyOption.REPLACE_EXISTING);
        this.say("Saved and exported to " + out);
      } else {
        this.say("Saved to " + this.saved);
      }
    } catch(final Exception e) {
      this.say("Save failed: " + e.getMessage());
    }
  }

  private void loadSaved() {
    try {
      this.setAll(PoseCorrections.parse(Files.readString(this.saved)));
      this.say("Loaded " + this.saved.getFileName());
    } catch(final Exception e) {
      this.say("Load failed: " + e.getMessage());
    }
  }

  private void say(final String text) {
    this.status.setText(text);
  }
}
