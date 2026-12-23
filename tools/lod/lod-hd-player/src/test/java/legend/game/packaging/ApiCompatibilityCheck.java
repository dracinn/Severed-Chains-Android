package legend.game.packaging;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Keeps the Player JAR binary-compatible with mods built against upstream Severed Chains and earlier releases.
 * The baseline lists the public API of the upstream classes as one line per class, field, method and constructor.
 * The baseline holds declared members; the check also counts inherited public/protected members, so moving a member to a
 * superclass inside the JAR passes, as it still links.
 * <p>
 * check &lt;playerJar&gt; &lt;baseline&gt; &lt;waivers&gt;: every baseline line must still exist, unless the waiver file lists
 * the exact line followed by " # reason". Additions are allowed.<br>
 * write &lt;releasedPlayerJar&gt; &lt;upstreamSourceList&gt; &lt;baseline&gt;: writes a baseline from a released JAR, limited to
 * classes whose top-level source file is in the list (paths like src/main/java/legend/core/Foo.java).
 */
public final class ApiCompatibilityCheck {
  private ApiCompatibilityCheck() { }

  public static void main(final String[] args) throws IOException {
    if(args.length == 4 && "write".equals(args[0])) {
      final Set<String> upstream = new HashSet<>();
      for(final String line : Files.readAllLines(Path.of(args[2]), StandardCharsets.UTF_8)) {
        final String l = line.strip().replace('\\', '/');
        if(l.startsWith("src/main/java/") && l.endsWith(".java")) {
          upstream.add(l.substring("src/main/java/".length(), l.length() - ".java".length()));
        }
      }
      final TreeSet<String> api = surface(Path.of(args[1]), upstream, null, false);
      Files.write(Path.of(args[3]), header(api.size()).concat(String.join("\n", api)).concat("\n").getBytes(StandardCharsets.UTF_8));
      System.out.println("API_BASELINE_WRITTEN lines=" + api.size());
      return;
    }
    if(args.length == 4 && "check".equals(args[0])) {
      final List<String> missing = check(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
      if(!missing.isEmpty()) {
        System.err.println("API_COMPATIBILITY_CHECK_FAILED (" + missing.size() + " removed or changed; existing compiled mods would fail to link)");
        missing.forEach(m -> System.err.println("  " + m));
        System.err.println("If a break is intended, add the exact line plus \" # reason\" to the waiver file.");
        System.exit(1);
      }
      System.out.println("API_COMPATIBILITY_CHECK_OK");
      return;
    }
    throw new IllegalArgumentException("Usage: check <playerJar> <baseline> <waivers> | write <releasedJar> <upstreamSourceList> <baseline>");
  }

  public static List<String> check(final Path jar, final Path baseline, final Path waivers) throws IOException {
    final Set<String> waived = new HashSet<>();
    if(Files.exists(waivers)) {
      for(final String line : Files.readAllLines(waivers, StandardCharsets.UTF_8)) {
        final int hash = line.indexOf(" # ");
        if(!line.isBlank() && !line.startsWith("#")) {
          if(hash < 0 || line.substring(hash + 3).isBlank()) {
            throw new IllegalArgumentException("Waiver needs a non-blank \" # reason\": " + line);
          }
          waived.add(line.substring(0, hash).strip());
        }
      }
    }
    final List<String> expected = Files.readAllLines(baseline, StandardCharsets.UTF_8).stream()
      .filter(l -> !l.isBlank() && !l.startsWith("#")).toList();
    final Set<String> classes = new HashSet<>();
    for(final String line : expected) {
      classes.add(line.split("[ #]", 3)[1]);
    }
    final Set<String> current = surface(jar, null, classes, true);
    final List<String> missing = new ArrayList<>();
    for(final String line : expected) {
      if(!current.contains(line) && !waived.contains(line)) {
        missing.add(line);
      }
    }
    return missing;
  }

  /**
   * Either upstreamTopLevel (by top-level class) or exactClasses selects the classes to describe. The baseline holds declared
   * members only; the check includes inherited ones, so a member moved to a superclass in the JAR still matches.
   * Each line ends with the access level and binary-relevant modifiers. In check mode every current element also emits the
   * looser forms it satisfies (public satisfies protected, non-final satisfies final, non-abstract satisfies abstract, for classes and methods), so a
   * baseline line matches only if the current element is at least as usable as the released one.
   */
  private static TreeSet<String> surface(final Path jar, final Set<String> upstreamTopLevel, final Set<String> exactClasses, final boolean inherited) throws IOException {
    final Map<String, ClassModel> models = new HashMap<>();
    try(ZipFile zip = new ZipFile(jar.toFile())) {
      for(final ZipEntry e : java.util.Collections.list(zip.entries())) {
        if(e.getName().endsWith(".class") && !e.getName().startsWith("META-INF/")) {
          try(var in = zip.getInputStream(e)) {
            final ClassModel m = ClassFile.of().parse(in.readAllBytes());
            models.put(m.thisClass().asInternalName(), m);
          }
        }
      }
    }

    final boolean variants = inherited; // check mode
    final TreeSet<String> lines = new TreeSet<>();
    for(final ClassModel m : models.values()) {
      final String name = m.thisClass().asInternalName();
      final String top = name.contains("$") ? name.substring(0, name.indexOf('$')) : name;
      final boolean selected = exactClasses != null ? exactClasses.contains(name) : upstreamTopLevel.contains(top);
      if(!selected || !visible(m)) {
        continue;
      }
      final Set<AccessFlag> cf = m.flags().flags();
      final boolean iface = cf.contains(AccessFlag.INTERFACE);
      for(final String abs : options(cf.contains(AccessFlag.ABSTRACT) && !iface, variants, " abstract")) {
        for(final String fin : options(cf.contains(AccessFlag.FINAL), variants, " final")) {
          lines.add("class " + name + " public" + abs + fin + (iface ? " interface" : ""));
        }
      }
      m.methods().stream().filter(mm -> mm.methodName().equalsString("<init>"))
        .filter(mm -> exposed(mm.flags().flags()))
        .forEach(mm -> {
          for(final String acc : access(mm.flags().flags(), variants)) {
            lines.add("init " + name + "#" + mm.methodType().stringValue() + " " + acc);
          }
        });
      // Own and inherited members: a member that moved to a superclass still links through this class.
      final Set<String> resolved = new HashSet<>();
      for(ClassModel c = m; c != null; c = inherited ? c.superclass().map(s -> models.get(s.asInternalName())).orElse(null) : null) {
        for(final var f : c.fields()) {
          final Set<AccessFlag> ff = f.flags().flags();
          if(ff.contains(AccessFlag.SYNTHETIC)) {
            continue;
          }
          // Field resolution picks the nearest declaration of this name and type, whatever its access: a private one hides a public one above it.
          if(!resolved.add("field " + f.fieldName().stringValue() + ":" + f.fieldType().stringValue()) || !exposed(ff)) {
            continue;
          }
          final String key = "field " + name + "#" + f.fieldName().stringValue() + ":" + f.fieldType().stringValue() + (ff.contains(AccessFlag.STATIC) ? " static" : "");
          for(final String acc : access(ff, variants)) {
            for(final String fin : options(ff.contains(AccessFlag.FINAL), variants, " final")) {
              lines.add(key + " " + acc + fin);
            }
          }
        }
        for(final var mm : c.methods()) {
          final Set<AccessFlag> mf = mm.flags().flags();
          final String mn = mm.methodName().stringValue();
          if(mn.startsWith("<") || mf.contains(AccessFlag.SYNTHETIC) || mf.contains(AccessFlag.BRIDGE)) {
            continue;
          }
          // Same for methods: a nearer private or package-private declaration hides an inherited public one.
          if(!resolved.add("method " + mn + mm.methodType().stringValue()) || !exposed(mf)) {
            continue;
          }
          final String key = "method " + name + "#" + mn + mm.methodType().stringValue() + (mf.contains(AccessFlag.STATIC) ? " static" : "");
          for(final String acc : access(mf, variants)) {
            for(final String fin : options(mf.contains(AccessFlag.FINAL), variants, " final")) {
              for(final String abs : options(mf.contains(AccessFlag.ABSTRACT), variants, " abstract")) {
                lines.add(key + " " + acc + fin + abs);
              }
            }
          }
        }
      }
    }
    return lines;
  }

  /** The modifier as released; in check mode an element without it also satisfies a baseline line that has it. */
  private static List<String> options(final boolean present, final boolean variants, final String modifier) {
    return present ? List.of(modifier) : variants ? List.of("", modifier) : List.of("");
  }

  /** In check mode public also satisfies protected; narrowing public to protected breaks compiled callers. */
  private static List<String> access(final Set<AccessFlag> flags, final boolean variants) {
    if(flags.contains(AccessFlag.PUBLIC)) {
      return variants ? List.of("public", "protected") : List.of("public");
    }
    return List.of("protected");
  }

  private static boolean visible(final ClassModel m) {
    return m.flags().has(AccessFlag.PUBLIC) && !m.flags().has(AccessFlag.SYNTHETIC);
  }

  private static boolean exposed(final Set<AccessFlag> flags) {
    return flags.contains(AccessFlag.PUBLIC) || flags.contains(AccessFlag.PROTECTED);
  }

  private static String header(final int lines) {
    return "# Public API of the upstream Severed Chains classes in the Player JAR (" + lines + " lines).\n"
      + "# Generated by ApiCompatibilityCheck write from the released Player JAR; regenerate after a release that is allowed to break API.\n";
  }
}
