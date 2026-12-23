package legend.game.posestudio;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** CoverageStore's lock, last-good copy and atomic publication pattern for user files. */
final class AuthoringFile {
  @FunctionalInterface
  interface Validator {
    void validate(byte[] bytes) throws IOException;
  }

  @FunctionalInterface
  interface Publish {
    void move(Path temp, Path target) throws IOException;
  }

  record Read(byte[] bytes, String revision) { }

  private AuthoringFile() { }

  static Read read(final Path file) throws IOException {
    if(Files.isSymbolicLink(file) || Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file)) {
      throw new IOException("Expected a regular file: " + file);
    }
    try {
      final byte[] bytes = Files.readAllBytes(file);
      return new Read(bytes, revision(bytes));
    } catch(final NoSuchFileException ignored) {
      return new Read(null, "");
    }
  }

  private static String revision(final byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static Path backup(final Path file) {
    return file.resolveSibling(file.getFileName() + ".previous");
  }

  static void removeRecovery(final Path target, final String expected) throws IOException {
    final Path lockFile = target.resolveSibling(target.getFileName() + ".lock");
    try(var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        var lock = channel.tryLock()) {
      if(lock == null || !read(target).revision().equals(expected)) {
        throw new IOException("Recovery file changed: " + target);
      }
      Files.deleteIfExists(backup(target));
      Files.deleteIfExists(target);
    } catch(final OverlappingFileLockException e) {
      throw new IOException("Recovery file is in use: " + target, e);
    }
  }

  static String save(final Path path, final String expected, final byte[] bytes, final Validator validate) throws IOException {
    return save(path, expected, bytes, validate, AuthoringFile::atomicMove);
  }

  static String save(final Path path, final String expected, final byte[] bytes, final Validator validate, final Publish publish) throws IOException {
    final Path requested = path.toAbsolutePath().normalize();
    requireUserDestination(requested);
    Files.createDirectories(requested.getParent());
    final Path target = requested.getParent().toRealPath().resolve(requested.getFileName());
    final Path lockFile = target.resolveSibling(target.getFileName() + ".lock");
    // Keep the lock path stable. Unlinking it would let two processes lock different files.
    try(var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        var lock = channel.tryLock()) {
      if(lock == null) {
        throw new IOException("Another editor is writing " + target);
      }
      final Read old = read(target);
      checkRevision(target, expected, old);
      validate.validate(bytes);
      if(old.bytes() != null && valid(old.bytes(), validate)) {
        replace(backup(target), old.bytes(), AuthoringFile::atomicMove);
      }
      replace(target, bytes, (temp, out) -> {
        checkRevision(out, expected, read(out));
        publish.move(temp, out);
      });
      return revision(bytes);
    } catch(final OverlappingFileLockException e) {
      throw new IOException("Another editor is writing " + target, e);
    }
  }

  static void requireUserDestination(final Path path) throws IOException {
    final Path requested = path.toAbsolutePath().normalize();
    for(Path ancestor = requested.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
      if(Files.exists(ancestor)) {
        final Path resolved = ancestor.toRealPath().resolve(ancestor.relativize(requested));
        if(resolved.toString().replace('\\', '/').toLowerCase(java.util.Locale.ROOT).contains("/severed_chains_windows/")) {
          throw new IOException("Refusing to write into the protected installation: " + resolved);
        }
        break;
      }
    }
  }

  private static void checkRevision(final Path target, final String expected, final Read current) throws IOException {
    if(!current.revision().equals(expected)) {
      throw new IOException("File changed since it was opened or selected. Save As to a different file: " + target);
    }
  }

  private static boolean valid(final byte[] bytes, final Validator validate) {
    try {
      validate.validate(bytes);
      return true;
    } catch(final IOException | RuntimeException e) {
      return false;
    }
  }

  private static void replace(final Path target, final byte[] bytes, final Publish publish) throws IOException {
    final Path temp = Files.createTempFile(target.getParent(), "authoring-", ".tmp");
    try {
      Files.write(temp, bytes);
      try(var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      publish.move(temp, target);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  /** Used when the caller already owns the encompassing asset lock. */
  static void replaceAtomically(final Path target, final byte[] bytes) throws IOException {
    replace(target, bytes, AuthoringFile::atomicMove);
  }

  private static void atomicMove(final Path temp, final Path target) throws IOException {
    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }
}
