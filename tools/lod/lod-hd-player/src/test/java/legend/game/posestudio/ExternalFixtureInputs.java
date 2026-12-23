package legend.game.posestudio;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Explicit read-only pre-flight checks for pre-existing external or untracked test input fixtures.
 * Never catches exceptions thrown by Studio operations under test, ensuring missing expected product outputs fail rather than skip.
 */
final class ExternalFixtureInputs {
  private ExternalFixtureInputs() { }

  static void requireInput(final Path... paths) {
    for(final Path p : paths) {
      Assumptions.assumeTrue(p != null && Files.exists(p),
        "missing pre-existing external fixture input (not a product output): " + p);
    }
  }

  static void requireFile(final Path... files) {
    for(final Path f : files) {
      Assumptions.assumeTrue(f != null && Files.isRegularFile(f),
        "missing pre-existing external fixture file (not a product output): " + f);
    }
  }

  static void requireDirectory(final Path... dirs) {
    for(final Path d : dirs) {
      Assumptions.assumeTrue(d != null && Files.isDirectory(d),
        "missing pre-existing external fixture directory (not a product output): " + d);
    }
  }
}
