package legend.game.release;

import java.io.IOException;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashSet;
import java.util.zip.ZipFile;

/** Reads {@code @Mod} provider declarations without initializing JAR classes or requiring {@code jdk.compiler}. */
public final class SceneryInspect {
  private static final String MOD = "Lorg/legendofdragoon/modloader/Mod;";
  private static final int LIMIT = 8 * 1024 * 1024;

  private SceneryInspect() { }

  public static void main(final String[] args) throws IOException {
    final var parser = ClassFile.of();
    for(final String arg : args) {
      final Path root = Path.of(new String(Base64.getDecoder().decode(arg), StandardCharsets.UTF_8));
      if(!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Invalid mod directory: " + root);
      }
      try(var files = Files.newDirectoryStream(root, "*.jar")) {
        for(final Path file : files) {
          if(!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Linked or invalid mod: " + file);
          }
          final var names = new HashSet<String>();
          try(var zip = new ZipFile(file.toFile())) {
            final var entries = zip.entries();
            long remaining = 256L * 1024 * 1024;
            while(entries.hasMoreElements()) {
              final var entry = entries.nextElement();
              final String name = entry.getName();
              if(!name.endsWith(".class")) {
                continue;
              }
              if(!names.add(name) || entry.getSize() < 0 || entry.getSize() > LIMIT || (remaining -= entry.getSize()) < 0) {
                throw new IOException("Ambiguous or oversized class in " + file);
              }
              try(var stream = zip.getInputStream(entry)) {
                final byte[] data = stream.readNBytes((int)entry.getSize() + 1);
                if(data.length != entry.getSize()) {
                  throw new IOException("Invalid class size in " + file);
                }
                final var model = parser.parse(data);
                for(final var attr : model.findAttributes(Attributes.runtimeVisibleAnnotations())) {
                  for(final var annotation : attr.annotations()) {
                    if(!annotation.className().equalsString(MOD)) {
                      continue;
                    }
                    final String provider = model.thisClass().asInternalName();
                    final var fields = annotation.elements().stream().filter(a -> a.name().equalsString("id")).toList();
                    if(!name.equals(provider + ".class") || fields.size() != 1 ||
                      !(fields.getFirst().value() instanceof AnnotationValue.OfString value)) {
                      throw new IOException("Invalid provider declaration in " + file);
                    }
                    final String id = value.stringValue();
                    if(!id.matches("[a-zA-Z0-9_.-]+") || !provider.matches("[a-zA-Z0-9_$/]+")) {
                      throw new IOException("Invalid provider identity in " + file);
                    }
                    final String path = Base64.getEncoder().encodeToString(file.toString().getBytes(StandardCharsets.UTF_8));
                    System.out.println(path + "\t" + id + "\t" + provider.replace('/', '.'));
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
