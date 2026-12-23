package legend.game.combat.hd;

import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.game.combat.bent.BattleEntity27c;
import legend.game.types.Model124;
import org.joml.Vector3f;

import java.nio.file.Path;
import java.util.Map;

import static legend.game.Graphics.GsGetLw;

/** Normal Doel's source rig and two retail sword meshes. */
final class DoelBattleHdModel implements HdBattleBody {
  private static final String SOURCE_SHA = "b05ecb807bb185fffcfc47f9de3d029f7ec901d3abce2172f521342370c81c06";
  private static final int RIGHT_SWORD = 15;
  private static final int LEFT_SWORD = 16;
  // Hilt points in the native weapon part frames, measured against the normal-form idle grip.
  private static final Vector3f RIGHT_GRIP = new Vector3f(0, -80, -34);
  private static final Vector3f LEFT_GRIP = new Vector3f(0, -45, 0);

  private final RigBattleHdModel body;
  private final MV sword = new MV();
  private final Vector3f rightOffset = new Vector3f();
  private final Vector3f leftOffset = new Vector3f();
  private final Map<Integer, Vector3f> offsets = Map.of(RIGHT_SWORD, this.rightOffset, LEFT_SWORD, this.leftOffset);

  DoelBattleHdModel(final Path assets) throws Exception {
    this.body = new RigBattleHdModel(assets, null, "Emperor Doel", SOURCE_SHA, 22, -1, -1, 9, 8, true);
  }

  @Override
  public boolean matches(final Model124 model) throws Exception {
    return this.body.matches(model);
  }

  @Override
  public long propMask() {
    return 1L << RIGHT_SWORD | 1L << LEFT_SWORD;
  }

  @Override
  public boolean hasProp() {
    return false;
  }

  @Override
  public void prepareNativeParts(final BattleEntity27c owner) {
    this.body.prepareNativePropPose(owner.model_148);
    this.alignSword(owner.model_148, RIGHT_SWORD, RIGHT_GRIP, 0, this.rightOffset);
    this.alignSword(owner.model_148, LEFT_SWORD, LEFT_GRIP, 1, this.leftOffset);
    owner.setNativePartRenderOffsets(this.offsets);
  }

  private void alignSword(final Model124 model, final int part, final Vector3f grip, final int side, final Vector3f offset) {
    GsGetLw(model.modelParts_00[part].coord2_04, this.sword);
    this.sword.transform(grip, offset).add(this.sword.transfer);
    this.body.nativePropPalm(side).sub(offset, offset);
    if(!offset.isFinite()) {
      throw new IllegalArgumentException("Invalid Doel sword offset");
    }
  }

  @Override
  public void clearNativeParts(final BattleEntity27c owner) {
    owner.setNativePartRenderOffsets(null);
  }

  @Override
  public void queue(final Model124 model, final boolean useScissor, final Rect4i scissor, final boolean propVisible) {
    this.body.queue(model, useScissor, scissor, false);
  }

  @Override
  public void delete() {
    this.body.delete();
  }
}
