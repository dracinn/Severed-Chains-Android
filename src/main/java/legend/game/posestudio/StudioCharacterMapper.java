package legend.game.posestudio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase 12B: deterministic mapping of the joints of an imported skeleton onto the 15 anatomical roles of the existing V3 character convention
 * ({@code tools/fieldintake/fit_native_candidates.py} {@code ROLES}, {@code role(key)}; {@code prepare_lavitz_rig.py} for the shoulder rule; {@code prepare_rig_battle_bind.py} for the
 * battle drivers). A <b>role</b> is an anatomical group that one native part drives; many HD joints (fingers, toes, shoulders, head) share one role.
 *
 * <p>The mapping uses, in this order: normalised joint names, the hierarchy, left/right consistency and the rest-pose geometry (as checks, never as a guess). Nothing uncertain is guessed:
 * every joint ends up {@link Status#MAPPED}, {@link Status#NEEDS_CONFIRMATION} (a proposal the user must confirm) or {@link Status#UNRESOLVED} (the user must assign a role). A weighted joint
 * without a mapping or an explicitly supported inheritance rule keeps the mapping from being accepted. The source skeleton is never modified; this class only reads a {@link StudioCharacterGlb.Model}.
 */
public final class StudioCharacterMapper {
  public static final String MAPPER_VERSION = "12B-1";

  /** Role order of the existing tools (native battle drivers and bind files use these indices). */
  public static final String[] ROLES = {
    "LeftForeArm", "RightForeArm", "Spine1", "LeftFoot", "RightFoot", "LeftHand", "RightHand", "Neck", "Hips", "LeftLeg", "RightLeg", "LeftArm", "RightArm", "LeftUpLeg", "RightUpLeg"
  };
  public static final int LEFT_FOREARM = 0, RIGHT_FOREARM = 1, TORSO = 2, LEFT_FOOT = 3, RIGHT_FOOT = 4, LEFT_HAND = 5, RIGHT_HAND = 6, NECK = 7, HIPS = 8, LEFT_LEG = 9, RIGHT_LEG = 10,
    LEFT_ARM = 11, RIGHT_ARM = 12, LEFT_UPLEG = 13, RIGHT_UPLEG = 14;

  /** How a joint received its role. */
  public enum Rule {
    /** The joint's own normalised name is one of the 15 anatomical names. */
    NAME,
    /** Torso chain (Spine, Spine1, Spine2, Chest). */
    TORSO,
    /** Head and head end joints share the Neck role. */
    HEAD,
    /** Finger and thumb joints share the hand role. */
    FINGER,
    /** Toe joints share the foot role. */
    TOE,
    /** Shoulder or clavicle joints follow the torso (V3 convention, prepare_lavitz_rig.py). */
    SHOULDER,
    /** A second root joint named neutral_bone, treated as a child of Hips as in the accepted Meru, Haschel and Kongol rigs. Needs confirmation. */
    STRAY_ROOT,
    /** An unrecognised joint that carries no skin weight takes the role of its nearest mapped ancestor. */
    INHERIT_UNWEIGHTED,
    /** Assigned by the user in the mapping table. */
    USER,
    /** No role yet. */
    NONE
  }

  public enum Status { MAPPED, NEEDS_CONFIRMATION, UNRESOLVED }

  /** @param blocker true when the mapping cannot be accepted until the file or the table changes; resolvable items are the ones the table can fix. */
  public record Issue(String code, String message, int joint, boolean blocker, boolean resolvable) { }

  /** The user's decisions: explicit role per joint index, and confirmed proposals ({@link #strayKey}). */
  public static final class Resolutions {
    public final Map<Integer, Integer> roles = new TreeMap<>();
    public final Set<String> confirmed = new TreeSet<>();

    public Resolutions assign(final int joint, final int role) {
      this.roles.put(joint, role);
      return this;
    }

    public Resolutions confirm(final String key) {
      this.confirmed.add(key);
      return this;
    }
  }

  public static String strayKey(final String jointName) {
    return "stray_root:" + jointName;
  }

  public static final class Mapping {
    public int[] role;
    public Rule[] rule;
    public Status[] status;
    public String[] normalized;
    /** Parents after the stray-root rule (identical to the file's parents otherwise). */
    public int[] parents;
    public int[] anchors = new int[15];
    public final List<Issue> issues = new ArrayList<>();
    public RestPose restPose;

    public boolean accepted() {
      for(final Issue i : this.issues) {
        if(i.blocker()) {
          return false;
        }
      }
      for(final Status s : this.status) {
        if(s != Status.MAPPED) {
          return false;
        }
      }
      return this.restPose != null;
    }

    public List<Issue> blockers() {
      return this.issues.stream().filter(Issue::blocker).toList();
    }

    public List<Integer> jointsWith(final Status s) {
      final List<Integer> out = new ArrayList<>();
      for(int j = 0; j < this.status.length; j++) {
        if(this.status[j] == s) {
          out.add(j);
        }
      }
      return out;
    }

    public int roleCount(final int r) {
      int n = 0;
      for(final int x : this.role) {
        if(x == r) {
          n++;
        }
      }
      return n;
    }
  }

  /** Measurements of the rest pose, from the joint pivots (no mesh decode, no calibration). */
  public static final class RestPose {
    public double[] up;
    /** Horizontal facing direction from the toes, or null when it could not be derived. */
    public double[] forward;
    public double[] left;
    /** Unit vector from the character's right side to its left side in the horizontal plane (from the joint pairs), or null. */
    public double[] lateral;
    public boolean sidesVerifiedAgainstFacing;
    public double leftArmAngle, rightArmAngle, leftLegAngle, rightLegAngle;
    public double bodyHeight;
    /** "T-pose", "A-pose" or "other". */
    public String poseClass = "other";
    public double armLengthRatio = 1, legLengthRatio = 1;
  }

  private StudioCharacterMapper() { }

  // ---- names ---------------------------------------------------------------------------------------------------------------------------------------------------------------

  /** Name without exporter prefixes (namespace before the last colon, a leading mixamorig). Case is preserved. */
  public static String normalizeName(final String raw) {
    String s = raw == null ? "" : raw.trim();
    final int colon = s.lastIndexOf(':');
    if(colon >= 0) {
      s = s.substring(colon + 1);
    }
    final int bar = s.lastIndexOf('|');
    if(bar >= 0) {
      s = s.substring(bar + 1);
    }
    if(s.toLowerCase(Locale.ROOT).startsWith("mixamorig")) {
      s = s.substring(9);
      if(!s.isEmpty() && (s.charAt(0) == '_' || s.charAt(0) == '-' || s.charAt(0) == '.')) {
        s = s.substring(1);
      }
    }
    return s;
  }

  private static final Pattern SUFFIX_SIDE = Pattern.compile("^(.+?)[._-]([lLrR])$");
  private static final Pattern PREFIX_SIDE = Pattern.compile("^([lLrR])[._-](.+)$");
  private static final Pattern FINGER_BARE = Pattern.compile("^(thumb|index|middle|ring|pinky|little)\\d*(end)?$");

  private record Parsed(int side, String base) { }

  /** side: -1 none, 0 left, 1 right. */
  private static Parsed parse(final String normalized) {
    String s = normalized;
    int side = -1;
    final String lower = s.toLowerCase(Locale.ROOT);
    Matcher m = SUFFIX_SIDE.matcher(s);
    if(m.matches()) {
      side = Character.toLowerCase(m.group(2).charAt(0)) == 'l' ? 0 : 1;
      s = m.group(1);
    } else if((m = PREFIX_SIDE.matcher(s)).matches()) {
      side = Character.toLowerCase(m.group(1).charAt(0)) == 'l' ? 0 : 1;
      s = m.group(2);
    } else if(lower.startsWith("left") && lower.length() > 4) {
      side = 0;
      s = s.substring(4);
    } else if(lower.startsWith("right") && lower.length() > 5) {
      side = 1;
      s = s.substring(5);
    }
    return new Parsed(side, s.toLowerCase(Locale.ROOT).replaceAll("[ _.\\-]", ""));
  }

  private record Auto(int role, Rule rule, boolean anchor) { }

  private static final Auto NO_AUTO = new Auto(-1, Rule.NONE, false);

  private static Auto classify(final Parsed p) {
    final int side = p.side();
    final String b = p.base();
    final int l = side == 1 ? 1 : 0;   // index offset for the right side of a (left,right) pair
    if(side < 0) {
      return switch(b) {
        case "hips", "pelvis" -> new Auto(HIPS, Rule.NAME, true);
        case "spine", "spine1", "spine2", "spine3", "chest", "upperchest" -> new Auto(TORSO, Rule.TORSO, true);
        case "neck" -> new Auto(NECK, Rule.NAME, true);
        default -> b.startsWith("head") ? new Auto(NECK, Rule.HEAD, false) : NO_AUTO;
      };
    }
    return switch(b) {
      case "arm", "upperarm" -> new Auto(LEFT_ARM + l, Rule.NAME, true);
      case "forearm", "lowerarm" -> new Auto(LEFT_FOREARM + l, Rule.NAME, true);
      case "hand" -> new Auto(LEFT_HAND + l, Rule.NAME, true);
      case "upleg", "upperleg", "thigh" -> new Auto(LEFT_UPLEG + l, Rule.NAME, true);
      case "leg", "lowerleg", "calf", "shin" -> new Auto(LEFT_LEG + l, Rule.NAME, true);
      case "foot" -> new Auto(LEFT_FOOT + l, Rule.NAME, true);
      case "shoulder", "clavicle" -> new Auto(TORSO, Rule.SHOULDER, false);
      case "toebase", "toe", "toes", "toeend", "ball" -> new Auto(LEFT_FOOT + l, Rule.TOE, false);
      default -> {
        if((b.startsWith("hand") && b.length() > 4) || FINGER_BARE.matcher(b).matches()) {
          yield new Auto(LEFT_HAND + l, Rule.FINGER, false);
        }
        yield NO_AUTO;
      }
    };
  }

  private static int sideOfRole(final int role) {
    return switch(role) {
      case LEFT_FOREARM, LEFT_FOOT, LEFT_HAND, LEFT_LEG, LEFT_ARM, LEFT_UPLEG -> 0;
      case RIGHT_FOREARM, RIGHT_FOOT, RIGHT_HAND, RIGHT_LEG, RIGHT_ARM, RIGHT_UPLEG -> 1;
      default -> -1;
    };
  }

  /** The role that must be the nearest different-role ancestor of a joint of this role, or -1 for no requirement (the root). */
  private static int expectedParentRole(final int role) {
    return switch(role) {
      case TORSO -> HIPS;
      case NECK -> TORSO;
      case LEFT_ARM, RIGHT_ARM -> TORSO;
      case LEFT_FOREARM -> LEFT_ARM;
      case RIGHT_FOREARM -> RIGHT_ARM;
      case LEFT_HAND -> LEFT_FOREARM;
      case RIGHT_HAND -> RIGHT_FOREARM;
      case LEFT_UPLEG, RIGHT_UPLEG -> HIPS;
      case LEFT_LEG -> LEFT_UPLEG;
      case RIGHT_LEG -> RIGHT_UPLEG;
      case LEFT_FOOT -> LEFT_LEG;
      case RIGHT_FOOT -> RIGHT_LEG;
      default -> -1;
    };
  }

  // ---- mapping -------------------------------------------------------------------------------------------------------------------------------------------------------------

  public static Mapping map(final StudioCharacterGlb.Model m) {
    return map(m, new Resolutions());
  }

  public static Mapping map(final StudioCharacterGlb.Model m, final Resolutions res) {
    final int n = m.jointCount;
    final Mapping out = new Mapping();
    out.role = new int[n];
    out.rule = new Rule[n];
    out.status = new Status[n];
    out.normalized = new String[n];
    out.parents = m.parents.clone();
    java.util.Arrays.fill(out.anchors, -1);
    final Auto[] auto = new Auto[n];
    final Parsed[] parsed = new Parsed[n];
    final Map<String, List<Integer>> byName = new HashMap<>();
    for(int j = 0; j < n; j++) {
      out.normalized[j] = normalizeName(m.jointNames[j]);
      parsed[j] = parse(out.normalized[j]);
      auto[j] = classify(parsed[j]);
      byName.computeIfAbsent(out.normalized[j].toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(j);
    }
    for(final var e : byName.entrySet()) {
      if(e.getValue().size() > 1) {
        out.issues.add(new Issue("NAME_COLLISION", "Joints " + e.getValue().stream().map(i -> "\"" + m.jointNames[i] + "\"").toList() + " have the same name after removing exporter prefixes; they cannot be told apart.", e.getValue().get(0), true, false));
      }
    }

    // roots and the stray-root rule
    int hipsJoint = -1;
    for(int j = 0; j < n; j++) {
      if(auto[j].role() == HIPS && auto[j].rule() == Rule.NAME && auto[j].anchor()) {
        if(hipsJoint >= 0) {
          out.issues.add(new Issue("DUPLICATE_ROLE", "More than one joint is named Hips (\"" + m.jointNames[hipsJoint] + "\" and \"" + m.jointNames[j] + "\").", j, true, false));
        } else {
          hipsJoint = j;
        }
      }
    }
    final boolean[] stray = new boolean[n];
    if(hipsJoint < 0) {
      out.issues.add(new Issue("MISSING_ROLE", "No joint is named Hips (or Pelvis). The skeleton needs a Hips root.", -1, true, false));
    } else {
      if(m.parents[hipsJoint] >= 0) {
        out.issues.add(new Issue("HIPS_NOT_ROOT", "\"" + m.jointNames[hipsJoint] + "\" is not the root of the skeleton (it is under \"" + m.jointNames[m.parents[hipsJoint]] + "\"). The existing character rigs have Hips as the only root joint; this is not widened in this phase.", hipsJoint, true, false));
      }
      for(final int rj : m.roots) {
        if(rj == hipsJoint) {
          continue;
        }
        if(parsed[rj].side() < 0 && parsed[rj].base().equals("neutralbone")) {
          stray[rj] = true;
          out.parents[rj] = hipsJoint;
        } else {
          out.issues.add(new Issue("EXTRA_ROOT", "\"" + m.jointNames[rj] + "\" is a second root joint of the skeleton. Only the known stray root neutral_bone is understood; other extra roots are not supported.", rj, true, false));
        }
      }
    }

    // roles from names, rules, then user resolutions
    for(int j = 0; j < n; j++) {
      out.role[j] = -1;
      out.rule[j] = Rule.NONE;
      out.status[j] = Status.UNRESOLVED;
      if(stray[j]) {
        out.role[j] = HIPS;
        out.rule[j] = Rule.STRAY_ROOT;
        final boolean ok = res.confirmed.contains(strayKey(m.jointNames[j]));
        out.status[j] = ok ? Status.MAPPED : Status.NEEDS_CONFIRMATION;
        if(!ok) {
          out.issues.add(new Issue("STRAY_ROOT", "\"" + m.jointNames[j] + "\" is a second root joint. The accepted Meru, Haschel and Kongol rigs treat it as a child of Hips. Confirm to do the same.", j, false, true));
        }
        if(m.weightedVertices[j] > 0) {
          out.issues.add(new Issue("STRAY_ROOT_WEIGHTED", m.weightedVertices[j] + " vertices carry skin weight on \"" + m.jointNames[j] + "\". The accepted pipeline removed such stray vertices during preparation (stray_vertex_cleanup); this phase does not repair weights, so the next phase must decide what to do with them.", j, false, false));
        }
      } else if(auto[j].role() >= 0) {
        out.role[j] = auto[j].role();
        out.rule[j] = auto[j].rule();
        out.status[j] = Status.MAPPED;
      }
    }
    for(final var e : res.roles.entrySet()) {
      final int j = e.getKey();
      final int r = e.getValue();
      if(j < 0 || j >= n || r < 0 || r >= ROLES.length) {
        out.issues.add(new Issue("BAD_RESOLUTION", "The mapping table assigns role " + r + " to joint " + j + ", which does not exist.", -1, true, false));
        continue;
      }
      if(stray[j]) {
        continue;
      }
      out.role[j] = r;
      out.rule[j] = Rule.USER;
      out.status[j] = Status.MAPPED;
    }
    // unrecognised joints: weightless ones inherit, weighted ones need the user
    final int[] order = topological(out.parents);
    for(final int j : order) {
      if(out.role[j] >= 0) {
        continue;
      }
      final int p = out.parents[j];
      if(m.weightedVertices[j] == 0 && p >= 0 && out.role[p] >= 0) {
        out.role[j] = out.role[p];
        out.rule[j] = Rule.INHERIT_UNWEIGHTED;
        out.status[j] = Status.MAPPED;
      } else {
        out.issues.add(new Issue("UNMAPPED_JOINT", m.weightedVertices[j] > 0
          ? "\"" + m.jointNames[j] + "\" carries skin weight on " + m.weightedVertices[j] + " vertices but its name is not recognised. Choose which anatomical role it follows."
          : "\"" + m.jointNames[j] + "\" is not recognised and has no mapped parent to inherit from. Choose a role.", j, false, true));
      }
    }

    // anchors: exactly one joint per anatomical role by name (the torso needs at least one)
    final int[] anchorCount = new int[15];
    for(int j = 0; j < n; j++) {
      if(auto[j].anchor() && out.rule[j] == auto[j].rule() && out.role[j] == auto[j].role()) {
        anchorCount[out.role[j]]++;
        if(out.anchors[out.role[j]] < 0) {
          out.anchors[out.role[j]] = j;
        }
      }
    }
    for(int r = 0; r < 15; r++) {
      if(r == TORSO) {
        if(anchorCount[r] == 0) {
          out.issues.add(new Issue("MISSING_ROLE", "No spine joint was found (expected Spine, Spine1, Spine2 or Chest).", -1, true, false));
        }
      } else if(r == HIPS) {
        // handled above
      } else if(anchorCount[r] == 0) {
        out.issues.add(new Issue("MISSING_ROLE", "No joint was found for the role " + ROLES[r] + ". The existing rigs need all 15 anatomical roles (a missing limb or neck is not supported).", -1, true, false));
      } else if(anchorCount[r] > 1) {
        out.issues.add(new Issue("DUPLICATE_ROLE", "More than one joint is named like " + ROLES[r] + ". Remove or rename the duplicates in your 3D tool.", -1, true, false));
      }
    }

    // hierarchy and left/right consistency
    for(int j = 0; j < n; j++) {
      final int role = out.role[j];
      if(role < 0) {
        continue;
      }
      int a = out.parents[j];
      while(a >= 0 && out.role[a] == role) {
        a = out.parents[a];
      }
      final int want = expectedParentRole(role);
      if(a >= 0 && want >= 0 && out.role[a] >= 0 && out.role[a] != want) {
        out.issues.add(new Issue("HIERARCHY", "\"" + m.jointNames[j] + "\" (" + ROLES[role] + ") is under \"" + m.jointNames[a] + "\" (" + ROLES[out.role[a]] + "), but a " + ROLES[role] + " joint is expected under " + ROLES[want] + ".", j, true, false));
      } else if(a < 0 && want >= 0 && out.role[j] >= 0 && out.rule[j] != Rule.STRAY_ROOT && out.parents[j] < 0) {
        out.issues.add(new Issue("HIERARCHY", "\"" + m.jointNames[j] + "\" (" + ROLES[role] + ") is a root joint but should be under " + ROLES[want] + ".", j, true, false));
      }
      final int side = sideOfRole(role);
      if(side >= 0) {
        int s = out.parents[j];
        while(s >= 0 && sideOfRole(out.role[s]) < 0) {
          s = out.parents[s];
        }
        if(s >= 0 && sideOfRole(out.role[s]) != side) {
          out.issues.add(new Issue("LEFT_RIGHT_MIXED", "\"" + m.jointNames[j] + "\" is a " + (side == 0 ? "left" : "right") + " joint under the " + (side == 0 ? "right" : "left") + " joint \"" + m.jointNames[s] + "\".", j, true, false));
        }
      }
    }
    // names that disagree with the parsed side (a Left* name given a right role by the user, etc.) are the user's responsibility, but a USER override that moves a sided name to the other side is flagged
    for(int j = 0; j < n; j++) {
      if(out.rule[j] == Rule.USER && parsed[j].side() >= 0 && sideOfRole(out.role[j]) >= 0 && sideOfRole(out.role[j]) != parsed[j].side()) {
        out.issues.add(new Issue("LEFT_RIGHT_OVERRIDE", "\"" + m.jointNames[j] + "\" is named for the " + (parsed[j].side() == 0 ? "left" : "right") + " side but was assigned a " + (sideOfRole(out.role[j]) == 0 ? "left" : "right") + " role.", j, true, false));
      }
    }

    // rest pose, only when every role is present (otherwise the geometry means nothing)
    boolean haveAll = true;
    for(int r = 0; r < 15; r++) {
      haveAll &= out.anchors[r] >= 0;
    }
    if(haveAll) {
      out.restPose = restPose(m, out);
    }
    return out;
  }

  private static int[] topological(final int[] parents) {
    final int n = parents.length;
    final int[] order = new int[n];
    final boolean[] done = new boolean[n];
    int next = 0;
    int guard = 0;
    while(next < n && guard++ <= n) {
      for(int j = 0; j < n; j++) {
        if(!done[j] && (parents[j] < 0 || done[parents[j]])) {
          order[next++] = j;
          done[j] = true;
        }
      }
    }
    if(next < n) {
      for(int j = 0; j < n; j++) {
        if(!done[j]) {
          order[next++] = j;
        }
      }
    }
    return order;
  }

  // ---- rest pose -----------------------------------------------------------------------------------------------------------------------------------------------------------

  /** Thresholds (documented in the Phase 12B report): arms 20 to 110 degrees from straight down, legs within 45 degrees of down, arms within 15 degrees of each other. */
  static RestPose restPose(final StudioCharacterGlb.Model m, final Mapping map) {
    final RestPose rp = new RestPose();
    final double[][] p = m.pivots;
    final int hips = map.anchors[HIPS], neck = map.anchors[NECK];
    final double[] up = norm(sub(p[neck], p[hips]));
    rp.up = up;
    if(up == null) {
      map.issues.add(new Issue("REST_POSE", "The Neck and Hips joints are at the same position, so the rest pose has no up direction.", -1, true, false));
      return rp;
    }
    // head and feet on the right sides of the hips
    for(final int foot : new int[] {LEFT_FOOT, RIGHT_FOOT}) {
      if(dot(sub(p[hips], p[map.anchors[foot]]), up) <= 0) {
        map.issues.add(new Issue("REST_POSE", "The " + ROLES[foot] + " joint is not below the hips along the body's up direction (hips to neck). The rest pose is not upright.", map.anchors[foot], true, false));
      }
    }
    // body height along up
    double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
    for(int v = 0; v < m.vertexCount; v++) {
      final double h = m.positions[v * 3] * up[0] + m.positions[v * 3 + 1] * up[1] + m.positions[v * 3 + 2] * up[2];
      lo = Math.min(lo, h);
      hi = Math.max(hi, h);
    }
    rp.bodyHeight = hi - lo;
    // forward from the toes
    final double[] fwd = new double[3];
    int toes = 0;
    for(int j = 0; j < m.jointCount; j++) {
      if(map.rule[j] == Rule.TOE && map.parents[j] >= 0 && map.role[map.parents[j]] == map.role[j] && (map.role[j] == LEFT_FOOT || map.role[j] == RIGHT_FOOT) && map.parents[j] == map.anchors[map.role[j]]) {
        final double[] d = sub(p[j], p[map.parents[j]]);
        final double h = dot(d, up);
        for(int c = 0; c < 3; c++) {
          fwd[c] += d[c] - up[c] * h;
        }
        toes++;
      }
    }
    final double[] f = toes > 0 ? norm(fwd) : null;
    rp.forward = f;
    if(f != null) {
      rp.left = cross(up, f);
    }
    // sided pairs: left minus right must point the same way for every pair
    final int[][] pairs = {{LEFT_UPLEG, RIGHT_UPLEG}, {LEFT_ARM, RIGHT_ARM}, {LEFT_HAND, RIGHT_HAND}, {LEFT_FOOT, RIGHT_FOOT}};
    final double[] lateral = new double[3];
    final double[][] diffs = new double[pairs.length][];
    for(int i = 0; i < pairs.length; i++) {
      final double[] d = sub(p[map.anchors[pairs[i][0]]], p[map.anchors[pairs[i][1]]]);
      final double h = dot(d, up);
      for(int c = 0; c < 3; c++) {
        d[c] -= up[c] * h;
      }
      diffs[i] = d;
      for(int c = 0; c < 3; c++) {
        lateral[c] += d[c];
      }
    }
    final double[] lat = norm(lateral);
    rp.lateral = lat;
    if(lat == null) {
      map.issues.add(new Issue("REST_POSE", "The left and right joints are at the same positions, so the rest pose has no left/right direction.", -1, true, false));
    } else {
      for(int i = 0; i < pairs.length; i++) {
        final double len = Math.sqrt(dot(diffs[i], diffs[i]));
        if(len > 1e-6 && dot(diffs[i], lat) / len < 0.5) {
          map.issues.add(new Issue("LEFT_RIGHT_GEOMETRY", "The " + ROLES[pairs[i][0]] + " and " + ROLES[pairs[i][1]] + " joints are not on opposite sides like the other limbs. The names and the rest-pose positions disagree.", map.anchors[pairs[i][0]], true, false));
        }
      }
      if(rp.left != null) {
        rp.sidesVerifiedAgainstFacing = true;
        if(dot(lat, rp.left) < 0.5) {
          map.issues.add(new Issue("LEFT_RIGHT_SWAPPED", "The joints named Left are on the character's right (judged from the way the toes point). The left/right names are swapped relative to the body; rename them in your 3D tool. This is not corrected silently.", -1, true, false));
        }
      }
    }
    // arms and legs
    final double[] down = {-up[0], -up[1], -up[2]};
    rp.leftArmAngle = angle(sub(p[map.anchors[LEFT_HAND]], p[map.anchors[LEFT_ARM]]), down);
    rp.rightArmAngle = angle(sub(p[map.anchors[RIGHT_HAND]], p[map.anchors[RIGHT_ARM]]), down);
    rp.leftLegAngle = angle(sub(p[map.anchors[LEFT_FOOT]], p[map.anchors[LEFT_UPLEG]]), down);
    rp.rightLegAngle = angle(sub(p[map.anchors[RIGHT_FOOT]], p[map.anchors[RIGHT_UPLEG]]), down);
    final double la = rp.leftArmAngle, ra = rp.rightArmAngle;
    final boolean armsOk = la >= 20 && la <= 110 && ra >= 20 && ra <= 110 && Math.abs(la - ra) <= 15;
    final double avg = (la + ra) / 2;
    rp.poseClass = !armsOk ? "other" : avg >= 75 ? "T-pose" : "A-pose";
    if(!armsOk) {
      map.issues.add(new Issue("REST_POSE_NOT_NEUTRAL", String.format(Locale.ROOT, "The rest pose is not a neutral A-pose or T-pose: the arms are %.0f and %.0f degrees from straight down (accepted: 20 to 110, within 15 of each other). Re-export the model in its A-pose or T-pose.", la, ra), -1, true, false));
    }
    if(rp.leftLegAngle > 45 || rp.rightLegAngle > 45) {
      map.issues.add(new Issue("REST_POSE_NOT_NEUTRAL", String.format(Locale.ROOT, "The legs are %.0f and %.0f degrees from straight down; the model is crouched or kneeling (accepted: up to 45).", rp.leftLegAngle, rp.rightLegAngle), -1, true, false));
    }
    rp.armLengthRatio = ratio(chain(p, map.anchors[LEFT_ARM], map.anchors[LEFT_FOREARM], map.anchors[LEFT_HAND]), chain(p, map.anchors[RIGHT_ARM], map.anchors[RIGHT_FOREARM], map.anchors[RIGHT_HAND]));
    rp.legLengthRatio = ratio(chain(p, map.anchors[LEFT_UPLEG], map.anchors[LEFT_LEG], map.anchors[LEFT_FOOT]), chain(p, map.anchors[RIGHT_UPLEG], map.anchors[RIGHT_LEG], map.anchors[RIGHT_FOOT]));
    if(rp.armLengthRatio < 0.9 || rp.armLengthRatio > 1.1 || rp.legLengthRatio < 0.9 || rp.legLengthRatio > 1.1) {
      map.issues.add(new Issue("ASYMMETRIC_LIMBS", String.format(Locale.ROOT, "Left and right limb lengths differ by more than 10 percent (arms %.2f, legs %.2f).", rp.armLengthRatio, rp.legLengthRatio), -1, false, false));
    }
    if(!rp.sidesVerifiedAgainstFacing) {
      map.issues.add(new Issue("FACING_UNVERIFIED", "No toe joints were found, so which side is the character's left could be checked only against the other limbs, not against the way the character faces.", -1, false, false));
    }
    return rp;
  }

  private static double chain(final double[][] p, final int a, final int b, final int c) {
    return Math.sqrt(dot(sub(p[b], p[a]), sub(p[b], p[a]))) + Math.sqrt(dot(sub(p[c], p[b]), sub(p[c], p[b])));
  }

  private static double ratio(final double a, final double b) {
    return b < 1e-9 ? 0 : a / b;
  }

  private static double[] sub(final double[] a, final double[] b) {
    return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
  }

  private static double dot(final double[] a, final double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  private static double[] cross(final double[] a, final double[] b) {
    return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
  }

  private static double[] norm(final double[] v) {
    final double l = Math.sqrt(dot(v, v));
    return l < 1e-9 ? null : new double[] {v[0] / l, v[1] / l, v[2] / l};
  }

  private static double angle(final double[] a, final double[] b) {
    final double[] na = norm(a), nb = norm(b);
    if(na == null || nb == null) {
      return 180;
    }
    return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, dot(na, nb)))));
  }
}
