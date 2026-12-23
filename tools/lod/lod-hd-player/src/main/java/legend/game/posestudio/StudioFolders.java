package legend.game.posestudio;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Default folders per native character, so an imported Shana is not offered Kongol's folder. Only the defaults change: files can still be saved and opened anywhere, and work saved by an earlier version stays
 * where it is and is still picked up.
 */
final class StudioFolders {
  private StudioFolders() { }

  /** The native character a rig stands for: an imported model's target ("shana-field" counts as Shana), otherwise the rig's own character. */
  static String nativeName(final StudioRig rig) {
    return rig.imported && !rig.importedNativeCharacter.isEmpty() ? rig.importedNativeCharacter.replaceFirst("-(field|native)$", "") : rig.character;
  }

  /** @param note set when earlier work for the character exists somewhere the user would not expect */
  record Choice(Path folder, String note) { }

  /**
   * The folder this rig's work is saved in. In the packaged layout ({@code state/poses/<character at launch>}) that is the folder of the rig's native character; any other layout is used as given.
   * While that folder holds none of this rig's work files, earlier work is looked for in the launch folder and its siblings and kept in use where it is. Nothing is moved.
   */
  static Choice choose(final Path launch, final StudioRig rig) {
    final Path parent = launch.getParent();
    if(parent == null || parent.getFileName() == null || !"poses".equals(parent.getFileName().toString())) {
      return new Choice(launch, "");
    }
    final Path own = parent.resolve(nativeName(rig).replaceAll("[^A-Za-z0-9_-]", "-"));
    final List<Path> earlier = new ArrayList<>();
    try(final DirectoryStream<Path> folders = Files.newDirectoryStream(parent, Files::isDirectory)) {
      for(final Path folder : folders) {
        if(!folder.equals(own) && holdsWork(folder, rig.character)) {
          earlier.add(folder);
        }
      }
    } catch(final IOException e) {
      // an unreadable poses folder leaves only the launch folder and the character's own
    }
    earlier.sort(Comparator.comparing((Path folder) -> !folder.equals(launch)).thenComparing(folder -> newest(folder, rig.character), Comparator.reverseOrder()).thenComparing(Path::toString));
    if(!holdsWork(own, rig.character) && !earlier.isEmpty()) {
      final Path used = earlier.removeFirst();
      return new Choice(used, used.equals(launch) && earlier.isEmpty() ? "" : "Using earlier work in " + used + others(earlier));
    }
    try {
      return new Choice(Files.createDirectories(own), earlier.isEmpty() ? "" : "Saving in " + own + others(earlier));
    } catch(final IOException e) {
      return new Choice(launch, "");
    }
  }

  private static String others(final List<Path> folders) {
    return folders.isEmpty() ? "" : ". Other saved work for this model is in " + String.join(", ", folders.stream().map(Path::toString).toList()) + "; open those files with Open if you want them.";
  }

  /** The files the Studio writes itself for a rig; other names that merely start alike are not work of this rig. */
  private static List<Path> workFiles(final Path folder, final String character) {
    return Stream.of(".pose.json", ".working.pose.json", ".anim.json", ".working.anim.json").map(suffix -> folder.resolve(character + suffix)).filter(Files::isRegularFile).toList();
  }

  private static boolean holdsWork(final Path folder, final String character) {
    return !workFiles(folder, character).isEmpty();
  }

  private static long newest(final Path folder, final String character) {
    return workFiles(folder, character).stream().mapToLong(file -> file.toFile().lastModified()).max().orElse(0);
  }
}
