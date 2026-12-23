package legend.game.combat.hd;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.Model124;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;

/** Shared payload verification for the battle HD replacements. */
public final class HdBattleFiles {
  static final String BASELINE = "affcef0cba71819515fdf05521c1fedb1d7a92f0";

  private HdBattleFiles() { }

  static String hash(final Path p) throws IOException {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
    } catch(final java.security.NoSuchAlgorithmException e) {
      throw new IOException(e);
    }
  }

  static void verify(final Path dir, final JsonObject manifest, final Set<String> expected) throws IOException {
    if(manifest.get("version").getAsInt() != 1 || !BASELINE.equals(manifest.get("baseline_commit").getAsString())) {
      throw new IOException("Battle HD manifest version/baseline mismatch");
    }
    final var files = manifest.getAsJsonObject("files");
    if(!files.keySet().containsAll(expected)) {
      throw new IOException("Battle HD manifest file contract");
    }
    final Path base = dir.toAbsolutePath().normalize();
    for(final var e : files.entrySet()) {
      final Path p = base.resolve(e.getKey()).normalize();
      if(!base.equals(p.getParent()) || !hash(p).equals(e.getValue().getAsString())) {
        throw new IOException("Battle HD hash mismatch: " + e.getKey());
      }
    }
  }

  static void vector(final JsonArray a, final Vector3f out) {
    out.set(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
  }

  /** SHA-256 over the decoded vertex arrays of every native part; the payload must have been fitted to exactly this model. */
  public static String fingerprint(final Model124 model) throws Exception {
    final MessageDigest h = MessageDigest.getInstance("SHA-256");
    for(final var part : model.modelParts_00) {
      updatePartVertices(h, part.tmd_08.vert_top_00);
    }
    return HexFormat.of().formatHex(h.digest());
  }

  /** SHA-256 over the decoded vertex arrays of every native TMD object table. */
  public static String fingerprint(final TmdObjTable1c[] tables) throws Exception {
    final MessageDigest h = MessageDigest.getInstance("SHA-256");
    for(final var table : tables) {
      updatePartVertices(h, table.vert_top_00);
    }
    return HexFormat.of().formatHex(h.digest());
  }

  private static void updatePartVertices(final MessageDigest h, final org.joml.Vector3f[] v) {
    final StringBuilder sb = new StringBuilder();
    for(int i = 0; i < v.length; i++) {
      if(i != 0) {
        sb.append(';');
      }
      sb.append((int)v[i].get(0)).append(',').append((int)v[i].get(1)).append(',').append((int)v[i].get(2));
    }
    h.update(sb.append('|').toString().getBytes(StandardCharsets.US_ASCII));
  }
}
