package legend.game.release;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.MainWindows;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserBattleReplacement;
import legend.game.combat.hd.UserFieldReplacement;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static legend.game.release.ReleaseFiles.require;

/** Explicit Windows release entry. The development entry never enables this configuration. */
public final class ReleaseRuntime {
  public static final String LABEL = "Dart Remaster HD Beta M3-2C";
  private static final String PROFILE = "retail-native-profile-v1.json";
  private static final String CATALOG = "release-catalog-v1.json";
  private static final String VERTICES = "e7d3a079f1398a89081bfdd4f25949638ca379772aa1bd5747ab89d74451b63a";
  private static final String CALIBRATION = "94c974ebb938db33f54177da67d23bec830e7885fbcd1c7879d7da5f50c794cf";
  private static final String DART_BODY_MANIFEST = "667fa47ac11db872d4b533491fb1ce52b8e95bbb3c872dca0612a2cbe7019439";
  private static final String DART_SWORD_MANIFEST = "742520c04f7938f4db3943b7b5815b270a35c8177040d0b4bb44e22b706f47e6";
  private static final String DART_ATTACHMENT = "3612c1bd4395c83d8064045ee6bb7c2725c422fac13802cacc0bdaf72f0273cb";
  private static volatile Prepared active;
  private static boolean hdLaunch;

  private ReleaseRuntime() { }

  record Lineage(String source, String manifest) { }
  record Prepared(Path nativeRoot, Path state, Map<String, String> properties, Map<Path, Lineage> lineage,
                   RetailNativeProfile.Result nativeProfile, UserAnimationCorrections userCorrections,
                   ImportedBattlePackageIntegrity.Verified replacement, boolean developmentImport,
                   ImportedBattlePackageIntegrity.Verified fieldReplacement, boolean developmentFieldImport,
                   Map<Integer, ImportedBattlePackageIntegrity.Verified> partyReplacements,
                   Map<Integer, ImportedBattlePackageIntegrity.Verified> partyFieldReplacements,
                   legend.game.npc.BuiltInNpcs builtInNpcs) {
    Prepared(final Path nativeRoot, final Path state, final Map<String, String> properties, final Map<Path, Lineage> lineage,
             final RetailNativeProfile.Result nativeProfile, final UserAnimationCorrections userCorrections,
             final ImportedBattlePackageIntegrity.Verified replacement, final boolean developmentImport,
             final ImportedBattlePackageIntegrity.Verified fieldReplacement, final boolean developmentFieldImport,
             final Map<Integer, ImportedBattlePackageIntegrity.Verified> partyReplacements) {
      this(nativeRoot, state, properties, lineage, nativeProfile, userCorrections, replacement, developmentImport, fieldReplacement, developmentFieldImport, partyReplacements, Map.of(), legend.game.npc.BuiltInNpcs.NONE);
    }

    Prepared(final Path nativeRoot, final Path state, final Map<String, String> properties, final Map<Path, Lineage> lineage,
             final RetailNativeProfile.Result nativeProfile, final UserAnimationCorrections userCorrections,
             final ImportedBattlePackageIntegrity.Verified replacement, final boolean developmentImport,
             final ImportedBattlePackageIntegrity.Verified fieldReplacement, final boolean developmentFieldImport) {
      this(nativeRoot, state, properties, lineage, nativeProfile, userCorrections, replacement, developmentImport, fieldReplacement, developmentFieldImport, Map.of());
    }

    Prepared(final Path nativeRoot, final Path state, final Map<String, String> properties, final Map<Path, Lineage> lineage,
             final RetailNativeProfile.Result nativeProfile, final UserAnimationCorrections userCorrections,
             final ImportedBattlePackageIntegrity.Verified replacement, final boolean developmentImport) {
      this(nativeRoot, state, properties, lineage, nativeProfile, userCorrections, replacement, developmentImport, null, false);
    }
  }

  public static void main(final String[] args) {
    try {
      require(args.length == 4 || args.length == 5 && "--verify-only".equals(args[4]),
          "Usage: release <package-root> <state-root> <retail-files-root> <hd|native> [--verify-only]");
      require("native".equals(args[3]) || "hd".equals(args[3]), "Choose release mode hd or native");
      require(Runtime.version().feature() == 25 && "amd64".equals(System.getProperty("os.arch"))
          && System.getProperty("os.name").startsWith("Windows"), "Use a Windows x64 installation of Java 25");
      require(System.getProperty("dart.dev.readOnlyFiles") == null, "Remove dart.dev.readOnlyFiles for a release launch");
      final Path state = ReleaseFiles.directory(decodePath(args[1]));
      require(state.equals(Path.of("").toRealPath()), "Start the release JVM in the selected state directory");
      final boolean hd = "hd".equals(args[3]);
      final boolean play = args.length == 4;
      final boolean contributor = Boolean.getBoolean("devbridge.enable");
      final String contributorCorrections = contributor ? System.getProperty("release.correctionsDir") : null;
      final Path correctionsOverride = contributorCorrections != null && !contributorCorrections.isBlank()
          ? Path.of(contributorCorrections) : null;
      final Prepared prepared = prepare(decodePath(args[0]), state, decodePath(args[2]), hd, hd && play && !contributor,
          hd && play && contributor ? correctionsOverride : null, hd && play && contributor);
      System.out.printf("%s | %s | profile=%s | paths=%d | verification_ms=%d | hdProperties=%d%n",
          LABEL, args[3], prepared.nativeProfile().sha256(), prepared.nativeProfile().files(),
          prepared.nativeProfile().millis(), prepared.properties().size());
      if(play) {
        activate(prepared, hd);
        System.out.println("Starting game...");
        MainWindows.main(new String[0]);
      }
    } catch(final IOException | RuntimeException failure) {
      System.err.println(LABEL + " preflight failure: " + failure.getMessage());
      System.exit(2);
    }
  }

  static Path decodePath(final String encoded) {
    return Path.of(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
  }

  static byte[] resource(final String name) throws IOException {
    try(final var input = ReleaseRuntime.class.getResourceAsStream(name)) {
      require(input != null, "The release engine is missing its pinned resource: " + name);
      return input.readAllBytes();
    }
  }

  static Prepared prepare(final Path packagePath, final Path statePath, final Path nativePath, final boolean hd) throws IOException {
    return prepare(packagePath, statePath, nativePath, hd, false, null, false);
  }

  private static Prepared prepare(final Path packagePath, final Path statePath, final Path nativePath, final boolean hd,
                                  final boolean discoverCorrections, final Path correctionsOverride, final boolean contributor) throws IOException {
    final Path root = ReleaseFiles.directory(packagePath);
    final Path state = ReleaseFiles.directory(statePath);
    final Path nativeRoot = ReleaseFiles.directory(nativePath);
    require("files".equals(nativeRoot.getFileName().toString()), "Select the extracted directory named files: " + nativeRoot);
    ReleaseFiles.disjoint(root, state);
    ReleaseFiles.disjoint(root, nativeRoot.getParent());
    ReleaseFiles.disjoint(state, nativeRoot.getParent());
    verifyState(state);

    final JsonObject catalog = JsonParser.parseString(new String(resource(CATALOG), StandardCharsets.UTF_8)).getAsJsonObject();
    require(catalog.get("schema").getAsString().equals("sc-hd-release-catalog-v1"), "Unsupported release configuration");
    verifyFiles(state, catalog.getAsJsonObject("state_files"));
    final Map<String, String> properties = new LinkedHashMap<>();
    final Map<Path, Lineage> lineage = new LinkedHashMap<>();
    var builtInNpcs = legend.game.npc.BuiltInNpcs.NONE;
    final JsonObject selectors = catalog.getAsJsonObject("properties");
    for(final String key : selectors.keySet()) {
      require(System.getProperty(key) == null, "Remove the external HD setting before release launch: " + key);
    }
    for(final var master : catalog.getAsJsonArray("removed_masters")) {
      require(System.getProperty(master.getAsString()) == null, "Remove the development master setting: " + master.getAsString());
    }
    System.out.println("Verifying original game resources... This can take several minutes.");
    final RetailNativeProfile.Result result = new RetailNativeProfile(resource(PROFILE)).verify(nativeRoot, System.out::println);
    if(hd) {
      System.out.println("Preparing HD runtime assets...");
      final JsonObject assets = catalog.getAsJsonObject("assets");
      verifyFiles(root, assets);
      builtInNpcs = legend.game.npc.BuiltInNpcs.read(root, catalog);
      System.out.println("Built-in HD NPC appearances: " + builtInNpcs.rules().size());
      for(final var entry : selectors.entrySet()) {
        final JsonObject option = entry.getValue().getAsJsonObject();
        final String value = option.get("value").getAsString();
        if(option.get("kind").getAsString().equals("path")) {
          final Path resolved = ReleaseFiles.member(root, value);
          require(Files.exists(resolved, LinkOption.NOFOLLOW_LINKS), "Missing release selector: " + entry.getKey());
          properties.put(entry.getKey(), resolved.toString().replace('\\', '/'));
        } else {
          properties.put(entry.getKey(), value);
        }
      }
      for(final var entry : catalog.getAsJsonObject("lineage").entrySet()) {
        final Path path = ReleaseFiles.member(root, entry.getKey());
        final String manifest = assets.get(entry.getKey() + "/manifest.json").getAsString();
        lineage.put(path, new Lineage(entry.getValue().getAsString(), manifest));
      }
      verifyDart(properties);
    }
    final UserAnimationCorrections userCorrections = discoverCorrections
        ? UserAnimationCorrections.discover(state, System.out::println)
        : correctionsOverride != null
            ? UserAnimationCorrections.discoverDirectory(correctionsOverride, System.out::println)
            : null;
    final boolean developmentImport = contributor && !System.getProperty(ImportedBattlePackageIntegrity.OPT_IN_PROPERTY, "").isBlank();
    final var replacement = hd && !developmentImport ? discoverReplacement(state) : null;
    final boolean developmentFieldImport = contributor && !System.getProperty(UserFieldReplacement.OPT_IN_PROPERTY, "").isBlank();
    final var fieldReplacement = hd && !developmentFieldImport ? discoverFieldReplacement(state) : null;
    final var partyReplacements = hd && !developmentImport ? discoverPartyReplacements(state) : Map.<Integer, ImportedBattlePackageIntegrity.Verified>of();
    final var partyFields = hd ? discoverPartyFieldReplacements(state) : Map.<Integer, ImportedBattlePackageIntegrity.Verified>of();
    return new Prepared(nativeRoot, state, Map.copyOf(properties), Map.copyOf(lineage), result, userCorrections,
      replacement, developmentImport, fieldReplacement, developmentFieldImport, partyReplacements, partyFields, builtInNpcs);
  }

  /** Field selections of the other eight characters. Each is verified on its own: a bad one is reported and skipped, the rest stay active. */
  private static Map<Integer, ImportedBattlePackageIntegrity.Verified> discoverPartyFieldReplacements(final Path state) {
    final var out = new java.util.TreeMap<Integer, ImportedBattlePackageIntegrity.Verified>();
    for(final var family : legend.game.combat.hd.FieldFamilyCatalog.all()) {
      if(family.charId() == 0) {
        continue;
      }
      try {
        final var selected = UserFieldReplacement.selected(state, family.character());
        if(selected != null) {
          System.out.println(family.character() + " replacement verified for this launch: " + selected.packageId() + " (" + String.join(", ", selected.forms()) + ")");
          out.put(family.charId(), selected);
        }
      } catch(final IOException | RuntimeException failure) {
        System.out.println(family.character() + " replacement rejected. Using the configured HD body. " + failure.getMessage());
      }
    }
    return java.util.Collections.unmodifiableMap(out);
  }

  private static final Map<Integer, ImportedBattlePackageIntegrity.Verified> NO_PARTY_FIELDS = Map.of();

  public static Map<Integer, ImportedBattlePackageIntegrity.Verified> partyFieldReplacements() {
    final Prepared release = active;
    return release == null ? NO_PARTY_FIELDS : release.partyFieldReplacements();
  }

  private static ImportedBattlePackageIntegrity.Verified discoverFieldReplacement(final Path state) {
    try {
      final var selected = UserFieldReplacement.selected(state);
      if(selected != null) {
        final String forms = String.join(", ", selected.forms());
        System.out.println("Dart field replacement verified for this launch: " + selected.packageId()
          + " (" + selected.forms().size() + (selected.forms().size() == 1 ? " form: " : " forms: ") + forms + ")");
      }
      return selected;
    } catch(final IOException | RuntimeException failure) {
      System.out.println("Dart field replacement rejected. Using the built-in Dart body. " + failure.getMessage());
      return null;
    }
  }

  /** The other eight characters. Each selection is verified on its own: a bad one is reported and skipped, the rest stay active. */
  private static Map<Integer, ImportedBattlePackageIntegrity.Verified> discoverPartyReplacements(final Path state) {
    final var out = new java.util.TreeMap<Integer, ImportedBattlePackageIntegrity.Verified>();
    for(final var character : legend.game.combat.hd.BattleCharacters.ALL) {
      if(character.charId() == 0) {
        continue;
      }
      try {
        final var selected = UserBattleReplacement.selected(state, character.id());
        if(selected != null) {
          System.out.println(character.displayName() + " battle replacement verified for this launch: " + selected.packageId());
          out.put(character.charId(), selected);
        }
      } catch(final IOException | RuntimeException failure) {
        System.out.println(character.displayName() + " battle replacement rejected. Using the configured HD body. " + failure.getMessage());
      }
    }
    return java.util.Collections.unmodifiableMap(out);
  }

  private static ImportedBattlePackageIntegrity.Verified discoverReplacement(final Path state) {
    try {
      final var selected = UserBattleReplacement.selected(state);
      if(selected != null) {
        System.out.println("Dart battle replacement verified for this launch: " + selected.packageId());
      }
      return selected;
    } catch(final IOException | RuntimeException failure) {
      System.out.println("Dart battle replacement rejected. Using the built-in Dart body. " + failure.getMessage());
      return null;
    }
  }

  private static void verifyFiles(final Path root, final JsonObject files) throws IOException {
    for(final var entry : files.entrySet()) {
      ReleaseFiles.verifiedMember(root, entry.getKey(), entry.getValue().getAsString());
    }
  }

  private static void verifyState(final Path state) throws IOException {
    final Path marker = state.resolve(".hd-state-v1");
    require(Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
        && Files.readString(marker).strip().equals("sc-hd-m3-2b"), "Choose a prepared M3-2B state directory: " + state);
    for(final String forbidden : new String[]{"files", "isos"}) {
      require(Files.notExists(state.resolve(forbidden), LinkOption.NOFOLLOW_LINKS), "Move the " + forbidden + " directory outside release state");
    }
    Files.walkFileTree(state, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult preVisitDirectory(final Path path, final BasicFileAttributes attrs) throws IOException {
        if(optionalUserEntry(state, path)) {
          return FileVisitResult.SKIP_SUBTREE;
        }
        return this.visitFile(path, attrs);
      }

      @Override
      public FileVisitResult visitFile(final Path path, final BasicFileAttributes attrs) throws IOException {
        require(optionalUserEntry(state, path) || ReleaseFiles.ordinary(attrs),
            "Remove the linked or special entry from release state: " + path);
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFileFailed(final Path path, final IOException failure) throws IOException {
        if(optionalUserEntry(state, path)) {
          return FileVisitResult.CONTINUE;
        }
        throw failure;
      }
    });
  }

  private static boolean optionalUserEntry(final Path state, final Path path) {
    return UserAnimationCorrections.userEntry(state, path) || path.equals(state.resolve(UserBattleReplacement.DIRECTORY))
      || path.equals(state.resolve(legend.game.npc.NpcRegistry.DIRECTORY));
  }

  static void verifyDart(final Map<String, String> properties) throws IOException {
    final Path body = Path.of(properties.get("dart.battle.hdAssets"));
    final Path sword = Path.of(properties.get("dart.battle.hdSword"));
    ReleaseFiles.verifiedMember(body, "manifest.json", DART_BODY_MANIFEST);
    ReleaseFiles.verifiedMember(sword, "manifest.json", DART_SWORD_MANIFEST);
    final Path attach = ReleaseFiles.verifiedMember(sword, "attach.json", DART_ATTACHMENT);
    final JsonObject bind = readObject(body.resolve("bind.json"));
    final JsonObject prop = readObject(attach);
    require(RetailNativeProfile.DART_SHA.equals(bind.get("native_sha256").getAsString())
        && RetailNativeProfile.DART_SHA.equals(prop.get("native_sha256").getAsString())
        && bind.get("version").getAsInt() == 3 && prop.get("native_part").getAsInt() == 14
        && VERTICES.equals(bind.get("native_fingerprint").getAsString()), "Mismatched retail Dart body or sword");
    final StringBuilder record = new StringBuilder("battle-calibration-v1;");
    for(final String member : new String[]{"bind.json", "mesh.trls", "native-weights.bin"}) {
      record.append(member).append('=').append(ReleaseFiles.sha256(body.resolve(member))).append(';');
    }
    require(CALIBRATION.equals(ReleaseFiles.sha256(record.toString().getBytes(StandardCharsets.US_ASCII))),
        "Retail Dart body calibration mismatch");
  }

  private static JsonObject readObject(final Path path) throws IOException {
    return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
  }

  static void activate(final Prepared prepared, final boolean hd) {
    if(!hd) {
      System.clearProperty(ImportedBattlePackageIntegrity.OPT_IN_PROPERTY);
      System.clearProperty(UserFieldReplacement.OPT_IN_PROPERTY);
    }
    prepared.properties().forEach(System::setProperty);
    legend.game.npc.UserNpcReplacement.activate(prepared.state(), hd, prepared.builtInNpcs());
    hdLaunch = hd;
    active = prepared;
  }

  public static boolean enabled() {
    return active != null;
  }

  public static boolean npcDiscoveryAllowed() {
    return active == null || hdLaunch;
  }

  /** The state folder this release launch was prepared with, or null outside a release launch. */
  public static Path stateFolder() {
    final Prepared release = active;
    return release == null ? null : release.state();
  }

  /** Null outside ordinary Play HD; an empty snapshot still takes precedence over development opt-ins. */
  public static UserAnimationCorrections userCorrections() {
    final Prepared release = active;
    return release == null ? null : release.userCorrections();
  }

  public static ImportedBattlePackageIntegrity.Verified battleReplacement() {
    final Prepared release = active;
    return release == null ? null : release.replacement();
  }

  /** Every verified battle replacement of this launch, Dart included, in character order. */
  public static java.util.List<ImportedBattlePackageIntegrity.Verified> battleReplacements() {
    final Prepared release = active;
    final var out = new java.util.ArrayList<ImportedBattlePackageIntegrity.Verified>();
    if(release != null) {
      if(release.replacement() != null) {
        out.add(release.replacement());
      }
      release.partyReplacements().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> out.add(e.getValue()));
    }
    return java.util.List.copyOf(out);
  }

  public static boolean developmentBattleImportAllowed() {
    final Prepared release = active;
    return release == null || release.developmentImport();
  }

  public static ImportedBattlePackageIntegrity.Verified fieldReplacement() {
    final Prepared release = active;
    return release == null ? null : release.fieldReplacement();
  }

  public static boolean developmentFieldImportAllowed() {
    final Prepared release = active;
    return release == null || release.developmentFieldImport();
  }

  /** Called on the first submitted frame, after the package and native draw gates have passed. */
  public static void recordBattleReplacementDraw(final String packageId) {
    final Prepared release = active;
    if(release == null) {
      return;
    }
    for(final var replacement : battleReplacements()) {
      if(replacement.packageId().equals(packageId)) {
        final var character = legend.game.combat.hd.BattleCharacters.byCharId(replacement.charId());
        recordDrawReceipt(release.state(), UserBattleReplacement.receiptName(character.id()), packageId, character.displayName() + " battle draw");
        return;
      }
    }
  }

  /** Called on the first submitted standing field frame, after the package and native draw gates have passed. */
  public static void recordFieldReplacementDraw(final String packageId) {
    final Prepared release = active;
    if(release == null) {
      return;
    }
    for(final var replacement : release.partyFieldReplacements().values()) {
      if(replacement.packageId().equals(packageId)) {
        try {
          recordDrawReceipt(release.state(), UserFieldReplacement.receiptName(replacement.character()), packageId, replacement.character() + " draw");
        } catch(final IOException e) {
          System.out.println("Field draw receipt not recorded: " + e.getMessage());
        }
        return;
      }
    }
    if(release.fieldReplacement() == null || !release.fieldReplacement().packageId().equals(packageId)) {
      return;
    }
    recordDrawReceipt(release.state(), UserFieldReplacement.DRAW_RECEIPT, packageId, "Dart field draw");
  }

  private static void recordDrawReceipt(final Path state, final String receiptName, final String packageId, final String label) {
    final ProcessHandle current = ProcessHandle.current();
    final var start = current.info().startInstant();
    if(start.isEmpty()) {
      return;
    }
    try {
      final Path root = UserBattleReplacement.root(state);
      final Path receipt = root.resolve(receiptName);
      if(!Files.notExists(receipt, LinkOption.NOFOLLOW_LINKS)) {
        UserBattleReplacement.requirePlain(receipt, false);
      }
      final Path temp = Files.createTempFile(root, ".draw-", ".tmp");
      try {
        Files.writeString(temp, packageId + "\n" + current.pid() + "\n" + start.get() + "\n", StandardCharsets.US_ASCII);
        Files.move(temp, receipt, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch(final IOException | RuntimeException failure) {
      System.out.println("Could not record the verified " + label + " for Studio. See the game log. " + failure.getMessage());
    }
  }

  public static Path nativeRoot() {
    return active.nativeRoot();
  }

  public static void validateNativeEntry() throws IOException {
    RetailNativeProfile.sentinels(ReleaseFiles.directory(nativeRoot()));
  }

  public static boolean matchesLineage(final Path assets, final String expectedSource) throws IOException {
    final Prepared release = active;
    if(release == null) {
      return false;
    }
    final Path root = ReleaseFiles.directory(assets);
    final Lineage entry = release.lineage().get(root);
    if(entry == null || !entry.source().equals(expectedSource)) {
      return false;
    }
    ReleaseFiles.verifiedMember(root, "manifest.json", entry.manifest());
    return true;
  }
}
