package legend.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Session-only providers. Never write into the user's mod directory or campaign preferences. */
final class SceneryMods {
  static final String STAGE_MARKER = ".scenery-staging";
  private static final byte[] STAGE_MARKER_BYTES = "scenery-staging-v1\n".getBytes(StandardCharsets.UTF_8);

  private final Map<String, Path> sources;
  private FileChannel stageChannel;
  private FileLock stageLock;

  SceneryMods(final Map<String, Path> sources) {
    this.sources = Map.copyOf(sources);
  }

  static SceneryMods fromLauncher() {
    for(final String key : new String[]{"disc1.textures", "later.textures", "arena.textures"}) {
      restorePath(key);
    }
    final Map<String, Path> sources = new HashMap<>();
    final String ids = System.getProperty("scenery.managed", "");
    if(!ids.isEmpty()) {
      for(final String id : ids.split(",", -1)) {
        if(!id.matches("[a-z][a-z0-9_]*") || sources.containsKey(id)) {
          throw new IllegalArgumentException("Invalid managed scenery ID");
        }
        final String key = "scenery.module." + id;
        restorePath(key);
        sources.put(id, Path.of(System.getProperty(key)));
      }
    }
    return new SceneryMods(sources);
  }

  private static void restorePath(final String key) {
    final String encoded = System.clearProperty("scenery.utf8." + key);
    if(encoded != null) {
      if(System.getProperty(key) != null) {
        throw new IllegalArgumentException("Ambiguous scenery property: " + key);
      }
      System.setProperty(key, new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
    }
  }

  // The mod loader clears its registry on every findMods call. Give it a single per-process
  // directory, leaving the ordinary directory untouched even on an interrupted launch.
  Path discoveryRoot(final Path ordinary) throws IOException {
    final Path root = this.discoveryRoot(ordinary, Path.of(System.getProperty("java.io.tmpdir")));
    if(!this.sources.isEmpty()) {
      Runtime.getRuntime().addShutdownHook(new Thread(() -> {
        this.releaseStageLock();
        deleteStagingDir(root);
      }, "scenery-staging-cleanup"));
    }
    return root;
  }

  Path discoveryRoot(final Path ordinary, final Path tempRoot) throws IOException {
    if(this.sources.isEmpty()) {
      return ordinary;
    }
    final Path base = tempRoot.toAbsolutePath().normalize();
    cleanStale(base);
    final Path root = Files.createTempDirectory(base, "scenery-");
    root.toFile().deleteOnExit();
    try {
      this.releaseStageLock();
      final Path marker = root.resolve(STAGE_MARKER);
      final FileChannel channel = FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      try {
        final ByteBuffer buf = ByteBuffer.wrap(STAGE_MARKER_BYTES);
        while(buf.hasRemaining()) {
          channel.write(buf);
        }
        channel.force(false);
        this.stageLock = channel.tryLock();
        this.stageChannel = channel;
      } catch(final Throwable t) {
        try {
          channel.close();
        } catch(final IOException suppressed) {
          t.addSuppressed(suppressed);
        }
        throw t;
      }
      if(Files.exists(ordinary)) {
        try(var files = Files.newDirectoryStream(ordinary, "*.jar")) {
          for(final Path file : files) {
            copy(file, root);
          }
        }
      }
      for(final Path source : this.sources.values()) {
        stageProvider(source, root);
      }
      return root;
    } catch(final Throwable t) {
      this.releaseStageLock();
      deleteStagingDir(root);
      throw t;
    }
  }

  void releaseStageLock() {
    final FileLock lock = this.stageLock;
    final FileChannel channel = this.stageChannel;
    this.stageLock = null;
    this.stageChannel = null;
    if(lock != null) {
      try {
        lock.release();
      } catch(final IOException ignored) {
      }
    }
    if(channel != null) {
      try {
        channel.close();
      } catch(final IOException ignored) {
      }
    }
  }

  private static void cleanStale(final Path base) {
    if(!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try(var entries = Files.newDirectoryStream(base, "scenery-*")) {
      for(final Path dir : entries) {
        try {
          if(!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            continue;
          }
          if(!base.equals(dir.toAbsolutePath().normalize().getParent())) {
            continue;
          }
          final Path marker = dir.resolve(STAGE_MARKER);
          if(!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            continue;
          }
          try(FileChannel ch = FileChannel.open(marker, StandardOpenOption.WRITE);
              FileLock lock = ch.tryLock()) {
            if(lock == null) {
              continue;
            }
          }
          deleteStagingDir(dir);
        } catch(final IOException | OverlappingFileLockException ignored) {
        }
      }
    } catch(final IOException ignored) {
    }
  }

  static void deleteStagingDir(final Path dir) {
    try {
      if(!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
        return;
      }
      final Path marker = dir.resolve(STAGE_MARKER);
      final Path markerName = marker.getFileName();
      boolean allOtherDeleted = true;
      try(var children = Files.newDirectoryStream(dir)) {
        for(final Path child : children) {
          if(markerName.equals(child.getFileName())) {
            continue;
          }
          if(!Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
            allOtherDeleted = false;
            continue;
          }
          try {
            Files.deleteIfExists(child);
          } catch(final IOException ignored) {
            allOtherDeleted = false;
          }
        }
      }
      if(allOtherDeleted) {
        Files.deleteIfExists(marker);
        Files.deleteIfExists(dir);
      }
    } catch(final IOException ignored) {
    }
  }

  private static void copy(final Path source, final Path root) throws IOException {
    // Never overwrite a same-named ordinary mod.
    Files.copy(source, root.resolve(source.getFileName())).toFile().deleteOnExit();
  }

  @FunctionalInterface
  interface Linker {
    void link(Path target, Path source) throws IOException;
  }

  // Ordinary mods retain private copies. Managed providers are read-only for the session.
  static void stageProvider(final Path source, final Path root) throws IOException {
    stageProvider(source, root, Files::createLink);
  }

  static void stageProvider(final Path source, final Path root, final Linker linker) throws IOException {
    if(!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Expected a regular scenery JAR: " + source);
    }
    final Path target = root.resolve(source.getFileName());
    try {
      linker.link(target, source);
    } catch(final FileAlreadyExistsException collision) {
      throw collision;
    } catch(final IOException | UnsupportedOperationException unavailable) {
      // A different drive or unsupported filesystem requires an exclusive copy.
      try {
        copy(source, root);
        if(Files.mismatch(source, target) != -1L) {
          throw new IOException("Scenery copy differs from its source: " + source);
        }
      } catch(final IOException copyFailure) {
        copyFailure.addSuppressed(unavailable);
        throw copyFailure;
      }
      return;
    }
    target.toFile().deleteOnExit();
  }

  void verify(final Path root, final Function<String, Set<String>> idsByUrl) throws IOException {
    for(final var entry : this.sources.entrySet()) {
      final String url = root.resolve(entry.getValue().getFileName()).toUri().toURL().toString();
      if(!Set.of(entry.getKey()).equals(idsByUrl.apply(url))) {
        throw new IOException("Unexpected scenery provider for " + entry.getKey());
      }
    }
  }

  Set<String> campaign(final Set<String> ids) {
    if(this.sources.isEmpty()) {
      return ids;
    }
    final Set<String> selected = new LinkedHashSet<>(ids);
    selected.removeAll(this.sources.keySet());
    return selected;
  }

  Set<String> launch(final Set<String> ids) {
    if(this.sources.isEmpty()) {
      return ids;
    }
    final Set<String> selected = new LinkedHashSet<>(ids);
    selected.addAll(this.sources.keySet());
    return selected;
  }
}
