package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** User metadata lives apart from game assets, editor documents and native identity. */
final class NativeActorBookmarks {
  private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
  record Bookmark(NativeActorCatalog.Target target, String nickname, String notes, String tags) { }
  record State(int version, String retailFolder, List<Bookmark> bookmarks) { }

  static Bookmark find(final State state, final NativeActorCatalog.Target target) {
    return state.bookmarks().stream().filter(bookmark -> bookmark.target().appearance().equals(target.appearance()))
      .findFirst().orElse(null);
  }
  static final State EMPTY = new State(1, "", List.of());

  private NativeActorBookmarks() { }

  static Path defaultPath() {
    return Path.of(System.getProperty("user.home"), ".hd-pose-studio", "native-actors-v1.json");
  }

  static State read(final Path path) throws IOException {
    if(!Files.exists(path)) {
      return EMPTY;
    }
    if(!Files.isRegularFile(path) || Files.size(path) > 2 * 1024 * 1024) {
      throw new IOException("The native bookmark file is invalid or too large.");
    }
    try(final var reader = Files.newBufferedReader(path)) {
      final State state = GSON.fromJson(reader, State.class);
      if(state == null || state.version() != 1 || state.bookmarks() == null || state.bookmarks().size() > 1024) {
        throw new IOException("The native bookmark file has an unsupported version or structure.");
      }
      for(final Bookmark bookmark : state.bookmarks()) {
        if(bookmark == null || bookmark.target() == null || bookmark.target().locator() == null || bookmark.target().locator().asset() == null) {
          throw new IOException("The bookmark file contains an invalid native target.");
        }
      }
      return new State(1, state.retailFolder(), List.copyOf(state.bookmarks()));
    } catch(final JsonParseException ex) {
      throw new IOException("The native bookmark file is malformed.", ex);
    }
  }

  static void write(final Path path, final State state) throws IOException {
    if(state.bookmarks().size() > 1024) {
      throw new IOException("The native bookmark limit was reached.");
    }
    final Path parent = Files.createDirectories(path.toAbsolutePath().getParent());
    final Path temp = Files.createTempFile(parent, ".native-bookmarks-", ".json");
    try {
      try(final var writer = Files.newBufferedWriter(temp)) {
        GSON.toJson(state, writer);
      }
      if(Files.size(temp) > 2 * 1024 * 1024) {
        throw new IOException("The native bookmark file exceeds its size limit.");
      }
      try {
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch(final AtomicMoveNotSupportedException ex) {
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
