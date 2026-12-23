package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.unpacker.FileData;
import legend.game.unpacker.BpeDecoder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Phase 12B.1: read-only access to the ORIGINAL game's native battle model and animation files, which calibration measures. Port of {@code tools/plos/audit_native.py} ({@code model},
 * {@code animation}, {@code rotation}) to Java, so the end-user workflow needs no Python.
 *
 * <p>Files are only ever read from the selected extracted game files folder; nothing is written there. The
 * native battle model is verified against the profile (SHA-256 and the vertex fingerprint) before anything is measured, so a modified or different game data set is refused instead of calibrated.
 */
public final class StudioNativeReference {
  public static final String CALIBRATION_RESOURCE = "/hdposestudio/native-battle-calibration-v1.json";
  private static final int BPE_MAGIC = 0x1a45_5042;

  /** How the accepted binds were calibrated against one native battle model (resource {@code native-battle-calibration-v1.json}). */
  public record Spec(String id, String axesMode, int[] heightParts, List<String> clips, String sourceScript) {
    public boolean geometry() {
      return this.axesMode.equals("geometry");
    }
  }

  /** One native animation: {@code poses[key][part]} = raw rx, ry, rz (units of 1/4096 turn), tx, ty, tz. */
  public static final class NativeClip {
    public String name;
    public String sha256;
    public boolean bpe;
    public int partCount;
    public int totalFrames;
    /** Field animation slot and archive member this clip was read from; -1 for battle clips. */
    public int slot = -1;
    public int member = -1;
    public short[][][] poses;

    public int keyCount() {
      return this.poses.length;
    }
  }

  record ClipInfo(String sha256, boolean bpe, int parts, int frames) {
    int keys() { return this.frames / 2; }
  }

  private record ClipData(ClipInfo info, byte[] bytes) { }

  public final StudioNativeProfiles.Profile profile;
  public final Spec spec;
  public final Path filesDir;
  /** Local vertices of every native part (x, y, z as stored). */
  public final double[][][] vertices;
  public final String modelSha256;
  public final String fingerprint;
  public final List<NativeClip> calibrationClips = new ArrayList<>();

  private StudioNativeReference(final StudioNativeProfiles.Profile profile, final Spec spec, final Path filesDir, final double[][][] vertices, final String modelSha, final String fingerprint) {
    this.profile = profile;
    this.spec = spec;
    this.filesDir = filesDir;
    this.vertices = vertices;
    this.modelSha256 = modelSha;
    this.fingerprint = fingerprint;
  }

  static StudioNativeReference forTest(final StudioNativeProfiles.Profile profile, final Spec spec, final Path filesDir, final double[][][] vertices, final String modelSha, final String fingerprint) {
    return new StudioNativeReference(profile, spec, filesDir, vertices, modelSha, fingerprint);
  }

  // ---- location ------------------------------------------------------------------------------------------------------------------------------------------------------------

  /** The extracted game files folder, or null when none is found. */
  public static Path locateGameFiles() {
    final String encoded = System.getProperty("posestudio.gameFilesB64");
    final String plain = System.getProperty("posestudio.gameFiles");
    if(encoded != null || plain != null && !plain.isBlank()) {
      try {
        final String path = encoded == null ? plain : new String(java.util.Base64.getDecoder().decode(encoded), java.nio.charset.StandardCharsets.UTF_8);
        final Path p = Path.of(path);
        return Files.isDirectory(p.resolve("characters")) ? p : null;
      } catch(final IllegalArgumentException ex) {
        return null;
      }
    }
    return null;
  }

  public static Path nativeDir(final Path files, final StudioNativeProfiles.Profile p) {
    final var fieldMeta = StudioNativeFieldProfiles.metaOf(p.id());
    if(fieldMeta != null) {
      return files.resolve(fieldMeta.archive());
    }
    return files.resolve("characters").resolve(p.id()).resolve("models").resolve("combat");
  }

  public static Path modelPath(final Path files, final StudioNativeProfiles.Profile p) {
    final var fieldMeta = StudioNativeFieldProfiles.metaOf(p.id());
    if(fieldMeta != null) {
      return files.resolve(p.nativeFile());
    }
    return nativeDir(files, p).resolve("32");
  }

  // ---- calibration specs ---------------------------------------------------------------------------------------------------------------------------------------------

  private static List<Spec> specs;

  public static synchronized List<Spec> specs() {
    if(specs == null) {
      try(InputStream in = StudioNativeReference.class.getResourceAsStream(CALIBRATION_RESOURCE)) {
        if(in == null) {
          throw new IllegalStateException("Missing resource " + CALIBRATION_RESOURCE);
        }
        final JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        final List<Spec> out = new ArrayList<>();
        for(final JsonElement e : root.getAsJsonArray("characters")) {
          final JsonObject o = e.getAsJsonObject();
          final JsonArray hp = o.getAsJsonArray("height_parts");
          final int[] parts = new int[hp.size()];
          for(int i = 0; i < parts.length; i++) {
            parts[i] = hp.get(i).getAsInt();
          }
          final List<String> clips = new ArrayList<>();
          o.getAsJsonArray("clips").forEach(c -> clips.add(c.getAsString()));
          out.add(new Spec(o.get("id").getAsString(), o.get("axes_mode").getAsString(), parts, List.copyOf(clips), o.get("source_script").getAsString()));
        }
        specs = List.copyOf(out);
      } catch(final IOException e) {
        throw new IllegalStateException(e);
      }
    }
    return specs;
  }

  public static Spec specOf(final String profileId) {
    for(final Spec s : specs()) {
      if(s.id().equals(profileId)) {
        return s;
      }
    }
    return null;
  }

  // ---- loading -------------------------------------------------------------------------------------------------------------------------------------------------------------

  /** Loads and verifies the native battle or standing field model and calibration clips of one profile. */
  public static StudioNativeReference load(final StudioNativeProfiles.Profile profile, final Path filesDir) throws IOException {
    final var fieldMeta = StudioNativeFieldProfiles.metaOf(profile.id());
    if(fieldMeta != null) {
      return loadField(profile, fieldMeta, filesDir);
    }
    final Spec spec = specOf(profile.id());
    if(spec == null) {
      throw new IOException("No calibration specification for " + profile.id());
    }
    final Path dir = nativeDir(filesDir, profile);
    final Path modelFile = dir.resolve("32");
    if(!Files.isRegularFile(modelFile)) {
      throw new IOException("The native battle model of " + profile.displayName() + " was not found at " + modelFile + ". Point the Studio at the extracted game files (-Dposestudio.gameFiles).");
    }
    final byte[] bytes = Files.readAllBytes(modelFile);
    final String sha = StudioCharacterGlb.sha256(bytes);
    if(!sha.equals(profile.nativeSha256())) {
      throw new IOException("The native battle model of " + profile.displayName() + " is not the one this profile was made for (SHA-256 " + sha.substring(0, 12) + " instead of " + profile.nativeSha256().substring(0, 12) + "). Calibration refused.");
    }
    final double[][][] verts = readModelVertices(bytes);
    if(verts.length != profile.nativeParts()) {
      throw new IOException("The native model has " + verts.length + " parts, the profile expects " + profile.nativeParts() + ".");
    }
    final String fp = fingerprint(verts);
    if(!fp.equals(profile.nativeFingerprint())) {
      throw new IOException("The native model's vertex fingerprint differs from the profile; calibration refused.");
    }
    final StudioNativeReference ref = new StudioNativeReference(profile, spec, filesDir, verts, sha, fp);
    for(final String c : spec.clips()) {
      final NativeClip clip = readClip(dir.resolve(c), profile.nativeParts());
      clip.name = "combat/" + c;
      ref.calibrationClips.add(clip);
    }
    return ref;
  }

  private static StudioNativeReference loadField(final StudioNativeProfiles.Profile profile, final StudioNativeFieldProfiles.FieldMeta meta, final Path filesDir) throws IOException {
    final NativeResourceFiles resources = new NativeResourceFiles(filesDir);
    final Path modelFile = resources.path(profile.nativeFile());
    if(!Files.isRegularFile(modelFile)) {
      throw new IOException("The native field model of " + profile.displayName() + " was not found at " + modelFile + ". Point the Studio at the extracted game files (-Dposestudio.gameFiles).");
    }
    final byte[] bytes = resources.read(profile.nativeFile());
    final String sha = StudioCharacterGlb.sha256(bytes);
    if(!sha.equals(profile.nativeSha256())) {
      throw new IOException("The native field model of " + profile.displayName() + " is not the one this profile was made for (SHA-256 " + sha.substring(0, 12) + " instead of " + profile.nativeSha256().substring(0, 12) + "). Calibration refused.");
    }
    final double[][][] verts = readModelVertices(bytes);
    if(verts.length != profile.nativeParts()) {
      throw new IOException("The native model has " + verts.length + " parts, the profile expects " + profile.nativeParts() + ".");
    }
    final String fp = fingerprint(verts);
    if(!fp.equals(profile.nativeFingerprint())) {
      throw new IOException("The native model's vertex fingerprint differs from the profile; calibration refused.");
    }
    final List<NativeClip> clips = fieldCalibrationClips(resources, meta.archive(), meta.firstAnimationMember(), meta.animationSlots(), profile.nativeParts());
    if(clips.isEmpty()) {
      throw new IOException("No native field animation of " + profile.displayName() + " has " + profile.nativeParts() + " parts.");
    }
    final List<String> clipLocators = clips.stream().map(clip -> clip.name).toList();
    final Spec fieldSpec = new Spec(profile.id(), meta.axesMode(), meta.heightParts(), List.copyOf(clipLocators), meta.archive());
    final StudioNativeReference ref = new StudioNativeReference(profile, fieldSpec, filesDir, verts, sha, fp);
    ref.calibrationClips.addAll(clips);
    return ref;
  }

  /**
   * The clips a field form is calibrated from, one per distinct member, each with the slot and member it came from.
   * Banks are shared by the party: an unused slot aliases another character's animation, which can have the same part count, so only members inside the form's own
   * animation range are used. A blank slot is unused; a slot naming a missing file is an error, as is a malformed clip of the form's own.
   */
  static List<NativeClip> fieldCalibrationClips(final NativeResourceFiles resources, final String archive, final int first, final int slots, final int parts) throws IOException {
    final var members = resources.memberMap(archive);
    final java.util.Set<String> seen = new java.util.HashSet<>();
    final List<NativeClip> clips = new ArrayList<>();
    for(int slot = 0; slot < slots; slot++) {
      final int logical = first + slot;
      if(NativeResourceFiles.blank(members, logical)) {
        continue;
      }
      final String member = resources.member(archive, members, logical);
      if(member == null) {
        throw new IOException("Missing native field animation slot " + slot + " (member " + logical + ") in " + archive);
      }
      if(!ownMember(member, first, slots) || !seen.add(member)) {
        continue;
      }
      final NativeClip clip = readClip(resources.path(member), 0);
      if(clip.partCount != parts) {
        continue;
      }
      clip.name = member;
      clip.slot = slot;
      clip.member = memberIndex(member);
      clips.add(clip);
    }
    return clips;
  }

  private static int memberIndex(final String locator) {
    return Integer.parseInt(locator.substring(locator.lastIndexOf('/') + 1));
  }

  /** True when the resolved member lies inside the form's own animation range. */
  static boolean ownMember(final String locator, final int first, final int slots) {
    final int index = memberIndex(locator);
    return index >= first && index < first + slots;
  }

  static int u32(final byte[] b, final int o) {
    return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(o);
  }

  /** Vertices of every part of a native TMD battle model ({@code audit_native.model}, vertices only). */
  public static double[][][] readModelVertices(final byte[] b) throws IOException {
    final ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    if(b.length < 16) {
      throw new IOException("The native model file is too small.");
    }
    final int t = bb.getInt(0);
    if(t < 0 || t + 12 > b.length || bb.getInt(t) != 0x41) {
      throw new IOException("The native model has no TMD object table.");
    }
    final int flags = bb.getInt(t + 4);
    final int n = bb.getInt(t + 8);
    if(flags != 0 || n <= 0 || n > 64) {
      throw new IOException("Unsupported native model header.");
    }
    final int base = t + 12;
    final double[][][] out = new double[n][][];
    for(int i = 0; i < n; i++) {
      final int o = base + i * 28;
      if(o + 28 > b.length) {
        throw new IOException("The native model object table is cut short.");
      }
      final int vo = bb.getInt(o);
      final int nv = bb.getInt(o + 4);
      if(nv < 0 || nv > 100000 || (long)base + vo + (long)nv * 8 > b.length || vo < 0) {
        throw new IOException("The native model part " + i + " has vertices outside the file.");
      }
      out[i] = new double[nv][3];
      for(int j = 0; j < nv; j++) {
        for(int c = 0; c < 3; c++) {
          out[i][j][c] = bb.getShort(base + vo + j * 8 + c * 2);
        }
      }
    }
    return out;
  }

  /** SHA-256 of the part vertices as the accepted tools compute it ({@code fingerprint(parts)} in prepare_rig_battle_bind.py). */
  public static String fingerprint(final double[][][] parts) {
    final StringBuilder sb = new StringBuilder();
    for(final double[][] part : parts) {
      for(int j = 0; j < part.length; j++) {
        if(j > 0) {
          sb.append(';');
        }
        sb.append((long)part[j][0]).append(',').append((long)part[j][1]).append(',').append((long)part[j][2]);
      }
      sb.append('|');
    }
    return StudioCharacterGlb.sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** Reads a native animation file (raw or BPE compressed). */
  public static NativeClip readClip(final Path file, final int expectedParts) throws IOException {
    if(!Files.isRegularFile(file)) {
      throw new IOException("The native animation " + file + " was not found.");
    }
    return readClip(file.getFileName().toString(), Files.readAllBytes(file), expectedParts);
  }

  static NativeClip readClip(final String name, final byte[] bytes, final int expectedParts) throws IOException {
    final ClipData data = clipData(bytes, expectedParts);
    final NativeClip c = new NativeClip();
    c.sha256 = data.info.sha256;
    c.bpe = data.info.bpe;
    c.name = name;
    c.partCount = data.info.parts;
    c.totalFrames = data.info.frames;
    final ByteBuffer bb = ByteBuffer.wrap(data.bytes).order(ByteOrder.LITTLE_ENDIAN);
    c.poses = new short[data.info.keys()][c.partCount][6];
    for(int k = 0; k < c.poses.length; k++) {
      for(int p = 0; p < c.partCount; p++) {
        final int o = 16 + (k * c.partCount + p) * 12;
        for(int v = 0; v < 6; v++) {
          c.poses[k][p][v] = bb.getShort(o + v * 2);
        }
      }
    }
    return c;
  }

  static ClipInfo inspectClip(final byte[] bytes, final int expectedParts) throws IOException {
    return clipData(bytes, expectedParts).info;
  }

  private static ClipData clipData(byte[] bytes, final int expectedParts) throws IOException {
    final String sha256 = StudioCharacterGlb.sha256(bytes);
    final boolean bpe = bytes.length >= 8 && u32(bytes, 4) == BPE_MAGIC;
    if(bpe) {
      try {
        bytes = BpeDecoder.decompress(new FileData(bytes), 16 * 1024 * 1024);
      } catch(final RuntimeException ex) {
        throw new IOException("The native animation has invalid BPE data.", ex);
      }
    }
    final ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    if(bytes.length < 16) {
      throw new IOException("The native animation is too small.");
    }
    final int magic = bb.getInt(0);
    if(magic == 0x00424d43 || magic == 0x00424d4c || magic == 0x10 || magic == 0x11) {
      throw new IOException("The native resource uses an unsupported animation format.");
    }
    final int n = bb.getShort(12) & 0xFFFF;
    final int frames = bb.getShort(14) & 0xFFFF;
    final int keys = frames / 2;
    if(n <= 0 || n > 128 || keys <= 0 || (long)keys * n > 262_144 || 16L + (long)keys * n * 12 > bytes.length) {
      throw new IOException("The native animation is damaged (" + n + " parts, " + frames + " frames).");
    }
    if(expectedParts > 0 && n != expectedParts) {
      throw new IOException("The native animation has " + n + " parts but the character model has " + expectedParts + ".");
    }
    return new ClipData(new ClipInfo(sha256, bpe, n, frames), bytes);
  }

  /** Rotation matrix (row-major) of a native part: angles in 1/4096 turn, R = Rz * Ry * Rx ({@code audit_native.rotation}). */
  public static double[] rotation(final short rx, final short ry, final short rz) {
    final double x = rx * (Math.PI * 2) / 4096, y = ry * (Math.PI * 2) / 4096, z = rz * (Math.PI * 2) / 4096;
    final double cx = Math.cos(x), sx = Math.sin(x), cy = Math.cos(y), sy = Math.sin(y), cz = Math.cos(z), sz = Math.sin(z);
    final double[] rzm = {cz, -sz, 0, sz, cz, 0, 0, 0, 1};
    final double[] rym = {cy, 0, sy, 0, 1, 0, -sy, 0, cy};
    final double[] rxm = {1, 0, 0, 0, cx, -sx, 0, sx, cx};
    return Mat3.mul(Mat3.mul(rzm, rym), rxm);
  }

  /** The files folder text for messages. */
  public String describe() {
    return String.format(Locale.ROOT, "%s native battle model (%d parts) from %s", this.profile.displayName(), this.profile.nativeParts(), this.filesDir);
  }
}
