package legend.game.posestudio;

import legend.core.gpu.Bpp;
import legend.core.gpu.VramTextureLoader;
import legend.game.tim.Tim;
import legend.game.tmd.TmdCpuMesh;
import legend.game.tmd.TmdHeader;
import legend.game.tmd.TmdObjLoaderMesh;
import legend.game.tmd.TmdPart;
import legend.game.unpacker.FileData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static legend.game.tmd.TmdCpuMesh.*;

/** Decoded retail mesh data. JavaFX objects are created separately on its application thread. */
final class NativeActorPreview {
  record Material(int page, int clut, boolean translucent, int colour) {
    boolean textured() { return this.page >= 0; }
  }
  record Texture(int width, int height, int[] argb) { }
  record Corner(float x, float y, float z, float nx, float ny, float nz, float u, float v) { }
  record Triangle(Corner a, Corner b, Corner c) { }
  record Batch(Material material, List<Triangle> triangles) { }
  record Part(int index, boolean backfaceCulling, List<Batch> batches) { }
  record Model(NativeActors.Asset asset, List<Part> parts, Map<Material, Texture> textures) { }
  record Locator(NativeActors.Asset asset, int loadedModelIndex, int nativeId) {
    int firstAnimationMember() throws IOException {
      if(!"field".equals(this.asset.domain())) {
        return 0;
      }
      if(this.loadedModelIndex < 0 || this.loadedModelIndex > 127) {
        throw new IOException("The field animation group has no verified model index.");
      }
      return this.loadedModelIndex * 33 + 1;
    }
  }
  record Reference(Model model, StudioNativeReference.NativeClip pose, String poseWarning) { }
  private static final int MAX_PARTS = 128;
  private static final int MAX_TRIANGLES = 65_536;
  private static final int MAX_TEXTURE_PIXELS = 4 * 1024 * 1024;

  private NativeActorPreview() { }

  static String modelDirectory(final NativeActors.Asset asset) {
    final String path = asset.model().path();
    return path.substring(0, path.lastIndexOf('/'));
  }

  static Reference reference(final NativeResourceFiles files, final Model model, final Locator locator) {
    try {
      final String directory = modelDirectory(locator.asset());
      final int member = locator.firstAnimationMember();
      final String clip = files.member(directory, files.memberMap(directory), member);
      if(clip != null) {
        return new Reference(model, StudioNativeReference.readClip(clip, files.read(clip), locator.asset().parts()), "");
      }
    } catch(final IOException | IllegalArgumentException ex) {
      return new Reference(model, null, "Reference pose unavailable. " + ex.getMessage());
    }
    return new Reference(model, null, "Reference pose unavailable. Showing original part coordinates.");
  }

  static void verifyFiles(final NativeResourceFiles files, final NativeActors.Asset asset) throws IOException {
    verified(files, asset.model());
    if(asset.texture() != null) {
      verified(files, asset.texture());
    }
  }

  static Model load(final NativeResourceFiles files, final NativeActors.Asset asset) throws IOException {
    if(asset == null || !"retail".equals(asset.namespace()) || asset.model() == null) {
      throw new IOException("This model has no verified retail resource.");
    }
    final byte[] bytes = verified(files, asset.model());
    final TmdPart[] tables = modelTables(bytes);
    if(tables.length != asset.parts() || !layout(tables).equals(asset.partLayout())) {
      throw new IOException("The retail model's part layout does not match the discovered actor.");
    }
    return decode(files, asset, tables);
  }

  static NativeActors.Asset identify(final NativeResourceFiles files, final String domain, final String model,
                                    final String texture, final String variant) throws IOException {
    final byte[] bytes = files.read(model);
    final var source = new NativeActors.Source(model, StudioCharacterGlb.sha256(bytes));
    final var material = texture == null ? null : new NativeActors.Source(texture, StudioCharacterGlb.sha256(files.read(texture)));
    final var tables = modelTables(bytes);
    return new NativeActors.Asset("retail", domain, source, material, variant, layout(tables), tables.length);
  }

  private static TmdPart[] modelTables(final byte[] bytes) throws IOException {
    final FileData data = new FileData(bytes);
    try {
      final int offset = data.readInt(0);
      final int parts = data.readInt(Math.addExact(offset, 8));
      if(offset < 12 || parts <= 0 || parts > MAX_PARTS || (long)offset + 12 + parts * 28L > bytes.length) {
        throw new IOException("Invalid native model part table");
      }
      final FileData tmd = data.slice(offset);
      for(int part = 0; part < parts; part++) {
        final int table = 12 + part * 28;
        for(final int count : new int[] {4, 12, 20}) {
          final int entries = tmd.readInt(table + count);
          if(entries < 0 || entries > MAX_TRIANGLES) {
            throw new IOException("Invalid native model part size");
          }
        }
      }
      final FileData tableData = tmd.slice(Integer.BYTES);
      return TmdPart.readTables("Native reference", tableData, new TmdHeader(tableData), TmdPart::new, TmdPart[]::new);
    } catch(final RuntimeException ex) {
      throw new IOException("Unsupported or malformed native model", ex);
    }
  }

  private static Model decode(final NativeResourceFiles files, final NativeActors.Asset asset, final TmdPart[] tables) throws IOException {
    final List<Part> parts = new ArrayList<>();
    final Map<Material, Texture> textures = new LinkedHashMap<>();
    final Tim tim = asset.texture() == null ? null : new Tim(new FileData(verified(files, asset.texture())));
    int triangleCount = 0;
    int texturePixels = 0;
    try {
      for(int index = 0; index < tables.length; index++) {
        if(Thread.currentThread().isInterrupted()) {
          throw new IOException("Native preview was cancelled.");
        }
        final var cpu = TmdCpuMesh.decode(tables[index], 0, 0, 0);
        final Map<Material, List<Triangle>> batches = new LinkedHashMap<>();
        for(final TmdObjLoaderMesh mesh : meshes(cpu)) {
          for(int face = 0; face < mesh.indexOffset; face += 6) {
            if(++triangleCount > MAX_TRIANGLES) {
              throw new IOException("Native model exceeds the preview triangle budget.");
            }
            final int a = mesh.indices[face] * VERTEX_SIZE;
            final int b = mesh.indices[face + 2] * VERTEX_SIZE;
            final int c = mesh.indices[face + 4] * VERTEX_SIZE;
            final Material material = material(mesh.vertices, a, b, c);
            if(material.textured() && !textures.containsKey(material)) {
              final Texture texture = texture(tim, material);
              texturePixels = Math.addExact(texturePixels, texture.argb().length);
              if(texturePixels > MAX_TEXTURE_PIXELS) {
                throw new IOException("Native textures exceed the preview budget.");
              }
              textures.put(material, texture);
            }
            final Texture texture = textures.get(material);
            batches.computeIfAbsent(material, ignored -> new ArrayList<>()).add(
              new Triangle(corner(mesh.vertices, a, texture), corner(mesh.vertices, b, texture), corner(mesh.vertices, c, texture)));
          }
        }
        parts.add(new Part(index, cpu.backfaceCulling(), batches.entrySet().stream()
          .map(entry -> new Batch(entry.getKey(), List.copyOf(entry.getValue()))).toList()));
      }
    } catch(final RuntimeException ex) {
      throw new IOException("Unsupported or malformed native model materials", ex);
    }
    if(triangleCount == 0) {
      throw new IOException("The native model has no drawable geometry.");
    }
    return new Model(asset, List.copyOf(parts), Map.copyOf(textures));
  }

  private static List<TmdObjLoaderMesh> meshes(final TmdCpuMesh.Part cpu) {
    final var data = cpu.meshes();
    final List<TmdObjLoaderMesh> meshes = new ArrayList<>();
    if(data.opaque != null) {
      meshes.add(data.opaque);
    }
    if(data.untexturedTranslucent != null) {
      meshes.add(data.untexturedTranslucent);
    }
    meshes.addAll(List.of(data.translucent));
    return meshes;
  }

  private static Material material(final float[] data, final int a, final int b, final int c) {
    final int tpage = POS_SIZE + NORM_SIZE + UV_SIZE;
    final int colour = tpage + TPAGE_SIZE + CLUT_SIZE;
    final int flags = (int)data[a + colour + COLOUR_SIZE];
    final boolean translucent = (flags & TRANSLUCENT_FLAG) != 0;
    if((flags & TEXTURED_FLAG) != 0) {
      return new Material((int)data[a + tpage], (int)data[a + tpage + 1], translucent, 0xffffff);
    }
    final int r = channel(data, a, b, c, colour);
    final int g = channel(data, a, b, c, colour + 1);
    final int blue = channel(data, a, b, c, colour + 2);
    return new Material(-1, -1, translucent, r << 16 | g << 8 | blue);
  }

  private static int channel(final float[] data, final int a, final int b, final int c, final int channel) {
    return Math.clamp(Math.round((data[a + channel] + data[b + channel] + data[c + channel]) * 85), 0, 255);
  }

  private static Corner corner(final float[] data, final int base, final Texture texture) throws IOException {
    final int normal = base + POS_SIZE;
    final int uv = normal + NORM_SIZE;
    final float u = data[uv];
    final float v = data[uv + 1];
    if(texture != null && (u < 0 || v < 0 || u >= texture.width() || v >= texture.height())) {
      throw new IOException("Native texture coordinates refer outside the resolved TIM page.");
    }
    return new Corner(data[base], data[base + 1], data[base + 2], data[normal], data[normal + 1], data[normal + 2],
      texture == null ? 0 : (u + 0.5f) / texture.width(), texture == null ? 0 : (v + 0.5f) / texture.height());
  }

  private static Texture texture(final Tim tim, final Material material) throws IOException {
    if(tim == null) {
      throw new IOException("The retail texture for this model is unavailable.");
    }
    final var rect = tim.getImageRect();
    final Bpp bpp = tim.getBpp();
    final int width = rect.w * bpp.widthDivisor;
    final int height = rect.h;
    if(bpp == Bpp.BITS_24 || width <= 0 || width > 1024 || height <= 0 || height > 512
      || ((material.page() >>> 7) & 3) != bpp.ordinal()) {
      throw new IOException("Unsupported native TIM page or pixel format.");
    }
    final var paletteBounds = tim.hasClut() ? tim.getClutRect() : null;
    if(paletteBounds != null && (paletteBounds.w <= 0 || paletteBounds.w > 1024 || paletteBounds.h <= 0 || paletteBounds.h > 512)) {
      throw new IOException("Invalid native TIM palette size.");
    }
    final var decoded = VramTextureLoader.textureFromTim(tim);
    final var palette = paletteBounds == null ? null : VramTextureLoader.palettesFromTim(tim);
    final int row = (material.clut() >>> 6) & 15;
    final int column = (material.clut() & 3) * 16;
    if(palette != null && (row >= palette.length || column + (bpp == Bpp.BITS_4 ? 16 : 256) > paletteBounds.w)) {
      throw new IOException("Native material CLUT is outside the resolved TIM.");
    }
    final int[] colours = new int[width * height];
    for(int y = 0; y < height; y++) {
      for(int x = 0; x < width; x++) {
        final int pixel = decoded.getPixel(x, y);
        final int abgr = palette == null ? pixel : palette[row].getPixel(column + pixel, 0);
        final int alpha = abgr == 0 ? 0 : material.translucent() && (abgr >>> 24) != 0 ? 128 : 255;
        colours[y * width + x] = alpha << 24 | (abgr & 0xff) << 16 | (abgr & 0xff00) | (abgr >>> 16 & 0xff);
      }
    }
    return new Texture(width, height, colours);
  }

  private static byte[] verified(final NativeResourceFiles files, final NativeActors.Source source) throws IOException {
    final byte[] bytes = files.read(source.path());
    if(!StudioCharacterGlb.sha256(bytes).equals(source.sha256())) {
      throw new IOException("Local retail data does not match " + source.path());
    }
    return bytes;
  }

  private static String layout(final TmdPart[] tables) {
    try {
      final var hash = MessageDigest.getInstance("SHA-256");
      final ByteBuffer values = ByteBuffer.allocate(16);
      hash.update(values.putInt(tables.length).array(), 0, Integer.BYTES);
      for(final var table : tables) {
        values.clear();
        values.putInt(table.n_vert_04).putInt(table.n_normal_0c).putInt(table.n_primitive_14).putInt(table.scale_18);
        hash.update(values.array());
      }
      return HexFormat.of().formatHex(hash.digest());
    } catch(final NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
