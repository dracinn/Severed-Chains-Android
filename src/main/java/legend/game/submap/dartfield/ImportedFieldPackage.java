package legend.game.submap.dartfield;

import com.google.gson.JsonObject;
import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.hd.HdBattleFiles;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserFieldReplacement;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.release.ReleaseRuntime;
import legend.game.submap.fieldparty.FieldAnimationCorrection;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.tmd.TmdObjTable1c;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Verified Dart field package loader for HD Pose Studio {@code dart-native} packages. A package replaces the standing form
 * ({@code SECT/DRGN21.BIN/725/0}) and any further {@link FieldFamilyCatalog} forms it declares.
 */
final class ImportedFieldPackage {
  private static final Logger LOGGER = LogManager.getLogger(ImportedFieldPackage.class);

  final Path dir;
  final Path payload;
  final String sourceSha;
  final String packageId;
  private final String manifestSha256;
  private final boolean userSelected;
  private final Set<String> forms;
  private final String character;

  private ImportedFieldPackage(final ImportedBattlePackageIntegrity.Verified verified, final boolean userSelected) {
    this.dir = verified.root();
    this.payload = this.dir.resolve("payload");
    this.sourceSha = verified.sourceSha();
    this.packageId = verified.packageId();
    this.manifestSha256 = verified.manifestSha256();
    this.userSelected = userSelected;
    this.forms = verified.forms();
    this.character = verified.character();
  }

  /** A selected package of one of the other eight characters, already verified for this launch. */
  static ImportedFieldPackage forParty(final ImportedBattlePackageIntegrity.Verified verified) {
    if(!verified.isField() || "dart-native".equals(verified.character())) {
      throw new IllegalArgumentException("Expected a party field package, got " + verified.character());
    }
    return new ImportedFieldPackage(verified, true);
  }

  String character() {
    return this.character;
  }

  FieldFamilyCatalog.Family family() {
    return FieldFamilyCatalog.forCharacter(this.character);
  }

  static ImportedFieldPackage forLaunch() {
    final var selected = ReleaseRuntime.fieldReplacement();
    if(selected != null) {
      return fromVerified(selected, true);
    }
    return ReleaseRuntime.developmentFieldImportAllowed() ? fromProperty() : null;
  }

  static ImportedFieldPackage fromProperty() {
    final String value = System.getProperty(UserFieldReplacement.OPT_IN_PROPERTY);
    if(value == null || value.isBlank()) {
      return null;
    }
    try {
      return load(Path.of(value));
    } catch(final Exception e) {
      LOGGER.error("Imported Dart field package {} rejected; production Dart V2 retained", value, e);
      return null;
    }
  }

  static ImportedFieldPackage load(final Path folder) throws IOException {
    final var verified = ImportedBattlePackageIntegrity.verify(folder);
    return fromVerified(verified, false);
  }

  private static ImportedFieldPackage fromVerified(final ImportedBattlePackageIntegrity.Verified verified, final boolean userSelected) {
    if(!verified.isField() || !"dart-native".equals(verified.character()) || verified.charId() != 0) {
      throw new IllegalArgumentException("Expected a dart-native standing field package, got " + verified.character());
    }
    return new ImportedFieldPackage(verified, userSelected);
  }

  /** Field family form ids this package replaces. */
  Set<String> forms() {
    return this.forms;
  }

  /**
   * The family form this package replaces for a canonical native model, or null. The live geometry must also match the
   * form's part count and vertex fingerprint.
   */
  FieldFamilyCatalog.Form formFor(final String canonicalModelSha, final TmdObjTable1c[] tables) {
    final FieldFamilyCatalog.Form form = FieldFamilyCatalog.dart().formByModel(canonicalModelSha);
    return form != null && this.forms.contains(form.id()) && matches(form, tables) ? form : null;
  }

  static boolean matches(final FieldFamilyCatalog.Form form, final TmdObjTable1c[] tables) {
    if(tables == null || tables.length != form.parts()) {
      return false;
    }
    try {
      return form.fingerprint().equals(HdBattleFiles.fingerprint(tables));
    } catch(final Exception e) {
      return false;
    }
  }

  static boolean matchesNativeVertexFingerprint(final TmdObjTable1c[] tables) {
    return matches(FieldFamilyCatalog.dart().reference(), tables);
  }

  static boolean matchesSwordVertexFingerprint(final TmdObjTable1c[] tables) {
    return matches(FieldFamilyCatalog.dart().form(FieldFamilyCatalog.dart().swordFormId()), tables);
  }

  ImportedDartFieldModel createModel() throws Exception {
    return this.createModel(FieldFamilyCatalog.dart().reference());
  }

  /** Creates the replacement body for {@code form}, which the package must still declare. */
  ImportedDartFieldModel createModel(final FieldFamilyCatalog.Form form) throws Exception {
    final var current = this.userSelected
      ? UserFieldReplacement.verify(this.dir.getParent(), this.packageId, this.character)
      : ImportedBattlePackageIntegrity.verify(this.dir);
    if(!current.manifestSha256().equals(this.manifestSha256)) {
      throw new IOException("The imported field package changed after it was selected: " + this.packageId);
    }
    final var family = this.family();
    if(!current.isField() || !this.character.equals(current.character()) || current.charId() != family.charId()) {
      throw new IOException("The package does not target the standing field model of " + this.character);
    }
    if(!current.forms().contains(form.id())) {
      throw new IOException("The package does not declare the field form " + form.id());
    }
    final JsonObject replaces = current.manifest().getAsJsonObject("replaces");
    final String nativeSha = replaces.get("native_model_sha256").getAsString();
    final String nativeFp = replaces.get("native_fingerprint").getAsString();
    if(!family.reference().modelSha256().equals(nativeSha) || !family.reference().fingerprint().equals(nativeFp)) {
      throw new IOException("The package native identity does not match " + family.reference().model());
    }
    final Path meshPath = this.payload.resolve("mesh.trls");
    final TrellisMeshData data = TrellisMeshData.read(meshPath);
    final String meshSha = DartFieldModel.hash(meshPath);
    final FieldPartyRigSkin skin = new FieldPartyRigSkin(data.vertices(), this.payload, this.sourceSha, meshSha);
    final List<FieldAnimationCorrection> corrections = new ArrayList<>();
    for(final var c : current.corrections()) {
      corrections.add(FieldAnimationCorrection.loadFromString(
        this.packageId + "/" + c.file(),
        c.text(),
        skin,
        this.sourceSha,
        skin.calibrationFingerprint()
      ));
    }
    // The calibration is made on the family's 15-part rig; forms with extra native parts re-index its drivers.
    if(!form.driverMap().isEmpty()) {
      skin.remapNativeParts(form.driverMap().stream().mapToInt(Integer::intValue).toArray(), form.parts());
    }
    skin.setMotionFixes(family.id(), form.weapon());
    return new ImportedDartFieldModel(this.packageId, this.payload, data, skin, List.copyOf(corrections), this.userSelected, form.id());
  }
}
