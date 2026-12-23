package legend.game.posestudio;

import org.joml.Matrix3f;
import org.joml.Vector3f;

/** Edits poses and weapon grips and maintains the undo and redo history. */
final class StudioPoseEdits {
  private final PoseStudioView editorView;

  StudioPoseEdits(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  void notice(final String text) {
    editorView.noticeLabel.setText("⚠  " + text);
    editorView.noticeLabel.setStyle("-fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #1f2329; -fx-background-color: #ffd166; -fx-padding: 4 10 4 10; -fx-background-radius: 4;");
    editorView.noticeLabel.setManaged(true);
    editorView.noticeLabel.setVisible(true);
    editorView.noticeTimer.playFromStart();
  }

  void setAnatomicalLimits(final boolean on) {
    editorView.limits.setSelected(on);
  }

  void setEuler(final int j, final float x, final float y, final float z) {
    this.recordUndo();
    this.applyEuler(j, new float[] {x, y, z});
  }

  void applyEuler(final int j, final float[] value) {
    float[] e = value;
    if(editorView.limits.isSelected()) {
      e = editorView.rig.clamp(j, e);
    }
    editorView.pose.euler[j] = e.clone();
    if(editorView.mirror.isSelected() && editorView.rig.mirrorOf[j] >= 0 && editorView.rig.mirrorOf[j] != j) {
      final int k = editorView.rig.mirrorOf[j];
      float[] m = editorView.rig.mirrored(j, e);
      if(editorView.limits.isSelected()) {
        m = editorView.rig.clamp(k, m);
      }
      editorView.pose.euler[k] = m;
    }
    // one edit, judged once: the hand-driven solve is part of it
    if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_HAND_DRIVEN && editorView.weapon != null) {
      this.solveWeaponConstraint();
    } else {
      editorView.viewport.markDirty();
    }
    editorView.autosave.playFromStart();
    if(j == editorView.selected) {
      editorView.inspector.refreshControls();
    }
  }

  void recordUndo() {
    final long now = System.nanoTime();
    if(now - editorView.lastEditNanos > 400_000_000L) { // one undo step per gesture, not per mouse event
      this.pushGesture();
      if(editorView.undo.size() > 200) {
        editorView.undo.removeLast();
      }
    }
    editorView.lastEditNanos = now;
    if(editorView.clip != null) {
      editorView.autosave.playFromStart();
    }
  }

  PoseStudioView.EditorSnapshot editorSnapshot() {
    return new PoseStudioView.EditorSnapshot(editorView.pose.copy(), editorView.correctionLayer.copy(), editorView.weaponConstraint.copy(), editorView.contacts.copy(),
      editorView.unsavedFrameEdits, editorView.playheadKeyPos, editorView.retainedDraft,
      editorView.clip == null ? null : editorView.drafts.basis(), (java.util.BitSet)editorView.touched.clone(), editorView.previewMode);
  }

  private void pushGesture() {
    editorView.pendingGesture = this.editorSnapshot();
    editorView.pendingRedo = new java.util.ArrayList<>(editorView.redo);
    editorView.undo.push(editorView.pendingGesture);
    editorView.redo.clear();
  }

  void forceUndoPoint() {
    this.pushGesture();
    editorView.lastEditNanos = 0;
    if(editorView.clip != null) {
      editorView.autosave.playFromStart();
    }
  }

  void undo() {
    if(!editorView.undo.isEmpty()) {
      editorView.redo.push(this.editorSnapshot());
      this.restoreEditorSnapshot(editorView.undo.pop(), "Undo");
    }
  }

  void redo() {
    if(!editorView.redo.isEmpty()) {
      editorView.undo.push(this.editorSnapshot());
      this.restoreEditorSnapshot(editorView.redo.pop(), "Redo");
    }
  }

  private void restoreEditorSnapshot(final PoseStudioView.EditorSnapshot snap, final String action) {
    editorView.pose.set(snap.pose());
    editorView.correctionLayer.set(snap.layer());
    editorView.weaponConstraint.set(snap.constraint());
    editorView.contacts.set(snap.contacts());
    editorView.correctionKeys.captureActiveHandRelative();
    editorView.unsavedFrameEdits = snap.frameEdited();
    editorView.retainedDraft = snap.retainedDraft();
    final boolean samePlayhead = snap.playhead() == editorView.playheadKeyPos;
    if(snap.frameEdited()) {
      editorView.playheadKeyPos = snap.playhead();
    }
    editorView.basis = snap.basis();
    editorView.touched = (java.util.BitSet)snap.touched().clone();
    editorView.pendingGesture = null;
    editorView.shownPose = editorView.pose.copy();
    editorView.dirty = true;
    editorView.lastEditNanos = 0;
    // a pose captured under another preview or position is not what this view shows: redraw it (a draft is kept by the redraw)
    if(editorView.clip != null && (snap.previewMode() != editorView.previewMode || !snap.frameEdited() && !samePlayhead)) {
      editorView.drafts.applyPlayheadPose();
    }
    editorView.timelineControls.refreshBlendControls();
    editorView.inspector.refreshControls();
    editorView.timelineControls.updateTimelineUi();
    editorView.autosave.playFromStart();
    editorView.say(action);
  }

  void afterBulkChange(final String what) {
    editorView.editRefused = false;
    editorView.viewport.markDirty();
    editorView.inspector.refreshControls();
    editorView.autosave.playFromStart();
    if(!editorView.editRefused) {
      editorView.say(what);
    }
  }

  boolean applyAutoFixPlan(final StudioAutoFix.AutoFixPlan plan) {
    if(plan == null || !plan.hasFixes() || editorView.clip == null) {
      return false;
    }
    if(!AnalysisFingerprint.layer(editorView.correctionLayer).equals(plan.authoredLayerIdentity())) {
      return false;
    }
    this.forceUndoPoint();
    if(!StudioAutoFix.applyPlan(editorView.correctionLayer, plan)) {
      editorView.undo.pop();
      return false;
    }
    editorView.drafts.applyPlayheadPose();
    editorView.timelineControls.refreshBlendControls();
    editorView.inspector.refreshControls();
    editorView.timelineControls.updateTimelineUi();
    editorView.autosave.playFromStart();
    editorView.say("Applied " + plan.edits().size() + " safe fix" + (plan.edits().size() == 1 ? "" : "es"));
    return true;
  }

  void resetAll() {
    this.forceUndoPoint();
    if(editorView.clip != null) {
      editorView.pose.set(editorView.nativeSamplePose);
      editorView.correctionKeys.captureActiveHandRelative();
      this.afterBulkChange("Reset frame to native animation");
    } else {
      editorView.pose.set(new StudioPose(editorView.rig.jointCount));
      editorView.correctionKeys.captureActiveHandRelative();
      this.afterBulkChange("Reset all joints to the rest pose");
    }
  }

  void resetSelected() {
    if(editorView.selected == PoseStudioView.WEAPON) {
      this.forceUndoPoint();
      if(editorView.clip != null) {
        editorView.pose.weaponEuler = editorView.nativeSamplePose.weaponEuler.clone();
        editorView.pose.weaponPos = editorView.nativeSamplePose.weaponPos.clone();
        editorView.pose.weaponVisible = editorView.nativeSamplePose.weaponVisible;
        editorView.correctionKeys.captureActiveHandRelative();
        this.afterBulkChange("Weapon reset to native animation");
      } else {
        editorView.pose.weaponEuler = new float[3];
        editorView.pose.weaponPos = new float[3];
        editorView.correctionKeys.captureActiveHandRelative();
        this.afterBulkChange("Weapon reset");
      }
      return;
    }
    if(editorView.selected < 0) {
      return;
    }
    this.forceUndoPoint();
    final float[] target = editorView.clip != null ? editorView.nativeSamplePose.euler[editorView.selected].clone() : new float[3];
    editorView.pose.euler[editorView.selected] = target;
    if(editorView.mirror.isSelected() && editorView.rig.mirrorOf[editorView.selected] >= 0) {
      final int m = editorView.rig.mirrorOf[editorView.selected];
      editorView.pose.euler[m] = editorView.clip != null ? editorView.nativeSamplePose.euler[m].clone() : new float[3];
    }
    this.afterBulkChange("Reset " + editorView.rig.names[editorView.selected]);
  }

  StudioWeaponConstraint weaponConstraint() {
    return editorView.weaponConstraint;
  }

  void setWeaponConstraintMode(final StudioWeaponConstraint.Mode mode) {
    if(mode == null || editorView.weaponConstraint.mode == mode) {
      return;
    }
    final String contactWhy = editorView.contactEdits.weaponModeBlockedByContact(mode);
    if(contactWhy != null) {
      editorView.say("Weapon mode refused: " + contactWhy);
      this.notice("Weapon mode refused: " + contactWhy);
      editorView.inspector.refreshWeaponConstraintControls();
      return;
    }
    this.forceUndoPoint();
    editorView.weaponConstraint.mode = mode;
    if(mode == StudioWeaponConstraint.Mode.SINGLE_HAND) {
      editorView.correctionKeys.captureActiveHandRelative();
    }
    editorView.inspector.refreshControls();
    editorView.viewport.updateOverlay();
    editorView.say("Weapon mode: " + mode.label);
  }

  void captureWeaponGrip(final boolean primaryGrip) {
    if(editorView.weapon == null) {
      return;
    }
    editorView.viewport.flush();
    this.forceUndoPoint();
    final StudioWeaponConstraint.Grip g = primaryGrip ? editorView.weaponConstraint.primary : editorView.weaponConstraint.secondary;
    final float shiftY = editorView.frozenShiftY != null ? editorView.frozenShiftY : editorView.lastShiftY;
    final Vector3f shift = new Vector3f(editorView.pose.rootOffset[0], shiftY, editorView.pose.rootOffset[2]);
    if(editorView.weaponConstraint.captureGrip(g, editorView.rig, editorView.ik, editorView.pose, shift)) {
      editorView.inspector.refreshControls();
      editorView.viewport.updateOverlay();
      editorView.say((primaryGrip ? "Captured primary grip (" : "Captured secondary grip (") + g.limb.label + ")");
    }
  }

  void solveWeaponConstraint() {
    if(editorView.weapon == null || !editorView.weaponConstraint.isTwoHandedActive()) {
      return;
    }
    final float shiftY = editorView.frozenShiftY != null ? editorView.frozenShiftY : editorView.lastShiftY;
    final Vector3f shift = new Vector3f(editorView.pose.rootOffset[0], shiftY, editorView.pose.rootOffset[2]);
    editorView.weaponConstraint.solve(editorView.rig, editorView.ik, editorView.pose, shift, editorView.limits.isSelected());
    editorView.viewport.markDirty();
    editorView.inspector.refreshWeaponConstraintControls();
  }

  void setWeaponTransform(final float[] posM, final float[] eulerDeg) {
    this.forceUndoPoint();
    System.arraycopy(posM, 0, editorView.pose.weaponPos, 0, 3);
    System.arraycopy(eulerDeg, 0, editorView.pose.weaponEuler, 0, 3);
    if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) {
      this.solveWeaponConstraint();
    } else {
      editorView.correctionKeys.captureActiveHandRelative();
      editorView.viewport.markDirty();
    }
    editorView.inspector.refreshControls();
  }

  int bakeGripConstraints(final int startKey, final int endKey, final float step) {
    if(editorView.clip == null || !editorView.weaponConstraint.isTwoHandedActive()) {
      return 0;
    }
    this.forceUndoPoint();
    final int s = Math.max(0, startKey);
    final int e = Math.min(editorView.clip.keyframeCount() - 1, endKey);
    int baked = 0;
    final StudioPose work = new StudioPose(editorView.rig.jointCount);
    final StudioPose nat = new StudioPose(editorView.rig.jointCount);
    for(float kp = s; kp <= e + 1e-4f; kp += Math.max(0.25f, step)) {
      final float clampedKp = Math.min(e, kp);
      editorView.clip.sample(clampedKp, nat);
      editorView.drafts.evaluatePreview(PoseStudioView.PreviewMode.CORRECTED, clampedKp, nat, work, 1.0f);
      final Matrix3f[] rTmp = editorView.rig.rotations(work.euler);
      final Vector3f[] pTmp = editorView.clip.skinJointPositions(editorView.rig, rTmp, clampedKp);
      float shiftY = work.rootOffset[1];
      if(work.ground) {
        final float[] tmpSkin = new float[editorView.rig.vertexCount * 3];
        editorView.rig.skin(rTmp, pTmp, tmpSkin, null, editorView.clip.usesDualQuaternionSkinning());
        float low = Float.MAX_VALUE;
        for(int i = 1; i < tmpSkin.length; i += 3) low = Math.min(low, tmpSkin[i]);
        shiftY = editorView.restMinY - low;
      }
      editorView.weaponConstraint.solve(editorView.rig, editorView.ik, work, new Vector3f(work.rootOffset[0], shiftY, work.rootOffset[2]), editorView.limits.isSelected());
      final StudioCorrectionLayer.CorrectiveKeyframe kf = editorView.correctionLayer.insertOrUpdate(
        clampedKp, StudioKeyCompose.toStored(work, nat, editorView.drafts.fieldRoot()), nat, editorView.rig, StudioCorrectionLayer.Scope.BODY_AND_WEAPON, BodyRegion.FULL_BODY, -1
      );
      kf.weaponAttachMode = StudioCorrectionLayer.WeaponAttachMode.WORLD;
      if(editorView.clip.isBattle()) {
        StudioCorrectionLayer.narrowBakedBattleKey(kf, work, nat);   // battle replay: author only what the grip solve changed
      }
      baked++;
    }
    editorView.drafts.applyPlayheadPose();
    editorView.timelineControls.updateTimelineUi();
    editorView.say(String.format("Baked %d grip keyframes across keys %d..%d", baked, s, e));
    return baked;
  }

  void moveFromControls(final int axis, final float centimetres) {
    this.recordUndo();
    if(editorView.selected == PoseStudioView.WEAPON) {
      editorView.pose.weaponPos[axis] = centimetres / 100f;
      if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) {
        this.solveWeaponConstraint();
      } else {
        editorView.correctionKeys.captureActiveHandRelative();
      }
    } else {
      editorView.pose.rootOffset[axis] = centimetres / 100f;
    }
    editorView.viewport.markDirty();
    editorView.autosave.playFromStart();
  }

  void snapWeaponToHand(final String jointName, final float[] localPoint) {
    if(editorView.weapon == null) {
      return;
    }
    editorView.viewport.flush();
    final Vector3f targetPos = StudioWeapon.handWorldTarget(editorView.rig, editorView.rot, editorView.pos, jointName, localPoint);
    if(targetPos == null) {
      editorView.say("Hand joint not found: " + jointName);
      return;
    }
    this.forceUndoPoint();
    final Vector3f origin = editorView.weapon.snapOriginForTarget(targetPos, editorView.pose.weaponEuler);
    editorView.pose.weaponPos = new float[] {origin.x, origin.y, origin.z};
    editorView.correctionKeys.captureActiveHandRelative();
    editorView.viewport.select(PoseStudioView.WEAPON);
    this.afterBulkChange("Weapon snapped to " + jointName);
  }

  void aimWeaponTwoHand() {
    if(editorView.weapon == null) {
      return;
    }
    editorView.viewport.flush();
    final Vector3f pUpper = StudioWeapon.handWorldTarget(editorView.rig, editorView.rot, editorView.pos, editorView.weapon.handJoint, editorView.weapon.handPoint);
    final Vector3f pLower = StudioWeapon.handWorldTarget(editorView.rig, editorView.rot, editorView.pos, editorView.weapon.handJoint2, editorView.weapon.handPoint2);
    if(pUpper == null || pLower == null) {
      this.snapWeaponToHand(editorView.weapon.handJoint, editorView.weapon.handPoint);
      return;
    }
    this.forceUndoPoint();
    editorView.pose.weaponEuler = StudioWeapon.eulerForShaftDir(new Vector3f(pUpper).sub(pLower), editorView.weapon.shaftAxisSource);
    final Vector3f origin = editorView.weapon.snapOriginForTarget(pUpper, editorView.pose.weaponEuler);
    editorView.pose.weaponPos = new float[] {origin.x, origin.y, origin.z};
    editorView.correctionKeys.captureActiveHandRelative();
    editorView.viewport.select(PoseStudioView.WEAPON);
    this.afterBulkChange("Weapon aimed " + editorView.weapon.handJoint2 + " -> " + editorView.weapon.handJoint);
  }

  void setRootOffset(final float x, final float y, final float z) {
    this.recordUndo();
    editorView.pose.rootOffset = new float[] {x, y, z};
    this.afterBulkChange("Pelvis moved");
  }

  void fromControls(final int axis) {
    if(editorView.selected == PoseStudioView.WEAPON) {
      this.recordUndo();
      editorView.pose.weaponEuler[axis] = (float)editorView.sliders[axis].getValue();
      editorView.correctionKeys.captureActiveHandRelative();
      editorView.viewport.markDirty();
      if(editorView.ikMode && editorView.activeIkLimb != null) {
        editorView.gizmos.initIkLimbFromPose(editorView.activeIkLimb);
      }
      editorView.autosave.playFromStart();
      editorView.inspector.refreshControls();
      return;
    }
    if(editorView.selected < 0) {
      return;
    }
    final float[] e = editorView.pose.euler[editorView.selected].clone();
    e[axis] = (float)editorView.sliders[axis].getValue();
    this.recordUndo();
    this.applyEuler(editorView.selected, e);
  }

  void setMirror(final boolean on) {
    editorView.mirror.setSelected(on);
  }

  void setLimits(final boolean on) {
    editorView.limits.setSelected(on);
  }
}
