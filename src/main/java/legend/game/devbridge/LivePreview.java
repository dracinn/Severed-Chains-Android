package legend.game.devbridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Phase 11B: the game side of the temporary correction preview and the live pose capture. Registry of the {@link LiveTarget}s (one per HD battle body, only while the bridge is on) plus the
 * {@link DevBridgeServer.PreviewHandler} the server routes controller requests to.
 *
 * <p>The network dispatcher checks the request and correction payload. The draw thread checks the resulting intent against current ownership and target identity before latching it.
 */
public final class LivePreview implements DevBridgeServer.PreviewHandler {
  private static final Logger LOGGER = LogManager.getLogger(LivePreview.class);
  /** Longest a capture request waits for the character to be drawn. */
  static final long CAPTURE_WAIT_MILLIS = 1500;
  private static final List<LiveTarget> ALL = new CopyOnWriteArrayList<>();
  private static final ConcurrentHashMap<String, LiveTarget> BY_ID = new ConcurrentHashMap<>();

  /** The handler the bridge uses. */
  public static final LivePreview HANDLER = new LivePreview();

  private LivePreview() { }

  static void register(final LiveTarget t) {
    ALL.add(t);
  }

  static void bind(final LiveTarget t, final String id) {
    BY_ID.values().removeIf(v -> v == t);
    BY_ID.put(id, t);
  }

  static void unregister(final LiveTarget t) {
    ALL.remove(t);
    BY_ID.values().removeIf(v -> v == t);
  }

  /** The preview state of an instance for the snapshot (any thread). */
  public static JsonObject previewJson(final String instanceId) {
    final LiveTarget t = BY_ID.get(instanceId);
    if(t == null) {
      return BridgeProtocol.missing(BridgeProtocol.UNSUPPORTED, "no preview target is registered for this instance");
    }
    return t.previewJson();
  }

  static JsonObject previewJson(final BridgeState.BattleInstance draw) {
    final LiveTarget target = find(draw.instanceId());
    return target == null ? BridgeProtocol.missing(BridgeProtocol.UNSUPPORTED, "no preview target is registered for this instance") : target.previewJson(draw);
  }

  public static LiveTarget find(final String instanceId) {
    return instanceId == null ? null : BY_ID.get(instanceId);
  }

  /** Test hook. */
  public static void clearForTest() {
    ALL.clear();
    BY_ID.clear();
  }

  private static String str(final JsonObject o, final String k) {
    final JsonElement e = o.get(k);
    return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : "";
  }

  private static JsonObject err(final String code, final String message) {
    return BridgeProtocol.error(code, message.length() > 400 ? message.substring(0, 400) : message, null);
  }

  private static JsonObject sessionProblem(final String sessionId, final JsonObject req) {
    final String s = str(req, "session_id");
    if(!sessionId.equals(s)) {
      return err(BridgeProtocol.ERR_SESSION, "the request is for another game session (the game may have been restarted): connect again");
    }
    return null;
  }

  @Override
  public JsonObject set(final ControllerLease lease, final String sessionId, final JsonObject req) {
    final long deadline = BridgeState.now() + BridgeState.STALE_NANOS;
    final JsonObject bad = sessionProblem(sessionId, req);
    if(bad != null) {
      return bad;
    }
    final LiveTarget t = find(str(req, "instance_id"));
    if(t == null || t.closed()) {
      return err(BridgeProtocol.ERR_UNKNOWN_INSTANCE, "that character is not in the game any more (instance \"" + str(req, "instance_id") + "\")");
    }
    final LiveTarget.Observation observation = t.observation();
    final JsonObject identityProblem = targetProblem(req, observation);
    if(identityProblem != null) {
      return identityProblem;
    }
    final long revision;
    try {
      revision = Long.parseLong(req.get("revision").getAsString());
    } catch(final RuntimeException e) {
      return err(BridgeProtocol.ERR_BAD_REQUEST, "revision must be a whole number");
    }
    if(revision < 1) {
      return err(BridgeProtocol.ERR_BAD_REQUEST, "revision must be 1 or more");
    }
    if(!req.has("payload") || !req.get("payload").isJsonObject()) {
      return err(BridgeProtocol.ERR_BAD_REQUEST, "payload must be a correction object");
    }
    final JsonObject payload = req.getAsJsonObject("payload");
    if(!t.label.equalsIgnoreCase(str(payload, "character"))) {
      return err(BridgeProtocol.ERR_CHARACTER, "the correction is for \"" + str(payload, "character") + "\" but this instance is " + t.label.toLowerCase());
    }
    if(!t.sourceSha.equals(str(payload, "source_sha256"))) {
      return err(BridgeProtocol.ERR_RIG, "the correction was made for a different HD body (source hash differs)");
    }
    if(!t.nativeModelSha.equals(str(payload, "native_model_sha256"))) {
      return err(BridgeProtocol.ERR_NATIVE, "the correction was made for a different native battle model");
    }
    final String clip = str(req, "clip_fingerprint");
    if(clip.isEmpty() || !clip.equals(str(payload, "keyframe_fingerprint"))) {
      return err(BridgeProtocol.ERR_CLIP, "the animation fingerprint of the request does not match the correction's animation");
    }
    if(!t.importedPackageId.isBlank() || req.has("imported_package_id")) {
      if(t.importedPackageId.isBlank() || !req.has("target_generation") || !t.importedPackageId.equals(str(req, "imported_package_id"))) {
        return err(BridgeProtocol.ERR_RIG, "select the active imported package from the current game snapshot");
      }
      if(!clip.equals(observation.clip())) {
        return err(BridgeProtocol.ERR_CLIP, "the imported target must be playing the correction's native animation");
      }
    }
    final BattleAnimationCorrection c;
    try {
      c = BattleAnimationCorrection.loadText(payload.toString(), "live preview", t.rigSchema, t.label.toLowerCase(), t.sourceSha, t.nativeModelSha, t.weapon, true);
    } catch(final IOException | RuntimeException e) {
      return err(BridgeProtocol.ERR_INVALID, "the correction was refused: " + e.getMessage());
    }
    if(!clip.equals(c.keyframeFingerprint)) {
      return err(BridgeProtocol.ERR_CLIP, "the correction's animation does not match the request");
    }
    final LiveTarget.Rejection rej = t.submit(lease, revision, c, observation, deadline);
    if(rej != null) {
      return err(rej.code(), rej.message());
    }
    LOGGER.info("Live preview: {} accepted revision {} for {} ({} key(s))", lease.owner(), revision, t.instanceId(), c.keyframes.size());
    final JsonObject r = new JsonObject();
    r.addProperty("type", "preview_result");
    r.addProperty("instance_id", t.instanceId());
    r.addProperty("revision", revision);
    r.addProperty("state", "submitted");
    r.addProperty("armed_clip_fingerprint", c.keyframeFingerprint);
    r.addProperty("note", "validated and queued for the target's next draw; check the snapshot for its result");
    return r;
  }

  @Override
  public JsonObject restore(final ControllerLease lease, final String sessionId, final JsonObject req) {
    final JsonObject bad = sessionProblem(sessionId, req);
    if(bad != null) {
      return bad;
    }
    final String id = str(req, "instance_id");
    int count = 0;
    if(id.isEmpty()) {
      for(final LiveTarget t : ALL) {
        t.restore(lease);
        count++;
      }
    } else {
      final LiveTarget t = find(id);
      if(t == null || t.closed()) {
        return err(BridgeProtocol.ERR_UNKNOWN_INSTANCE, "that character is not in the game any more (instance \"" + id + "\")");
      }
      final JsonObject identityProblem = targetProblem(req, t.observation());
      if(identityProblem != null) {
        return identityProblem;
      }
      t.restore(lease);
      count = 1;
    }
    final JsonObject r = new JsonObject();
    r.addProperty("type", "preview_result");
    r.addProperty("state", "restoring");
    r.addProperty("targets", count);
    r.addProperty("note", "production animation returns at the next draw");
    return r;
  }

  private static JsonObject targetProblem(final JsonObject request, final LiveTarget.Observation observation) {
    if(request.has("target_generation")) {
      try {
        if(Long.parseLong(request.get("target_generation").getAsString()) != observation.generation()) {
          return err(BridgeProtocol.ERR_UNKNOWN_INSTANCE, "the target has been replaced; select it again from the current game snapshot");
        }
      } catch(final RuntimeException e) {
        return err(BridgeProtocol.ERR_BAD_REQUEST, "target_generation must be a whole number");
      }
    }
    if(request.has("observed_clip_fingerprint") && !observation.clip().equals(str(request, "observed_clip_fingerprint"))) {
      return err(BridgeProtocol.ERR_CLIP, "the target's animation changed since the last Studio snapshot; check the current game state");
    }
    return null;
  }

  @Override
  public JsonObject capture(final String sessionId, final JsonObject req) {
    final JsonObject bad = sessionProblem(sessionId, req);
    if(bad != null) {
      return bad;
    }
    final LiveTarget t = find(str(req, "instance_id"));
    if(t == null || t.closed()) {
      return err(BridgeProtocol.ERR_UNKNOWN_INSTANCE, "that character is not in the game any more (instance \"" + str(req, "instance_id") + "\")");
    }
    final LiveTarget.Observation observation = t.observation();
    final JsonObject identityProblem = targetProblem(req, observation);
    if(identityProblem != null) {
      return identityProblem;
    }
    try {
      final JsonObject r = new JsonObject();
      r.addProperty("type", "pose_capture");
      r.add("capture", t.requestCapture(CAPTURE_WAIT_MILLIS, observation));
      return r;
    } catch(final Exception e) {
      return err(BridgeProtocol.ERR_CAPTURE, String.valueOf(e.getMessage()));
    }
  }

  @Override
  public JsonObject gameControl(final ControllerLease lease, final String sessionId, final JsonObject req) {
    final JsonObject bad = sessionProblem(sessionId, req);
    if(bad != null) {
      return bad;
    }
    final long generation;
    try {
      generation = req.has("battle_generation") ? Long.parseLong(req.get("battle_generation").getAsString()) : 0;
    } catch(final RuntimeException e) {
      return err(BridgeProtocol.ERR_BAD_REQUEST, "battle_generation must be a whole number");
    }
    final String type = str(req, "type");
    switch(type) {
      case "game_pause" -> {
        return GameControl.enqueue(GameControl.Kind.PAUSE, lease, 0, generation).await();
      }
      case "game_resume" -> {
        return GameControl.enqueue(GameControl.Kind.RESUME, lease, 0, generation).await();
      }
      default -> {
        final int ticks;
        try {
          ticks = req.has("ticks") ? Integer.parseInt(req.get("ticks").getAsString()) : 1;
        } catch(final RuntimeException e) {
          return err(BridgeProtocol.ERR_BAD_REQUEST, "ticks must be a whole number");
        }
        return GameControl.enqueue(GameControl.Kind.STEP, lease, ticks, generation).await();
      }
    }
  }

  @Override
  public void release(final ControllerLease lease, final String reason) {
    GameControl.release(lease);
    int n = 0;
    for(final LiveTarget t : ALL) {
      t.release(lease);
      n++;
    }
    LOGGER.info("Live preview: controller {} released ({}); cleared pending work across {} target(s)", lease.owner(), reason, n);
  }
}
