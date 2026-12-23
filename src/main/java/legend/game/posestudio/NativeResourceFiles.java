package legend.game.posestudio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/** A bounded, read-only view of Studio's configured extracted retail source. */
final class NativeResourceFiles {
  private static final int MAX_RESOURCE_BYTES = 16 * 1024 * 1024;
  private static final int MAX_ARCHIVE_MAP_BYTES = 512 * 1024;
  private final Path root;

  NativeResourceFiles(final Path root) throws IOException {
    if(root == null) {
      throw new IOException("Choose an extracted retail files folder to inspect native assets.");
    }
    this.root = root.toRealPath();
  }

  byte[] read(final String locator) throws IOException {
    return this.read(locator, MAX_RESOURCE_BYTES);
  }

  void checkReferenceDestination(final Path destination) throws IOException {
    CoverageStore.checkWritePath(destination);
    if(destination.toAbsolutePath().normalize().startsWith(this.root)) {
      throw new IOException("Choose an export folder outside the retail files and protected installation.");
    }
  }

  private byte[] read(final String locator, final int limit) throws IOException {
    final Path file = this.path(locator).toRealPath();
    if(!file.startsWith(this.root) || !Files.isRegularFile(file) || Files.size(file) > limit) {
      throw new IOException("Invalid or oversized retail member " + locator);
    }
    try(final var input = Files.newInputStream(file)) {
      final byte[] bytes = input.readNBytes(limit + 1);
      if(bytes.length > limit) {
        throw new IOException("Oversized retail member " + locator);
      }
      return bytes;
    }
  }

  Path path(final String locator) throws IOException {
    if(locator == null || locator.isBlank() || locator.length() > 256 || locator.indexOf('\\') >= 0 || locator.indexOf(':') >= 0) {
      throw new IOException("Invalid retail resource locator");
    }
    final Path relative = Path.of(locator);
    final Path absolute = this.root.resolve(relative).normalize();
    if(relative.isAbsolute() || !absolute.startsWith(this.root) || !relative.equals(relative.normalize())) {
      throw new IOException("Retail resource locator leaves the configured folder");
    }
    return absolute;
  }

  Map<Integer, Integer> memberMap(final String directory) throws IOException {
    final String map = directory + "/mrg";
    if(!Files.isRegularFile(this.path(map))) {
      return Map.of();
    }
    final Map<Integer, Integer> members = new HashMap<>();
    for(final String line : new String(this.read(map, MAX_ARCHIVE_MAP_BYTES), java.nio.charset.StandardCharsets.UTF_8).lines().toList()) {
      final String[] columns = line.split("[=;]", -1);
      if(columns.length != 3) {
        throw new IOException("Malformed archive index " + map);
      }
      try {
        final int logical = Integer.parseInt(columns[0]);
        final int physical = columns[1].isBlank() ? -1 : Integer.parseInt(columns[1]);
        if(logical < 0 || physical < -1 || members.putIfAbsent(logical, physical) != null) {
          throw new IOException("Invalid archive member in " + map);
        }
      } catch(final NumberFormatException ex) {
        throw new IOException("Malformed archive index " + map, ex);
      }
    }
    return Map.copyOf(members);
  }

  /** True when the archive index marks the slot as holding nothing. */
  static boolean blank(final Map<Integer, Integer> members, final int slot) {
    int index = slot;
    final var visited = new HashSet<Integer>();
    while(members.containsKey(index) && members.get(index) != index && visited.add(index)) {
      index = members.get(index);
    }
    return index < 0;
  }

  String member(final String directory, final Map<Integer, Integer> members, final int slot) throws IOException {
    int index = slot;
    final var visited = new HashSet<Integer>();
    while(members.containsKey(index) && members.get(index) != index) {
      if(!visited.add(index)) {
        throw new IOException("Archive alias cycle in " + directory);
      }
      index = members.get(index);
    }
    if(index < 0) {
      return null;
    }
    final String candidate = directory + '/' + index;
    return Files.isRegularFile(this.path(candidate)) ? candidate : null;
  }
}
