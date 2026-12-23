package legend.game.posestudio;

import legend.game.combat.hd.BattleCalibrationFingerprint;

/**
 * Phase 9.1 refinement: what the game can actually replay for the loaded character and animation (the facts of the Phase 8.1 replay, not just "a weapon is loaded"). Used only to decide which tools the
 * simpler views offer and to refuse authoring a channel the game would reject. Advanced keeps every existing control.
 *
 * <ul>
 *   <li>Field animations and static poses: everything is supported (grounding included).</li>
 *   <li>Battle, version-3 body with a rigid weapon (or no weapon): joints, weapon and whole-character position are replayed; grounding never is.</li>
 *   <li>Battle, version-3 body holding a bow (two-part prop): joint corrections only.</li>
 *   <li>Battle, version-2 body (Dart's older rig): nothing is replayed yet.</li>
 * </ul>
 */
public record ReplaySupport(boolean joints, boolean weapon, boolean root, boolean grounding, String note) {
  /** Eligibility for correction output is independent of which editing tools the Studio offers. */
  static String correctionProblem(final StudioRig rig, final StudioClip clip, final StudioWeapon weapon) {
    if(rig.imported && !supportsImportedDartAny(rig)) {
      return "Game replay requires a supported normal Dart battle or Dart field calibration. You can still edit and save a Studio project.";
    }
    if(weapon != null && weapon.imported) {
      return StudioProjectIO.IMPORTED_WEAPON_NO_EXPORT;
    }
    if(supportsImportedDart(rig) && weapon != null) {
      return "Imported Dart replays body corrections with the native sword.";
    }
    if(supportsImportedDartField(rig) && weapon != null) {
      return "Imported field Dart packages carry no weapon.";
    }
    if(clip == null) {
      return "Load an animation first.";
    }
    final String identity = correctionIdentityProblem(rig, clip);
    if(identity != null) {
      return identity + " You can still edit and save this animation as a Studio project.";
    }
    return null;
  }

  static String correctionIdentityProblem(final StudioRig rig, final StudioClip clip) {
    // Battle binds record the native part fingerprint used by the game, even when the rig folder has moved.
    final String rigDomain = rig.imported
      ? (rig.isBattleRig ? "battle" : "field")
      : (rig.nativeModelFingerprint.isEmpty() ? "field" : "battle");
    if(!rigDomain.equals(clip.domain)) {
      return "The animation domain does not match the loaded rig.";
    }
    if(!rig.character.equals(clip.character) || !rig.sourceSha.equals(clip.sourceSha)) {
      return "The animation does not identify the loaded character and source model.";
    }
    final String nativeProblem = nativeModelProblem(clip.nativeModelSha, familyFormAccepted(rig, clip.nativeModelSha) ? clip.nativeModelSha : rig.nativeModelSha);
    if(nativeProblem != null) {
      return nativeProblem;
    }
    if(rig.imported && supportsImportedDartAny(rig)
      && (!rig.rigFingerprint.equals(clip.importedRigFingerprint()) || !BattleCalibrationFingerprint.valid(clip.clipSha))) {
      return "Open a native animation generated for this imported rig revision.";
    }
    if((clip.isBattle() || supportsImportedDartField(rig)) && !BattleCalibrationFingerprint.valid(clip.keyframeFingerprint)) {
      return "The animation has no valid decoded keyframe fingerprint. Open a current export of the original animation for game replay.";
    }
    if(clip.totalFrames <= 0) {
      return "The animation has an invalid frame count.";
    }
    if(!clip.isBattle()) {
      if(supportsImportedDartField(rig)) {
        final String recorded = clip.calibrationFingerprint();
        if(recorded == null || !BattleCalibrationFingerprint.valid(recorded) || !recorded.equals(rig.calibrationFingerprint)) {
          return "This animation was authored for a different calibrated body or lacks a calibration fingerprint.";
        }
        return clip.slot < 0 ? "The imported field animation has no slot number." : null;
      }
      if(clip.fieldActorSlot() >= 0 && (clip.cut < 0 || clip.scene < 0 || clip.slot < 0 || !BattleCalibrationFingerprint.valid(clip.clipSha))) {
        return "An actor-scoped field correction needs a cut, scene, animation slot and native animation hash.";
      }
      return null;
    }
    if(rig.bindVersion == 2) {
      if(!"dart".equalsIgnoreCase(rig.character)) {
        return "The game replays version-2 battle corrections for accepted Dart V2 only.";
      }
      if(!BattleCalibrationFingerprint.valid(rig.calibrationFingerprint)) {
        return "The loaded Dart V2 rig has no valid calibration fingerprint.";
      }
      final String recorded = clip.calibrationFingerprint();
      if(recorded != null) {
        if(!BattleCalibrationFingerprint.valid(recorded)) {
          return "This animation's calibration fingerprint is malformed.";
        }
        if(!recorded.equals(rig.calibrationFingerprint)) {
          return "This animation was authored for a different Dart V2 calibration.";
        }
      }
      return null;
    }
    if(rig.bindVersion != 3) {
      return "The game replays battle corrections on version-3 rigs and accepted Dart V2 only.";
    }
    final String recorded = clip.calibrationFingerprint();
    if(recorded == null) {
      return BattleCalibrationFingerprint.allowsLegacy(rig.character, rig.calibrationFingerprint, rig.imported) ? null
        : "This animation has no recorded calibration fingerprint. Open a fresh export for this body and re-author the correction there.";
    }
    if(!BattleCalibrationFingerprint.valid(recorded)) {
      return "This animation's calibration fingerprint is malformed.";
    }
    return recorded.equals(rig.calibrationFingerprint) ? null : "This animation was authored for a different calibrated body.";
  }

  static boolean supportsImportedDart(final StudioRig rig) {
    if(!rig.imported || !rig.isBattleRig || !"dart".equals(rig.importedNativeCharacter) || rig.bindVersion != 3 || rig.jointCount < 40
      || !BattleCalibrationFingerprint.valid(rig.rigFingerprint) || !BattleCalibrationFingerprint.valid(rig.calibrationFingerprint)) {
      return false;
    }
    final var dart = StudioNativeProfiles.byId("dart");
    return dart.nativeSha256().equals(rig.nativeModelSha) && dart.nativeFingerprint().equals(rig.nativeModelFingerprint);
  }

  static boolean supportsImportedDartField(final StudioRig rig) {
    if(!rig.imported || rig.isBattleRig || !"dart-native".equals(rig.importedNativeCharacter) || rig.bindVersion != 3 || rig.jointCount < 40
      || !BattleCalibrationFingerprint.valid(rig.rigFingerprint) || !BattleCalibrationFingerprint.valid(rig.calibrationFingerprint)) {
      return false;
    }
    final var dartField = StudioNativeProfiles.byId("dart-native");
    return dartField != null && dartField.nativeSha256().equals(rig.nativeModelSha) && dartField.nativeFingerprint().equals(rig.nativeModelFingerprint);
  }

  /** True when {@code nativeSha} is a native model of the field family that the calibration of this field rig serves. */
  static boolean familyFormAccepted(final StudioRig rig, final String nativeSha) {
    return supportsImportedDartField(rig) && legend.game.combat.hd.FieldFamilyCatalog.dart().formByModel(nativeSha) != null;
  }

  static boolean supportsImportedDartAny(final StudioRig rig) {
    return supportsImportedDart(rig) || supportsImportedDartField(rig);
  }

  static String liveImportedProblem(final StudioRig rig, final StudioClip clip, final LiveSnapshot.Instance target) {
    final var identity = target.importedTarget();
    if(target.charId() != 0 || !"dart".equalsIgnoreCase(target.character()) || target.rigVersion() != 3 || target.targetGeneration() <= 0 || identity.packageId().isBlank()
      || identity.correctionVersion() != StudioProjectIO.VERSION) {
      return "The game must be drawing a verified imported Dart battle package with a compatible correction schema.";
    }
    if(!rig.sourceSha.equals(identity.sourceSha()) || !rig.calibrationFingerprint.equals(identity.calibration())) {
      return "The game is drawing a different imported source or rig calibration.";
    }
    if(!rig.nativeModelFingerprint.equals(target.nativeFingerprint()) || !rig.nativeModelSha.equals(identity.nativeModelSha())) {
      return "The game is drawing a different native Dart model.";
    }
    if(clip != null && (!clip.keyframeFingerprint.equals(target.clipFingerprint()) || clip.keyframeCount() != target.keyCount() || clip.totalFrames != target.totalFrames())) {
      return "The game must be playing this native animation before previewing its correction.";
    }
    return null;
  }

  static String nativeModelProblem(final String clipSha, final String rigSha) {
    if(!BattleCalibrationFingerprint.valid(clipSha)) {
      return "The animation has no valid native model hash.";
    }
    if(!BattleCalibrationFingerprint.valid(rigSha)) {
      return "The loaded rig has no valid native model hash.";
    }
    return clipSha.equals(rigSha) ? null : "The animation was exported for a different native model than the loaded rig.";
  }

  public static ReplaySupport of(final StudioRig rig, final StudioClip clip, final StudioWeapon weapon) {
    if(rig.imported) {
      if(supportsImportedDart(rig)) {
        return new ReplaySupport(true, false, true, false, "Imported Dart · joint and root corrections. Live Game requires the matching imported body and native animation.");
      }
      if(supportsImportedDartField(rig)) {
        return new ReplaySupport(true, false, true, true, "Imported Dart (Field) · joint, root and grounding corrections for Dart field packages.");
      }
      return new ReplaySupport(false, false, false, false, "Game replay is unavailable for this calibration. Studio project editing is available.");
    }
    final boolean battle = clip != null ? clip.isBattle() : false;
    if(!battle) {
      return new ReplaySupport(true, true, true, true, "");
    }
    if(rig.bindVersion == 2) {
      if("dart".equalsIgnoreCase(rig.character)) {
        return new ReplaySupport(true, weapon != null && weapon.replaysAsRigidProp(), true, false, "");
      }
      return new ReplaySupport(false, false, false, false, "The game cannot replay corrections for this character's battle animations yet (its older body is not supported). You can still edit and preview.");
    }
    if(weapon != null && !weapon.replaysAsRigidProp()) {
      return new ReplaySupport(true, false, false, false, "This character holds a bow: the game replays joint corrections only, not the bow's position or whole-character moves.");
    }
    return new ReplaySupport(true, weapon != null, true, false, "");
  }

  public boolean isFull() {
    return this.joints && this.root && this.note.isEmpty();
  }

  /** Why a key made with this scope (and a selected weapon) would include something the game does not replay, or null when it is fine. */
  public String scopeProblem(final StudioCorrectionLayer.Scope scope, final BodyRegion region, final boolean weaponSelected) {
    if(!this.joints) {
      return "the game does not replay corrections for this character's battle animations yet";
    }
    final boolean needsWeapon = switch(scope) {
      case WEAPON_ONLY, BODY_AND_WEAPON -> true;
      case SELECTED_JOINTS -> weaponSelected;
      case SELECTED_REGION -> region == BodyRegion.WEAPON_POS || region == BodyRegion.WEAPON_ROT;
      default -> false;
    };
    final boolean needsRoot = switch(scope) {
      case ROOT_TRANSLATION_ONLY, FULL_BODY, BODY_AND_WEAPON -> true;
      case SELECTED_REGION -> region == BodyRegion.HIPS_ROOT;
      default -> false;
    };
    if(needsWeapon && !this.weapon) {
      return "the game does not replay weapon corrections for this character";
    }
    if(needsRoot && !this.root) {
      return "the game does not replay whole-character position corrections for this character";
    }
    return null;
  }
}
