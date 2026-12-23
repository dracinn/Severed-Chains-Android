package legend.game.posestudio;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Studio's copy of the bow renderer's joint rule: three required joints, everything else a note. */
class BowSkeletonTest {
  private static String[] without(final String... gone) {
    final List<String> names = new ArrayList<>(BowSkeleton.REQUIRED);
    names.addAll(BowSkeleton.FINGERS);
    names.removeAll(List.of(gone));
    return names.toArray(String[]::new);
  }

  @Test
  void aCompleteSkeletonHasNothingToReport() {
    final BowSkeleton skeleton = BowSkeleton.check(without());
    assertTrue(skeleton.usable());
    assertEquals("", skeleton.describe("Shana"));
  }

  @Test
  void theKindergartenShanaSetIsUsableWithANote() {
    final BowSkeleton skeleton = BowSkeleton.check(without("LeftHandMiddle1", "LeftHandRing1", "LeftHandRing2", "LeftHandPinky2"));
    assertTrue(skeleton.usable());
    assertEquals(List.of("LeftHandMiddle1", "LeftHandRing1", "LeftHandRing2", "LeftHandPinky2"), skeleton.missingFingers());
    assertTrue(skeleton.describe("Shana").startsWith("Note:"));
    assertTrue(skeleton.openByDefault());
    assertFalse(BowSkeleton.check(without("RightHandRing2")).openByDefault(), "string joints do not change the bow hand");
    assertFalse(BowSkeleton.check(without()).openByDefault());
  }

  @Test
  void aFingerlessSkeletonIsUsable() {
    final BowSkeleton skeleton = BowSkeleton.check(BowSkeleton.REQUIRED.toArray(String[]::new));
    assertTrue(skeleton.usable());
    assertEquals(BowSkeleton.FINGERS, skeleton.missingFingers());
  }

  @Test
  void everyMissingRequiredJointIsListed() {
    final BowSkeleton skeleton = BowSkeleton.check(new String[] {"LeftHand"});
    assertFalse(skeleton.usable());
    assertEquals(List.of("LeftForeArm", "RightHand"), skeleton.missingRequired());
    assertTrue(skeleton.describe("Miranda").contains("LeftForeArm, RightHand"));
  }
}
