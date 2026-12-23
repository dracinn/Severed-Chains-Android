package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Phase 12B.2: the reusable profile of a calibrated imported character.
 *
 * <p>There is no second source of truth. The skeleton-role mapping stays in {@code mapping.json}, the model facts in {@code import.json}, the calibration numbers and weight-repair choices in
 * {@code calibrated/calibration.json} and the rig manifest, the original-character link in the native character profile. {@code profile.json} only records what those files cannot say about
 * each other: the <b>fingerprints</b> of every one of them at the moment the calibration was made, the calibration, mapper and profile-set versions, and the <b>lineage</b> (series, iteration,
 * predecessor, label) that keeps different iterations of the same character apart. {@link #check} compares those records with what is on disk and in the code now and says whether the
 * calibration can simply be reused or must be done again, and why. Nothing here changes a model, a rig or an animation; recalibration is always an explicit act of the caller.
 */
public final class StudioCharacterProfile {
  public static final String FORMAT = "hd-pose-studio-character-profile";
  public static final int FORMAT_VERSION = 1;
  /** Version of this profile record layout and of the compatibility rules in {@link #check}. */
  public static final String PROFILE_VERSION = "12B.2-1";
  public static final String FILE = "profile.json";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

  private StudioCharacterProfile() { }

  /** Why the stored calibration cannot be reused as it is. */
  public enum Reason {
    NO_PROFILE_RECORD("This calibration was made before profiles existed; it can be adopted without recalibrating when its files still match."),
    CALIBRATION_VERSION("The calibration method has changed since this character was calibrated."),
    MAPPER_VERSION("The skeleton mapper has changed since the roles were saved."),
    NATIVE_PROFILE("The description of the original game character this model replaces has changed."),
    NATIVE_DATA("The original game's battle data is not the data this character was calibrated against (or cannot be found)."),
    SOURCE("The stored model file is not the one the calibration was made from."),
    MAPPING("The saved skeleton mapping was changed after the calibration."),
    RIG_FILES("The calibrated rig files on disk do not match the record of the calibration."),
    PROFILE_FORMAT("The profile record was written by a newer or unknown version.");

    public final String text;

    Reason(final String text) {
      this.text = text;
    }
  }

  public enum Status {
    /** Calibration may be reused: every recorded fingerprint and version matches. */
    CURRENT,
    /** The calibration was made without a profile record, but its version and files match: adopting writes the record, nothing is recalibrated. */
    LEGACY,
    /** The calibration must be done again (the reasons say why); nothing is applied silently. */
    RECALIBRATE,
    /** The intake has no calibrated rig yet. */
    NOT_CALIBRATED,
    /** The intake itself cannot be opened (missing or changed stored model, unreadable files). */
    DAMAGED
  }

  /** The record: fingerprints, versions, preferences and lineage. */
  public static final class Data {
    public String assetId = "";
    public String series = "";
    public int iteration = 1;
    public String label = "";
    public String predecessor = "";
    public String origin = "calibrated";
    public String createdUtc = "";
    public String originalCharacter = "";
    public String nativeProfileIdentity = "";
    public String nativeModelSha256 = "";
    public String nativeFingerprint = "";
    public String sourceFileName = "";
    public String sourceSha256 = "";
    public String mappingFingerprint = "";
    public String rigFingerprint = "";
    public String weightDerivativeSha256 = "";
    public String calibrationVersion = "";
    public String mapperVersion = "";
    public String readerVersion = "";
    public int profileSetVersion;
    public boolean strayCleanup;
    public String repairMode = "OFF";
    public boolean tornSkinRepairApplied;
    public double scale;
    public String profileVersion = PROFILE_VERSION;

    /** The identity of this exact iteration and calibration: id, iteration, source and calibrated payload. */
    public String identity() {
      return this.assetId + "#" + this.iteration + ":" + abbreviate(this.sourceSha256) + ":" + abbreviate(this.rigFingerprint);
    }

    public JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("format", FORMAT);
      o.addProperty("version", FORMAT_VERSION);
      o.addProperty("profile_version", this.profileVersion);
      o.addProperty("identity", this.identity());
      o.addProperty("origin", this.origin);
      o.addProperty("created_utc", this.createdUtc);
      final JsonObject lin = new JsonObject();
      lin.addProperty("asset_id", this.assetId);
      lin.addProperty("series", this.series);
      lin.addProperty("iteration", this.iteration);
      lin.addProperty("label", this.label);
      lin.addProperty("predecessor", this.predecessor);
      o.add("lineage", lin);
      final JsonObject orig = new JsonObject();
      orig.addProperty("character", this.originalCharacter);
      orig.addProperty("native_profile_identity", this.nativeProfileIdentity);
      orig.addProperty("profile_set_version", this.profileSetVersion);
      orig.addProperty("native_model_sha256", this.nativeModelSha256);
      orig.addProperty("native_fingerprint", this.nativeFingerprint);
      o.add("original_character", orig);
      final JsonObject fp = new JsonObject();
      fp.addProperty("source_file_name", this.sourceFileName);
      fp.addProperty("source_sha256", this.sourceSha256);
      fp.addProperty("mapping", this.mappingFingerprint);
      fp.addProperty("rig", this.rigFingerprint);
      fp.addProperty("weight_derivative_sha256", this.weightDerivativeSha256);
      o.add("fingerprints", fp);
      final JsonObject ver = new JsonObject();
      ver.addProperty("calibration", this.calibrationVersion);
      ver.addProperty("mapper", this.mapperVersion);
      ver.addProperty("reader", this.readerVersion);
      o.add("versions", ver);
      final JsonObject pref = new JsonObject();
      pref.addProperty("stray_cleanup", this.strayCleanup);
      pref.addProperty("torn_skin_repair_mode", this.repairMode);
      pref.addProperty("torn_skin_repair_applied", this.tornSkinRepairApplied);
      pref.addProperty("scale", this.scale);
      o.add("calibration_preferences", pref);
      o.addProperty("note", "Fingerprints and lineage only. The mapping, calibration numbers, weight edits and original-character data live in mapping.json, calibrated/ and the bundled native profiles; this record is compared with them, never a copy of them.");
      return o;
    }

    static Data fromJson(final JsonObject o) {
      final Data d = new Data();
      d.profileVersion = str(o, "profile_version");
      d.origin = str(o, "origin");
      d.createdUtc = str(o, "created_utc");
      final JsonObject lin = o.getAsJsonObject("lineage");
      d.assetId = str(lin, "asset_id");
      d.series = str(lin, "series");
      d.iteration = lin.get("iteration").getAsInt();
      d.label = str(lin, "label");
      d.predecessor = str(lin, "predecessor");
      final JsonObject orig = o.getAsJsonObject("original_character");
      d.originalCharacter = str(orig, "character");
      d.nativeProfileIdentity = str(orig, "native_profile_identity");
      d.profileSetVersion = orig.get("profile_set_version").getAsInt();
      d.nativeModelSha256 = str(orig, "native_model_sha256");
      d.nativeFingerprint = str(orig, "native_fingerprint");
      final JsonObject fp = o.getAsJsonObject("fingerprints");
      d.sourceFileName = str(fp, "source_file_name");
      d.sourceSha256 = str(fp, "source_sha256");
      d.mappingFingerprint = str(fp, "mapping");
      d.rigFingerprint = str(fp, "rig");
      d.weightDerivativeSha256 = str(fp, "weight_derivative_sha256");
      final JsonObject ver = o.getAsJsonObject("versions");
      d.calibrationVersion = str(ver, "calibration");
      d.mapperVersion = str(ver, "mapper");
      d.readerVersion = str(ver, "reader");
      final JsonObject pref = o.getAsJsonObject("calibration_preferences");
      d.strayCleanup = pref.get("stray_cleanup").getAsBoolean();
      d.repairMode = str(pref, "torn_skin_repair_mode");
      d.tornSkinRepairApplied = pref.get("torn_skin_repair_applied").getAsBoolean();
      d.scale = pref.get("scale").getAsDouble();
      return d;
    }
  }

  /** The result of comparing a stored profile with the files and the code as they are now. */
  public record Check(Status status, List<Reason> reasons, List<String> messages, Data recorded, Data current) {
    public boolean reusable() {
      return this.status == Status.CURRENT || this.status == Status.LEGACY;
    }

    /** One plain sentence for the user. */
    public String plain() {
      return switch(this.status) {
        case CURRENT -> "This character's calibration is up to date and is reused as it is.";
        case LEGACY -> "This character was calibrated before profiles existed. Its files match, so it can be reused without recalibrating.";
        case NOT_CALIBRATED -> "Calibration is missing. Calibrate this saved character to open its native animation preview.";
        case DAMAGED -> "This character's saved files cannot be used: " + String.join(" ", this.messages);
        case RECALIBRATE -> "Calibration is out of date. This character must be calibrated again before opening. " + String.join(" ", this.reasons.stream().map(r -> r.text).toList());
      };
    }
  }

  // ---- fingerprints --------------------------------------------------------------------------------------------------------------------------------------------------

  static String str(final JsonObject o, final String key) {
    return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
  }

  static String abbreviate(final String sha) {
    return sha == null || sha.length() < 12 ? (sha == null ? "" : sha) : sha.substring(0, 12);
  }

  /** The identity of a calibrated payload from its manifest: the file hashes, the weight derivative hash and the calibration version. Never reads the payload files themselves. */
  public static String rigFingerprintOf(final JsonObject manifest) {
    final TreeMap<String, String> files = new TreeMap<>();
    if(manifest.has("files") && manifest.get("files").isJsonObject()) {
      for(final Map.Entry<String, JsonElement> e : manifest.getAsJsonObject("files").entrySet()) {
        files.put(e.getKey(), e.getValue().getAsString());
      }
    }
    final StringBuilder sb = new StringBuilder("rig-v1;");
    files.forEach((k, v) -> sb.append(k).append('=').append(v).append(';'));
    sb.append("wd=").append(str(manifest, "weight_derivative_sha256")).append(";cal=").append(str(manifest, "calibration_version")).append(";src=").append(str(manifest, "source_sha256")).append(';');
    return StudioCharacterGlb.sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** Fingerprint of the saved skeleton-role mapping and the decisions that produced it (read from {@code mapping.json}). */
  public static String mappingFingerprint(final Path intakeDir) throws IOException {
    final JsonObject map = JsonParser.parseString(Files.readString(intakeDir.resolve(StudioCharacterIntake.MAPPING_JSON), StandardCharsets.UTF_8)).getAsJsonObject();
    final StringBuilder sb = new StringBuilder("mapping-v1;mapper=").append(str(map, "mapper_version")).append(';');
    for(final JsonElement e : map.getAsJsonArray("joints")) {
      final JsonObject j = e.getAsJsonObject();
      sb.append(j.get("index").getAsInt()).append('|').append(str(j, "name")).append('|').append(j.get("role").getAsInt()).append(';');
    }
    final JsonObject res = map.getAsJsonObject("resolutions");
    final TreeMap<String, Integer> assigned = new TreeMap<>();
    for(final Map.Entry<String, JsonElement> e : res.getAsJsonObject("assigned_roles").entrySet()) {
      assigned.put(e.getKey(), e.getValue().getAsInt());
    }
    assigned.forEach((k, v) -> sb.append("assign:").append(k).append('=').append(v).append(';'));
    final TreeSet<String> confirmed = new TreeSet<>();
    for(final JsonElement e : res.getAsJsonArray("confirmed")) {
      confirmed.add(e.getAsString());
    }
    confirmed.forEach(c -> sb.append("confirm:").append(c).append(';'));
    return StudioCharacterGlb.sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  /** The files named in the rig manifest that no longer match their recorded hash (empty when the payload is intact). */
  public static List<String> changedRigFiles(final Path rigDir) throws IOException {
    final List<String> bad = new ArrayList<>();
    final JsonObject man = JsonParser.parseString(Files.readString(rigDir.resolve("manifest.json"), StandardCharsets.UTF_8)).getAsJsonObject();
    for(final Map.Entry<String, JsonElement> e : man.getAsJsonObject("files").entrySet()) {
      final Path f = rigDir.resolve(e.getKey());
      if(e.getKey().contains("/") || e.getKey().contains("\\") || !Files.isRegularFile(f) || !StudioCharacterGlb.sha256(Files.readAllBytes(f)).equals(e.getValue().getAsString())) {
        bad.add(e.getKey());
      }
    }
    final Path wd = rigDir.resolve("weight-derivative.json");
    final String wdRecorded = str(man, "weight_derivative_sha256");
    if(!wdRecorded.isEmpty() && (!Files.isRegularFile(wd) || !StudioCharacterGlb.sha256(Files.readAllBytes(wd)).equals(wdRecorded))) {
      bad.add("weight-derivative.json");
    }
    return bad;
  }

  // ---- compute, record, read -----------------------------------------------------------------------------------------------------------------------------------------

  /** Builds the record of the calibration as it is on disk now (lineage fields are filled by the caller). */
  static Data compute(final StudioCharacterIntake.Intake in) throws IOException {
    return compute(in, in.dir.resolve("calibrated"));
  }

  private static Data compute(final StudioCharacterIntake.Intake in, final Path calibration) throws IOException {
    final Path rigDir = calibration.resolve(StudioCharacterIntake.calibrationDomainDir(in.profileId)).resolve("rig");
    final JsonObject man = JsonParser.parseString(Files.readString(rigDir.resolve("manifest.json"), StandardCharsets.UTF_8)).getAsJsonObject();
    final JsonObject imp = JsonParser.parseString(Files.readString(in.dir.resolve(StudioCharacterIntake.IMPORT_JSON), StandardCharsets.UTF_8)).getAsJsonObject();
    final JsonObject np = imp.getAsJsonObject("native_profile");
    final JsonObject cal = JsonParser.parseString(Files.readString(calibration.resolve("calibration.json"), StandardCharsets.UTF_8)).getAsJsonObject();
    final Data d = new Data();
    d.assetId = in.id;
    d.series = StudioCharacterIntake.slug(in.sourceFileName);
    d.createdUtc = Instant.now().toString();
    d.originalCharacter = in.profileId;
    d.nativeProfileIdentity = in.profileIdentity;
    d.profileSetVersion = np.has("profile_set_version") ? np.get("profile_set_version").getAsInt() : StudioNativeProfiles.VERSION;
    d.nativeModelSha256 = str(np, "native_sha256");
    d.nativeFingerprint = str(np, "native_fingerprint");
    d.sourceFileName = in.sourceFileName;
    d.sourceSha256 = in.sourceSha256;
    d.mappingFingerprint = mappingFingerprint(in.dir);
    d.rigFingerprint = rigFingerprintOf(man);
    d.weightDerivativeSha256 = str(man, "weight_derivative_sha256");
    d.calibrationVersion = str(man, "calibration_version");
    d.mapperVersion = str(imp, "mapper_version");
    d.readerVersion = str(imp, "reader_version");
    d.strayCleanup = cal.has("stray_cleanup") && cal.get("stray_cleanup").getAsBoolean();
    d.repairMode = cal.has("repair_mode") ? str(cal, "repair_mode") : "OFF";
    d.tornSkinRepairApplied = cal.has("repair_applied") && cal.get("repair_applied").getAsBoolean();
    d.scale = cal.has("scale") ? cal.get("scale").getAsDouble() : 0;
    return d;
  }

  public static Data read(final Path intakeDir) throws IOException {
    final Path f = intakeDir.resolve(FILE);
    if(!Files.isRegularFile(f)) {
      return null;
    }
    final JsonObject o;
    try {
      o = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new IOException("profile.json cannot be read: " + e.getMessage(), e);
    }
    if(!FORMAT.equals(str(o, "format")) || !o.has("version") || o.get("version").getAsInt() != FORMAT_VERSION) {
      throw new IOException("profile.json has an unknown format or version.");
    }
    try {
      return Data.fromJson(o);
    } catch(final RuntimeException e) {
      throw new IOException("profile.json is incomplete: " + e.getMessage(), e);
    }
  }

  private static void write(final Path intakeDir, final Data d) throws IOException {
    final Path target = intakeDir.resolve(FILE);
    if(AssetPublication.exists(target)) {
      AssetPublication.requirePlain(target);
    }
    AuthoringFile.replaceAtomically(target, GSON.toJson(d.toJson()).getBytes(StandardCharsets.UTF_8));
  }

  /** The next free iteration number of {@code series} among the intakes in {@code root}. */
  static int nextIteration(final Path root, final String series, final String exceptId) {
    int max = 0;
    for(final Path dir : StudioCharacterIntake.list(root)) {
      try {
        final Data d = read(dir);
        if(d != null && d.series.equals(series) && !d.assetId.equals(exceptId)) {
          max = Math.max(max, d.iteration);
        }
      } catch(final IOException e) {
        // an unreadable neighbour does not take part in the numbering
      }
    }
    return max + 1;
  }

  /**
   * Records the profile of the intake's calibration as it is on disk now. A recalibration keeps the lineage (iteration, label, predecessor) already recorded for this intake; a first record takes the
   * next iteration number of its series. {@code origin} is "calibrated" after a calibration and "adopted" when an earlier calibration is adopted unchanged.
   */
  public static Data record(final Path intakeDir, final String origin) throws IOException {
    return StudioCharacterIntake.withCalibration(intakeDir, calibration -> {
      final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(calibration.getParent());
      if(!in.calibrated) {
        throw new IOException("The intake is not calibrated, so there is no calibration to record.");
      }
      final Data d = prepareRecord(in, calibration, origin);
      write(in.dir, d);
      return d;
    });
  }

  static Data prepareRecord(final StudioCharacterIntake.Intake in, final Path calibration, final String origin) throws IOException {
    final Data d = compute(in, calibration);
    d.origin = origin;
    final Data old = read(in.dir);
    if(old != null) {
      d.series = old.series;
      d.iteration = old.iteration;
      d.label = old.label;
      d.predecessor = old.predecessor;
    } else {
      d.iteration = nextIteration(in.dir.getParent(), d.series, in.id);
    }
    return d;
  }

  /** Sets the label and predecessor of an iteration (the predecessor must be another intake of the same folder; it is only recorded, never used to copy anything). */
  public static Data setLineage(final Path intakeDir, final String label, final String predecessorId) throws IOException {
    return StudioCharacterIntake.withCalibration(intakeDir, calibration -> setLineageLocked(calibration.getParent(), label, predecessorId));
  }

  private static Data setLineageLocked(final Path intakeDir, final String label, final String predecessorId) throws IOException {
    final Data d = read(intakeDir);
    if(d == null) {
      throw new IOException("This character has no profile record yet (open or calibrate it first).");
    }
    if(predecessorId != null && !predecessorId.isBlank()) {
      if(predecessorId.equals(d.assetId)) {
        throw new IOException("An iteration cannot be its own predecessor.");
      }
      final Path other = intakeDir.toAbsolutePath().normalize().getParent().resolve(predecessorId);
      if(!StudioCharacterIntake.isIntakeDir(other)) {
        throw new IOException("There is no saved character called " + predecessorId + " next to this one.");
      }
    }
    d.label = label == null ? "" : label.trim();
    d.predecessor = predecessorId == null ? "" : predecessorId.trim();
    write(intakeDir.toAbsolutePath().normalize(), d);
    return d;
  }

  /** All recorded iterations of {@code series} in {@code root}, oldest iteration first. */
  public static List<Data> iterations(final Path root, final String series) {
    final List<Data> out = new ArrayList<>();
    for(final Path dir : StudioCharacterIntake.list(root)) {
      try {
        final Data d = read(dir);
        if(d != null && d.series.equals(series)) {
          out.add(d);
        }
      } catch(final IOException e) {
        // skipped
      }
    }
    out.sort(java.util.Comparator.comparingInt((Data d) -> d.iteration).thenComparing(d -> d.assetId));
    return out;
  }

  // ---- compatibility ---------------------------------------------------------------------------------------------------------------------------------------------------

  /**
   * Compares the stored calibration of the intake with the files and the code as they are now. {@code gameFiles} may be null: the original game's data is then not re-verified and
   * {@link Reason#NATIVE_DATA} is not reported. Reads only; never changes anything.
   */
  public static Check check(final Path intakeDir, final Path gameFiles) {
    final StudioCharacterIntake.Intake in;
    try {
      in = StudioCharacterIntake.open(intakeDir);
    } catch(final IOException | RuntimeException e) {
      return new Check(Status.DAMAGED, List.of(), List.of(String.valueOf(e.getMessage())), null, null);
    }
    if(!in.calibrated) {
      return new Check(Status.NOT_CALIBRATED, List.of(), List.of(), null, null);
    }
    final List<Reason> reasons = new ArrayList<>();
    final List<String> msgs = new ArrayList<>();
    final Data recorded;
    final Data current;
    try {
      recorded = read(in.dir);
      current = compute(in);
    } catch(final IOException | RuntimeException e) {
      reasons.add(Reason.PROFILE_FORMAT);
      msgs.add(String.valueOf(e.getMessage()));
      return new Check(Status.RECALIBRATE, reasons, msgs, null, null);
    }
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(in.dir);
    try {
      final List<String> bad = changedRigFiles(rigDir);
      if(!bad.isEmpty()) {
        reasons.add(Reason.RIG_FILES);
        msgs.add("Changed or missing: " + String.join(", ", bad) + ".");
      }
    } catch(final IOException | RuntimeException e) {
      reasons.add(Reason.RIG_FILES);
      msgs.add(String.valueOf(e.getMessage()));
    }
    if(!StudioCharacterCalibration.VERSION.equals(current.calibrationVersion)) {
      reasons.add(Reason.CALIBRATION_VERSION);
      msgs.add("Calibrated by " + current.calibrationVersion + ", the Studio now uses " + StudioCharacterCalibration.VERSION + ".");
    }
    if(!StudioCharacterMapper.MAPPER_VERSION.equals(current.mapperVersion)) {
      reasons.add(Reason.MAPPER_VERSION);
      msgs.add("Roles saved with mapper " + current.mapperVersion + ", the Studio now uses " + StudioCharacterMapper.MAPPER_VERSION + ".");
    }
    final StudioNativeProfiles.Profile np = StudioNativeProfiles.byId(in.profileId);
    if(np == null || !np.identity().equals(current.nativeProfileIdentity)) {
      reasons.add(Reason.NATIVE_PROFILE);
      msgs.add(np == null ? "The original character " + in.profileId + " is no longer a supported target." : "Recorded " + current.nativeProfileIdentity + ", now " + np.identity() + ".");
    }
    if(gameFiles != null && np != null) {
      try {
        StudioNativeReference.load(np, gameFiles);
      } catch(final IOException | RuntimeException e) {
        reasons.add(Reason.NATIVE_DATA);
        msgs.add(String.valueOf(e.getMessage()));
      }
    }
    if(recorded == null) {
      if(reasons.isEmpty()) {
        return new Check(Status.LEGACY, List.of(Reason.NO_PROFILE_RECORD), List.of(Reason.NO_PROFILE_RECORD.text), null, current);
      }
      return new Check(Status.RECALIBRATE, reasons, msgs, null, current);
    }
    if(!PROFILE_VERSION.equals(recorded.profileVersion)) {
      reasons.add(Reason.PROFILE_FORMAT);
      msgs.add("Profile record " + recorded.profileVersion + ", the Studio now reads " + PROFILE_VERSION + ".");
    }
    if(!recorded.sourceSha256.equals(current.sourceSha256)) {
      reasons.add(Reason.SOURCE);
      msgs.add("Calibrated from " + abbreviate(recorded.sourceSha256) + ", the stored model is " + abbreviate(current.sourceSha256) + ".");
    }
    if(!recorded.mappingFingerprint.equals(current.mappingFingerprint)) {
      reasons.add(Reason.MAPPING);
      msgs.add("The skeleton mapping now has fingerprint " + abbreviate(current.mappingFingerprint) + ", it was " + abbreviate(recorded.mappingFingerprint) + " at calibration.");
    }
    if(!recorded.rigFingerprint.equals(current.rigFingerprint) && !reasons.contains(Reason.RIG_FILES)) {
      reasons.add(Reason.RIG_FILES);
      msgs.add("The calibrated rig is " + abbreviate(current.rigFingerprint) + ", the profile recorded " + abbreviate(recorded.rigFingerprint) + ".");
    }
    if(!recorded.nativeProfileIdentity.equals(current.nativeProfileIdentity) && !reasons.contains(Reason.NATIVE_PROFILE)) {
      reasons.add(Reason.NATIVE_PROFILE);
      msgs.add("The original character link changed since calibration.");
    }
    if(!recorded.nativeModelSha256.equals(current.nativeModelSha256) && !reasons.contains(Reason.NATIVE_DATA)) {
      reasons.add(Reason.NATIVE_DATA);
      msgs.add("The original game model hash changed since calibration.");
    }
    return new Check(reasons.isEmpty() ? Status.CURRENT : Status.RECALIBRATE, reasons, msgs, recorded, current);
  }

  /** What opening a saved character has to do first. */
  public enum OpenAction {
    /** The calibration is current: open it as it is, nothing is recalibrated. */
    OPEN,
    /** A valid calibration from before profiles: write its record, then open it; nothing is recalibrated. */
    ADOPT_AND_OPEN,
    /** The calibration is stale or incompatible: it is not applied until the user explicitly recalibrates. */
    RECALIBRATE_FIRST,
    /** Saved but never calibrated. */
    CALIBRATE_FIRST,
    /** Damaged: nothing can be opened. */
    CANNOT_OPEN
  }

  public record OpenPlan(OpenAction action, Check check) { }

  /** The decision behind File &gt; Open Imported Character (the window only asks and acts on it). */
  public static OpenPlan planOpen(final Path intakeDir, final Path gameFiles) {
    final Check c = check(intakeDir, gameFiles);
    return new OpenPlan(switch(c.status()) {
      case CURRENT -> OpenAction.OPEN;
      case LEGACY -> OpenAction.ADOPT_AND_OPEN;
      case RECALIBRATE -> OpenAction.RECALIBRATE_FIRST;
      case NOT_CALIBRATED -> OpenAction.CALIBRATE_FIRST;
      case DAMAGED -> OpenAction.CANNOT_OPEN;
    }, c);
  }

  /** Writes the missing record of a valid pre-12B.2 calibration (status {@link Status#LEGACY}). Refused for anything else; recalibration is never done here. */
  public static Data adopt(final Path intakeDir, final Path gameFiles) throws IOException {
    final Check c = check(intakeDir, gameFiles);
    if(c.status() != Status.LEGACY) {
      throw new IOException("Only a valid calibration without a profile record can be adopted (status is " + c.status() + "). " + c.plain());
    }
    return record(intakeDir, "adopted");
  }

  /**
   * Recalibrates with the preferences recorded in the profile (or the calibration summary): the explicit action after {@link Status#RECALIBRATE}. The new calibration replaces the old rig;
   * corrections made for the old rig stop applying (their rig fingerprint no longer matches) and earlier diagnostic reports are kept as history for the old calibration. When only the skin weights
   * differ, animation links and files are taken over ({@link StudioClipCarryOver}).
   */
  public static StudioCharacterIntake.Calibrated recalibrate(final Path intakeDir, final Path gameFiles) throws IOException {
    return recalibrate(intakeDir, gameFiles, StudioCharacterIntake.calibrationRevision(intakeDir));
  }

  static final String RECALIBRATION_WARNING = "Animations and corrections saved for the current calibration will not apply to the new one, in Studio or in the game. They are not deleted: "
    + "the current calibration is kept in this character’s calibration-history folder, so those projects still open on it.";

  static StudioCharacterIntake.Calibrated recalibrate(final Path intakeDir, final Path gameFiles, final String revision) throws IOException {
    final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
    final Data old = read(in.dir);
    final boolean stray = old != null ? old.strayCleanup : in.strayCleanup;
    // M5-F.2C: the skin is kept as exported unless a repair was recorded
    final String mode = old != null && old.repairMode != null && !old.repairMode.isEmpty() ? old.repairMode : "OFF";
    return StudioCharacterIntake.calibrate(in.dir, gameFiles,
      new StudioCharacterCalibration.Options(stray, StudioCharacterCalibration.RepairMode.valueOf(mode), in.normalizeWeights), true, revision);
  }

  /**
   * M5-F.2C: switches the optional torn-skin repair of a calibrated character on or off and recalibrates with every other choice kept. Off rebuilds the rig from the source model's own skin
   * weights, so the repair is fully reversible; the source GLB is never touched. Animation links are taken over; corrections made for the previous rig stop applying, as for any recalibration.
   */
  public static StudioCharacterIntake.Calibrated setRepair(final Path intakeDir, final Path gameFiles, final StudioCharacterCalibration.RepairMode mode) throws IOException {
    final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
    final Data old = read(in.dir);
    final boolean stray = old != null ? old.strayCleanup : in.strayCleanup;
    return StudioCharacterIntake.calibrate(in.dir, gameFiles, new StudioCharacterCalibration.Options(stray, mode, in.normalizeWeights), true, StudioCharacterIntake.calibrationRevision(in.dir));
  }

  /** A JSON array of the reason codes (diagnostic reports and logs). */
  public static JsonArray reasonCodes(final Check c) {
    final JsonArray a = new JsonArray();
    c.reasons().forEach(r -> a.add(r.name()));
    return a;
  }
}
