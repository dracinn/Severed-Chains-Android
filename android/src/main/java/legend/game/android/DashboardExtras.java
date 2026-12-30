package legend.game.android;

import legend.core.IoHelper;
import legend.game.characters.CharacterData2c;
import legend.game.i18n.I18n;
import legend.game.inventory.Equipment;
import legend.game.submap.SMap;
import legend.game.types.EquipmentSlot;
import lod.stardustindicator.StardustTrackerScreen;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.WeakHashMap;
import legend.game.scripting.ScriptFile;
import org.joml.Vector3f;
import static legend.game.Graphics.worldToScreenMatrix_800c3548;

import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;
import static legend.game.android.PartyDashboard.*;

/** Game-thread copies only. No mutable engine objects cross to the lower panel. */
final class DashboardExtras {
  private DashboardExtras() {}

  private static long collected;
  private static List<Star> checklist;

  static List<Supply> inventory() {
    if(!PartyFeed.inventoryOpen()) return List.of();
    final var bag = gameState_800babc8.items_2e9;
    final LinkedHashMap<String, Supply> items = new LinkedHashMap<>();
    for(int i = 0; i < bag.getSize(); i++) {
      final var stack = bag.get(i);
      if(stack == null || stack.isEmpty()) continue;
      final String id = stack.getRegistryId().toString();
      final Supply prior = items.get(id);
      final boolean field = stack.canBeUsed(legend.game.inventory.Item.UsageLocation.MENU);
      final boolean battle = stack.canBeUsed(legend.game.inventory.Item.UsageLocation.BATTLE);
      final String description = I18n.translate(battle && !field ? stack.getBattleDescriptionTranslationKey() : stack.getDescriptionTranslationKey());
      items.put(id, new Supply(id, I18n.translate(stack.getNameTranslationKey()), description.replace('\n', ' '),
        stack.getSize() + (prior == null ? 0 : prior.count()), field, battle, stack.canTarget(legend.game.inventory.Item.TargetType.ALL)));
    }
    return List.copyOf(items.values());
  }

  static Progress progress(final CharacterData2c character) {
    final boolean max = character.level_12 >= legend.core.GameEngine.CONFIG.getConfig(legend.lodmod.LodConfig.MAX_LEVEL.get());
    final boolean maxD = !character.hasDragoon() || character.dlevel_13 >= legend.core.GameEngine.CONFIG.getConfig(legend.lodmod.LodConfig.MAX_DRAGOON_LEVEL.get());
    return new Progress(character.xp_00, max ? 0 : character.getXpToNextLevel(),
      character.dlevelXp_0e, maxD ? 0 : character.getDxpToNextLevel());
  }

  static List<Star> stars() {
    final int count = StardustTrackerScreen.dashboardCount();
    long mask = 0;
    for(int i = 0; i < count; i++) {
      if(StardustTrackerScreen.dashboardFound(i)) mask |= 1L << i;
    }
    if(checklist == null || mask != collected) {
      final List<Star> stars = new ArrayList<>();
      for(int i = 0; i < count; i++) {
        final String text = StardustTrackerScreen.dashboardEntry(i).replace("-\n", "").replace('\n', ' ');
        final int divider = text.indexOf('|');
        stars.add(new Star(text.substring(0, divider), text.substring(divider + 1), (mask & (1L << i)) != 0));
      }
      checklist = List.copyOf(stars);
      collected = mask;
    }
    return checklist;
  }

  private static Gear gear(final Equipment item) {
    if(item == null) return new Gear("Empty", "", List.of(0, 0, 0, 0, 0));
    return new Gear(I18n.translate(item.getNameTranslationKey()),
      I18n.translate(item.getDescriptionTranslationKey()).replace('\n', ' '),
      List.of(item.attack_10, item.magicAttack_11, item.defence_12, item.magicDefence_13, item.speed_0f));
  }

  static Comparison compare(final CharacterData2c character) {
    final int index = PartyFeed.comparisonSlot(character.template.getRegistryId().toString());
    if(index < 0 || index >= EquipmentSlot.values().length) return null;
    final EquipmentSlot slot = EquipmentSlot.values()[index];
    final Equipment worn = character.getEquipment(slot);
    final List<Gear> options = new ArrayList<>();
    final HashSet<Equipment> seen = new HashSet<>();
    for(final Equipment item : gameState_800babc8.equipment_1e8) {
      if(item != null && item != worn && item.slot == slot && seen.add(item) && character.canEquip(slot, item)) {
        options.add(gear(item));
      }
    }
    return new Comparison(index, gear(worn), List.copyOf(options));
  }

  // Geometry is static within a room, but scripts can open and close doors.
  private static Object geometry;
  private static List<Tile> tiles;
  private static final int[] transitions = new int[64];

  private static final LinkedHashMap<Integer, Floor> floors = new LinkedHashMap<>();
  private static final WeakHashMap<ScriptFile, Boolean> chestScripts = new WeakHashMap<>();
  private static Object session;
  private static int area;
  private static int lastCut = -1;
  private static Point lastPosition;
  private static float rightX, rightZ, downX, downZ;

  static void reset() {
    floors.clear();
    session = null;
    lastCut = -1;
    geometry = null;
    tiles = null;
  }

  private static Point project(final Vector3f v) {
    return new Point(rightX * v.x + rightZ * v.z, downX * v.x + downZ * v.z);
  }

  private static boolean givesTreasure(final ScriptFile file) {
    // CALL 864, two arguments: scriptGiveChestContents(itemId, result).
    for(int i = 0; i < file.data.length / 4 - 2; i++) {
      if(file.getOp(i) == ((864 << 16) | (2 << 8) | 56)) return true;
    }
    return false;
  }

  private static Floor link(final Floor floor, final Point position, final int destination) {
    for(final Pin pin : floor.pins()) if(pin.destination() == destination) return floor;
    final List<Pin> pins = new ArrayList<>(floor.pins());
    pins.add(new Pin(position, "Room " + destination, destination));
    return new Floor(floor.cut(), floor.tiles(), List.copyOf(pins));
  }

  static Room room(final SMap field, final int location, final int cut) {
    if(session != gameState_800babc8 || area != location) {
      reset();
      session = gameState_800babc8;
      area = location;
    }
    try {
      return sample(field, cut);
    } catch(final RuntimeException ex) {
      if(geometry != null) android.util.Log.w("SC-Party", "Room unavailable " + cut, ex);
      geometry = null;
      return null;
    }
  }

  private static Room sample(final SMap field, final int cut) {
    final var collision = field.dashboardCollision();
    final var actor = field.sobjs_800c6880[0];
    if(actor == null || actor.innerStruct_00 == null || collision.primitiveInfo_14 == null
      || collision.verts_04 == null || collision.primitives_10 == null) return null;
    final var pos = actor.innerStruct_00.model_00.coord2_14.coord.transfer;
    // Match camera right and forward on the ground plane. Android Y increases down.
    final var camera = worldToScreenMatrix_800c3548;
    boolean changed = geometry != collision.primitiveInfo_14 || lastCut != cut;
    if(changed) {
      final float length = (float)Math.hypot(camera.m00, camera.m20);
      rightX = length > 0.001f ? camera.m00 / length : 1;
      rightZ = length > 0.001f ? camera.m20 / length : 0;
      final float sign = camera.m02 * rightZ - camera.m22 * rightX >= 0 ? 1f : -1f;
      downX = -rightZ * sign;
      downZ = rightX * sign;
    }
    for(int i = 0; i < Math.min(collision.primitiveCount_0c, transitions.length); i++) {
      final int flags = collision.getCollisionAndTransitionInfo(i);
      if(flags != transitions[i]) changed = true;
      transitions[i] = flags;
    }
    if(changed || tiles == null) {
      tiles = null;
      tiles = readTiles(collision);
      geometry = collision.primitiveInfo_14;
    }
    if(tiles.isEmpty()) return null;
    final List<Pin> pins = new ArrayList<>();
    for(final Tile tile : tiles) {
      final int flags = tile.flags();
      if((flags & 0x38) == 0) continue;
      float x = 0, z = 0;
      for(final Point point : tile.vertices()) { x += point.x(); z += point.z(); }
      final int n = tile.vertices().size();
      final int dest = (flags & 0x18) == 0x10 ? flags >>> 22 : -1;
      pins.add(new Pin(new Point(x / n, z / n), (flags & 8) != 0 ? "Blocked" :
        dest >= 0 ? (dest < 2 ? "World map" : "Room " + dest) : "Shop / Inn", dest));
    }
    if(field.hasSavePoint()) pins.add(new Pin(project(field.savePointPos()), "Save point", -1));
    for(final var state : field.sobjs_800c6880) {
      if(state == null || state == actor || state.innerStruct_00 == null || state.innerStruct_00.hidden_128) continue;
      final var frame = state.frame();
      if(frame != null && frame.file != null && chestScripts.computeIfAbsent(frame.file, DashboardExtras::givesTreasure)) {
        pins.add(new Pin(project(state.innerStruct_00.model_00.coord2_14.coord.transfer), "Treasure", -1));
      }
    }
    final Point player = project(pos);
    Floor current = new Floor(cut, tiles, List.copyOf(pins));
    final Floor old = floors.get(cut);
    if(old != null) for(final Pin pin : old.pins()) {
      if(pin.destination() >= 2 && floors.containsKey(pin.destination())) current = link(current, pin.pos(), pin.destination());
    }
    if(lastCut != cut && floors.containsKey(lastCut)) {
      floors.put(lastCut, link(floors.get(lastCut), lastPosition, cut));
      current = link(current, player, lastCut);
    }
    lastCut = cut;
    lastPosition = player;
    floors.put(cut, current);
    return PartyFeed.mapOpen() ? new Room(current, player, List.copyOf(floors.values())) : null;
  }

  private static List<Tile> readTiles(final legend.game.submap.CollisionGeometry collision) {
    final List<Tile> result = new ArrayList<>();
    // Same TMD vertex packet layout used by SMap's collision debugger.
    for(int i = 0; i < collision.primitiveCount_0c; i++) {
      final var info = collision.primitiveInfo_14[i];
      if(!info.flatEnoughToWalkOn_01 || info.vertexCount_00 < 3) continue;
      final var primitive = collision.getPrimitiveForOffset(info.primitiveOffset_04);
      final int offset = info.primitiveOffset_04 - primitive.offset();
      final int stride = primitive.width() + 4;
      final byte[] packet = primitive.data()[offset / stride];
      final List<Point> vertices = new ArrayList<>();
      for(int j = 0; j < info.vertexCount_00; j++) {
        final var v = collision.verts_04[IoHelper.readUShort(packet, offset % stride + 2 + j * 2)];
        vertices.add(project(v));
      }
      // Convert the game's triangle strip to a perimeter for Canvas.
      final List<Point> outline = new ArrayList<>();
      for(int j = 0; j < vertices.size(); j += 2) outline.add(vertices.get(j));
      for(int j = (vertices.size() / 2) * 2 - 1; j > 0; j -= 2) outline.add(vertices.get(j));
      result.add(new Tile(List.copyOf(outline), collision.getCollisionAndTransitionInfo(i)));
    }
    return List.copyOf(result);
  }
}
