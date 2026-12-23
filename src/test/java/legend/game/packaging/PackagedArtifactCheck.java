package legend.game.packaging;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Checks the built Player and Studio JARs ship what their own classes use. Needs no game data, so it runs in public CI.
 * <ul>
 *   <li>Every project class (legend.*, hdposestudio.*) referenced from posestudio.jar, directly or inside a field or
 *   method descriptor, is in the packaged Studio JARs.</li>
 *   <li>No class in the Player JAR references a Studio-only class, directly or in a descriptor.</li>
 *   <li>A string constant naming an existing main resource (absolute "/x/y.json", relative to the class's package, or
 *   relative to the classloader root) must be inside the same JAR as the class that names it. Names built at run time
 *   are not seen.</li>
 * </ul>
 * Usage: PackagedArtifactCheck &lt;playerJar&gt; &lt;studioDir&gt; &lt;mainResourcesDir&gt;
 */
public final class PackagedArtifactCheck {
  /** Class-pool entries javac leaves after inlining a compile-time constant; never loaded at run time. */
  private static final Set<String> INERT_CLASS_EDGES = Set.of(
    "legend/game/combat/hd/ImportedBattlePackageIntegrity -> legend/game/combat/hd/HdBattleFiles"
  );
  /**
   * Engine code paths Studio never calls (same list as the Studio closure check). Allowed only for engine callers:
   * a Studio, HD or TRELLIS class referencing a missing class always fails.
   */
  private static final Set<String> ALLOWED_UNUSED_ENGINE_EDGES = Set.of(
    "legend/game/unpacker/FileData -> legend/core/gte/MV",
    "legend/game/tim/Tim -> legend/core/GameEngine",
    "legend/game/tim/Tim -> legend/core/gpu/Gpu",
    "legend/core/gpu/VramTextureSingle -> legend/core/renderer/Texture",
    "legend/core/gpu/VramTextureSingle -> legend/core/renderer/TextureBuilder",
    "legend/core/gpu/VramTextureSingle -> legend/core/renderer/TextureDataFormat",
    "legend/core/gpu/VramTextureSingle -> legend/core/renderer/TextureDataType",
    "legend/core/gpu/VramTextureSingle -> legend/core/renderer/TextureInternalFormat"
  );

  private static boolean studioSide(final String internal) {
    return internal.startsWith("legend/game/posestudio/") || internal.startsWith("hdposestudio/")
      || internal.startsWith("legend/game/combat/trellis/") || internal.startsWith("legend/game/combat/hd/");
  }

  private PackagedArtifactCheck() { }

  public static void main(final String[] args) throws IOException {
    if(args.length != 3) {
      throw new IllegalArgumentException("Usage: PackagedArtifactCheck <playerJar> <studioDir> <mainResourcesDir>");
    }
    final List<String> problems = check(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
    if(!problems.isEmpty()) {
      System.err.println("PACKAGED_ARTIFACT_CHECK_FAILED (" + problems.size() + ")");
      problems.forEach(p -> System.err.println("  " + p));
      System.exit(1);
    }
    System.out.println("PACKAGED_ARTIFACT_CHECK_OK");
  }

  public static List<String> check(final Path playerJar, final Path studioDir, final Path resourcesDir) throws IOException {
    final Path studioJar = studioDir.resolve("posestudio.jar");
    final Set<String> resources = resourceUniverse(resourcesDir);
    final List<String> problems = new ArrayList<>();

    final Set<String> studioClasses = new HashSet<>();
    try(Stream<Path> s = Files.list(studioDir)) {
      for(final Path jar : s.filter(p -> p.getFileName().toString().endsWith(".jar")).toList()) {
        studioClasses.addAll(classNames(jar));
      }
    }
    problems.addAll(scan(studioJar, "Studio", studioClasses, Set.of(), resources));

    final Set<String> playerClasses = classNames(playerJar);
    final Set<String> studioOnly = new HashSet<>(classNames(studioJar));
    studioOnly.removeAll(playerClasses);
    problems.addAll(scan(playerJar, "Player", null, studioOnly, resources));
    return problems;
  }

  /** @param available classes that must contain every project reference, or null to skip that rule */
  private static List<String> scan(final Path jar, final String label, final Set<String> available, final Set<String> forbidden, final Set<String> resources) throws IOException {
    final Set<String> entries = entryNames(jar);
    final TreeSet<String> problems = new TreeSet<>();
    try(ZipFile zip = new ZipFile(jar.toFile())) {
      for(final ZipEntry entry : Collections.list(zip.entries())) {
        final String name = entry.getName();
        if(!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")) {
          continue;
        }
        final ClassModel model;
        try(var in = zip.getInputStream(entry)) {
          model = ClassFile.of().parse(in.readAllBytes());
        }
        final String self = model.thisClass().asInternalName();
        final Set<String> outers = new HashSet<>();
        model.findAttribute(java.lang.classfile.Attributes.innerClasses()).ifPresent(a -> a.classes().forEach(ic ->
          ic.outerClass().ifPresent(o -> outers.add(o.asInternalName()))));
        final Set<String> typeUses = typeUses(model);

        // Classes named directly, and classes named only inside field and method descriptors (own members and members
        // this class uses): a missing descriptor type fails at verification or reflection even without a class entry.
        final Set<String> refs = new TreeSet<>();
        final Set<String> descriptorOnly = new HashSet<>();
        for(final var pe : model.constantPool()) {
          if(pe instanceof final ClassEntry ce) {
            refs.add(ce.asInternalName());
          } else if(pe instanceof final java.lang.classfile.constantpool.NameAndTypeEntry nt) {
            descriptorTypes(nt.type().stringValue(), descriptorOnly);
          }
        }
        model.fields().forEach(f -> descriptorTypes(f.fieldType().stringValue(), descriptorOnly));
        model.methods().forEach(m -> descriptorTypes(m.methodType().stringValue(), descriptorOnly));
        descriptorOnly.removeAll(refs);
        for(final String raw : refs) {
          checkReference(label, self, elementType(raw), outers, typeUses, available, forbidden, problems, false);
        }
        for(final String raw : descriptorOnly) {
          checkReference(label, self, raw, outers, typeUses, available, forbidden, problems, true);
        }

        for(final var pe : model.constantPool()) {
          if(pe instanceof final StringEntry se) {
            final String resource = resolveResource(self, se.stringValue(), resources, entries);
            if(resource != null) {
              problems.add(label + " JAR: resource missing: " + self + " names \"" + se.stringValue() + "\" -> " + resource);
            }
          }
        }
      }
    }
    return new ArrayList<>(problems);
  }

  private static void checkReference(final String label, final String self, final String ref, final Set<String> outers, final Set<String> typeUses,
                                     final Set<String> available, final Set<String> forbidden, final Set<String> problems, final boolean descriptor) {
    if(ref == null || !(ref.startsWith("legend/") || ref.startsWith("hdposestudio/"))) {
      return;
    }
    // An outer class named only by an InnerClasses entry is not loaded when the nested class is used.
    if(!descriptor && outers.contains(ref) && !typeUses.contains(ref)) {
      return;
    }
    final String edge = self + " -> " + ref;
    if(INERT_CLASS_EDGES.contains(edge)) {
      return;
    }
    final String how = descriptor ? " (in a descriptor)" : "";
    if(available != null && !available.contains(ref) && (studioSide(self) || !ALLOWED_UNUSED_ENGINE_EDGES.contains(edge))) {
      problems.add(label + " JAR: class missing" + how + ": " + edge);
    }
    if(forbidden.contains(ref)) {
      problems.add(label + " JAR: uses a Studio-only class" + how + ": " + edge);
    }
  }

  private static void descriptorTypes(final String descriptor, final Set<String> out) {
    int i = descriptor.indexOf('L');
    while(i >= 0) {
      final int end = descriptor.indexOf(';', i);
      if(end < 0) {
        return;
      }
      out.add(descriptor.substring(i + 1, end));
      i = descriptor.indexOf('L', end);
    }
  }

  private static Set<String> typeUses(final ClassModel model) {
    final Set<String> uses = new HashSet<>();
    for(final var pe : model.constantPool()) {
      if(pe instanceof final java.lang.classfile.constantpool.MemberRefEntry m) {
        uses.add(m.owner().asInternalName());
      } else if(pe instanceof final java.lang.classfile.constantpool.Utf8Entry u) {
        final String s = u.stringValue();
        int i = s.indexOf('L');
        while(i >= 0) {
          final int end = s.indexOf(';', i);
          if(end < 0) {
            break;
          }
          uses.add(s.substring(i + 1, end));
          i = s.indexOf('L', end);
        }
      }
    }
    return uses;
  }

  private static String elementType(final String internal) {
    String ref = internal;
    while(ref.startsWith("[")) {
      ref = ref.substring(1);
    }
    if(ref.startsWith("L") && ref.endsWith(";")) {
      ref = ref.substring(1, ref.length() - 1);
    }
    return ref.length() <= 1 ? null : ref;
  }

  /**
   * Returns the main resource a string names when none of its possible locations is in this JAR, else null. "/x" is
   * absolute; "x" is tried relative to the class's package (Class.getResource) and to the classloader root
   * (ClassLoader.getResource). Only names of resources that exist in the main resources count.
   */
  private static String resolveResource(final String self, final String value, final Set<String> resources, final Set<String> entries) {
    if(value.isEmpty() || value.length() > 200 || value.endsWith("/") || value.indexOf('.') < 0) {
      return null;
    }
    final List<String> candidates = new ArrayList<>();
    if(value.startsWith("/")) {
      candidates.add(value.substring(1));
    } else {
      final int slash = self.lastIndexOf('/');
      candidates.add((slash < 0 ? "" : self.substring(0, slash + 1)) + value);
      candidates.add(value);
    }
    String named = null;
    for(final String c : candidates) {
      if(resources.contains(c)) {
        if(entries.contains(c)) {
          return null;
        }
        if(named == null) {
          named = c;
        }
      }
    }
    return named;
  }

  private static Set<String> resourceUniverse(final Path dir) throws IOException {
    final Set<String> names = new HashSet<>();
    try(Stream<Path> s = Files.walk(dir)) {
      s.filter(Files::isRegularFile).forEach(p -> names.add(dir.relativize(p).toString().replace('\\', '/')));
    }
    return names;
  }

  private static Set<String> classNames(final Path jar) throws IOException {
    final Set<String> names = new HashSet<>();
    for(final String n : entryNames(jar)) {
      if(n.endsWith(".class")) {
        final String path = n.startsWith("META-INF/versions/") ? n.substring(n.indexOf('/', "META-INF/versions/".length()) + 1) : n;
        names.add(path.substring(0, path.length() - ".class".length()));
      }
    }
    return names;
  }

  private static Set<String> entryNames(final Path jar) throws IOException {
    final Set<String> names = new HashSet<>();
    try(ZipFile zip = new ZipFile(jar.toFile())) {
      zip.stream().map(ZipEntry::getName).forEach(names::add);
    }
    return names;
  }
}
