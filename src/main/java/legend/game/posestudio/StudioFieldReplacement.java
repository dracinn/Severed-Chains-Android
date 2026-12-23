package legend.game.posestudio;

import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserBattleReplacement;
import legend.game.combat.hd.UserFieldReplacement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Studio's writer for the Player-owned field replacement selection of each character. Stored packages are immutable in this workflow. */
final class StudioFieldReplacement {
  private static final String DART = "dart-native";

  private StudioFieldReplacement() { }

  static List<String> stored(final Path state) throws IOException {
    return stored(state, DART);
  }

  static List<String> stored(final Path state, final String character) throws IOException {
    final Path root = UserFieldReplacement.root(state);
    if(!AssetPublication.exists(root)) {
      return List.of();
    }
    try(var entries = Files.list(root)) {
      return entries.map(p -> p.getFileName().toString()).filter(name -> {
        if(!UserBattleReplacement.packageName(name)) {
          return false;
        }
        try {
          final var verified = ImportedBattlePackageIntegrity.verify(root.resolve(name));
          return verified.isField() && character.equals(verified.character());
        } catch(final IOException e) {
          return false;
        }
      }).sorted().toList();
    }
  }

  static ImportedBattlePackageIntegrity.Verified activate(final Path state, final String name) throws IOException {
    return activate(state, name, DART);
  }

  static ImportedBattlePackageIntegrity.Verified activate(final Path state, final String name, final String character) throws IOException {
    final Path root = UserFieldReplacement.root(state);
    final Path target = root.resolve(UserFieldReplacement.selectionName(character));
    return AssetPublication.locked(target, selection -> {
      requireSelectionPath(selection);
      final var verified = UserFieldReplacement.verify(root, name, character);
      final Path payload = verified.root().resolve("payload");
      try {
        final var rig = new StudioRig(payload, verified.character());
        if(javax.imageio.ImageIO.read(StudioRig.textureFile(rig.rigDir).toFile()) == null) {
          throw new IOException("The package texture could not be decoded.");
        }
      } catch(final RuntimeException e) {
        throw new IOException("The package body could not be decoded.", e);
      }
      final String record = verified.packageId() + "\n" + verified.manifestSha256() + "\n";
      AuthoringFile.replaceAtomically(selection, record.getBytes(StandardCharsets.US_ASCII));
      return verified;
    });
  }

  static void disable(final Path state) throws IOException {
    disable(state, DART);
  }

  static void disable(final Path state, final String character) throws IOException {
    final Path target = UserFieldReplacement.root(state).resolve(UserFieldReplacement.selectionName(character));
    if(AssetPublication.exists(target)) {
      AssetPublication.locked(target, selection -> {
        requireSelectionPath(selection);
        Files.deleteIfExists(selection);
        return null;
      });
    }
  }

  private static void requireSelectionPath(final Path selection) throws IOException {
    UserBattleReplacement.requirePlain(selection.getParent(), true);
    if(AssetPublication.exists(selection)) {
      UserBattleReplacement.requirePlain(selection, false);
    }
  }
}
