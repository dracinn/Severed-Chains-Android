package legend.game.posestudio;

import legend.game.combat.hd.ImportedPackageIntegrityCases;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

class PackageIntegrityTest {
  private static final Path WORKSPACE = Path.of("..").toAbsolutePath().normalize();

  private static void verify(final Path dir) throws IOException {
    final var check = StudioCharacterPackage.validatePackage(dir);
    if(!check.ok()) {
      throw new IOException(String.join("\n", check.blockers()));
    }
  }

  @Test
  void packageMembershipAndIdentityMatchTheEngineContract(@TempDir final Path tmp) throws IOException {
    ImportedPackageIntegrityCases.membershipAndIdentity(WORKSPACE, tmp, PackageIntegrityTest::verify);
  }

  @Test
  void manifestPathAliasesMatchTheEngineContract(@TempDir final Path tmp) throws IOException {
    ImportedPackageIntegrityCases.ambiguousManifestPaths(WORKSPACE, tmp, PackageIntegrityTest::verify);
  }

  @Test
  @Tag("filesystem-privilege")
  void fileSymlinksAreRejected(@TempDir final Path tmp) throws IOException {
    ImportedPackageIntegrityCases.redirectedFile(tmp, PackageIntegrityTest::verify);
  }

  @Test
  @Tag("filesystem-junction")
  void directoryJunctionsAreRejected(@TempDir final Path tmp) throws Exception {
    ImportedPackageIntegrityCases.redirectedJunction(tmp, PackageIntegrityTest::verify);
  }
}
