package legend.game.npc;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.joml.Quaternionf;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Validated, cyclic NPC animation data. Sampling writes only to caller-owned storage. */
public final class NpcLocomotionPack {
  private static final String FORMAT = "npc-locomotion-v1";
  private static final String DEFAULT = "/legend/game/npc/locomotion/default-humanoid-v1.json";
  private static final int MAX_BYTES = 2 * 1024 * 1024;
  // The required roles are the same 15 roles as StudioCharacterMapper.ROLES.
  private static final Set<String> OPTIONAL = Set.of("Spine", "Spine2", "LeftToeBase", "RightToeBase");
  private static final List<String> ROLES = roles();
  private static final double MIN_LOOP_DOT = Math.cos(Math.toRadians(25.0 / 2.0));

  public enum ClipId {
    IDLE, WALK, RUN, TURN_LEFT, TURN_RIGHT;

    private String key() { return this.name().toLowerCase(Locale.ROOT); }
  }

  /** A phase interval, inclusive at both ends; start > end wraps through phase zero. */
  public record PlantWindow(float startPhi, float endPhi) {
    public boolean contains(final float phi) {
      final double phase = wrap(phi);
      return this.startPhi > this.endPhi ? phase >= this.startPhi || phase <= this.endPhi
        : phase >= this.startPhi && phase <= this.endPhi || phase == 0 && this.endPhi == 1;
    }
  }

  public record ClipInfo(int sampleCount, float normalizedStride, float turnCycleRad,
                         List<PlantWindow> leftPlantWindows, List<PlantWindow> rightPlantWindows) {
    public ClipInfo {
      leftPlantWindows = List.copyOf(leftPlantWindows);
      rightPlantWindows = List.copyOf(rightPlantWindows);
    }
  }

  public static final class PoseOut {
    private final Quaternionf[] rotations = new Quaternionf[ROLES.size()];
    private final boolean[] present = new boolean[ROLES.size()];
    private float hipBobOverLeg;

    public PoseOut() {
      for(int i = 0; i < this.rotations.length; i++) this.rotations[i] = new Quaternionf();
    }

    public float hipBobOverLeg() { return this.hipBobOverLeg; }

    /** Copies a sampled rotation, or returns false without changing dest for an absent role. */
    public boolean rotation(final String role, final Quaternionf dest) {
      final int index = ROLES.indexOf(role);
      if(index < 0 || !this.present[index]) return false;
      dest.set(this.rotations[index]);
      return true;
    }
  }

  private record Sample(Quaternionf[] rotations, float hipBobOverLeg) { }
  private record Clip(ClipInfo info, Sample[] samples) { }

  private final float canonicalLegLength;
  private final Map<ClipId, Clip> clips;

  private NpcLocomotionPack(final float canonicalLegLength, final Map<ClipId, Clip> clips) {
    this.canonicalLegLength = canonicalLegLength;
    this.clips = Map.copyOf(clips);
  }

  public float canonicalLegLength() { return this.canonicalLegLength; }
  public ClipInfo clipInfo(final ClipId clip) { return this.clips.get(Objects.requireNonNull(clip)).info; }

  public static NpcLocomotionPack loadBundledDefault() throws IOException {
    try(final InputStream stream = NpcLocomotionPack.class.getResourceAsStream(DEFAULT)) {
      if(stream == null) throw new IOException("Missing bundled NPC locomotion pack");
      return read(stream);
    }
  }

  public static NpcLocomotionPack loadFile(final Path path) throws IOException {
    final Path absolute = path.toAbsolutePath();
    if(!absolute.equals(absolute.normalize())) throw new IOException("Noncanonical NPC locomotion pack path");
    for(Path ancestor = absolute.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
      NpcRegistry.ordinary(ancestor, true);
    }
    NpcRegistry.ordinary(absolute, false);
    try(final InputStream stream = Files.newInputStream(absolute, LinkOption.NOFOLLOW_LINKS)) {
      return read(stream);
    }
  }

  public void sample(final ClipId clip, final float phi, final PoseOut out) {
    final Sample[] samples = this.clips.get(Objects.requireNonNull(clip)).samples;
    final double frame = wrap(phi) * samples.length;
    final int first = Math.min((int)frame, samples.length - 1);
    final float blend = (float)(frame - first);
    final Sample a = samples[first];
    final Sample b = samples[(first + 1) % samples.length];
    for(int role = 0; role < ROLES.size(); role++) {
      out.present[role] = a.rotations[role] != null;
      if(out.present[role]) a.rotations[role].slerp(b.rotations[role], blend, out.rotations[role]).normalize();
    }
    out.hipBobOverLeg = (float)(a.hipBobOverLeg * (1.0 - blend) + b.hipBobOverLeg * (double)blend);
  }

  private static double wrap(final float phi) {
    if(!Float.isFinite(phi)) throw new IllegalArgumentException("NPC locomotion phase must be finite");
    final double phase = (double)phi - Math.floor(phi);
    return phase == 1 ? 0 : phase;
  }

  private static List<String> roles() {
    final List<String> names = new ArrayList<>(NpcAnalysisProfile.ROLES);
    names.addAll(OPTIONAL);
    return names.stream().sorted().toList();
  }

  private static NpcLocomotionPack read(final InputStream stream) throws IOException {
    final byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
    if(bytes.length > MAX_BYTES) throw new IOException("NPC locomotion pack exceeds 2 MiB");
    final String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    try(final JsonReader reader = new JsonReader(new StringReader(text))) {
      reader.setStrictness(Strictness.STRICT);
      final JsonObject root = object(element(reader, 0), "pack");
      if(reader.peek() != JsonToken.END_DOCUMENT) throw invalid("trailing JSON");
      fields(root, Set.of("format", "version", "canonicalLegLength", "clips"), "pack");
      if(!new JsonPrimitive(FORMAT).equals(root.get("format")) || integer(root.get("version"), "version") != 1) {
        throw invalid("expected " + FORMAT + " version 1");
      }
      final float length = nonNegative(root.get("canonicalLegLength"), "canonicalLegLength", true);
      final JsonObject inputClips = object(root.get("clips"), "clips");
      final Map<ClipId, Clip> clips = new EnumMap<>(ClipId.class);
      if(inputClips.size() != ClipId.values().length) throw invalid("expected exactly five clips");
      for(final ClipId id : ClipId.values()) clips.put(id, readClip(id, object(inputClips.get(id.key()), id.key())));
      return new NpcLocomotionPack(length, clips);
    }
  }

  private static Clip readClip(final ClipId id, final JsonObject input) throws IOException {
    fields(input, Set.of("sampleCount", "normalizedStride", "turnCycleRad", "plantWindows", "samples"), id.key());
    final int count = integer(input.get("sampleCount"), "sampleCount");
    final JsonArray values = array(input.get("samples"), "samples");
    if(count < 32 || count != values.size()) throw invalid(id.key() + ": sampleCount must match samples and be at least 32");
    final float stride = nonNegative(input.get("normalizedStride"), "normalizedStride", id == ClipId.WALK || id == ClipId.RUN);
    final float turn = nonNegative(input.get("turnCycleRad"), "turnCycleRad", id == ClipId.TURN_LEFT || id == ClipId.TURN_RIGHT);
    final JsonObject plants = object(input.get("plantWindows"), "plantWindows");
    fields(plants, Set.of("left", "right"), "plantWindows");
    final ClipInfo info = new ClipInfo(count, stride, turn, window(plants.get("left"), id), window(plants.get("right"), id));
    final Sample[] samples = new Sample[count];
    for(int i = 0; i < count; i++) {
      final JsonObject value = object(values.get(i), id.key() + ".samples[" + i + ']');
      for(final String field : value.keySet()) {
        if(!field.equals("hipBobOverLeg") && !ROLES.contains(field)) throw invalid("unknown sample field " + field);
      }
      final Quaternionf[] rotations = new Quaternionf[ROLES.size()];
      for(int r = 0; r < ROLES.size(); r++) {
        final String role = ROLES.get(r);
        if(value.has(role) || !OPTIONAL.contains(role)) rotations[r] = quaternion(value.get(role), role);
        if(i > 0 && (rotations[r] == null) != (samples[0].rotations[r] == null)) {
          throw invalid(id.key() + ": inconsistent optional role " + role);
        }
      }
      samples[i] = new Sample(rotations, finiteFloat(value.get("hipBobOverLeg"), "hipBobOverLeg"));
    }
    for(int r = 0; r < ROLES.size(); r++) {
      final Quaternionf first = samples[0].rotations[r];
      if(first != null && Math.abs(first.dot(samples[count - 1].rotations[r])) < MIN_LOOP_DOT) {
        throw invalid(id.key() + ": discontinuous loop for " + ROLES.get(r));
      }
    }
    return new Clip(info, samples);
  }

  private static List<PlantWindow> window(final JsonElement value, final ClipId id) throws IOException {
    final JsonArray interval = array(value, "plant window");
    if(interval.isEmpty() && id == ClipId.IDLE) return List.of();
    if(interval.size() != 2) throw invalid("plant window must have two endpoints");
    final double start = number(interval.get(0), "plant start");
    final double end = number(interval.get(1), "plant end");
    if(start < 0 || start > 1 || end < 0 || end > 1 || (float)start == (float)end || start == 1 && end == 0
      || id == ClipId.IDLE && (start != 0 || end != 1)) throw invalid("invalid plant interval");
    return List.of(new PlantWindow((float)start, (float)end));
  }

  private static Quaternionf quaternion(final JsonElement value, final String role) throws IOException {
    final JsonArray q = array(value, role);
    if(q.size() != 4) throw invalid(role + ": expected quaternion [x,y,z,w]");
    final double x = number(q.get(0), role), y = number(q.get(1), role);
    final double z = number(q.get(2), role), w = number(q.get(3), role);
    final double norm = Math.sqrt(x * x + y * y + z * z + w * w);
    if(!(Math.abs(norm - 1) <= 1e-3)) throw invalid(role + ": quaternion is not normalized");
    return new Quaternionf((float)(x / norm), (float)(y / norm), (float)(z / norm), (float)(w / norm)).normalize();
  }

  private static JsonElement element(final JsonReader reader, final int depth) throws IOException {
    if(depth > 7) throw invalid("excessive JSON nesting");
    return switch(reader.peek()) {
      case BEGIN_OBJECT -> {
        final JsonObject obj = new JsonObject();
        reader.beginObject();
        while(reader.hasNext()) {
          final String key = reader.nextName();
          if(obj.has(key)) throw invalid("duplicate field " + key);
          obj.add(key, element(reader, depth + 1));
        }
        reader.endObject();
        yield obj;
      }
      case BEGIN_ARRAY -> {
        final JsonArray arr = new JsonArray();
        reader.beginArray();
        while(reader.hasNext()) arr.add(element(reader, depth + 1));
        reader.endArray();
        yield arr;
      }
      case STRING -> new JsonPrimitive(reader.nextString());
      case NUMBER -> {
        final double number = reader.nextDouble();
        if(!Double.isFinite(number)) throw invalid("non-finite number");
        yield new JsonPrimitive(number);
      }
      default -> throw invalid("unexpected JSON token " + reader.peek());
    };
  }

  private static JsonObject object(final JsonElement value, final String name) throws IOException {
    if(value == null || !value.isJsonObject()) throw invalid("expected object: " + name);
    return value.getAsJsonObject();
  }

  private static JsonArray array(final JsonElement value, final String name) throws IOException {
    if(value == null || !value.isJsonArray()) throw invalid("expected array: " + name);
    return value.getAsJsonArray();
  }

  private static void fields(final JsonObject value, final Set<String> expected, final String name) throws IOException {
    if(!value.keySet().equals(expected)) throw invalid("unexpected or missing fields in " + name);
  }

  private static double number(final JsonElement value, final String name) throws IOException {
    if(value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw invalid("expected number: " + name);
    return value.getAsDouble();
  }

  private static int integer(final JsonElement value, final String name) throws IOException {
    final double number = number(value, name);
    if(number < 0 || number > Integer.MAX_VALUE || number != (int)number) throw invalid("expected integer: " + name);
    return (int)number;
  }

  private static float finiteFloat(final JsonElement value, final String name) throws IOException {
    final float number = (float)number(value, name);
    if(!Float.isFinite(number)) throw invalid("out of float range: " + name);
    return number;
  }

  private static float nonNegative(final JsonElement value, final String name, final boolean positive) throws IOException {
    final float result = finiteFloat(value, name);
    if(number(value, name) < 0 || positive && result <= 0) throw invalid("invalid sign: " + name);
    return result;
  }

  private static IOException invalid(final String reason) {
    return new IOException("Invalid NPC locomotion pack: " + reason);
  }
}
