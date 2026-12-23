package legend.game.npc;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SubmapObject210;
import legend.game.types.Model124;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Release session, rule selection and per-frame submission evidence. Receipts cover user rules only; built-in NPCs write nothing. */
public final class UserNpcReplacement {
  private static final Logger LOGGER = LogManager.getLogger(UserNpcReplacement.class);
  private static volatile Session session;

  private static final class Session {
    final Path state;
    final NpcRegistry.Revision revision;
    final String pin;
    final Map<String, List<NpcRule>> byModel;
    final IdentityHashMap<SubmapObject210, Boolean> nativeDraws = new IdentityHashMap<>();
    final IdentityHashMap<Model124, Boolean> hdDraws = new IdentityHashMap<>();
    final IdentityHashMap<Model124, Boolean> npcDraws = new IdentityHashMap<>();
    NpcRegistry.Receipt published;
    NpcRegistry.Receipt candidate;
    Object scene;
    final BuiltInNpcs builtIn;
    final Map<String, List<NpcRule>> builtInByModel;

    Session(final Path state, final NpcRegistry.Revision revision, final BuiltInNpcs builtIn) {
      this.state = state;
      this.revision = revision;
      this.pin = NpcRegistry.revisionPin(revision);
      this.byModel = byModel(revision.activeRules());
      this.builtIn = builtIn;
      this.builtInByModel = byModel(builtIn.rules());
    }

    private static Map<String, List<NpcRule>> byModel(final List<NpcRule> rules) {
      return rules.stream().collect(java.util.stream.Collectors.groupingBy(NpcRule::modelSha));
    }

    boolean covers(final Model124 model) {
      return this.byModel.containsKey(model.nativeModelSha256) || this.builtInByModel.containsKey(model.nativeModelSha256);
    }
  }

  private UserNpcReplacement() { }

  public static void activate(final Path state, final boolean hd) { activate(state, hd, BuiltInNpcs.NONE); }

  /** An unusable user registry leaves the release's own NPCs active. */
  public static void activate(final Path state, final boolean hd, final BuiltInNpcs builtIn) {
    session = null;
    if(!hd) return;
    var revision = NpcRegistry.EMPTY;
    try {
      revision = NpcRegistry.read(state).current();
      NpcRegistry.clearReceipt(state);
    } catch(final IOException e) {
      revision = NpcRegistry.EMPTY;
      LOGGER.warn("NPC overrides disabled: {}", e.getMessage());
    }
    start(state, revision, builtIn);
  }

  private static void start(final Path state, final NpcRegistry.Revision revision, final BuiltInNpcs builtIn) {
    session = revision.activeRules().isEmpty() && builtIn.rules().isEmpty() ? null : new Session(state, revision, builtIn);
  }

  public static boolean hasActiveRules() { return session != null; }

  public static boolean watches(final Model124 model) {
    final var active = session;
    return active != null && active.covers(model) && !active.hdDraws.containsKey(model)
      && !active.npcDraws.containsKey(model);
  }

  public static void submitNpc(final Model124 model) {
    final var active = session;
    if(active != null) active.npcDraws.put(model, Boolean.TRUE);
  }

  /** True when a user or built-in NPC package drew this model in the current frame. */
  public static boolean drewNpc(final Model124 model) {
    final var active = session;
    return active != null && active.npcDraws.containsKey(model);
  }

  /** Any matching user rule decides, whatever its scope, including "Use default", which keeps the original actor. */
  public static NpcRule winner(final NpcTargetSnapshot target) {
    final var active = session;
    if(active == null || target == null || !target.eligible() || target.sobjIndex_130() == null) return null;
    final var user = active.byModel.getOrDefault(target.model_sha256(), List.of());
    final var decision = NpcResolver.resolve(target, user);
    if(decision.outcome() != NpcResolver.Outcome.NO_MATCH) return selected(user, decision);
    final var builtIn = active.builtInByModel.getOrDefault(target.model_sha256(), List.of());
    return selected(builtIn, NpcResolver.resolve(target, builtIn));
  }

  private static NpcRule selected(final List<NpcRule> rules, final NpcResolver.Decision decision) {
    if(decision.packageId() == null) return null;
    return rules.stream().filter(rule -> rule.id().equals(decision.winner())).findFirst().orElse(null);
  }

  public static NpcRegistry.RenderPayload load(final NpcRule rule) throws IOException {
    final var active = session;
    if(active == null) throw new IOException("Inactive NPC rule");
    return active.revision.activeRules().contains(rule) ? NpcRegistry.loadForRendering(active.state, rule) : active.builtIn.load(rule);
  }

  public static void beginFrame() {
    final var active = session;
    if(active != null) {
      active.candidate = null;
      active.nativeDraws.clear();
      active.hdDraws.clear();
      active.npcDraws.clear();
    }
  }

  public static void fieldRendered(final RetailSubmap scene, final SubmapObject210 actor, final boolean nativeDraw) {
    final var active = session;
    if(active == null || !active.byModel.containsKey(actor.model_00.nativeModelSha256)) return;
    if(active.scene != scene) {
      invalidate(active);
      active.nativeDraws.clear();
      active.scene = scene;
    }
    active.nativeDraws.put(actor, nativeDraw);
  }

  public static void submitHd(final Model124 model) {
    final var active = session;
    if(active != null && active.covers(model)) active.hdDraws.put(model, Boolean.TRUE);
  }

  public static void invalidatePlacement(final Object scene, final int placed) {
    final var active = session;
    if(active == null || active.scene != scene) return;
    if(active.candidate != null && active.candidate.target().sobjIndex_130() == placed) active.candidate = null;
    if(active.published != null && active.published.target().sobjIndex_130() == placed) invalidate(active);
  }

  public static void invalidateScene(final Object scene) {
    final var active = session;
    if(active == null || active.scene != scene) return;
    active.candidate = null;
    active.scene = null;
    invalidate(active);
  }

  public static void observe(final Object scene, final NpcTargetSnapshot target) {
    observe(scene, target, false);
  }

  private static void observe(final Object scene, final NpcTargetSnapshot target, final boolean submitted) {
    final var active = session;
    if(active == null) return;
    if(active.scene != scene) {
      invalidate(active);
      active.scene = scene;
    }
    if(target == null || target.sobjIndex_130() == null) return;
    final var decision = NpcResolver.resolve(target, active.byModel.getOrDefault(target.model_sha256(), List.of()));
    if(decision.matching().isEmpty()) return;
    if(active.candidate == null || target.sobjIndex_130() < active.candidate.target().sobjIndex_130()) {
      final var result = submitted ? new NpcResolver.Decision(NpcResolver.Outcome.HD_SUBMITTED,
        decision.matching(), decision.winner(), decision.packageId()) : decision;
      active.candidate = new NpcRegistry.Receipt(Instant.now().toString(), active.pin, target, result);
    }
  }

  public static void finishFrame() {
    final var active = session;
    if(active == null) return;
    if(active.scene instanceof final RetailSubmap retail) {
      active.nativeDraws.forEach((actor, drawn) -> observe(retail, retail.npcTarget(actor, drawn, active.hdDraws.containsKey(actor.model_00)),
        active.npcDraws.containsKey(actor.model_00)));
    }
    final var next = active.candidate;
    final var previous = active.published;
    if(next == null) {
      if(previous != null) invalidate(active);
    } else if(previous == null || !next.target().equals(previous.target()) || !next.decision().equals(previous.decision())) {
      try {
        NpcRegistry.record(active.state, next);
        active.published = next;
      } catch(final IOException e) {
        LOGGER.warn("NPC dry-run receipt could not be written; disabling NPC dry runs", e);
        invalidate(active);
        start(active.state, NpcRegistry.EMPTY, active.builtIn);
      }
    }
  }

  private static void invalidate(final Session active) {
    if(active.published == null) return;
    try {
      NpcRegistry.clearReceipt(active.state);
    } catch(final IOException e) {
      LOGGER.warn("NPC dry-run receipt could not be invalidated", e);
    }
    active.published = null;
  }
}
