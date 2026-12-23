package legend.game.posestudio;

import legend.game.npc.NpcLocomotionController;
import legend.game.npc.NpcLocomotionPack;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static legend.game.npc.NpcClipClassifier.ClipClass.*;
import static legend.game.npc.NpcLocomotionController.Gait.*;
import static org.junit.jupiter.api.Assertions.*;

class NpcLocomotionControllerTest {
  private final Vector3f root = new Vector3f();
  private NpcLocomotionController controller;

  @BeforeEach void start() throws IOException {
    this.controller = new NpcLocomotionController(NpcLocomotionPack.loadBundledDefault(),
      new NpcLocomotionController.Calibration(1, .8f, 1.4f, 1.7f));
    for(int i = 0; i < 6; i++) this.move(0, 1);
  }

  private NpcLocomotionController.Output move(final float distance, final float dt) {
    this.root.z += distance;
    return this.controller.step(LOCOMOTION_CYCLE, this.root, 0, 0, 1, dt, false, true);
  }

  @Test void shortLegsWalkAtBothScriptSpeedsAndCanStillRun() throws IOException {
    for(final float dt : new float[] {.5f, 1}) {
      this.controller = new NpcLocomotionController(NpcLocomotionPack.loadBundledDefault(),
        new NpcLocomotionController.Calibration(.4f, .368f, .54f, 1));
      this.move(0, dt);
      for(final float speed : new float[] {.038f, .052f}) {
        for(int i = 0; i < 32; i++) this.move(speed * dt, dt);
        final var walk = this.move(speed * dt, dt).pose();
        assertEquals(LOCOMOTE, walk.gait());
        assertTrue(walk.runWeight() < .25f);
        final var step = this.move(speed * dt, dt).pose();
        assertEquals(speed * dt / (.368 + .172 * step.runWeight()),
          Math.IEEEremainder(step.phase() - walk.phase(), 1), 1e-5);
      }
      for(int i = 0; i < 32; i++) this.move(.08f * dt, dt);
      assertEquals(1, this.move(.08f * dt, dt).pose().runWeight());
    }
  }

  @Test void nativeWalkCapsShortLegCadenceWithoutAcceleratingSlowStepsOrLimitingRuns() throws IOException {
    final var pack = NpcLocomotionPack.loadBundledDefault();
    for(final float dt : new float[]{.5f, 1}) {
      for(final float leg : new float[]{.3985f, .421f}) {
        final var fit = new NpcLocomotionController.Calibration(leg, .368f, .54f, 1);
        final var timed = new NpcLocomotionController(pack, fit);
        final var position = new Vector3f();
        timed.step(LOCOMOTION_CYCLE, position, 0, 0, 1, dt, false, true, 20);
        double phase = 0;
        for(final float speed : new float[]{.01f, .038f, .052f, -.052f, .08f}) {
          for(int i = 0; i < 40; i++) {
            position.z += speed * dt;
            final var pose = timed.step(LOCOMOTION_CYCLE, position, 0, 0, 1, dt, false, true, 20).pose();
            final double rate = Math.IEEEremainder(pose.phase() - phase, 1) * 30 / dt;
            if(i >= 30) {
              final double free = speed * 30 / (.368 + .172 * pose.runWeight());
              final boolean capped = leg < .4 && Math.abs(speed) >= .038f && Math.abs(speed) <= .052f;
              assertEquals(capped ? Math.copySign(1.5, speed) : free, rate, .001);
              if(capped) assertTrue(pose.runWeight() < .25f);
            }
            phase = pose.phase();
          }
        }
      }
    }
  }

  @Test void walkRunHysteresisAndDisplacementLockedReverse() {
    assertEquals(IDLE, this.move(.004f, 6).pose().gait());
    assertEquals(LOCOMOTE, this.move(.053f, 1).pose().gait());
    for(int i = 0; i < 12; i++) assertEquals(0, this.move(.053f, 1).pose().runWeight());
    final var before = this.move(.053f, 1).pose();
    final var reverse = this.move(-.053f, 1).pose();
    assertEquals(-.053 / .8, Math.IEEEremainder(reverse.phase() - before.phase(), 1), 1e-6);
    for(int i = 0; i < 12; i++) this.move(.125f, 1);
    assertEquals(1, this.move(.125f, 1).pose().runWeight());
    for(int i = 0; i < 16; i++) this.move(.004f, 1);
    assertEquals(LOCOMOTE, this.move(.004f, 1).pose().gait());
    for(int i = 0; i < 12; i++) this.move(0, 1);
    assertEquals(IDLE, this.move(.004f, 1).pose().gait());
  }

  @Test void turnsUseWrappedYawInBothDirections() {
    for(final float sign : new float[]{-1, 1}) {
      this.controller.reset();
      final float initial = sign * 3.12f;
      this.controller.step(STAND_IDLE, this.root, initial, 0, 1, 1, false, true);
      final var turn = this.controller.step(STAND_IDLE, this.root, -sign * 3.10f, 0, 1, 1, false, true);
      final var next = this.controller.step(STAND_IDLE, this.root, -sign * 3.00f, 0, 1, 1, false, true);
      assertEquals(sign > 0 ? TURN_LEFT : TURN_RIGHT, turn.pose().gait());
      assertEquals(turn.pose().gait(), next.pose().gait());
      assertTrue(next.pose().phase() > turn.pose().phase());
    }
  }

  @Test void frozenAndPausedKeepTheExactOutputAndDoNotAccumulateTravel() {
    final var before = this.move(.053f, 1);
    this.root.z += .1f;
    assertSame(before, this.controller.step(GESTURE_OR_STORY, this.root, .05f, 0, 1, 1, true, true));
    this.root.z += .1f;
    assertSame(before, this.controller.step(GESTURE_OR_STORY, this.root, 0, 0, 1, 0, false, true));
    final var resumed = this.move(.053f, 1);
    assertEquals(.053 / .8, Math.IEEEremainder(resumed.pose().phase() - before.pose().phase(), 1), 1e-6);
  }

  @Test void teleportAndElevatorDoNotAdvanceStride() {
    final var before = this.move(.053f, 1);
    final var teleported = this.move(1.1f, 1);
    assertEquals(IDLE, teleported.pose().gait());
    assertEquals(before.pose().phase(), teleported.pose().phase());
    assertEquals(0, teleported.pose().runWeight());
    final var walking = this.move(.053f, 1);
    this.root.y += .3f;
    final var lifted = this.move(.02f, 1);
    assertEquals(IDLE, lifted.pose().gait());
    assertEquals(walking.pose().phase(), lifted.pose().phase());
  }

  @Test void storyFadesInSixTicksButNonUprightDropsEvenWhenFrozen() {
    float last = this.move(.053f, 1).alpha();
    for(int i = 1; i <= 6; i++) {
      final var story = this.controller.step(GESTURE_OR_STORY, this.root, 0, 0, 1, 1, false, true);
      assertTrue(story.alpha() < last);
      if(i < 6) assertTrue(story.alpha() > 0);
      last = story.alpha();
    }
    assertEquals(0, last);
    for(int i = 1; i <= 6; i++) {
      final float alpha = this.move(.053f, 1).alpha();
      assertTrue(alpha > last);
      if(i < 6) assertTrue(alpha < 1);
      last = alpha;
    }
    assertEquals(1, last);
    assertEquals(0, this.controller.step(LOCOMOTION_CYCLE, this.root, 0, 0, 1, 1, true, false).alpha());
  }

  @Test void eligibleSpawnAndResetStartFullyGrounded() {
    for(final var clip : List.of(STAND_IDLE, LOCOMOTION_CYCLE)) {
      this.controller.reset();
      assertEquals(1, this.controller.step(clip, this.root, 0, 0, 1, 1, false, true).alpha());
    }
    this.controller.reset();
    assertEquals(0, this.controller.step(STAND_IDLE, this.root, 0, 0, 1, 1, false, false).alpha());
  }
}
