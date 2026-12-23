package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.assimp.AIFace;
import org.lwjgl.assimp.AIMaterial;
import org.lwjgl.assimp.AIMesh;
import org.lwjgl.assimp.AINode;
import org.lwjgl.assimp.AIScene;
import org.lwjgl.assimp.AIString;
import org.lwjgl.assimp.AITexture;
import org.lwjgl.assimp.AIVector3D;
import org.lwjgl.assimp.Assimp;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Phase 12A: custom rigid-weapon importer (Studio only).
 * <p>
 * Reads a textured GLB with the engine's bundled Assimp (the same importer {@code TrellisMeshData.importGlb} uses), validates it, and writes an <b>isolated</b> working asset in the existing prop-folder
 * format that {@link StudioWeapon} already loads ({@code mesh.trls}, {@code basecolor.png}, {@code attach.json}, {@code manifest.json}). Nothing here touches production derivatives, the correction schema,
 * the engine runtime or the protected installation, and the source GLB is only ever read (a byte copy is kept in the import folder for provenance and re-editing).
 * <p>
 * Frames and conventions: the GLB is read in glTF space (metres, +Y up) which equals the Studio source frame. The baked vertex is {@code v' = R * s * (v - g) + t}
 * where {@code g} is the grip point on the shaft, {@code s} the uniform scale, {@code R} the orientation (same Euler convention as the weapon pose, {@link StudioRig#eulerMatrix}) and {@code t} the position
 * offset. The mesh is then written in the production native frame, {@code diag(1,-1,-1) * v' * 1000} (1000 native units per metre, declared in attach.json as {@code mesh_units_per_metre}),
 * so {@link StudioWeapon} reads it back to exactly {@code v'}.
 */
public final class StudioWeaponImporter {
  public static final String IMPORTER_VERSION = "12A-1";
  public static final String FORMAT = "hd-pose-studio-imported-weapon";
  public static final float UNITS_PER_METRE = 1000f;
  public static final int MAX_VERTICES = 1_000_000;
  public static final long MAX_FILE_BYTES = 256L * 1024 * 1024;
  public static final int MAX_TEXTURE_BYTES = 32 * 1024 * 1024;
  public static final int MAX_TEXTURE_SIDE = 4096;
  public static final long MAX_TEXTURE_PIXELS = 16_777_216L;
  static volatile Runnable beforePublishCommitHook;
  public static final String STATUS_TEXT = "Studio-only preview. Not integrated into the game: no game file was written or changed.";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private StudioWeaponImporter() { }

  public enum Axis {
    POS_X("+X", 1, 0, 0), NEG_X("-X", -1, 0, 0), POS_Y("+Y", 0, 1, 0), NEG_Y("-Y", 0, -1, 0), POS_Z("+Z", 0, 0, 1), NEG_Z("-Z", 0, 0, -1);

    public final String label;
    public final Vector3f dir;

    Axis(final String label, final float x, final float y, final float z) {
      this.label = label;
      this.dir = new Vector3f(x, y, z);
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  /** What a user can set. All lengths in metres, angles in degrees. */
  public record Placement(float scale, float[] eulerDeg, float[] offsetM, float gripFraction, Axis shaftAxis, String hand, String character, float[] handPoint, float[] handPoint2) {
    public Placement {
      eulerDeg = eulerDeg == null ? new float[3] : eulerDeg.clone();
      offsetM = offsetM == null ? new float[3] : offsetM.clone();
      handPoint = handPoint == null ? new float[3] : handPoint.clone();
      handPoint2 = handPoint2 == null ? new float[3] : handPoint2.clone();
    }

    public String otherHand() {
      return "LeftHand".equals(this.hand) ? "RightHand" : "LeftHand";
    }

    public Placement withScale(final float s) {
      return new Placement(s, this.eulerDeg, this.offsetM, this.gripFraction, this.shaftAxis, this.hand, this.character, this.handPoint, this.handPoint2);
    }

    public Placement withEuler(final float[] e) {
      return new Placement(this.scale, e, this.offsetM, this.gripFraction, this.shaftAxis, this.hand, this.character, this.handPoint, this.handPoint2);
    }

    public Placement withOffset(final float[] o) {
      return new Placement(this.scale, this.eulerDeg, o, this.gripFraction, this.shaftAxis, this.hand, this.character, this.handPoint, this.handPoint2);
    }

    public Placement withGrip(final float f) {
      return new Placement(this.scale, this.eulerDeg, this.offsetM, f, this.shaftAxis, this.hand, this.character, this.handPoint, this.handPoint2);
    }

    public Placement withAxis(final Axis a) {
      return new Placement(this.scale, this.eulerDeg, this.offsetM, this.gripFraction, a, this.hand, this.character, this.handPoint, this.handPoint2);
    }

    public Placement withHand(final String h, final float[] p1, final float[] p2) {
      return new Placement(this.scale, this.eulerDeg, this.offsetM, this.gripFraction, this.shaftAxis, h, this.character, p1, p2);
    }

    public Placement withCharacter(final String c) {
      return new Placement(this.scale, this.eulerDeg, this.offsetM, this.gripFraction, this.shaftAxis, this.hand, c, this.handPoint, this.handPoint2);
    }

    JsonObject toJson() {
      final JsonObject o = new JsonObject();
      o.addProperty("scale", this.scale);
      o.add("euler_deg", floats(this.eulerDeg));
      o.add("offset_m", floats(this.offsetM));
      o.addProperty("grip_fraction_from_butt", this.gripFraction);
      o.addProperty("shaft_axis_source", this.shaftAxis.name());
      o.addProperty("hand", this.hand);
      o.addProperty("preview_character", this.character);
      o.add("hand_point", floats(this.handPoint));
      o.add("hand_point_2", floats(this.handPoint2));
      return o;
    }

    static Placement fromJson(final JsonObject o) {
      return new Placement(
        o.get("scale").getAsFloat(),
        readFloats(o.getAsJsonArray("euler_deg")),
        readFloats(o.getAsJsonArray("offset_m")),
        o.get("grip_fraction_from_butt").getAsFloat(),
        Axis.valueOf(o.get("shaft_axis_source").getAsString()),
        o.get("hand").getAsString(),
        o.has("preview_character") ? o.get("preview_character").getAsString() : "",
        readFloats(o.getAsJsonArray("hand_point")),
        readFloats(o.getAsJsonArray("hand_point_2"))
      );
    }
  }

  /** Mesh statistics of the source after the scene-graph transforms are applied (source units = glTF metres). */
  public record Stats(int meshes, int vertices, int triangles, int materials, float[] min, float[] max, boolean hasNormals, String textureType, int textureWidth, int textureHeight, long textureBytes, boolean textureReencoded) {
    public float[] extent() {
      return new float[] {this.max[0] - this.min[0], this.max[1] - this.min[1], this.max[2] - this.min[2]};
    }

    public float longestExtent() {
      final float[] e = this.extent();
      return Math.max(e[0], Math.max(e[1], e[2]));
    }

    public String summary() {
      final float[] e = this.extent();
      return String.format(Locale.ROOT, "%d mesh(es), %,d vertices, %,d triangles, size %.3f x %.3f x %.3f m, texture %s %dx%d%s", this.meshes, this.vertices, this.triangles, e[0], e[1], e[2],
        this.textureType, this.textureWidth, this.textureHeight, this.textureReencoded ? " (re-encoded to PNG, pixels unchanged)" : "");
    }
  }

  /** The source mesh as read (after node transforms), plus the exact texture bytes that will be saved. */
  public static final class SourceMesh {
    public final float[] positions;   // metres, 3 per vertex
    public final float[] normals;     // unit, 3 per vertex
    public final float[] uvs;         // glTF convention (v down), 2 per vertex
    public final int[] indices;
    public final byte[] png;
    public final Stats stats;

    SourceMesh(final float[] positions, final float[] normals, final float[] uvs, final int[] indices, final byte[] png, final Stats stats) {
      this.positions = positions;
      this.normals = normals;
      this.uvs = uvs;
      this.indices = indices;
      this.png = png;
      this.stats = stats;
    }
  }

  /** Result of {@link #load}: the diagnostics always, the mesh only when there is no error. */
  public static final class Loaded {
    public final Path file;
    public final String sha256;
    public final long bytes;
    public final List<String> errors = new ArrayList<>();
    public final List<String> warnings = new ArrayList<>();
    public SourceMesh mesh;

    Loaded(final Path file, final String sha256, final long bytes) {
      this.file = file;
      this.sha256 = sha256;
      this.bytes = bytes;
    }

    public boolean ok() {
      return this.errors.isEmpty() && this.mesh != null;
    }

    public String diagnostics() {
      final StringBuilder b = new StringBuilder();
      b.append("File: ").append(this.file.getFileName()).append(", ").append(String.format(Locale.ROOT, "%,d", this.bytes)).append(" bytes\n");
      if(this.mesh != null) {
        b.append(this.mesh.stats.summary()).append('\n');
      }
      for(final String e : this.errors) {
        b.append("ERROR: ").append(e).append('\n');
      }
      for(final String w : this.warnings) {
        b.append("Warning: ").append(w).append('\n');
      }
      if(this.ok()) {
        b.append("Valid rigid textured weapon.\n");
      }
      return b.toString();
    }
  }

  // ------------------------------------------------------------------ reading and validation

  /** Reads and validates a GLB. Never writes anything and never modifies the file. */
  public static Loaded load(final Path glb) {
    Path file;
    try {
      file = glb.toAbsolutePath().normalize();
    } catch(final RuntimeException e) {
      final Loaded l = new Loaded(glb, "", 0);
      l.errors.add("Invalid path: " + e.getMessage());
      return l;
    }
    if(!Files.isRegularFile(file)) {
      final Loaded l = new Loaded(file, "", 0);
      l.errors.add(Files.exists(file) ? "Not a file: " + file : "File not found: " + file);
      return l;
    }
    final String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
    long size = 0;
    byte[] data;
    try {
      size = Files.size(file);
      if(size > MAX_FILE_BYTES) {
        final Loaded l = new Loaded(file, "", size);
        l.errors.add("File is larger than " + (MAX_FILE_BYTES >> 20) + " MB");
        return l;
      }
      data = Files.readAllBytes(file);
    } catch(final IOException e) {
      final Loaded l = new Loaded(file, "", size);
      l.errors.add("Cannot read the file: " + e.getMessage());
      return l;
    }
    final Loaded out = new Loaded(file, sha256(data), size);
    if(!name.endsWith(".glb")) {
      out.errors.add("Only binary glTF (.glb) files with the texture embedded are supported (this file is '" + name + "').");
      return out;
    }
    if(data.length < 12 || data[0] != 'g' || data[1] != 'l' || data[2] != 'T' || data[3] != 'F') {
      out.errors.add("Not a GLB file (missing the glTF header).");
      return out;
    }
    precheck(data, out);
    if(!out.errors.isEmpty()) {
      return out;   // never hand an inconsistent or unsupported file to the native importer
    }
    final AIScene scene;
    try {
      scene = Assimp.aiImportFile(file.toString(), 0);
    } catch(final RuntimeException | UnsatisfiedLinkError e) {
      out.errors.add("The importer could not start: " + e);
      return out;
    }
    if(scene == null) {
      out.errors.add("The file could not be read as a GLB: " + Assimp.aiGetErrorString());
      return out;
    }
    try {
      readScene(scene, file, out);
    } catch(final IOException | RuntimeException e) {
      out.mesh = null;
      out.errors.add("Import failed: " + e.getMessage());
    } finally {
      Assimp.aiReleaseImport(scene);
    }
    if(!out.errors.isEmpty()) {
      out.mesh = null;
    }
    return out;
  }

  /**
   * Structural check of the GLB container and its JSON before the native importer sees the file (the native importer can crash the whole process on inconsistent files): header and chunk lengths,
   * accessor and buffer-view bounds, and the unsupported kinds (skins, animations, morph targets, non-triangle primitives). Not a geometry reader; Assimp still does all the reading.
   */
  static void precheck(final byte[] data, final Loaded out) {
    final ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    if(data.length < 28) {
      out.errors.add("The file is too small to be a GLB.");
      return;
    }
    b.getInt();
    final int version = b.getInt();
    final long declared = b.getInt() & 0xFFFFFFFFL;
    if(version != 2) {
      out.errors.add("Unsupported glTF version " + version + " (only glTF 2.0 .glb).");
      return;
    }
    if(declared != data.length) {
      out.errors.add("The GLB is damaged or truncated (its header says " + declared + " bytes, the file has " + data.length + ").");
      return;
    }
    final long jsonLen = b.getInt() & 0xFFFFFFFFL;
    final int jsonType = b.getInt();
    if(jsonType != 0x4E4F534A || 20 + jsonLen > data.length) {
      out.errors.add("The GLB is damaged: the JSON chunk is missing or longer than the file.");
      return;
    }
    final JsonObject root;
    try {
      root = JsonParser.parseString(new String(data, 20, (int)jsonLen, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final RuntimeException e) {
      out.errors.add("The GLB is damaged: its JSON chunk cannot be read.");
      return;
    }
    long binLen = 0;
    final long binStart = 20 + jsonLen;
    if(binStart + 8 <= data.length) {
      final long len = ByteBuffer.wrap(data, (int)binStart, 4).order(ByteOrder.LITTLE_ENDIAN).getInt() & 0xFFFFFFFFL;
      if(binStart + 8 + len > data.length) {
        out.errors.add("The GLB is damaged: the binary chunk is longer than the file.");
        return;
      }
      binLen = len;
    }
    if(root.has("skins") && root.get("skins").isJsonArray() && !root.getAsJsonArray("skins").isEmpty()) {
      out.errors.add("The file contains a skin (skeleton). Skinned or deformable weapons (bows, cloth, chains) are not supported; Phase 12A imports rigid weapons only.");
    }
    if(root.has("animations") && root.get("animations").isJsonArray() && !root.getAsJsonArray("animations").isEmpty()) {
      out.errors.add("The file contains animations. Animated weapons are not supported; export the weapon without animation (static, rigid).");
    }
    if(root.has("extensionsRequired") && root.get("extensionsRequired").isJsonArray()) {
      for(final var ex : root.getAsJsonArray("extensionsRequired")) {
        final String name = ex.getAsString();
        if(name.contains("draco") || name.contains("meshopt") || name.contains("quantiz")) {
          out.errors.add("The file uses the compressed-geometry extension " + name + ", which the importer cannot read. Export an uncompressed .glb.");
          return;
        }
      }
    }
    final JsonArray views = root.has("bufferViews") ? root.getAsJsonArray("bufferViews") : new JsonArray();
    final JsonArray accessors = root.has("accessors") ? root.getAsJsonArray("accessors") : new JsonArray();
    final JsonArray buffers = root.has("buffers") ? root.getAsJsonArray("buffers") : new JsonArray();
    for(final var be : buffers) {
      if(be.getAsJsonObject().has("uri")) {
        out.errors.add("The file refers to an external buffer; export a self-contained .glb.");
        return;
      }
    }
    for(int i = 0; i < views.size(); i++) {
      final JsonObject v = views.get(i).getAsJsonObject();
      final long off = v.has("byteOffset") ? v.get("byteOffset").getAsLong() : 0;
      final long len = v.get("byteLength").getAsLong();
      if(off < 0 || len < 0 || off + len > binLen) {
        out.errors.add("The GLB is damaged: buffer view " + i + " lies outside the binary data.");
        return;
      }
    }
    for(int i = 0; i < accessors.size(); i++) {
      final JsonObject a = accessors.get(i).getAsJsonObject();
      if(!a.has("bufferView")) {
        continue;
      }
      final int vi = a.get("bufferView").getAsInt();
      if(vi < 0 || vi >= views.size()) {
        out.errors.add("The GLB is damaged: accessor " + i + " refers to a missing buffer view.");
        return;
      }
      final int comp = switch(a.get("componentType").getAsInt()) {
        case 5120, 5121 -> 1;
        case 5122, 5123 -> 2;
        case 5125, 5126 -> 4;
        default -> -1;
      };
      final int n = switch(a.get("type").getAsString()) {
        case "SCALAR" -> 1;
        case "VEC2" -> 2;
        case "VEC3" -> 3;
        case "VEC4", "MAT2" -> 4;
        case "MAT3" -> 9;
        case "MAT4" -> 16;
        default -> -1;
      };
      final long count = a.get("count").getAsLong();
      final JsonObject v = views.get(vi).getAsJsonObject();
      final long stride = v.has("byteStride") ? v.get("byteStride").getAsLong() : 0;
      final long accOff = a.has("byteOffset") ? a.get("byteOffset").getAsLong() : 0;
      if(comp < 0 || n < 0 || count < 0) {
        out.errors.add("The GLB is damaged: accessor " + i + " has an invalid type.");
        return;
      }
      final long need = accOff + (count == 0 ? 0 : (count - 1) * (stride > 0 ? stride : (long)comp * n) + (long)comp * n);
      if(need > v.get("byteLength").getAsLong()) {
        out.errors.add("The GLB is damaged: accessor " + i + " reads past its buffer view.");
        return;
      }
    }
    final JsonArray meshes = root.has("meshes") ? root.getAsJsonArray("meshes") : new JsonArray();
    for(int m = 0; m < meshes.size(); m++) {
      for(final var pe : meshes.get(m).getAsJsonObject().getAsJsonArray("primitives")) {
        final JsonObject p = pe.getAsJsonObject();
        final JsonObject at = p.has("attributes") ? p.getAsJsonObject("attributes") : new JsonObject();
        if(at.has("JOINTS_0") || at.has("WEIGHTS_0")) {
          out.errors.add("Mesh " + m + " is skinned (joint weights). Deformable weapons are not supported; only rigid weapons.");
        }
        if(p.has("targets")) {
          out.errors.add("Mesh " + m + " has morph targets. Deformable weapons are not supported.");
        }
        if(p.has("mode") && p.get("mode").getAsInt() != 4) {
          out.errors.add("Mesh " + m + " is not a triangle list (primitive mode " + p.get("mode").getAsInt() + "). Points, lines and strips are not supported.");
        }
        if(!at.has("POSITION")) {
          out.errors.add("Mesh " + m + " has no positions.");
        } else if(at.get("POSITION").getAsInt() >= accessors.size()) {
          out.errors.add("The GLB is damaged: mesh " + m + " refers to a missing position accessor.");
        }
        if(!at.has("TEXCOORD_0")) {
          out.errors.add("Mesh " + m + " has no UV coordinates, so it cannot show a texture.");
        }
      }
    }
  }

  private static void readScene(final AIScene scene, final Path file, final Loaded out) throws IOException {
    if(scene.mNumMeshes() == 0 || scene.mRootNode() == null) {
      out.errors.add("The file contains no mesh.");
      return;
    }
    if(scene.mNumAnimations() > 0) {
      out.errors.add("Animated weapons are not supported (" + scene.mNumAnimations() + " animation(s) found). Phase 12A imports rigid, static weapons only.");
    }
    final int meshCount = scene.mNumMeshes();
    final AIMesh[] meshes = new AIMesh[meshCount];
    final int[] materialOfMesh = new int[meshCount];
    final java.util.TreeSet<Integer> materials = new java.util.TreeSet<>();
    for(int i = 0; i < meshCount; i++) {
      meshes[i] = AIMesh.create(scene.mMeshes().get(i));
      materialOfMesh[i] = meshes[i].mMaterialIndex();
      if(meshes[i].mNumBones() > 0) {
        out.errors.add("Mesh " + i + " is skinned (" + meshes[i].mNumBones() + " bones). Deformable weapons (bows, cloth, chains) are not supported; only rigid weapons.");
      }
      if(meshes[i].mNumAnimMeshes() > 0) {
        out.errors.add("Mesh " + i + " has morph targets. Deformable weapons are not supported.");
      }
      if(meshes[i].mNumVertices() <= 0 || meshes[i].mNumFaces() <= 0) {
        out.errors.add("Mesh " + i + " is empty.");
      }
      if(meshes[i].mTextureCoords(0) == null) {
        out.errors.add("Mesh " + i + " has no UV coordinates, so it cannot show a texture.");
      }
      materials.add(materialOfMesh[i]);
    }
    if(!out.errors.isEmpty()) {
      return;
    }
    if(materials.size() > 1) {
      out.errors.add("The meshes use " + materials.size() + " different materials. The weapon format has one base-colour texture; merge the materials (one texture atlas) before importing. Nothing was changed.");
      return;
    }

    // texture of the single material
    final int matIndex = materials.first();
    if(matIndex < 0 || matIndex >= scene.mNumMaterials()) {
      out.errors.add("The mesh refers to a missing material.");
      return;
    }
    final byte[][] pngOut = new byte[1][];
    final int[] dims = new int[2];
    final String[] type = new String[1];
    final boolean[] reencoded = new boolean[1];
    readTexture(scene, AIMaterial.create(scene.mMaterials().get(matIndex)), out, pngOut, dims, type, reencoded);
    if(!out.errors.isEmpty()) {
      return;
    }

    // walk the node tree, bake world transforms, concatenate
    final List<float[]> pos = new ArrayList<>();
    final List<float[]> nor = new ArrayList<>();
    final List<float[]> uv = new ArrayList<>();
    final List<int[]> idx = new ArrayList<>();
    final int[] counts = new int[3];   // vertices, triangles, instances
    final boolean[] missingNormals = new boolean[1];
    walk(scene.mRootNode(), new Matrix4f(), meshes, pos, nor, uv, idx, counts, missingNormals, out, 0);
    if(!out.errors.isEmpty()) {
      return;
    }
    if(counts[0] == 0 || counts[1] == 0) {
      out.errors.add("No mesh is referenced by the scene.");
      return;
    }
    if(counts[0] > MAX_VERTICES) {
      out.errors.add(String.format(Locale.ROOT, "Too many vertices (%,d; limit %,d). Reduce the mesh outside Studio first; the importer never decimates.", counts[0], MAX_VERTICES));
      return;
    }
    final float[] p = new float[counts[0] * 3];
    final float[] n = new float[counts[0] * 3];
    final float[] t = new float[counts[0] * 2];
    final int[] ix = new int[counts[1] * 3];
    int vo = 0;
    int io = 0;
    for(int m = 0; m < pos.size(); m++) {
      final float[] mp = pos.get(m);
      System.arraycopy(mp, 0, p, vo * 3, mp.length);
      System.arraycopy(nor.get(m), 0, n, vo * 3, mp.length);
      System.arraycopy(uv.get(m), 0, t, vo * 2, mp.length / 3 * 2);
      final int[] mi = idx.get(m);
      for(final int k : mi) {
        ix[io++] = k + vo;
      }
      vo += mp.length / 3;
    }
    final float[] min = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
    final float[] max = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
    for(int i = 0; i < p.length; i += 3) {
      for(int c = 0; c < 3; c++) {
        min[c] = Math.min(min[c], p[i + c]);
        max[c] = Math.max(max[c], p[i + c]);
      }
    }
    for(int c = 0; c < 3; c++) {
      if(!(max[c] - min[c] > 0f)) {
        out.errors.add("The mesh is flat or a single point along " + "XYZ".charAt(c) + " (zero size).");
      }
    }
    if(!out.errors.isEmpty()) {
      return;
    }
    final float longest = Math.max(max[0] - min[0], Math.max(max[1] - min[1], max[2] - min[2]));
    if(longest < 0.01f || longest > 100f) {
      out.warnings.add(String.format(Locale.ROOT, "Unusual size: the longest side is %.4f m. Use Scale (or Suggest size) to bring it to a sensible length.", longest));
    }
    if(missingNormals[0]) {
      out.warnings.add("The file has no normals; smooth normals were computed for shading only (geometry unchanged).");
      computeNormals(p, ix, n);
    }
    if(dims[0] > 2048 || dims[1] > 2048) {
      out.warnings.add("The texture is larger than 2048 px; Studio previews it at 2048 px, the saved texture keeps full resolution.");
    }
    out.mesh = new SourceMesh(p, n, t, ix, pngOut[0], new Stats(meshCount, counts[0], counts[1], 1, min, max, !missingNormals[0], type[0], dims[0], dims[1], pngOut[0].length, reencoded[0]));
  }

  private static void walk(final AINode node, final Matrix4f parent, final AIMesh[] meshes, final List<float[]> pos, final List<float[]> nor, final List<float[]> uv, final List<int[]> idx, final int[] counts,
                           final boolean[] missingNormals, final Loaded out, final int depth) throws IOException {
    if(depth > 256) {
      out.errors.add("The scene graph is nested too deeply.");
      return;
    }
    final var a = node.mTransformation();
    final Matrix4f local = new Matrix4f(
      a.a1(), a.b1(), a.c1(), a.d1(),
      a.a2(), a.b2(), a.c2(), a.d2(),
      a.a3(), a.b3(), a.c3(), a.d3(),
      a.a4(), a.b4(), a.c4(), a.d4());
    if(!isFinite(local)) {
      out.errors.add("A node transform contains NaN or infinite values.");
      return;
    }
    final Matrix4f world = new Matrix4f(parent).mul(local);
    if(!isFinite(world)) {
      out.errors.add("A node transform is not finite.");
      return;
    }
    final IntBuffer nodeMeshes = node.mMeshes();
    for(int k = 0; k < node.mNumMeshes(); k++) {
      final AIMesh mesh = meshes[nodeMeshes.get(k)];
      appendMesh(mesh, world, pos, nor, uv, idx, counts, missingNormals, out);
      if(!out.errors.isEmpty()) {
        return;
      }
    }
    final var children = node.mChildren();
    for(int c = 0; c < node.mNumChildren(); c++) {
      walk(AINode.create(children.get(c)), world, meshes, pos, nor, uv, idx, counts, missingNormals, out, depth + 1);
      if(!out.errors.isEmpty()) {
        return;
      }
    }
  }

  private static void appendMesh(final AIMesh mesh, final Matrix4f world, final List<float[]> pos, final List<float[]> nor, final List<float[]> uv, final List<int[]> idx, final int[] counts,
                                 final boolean[] missingNormals, final Loaded out) {
    final int nv = mesh.mNumVertices();
    final int nf = mesh.mNumFaces();
    final Matrix3f lin = new Matrix3f();
    world.get3x3(lin);
    final float det = lin.determinant();
    if(!Float.isFinite(det) || Math.abs(det) < 1e-18f) {
      out.errors.add("A node transform is degenerate (zero scale).");
      return;
    }
    final Matrix3f nrmM = new Matrix3f(lin).invert().transpose();
    final float[] p = new float[nv * 3];
    final float[] n = new float[nv * 3];
    final float[] t = new float[nv * 2];
    final AIVector3D.Buffer vb = mesh.mVertices();
    final AIVector3D.Buffer nb = mesh.mNormals();
    final AIVector3D.Buffer ub = mesh.mTextureCoords(0);
    final Vector3f v = new Vector3f();
    for(int i = 0; i < nv; i++) {
      final AIVector3D a = vb.get(i);
      if(!Float.isFinite(a.x()) || !Float.isFinite(a.y()) || !Float.isFinite(a.z())) {
        out.errors.add("Vertex " + i + " has a NaN or infinite position.");
        return;
      }
      world.transformPosition(a.x(), a.y(), a.z(), v);
      p[i * 3] = v.x;
      p[i * 3 + 1] = v.y;
      p[i * 3 + 2] = v.z;
      if(nb != null) {
        final AIVector3D b = nb.get(i);
        if(!Float.isFinite(b.x()) || !Float.isFinite(b.y()) || !Float.isFinite(b.z())) {
          out.errors.add("Vertex " + i + " has a NaN or infinite normal.");
          return;
        }
        nrmM.transform(b.x(), b.y(), b.z(), v);
        if(v.lengthSquared() > 1e-20f) {
          v.normalize();
        }
        n[i * 3] = v.x;
        n[i * 3 + 1] = v.y;
        n[i * 3 + 2] = v.z;
      } else {
        missingNormals[0] = true;
      }
      final AIVector3D c = ub.get(i);
      if(!Float.isFinite(c.x()) || !Float.isFinite(c.y())) {
        out.errors.add("Vertex " + i + " has a NaN or infinite UV.");
        return;
      }
      t[i * 2] = c.x();
      t[i * 2 + 1] = 1f - c.y();   // Assimp flips V for glTF; restore the glTF convention (as TrellisMeshData does)
    }
    final boolean flip = det < 0f;
    final int[] ix = new int[nf * 3];
    final AIFace.Buffer fb = mesh.mFaces();
    for(int f = 0; f < nf; f++) {
      final AIFace face = fb.get(f);
      if(face.mNumIndices() != 3) {
        out.errors.add("Face " + f + " is not a triangle (" + face.mNumIndices() + " indices). Points, lines and polygons are not supported.");
        return;
      }
      final IntBuffer fi = face.mIndices();
      final int i0 = fi.get(0);
      final int i1 = fi.get(1);
      final int i2 = fi.get(2);
      if(i0 < 0 || i1 < 0 || i2 < 0 || i0 >= nv || i1 >= nv || i2 >= nv) {
        out.errors.add("Face " + f + " refers to a vertex outside the mesh.");
        return;
      }
      ix[f * 3] = i0;
      ix[f * 3 + 1] = flip ? i2 : i1;
      ix[f * 3 + 2] = flip ? i1 : i2;
    }
    pos.add(p);
    nor.add(n);
    uv.add(t);
    idx.add(ix);
    counts[0] += nv;
    counts[1] += nf;
    counts[2]++;
    if(counts[0] > MAX_VERTICES * 2L) {
      out.errors.add("Too many vertices.");
    }
  }

  private static void readTexture(final AIScene scene, final AIMaterial material, final Loaded out, final byte[][] pngOut, final int[] dims, final String[] type, final boolean[] reencoded) {
    String texPath = null;
    try(AIString path = AIString.calloc()) {
      int rc = Assimp.aiGetMaterialTexture(material, Assimp.aiTextureType_BASE_COLOR, 0, path, (IntBuffer)null, null, null, null, null, null);
      if(rc != Assimp.aiReturn_SUCCESS) {
        rc = Assimp.aiGetMaterialTexture(material, Assimp.aiTextureType_DIFFUSE, 0, path, (IntBuffer)null, null, null, null, null, null);
      }
      if(rc == Assimp.aiReturn_SUCCESS) {
        texPath = path.dataString();
      }
    }
    if(texPath == null || texPath.isEmpty()) {
      out.errors.add("The material has no base-colour texture. Only textured weapons are supported (a plain colour is not a texture).");
      return;
    }
    if(!texPath.startsWith("*")) {
      out.errors.add("The texture is not embedded in the GLB ('" + texPath + "'). Export the GLB with the texture embedded.");
      return;
    }
    final int ti;
    try {
      ti = Integer.parseInt(texPath.substring(1));
    } catch(final NumberFormatException e) {
      out.errors.add("Unreadable embedded texture reference '" + texPath + "'.");
      return;
    }
    if(ti < 0 || ti >= scene.mNumTextures()) {
      out.errors.add("The embedded texture is missing.");
      return;
    }
    final AITexture tex = AITexture.create(scene.mTextures().get(ti));
    if(tex.mHeight() != 0) {
      out.errors.add("The embedded texture is uncompressed raw data, which is not supported.");
      return;
    }
    final ByteBuffer comp = tex.pcDataCompressed();
    final int compBytes = comp.remaining();
    if(compBytes <= 0 || compBytes > MAX_TEXTURE_BYTES) {
      out.errors.add("The embedded texture size (" + compBytes + " bytes) exceeds the limit (" + MAX_TEXTURE_BYTES + " bytes).");
      return;
    }
    final byte[] bytes = new byte[compBytes];
    comp.duplicate().get(bytes);
    final boolean isPng = bytes.length > 8 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G';
    final boolean isJpg = bytes.length > 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
    if(!isPng && !isJpg) {
      out.errors.add("The embedded texture is neither PNG nor JPEG.");
      return;
    }
    try(MemoryStack stack = MemoryStack.stackPush()) {
      final var w = stack.mallocInt(1);
      final var h = stack.mallocInt(1);
      final var c = stack.mallocInt(1);
      if(!STBImage.stbi_info_from_memory(comp.duplicate(), w, h, c) || w.get(0) <= 0 || h.get(0) <= 0) {
        out.errors.add("The embedded texture cannot be decoded: " + STBImage.stbi_failure_reason());
        return;
      }
      dims[0] = w.get(0);
      dims[1] = h.get(0);
      if(dims[0] > MAX_TEXTURE_SIDE || dims[1] > MAX_TEXTURE_SIDE || (long)dims[0] * (long)dims[1] > MAX_TEXTURE_PIXELS) {
        out.errors.add("The embedded texture dimensions " + dims[0] + "x" + dims[1]
          + " exceed the limit (" + MAX_TEXTURE_SIDE + "x" + MAX_TEXTURE_SIDE + ", max " + MAX_TEXTURE_PIXELS + " pixels).");
        return;
      }
    }
    if(isPng) {
      pngOut[0] = bytes;
      type[0] = "PNG";
      return;
    }
    try {
      final BufferedImage img = readBoundedImage(bytes, dims, out);
      if(img == null && !out.errors.isEmpty()) {
        return;
      }
      if(img == null) {
        out.errors.add("The JPEG texture cannot be decoded.");
        return;
      }
      final ByteArrayOutputStream bo = new ByteArrayOutputStream();
      ImageIO.write(img, "png", bo);
      pngOut[0] = bo.toByteArray();
      type[0] = "JPEG";
      reencoded[0] = true;
      out.warnings.add("The JPEG texture was saved as a lossless PNG (decoded pixels are identical; the JPEG data is kept in the source copy).");
    } catch(final IOException e) {
      out.errors.add("The JPEG texture cannot be converted: " + e.getMessage());
    }
  }

  private static void computeNormals(final float[] p, final int[] ix, final float[] n) {
    java.util.Arrays.fill(n, 0f);
    final Vector3f a = new Vector3f();
    final Vector3f b = new Vector3f();
    final Vector3f c = new Vector3f();
    for(int f = 0; f < ix.length; f += 3) {
      a.set(p[ix[f] * 3], p[ix[f] * 3 + 1], p[ix[f] * 3 + 2]);
      b.set(p[ix[f + 1] * 3], p[ix[f + 1] * 3 + 1], p[ix[f + 1] * 3 + 2]);
      c.set(p[ix[f + 2] * 3], p[ix[f + 2] * 3 + 1], p[ix[f + 2] * 3 + 2]);
      final Vector3f fn = b.sub(a, new Vector3f()).cross(c.sub(a, new Vector3f()));
      for(int k = 0; k < 3; k++) {
        n[ix[f + k] * 3] += fn.x;
        n[ix[f + k] * 3 + 1] += fn.y;
        n[ix[f + k] * 3 + 2] += fn.z;
      }
    }
    for(int i = 0; i < n.length; i += 3) {
      final float l = (float)Math.sqrt(n[i] * n[i] + n[i + 1] * n[i + 1] + n[i + 2] * n[i + 2]);
      if(l > 1e-20f) {
        n[i] /= l;
        n[i + 1] /= l;
        n[i + 2] /= l;
      } else {
        n[i + 1] = 1f;
      }
    }
  }

  // ------------------------------------------------------------------ suggestions

  /** The axis of the largest extent, signed so it points from the butt to the head (the end whose outer 15 % has the larger mean distance from the axis). Only a suggestion. */
  public static Axis suggestShaftAxis(final SourceMesh m) {
    final float[] e = m.stats.extent();
    final int ax = e[0] >= e[1] && e[0] >= e[2] ? 0 : e[1] >= e[2] ? 1 : 2;
    final float lo = m.stats.min()[ax];
    final float len = e[ax];
    final int a1 = (ax + 1) % 3;
    final int a2 = (ax + 2) % 3;
    final float cx = (m.stats.min()[a1] + m.stats.max()[a1]) * 0.5f;
    final float cy = (m.stats.min()[a2] + m.stats.max()[a2]) * 0.5f;
    // mean distance from the axis in the outermost 3 %, the next 12 % of each end
    final double[] outer = new double[2];
    final double[] inner = new double[2];
    final int[] nOuter = new int[2];
    final int[] nInner = new int[2];
    for(int i = 0; i < m.positions.length; i += 3) {
      final float t = (m.positions[i + ax] - lo) / len;
      final double d = Math.hypot(m.positions[i + a1] - cx, m.positions[i + a2] - cy);
      final int end = t < 0.5f ? 0 : 1;
      final float fromEnd = end == 0 ? t : 1f - t;
      if(fromEnd < 0.03f) {
        outer[end] += d;
        nOuter[end]++;
      } else if(fromEnd < 0.15f) {
        inner[end] += d;
        nInner[end]++;
      }
    }
    final double[] point = new double[2];
    final double[] wide = new double[2];
    for(int k = 0; k < 2; k++) {
      final double o = nOuter[k] == 0 ? 0 : outer[k] / nOuter[k];
      final double n = nInner[k] == 0 ? 0 : inner[k] / nInner[k];
      wide[k] = n;
      point[k] = n <= 1e-9 ? 0 : 1.0 - o / n;   // how much the end tapers
    }
    // surface area of the outer 40 % at each end: a clearly heavier end is the head (hammer, mace, axe, broad blade)
    final double[] area = new double[2];
    final Vector3f p0 = new Vector3f();
    final Vector3f p1 = new Vector3f();
    final Vector3f p2 = new Vector3f();
    for(int f = 0; f < m.indices.length; f += 3) {
      p0.set(m.positions[m.indices[f] * 3], m.positions[m.indices[f] * 3 + 1], m.positions[m.indices[f] * 3 + 2]);
      p1.set(m.positions[m.indices[f + 1] * 3], m.positions[m.indices[f + 1] * 3 + 1], m.positions[m.indices[f + 1] * 3 + 2]);
      p2.set(m.positions[m.indices[f + 2] * 3], m.positions[m.indices[f + 2] * 3 + 1], m.positions[m.indices[f + 2] * 3 + 2]);
      final float tc = ((p0.get(ax) + p1.get(ax) + p2.get(ax)) / 3f - lo) / len;
      if(tc < 0.4f || tc > 0.6f) {
        area[tc < 0.5f ? 0 : 1] += p1.sub(p0, new Vector3f()).cross(p2.sub(p0, new Vector3f())).length() * 0.5;
      }
    }
    final double ratio = area[1] >= area[0] ? area[1] / Math.max(area[0], 1e-12) : area[0] / Math.max(area[1], 1e-12);
    // otherwise the clearly tapering end (spear tip) is the head, and failing that the wider end
    final boolean headHigh = ratio > 1.6 ? area[1] > area[0] : Math.abs(point[1] - point[0]) > 0.25 ? point[1] > point[0] : wide[1] >= wide[0];
    return switch(ax) {
      case 0 -> headHigh ? Axis.POS_X : Axis.NEG_X;
      case 1 -> headHigh ? Axis.POS_Y : Axis.NEG_Y;
      default -> headHigh ? Axis.POS_Z : Axis.NEG_Z;
    };
  }

  /** Staff-like (very long) weapons are held near the middle; sword, axe and hammer shapes near the butt. Only a suggestion. */
  public static float suggestGripFraction(final SourceMesh m) {
    final float[] e = m.stats.extent();
    final float[] s = e.clone();
    java.util.Arrays.sort(s);
    return s[2] / Math.max(s[1], 1e-6f) >= 8f ? 0.47f : 0.15f;
  }

  /** A scale that makes the longest side {@code targetMetres} (a label for the Suggest size button; never applied automatically). */
  public static float suggestScale(final SourceMesh m, final float targetMetres) {
    return targetMetres / m.stats.longestExtent();
  }

  /** The palm point (rest frame, metres) between the hand joint and its middle finger root; falls back to the hand joint. */
  public static float[] palmPoint(final StudioRig rig, final String handJoint) {
    final int h = rig.indexOf(handJoint);
    if(h < 0) {
      return new float[3];
    }
    final int m = rig.indexOf(handJoint + "Middle1");
    final Vector3f p = new Vector3f(rig.pivots[h]);
    if(m >= 0) {
      p.add(rig.pivots[m]).mul(0.5f);
    }
    return new float[] {p.x, p.y, p.z};
  }

  /** A starting placement for a loaded mesh: scale 1, no rotation, suggested shaft axis and grip. */
  public static Placement defaultPlacement(final SourceMesh m, final StudioRig rig, final String characterName, final String hand) {
    final String other = "LeftHand".equals(hand) ? "RightHand" : "LeftHand";
    return new Placement(1f, null, null, suggestGripFraction(m), suggestShaftAxis(m), hand, characterName, palmPoint(rig, hand), palmPoint(rig, other));
  }

  // ------------------------------------------------------------------ baking

  /** The whole saved asset as bytes plus the in-memory geometry the Studio shows; deterministic for a source and a placement. */
  public static final class Baked {
    public final byte[] meshTrls;
    public final byte[] png;
    public final byte[] attachJson;
    public final byte[] manifestJson;
    public final String manifestSha256;
    public final float[] sourcePositions;
    public final Vector3f shaftAxisSource;
    public final Vector3f gripPointSource;
    public final float[] extentM;

    Baked(final byte[] meshTrls, final byte[] png, final byte[] attachJson, final byte[] manifestJson, final float[] sourcePositions, final Vector3f shaftAxisSource, final Vector3f gripPointSource, final float[] extentM) {
      this.meshTrls = meshTrls;
      this.png = png;
      this.attachJson = attachJson;
      this.manifestJson = manifestJson;
      this.manifestSha256 = sha256(manifestJson);
      this.sourcePositions = sourcePositions;
      this.shaftAxisSource = shaftAxisSource;
      this.gripPointSource = gripPointSource;
      this.extentM = extentM;
    }
  }

  /** Why a placement is not acceptable, or null. */
  public static String checkPlacement(final Placement p) {
    if(p == null) {
      return "No placement";
    }
    if(!Float.isFinite(p.scale()) || p.scale() < 0.001f || p.scale() > 1000f) {
      return "Scale must be between 0.001 and 1000.";
    }
    for(final float f : p.eulerDeg()) {
      if(!Float.isFinite(f)) {
        return "Orientation must be finite numbers.";
      }
    }
    for(final float f : p.offsetM()) {
      if(!Float.isFinite(f) || Math.abs(f) > 10f) {
        return "Position offset must be finite and within 10 m.";
      }
    }
    if(!Float.isFinite(p.gripFraction()) || p.gripFraction() < 0f || p.gripFraction() > 1f) {
      return "Grip position must be between 0 (butt) and 1 (head).";
    }
    if(p.shaftAxis() == null) {
      return "Choose a shaft axis.";
    }
    if(!"RightHand".equals(p.hand()) && !"LeftHand".equals(p.hand())) {
      return "The holding hand must be RightHand or LeftHand.";
    }
    return null;
  }

  /** Source-frame metres; the grip point is a point of the unscaled source mesh. */
  public static Vector3f gripPoint(final SourceMesh m, final Placement p) {
    final int ax = p.shaftAxis().dir.x != 0 ? 0 : p.shaftAxis().dir.y != 0 ? 1 : 2;
    final boolean positive = p.shaftAxis().dir.get(ax) > 0;
    final float lo = m.stats.min()[ax];
    final float hi = m.stats.max()[ax];
    final float f = positive ? p.gripFraction() : 1f - p.gripFraction();
    final float[] g = new float[3];
    for(int c = 0; c < 3; c++) {
      g[c] = (m.stats.min()[c] + m.stats.max()[c]) * 0.5f;
    }
    g[ax] = lo + f * (hi - lo);
    return new Vector3f(g[0], g[1], g[2]);
  }

  public static Matrix3f orientation(final Placement p) {
    return new Matrix3f().set(new Quaternionf().setFromUnnormalized(StudioRig.eulerMatrix(p.eulerDeg()[0], p.eulerDeg()[1], p.eulerDeg()[2])));
  }

  public static Baked bake(final SourceMesh m, final Placement p, final String importId, final String displayName, final String sourceSha256) throws IOException {
    final String bad = checkPlacement(p);
    if(bad != null) {
      throw new IOException(bad);
    }
    final Vector3f g = gripPoint(m, p);
    final Matrix3f r = orientation(p);
    final int nv = m.positions.length / 3;
    final float[] src = new float[nv * 3];
    final float[] nrm = new float[nv * 3];
    final Vector3f v = new Vector3f();
    float[] min = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
    float[] max = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
    for(int i = 0; i < nv; i++) {
      v.set(m.positions[i * 3] - g.x, m.positions[i * 3 + 1] - g.y, m.positions[i * 3 + 2] - g.z).mul(p.scale());
      r.transform(v);
      v.add(p.offsetM()[0], p.offsetM()[1], p.offsetM()[2]);
      if(!v.isFinite()) {
        throw new IOException("The placement produces non-finite vertices.");
      }
      src[i * 3] = v.x;
      src[i * 3 + 1] = v.y;
      src[i * 3 + 2] = v.z;
      for(int c = 0; c < 3; c++) {
        min[c] = Math.min(min[c], src[i * 3 + c]);
        max[c] = Math.max(max[c], src[i * 3 + c]);
      }
      v.set(m.normals[i * 3], m.normals[i * 3 + 1], m.normals[i * 3 + 2]);
      r.transform(v);
      nrm[i * 3] = v.x;
      nrm[i * 3 + 1] = v.y;
      nrm[i * 3 + 2] = v.z;
    }
    // TRLS in the production native frame: diag(1,-1,-1) * metres * UNITS_PER_METRE
    final int ni = m.indices.length;
    final ByteBuffer b = ByteBuffer.allocate(16 + nv * 32 + ni * 4).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x534c5254).putInt(1).putInt(nv).putInt(ni);
    for(int i = 0; i < nv; i++) {
      b.putFloat(src[i * 3] * UNITS_PER_METRE).putFloat(-src[i * 3 + 1] * UNITS_PER_METRE).putFloat(-src[i * 3 + 2] * UNITS_PER_METRE);
    }
    for(int i = 0; i < nv; i++) {
      b.putFloat(nrm[i * 3]).putFloat(-nrm[i * 3 + 1]).putFloat(-nrm[i * 3 + 2]);
    }
    for(int i = 0; i < nv; i++) {
      b.putFloat(m.uvs[i * 2]).putFloat(m.uvs[i * 2 + 1]);
    }
    for(final int k : m.indices) {
      b.putInt(k);
    }
    final byte[] mesh = b.array();

    final Vector3f axis = r.transform(new Vector3f(p.shaftAxis().dir)).normalize();
    final JsonObject attach = new JsonObject();
    attach.addProperty("version", 1);
    attach.addProperty("prop", importId);
    attach.addProperty("mode", "rigid_part");
    attach.addProperty("imported", true);
    attach.addProperty("import_id", importId);
    attach.addProperty("studio_only", true);
    attach.addProperty("mesh_units_per_metre", UNITS_PER_METRE);
    // native part frame = diag(1,-1,-1) * Studio source frame (StudioWeapon flips it back)
    attach.add("shaft_axis_local", floats(new float[] {axis.x, -axis.y, -axis.z}));
    attach.add("shaft_point_local", floats(new float[] {0f, 0f, 0f}));
    attach.addProperty("hand_joint", p.hand());
    attach.add("hand_joint_point", floats(p.handPoint()));
    attach.addProperty("hand_joint_2", p.otherHand());
    attach.add("hand_joint_2_point", floats(p.handPoint2()));
    attach.addProperty("preview_character", p.character());
    attach.addProperty("grip_fraction_from_butt", p.gripFraction());
    attach.addProperty("note", "Studio-only imported weapon. The mesh origin is the grip point; the shaft is shaft_axis_local. Not a game asset.");
    final byte[] attachBytes = (GSON.toJson(attach) + "\n").getBytes(StandardCharsets.UTF_8);

    final JsonObject files = new JsonObject();
    files.addProperty("attach.json", sha256(attachBytes));
    files.addProperty("basecolor.png", sha256(m.png));
    files.addProperty("mesh.trls", sha256(mesh));
    final JsonObject man = new JsonObject();
    man.addProperty("version", 1);
    man.addProperty("asset", importId);
    man.addProperty("display_name", displayName);
    man.addProperty("imported", true);
    man.addProperty("studio_only", true);
    man.addProperty("importer_version", IMPORTER_VERSION);
    man.addProperty("source_glb_sha256", sourceSha256);
    man.addProperty("vertices", nv);
    man.addProperty("triangles", ni / 3);
    man.add("files", files);
    final byte[] manBytes = (GSON.toJson(man) + "\n").getBytes(StandardCharsets.UTF_8);
    return new Baked(mesh, m.png, attachBytes, manBytes, src, axis, new Vector3f(g), new float[] {max[0] - min[0], max[1] - min[1], max[2] - min[2]});
  }

  // ------------------------------------------------------------------ saving and reopening

  /** Where imports live by default: {@code <workspace>/pose-studio/outputs/imported-weapons}. Never under AI_Models or the protected installation. */
  public static Path defaultRoot(final Path workspaceRoot) {
    return workspaceRoot.resolve("pose-studio").resolve("outputs").resolve("imported-weapons");
  }

  /** Throws when {@code root} could be a production location or resolves into one via a symlink/junction. */
  public static void checkOutputRoot(final Path root) throws IOException {
    final Path n;
    try {
      n = root.toAbsolutePath().normalize();
    } catch(final RuntimeException e) {
      throw new IOException("Invalid output folder: " + e.getMessage());
    }
    checkProtectedSegments(n, n);
    final Path resolved = resolveThroughExistingRealRoot(n);
    checkProtectedSegments(resolved, n);
  }

  private static void checkProtectedSegments(final Path inspected, final Path original) throws IOException {
    for(final Path part : inspected) {
      final String s = part.toString().toLowerCase(Locale.ROOT);
      if(s.equals("ai_models") || s.equals("engine") || s.startsWith("severed_chains")) {
        throw new IOException("Imported weapons are never written under production folders (" + part + "): " + original);
      }
    }
  }

  private static Path resolveThroughExistingRealRoot(final Path normalized) throws IOException {
    final java.util.Deque<Path> suffix = new java.util.ArrayDeque<>();
    Path cursor = normalized;
    while(cursor != null && !Files.exists(cursor, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      if(cursor.getFileName() != null) {
        suffix.push(cursor.getFileName());
      }
      cursor = cursor.getParent();
    }
    if(cursor == null) {
      return normalized;
    }
    Path resolved = cursor.toRealPath();
    while(!suffix.isEmpty()) {
      resolved = resolved.resolve(suffix.pop());
    }
    return resolved.normalize();
  }

  private static boolean isReparseOrLink(final Path path) {
    if(path == null || !Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return false;
    }
    if(Files.isSymbolicLink(path)) {
      return true;
    }
    try {
      final java.nio.file.attribute.BasicFileAttributes attrs =
        Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
      if(attrs.isSymbolicLink() || attrs.isOther()) {
        return true;
      }
      if(path.getParent() != null) {
        final Path expected = path.toRealPath().normalize();
        final Path direct = path.getParent().toRealPath().resolve(path.getFileName()).normalize();
        return !expected.equals(direct);
      }
      return false;
    } catch(final IOException e) {
      return true;
    }
  }

  private static void rejectLinkOrJunction(final Path path, final String role) throws IOException {
    if(isReparseOrLink(path)) {
      throw new IOException("Symlinks and junctions are not allowed in imported weapon " + role + ": " + path);
    }
  }

  private static BufferedImage readBoundedImage(final byte[] bytes, final int[] dims, final Loaded out) throws IOException {
    try(javax.imageio.stream.ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
      final java.util.Iterator<javax.imageio.ImageReader> readers = iis == null ? java.util.Collections.emptyIterator() : ImageIO.getImageReaders(iis);
      if(!readers.hasNext()) {
        return null;
      }
      final javax.imageio.ImageReader reader = readers.next();
      try {
        reader.setInput(iis, true, true);
        final int rw = reader.getWidth(0);
        final int rh = reader.getHeight(0);
        if(rw <= 0 || rh <= 0 || rw > MAX_TEXTURE_SIDE || rh > MAX_TEXTURE_SIDE || (long)rw * (long)rh > MAX_TEXTURE_PIXELS) {
          out.errors.add("The embedded texture dimensions " + rw + "x" + rh
            + " exceed the limit (" + MAX_TEXTURE_SIDE + "x" + MAX_TEXTURE_SIDE + ", max " + MAX_TEXTURE_PIXELS + " pixels).");
          return null;
        }
        dims[0] = rw;
        dims[1] = rh;
        return reader.read(0);
      } finally {
        reader.dispose();
      }
    }
  }

  public static String slug(final String name) {
    String s = name == null ? "" : name;
    final int dot = s.lastIndexOf('.');
    if(dot > 0) {
      s = s.substring(0, dot);
    }
    s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    if(s.length() > 40) {
      s = s.substring(0, 40).replaceAll("-+$", "");
    }
    return s.isEmpty() ? "weapon" : s;
  }

  /** The id that becomes the asset identity: {@code imported-<slug>}, suffixed -2, -3 ... until the folder name is free. */
  public static String uniqueId(final Path root, final String fileName) {
    final String base = "imported-" + slug(fileName);
    String id = base;
    for(int i = 2; Files.exists(root.resolve(id), java.nio.file.LinkOption.NOFOLLOW_LINKS); i++) {
      id = base + "-" + i;
    }
    return id;
  }

  /** A saved or opened import. */
  public static final class Imported {
    public final String id;
    public final Path dir;
    public final Path weaponDir;
    public final Placement placement;
    public final String displayName;
    public final String sourceSha256;
    public final Path sourceCopy;
    public final String originalPath;
    public final Baked baked;

    Imported(final String id, final Path dir, final Placement placement, final String displayName, final String sourceSha256, final Path sourceCopy, final String originalPath, final Baked baked) {
      this.id = id;
      this.dir = dir;
      this.weaponDir = dir.resolve("weapon");
      this.placement = placement;
      this.displayName = displayName;
      this.sourceSha256 = sourceSha256;
      this.sourceCopy = sourceCopy;
      this.originalPath = originalPath;
      this.baked = baked;
    }
  }

  /**
   * Creates a NEW import folder (never reuses or overwrites an existing id): copies the source GLB, bakes and writes the weapon files and import.json.
   * The original GLB is only read.
   */
  public static Imported createNew(final Path root, final Loaded loaded, final Placement placement) throws IOException {
    if(!loaded.ok()) {
      throw new IOException("The weapon file is not valid:\n" + loaded.diagnostics());
    }
    checkOutputRoot(root);
    Files.createDirectories(root);
    checkOutputRoot(root);
    final Path dir = reserveImportDir(root, loaded.file.getFileName().toString());
    final String id = dir.getFileName().toString();
    final Path src = dir.resolve("source");
    final String copyName = slug(loaded.file.getFileName().toString()) + ".glb";
    try {
      Files.createDirectory(src);
      final Path copy = src.resolve(copyName);
      Files.copy(loaded.file, copy);
      if(!sha256(Files.readAllBytes(copy)).equals(loaded.sha256)) {
        throw new IOException("The source copy does not match the original (file changed while importing?).");
      }
      final String display = loaded.file.getFileName().toString();
      final Baked baked = bake(loaded.mesh, placement, id, display, loaded.sha256);
      final Imported imp = new Imported(id, dir, placement, display, loaded.sha256, copy, loaded.file.toString(), baked);
      write(imp, loaded);
      return imp;
    } catch(final Throwable t) {
      deleteRecursivelyQuietly(dir);
      if(t instanceof IOException io) throw io;
      if(t instanceof RuntimeException re) throw re;
      throw (Error)t;
    }
  }

  private static Path reserveImportDir(final Path root, final String fileName) throws IOException {
    while(true) {
      try {
        return Files.createDirectory(root.resolve(uniqueId(root, fileName)));
      } catch(final java.nio.file.FileAlreadyExistsException ignored) {
        // Another importer reserved this id after the existence check.
      }
    }
  }

  /** Writes new bytes for an existing import folder (same id; the previous baked files of this folder are replaced, the source copy is untouched). */
  public static Imported update(final Imported existing, final Loaded loaded, final Placement placement) throws IOException {
    checkOutputRoot(existing.dir);
    rejectLinkOrJunction(existing.dir, "import folder");
    if(!loaded.ok() || !loaded.sha256.equals(existing.sourceSha256)) {
      throw new IOException("The source copy of this import is missing or has changed; it cannot be updated.");
    }
    final Baked baked = bake(loaded.mesh, placement, existing.id, existing.displayName, existing.sourceSha256);
    final Imported imp = new Imported(existing.id, existing.dir, placement, existing.displayName, existing.sourceSha256, existing.sourceCopy, existing.originalPath, baked);
    write(imp, loaded);
    return imp;
  }

  private static synchronized void write(final Imported imp, final Loaded loaded) throws IOException {
    checkOutputRoot(imp.dir);
    rejectLinkOrJunction(imp.dir, "import folder");
    Files.createDirectories(imp.dir);
    final Path lockPath = imp.dir.resolve(".weapon-import.lock");
    rejectLinkOrJunction(lockPath, "lock file");
    try(var lockChannel = java.nio.channels.FileChannel.open(lockPath,
          java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE,
          java.nio.file.LinkOption.NOFOLLOW_LINKS);
        var ignoredLock = lockChannel.lock()) {
      publishLocked(imp, loaded);
    }
  }

  private static void publishLocked(final Imported imp, final Loaded loaded) throws IOException {
    final Path weaponStaging = imp.dir.resolve("weapon.staging");
    final Path weaponBackup = imp.dir.resolve("weapon.bak");
    final Path importJson = imp.dir.resolve("import.json");
    final Path importStaging = imp.dir.resolve("import.json.staging");
    rejectLinkOrJunction(importJson, "import manifest");
    deleteRecursively(weaponStaging);
    Files.deleteIfExists(importStaging);
    if(Files.exists(weaponBackup, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      rejectLinkOrJunction(weaponBackup, "backup folder");
      rejectLinkOrJunction(imp.weaponDir, "weapon folder");
      final Path liveManifest = imp.weaponDir.resolve("manifest.json");
      rejectLinkOrJunction(liveManifest, "weapon manifest");
      final var previous = JsonParser.parseString(Files.readString(importJson)).getAsJsonObject();
      final String committedSha = previous.getAsJsonObject("output").get("manifest_sha256").getAsString();
      if(Files.isRegularFile(liveManifest, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        && sha256(Files.readAllBytes(liveManifest)).equals(committedSha)) {
        deleteRecursively(weaponBackup);
      } else {
        final Path backupManifest = weaponBackup.resolve("manifest.json");
        rejectLinkOrJunction(backupManifest, "backup manifest");
        if(!sha256(Files.readAllBytes(backupManifest)).equals(committedSha)) {
          throw new IOException("The interrupted weapon publication has no matching committed backup.");
        }
        deleteRecursively(imp.weaponDir);
        moveReplace(weaponBackup, imp.weaponDir);
      }
    }
    Files.createDirectory(weaponStaging);
    writeDurable(weaponStaging.resolve("mesh.trls"), imp.baked.meshTrls);
    writeDurable(weaponStaging.resolve("basecolor.png"), imp.baked.png);
    writeDurable(weaponStaging.resolve("attach.json"), imp.baked.attachJson);
    writeDurable(weaponStaging.resolve("manifest.json"), imp.baked.manifestJson);

    final JsonObject o = new JsonObject();
    o.addProperty("format", FORMAT);
    o.addProperty("version", 1);
    o.addProperty("id", imp.id);
    o.addProperty("display_name", imp.displayName);
    o.addProperty("importer_version", IMPORTER_VERSION);
    o.addProperty("status", STATUS_TEXT);
    o.addProperty("saved_utc", Instant.now().toString());
    final JsonObject s = new JsonObject();
    s.addProperty("original_path", imp.originalPath);
    s.addProperty("sha256", imp.sourceSha256);
    s.addProperty("bytes", loaded.bytes);
    s.addProperty("copy", "source/" + imp.sourceCopy.getFileName());
    o.add("source", s);
    final Stats st = loaded.mesh.stats;
    final JsonObject stats = new JsonObject();
    stats.addProperty("meshes", st.meshes());
    stats.addProperty("vertices", st.vertices());
    stats.addProperty("triangles", st.triangles());
    stats.add("min_m", floats(st.min()));
    stats.add("max_m", floats(st.max()));
    stats.addProperty("texture", st.textureType() + " " + st.textureWidth() + "x" + st.textureHeight());
    stats.addProperty("texture_reencoded_to_png", st.textureReencoded());
    stats.addProperty("normals_in_source", st.hasNormals());
    o.add("source_stats", stats);
    final JsonArray w = new JsonArray();
    loaded.warnings.forEach(w::add);
    o.add("validation_warnings", w);
    o.add("placement", imp.placement.toJson());
    final JsonObject out = new JsonObject();
    out.addProperty("manifest_sha256", imp.baked.manifestSha256);
    out.add("extent_m", floats(imp.baked.extentM));
    o.add("output", out);
    o.addProperty("conventions", "v' = R*s*(v-g)+t in glTF/Studio source frame (+Y up, metres); mesh.trls = diag(1,-1,-1)*v'*" + (int)UNITS_PER_METRE + "; mesh origin = grip point; shaft_axis_local is native (flipped).");
    writeDurable(importStaging, (GSON.toJson(o) + "\n").getBytes(StandardCharsets.UTF_8));

    boolean movedLiveToBak = false;
    boolean movedStagingToLive = false;
    try {
      if(Files.exists(imp.weaponDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        rejectLinkOrJunction(imp.weaponDir, "weapon folder");
        moveReplace(imp.weaponDir, weaponBackup);
        movedLiveToBak = true;
      }
      moveReplace(weaponStaging, imp.weaponDir);
      movedStagingToLive = true;
      final Runnable hook = beforePublishCommitHook;
      if(hook != null) {
        hook.run();
      }
      moveReplace(importStaging, importJson);
    } catch(final Throwable t) {
      try {
        if(movedStagingToLive && Files.exists(imp.weaponDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
          deleteRecursivelyQuietly(imp.weaponDir);
        }
        if(movedLiveToBak && Files.exists(weaponBackup, java.nio.file.LinkOption.NOFOLLOW_LINKS)
          && !Files.exists(imp.weaponDir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
          moveReplace(weaponBackup, imp.weaponDir);
        }
      } catch(final Throwable rollbackFailure) {
        t.addSuppressed(rollbackFailure);
      } finally {
        deleteRecursivelyQuietly(weaponStaging);
        try {
          Files.deleteIfExists(importStaging);
        } catch(final IOException ignored) {
          // best-effort cleanup
        }
      }
      if(t instanceof IOException io) throw io;
      if(t instanceof RuntimeException re) throw re;
      throw (Error)t;
    }
    // The manifest move committed the update. A failed cleanup must never roll it back.
    deleteRecursivelyQuietly(weaponBackup);
  }

  /** True when the folder looks like one of our imports (import.json with our format). */
  public static boolean isImportDir(final Path dir) {
    try {
      if(dir == null || isReparseOrLink(dir)) {
        return false;
      }
      final Path f = dir.resolve("import.json");
      return Files.isRegularFile(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)
        && !isReparseOrLink(f)
        && FORMAT.equals(JsonParser.parseString(Files.readString(f)).getAsJsonObject().get("format").getAsString());
    } catch(final Exception e) {
      return false;
    }
  }

  /** Reopens a saved import: reads import.json, re-reads the source copy, re-bakes, and verifies that the weapon files on disk are exactly what the placement produces. */
  public static Imported open(final Path dir) throws IOException {
    rejectLinkOrJunction(dir, "import folder");
    if(!isImportDir(dir)) {
      throw new IOException("Not an imported weapon folder (no valid import.json): " + dir);
    }
    final Path dirReal = dir.toRealPath().normalize();
    final Path importFile = dir.resolve("import.json");
    rejectLinkOrJunction(importFile, "import manifest");
    if(!importFile.toRealPath().normalize().getParent().equals(dirReal)) {
      throw new IOException("import.json resolves outside the import folder: " + importFile);
    }
    final JsonObject o = JsonParser.parseString(Files.readString(importFile)).getAsJsonObject();
    if(o.get("version").getAsInt() != 1) {
      throw new IOException("Unsupported imported weapon version " + o.get("version"));
    }
    final String id = o.get("id").getAsString();
    if(id.contains("/") || id.contains("\\") || id.contains("..") || !id.equals(dir.getFileName().toString())) {
      throw new IOException("The import id '" + id + "' does not match its folder name.");
    }
    final JsonObject s = o.getAsJsonObject("source");
    final String copySpec = s.get("copy").getAsString();
    final Path relCopy;
    try {
      relCopy = Path.of(copySpec);
    } catch(final RuntimeException e) {
      throw new IOException("Invalid source copy path in import.json: " + copySpec, e);
    }
    if(copySpec.isEmpty() || copySpec.startsWith("/") || copySpec.startsWith("\\") || relCopy.isAbsolute()) {
      throw new IOException("Source copy path must be relative: " + copySpec);
    }
    for(final Path seg : relCopy) {
      final String segStr = seg.toString();
      if(segStr.equals(".") || segStr.equals("..")) {
        throw new IOException("Source copy path traversal is not allowed: " + copySpec);
      }
    }
    Path walk = dir;
    for(final Path seg : relCopy) {
      walk = walk.resolve(seg);
      if(Files.exists(walk, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        rejectLinkOrJunction(walk, "source path");
      }
    }
    final Path normDir = dir.toAbsolutePath().normalize();
    final Path copy = normDir.resolve(relCopy).normalize();
    if(!copy.startsWith(normDir) || copy.equals(normDir) || !Files.isRegularFile(copy, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("The source copy is missing: " + copy);
    }
    rejectLinkOrJunction(copy, "source copy");
    if(!copy.toRealPath().normalize().startsWith(dirReal)) {
      throw new IOException("Source copy resolves outside the import folder: " + copy);
    }
    final Loaded loaded = load(copy);
    if(!loaded.ok()) {
      throw new IOException("The source copy is not valid any more:\n" + loaded.diagnostics());
    }
    if(!loaded.sha256.equals(s.get("sha256").getAsString())) {
      throw new IOException("The source copy changed since it was imported (hash mismatch).");
    }
    final Placement placement = Placement.fromJson(o.getAsJsonObject("placement"));
    final Baked baked = bake(loaded.mesh, placement, id, o.get("display_name").getAsString(), loaded.sha256);
    final Path weapon = dir.resolve("weapon");
    rejectLinkOrJunction(weapon, "weapon folder");
    if(Files.exists(weapon, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !weapon.toRealPath().normalize().startsWith(dirReal)) {
      throw new IOException("Weapon folder resolves outside the import folder: " + weapon);
    }
    verifyBakedFile(weapon.resolve("manifest.json"), baked.manifestJson);
    verifyBakedFile(weapon.resolve("mesh.trls"), baked.meshTrls);
    verifyBakedFile(weapon.resolve("basecolor.png"), baked.png);
    verifyBakedFile(weapon.resolve("attach.json"), baked.attachJson);
    return new Imported(id, dir, placement, o.get("display_name").getAsString(), loaded.sha256, copy, s.has("original_path") ? s.get("original_path").getAsString() : "", baked);
  }

  private static void verifyBakedFile(final Path file, final byte[] expected) throws IOException {
    rejectLinkOrJunction(file, "weapon payload");
    if(Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) && Files.size(file) == expected.length) {
      try(var source = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        if(java.util.Arrays.equals(source.readNBytes(expected.length + 1), expected)) {
          return;
        }
      }
    }
    throw new IOException("The saved weapon file " + file.getFileName() + " does not match the imported source and placement. Re-import the source GLB.");
  }

  /** The import folders under {@code root}, newest name last; folders that are not imports are ignored. */
  public static List<Path> listImports(final Path root) {
    final List<Path> out = new ArrayList<>();
    if(Files.isDirectory(root)) {
      try(Stream<Path> s = Files.list(root)) {
        s.filter(StudioWeaponImporter::isImportDir).sorted(Comparator.comparing(p -> p.getFileName().toString())).forEach(out::add);
      } catch(final IOException ignored) {
        // listing is best effort
      }
    }
    return out;
  }

  // ------------------------------------------------------------------ helpers

  private static void writeDurable(final Path target, final byte[] bytes) throws IOException {
    try(var ch = java.nio.channels.FileChannel.open(target,
          java.nio.file.StandardOpenOption.CREATE_NEW,
          java.nio.file.StandardOpenOption.WRITE,
          java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      final ByteBuffer buf = ByteBuffer.wrap(bytes);
      while(buf.hasRemaining()) {
        ch.write(buf);
      }
      ch.force(true);
    }
  }

  private static void moveReplace(final Path source, final Path target) throws IOException {
    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  private static void deleteRecursively(final Path root) throws IOException {
    if(root == null || !Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    if(!Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS) || isReparseOrLink(root)) {
      Files.deleteIfExists(root);
      return;
    }
    try(Stream<Path> s = Files.list(root)) {
      for(final Path child : s.toList()) {
        deleteRecursively(child);
      }
    }
    Files.deleteIfExists(root);
  }

  private static void deleteRecursivelyQuietly(final Path root) {
    try {
      deleteRecursively(root);
    } catch(final IOException ignored) {
      // cleanup inside catch must preserve primary failure
    }
  }

  static String sha256(final byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean isFinite(final Matrix4f m) {
    return Float.isFinite(m.m00()) && Float.isFinite(m.m01()) && Float.isFinite(m.m02()) && Float.isFinite(m.m03())
      && Float.isFinite(m.m10()) && Float.isFinite(m.m11()) && Float.isFinite(m.m12()) && Float.isFinite(m.m13())
      && Float.isFinite(m.m20()) && Float.isFinite(m.m21()) && Float.isFinite(m.m22()) && Float.isFinite(m.m23())
      && Float.isFinite(m.m30()) && Float.isFinite(m.m31()) && Float.isFinite(m.m32()) && Float.isFinite(m.m33());
  }

  private static JsonArray floats(final float[] f) {
    final JsonArray a = new JsonArray();
    for(final float x : f) {
      a.add(x);
    }
    return a;
  }

  private static float[] readFloats(final JsonArray a) {
    final float[] f = new float[a.size()];
    for(int i = 0; i < f.length; i++) {
      f[i] = a.get(i).getAsFloat();
    }
    return f;
  }
}
