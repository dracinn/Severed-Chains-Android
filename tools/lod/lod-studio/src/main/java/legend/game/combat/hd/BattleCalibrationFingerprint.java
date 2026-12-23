package legend.game.combat.hd;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Pattern;

/** Identity of the battle files that determine calibration. Bind data includes the effective native joint mapping. */
public final class BattleCalibrationFingerprint {
  public static final String KEY = "calibration_fingerprint";
  private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

  // The existing production V3 payloads can replay legacy untagged corrections. Other derivatives need an exact identity.
  private static final Map<String, String> LEGACY_PRODUCTION = Map.of(
    "albert", "3d1cf0f23a7e95c1d6eb8f5771504a868dda1d50ebb57d9006a64d0132aafa08",
    "haschel", "35f89f0f2d8287ba3927bbd846e21742d4823dcaab2f48ab3eabc1bf128cc715",
    "kongol", "e82f7cf9c99f34297acf8e0ca839a858e2e228e3836d73f889b4dd21f71a77c0",
    "lavitz", "e272ee2d166e55e34952bdff39b3f3fa572249ce6c43e3aa3fff2a9060404f02",
    "meru", "fff0c2ea08d60918b46a43b372a458554210eb249a5aa96409d002ef9d8ad8e3",
    "miranda", "7e93fdf8b7218368ee0af57ec5d0b6b4599ea1a3eae2ed3a233aa59e884d4649",
    "rose", "64d5f6132f4c0644c418aaab9d92ae3d6e29adab2400810d776ee89e8f2c8760",
    "shana", "f0c71eb9863325d59274db2acb8e7fcb2c170e8e013533d309fbf9d8a2fee8bf"
  );

  private BattleCalibrationFingerprint() {}

  public static boolean valid(final String fingerprint) {
    return fingerprint != null && SHA256.matcher(fingerprint).matches();
  }

  public static boolean allowsLegacy(final String character, final String fingerprint, final boolean imported) {
    return !imported && !fingerprint.isEmpty() && fingerprint.equals(LEGACY_PRODUCTION.get(character));
  }

  public static String of(final Path body) throws IOException {
    return of(Files.readAllBytes(body.resolve("bind.json")), sha256(Files.readAllBytes(body.resolve("mesh.trls"))),
      Files.readAllBytes(body.resolve("native-weights.bin")));
  }

  public static String of(final byte[] bind, final String meshSha, final byte[] weights) {
    return ofHashes(sha256(bind), meshSha, sha256(weights));
  }

  static String ofHashes(final String bindSha, final String meshSha, final String weightsSha) {
    final String record = "battle-calibration-v1;bind.json=" + bindSha + ";mesh.trls=" + meshSha + ";native-weights.bin=" + weightsSha + ";";
    return sha256(record.getBytes(StandardCharsets.UTF_8));
  }

  public static String sha256(final byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
