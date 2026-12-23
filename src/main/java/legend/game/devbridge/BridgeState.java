package legend.game.devbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Read-only game-state publication for the development bridge (Phase 11A).
 *
 * <p><b>Threading.</b> The game's render thread is the only writer: when the bridge is enabled ({@link DevBridge#ON}, a {@code static final} so the call sites compile away when it is off) each HD battle draw
 * replaces one immutable {@link BattleInstance} in a {@link ConcurrentHashMap}. Network threads only read: {@link #snapshotJson} copies the immutable values and builds a fresh JSON tree, so no engine object
 * is ever reachable from a network thread, and the render thread never waits for the network (no locks are shared).
 *
 * <p><b>Honesty.</b> The game is authoritative and nothing is derived from a legacy counter: {@code key_pos} is {@code BattleAnimationCorrection.keyPos(model)}, the validated Phase 8.1 rule. The domain is
 * inferred only from supported HD draws (a battle is "battle" while an HD character was drawn in the last {@link #STALE_NANOS}); anything else is reported as unknown with the reason.
 */
public final class BridgeState {
  /** An instance not drawn for this long is no longer listed (scene change, character gone). */
  public static final long STALE_NANOS = 2_000_000_000L;
  /** Entries older than this are forgotten. */
  private static final long FORGET_NANOS = 30_000_000_000L;

  /** One HD battle character as of its last draw. Immutable; created on the render thread. */
  public record BattleInstance(
    String instanceId, int playerIndex, int charId, String character, int rigVersion, String nativeFingerprint, int nativeParts,
    String clipFingerprint, int keyCount, int totalFrames, int counter, int subFrame, int perKey, float keyPos, float interpolationScale, boolean interpolationDisabled,
    int engineAnimIndex, boolean hasProp, boolean propRigid, int stage, int encounterId, long drawSerial, long drawNanos,
    String animKind, String animAdditionId, String animAdditionName, int animDrgnGroup, int animNativeSlot, String animDisplayName,
    String activeCorrectionName, String activeCorrectionSha256
  ) {
    /** Backward-compatible constructor without authoritative animation origin or active correction metadata. */
    public BattleInstance(
      final String instanceId, final int playerIndex, final int charId, final String character, final int rigVersion, final String nativeFingerprint, final int nativeParts,
      final String clipFingerprint, final int keyCount, final int totalFrames, final int counter, final int subFrame, final int perKey, final float keyPos, final float interpolationScale, final boolean interpolationDisabled,
      final int engineAnimIndex, final boolean hasProp, final boolean propRigid, final int stage, final int encounterId, final long drawSerial, final long drawNanos
    ) {
      this(instanceId, playerIndex, charId, character, rigVersion, nativeFingerprint, nativeParts, clipFingerprint, keyCount, totalFrames, counter, subFrame, perKey, keyPos, interpolationScale, interpolationDisabled,
        engineAnimIndex, hasProp, propRigid, stage, encounterId, drawSerial, drawNanos, "", "", "", -1, -1, "", "", "");
    }

    /** Backward-compatible constructor without active correction metadata. */
    public BattleInstance(
      final String instanceId, final int playerIndex, final int charId, final String character, final int rigVersion, final String nativeFingerprint, final int nativeParts,
      final String clipFingerprint, final int keyCount, final int totalFrames, final int counter, final int subFrame, final int perKey, final float keyPos, final float interpolationScale, final boolean interpolationDisabled,
      final int engineAnimIndex, final boolean hasProp, final boolean propRigid, final int stage, final int encounterId, final long drawSerial, final long drawNanos,
      final String animKind, final String animAdditionId, final String animAdditionName, final int animDrgnGroup, final int animNativeSlot, final String animDisplayName
    ) {
      this(instanceId, playerIndex, charId, character, rigVersion, nativeFingerprint, nativeParts, clipFingerprint, keyCount, totalFrames, counter, subFrame, perKey, keyPos, interpolationScale, interpolationDisabled,
        engineAnimIndex, hasProp, propRigid, stage, encounterId, drawSerial, drawNanos, animKind, animAdditionId, animAdditionName, animDrgnGroup, animNativeSlot, animDisplayName, "", "");
    }
  }

  private static volatile LongSupplier clock = System::nanoTime;
  private static final ConcurrentHashMap<String, BattleInstance> BATTLE = new ConcurrentHashMap<>();
  private static volatile long lastBattleNanos = Long.MIN_VALUE;

  private BridgeState() { }

  /** Render thread. Replaces the instance's snapshot. */
  public static void publishBattle(final BattleInstance i) {
    BATTLE.put(i.instanceId(), i);
    lastBattleNanos = i.drawNanos();
  }

  public static long now() {
    return clock.getAsLong();
  }

  /** Test hook: a controllable clock. Pass null to restore the system clock. */
  public static void setClockForTest(final LongSupplier c) {
    clock = c == null ? System::nanoTime : c;
  }

  /** Test hook: forgets everything published. */
  public static void clearForTest() {
    BATTLE.clear();
    lastBattleNanos = Long.MIN_VALUE;
  }

  /** The live (not stale) battle instances, ordered by instance id. */
  public static List<BattleInstance> liveBattle(final long nowNanos) {
    final List<BattleInstance> out = new ArrayList<>();
    for(final var e : BATTLE.entrySet()) {
      final long age = nowNanos - e.getValue().drawNanos();
      if(age > FORGET_NANOS) {
        BATTLE.remove(e.getKey(), e.getValue());
      } else if(age <= STALE_NANOS) {
        out.add(e.getValue());
      }
    }
    out.sort(Comparator.comparing(BattleInstance::instanceId));
    return out;
  }

  /** Builds the snapshot object of protocol version 1 from published state (any thread). */
  public static JsonObject snapshotJson(final String sessionId, final String engineId, final long seq) {
    return build(sessionId, engineId, seq, now(), liveBattle(now()), lastBattleNanos);
  }

  /** Pure builder (tested): the snapshot for these live instances at {@code nowNanos}. */
  public static JsonObject build(final String sessionId, final String engineId, final long seq, final long nowNanos, final List<BattleInstance> live, final long lastBattle) {
    final JsonObject s = new JsonObject();
    s.addProperty("session_id", sessionId);
    s.addProperty("seq", seq);
    s.addProperty("taken_at_ms", System.currentTimeMillis());
    s.add("engine_id", engineId == null || engineId.isBlank() ? BridgeProtocol.missing(BridgeProtocol.UNKNOWN, "the launch did not set -Ddevbridge.engineId") : BridgeProtocol.ok(engineId));
    s.addProperty("read_only", true);
    s.add("game", GameControl.json());

    if(!live.isEmpty()) {
      s.add("domain", BridgeProtocol.ok("battle"));
      final BattleInstance f = live.get(0);
      final JsonObject scene = new JsonObject();
      scene.addProperty("kind", "battle");
      scene.addProperty("stage", f.stage());
      scene.addProperty("encounter_id", f.encounterId());
      s.add("scene", BridgeProtocol.field(BridgeProtocol.OK, scene, null));
    } else {
      final String why = lastBattle == Long.MIN_VALUE
        ? "no supported HD character has been drawn yet (menu, field, or a battle without a supported HD character); only battle is supported in this version"
        : String.format("the last supported HD battle draw was %.1f s ago (scene change, menu, or the HD character left)", (nowNanos - lastBattle) / 1e9);
      s.add("domain", BridgeProtocol.missing(BridgeProtocol.UNKNOWN, why));
      s.add("scene", BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "no supported scene is active"));
    }

    final JsonArray arr = new JsonArray();
    for(final BattleInstance i : live) {
      arr.add(instanceJson(i, nowNanos));
    }
    s.add("instances", arr);
    s.addProperty("instance_count", live.size());
    return s;
  }

  private static JsonObject instanceJson(final BattleInstance i, final long nowNanos) {
    final JsonObject o = new JsonObject();
    o.addProperty("instance_id", i.instanceId());
    o.addProperty("domain", "battle");
    final JsonObject ch = new JsonObject();
    ch.addProperty("name", i.character());
    ch.addProperty("char_id", i.charId());
    ch.addProperty("party_index", i.playerIndex());
    o.add("character", ch);
    o.add("rig_version", BridgeProtocol.ok(i.rigVersion()));
    o.add("native_model_fingerprint", BridgeProtocol.ok(i.nativeFingerprint()));
    o.addProperty("native_parts", i.nativeParts());
    final JsonObject clip = new JsonObject();
    clip.addProperty("fingerprint", i.clipFingerprint());
    clip.addProperty("fingerprint_kind", "sha256 of the decoded keyframes (same rule as correction activation)");
    clip.addProperty("key_count", i.keyCount());
    clip.addProperty("total_frames", i.totalFrames());
    o.add("clip", clip);
    final JsonObject anim = new JsonObject();
    anim.add("engine_anim_index", BridgeProtocol.ok(i.engineAnimIndex()));
    if(i.animDisplayName() != null && !i.animDisplayName().isEmpty()) {
      anim.add("name", BridgeProtocol.ok(i.animDisplayName()));
      anim.add("studio_slot", i.animNativeSlot() >= 0 ? BridgeProtocol.ok(i.animNativeSlot()) : BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "native slot was not recorded"));
      anim.add("kind", i.animKind() != null && !i.animKind().isEmpty() ? BridgeProtocol.ok(i.animKind()) : BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "animation kind was not recorded"));
      anim.add("addition_id", i.animAdditionId() != null && !i.animAdditionId().isEmpty() ? BridgeProtocol.ok(i.animAdditionId()) : BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "not an Addition animation"));
      anim.add("addition_name", i.animAdditionName() != null && !i.animAdditionName().isEmpty() ? BridgeProtocol.ok(i.animAdditionName()) : BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "not an Addition animation"));
      anim.add("drgn_group", i.animDrgnGroup() >= 0 ? BridgeProtocol.ok(i.animDrgnGroup()) : BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "no DRGN0.BIN group for this animation"));
    } else {
      anim.add("name", BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "the engine does not name animations; a reader identifies the clip by its fingerprint"));
      anim.add("studio_slot", BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "the engine index is not the exported battle slot; identify by fingerprint"));
    }
    o.add("animation", anim);
    final JsonObject t = new JsonObject();
    t.addProperty("key_pos", i.keyPos());
    t.addProperty("key_pos_rule", "BattleAnimationCorrection.keyPos (Phase 8.1F.3A.2): counter - 1 + subFrame / framesPerKey");
    t.addProperty("counter", i.counter());
    t.addProperty("sub_frame", i.subFrame());
    t.addProperty("frames_per_key", i.perKey());
    t.addProperty("interpolation_scale", i.interpolationScale());
    t.addProperty("interpolation_disabled", i.interpolationDisabled());
    t.addProperty("draw_serial", i.drawSerial());
    t.addProperty("last_draw_age_ms", Math.max(0L, (nowNanos - i.drawNanos()) / 1_000_000L));
    o.add("timing", t);
    o.add("playback", BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "paused/playing is not reliably known to the engine; this version never pauses or steps the game"));
    final JsonObject cap = new JsonObject();
    cap.addProperty("joints", true);
    cap.addProperty("weapon", i.hasProp() && i.propRigid());
    cap.addProperty("root", !(i.hasProp() && !i.propRigid()));
    cap.addProperty("grounding", false);
    cap.addProperty("source", "static rule of the HD body (mirrors the Studio replay support); no correction is applied by this bridge");
    o.add("correction_capabilities", cap);
    o.add("preview", LivePreview.previewJson(i));
    final JsonObject activeCorr = new JsonObject();
    final boolean corrLoaded = i.activeCorrectionSha256() != null && !i.activeCorrectionSha256().isEmpty();
    activeCorr.addProperty("loaded", corrLoaded);
    if(corrLoaded) {
      activeCorr.addProperty("name", i.activeCorrectionName() != null ? i.activeCorrectionName() : "");
      activeCorr.addProperty("sha256", i.activeCorrectionSha256());
    }
    o.add("active_correction", activeCorr);
    return o;
  }

  /** A JSON number from a long (convenience for tests). */
  public static JsonPrimitive num(final long v) {
    return new JsonPrimitive(v);
  }
}
