package legend.game.posestudio;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** Directory publication for Studio rigs, calibrations and development packages. */
final class AssetPublication {
  @FunctionalInterface
  interface DirectoryAction {
    void run(Path dir) throws IOException;
  }

  @FunctionalInterface
  interface Locked<T> {
    T run(Path target) throws IOException;
  }

  private AssetPublication() { }

  static boolean exists(final Path path) {
    return !Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
  }

  static Path previous(final Path target) {
    return target.resolveSibling("." + target.getFileName() + ".publish-previous");
  }

  static <T> T locked(final Path requested, final Locked<T> action) throws IOException {
    final Path path = requested.toAbsolutePath().normalize();
    StudioCharacterIntake.checkOutputRoot(path);
    if(path.getParent() == null) {
      throw new IOException("Expected an asset directory below a parent: " + path);
    }
    // Resolve the existing prefix before creating anything, including through a junction.
    Path parent = path.getParent();
    while(!exists(parent)) {
      parent = parent.getParent();
    }
    StudioCharacterIntake.checkOutputRoot(parent.toRealPath().resolve(parent.relativize(path)));
    Files.createDirectories(path.getParent());
    final Path target = path.getParent().toRealPath().resolve(path.getFileName());
    StudioCharacterIntake.checkOutputRoot(target);
    final Path lockFile = target.resolveSibling("." + target.getFileName() + ".publish-lock");
    // The lock file is permanent so callers always lock the same filesystem object.
    try(var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        var lock = channel.tryLock()) {
      if(lock == null) {
        throw new IOException("Another Studio is publishing " + target);
      }
      return action.run(target);
    } catch(final OverlappingFileLockException e) {
      throw new IOException("Another Studio is publishing " + target, e);
    }
  }

  /** Include membership, empty directories and all file bytes, without following redirection. */
  static String revision(final Path root) throws IOException {
    if(!exists(root)) {
      return "";
    }
    requireDirectory(root);
    final MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    for(final Path path : members(root).stream().sorted().toList()) {
      final boolean file = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
      final String entry = (file ? "F" : "D") + root.relativize(path) + "\0";
      digest.update(entry.getBytes(StandardCharsets.UTF_8));
      if(file) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(Files.size(path)).array());
        try(var input = new DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), digest)) {
          input.transferTo(OutputStream.nullOutputStream());
        }
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  static void requirePlain(final Path path) throws IOException {
    if(!path.equals(path.toRealPath()) || (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))) {
      throw new IOException("Unsafe publication path or filesystem redirection: " + path);
    }
  }

  private static void requireDirectory(final Path path) throws IOException {
    requirePlain(path);
    if(!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Expected a directory: " + path);
    }
  }

  private static List<Path> members(final Path root) throws IOException {
    final List<Path> paths = new ArrayList<>();
    Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
      @Override
      public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs) throws IOException {
        requirePlain(dir);
        paths.add(dir);
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
        requirePlain(file);
        paths.add(file);
        return FileVisitResult.CONTINUE;
      }
    });
    return paths;
  }

  /** Called under the destination lock. An unpromoted stage is never selected on restart. */
  static void recover(final Path target, final DirectoryAction validate, final DirectoryAction finish) throws IOException {
    final Path old = previous(target);
    if(!exists(old)) {
      if(exists(target)) {
        requireDirectory(target);
        finish.run(target);
      }
      return;
    }
    requireDirectory(old);
    if(!exists(target)) {
      Files.move(old, target, StandardCopyOption.ATOMIC_MOVE);
      return;
    }
    requireDirectory(target);
    try {
      validate.run(target);
    } catch(final IOException e) {
      // Ambiguous recovery (including an unreadable target). Preserve both copies.
      throw new IOException("Cannot validate interrupted publication at " + target + "; previous directory retained at " + old, e);
    }
    finish.run(target);
    // Clear the reserved recovery name in a single rename. A crash during deletion
    // can then leave only a retired scratch directory, never a partial backup.
    retire(old);
  }

  static void publish(final Path target, final String expected, final DirectoryAction generate,
                      final DirectoryAction validate, final DirectoryAction finish) throws IOException {
    final Path old = previous(target);
    if(exists(old)) {
      throw new IOException("Recover the previous publication before replacing " + target);
    }
    final Path stage = Files.createTempDirectory(target.getParent(), "." + target.getFileName() + ".publish-stage-");
    try {
      generate.run(stage);
      validate.run(stage);
      for(final Path path : members(stage)) {
        if(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          try(var file = FileChannel.open(path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            file.force(true);
          }
        }
      }
      if(!expected.equals(revision(target))) {
        throw new IOException("Destination changed during publication: " + target);
      }
      if(!expected.isEmpty()) {
        Files.move(target, old, StandardCopyOption.ATOMIC_MOVE);
      }
      try {
        Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
      } catch(final IOException e) {
        if(exists(old) && !exists(target)) {
          try {
            Files.move(old, target, StandardCopyOption.ATOMIC_MOVE);
          } catch(final IOException rollback) {
            e.addSuppressed(rollback);
            throw new IOException("Promotion failed. Previous directory retained at " + old, e);
          }
        }
        throw e;
      }
      finish.run(target);
      if(exists(old)) {
        retire(old);
      }
    } finally {
      deleteScratch(stage);
    }
  }

  static void retire(final Path path) throws IOException {
    final Path scratch = Files.createTempDirectory(path.getParent(), ".asset-retired-");
    try {
      Files.move(path, scratch.resolve("retired"), StandardCopyOption.ATOMIC_MOVE);
    } finally {
      deleteScratch(scratch);
    }
  }

  private static void deleteScratch(final Path root) {
    try {
      if(exists(root)) {
        for(final Path path : members(root).stream().sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
    } catch(final IOException ignored) {
      // Unreferenced scratch can remain after a crash or a Windows sharing violation.
    }
  }
}
