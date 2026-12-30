package legend.game.android;

import android.graphics.Bitmap;
import android.util.Log;
import legend.game.characters.CharacterData2c;
import legend.game.characters.DashboardVitals;
import legend.game.characters.Element;
import legend.game.characters.StatCollection;
import legend.game.characters.VitalsStat;
import legend.game.characters.UnaryStatMod;
import legend.game.types.EquipmentSlot;
import java.util.List;
import legend.game.combat.Battle;
import legend.game.combat.bent.MonsterBattleEntity;
import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.i18n.I18n;
import legend.game.submap.SMap;
import legend.game.textures.Image;
import legend.game.wmap.CoolonWarpDestination20;
import legend.game.wmap.Location14;
import legend.game.wmap.MapState100;
import legend.game.wmap.Place0c;
import legend.game.wmap.WMap;
import legend.lodmod.LodMod;
import org.joml.Vector3f;
import org.legendofdragoon.modloader.registries.RegistryId;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;

import static legend.core.GameEngine.REGISTRIES;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.EngineStates.engineStateOnceLoaded_8004dd24;
import static legend.game.SItem.chapterNames_80114248;
import static legend.game.SItem.submapNames_8011c108;
import static legend.game.SItem.worldMapNames_8011c1ec;
import static legend.game.Scus94491BpeSegment_8005.submapCut_80052c30;
import static legend.game.Scus94491BpeSegment_8006.battleState_8006e398;
import static legend.game.Scus94491BpeSegment_800b.battleLoaded_800bc94c;
import static legend.game.Scus94491BpeSegment_800b.continentIndex_800bf0b0;
import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;
import static legend.game.Scus94491BpeSegment_800b.submapId_800bd808;
import static legend.game.combat.bent.BattleEntity27c.FLAG_1;
import static legend.game.combat.bent.BattleEntity27c.FLAG_DEAD;
import static legend.game.combat.bent.BattleEntity27c.FLAG_HIDE;
import static legend.game.combat.bent.BattleEntity27c.FLAG_NO_SCRIPT;
import static legend.game.wmap.WmapStatics.coolonWarpDest_800ef228;
import static legend.game.wmap.WmapStatics.locations_800f0e34;
import static legend.game.wmap.WmapStatics.placeIndices_800c84c8;
import static legend.game.wmap.WmapStatics.placePositionVectors_800c74b8;
import static legend.game.wmap.WmapStatics.places_800f0234;

/** Reads engine objects only on the game thread, after the draw callbacks finish. */
public final class LiveParty {
  private LiveParty() {}

  private static final int DEFAULT_GOLD = 0xffedce91;
  private static final PartyDashboard.Enemy[] NO_ENEMIES = {};
  private static final String[] AILMENTS = {
    "petrify", "bewitch", "confuse", "fear", "stun", "weapon_block", "dispirit", "poison"
  };
  private static final HashMap<String, Bitmap> PORTRAITS = new HashMap<>();
  private static String lastLocation = "";

  public static void tick() {
    if(!PartyFeed.connected()) return;
    PartyFeed.processUse(gameState_800babc8, FieldUse::apply);
    if(gameState_800babc8 == null || currentEngineState_8004dd04 instanceof legend.game.title.Ttle
      || currentEngineState_8004dd04 instanceof legend.game.title.GameOver) {
      lastLocation = "";
      DashboardExtras.reset();
      PartyFeed.tick(null, 0, () -> null);
      return;
    }
    final int scene = scene();
    if(scene == 2) DashboardExtras.reset();
    PartyFeed.tick(gameState_800babc8, scene, () -> read(scene));
  }

  private static int scene() {
    if(gameState_800babc8 == null || engineStateOnceLoaded_8004dd24 != null) return 0;
    if(currentEngineState_8004dd04 instanceof Battle) {
      return battleLoaded_800bc94c && battleState_8006e398 != null ? 3 : 0;
    }
    if(currentEngineState_8004dd04 instanceof final SMap field) {
      return switch(field.smapLoadingStage_800cb430) {
        case RENDER_SUBMAP_12, LOAD_MENU_13, RENDER_MENU_14, UNLOAD_MENU_15 -> 1;
        default -> 0;
      };
    }
    if(currentEngineState_8004dd04 instanceof final WMap map && map.wmapState_800bb10c != null) {
      return switch(map.wmapState_800bb10c) {
        case PLAY, TRANSITION_TO_SCREENS, RENDER_SCREENS, PRE_EXIT_SCREENS, EXIT_SCREENS -> 2;
        default -> 0;
      };
    }
    return 0;
  }

  private static PartyFeed.State read(final int scene) {
    final boolean battle = scene == 3;
    final int count = Math.min(3, battle ? battleState_8006e398.getPlayerCount() : gameState_800babc8.charIds_88.size());
    if(count == 0) return null;
    final PartyDashboard.Member[] party = new PartyDashboard.Member[count];
    int filled = 0;
    for(int slot = 0; slot < count; slot++) {
      if(battle) {
        final var script = battleState_8006e398.playerBents_e40.get(slot);
        if(script == null || script.innerStruct_00 == null) continue;
        final PlayerBattleEntity player = script.innerStruct_00;
        party[filled++] = member(player.character, player, player.stats, player.level_04, player.status_0e, player.isDragoon(),
          currentEngineState_8004dd04 instanceof Battle fight && fight.currentTurnBent_800c66c8 == script
            && script.hasAnyFlag(legend.game.combat.bent.BattleEntity27c.FLAG_CURRENT_TURN));
      } else {
        final int id = gameState_800babc8.charIds_88.getInt(slot);
        if(id < 0 || id >= gameState_800babc8.charData_32c.size()) continue;
        final CharacterData2c character = gameState_800babc8.getCharacterBySlot(slot);
        if(character == null) continue;
        party[filled++] = member(character, null, character.stats, character.level_12, character.status_10, false, false);
      }
    }
    if(filled == 0) return null;
    final PartyDashboard.Member[] result = filled == count ? party : Arrays.copyOf(party, filled);
    final PartyDashboard.Info info = readInfo(scene);
    final PartyDashboard.Enemy[] enemies = battle ? readEnemies() : NO_ENEMIES;
    final PartyDashboard.MapData map = readMap(scene, info);
    return new PartyFeed.State(result, enemies, info, map);
  }

  private static PartyDashboard.Enemy[] readEnemies() {
    final int total = Math.min(battleState_8006e398.getMonsterCount(), battleState_8006e398.monsterBents_e50.length);
    if(total <= 0) return NO_ENEMIES;
    final ArrayList<PartyDashboard.Enemy> list = new ArrayList<>(total);
    for(int i = 0; i < total; i++) {
      final var script = battleState_8006e398.monsterBents_e50[i];
      if(script == null || script.innerStruct_00 == null) continue;
      if(script.hasAnyFlag(FLAG_NO_SCRIPT | FLAG_HIDE | FLAG_DEAD | FLAG_1)) continue;
      final MonsterBattleEntity monster = script.innerStruct_00;
      final VitalsStat hpStat = monster.stats.getStat(LodMod.HP_STAT.get());
      final int maxHp = hpStat == null ? 0 : hpStat.getMax();
      final int hp = hpStat == null ? 0 : DashboardVitals.current(hpStat, maxHp);
      if(maxHp <= 0 || hp <= 0) continue;
      String name = "Enemy";
      try {
        final String resolved = monster.getName();
        if(resolved != null && !resolved.isEmpty()) name = resolved;
      } catch(final RuntimeException ignored) {}
      final Element elem = monster.element;
      final String elemName = elementLabel(elem);
      final int elemColor = colorOfElement(elem);
      String weakName = "";
      int weakColor = DEFAULT_GOLD;
      if(elem != null && !elemName.isEmpty()) {
        try {
          for(final RegistryId eid : REGISTRIES.elements) {
            final Element other = REGISTRIES.elements.getEntry(eid).get();
            if(other != null && other.isStrongAgainst(elem)) {
              weakName = elementLabel(other);
              weakColor = colorOfElement(other);
              break;
            }
          }
        } catch(final RuntimeException ignored) {}
      }
      final String status = enemyStatus(monster.status_0e, monster.damageReductionFlags_6e);
      final String icon = monster.charId_272 >= 0 ? "monster/" + monster.charId_272 + ".png" : null;
      final var rewards = monster.combatant_144;
      final java.util.StringJoiner drops = new java.util.StringJoiner(", ");
      if(rewards != null) {
        for(final var drop : rewards.drops) {
          if(drop.item() != null && drop.chance() > 0) drops.add(I18n.translate(drop.item().getNameTranslationKey()) + " " + drop.chance() + "%");
        }
      }
      list.add(new PartyDashboard.Enemy(name, hp, maxHp, elemName, elemColor, weakName, weakColor, status, icon,
        rewards == null ? -1 : rewards.xp_194, rewards == null ? -1 : rewards.gold_196, drops.toString()));
    }
    return list.isEmpty() ? NO_ENEMIES : list.toArray(new PartyDashboard.Enemy[0]);
  }

  private static String enemyStatus(final int statusFlags, final int dmgFlags) {
    final int mask = statusFlags & 0xff;
    if(mask != 0) {
      return I18n.translate("lod.status." + AILMENTS[Integer.numberOfTrailingZeros(mask)] + ".name");
    }
    if((dmgFlags & 0x8) != 0) return "Phys Imm";
    if((dmgFlags & 0x4) != 0) return "Mag Imm";
    if((dmgFlags & 0x2) != 0) return "Phys 1";
    if((dmgFlags & 0x1) != 0) return "Mag 1";
    return "";
  }

  private static PartyDashboard.MapData readMap(final int scene, final PartyDashboard.Info info) {
    if(scene == 2 && currentEngineState_8004dd04 instanceof final WMap wmap) {
      final PartyDashboard.MapData live = readWorldMap(wmap, info);
      if(live != null) return live;
    }
    return readEndinessAtlas(scene, info);
  }

  private static PartyDashboard.MapData readWorldMap(final WMap wmap, final PartyDashboard.Info info) {
    final MapState100 ms = wmap.mapState_800c6798;
    if(ms == null || ms.locationCount_08 <= 0) return null;
    final int count = Math.min(ms.locationCount_08, Math.min(placePositionVectors_800c74b8.length, placeIndices_800c84c8.length));
    float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
    float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
    final ArrayList<Integer> indices = new ArrayList<>();
    for(int i = 0; i < count; i++) {
      final int locIdx = placeIndices_800c84c8[i];
      if(locIdx < 0 || locIdx >= locations_800f0e34.length) continue;
      final Location14 loc = locations_800f0e34[locIdx];
      if(loc == null || loc.placeIndex_02 < 0 || loc.placeIndex_02 >= places_800f0234.length) continue;
      final Place0c place = places_800f0234[loc.placeIndex_02];
      if(place == null || place.name_00 == null || place.name_00.isEmpty()) continue;
      final Vector3f pos = placePositionVectors_800c74b8[i];
      if(pos == null) continue;
      indices.add(i);
      if(pos.x < minX) minX = pos.x;
      if(pos.x > maxX) maxX = pos.x;
      if(pos.z < minZ) minZ = pos.z;
      if(pos.z > maxZ) maxZ = pos.z;
    }
    if(indices.isEmpty()) return null;

    // Player live position from dot interpolation
    float px = 0f, pz = 0f;
    boolean hasPlayer = false;
    final float t = Math.max(0f, Math.min(1f, ms.dotOffset_18 / 3f));
    if(ms.prevDotPos_20.lengthSquared() > 1f || ms.nextDotPos_30.lengthSquared() > 1f) {
      px = ms.prevDotPos_20.x + (ms.nextDotPos_30.x - ms.prevDotPos_20.x) * t;
      pz = ms.prevDotPos_20.z + (ms.nextDotPos_30.z - ms.prevDotPos_20.z) * t;
      hasPlayer = true;
    }
    if(hasPlayer) {
      if(px < minX) minX = px;
      if(px > maxX) maxX = px;
      if(pz < minZ) minZ = pz;
      if(pz > maxZ) maxZ = pz;
    }
    final float spanX = Math.max(1f, maxX - minX);
    final float spanZ = Math.max(1f, maxZ - minZ);

    final PartyDashboard.MapNode[] nodes = new PartyDashboard.MapNode[indices.size()];
    for(int n = 0; n < indices.size(); n++) {
      final int i = indices.get(n);
      final int locIdx = placeIndices_800c84c8[i];
      final Place0c place = places_800f0234[locations_800f0e34[locIdx].placeIndex_02];
      final Vector3f pos = placePositionVectors_800c74b8[i];
      final float nx = (pos.x - minX) / spanX;
      final float ny = (pos.z - minZ) / spanZ;
      final boolean current = locIdx == ms.locationIndex_10;
      final boolean visited = isVisited(locIdx);
      final String name = place.name_00.replace('\n', ' ').trim();
      nodes[n] = new PartyDashboard.MapNode(name, nx, ny, current, visited);
      if(!hasPlayer && current) {
        px = pos.x;
        pz = pos.z;
        hasPlayer = true;
      }
    }
    final float pnx = hasPlayer ? (px - minX) / spanX : 0.5f;
    final float pny = hasPlayer ? (pz - minZ) / spanZ : 0.5f;
    final String title = info.location().isEmpty() ? "World Map" : info.location();
    return new PartyDashboard.MapData(title, "World Map  ·  " + info.chapter(), true, nodes, pnx, pny);
  }

  private static PartyDashboard.MapData readEndinessAtlas(final int scene, final PartyDashboard.Info info) {
    final CoolonWarpDestination20[] hubs = coolonWarpDest_800ef228;
    float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
    float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
    for(final CoolonWarpDestination20 d : hubs) {
      if(d.destPosition_00.x < minX) minX = d.destPosition_00.x;
      if(d.destPosition_00.x > maxX) maxX = d.destPosition_00.x;
      if(d.destPosition_00.y < minY) minY = d.destPosition_00.y;
      if(d.destPosition_00.y > maxY) maxY = d.destPosition_00.y;
    }
    final float spanX = Math.max(1f, maxX - minX);
    final float spanY = Math.max(1f, maxY - minY);
    final String locLower = info.location().toLowerCase(Locale.US);
    final PartyDashboard.MapNode[] nodes = new PartyDashboard.MapNode[hubs.length];
    float curX = -1f, curY = -1f;
    for(int i = 0; i < hubs.length; i++) {
      final CoolonWarpDestination20 d = hubs[i];
      final String clean = d.placeName_1c.replace('\n', ' ').trim();
      final String shortName = shortHubName(clean);
      final float nx = (d.destPosition_00.x - minX) / spanX;
      final float ny = (d.destPosition_00.y - minY) / spanY;
      final boolean current = !locLower.isEmpty() && clean.toLowerCase(Locale.US).contains(locLower);
      final boolean visited = isVisited(d.locationIndex_10);
      nodes[i] = new PartyDashboard.MapNode(shortName, nx, ny, current, visited);
      if(current) {
        curX = nx;
        curY = ny;
      }
    }
    final String continent = index(worldMapNames_8011c1ec, continentIndex_800bf0b0);
    final String sub = scene == 1
      ? info.location() + "  ·  Area Cut #" + submapCut_80052c30 + (continent.isEmpty() ? "" : "  ·  " + continent)
      : info.location() + (continent.isEmpty() ? "" : "  ·  " + continent);
    return new PartyDashboard.MapData("Endiness Atlas", sub, false, nodes, curX, curY);
  }

  private static String shortHubName(final String name) {
    if(name.contains("Lohan")) return "Lohan";
    if(name.contains("Bale")) return "Bale";
    if(name.contains("Fletz")) return "Fletz";
    if(name.contains("Donau")) return "Donau";
    if(name.contains("Fueno")) return "Fueno";
    if(name.contains("Furni")) return "Furni";
    if(name.contains("Deningrad")) return "Deningrad";
    if(name.contains("Ulara")) return "Ulara";
    if(name.contains("Zenebatos")) return "Zenebatos";
    return name;
  }

  private static boolean isVisited(final int locationIndex) {
    if(gameState_800babc8 == null || locationIndex < 0) return false;
    final int word = locationIndex >>> 5;
    return word < gameState_800babc8.visitedLocations_17c.count()
      && gameState_800babc8.visitedLocations_17c.get(locationIndex);
  }

  private static PartyDashboard.Info readInfo(final int scene) {
    final String chapter = index(chapterNames_80114248, gameState_800babc8.chapterIndex_98);
    String location = "";
    if(scene == 2) {
      location = index(worldMapNames_8011c1ec, continentIndex_800bf0b0);
      if(!location.isEmpty()) lastLocation = location;
    } else if(scene == 1) {
      location = index(submapNames_8011c108, submapId_800bd808);
      if(!location.isEmpty()) lastLocation = location;
      else location = index(worldMapNames_8011c1ec, continentIndex_800bf0b0);
    } else {
      location = lastLocation;
      if(location.isEmpty()) location = index(submapNames_8011c108, submapId_800bd808);
      if(location.isEmpty()) location = index(worldMapNames_8011c1ec, continentIndex_800bf0b0);
    }
    if(location.isEmpty()) location = chapter;
    return new PartyDashboard.Info(location, chapter, gameState_800babc8.gold_94, gameState_800babc8.stardust_9c,
      DashboardExtras.stars(), scene == 1 && currentEngineState_8004dd04 instanceof SMap field
        ? DashboardExtras.room(field, submapId_800bd808, submapCut_80052c30) : null, DashboardExtras.inventory());
  }

  private static String index(final String[] names, final int idx) {
    if(names == null || idx < 0 || idx >= names.length || names[idx] == null) return "";
    return names[idx];
  }

  private static PartyDashboard.Member member(final CharacterData2c character, final PlayerBattleEntity player,
                                               final StatCollection stats, final int level,
                                               final int flags, final boolean dragoon, final boolean acting) {
    final VitalsStat hp = stats.getStat(LodMod.HP_STAT.get());
    final VitalsStat mp = character.canUseSpells() ? stats.getStat(LodMod.MP_STAT.get()) : null;
    final VitalsStat sp = character.hasDragoon() ? stats.getStat(LodMod.SP_STAT.get()) : null;
    final int maxHp = hp.getMax();
    final int maxMp = mp == null ? 0 : mp.getMax();
    final int maxSp = sp == null ? 0 : sp.getMax();
    final List<String> effects = effects(player, flags);
    final String status = effects.isEmpty() ? (dragoon ? "Dragoon" : "")
      : effects.get(0) + (effects.size() > 1 ? "  +" + (effects.size() - 1) : "");
    final int dLevel = character.hasDragoon() ? Math.max(1, character.dlevel_13) : 0;
    return new PartyDashboard.Member(character.getName().get(), level, dLevel,
      DashboardVitals.current(hp, maxHp), maxHp,
      mp == null ? 0 : DashboardVitals.current(mp, maxMp), maxMp,
      sp == null ? 0 : DashboardVitals.current(sp, maxSp), maxSp,
      status, dragoon, elementColor(character, player), portrait(character),
      new PartyDashboard.Details(character.template.getRegistryId().toString(), addition(character, player), equipment(character), effects, DashboardExtras.compare(character), DashboardExtras.progress(character)), acting);
  }

  private static PartyDashboard.Mastery addition(final CharacterData2c character, final PlayerBattleEntity player) {
    final RegistryId id = player == null ? character.selectedAddition_19 : player.selectedAddition_58;
    if(id == null) return null;
    final var info = character.getAdditionInfo(id);
    if(info == null) return null;
    final var move = REGISTRIES.additions.getEntry(id).get();
    final int max = move.getMaxLevel(character, info);
    return new PartyDashboard.Mastery(move.getName(), info.level, max, info.xp,
      info.level < max ? move.getXpToNextLevel(character, info) : 0, move.isComplete(character, info),
      move.getHitCount(character, info), move.getSp(character, info), move.getDamage(character, info));
  }

  private static List<String> equipment(final CharacterData2c character) {
    final List<String> items = new ArrayList<>();
    for(final EquipmentSlot slot : EquipmentSlot.values()) {
      final var item = character.getEquipment(slot);
      items.add(item == null ? "—" : I18n.translate(item.getNameTranslationKey()));
    }
    return List.copyOf(items);
  }

  private static List<String> effects(final PlayerBattleEntity p, final int flags) {
    final List<String> out = new ArrayList<>();
    for(int i = 0; i < AILMENTS.length; i++) {
      if((flags & (1 << i)) != 0) out.add(I18n.translate("lod.status." + AILMENTS[i] + ".name"));
    }
    if(p != null) {
      timed(out, "Attack", p.powerAttack_b4, p.powerAttackTurns_b5);
      timed(out, "Magic attack", p.powerMagicAttack_b6, p.powerMagicAttackTurns_b7);
      timed(out, "Defence", p.powerDefence_b8, p.powerDefenceTurns_b9);
      timed(out, "Magic defence", p.powerMagicDefence_ba, p.powerMagicDefenceTurns_bb);
      timed(out, "Accuracy", p.tempAttackHit_bc, p.tempAttackHitTurns_bd);
      timed(out, "Magic accuracy", p.tempMagicHit_be, p.tempMagicHitTurns_bf);
      timed(out, "Evasion", p.tempAttackAvoid_c0, p.tempAttackAvoidTurns_c1);
      timed(out, "Magic evasion", p.tempMagicAvoid_c2, p.tempMagicAvoidTurns_c3);
      timed(out, "Physical immunity", 0, p.tempPhysicalImmunityTurns_c5);
      timed(out, "Magic immunity", 0, p.tempMagicalImmunityTurns_c7);
      timed(out, "SP / physical hit", p.tempSpPerPhysicalHit_cc, p.tempSpPerPhysicalHitTurns_cd);
      timed(out, "MP / physical hit", p.tempMpPerPhysicalHit_ce, p.tempMpPerPhysicalHitTurns_cf);
      timed(out, "SP / magic hit", p.tempSpPerMagicalHit_d0, p.tempSpPerMagicalHitTurns_d1);
      timed(out, "MP / magic hit", p.tempMpPerMagicalHit_d2, p.tempMpPerMagicalHitTurns_d3);
      final var speed = p.stats.getStat(LodMod.SPEED_STAT.get());
      if(speed != null) {
        if(speed.getMod(LodMod.id("speed_up")) instanceof UnaryStatMod up) timed(out, "Speed up", 0, DashboardVitals.turns(up));
        if(speed.getMod(LodMod.id("speed_down")) instanceof UnaryStatMod down) timed(out, "Speed down", 0, DashboardVitals.turns(down));
      }
    }
    return List.copyOf(out);
  }

  private static void timed(final List<String> out, final String name, final int amount, final int turns) {
    if(turns > 0) out.add(name + (amount > 0 ? " ↑" : amount < 0 ? " ↓" : "") + "  " + turns + "t");
  }

  private static String elementLabel(final Element element) {
    if(element == null || element.getRegistryId() == null) return "";
    final String id = element.getRegistryId().entryId();
    if(id == null || id.isEmpty() || "none".equals(id)) return "";
    return Character.toUpperCase(id.charAt(0)) + id.substring(1);
  }

  private static int elementColor(final CharacterData2c character, final PlayerBattleEntity player) {
    try {
      final Element element = player != null ? character.getElement(player) : character.getElement();
      return colorOfElement(element);
    } catch(final RuntimeException ignored) {}
    return DEFAULT_GOLD;
  }

  private static int colorOfElement(final Element element) {
    if(element != null && element.colour != null) {
      int r = Math.max(0, Math.min(255, Math.round(element.colour.x * 255f)));
      int g = Math.max(0, Math.min(255, Math.round(element.colour.y * 255f)));
      int b = Math.max(0, Math.min(255, Math.round(element.colour.z * 255f)));
      final int peak = Math.max(r, Math.max(g, b));
      if(peak < 24) return DEFAULT_GOLD;
      if(peak < 190) {
        final float boost = 200f / peak;
        r = Math.min(255, Math.round(r * boost + 24));
        g = Math.min(255, Math.round(g * boost + 24));
        b = Math.min(255, Math.round(b * boost + 24));
      }
      return 0xff000000 | (r << 16) | (g << 8) | b;
    }
    return DEFAULT_GOLD;
  }

  private static Bitmap portrait(final CharacterData2c character) {
    if(character.template == null) return null;
    final var id = character.template.getRegistryId();
    final String key = id == null ? character.getName().get() : id.toString();
    if(PORTRAITS.containsKey(key)) return PORTRAITS.get(key);
    Bitmap bmp = null;
    try {
      final Image img = character.template.loadPortrait();
      if(img != null && img.data != null && img.width > 0 && img.height > 0) {
        bmp = Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888);
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(img.data));
      }
    } catch(final Throwable ex) {
      Log.w("SC-Party", "Portrait unavailable for " + key, ex);
    }
    PORTRAITS.put(key, bmp);
    return bmp;
  }
}
