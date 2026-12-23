package legend.game.combat.hd;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The on-disk v1 package contract. Both callers verify the package themselves. */
public final class ImportedBattlePackageIntegrity {
  public static final String FORMAT = "hd-pose-studio-character-package";
  public static final int VERSION = 1;
  public static final String BASELINE = HdBattleFiles.BASELINE;
  public static final String OPT_IN_PROPERTY = "imported.battle.package";
  private static final String DART_NATIVE_SHA = "c8b7ebc75104ccc9fe00f38f51a044b90bdf45fff33d41980f520a41754e30be";
  private static final String DART_NATIVE_FINGERPRINT = "e7d3a079f1398a89081bfdd4f25949638ca379772aa1bd5747ab89d74451b63a";
  public static final String DART_FIELD_NATIVE_SHA = "0e4d55fa11640f416ff5d5ec339ce906bd0d67613f887d902f7dac86945d7cf8";
  public static final String DART_FIELD_NATIVE_FINGERPRINT = "bea92e3789fb72133ef08cb0408aab9b258e25e62fc9663589e88b646395a1e8";
  /** Dart's sword-equipped field form (SECT/DRGN21.BIN/725/66): same 15-part skeleton as the standing form, hand part 6 carries the native sword. */
  public static final String DART_SWORD_NATIVE_SHA = "bc8f23c5162ac5c0980a0ad732fbf2e7c1d51387c07f4d7b264973207c8a3c98";
  public static final String DART_SWORD_NATIVE_FINGERPRINT = "d09f951783ab87af941e4cac0568e707c5f7fc4ffbb120c0167378cee77ce209";
  public static final int DART_SWORD_ANIMATION_MEMBER = 67;

  private static final Set<String> PAYLOAD = Set.of("basecolor.png", "bind.json", "mesh.trls", "native-weights.bin", "weight-derivative.json");
  private static final Set<String> WINDOWS_DEVICES = Set.of("con", "prn", "aux", "nul");
  private record Target(int id, int parts, String domain) { }
  /** Every playable character's battle form, plus every bundled field family. */
  private static final Map<String, Target> TARGETS = java.util.stream.Stream.concat(
    BattleCharacters.ALL.stream().map(c -> Map.entry(c.id(), new Target(c.charId(), c.nativeParts(), "battle"))),
    FieldFamilyCatalog.all().stream().map(f -> Map.entry(f.character(), new Target(f.charId(), f.rigParts(), "field")))
  ).collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

  public record VerifiedCorrection(String file, String text, String sha256) { }

  /** {@code forms} holds the field family form ids this package replaces; it is empty for battle packages. */
  public record Verified(Path root, JsonObject manifest, int charId, String character, String sourceSha, String packageId,
                         String manifestSha256, List<VerifiedCorrection> corrections, Set<String> forms) {
    public boolean swordForm() {
      return this.forms.contains("sword");
    }

    public boolean hasCorrections() {
      return !this.corrections.isEmpty();
    }

    public String domain() {
      return FieldFamilyCatalog.forCharacter(this.character) != null ? "field" : "battle";
    }

    public boolean isField() {
      return "field".equals(domain());
    }
  }

  private ImportedBattlePackageIntegrity() { }

  public static Verified verify(final Path folder) throws IOException {
    try {
      final Path root = directoryRoot(folder);
      final byte[] packageBytes = readRegular(root.resolve("package.json"));
      final JsonObject pkg = readJson(packageBytes, "package.json");
      if(!FORMAT.equals(string(pkg, "format")) || integer(pkg, "version") != VERSION) {
        throw new IOException("Not a version 1 character package");
      }
      if(!BASELINE.equals(string(pkg.getAsJsonObject("engine"), "baseline_commit"))) {
        throw new IOException("The package was built for another engine baseline");
      }
      if(!"payload".equals(string(pkg, "payload_dir"))) {
        throw new IOException("The package payload directory must be named payload");
      }

      final JsonObject files = pkg.getAsJsonObject("files");
      final Set<String> expected = new TreeSet<>();
      PAYLOAD.forEach(name -> expected.add("payload/" + name));
      expected.add("payload/manifest.json");
      final Set<String> correctionNames = new TreeSet<>();
      for(final JsonElement item : pkg.getAsJsonArray("corrections")) {
        final String file = string(item.getAsJsonObject(), "file");
        final String name = correctionName(file);
        if(!correctionNames.add(name)) {
          throw new IOException("Duplicate correction path: " + file);
        }
        expected.add(file);
      }
      requireMembers(files.keySet(), expected, Set.of(), "package file declarations", "");

      final Set<String> requiredRoot = correctionNames.isEmpty() ? Set.of("package.json", "payload") : Set.of("package.json", "payload", "corrections");
      // README-PACKAGE.txt is the sole optional, unhashed metadata file; package.json cannot hash itself.
      final Set<String> optionalRoot = correctionNames.isEmpty() ? Set.of("README-PACKAGE.txt", "corrections") : Set.of("README-PACKAGE.txt");
      final Set<String> rootNames = listNames(root);
      requireMembers(rootNames, requiredRoot, optionalRoot, "package directory", "");
      if(rootNames.contains("README-PACKAGE.txt")) {
        requirePlain(root.resolve("README-PACKAGE.txt"), false);
      }

      final Path payload = root.resolve("payload");
      final Set<String> requiredPayload = new HashSet<>(PAYLOAD);
      requiredPayload.add("manifest.json");
      requireMembers(listNames(payload), requiredPayload, Set.of(), "payload directory", "payload/");
      if(rootNames.contains("corrections")) {
        requireMembers(listNames(root.resolve("corrections")), correctionNames, Set.of(), "corrections directory", "corrections/");
      }

      final JsonObject manifest = readJson(readVerified(root, files, "payload/manifest.json"), "payload/manifest.json");
      if(integer(manifest, "version") != VERSION || !BASELINE.equals(string(manifest, "baseline_commit"))) {
        throw new IOException("Payload manifest version or engine baseline mismatch");
      }
      final JsonObject payloadFiles = manifest.getAsJsonObject("files");
      requireMembers(payloadFiles.keySet(), PAYLOAD, Set.of(), "payload file declarations", "payload/");
      for(final String name : new TreeSet<>(PAYLOAD)) {
        final String file = "payload/" + name;
        if(!digest(files, file).equals(digest(payloadFiles, name))) {
          throw new IOException("Package and payload manifest hashes disagree: " + file);
        }
      }
      final JsonObject bind = readJson(readVerified(root, files, "payload/bind.json"), "payload/bind.json");
      for(final String name : new TreeSet<>(PAYLOAD)) {
        if(!"bind.json".equals(name)) {
          readVerified(root, files, "payload/" + name);
        }
      }

      final String character = string(pkg.getAsJsonObject("replaces"), "character");
      final Target target = TARGETS.get(character);
      final JsonObject replaces = pkg.getAsJsonObject("replaces");
      if(target == null || integer(replaces, "char_id") != target.id() || !character.equals(string(manifest, "character"))
        || replaces.has("domain") && !target.domain().equals(string(replaces, "domain"))) {
        throw new IOException("The replaced character is not supported or the manifests disagree about it");
      }
      final String source = digest(pkg.getAsJsonObject("source"), "sha256");
      if(!source.equals(digest(manifest, "source_sha256")) || !source.equals(digest(bind, "source_sha256"))) {
        throw new IOException("Package, payload manifest and bind disagree about the imported model");
      }
      final String nativeModel = digest(replaces, "native_model_sha256");
      final String nativeFingerprint = digest(replaces, "native_fingerprint");
      if(!nativeModel.equals(digest(manifest, "native_sha256")) || !nativeModel.equals(digest(bind, "native_sha256"))) {
        throw new IOException("Package, payload manifest and bind disagree about the replaced original character");
      }
      if(integer(bind, "version") != 3 || !"source_rig_preserve_lengths".equals(string(bind, "mode"))
        || integer(replaces, "native_parts") != target.parts() || integer(bind, "native_parts") != target.parts()
        || !nativeFingerprint.equals(digest(bind, "native_fingerprint"))) {
        throw new IOException("Package and bind disagree about the native rig");
      }
      if("field".equals(target.domain())) {
        final FieldFamilyCatalog.Form standing = FieldFamilyCatalog.forCharacter(character).reference();
        if(!standing.modelSha256().equals(nativeModel) || !standing.fingerprint().equals(nativeFingerprint)) {
          throw new IOException("The package does not target the qualified retail standing field model of " + character);
        }
      } else if(target.id() == 0 && (!DART_NATIVE_SHA.equals(nativeModel) || !DART_NATIVE_FINGERPRINT.equals(nativeFingerprint))) {
        throw new IOException("The package does not target the qualified retail Dart battle model");
      }
      final FieldFamilyCatalog.Family family = "field".equals(target.domain()) ? FieldFamilyCatalog.forCharacter(character) : null;
      final Set<String> forms = new LinkedHashSet<>();
      if(family != null) {
        forms.add(family.referenceFormId());
      }
      if(replaces.has("native_forms")) {
        if(family == null) {
          throw new IOException("Only a field package may declare additional native forms");
        }
        final var declared = replaces.getAsJsonArray("native_forms");
        if(declared.isEmpty()) {
          throw new IOException("The package declares an unsupported set of native forms");
        }
        for(final JsonElement element : declared) {
          verifyForm(element.getAsJsonObject(), family, forms);
        }
      }
      final JsonObject identity = pkg.getAsJsonObject("identity");
      final JsonElement marker = manifest.get("studio_only_imported");
      if(marker == null || !marker.isJsonPrimitive() || !marker.getAsJsonPrimitive().isBoolean() || !marker.getAsBoolean()
        || !string(identity, "imported_character_id").equals(string(manifest, "intake_id"))) {
        throw new IOException("Payload is not marked for this imported character");
      }
      final JsonObject texture = pkg.getAsJsonObject("texture");
      if(!"payload/basecolor.png".equals(string(texture, "packaged_file"))
        || !digest(texture, "packaged_sha256").equals(digest(files, "payload/basecolor.png"))) {
        throw new IOException("Packaged texture reference disagrees with the file declarations");
      }
      if(!digest(pkg.getAsJsonObject("calibration"), "weight_derivative_sha256").equals(digest(files, "payload/weight-derivative.json"))) {
        throw new IOException("Weight derivative hash disagrees with the file declarations");
      }

      final String calibration = BattleCalibrationFingerprint.ofHashes(digest(files, "payload/bind.json"), digest(files, "payload/mesh.trls"), digest(files, "payload/native-weights.bin"));
      final List<VerifiedCorrection> corrections = new ArrayList<>();
      for(final JsonElement entry : pkg.getAsJsonArray("corrections")) {
        final JsonObject item = entry.getAsJsonObject();
        final String file = string(item, "file");
        if(!digest(item, "sha256").equals(digest(files, file))) {
          throw new IOException("Correction hash declarations disagree: " + file);
        }
        final byte[] bytes = readVerified(root, files, file);
        final JsonObject correction = readJson(bytes, file);
        verifyCorrection(correction, item, file, target.domain(), character, source, nativeModel, calibration, family, forms);
        corrections.add(new VerifiedCorrection(file, new String(bytes, StandardCharsets.UTF_8), digest(item, "sha256")));
      }
      return new Verified(root, pkg, target.id(), character, source, string(identity, "package_id"),
        BattleCalibrationFingerprint.sha256(packageBytes), List.copyOf(corrections), Collections.unmodifiableSet(forms));
    } catch(final RuntimeException e) {
      throw new IOException("Malformed package metadata: " + e.getMessage(), e);
    }
  }

  private static void verifyForm(final JsonObject declared, final FieldFamilyCatalog.Family family, final Set<String> forms) throws IOException {
    final FieldFamilyCatalog.Form form = family.form(string(declared, "form"));
    if(form == null || !forms.add(form.id()) || !form.modelSha256().equals(digest(declared, "native_model_sha256"))
      || !form.fingerprint().equals(digest(declared, "native_fingerprint")) || integer(declared, "native_parts") != form.parts()
      || (form.animationMember() >= 0 ? integer(declared, "animation_member") != form.animationMember() : declared.has("animation_member"))) {
      throw new IOException("The package does not target a qualified retail field form of this character");
    }
  }

  private static void verifyCorrection(final JsonObject doc, final JsonObject item, final String file, final String domain, final String character,
                                       final String source, final String nativeModel, final String calibration, final FieldFamilyCatalog.Family family,
                                       final Set<String> forms) throws IOException {
    final String correctionModel = digest(doc, "native_model_sha256");
    final FieldFamilyCatalog.Form authored = family == null ? null : family.formByModel(correctionModel);
    if(!"hd-pose-studio-correction".equals(string(doc, "format")) || integer(doc, "version") != 1 || !domain.equals(string(doc, "domain"))
      || !character.equals(string(doc, "character")) || !source.equals(digest(doc, "source_sha256"))
      || !(family == null ? nativeModel.equals(correctionModel) : authored != null && forms.contains(authored.id()))) {
      throw new IOException("Packaged correction disagrees with its character or model identity: " + file);
    }
    if(!doc.has(BattleCalibrationFingerprint.KEY) || !calibration.equals(digest(doc, BattleCalibrationFingerprint.KEY))) {
      throw new IOException("Packaged correction lacks a matching calibration fingerprint: " + file);
    }
    final String clip = digest(doc, "keyframe_fingerprint");
    final JsonObject activation = doc.has("activation") ? doc.getAsJsonObject("activation") : new JsonObject();
    if(!clip.equals(digest(item, "keyframe_fingerprint")) || activation.has("keyframe_fingerprint") && !clip.equals(digest(activation, "keyframe_fingerprint"))
      || activation.has("domain") && !domain.equals(string(activation, "domain"))
      || activation.has("clip_sha256") && doc.has("clip_sha256") && !string(activation, "clip_sha256").equals(string(doc, "clip_sha256"))) {
      throw new IOException("Packaged correction disagrees with its native animation identity: " + file);
    }
    if(activation.has("family") || activation.has("forms")) {
      verifyScope(activation, file, family, forms, authored);
    }
  }

  /** A scoped field correction names its family and forms; the forms must be packaged and hold the same weapon as the authored one. */
  private static void verifyScope(final JsonObject activation, final String file, final FieldFamilyCatalog.Family family,
                                  final Set<String> forms, final FieldFamilyCatalog.Form authored) throws IOException {
    if(family == null || !family.id().equals(string(activation, "family")) || !activation.has("forms") || !activation.get("forms").isJsonArray()) {
      throw new IOException("Packaged correction has an invalid field scope: " + file);
    }
    final Set<String> scope = new LinkedHashSet<>();
    for(final JsonElement element : activation.getAsJsonArray("forms")) {
      final FieldFamilyCatalog.Form form = element.isJsonPrimitive() ? family.form(element.getAsString()) : null;
      if(form == null || !forms.contains(form.id()) || !form.weapon().equals(authored.weapon()) || !scope.add(form.id())) {
        throw new IOException("Packaged correction scope names an unsupported form: " + file);
      }
    }
    if(!scope.contains(authored.id())) {
      throw new IOException("Packaged correction scope omits the form it was authored on: " + file);
    }
  }

  private static String correctionName(final String file) throws IOException {
    final String prefix = "corrections/";
    final String suffix = ".animcorr.json";
    if(file.startsWith(prefix) && file.endsWith(suffix) && file.length() > prefix.length() + suffix.length()) {
      final String stem = file.substring(prefix.length(), file.length() - suffix.length());
      if(stem.matches("[a-z0-9-]+") && !WINDOWS_DEVICES.contains(stem) && !stem.matches("(com|lpt)[1-9]")) {
        return stem + suffix;
      }
    }
    throw new IOException("Invalid correction path: " + file);
  }

  private static Path directoryRoot(final Path folder) throws IOException {
    final Path absolute = folder.toAbsolutePath().normalize();
    final Path root = absolute.getParent() == null ? absolute : absolute.getParent().toRealPath().resolve(absolute.getFileName());
    requirePlain(root, true);
    return root;
  }

  private static void requirePlain(final Path path, final boolean directory) throws IOException {
    final BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if(!(directory ? attributes.isDirectory() : attributes.isRegularFile()) || !path.equals(path.toRealPath())) {
      throw new IOException("Package paths must be plain files or directories without filesystem redirection: " + path);
    }
  }

  private static Set<String> listNames(final Path dir) throws IOException {
    requirePlain(dir, true);
    try(var entries = Files.newDirectoryStream(dir)) {
      final Set<String> names = new TreeSet<>();
      for(final Path entry : entries) {
        names.add(entry.getFileName().toString());
      }
      return names;
    }
  }

  private static void requireMembers(final Set<String> actual, final Set<String> required, final Set<String> optional,
                                     final String context, final String prefix) throws IOException {
    for(final String name : new TreeSet<>(required)) {
      if(!actual.contains(name)) {
        throw new IOException("Missing file or directory in " + context + ": " + prefix + name);
      }
    }
    for(final String name : new TreeSet<>(actual)) {
      if(!required.contains(name) && !optional.contains(name)) {
        throw new IOException("Unlisted file, directory or invalid path in " + context + ": " + prefix + name);
      }
    }
  }

  private static byte[] readRegular(final Path file) throws IOException {
    requirePlain(file, false);
    try(var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      return input.readAllBytes();
    }
  }

  private static byte[] readVerified(final Path root, final JsonObject files, final String name) throws IOException {
    final Path file = root.resolve(name);
    requirePlain(file.getParent(), true);
    final byte[] bytes = readRegular(file);
    if(!digest(files, name).equals(BattleCalibrationFingerprint.sha256(bytes))) {
      throw new IOException("Changed or corrupted: " + name);
    }
    return bytes;
  }

  private static String string(final JsonObject document, final String key) throws IOException {
    final JsonElement value = document.get(key);
    if(value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank()) {
      throw new IOException("Missing or invalid string field: " + key);
    }
    return value.getAsString();
  }

  private static int integer(final JsonObject document, final String key) throws IOException {
    final JsonElement value = document.get(key);
    if(value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
      throw new IOException("Missing or invalid integer field: " + key);
    }
    return value.getAsBigDecimal().intValueExact();
  }

  private static String digest(final JsonObject document, final String key) throws IOException {
    final String hash = string(document, key);
    if(!BattleCalibrationFingerprint.valid(hash)) {
      throw new IOException("Invalid SHA-256 field: " + key);
    }
    return hash;
  }

  private static JsonObject readJson(final byte[] bytes, final String label) throws IOException {
    final String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    // Gson's tree parser replaces duplicate keys. Check decoded member names before using the tree.
    try(var reader = new JsonReader(new StringReader(text))) {
      reader.setStrictness(Strictness.STRICT);
      checkJsonMembers(reader, 0, label);
      if(reader.peek() != JsonToken.END_DOCUMENT) {
        throw new IOException("Unexpected content after " + label);
      }
    }
    return JsonParser.parseString(text).getAsJsonObject();
  }

  private static void checkJsonMembers(final JsonReader reader, final int depth, final String label) throws IOException {
    if(depth > 64) {
      throw new IOException("Excessive JSON nesting in " + label);
    }
    switch(reader.peek()) {
      case BEGIN_OBJECT -> {
        reader.beginObject();
        final Set<String> seen = new HashSet<>();
        while(reader.hasNext()) {
          final String name = reader.nextName();
          if(!seen.add(name)) {
            throw new IOException("Duplicate JSON member in " + label + ": " + reader.getPath());
          }
          checkJsonMembers(reader, depth + 1, label);
        }
        reader.endObject();
      }
      case BEGIN_ARRAY -> {
        reader.beginArray();
        while(reader.hasNext()) {
          checkJsonMembers(reader, depth + 1, label);
        }
        reader.endArray();
      }
      default -> reader.skipValue();
    }
  }
}
