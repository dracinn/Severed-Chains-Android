package legend.game.submap.dartfield;

import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.hd.HdBattleFiles;
import legend.game.release.ReleaseRuntime;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.scripting.ScriptState;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject210;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.Model124;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import static legend.core.GameEngine.SCRIPTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;

/**
 * Draws the user's imported field bodies of the eight characters besides Dart, for whom {@link DartFieldMod} does the same. Owned and driven by DartFieldMod.
 * A body is drawn only for a native model its package declares, identified by the model file's SHA-256 together with its geometry: several native models share geometry, so geometry alone is not enough.
 * Built-in HD field mods ask {@link #handles} every frame and keep drawing whenever no imported body will.
 * Native parts outside the calibrated rig (spear, bow, blade, hammer, wings) stay drawn by the game.
 */
public final class ImportedPartyFieldDraw {
  private static final Logger LOGGER = LogManager.getLogger(ImportedPartyFieldDraw.class);

  /** A drawable imported body. */
  interface Body {
    void update(Model124 source, int cut, int scene, int slot) throws Exception;

    void queue(SubmapObject210 owner);

    void delete();

    /** Told before each update whether the actor is standing (no movement ticks) and which animation it plays. */
    default void standing(final boolean standing, final int animation) {
    }
  }

  /** One character's selected package. */
  interface Replacement {
    FieldFamilyCatalog.Family family();

    Set<String> forms();

    Body create(FieldFamilyCatalog.Form form) throws Exception;

    /** True to keep drawing this form while the game hides only some of its body parts. */
    default boolean keepsBodyThroughPartialHide(final FieldFamilyCatalog.Form form) {
      return false;
    }

    /** False while this body's HD switch is off; the harnesses use the switches for native comparisons. */
    default boolean enabled() {
      return true;
    }
  }

  private record Target(Replacement replacement, FieldFamilyCatalog.Form form) {
    String key() {
      return this.replacement.family().character() + '/' + this.form.id();
    }
  }

  private static final class Entry {
    final SubmapObject210 owner;
    final Target target;
    final Body body;
    long visibility;
    boolean replacing;
    boolean drawn;

    Entry(final SubmapObject210 owner, final Target target, final Body body) {
      this.owner = owner;
      this.target = target;
      this.body = body;
    }
  }

  private static List<Replacement> launchReplacements;
  private static Object launchSelection;
  private static ImportedPartyFieldDraw current;

  private final Supplier<List<Replacement>> replacements;
  private final Function<TmdObjTable1c[], String> geometry;
  private final Map<Integer, Entry> entries = new HashMap<>();
  /** Forms whose body could not be created or posed; the built-in model takes them over until the next submap load. */
  private final Set<String> failed = new HashSet<>();
  private final Map<List<TmdObjTable1c>, String> geometryCache = new HashMap<>();
  private SMap smap;

  ImportedPartyFieldDraw() {
    this(ImportedPartyFieldDraw::launchReplacements, ImportedPartyFieldDraw::fingerprint);
  }

  ImportedPartyFieldDraw(final Supplier<List<Replacement>> replacements, final Function<TmdObjTable1c[], String> geometry) {
    this.replacements = replacements;
    this.geometry = geometry;
  }

  /** This launch's bodies, one per character: the user's selected package, otherwise the built-in rig; empty when neither exists. */
  private static synchronized List<Replacement> launchReplacements() {
    final var selected = ReleaseRuntime.partyFieldReplacements();
    if(launchReplacements == null || launchSelection != selected) {
      launchSelection = selected;
      final var all = new java.util.ArrayList<Replacement>(selected.values().stream().map(verified -> replacement(ImportedFieldPackage.forParty(verified))).toList());
      for(final var family : FieldFamilyCatalog.all()) {
        final var builtIn = selected.containsKey(family.charId()) ? null : BuiltInPartyField.replacement(family);
        if(builtIn != null) {
          all.add(builtIn);
        }
      }
      launchReplacements = List.copyOf(all);
    }
    return launchReplacements;
  }

  private static Replacement replacement(final ImportedFieldPackage pkg) {
    return new Replacement() {
      @Override
      public FieldFamilyCatalog.Family family() {
        return pkg.family();
      }

      @Override
      public Set<String> forms() {
        return pkg.forms();
      }

      @Override
      public Body create(final FieldFamilyCatalog.Form form) throws Exception {
        final ImportedDartFieldModel model = pkg.createModel(form);
        LOGGER.info("Imported field package {} loaded", model.packageId());
        return body(model);
      }
    };
  }

  static Body body(final ImportedDartFieldModel model) {
    return new Body() {
      @Override
      public void update(final Model124 source, final int cut, final int scene, final int slot) {
        model.update(source, cut, scene, slot);
      }

      @Override
      public void queue(final SubmapObject210 owner) {
        model.queue(owner.model_00, owner.texture);
      }

      @Override
      public void delete() {
        model.delete();
      }
    };
  }

  static Body holdingIdleFeet(final Body body, final legend.game.submap.fieldparty.FieldPartyRigSkin rig) {
    return new Body() {
      @Override
      public void standing(final boolean standing, final int animation) {
        rig.holdIdleFeet(standing, animation);
      }

      @Override
      public void update(final Model124 source, final int cut, final int scene, final int slot) throws Exception {
        body.update(source, cut, scene, slot);
      }

      @Override
      public void queue(final SubmapObject210 owner) {
        body.queue(owner);
      }

      @Override
      public void delete() {
        body.delete();
      }
    };
  }

  private static String fingerprint(final TmdObjTable1c[] tables) {
    try {
      return HdBattleFiles.fingerprint(tables);
    } catch(final Exception e) {
      LOGGER.warn("Field model could not be fingerprinted: {}", e.toString());
      return "";
    }
  }

  /** True when an imported body will draw this model, so a built-in HD field mod must leave it alone this frame. */
  public static boolean handles(final Model124 model) {
    final ImportedPartyFieldDraw draw = current;
    if(draw == null) {
      return false;
    }
    final Target target = draw.find(model);
    return target != null && !draw.failed.contains(target.key());
  }

  private Target find(final Model124 model) {
    if(model == null || model.modelParts_00 == null || model.nativeModelSha256 == null) {
      return null;
    }
    for(final var replacement : this.replacements.get()) {
      for(final var form : replacement.family().forms()) {
        if(form.isModel(model.nativeModelSha256) && replacement.forms().contains(form.id()) && model.modelParts_00.length == form.parts()
          && form.fingerprint().equals(this.geometry(model))) {
          return new Target(replacement, form);
        }
      }
    }
    return null;
  }

  private String geometry(final Model124 model) {
    final TmdObjTable1c[] tables = new TmdObjTable1c[model.modelParts_00.length];
    for(int part = 0; part < tables.length; part++) {
      tables[part] = model.modelParts_00[part].tmd_08;
    }
    return this.geometryCache.computeIfAbsent(List.of(tables), key -> this.geometry.apply(tables));
  }

  void loaded(final SMap engineState) {
    this.clear();
    if(!this.replacements.get().isEmpty()) {
      this.smap = engineState;
      this.activate();
    }
  }

  /** Makes {@link #handles} answer for this drawer. */
  void activate() {
    current = this;
  }

  /** Bit of every native part the imported body covers. */
  /** True when the hidden parts take the whole body back to the native model. */
  static boolean hidesBody(final long hidden, final long every, final long body, final boolean keepsThroughPartialHide) {
    // A form listed to stay through partial hides still goes when the script hides every part.
    return (hidden & body) != 0 && !(keepsThroughPartialHide && (hidden & every) != every);
  }

  private static long bodyParts(final Target target) {
    long mask = 0;
    for(int part = 0; part < target.replacement.family().rigParts(); part++) {
      mask |= 1L << target.form.nativePart(part);
    }
    return mask;
  }

  /** Drops everything when the field is being left, as DartFieldMod does for Dart. */
  void rendering() {
    if(this.smap != null && (currentEngineState_8004dd04 != this.smap || switch(this.smap.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18, TRANSITION_TO_COMBAT_19, TRANSITION_TO_TITLE_20, TRANSITION_TO_FMV_21 -> true;
      default -> false;
    })) {
      this.clear();
    }
  }

  void stateChanged(final Object engineState) {
    if(this.smap != null && engineState != this.smap) {
      this.clear();
    }
  }

  void lifecycle(final ScriptLifecycleEvent event) {
    final int index = event.scriptIndex;
    if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE) {
      this.remove(index);
    } else if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      this.postRender(index);
    } else if(event.getLifecycle() == ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK && this.smap != null) {
      final var state = SCRIPTS.getState(index);
      if(state != null && state.innerStruct_00 instanceof final SubmapObject210 owner) {
        this.preRender(index, owner, state.hasAnyFlag(ScriptState.FLAG_RENDERER_NOT_SET | ScriptState.FLAG_CHILD_SCRIPT), this.smap.submap instanceof final RetailSubmap retail ? retail.cut : -1,
          legend.game.Scus94491BpeSegment_8005.submapScene_80052c34);
      }
    }
  }

  void preRender(final int index, final SubmapObject210 owner, final boolean hiddenFlags, final int cut, final int scene) {
    var entry = this.entries.get(index);
    final Target target = this.find(owner.model_00);
    if(entry != null && (entry.owner != owner || !entry.target.equals(target))) {
      this.remove(index);
      entry = null;
    }
    if(target == null || this.failed.contains(target.key())) {
      return;
    }
    // The game hiding any body part (a scripted pose variant, or the whole model) falls back to the native model, as for Dart.
    final long every = (1L << owner.model_00.modelParts_00.length) - 1;
    final boolean keeps = target.replacement.keepsBodyThroughPartialHide(target.form);
    if(!target.replacement.enabled() || owner.hidden_128 || hiddenFlags || hidesBody(owner.model_00.partInvisible_f4, every, bodyParts(target), keeps)) {
      if(entry != null && entry.drawn) {
        DartFieldMod.invalidateNativeCoordinates(owner.model_00);
        entry.drawn = false;
      }
      return;
    }
    if(entry == null) {
      try {
        entry = new Entry(owner, target, target.replacement.create(target.form));
        this.entries.put(index, entry);
        LOGGER.info("Imported field body active on cut {} script {} form {}", cut, index, target.key());
      } catch(final Exception e) {
        this.failed.add(target.key());
        LOGGER.error("Imported field body {} rejected; the built-in model is used", target.key(), e);
        return;
      }
    }
    try {
      entry.body.standing(owner.movementTicks_144 == 0, owner.animIndex_132);
      entry.body.update(owner.model_00, cut, scene, owner.animIndex_132);
      entry.visibility = owner.model_00.partInvisible_f4;
      long keep = 0;
      for(final int part : target.form.nativeVisibleParts()) {
        keep |= 1L << part;
      }
      // Weapons and wings keep whatever visibility the game gave them.
      owner.model_00.partInvisible_f4 = -1L & ~(keep & ~entry.visibility);
      entry.replacing = true;
    } catch(final Exception e) {
      this.failed.add(target.key());
      this.remove(index);
      LOGGER.error("Imported field pose failed for {}; the built-in model is used", target.key(), e);
    }
  }

  void postRender(final int index) {
    final var entry = this.entries.get(index);
    if(entry != null && entry.replacing) {
      entry.owner.model_00.partInvisible_f4 = entry.visibility;
      entry.replacing = false;
      entry.body.queue(entry.owner);
      if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(entry.owner.model_00);
      entry.drawn = true;
      if(legend.game.devbridge.NativeActorDiscovery.enabled()) {
        legend.game.devbridge.NativeActorDiscovery.submitHd(entry.owner.model_00);
      }
    }
  }

  void remove(final int index) {
    final var entry = this.entries.remove(index);
    if(entry != null) {
      if(entry.replacing) {
        entry.owner.model_00.partInvisible_f4 = entry.visibility;
      }
      DartFieldMod.invalidateNativeCoordinates(entry.owner.model_00);
      entry.body.delete();
    }
  }

  void clear() {
    for(final int index : this.entries.keySet().toArray(Integer[]::new)) {
      this.remove(index);
    }
    this.failed.clear();
    this.geometryCache.clear();
    this.smap = null;
    if(current == this) {
      current = null;
    }
  }
}
