package legend.game.combat.hd;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The bundled list of native field models that one imported character calibration may replace. A family is one rig: every
 * form is driven by the same calibration, through {@link Form#driverMap()} where a form carries extra native parts.
 * Packages can only name forms listed here, so a package can never introduce its own replacement target.
 */
public final class FieldFamilyCatalog {
  public static final String RESOURCE = "/legend/game/combat/hd/field-families-v1.json";
  public static final String WEAPON_NONE = "none";
  public static final String WEAPON_SWORD = "sword";

  /** One native model of a family. {@code driverMap} translates rig part indices into this model's part indices. */
  public record Form(String id, String model, String modelSha256, Set<String> alternateModelSha256, String fingerprint, int parts,
                     String weapon, int animationMember, List<Integer> driverMap, List<Integer> nativeVisibleParts) {
    public boolean isModel(final String sha256) {
      return this.modelSha256.equals(sha256) || this.alternateModelSha256.contains(sha256);
    }

    /** Native part of this form that carries rig part {@code rigPart}. */
    public int nativePart(final int rigPart) {
      return this.driverMap.isEmpty() ? rigPart : this.driverMap.get(rigPart);
    }
  }

  public record Family(String id, String character, int charId, String rigGroup, int rigParts, String referenceFormId,
                       String swordFormId, List<Form> forms) {
    public Form form(final String formId) {
      return this.forms.stream().filter(form -> form.id().equals(formId)).findFirst().orElse(null);
    }

    public Form formByModel(final String sha256) {
      return this.forms.stream().filter(form -> form.isModel(sha256)).findFirst().orElse(null);
    }

    public Form reference() {
      return this.form(this.referenceFormId);
    }

    /** Form ids that hold the same weapon, in catalog order. */
    public List<String> formIdsWithWeapon(final String weapon) {
      return this.forms.stream().filter(form -> form.weapon().equals(weapon)).map(Form::id).toList();
    }
  }

  private static Map<String, Family> families;

  private FieldFamilyCatalog() { }

  /** The family replaced by packages for {@code character}, or null. */
  public static Family forCharacter(final String character) {
    return load().get(character);
  }

  public static Family dart() {
    return load().get("dart-native");
  }

  /** Every bundled family, ordered by native character id. */
  public static List<Family> all() {
    return load().values().stream().sorted(java.util.Comparator.comparingInt(Family::charId)).toList();
  }

  private static synchronized Map<String, Family> load() {
    if(families == null) {
      try(final InputStream input = FieldFamilyCatalog.class.getResourceAsStream(RESOURCE)) {
        if(input == null) {
          throw new IllegalStateException("Missing bundled field family catalog " + RESOURCE);
        }
        families = parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
      } catch(final IOException e) {
        throw new IllegalStateException("Unable to read the field family catalog", e);
      }
    }
    return families;
  }

  private static Map<String, Family> parse(final String json) {
    final JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    require(root.get("version").getAsInt() == 1, "unsupported catalog version");
    final Map<String, Family> parsed = new LinkedHashMap<>();
    for(final JsonElement item : root.getAsJsonArray("families")) {
      final JsonObject family = item.getAsJsonObject();
      final int rigParts = family.get("rig_parts").getAsInt();
      final List<Form> forms = new ArrayList<>();
      final Set<String> ids = new HashSet<>();
      final Set<String> models = new HashSet<>();
      for(final JsonElement entry : family.getAsJsonArray("forms")) {
        final JsonObject form = entry.getAsJsonObject();
        final String id = form.get("id").getAsString();
        final int parts = form.get("native_parts").getAsInt();
        final String sha = form.get("native_model_sha256").getAsString();
        final Set<String> alternates = new HashSet<>();
        if(form.has("alternate_model_sha256")) {
          form.getAsJsonArray("alternate_model_sha256").forEach(value -> alternates.add(value.getAsString()));
        }
        final List<Integer> driverMap = integers(form, "driver_map");
        final List<Integer> visible = integers(form, "native_visible_parts");
        require(ids.add(id), "duplicate form " + id);
        require(models.add(sha) && alternates.stream().allMatch(models::add), "duplicate model in form " + id);
        require(driverMap.isEmpty() ? parts == rigParts : driverMap.size() == rigParts
          && driverMap.stream().allMatch(part -> part >= 0 && part < parts) && new HashSet<>(driverMap).size() == rigParts, "invalid driver map in form " + id);
        require(visible.stream().allMatch(part -> part >= 0 && part < parts && !driverMap.contains(part)), "invalid visible parts in form " + id);
        forms.add(new Form(id, form.get("model").getAsString(), sha, Set.copyOf(alternates), form.get("native_fingerprint").getAsString(), parts,
          form.get("weapon").getAsString(), form.has("animation_member") ? form.get("animation_member").getAsInt() : -1, driverMap, visible));
      }
      final Family value = new Family(family.get("id").getAsString(), family.get("character").getAsString(), family.get("char_id").getAsInt(),
        family.get("rig_group").getAsString(), rigParts, family.get("reference_form").getAsString(), family.get("sword_form").getAsString(), List.copyOf(forms));
      require(value.reference() != null && value.reference().driverMap().isEmpty(), "invalid reference form");
      require(value.form(value.swordFormId()) != null, "invalid sword form");
      require(parsed.put(value.character(), value) == null, "duplicate family character");
    }
    return Map.copyOf(parsed);
  }

  private static List<Integer> integers(final JsonObject form, final String key) {
    final List<Integer> values = new ArrayList<>();
    if(form.has(key)) {
      final JsonArray array = form.getAsJsonArray(key);
      array.forEach(value -> values.add(value.getAsInt()));
    }
    return List.copyOf(values);
  }

  private static void require(final boolean condition, final String message) {
    if(!condition) {
      throw new IllegalStateException("Invalid field family catalog: " + message);
    }
  }
}
