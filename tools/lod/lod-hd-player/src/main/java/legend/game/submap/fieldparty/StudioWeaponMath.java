package legend.game.submap.fieldparty;

import legend.core.gte.MV;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Pose Studio WORLD weapon convention, shared by field ({@code FieldPartyProp}) and battle ({@link BattleAnimationCorrection}) replay. An authored weapon pose is expressed in Studio scene
 * space (metres, +Y up, +Z forward, Euler degrees in the Studio order) and converted into the model's native frame with the rig scale and the flip diag(1,-1,-1), then carried by the model
 * root matrix, so it follows the character wherever the native scripts move the model root.
 */
final class StudioWeaponMath {
  private static final Matrix3f FLIP = new Matrix3f().scaling(1f, -1f, -1f);

  private StudioWeaponMath() { }

  /**
   * @param root        model root matrix (rotation + {@code transfer}), {@code GsGetLw(model.coord2_14)}
   * @param originModel position of the Studio origin in the model frame
   * @param scale       rig scale (native units per metre)
   * @param posM        authored position in Studio scene space (metres)
   * @param rotStudio   authored rotation in Studio space
   * @param outPos      receives the world position
   * @param outRot      receives the world rotation
   */
  static void studioToWorld(final MV root, final Vector3f originModel, final float scale, final Vector3f posM, final Matrix3f rotStudio, final Vector3f outPos, final Matrix3f outRot) {
    outRot.set(root).mul(new Matrix3f(FLIP).mul(rotStudio).mul(FLIP));
    outPos.set(originModel.x + posM.x * scale, originModel.y - posM.y * scale, originModel.z - posM.z * scale);
    root.transform(outPos).add(root.transfer);
  }
}
