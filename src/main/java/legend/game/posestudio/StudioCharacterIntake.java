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
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Phase 12B: the isolated, validated intake of an imported character GLB. It stores the original GLB byte for byte, its SHA-256, the inventory of what was read, the confirmed role mapping, the
 * selected native character profile identity and the validation results, under {@code pose-studio/outputs/imported-characters/<asset-id>/}.
 *
 * <p>It stores no runtime rig: no {@code bind.json}, {@code mesh.trls}, {@code native-weights.bin} or texture file is written, nothing is registered with the game and nothing here is read by a
 * game or by the existing character loader. Every file says {@code runtime_ready: false}. A new intake never overwrites a folder; replacing the metadata of an existing intake needs an
 * explicit confirmation and the same source GLB.
 */
public final class StudioCharacterIntake {
  public static final String FORMAT = "hd-pose-studio-imported-character";
  public static final int VERSION = 1;
  public static final String INTAKE_VERSION = "12B-1";
  public static final String STATUS_TEXT = "Studio-only intake. Not animation-calibrated and not integrated into the game: no runtime rig was generated and no game file was written or changed.";
  public static final String IMPORT_JSON = "import.json", INVENTORY_JSON = "inventory.json", MAPPING_JSON = "mapping.json", VALIDATION_JSON = "validation.json";
  /** Names that mean a runtime payload; an intake folder never contains them. */
  public static final List<String> RUNTIME_FILES = List.of("bind.json", "mesh.trls", "native-weights.bin", "basecolor.png", "manifest.json");
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final String PUBLICATION = ".calibration-publication.json";
  private static final long MAX_METADATA_BYTES = 16L << 20;

  private StudioCharacterIntake() { }

  public static Path defaultRoot(final Path workspaceRoot) {
    return workspaceRoot.resolve("pose-studio").resolve("outputs").resolve("imported-characters");
  }

  /** Throws when {@code root} is not an explicit folder, or could be or lead into a production location. */
  public static void checkOutputRoot(final Path root) throws IOException {
    final Path n = explicitPath(root, "output folder");
    checkProtected(n, n);
    // The same rule for where the existing part of the path really leads (through links and junctions).
    Path existing = n;
    while(existing != null && !AssetPublication.exists(existing)) {
      existing = existing.getParent();
    }
    if(existing != null) {
      checkProtected(existing.toRealPath().resolve(existing.relativize(n)), n);
    }
  }

  private static void checkProtected(final Path inspected, final Path requested) throws IOException {
    for(final Path part : inspected) {
      final String s = part.toString().toLowerCase(Locale.ROOT);
      if(s.equals("ai_models") || s.startsWith("severed_chains") || s.equals("engine")) {
        throw new IOException("Imported characters are never written under production folders (" + part + "): " + requested);
      }
    }
  }

  /** The absolute, normalized form of a path the caller actually named: not null, empty, blank or just the current directory. */
  private static Path explicitPath(final Path path, final String what) throws IOException {
    if(path == null || path.toString().isBlank() || path.toString().equals(".")) {
      throw new IOException("Invalid " + what + ": a folder must be named.");
    }
    try {
      return path.toAbsolutePath().normalize();
    } catch(final RuntimeException e) {
      throw new IOException("Invalid " + what + ": " + e.getMessage(), e);
    }
  }

  /**
   * An intake folder as it may be read or written: named explicitly and not itself a link or junction. (Folders above it may be redirected; writing is checked against where they lead.)
   * Returns its real path, below which nothing may be redirected.
   */
  private static Path intakeFolder(final Path dir) throws IOException {
    final Path n = explicitPath(dir, "intake folder");
    if(n.getParent() == null || !Files.isDirectory(n)) {
      throw new IOException("Not an imported-character intake folder: " + dir);
    }
    final Path real = n.toRealPath();
    if(!real.equals(n.getParent().toRealPath().resolve(n.getFileName()))) {
      throw new IOException("The intake folder is a link or junction, which is not followed: " + dir);
    }
    return real;
  }

  /** A single file or folder name recorded in intake metadata: nothing that could point anywhere else. */
  private static String plainName(final String name, final String what) throws IOException {
    if(name == null || name.isBlank() || name.equals(".") || name.equals("..") || name.endsWith(".") || name.endsWith(" ")
      || name.chars().anyMatch(c -> c < 0x20 || "/\\:*?\"<>|".indexOf(c) >= 0)) {
      throw new IOException("The intake records an invalid " + what + ".");
    }
    return name;
  }

  /** A regular file inside the intake, reached without any link or junction. */
  private static Path contained(final Path realIntake, final String... names) throws IOException {
    Path path = realIntake;
    for(final String name : names) {
      path = path.resolve(name);
    }
    if(!AssetPublication.exists(path)) {
      throw new IOException("Missing from the intake: " + String.join("/", names));
    }
    AssetPublication.requirePlain(path);
    if(!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Not a regular file in the intake: " + String.join("/", names));
    }
    return path;
  }

  private static JsonObject metadata(final Path realIntake, final String name) throws IOException {
    final Path file = contained(realIntake, name);
    if(Files.size(file) > MAX_METADATA_BYTES) {
      throw new IOException("Intake metadata is too large: " + name);
    }
    try {
      return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new IOException("Unreadable intake metadata: " + name, e);
    }
  }

  public static String slug(final String name) {
    String s = name == null ? "" : name;
    final int dot = s.lastIndexOf('.');
    if(dot > 0) {
      s = s.substring(0, dot);
    }
    s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    if(s.length() > 40) {
      s = s.substring(0, 40).replaceAll("-+$", "");
    }
    return s.isEmpty() ? "character" : s;
  }

  /** {@code imported-character-<slug>}, suffixed -2, -3 ... until the folder name is free. */
  public static String uniqueId(final Path root, final String fileName) {
    final String base = "imported-character-" + slug(fileName);
    String id = base;
    for(int i = 2; Files.exists(root.resolve(id)); i++) {
      id = base + "-" + i;
    }
    return id;
  }

  /** One row of the saved mapping. */
  public record JointRow(int index, String name, String normalized, int role, String roleName, String rule, String status, int parent) { }

  /** A saved or opened intake. */
  public static final class Intake {
    public Path dir;
    public String id;
    public String displayName;
    public String sourceFileName;
    public String sourceSha256;
    public long sourceBytes;
    public String profileId;
    public String profileIdentity;
    public String createdUtc;
    public boolean runtimeReady;
    public boolean gameIntegration;
    public String poseClass;
    public List<JointRow> joints = new ArrayList<>();
    public final StudioCharacterMapper.Resolutions resolutions = new StudioCharacterMapper.Resolutions();
    public int issueCount;
    public int errorCount;
    /** True once a Studio-only calibrated rig exists in {@code calibrated/battle/rig} (Phase 12B.1). */
    public boolean calibrated;
    public String calibrationVersion = "";
    public boolean strayCleanup;
    public boolean normalizeWeights;

    public Path sourceCopy() {
      return this.dir.resolve("source").resolve(this.sourceFileName);
    }
  }

  /** Why a result cannot be saved, or null when it can. */
  public static String notSavable(final StudioCharacterGlb.Result read, final StudioCharacterMapper.Mapping mapping, final StudioNativeProfiles.Profile profile) {
    if(read == null || !read.ok()) {
      return "The model did not pass validation.";
    }
    if(profile == null) {
      return "No original character was chosen.";
    }
    if(mapping == null || !mapping.accepted()) {
      return "The skeleton mapping is not accepted yet: resolve the open items first.";
    }
    return null;
  }

  /** Saves a new intake in a new folder (never an existing one). */
  public static Intake create(final Path root, final StudioCharacterGlb.Result read, final StudioCharacterMapper.Mapping mapping, final StudioCharacterMapper.Resolutions res,
                              final StudioNativeProfiles.Profile profile, final String displayName) throws IOException {
    final String why = notSavable(read, mapping, profile);
    if(why != null) {
      throw new IOException(why);
    }
    checkOutputRoot(root);
    plainName(read.model.fileName, "source file name");
    Files.createDirectories(root);
    // the folder may have been redirected while it was being created
    checkOutputRoot(root);
    final StudioCharacterGlb.Model m = read.model;
    final String id = uniqueId(root, m.fileName);
    final Path target = root.resolve(id);
    final Path tmp = root.resolve(id + ".tmp-" + System.nanoTime());
    try {
      Files.createDirectories(tmp.resolve("source"));
      writeAll(tmp, id, displayName == null || displayName.isBlank() ? slug(m.fileName) : displayName.trim(), read, mapping, res, profile, Instant.now().toString(), true);
      if(Files.exists(target)) {
        throw new IOException("The folder " + target + " already exists; nothing was overwritten.");
      }
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
    } catch(final IOException | RuntimeException e) {
      deleteQuietly(tmp);
      throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
    }
    return open(target);
  }

  /** Replaces the metadata of an existing intake (same source GLB only). {@code confirmOverwrite} must be true. */
  public static Intake replace(final Path dir, final StudioCharacterGlb.Result read, final StudioCharacterMapper.Mapping mapping, final StudioCharacterMapper.Resolutions res,
                               final StudioNativeProfiles.Profile profile, final boolean confirmOverwrite) throws IOException {
    if(!confirmOverwrite) {
      throw new IOException("Replacing a saved intake needs an explicit confirmation; nothing was changed.");
    }
    final String why = notSavable(read, mapping, profile);
    if(why != null) {
      throw new IOException(why);
    }
    return withCalibration(dir, calibration -> replaceLocked(calibration.getParent(), read, mapping, res, profile));
  }

  private static Intake replaceLocked(final Path dir, final StudioCharacterGlb.Result read, final StudioCharacterMapper.Mapping mapping,
                                      final StudioCharacterMapper.Resolutions res, final StudioNativeProfiles.Profile profile) throws IOException {
    final Intake old = open(dir);
    if(!old.sourceSha256.equals(read.model.sha256)) {
      throw new IOException("The model is a different file from the one saved in this intake; save it as a new intake instead.");
    }
    final Path tmp = dir.resolveSibling(dir.getFileName() + ".tmp-" + System.nanoTime());
    try {
      Files.createDirectories(tmp.resolve("source"));
      writeAll(tmp, old.id, old.displayName, read, mapping, res, profile, old.createdUtc, false);
      for(final String f : new String[] {IMPORT_JSON, INVENTORY_JSON, MAPPING_JSON, VALIDATION_JSON}) {
        Files.move(tmp.resolve(f), dir.resolve(f), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      }
    } finally {
      deleteQuietly(tmp);
    }
    return open(dir);
  }

  private static void writeAll(final Path dir, final String id, final String displayName, final StudioCharacterGlb.Result read, final StudioCharacterMapper.Mapping mapping,
                               final StudioCharacterMapper.Resolutions res, final StudioNativeProfiles.Profile profile, final String created, final boolean copySource) throws IOException {
    final StudioCharacterGlb.Model m = read.model;
    if(copySource) {
      final Path copy = dir.resolve("source").resolve(m.fileName);
      Files.write(copy, m.sourceBytes);
      if(!StudioCharacterGlb.sha256(Files.readAllBytes(copy)).equals(m.sha256)) {
        throw new IOException("The stored copy of the GLB does not match the original (hash differs).");
      }
    }
    final JsonObject imp = new JsonObject();
    imp.addProperty("format", FORMAT);
    imp.addProperty("version", VERSION);
    imp.addProperty("intake_version", INTAKE_VERSION);
    imp.addProperty("reader_version", StudioCharacterGlb.READER_VERSION);
    imp.addProperty("mapper_version", StudioCharacterMapper.MAPPER_VERSION);
    imp.addProperty("asset_id", id);
    imp.addProperty("display_name", displayName);
    imp.addProperty("created_utc", created);
    imp.addProperty("status", STATUS_TEXT);
    imp.addProperty("studio_only", true);
    imp.addProperty("animation_calibrated", false);
    imp.addProperty("runtime_ready", false);
    imp.addProperty("game_integration", false);
    final JsonObject src = new JsonObject();
    src.addProperty("file_name", m.fileName);
    src.addProperty("bytes", m.fileBytes);
    src.addProperty("sha256", m.sha256);
    src.addProperty("stored_as", "source/" + m.fileName);
    imp.add("source", src);
    final JsonObject np = new JsonObject();
    np.addProperty("id", profile.id());
    np.addProperty("identity", profile.identity());
    np.addProperty("profile_set_version", StudioNativeProfiles.VERSION);
    np.addProperty("char_id", profile.charId());
    np.addProperty("native_sha256", profile.nativeSha256());
    np.addProperty("native_fingerprint", profile.nativeFingerprint());
    np.addProperty("scope", StudioNativeProfiles.domain(profile));
    imp.add("native_profile", np);
    write(dir.resolve(IMPORT_JSON), imp);

    final JsonObject inv = new JsonObject();
    inv.addProperty("vertices", m.vertexCount);
    inv.addProperty("triangles", m.triangleCount);
    inv.addProperty("joints", m.jointCount);
    inv.addProperty("root_joints", m.roots.length);
    inv.add("bounds_min", floats(m.boundsMin));
    inv.add("bounds_max", floats(m.boundsMax));
    final JsonObject tex = new JsonObject();
    tex.addProperty("mime", m.textureMime);
    tex.addProperty("width", m.textureWidth);
    tex.addProperty("height", m.textureHeight);
    tex.addProperty("bytes", m.textureBytes.length);
    tex.addProperty("sha256", StudioCharacterGlb.sha256(m.textureBytes));
    inv.add("texture", tex);
    inv.addProperty("animation_clips_in_file", m.animationCount);
    inv.addProperty("max_weight_sum_error", m.maxWeightSumError);
    inv.addProperty("max_bind_pose_deviation", m.maxBindPoseDeviation);
    inv.addProperty("mesh_node", m.meshNodeName);
    final JsonArray ext = new JsonArray();
    m.extensionsUsed.forEach(ext::add);
    inv.add("extensions_used", ext);
    final JsonArray jt = new JsonArray();
    for(int j = 0; j < m.jointCount; j++) {
      final JsonObject o = new JsonObject();
      o.addProperty("index", j);
      o.addProperty("name", m.jointNames[j]);
      o.addProperty("node", m.jointNodes[j]);
      o.addProperty("parent", m.parents[j]);
      o.addProperty("weighted_vertices", m.weightedVertices[j]);
      final JsonArray pv = new JsonArray();
      for(final double d : m.pivots[j]) {
        pv.add(d);
      }
      o.add("pivot", pv);
      jt.add(o);
    }
    inv.add("joint_table", jt);
    write(dir.resolve(INVENTORY_JSON), inv);

    final JsonObject map = new JsonObject();
    map.addProperty("mapper_version", StudioCharacterMapper.MAPPER_VERSION);
    map.addProperty("accepted", mapping.accepted());
    final JsonArray roles = new JsonArray();
    for(final String r : StudioCharacterMapper.ROLES) {
      roles.add(r);
    }
    map.add("role_names", roles);
    final JsonArray rows = new JsonArray();
    for(int j = 0; j < m.jointCount; j++) {
      final JsonObject o = new JsonObject();
      o.addProperty("index", j);
      o.addProperty("name", m.jointNames[j]);
      o.addProperty("normalized", mapping.normalized[j]);
      o.addProperty("role", mapping.role[j]);
      o.addProperty("role_name", mapping.role[j] >= 0 ? StudioCharacterMapper.ROLES[mapping.role[j]] : "");
      o.addProperty("rule", mapping.rule[j].name());
      o.addProperty("status", mapping.status[j].name());
      o.addProperty("parent", mapping.parents[j]);
      rows.add(o);
    }
    map.add("joints", rows);
    final JsonObject resolutions = new JsonObject();
    final JsonObject assigned = new JsonObject();
    res.roles.forEach((k, v) -> assigned.addProperty(String.valueOf(k), v));
    resolutions.add("assigned_roles", assigned);
    final JsonArray conf = new JsonArray();
    res.confirmed.forEach(conf::add);
    resolutions.add("confirmed", conf);
    map.add("resolutions", resolutions);
    final JsonArray anchors = new JsonArray();
    for(final int a : mapping.anchors) {
      anchors.add(a);
    }
    map.add("anchors", anchors);
    final StudioCharacterMapper.RestPose rp = mapping.restPose;
    final JsonObject rest = new JsonObject();
    rest.addProperty("pose_class", rp.poseClass);
    rest.addProperty("left_arm_angle_deg", rp.leftArmAngle);
    rest.addProperty("right_arm_angle_deg", rp.rightArmAngle);
    rest.addProperty("left_leg_angle_deg", rp.leftLegAngle);
    rest.addProperty("right_leg_angle_deg", rp.rightLegAngle);
    rest.addProperty("body_height", rp.bodyHeight);
    rest.addProperty("arm_length_ratio", rp.armLengthRatio);
    rest.addProperty("leg_length_ratio", rp.legLengthRatio);
    rest.addProperty("sides_verified_against_facing", rp.sidesVerifiedAgainstFacing);
    map.add("rest_pose", rest);
    write(dir.resolve(MAPPING_JSON), map);

    final JsonObject val = new JsonObject();
    final JsonArray issues = new JsonArray();
    for(final StudioCharacterGlb.Issue i : read.issues) {
      final JsonObject o = new JsonObject();
      o.addProperty("source", "reader");
      o.addProperty("severity", i.severity().name());
      o.addProperty("code", i.code());
      o.addProperty("message", i.message());
      issues.add(o);
    }
    for(final StudioCharacterMapper.Issue i : mapping.issues) {
      final JsonObject o = new JsonObject();
      o.addProperty("source", "mapper");
      o.addProperty("severity", i.blocker() ? "ERROR" : i.resolvable() ? "CONFIRM" : "WARNING");
      o.addProperty("code", i.code());
      o.addProperty("message", i.message());
      issues.add(o);
    }
    val.add("issues", issues);
    val.addProperty("passed", true);
    write(dir.resolve(VALIDATION_JSON), val);
  }

  // ---- Phase 12B.1: Studio-only calibrated rig -------------------------------------------------------------------------------------------------------------------

  static String calibrationDomainDir(final String profileId) {
    final var p = StudioNativeProfiles.byId(profileId);
    return p != null && StudioNativeProfiles.isField(p) ? "field" : "battle";
  }

  /** Where the calibrated rig lives: {@code <intake>/calibrated/<battle|field>/rig}. */
  public static Path calibratedRigDir(final Path intakeDir) {
    final Path cal = intakeDir.resolve("calibrated");
    final Path impFile = intakeDir.resolve(IMPORT_JSON);
    if(Files.isRegularFile(impFile)) {
      try {
        final JsonObject imp = JsonParser.parseString(Files.readString(impFile, StandardCharsets.UTF_8)).getAsJsonObject();
        final JsonObject np = imp.getAsJsonObject("native_profile");
        if(np != null) {
          if(np.has("scope") && "field".equals(np.get("scope").getAsString())) {
            return cal.resolve("field").resolve("rig");
          }
          if(np.has("id") && "field".equals(calibrationDomainDir(np.get("id").getAsString()))) {
            return cal.resolve("field").resolve("rig");
          }
        }
      } catch(final IOException | RuntimeException ignored) {
        // fall through to filesystem check
      }
    }
    final Path fieldRig = cal.resolve("field").resolve("rig");
    if(Files.isRegularFile(fieldRig.resolve("bind.json"))) {
      return fieldRig;
    }
    return cal.resolve("battle").resolve("rig");
  }

  public record Calibrated(Intake intake, StudioCharacterCalibration.Result calibration, StudioCharacterGlb.Model model, StudioCharacterMapper.Mapping mapping) { }

  /**
   * Calibrates the saved intake against its native character profile and stores the Studio-only rig payload in {@code calibrated/}. The stored GLB is read again (its hash is verified), the saved
   * mapping decisions are applied, the calibration is computed from the imported skeleton and the native battle data in {@code gameFiles}, and {@code import.json} records it. Nothing outside the
   * intake folder is written. An existing calibration is replaced only when {@code confirmOverwrite} is true.
   */
  public static Calibrated calibrate(final Path dir, final Path gameFiles, final boolean strayCleanup, final boolean confirmOverwrite) throws IOException {
    return calibrate(dir, gameFiles, strayCleanup, StudioCharacterCalibration.RepairMode.OFF, confirmOverwrite);
  }

  /** As above, with the torn-skin repair mode (off, automatic above a documented tearing level, or always). */
  public static Calibrated calibrate(final Path dir, final Path gameFiles, final boolean strayCleanup, final StudioCharacterCalibration.RepairMode repair, final boolean confirmOverwrite) throws IOException {
    return calibrate(dir, gameFiles, strayCleanup, repair, confirmOverwrite, null);
  }

  static Calibrated calibrate(final Path dir, final Path gameFiles, final boolean strayCleanup, final StudioCharacterCalibration.RepairMode repair,
                              final boolean confirmOverwrite, final String confirmedRevision) throws IOException {
    return calibrate(dir, gameFiles, new StudioCharacterCalibration.Options(strayCleanup, repair), confirmOverwrite, confirmedRevision);
  }

  static Calibrated calibrate(final Path dir, final Path gameFiles, final StudioCharacterCalibration.Options options,
                              final boolean confirmOverwrite, final String confirmedRevision) throws IOException {
    return calibrate(dir, gameFiles, options, confirmOverwrite, confirmedRevision, null);
  }

  static Calibrated calibrate(final Path dir, final Path gameFiles, final StudioCharacterCalibration.Options options,
                              final boolean confirmOverwrite, final String confirmedRevision, final Intake predecessor) throws IOException {
    return withCalibration(dir, target -> calibrateLocked(target, gameFiles, options, confirmOverwrite, confirmedRevision, predecessor, null));
  }

  /** The calibration transaction for an already previewed skin; see {@link StudioSkinPromotion}. */
  static Calibrated publishSkin(final Path dir, final Path gameFiles, final StudioCharacterCalibration.Options options, final StudioSkinPromotion promotion) throws IOException {
    return withCalibration(dir, target -> calibrateLocked(target, gameFiles, options, true, null, null, promotion));
  }

  private static Calibrated calibrateLocked(final Path calRoot, final Path gameFiles, final StudioCharacterCalibration.Options options,
                                           final boolean confirmOverwrite, final String confirmedRevision, final Intake predecessor,
                                           final StudioSkinPromotion promotion) throws IOException {
    final Intake in = open(calRoot.getParent());
    if(predecessor != null && (!in.dir.getParent().equals(predecessor.dir.getParent()) || in.dir.equals(predecessor.dir)
      || !in.profileId.equals(predecessor.profileId) || in.sourceSha256.equals(predecessor.sourceSha256))) {
      throw new IOException("The revised intake needs a different source and the same target as its predecessor.");
    }
    final String revision = AssetPublication.revision(calRoot);
    if(confirmedRevision != null && !confirmedRevision.equals(calibrationRevision(calRoot, revision))) {
      throw new IOException("The calibration changed while replacement was being confirmed. Open it again before recalibrating.");
    }
    final Path rigDir = calibratedRigDir(in.dir);
    if(Files.exists(rigDir) && !confirmOverwrite) {
      throw new IOException("This intake is already calibrated; replacing the calibration needs an explicit confirmation. Nothing was changed.");
    }
    if(gameFiles == null) {
      throw new IOException("The game's extracted files were not found, so the native battle model cannot be measured. Set -Dposestudio.gameFiles to the extracted files folder.");
    }
    final StudioCharacterGlb.Result read = StudioCharacterGlb.read(in.sourceCopy());
    if(!read.ok()) {
      throw new IOException("The stored model no longer validates: " + read.errors().get(0).message());
    }
    final StudioCharacterMapper.Mapping mapping = StudioCharacterMapper.map(read.model, in.resolutions);
    final StudioNativeProfiles.Profile profile = StudioNativeProfiles.byId(in.profileId);
    if(profile == null) {
      throw new IOException("The original character " + in.profileId + " is not a supported calibration target.");
    }
    final StudioNativeReference ref = StudioNativeReference.load(profile, gameFiles);
    final StudioCharacterCalibration.RepairRecord recorded = promotion == null ? null : promotion.verify(calRoot, options);
    final StudioCharacterCalibration.Result cal = StudioCharacterCalibration.calibrate(read.model, mapping, profile, ref, options, null, null, recorded);
    if(!cal.ok()) {
      throw new IOException("Calibration is not possible: " + cal.issues.stream().filter(StudioCharacterCalibration.Issue::blocker).findFirst().map(StudioCharacterCalibration.Issue::message).orElse("unknown reason"));
    }
    if(promotion != null) {
      promotion.requirePreviewed(options.repair(), cal);
    }
    final String domainDir = StudioNativeProfiles.domain(profile);
    // Kept before the replacement can happen; withdrawn again when the replacement is refused, so a refusal changes nothing.
    final Path kept = keepPreviousCalibration(in.dir, rigDir);
    boolean published = false;
    try {
      AssetPublication.publish(calRoot, revision, tmp -> {
        StudioCharacterCalibration.generateRig(tmp.resolve(domainDir).resolve("rig"), read.model, cal, in.id, profile.id());
        Files.createDirectories(tmp.resolve(domainDir).resolve("clips"));
        StudioClipCarryOver.carry(calRoot.resolve(domainDir), tmp.resolve(domainDir), profile, gameFiles, in.id);
        final JsonObject summary = new JsonObject();
        summary.addProperty("calibration_version", StudioCharacterCalibration.VERSION);
        summary.addProperty("native_profile", profile.identity());
        summary.addProperty("native_model_sha256", profile.nativeSha256());
        summary.addProperty("scale", cal.scale);
        summary.addProperty("native_body_height", cal.nativeBodyHeight);
        summary.addProperty("mesh_height", cal.meshHeight);
        final JsonArray rt = new JsonArray();
        for(final double d : cal.rootTarget) {
          rt.add(d);
        }
        summary.add("root_target", rt);
        summary.addProperty("stray_cleanup", cal.strayCleanupApplied);
        summary.addProperty("edited_vertices", cal.weightEdits.size());
        summary.addProperty("max_weight_sum_error", cal.maxWeightSumError);
        final JsonArray notes = new JsonArray();
        for(final StudioCharacterCalibration.Issue i : cal.issues) {
          notes.add(i.code() + ": " + i.message());
        }
        summary.add("notes", notes);
        final StudioCharacterCalibration.Tearing tear = StudioCharacterCalibration.measureTearing(read.model, mapping, profile, ref, cal, cal.joints, cal.weights);
        summary.addProperty("torn_edges", tear.tornEdges());
        summary.addProperty("torn_edges_worst_key", tear.worstKeyEdges());
        summary.addProperty("torn_longest", tear.longest());
        summary.addProperty("keys_measured", tear.keys());
        cal.tornEdges = tear.tornEdges();
        summary.addProperty("repair_mode", options.repair().name());
        if(options.normalizeWeights()) {
          summary.addProperty("normalize_weights", true);
          summary.addProperty("normalized_vertices", cal.normalizedVertices);
        }
        summary.addProperty("repair_applied", cal.repairApplied);
        summary.addProperty("repair_reason", cal.repairReason);
        if(cal.tearBefore != null) {
          summary.addProperty("worst_key_before_repair", cal.tearBefore.worstKeyEdges());
          summary.addProperty("worst_key_after_repair", cal.tearAfter.worstKeyEdges());
        }
        summary.addProperty("repair_edited_vertices", cal.repairEdits.size());
        summary.addProperty("repair_method", cal.repairMethod);
        summary.addProperty("shared_position_groups", cal.seamSharedGroups);
        summary.addProperty("shared_position_groups_diverging_skin", cal.seamDivergingGroups);
        if(cal.seamBefore != null) {
          summary.add("seams_before_repair", StudioCharacterCalibration.seamJson(cal.seamBefore));
          summary.add("seams_after_repair", StudioCharacterCalibration.seamJson(cal.seamAfter));
        }
        write(tmp.resolve("calibration.json"), summary);
        prepareCalibrationMetadata(tmp, in, profile, cal, options.normalizeWeights(), predecessor);
        if(promotion != null) {
          promotion.check();
        }
      }, StudioCharacterIntake::validateStagedCalibration, StudioCharacterIntake::finishCalibration);
      published = true;
    } finally {
      // A failure after the live calibration was swapped keeps the copy.
      if(!published && kept != null && revision.equals(AssetPublication.revision(calRoot))) {
        withdrawKeptCalibration(in.dir, kept);
      }
    }
    return new Calibrated(open(in.dir), cal, read.model, mapping);
  }

  private static void prepareCalibrationMetadata(final Path stage, final Intake in, final StudioNativeProfiles.Profile nativeProfile,
                                                 final StudioCharacterCalibration.Result cal, final boolean normalizeWeights, final Intake predecessor) throws IOException {
    final AuthoringFile.Read importFile = AuthoringFile.read(in.dir.resolve(IMPORT_JSON));
    final AuthoringFile.Read profileFile = AuthoringFile.read(in.dir.resolve(StudioCharacterProfile.FILE));
    final JsonObject imp = JsonParser.parseString(new String(importFile.bytes(), StandardCharsets.UTF_8)).getAsJsonObject();
    final JsonObject mark = new JsonObject();
    mark.addProperty("calibration_version", StudioCharacterCalibration.VERSION);
    mark.addProperty("rig_dir", "calibrated/" + StudioNativeProfiles.domain(nativeProfile) + "/rig");
    mark.addProperty("stray_cleanup", cal.strayCleanupApplied);
    mark.addProperty("torn_skin_repair", cal.repairApplied);
    if(normalizeWeights) {
      mark.addProperty("normalize_weights", true);
    }
    mark.addProperty("scale", cal.scale);
    imp.add("calibrated", mark);
    imp.addProperty("animation_calibrated", true);
    imp.addProperty("status", StudioCharacterCalibration.STATUS_TEXT);
    final JsonObject pending = new JsonObject();
    pending.addProperty("import_revision", importFile.revision());
    pending.addProperty("profile_revision", profileFile.revision());
    pending.add("import", imp);
    final var profile = StudioCharacterProfile.prepareRecord(in, stage, "calibrated");
    if(predecessor != null) {
      final var previous = StudioCharacterProfile.read(predecessor.dir);
      profile.predecessor = predecessor.id;
      profile.series = previous != null ? previous.series : slug(predecessor.sourceFileName);
      profile.iteration = StudioCharacterProfile.nextIteration(in.dir.getParent(), profile.series, in.id);
    }
    pending.add("profile", profile.toJson());
    write(stage.resolve(PUBLICATION), pending);
  }

  static <T> T withCalibration(final Path intake, final AssetPublication.Locked<T> action) throws IOException {
    intakeFolder(intake);
    if(!isIntakeDir(intake)) {
      throw new IOException("Not an imported-character intake folder: " + intake);
    }
    return AssetPublication.locked(intake.resolve("calibrated"), target -> {
      AssetPublication.recover(target, StudioCharacterIntake::validateCalibration, StudioCharacterIntake::finishCalibration);
      return action.run(target);
    });
  }

  /** Where replaced calibrations are kept: {@code calibration-history/<content key>/<battle|field>/rig}. */
  static final String HISTORY_DIR = "calibration-history";

  /**
   * Copies the calibration that is about to be replaced, so that projects and corrections authored on it can still be opened. Nothing is ever migrated or deleted. A calibration that is already kept is not
   * copied again.
   */
  private static Path keepPreviousCalibration(final Path intake, final Path rigDir) throws IOException {
    if(!Files.isRegularFile(rigDir.resolve("bind.json"))) {
      return null;
    }
    final List<Path> files;
    try(var list = Files.list(rigDir)) {
      files = list.filter(Files::isRegularFile).sorted().toList();
    }
    final StringBuilder identity = new StringBuilder();
    for(final Path file : files) {
      AssetPublication.requirePlain(file);
      identity.append(file.getFileName()).append(':').append(StudioCharacterGlb.sha256(Files.readAllBytes(file))).append(';');
    }
    final String key = StudioCharacterGlb.sha256(identity.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 16);
    final Path target = intake.resolve(HISTORY_DIR).resolve(key).resolve(rigDir.getParent().getFileName().toString()).resolve("rig");
    if(Files.isDirectory(target)) {
      return null;
    }
    Files.createDirectories(target.getParent());
    final Path staging = Files.createTempDirectory(target.getParent(), "rig-copy-");
    for(final Path file : files) {
      Files.copy(file, staging.resolve(file.getFileName().toString()));
    }
    Files.move(staging, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    return target;
  }

  /** Removes exactly the copy this attempt made, and the history folders only when that leaves them empty. */
  private static void withdrawKeptCalibration(final Path intake, final Path kept) throws IOException {
    try(var list = Files.list(kept)) {
      for(final Path file : list.toList()) {
        Files.delete(file);
      }
    }
    Files.delete(kept);
    for(Path folder = kept.getParent(); !folder.equals(intake); folder = folder.getParent()) {
      try(var list = Files.list(folder)) {
        if(list.findAny().isPresent()) {
          return;
        }
      }
      Files.delete(folder);
    }
  }

  static String calibrationRevision(final Path intake) throws IOException {
    return withCalibration(intake, target -> calibrationRevision(target, AssetPublication.revision(target)));
  }

  private static String calibrationRevision(final Path target, final String treeRevision) throws IOException {
    final Path intake = target.getParent();
    return treeRevision + "/" + AuthoringFile.read(intake.resolve(IMPORT_JSON)).revision()
      + "/" + AuthoringFile.read(intake.resolve(MAPPING_JSON)).revision()
      + "/" + AuthoringFile.read(intake.resolve(StudioCharacterProfile.FILE)).revision();
  }

  private static JsonObject readObject(final Path file) throws IOException {
    AssetPublication.requirePlain(file);
    try {
      return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final RuntimeException e) {
      throw new IOException("Unreadable calibration metadata: " + file, e);
    }
  }

  private static void validateStagedCalibration(final Path root) throws IOException {
    final String expectedDomain = calibrationDomainForRoot(root);
    try(var entries = Files.list(root)) {
      final var members = entries.map(path -> path.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
      if(!members.equals(java.util.Set.of(expectedDomain, "calibration.json", PUBLICATION))) {
        throw new IOException("Incomplete staged calibration: " + root);
      }
    }
    validateCalibration(root);
  }

  private static String calibrationDomainForRoot(final Path root) throws IOException {
    if(AssetPublication.exists(root.resolve("field"))) {
      return "field";
    }
    if(AssetPublication.exists(root.resolve("battle"))) {
      return "battle";
    }
    final Path parent = root.getParent();
    if(parent != null && Files.isRegularFile(parent.resolve(IMPORT_JSON))) {
      final JsonObject imp = readObject(parent.resolve(IMPORT_JSON));
      final JsonObject np = imp.getAsJsonObject("native_profile");
      if(np != null && np.has("id")) {
        return calibrationDomainDir(np.get("id").getAsString());
      }
    }
    return "battle";
  }

  private static void validateCalibration(final Path root) throws IOException {
    try {
      final String domainDir = calibrationDomainForRoot(root);
      final Path domainPath = root.resolve(domainDir);
      AssetPublication.requirePlain(domainPath);
      final Path clips = domainPath.resolve("clips");
      AssetPublication.requirePlain(clips);
      if(!Files.isDirectory(clips)) {
        throw new IOException("Missing calibration clips directory: " + clips);
      }
      final Path rig = domainPath.resolve("rig");
      StudioCharacterCalibration.validateRig(rig);
      final JsonObject manifest = readObject(rig.resolve("manifest.json"));
      final JsonObject summary = readObject(root.resolve("calibration.json"));
      if(!summary.get("calibration_version").equals(manifest.get("calibration_version"))
        || !summary.get("native_model_sha256").equals(manifest.get("native_sha256"))
        || !Double.isFinite(summary.get("scale").getAsDouble()) || summary.get("scale").getAsDouble() <= 0) {
        throw new IOException("Calibration summary does not match the rig: " + root);
      }
      if(AssetPublication.exists(root.resolve(PUBLICATION))) {
        final JsonObject pending = readObject(root.resolve(PUBLICATION));
        final var profile = StudioCharacterProfile.Data.fromJson(pending.getAsJsonObject("profile"));
        final JsonObject imp = pending.getAsJsonObject("import");
        if(!profile.rigFingerprint.equals(StudioCharacterProfile.rigFingerprintOf(manifest))
          || !profile.assetId.equals(imp.get("asset_id").getAsString())
          || !profile.assetId.equals(manifest.get("intake_id").getAsString())
          || !profile.sourceSha256.equals(manifest.get("source_sha256").getAsString())
          || !profile.sourceSha256.equals(imp.getAsJsonObject("source").get("sha256").getAsString())
          || !imp.get("animation_calibrated").getAsBoolean()
          || !imp.getAsJsonObject("calibrated").get("calibration_version").equals(summary.get("calibration_version"))
          || !pending.get("import_revision").getAsString().matches("[0-9a-f]{64}")
          || !pending.get("profile_revision").getAsString().matches("[0-9a-f]{64}|")) {
          throw new IOException("Prepared metadata does not match the calibration: " + root);
        }
        checkMetadataRevision(root.getParent().resolve(IMPORT_JSON), pending, "import");
        checkMetadataRevision(root.getParent().resolve(StudioCharacterProfile.FILE), pending, "profile");
      }
    } catch(final RuntimeException e) {
      throw new IOException("Invalid calibration: " + root, e);
    }
  }

  private static byte[] checkMetadataRevision(final Path file, final JsonObject pending, final String key) throws IOException {
    if(AssetPublication.exists(file)) {
      AssetPublication.requirePlain(file);
    }
    final AuthoringFile.Read current = AuthoringFile.read(file);
    final byte[] desired = GSON.toJson(pending.getAsJsonObject(key)).getBytes(StandardCharsets.UTF_8);
    if(Arrays.equals(current.bytes(), desired)) {
      return null;
    }
    if(!current.revision().equals(pending.get(key + "_revision").getAsString())) {
      throw new IOException("Calibration metadata changed during publication: " + file);
    }
    return desired;
  }

  private static void finishCalibration(final Path root) throws IOException {
    final Path receipt = root.resolve(PUBLICATION);
    if(!AssetPublication.exists(receipt)) {
      return;
    }
    validateCalibration(root);
    final JsonObject pending = readObject(receipt);
    final Path importFile = root.getParent().resolve(IMPORT_JSON);
    final Path profileFile = root.getParent().resolve(StudioCharacterProfile.FILE);
    final byte[] nextImport = checkMetadataRevision(importFile, pending, "import");
    final byte[] nextProfile = checkMetadataRevision(profileFile, pending, "profile");
    if(nextImport != null) {
      AuthoringFile.replaceAtomically(importFile, nextImport);
    }
    if(nextProfile != null) {
      AuthoringFile.replaceAtomically(profileFile, nextProfile);
    }
    AssetPublication.retire(receipt);
  }

  public static boolean isIntakeDir(final Path dir) {
    try {
      if(!Files.isRegularFile(dir.resolve(IMPORT_JSON))) {
        return false;
      }
      final JsonObject o = JsonParser.parseString(Files.readString(dir.resolve(IMPORT_JSON), StandardCharsets.UTF_8)).getAsJsonObject();
      return o.has("format") && FORMAT.equals(o.get("format").getAsString());
    } catch(final IOException | RuntimeException e) {
      return false;
    }
  }

  /** Opens a saved intake and verifies that the stored GLB still has the recorded hash. */
  public static Intake open(final Path dir) throws IOException {
    intakeFolder(dir);
    final Path calibration = dir.toAbsolutePath().normalize().resolve("calibrated");
    if(AssetPublication.exists(AssetPublication.previous(calibration)) || AssetPublication.exists(calibration.resolve(PUBLICATION))) {
      return withCalibration(dir, target -> openPublished(target.getParent()));
    }
    return openPublished(dir);
  }

  private static Intake openPublished(final Path dir) throws IOException {
    final Path real = intakeFolder(dir);
    if(!isIntakeDir(real)) {
      throw new IOException("Not an imported-character intake folder: " + dir);
    }
    try {
      return readIntake(dir, real);
    } catch(final RuntimeException e) {
      throw new IOException("The intake's metadata is incomplete or malformed: " + dir, e);
    }
  }

  private static Intake readIntake(final Path dir, final Path real) throws IOException {
    final JsonObject imp = metadata(real, IMPORT_JSON);
    if(imp.get("version").getAsInt() != VERSION) {
      throw new IOException("This intake was written by a newer version (" + imp.get("version").getAsInt() + ").");
    }
    final Intake in = new Intake();
    in.dir = dir.toAbsolutePath().normalize();
    in.id = imp.get("asset_id").getAsString();
    in.displayName = imp.get("display_name").getAsString();
    in.createdUtc = imp.get("created_utc").getAsString();
    in.runtimeReady = imp.get("runtime_ready").getAsBoolean();
    in.gameIntegration = imp.get("game_integration").getAsBoolean();
    final JsonObject src = imp.getAsJsonObject("source");
    in.sourceFileName = src.get("file_name").getAsString();
    in.sourceSha256 = src.get("sha256").getAsString();
    in.sourceBytes = src.get("bytes").getAsLong();
    in.profileId = imp.getAsJsonObject("native_profile").get("id").getAsString();
    in.profileIdentity = imp.getAsJsonObject("native_profile").get("identity").getAsString();
    plainName(in.id, "asset id");
    plainName(in.sourceFileName, "source file name");
    if(!AssetPublication.exists(real.resolve("source").resolve(in.sourceFileName))) {
      throw new IOException("The stored GLB is missing from " + dir);
    }
    final Path copy = contained(real, "source", in.sourceFileName);
    if(Files.size(copy) != in.sourceBytes || !StudioCharacterGlb.sha256(Files.readAllBytes(copy)).equals(in.sourceSha256)) {
      throw new IOException("The stored GLB no longer matches its recorded SHA-256; the intake is damaged or was changed.");
    }
    final JsonObject map = metadata(real, MAPPING_JSON);
    in.poseClass = map.getAsJsonObject("rest_pose").get("pose_class").getAsString();
    for(final JsonElement e : map.getAsJsonArray("joints")) {
      final JsonObject o = e.getAsJsonObject();
      in.joints.add(new JointRow(o.get("index").getAsInt(), o.get("name").getAsString(), o.get("normalized").getAsString(), o.get("role").getAsInt(), o.get("role_name").getAsString(),
        o.get("rule").getAsString(), o.get("status").getAsString(), o.get("parent").getAsInt()));
    }
    final JsonObject res = map.getAsJsonObject("resolutions");
    for(final var e : res.getAsJsonObject("assigned_roles").entrySet()) {
      in.resolutions.roles.put(Integer.parseInt(e.getKey()), e.getValue().getAsInt());
    }
    for(final JsonElement e : res.getAsJsonArray("confirmed")) {
      in.resolutions.confirmed.add(e.getAsString());
    }
    if(imp.has("calibrated") && imp.get("calibrated").isJsonObject()) {
      final JsonObject cal = imp.getAsJsonObject("calibrated");
      in.calibrated = Files.isRegularFile(calibratedRigDir(dir).resolve("bind.json"));
      in.calibrationVersion = cal.has("calibration_version") ? cal.get("calibration_version").getAsString() : "";
      in.strayCleanup = cal.has("stray_cleanup") && cal.get("stray_cleanup").getAsBoolean();
      in.normalizeWeights = cal.has("normalize_weights") && cal.get("normalize_weights").getAsBoolean();
    }
    final JsonObject val = metadata(real, VALIDATION_JSON);
    in.issueCount = val.getAsJsonArray("issues").size();
    for(final JsonElement e : val.getAsJsonArray("issues")) {
      if("ERROR".equals(e.getAsJsonObject().get("severity").getAsString())) {
        in.errorCount++;
      }
    }
    return in;
  }

  public static List<Path> list(final Path root) {
    final List<Path> out = new ArrayList<>();
    if(!Files.isDirectory(root)) {
      return out;
    }
    try(Stream<Path> s = Files.list(root)) {
      s.filter(Files::isDirectory).filter(StudioCharacterIntake::isIntakeDir).sorted().forEach(out::add);
    } catch(final IOException e) {
      // an unreadable folder lists nothing
    }
    return out;
  }

  private static JsonArray floats(final float[] f) {
    final JsonArray a = new JsonArray();
    for(final float v : f) {
      a.add(v);
    }
    return a;
  }

  private static void write(final Path file, final JsonObject o) throws IOException {
    Files.writeString(file, GSON.toJson(o), StandardCharsets.UTF_8);
  }

  private static void deleteQuietly(final Path dir) {
    if(dir == null || !Files.exists(dir)) {
      return;
    }
    try(Stream<Path> s = Files.walk(dir)) {
      s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
        try {
          Files.deleteIfExists(p);
        } catch(final IOException e) {
          // best effort
        }
      });
    } catch(final IOException e) {
      // best effort
    }
  }
}
