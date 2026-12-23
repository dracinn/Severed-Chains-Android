package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** TD-B2 WP3B, hermetic: a character intake is only read or written inside the folder that was named, whatever its metadata says. */
class TdB2IntakeSecurityTest {
  private static final byte[] GLB = "not a real model: opening an intake only verifies the stored bytes".getBytes(StandardCharsets.UTF_8);

  /** The smallest intake {@link StudioCharacterIntake#open} accepts. */
  private static Path intake(final Path dir) throws IOException {
    Files.createDirectories(dir.resolve("source"));
    Files.write(dir.resolve("source").resolve("model.glb"), GLB);
    Files.writeString(dir.resolve(StudioCharacterIntake.IMPORT_JSON), """
      {"format":"%s","version":%d,"asset_id":"imported-character-model","display_name":"model","created_utc":"2026-12-06T00:00:00Z","runtime_ready":false,"game_integration":false,
       "source":{"file_name":"model.glb","sha256":"%s","bytes":%d},"native_profile":{"id":"dart","identity":"x"}}
      """.formatted(StudioCharacterIntake.FORMAT, StudioCharacterIntake.VERSION, StudioCharacterGlb.sha256(GLB), GLB.length));
    Files.writeString(dir.resolve(StudioCharacterIntake.MAPPING_JSON), "{\"rest_pose\":{\"pose_class\":\"T\"},\"joints\":[],\"resolutions\":{\"assigned_roles\":{},\"confirmed\":[]}}");
    Files.writeString(dir.resolve(StudioCharacterIntake.VALIDATION_JSON), "{\"issues\":[]}");
    return dir;
  }

  private static void edit(final Path dir, final String file, final Consumer<JsonObject> change) throws IOException {
    final JsonObject o = JsonParser.parseString(Files.readString(dir.resolve(file))).getAsJsonObject();
    change.accept(o);
    Files.writeString(dir.resolve(file), o.toString());
  }

  private static void refused(final Path dir, final String why) {
    assertThrows(IOException.class, () -> StudioCharacterIntake.open(dir), why);
  }

  @Test
  void theMinimalIntakeOpens(@TempDir final Path tmp) throws IOException {
    final var in = StudioCharacterIntake.open(intake(tmp.resolve("a")));
    assertEquals("model.glb", in.sourceFileName);
    assertEquals(tmp.resolve("a").resolve("source").resolve("model.glb"), in.sourceCopy());
  }

  @Test
  void emptyCurrentAndMissingFoldersAreRefused(@TempDir final Path tmp) {
    // (a blank-only name cannot even be a Windows path)
    for(final Path path : new Path[] {null, Path.of(""), Path.of("."), tmp.resolve("missing"), tmp.getRoot()}) {
      refused(path, String.valueOf(path));
    }
    assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(null));
    assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(Path.of("")));
    assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(Path.of(".")));
  }

  @Test
  void aRecordedSourceNameCanOnlyBeAFileName(@TempDir final Path tmp) throws IOException {
    final Path outside = tmp.resolve("outside.glb");
    Files.write(outside, GLB);
    final List<String> names = List.of("", " ", ".", "..", "../outside.glb", "..\\outside.glb", "../../outside.glb", "sub/model.glb", "sub\\model.glb", "model.glb/", "model.glb.", "model.glb ",
      "C:model.glb", "model.glb:stream", outside.toString(), outside.toString().replace('\\', '/'), "\\\\server\\share\\model.glb", "/model.glb", "model\0.glb", "*.glb");
    int i = 0;
    for(final String name : names) {
      final Path dir = intake(tmp.resolve("n" + i++));
      edit(dir, StudioCharacterIntake.IMPORT_JSON, o -> o.getAsJsonObject("source").addProperty("file_name", name));
      refused(dir, "source name " + name);
    }
    for(final String id : List.of("", "..", "../x", "a/b", "C:\\x")) {
      final Path dir = intake(tmp.resolve("n" + i++));
      edit(dir, StudioCharacterIntake.IMPORT_JSON, o -> o.addProperty("asset_id", id));
      refused(dir, "asset id " + id);
    }
  }

  @Test
  void malformedOrIncompatibleMetadataIsAnOrdinaryRefusal(@TempDir final Path tmp) throws IOException {
    int i = 0;
    for(final String file : List.of(StudioCharacterIntake.IMPORT_JSON, StudioCharacterIntake.MAPPING_JSON, StudioCharacterIntake.VALIDATION_JSON)) {
      for(final String content : List.of("", "{", "[]", "null", "{}", "7")) {
        final Path dir = intake(tmp.resolve("m" + i++));
        Files.writeString(dir.resolve(file), content);
        refused(dir, file + " = " + content);
      }
      final Path gone = intake(tmp.resolve("m" + i++));
      Files.delete(gone.resolve(file));
      refused(gone, file + " missing");
    }
    final List<Consumer<JsonObject>> changes = List.of(
      o -> o.addProperty("version", 99),
      o -> o.addProperty("version", "one"),
      o -> o.addProperty("format", "something-else"),
      o -> o.remove("source"),
      o -> o.addProperty("source", "model.glb"),
      o -> o.getAsJsonObject("source").addProperty("sha256", "0".repeat(64)),
      o -> o.getAsJsonObject("source").addProperty("bytes", 1),
      o -> o.remove("native_profile"));
    for(final Consumer<JsonObject> change : changes) {
      final Path dir = intake(tmp.resolve("m" + i++));
      edit(dir, StudioCharacterIntake.IMPORT_JSON, change);
      refused(dir, "import change " + i);
    }
    final Path roles = intake(tmp.resolve("m" + i++));
    edit(roles, StudioCharacterIntake.MAPPING_JSON, o -> o.getAsJsonObject("resolutions").getAsJsonObject("assigned_roles").addProperty("not-a-number", 1));
    refused(roles, "mapping roles");
    final Path swapped = intake(tmp.resolve("m" + i++));
    Files.write(swapped.resolve("source").resolve("model.glb"), new byte[GLB.length]);
    refused(swapped, "another model with the same size");
  }

  @Test
  void productionFoldersAreNeverAnOutput(@TempDir final Path tmp) {
    for(final Path path : List.of(tmp.resolve("engine").resolve("x"), tmp.resolve("AI_Models"), tmp.resolve("Severed_Chains_Windows").resolve("mods"),
      tmp.resolve("allowed").resolve("..").resolve("engine"))) {
      assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(path), path.toString());
    }
    assertDoesNotThrow(() -> StudioCharacterIntake.checkOutputRoot(tmp.resolve("imported-characters")));
  }

  @Test
  @Tag("filesystem-junction")
  void junctionsAreNotFollowedIntoOrOutOfAnIntake(@TempDir final Path tmp) throws Exception {
    final Path real = intake(tmp.resolve("real"));
    final Path linked = tmp.resolve("linked");
    junction(linked, real);
    try {
      refused(linked, "the intake folder itself is a junction");
      assertThrows(IOException.class, () -> StudioCharacterIntake.withCalibration(linked, target -> null), "nor is it written through");
      assertFalse(Files.exists(real.resolve(".calibrated.publish-lock")));
    } finally {
      Files.delete(linked);
    }

    final Path sourced = intake(tmp.resolve("sourced"));
    final Path elsewhere = tmp.resolve("elsewhere");
    Files.createDirectories(elsewhere);
    Files.move(sourced.resolve("source").resolve("model.glb"), elsewhere.resolve("model.glb"));
    Files.delete(sourced.resolve("source"));
    junction(sourced.resolve("source"), elsewhere);
    try {
      refused(sourced, "the source folder leads outside the intake");
    } finally {
      Files.delete(sourced.resolve("source"));
    }

    // a folder above the intake may be redirected, for reading
    final Path parent = tmp.resolve("parent");
    intake(parent.resolve("in"));
    final Path alias = tmp.resolve("alias");
    junction(alias, parent);
    try {
      assertNotNull(StudioCharacterIntake.open(alias.resolve("in")));
    } finally {
      Files.delete(alias);
    }

    // but not into a production folder
    final Path production = Files.createDirectories(tmp.resolve("engine").resolve("data"));
    final Path disguised = tmp.resolve("outputs");
    junction(disguised, production);
    try {
      assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(disguised.resolve("imported-characters")));
      assertThrows(IOException.class, () -> StudioCharacterIntake.checkOutputRoot(disguised));
    } finally {
      Files.delete(disguised);
    }
  }

  @Test
  @Tag("filesystem-privilege")
  void aSymbolicLinkInPlaceOfTheStoredModelIsRefused(@TempDir final Path tmp) throws IOException {
    final Path dir = intake(tmp.resolve("a"));
    final Path outside = tmp.resolve("outside.glb");
    Files.write(outside, GLB);
    final Path stored = dir.resolve("source").resolve("model.glb");
    Files.delete(stored);
    try {
      Files.createSymbolicLink(stored, outside);
    } catch(final IOException | UnsupportedOperationException | SecurityException unavailable) {
      Assumptions.abort("This host does not allow creating file symbolic links: " + unavailable);
    }
    refused(dir, "file symlink");
  }

  private static void junction(final Path link, final Path target) throws Exception {
    final Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
    final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, p.waitFor(), "could not create a junction: " + out);
  }
}
