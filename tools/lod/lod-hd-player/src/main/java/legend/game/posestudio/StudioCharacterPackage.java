package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.BattleCalibrationFingerprint;
import legend.game.combat.hd.BattleCharacters;
import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserBattleReplacement;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Phase 12C: builds an isolated, reversible, game-compatible <b>development</b> package of a calibrated imported character. The package is a folder: {@code package.json} (identity, replaced
 * character, fingerprints, file hashes, validation, engine compatibility), {@code payload/} (the engine's own battle payload format: manifest, bind, mesh, weights, texture as PNG, weight-derivative
 * record) and optionally {@code corrections/}. It contains no original game file, only fingerprints of the original character's data.
 *
 * <p>Normal battle packages of all nine playable characters, and Dart field packages, can be selected through Studio for compatible Play HD launches.
 * Building never recalibrates, repairs or edits anything: a stale or incompatible calibration, a definite technical defect, an unsupported character or an
 * incompatible correction is <b>rejected</b> with the reason. Heuristic diagnostic warnings are reported and never block. Two builds of unchanged inputs give byte-identical files; different
 * iterations or calibrations have different package ids; an existing different package is never overwritten.
 */
public final class StudioCharacterPackage {
  public static final String FORMAT = ImportedBattlePackageIntegrity.FORMAT;
  public static final int VERSION = ImportedBattlePackageIntegrity.VERSION;
  public static final String PACKAGE_VERSION = "12C-1";
  /** The engine baseline the payload format belongs to (HdBattleFiles.BASELINE). */
  public static final String ENGINE_BASELINE = ImportedBattlePackageIntegrity.BASELINE;
  /** Everything a package can replace: the normal battle form and the field family of every playable character. */
  public static final Map<String, Integer> SUPPORTED = java.util.stream.Stream.concat(
    BattleCharacters.ALL.stream().map(c -> Map.entry(c.id(), c.charId())),
    FieldFamilyCatalog.all().stream().map(f -> Map.entry(f.character(), f.charId()))
  ).collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

  private StudioCharacterPackage() { }

  public static Path defaultRoot(final Path workspaceRoot) {
    return workspaceRoot.resolve("pose-studio").resolve("outputs").resolve("character-packages");
  }

  /** A correction to include: a name and the document {@code StudioProjectIO.buildCorrectionPackage} made for the imported rig. */
  public record Correction(String name, JsonObject document) { }

  /** Outcome of the readiness checks. {@code blockers} stop the build; {@code warnings} never do. */
  public record Check(List<String> blockers, List<String> warnings, List<String> passed) {
    public boolean ok() {
      return this.blockers.isEmpty();
    }
  }

  public record Built(Path dir, JsonObject manifest, boolean alreadyExisted, Check check) { }

  static final class ReplacementRequired extends IOException {
    final Path target;
    final String revision;

    ReplacementRequired(final Path target, final String revision) {
      super("A different package already exists at " + target + " and nothing was overwritten. Remove it or confirm replacing it.");
      this.target = target;
      this.revision = revision;
    }
  }

  // ---- readiness ---------------------------------------------------------------------------------------------------------------------------------------------------

  /** Everything that must hold before a package is built; changes nothing. {@code gameFiles} may be null (the native data is then not re-verified, which is a warning). */
  public static Check readiness(final Path intakeDir, final Path gameFiles, final List<Correction> corrections) {
    final List<String> bad = new ArrayList<>(), warn = new ArrayList<>(), good = new ArrayList<>();
    final StudioCharacterIntake.Intake in;
    try {
      in = StudioCharacterIntake.open(intakeDir);
    } catch(final IOException | RuntimeException e) {
      bad.add("The saved character cannot be used: " + e.getMessage());
      return new Check(bad, warn, good);
    }
    good.add("The stored model still matches its recorded SHA-256.");
    final var profileCheck = StudioCharacterProfile.check(in.dir, gameFiles);
    switch(profileCheck.status()) {
      case CURRENT -> good.add("The calibration is current (profile, mapping, rig files and original-character data all match).");
      case LEGACY -> bad.add("The calibration has no profile record yet. Open the character once (File > Open Imported Character) so it is adopted, then build again. Nothing is changed by packaging.");
      case NOT_CALIBRATED -> bad.add("The character is saved but not calibrated.");
      case DAMAGED -> bad.add("The saved character is damaged: " + String.join(" ", profileCheck.messages()));
      case RECALIBRATE -> {
        bad.add("The calibration is out of date and is not packaged: " + String.join(" ", profileCheck.reasons().stream().map(r -> r.text).toList()));
        for(final String m : profileCheck.messages()) {
          bad.add("  detail: " + m);
        }
      }
    }
    if(gameFiles == null) {
      warn.add("The game's extracted files were not found, so the original character's data could not be re-verified now (it is verified again by the game when the package loads).");
    }
    final var np = StudioNativeProfiles.byId(in.profileId);
    final boolean fieldProfile = StudioNativeProfiles.isField(np);
    if(np == null || !SUPPORTED.containsKey(np.id())) {
      bad.add("The replaced character '" + in.profileId + "' is not supported by packages (supported: " + SUPPORTED.keySet().stream().sorted().toList() + ").");
    } else {
      good.add(fieldProfile
        ? "The replaced character " + np.displayName() + " is calibrated on Dart's standing field model (SECT/DRGN21.BIN/725/0), which serves his other field models."
        : "The replaced character " + np.displayName() + " has a battle body in the game.");
    }
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(in.dir);
    // definite technical defects stop the build: a static check of the rest pose plus every saved report for this very calibration
    if(profileCheck.status() == StudioCharacterProfile.Status.CURRENT) {
      try {
        final StudioRig rig = new StudioRig(rigDir, in.id);
        final StudioClip rest = new StudioClip(rig.importedId, rig.sourceSha, "package-rest", "", "", 2, 15f, List.of(new StudioClip.Keyframe(0, 0f, new StudioPose(rig.jointCount), false)));
        final var r = StudioAnimDiagnostics.analyzeClip(new StudioAnimDiagnostics.Prepared(rig), rest, StudioAnimDiagnostics.of(rest), "package-rest", "native", new StudioAnimDiagnostics.Config(), StudioAnimDiagnostics.Context.none(), "", StudioAnimDiagnostics.Progress.NONE);
        if(r.count(StudioAnimDiagnostics.Kind.DEFINITE) > 0) {
          for(final var f : r.findings) {
            if(f.isDefinite()) {
              bad.add("Technical defect in the rig: " + f.plain());
            }
          }
        } else {
          good.add("No technical defect in the rig (no invalid number, bone length change or invalid skin weight).");
        }
        int reports = 0, definite = 0, heuristic = 0;
        for(final String name : StudioDiagnosticsStore.list(in.dir)) {
          final var res = StudioAnimDiagnostics.Result.fromJson(JsonParser.parseString(Files.readString(StudioDiagnosticsStore.dirOf(in.dir).resolve(name), StandardCharsets.UTF_8)).getAsJsonObject());
          if(!res.rigFingerprint.equals(rig.rigFingerprint) || !res.complete) {
            continue;   // a report of an earlier calibration is history, not evidence about this one
          }
          reports++;
          if(res.count(StudioAnimDiagnostics.Kind.DEFINITE) > 0) {
            definite++;
            bad.add("The saved diagnostic report " + name + " lists " + res.count(StudioAnimDiagnostics.Kind.DEFINITE) + " technical defect(s).");
          }
          heuristic += res.count(StudioAnimDiagnostics.Kind.HEURISTIC);
        }
        if(reports == 0) {
          warn.add("No animation diagnostics have been run for this calibration (Diagnostics tab); the package is allowed, but nothing is known about its animations.");
        } else if(definite == 0) {
          good.add("No technical defect in " + reports + " saved diagnostic report(s) for this calibration.");
        }
        if(heuristic > 0) {
          warn.add(heuristic + " heuristic diagnostic warning(s) exist in the saved reports. They are pointers to frames, not defects, and do not prevent packaging.");
        }
      } catch(final IOException | RuntimeException e) {
        bad.add("The rig could not be checked: " + e.getMessage());
      }
    }
    try {
      textureAsPng(rigDir);
      good.add("The texture can be decoded and is packaged as PNG.");
    } catch(final IOException | RuntimeException e) {
      bad.add("The texture cannot be packaged: " + e.getMessage());
    }
    final var cal = readJson(in.dir.resolve("calibrated").resolve("calibration.json"));
    if(cal != null && cal.has("repair_applied") && cal.get("repair_applied").getAsBoolean()) {
      warn.add("The torn-skin repair was applied to this model's weights (listed edit by edit in weight-derivative.json, which is packaged).");
    }
    if(fieldProfile) {
      warn.add("This package replaces the native Dart field models that match your game files (standing, sword, scene variants and ax). Dragoon, child, rail cart and world map models are unchanged.");
      warn.add("Replacing a model is not a visual review: movements this body has not been looked at on may need corrections.");
    } else {
      warn.add("The horizontal placement of the model against the original character was never looked at in the game (TD-48 concerns the accepted Albert and Meru binds; imported rigs use the native hips origin).");
      warn.add("Battle weapons are installed separately from the Weapon tab. The selected weapon applies to either body.");
    }
    if(corrections != null && !corrections.isEmpty()) {
      try {
        final String calibration = BattleCalibrationFingerprint.of(rigDir);
        for(final Correction c : corrections) {
          final String why = correctionProblem(c.document(), in, np, calibration);
          if(why != null) {
            bad.add("Correction '" + c.name() + "' is not compatible and is not packaged: " + why);
          } else {
            good.add("Correction '" + c.name() + "' belongs to this character, calibration and native clip.");
          }
        }
      } catch(final IOException e) {
        bad.add("The calibrated body could not be read for the selected corrections: " + e.getMessage());
      }
    }
    return new Check(bad, warn, good);
  }

  /** Why a correction document cannot go into this character's package, or null. */
  private static String correctionProblem(final JsonObject doc, final StudioCharacterIntake.Intake in, final StudioNativeProfiles.Profile np, final String calibration) {
    final String expectedDomain = StudioNativeProfiles.domain(np);
    try {
      if(!"hd-pose-studio-correction".equals(doc.get("format").getAsString()) || !expectedDomain.equalsIgnoreCase(doc.get("domain").getAsString())) {
        return "it is not a " + expectedDomain + " correction document.";
      }
      if(!in.sourceSha256.equals(doc.get("source_sha256").getAsString())) {
        return "it was made for a different model (source hash differs).";
      }
      final String docNative = doc.get("native_model_sha256").getAsString();
      final var family = np == null ? null : FieldFamilyCatalog.forCharacter(np.id());
      if(np != null && !np.nativeSha256().equals(docNative) && !(family != null && family.formByModel(docNative) != null)) {
        return "it was made on a different original character's animation.";
      }
      if(!BattleCalibrationFingerprint.valid(StudioCharacterProfile.str(doc, "keyframe_fingerprint"))) {
        return "it has no valid native clip fingerprint.";
      }
      if(!matchesCalibration(doc, calibration)) {
        return "its calibration fingerprint is missing, malformed or belongs to a different calibrated body. Re-author the correction on this body.";
      }
      final String character = doc.get("character").getAsString();
      if(!character.equals(in.id) && !(np != null && character.equals(np.id()))) {
        return "it names another character (" + character + ").";
      }
      if(doc.has("weapon_sha256") && !doc.get("weapon_sha256").getAsString().isEmpty()) {
        if(!"battle".equals(expectedDomain) || np == null || !doc.has("weapon_name") || !ReplaySupport.selectedWeapon(np.id(),
            doc.get("weapon_name").getAsString(), doc.get("weapon_sha256").getAsString()))
          return "it carries a weapon identity that does not match the active battle weapon.";
      }
      return null;
    } catch(final RuntimeException e) {
      return "it is incomplete (" + e.getMessage() + ").";
    }
  }

  private static boolean matchesCalibration(final JsonObject correction, final String expected) {
    final JsonElement value = correction.get(BattleCalibrationFingerprint.KEY);
    return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && expected.equals(value.getAsString());
  }

  /** Import a saved battle runtime export and check it against the current calibration and retail animation. */
  /** The battle form is the one the intake was calibrated for; the name predates the other eight characters. */
  static Correction savedDartCorrection(final Path intakeDir, final Path gameFiles, final Path file) throws IOException {
    return matchSavedCorrection(intakeDir, gameFiles, file, false).correction();
  }

  /** Import a saved field runtime export and check it against the current calibration and retail animation. */
  static Correction savedDartFieldCorrection(final Path intakeDir, final Path gameFiles, final Path file) throws IOException {
    return matchSavedCorrection(intakeDir, gameFiles, file, true).correction();
  }

  /** An accepted export together with the library animation it was matched to. */
  record Matched(Correction correction, StudioNativeClips.ClipSpec animation) { }

  static Matched matchSavedCorrection(final Path intakeDir, final Path gameFiles, final Path file, final boolean field) throws IOException {
    final Path input = file.toAbsolutePath().normalize();
    final String filename = input.getFileName().toString();
    final String suffix = ".animcorr.json";
    if(!filename.endsWith(suffix) || filename.length() == suffix.length()) {
      throw new IOException("Choose a saved .animcorr.json export.");
    }
    final JsonObject doc = readCorrection(input);
    final var intake = StudioCharacterIntake.open(intakeDir);
    final var profile = StudioNativeProfiles.byId(intake.profileId);
    if(profile == null || (field ? FieldFamilyCatalog.forCharacter(profile.id()) == null : BattleCharacters.byId(profile.id()) == null) || gameFiles == null) {
      throw new IOException("Saved corrections require the matching retail " + (field ? "field" : "battle") + " data.");
    }
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(intake.dir);
    final StudioRig rig = new StudioRig(rigDir, intake.id);
    final String problem = correctionProblem(doc, intake, profile, rig.calibrationFingerprint);
    if(problem != null) {
      throw new IOException(problem);
    }
    final JsonElement runtime = doc.get("runtime_replay_supported");
    if(runtime == null || !runtime.isJsonPrimitive() || !runtime.getAsJsonPrimitive().isBoolean() || !runtime.getAsBoolean()) {
      throw new IOException("The correction was exported for an incompatible runtime target.");
    }
    final String archive = StudioCharacterProfile.str(doc, "drgn_dir");
    final String nativeClipHash = StudioCharacterProfile.str(doc, "clip_sha256");
    final Path model = StudioNativeReference.modelPath(gameFiles, profile);
    final var family = FieldFamilyCatalog.forCharacter(profile.id());
    final String authoredModel = StudioCharacterProfile.str(doc, "native_model_sha256");
    for(final var spec : StudioNativeClips.library(profile, gameFiles)) {
      final var form = StudioNativeClips.formOf(spec, profile);
      // A field motion is one animation wherever its bank is, so it is found by the model and content it was made on.
      if(family == null ? !spec.drgnDir().equals(archive) : form == null || !form.isModel(authoredModel)) {
        continue;
      }
      final var nativeClip = StudioNativeReference.readClip(spec.file(), StudioNativeClips.nativeParts(spec, profile));
      if(nativeClip.sha256.equals(nativeClipHash) && StudioNativeClips.fingerprint(nativeClip).equals(doc.get("keyframe_fingerprint").getAsString())) {
        final var clip = StudioClip.parse(rig, GSON.toJson(StudioNativeClips.toStudioClip(rigDir, rig, nativeClip, spec, rig.character,
          form == null ? profile.nativeSha256() : form.modelSha256(), form == null ? model : gameFiles.resolve(form.model()))));
        if(StudioProjectIO.parseCorrectionFile(rig, clip, doc, input).keyframes.isEmpty()) {
          throw new IOException("The saved correction has no corrective keys.");
        }
        return new Matched(new Correction(filename.substring(0, filename.length() - suffix.length()), doc), spec);
      }
    }
    throw new IOException("The saved correction does not match an available native " + profile.displayName() + (field ? " field" : " battle") + " animation.");
  }

  private static final int MAX_CORRECTION_BYTES = 16 << 20;   // as for the intake metadata documents
  private static final int MAX_CORRECTION_DEPTH = 64;         // an export is a few levels deep

  /** Something that is refused for what it is on disk, as distinct from an export that is merely incompatible. */
  static final class RejectedFile extends IOException {
    RejectedFile(final String reason) {
      super(reason);
    }
  }

  /**
   * The only way a correction export is read, for building and for listing: an ordinary file with no filesystem
   * redirection, read up to a fixed size. Nothing that fails these checks is opened.
   */
  static JsonObject readCorrection(final Path file) throws IOException {
    try {
      UserBattleReplacement.requirePlain(file, false);
    } catch(final java.nio.file.NoSuchFileException missing) {
      throw new IOException("The saved correction is missing.");
    } catch(final IOException notPlain) {
      throw new RejectedFile("not an ordinary file (link or redirected path)");
    }
    final byte[] bytes;
    if(Files.size(file) > MAX_CORRECTION_BYTES) {
      throw new RejectedFile("file is too large");
    }
    try(var in = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      bytes = in.readNBytes(MAX_CORRECTION_BYTES + 1);
    }
    if(bytes.length > MAX_CORRECTION_BYTES) {
      throw new RejectedFile("file is too large");
    }
    final String text = new String(bytes, StandardCharsets.UTF_8);
    if(nestingExceeds(text, MAX_CORRECTION_DEPTH)) {
      throw new IOException("The saved correction is nested too deeply to be an export.");
    }
    try {
      return JsonParser.parseString(text).getAsJsonObject();
    } catch(final RuntimeException | StackOverflowError unreadable) {
      throw new IOException("The saved correction is not a readable JSON export.");
    }
  }

  private static boolean nestingExceeds(final String json, final int limit) {
    int depth = 0;
    boolean quoted = false;
    for(int i = 0; i < json.length(); i++) {
      final char c = json.charAt(i);
      if(quoted) {
        if(c == '\\') {
          i++;
        } else if(c == '"') {
          quoted = false;
        }
      } else if(c == '"') {
        quoted = true;
      } else if((c == '{' || c == '[') && ++depth > limit) {
        return true;
      } else if(c == '}' || c == ']') {
        depth--;
      }
    }
    return false;
  }

  // ---- build -------------------------------------------------------------------------------------------------------------------------------------------------------------

  /** The field family forms, besides the calibrated one, whose retail model is present and unchanged in the user's game files. */
  private static List<FieldFamilyCatalog.Form> verifiedForms(final StudioNativeProfiles.Profile profile, final Path gameFiles) {
    final var family = FieldFamilyCatalog.forCharacter(profile.id());
    if(family == null || gameFiles == null) {
      return List.of();
    }
    return family.forms().stream().filter(form -> !form.id().equals(family.referenceFormId())).filter(form -> {
      try {
        StudioNativeClips.verifiedFormModel(profile, form, gameFiles);
        return true;
      } catch(final IOException | RuntimeException unavailable) {
        return false;
      }
    }).toList();
  }

  /** Narrows a form-scoped correction to the forms this package declares. A scope is never widened, and the form the correction was made on must stay in it. */
  private static void narrowScope(final JsonObject correction, final FieldFamilyCatalog.Family family, final Set<String> declared, final String name) throws IOException {
    final JsonObject activation = correction.has("activation") ? correction.getAsJsonObject("activation") : null;
    if(activation == null || !activation.has("forms")) {
      return;
    }
    final var authored = family.formByModel(StudioCharacterProfile.str(correction, "native_model_sha256"));
    if(authored == null || !declared.contains(authored.id())) {
      throw new IOException("Cannot package correction '" + name + "': the native model it was made on is not available in the game files.");
    }
    final JsonArray kept = new JsonArray();
    for(final JsonElement form : activation.getAsJsonArray("forms")) {
      if(declared.contains(form.getAsString())) {
        kept.add(form.getAsString());
      }
    }
    activation.add("forms", kept);
  }

  private static JsonObject readJson(final Path p) {
    try {
      return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** The texture of the rig as PNG bytes: a PNG is used byte for byte, any other format is decoded and written as PNG (lossless re-encoding of the decoded pixels). */
  static byte[] textureAsPng(final Path rigDir) throws IOException {
    final Path tex = StudioRig.textureFile(rigDir);
    final byte[] bytes = Files.readAllBytes(tex);
    if(tex.getFileName().toString().toLowerCase().endsWith(".png")) {
      return bytes;
    }
    final BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
    if(img == null) {
      throw new IOException("the image in " + tex.getFileName() + " cannot be decoded");
    }
    final BufferedImage rgba = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_ARGB);
    rgba.getGraphics().drawImage(img, 0, 0, null);
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(rgba, "png", out);
    return out.toByteArray();
  }

  private static String sha(final byte[] b) {
    return StudioCharacterGlb.sha256(b);
  }

  /**
   * Builds the package of a calibrated intake into {@code outputRoot/<package id>}. Rejects (IOException with the reasons) when {@link #readiness} has blockers. An existing folder with the same id
   * and identical files is reported as {@code alreadyExisted}; an existing folder with different content is never overwritten unless {@code replace} is true (it is then replaced whole).
   */
  public static Built build(final Path intakeDir, final Path gameFiles, final Path outputRoot, final List<Correction> corrections, final boolean replace) throws IOException {
    return build(intakeDir, gameFiles, outputRoot, corrections, replace, null);
  }

  static Built build(final Path intakeDir, final Path gameFiles, final Path outputRoot, final List<Correction> corrections, final boolean replace,
                     final ReplacementRequired confirmed) throws IOException {
    return StudioCharacterIntake.withCalibration(intakeDir, cal -> buildLocked(cal.getParent(), gameFiles, outputRoot, corrections, replace, confirmed));
  }

  private static Built buildLocked(final Path intakeDir, final Path gameFiles, final Path outputRoot, final List<Correction> corrections,
                                 final boolean replace, final ReplacementRequired confirmed) throws IOException {
    final List<Correction> corr = corrections == null ? List.of() : corrections;
    final Check check = readiness(intakeDir, gameFiles, corr);
    if(!check.ok()) {
      throw new IOException("The package was not built:\n- " + String.join("\n- ", check.blockers()));
    }
    StudioCharacterIntake.checkOutputRoot(outputRoot);
    final StudioCharacterIntake.Intake in = StudioCharacterIntake.open(intakeDir);
    final Path rigDir = StudioCharacterIntake.calibratedRigDir(in.dir);
    final var np = StudioNativeProfiles.byId(in.profileId);
    final var prof = StudioCharacterProfile.read(in.dir);
    final JsonObject rigManifest = readJson(rigDir.resolve("manifest.json"));
    final JsonObject bind = readJson(rigDir.resolve("bind.json"));
    final JsonObject cal = readJson(in.dir.resolve("calibrated").resolve("calibration.json"));

    // payload bytes (the calibrated rig files unchanged; the texture as PNG)
    final TreeMap<String, byte[]> payload = new TreeMap<>();
    for(final String f : new String[] {"bind.json", "mesh.trls", "native-weights.bin", "weight-derivative.json"}) {
      payload.put(f, Files.readAllBytes(rigDir.resolve(f)));
    }
    final byte[] png = textureAsPng(rigDir);
    payload.put("basecolor.png", png);
    final JsonObject engineManifest = new JsonObject();
    engineManifest.addProperty("version", 1);
    engineManifest.addProperty("baseline_commit", ENGINE_BASELINE);
    engineManifest.addProperty("character", np.id());
    engineManifest.addProperty("source_sha256", in.sourceSha256);
    engineManifest.addProperty("native_sha256", np.nativeSha256());
    engineManifest.addProperty("vertices", rigManifest.get("vertices").getAsInt());
    engineManifest.addProperty("triangles", rigManifest.get("triangles").getAsInt());
    final JsonObject payloadFiles = new JsonObject();
    for(final var e : payload.entrySet()) {
      payloadFiles.addProperty(e.getKey(), sha(e.getValue()));
    }
    engineManifest.add("files", payloadFiles);
    engineManifest.addProperty("studio_only_imported", true);
    engineManifest.addProperty("intake_id", in.id);
    engineManifest.addProperty("calibration_version", prof.calibrationVersion);
    engineManifest.addProperty("status", "Development package of an imported character made by LOD Character Studio. Not an approved production character and not a distributable mod.");
    final byte[] manifestBytes = GSON.toJson(engineManifest).getBytes(StandardCharsets.UTF_8);
    payload.put("manifest.json", manifestBytes);

    // corrections: the character field names the replaced character (what the game's loader expects); the source hash keeps them tied to this model
    final TreeMap<String, byte[]> corrFiles = new TreeMap<>();
    final JsonArray corrList = new JsonArray();
    final String packagedCalibration = corr.isEmpty() ? "" : BattleCalibrationFingerprint.of(payload.get("bind.json"),
      sha(payload.get("mesh.trls")), payload.get("native-weights.bin"));
    final BattleCharacters.Entry battle = BattleCharacters.byId(np.id());
    final FieldFamilyCatalog.Family fieldFamily = FieldFamilyCatalog.forCharacter(np.id());
    final boolean dartField = fieldFamily != null;
    final List<FieldFamilyCatalog.Form> extraForms = verifiedForms(np, gameFiles);
    final Set<String> declaredForms = new LinkedHashSet<>();
    if(dartField) {
      declaredForms.add(fieldFamily.referenceFormId());
      extraForms.forEach(form -> declaredForms.add(form.id()));
    }
    for(final Correction c : corr) {
      final JsonObject doc = c.document().deepCopy();
      final String why = correctionProblem(doc, in, np, packagedCalibration);
      if(why != null) {
        throw new IOException("Cannot package correction '" + c.name() + "': " + why);
      }
      doc.addProperty("character", np.id());
      doc.addProperty("rig_dir", "package:payload");
      if(battle != null || dartField) {
        doc.remove("native_anim_file");
      }
      if(dartField) {
        narrowScope(doc, fieldFamily, declaredForms, c.name());
      }
      final byte[] b = GSON.toJson(doc).getBytes(StandardCharsets.UTF_8);
      final String name = c.name().toLowerCase().replaceAll("[^a-z0-9-]+", "-").replaceAll("^-+|-+$", "") + ".animcorr.json";
      if(corrFiles.containsKey(name)) {
        throw new IOException("Two corrections have the same name: " + name);
      }
      corrFiles.put(name, b);
      final JsonObject entry = new JsonObject();
      entry.addProperty("file", "corrections/" + name);
      final JsonObject act = doc.has("activation") ? doc.getAsJsonObject("activation") : null;
      final String slotLabel = act != null && act.has("battle_slot")
        ? act.get("battle_slot").getAsString()
        : act != null && act.has("slot") ? "field slot " + act.get("slot").getAsString() : "?";
      entry.addProperty("clip_label", doc.has("addition_id") ? doc.get("addition_id").getAsString() + " slot " + slotLabel : dartField ? slotLabel : c.name());
      entry.addProperty("keyframe_fingerprint", doc.get("keyframe_fingerprint").getAsString());
      entry.addProperty("sha256", sha(b));
      corrList.add(entry);
    }

    final String idCore = in.id + "-it" + prof.iteration + "-" + StudioCharacterProfile.abbreviate(prof.rigFingerprint).substring(0, 10);
    final StringBuilder corrId = new StringBuilder();
    corrFiles.forEach((k, v) -> corrId.append(k).append(sha(v)));
    final String packageId = corrFiles.isEmpty() ? idCore : idCore + "-c" + sha(corrId.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 6);

    final TreeMap<String, String> fileHashes = new TreeMap<>();
    payload.forEach((k, v) -> fileHashes.put("payload/" + k, sha(v)));
    corrFiles.forEach((k, v) -> fileHashes.put("corrections/" + k, sha(v)));

    final JsonObject pkg = new JsonObject();
    pkg.addProperty("format", FORMAT);
    pkg.addProperty("version", VERSION);
    pkg.addProperty("package_version", PACKAGE_VERSION);
    final JsonObject identity = new JsonObject();
    identity.addProperty("package_id", packageId);
    identity.addProperty("imported_character_id", in.id);
    identity.addProperty("display_name", in.displayName);
    identity.addProperty("series", prof.series);
    identity.addProperty("iteration", prof.iteration);
    identity.addProperty("label", prof.label);
    identity.addProperty("profile_identity", prof.identity());
    pkg.add("identity", identity);
    final JsonObject replaces = new JsonObject();
    replaces.addProperty("character", np.id());
    replaces.addProperty("domain", StudioNativeProfiles.domain(np));
    replaces.addProperty("display_name", np.displayName());
    replaces.addProperty("char_id", SUPPORTED.get(np.id()));
    replaces.addProperty("native_model_sha256", np.nativeSha256());
    replaces.addProperty("native_fingerprint", bind.get("native_fingerprint").getAsString());
    replaces.addProperty("native_parts", bind.get("native_parts").getAsInt());
    replaces.addProperty("native_profile_identity", np.identity());
    if(!extraForms.isEmpty()) {
      // The same body also replaces the other native models of the field family; no weapon or original model is packaged.
      final JsonArray forms = new JsonArray();
      for(final FieldFamilyCatalog.Form extra : extraForms) {
        final JsonObject form = new JsonObject();
        form.addProperty("form", extra.id());
        form.addProperty("native_model_sha256", extra.modelSha256());
        form.addProperty("native_fingerprint", extra.fingerprint());
        form.addProperty("native_parts", extra.parts());
        if(extra.animationMember() >= 0) {
          form.addProperty("animation_member", extra.animationMember());
        }
        forms.add(form);
      }
      replaces.add("native_forms", forms);
    }
    pkg.add("replaces", replaces);
    final JsonObject source = new JsonObject();
    source.addProperty("file_name", in.sourceFileName);
    source.addProperty("sha256", in.sourceSha256);
    source.addProperty("note", "The original GLB is not part of the package.");
    pkg.add("source", source);
    final JsonObject calibration = new JsonObject();
    calibration.addProperty("version", prof.calibrationVersion);
    calibration.addProperty("mapper_version", prof.mapperVersion);
    calibration.addProperty("rig_fingerprint", prof.rigFingerprint);
    calibration.addProperty("mapping_fingerprint", prof.mappingFingerprint);
    calibration.addProperty("scale", prof.scale);
    calibration.addProperty("stray_cleanup", prof.strayCleanup);
    calibration.addProperty("torn_skin_repair_mode", prof.repairMode);
    calibration.addProperty("torn_skin_repair_applied", prof.tornSkinRepairApplied);
    calibration.addProperty("weight_derivative_sha256", prof.weightDerivativeSha256);
    pkg.add("calibration", calibration);
    pkg.addProperty("payload_dir", "payload");
    final JsonObject texture = new JsonObject();
    texture.addProperty("source_file", StudioRig.textureFile(rigDir).getFileName().toString());
    texture.addProperty("source_sha256", sha(Files.readAllBytes(StudioRig.textureFile(rigDir))));
    texture.addProperty("packaged_file", "payload/basecolor.png");
    texture.addProperty("packaged_sha256", sha(png));
    texture.addProperty("derivative", StudioRig.textureFile(rigDir).getFileName().toString().toLowerCase().endsWith(".png") ? "byte for byte" : "decoded from the model's own image and written as PNG (the game loads PNG)");
    pkg.add("texture", texture);
    pkg.add("corrections", corrList);
    final JsonObject weapon = new JsonObject();
    weapon.addProperty("imported_weapon", false);
    weapon.addProperty("note", dartField ? "No weapon is packaged. In the armed field models the game supplies the weapon."
      : "Weapon selection is independent. Install a battle weapon from the Weapon tab or keep the default.");
    pkg.add("weapon", weapon);
    final JsonObject engine = new JsonObject();
    engine.addProperty("baseline_commit", ENGINE_BASELINE);
    engine.addProperty("loader", battle != null ? battle.displayName() + " Battle Replacement in compatible Play HD"
      : dartField ? fieldName(np) + " Field Replacement in compatible Play HD"
      : "HdBattleMod via -Dimported.battle.package=<this folder> (development opt-in)");
    engine.addProperty("distributable_mod", false);
    engine.addProperty("scope", dartField
      ? "field, " + fieldName(np) + " only; native forms: " + String.join(", ", declaredForms)
      : "battle, normal form, the replaced character only");
    pkg.add("engine", engine);
    final JsonObject files = new JsonObject();
    fileHashes.forEach(files::addProperty);
    pkg.add("files", files);
    final JsonObject validation = new JsonObject();
    validation.addProperty("passed", true);
    validation.add("checks", arr(check.passed()));
    validation.add("warnings", arr(check.warnings()));
    pkg.add("validation", validation);
    pkg.addProperty("note", (battle != null || dartField) ? "Choose Activate Replacement or Disable Replacement in Studio for the next Play HD launch."
      : "No original game file is included. Remove the development opt-in to restore the production character.");
    final byte[] pkgBytes = GSON.toJson(pkg).getBytes(StandardCharsets.UTF_8);
    final String readme = readme(packageId, dartField ? fieldName(np) : np.displayName(), battle, dartField);

    return AssetPublication.locked(outputRoot.resolve(packageId), target -> {
      AssetPublication.recover(target, StudioCharacterPackage::verifyStagedPackage, path -> { });
      final String revision = AssetPublication.revision(target);
      if(confirmed != null && (!confirmed.target.equals(target) || !confirmed.revision.equals(revision))) {
        throw new IOException("The package changed while replacement was being confirmed. Build again to review the current destination.");
      }
      if(sameContent(target, pkgBytes, readme)) {
        return new Built(target, pkg, true, check);
      }
      if(!revision.isEmpty() && !replace) {
        throw new ReplacementRequired(target, revision);
      }
      AssetPublication.publish(target, revision, stage -> {
        Files.createDirectory(stage.resolve("payload"));
        for(final var e : payload.entrySet()) {
          Files.write(stage.resolve("payload").resolve(e.getKey()), e.getValue());
        }
        if(!corrFiles.isEmpty()) {
          Files.createDirectory(stage.resolve("corrections"));
          for(final var e : corrFiles.entrySet()) {
            Files.write(stage.resolve("corrections").resolve(e.getKey()), e.getValue());
          }
        }
        Files.write(stage.resolve("package.json"), pkgBytes);
        Files.writeString(stage.resolve("README-PACKAGE.txt"), readme, StandardCharsets.UTF_8);
      }, stage -> {
        verifyStagedPackage(stage);
        if(!readme.equals(Files.readString(stage.resolve("README-PACKAGE.txt"), StandardCharsets.UTF_8))) {
          throw new IOException("The staged package README could not be verified: " + stage);
        }
      }, path -> { });
      return new Built(target, pkg, false, check);
    });
  }

  private static void verifyStagedPackage(final Path dir) throws IOException {
    ImportedBattlePackageIntegrity.verify(dir);
  }

  private static JsonArray arr(final List<String> l) {
    final JsonArray a = new JsonArray();
    l.forEach(a::add);
    return a;
  }

  private static boolean sameContent(final Path target, final byte[] pkgBytes, final String readme) {
    try {
      final Path root = ImportedBattlePackageIntegrity.verify(target).root();
      return java.util.Arrays.equals(Files.readAllBytes(root.resolve("package.json")), pkgBytes)
        && readme.equals(Files.readString(root.resolve("README-PACKAGE.txt"), StandardCharsets.UTF_8));
    } catch(final IOException e) {
      return false;
    }
  }

  /** "Lavitz (Field)" -> "Lavitz". */
  private static String fieldName(final StudioNativeProfiles.Profile profile) {
    return profile.displayName().replace(" (Field)", "");
  }

  private static String readme(final String id,final String replaced, final BattleCharacters.Entry battle, final boolean dartField) {
    if(dartField) {
      return replaced + " field replacement " + id + "\n\n"
        + "In LOD Character Studio, use Package > Activate Replacement. Then start the compatible Play HD launcher.\n"
        + "To restore the built-in HD " + replaced + ", use Disable Replacement and restart Play HD. Play Native always uses the original " + replaced + ".\n"
        + "This local package contains the imported field body and any included correction exports.\n"
        + "package.json lists the native field models it replaces. Other models of this character (for example Dragoon, child and world map) are unchanged.\n";
    }
    if(battle != null) {
      return battle.displayName() + " battle replacement " + id + "\n\n"
        + "In LOD Character Studio, use Package > Activate Replacement. Then start the compatible Play HD launcher.\n"
        + "To restore the built-in HD " + battle.displayName() + ", use Disable Replacement and restart Play HD. Play Native always uses the original " + battle.displayName() + ".\n"
        + "This local package contains the imported battle body and any included correction exports. The game supplies the animation"
        + (battle.weapon() == BattleCharacters.Weapon.FISTS ? "; " + battle.displayName() + " fights bare-handed.\n" : " and the " + battle.weaponName() + ".\n");
    }
    return "Development package " + id + " (LOD Character Studio, Phase 12C)\n\n"
      + "This replaces " + replaced + " in BATTLE ONLY in a development Severed Chains build. It is not a distributable mod and nothing is installed.\n"
      + "It contains no original game file.\n\n"
      + "TEST: start the development game with  -Dimported.battle.package=\"<this folder>\"\n"
      + "      (the harness: engine\\Severed-Chains\\tools\\hdbattle\\Run-ImportedPackage.ps1 -Package \"<this folder>\")\n"
      + "DISABLE: start the game without that property. The production character is back; no file was changed, nothing has to be restored or recompiled.\n"
      + "The game keeps the original character's native animations, battle scripts, Additions and damage. If anything does not match the original model, the game logs it and keeps the production character.\n";
  }

  // ---- validation of a built package ---------------------------------------------------------------------------------------------------------------------------------

  /** Reopens a package, recovering an interrupted Studio replacement first if necessary. */
  public static Check validatePackage(final Path dir) {
    try {
      final Path target = dir.toAbsolutePath().normalize();
      final JsonObject pkg;
      if(AssetPublication.exists(AssetPublication.previous(target))) {
        pkg = AssetPublication.locked(target, path -> {
          AssetPublication.recover(path, StudioCharacterPackage::verifyStagedPackage, published -> { });
          return ImportedBattlePackageIntegrity.verify(path).manifest();
        });
      } else {
        pkg = ImportedBattlePackageIntegrity.verify(target).manifest();
      }
      final List<String> warn = new ArrayList<>();
      if(pkg.get("validation") instanceof JsonObject validation && validation.get("warnings") instanceof JsonArray warnings) {
        for(final JsonElement item : warnings) {
          if(item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
            warn.add(item.getAsString());
          }
        }
      }
      return new Check(List.of(), warn, List.of("All declared files, their hashes and the package identity were verified."));
    } catch(final IOException e) {
      return new Check(List.of(e.getMessage()), List.of(), List.of());
    }
  }

  /** Whether a package still belongs to the intake's current calibration: null when it does, else the reason it is stale. */
  public static String staleReason(final Path packageDir, final Path intakeDir) {
    try {
      final JsonObject pkg = ImportedBattlePackageIntegrity.verify(packageDir).manifest();
      final var prof = StudioCharacterProfile.read(intakeDir);
      if(pkg == null || prof == null) {
        return "The package or the character's profile cannot be read.";
      }
      if(!pkg.getAsJsonObject("calibration").get("rig_fingerprint").getAsString().equals(prof.rigFingerprint)) {
        return "The character was recalibrated or changed after this package was built (rig fingerprint differs).";
      }
      if(!pkg.getAsJsonObject("source").get("sha256").getAsString().equals(prof.sourceSha256)) {
        return "The package was built from another model file.";
      }
      return null;
    } catch(final IOException | RuntimeException e) {
      return e.getMessage();
    }
  }
}
