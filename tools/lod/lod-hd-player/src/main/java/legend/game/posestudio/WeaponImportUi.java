package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Phase 12A: the user interface of the custom weapon importer. The logic lives in {@link StudioWeaponImporter}; this class only builds the import dialog, the "open a saved import" chooser and the
 * placement panel in the Weapon tab. It follows the three experience modes (visibility only): Beginner chooses the file, previews, sizes and turns the weapon, picks a hand and saves; Intermediate adds
 * precise grip, shaft axis, position and orientation; Advanced adds identity, statistics, conventions and diagnostics. An imported weapon is always labelled Studio-only.
 */
final class WeaponImportUi {
  static final float SUGGEST_LENGTH_M = 1.1f;

  private final PoseStudioView view;
  private final StudioWeapon weapon;
  StudioWeaponImporter.Imported imported;
  private StudioWeaponImporter.Loaded loaded;
  StudioWeaponImporter.Placement placement;
  boolean dirty;
  private boolean suppress;

  private final Label state = new Label();
  final Spinner<Double> scaleSpin = spinner(0.01, 100, 1, 0.05);
  final Spinner<Double> gripSpin = spinner(0, 1, 0.47, 0.01);
  final ComboBox<StudioWeaponImporter.Axis> axisBox = new ComboBox<>();
  final ComboBox<String> handBox = new ComboBox<>();
  final Spinner<Double>[] eulerSpin = newSpinners(-360, 360, 1);
  final Spinner<Double>[] offsetSpin = newSpinners(-1000, 1000, 0.5);
  private final TextArea identity = new TextArea();

  WeaponImportUi(final PoseStudioView view, final StudioWeapon weapon) {
    this.view = view;
    this.weapon = weapon;
    if(weapon != null && weapon.imported && weapon.dir != null && weapon.dir.getParent() != null) {
      try {
        this.imported = StudioWeaponImporter.open(weapon.dir.getParent());
        this.placement = this.imported.placement;
      } catch(final Exception ignored) {
        // fallback to lazy load on first edit
      }
    }
  }

  // ------------------------------------------------------------------ locations

  /** {@code -Dposestudio.importRoot=<folder>} (tests, or a custom location); default {@code <workspace>/pose-studio/outputs/imported-weapons}. */
  static Path importRoot(final Path saveDirHint) {
    final String o = System.getProperty("posestudio.importRoot");
    if(o != null && !o.isBlank()) {
      return Path.of(o);
    }
    return StudioWeaponImporter.defaultRoot(BattleAssetCatalog.findWorkspaceRoot(saveDirHint));
  }

  // ------------------------------------------------------------------ import dialog

  private record CharacterChoice(String label, Path rigDir, String id) {
    @Override
    public String toString() {
      return this.label;
    }
  }

  private static List<CharacterChoice> characterChoices(final PoseStudioView view) {
    final List<CharacterChoice> out = new ArrayList<>();
    final StudioRig rig = view.rig();
    out.add(new CharacterChoice("Current character (" + rig.character + ")", rig.rigDir, rig.character));
    for(final BattleAssetCatalog.BattleCharacter bc : BattleAssetCatalog.discoverCharacters(BattleAssetCatalog.findWorkspaceRoot(view.saveDirForImport()))) {
      if(!bc.rigDir().toAbsolutePath().normalize().equals(rig.rigDir.toAbsolutePath().normalize())) {
        out.add(new CharacterChoice(bc.name() + " (battle)", bc.rigDir(), bc.id()));
      }
    }
    return out;
  }

  /** File &gt; Import Custom Weapon: choose a GLB, validate it, preview it with a character. Nothing is written until Import. */
  static void showImportDialog(final PoseStudioView view) {
    final ExperienceMode mode = view.experienceMode();
    final Dialog<Void> dlg = new Dialog<>();
    dlg.setTitle("Import Custom Weapon");
    dlg.setHeaderText("Preview a textured .glb. Install it separately from the Weapon tab.");
    dlg.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

    final TextField file = new TextField();
    file.setPromptText("custom-sword.glb");
    file.setPrefColumnCount(34);
    final Button browse = new Button("Browse...");
    final ComboBox<CharacterChoice> character = new ComboBox<>();
    character.getItems().setAll(characterChoices(view));
    character.getSelectionModel().selectFirst();
    final ComboBox<String> hand = new ComboBox<>();
    hand.getItems().setAll("Right hand", "Left hand");
    hand.getSelectionModel().selectFirst();
    final Spinner<Double> scale = spinner(0.01, 100, 1, 0.05);
    final Button validate = new Button("Validate asset");
    final Button doImport = new Button("Import into Studio");
    doImport.setDisable(true);
    doImport.setStyle("-fx-base: #4a8a72;");
    final TextArea report = new TextArea("Choose a .glb file and press Validate asset.");
    report.setEditable(false);
    report.setWrapText(true);
    report.setPrefRowCount(mode == ExperienceMode.ADVANCED ? 12 : 7);
    report.setPrefColumnCount(52);

    final StudioWeaponImporter.Loaded[] last = new StudioWeaponImporter.Loaded[1];
    browse.setOnAction(e -> {
      final FileChooser fc = new FileChooser();
      fc.setTitle("Choose a textured weapon (.glb)");
      fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Binary glTF (*.glb)", "*.glb"));
      final Path home = Path.of(System.getProperty("user.home", "."), "Downloads");
      if(Files.isDirectory(home)) {
        fc.setInitialDirectory(home.toFile());
      }
      final File chosen = fc.showOpenDialog(dlg.getDialogPane().getScene().getWindow());
      if(chosen != null) {
        file.setText(chosen.getAbsolutePath());
        last[0] = null;
        doImport.setDisable(true);
      }
    });
    file.textProperty().addListener((o, a, b) -> {
      last[0] = null;
      doImport.setDisable(true);
    });
    validate.setOnAction(e -> {
      final String text = file.getText() == null ? "" : file.getText().trim().replaceAll("^\"|\"$", "");
      if(text.isEmpty()) {
        report.setText("Choose a .glb file first.");
        return;
      }
      report.setText("Validating...");
      final StudioWeaponImporter.Loaded l;
      try {
        l = StudioWeaponImporter.load(Path.of(text));
      } catch(final RuntimeException ex) {
        report.setText("ERROR: " + ex.getMessage());
        return;
      }
      last[0] = l;
      final StringBuilder b = new StringBuilder(l.diagnostics());
      if(mode == ExperienceMode.ADVANCED && l.mesh != null) {
        final float[] ext = l.mesh.stats.extent();
        b.append(String.format(Locale.ROOT, "Source SHA-256: %s%nBounds (m): [%.4f %.4f %.4f] to [%.4f %.4f %.4f], extents %.4f x %.4f x %.4f%nNormals in source: %s%nSuggested shaft axis: %s, grip %.2f from the butt%n"
            + "Conventions: glTF/Studio source frame (+Y up, metres); baked v' = R*s*(v-g)+t; saved as mesh.trls (native frame, %d units per metre).%nOutput folder: %s%n",
          l.sha256, l.mesh.stats.min()[0], l.mesh.stats.min()[1], l.mesh.stats.min()[2], l.mesh.stats.max()[0], l.mesh.stats.max()[1], l.mesh.stats.max()[2], ext[0], ext[1], ext[2],
          l.mesh.stats.hasNormals() ? "yes" : "no (computed)", StudioWeaponImporter.suggestShaftAxis(l.mesh), StudioWeaponImporter.suggestGripFraction(l.mesh), (int)StudioWeaponImporter.UNITS_PER_METRE, importRoot(view.saveDirForImport())));
      }
      if(l.ok()) {
        scale.getValueFactory().setValue((double)1f);
        b.append("\nSize, shaft and grip suggestions are heuristic starting points. Check the handle in the hand before saving. Suggested size scale ")
          .append(String.format(Locale.ROOT, "%.2f", StudioWeaponImporter.suggestScale(l.mesh, SUGGEST_LENGTH_M))).append(" gives a longest side of ")
          .append(SUGGEST_LENGTH_M).append(" m. Scale starts at 1.00.");
      }
      report.setText(b.toString());
      doImport.setDisable(!l.ok());
    });
    doImport.setOnAction(e -> {
      final StudioWeaponImporter.Loaded l = last[0];
      final CharacterChoice cc = character.getValue();
      if(l == null || !l.ok() || cc == null) {
        report.setText("Validate the file first.");
        return;
      }
      try {
        final StudioRig rig = cc.rigDir().toAbsolutePath().normalize().equals(view.rig().rigDir.toAbsolutePath().normalize()) ? view.rig() : new StudioRig(cc.rigDir(), cc.id());
        final String h = hand.getValue() != null && hand.getValue().startsWith("Left") ? "LeftHand" : "RightHand";
        StudioWeaponImporter.Placement p = StudioWeaponImporter.defaultPlacement(l.mesh, rig, rig.imported ? rig.importedNativeCharacter : cc.id(), h);
        if(ReplaySupport.weaponCharacter(rig) != null && ReplaySupport.weaponCharacter(rig).isBow()) p = p.withGrip(0.5f);
        p = p.withScale(scale.getValue().floatValue());
        final StudioWeaponImporter.Imported imp = StudioWeaponImporter.createNew(importRoot(view.saveDirForImport()), l, p);
        dlg.close();
        view.importSwitch(cc.rigDir(), imp.weaponDir, cc.id());
      } catch(final Exception ex) {
        report.setText("Import failed: " + ex.getMessage());
      }
    });

    final GridPane g = new GridPane();
    g.setHgap(8);
    g.setVgap(8);
    g.setPadding(new Insets(10));
    int row = 0;
    g.add(new Label("File"), 0, row);
    g.add(file, 1, row);
    g.add(browse, 2, row++);
    g.add(new Label("Character"), 0, row);
    g.add(character, 1, row++);
    g.add(new Label("Grip point"), 0, row);
    g.add(hand, 1, row++);
    g.add(new Label("Scale (x)"), 0, row);
    g.add(scale, 1, row++);
    final Label status = new Label("Use a static model with one embedded texture. For a bow, choose the holding hand and centre the grip.");
    status.setWrapText(true);
    status.setStyle("-fx-text-fill: #7a4b00;");
    final FlowPane buttons = new FlowPane(8, 8, validate, doImport);
    final VBox box = new VBox(8, g, buttons, report, status);
    VBox.setVgrow(report, Priority.ALWAYS);
    box.setPadding(new Insets(4));
    dlg.getDialogPane().setContent(box);
    dlg.getDialogPane().setMinWidth(620);
    dlg.initOwner(view.root().getScene() != null ? view.root().getScene().getWindow() : null);
    view.showImportDialog(dlg, () -> { });
  }

  /** File &gt; Open Imported Weapon: reopens a saved import (verifies it first). */
  static void showOpenDialog(final PoseStudioView view) {
    final Path root = importRoot(view.saveDirForImport());
    final List<Path> dirs = StudioWeaponImporter.listImports(root);
    if(dirs.isEmpty()) {
      view.importSay("No saved imported weapons yet (looked in " + root + ").");
      return;
    }
    final javafx.scene.control.ChoiceDialog<Path> dlg = new javafx.scene.control.ChoiceDialog<>(dirs.get(dirs.size() - 1), dirs);
    dlg.setTitle("Open Imported Weapon");
    dlg.setHeaderText("Saved weapons. Open one to adjust or install it.");
    dlg.setContentText("Weapon:");
    dlg.showAndWait().ifPresent(dir -> openImport(view, dir));
  }

  static void openImport(final PoseStudioView view, final Path dir) {
    try {
      final StudioWeaponImporter.Imported imp = StudioWeaponImporter.open(dir);
      final String ch = imp.placement.character();
      Path rigDir = view.rig().rigDir;
      String id = view.rig().character;
      for(final BattleAssetCatalog.BattleCharacter bc : BattleAssetCatalog.discoverCharacters(BattleAssetCatalog.findWorkspaceRoot(view.saveDirForImport()))) {
        if(bc.id().equalsIgnoreCase(ch)) {
          rigDir = bc.rigDir();
          id = bc.id();
        }
      }
      view.importSwitch(rigDir, imp.weaponDir, id);
    } catch(final Exception ex) {
      view.importSay("Cannot open the imported weapon: " + ex.getMessage());
    }
  }

  // ------------------------------------------------------------------ placement panel (Weapon tab)

  /** The Weapon tab section of a loaded imported weapon. */

  Node build() {
    final Label title = new Label("Imported weapon: " + this.weapon.name);
    title.setStyle("-fx-font-weight: bold;");
    final Label banner = new Label("Save placement, then use in HD Battle. For bows, centre the grip and orient the string toward negative X.");
    banner.setWrapText(true);
    banner.setStyle("-fx-text-fill: #7a4b00;");
    final Label gripHint = new Label("Grip suggestions estimate shape. Use Swap ends and the hold presets, or switch to Intermediate to set Shaft direction and Grip fraction.");
    gripHint.setWrapText(true);
    this.state.setWrapText(true);
    this.refreshState();

    this.handBox.getItems().setAll("RightHand", "LeftHand");
    this.handBox.setValue(this.weapon.handJoint);
    this.handBox.valueProperty().addListener((o, oldHand, newHand) -> {
      if(!this.suppress && newHand != null && this.ensure()) {
        final String h = newHand;
        final String other = "LeftHand".equals(h) ? "RightHand" : "LeftHand";
        this.apply(this.placement.withHand(h, StudioWeaponImporter.palmPoint(this.view.rig(), h), StudioWeaponImporter.palmPoint(this.view.rig(), other)).withCharacter(this.view.rig().character), true);
      }
    });
    final Button snap = new Button("Put in hand");
    snap.setOnAction(e -> this.view.snapWeaponToHand(this.weapon.handJoint, this.weapon.handPoint));
    snap.setTooltip(PoseStudioView.tip("Moves the weapon into the chosen hand at the current pose."));

    this.scaleSpin.getValueFactory().setValue(1.0);
    this.scaleSpin.valueProperty().addListener((o, a, b) -> {
      if(!this.suppress && b != null && this.ensure()) {
        this.apply(this.placement.withScale(b.floatValue()), false);
      }
    });
    final Button suggest = new Button("Suggest size");
    suggest.setTooltip(PoseStudioView.tip("Sets the size so the longest side is " + SUGGEST_LENGTH_M + " m. You can change it afterwards."));
    suggest.setOnAction(e -> {
      if(this.ensure()) {
        this.apply(this.placement.withScale(StudioWeaponImporter.suggestScale(this.loaded.mesh, SUGGEST_LENGTH_M)), true);
      }
    });
    final Button turnX = turn("Turn X 90", 0);
    final Button turnY = turn("Turn Y 90", 1);
    final Button turnZ = turn("Turn Z 90", 2);
    final Button flip = new Button("Swap ends");
    flip.setTooltip(PoseStudioView.tip("Reverses which end of the weapon is the head (changes the shaft direction)."));
    flip.setOnAction(e -> {
      if(this.ensure()) {
        this.apply(swapEnds(this.placement), true);
      }
    });
    final Button resetOrient = new Button("Reset orientation");
    resetOrient.setOnAction(e -> {
      if(this.ensure()) {
        this.apply(this.placement.withEuler(new float[3]), true);
      }
    });
    final Button holdEnd = new Button("Hold near handle end");
    holdEnd.setTooltip(PoseStudioView.tip("Puts the hand near the butt end (sword, axe, hammer). Use Swap ends if the handle is at the other end."));
    holdEnd.setOnAction(e -> {
      if(this.ensure()) {
        this.apply(this.placement.withGrip(0.12f), true);
      }
    });
    final Button holdMiddle = new Button("Hold in the middle");
    holdMiddle.setTooltip(PoseStudioView.tip("Puts the hand at the middle of the shaft (spear, staff)."));
    holdMiddle.setOnAction(e -> {
      if(this.ensure()) {
        this.apply(this.placement.withGrip(0.47f), true);
      }
    });
    final Button save = new Button("Save imported weapon");
    save.setStyle("-fx-base: #4a8a72;");
    save.setOnAction(e -> this.save());
    final Button importAnother = new Button("Import Custom Weapon...");
    importAnother.setOnAction(e -> showImportDialog(this.view));

    // Intermediate
    this.gripSpin.valueProperty().addListener((o, a, b) -> {
      if(!this.suppress && b != null && this.ensure()) {
        this.apply(this.placement.withGrip(b.floatValue()), false);
      }
    });
    this.axisBox.getItems().setAll(StudioWeaponImporter.Axis.values());
    this.axisBox.valueProperty().addListener((o, oldAxis, newAxis) -> {
      if(!this.suppress && newAxis != null && this.ensure()) {
        this.apply(this.placement.withAxis(newAxis), true);
      }
    });
    for(int i = 0; i < 3; i++) {
      final int axis = i;
      this.eulerSpin[i].valueProperty().addListener((o, a, b) -> {
        if(!this.suppress && b != null && this.ensure()) {
          final float[] e = this.placement.eulerDeg().clone();
          e[axis] = b.floatValue();
          this.apply(this.placement.withEuler(e), false);
        }
      });
      this.offsetSpin[i].valueProperty().addListener((o, a, b) -> {
        if(!this.suppress && b != null && this.ensure()) {
          final float[] p = this.placement.offsetM().clone();
          p[axis] = b.floatValue() / 100f;
          this.apply(this.placement.withOffset(p), false);
        }
      });
    }

    final FlowPane sizeRow = new FlowPane(6, 4, new Label("Size (x)"), this.scaleSpin, suggest);
    final FlowPane turnRow = new FlowPane(6, 4, new Label("Orientation"), turnX, turnY, turnZ, flip, resetOrient);
    final FlowPane handRow = new FlowPane(6, 4, new Label("Held in"), this.handBox, snap);
    final Button detect = new Button("Detect shaft");
    detect.setTooltip(PoseStudioView.tip("Use the longest source axis for sliding the grip. Check the head with Swap ends."));
    detect.setOnAction(event -> {
      if(this.ensure()) this.apply(this.placement.withAxis(StudioWeaponImporter.suggestShaftAxis(this.loaded.mesh)), true);
    });
    final FlowPane holdRow = new FlowPane(6, 4, new Label("Hold at"), holdEnd, holdMiddle, detect);
    final Label gripLabel = new Label("Grip position along shaft (0 = handle end, 1 = tip)");
    gripLabel.setLabelFor(this.gripSpin);
    this.gripSpin.setAccessibleText("Grip position along shaft, 0 at handle end to 1 at tip");
    this.gripSpin.setTooltip(PoseStudioView.tip("Where along the shaft the hand holds the weapon: 0 is the handle/butt end, 0.5 is the middle, and 1 is the tip/blade end."));
    final Label shaftLabel = new Label("Shaft direction");
    shaftLabel.setLabelFor(this.axisBox);
    this.axisBox.setAccessibleText("Shaft direction");
    final FlowPane gripRow = new FlowPane(6, 4, gripLabel, this.gripSpin, shaftLabel, this.axisBox);
    final String[] axes = {"X", "Y", "Z"};
    final FlowPane eulerRow = new FlowPane(6, 4, new Label("Rotate (deg)"));
    final FlowPane offsetRow = new FlowPane(6, 4, new Label("Move (cm)"));
    for(int i = 0; i < 3; i++) {
      final Label rl = new Label(axes[i]);
      rl.setLabelFor(this.eulerSpin[i]);
      this.eulerSpin[i].setAccessibleText("Rotate " + axes[i] + " (degrees)");
      this.eulerSpin[i].setTooltip(PoseStudioView.tip("Rotation around the " + axes[i] + " axis in degrees."));
      eulerRow.getChildren().addAll(rl, this.eulerSpin[i]);
      final Label ml = new Label(axes[i]);
      ml.setLabelFor(this.offsetSpin[i]);
      this.offsetSpin[i].setAccessibleText("Move " + axes[i] + " (centimetres)");
      this.offsetSpin[i].setTooltip(PoseStudioView.tip("Position offset along the " + axes[i] + " axis in centimetres."));
      offsetRow.getChildren().addAll(ml, this.offsetSpin[i]);
    }
    this.identity.setEditable(false);
    this.identity.setWrapText(true);
    this.identity.setPrefRowCount(9);
    final Label advLabel = new Label("Identity, statistics and conventions");
    final Button install = new Button("Use in HD Battle...");
    final var character = ReplaySupport.weaponCharacter(this.view.rig());
    install.setDisable(character == null || character.weaponProperty() == null);
    final var pull = new javafx.scene.control.CheckBox("Detect bowstring");
    pull.setSelected(true);
    install.setOnAction(event -> {
      try {
        if(this.dirty) throw new java.io.IOException("Save the placement first.");
        var chooser = new javafx.stage.DirectoryChooser();
        chooser.setTitle("Choose the feature build's prepared state folder");
        var folder = chooser.showDialog(install.getScene().getWindow());
        if(folder == null) return;
        var state = StudioCompanion.stateOf(folder.toPath());
        StudioPackagePanel.rememberState(state);
        var selected = legend.game.combat.hd.UserWeaponReplacement.install(state, character, this.weapon.dir, this.weapon.manifestSha256, pull.isSelected());
        ReplaySupport.weaponState = state;
        ReplaySupport.forgetWeaponVerifications();
        this.state.setText("Active next launch for " + character.displayName() + " in " + state
          + (character.isBow() ? selected.string() == null ? " (rigid bow: no string found)" : " (string found; it pulls only when its span scaled to the battle model extends beyond the 90-unit riser, otherwise the bow is drawn rigid)" : ""));
      } catch(Exception invalid) {
        this.view.notice("Cannot activate weapon: " + invalid.getMessage());
      }
    });
    final FlowPane saveRow = new FlowPane(6, 4, save, install, importAnother);
    if(character != null && character.isBow()) saveRow.getChildren().add(pull);

    this.view.tagForImport(gripRow, ExperienceMode.INTERMEDIATE, "import.grip");
    this.view.tagForImport(eulerRow, ExperienceMode.INTERMEDIATE, "import.euler");
    this.view.tagForImport(offsetRow, ExperienceMode.INTERMEDIATE, "import.offset");
    this.view.tagForImport(advLabel, ExperienceMode.ADVANCED, "import.identityLabel");
    this.view.tagForImport(this.identity, ExperienceMode.ADVANCED, "import.identity");

    final VBox box = new VBox(6, title, banner, this.state, sizeRow, turnRow, handRow, holdRow, gripHint, gripRow, eulerRow, offsetRow, saveRow, advLabel, this.identity);
    box.setPadding(new Insets(6));
    box.setStyle("-fx-background-color: #f3efe4; -fx-border-color: #cdbf9b; -fx-border-radius: 3; -fx-background-radius: 3;");
    this.syncControls();
    return box;
  }

  private Button turn(final String label, final int axis) {
    final Button b = new Button(label);
    b.setOnAction(e -> {
      if(this.ensure()) {
        final float[] eul = this.placement.eulerDeg().clone();
        eul[axis] = normalize(eul[axis] + 90f);
        this.apply(this.placement.withEuler(eul), true);
      }
    });
    return b;
  }

  private static float normalize(final float d) {
    float x = d % 360f;
    if(x > 180f) {
      x -= 360f;
    }
    if(x < -180f) {
      x += 360f;
    }
    return x;
  }

  static StudioWeaponImporter.Placement swapEnds(StudioWeaponImporter.Placement p) {
    var rotation = StudioWeaponImporter.orientation(p);
    if(p.shaftAxis().dir.x == 0) rotation.rotateX((float)Math.PI);
    else rotation.rotateZ((float)Math.PI);
    return p.withAxis(opposite(p.shaftAxis())).withEuler(StudioRig.eulerAngles(rotation));
  }

  private static StudioWeaponImporter.Axis opposite(final StudioWeaponImporter.Axis a) {
    return switch(a) {
      case POS_X -> StudioWeaponImporter.Axis.NEG_X;
      case NEG_X -> StudioWeaponImporter.Axis.POS_X;
      case POS_Y -> StudioWeaponImporter.Axis.NEG_Y;
      case NEG_Y -> StudioWeaponImporter.Axis.POS_Y;
      case POS_Z -> StudioWeaponImporter.Axis.NEG_Z;
      case NEG_Z -> StudioWeaponImporter.Axis.POS_Z;
    };
  }

  /** Reads the saved import and its source copy on first use (so opening the Studio stays quick). */
  boolean ensure() {
    if(this.loaded != null && this.placement != null) {
      return true;
    }
    try {
      this.view.importSay("Preparing the imported weapon (reading its source copy)...");
      final Path dir = this.weapon.dir == null ? null : this.weapon.dir.toAbsolutePath().normalize().getParent();
      if(dir == null) {
        throw new java.io.IOException("The weapon folder is unknown.");
      }
      if(this.imported == null) {
        this.imported = StudioWeaponImporter.open(dir);
      }
      this.loaded = StudioWeaponImporter.load(this.imported.sourceCopy);
      if(!this.loaded.ok()) {
        throw new java.io.IOException(this.loaded.diagnostics());
      }
      if(this.placement == null) {
        this.placement = this.imported.placement;
        this.syncControls();
      }
      return true;
    } catch(final Exception ex) {
      this.view.importSay("Cannot edit this imported weapon: " + ex.getMessage());
      return false;
    }
  }

  private void apply(final StudioWeaponImporter.Placement p, final boolean sync) {
    final String bad = StudioWeaponImporter.checkPlacement(p);
    if(bad != null) {
      this.view.importSay(bad);
      this.syncControls();
      return;
    }
    try {
      final StudioWeaponImporter.Baked b = StudioWeaponImporter.bake(this.loaded.mesh, p, this.imported.id, this.imported.displayName, this.imported.sourceSha256);
      this.weapon.applyBaked(b, p);
      this.placement = p;
      this.dirty = true;
      this.view.importWeaponChanged();
      this.refreshState();
      if(sync) {
        this.syncControls();
      }
      this.refreshIdentity();
    } catch(final Exception ex) {
      this.view.importSay("Placement not applied: " + ex.getMessage());
      this.syncControls();
    }
  }

  void save() {
    if(!this.ensure()) {
      return;
    }
    try {
      this.imported = StudioWeaponImporter.update(this.imported, this.loaded, this.placement.withCharacter(this.view.rig().imported ? this.view.rig().importedNativeCharacter : this.view.rig().character));
      this.placement = this.imported.placement;
      this.weapon.manifestSha256 = this.imported.baked.manifestSha256;
      this.dirty = false;
      final String msg = "Saved imported weapon (" + this.imported.id + ") to " + this.imported.dir + " (use in HD Battle to activate this revision).";
      this.state.setText(msg);
      this.state.setStyle("-fx-text-fill: #166534; -fx-font-weight: bold;");
      this.refreshIdentity();
      this.view.importSay(msg);
    } catch(final Exception ex) {
      final String err = "Could not save the imported weapon: " + ex.getMessage();
      this.state.setText(err);
      this.state.setStyle("-fx-text-fill: #b91c1c; -fx-font-weight: bold;");
      this.view.importSay(err);
      this.view.notice(err);
    }
  }

  private void refreshState() {
    this.state.setStyle(this.dirty ? "-fx-text-fill: #9a3412;" : "-fx-text-fill: #334155;");
    this.state.setText(this.dirty ? "Unsaved placement changes. Press Save imported weapon to keep them."
      : "Placement saved" + (this.imported != null ? " in " + this.imported.dir : "") + ". Use in HD Battle installs the saved revision.");
  }

  String stateTextForTest() {
    return this.state.getText();
  }

  private void syncControls() {
    this.suppress = true;
    try {
      final StudioWeaponImporter.Placement p = this.placement;
      if(p != null) {
        this.scaleSpin.getValueFactory().setValue((double)p.scale());
        this.gripSpin.getValueFactory().setValue((double)p.gripFraction());
        this.axisBox.setValue(p.shaftAxis());
        this.handBox.setValue(p.hand());
        for(int i = 0; i < 3; i++) {
          this.eulerSpin[i].getValueFactory().setValue((double)p.eulerDeg()[i]);
          this.offsetSpin[i].getValueFactory().setValue(p.offsetM()[i] * 100.0);
        }
      }
    } finally {
      this.suppress = false;
    }
    this.refreshIdentity();
  }

  private void refreshIdentity() {
    final StringBuilder b = new StringBuilder();
    b.append("Asset id: ").append(this.weapon.importId.isEmpty() ? this.weapon.name : this.weapon.importId).append('\n');
    b.append("Identity (manifest SHA-256): ").append(this.weapon.manifestSha256).append('\n');
    b.append("Folder: ").append(this.weapon.dir == null ? "?" : this.weapon.dir.getParent()).append('\n');
    if(this.imported != null) {
      b.append("Source file: ").append(this.imported.originalPath).append('\n');
      b.append("Source SHA-256: ").append(this.imported.sourceSha256).append('\n');
    }
    if(this.loaded != null && this.loaded.mesh != null) {
      b.append("Mesh: ").append(this.loaded.mesh.stats.summary()).append('\n');
      for(final String w : this.loaded.warnings) {
        b.append("Warning: ").append(w).append('\n');
      }
    } else {
      b.append("Mesh statistics are shown after the first edit (the source copy is read then).\n");
    }
    b.append("Importer ").append(StudioWeaponImporter.IMPORTER_VERSION).append(". Transform: v' = R*s*(v-g)+t in the Studio source frame (+Y up, metres); mesh origin = grip point; saved in the native frame at ")
      .append((int)StudioWeaponImporter.UNITS_PER_METRE).append(" units per metre.\n");
    b.append("Corrections made with this weapon belong to this identity only; activate this revision before exporting rigid battle corrections.");
    this.identity.setText(b.toString());
  }

  // ------------------------------------------------------------------ small helpers

  private static Spinner<Double> spinner(final double min, final double max, final double value, final double step) {
    final Spinner<Double> s = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(min, max, value, step));
    s.setEditable(true);
    s.setPrefWidth(84);
    return s;
  }

  @SuppressWarnings("unchecked")
  private static Spinner<Double>[] newSpinners(final double min, final double max, final double step) {
    final Spinner<Double>[] a = new Spinner[3];
    for(int i = 0; i < 3; i++) {
      a[i] = spinner(min, max, 0, step);
      a[i].setPrefWidth(76);
    }
    return a;
  }
}
