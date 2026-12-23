package legend.game.release;

import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class SceneryLauncherTest {
  @ParameterizedTest
  @ValueSource(strings = {"omitted", "valid", "missing", "junction", "native", "managed", "traversal", "overlap", "duplicate", "hash-match", "hash-mismatch", "hash-malformed", "disc1-only", "modules-only",
    "profile-enabled", "profile-override", "profile-disabled", "profile-version", "profile-flag", "profile-relative", "profile-native", "profile-verify", "profile-bad", "profile-missing",
    "v2-verified", "v2-changed", "v2-consent", "v2-native", "v2-interactive-play", "v2-interactive-open", "v2-missing-unattended",
    "v2-interactive-cancel", "v2-interactive-moved", "v2-interactive-changed", "v2-interactive-long", "v2-no-psmodulepath"})
  void launchArguments(final String scenario, @TempDir final Path fixture) throws Exception {
    final Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
      "-File", "tools/release/tests/Test-SceneryLauncher.ps1", scenario, fixture.toString(),
      System.getProperty("java.home"))
      .redirectErrorStream(true).start();
    try {
      assertTrue(process.waitFor(45, TimeUnit.SECONDS));
      assertEquals(0, process.exitValue(), () -> String.join("\n", process.inputReader().lines().toList()));
    } finally {
      process.destroyForcibly();
    }
  }
}
