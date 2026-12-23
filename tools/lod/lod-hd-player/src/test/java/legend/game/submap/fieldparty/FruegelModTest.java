package legend.game.submap.fieldparty;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Unit tests for FruegelMod asset and source property resolution. */
final class FruegelModTest {
  @Test
  void resolveAssetsRootRequiresNonBlankProperty(@TempDir final Path dir) {
    final String prior = System.getProperty("fruegel.assets");
    try {
      System.clearProperty("fruegel.assets");
      assertThrows(IllegalStateException.class, () -> FruegelMod.resolveAssetsRoot("fruegelFieldArmed"));

      System.setProperty("fruegel.assets", "   ");
      assertThrows(IllegalStateException.class, () -> FruegelMod.resolveAssetsRoot("fruegelFieldArmed"));

      System.setProperty("fruegel.assets", dir.toString());
      assertEquals(dir.resolve("fruegelFieldArmed"), FruegelMod.resolveAssetsRoot("fruegelFieldArmed"));
    } finally {
      restore("fruegel.assets", prior);
    }
  }

  @Test
  void resolveSourceRequiresNonBlankPropertyOutsideRelease(@TempDir final Path dir) {
    final String prior = System.getProperty("fruegel.source");
    try {
      System.clearProperty("fruegel.source");
      assertThrows(IllegalStateException.class, FruegelMod::resolveSource);

      System.setProperty("fruegel.source", "");
      assertThrows(IllegalStateException.class, FruegelMod::resolveSource);

      final Path src = dir.resolve("source.glb");
      System.setProperty("fruegel.source", src.toString());
      assertEquals(src, FruegelMod.resolveSource());
    } finally {
      restore("fruegel.source", prior);
    }
  }

  private static void restore(final String key, final String value) {
    if(value == null) System.clearProperty(key);
    else System.setProperty(key, value);
  }
}
