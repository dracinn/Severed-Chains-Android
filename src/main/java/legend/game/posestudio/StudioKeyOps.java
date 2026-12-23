package legend.game.posestudio;

import org.joml.Matrix3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Phase 9: editor-only operations on the corrective keys of a {@link StudioCorrectionLayer}. Nothing here touches the correction schema, the baseline clip or the runtime; every operation either
 * succeeds completely or changes nothing ({@link Result#ok()} false with the reason), so the view can wrap each call in exactly one undo transaction.
 *
 * <p>Keys are addressed by their key position (the layer is copied for undo, so object identity does not survive). Positions live on the editor's half-key grid; two keys closer than
 * {@link #COLLISION} are a collision.
 */
public final class StudioKeyOps {
  /** Two corrective keys closer than this are the same key (matches {@link StudioCorrectionLayer#findAt} usage in the view). */
  public static final float COLLISION = 0.05f;
  private static final float EPS = 1e-4f;

  private StudioKeyOps() { }

  /** Outcome of an operation. {@code positions} are the key positions the operation produced (new selection), {@code keys} how many keys it touched. */
  public record Result(boolean ok, String message, List<Float> positions, int keys, int joints, int skippedKeys) {
    static Result fail(final String message) {
      return new Result(false, message, List.of(), 0, 0, 0);
    }

    static Result ok(final String message, final List<Float> positions, final int keys) {
      return new Result(true, message, positions, keys, 0, 0);
    }
  }

  /** Copies of the selected keys for Copy/Paste, with their original positions (paste preserves the spacing relative to the earliest). */
  public record Clipboard(List<StudioCorrectionLayer.CorrectiveKeyframe> keys, String rigSha, String character) {
    public boolean isEmpty() {
      return this.keys.isEmpty();
    }

    public float span() {
      return this.keys.isEmpty() ? 0f : this.keys.get(this.keys.size() - 1).keyPos - this.keys.get(0).keyPos;
    }
  }

  // ---- selection helpers

  /** The corrective keys at the given positions, in position order. Positions with no key are ignored. */
  public static List<StudioCorrectionLayer.CorrectiveKeyframe> resolve(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> out = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : layer.keyframes) {
      for(final float p : positions) {
        if(Math.abs(kf.keyPos - p) <= COLLISION) {
          out.add(kf);
          break;
        }
      }
    }
    out.sort(Comparator.comparingDouble(k -> k.keyPos));
    return out;
  }

  /** Shift-click range: every corrective key between two positions (inclusive), in order. */
  public static List<Float> rangeBetween(final StudioCorrectionLayer layer, final float a, final float b) {
    final float lo = Math.min(a, b) - COLLISION;
    final float hi = Math.max(a, b) + COLLISION;
    final List<Float> out = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : layer.keyframes) {
      if(kf.keyPos >= lo && kf.keyPos <= hi) {
        out.add(kf.keyPos);
      }
    }
    out.sort(null);
    return out;
  }

  /** Is any key of {@code layer} (other than those in {@code ignore}) within the collision distance of {@code pos}? */
  private static boolean collides(final StudioCorrectionLayer layer, final float pos, final List<StudioCorrectionLayer.CorrectiveKeyframe> ignore) {
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : layer.keyframes) {
      if(ignore.contains(kf)) {
        continue;
      }
      if(Math.abs(kf.keyPos - pos) <= COLLISION) {
        return true;
      }
    }
    return false;
  }

  /** Editor grid: half keys. */
  public static float snap(final float v) {
    return Math.round(v * 2f) * 0.5f;
  }

  // ---- move / duplicate / copy / paste / delete

  /** Moves the selected keys by {@code delta} keys (snapped to the half-key grid). Spacing is preserved; bounds and collisions with unselected keys refuse the whole move. */
  public static Result move(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions, final float delta, final int keyCount) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> sel = resolve(layer, positions);
    if(sel.isEmpty()) {
      return Result.fail("No corrective keys selected");
    }
    final float d = snap(delta);
    if(Math.abs(d) < EPS) {
      return Result.fail("Nothing to move (offset 0)");
    }
    final float max = Math.max(0, keyCount - 1);
    final float first = sel.get(0).keyPos + d;
    final float last = sel.get(sel.size() - 1).keyPos + d;
    if(first < -EPS || last > max + EPS) {
      return Result.fail(String.format("Move refused: the keys would leave the clip (valid range 0..%.1f, they would span %.1f..%.1f)", max, first, last));
    }
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : sel) {
      if(collides(layer, kf.keyPos + d, sel)) {
        return Result.fail(String.format("Move refused: a corrective key already exists at %.1f (nothing was changed)", kf.keyPos + d));
      }
    }
    final List<Float> out = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : sel) {
      kf.keyPos = snap(kf.keyPos + d);
      out.add(kf.keyPos);
    }
    layer.sort();
    return Result.ok(String.format("Moved %d key(s) by %+.1f", sel.size(), d), out, sel.size());
  }

  /** Copies the selected keys (deep copies, in position order). */
  public static Clipboard copy(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions, final StudioRig rig) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> copies = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : resolve(layer, positions)) {
      copies.add(kf.copy());
    }
    return new Clipboard(copies, rig.sourceSha, rig.character);
  }

  /** Pastes the clipboard so that its earliest key lands on {@code atKeyPos}; relative spacing is preserved. Refuses on bounds, collisions or a clipboard from another rig. */
  public static Result paste(final StudioCorrectionLayer layer, final Clipboard clip, final float atKeyPos, final int keyCount, final StudioRig rig) {
    if(clip == null || clip.isEmpty()) {
      return Result.fail("Nothing copied");
    }
    if(!clip.rigSha().equals(rig.sourceSha) || !clip.character().equals(rig.character)) {
      return Result.fail("Paste refused: the copied keys belong to another character or rig");
    }
    return place(layer, clip.keys(), snap(atKeyPos) - clip.keys().get(0).keyPos, keyCount, "Pasted");
  }

  /** Duplicates the selected keys shifted by {@code offset} keys; the originals stay. Refuses on offset 0, bounds, or any collision (including with the originals). */
  public static Result duplicate(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions, final float offset, final int keyCount) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> sel = resolve(layer, positions);
    if(sel.isEmpty()) {
      return Result.fail("No corrective keys selected");
    }
    if(Math.abs(snap(offset)) < EPS) {
      return Result.fail("Duplicate refused: offset 0 would stack keys on their originals");
    }
    return place(layer, sel, snap(offset), keyCount, "Duplicated");
  }

  private static Result place(final StudioCorrectionLayer layer, final List<StudioCorrectionLayer.CorrectiveKeyframe> source, final float shift, final int keyCount, final String verb) {
    final float max = Math.max(0, keyCount - 1);
    final float first = source.get(0).keyPos + shift;
    final float last = source.get(source.size() - 1).keyPos + shift;
    if(first < -EPS || last > max + EPS) {
      return Result.fail(String.format("%s refused: the keys would leave the clip (valid range 0..%.1f, they would span %.1f..%.1f)", verb, max, first, last));
    }
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : source) {
      if(collides(layer, kf.keyPos + shift, List.of())) {
        return Result.fail(String.format("%s refused: a corrective key already exists at %.1f (nothing was changed; delete or move it first)", verb, kf.keyPos + shift));
      }
    }
    final List<Float> out = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : source) {
      final StudioCorrectionLayer.CorrectiveKeyframe c = kf.copy();
      c.keyPos = snap(kf.keyPos + shift);
      layer.keyframes.add(c);
      out.add(c.keyPos);
    }
    layer.sort();
    return Result.ok(String.format("%s %d key(s) at %.1f..%.1f", verb, source.size(), first, last), out, source.size());
  }

  /** Deletes the selected keys. */
  public static Result delete(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> sel = resolve(layer, positions);
    if(sel.isEmpty()) {
      return Result.fail("No corrective keys selected");
    }
    layer.keyframes.removeAll(sel);
    return Result.ok("Deleted " + sel.size() + " corrective key(s)", List.of(), sel.size());
  }

  // ---- range pose adjustment

  /**
   * Relative rotation adjustment: on every selected key, every selected joint that the key already authors gets the rotation {@code deltaDeg} (X, Y, Z degrees about the joint's bone frame) composed in front of
   * its authored rotation, {@code Q' = R(delta) * Q}. For a pure X delta this is exactly {@code x + delta}, as with the X slider. Joints a key does not author are left alone and counted as skipped (no key
   * and no joint activation is created). Root offsets, weapon values, weapon modes, hand-relative captures, flags and key positions are not touched.
   *
   * @param useLimits clamp the result to the anatomical limits (the editor's Anatomical limits switch)
   */
  public static Result adjust(final StudioCorrectionLayer layer, final java.util.Collection<Float> positions, final int[] joints, final float[] deltaDeg, final StudioRig rig, final boolean useLimits) {
    final List<StudioCorrectionLayer.CorrectiveKeyframe> sel = resolve(layer, positions);
    if(sel.isEmpty()) {
      return Result.fail("No corrective keys selected");
    }
    if(joints.length == 0) {
      return Result.fail("No joints selected for the adjustment");
    }
    if(Math.abs(deltaDeg[0]) < EPS && Math.abs(deltaDeg[1]) < EPS && Math.abs(deltaDeg[2]) < EPS) {
      return Result.fail("Adjustment is zero");
    }
    for(final float v : deltaDeg) {
      if(!Float.isFinite(v) || Math.abs(v) > 180f) {
        return Result.fail("Adjustment must be finite and within +-180 degrees");
      }
    }
    final Matrix3f delta = StudioRig.eulerMatrix(deltaDeg[0], deltaDeg[1], deltaDeg[2]);
    int touchedKeys = 0;
    int touchedJoints = 0;
    int skippedKeys = 0;
    int clamped = 0;
    final List<Float> positionsOut = new ArrayList<>();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : sel) {
      positionsOut.add(kf.keyPos);
      boolean any = false;
      for(final int j : joints) {
        if(j < 0 || j >= kf.activeJoints.length || !kf.activeJoints[j]) {
          continue;
        }
        final float[] q = kf.pose.euler[j];
        final Matrix3f r = new Matrix3f(delta).mul(StudioRig.eulerMatrix(q[0], q[1], q[2]));
        float[] e = StudioRig.eulerAngles(r);
        if(useLimits) {
          final float[] c = rig.clamp(j, e);
          if(Math.abs(c[0] - e[0]) > 1e-3f || Math.abs(c[1] - e[1]) > 1e-3f || Math.abs(c[2] - e[2]) > 1e-3f) {
            clamped++;
          }
          e = c;
        }
        kf.pose.euler[j] = e;
        touchedJoints++;
        any = true;
      }
      if(any) {
        touchedKeys++;
      } else {
        skippedKeys++;
      }
    }
    if(touchedJoints == 0) {
      return Result.fail("Nothing adjusted: none of the selected joints is authored on the selected keys (the adjustment never creates keys or activates joints)");
    }
    return new Result(true, String.format("Adjusted %d joint value(s) on %d of %d selected key(s)%s", touchedJoints, touchedKeys, sel.size(), skippedKeys > 0 ? "; " + skippedKeys + " key(s) skipped (joints not authored there)" : "") + (clamped > 0 ? "; " + clamped + " value(s) held at the anatomical limit (turn Anatomical limits off to go further)" : ""), positionsOut, touchedKeys, touchedJoints, skippedKeys);
  }

  // ---- static pose import

  /** Result of {@link #importPose}. */
  public record Import(Result result, StudioPose composite) { }

  /**
   * Builds the pose of a corrective key from a saved static pose, restricted to what the authoring scope covers. Everything the scope does not cover keeps the baseline's value at the playhead, so the
   * key's flags (set afterwards by {@link StudioCorrectionLayer#insertOrUpdate}) activate only the covered channels. The baseline identity is not involved: the key is addressed to the loaded clip
   * as any other corrective key.
   *
   * <p>Compatibility is checked first: format and version, the model hash and the character name must equal the loaded rig's (a pose for another character or model never imports).
   *
   * @param baseline the loaded baseline sampled at the playhead (not modified)
   */
  public static Import importPose(final StudioRig rig, final String poseJson, final StudioPose baseline, final StudioCorrectionLayer.Scope scope, final BodyRegion region, final int selectedJoint, final boolean battle) {
    final StudioPose imported;
    try {
      final com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(poseJson).getAsJsonObject();
      if(o.has("character") && !rig.character.equals(o.get("character").getAsString())) {
        return new Import(Result.fail("Import refused: the pose is for character '" + o.get("character").getAsString() + "', the loaded character is '" + rig.character + "'"), null);
      }
      imported = StudioPose.parse(rig, poseJson);
    } catch(final RuntimeException e) {
      return new Import(Result.fail("Import refused: " + e.getMessage()), null);
    }
    final StudioPose c = baseline.copy();
    switch(scope) {
      case SELECTED_JOINTS -> {
        if(selectedJoint == PoseStudioView.WEAPON) {
          copyWeapon(imported, c, true, true);
        } else if(selectedJoint >= 0 && selectedJoint < rig.jointCount) {
          c.euler[selectedJoint] = imported.euler[selectedJoint].clone();
        } else {
          return new Import(Result.fail("Import refused: scope 'Selected joints only' needs a selected joint (pick one in the skeleton tree)"), null);
        }
      }
      case SELECTED_REGION -> {
        if(region == BodyRegion.WEAPON_POS) {
          copyWeapon(imported, c, true, false);
        } else if(region == BodyRegion.WEAPON_ROT) {
          copyWeapon(imported, c, false, true);
        } else {
          for(int j = 0; j < rig.jointCount; j++) {
            if(region.containsJoint(rig.names[j])) {
              c.euler[j] = imported.euler[j].clone();
            }
          }
          if(region == BodyRegion.HIPS_ROOT) {
            c.rootOffset = imported.rootOffset.clone();
          }
        }
      }
      case FULL_BODY -> {
        for(int j = 0; j < rig.jointCount; j++) {
          c.euler[j] = imported.euler[j].clone();
        }
        c.rootOffset = imported.rootOffset.clone();
      }
      case WEAPON_ONLY -> copyWeapon(imported, c, true, true);
      case BODY_AND_WEAPON -> {
        for(int j = 0; j < rig.jointCount; j++) {
          c.euler[j] = imported.euler[j].clone();
        }
        c.rootOffset = imported.rootOffset.clone();
        copyWeapon(imported, c, true, true);
      }
      case ROOT_TRANSLATION_ONLY -> c.rootOffset = imported.rootOffset.clone();
    }
    // Battle keys never ground (Preserve Battle Root Y); a field key takes the imported pose's grounding only when it brings a root offset
    final boolean takesRoot = scope == StudioCorrectionLayer.Scope.FULL_BODY || scope == StudioCorrectionLayer.Scope.BODY_AND_WEAPON || scope == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY
      || (scope == StudioCorrectionLayer.Scope.SELECTED_REGION && region == BodyRegion.HIPS_ROOT);
    c.ground = battle ? baseline.ground : (takesRoot ? imported.ground : baseline.ground);
    return new Import(Result.ok("Pose parsed", List.of(), 1), c);
  }

  private static void copyWeapon(final StudioPose from, final StudioPose to, final boolean pos, final boolean rot) {
    if(pos) {
      to.weaponPos = from.weaponPos.clone();
    }
    if(rot) {
      to.weaponEuler = from.weaponEuler.clone();
    }
    if(pos || rot) {
      to.weaponVisible = from.weaponVisible;
    }
  }
}
