package legend.game.devbridge;

import legend.game.combat.types.CombatantAnimationOrigin;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import static legend.game.Scus94491BpeSegment_800b.battleStage_800bb0f4;
import static legend.game.Scus94491BpeSegment_800b.encounterId_800bb0f8;
import static legend.game.Scus94491BpeSegment_8006.battleState_8006e398;

/**
 * Phase 11A: read-only publication of one HD battle draw to the development bridge. Lives outside the combat package on purpose (only the generic HD bodies may reference the replay classes). Called from {@code RigBattleHdModel.queue} (render thread) only when {@code devbridge.enable} is set. It copies plain values
 * into an immutable {@link BridgeState.BattleInstance}; it changes nothing in the game and reads only state the render thread already owns.
 */
public final class BattleDrawPublisher {
  private static long drawSerial;
  /** Decoded-keyframe fingerprints are a SHA-256 over the whole clip: computed once per clip instance (identity), never per draw. */
  private static final ConcurrentHashMap<String, Object[]> CLIP_FP = new ConcurrentHashMap<>();
  private record RecordedAnim(Keyframe0c[][] keyframes, CombatantAnimationOrigin origin) { }
  private static final Map<Model124, RecordedAnim> MODEL_ANIM = Collections.synchronizedMap(new WeakHashMap<>());

  private BattleDrawPublisher() { }

  /** Records the authoritative animation origin attached to {@code model}'s currently loaded keyframes. */
  public static void noteModelAnimation(final Model124 model, final CombatantAnimationOrigin origin) {
    if(model == null) {
      return;
    }
    if(origin == null || model.keyframes_90 == null) {
      MODEL_ANIM.remove(model);
      return;
    }
    MODEL_ANIM.put(model, new RecordedAnim(model.keyframes_90, origin));
  }

  /** Resolves the authoritative origin for {@code model} only if its current keyframes match the recorded load event. */
  static CombatantAnimationOrigin resolveOrigin(final Model124 model) {
    final RecordedAnim rec = MODEL_ANIM.get(model);
    return rec != null && rec.keyframes() == model.keyframes_90 ? rec.origin() : null;
  }

  public static void publish(final int charId, final String label, final int rigVersion, final String nativeFingerprint, final int nativeParts, final Model124 model, final boolean hasProp, final boolean propRigid) {
    publish(charId, label, rigVersion, nativeFingerprint, nativeParts, model, hasProp, propRigid, null);
  }

  /** As above; {@code live} (nullable) is the body's Phase 11B preview target: it learns its instance id and the identity of this draw. */
  public static void publish(final int charId, final String label, final int rigVersion, final String nativeFingerprint, final int nativeParts, final Model124 model, final boolean hasProp, final boolean propRigid, final LiveTarget live) {
    if(NativeActorDiscovery.enabled()) {
      NativeActorDiscovery.submitHd(model);
    }
    if(model.keyframes_90 == null || model.keyframes_90.length == 0) {
      return;   // no clip is playing on this model: nothing honest to report
    }
    int index = -1;
    int engineAnim = -1;
    try {
      final var players = battleState_8006e398.playerBents_e40;
      for(int i = 0; i < players.size(); i++) {
        final var p = players.get(i);
        if(p != null && p.innerStruct_00 != null && p.innerStruct_00.model_148 == model) {
          index = i;
          engineAnim = p.innerStruct_00.loadingAnimIndex_26e;
          break;
        }
      }
    } catch(final RuntimeException ignored) {
      // battle state not ready: report what is known
    }
    final String id = index >= 0 ? "battle-p" + index + "-c" + charId : "battle-c" + charId;
    Object[] cached = CLIP_FP.get(id);
    if(cached == null || cached[0] != model.keyframes_90) {
      cached = new Object[] {model.keyframes_90, BattleAnimationCorrection.fingerprint(model.keyframes_90)};
      CLIP_FP.put(id, cached);
    }
    final int perKey = Math.max(1, Math.round(2 * model.interpolationScale));
    final CombatantAnimationOrigin origin = resolveOrigin(model);
    final BattleAnimationCorrection.Replay.ActivePersistent activeCorr = live != null ? live.activePersistent(model) : null;
    final BridgeState.BattleInstance instance = new BridgeState.BattleInstance(
      id, index, charId, label, rigVersion, nativeFingerprint, nativeParts,
      (String)cached[1], model.keyframes_90.length, model.totalFrames_9a, model.currentKeyframe_94, model.subFrameIndex,
      model.disableInterpolation_a2 ? Math.max(1, perKey / 2) : perKey, BattleAnimationCorrection.keyPos(model), model.interpolationScale, model.disableInterpolation_a2,
      engineAnim, hasProp, propRigid, battleStage_800bb0f4, encounterId_800bb0f8, ++drawSerial, BridgeState.now(),
      origin != null ? origin.kind() : "",
      origin != null ? origin.additionId() : "",
      origin != null ? origin.additionName() : "",
      origin != null ? origin.drgnGroup() : -1,
      origin != null ? origin.nativeSlot() : -1,
      origin != null ? origin.displayName() : "",
      activeCorr != null ? activeCorr.name() : "",
      activeCorr != null ? activeCorr.sha256() : ""
    );
    if(live != null) {
      live.setInstanceId(id);
      live.noteDraw(instance);
    }
    BridgeState.publishBattle(instance);
  }
}
