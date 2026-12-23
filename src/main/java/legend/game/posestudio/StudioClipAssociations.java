package legend.game.posestudio;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Links and authoring progress between an imported character and its native animations. Two different things are kept apart:
 * <ul>
 *   <li>the link itself depends on the structure of the rig (source, mesh, skeleton mapping, original character), so it survives a change of skin weights;</li>
 *   <li>"previewed" and "corrected" are statements about what was seen and authored on one exact calibration, so each is stored under that calibration's fingerprint and never applies to
 *   another one. A correction made on another skin shows as needing a visual review.</li>
 * </ul>
 * Packaging, replay and clip loading keep their own exact fingerprint checks; nothing here relaxes them.
 */
final class StudioClipAssociations {
  enum State { UNASSOCIATED, ASSOCIATED, PREVIEWED, CORRECTED }

  static final String FILE = "clip-associations.json";
  private static final int SCHEMA = 2;

  private StudioClipAssociations() { }

  static int count(final StudioRig rig, final List<StudioNativeClips.ClipSpec> available) throws IOException {
    final JsonObject clips = clipsFor(AuthoringFile.read(file(rig)).bytes(), rig);
    int count = 0;
    for(final var clip : available) {
      if(state(clips, clip, rig) != State.UNASSOCIATED) {
        count++;
      }
    }
    return count;
  }

  static void associate(final StudioRig rig, final List<StudioNativeClips.ClipSpec> selected) throws IOException {
    record(rig, selected, State.ASSOCIATED);
  }

  static State state(final StudioRig rig, final StudioNativeClips.ClipSpec clip) throws IOException {
    return state(clipsFor(AuthoringFile.read(file(rig)).bytes(), rig), clip, rig);
  }

  /** True when a correction was saved for this animation on another calibration of the same rig and none on this one. */
  static boolean needsReview(final StudioRig rig, final StudioNativeClips.ClipSpec clip) throws IOException {
    final JsonElement entry = clipsFor(AuthoringFile.read(file(rig)).bytes(), rig).get(key(clip));
    if(entry == null || !hash(clip).equals(entry.getAsJsonObject().get("sha256").getAsString())) {
      return false;
    }
    final JsonObject states = entry.getAsJsonObject().getAsJsonObject("states");
    return state(entry.getAsJsonObject(), hash(clip), rig.calibrationFingerprint) != State.CORRECTED
      && states.entrySet().stream().anyMatch(e -> e.getValue().getAsString().equals(State.CORRECTED.name()));
  }

  /** The saved progress of many clips, read from the records once. */
  record Progress(State state, boolean needsReview) { }

  static List<Progress> progress(final StudioRig rig, final List<StudioNativeClips.ClipSpec> clipsWanted) throws IOException {
    final JsonObject clips = clipsFor(AuthoringFile.read(file(rig)).bytes(), rig);
    final java.util.ArrayList<Progress> out = new java.util.ArrayList<>();
    for(final var clip : clipsWanted) {
      final State state = state(clips, clip, rig);
      final boolean elsewhere = state != State.UNASSOCIATED && state != State.CORRECTED
        && clips.getAsJsonObject(key(clip)).getAsJsonObject("states").entrySet().stream().anyMatch(e -> e.getValue().getAsString().equals(State.CORRECTED.name()));
      out.add(new Progress(state, elsewhere));
    }
    return out;
  }

  private static State state(final JsonObject clips, final StudioNativeClips.ClipSpec clip, final StudioRig rig) throws IOException {
    final JsonElement entry = clips.get(key(clip));
    return entry == null ? State.UNASSOCIATED : state(entry.getAsJsonObject(), hash(clip), rig.calibrationFingerprint);
  }

  private static State state(final JsonObject entry, final String hash, final String calibration) {
    if(entry == null || !hash.equals(entry.get("sha256").getAsString())) {
      return State.UNASSOCIATED;
    }
    final JsonElement exact = entry.getAsJsonObject("states").get(calibration);
    return exact == null ? State.ASSOCIATED : State.valueOf(exact.getAsString());
  }

  static void record(final StudioRig rig, final List<StudioNativeClips.ClipSpec> selected, final State state) throws IOException {
    final Path intake = StudioDiagnosticsStore.intakeDirOf(rig);
    StudioCharacterIntake.withCalibration(intake, target -> {
      final StudioRig current = new StudioRig(StudioCharacterIntake.calibratedRigDir(intake), rig.importedId);
      if(!identity(current).equals(identity(rig))) {
        throw new IOException("The calibration changed. Reopen the imported character.");
      }
      final Path file = file(current);
      final var snapshot = AuthoringFile.read(file);
      final JsonObject clips = clipsFor(snapshot.bytes(), current);
      boolean changed = false;
      for(final var clip : selected) {
        final String hash = hash(clip);
        final JsonObject old = clips.has(key(clip)) ? clips.getAsJsonObject(key(clip)) : null;
        final State before = state(old, hash, current.calibrationFingerprint);
        if(state.ordinal() > before.ordinal()) {
          final JsonObject entry;
          if(old != null && hash.equals(old.get("sha256").getAsString())) {
            entry = old;
          } else {
            entry = entry(hash);
            clips.add(key(clip), entry);
          }
          if(state != State.ASSOCIATED) {
            entry.getAsJsonObject("states").addProperty(current.calibrationFingerprint, state.name());
          }
          changed = true;
        }
      }
      if(changed) {
        if(snapshot.bytes() != null && recognised(snapshot.bytes(), current) == null) {
          // Records of an identity that cannot be matched to this rig stay unknown, but are not destroyed.
          final Path kept = file.resolveSibling("clip-associations.unknown-" + StudioCharacterGlb.sha256(snapshot.bytes()) + ".json");
          if(!Files.exists(kept)) {
            Files.write(kept, snapshot.bytes());
          }
        }
        AuthoringFile.save(file, snapshot.revision(), document(clips, current), bytes -> clipsFor(bytes, current));
      }
      return null;
    });
  }

  /**
   * Takes the records of a calibration over to its replacement, which the caller has checked to be structurally the same. Records that cannot be tied to the old rig are copied as they are and
   * stay unknown.
   */
  static void carry(final StudioRig from, final Path toFile) throws IOException {
    final byte[] bytes = Files.readAllBytes(file(from));
    final JsonObject clips;
    try {
      clips = recognised(bytes, from);
    } catch(final IOException damaged) {
      Files.write(toFile, bytes);
      return;
    }
    Files.write(toFile, clips == null ? bytes : document(clips, from));
  }

  /**
   * Identity of everything a native animation link depends on: source, mesh, skeleton mapping, original character and calibration, but not the skin weights. The two values of {@code bind.json} that
   * follow from the weights ({@code root_target}, the lowest skinned point placed on the floor, and whether stray vertices were cleaned) are left out here and only here.
   */
  static String structuralIdentity(final Path rigDir) throws IOException {
    try {
      final JsonObject manifest = JsonParser.parseString(Files.readString(rigDir.resolve("manifest.json"), StandardCharsets.UTF_8)).getAsJsonObject();
      final JsonObject bind = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"), StandardCharsets.UTF_8)).getAsJsonObject();
      bind.remove("root_target");
      bind.getAsJsonObject("calibration").remove("stray_cleanup");
      final StudioNativeProfiles.Profile profile = StudioNativeProfiles.byId(manifest.get("character").getAsString());
      final StringBuilder b = new StringBuilder();
      canonical(b, bind);
      b.append('\n').append(manifest.get("character").getAsString())
        .append('\n').append(profile == null ? "" : profile.identityHash())
        .append('\n').append(manifest.get("source_sha256").getAsString())
        .append('\n').append(manifest.get("native_sha256").getAsString())
        .append('\n').append(StudioCharacterGlb.sha256(Files.readAllBytes(rigDir.resolve("mesh.trls"))));
      return StudioCharacterGlb.sha256(b.toString().getBytes(StandardCharsets.UTF_8));
    } catch(final RuntimeException e) {
      throw new IOException("The rig's identity cannot be read: " + rigDir, e);
    }
  }

  private static void canonical(final StringBuilder out, final JsonElement value) {
    if(value.isJsonObject()) {
      out.append('{');
      value.getAsJsonObject().keySet().stream().sorted().forEach(k -> {
        out.append(new com.google.gson.JsonPrimitive(k)).append(':');
        canonical(out, value.getAsJsonObject().get(k));
        out.append(',');
      });
      out.append('}');
    } else if(value.isJsonArray()) {
      out.append('[');
      value.getAsJsonArray().forEach(v -> {
        canonical(out, v);
        out.append(',');
      });
      out.append(']');
    } else {
      out.append(value);
    }
  }

  private static Path file(final StudioRig rig) {
    return rig.rigDir.resolveSibling(FILE);
  }

  /** The complete identity of the calibration the open rig was loaded from. */
  private static JsonObject identity(final StudioRig rig) {
    final JsonObject identity = new JsonObject();
    identity.addProperty("source", rig.sourceSha);
    identity.addProperty("calibration", rig.calibrationFingerprint);
    identity.addProperty("rig", rig.rigFingerprint);
    identity.addProperty("native_model", rig.nativeModelSha);
    return identity;
  }

  private static JsonObject entry(final String hash) {
    final JsonObject entry = new JsonObject();
    entry.addProperty("sha256", hash);
    entry.add("states", new JsonObject());
    return entry;
  }

  private static byte[] document(final JsonObject clips, final StudioRig rig) throws IOException {
    final JsonObject document = new JsonObject();
    document.addProperty("schema", SCHEMA);
    document.addProperty("source", rig.sourceSha);
    document.addProperty("native_model", rig.nativeModelSha);
    document.addProperty("structure", structuralIdentity(rig.rigDir));
    document.add("clips", clips);
    return document.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static JsonObject clipsFor(final byte[] bytes, final StudioRig rig) throws IOException {
    final JsonObject clips = bytes == null ? null : recognised(bytes, rig);
    return clips == null ? new JsonObject() : clips;
  }

  /**
   * The saved links if they belong to this rig: the current format with the same structure, or the first format with exactly the same calibration identity (converted in memory). Null when they
   * belong to something else.
   */
  private static JsonObject recognised(final byte[] bytes, final StudioRig rig) throws IOException {
    try {
      final JsonObject saved = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
      if(saved.has("schema")) {
        if(saved.get("schema").getAsInt() != SCHEMA || !saved.get("source").getAsString().equals(rig.sourceSha) || !saved.get("native_model").getAsString().equals(rig.nativeModelSha)
          || !saved.get("structure").getAsString().equals(structuralIdentity(rig.rigDir))) {
          return null;
        }
        final JsonObject clips = saved.getAsJsonObject("clips");
        for(final var e : clips.entrySet()) {
          final JsonObject entry = e.getValue().getAsJsonObject();
          entry.get("sha256").getAsString();
          for(final var state : entry.getAsJsonObject("states").entrySet()) {
            State.valueOf(state.getValue().getAsString());
          }
        }
        return clips;
      }
      if(!identity(rig).equals(saved.get("identity"))) {
        return null;
      }
      final JsonObject clips = new JsonObject();
      for(final var e : saved.getAsJsonObject("clips").entrySet()) {
        if(e.getValue().isJsonPrimitive()) {
          clips.add(e.getKey(), entry(e.getValue().getAsString()));
        } else {
          final JsonObject old = e.getValue().getAsJsonObject();
          final JsonObject converted = entry(old.get("sha256").getAsString());
          final State state = State.valueOf(old.get("state").getAsString());
          if(state == State.UNASSOCIATED) {
            throw new IOException("Saved animation associations are invalid.");
          }
          if(state != State.ASSOCIATED) {
            converted.getAsJsonObject("states").addProperty(rig.calibrationFingerprint, state.name());
          }
          clips.add(e.getKey(), converted);
        }
      }
      return clips;
    } catch(final RuntimeException ex) {
      throw new IOException("Saved animation associations are unreadable.", ex);
    }
  }

  private static String key(final StudioNativeClips.ClipSpec clip) {
    if(clip.isLibraryMotion()) {
      // A whole-game motion is linked by what it is, not by which bank happened to be listed first.
      return "field-motion:" + clip.form() + ":" + clip.content();
    }
    return clip.drgnDir() + ":" + clip.type() + ":" + clip.slot() + (clip.isSwordForm() ? ":" + StudioNativeClips.FIELD_SWORD_FORM : "");
  }

  private static String hash(final StudioNativeClips.ClipSpec clip) throws IOException {
    return StudioCharacterGlb.sha256(Files.readAllBytes(clip.file()));
  }
}
