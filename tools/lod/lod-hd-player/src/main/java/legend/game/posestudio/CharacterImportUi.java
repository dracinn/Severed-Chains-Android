package legend.game.posestudio;

import legend.game.combat.hd.BattleCharacters;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.cell.ComboBoxTableCell;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Guided Studio intake and calibration for an imported character or a new revision.
 */
final class CharacterImportUi {
  static final String BANNER = "Calibrate and edit imported characters in Studio. Battle and field corrections for all nine characters can be exported for a matching imported game package.";
  static final String[] STEP_TITLES = {"1 of 4: Choose a GLB", "2 of 4: Assign a Native target", "3 of 4: Validate and calibrate", "4 of 4: Associate native animations"};
  private static final StudioNativeProfiles.Profile DART = StudioNativeProfiles.byId("dart");

  /** Row of the mapping table. */
  static final class Row {
    final int index;
    final SimpleStringProperty joint = new SimpleStringProperty();
    final SimpleStringProperty parent = new SimpleStringProperty();
    final SimpleStringProperty role = new SimpleStringProperty();
    final SimpleStringProperty rule = new SimpleStringProperty();
    final SimpleStringProperty status = new SimpleStringProperty();

    Row(final int index) {
      this.index = index;
    }
  }

  private final ExperienceMode mode;
  private final Path root;
  private final boolean asyncValidate;
  private final StudioCharacterIntake.Intake predecessor;
  private boolean rolesReused;
  private boolean revisedMappingReviewed;
  private NativeActorPreview.Reference targetReference;
  private Path previewFiles;
  private Task<StudioCharacterGlb.Result> validation;
  /** Game files folder (native battle data); null when not found. */
  Path gameFiles = StudioNativeReference.locateGameFiles();
  /** Called with (rig folder, first clip or null, character name) when the calibrated character should open in the Studio window. */
  Consumer<OpenRequest> opener;

  record OpenRequest(Path rigDir, Path clip, String character) { }

  final TextField file = new TextField();
  final Button browse = new Button("Browse...");
  final Label dropZone = new Label("Drop one .glb file here");
  /** The limits the importer and the game actually enforce, stated before a file is chosen. */
  final Label requirements = new Label("Model requirements\n"
    + "• One self-contained .glb (glTF 2.0), uncompressed (no Draco or meshopt), up to " + (StudioCharacterGlb.MAX_FILE_BYTES >> 20) + " MB.\n"
    + "• One mesh, one material and an embedded PNG or JPEG base-colour texture up to " + StudioCharacterGlb.MAX_TEXTURE_SIDE + " px per side. No blend shapes.\n"
    + "• One skeleton with " + StudioCharacterGlb.MIN_JOINTS + " to " + StudioCharacterGlb.MAX_JOINTS + " joints; at most 4 weights per vertex, adding up to 1.\n"
    + "• Up to " + String.format(java.util.Locale.ROOT, "%,d", StudioCharacterGlb.MAX_VERTICES) + " vertices. No weapons: the game supplies each character’s own.\n"
    + "• Mixamo-style hand and finger names (RightHand, LeftHandIndex1, …) let the hands grip the weapon. \n"
    + "• Shana and Miranda (bow) require joints named LeftForeArm, LeftHand and RightHand. Finger joints are optional; only those present curl on the bow.");
  final CheckBox emptyHanded = new CheckBox("The GLB contains no weapons or held props");
  final ComboBox<StudioNativeProfiles.Profile> profileBox = new ComboBox<>();
  final Label targetStatus = new Label();
  /** What a bow target needs from the validated model: missing required joints, or the finger note. Empty otherwise. */
  final Label bowStatus = new Label();
  final NativeActorViewport targetPreview = new NativeActorViewport();
  final CheckBox reviewMapping = new CheckBox("I reviewed the revised skeleton mapping");
  final Button validateButton = new Button("Validate model");
  final Button saveButton = new Button("Save Without Calibrating");
  final Label statusBanner = new Label("Choose a GLB and validate it.");
  final TextArea attention = new TextArea();
  final TextArea details = new TextArea();
  final VBox actions = new VBox(6);
  final TableView<Row> table = new TableView<>();
  final ObservableList<Row> rows = FXCollections.observableArrayList();
  final Canvas schematic = new Canvas(560, 300);
  final Label saved = new Label();
  final Label stepTitle = new Label();
  final Button back = new Button("Back");
  final Button next = new Button("Next");
  final StackPane stepStack = new StackPane();
  final VBox[] steps = new VBox[4];
  int step;
  // step 3
  final Button calibrateButton = new Button("Calibrate this character");
  final CheckBox cleanupBox = new CheckBox();
  final CheckBox normalizeWeights = new CheckBox("Normalize near-unit weights in the calibrated rig");
  final ComboBox<String> repairBox = new ComboBox<>();
  final Label calibrateInfo = new Label();
  final TextArea calibrationReport = new TextArea();
  // step 4
  final Label validationStatus = new Label();
  final Label associationStatus = new Label();
  final Button openButton = new Button("Open at Rest");
  final Button associateAll = new Button("Associate All and Open");
  final Label previewInfo = new Label();
  private List<StudioNativeClips.ClipSpec> availableClips = List.of();
  private StudioBusy busy;

  StudioCharacterGlb.Result read;
  StudioCharacterMapper.Mapping mapping;
  final StudioCharacterMapper.Resolutions resolutions = new StudioCharacterMapper.Resolutions();
  StudioCharacterIntake.Intake lastSaved;
  StudioCharacterIntake.Calibrated calibrated;
  /** "ready", "attention" or "unsupported" (or "" before validation). */
  String readiness = "";

  CharacterImportUi(final ExperienceMode mode, final Path root, final boolean asyncValidate) {
    this(mode, root, asyncValidate, null);
  }

  CharacterImportUi(final ExperienceMode mode, final Path root, final boolean asyncValidate, final StudioCharacterIntake.Intake predecessor) {
    this.mode = mode;
    this.root = root;
    this.asyncValidate = asyncValidate;
    this.predecessor = predecessor;
  }

  /** {@code -Dposestudio.importCharacterRoot=<folder>} (tests, or a custom location); default {@code <workspace>/pose-studio/outputs/imported-characters}. */
  static Path importRoot(final Path saveDirHint) {
    final String o = System.getProperty("posestudio.importCharacterRoot");
    if(o != null && !o.isBlank()) {
      return Path.of(o);
    }
    return StudioCharacterIntake.defaultRoot(BattleAssetCatalog.findWorkspaceRoot(saveDirHint));
  }

  // ---- window ----------------------------------------------------------------------------------------------------------------------------------------------------------

  static void showImportDialog(final PoseStudioView view) {
    showImportDialog(view, null);
  }

  static void showReimportDialog(final PoseStudioView view, final Path intakeDir) {
    try {
      final var source = StudioCharacterIntake.open(intakeDir);
      if(!isSupportedTarget(StudioNativeProfiles.byId(source.profileId))) {
        throw new IOException("Reimport supports the normal battle form of a playable character, or Dart's standing field model.");
      }
      showImportDialog(view, source);
    } catch(final IOException ex) {
      view.importSay("Cannot reimport the character: " + ex.getMessage());
    }
  }

  /** Shows the import wizard dialog and returns its controller (tests drive the real dialog's buttons with real input). */
  static CharacterImportUi showImportDialog(final PoseStudioView view, final StudioCharacterIntake.Intake predecessor) {
    final Path root = predecessor == null ? importRoot(view.saveDirForImport()) : predecessor.dir.getParent();
    final CharacterImportUi ui = new CharacterImportUi(view.experienceMode(), root, true, predecessor);
    final Dialog<Void> dlg = new Dialog<>();
    dlg.setTitle(predecessor == null ? "Import Custom Character" : "Reimport Revised GLB");
    dlg.setHeaderText(predecessor == null ? "Import a character for Studio" : "Create a revision of " + predecessor.displayName);
    dlg.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
    final ScrollPane sp = new ScrollPane(ui.build());
    sp.setFitToWidth(true);
    sp.setPrefViewportHeight(600);
    dlg.getDialogPane().setContent(sp);
    dlg.getDialogPane().setMinWidth(760);
    dlg.setResizable(true);
    dlg.initOwner(view.root().getScene() != null ? view.root().getScene().getWindow() : null);
    ui.browseOwner = dlg;
    ui.opener = req -> {
      try {
        view.importSwitchCharacter(req.rigDir(), req.clip(), req.character());
        dlg.close();
      } catch(final Exception | LinkageError ex) {
        // keep the wizard open so the message stays beside the button that was used
        ui.busy.fail("open the imported character", ex, "character=" + req.character(), "rig=" + req.rigDir(), "clip=" + req.clip());
        view.importSay(ui.previewInfo.getText());
      }
    };
    view.showImportDialog(dlg, ui::dismiss);
    return ui;
  }

  private Dialog<Void> browseOwner;

  private void dismiss() {
    if(this.validation != null) {
      final var task = this.validation;
      this.validation = null;
      task.cancel();
    }
    this.opener = null;
    this.browseOwner = null;
  }

  /** File &gt; Open Imported Character: a calibrated intake opens in the Studio window; a validated-only intake shows its summary. */
  static void showOpenDialog(final PoseStudioView view) {
    final Path root = importRoot(view.saveDirForImport());
    final List<Path> dirs = StudioCharacterIntake.list(root);
    if(dirs.isEmpty()) {
      view.importSay("No saved imported characters yet (looked in " + root + ").");
      return;
    }
    final List<SavedCharacter> choices = dirs.stream().map(dir -> new SavedCharacter(dir, StudioDisplayNames.intakeLabel(dir))).toList();
    final ChoiceDialog<SavedCharacter> dlg = new ChoiceDialog<>(choices.get(choices.size() - 1), choices);
    dlg.setTitle("Open Imported Character");
    dlg.setHeaderText("Saved characters. " + BANNER);
    dlg.setContentText("Character:");
    dlg.showAndWait().ifPresent(choice -> openSaved(view, choice.dir()));
  }

  /** One entry of the saved-character list. */
  private record SavedCharacter(Path dir, String label) {
    @Override
    public String toString() {
      return this.label;
    }
  }

  static void openSaved(final PoseStudioView view, final Path dir) {
    try {
      final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(dir);
      if(in.calibrated) {
        final Path files = StudioNativeReference.locateGameFiles();
        // Phase 12B.2: the saved profile decides. A current calibration is reused as it is; a valid one from before profiles is adopted; a stale or incompatible one is never applied silently.
        final StudioCharacterProfile.OpenPlan plan = StudioCharacterProfile.planOpen(in.dir, files);
        if(plan.action() == StudioCharacterProfile.OpenAction.CANNOT_OPEN) {
          view.importSay("Cannot open " + in.id + ": " + plan.check().plain());
          return;
        }
        if(plan.action() == StudioCharacterProfile.OpenAction.RECALIBRATE_FIRST && files == null) {
          view.importSay(in.id + " was not opened. " + plan.check().plain() + " Recalibrating needs the game's extracted files (-Dposestudio.gameFiles).");
          return;
        }
        if(!view.importConfirmDiscard("open an imported character (the Studio reloads)")) {
          return;
        }
        if(plan.action() == StudioCharacterProfile.OpenAction.RECALIBRATE_FIRST) {
          final String revision = StudioCharacterIntake.calibrationRevision(in.dir);
          final javafx.scene.control.Alert ask = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION, plan.check().plain() + "\n\nDetails:\n- " + String.join("\n- ", plan.check().messages())
            + "\n\nCalibrate it again now, with the same choices as before? Your GLB is not changed. " + StudioCharacterProfile.RECALIBRATION_WARNING, javafx.scene.control.ButtonType.YES, javafx.scene.control.ButtonType.NO);
          ask.setHeaderText("Recalibrate " + in.id);
          if(ask.showAndWait().orElse(javafx.scene.control.ButtonType.NO) != javafx.scene.control.ButtonType.YES) {
            view.importSay(in.id + " was not opened: its calibration is out of date. Open it again and choose Yes to recalibrate.");
            return;
          }
          StudioCharacterProfile.recalibrate(in.dir, files, revision);
        } else if(plan.action() == StudioCharacterProfile.OpenAction.ADOPT_AND_OPEN) {
          StudioCharacterProfile.adopt(in.dir, files);
          view.importSay(in.id + ": the existing calibration still matches; its profile record was written and nothing was recalibrated.");
        }
        view.openPreparedImportedCharacter(StudioCharacterIntake.calibratedRigDir(in.dir), in.id);
      } else {
        final Path files = StudioNativeReference.locateGameFiles();
        if(files == null) {
          view.importSay(summary(dir) + " It cannot be calibrated here: the game's extracted files were not found (-Dposestudio.gameFiles).");
          return;
        }
        final javafx.scene.control.Alert ask = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION, "This saved intake is not calibrated yet.\n\nCalibrate it now against the original " + in.profileId
          + " and open it in the Studio window? The original GLB is not changed; the accepted stray-vertex cleanup is applied, the skin weights are kept exactly as exported (the torn-skin repair is optional and off), and every change is listed in weight-derivative.json.", javafx.scene.control.ButtonType.OK, javafx.scene.control.ButtonType.CANCEL);
        ask.setHeaderText("Calibrate " + in.id);
        if(ask.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL) != javafx.scene.control.ButtonType.OK || !view.importConfirmDiscard("open an imported character (the Studio reloads)")) {
          return;
        }
        final StudioCharacterIntake.Calibrated c = StudioCharacterIntake.calibrate(in.dir, files, true, StudioCharacterCalibration.RepairMode.OFF, false);
        view.openPreparedImportedCharacter(StudioCharacterIntake.calibratedRigDir(c.intake().dir), c.intake().id);
      }
    } catch(final Exception e) {
      view.importSay("Cannot open the imported character: " + e.getMessage());
    }
  }

  static String summary(final Path dir) {
    try {
      final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(dir);
      return "Imported character " + in.displayName + " (" + in.id + "): replaces " + in.profileId + ", " + in.joints.size() + " joints, rest pose " + in.poseClass + ", source SHA-256 "
        + in.sourceSha256.substring(0, 12) + ", " + in.issueCount + " notes, " + (in.calibrated ? "calibrated" : "not calibrated yet") + ". " + (in.calibrated ? StudioCharacterCalibration.STATUS_TEXT : StudioCharacterIntake.STATUS_TEXT);
    } catch(final Exception e) {
      return "Cannot open the imported character: " + e.getMessage();
    }
  }

  Node build() {
    final Label banner = new Label(BANNER);
    banner.setWrapText(true);
    banner.setStyle("-fx-text-fill: #7a4b00; -fx-font-weight: bold;");

    this.file.setPromptText("my-character.glb");
    this.file.setPrefColumnCount(36);
    this.file.setTooltip(PoseStudioView.tip("The rigged, textured humanoid .glb to check. The file is never changed."));
    this.file.textProperty().addListener((o, before, after) -> {
      this.emptyHanded.setSelected(false);
      this.applyRead(null);
      this.statusBanner.setText("Validate the selected GLB.");
    });
    this.emptyHanded.selectedProperty().addListener((o, before, after) -> this.refreshNav());
    this.browse.setOnAction(e -> {
      final FileChooser fc = new FileChooser();
      fc.setTitle("Choose a rigged character (.glb)");
      fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Binary glTF (*.glb)", "*.glb"));
      final Path home = Path.of(System.getProperty("user.home", "."), "Downloads");
      if(Files.isDirectory(home)) {
        fc.setInitialDirectory(home.toFile());
      }
      final File chosen = fc.showOpenDialog(this.browseOwner == null ? null : this.browseOwner.getDialogPane().getScene().getWindow());
      this.chooseFile(chosen);
    });
    this.dropZone.setMaxWidth(Double.MAX_VALUE);
    this.dropZone.setStyle("-fx-padding: 16; -fx-border-style: dashed; -fx-border-color: -fx-text-base-color;");
    this.dropZone.setOnDragOver(e -> {
      if(glbDrop(e.getDragboard().getFiles())) {
        e.acceptTransferModes(TransferMode.COPY);
      }
      e.consume();
    });
    this.dropZone.setOnDragDropped(e -> {
      e.setDropCompleted(this.dropFiles(e.getDragboard().getFiles()));
      e.consume();
    });
    final java.util.List<StudioNativeProfiles.Profile> targets = new java.util.ArrayList<>(StudioNativeProfiles.all());
    // Each character's field target sits directly after its battle target.
    for(final StudioNativeProfiles.Profile field : StudioNativeFieldProfiles.all()) {
      int index = targets.size() - 1;
      while(index >= 0 && targets.get(index).charId() != field.charId()) {
        index--;
      }
      targets.add(index >= 0 ? index + 1 : targets.size(), field);
    }
    this.profileBox.getItems().setAll(targets);
    final StudioNativeProfiles.Profile initialTarget = this.predecessor != null
      ? StudioNativeProfiles.byId(this.predecessor.profileId)
      : DART;
    this.profileBox.getSelectionModel().select(initialTarget != null ? initialTarget : DART);
    this.profileBox.setDisable(this.predecessor != null);
    this.profileBox.setConverter(new javafx.util.StringConverter<>() {
      @Override
      public String toString(final StudioNativeProfiles.Profile p) {
        if(p == null) {
          return "";
        }
        return isSupportedTarget(p) ? targetName(p) : p.displayName() + " · Unsupported";
      }

      @Override
      public StudioNativeProfiles.Profile fromString(final String s) {
        return null;
      }
    });
    this.profileBox.valueProperty().addListener((o, a, b) -> {
      this.calibrated = null;
      this.lastSaved = null;
      this.targetReference = null; // a reference built for the previous target must never satisfy the new one
      this.updateTarget();
      this.refresh();
    });
    this.validateButton.setOnAction(e -> this.onValidate());
    this.saveButton.setDisable(true);
    this.saveButton.setTooltip(PoseStudioView.tip("Optional. Keeps a copy of your .glb with its skeleton mapping and check results (the “validated intake”) so you can calibrate later. Calibrate saves this for you. Nothing is added to the game."));
    this.saveButton.setOnAction(e -> this.onSave());

    this.statusBanner.setWrapText(true);
    this.statusBanner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-padding: 6; -fx-background-color: #eeeeee;");
    this.attention.setEditable(false);
    this.attention.setWrapText(true);
    this.attention.setPrefRowCount(5);
    this.details.setEditable(false);
    this.details.setWrapText(false);
    this.details.setPrefRowCount(this.mode == ExperienceMode.ADVANCED ? 14 : 6);
    this.details.setStyle("-fx-font-family: 'Consolas', monospace;");

    // ---- step 1
    final GridPane g = new GridPane();
    g.setHgap(8);
    g.setVgap(8);
    g.add(new Label("Model (.glb)"), 0, 0);
    g.add(this.file, 1, 0);
    g.add(this.browse, 2, 0);
    final Label step1Help = new Label("Use an empty-handed humanoid GLB with an embedded base-color texture, a skeleton rigged in your 3D tool, and skin weights.");
    step1Help.setWrapText(true);
    this.requirements.setWrapText(true);
    this.requirements.setStyle("-fx-font-size: 11px;");
    this.steps[0] = new VBox(10, step1Help, this.requirements, this.dropZone, g, this.emptyHanded, this.validateButton, this.statusBanner);

    // ---- step 2
    this.targetStatus.setWrapText(true);
    this.bowStatus.setWrapText(true);
    this.bowStatus.setStyle("-fx-text-fill: #8a5a00;");
    this.updateBowStatus();
    this.targetPreview.setPrefHeight(300);
    final Label unsupported = new Label("Dragoon forms  ·  Child, rail cart & world map models  ·  Other Battle actors   [Unsupported]");
    unsupported.setStyle("-fx-background-color: -fx-control-inner-background; -fx-padding: 4 8; -fx-background-radius: 4;");
    this.steps[1] = new VBox(10, new HBox(8, new Label("Native target"), this.profileBox), unsupported, this.targetStatus, this.bowStatus, this.targetPreview);

    // ---- step 3
    this.buildTable();
    final Label tableTitle = new Label("Mapping table (Intermediate and Advanced): double-click a Role to assign it by hand.");
    final VBox tableBox = new VBox(4, tableTitle, this.table);
    final boolean showTable = this.mode != ExperienceMode.BEGINNER || this.predecessor != null;
    tableBox.setVisible(showTable);
    tableBox.setManaged(showTable);
    final Label restTitle = new Label("Rest pose · Front and side views");
    restTitle.setWrapText(true);
    restTitle.setStyle("-fx-font-weight: bold;");
    final Label detailTitle = new Label(this.mode == ExperienceMode.ADVANCED ? "Joint names, hierarchy, transforms, hashes and diagnostics" : "Summary");
    detailTitle.setStyle("-fx-font-weight: bold;");
    this.saved.setWrapText(true);
    this.reviewMapping.selectedProperty().addListener((o, a, b) -> {
      this.revisedMappingReviewed = b;
      this.refresh();
    });
    this.cleanupBox.setWrapText(true);
    this.cleanupBox.setTooltip(PoseStudioView.tip("The accepted characters were prepared this way: a vertex that carries weight on the stray joint takes the skin of its nearest unaffected vertex. Positions are untouched, nothing is deleted, and every edit is listed. Leave it off to keep the model's skin exactly as exported."));
    this.calibrateInfo.setWrapText(true);
    this.calibrateButton.setStyle("-fx-base: #2f7fd1; -fx-font-weight: bold;");
    this.calibrateButton.setDisable(true);
    this.calibrateButton.setOnAction(e -> this.onCalibrate());
    this.calibrationReport.setEditable(false);
    this.calibrationReport.setWrapText(true);
    this.calibrationReport.setPrefRowCount(this.mode == ExperienceMode.ADVANCED ? 16 : 8);
    final Label calHelp = new Label("Calibration fits the game's movements to your model. It saves the character first, so you do not need a separate save. It measures the original character's model (read from the game's files, never changed) and works out how its animation drives your skeleton: scale, orientation of every joint and where the body stands. Your bone lengths, geometry, UVs and texture are kept.");
    calHelp.setWrapText(true);
    this.repairBox.getItems().setAll("Original Weights (default)", "Conservative Repair (optional)");
    this.repairBox.setAccessibleText("Skin weights");
    this.repairBox.getSelectionModel().selectFirst();
    this.repairBox.setTooltip(PoseStudioView.tip("The default keeps your model's skin weights exactly as exported. Skin weights that stretch triangles to more than twice their length in the original animations can make a model shred in some poses (Meru's Double Smack did). The optional repair smooths the weights only around those edges and keeps vertices that share a position on identical skin so no seam opens; every change is listed in weight-derivative.json, your GLB is untouched, and recalibrating with the default choice undoes it."));
    final HBox repairRow = new HBox(8, new Label("Skin weights"), this.repairBox);
    this.normalizeWeights.setTooltip(PoseStudioView.tip("Normalize only valid near-unit sums within 1e-3. The derived rig must meet 1e-6. The source GLB is kept byte-for-byte."));
    final Label mappingHelp = new Label("Skeleton mapping tells Studio which of your model's bones is the head, each arm, each leg and so on. It is filled in automatically. If something is listed below as needing attention, pick the matching body part for that bone and press Assign.");
    mappingHelp.setWrapText(true);
    final Label weightHelp = new Label("Skin weights decide how the surface follows the bones. Original Weights keeps your model exactly as exported and suits most models. Use Conservative Repair only if parts stretch or tear. Advanced Optimization can be compared later on the Imported Character tab (Advanced view). Each choice can be undone.");
    weightHelp.setWrapText(true);
    this.steps[2] = new VBox(10, this.validationStatus, this.associationStatus, boldLabel("Skeleton mapping"), mappingHelp, this.attention, this.actions,
      tableBox, restTitle, this.schematic, detailTitle, this.details, this.reviewMapping, new HBox(10, this.saveButton), this.saved,
      boldLabel("Calibration"), calHelp, this.cleanupBox, repairRow, weightHelp, this.normalizeWeights, this.calibrateInfo, this.calibrateButton, this.calibrationReport);

    // ---- step 4
    this.openButton.setOnAction(e -> this.onOpenAsync(false));
    this.associateAll.setOnAction(e -> this.onOpenAsync(true));
    this.previewInfo.setWrapText(true);
    final Label prevHelp = new Label("Apply this model to all supported native animations?\nThis connects the game's original movements to your model so you can preview and correct them here. It takes a moment and changes nothing in the game. You can also open at rest and connect single animations later.");
    prevHelp.setWrapText(true);
    this.steps[3] = new VBox(10, prevHelp, this.previewInfo, new HBox(8, this.associateAll, this.openButton));
    this.busy = new StudioBusy(this.previewInfo, this.steps[3]);
    this.busy.busy.addListener((o, was, now) -> {
      this.openButton.setDisable(now);
      this.associateAll.setDisable(now || this.availableClips.isEmpty());
    });

    for(final VBox s : this.steps) {
      s.setPadding(new Insets(4));
      s.setVisible(false);
      s.setManaged(false);
      this.stepStack.getChildren().add(s);
    }
    this.stepTitle.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
    this.back.setOnAction(e -> this.go(this.step - 1));
    this.next.setOnAction(e -> this.go(this.step + 1));
    final HBox nav = new HBox(10, this.back, this.next);
    final VBox box = new VBox(10, banner, this.stepTitle, this.stepStack, nav);
    box.setPadding(new Insets(10));
    VBox.setVgrow(this.stepStack, Priority.ALWAYS);
    this.go(0);
    this.drawSchematic();
    return box;
  }

  private static Label boldLabel(final String t) {
    final Label l = new Label(t);
    l.setStyle("-fx-font-weight: bold;");
    return l;
  }

  /** Shows one step. The step is refused (nothing changes) when its predecessor is not finished. */
  void go(final int target) {
    final int t = Math.clamp(target, 0, this.steps.length - 1);
    if(t > this.step && !this.canEnter(t)) {
      return;
    }
    this.step = t;
    for(int i = 0; i < this.steps.length; i++) {
      this.steps[i].setVisible(i == t);
      this.steps[i].setManaged(i == t);
    }
    this.stepTitle.setText(STEP_TITLES[t]);
    this.refreshNav();
    if(t == 1) {
      this.updateTarget();
    } else if(t == 2) {
      this.prepareCalibrationStep();
    } else if(t == 3) {
      this.preparePreviewStep();
    }
  }

  boolean canEnter(final int target) {
    return switch(target) {
      case 1 -> this.read != null && this.read.ok() && this.emptyHanded.isSelected()
        && (this.predecessor == null || !this.read.model.sha256.equals(this.predecessor.sourceSha256));
      case 2 -> this.canEnter(1) && this.targetReady();
      case 3 -> this.calibrated != null;
      default -> true;
    };
  }

  private void refreshNav() {
    this.back.setDisable(this.step == 0);
    this.next.setDisable(this.step == this.steps.length - 1 || !this.canEnter(this.step + 1));
  }

  private static boolean isSupportedTarget(final StudioNativeProfiles.Profile p) {
    return p != null && (BattleCharacters.byId(p.id()) != null || StudioNativeProfiles.isField(p));
  }

  private static String targetName(final StudioNativeProfiles.Profile p) {
    final var character = BattleCharacters.byId(p.id());
    if(character != null) {
      return character.displayName() + " · Normal form · Battle";
    }
    // Field profile ids are "<character>-field", or "dart-native" for Dart.
    return BattleCharacters.byId(p.id().substring(0, p.id().indexOf('-'))).displayName() + " · Standing Normal Form · Field";
  }

  private boolean targetReady() {
    return isSupportedTarget(this.profileBox.getValue()) && this.targetReference != null && this.previewFiles.equals(this.gameFiles);
  }

  private void updateTarget() {
    final StudioNativeProfiles.Profile selected = this.profileBox.getValue();
    if(!isSupportedTarget(selected) || this.gameFiles == null) {
      this.targetReference = null;
      this.targetPreview.clear();
      this.targetStatus.setText(this.gameFiles == null ? "Extracted game files are required for this native target." : "This target is unsupported.");
    } else if(!this.targetReady()) {
      this.targetReference = null;
      this.targetPreview.clear();
      final boolean field = StudioNativeProfiles.isField(selected);
      try {
        final var files = new NativeResourceFiles(this.gameFiles);
        final NativeActors.Asset asset;
        final NativeActorPreview.Locator locator;
        if(field) {
          final var meta = StudioNativeFieldProfiles.metaOf(selected.id());
          asset = NativeActorPreview.identify(files, "field", selected.nativeFile(), meta.textureMember(), "object");
          if(!asset.model().sha256().equalsIgnoreCase(selected.nativeSha256()) || asset.parts() != selected.nativeParts()) {
            throw new IOException("The native model does not match the qualified " + selected.displayName() + " standing profile.");
          }
          locator = new NativeActorPreview.Locator(asset, meta.modelMember() / 33, selected.charId());
        } else {
          asset = NativeActorPreview.identify(files, "battle", selected.nativeFile(), "characters/" + selected.id() + "/textures/combat", "party");
          if(!asset.model().sha256().equalsIgnoreCase(selected.nativeSha256()) || asset.parts() != selected.nativeParts()) {
            throw new IOException("The native model does not match the qualified " + selected.displayName() + " battle profile.");
          }
          locator = new NativeActorPreview.Locator(asset, -1, selected.charId());
        }
        final var model = NativeActorPreview.load(files, asset);
        final var reference = NativeActorPreview.reference(files, model, locator);
        this.targetPreview.show(reference, 1, 1, 1);
        this.targetReference = reference;
        this.previewFiles = this.gameFiles;
        this.targetStatus.setText("Ready · " + targetName(selected)
          + (reference.poseWarning().isEmpty() ? "" : "\n" + reference.poseWarning()));
      } catch(final IOException | RuntimeException ex) {
        this.targetStatus.setText(targetName(selected) + " target unavailable. " + ex.getMessage());
      }
    }
    this.targetPreview.setVisible(this.targetReference != null);
    this.targetPreview.setManaged(this.targetReference != null);
    this.updateBowStatus();
    this.refreshNav();
  }

  /** Says at once what a bow target lacks. It never blocks the import: such a model can still be calibrated, corrected and packaged. */
  private void updateBowStatus() {
    final StudioNativeProfiles.Profile target = this.profileBox.getValue();
    final var character = target == null ? null : BattleCharacters.byId(target.id());
    final String text = character == null || !character.isBow() || this.mapping == null ? ""
      : BowSkeleton.check(this.mapping.normalized).describe(character.displayName());
    this.bowStatus.setText(text);
    this.bowStatus.setVisible(!text.isEmpty());
    this.bowStatus.setManaged(!text.isEmpty());
  }

  @SuppressWarnings("unchecked")
  private void buildTable() {
    this.table.setItems(this.rows);
    this.table.setEditable(true);
    this.table.setPrefHeight(this.mode == ExperienceMode.ADVANCED ? 260 : 200);
    final TableColumn<Row, String> cj = new TableColumn<>("Joint");
    cj.setCellValueFactory(c -> c.getValue().joint);
    cj.setPrefWidth(190);
    final TableColumn<Row, String> cp = new TableColumn<>("Parent");
    cp.setCellValueFactory(c -> c.getValue().parent);
    cp.setPrefWidth(140);
    final TableColumn<Row, String> cr = new TableColumn<>("Role");
    cr.setCellValueFactory(c -> c.getValue().role);
    cr.setCellFactory(ComboBoxTableCell.forTableColumn(roleChoices()));
    cr.setOnEditCommit(ev -> {
      final int idx = ev.getRowValue().index;
      final String v = ev.getNewValue();
      if(v == null) {
        return;
      }
      for(int r = 0; r < StudioCharacterMapper.ROLES.length; r++) {
        if(StudioCharacterMapper.ROLES[r].equals(v)) {
          this.assign(idx, r);
          return;
        }
      }
    });
    cr.setEditable(true);
    cr.setPrefWidth(130);
    final TableColumn<Row, String> cu = new TableColumn<>("How");
    cu.setCellValueFactory(c -> c.getValue().rule);
    cu.setPrefWidth(130);
    final TableColumn<Row, String> cs = new TableColumn<>("Status");
    cs.setCellValueFactory(c -> c.getValue().status);
    cs.setPrefWidth(130);
    this.table.getColumns().setAll(cj, cp, cr, cu, cs);
  }

  private static ObservableList<String> roleChoices() {
    return FXCollections.observableArrayList(StudioCharacterMapper.ROLES);
  }

  // ---- actions ---------------------------------------------------------------------------------------------------------------------------------------------------------

  private String chosenText() {
    return this.file.getText() == null ? "" : this.file.getText().trim().replaceAll("^\"|\"$", "");
  }

  void chooseFile(final File chosen) {
    if(chosen != null) {
      this.file.setText(chosen.getAbsolutePath());
    }
  }

  private static boolean glbDrop(final List<File> files) {
    return files.size() == 1 && files.getFirst().getName().toLowerCase(Locale.ROOT).endsWith(".glb") && files.getFirst().isFile();
  }

  boolean dropFiles(final List<File> files) {
    if(!glbDrop(files)) {
      this.statusBanner.setText("Drop one .glb file.");
      return false;
    }
    this.chooseFile(files.getFirst());
    return true;
  }

  void onValidate() {
    final String text = this.chosenText();
    if(text.isEmpty()) {
      this.statusBanner.setText("Choose a .glb file first.");
      return;
    }
    final Path glb;
    try {
      glb = Path.of(text);
    } catch(final InvalidPathException ex) {
      this.statusBanner.setText("Choose a valid .glb file path.");
      return;
    }
    if(glb.getFileName() == null || !glb.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".glb")) {
      this.statusBanner.setText("Choose a .glb file.");
      return;
    }
    if(!this.asyncValidate) {
      this.validateNow(glb);
      return;
    }
    if(this.validation != null) {
      return;
    }
    this.validateButton.setDisable(true);
    this.statusBanner.setText("Validating... (large models take a few seconds)");
    final Task<StudioCharacterGlb.Result> task = new Task<>() {
      @Override
      protected StudioCharacterGlb.Result call() {
        return StudioCharacterGlb.read(glb);
      }
    };
    this.validation = task;
    task.setOnSucceeded(e -> {
      if(this.validation == task) {
        this.validation = null;
        this.validateButton.setDisable(false);
        if(this.chosenText().equals(text)) {
          this.applyRead(task.getValue());
        } else {
          this.statusBanner.setText("The selected file changed. Validate the new file to continue.");
        }
      }
    });
    task.setOnFailed(e -> {
      if(this.validation == task) {
        this.validation = null;
        this.validateButton.setDisable(false);
        this.statusBanner.setText("Validation failed: " + task.getException().getMessage());
      }
    });
    final Thread t = new Thread(task, "character-intake-validate");
    t.setDaemon(true);
    t.start();
  }

  /** Synchronous validation (tests and the worker body). */
  void validateNow(final Path glb) {
    this.applyRead(StudioCharacterGlb.read(glb));
  }

  void applyRead(final StudioCharacterGlb.Result r) {
    this.read = r;
    this.resolutions.roles.clear();
    this.resolutions.confirmed.clear();
    this.rolesReused = false;
    this.revisedMappingReviewed = false;
    this.reviewMapping.setSelected(false);
    this.normalizeWeights.setSelected(false);
    this.cleanupBox.setSelected(false);
    this.lastSaved = null;
    this.calibrated = null;
    this.calibrationReport.clear();
    this.saved.setText("");
    if(r != null && r.ok() && this.predecessor != null && !r.model.sha256.equals(this.predecessor.sourceSha256)) {
      final var previous = StudioCharacterGlb.read(this.predecessor.sourceCopy());
      if(previous.ok() && !previous.has("JOINT_UNNAMED") && !r.has("JOINT_UNNAMED")
        && previous.model.sha256.equals(this.predecessor.sourceSha256)) {
        this.rolesReused = reuseRoles(previous.model, r.model, this.predecessor.resolutions, this.resolutions);
      }
    }
    this.refresh();
    if(this.step > 0 && !this.canEnter(this.step)) {
      this.go(0);
    }
  }

  static boolean reuseRoles(final StudioCharacterGlb.Model previous, final StudioCharacterGlb.Model revised,
                            final StudioCharacterMapper.Resolutions confirmed, final StudioCharacterMapper.Resolutions destination) {
    if(previous.jointCount != revised.jointCount || confirmed.roles.keySet().stream().anyMatch(index -> index < 0 || index >= previous.jointCount)) {
      return false;
    }
    final Map<String, Integer> revisedIndices = new HashMap<>();
    for(int i = 0; i < revised.jointCount; i++) {
      if(revisedIndices.put(revised.jointNames[i], i) != null) {
        return false;
      }
    }
    final int[] remapped = new int[previous.jointCount];
    final boolean[] found = new boolean[revised.jointCount];
    for(int i = 0; i < previous.jointCount; i++) {
      final Integer index = revisedIndices.get(previous.jointNames[i]);
      if(index == null || found[index]) {
        return false;
      }
      found[index] = true;
      remapped[i] = index;
    }
    for(int i = 0; i < previous.jointCount; i++) {
      final int parent = previous.parents[i];
      if(revised.parents[remapped[i]] != (parent < 0 ? -1 : remapped[parent])) {
        return false;
      }
    }
    confirmed.roles.forEach((index, role) -> destination.roles.put(remapped[index], role));
    destination.confirmed.addAll(confirmed.confirmed);
    return true;
  }

  void assign(final int joint, final int role) {
    this.resolutions.roles.put(joint, role);
    this.calibrated = null;
    this.lastSaved = null;
    this.refresh();
  }

  void confirm(final String key) {
    this.resolutions.confirmed.add(key);
    this.calibrated = null;
    this.lastSaved = null;
    this.refresh();
  }

  void clearAssignment(final int joint) {
    this.resolutions.roles.remove(joint);
    this.calibrated = null;
    this.lastSaved = null;
    this.refresh();
  }

  /** Recomputes the mapping and every display from the current read and resolutions. */
  void refresh() {
    this.actions.getChildren().clear();
    this.rows.clear();
    this.mapping = null;
    this.updateBowStatus();
    final boolean requiresReview = this.predecessor != null && !this.rolesReused;
    this.reviewMapping.setManaged(requiresReview);
    this.reviewMapping.setVisible(requiresReview);
    this.associationStatus.setText("Clip associations · 0");
    this.validationStatus.setText("Validation · Pending");
    if(this.calibrated == null) {
      this.calibrateInfo.setText("V3 calibration · Pending");
      this.calibrationReport.clear();
    }
    final StringBuilder att = new StringBuilder();
    if(this.read == null) {
      this.readiness = "";
      this.saveButton.setDisable(true);
      this.drawSchematic();
      this.refreshNav();
      return;
    }
    if(!this.read.ok()) {
      this.readiness = "unsupported";
      this.statusBanner.setText("Not supported: this model cannot be used as it is. " + plain(this.read.errors().get(0).message()));
      this.statusBanner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-padding: 6; -fx-background-color: #f4c7c3;");
      for(final StudioCharacterGlb.Issue i : this.read.errors()) {
        att.append("- ").append(i.message()).append('\n');
      }
      this.attention.setText(att.toString());
      this.details.setText(this.detailText());
      this.saveButton.setDisable(true);
      this.drawSchematic();
      this.refreshNav();
      return;
    }
    if(this.predecessor != null && this.read.model.sha256.equals(this.predecessor.sourceSha256)) {
      this.readiness = "unsupported";
      this.statusBanner.setText("Choose a revised GLB. This file is identical to the existing source.");
      this.saveButton.setDisable(true);
      this.refreshNav();
      return;
    }
    this.mapping = StudioCharacterMapper.map(this.read.model, this.resolutions);
    this.updateBowStatus();
    final StudioCharacterMapper.Mapping m = this.mapping;
    for(int j = 0; j < this.read.model.jointCount; j++) {
      final Row row = new Row(j);
      row.joint.set(m.normalized[j]);
      row.parent.set(m.parents[j] < 0 ? "(root)" : m.normalized[m.parents[j]]);
      row.role.set(m.role[j] < 0 ? "" : StudioCharacterMapper.ROLES[m.role[j]]);
      row.rule.set(m.rule[j].name().toLowerCase(Locale.ROOT).replace('_', ' '));
      row.status.set(m.status[j].name().toLowerCase(Locale.ROOT).replace('_', ' '));
      this.rows.add(row);
    }
    final boolean blockers = !m.blockers().isEmpty();
    for(final StudioCharacterMapper.Issue i : m.issues) {
      att.append(i.blocker() ? "[must fix in your 3D tool] " : i.resolvable() ? "[needs your decision] " : "[note] ").append(i.message()).append('\n');
      if(i.resolvable() && !i.blocker()) {
        this.addAction(i);
      }
    }
    for(final StudioCharacterGlb.Issue i : this.read.warnings()) {
      att.append("[note] ").append(i.message()).append('\n');
    }
    final boolean accepted = m.accepted() && (!requiresReview || this.revisedMappingReviewed);
    this.readiness = accepted ? "ready" : blockers ? "unsupported" : "attention";
    if(this.rolesReused) {
      att.append("Reused confirmed role mappings and rechecked the revised skeleton.\n");
    }
    this.validationStatus.setText("Validation · " + (accepted ? "Passed" : "Review needed"));
    switch(this.readiness) {
      case "ready" -> {
        this.statusBanner.setText("GLB passed intake validation. Continue to choose which character it replaces.");
        this.statusBanner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-padding: 6; -fx-background-color: #c9e8d4;");
      }
      case "attention" -> {
        this.statusBanner.setText("GLB passed intake validation. Review the skeleton mapping in step 3.");
        this.statusBanner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-padding: 6; -fx-background-color: #f7e3b0;");
      }
      default -> {
        this.statusBanner.setText("Not supported yet: fix the items marked [must fix in your 3D tool] and validate again.");
        this.statusBanner.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-padding: 6; -fx-background-color: #f4c7c3;");
      }
    }
    this.attention.setText(att.toString());
    this.details.setText(this.detailText());
    this.saveButton.setDisable(!accepted || !this.canEnter(2) || this.predecessor != null || this.lastSaved != null);
    this.calibrateButton.setDisable(!accepted || !this.canEnter(2) || this.calibrated != null);
    this.cleanupBox.setDisable(this.calibrated != null);
    this.repairBox.setDisable(this.calibrated != null);
    this.normalizeWeights.setDisable(this.calibrated != null || this.read.model.maxWeightSumError <= StudioCharacterGlb.WEIGHT_SUM_WARN);
    this.drawSchematic();
    this.refreshNav();
  }

  private static String plain(final String s) {
    return s == null ? "" : s;
  }

  private void addAction(final StudioCharacterMapper.Issue i) {
    final StudioCharacterGlb.Model model = this.read.model;
    final Label l = new Label(i.message());
    l.setWrapText(true);
    l.setMaxWidth(640);
    if(i.code().equals("STRAY_ROOT")) {
      final Button confirm = new Button("Confirm: treat \"" + model.jointNames[i.joint()] + "\" as a child of Hips");
      confirm.setMnemonicParsing(false);
      confirm.setOnAction(e -> this.confirm(StudioCharacterMapper.strayKey(model.jointNames[i.joint()])));
      this.actions.getChildren().addAll(l, confirm);
    } else if(i.code().equals("UNMAPPED_JOINT")) {
      final ComboBox<String> roles = new ComboBox<>(roleChoices());
      roles.setPromptText("Choose a role");
      final Button assign = new Button("Assign");
      assign.setOnAction(e -> {
        final int r = roles.getSelectionModel().getSelectedIndex();
        if(r >= 0) {
          this.assign(i.joint(), r);
        }
      });
      this.actions.getChildren().addAll(l, new HBox(8, roles, assign));
    } else {
      this.actions.getChildren().add(l);
    }
  }

  void onSave() {
    if(!this.canEnter(2) || !"ready".equals(this.readiness) || this.lastSaved != null) {
      return;
    }
    final StudioNativeProfiles.Profile profile = this.profileBox.getValue();
    try {
      this.lastSaved = StudioCharacterIntake.create(this.root, this.read, this.mapping, this.resolutions, profile,
        this.predecessor == null ? null : this.predecessor.displayName);
      this.saveButton.setDisable(true);
      this.saved.setText("Saved " + this.lastSaved.id + " in " + this.lastSaved.dir + ". " + StudioCharacterIntake.STATUS_TEXT);
    } catch(final Exception ex) {
      this.lastSaved = null;
      this.saved.setText("Not saved: " + ex.getMessage());
    }
  }

  // ---- step 3: calibrate ----------------------------------------------------------------------------------------------------------------------------------------------

  private int strayVertices() {
    if(this.read == null || !this.read.ok() || this.mapping == null) {
      return 0;
    }
    int n = 0;
    for(int j = 0; j < this.read.model.jointCount; j++) {
      if(this.mapping.rule[j] == StudioCharacterMapper.Rule.STRAY_ROOT) {
        n += this.read.model.weightedVertices[j];
      }
    }
    return n;
  }

  private void prepareCalibrationStep() {
    final int strays = this.strayVertices();
    this.cleanupBox.setVisible(strays > 0);
    this.cleanupBox.setManaged(strays > 0);
    if(strays > 0) {
      this.cleanupBox.setText("Apply the accepted stray-vertex cleanup: " + strays + " vertices are weighted to the stray joint and would move with the hips instead of their body part. Leave unticked to keep the skin exactly as exported.");
    }
    this.refresh();
    this.calibrateInfo.setText("V3 calibration · " + (this.calibrated == null ? "Pending" : "Complete"));
    if(this.calibrated != null) {
      this.showCalibration();
    }
  }

  void onCalibrate() {
    if(!this.canEnter(2) || !"ready".equals(this.readiness) || this.calibrated != null) {
      return;
    }
    try {
      if(this.lastSaved == null) {
        this.onSave();
      }
      if(this.lastSaved == null) {
        this.calibrationReport.setText(this.saved.getText());
        return;
      }
      final boolean cleanup = this.cleanupBox.isVisible() && this.cleanupBox.isSelected();
      final String revision = StudioCharacterIntake.calibrationRevision(this.lastSaved.dir);
      final var options = new StudioCharacterCalibration.Options(cleanup, this.repairMode(),
        !this.normalizeWeights.isDisabled() && this.normalizeWeights.isSelected());
      this.calibrated = StudioCharacterIntake.calibrate(this.lastSaved.dir, this.gameFiles, options, false, revision, this.predecessor);
      this.lastSaved = this.calibrated.intake();
      this.prepareCalibrationStep();
    } catch(final Exception ex) {
      this.calibrated = null;
      this.calibrateInfo.setText("V3 calibration · Failed");
      this.calibrationReport.setText("Calibration did not finish: " + ex.getMessage());
      this.refreshNav();
    }
  }

  StudioCharacterCalibration.RepairMode repairMode() {
    return this.repairBox.getSelectionModel().getSelectedIndex() == 1 ? StudioCharacterCalibration.RepairMode.ON : StudioCharacterCalibration.RepairMode.OFF;
  }

  private void showCalibration() {
    final StudioCharacterCalibration.Result c = this.calibrated.calibration();
    final StringBuilder b = new StringBuilder();
    b.append("Calibrated against the original ").append(this.profileBox.getValue().displayName()).append(".\n");
    b.append(String.format(Locale.ROOT, "Scale: your model's height %.3f becomes the original's %.1f (factor %.3f). Proportions and bone lengths are yours.%n", c.meshHeight, c.nativeBodyHeight, c.scale));
    b.append(String.format(Locale.ROOT, "Stands at: x %.1f, y %.1f, z %.1f (original units); the lowest point rests on the original's floor.%n", c.rootTarget[0], c.rootTarget[1], c.rootTarget[2]));
    b.append(String.format(Locale.ROOT, "Derived weights: %d vertices normalized, %d stray edits, %d torn-skin edits. Largest sum error %.2e.%n",
      c.normalizedVertices, c.weightEdits.size(), c.repairEdits.size(), c.maxWeightSumError));
    b.append(c.tornEdges < 0 ? "" : c.tornEdges == 0 ? "Skin check: no edge stretches to more than twice its length in the original idle and standard clips.\n"
      : "Skin check: " + c.tornEdges + " mesh edges stretch to more than twice their length somewhere in the original idle and standard clips, so some skin weights may tear in those poses. For comparison, the accepted characters measure between about 100 and 950 on this test (a measurement, not a pass or fail).\n");
    for(final StudioCharacterCalibration.Issue i : c.issues) {
      b.append(i.blocker() ? "[problem] " : "[note] ").append(i.message()).append('\n');
    }
    if(this.mode == ExperienceMode.ADVANCED) {
      b.append(String.format(Locale.ROOT, "%nRole fit (axial stretch, end point variation):%n"));
      c.bind.getAsJsonArray("role_fit").forEach(e -> b.append(String.format(Locale.ROOT, "  %-13s stretch %.4f variation %.3f%n", StudioCharacterMapper.ROLES[e.getAsJsonObject().get("role").getAsInt()], e.getAsJsonObject().get("axial_scale").getAsDouble() / c.scale, e.getAsJsonObject().get("endpoint_rms_variation").getAsDouble())));
      b.append("Rotation basis per role (row-major):\n");
      for(int r = 0; r < 15; r++) {
        final double[] bs = c.roleLinears[r];
        final double[] p = Mat3.polar(bs);
        b.append(String.format(Locale.ROOT, "  %-13s [% .4f % .4f % .4f | % .4f % .4f % .4f | % .4f % .4f % .4f]%n", StudioCharacterMapper.ROLES[r], p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8]));
      }
      b.append("Rig folder: ").append(StudioCharacterIntake.calibratedRigDir(this.lastSaved.dir)).append('\n');
    }
    this.calibrationReport.setText(b.toString());
    this.refreshNav();
  }

  // ---- step 4: preview ------------------------------------------------------------------------------------------------------------------------------------------------

  private void preparePreviewStep() {
    final StudioNativeProfiles.Profile profile = this.profileBox.getValue() != null ? this.profileBox.getValue() : DART;
    this.availableClips = StudioNativeClips.library(profile, this.gameFiles);
    this.associateAll.setDisable(this.availableClips.isEmpty());
    final var family = legend.game.combat.hd.FieldFamilyCatalog.forCharacter(profile.id());
    if(family != null && !this.availableClips.isEmpty()) {
      this.previewInfo.setText(this.availableClips.size() + " compatible native animations across "
        + family.forms().size() + " field forms. You can also associate animations later from the Imported inspector.");
    } else {
      this.previewInfo.setText(this.availableClips.size()
        + " compatible native animations. You can also associate animations later from the Imported inspector.");
    }
  }

  /** What opening needs: the rig folder and, for "Associate All and Open", the generated first animation (already associated). Runs off the JavaFX thread from the button. */
  private OpenRequest prepareOpen(final boolean all, final StudioNativeProfiles.Profile profile, final Path rigDir) throws IOException {
    Path clip = null;
    if(all) {
      final var spec = this.availableClips.getFirst();
      final StudioRig rig = new StudioRig(rigDir, this.calibrated.intake().id);
      clip = StudioNativeClips.generate(rigDir, rig, spec, profile, this.gameFiles, rigDir.resolveSibling("clips"), this.calibrated.intake().id);
      StudioClipAssociations.associate(rig, this.availableClips);
    }
    return new OpenRequest(rigDir, clip, this.calibrated.intake().id);
  }

  private String[] openAssets(final Path rigDir) {
    return new String[] {"character=" + this.calibrated.intake().id, "rig=" + rigDir, "gameFiles=" + this.gameFiles};
  }

  private void opened(final boolean all, final OpenRequest request) {
    if(all) {
      this.associationStatus.setText("Clip associations · " + this.availableClips.size());
    }
    if(this.opener != null) {
      this.opener.accept(request);
    }
  }

  /** The button handler: visible progress, work off the JavaFX thread, and a logged, visible message when it fails. */
  void onOpenAsync(final boolean all) {
    if(this.calibrated == null || all && this.availableClips.isEmpty()) {
      return;
    }
    final StudioNativeProfiles.Profile profile = this.profileBox.getValue();
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(this.calibrated.intake().dir);
    this.busy.run(all ? "Generating the first animation and associating " + this.availableClips.size() + " animations ..." : "Opening the character at rest ...",
      all ? "associate all animations and open the character" : "open the character at rest", this.openAssets(rigDir),
      () -> this.prepareOpen(all, profile, rigDir), request -> this.opened(all, request));
  }

  void onOpen(final boolean all) {
    if(this.calibrated == null || all && this.availableClips.isEmpty()) {
      return;
    }
    final StudioNativeProfiles.Profile profile = this.profileBox.getValue();
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(this.calibrated.intake().dir);
    try {
      this.opened(all, this.prepareOpen(all, profile, rigDir));
    } catch(final Exception | LinkageError ex) {
      this.busy.fail("open the character", ex, this.openAssets(rigDir));
    }
  }

  // ---- text and drawing -------------------------------------------------------------------------------------------------------------------------------------------------

  String detailText() {
    final StringBuilder b = new StringBuilder();
    final StudioNativeProfiles.Profile profile = this.profileBox.getValue();
    if(this.read == null) {
      return "";
    }
    if(!this.read.ok()) {
      b.append("The file could not be used. ").append(this.read.errors().size()).append(" problem(s).\n");
      if(this.mode == ExperienceMode.ADVANCED) {
        for(final StudioCharacterGlb.Issue i : this.read.issues) {
          b.append(i.severity()).append(' ').append(i.code()).append('\n');
        }
      }
      return b.toString();
    }
    final StudioCharacterGlb.Model m = this.read.model;
    b.append(String.format(Locale.ROOT, "%s: %d vertices, %d triangles, %d joints, texture %dx%d %s%n", m.fileName, m.vertexCount, m.triangleCount, m.jointCount, m.textureWidth, m.textureHeight, m.textureMime));
    if(this.mapping != null && this.mapping.restPose != null) {
      final StudioCharacterMapper.RestPose rp = this.mapping.restPose;
      b.append(String.format(Locale.ROOT, "Rest pose: %s (arms %.0f / %.0f degrees from straight down)%n", rp.poseClass, rp.leftArmAngle, rp.rightArmAngle));
    }
    if(profile != null) {
      b.append("Replaces: ").append(profile.displayName()).append(" (").append(StudioNativeProfiles.weaponText(profile)).append(")\n");
    }
    if(this.mode == ExperienceMode.ADVANCED) {
      b.append("Source SHA-256: ").append(m.sha256).append('\n');
      b.append(String.format(Locale.ROOT, "Bounds: [%.4f %.4f %.4f] to [%.4f %.4f %.4f]%n", m.boundsMin[0], m.boundsMin[1], m.boundsMin[2], m.boundsMax[0], m.boundsMax[1], m.boundsMax[2]));
      b.append(String.format(Locale.ROOT, "Largest weight-sum error %.2e; largest bind-pose deviation %.2e; animation clips in file %d%n", m.maxWeightSumError, m.maxBindPoseDeviation, m.animationCount));
      if(profile != null) {
        b.append("Native profile: ").append(profile.identity()).append(", native model ").append(profile.nativeFile()).append(" sha ").append(profile.nativeSha256()).append('\n');
      }
      b.append("Joints (index, name, parent, pivot, weighted vertices, role):\n");
      for(int j = 0; j < m.jointCount; j++) {
        b.append(String.format(Locale.ROOT, "%3d %-28s %-3d (%.4f, %.4f, %.4f) %6d %s%n", j, m.jointNames[j], m.parents[j], m.pivots[j][0], m.pivots[j][1], m.pivots[j][2], m.weightedVertices[j],
          this.mapping != null && this.mapping.role[j] >= 0 ? StudioCharacterMapper.ROLES[this.mapping.role[j]] : "-"));
      }
      b.append("Diagnostics:\n");
      for(final StudioCharacterGlb.Issue i : this.read.issues) {
        b.append("  ").append(i.severity()).append(' ').append(i.code()).append('\n');
      }
    }
    return b.toString();
  }

  void drawSchematic() {
    final GraphicsContext g = this.schematic.getGraphicsContext2D();
    final double w = this.schematic.getWidth(), h = this.schematic.getHeight();
    g.setFill(Color.WHITESMOKE);
    g.fillRect(0, 0, w, h);
    g.setStroke(Color.GRAY);
    g.strokeRect(0.5, 0.5, w - 1, h - 1);
    if(this.read == null || !this.read.ok() || this.mapping == null || this.mapping.restPose == null || this.mapping.restPose.up == null) {
      g.setFill(Color.GRAY);
      g.fillText("The rest-pose schematic appears here after a model passes validation and every role is found.", 20, h / 2);
      return;
    }
    final StudioCharacterGlb.Model m = this.read.model;
    final StudioCharacterMapper.RestPose rp = this.mapping.restPose;
    final double[] origin = m.pivots[this.mapping.anchors[StudioCharacterMapper.HIPS]];
    final double[] up = rp.up;
    final double[] side = rp.left != null ? rp.left : rp.lateral;
    if(side == null) {
      return;
    }
    final double[] fwd = rp.forward;
    final double scale = (h - 30) / Math.max(1e-6, rp.bodyHeight);
    drawView(g, m, origin, up, side, 0, w / 2, h, scale, "front");
    if(fwd != null) {
      drawView(g, m, origin, up, fwd, w / 2, w / 2, h, scale, "side");
    } else {
      g.setFill(Color.GRAY);
      g.fillText("(no toe joints: no side view)", w / 2 + 20, h / 2);
    }
  }

  private void drawView(final GraphicsContext g, final StudioCharacterGlb.Model m, final double[] origin, final double[] up, final double[] horizontal, final double x0, final double width,
                        final double height, final double scale, final String label) {
    final double cx = x0 + width / 2;
    final double baseY = height - 14 - (-this.minAlongUp(m, origin, up)) * scale;
    final double[][] pt = new double[m.jointCount][];
    for(int j = 0; j < m.jointCount; j++) {
      final double dx = m.pivots[j][0] - origin[0], dy = m.pivots[j][1] - origin[1], dz = m.pivots[j][2] - origin[2];
      final double hx = dx * horizontal[0] + dy * horizontal[1] + dz * horizontal[2];
      final double hy = dx * up[0] + dy * up[1] + dz * up[2];
      pt[j] = new double[] {cx + hx * scale, baseY - hy * scale};
    }
    for(int j = 0; j < m.jointCount; j++) {
      final int p = this.mapping.parents[j];
      final int role = this.mapping.role[j];
      final int sd = role < 0 ? -1 : (role == StudioCharacterMapper.LEFT_FOREARM || role == StudioCharacterMapper.LEFT_FOOT || role == StudioCharacterMapper.LEFT_HAND || role == StudioCharacterMapper.LEFT_LEG
        || role == StudioCharacterMapper.LEFT_ARM || role == StudioCharacterMapper.LEFT_UPLEG) ? 0 : (role == StudioCharacterMapper.RIGHT_FOREARM || role == StudioCharacterMapper.RIGHT_FOOT
        || role == StudioCharacterMapper.RIGHT_HAND || role == StudioCharacterMapper.RIGHT_LEG || role == StudioCharacterMapper.RIGHT_ARM || role == StudioCharacterMapper.RIGHT_UPLEG) ? 1 : -1;
      final Color c = this.mapping.status[j] == StudioCharacterMapper.Status.UNRESOLVED ? Color.ORANGE : sd == 0 ? Color.web("#2a5db0") : sd == 1 ? Color.web("#b02a2a") : Color.web("#333333");
      g.setStroke(c);
      g.setLineWidth(role == StudioCharacterMapper.LEFT_HAND || role == StudioCharacterMapper.RIGHT_HAND ? 1.0 : 1.6);
      if(p >= 0) {
        g.strokeLine(pt[p][0], pt[p][1], pt[j][0], pt[j][1]);
      }
      g.setFill(c);
      g.fillOval(pt[j][0] - 2, pt[j][1] - 2, 4, 4);
    }
    g.setFill(Color.BLACK);
    g.fillText(label, x0 + 8, 16);
  }

  private double minAlongUp(final StudioCharacterGlb.Model m, final double[] origin, final double[] up) {
    double lo = Double.MAX_VALUE;
    for(int j = 0; j < m.jointCount; j++) {
      lo = Math.min(lo, (m.pivots[j][0] - origin[0]) * up[0] + (m.pivots[j][1] - origin[1]) * up[1] + (m.pivots[j][2] - origin[2]) * up[2]);
    }
    return lo;
  }

  /** Names of the controls, for the control inventory and tests. */
  static List<String> controlNames() {
    return List.of("Model (.glb)", "Browse...", "Drop one .glb file here", "Battle target", "Validate model", "Mapping table", "Rest pose",
      "Save Without Calibrating", "Calibrate this character", "Normalize near-unit weights in the calibrated rig", "Associate All and Open", "Open at Rest", "Back", "Next");
  }
}
