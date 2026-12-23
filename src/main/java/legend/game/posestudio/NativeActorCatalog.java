package legend.game.posestudio;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Metadata-only retail inventory. Geometry and hashes are resolved when a user opens a row. */
final class NativeActorCatalog {
  record Row(String name, String category, String model, String texture, int modelIndex, int nativeId, NativeActors.Scene scene,
             String status, int archiveBank, int chapterBranch) {
    Row(final String name, final String category, final String model, final String texture, final int modelIndex,
        final int nativeId, final NativeActors.Scene scene, final String status) {
      this(name, category, model, texture, modelIndex, nativeId, scene, status, -1, -1);
    }
    String domain() { return this.scene.domain(); }
  }
  record Result(List<Row> rows, int enemies, int field, int party, int unresolved) { }
  record Appearance(NativeActorPreview.Locator locator, NativeActors.Scene scene) { }
  record Target(String name, String category, NativeActorPreview.Locator locator, NativeActors.Scene scene, float scaleX, float scaleY, float scaleZ) {
    Appearance appearance() { return new Appearance(this.locator, this.scene); }
  }

  private NativeActorCatalog() { }

  static Result scan(final NativeResourceFiles files, final ExplorerIndex existing) throws IOException {
    final Map<String, String> names = new LinkedHashMap<>();
    if(existing != null) {
      for(final var entry : existing.entries) {
        if(entry.kind() == ExplorerIndex.Kind.FIELD_ACTOR) {
          names.putIfAbsent("SECT/" + entry.attr("archive") + ".BIN/" + entry.attr("bank") + '/' + entry.attr("model_index"), entry.title());
        } else if(entry.kind() == ExplorerIndex.Kind.ENEMY) {
          names.putIfAbsent(entry.attr("model_id"), entry.title());
        }
      }
    }
    final List<Row> rows = new ArrayList<>();
    final var battle = new NativeActors.Scene("battle", -1, -1, -1, -1, -1, -1);
    addParty(files, rows, battle, "dart", "Dart");
    for(final var profile : StudioNativeProfiles.all()) {
      if(!"dart".equals(profile.id())) {
        addParty(files, rows, battle, profile.id(), profile.displayName());
      }
    }
    final int party = rows.size();
    for(int id = 0; id < 512; id++) {
      cancelled();
      final String model = model(files, "SECT/DRGN0.BIN/" + (3137 + id));
      if(model != null) {
        final String name = names.getOrDefault((3137 + id) + "/32", "Enemy %03d".formatted(id));
        rows.add(new Row(name, "enemy", model, present(files, "monsters/" + id + "/textures/combat"), -1, id, battle, ""));
      }
    }
    final int enemies = rows.size() - party;
    rows.addAll(field(files, names));
    final int unresolved = (int)rows.stream().filter(row -> row.texture() == null || !row.status().isEmpty()).count();
    return new Result(List.copyOf(rows), enemies, rows.size() - party - enemies, party, unresolved);
  }

  private static void addParty(final NativeResourceFiles files, final List<Row> rows, final NativeActors.Scene scene,
                               final String id, final String name) throws IOException {
    final String root = "characters/" + id;
    final String model = model(files, root + "/models/combat");
    if(model != null) {
      rows.add(new Row(name, "party", model, present(files, root + "/textures/combat"), -1, -1, scene, ""));
    }
  }

  private static String model(final NativeResourceFiles files, final String directory) throws IOException {
    return Files.isDirectory(files.path(directory)) ? files.member(directory, files.memberMap(directory), 32) : null;
  }

  private static String present(final NativeResourceFiles files, final String source) throws IOException {
    return Files.isRegularFile(files.path(source)) ? source : null;
  }

  private record FieldContext(NativeActors.Scene scene, int archiveBank, int chapterBranch) { }

  static List<Row> field(final NativeResourceFiles files, final Map<String, String> names) throws IOException {
    if(present(files, "SUBMAP/NEWROOT.RDT") == null) {
      return List.of();
    }
    final ByteBuffer cuts = ByteBuffer.wrap(files.read("SUBMAP/NEWROOT.RDT")).order(ByteOrder.LITTLE_ENDIAN);
    if(cuts.limit() < 0x2000) {
      throw new IOException("The retail submap cut table is truncated.");
    }
    // Both references in each NewRootStruct cut record can be valid, depending on chapter.
    final Map<String, List<FieldContext>> banks = new LinkedHashMap<>();
    for(int cut = 0; cut < 0x400; cut++) {
      final int record = cut * 8;
      // An unused record is zero-filled except for its absent late map. Bank 5 is valid for Cut 0.
      if(cuts.getShort(record) == 0 && cuts.getShort(record + 2) == (short)0xffff
          && cuts.getShort(record + 6) == 0) {
        continue;
      }
      for(int variant = 0; variant < 2; variant++) {
        final int member = cuts.getShort(record + variant * Short.BYTES) & 0xffff;
        final int disc = (member >>> 13) + 1;
        if(disc <= 4) {
          final int archiveBank = (member & 0x1fff) * 3 + 5;
          final String bank = "SECT/DRGN" + (20 + disc) + ".BIN/" + archiveBank;
          final var scenes = banks.computeIfAbsent(bank, ignored -> new ArrayList<>());
          final var scene = new NativeActors.Scene("field", disc, -1, cut, -1, -1, -1);
          scenes.add(new FieldContext(scene, archiveBank, variant));
        }
      }
    }
    final List<Row> rows = new ArrayList<>();
    for(final var bank : banks.entrySet()) {
      cancelled();
      final Map<Integer, Integer> models = files.memberMap(bank.getKey());
      final String textures = bank.getKey() + "/textures";
      if(models.isEmpty() && !Files.isDirectory(files.path(bank.getKey()))) {
        continue;
      }
      final Map<Integer, Integer> textureMembers = files.memberMap(textures);
      for(int index = 0; index < 20; index++) {
        final String model = files.member(bank.getKey(), models, index * 33);
        if(model != null) {
          final String texture = index == 16 ? null : files.member(textures, textureMembers, index);
          final String name = names.getOrDefault(bank.getKey() + '/' + index, "Scene Object %02d".formatted(index));
          for(final var context : bank.getValue()) {
            rows.add(new Row(name, "object", model, texture, index, -1, context.scene(),
              index == 16 ? "Submap overlay texture requires runtime context" : "", context.archiveBank(), context.chapterBranch()));
          }
        }
      }
    }
    return rows;
  }

  static Target identify(final NativeResourceFiles files, final Row row) throws IOException {
    final String variant = switch(row.category()) {
      case "party" -> "party";
      case "enemy" -> "combatant";
      default -> "object";
    };
    final var asset = NativeActorPreview.identify(files, row.domain(), row.model(), row.texture(), variant);
    return new Target(row.name(), row.category(), new NativeActorPreview.Locator(asset, row.modelIndex(), row.nativeId()), row.scene(), 1, 1, 1);
  }

  static legend.game.npc.NpcTargetSnapshot npcTarget(final Row row, final String model, final String tim) {
    final var provenance = row.modelIndex() == 16 ? legend.game.npc.NpcTargetSnapshot.Provenance.OVERLAY
      : tim == null ? legend.game.npc.NpcTargetSnapshot.Provenance.MISSING_TIM : legend.game.npc.NpcTargetSnapshot.Provenance.VERIFIED_RETAIL;
    return new legend.game.npc.NpcTargetSnapshot(null, row.modelIndex(), row.scene().disc(), row.archiveBank(),
      row.chapterBranch(), row.scene().cut(), null, null, model, tim, provenance, false, false, false);
  }

  private static void cancelled() throws IOException {
    if(Thread.currentThread().isInterrupted()) {
      throw new IOException("Native catalog indexing cancelled.");
    }
  }
}
