package legend.game.posestudio;

import legend.game.combat.hd.BattleCharacters;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserBattleReplacement;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Studio's writer for the Player-owned selection. Stored packages are immutable in this workflow. */
final class StudioBattleReplacement {
  private StudioBattleReplacement() { }

  /** The finger note for a stored bow package, or an empty string (also for every other character and for a package that cannot be read). */
  static String bowNote(final Path state, final String name, final String character) {
    final BattleCharacters.Entry entry = BattleCharacters.byId(character);
    if(entry == null || !entry.isBow()) {
      return "";
    }
    try {
      final var rig = new StudioRig(UserBattleReplacement.verify(UserBattleReplacement.root(state), name, character).root().resolve("payload"), character);
      return BowSkeleton.check(rig.names).describe(entry.displayName());
    } catch(final IOException | RuntimeException e) {
      return "";
    }
  }

  /** Whether the bow hand of a stored package stays open unless the user chooses otherwise; null when the package cannot be read. */
  static Boolean bowOpenByDefault(final Path state, final String name, final String character) {
    try {
      final var rig = new StudioRig(UserBattleReplacement.verify(UserBattleReplacement.root(state), name, character).root().resolve("payload"), character);
      return BowSkeleton.check(rig.names).openByDefault();
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** The stored bow hand choice: true for open, false for curled, null while each model keeps its own default. */
  static Boolean bowHandChoice(final Path state, final String character) throws IOException {
    final Path file = openBowHandFile(state, character);
    if(!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    return switch(Files.readString(file, StandardCharsets.US_ASCII).trim()) {
      case "open" -> Boolean.TRUE;
      case "curled" -> Boolean.FALSE;
      default -> null;
    };
  }

  /** Takes effect at the next launch. Null removes the choice. */
  static void setBowHandChoice(final Path state, final String character, final Boolean open) throws IOException {
    final Path target = openBowHandFile(state, character);
    if(open == null && !AssetPublication.exists(target)) {
      return;
    }
    Files.createDirectories(target.getParent());
    AssetPublication.locked(target, choice -> {
      requireSelectionPath(choice);
      if(open == null) {
        Files.deleteIfExists(choice);
      } else {
        AuthoringFile.replaceAtomically(choice, (open ? "open\n" : "curled\n").getBytes(StandardCharsets.US_ASCII));
      }
      return null;
    });
  }

  private static Path openBowHandFile(final Path state, final String character) throws IOException {
    final BattleCharacters.Entry entry = BattleCharacters.byId(character);
    if(entry == null || !entry.isBow()) {
      throw new IOException("Only a bow character has a bow hand setting.");
    }
    return UserBattleReplacement.root(state).resolve(entry.id() + "-bow-open-hand-v1.txt");
  }

  static List<String> stored(final Path state) throws IOException {
    return stored(state, "dart");
  }

  /** Stored battle packages of this character. Unreadable packages are listed for every character so they never silently disappear. */
  static List<String> stored(final Path state, final String character) throws IOException {
    final Path root = UserBattleReplacement.root(state);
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
          return !verified.isField() && character.equals(verified.character());
        } catch(final IOException e) {
          return true;
        }
      }).sorted().toList();
    }
  }

  static ImportedBattlePackageIntegrity.Verified activate(final Path state, final String name) throws IOException {
    return activate(state, name, "dart");
  }

  static ImportedBattlePackageIntegrity.Verified activate(final Path state, final String name, final String character) throws IOException {
    final Path root = UserBattleReplacement.root(state);
    final Path target = root.resolve(UserBattleReplacement.selectionName(character));
    return AssetPublication.locked(target, selection -> {
      requireSelectionPath(selection);
      final var verified = UserBattleReplacement.verify(root, name, character);
      final Path payload = verified.root().resolve("payload");
      try {
        final var rig = new StudioRig(payload, verified.character());
        if(javax.imageio.ImageIO.read(StudioRig.textureFile(rig.rigDir).toFile()) == null) {
          throw new IOException("The package texture could not be decoded.");
        }
        requireRendererJoints(rig, BattleCharacters.byId(character));
      } catch(final RuntimeException e) {
        throw new IOException("The package body could not be decoded.", e);
      }
      final String record = verified.packageId() + "\n" + verified.manifestSha256() + "\n";
      AuthoringFile.replaceAtomically(selection, record.getBytes(StandardCharsets.US_ASCII));
      return verified;
    });
  }

  /** The game's bow renderer needs the hands and the bow forearm; a rig without them would silently fall back to the built-in model. Finger joints are optional. */
  private static void requireRendererJoints(final StudioRig rig, final BattleCharacters.Entry character) throws IOException {
    if(character.isBow()) {
      final BowSkeleton skeleton = BowSkeleton.check(rig.names);
      if(!skeleton.usable()) {
        throw new IOException(skeleton.describe(character.displayName()));
      }
    }
  }

  static void disable(final Path state) throws IOException {
    disable(state, "dart");
  }

  static void disable(final Path state, final String character) throws IOException {
    final Path target = UserBattleReplacement.root(state).resolve(UserBattleReplacement.selectionName(character));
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
