package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What survives a recalibration that only changes the skin weights. It writes into the staged calibration, so rig, animation records and clips are replaced in one transaction.
 * <ul>
 *   <li>Animation links and their per-calibration history are taken over ({@link StudioClipAssociations}).</li>
 *   <li>A native clip the Studio generated and nobody changed since is generated again for the new rig.</li>
 *   <li>Every other file beside the clips is copied byte for byte. It still names the calibration it was made on, so it is refused as stale on the new one and loads again if that calibration
 *   returns.</li>
 * </ul>
 * When the structure of the rig differs, nothing is taken over.
 */
final class StudioClipCarryOver {
  private StudioClipCarryOver() { }

  static void carry(final Path oldDomain, final Path newDomain, final StudioNativeProfiles.Profile profile, final Path gameFiles, final String character) throws IOException {
    final Path oldRigDir = oldDomain.resolve("rig");
    final Path newRigDir = newDomain.resolve("rig");
    if(!Files.isRegularFile(oldRigDir.resolve("bind.json"))) {
      return;
    }
    final StudioRig oldRig;
    final StudioRig newRig;
    try {
      if(!StudioClipAssociations.structuralIdentity(oldRigDir).equals(StudioClipAssociations.structuralIdentity(newRigDir))) {
        return;
      }
      oldRig = new StudioRig(oldRigDir, character);
      newRig = new StudioRig(newRigDir, character);
    } catch(final IOException | RuntimeException unreadable) {
      // An old calibration that cannot be read offers nothing to take over.
      return;
    }

    try(var files = Files.list(oldDomain)) {
      for(final Path file : files.filter(f -> f.getFileName().toString().startsWith("clip-associations") && Files.isRegularFile(f)).toList()) {
        final Path target = newDomain.resolve(file.getFileName().toString());
        if(file.getFileName().toString().equals(StudioClipAssociations.FILE)) {
          StudioClipAssociations.carry(oldRig, target);
        } else {
          Files.copy(file, target);
        }
      }
    }

    final Path oldClips = oldDomain.resolve("clips");
    if(!Files.isDirectory(oldClips)) {
      return;
    }
    final List<StudioNativeClips.ClipSpec> inventory = StudioNativeClips.library(profile, gameFiles);
    final Map<String, byte[]> regenerated = new LinkedHashMap<>();
    final List<Path> kept = new ArrayList<>();
    try(var files = Files.walk(oldClips)) {
      // save-lock sentinels are not content; a later save creates its own
      for(final Path file : files.filter(f -> Files.isRegularFile(f) && !f.getFileName().toString().endsWith(".lock")).sorted().toList()) {
        if(!file.getParent().equals(oldClips) || !regenerate(file, oldRig, newRig, inventory, profile, gameFiles, regenerated)) {
          kept.add(file);
        }
      }
    }
    final Path newClips = newDomain.resolve("clips");
    for(final Path file : kept) {
      final Path target = newClips.resolve(oldClips.relativize(file).toString());
      Files.createDirectories(target.getParent());
      Files.copy(file, target);
    }
    for(final var clip : regenerated.entrySet()) {
      final Path target = newClips.resolve(clip.getKey());
      if(!Files.exists(target)) {
        Files.write(target, clip.getValue());
      }
    }
  }

  /** True when the file is byte for byte what the old rig generates from a native animation; its replacement for the new rig is then added. */
  private static boolean regenerate(final Path file, final StudioRig oldRig, final StudioRig newRig, final List<StudioNativeClips.ClipSpec> inventory, final StudioNativeProfiles.Profile profile,
                                    final Path gameFiles, final Map<String, byte[]> out) {
    final String name = file.getFileName().toString();
    if(!name.endsWith(".anim.json")) {
      return false;
    }
    try {
      final byte[] bytes = Files.readAllBytes(file);
      final JsonObject json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
      final String character = json.get("character").getAsString();
      final String recordedRigDir = json.get("rig_dir").getAsString();
      for(final StudioNativeClips.ClipSpec spec : inventory) {
        if(!name.startsWith(StudioNativeClips.generatedStem(spec))
          || !Arrays.equals(bytes, StudioNativeClips.generatedBytes(oldRig.rigDir, oldRig, spec, profile, gameFiles, character, recordedRigDir))) {
          continue;
        }
        final byte[] next = StudioNativeClips.generatedBytes(newRig.rigDir, newRig, spec, profile, gameFiles, character, recordedRigDir);
        StudioClip.parse(newRig, new String(next, StandardCharsets.UTF_8));
        out.put(StudioNativeClips.generatedName(spec, next), next);
        return true;
      }
      return false;
    } catch(final IOException | RuntimeException | LinkageError notRegenerable) {
      return false;
    }
  }
}
