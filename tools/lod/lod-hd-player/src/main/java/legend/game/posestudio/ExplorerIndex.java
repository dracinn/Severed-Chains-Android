package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Phase 13: the Scene Explorer inventory. Metadata only (names, identifiers, provenance, availability); never geometry, textures or animation payloads. One flat list of entries joined by {@code parent},
 * plus the list of source files the index was derived from (with fingerprints, so a stale cache is detected). Reads and writes a versioned, deterministic JSON file: no timestamps, sorted entries,
 * sorted attributes, so the same sources always produce the same bytes.
 */
public final class ExplorerIndex {
  public static final String FORMAT = "hd-pose-studio-scene-index";
  public static final int VERSION = 1;
  /** Bumped when the way entries are derived changes, so an older cache is rebuilt even if no source changed. */
  public static final String INDEXER = "13-3e4-td86";
  /** A damaged or hostile cache larger than this is not read. */
  public static final long MAX_INDEX_BYTES = 128L * 1024 * 1024;

  public enum Kind {
    GROUP("Group"), DISC("Disc"), FIELD_CUT("Field scene (cut)"), FIELD_ACTOR("Scene model"), CHARACTER("Character"), FIELD_MODEL("Field model"), BATTLE_MODEL("Battle model"),
    BATTLE_ANIM("Battle animation"), BATTLE_CLIP("Exported battle clip"), ENEMY("Enemy or boss"), STAGE("Battle stage"), WEAPON("Weapon"), IMPORTED("Imported character"), PACKAGE("Character package");

    public final String label;

    Kind(final String label) {
      this.label = label;
    }
  }

  /** Discovery and editor-compatibility labels. They are not Phase 13.1 integration coverage classes. */
  public enum Label {
    METADATA("Metadata available"), SOURCE("Source asset available"), SUPPORTED("Supported by LOD Character Studio"), DISCOVERY("Discovery only"), MISSING("Missing or unavailable");

    public final String text;

    Label(final String text) {
      this.text = text;
    }
  }

  /**
   * One inventory row. {@code disc} is 0 when unknown, {@code cut} is -1 when not a field scene entry. {@code attrs} keys are stable machine names (shown as technical detail); {@code sources} lists
   * the {@link Source} ids the entry came from (provenance).
   */
  public record Entry(String id, Kind kind, String parent, String title, String subtitle, int disc, int cut, String character, String domain, List<Label> labels, Map<String, String> attrs, List<String> sources) {
    public boolean has(final Label l) {
      return this.labels.contains(l);
    }

    public String attr(final String key) {
      final String v = this.attrs.get(key);
      return v == null ? "" : v;
    }
  }

  /** A file or folder signature an index was derived from. {@code sha256} is empty for a file too large to hash (then size decides), or for a folder. */
  public record Source(String id, String path, String kind, long size, String sha256, int records) { }

  public final List<Entry> entries;
  public final List<Source> sources;
  public final Map<String, String> stats;
  private final Map<String, Entry> byId = new HashMap<>();
  private final Map<String, List<Entry>> children = new HashMap<>();

  public ExplorerIndex(final List<Entry> entries, final List<Source> sources, final Map<String, String> stats) {
    final List<Entry> sorted = new ArrayList<>(entries);
    sorted.sort(Comparator.comparing(Entry::id));
    this.entries = Collections.unmodifiableList(sorted);
    final List<Source> srcs = new ArrayList<>(sources);
    srcs.sort(Comparator.comparing(Source::id));
    this.sources = Collections.unmodifiableList(srcs);
    this.stats = Collections.unmodifiableMap(new TreeMap<>(stats));
    for(final Entry e : this.entries) {
      this.byId.put(e.id(), e);
    }
    for(final Entry e : this.entries) {
      this.children.computeIfAbsent(e.parent() == null ? "" : e.parent(), k -> new ArrayList<>()).add(e);
    }
    for(final List<Entry> l : this.children.values()) {
      l.sort(ExplorerIndex::tree);
    }
  }

  /** Tree order: groups and discs in numeric/natural order, then everything else by title. */
  private static int tree(final Entry a, final Entry b) {
    if(a.cut() != b.cut() && a.cut() >= 0 && b.cut() >= 0) {
      return Integer.compare(a.cut(), b.cut());
    }
    final String ao = a.attr("order"), bo = b.attr("order");
    if(!ao.isEmpty() || !bo.isEmpty()) {
      final int c = (ao.isEmpty() ? "zzzz" : ao).compareTo(bo.isEmpty() ? "zzzz" : bo);
      if(c != 0) {
        return c;
      }
    }
    final int c = a.title().compareToIgnoreCase(b.title());
    return c != 0 ? c : a.id().compareTo(b.id());
  }

  public Entry get(final String id) {
    return this.byId.get(id);
  }

  public List<Entry> childrenOf(final String parentId) {
    return this.children.getOrDefault(parentId == null ? "" : parentId, List.of());
  }

  /** The roots (entries without a parent). */
  public List<Entry> roots() {
    return this.childrenOf("");
  }

  public boolean sameSourcesAs(final List<Source> current) {
    final List<Source> a = new ArrayList<>(current);
    a.sort(Comparator.comparing(Source::id));
    return a.equals(this.sources);
  }

  // ---------------------------------------------------------------------------------------------- JSON

  public JsonObject toJson() {
    final JsonObject o = new JsonObject();
    o.addProperty("format", FORMAT);
    o.addProperty("version", VERSION);
    o.addProperty("indexer", INDEXER);
    final JsonObject st = new JsonObject();
    for(final Map.Entry<String, String> e : this.stats.entrySet()) {
      st.addProperty(e.getKey(), e.getValue());
    }
    o.add("stats", st);
    final JsonArray src = new JsonArray();
    for(final Source s : this.sources) {
      final JsonObject j = new JsonObject();
      j.addProperty("id", s.id());
      j.addProperty("path", s.path());
      j.addProperty("kind", s.kind());
      j.addProperty("size", s.size());
      j.addProperty("sha256", s.sha256());
      j.addProperty("records", s.records());
      src.add(j);
    }
    o.add("sources", src);
    final JsonArray arr = new JsonArray();
    for(final Entry e : this.entries) {
      final JsonObject j = new JsonObject();
      j.addProperty("id", e.id());
      j.addProperty("kind", e.kind().name());
      j.addProperty("parent", e.parent() == null ? "" : e.parent());
      j.addProperty("title", e.title());
      j.addProperty("subtitle", e.subtitle());
      j.addProperty("disc", e.disc());
      j.addProperty("cut", e.cut());
      j.addProperty("character", e.character());
      j.addProperty("domain", e.domain());
      final JsonArray labels = new JsonArray();
      for(final Label l : e.labels()) {
        labels.add(l.name());
      }
      j.add("labels", labels);
      final JsonObject attrs = new JsonObject();
      for(final Map.Entry<String, String> a : new TreeMap<>(e.attrs()).entrySet()) {
        attrs.addProperty(a.getKey(), a.getValue());
      }
      j.add("attrs", attrs);
      final JsonArray ss = new JsonArray();
      for(final String s : e.sources()) {
        ss.add(s);
      }
      j.add("sources", ss);
      arr.add(j);
    }
    o.add("entries", arr);
    return o;
  }

  public static ExplorerIndex fromJson(final JsonObject o) throws IOException {
    if(!FORMAT.equals(str(o, "format")) || !o.has("version") || o.get("version").getAsInt() != VERSION) {
      throw new IOException("not a version " + VERSION + " scene index");
    }
    if(!INDEXER.equals(str(o, "indexer"))) {
      throw new IOException("built by another indexer version (" + str(o, "indexer") + ")");
    }
    final List<Source> sources = new ArrayList<>();
    for(final JsonElement e : o.getAsJsonArray("sources")) {
      final JsonObject j = e.getAsJsonObject();
      sources.add(new Source(str(j, "id"), str(j, "path"), str(j, "kind"), j.get("size").getAsLong(), str(j, "sha256"), j.get("records").getAsInt()));
    }
    final List<Entry> entries = new ArrayList<>();
    for(final JsonElement e : o.getAsJsonArray("entries")) {
      final JsonObject j = e.getAsJsonObject();
      final List<Label> labels = new ArrayList<>();
      for(final JsonElement l : j.getAsJsonArray("labels")) {
        labels.add(Label.valueOf(l.getAsString()));
      }
      final Map<String, String> attrs = new TreeMap<>();
      for(final Map.Entry<String, JsonElement> a : j.getAsJsonObject("attrs").entrySet()) {
        attrs.put(a.getKey(), a.getValue().getAsString());
      }
      final List<String> ss = new ArrayList<>();
      for(final JsonElement s : j.getAsJsonArray("sources")) {
        ss.add(s.getAsString());
      }
      final String parent = str(j, "parent");
      entries.add(new Entry(str(j, "id"), Kind.valueOf(str(j, "kind")), parent.isEmpty() ? null : parent, str(j, "title"), str(j, "subtitle"), j.get("disc").getAsInt(), j.get("cut").getAsInt(),
        str(j, "character"), str(j, "domain"), List.copyOf(labels), attrs, List.copyOf(ss)));
    }
    final Map<String, String> stats = new LinkedHashMap<>();
    for(final Map.Entry<String, JsonElement> a : o.getAsJsonObject("stats").entrySet()) {
      stats.put(a.getKey(), a.getValue().getAsString());
    }
    return new ExplorerIndex(entries, sources, stats);
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  /** Compact, deterministic bytes of this index. */
  public byte[] toBytes() {
    return new Gson().toJson(this.toJson()).getBytes(StandardCharsets.UTF_8);
  }

  /** Writes through a temporary file in the same folder so a crash or cancel never leaves a half-written cache. Refuses the protected installation. */
  public void write(final Path file) throws IOException {
    final Path abs = file.toAbsolutePath().normalize();
    CoverageStore.checkWritePath(abs);
    Files.createDirectories(abs.getParent());
    final Path tmp = abs.resolveSibling(abs.getFileName() + ".tmp");
    Files.write(tmp, this.toBytes());
    Files.move(tmp, abs, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
  }

  /** Reads a cache; throws if damaged, too large, or built by another version. */
  public static ExplorerIndex read(final Path file) throws IOException {
    if(Files.size(file) > MAX_INDEX_BYTES) {
      throw new IOException("index file is larger than " + MAX_INDEX_BYTES + " bytes");
    }
    try {
      return fromJson(JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject());
    } catch(final RuntimeException ex) {
      throw new IOException("damaged index: " + ex.getMessage(), ex);
    }
  }
}
