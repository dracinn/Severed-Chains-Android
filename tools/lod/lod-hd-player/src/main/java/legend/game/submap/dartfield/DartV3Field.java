package legend.game.submap.dartfield;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.unpacker.FileData;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The built-in V3 Dart field body (Player v0.1.4): one source rig calibrated on Dart's standing field model drives every form of the
 * {@link FieldFamilyCatalog#dart() Dart field family} and the Cut 703 Feyrbrand chase model. User-imported packages keep precedence.
 */
public final class DartV3Field {
  public static final String PROPERTY = "dartfield.v3AssetDir";
  /** Optional second rig for the forms that hold a weapon: the weapon rigs stay as shipped before the recalibration. */
  public static final String WEAPON_PROPERTY = "dartfield.v3WeaponAssetDir";
  public static final String SOURCE_SHA = "7b867bb9fb1c5bdce505b1c9d862816c4419bf668ae01c3651a898b040d65566";
  public static final String PACKAGE_ID = "builtin-dart-v3";

  /**
   * Dart during the opening Feyrbrand chase (cut 703, {@code SECT/DRGN21.BIN/716} object 6). Same 15-part layout and part frames as the
   * standing model, so the rig's drivers map one to one; the sword is part of native part 6, as in the sword form. Its clip stretches the
   * limbs further, so {@link DartV3ChaseFit} keeps the feet and sword aligned. Built-in only: it is not a Studio package target.
   */
  public static final FieldFamilyCatalog.Form CHASE_703 = new FieldFamilyCatalog.Form("chase703", "SECT/DRGN21.BIN/716/198",
    "11d5704d6cd2078e21c8b9697aa90cdc4f3db0a8db3a273f0948309ad02f22b2", Set.of(),
    "08d613b3676e3632cdd5c81753c53cd58f79e43166e66c96c97b59faf290b98b", 15, FieldFamilyCatalog.WEAPON_SWORD, -1, List.of(), List.of());

  private DartV3Field() { }

  /** The nine family forms followed by the chase form. */
  public static List<FieldFamilyCatalog.Form> forms() {
    final var forms = new ArrayList<>(FieldFamilyCatalog.dart().forms());
    forms.add(CHASE_703);
    return Collections.unmodifiableList(forms);
  }

  /** A form matched on this installation: the SHA-256 of its canonical native file was checked. */
  public record Match(FieldFamilyCatalog.Form form, String canonicalSha) { }

  private static Path matchedRoot;
  private static Map<String, Match> matches;

  /** Full geometry fingerprint of a live model -> verified form. Built from the canonical native files; a missing or altered file leaves its form native. */
  static synchronized Map<String, Match> matches(final Path readOnlyFiles) {
    final Path root = readOnlyFiles.toAbsolutePath().normalize();
    if(matches != null && root.equals(matchedRoot)) {
      return matches;
    }
    final var map = new LinkedHashMap<String, Match>();
    for(final var form : forms()) {
      try {
        final Path path = root.resolve(form.model());
        if(!Files.exists(path)) {
          continue;
        }
        final String sha = DartFieldModel.hash(path);
        if(!form.isModel(sha)) {
          continue;
        }
        final var tables = tables(path);
        if(!ImportedFieldPackage.matches(form, tables)) {
          continue;
        }
        map.put(DartFieldMod.fingerprint(tables), new Match(form, sha));
      } catch(final Exception e) {
        org.apache.logging.log4j.LogManager.getLogger(DartV3Field.class).warn("Dart V3 form {} unavailable: {}", form.id(), e.toString());
      }
    }
    matchedRoot = root;
    matches = Collections.unmodifiableMap(map);
    return matches;
  }

  private static TmdObjTable1c[] tables(final Path path) throws IOException {
    return new CContainer("Dart V3 " + path.getFileName(), new FileData(Files.readAllBytes(path))).tmdPtr_00.tmd.objTable;
  }

  /** Verifies the payload and builds the source rig for {@code form}. No renderer resources are created. */
  static Loaded load(final Path assets, final FieldFamilyCatalog.Form form) throws IOException {
    final JsonObject manifest = JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    for(final String name : new String[] {"mesh.trls", "basecolor.png", "native-weights.bin", "bind.json"}) {
      final var recorded = manifest.getAsJsonObject("files").get(name);
      if(recorded == null || !recorded.getAsString().equals(hash(assets.resolve(name)))) {
        throw new IOException("Dart V3 field asset hash mismatch: " + name);
      }
    }
    final JsonObject bind = JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    final String standing = FieldFamilyCatalog.dart().reference().modelSha256();
    if(!SOURCE_SHA.equals(manifest.get("source_sha256").getAsString())
      || !standing.equals(manifest.get("native_sha256").getAsString())
      || !standing.equals(bind.get("native_sha256").getAsString())
      || bind.get("native_parts").getAsInt() != FieldFamilyCatalog.dart().rigParts()) {
      throw new IOException("Not the built-in Dart V3 field rig");
    }
    final Path meshPath = assets.resolve("mesh.trls");
    final TrellisMeshData data = TrellisMeshData.read(meshPath);
    try {
      final var skin = new FieldPartyRigSkin(data.vertices(), assets, SOURCE_SHA, hash(meshPath));
      if(!form.driverMap().isEmpty()) {
        skin.remapNativeParts(form.driverMap().stream().mapToInt(Integer::intValue).toArray(), form.parts());
      }
      skin.setMotionFixes(FieldFamilyCatalog.dart().id(), form.weapon());
      return new Loaded(data, skin);
    } catch(final IOException e) {
      throw e;
    } catch(final Exception e) {
      throw new IOException("Dart V3 field rig rejected", e);
    }
  }

  private static String hash(final Path path) throws IOException {
    try {
      return DartFieldModel.hash(path);
    } catch(final IOException e) {
      throw e;
    } catch(final Exception e) {
      throw new IOException("Unable to hash " + path, e);
    }
  }

  record Loaded(TrellisMeshData data, FieldPartyRigSkin skin) { }

  /** The rig folder that drives {@code form}: the weapon rig for armed forms when one is configured, otherwise {@code assets}. */
  static Path assetsFor(final Path assets, final FieldFamilyCatalog.Form form) {
    final String weaponRig = System.getProperty(WEAPON_PROPERTY);
    return weaponRig == null || weaponRig.isBlank() || FieldFamilyCatalog.WEAPON_NONE.equals(form.weapon()) ? assets : Path.of(weaponRig);
  }

  static ImportedDartFieldModel createModel(final Path configured, final FieldFamilyCatalog.Form form) throws IOException {
    final Path assets = assetsFor(configured, form);
    final var loaded = load(assets, form);
    final var model = new ImportedDartFieldModel(PACKAGE_ID, assets, loaded.data(), loaded.skin(), List.of(), false, form.id());
    if(form == CHASE_703) {
      model.enableChaseFit();
    }
    return model;
  }
}
