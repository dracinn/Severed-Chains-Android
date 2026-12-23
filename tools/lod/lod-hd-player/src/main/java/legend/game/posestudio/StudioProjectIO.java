package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import legend.game.combat.hd.BattleCalibrationFingerprint;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Versioned, backward-compatible save/reload and export for HD Pose Studio animation projects
 * ({@code hd-pose-studio-project} v1) and data-driven correction packages ({@code hd-pose-studio-correction} v1).
 */
public final class StudioProjectIO {
  public static final int VERSION = 1;
  public static final String PROJECT_FORMAT = "hd-pose-studio-project";
  public static final String CORRECTION_FORMAT = "hd-pose-studio-correction";

  public record LoadedProject(StudioClip clip, StudioCorrectionLayer layer, BaselineRefs baselineRefs) {
    public LoadedProject(final StudioClip clip, final StudioCorrectionLayer layer) {
      this(clip, layer, null);
    }
  }

  /** Result of a confirmed correction export: where it went and what it contains. */
  public record ExportResult(Path file, int keyCount, long bytes, boolean overwrote) { }

  private StudioProjectIO() { }

  public static void writeProject(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final Path target) throws IOException {
    writeProject(rig, clip, layer, weapon, null, target);
  }

  public static void writeProject(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final StudioWeaponConstraint constraint, final Path target) throws IOException {
    writeProject(rig, clip, layer, weapon, constraint, null, target);
  }

  public static void writeProject(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final StudioWeaponConstraint constraint, final BaselineRefs refs, final Path target) throws IOException {
    writeProject(rig, clip, layer, weapon, constraint, refs, null, target);
  }

  /** Phase 10: {@code contacts} is optional editor-project metadata (never written to a correction file); it is omitted when there is nothing to save, so older readers and files are unaffected. */
  public static void writeProject(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final StudioWeaponConstraint constraint, final BaselineRefs refs, final StudioContacts contacts, final Path target) throws IOException {
    final JsonObject doc = projectJson(rig, clip, layer, weapon, constraint, refs, contacts);
    saveProjectDocument(rig, target, AuthoringFile.read(target).revision(), doc);
  }

  static String saveProjectDocument(final StudioRig rig, final Path target, final String expected, final JsonObject doc) throws IOException {
    return AuthoringFile.save(target, expected, encode(doc), bytes -> {
      final JsonObject json = decode(bytes);
      final LoadedProject loaded = parseProject(rig, json, target, null, null);
      parseDraft(rig, json, loaded.clip());
    });
  }

  static byte[] encode(final JsonObject doc) {
    return new GsonBuilder().setPrettyPrinting().create().toJson(doc).getBytes(StandardCharsets.UTF_8);
  }

  static JsonObject decode(final byte[] bytes) throws IOException {
    if(bytes == null) {
      throw new IOException("File is missing");
    }
    try(var reader = new JsonReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)))) {
      reader.setStrictness(Strictness.STRICT);
      final JsonObject doc = JsonParser.parseReader(reader).getAsJsonObject();
      if(reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
        throw new IOException("Unexpected data after the document");
      }
      return doc;
    }
  }

  static JsonObject projectJson(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final StudioWeaponConstraint constraint, final BaselineRefs refs, final StudioContacts contacts) {
    final String domain = clip != null ? clip.domain : (rig.isBattleRig ? "battle" : "field");
    final JsonObject o = new JsonObject();
    o.addProperty("version", VERSION);
    o.addProperty("format", PROJECT_FORMAT);
    o.addProperty("domain", domain);
    o.addProperty("character", rig.character);
    o.addProperty("source_sha256", rig.sourceSha);
    o.addProperty("rig_dir", rig.rigDir.toString());
    o.addProperty("rig_version", rig.bindVersion);
    if(!rig.rigFingerprint.isEmpty()) {
      o.addProperty("rig_fingerprint", rig.rigFingerprint);
    }
    if(weapon != null) {
      o.addProperty("weapon_name", weapon.name);
      if(!weapon.manifestSha256.isEmpty()) {
        o.addProperty("weapon_sha256", weapon.manifestSha256);
      }
      if(weapon.imported) {
        o.addProperty("weapon_imported", true);
      }
      o.addProperty("hand_joint", weapon.handJoint);
    }
    o.add("clip", clip.toJson(rig));
    o.add("correction_layer", correctionToJson(rig, clip, layer, weapon));
    if(constraint != null && constraint.hasAnyData()) {
      o.add("weapon_constraints", constraint.toJson());
    }
    if(refs != null) {
      o.add("baseline_refs", refs.toJson());
    }
    if(contacts != null && contacts.hasAnyData()) {
      o.add("contacts", contacts.toJson());
    }
    return o;
  }

  /**
   * Confirmed correction export: refuses an empty correction layer and the protected installation, protects an existing file unless {@code overwrite}, and reports the written path and key count.
   * Throws {@link java.nio.file.FileAlreadyExistsException} (nothing written) when the target exists and overwrite is not allowed.
   */
  public static ExportResult exportCorrection(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final StudioCorrectionLayer.Scope scope, final Path target, final boolean overwrite) throws IOException {
    final Path abs = target.toAbsolutePath().normalize();
    if(abs.toString().replace('\\', '/').toLowerCase().contains("/severed_chains_windows/")) {
      throw new IOException("Refusing to write into the protected installation: " + abs);
    }
    final String expected = AuthoringFile.read(abs).revision();
    if(!expected.isEmpty() && !overwrite) {
      throw new java.nio.file.FileAlreadyExistsException(abs.toString());
    }
    return exportCorrection(rig, clip, layer, weapon, scope, abs, expected);
  }

  static ExportResult exportCorrection(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon,
                                       final StudioCorrectionLayer.Scope scope, final Path abs, final String expected) throws IOException {
    requireGameCorrection(rig, clip, weapon);
    if(layer.keyframes.isEmpty()) {
      throw new IOException("No corrective keys to export (add or bake keys first)");
    }
    final byte[] bytes = encode(buildCorrectionPackage(rig, clip, layer, weapon, scope));
    AuthoringFile.save(abs, expected, bytes, StudioProjectIO::decode);
    return new ExportResult(abs, layer.keyframes.size(), bytes.length, !expected.isEmpty());
  }

  public static void writeCorrectionPackage(
    final StudioRig rig,
    final StudioClip clip,
    final StudioCorrectionLayer layer,
    final StudioWeapon weapon,
    final StudioCorrectionLayer.Scope scope,
    final Path target
  ) throws IOException {
    requireGameCorrection(rig, clip, weapon);
    final byte[] bytes = encode(buildCorrectionPackage(rig, clip, layer, weapon, scope));
    AuthoringFile.save(target, AuthoringFile.read(target).revision(), bytes, StudioProjectIO::decode);
  }

  private static void requireGameCorrection(final StudioRig rig, final StudioClip clip, final StudioWeapon weapon) throws IOException {
    final String problem = ReplaySupport.correctionProblem(rig, clip, weapon);
    if(problem != null) {
      throw new IOException(problem);
    }
  }

  /** Correction export and live preview require an exact active weapon identity. */
  public static final String IMPORTED_WEAPON_NO_EXPORT = "Save and activate this exact rigid weapon for the matching battle character first. Bows support body-only replay.";

  /**
   * Phase 12A weapon identity check for opening a project. Returns a reason when the project was authored for a different weapon than the one now loaded and either side is an imported weapon
   * (so a correction made for one weapon is never silently attached to another); null when it is fine or the project carries no weapon identity. Existing production behaviour is unchanged.
   */
  public static String weaponIdentityProblem(final Path projectFile, final StudioWeapon weapon) throws IOException {
    final JsonObject o = JsonParser.parseString(Files.readString(projectFile)).getAsJsonObject();
    return weaponIdentityProblem(o, weapon);
  }

  static String weaponIdentityProblem(final JsonObject o, final StudioWeapon weapon) {
    final JsonObject layer = o;
    final boolean projImported = layer.has("weapon_imported") && layer.get("weapon_imported").getAsBoolean();
    final boolean activeImported = weapon != null && weapon.imported;
    if(!projImported && !activeImported) {
      return null;
    }
    final String projName = layer.has("weapon_name") ? layer.get("weapon_name").getAsString() : (o.has("weapon_name") ? o.get("weapon_name").getAsString() : "");
    final String projSha = layer.has("weapon_sha256") ? layer.get("weapon_sha256").getAsString() : "";
    if(projSha.isEmpty() && projName.isEmpty()) {
      return null;
    }
    if(weapon == null) {
      return "This project was made with the imported weapon '" + projName + "', but no weapon is loaded.";
    }
    if(projSha.isEmpty()) {
      return "This project was made with the weapon '" + projName + "' and carries no weapon identity, so it cannot be matched to the imported weapon '" + weapon.name + "'.";
    }
    if(!projSha.equals(weapon.manifestSha256)) {
      return "This project was made with a different weapon ('" + projName + "', identity " + projSha.substring(0, Math.min(12, projSha.length())) + ") than the one loaded ('" + weapon.name + "', identity "
        + weapon.manifestSha256.substring(0, Math.min(12, weapon.manifestSha256.length())) + "). Its weapon corrections are not applied to this weapon.";
    }
    return null;
  }

  /**
   * The complete correction document that Export Correction writes, as an in-memory object (Phase 11B: the live preview sends exactly this document, so the game validates the same thing a file would be).
   * Nothing is written anywhere.
   */
  public static JsonObject buildCorrectionPackage(
    final StudioRig rig,
    final StudioClip clip,
    final StudioCorrectionLayer layer,
    final StudioWeapon weapon,
    final StudioCorrectionLayer.Scope scope
  ) {
    if(weapon != null && weapon.imported && !ReplaySupport.verifiedWeapon(rig, clip, weapon)) {
      throw new IllegalStateException(IMPORTED_WEAPON_NO_EXPORT);
    }
    // The development package workflow can export imported corrections with verified calibration.
    if(clip != null) {
      final String problem = ReplaySupport.correctionIdentityProblem(rig, clip);
      if(problem != null) {
        throw new IllegalStateException(problem);
      }
    }
    final String domain = clip != null ? clip.domain : (rig.isBattleRig ? "battle" : "field");
    final JsonObject o = correctionToJson(rig, clip, layer, weapon,
      "battle".equalsIgnoreCase(domain) || ReplaySupport.supportsImportedDartField(rig));   // field files keep their existing weapon semantics
    o.addProperty("version", VERSION);
    o.addProperty("format", CORRECTION_FORMAT);
    o.addProperty("domain", domain);
    if("battle".equalsIgnoreCase(domain) || ReplaySupport.supportsImportedDartField(rig)) {
      o.addProperty("runtime_replay_supported", ReplaySupport.supportsImportedDartAny(rig));
      final String calFp = clip != null ? clip.calibrationFingerprint() : rig.calibrationFingerprint;
      if(calFp != null && !calFp.isBlank()) {
        o.addProperty(BattleCalibrationFingerprint.KEY, calFp);
      }
    }
    o.addProperty("character", ReplaySupport.supportsImportedDartAny(rig) ? rig.importedNativeCharacter : rig.character);
    o.addProperty("source_sha256", rig.sourceSha);
    o.addProperty("rig_dir", rig.rigDir.toString());
    if(clip != null) {
      if(!clip.nativeModelSha.isEmpty()) o.addProperty("native_model_sha256", clip.nativeModelSha);
      if(!clip.clipSha.isEmpty()) o.addProperty("clip_sha256", clip.clipSha);
      if(!clip.nativeAnimFile.isEmpty()) o.addProperty("native_anim_file", clip.nativeAnimFile);
      if(!clip.battleClipType.isEmpty()) o.addProperty("battle_clip_type", clip.battleClipType);
      if(!clip.additionId.isEmpty()) o.addProperty("addition_id", clip.additionId);
      if(!clip.drgnDir.isEmpty()) o.addProperty("drgn_dir", clip.drgnDir);
      if(!clip.keyframeFingerprint.isEmpty()) o.addProperty("keyframe_fingerprint", clip.keyframeFingerprint);
      o.addProperty("total_frames", clip.totalFrames);
      o.addProperty("keyframe_count", clip.keyframeCount());
      o.addProperty("fps", clip.fps);
      final JsonObject act = new JsonObject();
      act.addProperty("domain", domain);
      if(!clip.clipSha.isEmpty()) act.addProperty("clip_sha256", clip.clipSha);
      if(clip.cut >= 0) act.addProperty("cut", clip.cut);
      if(clip.scene >= 0) act.addProperty("scene", clip.scene);
      if(clip.slot >= 0) act.addProperty(clip.isBattle() ? "battle_slot" : "slot", clip.slot);
      if(!clip.isBattle() && clip.fieldActorSlot() >= 0) act.addProperty("actor_slot", clip.fieldActorSlot());
      if(!clip.additionId.isEmpty()) act.addProperty("addition_id", clip.additionId);
      if(!clip.drgnDir.isEmpty()) act.addProperty("drgn_dir", clip.drgnDir);
      if(!clip.keyframeFingerprint.isEmpty()) act.addProperty("keyframe_fingerprint", clip.keyframeFingerprint);
      addFieldScope(rig, clip, act);
      o.add("activation", act);
    }
    if(weapon != null) {
      o.addProperty("weapon_name", weapon.name);
      if(!weapon.manifestSha256.isEmpty()) {
        o.addProperty("weapon_sha256", weapon.manifestSha256);
      }
      o.addProperty("hand_joint", weapon.handJoint);
    }
    if(scope != null) {
      // ROOT_TRANSLATION_ONLY is a battle scope; a field loader does not know it, so a field file carries the closest field scope name instead
      o.addProperty("scope", scope == StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY && !"battle".equalsIgnoreCase(domain) ? StudioCorrectionLayer.Scope.SELECTED_REGION.name() : scope.name());
    }
    return o;
  }

  /**
   * An imported field correction follows the animation's content, whatever slot number a cut gives it, so it names where it may apply: the field family and the forms that hold the same weapon as the one
   * it was made on. The game still requires the exact calibration and keyframes. A game build without form scoping refuses the file instead of applying it more widely.
   */
  private static void addFieldScope(final StudioRig rig, final StudioClip clip, final JsonObject activation) {
    if(!ReplaySupport.supportsImportedDartField(rig) || clip.isBattle() || clip.keyframeFingerprint.isEmpty()) {
      return;
    }
    final var family = legend.game.combat.hd.FieldFamilyCatalog.forCharacter(rig.importedNativeCharacter);
    final var authored = family.formByModel(clip.nativeModelSha);
    if(authored == null) {
      return;
    }
    final var forms = new com.google.gson.JsonArray();
    family.formIdsWithWeapon(authored.weapon()).forEach(forms::add);
    activation.addProperty("family", family.id());
    activation.add("forms", forms);
    activation.remove("actor_slot");
  }

  /** Loads an exported {@code .animcorr.json} correction file into an editable {@link StudioCorrectionLayer} after verifying character, source and clip identity. */
  public static StudioCorrectionLayer loadCorrectionFile(final StudioRig rig, final StudioClip clip, final Path file) throws IOException {
    final JsonObject o = decode(Files.readAllBytes(file));
    return parseCorrectionFile(rig, clip, o, file);
  }

  static StudioCorrectionLayer parseCorrectionFile(final StudioRig rig, final StudioClip clip, final JsonObject o, final Path file) throws IOException {
    if(!o.has("version") || o.get("version").getAsInt() != VERSION || !o.has("format") || !CORRECTION_FORMAT.equals(o.get("format").getAsString())) {
      throw new IOException("Not a LOD Character Studio correction file: " + file.getFileName());
    }
    final boolean importedDart = ReplaySupport.supportsImportedDartAny(rig);
    final String expectedImportedDomain = ReplaySupport.supportsImportedDartField(rig) ? "field" : "battle";
    final boolean characterMatches = sameString(o, "character", rig.character)
      || importedDart && sameString(o, "character", rig.importedNativeCharacter)
      || !rig.imported && o.has("character") && rig.character.equalsIgnoreCase(o.get("character").getAsString());
    if(!characterMatches || !sameString(o, "source_sha256", rig.sourceSha)) {
      throw new IOException("Correction file does not match the loaded character or source model.");
    }
    if(importedDart && (clip == null || ReplaySupport.correctionIdentityProblem(rig, clip) != null
      || !sameString(o, "domain", expectedImportedDomain) || !sameString(o, BattleCalibrationFingerprint.KEY, rig.calibrationFingerprint)
      || !sameString(o, "native_model_sha256", clip.nativeModelSha) // clip identity was already validated against the rig (a model of its field family)
      || !sameString(o, "keyframe_fingerprint", clip.keyframeFingerprint)
      || !o.has("keyframe_count") || o.get("keyframe_count").getAsInt() != clip.keyframeCount()
      || !o.has("total_frames") || o.get("total_frames").getAsInt() != clip.totalFrames)) {
      throw new IOException("Correction file needs the matching imported calibration, native model and animation.");
    }
    if(clip != null && !clip.keyframeFingerprint.isEmpty() && o.has("keyframe_fingerprint")
      && !clip.keyframeFingerprint.equals(o.get("keyframe_fingerprint").getAsString())) {
      throw new IOException("Correction file is for a different animation clip.");
    }
    final StudioCorrectionLayer layer = parseCorrection(rig, o);
    if(clip != null) {
      for(final var key : layer.keyframes) {
        if(!Float.isFinite(key.keyPos) || key.keyPos < 0 || key.keyPos > clip.keyframeCount() - 1) {
          throw new IOException("Correction key outside the loaded clip.");
        }
      }
    }
    return layer;
  }

  private static boolean sameString(final JsonObject object, final String key, final String expected) {
    final var value = object.get(key);
    return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && expected.equals(value.getAsString());
  }

  static StudioCorrectionLayer importCorrection(final StudioRig rig, final StudioClip clip, final JsonObject json, final Path file) throws IOException {
    final StudioCorrectionLayer layer = parseCorrectionFile(rig, clip, json, file);
    if(layer.keyframes.isEmpty()) {
      throw new IOException("The correction contains no corrective keys.");
    }
    if(!Float.isFinite(layer.blendInStart) || !Float.isFinite(layer.blendInEnd) || !Float.isFinite(layer.blendOutStart)
      || !Float.isFinite(layer.blendOutEnd) || !Float.isFinite(layer.strength)) {
      throw new IOException("The correction contains invalid blend settings.");
    }
    for(final JsonElement element : json.getAsJsonArray("keyframes")) {
      final JsonObject key = element.getAsJsonObject();
      if(key.has("active_joints")) {
        for(final JsonElement joint : key.getAsJsonArray("active_joints")) {
          if(rig.indexOf(joint.getAsString()) < 0) {
            throw new IOException("The correction uses an unknown joint " + joint.getAsString() + ".");
          }
        }
      }
    }
    return layer;
  }

  public static LoadedProject loadProject(final StudioRig rig, final Path file) throws IOException {
    return loadProject(rig, file, null);
  }

  public static LoadedProject loadProject(final StudioRig rig, final Path file, final StudioWeaponConstraint outConstraint) throws IOException {
    return loadProject(rig, file, outConstraint, null);
  }

  /** Phase 10: {@code outContacts} (optional) receives the saved contacts, or an empty set when the project has none (an older project behaves exactly as before). */
  public static LoadedProject loadProject(final StudioRig rig, final Path file, final StudioWeaponConstraint outConstraint, final StudioContacts outContacts) throws IOException {
    return parseProject(rig, decode(Files.readAllBytes(file)), file, outConstraint, outContacts);
  }

  /** {@code edited} names the channels the user changed; null in a project saved before the list existed. {@code frame} is the draft as stored. */
  record Draft(StudioPose pose, float key, com.google.gson.JsonArray edited, JsonObject frame) { }

  static Draft parseDraft(final StudioRig rig, final JsonObject json, final StudioClip clip) throws IOException {
    final JsonObject frame = json.getAsJsonObject("frame_draft");
    if(frame == null) {
      return null;
    }
    final float key = frame.get("key_pos").getAsFloat();
    if(!Float.isFinite(key) || key < 0 || key > clip.keyframeCount() - 1) {
      throw new IOException("Invalid frame draft position");
    }
    final com.google.gson.JsonElement edited = frame.get("edited");
    if(edited != null) {
      if(!edited.isJsonArray() || !edited.getAsJsonArray().asList().stream().allMatch(e -> e.isJsonPrimitive() && e.getAsJsonPrimitive().isString())) {
        throw new IOException("Invalid frame draft channel list");
      }
    }
    return new Draft(StudioPose.parsePoseFields(rig, frame), key, edited == null ? null : edited.getAsJsonArray(), frame);
  }

  static LoadedProject parseProject(final StudioRig rig, final JsonObject o, final Path file, final StudioWeaponConstraint outConstraint, final StudioContacts outContacts) throws IOException {
    if(o.get("version").getAsInt() != VERSION || !PROJECT_FORMAT.equals(o.get("format").getAsString())) {
      throw new IOException("Not a LOD Character Studio project file: " + file.getFileName());
    }
    if(!rig.sourceSha.equals(o.get("source_sha256").getAsString())) {
      throw new IOException("Project source_sha256 mismatch");
    }
    final StudioClip clip = StudioClip.parse(rig, o.getAsJsonObject("clip").toString());
    validateEditableClip(clip);
    final String calibrationProblem = ProductionBaseline.albertCalibrationProblem(clip, rig);
    if(calibrationProblem != null) {
      throw new IOException(calibrationProblem);
    }
    final JsonObject correction = o.getAsJsonObject("correction_layer");
    if(correction == null || correction.getAsJsonArray("keyframes") == null) {
      throw new IOException("Project is missing its corrective key list");
    }
    final StudioCorrectionLayer layer = parseCorrection(rig, correction);
    if(!Float.isFinite(layer.blendInStart) || !Float.isFinite(layer.blendInEnd) || !Float.isFinite(layer.blendOutStart)
      || !Float.isFinite(layer.blendOutEnd) || !Float.isFinite(layer.strength)) {
      throw new IOException("Project contains non-finite blend settings");
    }
    for(final var key : layer.keyframes) {
      if(!Float.isFinite(key.keyPos) || key.keyPos < 0 || key.keyPos > clip.keyframeCount() - 1) {
        throw new IOException("Corrective key outside the embedded clip");
      }
    }
    final StudioWeaponConstraint constraint = o.has("weapon_constraints") ? StudioWeaponConstraint.fromJson(o.getAsJsonObject("weapon_constraints")) : new StudioWeaponConstraint();
    final StudioContacts contacts = o.has("contacts") ? StudioContacts.fromJson(o.getAsJsonObject("contacts")) : new StudioContacts();
    final BaselineRefs refs = o.has("baseline_refs") ? BaselineRefs.fromJson(o.getAsJsonObject("baseline_refs")) : null;
    if(outConstraint != null) {
      outConstraint.set(constraint);
    }
    if(outContacts != null) {
      outContacts.set(contacts);
    }
    return new LoadedProject(clip, layer, refs);
  }

  static void validateEditableClip(final StudioClip clip) throws IOException {
    if(clip.keyframeCount() == 0 || !Float.isFinite(clip.fps)) {
      throw new IOException("Animation clip has no usable frames");
    }
  }

  public static JsonObject correctionToJson(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon) {
    return correctionToJson(rig, clip, layer, weapon, false);
  }

  /**
   * @param neutralizeUnauthoredWeapon battle correction FILES only (never the project): a key that carries no weapon flag is not a weapon override, so a Hand-relative mode that is merely the editor default
   *                                   is written as {@code NATIVE} without hand-relative values. Otherwise the engine reads every joint-only key as a hand-relative weapon key, fades the production hand
   *                                   reach and (on a body without weapon support) rejects the file (Phase 8.1G TD-05). Keys with a weapon flag (WORLD, HAND_RELATIVE, combined, baked grips) are written unchanged.
   */
  public static JsonObject correctionToJson(final StudioRig rig, final StudioClip clip, final StudioCorrectionLayer layer, final StudioWeapon weapon, final boolean neutralizeUnauthoredWeapon) {
    final JsonObject o = new JsonObject();
    final Set<String> correctedJoints = new LinkedHashSet<>();
    final Set<String> correctedRegions = new LinkedHashSet<>();

    final JsonObject blend = new JsonObject();
    blend.addProperty("blend_range_enabled", layer.blendRangeEnabled);
    blend.addProperty("blend_in_start", layer.blendInStart);
    blend.addProperty("blend_in_end", layer.blendInEnd);
    blend.addProperty("blend_out_start", layer.blendOutStart);
    blend.addProperty("blend_out_end", layer.blendOutEnd);
    blend.addProperty("strength", layer.strength);
    blend.addProperty("easing", layer.easing.name());
    blend.addProperty("hold_pose", layer.holdPose);
    o.add("blend", blend);

    final JsonArray kfs = new JsonArray();
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : layer.keyframes) {
      final JsonObject k = new JsonObject();
      k.addProperty("key_pos", Math.round(kf.keyPos * 1000f) / 1000f);
      final JsonArray active = new JsonArray();
      for(int j = 0; j < rig.jointCount; j++) {
        if(kf.activeJoints[j]) {
          active.add(rig.names[j]);
          correctedJoints.add(rig.names[j]);
          correctedRegions.add(BodyRegion.forJoint(rig.names[j]).name());
        }
      }
      k.add("active_joints", active);
      k.addProperty("has_root_offset", kf.hasRootOffset);
      if(kf.hasRootOffset) correctedRegions.add(BodyRegion.HIPS_ROOT.name());
      k.addProperty("has_weapon_pos", kf.hasWeaponPos);
      if(kf.hasWeaponPos) correctedRegions.add(BodyRegion.WEAPON_POS.name());
      k.addProperty("has_weapon_rot", kf.hasWeaponRot);
      if(kf.hasWeaponRot) correctedRegions.add(BodyRegion.WEAPON_ROT.name());
      final boolean unauthoredHandRelative = neutralizeUnauthoredWeapon && !kf.hasWeaponPos && !kf.hasWeaponRot && kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE;
      k.addProperty("weapon_attach_mode", unauthoredHandRelative ? StudioCorrectionLayer.WeaponAttachMode.NATIVE.name() : kf.weaponAttachMode.name());
      if(kf.weaponAttachMode == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE && !unauthoredHandRelative) {
        k.add("hand_rel_pos_m", vec3(kf.handRelPos));
        k.add("hand_rel_euler", vec3(kf.handRelEuler));
      }
      final JsonObject pObj = new JsonObject();
      kf.pose.writePoseFields(rig, pObj);
      k.add("pose", pObj);
      kfs.add(k);
    }

    final JsonArray cj = new JsonArray();
    correctedJoints.forEach(cj::add);
    o.add("corrected_joints", cj);
    final JsonArray cr = new JsonArray();
    correctedRegions.forEach(cr::add);
    o.add("corrected_regions", cr);
    o.add("keyframes", kfs);
    return o;
  }

  public static StudioCorrectionLayer parseCorrection(final StudioRig rig, final JsonObject o) {
    final StudioCorrectionLayer layer = new StudioCorrectionLayer();
    if(o.has("blend") && o.get("blend").isJsonObject()) {
      final JsonObject b = o.getAsJsonObject("blend");
      layer.blendRangeEnabled = b.has("blend_range_enabled") && b.get("blend_range_enabled").getAsBoolean();
      layer.blendInStart = b.has("blend_in_start") ? b.get("blend_in_start").getAsFloat() : 0f;
      layer.blendInEnd = b.has("blend_in_end") ? b.get("blend_in_end").getAsFloat() : 0f;
      layer.blendOutStart = b.has("blend_out_start") ? b.get("blend_out_start").getAsFloat() : 0f;
      layer.blendOutEnd = b.has("blend_out_end") ? b.get("blend_out_end").getAsFloat() : 0f;
      layer.strength = b.has("strength") ? b.get("strength").getAsFloat() : 1f;
      if(b.has("easing")) {
        layer.easing = StudioCorrectionLayer.Easing.valueOf(b.get("easing").getAsString());
      }
      layer.holdPose = b.has("hold_pose") && b.get("hold_pose").getAsBoolean();
    }
    if(o.has("keyframes")) {
      for(final JsonElement el : o.getAsJsonArray("keyframes")) {
        final JsonObject k = el.getAsJsonObject();
        final float kp = k.get("key_pos").getAsFloat();
        final StudioPose pose = StudioPose.parsePoseFields(rig, k.getAsJsonObject("pose"));
        final StudioCorrectionLayer.CorrectiveKeyframe kf = new StudioCorrectionLayer.CorrectiveKeyframe(kp, pose, rig.jointCount);
        if(k.has("active_joints")) {
          for(final JsonElement je : k.getAsJsonArray("active_joints")) {
            final int idx = rig.indexOf(je.getAsString());
            if(idx >= 0) kf.activeJoints[idx] = true;
          }
        }
        kf.hasRootOffset = k.has("has_root_offset") && k.get("has_root_offset").getAsBoolean();
        kf.hasWeaponPos = k.has("has_weapon_pos") && k.get("has_weapon_pos").getAsBoolean();
        kf.hasWeaponRot = k.has("has_weapon_rot") && k.get("has_weapon_rot").getAsBoolean();
        if(k.has("weapon_attach_mode")) {
          kf.weaponAttachMode = StudioCorrectionLayer.WeaponAttachMode.valueOf(k.get("weapon_attach_mode").getAsString());
        }
        if(k.has("hand_rel_pos_m")) readVec3(k.getAsJsonArray("hand_rel_pos_m"), kf.handRelPos);
        if(k.has("hand_rel_euler")) readVec3(k.getAsJsonArray("hand_rel_euler"), kf.handRelEuler);
        layer.keyframes.add(kf);
      }
      layer.sort();
    }
    return layer;
  }

  private static JsonArray vec3(final float[] v) {
    final JsonArray a = new JsonArray();
    for(int i = 0; i < 3; i++) {
      a.add(Math.round(v[i] * 10000f) / 10000f);
    }
    return a;
  }

  private static void readVec3(final JsonArray a, final float[] out) {
    for(int i = 0; i < Math.min(3, a.size()); i++) {
      out[i] = a.get(i).getAsFloat();
    }
  }

}
