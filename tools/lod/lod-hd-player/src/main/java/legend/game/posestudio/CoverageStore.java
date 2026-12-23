package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeMap;

/** Project evidence and append-only decisions, independent of the Scene Explorer cache. */
final class CoverageStore {
  static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final String FORMAT = "hd-pose-studio-coverage";
  private static final long MAX_BYTES = 32L * 1024 * 1024;

  enum Status {
    DISCOVERED("Discovered"), SOURCE("Source available"), HD_ASSET("HD asset available"),
    INTEGRATED("Integrated"), OBSERVED("Runtime observed"), HD_DRAW("HD render verified"),
    APPROVED("Human visually approved"), CORRECTION("Compatible correction available"),
    HIDDEN("Hidden-only observation"), UNVERIFIED("Unverified"), BLOCKED("Blocked"),
    UNAVAILABLE("Source unavailable"), DEFECT("Needs correction"), DEFERRED("Review deferred"),
    WITHDRAWN("Review withdrawn");

    final String label;

    Status(final String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  enum Context { PRODUCTION, CONTROLLED, TEMPORARY_PACKAGE, LIVE_UNKNOWN, DISCOVERY, UNRESOLVED }
  enum Scope { ASSET, ANIMATION, APPEARANCE, SCENE, INVENTORY }
  enum Decision {
    APPROVED("Visually approved"), DEFECT("Needs correction"), DEFERRED("Review deferred"),
    WITHDRAWN("Withdraw or supersede review");

    final String label;

    Decision(final String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return this.label;
    }
  }

  record Target(String id, String entryId, String title, String character, String domain, int disc, int cut,
                String scene, String actor, String model, String animation, String asset, Scope scope, Context context) { }

  record Fact(String id, Target target, List<Status> statuses, String source, String checkpoint,
              String date, String notes) { }

  record Review(String id, Target target, String version, Decision decision, String date, String note) { }

  record Data(String format, int version, List<Fact> facts, List<Review> reviews) {
    Data {
      if(!FORMAT.equals(format) || version != 1) {
        throw new IllegalArgumentException("Unsupported coverage format or version");
      }
      facts = List.copyOf(facts);
      reviews = List.copyOf(reviews);
      final var factIds = new java.util.HashSet<String>();
      for(final Fact fact : facts) {
        validate(fact.target());
        if(fact.id().isBlank() || fact.source().isBlank() || fact.statuses().isEmpty()
          || fact.statuses().stream().anyMatch(Objects::isNull) || !factIds.add(fact.id())) {
          throw new IllegalArgumentException("Invalid or duplicate evidence record");
        }
        Objects.requireNonNull(fact.checkpoint());
        Objects.requireNonNull(fact.date());
        Objects.requireNonNull(fact.notes());
      }
      final var reviewIds = new java.util.HashSet<String>();
      for(final Review review : reviews) {
        validate(review.target());
        if(review.id().isBlank() || review.version().isBlank() || !reviewIds.add(review.id())) {
          throw new IllegalArgumentException("Invalid or duplicate human review");
        }
        Objects.requireNonNull(review.decision());
        java.time.Instant.parse(review.date());
        Objects.requireNonNull(review.note());
      }
    }
  }

  record Loaded(Data data, String warning, boolean writable) { }

  @FunctionalInterface
  interface Change {
    Data apply(Data data) throws IOException;
  }

  private final Path file;
  private final Path backup;

  CoverageStore(final Path file) {
    this.file = file.toAbsolutePath().normalize();
    this.backup = this.file.resolveSibling(this.file.getFileName() + ".bak");
  }

  boolean reserved(final Path destination) throws IOException {
    if(!Files.exists(destination)) {
      return false;
    }
    for(final Path path : List.of(this.file, this.backup, this.file.resolveSibling(this.file.getFileName() + ".lock"))) {
      if(Files.exists(path) && Files.isSameFile(destination, path)) {
        return true;
      }
    }
    return false;
  }

  private static void validate(final Target target) {
    if(target.id().isBlank() || target.title().isBlank() || !List.of("field", "battle").contains(target.domain())
      || target.scope() == null || target.context() == null || target.disc() < 0 || target.cut() < -1) {
      throw new IllegalArgumentException("Invalid coverage target");
    }
    for(final String value : new String[] {target.entryId(), target.character(), target.scene(),
      target.actor(), target.model(), target.animation(), target.asset()}) {
      Objects.requireNonNull(value);
    }
  }

  static Data data(final List<Fact> facts, final List<Review> reviews) {
    return new Data(FORMAT, 1, facts, reviews);
  }

  static Data put(final Data old, final List<Fact> extra) throws IOException {
    final var result = new TreeMap<String, Fact>();
    old.facts().forEach(f -> result.put(f.id(), f));
    for(final Fact f : extra) {
      final Fact previous = result.putIfAbsent(f.id(), f);
      if(previous != null && !previous.equals(f)) {
        // A live bucket keeps its first timestamp and draw evidence. Changed curated facts
        // require a new evidence ID so the original claim stays inspectable.
        if(previous.target().context() == Context.LIVE_UNKNOWN && previous.target().equals(f.target())
          && previous.statuses().equals(f.statuses()) && previous.checkpoint().equals(f.checkpoint())) {
          continue;
        }
        throw new IOException("Evidence ID has two different records: " + f.id());
      }
    }
    return data(List.copyOf(result.values()), old.reviews());
  }

  static Data append(final Data old, final Review review) {
    final var reviews = new ArrayList<>(old.reviews());
    reviews.add(review);
    return data(old.facts(), reviews);
  }

  static List<Fact> projectFacts() throws IOException {
    try(var stream = CoverageStore.class.getResourceAsStream("/coverage/project-v1.json")) {
      if(stream == null) {
        throw new IOException("Bundled project coverage is missing.");
      }
      try(var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
        return JSON.fromJson(JsonParser.parseReader(reader), Data.class).facts();
      }
    } catch(final RuntimeException ex) {
      throw new IOException("Bundled project coverage is invalid.", ex);
    }
  }

  Loaded load() {
    try {
      if(!Files.exists(this.file) && !Files.exists(this.backup)) {
        return new Loaded(data(List.of(), List.of()), "", true);
      }
      return new Loaded(read(this.file), "", true);
    } catch(final IOException primary) {
      try {
        return new Loaded(read(this.backup), "Primary coverage store is unreadable. Recovered the last valid backup.", true);
      } catch(final IOException fallback) {
        return new Loaded(data(List.of(), List.of()), "Coverage store and backup cannot be read. Local writes are disabled. " + primary.getMessage(), false);
      }
    }
  }

  synchronized Loaded change(final Change change) throws IOException {
    checkWritePath(this.file);
    Files.createDirectories(this.file.getParent());
    final Path lockFile = this.file.resolveSibling(this.file.getFileName() + ".lock");
    try(var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        var lock = channel.tryLock()) {
      if(lock == null) {
        throw new IOException("Another Studio is writing coverage. Try again after it finishes.");
      }
      final Loaded loaded = this.load();
      if(!loaded.writable()) {
        throw new IOException(loaded.warning());
      }
      final Data next = change.apply(loaded.data());
      if(next.equals(loaded.data()) && loaded.warning().isEmpty()) {
        return loaded;
      }
      if(!loaded.warning().isEmpty() && Files.exists(this.file)) {
        final Path damaged = Files.createTempFile(this.file.getParent(), "coverage-damaged-", ".json");
        Files.copy(this.file, damaged, StandardCopyOption.REPLACE_EXISTING);
      }
      if(loaded.warning().isEmpty() && Files.exists(this.file)) {
        write(this.backup, JSON.toJson(loaded.data()));
      }
      write(this.file, JSON.toJson(next));
      return new Loaded(next, loaded.warning(), true);
    } catch(final java.nio.channels.OverlappingFileLockException ex) {
      throw new IOException("Another Studio window is writing coverage. Try again after it finishes.", ex);
    }
  }

  private static Data read(final Path path) throws IOException {
    if(Files.size(path) > MAX_BYTES) {
      throw new IOException("Coverage file is too large: " + path);
    }
    try(var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      return Objects.requireNonNull(JSON.fromJson(JsonParser.parseReader(reader), Data.class));
    } catch(final RuntimeException ex) {
      throw new IOException("Invalid coverage file: " + path, ex);
    }
  }

  static void write(final Path file, final String contents) throws IOException {
    checkWritePath(file);
    final Path tmp = Files.createTempFile(file.toAbsolutePath().normalize().getParent(), "coverage-", ".tmp");
    try {
      final byte[] bytes = contents.getBytes(StandardCharsets.UTF_8);
      Files.write(tmp, bytes);
      try(var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  static void checkWritePath(final Path file) throws IOException {
    Path existing = file.toAbsolutePath().normalize();
    while(existing != null && !Files.exists(existing)) {
      existing = existing.getParent();
    }
    if(protectedPath(file.toAbsolutePath().normalize()) || existing != null && protectedPath(existing.toRealPath())) {
      throw new IOException("Refusing to write inside the protected installation.");
    }
  }

  private static boolean protectedPath(final Path path) {
    for(Path folder = path; folder != null; folder = folder.getParent()) {
      if(folder.getFileName() != null && "Severed_Chains_Windows".equalsIgnoreCase(folder.getFileName().toString())
        || Files.isRegularFile(folder.resolve("files/SCUS_944.91")) || Files.isRegularFile(folder.resolve("SCUS_944.91"))) {
        return true;
      }
    }
    return false;
  }

  static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch(final NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }

  static String hash(final String value) {
    return HexFormat.of().formatHex(digest().digest(value.getBytes(StandardCharsets.UTF_8)));
  }
}
