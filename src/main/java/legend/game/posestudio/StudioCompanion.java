package legend.game.posestudio;

import com.google.gson.JsonParser;
import legend.game.combat.hd.UserBattleReplacement;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Finds the companion game, so the user does not have to browse for its state folder. A folder is used only if the game's own marker check accepts it.
 * This Studio version's folder comes first; a note says when the folder found belongs to another version.
 */
final class StudioCompanion {
  /** The companion's default install folder name; build_companion_runtime.py uses the same one. */
  static final String FOLDER = "LOD HD Studio Companion 0.4.0";
  static final String PREFIX = "LOD HD Studio Companion";

  private StudioCompanion() { }

  /**
   * The companion's state folder, or null: the default install, else a single running game that says where it is, else a folder beside the default whose
   * name starts like the companion's (this version's first). A folder the user chose is handled by the caller and always wins.
   */
  static Path detectState() {
    final String override = System.getProperty("posestudio.companionRoot");
    final boolean packaged = System.getProperty("posestudio.home") != null;
    final String local = System.getenv("LOCALAPPDATA");
    final Path root;
    if(override != null && !override.isBlank()) {
      root = Path.of(override).toAbsolutePath();
    } else if(packaged && local != null && !local.isBlank()) {
      root = Path.of(local, FOLDER);
    } else {
      return null;   // a development or test run never reaches into the user's installation
    }
    final Path installed = usable(root.resolve("state"));
    if(installed != null) {
      return installed;
    }
    if(packaged || System.getProperty("posestudio.liveRegistry") != null) {
      final Path running = runningState();
      if(running != null) {
        return running;
      }
    }
    return siblingState(root);
  }

  /** The folder the user picked: the state folder itself, or the companion folder that holds it. */
  static Path stateOf(final Path chosen) {
    final Path inner = chosen.resolve("state");
    return usable(chosen) == null && usable(inner) != null ? inner : chosen;
  }

  /** {@code state} when the game's own marker check accepts it, else null. */
  static Path usable(final Path state) {
    try {
      if(state == null || !Files.isDirectory(state)) {
        return null;
      }
      UserBattleReplacement.root(state);
      return state;
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  /** The state folder of the one running game; with none or several there is nothing to guess from. */
  private static Path runningState() {
    final var game = SessionDiscovery.scan(SessionDiscovery.defaultRegistryDir(), null).single();
    if(game.isEmpty()) {
      return null;
    }
    try {
      final var session = JsonParser.parseString(Files.readString(game.get().file())).getAsJsonObject();
      return session.has("state_dir") ? usable(Path.of(session.get("state_dir").getAsString())) : null;
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  private static Path siblingState(final Path root) {
    final Path parent = root.getParent();
    if(parent == null || !Files.isDirectory(parent)) {
      return null;
    }
    final List<Path> candidates = new ArrayList<>();
    try(DirectoryStream<Path> folders = Files.newDirectoryStream(parent, Files::isDirectory)) {
      for(final Path folder : folders) {
        if(!folder.equals(root) && folder.getFileName().toString().startsWith(PREFIX)) {
          candidates.add(folder);
        }
      }
    } catch(final IOException e) {
      return null;
    }
    final java.util.function.Predicate<Path> current = folder -> folder.getFileName().toString().startsWith(FOLDER);
    candidates.sort(Comparator.<Path, Boolean>comparing(current::test).thenComparing(folder -> folder.getFileName().toString()).reversed());
    for(final Path folder : candidates) {
      final Path state = usable(folder.resolve("state"));
      if(state != null) {
        return state;
      }
    }
    return null;
  }

  /** A note for a state folder that belongs to another companion version, or an empty string. */
  static String versionNote(final Path state) {
    final Path root = state == null ? null : state.getParent();
    final String name = root == null || root.getFileName() == null ? "" : root.getFileName().toString();
    return name.startsWith(PREFIX) && !name.startsWith(FOLDER)
      ? "This is the " + name + ". It may not play replacements built by this Studio; the matching one is " + FOLDER + "."
      : "";
  }
}
