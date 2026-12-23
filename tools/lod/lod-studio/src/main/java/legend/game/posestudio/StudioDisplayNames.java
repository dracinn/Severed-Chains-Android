package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Words people read for things that are stored under technical names. Display only: nothing here is written to a file, and the
 * technical identity stays available next to every readable name.
 */
final class StudioDisplayNames {
  private StudioDisplayNames() { }

  /** The product name of a stored skin-weight mode ({@code OFF}, {@code ON} or {@code OPTIMIZER}). */
  static String weightMode(final String repairMode) {
    return switch(repairMode == null ? "" : repairMode) {
      case "ON" -> "Conservative Repair";
      case "OPTIMIZER" -> "Advanced Optimization";
      default -> "Original Weights";
    };
  }

  /** "Dart" from a native profile name such as "Dart · Normal form · Battle" or "Dart (Field)". */
  static String characterName(final String profileName) {
    return profileName == null ? "the original character" : profileName.split("[·(]", 2)[0].strip();
  }

  /** "My Model · Battle · Original Weights · build 1 · no corrections", from the package's own manifest. */
  static String packageLabel(final Path packageDir) {
    try {
      final JsonObject root = JsonParser.parseString(Files.readString(packageDir.resolve("package.json"), StandardCharsets.UTF_8)).getAsJsonObject();
      final JsonObject identity = root.getAsJsonObject("identity");
      final String domain = root.getAsJsonObject("replaces").get("domain").getAsString();
      final int corrections = root.has("corrections") ? root.getAsJsonArray("corrections").size() : 0;
      return identity.get("display_name").getAsString()
        + " · " + (domain.equalsIgnoreCase("field") ? "Field" : "Battle")
        + " · " + weightMode(root.getAsJsonObject("calibration").get("torn_skin_repair_mode").getAsString())
        + " · build " + identity.get("iteration").getAsInt()
        + " · " + (corrections == 0 ? "no corrections" : corrections == 1 ? "1 correction" : corrections + " corrections");
    } catch(final IOException | RuntimeException e) {
      return String.valueOf(packageDir.getFileName());
    }
  }

  /** A saved imported character in the "Open Imported Character" list: name, where it is used, when it was saved, and its folder. */
  static String intakeLabel(final Path intakeDir) {
    final String folder = String.valueOf(intakeDir.getFileName());
    try {
      final var intake = StudioCharacterIntake.open(intakeDir);
      final var profile = StudioNativeProfiles.byId(intake.profileId);
      final String target = profile == null ? intake.profileId
        : characterName(profile.displayName()) + " " + (StudioNativeProfiles.domain(profile).equalsIgnoreCase("field") ? "Field" : "Battle");
      final String saved = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
        .format(Files.getLastModifiedTime(intakeDir.resolve("import.json")).toInstant());
      return intake.displayName + " — " + target + " — saved " + saved + "  [" + folder + "]";
    } catch(final IOException | RuntimeException e) {
      return folder;
    }
  }
}
