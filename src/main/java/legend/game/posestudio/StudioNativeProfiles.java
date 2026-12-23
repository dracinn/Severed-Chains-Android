package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Versioned, read-only profiles of the nine normal-form <b>native battle characters</b>, loaded from the bundled resource
 * {@code hdposestudio/native-battle-profiles-v1.json}.
 *
 * <p>A profile describes the ORIGINAL game character's battle model only: identity, native model fingerprint and file, part count, the anatomical role to native part mapping, hips part, hand
 * and weapon parts, the left/right convention, the parts that drive no role, and the weapon family. It deliberately contains no model-specific calibration (bases, scale, root target), no wrist
 * limits, no skin weights and no approved corrections: those belong to one imported model. The values were extracted from {@code prepare_rig_battle_bind.py} {@code CONFIG}, the battle
 * {@code battle-rig-v1/bind.json} manifests and the battle model sources; a test compares them with those files.
 *
 * <p>These profiles describe native battle layouts. Field layouts, Dart V2 payloads and Dragoon forms are outside this table.
 */
public final class StudioNativeProfiles {
  public static final String RESOURCE = "/hdposestudio/native-battle-profiles-v1.json";
  public static final String FORMAT = "hd-pose-studio-native-battle-profiles";
  public static final int VERSION = 1;

  public record NonDriverPart(int part, String kind) { }

  public record Weapon(String family, int[] parts, String primaryHand, List<String> capabilities) {
    public boolean hasProp() {
      return this.parts.length > 0;
    }
  }

  public record Profile(String id, String displayName, int charId, String nativeFile, String nativeSha256, String nativeFingerprint, int nativeParts, int[] roleParts, int hipsPart, int leftHandPart,
                        int rightHandPart, String leftRightConvention, String leftRightConfirmedBy, List<NonDriverPart> nonDriverParts, Weapon weapon, String identityHash) {
    /** The part that drives the given role (index into {@link StudioCharacterMapper#ROLES}). */
    public int partOfRole(final int role) {
      return this.roleParts[role];
    }

    /** Short identity used in intake files: id, profile set version and the hash of this profile's data. */
    public String identity() {
      return this.id + "@v" + VERSION + ":" + this.identityHash.substring(0, 16);
    }
  }

  private static List<Profile> cache;

  private StudioNativeProfiles() { }

  public static synchronized List<Profile> all() {
    if(cache == null) {
      try(InputStream in = StudioNativeProfiles.class.getResourceAsStream(RESOURCE)) {
        if(in == null) {
          throw new IllegalStateException("Missing resource " + RESOURCE);
        }
        cache = Collections.unmodifiableList(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
      } catch(final IOException e) {
        throw new IllegalStateException("Cannot read " + RESOURCE, e);
      }
    }
    return cache;
  }

  public static Profile byId(final String id) {
    for(final Profile p : all()) {
      if(p.id().equals(id)) {
        return p;
      }
    }
    return StudioNativeFieldProfiles.byId(id);
  }

  public static boolean isField(final Profile p) {
    return p != null && StudioNativeFieldProfiles.metaOf(p.id()) != null;
  }

  public static String domain(final Profile p) {
    return isField(p) ? "field" : "battle";
  }

  static List<Profile> parse(final String text) {
    final JsonObject root = JsonParser.parseString(text).getAsJsonObject();
    if(!FORMAT.equals(root.get("format").getAsString()) || root.get("version").getAsInt() != VERSION) {
      throw new IllegalStateException("Unsupported native profile set");
    }
    final JsonArray roles = root.getAsJsonArray("roles");
    if(roles.size() != StudioCharacterMapper.ROLES.length) {
      throw new IllegalStateException("Role list differs from the mapper");
    }
    for(int i = 0; i < roles.size(); i++) {
      if(!roles.get(i).getAsString().equals(StudioCharacterMapper.ROLES[i])) {
        throw new IllegalStateException("Role order differs from the mapper at " + i);
      }
    }
    final List<Profile> out = new ArrayList<>();
    for(final JsonElement pe : root.getAsJsonArray("profiles")) {
      final JsonObject p = pe.getAsJsonObject();
      final JsonObject rp = p.getAsJsonObject("role_parts");
      final int[] roleParts = new int[StudioCharacterMapper.ROLES.length];
      for(int r = 0; r < roleParts.length; r++) {
        roleParts[r] = rp.get(StudioCharacterMapper.ROLES[r]).getAsInt();
      }
      final List<NonDriverPart> non = new ArrayList<>();
      for(final JsonElement ne : p.getAsJsonArray("non_driver_parts")) {
        non.add(new NonDriverPart(ne.getAsJsonObject().get("part").getAsInt(), ne.getAsJsonObject().get("kind").getAsString()));
      }
      final JsonObject w = p.getAsJsonObject("weapon");
      final JsonArray wp = w.getAsJsonArray("parts");
      final int[] wparts = new int[wp.size()];
      for(int i = 0; i < wparts.length; i++) {
        wparts[i] = wp.get(i).getAsInt();
      }
      final List<String> caps = new ArrayList<>();
      for(final JsonElement c : w.getAsJsonArray("capabilities")) {
        caps.add(c.getAsString());
      }
      final JsonObject hp = p.getAsJsonObject("hand_parts");
      final JsonObject lr = p.getAsJsonObject("left_right");
      final String id = p.get("id").getAsString();
      out.add(new Profile(id, p.get("display_name").getAsString(), p.get("char_id").getAsInt(), p.get("native_file").getAsString(), p.get("native_sha256").getAsString(), p.get("native_fingerprint").getAsString(),
        p.get("native_parts").getAsInt(), roleParts, p.get("hips_part").getAsInt(), hp.get("left").getAsInt(), hp.get("right").getAsInt(), lr.get("convention").getAsString(), lr.get("confirmed_by").getAsString(),
        List.copyOf(non), new Weapon(w.get("family").getAsString(), wparts, w.get("primary_hand").getAsString(), List.copyOf(caps)), StudioCharacterGlb.sha256(p.toString().getBytes(StandardCharsets.UTF_8))));
    }
    return out;
  }

  /** Internal consistency of one profile; an empty list means consistent. */
  public static List<String> check(final Profile p) {
    final List<String> problems = new ArrayList<>();
    final TreeSet<Integer> drivers = new TreeSet<>();
    for(int r = 0; r < p.roleParts().length; r++) {
      final int part = p.roleParts()[r];
      if(part < 0 || part >= p.nativeParts()) {
        problems.add("role " + StudioCharacterMapper.ROLES[r] + " uses part " + part + " outside 0.." + (p.nativeParts() - 1));
      }
      if(!drivers.add(part)) {
        problems.add("part " + part + " drives more than one role");
      }
    }
    final TreeSet<Integer> expected = new TreeSet<>();
    for(int part = 0; part < p.nativeParts(); part++) {
      if(!drivers.contains(part)) {
        expected.add(part);
      }
    }
    final TreeSet<Integer> listed = new TreeSet<>();
    for(final NonDriverPart n : p.nonDriverParts()) {
      listed.add(n.part());
    }
    if(!expected.equals(listed)) {
      problems.add("non-driver parts " + listed + " differ from the parts that drive no role " + expected);
    }
    if(p.roleParts()[StudioCharacterMapper.HIPS] != p.hipsPart()) {
      problems.add("hips part differs from the Hips role part");
    }
    if(p.roleParts()[StudioCharacterMapper.LEFT_HAND] != p.leftHandPart() || p.roleParts()[StudioCharacterMapper.RIGHT_HAND] != p.rightHandPart()) {
      problems.add("hand parts differ from the hand role parts");
    }
    for(final int w : p.weapon().parts()) {
      if(!listed.contains(w)) {
        problems.add("weapon part " + w + " is not listed as a non-driver part");
      }
    }
    return problems;
  }

  /** Human text for the weapon family. */
  public static String weaponText(final Profile p) {
    return switch(p.weapon().family()) {
      case "fists" -> "bare hands";
      case "bow" -> "bow";
      default -> p.weapon().family();
    };
  }

  /** The ids that exist, in file order. */
  public static List<String> ids() {
    final Map<String, Profile> m = new LinkedHashMap<>();
    for(final Profile p : all()) {
      m.put(p.id(), p);
    }
    return List.copyOf(m.keySet());
  }
}
