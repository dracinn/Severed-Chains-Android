package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import legend.game.combat.hd.BattleCharacters;
import legend.game.combat.hd.UserBattleReplacement;
import legend.game.combat.hd.UserFieldReplacement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Builds and verifies packages for calibrated imported characters. Battle packages of every playable character, and Dart field packages, can be selected for Play HD.
 */
final class StudioPackagePanel {
  private final PoseStudioView view;
  private final StudioRig rig;
  private final Path intakeDir;
  private final Path files;
  private final Path outputRoot;
  private final boolean battleReplacement;
  /** The character a battle package replaces, or null. */
  private final BattleCharacters.Entry battleCharacter;
  /** True for a field body of any character; {@link #fieldCharacter} says which. */
  private final boolean dartFieldReplacement;
  private final String fieldCharacter;
  private final boolean replaceable;
  private Path gameState;
  private Path lastPackage;
  /** The picked exports, always in {@link StudioCorrectionList#ordered} order. */
  private List<Path> savedExports = List.of();
  /** Files picked from outside the corrections folder stay listed after they are unticked. */
  private final java.util.Set<Path> otherFiles = new java.util.LinkedHashSet<>();
  private StudioCorrectionList.Scan scan = new StudioCorrectionList.Scan(List.of(), 0);
  private int scanGeneration;
  private String characterName = "the original character";

  final Label readiness = new Label();
  final Label blockers = new Label();
  final Label warnings = new Label();
  final Label location = new Label();
  final Label howTo = new Label();
  final Label status = new Label();
  final Button refresh = new Button("Check again");
  final Button build = new Button("Build Character Package");
  final Button validate = new Button("Validate the built package");
  final CheckBox includeCorrections = new CheckBox("Include my current corrections (only when compatible)");
  final Button chooseExports = new Button("Add Other File…");
  final Button selectCompatible = new Button("Select All Compatible");
  final Button clearSelection = new Button("Clear Selection");
  final Button refreshList = new Button("Refresh List");
  final VBox correctionRows = new VBox(6);
  final Label listNote = new Label();
  final Button chooseState = new Button("Choose Game Environment…");
  final Button activate = new Button("Activate Replacement");
  final Button disable = new Button("Disable Replacement (Roll Back)");
  final Button openPackage = new Button("Open Package Location");
  /** Bow characters only: which joints this model lacks, and the choice to leave the bow hand open. */
  final Label bowNote = new Label();
  final CheckBox openBowHand = new CheckBox("Keep the bow hand open");
  final ComboBox<String> stored = new ComboBox<>();
  final Label selection = new Label();
  final Label running = new Label();
  final Label exports = new Label();
  final Label environment = new Label();
  final Label builtStatus = new Label();
  final Label fallback = new Label();
  final Label correctionNotice = new Label();
  final Label weaponNote = new Label();
  final TextArea contents = new TextArea();
  final TextArea technical = new TextArea();

  StudioPackagePanel(final PoseStudioView view, final StudioRig rig) {
    this.view = view;
    this.rig = rig;
    this.intakeDir = StudioDiagnosticsStore.intakeDirOf(rig);
    this.files = StudioNativeReference.locateGameFiles();
    this.battleCharacter = rig.imported && rig.isBattleRig ? BattleCharacters.byId(rig.importedNativeCharacter) : null;
    this.battleReplacement = this.battleCharacter != null;
    this.fieldCharacter = rig.imported && !rig.isBattleRig && legend.game.combat.hd.FieldFamilyCatalog.forCharacter(rig.importedNativeCharacter) != null
      ? rig.importedNativeCharacter : null;
    this.dartFieldReplacement = this.fieldCharacter != null;
    this.replaceable = this.battleReplacement || this.dartFieldReplacement;
    this.gameState = this.replaceable ? configuredState() : null;
    final String override = System.getProperty("posestudio.packageRoot");
    this.outputRoot = override != null && !override.isBlank() ? Path.of(override)
      : StudioCharacterPackage.defaultRoot(BattleAssetCatalog.findWorkspaceRoot(view.saveDirForImport()));
  }

  VBox build() {
    this.characterName = StudioDisplayNames.characterName(this.profileName());
    final Label title = new Label(this.replaceable
      ? this.characterName.toUpperCase(java.util.Locale.ROOT) + (this.dartFieldReplacement ? " FIELD REPLACEMENT" : " BATTLE REPLACEMENT")
      : "CHARACTER PACKAGE (development)");
    title.setStyle("-fx-font-weight: bold; -fx-text-fill: #7a4b00;");
    final Label note = new Label(this.replaceable
      ? "Build a package, then activate it. The game uses it from the next Play HD launch."
      : "Builds a development package to replace " + this.profileName() + " in battle.");
    note.setWrapText(true);
    note.setStyle("-fx-font-size: 11px;");
    for(final Label l : List.of(this.readiness, this.blockers, this.warnings, this.location, this.howTo, this.status, this.weaponNote, this.selection, this.running, this.exports,
        this.environment, this.builtStatus, this.fallback, this.correctionNotice, this.listNote)) {
      l.setWrapText(true);
      l.setStyle("-fx-font-size: 11px;");
    }
    this.blockers.setStyle("-fx-font-size: 11px; -fx-text-fill: #a02020;");
    this.warnings.setStyle("-fx-font-size: 11px; -fx-text-fill: #8a5a00;");
    this.build.setMaxWidth(Double.MAX_VALUE);
    this.validate.setMaxWidth(Double.MAX_VALUE);
    this.refresh.setMaxWidth(Double.MAX_VALUE);
    this.build.setTooltip(PoseStudioView.tip("Checks that the calibration is current and free of technical defects, then writes the package folder shown below. Nothing else is changed."));
    this.refresh.setTooltip(PoseStudioView.tip("Runs the readiness checks again (after recalibrating, correcting or running diagnostics)."));
    this.validate.setTooltip(PoseStudioView.tip("Reopens the folder that was built and checks every file hash and the identity chain, as the game does."));
    this.includeCorrections.setTooltip(PoseStudioView.tip("Adds the corrections you made on the loaded animation. They are included only if they belong to this model and to that original animation."));
    this.weaponNote.setText(this.dartFieldReplacement
      ? "Scope: replaces " + legend.game.combat.hd.FieldFamilyCatalog.forCharacter(this.fieldCharacter).forms().size() + " supported field models of " + this.characterName
        + " (standing, armed and scene-specific). Any other field model keeps the game’s own. No weapon is packaged; the game supplies it."
      : this.battleCharacter == null ? "Weapon: none is packaged."
      : this.battleCharacter.weapon() == BattleCharacters.Weapon.FISTS ? "Weapon: " + this.characterName + " fights bare-handed."
      : "The game fits the active " + this.battleCharacter.weaponName() + " to this model. Install it separately from the Weapon tab.");
    this.contents.setEditable(false);
    this.contents.setPrefRowCount(6);
    this.contents.setStyle("-fx-font-family: monospace; -fx-font-size: 10px;");
    this.technical.setEditable(false);
    this.technical.setPrefRowCount(10);
    this.technical.setStyle("-fx-font-family: monospace; -fx-font-size: 10px;");
    this.refresh.setOnAction(e -> {
      this.refreshReadiness();
      if(this.replaceable) {
        this.refreshSelection();
      }
    });
    this.build.setOnAction(e -> this.buildNow());
    this.validate.setOnAction(e -> this.validateBuilt());
    this.includeCorrections.setOnAction(e -> {
      this.refreshReadiness();
      if(this.replaceable) {
        this.rescan();
      }
    });

    final VBox intermediate = new VBox(6, this.weaponNote, new Label("Package contents"), this.contents, this.validate);
    final VBox lifecycle = new VBox();
    if(this.replaceable) {
      this.build.setText("Build Replacement Package");
      this.includeCorrections.setText("Include Saved Corrections");
      this.includeCorrections.setTooltip(PoseStudioView.tip(this.keepsEarlierPackaging()
        ? "Use compatible saved .animcorr.json exports. With none selected, the open animation's current changes are included."
        : "Use compatible saved .animcorr.json exports. Current editor changes are excluded."));
      this.selectCompatible.setOnAction(e -> this.setSavedExports(this.scan.rows().stream().filter(StudioCorrectionList.Row::compatible).map(StudioCorrectionList.Row::file).toList()));
      this.clearSelection.setOnAction(e -> this.setSavedExports(List.of()));
      this.refreshList.setOnAction(e -> {
        this.rescan();
        this.refreshReadiness();
      });
      this.chooseExports.setTooltip(PoseStudioView.tip("Pick an export kept somewhere else. It is checked the same way as the listed ones."));
      this.exports.visibleProperty().bind(this.exports.textProperty().isNotEmpty());
      this.exports.managedProperty().bind(this.exports.visibleProperty());
      this.running.visibleProperty().bind(this.running.textProperty().isNotEmpty());
      this.running.managedProperty().bind(this.running.visibleProperty());
      this.chooseExports.setOnAction(e -> this.chooseSavedExports());
      this.chooseState.setOnAction(e -> this.chooseGameState());
      this.activate.setOnAction(e -> this.activateSelected());
      this.disable.setOnAction(e -> this.disableSelected());
      this.openPackage.setOnAction(e -> this.openLocation());
      this.stored.setPromptText("Choose a stored package");
      this.stored.setMaxWidth(Double.MAX_VALUE);
      this.stored.valueProperty().addListener((o, oldValue, value) -> {
        final boolean unavailable = value == null || this.gameState == null;
        this.activate.setDisable(unavailable);
        this.openPackage.setDisable(unavailable);
        this.lastPackage = unavailable ? null : this.gameState.resolve(UserBattleReplacement.DIRECTORY).resolve(value);
        this.refreshOpenBowHand();
      });
      this.activate.setDisable(true);
      this.openPackage.setDisable(true);
      this.stored.setCellFactory(list -> new PackageCell());
      this.stored.setButtonCell(new PackageCell());
      this.stored.setAccessibleText("Built packages");
      this.build.getStyleClass().add("primary-action");
      this.activate.getStyleClass().add("primary-action");
      this.chooseState.setTooltip(PoseStudioView.tip("The “state” folder of the game installation that Play HD launches. Packages are stored and activated there."));
      this.activate.setTooltip(PoseStudioView.tip("Makes the package chosen above the one the game loads at its next launch."));
      this.disable.setTooltip(PoseStudioView.tip("Stops using a replacement at the next launch. Built packages are kept and can be activated again."));
      for(final Button b : List.of(this.chooseState, this.chooseExports, this.activate, this.disable, this.openPackage)) {
        b.setMaxWidth(Double.MAX_VALUE);
      }
      final javafx.scene.control.ScrollPane rows = new javafx.scene.control.ScrollPane(this.correctionRows);
      rows.setFitToWidth(true);
      rows.setPrefViewportHeight(170);
      rows.setAccessibleText("Saved correction exports");
      this.correctionRows.setPadding(new Insets(4));
      final VBox picker = new VBox(4, new javafx.scene.layout.FlowPane(4, 4, this.selectCompatible, this.clearSelection, this.refreshList), rows, this.listNote, this.chooseExports);
      picker.visibleProperty().bind(this.includeCorrections.selectedProperty());
      picker.managedProperty().bind(picker.visibleProperty());
      this.fallback.setText("Without an active replacement the game draws its built-in " + this.characterName + " (HD in Play HD). Play Native always draws the original.");
      final boolean bow = this.battleCharacter != null && this.battleCharacter.isBow();
      final String note2 = bow ? BowSkeleton.check(this.rig.names).describe(this.characterName) : "";
      this.bowNote.setText(note2);
      this.bowNote.setWrapText(true);
      this.bowNote.setStyle("-fx-font-size: 11px; -fx-text-fill: #8a5a00;");
      this.bowNote.setVisible(!note2.isEmpty());
      this.bowNote.setManaged(!note2.isEmpty());
      this.openBowHand.setVisible(bow);
      this.openBowHand.setManaged(bow);
      this.openBowHand.setWrapText(true);
      this.openBowHand.setTooltip(PoseStudioView.tip("On by default when bow hand finger joints are missing. A change applies to every imported model of this character from the next Play HD launch. Needs a v0.3.3 or newer game runtime."));
      this.openBowHand.setOnAction(e -> this.saveOpenBowHand());
      lifecycle.setSpacing(6);
      lifecycle.getChildren().addAll(
        heading("Game environment"), this.environment, this.chooseState,
        heading("Status"), this.builtStatus, this.selection, this.running, this.fallback,
        heading("1 · Build"), this.readiness, this.blockers, this.includeCorrections, picker, this.exports, this.correctionNotice, this.build,
        heading("2 · Activate"), this.bowNote, this.stored, this.activate, this.disable, this.openPackage, this.openBowHand, this.status,
        heading("3 · Play"), this.howTo);
      intermediate.getChildren().addFirst(this.warnings);
      this.refreshSelection();
    } else {
      intermediate.getChildren().addFirst(this.includeCorrections);
      lifecycle.getChildren().addAll(this.build, this.howTo);
    }
    final VBox advanced = new VBox(4, new Label("Manifest, fingerprints and exact asset paths:"), this.technical);
    this.view.tagForImport(intermediate, ExperienceMode.INTERMEDIATE, "package.details");
    this.view.tagForImport(advanced, ExperienceMode.ADVANCED, "package.technical");
    this.view.addModeRule(this::refreshTechnical);
    final VBox box = new VBox(8, title, note);
    if(!this.replaceable) {
      box.getChildren().addAll(this.readiness, this.blockers, this.warnings, this.status);
    }
    box.getChildren().addAll(lifecycle, this.refresh, this.location, intermediate, advanced);
    if(this.replaceable) {
      this.refreshOnWindowFocus(box);
    }
    box.setPadding(new Insets(8));
    if(this.intakeDir == null) {
      this.build.setDisable(true);
      this.status.setText("Packages need a calibrated imported character with its saved folder.");
    } else {
      this.refreshReadiness();
    }
    this.refreshHowTo();
    return box;
  }

  private static Label heading(final String text) {
    final Label label = new Label(text);
    label.getStyleClass().add("section-heading");
    return label;
  }

  /** A stored package by its readable name; the technical folder name stays in the tooltip. */
  private final class PackageCell extends javafx.scene.control.ListCell<String> {
    @Override
    protected void updateItem(final String item, final boolean empty) {
      super.updateItem(item, empty);
      if(empty || item == null || StudioPackagePanel.this.gameState == null) {
        this.setText(empty || item == null ? StudioPackagePanel.this.stored.getPromptText() : item);
        this.setTooltip(null);
      } else {
        this.setText(StudioPackagePanel.this.label(item));
        this.setTooltip(PoseStudioView.tip(item));
      }
    }
  }

  private String label(final String packageId) {
    return StudioDisplayNames.packageLabel(this.gameState.resolve(UserBattleReplacement.DIRECTORY).resolve(packageId));
  }

  /** Looks at the game environment again when the user comes back to Studio, for example from the game or a launcher. */
  private void refreshOnWindowFocus(final VBox box) {
    final javafx.beans.value.ChangeListener<Boolean> focus = (o, was, focused) -> {
      if(focused && box.getScene() != null) {
        this.refreshSelection();
      }
    };
    box.sceneProperty().addListener((o, oldScene, scene) -> {
      if(oldScene != null && oldScene.getWindow() != null) {
        oldScene.getWindow().focusedProperty().removeListener(focus);
      }
      if(scene != null) {
        if(scene.getWindow() != null) {
          scene.getWindow().focusedProperty().addListener(focus);
        }
        scene.windowProperty().addListener((w, oldWindow, window) -> {
          if(oldWindow != null) {
            oldWindow.focusedProperty().removeListener(focus);
          }
          if(window != null) {
            window.focusedProperty().addListener(focus);
          }
        });
      }
    });
  }

  /** The tab was opened: show the environment as it is now. */
  void shown() {
    if(this.replaceable) {
      this.refreshSelection();
      this.rescan();
    }
  }

  /** Reads and checks the exports away from the UI thread; only the newest result is shown. */
  private void rescan() {
    if(this.intakeDir == null) {
      return;
    }
    final int generation = ++this.scanGeneration;
    final Path dir = PoseStudioView.configuredCorrectionsDir();
    final List<Path> listed = new ArrayList<>(this.otherFiles);
    listed.addAll(this.savedExports);
    this.listNote.setText("Checking saved exports…");
    final Thread worker = new Thread(() -> {
      try {
        final var result = StudioCorrectionList.scan(dir, listed, this.intakeDir, this.files, this.dartFieldReplacement);
        javafx.application.Platform.runLater(() -> {
          if(generation == this.scanGeneration) {
            this.showScan(result);
          }
        });
      } catch(final IOException | RuntimeException e) {
        javafx.application.Platform.runLater(() -> {
          if(generation == this.scanGeneration) {
            this.listNote.setText("Could not read the saved exports. " + e.getMessage());
          }
        });
      }
    }, "correction-list");
    worker.setDaemon(true);
    worker.start();
  }

  /** The same scan on the calling thread, for tests. */
  void rescanNow() throws IOException {
    this.scanGeneration++;
    final List<Path> listed = new ArrayList<>(this.otherFiles);
    listed.addAll(this.savedExports);
    this.showScan(StudioCorrectionList.scan(PoseStudioView.configuredCorrectionsDir(), listed, this.intakeDir, this.files, this.dartFieldReplacement));
  }

  private void showScan(final StudioCorrectionList.Scan result) {
    this.scan = result;
    this.showRows();
    this.refreshCorrectionNotice();
  }

  private void showRows() {
    this.correctionRows.getChildren().clear();
    for(final var row : this.scan.rows()) {
      final boolean picked = this.savedExports.contains(row.file());
      final CheckBox box = new CheckBox(row.describe(this.dartFieldReplacement));
      box.setWrapText(true);
      box.setStyle("-fx-font-size: 11px;");
      box.setMaxWidth(Double.MAX_VALUE);
      box.setSelected(picked);
      // an incompatible export cannot be picked, but one that was picked can always be removed
      box.setDisable(!row.compatible() && !picked);
      box.setTooltip(PoseStudioView.tip(row.file().toString()));
      box.setOnAction(e -> {
        final List<Path> next = new ArrayList<>(this.savedExports);
        if(box.isSelected()) {
          next.add(row.file());
        } else {
          next.remove(row.file());
        }
        this.setSavedExports(next);
      });
      this.correctionRows.getChildren().add(box);
    }
    final int others = this.scan.others();
    final String hidden = others == 0 ? "" : (others == 1 ? " 1 export" : " " + others + " exports") + " for other characters or the other game mode not listed.";
    this.listNote.setText((this.scan.rows().isEmpty() ? "No saved exports for this character yet. Use Export for the Game on an animation." : "") + hidden);
    this.selectCompatible.setDisable(this.scan.rows().stream().noneMatch(StudioCorrectionList.Row::compatible));
    this.clearSelection.setDisable(this.savedExports.isEmpty());
  }

  /** Says when a compatible saved export exists but would not be part of the next build. */
  private void refreshCorrectionNotice() {
    final int found = (int)this.scan.rows().stream()
      .filter(r -> r.compatible() && !(this.includeCorrections.isSelected() && this.savedExports.contains(r.file()))).count();
    this.correctionNotice.setText(found == 0 ? "" : (found == 1 ? "1 saved correction export for this character is" : found + " saved correction exports for this character are")
      + " not included. Tick Include Saved Corrections and select " + (found == 1 ? "it" : "them") + " to put " + (found == 1 ? "it" : "them") + " in the package.");
    this.correctionNotice.setStyle("-fx-font-size: 11px; -fx-text-fill: #8a5a00;");
    this.correctionNotice.setManaged(found > 0);
    this.correctionNotice.setVisible(found > 0);
  }

  private String weightsLine() {
    try {
      final var profile = StudioCharacterProfile.read(this.intakeDir);
      return profile == null ? "" : "\nSkin weights: " + StudioDisplayNames.weightMode(profile.repairMode);
    } catch(final IOException | RuntimeException e) {
      return "";
    }
  }

  private String profileName() {
    try {
      final var in = StudioCharacterIntake.open(this.intakeDir);
      final var np = StudioNativeProfiles.byId(in.profileId);
      return np == null ? in.profileId : np.displayName();
    } catch(final IOException | RuntimeException e) {
      return "the original character";
    }
  }

  /** The eight besides Dart could always build, with the open animation's changes, before they could be activated from here. Both stay. */
  private boolean keepsEarlierPackaging() {
    return this.battleReplacement && this.battleCharacter.charId() != 0;
  }

  /** No game environment: those eight still build into the output folder, for the developer launch option. */
  private boolean buildsWithoutEnvironment() {
    return this.keepsEarlierPackaging() && this.gameState == null;
  }

  /**
   * The corrections of the loaded animation as package corrections (empty when there are none or the choice is off).
   * A build passes {@code fromDisk} so every file is read and checked again; the on-screen checks may reuse the list's result.
   */
  private List<StudioCharacterPackage.Correction> corrections(final boolean fromDisk) throws IOException {
    final List<StudioCharacterPackage.Correction> out = new ArrayList<>();
    if(this.replaceable && !(this.keepsEarlierPackaging() && this.savedExports.isEmpty())) {
      if(this.includeCorrections.isSelected()) {
        for(final Path file : this.savedExports) {
          final var known = fromDisk ? null : this.scan.rows().stream().filter(r -> r.compatible() && r.file().equals(file)).findFirst().orElse(null);
          try {
            out.add(known != null ? known.correction() : this.dartFieldReplacement
              ? StudioCharacterPackage.savedDartFieldCorrection(this.intakeDir, this.files, file)
              : StudioCharacterPackage.savedDartCorrection(this.intakeDir, this.files, file));
          } catch(final IOException | RuntimeException e) {
            throw new IOException(file.getFileName() + " — " + e.getMessage(), e);
          }
        }
        final List<String> conflicts = StudioCorrectionList.conflicts(out);
        if(!conflicts.isEmpty()) {
          throw new IOException(String.join("\n", conflicts));
        }
      }
      return out;
    }
    if(this.includeCorrections.isSelected() && this.view.clip() != null && !this.view.correctionLayer().keyframes.isEmpty()) {
      final var clip = this.view.clip();
      final String name = (clip.additionId.isEmpty() ? "clip" : clip.additionId) + "-" + clip.slot;
      out.add(new StudioCharacterPackage.Correction(name, StudioProjectIO.buildCorrectionPackage(this.rig, clip, this.view.correctionLayer(), null, this.view.scopeForPackage())));
    }
    return out;
  }

  void refreshReadiness() {
    if(this.intakeDir == null) {
      return;
    }
    final List<StudioCharacterPackage.Correction> selected;
    try {
      selected = this.corrections(false);
    } catch(final IOException | IllegalStateException e) {
      this.readiness.setText("A correction could not be included.");
      this.blockers.setText(e.getMessage());
      this.blockers.setManaged(true);
      this.blockers.setVisible(true);
      this.warnings.setManaged(false);
      this.warnings.setVisible(false);
      this.build.setDisable(true);
      return;
    }
    final var check = StudioCharacterPackage.readiness(this.intakeDir, this.files, selected);
    this.readiness.setText((check.ok() ? "Ready to build: " + check.passed().size() + " checks passed." : "Not ready: the package cannot be built yet.") + this.weightsLine());
    this.blockers.setText(check.blockers().isEmpty() ? "" : "Must be fixed first:\n- " + String.join("\n- ", check.blockers()));
    this.blockers.setManaged(!check.blockers().isEmpty());
    this.blockers.setVisible(!check.blockers().isEmpty());
    this.warnings.setText(check.warnings().isEmpty() ? "" : "Worth knowing (these do not stop the build):\n- " + String.join("\n- ", check.warnings().stream().map(StudioPackagePanel::onScreen).toList()));
    this.warnings.setManaged(!check.warnings().isEmpty());
    this.warnings.setVisible(!check.warnings().isEmpty());
    this.build.setDisable(!check.ok() || this.replaceable && this.gameState == null && !this.buildsWithoutEnvironment());
    this.location.setText(this.replaceable && !this.buildsWithoutEnvironment()
      ? this.gameState == null ? "Choose the game environment before building." : "Package store: " + this.gameState.resolve(UserBattleReplacement.DIRECTORY)
      : "Output folder: " + this.outputRoot + (this.replaceable ? System.lineSeparator() + "Choose the game environment to activate packages from here." : ""));
    this.refreshContents(selected);
    this.refreshTechnical();
  }

  /** Calmer wording for the two diagnostics notes. The package records the originals; definite defects are blockers, not notes. */
  static String onScreen(final String warning) {
    if(warning.startsWith("No animation diagnostics have been run")) {
      return "Optional: animation diagnostics have not been run for this calibration. The Diagnostics tab can point out frames worth checking.";
    }
    final int heuristic = warning.indexOf(" heuristic diagnostic warning(s)");
    if(heuristic > 0) {
      return warning.substring(0, heuristic) + " frame(s) or point(s) in the saved diagnostic reports are worth a look. These are estimates, not defects.";
    }
    return warning;
  }

  private void refreshContents(final List<StudioCharacterPackage.Correction> selected) {
    final StringBuilder sb = new StringBuilder();
    sb.append("package.json              identity, replaced character, fingerprints, file hashes, validation\n");
    sb.append("payload/manifest.json     engine payload manifest\npayload/bind.json         bind data (calibrated skeleton)\npayload/mesh.trls         geometry\n");
    sb.append("payload/native-weights.bin skin weights\npayload/basecolor.png     texture\npayload/weight-derivative.json  every weight edit and its provenance\n");
    sb.append("corrections/              ").append(selected.isEmpty() ? "none" : selected.size() + " saved export(s)").append('\n');
    sb.append("README-PACKAGE.txt        how to test and disable\n");
    sb.append("Not included: the original GLB, any original game file, any weapon.");
    this.contents.setText(sb.toString());
  }

  private void refreshHowTo() {
    if(this.dartFieldReplacement) {
      this.howTo.setText("Restart Play HD after activating or disabling. The game log names each field replacement draw and its native model.");
      return;
    }
    if(this.replaceable && !this.buildsWithoutEnvironment()) {
      this.howTo.setText("Restart Play HD after activating or disabling. The game log confirms the first replacement draw. Correction files placed directly in the environment’s corrections folder are applied by the game even when they are not in a package.");
      return;
    }
    final String pkg = this.lastPackage != null ? this.lastPackage.toString() : "<the package folder>";
    this.howTo.setText("To test it: start the development game with  -Dimported.battle.package=\"" + pkg + "\"  (engine\\Severed-Chains\\tools\\hdbattle\\Run-ImportedPackage.ps1 -Package \"" + pkg
      + "\" does it for the automatic battle test).\nTo disable it: start the game without that option. The original character is back at once; no file has to be restored and nothing has to be recompiled.");
  }

  private static Path statePreference() {
    return ExperienceMode.prefsPath().toAbsolutePath().resolveSibling("game-replacement-state.txt");
  }

  static Path configuredState() {
    try {
      final Path preference = statePreference();
      final Path corrections = PoseStudioView.configuredCorrectionsDir();
      // A remembered or corrections-derived folder that is gone or no longer a game state does not stop the search.
      Path state = Files.isRegularFile(preference) ? StudioCompanion.usable(Path.of(Files.readString(preference).strip())) : null;
      if(state == null && corrections != null && "corrections".equals(corrections.getFileName().toString())) {
        state = StudioCompanion.usable(corrections.getParent());
      }
      return state != null ? state : StudioCompanion.detectState();
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** Keeps the user's choice of game environment after the game's own marker check accepts it. */
  static void rememberState(final Path state) throws IOException {
    final Path root = UserBattleReplacement.root(state);
    AuthoringFile.requireUserDestination(root.resolve(UserBattleReplacement.SELECTION));
    final Path preference = statePreference();
    AuthoringFile.save(preference, AuthoringFile.read(preference).revision(), state.toString().getBytes(StandardCharsets.UTF_8), bytes -> { });
  }

  private void chooseGameState() {
    final DirectoryChooser chooser = new DirectoryChooser();
    chooser.setTitle("Choose the game environment (the “state” folder used by Play HD)");
    if(this.gameState != null && Files.isDirectory(this.gameState)) {
      chooser.setInitialDirectory(this.gameState.toFile());
    }
    final var chosen = chooser.showDialog(this.chooseState.getScene().getWindow());
    if(chosen != null) {
      try {
        final Path state = StudioCompanion.stateOf(chosen.toPath().toAbsolutePath().normalize());
        rememberState(state);
        this.gameState = state;
        this.stored.setValue(null);
        this.status.setText("");
        this.refreshSelection();
        this.refreshReadiness();
        this.refreshHowTo();
      } catch(final IOException | RuntimeException e) {
        this.status.setText("Could not use this game environment. " + e.getMessage());
      }
    }
  }

  private void chooseSavedExports() {
    final FileChooser chooser = new FileChooser();
    chooser.setTitle(this.dartFieldReplacement ? "Add saved field correction exports" : "Add saved battle correction exports");
    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Game corrections (*.animcorr.json)", "*.animcorr.json"));
    final Path corrections = PoseStudioView.configuredCorrectionsDir();
    if(corrections != null && Files.isDirectory(corrections)) {
      chooser.setInitialDirectory(corrections.toFile());
    }
    final var chosen = chooser.showOpenMultipleDialog(this.chooseExports.getScene().getWindow());
    if(chosen != null) {
      this.addOtherFiles(chosen.stream().map(java.io.File::toPath).toList());
    }
  }

  /** Adds files from anywhere to the selection; they go through the same checks as listed exports. */
  void addOtherFiles(final List<Path> files) {
    final List<Path> added = StudioCorrectionList.ordered(files);
    this.otherFiles.addAll(added);
    final List<Path> next = new ArrayList<>(this.savedExports);
    next.addAll(added);
    this.setSavedExports(next);
    this.rescan();
  }

  void setSavedExports(final List<Path> files) {
    this.savedExports = StudioCorrectionList.ordered(files);
    this.exports.setText(this.savedExports.isEmpty() ? "" : "Selected (" + this.savedExports.size() + "):\n"
      + String.join("\n", this.savedExports.stream().map(p -> p.getFileName().toString()).toList()));
    this.refreshReadiness();
    if(this.replaceable) {
      this.showRows();
      this.refreshCorrectionNotice();
    }
  }

  private void refreshSelection() {
    this.disable.setDisable(true);
    this.stored.setDisable(this.gameState == null);
    this.refreshOpenBowHand();
    if(this.gameState == null) {
      this.environment.setText("Not chosen. Choose the “state” folder of the game that Play HD launches.");
      this.builtStatus.setText("Built: choose a game environment first.");
      this.selection.setText("Active at next launch: unknown until a game environment is chosen.");
      this.refreshRunning();
      return;
    }
    final String versionNote = StudioCompanion.versionNote(this.gameState);
    this.environment.setText(this.gameState + (versionNote.isEmpty() ? "" : "\n" + versionNote));
    try {
      final Path root = UserBattleReplacement.root(this.gameState);
      final String previous = this.stored.getValue();
      this.stored.getItems().setAll(this.dartFieldReplacement
        ? StudioFieldReplacement.stored(this.gameState, this.fieldCharacter)
        : StudioBattleReplacement.stored(this.gameState, this.battleCharacter.id()));
      this.stored.setValue(this.stored.getItems().contains(previous) ? previous : null);
      final int count = this.stored.getItems().size();
      this.builtStatus.setText("Built: " + (count == 0 ? "no package yet." : count == 1 ? "1 package in this environment." : count + " packages in this environment."));
      final String selectionFile = this.dartFieldReplacement ? UserFieldReplacement.selectionName(this.fieldCharacter) :UserBattleReplacement.selectionName(this.battleCharacter.id());
      this.disable.setDisable(!AssetPublication.exists(root.resolve(selectionFile)));
      final var selected = this.dartFieldReplacement
        ? UserFieldReplacement.selected(this.gameState, this.fieldCharacter)
        : UserBattleReplacement.selected(this.gameState, this.battleCharacter.id());
      if(selected == null) {
        this.selection.setText("Active at next launch: none.");
      } else {
        this.selection.setText("Active at next launch: " + this.label(selected.packageId()) + "\n" + selected.packageId());
        if(this.stored.getValue() == null) {
          this.stored.setValue(selected.packageId());
        }
      }
    } catch(final IOException | RuntimeException e) {
      this.selection.setText("Active at next launch: none. The selected package failed verification. " + e.getMessage());
    }
    this.refreshOpenBowHand();
    this.refreshRunning();
  }

  /** Called every few seconds while the tab is on screen. */
  void poll() {
    if(this.replaceable) {
      this.refreshRunning();
    }
  }

  /**
   * What a running game has actually drawn. The report is only true while that game process lives, so the text is always
   * replaced, from one validated read of the draw record.
   */
  private void refreshRunning() {
    String text = "Drawing in a running game: not confirmed (no game running, or it has not drawn a replacement yet).";
    if(this.gameState != null) {
      try {
        final String observed = this.dartFieldReplacement
          ? UserFieldReplacement.running(this.gameState, this.fieldCharacter)
          : UserBattleReplacement.running(this.gameState, this.battleCharacter.id());
        if(observed != null) {
          text = "Drawing in a running game: confirmed for " + this.label(observed) + "\n" + observed;
        }
      } catch(final IOException | RuntimeException e) {
        text = "Drawing in a running game: could not read the game’s draw record.";
      }
    }
    this.running.setText(text);
  }

  private void activateSelected() {
    final String chosen = this.stored.getValue();
    try {
      if(this.dartFieldReplacement) {
        StudioFieldReplacement.activate(this.gameState, chosen, this.fieldCharacter);
      } else {
        StudioBattleReplacement.activate(this.gameState, chosen, this.battleCharacter.id());
      }
      this.refreshSelection();
      this.report("Replacement activated: " + this.label(chosen) + ". Restart Play HD to use it.");
    } catch(final IOException | RuntimeException e) {
      this.report("Activation rejected. The previous selection was kept. " + e.getMessage());
    }
  }

  private void disableSelected() {
    try {
      if(this.dartFieldReplacement) {
        StudioFieldReplacement.disable(this.gameState, this.fieldCharacter);
      } else {
        StudioBattleReplacement.disable(this.gameState, this.battleCharacter.id());
      }
      this.refreshSelection();
      this.report("Replacement disabled (rolled back). Restart Play HD; the game then draws its built-in " + this.characterName + " again.");
    } catch(final IOException | RuntimeException e) {
      this.report("Could not disable the replacement. " + e.getMessage());
    }
  }

  private void saveOpenBowHand() {
    try {
      final boolean open = this.openBowHand.isSelected();
      // Choosing the selected model's own default stores nothing, so other models keep theirs.
      final Boolean byDefault = this.selectedBowDefault();
      StudioBattleReplacement.setBowHandChoice(this.gameState, this.battleCharacter.id(), byDefault != null && open == byDefault ? null : open);
      this.report("Bow hand: " + (this.openBowHand.isSelected() ? "open" : "fingers curled") + ". Restart Play HD to use it.");
    } catch(final IOException | RuntimeException e) {
      this.report("Could not save the bow hand setting. " + e.getMessage());
      this.refreshSelection();
    }
  }

  private Boolean selectedBowDefault() {
    final String chosen = this.stored.getValue();
    return this.gameState == null || chosen == null ? null : StudioBattleReplacement.bowOpenByDefault(this.gameState, chosen, this.battleCharacter.id());
  }

  /** The checkbox shows the chosen environment's setting, else the default of the package selected in the list. */
  private void refreshOpenBowHand() {
    if(this.battleCharacter == null || !this.battleCharacter.isBow()) {
      return;
    }
    try {
      final Boolean choice = this.gameState == null ? null : StudioBattleReplacement.bowHandChoice(this.gameState, this.battleCharacter.id());
      final Boolean byDefault = choice != null ? null : this.selectedBowDefault();
      this.openBowHand.setSelected(choice != null ? choice : byDefault != null && byDefault);
      // With neither a stored choice nor a readable package there is no default to show.
      this.openBowHand.setDisable(this.gameState == null || choice == null && byDefault == null);
    } catch(final IOException | RuntimeException e) {
      this.openBowHand.setSelected(false);
      this.openBowHand.setDisable(true);
    }
  }

  /** Shows a result next to the buttons and in the editor's status line. */
  private void report(final String text) {
    this.status.setText(text);
    this.view.say(text);
  }

  private void openLocation() {
    try {
      final Path root = UserBattleReplacement.root(this.gameState);
      final var pkg = this.dartFieldReplacement
        ? UserFieldReplacement.verify(root, this.stored.getValue(), this.fieldCharacter)
        : UserBattleReplacement.verify(root, this.stored.getValue(), this.battleCharacter.id());
      java.awt.Desktop.getDesktop().open(pkg.root().toFile());
    } catch(final IOException | RuntimeException e) {
      this.status.setText("Could not open the package folder. " + e.getMessage());
    }
  }

  private void refreshTechnical() {
    final StringBuilder sb = new StringBuilder();
    try {
      if(this.intakeDir != null) {
        final var prof = StudioCharacterProfile.read(this.intakeDir);
        if(prof != null) {
          sb.append("identity ").append(prof.identity()).append("\nsource ").append(prof.sourceSha256).append("\nrig ").append(prof.rigFingerprint).append("\nmapping ").append(prof.mappingFingerprint)
            .append("\nnative ").append(prof.nativeProfileIdentity).append("\ncalibration ").append(prof.calibrationVersion).append(", weights ").append(StudioDisplayNames.weightMode(prof.repairMode)).append(", repair ").append(prof.repairMode).append(prof.tornSkinRepairApplied ? " (applied)" : "").append('\n');
        }
      }
      if(this.lastPackage != null && Files.isRegularFile(this.lastPackage.resolve("package.json"))
          && (!this.replaceable || StudioCharacterPackage.validatePackage(this.lastPackage).ok())) {
        sb.append("\npackage folder ").append(this.lastPackage).append('\n');
        try(Stream<Path> s = Files.walk(this.lastPackage)) {
          s.filter(Files::isRegularFile).sorted().forEach(p -> sb.append("  ").append(this.lastPackage.relativize(p)).append("  ").append(p.toFile().length()).append(" bytes\n"));
        }
        sb.append('\n').append(Files.readString(this.lastPackage.resolve("package.json"), StandardCharsets.UTF_8));
      } else {
        sb.append("\nNo package built yet in this session.");
      }
    } catch(final IOException e) {
      sb.append("\n").append(e.getMessage());
    }
    this.technical.setText(sb.toString());
  }

  /** Builds the package. Returns the result, or null when it was rejected or cancelled (the reason is in the status line). */
  StudioCharacterPackage.Built buildNow() {
    if(this.intakeDir == null) {
      return null;
    }
    try {
      final var corrections = this.corrections(true);
      final var probe = StudioCharacterPackage.readiness(this.intakeDir, this.files, corrections);
      if(!probe.ok()) {
        this.status.setText("Not built: " + String.join(" ", probe.blockers()));
        return null;
      }
      if(this.replaceable && !this.buildsWithoutEnvironment()) {
        if(this.gameState == null) {
          throw new IOException("Choose the game environment first.");
        }
        final Path root = UserBattleReplacement.root(this.gameState);
        return this.finish(StudioCharacterPackage.build(this.intakeDir, this.files, root, corrections, false));
      }
      try {
        return this.finish(StudioCharacterPackage.build(this.intakeDir, this.files, this.outputRoot, corrections, false));
      } catch(final StudioCharacterPackage.ReplacementRequired e) {
        final Alert ask = new Alert(Alert.AlertType.CONFIRMATION, e.getMessage() + "\n\nReplace the existing package folder with the new one?", ButtonType.YES, ButtonType.NO);
        ask.setHeaderText("A different package with this name exists");
        if(ask.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) {
          this.status.setText("Not built: a different package already exists and was kept.");
          return null;
        }
        return this.finish(StudioCharacterPackage.build(this.intakeDir, this.files, this.outputRoot, corrections, true, e));
      }
    } catch(final IOException | RuntimeException e) {
      this.status.setText("Not built: " + e.getMessage());
      return null;
    }
  }

  private StudioCharacterPackage.Built finish(final StudioCharacterPackage.Built b) {
    this.lastPackage = b.dir();
    final String verb = b.alreadyExisted() ? "Verified existing package: " : "Package built and verified: ";
    if(this.replaceable && !this.buildsWithoutEnvironment()) {
      this.refreshSelection();
      this.stored.setValue(b.dir().getFileName().toString());
      this.report(verb + StudioDisplayNames.packageLabel(b.dir()) + ". It is not active until you press Activate Replacement.\n" + b.dir());
    } else {
      this.status.setText(verb + b.dir());
    }
    this.refreshHowTo();
    this.refreshTechnical();
    return b;
  }

  void validateBuilt() {
    if(this.lastPackage == null) {
      this.status.setText("Build a package first.");
      return;
    }
    final var c = StudioCharacterPackage.validatePackage(this.lastPackage);
    final String stale = StudioCharacterPackage.staleReason(this.lastPackage, this.intakeDir);
    this.status.setText(c.ok() ? "The package validates: " + c.passed().get(0) + (stale == null ? "" : "\nBut it is stale: " + stale) : "The package is NOT valid:\n- " + String.join("\n- ", c.blockers()));
  }

  Path lastPackage() {
    return this.lastPackage;
  }

  static List<String> controlNames() {
    return List.of("package.details", "package.technical");
  }
}
