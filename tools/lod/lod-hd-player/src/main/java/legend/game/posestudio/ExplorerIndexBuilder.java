package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;
import legend.game.posestudio.ExplorerIndex.Label;
import legend.game.posestudio.ExplorerIndex.Source;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Phase 13: builds the Scene Explorer inventory from records that already exist; it extracts nothing and writes nothing but the cache file (through {@link ExplorerStore}). Sources, in order of authority:
 * <ol>
 * <li>the character catalog ({@code catalog.json}, written by tools/charactercatalog from the game's own files): every field model, where it is loaded, which cuts load it, verified identity;</li>
 * <li>the community TLoD Assets Manager database (names of locations and objects, animation slots, battle characters, Additions): evidence, not verification, always labelled as community data;</li>
 * <li>the Studio's own rigs ({@code bind.json}), exported battle clips (header fields only), imported characters (profile) and packages;</li>
 * <li>read-only stat checks of the game's extracted files (is a scene file a populated folder, a zero-byte placeholder, or absent).</li>
 * </ol>
 * Unknown stays unknown: a model without a verified or community name is listed as unidentified, never named from a guess.
 */
public final class ExplorerIndexBuilder {
  /** Where each source lives. Every path is read only. */
  public record Roots(Path workspace, Path gameFiles, Path catalogJson, Path communityDb, Path aiModels, List<Path> clipRoots, List<Path> importedRoots, List<Path> packageRoots) {
    public static Roots defaults(final Path workspace) {
      final Path ws = workspace.toAbsolutePath().normalize();
      final Path out = ws.resolve("pose-studio").resolve("outputs");
      final String clipExtra = System.getProperty("posestudio.explorer.clipRoots", "");
      final String impExtra = System.getProperty("posestudio.explorer.importedRoots", "");
      final String pkgExtra = System.getProperty("posestudio.explorer.packageRoots", "");
      return new Roots(ws, StudioNativeReference.locateGameFiles(),
        ws.resolve("engine/Severed-Chains/trellis-evidence/skinned/character-catalog-v1/catalog.json"),
        ws.resolve("third_party/TLoD-Assets-Manager/Databases"), ws.resolve("AI_Models"),
        withExtra(out.resolve("battle-clips"), clipExtra), withExtra(out.resolve("imported-characters"), impExtra), withExtra(out.resolve("character-packages"), pkgExtra));
    }

    private static List<Path> withExtra(final Path def, final String extra) {
      final List<Path> l = new ArrayList<>(List.of(def));
      for(final String s : extra.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
        if(!s.isBlank()) {
          l.add(Path.of(s.trim()).toAbsolutePath().normalize());
        }
      }
      return l;
    }
  }

  /** Progress and cancellation. Both are polled, never blocking. */
  public interface Sink {
    void progress(String phase, double fraction);

    boolean cancelled();

    Sink NONE = new Sink() {
      @Override
      public void progress(final String phase, final double fraction) { }

      @Override
      public boolean cancelled() {
        return false;
      }
    };
  }

  private static final long HASH_LIMIT = 16L * 1024 * 1024;
  private static final long CATALOG_LIMIT = 256L * 1024 * 1024;
  private static final Pattern ARCH = Pattern.compile("DRGN2([1-4])");
  private static final Pattern BANK_REF = Pattern.compile("(DRGN2\\d)\\.BIN/(\\d+)");

  private final Roots roots;
  private final Sink sink;

  public ExplorerIndexBuilder(final Roots roots, final Sink sink) {
    this.roots = roots;
    this.sink = sink == null ? Sink.NONE : sink;
  }

  private void check(final String phase, final double f) {
    this.sink.progress(phase, f);
    if(this.sink.cancelled()) {
      throw new CancellationException("Indexing cancelled.");
    }
  }

  // ---------------------------------------------------------------------------------------------- fingerprints

  /** Cheap signature of every input (hashes of small files, stats of folders). Equal signatures mean the cached index is still valid. */
  public List<Source> fingerprint() {
    final List<Source> out = new ArrayList<>();
    out.add(fileSource("catalog", this.roots.catalogJson(), "file"));
    out.add(folderSource("community-submaps", this.roots.communityDb().resolve("SubMaps"), ".csv", 6));
    out.add(folderSource("community-battle", this.roots.communityDb().resolve("Battle"), ".csv", 4));
    out.add(rigFolderSource("rigs", this.roots.aiModels()));
    for(int i = 0; i < this.roots.clipRoots().size(); i++) {
      out.add(folderSource("clips-" + i, this.roots.clipRoots().get(i), ".anim.json", 4));
    }
    for(int i = 0; i < this.roots.importedRoots().size(); i++) {
      out.add(folderSource("imported-" + i, this.roots.importedRoots().get(i), ".json", 3));
    }
    for(int i = 0; i < this.roots.packageRoots().size(); i++) {
      out.add(folderSource("packages-" + i, this.roots.packageRoots().get(i), "package.json", 3));
    }
    final Path gf = this.roots.gameFiles();
    out.add(new Source("gamefiles", gf == null ? "" : norm(gf), "stat", gf != null && Files.isDirectory(gf.resolve("SECT")) ? 1 : 0, "", 0));
    return out;
  }

  private static String norm(final Path p) {
    return p.toAbsolutePath().normalize().toString().replace('\\', '/');
  }

  private static String sha(final Path file) throws IOException {
    try(var in = Files.newInputStream(file)) {
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      final byte[] buf = new byte[1 << 16];
      int n;
      while((n = in.read(buf)) > 0) {
        md.update(buf, 0, n);
      }
      return hex(md.digest());
    } catch(final java.security.NoSuchAlgorithmException ex) {
      throw new IOException(ex);
    }
  }

  private static String hex(final byte[] b) {
    final StringBuilder s = new StringBuilder();
    for(final byte x : b) {
      s.append(String.format("%02x", x));
    }
    return s.toString();
  }

  private static Source fileSource(final String id, final Path file, final String kind) {
    try {
      if(!Files.isRegularFile(file)) {
        return new Source(id, norm(file), kind, -1, "", 0);
      }
      final long size = Files.size(file);
      return new Source(id, norm(file), kind, size, size <= HASH_LIMIT ? sha(file) : "", 0);
    } catch(final IOException ex) {
      return new Source(id, norm(file), kind, -1, "", 0);
    }
  }

  /** A folder signature: SHA-256 over (relative path, size, content hash) of every matching file, in sorted order. */
  private static Source folderSource(final String id, final Path dir, final String suffix, final int depth) {
    if(!Files.isDirectory(dir)) {
      return new Source(id, norm(dir), "folder", -1, "", 0);
    }
    try(Stream<Path> w = Files.walk(dir, depth)) {
      final List<Path> files = w.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(suffix)).sorted().toList();
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      long total = 0;
      for(final Path f : files) {
        final long size = Files.size(f);
        total += size;
        md.update((dir.relativize(f).toString().replace('\\', '/') + ":" + size + ":" + (size <= HASH_LIMIT ? sha(f) : "big") + "\n").getBytes(StandardCharsets.UTF_8));
      }
      return new Source(id, norm(dir), "folder", total, hex(md.digest()), files.size());
    } catch(final IOException | java.security.NoSuchAlgorithmException ex) {
      return new Source(id, norm(dir), "folder", -2, "", 0);
    }
  }

  private static Source rigFolderSource(final String id, final Path aiModels) {
    if(!Files.isDirectory(aiModels)) {
      return new Source(id, norm(aiModels), "folder", -1, "", 0);
    }
    try(Stream<Path> w = Files.walk(aiModels, 6)) {
      final List<Path> files = w.filter(p -> {
        final String n = p.getFileName().toString();
        return Files.isRegularFile(p) && (n.equals("bind.json") || n.equals("attach.json"));
      }).sorted().toList();
      final MessageDigest md = MessageDigest.getInstance("SHA-256");
      long total = 0;
      for(final Path f : files) {
        final long size = Files.size(f);
        total += size;
        final Path d = f.getParent();
        md.update((aiModels.relativize(f).toString().replace('\\', '/') + ":" + size + ":" + sha(f) + ":" + Files.isRegularFile(d.resolve("mesh.trls")) + Files.isRegularFile(d.resolve("native-weights.bin")) + "\n").getBytes(StandardCharsets.UTF_8));
      }
      return new Source(id, norm(aiModels), "folder", total, hex(md.digest()), files.size());
    } catch(final IOException | java.security.NoSuchAlgorithmException ex) {
      return new Source(id, norm(aiModels), "folder", -2, "", 0);
    }
  }

  // ---------------------------------------------------------------------------------------------- build

  private final Map<String, Entry> out = new TreeMap<>();
  private final Map<String, String> notes = new TreeMap<>();

  private void put(final Entry e) {
    this.out.put(e.id(), e);
  }

  private static List<Label> labels(final Label... l) {
    return List.of(l);
  }

  private static Entry group(final String id, final String parent, final String title, final String subtitle, final String order) {
    final Map<String, String> a = new TreeMap<>();
    a.put("order", order);
    return new Entry(id, Kind.GROUP, parent, title, subtitle, 0, -1, "", "", labels(Label.METADATA), a, List.of());
  }

  /** Builds the full index. Throws {@link CancellationException} when cancelled (nothing is written then). */
  public ExplorerIndex build() throws IOException {
    this.out.clear();
    this.notes.clear();
    final List<Source> sources = this.fingerprint();
    this.check("Preparing", 0.0);

    put(group("root:field", null, "Field scenes", "Cuts of the original submaps, by disc", "1"));
    put(group("root:characters", null, "Characters", "Each character with its field models, battle models and imported versions", "2"));
    put(group("root:battle", null, "Battle", "Battle characters, Additions and stages", "3"));
    put(group("root:other", null, "Enemies, bosses and weapons", "Discovery entries", "4"));
    put(group("root:imported", null, "Imported characters and packages", "Studio-only imports and development packages", "5"));
    put(group("group:unidentified", "root:characters", "Unidentified field models", "No verified or agreed community name; shown by fingerprint, never guessed", "zzz"));

    this.check("Reading Studio rigs", 0.05);
    final Rigs rigs = this.scanRigs();
    this.check("Reading the community database", 0.12);
    final Community community = this.readCommunity();
    this.check("Reading the character catalog", 0.25);
    this.buildField(rigs, community);
    this.check("Reading battle data", 0.65);
    final List<Clip> clips = this.readClips();
    this.buildBattle(rigs, community, clips);
    this.check("Reading enemies and stages", 0.82);
    this.buildOther(community, rigs);
    this.check("Reading imported characters", 0.9);
    this.buildImported();
    this.check("Linking characters", 0.95);
    this.buildCharacters();
    this.check("Finishing", 0.99);

    this.notes.put("indexer", ExplorerIndex.INDEXER);
    this.notes.put("entries", Integer.toString(this.out.size()));
    final Map<String, Integer> byKind = new TreeMap<>();
    for(final Entry e : this.out.values()) {
      byKind.merge(e.kind().name(), 1, Integer::sum);
    }
    for(final Map.Entry<String, Integer> k : byKind.entrySet()) {
      this.notes.put("count." + k.getKey(), Integer.toString(k.getValue()));
    }
    return new ExplorerIndex(new ArrayList<>(this.out.values()), sources, this.notes);
  }

  // ---------------------------------------------------------------------------------------------- rigs

  record Rig(String spec, String domain, Path dir, int bindVersion, String nativeSha, int priority) { }

  static final class Rigs {
    final Map<String, List<Rig>> bySha = new TreeMap<>();
    final List<Path> weapons = new ArrayList<>();

    Rig best(final String sha, final String domainWanted) {
      final List<Rig> l = this.bySha.get(sha);
      if(l == null) {
        return null;
      }
      Rig first = null;
      for(final Rig r : l) {
        if(domainWanted != null && !domainWanted.equals(r.domain())) {
          continue;
        }
        if(first == null || r.priority() > first.priority()) {
          first = r;
        }
      }
      return first;
    }
  }

  private Rigs scanRigs() throws IOException {
    final Rigs rigs = new Rigs();
    final Path ai = this.roots.aiModels();
    if(!Files.isDirectory(ai)) {
      this.notes.put("warning.rigs", "AI_Models folder not found: " + norm(ai));
      return rigs;
    }
    final List<Path> binds;
    try(Stream<Path> w = Files.walk(ai, 6)) {
      binds = w.filter(p -> Files.isRegularFile(p) && (p.getFileName().toString().equals("bind.json") || p.getFileName().toString().equals("attach.json"))).sorted().toList();
    }
    for(final Path f : binds) {
      final Path d = f.getParent();
      final String rel = ai.relativize(d).toString().replace('\\', '/');
      if(!Files.isRegularFile(d.resolve("mesh.trls"))) {
        continue;
      }
      if(f.getFileName().toString().equals("attach.json")) {
        rigs.weapons.add(d);
        continue;
      }
      if(!Files.isRegularFile(d.resolve("native-weights.bin"))) {
        continue;   // a bind record without the runtime weights is not openable by the Studio
      }
      try {
        final JsonObject b = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
        final String sha = b.has("native_sha256") ? b.get("native_sha256").getAsString() : "";
        if(sha.length() != 64) {
          continue;
        }
        final int ver = b.has("version") ? b.get("version").getAsInt() : 3;
        final String spec = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
        final String lower = rel.toLowerCase(Locale.ROOT);
        final String domain = lower.contains("/battle/") || lower.contains("battle") && !lower.contains("/field/") ? "battle" : "field";
        final String leaf = d.getFileName().toString();
        final int pref = leaf.equals("runtime-rig-v3") ? 1 : BattleAssetCatalog.rigPriority(spec, leaf);
        rigs.bySha.computeIfAbsent(sha, k -> new ArrayList<>()).add(new Rig(spec, domain, d, ver, sha, pref));
      } catch(final RuntimeException ex) {
        this.notes.put("warning.rig." + rel, "unreadable bind.json: " + ex.getMessage());
      }
    }
    return rigs;
  }

  // ---------------------------------------------------------------------------------------------- community database

  record CommunityObject(String location, String name, String arch, int bank, int fileIndex, String anims) { }

  record BattleRow(String name, String modelPath, String idleAnims, String additionFile, String additionAnims, String texture, String rawLine) { }

  static final class Community {
    final Map<String, TreeSet<String>> locationsByBank = new HashMap<>();
    final Map<String, CommunityObject> objectByKey = new HashMap<>();
    final Map<String, List<BattleRow>> battleByModel = new TreeMap<>();   // "Albert_Normal" -> rows
    int objectRows;
    int unparsableRows;
  }

  static String bankKey(final String arch, final int bank) {
    return arch + "/" + bank;
  }

  static String objectKey(final String arch, final int bank, final int fileIndex) {
    return arch + "/" + bank + "/" + fileIndex;
  }

  private Community readCommunity() throws IOException {
    final Community c = new Community();
    final Path db = this.roots.communityDb();
    final Path sub = db.resolve("SubMaps");
    if(Files.isDirectory(sub)) {
      final List<Path> objs;
      try(Stream<Path> w = Files.walk(sub, 6)) {
        objs = w.filter(p -> p.getFileName().toString().equals("Objects.csv")).sorted().toList();
      }
      int i = 0;
      for(final Path p : objs) {
        if((i++ & 63) == 0) {
          this.check("Reading the community database", 0.12 + 0.12 * i / Math.max(1, objs.size()));
        }
        final String loc = sub.relativize(p.getParent()).toString().replace('\\', '/');
        for(final List<String> row : csv(p)) {
          if(row.size() < 4) {
            c.unparsableRows++;
            continue;
          }
          final Matcher m = BANK_REF.matcher(row.get(1).trim());
          if(!m.matches()) {
            c.unparsableRows++;
            continue;
          }
          final int bank = Integer.parseInt(m.group(2)), fileIndex = parseInt(row.get(2).trim(), -1);
          final String arch = m.group(1);
          c.locationsByBank.computeIfAbsent(bankKey(arch, bank), k -> new TreeSet<>()).add(loc);
          if(fileIndex >= 0) {
            c.objectByKey.putIfAbsent(objectKey(arch, bank, fileIndex), new CommunityObject(loc, row.get(0).trim(), arch, bank, fileIndex, row.get(3).trim()));
          }
          c.objectRows++;
        }
        // The Environment.csv of the same folder names the scene file (bank - 1): its location is the same folder.
        final Path env = p.getParent().resolve("Environment.csv");
        if(Files.isRegularFile(env)) {
          for(final List<String> row : csv(env)) {
            if(row.size() >= 2) {
              final Matcher m = BANK_REF.matcher(row.get(1).trim());
              if(m.matches()) {
                c.locationsByBank.computeIfAbsent(bankKey(m.group(1), Integer.parseInt(m.group(2)) + 1), k -> new TreeSet<>()).add(loc);
              }
            }
          }
        }
      }
    } else {
      this.notes.put("warning.community", "community database not found: " + norm(sub));
    }
    final Path chars = db.resolve("Battle").resolve("Characters");
    if(Files.isDirectory(chars)) {
      try(Stream<Path> w = Files.list(chars)) {
        for(final Path p : w.filter(x -> x.getFileName().toString().endsWith(".csv")).sorted().toList()) {
          final String key = p.getFileName().toString().replaceFirst("\\.csv$", "");
          final List<BattleRow> rows = new ArrayList<>();
          for(final List<String> r : csv(p)) {
            if(r.size() < 8) {
              c.unparsableRows++;
              continue;
            }
            rows.add(new BattleRow(r.get(0).trim(), r.get(1).trim(), r.get(4).trim(), r.get(5).trim(), r.get(6).trim(), r.get(7).trim(), String.join(",", r)));
          }
          c.battleByModel.put(key, rows);
        }
      }
    } else {
      this.notes.put("warning.battle", "community battle character data not found: " + norm(chars));
    }
    return c;
  }

  private static int parseInt(final String s, final int d) {
    try {
      return Integer.parseInt(s);
    } catch(final NumberFormatException ex) {
      return d;
    }
  }

  /** A small RFC 4180 reader (quotes, commas in quotes); a bad file yields what was readable. */
  static List<List<String>> csv(final Path p) {
    final List<List<String>> rows = new ArrayList<>();
    try(Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
      final BufferedReader br = new BufferedReader(r);
      String line;
      boolean first = true;
      while((line = br.readLine()) != null) {
        if(first && !line.isEmpty() && line.charAt(0) == '\uFEFF') {
          line = line.substring(1);
        }
        first = false;
        if(line.isBlank()) {
          continue;
        }
        final List<String> cells = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        boolean q = false;
        for(int i = 0; i < line.length(); i++) {
          final char ch = line.charAt(i);
          if(q) {
            if(ch == '"') {
              if(i + 1 < line.length() && line.charAt(i + 1) == '"') {
                cur.append('"');
                i++;
              } else {
                q = false;
              }
            } else {
              cur.append(ch);
            }
          } else if(ch == '"') {
            q = true;
          } else if(ch == ',') {
            cells.add(cur.toString());
            cur.setLength(0);
          } else {
            cur.append(ch);
          }
        }
        cells.add(cur.toString());
        rows.add(cells);
      }
    } catch(final IOException ex) {
      // an unreadable file contributes nothing; the source fingerprint already records it
    }
    return rows;
  }

  // ---------------------------------------------------------------------------------------------- field scenes

  private enum Env { UNCHECKED, ABSENT, EMPTY_FILE, FOLDER, FILE }

  private record EnvStatus(Env env, long size, int members) { }

  private final Map<String, EnvStatus> envCache = new HashMap<>();
  private final Map<String, Boolean> bankCache = new HashMap<>();

  private EnvStatus sceneFile(final String arch, final int bank) {
    return this.envCache.computeIfAbsent(bankKey(arch, bank), k -> {
      final Path gf = this.roots.gameFiles();
      if(gf == null || !Files.isDirectory(gf.resolve("SECT"))) {
        return new EnvStatus(Env.UNCHECKED, 0, 0);
      }
      final Path p = gf.resolve("SECT").resolve(arch + ".BIN").resolve(Integer.toString(bank - 1));
      try {
        if(Files.isDirectory(p)) {
          try(Stream<Path> l = Files.list(p)) {
            return new EnvStatus(Env.FOLDER, 0, (int)l.count());
          }
        }
        if(Files.isRegularFile(p)) {
          final long size = Files.size(p);
          return new EnvStatus(size == 0 ? Env.EMPTY_FILE : Env.FILE, size, 0);
        }
      } catch(final IOException ex) {
        return new EnvStatus(Env.ABSENT, 0, 0);
      }
      return new EnvStatus(Env.ABSENT, 0, 0);
    });
  }

  private boolean modelBankExists(final String arch, final int bank) {
    return this.bankCache.computeIfAbsent(bankKey(arch, bank), k -> {
      final Path gf = this.roots.gameFiles();
      return gf != null && Files.isDirectory(gf.resolve("SECT").resolve(arch + ".BIN").resolve(Integer.toString(bank)));
    });
  }

  private static String envText(final String arch, final int bank, final EnvStatus s) {
    final String where = arch + ".BIN/" + (bank - 1);
    return switch(s.env()) {
      case UNCHECKED -> where + ": not checked (the game's extracted files were not found)";
      case ABSENT -> where + ": absent from the extracted files";
      case EMPTY_FILE -> where + ": zero-byte placeholder (no scene data on this disc)";
      case FOLDER -> where + ": scene folder with " + s.members() + " files";
      case FILE -> where + ": a " + s.size() + "-byte file, not the scene folder the engine loads";
    };
  }

  static int discOf(final String arch) {
    final Matcher m = ARCH.matcher(arch == null ? "" : arch);
    return m.matches() ? Integer.parseInt(m.group(1)) : 0;
  }

  static String locationText(final String loc) {
    // "DRGN21/Bale/Barn" -> "Bale / Barn"
    final String[] parts = loc.split("/");
    final StringBuilder b = new StringBuilder();
    for(int i = 1; i < parts.length; i++) {
      if(i > 1) {
        b.append(" / ");
      }
      b.append(parts[i].replace('_', ' '));
    }
    return b.length() == 0 ? loc : b.toString();
  }

  private record Actor(String sha, String sha8, String modelName, String nameSource, String characterKey, String communityName, String communitySuggested, int modelIdx, String arch, int bank, String kinds, String anims, String location) { }

  private void buildField(final Rigs rigs, final Community community) throws IOException {
    final Path catalogJson = this.roots.catalogJson();
    if(!Files.isRegularFile(catalogJson)) {
      this.notes.put("warning.catalog", "character catalog not found: " + norm(catalogJson) + " (build it with tools/charactercatalog/catalog.py)");
      return;
    }
    if(Files.size(catalogJson) > CATALOG_LIMIT) {
      this.notes.put("warning.catalog", "character catalog is larger than the safety limit and was not read");
      return;
    }
    final JsonObject cat;
    try {
      cat = JsonParser.parseString(Files.readString(catalogJson, StandardCharsets.UTF_8)).getAsJsonObject();
    } catch(final RuntimeException ex) {
      this.notes.put("warning.catalog", "character catalog damaged: " + ex.getMessage());
      return;
    }
    final JsonArray models = cat.has("models") && cat.get("models").isJsonArray() ? cat.getAsJsonArray("models") : new JsonArray();
    final Map<String, List<Actor>> cutActors = new TreeMap<>();     // "d:cut" -> actors
    final Map<String, TreeSet<String>> cutBanks = new TreeMap<>();   // "d:cut" -> "arch/bank kind"
    int idx = 0;
    for(final JsonElement me : models) {
      if((idx++ & 31) == 0) {
        this.check("Reading the character catalog", 0.25 + 0.4 * idx / Math.max(1, models.size()));
      }
      final JsonObject m = me.getAsJsonObject();
      final String sha = s(m, "sha"), sha8 = s(m, "sha8");
      final String name = s(m, "name"), nameSource = s(m, "name_source"), character = s(m, "character"), suggested = s(m, "community_suggested");
      final String confidence = s(m, "community_confidence");
      final boolean verified = !name.isEmpty() && !nameSource.isEmpty();
      final String charKey = !character.isEmpty() ? character.toLowerCase(Locale.ROOT) : (!suggested.isEmpty() && (confidence.equals("high") || confidence.equals("medium")) ? suggested.toLowerCase(Locale.ROOT) : "");
      final Set<Integer> discs = new TreeSet<>();
      final TreeSet<Integer> cuts = new TreeSet<>();
      if(m.has("locations") && m.get("locations").isJsonArray()) {
        for(final JsonElement le : m.getAsJsonArray("locations")) {
          final JsonObject l = le.getAsJsonObject();
          final String arch = s(l, "arch");
          final int bank = l.get("bank").getAsInt(), modelIdx = l.get("model").getAsInt();
          final int disc = discOf(arch);
          discs.add(disc);
          final StringBuilder kinds = new StringBuilder();
          if(l.has("kinds")) {
            for(final JsonElement k : l.getAsJsonArray("kinds")) {
              kinds.append(kinds.length() > 0 ? "+" : "").append(k.getAsString());
            }
          }
          final CommunityObject co = community.objectByKey.get(objectKey(arch, bank, modelIdx * 33));
          final String comName = co == null ? "" : co.name();
          final String anims = co == null ? "" : co.anims();
          final String loc = co == null ? "" : co.location();
          final Actor a = new Actor(sha, sha8, name, nameSource, charKey, comName, suggested, modelIdx, arch, bank, kinds.toString(), anims, loc);
          if(l.has("cuts")) {
            for(final JsonElement ce : l.getAsJsonArray("cuts")) {
              final int cut = ce.getAsInt();
              cuts.add(cut);
              final String key = disc + ":" + cut;
              cutActors.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
              cutBanks.computeIfAbsent(key, k -> new TreeSet<>()).add(arch + "/" + bank + " " + kinds);
            }
          }
        }
      }
      // the field model entry (one per distinct native file)
      final Rig rig = rigs.best(sha, "field");
      final Map<String, String> at = new TreeMap<>();
      at.put("native_sha256", sha);
      at.put("fingerprint8", sha8);
      at.put("parts", s(m, "parts"));
      at.put("vertices", s(m, "verts"));
      at.put("faces", s(m, "faces"));
      at.put("catalog_status", s(m, "status"));
      at.put("bound_by", s(m, "bound_by"));
      at.put("identity_confidence", s(m, "identity_confidence"));
      at.put("name_source", nameSource.isEmpty() ? "none" : nameSource);
      at.put("community_suggested", suggested);
      at.put("community_confidence", confidence);
      at.put("host_cuts", compact(cuts));
      at.put("host_cut_count", Integer.toString(cuts.size()));
      at.put("discs", discs.toString());
      at.put("character_key", charKey);
      final List<Label> lab = new ArrayList<>(List.of(Label.METADATA, Label.SOURCE));
      if(rig != null) {
        lab.add(Label.SUPPORTED);
        at.put("rigDir", norm(rig.dir()));
        at.put("rigSpec", rig.spec().toLowerCase(Locale.ROOT));
        at.put("rigVersion", Integer.toString(rig.bindVersion()));
        final List<Rig> all = rigs.bySha.get(sha);
        if(all != null && all.size() > 1) {
          final TreeSet<String> alt = new TreeSet<>();
          for(final Rig r : all) {
            alt.add(norm(r.dir()));
          }
          at.put("rigsAll", String.join(" | ", alt));
        }
      } else {
        lab.add(Label.DISCOVERY);
      }
      final String title = verified ? name : (!suggested.isEmpty() ? titleCase(suggested) + " (community name)" : "Unidentified model " + sha8);
      final String variantHint = rig != null && !rig.spec().equalsIgnoreCase(charKey) ? " · rig " + rig.spec() : "";
      put(new Entry("fmodel:" + sha, Kind.FIELD_MODEL, charKey.isEmpty() ? "group:unidentified" : "char:" + charKey, title,
        sha8 + " · " + cuts.size() + " cuts" + variantHint + (verified ? "" : (suggested.isEmpty() ? "" : " · name unverified")), discs.isEmpty() ? 0 : discs.iterator().next(), -1, charKey, "field",
        List.copyOf(lab), at, List.of("catalog", "community-submaps", "rigs")));
    }
    // cuts and actors
    int n = 0;
    final Set<Integer> discsSeen = new TreeSet<>();
    for(final Map.Entry<String, List<Actor>> ce : cutActors.entrySet()) {
      if((n++ & 63) == 0) {
        this.check("Assembling field scenes", 0.5 + 0.15 * n / Math.max(1, cutActors.size()));
      }
      final String[] kc = ce.getKey().split(":");
      final int disc = Integer.parseInt(kc[0]), cut = Integer.parseInt(kc[1]);
      discsSeen.add(disc);
      final List<Actor> actors = ce.getValue();
      final TreeSet<String> locs = new TreeSet<>();
      final TreeSet<String> envLines = new TreeSet<>();
      boolean anyScene = false, anyChecked = false, anySupported = false;
      final Set<String> seenBanks = new HashSet<>();
      for(final Actor a : actors) {
        if(seenBanks.add(a.arch() + "/" + a.bank())) {
          final TreeSet<String> names = community.locationsByBank.get(bankKey(a.arch(), a.bank()));
          if(names != null) {
            for(final String nm : names) {
              locs.add(locationText(nm));
            }
          }
          final EnvStatus es = this.sceneFile(a.arch(), a.bank());
          envLines.add(envText(a.arch(), a.bank(), es) + " [" + a.kinds() + "]");
          anyChecked |= es.env() != Env.UNCHECKED;
          anyScene |= es.env() == Env.FOLDER || es.env() == Env.FILE;
        }
      }
      final String locText = locs.isEmpty() ? "" : String.join("; ", locs.stream().limit(3).toList()) + (locs.size() > 3 ? " +" + (locs.size() - 3) : "");
      final String cutId = "cut:d" + disc + ":" + cut;
      final String discId = "disc:" + disc;
      final List<Label> lab = new ArrayList<>(List.of(Label.METADATA));
      if(anyScene) {
        lab.add(Label.SOURCE);
      } else if(anyChecked) {
        lab.add(Label.MISSING);
      }
      for(final Actor a : actors) {
        if(rigs.best(a.sha(), "field") != null) {
          anySupported = true;
          break;
        }
      }
      lab.add(anySupported ? Label.SUPPORTED : Label.DISCOVERY);
      final Map<String, String> at = new TreeMap<>();
      at.put("cut", Integer.toString(cut));
      at.put("disc", Integer.toString(disc));
      at.put("location_community", locs.isEmpty() ? "unknown" : String.join("; ", locs));
      at.put("location_source", locs.isEmpty() ? "none" : "community database (TLoD Assets Manager), not verified by the game");
      at.put("scene_files", String.join(" | ", envLines));
      at.put("model_banks", String.join(" | ", cutBanks.getOrDefault(ce.getKey(), new TreeSet<>())));
      if(anyChecked && !anyScene) {
        at.put("unavailable_reason", "Every scene file for this cut on this disc is a zero-byte placeholder or absent, so there is no scene to play through this cut number here.");
      }
      final int actorCount = (int)actors.stream().map(a -> a.arch() + "/" + a.bank() + "/" + a.modelIdx()).distinct().count();
      at.put("model_count", Integer.toString(actorCount));
      put(new Entry(cutId, Kind.FIELD_CUT, discId, "Cut " + cut + (locText.isEmpty() ? "" : " — " + locText), "Disc " + disc + " · " + actorCount + " models" + (anyChecked && !anyScene ? " · scene file unavailable" : ""),
        disc, cut, "", "field", List.copyOf(lab), at, List.of("catalog", "community-submaps", "gamefiles")));
      final Set<String> done = new HashSet<>();
      for(final Actor a : actors) {
        final String aid = "actor:d" + disc + ":" + cut + ":" + a.bank() + ":" + a.modelIdx();
        if(!done.add(aid)) {
          continue;
        }
        final boolean verified = !a.modelName().isEmpty() && !a.nameSource().isEmpty();
        final String idSource;
        final String title;
        if(verified) {
          title = a.modelName();
          idSource = "verified (" + a.nameSource() + ")";
        } else if(!a.communityName().isEmpty()) {
          title = a.communityName() + " (community name)";
          idSource = "community database, unverified";
        } else if(!a.communitySuggested().isEmpty()) {
          title = titleCase(a.communitySuggested()) + " (community name)";
          idSource = "community catalog join, unverified";
        } else {
          title = "Unidentified model " + a.sha8();
          idSource = "unknown";
        }
        final Rig rig = rigs.best(a.sha(), "field");
        final Map<String, String> aa = new TreeMap<>();
        aa.put("native_sha256", a.sha());
        aa.put("fingerprint8", a.sha8());
        aa.put("model_index", Integer.toString(a.modelIdx()));
        aa.put("model_file", a.arch() + ".BIN/" + a.bank() + " member " + (a.modelIdx() * 33));
        aa.put("bank", Integer.toString(a.bank()));
        aa.put("archive", a.arch());
        aa.put("loaded_as", a.kinds());
        aa.put("identity_source", idSource);
        aa.put("community_object_name", a.communityName());
        aa.put("community_location", a.location());
        aa.put("animation_files", a.anims().isEmpty() ? "unknown" : a.anims() + " (member offsets after the model file, from the community database)");
        aa.put("character_key", a.characterKey());
        if(rig != null) {
          aa.put("rigDir", norm(rig.dir()));
          aa.put("rigSpec", rig.spec().toLowerCase(Locale.ROOT));
        }
        final List<Label> al = new ArrayList<>(List.of(Label.METADATA));
        al.add(this.modelBankExists(a.arch(), a.bank()) ? Label.SOURCE : (this.roots.gameFiles() == null ? Label.METADATA : Label.MISSING));
        al.add(rig != null ? Label.SUPPORTED : Label.DISCOVERY);
        final List<Label> alDistinct = new ArrayList<>(new java.util.LinkedHashSet<>(al));
        put(new Entry(aid, Kind.FIELD_ACTOR, cutId, title, a.sha8() + " · model " + a.modelIdx() + (a.kinds().isEmpty() ? "" : " · " + a.kinds()) + (rig != null ? " · HD rig " + rig.spec() : ""),
          disc, cut, a.characterKey(), "field", alDistinct, aa, List.of("catalog", "community-submaps", "rigs", "gamefiles")));
      }
    }
    for(final int d : new int[]{1, 2, 3, 4}) {
      put(new Entry("disc:" + d, Kind.DISC, "root:field", "Disc " + d, "archive DRGN2" + d + ".BIN", d, -1, "", "field", labels(Label.METADATA),
        new TreeMap<>(Map.of("order", Integer.toString(d), "disc_source", "the archive name DRGN2" + d + " (the engine's disc folder); cut numbers repeat across discs")), List.of("catalog")));
    }
    this.notes.put("field.cuts", Integer.toString((int)this.out.values().stream().filter(e -> e.kind() == Kind.FIELD_CUT).count()));
    this.notes.put("field.models", Integer.toString(models.size()));
    this.notes.put("community.object_rows", Integer.toString(community.objectRows));
    this.notes.put("community.unparsable_rows", Integer.toString(community.unparsableRows));
  }

  private static String s(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  /** "1-5, 9, 12-14" */
  static String compact(final TreeSet<Integer> v) {
    final StringBuilder b = new StringBuilder();
    Integer start = null, prev = null;
    for(final int x : v) {
      if(start == null) {
        start = x;
      } else if(x != prev + 1) {
        range(b, start, prev);
        start = x;
      }
      prev = x;
    }
    if(start != null) {
      range(b, start, prev);
    }
    return b.toString();
  }

  private static void range(final StringBuilder b, final int a, final int z) {
    if(b.length() > 0) {
      b.append(", ");
    }
    b.append(a == z ? Integer.toString(a) : a + "-" + z);
  }

  // ---------------------------------------------------------------------------------------------- battle

  record Clip(Path file, String character, String drgnDir, int slot, String type, String addition, String nativeModelSha, String domain, int totalFrames, boolean production, String clipSha) { }

  private List<Clip> readClips() {
    final List<Clip> clips = new ArrayList<>();
    final Set<Path> seen = new HashSet<>();
    for(final Path root : this.roots.clipRoots()) {
      if(!Files.isDirectory(root)) {
        continue;
      }
      final List<Path> files;
      try(Stream<Path> w = Files.walk(root, 4)) {
        files = w.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".anim.json")).sorted().toList();
      } catch(final IOException ex) {
        this.notes.put("warning.clips." + root.getFileName(), "unreadable: " + ex.getMessage());
        continue;
      }
      for(final Path p : files) {
        if(!seen.add(p.toAbsolutePath().normalize())) {
          continue;
        }
        try {
          final Clip c = readClipHeader(p);
          if(c != null) {
            clips.add(c);
          }
        } catch(final IOException | RuntimeException ex) {
          this.notes.put("warning.clip." + p.getFileName(), "damaged clip header: " + ex.getMessage());
        }
      }
    }
    return clips;
  }

  /** Streams only the top-level scalar fields of a clip; the keyframes are skipped, never loaded. */
  static Clip readClipHeader(final Path p) throws IOException {
    final Map<String, String> h = new HashMap<>();
    try(JsonReader r = new JsonReader(Files.newBufferedReader(p, StandardCharsets.UTF_8))) {
      r.beginObject();
      while(r.hasNext()) {
        final String name = r.nextName();
        final JsonToken t = r.peek();
        if(t == JsonToken.STRING || t == JsonToken.NUMBER || t == JsonToken.BOOLEAN) {
          h.put(name, t == JsonToken.BOOLEAN ? String.valueOf(r.nextBoolean()) : r.nextString());
        } else {
          r.skipValue();
        }
      }
    }
    final String domain = h.getOrDefault("domain", "");
    if(!domain.equals("battle") && !h.containsKey("battle_slot")) {
      return null;   // a field clip: not part of the battle inventory
    }
    final String file = p.getFileName().toString();
    return new Clip(p.toAbsolutePath().normalize(), h.getOrDefault("character", "").toLowerCase(Locale.ROOT), h.getOrDefault("drgn_dir", ""), parseInt(h.getOrDefault("battle_slot", h.getOrDefault("slot", "-1")), -1),
      h.getOrDefault("battle_clip_type", ""), h.getOrDefault("addition_id", ""), h.getOrDefault("native_model_sha256", ""), domain, parseInt(h.getOrDefault("total_frames", "0"), 0),
      ProductionBaseline.isProductionFile(p) || file.contains(".production."), h.getOrDefault("clip_sha256", ""));
  }

  static String titleCase(final String s) {
    final String[] parts = s.replace('_', ' ').split(" ");
    final StringBuilder b = new StringBuilder();
    for(final String p : parts) {
      if(p.isEmpty()) {
        continue;
      }
      b.append(b.length() > 0 ? " " : "").append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
    }
    return b.toString();
  }

  private void buildBattle(final Rigs rigs, final Community community, final List<Clip> clips) {
    final Map<String, BattleAssetCatalog.BattleCharacter> studioChars = new HashMap<>();
    for(final BattleAssetCatalog.BattleCharacter bc : BattleAssetCatalog.discoverCharacters(this.roots.workspace())) {
      studioChars.put(bc.id(), bc);
    }
    final Set<String> usedClips = new HashSet<>();
    for(final Map.Entry<String, List<BattleRow>> me : community.battleByModel.entrySet()) {
      final String key = me.getKey();                      // Albert_Normal
      final int us = key.indexOf('_');
      final String charName = us < 0 ? key : key.substring(0, us);
      final String form = us < 0 ? "" : key.substring(us + 1);
      final String charId = charName.toLowerCase(Locale.ROOT);
      final boolean normal = form.equals("Normal");
      final BattleAssetCatalog.BattleCharacter bc = normal ? studioChars.get(charId) : null;
      final String modelId = "bmodel:" + charId + ":" + form.toLowerCase(Locale.ROOT);
      final Map<String, String> ma = new TreeMap<>();
      ma.put("form", form);
      ma.put("community_file", key + ".csv");
      ma.put("character_key", charId);
      final List<Label> ml = new ArrayList<>(List.of(Label.METADATA, Label.SOURCE));
      String modelSha = "";
      if(bc != null) {
        ml.add(Label.SUPPORTED);
        ma.put("rigDir", norm(bc.rigDir()));
        if(bc.weaponDir() != null) {
          ma.put("weaponDir", norm(bc.weaponDir()));
        }
        ma.put("rigSpec", bc.id());
        ma.put("rigVersion", Integer.toString(bc.bindVersion()));
        try {
          final JsonObject b = JsonParser.parseString(Files.readString(bc.rigDir().resolve("bind.json"))).getAsJsonObject();
          modelSha = b.has("native_sha256") ? b.get("native_sha256").getAsString() : "";
          ma.put("native_sha256", modelSha);
        } catch(final IOException | RuntimeException ex) {
          // identity stays unknown
        }
      } else {
        ml.add(Label.DISCOVERY);
        ma.put("unsupported_reason", normal ? "No HD battle rig for this character is installed in AI_Models." : form.replace('_', ' ') + " forms have no LOD Character Studio support: the Studio edits the normal-form battle models only.");
      }
      final String firstPath = me.getValue().isEmpty() ? "" : me.getValue().get(0).modelPath();
      ma.put("native_model_folder", firstPath);
      put(new Entry(modelId, Kind.BATTLE_MODEL, "char:" + charId, titleCase(charName) + " — " + form.replace('_', ' ') + " battle model", me.getValue().size() + " animation entries" + (bc != null ? " · HD rig " + bc.id() : " · discovery only"),
        0, -1, charId, "battle", List.copyOf(ml), ma, List.of("community-battle", "rigs")));
      int row = 0;
      for(final BattleRow br : me.getValue()) {
        final boolean idle = br.name().equalsIgnoreCase("Idle");
        final String addFile = br.additionFile();
        final String animId = "banim:" + charId + ":" + form.toLowerCase(Locale.ROOT) + ":" + String.format("%02d", row++);
        final Map<String, String> aa = new TreeMap<>();
        aa.put("character_key", charId);
        aa.put("form", form);
        aa.put("animation_name", br.name());
        aa.put("name_source", "community database (TLoD Assets Manager), unverified");
        if(idle) {
          aa.put("slots", br.idleAnims());
          aa.put("slot_meaning", "indices of the combat model's own animation files");
          aa.put("source_files", br.modelPath());
        } else {
          aa.put("drgn0_file", addFile);
          aa.put("slots", br.additionAnims());
          aa.put("source_files", "SECT/DRGN0.BIN/" + addFile);
        }
        aa.put("raw_row", br.rawLine());
        // clip match: same character, and this file id (additions) or the idle type
        final List<Clip> mine = new ArrayList<>();
        for(final Clip c : clips) {
          if(!c.character().equals(charId) || !normal) {
            continue;
          }
          if(idle ? c.type().equals("idle") : (!addFile.equals("None") && c.drgnDir().equals(addFile))) {
            mine.add(c);
          }
        }
        final List<Label> al = new ArrayList<>(List.of(Label.METADATA));
        final String reason;
        if(!normal) {
          al.add(Label.DISCOVERY);
          reason = "Dragoon forms are not supported by LOD Character Studio.";
        } else if(bc == null) {
          al.add(Label.DISCOVERY);
          reason = "There is no HD battle rig installed for this character.";
        } else if(!mine.isEmpty()) {
          al.add(Label.SOURCE);
          al.add(Label.SUPPORTED);
          reason = "";
        } else if(idle || !addFile.equals("None")) {
          al.add(Label.SOURCE);
          al.add(Label.DISCOVERY);
          reason = "This animation has not been exported for the Studio yet. Export it with the existing exporter (the command is in the technical details); it is then opened here.";
        } else {
          al.add(Label.DISCOVERY);
          reason = "The database lists no animation file for this entry.";
        }
        if(!reason.isEmpty()) {
          aa.put("unavailable_reason", reason);
        }
        if(normal && bc != null && !idle && !addFile.equals("None")) {
          aa.put("export_command", exportCommand(charId, bc, addFile, br.name()));
        }
        put(new Entry(animId, Kind.BATTLE_ANIM, modelId, br.name(), (idle ? "Idle and basic poses" : "Addition animation file " + addFile) + (mine.isEmpty() ? "" : " · " + mine.size() + " exported clip" + (mine.size() == 1 ? "" : "s")),
          0, -1, charId, "battle", List.copyOf(al), aa, List.of("community-battle")));
        for(final Clip c : mine) {
          usedClips.add(clipId(c));
          putClip(c, animId, br.name(), bc);
        }
      }
    }
    // exported clips no database row accounts for are still real source files: list them under the character with the facts the clip itself states
    for(final Clip c : clips) {
      if(usedClips.contains(clipId(c))) {
        continue;
      }
      final BattleAssetCatalog.BattleCharacter bc = studioChars.get(c.character());
      final String parent = this.out.containsKey("bmodel:" + c.character() + ":normal") ? "bmodel:" + c.character() + ":normal" : "root:battle";
      putClip(c, parent, "", bc);
    }
  }

  private static String exportCommand(final String charId, final BattleAssetCatalog.BattleCharacter bc, final String drgnFile, final String addition) {
    return "engine\\Severed-Chains\\tools\\hdbattle\\Export-BattleAnimation.ps1 -Character " + charId + " -RigDir '" + bc.rigDir() + "' -AnimFile '<extracted files folder>\\SECT\\DRGN0.BIN\\" + drgnFile
      + "\\<slot>' -OutFile '<output folder>\\" + addition.toLowerCase(Locale.ROOT).replace(' ', '-') + "-<slot>.anim.json' -ClipType addition_hit -Addition " + addition.toLowerCase(Locale.ROOT).replace(' ', '_') + " -DrgnDir " + drgnFile + " -Slot <slot>"
      + (bc.weaponDir() != null ? " -WeaponDir '" + bc.weaponDir() + "'" : "");
  }

  private String clipId(final Clip c) {
    return "bclip:" + c.character() + ":" + norm(c.file()).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
  }

  private void putClip(final Clip c, final String parent, final String animName, final BattleAssetCatalog.BattleCharacter bc) {
    final Map<String, String> a = new TreeMap<>();
    a.put("clipFile", norm(c.file()));
    a.put("character_key", c.character());
    a.put("slot", Integer.toString(c.slot()));
    a.put("battle_clip_type", c.type());
    a.put("addition_id", c.addition());
    a.put("drgn_dir", c.drgnDir());
    a.put("native_model_sha256", c.nativeModelSha());
    a.put("clip_sha256", c.clipSha());
    a.put("total_frames", Integer.toString(c.totalFrames()));
    a.put("production_baseline", Boolean.toString(c.production()));
    a.put("name_source", animName.isEmpty() ? "the clip file's own header" : "community database (unverified), matched by DRGN0 file id " + c.drgnDir());
    final List<Label> l = new ArrayList<>(List.of(Label.METADATA, Label.SOURCE));
    if(bc != null) {
      l.add(Label.SUPPORTED);
      a.put("rigDir", norm(bc.rigDir()));
      if(bc.weaponDir() != null) {
        a.put("weaponDir", norm(bc.weaponDir()));
      }
      a.put("rigSpec", bc.id());
    } else {
      l.add(Label.DISCOVERY);
      a.put("unavailable_reason", "No HD battle rig is installed for the character named in this clip, so it cannot be shown.");
    }
    final String base = animName.isEmpty() ? c.file().getFileName().toString() : animName;
    put(new Entry(clipId(c), Kind.BATTLE_CLIP, parent, base + (c.slot() >= 0 ? " — slot " + c.slot() : "") + (c.production() ? " (production baseline)" : "") + (c.file().getFileName().toString().contains(".working.") ? " (working copy)" : ""),
      c.file().getFileName() + " · " + c.totalFrames() + " frames", 0, -1, c.character(), "battle", List.copyOf(l), a, List.of("clips-0", "rigs")));
  }

  // ---------------------------------------------------------------------------------------------- enemies, bosses, stages, weapons

  private void buildOther(final Community community, final Rigs rigs) {
    final Path b = this.roots.communityDb().resolve("Battle");
    final String[][] files = {{"Enemies.csv", "enemy", "Enemy"}, {"Bosses.csv", "boss", "Boss"}, {"Tutorial.csv", "tutorial", "Tutorial opponent"}};
    for(final String[] f : files) {
      int i = 0;
      for(final List<String> r : csv(b.resolve(f[0]))) {
        if(r.size() < 2) {
          continue;
        }
        final Map<String, String> a = new TreeMap<>();
        a.put("csv_file", f[0]);
        a.put("model_id", r.get(1).trim());
        a.put("raw_row", String.join(",", r));
        a.put("name_source", "community database (TLoD Assets Manager), unverified");
        a.put("unavailable_reason", "Enemy and non-humanoid models have no LOD Character Studio support (not part of Phase 13).");
        put(new Entry("enemy:" + f[1] + ":" + String.format("%03d", i++), Kind.ENEMY, "root:other", r.get(0).trim(), f[2] + " · model file " + r.get(1).trim(), 0, -1, "", "battle",
          labels(Label.METADATA, Label.DISCOVERY), a, List.of("community-battle")));
      }
    }
    // battle stages: the engine loads DRGN0 file 2497 + stage (Battle.java), so a row "N/0" is stage N - 2497
    int j = 0;
    for(final List<String> r : csv(b.resolve("Battle_Stages.csv"))) {
      if(r.size() < 2) {
        continue;
      }
      final Matcher m = Pattern.compile("(\\d+)/0").matcher(r.get(1).trim());
      final Map<String, String> a = new TreeMap<>();
      a.put("csv_file", "Battle_Stages.csv");
      a.put("raw_row", String.join(",", r));
      a.put("name_source", "community database (TLoD Assets Manager), unverified");
      String sub = "Battle stage";
      if(m.matches()) {
        final int stage = Integer.parseInt(m.group(1)) - 2497;
        a.put("stage_id", Integer.toString(stage));
        a.put("stage_id_basis", "the engine loads DRGN0 file 2497 + stage; the file id is " + m.group(1));
        sub += " " + stage;
      }
      a.put("unavailable_reason", "Battle stages are backgrounds; LOD Character Studio edits character animations only.");
      put(new Entry("stage:" + String.format("%03d", j++), Kind.STAGE, "root:battle", r.get(0).trim(), sub, 0, -1, "", "battle", labels(Label.METADATA, Label.DISCOVERY), a, List.of("community-battle")));
    }
    for(final Path w : rigs.weapons) {
      final String rel = this.roots.aiModels().relativize(w).toString().replace('\\', '/');
      final Map<String, String> a = new TreeMap<>();
      a.put("weaponDir", norm(w));
      a.put("relative_path", rel);
      put(new Entry("weapon:" + rel.toLowerCase(Locale.ROOT), Kind.WEAPON, "root:other", rel, "Weapon prop with hand attachment points", 0, -1, "", "other", labels(Label.METADATA, Label.SOURCE, Label.SUPPORTED), a, List.of("rigs")));
    }
  }

  // ---------------------------------------------------------------------------------------------- imported characters and packages

  private void buildImported() {
    for(final Path root : this.roots.importedRoots()) {
      if(!Files.isDirectory(root)) {
        continue;
      }
      try(Stream<Path> l = Files.list(root)) {
        for(final Path dir : l.filter(Files::isDirectory).sorted().toList()) {
          final Path imp = dir.resolve("import.json");
          if(!Files.isRegularFile(imp)) {
            continue;
          }
          try {
            final JsonObject j = JsonParser.parseString(Files.readString(imp)).getAsJsonObject();
            final String assetId = s(j, "asset_id").isEmpty() ? dir.getFileName().toString() : s(j, "asset_id");
            String original = "";
            String profile = "";
            final Path prof = dir.resolve("profile.json");
            if(Files.isRegularFile(prof)) {
              final JsonObject p = JsonParser.parseString(Files.readString(prof)).getAsJsonObject();
              profile = s(p, "identity");
              if(p.has("original_character") && p.get("original_character").isJsonObject()) {
                original = s(p.getAsJsonObject("original_character"), "character").toLowerCase(Locale.ROOT);
              }
            }
            if(original.isEmpty() && j.has("native_profile") && j.get("native_profile").isJsonObject()) {
              original = s(j.getAsJsonObject("native_profile"), "id").toLowerCase(Locale.ROOT);   // intakes from before profiles record it here
            }
            final boolean calibrated = j.has("animation_calibrated") && j.get("animation_calibrated").getAsBoolean() && Files.isDirectory(dir.resolve("calibrated"));
            final Map<String, String> a = new TreeMap<>();
            a.put("intakeDir", norm(dir));
            a.put("asset_id", assetId);
            a.put("original_character", original);
            a.put("profile_identity", profile);
            a.put("calibrated", Boolean.toString(calibrated));
            a.put("game_integration", "false (Studio-only import)");
            a.put("source_file", j.has("source") && j.get("source").isJsonObject() ? s(j.getAsJsonObject("source"), "file_name") : "");
            final List<Label> lab = new ArrayList<>(List.of(Label.METADATA, Label.SOURCE));
            if(calibrated) {
              lab.add(Label.SUPPORTED);
            } else {
              lab.add(Label.DISCOVERY);
              a.put("unavailable_reason", "This import is validated but not calibrated yet; opening it in the Studio calibrates it first (the usual import steps).");
            }
            final String display = s(j, "display_name").isEmpty() ? assetId : s(j, "display_name");
            put(new Entry("imported:" + assetId, Kind.IMPORTED, "root:imported", display + " (imported)", (original.isEmpty() ? "original character not recorded" : "replaces " + titleCase(original) + " in battle")
              + (calibrated ? " · calibrated" : " · not calibrated"), 0, -1, original, "battle", List.copyOf(lab), a, List.of("imported-0")));
          } catch(final IOException | RuntimeException ex) {
            this.notes.put("warning.imported." + dir.getFileName(), "damaged intake: " + ex.getMessage());
          }
        }
      } catch(final IOException ex) {
        this.notes.put("warning.imported", "cannot list " + norm(root));
      }
    }
    for(final Path root : this.roots.packageRoots()) {
      if(!Files.isDirectory(root)) {
        continue;
      }
      try(Stream<Path> l = Files.list(root)) {
        for(final Path dir : l.filter(Files::isDirectory).sorted().toList()) {
          final Path pj = dir.resolve("package.json");
          if(!Files.isRegularFile(pj)) {
            continue;
          }
          try {
            final JsonObject j = JsonParser.parseString(Files.readString(pj)).getAsJsonObject();
            final JsonObject id = j.has("identity") ? j.getAsJsonObject("identity") : new JsonObject();
            final JsonObject rep = j.has("replaces") ? j.getAsJsonObject("replaces") : new JsonObject();
            final String pid = s(id, "package_id").isEmpty() ? dir.getFileName().toString() : s(id, "package_id");
            final Map<String, String> a = new TreeMap<>();
            a.put("packageDir", norm(dir));
            a.put("package_id", pid);
            a.put("imported_character_id", s(id, "imported_character_id"));
            a.put("replaces", s(rep, "character"));
            a.put("replaces_native_sha256", s(rep, "native_model_sha256"));
            a.put("profile_identity", s(id, "profile_identity"));
            a.put("unavailable_reason", "A package is a development artifact for the game, not something the Studio opens. Open the imported character it was built from instead.");
            put(new Entry("package:" + pid, Kind.PACKAGE, "root:imported", (s(id, "display_name").isEmpty() ? pid : s(id, "display_name")) + " (package)", "development package · replaces " + titleCase(s(rep, "character")), 0, -1,
              s(rep, "character").toLowerCase(Locale.ROOT), "battle", labels(Label.METADATA, Label.SOURCE, Label.DISCOVERY), a, List.of("packages-0")));
          } catch(final IOException | RuntimeException ex) {
            this.notes.put("warning.package." + dir.getFileName(), "damaged package: " + ex.getMessage());
          }
        }
      } catch(final IOException ex) {
        this.notes.put("warning.packages", "cannot list " + norm(root));
      }
    }
  }

  // ---------------------------------------------------------------------------------------------- characters

  private void buildCharacters() {
    // A character group exists only when something other than a community alias backs it: a verified field name, a battle model, or an import. Models named only by the community database
    // (NPCs, monsters, objects, unverified aliases) go to one separate group, so the character list stays the people of the story.
    final Set<String> backed = new HashSet<>();
    for(final Entry e : this.out.values()) {
      if(e.character().isEmpty()) {
        continue;
      }
      if(e.kind() == Kind.BATTLE_MODEL || e.kind() == Kind.IMPORTED || (e.kind() == Kind.FIELD_MODEL && !"none".equals(e.attr("name_source")))) {
        backed.add(e.character());
      }
    }
    put(group("group:community", "root:characters", "Named only by the community database", "NPCs, monsters, objects and unverified aliases; the names are evidence, not verification", "zzy"));
    for(final Entry e : new ArrayList<>(this.out.values())) {
      if(e.kind() == Kind.FIELD_MODEL && !e.character().isEmpty() && !backed.contains(e.character())) {
        put(new Entry(e.id(), e.kind(), "group:community", e.title(), e.subtitle(), e.disc(), e.cut(), e.character(), e.domain(), e.labels(), e.attrs(), e.sources()));
      }
    }
    final TreeMap<String, int[]> counts = new TreeMap<>();   // key -> {field models, battle models, imported}
    for(final Entry e : this.out.values()) {
      if(e.character().isEmpty() || !backed.contains(e.character())) {
        continue;
      }
      final int[] c = counts.computeIfAbsent(e.character(), k -> new int[3]);
      switch(e.kind()) {
        case FIELD_MODEL -> c[0]++;
        case BATTLE_MODEL -> c[1]++;
        case IMPORTED -> c[2]++;
        default -> { }
      }
    }
    for(final Map.Entry<String, int[]> ce : counts.entrySet()) {
      final int[] c = ce.getValue();
      if(c[0] + c[1] == 0) {
        continue;   // a character known only from an import is shown under the imports
      }
      final Map<String, String> a = new TreeMap<>();
      a.put("character_key", ce.getKey());
      a.put("field_models", Integer.toString(c[0]));
      a.put("battle_models", Integer.toString(c[1]));
      a.put("imported_characters", Integer.toString(c[2]));
      a.put("note", "Field and battle models of one character are different files with different fingerprints. Each variant is listed separately.");
      put(new Entry("char:" + ce.getKey(), Kind.CHARACTER, "root:characters", titleCase(ce.getKey()), c[0] + " field model variants · " + c[1] + " battle models" + (c[2] > 0 ? " · " + c[2] + " imported" : ""), 0, -1, ce.getKey(), "",
        labels(Label.METADATA), a, List.of("catalog", "community-battle")));
    }
    // a model whose character group was not created is moved to the unidentified group, so no entry points at a missing parent
    final List<Entry> fix = new ArrayList<>();
    for(final Entry e : this.out.values()) {
      if(e.parent() != null && !this.out.containsKey(e.parent())) {
        fix.add(e);
      }
    }
    for(final Entry e : fix) {
      this.put(new Entry(e.id(), e.kind(), "group:unidentified", e.title(), e.subtitle(), e.disc(), e.cut(), e.character(), e.domain(), e.labels(), e.attrs(), e.sources()));
    }
  }

  /** Compares two builds for the repeatability test: same bytes, same order. */
  public static boolean sameBytes(final ExplorerIndex a, final ExplorerIndex b) {
    return java.util.Arrays.equals(a.toBytes(), b.toBytes());
  }

  static Comparator<Entry> byId() {
    return Comparator.comparing(Entry::id);
  }
}
