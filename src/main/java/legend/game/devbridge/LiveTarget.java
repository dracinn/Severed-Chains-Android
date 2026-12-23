package legend.game.devbridge;

import com.google.gson.JsonObject;
import legend.game.submap.fieldparty.BattleAnimationCorrection;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.submap.fieldparty.LivePoseCapture;
import legend.game.types.Model124;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Phase 11B: one HD battle body (one character instance) that the development bridge may preview a correction on. Created by the body only when {@code devbridge.enable} is set.
 *
 * <p>Validated requests enter a one-slot mailbox. The draw thread rechecks their lease, target, scene and observed clip before installing them. The replay only uses the overlay on matching clips.
 */
public final class LiveTarget {
  private static final AtomicLong GENERATIONS = new AtomicLong();

  record Observation(long generation, String clip, Object battle) { }

  private record Pending(BattleAnimationCorrection correction, long revision, ControllerLease lease, Observation observation, long deadline) { }
  private record Capture(Observation observation, CompletableFuture<JsonObject> result) { }

  public final String label;
  public final int charId, nativeParts, rigVersion;
  public final String nativeFingerprint, sourceSha, nativeModelSha;
  public final boolean hasProp, propRigid;
  final BattleAnimationCorrection.RigSchema rigSchema;
  final BattleAnimationCorrection.WeaponIdentity weapon;
  final String importedPackageId;
  private final BattleAnimationCorrection.Replay replay;
  private final Supplier<JsonObject> poser;

  private volatile String instanceId = "";
  private long generation;
  private long firstDrawSerial;
  private Pending pending, overlay; // guarded by this
  private final AtomicReference<Capture> captureRequest = new AtomicReference<>();
  private volatile boolean closed;
  private long submittedRevision;
  private ControllerLease submittedLease;
  private long rejectedRevision;
  private String rejectionCode = "";
  private boolean matched;
  private long appliedFrames;
  private BridgeState.BattleInstance lastDraw;
  private Object drawBattle;

  public LiveTarget(final String label, final int charId, final int rigVersion, final String nativeFingerprint, final int nativeParts, final String sourceSha, final String nativeModelSha, final boolean hasProp,
    final boolean propRigid, final FieldPartyRigSkin skin, final BattleAnimationCorrection.WeaponIdentity weapon, final BattleAnimationCorrection.Replay replay, final LivePoseCapture poser) {
    this(label, charId, rigVersion, nativeFingerprint, nativeParts, sourceSha, nativeModelSha, hasProp, propRigid,
      BattleAnimationCorrection.RigSchema.forV3(skin), weapon, replay, poser == null ? null : poser::capture);
  }

  public LiveTarget(final String label, final int charId, final int rigVersion, final String nativeFingerprint, final int nativeParts, final String sourceSha, final String nativeModelSha, final boolean hasProp,
    final boolean propRigid, final BattleAnimationCorrection.RigSchema rigSchema, final BattleAnimationCorrection.WeaponIdentity weapon, final BattleAnimationCorrection.Replay replay, final Supplier<JsonObject> poser) {
    this(label, charId, rigVersion, nativeFingerprint, nativeParts, sourceSha, nativeModelSha, hasProp, propRigid, rigSchema, weapon, replay, poser, "");
  }

  public LiveTarget(final String label, final int charId, final int rigVersion, final String nativeFingerprint, final int nativeParts, final String sourceSha, final String nativeModelSha, final boolean hasProp,
    final boolean propRigid, final BattleAnimationCorrection.RigSchema rigSchema, final BattleAnimationCorrection.WeaponIdentity weapon, final BattleAnimationCorrection.Replay replay, final Supplier<JsonObject> poser,
    final String importedPackageId) {
    this.label = label;
    this.charId = charId;
    this.rigVersion = rigVersion;
    this.nativeFingerprint = nativeFingerprint;
    this.nativeParts = nativeParts;
    this.sourceSha = sourceSha;
    this.nativeModelSha = nativeModelSha;
    this.hasProp = hasProp;
    this.propRigid = propRigid;
    this.rigSchema = rigSchema;
    this.weapon = weapon;
    this.importedPackageId = importedPackageId;
    this.replay = replay;
    this.poser = poser;
    LivePreview.register(this);
  }

  public String instanceId() {
    return this.instanceId;
  }

  /** Active persistent correction loaded in the engine for {@code model}'s current clip, or null if none is active. */
  BattleAnimationCorrection.Replay.ActivePersistent activePersistent(final Model124 model) {
    return this.replay != null ? this.replay.activePersistent(model) : null;
  }

  synchronized void setInstanceId(final String id) {
    if(!id.equals(this.instanceId)) {
      this.instanceId = id;
      this.generation = GENERATIONS.incrementAndGet();
      this.firstDrawSerial = 0;
      this.lastDraw = null;
      LivePreview.bind(this, id);
    }
  }

  /** The correction replay of this body (production corrections plus the live overlay slot). */
  public BattleAnimationCorrection.Replay replay() {
    return this.replay;
  }

  public boolean closed() {
    return this.closed;
  }

  synchronized Observation observation() {
    return new Observation(this.generation, this.lastDraw == null ? "" : this.lastDraw.clipFingerprint(), this.drawBattle);
  }

  /** Result of {@link #submit}: {@code null} = accepted, otherwise the stable error code and message. */
  public record Rejection(String code, String message) { }

  /** Hands a validated correction to the render thread. Rejects a revision that is not newer than the last one from the same owner (a late or duplicate request), leaving the last valid state untouched. */
  synchronized Rejection submit(final ControllerLease lease, final long revision, final BattleAnimationCorrection correction, final Observation observation, final long deadline) {
    if(!lease.active()) {
      return new Rejection(BridgeProtocol.ERR_NOT_CONTROLLER, "the controller ended during validation");
    }
    if(this.closed || observation.generation() != this.generation || LivePreview.find(this.instanceId) != this) {
      return new Rejection(BridgeProtocol.ERR_UNKNOWN_INSTANCE, "the character is no longer in the game");
    }
    if(!observation.equals(this.observation())) {
      return new Rejection(BridgeProtocol.ERR_CLIP, "the target changed during preview validation");
    }
    if(BridgeState.now() - deadline >= 0) {
      return new Rejection("engine_busy", "the preview expired before submission");
    }
    if(lease == this.submittedLease && revision <= this.submittedRevision) {
      return new Rejection(BridgeProtocol.ERR_STALE, "revision " + revision + " is not newer than the accepted revision " + this.submittedRevision);
    }
    this.submittedRevision = revision;
    this.submittedLease = lease;
    this.rejectedRevision = 0;
    this.rejectionCode = "";
    this.pending = new Pending(correction, revision, lease, observation, deadline);
    return null;
  }

  /** Queues "restore production" for the next draw. Idempotent. */
  synchronized void restore(final ControllerLease lease) {
    if(lease.active() && (this.submittedLease == lease || this.overlay != null && this.overlay.lease() == lease)) {
      this.pending = new Pending(null, this.submittedRevision, lease, this.observation(), 0);
      this.rejectedRevision = 0;
      this.rejectionCode = "";
    }
  }

  /** The controller is gone: restore production and forget its revision counter, so a new controller may start again from 1. */
  synchronized void release(final ControllerLease lease) {
    if(this.pending != null && this.pending.lease() == lease) {
      this.pending = null;
    }
    if(this.submittedLease == lease) {
      this.submittedRevision = 0;
      this.submittedLease = null;
      this.rejectedRevision = 0;
      this.rejectionCode = "";
    }
  }

  /** The body was deleted (target-instance destruction): nothing may be applied or captured any more. */
  public synchronized void close() {
    this.closed = true;
    this.pending = null;
    this.install(null);
    final Capture c = this.captureRequest.getAndSet(null);
    if(c != null) {
      c.result().completeExceptionally(new IllegalStateException("the character left the game"));
    }
    LivePreview.unregister(this);
  }

  /** Asks the render thread for a copy of the rendered pose at its next draw and waits (bounded). Returns the JSON or throws with a user-facing reason. */
  public JsonObject requestCapture(final long timeoutMillis) throws Exception {
    return this.requestCapture(timeoutMillis, this.observation());
  }

  JsonObject requestCapture(final long timeoutMillis, final Observation observation) throws Exception {
    final Capture capture = new Capture(observation, new CompletableFuture<>());
    synchronized(this) {
      if(this.closed) {
        throw new IllegalStateException("the character left the game");
      }
      if(!this.captureRequest.compareAndSet(null, capture)) {
        throw new IllegalStateException("another pose capture is already waiting for this character");
      }
    }
    try {
      return capture.result().get(timeoutMillis, TimeUnit.MILLISECONDS);
    } catch(final TimeoutException e) {
      throw new IllegalStateException("the character was not drawn within " + timeoutMillis + " ms (a menu, a pause or a scene change?)");
    } catch(final ExecutionException e) {
      throw new IllegalStateException(e.getCause() == null ? "capture failed" : e.getCause().getMessage());
    } finally {
      this.captureRequest.compareAndSet(capture, null);
    }
  }

  /** Immutable view of the preview state for the snapshot (any thread). */
  public synchronized JsonObject previewJson() {
    final JsonObject o = new JsonObject();
    final Pending p = this.pending;
    final String state = p != null && p.lease().active() ? p.correction() == null ? "restoring" : "submitted"
      : this.overlay == null ? "none" : !this.overlay.lease().active() ? "restoring" : this.matched ? "applying" : "armed";
    o.addProperty("state", state);
    o.addProperty("target_generation", this.generation);
    o.addProperty("submitted_revision", this.submittedRevision);
    o.addProperty("applied_revision", this.overlay == null ? 0 : this.overlay.revision());
    o.addProperty("owner", p != null ? p.lease().owner() : this.overlay != null ? this.overlay.lease().owner() : "");
    o.addProperty("applied_frames", this.appliedFrames);
    o.addProperty("armed_clip_fingerprint", this.overlay == null ? "" : this.overlay.correction().keyframeFingerprint);
    o.addProperty("rejected_revision", this.rejectedRevision);
    o.addProperty("rejection_code", this.rejectionCode);
    o.addProperty("request_owner", this.submittedLease == null ? "" : this.submittedLease.owner());
    if(!this.importedPackageId.isBlank()) {
      final JsonObject identity = new JsonObject();
      identity.addProperty("package_id", this.importedPackageId);
      identity.addProperty("source_sha256", this.sourceSha);
      identity.addProperty("calibration_fingerprint", this.rigSchema.calibrationFingerprint());
      identity.addProperty("native_model_sha256", this.nativeModelSha);
      identity.addProperty("correction_version", BattleAnimationCorrection.VERSION);
      o.add("imported_target", identity);
    }
    return o;
  }

  synchronized JsonObject previewJson(final BridgeState.BattleInstance draw) {
    if(this.closed || this.lastDraw == null || this.firstDrawSerial > draw.drawSerial() || !this.instanceId.equals(draw.instanceId())) {
      return BridgeProtocol.missing(BridgeProtocol.UNAVAILABLE, "the published draw is for a previous target");
    }
    return this.previewJson();
  }

  // ---- render thread only --------------------------------------------------------------------------------------------------------------------------------

  /** Start of a draw, before any stage: installs the pending value (the safe boundary) and records whether the preview corrects the clip playing now. */
  public synchronized void beginDraw(final Model124 model) {
    if(this.overlay != null && (!this.overlay.lease().active() || !this.sameTarget(this.overlay.observation()))) {
      this.install(null);
    }
    final Pending p = this.pending;
    this.pending = null;
    if(p != null) {
      if(p.correction() == null) {
        if(this.overlay != null && this.overlay.lease() == p.lease()) {
          this.install(null);
        }
      } else {
        final String rejection = this.recheck(p, model);
        if(rejection.isEmpty()) {
          this.install(p);
        } else {
          this.rejectedRevision = p.revision();
          this.rejectionCode = rejection;
        }
      }
    }
    this.matched = this.overlay != null && this.replay.overlayMatches(model);
    if(this.matched) {
      this.appliedFrames++;
    }
  }

  private boolean sameTarget(final Observation observation) {
    return !this.closed && observation.generation() == this.generation && LivePreview.find(this.instanceId) == this && observation.battle() == GameControl.observedBattle();
  }

  private String recheck(final Pending p, final Model124 model) {
    if(!p.lease().active()) {
      return BridgeProtocol.ERR_NOT_CONTROLLER;
    }
    if(!this.sameTarget(p.observation())) {
      return "target_changed";
    }
    if(BridgeState.now() - p.deadline() >= 0) {
      return "engine_busy";
    }
    final String observedClip = p.observation().clip();
    if(!observedClip.isEmpty() && (model.keyframes_90 == null || !observedClip.equals(BattleAnimationCorrection.fingerprint(model.keyframes_90)))) {
      return BridgeProtocol.ERR_CLIP;
    }
    return "";
  }

  private void install(final Pending p) {
    this.replay.setOverlay(p == null ? null : p.correction());
    this.overlay = p;
    this.matched = false;
    this.appliedFrames = 0;
  }

  synchronized void noteDraw(final BridgeState.BattleInstance draw) {
    if(this.lastDraw == null) {
      this.firstDrawSerial = draw.drawSerial();
    }
    this.lastDraw = draw;
    this.drawBattle = GameControl.observedBattle();
  }

  /** After the skin pass of this draw: answers a pending pose capture from the pose just rendered (production stages and, when matched, the preview included). */
  public void afterApply() {
    final Capture capture = this.captureRequest.getAndSet(null);
    if(capture == null) {
      return;
    }
    final CompletableFuture<JsonObject> f = capture.result();
    try {
      final BridgeState.BattleInstance d = this.lastDraw;
      final Observation requested = capture.observation();
      if(!this.sameTarget(requested) || !requested.clip().isEmpty() && (d == null || !requested.clip().equals(d.clipFingerprint()))) {
        throw new IllegalStateException("the capture target or animation changed before its next draw");
      }
      final JsonObject o = new JsonObject();
      o.addProperty("instance_id", this.instanceId);
      o.addProperty("character", this.label.toLowerCase());
      o.addProperty("char_id", this.charId);
      o.addProperty("rig_version", this.rigVersion);
      o.addProperty("source_sha256", this.sourceSha);
      o.addProperty("native_model_sha256", this.nativeModelSha);
      o.addProperty("native_model_fingerprint", this.nativeFingerprint);
      o.addProperty("kind", this.matched ? "preview_corrected" : "production_only");
      o.addProperty("preview_revision", this.matched ? this.overlay.revision() : 0);
      o.addProperty("production_corrections", this.replay.count());
      if(d != null) {
        final JsonObject clip = new JsonObject();
        clip.addProperty("fingerprint", d.clipFingerprint());
        clip.addProperty("key_count", d.keyCount());
        clip.addProperty("total_frames", d.totalFrames());
        o.add("clip", clip);
        final JsonObject t = new JsonObject();
        t.addProperty("key_pos", d.keyPos());
        t.addProperty("counter", d.counter());
        t.addProperty("sub_frame", d.subFrame());
        t.addProperty("frames_per_key", d.perKey());
        t.addProperty("draw_serial", d.drawSerial());
        o.add("timing", t);
        o.addProperty("engine_anim_index", d.engineAnimIndex());
      }
      o.add("pose", this.poser.get());
      o.add("weapon", BridgeProtocol.missing(BridgeProtocol.UNSUPPORTED, "the weapon transform is not part of a live capture in this version (body joints and root only)"));
      f.complete(o);
    } catch(final RuntimeException e) {
      f.completeExceptionally(e);
    }
  }
}
