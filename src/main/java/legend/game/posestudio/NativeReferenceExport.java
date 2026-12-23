package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Locally generated Blender reference, using the project's native OBJ/MTL/PNG convention. */
final class NativeReferenceExport {
  static final String FORMAT = "hd-pose-studio-native-reference";
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

  private NativeReferenceExport() { }

  static Path export(final Path parent, final NativeResourceFiles files, final String name,
                     final NativeActorPreview.Locator locator, final NativeActors.Scene scene,
                     final NativeActorPreview.Reference reference, final List<NativeActorAnimations.Entry> inventory) throws IOException {
    final Path destination = parent.toRealPath();
    files.checkReferenceDestination(destination);
    NativeActorPreview.verifyFiles(files, locator.asset());
    final var asset = locator.asset();
    if(!asset.equals(reference.model().asset())) {
      throw new IOException("The preview does not belong to this native target.");
    }
    final var pose = reference.pose();
    if(pose != null && !StudioCharacterGlb.sha256(files.read(pose.name)).equals(pose.sha256)) {
      throw new IOException("The reference pose changed. Reopen the native model before exporting.");
    }
    final String label = name.replaceAll("[^A-Za-z0-9_-]+", "-").replaceAll("^-+|-+$", "");
    final String prefix = (label.isEmpty() ? "actor" : label.substring(0, Math.min(50, label.length()))) + "-native-reference";
    final Path staging = Files.createTempDirectory(destination, ".native-reference-");
    boolean published = false;
    try {
      final Map<NativeActorPreview.Material, String> materialNames = writeModel(staging, reference);
      final JsonObject manifest = new JsonObject();
      manifest.addProperty("format", FORMAT);
      manifest.addProperty("version", 1);
      manifest.addProperty("name", name);
      manifest.add("native_asset", GSON.toJsonTree(asset));
      if(scene != null) {
        manifest.add("scene", GSON.toJsonTree(scene));
      }
      manifest.addProperty("loaded_model_index", locator.loadedModelIndex());
      manifest.addProperty("native_id", locator.nativeId());
      manifest.addProperty("mesh_file", "model.obj");
      manifest.addProperty("axes", "OBJ uses (x, -y, -z). Animation transforms use native x, y, z with Y down.");
      manifest.addProperty("scale", "Native units retained. The export excludes live world placement and scene scale.");
      manifest.addProperty("part_relationships", "Standard TMD parts have native transforms relative to the model root. No skinning or anatomical hierarchy is inferred.");
      if(pose != null) {
        manifest.addProperty("reference_animation_source", pose.name);
        manifest.addProperty("reference_animation_sha256", pose.sha256);
        manifest.addProperty("reference_key", 0);
      } else {
        manifest.addProperty("reference_pose", reference.poseWarning());
      }
      final JsonArray materials = new JsonArray();
      for(final var entry : materialNames.entrySet()) {
        final JsonObject material = GSON.toJsonTree(entry.getKey()).getAsJsonObject();
        material.addProperty("obj_material", entry.getValue());
        if(entry.getKey().textured()) {
          material.addProperty("texture", entry.getValue() + ".png");
        }
        materials.add(material);
      }
      manifest.add("materials", materials);
      manifest.add("animations", writeAnimations(staging, files, inventory, asset.parts()));
      manifest.addProperty("limitations", "Base retail materials. PS1 blend modes, runtime lighting, texture animations, script-driven transforms and scene occlusion are not reproduced.");
      try(final BufferedWriter out = Files.newBufferedWriter(staging.resolve("manifest.json"))) {
        GSON.toJson(manifest, out);
      }
      final Path target = uniqueTarget(destination, prefix);
      try {
        Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
      } catch(final AtomicMoveNotSupportedException unsupported) {
        Files.move(staging, target);
      }
      published = true;
      return target;
    } finally {
      if(!published && staging.toAbsolutePath().normalize().getParent().equals(destination)) {
        try(final var members = Files.walk(staging)) {
          for(final Path file : members.sorted(Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(file);
          }
        }
      }
    }
  }

  private static Path uniqueTarget(final Path parent, final String prefix) throws IOException {
    for(int index = 0; index < 1000; index++) {
      final Path target = parent.resolve(index == 0 ? prefix : prefix + '-' + (index + 1));
      if(!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        return target;
      }
    }
    throw new IOException("Choose a different export folder.");
  }

  private static Map<NativeActorPreview.Material, String> writeModel(final Path root, final NativeActorPreview.Reference reference) throws IOException {
    final Map<NativeActorPreview.Material, String> materialNames = new LinkedHashMap<>();
    try(final BufferedWriter obj = Files.newBufferedWriter(root.resolve("model.obj"));
        final BufferedWriter mtl = Files.newBufferedWriter(root.resolve("model.mtl"))) {
      obj.write("# Native reference in retail units\nmtllib model.mtl\n");
      int vertex = 0;
      for(final var part : reference.model().parts()) {
        obj.write("o part_%02d\n".formatted(part.index()));
        final short[] pose = reference.pose() == null ? new short[6] : reference.pose().poses[0][part.index()];
        final double[] rotation = StudioNativeReference.rotation(pose[0], pose[1], pose[2]);
        for(final var batch : part.batches()) {
          final var material = batch.material();
          String id = materialNames.get(material);
          if(id == null) {
            id = "material-%03d".formatted(materialNames.size());
            materialNames.put(material, id);
            writeMaterial(root, mtl, id, material, reference.model().textures().get(material));
          }
          obj.write("usemtl " + id + '\n');
          for(final var triangle : batch.triangles()) {
            for(final var point : List.of(triangle.a(), triangle.b(), triangle.c())) {
              final double x = rotation[0] * point.x() + rotation[1] * point.y() + rotation[2] * point.z() + pose[3];
              final double y = rotation[3] * point.x() + rotation[4] * point.y() + rotation[5] * point.z() + pose[4];
              final double z = rotation[6] * point.x() + rotation[7] * point.y() + rotation[8] * point.z() + pose[5];
              obj.write("v " + x + ' ' + -y + ' ' + -z + '\n');
              obj.write("vt " + point.u() + ' ' + (1 - point.v()) + '\n');
            }
            obj.write("f " + (vertex + 1) + '/' + (vertex + 1) + ' ' + (vertex + 2) + '/' + (vertex + 2) + ' ' + (vertex + 3) + '/' + (vertex + 3) + '\n');
            vertex += 3;
          }
        }
      }
    }
    return materialNames;
  }

  private static void writeMaterial(final Path folder, final BufferedWriter mtl, final String id, final NativeActorPreview.Material material,
                                    final NativeActorPreview.Texture texture) throws IOException {
    final int rgb = material.colour();
    mtl.write("newmtl " + id + '\n');
    mtl.write("Kd " + (rgb >>> 16 & 255) / 255.0 + ' ' + (rgb >>> 8 & 255) / 255.0 + ' ' + (rgb & 255) / 255.0 + '\n');
    if(texture == null) {
      mtl.write("d " + (material.translucent() ? "0.5\n" : "1\n"));
    } else {
      final var image = new BufferedImage(texture.width(), texture.height(), BufferedImage.TYPE_INT_ARGB);
      image.setRGB(0, 0, texture.width(), texture.height(), texture.argb(), 0, texture.width());
      if(!ImageIO.write(image, "PNG", folder.resolve(id + ".png").toFile())) {
        throw new IOException("No PNG writer is available.");
      }
      mtl.write("map_Kd " + id + ".png\n");
    }
    mtl.newLine();
  }

  private static JsonArray writeAnimations(final Path folder, final NativeResourceFiles files, final List<NativeActorAnimations.Entry> inventory,
                                           final int parts) throws IOException {
    final JsonArray result = new JsonArray();
    final Path animations = Files.createDirectory(folder.resolve("animations"));
    int index = 0;
    for(final var entry : inventory) {
      if(Thread.currentThread().isInterrupted()) {
        throw new IOException("Native reference export cancelled.");
      }
      final JsonObject item = GSON.toJsonTree(entry).getAsJsonObject();
      if(entry.supported()) {
        final var clip = NativeActorAnimations.load(files, entry, parts);
        final String filename = "animation-%03d.json".formatted(index++);
        final String fingerprint = NativeActorAnimations.fingerprint(clip);
        item.addProperty("transform_fingerprint", fingerprint);
        item.addProperty("file", "animations/" + filename);
        writeSequence(animations.resolve(filename), entry, clip, fingerprint);
      }
      result.add(item);
    }
    return result;
  }

  private static void writeSequence(final Path file, final NativeActorAnimations.Entry entry, final StudioNativeReference.NativeClip clip,
                                    final String fingerprint) throws IOException {
    try(final var out = GSON.newJsonWriter(Files.newBufferedWriter(file))) {
      out.beginObject();
      out.name("format").value("hd-pose-studio-native-part-animation");
      out.name("version").value(1);
      out.name("source").value(entry.source());
      out.name("source_sha256").value(clip.sha256);
      out.name("transform_fingerprint").value(fingerprint);
      out.name("part_count").value(clip.partCount);
      out.name("total_frames").value(clip.totalFrames);
      out.name("fps").value(NativeActorAnimations.KEYS_PER_SECOND);
      out.name("native_ticks_per_second").value(NativeActorAnimations.TICKS_PER_SECOND);
      out.name("native_ticks_per_key").value(NativeActorAnimations.TICKS_PER_KEY);
      out.name("rotation_units").value("1/4096 turn. Apply Rz * Ry * Rx.");
      out.name("translation_units").value("native units");
      out.name("keyframes").beginArray();
      for(int key = 0; key < clip.keyCount(); key++) {
        out.beginObject();
        out.name("index").value(key);
        out.name("time_s").value(key / NativeActorAnimations.KEYS_PER_SECOND);
        out.name("parts").beginArray();
        for(final short[] part : clip.poses[key]) {
          out.beginObject();
          out.name("rotation").beginArray().value(part[0]).value(part[1]).value(part[2]).endArray();
          out.name("translation").beginArray().value(part[3]).value(part[4]).value(part[5]).endArray();
          out.endObject();
        }
        out.endArray().endObject();
      }
      out.endArray().endObject();
    }
  }
}
