package legend.game.combat.hd;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** The shared Studio and Player contract for the one selected normal Dart battle package. */
public final class UserBattleReplacement {
  public static final String DIRECTORY = "user-packages";
  public static final String SELECTION = "dart-battle-v1.txt";
  public static final String DRAW_RECEIPT = "dart-battle-draw-v1.txt";

  private UserBattleReplacement() { }

  public static Path root(final Path state) throws IOException {
    final Path absolute = state.toAbsolutePath().normalize();
    requirePlain(absolute, true);
    final Path marker = absolute.resolve(".hd-state-v1");
    requirePlain(marker, false);
    if(!"sc-hd-m3-2b".equals(Files.readString(marker).strip())) {
      throw new IOException("Choose a prepared game state folder.");
    }
    final Path root = absolute.resolve(DIRECTORY);
    if(!Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) {
      requirePlain(root, true);
    }
    return root;
  }

  public static ImportedBattlePackageIntegrity.Verified selected(final Path state) throws IOException {
    final Path root = root(state);
    final Path selection = root.resolve(SELECTION);
    if(Files.notExists(selection, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    requirePlain(selection, false);
    final byte[] bytes;
    try(final var input = Files.newInputStream(selection, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(256);
    }
    final String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\\n", -1);
    if(bytes.length == 256 || fields.length != 3 || !fields[2].isEmpty() || !BattleCalibrationFingerprint.valid(fields[1])) {
      throw new IOException("The Dart battle replacement selection is malformed.");
    }
    final var replacement = verify(root, fields[0]);
    if(!replacement.manifestSha256().equals(fields[1])) {
      throw new IOException("The selected Dart battle package changed after activation.");
    }
    return replacement;
  }

  /** The package observed on a submitted frame in a game process that is still alive. */
  public static String running(final Path state) throws IOException {
    final Path receipt = root(state).resolve(DRAW_RECEIPT);
    if(Files.notExists(receipt, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    requirePlain(receipt, false);
    final byte[] bytes;
    try(final var input = Files.newInputStream(receipt, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(256);
    }
    final String[] fields = new String(bytes, StandardCharsets.US_ASCII).split("\\n", -1);
    if(bytes.length == 256 || fields.length != 4 || !fields[3].isEmpty() || !packageName(fields[0])) {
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

  public static boolean packageName(final String name) {
    return name.matches("imported-character-[a-z0-9-]{1,140}");
  }

  public static ImportedBattlePackageIntegrity.Verified verify(final Path root, final String name) throws IOException {
    requirePlain(root, true);
    if(!packageName(name)) {
      throw new IOException("Invalid Dart battle package folder name.");
    }
    final var replacement = ImportedBattlePackageIntegrity.verify(root.resolve(name));
    if(replacement.isField() || !"dart".equals(replacement.character()) || replacement.charId() != 0
      || !name.equals(replacement.packageId()) || !root.equals(replacement.root().getParent())) {
      throw new IOException("The package does not replace normal Dart battle or is outside the package store.");
    }
    for(final var correction : replacement.corrections()) {
      final var declared = com.google.gson.JsonParser.parseString(correction.text()).getAsJsonObject().get("runtime_replay_supported");
      if(declared == null || !declared.isJsonPrimitive() || !declared.getAsJsonPrimitive().isBoolean() || !declared.getAsBoolean()) {
        throw new IOException("The packaged correction targets an incompatible runtime: " + correction.file());
      }
    }
    return replacement;
  }

  public static void requirePlain(final Path path, final boolean directory) throws IOException {
    final var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if(!(directory ? attrs.isDirectory() : attrs.isRegularFile()) || !path.equals(path.toRealPath())) {
      throw new IOException("Expected an ordinary " + (directory ? "directory: " : "file: ") + path);
    }
  }
}
