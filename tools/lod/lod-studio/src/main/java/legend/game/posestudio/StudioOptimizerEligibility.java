package legend.game.posestudio;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Whether a character can use the skin-weight comparison, decided from what it has and not from who it is: the inputs the calculation needs, a rig that agrees with its calibration, and a skeleton the
 * tear meter can pose. {@link #problem} is the quick check made when the panel is built; {@link #requireStructure} runs again on the inputs of every calculation.
 */
final class StudioOptimizerEligibility {
  private StudioOptimizerEligibility() { }

  /** Why the comparison is unavailable for this open character, or null when it is available. */
  static String problem(final StudioRig rig, final Path gameFiles, final Path intakeDir) {
    if(intakeDir == null) {
      return "This rig is not inside an imported-character folder.";
    }
    if(gameFiles == null) {
      return "The game's extracted files are needed to measure the original animations (-Dposestudio.gameFiles).";
    }
    if(rig.calibrationFingerprint.isBlank()) {
      return "This rig has no calibration identity. Calibrate the character again.";
    }
    final StudioCharacterProfile.Check check = StudioCharacterProfile.check(intakeDir, gameFiles);
    if(check.status() != StudioCharacterProfile.Status.CURRENT || check.recorded() == null) {
      return "The saved profile is not current: " + check.plain();
    }
    try {
      final StudioNativeProfiles.Profile profile = StudioNativeProfiles.byId(StudioCharacterIntake.open(intakeDir).profileId);
      if(profile == null) {
        return "The original character of this profile is not a supported calibration target.";
      }
      final StudioNativeReference ref = StudioNativeReference.load(profile, gameFiles);
      if(ref.calibrationClips.isEmpty()) {
        return "No original animation of this character could be read.";
      }
    } catch(final IOException | RuntimeException e) {
      return e.getMessage();
    }
    return null;
  }

  static void requireStructure(final StudioCharacterGlb.Model m, final StudioCharacterMapper.Mapping map, final StudioNativeProfiles.Profile profile, final StudioCharacterCalibration.Result off,
                               final List<StudioCharacterCalibration.MeasuredClip> clips) throws IOException {
    if(off.joints.length != m.vertexCount * 4 || off.weights.length != m.vertexCount * 4 || off.bases.length != m.jointCount || map.role.length != m.jointCount) {
      throw new IOException("The calibration does not agree with the model's vertices and joints, so the skin weights cannot be compared.");
    }
    for(int j = 0; j < m.jointCount; j++) {
      final int part = profile.partOfRole(map.role[j]);
      if(part < 0 || part >= profile.nativeParts()) {
        throw new IOException("Joint " + map.normalized[j] + " does not drive a part of the original model, so the skin weights cannot be compared.");
      }
    }
    if(clips.stream().noneMatch(c -> c.clip() != null && c.clip().keyCount() > 0)) {
      throw new IOException("No original animation pose could be read, so there is nothing to measure.");
    }
  }
}
