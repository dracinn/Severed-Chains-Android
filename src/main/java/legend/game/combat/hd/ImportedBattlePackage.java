package legend.game.combat.hd;

import legend.game.release.ReleaseRuntime;
import legend.game.release.UserAnimationCorrections;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * A verified imported-character package made by HD Pose Studio. Release launches supply the explicit Dart selection.
 *
 * <p>The package is verified independently of the Studio: format and schema version, the engine baseline, every listed file's SHA-256 (no path may leave the package), and the identity chain
 * package -> payload manifest -> bind (the imported model's source hash, the replaced character's native model hash). The accepted production identity checks are untouched: a production payload is still
 * only accepted under {@code -D<name>.battle.hdAssets} with the accepted model hash. The replaced character's native model is checked again at run time against the bind's native fingerprint by
 * {@link HdBattleMod}, exactly as for production bodies. Any problem leaves the production character in place.
 */
final class ImportedBattlePackage {
  static final String PROPERTY = ImportedBattlePackageIntegrity.OPT_IN_PROPERTY;

  final Path dir;
  final Path payload;
  final int charId;
  final String label;
  final String sourceSha;
  final String packageId;
  private final String manifestSha256;
  private final boolean userSelected;
  /** Optional correction folder. The selected Dart path passes its verified contents to the body-specific loader. */
  final Path corrections;

  private ImportedBattlePackage(final Path dir, final int charId, final String label, final String sourceSha, final String packageId,
                                final Path corrections, final String manifestSha256, final boolean userSelected) {
    this.dir = dir;
    this.payload = dir.resolve("payload");
    this.charId = charId;
    this.label = label;
    this.sourceSha = sourceSha;
    this.packageId = packageId;
    this.corrections = corrections;
    this.manifestSha256 = manifestSha256;
    this.userSelected = userSelected;
  }

  /** The imported packages of this launch by character id: the user's activations, or in development the one named by the property. */
  static java.util.Map<Integer, ImportedBattlePackage> forLaunch() {
    final var out = new java.util.TreeMap<Integer, ImportedBattlePackage>();
    for(final var selected : ReleaseRuntime.battleReplacements()) {
      out.put(selected.charId(), fromVerified(selected, true));
    }
    if(out.isEmpty() && ReleaseRuntime.developmentBattleImportAllowed()) {
      final ImportedBattlePackage development = fromProperty();
      if(development != null) {
        out.put(development.charId, development);
      }
    }
    return out;
  }

  static ImportedBattlePackage fromProperty() {
    final String value = System.getProperty(PROPERTY);
    if(value == null || value.isBlank()) {
      return null;
    }
    try {
      return load(Path.of(value));
    } catch(final Exception e) {
      org.apache.logging.log4j.LogManager.getLogger(ImportedBattlePackage.class).error("Imported battle package {} rejected; production characters unchanged", value, e);
      return null;
    }
  }

  static ImportedBattlePackage load(final Path folder) throws IOException {
    final var verified = ImportedBattlePackageIntegrity.verify(folder);
    if(verified.isField()) {
      throw new IOException("Expected a battle package, not a field package");
    }
    return fromVerified(verified, false);
  }

  private static ImportedBattlePackage fromVerified(final ImportedBattlePackageIntegrity.Verified verified, final boolean userSelected) {
    if(verified.isField()) {
      throw new IllegalArgumentException("Expected a battle package, not a field package");
    }
    final String name = verified.character();
    final String label = Character.toUpperCase(name.charAt(0)) + name.substring(1);
    final Path root = verified.root();
    return new ImportedBattlePackage(root, verified.charId(), label, verified.sourceSha(), verified.packageId(),
      verified.hasCorrections() ? root.resolve("corrections") : null, verified.manifestSha256(), userSelected);
  }

  /**
   * The body for this package: the replaced character's battle renderer with the imported model's own identity, holding that character's
   * built-in HD weapon when the release provides one (otherwise the original game's weapon stays visible).
   *
   * @param weapon the built-in HD weapon folder, or null
   */
  HdBattleBody body() throws Exception {
    return this.body(null);
  }

  HdBattleBody body(final Path weapon) throws Exception {
    // The package can sit on disk for a while between opt-in and the first battle.
    final BattleCharacters.Entry character = BattleCharacters.byCharId(this.charId);
    final var current = this.userSelected ? UserBattleReplacement.verify(this.dir.getParent(), this.packageId, character.id()) : ImportedBattlePackageIntegrity.verify(this.dir);
    if(!current.manifestSha256().equals(this.manifestSha256)) {
      throw new IOException("The imported package identity changed after it was selected");
    }
    final var packaged = this.userSelected ? UserAnimationCorrections.packaged(current) : List.<UserAnimationCorrections.Candidate>of();
    if(character.isBow()) {
      final Boolean openHand = this.userSelected ? openBowHand(this.dir.getParent(), character.id()) : null;
      return new RigBowBattleHdModel(this.payload, weapon, this.label, this.sourceSha, character.nativeParts(), this.charId, this.packageId, packaged, openHand);
    }
    return new RigBattleHdModel(this.payload, weapon, this.label, this.sourceSha, character.nativeParts(), this.charId, character.propPart(),
      character.rightHandPart(), character.leftHandPart(), character.weapon() == BattleCharacters.Weapon.FISTS, this.packageId, packaged);
  }

  /** Studio's bow hand choice for a bow character, from the file beside the selection: {@code open}, {@code curled}, or null for the model's default. */
  static Boolean openBowHand(final Path packages, final String character) {
    final Path file = packages.resolve(character + "-bow-open-hand-v1.txt");
    try {
      if(!java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) || java.nio.file.Files.size(file) > 16) {
        return null;
      }
      return switch(java.nio.file.Files.readString(file).trim()) {
        case "open" -> Boolean.TRUE;
        case "curled" -> Boolean.FALSE;
        default -> null;
      };
    } catch(final java.io.IOException e) {
      return null;
    }
  }
}
