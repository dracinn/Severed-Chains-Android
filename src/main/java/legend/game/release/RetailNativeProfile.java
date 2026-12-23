package legend.game.release;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import static legend.game.release.ReleaseFiles.require;

final class RetailNativeProfile {
  static final String PIN = "d544d6b09893fe9ecc5e97cf5256b113f1b9519747cc0ff223dc6d35da1c4741";
  static final String DART = "characters/dart/models/combat/32";
  static final String DART_SHA = "c8b7ebc75104ccc9fe00f38f51a044b90bdf45fff33d41980f520a41754e30be";
  private static final Set<String> EXCLUDED = Set.of("characters/dart/models/combat.zip", "characters/dart/textures/combat.zip");
  private static final String EXECUTABLE_SHA = "6d4ef81b653878b6d52b172025a47c80fb83ab76e3ca642ce0c6272c57ad2a2b";
  private static final int[] CRC_TABLE = crcTable();
  private final JsonObject expectedTree;
  private final Map<String, Ogg> audio = new HashMap<>();

  private record Ogg(String sha256, int pages, RetailAudio.Expected expected) { }
  private record Entry(Path path, String name, byte[] utf8, long size) { }
  /** {@code sha256} is the reference tree; {@code audioVariants} counts sound audio files that this computer encoded differently. */
  record Result(String sha256, int files, long bytes, long millis, int audioVariants) { }

  @FunctionalInterface
  interface PageCheck {
    void page(int index, long granule, byte[] lacing, byte[] data);
  }

  RetailNativeProfile(final byte[] encoded) throws IOException {
    require(ReleaseFiles.sha256(encoded).equals(PIN), "Untrusted retail native profile");
    final JsonObject profile = JsonParser.parseString(new String(encoded, StandardCharsets.UTF_8)).getAsJsonObject();
    require(profile.get("schema").getAsString().equals("sc-hd-retail-native-profile-v1")
        && profile.get("region").getAsString().equals("NTSC-U") && profile.get("extraction_version").getAsString().equals("5")
        && profile.get("ogg_rule").getAsString().equals("ogg-single-stream-mask-serial-crc-v1"), "Unsupported retail native profile");
    final Set<String> exclusions = new HashSet<>();
    profile.getAsJsonArray("excluded_reference_archives").forEach(path -> exclusions.add(path.getAsString()));
    require(EXCLUDED.equals(exclusions) && profile.getAsJsonObject("exact_native_model").get(DART).getAsString().equals(DART_SHA),
        "Unexpected retail profile exclusions or native Dart identity");
    final Map<String, RetailAudio.Expected> structures = RetailAudio.load(ReleaseRuntime.resource(RetailAudio.RESOURCE));
    profile.getAsJsonObject("ogg_paths").entrySet().forEach(entry -> {
      final var value = entry.getValue().getAsJsonObject();
      this.audio.put(entry.getKey(), new Ogg(value.get("sha256").getAsString(), value.get("pages").getAsInt(), structures.get(entry.getKey())));
    });
    require(structures.keySet().equals(this.audio.keySet()), "Retail audio profiles list different files");
    this.expectedTree = profile.getAsJsonObject("required_tree");
    require(this.audio.size() == 41 && this.expectedTree.get("files").getAsInt() == 114307, "Unexpected retail profile scope");
  }

  static void sentinels(final Path root) throws IOException {
    final Path version = root.resolve("version");
    require(Files.isRegularFile(version, LinkOption.NOFOLLOW_LINKS) && Files.readString(version).strip().equals("5"),
        "Select an extracted version-5 NTSC-U files directory: " + root);
    ReleaseFiles.verifiedMember(root, DART, DART_SHA);
    ReleaseFiles.verifiedMember(root, "player_combat_script", "0f24cd26638b67e658c206ed49bc9f8cc52f87197b021f427fcd9fb0c6fb836b");
    for(final String executable : new String[]{"SCUS_944.91", "SCUS_945.84", "SCUS_945.85", "SCUS_945.86"}) {
      ReleaseFiles.verifiedMember(root, executable, EXECUTABLE_SHA);
    }
  }

  Result verify(final Path root) throws IOException {
    return this.verify(root, message -> { });
  }

  Result verify(final Path root, final Consumer<String> progress) throws IOException {
    final long start = System.nanoTime();
    sentinels(root);
    final var entries = new ArrayList<Entry>();
    Files.walkFileTree(root, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult preVisitDirectory(final Path directory, final BasicFileAttributes attrs) throws IOException {
        require(ReleaseFiles.ordinary(attrs) && attrs.isDirectory(), "Linked native-data directory: " + directory);
        if(directory.getParent() != null && directory.getParent().equals(root)
            && Set.of("patches", "tmp").contains(directory.getFileName().toString())) {
          return FileVisitResult.SKIP_SUBTREE;
        }
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
        require(ReleaseFiles.ordinary(attrs) && attrs.isRegularFile(), "Linked or non-regular native-data entry: " + file);
        final String name = root.relativize(file).toString().replace('\\', '/');
        if(!EXCLUDED.contains(name) && !Set.of("version", ".gitignore").contains(file.getFileName().toString())
            && !name.equals("patches") && !name.equals("tmp")) {
          ReleaseFiles.member(root, name);
          entries.add(new Entry(file, name, name.getBytes(StandardCharsets.UTF_8), attrs.size()));
        }
        return FileVisitResult.CONTINUE;
      }
    });
    entries.sort((left, right) -> Arrays.compareUnsigned(left.utf8(), right.utf8()));
    final int count = this.expectedTree.get("files").getAsInt();
    final Set<String> missingAudio = new TreeSet<>(this.audio.keySet());
    entries.forEach(entry -> missingAudio.remove(entry.name()));
    require(missingAudio.isEmpty(), "Missing converted audio: " + String.join(", ", missingAudio) + ". Extract your original discs again.");
    require(entries.size() == count, "Retail profile expects " + count + " required paths, found " + entries.size() + " in " + root);
    final var tree = ReleaseFiles.digest();
    final Set<String> seenOgg = new HashSet<>();
    long bytes = 0;
    long referenceBytes = 0;
    int checked = 0;
    int audioVariants = 0;
    long lastProgress = System.nanoTime();
    progress.accept("Original game resources: checking " + count + " required files.");
    for(final Entry entry : entries) {
      final Ogg ogg = this.audio.get(entry.name());
      final String checksum;
      long referenceSize = entry.size();
      if(ogg == null) {
        checksum = ReleaseFiles.sha256(entry.path());
      } else {
        try(final var input = new BufferedInputStream(Files.newInputStream(entry.path(), LinkOption.NOFOLLOW_LINKS))) {
          if(!matchesReference(input, entry.name(), ogg.sha256(), ogg.pages(), ogg.expected())) {
            audioVariants++;
            // Every other file must still reproduce the reference tree exactly.
            referenceSize = ogg.expected().size();
          }
        } catch(final IOException e) {
          throw new IOException(entry.name() + ": " + e.getMessage()
              + ". This converted audio file is damaged or incomplete. Extract your original discs again.", e);
        }
        checksum = ogg.sha256();
        seenOgg.add(entry.name());
      }
      require(Files.size(entry.path()) == entry.size(), "Native data changed during verification: " + entry.path());
      tree.update(entry.utf8());
      tree.update(("\t" + referenceSize + "\t" + checksum + "\n").getBytes(StandardCharsets.US_ASCII));
      bytes += entry.size();
      referenceBytes += referenceSize;
      checked++;
      final long now = System.nanoTime();
      if(checked == count || now - lastProgress >= 5_000_000_000L) {
        progress.accept("Original game resources: checked " + checked + " of " + count + " files.");
        lastProgress = now;
      }
    }
    final String hash = HexFormat.of().formatHex(tree.digest());
    require(seenOgg.equals(this.audio.keySet()) && referenceBytes == this.expectedTree.get("bytes").getAsLong()
        && hash.equals(this.expectedTree.get("sha256").getAsString()),
        "Native data does not match the qualified retail profile (tree " + hash + "). Select the original, verified version-5 files root.");
    if(audioVariants != 0) {
      progress.accept("Note: " + audioVariants + " of " + this.audio.size() + " converted audio files differ from the tested copy, "
          + "but they are complete and undamaged. Some computers convert audio slightly differently. Continuing.");
    }
    return new Result(hash, count, bytes, (System.nanoTime() - start) / 1_000_000, audioVariants);
  }

  /** Returns false for a sound file that was encoded differently; throws if the file is damaged or has the wrong length. */
  static boolean matchesReference(final InputStream input, final String name, final String sha256, final int pages,
                                  final RetailAudio.Expected expected) throws IOException {
    final var structure = new RetailAudio.Structure(name, expected);
    if(oggIdentity(input, pages, structure::page).equals(sha256)) {
      return true;
    }
    structure.requireSound();
    return false;
  }

  static String oggIdentity(final InputStream input, final int expectedPages) throws IOException {
    return oggIdentity(input, expectedPages, (index, granule, lacing, data) -> { });
  }

  private static String oggIdentity(final InputStream input, final int expectedPages, final PageCheck check) throws IOException {
    final var digest = ReleaseFiles.digest();
    int serial = 0;
    int pages = 0;
    boolean eos = false;
    boolean continued = false;
    byte[] header;
    while((header = input.readNBytes(27)).length != 0) {
      require(!eos && header.length == 27 && header[0] == 'O' && header[1] == 'g' && header[2] == 'g' && header[3] == 'S'
          && header[4] == 0, "Invalid Ogg page header at page " + pages);
      final int flags = header[5] & 255;
      require((flags & ~7) == 0 && ((flags & 2) != 0) == (pages == 0) && ((flags & 1) != 0) == continued,
          "Invalid Ogg stream flags at page " + pages);
      eos = (flags & 4) != 0;
      final int segments = header[26] & 255;
      final byte[] lacing = input.readNBytes(segments);
      require(lacing.length == segments, "Truncated Ogg lacing at page " + pages);
      int size = 0;
      for(final byte length : lacing) {
        size += length & 255;
      }
      if(segments != 0) {
        continued = (lacing[segments - 1] & 255) == 255;
      }
      final byte[] packet = input.readNBytes(size);
      require(packet.length == size && (!eos || !continued), "Truncated Ogg packet at page " + pages);
      final ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
      if(pages == 0) {
        serial = fields.getInt(14);
      }
      require(fields.getInt(14) == serial, "Incoherent Ogg serial at page " + pages);
      require(fields.getInt(18) == pages, "Out-of-order Ogg page " + pages);
      final int crc = fields.getInt(22);
      fields.putInt(22, 0);
      require(crc(crc(crc(0, header), lacing), packet) == crc, "Invalid Ogg CRC at page " + pages);
      fields.putInt(14, 0);
      digest.update(header);
      digest.update(lacing);
      digest.update(packet);
      check.page(pages, fields.getLong(6), lacing, packet);
      pages++;
    }
    require(pages != 0 && eos && pages == expectedPages, "Unexpected Ogg page count or missing final flag");
    return HexFormat.of().formatHex(digest.digest());
  }

  private static int[] crcTable() {
    final int[] table = new int[256];
    for(int index = 0; index < table.length; index++) {
      int value = index << 24;
      for(int bit = 0; bit < 8; bit++) {
        value = (value << 1) ^ (value < 0 ? 0x04c11db7 : 0);
      }
      table[index] = value;
    }
    return table;
  }

  private static int crc(int value, final byte[] bytes) {
    for(final byte b : bytes) {
      value = (value << 8) ^ CRC_TABLE[(value >>> 24) ^ (b & 255)];
    }
    return value;
  }
}
