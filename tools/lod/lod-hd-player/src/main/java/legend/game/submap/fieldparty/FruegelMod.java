package legend.game.submap.fieldparty;

import legend.game.release.ReleaseRuntime;
import legend.game.unpacker.DevelopmentAssetSource;

import com.google.gson.JsonParser;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject210;
import legend.game.submap.dartfield.DartFieldMod;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.scripting.ScriptState.FLAG_CHILD_SCRIPT;
import static legend.game.scripting.ScriptState.FLAG_RENDERER_NOT_SET;

/** Default-off native-cue replacement for Fruegel's armed and unarmed field tables. */
@Mod(id = "fruegel_hd_probe", version = "^3.0.0")
public final class FruegelMod {
  private static final Logger LOGGER = LogManager.getLogger(FruegelMod.class);
  private static final String BODY_SHA = "34ca13baf42db31cfbf9eda589f06bbcd6a9002eb3329b0dec085f7af9c172aa";
  private static final String CLUB_SHA = "758e055a89a2924eed6572efc58f0ced6784a1127f9bb4898d160bbb97fe54d2";
  private static final long CLUB_MASK = 1L << 3;
  public static final String ARMED_NATIVE_SHA = "8745a2864dfb215e2669ce0065647b0daf4c18d1f623f32ee280a79bfd993c07";
  public static final String UNARMED_NATIVE_SHA = "509f557431f0a67101b987b9a84b6516c8d27b86977f4b243e7d9abe037fcc5e";
  private static final FieldPartyModel.Spec FIELD_ARMED = spec("fruegelFieldArmed",
    ARMED_NATIVE_SHA, "DRGN21.BIN", 50, 231);
  private static final FieldPartyModel.Spec FIELD_UNARMED = spec("fruegelFieldUnarmed",
    UNARMED_NATIVE_SHA, "DRGN21.BIN", 50, 297);

  private static FieldPartyModel.Spec spec(String name, String nativeHash, String archive, int bank, int file) {
    return new FieldPartyModel.Spec(name, BODY_SHA, nativeHash, file, 60794, 52344, bank, -1, archive);
  }

  private record Target(FieldPartyModel.Spec spec, TmdObjTable1c[] tables) {
    boolean armed() { return spec != FIELD_UNARMED; }
  }

  private static final class Owner {
    final Target target;
    final Model124 model;
    final SubmapObject210 actor;
    final FieldPartyModel body;
    final FieldPartyProp club;
    long savedMask, draws, clubDraws;
    boolean suppressing, wasHd;

    Owner(Target target, Model124 model, SubmapObject210 actor, FieldPartyModel body, FieldPartyProp club) {
      this.target = target;
      this.model = model;
      this.actor = actor;
      this.body = body;
      this.club = club;
    }

    void restoreMask() {
      if(suppressing) {
        model.partInvisible_f4 = savedMask;
        suppressing = false;
      }
    }
  }

  private final List<Target> fieldTargets = new ArrayList<>();
  private final Map<Integer, Owner> owners = new HashMap<>();
  private final Set<FieldPartyModel.Spec> failed = new HashSet<>();
  private SMap fieldMap;

  public FruegelMod() {
    if(Boolean.getBoolean("fruegel.field")) EVENTS.register(this);
  }

  private String canonicalIdentity(FieldPartyModel.Spec spec) throws Exception {
    var file = DevelopmentAssetSource.fieldPath("SECT", spec.archive(),
      Integer.toString(spec.bank()), Integer.toString(spec.nativeFile()));
    if(!spec.nativeSha().equals(FieldPartyModel.hash(file))) throw new IllegalArgumentException("Native model hash mismatch");
    var nativeModel = new CContainer(spec.name(), new FileData(Files.readAllBytes(file)));
    return DartFieldMod.fingerprint(nativeModel.tmdPtr_00.tmd.objTable);
  }

  @EventListener
  public void loaded(SubmapLoadEvent event) {
    departField();
    if(!Boolean.getBoolean("fruegel.field") || !(event.getSubmap() instanceof RetailSubmap retail)) return;
    if(retail.cut == 15 || retail.cut == 35 || retail.cut == 36) matchField(event, FIELD_ARMED);
    if(retail.cut == 15 || retail.cut == 22 || retail.cut == 695) matchField(event, FIELD_UNARMED);
    if(!fieldTargets.isEmpty()) {
      fieldMap = event.getEngineState();
      LOGGER.info("Fruegel field cut {} matched {} targets", retail.cut, fieldTargets.size());
    }
  }

  private void matchField(SubmapLoadEvent event, FieldPartyModel.Spec spec) {
    try {
      String fingerprint = canonicalIdentity(spec);
      for(var object : event.submapObjects) {
        if(object.model == null) continue;
        var tables = object.model.tmdPtr_00.tmd.objTable;
        if(fingerprint.equals(DartFieldMod.fingerprint(tables))) fieldTargets.add(new Target(spec, tables));
      }
    } catch(Exception error) {
      LOGGER.warn("Fruegel field identity unavailable for {}", spec.name(), error);
    }
  }

  @EventListener
  public void lifecycle(ScriptLifecycleEvent event) {
    int index = event.scriptIndex;
    var owner = owners.get(index);
    switch(event.getLifecycle()) {
      case PRE_DEALLOCATE -> release(index);
      case POST_RENDER_CALLBACK -> { if(owner != null && owner.suppressing) submit(owner); }
      case PRE_RENDER_CALLBACK -> prepare(index, owner);
      default -> { }
    }
  }

  private void prepare(int index, Owner owner) {
    if(fieldMap == null || fieldMap != currentEngineState_8004dd04) return;
    var state = SCRIPTS.getState(index);
    if(state == null || !(state.innerStruct_00 instanceof SubmapObject210 actor)) return;
    var model = actor.model_00;
    if(model.modelParts_00 == null) return;
    Target target = null;
    for(var candidate : fieldTargets) {
      if(DartFieldMod.sameTables(model, candidate.tables)) { target = candidate; break; }
    }
    if(owner != null && (owner.actor != actor || owner.target != target)) {
      release(index);
      owner = null;
    }
    if(target == null || failed.contains(target.spec)) return;
    long allowedMask = target.armed() ? CLUB_MASK : 0;
    if(actor.hidden_128 || state.hasAnyFlag(FLAG_RENDERER_NOT_SET | FLAG_CHILD_SCRIPT) || (model.partInvisible_f4 & ~allowedMask) != 0) {
      if(owner != null && owner.wasHd) {
        DartFieldMod.invalidateNativeCoordinates(model);
        owner.wasHd = false;
      }
      return;
    }
    try {
      if(owner == null) {
        owner = create(target, model, actor);
        owners.put(index, owner);
        LOGGER.info("Fruegel created {} script={} parts={}", target.spec.name(), index, model.modelParts_00.length);
      }
      owner.body.update(model);
      owner.savedMask = model.partInvisible_f4;
      owner.suppressing = true;
      model.partInvisible_f4 = -1L;
    } catch(Exception error) {
      failed.add(target.spec);
      release(index);
      LOGGER.warn("Fruegel uses native fallback for {}", target.spec.name(), error);
    }
  }

  static Path resolveAssetsRoot(final String variant) {
    final String root = System.getProperty("fruegel.assets");
    if(root == null || root.isBlank()) throw new IllegalStateException("Missing fruegel.assets");
    return Path.of(root, variant);
  }

  static Path resolveSource() {
    if(ReleaseRuntime.enabled()) return null;
    final String source = System.getProperty("fruegel.source");
    if(source == null || source.isBlank()) throw new IllegalStateException("Missing fruegel.source");
    return Path.of(source);
  }

  private Owner create(Target target, Model124 model, SubmapObject210 actor) throws Exception {
    var root = resolveAssetsRoot(target.spec.name());
    var body = new FieldPartyModel(root, resolveSource(), target.spec);
    try {
      if(!target.armed()) return new Owner(target, model, actor, body, null);
      var clip = JsonParser.parseString(Files.readString(root.resolve("bind.json"))).getAsJsonObject();
      for(var item : clip.getAsJsonArray("static_grip")) {
        var joint = item.getAsJsonObject();
        var axis = joint.getAsJsonArray("axis");
        body.setPose(joint.get("joint").getAsString(), new float[] {
          axis.get(0).getAsFloat(), axis.get(1).getAsFloat(), axis.get(2).getAsFloat()
        }, joint.get("degrees").getAsFloat());
      }
      body.setPoseActive(true);
      var clubAssets = root.resolve("club");
      var manifest = JsonParser.parseString(Files.readString(clubAssets.resolve("manifest.json"))).getAsJsonObject();
      if(!CLUB_SHA.equals(manifest.get("source_sha256").getAsString())) throw new IllegalArgumentException("Wrong club source");
      return new Owner(target, model, actor, body, new FieldPartyProp(clubAssets, target.spec, body));
    } catch(Exception error) {
      body.delete();
      throw error;
    }
  }

  private void submit(Owner owner) {
    owner.restoreMask();
    boolean weaponVisible = owner.club != null && (owner.savedMask & CLUB_MASK) == 0;
    owner.body.queue(owner.model);
    if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(owner.model);
    if(legend.game.devbridge.NativeActorDiscovery.enabled()) legend.game.devbridge.NativeActorDiscovery.submitHd(owner.model);
    if(weaponVisible && owner.club.queue(owner.model, owner.body)) owner.clubDraws++;
    owner.wasHd = true;
    if(owner.draws++ == 0) LOGGER.info("Fruegel first draw {} club={}", owner.target.spec.name(), owner.clubDraws);
  }

  private void release(int index) {
    var owner = owners.remove(index);
    if(owner == null) return;
    owner.restoreMask();
    if(owner.wasHd && owner.model.modelParts_00 != null) DartFieldMod.invalidateNativeCoordinates(owner.model);
    if(owner.club != null) owner.club.delete();
    owner.body.delete();
    LOGGER.info("Fruegel released {} script={} draws={} clubDraws={}", owner.target.spec.name(), index,
      owner.draws, owner.clubDraws);
  }

  private void departField() {
    for(var index : List.copyOf(owners.keySet())) release(index);
    fieldTargets.clear();
    fieldMap = null;
    failed.clear();
  }

  @EventListener
  public void render(RenderEvent event) {
    if(fieldMap != null && (currentEngineState_8004dd04 != fieldMap || switch(fieldMap.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18, TRANSITION_TO_COMBAT_19, TRANSITION_TO_TITLE_20, TRANSITION_TO_FMV_21 -> true;
      default -> false;
    })) departField();
  }

  @EventListener
  public void stateChanged(EngineStateChangeEvent event) {
    if(fieldMap != null && event.engineState != fieldMap) departField();
  }

}
