package legend.game.posestudio;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** v0.3 RC2 blocker B: discovery never reads what the validator rejects, and never reads without a bound. */
class Rc2CorrectionDiscoveryTest {
  private static final byte[] GLB = "not a real model: opening an intake only verifies the stored bytes".getBytes(StandardCharsets.UTF_8);
  private static final String ID = "imported-character-model";

  /** The smallest intake {@link StudioCharacterIntake#open} accepts. */
  private static Path intake(final Path dir) throws IOException {
    Files.createDirectories(dir.resolve("source"));
    Files.write(dir.resolve("source").resolve("model.glb"), GLB);
    Files.writeString(dir.resolve(StudioCharacterIntake.IMPORT_JSON), """
      {"format":"%s","version":%d,"asset_id":"%s","display_name":"model","created_utc":"2026-12-06T00:00:00Z","runtime_ready":false,"game_integration":false,
       "source":{"file_name":"model.glb","sha256":"%s","bytes":%d},"native_profile":{"id":"dart","identity":"x"}}
      """.formatted(StudioCharacterIntake.FORMAT, StudioCharacterIntake.VERSION, ID, StudioCharacterGlb.sha256(GLB), GLB.length));
    Files.writeString(dir.resolve(StudioCharacterIntake.MAPPING_JSON), "{\"rest_pose\":{\"pose_class\":\"T\"},\"joints\":[],\"resolutions\":{\"assigned_roles\":{},\"confirmed\":[]}}");
    Files.writeString(dir.resolve(StudioCharacterIntake.VALIDATION_JSON), "{\"issues\":[]}");
    return dir;
  }

  private static String export(final String domain) {
    return "{\"domain\":\"" + domain + "\",\"source_sha256\":\"" + StudioCharacterGlb.sha256(GLB) + "\"}";
  }

  private static StudioCorrectionList.Scan scan(final Path corrections, final List<Path> chosen, final Path intake) throws IOException {
    return StudioCorrectionList.scan(corrections, chosen, intake, null, false);
  }

  private static String text(final StudioCorrectionList.Row row) {
    return row.describe(false);
  }

  private static void junction(final Path link, final Path target) throws Exception {
    final Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).start();
    final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, p.waitFor(), "could not create a junction: " + out);
  }

  @Test
  void aReadableExportForThisModelKeepsItsCompatibilityReasonAndOthersAreCounted(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path corrections = Files.createDirectories(tmp.resolve("corrections"));
    Files.writeString(corrections.resolve("mine.animcorr.json"), export("battle"));
    Files.writeString(corrections.resolve("field.animcorr.json"), export("field"));
    final var result = scan(corrections, List.of(), in);
    assertEquals(1, result.rows().size());
    assertEquals(1, result.others());
    assertFalse(result.rows().get(0).compatible());
    assertTrue(text(result.rows().get(0)).contains("Not compatible"), text(result.rows().get(0)));
  }

  @Test
  void anOversizedExportIsRejectedAsSuchAndNotClassifiedByItsContent(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path corrections = Files.createDirectories(tmp.resolve("corrections"));
    final String padding = " ".repeat(17 << 20);
    Files.writeString(corrections.resolve("big-battle.animcorr.json"), export("battle") + padding);
    Files.writeString(corrections.resolve("big-field.animcorr.json"), export("field") + padding);
    final var result = scan(corrections, List.of(), in);
    assertEquals(2, result.rows().size(), "both are reported");
    for(final var row : result.rows()) {
      assertFalse(row.compatible());
      assertTrue(text(row).contains("Rejected") && text(row).contains("too large"), text(row));
    }
  }

  @Test
  void malformedAndDeeplyNestedExportsDoNotBreakDiscovery(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path own = Files.createDirectories(tmp.resolve("corrections").resolve(ID));
    Files.writeString(own.resolve("broken.animcorr.json"), "{not json");
    Files.writeString(own.resolve("deep.animcorr.json"), "[".repeat(2_000_000));
    Files.writeString(own.resolve("deep-object.animcorr.json"), "{\"a\":".repeat(200_000));
    final var result = scan(tmp.resolve("corrections"), List.of(), in);
    assertEquals(3, result.rows().size());
    assertTrue(result.rows().stream().noneMatch(StudioCorrectionList.Row::compatible));
  }

  @Test
  void aRefreshSeesAReplacedFileAndAnOutsidePickIsChecked(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path corrections = Files.createDirectories(tmp.resolve("corrections"));
    final Path file = Files.writeString(corrections.resolve("a.animcorr.json"), export("field"));
    assertEquals(1, scan(corrections, List.of(), in).others());
    Files.writeString(file, export("battle"));
    assertEquals(1, scan(corrections, List.of(), in).rows().size());

    final Path outside = Files.writeString(tmp.resolve("outside.animcorr.json"), "{}");
    final var picked = scan(corrections, List.of(outside, tmp.resolve("missing.animcorr.json")), in);
    assertEquals(3, picked.rows().size());
    assertTrue(picked.rows().stream().noneMatch(StudioCorrectionList.Row::compatible));
  }

  @Test
  @Tag("filesystem-junction")
  void nothingBehindAJunctionIsListedByContent(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path real = tmp.toRealPath();
    final List<String> seen = new java.util.ArrayList<>();
    for(final String domain : List.of("battle", "field")) {
      final Path corrections = Files.createDirectories(real.resolve("corrections-" + domain));
      final Path elsewhere = Files.createDirectories(real.resolve("elsewhere-" + domain));
      final Path target = Files.writeString(elsewhere.resolve("linked.animcorr.json"), export(domain));
      final Path link = corrections.resolve("folder");
      junction(link, elsewhere);
      try {
        final var scanned = scan(corrections, List.of(), in);
        assertEquals(0, scanned.others());
        assertEquals(1, scanned.rows().size(), "the redirected folder is reported once");
        assertTrue(text(scanned.rows().get(0)).contains("Rejected"), text(scanned.rows().get(0)));
        assertFalse(text(scanned.rows().get(0)).contains("linked.animcorr.json"), "the folder was not entered");

        final var picked = scan(null, List.of(link.resolve("linked.animcorr.json")), in);
        assertTrue(text(picked.rows().get(0)).contains("Rejected"), text(picked.rows().get(0)));
        seen.add(text(scanned.rows().get(0)).replace(domain, "X"));
        assertThrows(IOException.class, () -> StudioCharacterPackage.matchSavedCorrection(in, null, link.resolve("linked.animcorr.json"), false));
      } finally {
        Files.delete(link);
      }
      assertEquals(export(domain), Files.readString(target));
    }
    assertEquals(seen.get(0), seen.get(1), "the outcome does not depend on what is behind the junction");
  }

  @Test
  @Tag("filesystem-privilege")
  void aSymbolicLinkExportIsRejectedWithoutReadingItsTarget(@TempDir final Path tmp) throws Exception {
    final Path in = intake(tmp.resolve("in"));
    final Path corrections = Files.createDirectories(tmp.resolve("corrections"));
    final Path target = Files.writeString(tmp.resolve("target.json"), export("battle"));
    try {
      Files.createSymbolicLink(corrections.resolve("link.animcorr.json"), target);
    } catch(final IOException | UnsupportedOperationException | SecurityException unavailable) {
      Assumptions.abort("This host does not allow creating file symbolic links: " + unavailable);
    }
    final var result = scan(corrections, List.of(), in);
    assertEquals(1, result.rows().size());
    assertTrue(text(result.rows().get(0)).contains("Rejected"), text(result.rows().get(0)));
  }
}
