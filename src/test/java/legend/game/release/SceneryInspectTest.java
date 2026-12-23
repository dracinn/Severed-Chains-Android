package legend.game.release;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class SceneryInspectTest {
  @Test
  void inspectsProviderUsingOnlyJavaBase(@TempDir final Path root) throws Exception {
    final Path mods = Files.createDirectory(root.resolve("mods unicode \u8cc7\u683c"));
    final Path jar = mods.resolve("sample.jar");
    final ClassDesc providerDesc = ClassDesc.of("seraphim.seles.SelesVillage");
    final ClassDesc modDesc = ClassDesc.of("org.legendofdragoon.modloader.Mod");
    final byte[] classBytes = ClassFile.of().build(providerDesc, builder ->
      builder.with(RuntimeVisibleAnnotationsAttribute.of(
        Annotation.of(modDesc, AnnotationElement.ofString("id", "seles_village")))));
    try(var out = new JarOutputStream(Files.newOutputStream(jar))) {
      out.putNextEntry(new JarEntry("seraphim/seles/SelesVillage.class"));
      out.write(classBytes);
      out.closeEntry();
    }

    final Path classesRoot = Path.of(SceneryInspect.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    final String javaExe = Path.of(System.getProperty("java.home"), "bin",
      System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java").toString();
    final String encodedDir = Base64.getEncoder().encodeToString(mods.toString().getBytes(StandardCharsets.UTF_8));
    final Process proc = new ProcessBuilder(javaExe, "--limit-modules", "java.base", "-Djoml.nounsafe=true",
      "-cp", classesRoot.toString(), SceneryInspect.class.getName(), encodedDir)
      .redirectErrorStream(true).start();
    try {
      assertTrue(proc.waitFor(30, TimeUnit.SECONDS));
      final List<String> lines = proc.inputReader(StandardCharsets.UTF_8).lines().toList();
      assertEquals(0, proc.exitValue(), () -> String.join("\n", lines));
      assertEquals(1, lines.size());
      final String[] fields = lines.getFirst().split("\t");
      assertEquals(3, fields.length);
      assertEquals(jar.toString(), new String(Base64.getDecoder().decode(fields[0]), StandardCharsets.UTF_8));
      assertEquals("seles_village", fields[1]);
      assertEquals("seraphim.seles.SelesVillage", fields[2]);
    } finally {
      proc.destroyForcibly();
    }
  }
}
