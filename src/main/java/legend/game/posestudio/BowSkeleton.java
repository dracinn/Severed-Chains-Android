package legend.game.posestudio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What a bow character (Shana, Miranda) needs from an imported skeleton, matching the game's bow renderer: two hands and the bow forearm are required; finger
 * joints are used when present.
 *
 * @param missingRequired joints without which the game cannot use the model
 * @param missingFingers joints that only change how the hands look on the bow and string
 */
record BowSkeleton(List<String> missingRequired, List<String> missingFingers) {
  static final List<String> REQUIRED = List.of("LeftForeArm", "LeftHand", "RightHand");
  /** The bow hand's curling joints, then the joints that hold the string. */
  static final List<String> FINGERS = fingers();

  private static List<String> fingers() {
    final List<String> out = new ArrayList<>();
    for(final String finger : new String[] {"Index", "Middle", "Ring", "Pinky"}) {
      for(int segment = 1; segment <= 3; segment++) {
        out.add("LeftHand" + finger + segment);
      }
    }
    out.addAll(List.of("RightHandIndex2", "RightHandMiddle2", "RightHandRing2"));
    return List.copyOf(out);
  }

  /** @param names joint names as Studio calibrates them (exporter prefixes removed) */
  static BowSkeleton check(final String[] names) {
    final List<String> has = Arrays.asList(names);
    return new BowSkeleton(REQUIRED.stream().filter(j -> !has.contains(j)).toList(), FINGERS.stream().filter(j -> !has.contains(j)).toList());
  }

  boolean usable() {
    return this.missingRequired.isEmpty();
  }

  /** A bow hand finger joint is missing, so the game keeps that hand open unless the user asks for the partial curl. */
  boolean openByDefault() {
    return this.missingFingers.stream().anyMatch(j -> j.startsWith("LeftHand"));
  }

  /** The reason the game cannot use this model, or the finger note, or an empty string. */
  String describe(final String character) {
    if(!this.usable()) {
      return character + " shoots a bow, and this model's skeleton is missing required joint(s): " + String.join(", ", this.missingRequired)
        + ". Add them in your 3D tool; the replacement cannot be activated without them.";
    }
    if(this.missingFingers.isEmpty()) {
      return "";
    }
    return "Note: this model lacks finger joint(s) " + String.join(", ", this.missingFingers) + ". " + character
      + " can still use it. "
      + (this.openByDefault() ? "Its bow hand stays open; to curl the fingers it has, untick “Keep the bow hand open” in the Package tab. " : "")
      + "Check the hands in game. Needs a v0.3.3 or newer game runtime; older ones draw the built-in model.";
  }
}
