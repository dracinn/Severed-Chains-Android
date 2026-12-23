package legend.game.submap.dartfield;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.submap.albertfield.AlbertFieldMod;
import legend.game.submap.fieldparty.FieldPartyMod;
import legend.game.submap.fieldparty.FieldPartyModel;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.submap.rosefield.RoseFieldMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The built-in Studio-calibrated field rigs of the eight characters besides Dart: one rig per character for its unarmed forms, drawn like an imported
 * body by {@link ImportedPartyFieldDraw}. Weapon and winged forms stay with the earlier per-form rigs.
 */
final class BuiltInPartyField {
  /** The accepted source model of each character, by native character id. */
  static String sourceSha(final int charId) {
    return switch(charId) {
      case 1 -> FieldPartyModel.LAVITZ.sourceSha();
      case 2 -> FieldPartyModel.SHANA.sourceSha();
      case 3 -> FieldPartyModel.ROSE.sourceSha();
      case 4 -> FieldPartyModel.HASCHEL.sourceSha();
      case 5 -> FieldPartyModel.ALBERT38.sourceSha();
      case 6 -> FieldPartyModel.MERU.sourceSha();
      case 7 -> FieldPartyModel.KONGOL.sourceSha();
      case 8 -> FieldPartyModel.MIRANDA.sourceSha();
      default -> null;
    };
  }

  /** Shana and Rose: their earlier built-in rigs held the feet while standing, so these do too. */
  static boolean holdsIdleFeet(final int charId) {
    return charId == 2 || charId == 3;
  }

  static String name(final FieldFamilyCatalog.Family family) {
    return family.id().substring(0, family.id().indexOf('-'));
  }

  static String property(final FieldFamilyCatalog.Family family) {
    return "builtinfield." + name(family) + ".assets";
  }

  static Set<String> unarmedForms(final FieldFamilyCatalog.Family family) {
    final var forms = new LinkedHashSet<String>();
    family.forms().stream().filter(form -> FieldFamilyCatalog.WEAPON_NONE.equals(form.weapon())).forEach(form -> forms.add(form.id()));
    return forms;
  }

  /** Verifies the payload and builds the source rig for {@code form}. No renderer resources are created. */
  static DartV3Field.Loaded load(final Path assets, final FieldFamilyCatalog.Family family, final FieldFamilyCatalog.Form form) throws IOException {
    final String source = sourceSha(family.charId());
    final JsonObject manifest = JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    for(final String file : new String[] {"mesh.trls", "basecolor.png", "native-weights.bin", "bind.json"}) {
      final var recorded = manifest.getAsJsonObject("files").get(file);
      if(recorded == null || !recorded.getAsString().equals(hash(assets.resolve(file)))) {
        throw new IOException("Built-in " + family.id() + " asset hash mismatch: " + file);
      }
    }
    final JsonObject bind = JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    final String standing = family.reference().modelSha256();
    if(source == null || !source.equals(manifest.get("source_sha256").getAsString())
      || !standing.equals(manifest.get("native_sha256").getAsString())
      || !standing.equals(bind.get("native_sha256").getAsString())
      || bind.get("native_parts").getAsInt() != family.rigParts()) {
      throw new IOException("Not the built-in " + family.id() + " rig");
    }
    final Path meshPath = assets.resolve("mesh.trls");
    final TrellisMeshData data = TrellisMeshData.read(meshPath);
    try {
      final var skin = new FieldPartyRigSkin(data.vertices(), assets, source, hash(meshPath));
      if(!form.driverMap().isEmpty()) {
        skin.remapNativeParts(form.driverMap().stream().mapToInt(Integer::intValue).toArray(), form.parts());
      }
      skin.setMotionFixes(family.id(), form.weapon());
      return new DartV3Field.Loaded(data, skin);
    } catch(final IOException e) {
      throw e;
    } catch(final Exception e) {
      throw new IOException("Built-in " + family.id() + " rig rejected", e);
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

  /** The built-in body for a character, or null when this launch configures none. */
  static ImportedPartyFieldDraw.Replacement replacement(final FieldFamilyCatalog.Family family) {
    final String configured = System.getProperty(property(family));
    if(configured == null || configured.isBlank() || sourceSha(family.charId()) == null) {
      return null;
    }
    final Path assets = Path.of(configured);
    final Set<String> forms = unarmedForms(family);
    // The scripted partial hides these forms stay HD through, as their earlier built-in rigs did.
    final var ignored = new HashSet<>(Arrays.asList(System.getProperty("fieldparty.ignoreMask", "").split(",")));
    return new ImportedPartyFieldDraw.Replacement() {
      @Override
      public FieldFamilyCatalog.Family family() {
        return family;
      }

      @Override
      public Set<String> forms() {
        return forms;
      }

      @Override
      public boolean enabled() {
        return FieldPartyMod.enabled && (family.charId() != 3 || RoseFieldMod.enabled) && (family.charId() != 5 || AlbertFieldMod.enabled);
      }

      @Override
      public boolean keepsBodyThroughPartialHide(final FieldFamilyCatalog.Form form) {
        return ignored.contains(maskName(family, form));
      }

      @Override
      public ImportedPartyFieldDraw.Body create(final FieldFamilyCatalog.Form form) throws Exception {
        final var loaded = load(assets, family, form);
        final var model = new ImportedDartFieldModel("builtin-" + name(family), assets, loaded.data(), loaded.skin(), List.of(), false, form.id());
        final var body = ImportedPartyFieldDraw.body(model);
        return holdsIdleFeet(family.charId()) ? ImportedPartyFieldDraw.holdingIdleFeet(body, model.rig()) : body;
      }
    };
  }

  /** The name {@code fieldparty.ignoreMask} knows this form by: the earlier rig's, so the published list keeps working. */
  private static String maskName(final FieldFamilyCatalog.Family family, final FieldFamilyCatalog.Form form) {
    if(!"standing".equals(form.id())) {
      return form.id();
    }
    // Albert's standing rig was published as albert329; every other standing rig carries the character's name.
    return family.charId() == 5 ? "albert329" : name(family);
  }

  private BuiltInPartyField() { }
}
