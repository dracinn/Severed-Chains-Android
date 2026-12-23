package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** The native animation library in the existing Imported inspector. */
final class ImportedCharacterPanel {
  private static final String NO_PREVIOUS_VERSION = "No previous version linked";
  private final PoseStudioView view;
  private final StudioRig rig;
  private final StudioNativeProfiles.Profile profile;
  private final Path files;
  private List<StudioNativeClips.ClipSpec> inventory = List.of();
  private final java.util.Map<Path, String> fingerprints = new java.util.HashMap<>();
  final ComboBox<String> groupBox = new ComboBox<>();
  final ComboBox<StudioNativeClips.ClipSpec> clipBox = new ComboBox<>();
  final Button coverage = new Button("Write field coverage report");
  final Label status = new Label();
  final Label activeClip = new Label();
  final Button play = new Button("Apply Native Animation");
  final Button associateAll = new Button("Associate All");
  final Label associationStatus = new Label();
  final Label selectedStatus = new Label();
  private StudioBusy busy;

  ImportedCharacterPanel(final PoseStudioView view, final StudioRig rig) {
    this.view = view;
    this.rig = rig;
    StudioNativeProfiles.Profile p = null;
    try {
      final JsonObject man = JsonParser.parseString(Files.readString(rig.rigDir.resolve("manifest.json"), StandardCharsets.UTF_8)).getAsJsonObject();
      p = StudioNativeProfiles.byId(man.get("character").getAsString());
    } catch(final IOException | RuntimeException e) {
      // the panel then explains that the character it replaces is unknown
    }
    this.profile = p;
    this.files = StudioNativeReference.locateGameFiles();
  }

  VBox build() {
    final Label identity = new Label("Imported model: " + this.rig.importedId
      + "\nAssigned native motion source: " + (this.profile != null ? this.profile.displayName() : "Unknown"));
    identity.setWrapText(true);
    identity.setStyle("-fx-font-weight: bold; -fx-text-fill: #7a4b00;");
    final Label animHeading = new Label("Native Animation Library");
    animHeading.setStyle("-fx-font-weight: bold;");
    final Label how = new Label("Original game animation (choose one to see the game's movement on your model; this changes nothing in the game)");
    how.setWrapText(true);
    how.setLabelFor(this.clipBox);
    this.clipBox.setAccessibleText("Original game animation");
    this.clipBox.setPromptText("Choose an original animation");
    this.clipBox.setMaxWidth(Double.MAX_VALUE);
    if(this.profile != null && this.files != null) {
      this.inventory = List.copyOf(StudioNativeClips.library(this.profile, this.files));
    }
    this.clipBox.getItems().setAll(this.inventory);
    this.clipBox.setConverter(new javafx.util.StringConverter<>() {
      @Override
      public String toString(final StudioNativeClips.ClipSpec c) {
        return c == null ? "" : ImportedCharacterPanel.this.supportsAssociations() ? c.resource() + " · " + c.label() : c.label();
      }

      @Override
      public StudioNativeClips.ClipSpec fromString(final String s) {
        return null;
      }
    });
    this.play.setMaxWidth(Double.MAX_VALUE);
    this.play.setTooltip(PoseStudioView.tip(this.supportsAssociations()
      ? "Associate the selected native animation with this calibration and open it on the timeline."
      : "Open the selected native animation on the timeline."));
    this.play.setOnAction(e -> this.playSelectedAsync());
    this.associateAll.setOnAction(e -> this.associateAllAsync());
    this.status.setWrapText(true);
    this.status.setStyle("-fx-font-size: 11px;");
    this.activeClip.setWrapText(true);
    this.activeClip.setId("imported.active-clip");
    final Button diagnostics = new Button("Open Diagnostics");
    diagnostics.setOnAction(e -> this.view.selectInspectorTab(PoseStudioView.InspectorTab.DIAGNOSTICS));
    this.status.setMaxWidth(Double.MAX_VALUE);
    final VBox animGroup = new VBox(6, animHeading, this.activeClip, how, this.clipBox, this.play, this.status);
    this.busy = new StudioBusy(this.status, animGroup);
    this.play.disableProperty().bind(this.clipBox.valueProperty().isNull().or(this.busy.busy));
    this.associateAll.disableProperty().bind(this.busy.busy.or(new javafx.beans.property.SimpleBooleanProperty(this.inventory.isEmpty())));
    if(this.supportsAssociations()) {
      this.groupBox.setAccessibleText("Native animation group");
      this.groupBox.setMaxWidth(Double.MAX_VALUE);
      this.groupBox.getItems().setAll(this.inventory.stream().map(StudioNativeClips.ClipSpec::group).distinct().toList());
      this.groupBox.valueProperty().addListener((obs, old, group) -> this.clipBox.getItems().setAll(this.inventory.stream()
        .filter(spec -> spec.group().equals(group)).toList()));
      this.groupBox.getSelectionModel().selectFirst();
      this.selectedStatus.setWrapText(true);
      this.clipBox.valueProperty().addListener((obs, old, spec) -> this.refreshSelected());
      animGroup.getChildren().add(2, this.groupBox);
      animGroup.getChildren().addAll(this.selectedStatus, this.associateAll, this.associationStatus);
      if(this.fieldFamily() != null) {
        this.coverage.setId("imported.field-coverage");
        this.coverage.setTooltip(PoseStudioView.tip("Writes a list of every native field model and animation: what is linked, what was looked at or corrected, and what cannot be used."));
        this.coverage.setOnAction(e -> this.writeCoverageAsync());
        this.coverage.disableProperty().bind(this.busy.busy);
        animGroup.getChildren().add(this.coverage);
      }
      this.refreshAssociations();
    }
    this.syncClip(this.view.clip());
    final VBox box = new VBox(8, identity, animGroup, diagnostics, this.profileBox());
    box.setPadding(new Insets(8));
    return box;
  }

  /** Uses verified native identity after the editor has successfully installed its clip. */
  void syncClip(final StudioClip clip) {
    this.status.setText("");
    final StudioNativeClips.ClipSpec match = this.match(clip);
    if(match == null) {
      this.clipBox.getSelectionModel().clearSelection();
      this.clipBox.setValue(null);
    } else {
      if(this.supportsAssociations()) {
        this.groupBox.setValue(match.group());
      }
      this.clipBox.getSelectionModel().select(match);
      this.record(match, StudioClipAssociations.State.PREVIEWED);
    }
    this.activeClip.setText(this.clipStatus(clip, match));
    if(this.optimizerPanel != null) {
      this.optimizerPanel.clipChanged();
    }
  }

  private String clipStatus(final StudioClip clip, final StudioNativeClips.ClipSpec match) {
    if(this.profile == null) {
      return "The original character identity is missing from this profile.";
    }
    if(this.files == null) {
      return "The extracted game files are required to identify and load original animations.";
    }
    if(this.inventory.isEmpty()) {
      return "No compatible animations found in the configured game files.";
    }
    if(clip == null) {
      return "No animation open. Choose an original animation or use File to open a clip or project.";
    }
    if(match == null) {
      return "The open clip could not be linked to this profile’s animation list. Editor use is available within its existing compatibility limits.";
    }
    return "Open animation: " + match.label() + (clip.isProduction() ? " · Production reference" : " · Native reference");
  }

  private StudioNativeClips.ClipSpec match(final StudioClip clip) {
    final boolean expectedBattle = !StudioNativeProfiles.isField(this.profile);
    if(clip == null || this.profile == null || clip.isBattle() != expectedBattle || !this.rig.importedId.equals(clip.character)
      || clip.nativeModelSha.isBlank() || !(this.rig.nativeModelSha.equals(clip.nativeModelSha) || ReplaySupport.familyFormAccepted(this.rig, clip.nativeModelSha))
      || clip.keyframeFingerprint.isBlank()
      || !((!this.rig.rigFingerprint.isBlank() && this.rig.rigFingerprint.equals(clip.importedRigFingerprint()))
        || (!this.rig.calibrationFingerprint.isBlank() && this.rig.calibrationFingerprint.equals(clip.calibrationFingerprint())))) {
      return null;
    }
    for(final var spec : this.inventory) {
      final var form = StudioNativeClips.formOf(spec, this.profile);
      if(spec.slot() != clip.slot || !spec.drgnDir().equalsIgnoreCase(clip.drgnDir) || form != null && !form.isModel(clip.nativeModelSha)) {
        continue;
      }
      try {
        final var nativeClip = StudioNativeReference.readClip(spec.file(), StudioNativeClips.nativeParts(spec, this.profile));
        if((!this.supportsAssociations() || clip.clipSha.equals(nativeClip.sha256))
          && clip.keyframeFingerprint.equals(StudioNativeClips.fingerprint(nativeClip))) {
          return spec;
        }
      } catch(final IOException | RuntimeException | LinkageError unavailable) {
        return null;
      }
    }
    return null;
  }

  final Label profileLine = new Label();
  final Label profileDetail = new Label();
  private final Label previousVersionHint = new Label();
  final javafx.scene.control.TextField iterationLabel = new javafx.scene.control.TextField();
  final javafx.scene.control.ComboBox<String> predecessorBox = new javafx.scene.control.ComboBox<>();
  final Button saveLineage = new Button("Save profile details");
  final Button recalibrate = new Button("Recalibrate this character...");
  /** M5-F.2C: switches the optional torn-skin repair on or off (off restores the model's own skin weights). */
  final Button repairToggle = new Button("Skin weights...");
  /** Weight Optimizer V3: the optional comparison of the original skin, the F.2C repair and the optimizer (null when the rig has no intake folder). */
  OptimizerComparisonPanel optimizerPanel;

  /** The view is closing. */
  void dispose() {
    if(this.optimizerPanel != null) {
      this.optimizerPanel.dispose();
    }
  }

  /** Phase 12B.2: the reusable profile of this character: whether its calibration is current, which iteration it is, and the identity everything made on it is tied to. */
  VBox profileBox() {
    final Path intake = StudioDiagnosticsStore.intakeDirOf(this.rig);
    final Label title = new Label("Character profile");
    title.setStyle("-fx-font-weight: bold;");
    this.profileLine.setWrapText(true);
    this.profileLine.setStyle("-fx-font-size: 11px;");
    this.profileDetail.setWrapText(true);
    this.profileDetail.setStyle("-fx-font-size: 10px; -fx-font-family: monospace;");
    final Label version = new Label("Version label");
    version.setLabelFor(this.iterationLabel);
    this.iterationLabel.setPromptText("Name for this saved version");
    final Label previous = new Label("Previous saved version (optional)");
    previous.setLabelFor(this.predecessorBox);
    this.predecessorBox.setPromptText(NO_PREVIOUS_VERSION);
    this.previousVersionHint.setWrapText(true);
    this.predecessorBox.setMaxWidth(Double.MAX_VALUE);
    this.saveLineage.setMaxWidth(Double.MAX_VALUE);
    this.recalibrate.setMaxWidth(Double.MAX_VALUE);
    this.recalibrate.setManaged(false);
    this.recalibrate.setVisible(false);
    final VBox lineage = new VBox(4, version, this.iterationLabel, previous, this.predecessorBox, this.previousVersionHint, this.saveLineage);
    this.repairToggle.setMaxWidth(Double.MAX_VALUE);
    this.repairToggle.setManaged(false);
    this.repairToggle.setVisible(false);
    final VBox box = new VBox(4, title, this.profileLine, this.recalibrate, this.repairToggle, lineage, this.profileDetail);
    // Offered to every imported character; the panel itself says why when the character lacks what the comparison needs.
    if(intake != null) {
      this.optimizerPanel =new OptimizerComparisonPanel(this.view, this.rig, this.files, intake);
      box.getChildren().add(box.getChildren().indexOf(this.repairToggle) + 1, this.optimizerPanel.build());
    }
    this.view.tagForImport(lineage, ExperienceMode.INTERMEDIATE, "imported.lineage");
    if(this.supportsAssociations() && intake != null) {
      final Button reimport = new Button("Reimport revised GLB...");
      reimport.setOnAction(e -> CharacterImportUi.showReimportDialog(this.view, intake));
      box.getChildren().add(reimport);
    }
    this.view.tagForImport(this.profileDetail, ExperienceMode.ADVANCED, "imported.profileDetail");
    if(intake == null) {
      this.profileLine.setText("No saved profile: this rig is not inside an imported-character folder.");
      lineage.setDisable(true);
      return box;
    }
    this.refreshProfile(intake);
    this.saveLineage.setOnAction(e -> {
      try {
        final String pred = this.predecessorBox.getValue();
        StudioCharacterProfile.setLineage(intake, this.iterationLabel.getText(), pred == null || pred.equals(NO_PREVIOUS_VERSION) ? "" : pred.split(" ")[0]);
        this.status.setText("Saved the version label and previous-version link.");
        this.refreshProfile(intake);
      } catch(final IOException ex) {
        this.status.setText("Not saved: " + ex.getMessage());
      }
    });
    this.recalibrate.setOnAction(e -> {
      if(this.files == null) {
        this.status.setText("Recalibrating needs the game's extracted files (-Dposestudio.gameFiles).");
        return;
      }
      try {
        final String revision = StudioCharacterIntake.calibrationRevision(intake);
        if(!confirmRecalibration() || !this.view.importConfirmDiscard("recalibrate this character")) {
          return;
        }
        StudioCharacterProfile.recalibrate(intake, this.files, revision);
        this.view.openPreparedImportedCharacter(StudioCharacterIntake.calibratedRigDir(intake), this.rig.importedId);
      } catch(final Exception ex) {
        this.status.setText("Recalibration failed: " + ex.getMessage());
      }
    });
    this.repairToggle.setOnAction(e -> {
      if(this.files == null) {
        this.status.setText("Changing the skin repair needs the game's extracted files (-Dposestudio.gameFiles).");
        return;
      }
      try {
        final StudioCharacterProfile.Data d = StudioCharacterProfile.read(intake);
        final boolean on = d != null && ("ON".equals(d.repairMode) || "OPTIMIZER".equals(d.repairMode));
        if(!confirmRecalibration() || !this.view.importConfirmDiscard(on ? "go back to Original Weights" : "use Conservative Repair")) {
          return;
        }
        StudioCharacterProfile.setRepair(intake, this.files, on ? StudioCharacterCalibration.RepairMode.OFF : StudioCharacterCalibration.RepairMode.ON);
        this.view.openPreparedImportedCharacter(StudioCharacterIntake.calibratedRigDir(intake), this.rig.importedId);
      } catch(final Exception ex) {
        this.status.setText("Changing the skin repair failed: " + ex.getMessage());
      }
    });
    return box;
  }

  /** Every path that replaces a calibration says what that costs before it happens. */
  private static boolean confirmRecalibration() {
    final javafx.scene.control.Alert ask = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION, StudioCharacterProfile.RECALIBRATION_WARNING,
      javafx.scene.control.ButtonType.YES, javafx.scene.control.ButtonType.NO);
    ask.setHeaderText("Replace this calibration?");
    return ask.showAndWait().orElse(javafx.scene.control.ButtonType.NO) == javafx.scene.control.ButtonType.YES;
  }

  /** Reads the profile record and compares it with the files (never changes them). */
  void refreshProfile(final Path intake) {
    final var check = StudioCharacterProfile.check(intake, this.files);
    this.profileLine.setText(check.plain());
    final boolean stale = check.status() == StudioCharacterProfile.Status.RECALIBRATE;
    this.recalibrate.setVisible(stale);
    this.recalibrate.setManaged(stale);
    StudioCharacterProfile.Data found = check.recorded();
    final boolean switchable = check.status() == StudioCharacterProfile.Status.CURRENT && this.files != null && found != null;
    this.repairToggle.setVisible(switchable);
    this.repairToggle.setManaged(switchable);
    if(switchable) {
      final boolean optimizerOn = "OPTIMIZER".equals(found.repairMode);
      final boolean on = "ON".equals(found.repairMode) || optimizerOn;
      this.repairToggle.setText(optimizerOn ? "Back to Original Weights (undo Advanced Optimization)..." : on ? "Back to Original Weights (undo Conservative Repair)..." : "Use Conservative Repair (optional, seam-aware)...");
      this.repairToggle.setTooltip(new javafx.scene.control.Tooltip(on ? "Rebuilds the rig from the Original Weights (your model's imported skin weights). Original animations stay available; corrections saved on other skin weights are kept but need to be redone or reviewed there."
        : "Conservative Repair: reduces excessive mesh stretching with localized, seam-aware weight adjustments. Smooths the weights around edges that stretch in the original animations while keeping vertices that share a position on identical skin. Can be undone here. Original animations stay available; corrections saved on other skin weights are kept but not applied to the repaired skin."));
    }
    try {
      if(found == null) {
        found = StudioCharacterProfile.read(intake);
      }
    } catch(final IOException e) {
      found = null;
    }
    final StudioCharacterProfile.Data d = found;
    if(d != null) {
      this.profileLine.setText(check.plain() + "\nSkin weights: " + StudioDisplayNames.weightMode(d.repairMode) + "\nOriginal character: " + d.originalCharacter + ". Iteration " + d.iteration + (d.label.isBlank() ? "" : " (" + d.label + ")")
        + (d.predecessor.isBlank() ? "" : ", after " + d.predecessor) + ".");
      this.iterationLabel.setText(d.label);
      final java.util.List<String> others = new java.util.ArrayList<>();
      others.add(NO_PREVIOUS_VERSION);
      for(final var o : StudioCharacterProfile.iterations(intake.getParent(), d.series)) {
        if(!o.assetId.equals(d.assetId)) {
          others.add(o.assetId + " (iteration " + o.iteration + (o.label.isBlank() ? "" : ", " + o.label) + ")");
        }
      }
      this.previousVersionHint.setText(others.size() == 1
        ? "A previous version links this profile to an earlier saved profile of the same model. This is the only version available here."
        : "Link this profile to an earlier saved profile of the same model.");
      this.predecessorBox.getItems().setAll(others);
      this.predecessorBox.setValue(d.predecessor.isBlank() ? NO_PREVIOUS_VERSION
        : others.stream().filter(s -> s.startsWith(d.predecessor + " ")).findFirst().orElse(d.predecessor + " (unavailable here)"));
      this.profileDetail.setText("identity " + d.identity() + "\nsource " + d.sourceSha256 + "\nmapping " + d.mappingFingerprint + "\nrig " + d.rigFingerprint + "\ncalibration " + d.calibrationVersion
        + ", mapper " + d.mapperVersion + ", profiles v" + d.profileSetVersion + "\nnative " + d.nativeProfileIdentity + "\nstray cleanup " + d.strayCleanup + ", torn-skin repair " + d.repairMode + (d.tornSkinRepairApplied ? " (applied, Conservative Repair)" : d.repairMode.equals("OFF") ? " (Original Weights, unmodified)" : " (not needed)")
        + "\nrecord " + d.profileVersion + ", origin " + d.origin);
    } else {
      this.profileDetail.setText("No profile record yet.");
    }
  }

  /** The clip files of this rig are generated next to it (calibrated/battle/clips). */
  Path clipsDir() {
    return this.rig.rigDir.resolveSibling("clips");
  }

  void playSelected() {
    final StudioNativeClips.ClipSpec spec = this.clipBox.getValue();
    if(spec == null || this.profile == null || this.files == null) {
      this.status.setText("Choose an animation first.");
      return;
    }
    try {
      final Path clip = StudioNativeClips.generate(this.rig.rigDir, this.rig, spec, this.profile, this.files, this.clipsDir(), this.rig.importedId);
      if(!this.view.loadClip(clip)) {
        return;
      }
    } catch(final Exception | LinkageError ex) {
      this.showFailure("apply the native animation " + spec.resource(), ex, spec);
    }
  }

  /** The button handler: generates the clip off the JavaFX thread with visible progress, then opens it on the timeline. */
  void playSelectedAsync() {
    final StudioNativeClips.ClipSpec spec = this.clipBox.getValue();
    if(spec == null || this.profile == null || this.files == null) {
      this.status.setStyle("-fx-text-fill: #b00020; -fx-font-weight: bold;");
      this.status.setText(spec == null ? "Choose an original animation first." : "The extracted game files are required to load original animations.");
      return;
    }
    this.busy.run("Generating " + spec.resource() + " · " + spec.label() + " ...", "apply the native animation " + spec.resource(), this.assets(spec),
      () -> StudioNativeClips.generate(this.rig.rigDir, this.rig, spec, this.profile, this.files, this.clipsDir(), this.rig.importedId),
      clip -> this.view.loadClip(clip));
  }

  private void associateAllAsync() {
    this.busy.run("Associating " + this.clips().size() + " native animations ...", "associate all native animations", this.assets(null),
      () -> {
        StudioClipAssociations.associate(this.rig, this.clips());
        return Boolean.TRUE;
      },
      done -> this.refreshAssociations());
  }

  private String[] assets(final StudioNativeClips.ClipSpec spec) {
    return new String[] {"character=" + this.rig.importedId, "clip=" + (spec == null ? "all" : spec.resource() + "@" + spec.file()),
      "calibration=" + this.rig.calibrationFingerprint, "nativeModel=" + this.rig.nativeModelSha, "gameFiles=" + this.files};
  }

  private void showFailure(final String operation, final Throwable ex, final StudioNativeClips.ClipSpec spec) {
    this.status.setStyle("-fx-text-fill: #b00020; -fx-font-weight: bold;");
    this.status.setText(StudioFailure.report(operation, ex, this.assets(spec)));
  }

  private boolean supportsAssociations() {
    return this.profile != null && (legend.game.combat.hd.BattleCharacters.byId(this.profile.id()) != null || StudioNativeProfiles.isField(this.profile))
      && !this.rig.calibrationFingerprint.isBlank();
  }

  void associateAll() {
    try {
      StudioClipAssociations.associate(this.rig, this.clips());
      this.refreshAssociations();
    } catch(final IOException | RuntimeException | LinkageError ex) {
      this.associationStatus.setText(StudioFailure.report("associate all native animations", ex, this.assets(null)));
    }
  }

  private void refreshAssociations() {
    try {
      this.associationStatus.setText(StudioClipAssociations.count(this.rig, this.clips()) + " / "
        + this.clips().size() + " native animation entries associated.");
    } catch(final IOException | RuntimeException | LinkageError ex) {
      this.associationStatus.setText(StudioFailure.report("read animation associations", ex, this.assets(null)));
    }
    this.refreshSelected();
  }

  void savedCorrection(final StudioClip clip) {
    this.record(this.match(clip), StudioClipAssociations.State.CORRECTED);
  }

  private void record(final StudioNativeClips.ClipSpec spec, final StudioClipAssociations.State state) {
    if(!this.supportsAssociations()) {
      return;
    }
    if(spec != null) {
      try {
        StudioClipAssociations.record(this.rig, List.of(spec), state);
        this.refreshAssociations();
      } catch(final IOException | RuntimeException | LinkageError ex) {
        this.showFailure("record animation progress", ex, spec);
      }
    }
  }

  private void refreshSelected() {
    final var spec = this.clipBox.getValue();
    this.selectedStatus.setText("");
    if(spec == null) {
      return;
    }
    try {
      final String progress = switch(StudioClipAssociations.state(this.rig, spec)) {
        case UNASSOCIATED -> "Unassociated";
        case ASSOCIATED -> "Associated";
        case PREVIEWED -> "Previewed";
        case CORRECTED -> "Corrected · saved corrective keys";
      } + (StudioClipAssociations.needsReview(this.rig, spec) ? " · a correction made on other skin weights needs visual review" : "");
      final String fingerprint = this.fingerprint(spec);
      final var aliases = this.inventory.stream().filter(other -> fingerprint != null && !other.equals(spec) && !other.isAlias() && fingerprint.equals(this.fingerprint(other)))
        .map(StudioNativeClips.ClipSpec::resource).toList();
      this.selectedStatus.setText(progress + "\nSelected: " + spec.resource() + " · " + spec.label()
        + (aliases.isEmpty() ? "" : "\nShares native motion with " + String.join(", ", aliases.size() > 6 ? aliases.subList(0, 6) : aliases) + (aliases.size() > 6 ? " and " + (aliases.size() - 6) + " more" : ""))
        + this.usedIn(spec));
    } catch(final IOException | RuntimeException | LinkageError ex) {
      this.selectedStatus.setText(StudioFailure.report("read the status of " + spec.resource(), ex, this.assets(spec)));
    }
  }

  private legend.game.combat.hd.FieldFamilyCatalog.Family fieldFamily() {
    return this.profile == null ? null : legend.game.combat.hd.FieldFamilyCatalog.forCharacter(this.profile.id());
  }

  /** Which cuts load a field animation, from the user's game files. */
  private String usedIn(final StudioNativeClips.ClipSpec spec) throws IOException {
    if(this.fieldFamily() == null) {
      return "";
    }
    final var motion = StudioFieldLibrary.of(this.fieldFamily(), this.files).motion(spec.formId(), StudioCharacterGlb.sha256(Files.readAllBytes(spec.file())));
    if(motion == null) {
      return "";
    }
    final var cuts = motion.cuts().stream().map(String::valueOf).toList();
    return "\nLoaded by " + StudioFieldLibrary.label(motion.form()) + " " + this.profile.displayName().replace(" (Field)", "") + " in cut " + String.join(", ", cuts.size() > 12 ? cuts.subList(0, 12) : cuts)
      + (cuts.size() > 12 ? " and " + (cuts.size() - 12) + " more" : "");
  }

  private void writeCoverageAsync() {
    this.busy.run("Listing native field animation coverage ...", "write the field coverage report", this.assets(null),
      () -> this.writeCoverage(),
      written -> this.associationStatus.setText("Coverage report written to " + written + "\nAssociated does not mean visually accepted."));
  }

  Path writeCoverage() throws IOException {
    final Path report = this.rig.rigDir.resolveSibling(StudioFieldCoverage.FILE);
    StudioFieldCoverage.write(report, this.rig, this.fieldFamily(), this.files, this.clips());
    return report;
  }

  private String fingerprint(final StudioNativeClips.ClipSpec clip) {
    return this.fingerprints.computeIfAbsent(clip.file(), file -> {
      try {
        return StudioNativeClips.fingerprint(StudioNativeReference.readClip(file, StudioNativeClips.nativeParts(clip, this.profile)));
      } catch(final IOException | RuntimeException | LinkageError ex) {
        StudioFailure.report("fingerprint the native animation " + clip.resource(), ex, this.assets(clip));
        return null;
      }
    });
  }

  List<StudioNativeClips.ClipSpec> clips() {
    return this.inventory;
  }
}
