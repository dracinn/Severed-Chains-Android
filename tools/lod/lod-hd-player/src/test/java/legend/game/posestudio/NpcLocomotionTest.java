package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.npc.NpcClipClassifier;
import legend.game.npc.NpcLocomotionPack;
import legend.game.types.Keyframe0c;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static legend.game.npc.NpcClipClassifier.ClipClass.*;
import static legend.game.npc.NpcLocomotionPack.ClipId.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.abort;

class NpcLocomotionTest {
  private static final String DEFAULT = "/legend/game/npc/locomotion/default-humanoid-v1.json";
  private static final Map<String, Integer> DRIVERS = drivers();
  private static final NpcAnalysisProfile PROFILE = profile();

  @TempDir Path temp;

  @Test void bundledRunLeansForwardAndWalkStaysUpright() throws IOException {
    final var pack = NpcLocomotionPack.loadBundledDefault();
    final var pose = new NpcLocomotionPack.PoseOut();
    final var rotation = new Quaternionf();
    for(final var clip : List.of(WALK, RUN)) {
      final int count = pack.clipInfo(clip).sampleCount();
      for(int i = 0; i < count; i++) {
        pack.sample(clip, (float)i / count, pose);
        assertTrue(pose.rotation("Spine1", rotation));
        final var up = rotation.transform(new Vector3f(0, 1, 0));
        final double lean = Math.toDegrees(Math.atan2(up.z, up.y));
        assertTrue(clip == RUN ? lean > 4 && lean < 9 : Math.abs(lean) < 2, clip + " lean " + lean);
      }
    }
  }

  @Test void bundledPackWrapsNormalizedRotationsAndHipBob() throws IOException {
    final var pack = NpcLocomotionPack.loadBundledDefault();
    assertTrue(pack.canonicalLegLength() > 0);
    assertTrue(pack.clipInfo(WALK).normalizedStride() > 0);
    assertTrue(pack.clipInfo(RUN).normalizedStride() > pack.clipInfo(WALK).normalizedStride());
    assertTrue(pack.clipInfo(TURN_LEFT).turnCycleRad() > 0);
    assertEquals(pack.clipInfo(TURN_LEFT).turnCycleRad(), pack.clipInfo(TURN_RIGHT).turnCycleRad());
    for(final var clip : NpcLocomotionPack.ClipId.values()) {
      assertEquals(48, pack.clipInfo(clip).sampleCount());
      final var a = new NpcLocomotionPack.PoseOut();
      final var b = new NpcLocomotionPack.PoseOut();
      for(final float[] pair : new float[][] {{0, 1}, {-.25f, .75f}, {-2.125f, .875f}}) {
        pack.sample(clip, pair[0], a);
        pack.sample(clip, pair[1], b);
        assertEquals(a.hipBobOverLeg(), b.hipBobOverLeg());
        for(final String role : StudioCharacterMapper.ROLES) {
          final var q = new Quaternionf();
          final var r = new Quaternionf();
          assertTrue(a.rotation(role, q) && b.rotation(role, r), role);
          assertEquals(1, q.lengthSquared(), 1e-6);
          assertEquals(q, r);
        }
      }
      assertThrows(IllegalArgumentException.class, () -> pack.sample(clip, Float.NaN, a));
    }
  }

  @Test void externalPackRenormalizesAndInterpolatesAcrossAntipodalKeys() throws IOException {
    final JsonObject value = json();
    final JsonArray samples = clip(value, "idle").getAsJsonArray("samples");
    samples.get(0).getAsJsonObject().add("LeftHand", quat(0, 0, 0, 1.0005));
    final double angle = Math.toRadians(20) / 2;
    samples.get(1).getAsJsonObject().add("LeftHand", quat(0, -Math.sin(angle), 0, -Math.cos(angle)));
    samples.get(1).getAsJsonObject().addProperty("hipBobOverLeg", .04);
    for(final var sample : samples) sample.getAsJsonObject().add("Spine", quat(0, 0, 0, 1));
    final var pack = NpcLocomotionPack.loadFile(write(value.toString()));
    final var out = new NpcLocomotionPack.PoseOut();
    pack.sample(IDLE, .5f / samples.size(), out);
    final var q = new Quaternionf();
    assertTrue(out.rotation("LeftHand", q));
    assertEquals(Math.sin(angle / 2), q.y, 1e-6);
    assertEquals(1, q.lengthSquared(), 1e-6);
    assertEquals(.02f, out.hipBobOverLeg(), 1e-6f);
    assertTrue(out.rotation("Spine", q));
    pack.sample(WALK, 0, out);
    assertFalse(out.rotation("Spine", q));
  }

  @Test void malformedPacksFailClosed() throws IOException {
    rejects(root -> root.addProperty("format", "other"));
    rejects(root -> root.addProperty("version", 2));
    rejects(root -> root.addProperty("canonicalLegLength", 0));
    rejects(root -> root.getAsJsonObject("clips").remove("turn_right"));
    rejects(root -> sample(root, "walk", 1).remove("LeftFoot"));
    rejects(root -> sample(root, "walk", 1).add("LeftFoot", quat(0, 0, 0, 1.01)));
    rejects(root -> sample(root, "walk", 1).add("Spine", quat(0, 0, 0, 1)));
    rejects(root -> clip(root, "walk").addProperty("sampleCount", 31));
    rejects(root -> clip(root, "walk").addProperty("sampleCount", 47));
    rejects(root -> clip(root, "walk").addProperty("normalizedStride", 0));
    rejects(root -> clip(root, "run").addProperty("normalizedStride", -.2));
    rejects(root -> clip(root, "turn_left").addProperty("turnCycleRad", 0));
    rejects(root -> clip(root, "run").getAsJsonObject("plantWindows").getAsJsonArray("left").set(1, new JsonPrimitive(1.1)));
    rejects(root -> sample(root, "walk", 47).add("LeftHand", quat(0, 1, 0, 0)));
    final String valid = json().toString();
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(write(valid.replace("\"canonicalLegLength\":1.0", "\"canonicalLegLength\":1e400"))));
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(write(valid.replaceFirst("\\{", "{\"format\":\"npc-locomotion-v1\","))));
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(write(valid + " {}")));
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(write(" ".repeat(2 * 1024 * 1024 + 1))));
  }

  @Test @Tag("filesystem-junction") void linkedParentCannotSupplyAPack() throws Exception {
    final Path pack = write(json().toString());
    final Path alias = Files.createDirectory(this.temp.resolve("container")).resolve("linked");
    if(System.getProperty("os.name").startsWith("Windows")) {
      final var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", alias.toString(), pack.getParent().toString())
        .redirectErrorStream(true).start();
      final String output = new String(process.getInputStream().readAllBytes(), Charset.defaultCharset());
      assertEquals(0, process.waitFor(), output);
    } else Files.createSymbolicLink(alias, pack.getParent());
    try {
      assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(alias.resolve(pack.getFileName())));
    } finally {
      Files.delete(alias);
    }
  }

  @Test @Tag("filesystem-privilege") void linkedFileCannotSupplyAPack() throws IOException {
    final Path pack = write(json().toString());
    final Path alias = this.temp.resolve("linked.json");
    try {
      Files.createSymbolicLink(alias, pack);
    } catch(final FileSystemException unavailable) {
      abort("Host could not create the file symlink: " + unavailable.getReason());
    }
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(alias));
  }

  @Test void walkAndRunLockPosedSolesAcrossTwoCyclesAtAdultAndChildScale() throws IOException {
    final var pack = NpcLocomotionPack.loadBundledDefault();
    for(final float leg : new float[] {45, 30}) {
      for(final var clip : List.of(WALK, RUN)) {
        for(final String foot : List.of("Left", "Right")) {
          final var info = pack.clipInfo(clip);
          final var window = (foot.equals("Left") ? info.leftPlantWindows() : info.rightPlantWindows()).getFirst();
          final float stride = info.normalizedStride() * leg;
          for(int cycle = 0; cycle < 2; cycle++) {
            final float start = cycle + window.startPhi();
            final Vector3f anchor = sole(pack, clip, start, leg, foot).add(0, 0, start * stride);
            for(int i = 0; i <= 240; i++) {
              final float phase = start + (window.endPhi() - window.startPhi()) * i / 240;
              final Vector3f world = sole(pack, clip, phase, leg, foot).add(0, 0, phase * stride);
              final float sampleIndex = phase * info.sampleCount();
              final double tolerance = Math.abs(sampleIndex - Math.rint(sampleIndex)) < 1e-5 ? 2e-6 : .005;
              final String label = clip + " " + foot + " L=" + leg + " phase=" + phase;
              assertTrue(Math.hypot(world.x - anchor.x, world.z - anchor.z) <= tolerance * 1.6 * leg, label + " XZ");
              assertEquals(0, world.y, tolerance * 1.6 * leg, label + " Y");
            }
          }
          final float swingMid = (window.endPhi() + 1 + window.startPhi()) / 2;
          assertTrue(sole(pack, clip, swingMid, leg, foot).y > .08f * leg);
        }
      }
    }
  }

  @Test void idleSolesStayFixedAndTurningSolesAnchorToCommandedYaw() throws IOException {
    final var pack = NpcLocomotionPack.loadBundledDefault();
    for(final NpcLocomotionPack.ClipId clip : List.of(IDLE, TURN_LEFT, TURN_RIGHT)) {
      final var info = pack.clipInfo(clip);
      final float yaw = (clip == TURN_RIGHT ? -1 : 1) * info.turnCycleRad();
      for(final String foot : List.of("Left", "Right")) {
        final var window = (foot.equals("Left") ? info.leftPlantWindows() : info.rightPlantWindows()).getFirst();
        final float start = window.startPhi();
        final var anchor = sole(pack, clip, start, 1, foot).rotateY(yaw * start);
        for(int step = 0; step <= 96; step++) {
          final float phi = start + (window.endPhi() - start) * step / 96;
          final var world = sole(pack, clip, phi, 1, foot).rotateY(yaw * phi);
          assertTrue(world.distance(anchor) <= (clip == IDLE ? 2e-6 : .005), clip + " " + foot + " at " + phi);
          assertEquals(0, world.y, .005);
        }
      }
    }
  }

  @Test void classifierSeparatesSyntheticIdleAndCyclicGaitsFromStoryPoses() {
    assertEquals(STAND_IDLE, NpcClipClassifier.classify(PROFILE, motion(0, 0, false, false, false)));
    assertEquals(STAND_IDLE, NpcClipClassifier.classify(PROFILE, motion(0, 9, false, false, false)));
    for(final double gait : new double[] {7, 10}) {
      final var analysis = NpcClipClassifier.analyze(PROFILE, motion(gait, 30, false, false, false));
      assertEquals(LOCOMOTION_CYCLE, analysis.clipClass(), analysis.metrics().toString());
      assertEquals(-1, analysis.metrics().footZCorrelation(), 1e-6);
    }
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(0, 55, false, false, false)));
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(0, 10, true, false, false)));
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(8, 10, false, true, false)));
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(8, 10, false, false, true)));
    final var malformed = motion(7, 0, false, false, false);
    malformed[2][DRIVERS.get("LeftFoot")].translate_06.x = Float.NaN;
    final var invalid = NpcClipClassifier.analyze(PROFILE, malformed);
    assertEquals(GESTURE_OR_STORY, invalid.clipClass());
    assertFalse(invalid.metrics().valid());
  }

  @Test void coarseNativeRunAcceptsAnOmittedClosureKeyButRejectsLungesAndHops() {
    final var run = motion(8, 14, 80, false, false, false);
    final var analysis = NpcClipClassifier.analyze(PROFILE, run);
    final var m = analysis.metrics();
    assertEquals(LOCOMOTION_CYCLE, analysis.clipClass(), m.toString());
    assertEquals(8, m.keyCount());
    assertTrue(m.endpointFootDistance() > .15 * m.height());
    assertTrue(m.endpointRotationDeg() > 45);
    assertTrue(m.endpointFootDistance() <= 1.25 * m.maxInteriorFootStep());
    run[7][DRIVERS.get("LeftArm")].quat.rotationX((float)Math.PI);
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, run));
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(8, 14, 10, false, true, false)));
    assertEquals(GESTURE_OR_STORY, NpcClipClassifier.classify(PROFILE, motion(8, 14, 10, false, false, true)));
  }

  private static Vector3f sole(final NpcLocomotionPack pack, final NpcLocomotionPack.ClipId clip,
                               final float phi, final float leg, final String foot) {
    final var out = new NpcLocomotionPack.PoseOut();
    pack.sample(clip, phi, out);
    final var chain = new Quaternionf();
    final var joint = new Quaternionf();
    final var result = new Vector3f((foot.equals("Left") ? .085f : -.085f) * leg,
      (.94f + out.hipBobOverLeg()) * leg, 0);
    for(final String segment : List.of("UpLeg", "Leg", "Foot")) {
      assertTrue(out.rotation(foot + segment, joint));
      chain.mul(joint);
      result.add(new Vector3f(0, -(segment.equals("Foot") ? .04f : .5f) * leg, 0).rotate(chain));
    }
    return result;
  }

  private static Keyframe0c[][] motion(final double stride, final double gesture, final boolean seated,
                                      final boolean lunge, final boolean inPhase) {
    return motion(12, stride, gesture, seated, lunge, inPhase);
  }

  private static Keyframe0c[][] motion(final int count, final double stride, final double gesture,
                                      final boolean seated, final boolean lunge, final boolean inPhase) {
    final var keys = new Keyframe0c[count][DRIVERS.size()];
    for(int i = 0; i < count; i++) {
      final double phase = i * Math.TAU / count;
      for(int p = 0; p < keys[i].length; p++) keys[i][p] = new Keyframe0c();
      final var key = keys[i];
      // Translate the entire actor within the clip; only hip-relative motion should affect the decision.
      final float origin = i * 3;
      key[DRIVERS.get("Hips")].translate_06.set(0, 0, origin);
      key[DRIVERS.get("Neck")].translate_06.set(0, -20, origin);
      key[DRIVERS.get("LeftArm")].quat.rotationZ((float)(Math.toRadians(gesture) * Math.sin(phase)));
      final float z = (float)(stride * (lunge ? 2.0 * i / (count - 1) : Math.sin(phase)));
      final float lift = (float)(stride * .45 * (1 + Math.cos(phase)));
      for(final String foot : List.of("Left", "Right")) {
        final int side = foot.equals("Left") ? 1 : -1;
        key[DRIVERS.get(foot + "UpLeg")].translate_06.set(side * 4, 0, origin);
        key[DRIVERS.get(foot + "Leg")].translate_06.set(side * 4, seated ? 4 : 16, origin + (seated ? 15 : z * side / 2));
        key[DRIVERS.get(foot + "Foot")].translate_06.set(side * 4, seated ? 16 : 32 - (side > 0 ? lift : 0),
          origin + (seated ? 15 : z * (inPhase ? 1 : side)));
      }
    }
    return keys;
  }

  private static Map<String, Integer> drivers() {
    final Map<String, Integer> parts = new HashMap<>();
    for(int i = 0; i < StudioCharacterMapper.ROLES.length; i++) parts.put(StudioCharacterMapper.ROLES[i], i);
    return parts;
  }

  private static NpcAnalysisProfile profile() {
    final String sha = "0".repeat(64);
    return new NpcAnalysisProfile(NpcAnalysisProfile.VERSION, sha, sha, DRIVERS.size(), sha, sha, 0,
      NpcAnalysisProfile.Disposition.AUTOMATIC, DRIVERS, List.of(), Collections.nCopies(40, DRIVERS.get("Hips")));
  }

  private static JsonObject json() throws IOException {
    try(final var in = NpcLocomotionTest.class.getResourceAsStream(DEFAULT)) {
      assertNotNull(in);
      return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
    }
  }

  private Path write(final String json) throws IOException {
    return Files.writeString(this.temp.resolve("pack.json"), json);
  }

  private void rejects(final Consumer<JsonObject> change) throws IOException {
    final var value = json();
    change.accept(value);
    assertThrows(IOException.class, () -> NpcLocomotionPack.loadFile(write(value.toString())));
  }

  private static JsonObject clip(final JsonObject value, final String name) {
    return value.getAsJsonObject("clips").getAsJsonObject(name);
  }

  private static JsonObject sample(final JsonObject value, final String name, final int index) {
    return clip(value, name).getAsJsonArray("samples").get(index).getAsJsonObject();
  }

  private static JsonArray quat(final double x, final double y, final double z, final double w) {
    final var q = new JsonArray();
    q.add(x); q.add(y); q.add(z); q.add(w);
    return q;
  }
}
