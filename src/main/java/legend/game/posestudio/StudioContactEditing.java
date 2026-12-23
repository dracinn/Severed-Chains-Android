package legend.game.posestudio;

import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import org.joml.Vector3f;

/** Captures, solves and applies environmental contacts to correction keys. */
final class StudioContactEditing {
  private final PoseStudioView editorView;

  StudioContactEditing(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  /** The scene shift of a pose, consistent with how the viewport draws it (honours the frozen floor height during an IK drag). */
  private Vector3f contactShiftOf(final StudioPose p) {
    final Vector3f s = StudioContactApply.shiftOf(editorView.rig, p);
    if(p.ground && editorView.frozenShiftY != null) {
      s.y = editorView.frozenShiftY;
    }
    return s;
  }

  float contactPlaneHeight() {
    return editorView.contacts.planeSet ? editorView.contacts.planeHeightM : editorView.restMinY;
  }

  static String limbName(final StudioIK.Limb l) {
    return switch(l) {
      case RIGHT_ARM -> "Right hand";
      case LEFT_ARM -> "Left hand";
      case RIGHT_LEG -> "Right foot";
      case LEFT_LEG -> "Left foot";
    };
  }

  String contactBlocked(final StudioIK.Limb limb) {
    if(editorView.ik.chain(limb) == null) {
      return "This character has no " + (limb.isLeg ? "leg" : "arm") + " chain for " + StudioContactEditing.limbName(limb).toLowerCase() + ".";
    }
    if(editorView.clip != null && editorView.mode != ExperienceMode.ADVANCED && !editorView.experience.replaySupport().joints()) {
      return "The game cannot replay joint corrections for this animation, so contacts are not offered here. " + editorView.experience.replaySupport().note();
    }
    if(editorView.clip != null && editorView.previewMode == PoseStudioView.PreviewMode.NATIVE) {
      return editorView.btnModeNative.getText() + " shows the animation without your changes. Switch to "
        + editorView.btnModeCorrected.getText() + " to plant a contact.";
    }
    if(!limb.isLeg && editorView.weaponConstraint.isTwoHandedActive() && (editorView.weaponConstraint.primary.limb == limb || editorView.weaponConstraint.secondary.limb == limb)) {
      return "The weapon's two-hand grip is holding the " + StudioContactEditing.limbName(limb).toLowerCase() + ". A contact would fight the grip, so it is refused. Set the weapon constraint to Free Weapon or Single-Hand first.";
    }
    return null;
  }

  void selftestContacts(final String limbs, final float rootDy, final boolean plane) {
    for(final String n : limbs.split(",")) {
      this.plantContact(StudioIK.Limb.valueOf(n.trim()));
    }
    editorView.ikLimbBox.setValue(StudioIK.Limb.valueOf(limbs.split(",")[0].trim()));
    editorView.contacts.showPlane = plane;
    editorView.pose.rootOffset[1] += rootDy;
    editorView.viewport.markDirty();
    editorView.viewport.flush();
    editorView.refreshContactUi();
    editorView.viewport.updateOverlay();
    editorView.selectInspectorTab(PoseStudioView.InspectorTab.IK);
    final Tab shown = editorView.inspectorTabs.getSelectionModel().getSelectedItem();
    if(shown != null && shown.getContent() instanceof ScrollPane sp) {
      javafx.application.Platform.runLater(() -> javafx.application.Platform.runLater(() -> {
        if(!editorView.disposed) {
          sp.setVvalue(1.0);   // show the contact section in the screenshot
        }
      }));
    }
  }

  boolean plantContact(final StudioIK.Limb limb) {
    final String why = this.contactBlocked(limb);
    if(why != null) {
      editorView.say("Contact refused: " + why);
      editorView.poseEdits.notice("Contact refused: " + why);
      return false;
    }
    editorView.viewport.flush();
    editorView.poseEdits.forceUndoPoint();
    final Vector3f shift = this.contactShiftOf(editorView.pose);
    final StudioContacts.Contact c = editorView.contacts.capture(editorView.rig, editorView.ik, editorView.pose, shift, limb);
    c.locked = true;
    this.afterContactChange((limb.isLeg ? "Planted " : "Anchored ") + StudioContactEditing.limbName(limb).toLowerCase() + " at " + String.format("%.1f, %.1f, %.1f cm", c.targetWorld.x * 100f, c.targetWorld.y * 100f, c.targetWorld.z * 100f));
    return true;
  }

  boolean lockContact(final StudioIK.Limb limb) {
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    if(!c.captured) {
      return this.plantContact(limb);
    }
    final String why = this.contactBlocked(limb);
    if(why != null) {
      editorView.say("Contact refused: " + why);
      editorView.poseEdits.notice("Contact refused: " + why);
      return false;
    }
    editorView.poseEdits.forceUndoPoint();
    c.locked = true;
    this.afterContactChange("Holding " + StudioContactEditing.limbName(limb).toLowerCase() + " at its remembered spot");
    return true;
  }

  void releaseContact(final StudioIK.Limb limb) {
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    if(!c.locked) {
      editorView.say(StudioContactEditing.limbName(limb) + " is not planted.");
      return;
    }
    editorView.poseEdits.forceUndoPoint();
    c.locked = false;
    this.afterContactChange("Released " + StudioContactEditing.limbName(limb).toLowerCase());
  }

  void resetContact(final StudioIK.Limb limb) {
    editorView.poseEdits.forceUndoPoint();
    editorView.contacts.resetLimb(limb);
    this.afterContactChange("Reset " + StudioContactEditing.limbName(limb).toLowerCase() + " contact");
  }

  void recaptureContact(final StudioIK.Limb limb) {
    editorView.viewport.flush();
    editorView.poseEdits.forceUndoPoint();
    final boolean wasLocked = editorView.contacts.of(limb).locked;
    editorView.contacts.capture(editorView.rig, editorView.ik, editorView.pose, this.contactShiftOf(editorView.pose), limb);
    editorView.contacts.of(limb).locked = wasLocked;
    this.afterContactChange("Captured the current position of the " + StudioContactEditing.limbName(limb).toLowerCase());
  }

  void setContactTarget(final StudioIK.Limb limb, final Vector3f worldM) {
    editorView.viewport.flush();
    editorView.poseEdits.forceUndoPoint();
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    if(!c.captured) {
      editorView.contacts.capture(editorView.rig, editorView.ik, editorView.pose, this.contactShiftOf(editorView.pose), limb);
    }
    c.targetWorld.set(worldM);
    this.afterContactChange("Moved the " + StudioContactEditing.limbName(limb).toLowerCase() + " contact to " + String.format("%.1f, %.1f, %.1f cm", worldM.x * 100f, worldM.y * 100f, worldM.z * 100f));
  }

  void snapContactToPlane(final StudioIK.Limb limb) {
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    if(!c.captured) {
      editorView.say("Plant or capture the " + StudioContactEditing.limbName(limb).toLowerCase() + " first.");
      return;
    }
    this.setContactTarget(limb, new Vector3f(c.targetWorld.x, this.contactPlaneHeight(), c.targetWorld.z));
  }

  void setContactPlaneHeight(final float metres) {
    editorView.poseEdits.forceUndoPoint();
    editorView.contacts.planeHeightM = metres;
    editorView.contacts.planeSet = true;
    this.afterContactChange("Reference plane height " + String.format("%.1f cm", metres * 100f));
  }

  void setContactPlaneVisible(final boolean visible) {
    if(editorView.contacts.showPlane != visible) {
      editorView.poseEdits.forceUndoPoint();
    }
    editorView.contacts.showPlane = visible;
    editorView.viewport.updateOverlay();
  }

  void setContactOrientationLock(final StudioIK.Limb limb, final boolean on) {
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    if(!c.captured) {
      editorView.say("Plant or capture the " + StudioContactEditing.limbName(limb).toLowerCase() + " first.");
      return;
    }
    editorView.viewport.flush();
    editorView.poseEdits.forceUndoPoint();
    if(on) {
      final StudioIK.Chain ch = editorView.ik.chain(limb);
      c.orientation.set(editorView.rig.rotations(editorView.pose.euler)[ch.end]);
    }
    c.lockOrientation = on;
    this.afterContactChange((on ? "Keeping the angle of the " : "Letting the angle of the ") + StudioContactEditing.limbName(limb).toLowerCase() + (on ? " fixed" : " follow the leg"));
  }

  void setContactSoleDrop(final StudioIK.Limb limb, final float cm) {
    final StudioContacts.Contact c = editorView.contacts.of(limb);
    editorView.viewport.flush();
    editorView.poseEdits.forceUndoPoint();
    final boolean wasLocked = c.locked;
    c.offsetLocal.set(0, -Math.max(0f, cm) / 100f, 0);
    c.offsetSource = StudioContacts.OffsetSource.MANUAL;
    editorView.contacts.capture(editorView.rig, editorView.ik, editorView.pose, this.contactShiftOf(editorView.pose), limb);
    c.locked = wasLocked;
    this.afterContactChange("Contact point of the " + StudioContactEditing.limbName(limb).toLowerCase() + " set to " + String.format("%.1f cm", Math.max(0f, cm)) + " below the joint");
  }

  /** A contact tool leaves what it moved as a draft; K or Apply writes it, Auto Key does not. */
  private void afterContactChange(final String message) {
    editorView.contactAction = true;
    editorView.editRefused = false;
    try {
      editorView.viewport.markDirty();
    } finally {
      editorView.contactAction = false;
    }
    editorView.viewport.flush();
    editorView.autosave.playFromStart();
    editorView.inspector.refreshControls();
    editorView.viewport.updateOverlay();
    if(!editorView.editRefused) {
      editorView.say(message);
    }
  }

  /** Called from markDirty: re-solves the held limbs for the pose that was just edited. The root, other limbs and the weapon are never touched. */
  void enforceContacts() {
    if(editorView.contactBusy || !editorView.contacts.anyLocked()) {
      return;
    }
    if(editorView.clip != null && editorView.previewMode == PoseStudioView.PreviewMode.NATIVE) {
      return;   // Original shows the animation exactly as it is
    }
    editorView.contactBusy = true;
    try {
      editorView.contacts.enforce(editorView.rig, editorView.ik, editorView.pose, this::contactShiftOf, editorView.limits.isSelected());
    } finally {
      editorView.contactBusy = false;
    }
    editorView.refreshContactUi();
  }

  /** A hand contact and a two-hand weapon grip on the same hand are refused (no new whole-body solver). Called when a project is loaded: the contact is released, never the grip. */
  void reconcileContactConflicts() {
    if(!editorView.weaponConstraint.isTwoHandedActive()) {
      return;
    }
    for(final StudioContacts.Contact c : editorView.contacts.all()) {
      if(c.locked && !c.limb.isLeg && (editorView.weaponConstraint.primary.limb == c.limb || editorView.weaponConstraint.secondary.limb == c.limb)) {
        c.locked = false;
        editorView.poseEdits.notice("The " + StudioContactEditing.limbName(c.limb).toLowerCase() + " contact was released: the weapon's two-hand grip holds that hand.");
      }
    }
  }

  /** Why the weapon constraint mode cannot change to {@code mode} because of a held hand contact, or null. */
  String weaponModeBlockedByContact(final StudioWeaponConstraint.Mode mode) {
    if(mode != StudioWeaponConstraint.Mode.TWO_HAND_HAND_DRIVEN && mode != StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) {
      return null;
    }
    for(final StudioContacts.Contact c : editorView.contacts.locked()) {
      if(!c.limb.isLeg && (editorView.weaponConstraint.primary.limb == c.limb || editorView.weaponConstraint.secondary.limb == c.limb)) {
        return "the " + StudioContactEditing.limbName(c.limb).toLowerCase() + " is anchored by a contact. Release it first; a contact and a two-hand grip would fight over that hand.";
      }
    }
    return null;
  }

  String contactApplyBlocked() {
    if(editorView.clip == null) {
      return "Open an animation first (Load Animation); contacts can be applied to keys only on an animation.";
    }
    if(!editorView.contacts.anyLocked()) {
      return "Plant a foot or anchor a hand first.";
    }
    final ReplaySupport rs = editorView.experience.replaySupport();
    if(!rs.joints()) {
      return "The game does not replay corrections for this character's battle animations yet" + (rs.note().isEmpty() ? "." : ". " + rs.note());
    }
    return null;
  }

  StudioContactApply.Plan previewContactApply(final java.util.List<Float> positions, final boolean allowNewKeys) {
    return StudioContactApply.run(editorView.rig, editorView.ik, editorView.clip, editorView.correctionLayer.copy(), editorView.contacts, positions, allowNewKeys, editorView.limits.isSelected(), editorView.weapon != null ? editorView.weapon.handJoint : "RightHand");
  }

  StudioContactApply.Plan applyContactsToKeys(final java.util.List<Float> positions, final boolean allowNewKeys) {
    final String why = this.contactApplyBlocked();
    if(why != null) {
      editorView.say("Apply contacts refused: " + why);
      editorView.poseEdits.notice("Apply contacts refused: " + why);
      return null;
    }
    editorView.viewport.flush();
    final PoseStudioView.EditorSnapshot before = editorView.poseEdits.editorSnapshot();
    final StudioContactApply.Plan p = StudioContactApply.run(editorView.rig, editorView.ik, editorView.clip, editorView.correctionLayer, editorView.contacts, positions, allowNewKeys, editorView.limits.isSelected(), editorView.weapon != null ? editorView.weapon.handJoint : "RightHand");
    if(p.affected() > 0) {
      editorView.undo.push(before);
      if(editorView.undo.size() > 200) {
        editorView.undo.removeLast();
      }
      editorView.redo.clear();
      editorView.lastEditNanos = 0;
      editorView.unsavedFrameEdits = false;
      editorView.drafts.applyPlayheadPose();
      editorView.autosave.playFromStart();
    }
    editorView.say(StudioContactEditing.contactApplySummary(p));
    return p;
  }

  static String contactApplySummary(final StudioContactApply.Plan p) {
    final StringBuilder sb = new StringBuilder("Apply contacts: ");
    sb.append(p.changedExisting().size()).append(" existing key(s) changed, ").append(p.newKeys().size()).append(" new key(s) created");
    if(p.alreadyHeld() > 0) {
      sb.append(", ").append(p.alreadyHeld()).append(" already held the contact");
    }
    if(p.skippedNoKey() > 0) {
      sb.append(", ").append(p.skippedNoKey()).append(" position(s) skipped (no key there)");
    }
    if(p.unreachable() > 0) {
      sb.append(", ").append(p.unreachable()).append(" key(s) left unchanged because the contact cannot be reached");
      if(!p.firstUnreachableReason().isEmpty()) {
        sb.append(" (").append(p.firstUnreachableReason()).append(")");
      }
    }
    return sb.append('.').toString();
  }

  String contactsFingerprint() {
    final StringBuilder sb = new StringBuilder();
    for(final StudioContacts.Contact c : editorView.contacts.all()) {
      sb.append(c.limb).append(c.captured).append(c.locked).append(c.targetWorld).append(c.offsetLocal).append(c.offsetSource).append(c.lockOrientation).append(c.orientation).append(';');
    }
    sb.append(editorView.contacts.planeSet).append(editorView.contacts.planeHeightM).append(editorView.contacts.showPlane);
    return sb.toString();
  }
}
