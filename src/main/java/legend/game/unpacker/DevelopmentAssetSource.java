package legend.game.unpacker;

import legend.game.release.ReleaseRuntime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Read-only development asset source. Never assigned to the unpacker's writable ROOT.
 * No saves, ISOs, mods, settings, or JARs are loaded from this path.
 */
public final class DevelopmentAssetSource {
  private DevelopmentAssetSource() { }
  public static boolean enabled() { return ReleaseRuntime.enabled() || System.getProperty("dart.dev.readOnlyFiles") != null; }
  public static Path root() {
    if(ReleaseRuntime.enabled()) return ReleaseRuntime.nativeRoot();
    return enabled() ? Path.of(System.getProperty("dart.dev.readOnlyFiles")).toAbsolutePath().normalize() : Unpacker.ROOT;
  }
  public static Path fieldRoot() {
    return fieldPath();
  }
  public static Path fieldPath(final String... names) {
    final String root = ReleaseRuntime.enabled() ? ReleaseRuntime.nativeRoot().toString() : System.getProperty("dart.dev.readOnlyFiles", "files");
    return Path.of(root, names);
  }
  public static void validate() throws IOException {
    if(ReleaseRuntime.enabled()) {
      ReleaseRuntime.validateNativeEntry();
      return;
    }
    final Path source = root().toRealPath();
    if(source.equals(Unpacker.ROOT.toAbsolutePath().normalize()) || !source.getFileName().toString().equals("files")) {
      throw new IOException("Read-only source must be a separate extracted files directory");
    }
    if(!Files.readString(source.resolve("version")).strip().equals("5")) {
      throw new IOException("Read-only assets have incompatible extraction version");
    }
    if(!Files.isRegularFile(source.getParent().resolve("lod-game-affcef0cba71819515fdf05521c1fedb1d7a92f0.jar"))) {
      throw new IOException("Requested 1816 baseline JAR not found beside extracted assets");
    }
  }
}
