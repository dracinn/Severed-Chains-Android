package legend.game.combat.hd;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Which skeleton joints the bow renderer uses for one model. Only the two hands and the bow forearm are required; every finger joint is used when the model
 * has it. A model with all of them resolves to exactly the joints the accepted built-in bodies use.
 *
 * @param hold bow forearm and hand, then index, middle and little finger bases of the bow hand for the wrist alignment; empty finger entries mean no alignment
 * @param draw joints whose mean holds the string
 * @param substitutions what differs from a full set, for one log line; empty for a full set
 * @param openByDefault a bow hand finger joint is missing, so the hand stays open unless the user asks for the partial curl
 */
record BowJoints(List<String> hold, List<String> draw, List<String> substitutions, boolean openByDefault) {
  static final List<String> REQUIRED = List.of("LeftForeArm", "LeftHand", "RightHand");
  static final String[] CURL_FINGERS = {"Index", "Middle", "Ring", "Pinky"};

  /** @throws IllegalArgumentException naming every required joint the rig lacks */
  static BowJoints resolve(final Predicate<String> has) {
    final List<String> missing = REQUIRED.stream().filter(has.negate()).toList();
    if(!missing.isEmpty()) {
      throw new IllegalArgumentException("lacks required joint(s) " + String.join(", ", missing));
    }
    final List<String> notes = new ArrayList<>();
    final List<String> hold = new ArrayList<>(List.of("LeftForeArm", "LeftHand"));
    final String middle = List.of("LeftHandMiddle1", "LeftHandMiddle2", "LeftHandMiddle3").stream().filter(has).findFirst().orElse(null);
    if(middle != null && has.test("LeftHandIndex1") && has.test("LeftHandPinky1")) {
      hold.addAll(List.of("LeftHandIndex1", middle, "LeftHandPinky1"));
      if(!"LeftHandMiddle1".equals(middle)) {
        notes.add("wrist alignment uses " + middle + " for LeftHandMiddle1");
      }
    } else {
      notes.add("no wrist alignment");
    }
    final List<String> wanted = List.of("RightHandIndex2", "RightHandMiddle2", "RightHandRing2");
    List<String> draw = wanted.stream().filter(has).toList();
    if(draw.isEmpty()) {
      draw = List.of("RightHand");
    }
    if(!draw.equals(wanted)) {
      notes.add("string held at " + String.join("+", draw));
    }
    final List<String> absent = new ArrayList<>();
    for(final String finger : CURL_FINGERS) {
      for(int segment = 1; segment <= 3; segment++) {
        if(!has.test("LeftHand" + finger + segment)) {
          absent.add("LeftHand" + finger + segment);
        }
      }
    }
    if(!absent.isEmpty()) {
      notes.add("finger curl skips " + String.join(", ", absent));
    }
    return new BowJoints(List.copyOf(hold), draw, List.copyOf(notes), !absent.isEmpty());
  }

  boolean alignsWrist() {
    return this.hold.size() == 5;
  }
}
