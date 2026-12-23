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

/**
 * Qualified standing/movement field profiles loaded from {@code /hdposestudio/native-field-profiles-v1.json}.
 * Only entries carrying full role/calibration metadata (currently {@code dart-native}, {@code SECT/DRGN21.BIN/725/0})
 * are exposed as import targets. {@code dart-sword} ({@code SECT/DRGN21.BIN/725/66}) is not a separate target: it is the sword-equipped form of {@code dart-native}
 * (same 15-part skeleton, native sword on hand part 6) and is declared by the same package.
 */
public final class StudioNativeFieldProfiles {
  public static final String RESOURCE = "/hdposestudio/native-field-profiles-v1.json";
  public static final String FORMAT = "hd-pose-studio-native-field-profiles";
  public static final int VERSION = 1;

  public record FieldMeta(
    String id,
    String archive,
    int modelMember,
    String textureMember,
    int firstAnimationMember,
    int animationSlots,
    String axesMode,
    int[] heightParts
  ) { }

  /** The sword-equipped field form of a field profile: retail identity, animation bank and the sword faces on the shared hand part. */
  public record SwordForm(
    String id,
    String formOf,
    String nativeFile,
    String nativeSha256,
    String nativeFingerprint,
    int nativeParts,
    int firstAnimationMember,
    int animationSlots,
    int swordPart,
    int[] faceIndices
  ) { }

  private static Map<String, SwordForm> swordCache;
  private static List<StudioNativeProfiles.Profile> profilesCache;
  private static Map<String, FieldMeta> metaCache;

  private StudioNativeFieldProfiles() { }

  private static synchronized void loadIfNeeded() {
    if(profilesCache != null) {
      return;
    }
    try(InputStream in = StudioNativeFieldProfiles.class.getResourceAsStream(RESOURCE)) {
      if(in == null) {
        throw new IllegalStateException("Missing resource " + RESOURCE);
      }
      final JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
      if(!FORMAT.equals(root.get("format").getAsString()) || root.get("version").getAsInt() != VERSION) {
        throw new IllegalStateException("Unsupported native field profile set");
      }
      final List<StudioNativeProfiles.Profile> profiles = new ArrayList<>();
      final Map<String, FieldMeta> meta = new LinkedHashMap<>();
      final Map<String, SwordForm> swords = new LinkedHashMap<>();
      for(final JsonElement pe : root.getAsJsonArray("profiles")) {
        final JsonObject p = pe.getAsJsonObject();
        if(p.has("form_of")) {
          final JsonObject sw = p.getAsJsonObject("native_sword");
          final JsonArray faces = sw.getAsJsonArray("face_indices");
          final int[] faceIndices = new int[faces.size()];
          for(int i = 0; i < faceIndices.length; i++) {
            faceIndices[i] = faces.get(i).getAsInt();
          }
          swords.put(p.get("form_of").getAsString(), new SwordForm(p.get("id").getAsString(), p.get("form_of").getAsString(),
            p.get("archive").getAsString() + "/" + p.get("model_member").getAsInt(), p.get("native_sha256").getAsString(), p.get("native_fingerprint").getAsString(),
            p.get("native_parts").getAsInt(), p.get("first_animation_member").getAsInt(), p.get("animation_slots").getAsInt(), sw.get("part").getAsInt(), faceIndices));
          continue;
        }
        if(!p.has("role_parts") || !"dart-native".equals(p.get("id").getAsString())) {
          continue;
        }
        final JsonObject rp = p.getAsJsonObject("role_parts");
        final int[] roleParts = new int[StudioCharacterMapper.ROLES.length];
        for(int r = 0; r < roleParts.length; r++) {
          roleParts[r] = rp.get(StudioCharacterMapper.ROLES[r]).getAsInt();
        }
        final List<StudioNativeProfiles.NonDriverPart> non = new ArrayList<>();
        for(final JsonElement ne : p.getAsJsonArray("non_driver_parts")) {
          non.add(new StudioNativeProfiles.NonDriverPart(ne.getAsJsonObject().get("part").getAsInt(), ne.getAsJsonObject().get("kind").getAsString()));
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
        final String archive = p.get("archive").getAsString();
        final int modelMember = p.get("model_member").getAsInt();
        final String nativeFile = archive + "/" + modelMember;
        final String identityHash = StudioCharacterGlb.sha256(p.toString().getBytes(StandardCharsets.UTF_8));
        profiles.add(new StudioNativeProfiles.Profile(
          id,
          p.get("display_name").getAsString(),
          p.get("char_id").getAsInt(),
          nativeFile,
          p.get("native_sha256").getAsString(),
          p.get("native_fingerprint").getAsString(),
          p.get("native_parts").getAsInt(),
          roleParts,
          p.get("hips_part").getAsInt(),
          hp.get("left").getAsInt(),
          hp.get("right").getAsInt(),
          lr.get("convention").getAsString(),
          lr.get("confirmed_by").getAsString(),
          List.copyOf(non),
          new StudioNativeProfiles.Weapon(w.get("family").getAsString(), wparts, w.get("primary_hand").getAsString(), List.copyOf(caps)),
          identityHash
        ));
        final JsonArray hpa = p.getAsJsonArray("height_parts");
        final int[] heightParts = new int[hpa.size()];
        for(int i = 0; i < heightParts.length; i++) {
          heightParts[i] = hpa.get(i).getAsInt();
        }
        meta.put(id, new FieldMeta(
          id,
          archive,
          modelMember,
          p.get("texture_member").getAsString(),
          p.get("first_animation_member").getAsInt(),
          p.get("animation_slots").getAsInt(),
          p.get("axes_mode").getAsString(),
          heightParts
        ));
      }
      profilesCache = Collections.unmodifiableList(profiles);
      metaCache = Collections.unmodifiableMap(meta);
      swordCache = Collections.unmodifiableMap(swords);
    } catch(final IOException e) {
      throw new IllegalStateException("Cannot read " + RESOURCE, e);
    }
  }

  public static List<StudioNativeProfiles.Profile> all() {
    loadIfNeeded();
    return profilesCache;
  }

  public static StudioNativeProfiles.Profile byId(final String id) {
    for(final var p : all()) {
      if(p.id().equals(id)) {
        return p;
      }
    }
    return null;
  }

  /** The sword-equipped form of a field profile, or null when the profile has none. */
  public static SwordForm swordFormOf(final String profileId) {
    loadIfNeeded();
    return swordCache.get(profileId);
  }

  /**
   * Verifies the retail sword-equipped form against the qualified identity and against the standing form: same SHA-256 and vertex fingerprint, the same 15-part
   * skeleton, and identical geometry on every part except the shared hand part that carries the sword. Throws when the retail data differs.
   */
  public static void verifySwordForm(final String profileId, final java.nio.file.Path files) throws IOException {
    final SwordForm form = swordFormOf(profileId);
    final var standing = byId(profileId);
    if(form == null || standing == null) {
      throw new IOException("The profile has no sword-equipped field form.");
    }
    final java.nio.file.Path swordFile = files.resolve(form.nativeFile());
    final byte[] swordBytes = java.nio.file.Files.readAllBytes(swordFile);
    if(!form.nativeSha256().equals(StudioCharacterGlb.sha256(swordBytes))) {
      throw new IOException("The sword-equipped native model is not the qualified retail model (SHA-256 differs).");
    }
    final double[][][] sword = StudioNativeReference.readModelVertices(swordBytes);
    if(sword.length != form.nativeParts() || !form.nativeFingerprint().equals(StudioNativeReference.fingerprint(sword))) {
      throw new IOException("The sword-equipped native model's vertex fingerprint differs from the profile.");
    }
    final double[][][] body = StudioNativeReference.readModelVertices(java.nio.file.Files.readAllBytes(files.resolve(standing.nativeFile())));
    if(body.length != sword.length) {
      throw new IOException("The sword-equipped form does not share the standing form's skeleton.");
    }
    for(int part = 0; part < body.length; part++) {
      if(part != form.swordPart() && !java.util.Arrays.deepEquals(body[part], sword[part])) {
        throw new IOException("The sword-equipped form differs from the standing form on part " + part + ".");
      }
    }
  }

  public static FieldMeta metaOf(final String id) {
    loadIfNeeded();
    return metaCache.get(id);
  }
}
