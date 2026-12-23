package legend.game.npc;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Immutable native driver assignment for a single analyzed model. */
public record NpcAnalysisProfile(String version, String modelSha, String layoutSha, int partCount, String evidenceSha,
                                 String referenceClipSha, int referenceKey, Disposition disposition, Map<String, Integer> drivers,
                                 List<Integer> retainedParts, List<Integer> jointDrivers) {
  public static final String VERSION = "npc-biped-analysis-v1";
  public static final Set<String> ROLES = Set.of("Hips", "Spine1", "Neck", "LeftArm", "LeftForeArm", "LeftHand",
    "RightArm", "RightForeArm", "RightHand", "LeftUpLeg", "LeftLeg", "LeftFoot", "RightUpLeg", "RightLeg", "RightFoot");

  public enum Disposition { AUTOMATIC, MANUALLY_CONFIRMED }

  public NpcAnalysisProfile {
    if(!VERSION.equals(version) || !sha(modelSha) || !sha(layoutSha) || !sha(evidenceSha) || !sha(referenceClipSha)
      || partCount < ROLES.size() || partCount > 32 || referenceKey < 0 || disposition == null
      || drivers == null || !ROLES.equals(drivers.keySet()) || retainedParts == null
      || jointDrivers == null || jointDrivers.size() < 40 || jointDrivers.size() > 80) {
      throw new IllegalArgumentException("Invalid NPC profile fields");
    }
    final var assigned = new HashSet<Integer>();
    for(final Integer part : drivers.values()) checkPart(part, partCount, assigned);
    if(!jointDrivers.stream().allMatch(assigned::contains)) {
      throw new IllegalArgumentException("An imported joint has no supported NPC driver");
    }
    for(final Integer part : retainedParts) checkPart(part, partCount, assigned);
    if(assigned.size() != partCount) throw new IllegalArgumentException("NPC profile leaves native parts unclassified");
    drivers = Collections.unmodifiableMap(new TreeMap<>(drivers));
    retainedParts = retainedParts.stream().sorted().toList();
    jointDrivers = List.copyOf(jointDrivers);
  }

  private static void checkPart(final Integer part, final int count, final Set<Integer> assigned) {
    if(part == null || part < 0 || part >= count || !assigned.add(part)) {
      throw new IllegalArgumentException("Overlapping or out-of-range NPC native part");
    }
  }

  private static boolean sha(final String value) {
    return value != null && value.matches("[a-f0-9]{64}");
  }
}
