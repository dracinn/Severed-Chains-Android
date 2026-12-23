package legend.game.posestudio;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.SpinnerValueFactory;
import javafx.stage.FileChooser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Opens, saves and recovers editable Studio documents and animation clips. */
final class StudioDocumentWorkflow {
  private final PoseStudioView editorView;

  StudioDocumentWorkflow(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  void applyInstalledCorrection(final Path corrFile, final String displayName, final BattleTimelineResolver.CorrectionState corrState) {
    if(corrFile == null || editorView.clip == null) {
      return;
    }
    final String tag = corrState == BattleTimelineResolver.CorrectionState.ENGINE_ACTIVE
      ? "engine-active installed correction"
      : "unapplied local export";
    try {
      final StudioCorrectionLayer loadedLayer = StudioProjectIO.loadCorrectionFile(editorView.rig, editorView.clip, corrFile);
      editorView.correctionLayer.keyframes.clear();
      editorView.correctionLayer.keyframes.addAll(loadedLayer.keyframes);
      editorView.correctionLayer.blendRangeEnabled = loadedLayer.blendRangeEnabled;
      editorView.correctionLayer.blendInStart = loadedLayer.blendInStart;
      editorView.correctionLayer.blendInEnd = loadedLayer.blendInEnd;
      editorView.correctionLayer.blendOutStart = loadedLayer.blendOutStart;
      editorView.correctionLayer.blendOutEnd = loadedLayer.blendOutEnd;
      editorView.correctionLayer.strength = loadedLayer.strength;
      editorView.correctionLayer.easing = loadedLayer.easing;
      editorView.correctionLayer.holdPose = loadedLayer.holdPose;
      editorView.inspector.refreshControls();
      editorView.timelineControls.refreshBlendControls();
      editorView.refreshLive();
      editorView.say("Opened full timeline " + displayName + " with " + tag + " " + corrFile.getFileName() + ".");
    } catch(final IOException ex) {
      editorView.say("Opened full timeline " + displayName + " (" + tag + " skipped: " + ex.getMessage() + ").");
    }
  }

  void tryLoadSaved(final Path animFile) {
    editorView.savedPoseRevision = this.poseFileRevision(editorView.savedFile);
    editorView.workingPoseRevision = this.poseFileRevision(editorView.workingFile);
    editorView.savedClipRevision = this.poseFileRevision(editorView.animSavedFile);
    if(animFile != null && Files.exists(animFile)) {
      try {
        this.installClipFile(animFile, StudioDocumentWorkflow.readClip(editorView.rig, editorView.weapon, animFile));
        return;
      } catch(final Exception e) {
        editorView.say("Could not load animation " + animFile.getFileName() + ": " + e.getMessage());
      }
    }
    for(final Path p : new Path[] {editorView.workingFile, editorView.savedFile}) {
      if(Files.exists(p)) {
        try {
          editorView.pose.set(StudioPose.parse(editorView.rig, Files.readString(p)));
          editorView.say("Loaded " + p.getFileName());
          return;
        } catch(final Exception e) {
          editorView.say("Could not load " + p.getFileName() + ": " + e.getMessage());
        }
      }
    }
    for(final Path p : new Path[] {editorView.animWorkingFile, editorView.animSavedFile}) {
      if(Files.exists(p)) {
        try {
          this.installClipFile(p, StudioDocumentWorkflow.readClip(editorView.rig, editorView.weapon, p));
          return;
        } catch(final Exception e) {
          editorView.say("Could not load " + p.getFileName() + ": " + e.getMessage());
        }
      }
    }
  }

  private String poseFileRevision(final Path file) {
    try {
      return AuthoringFile.read(file).revision();
    } catch(final IOException e) {
      editorView.say("Cannot read " + file.getFileName() + ": " + e.getMessage());
      return "";
    }
  }

  int undoDepth() {
    return editorView.undo.size();
  }

  static StudioClip readClip(final StudioRig rig, final StudioWeapon weapon, final Path file) throws IOException {
    final StudioClip loaded = StudioClip.parse(rig, Files.readString(file));
    StudioProjectIO.validateEditableClip(loaded);
    if(loaded.isProduction()) {
      // a production baseline is only used when its capture identity is intact and compatible with the loaded rig, prop and the native clip next to it
      StudioClip nativeSibling = null;
      final Path sibling = ProductionBaseline.siblingFile(file);
      if(Files.isRegularFile(sibling) && !sibling.equals(file)) {
        try {
          nativeSibling = StudioClip.parse(rig, Files.readString(sibling));
        } catch(final RuntimeException ignored) { }
      }
      final ProductionBaseline.Check check = ProductionBaseline.validate(loaded, rig, weapon, nativeSibling, null);
      if(!check.ok()) {
        throw new IOException("Incompatible or stale production baseline: " + String.join("; ", check.errors()));
      }
    }
    return loaded;
  }

  boolean loadClip(final Path file) throws IOException {
    final StudioClip loaded = StudioDocumentWorkflow.readClip(editorView.rig, editorView.weapon, file);
    if(!editorView.drafts.allowDocumentReplacement("open another animation")) {
      return false;
    }
    this.installClipFile(file, loaded);
    return true;
  }

  void installClipFile(final Path file, final StudioClip loaded) {
    this.installClip(loaded, true);
    editorView.clipFile = file;
    editorView.projectBaselineRefs = BaselineRefs.of(loaded, file);
    editorView.document.saved(editorView.drafts.authoringState());
    editorView.drafts.refreshDocumentTitle();
    editorView.battlePanel.refresh();
    editorView.say("Loaded animation " + file.getFileName() + " (" + loaded.keyframeCount() + " keys" + (loaded.isProduction() ? ", PRODUCTION baseline" : "") + ")");
  }

  boolean switchBaseline(final boolean production) {
    if(editorView.clip == null || editorView.clipFile == null) {
      editorView.say("No clip file loaded: the baseline sibling is unknown");
      return false;
    }
    if(production == editorView.clip.isProduction()) {
      return true;
    }
    final Path target = ProductionBaseline.siblingFile(editorView.clipFile);
    if(!Files.isRegularFile(target) || target.equals(editorView.clipFile)) {
      editorView.say("No " + (production ? "production" : "native") + " baseline file next to " + editorView.clipFile.getFileName());
      return false;
    }
    final StudioClip other;
    try {
      other = StudioClip.parse(editorView.rig, Files.readString(target));
    } catch(final Exception ex) {
      editorView.say("Baseline switch failed: " + ex.getMessage());
      return false;
    }
    final StudioClip nat = production ? editorView.clip : other, prod = production ? other : editorView.clip;
    if(!other.keyframeFingerprint.equals(editorView.clip.keyframeFingerprint) || !other.clipSha.equals(editorView.clip.clipSha) || other.keyframeCount() != editorView.clip.keyframeCount()) {
      editorView.say("Baseline switch refused: the other file is not the same native animation (identity differs)");
      return false;
    }
    if(!java.util.Objects.equals(other.calibrationFingerprint(), editorView.clip.calibrationFingerprint())) {
      editorView.say("Baseline switch refused: the files record different calibration identities. Open the other animation separately.");
      return false;
    }
    if(production) {
      final ProductionBaseline.Check check = ProductionBaseline.validate(other, editorView.rig, editorView.weapon, nat, null);
      if(!check.ok()) {
        editorView.say("Baseline switch refused: " + String.join("; ", check.errors()));
        return false;
      }
    } else if(prod.isProduction() && other.isProduction()) {
      editorView.say("Baseline switch refused: the sibling is not a native clip");
      return false;
    }
    // This is a comparison inside the document. Keep its authored layer and frame draft.
    editorView.drafts.parkFrameDraft();
    editorView.playing = false;
    editorView.clip = other;
    if(editorView.diagnosticsPanel != null) {
      editorView.diagnosticsPanel.documentChanged();
    }
    if(editorView.importedPanel != null) {
      editorView.importedPanel.syncClip(editorView.clip);
    }
    editorView.clipFile = target;
    editorView.projectBaselineRefs = BaselineRefs.of(other, target);
    editorView.undo.clear();
    editorView.redo.clear();
    editorView.drafts.applyPlayheadPose();
    editorView.autosave.playFromStart();
    editorView.battlePanel.refresh();
    editorView.say("Baseline switched to " + (production ? "PRODUCTION" : "NATIVE") + "; " + editorView.correctionLayer.keyframes.size() + " authored key(s) kept unchanged");
    return true;
  }

  void loadClip(final StudioClip loaded) {
    this.installClip(loaded, true);
    editorView.document.saved(editorView.drafts.authoringState());
    editorView.drafts.refreshDocumentTitle();
  }

  private void installClip(final StudioClip loaded, final boolean clearRecovery) {
    editorView.autosave.stop();
    if(clearRecovery) {
      this.clearRecovery();
    }
    editorView.clipFile = null;
    editorView.projectBaselineRefs = null;
    editorView.recoveryOriginal = "";
    editorView.currentProjectFile = null;
    editorView.projectFileRevision = null;
    editorView.selectedKeys.clear();
    editorView.selectionAnchor = null;
    editorView.playing = false;
    editorView.lastPlaybackNanos = 0;
    editorView.clip = loaded;
    editorView.loopBox.setSelected(false);
    if(editorView.diagnosticsPanel != null) {
      editorView.diagnosticsPanel.documentChanged();
    }
    if(editorView.importedPanel != null) {
      editorView.importedPanel.syncClip(editorView.clip);
    }
    editorView.correctionLayer.keyframes.clear();
    editorView.playheadKeyPos = 0f;
    editorView.unsavedFrameEdits = false;
    editorView.retainedDraft = null;
    final int last = Math.max(0, loaded.keyframeCount() - 1);
    editorView.rangeStartSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(0, last, 0));
    editorView.rangeEndSpin.setValueFactory(new SpinnerValueFactory.IntegerSpinnerValueFactory(0, last, last));
    editorView.correctionLayer.blendOutStart = last;
    editorView.correctionLayer.blendOutEnd = last;
    editorView.timelineControls.refreshBlendControls();
    editorView.drafts.applyPlayheadPose();
    editorView.battlePanel.refresh();
    if(!editorView.windowLayout.isTimelineCollapsedExplicit()) {
      editorView.setTimelineCollapsed(false, false);
    }
    editorView.undo.clear();
    editorView.redo.clear();
    editorView.experience.applyExperienceMode();
  }

  void chooseAndLoadClip() {
    final FileChooser fc = new FileChooser();
    fc.setTitle("Load LOD Character Studio Animation");
    fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LOD Character Studio Animation (*.anim.json, *.clip.json)", "*.anim.json", "*.clip.json"));
    if(Files.isDirectory(editorView.saveDir)) {
      fc.setInitialDirectory(editorView.saveDir.toFile());
    }
    final java.io.File chosen = fc.showOpenDialog(editorView.root.getScene() != null ? editorView.root.getScene().getWindow() : null);
    if(chosen != null) {
      try {
        this.loadClip(chosen.toPath());
      } catch(final Exception ex) {
        editorView.say("Animation load failed: " + ex.getMessage());
      }
    }
  }

  CheckBox blendRangeBoxForTest() {
    return editorView.blendRangeBox;
  }

  boolean saveProjectFile(final Path target, final boolean announce) {
    if(editorView.clip == null) return false;
    try {
      StudioProjectIO.writeProject(editorView.rig, editorView.clip, editorView.correctionLayer, editorView.weapon, editorView.weaponConstraint, BaselineRefs.of(editorView.clip, editorView.clipFile), editorView.contacts, target);
      if(announce) editorView.say("Saved project " + target.getFileName());
      return true;
    } catch(final IOException e) {
      editorView.say("Project save failed: " + e.getMessage());
      return false;
    }
  }

  Path currentProjectFile() {
    return editorView.currentProjectFile;
  }

  boolean saveProjectChecked(final Path target, final boolean overwrite) {
    try {
      final String expected = overwrite ? (this.isCurrentProject(target) ? editorView.projectFileRevision : AuthoringFile.read(target).revision()) : "";
      return this.saveProjectChecked(target, expected);
    } catch(final IOException e) {
      editorView.say("Project save failed: " + e.getMessage());
      return false;
    }
  }

  private boolean isCurrentProject(final Path target) {
    return editorView.currentProjectFile != null && editorView.currentProjectFile.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize());
  }

  boolean saveProjectChecked(final Path target, final String expected) {
    if(editorView.clip == null) {
      return false;
    }
    editorView.timelineControls.commitPendingFadeEdits();
    try {
      editorView.projectFileRevision = StudioProjectIO.saveProjectDocument(editorView.rig, target, expected, this.projectDocument());
      editorView.currentProjectFile = target;
      editorView.document.saved(editorView.drafts.authoringState());
      editorView.autosave.stop();
      this.clearRecovery();
      editorView.say("Saved project " + target.toAbsolutePath());
      if(editorView.importedPanel != null && !editorView.correctionLayer.keyframes.isEmpty()) {
        editorView.importedPanel.savedCorrection(editorView.clip);
      }
      editorView.timelineControls.updateTimelineUi();
      return true;
    } catch(final IOException | RuntimeException e) {
      editorView.say("Project save failed: " + e.getMessage());
      return false;
    }
  }

  boolean saveProject() {
    if(editorView.clip == null) {
      return false;
    }
    if(editorView.currentProjectFile == null) {
      return this.saveProjectAs();
    }
    return this.saveProjectChecked(editorView.currentProjectFile, true);
  }

  static Path normalizeProjectPath(final Path chosen) {
    return StudioProjectDialogs.normalizeProjectPath(chosen);
  }

  static Path normalizeAuthoringPath(final Path chosen, final String extension) {
    return StudioProjectDialogs.normalizeAuthoringPath(chosen, extension);
  }

  boolean saveProjectAs() {
    return editorView.projectDialogs.saveProjectAs();
  }

  void openSelectedProject(final Path file) {
    this.openProject(file, PoseStudioView.ProjectSource.PROJECT, false, true);
  }

  void openRecoverySnapshot(final Path file, final boolean previous) {
    this.openProject(file, previous ? PoseStudioView.ProjectSource.PREVIOUS : PoseStudioView.ProjectSource.INTERRUPTED, true, true);
  }

  String projectDestinationRevision(final Path file) throws IOException {
    return this.isCurrentProject(file) ? editorView.projectFileRevision : AuthoringFile.read(file).revision();
  }

  boolean loadProjectFile(final Path projectFile) {
    return this.openProject(projectFile, false);
  }

  private PoseStudioView.ProjectCandidate readProject(final Path path, final PoseStudioView.ProjectSource source) throws IOException {
    final AuthoringFile.Read read = AuthoringFile.read(path);
    final var json = StudioProjectIO.decode(read.bytes());
    if(StudioDocumentAssets.number(json, "version") != StudioProjectIO.VERSION
      || !StudioProjectIO.PROJECT_FORMAT.equals(StudioDocumentAssets.string(json, "format"))) {
      throw new IOException("Expected an editable .animproj.json project. Use Import Game Correction for a runtime correction.");
    }
    final var identity = StudioDocumentAssets.object(json, "recovery");
    if(source == PoseStudioView.ProjectSource.INTERRUPTED && identity.isEmpty()) {
      throw new IOException("This file is not an interrupted-session snapshot.");
    }
    if(source == PoseStudioView.ProjectSource.PROJECT && (!identity.isEmpty() || path.getFileName().toString().endsWith(".previous"))) {
      throw new IOException("Open this backup using Recover Previous Project or Recover Interrupted Session.");
    }
    final StudioDocumentAssets assets = new StudioDocumentAssets(editorView.rig, editorView.weapon, editorView.blockingTexture);
    final StudioDocumentAssets.Context context = assets.context(json, StudioDocumentAssets.object(json, "clip"));
    final String weaponProblem = StudioProjectIO.weaponIdentityProblem(json, context.weapon());
    if(weaponProblem != null) {
      throw new IOException(weaponProblem);
    }
    final StudioWeaponConstraint constraint = new StudioWeaponConstraint();
    final StudioContacts contacts = new StudioContacts();
    final StudioProjectIO.LoadedProject project = StudioProjectIO.parseProject(context.rig(), json, path, constraint, contacts);
    if(json.has("domain") && !StudioDocumentAssets.string(json, "domain").equals(project.clip().domain)) {
      throw new IOException("The project and its embedded animation specify different domains.");
    }
    if(!project.clip().character.isEmpty() && !project.clip().character.equalsIgnoreCase(context.rig().character)) {
      throw new IOException("The project and its embedded animation specify different characters.");
    }
    if(project.clip().isProduction()) {
      final ProductionBaseline.Check check = ProductionBaseline.validate(project.clip(), context.rig(), context.weapon(), null, null);
      if(!check.ok()) {
        throw new IOException("Incompatible saved production baseline: " + String.join("; ", check.errors()));
      }
    }
    final String original = source == PoseStudioView.ProjectSource.PREVIOUS ? path.getFileName().toString().replaceFirst("\\.previous$", "")
      : StudioDocumentAssets.string(identity, "original_project");
    final BaselineRefs.Resolution baseline = BaselineRefs.resolve(context.rig(), context.weapon(), project.clip(), project.baselineRefs(), path,
      project.baselineRefs() == null ? java.util.List.of() : assets.clips(context.rig(), project.clip().domain, path));
    return new PoseStudioView.ProjectCandidate(context, project, constraint, contacts, baseline, StudioProjectIO.parseDraft(context.rig(), json, project.clip()),
      read.revision(), path, original);
  }

  boolean openProject(final Path projectFile, final boolean recovery) {
    return this.openProject(projectFile, recovery, false);
  }

  boolean openProject(final Path projectFile, final boolean recovery, final boolean confirmRecovery) {
    return this.openProject(projectFile, recovery ? PoseStudioView.ProjectSource.INTERRUPTED : PoseStudioView.ProjectSource.PROJECT, confirmRecovery, false);
  }

  private boolean openProject(final Path projectFile, final PoseStudioView.ProjectSource source, final boolean confirmRecovery, final boolean ui) {
    final boolean recovery = source != PoseStudioView.ProjectSource.PROJECT;
    try {
      PoseStudioView.ProjectCandidate candidate;
      try {
        candidate = this.readProject(projectFile, source);
      } catch(final IOException | RuntimeException e) {
        if(source != PoseStudioView.ProjectSource.INTERRUPTED || !Files.isRegularFile(AuthoringFile.backup(projectFile))) {
          throw e;
        }
        candidate = this.readProject(AuthoringFile.backup(projectFile), source);
      }
      if(confirmRecovery && !editorView.projectDialogs.confirmRecovery(candidate.source(), candidate.originalProject(), candidate.project().layer().keyframes.size(), source == PoseStudioView.ProjectSource.PREVIOUS)) {
        return false;
      }
      if(!editorView.drafts.allowDocumentReplacement(recovery ? "recover an editing session" : "open another project")) {
        return false;
      }
      if(!recovery && this.isCurrentProject(projectFile) && !candidate.revision().equals(editorView.projectFileRevision)) {
        // Save in the transition dialog may have replaced the candidate itself.
        candidate = this.readProject(projectFile, source);
      }
      final PoseStudioView.ProjectCandidate ready = candidate;
      editorView.installDocument(ready.context(), v -> v.documents.installProject(ready, recovery));
      return true;
    } catch(final Exception e) {
      final String message = "Project open failed. " + e.getMessage();
      if(ui) editorView.projectDialogs.showDocumentFailure(message);
      else editorView.say(message);
      return false;
    }
  }

  private void installProject(final PoseStudioView.ProjectCandidate candidate, final boolean recovery) {
      final StudioProjectIO.LoadedProject lp = candidate.project();
      this.installClip(lp.clip(), !recovery || !candidate.source().equals(editorView.recoveryFile));
      editorView.correctionLayer.set(lp.layer());
      editorView.weaponConstraint.set(candidate.constraint());
      editorView.contacts.set(candidate.contacts());
      editorView.contactEdits.reconcileContactConflicts();
      editorView.timelineControls.refreshBlendControls();
      final BaselineRefs.Resolution res = candidate.baseline();
      editorView.clipFile = res.clipFile();
      editorView.projectBaselineRefs = lp.baselineRefs();
      editorView.recoveryOriginal = candidate.originalProject();
      editorView.currentProjectFile = recovery ? null : candidate.source();
      editorView.projectFileRevision = recovery ? null : candidate.revision();
      editorView.selectedKeys.clear();
      editorView.selectionAnchor = null;
      editorView.drafts.setPlayheadKeyPos(candidate.draft() == null ? 0 : candidate.draft().key());
      if(candidate.draft() != null) {
        editorView.drafts.restoreProjectDraft(candidate.draft());
      }
      if(recovery) {
        editorView.document.saved(null);
      } else {
        editorView.document.saved(editorView.drafts.authoringState());
      }
      editorView.autosave.stop();
      editorView.battlePanel.refresh();
      editorView.timelineControls.updateTimelineUi();
      editorView.say((recovery ? "Recovered session. Use Save As to write a project. " : "Loaded project ") + candidate.source().getFileName() + ", " + editorView.correctionLayer.keyframes.size() + " key(s)"
        + (res.clipFile() != null ? "; baseline selector linked to " + res.clipFile().getFileName() : "; baseline selector unavailable")
        + (res.notes().isEmpty() ? "" : " (" + String.join("; ", res.notes()) + ")"));
      if(StudioDraftWorkflow.unverified(editorView.retainedDraft)) {
        final String message = editorView.unverifiedDraftMessage();
        editorView.say(message);
        editorView.poseEdits.notice(message);
      }
  }

  private com.google.gson.JsonObject projectDocument() {
    final var doc = StudioProjectIO.projectJson(editorView.rig, editorView.clip, editorView.correctionLayer, editorView.weapon, editorView.weaponConstraint,
      editorView.projectBaselineRefs, editorView.contacts);
    final var draft = editorView.drafts.frameDraft();
    if(draft != null) {
      doc.add("frame_draft", draft);
    }
    return doc;
  }

  Path recoveryDirectory() {
    return editorView.launchDir.resolve("recovery");
  }

  void snapshotForRecovery() {
    if(editorView.disposed || editorView.clip == null) {
      return;
    }
    final PoseStudioView.AuthoringState state = editorView.drafts.authoringState();
    if(!editorView.document.dirty(state)) {
      this.clearRecovery();
      return;
    }
    if(state.equals(editorView.recoveredState)) {
      return;
    }
    try {
      if(editorView.recoveryFile == null) {
        editorView.recoveryFile = this.recoveryDirectory().resolve(editorView.rig.character + "-" + java.util.UUID.randomUUID() + ".animproj.json");
      }
      final var doc = this.projectDocument();
      final var identity = new com.google.gson.JsonObject();
      identity.addProperty("rig", editorView.rig.rigDir.toRealPath().toString());
      identity.addProperty("rig_fingerprint", editorView.rig.rigFingerprint);
      identity.addProperty("weapon_sha256", editorView.weapon == null ? "" : editorView.weapon.manifestSha256);
      if(editorView.currentProjectFile != null) {
        identity.addProperty("original_project", editorView.currentProjectFile.toAbsolutePath().toString());
      } else if(!editorView.recoveryOriginal.isEmpty()) {
        identity.addProperty("original_project", editorView.recoveryOriginal);
      }
      doc.add("recovery", identity);
      editorView.recoveryRevision = StudioProjectIO.saveProjectDocument(editorView.rig, editorView.recoveryFile, editorView.recoveryRevision, doc);
      editorView.recoveredState = state;
    } catch(final IOException | RuntimeException e) {
      editorView.say("Recovery snapshot failed: " + e.getMessage());
    }
  }

  void clearRecovery() {
    if(editorView.recoveryFile != null) {
      try {
        if(!editorView.recoveryRevision.isEmpty()) {
          AuthoringFile.removeRecovery(editorView.recoveryFile, editorView.recoveryRevision);
        }
      } catch(final IOException e) {
        editorView.say("Could not remove recovery snapshot: " + e.getMessage());
      }
      editorView.recoveryFile = null;
      editorView.recoveryRevision = "";
      editorView.recoveredState = null;
    }
  }

  boolean recoverPreviousProject(final Path previous) {
    return this.openProject(previous, PoseStudioView.ProjectSource.PREVIOUS, false, false);
  }

  boolean importGameCorrection(final Path file, final boolean ui) {
    try {
      final var json = StudioProjectIO.decode(AuthoringFile.read(file).bytes());
      if(StudioDocumentAssets.number(json, "version") != StudioProjectIO.VERSION
        || !StudioProjectIO.CORRECTION_FORMAT.equals(StudioDocumentAssets.string(json, "format"))) {
        throw new IOException("Expected a runtime .animcorr.json correction. Use Open Project for editable projects.");
      }
      final StudioDocumentAssets assets = new StudioDocumentAssets(editorView.rig, editorView.weapon, editorView.blockingTexture);
      final StudioDocumentAssets.Context context = assets.context(json, json);
      final StudioDocumentAssets.Timeline timeline = assets.correctionTimeline(context, json, file);
      final ProductionBaseline.Reference reference = ProductionBaseline.liveReference(timeline.file(), context.rig(), context.weapon());
      final var layer = StudioProjectIO.importCorrection(context.rig(), reference.clip(), json, file);
      if(layer.keyframes.stream().anyMatch(key -> key.hasWeaponPos || key.hasWeaponRot)
        && (context.weapon() == null || !ReplaySupport.of(context.rig(), reference.clip(), context.weapon()).weapon())) {
        throw new IOException("The correction needs weapon adjustment support for its recorded weapon.");
      }
      final String scopeName = StudioDocumentAssets.string(json, "scope");
      final StudioCorrectionLayer.Scope scope = scopeName.isEmpty() ? null : StudioCorrectionLayer.Scope.valueOf(scopeName);
      if(!editorView.drafts.allowDocumentReplacement("import a game correction")) {
        return false;
      }
      editorView.installDocument(context, view -> {
        view.installClipFile(reference.file(), reference.clip());
        view.correctionLayer.set(layer);
        if(scope != null) {
          view.scopeBox.setValue(scope);
        }
        view.timelineControls.refreshBlendControls();
        view.setPlayheadKeyPos(0);
        view.document.saved(null);
        view.timelineControls.updateTimelineUi();
        view.autosave.playFromStart();
        view.say("Imported " + file.getFileName() + " into a new project (" + reference.label() + "). Use Save As to keep editing it later.");
      });
      return true;
    } catch(final Exception e) {
      final String message = "Game correction import failed. " + e.getMessage();
      if(ui) editorView.projectDialogs.showDocumentFailure(message);
      else editorView.say(message);
      return false;
    }
  }

  static String exportUseText(final boolean imported, final boolean battle, final Path file, final Path configured, final String character) {
    return StudioProjectDialogs.exportUseText(imported, battle, file, configured, character);
  }

  String uncommittedDraftNote() {
    final var draft = editorView.clip == null ? null : editorView.drafts.frameDraft();
    return draft == null ? "" : "\n\nYour uncommitted draft at key " + StudioDraftWorkflow.formatDraftKeyPos(draft.get("key_pos").getAsFloat())
      + (StudioDraftWorkflow.unverified(draft) ? " is not included. It is an older view-only draft and cannot be committed."
        : " is not included. Return to it and press K to commit it, then export again.");
  }

  String suggestedProjectName() {
    return editorView.projectDialogs.suggestedProjectName();
  }

  static String projectFilename(final String character, final String animation, final StudioClip clip) {
    return StudioProjectDialogs.projectFilename(character, animation, clip);
  }

  static String correctionFilename(final String character, final String animation, final StudioClip clip) {
    return StudioProjectDialogs.correctionFilename(character, animation, clip);
  }

  static boolean inCorrectionsDirectory(final Path file, final Path configured) {
    return StudioProjectDialogs.inCorrectionsDirectory(file, configured);
  }

  StudioProjectIO.ExportResult exportCorrectionTo(final Path out, final boolean overwrite) {
    try {
      final StudioProjectIO.ExportResult r = StudioProjectIO.exportCorrection(editorView.rig, editorView.clip, editorView.correctionLayer, editorView.weapon, editorView.scopeBox.getValue(), out, overwrite);
      editorView.say("Exported correction to " + r.file() + " (" + r.keyCount() + " key(s), " + r.bytes() + " bytes)");
      return r;
    } catch(final java.nio.file.FileAlreadyExistsException e) {
      editorView.say("Export refused: file exists (no overwrite): " + e.getMessage());
    } catch(final IOException e) {
      editorView.say("Export correction failed: " + e.getMessage());
    }
    return null;
  }

  void confirmResetToNative() {
    if(editorView.clip == null) return;
    final Alert alert = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION, "Delete all " + editorView.correctionLayer.keyframes.size() + " corrective keyframe(s)? The loaded " + (editorView.clip.isProduction() ? "PRODUCTION" : "NATIVE") + " baseline stays loaded."
      + (StudioDraftWorkflow.unverified(editorView.retainedDraft) ? " Your older view-only draft is kept." : ""), ButtonType.OK, ButtonType.CANCEL);
    alert.setTitle("Clear All Keys");
    if(alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) {
      this.clearAllKeys();
    }
  }

  void clearAllKeys() {
    editorView.poseEdits.forceUndoPoint();
    editorView.correctionLayer.keyframes.clear();
    editorView.unsavedFrameEdits = false;
    if(!StudioDraftWorkflow.unverified(editorView.retainedDraft)) {
      editorView.retainedDraft = null;
    }
    editorView.drafts.applyPlayheadPose();
    editorView.say("Cleared all corrective keys; the loaded " + (editorView.clip.isProduction() ? "PRODUCTION" : "NATIVE") + " baseline is unchanged");
  }

  void writeClipFile(final Path target, final boolean announce) {
    if(editorView.clip == null) {
      return;
    }
    try {
      editorView.savedClipRevision = AuthoringFile.save(target, editorView.savedClipRevision, StudioProjectIO.encode(editorView.clip.toJson(editorView.rig)),
        bytes -> StudioClip.parse(editorView.rig, new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
      if(announce) {
        editorView.say("Saved animation " + target);
      }
    } catch(final IOException | RuntimeException e) {
      editorView.say("Animation write failed: " + e.getMessage());
    }
  }

  /** The one writer of pose files: Save Pose, Export Pose Copy and the session's working pose. */
  boolean writeFile(final Path target, final boolean announce) {
    if(editorView.clip != null && editorView.drafts.unverifiedDraftHere()) {
      // the screen shows the held draft, which must not leave as an ordinary pose, and writing anything else would mislead
      editorView.say(PoseStudioView.UNVERIFIED_POSE_FILE_MESSAGE);
      editorView.poseEdits.notice(PoseStudioView.UNVERIFIED_POSE_FILE_MESSAGE);
      return false;
    }
    try {
      final boolean saved = target.equals(editorView.savedFile);
      final boolean working = target.equals(editorView.workingFile);
      final String expected = saved ? editorView.savedPoseRevision : working ? editorView.workingPoseRevision : "";
      final String revision = AuthoringFile.save(target, expected, StudioProjectIO.encode(editorView.pose.toJson(editorView.rig)),
        bytes -> StudioPose.parse(editorView.rig, new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
      if(saved) {
        editorView.savedPoseRevision = revision;
        if(editorView.clip == null) {
          editorView.document.saved(editorView.drafts.authoringState());
          editorView.drafts.refreshDocumentTitle();
        }
      } else if(working) {
        editorView.workingPoseRevision = revision;
      }
      if(announce) {
        editorView.say("Saved " + target);
      }
      return true;
    } catch(final IOException | RuntimeException e) {
      editorView.say("Write failed: " + e.getMessage());
      return false;
    }
  }

  void loadSaved() {
    try {
      editorView.poseEdits.forceUndoPoint();
      editorView.pose.set(StudioPose.parse(editorView.rig, Files.readString(editorView.savedFile)));
      editorView.poseEdits.afterBulkChange("Loaded " + editorView.savedFile.getFileName());
    } catch(final Exception e) {
      editorView.say("Load failed: " + e.getMessage());
    }
  }

  void export() {
    final Path out = editorView.saveDir.resolve("exports").resolve(editorView.rig.character + "." + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".pose.json");
    if(this.writeFile(out, false) && this.writeFile(editorView.savedFile, false)) {
      editorView.say("Saved and exported " + out);
    }
  }
}
