package legend.game.combat.hd;

import legend.game.submap.fieldparty.FieldPartyRigSkin;
import org.joml.Vector3f;

/**
 * Where an imported rig's fist is. The built-in weapons store a palm point measured on their own body; this is the same measurement
 * (tools/fieldintake/prepare_*_battle_prop.py: mean rest position of the vertices weighted above 0.9 to that side's hand joints)
 * taken on the imported body, so the same weapon passes through the imported hand.
 */
final class HandFit {
  private static final float THRESHOLD = 0.9f;

  private HandFit() { }

  /** The fist centre in rest coordinates for "Right" or "Left", or null when the rig has no vertices that belong to that hand. */
  static Vector3f palm(final FieldPartyRigSkin skin, final String side) {
    final boolean[] hand = new boolean[skin.joints()];
    for(int joint = 0; joint < hand.length; joint++) {
      hand[joint] = skin.jointName(joint).startsWith(side + "Hand");
    }
    final Vector3f sum = new Vector3f();
    int count = 0;
    for(int vertex = 0; vertex < skin.vertexCount(); vertex++) {
      float weight = 0f;
      for(int k = 0; k < 4; k++) {
        if(hand[skin.influenceOf(vertex, k)]) {
          weight += skin.weightOf(vertex, k);
        }
      }
      if(weight > THRESHOLD) {
        sum.add(skin.sourceVertex(vertex));
        count++;
      }
    }
    return count == 0 ? null : sum.div(count);
  }

  /** The palm crease in rest coordinates for "Right" or "Left", falling back to {@link #palm} when finger joints are absent. */
  static Vector3f palmCrease(final FieldPartyRigSkin skin, final String side) {
    final int hand = skin.jointIndex(side + "Hand");
    final int middle1 = skin.jointIndex(side + "HandMiddle1");
    if(hand >= 0 && middle1 >= 0) {
      final Vector3f h = skin.pivotOf(hand);
      final Vector3f m = skin.pivotOf(middle1);
      if(h.distanceSquared(m) > 1e-8f) {
        return h.lerp(m, 0.65f);
      }
    }
    return palm(skin, side);
  }

  /** True when the rig names every joint the held-weapon hand pose uses. */
  static boolean hasJoints(final FieldPartyRigSkin skin, final String... names) {
    for(final String name : names) {
      if(skin.jointIndex(name) < 0) {
        return false;
      }
    }
    return true;
  }
}
