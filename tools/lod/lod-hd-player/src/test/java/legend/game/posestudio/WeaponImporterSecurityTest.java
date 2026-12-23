package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TD-B1 WP3 security and crash-safety regression tests for {@link StudioWeaponImporter} ({@code TD-A-008}, {@code TD-A-009}).
 * All tests use self-contained synthetic GLBs and temporary workspaces without external workspace inputs.
 */
class WeaponImporterSecurityTest {
  @Test
  void rejectsOversizedEmbeddedPngTexture(@TempDir final Path tmp) throws Exception {
    final byte[] hugePngHeader = minimalPngHeader(8192, 8192);
    final Path glb = tmp.resolve("oversized-png.glb");
    Files.write(glb, minimalWeaponGlb(hugePngHeader, "image/png"));

    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertFalse(loaded.ok(), "oversized 8192x8192 PNG texture must be rejected");
    final String diag = loaded.diagnostics();
    assertTrue(diag.contains("8192x8192") && diag.contains("exceed the limit"), diag);
  }

  @Test
  void rejectsOversizedEmbeddedJpegTexture(@TempDir final Path tmp) throws Exception {
    final byte[] hugeJpegHeader = minimalJpegHeader(5000, 5000);
    final Path glb = tmp.resolve("oversized-jpeg.glb");
    Files.write(glb, minimalWeaponGlb(hugeJpegHeader, "image/jpeg"));

    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertFalse(loaded.ok(), "oversized 5000x5000 JPEG texture must be rejected before full decode");
    final String diag = loaded.diagnostics();
    assertTrue(diag.contains("5000x5000") && diag.contains("exceed the limit"), diag);
  }

  @Test
  void rejectsEngineAndProtectedOutputRoots(@TempDir final Path tmp) {
    assertThrows(IOException.class, () -> StudioWeaponImporter.checkOutputRoot(tmp.resolve("engine/custom-weapons")));
    assertThrows(IOException.class, () -> StudioWeaponImporter.checkOutputRoot(tmp.resolve("AI_Models/custom-weapons")));
    assertThrows(IOException.class, () -> StudioWeaponImporter.checkOutputRoot(tmp.resolve("Severed_Chains_Windows/custom-weapons")));
  }

  @Test
  @org.junit.jupiter.api.Tag("filesystem-junction")
  void rejectsJunctionIntoProtectedOutputRoot(@TempDir final Path tmp) throws Exception {
    final Path engineTarget = tmp.resolve("engine/protected-target");
    Files.createDirectories(engineTarget);
    final Path junctionAlias = tmp.resolve("safe-looking-alias");
    createDirectoryJunction(junctionAlias, engineTarget);

    final IOException direct = assertThrows(IOException.class, () -> StudioWeaponImporter.checkOutputRoot(junctionAlias));
    assertTrue(direct.getMessage().contains("production folders"), direct.getMessage());
    final IOException nested = assertThrows(IOException.class, () -> StudioWeaponImporter.checkOutputRoot(junctionAlias.resolve("nested/import-root")));
    assertTrue(nested.getMessage().contains("production folders"), nested.getMessage());
  }

  @Test
  @org.junit.jupiter.api.Tag("filesystem-junction")
  void rejectsSourceJunctionOnOpen(@TempDir final Path tmp) throws Exception {
    final Path glb = writeValidWeaponGlb(tmp.resolve("sword.glb"));
    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertTrue(loaded.ok(), loaded.diagnostics());

    final Path root = tmp.resolve("imports");
    final StudioWeaponImporter.Imported imp1 = StudioWeaponImporter.createNew(root, loaded, defaultPlacement());
    final Path externalSourceDir = tmp.resolve("external-source");
    Files.createDirectories(externalSourceDir);
    final Path movedCopy = externalSourceDir.resolve(imp1.sourceCopy.getFileName());
    Files.move(imp1.sourceCopy, movedCopy);
    deleteDirectoryQuietly(imp1.dir.resolve("source"));
    createDirectoryJunction(imp1.dir.resolve("source"), externalSourceDir);

    final IOException junctionErr = assertThrows(IOException.class, () -> StudioWeaponImporter.open(imp1.dir));
    assertTrue(junctionErr.getMessage().contains("junction") || junctionErr.getMessage().contains("Symlinks"), junctionErr.getMessage());
  }

  @Test
  void rejectsSourceTraversalOnOpen(@TempDir final Path tmp) throws Exception {
    final Path glb = writeValidWeaponGlb(tmp.resolve("sword.glb"));
    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertTrue(loaded.ok(), loaded.diagnostics());

    final Path root = tmp.resolve("imports");
    final StudioWeaponImporter.Imported imp2 = StudioWeaponImporter.createNew(root, loaded, defaultPlacement());
    final Path escapeTarget = root.resolve("escape.glb");
    Files.copy(glb, escapeTarget);
    final Path jsonFile = imp2.dir.resolve("import.json");
    final JsonObject manifest = JsonParser.parseString(Files.readString(jsonFile)).getAsJsonObject();
    manifest.getAsJsonObject("source").addProperty("copy", "../escape.glb");
    Files.writeString(jsonFile, manifest.toString() + "\n");

    final IOException traversalErr = assertThrows(IOException.class, () -> StudioWeaponImporter.open(imp2.dir));
    assertTrue(traversalErr.getMessage().contains("traversal"), traversalErr.getMessage());
  }

  @Test
  void interruptedUpdateRollsBackAndPreservesPreviousImport(@TempDir final Path tmp) throws Exception {
    final Path glb = writeValidWeaponGlb(tmp.resolve("lance.glb"));
    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertTrue(loaded.ok(), loaded.diagnostics());

    final Path root = tmp.resolve("imports");
    final StudioWeaponImporter.Placement placementA = defaultPlacement();
    final StudioWeaponImporter.Placement placementB = placementA.withGrip(0.65f);
    final StudioWeaponImporter.Imported impA = StudioWeaponImporter.createNew(root, loaded, placementA);

    StudioWeaponImporter.beforePublishCommitHook = () -> {
      throw new IllegalStateException("simulated mid-publish crash before import.json commit");
    };
    try {
      final IllegalStateException boom = assertThrows(IllegalStateException.class,
        () -> StudioWeaponImporter.update(impA, loaded, placementB));
      assertTrue(boom.getMessage().contains("simulated mid-publish crash"));
    } finally {
      StudioWeaponImporter.beforePublishCommitHook = null;
    }

    final StudioWeaponImporter.Imported reopened = StudioWeaponImporter.open(impA.dir);
    assertEquals(impA.baked.manifestSha256, reopened.baked.manifestSha256, "rollback must restore previous weapon manifest");
    assertEquals(placementA.gripFraction(), reopened.placement.gripFraction(), 1e-6f);
    assertTrue(Files.notExists(impA.dir.resolve("weapon.staging")), "staging folder cleaned up after rollback");
    assertTrue(Files.notExists(impA.dir.resolve("weapon.bak")), "backup folder cleaned up after rollback");
    assertTrue(Files.notExists(impA.dir.resolve("import.json.staging")), "import.json.staging cleaned up after rollback");
  }

  @Test
  void retryRestoresCommittedBackupBeforeAttemptingAnotherUpdate(@TempDir final Path tmp) throws Exception {
    final Path glb = writeValidWeaponGlb(tmp.resolve("lance.glb"));
    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertTrue(loaded.ok(), loaded.diagnostics());
    final Path root = tmp.resolve("imports");
    final var original = StudioWeaponImporter.createNew(root, loaded, defaultPlacement());
    final var prepared = StudioWeaponImporter.createNew(root, loaded, defaultPlacement().withGrip(0.65f));
    Files.move(original.weaponDir, original.dir.resolve("weapon.bak"));
    Files.move(prepared.weaponDir, original.weaponDir);

    StudioWeaponImporter.beforePublishCommitHook = () -> {
      throw new IllegalStateException("retry interrupted before commit");
    };
    try {
      assertThrows(IllegalStateException.class,
        () -> StudioWeaponImporter.update(original, loaded, defaultPlacement().withGrip(0.8f)));
    } finally {
      StudioWeaponImporter.beforePublishCommitHook = null;
    }

    final var reopened = StudioWeaponImporter.open(original.dir);
    assertEquals(original.baked.manifestSha256, reopened.baked.manifestSha256);
    assertEquals(original.placement.gripFraction(), reopened.placement.gripFraction());
    assertTrue(Files.notExists(original.dir.resolve("weapon.bak")));
  }

  @Test
  void rejectsChangedWeaponPayloadEvenWithTheOriginalManifest(@TempDir final Path tmp) throws Exception {
    final Path glb = writeValidWeaponGlb(tmp.resolve("spear.glb"));
    final StudioWeaponImporter.Loaded loaded = StudioWeaponImporter.load(glb);
    assertTrue(loaded.ok(), loaded.diagnostics());
    final var imported = StudioWeaponImporter.createNew(tmp.resolve("imports"), loaded, defaultPlacement());
    Files.writeString(imported.weaponDir.resolve("attach.json"), "{}");

    final IOException changed = assertThrows(IOException.class, () -> StudioWeaponImporter.open(imported.dir));
    assertTrue(changed.getMessage().contains("attach.json"), changed.getMessage());
  }

  static StudioWeaponImporter.Placement defaultPlacement() {
    return new StudioWeaponImporter.Placement(
      1.0f,
      new float[] {0f, 0f, 0f},
      new float[] {0f, 0f, 0f},
      0.2f,
      StudioWeaponImporter.Axis.POS_Y,
      "RightHand",
      "albert",
      new float[] {0f, 0f, 0f},
      new float[] {0f, 0f, 0f}
    );
  }

  static Path writeValidWeaponGlb(final Path target) throws Exception {
    final BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
    img.setRGB(0, 0, 0xFFCC4422);
    img.setRGB(1, 0, 0xFFAA3322);
    img.setRGB(0, 1, 0xFF992211);
    img.setRGB(1, 1, 0xFFEEEEEE);
    final ByteArrayOutputStream baos = new ByteArrayOutputStream();
    assertTrue(ImageIO.write(img, "png", baos));
    Files.write(target, minimalWeaponGlb(baos.toByteArray(), "image/png"));
    return target;
  }

  static byte[] minimalWeaponGlb(final byte[] textureBytes, final String mimeType) throws IOException {
    final ByteArrayOutputStream bin = new ByteArrayOutputStream();
    final JsonArray views = new JsonArray();
    final JsonArray accessors = new JsonArray();

    final float[] positions = {
      0f, 0f, 0f,
      0.04f, 0f, 0f,
      0f, 0.55f, 0f,
      0f, 0f, 0.03f
    };
    final float[] normals = {
      0f, 0f, 1f,
      0f, 0f, 1f,
      0f, 0f, 1f,
      0f, 1f, 0f
    };
    final float[] uvs = {0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f};
    final short[] indices = {0, 1, 2, 0, 1, 3};

    addAccessor(bin, views, accessors, floats(positions), 34962, 5126, 4, "VEC3",
      new float[] {0f, 0f, 0f}, new float[] {0.04f, 0.55f, 0.03f});
    addAccessor(bin, views, accessors, floats(normals), 34962, 5126, 4, "VEC3", null, null);
    addAccessor(bin, views, accessors, floats(uvs), 34962, 5126, 4, "VEC2", null, null);
    addAccessor(bin, views, accessors, shorts(indices), 34963, 5123, 6, "SCALAR", null, null);

    final int texOff = bin.size();
    bin.write(textureBytes);
    pad4(bin);
    final JsonObject texView = new JsonObject();
    texView.addProperty("buffer", 0);
    texView.addProperty("byteOffset", texOff);
    texView.addProperty("byteLength", textureBytes.length);
    final int texViewIdx = views.size();
    views.add(texView);

    final JsonObject root = new JsonObject();
    final JsonObject asset = new JsonObject();
    asset.addProperty("version", "2.0");
    root.add("asset", asset);
    root.addProperty("scene", 0);

    final JsonArray scenes = new JsonArray();
    final JsonObject scene = new JsonObject();
    final JsonArray sceneNodes = new JsonArray();
    sceneNodes.add(0);
    scene.add("nodes", sceneNodes);
    scenes.add(scene);
    root.add("scenes", scenes);

    final JsonArray nodes = new JsonArray();
    final JsonObject node = new JsonObject();
    node.addProperty("name", "weapon");
    node.addProperty("mesh", 0);
    nodes.add(node);
    root.add("nodes", nodes);

    final JsonObject attrs = new JsonObject();
    attrs.addProperty("POSITION", 0);
    attrs.addProperty("NORMAL", 1);
    attrs.addProperty("TEXCOORD_0", 2);
    final JsonObject prim = new JsonObject();
    prim.add("attributes", attrs);
    prim.addProperty("indices", 3);
    prim.addProperty("material", 0);
    prim.addProperty("mode", 4);
    final JsonArray prims = new JsonArray();
    prims.add(prim);
    final JsonObject mesh = new JsonObject();
    mesh.add("primitives", prims);
    final JsonArray meshes = new JsonArray();
    meshes.add(mesh);
    root.add("meshes", meshes);

    final JsonObject baseColorTex = new JsonObject();
    baseColorTex.addProperty("index", 0);
    final JsonObject pbr = new JsonObject();
    pbr.add("baseColorTexture", baseColorTex);
    final JsonObject mat = new JsonObject();
    mat.add("pbrMetallicRoughness", pbr);
    final JsonArray materials = new JsonArray();
    materials.add(mat);
    root.add("materials", materials);

    final JsonObject tex = new JsonObject();
    tex.addProperty("source", 0);
    final JsonArray textures = new JsonArray();
    textures.add(tex);
    root.add("textures", textures);

    final JsonObject img = new JsonObject();
    img.addProperty("bufferView", texViewIdx);
    img.addProperty("mimeType", mimeType);
    final JsonArray images = new JsonArray();
    images.add(img);
    root.add("images", images);

    root.add("accessors", accessors);
    root.add("bufferViews", views);
    final JsonObject buf = new JsonObject();
    buf.addProperty("byteLength", bin.size());
    final JsonArray buffers = new JsonArray();
    buffers.add(buf);
    root.add("buffers", buffers);

    final byte[] json = root.toString().getBytes(StandardCharsets.UTF_8);
    final int jpad = (4 - json.length % 4) % 4;
    final byte[] jsonPadded = Arrays.copyOf(json, json.length + jpad);
    Arrays.fill(jsonPadded, json.length, jsonPadded.length, (byte)' ');
    final byte[] bytes = bin.toByteArray();
    final int total = 12 + 8 + jsonPadded.length + 8 + bytes.length;
    final ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
    out.putInt(0x46546C67).putInt(2).putInt(total);
    out.putInt(jsonPadded.length).putInt(0x4E4F534A).put(jsonPadded);
    out.putInt(bytes.length).putInt(0x004E4942).put(bytes);
    return out.array();
  }

  private static void addAccessor(final ByteArrayOutputStream bin, final JsonArray views, final JsonArray accessors, final byte[] data,
                                  final int target, final int componentType, final int count, final String type,
                                  final float[] min, final float[] max) throws IOException {
    final int off = bin.size();
    bin.write(data);
    pad4(bin);
    final JsonObject v = new JsonObject();
    v.addProperty("buffer", 0);
    v.addProperty("byteOffset", off);
    v.addProperty("byteLength", data.length);
    v.addProperty("target", target);
    final int viewIdx = views.size();
    views.add(v);

    final JsonObject a = new JsonObject();
    a.addProperty("bufferView", viewIdx);
    a.addProperty("componentType", componentType);
    a.addProperty("count", count);
    a.addProperty("type", type);
    if(min != null && max != null) {
      final JsonArray mi = new JsonArray();
      final JsonArray ma = new JsonArray();
      for(final float f : min) mi.add(f);
      for(final float f : max) ma.add(f);
      a.add("min", mi);
      a.add("max", ma);
    }
    accessors.add(a);
  }

  private static byte[] minimalPngHeader(final int width, final int height) throws IOException {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte)0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    final ByteBuffer ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
    ihdr.putInt(width).putInt(height).put((byte)8).put((byte)6).put((byte)0).put((byte)0).put((byte)0);
    writePngChunk(out, "IHDR", ihdr.array());
    writePngChunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  private static void writePngChunk(final ByteArrayOutputStream out, final String type, final byte[] data) throws IOException {
    final byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
    final ByteBuffer len = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.length);
    out.write(len.array());
    out.write(typeBytes);
    out.write(data);
    final CRC32 crc = new CRC32();
    crc.update(typeBytes);
    crc.update(data);
    final ByteBuffer crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((int)crc.getValue());
    out.write(crcBuf.array());
  }

  private static byte[] minimalJpegHeader(final int width, final int height) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    // SOI
    out.write(0xFF);
    out.write(0xD8);
    // APP0 JFIF
    out.write(0xFF);
    out.write(0xE0);
    out.write(0x00);
    out.write(0x10);
    out.writeBytes(new byte[] {'J', 'F', 'I', 'F', 0x00, 1, 1, 0, 0, 1, 0, 1, 0, 0});
    // SOF0 with declared dimensions
    out.write(0xFF);
    out.write(0xC0);
    out.write(0x00);
    out.write(0x11);
    out.write(0x08);
    out.write((height >> 8) & 0xFF);
    out.write(height & 0xFF);
    out.write((width >> 8) & 0xFF);
    out.write(width & 0xFF);
    out.write(0x03);
    out.writeBytes(new byte[] {1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0});
    // EOI
    out.write(0xFF);
    out.write(0xD9);
    return out.toByteArray();
  }

  private static void createDirectoryJunction(final Path link, final Path target) throws Exception {
    final Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
      .redirectErrorStream(true)
      .start();
    final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    final int code = p.waitFor();
    assertEquals(0, code, "mklink /J failed: " + out);
  }

  private static void deleteDirectoryQuietly(final Path dir) throws IOException {
    if(Files.isDirectory(dir)) {
      try(var s = Files.list(dir)) {
        for(final Path child : s.toList()) {
          deleteDirectoryQuietly(child);
        }
      }
    }
    Files.deleteIfExists(dir);
  }

  private static byte[] floats(final float[] f) {
    final ByteBuffer b = ByteBuffer.allocate(f.length * 4).order(ByteOrder.LITTLE_ENDIAN);
    for(final float x : f) b.putFloat(x);
    return b.array();
  }

  private static byte[] shorts(final short[] s) {
    final ByteBuffer b = ByteBuffer.allocate(s.length * 2).order(ByteOrder.LITTLE_ENDIAN);
    for(final short x : s) b.putShort(x);
    return b.array();
  }

  private static void pad4(final ByteArrayOutputStream o) {
    while(o.size() % 4 != 0) o.write(0);
  }
}
