package legend.game.submap;

import legend.core.gte.GsCOORDINATE2;
import legend.core.gte.ModelPart10;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.npc.NpcLocomotionController;
import legend.game.npc.NpcLocomotionPack;
import legend.game.posestudio.StudioCharacterGlb;
import legend.game.posestudio.StudioCharacterMapper;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static legend.game.npc.NpcClipClassifier.ClipClass.*;
import static legend.game.npc.NpcLocomotionController.Gait.LOCOMOTE;
import static legend.game.npc.NpcLocomotionPack.ClipId.*;
import static legend.game.posestudio.StudioCharacterMapper.*;
import static org.junit.jupiter.api.Assertions.*;

class NpcLocomotionRigTest {
  @Test void nativePassThroughIsExactAndStandingPoseAlignsArmsAndGroundsTheBoots() throws IOException {
    final var f = fixture();
    final var skin = f.bind.skin();
    final var baseline = f.binding.vertices.clone();
    final var output = baseline.clone();
    skin.apply(f.model, baseline);
    final var nativePose = f.controller.step(GESTURE_OR_STORY, new Vector3f(), 0, 0, -1, 1, false, true);
    skin.applyNpc(f.model, output, f.rig.pose(nativePose));
    assertArrayEquals(baseline, output);

    final var idle = f.controller.step(STAND_IDLE, new Vector3f(), 0, 0, -1, 6, false, true);
    assertEquals(1, idle.alpha());
    skin.applyNpc(f.model, output, f.rig.pose(idle));
    for(final int arm : new int[]{LEFT_ARM, RIGHT_ARM}) {
      final int upper = f.binding.mapping.anchors[arm];
      final int elbow = f.binding.mapping.anchors[arm == LEFT_ARM ? LEFT_FOREARM : RIGHT_FOREARM];
      assertTrue(skin.jointPosition(elbow).sub(skin.jointPosition(upper)).normalize().y > .98f);
      assertEquals(1, skin.jointMapping(upper).determinant(), 1e-5);
    }
    assertTrue(skin.maxBoneLengthError < 1e-4);
    assertEquals(f.bind.floor(), lowest(f.binding.leftSoleVertices, output), 1e-4 * f.bind.height());
    assertEquals(f.bind.floor(), lowest(f.binding.rightSoleVertices, output), 1e-4 * f.bind.height());
    final var forward = f.rig.forward(new Matrix3f().rotateY((float)(Math.PI / 2)), new Vector3f());
    assertEquals(-1, forward.x, 1e-6);
    assertEquals(0, forward.z, 1e-6);
  }

  @Test void plantedMeshSolesStayWithinContactBoundsAtWalkAndRun() throws IOException {
    for(final var clip : List.of(WALK, RUN)) {
      for(final int step : new int[]{1, 4}) {
        final var f = fixture();
        final var skin = f.bind.skin();
        final float stride = clip == WALK ? f.rig.calibration.walkStrideWorld() : f.rig.calibration.runStrideWorld();
        final float distance = f.rig.legLength * (clip == WALK ? .053f : .125f) * step;
        final var root = new Vector3f();
        final var output = f.binding.vertices.clone();
        var state = f.controller.step(STAND_IDLE, root, 0, 0, -1, 6, false, true);
        for(int i = 0; i < 12; i++) {
          root.z -= distance;
          state = f.controller.step(LOCOMOTION_CYCLE, root, 0, 0, -1, step, false, true);
        }
        final double start = state.pose().phase();
        final var info = f.pack.clipInfo(clip);
        int[] contacts = {0, 0};
        final float[] reference = f.binding.vertices.clone();
        float worstPlanar = 0, worstHeight = 0;
        for(int i = 0; i * distance <= 2 * stride + distance; i++) {
          if(i > 0) {
            root.z -= distance;
            state = f.controller.step(LOCOMOTION_CYCLE, root, 0, 0, -1, step, false, true);
          }
          assertEquals(clip, state.pose().dominantClip());
          final double absolute = start + i * (double)distance / stride;
          assertEquals(0, Math.IEEEremainder(state.pose().phase() - absolute, 1), 1e-5);
          skin.applyNpc(f.model, output, f.rig.pose(state));
          assertTrue(skin.maxBoneLengthError < 1e-4);
          for(int side = 0; side < 2; side++) {
            if(!(side == 0 ? state.leftPlanted() : state.rightPlanted())) continue;
            final int[] patch = side == 0 ? f.binding.leftSoleVertices : f.binding.rightSoleVertices;
            final float onset = (side == 0 ? info.leftPlantWindows() : info.rightPlantWindows()).getFirst().startPhi();
            // Anchor at the true onset, including when a four-tick update skips across it.
            final double travel = (absolute - onset - Math.floor(absolute - onset + 1e-6)) * stride;
            final var pose = new NpcLocomotionController.Pose(LOCOMOTE, clip == RUN ? 1 : 0, onset);
            skin.applyNpc(f.model, reference, f.rig.pose(new NpcLocomotionController.Output(pose, pose, 1, 1, side == 0, side == 1)));
            contacts[side]++;
            for(final int v : patch) {
              final int p = v * 16;
              worstPlanar = Math.max(worstPlanar, (float)Math.hypot(output[p] - reference[p], output[p + 2] - travel - reference[p + 2]));
              worstHeight = Math.max(worstHeight, Math.abs(output[p + 1] - f.bind.floor()));
            }
          }
        }
        final String label = clip + " / " + step + " ticks";
        assertTrue(contacts[0] > 0 && contacts[1] > 0, label + " must measure displacement on both feet");
        assertTrue(worstPlanar <= .01 * f.bind.height(), label + " XZ: " + worstPlanar / f.bind.height() + "H");
        assertTrue(worstHeight <= .005 * f.bind.height(), label + " Y: " + worstHeight / f.bind.height() + "H");
      }
    }
  }

  @Test void runFlightDoesNotSnapToTheReferenceFloor() throws IOException {
    final var f = fixture();
    final var output = f.binding.vertices.clone();
    final var root = new Vector3f();
    f.controller.step(STAND_IDLE, root, 0, 0, -1, 6, false, true);
    int flights = 0;
    for(int i = 0; i < 160; i++) {
      root.z -= .125f * f.rig.legLength;
      final var state = f.controller.step(LOCOMOTION_CYCLE, root, 0, 0, -1, 1, false, true);
      if(i < 12 || state.leftPlanted() || state.rightPlanted()) continue;
      final var pose = f.rig.pose(state);
      assertNull(pose.leftPlant());
      assertNull(pose.rightPlant());
      f.bind.skin().applyNpc(f.model, output, pose);
      assertEquals(pose.hips().y(), f.bind.skin().jointPosition(f.binding.mapping.anchors[HIPS]).y);
      flights++;
    }
    assertTrue(flights > 0);

    // Straddle each seam by one authored tick, independently of the live stride rate.
    final var run = f.pack.clipInfo(RUN);
    final double halfTick = .5 / run.sampleCount();
    for(final var window : List.of(run.leftPlantWindows().getFirst(), run.rightPlantWindows().getFirst())) {
      for(final float seam : new float[]{window.startPhi(), window.endPhi()}) {
        final float before = runHipY(f, output, seam - halfTick);
        final float after = runHipY(f, output, seam + halfTick);
        final float delta = Math.abs(after - before);
        assertTrue(delta <= .03f * f.rig.legLength, "RUN seam " + seam + " hip delta: " + delta / f.rig.legLength + "L");
      }
    }
  }

  private static float runHipY(final Fixture f, final float[] output, final double phase) {
    final float phi = (float)(phase - Math.floor(phase));
    final var run = f.pack.clipInfo(RUN);
    final var pose = new NpcLocomotionController.Pose(LOCOMOTE, 1, phi);
    f.bind.skin().applyNpc(f.model, output, f.rig.pose(new NpcLocomotionController.Output(pose, pose, 1, 1,
      run.leftPlantWindows().getFirst().contains(phi), run.rightPlantWindows().getFirst().contains(phi))));
    return f.bind.skin().jointPosition(f.binding.mapping.anchors[HIPS]).y;
  }

  private static float lowest(final int[] patch, final float[] output) {
    float result = Float.NEGATIVE_INFINITY;
    for(final int index : patch) result = Math.max(result, output[index * 16 + 1]);
    return result;
  }

  private record Fixture(NpcFieldBinding binding, NpcFieldBinding.ActorBind bind, NpcLocomotionRig rig,
                         NpcLocomotionController controller, NpcLocomotionPack pack, Model124 model) { }

  private static Fixture fixture() throws IOException {
    final var mesh = new StudioCharacterGlb.Model();
    final double[][] pivots = {{0,1.09,0},{0,1.35,0},{0,1.65,0},{.2,1.55,0},{.45,1.55,0},{.7,1.55,0},
      {-.2,1.55,0},{-.45,1.55,0},{-.7,1.55,0},{.085,1.09,0},{.085,.54,0},{.085,.09,0},
      {-.085,1.09,0},{-.085,.54,0},{-.085,.09,0}};
    final var names = new String[]{"Hips","Spine1","Neck","LeftArm","LeftForeArm","LeftHand",
      "RightArm","RightForeArm","RightHand","LeftUpLeg","LeftLeg","LeftFoot","RightUpLeg","RightLeg","RightFoot"};
    mesh.jointCount = 40;
    mesh.jointNames = Arrays.copyOf(names, mesh.jointCount);
    mesh.pivots = Arrays.copyOf(pivots, mesh.jointCount);
    mesh.parents = Arrays.copyOf(new int[]{-1,0,1,1,3,4,1,6,7,0,9,10,0,12,13}, mesh.jointCount);
    mesh.roots = new int[]{0};
    mesh.weightedVertices = new int[mesh.jointCount];
    for(int i = names.length; i < mesh.jointCount; i++) {
      mesh.jointNames[i] = "HeadDetail" + i;
      mesh.parents[i] = 2;
      mesh.pivots[i] = new double[]{0, 1.65 + (i - names.length + 1) * .001, 0};
    }
    mesh.vertexCount = 7;
    mesh.positions = new float[]{.055f,0,-.04f, .115f,0,-.04f, .085f,0,.14f,
      -.055f,0,-.04f, -.115f,0,-.04f, -.085f,0,.14f, 0,1.75f,0};
    mesh.boundsMin = new float[]{-.115f,0,-.04f};
    mesh.boundsMax = new float[]{.115f,1.75f,.14f};
    mesh.indices = new int[]{0,1,2,3,4,5,0,3,6};
    mesh.normals = new float[mesh.vertexCount * 3];
    mesh.uvs = new float[mesh.vertexCount * 2];
    mesh.joints = new int[mesh.vertexCount * 4];
    mesh.weights = new float[mesh.vertexCount * 4];
    for(int i = 0; i < mesh.vertexCount; i++) {
      mesh.normals[i * 3 + 1] = 1;
      final int joint = i < 3 ? 11 : i < 6 ? 14 : 2;
      mesh.joints[i * 4] = joint;
      mesh.weights[i * 4] = 1;
      mesh.weightedVertices[joint]++;
    }
    final var mapping = StudioCharacterMapper.map(mesh);
    assertTrue(mapping.accepted(), mapping.issues.toString());
    final var drivers = new HashMap<String, Integer>();
    for(int i = 0; i < ROLES.length; i++) drivers.put(ROLES[i], i);
    final var sha = "0".repeat(64);
    final var profile = new NpcAnalysisProfile(NpcAnalysisProfile.VERSION, sha, sha, ROLES.length, sha, sha, 0,
      NpcAnalysisProfile.Disposition.AUTOMATIC, drivers, List.of(), Arrays.stream(mapping.role).boxed().toList());
    final var binding = new NpcFieldBinding(profile, mesh);

    final var model = new Model124("Synthetic native NPC");
    model.modelParts_00 = new ModelPart10[ROLES.length];
    final var reference = new Keyframe0c[ROLES.length];
    for(int role = 0; role < ROLES.length; role++) {
      final var point = binding.anchor(role);
      if(role == LEFT_FOREARM || role == LEFT_HAND || role == RIGHT_FOREARM || role == RIGHT_HAND) {
        point.x = point.x > 0 ? .2f : -.2f;
        point.y = role == LEFT_FOREARM || role == RIGHT_FOREARM ? 1.3f : 1.05f;
      }
      final var key = reference[role] = new Keyframe0c();
      key.translate_06.set(point.x * 100, -point.y * 100, -point.z * 100);
      final var part = model.modelParts_00[role] = new ModelPart10();
      part.coord2_04 = new GsCOORDINATE2();
      part.coord2_04.coord.transfer.set(key.translate_06);
      final var bytes = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
      bytes.putInt(0, 28).putInt(4, 1).putShort(30, (short)(role == NECK ? -10 : role == LEFT_FOOT || role == RIGHT_FOOT ? 9 : 0));
      final var data = new FileData(bytes.array());
      part.tmd_08 = new TmdObjTable1c("Synthetic part", data, data);
    }
    final var bind = binding.bindReference(model, reference);
    final var pack = NpcLocomotionPack.loadBundledDefault();
    final var rig = new NpcLocomotionRig(binding, bind, pack);
    return new Fixture(binding, bind, rig, new NpcLocomotionController(pack, rig.calibration), pack, model);
  }
}
