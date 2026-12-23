package legend.game.release;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Base64;

final class StagedPackageInput {
  private StagedPackageInput() {
  }

  static Path decode(final String value) {
    if(value == null || value.isBlank()) {
      return null;
    }

    final byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(value);
    } catch(final IllegalArgumentException e) {
      throw new IllegalArgumentException("m32b.package must be Base64-encoded", e);
    }

    final String decoded;
    try {
      decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    } catch(final CharacterCodingException e) {
      throw new IllegalArgumentException("m32b.package must decode to valid UTF-8", e);
    }

    final Path path;
    try {
      path = Path.of(decoded);
    } catch(final InvalidPathException e) {
      throw new IllegalArgumentException("m32b.package does not decode to a valid path", e);
    }
    if(decoded.isBlank() || !Files.isDirectory(path)) {
      throw new IllegalArgumentException("m32b.package must resolve to an existing directory: " + path);
    }
    return path;
  }
}
