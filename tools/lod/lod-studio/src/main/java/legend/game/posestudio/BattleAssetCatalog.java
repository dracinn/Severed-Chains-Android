package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Discovers HD battle character rigs, weapons, and exported battle animation clips in the workspace.
 * Clip-level metadata only; does not reconstruct multi-clip Addition state machines or touch combat runtime.
 */
public final class BattleAssetCatalog {
  public record BattleCharacter(String name, String id, Path rigDir, Path weaponDir, int bindVersion) {
    @Override
    public String toString() {
      return this.name + (this.weaponDir != null ? " (+" + this.weaponDir.getFileName() + ")" : " (unarmed)");
    }
  }

  public record BattleClipEntry(String label, Path clipFile, String characterId, String additionId, String clipType, int slot, String drgnDir) {
    @Override
    public String toString() {
      return this.label;
    }
  }

  private BattleAssetCatalog() { }

  static int rigPriority(final String character, final String folder) {
    if(character.equalsIgnoreCase("Albert") && folder.equals("battle-rig-td86-cape-v1")) {
      return 2;
    }
    if(character.equalsIgnoreCase("Dart") && folder.equals("battle-rig-v1")) {
      return 2;
    }
    return folder.equals("battle-rig-v1") || folder.equals("battle-bind-v1") ? 1 : 0;
  }

  private static int weaponPriority(final String character, final String folder) {
    if(character.equalsIgnoreCase("Dart") && folder.equals("sword-retail-v2")) {
      return 2;
    }
    return 1;
  }

  public static Path findWorkspaceRoot(final Path hint) {
    final String library = System.getProperty("posestudio.library");
    if(library != null && !library.isBlank()) {
      return Path.of(library).toAbsolutePath().normalize();
    }
    Path cur = hint != null ? hint.toAbsolutePath().normalize() : Path.of(".").toAbsolutePath().normalize();
    for(int i = 0; i < 6 && cur != null; i++) {
      if(Files.isDirectory(cur.resolve("AI_Models")) && Files.isDirectory(cur.resolve("pose-studio"))) {
        return cur;
      }
      cur = cur.getParent();
    }
    return (hint == null ? Path.of(".") : hint).toAbsolutePath().normalize();
  }

  public static List<BattleCharacter> discoverCharacters(final Path workspaceRoot) {
    final List<BattleCharacter> out = new ArrayList<>();
    Path aiModels = workspaceRoot.resolve("AI_Models");
    if(!Files.isDirectory(aiModels) && Files.isDirectory(workspaceRoot.resolve("library").resolve("AI_Models"))) {
      aiModels = workspaceRoot.resolve("library").resolve("AI_Models");
    }
    if(!Files.isDirectory(aiModels)) {
      return out;
    }
    try(Stream<Path> dirs = Files.list(aiModels)) {
      dirs.filter(Files::isDirectory).sorted(Comparator.comparing(p -> p.getFileName().toString())).forEach(charDir -> {
        final Path deriv = charDir.resolve("Battle").resolve("Derivatives");
        if(!Files.isDirectory(deriv)) {
          return;
        }
        Path rigDir = null;
        int bindVer = 0;
        Path weaponDir = null;
        try(Stream<Path> subs = Files.list(deriv)) {
          final List<Path> subList = subs.filter(Files::isDirectory).sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
          for(final Path sub : subList) {
            final Path bind = sub.resolve("bind.json");
            if(Files.isRegularFile(bind) && Files.isRegularFile(sub.resolve("mesh.trls")) && Files.isRegularFile(sub.resolve("native-weights.bin"))) {
              final String character = charDir.getFileName().toString();
              final int priority = rigPriority(character, sub.getFileName().toString());
              if(rigDir == null || priority > 0 && priority >= rigPriority(character, rigDir.getFileName().toString())) {
                rigDir = sub;
                try {
                  final JsonObject b = JsonParser.parseString(Files.readString(bind)).getAsJsonObject();
                  bindVer = b.has("version") ? b.get("version").getAsInt() : 3;
                } catch(final Exception ignored) { }
              }
            }
            if(Files.isRegularFile(sub.resolve("attach.json")) && Files.isRegularFile(sub.resolve("mesh.trls"))) {
              final String character = charDir.getFileName().toString();
              if(weaponDir == null || weaponPriority(character, sub.getFileName().toString()) > weaponPriority(character, weaponDir.getFileName().toString())) {
                weaponDir = sub;
              }
            }
          }
        } catch(final IOException ignored) { }
        if(rigDir != null) {
          final String name = charDir.getFileName().toString();
          out.add(new BattleCharacter(name, name.toLowerCase(Locale.ROOT), rigDir, weaponDir, bindVer));
        }
      });
    } catch(final IOException ignored) { }
    return out;
  }

  /**
   * The selector entry that describes the clip actually loaded: the discovered entry for the same file if there is one, otherwise a synthesized "(loaded)" entry built from the clip's own metadata
   * (so the Battle Clip box never shows a different clip, e.g. the first file of the folder, than the one in the viewport).
   */
  public static BattleClipEntry entryForLoaded(final List<BattleClipEntry> discovered, final StudioClip clip, final Path clipFile) {
    if(clipFile != null) {
      final Path want = clipFile.toAbsolutePath().normalize();
      for(final BattleClipEntry e : discovered) {
        if(e.clipFile() != null && e.clipFile().toAbsolutePath().normalize().equals(want)) {
          return e;
        }
      }
    }
    final String name = clipFile != null ? clipFile.getFileName().toString() : "project clip";
    final String add = clip.additionId == null ? "" : clip.additionId;
    final String label = name + (add.isEmpty() ? "" : " [" + add + "]") + (clip.slot >= 0 ? " (slot " + clip.slot + ")" : "") + (clip.isProduction() ? " (production baseline)" : "") + " (loaded)";
    return new BattleClipEntry(label, clipFile, clip.character, add, clip.battleClipType, clip.slot, clip.drgnDir);
  }

  public static List<BattleClipEntry> discoverClips(final Path workspaceRoot, final String characterId) {
    final List<BattleClipEntry> out = new ArrayList<>();
    Path root = workspaceRoot.resolve("pose-studio").resolve("outputs").resolve("battle-clips");
    if(!Files.isDirectory(root) && Files.isDirectory(workspaceRoot.resolve("library").resolve("pose-studio").resolve("outputs").resolve("battle-clips"))) {
      root = workspaceRoot.resolve("library").resolve("pose-studio").resolve("outputs").resolve("battle-clips");
    }
    if(!Files.isDirectory(root)) {
      return out;
    }
    final Path charDir = characterId != null && !characterId.isBlank() ? root.resolve(characterId.toLowerCase(Locale.ROOT)) : root;
    final Path scanRoot = Files.isDirectory(charDir) ? charDir : root;
    try(Stream<Path> walk = Files.walk(scanRoot, 3)) {
      walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".anim.json"))
        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
        .forEach(p -> {
          try {
            final JsonObject o = JsonParser.parseString(Files.readString(p)).getAsJsonObject();
            final String ch = o.has("character") ? o.get("character").getAsString() : "";
            final String add = o.has("addition_id") ? o.get("addition_id").getAsString() : "";
            final String type = o.has("battle_clip_type") ? o.get("battle_clip_type").getAsString() : "";
            final int slot = o.has("battle_slot") ? o.get("battle_slot").getAsInt() : (o.has("slot") ? o.get("slot").getAsInt() : -1);
            final String drgn = o.has("drgn_dir") ? o.get("drgn_dir").getAsString() : "";
            final String label = p.getFileName().toString() + (add.isEmpty() ? "" : " [" + add + "]") + (slot >= 0 ? " (slot " + slot + ")" : "") + (ProductionBaseline.isProductionFile(p) ? " (production baseline)" : "");
            out.add(new BattleClipEntry(label, p, ch, add, type, slot, drgn));
          } catch(final Exception ignored) { }
        });
    } catch(final IOException ignored) { }
    return out;
  }
}
