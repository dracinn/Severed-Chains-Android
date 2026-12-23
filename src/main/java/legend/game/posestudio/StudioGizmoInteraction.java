package legend.game.posestudio;

import javafx.geometry.Point2D;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/** Handles pointer gestures and inverse-kinematics editing. */
final class StudioGizmoInteraction {
  private final PoseStudioView editorView;
  private float[] revealedRingEuler;

  StudioGizmoInteraction(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  Vector3f[] rayFor(final double px, final double py) {
    final Vector3f[] basis = editorView.viewportCamera.cameraBasis(); // right, up, forward (source frame)
    final Vector3f eye = editorView.viewportCamera.eyeSource();
    final double w = editorView.sub.getWidth();
    final double h = editorView.sub.getHeight();
    final double tan = Math.tan(Math.toRadians(editorView.viewportCamera.camera().getFieldOfView()) / 2);
    final double sx = (px - w / 2) / (h / 2) * tan;
    final double sy = (py - h / 2) / (h / 2) * tan;
    final Vector3f dir = new Vector3f(basis[2]).add(new Vector3f(basis[0]).mul((float)sx)).add(new Vector3f(basis[1]).mul((float)-sy)).normalize();
    return new Vector3f[] {eye, dir};
  }

  private Vector3f hitPlane(final double px, final double py) {
    final Vector3f[] ray = this.rayFor(px, py);
    final float denom = ray[1].dot(editorView.dragNormal);
    if(Math.abs(denom) < 0.08f) { // ring seen almost edge-on: the drag would jump, so hold still (turn the view to a better angle)
      return null;
    }
    final float t = new Vector3f(editorView.dragCenter).sub(ray[0]).dot(editorView.dragNormal) / denom;
    final float maxT = Math.max(20f, 10f * editorView.viewportCamera.distance() / 100f);
    if(!Float.isFinite(t) || t <= 0.05f || t > maxT) {
      return null;
    }
    return new Vector3f(ray[0]).fma(t, ray[1]);
  }

  void beginRingDrag(final int axis, final double px, final double py) {
    if(editorView.selected < 0 && !(editorView.selected == PoseStudioView.WEAPON && editorView.weapon != null)) {
      return;
    }
    this.revealedRingEuler = null;
    editorView.dragAxis = axis;
    editorView.dragNormal = editorView.viewport.ringAxis(axis);
    if(editorView.selected == PoseStudioView.WEAPON) {
      editorView.dragCenter = new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2]);
      editorView.dragEuler = editorView.pose.weaponEuler.clone();
      editorView.dragParent = new Matrix3f();
    } else {
      editorView.dragCenter = new Vector3f(editorView.pos[editorView.selected]);
      editorView.dragEuler = editorView.pose.euler[editorView.selected].clone();
      final int parent = editorView.rig.parents[editorView.selected];
      editorView.dragParent = parent < 0 ? new Matrix3f() : new Matrix3f(editorView.rot[parent]);
    }
    editorView.poseEdits.forceUndoPoint();
    editorView.lastEditNanos = System.nanoTime() + 3_600_000_000_000L; // the whole drag is one undo step
    editorView.frozenShiftY = editorView.lastShiftY; // the floor lock re-applies when the drag ends, so the pivot does not slide under the cursor

    // Face-on ring: angle between the grab point and the cursor around the ring axis (exact). Edge-on ring: drag along the ring's screen tangent.
    final Vector3f toCenter = new Vector3f(editorView.dragCenter).sub(editorView.viewportCamera.eyeSource()).normalize();
    editorView.dragLinear = Math.abs(toCenter.dot(editorView.dragNormal)) < 0.3f;
    editorView.dragStart = null;
    if(!editorView.dragLinear) {
      final Vector3f hit = this.hitPlane(px, py);
      editorView.dragStart = hit == null ? null : this.planar(hit);
      editorView.dragLinear = editorView.dragStart == null;
    }
    if(editorView.dragLinear) {
      this.beginLinearDrag(px, py);
    }
  }

  private void beginLinearDrag(final double px, final double py) {
    final Vector3f u = StudioViewportRendering.perpendicular(editorView.dragNormal);
    final Vector3f v = new Vector3f(editorView.dragNormal).cross(u);
    final float radius = editorView.unit * 12f * editorView.viewportCamera.zoomFactor() / (float)PoseStudioView.S;
    final Point2D centerPx = editorView.viewport.projectLocal(editorView.dragCenter);
    int best = 0;
    double bestDistance = Double.MAX_VALUE;
    double extent = 1;
    final int samples = 96;
    for(int i = 0; i < samples; i++) {
      final double a = 2 * Math.PI * i / samples;
      final Point2D p = editorView.viewport.projectLocal(new Vector3f(editorView.dragCenter).fma((float)(Math.cos(a) * radius), u).fma((float)(Math.sin(a) * radius), v));
      if(p == null || centerPx == null) {
        continue;
      }
      extent = Math.max(extent, p.distance(centerPx));
      final double d = Math.hypot(p.getX() - px, p.getY() - py);
      if(d < bestDistance) {
        bestDistance = d;
        best = i;
      }
    }
    final double a0 = 2 * Math.PI * best / samples;
    final double eps = 0.05;
    final Point2D before = editorView.viewport.projectLocal(new Vector3f(editorView.dragCenter).fma((float)(Math.cos(a0 - eps) * radius), u).fma((float)(Math.sin(a0 - eps) * radius), v));
    final Point2D after = editorView.viewport.projectLocal(new Vector3f(editorView.dragCenter).fma((float)(Math.cos(a0 + eps) * radius), u).fma((float)(Math.sin(a0 + eps) * radius), v));
    editorView.dragStartX = px;
    editorView.dragStartY = py;
    editorView.dragRadiusPx = extent;
    if(before != null && after != null && before.distance(after) > 1e-6) {
      final Point2D t = after.subtract(before).normalize();
      editorView.dragTangent = t;
    } else {
      editorView.dragTangent = new Point2D(1, 0);
    }
  }

  private Vector3f planar(final Vector3f hit) {
    final Vector3f v = new Vector3f(hit).sub(editorView.dragCenter);
    v.fma(-v.dot(editorView.dragNormal), editorView.dragNormal);
    return v.lengthSquared() < 1e-10f ? null : v.normalize();
  }

  void dragRing(final double px, final double py) {
    if(editorView.dragAxis < 0) {
      return;
    }
    if(editorView.dragLinear) {
      final double along = (px - editorView.dragStartX) * editorView.dragTangent.getX() + (py - editorView.dragStartY) * editorView.dragTangent.getY();
      this.rotateAboutAxis((float)(along / editorView.dragRadiusPx));
      return;
    }
    if(editorView.dragStart == null) {
      return;
    }
    final Vector3f hit = this.hitPlane(px, py);
    if(hit == null) {
      return;
    }
    final Vector3f cur = this.planar(hit);
    if(cur == null) {
      return;
    }
    final float angle = (float)Math.atan2(editorView.dragNormal.dot(new Vector3f(editorView.dragStart).cross(cur)), editorView.dragStart.dot(cur));
    this.rotateAboutAxis(angle);
  }

  void rememberRevealedRingPose() {
    if(editorView.dragAxis >= 0) {
      this.revealedRingEuler = (editorView.selected == PoseStudioView.WEAPON ? editorView.pose.weaponEuler : editorView.pose.euler[editorView.selected]).clone();
    }
  }

  private float[] ringEuler(final Matrix3f rotation) {
    final float[] fromDrag = StudioRig.eulerAngles(rotation);
    if(this.revealedRingEuler == null) {
      return fromDrag;
    }
    // Pointer angles remain relative to the original grab. Keep axes the gesture leaves alone at their revealed values.
    final float[] euler = this.revealedRingEuler.clone();
    StudioKeyCompose.overlayComponents(editorView.dragEuler, fromDrag, euler, 1e-3f);
    return euler;
  }

  void rotateAboutAxis(final float angle) {
    final Matrix3f d = new Matrix3f().rotation(angle, editorView.dragNormal.x, editorView.dragNormal.y, editorView.dragNormal.z);
    if(editorView.selected == PoseStudioView.WEAPON) {
      final Matrix3f q0 = StudioRig.eulerMatrix(editorView.dragEuler[0], editorView.dragEuler[1], editorView.dragEuler[2]);
      editorView.pose.weaponEuler = this.ringEuler(new Matrix3f(d).mul(q0));
      if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) {
        editorView.poseEdits.solveWeaponConstraint();
      } else {
        editorView.correctionKeys.captureActiveHandRelative();
        editorView.viewport.markDirty();
      }
      if(editorView.ikMode && editorView.activeIkLimb != null) {
        this.initIkLimbFromPose(editorView.activeIkLimb);
      }
      editorView.autosave.playFromStart();
      editorView.inspector.refreshControls();
      return;
    }
    final Matrix3f b = editorView.rig.frame(editorView.selected);
    final Matrix3f q0 = StudioRig.eulerMatrix(editorView.dragEuler[0], editorView.dragEuler[1], editorView.dragEuler[2]);
    // M' = D * M  with  M = Mp * B * Q * B^T   =>   Q' = B^T * Mp^T * D * Mp * B * Q
    final Matrix3f q = new Matrix3f(b).transpose().mul(new Matrix3f(editorView.dragParent).transpose()).mul(d).mul(editorView.dragParent).mul(b).mul(q0);
    editorView.poseEdits.applyEuler(editorView.selected, this.ringEuler(q));
  }

  void dragRingByAngle(final int axis, final float degrees) {
    this.beginRingDrag(axis, editorView.sub.getWidth() / 2, editorView.sub.getHeight() / 2);
    editorView.dragNormal = editorView.viewport.ringAxis(axis);
    this.rotateAboutAxis(degrees * PoseStudioView.DEG);
    this.endRingDrag();
  }

  void endRingDrag() {
    this.revealedRingEuler = null;
    editorView.dragAxis = -1;
    editorView.frozenShiftY = null;
    editorView.lastEditNanos = System.nanoTime();
    editorView.viewport.markDirty();
  }

  boolean isIkMode() {
    return editorView.ikMode;
  }

  StudioIK.SolveResult ikResult() {
    return editorView.ikResult;
  }

  void setIkMode(final boolean enabled) {
    if(editorView.ikMode == enabled) {
      return;
    }
    editorView.ikMode = enabled;
    editorView.btnModeFk.setSelected(!enabled);
    editorView.btnModeIk.setSelected(enabled);
    if(enabled) {
      StudioIK.Limb limb = editorView.selected >= 0 ? editorView.ik.limbForAnyJoint(editorView.selected) : null;
      if(limb == null) {
        limb = editorView.activeIkLimb != null ? editorView.activeIkLimb : StudioIK.Limb.RIGHT_ARM;
      }
      this.selectIkLimb(limb);
    } else {
      editorView.inspector.updateIkControls();
      editorView.viewport.updateOverlay();
    }
  }

  void selectIkLimb(final StudioIK.Limb limb) {
    if(limb == null || editorView.ik.chain(limb) == null) {
      return;
    }
    this.initIkLimbFromPose(limb);
    final StudioIK.Chain chain = editorView.ik.chain(limb);
    editorView.viewport.select(chain.end);
    editorView.inspector.updateIkControls();
  }

  void initIkLimbFromPose(final StudioIK.Limb limb) {
    final StudioIK.Chain chain = editorView.ik.chain(limb);
    if(chain == null) {
      return;
    }
    editorView.activeIkLimb = limb;
    editorView.rot = editorView.rig.rotations(editorView.pose.euler);
    final Vector3f[] modelPos = editorView.rig.positions(editorView.rot);
    final Vector3f shift = new Vector3f(editorView.pose.rootOffset[0], editorView.lastShiftY, editorView.pose.rootOffset[2]);
    editorView.ikTargetWorld.set(modelPos[chain.end]).add(shift);
    editorView.ikBasePoleDir.set(editorView.ik.inferPoleDirection(limb, modelPos));
    editorView.ikPoleDir.set(editorView.ikBasePoleDir);
    editorView.ikPoleRollDeg = 0f;
    editorView.ikMaintainRot.set(editorView.rot[chain.end]);
    editorView.ikResult.solved = true;
    editorView.ikResult.reachable = true;
    editorView.ikResult.reachErrorM = 0f;
    editorView.ikResult.targetPos.set(modelPos[chain.end]);
    editorView.ikResult.actualEndPos.set(modelPos[chain.end]);
    editorView.ikResult.actualMidPos.set(modelPos[chain.mid]);
    editorView.ikResult.usedPoleDir.set(editorView.ikPoleDir);
  }

  void setIkMaintainOrientation(final boolean maintain) {
    editorView.ikMaintainOrientBox.setSelected(maintain);
    if(maintain && editorView.activeIkLimb != null) {
      final StudioIK.Chain c = editorView.ik.chain(editorView.activeIkLimb);
      if(c != null) {
        editorView.rot = editorView.rig.rotations(editorView.pose.euler);
        editorView.ikMaintainRot.set(editorView.rot[c.end]);
      }
    }
  }

  void setIkPoleRollDegrees(final float deg) {
    editorView.ikPoleRollDeg = deg;
    if(editorView.ikMode && editorView.activeIkLimb != null) {
      editorView.poseEdits.forceUndoPoint();
      this.solveIkFromTarget();
    }
  }

  void setIkTargetWorld(final Vector3f targetWorld) {
    editorView.ikTargetWorld.set(targetWorld);
    if(editorView.activeIkLimb != null) {
      this.solveIkFromTarget();
    }
  }

  void resetIkTarget() {
    if(editorView.activeIkLimb == null) {
      return;
    }
    final StudioIK.Chain c = editorView.ik.chain(editorView.activeIkLimb);
    if(c == null) {
      return;
    }
    editorView.poseEdits.forceUndoPoint();
    if(editorView.clip != null) {
      editorView.clip.sample(editorView.playheadKeyPos, editorView.nativeSamplePose);
      final Matrix3f[] nRot = editorView.rig.rotations(editorView.nativeSamplePose.euler);
      final Vector3f[] nPos = editorView.clip.skinJointPositions(editorView.rig, nRot, editorView.playheadKeyPos);
      float shiftY = editorView.nativeSamplePose.rootOffset[1];
      if(editorView.nativeSamplePose.ground) {
        final float[] tmpSkin = new float[editorView.rig.vertexCount * 3];
        editorView.rig.skin(nRot, nPos, tmpSkin, null, editorView.clip.usesDualQuaternionSkinning());
        float low = Float.MAX_VALUE;
        for(int i = 1; i < tmpSkin.length; i += 3) {
          low = Math.min(low, tmpSkin[i]);
        }
        shiftY = editorView.restMinY - low;
      }
      editorView.ikTargetWorld.set(nPos[c.end]).add(editorView.nativeSamplePose.rootOffset[0], shiftY, editorView.nativeSamplePose.rootOffset[2]);
    } else {
      editorView.ikTargetWorld.set(editorView.rig.pivots[c.end]);
    }
    editorView.editRefused = false;
    this.solveIkFromTarget();
    if(!editorView.editRefused) {
      editorView.say("Reset IK target for " + editorView.activeIkLimb.label);
    }
  }

  void beginIkDrag(final int axis, final double px, final double py) {
    final boolean isWeapon = editorView.selected == PoseStudioView.WEAPON && editorView.weapon != null;
    if(!isWeapon && (!editorView.ikMode || editorView.activeIkLimb == null)) {
      return;
    }
    editorView.ikDragAxis = axis;
    editorView.ikDragAxisVec = new Vector3f(axis == 0 ? 1 : 0, axis == 1 ? 1 : 0, axis == 2 ? 1 : 0);
    final Vector3f origin = isWeapon
      ? new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2])
      : editorView.ikTargetWorld;
    final Vector3f toCam = new Vector3f(editorView.viewportCamera.eyeSource()).sub(origin);
    if(toCam.lengthSquared() < 1e-8f) {
      toCam.set(0, 0, 1);
    } else {
      toCam.normalize();
    }
    final Vector3f perp = new Vector3f(editorView.ikDragAxisVec).cross(toCam);
    if(perp.lengthSquared() < 1e-6f) {
      perp.set(StudioViewportRendering.perpendicular(editorView.ikDragAxisVec));
    }
    editorView.ikDragNormal = new Vector3f(perp).cross(editorView.ikDragAxisVec).normalize();
    editorView.dragCenter = new Vector3f(origin);
    editorView.dragNormal = editorView.ikDragNormal;
    final Vector3f hit = this.hitPlane(px, py);
    editorView.ikDragStartHit = hit != null ? hit : new Vector3f(origin);
    editorView.ikDragStartTarget = new Vector3f(origin);
    editorView.poseEdits.forceUndoPoint();
    editorView.lastEditNanos = System.nanoTime() + 3_600_000_000_000L;
    editorView.frozenShiftY = editorView.lastShiftY;
  }

  void dragIk(final double px, final double py) {
    if(editorView.ikDragAxis < 0 || editorView.ikDragStartHit == null) {
      return;
    }
    editorView.dragCenter = editorView.ikDragStartHit;
    editorView.dragNormal = editorView.ikDragNormal;
    final Vector3f hit = this.hitPlane(px, py);
    if(hit == null) {
      return;
    }
    final float rawDelta = new Vector3f(hit).sub(editorView.ikDragStartHit).dot(editorView.ikDragAxisVec);
    final float delta = Math.max(-10f, Math.min(10f, rawDelta));
    final Vector3f next = new Vector3f(editorView.ikDragStartTarget).fma(delta, editorView.ikDragAxisVec);
    if(editorView.selected == PoseStudioView.WEAPON && editorView.weapon != null) {
      if(editorView.viewportCamera.eyeSource().distance(next) < 0.35f) {
        return;
      }
      editorView.pose.weaponPos[0] = next.x;
      editorView.pose.weaponPos[1] = next.y;
      editorView.pose.weaponPos[2] = next.z;
      if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) {
        editorView.poseEdits.solveWeaponConstraint();
      } else {
        editorView.correctionKeys.captureActiveHandRelative();
        editorView.viewport.markDirty();
      }
      editorView.autosave.playFromStart();
      editorView.inspector.refreshControls();
      return;
    }
    editorView.ikTargetWorld.set(next);
    this.solveIkFromTarget();
  }

  void endIkDrag() {
    editorView.ikDragAxis = -1;
    editorView.frozenShiftY = null;
    editorView.lastEditNanos = System.nanoTime();
    editorView.viewport.markDirty();   // Auto Key records there, and only when the drag changed the pose
  }

  void solveIkFromTarget() {
    if(editorView.activeIkLimb == null) {
      return;
    }
    if(editorView.contacts.of(editorView.activeIkLimb).locked && editorView.contacts.of(editorView.activeIkLimb).captured) {
      final String m = StudioContactEditing.limbName(editorView.activeIkLimb) + " is " + (editorView.activeIkLimb.isLeg ? "planted" : "anchored") + ". Release it to move it by hand, or move its held spot (Advanced) or press Capture current position.";
      editorView.say(m);
      editorView.poseEdits.notice(m);
      return;
    }
    final StudioIK.Chain c = editorView.ik.chain(editorView.activeIkLimb);
    if(c == null) {
      return;
    }
    final float shiftY = editorView.frozenShiftY != null ? editorView.frozenShiftY : editorView.lastShiftY;
    final Vector3f shift = new Vector3f(editorView.pose.rootOffset[0], shiftY, editorView.pose.rootOffset[2]);
    final Vector3f targetModel = new Vector3f(editorView.ikTargetWorld).sub(shift);

    // Rotate base pole direction around the limb ray by ikPoleRollDeg
    editorView.rot = editorView.rig.rotations(editorView.pose.euler);
    final Vector3f[] modelPos = editorView.rig.positions(editorView.rot);
    final Vector3f ray = new Vector3f(targetModel).sub(modelPos[c.upper]);
    final Vector3f pole = new Vector3f(editorView.ikBasePoleDir);
    if(Math.abs(editorView.ikPoleRollDeg) > 1e-3f && ray.lengthSquared() > 1e-8f) {
      ray.normalize();
      new Matrix3f().rotation((float) Math.toRadians(editorView.ikPoleRollDeg), ray.x, ray.y, ray.z).transform(pole);
    }

    editorView.ik.solveModelSpace(
      editorView.activeIkLimb,
      editorView.pose,
      targetModel,
      pole,
      editorView.limits.isSelected(),
      editorView.ikMaintainOrientBox.isSelected() ? editorView.ikMaintainRot : null,
      editorView.ikResult
    );
    if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_HAND_DRIVEN) {
      editorView.poseEdits.solveWeaponConstraint();
    } else {
      editorView.viewport.markDirty();
    }
    editorView.autosave.playFromStart();
    editorView.inspector.refreshControls();
  }
}
