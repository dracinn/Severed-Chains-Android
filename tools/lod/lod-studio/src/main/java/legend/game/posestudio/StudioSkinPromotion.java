package legend.game.posestudio;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Publishes the skin the owner looked at. The previewed comparison is checked again against the inputs on disk and against its verified cache, its recorded repair goes through the ordinary calibration
 * (no solver runs), the resulting weights must be the previewed ones bit for bit, and the calibration transaction then replaces rig, summary and profile record together. A
 * {@link CancellationException} or an {@link IOException} means the previous calibration is still in place; a return means the new one is committed.
 */
final class StudioSkinPromotion {
  private final Path gameFiles;
  private final StudioRepairComparison.Comparison previewed;
  private final String expectedCalibration;
  private final BooleanSupplier cancel;

  private StudioSkinPromotion(final Path gameFiles, final StudioRepairComparison.Comparison previewed, final String expectedCalibration, final BooleanSupplier cancel) {
    this.gameFiles = gameFiles;
    this.previewed = previewed;
    this.expectedCalibration = expectedCalibration;
    this.cancel = cancel;
  }

  /**
   * The identity of the calibrated rig as it is now (the rig folder, not the clips generated beside it): capture it when the character is opened so that a newer calibration is never overwritten.
   */
  static String calibrationIdentity(final Path intakeDir) throws IOException {
    return AssetPublication.revision(StudioCharacterIntake.calibratedRigDir(intakeDir).toRealPath());
  }

  /**
   * @param previewed the comparison the skin was chosen from; may be null only for {@code OFF}, which needs no computation
   * @param expectedCalibration {@link #calibrationIdentity} from when the choice was made
   */
  static StudioCharacterIntake.Calibrated promote(final Path intakeDir, final Path gameFiles, final StudioCharacterCalibration.RepairMode mode, final StudioRepairComparison.Comparison previewed,
                                                  final String expectedCalibration, final BooleanSupplier cancel) throws IOException {
    if(previewed == null && mode != StudioCharacterCalibration.RepairMode.OFF) {
      throw new IOException("Compare the skin weights first. Nothing was changed.");
    }
    final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
    final StudioCharacterProfile.Data old = StudioCharacterProfile.read(in.dir);
    final boolean stray = old != null ? old.strayCleanup : in.strayCleanup;
    return StudioCharacterIntake.publishSkin(in.dir, gameFiles, new StudioCharacterCalibration.Options(stray, mode, in.normalizeWeights),
      new StudioSkinPromotion(gameFiles, previewed, expectedCalibration, cancel));
  }

  /** Called under the calibration lock, before anything is computed for publication. Returns the repair to publish (null for the model's own skin). */
  StudioCharacterCalibration.RepairRecord verify(final Path calibrationRoot, final StudioCharacterCalibration.Options options) throws IOException {
    this.check();
    if(this.expectedCalibration != null && !this.expectedCalibration.equals(calibrationIdentity(calibrationRoot.getParent()))) {
      throw new IOException("The calibration changed since this preview was made. Open the character again. Nothing was changed.");
    }
    if(this.previewed == null) {
      return null;
    }
    final StudioRepairComparison.Inputs now = StudioRepairComparison.inputs(calibrationRoot.getParent(), this.gameFiles);
    if(!now.key().equals(this.previewed.key()) || now.strayCleanup() != options.strayCleanup()) {
      throw new IOException("The model, joint mapping, calibration inputs or original animations changed since the comparison. Compare again. Nothing was changed.");
    }
    if(options.repair() == StudioCharacterCalibration.RepairMode.OFF) {
      return null;
    }
    final StudioRepairComparison.Comparison saved = StudioRepairComparison.load(calibrationRoot.getParent(), now.key(), now.model().vertexCount, now.model().jointCount);
    if(saved == null) {
      throw new IOException("The saved comparison is missing or damaged. Compare again. Nothing was changed.");
    }
    final StudioRepairComparison.SkinSet kept = skin(saved, options.repair());
    final StudioRepairComparison.SkinSet shown = skin(this.previewed, options.repair());
    if(!StudioRepairComparison.same(kept.joints(), kept.weights(), shown.joints(), shown.weights())) {
      throw new IOException("The saved comparison is not the one that was previewed. Compare again. Nothing was changed.");
    }
    if(options.repair() == StudioCharacterCalibration.RepairMode.OPTIMIZER && !saved.candidateUsable()) {
      throw new IOException("Advanced Optimization did not produce a usable result, so there is nothing to apply. Nothing was changed.");
    }
    return options.repair() == StudioCharacterCalibration.RepairMode.OPTIMIZER ? saved.optimizerRepair() : saved.f2cRepair();
  }

  /** The weights about to be published must be the previewed ones. */
  void requirePreviewed(final StudioCharacterCalibration.RepairMode mode, final StudioCharacterCalibration.Result result) throws IOException {
    if(this.previewed == null) {
      return;
    }
    final StudioRepairComparison.SkinSet shown = skin(this.previewed, mode);
    if(!StudioRepairComparison.same(shown.joints(), shown.weights(), result.joints, result.weights)) {
      throw new IOException("The rebuilt skin differs from the one that was previewed, so it was not published. Nothing was changed.");
    }
  }

  /** The last point at which cancelling still leaves everything as it was. */
  void check() {
    if(this.cancel != null && this.cancel.getAsBoolean()) {
      throw new CancellationException("Cancelled before anything was written.");
    }
  }

  private static StudioRepairComparison.SkinSet skin(final StudioRepairComparison.Comparison c, final StudioCharacterCalibration.RepairMode mode) {
    return switch(mode) {
      case OFF -> c.source();
      case ON -> c.f2c();
      case OPTIMIZER -> c.optimizer();
    };
  }
}
