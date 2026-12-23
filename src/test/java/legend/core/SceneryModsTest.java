package legend.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SceneryModsTest {
  @Test void unicodeTextureRootSurvivesWindowsCodePage() {
    final String key = "disc1.textures";
    final String encoded = "scenery.utf8." + key;
    final String original = System.clearProperty(key);
    final String previous = System.setProperty(encoded, "6LOH5qC8");
    try {
      SceneryMods.fromLauncher();
      assertEquals("\u8cc7\u683c", System.getProperty(key));
      assertNull(System.getProperty(encoded));
    } finally {
      System.clearProperty(key);
      System.clearProperty(encoded);
      if(original != null) System.setProperty(key, original);
      if(previous != null) System.setProperty(encoded, previous);
    }
  }

  private final SceneryMods plain = new SceneryMods(Map.of());
  private final SceneryMods scenery = new SceneryMods(Map.of("extra", Path.of("example.jar")));

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void sharedCampaign(final boolean existing, final boolean reverse) {
    final var ordinary = Set.of("required", "optional");
    Set<String> known = existing ? ordinary : null;
    Set<String> enabled = existing ? Set.of("required") : null;
    final SceneryMods[] order = reverse ? new SceneryMods[]{this.plain, this.plain, this.scenery}
      : new SceneryMods[]{this.scenery, this.plain, this.plain};
    for(final var session : order) {
      final var installed = session == this.scenery ? Set.of("extra", "required", "optional") : ordinary;
      final var current = session.campaign(installed);
      if(known != null) {
        assertEquals(current, session.campaign(known));
      } else {
        enabled = current;
      }
      known = current;
      final var active = session.launch(enabled);
      assertTrue(installed.containsAll(active));
      assertEquals(session == this.scenery, active.contains("extra"));
      assertEquals(!existing, active.contains("optional"));
      assertFalse(enabled.contains("extra"));
      assertFalse(known.contains("extra"));
    }
  }

  @Test void ordinaryChangesRemainVisible() {
    assertNotEquals(Set.of("required"), this.scenery.campaign(Set.of("required", "optional", "extra")));
    assertTrue(this.scenery.launch(Set.of("missing")).contains("missing"));
    assertEquals(Set.of("optional"), this.scenery.campaign(Set.of("extra", "optional")));
    final var selection = Set.of("example");
    assertSame(selection, this.plain.launch(selection));
    assertSame(selection, this.plain.campaign(selection));
  }

  @Test void discoveryIsSessionLocal(@TempDir final Path root) throws IOException {
    final Path ordinary = Files.createDirectory(root.resolve("ordinary"));
    Files.writeString(ordinary.resolve("user.jar"), "unchanged");
    final Path extra = Files.writeString(root.resolve("example.jar"), "external");
    final var managed = new SceneryMods(Map.of("extra", extra));
    try {
      final Path isolated = managed.discoveryRoot(ordinary);
      assertEquals("external", Files.readString(isolated.resolve("example.jar")));
      assertEquals("unchanged", Files.readString(isolated.resolve("user.jar")));
      assertFalse(Files.exists(ordinary.resolve("example.jar")));
      assertEquals(ordinary, this.plain.discoveryRoot(ordinary));
      assertThrows(IOException.class, () -> managed.verify(isolated, url -> Set.of("other")));
      assertThrows(IOException.class, () -> managed.verify(isolated, url -> Set.of("extra", "other")));
      managed.verify(isolated, url -> Set.of("extra"));
      Files.writeString(ordinary.resolve("example.jar"), "user");
      assertThrows(IOException.class, () -> managed.discoveryRoot(ordinary));
      assertEquals("user", Files.readString(ordinary.resolve("example.jar")));
    } finally {
      managed.releaseStageLock();
    }
  }

  @Test void providerStagingPreservesSourcesAndCollisions(@TempDir final Path root) throws IOException {
    final Path source = Files.writeString(root.resolve("provider.jar"), "original");
    final Path stage = Files.createDirectory(root.resolve("stage"));
    final Path staged = stage.resolve(source.getFileName());
    SceneryMods.stageProvider(source, stage);
    assertEquals(-1L, Files.mismatch(source, staged));
    assertThrows(IOException.class, () -> SceneryMods.stageProvider(source, stage));
    Files.delete(staged);
    assertEquals("original", Files.readString(source));
    assertThrows(IOException.class, () -> SceneryMods.stageProvider(stage, root));
  }

  @Test void copyFallbackWhenHardlinksAreUnavailable(@TempDir final Path root) throws IOException {
    final Path source = Files.writeString(root.resolve("provider.jar"), "original-bytes");
    final Path stage1 = Files.createDirectory(root.resolve("stage-unsupported"));
    SceneryMods.stageProvider(source, stage1, (target, src) -> {
      throw new UnsupportedOperationException("hardlinks unsupported");
    });
    final Path copy1 = stage1.resolve("provider.jar");
    assertEquals(-1L, Files.mismatch(source, copy1));
    assertFalse(Files.isSameFile(source, copy1));
    Files.writeString(copy1, "mutated-copy");
    assertEquals("original-bytes", Files.readString(source));

    final Path stage2 = Files.createDirectory(root.resolve("stage-cross-device"));
    SceneryMods.stageProvider(source, stage2, (target, src) -> {
      throw new IOException("Cross-device link");
    });
    final Path copy2 = stage2.resolve("provider.jar");
    assertEquals(-1L, Files.mismatch(source, copy2));
    assertFalse(Files.isSameFile(source, copy2));
    Files.delete(copy2);
    assertEquals("original-bytes", Files.readString(source));

    // FileAlreadyExistsException must propagate rather than falling back to copy.
    final Path stage3 = Files.createDirectory(root.resolve("stage-collision"));
    Files.writeString(stage3.resolve("provider.jar"), "existing");
    assertThrows(java.nio.file.FileAlreadyExistsException.class, () ->
      SceneryMods.stageProvider(source, stage3, (target, src) -> {
        throw new java.nio.file.FileAlreadyExistsException(target.toString());
      }));
    assertEquals("existing", Files.readString(stage3.resolve("provider.jar")));

    // Copy failure keeps the original link failure as suppressed.
    final Path stage4 = Files.createDirectory(root.resolve("stage-copy-fail"));
    final Path existing = Files.writeString(stage4.resolve("provider.jar"), "blocker");
    final IOException thrown = assertThrows(IOException.class, () ->
      SceneryMods.stageProvider(source, stage4, (target, src) -> {
        throw new IOException("link unavailable");
      }));
    assertEquals(1, thrown.getSuppressed().length);
    assertEquals("link unavailable", thrown.getSuppressed()[0].getMessage());
    assertEquals("blocker", Files.readString(existing));
  }

  @Test void staleStagingCleanup(@TempDir final Path root) throws IOException {
    final Path ordinary = Files.createDirectory(root.resolve("ordinary"));
    Files.writeString(ordinary.resolve("user.jar"), "unchanged");
    final Path tempRoot = Files.createDirectory(root.resolve("temp"));
    final Path extra = Files.writeString(root.resolve("example.jar"), "external");

    final Path stale = Files.createDirectory(tempRoot.resolve("scenery-leftover"));
    Files.writeString(stale.resolve(SceneryMods.STAGE_MARKER), "scenery-staging-v1\n");
    Files.writeString(stale.resolve("old.jar"), "stale");

    final Path unrelatedPrefix = Files.createDirectory(tempRoot.resolve("scenery-unrelated"));
    Files.writeString(unrelatedPrefix.resolve("keep.txt"), "keep");

    final Path otherFolder = Files.createDirectory(tempRoot.resolve("other-folder"));
    Files.writeString(otherFolder.resolve("keep.txt"), "keep");

    assertEquals(ordinary, this.plain.discoveryRoot(ordinary, tempRoot));
    assertTrue(Files.exists(stale));
    assertTrue(Files.exists(unrelatedPrefix.resolve("keep.txt")));
    assertTrue(Files.exists(otherFolder.resolve("keep.txt")));

    final var managed1 = new SceneryMods(Map.of("extra", extra));
    final var managed2 = new SceneryMods(Map.of("extra", extra));
    final var managed3 = new SceneryMods(Map.of("extra", extra));
    try {
      final Path active1 = managed1.discoveryRoot(ordinary, tempRoot);
      assertFalse(Files.exists(stale));
      assertTrue(Files.exists(unrelatedPrefix.resolve("keep.txt")));
      assertTrue(Files.exists(otherFolder.resolve("keep.txt")));
      assertTrue(Files.isRegularFile(active1.resolve(SceneryMods.STAGE_MARKER)));
      assertTrue(Files.exists(active1.resolve("example.jar")));

      final Path active2 = managed2.discoveryRoot(ordinary, tempRoot);
      assertTrue(Files.exists(active1));
      assertTrue(Files.exists(active2.resolve("example.jar")));

      managed1.releaseStageLock();
      final Path active3 = managed3.discoveryRoot(ordinary, tempRoot);
      assertFalse(Files.exists(active1));
      assertTrue(Files.exists(active2));
      assertTrue(Files.exists(active3.resolve("example.jar")));

      final Path lockedDir = Files.createDirectory(tempRoot.resolve("scenery-locked"));
      final Path lockedMarker = Files.writeString(lockedDir.resolve(SceneryMods.STAGE_MARKER), "scenery-staging-v1\n");
      final Path lockedJar = Files.writeString(lockedDir.resolve("locked.jar"), "in-use");
      try(FileChannel held = FileChannel.open(lockedJar, StandardOpenOption.READ)) {
        SceneryMods.deleteStagingDir(lockedDir);
        if(Files.exists(lockedJar)) {
          assertTrue(Files.isRegularFile(lockedMarker));
          assertTrue(Files.exists(lockedDir));
        }
      }
      managed3.releaseStageLock();
      final Path active4 = managed3.discoveryRoot(ordinary, tempRoot);
      assertFalse(Files.exists(lockedDir));
      assertTrue(Files.exists(active4.resolve("example.jar")));
    } finally {
      managed1.releaseStageLock();
      managed2.releaseStageLock();
      managed3.releaseStageLock();
    }
  }
}
