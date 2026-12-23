package legend.game.packaging;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression controls for the packaging checks: each break below fails at run time and must be reported. */
class PackagingChecksTest {
  @TempDir
  Path tmp;

  // ---- API compatibility ----

  private static final String API_V1 = """
    package legend.probe;
    public class Api extends Base {
      public static final int CONSTANT = 1;
      public int count;
      public Api() { }
      public void ping() { }
      protected void hook() { }
      public static void util() { }
    }""";
  private static final String BASE = """
    package legend.probe;
    public class Base { public void inherited() { } }""";

  private List<String> apiCheck(final String current, final String base, final String waivers) throws IOException {
    final Path baseline = this.tmp.resolve("baseline.txt");
    if(!Files.exists(baseline)) {
      final Path released = this.jar("released", Map.of("legend/probe/Api.java", API_V1, "legend/probe/Base.java", BASE));
      final Path sources = Files.writeString(this.tmp.resolve("upstream.txt"), "src/main/java/legend/probe/Api.java\nsrc/main/java/legend/probe/Base.java\n");
      ApiCompatibilityCheck.main(new String[] {"write", released.toString(), sources.toString(), baseline.toString()});
    }
    final Path now = this.jar("now" + System.nanoTime(), Map.of("legend/probe/Api.java", current, "legend/probe/Base.java", base));
    final Path w = Files.writeString(this.tmp.resolve("waivers" + System.nanoTime() + ".txt"), waivers);
    return ApiCompatibilityCheck.check(now, baseline, w);
  }

  @Test
  void unchangedApiPasses() throws IOException {
    assertEquals(List.of(), this.apiCheck(API_V1, BASE, ""));
  }

  @Test
  void publicNarrowedToProtectedIsReported() throws IOException {
    final var missing = this.apiCheck(API_V1.replace("public void ping()", "protected void ping()"), BASE, "");
    assertEquals(List.of("method legend/probe/Api#ping()V public"), missing);
  }

  @Test
  void removedMemberIsReported() throws IOException {
    assertEquals(List.of("method legend/probe/Api#ping()V public"), this.apiCheck(API_V1.replace("public void ping() { }", ""), BASE, ""));
  }

  @Test
  void addedFinalAndStaticChangesAreReported() throws IOException {
    final var missing = this.apiCheck(API_V1.replace("public int count;", "public final int count = 0;").replace("public class Api", "public final class Api")
      .replace("public static void util()", "public void util()"), BASE, "");
    assertTrue(missing.contains("field legend/probe/Api#count:I public"), missing.toString());
    assertTrue(missing.contains("class legend/probe/Api public"), missing.toString());
    assertTrue(missing.contains("method legend/probe/Api#util()V static public"), missing.toString());
  }

  @Test
  void classMadeAbstractIsReported() throws IOException {
    assertTrue(this.apiCheck(API_V1.replace("public class Api", "public abstract class Api"), BASE, "").contains("class legend/probe/Api public"));
  }

  @Test
  void wideningAndMovingToSuperclassPass() throws IOException {
    final String widened = API_V1.replace("protected void hook()", "public void hook()").replace("public void ping() { }", "");
    final String baseWithPing = BASE.replace("public void inherited() { }", "public void inherited() { } public void ping() { }");
    assertEquals(List.of(), this.apiCheck(widened, baseWithPing, ""));
  }

  /** Baseline from the released sources, then the check of the current sources; both listed as upstream classes. */
  private List<String> apiCheckOf(final Map<String, String> released, final Map<String, String> current) throws IOException {
    final String id = String.valueOf(System.nanoTime());
    final Path baseline = this.tmp.resolve("baseline" + id + ".txt");
    final StringBuilder list = new StringBuilder();
    for(final String path : released.keySet()) {
      list.append("src/main/java/").append(path).append('\n');
    }
    final Path sources = Files.writeString(this.tmp.resolve("upstream" + id + ".txt"), list.toString());
    ApiCompatibilityCheck.main(new String[] {"write", this.jar("rel" + id, released).toString(), sources.toString(), baseline.toString()});
    final Path none = Files.writeString(this.tmp.resolve("waivers" + id + ".txt"), "");
    return ApiCompatibilityCheck.check(this.jar("cur" + id, current), baseline, none);
  }

  @Test
  void concreteMethodMadeAbstractIsReported() throws IOException {
    final String concrete = "package legend.probe; public abstract class Template { public void run() { } }";
    final String abstractRun = "package legend.probe; public abstract class Template { public abstract void run(); }";
    assertEquals(List.of("method legend/probe/Template#run()V public"),
      this.apiCheckOf(Map.of("legend/probe/Template.java", concrete), Map.of("legend/probe/Template.java", abstractRun)));
    // The other direction is compatible.
    assertEquals(List.of(), this.apiCheckOf(Map.of("legend/probe/Template.java", abstractRun), Map.of("legend/probe/Template.java", concrete)));
  }

  @Test
  void privateFieldHidingPublicSuperclassFieldIsReported() throws IOException {
    final String base = "package legend.probe; public class Parent { public int x; }";
    final String child = "package legend.probe; public class Kid extends Parent { public int x; }";
    final String hidden = "package legend.probe; public class Kid extends Parent { private int x; }";
    assertEquals(List.of("field legend/probe/Kid#x:I public"),
      this.apiCheckOf(Map.of("legend/probe/Parent.java", base, "legend/probe/Kid.java", child), Map.of("legend/probe/Parent.java", base, "legend/probe/Kid.java", hidden)));
    assertEquals(List.of(), this.apiCheckOf(Map.of("legend/probe/Parent.java", base, "legend/probe/Kid.java", child), Map.of("legend/probe/Parent.java", base, "legend/probe/Kid.java", child)));
  }

  @Test
  void waiverNeedsAReason() throws IOException {
    final String removed = API_V1.replace("public void ping() { }", "");
    assertThrows(IllegalArgumentException.class, () -> this.apiCheck(removed, BASE, "method legend/probe/Api#ping()V public #   \n"));
    assertThrows(IllegalArgumentException.class, () -> this.apiCheck(removed, BASE, "method legend/probe/Api#ping()V public\n"));
    assertEquals(List.of(), this.apiCheck(removed, BASE, "method legend/probe/Api#ping()V public # replaced by pong()\n"));
  }

  // ---- Packaged artifacts ----

  private List<String> packagedCheck(final Map<String, String> studioSources, final Map<String, String> studioResources, final Map<String, String> allResources,
                                     final Map<String, String> playerSources) throws IOException {
    final Path studioDir = Files.createDirectories(this.tmp.resolve("studio" + System.nanoTime()));
    final Path studioBuilt = this.jar("studio-src" + System.nanoTime(), studioSources);
    final Path studioJar = studioDir.resolve("posestudio.jar");
    this.copyJar(studioBuilt, studioJar, studioResources);
    final Path player = this.jar("player" + System.nanoTime(), playerSources.isEmpty() ? Map.of("legend/core/Empty.java", "package legend.core; public class Empty { }") : playerSources);
    final Path resources = Files.createDirectories(this.tmp.resolve("resources" + System.nanoTime()));
    for(final var e : allResources.entrySet()) {
      Files.createDirectories(resources.resolve(e.getKey()).getParent());
      Files.writeString(resources.resolve(e.getKey()), e.getValue());
    }
    return PackagedArtifactCheck.check(player, studioDir, resources);
  }

  private static final String PAYLOAD = "package legend.game.posestudio.probe; public class Payload { }";
  private static final String HOLDER = """
    package legend.game.posestudio.probe;
    public class Holder { public Payload payload; public static void main(String[] a) { System.out.println(Holder.class.getDeclaredFields().length); } }""";

  @Test
  void descriptorOnlyMissingClassIsReported() throws IOException {
    // Holder names Payload only in a field descriptor; omit Payload from the Studio JAR.
    final Path studioDir = Files.createDirectories(this.tmp.resolve("studio-descriptor"));
    final Path built = this.jar("descriptor", Map.of("legend/game/posestudio/probe/Holder.java", HOLDER, "legend/game/posestudio/probe/Payload.java", PAYLOAD));
    this.copyJarWithout(built, studioDir.resolve("posestudio.jar"), "legend/game/posestudio/probe/Payload.class");
    final Path player = this.jar("player-empty", Map.of("legend/core/Empty.java", "package legend.core; public class Empty { }"));
    final Path resources = Files.createDirectories(this.tmp.resolve("res-empty"));
    final var problems = PackagedArtifactCheck.check(player, studioDir, resources);
    assertEquals(List.of("Studio JAR: class missing (in a descriptor): legend/game/posestudio/probe/Holder -> legend/game/posestudio/probe/Payload"), problems);
  }

  private static final String ROOT_LOADER = """
    package legend.game.posestudio.probe;
    public class Loader { static Object load() { return Loader.class.getClassLoader().getResource("probe-data/facts.json"); } }""";
  private static final String PACKAGE_LOADER = """
    package legend.game.posestudio.probe;
    public class Loader { static Object load() { return Loader.class.getResource("facts.json"); } }""";

  @Test
  void classloaderRootResourceIsChecked() throws IOException {
    final Map<String, String> source = Map.of("legend/game/posestudio/probe/Loader.java", ROOT_LOADER);
    final Map<String, String> all = Map.of("probe-data/facts.json", "{}");
    assertEquals(List.of("Studio JAR: resource missing: legend/game/posestudio/probe/Loader names \"probe-data/facts.json\" -> probe-data/facts.json"),
      this.packagedCheck(source, Map.of(), all, Map.of()));
    assertEquals(List.of(), this.packagedCheck(source, all, all, Map.of()));
  }

  @Test
  void packageRelativeResourceIsChecked() throws IOException {
    final Map<String, String> source = Map.of("legend/game/posestudio/probe/Loader.java", PACKAGE_LOADER);
    final Map<String, String> all = Map.of("legend/game/posestudio/probe/facts.json", "{}");
    assertEquals(1, this.packagedCheck(source, Map.of(), all, Map.of()).size());
    assertEquals(List.of(), this.packagedCheck(source, all, all, Map.of()));
  }

  @Test
  void playerUseOfStudioOnlyClassIsReported() throws IOException {
    final Path studioDir = Files.createDirectories(this.tmp.resolve("studio-only"));
    this.copyJar(this.jar("studio-payload", Map.of("legend/game/posestudio/probe/Payload.java", PAYLOAD)), studioDir.resolve("posestudio.jar"), Map.of());
    final Path built = this.jar("player-uses-studio", Map.of("legend/game/posestudio/probe/Payload.java", PAYLOAD,
      "legend/core/UsesStudio.java", "package legend.core; public class UsesStudio { public legend.game.posestudio.probe.Payload p; }"));
    final Path player = this.tmp.resolve("player-without-payload.jar");
    this.copyJarWithout(built, player, "legend/game/posestudio/probe/Payload.class");
    final var problems = PackagedArtifactCheck.check(player, studioDir, Files.createDirectories(this.tmp.resolve("res-none")));
    assertEquals(List.of("Player JAR: uses a Studio-only class (in a descriptor): legend/core/UsesStudio -> legend/game/posestudio/probe/Payload"), problems);
  }

  // ---- helpers ----

  /** Compiles the sources (path -> text) and packs the classes into a JAR. */
  private Path jar(final String name, final Map<String, String> sources) throws IOException {
    final Path src = Files.createDirectories(this.tmp.resolve(name + "-src"));
    final Path out = Files.createDirectories(this.tmp.resolve(name + "-classes"));
    final List<String> args = new ArrayList<>(List.of("-d", out.toString(), "--release", "21"));
    for(final var e : sources.entrySet()) {
      final Path f = src.resolve(e.getKey());
      Files.createDirectories(f.getParent());
      Files.writeString(f, e.getValue());
      args.add(f.toString());
    }
    final int rc = ToolProvider.getSystemJavaCompiler().run(null, OutputStream.nullOutputStream(), System.err, args.toArray(String[]::new));
    assertEquals(0, rc, "javac failed for " + name);
    final Path jar = this.tmp.resolve(name + ".jar");
    try(JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar)); Stream<Path> files = Files.walk(out)) {
      for(final Path p : files.filter(Files::isRegularFile).sorted().toList()) {
        jos.putNextEntry(new ZipEntry(out.relativize(p).toString().replace('\\', '/')));
        jos.write(Files.readAllBytes(p));
        jos.closeEntry();
      }
    }
    return jar;
  }

  private void copyJar(final Path from, final Path to, final Map<String, String> extra) throws IOException {
    this.rewrite(from, to, null, extra);
  }

  private void copyJarWithout(final Path from, final Path to, final String omit) throws IOException {
    this.rewrite(from, to, omit, Map.of());
  }

  private void rewrite(final Path from, final Path to, final String omit, final Map<String, String> extra) throws IOException {
    try(var zip = new java.util.zip.ZipFile(from.toFile()); JarOutputStream jos = new JarOutputStream(Files.newOutputStream(to))) {
      for(final ZipEntry e : java.util.Collections.list(zip.entries())) {
        if(e.getName().equals(omit)) {
          continue;
        }
        jos.putNextEntry(new ZipEntry(e.getName()));
        try(var in = zip.getInputStream(e)) {
          in.transferTo(jos);
        }
        jos.closeEntry();
      }
      for(final var e : extra.entrySet()) {
        jos.putNextEntry(new ZipEntry(e.getKey()));
        jos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
        jos.closeEntry();
      }
    }
  }
}
