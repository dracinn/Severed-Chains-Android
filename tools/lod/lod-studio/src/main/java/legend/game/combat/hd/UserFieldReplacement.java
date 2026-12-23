package legend.game.combat.hd;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** The shared Studio and Player contract for the one selected normal standing Dart field package. */
public final class UserFieldReplacement {
  public static final String DIRECTORY = UserBattleReplacement.DIRECTORY;
  public static final String SELECTION = "dart-field-v1.txt";
  public static final String DRAW_RECEIPT = "dart-field-draw-v1.txt";
  public static final String OPT_IN_PROPERTY = "imported.field.package";

  private UserFieldReplacement() { }

  public static Path root(final Path state) throws IOException {
    return UserBattleReplacement.root(state);
  }

  public static ImportedBattlePackageIntegrity.Verified selected(final Path state) throws IOException {
    final Path root = root(state);
    final Path selection = root.resolve(SELECTION);
    if(Files.notExists(selection, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    UserBattleReplacement.requirePlain(selection, false);
    final byte[] bytes;
    try(final var input = Files.newInputStream(selection, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(256);
    }
    final String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\\n", -1);
    if(bytes.length == 256 || fields.length != 3 || !fields[2].isEmpty() || !BattleCalibrationFingerprint.valid(fields[1])) {
      throw new IOException("The Dart field replacement selection is malformed.");
    }
    final var replacement = verify(root, fields[0]);
    if(!replacement.manifestSha256().equals(fields[1])) {
      throw new IOException("The selected Dart field package changed after activation.");
    }
    return replacement;
  }

  /** The package observed on a submitted frame in a game process that is still alive. */
  public static String running(final Path state) throws IOException {
    final Path receipt = root(state).resolve(DRAW_RECEIPT);
    if(Files.notExists(receipt, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    UserBattleReplacement.requirePlain(receipt, false);
    final byte[] bytes;
    try(final var input = Files.newInputStream(receipt, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(256);
    }
    final String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\\n", -1);
    if(bytes.length == 256 || fields.length != 4 || !fields[3].isEmpty() || !UserBattleReplacement.packageName(fields[0])) {
      return null;
    }
    try {
      return ProcessHandle.of(Long.parseLong(fields[1])).filter(ProcessHandle::isAlive)
        .flatMap(process -> process.info().startInstant())
        .filter(start -> start.toString().equals(fields[2]))
        .map(start -> fields[0]).orElse(null);
    } catch(final IllegalArgumentException e) {
      return null;
    }
  }

  public static ImportedBattlePackageIntegrity.Verified verify(final Path root, final String name) throws IOException {
    UserBattleReplacement.requirePlain(root, true);
    if(!UserBattleReplacement.packageName(name)) {
      throw new IOException("Invalid Dart field package folder name.");
    }
    final var replacement = ImportedBattlePackageIntegrity.verify(root.resolve(name));
    if(!replacement.isField() || !"dart-native".equals(replacement.character()) || replacement.charId() != 0
      || !name.equals(replacement.packageId()) || !root.equals(replacement.root().getParent())) {
      throw new IOException("The package does not replace normal standing Dart field or is outside the package store.");
    }
    for(final var correction : replacement.corrections()) {
      final var declared = com.google.gson.JsonParser.parseString(correction.text()).getAsJsonObject().get("runtime_replay_supported");
      if(declared == null || !declared.isJsonPrimitive() || !declared.getAsJsonPrimitive().isBoolean() || !declared.getAsBoolean()) {
        throw new IOException("The packaged correction targets an incompatible runtime: " + correction.file());
      }
    }
    return replacement;
  }
}
