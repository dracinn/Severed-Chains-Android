package legend.game.release;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class ReleaseFiles {
  private static final ThreadLocal<byte[]> HASH_BUFFER = ThreadLocal.withInitial(() -> new byte[65536]);

  private ReleaseFiles() { }

  static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch(final NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String sha256(final byte[] bytes) {
    return HexFormat.of().formatHex(digest().digest(bytes));
  }

  static String sha256(final Path file) throws IOException {
    final MessageDigest digest = digest();
    final byte[] buffer = HASH_BUFFER.get();
    try(final var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      int size;
      while((size = input.read(buffer)) != -1) {
        digest.update(buffer, 0, size);
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  static void require(final boolean condition, final String message) throws IOException {
    if(!condition) {
      throw new IOException(message);
    }
  }

  static boolean ordinary(final BasicFileAttributes attrs) {
    return !attrs.isSymbolicLink() && !attrs.isOther() && (attrs.isDirectory() || attrs.isRegularFile());
  }

  static Path directory(final Path path) throws IOException {
    final Path absolute = path.toAbsolutePath();
    require(absolute.equals(absolute.normalize()), "Use a canonical path without '.' or '..': " + path);
    for(Path entry = absolute; entry != null; entry = entry.getParent()) {
      final var attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      require(ordinary(attrs) && attrs.isDirectory(), "Directory must be ordinary and unlinked: " + entry);
    }
    final Path real = absolute.toRealPath();
    require(real.equals(absolute), "Directory resolves through a link or alias: " + path);
    return real;
  }

  static Path member(final Path root, final String relative) throws IOException {
    require(!relative.isEmpty() && !relative.contains("\\") && !relative.contains(":")
        && relative.chars().noneMatch(c -> c < 32), "Unsafe release path: " + relative);
    Path result = root;
    for(final String component : relative.split("/", -1)) {
      require(!component.isEmpty() && !component.equals(".") && !component.endsWith(".") && !component.endsWith(" "),
          "Unsafe release path: " + relative);
      result = result.resolve(component);
    }
    return result;
  }

  static Path verifiedMember(final Path root, final String relative, final String expected) throws IOException {
    final Path file = member(root, relative);
    directory(file.getParent());
    require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && sha256(file).equals(expected),
        "Missing or changed release file: " + file);
    return file;
  }

  static void disjoint(final Path left, final Path right) throws IOException {
    require(!left.startsWith(right) && !right.startsWith(left), "Release roots overlap: " + left + " and " + right);
  }
}
