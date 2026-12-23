package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 11A: an immutable, parsed copy of one development-bridge snapshot (protocol 1). Parsing is tolerant of missing optional parts but never invents a value: a field the game reported as unknown,
 * unavailable or unsupported keeps that status and its reason.
 */
public record LiveSnapshot(String sessionId, long seq, String engineId, String engineIdStatus, String domain, String domainStatus, String domainReason, String sceneText, List<Instance> instances, long receivedNanos, Game game, NativeActors.Snapshot nativeActors) {
  public LiveSnapshot(final String sessionId, final long seq, final String engineId, final String engineIdStatus, final String domain, final String domainStatus, final String domainReason, final String sceneText, final List<Instance> instances, final long receivedNanos, final Game game) {
    this(sessionId, seq, engineId, engineIdStatus, domain, domainStatus, domainReason, sceneText, instances, receivedNanos, game, NativeActors.Snapshot.UNAVAILABLE);
  }
  /** The game's pause state (Phase 11C): {@code pausedBy} is none, bridge (this Studio or another controller) or game (paused by something else). */
  public record Game(boolean known, boolean paused, String pausedBy, String owner, long ticksStepped, int stepsPending, String stepUnit, long battleGeneration) {
    public static final Game UNKNOWN = new Game(false, false, "none", "", 0, 0, "", 0);
  }

  /** The Phase 11A/11B shape: no game state. */
  public LiveSnapshot(final String sessionId, final long seq, final String engineId, final String engineIdStatus, final String domain, final String domainStatus, final String domainReason, final String sceneText, final List<Instance> instances, final long receivedNanos) {
    this(sessionId, seq, engineId, engineIdStatus, domain, domainStatus, domainReason, sceneText, instances, receivedNanos, Game.UNKNOWN);
  }

  public record ImportedTarget(String packageId, String sourceSha, String calibration, String nativeModelSha, int correctionVersion) {
    static final ImportedTarget UNKNOWN = new ImportedTarget("", "", "", "", -1);
  }

  /** One HD character in the game. {@code engineAnimIndex} is -1 when not reported. */
  public record Instance(
    String id, String character, int charId, int partyIndex, int rigVersion, String nativeFingerprint, int nativeParts,
    String clipFingerprint, int keyCount, int totalFrames, int counter, int subFrame, int framesPerKey, float keyPos, long drawSerial, long ageMs, int engineAnimIndex,
    boolean capJoints, boolean capWeapon, boolean capRoot, boolean capGrounding, String animationNameStatus, String playbackStatus,
    String previewState, long previewSubmitted, long previewApplied, String previewOwner, long previewFrames, String previewClip,
    long targetGeneration, long previewRejected, String previewRejectionCode, String previewRequestOwner,
    String animName, String animKind, String animAdditionId, String animAdditionName, int animDrgnGroup, int animNativeSlot,
    boolean activeCorrectionLoaded, String activeCorrectionName, String activeCorrectionSha256, ImportedTarget importedTarget
  ) {
    /** The Phase 11A shape: no preview or authoritative animation identity information. */
    public Instance(
      final String id, final String character, final int charId, final int partyIndex, final int rigVersion, final String nativeFingerprint, final int nativeParts,
      final String clipFingerprint, final int keyCount, final int totalFrames, final int counter, final int subFrame, final int framesPerKey, final float keyPos, final long drawSerial, final long ageMs, final int engineAnimIndex,
      final boolean capJoints, final boolean capWeapon, final boolean capRoot, final boolean capGrounding, final String animationNameStatus, final String playbackStatus
    ) {
      this(id, character, charId, partyIndex, rigVersion, nativeFingerprint, nativeParts, clipFingerprint, keyCount, totalFrames, counter, subFrame, framesPerKey, keyPos, drawSerial, ageMs, engineAnimIndex, capJoints, capWeapon, capRoot, capGrounding,
        animationNameStatus, playbackStatus, "unsupported", 0, 0, "", 0, "", 0, 0, "", "", "", "", "", "", -1, -1, false, "", "", ImportedTarget.UNKNOWN);
    }

    /** The Phase 11B/11C shape: preview information without authoritative animation origin metadata. */
    public Instance(
      final String id, final String character, final int charId, final int partyIndex, final int rigVersion, final String nativeFingerprint, final int nativeParts,
      final String clipFingerprint, final int keyCount, final int totalFrames, final int counter, final int subFrame, final int framesPerKey, final float keyPos, final long drawSerial, final long ageMs, final int engineAnimIndex,
      final boolean capJoints, final boolean capWeapon, final boolean capRoot, final boolean capGrounding, final String animationNameStatus, final String playbackStatus,
      final String previewState, final long previewSubmitted, final long previewApplied, final String previewOwner, final long previewFrames, final String previewClip,
      final long targetGeneration, final long previewRejected, final String previewRejectionCode, final String previewRequestOwner
    ) {
      this(id, character, charId, partyIndex, rigVersion, nativeFingerprint, nativeParts, clipFingerprint, keyCount, totalFrames, counter, subFrame, framesPerKey, keyPos, drawSerial, ageMs, engineAnimIndex, capJoints, capWeapon, capRoot, capGrounding,
        animationNameStatus, playbackStatus, previewState, previewSubmitted, previewApplied, previewOwner, previewFrames, previewClip, targetGeneration, previewRejected, previewRejectionCode, previewRequestOwner,
        "", "", "", "", -1, -1, false, "", "", ImportedTarget.UNKNOWN);
    }

    /** Backward-compatible constructor without active correction metadata. */
    public Instance(
      final String id, final String character, final int charId, final int partyIndex, final int rigVersion, final String nativeFingerprint, final int nativeParts,
      final String clipFingerprint, final int keyCount, final int totalFrames, final int counter, final int subFrame, final int framesPerKey, final float keyPos, final long drawSerial, final long ageMs, final int engineAnimIndex,
      final boolean capJoints, final boolean capWeapon, final boolean capRoot, final boolean capGrounding, final String animationNameStatus, final String playbackStatus,
      final String previewState, final long previewSubmitted, final long previewApplied, final String previewOwner, final long previewFrames, final String previewClip,
      final long targetGeneration, final long previewRejected, final String previewRejectionCode, final String previewRequestOwner,
      final String animName, final String animKind, final String animAdditionId, final String animAdditionName, final int animDrgnGroup, final int animNativeSlot
    ) {
      this(id, character, charId, partyIndex, rigVersion, nativeFingerprint, nativeParts, clipFingerprint, keyCount, totalFrames, counter, subFrame, framesPerKey, keyPos, drawSerial, ageMs, engineAnimIndex, capJoints, capWeapon, capRoot, capGrounding,
        animationNameStatus, playbackStatus, previewState, previewSubmitted, previewApplied, previewOwner, previewFrames, previewClip, targetGeneration, previewRejected, previewRejectionCode, previewRequestOwner,
        animName, animKind, animAdditionId, animAdditionName, animDrgnGroup, animNativeSlot, false, "", "", ImportedTarget.UNKNOWN);
    }
  }

  public static LiveSnapshot parse(final JsonObject s, final long receivedNanos) {
    final List<Instance> list = new ArrayList<>();
    final JsonArray arr = s.has("instances") && s.get("instances").isJsonArray() ? s.getAsJsonArray("instances") : new JsonArray();
    for(final JsonElement e : arr) {
      if(!e.isJsonObject()) {
        continue;
      }
      final JsonObject o = e.getAsJsonObject();
      final JsonObject ch = obj(o, "character"), clip = obj(o, "clip"), t = obj(o, "timing"), cap = obj(o, "correction_capabilities"), anim = obj(o, "animation"), pv = obj(o, "preview"), ac = obj(o, "active_correction");
      final JsonObject imported = obj(pv, "imported_target");
      list.add(new Instance(
        str(o, "instance_id", ""), str(ch, "name", "?"), (int)num(ch, "char_id", -1), (int)num(ch, "party_index", -1), (int)fieldNum(o, "rig_version", -1), fieldStr(o, "native_model_fingerprint", ""), (int)num(o, "native_parts", 0),
        str(clip, "fingerprint", ""), (int)num(clip, "key_count", 0), (int)num(clip, "total_frames", 0), (int)num(t, "counter", 0), (int)num(t, "sub_frame", 0), (int)num(t, "frames_per_key", 1), (float)num(t, "key_pos", 0), (long)num(t, "draw_serial", 0),
        (long)num(t, "last_draw_age_ms", 0), (int)fieldNum(anim, "engine_anim_index", -1),
        bool(cap, "joints"), bool(cap, "weapon"), bool(cap, "root"), bool(cap, "grounding"), status(anim, "name"), status(o, "playback"),
        pv.has("state") ? str(pv, "state", "unsupported") : "unsupported", (long)num(pv, "submitted_revision", 0), (long)num(pv, "applied_revision", 0), str(pv, "owner", ""), (long)num(pv, "applied_frames", 0), str(pv, "armed_clip_fingerprint", ""),
        (long)num(pv, "target_generation", 0), (long)num(pv, "rejected_revision", 0), str(pv, "rejection_code", ""), str(pv, "request_owner", ""),
        fieldStr(anim, "name", ""), fieldStr(anim, "kind", ""), fieldStr(anim, "addition_id", ""), fieldStr(anim, "addition_name", ""), (int)fieldNum(anim, "drgn_group", -1), (int)fieldNum(anim, "studio_slot", -1),
        bool(ac, "loaded"), str(ac, "name", ""), str(ac, "sha256", ""),
        new ImportedTarget(str(imported, "package_id", ""), str(imported, "source_sha256", ""), str(imported, "calibration_fingerprint", ""),
          str(imported, "native_model_sha256", ""), (int)num(imported, "correction_version", -1))
      ));
    }
    final JsonObject domain = obj(s, "domain"), scene = obj(s, "scene"), engine = obj(s, "engine_id");
    String sceneText = "unavailable";
    if("ok".equals(str(scene, "status", "")) && scene.has("value") && scene.get("value").isJsonObject()) {
      final JsonObject v = scene.getAsJsonObject("value");
      sceneText = str(v, "kind", "?") + " stage " + (int)num(v, "stage", -1) + ", encounter " + (int)num(v, "encounter_id", -1);
    }
    return new LiveSnapshot(str(s, "session_id", ""), (long)num(s, "seq", 0), str(engine, "value", ""), str(engine, "status", "unknown"), str(domain, "value", ""), str(domain, "status", "unknown"), str(domain, "reason", ""),
      sceneText, List.copyOf(list), receivedNanos, parseGame(s), NativeActors.parse(s));
  }

  private static Game parseGame(final JsonObject s) {
    final JsonObject g = obj(s, "game");
    if(!g.has("paused")) {
      return Game.UNKNOWN;
    }
    return new Game(true, bool(g, "paused"), str(g, "paused_by", "none"), str(g, "owner", ""), (long)num(g, "ticks_stepped", 0), (int)num(g, "steps_pending", 0), str(g, "step_unit", ""), (long)num(g, "battle_generation", 0));
  }

  public Instance find(final String id) {
    for(final Instance i : this.instances) {
      if(i.id().equals(id)) {
        return i;
      }
    }
    return null;
  }

  private static JsonObject obj(final JsonObject o, final String k) {
    return o != null && o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : new JsonObject();
  }

  private static String str(final JsonObject o, final String k, final String d) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : d;
  }

  private static double num(final JsonObject o, final String k, final double d) {
    try {
      return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsDouble() : d;
    } catch(final NumberFormatException ex) {
      return d;
    }
  }

  private static boolean bool(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsBoolean();
  }

  private static double fieldNum(final JsonObject o, final String k, final double d) {
    final JsonObject f = obj(o, k);
    return "ok".equals(str(f, "status", "")) ? num(f, "value", d) : d;
  }

  private static String fieldStr(final JsonObject o, final String k, final String d) {
    final JsonObject f = obj(o, k);
    return "ok".equals(str(f, "status", "")) ? str(f, "value", d) : d;
  }

  private static String status(final JsonObject o, final String k) {
    return str(obj(o, k), "status", "unknown");
  }
}
