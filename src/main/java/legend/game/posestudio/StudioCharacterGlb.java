package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Phase 12B: a Java reader and validator for a skinned humanoid GLB. It checks the embedded texture with a bounded decode and retains its original bytes.
 *
 * <p>The structure of the check follows {@link StudioWeaponImporter#precheck} (container, chunk, buffer view and accessor bounds, unsupported kinds); the data that is read is the data
 * the accepted character pipeline reads with {@code tools/plos/inspect_authored_rig.py}: positions, normals, UVs, indices, joints, weights, inverse-bind matrices, node hierarchy and the
 * embedded base-colour image. Joint pivots are the translation of the inverse of the inverse-bind matrix, exactly as {@code prepare_lavitz_rig.py} computes them.
 *
 * <p>Everything is validated against bounded sizes <b>before</b> a large array is allocated. Nothing is silently changed: influences are never reduced, weights are never normalised, geometry
 * and textures are never modified, node transforms that are not understood are rejected. The original bytes are kept so that the intake can store them byte for byte.
 *
 * <p>Supported input: one mesh, one primitive (triangle list), one skin (40 to 80 joints, the engine's V3 range), one material with an embedded PNG or JPEG base-colour texture,
 * up to four influences per vertex, float positions/normals/UVs/weights, glTF 2.0 .glb without compression or external files.
 */
public final class StudioCharacterGlb {
  public static final String READER_VERSION = "12B-1";
  public static final long MAX_FILE_BYTES = 128L * 1024 * 1024;
  public static final long MAX_JSON_BYTES = 16L * 1024 * 1024;
  public static final int MAX_NODES = 4096;
  public static final int MAX_ACCESSORS = 16384;
  public static final int MAX_BUFFER_VIEWS = 16384;
  public static final int MAX_VERTICES = 500_000;
  public static final int MAX_INDICES = 3_000_000;
  public static final int MIN_JOINTS = 40;
  public static final int MAX_JOINTS = 80;
  public static final long MAX_TEXTURE_BYTES = 64L * 1024 * 1024;
  public static final int MAX_TEXTURE_SIDE = 8192;
  public static final long MAX_TEXTURE_PIXELS = 40_000_000L;
  /** A vertex whose weights do not sum to 1 within this is rejected (never normalised). */
  public static final double WEIGHT_SUM_ERROR = 1e-3;
  /** Between this and {@link #WEIGHT_SUM_ERROR} the sums are reported (the engine's own check is 1e-6). */
  public static final double WEIGHT_SUM_WARN = 1e-6;
  private static final double RIGID_TOL = 1e-3;

  public enum Severity { ERROR, WARNING, INFO }

  /** One finding. {@code joint} is the skin joint index it is about, or -1. */
  public record Issue(Severity severity, String code, String message, int joint) {
    public Issue(final Severity severity, final String code, final String message) {
      this(severity, code, message, -1);
    }
  }

  /** Everything read from a valid file. Arrays are never modified after reading. */
  public static final class Model {
    public String fileName;
    public long fileBytes;
    public String sha256;
    public byte[] sourceBytes;
    public int vertexCount;
    public int triangleCount;
    public float[] positions;
    public float[] normals;
    public float[] uvs;
    public int[] indices;
    /** Four joint indices per vertex (skin joint order). */
    public int[] joints;
    /** Four weights per vertex, as stored. */
    public float[] weights;
    public int jointCount;
    public String[] jointNames;
    /** glTF node index of every joint. */
    public int[] jointNodes;
    /** Nearest ancestor that is a skin joint, or -1 for a root joint. */
    public int[] parents;
    public int[] roots;
    /** Joint pivots in mesh space: translation of the inverse of the inverse-bind matrix. */
    public double[][] pivots;
    /** Inverse-bind matrices as stored (column-major, 16 values each). */
    public double[][] inverseBind;
    /** World matrices of the joint nodes in the file (column-major). */
    public double[][] jointWorld;
    public double[] meshNodeWorld;
    public String meshNodeName;
    public int[] weightedVertices;
    public float[] boundsMin;
    public float[] boundsMax;
    public byte[] textureBytes;
    public String textureMime;
    public int textureWidth;
    public int textureHeight;
    public int animationCount;
    public int imageCount;
    public final List<String> extensionsUsed = new ArrayList<>();
    /** Maximum deviation of |weight sum - 1| over all vertices. */
    public double maxWeightSumError;
    public double maxBindPoseDeviation;

    public String jointName(final int j) {
      return this.jointNames[j];
    }
  }

  public static final class Result {
    public final List<Issue> issues = new ArrayList<>();
    public Model model;

    public boolean ok() {
      return this.model != null && this.errors().isEmpty();
    }

    public List<Issue> errors() {
      return this.issues.stream().filter(i -> i.severity() == Severity.ERROR).toList();
    }

    public List<Issue> warnings() {
      return this.issues.stream().filter(i -> i.severity() == Severity.WARNING).toList();
    }

    void error(final String code, final String message) {
      this.issues.add(new Issue(Severity.ERROR, code, message));
    }

    void warn(final String code, final String message) {
      this.issues.add(new Issue(Severity.WARNING, code, message));
    }

    void info(final String code, final String message) {
      this.issues.add(new Issue(Severity.INFO, code, message));
    }

    public boolean has(final String code) {
      return this.issues.stream().anyMatch(i -> i.code().equals(code));
    }
  }

  private StudioCharacterGlb() { }

  /** Reads and validates a file. Never throws for a bad file; the problems are in {@link Result#issues}. */
  public static Result read(final Path file) {
    final Result r = new Result();
    final long size;
    try {
      if(!Files.isRegularFile(file)) {
        r.error("NOT_A_FILE", "The file does not exist or is not a regular file: " + file);
        return r;
      }
      size = Files.size(file);
    } catch(final IOException | RuntimeException e) {
      r.error("UNREADABLE", "The file cannot be read: " + e.getMessage());
      return r;
    }
    if(size > MAX_FILE_BYTES) {
      r.error("FILE_TOO_LARGE", "The file is " + (size >> 20) + " MB; the importer accepts at most " + (MAX_FILE_BYTES >> 20) + " MB.");
      return r;
    }
    final byte[] data;
    try {
      data = Files.readAllBytes(file);
    } catch(final IOException | RuntimeException | OutOfMemoryError e) {
      r.error("UNREADABLE", "The file cannot be read: " + e.getMessage());
      return r;
    }
    return read(data, file.getFileName() == null ? "model.glb" : file.getFileName().toString());
  }

  /** Reads and validates GLB bytes. */
  public static Result read(final byte[] data, final String fileName) {
    final Result r = new Result();
    try {
      new Reader(data, fileName, r).run();
    } catch(final Fail f) {
      // the failure is already recorded as an error
    } catch(final RuntimeException e) {
      r.error("DAMAGED", "The file could not be understood (" + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()) + "). It may be damaged.");
    }
    if(!r.errors().isEmpty()) {
      r.model = null;
    }
    return r;
  }

  private static final class Fail extends RuntimeException {
    Fail() {
      super(null, null, false, false);
    }
  }

  private record Acc(long start, long stride, int count, int comp, int width, int compSize) { }

  private static final class Reader {
    private final byte[] data;
    private final String fileName;
    private final Result r;
    private JsonObject root;
    private ByteBuffer bin;
    private int binStart;
    private int binLen;
    private JsonArray views;
    private JsonArray accessors;

    Reader(final byte[] data, final String fileName, final Result r) {
      this.data = data;
      this.fileName = fileName;
      this.r = r;
    }

    private Fail fail(final String code, final String message) {
      this.r.error(code, message);
      return new Fail();
    }

    void run() {
      this.container();
      this.extensions();
      this.buffers();
      final JsonObject mesh = this.structure();
      final Model m = new Model();
      m.fileName = this.fileName;
      m.fileBytes = this.data.length;
      m.sourceBytes = this.data;
      m.sha256 = sha256(this.data);
      this.skeleton(m);
      this.geometry(m, mesh);
      this.bindPose(m);
      this.texture(m);
      this.misc(m);
      this.r.model = m;
    }

    // ---- container ----------------------------------------------------------------------------------------------------------------------------------------------------------

    private void container() {
      final byte[] d = this.data;
      if(d.length < 28) {
        throw this.fail("TOO_SMALL", "The file is too small to be a GLB.");
      }
      final ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
      if(b.getInt(0) != 0x46546C67) {
        throw this.fail("NOT_GLB", "This is not a binary glTF (.glb) file (missing the glTF header). A .gltf with separate files is not supported; export a self-contained .glb.");
      }
      final int version = b.getInt(4);
      if(version != 2) {
        throw this.fail("VERSION", "Unsupported glTF version " + version + " (only glTF 2.0 .glb).");
      }
      final long declared = b.getInt(8) & 0xFFFFFFFFL;
      if(declared != d.length) {
        throw this.fail("TRUNCATED", "The GLB is damaged or truncated (its header says " + declared + " bytes, the file has " + d.length + ").");
      }
      final long jsonLen = b.getInt(12) & 0xFFFFFFFFL;
      if(b.getInt(16) != 0x4E4F534A) {
        throw this.fail("NO_JSON", "The GLB is damaged: the first chunk is not the JSON chunk.");
      }
      if(jsonLen > MAX_JSON_BYTES) {
        throw this.fail("JSON_TOO_LARGE", "The GLB description (JSON) is " + (jsonLen >> 20) + " MB, more than the " + (MAX_JSON_BYTES >> 20) + " MB limit.");
      }
      if(20 + jsonLen > d.length) {
        throw this.fail("JSON_BOUNDS", "The GLB is damaged: the JSON chunk is longer than the file.");
      }
      try {
        this.root = JsonParser.parseString(new String(d, 20, (int)jsonLen, StandardCharsets.UTF_8)).getAsJsonObject();
      } catch(final RuntimeException e) {
        throw this.fail("JSON_INVALID", "The GLB is damaged: its JSON chunk cannot be read.");
      }
      long pos = 20 + jsonLen;
      if(pos % 4 != 0) {
        this.r.warn("CHUNK_ALIGN", "The JSON chunk is not 4-byte aligned; reading continues.");
      }
      // Chunk walk: exactly one BIN chunk is used, others are reported.
      int bins = 0;
      while(pos + 8 <= d.length) {
        final long len = b.getInt((int)pos) & 0xFFFFFFFFL;
        final int type = b.getInt((int)pos + 4);
        if(pos + 8 + len > d.length) {
          throw this.fail("CHUNK_BOUNDS", "The GLB is damaged: a chunk is longer than the file.");
        }
        if(type == 0x004E4942) {
          if(bins++ == 0) {
            this.binStart = (int)pos + 8;
            this.binLen = (int)len;
          }
        } else {
          this.r.warn("CHUNK_UNKNOWN", "The GLB contains an unknown chunk type 0x" + Integer.toHexString(type) + " that is ignored.");
        }
        pos += 8 + len;
      }
      if(pos != d.length) {
        throw this.fail("CHUNK_TRAILING", "The GLB is damaged: " + (d.length - pos) + " unexplained bytes follow the last chunk.");
      }
      if(bins == 0) {
        throw this.fail("NO_BIN", "The GLB has no binary chunk, so it holds no geometry.");
      }
      if(bins > 1) {
        this.r.warn("CHUNK_MULTIPLE_BIN", "The GLB has several binary chunks; only the first is used.");
      }
      this.bin = ByteBuffer.wrap(d, this.binStart, this.binLen).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void extensions() {
      if(this.root.has("extensionsRequired") && this.root.get("extensionsRequired").isJsonArray()) {
        for(final JsonElement ex : this.root.getAsJsonArray("extensionsRequired")) {
          final String name = ex.getAsString();
          if(name.contains("draco") || name.contains("meshopt") || name.contains("quantiz")) {
            throw this.fail("COMPRESSED", "The file uses the compressed-geometry extension " + name + ", which this importer cannot read. Export an uncompressed .glb (no Draco, no meshopt, no quantization).");
          }
          this.r.error("EXTENSION_REQUIRED", "The file requires the glTF extension " + name + ", which this importer does not support.");
        }
        if(!this.r.errors().isEmpty()) {
          throw new Fail();
        }
      }
    }

    private void buffers() {
      final JsonArray bufs = arr(this.root, "buffers");
      if(bufs.size() != 1) {
        throw this.fail("BUFFERS", "The file has " + bufs.size() + " buffers; exactly one embedded buffer is supported.");
      }
      final JsonObject b0 = bufs.get(0).getAsJsonObject();
      if(b0.has("uri")) {
        throw this.fail("EXTERNAL_BUFFER", "The file refers to an external buffer (a separate file or an embedded data address). Export a self-contained .glb.");
      }
      final long declared = lng(b0, "byteLength", -1);
      if(declared < 0 || declared > this.binLen) {
        throw this.fail("BUFFER_BOUNDS", "The GLB is damaged: its buffer is longer than the binary chunk.");
      }
      this.views = arr(this.root, "bufferViews");
      this.accessors = arr(this.root, "accessors");
      if(this.views.size() > MAX_BUFFER_VIEWS || this.accessors.size() > MAX_ACCESSORS) {
        throw this.fail("TOO_MANY_ACCESSORS", "The file declares an unreasonable number of accessors or buffer views (" + this.accessors.size() + " / " + this.views.size() + ").");
      }
      for(int i = 0; i < this.views.size(); i++) {
        final JsonObject v = this.views.get(i).getAsJsonObject();
        if(lng(v, "buffer", 0) != 0) {
          throw this.fail("BUFFER_VIEW", "The GLB is damaged: buffer view " + i + " refers to a missing buffer.");
        }
        final long off = lng(v, "byteOffset", 0);
        final long len = lng(v, "byteLength", -1);
        if(off < 0 || len < 0 || off + len > declared) {
          throw this.fail("BUFFER_VIEW_BOUNDS", "The GLB is damaged: buffer view " + i + " lies outside the binary data.");
        }
        final long stride = lng(v, "byteStride", 0);
        if(stride < 0 || stride > 252) {
          throw this.fail("BUFFER_VIEW_STRIDE", "The GLB is damaged: buffer view " + i + " has an invalid byte stride.");
        }
      }
      for(int i = 0; i < this.accessors.size(); i++) {
        final JsonObject a = this.accessors.get(i).getAsJsonObject();
        if(a.has("sparse")) {
          throw this.fail("SPARSE", "Accessor " + i + " is a sparse accessor, which is not supported.");
        }
        if(!a.has("bufferView")) {
          continue;
        }
        this.checkAccessor(i, a);
      }
    }

    private Acc checkAccessor(final int index, final JsonObject a) {
      final int vi = (int)lng(a, "bufferView", -1);
      if(vi < 0 || vi >= this.views.size()) {
        throw this.fail("ACCESSOR_VIEW", "The GLB is damaged: accessor " + index + " refers to a missing buffer view.");
      }
      final int comp = (int)lng(a, "componentType", 0);
      final int compSize = switch(comp) {
        case 5120, 5121 -> 1;
        case 5122, 5123 -> 2;
        case 5125, 5126 -> 4;
        default -> -1;
      };
      final String type = a.has("type") ? a.get("type").getAsString() : "";
      final int width = switch(type) {
        case "SCALAR" -> 1;
        case "VEC2" -> 2;
        case "VEC3" -> 3;
        case "VEC4", "MAT2" -> 4;
        case "MAT3" -> 9;
        case "MAT4" -> 16;
        default -> -1;
      };
      final long count = lng(a, "count", -1);
      if(compSize < 0 || width < 0 || count < 0 || count > Integer.MAX_VALUE) {
        throw this.fail("ACCESSOR_TYPE", "The GLB is damaged: accessor " + index + " has an invalid type or count.");
      }
      final JsonObject v = this.views.get(vi).getAsJsonObject();
      final long vStart = lng(v, "byteOffset", 0);
      final long vLen = lng(v, "byteLength", 0);
      long stride = lng(v, "byteStride", 0);
      final long elem = (long)compSize * width;
      if(stride == 0) {
        stride = elem;
      } else if(stride < elem) {
        throw this.fail("ACCESSOR_STRIDE", "The GLB is damaged: accessor " + index + " has a byte stride smaller than one element.");
      }
      final long accOff = lng(a, "byteOffset", 0);
      if(accOff < 0) {
        throw this.fail("ACCESSOR_OFFSET", "The GLB is damaged: accessor " + index + " has a negative offset.");
      }
      final long need = accOff + (count == 0 ? 0 : (count - 1) * stride + elem);
      if(need > vLen) {
        throw this.fail("ACCESSOR_BOUNDS", "The GLB is damaged: accessor " + index + " reads past its buffer view.");
      }
      return new Acc(this.binStart + vStart + accOff, stride, (int)count, comp, width, compSize);
    }

    private Acc accessor(final int index, final String what) {
      if(index < 0 || index >= this.accessors.size()) {
        throw this.fail("ACCESSOR_MISSING", "The " + what + " refers to accessor " + index + ", which does not exist.");
      }
      final JsonObject a = this.accessors.get(index).getAsJsonObject();
      if(!a.has("bufferView")) {
        throw this.fail("ACCESSOR_NO_DATA", "The " + what + " has no data (its accessor has no buffer view).");
      }
      return this.checkAccessor(index, a);
    }

    // ---- structure ----------------------------------------------------------------------------------------------------------------------------------------------------------

    private JsonObject structure() {
      final JsonArray meshes = arr(this.root, "meshes");
      if(meshes.size() != 1) {
        throw this.fail("MESH_COUNT", "The file has " + meshes.size() + " meshes; exactly one mesh is supported (merge the parts of the character into one mesh).");
      }
      final JsonObject mesh = meshes.get(0).getAsJsonObject();
      final JsonArray prims = arr(mesh, "primitives");
      if(prims.size() != 1) {
        throw this.fail("PRIMITIVE_COUNT", "The mesh has " + prims.size() + " primitives; exactly one primitive (one material) is supported.");
      }
      final int skins = arr(this.root, "skins").size();
      if(skins != 1) {
        throw this.fail("SKIN_COUNT", skins == 0 ? "The file has no skin (skeleton). This importer needs a skinned, rigged character; automatic rigging is not offered." : "The file has " + skins + " skins; exactly one skin is supported.");
      }
      if(arr(this.root, "materials").size() != 1) {
        throw this.fail("MATERIAL_COUNT", "The file has " + arr(this.root, "materials").size() + " materials; exactly one material is supported.");
      }
      final JsonObject p = prims.get(0).getAsJsonObject();
      if(p.has("mode") && p.get("mode").getAsInt() != 4) {
        throw this.fail("PRIMITIVE_MODE", "The mesh is not a triangle list (primitive mode " + p.get("mode").getAsInt() + "). Points, lines and strips are not supported.");
      }
      if(p.has("targets") || (mesh.has("weights") && !mesh.getAsJsonArray("weights").isEmpty())) {
        throw this.fail("MORPH", "The mesh has morph targets (blend shapes). They are not supported; remove them or bake them.");
      }
      if(!p.has("indices")) {
        throw this.fail("NO_INDICES", "The mesh has no index buffer (non-indexed geometry is not supported).");
      }
      if(p.has("material") && p.get("material").getAsInt() != 0) {
        throw this.fail("MATERIAL_REF", "The mesh refers to a material that does not exist.");
      }
      final JsonObject at = p.has("attributes") ? p.getAsJsonObject("attributes") : new JsonObject();
      for(final String k : new String[] {"POSITION", "NORMAL", "TEXCOORD_0", "JOINTS_0", "WEIGHTS_0"}) {
        if(!at.has(k)) {
          throw this.fail("ATTRIBUTE_MISSING", "The mesh has no " + switch(k) {
            case "POSITION" -> "positions";
            case "NORMAL" -> "normals (they are not computed or repaired here; export them)";
            case "TEXCOORD_0" -> "UV coordinates, so it cannot show a texture";
            case "JOINTS_0" -> "joint indices (it is not skinned)";
            default -> "skin weights";
          } + ".");
        }
      }
      if(at.has("JOINTS_1") || at.has("WEIGHTS_1")) {
        throw this.fail("INFLUENCES", "The mesh uses more than four skin influences per vertex (JOINTS_1/WEIGHTS_1). Reducing them is a change of the skin, so it is not done silently; limit the weights to four joints per vertex in your 3D tool.");
      }
      for(final String k : at.keySet()) {
        if(k.startsWith("COLOR_") || k.equals("TANGENT") || (k.startsWith("TEXCOORD_") && !k.equals("TEXCOORD_0"))) {
          this.r.warn("ATTRIBUTE_IGNORED", "The mesh carries " + k + ", which is not used and not carried into the intake.");
        } else if(!List.of("POSITION", "NORMAL", "TEXCOORD_0", "JOINTS_0", "WEIGHTS_0").contains(k)) {
          this.r.warn("ATTRIBUTE_UNKNOWN", "The mesh carries the attribute " + k + ", which is not used.");
        }
      }
      return p;
    }

    // ---- skeleton -----------------------------------------------------------------------------------------------------------------------------------------------------------

    private double[][] nodeLocal;
    private int[] nodeParent;
    private double[][] nodeWorld;
    private JsonArray nodes;

    private void skeleton(final Model m) {
      this.nodes = arr(this.root, "nodes");
      final int n = this.nodes.size();
      if(n == 0 || n > MAX_NODES) {
        throw this.fail("NODE_COUNT", "The file has " + n + " nodes; between 1 and " + MAX_NODES + " are supported.");
      }
      this.nodeParent = new int[n];
      java.util.Arrays.fill(this.nodeParent, -1);
      for(int i = 0; i < n; i++) {
        final JsonObject nd = this.nodes.get(i).getAsJsonObject();
        if(nd.has("children")) {
          for(final JsonElement c : nd.getAsJsonArray("children")) {
            final int ci = c.getAsInt();
            if(ci < 0 || ci >= n) {
              throw this.fail("NODE_CHILD", "The GLB is damaged: node " + i + " lists a child that does not exist.");
            }
            if(this.nodeParent[ci] != -1) {
              throw this.fail("NODE_TWO_PARENTS", "The GLB is damaged: node " + ci + " has more than one parent.");
            }
            if(ci == i) {
              throw this.fail("NODE_CYCLE", "The GLB is damaged: node " + i + " is its own child.");
            }
            this.nodeParent[ci] = i;
          }
        }
      }
      // cycle check: every chain of parents must end at a root within n steps
      for(int i = 0; i < n; i++) {
        int steps = 0;
        for(int k = i; k >= 0; k = this.nodeParent[k]) {
          if(++steps > n) {
            throw this.fail("NODE_CYCLE", "The skeleton hierarchy contains a cycle (a node is its own ancestor).");
          }
        }
      }
      this.nodeLocal = new double[n][];
      for(int i = 0; i < n; i++) {
        this.nodeLocal[i] = this.localMatrix(i, this.nodes.get(i).getAsJsonObject());
      }
      this.nodeWorld = new double[n][];
      for(int i = 0; i < n; i++) {
        this.world(i);
      }

      final JsonObject skin = arr(this.root, "skins").get(0).getAsJsonObject();
      final JsonArray js = arr(skin, "joints");
      final int jc = js.size();
      if(jc < MIN_JOINTS || jc > MAX_JOINTS) {
        throw this.fail("JOINT_COUNT", "The skin has " + jc + " joints. The supported range is " + MIN_JOINTS + " to " + MAX_JOINTS + " (the range the game's existing character rigs use); this importer does not widen it.");
      }
      m.jointCount = jc;
      m.jointNodes = new int[jc];
      m.jointNames = new String[jc];
      final int[] jointOfNode = new int[n];
      java.util.Arrays.fill(jointOfNode, -1);
      for(int j = 0; j < jc; j++) {
        final int node = js.get(j).getAsInt();
        if(node < 0 || node >= n) {
          throw this.fail("JOINT_NODE", "The skin lists joint " + j + " as node " + node + ", which does not exist.");
        }
        if(jointOfNode[node] != -1) {
          throw this.fail("JOINT_DUPLICATE", "The skin lists node " + node + " twice as a joint.");
        }
        jointOfNode[node] = j;
        m.jointNodes[j] = node;
        final JsonObject nd = this.nodes.get(node).getAsJsonObject();
        m.jointNames[j] = nd.has("name") && !nd.get("name").getAsString().isBlank() ? nd.get("name").getAsString() : "joint" + j;
        if(!(nd.has("name") && !nd.get("name").getAsString().isBlank())) {
          this.r.warn("JOINT_UNNAMED", "Joint " + j + " has no name, so it cannot be mapped by name.");
        }
      }
      final java.util.HashSet<String> seen = new java.util.HashSet<>();
      for(int j = 0; j < jc; j++) {
        if(!seen.add(m.jointNames[j])) {
          this.r.warn("JOINT_NAME_DUPLICATE", "Two joints are named \"" + m.jointNames[j] + "\"; the mapping cannot tell them apart by name.");
        }
      }
      m.parents = new int[jc];
      final List<Integer> roots = new ArrayList<>();
      for(int j = 0; j < jc; j++) {
        int a = this.nodeParent[m.jointNodes[j]];
        while(a >= 0 && jointOfNode[a] < 0) {
          a = this.nodeParent[a];
        }
        m.parents[j] = a < 0 ? -1 : jointOfNode[a];
        if(m.parents[j] < 0) {
          roots.add(j);
        }
      }
      m.roots = roots.stream().mapToInt(Integer::intValue).toArray();
      if(m.roots.length == 0) {
        throw this.fail("NO_ROOT", "The skeleton has no root joint.");
      }
      // inverse-bind matrices
      if(!skin.has("inverseBindMatrices")) {
        throw this.fail("NO_IBM", "The skin has no inverse-bind matrices; the joint positions cannot be recovered.");
      }
      final int ibmIndex = skin.get("inverseBindMatrices").getAsInt();
      final Acc ia = this.accessor(ibmIndex, "inverse-bind matrices");
      if(ia.comp != 5126 || ia.width != 16) {
        throw this.fail("IBM_TYPE", "The inverse-bind matrices are not float 4x4 matrices.");
      }
      if(ia.count != jc) {
        throw this.fail("IBM_COUNT", "The skin has " + jc + " joints but " + ia.count + " inverse-bind matrices.");
      }
      m.inverseBind = new double[jc][16];
      m.pivots = new double[jc][3];
      for(int j = 0; j < jc; j++) {
        final double[] ib = m.inverseBind[j];
        for(int c = 0; c < 16; c++) {
          ib[c] = this.bin.getFloat((int)(ia.start + j * ia.stride + c * 4L));
          if(!Double.isFinite(ib[c])) {
            this.r.issues.add(new Issue(Severity.ERROR, "IBM_NOT_FINITE", "Joint " + m.jointNames[j] + " has a non-finite inverse-bind matrix.", j));
            throw new Fail();
          }
        }
        if(Math.abs(ib[3]) > 1e-4 || Math.abs(ib[7]) > 1e-4 || Math.abs(ib[11]) > 1e-4 || Math.abs(ib[15] - 1) > 1e-4) {
          this.r.issues.add(new Issue(Severity.ERROR, "IBM_NOT_AFFINE", "Joint " + m.jointNames[j] + " has an inverse-bind matrix that is not an affine transform (a projection or shear row).", j));
          throw new Fail();
        }
        final double[] inv = inverseAffine(ib);
        if(inv == null) {
          this.r.issues.add(new Issue(Severity.ERROR, "IBM_SINGULAR", "Joint " + m.jointNames[j] + " has an inverse-bind matrix that cannot be inverted (zero scale).", j));
          throw new Fail();
        }
        final double det = det3(ib);
        if(det <= 0) {
          this.r.issues.add(new Issue(Severity.ERROR, "IBM_MIRRORED", "Joint " + m.jointNames[j] + " has a mirrored (negative-determinant) inverse-bind matrix.", j));
          throw new Fail();
        }
        final double scale = Math.cbrt(det);
        if(scale < 0.25 || scale > 4) {
          this.r.issues.add(new Issue(Severity.ERROR, "IBM_SCALE", "Joint " + m.jointNames[j] + " has an inverse-bind matrix with scale " + String.format(Locale.ROOT, "%.3f", scale) + "; scaled bind poses are not supported.", j));
          throw new Fail();
        }
        m.pivots[j][0] = inv[12];
        m.pivots[j][1] = inv[13];
        m.pivots[j][2] = inv[14];
      }
      m.jointWorld = new double[jc][];
      for(int j = 0; j < jc; j++) {
        m.jointWorld[j] = this.nodeWorld[m.jointNodes[j]];
      }
      // mesh node
      int meshNode = -1;
      for(int i = 0; i < n; i++) {
        final JsonObject nd = this.nodes.get(i).getAsJsonObject();
        if(nd.has("mesh")) {
          if(meshNode >= 0) {
            throw this.fail("MESH_NODES", "The mesh is used by more than one node; exactly one is supported.");
          }
          meshNode = i;
          if(!nd.has("skin") || nd.get("skin").getAsInt() != 0) {
            throw this.fail("MESH_NOT_SKINNED", "The node that carries the mesh does not use the skin.");
          }
        }
      }
      if(meshNode < 0) {
        throw this.fail("NO_MESH_NODE", "No node uses the mesh, so it is not part of the scene.");
      }
      m.meshNodeWorld = this.nodeWorld[meshNode];
      m.meshNodeName = this.nodes.get(meshNode).getAsJsonObject().has("name") ? this.nodes.get(meshNode).getAsJsonObject().get("name").getAsString() : "node" + meshNode;
      if(jointOfNode[meshNode] >= 0) {
        throw this.fail("MESH_IS_JOINT", "The mesh node is also a skin joint.");
      }

      // Transform policy: every NON-joint node that matters (the mesh node and the non-joint ancestors of the skeleton roots) must be rigid. Identity is the usual case; a rigid
      // rotation or translation is reported; anything with scale, shear or mirroring is rejected, never ignored.
      final java.util.LinkedHashSet<Integer> support = new java.util.LinkedHashSet<>();
      support.add(meshNode);
      for(final int rj : m.roots) {
        for(int a = this.nodeParent[m.jointNodes[rj]]; a >= 0; a = this.nodeParent[a]) {
          if(jointOfNode[a] < 0) {
            support.add(a);
          }
        }
      }
      for(int a = this.nodeParent[meshNode]; a >= 0; a = this.nodeParent[a]) {
        support.add(a);
      }
      for(final int node : support) {
        final String name = this.nodes.get(node).getAsJsonObject().has("name") ? this.nodes.get(node).getAsJsonObject().get("name").getAsString() : "node" + node;
        final String kind = rigidKind(this.nodeLocal[node]);
        if(!kind.isEmpty() && !kind.equals("identity") && !kind.equals("rotation/translation")) {
          throw this.fail("UNSUPPORTED_NODE_TRANSFORM", "Node \"" + name + "\" (mesh or skeleton parent) has a " + kind + " transform. Only identity or a rigid rotation/translation is understood; apply the transform in your 3D tool (freeze or apply transforms) and export again.");
        }
        if(kind.equals("rotation/translation")) {
          this.r.warn("NODE_TRANSFORM", "Node \"" + name + "\" has a rotation or translation. The importer uses the vertex and joint positions exactly as stored (the accepted pipeline does the same); it is not applied or removed.");
        }
      }
      // A skinned mesh ignores its own node transform in glTF; report it when it is not identity.
      final String meshKind = rigidKind(this.nodeWorld[meshNode]);
      if(!meshKind.equals("identity")) {
        this.r.warn("MESH_NODE_TRANSFORM", "The mesh node's world transform is not the identity; glTF ignores it for skinned meshes and so does the importer.");
      }
    }

    private double[] localMatrix(final int index, final JsonObject nd) {
      if(nd.has("matrix")) {
        final JsonArray a = nd.getAsJsonArray("matrix");
        if(a.size() != 16) {
          throw this.fail("NODE_MATRIX", "Node " + index + " has an invalid matrix.");
        }
        final double[] m = new double[16];
        for(int i = 0; i < 16; i++) {
          m[i] = a.get(i).getAsDouble();
          if(!Double.isFinite(m[i])) {
            throw this.fail("NODE_NOT_FINITE", "Node " + index + " has a non-finite transform.");
          }
        }
        return m;
      }
      final double[] t = vec(nd, "translation", 3, new double[] {0, 0, 0}, index, this);
      final double[] q = vec(nd, "rotation", 4, new double[] {0, 0, 0, 1}, index, this);
      final double[] s = vec(nd, "scale", 3, new double[] {1, 1, 1}, index, this);
      final double len = Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
      if(Math.abs(len - 1) > 1e-3) {
        throw this.fail("NODE_ROTATION", "Node " + index + " has a rotation that is not a unit quaternion.");
      }
      final double x = q[0] / len, y = q[1] / len, z = q[2] / len, w = q[3] / len;
      final double[] m = new double[16];
      m[0] = (1 - 2 * (y * y + z * z)) * s[0];
      m[1] = (2 * (x * y + z * w)) * s[0];
      m[2] = (2 * (x * z - y * w)) * s[0];
      m[4] = (2 * (x * y - z * w)) * s[1];
      m[5] = (1 - 2 * (x * x + z * z)) * s[1];
      m[6] = (2 * (y * z + x * w)) * s[1];
      m[8] = (2 * (x * z + y * w)) * s[2];
      m[9] = (2 * (y * z - x * w)) * s[2];
      m[10] = (1 - 2 * (x * x + y * y)) * s[2];
      m[12] = t[0];
      m[13] = t[1];
      m[14] = t[2];
      m[15] = 1;
      return m;
    }

    private double[] world(final int i) {
      if(this.nodeWorld[i] != null) {
        return this.nodeWorld[i];
      }
      // iterative over the parent chain (no recursion depth problem, cycles already excluded)
      final java.util.ArrayDeque<Integer> chain = new java.util.ArrayDeque<>();
      for(int k = i; k >= 0 && this.nodeWorld[k] == null; k = this.nodeParent[k]) {
        chain.push(k);
      }
      while(!chain.isEmpty()) {
        final int k = chain.pop();
        this.nodeWorld[k] = this.nodeParent[k] < 0 ? this.nodeLocal[k] : mul(this.nodeWorld[this.nodeParent[k]], this.nodeLocal[k]);
      }
      return this.nodeWorld[i];
    }

    // ---- geometry -----------------------------------------------------------------------------------------------------------------------------------------------------------

    private void geometry(final Model m, final JsonObject prim) {
      final JsonObject at = prim.getAsJsonObject("attributes");
      final Acc pos = this.accessor(at.get("POSITION").getAsInt(), "position data");
      final Acc nor = this.accessor(at.get("NORMAL").getAsInt(), "normal data");
      final Acc uv = this.accessor(at.get("TEXCOORD_0").getAsInt(), "UV data");
      final Acc jn = this.accessor(at.get("JOINTS_0").getAsInt(), "joint index data");
      final Acc wt = this.accessor(at.get("WEIGHTS_0").getAsInt(), "weight data");
      final Acc ix = this.accessor(prim.get("indices").getAsInt(), "index data");
      this.requireFloat(at.get("POSITION").getAsInt(), pos, 3, "positions");
      this.requireFloat(at.get("NORMAL").getAsInt(), nor, 3, "normals");
      this.requireFloat(at.get("TEXCOORD_0").getAsInt(), uv, 2, "UV coordinates");
      this.requireFloat(at.get("WEIGHTS_0").getAsInt(), wt, 4, "weights");
      if(jn.width != 4 || (jn.comp != 5121 && jn.comp != 5123)) {
        throw this.fail("JOINTS_TYPE", "The joint indices must be four unsigned bytes or shorts per vertex.");
      }
      if(this.normalized(at.get("JOINTS_0").getAsInt())) {
        throw this.fail("JOINTS_NORMALIZED", "The joint indices are marked normalized, which is not valid.");
      }
      if(ix.width != 1 || (ix.comp != 5121 && ix.comp != 5123 && ix.comp != 5125)) {
        throw this.fail("INDEX_TYPE", "The indices must be unsigned bytes, shorts or integers.");
      }
      final int n = pos.count;
      if(n < 3 || n > MAX_VERTICES) {
        throw this.fail("VERTEX_COUNT", "The mesh has " + n + " vertices; between 3 and " + MAX_VERTICES + " are supported.");
      }
      if(nor.count != n || uv.count != n || jn.count != n || wt.count != n) {
        throw this.fail("ATTRIBUTE_COUNT", "The vertex attributes (positions, normals, UVs, joints, weights) do not all have the same count.");
      }
      if(ix.count < 3 || ix.count > MAX_INDICES || ix.count % 3 != 0) {
        throw this.fail("INDEX_COUNT", "The mesh has " + ix.count + " indices; a triangle list needs a multiple of 3, at most " + MAX_INDICES + ".");
      }
      // sizes are bounded: now allocate
      m.vertexCount = n;
      m.triangleCount = ix.count / 3;
      m.positions = new float[n * 3];
      m.normals = new float[n * 3];
      m.uvs = new float[n * 2];
      m.joints = new int[n * 4];
      m.weights = new float[n * 4];
      m.indices = new int[ix.count];
      m.boundsMin = new float[] {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
      m.boundsMax = new float[] {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
      int nonUnit = 0;
      int uvOutside = 0;
      for(int v = 0; v < n; v++) {
        for(int c = 0; c < 3; c++) {
          final float p = this.bin.getFloat((int)(pos.start + v * pos.stride + c * 4L));
          final float q = this.bin.getFloat((int)(nor.start + v * nor.stride + c * 4L));
          if(!Float.isFinite(p)) {
            throw this.fail("POSITION_NOT_FINITE", "Vertex " + v + " has a non-finite position (NaN or infinity). Geometry is not repaired.");
          }
          if(!Float.isFinite(q)) {
            throw this.fail("NORMAL_NOT_FINITE", "Vertex " + v + " has a non-finite normal.");
          }
          m.positions[v * 3 + c] = p;
          m.normals[v * 3 + c] = q;
          m.boundsMin[c] = Math.min(m.boundsMin[c], p);
          m.boundsMax[c] = Math.max(m.boundsMax[c], p);
        }
        final double nl = Math.sqrt((double)m.normals[v * 3] * m.normals[v * 3] + (double)m.normals[v * 3 + 1] * m.normals[v * 3 + 1] + (double)m.normals[v * 3 + 2] * m.normals[v * 3 + 2]);
        if(nl < 1e-6) {
          throw this.fail("NORMAL_ZERO", "Vertex " + v + " has a zero-length normal.");
        }
        if(Math.abs(nl - 1) > 0.01) {
          nonUnit++;
        }
        for(int c = 0; c < 2; c++) {
          final float t = this.bin.getFloat((int)(uv.start + v * uv.stride + c * 4L));
          if(!Float.isFinite(t)) {
            throw this.fail("UV_NOT_FINITE", "Vertex " + v + " has a non-finite UV coordinate.");
          }
          m.uvs[v * 2 + c] = t;
          if(t < 0f || t > 1f) {
            uvOutside++;
          }
        }
      }
      if(nonUnit > 0) {
        this.r.warn("NORMALS_NOT_UNIT", nonUnit + " vertices have normals that are not unit length (more than 1 % off); they are stored as they are.");
      }
      if(uvOutside > 0) {
        this.r.info("UV_OUTSIDE", uvOutside + " UV values lie outside 0 to 1 (tiling); they are stored as they are.");
      }
      // indices
      long badIndex = -1;
      int degenerate = 0;
      for(int i = 0; i < ix.count; i++) {
        final long off = ix.start + i * ix.stride;
        final long v = switch(ix.comp) {
          case 5121 -> this.bin.get((int)off) & 0xFFL;
          case 5123 -> this.bin.getShort((int)off) & 0xFFFFL;
          default -> this.bin.getInt((int)off) & 0xFFFFFFFFL;
        };
        if(v >= n) {
          badIndex = i;
          break;
        }
        m.indices[i] = (int)v;
      }
      if(badIndex >= 0) {
        throw this.fail("INDEX_RANGE", "Index " + badIndex + " points past the last vertex (" + n + " vertices). The mesh is damaged; it is not repaired.");
      }
      for(int t = 0; t < m.triangleCount; t++) {
        final int a = m.indices[t * 3], b = m.indices[t * 3 + 1], c = m.indices[t * 3 + 2];
        if(a == b || b == c || a == c) {
          degenerate++;
        }
      }
      if(degenerate > 0) {
        this.r.info("DEGENERATE_TRIANGLES", degenerate + " triangles repeat a vertex; they are kept as they are.");
      }
      // skin influences
      m.weightedVertices = new int[m.jointCount];
      int sumWarn = 0;
      double maxErr = 0;
      for(int v = 0; v < n; v++) {
        double sum = 0;
        for(int k = 0; k < 4; k++) {
          final long jo = jn.start + v * jn.stride + (long)k * jn.compSize;
          final int j = jn.comp == 5121 ? this.bin.get((int)jo) & 0xFF : this.bin.getShort((int)jo) & 0xFFFF;
          final float w = this.bin.getFloat((int)(wt.start + v * wt.stride + k * 4L));
          if(j >= m.jointCount) {
            throw this.fail("JOINT_INDEX_RANGE", "Vertex " + v + " refers to joint " + j + " but the skin has " + m.jointCount + " joints.");
          }
          if(!Float.isFinite(w) || w < 0f) {
            throw this.fail("WEIGHT_INVALID", "Vertex " + v + " has an invalid (negative or non-finite) skin weight.");
          }
          m.joints[v * 4 + k] = j;
          m.weights[v * 4 + k] = w;
          sum += w;
          if(w > 0f) {
            m.weightedVertices[j]++;
          }
        }
        final double err = Math.abs(sum - 1);
        if(sum == 0) {
          throw this.fail("VERTEX_UNWEIGHTED", "Vertex " + v + " has no skin weight at all, so it would not move with the skeleton.");
        }
        if(err > WEIGHT_SUM_ERROR) {
          throw this.fail("WEIGHT_SUM", "Vertex " + v + " has skin weights that sum to " + String.format(Locale.ROOT, "%.4f", sum) + " instead of 1. Weights are not normalised silently; fix the skin in your 3D tool.");
        }
        if(err > WEIGHT_SUM_WARN) {
          sumWarn++;
        }
        maxErr = Math.max(maxErr, err);
      }
      m.maxWeightSumError = maxErr;
      if(sumWarn > 0) {
        this.r.warn("WEIGHT_SUM_SMALL", sumWarn + " vertices have weight sums that differ from 1 by more than 1e-6 (largest " + String.format(Locale.ROOT, "%.2e", maxErr) + "); they are stored as they are and not normalised.");
      }
    }

    private boolean normalized(final int accessorIndex) {
      final JsonObject a = this.accessors.get(accessorIndex).getAsJsonObject();
      return a.has("normalized") && a.get("normalized").getAsBoolean();
    }

    private void requireFloat(final int index, final Acc a, final int width, final String what) {
      if(a.comp != 5126 || a.width != width) {
        throw this.fail("ATTRIBUTE_FORMAT", "The " + what + " are not stored as floats with " + width + " components (other encodings are not supported).");
      }
      if(this.normalized(index)) {
        throw this.fail("ATTRIBUTE_NORMALIZED", "The " + what + " use a normalized integer encoding, which is not supported.");
      }
    }

    // ---- bind pose ----------------------------------------------------------------------------------------------------------------------------------------------------------

    /** @param worst the largest error in tolerances (above 1 fails), at {@code worstJoint} */
    private record BindError(double worst, int worstJoint, double deviation) { }

    private static BindError bindError(final Model m, final double[] meshInv, final double tol) {
      double worst = 0, deviation = 0;
      int worstJoint = -1;
      for(int j = 0; j < m.jointCount; j++) {
        final double[] expected = meshInv == null ? m.jointWorld[j] : mul(meshInv, m.jointWorld[j]);
        final double[] actual = inverseAffine(m.inverseBind[j]);
        double dev = 0;
        for(int c = 12; c < 15; c++) {
          dev = Math.max(dev, Math.abs(expected[c] - actual[c]));
        }
        double rot = 0;
        for(int c = 0; c < 12; c++) {
          if(c % 4 != 3) {
            rot = Math.max(rot, Math.abs(expected[c] - actual[c]));
          }
        }
        final double score = Math.max(dev / tol, rot / 1e-2);
        if(score > worst) {
          worst = score;
          worstJoint = j;
        }
        deviation = Math.max(deviation, dev);
      }
      return new BindError(worst, worstJoint, deviation);
    }

    private void bindPose(final Model m) {
      // At the bind pose the skin must not move the mesh, so the node hierarchy and the inverse-bind matrices describe the same skeleton. Two forms of that are accepted, each for
      // the whole skin: inverse(IBM_j) == jointWorld_j (glTF ignores a skinned mesh's own node transform, e.g. Blender keeping wrapper nodes above the mesh), and
      // inverse(IBM_j) == inverse(meshWorld) * jointWorld_j (accepted since Phase 12B). Positions are taken from the inverse-bind matrices either way. Tolerance relative to the model size.
      final double dx = m.boundsMax[0] - m.boundsMin[0], dy = m.boundsMax[1] - m.boundsMin[1], dz = m.boundsMax[2] - m.boundsMin[2];
      final double diag = Math.sqrt(dx * dx + dy * dy + dz * dz);
      final double tol = Math.max(1e-6, diag * 1e-3);
      final double[] meshInv = inverseAffine(m.meshNodeWorld);
      if(meshInv == null) {
        throw this.fail("MESH_NODE_SINGULAR", "The mesh node's transform cannot be inverted.");
      }
      BindError error = bindError(m, meshInv, tol);
      if(error.worst() > 1) {
        final BindError ignoringMeshNode = bindError(m, null, tol);
        if(ignoringMeshNode.worst() < error.worst()) {
          error = ignoringMeshNode;
        }
      }
      m.maxBindPoseDeviation = Math.max(m.maxBindPoseDeviation, error.deviation());
      final int worstJoint = error.worstJoint();
      if(error.worst() > 1) {
        this.r.issues.add(new Issue(Severity.ERROR, "BIND_POSE_MISMATCH", "The inverse-bind matrices do not match the skeleton's node transforms (worst at joint " + m.jointNames[worstJoint] + "). The skin and the hierarchy describe different poses or an unsupported node transform; export again from the 3D tool with the skeleton in its rest pose and transforms applied.", worstJoint));
        throw new Fail();
      }
    }

    // ---- texture ------------------------------------------------------------------------------------------------------------------------------------------------------------

    private void texture(final Model m) {
      final JsonObject mat = arr(this.root, "materials").get(0).getAsJsonObject();
      final JsonObject pbr = mat.has("pbrMetallicRoughness") ? mat.getAsJsonObject("pbrMetallicRoughness") : new JsonObject();
      if(!pbr.has("baseColorTexture")) {
        throw this.fail("NO_TEXTURE", "The material has no base-colour texture. A textured character is required (colour-only materials are not supported).");
      }
      final int texIndex = pbr.getAsJsonObject("baseColorTexture").get("index").getAsInt();
      final JsonArray textures = arr(this.root, "textures");
      if(texIndex < 0 || texIndex >= textures.size()) {
        throw this.fail("TEXTURE_REF", "The base-colour texture refers to a texture that does not exist.");
      }
      final JsonObject tex = textures.get(texIndex).getAsJsonObject();
      if(!tex.has("source")) {
        throw this.fail("TEXTURE_SOURCE", "The base-colour texture has no image (compressed texture extensions are not supported).");
      }
      final JsonArray images = arr(this.root, "images");
      final int imgIndex = tex.get("source").getAsInt();
      if(imgIndex < 0 || imgIndex >= images.size()) {
        throw this.fail("IMAGE_REF", "The base-colour texture refers to an image that does not exist.");
      }
      final JsonObject img = images.get(imgIndex).getAsJsonObject();
      if(img.has("uri") || !img.has("bufferView")) {
        throw this.fail("IMAGE_EXTERNAL", "The base-colour image is not embedded in the .glb (external files and data addresses are not supported). Export with the texture embedded.");
      }
      final String mime = img.has("mimeType") ? img.get("mimeType").getAsString() : "";
      if(!mime.equals("image/png") && !mime.equals("image/jpeg")) {
        throw this.fail("IMAGE_FORMAT", "The base-colour image is " + (mime.isEmpty() ? "of an unknown type" : mime) + "; only embedded PNG and JPEG are supported.");
      }
      final int bv = img.get("bufferView").getAsInt();
      if(bv < 0 || bv >= this.views.size()) {
        throw this.fail("IMAGE_VIEW", "The base-colour image refers to a missing buffer view.");
      }
      final JsonObject v = this.views.get(bv).getAsJsonObject();
      final long off = lng(v, "byteOffset", 0);
      final long len = lng(v, "byteLength", 0);
      if(len < 24 || len > MAX_TEXTURE_BYTES) {
        throw this.fail("IMAGE_SIZE", "The base-colour image is " + len + " bytes; between 24 bytes and " + (MAX_TEXTURE_BYTES >> 20) + " MB is supported.");
      }
      final int s = (int)(this.binStart + off);
      final int[] dims = mime.equals("image/png") ? pngSize(this.data, s, (int)len) : jpegSize(this.data, s, (int)len);
      if(dims == null) {
        throw this.fail("IMAGE_DAMAGED", "The base-colour image is not a valid " + (mime.equals("image/png") ? "PNG" : "JPEG") + " (its header does not match its type).");
      }
      if(dims[0] <= 0 || dims[1] <= 0 || dims[0] > MAX_TEXTURE_SIDE || dims[1] > MAX_TEXTURE_SIDE || (long)dims[0] * dims[1] > MAX_TEXTURE_PIXELS) {
        throw this.fail("IMAGE_DIMENSIONS", "The base-colour image is " + dims[0] + " x " + dims[1] + " pixels; at most " + MAX_TEXTURE_SIDE + " per side and " + (MAX_TEXTURE_PIXELS / 1_000_000) + " million pixels are supported.");
      }
      try {
        verifyImage(this.data, s, (int)len, mime, dims);
      } catch(final IOException | RuntimeException damaged) {
        throw this.fail("IMAGE_DAMAGED", "The embedded base-colour image could not be decoded. Re-embed a valid PNG or JPEG and export the .glb again.");
      }
      m.textureMime = mime;
      m.textureWidth = dims[0];
      m.textureHeight = dims[1];
      m.textureBytes = java.util.Arrays.copyOfRange(this.data, s, s + (int)len);
      final List<String> extra = new ArrayList<>();
      for(final String k : new String[] {"normalTexture", "occlusionTexture", "emissiveTexture"}) {
        if(mat.has(k)) {
          extra.add(k);
        }
      }
      if(pbr.has("metallicRoughnessTexture")) {
        extra.add("metallicRoughnessTexture");
      }
      if(!extra.isEmpty()) {
        this.r.warn("MATERIAL_TEXTURES_IGNORED", "The material also uses " + String.join(", ", extra) + "; only the base-colour texture is carried.");
      }
      if(mat.has("alphaMode") && !"OPAQUE".equals(mat.get("alphaMode").getAsString())) {
        this.r.warn("ALPHA_MODE", "The material uses alpha mode " + mat.get("alphaMode").getAsString() + ", which is not carried.");
      }
      m.imageCount = images.size();
      if(images.size() > 1) {
        this.r.info("IMAGES_UNUSED", (images.size() - 1) + " other embedded images are not used by the material and are not carried.");
      }
    }

    private void misc(final Model m) {
      m.animationCount = arr(this.root, "animations").size();
      if(m.animationCount > 0) {
        this.r.info("ANIMATIONS_PRESENT", "The file carries " + m.animationCount + " animation clips. They are not read in this phase; the original game's animations are the intended motion source.");
      }
      if(this.root.has("extensionsUsed")) {
        for(final JsonElement e : this.root.getAsJsonArray("extensionsUsed")) {
          m.extensionsUsed.add(e.getAsString());
          this.r.warn("EXTENSION_USED", "The file lists the optional extension " + e.getAsString() + "; it is ignored.");
        }
      }
      int unused = 0;
      for(int j = 0; j < m.jointCount; j++) {
        if(m.weightedVertices[j] == 0) {
          unused++;
        }
      }
      this.r.info("JOINTS_UNWEIGHTED", unused + " of " + m.jointCount + " joints carry no skin weight (end joints and helpers).");
      if(arr(this.root, "scenes").size() > 1) {
        this.r.warn("SCENES", "The file has several scenes; the node tree is read regardless of scene.");
      }
    }
  }

  // ---- helpers ------------------------------------------------------------------------------------------------------------------------------------------------------------

  private static JsonArray arr(final JsonObject o, final String key) {
    return o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key) : new JsonArray();
  }

  private static long lng(final JsonObject o, final String key, final long fallback) {
    return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsLong() : fallback;
  }

  private static double[] vec(final JsonObject nd, final String key, final int n, final double[] fallback, final int node, final Reader r) {
    if(!nd.has(key)) {
      return fallback;
    }
    final JsonArray a = nd.getAsJsonArray(key);
    if(a.size() != n) {
      throw r.fail("NODE_TRANSFORM", "Node " + node + " has an invalid " + key + ".");
    }
    final double[] v = new double[n];
    for(int i = 0; i < n; i++) {
      v[i] = a.get(i).getAsDouble();
      if(!Double.isFinite(v[i])) {
        throw r.fail("NODE_NOT_FINITE", "Node " + node + " has a non-finite " + key + ".");
      }
    }
    return v;
  }

  /** Column-major 4x4 product a * b. */
  static double[] mul(final double[] a, final double[] b) {
    final double[] o = new double[16];
    for(int c = 0; c < 4; c++) {
      for(int r = 0; r < 4; r++) {
        double s = 0;
        for(int k = 0; k < 4; k++) {
          s += a[k * 4 + r] * b[c * 4 + k];
        }
        o[c * 4 + r] = s;
      }
    }
    return o;
  }

  private static double det3(final double[] m) {
    return m[0] * (m[5] * m[10] - m[9] * m[6]) - m[4] * (m[1] * m[10] - m[9] * m[2]) + m[8] * (m[1] * m[6] - m[5] * m[2]);
  }

  /** Inverse of a column-major affine matrix, or null when singular. */
  static double[] inverseAffine(final double[] m) {
    final double det = det3(m);
    if(!(Math.abs(det) > 1e-12) || !Double.isFinite(det)) {
      return null;
    }
    final double a = m[0], b = m[4], c = m[8], d = m[1], e = m[5], f = m[9], g = m[2], h = m[6], i = m[10];
    final double id = 1.0 / det;
    final double[] o = new double[16];
    o[0] = (e * i - f * h) * id;
    o[4] = (c * h - b * i) * id;
    o[8] = (b * f - c * e) * id;
    o[1] = (f * g - d * i) * id;
    o[5] = (a * i - c * g) * id;
    o[9] = (c * d - a * f) * id;
    o[2] = (d * h - e * g) * id;
    o[6] = (b * g - a * h) * id;
    o[10] = (a * e - b * d) * id;
    final double tx = m[12], ty = m[13], tz = m[14];
    o[12] = -(o[0] * tx + o[4] * ty + o[8] * tz);
    o[13] = -(o[1] * tx + o[5] * ty + o[9] * tz);
    o[14] = -(o[2] * tx + o[6] * ty + o[10] * tz);
    o[15] = 1;
    return o;
  }

  /** "identity", "rotation/translation", or a description of the unsupported part ("scaled", "sheared", "mirrored", "projective"). */
  static String rigidKind(final double[] m) {
    if(Math.abs(m[3]) > 1e-9 || Math.abs(m[7]) > 1e-9 || Math.abs(m[11]) > 1e-9 || Math.abs(m[15] - 1) > 1e-9) {
      return "projective";
    }
    final double[] c0 = {m[0], m[1], m[2]}, c1 = {m[4], m[5], m[6]}, c2 = {m[8], m[9], m[10]};
    final double l0 = len(c0), l1 = len(c1), l2 = len(c2);
    if(Math.abs(l0 - 1) > RIGID_TOL || Math.abs(l1 - 1) > RIGID_TOL || Math.abs(l2 - 1) > RIGID_TOL) {
      return "scaled";
    }
    if(Math.abs(dot(c0, c1)) > RIGID_TOL || Math.abs(dot(c0, c2)) > RIGID_TOL || Math.abs(dot(c1, c2)) > RIGID_TOL) {
      return "sheared";
    }
    if(det3(m) < 0) {
      return "mirrored";
    }
    final boolean rot = Math.abs(m[0] - 1) > RIGID_TOL || Math.abs(m[5] - 1) > RIGID_TOL || Math.abs(m[10] - 1) > RIGID_TOL || Math.abs(m[1]) > RIGID_TOL || Math.abs(m[2]) > RIGID_TOL || Math.abs(m[4]) > RIGID_TOL
      || Math.abs(m[6]) > RIGID_TOL || Math.abs(m[8]) > RIGID_TOL || Math.abs(m[9]) > RIGID_TOL;
    final boolean tr = Math.abs(m[12]) > 1e-6 || Math.abs(m[13]) > 1e-6 || Math.abs(m[14]) > 1e-6;
    return rot || tr ? "rotation/translation" : "identity";
  }

  private static double len(final double[] v) {
    return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
  }

  private static double dot(final double[] a, final double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  /** Width and height from the PNG header, or null. No decoding. */
  private static void verifyImage(final byte[] data, final int start, final int length, final String mime, final int[] dimensions) throws IOException {
    final var readers = ImageIO.getImageReadersByMIMEType(mime);
    if(!readers.hasNext()) {
      throw new IOException("No decoder for the embedded image");
    }
    final var reader = readers.next();
    try(var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(data, start, length))) {
      reader.setInput(input, true, true);
      if(reader.getWidth(0) != dimensions[0] || reader.getHeight(0) != dimensions[1]) {
        throw new IOException("Inconsistent embedded image dimensions");
      }
      final var param = reader.getDefaultReadParam();
      final int step = (Math.max(dimensions[0], dimensions[1]) + 511) / 512;
      param.setSourceSubsampling(step, step, 0, 0);
      reader.read(0, param).flush();
    } finally {
      reader.dispose();
    }
  }

  static int[] pngSize(final byte[] d, final int s, final int len) {
    final byte[] sig = {(byte)0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    if(len < 33) {
      return null;
    }
    for(int i = 0; i < 8; i++) {
      if(d[s + i] != sig[i]) {
        return null;
      }
    }
    if(d[s + 12] != 'I' || d[s + 13] != 'H' || d[s + 14] != 'D' || d[s + 15] != 'R') {
      return null;
    }
    final ByteBuffer b = ByteBuffer.wrap(d, s, len).order(ByteOrder.BIG_ENDIAN);
    return new int[] {b.getInt(s + 16), b.getInt(s + 20)};   // absolute indices count from the start of the array, not from the image
  }

  /** Width and height from the first JPEG start-of-frame marker, or null. No decoding. */
  static int[] jpegSize(final byte[] d, final int s, final int len) {
    if(len < 4 || (d[s] & 0xFF) != 0xFF || (d[s + 1] & 0xFF) != 0xD8) {
      return null;
    }
    int i = 2;
    while(i + 4 <= len) {
      if((d[s + i] & 0xFF) != 0xFF) {
        return null;
      }
      while(i < len && (d[s + i] & 0xFF) == 0xFF) {
        i++;
      }
      if(i >= len) {
        return null;
      }
      final int marker = d[s + i] & 0xFF;
      i++;
      if(marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
        continue;
      }
      if(i + 2 > len) {
        return null;
      }
      final int segLen = ((d[s + i] & 0xFF) << 8) | (d[s + i + 1] & 0xFF);
      if(segLen < 2 || i + segLen > len) {
        return null;
      }
      if(marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
        if(segLen < 8) {
          return null;
        }
        final int h = ((d[s + i + 3] & 0xFF) << 8) | (d[s + i + 4] & 0xFF);
        final int w = ((d[s + i + 5] & 0xFF) << 8) | (d[s + i + 6] & 0xFF);
        return new int[] {w, h};
      }
      i += segLen;
    }
    return null;
  }

  static String sha256(final byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch(final java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
