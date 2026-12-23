package legend.game.release;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A launch-time snapshot of the optional, user-owned battle correction files. */
public final class UserAnimationCorrections {
  static final String DIRECTORY = "corrections";
  static final String DISABLE_MARKER = "corrections.disabled";
  static final int MAX_FILES = 512;
  static final int MAX_FILE_BYTES = 1_048_576;
  private static final String SUFFIX = ".animcorr.json";
  private static final Set<String> CHARACTERS = Set.of("dart", "lavitz", "shana", "rose", "haschel", "albert", "meru", "kongol", "miranda");
  private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
  private static final Logger LOGGER = LogManager.getLogger(UserAnimationCorrections.class);
  private static final UserAnimationCorrections EMPTY = new UserAnimationCorrections(Map.of());

  private final Map<String, List<Candidate>> byCharacter;

  private UserAnimationCorrections(final Map<String, List<Candidate>> byCharacter) {
    this.byCharacter = Map.copyOf(byCharacter);
  }

  public List<Candidate> forCharacter(final String character) {
    return this.byCharacter.getOrDefault(character, List.of());
  }

  public static List<Candidate> packaged(final ImportedBattlePackageIntegrity.Verified pkg) {
    return pkg.corrections().stream()
      .map(c -> new Candidate(pkg.packageId() + "/" + c.file(), c.text(), c.sha256()))
      .toList();
  }

  public static final class Candidate {
    private final String name;
    private final String text;
    private final String sha256;
    private final AtomicBoolean validated = new AtomicBoolean();
    private final AtomicBoolean rejected = new AtomicBoolean();
    private final AtomicBoolean applied = new AtomicBoolean();

    Candidate(final String name, final String text, final String sha256) {
      this.name = name;
      this.text = text;
      this.sha256 = sha256;
    }

    public String name() { return this.name; }
    public String text() { return this.text; }
    public String sha256() { return this.sha256; }

    public void reportValidated() {
      if(this.validated.compareAndSet(false, true)) {
        LOGGER.info("User correction validated for this HD body and ready for its matching animation: {}", this.name);
      }
    }

    public void reportRejected(final String reason) {
      if(this.rejected.compareAndSet(false, true)) {
        LOGGER.warn("User correction ignored: {}. {}", this.name, reason);
      }
    }

    public void reportApplied() {
      if(this.applied.compareAndSet(false, true)) {
        LOGGER.info("User correction applied to its matching animation: {}", this.name);
      }
    }
  }

  static boolean userEntry(final Path state, final Path path) {
    return path.equals(state.resolve(DIRECTORY)) || path.equals(state.resolve(DISABLE_MARKER));
  }

  static UserAnimationCorrections discover(final Path state, final Consumer<String> status) {
    final Path root = state.resolve(DIRECTORY);
    final Path disableMarker = state.resolve(DISABLE_MARKER);
    return discoverRoot(root, disableMarker, "state/" + DIRECTORY, "state/" + DISABLE_MARKER, status);
  }

  /** Discovers battle corrections from an explicit directory (used by contributor sessions to share Play HD semantics). */
  static UserAnimationCorrections discoverDirectory(final Path root, final Consumer<String> status) {
    final Path normalized = root.toAbsolutePath().normalize();
    final Path disableMarker = normalized.getParent() == null ? null : normalized.resolveSibling(DISABLE_MARKER);
    return discoverRoot(normalized, disableMarker, normalized.toString(), disableMarker == null ? DISABLE_MARKER : disableMarker.toString(), status);
  }

  private static UserAnimationCorrections discoverRoot(final Path root, final Path disableMarker, final String dirLabel, final String disableLabel, final Consumer<String> status) {
    status.accept("Correction discovery in " + root);
    if(disableMarker != null && !Files.notExists(disableMarker, LinkOption.NOFOLLOW_LINKS)) {
      if(Files.isDirectory(disableMarker, LinkOption.NOFOLLOW_LINKS)) {
        status.accept("User corrections are disabled. Rename " + disableLabel + " back to " + dirLabel + " to enable them on next launch.");
      } else {
        status.accept("User corrections are disabled. Remove " + disableLabel + " to enable them on next launch.");
      }
      return EMPTY;
    }
    if(Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) {
      status.accept("Correction discovery found no files. Create " + dirLabel + " to install corrections.");
      return EMPTY;
    }

    final List<Path> files = new ArrayList<>();
    try {
      ReleaseFiles.directory(root);
      collect(root, files);
      for(final String character : CHARACTERS.stream().sorted().toList()) {
        if(files.size() > MAX_FILES) {
          break;
        }
        final Path child = root.resolve(character);
        if(Files.notExists(child, LinkOption.NOFOLLOW_LINKS)) {
          continue;
        }
        try {
          ReleaseFiles.directory(child);
          collect(child, files);
        } catch(final IOException | RuntimeException failure) {
          status.accept("Correction directory ignored: " + character + ". Use an ordinary, readable directory.");
        }
      }
    } catch(final IOException | RuntimeException failure) {
      status.accept("Correction discovery skipped. Use an ordinary, readable " + dirLabel + " directory.");
      return EMPTY;
    }

    if(files.size() > MAX_FILES) {
      status.accept("Correction discovery found more than " + MAX_FILES + " files. Move some outside " + dirLabel + " and restart.");
      return EMPTY;
    }
    status.accept("Correction discovery found " + files.size() + " file(s).");
    final Map<String, List<Candidate>> candidates = new HashMap<>();
    for(final Path path : files.stream().sorted(Comparator.comparing(root::relativize)).toList()) {
      final Path relative = root.relativize(path);
      final String name = displayName(relative);
      try {
        ReleaseFiles.directory(path.getParent());
        final BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if(!ReleaseFiles.ordinary(attrs) || !attrs.isRegularFile()) {
          status.accept("Correction file ignored: " + name + ". Use an ordinary file.");
          continue;
        }
        if(attrs.size() > MAX_FILE_BYTES) {
          status.accept("Correction file ignored: " + name + ". The size limit is 1 MiB per file.");
          continue;
        }
        final byte[] bytes;
        try(final var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
          bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        }
        if(bytes.length > MAX_FILE_BYTES) {
          status.accept("Correction file ignored: " + name + ". The size limit is 1 MiB per file.");
          continue;
        }
        final String contents = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        final JsonObject header = JSON.fromJson(contents, JsonObject.class);
        if(header == null || !"hd-pose-studio-correction".equals(string(header, "format")) || !"battle".equals(string(header, "domain"))) {
          status.accept("Correction file ignored: " + name + ". Export a battle animation correction from HD Pose Studio.");
          continue;
        }
        final var version = header.get("version");
        if(version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber() || version.getAsBigDecimal().compareTo(BigDecimal.ONE) != 0) {
          status.accept("Correction file ignored: " + name + ". This game supports correction version 1. Export the correction again with a compatible HD Pose Studio.");
          continue;
        }
        final String character = string(header, "character");
        if(!CHARACTERS.contains(character) || relative.getNameCount() == 2
            && !relative.getName(0).toString().toLowerCase(Locale.ROOT).equals(character)) {
          status.accept("Correction file ignored: " + name + ". Check the character identity and the character folder.");
          continue;
        }
        candidates.computeIfAbsent(character, ignored -> new ArrayList<>()).add(new Candidate(name, contents, ReleaseFiles.sha256(bytes)));
      } catch(final IOException | RuntimeException failure) {
        status.accept("Correction file ignored: " + name + ". Check that it is a readable UTF-8 JSON file, or export it again.");
      }
    }
    final int pending = candidates.values().stream().mapToInt(List::size).sum();
    status.accept("Correction validation: " + pending + " candidate file(s). The game checks HD body compatibility as each battle body loads and verifies the decoded animation before replay.");
    candidates.replaceAll((character, matches) -> List.copyOf(matches));
    return new UserAnimationCorrections(candidates);
  }

  private static void collect(final Path directory, final List<Path> files) throws IOException {
    try(final var entries = Files.newDirectoryStream(directory, entry -> entry.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(SUFFIX))) {
      for(final Path entry : entries) {
        files.add(entry);
        if(files.size() > MAX_FILES) {
          break;
        }
      }
    }
  }

  private static String string(final JsonObject object, final String key) {
    final var value = object.get(key);
    return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
  }

  private static String displayName(final Path relative) {
    final String name = relative.toString().replace('\\', '/').replaceAll("[\\p{Cntrl}\\p{Cf}]", "?");
    return name.length() > 160 ? name.substring(0, 157) + "..." : name;
  }
}
