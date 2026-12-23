package legend.game.submap;

import legend.game.npc.NpcLocomotionController;
import legend.game.npc.NpcLocomotionPack;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.util.Arrays;

import static legend.game.npc.NpcLocomotionPack.ClipId.*;
import static legend.game.posestudio.StudioCharacterMapper.*;

/** Per-bind canonical pose and stride calibration. Does not change native actor transforms. */
final class NpcLocomotionRig {
  private static final String[] OPTIONAL = {"Spine", "Spine2", "LeftToeBase", "RightToeBase"};
  private final NpcFieldBinding binding;
  private final NpcFieldBinding.ActorBind actor;
  private final NpcLocomotionPack pack;
  private final int[] order;
  private final String[] required, optional;
  private final Quaternionf[] globals;
  private final Matrix3f[] maps, preAlign;
  private final Vector3f hips = new Vector3f(), nativeForward = new Vector3f();
  private final Quaternionf local = new Quaternionf(), other = new Quaternionf();
  private final Samples to = new Samples(), from = new Samples();
  final NpcLocomotionController.Calibration calibration;
  final float legLength;
  private final float runBaseOffsetY;

  NpcLocomotionRig(final NpcFieldBinding binding, final NpcFieldBinding.ActorBind actor,
                   final NpcLocomotionPack pack) throws IOException {
    this.binding = binding;
    this.actor = actor;
    this.pack = pack;
    if(binding.leftSoleVertices.length == 0 || binding.rightSoleVertices.length == 0) {
      throw new IOException("NPC locomotion requires weighted soles on both feet");
    }
    final var rest = binding.mapping.restPose;
    final Matrix3f restInverse = NpcFieldBinding.axes(vector(rest.lateral), vector(rest.up)).transpose();
    actor.nativeBody().getColumn(2, this.nativeForward);
    final var align = new Matrix3f[ROLES.length];
    Arrays.fill(align, new Matrix3f());
    for(final int[] chain : new int[][]{{LEFT_ARM, LEFT_FOREARM, LEFT_HAND}, {RIGHT_ARM, RIGHT_FOREARM, RIGHT_HAND},
      {LEFT_UPLEG, LEFT_LEG, LEFT_FOOT}, {RIGHT_UPLEG, RIGHT_LEG, RIGHT_FOOT}}) {
      for(int i = 0; i < 2; i++) {
        final var direction = restInverse.transform(binding.anchor(chain[i + 1]).sub(binding.anchor(chain[i])));
        if(!direction.isFinite() || direction.lengthSquared() <= 1e-12f) throw new IOException("Degenerate NPC canonical limb");
        align[chain[i]] = new Matrix3f().rotation(new Quaternionf().rotationTo(direction, new Vector3f(0, -1, 0)));
      }
      if(chain[2] == LEFT_HAND || chain[2] == RIGHT_HAND) align[chain[2]] = align[chain[1]];
    }
    final int count = actor.skin().joints();
    this.order = actor.skin().jointOrder();
    this.required = new String[count];
    this.optional = new String[count];
    this.globals = new Quaternionf[count];
    this.maps = new Matrix3f[count];
    this.preAlign = new Matrix3f[count];
    for(int j = 0; j < count; j++) {
      final int role = binding.mapping.role[j];
      if(binding.mapping.anchors[role] == j) this.required[j] = ROLES[role];
      for(final String name : OPTIONAL) if(name.equalsIgnoreCase(binding.mapping.normalized[j])) this.optional[j] = name;
      this.globals[j] = new Quaternionf();
      this.maps[j] = new Matrix3f();
      this.preAlign[j] = new Matrix3f(align[role]).mul(restInverse);
    }
    this.legLength = actor.skin().scale() * .5f * (this.chainLength(LEFT_UPLEG, LEFT_LEG, LEFT_FOOT)
      + this.chainLength(RIGHT_UPLEG, RIGHT_LEG, RIGHT_FOOT));
    final var run = pack.clipInfo(RUN);
    this.runBaseOffsetY = actor.floor() - .5f * (
      this.takeoffSoleY(run.leftPlantWindows().getFirst(), binding.leftSoleVertices)
        + this.takeoffSoleY(run.rightPlantWindows().getFirst(), binding.rightSoleVertices));
    if(!Float.isFinite(this.runBaseOffsetY)) throw new IOException("Invalid NPC run takeoff height");
    this.calibration = new NpcLocomotionController.Calibration(this.legLength, this.stride(WALK), this.stride(RUN), actor.height());
  }

  private static Vector3f vector(final double[] v) {
    return new Vector3f((float)v[0], (float)v[1], (float)v[2]);
  }

  private float chainLength(final int top, final int knee, final int foot) {
    return this.binding.anchor(top).distance(this.binding.anchor(knee)) + this.binding.anchor(knee).distance(this.binding.anchor(foot));
  }

  /** Actor-root world transform times the calibrated canonical forward, not the native +Z column. */
  Vector3f forward(final Matrix3f root, final Vector3f dest) {
    root.transform(this.nativeForward, dest);
    final float length = (float)Math.hypot(dest.x, dest.z);
    if(!(length > 1e-6f) || !Float.isFinite(length)) return dest.zero();
    return dest.set(dest.x / length, 0, dest.z / length);
  }

  FieldPartyRigSkin.NpcPose pose(final NpcLocomotionController.Output output) {
    this.to.set(output.pose(), this.pack);
    final float weight = output.gaitWeight();
    if(weight < 1) this.from.set(output.from(), this.pack);
    this.compose(weight, this.runBaseOffsetY);
    return new FieldPartyRigSkin.NpcPose(this.maps, this.hips, output.alpha(), this.actor.floor(),
      output.leftPlanted() ? this.binding.leftSoleVertices : null, output.rightPlanted() ? this.binding.rightSoleVertices : null);
  }

  private void compose(final float weight, final float runOffset) {
    for(final int j : this.order) {
      final int parent = this.actor.skin().parentOf(j);
      final Quaternionf pose = this.globals[j];
      if(parent < 0) pose.identity();
      else pose.set(this.globals[parent]);
      if(this.required[j] != null) pose.mul(this.local(this.required[j], weight));
      if(this.optional[j] != null) pose.mul(this.local(this.optional[j], weight));
      this.maps[j].set(this.actor.nativeBody()).rotate(pose.normalize()).mul(this.preAlign[j]);
    }
    final float bob = weight == 1 ? this.to.bob() : mix(this.from.bob(), this.to.bob(), weight);
    final float run = weight == 1 ? this.to.runWeight : mix(this.from.runWeight, this.to.runWeight, weight);
    this.hips.set(this.actor.hips().x, this.actor.target().y - bob * this.legLength + runOffset * run, this.actor.hips().z);
  }

  private Quaternionf local(final String role, final float weight) {
    this.to.rotation(role, this.local);
    if(weight < 1) this.from.rotation(role, this.other).slerp(this.local, weight, this.local).normalize();
    return this.local;
  }

  private float stride(final NpcLocomotionPack.ClipId clip) throws IOException {
    final var info = this.pack.clipInfo(clip);
    final float expected = info.normalizedStride() * this.legLength;
    final float stride = (this.sweep(clip, info.leftPlantWindows().getFirst(), this.binding.leftSoleVertices)
      + this.sweep(clip, info.rightPlantWindows().getFirst(), this.binding.rightSoleVertices)) * .5f;
    if(!Float.isFinite(expected) || !Float.isFinite(stride) || stride <= 0 || stride < .5f * expected || stride > 1.5f * expected) {
      throw new IOException("NPC locomotion sole sweep out of range for " + clip + ": " + stride + " (expected " + expected + ')');
    }
    return stride;
  }

  private float sweep(final NpcLocomotionPack.ClipId clip, final NpcLocomotionPack.PlantWindow window, final int[] patch) {
    final float start = window.startPhi();
    final float end = window.endPhi() + (window.endPhi() < start ? 1 : 0);
    return (this.centroid(clip, patch, start) - this.centroid(clip, patch, end)) / (end - start);
  }

  private float centroid(final NpcLocomotionPack.ClipId clip, final int[] patch, final float phase) {
    this.to.set(clip, phase, this.pack);
    this.compose(1, 0);
    return this.actor.skin().soleCentroid(this.maps, patch, this.hips).dot(this.nativeForward);
  }

  private float takeoffSoleY(final NpcLocomotionPack.PlantWindow window, final int[] patch) {
    this.to.set(RUN, window.endPhi(), this.pack);
    this.compose(1, 0);
    return this.actor.skin().soleMaxY(this.maps, patch, this.hips);
  }

  private static float mix(final float from, final float to, final float weight) { return from + (to - from) * weight; }

  private static final class Samples {
    private final NpcLocomotionPack.PoseOut first = new NpcLocomotionPack.PoseOut(), second = new NpcLocomotionPack.PoseOut();
    private final Quaternionf scratch = new Quaternionf();
    private float weight, runWeight;

    void set(final NpcLocomotionController.Pose pose, final NpcLocomotionPack pack) {
      if(pose.gait() != NpcLocomotionController.Gait.LOCOMOTE || pose.runWeight() >= 1) {
        this.set(pose.dominantClip(), (float)pose.phase(), pack);
      } else {
        this.set(WALK, (float)pose.phase(), pack);
        this.runWeight = this.weight = pose.runWeight();
        if(this.weight > 0) pack.sample(RUN, (float)pose.phase(), this.second);
      }
    }

    void set(final NpcLocomotionPack.ClipId clip, final float phase, final NpcLocomotionPack pack) {
      this.weight = 0;
      this.runWeight = clip == RUN ? 1 : 0;
      pack.sample(clip, phase, this.first);
    }

    Quaternionf rotation(final String role, final Quaternionf dest) {
      if(!this.first.rotation(role, dest)) dest.identity();
      if(this.weight > 0) {
        if(!this.second.rotation(role, this.scratch)) this.scratch.identity();
        dest.slerp(this.scratch, this.weight).normalize();
      }
      return dest;
    }

    float bob() {
      return this.weight == 0 ? this.first.hipBobOverLeg() : mix(this.first.hipBobOverLeg(), this.second.hipBobOverLeg(), this.weight);
    }
  }
}
