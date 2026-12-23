package legend.game.combat.hd;

import legend.game.types.Model124;

import java.nio.file.Path;

/**
 * Field face of the built-in HD Urobolus (Claude, 2026-12-10): the same verified battle payload and chain driver, driven from the
 * 22-part field model ({@code DRGN21/164/99}) of the Limestone Cave Urobolus scene and drawn through the field TMD path.
 */
public final class UrobolusFieldHdModel {
  /** SHA-256 of the retail field model file {@code SECT/DRGN21.BIN/164/99}. */
  public static final String FIELD_NATIVE_SHA = "223cab1410b892888fb850a3e6c4bfa2b3bd9ef6517dfc9faae21b5241e1b315";
  public static final int FIELD_PARTS = UrobolusBattleHdModel.FIELD_TO_BATTLE.length;

  private final UrobolusBattleHdModel body;

  public UrobolusFieldHdModel(final Path assets) throws Exception {
    this.body = new UrobolusBattleHdModel(assets, true);
  }

  /** Poses and uploads the HD body from the current native part transforms. */
  public void update(final Model124 model) {
    this.body.updateField(model);
  }

  /** Queues the HD body posed by the last {@link #update}. */
  public void queue(final Model124 model) {
    this.body.queueField(model);
  }

  public long frames() {
    return this.body.frames;
  }

  public void delete() {
    this.body.delete();
  }
}
