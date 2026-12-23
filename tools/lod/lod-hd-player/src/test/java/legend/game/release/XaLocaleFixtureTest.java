package legend.game.release;

import legend.core.audio.xa.XaTranscoder;
import legend.game.unpacker.FileData;
import legend.game.unpacker.PathNode;
import legend.game.unpacker.Transformations;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class XaLocaleFixtureTest {
  private static final String ARCHIVE = "XA/LODXA00.XA";
  private static final String V1_TRACK_SHA256 = "7871e10b8ca2dfb0a6916151122726b63d2a09fd37ab566106c097e5c0ecc152";

  @Test
  void trackMatchesV1InEnglishAndArabic() throws IOException {
    final String fixture = System.getProperty("xa.locale.fixture", "");
    final Path path = fixture.isBlank() ? null : Path.of(fixture);
    if(path == null || Files.notExists(path)) {
      final String reason = "Local XA fixture is absent; set -Dxa.locale.fixture to the raw LODXA00.XA archive.";
      assertFalse(System.getenv("CI") != null, reason);
      System.out.println(reason);
      assumeTrue(false, reason);
    }

    final var source = new FileData(Files.readAllBytes(path));
    final Locale previous = Locale.getDefault(Locale.Category.FORMAT);
    try {
      for(final Locale locale : new Locale[] {Locale.US, Locale.forLanguageTag("ar-EG")}) {
        Locale.setDefault(Locale.Category.FORMAT, locale);
        final var root = new PathNode("", "", null, null);
        final var input = new PathNode(ARCHIVE, "LODXA00.XA", source, root);
        final var outputs = new ArrayDeque<PathNode>();
        XaTranscoder.transform(input, new Transformations(root, outputs));
        final var track = outputs.stream().filter(node -> node.fullPath.equals(ARCHIVE + "/1.opus"))
          .findFirst().orElseThrow(() -> new AssertionError("Missing track 1 for " + locale.toLanguageTag()));
        try(final var data = new ByteArrayInputStream(track.data.getBytes())) {
          assertEquals(V1_TRACK_SHA256, RetailNativeProfile.oggIdentity(data, 19), locale.toLanguageTag());
        }
      }
    } finally {
      Locale.setDefault(Locale.Category.FORMAT, previous);
    }
  }
}
