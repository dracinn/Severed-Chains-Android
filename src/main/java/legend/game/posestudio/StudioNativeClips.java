package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.types.Keyframe0c;
import legend.game.unpacker.FileData;
import org.joml.Matrix3f;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Phase 12B.1: the ORIGINAL game's native battle animations played on a calibrated imported character, with nothing authored by hand. A native clip is read from the game files, every key is
 * pushed through the calibration of the rig (native part rotation times the joint's rotation basis, then the rig's own bone frames) and written as an ordinary {@code hd-pose-studio-clip} with the
 * same layout the engine exporter ({@code ExportBattleAnimation}, V3 path) writes, so the existing timeline, playback and editing tools work on it unchanged. Timing is the native timing (15 fps,
 * two frames per key); bone lengths are the imported model's own. Animations that are embedded in the imported GLB are never read.
 *
 * <p>Clips are generated on demand into the calibrated folder; the game files are only read.
 */
public final class StudioNativeClips {
  public static final String ADDITIONS_RESOURCE = "/hdposestudio/native-battle-additions-v1.json";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final List<Integer> COMMON_SLOTS = List.of(0, 1, 5, 10, 11, 14, 29);
  private static final List<Integer> FIELD_COMMON_SLOTS = List.of(0, 1, 2);
  /** Marker carried in {@link ClipSpec#additionId()} by clips of the sword-equipped field form (SECT/DRGN21.BIN/725/66, animations from member 67). */
  public static final String FIELD_SWORD_FORM = "field-sword-form";
  /** DRGN0 archives of the normal-form bow attacks. */
  private static final java.util.Map<String, String> BOW_ATTACKS = java.util.Map.of("shana", "4047", "miranda", "4095");

  /**
   * One clip the user can pick. {@code form} and {@code content} are set for the whole-game field motions: the field family form that plays the motion and the SHA-256 of its animation file.
   */
  public record ClipSpec(String label, String type, Path file, String additionId, int slot, String drgnDir, String form, String content) {
    public ClipSpec(final String label, final String type, final Path file, final String additionId, final int slot, final String drgnDir) {
      this(label, type, file, additionId, slot, drgnDir, "", "");
    }

    boolean isLibraryMotion() {
      return !this.content.isEmpty();
    }

    /** The field family form this clip is played by; empty for battle clips. */
    String formId() {
      if(!this.form.isEmpty()) {
        return this.form;
      }
      return !this.isField() ? "" : this.isSwordForm() ? "sword" : "standing";
    }

    private boolean isField() {
      return this.drgnDir.startsWith("SECT/");
    }

    boolean isSwordForm() {
      return this.isField() && FIELD_SWORD_FORM.equals(this.additionId);
    }

    String group() {
      if(this.isLibraryMotion()) {
        return "Field model · " + StudioFieldLibrary.label(this.form);
      }
      if(this.isSwordForm()) {
        return "Sword-equipped field animations";
      }
      if(this.isField()) {
        return FIELD_COMMON_SLOTS.contains(this.slot) ? "Common field animations" : "Other native field animations";
      }
      if(!this.additionId.isBlank()) {
        return "Additions · " + this.label.substring(0, this.label.lastIndexOf(" (Addition clip"));
      }
      if(this.drgnDir.startsWith("DRGN0.BIN/")) {
        return "Bow attack animations";
      }
      return COMMON_SLOTS.contains(this.slot) ? "Common battle animations" : "Other native animations";
    }

    String resource() {
      if(this.isLibraryMotion()) {
        return this.drgnDir + "/" + this.file.getFileName();
      }
      if(this.isSwordForm()) {
        return this.drgnDir + "/" + (this.slot + 67);
      }
      if(this.isField()) {
        return this.drgnDir + "/" + (this.slot + 1);
      }
      return (this.drgnDir.isBlank() ? "combat" : this.drgnDir) + "/" + this.slot;
    }

    boolean isAlias() {
      if(this.isLibraryMotion()) {
        return false;
      }
      final int expectedMember = this.isSwordForm() ? this.slot + 67 : this.isField() ? this.slot + 1 : this.slot;
      return !Integer.toString(expectedMember).equals(this.file.getFileName().toString());
    }
  }

  private StudioNativeClips() { }

  // ---- catalogue ----------------------------------------------------------------------------------------------------------------------------------------------------

  /** The field family form a clip is played by, or null for battle clips and characters without a family. */
  static legend.game.combat.hd.FieldFamilyCatalog.Form formOf(final ClipSpec spec, final StudioNativeProfiles.Profile profile) {
    final var family = profile == null ? null : legend.game.combat.hd.FieldFamilyCatalog.forCharacter(profile.id());
    return family == null ? null : family.form(spec.formId());
  }

  /** Number of native parts the clip's animation file animates. */
  static int nativeParts(final ClipSpec spec, final StudioNativeProfiles.Profile profile) {
    final var form = formOf(spec, profile);
    return form == null ? profile.nativeParts() : form.parts();
  }

  /** The form's model in the user's game files, after checking that it is the qualified retail model. */
  static Path verifiedFormModel(final StudioNativeProfiles.Profile profile, final legend.game.combat.hd.FieldFamilyCatalog.Form form, final Path files) throws IOException {
    final var family = legend.game.combat.hd.FieldFamilyCatalog.forCharacter(profile.id());
    if(family.swordFormId().equals(form.id()) && StudioNativeFieldProfiles.swordFormOf(profile.id()) != null) {
      StudioNativeFieldProfiles.verifySwordForm(profile.id(), files);
    }
    final Path model = new NativeResourceFiles(files).path(form.model());
    final byte[] bytes = Files.readAllBytes(model);
    if(!form.modelSha256().equals(StudioCharacterGlb.sha256(bytes))) {
      throw new IOException("The native " + StudioFieldLibrary.label(form.id()) + " model is not the qualified retail model (SHA-256 differs).");
    }
    final double[][][] vertices = StudioNativeReference.readModelVertices(bytes);
    if(vertices.length != form.parts() || !form.fingerprint().equals(StudioNativeReference.fingerprint(vertices))) {
      throw new IOException("The native " + StudioFieldLibrary.label(form.id()) + " model's vertex fingerprint differs from the field family.");
    }
    return model;
  }

  /** The standard battle clips of the character's own model folder (idle first) and the retail Addition clips whose files match the character model, or standing field clips for field profiles. */
  public static List<ClipSpec> available(final StudioNativeProfiles.Profile profile, final Path files) {
    final List<ClipSpec> out = new ArrayList<>();
    if(profile == null || files == null) {
      return out;
    }
    final var fieldMeta = StudioNativeFieldProfiles.metaOf(profile.id());
    if(fieldMeta != null) {
      return availableField(profile, fieldMeta, files);
    }
    final Path dir = StudioNativeReference.nativeDir(files, profile);
    if("dart".equals(profile.id())) {
      try {
        verifyModel(dir.resolve("32"), profile);
      } catch(final IOException unavailable) {
        return out;
      }
    }
    for(final int slot : COMMON_SLOTS) {
      final Path f = dir.resolve(Integer.toString(slot));
      if(matches(f, profile.nativeParts())) {
        out.add(new ClipSpec(slot == 0 ? "Idle (combat clip 0)" : "Standard battle clip " + slot, slot == 0 ? "idle" : "standard", f, "", slot, ""));
      }
    }
    for(final ClipSpec addition : additionCatalogue(profile, files)) {
      if(matches(addition.file(), profile.nativeParts())) {
        out.add(addition);
      }
    }
    // Shana and Miranda have no Additions: their shooting animations are one separate archive each (ShanaTemplate / MirandaTemplate).
    final String bowAttack = BOW_ATTACKS.get(profile.id());
    if(bowAttack != null) {
      for(int slot = 0; slot < 64; slot++) {
        final Path f = files.resolve("SECT").resolve("DRGN0.BIN").resolve(bowAttack).resolve(Integer.toString(slot));
        if(Files.isRegularFile(f) && matches(f, profile.nativeParts())) {
          out.add(new ClipSpec("Bow attack clip " + slot, "attack", f, "", slot, "DRGN0.BIN/" + bowAttack));
        }
      }
    }
    if(legend.game.combat.hd.BattleCharacters.byId(profile.id()) != null) {
      try {
        final var resources = new NativeResourceFiles(files);
        final String bank = "characters/" + profile.id() + "/models/combat";
        final var members = resources.memberMap(bank);
        // The normal combat bank's animation slots precede model member 32.
        for(int slot = 0; slot < 32; slot++) {
          if(COMMON_SLOTS.contains(slot)) {
            continue;
          }
          final String member = resources.member(bank, members, slot);
          if(member != null) {
            final Path file = resources.path(member);
            if(matches(file, profile.nativeParts())) {
              final String label = "Native battle clip " + slot
                + (file.getFileName().toString().equals(Integer.toString(slot)) ? "" : " (alias of combat/" + file.getFileName() + ")");
              out.add(new ClipSpec(label, "standard", file, "", slot, ""));
            }
          }
        }
      } catch(final IOException unavailable) {
        // The directly verified common and Addition members remain available.
      }
    }
    return out;
  }

  /** Every Addition clip the catalogue names for this character, whether or not its file is present or usable (so that what is left out can be recorded). */
  static List<ClipSpec> additionCatalogue(final StudioNativeProfiles.Profile profile, final Path files) {
    final List<ClipSpec> out = new ArrayList<>();
    try(InputStream in = StudioNativeClips.class.getResourceAsStream(ADDITIONS_RESOURCE)) {
      if(in != null) {
        final JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        for(final JsonElement ce : root.getAsJsonArray("characters")) {
          final JsonObject co = ce.getAsJsonObject();
          if(!co.get("id").getAsString().equals(profile.id())) {
            continue;
          }
          for(final JsonElement ae : co.getAsJsonArray("additions")) {
            final JsonObject a = ae.getAsJsonObject();
            final int id = a.get("id").getAsInt();
            final List<Integer> slots = new ArrayList<>();
            if(a.has("slots") && a.get("slots").isJsonArray()) {
              for(final JsonElement se : a.getAsJsonArray("slots")) {
                slots.add(se.getAsInt());
              }
            } else {
              for(int s = 16; s <= 25; s++) {
                slots.add(s);
              }
            }
            for(final int slot : slots) {
              final Path f = files.resolve("SECT").resolve("DRGN0.BIN").resolve(String.valueOf(id)).resolve(String.valueOf(slot));
              out.add(new ClipSpec(a.get("name").getAsString() + " (Addition clip " + slot + ")", "addition_hit", f, a.get("name").getAsString().toLowerCase().replace(' ', '-'), slot, "DRGN0.BIN/" + id));
            }
          }
        }
      }
    } catch(final IOException e) {
      // no Addition catalogue: the standard clips remain
    }
    return out;
  }

  /**
   * {@link #available} plus, for a field character with a field family, every other motion the user's game files give to any of its native models. The entries of {@link #available} are unchanged and come
   * first; a motion they already offer for a form is not listed again.
   */
  static List<ClipSpec> library(final StudioNativeProfiles.Profile profile, final Path files) {
    final List<ClipSpec> out = new ArrayList<>(available(profile, files));
    final var family = profile == null ? null : legend.game.combat.hd.FieldFamilyCatalog.forCharacter(profile.id());
    if(family == null || out.isEmpty()) {
      return out;
    }
    try {
      final java.util.Set<String> listed = new java.util.HashSet<>();
      for(final ClipSpec spec : out) {
        listed.add(spec.formId() + ':' + StudioCharacterGlb.sha256(Files.readAllBytes(spec.file())));
      }
      for(final var motion : StudioFieldLibrary.of(family, files).motions()) {
        if(listed.contains(motion.form() + ':' + motion.sha256())) {
          continue;
        }
        final var use = motion.uses().getFirst();
        final int cuts = motion.cuts().size();
        final String label = StudioFieldLibrary.label(motion.form()) + " · motion " + motion.sha256().substring(0, 8) + " · slot " + use.slot() + " · " + cuts + (cuts == 1 ? " cut" : " cuts");
        out.add(new ClipSpec(label, "field", motion.file(), "", use.slot(), use.bank(), motion.form(), motion.sha256()));
      }
    } catch(final IOException unavailable) {
      StudioFailure.report("index the native field animations", unavailable, new String[] {"gameFiles=" + files});
    }
    return out;
  }

  private static List<ClipSpec> availableField(final StudioNativeProfiles.Profile profile, final StudioNativeFieldProfiles.FieldMeta meta, final Path files) {
    final List<ClipSpec> out = new ArrayList<>();
    try {
      final var resources = new NativeResourceFiles(files);
      verifyModel(resources.path(profile.nativeFile()), profile);
      final String bank = meta.archive();
      final var members = resources.memberMap(bank);
      for(int slot = 0; slot < meta.animationSlots(); slot++) {
        final int logical = meta.firstAnimationMember() + slot;
        final String member = resources.member(bank, members, logical);
        if(member == null) {
          continue;
        }
        final Path file = resources.path(member);
        if(matches(file, profile.nativeParts())) {
          final String physical = file.getFileName().toString();
          final boolean aliased = !Integer.toString(logical).equals(physical);
          final boolean borrowed = !StudioNativeReference.ownMember(member, meta.firstAnimationMember(), meta.animationSlots());
          final String label = clipLabel(slot, aliased, physical, borrowed);
          final String type = slot == 0 ? "idle" : slot == 1 ? "walk" : slot == 2 ? "run" : "field";
          out.add(new ClipSpec(label, type, file, "", slot, bank));
        }
      }
      appendSwordForm(out, profile, resources, bank, members, files);
    } catch(final IOException unavailable) {
      return List.of();
    }
    return out;
  }

  /** A slot that plays another character's animation says so, whatever the slot is called. */
  static String clipLabel(final int slot, final boolean aliased, final String physical, final boolean borrowed) {
    final String name = switch(slot) {
      case 0 -> "Standing Idle";
      case 1 -> "Walk";
      case 2 -> "Run";
      default -> "Field slot " + slot;
    };
    if(slot > 2 && aliased) {
      return name + " (alias of 725/" + physical + (borrowed ? ", another character's clip" : "") + ")";
    }
    return name + (borrowed ? " (another character's clip)" : "");
  }

  /** Lists the sword-equipped form's animations only when the retail sword model and skeleton verify against the standing form. */
  private static void appendSwordForm(final List<ClipSpec> out, final StudioNativeProfiles.Profile profile, final NativeResourceFiles resources, final String bank,
                                      final java.util.Map<Integer, Integer> members, final Path files) throws IOException {
    final var form = StudioNativeFieldProfiles.swordFormOf(profile.id());
    if(form == null) {
      return;
    }
    try {
      StudioNativeFieldProfiles.verifySwordForm(profile.id(), files);
    } catch(final IOException | RuntimeException unavailable) {
      return;
    }
    for(int slot = 0; slot < form.animationSlots(); slot++) {
      final int logical = form.firstAnimationMember() + slot;
      final String member = resources.member(bank, members, logical);
      if(member == null) {
        continue;
      }
      final Path file = resources.path(member);
      if(!matches(file, form.nativeParts())) {
        continue;
      }
      final String physical = file.getFileName().toString();
      final boolean aliased = !Integer.toString(logical).equals(physical);
      // The armed form may reuse the standing form's clips: both are this character's.
      final var standing = StudioNativeFieldProfiles.metaOf(profile.id());
      final boolean borrowed = !StudioNativeReference.ownMember(member, form.firstAnimationMember(), form.animationSlots())
        && !StudioNativeReference.ownMember(member, standing.firstAnimationMember(), standing.animationSlots());
      final String name = clipLabel(slot, aliased, physical, borrowed);
      out.add(new ClipSpec("Sword · " + name, "field", file, FIELD_SWORD_FORM, slot, bank));
    }
  }

  static boolean matches(final Path f, final int parts) {
    try {
      if(!Files.isRegularFile(f)) {
        return false;
      }
      return StudioNativeReference.readClip(f, parts).partCount == parts;
    } catch(final IOException | RuntimeException e) {
      return false;
    }
  }

  private static void verifyModel(final Path model, final StudioNativeProfiles.Profile profile) throws IOException {
    if(!profile.nativeSha256().equals(StudioCharacterGlb.sha256(Files.readAllBytes(model)))) {
      throw new IOException("The extracted native model does not match the calibrated " + profile.displayName() + " battle profile.");
    }
  }

  // ---- conversion ---------------------------------------------------------------------------------------------------------------------------------------------------

  /** Calibration data read back from a rig folder's {@code bind.json}. */
  public record Calibration(int hipsPart, double[] hipsReference, double scale, int[] drivers, double[][] bases, int[] parents) {
    public static Calibration load(final Path rigDir) throws IOException {
      final JsonObject b = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"), StandardCharsets.UTF_8)).getAsJsonObject();
      final int n = b.getAsJsonArray("joint_names").size();
      final int[] drivers = new int[n];
      final int[] parents = new int[n];
      final double[][] bases = new double[n][9];
      for(int j = 0; j < n; j++) {
        drivers[j] = b.getAsJsonArray("native_drivers").get(j).getAsInt();
        parents[j] = b.getAsJsonArray("parents").get(j).getAsInt();
        final JsonArray rows = b.getAsJsonArray("rotation_bases").get(j).getAsJsonArray();
        for(int r = 0; r < 3; r++) {
          for(int c = 0; c < 3; c++) {
            bases[j][r * 3 + c] = rows.get(r).getAsJsonArray().get(c).getAsDouble();
          }
        }
      }
      final JsonArray hr = b.getAsJsonArray("native_hips_reference");
      return new Calibration(b.get("hips_part").getAsInt(), new double[] {hr.get(0).getAsDouble(), hr.get(1).getAsDouble(), hr.get(2).getAsDouble()}, b.get("scale").getAsDouble(), drivers, bases, parents);
    }
  }

  private static double[] frameOf(final StudioRig rig, final int j) {
    final Matrix3f f = rig.frame(j);
    final double[] o = new double[9];
    for(int r = 0; r < 3; r++) {
      for(int c = 0; c < 3; c++) {
        o[r * 3 + c] = f.get(c, r);
      }
    }
    return o;
  }

  /** Euler angles (degrees) of Q = Rx * Ry * Rz, as the exporter computes them. */
  static double[] euler(final double[] q) {
    final double r02 = q[2], r12 = q[5], r22 = q[8], r01 = q[1], r00 = q[0];
    final double y = Math.asin(Math.max(-1, Math.min(1, r02)));
    final double x;
    final double z;
    if(Math.abs(r02) < 0.999999) {
      x = Math.atan2(-r12, r22);
      z = Math.atan2(-r01, r00);
    } else {
      x = Math.atan2(q[7], q[4]);
      z = 0;
    }
    return new double[] {Math.toDegrees(x), Math.toDegrees(y), Math.toDegrees(z)};
  }

  private static float round2(final double v) {
    return Math.round((float)v * 100f) / 100f;
  }

  private static float round4(final double v) {
    return Math.round((float)v * 10000f) / 10000f;
  }

  /** The default corrections the game applies to these animations. Only the joints a correction turns are rewritten. */
  static void applyMotionFixes(final String familyId, final String weapon, final int slot, final StudioRig rig, final int[] parents, final double[][] mapping) {
    final org.joml.Matrix3f[] before = new org.joml.Matrix3f[mapping.length];
    final org.joml.Matrix3f[] after = new org.joml.Matrix3f[mapping.length];
    for(int j = 0; j < mapping.length; j++) {
      before[j] = new org.joml.Matrix3f();
      for(int i = 0; i < 9; i++) {
        before[j].set(i % 3, i / 3, (float)mapping[j][i]);
      }
      after[j] = new org.joml.Matrix3f(before[j]);
    }
    legend.game.combat.hd.FieldMotionFixes.apply(familyId, weapon, slot, rig.names, parents, rig.pivots, after);
    for(int j = 0; j < mapping.length; j++) {
      if(!after[j].equals(before[j])) {
        for(int i = 0; i < 9; i++) {
          mapping[j][i] = after[j].get(i % 3, i / 3);
        }
      }
    }
  }

  /** The Studio clip JSON of one native clip played through the calibration of {@code rigDir} (a rig folder produced by the calibration). */
  public static JsonObject toStudioClip(final Path rigDir, final StudioRig rig, final StudioNativeReference.NativeClip clip, final ClipSpec spec, final String character, final String nativeModelSha,
                                        final Path nativeModelFile) throws IOException {
    final Calibration cal = Calibration.load(rigDir);
    final int n = rig.jointCount;
    if(cal.drivers().length != n) {
      throw new IOException("The calibration and the rig have different joint counts.");
    }
    final int[] order = rig.order();
    final double[][] frames = new double[n][];
    for(int j = 0; j < n; j++) {
      frames[j] = frameOf(rig, j);
    }
    final JsonArray keyframes = new JsonArray();
    final float fps = 15.0f;
    // A form with extra native parts (the ax model) is read through its driver map; the fingerprint below still covers the whole native animation, which is what the game plays.
    final var family = spec != null && spec.isField() ? legend.game.combat.hd.FieldFamilyCatalog.forCharacter(rig.importedNativeCharacter) : null;
    final var form = family == null ? null : family.form(spec.formId());
    for(int k = 0; k < clip.keyCount(); k++) {
      final short[][] nativeKey = clip.poses[k];
      final short[][] key;
      if(form == null || form.driverMap().isEmpty()) {
        key = nativeKey;
      } else {
        key = new short[family.rigParts()][];
        for(int part = 0; part < key.length; part++) {
          key[part] = nativeKey[form.nativePart(part)];
        }
      }
      final double[][] nativeRot = new double[key.length][];
      for(int p = 0; p < key.length; p++) {
        nativeRot[p] = StudioNativeReference.rotation(key[p][0], key[p][1], key[p][2]);
      }
      final double[][] mapping = new double[n][];
      for(int j = 0; j < n; j++) {
        mapping[j] = Mat3.mul(nativeRot[cal.drivers()[j]], cal.bases()[j]);
      }
      if(family != null) {
        applyMotionFixes(family.id(), form == null ? "none" : form.weapon(), spec.slot(), rig, cal.parents(), mapping);
      }
      final JsonObject joints = new JsonObject();
      for(final int j : order) {
        final int p = cal.parents()[j];
        final double[] local = p < 0 ? Mat3.mul(Mat3.diag(1, -1, -1), mapping[j]) : Mat3.mul(Mat3.transpose(mapping[p]), mapping[j]);
        final double[] q = Mat3.mul(Mat3.mul(Mat3.transpose(frames[j]), local), frames[j]);
        final double[] e = euler(q);
        // the exporter compares the float angles with zero before rounding
        if((float)e[0] != 0 || (float)e[1] != 0 || (float)e[2] != 0) {
          final JsonArray a = new JsonArray();
          a.add(round2(e[0]));
          a.add(round2(e[1]));
          a.add(round2(e[2]));
          joints.add(rig.names[j], a);
        }
      }
      final JsonArray root = new JsonArray();
      final short[] hips = key[cal.hipsPart()];
      final double inv = 1.0 / cal.scale();
      root.add(round4((hips[3] - cal.hipsReference()[0]) * inv));
      root.add(round4(-(hips[4] - cal.hipsReference()[1]) * inv));
      root.add(round4(-(hips[5] - cal.hipsReference()[2]) * inv));
      final JsonObject pose = new JsonObject();
      pose.add("joints", joints);
      pose.add("root_offset_m", root);
      final boolean fieldClip = spec != null && spec.isField() || rig.imported && !rig.isBattleRig;
      pose.addProperty("ground", fieldClip);
      final JsonObject kf = new JsonObject();
      kf.addProperty("index", k);
      kf.addProperty("time_s", round4(k / fps));
      kf.add("pose", pose);
      keyframes.add(kf);
    }
    final JsonObject o = new JsonObject();
    o.addProperty("version", 1);
    o.addProperty("format", "hd-pose-studio-clip");
    final boolean isField = spec != null && spec.isField() || rig.imported && !rig.isBattleRig;
    o.addProperty("domain", isField ? "field" : "battle");
    o.addProperty("character", character);
    o.addProperty("source_sha256", rig.sourceSha);
    if(!rig.rigFingerprint.isEmpty()) {
      o.addProperty("rig_fingerprint", rig.rigFingerprint);
    }
    if(!rig.calibrationFingerprint.isEmpty()) {
      o.addProperty(BattleCalibrationFingerprint.KEY, rig.calibrationFingerprint);
    }
    o.addProperty("clip_sha256", clip.sha256);
    o.addProperty("keyframe_fingerprint", fingerprint(clip));
    o.addProperty("native_model_sha256", nativeModelSha);
    o.addProperty("rig_dir", rigDir.toAbsolutePath().normalize().toString());
    if(spec != null) {
      if(!spec.type().isBlank() && !isField) {
        o.addProperty("battle_clip_type", spec.type());
      }
      if(!spec.additionId().isBlank()) {
        o.addProperty("addition_id", spec.additionId());
      }
      if(!spec.drgnDir().isBlank()) {
        o.addProperty("drgn_dir", spec.drgnDir());
      }
      if(spec.slot() >= 0) {
        o.addProperty(isField ? "slot" : "battle_slot", spec.slot());
      }
    }
    o.addProperty("native_anim_file", spec != null ? spec.file().toString() : clip.name);
    if(nativeModelFile != null) {
      o.addProperty("native_model_file", nativeModelFile.toString());
    }
    o.addProperty("bpe_compressed", clip.bpe);
    o.addProperty("total_frames", clip.totalFrames);
    o.addProperty("keyframe_count", clip.keyCount());
    o.addProperty("fps", fps);
    o.addProperty("imported_character", true);
    o.add("keyframes", keyframes);
    return o;
  }

  /** Test hook: when set, clip generation and fingerprinting fail with this error (a missing program file is a LinkageError, not an Exception). */
  static volatile java.util.function.Supplier<Error> faultForTest;

  private static void checkFault() {
    final var fault = faultForTest;
    if(fault != null) {
      throw fault.get();
    }
  }

  /** Same value the engine computes for the decoded keyframes ({@code BattleAnimationCorrection.fingerprint}), so a correction and the clip it was made on stay tied together. */
  public static String fingerprint(final StudioNativeReference.NativeClip clip) {
    checkFault();
    try {
      final MessageDigest h = MessageDigest.getInstance("SHA-256");
      final ByteBuffer head = ByteBuffer.allocate(8);
      head.putInt(clip.keyCount()).putInt(clip.keyCount() == 0 ? 0 : clip.partCount);
      h.update(head.array());
      final ByteBuffer b = ByteBuffer.allocate(24);
      final ByteBuffer raw = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
      for(final short[][] key : clip.poses) {
        for(final short[] part : key) {
          raw.clear();
          for(final short v : part) {
            raw.putShort(v);
          }
          final Keyframe0c kf = new Keyframe0c(new FileData(raw.array()));
          b.clear();
          b.putFloat(kf.rotate_00.x).putFloat(kf.rotate_00.y).putFloat(kf.rotate_00.z).putFloat(kf.translate_06.x).putFloat(kf.translate_06.y).putFloat(kf.translate_06.z);
          h.update(b.array());
        }
      }
      return HexFormat.of().formatHex(h.digest());
    } catch(final java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Writes the clip into {@code clipsDir} (created if needed) and returns the file. */
  public static Path generate(final Path rigDir, final StudioRig rig, final ClipSpec spec, final StudioNativeProfiles.Profile profile, final Path files, final Path clipsDir, final String character) throws IOException {
    checkFault();
    final byte[] bytes = generatedBytes(rigDir, rig, spec, profile, files, character, null);
    Files.createDirectories(clipsDir);
    final Path out = clipsDir.resolve(generatedName(spec, bytes));
    final var existing = AuthoringFile.read(out);
    if(!java.util.Arrays.equals(existing.bytes(), bytes)) {
      AuthoringFile.save(out, existing.revision(), bytes, saved -> StudioClip.parse(rig, new String(saved, StandardCharsets.UTF_8)));
    }
    return out;
  }

  /** The start of a generated clip's file name; the rest is the hash of its content. */
  static String generatedStem(final ClipSpec spec) {
    if(spec.isLibraryMotion()) {
      return "field-" + spec.form() + "-" + spec.content().substring(0, 12) + "-";
    }
    return (spec.additionId().isBlank() ? spec.type() + "-" + spec.slot() : spec.additionId() + "-" + spec.slot()).replaceAll("[^a-z0-9-]", "-") + "-";
  }

  static String generatedName(final ClipSpec spec, final byte[] bytes) {
    return generatedStem(spec) + StudioCharacterGlb.sha256(bytes) + ".anim.json";
  }

  /**
   * The exact content {@link #generate} writes. {@code recordedRigDir} replaces the rig folder named in the clip when the rig is read from somewhere else than where it will live (null: where it
   * is read from).
   */
  static byte[] generatedBytes(final Path rigDir, final StudioRig rig, final ClipSpec spec, final StudioNativeProfiles.Profile profile, final Path files, final String character,
                               final String recordedRigDir) throws IOException {
    final StudioNativeReference.NativeClip clip = StudioNativeReference.readClip(spec.file(), nativeParts(spec, profile));
    Path modelFile = StudioNativeReference.modelPath(files, profile);
    String nativeSha = profile.nativeSha256();
    if("dart".equals(profile.id()) || StudioNativeProfiles.isField(profile)) {
      verifyModel(modelFile, profile);
    }
    final var form = formOf(spec, profile);
    if(spec.isSwordForm() && form == null) {
      throw new IOException("The profile has no sword-equipped field form.");
    }
    if(form != null && !form.modelSha256().equals(nativeSha)) {
      modelFile = verifiedFormModel(profile, form, files);
      nativeSha = form.modelSha256();
    }
    final JsonObject json = toStudioClip(rigDir, rig, clip, spec, character, nativeSha, modelFile);
    if(recordedRigDir != null) {
      json.addProperty("rig_dir", recordedRigDir);
    }
    return GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
  }
}
