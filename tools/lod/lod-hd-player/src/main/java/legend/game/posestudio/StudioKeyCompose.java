package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import org.joml.Matrix3f;
import org.joml.Quaternionf;

import java.util.BitSet;

/**
 * Assembles what a corrective key stores. The preview may show a correction partly blended, so a key is never copied from
 * the screen: it takes the stored full-strength values and only the channels the user actually edited. Nothing here
 * changes how corrections are interpolated or blended, and nothing divides by a blend weight.
 */
final class StudioKeyCompose {
  /** Channels besides the joints; joint {@code j} is channel {@code JOINTS + j}. */
  static final int ROOT = 0, GROUND = 1, WEAPON_POS = 2, WEAPON_ROT = 3, WEAPON_VISIBLE = 4, JOINTS = 5;
  private static final String[] NAMES = {"root", "ground", "weapon_pos", "weapon_rot", "weapon_visible"};

  private StudioKeyCompose() { }

  /** The channels on which two poses differ, with the tolerances the editor uses to tell an edit from a redraw. */
  static BitSet differing(final StudioPose a, final StudioPose b) {
    return differing(a, b, 1e-5f, 1e-3f);
  }

  /** The same, allowing for the rounding a project file applies (0.01 degrees, 0.1 mm) to both a draft and its keys. */
  private static BitSet differingSaved(final StudioPose a, final StudioPose b) {
    return differing(a, b, 2e-4f, 0.02f);
  }

  private static BitSet differing(final StudioPose a, final StudioPose b, final float metres, final float degrees) {
    final BitSet out = new BitSet(JOINTS + a.euler.length);
    out.set(ROOT, !close(a.rootOffset, b.rootOffset, metres));
    out.set(GROUND, a.ground != b.ground);
    out.set(WEAPON_POS, !close(a.weaponPos, b.weaponPos, metres));
    out.set(WEAPON_ROT, !close(a.weaponEuler, b.weaponEuler, degrees));
    out.set(WEAPON_VISIBLE, a.weaponVisible != b.weaponVisible);
    for(int j = 0; j < a.euler.length; j++) {
      out.set(JOINTS + j, !close(a.euler[j], b.euler[j], degrees));
    }
    return out;
  }

  /**
   * Reads a draft saved without an edited list, which holds a whole pose that may have been captured while a correction
   * was partly blended. Wherever the correction drives a channel, the draft must still show its full-strength value;
   * otherwise the difference could be a blend or an edit, and null is returned: nothing is guessed. When it does, the
   * result is the channels the correction does not drive on which the draft differs from the animation.
   *
   * @param plain the animation as drawn with no correction applied
   * @param full the correction at full strength, as the Full Strength preview draws it
   * @param fullBlended the same, as the Blended preview draws it
   * @param around the keys either side of the draft, or null when there are none
   */
  static BitSet legacyEdits(final StudioPose draft, final StudioPose nativePose, final StudioPose plain, final StudioPose full,
                            final StudioPose fullBlended, final StudioCorrectionLayer.CorrectiveKeyframe[] around) {
    final BitSet driven = differing(plain, full);
    driven.or(differing(plain, fullBlended));
    if(around != null) {
      for(final var key : around) {
        for(int j = 0; j < key.activeJoints.length; j++) {
          if(key.activeJoints[j]) {
            driven.set(JOINTS + j);
          }
        }
        if(key.hasRootOffset) {
          driven.set(ROOT);
        }
        final boolean handRelative = key.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE;
        if(key.hasWeaponPos || handRelative) {
          driven.set(WEAPON_POS);
        }
        if(key.hasWeaponRot || handRelative) {
          driven.set(WEAPON_ROT);
        }
      }
    }
    final BitSet matchesNeither = differingSaved(draft, full);
    matchesNeither.and(differingSaved(draft, fullBlended));
    if(matchesNeither.intersects(driven)) {
      return null;
    }
    final BitSet edits = differingSaved(draft, nativePose);
    edits.and(differingSaved(draft, plain));
    edits.andNot(driven);
    return edits;
  }

  private static boolean close(final float[] a, final float[] b, final float tolerance) {
    return Math.abs(a[0] - b[0]) <= tolerance && Math.abs(a[1] - b[1]) <= tolerance && Math.abs(a[2] - b[2]) <= tolerance;
  }

  static void copy(final BitSet channels, final StudioPose from, final StudioPose to) {
    if(channels.get(ROOT)) {
      to.rootOffset = from.rootOffset.clone();
    }
    if(channels.get(GROUND)) {
      to.ground = from.ground;
    }
    if(channels.get(WEAPON_POS)) {
      to.weaponPos = from.weaponPos.clone();
    }
    if(channels.get(WEAPON_ROT)) {
      to.weaponEuler = from.weaponEuler.clone();
    }
    if(channels.get(WEAPON_VISIBLE)) {
      to.weaponVisible = from.weaponVisible;
    }
    for(int j = 0; j < to.euler.length; j++) {
      if(channels.get(JOINTS + j)) {
        to.euler[j] = from.euler[j].clone();
      }
    }
  }

  /** Keep the values the gesture changed and reveal the existing correction on untouched axes. */
  static void overlayGesture(final BitSet channels, final StudioPose before, final StudioPose edited, final StudioPose corrected) {
    for(int channel = channels.nextSetBit(0); channel >= 0; channel = channels.nextSetBit(channel + 1)) {
      switch(channel) {
        case GROUND -> corrected.ground = edited.ground;
        case ROOT -> overlayComponents(before.rootOffset, edited.rootOffset, corrected.rootOffset, 1e-5f);
        case WEAPON_POS -> overlayComponents(before.weaponPos, edited.weaponPos, corrected.weaponPos, 1e-5f);
        case WEAPON_ROT -> overlayComponents(before.weaponEuler, edited.weaponEuler, corrected.weaponEuler, 1e-3f);
        case WEAPON_VISIBLE -> corrected.weaponVisible = edited.weaponVisible;
        default -> {
          final int joint = channel - JOINTS;
          overlayComponents(before.euler[joint], edited.euler[joint], corrected.euler[joint], 1e-3f);
        }
      }
    }
  }

  static void overlayComponents(final float[] before, final float[] edited, final float[] corrected, final float tolerance) {
    for(int axis = 0; axis < 3; axis++) {
      if(Math.abs(edited[axis] - before[axis]) > tolerance) {
        corrected[axis] = edited[axis];
      }
    }
  }

  static JsonArray names(final StudioRig rig, final BitSet channels) {
    final JsonArray out = new JsonArray();
    for(int c = channels.nextSetBit(0); c >= 0; c = channels.nextSetBit(c + 1)) {
      out.add(c < JOINTS ? NAMES[c] : rig.names[c - JOINTS]);
    }
    return out;
  }

  static BitSet parse(final StudioRig rig, final JsonArray names) {
    final BitSet out = new BitSet(JOINTS + rig.jointCount);
    for(final JsonElement element : names) {
      final String name = element.getAsString();
      final int special = java.util.Arrays.asList(NAMES).indexOf(name);
      final int joint = rig.indexOf(name);
      if(special >= 0) {
        out.set(special);
      } else if(joint >= 0) {
        out.set(JOINTS + joint);
      }
    }
    return out;
  }

  /** A field root is stored as the displacement the game adds to the native hips; every other value is stored as shown. */
  static StudioPose toStored(final StudioPose scene, final StudioPose nativePose, final boolean fieldRoot) {
    final StudioPose out = scene.copy();
    if(fieldRoot) {
      for(int k = 0; k < 3; k++) {
        out.rootOffset[k] = scene.rootOffset[k] - nativePose.rootOffset[k];
      }
    }
    return out;
  }

  /**
   * The pose to store: {@code full} (the correction at full strength, already in stored form) with the edited channels
   * from {@code edit} (also in stored form). Where {@code existing} already authors a channel that was not edited, its
   * stored numbers are kept bit for bit.
   */
  static StudioPose compose(final StudioCorrectionLayer.CorrectiveKeyframe existing, final StudioPose full, final StudioPose edit, final BitSet edited) {
    final StudioPose out = full.copy();
    if(existing != null) {
      final BitSet authored = new BitSet(JOINTS + out.euler.length);
      authored.set(ROOT, existing.hasRootOffset);
      authored.set(GROUND);
      authored.set(WEAPON_POS, existing.hasWeaponPos);
      authored.set(WEAPON_ROT, existing.hasWeaponRot);
      authored.set(WEAPON_VISIBLE);
      for(int j = 0; j < existing.activeJoints.length; j++) {
        authored.set(JOINTS + j, existing.activeJoints[j]);
      }
      copy(authored, existing.pose, out);
    }
    copy(edited, edit, out);
    return out;
  }

  /** The keys the correction interpolates between at {@code keyPos} (the same key twice outside their range), or null. */
  static StudioCorrectionLayer.CorrectiveKeyframe[] around(final StudioCorrectionLayer layer, final float keyPos) {
    if(layer.keyframes.isEmpty()) {
      return null;
    }
    StudioCorrectionLayer.CorrectiveKeyframe before = null, after = null;
    for(final var k : layer.keyframes) {
      if(k.keyPos <= keyPos && (before == null || k.keyPos > before.keyPos)) {
        before = k;
      }
      if(k.keyPos >= keyPos && (after == null || k.keyPos < after.keyPos)) {
        after = k;
      }
    }
    return new StudioCorrectionLayer.CorrectiveKeyframe[] {before == null ? after : before, after == null ? before : after};
  }

  /** Keeps a hand-relative weapon on a new key where its neighbours had it. */
  static void interpolateHandRelative(final StudioCorrectionLayer.CorrectiveKeyframe key, final StudioCorrectionLayer.CorrectiveKeyframe a,
                                      final StudioCorrectionLayer.CorrectiveKeyframe b) {
    final float span = b.keyPos - a.keyPos;
    final float t = span > 1e-4f ? (key.keyPos - a.keyPos) / span : 0f;
    for(int k = 0; k < 3; k++) {
      key.handRelPos[k] = a.handRelPos[k] + (b.handRelPos[k] - a.handRelPos[k]) * t;
    }
    final Matrix3f ma = StudioRig.eulerMatrix(a.handRelEuler[0], a.handRelEuler[1], a.handRelEuler[2]);
    final Matrix3f mb = StudioRig.eulerMatrix(b.handRelEuler[0], b.handRelEuler[1], b.handRelEuler[2]);
    final Quaternionf q = new Quaternionf().setFromNormalized(ma).slerp(new Quaternionf().setFromNormalized(mb), t);
    key.handRelEuler = StudioRig.eulerAngles(new Matrix3f().set(q));
  }
}
