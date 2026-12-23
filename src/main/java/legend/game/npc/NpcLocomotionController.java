package legend.game.npc;

import org.joml.Vector3f;
import org.joml.Vector3fc;

import static legend.game.npc.NpcClipClassifier.ClipClass;
import static legend.game.npc.NpcLocomotionPack.ClipId;

/** Per-actor visual gait, measured in 30 Hz field ticks and driven by observed root displacement. */
public final class NpcLocomotionController {
  public enum Gait { IDLE, TURN_LEFT, TURN_RIGHT, LOCOMOTE }

  public record Calibration(float legLength, float walkStrideWorld, float runStrideWorld, float actorHeight) {
    public Calibration {
      if(!positive(legLength) || !positive(walkStrideWorld) || !positive(runStrideWorld) || !positive(actorHeight)) {
        throw new IllegalArgumentException("Invalid NPC locomotion calibration");
      }
    }

    private static boolean positive(final float value) { return Float.isFinite(value) && value > 0; }
  }

  public record Pose(Gait gait, float runWeight, double phase) {
    public ClipId dominantClip() {
      return switch(this.gait) {
        case IDLE -> ClipId.IDLE;
        case TURN_LEFT -> ClipId.TURN_LEFT;
        case TURN_RIGHT -> ClipId.TURN_RIGHT;
        case LOCOMOTE -> this.runWeight >= .5f ? ClipId.RUN : ClipId.WALK;
      };
    }
  }

  public record Output(Pose pose, Pose from, float gaitWeight, float alpha, boolean leftPlanted, boolean rightPlanted) { }

  private final NpcLocomotionPack pack;
  private final Calibration calibration;
  private final Vector3f previous = new Vector3f();
  private boolean observed;
  private float previousYaw;
  private double velocity, omega, phase;
  private Gait gait = Gait.IDLE;
  private float runWeight;
  private Pose from = new Pose(Gait.IDLE, 0, 0);
  private float gaitTicks = 5, alphaTicks;
  private Output output = new Output(this.from, this.from, 1, 0, true, true);

  public NpcLocomotionController(final NpcLocomotionPack pack, final Calibration calibration) {
    this.pack = java.util.Objects.requireNonNull(pack);
    this.calibration = java.util.Objects.requireNonNull(calibration);
  }

  public void reset() {
    this.observed = false;
    this.phase = 0;
    this.stop();
    this.alphaTicks = 0;
    this.updateOutput();
  }

  public Output step(final ClipClass clipClass, final Vector3fc root, final float yaw, final float forwardX,
                     final float forwardZ, final float dt, final boolean frozen, final boolean upright) {
    return this.step(clipClass, root, yaw, forwardX, forwardZ, dt, frozen, upright, 0);
  }

  /** The native cycle length is in 30 Hz ticks. Zero keeps distance-only playback. */
  public Output step(final ClipClass clipClass, final Vector3fc root, final float yaw, final float forwardX,
                     final float forwardZ, final float dt, final boolean frozen, final boolean upright, final int cycleTicks) {
    if(!root.isFinite() || !Float.isFinite(yaw) || !Float.isFinite(dt)
      || Math.abs(Math.hypot(forwardX, forwardZ) - 1) > .001 || !Float.isFinite(forwardX) || !Float.isFinite(forwardZ)) {
      throw new IllegalArgumentException("Invalid NPC root motion");
    }
    final boolean first = !this.observed;
    final double dx = (double)root.x() - this.previous.x, dy = Math.abs((double)root.y() - this.previous.y);
    final double dz = (double)root.z() - this.previous.z, distance = Math.hypot(dx, dz);
    final double dYaw = Math.IEEEremainder((double)yaw - this.previousYaw, Math.TAU);
    this.previous.set(root);
    this.previousYaw = yaw;
    this.observed = true;

    if(!upright) {
      this.stop();
      this.alphaTicks = 0;
      return this.updateOutput();
    }
    final boolean eligible = clipClass == ClipClass.STAND_IDLE || clipClass == ClipClass.LOCOMOTION_CYCLE;
    if(first) {
      this.stop();
      this.alphaTicks = eligible ? 6 : 0;
      return this.updateOutput();
    }
    if(frozen || dt <= 0) return this.output;

    this.alphaTicks = eligible ? Math.min(6, this.alphaTicks + dt) : Math.max(0, this.alphaTicks - dt);
    if(distance > .60 * this.calibration.actorHeight || dy > .35 * this.calibration.actorHeight) {
      this.stop();
      return this.updateOutput();
    }
    if(!eligible) {
      this.velocity = this.omega = 0;
      return this.updateOutput();
    }

    final boolean vertical = dy > .15 * this.calibration.actorHeight && dy / Math.max(distance, 1e-4) > .65;
    final double v = vertical ? 0 : distance / dt;
    final double w = vertical ? 0 : dYaw / dt;
    final double response = -Math.expm1(-dt / 1.5);
    this.velocity += response * (v - this.velocity);
    this.omega += response * (w - this.omega);
    final double leg = this.calibration.legLength;
    final boolean moving = this.gait == Gait.LOCOMOTE ? Math.max(this.velocity, v) >= .003 * leg : this.velocity >= .005 * leg;
    final boolean turning = this.gait == Gait.TURN_LEFT || this.gait == Gait.TURN_RIGHT;
    final Gait next = vertical ? Gait.IDLE : moving ? Gait.LOCOMOTE
      : Math.abs(this.omega) >= (turning ? .015 : .025) ? (this.omega > 0 ? Gait.TURN_LEFT : Gait.TURN_RIGHT) : Gait.IDLE;
    if(next != this.gait) {
      this.from = this.pose();
      this.gait = next;
      this.gaitTicks = 0;
    }
    // Short legs increase cadence even at a walk. Use the larger body segment for
    // gait selection only. Foot phase still follows the rig's measured strides.
    final double gaitScale = Math.max(leg, this.calibration.actorHeight - leg);
    this.runWeight = next == Gait.LOCOMOTE ? smooth((float)((this.velocity / gaitScale - .075) / .04)) : 0;
    this.gaitTicks = Math.min(5, this.gaitTicks + dt);
    if(!vertical) {
      switch(next) {
        case LOCOMOTE -> {
          final double stride = this.calibration.walkStrideWorld * (1.0 - this.runWeight) + this.calibration.runStrideWorld * (double)this.runWeight;
          final double travel = (dx * forwardX + dz * forwardZ) / stride;
          double advance = travel;
          if(clipClass == ClipClass.LOCOMOTION_CYCLE && cycleTicks > 0) {
            // A small rig may need to slide to keep up with scripted travel. Limit fast
            // walks only, fading out for adult proportions and as the pose becomes a run.
            final float shortLegs = smooth((.42f - this.calibration.legLength / this.calibration.actorHeight) / .02f);
            final float walk = 1 - smooth((this.runWeight - .25f) / .25f);
            final double limit = dt / Math.clamp(cycleTicks, 15.0, 20.0);
            advance += shortLegs * walk * (Math.clamp(travel, -limit, limit) - travel);
          }
          this.phase += advance;
        }
        case TURN_LEFT, TURN_RIGHT -> this.phase += Math.abs(dYaw) / this.pack.clipInfo(this.pose().dominantClip()).turnCycleRad();
        case IDLE -> this.phase += dt / 120.0;
      }
      this.phase -= Math.floor(this.phase);
    }
    return this.updateOutput();
  }

  private Pose pose() { return new Pose(this.gait, this.runWeight, this.phase); }

  private void stop() {
    this.velocity = this.omega = 0;
    this.gait = Gait.IDLE;
    this.runWeight = 0;
    this.from = this.pose();
    this.gaitTicks = 5;
  }

  private Output updateOutput() {
    final Pose pose = this.pose();
    final var info = this.pack.clipInfo(pose.dominantClip());
    final float phi = (float)this.phase;
    this.output = new Output(pose, this.from, smooth(this.gaitTicks / 5), smooth(this.alphaTicks / 6),
      this.gait == Gait.IDLE || info.leftPlantWindows().stream().anyMatch(window -> window.contains(phi)),
      this.gait == Gait.IDLE || info.rightPlantWindows().stream().anyMatch(window -> window.contains(phi)));
    return this.output;
  }

  private static float smooth(final float value) {
    final float t = Math.clamp(value, 0, 1);
    return t * t * (3 - 2 * t);
  }
}
