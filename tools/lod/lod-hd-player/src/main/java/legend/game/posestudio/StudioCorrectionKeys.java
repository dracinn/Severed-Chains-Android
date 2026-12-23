package legend.game.posestudio;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.stage.FileChooser;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Applies and checks correction-key edits, range operations and pose imports. */
final class StudioCorrectionKeys {
  private final PoseStudioView editorView;

  StudioCorrectionKeys(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  String authoringBlocked() {
    // the shared gate for K, Auto Key, pose import and live-capture import
    if(editorView.clip != null && editorView.drafts.unverifiedDraftHere()) {
      return editorView.unverifiedDraftMessage();
    }
    if(editorView.clip == null || editorView.mode == ExperienceMode.ADVANCED || editorView.scopeBox.getValue() == null) {
      return null;
    }
    if(editorView.rig.imported) {
      final StudioCorrectionLayer.Scope scope = editorView.scopeBox.getValue();
      final BodyRegion region = editorView.regionBox.getValue() != null ? editorView.regionBox.getValue() : BodyRegion.FULL_BODY;
      final boolean needsWeapon = switch(scope) {
        case WEAPON_ONLY, BODY_AND_WEAPON -> true;
        case SELECTED_JOINTS -> editorView.selected == PoseStudioView.WEAPON;
        case SELECTED_REGION -> region == BodyRegion.WEAPON_POS || region == BodyRegion.WEAPON_ROT;
        default -> false;
      };
      if(needsWeapon && editorView.weapon == null) {
        return "Key refused: no weapon is loaded for this imported character.";
      }
      return null;
    }
    final ReplaySupport rs = editorView.experience.replaySupport();
    final String problem = rs.scopeProblem(editorView.scopeBox.getValue(), editorView.regionBox.getValue() != null ? editorView.regionBox.getValue() : BodyRegion.FULL_BODY, editorView.selected == PoseStudioView.WEAPON);
    return problem == null ? null : "Key refused: " + problem + (rs.note().isEmpty() ? "." : ". " + rs.note());
  }

  /** Battle keys never carry the floor lock (the game rejects it); in the simpler views a key is always saved without it. */
  private void normaliseBattleKey(final StudioCorrectionLayer.CorrectiveKeyframe kf) {
    if(editorView.clip != null && editorView.clip.isBattle() && editorView.mode != ExperienceMode.ADVANCED && kf.pose.ground) {
      kf.pose.ground = false;
      editorView.poseEdits.notice("Floor lock is not used for battle animations: the correction was saved without it.");
    }
  }

  void setPreviewMode(final PoseStudioView.PreviewMode mode) {
    editorView.timelineControls.commitPendingFadeEdits();
    final PoseStudioView.PreviewMode previous = editorView.previewMode;
    this.selectPreviewMode(mode);
    if(editorView.mode == ExperienceMode.BEGINNER && editorView.previewMode != previous) {
      editorView.lastEditNanos = 0;
    }
    editorView.drafts.applyPlayheadPose();
  }

  void selectPreviewMode(final PoseStudioView.PreviewMode preferred) {
    final PoseStudioView.PreviewMode mode = editorView.mode == ExperienceMode.BEGINNER && preferred == PoseStudioView.PreviewMode.BLENDED
      ? PoseStudioView.PreviewMode.CORRECTED : preferred;
    editorView.previewMode = mode;
    if(mode == PoseStudioView.PreviewMode.NATIVE) editorView.btnModeNative.setSelected(true);
    else if(mode == PoseStudioView.PreviewMode.CORRECTED) editorView.btnModeCorrected.setSelected(true);
    else editorView.btnModeBlended.setSelected(true);
  }

  void insertOrUpdateCorrectiveKey() {
    if(editorView.clip == null) {
      return;
    }
    editorView.timelineControls.commitPendingFadeEdits();
    if(editorView.drafts.unverifiedDraftHere()) {
      editorView.say(editorView.unverifiedDraftMessage());
      editorView.poseEdits.notice(editorView.unverifiedDraftMessage());
      return;
    }
    if(editorView.scopeBox.getValue() == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && !editorView.clip.isBattle()) {
      editorView.say("Root translation only is for battle clips (a field correction already replays its root offset with the other scopes)");
      return;
    }
    final String blocked = this.authoringBlocked();
    if(blocked != null) {
      editorView.say(blocked);
      return;
    }
    // A draft hidden at this position (Original preview) is what the user asked to keep, not the pose on screen.
    if(!editorView.unsavedFrameEdits && editorView.drafts.retainedDraftAtPlayhead()) {
      editorView.drafts.showFrameDraft(StudioPose.parsePoseFields(editorView.rig, editorView.retainedDraft), StudioDraftWorkflow.editedList(editorView.retainedDraft));
    }
    editorView.poseEdits.forceUndoPoint();
    this.writeKeyAtPlayhead(editorView.selected);
    editorView.pendingGesture = null;
    final boolean clearsDraft = editorView.unsavedFrameEdits || editorView.drafts.retainedDraftAtPlayhead();
    editorView.unsavedFrameEdits = false;
    if(clearsDraft) {
      editorView.retainedDraft = null;
    }
    if(editorView.previewMode == PoseStudioView.PreviewMode.NATIVE) {
      editorView.drafts.applyPlayheadPose();
    }
    editorView.timelineControls.updateTimelineUi();
    editorView.say(String.format("Saved corrective keyframe at %.1f%s", editorView.playheadKeyPos, editorView.scopeBox.getValue() == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY ? " (root translation only: no joint, no weapon)" : ""));
  }

  /**
   * The weapon mode a key is stored with. A root-translation-only key authors no weapon, so it is stored as NATIVE (no hand-relative values): in the game a hand-relative key would fade the production
   * hand reach and re-aim the holder hand. Every other scope keeps the selected weapon mode as before.
   */
  private void applyKeyWeaponMode(final StudioCorrectionLayer.CorrectiveKeyframe kf, final StudioPose nativeAtKey) {
    if(editorView.scopeBox.getValue() == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && !kf.hasWeaponPos && !kf.hasWeaponRot) {
      kf.weaponAttachMode = StudioCorrectionLayer.WeaponAttachMode.NATIVE;
      return;
    }
    kf.weaponAttachMode = this.selectedWeaponMode();
    if(kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE && editorView.weapon != null) {
      if(editorView.drafts.fieldRoot()) {
        // the hand is where the displayed root puts it, not at the stored displacement
        final StudioCorrectionLayer.CorrectiveKeyframe scene = kf.copy();
        for(int k = 0; k < 3; k++) {
          scene.pose.rootOffset[k] += nativeAtKey.rootOffset[k];
        }
        scene.captureHandRelative(editorView.rig, editorView.weapon.handJoint);
        kf.handRelPos = scene.handRelPos;
        kf.handRelEuler = scene.handRelEuler;
      } else {
        kf.captureHandRelative(editorView.rig, editorView.weapon.handJoint);
      }
    }
  }

  private StudioCorrectionLayer.WeaponAttachMode selectedWeaponMode() {
    return editorView.weaponModeBox.getValue() != null ? editorView.weaponModeBox.getValue() : StudioCorrectionLayer.WeaponAttachMode.WORLD;
  }

  private static boolean authorsWeapon(final StudioCorrectionLayer.CorrectiveKeyframe kf) {
    return kf.hasWeaponPos || kf.hasWeaponRot || kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE;
  }

  /**
   * Auto Key and K. The key is built from stored full-strength values with only the edited channels taken from the screen
   * ({@link StudioKeyCompose}); a new key keeps the channels the correction already drives at this position.
   */
  private void writeKeyAtPlayhead(final int selectedForScope) {
    final java.util.BitSet edited = editorView.drafts.editedChannels();
    final StudioCorrectionLayer.CorrectiveKeyframe found = editorView.correctionLayer.findAt(editorView.playheadKeyPos, 0.05f);
    final StudioCorrectionLayer.CorrectiveKeyframe existing = found == null ? null : found.copy();
    final float at = existing != null ? existing.keyPos : editorView.playheadKeyPos;
    final StudioPose nativeAtKey = new StudioPose(editorView.rig.jointCount);
    editorView.clip.sample(at, nativeAtKey);
    final StudioPose full = new StudioPose(editorView.rig.jointCount);
    editorView.drafts.evaluatePreview(PoseStudioView.PreviewMode.CORRECTED, at, nativeAtKey, full, 1f);
    editorView.clip.sample(editorView.playheadKeyPos, editorView.nativeSamplePose);
    final StudioPose storage = StudioKeyCompose.compose(existing, StudioKeyCompose.toStored(full, nativeAtKey, editorView.drafts.fieldRoot()),
      StudioKeyCompose.toStored(editorView.pose, editorView.nativeSamplePose, editorView.drafts.fieldRoot()), edited);
    final StudioCorrectionLayer.CorrectiveKeyframe[] around = existing != null ? null : StudioKeyCompose.around(editorView.correctionLayer, editorView.playheadKeyPos);
    final StudioCorrectionLayer.Scope scope = editorView.scopeBox.getValue();
    final StudioCorrectionLayer.CorrectiveKeyframe kf = editorView.correctionLayer.insertOrUpdate(
      editorView.playheadKeyPos, storage, nativeAtKey, editorView.rig, scope, editorView.regionBox.getValue(), selectedForScope);

    if(around != null && scope != StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && scope != StudioCorrectionLayer.Scope.WEAPON_ONLY) {
      for(int j = 0; j < kf.activeJoints.length; j++) {
        kf.activeJoints[j] |= around[0].activeJoints[j] || around[1].activeJoints[j];
      }
      kf.hasRootOffset |= around[0].hasRootOffset || around[1].hasRootOffset;
      if(!editorView.clip.isBattle()) {
        kf.hasWeaponPos |= around[0].hasWeaponPos || around[1].hasWeaponPos;
        kf.hasWeaponRot |= around[0].hasWeaponRot || around[1].hasWeaponRot;
      }
    }

    // An untouched weapon keeps what is stored (or what its neighbours drive); it is not captured again from the screen.
    final boolean weaponEdited = editorView.touched.get(StudioKeyCompose.WEAPON_POS) || editorView.touched.get(StudioKeyCompose.WEAPON_ROT);
    final boolean rootOnly = scope == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && !kf.hasWeaponPos && !kf.hasWeaponRot;
    if(rootOnly || weaponEdited) {
      this.applyKeyWeaponMode(kf, nativeAtKey);
    } else if(existing != null) {
      if(this.selectedWeaponMode() != existing.weaponAttachMode) {
        this.applyKeyWeaponMode(kf, nativeAtKey);
      }
    } else if(around != null && (StudioCorrectionKeys.authorsWeapon(around[0]) || StudioCorrectionKeys.authorsWeapon(around[1]))) {
      final boolean first = StudioCorrectionKeys.authorsWeapon(around[0]) && (!StudioCorrectionKeys.authorsWeapon(around[1]) || editorView.playheadKeyPos - around[0].keyPos < around[1].keyPos - editorView.playheadKeyPos);
      final StudioCorrectionLayer.CorrectiveKeyframe near = first ? around[0] : around[1];
      kf.weaponAttachMode = near.weaponAttachMode;
      if(near.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE) {
        if(around[0].weaponAttachMode == around[1].weaponAttachMode) {
          StudioKeyCompose.interpolateHandRelative(kf, around[0], around[1]);
        } else {
          kf.handRelPos = near.handRelPos.clone();
          kf.handRelEuler = near.handRelEuler.clone();
        }
      }
    } else {
      this.applyKeyWeaponMode(kf, nativeAtKey);
    }
    this.normaliseBattleKey(kf);
  }

  void setScope(final StudioCorrectionLayer.Scope scope) {
    editorView.scopeBox.setValue(scope);
  }

  java.util.List<Float> selectedKeyPositions() {
    return new java.util.ArrayList<>(editorView.selectedKeys);
  }

  void clearKeySelection() {
    editorView.selectedKeys.clear();
    editorView.selectionAnchor = null;
    editorView.timelineControls.updateTimelineUi();
  }

  void selectAllKeys() {
    editorView.selectedKeys.clear();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : editorView.correctionLayer.keyframes) {
      editorView.selectedKeys.add(kf.keyPos);
    }
    editorView.selectionAnchor = editorView.selectedKeys.isEmpty() ? null : editorView.selectedKeys.first();
    editorView.timelineControls.updateTimelineUi();
    editorView.say(editorView.selectedKeys.size() + " corrective key(s) selected");
  }

  void selectKey(final float keyPos, final boolean ctrl, final boolean shift) {
    final StudioCorrectionLayer.CorrectiveKeyframe hit = editorView.correctionLayer.findAt(keyPos, StudioKeyOps.COLLISION);
    if(hit == null) {
      return;
    }
    final float p = hit.keyPos;
    if(shift && editorView.selectionAnchor != null) {
      final java.util.List<Float> range = StudioKeyOps.rangeBetween(editorView.correctionLayer, editorView.selectionAnchor, p);
      if(!ctrl) {
        editorView.selectedKeys.clear();
      }
      editorView.selectedKeys.addAll(range);
    } else if(ctrl) {
      if(!editorView.selectedKeys.remove(p)) {
        editorView.selectedKeys.add(p);
      }
      editorView.selectionAnchor = p;
    } else {
      editorView.selectedKeys.clear();
      editorView.selectedKeys.add(p);
      editorView.selectionAnchor = p;
    }
    editorView.timelineControls.updateTimelineUi();
  }

  void pruneSelection() {
    editorView.selectedKeys.removeIf(p -> editorView.correctionLayer.findAt(p, StudioKeyOps.COLLISION) == null);
    if(editorView.selectionAnchor != null && editorView.correctionLayer.findAt(editorView.selectionAnchor, StudioKeyOps.COLLISION) == null) {
      editorView.selectionAnchor = editorView.selectedKeys.isEmpty() ? null : editorView.selectedKeys.first();
    }
  }

  java.util.List<Float> operandKeys() {
    if(!editorView.selectedKeys.isEmpty()) {
      return new java.util.ArrayList<>(editorView.selectedKeys);
    }
    final StudioCorrectionLayer.CorrectiveKeyframe at = editorView.correctionLayer.findAt(editorView.playheadKeyPos, StudioKeyOps.COLLISION);
    return at == null ? java.util.List.of() : java.util.List.of(at.keyPos);
  }

  /** Runs an all-or-nothing layer operation as ONE undo transaction (the undo step is recorded only when it succeeded). */
  private StudioKeyOps.Result transact(final java.util.function.Function<StudioCorrectionLayer, StudioKeyOps.Result> op, final boolean selectResult) {
    if(editorView.clip == null) {
      return new StudioKeyOps.Result(false, "No animation loaded", java.util.List.of(), 0, 0, 0);
    }
    final PoseStudioView.EditorSnapshot before = editorView.poseEdits.editorSnapshot();
    final StudioKeyOps.Result r = op.apply(editorView.correctionLayer);
    if(r.ok()) {
      editorView.undo.push(before);
      if(editorView.undo.size() > 200) {
        editorView.undo.removeLast();
      }
      editorView.redo.clear();
      editorView.lastEditNanos = 0;
      editorView.unsavedFrameEdits = false;
      if(selectResult) {
        editorView.selectedKeys.clear();
        editorView.selectedKeys.addAll(r.positions());
        editorView.selectionAnchor = editorView.selectedKeys.isEmpty() ? null : editorView.selectedKeys.first();
      }
      editorView.drafts.applyPlayheadPose();
      editorView.autosave.playFromStart();
    }
    editorView.say(r.message());
    return r;
  }

  StudioKeyOps.Result deleteSelectedKeys() {
    final java.util.List<Float> ops = this.operandKeys();
    final StudioKeyOps.Result r = this.transact(l -> StudioKeyOps.delete(l, ops), false);
    if(r.ok()) {
      editorView.selectedKeys.clear();
      editorView.selectionAnchor = null;
      editorView.timelineControls.updateTimelineUi();
    }
    return r;
  }

  void deleteCorrectiveKey() {
    this.deleteSelectedKeys();
  }

  StudioKeyOps.Result copySelectedKeys() {
    final java.util.List<Float> ops = this.operandKeys();
    if(editorView.clip == null || ops.isEmpty()) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, "Copy: no corrective key selected (select keys, or put the playhead on one)", java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    editorView.keyClipboard = StudioKeyOps.copy(editorView.correctionLayer, ops, editorView.rig);
    final String msg = String.format("Copied %d corrective key(s), span %.1f", editorView.keyClipboard.keys().size(), editorView.keyClipboard.span());
    editorView.say(msg);
    editorView.timelineControls.updateTimelineUi();
    return StudioKeyOps.Result.ok(msg, ops, ops.size());
  }

  void copyCorrectiveKey() {
    this.copySelectedKeys();
  }

  StudioKeyOps.Result pasteKeys() {
    final StudioKeyOps.Clipboard cb = editorView.keyClipboard;
    final float at = editorView.playheadKeyPos;
    final int n = editorView.clip == null ? 0 : editorView.clip.keyframeCount();
    return this.transact(l -> StudioKeyOps.paste(l, cb, at, n, editorView.rig), true);
  }

  void pasteCorrectiveKey() {
    this.pasteKeys();
  }

  StudioKeyOps.Result duplicateSelectedKeys(final float offset) {
    final java.util.List<Float> ops = this.operandKeys();
    final int n = editorView.clip == null ? 0 : editorView.clip.keyframeCount();
    return this.transact(l -> StudioKeyOps.duplicate(l, ops, offset, n), true);
  }

  StudioKeyOps.Result moveSelectedKeys(final float delta) {
    final java.util.List<Float> ops = this.operandKeys();
    final int n = editorView.clip == null ? 0 : editorView.clip.keyframeCount();
    return this.transact(l -> StudioKeyOps.move(l, ops, delta, n), true);
  }

  private Float askNumber(final String title, final String header, final String label, final String initial) {
    final TextInputDialog dlg = new TextInputDialog(initial);
    dlg.setTitle(title);
    dlg.setHeaderText(header);
    dlg.setContentText(label);
    final java.util.Optional<String> s = dlg.showAndWait();
    if(s.isEmpty()) {
      return null;
    }
    try {
      return Float.parseFloat(s.get().trim());
    } catch(final NumberFormatException e) {
      editorView.say("Invalid number: " + s.get());
      return null;
    }
  }

  void duplicateCorrectiveKeyDialog() {
    if(editorView.clip == null) {
      return;
    }
    final java.util.List<Float> ops = this.operandKeys();
    if(ops.isEmpty()) {
      editorView.say("Duplicate: no corrective key selected");
      return;
    }
    final float span = ops.get(ops.size() - 1) - ops.get(0);
    final Float off = this.askNumber("Duplicate Corrective Keys", "Duplicate " + ops.size() + " key(s) shifted by N keys (half keys allowed, may be negative). Existing keys are never overwritten.", "Offset (keys):", String.valueOf(Math.max(1f, (float)Math.ceil(span + 0.001f))));
    if(off != null) {
      this.duplicateSelectedKeys(off);
    }
  }

  void moveKeysDialog() {
    if(editorView.clip == null) {
      return;
    }
    final java.util.List<Float> ops = this.operandKeys();
    if(ops.isEmpty()) {
      editorView.say("Move: no corrective key selected");
      return;
    }
    final Float off = this.askNumber("Move Corrective Keys", "Move " + ops.size() + " key(s) by N keys (half keys allowed, may be negative). Spacing is kept; a collision or leaving the clip refuses the move.", "Offset (keys):", "1");
    if(off != null) {
      this.moveSelectedKeys(off);
    }
  }

  private int[] adjustJoints(final boolean region) {
    final java.util.List<Integer> js = new java.util.ArrayList<>();
    if(region && editorView.regionBox.getValue() != null) {
      for(int j = 0; j < editorView.rig.jointCount; j++) {
        if(editorView.regionBox.getValue().containsJoint(editorView.rig.names[j])) {
          js.add(j);
        }
      }
    } else if(editorView.selected >= 0 && editorView.selected < editorView.rig.jointCount) {
      js.add(editorView.selected);
    }
    return js.stream().mapToInt(Integer::intValue).toArray();
  }

  StudioKeyOps.Result previewAdjustment(final int[] joints, final float[] deltaDeg) {
    return StudioKeyOps.adjust(editorView.correctionLayer.copy(), this.operandKeys(), joints, deltaDeg, editorView.rig, editorView.limits.isSelected());
  }

  StudioKeyOps.Result adjustSelectedKeys(final int[] joints, final float[] deltaDeg) {
    final java.util.List<Float> ops = this.operandKeys();
    final boolean lim = editorView.limits.isSelected();
    return this.transact(l -> StudioKeyOps.adjust(l, ops, joints, deltaDeg, editorView.rig, lim), false);
  }

  /** "Nudge Joint Rotation..." dialog: plain-English inputs; the counts of what will change are shown (live) before anything is applied. */
  void adjustDialog() {
    if(editorView.clip == null) {
      return;
    }
    if(this.operandKeys().isEmpty()) {
      editorView.say("Nudge Joint Rotation: select one or more of your keys first");
      return;
    }
    final Spinner<Double> sx = new Spinner<>(-180.0, 180.0, 0.0, 1.0);
    final Spinner<Double> sy = new Spinner<>(-180.0, 180.0, 0.0, 1.0);
    final Spinner<Double> sz = new Spinner<>(-180.0, 180.0, 0.0, 1.0);
    final ComboBox<String> target = new ComboBox<>();
    target.getItems().setAll("The joint selected in the skeleton", "Every joint of the chosen body region");
    target.setValue("The joint selected in the skeleton");
    for(final Spinner<Double> sp : java.util.List.of(sx, sy, sz)) {
      sp.setEditable(true);
      sp.setPrefWidth(90);
    }
    sx.setTooltip(PoseStudioView.tip("Bend (degrees). Added to the joint's X angle on every selected key. Positive and negative turn opposite ways."));
    sy.setTooltip(PoseStudioView.tip("Twist (degrees) along the bone. Applied to every selected key."));
    sz.setTooltip(PoseStudioView.tip("Sideways swing (degrees). Applied to every selected key."));
    target.setTooltip(PoseStudioView.tip("Which joints to rotate. The body region is the 'Selected body region' box in the Keys toolbar."));
    final Label summary = new Label();
    final Runnable refresh = () -> {
      final int[] js = this.adjustJoints(target.getValue().startsWith("Every"));
      final float[] d = {sx.getValue().floatValue(), sy.getValue().floatValue(), sz.getValue().floatValue()};
      final StudioKeyOps.Result pre = this.previewAdjustment(js, d);
      summary.setText(pre.ok() ? String.format("Will change %d joint value(s) on %d key(s)%s. No keys are added; weapon and root are untouched.", pre.joints(), pre.keys(), pre.skippedKeys() > 0 ? " (" + pre.skippedKeys() + " selected key(s) skipped: they do not use these joints)" : "") : pre.message());
    };
    for(final Spinner<Double> sp : java.util.List.of(sx, sy, sz)) {
      sp.valueProperty().addListener((o, a, b) -> refresh.run());
    }
    target.valueProperty().addListener((o, a, b) -> refresh.run());
    refresh.run();
    final javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
    grid.setHgap(8);
    grid.setVgap(6);
    grid.addRow(0, new Label("Rotate:"), target);
    grid.addRow(1, new Label("Bend (X):"), sx);
    grid.addRow(2, new Label("Twist (Y):"), sy);
    grid.addRow(3, new Label("Swing (Z):"), sz);
    grid.add(summary, 0, 4, 2, 1);
    final Alert a = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
    a.setHeaderText("Nudge Joint Rotation on the selected keys (Undo restores them)");
    a.getDialogPane().setContent(grid);
    if(a.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
      return;
    }
    final int[] js = this.adjustJoints(target.getValue().startsWith("Every"));
    this.adjustSelectedKeys(js, new float[] {sx.getValue().floatValue(), sy.getValue().floatValue(), sz.getValue().floatValue()});
  }

  /** The compact "Keys" menu: every multi-key operation lives here instead of a permanent row of buttons. */
  javafx.scene.control.MenuButton buildKeysMenuButton() {
    final javafx.scene.control.MenuButton mb = new javafx.scene.control.MenuButton("Keys");
    mb.setTooltip(PoseStudioView.tip("Work with several of your keys at once: select, copy, paste, duplicate, move, delete, nudge joint rotation, or import a saved pose. Every action can be undone with Ctrl+Z."));
    final java.util.function.BiFunction<String, String, MenuItem> mk = (label, tip) -> {
      final Label l = new Label(label);
      Tooltip.install(l, PoseStudioView.tip(tip));
      return new javafx.scene.control.CustomMenuItem(l, true);
    };
    final MenuItem all = mk.apply("Select All Keys  (Ctrl+A)", "Selects every key you made on this animation, so you can copy, move or nudge them together.");
    all.setOnAction(e -> this.selectAllKeys());
    final MenuItem none = mk.apply("Clear Selection  (Esc)", "Deselects all keys. Nothing is changed.");
    none.setOnAction(e -> this.clearKeySelection());
    final MenuItem copy = mk.apply("Copy Selected Keys  (Ctrl+C)", "Copy");
    copy.setOnAction(e -> this.copySelectedKeys());
    copy.disableProperty().bind(editorView.btnCopyKey.disableProperty());
    final MenuItem paste = mk.apply("Paste at Playhead  (Ctrl+V)", "Paste");
    paste.setOnAction(e -> this.pasteKeys());
    paste.disableProperty().bind(editorView.btnPasteKey.disableProperty());
    final MenuItem dup = mk.apply("Duplicate...  (Ctrl+D)", "Makes a copy of the selected keys a number of keys later (or earlier). The originals stay. Refuses if the copies would overlap existing keys or leave the animation.");
    dup.setOnAction(e -> this.duplicateCorrectiveKeyDialog());
    dup.disableProperty().bind(editorView.btnDupKey.disableProperty());
    final MenuItem move = mk.apply("Move...  (Alt+Left / Alt+Right nudges)", "Slides the selected keys earlier or later by the same amount, keeping the gaps between them. Refuses if they would overlap other keys or leave the animation.");
    move.setOnAction(e -> this.moveKeysDialog());
    move.disableProperty().bind(editorView.btnMoveKeys.disableProperty());
    final MenuItem del = mk.apply("Delete Selected Keys  (Delete)", "Deletes the selected keys. Those frames go back to the original animation. Ctrl+Z brings them back.");
    del.setOnAction(e -> this.deleteSelectedKeys());
    del.disableProperty().bind(editorView.btnDeleteKey.disableProperty());
    final MenuItem nudge = mk.apply("Nudge Joint Rotation...", "Turns chosen joints by the same amount on every selected key, e.g. lift an arm a little throughout a move. Only keys that already use that joint change; no keys are added.");
    nudge.setOnAction(e -> this.adjustDialog());
    nudge.disableProperty().bind(editorView.btnAdjust.disableProperty());
    final MenuItem applyC = mk.apply("Apply Contacts to Keyframes...", "Writes the planted feet and anchored hands into your animation as ordinary corrections on the selected keys or across the playback range. You see how many keys change before confirming. Only the joints of the held limbs change.");
    applyC.setOnAction(e -> editorView.contactPanel.applyContactsDialog());
    applyC.disableProperty().bind(editorView.contactPanel.applyDisabledProperty());
    final MenuItem imp = mk.apply("Import Saved Pose at Playhead...  (Ctrl+I)", "Loads a saved pose file (*.pose.json) as one key at the playhead. Only the part chosen in Scope is taken. The pose must be for the same character.");
    imp.setOnAction(e -> this.importPoseDialog());
    imp.disableProperty().bind(editorView.btnImportPose.disableProperty());
    final MenuItem fit = mk.apply("Zoom Timeline to Fit / Selection  (0 or F)", "Zooms the timeline to show the whole animation, or just the selected keys.");
    fit.setOnAction(e -> editorView.timelineControls.zoomToSelectionOrFit());
    mb.getItems().addAll(all, none, new SeparatorMenuItem(), copy, paste, dup, move, del, new SeparatorMenuItem(), nudge, applyC, imp, new SeparatorMenuItem(), fit);
    return mb;
  }

  StudioKeyOps.Result importPoseFile(final Path file, final boolean replace) {
    if(editorView.clip == null) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, "Import refused: load an animation first (a pose imports as a corrective key at the playhead)", java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    final String blockedImport = this.authoringBlocked();
    if(blockedImport != null) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, "Import refused: " + blockedImport, java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    final String text;
    try {
      text = Files.readString(file);
    } catch(final IOException e) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, "Import refused: cannot read " + file.getFileName() + ": " + e.getMessage(), java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    return this.importPoseText(text, String.valueOf(file.getFileName()), replace);
  }

  StudioKeyOps.Result importPoseText(final String text, final String label, final boolean replace) {
    final StudioCorrectionLayer.Scope scope = editorView.scopeBox.getValue();
    if(scope == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && !editorView.clip.isBattle()) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, "Import refused: Root translation only is for battle clips", java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    final StudioPose base = new StudioPose(editorView.rig.jointCount);
    editorView.clip.sample(editorView.playheadKeyPos, base);
    final StudioKeyOps.Import imp = StudioKeyOps.importPose(editorView.rig, text, base, scope, editorView.regionBox.getValue(), editorView.selected, editorView.clip.isBattle());
    if(!imp.result().ok()) {
      editorView.say(imp.result().message());
      return imp.result();
    }
    final float at = editorView.playheadKeyPos;
    final boolean exists = editorView.correctionLayer.findAt(at, StudioKeyOps.COLLISION) != null;
    if(exists && !replace) {
      final StudioKeyOps.Result r = new StudioKeyOps.Result(false, String.format("Import refused: a corrective key already exists at %.1f (nothing was changed; delete it or move the playhead)", at), java.util.List.of(), 0, 0, 0);
      editorView.say(r.message());
      return r;
    }
    return this.transact(l -> {
      final StudioCorrectionLayer.CorrectiveKeyframe kf = l.insertOrUpdate(at, StudioKeyCompose.toStored(imp.composite(), base, editorView.drafts.fieldRoot()), base, editorView.rig, scope, editorView.regionBox.getValue(), editorView.selected);
      this.applyKeyWeaponMode(kf, base);
      this.normaliseBattleKey(kf);
      return StudioKeyOps.Result.ok(String.format("Imported %s as a corrective key at %.1f (scope: %s)", label, at, scope.label), java.util.List.of(kf.keyPos), 1);
    }, true);
  }

  void importPoseDialog() {
    if(editorView.clip == null) {
      editorView.say("Import Pose: load an animation first");
      return;
    }
    final FileChooser fc = new FileChooser();
    fc.setTitle("Import Pose as Corrective Key at the Playhead");
    fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LOD Character Studio pose (*.pose.json)", "*.pose.json", "*.json"));
    if(Files.isDirectory(editorView.saveDir)) {
      fc.setInitialDirectory(editorView.saveDir.toFile());
    }
    final java.io.File chosen = fc.showOpenDialog(editorView.root.getScene() != null ? editorView.root.getScene().getWindow() : null);
    if(chosen == null) {
      return;
    }
    boolean replace = false;
    if(editorView.correctionLayer.findAt(editorView.playheadKeyPos, StudioKeyOps.COLLISION) != null) {
      final Alert a = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION, String.format("A corrective key already exists at %.1f. Replace it with the imported pose (scope: %s)? Undo restores it.", editorView.playheadKeyPos, editorView.scopeBox.getValue().label), ButtonType.OK, ButtonType.CANCEL);
      a.setHeaderText("Replace existing key?");
      if(a.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
        editorView.say("Import cancelled: existing key kept");
        return;
      }
      replace = true;
    }
    this.importPoseFile(chosen.toPath(), replace);
  }

  /** Captures the current pose's weapon transform relative to the weapon's primary hand joint. */
  void captureActiveHandRelative() {
    if(editorView.weapon == null || editorView.rig == null) {
      editorView.hasActiveHandRelative = false;
      return;
    }
    final int h = editorView.rig.indexOf(editorView.weapon.handJoint);
    if(h < 0) {
      editorView.hasActiveHandRelative = false;
      return;
    }
    final Matrix3f[] r = editorView.rig.rotations(editorView.pose.euler);
    final Vector3f[] p = editorView.rig.positions(r);
    final Vector3f shift = editorView.pose.ground
      ? StudioCorrectionLayer.CorrectiveKeyframe.computeGroundShift(editorView.rig, r, p, editorView.pose.rootOffset)
      : new Vector3f(editorView.pose.rootOffset[0], editorView.pose.rootOffset[1], editorView.pose.rootOffset[2]);
    final Vector3f handWorldPos = new Vector3f(p[h]).add(shift);
    final Matrix3f handInv = new Matrix3f(r[h]).transpose();
    final Vector3f relP = handInv.transform(new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2]).sub(handWorldPos));
    final Matrix3f wRot = StudioRig.eulerMatrix(editorView.pose.weaponEuler[0], editorView.pose.weaponEuler[1], editorView.pose.weaponEuler[2]);
    final Matrix3f relR = new Matrix3f(handInv).mul(wRot);
    editorView.activeHandRelPos[0] = relP.x;
    editorView.activeHandRelPos[1] = relP.y;
    editorView.activeHandRelPos[2] = relP.z;
    final float[] relE = StudioRig.eulerAngles(relR);
    System.arraycopy(relE, 0, editorView.activeHandRelEuler, 0, 3);
    editorView.hasActiveHandRelative = true;
  }

  void scrubTimeline(final double mouseX, final boolean snapToKey) {
    if(editorView.clip == null) {
      return;
    }
    float target = editorView.timelineTrack.xToKeyPos(mouseX);
    if(snapToKey) {
      target = Math.round(target);
    }
    editorView.drafts.setPlayheadKeyPos(target);
  }

  void syncPoseToActiveKeyframe(final boolean edited) {
    if(editorView.clip != null && !editorView.playing && !editorView.samplingClip) {
      if(editorView.shownPose != null && StudioDraftWorkflow.samePose(editorView.pose, editorView.shownPose)) {
        return;   // a display change, a click without movement: nothing was edited
      }
      final StudioPose before = editorView.shownPose;
      final java.util.BitSet changed = before == null ? new java.util.BitSet() : StudioKeyCompose.differing(editorView.pose, before);
      editorView.shownPose = editorView.pose.copy();
      if(editorView.drafts.unverifiedDraftHere()) {
        this.refuseEdit(before, editorView.unverifiedDraftMessage());
        return;
      }
      if(editorView.previewMode == PoseStudioView.PreviewMode.NATIVE) {
        if(editorView.mode == ExperienceMode.BEGINNER && edited && !changed.isEmpty()) {
          editorView.drafts.continueEditInMyEdits(before, changed);
          editorView.shownPose = editorView.pose.copy();
        } else {
          final boolean hiddenDraft = !editorView.unsavedFrameEdits && editorView.drafts.retainedDraftAtPlayhead();
          if(hiddenDraft || editorView.autoKeyBox.isSelected() && editorView.correctionLayer.findAt(editorView.playheadKeyPos, 0.05f) != null) {
            editorView.drafts.applyPlayheadPose();
            editorView.poseEdits.notice("Original preview shows the untouched animation, so this change was not applied. Switch Preview to Full Strength or Blended to edit "
              + (hiddenDraft ? "your uncommitted draft." : "your correction here."));
            return;
          }
        }
      }
      // A partly blended value cannot be stored as shown, so the whole edit is refused: never half of it.
      if(changed.intersects(editorView.drafts.basis().locked())) {
        this.refuseEdit(before, (editorView.previewMode == PoseStudioView.PreviewMode.NATIVE
          ? "Original preview hides a correction on what you changed"
          : "What you changed is showing a partly blended correction")
          + ", so the change was not applied. Switch Preview to Full Strength to edit it.");
        return;
      }
      editorView.touched.or(changed);
      editorView.pendingGesture = null;
      if(edited && editorView.autoKeyBox.isSelected() && this.authoringBlocked() == null) {
        // Modified Joints marks the selection only when it was itself edited
        final boolean selectionEdited = editorView.selected == PoseStudioView.WEAPON
          ? editorView.touched.get(StudioKeyCompose.WEAPON_POS) || editorView.touched.get(StudioKeyCompose.WEAPON_ROT)
          : editorView.selected >= 0 && editorView.touched.get(StudioKeyCompose.JOINTS + editorView.selected);
        this.writeKeyAtPlayhead(selectionEdited ? editorView.selected : -1);
        final boolean clearsDraft = editorView.unsavedFrameEdits || editorView.drafts.retainedDraftAtPlayhead();
        editorView.unsavedFrameEdits = false;
        if(clearsDraft) {
          editorView.retainedDraft = null;
        }
      } else {
        if(editorView.drafts.hasRetainedDraftAway()) {
          if(editorView.handlingRetainedDraftConflict) {
            return;
          }
          editorView.handlingRetainedDraftConflict = true;
          try {
            final float retainedPos = editorView.retainedDraft.get("key_pos").getAsFloat();
            final PoseStudioView.DraftConflictChoice choice = editorView.drafts.askAboutRetainedDraftConflict(retainedPos);
            if(choice == PoseStudioView.DraftConflictChoice.RETURN_TO_DRAFT) {
              editorView.drafts.returnToRetainedDraft();
              return;
            }
            if(choice == PoseStudioView.DraftConflictChoice.DISCARD_AND_EDIT) {
              editorView.poseEdits.forceUndoPoint();
              editorView.retainedDraft = null;
              editorView.unsavedFrameEdits = true;
            } else {
              editorView.drafts.applyPlayheadPose();
              editorView.poseEdits.notice("A frame draft is retained at key " + StudioDraftWorkflow.formatDraftKeyPos(retainedPos) + ". Return to it or discard it before editing another frame.");
              editorView.timelineControls.updateTimelineUi();
              return;
            }
          } finally {
            editorView.handlingRetainedDraftConflict = false;
          }
        } else {
          editorView.unsavedFrameEdits = true;
        }
      }
      editorView.autosave.playFromStart();
      editorView.timelineControls.updateTimelineUi();
    }
  }

  /** Puts back the pose, contacts, weapon grips and undo/redo steps as they were before the edit, and says what to do instead. */
  private void refuseEdit(final StudioPose before, final String message) {
    editorView.editRefused = true;
    if(before != null) {
      editorView.pose.set(before);
    }
    final PoseStudioView.EditorSnapshot gesture = editorView.pendingGesture;
    if(gesture != null && editorView.undo.peek() == gesture) {
      editorView.undo.pop();
      editorView.redo.clear();
      editorView.redo.addAll(editorView.pendingRedo);
      editorView.contacts.set(gesture.contacts());
      editorView.weaponConstraint.set(gesture.constraint());
      editorView.lastEditNanos = 0;
    }
    editorView.pendingGesture = null;
    this.captureActiveHandRelative();
    editorView.shownPose = editorView.pose.copy();
    editorView.dirty = true;
    if(editorView.ikMode && editorView.activeIkLimb != null) {
      editorView.gizmos.initIkLimbFromPose(editorView.activeIkLimb);
    }
    editorView.inspector.refreshControls();
    editorView.inspector.refreshWeaponConstraintControls();
    editorView.say(message);
    editorView.poseEdits.notice(message);
  }
}
