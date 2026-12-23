package legend.game.posestudio;

import com.google.gson.JsonObject;
import legend.game.combat.hd.BattleCalibrationFingerprint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Resolves document dependencies from the Studio library and configured import locations. */
final class StudioDocumentAssets {
  record Context(StudioRig rig, StudioWeapon weapon) { }
  record Timeline(Path file, StudioClip clip) { }

  private final Path library;
  private final StudioRig currentRig;
  private final StudioWeapon currentWeapon;
  private final boolean quiet;

  StudioDocumentAssets(final StudioRig currentRig, final StudioWeapon currentWeapon, final boolean quiet) {
    this.library = BattleAssetCatalog.findWorkspaceRoot(currentRig.rigDir);
    this.currentRig = currentRig;
    this.currentWeapon = currentWeapon;
    this.quiet = quiet;
  }

  Context context(final JsonObject doc, final JsonObject clip) throws IOException {
    final String character = string(doc, "character");
    final String source = string(doc, "source_sha256");
    final String domain = string(doc, "domain").isEmpty() ? string(clip, "domain") : string(doc, "domain");
    if(character.isBlank() || source.isBlank() || !("battle".equals(domain) || "field".equals(domain))) {
      throw new IOException("The document is missing its character, source model or animation domain.");
    }
    final JsonObject recovery = object(doc, "recovery");
    final String calibration = first(string(doc, BattleCalibrationFingerprint.KEY), string(clip, BattleCalibrationFingerprint.KEY));
    final String nativeModel = first(string(doc, "native_model_sha256"), string(clip, "native_model_sha256"));
    final String rigFingerprint = first(string(doc, "rig_fingerprint"), string(clip, "rig_fingerprint"), string(recovery, "rig_fingerprint"));
    final String savedRigName = filename(first(string(doc, "rig_dir"), string(recovery, "rig")));
    final int bindVersion = number(doc, "rig_version");

    StudioRig rig = null;
    if(matchesRig(this.currentRig, character, source, domain, nativeModel, calibration, rigFingerprint, bindVersion)
      && (savedRigName.isEmpty() || savedRigName.equalsIgnoreCase(this.currentRig.rigDir.getFileName().toString())
        || !calibration.isEmpty() || !rigFingerprint.isEmpty())) {
      rig = this.currentRig;
    }
    if(rig == null) {
      final Set<Path> candidates = new LinkedHashSet<>();
      for(final Path derivative : this.derivatives(character, domain)) {
        candidates.addAll(folders(derivative));
      }
      final Set<Path> imported = new LinkedHashSet<>();
      for(final Path root : this.outputRoots("imported-characters", "posestudio.importCharacterRoot", "posestudio.explorer.importedRoots")) {
        for(final Path intake : folders(root)) {
          // The rig lives in calibrated/<battle|field>/rig; very old intakes kept it directly in calibrated/.
          final Path rigDir = StudioCharacterIntake.calibratedRigDir(intake);
          imported.add(Files.isRegularFile(rigDir.resolve("bind.json")) ? rigDir : intake.resolve("calibrated"));
        }
      }
      candidates.addAll(imported);
      final List<StudioRig> matches = new ArrayList<>();
      for(final Path candidate : candidates) {
        try {
          final JsonObject bind = readObject(candidate.resolve("bind.json"));
          if(!source.equals(string(bind, "source_sha256"))) {
            continue;
          }
          final StudioRig asset = new StudioRig(candidate, character);
          if(matchesRig(asset, character, source, domain, nativeModel, calibration, rigFingerprint, bindVersion)) {
            matches.add(asset);
          }
        } catch(final IOException | RuntimeException ignored) {
          // An unreadable or incomplete derivative cannot satisfy the identity.
        }
      }
      // A document made before a recalibration opens against the kept copy of its own calibration (never migrated to the new one).
      if(matches.isEmpty() && !(calibration.isEmpty() && rigFingerprint.isEmpty())) {
        for(final Path root : this.outputRoots("imported-characters", "posestudio.importCharacterRoot", "posestudio.explorer.importedRoots")) {
          for(final Path intake : folders(root)) {
            for(final Path kept : folders(intake.resolve(StudioCharacterIntake.HISTORY_DIR))) {
              try {
                final StudioRig asset = new StudioRig(kept.resolve(domain).resolve("rig"), character);
                if(matches.isEmpty() && matchesRig(asset, character, source, domain, nativeModel, calibration, rigFingerprint, bindVersion)) {
                  matches.add(asset);
                }
              } catch(final IOException | RuntimeException ignored) {
                // Not a rig for this document.
              }
            }
          }
        }
      }
      if(matches.size() > 1 && calibration.isEmpty() && rigFingerprint.isEmpty() && !savedRigName.isEmpty()) {
        matches.removeIf(asset -> !savedRigName.equalsIgnoreCase(asset.rigDir.getFileName().toString()));
      }
      if(matches.size() != 1) {
        throw new IOException((matches.isEmpty() ? "No compatible" : "More than one compatible") + " " + domain + " rig for " + character
          + " in the Studio library. Required source " + source + (calibration.isEmpty() ? "" : ", calibration " + calibration) + ".");
      }
      rig = matches.get(0);
    }

    final String weaponName = string(doc, "weapon_name");
    final String weaponSha = first(string(doc, "weapon_sha256"), string(recovery, "weapon_sha256"));
    final String hand = string(doc, "hand_joint");
    final boolean importedWeapon = "true".equals(string(doc, "weapon_imported"));
    if(weaponName.isEmpty() && weaponSha.isEmpty()) {
      return new Context(rig, null);
    }
    if(rig == this.currentRig && this.currentWeapon != null
      && weaponMatches(this.currentWeapon.name, this.currentWeapon.manifestSha256, this.currentWeapon.handJoint,
        this.currentWeapon.imported, weaponName, weaponSha, hand, importedWeapon)) {
      return new Context(rig, this.currentWeapon);
    }
    final Set<Path> candidates = new LinkedHashSet<>();
    if(importedWeapon) {
      for(final Path root : this.outputRoots("imported-weapons", "posestudio.importRoot")) {
        candidates.addAll(folders(root));
      }
    } else {
      for(final Path derivative : this.derivatives(character, domain)) {
        candidates.addAll(folders(derivative));
      }
    }
    final List<Path> weapons = new ArrayList<>();
    for(final Path candidate : candidates) {
      try {
        final JsonObject attach = readObject(candidate.resolve("attach.json"));
        if(attach.isEmpty() || !Files.isRegularFile(candidate.resolve("mesh.trls"))) {
          continue;
        }
        final Path manifest = candidate.resolve("manifest.json");
        final String sha = Files.isRegularFile(manifest) ? ProductionBaseline.sha256(Files.readAllBytes(manifest)) : "";
        if(weaponMatches(first(string(attach, "prop"), candidate.getFileName().toString()), sha,
          first(string(attach, "hand_joint"), "RightHand"), "true".equals(string(attach, "imported")), weaponName, weaponSha, hand, importedWeapon)) {
          weapons.add(candidate);
        }
      } catch(final IOException | RuntimeException ignored) {
        // An unreadable or incomplete derivative cannot satisfy the identity.
      }
    }
    if(weapons.size() != 1) {
      throw new IOException((weapons.isEmpty() ? "Missing compatible weapon " : "More than one compatible weapon ")
        + weaponName + " for " + character + (weaponSha.isEmpty() ? "." : " (manifest " + weaponSha + ")."));
    }
    return new Context(rig, new StudioWeapon(weapons.get(0), rig.rigDir, this.quiet));
  }

  private static boolean matchesRig(final StudioRig rig, final String character, final String source, final String domain, final String nativeModel,
                                    final String calibration, final String fingerprint, final int bindVersion) {
    return rig.character.equalsIgnoreCase(character) && rig.sourceSha.equals(source)
      && (rig.imported ? rig.importedId.equals(character) : rig.isBattleRig == "battle".equals(domain))
      && (nativeModel.isEmpty() || rig.nativeModelSha.isEmpty() || nativeModel.equals(rig.nativeModelSha))
      && (calibration.isEmpty() || calibration.equals(rig.calibrationFingerprint))
      && (fingerprint.isEmpty() || fingerprint.equals(rig.rigFingerprint))
      && (bindVersion < 0 || rig.bindVersion == bindVersion);
  }

  private static boolean weaponMatches(final String name, final String sha, final String hand, final boolean imported,
                                       final String wantedName, final String wantedSha, final String wantedHand, final boolean wantedImported) {
    return imported == wantedImported && (wantedName.isEmpty() || name.equals(wantedName)) && (wantedSha.isEmpty() || sha.equals(wantedSha))
      && (wantedHand.isEmpty() || hand.equals(wantedHand));
  }

  Timeline correctionTimeline(final Context ctx, final JsonObject correction, final Path correctionFile) throws IOException {
    final String domain = string(correction, "domain");
    final JsonObject activation = object(correction, "activation");
    final String fingerprint = first(string(correction, "keyframe_fingerprint"), string(activation, "keyframe_fingerprint"));
    final String nativeSha = first(string(correction, "clip_sha256"), string(activation, "clip_sha256"));
    if(fingerprint.isEmpty() && nativeSha.isEmpty()) {
      throw new IOException("The correction does not identify its native animation.");
    }
    for(final String key : List.of("domain", "clip_sha256", "keyframe_fingerprint", "addition_id", "drgn_dir")) {
      if(!string(correction, key).isEmpty() && !string(activation, key).isEmpty()
        && !string(correction, key).equals(string(activation, key))) {
        throw new IOException("The correction has conflicting animation identity for " + key + ".");
      }
    }

    final var matches = new LinkedHashMap<String, Timeline>();
    for(final Path file : this.clips(ctx.rig(), domain, correctionFile)) {
      if(ProductionBaseline.isProductionFile(file)) {
        continue;
      }
      try {
        final JsonObject baseline = readObject(file);
        if(!domain.equals(string(baseline, "domain")) || !ctx.rig().sourceSha.equals(string(baseline, "source_sha256"))
          || !ctx.rig().character.equalsIgnoreCase(string(baseline, "character"))
          || !sameWhenPresent(fingerprint, baseline, "keyframe_fingerprint") || !sameWhenPresent(nativeSha, baseline, "clip_sha256")
          || !sameWhenPresent(string(correction, "native_model_sha256"), baseline, "native_model_sha256")
          || !sameWhenPresent(first(string(correction, "addition_id"), string(activation, "addition_id")), baseline, "addition_id")
          || !sameWhenPresent(first(string(correction, "drgn_dir"), string(activation, "drgn_dir")), baseline, "drgn_dir")
          || !activationCoordinatesMatch(activation, baseline)) {
          continue;
        }
        final StudioClip clip = PoseStudioView.readClip(ctx.rig(), ctx.weapon(), file);
        if(!clip.isProduction() && ReplaySupport.correctionIdentityProblem(ctx.rig(), clip) == null) {
          final String content = ProductionBaseline.sha256(Files.readAllBytes(file));
          matches.putIfAbsent(content, new Timeline(file, clip));
        }
      } catch(final IOException | RuntimeException ignored) {
        // Only usable, verified library timelines are candidates.
      }
    }
    if(matches.size() != 1) {
      throw new IOException((matches.isEmpty() ? "No prepared native timeline matches " : "Multiple prepared native timelines match ")
        + ctx.rig().character + "'s correction (" + first(fingerprint, nativeSha) + ").");
    }
    return matches.values().iterator().next();
  }

  private static boolean sameWhenPresent(final String required, final JsonObject actual, final String key) {
    return required.isEmpty() || required.equals(string(actual, key));
  }

  private static boolean activationCoordinatesMatch(final JsonObject activation, final JsonObject baseline) {
    for(final String key : List.of("cut", "scene", "actor_slot")) {
      if(!sameWhenPresent(string(activation, key), baseline, key)) {
        return false;
      }
    }
    final String slot = first(string(activation, "battle_slot"), string(activation, "slot"));
    return slot.isEmpty() || slot.equals(first(string(baseline, "battle_slot"), string(baseline, "slot")));
  }

  List<Path> clips(final StudioRig rig, final String domain, final Path neighboringFile) throws IOException {
    final Set<Path> out = new LinkedHashSet<>();
    final Set<Path> roots = new LinkedHashSet<>();
    roots.addAll(this.outputRoots("battle-clips", "posestudio.explorer.clipRoots"));
    if(!"battle".equals(domain)) {
      roots.addAll(this.outputRoots("field-clips", "posestudio.explorer.clipRoots"));
      roots.addAll(this.outputRoots("submap-clips"));
    }
    roots.addAll(this.derivatives(rig.character, domain));
    if(rig.imported) {
      roots.add(rig.rigDir.getParent());
    }
    for(final Path root : roots) {
      final Path characterRoot = root.resolve(rig.character);
      collectClips(Files.isDirectory(characterRoot) ? characterRoot : root, 5, out);
    }
    if(neighboringFile != null) {
      collectClips(neighboringFile.toAbsolutePath().getParent(), 2, out);
    }
    return List.copyOf(out);
  }

  private static void collectClips(final Path root, final int depth, final Set<Path> out) throws IOException {
    if(root != null && Files.isDirectory(root)) {
      try(Stream<Path> paths = Files.walk(root, depth)) {
        for(final Path path : paths.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".anim.json")).sorted().toList()) {
          out.add(path.toRealPath());
        }
      }
    }
  }

  private Set<Path> derivatives(final String character, final String domain) throws IOException {
    final Set<Path> result = new LinkedHashSet<>();
    for(final Path models : List.of(this.library.resolve("AI_Models"), this.library.resolve("library/AI_Models"))) {
      for(final Path folder : folders(models)) {
        if(folder.getFileName().toString().equalsIgnoreCase(character)) {
          result.add(folder.resolve(("battle".equals(domain) ? "Battle" : "Field") + "/Derivatives"));
        }
      }
    }
    return result;
  }

  private Set<Path> outputRoots(final String folder, final String... properties) throws IOException {
    final Set<Path> roots = new LinkedHashSet<>();
    for(final Path base : List.of(this.library, this.library.resolve("library"))) {
      final Path candidate = base.resolve("pose-studio/outputs").resolve(folder);
      if(Files.isDirectory(candidate)) {
        roots.add(candidate.toRealPath());
      }
    }
    for(final String property : properties) {
      for(final String entry : System.getProperty(property, "").split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
        if(!entry.isBlank() && Files.isDirectory(Path.of(entry.trim()))) {
          roots.add(Path.of(entry.trim()).toRealPath());
        }
      }
    }
    return roots;
  }

  private static List<Path> folders(final Path folder) throws IOException {
    if(!Files.isDirectory(folder)) {
      return List.of();
    }
    try(Stream<Path> paths = Files.list(folder)) {
      return paths.filter(Files::isDirectory).sorted().toList();
    }
  }

  static JsonObject readObject(final Path path) throws IOException {
    return Files.isRegularFile(path) ? StudioProjectIO.decode(Files.readAllBytes(path)) : new JsonObject();
  }

  static JsonObject object(final JsonObject json, final String key) {
    return json != null && json.has(key) && json.get(key).isJsonObject() ? json.getAsJsonObject(key) : new JsonObject();
  }

  static String string(final JsonObject json, final String key) {
    return json != null && json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : "";
  }

  static int number(final JsonObject json, final String key) {
    final String value = string(json, key);
    return value.isEmpty() ? -1 : Integer.parseInt(value);
  }

  static String filename(final String path) {
    final String portable = path.replace('\\', '/');
    return portable.substring(portable.lastIndexOf('/') + 1);
  }

  static String first(final String... values) {
    for(final String value : values) {
      if(!value.isEmpty()) {
        return value;
      }
    }
    return "";
  }
}
