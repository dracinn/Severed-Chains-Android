package legend.game.posestudio;

import legend.game.posestudio.PoseStudioView.PreviewMode;
import legend.game.posestudio.PoseStudioView.GuidedTask;
import legend.game.posestudio.PoseStudioView.DraftConflictChoice;
import javafx.geometry.Point2D;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Spinner;
import javafx.scene.input.MouseEvent;
import javafx.scene.shape.MeshView;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Studio command surface used by the app, other panels, and fixture drivers.
 * The window binds the controls while each workflow implements its own commands.
 */
public abstract class StudioEditorCommands {
  StudioEditorCommands() { }

  abstract PoseStudioView editorView();

  boolean importConfirmDiscard(final String what) {
    return editorView().drafts.confirmDiscardUnsaved(what);
  }

  /** The open document as it is now; compare with equals to detect edits made while background work ran. */
  Object authoringStamp() {
    return editorView().drafts.authoringState();
  }

  /** The latest live snapshot of this window's connection, or null when not connected. */
  LiveSnapshot explorerLive() {
    return editorView().liveGame.snapshot();
  }

  boolean hasLiveConnection() {
    return editorView().liveGame.hasConnection();
  }

  void reconnectLiveContext(final PoseStudioView previous) {
    editorView().liveGame.reconnectFrom(previous.liveGame);
  }

  /** Chooses the live character and asks the game for the pose it is drawing (the existing Capture Current Pose). */
  void explorerCapture(final String instanceId) {
    editorView().liveGame.captureInstance(instanceId);
  }

  void tagForImport(final javafx.scene.Node n, final ExperienceMode min, final String name) {
    editorView().experience.tag(n, min, name);
  }

  void importWeaponChanged() {
    editorView().viewport.updateOverlay();
  }

  public boolean hasUnsavedChanges() {
    return editorView().drafts.hasUnsavedChanges();
  }

  javafx.beans.property.ReadOnlyStringProperty documentTitleProperty() {
    return editorView().drafts.documentTitleProperty();
  }

  StudioPose drawnPoseForTest() {
    return editorView().drafts.drawnPoseForTest();
  }

  float[] meshPointsForTest() {
    return editorView().drafts.meshPointsForTest();
  }

  void setDiscardAnswerForTest(final java.util.function.Predicate<String> answer) {
    editorView().drafts.setDiscardAnswerForTest(answer);
  }

  /** Test hook (Phase 13): marks an unsaved edit as an interactive edit would. */
  void markUnsavedForTest() {
    editorView().drafts.markUnsavedForTest();
  }

  boolean allowDocumentReplacement(final String action) {
    return editorView().drafts.allowDocumentReplacement(action);
  }

  void retireAfterTransition() {
    editorView().drafts.retireAfterTransition();
  }

  void endAuthoringSession() {
    editorView().drafts.endAuthoringSession();
  }

  public void markDirty() {
    editorView().viewport.markDirty();
  }

  /**
   * Re-skins the shown pose after the rig's skin weights were swapped in memory (Weight Optimizer V3 preview). Unlike {@link #markDirty()} it neither enforces contacts nor writes the pose into the
   * active keyframe, so previewing a skin can never change or prompt about the user's draft.
   */
  void refreshAfterSkinSwap() {
    editorView().viewport.refreshAfterSkinSwap();
  }

  /** Applies a pending pose change to the model and overlays (called once per frame; tests call it directly). */
  public void flush() {
    editorView().viewport.flush();
  }

  void updateTrajectoryOverlay() {
    editorView().viewport.updateTrajectoryOverlay();
  }

  /** Screen position (scene coordinates) of a point in the rig's source frame; null if it is behind the camera. Used by tests to aim synthetic mouse events. */
  public Point2D projectToScene(final Vector3f src) {
    return editorView().viewport.projectToScene(src);
  }

  /** Looks at the model from the given direction in source coordinates. */
  public void lookFrom(final Vector3f dir) {
    editorView().viewport.lookFrom(dir);
  }

  /** The three gizmo rings (X, Y, Z), for tests. */
  public MeshView ring(final int k) {
    return editorView().viewport.ring(k);
  }

  /** Centre of the gizmo and the world axis and radius (metres) of ring k, for tests. */
  public Vector3f[] ringGeometry(final int k) {
    return editorView().viewport.ringGeometry(k);
  }

  public Matrix3f[] rotationsNow() {
    return editorView().viewport.rotationsNow();
  }

  public void select(final int j) {
    editorView().viewport.select(j);
  }

  void tag(final javafx.scene.Node n, final ExperienceMode min, final String name) {
    editorView().experience.tag(n, min, name);
  }

  void rule(final String name, final javafx.scene.Node n, final java.util.function.BooleanSupplier shown) {
    editorView().experience.rule(name, n, shown);
  }

  public ExperienceMode experienceMode() {
    return editorView().experience.experienceMode();
  }

  /** Test and inspection hook: is the named control currently shown (visible and laid out)? Unknown names are false. */
  boolean isControlShown(final String name) {
    return editorView().experience.isControlShown(name);
  }

  java.util.Set<String> controlNames() {
    return editorView().experience.controlNames();
  }

  /** Switches the interface level. Only visibility and wording change; the choice is saved to the separate preference file. */
  public void setExperienceMode(final ExperienceMode m) {
    editorView().experience.setExperienceMode(m);
  }

  void applyExperienceMode() {
    editorView().experience.applyExperienceMode();
  }

  /** Test hook: the wording of a limb in the lists. */
  String limbLabel(final StudioIK.Limb l) {
    return editorView().experience.limbLabel(l);
  }

  /** The text shown for the active scope's effect (test hook). */
  String scopeEffectText() {
    return editorView().experience.scopeEffectText();
  }

  /** Null when the task works for the loaded character and animation, otherwise the plain-English reason it is unavailable. */
  public String guidedTaskUnavailable(final GuidedTask t) {
    return editorView().experience.guidedTaskUnavailable(t);
  }

  /**
   * Starts a guided task: selects the existing tool, shows the correction scope it uses and says what a saved key will change. Returns the guidance text, or the reason it is unavailable. Nothing is
   * saved and no key is created; the scope shown is the scope that is active. May raise the view level to Intermediate when the task needs controls that level shows (and says so).
   */
  public String startGuidedTask(final GuidedTask t) {
    return editorView().experience.startGuidedTask(t);
  }

  /** The help topic for where the user is working (F1). */
  String contextHelpTopic() {
    return editorView().experience.contextHelpTopic();
  }

  /** The animation's name in plain words when it can be read reliably from the clip file name (e.g. "double-slash-16.anim.json" -> "Double slash (slot 16)"); the file name and slot stay in the technical details. */
  String friendlyClipName() {
    return editorView().experience.friendlyClipName();
  }

  ReplaySupport replaySupport() {
    return editorView().experience.replaySupport();
  }

  /**
   * Outside Advanced, a key whose scope would include something the game does not replay for this character (weapon of a bow, whole-character position of a bow or of Dart's older body, anything for Dart's
   * older body) is refused with the reason, so the simpler views cannot author it by accident. Null when the key is fine. Advanced keeps the full existing behaviour.
   */
  String authoringBlocked() {
    return editorView().correctionKeys.authoringBlocked();
  }

  /** Capability state that depends on the loaded animation and the selection: floor lock hidden for battle animations outside Advanced, whole-character sliders off where the game would ignore them, the replay note. */
  void updateCapabilityState() {
    editorView().experience.updateCapabilityState();
  }

  /** The short instructions for the active guided task, shown at the top of the inspector (the task's own description and steps, and the scope line). */
  void updateGuidePanel() {
    editorView().experience.updateGuidePanel();
  }

  GuidedTask activeGuidedTask() {
    return editorView().experience.activeGuidedTask();
  }

  /** Everything an experience-mode switch must not change, as one string: pose, corrective keys and blend settings, selection, playhead, scope and region, switches, weapon constraint, undo/redo depth. */
  String editingFingerprint() {
    return editorView().experience.editingFingerprint();
  }

  java.util.List<String> visibleTabTitles() {
    return editorView().experience.visibleTabTitles();
  }

  /** The current text of a named control (buttons, check boxes, toggles); null for unknown names. */
  String labelOf(final String name) {
    return editorView().experience.labelOf(name);
  }

  String timeLabelText() {
    return editorView().experience.timeLabelText();
  }

  boolean wrapsText(final String name) {
    return editorView().experience.wrapsText(name);
  }

  /** Labels sitting directly in a vertical box of an inspector tab that would cut long text off (should be empty). */
  java.util.List<String> unwrappedInspectorLabels() {
    return editorView().experience.unwrappedInspectorLabels();
  }

  String labelOfText(final String name) {
    return editorView().experience.labelOfText(name);
  }

  String statusText() {
    return editorView().experience.statusText();
  }

  java.util.List<String> partsListItems() {
    return editorView().experience.partsListItems();
  }

  void closeGuideForTest() {
    editorView().experience.closeGuideForTest();
  }

  void selectInspectorTabForTest(final int index) {
    editorView().experience.selectInspectorTabForTest(index);
  }

  StudioCorrectionLayer.Scope currentScope() {
    return editorView().experience.currentScope();
  }

  void setTimelineMoreOptions(final boolean on) {
    editorView().experience.setTimelineMoreOptions(on);
  }

  /** A large, high-contrast banner above the timeline for an action that did nothing (refusals), so it is not missed in the small status line. Fades after a few seconds. */
  void notice(final String text) {
    editorView().poseEdits.notice(text);
  }

  /** Test hook: the Anatomical limits switch (on by default; range adjustments hold values at the limits while it is on). */
  public void setAnatomicalLimits(final boolean on) {
    editorView().poseEdits.setAnatomicalLimits(on);
  }

  /** Sets a joint's Euler angles (limits applied when enabled), mirrors if asked, and schedules the redraw and autosave. */
  public void setEuler(final int j, final float x, final float y, final float z) {
    editorView().poseEdits.setEuler(j, x, y, z);
  }

  public void undo() {
    editorView().poseEdits.undo();
  }

  public void redo() {
    editorView().poseEdits.redo();
  }

  /** Applies a verified Stage 2 auto-fix plan as a single undoable command on the active correction layer. */
  boolean applyAutoFixPlan(final StudioAutoFix.AutoFixPlan plan) {
    return editorView().poseEdits.applyAutoFixPlan(plan);
  }

  public void resetAll() {
    editorView().poseEdits.resetAll();
  }

  public void resetSelected() {
    editorView().poseEdits.resetSelected();
  }

  /** Mouse ray in the rig's source frame: {origin, direction}. */
  public Vector3f[] rayFor(final double px, final double py) {
    return editorView().gizmos.rayFor(px, py);
  }

  /** Starts a drag of ring {@code axis} at the given pixel position in the viewport. */
  public void beginRingDrag(final int axis, final double px, final double py) {
    editorView().gizmos.beginRingDrag(axis, px, py);
  }

  /** Continues the ring drag with the mouse at the given viewport position. */
  public void dragRing(final double px, final double py) {
    editorView().gizmos.dragRing(px, py);
  }

  /** The gizmo maths: rotate the selected joint by {@code angle} (radians) about the ring axis fixed at drag start, from the pose at drag start. */
  public void rotateAboutAxis(final float angle) {
    editorView().gizmos.rotateAboutAxis(angle);
  }

  /** Test hook: pick ring {@code axis} and rotate it by {@code degrees} as a drag would. */
  public void dragRingByAngle(final int axis, final float degrees) {
    editorView().gizmos.dragRingByAngle(axis, degrees);
  }

  public void endRingDrag() {
    editorView().gizmos.endRingDrag();
  }

  public boolean isIkMode() {
    return editorView().gizmos.isIkMode();
  }

  public StudioIK.SolveResult ikResult() {
    return editorView().gizmos.ikResult();
  }

  public void setIkMode(final boolean enabled) {
    editorView().gizmos.setIkMode(enabled);
  }

  public void selectIkLimb(final StudioIK.Limb limb) {
    editorView().gizmos.selectIkLimb(limb);
  }

  public void setIkMaintainOrientation(final boolean maintain) {
    editorView().gizmos.setIkMaintainOrientation(maintain);
  }

  public void setIkPoleRollDegrees(final float deg) {
    editorView().gizmos.setIkPoleRollDegrees(deg);
  }

  public void setIkTargetWorld(final Vector3f targetWorld) {
    editorView().gizmos.setIkTargetWorld(targetWorld);
  }

  public void resetIkTarget() {
    editorView().gizmos.resetIkTarget();
  }

  public void beginIkDrag(final int axis, final double px, final double py) {
    editorView().gizmos.beginIkDrag(axis, px, py);
  }

  public void dragIk(final double px, final double py) {
    editorView().gizmos.dragIk(px, py);
  }

  public void endIkDrag() {
    editorView().gizmos.endIkDrag();
  }

  void setObserving(final boolean value) {
    editorView().liveGame.setObserving(value);
  }

  boolean applyLiveSessionFieldText() {
    return editorView().liveGame.applyLiveSessionFieldText();
  }

  void setLiveSessionFile(final Path p) {
    editorView().liveGame.setLiveSessionFile(p);
  }

  public void liveConnect() {
    editorView().liveGame.liveConnect();
  }

  public void liveDisconnect() {
    editorView().liveGame.liveDisconnect();
  }

  public void liveShutdown() {
    editorView().liveGame.liveShutdown();
  }

  String livePreviewBlocked() {
    return editorView().liveGame.livePreviewBlocked();
  }

  public void livePreviewInGame() {
    editorView().liveGame.livePreviewInGame();
  }

  public void liveRestoreProduction() {
    editorView().liveGame.liveRestoreProduction();
  }

  public void liveCaptureNow() {
    editorView().liveGame.liveCaptureNow();
  }

  String liveImportBlocked() {
    return editorView().liveGame.liveImportBlocked();
  }

  StudioKeyOps.Result importCapturedPose(final boolean replace) {
    return editorView().liveGame.importCapturedPose(replace);
  }

  String livePreviewStatusText(final LiveSnapshot.Instance sel) {
    return editorView().liveGame.livePreviewStatusText(sel);
  }

  String liveCaptureStatusText() {
    return editorView().liveGame.liveCaptureStatusText();
  }

  public void selftestLive() {
    editorView().liveGame.selftestLive();
  }

  javafx.scene.control.TextField liveSessionFieldForTest() {
    return editorView().liveGame.liveSessionFieldForTest();
  }

  Button liveConnectButtonForTest() {
    return editorView().liveGame.liveConnectButtonForTest();
  }

  Path liveSessionFileForTest() {
    return editorView().liveGame.liveSessionFileForTest();
  }

  void setSessionForTest(final Path p) {
    editorView().liveGame.setSessionForTest(p);
  }

  String liveDiagnosticsForTest() {
    return editorView().liveGame.liveDiagnosticsForTest();
  }

  int liveInstanceCountForTest() {
    return editorView().liveGame.liveInstanceCountForTest();
  }

  void selectLiveInstanceForTest(final String id) {
    editorView().liveGame.selectLiveInstanceForTest(id);
  }

  LiveGameClient liveClientForTest() {
    return editorView().liveGame.liveClientForTest();
  }

  void setLiveClientFactoryForTest(final java.util.function.BiFunction<Path, LiveGameClient.Listener, LiveGameClient> f) {
    editorView().liveGame.setLiveClientFactoryForTest(f);
  }

  void setLiveRegistryDirForTest(final Path dir) {
    editorView().liveGame.setLiveRegistryDirForTest(dir);
  }

  void setLiveAutoClientFactoryForTest(final java.util.function.BiFunction<LiveGameClient.SessionResolver, LiveGameClient.Listener, LiveGameClient> f) {
    editorView().liveGame.setLiveAutoClientFactoryForTest(f);
  }

  java.util.List<String> liveGameChoicesForTest() {
    return editorView().liveGame.liveGameChoicesForTest();
  }

  boolean liveGameChoiceVisibleForTest() {
    return editorView().liveGame.liveGameChoiceVisibleForTest();
  }

  void chooseLiveGameForTest(final int index) {
    editorView().liveGame.chooseLiveGameForTest(index);
  }

  String livePreviewStatusForTest() {
    return editorView().liveGame.livePreviewStatusForTest();
  }

  String liveCaptureStatusForTest() {
    return editorView().liveGame.liveCaptureStatusForTest();
  }

  boolean liveButtonDisabledForTest(final String which) {
    return editorView().liveGame.liveButtonDisabledForTest(which);
  }

  boolean liveNodeVisibleForTest(final String id) {
    return editorView().liveGame.liveNodeVisibleForTest(id);
  }

  void setLiveCaptureForTest(final com.google.gson.JsonObject c) {
    editorView().liveGame.setLiveCaptureForTest(c);
  }

  public boolean livePinCurrent() {
    return editorView().liveGame.livePinCurrent();
  }

  LiveSnapshot.Instance liveLatchedForTest() {
    return editorView().liveGame.liveLatchedForTest();
  }

  public boolean livePinRecent() {
    return editorView().liveGame.livePinRecent();
  }

  boolean livePinRecentAt(final int idx) {
    return editorView().liveGame.livePinRecentAt(idx);
  }

  java.util.List<LiveSnapshot.Instance> liveRecentForTest(final String character) {
    return editorView().liveGame.liveRecentForTest(character);
  }

  void applyInstalledCorrection(final Path corrFile, final String displayName, final BattleTimelineResolver.CorrectionState corrState) {
    editorView().documents.applyInstalledCorrection(corrFile, displayName, corrState);
  }

  public boolean liveOpenFullTimeline() {
    return editorView().liveGame.liveOpenFullTimeline();
  }

  void injectLiveForTest(final LiveGameClient.Status status, final LiveSnapshot snap) {
    editorView().liveGame.injectLiveForTest(status, snap);
  }

  String liveCompatibilityText(final LiveSnapshot.Instance i) {
    return editorView().liveGame.liveCompatibilityText(i);
  }

  String liveInfoText() {
    return editorView().liveGame.liveInfoText();
  }

  String liveStatusText() {
    return editorView().liveGame.liveStatusText();
  }

  String liveFollowIncompatibility(final LiveSnapshot.Instance sel) {
    return editorView().liveGame.liveFollowIncompatibility(sel);
  }

  public void liveStopFollowing() {
    editorView().liveGame.liveStopFollowing();
  }

  void setLiveFollowForTest(final boolean on) {
    editorView().liveGame.setLiveFollowForTest(on);
  }

  String liveFollowStatusForTest() {
    return editorView().liveGame.liveFollowStatusForTest();
  }

  String liveGameStatusForTest() {
    return editorView().liveGame.liveGameStatusForTest();
  }

  String liveSyncInfoForTest() {
    return editorView().liveGame.liveSyncInfoForTest();
  }

  boolean liveGameButtonDisabledForTest(final String which) {
    return editorView().liveGame.liveGameButtonDisabledForTest(which);
  }

  long liveFollowMovesForTest() {
    return editorView().liveGame.liveFollowMovesForTest();
  }

  public void liveGamePause() {
    editorView().liveGame.liveGamePause();
  }

  public void liveGameResume() {
    editorView().liveGame.liveGameResume();
  }

  public void liveGameStep(final boolean key) {
    editorView().liveGame.liveGameStep(key);
  }

  void refreshLive() {
    editorView().liveGame.refreshLive();
  }

  /** Height of the reference plane in scene coordinates (metres): the user's value, or the rig's rest floor. */
  public float contactPlaneHeight() {
    return editorView().contactEdits.contactPlaneHeight();
  }

  /** Why a contact cannot be planted or locked now, or null. Never silently disables another constraint. */
  public String contactBlocked(final StudioIK.Limb limb) {
    return editorView().contactEdits.contactBlocked(limb);
  }

  /** Screenshot hook (selftest only): plants the listed limbs (e.g. "LEFT_LEG,RIGHT_LEG"), then moves the pelvis down by {@code rootDy} metres. */
  public void selftestContacts(final String limbs, final float rootDy, final boolean plane) {
    editorView().contactEdits.selftestContacts(limbs, rootDy, plane);
  }

  /** Captures where the contact point is now and holds it there ("Plant Foot" / "Anchor Hand"). One undo step. */
  public boolean plantContact(final StudioIK.Limb limb) {
    return editorView().contactEdits.plantContact(limb);
  }

  /** Holds a previously captured spot again (after Release). Plants at the current position when nothing was captured. */
  public boolean lockContact(final StudioIK.Limb limb) {
    return editorView().contactEdits.lockContact(limb);
  }

  /** Stops holding the contact; the limb stays where it is and the spot is remembered. One undo step. */
  public void releaseContact(final StudioIK.Limb limb) {
    editorView().contactEdits.releaseContact(limb);
  }

  /** Forgets the contact entirely (spot, offset and orientation lock). */
  public void resetContact(final StudioIK.Limb limb) {
    editorView().contactEdits.resetContact(limb);
  }

  /** Re-captures the contact point at its current position (keeps the lock state). */
  public void recaptureContact(final StudioIK.Limb limb) {
    editorView().contactEdits.recaptureContact(limb);
  }

  /** Moves the held spot (scene coordinates, metres). The limb follows when it can reach; otherwise it is reported, not stretched. */
  public void setContactTarget(final StudioIK.Limb limb, final Vector3f worldM) {
    editorView().contactEdits.setContactTarget(limb, worldM);
  }

  /** Puts the held spot on the reference plane (keeps its horizontal position). */
  public void snapContactToPlane(final StudioIK.Limb limb) {
    editorView().contactEdits.snapContactToPlane(limb);
  }

  public void setContactPlaneHeight(final float metres) {
    editorView().contactEdits.setContactPlaneHeight(metres);
  }

  public void setContactPlaneVisible(final boolean visible) {
    editorView().contactEdits.setContactPlaneVisible(visible);
  }

  /** Keeps the foot's or hand's own angle fixed while the limb moves (uses StudioIK's orientation support). Reported when the wrist or ankle limit prevents it. */
  public void setContactOrientationLock(final StudioIK.Limb limb, final boolean on) {
    editorView().contactEdits.setContactOrientationLock(limb, on);
  }

  /** Sets how far below the foot joint the sole is (cm), then re-captures so nothing jumps. Marks the offset as set by hand. */
  public void setContactSoleDrop(final StudioIK.Limb limb, final float cm) {
    editorView().contactEdits.setContactSoleDrop(limb, cm);
  }

  /** Why contacts cannot be applied to keys now, or null. */
  public String contactApplyBlocked() {
    return editorView().contactEdits.contactApplyBlocked();
  }

  /** What Apply would do, without changing anything (a dry run on a copy of the layer). */
  public StudioContactApply.Plan previewContactApply(final java.util.List<Float> positions, final boolean allowNewKeys) {
    return editorView().contactEdits.previewContactApply(positions, allowNewKeys);
  }

  /**
   * Applies the held contacts to the given key positions as ONE undo step: the joints of the held limbs that change become ordinary active joints of the key; a position with no key gets a new key only when
   * {@code allowNewKeys} (the user explicitly authorised it). Root, weapon and unrelated joints are untouched; unreachable keys are skipped. Returns null when refused.
   */
  public StudioContactApply.Plan applyContactsToKeys(final java.util.List<Float> positions, final boolean allowNewKeys) {
    return editorView().contactEdits.applyContactsToKeys(positions, allowNewKeys);
  }

  String contactStatusText() {
    return editorView().contactPanel.contactStatusText();
  }

  void refreshContactUi() {
    editorView().contactPanel.refreshContactUi();
  }

  /** The held contacts as one string, for the experience-mode and persistence checks. */
  String contactsFingerprint() {
    return editorView().contactEdits.contactsFingerprint();
  }

  public StudioWeaponConstraint weaponConstraint() {
    return editorView().poseEdits.weaponConstraint();
  }

  public void setWeaponConstraintMode(final StudioWeaponConstraint.Mode mode) {
    editorView().poseEdits.setWeaponConstraintMode(mode);
  }

  public void captureWeaponGrip(final boolean primaryGrip) {
    editorView().poseEdits.captureWeaponGrip(primaryGrip);
  }

  public void solveWeaponConstraint() {
    editorView().poseEdits.solveWeaponConstraint();
  }

  public void setWeaponTransform(final float[] posM, final float[] eulerDeg) {
    editorView().poseEdits.setWeaponTransform(posM, eulerDeg);
  }

  public int bakeGripConstraints(final int startKey, final int endKey, final float step) {
    return editorView().poseEdits.bakeGripConstraints(startKey, endKey, step);
  }

  /**
   * Phase 9 timeline shortcuts (none of them is used by the earlier controls): Ctrl+A select all keys, Ctrl+C copy, Ctrl+V paste at the playhead, Ctrl+D duplicate, Ctrl+I import pose, Delete delete selected,
   * Esc clear selection, Alt+Left/Right nudge selected keys (Shift: whole key), Left/Right step a frame, Home/End jump to the playback range ends, Ctrl+Left/Right previous/next corrective key,
   * +/- timeline zoom, 0 zoom to fit (or to the selection), F zoom to the selection.
   */
  boolean handleTimelineShortcut(final javafx.scene.input.KeyEvent e) {
    return editorView().timelineControls.handleTimelineShortcut(e);
  }

  /** Moves the playhead to the previous or next corrective key. */
  public void stepCorrectiveKey(final int dir) {
    editorView().timelineControls.stepCorrectiveKey(dir);
  }

  void commitPendingFadeEdits() {
    editorView().timelineControls.commitPendingFadeEdits();
  }

  Spinner<Double> fadeSpinnerForTest(final int index) {
    return editorView().timelineControls.fadeSpinnerForTest(index);
  }

  /** Moves the selected weapon or, for any other selection, the whole figure (root offset) along one axis, in centimetres. Package-visible as a test hook for the real authoring path. */
  void moveFromControls(final int axis, final float centimetres) {
    editorView().poseEdits.moveFromControls(axis, centimetres);
  }

  /** Snaps the weapon grip (or origin when no grip offset is declared) to the given posed hand joint/palm point (in source metres). */
  public void snapWeaponToHand(final String jointName, final float[] localPoint) {
    editorView().poseEdits.snapWeaponToHand(jointName, localPoint);
  }

  /** Aligns the weapon shaft (the prop's declared shaft axis, +X by default) from the lower hand (handJoint2) to the upper hand (handJoint) and snaps to the upper hand. */
  public void aimWeaponTwoHand() {
    editorView().poseEdits.aimWeaponTwoHand();
  }

  /** Sets the pelvis offset in metres (test hook and scripting). */
  public void setRootOffset(final float x, final float y, final float z) {
    editorView().poseEdits.setRootOffset(x, y, z);
  }

  /** Number of undo steps (test and inspection hook). */
  int undoDepth() {
    return editorView().documents.undoDepth();
  }

  public void setPlaying(final boolean playing) {
    editorView().timelineControls.setPlaying(playing);
  }

  public void stepKeyframe(final int delta) {
    editorView().timelineControls.stepKeyframe(delta);
  }

  /** Steps by {@code deltaTicks} native playback ticks (2 native ticks per native keyframe). */
  public void stepFrame(final int deltaTicks) {
    editorView().timelineControls.stepFrame(deltaTicks);
  }

  int rangeStart() {
    return editorView().timelineControls.rangeStart();
  }

  int rangeEnd() {
    return editorView().timelineControls.rangeEnd();
  }

  void pressTimelineTrack(final MouseEvent e) {
    editorView().timelineControls.pressTimelineTrack(e);
  }

  void dragTimelineTrack(final MouseEvent e) {
    editorView().timelineControls.dragTimelineTrack(e);
  }

  void releaseTimelineTrack() {
    editorView().timelineControls.releaseTimelineTrack();
  }

  boolean isTimelineKeySelected(final float keyPos) {
    return editorView().timelineControls.isTimelineKeySelected(keyPos);
  }

  public void zoomToSelectionOrFit() {
    editorView().timelineControls.zoomToSelectionOrFit();
  }

  public void setPreviewMode(final PreviewMode mode) {
    editorView().correctionKeys.setPreviewMode(mode);
  }

  public void insertOrUpdateCorrectiveKey() {
    editorView().correctionKeys.insertOrUpdateCorrectiveKey();
  }

  /** Test hook: the Scope box value (the Scope: dropdown in the edit row). */
  public void setScope(final StudioCorrectionLayer.Scope scope) {
    editorView().correctionKeys.setScope(scope);
  }

  /** The positions of the selected corrective keys (ascending). */
  public java.util.List<Float> selectedKeyPositions() {
    return editorView().correctionKeys.selectedKeyPositions();
  }

  public void clearKeySelection() {
    editorView().correctionKeys.clearKeySelection();
  }

  public void selectAllKeys() {
    editorView().correctionKeys.selectAllKeys();
  }

  /** Click semantics on a corrective key: plain click selects only it; Ctrl toggles it; Shift selects the range from the anchor (the last plain or Ctrl click). */
  public void selectKey(final float keyPos, final boolean ctrl, final boolean shift) {
    editorView().correctionKeys.selectKey(keyPos, ctrl, shift);
  }

  /** The keys an operation acts on: the selection, or the key at the playhead when nothing is selected. */
  java.util.List<Float> operandKeys() {
    return editorView().correctionKeys.operandKeys();
  }

  public StudioKeyOps.Result deleteSelectedKeys() {
    return editorView().correctionKeys.deleteSelectedKeys();
  }

  public void deleteCorrectiveKey() {
    editorView().correctionKeys.deleteCorrectiveKey();
  }

  public StudioKeyOps.Result copySelectedKeys() {
    return editorView().correctionKeys.copySelectedKeys();
  }

  public void copyCorrectiveKey() {
    editorView().correctionKeys.copyCorrectiveKey();
  }

  /** Pastes the copied keys with the earliest one on the playhead (spacing preserved). A key already there refuses the paste; nothing is overwritten silently. */
  public StudioKeyOps.Result pasteKeys() {
    return editorView().correctionKeys.pasteKeys();
  }

  public void pasteCorrectiveKey() {
    editorView().correctionKeys.pasteCorrectiveKey();
  }

  public StudioKeyOps.Result duplicateSelectedKeys(final float offset) {
    return editorView().correctionKeys.duplicateSelectedKeys(offset);
  }

  public StudioKeyOps.Result moveSelectedKeys(final float delta) {
    return editorView().correctionKeys.moveSelectedKeys(delta);
  }

  /** What the adjustment would touch, without changing anything (a dry run on a copy of the layer). */
  public StudioKeyOps.Result previewAdjustment(final int[] joints, final float[] deltaDeg) {
    return editorView().correctionKeys.previewAdjustment(joints, deltaDeg);
  }

  /** Applies a relative rotation to the given joints across the selected keys as one undo transaction. */
  public StudioKeyOps.Result adjustSelectedKeys(final int[] joints, final float[] deltaDeg) {
    return editorView().correctionKeys.adjustSelectedKeys(joints, deltaDeg);
  }

  /**
   * Imports a saved {@code *.pose.json} as a corrective key at the playhead. The pose must be for the loaded rig and character; only what the Scope covers is taken (everything else stays the baseline's), and the
   * key is addressed to the loaded clip exactly like a key made in the editor, so the baseline identity is unchanged. A key already at the playhead is replaced only when {@code replace} is true.
   */
  public StudioKeyOps.Result importPoseFile(final Path file, final boolean replace) {
    return editorView().correctionKeys.importPoseFile(file, replace);
  }

  /** The import itself for a pose document already in memory ({@code label} names its source in messages): shared by Import Pose and the explicit import of a live capture. */
  StudioKeyOps.Result importPoseText(final String text, final String label, final boolean replace) {
    return editorView().correctionKeys.importPoseText(text, label, replace);
  }

  public void resetFrameToNative() {
    editorView().drafts.resetFrameToNative();
  }

  boolean hasRetainedDraftAway() {
    return editorView().drafts.hasRetainedDraftAway();
  }

  Float retainedDraftKeyPos() {
    return editorView().drafts.retainedDraftKeyPos();
  }

  public boolean returnToRetainedDraft() {
    return editorView().drafts.returnToRetainedDraft();
  }

  public boolean discardFrameDraft() {
    return editorView().drafts.discardFrameDraft();
  }

  void setDraftConflictAnswerForTest(final java.util.function.Supplier<DraftConflictChoice> answer) {
    editorView().drafts.setDraftConflictAnswerForTest(answer);
  }

  String draftNoticeTextForTest() {
    return editorView().drafts.draftNoticeTextForTest();
  }

  boolean returnToDraftVisibleForTest() {
    return editorView().drafts.returnToDraftVisibleForTest();
  }

  boolean discardDraftVisibleForTest() {
    return editorView().drafts.discardDraftVisibleForTest();
  }

  public void setPlayheadKeyPos(final float keyPos) {
    editorView().drafts.setPlayheadKeyPos(keyPos);
  }

  public boolean loadClip(final Path file) throws IOException {
    return editorView().documents.loadClip(file);
  }

  void installClipFile(final Path file, final StudioClip loaded) {
    editorView().documents.installClipFile(file, loaded);
  }

  /**
   * Switches the loaded battle clip between its NATIVE and PRODUCTION baseline (the sibling file). The clip identity must be the same native animation. Authored correction keys are kept exactly as they are
   * (they are absolute values on their active joints and weapon); only what the unedited joints and the weapon baseline show changes. Undo history is cleared because it refers to the old baseline.
   *
   * @return true if the baseline was switched
   */
  public boolean switchBaseline(final boolean production) {
    return editorView().documents.switchBaseline(production);
  }

  public void loadClip(final StudioClip loaded) {
    editorView().documents.loadClip(loaded);
  }

  void chooseAndLoadClip() {
    editorView().documents.chooseAndLoadClip();
  }

  CheckBox blendRangeBoxForTest() {
    return editorView().documents.blendRangeBoxForTest();
  }

  void tickPlayback(final long now) {
    editorView().timelineControls.tickPlayback(now);
  }

  /** The raw project write (no overwrite policy; used by tests and by the checked Save paths). Returns whether the file was written. */
  boolean saveProjectFile(final Path target, final boolean announce) {
    return editorView().documents.saveProjectFile(target, announce);
  }

  /** The project file Save writes to (set by Load Project and by a successful Save As), or null while the project has never been saved or loaded. */
  public Path currentProjectFile() {
    return editorView().documents.currentProjectFile();
  }

  /**
   * Phase 9 / TD-13. Writes the project to {@code target} only when the file does not exist or {@code overwrite} is true; a refused write changes nothing. A successful write makes {@code target} the
   * current project file (what plain Save writes to).
   */
  public boolean saveProjectChecked(final Path target, final boolean overwrite) {
    return editorView().documents.saveProjectChecked(target, overwrite);
  }

  boolean saveProjectChecked(final Path target, final String expected) {
    return editorView().documents.saveProjectChecked(target, expected);
  }

  /** Save (Ctrl+S): rewrites the current project file; with none yet it is Save As, so a project is never written to a default name silently. */
  public boolean saveProject() {
    return editorView().documents.saveProject();
  }

  /** Save As (Ctrl+Shift+S): chooser, then an explicit replace confirmation when the chosen file exists. */
  public boolean saveProjectAs() {
    return editorView().documents.saveProjectAs();
  }

  /** Loads a project: embedded baseline clip + authored keys, then re-links the baseline files it was authored against so the Native / Production selector keeps working (unresolvable references are reported, never trusted). */
  void openSelectedProject(final Path file) {
    editorView().documents.openSelectedProject(file);
  }

  void openRecoverySnapshot(final Path file, final boolean previous) {
    editorView().documents.openRecoverySnapshot(file, previous);
  }

  String projectDestinationRevision(final Path file) throws IOException {
    return editorView().documents.projectDestinationRevision(file);
  }

  public boolean loadProjectFile(final Path projectFile) {
    return editorView().documents.loadProjectFile(projectFile);
  }

  boolean openProject(final Path projectFile, final boolean recovery) {
    return editorView().documents.openProject(projectFile, recovery);
  }

  boolean openProject(final Path projectFile, final boolean recovery, final boolean confirmRecovery) {
    return editorView().documents.openProject(projectFile, recovery, confirmRecovery);
  }

  Path recoveryDirectory() {
    return editorView().documents.recoveryDirectory();
  }

  void snapshotForRecovery() {
    editorView().documents.snapshotForRecovery();
  }

  boolean recoverPreviousProject(final Path previous) {
    return editorView().documents.recoverPreviousProject(previous);
  }

  boolean importGameCorrection(final Path file, final boolean ui) {
    return editorView().documents.importGameCorrection(file, ui);
  }

  /** Empty unless a frame draft exists, which no export contains. */
  String uncommittedDraftNote() {
    return editorView().documents.uncommittedDraftNote();
  }

  /** What Save As proposes: the open file's name, otherwise one naming the character, domain and native animation. */
  String suggestedProjectName() {
    return editorView().documents.suggestedProjectName();
  }

  /** The export itself, without dialogs: returns the confirmed result, or null (with the reason in the status line) when nothing was written. */
  public StudioProjectIO.ExportResult exportCorrectionTo(final Path out, final boolean overwrite) {
    return editorView().documents.exportCorrectionTo(out, overwrite);
  }

  /** Clear All Keys once confirmed. The question is about keys, so a held older draft stays: only Discard draft removes it. */
  void clearAllKeys() {
    editorView().documents.clearAllKeys();
  }

  public void setMirror(final boolean on) {
    editorView().poseEdits.setMirror(on);
  }

  public void setLimits(final boolean on) {
    editorView().poseEdits.setLimits(on);
  }

  /** Shows or hides the skeleton overlay (joint markers, bones and gizmo stay selectable through the UI only while visible). */
  public void setSkeletonVisible(final boolean on) {
    editorView().viewport.setSkeletonVisible(on);
  }

  boolean loadSelectedBattleClip() {
    return editorView().battlePanel.loadSelectedBattleClip();
  }

  boolean selectBattleCharacterForTest(final String characterId) {
    return editorView().battlePanel.selectBattleCharacterForTest(characterId);
  }

  java.util.List<BattleAssetCatalog.BattleClipEntry> shownClipEntriesForTest() {
    return editorView().battlePanel.shownClipEntriesForTest();
  }

  public BattleAssetCatalog.BattleClipEntry shownClipEntry() {
    return editorView().battlePanel.shownClipEntry();
  }

  public boolean baselineSelectorEnabled() {
    return editorView().battlePanel.baselineSelectorEnabled();
  }

  void setBattleGrounding(final boolean preserveY) {
    editorView().viewport.setBattleGrounding(preserveY);
  }

  void refreshBattleTrajectory() {
    editorView().viewport.refreshBattleTrajectory();
  }
}
