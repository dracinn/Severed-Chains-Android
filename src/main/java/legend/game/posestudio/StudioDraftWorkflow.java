package legend.game.posestudio;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Draft pose sampling, restoration and authoring-session transitions. */
final class StudioDraftWorkflow {
  private final PoseStudioView editorView;

  StudioDraftWorkflow(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  boolean hasUnsavedChanges() {
    return editorView.document.dirty(this.authoringState());
  }

  javafx.beans.property.ReadOnlyStringProperty documentTitleProperty() {
    return editorView.documentTitle.getReadOnlyProperty();
  }

  void refreshDocumentTitle() {
    final String filename = editorView.currentProjectFile == null ? "Untitled" : editorView.currentProjectFile.getFileName().toString();
    final boolean battle = editorView.clip == null ? editorView.rig.isBattleRig : editorView.clip.isBattle();
    final String character = editorView.rig.character.isEmpty() ? "" : Character.toUpperCase(editorView.rig.character.charAt(0)) + editorView.rig.character.substring(1);
    editorView.documentTitle.set("LOD Character Studio — " + filename + (this.hasUnsavedChanges() ? " *" : "")
      + " [" + character + " · " + (battle ? "Battle" : "Field") + (editorView.rig.imported ? " · Imported" : "") + "]");
  }

  PoseStudioView.AuthoringState authoringState() {
    if(editorView.clip == null) {
      return new PoseStudioView.AuthoringState(false, "", editorView.pose.toJson(editorView.rig));
    }
    final var content = StudioProjectIO.correctionToJson(editorView.rig, editorView.clip, editorView.correctionLayer, editorView.weapon);
    content.add("contacts", editorView.contacts.toJson());
    content.add("constraints", editorView.weaponConstraint.toJson());
    final var draft = this.frameDraft();
    if(draft != null) {
      content.add("frame_draft", draft);
    }
    final boolean production = editorView.clip.isProduction();
    final String revision = editorView.projectBaselineRefs == null ? "" :
      (production ? editorView.projectBaselineRefs.productionSha : editorView.projectBaselineRefs.nativeSha);
    return new PoseStudioView.AuthoringState(production, revision, content);
  }

  private static Path autoKeyPreferenceFile() {
    return ExperienceMode.prefsPath().toAbsolutePath().resolveSibling("auto-key.txt");
  }

  static boolean autoKeyPreference() {
    try {
      return !"off".equals(Files.readString(StudioDraftWorkflow.autoKeyPreferenceFile()).strip());
    } catch(final IOException e) {
      return true;
    }
  }

  static void saveAutoKeyPreference(final boolean on) {
    try {
      final Path file = StudioDraftWorkflow.autoKeyPreferenceFile();
      Files.createDirectories(file.getParent());
      Files.writeString(file, on ? "on" : "off");
    } catch(final IOException e) {
      // the choice still applies to this session
    }
  }

  static String autoKeyStyle(final boolean on) {
    return on ? "-fx-text-fill: #ffd166; -fx-font-weight: bold;" : "-fx-text-fill: #c8d1dc;";
  }

  static boolean unverified(final com.google.gson.JsonObject draft) {
    return draft != null && draft.has(PoseStudioView.UNVERIFIED_DRAFT);
  }

  boolean unverifiedDraftHere() {
    return StudioDraftWorkflow.unverified(editorView.retainedDraft) && this.retainedDraftAtPlayhead();
  }

  /** What the viewport and number boxes show: {@link #pose}, or a held older draft painted over it for inspection. */
  StudioPose drawnPose() {
    return editorView.playing || editorView.previewMode == PoseStudioView.PreviewMode.NATIVE || !this.unverifiedDraftHere()
      ? editorView.pose : StudioPose.parsePoseFields(editorView.rig, editorView.retainedDraft);
  }

  StudioPose drawnPoseForTest() {
    return this.drawnPose().copy();
  }

  float[] meshPointsForTest() {
    editorView.viewport.flush();
    return editorView.meshPoints.clone();
  }

  void restoreProjectDraft(final StudioProjectIO.Draft draft) {
    java.util.BitSet legacy = null;
    if(draft.edited() == null && !StudioDraftWorkflow.unverified(draft.frame())) {
      final float at = editorView.playheadKeyPos;
      final StudioPose nativePose = new StudioPose(editorView.rig.jointCount);
      editorView.clip.sample(at, nativePose);
      final StudioPose plain = new StudioPose(editorView.rig.jointCount);
      this.evaluatePreview(PoseStudioView.PreviewMode.BLENDED, at, nativePose, plain, 0f);
      final StudioPose full = new StudioPose(editorView.rig.jointCount);
      this.evaluatePreview(PoseStudioView.PreviewMode.CORRECTED, at, nativePose, full, 1f);
      final StudioPose fullBlended = new StudioPose(editorView.rig.jointCount);
      this.evaluatePreview(PoseStudioView.PreviewMode.BLENDED, at, nativePose, fullBlended, 1f);
      legacy = StudioKeyCompose.legacyEdits(draft.pose(), nativePose, plain, full, fullBlended, StudioKeyCompose.around(editorView.correctionLayer, at));
    }
    if(StudioDraftWorkflow.unverified(draft.frame()) || draft.edited() == null && legacy == null) {
      final com.google.gson.JsonObject kept = draft.frame().deepCopy();
      kept.addProperty(PoseStudioView.UNVERIFIED_DRAFT, true);
      editorView.retainedDraft = kept;
      this.applyPlayheadPose();
    } else {
      this.showFrameDraft(draft.pose(), draft.edited() != null ? draft.edited() : StudioKeyCompose.names(editorView.rig, legacy));
    }
  }

  com.google.gson.JsonObject frameDraft() {
    if(!editorView.unsavedFrameEdits || StudioDraftWorkflow.unverified(editorView.retainedDraft)) {
      return editorView.retainedDraft;
    }
    final var draft = new com.google.gson.JsonObject();
    draft.addProperty("key_pos", editorView.playheadKeyPos);
    if(editorView.clip == null) {
      editorView.pose.writePoseFields(editorView.rig, draft);
      return draft;
    }
    // The correction at full strength with only the edited channels on top, so the draft is the same whatever the preview blends.
    final java.util.BitSet edited = this.editedChannels();
    final StudioPose nativePose = new StudioPose(editorView.rig.jointCount);
    editorView.clip.sample(editorView.playheadKeyPos, nativePose);
    final StudioPose out = new StudioPose(editorView.rig.jointCount);
    this.evaluatePreview(PoseStudioView.PreviewMode.CORRECTED, editorView.playheadKeyPos, nativePose, out, 1f);
    StudioKeyCompose.copy(edited, editorView.pose, out);
    out.writePoseFields(editorView.rig, draft);
    draft.add("edited", StudioKeyCompose.names(editorView.rig, edited));
    return draft;
  }

  /** Field corrections store the root as a displacement from the native hips, as the game replays it. */
  boolean fieldRoot() {
    return editorView.clip != null && !editorView.clip.isBattle() && editorView.rig.bindVersion == 3;
  }

  void evaluatePreview(final PoseStudioView.PreviewMode mode, final float keyPos, final StudioPose nativePose, final StudioPose out, final float weight) {
    final String hand = editorView.weapon != null ? editorView.weapon.handJoint : "RightHand";
    if(mode == PoseStudioView.PreviewMode.NATIVE) {
      out.set(nativePose);
    } else if(mode == PoseStudioView.PreviewMode.BLENDED && editorView.clip.isBattle() && ReplaySupport.of(editorView.rig, editorView.clip, editorView.weapon).root() && (editorView.weapon == null || !editorView.weapon.imported)) {
      editorView.correctionLayer.evaluateBattle(keyPos, editorView.clip, nativePose, out, weight, editorView.rig, editorView.weapon);
    } else if(this.fieldRoot()) {
      editorView.correctionLayer.evaluateField(keyPos, nativePose, out, weight, editorView.rig, hand);
    } else {
      editorView.correctionLayer.evaluate(keyPos, nativePose, out, weight, editorView.rig, hand);
    }
  }

  PoseStudioView.Basis basis() {
    if(editorView.basis == null || editorView.basis.playhead() != editorView.playheadKeyPos) {
      final float at = editorView.playheadKeyPos;
      final StudioPose nativePose = new StudioPose(editorView.rig.jointCount);
      editorView.clip.sample(at, nativePose);
      final float weight = editorView.previewMode == PoseStudioView.PreviewMode.BLENDED ? editorView.correctionLayer.blendWeightAt(at) : 1f;
      final StudioPose shown = new StudioPose(editorView.rig.jointCount);
      this.evaluatePreview(editorView.previewMode, at, nativePose, shown, weight);
      java.util.BitSet locked = new java.util.BitSet();
      final boolean partly = editorView.previewMode == PoseStudioView.PreviewMode.NATIVE || editorView.previewMode == PoseStudioView.PreviewMode.BLENDED && weight < 1f - 1e-4f;
      if(partly && !editorView.correctionLayer.keyframes.isEmpty()) {
        final StudioPose full = new StudioPose(editorView.rig.jointCount);
        this.evaluatePreview(editorView.previewMode == PoseStudioView.PreviewMode.NATIVE ? PoseStudioView.PreviewMode.CORRECTED : PoseStudioView.PreviewMode.BLENDED, at, nativePose, full, 1f);
        locked = StudioKeyCompose.differing(shown, full);
      }
      locked.andNot(editorView.touched);
      editorView.basis = new PoseStudioView.Basis(at, shown, locked);
    }
    return editorView.basis;
  }

  /** What a key or draft takes from the screen: the user's edits, and what held contacts solved on channels shown at full strength. */
  java.util.BitSet editedChannels() {
    final PoseStudioView.Basis b = this.basis();
    final java.util.BitSet out = StudioKeyCompose.differing(editorView.pose, b.shown());
    out.andNot(b.locked());
    out.or(editorView.touched);
    return out;
  }

  /** Start showing the correction without discarding the pose change or restarting the active gesture. */
  void continueEditInMyEdits(final StudioPose before, final java.util.BitSet changed) {
    final StudioPose edited = editorView.pose.copy();
    editorView.pose.set(before);
    this.parkFrameDraft();
    editorView.correctionKeys.selectPreviewMode(PoseStudioView.PreviewMode.CORRECTED);
    editorView.basis = null;
    editorView.touched.clear();
    editorView.pose.set(this.basis().shown());
    if(this.retainedDraftAtPlayhead()) {
      this.overlayDraft(StudioPose.parsePoseFields(editorView.rig, editorView.retainedDraft), StudioDraftWorkflow.editedList(editorView.retainedDraft));
      editorView.unsavedFrameEdits = true;
    }
    editorView.gizmos.rememberRevealedRingPose();
    StudioKeyCompose.overlayGesture(changed, before, edited, editorView.pose);
    editorView.correctionKeys.captureActiveHandRelative();
  }

  /** Only the listed channels are the user's: a draft never claims a channel by differing from the screen. */
  private void overlayDraft(final StudioPose draft, final com.google.gson.JsonArray edited) {
    final PoseStudioView.Basis b = this.basis();
    editorView.touched = edited == null ? new java.util.BitSet() : StudioKeyCompose.parse(editorView.rig, edited);
    StudioKeyCompose.copy(editorView.touched, draft, editorView.pose);
    b.locked().andNot(editorView.touched);
  }

  static com.google.gson.JsonArray editedList(final com.google.gson.JsonObject draft) {
    return !StudioDraftWorkflow.unverified(draft) && draft.has("edited") && draft.get("edited").isJsonArray() ? draft.getAsJsonArray("edited") : null;
  }

  void setDiscardAnswerForTest(final java.util.function.Predicate<String> answer) {
    editorView.discardAnswerForTest = answer;
  }

  void markUnsavedForTest() {
    if(editorView.clip == null) {
      editorView.pose.rootOffset[0] += 0.01f;
    } else {
      editorView.unsavedFrameEdits = true;
    }
  }

  boolean confirmDiscardUnsaved(final String actionLabel) {
    return editorView.document.allow(this.authoringState(), () -> {
      final DocumentTransition.Choice choice = this.askAboutEdits(actionLabel);
      editorView.discardedPose = choice == DocumentTransition.Choice.DISCARD && editorView.clip == null;
      return choice;
    }, () -> editorView.clip != null ? editorView.documents.saveProject() : editorView.documents.writeFile(editorView.savedFile, true));
  }

  private DocumentTransition.Choice askAboutEdits(final String actionLabel) {
    if(editorView.discardAnswerForTest != null) {
      return editorView.discardAnswerForTest.test(actionLabel) ? DocumentTransition.Choice.DISCARD : DocumentTransition.Choice.CANCEL;
    }
    if(editorView.root.getScene() == null || editorView.root.getScene().getWindow() == null || !editorView.root.getScene().getWindow().isShowing()) {
      return DocumentTransition.Choice.CANCEL;
    }
    final ButtonType save = new ButtonType("Save", javafx.scene.control.ButtonBar.ButtonData.YES);
    final ButtonType discard = new ButtonType("Discard", javafx.scene.control.ButtonBar.ButtonData.NO);
    final Alert alert = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION,
      "Save your edits before you " + actionLabel + "?", save, discard, ButtonType.CANCEL);
    alert.initOwner(editorView.root.getScene().getWindow());
    alert.setTitle("Unsaved Changes");
    alert.setHeaderText("Unsaved changes");
    final ButtonType answer = alert.showAndWait().orElse(ButtonType.CANCEL);
    return answer == save ? DocumentTransition.Choice.SAVE : answer == discard ? DocumentTransition.Choice.DISCARD : DocumentTransition.Choice.CANCEL;
  }

  boolean allowDocumentReplacement(final String action) {
    return !editorView.disposed && this.confirmDiscardUnsaved(action);
  }

  void retireAfterTransition() {
    if(!editorView.disposed) {
      this.endAuthoringSession();
      editorView.dispose();
    }
  }

  void endAuthoringSession() {
    editorView.autosave.stop();
    editorView.documents.clearRecovery();
    // Without an animation the autosave is the working pose, which the next launch loads: a discarded pose must not stay there.
    if(editorView.discardedPose && Files.exists(editorView.workingFile)) {
      try {
        AuthoringFile.removeRecovery(editorView.workingFile, editorView.workingPoseRevision);
      } catch(final IOException e) {
        editorView.say("Could not remove the discarded working pose: " + e.getMessage());
      }
    }
    editorView.discardedPose = false;
  }

  void resetFrameToNative() {
    if(editorView.clip == null) {
      return;
    }
    editorView.poseEdits.forceUndoPoint();
    editorView.correctionLayer.removeAt(editorView.playheadKeyPos, 0.05f);
    // an unverified older draft goes only through Discard draft
    final boolean clearsDraft = (editorView.unsavedFrameEdits || this.retainedDraftAtPlayhead()) && !StudioDraftWorkflow.unverified(editorView.retainedDraft);
    editorView.unsavedFrameEdits = false;
    if(clearsDraft) {
      editorView.retainedDraft = null;
    }
    this.applyPlayheadPose();
    editorView.say(String.format("Cleared the corrective key at frame %.1f: back to the loaded %s baseline", editorView.playheadKeyPos, editorView.clip.isProduction() ? "PRODUCTION" : "NATIVE"));
  }

  boolean retainedDraftAtPlayhead() {
    return editorView.retainedDraft != null && editorView.retainedDraft.has("key_pos")
      && editorView.retainedDraft.get("key_pos").getAsFloat() == editorView.playheadKeyPos;
  }

  boolean hasRetainedDraftAway() {
    return editorView.clip != null && !editorView.unsavedFrameEdits && editorView.retainedDraft != null && editorView.retainedDraft.has("key_pos");
  }

  Float retainedDraftKeyPos() {
    return editorView.retainedDraft != null && editorView.retainedDraft.has("key_pos") ? editorView.retainedDraft.get("key_pos").getAsFloat() : null;
  }

  static String formatDraftKeyPos(final float keyPos) {
    if(Math.abs(keyPos - Math.round(keyPos)) <= 1e-6f) {
      return String.format(java.util.Locale.ROOT, "%.1f", keyPos);
    }
    String s = String.format(java.util.Locale.ROOT, "%.4f", keyPos);
    while(s.endsWith("0") && !s.endsWith(".0")) {
      s = s.substring(0, s.length() - 1);
    }
    if(Math.abs(Float.parseFloat(s) - Math.round(keyPos)) <= 1e-6f) {
      return Float.toString(keyPos);
    }
    return s;
  }

  boolean returnToRetainedDraft() {
    if(editorView.clip == null || editorView.retainedDraft == null || !editorView.retainedDraft.has("key_pos")) {
      return false;
    }
    editorView.timelineControls.setPlaying(false);
    final float exactPos = editorView.retainedDraft.get("key_pos").getAsFloat();
    if(editorView.previewMode == PoseStudioView.PreviewMode.NATIVE) {
      editorView.correctionKeys.setPreviewMode(PoseStudioView.PreviewMode.BLENDED);   // Original preview hides drafts
    }
    this.setPlayheadKeyPos(exactPos);
    editorView.say("Returned to retained frame draft at key " + StudioDraftWorkflow.formatDraftKeyPos(exactPos));
    return true;
  }

  boolean discardFrameDraft() {
    if(editorView.clip == null || (!editorView.unsavedFrameEdits && editorView.retainedDraft == null)) {
      return false;
    }
    editorView.poseEdits.forceUndoPoint();
    editorView.unsavedFrameEdits = false;
    editorView.retainedDraft = null;
    this.applyPlayheadPose();
    editorView.timelineControls.updateTimelineUi();
    editorView.autosave.playFromStart();
    editorView.say("Discarded unsaved frame draft");
    return true;
  }

  void setDraftConflictAnswerForTest(final java.util.function.Supplier<PoseStudioView.DraftConflictChoice> answer) {
    editorView.draftConflictAnswerForTest = answer;
  }

  String draftNoticeTextForTest() {
    return editorView.unsavedLabel.getText();
  }

  boolean returnToDraftVisibleForTest() {
    return editorView.btnReturnToDraft.isVisible();
  }

  boolean discardDraftVisibleForTest() {
    return editorView.btnDiscardDraft.isVisible();
  }

  PoseStudioView.DraftConflictChoice askAboutRetainedDraftConflict(final float retainedPos) {
    if(editorView.draftConflictAnswerForTest != null) {
      return editorView.draftConflictAnswerForTest.get();
    }
    if(editorView.root.getScene() == null || editorView.root.getScene().getWindow() == null || !editorView.root.getScene().getWindow().isShowing()) {
      return PoseStudioView.DraftConflictChoice.CANCEL;
    }
    final ButtonType ret = new ButtonType("Return to draft", javafx.scene.control.ButtonBar.ButtonData.YES);
    final ButtonType disc = new ButtonType("Discard draft and edit here", javafx.scene.control.ButtonBar.ButtonData.NO);
    final Alert alert = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION,
      "An unsaved frame draft is retained at key " + StudioDraftWorkflow.formatDraftKeyPos(retainedPos)
        + ". Return to it, discard it to edit key " + StudioDraftWorkflow.formatDraftKeyPos(editorView.playheadKeyPos) + ", or cancel?",
      ret, disc, ButtonType.CANCEL);
    alert.initOwner(editorView.root.getScene().getWindow());
    alert.setTitle("Retained Frame Draft");
    alert.setHeaderText("Retained frame draft at key " + StudioDraftWorkflow.formatDraftKeyPos(retainedPos));
    final ButtonType answer = alert.showAndWait().orElse(ButtonType.CANCEL);
    return answer == ret ? PoseStudioView.DraftConflictChoice.RETURN_TO_DRAFT
      : answer == disc ? PoseStudioView.DraftConflictChoice.DISCARD_AND_EDIT : PoseStudioView.DraftConflictChoice.CANCEL;
  }

  void setPlayheadKeyPos(final float keyPos) {
    if(editorView.clip == null) {
      return;
    }
    final int last = editorView.clip.keyframeCount() - 1;
    editorView.retainedDraft = this.frameDraft();
    editorView.playheadKeyPos = Math.max(0f, Math.min(last, keyPos));
    editorView.unsavedFrameEdits = false;
    this.applyPlayheadPose();
  }

  void showFrameDraft(final StudioPose draft, final com.google.gson.JsonArray edited) {
    editorView.basis = null;
    editorView.touched = new java.util.BitSet();
    editorView.pose.set(this.basis().shown());
    this.overlayDraft(draft, edited);
    editorView.correctionKeys.captureActiveHandRelative();
    editorView.shownPose = editorView.pose.copy();
    editorView.dirty = true;
    editorView.unsavedFrameEdits = true;
  }

  static boolean samePose(final StudioPose a, final StudioPose b) {
    if(a.ground != b.ground || !StudioDraftWorkflow.close(a.rootOffset, b.rootOffset, 1e-5f) || !StudioDraftWorkflow.close(a.weaponPos, b.weaponPos, 1e-5f) || !StudioDraftWorkflow.close(a.weaponEuler, b.weaponEuler, 1e-3f)) {
      return false;
    }
    for(int j = 0; j < a.euler.length; j++) {
      if(!StudioDraftWorkflow.close(a.euler[j], b.euler[j], 1e-3f)) {
        return false;
      }
    }
    return true;
  }

  private static boolean close(final float[] a, final float[] b, final float tolerance) {
    return Math.abs(a[0] - b[0]) <= tolerance && Math.abs(a[1] - b[1]) <= tolerance && Math.abs(a[2] - b[2]) <= tolerance;
  }

  void applyPlayheadPose() {
    if(editorView.clip == null) {
      return;
    }
    this.parkFrameDraft();
    editorView.basis = null;
    editorView.touched = new java.util.BitSet();
    editorView.pendingGesture = null;
    editorView.samplingClip = true;
    try {
      editorView.clip.sample(editorView.playheadKeyPos, editorView.nativeSamplePose);
      editorView.pose.set(this.basis().shown());
      // Redrawing the frame a draft belongs to (preview or blend change) must keep showing the draft.
      final boolean draftHere = !editorView.playing && editorView.previewMode != PoseStudioView.PreviewMode.NATIVE && this.retainedDraftAtPlayhead();
      if(draftHere) {
        // a held older draft lists no channels, so none of it reaches the working pose (see drawnPose)
        this.overlayDraft(StudioPose.parsePoseFields(editorView.rig, editorView.retainedDraft), StudioDraftWorkflow.editedList(editorView.retainedDraft));
      }
      editorView.correctionKeys.captureActiveHandRelative();
      editorView.viewport.markDirty();
      editorView.unsavedFrameEdits = draftHere;
      if(editorView.ikMode && editorView.activeIkLimb != null) {
        editorView.gizmos.initIkLimbFromPose(editorView.activeIkLimb);
      }
    } finally {
      editorView.samplingClip = false;
    }
    editorView.shownPose = editorView.pose.copy();
    editorView.inspector.refreshControls();
    editorView.timelineControls.updateTimelineUi();
  }

  void parkFrameDraft() {
    if(editorView.unsavedFrameEdits) {
      editorView.retainedDraft = this.frameDraft();
      editorView.unsavedFrameEdits = false;
    }
  }
}
