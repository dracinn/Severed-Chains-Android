package legend.game.posestudio;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Deterministic resolver from a live game battle observation to the complete prepared Studio timeline
 * ({@code .anim.json}), matching character rig/weapon, and any installed persistent correction
 * ({@code .animcorr.json}).
 *
 * <p>Never infers Addition identity solely from a decoded keyframe fingerprint when multiple Additions
 * share that fingerprint (such as all seven Dart slot-16 approach clips). Authoritative game-supplied
 * Addition identity selects the timeline, and the decoded fingerprint validates the match.
 */
public final class BattleTimelineResolver {
  public enum Status { RESOLVED, AMBIGUOUS, FINGERPRINT_MISMATCH, NOT_FOUND }

  /** Distinguishes a persistent correction verified active in the running engine from an unapplied file on disk. */
  public enum CorrectionState { NONE, ENGINE_ACTIVE, ENGINE_ACTIVE_UNAVAILABLE, LOCAL_EXPORT_UNAPPLIED, LOCAL_EXPORT_CONFLICT }

  public record AdditionMeta(String character, int drgnGroup, String registryId, String displayName, List<Integer> slots) { }

  record PreparedPhase(int number, int slot, Path clipFile, String fingerprint) { }

  public record Resolution(
    Status status,
    String displayName,
    Path clipFile,
    Path correctionFile,
    CorrectionState correctionState,
    BattleAssetCatalog.BattleCharacter character,
    String message
  ) {
    /** Backward-compatible constructor defaulting correction state to NONE / LOCAL_EXPORT_UNAPPLIED. */
    public Resolution(
      final Status status, final String displayName, final Path clipFile, final Path correctionFile,
      final BattleAssetCatalog.BattleCharacter character, final String message
    ) {
      this(status, displayName, clipFile, correctionFile,
        correctionFile != null ? CorrectionState.LOCAL_EXPORT_UNAPPLIED : CorrectionState.NONE,
        character, message);
    }
  }

  private BattleTimelineResolver() { }

  /** Loads all 35 registered normal Additions from the bundled resource catalog. */
  public static List<AdditionMeta> loadAdditionCatalog() {
    final List<AdditionMeta> out = new ArrayList<>();
    try(InputStream in = BattleTimelineResolver.class.getResourceAsStream(StudioNativeClips.ADDITIONS_RESOURCE)) {
      if(in == null) {
        return out;
      }
      final JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
      for(final JsonElement ce : root.getAsJsonArray("characters")) {
        final JsonObject co = ce.getAsJsonObject();
        final String charId = co.get("id").getAsString().toLowerCase(Locale.ROOT);
        for(final JsonElement ae : co.getAsJsonArray("additions")) {
          final JsonObject a = ae.getAsJsonObject();
          final int group = a.get("id").getAsInt();
          final String regId = a.has("registry_id") ? a.get("registry_id").getAsString() : "";
          final String name = a.get("name").getAsString();
          final List<Integer> slots = new ArrayList<>();
          if(a.has("slots") && a.get("slots").isJsonArray()) {
            for(final JsonElement se : a.getAsJsonArray("slots")) {
              slots.add(se.getAsInt());
            }
          }
          out.add(new AdditionMeta(charId, group, regId, name, List.copyOf(slots)));
        }
      }
    } catch(final IOException | RuntimeException ignored) { }
    return out;
  }

  /** Resolves a live snapshot instance to its exact prepared timeline file and verified active/local correction state. */
  public static Resolution resolve(final Path workspaceRoot, final LiveSnapshot.Instance inst, final Path correctionsDir) {
    if(inst == null) {
      return new Resolution(Status.NOT_FOUND, "", null, null, CorrectionState.NONE, null, "No live character selected.");
    }
    return resolve(
      workspaceRoot,
      inst.character(),
      inst.animKind(),
      inst.animAdditionId(),
      inst.animAdditionName(),
      inst.animDrgnGroup(),
      inst.animNativeSlot(),
      inst.clipFingerprint(),
      inst.nativeFingerprint(),
      correctionsDir,
      inst.activeCorrectionLoaded(),
      inst.activeCorrectionSha256()
    );
  }

  /** Pure resolver (also called directly by automated tests across all 35 Additions and standard battle clips). */
  public static Resolution resolve(
    final Path workspaceRoot,
    final String characterName,
    final String animKind,
    final String animAdditionId,
    final String animAdditionName,
    final int animDrgnGroup,
    final int animNativeSlot,
    final String clipFingerprint,
    final String nativeModelFingerprint,
    final Path correctionsDir
  ) {
    return resolve(workspaceRoot, characterName, animKind, animAdditionId, animAdditionName, animDrgnGroup, animNativeSlot,
      clipFingerprint, nativeModelFingerprint, correctionsDir, false, "");
  }

  public static Resolution resolve(
    final Path workspaceRoot,
    final String characterName,
    final String animKind,
    final String animAdditionId,
    final String animAdditionName,
    final int animDrgnGroup,
    final int animNativeSlot,
    final String clipFingerprint,
    final String nativeModelFingerprint,
    final Path correctionsDir,
    final boolean engineCorrectionLoaded,
    final String engineCorrectionSha256
  ) {
    final String charId = characterName == null ? "" : characterName.toLowerCase(Locale.ROOT);
    final BattleAssetCatalog.BattleCharacter bc = findCharacter(workspaceRoot, charId, nativeModelFingerprint);
    final List<BattleAssetCatalog.BattleClipEntry> clips = preparedClips(workspaceRoot, charId);
    final String fallbackLabel = buildDisplayName(animKind, animAdditionId, animAdditionName, animNativeSlot);

    if(bc == null && nativeModelFingerprint != null && !nativeModelFingerprint.isBlank()) {
      return new Resolution(Status.NOT_FOUND, fallbackLabel, null, null, null,
        "The Studio library has no compatible battle rig for " + charId + ".");
    }
    if(clips.isEmpty()) {
      return new Resolution(Status.NOT_FOUND, fallbackLabel, null, null, bc,
        "No prepared battle clips were found in the Studio library for " + charId + ".");
    }

    // 1. Authoritative Addition resolution (never infer from fingerprint alone)
    if("addition".equals(animKind) && (animDrgnGroup > 0 || (animAdditionId != null && !animAdditionId.isBlank()))) {
      final List<BattleAssetCatalog.BattleClipEntry> matches = new ArrayList<>();
      for(final BattleAssetCatalog.BattleClipEntry e : clips) {
        if(!charId.equalsIgnoreCase(e.characterId())) {
          continue;
        }
        if(animNativeSlot >= 0 && e.slot() != animNativeSlot) {
          continue;
        }
        if(matchesAddition(e, charId, animDrgnGroup, animAdditionId)) {
          matches.add(e);
        }
      }
      return verifyCandidates(matches, clipFingerprint, fallbackLabel, bc, correctionsDir,
        "No prepared timeline found for " + fallbackLabel + " (group " + animDrgnGroup + ", slot " + animNativeSlot + ").",
        engineCorrectionLoaded, engineCorrectionSha256);
    }

    // 2. Authoritative standard battle clip resolution
    if("standard".equals(animKind) && animNativeSlot >= 0) {
      final List<BattleAssetCatalog.BattleClipEntry> matches = new ArrayList<>();
      for(final BattleAssetCatalog.BattleClipEntry e : clips) {
        if(!charId.equalsIgnoreCase(e.characterId())) {
          continue;
        }
        if(e.slot() == animNativeSlot && (e.additionId() == null || e.additionId().isBlank()) && (e.drgnDir() == null || e.drgnDir().isBlank())) {
          matches.add(e);
        }
      }
      return verifyCandidates(matches, clipFingerprint, fallbackLabel, bc, correctionsDir,
        "No prepared standard battle timeline found for " + charId + " slot " + animNativeSlot + ".",
        engineCorrectionLoaded, engineCorrectionSha256);
    }

    // 3. Fallback when authoritative metadata is absent: check fingerprint ONLY if unambiguous (1 match)
    if(clipFingerprint != null && !clipFingerprint.isBlank()) {
      final List<BattleAssetCatalog.BattleClipEntry> byFp = new ArrayList<>();
      for(final BattleAssetCatalog.BattleClipEntry e : clips) {
        if(!charId.equalsIgnoreCase(e.characterId())) {
          continue;
        }
        if(clipFingerprint.equals(readClipFingerprint(e.clipFile()))) {
          byFp.add(e);
        }
      }
      if(byFp.size() == 1) {
        final Path clipFile = byFp.get(0).clipFile();
        final CorrectionMatch cm = resolveCorrection(correctionsDir, charId, clipFingerprint, engineCorrectionLoaded, engineCorrectionSha256);
        return resolved(byFp.get(0).label(), clipFile, cm, bc,
          "Matched the decoded animation. The game did not report its name.");
      }
      if(byFp.size() > 1) {
        final List<String> names = byFp.stream().map(BattleAssetCatalog.BattleClipEntry::label).limit(4).toList();
        return new Resolution(Status.AMBIGUOUS, fallbackLabel, null, null, bc,
          "Ambiguous clip: " + byFp.size() + " prepared timelines share this fingerprint (" + String.join(", ", names) + "). Authoritative game Addition identity is required.");
      }
    }

    return new Resolution(Status.NOT_FOUND, fallbackLabel, null, null, bc,
      "Current live animation is not in the prepared Studio clip library.");
  }

  /** A production sibling represents the same timeline, so it must not count as a second match. */
  static List<BattleAssetCatalog.BattleClipEntry> preparedClips(final Path workspaceRoot, final String character) {
    final List<BattleAssetCatalog.BattleClipEntry> entries = BattleAssetCatalog.discoverClips(workspaceRoot, character);
    final var files = entries.stream().map(BattleAssetCatalog.BattleClipEntry::clipFile).collect(java.util.stream.Collectors.toSet());
    return entries.stream().filter(entry -> !ProductionBaseline.isProductionFile(entry.clipFile())
      || !files.contains(ProductionBaseline.siblingFile(entry.clipFile()))).toList();
  }

  /** The authoritative Addition catalog determines phase order. These files may precede any live observation. */
  static List<PreparedPhase> preparedPhases(final Path workspaceRoot, final LiveSnapshot.Instance observed) {
    if(observed == null || !"addition".equals(observed.animKind())) {
      return List.of();
    }
    final String character = observed.character().toLowerCase(Locale.ROOT);
    final List<AdditionMeta> additions = loadAdditionCatalog().stream()
      .filter(addition -> character.equals(addition.character()))
      .filter(addition -> observed.animDrgnGroup() > 0 ? addition.drgnGroup() == observed.animDrgnGroup()
        : normalizeId(observed.animAdditionId()).equals(normalizeId(addition.registryId())))
      .toList();
    if(additions.size() != 1) {
      return List.of();
    }
    final AdditionMeta addition = additions.getFirst();
    final List<BattleAssetCatalog.BattleClipEntry> clips = preparedClips(workspaceRoot, character);
    final List<PreparedPhase> phases = new ArrayList<>();
    for(int index = 0; index < addition.slots().size(); index++) {
      final int slot = addition.slots().get(index);
      final List<BattleAssetCatalog.BattleClipEntry> matches = clips.stream()
        .filter(entry -> character.equalsIgnoreCase(entry.characterId()) && entry.slot() == slot)
        .filter(entry -> matchesAddition(entry, character, addition.drgnGroup(), addition.registryId()))
        .toList();
      if(matches.size() == 1) {
        final Path clipFile = matches.getFirst().clipFile();
        final String fingerprint = readClipFingerprint(clipFile);
        if(fingerprint.matches("[0-9a-f]{64}")) {
          phases.add(new PreparedPhase(index + 1, slot, clipFile, fingerprint));
        }
      }
    }
    return List.copyOf(phases);
  }

  private static Resolution resolved(final String name, final Path clip, final CorrectionMatch correction,
                                     final BattleAssetCatalog.BattleCharacter character, final String message) {
    final String detail = switch(correction.state()) {
      case ENGINE_ACTIVE_UNAVAILABLE -> " The active game correction could not be found in the configured corrections folder.";
      case LOCAL_EXPORT_CONFLICT -> " Multiple local exports match this animation. Import the correction you want to edit.";
      default -> "";
    };
    return new Resolution(Status.RESOLVED, name, clip, correction.file(), correction.state(), character, message + detail);
  }

  private static Resolution verifyCandidates(
    final List<BattleAssetCatalog.BattleClipEntry> matches,
    final String expectedFingerprint,
    final String displayName,
    final BattleAssetCatalog.BattleCharacter bc,
    final Path correctionsDir,
    final String notFoundMessage,
    final boolean engineCorrectionLoaded,
    final String engineCorrectionSha256
  ) {
    if(matches.isEmpty()) {
      return new Resolution(Status.NOT_FOUND, displayName, null, null, CorrectionState.NONE, bc, notFoundMessage);
    }
    if(matches.size() > 1) {
      final List<BattleAssetCatalog.BattleClipEntry> exact = new ArrayList<>();
      for(final BattleAssetCatalog.BattleClipEntry e : matches) {
        if(expectedFingerprint == null || expectedFingerprint.isBlank() || expectedFingerprint.equals(readClipFingerprint(e.clipFile()))) {
          exact.add(e);
        }
      }
      if(exact.size() == 1) {
        final Path clipFile = exact.get(0).clipFile();
        final CorrectionMatch cm = resolveCorrection(correctionsDir, exact.get(0).characterId(), expectedFingerprint, engineCorrectionLoaded, engineCorrectionSha256);
        return resolved(displayName, clipFile, cm, bc, matchMessage(expectedFingerprint));
      }
      return new Resolution(Status.AMBIGUOUS, displayName, null, null, CorrectionState.NONE, bc,
        "Multiple prepared timelines matched " + displayName + ".");
    }
    final BattleAssetCatalog.BattleClipEntry chosen = matches.get(0);
    final String fileFp = readClipFingerprint(chosen.clipFile());
    if(expectedFingerprint != null && !expectedFingerprint.isBlank() && !expectedFingerprint.equals(fileFp)) {
      return new Resolution(Status.FINGERPRINT_MISMATCH, displayName, chosen.clipFile(), null, CorrectionState.NONE, bc,
        "Prepared timeline " + chosen.clipFile().getFileName() + " does not match the live clip's decoded keyframe fingerprint.");
    }
    final CorrectionMatch cm = resolveCorrection(correctionsDir, chosen.characterId(), fileFp, engineCorrectionLoaded, engineCorrectionSha256);
    return resolved(displayName, chosen.clipFile(), cm, bc, matchMessage(expectedFingerprint));
  }

  private static String matchMessage(final String expectedFingerprint) {
    return expectedFingerprint == null || expectedFingerprint.isBlank()
      ? "Prepared timeline found. No live animation fingerprint was available."
      : "Prepared timeline matches the live animation.";
  }

  private static boolean matchesAddition(final BattleAssetCatalog.BattleClipEntry e, final String charId, final int drgnGroup, final String animAdditionId) {
    if(drgnGroup > 0 && e.drgnDir() != null && !e.drgnDir().isBlank()) {
      final String d = e.drgnDir().trim();
      return d.equals(String.valueOf(drgnGroup)) || d.endsWith("/" + drgnGroup);
    }
    if(animAdditionId != null && !animAdditionId.isBlank() && e.additionId() != null && !e.additionId().isBlank()) {
      final String normLive = normalizeId(animAdditionId);
      final String normEntry = normalizeId(e.additionId());
      if(normEntry.equals(normLive) || normEntry.equals(normalizeId(charId + "_" + animAdditionId))) {
        return true;
      }
    }
    return false;
  }

  private static String normalizeId(final String s) {
    return s.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
  }

  private static String buildDisplayName(final String kind, final String addId, final String addName, final int slot) {
    if("addition".equals(kind)) {
      final String base = addName != null && !addName.isBlank() ? addName : (addId == null ? "" : addId);
      return slot >= 0 && !base.isBlank() ? base + " (slot " + slot + ")" : base;
    }
    if("standard".equals(kind) && slot >= 0) {
      return switch(slot) {
        case 0 -> "Idle / Ready Stance (slot 0)";
        case 1 -> "Damage Reaction (slot 1)";
        case 5 -> "Guard (slot 5)";
        case 10 -> "Dispirited Idle (slot 10)";
        case 11 -> "Low-HP Idle (slot 11)";
        case 14 -> "Dead / Stunned (slot 14)";
        case 29 -> "Standard Battle Clip 29 (slot 29)";
        default -> "Standard Battle Clip " + slot;
      };
    }
    return "";
  }

  private static String readClipFingerprint(final Path clipFile) {
    try {
      final JsonObject o = JsonParser.parseString(Files.readString(clipFile, StandardCharsets.UTF_8)).getAsJsonObject();
      return o.has("keyframe_fingerprint") && o.get("keyframe_fingerprint").isJsonPrimitive()
        ? o.get("keyframe_fingerprint").getAsString()
        : "";
    } catch(final IOException | RuntimeException e) {
      return "";
    }
  }

  private static BattleAssetCatalog.BattleCharacter findCharacter(final Path workspaceRoot, final String charId, final String nativeModelFingerprint) {
    final List<BattleAssetCatalog.BattleCharacter> chars = BattleAssetCatalog.discoverCharacters(workspaceRoot);
    BattleAssetCatalog.BattleCharacter fallback = null;
    for(final BattleAssetCatalog.BattleCharacter bc : chars) {
      if(!bc.id().equalsIgnoreCase(charId)) {
        continue;
      }
      fallback = bc;
      if(nativeModelFingerprint != null && !nativeModelFingerprint.isBlank()) {
        try {
          final JsonObject bind = JsonParser.parseString(Files.readString(bc.rigDir().resolve("bind.json"), StandardCharsets.UTF_8)).getAsJsonObject();
          if(bind.has("native_fingerprint") && nativeModelFingerprint.equals(bind.get("native_fingerprint").getAsString())) {
            return bc;
          }
        } catch(final IOException | RuntimeException ignored) { }
      }
    }
    return nativeModelFingerprint == null || nativeModelFingerprint.isBlank() ? fallback : null;
  }

  private record CorrectionMatch(Path file, CorrectionState state) { }

  private static CorrectionMatch resolveCorrection(
    final Path correctionsDir,
    final String character,
    final String clipFingerprint,
    final boolean engineCorrectionLoaded,
    final String engineCorrectionSha256
  ) {
    if(correctionsDir == null || !Files.isDirectory(correctionsDir) || clipFingerprint == null || clipFingerprint.isBlank()) {
      return new CorrectionMatch(null, engineCorrectionLoaded ? CorrectionState.ENGINE_ACTIVE_UNAVAILABLE : CorrectionState.NONE);
    }
    Path localMatch = null;
    boolean localConflict = false;
    try(Stream<Path> s = Files.walk(correctionsDir, 2)) {
      final List<Path> files = s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".animcorr.json"))
        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
        .toList();
      for(final Path f : files) {
        try {
          final byte[] raw = Files.readAllBytes(f);
          final JsonObject o = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
          if(!"hd-pose-studio-correction".equals(str(o, "format")) || !"battle".equals(str(o, "domain"))) {
            continue;
          }
          if(!character.equalsIgnoreCase(str(o, "character"))) {
            continue;
          }
          if(!clipFingerprint.equals(str(o, "keyframe_fingerprint"))) {
            continue;
          }
          if(engineCorrectionLoaded && engineCorrectionSha256 != null && !engineCorrectionSha256.isBlank()) {
            final String fileSha = legend.game.combat.hd.BattleCalibrationFingerprint.sha256(raw);
            if(engineCorrectionSha256.equalsIgnoreCase(fileSha)) {
              return new CorrectionMatch(f, CorrectionState.ENGINE_ACTIVE);
            }
          }
          localConflict |= localMatch != null;
          localMatch = f;
        } catch(final IOException | RuntimeException ignored) { }
      }
    } catch(final IOException ignored) { }
    if(engineCorrectionLoaded) {
      return new CorrectionMatch(null, CorrectionState.ENGINE_ACTIVE_UNAVAILABLE);
    }
    if(localConflict) {
      return new CorrectionMatch(null, CorrectionState.LOCAL_EXPORT_CONFLICT);
    }
    if(localMatch != null) {
      return new CorrectionMatch(localMatch, CorrectionState.LOCAL_EXPORT_UNAPPLIED);
    }
    return new CorrectionMatch(null, CorrectionState.NONE);
  }

  /** Returns all Addition display names of {@code character} whose prepared timelines share {@code clipFingerprint}. */
  public static List<String> sharedAdditionNames(final Path workspaceRoot, final String character, final String clipFingerprint) {
    if(workspaceRoot == null || character == null || character.isBlank() || clipFingerprint == null || clipFingerprint.isBlank()) {
      return List.of();
    }
    final String charId = character.toLowerCase(Locale.ROOT);
    final List<BattleAssetCatalog.BattleClipEntry> clips = BattleAssetCatalog.discoverClips(workspaceRoot, charId);
    final Map<String, String> catalogNames = new LinkedHashMap<>();
    for(final AdditionMeta m : loadAdditionCatalog()) {
      if(charId.equals(m.character())) {
        catalogNames.put(String.valueOf(m.drgnGroup()), m.displayName());
        if(!m.registryId().isEmpty()) {
          catalogNames.put(normalizeId(m.registryId()), m.displayName());
        }
      }
    }
    final java.util.Set<String> affected = new java.util.LinkedHashSet<>();
    for(final BattleAssetCatalog.BattleClipEntry e : clips) {
      if(!charId.equalsIgnoreCase(e.characterId())) {
        continue;
      }
      if(!clipFingerprint.equals(readClipFingerprint(e.clipFile()))) {
        continue;
      }
      String name = "";
      if(e.drgnDir() != null && !e.drgnDir().isBlank()) {
        final String d = e.drgnDir().trim();
        final int slash = d.lastIndexOf('/');
        final String group = slash >= 0 ? d.substring(slash + 1) : d;
        name = catalogNames.getOrDefault(group, "");
      }
      if(name.isEmpty() && e.additionId() != null && !e.additionId().isBlank()) {
        name = catalogNames.getOrDefault(normalizeId(e.additionId()), e.additionId());
      }
      if(!name.isEmpty()) {
        affected.add(name);
      }
    }
    return List.copyOf(affected);
  }

  /** Finds a matching persistent {@code .animcorr.json} in {@code correctionsDir} for {@code character} and {@code clipFingerprint}. */
  public static Path findInstalledCorrection(final Path correctionsDir, final String character, final String clipFingerprint) {
    return resolveCorrection(correctionsDir, character, clipFingerprint, false, "").file();
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }
}
