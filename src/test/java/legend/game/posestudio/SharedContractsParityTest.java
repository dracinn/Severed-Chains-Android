package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/** TD-B3 Tier-1 unit test: all ten shared Engine-Studio contract files match their pinned digests and fail closed on drift. */
class SharedContractsParityTest {
  private static final Path MANIFEST_REL = Path.of("tools", "contracts", "shared-contracts-v1.json");

  static int verifyRoot(final Path repoRoot) throws IOException {
    final Path manifestFile = repoRoot.resolve(MANIFEST_REL);
    if(!Files.isRegularFile(manifestFile)) {
      throw new IOException("Missing shared contracts manifest: " + manifestFile);
    }
    final JsonObject manifest = JsonParser.parseString(Files.readString(manifestFile, StandardCharsets.UTF_8)).getAsJsonObject();
    if(!manifest.has("version") || manifest.get("version").getAsInt() != 1 || !manifest.has("files")) {
      throw new IOException("Invalid shared contracts manifest schema: " + manifestFile);
    }
    final JsonArray files = manifest.getAsJsonArray("files");
    if(files.size() != 12) {
      throw new IOException("Expected 12 shared contract entries, found " + files.size());
    }
    for(final JsonElement elem : files) {
      final JsonObject entry = elem.getAsJsonObject();
      final String rel = entry.get("path").getAsString();
      final String expected = entry.get("sha256").getAsString();
      final Path file = repoRoot.resolve(rel).normalize();
      if(!file.startsWith(repoRoot.normalize()) || !Files.isRegularFile(file)) {
        throw new IOException("Missing shared contract file: " + rel);
      }
      final String actual = lfSha256(Files.readAllBytes(file));
      if(!expected.equals(actual)) {
        throw new IOException("Shared contract drift detected for " + rel + ": expected " + expected + ", actual " + actual);
      }
    }
    return files.size();
  }

  private static String lfSha256(final byte[] raw) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length);
    for(final byte b : raw) {
      if(b != '\r') {
        out.write(b);
      }
    }
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(out.toByteArray()));
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void allElevenSharedContractsMatchPinnedManifest() throws IOException {
    assertEquals(12, verifyRoot(Path.of("").toAbsolutePath().normalize()));
  }

  @Test
  void tamperedContractIsDetected(@TempDir final Path tmp) throws IOException {
    final Path repoRoot = Path.of("").toAbsolutePath().normalize();
    final Path manifestDst = tmp.resolve(MANIFEST_REL);
    Files.createDirectories(manifestDst.getParent());
    Files.copy(repoRoot.resolve(MANIFEST_REL), manifestDst);
    final JsonArray files = JsonParser.parseString(Files.readString(manifestDst, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("files");
    Path firstTarget = null;
    for(final JsonElement elem : files) {
      final String rel = elem.getAsJsonObject().get("path").getAsString();
      final Path dst = tmp.resolve(rel);
      Files.createDirectories(dst.getParent());
      Files.copy(repoRoot.resolve(rel), dst);
      if(firstTarget == null) {
        firstTarget = dst;
      }
    }
    assertEquals(12, verifyRoot(tmp));
    assertNotNull(firstTarget);
    final byte[] tampered = Files.readAllBytes(firstTarget);
    tampered[tampered.length - 1] ^= 1;
    Files.write(firstTarget, tampered);
    final IOException ex = assertThrows(IOException.class, () -> verifyRoot(tmp));
    assertTrue(ex.getMessage().contains("Shared contract drift detected"), ex.getMessage());
  }
}
