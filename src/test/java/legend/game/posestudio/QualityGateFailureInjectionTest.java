package legend.game.posestudio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deliberate failure-injection verification for TD-B1 quality gates:
 * proves that missing expected product outputs fail loudly rather than being silently masked as skipped tests.
 */
class QualityGateFailureInjectionTest {
  @Test
  void missingExpectedProductOutputFailsInsteadOfSkipping() {
    assertNull(
      QualityGateFailureInjectionTest.class.getResource("/META-INF/services/org.junit.jupiter.api.extension.Extension"),
      "Global JUnit extension auto-registration must stay removed so missing product outputs never mask as skips"
    );
    final Path expectedProductOutput = Path.of("outputs/td-b1-failure-injection/expected-product-output.json").toAbsolutePath().normalize();
    assertFalse(Files.exists(expectedProductOutput));
    assertThrows(NoSuchFileException.class, () -> Files.readString(expectedProductOutput),
      "Reading a missing expected product output under outputs/ must fail with NoSuchFileException, never abort as TestAbortedException");
  }

  @Test
  void externalPreInputHelperSkipsMissingInputOnlyBeforeExecution(@TempDir final Path tmp) {
    final Path missingInput = tmp.resolve("missing-preinput.json");
    assertThrows(TestAbortedException.class, () -> ExternalFixtureInputs.requireFile(missingInput));
  }
}
