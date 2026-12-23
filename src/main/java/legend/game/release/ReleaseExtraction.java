package legend.game.release;

import com.google.gson.JsonParser;
import legend.core.Config;
import legend.game.Main;
import legend.game.unpacker.Unpacker;
import legend.game.unpacker.scripts.ScriptPatcher;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import static legend.game.release.ReleaseFiles.require;

/** User-local setup entry. It never starts the renderer or game loop. */
public final class ReleaseExtraction {
  private ReleaseExtraction() { }

  public static void main(final String[] args) throws Exception {
    require(args.length == 5, "Setup needs a fresh extraction directory and four retail disc images");
    final Path output = ReleaseFiles.directory(ReleaseRuntime.decodePath(args[0]));
    require(output.equals(Path.of("").toRealPath()) && Files.isRegularFile(output.resolve(".setup-extraction-v1"), LinkOption.NOFOLLOW_LINKS)
        && Files.notExists(output.resolve("files"), LinkOption.NOFOLLOW_LINKS)
        && Files.notExists(output.resolve("saves"), LinkOption.NOFOLLOW_LINKS)
        && Files.notExists(output.resolve("isos"), LinkOption.NOFOLLOW_LINKS), "Expected a fresh private setup directory: " + output);

    final Path[] discs = new Path[4];
    for(int i = 0; i < discs.length; i++) {
      discs[i] = ReleaseRuntime.decodePath(args[i + 1]).toAbsolutePath();
      ReleaseFiles.directory(discs[i].getParent());
      require(Files.isRegularFile(discs[i], LinkOption.NOFOLLOW_LINKS) && !discs[i].startsWith(output),
          "Select an original regular disc image outside setup output: " + discs[i]);
    }

    final var catalog = JsonParser.parseString(new String(ReleaseRuntime.resource("release-catalog-v1.json"), StandardCharsets.UTF_8))
        .getAsJsonObject().getAsJsonObject("state_files");
    for(final var resource : catalog.entrySet()) {
      if(resource.getKey().startsWith("patches/") || resource.getKey().startsWith("lang/") || resource.getKey().equals("log4j2.xml")) {
        ReleaseFiles.verifiedMember(output, resource.getKey(), resource.getValue().getAsString());
      }
    }
    Class.forName(Main.class.getName());
    Config.enableLowMemoryUnpacker();
    Unpacker.unpackFromDiscs(discs);
    final Path files = output.resolve("files");
    require(Files.readString(files.resolve("version")).strip().equals("5"), "Unpacker did not complete extraction version 5");
    new ScriptPatcher(Path.of("patches"), Path.of("files"), Path.of("files/patches/cache"), Path.of("files/patches/backups")).apply();
    System.out.println("Verifying original game resources... This can take several minutes.");
    final var profile = new RetailNativeProfile(ReleaseRuntime.resource("retail-native-profile-v1.json")).verify(files, System.out::println);
    System.out.printf("Fresh setup profile=%s paths=%d bytes=%d verification_ms=%d%n",
        profile.sha256(), profile.files(), profile.bytes(), profile.millis());
  }
}
