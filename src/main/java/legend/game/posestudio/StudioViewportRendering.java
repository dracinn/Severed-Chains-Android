package legend.game.posestudio;

import javafx.geometry.Point2D;
import javafx.scene.DepthTest;
import javafx.scene.control.TreeItem;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Window;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.CullFace;
import javafx.scene.shape.Cylinder;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.Sphere;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.shape.VertexFormat;
import javafx.scene.transform.Affine;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/** Renders the editor rig, overlays and gizmos in the Studio viewport. */
final class StudioViewportRendering {
  private final PoseStudioView editorView;

  StudioViewportRendering(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  PhongMaterial flat(final Color c) {
    final PhongMaterial m = new PhongMaterial(Color.BLACK);
    m.setSpecularColor(Color.BLACK);
    final javafx.scene.image.WritableImage img = new javafx.scene.image.WritableImage(1, 1);
    img.getPixelWriter().setColor(0, 0, c);
    m.setSelfIlluminationMap(img);
    return m;
  }

  PhongMaterial flatTranslucent(final Color c, final double alpha) {
    final Color ca = new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha);
    final PhongMaterial m = new PhongMaterial(ca);
    m.setSpecularColor(Color.TRANSPARENT);
    return m;
  }

  /** Torus around the local Z axis (ring in the XY plane). */
  static TriangleMesh torus(final double major, final double minor, final int around, final int tube) {
    final TriangleMesh t = new TriangleMesh(VertexFormat.POINT_TEXCOORD);
    final float[] pts = new float[around * tube * 3];
    for(int i = 0; i < around; i++) {
      final double a = 2 * Math.PI * i / around;
      for(int k = 0; k < tube; k++) {
        final double b = 2 * Math.PI * k / tube;
        final double r = major + minor * Math.cos(b);
        final int o = (i * tube + k) * 3;
        pts[o] = (float)(r * Math.cos(a));
        pts[o + 1] = (float)(r * Math.sin(a));
        pts[o + 2] = (float)(minor * Math.sin(b));
      }
    }
    t.getPoints().setAll(pts);
    t.getTexCoords().setAll(0, 0);
    final int[] f = new int[around * tube * 12];
    int n = 0;
    for(int i = 0; i < around; i++) {
      for(int k = 0; k < tube; k++) {
        final int i2 = (i + 1) % around;
        final int k2 = (k + 1) % tube;
        final int a = i * tube + k;
        final int b = i2 * tube + k;
        final int c = i2 * tube + k2;
        final int d = i * tube + k2;
        f[n++] = a; f[n++] = 0; f[n++] = b; f[n++] = 0; f[n++] = c; f[n++] = 0;
        f[n++] = a; f[n++] = 0; f[n++] = c; f[n++] = 0; f[n++] = d; f[n++] = 0;
      }
    }
    t.getFaces().setAll(f);
    return t;
  }

  private static Vector3f toScene(final Vector3f src) {
    return new Vector3f((float)(src.x * PoseStudioView.S), (float)(-src.y * PoseStudioView.S), (float)(-src.z * PoseStudioView.S));
  }

  private static Affine affine(final Vector3f xAxis, final Vector3f yAxis, final Vector3f zAxis, final Vector3f origin) {
    return new Affine(xAxis.x, yAxis.x, zAxis.x, origin.x, xAxis.y, yAxis.y, zAxis.y, origin.y, xAxis.z, yAxis.z, zAxis.z, origin.z);
  }

  static Vector3f perpendicular(final Vector3f v) {
    final Vector3f ref = Math.abs(v.y) < 0.9f ? new Vector3f(0, 1, 0) : new Vector3f(1, 0, 0);
    return new Vector3f(ref).cross(v).normalize();
  }

  void markDirty() {
    // Judged before held contacts re-solve their limbs: the solver moving a joint is not the user editing it.
    final boolean edited = editorView.shownPose == null || !StudioDraftWorkflow.samePose(editorView.pose, editorView.shownPose);
    editorView.contactEdits.enforceContacts();
    editorView.dirty = true;
    if(edited || editorView.contactAction) {
      editorView.correctionKeys.syncPoseToActiveKeyframe(edited);
    } else {
      editorView.shownPose = editorView.pose.copy();
    }
    if(editorView.clip == null && editorView.documentTitle.get() != null) {
      editorView.drafts.refreshDocumentTitle();
    }
  }

  void refreshAfterSkinSwap() {
    editorView.dirty = true;
    this.flush();
  }

  void flush() {
    if(editorView.dirty) {
      editorView.dirty = false;
      this.recompute();
    }
  }

  /** Rotations, joint positions and floor shift of a pose, with its mesh skinned into the scratch buffers. */
  private void solve(final StudioPose of) {
    editorView.rot = editorView.rig.rotations(of.euler);
    final Vector3f[] p = editorView.clip == null ? editorView.rig.positions(editorView.rot) : editorView.clip.skinJointPositions(editorView.rig, editorView.rot, editorView.playheadKeyPos);
    editorView.rig.skin(editorView.rot, p, editorView.skinPos, editorView.skinNrm, editorView.clip != null && editorView.clip.usesDualQuaternionSkinning());
    // pelvis translation, or the vertical shift that keeps the lowest point of the model on the rest floor
    float shiftY = of.rootOffset[1];
    if(of.ground) {
      float low = Float.MAX_VALUE;
      for(int i = 1; i < editorView.skinPos.length; i += 3) {
        low = Math.min(low, editorView.skinPos[i]);
      }
      shiftY = editorView.frozenShiftY != null ? editorView.frozenShiftY : editorView.restMinY - low;
    }
    editorView.lastShiftY = shiftY;
    final Vector3f shift = new Vector3f(of.rootOffset[0], shiftY, of.rootOffset[2]);
    for(final Vector3f v : p) {
      v.add(shift);
    }
    editorView.pos = p;
  }

  void recompute() {
    this.solve(editorView.pose);
    if(!editorView.samplingClip
      && editorView.weapon != null
      && !editorView.weaponConstraint.isTwoHandedActive()
      && editorView.weaponModeBox.getValue() == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE) {
      if(!editorView.hasActiveHandRelative) {
        editorView.correctionKeys.captureActiveHandRelative();
      } else {
        this.applyActiveHandRelative(editorView.rot, editorView.pos);
        if(editorView.shownPose != null) {
          // the weapon following the hand is part of drawing, not a user edit
          System.arraycopy(editorView.pose.weaponPos, 0, editorView.shownPose.weaponPos, 0, 3);
          System.arraycopy(editorView.pose.weaponEuler, 0, editorView.shownPose.weaponEuler, 0, 3);
        }
      }
    }
    // A held older draft is painted from here on; the tools keep the joints and floor shift of the working pose.
    final StudioPose drawn = editorView.drafts.drawnPose();
    final Matrix3f[] workingRot = editorView.rot;
    final Vector3f[] workingPos = editorView.pos;
    final float workingShiftY = editorView.lastShiftY;
    if(drawn != editorView.pose) {
      this.solve(drawn);
    }
    final Vector3f shift = new Vector3f(drawn.rootOffset[0], editorView.lastShiftY, drawn.rootOffset[2]);
    editorView.markerPos = editorView.pos;
    editorView.rot = workingRot;
    editorView.pos = workingPos;
    editorView.lastShiftY = workingShiftY;
    for(int i = 0; i < editorView.skinPos.length; i += 3) {
      editorView.meshPoints[i] = (float)((editorView.skinPos[i] + shift.x) * PoseStudioView.S);
      editorView.meshPoints[i + 1] = (float)(-(editorView.skinPos[i + 1] + shift.y) * PoseStudioView.S);
      editorView.meshPoints[i + 2] = (float)(-(editorView.skinPos[i + 2] + shift.z) * PoseStudioView.S);
    }
    if(editorView.explicitNormals) {
      for(int i = 0; i < editorView.skinNrm.length; i += 3) {
        editorView.meshNormals[i] = editorView.skinNrm[i];
        editorView.meshNormals[i + 1] = -editorView.skinNrm[i + 1];
        editorView.meshNormals[i + 2] = -editorView.skinNrm[i + 2];
      }
      editorView.mesh.getNormals().setAll(editorView.meshNormals);
    }
    editorView.mesh.getPoints().setAll(editorView.meshPoints);
    if(editorView.weapon != null) {
      editorView.weapon.applyTransform(drawn.weaponEuler, drawn.weaponPos);
      editorView.weapon.meshView.setVisible(drawn.weaponVisible && editorView.showWeapon.isSelected());
    }
    this.updateOverlay();
  }

  void updateOverlay() {
    final float k = editorView.viewportCamera.zoomFactor();
    for(int j = 0; j < editorView.rig.jointCount; j++) {
      final Sphere m = editorView.markers[j];
      if(m == null) {
        continue;
      }
      final boolean visible = editorView.showSkeleton.isSelected() && (editorView.showFingers.isSelected() || !editorView.rig.isFinger(j));
      m.setVisible(visible);
      final Vector3f p = StudioViewportRendering.toScene(editorView.markerPos[j]);
      final double r = (editorView.rig.isFinger(j) ? 0.35 : 0.9) * editorView.unit * k * (j == editorView.selected ? 1.5 : 1.0);
      m.setTranslateX(p.x);
      m.setTranslateY(p.y);
      m.setTranslateZ(p.z);
      m.setScaleX(r);
      m.setScaleY(r);
      m.setScaleZ(r);
      m.setMaterial(j == editorView.selected ? editorView.matSelected : editorView.rig.isFinger(j) ? editorView.matFinger : editorView.matJoint);
      final Cylinder b = editorView.bones[j];
      if(b != null) {
        b.setVisible(visible);
        final Vector3f a = StudioViewportRendering.toScene(editorView.markerPos[editorView.rig.parents[j]]);
        final Vector3f d = new Vector3f(p).sub(a);
        final float len = d.length();
        if(len > 1e-4f) {
          final Vector3f y = new Vector3f(d).div(len);
          final Vector3f x = StudioViewportRendering.perpendicular(y);
          final Vector3f z = new Vector3f(x).cross(y);
          final float th = editorView.unit * k * 0.45f;
          b.getTransforms().setAll(StudioViewportRendering.affine(new Vector3f(x).mul(th), new Vector3f(y).mul(len), new Vector3f(z).mul(th), new Vector3f(a).add(p).mul(0.5f)));
        }
      }
    }
    this.updateNativeGhostOverlay(k);
    this.updateGripMarkers(k);
    this.updateContactOverlay(k);
    this.updateGizmo();
  }

  private void updateNativeGhostOverlay(final float k) {
    final boolean ghost = editorView.nativeGhostBox.isSelected() && editorView.clip != null && editorView.showSkeleton.isSelected();
    if(!ghost) {
      for(int j = 0; j < editorView.rig.jointCount; j++) {
        if(editorView.nativeMarkers[j] != null) editorView.nativeMarkers[j].setVisible(false);
        if(editorView.nativeBones[j] != null) editorView.nativeBones[j].setVisible(false);
      }
      return;
    }
    final Matrix3f[] nRot = editorView.rig.rotations(editorView.nativeSamplePose.euler);
    final Vector3f[] nPos = editorView.clip.skinJointPositions(editorView.rig, nRot, editorView.playheadKeyPos);
    final Vector3f shift = new Vector3f(editorView.nativeSamplePose.rootOffset[0], editorView.lastShiftY, editorView.nativeSamplePose.rootOffset[2]);
    for(final Vector3f v : nPos) {
      v.add(shift);
    }
    for(int j = 0; j < editorView.rig.jointCount; j++) {
      final Sphere nm = editorView.nativeMarkers[j];
      if(nm == null) continue;
      final boolean visible = editorView.showFingers.isSelected() || !editorView.rig.isFinger(j);
      nm.setVisible(visible);
      final Vector3f p = StudioViewportRendering.toScene(nPos[j]);
      final double r = (editorView.rig.isFinger(j) ? 0.30 : 0.72) * editorView.unit * k;
      nm.setTranslateX(p.x);
      nm.setTranslateY(p.y);
      nm.setTranslateZ(p.z);
      nm.setScaleX(r);
      nm.setScaleY(r);
      nm.setScaleZ(r);
      final Cylinder nb = editorView.nativeBones[j];
      if(nb != null) {
        nb.setVisible(visible);
        final Vector3f a = StudioViewportRendering.toScene(nPos[editorView.rig.parents[j]]);
        final Vector3f d = new Vector3f(p).sub(a);
        final float len = d.length();
        if(len > 1e-4f) {
          final Vector3f y = new Vector3f(d).div(len);
          final Vector3f x = StudioViewportRendering.perpendicular(y);
          final Vector3f z = new Vector3f(x).cross(y);
          final float th = editorView.unit * k * 0.32f;
          nb.getTransforms().setAll(StudioViewportRendering.affine(new Vector3f(x).mul(th), new Vector3f(y).mul(len), new Vector3f(z).mul(th), new Vector3f(a).add(p).mul(0.5f)));
        }
      }
    }
    this.updateTrajectoryOverlay();
  }

  void updateTrajectoryOverlay() {
    editorView.trajectoryGroup.getChildren().clear();
    if(!editorView.battlePanel.showsTrajectory() || editorView.clip == null || editorView.clip.keyframeCount() < 2) {
      editorView.trajectoryGroup.setVisible(false);
      return;
    }
    editorView.trajectoryGroup.setVisible(true);
    final int hipsIdx = Math.max(0, editorView.rig.indexOf("Hips"));
    final Vector3f baseHips = new Vector3f(editorView.rig.pivots[hipsIdx]);
    final PhongMaterial pathMat = this.flat(Color.web("#38d9f5"));
    final PhongMaterial keyMat = this.flat(Color.web("#ffd166"));
    final PhongMaterial curMat = this.flat(Color.web("#ff5c5c"));
    final int nearestKey = Math.round(editorView.playheadKeyPos);
    Vector3f prevScene = null;
    for(int i = 0; i < editorView.clip.keyframeCount(); i++) {
      final StudioPose kp = editorView.clip.keyframes.get(i).pose;
      final Vector3f src = new Vector3f(baseHips).add(kp.rootOffset[0], kp.rootOffset[1], kp.rootOffset[2]);
      final Vector3f sc = StudioViewportRendering.toScene(src);
      final Sphere dot = new Sphere(i == nearestKey ? 1.8 * editorView.unit : 1.1 * editorView.unit);
      dot.setMaterial(i == nearestKey ? curMat : keyMat);
      dot.setTranslateX(sc.x);
      dot.setTranslateY(sc.y);
      dot.setTranslateZ(sc.z);
      editorView.trajectoryGroup.getChildren().add(dot);
      if(prevScene != null) {
        final Vector3f d = new Vector3f(sc).sub(prevScene);
        final float len = d.length();
        if(len > 1e-3f) {
          final Vector3f y = new Vector3f(d).div(len);
          final Vector3f x = StudioViewportRendering.perpendicular(y);
          final Vector3f z = new Vector3f(x).cross(y);
          final float th = 0.45f * editorView.unit;
          final Cylinder seg = new Cylinder(1.0, 1.0);
          seg.setMaterial(pathMat);
          seg.getTransforms().setAll(StudioViewportRendering.affine(new Vector3f(x).mul(th), new Vector3f(y).mul(len), new Vector3f(z).mul(th), new Vector3f(prevScene).add(sc).mul(0.5f)));
          editorView.trajectoryGroup.getChildren().add(seg);
        }
      }
      prevScene = sc;
    }
  }

  Point2D projectLocal(final Vector3f src) {
    return editorView.viewportCamera.projectLocal(src, editorView.sub);
  }

  Point2D projectToScene(final Vector3f src) {
    final Point2D p = editorView.viewportCamera.projectLocal(src, editorView.sub);
    return p == null ? null : editorView.sub.localToScene(p);
  }

  void lookFrom(final Vector3f dir) {
    editorView.viewportCamera.lookFrom(dir);
  }

  MeshView ring(final int k) {
    return editorView.rings[k];
  }

  Vector3f[] ringGeometry(final int k) {
    final float radius = editorView.unit * 12f * editorView.viewportCamera.zoomFactor() / (float)PoseStudioView.S;
    return new Vector3f[] {new Vector3f(editorView.pos[editorView.selected]), this.ringAxis(k), new Vector3f(radius, 0, 0)};
  }

  Matrix3f[] rotationsNow() {
    this.flush();
    return editorView.rot;
  }

  /** Window (scene) coordinates to viewport coordinates. */
  javafx.geometry.Point2D toViewPoint(final double sceneX, final double sceneY) {
    return editorView.sub.sceneToLocal(sceneX, sceneY);
  }

  /** Axis of ring k (source frame): the bone-frame axis as currently posed, or the world axis. */
  Vector3f ringAxis(final int k) {
    if(editorView.selected == PoseStudioView.WEAPON) {
      if(editorView.worldAxes.isSelected()) {
        return new Vector3f(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0);
      }
      final Matrix3f wf = StudioRig.eulerMatrix(editorView.pose.weaponEuler[0], editorView.pose.weaponEuler[1], editorView.pose.weaponEuler[2]);
      return wf.getColumn(k, new Vector3f()).normalize();
    }
    if(editorView.worldAxes.isSelected() || editorView.selected < 0) {
      return new Vector3f(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0);
    }
    final Matrix3f frame = new Matrix3f(editorView.rot[editorView.selected]).mul(editorView.rig.frame(editorView.selected));
    return frame.getColumn(k, new Vector3f()).normalize();
  }

  void buildIkGizmo(final Color[] axisColors) {
    editorView.ikTargetSphere.setMaterial(editorView.matIkReachable);
    editorView.ikTargetSphere.setCullFace(CullFace.NONE);
    editorView.ikTargetSphere.setDepthTest(DepthTest.DISABLE);
    editorView.ikGizmo.getChildren().add(editorView.ikTargetSphere);
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      final Cylinder shaft = new Cylinder(1.0, 1.0);
      shaft.setMaterial(editorView.ringMaterial[k]);
      shaft.setCullFace(CullFace.NONE);
      shaft.setDepthTest(DepthTest.DISABLE);
      final Sphere tip = new Sphere(1.0);
      tip.setMaterial(editorView.ringHot[k]);
      tip.setCullFace(CullFace.NONE);
      tip.setDepthTest(DepthTest.DISABLE);
      for(final javafx.scene.Node handle : new javafx.scene.Node[] {shaft, tip}) {
        handle.setOnMouseEntered(e -> shaft.setMaterial(editorView.ringHot[axis]));
        handle.setOnMouseExited(e -> {
          if(editorView.ikDragAxis != axis) {
            shaft.setMaterial(editorView.ringMaterial[axis]);
          }
        });
        handle.setOnMousePressed(e -> {
          if(e.getButton() == MouseButton.PRIMARY) {
            final Point2D p = this.toViewPoint(e.getSceneX(), e.getSceneY());
            editorView.gizmos.beginIkDrag(axis, p.getX(), p.getY());
          }
          e.consume();
        });
        handle.setOnMouseDragged(e -> {
          if(editorView.ikDragAxis == axis) {
            final Point2D p = this.toViewPoint(e.getSceneX(), e.getSceneY());
            editorView.gizmos.dragIk(p.getX(), p.getY());
          }
          e.consume();
        });
        handle.setOnMouseReleased(e -> {
          editorView.gizmos.endIkDrag();
          shaft.setMaterial(editorView.ringMaterial[axis]);
          e.consume();
        });
      }
      editorView.ikAxisShafts[k] = shaft;
      editorView.ikAxisTips[k] = tip;
      editorView.ikGizmo.getChildren().addAll(shaft, tip);
    }
    editorView.ikGizmo.setVisible(false);
  }

  void buildGripMarkers() {
    for(int i = 0; i < 2; i++) {
      final int idx = i;
      final Sphere s = i == 0 ? editorView.primaryGripMarker : editorView.secondaryGripMarker;
      s.setCullFace(CullFace.NONE);
      s.setDepthTest(DepthTest.DISABLE);
      s.setVisible(false);
      s.setOnMouseClicked(e -> {
        if(e.getButton() == MouseButton.PRIMARY) {
          editorView.selectedGripIndex = idx;
          final StudioWeaponConstraint.Grip g = idx == 0 ? editorView.weaponConstraint.primary : editorView.weaponConstraint.secondary;
          final StudioIK.Chain c = editorView.ik.chain(g.limb);
          if(c != null) {
            this.select(c.end);
          } else {
            this.updateOverlay();
          }
          e.consume();
        }
      });
      s.setOnMousePressed(MouseEvent::consume);
    }
  }

  private void updateGripMarkers(final float zoom) {
    final boolean show = editorView.weapon != null && editorView.showWeapon.isSelected();
    final Vector3f wPos = new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2]);
    final Matrix3f wRot = StudioRig.eulerMatrix(editorView.pose.weaponEuler[0], editorView.pose.weaponEuler[1], editorView.pose.weaponEuler[2]);
    final Matrix3f tmpR = new Matrix3f();
    for(int i = 0; i < 2; i++) {
      final Sphere m = i == 0 ? editorView.primaryGripMarker : editorView.secondaryGripMarker;
      final StudioWeaponConstraint.Grip g = i == 0 ? editorView.weaponConstraint.primary : editorView.weaponConstraint.secondary;
      if(!show || !g.captured) {
        m.setVisible(false);
        continue;
      }
      g.targetWorld(wPos, wRot, g.lastTargetWorld, tmpR);
      final Vector3f sc = StudioViewportRendering.toScene(g.lastTargetWorld);
      final float r = editorView.unit * (editorView.selectedGripIndex == i ? 1.45f : 1.05f) * zoom;
      m.setTranslateX(sc.x);
      m.setTranslateY(sc.y);
      m.setTranslateZ(sc.z);
      m.setScaleX(r);
      m.setScaleY(r);
      m.setScaleZ(r);
      if(editorView.selectedGripIndex == i) {
        m.setMaterial(editorView.matSelected);
      } else if(!g.locked) {
        m.setMaterial(editorView.matBone);
      } else {
        m.setMaterial(g.reachable ? editorView.matIkReachable : editorView.matIkUnreachable);
      }
      m.setVisible(true);
    }
  }

  void updateGizmo() {
    final boolean showWeapon = editorView.selected == PoseStudioView.WEAPON && editorView.weapon != null;
    final boolean showIk = (editorView.ikMode && editorView.activeIkLimb != null && !showWeapon) || showWeapon;
    editorView.ikGizmo.setVisible(showIk);
    if(showIk) {
      final float zoom = editorView.viewportCamera.zoomFactor();
      final float len = editorView.unit * 13f * zoom;
      final float thick = editorView.unit * 0.45f * zoom;
      final float tipR = editorView.unit * 1.15f * zoom;
      final Vector3f worldCenter = showWeapon
        ? new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2])
        : editorView.ikTargetWorld;
      final Vector3f center = StudioViewportRendering.toScene(worldCenter);
      editorView.ikTargetSphere.setTranslateX(center.x);
      editorView.ikTargetSphere.setTranslateY(center.y);
      editorView.ikTargetSphere.setTranslateZ(center.z);
      final float tr = editorView.unit * 1.25f * zoom;
      editorView.ikTargetSphere.setScaleX(tr);
      editorView.ikTargetSphere.setScaleY(tr);
      editorView.ikTargetSphere.setScaleZ(tr);
      editorView.ikTargetSphere.setVisible(!showWeapon);
      editorView.ikTargetSphere.setMaterial(editorView.ikResult.solved && !editorView.ikResult.reachable ? editorView.matIkUnreachable : editorView.matIkReachable);
      for(int k = 0; k < 3; k++) {
        final Vector3f a = new Vector3f(k == 0 ? 1 : 0, k == 1 ? 1 : 0, k == 2 ? 1 : 0);
        final Vector3f as = new Vector3f(a.x, -a.y, -a.z).normalize();
        final Vector3f u = StudioViewportRendering.perpendicular(as);
        final Vector3f v = new Vector3f(as).cross(u).normalize();
        final Vector3f mid = new Vector3f(center).fma(len * 0.5f, as);
        editorView.ikAxisShafts[k].getTransforms().setAll(StudioViewportRendering.affine(new Vector3f(u).mul(thick), new Vector3f(as).mul(len), new Vector3f(v).mul(thick), mid));
        final Vector3f tipPos = new Vector3f(center).fma(len, as);
        editorView.ikAxisTips[k].setTranslateX(tipPos.x);
        editorView.ikAxisTips[k].setTranslateY(tipPos.y);
        editorView.ikAxisTips[k].setTranslateZ(tipPos.z);
        editorView.ikAxisTips[k].setScaleX(tipR);
        editorView.ikAxisTips[k].setScaleY(tipR);
        editorView.ikAxisTips[k].setScaleZ(tipR);
      }
      if(!showWeapon) {
        editorView.gizmo.setVisible(false);
        return;
      }
    }
    editorView.gizmo.setVisible(editorView.selected >= 0 || showWeapon);
    if(editorView.selected < 0 && !showWeapon) {
      return;
    }
    final float radius = editorView.unit * 12f * 1.2f * editorView.viewportCamera.zoomFactor();
    final Vector3f center = StudioViewportRendering.toScene(editorView.selected == PoseStudioView.WEAPON ? new Vector3f(editorView.pose.weaponPos[0], editorView.pose.weaponPos[1], editorView.pose.weaponPos[2]) : editorView.pos[editorView.selected]);
    for(int k = 0; k < 3; k++) {
      final Vector3f a = this.ringAxis(k);
      final Vector3f u = StudioViewportRendering.perpendicular(a);
      final Vector3f v = new Vector3f(a).cross(u);
      // rings are built around local Z; source-frame vectors are converted to the scene frame (x, -y, -z)
      final Vector3f as = new Vector3f(a.x, -a.y, -a.z);
      final Vector3f us = new Vector3f(u.x, -u.y, -u.z);
      final Vector3f vs = new Vector3f(v.x, -v.y, -v.z);
      editorView.rings[k].getTransforms().setAll(StudioViewportRendering.affine(new Vector3f(us).mul(radius), new Vector3f(vs).mul(radius), new Vector3f(as).mul(radius), center));
    }
  }

  void select(final int j) {
    editorView.selected = j;
    editorView.experience.syncPartsList(j);
    editorView.experience.updateCapabilityState();
    if(editorView.ikMode && j >= 0) {
      final StudioIK.Limb limb = editorView.ik.limbForEndJoint(j);
      if(limb != null && limb != editorView.activeIkLimb) {
        editorView.gizmos.initIkLimbFromPose(limb);
      }
    }
    editorView.inspector.refreshControls();
    this.updateOverlay();
    if(j >= 0) {
      final TreeItem<Integer> item = this.findItem(editorView.tree.getRoot(), j);
      if(item != null) {
        editorView.tree.getSelectionModel().select(item);
      }
    }
  }

  TreeItem<Integer> findItem(final TreeItem<Integer> from, final int j) {
    if(from == null) {
      return null;
    }
    if(from.getValue() == j) {
      return from;
    }
    for(final TreeItem<Integer> c : from.getChildren()) {
      final TreeItem<Integer> f = this.findItem(c, j);
      if(f != null) {
        return f;
      }
    }
    return null;
  }

  private void updateContactOverlay(final float k) {
    final boolean plane = editorView.contacts.showPlane;
    editorView.contactPlane.setVisible(plane);
    if(plane) {
      editorView.contactPlane.setTranslateY(-editorView.contactEdits.contactPlaneHeight() * PoseStudioView.S);
    }
    for(final StudioContacts.Contact c : editorView.contacts.all()) {
      final Sphere m = editorView.contactMarkers[c.limb.ordinal()];
      final boolean show = c.captured && c.locked;
      m.setVisible(show);
      if(show) {
        final Vector3f p = StudioViewportRendering.toScene(c.targetWorld);
        final double r = 1.3 * editorView.unit * k;
        m.setTranslateX(p.x);
        m.setTranslateY(p.y);
        m.setTranslateZ(p.z);
        m.setScaleX(r);
        m.setScaleY(r);
        m.setScaleZ(r);
        m.setMaterial(c.reachable ? editorView.matContactHeld : editorView.matIkUnreachable);
      }
    }
  }

  /** Applies the captured hand-relative weapon offset to {@code this.pose} using the already-computed body {@code rot} and {@code pos}. */
  private void applyActiveHandRelative(final Matrix3f[] bodyRot, final Vector3f[] bodyPos) {
    if(!editorView.hasActiveHandRelative || editorView.weapon == null || editorView.rig == null) {
      return;
    }
    final int h = editorView.rig.indexOf(editorView.weapon.handJoint);
    if(h < 0) {
      return;
    }
    final Vector3f wp = bodyRot[h].transform(new Vector3f(editorView.activeHandRelPos[0], editorView.activeHandRelPos[1], editorView.activeHandRelPos[2])).add(bodyPos[h]);
    final Matrix3f wr = new Matrix3f(bodyRot[h]).mul(StudioRig.eulerMatrix(editorView.activeHandRelEuler[0], editorView.activeHandRelEuler[1], editorView.activeHandRelEuler[2]));
    final float[] we = StudioRig.eulerAngles(wr);
    editorView.pose.weaponPos[0] = wp.x;
    editorView.pose.weaponPos[1] = wp.y;
    editorView.pose.weaponPos[2] = wp.z;
    editorView.pose.weaponEuler[0] = we[0];
    editorView.pose.weaponEuler[1] = we[1];
    editorView.pose.weaponEuler[2] = we[2];
  }

  void setSkeletonVisible(final boolean on) {
    editorView.showSkeleton.setSelected(on);
    this.updateOverlay();
  }

  void setBattleGrounding(final boolean preserveY) {
    editorView.pose.ground = !preserveY;
    if(editorView.clip != null) {
      for(final StudioClip.Keyframe kf : editorView.clip.keyframes) {
        kf.pose.ground = !preserveY;
      }
    }
    if(editorView.shownPose != null) {
      editorView.shownPose.ground = !preserveY;   // a display setting, not a pose edit
    }
    this.markDirty();
    editorView.say(preserveY ? "Battle root Y preserved (grounding off)" : "Floor grounding enabled");
  }

  void refreshBattleTrajectory() {
    this.updateTrajectoryOverlay();
    this.markDirty();
  }
}
