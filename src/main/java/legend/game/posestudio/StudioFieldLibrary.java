package legend.game.posestudio;

import legend.game.combat.hd.FieldFamilyCatalog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every native animation that the user's own game files give to a model of a field family, found the way the game loads a submap: each cut of {@code SUBMAP/NEWROOT.RDT} names a bank, each bank holds up to
 * 20 objects of one model plus 32 animation slots. Animations are identified by the content of the file, so the same motion used in many cuts or under different slot numbers is one entry that keeps every use.
 * Presence in a bank is an upper bound on what the scene scripts actually play. Nothing is written to the game files.
 */
final class StudioFieldLibrary {
  private static final int CUTS = 0x400;
  private static final int OBJECTS = 20;
  private static final int SLOTS = 32;
  private static final int MEMBERS_PER_OBJECT = SLOTS + 1;

  /** One place an animation is loaded: a bank, the object in it, the slot number and the cuts that load the bank. */
  record Use(String bank, int object, int slot, List<Integer> cuts) { }

  /** One distinct animation of one form. {@code file} is the first resolved member in bank order. */
  record Motion(String form, String sha256, Path file, List<Use> uses) {
    Set<Integer> cuts() {
      final Set<Integer> out = new TreeSet<>();
      this.uses.forEach(use -> out.addAll(use.cuts()));
      return out;
    }
  }

  /** A slot that names an animation which cannot be used: {@code missing} (no file) or {@code unsupported} (does not decode for the form's skeleton). */
  record Problem(String form, String kind, String bank, int object, int slot, String detail) { }

  /** {@code formCuts} lists the cuts that load each form's model; {@code emptySlots} counts slots the game leaves empty. */
  record Index(List<Motion> motions, List<Problem> problems, Map<String, Set<Integer>> formCuts, int emptySlots) {
    Motion motion(final String form, final String sha256) {
      return this.motions.stream().filter(m -> m.form().equals(form) && m.sha256().equals(sha256)).findFirst().orElse(null);
    }
  }

  private static final Index EMPTY = new Index(List.of(), List.of(), Map.of(), 0);
  private static final Map<String, Index> CACHE = new ConcurrentHashMap<>();

  private StudioFieldLibrary() { }

  /** The index of {@code files}; empty when the submap table is not there. Scanned once for each game-files folder and table revision. */
  static Index of(final FieldFamilyCatalog.Family family, final Path files) throws IOException {
    if(family == null || files == null || !Files.isRegularFile(files.resolve("SUBMAP/NEWROOT.RDT"))) {
      return EMPTY;
    }
    final Path table = files.resolve("SUBMAP/NEWROOT.RDT").toRealPath();
    final String key = family.id() + '|' + table + '|' + Files.size(table) + '|' + Files.getLastModifiedTime(table).toMillis();
    final Index cached = CACHE.get(key);
    if(cached != null) {
      return cached;
    }
    final Index index = scan(family, files);
    CACHE.put(key, index);
    return index;
  }

  static Index scan(final FieldFamilyCatalog.Family family, final Path files) throws IOException {
    final NativeResourceFiles resources = new NativeResourceFiles(files);
    final ByteBuffer table = ByteBuffer.wrap(resources.read("SUBMAP/NEWROOT.RDT")).order(ByteOrder.LITTLE_ENDIAN);
    if(table.limit() < CUTS * 8) {
      throw new IOException("The retail submap cut table is truncated.");
    }
    // Keyed so that banks are visited disc by disc in numeric order, which makes the representative file of each motion deterministic.
    final TreeMap<Integer, TreeSet<Integer>> banks = new TreeMap<>();
    for(int cut = 0; cut < CUTS; cut++) {
      final int record = cut * 8;
      if(table.getShort(record) == 0 && table.getShort(record + 2) == (short)0xffff && table.getShort(record + 6) == 0) {
        continue;
      }
      // Both references of a cut record can be live, depending on the chapter.
      for(int variant = 0; variant < 2; variant++) {
        final int member = table.getShort(record + variant * Short.BYTES) & 0xffff;
        final int disc = (member >>> 13) + 1;
        if(disc <= 4 && (member & 0x1fff) != 0) {
          banks.computeIfAbsent(disc * 100_000 + (member & 0x1fff) * 3 + 5, ignored -> new TreeSet<>()).add(cut);
        }
      }
    }
    final Map<String, Motion> motions = new LinkedHashMap<>();
    final Map<String, List<Use>> uses = new HashMap<>();
    final Map<String, Set<Integer>> formCuts = new LinkedHashMap<>();
    final List<Problem> problems = new ArrayList<>();
    final Map<String, String> modelHashes = new HashMap<>();
    int empty = 0;
    for(final var entry : banks.entrySet()) {
      final String bank = "SECT/DRGN" + (20 + entry.getKey() / 100_000) + ".BIN/" + entry.getKey() % 100_000;
      if(!Files.isDirectory(resources.path(bank))) {
        continue;
      }
      final Map<Integer, Integer> members = resources.memberMap(bank);
      for(int object = 0; object < OBJECTS; object++) {
        final String model = resources.member(bank, members, object * MEMBERS_PER_OBJECT);
        if(model == null) {
          continue;
        }
        String modelHash = modelHashes.get(model);
        if(modelHash == null) {
          modelHash = StudioCharacterGlb.sha256(resources.read(model));
          modelHashes.put(model, modelHash);
        }
        final FieldFamilyCatalog.Form form = family.formByModel(modelHash);
        if(form == null) {
          continue;
        }
        formCuts.computeIfAbsent(form.id(), ignored -> new TreeSet<>()).addAll(entry.getValue());
        for(int slot = 0; slot < SLOTS; slot++) {
          final int logical = object * MEMBERS_PER_OBJECT + 1 + slot;
          final String physical = resources.member(bank, members, logical);
          if(physical == null) {
            if(members.getOrDefault(logical, -1) >= 0) {
              problems.add(new Problem(form.id(), "missing", bank, object, slot, "The indexed animation member is not in the game files."));
            } else {
              empty++;
            }
            continue;
          }
          final String hash;
          try {
            hash = StudioNativeReference.inspectClip(resources.read(physical), form.parts()).sha256();
          } catch(final IOException | IllegalArgumentException unusable) {
            problems.add(new Problem(form.id(), "unsupported", bank, object, slot, unusable.getMessage()));
            continue;
          }
          final String key = form.id() + ':' + hash;
          if(!motions.containsKey(key)) {
            final List<Use> list = new ArrayList<>();
            uses.put(key, list);
            motions.put(key, new Motion(form.id(), hash, resources.path(physical), list));
          }
          uses.get(key).add(new Use(bank, object, slot, List.copyOf(entry.getValue())));
        }
      }
    }
    final List<Motion> ordered = new ArrayList<>();
    for(final FieldFamilyCatalog.Form form : family.forms()) {
      motions.values().stream().filter(m -> m.form().equals(form.id()))
        .forEach(m -> ordered.add(new Motion(m.form(), m.sha256(), m.file(), List.copyOf(m.uses()))));
    }
    return new Index(List.copyOf(ordered), List.copyOf(problems), Map.copyOf(formCuts), empty);
  }

  /** Display name of a family form. */
  static String label(final String form) {
    return switch(form) {
      case "standing" -> "Standing";
      case "sword" -> "Sword-equipped";
      case "detailed" -> "Detailed";
      case "low" -> "Low-detail";
      case "cut12" -> "Scene model 12";
      case "cut112" -> "Scene model 112 (sword)";
      case "cut227" -> "Scene model 227";
      case "cut460" -> "Scene model 460";
      case "ax" -> "Ax";
      default -> form;
    };
  }
}
