package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Phase 9.1: the interface experience level. One shared editor: the mode only decides which controls are shown and which words are used. It never touches the pose, the animation, the corrective keys,
 * the undo history, the weapon constraints or any authoring setting, and it is stored in a small preference file of its own (never in a project, pose or correction file).
 */
public enum ExperienceMode {
  BEGINNER("Beginner", "Simple: pick a body part, rotate joints, move hands and feet, position the weapon, play an animation, add or remove a correction, compare with the original, save."),
  INTERMEDIATE("Intermediate", "Everything for animation corrections: all rotate/move controls, weapon grips, selecting several keyframes, copy/move/duplicate, correction scopes, blend ranges, joint adjustments across keyframes."),
  ADVANCED("Advanced", "The complete toolset with technical names: skeleton hierarchy, precise transforms, attachment modes, diagnostics, constraints and timing details.");

  public final String label;
  public final String description;

  ExperienceMode(final String label, final String description) {
    this.label = label;
    this.description = description;
  }

  @Override
  public String toString() {
    return this.label;
  }

  public boolean atLeast(final ExperienceMode other) {
    return this.ordinal() >= other.ordinal();
  }

  /** What a new user gets. */
  public static ExperienceMode defaultMode() {
    return BEGINNER;
  }

  /** The words for the correction scopes. Technical wording is kept in Advanced; the persisted names ({@code Scope.name()}) never change. */
  public String scopeLabel(final StudioCorrectionLayer.Scope scope) {
    if(this == ADVANCED) {
      return scope.label;
    }
    return switch(scope) {
      case SELECTED_JOINTS -> "Only the joints I move";
      case SELECTED_REGION -> "A whole body part";
      case FULL_BODY -> "The whole body pose";
      case WEAPON_ONLY -> "Only the weapon";
      case BODY_AND_WEAPON -> "Body and weapon";
      case ROOT_TRANSLATION_ONLY -> "Move entire character";
    };
  }

  /** One sentence naming exactly what a key saved under this scope will contain (shown next to the scope so no channel is activated silently). */
  public static String scopeEffect(final StudioCorrectionLayer.Scope scope, final BodyRegion region, final String selectedJoint) {
    return switch(scope) {
      case SELECTED_JOINTS -> "A key changes only the joint you are editing" + (selectedJoint != null ? " (" + selectedJoint + ")" : "") + " and any other joint you moved. Weapon and character position stay as in the original.";
      case SELECTED_REGION -> region == BodyRegion.WEAPON_POS || region == BodyRegion.WEAPON_ROT
        ? "A key changes only the weapon (" + region.label.toLowerCase() + "). The body stays as in the original."
        : "A key changes every joint of: " + region.label + (region == BodyRegion.HIPS_ROOT ? " and the character position" : "") + ". Nothing else changes.";
      case FULL_BODY -> "A key changes every joint and the character position. The weapon stays as in the original.";
      case WEAPON_ONLY -> "A key changes only the weapon position and rotation. The body stays as in the original.";
      case BODY_AND_WEAPON -> "A key changes every joint, the character position and the weapon.";
      case ROOT_TRANSLATION_ONLY -> "A key moves the entire character only. No joint and no weapon change.";
    };
  }

  // ---- preference file (separate from projects and from the layout file)

  /** {@code -Dposestudio.experiencePrefs=<file>} overrides the location (tests; {@code {pid}} expands to the JVM pid); default {@code ~/.hd-pose-studio/experience.json}. */
  public static Path prefsPath() {
    final String o = System.getProperty("posestudio.experiencePrefs");
    return o != null && !o.isBlank()
      ? Path.of(o.replace("{pid}", String.valueOf(ProcessHandle.current().pid())))
      : Path.of(System.getProperty("user.home"), ".hd-pose-studio", "experience.json");
  }

  public static ExperienceMode load() {
    final String forced = System.getProperty("posestudio.mode");
    if(forced != null && !forced.isBlank()) {
      try {
        return ExperienceMode.valueOf(forced.trim().toUpperCase(java.util.Locale.ROOT));
      } catch(final IllegalArgumentException ignored) {
        // fall through to the saved preference
      }
    }
    return load(prefsPath());
  }

  public static ExperienceMode load(final Path file) {
    try {
      if(file != null && Files.exists(file)) {
        final JsonObject o = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        if(o.has("mode")) {
          return ExperienceMode.valueOf(o.get("mode").getAsString().toUpperCase(java.util.Locale.ROOT));
        }
      }
    } catch(final Exception ignored) {
      // unreadable or unknown value: fall back to the default
    }
    return defaultMode();
  }

  public static void save(final ExperienceMode mode) {
    save(mode, prefsPath());
  }

  public static void save(final ExperienceMode mode, final Path file) {
    try {
      Files.createDirectories(file.toAbsolutePath().getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("version", 1);
      o.addProperty("mode", mode.name());
      // keep a configured manual path if there is one
      if(Files.exists(file)) {
        try {
          final JsonObject old = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
          if(old.has("manual_path")) {
            o.add("manual_path", old.get("manual_path"));
          }
        } catch(final Exception ignored) {
          // overwritten below
        }
      }
      Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(o), StandardCharsets.UTF_8);
    } catch(final Exception ignored) {
      // a preference: never fail an edit because it could not be saved
    }
  }
}
