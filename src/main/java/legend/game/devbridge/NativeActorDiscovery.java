package legend.game.devbridge;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import legend.game.EngineState;
import legend.game.combat.Battle;
import legend.game.combat.Monsters;
import legend.game.combat.bent.BattleEntity27c;
import legend.game.combat.bent.MonsterBattleEntity;
import legend.game.combat.bent.PlayerBattleEntity;
import legend.game.combat.types.CombatantStruct1a8;
import legend.game.scripting.ScriptState;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject;
import legend.game.submap.SubmapObject210;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.types.CContainer;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;

import static legend.core.GameEngine.SCRIPTS;
import static legend.game.Scus94491BpeSegment_8006.battleState_8006e398;
import static legend.game.Scus94491BpeSegment_800b.battleStage_800bb0f4;
import static legend.game.Scus94491BpeSegment_800b.encounterId_800bb0f8;
import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;

/** Game-thread observations. Only immutable values are read by the bridge worker. */
public final class NativeActorDiscovery {
  public static final String CAPABILITY = "native_actors.v1";
  public static final String FIELD = "native_actors";
  private static final boolean FRAME_QUALIFICATION = Boolean.getBoolean("devbridge.qualification.recordFrames");
  private static volatile boolean qualificationEnabled = !Boolean.getBoolean("devbridge.qualification.disableNativeActors");

  record Scene(String domain, int disc, int chapter, int cut, int spawn, int encounter, int stage) { }
  record Asset(String namespace, String domain, NativeAssetIdentity.Source model, NativeAssetIdentity.Source texture,
               String variant, String partLayout, int parts) { }
  record Animation(int slot, String source, String fingerprint, int keys, int frames, float keyPosition) { }
  record Actor(long lifetime, long modelGeneration, int scriptSlot, int actorSlot, int loadedModelIndex, int nativeId,
               String category, String name, boolean loaded, boolean hidden, boolean inactive,
               boolean nativeSubmitted, boolean hdSubmitted, Asset asset, String unavailableReason, Animation animation,
               float scaleX, float scaleY, float scaleZ, legend.game.npc.NpcTargetSnapshot npcTarget) { }
  record Snapshot(int version, long sceneGeneration, Scene scene, List<Actor> actors) { }
  private record BattleBinding(NativeAssetIdentity.Source source, String layout, int parts) { }
  private record BattleAnimation(Keyframe0c[][] keys, int slot, String source) { }

  private static final Gson GSON = new Gson();
  private static final IdentityHashMap<ScriptState<?>, Track> ACTORS = new IdentityHashMap<>();
  private static final Set<Model124> NATIVE_DRAWS = Collections.newSetFromMap(new IdentityHashMap<>());
  private static final Set<Model124> HD_DRAWS = Collections.newSetFromMap(new IdentityHashMap<>());
  private static final WeakHashMap<Model124, BattleBinding> BATTLE_MODELS = new WeakHashMap<>();
  private static final Map<CombatantStruct1a8, NativeAssetIdentity.Source> BATTLE_TEXTURES = Collections.synchronizedMap(new WeakHashMap<>());
  private static final WeakHashMap<Model124, BattleAnimation> BATTLE_ANIMATIONS = new WeakHashMap<>();
  private static Object sceneOwner;
  private static Scene scene;
  private static long sceneGeneration;
  private static long lastLifetime;
  private static long frame;
  private static volatile Snapshot snapshot = new Snapshot(1, 0, null, List.of());

  private NativeActorDiscovery() { }

  public static boolean enabled() { return DevBridge.ON && available(); }

  static boolean available() { return !FRAME_QUALIFICATION || qualificationEnabled; }

  static void setQualificationEnabled(final boolean enabled) {
    if(!FRAME_QUALIFICATION) {
      throw new IllegalStateException("Frame qualification was not enabled at launch.");
    }
    qualificationEnabled = enabled;
  }

  static final class Track {
    final long lifetime = ++lastLifetime;
    long modelGeneration;
    long lastFrame;
    Object parts;
    Asset asset;
    int modelIndex = -1;
    Keyframe0c[][] keyframes;
    String animationFingerprint = "";

    void updateModel(final Object parts, final Asset asset, final int modelIndex) {
      if(this.modelGeneration == 0 || this.parts != parts || !Objects.equals(this.asset, asset) || this.modelIndex != modelIndex) {
        this.modelGeneration++;
        this.parts = parts;
        this.asset = asset;
        this.modelIndex = modelIndex;
      }
      this.lastFrame = frame;
    }

    Animation animation(final Model124 model, final int slot, final String source) {
      if(model.keyframes_90 == null || model.keyframes_90.length == 0) {
        return null;
      }
      if(this.keyframes != model.keyframes_90) {
        this.keyframes = model.keyframes_90;
        this.animationFingerprint = BattleAnimationCorrection.fingerprint(this.keyframes);
      }
      return new Animation(slot, source, this.animationFingerprint, this.keyframes.length, model.totalFrames_9a, BattleAnimationCorrection.keyPos(model));
    }
  }

  public static void beginFrame() {
    frame++;
    NATIVE_DRAWS.clear();
    HD_DRAWS.clear();
  }

  public static void submitNative(final Model124 model) {
    NATIVE_DRAWS.add(model);
  }

  public static void submitHd(final Model124 model) {
    HD_DRAWS.add(model);
  }

  public static void bindBattleModel(final Model124 model, final CContainer container, final NativeAssetIdentity.Source source) {
    final var tmd = container.tmdPtr_00.tmd;
    BATTLE_MODELS.put(model, new BattleBinding(source, NativeAssetIdentity.partLayout(tmd.objTable), tmd.objTable.length));
  }

  public static void bindBattleTexture(final CombatantStruct1a8 combatant, final String path, final FileData data) {
    if(path == null || data.size() == 0) {
      BATTLE_TEXTURES.remove(combatant);
    } else {
      BATTLE_TEXTURES.put(combatant, NativeAssetIdentity.Source.of(path, data));
    }
  }

  public static void bindBattleAnimation(final Model124 model, final int slot, final String source) {
    BATTLE_ANIMATIONS.put(model, new BattleAnimation(model.keyframes_90, slot, source));
  }

  public static void finishFrame(final EngineState<?> engine) {
    final List<Actor> actors = new ArrayList<>();
    if(engine instanceof final Battle battle && battleState_8006e398 != null) {
      setScene(battle, new Scene("battle", -1, gameState_800babc8.chapterIndex_98, -1, -1, encounterId_800bb0f8, battleStage_800bb0f4));
      for(final var state : battleState_8006e398.playerBents_e40) {
        addBattleActor(actors, state);
      }
      for(final var state : battleState_8006e398.monsterBents_e50) {
        addBattleActor(actors, state);
      }
    } else if(engine instanceof final SMap smap && smap.submap instanceof final RetailSubmap retail && smap.nativeActorSceneActive()) {
      setScene(retail, new Scene("field", retail.nativeActorDisc(), gameState_800babc8.chapterIndex_98, retail.cut, smap.currentSubmapScene(), -1, -1));
      for(final var state : smap.sobjs_800c6880) {
        if(isCurrent(state)) {
          actors.add(fieldActor(retail, state));
        }
      }
    } else {
      setScene(null, null);
    }
    ACTORS.values().removeIf(track -> track.lastFrame != frame);
    snapshot = new Snapshot(1, sceneGeneration, scene, List.copyOf(actors));
  }

  private static void setScene(final Object owner, final Scene context) {
    if(owner != sceneOwner || !Objects.equals(context, scene)) {
      ACTORS.clear();
      sceneGeneration++;
      sceneOwner = owner;
      scene = context;
    }
  }

  private static boolean isCurrent(final ScriptState<?> state) {
    return state != null && SCRIPTS.getState(state.index) == state && state.innerStruct_00 != null;
  }

  private static void addBattleActor(final List<Actor> actors, final ScriptState<? extends BattleEntity27c> state) {
    if(!isCurrent(state)) {
      return;
    }
    final BattleEntity27c actor = state.innerStruct_00;
    final Model124 model = actor.model_148;
    final boolean enemy = actor instanceof MonsterBattleEntity;
    final BattleBinding binding = BATTLE_MODELS.get(model);
    final var texture = BATTLE_TEXTURES.get(actor.combatant_144);
    final boolean loaded = binding != null && model.modelParts_00 != null;
    final Asset asset = loaded && binding.source() != null
      ? new Asset("retail", "battle", binding.source(), texture, enemy ? "combatant" : "party", binding.layout(), binding.parts())
      : null;
    final String reason = !loaded ? "Model loading" : asset == null ? "No retail locator for this battle model" : texture == null ? "No verified retail texture" : "";
    final int id = actor.charId_272;
    final String name = enemy && id >= 0 && id < Monsters.monsterNames_80112068.length ? Monsters.monsterNames_80112068[id] : state.name;
    final Track track = ACTORS.computeIfAbsent(state, ignored -> new Track());
    track.updateModel(model.modelParts_00, asset, -1);
    final boolean hidden = state.hasAnyFlag(BattleEntity27c.FLAG_HIDE | BattleEntity27c.FLAG_1 | BattleEntity27c.FLAG_MONSTER_SUB_PART);
    final BattleAnimation animation = BATTLE_ANIMATIONS.get(model);
    final boolean clipKnown = animation != null && animation.keys() == model.keyframes_90;
    final int slot = clipKnown ? animation.slot() : -1;
    final String clipSource = clipKnown ? animation.source() : null;
    final var scale = model.coord2_14.transforms.scale;
    actors.add(new Actor(track.lifetime, track.modelGeneration, state.index, actor.typeBentSlot_276, -1, id,
      enemy ? "enemy" : actor instanceof PlayerBattleEntity ? "party" : "combatant", name, loaded, hidden, state.hasFlag(BattleEntity27c.FLAG_DEAD),
      NATIVE_DRAWS.contains(model), HD_DRAWS.contains(model), asset, reason, track.animation(model, slot, clipSource), scale.x, scale.y, scale.z, null));
  }

  private static Actor fieldActor(final RetailSubmap retail, final ScriptState<SubmapObject210> state) {
    final SubmapObject210 actor = state.innerStruct_00;
    final int index = actor.sobjIndex_12e;
    final SubmapObject source = index >= 0 && index < retail.objects.size() ? retail.objects.get(index) : null;
    final Model124 model = actor.model_00;
    final boolean loaded = model.modelParts_00 != null && model.modelParts_00.length != 0;
    final Asset asset = loaded && source != null && source.hasRetailActorModel()
      ? new Asset("retail", "field", source.nativeActorModel, actor.texture == null ? source.nativeActorTexture : null, "object",
        source.nativeActorLayout, source.model.tmdPtr_00.tmd.objTable.length)
      : null;
    final String reason = !loaded ? "Model loading" : asset == null ? "No retail locator for this field model" : asset.texture() == null ? "No verified retail texture" : "";
    final Track track = ACTORS.computeIfAbsent(state, ignored -> new Track());
    track.updateModel(model.modelParts_00, asset, index);
    int slot = actor.animIndex_132;
    String clipSource = null;
    if(source != null && model.anim_08 instanceof final Model124.StandardAnim standard) {
      if(slot < 0 || slot >= source.animations.size() || source.animations.get(slot) != standard.anim) {
        slot = source.animations.indexOf(standard.anim);
      }
      if(slot >= 0 && source.nativeActorAnimations != null) {
        clipSource = source.nativeActorAnimations[slot];
      }
    } else {
      slot = -1;
    }
    final var scale = model.coord2_14.transforms.scale;
    return new Actor(track.lifetime, track.modelGeneration, state.index, actor.sobjIndex_130, index, -1, actor.sobjIndex_130 == 0 ? "party" : "object",
      actor.sobjIndex_130 == 0 ? "Field leader" : "Scene Object %02d".formatted(actor.sobjIndex_130), loaded, actor.hidden_128, false, NATIVE_DRAWS.contains(model), HD_DRAWS.contains(model),
      asset, reason, track.animation(model, slot, clipSource), scale.x, scale.y, scale.z,
      // An NPC replacement does not own its actor: Studio can still give that NPC a different rule.
      retail.npcTarget(actor, NATIVE_DRAWS.contains(model), HD_DRAWS.contains(model) && !legend.game.npc.UserNpcReplacement.drewNpc(model)));
  }

  static JsonObject snapshotJson() {
    return GSON.toJsonTree(snapshot).getAsJsonObject();
  }
}
