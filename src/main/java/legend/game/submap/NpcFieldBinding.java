package legend.game.submap;

import legend.game.combat.hd.HdBattleFiles;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.npc.NpcRegistry;
import legend.game.posestudio.StudioCharacterGlb;
import legend.game.posestudio.StudioCharacterMapper;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import legend.game.types.TmdAnimationFile;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

import static legend.game.posestudio.StudioCharacterMapper.*;

/** Decoded source geometry is shared within one scene. Each actor gets its own calibrated palette. */
final class NpcFieldBinding {
  final NpcAnalysisProfile profile;
  final StudioCharacterGlb.Model mesh;
  final StudioCharacterMapper.Mapping mapping;
  final float[] vertices;
  final int[] adjacency;
  final int[] leftSoleVertices, rightSoleVertices;

  NpcFieldBinding(final NpcRegistry.RenderPayload payload) throws IOException {
    this(payload.profile(), decode(payload));
  }

  private static StudioCharacterGlb.Model decode(final NpcRegistry.RenderPayload payload) throws IOException {
    final var result = StudioCharacterGlb.read(payload.sourceGlb(), "source.glb");
    if(!result.ok()) throw new IOException("Invalid NPC GLB: " + result.errors());
    return result.model;
  }

  NpcFieldBinding(final NpcAnalysisProfile profile, final StudioCharacterGlb.Model mesh) throws IOException {
    this.profile = profile;
    this.mesh = mesh;
    this.mesh.sourceBytes = null;
    this.mapping = StudioCharacterMapper.map(this.mesh);
    if(!this.mapping.accepted() || this.mesh.jointCount != this.profile.jointDrivers().size()
      || this.mapping.restPose.up[1] < 0.985) throw new IOException("Unsupported NPC skeleton");
    for(int j = 0; j < this.mesh.jointCount; j++) {
      final String role = ROLES[this.mapping.role[j]];
      if(!this.profile.drivers().get(role).equals(this.profile.jointDrivers().get(j))) {
        throw new IOException("Wrong NPC driver for " + role);
      }
    }
    this.vertices = new float[this.mesh.vertexCount * 16];
    for(int i = 0; i < this.mesh.vertexCount; i++) {
      final int offset = i * 16;
      System.arraycopy(this.mesh.positions, i * 3, this.vertices, offset, 3);
      System.arraycopy(this.mesh.normals, i * 3, this.vertices, offset + 4, 3);
      System.arraycopy(this.mesh.uvs, i * 2, this.vertices, offset + 7, 2);
      this.vertices[offset + 9] = 3 << 7;
      Arrays.fill(this.vertices, offset + 11, offset + 15, 1);
      this.vertices[offset + 15] = 2;
      float sum = 0;
      for(int k = 0; k < 4; k++) sum += this.mesh.weights[i * 4 + k];
      if(!Float.isFinite(sum) || Math.abs(sum - 1) > StudioCharacterGlb.WEIGHT_SUM_ERROR) throw new IOException("Invalid NPC weights");
      for(int k = 0; k < 4; k++) this.mesh.weights[i * 4 + k] /= sum;
    }
    this.adjacency = new int[this.mesh.indices.length * 2];
    for(int i = 0; i < this.mesh.indices.length; i++) {
      this.adjacency[2 * i] = this.adjacency[2 * i + 1] = this.mesh.indices[i];
    }
    this.leftSoleVertices = this.soleVertices(LEFT_FOOT);
    this.rightSoleVertices = this.soleVertices(RIGHT_FOOT);
  }

  private int[] soleVertices(final int foot) {
    final var patch = new ArrayList<Integer>();
    final int[] lowest = {-1, -1, -1};
    final float limit = this.mesh.boundsMin[1] + .02f * (this.mesh.boundsMax[1] - this.mesh.boundsMin[1]);
    for(int i = 0; i < this.mesh.vertexCount; i++) {
      float weight = 0;
      for(int k = i * 4; k < i * 4 + 4; k++) {
        if(this.mapping.role[this.mesh.joints[k]] == foot) weight += this.mesh.weights[k];
      }
      if(weight < .5f) continue;
      final float y = this.mesh.positions[i * 3 + 1];
      if(weight >= .8f && y <= limit) patch.add(i);
      for(int k = 0; k < lowest.length; k++) {
        if(lowest[k] < 0 || y < this.mesh.positions[lowest[k] * 3 + 1]) {
          System.arraycopy(lowest, k, lowest, k + 1, lowest.length - k - 1);
          lowest[k] = i;
          break;
        }
      }
    }
    return patch.size() >= 3 ? patch.stream().mapToInt(Integer::intValue).toArray()
      : Arrays.stream(lowest).filter(i -> i >= 0).toArray();
  }

  private int part(final int role) { return this.profile.drivers().get(ROLES[role]); }

  /** Restrict the standing adapter to vertical torsos with at least one extended support leg. */
  boolean upright(final Model124 model) {
    final var parts = model.modelParts_00;
    final var hips = parts[this.part(HIPS)].coord2_04.coord.transfer;
    final var neck = parts[this.part(NECK)].coord2_04.coord.transfer;
    final float torso = hips.distance(neck);
    if(!(torso > 0 && hips.y - neck.y > 0.7f * torso)) return false;
    return this.supports(model, LEFT_UPLEG, LEFT_LEG, LEFT_FOOT)
      || this.supports(model, RIGHT_UPLEG, RIGHT_LEG, RIGHT_FOOT);
  }

  private boolean supports(final Model124 model, final int thigh, final int shin, final int foot) {
    final var parts = model.modelParts_00;
    final var hip = parts[this.part(thigh)].coord2_04.coord.transfer;
    final var knee = parts[this.part(shin)].coord2_04.coord.transfer;
    final var ankle = parts[this.part(foot)].coord2_04.coord.transfer;
    return ankle.y - hip.y > 0.8f * (hip.distance(knee) + knee.distance(ankle));
  }

  private static Vector3f vector(final double[] point) {
    return new Vector3f((float)point[0], (float)point[1], (float)point[2]);
  }

  Vector3f anchor(final int role) {
    return vector(this.mesh.pivots[this.mapping.anchors[role]]);
  }

  static Matrix3f axes(final Vector3f left, final Vector3f up) throws IOException {
    final var forward = new Vector3f(left).cross(up).normalize();
    up.normalize();
    final var basis = new Matrix3f(up.cross(forward, new Vector3f()), up, forward);
    if(!basis.isFinite()) throw new IOException("Degenerate NPC body axes");
    return basis;
  }

  private Matrix3f align(final Matrix3f body, final Keyframe0c[] pose, final int role, final int end) {
    final var source = body.transform(this.anchor(end).sub(this.anchor(role)));
    final var target = new Vector3f(pose[this.part(end)].translate_06).sub(pose[this.part(role)].translate_06);
    return new Matrix3f().rotation(new Quaternionf().rotationTo(source, target)).mul(body);
  }

  record ActorBind(FieldPartyRigSkin skin, float floor, float height, Vector3f hips, Vector3f target, Matrix3f nativeBody) { }

  ActorBind bindActor(final Model124 model, final TmdAnimationFile clip) throws Exception {
    if(!this.profile.modelSha().equals(model.nativeModelSha256) || model.modelParts_00.length != this.profile.partCount()
      || !this.profile.layoutSha().equals(HdBattleFiles.fingerprint(model))
      || !this.profile.referenceClipSha().equals(clip.sourceHash()) || clip.modelPartCount_0c != this.profile.partCount()
      || this.profile.referenceKey() >= clip.partTransforms_10.length) throw new IOException("NPC reference mismatch");
    return this.bindReference(model, clip.partTransforms_10[this.profile.referenceKey()]);
  }

  ActorBind bindReference(final Model124 model, final Keyframe0c[] pose) throws IOException {
    final var hips = pose[this.part(HIPS)].translate_06;
    final var up = new Vector3f(pose[this.part(NECK)].translate_06).sub(hips);
    final var left = new Vector3f(pose[this.part(LEFT_ARM)].translate_06).sub(pose[this.part(RIGHT_ARM)].translate_06);
    if(up.y >= 0 || pose[this.part(LEFT_FOOT)].translate_06.y <= hips.y
      || pose[this.part(RIGHT_FOOT)].translate_06.y <= hips.y) throw new IOException("NPC needs an upright reference");
    final var rest = this.mapping.restPose;
    final var nativeBody = axes(left, up);
    final var body = new Matrix3f(nativeBody).mul(axes(vector(rest.lateral), vector(rest.up)).transpose());
    final var alignment = new Matrix3f[ROLES.length];
    Arrays.fill(alignment, body);
    for(final int[] chain : new int[][]{{LEFT_ARM, LEFT_FOREARM, LEFT_HAND}, {RIGHT_ARM, RIGHT_FOREARM, RIGHT_HAND},
      {LEFT_UPLEG, LEFT_LEG, LEFT_FOOT}, {RIGHT_UPLEG, RIGHT_LEG, RIGHT_FOOT}}) {
      alignment[chain[0]] = this.align(body, pose, chain[0], chain[1]);
      alignment[chain[1]] = this.align(body, pose, chain[1], chain[2]);
      if(chain[2] == LEFT_HAND || chain[2] == RIGHT_HAND) alignment[chain[2]] = alignment[chain[1]];
    }
    final var bases = new Matrix3f[this.mesh.jointCount];
    for(int j = 0; j < bases.length; j++) {
      final int part = this.profile.jointDrivers().get(j);
      bases[j] = new Matrix3f().rotation(pose[part].quat).transpose().mul(alignment[this.mapping.role[j]]);
    }
    float top = Float.POSITIVE_INFINITY;
    float floor = Float.NEGATIVE_INFINITY;
    final var point = new Vector3f();
    for(final int part : this.profile.drivers().values()) {
      for(final var vertex : model.modelParts_00[part].tmd_08.vert_top_00) {
        pose[part].quat.transform(vertex, point).add(pose[part].translate_06);
        top = Math.min(top, point.y);
        if(part == this.part(LEFT_FOOT) || part == this.part(RIGHT_FOOT)) floor = Math.max(floor, point.y);
      }
    }
    final float scale = (floor - top) / (this.mesh.boundsMax[1] - this.mesh.boundsMin[1]);
    final var target = new Vector3f(hips);
    target.y = floor - scale * (this.anchor(HIPS).y - this.mesh.boundsMin[1]);
    return new ActorBind(new FieldPartyRigSkin(this.vertices, this.mesh, this.mapping, this.profile, bases, scale, hips, target),
      floor, floor - top, hips, target, nativeBody);
  }
}
