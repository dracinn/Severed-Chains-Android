package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Phase 9.1: contextual help. Topics have stable identifiers (the manual's headings carry the same ids as {@code {#id}} suffixes); each topic has a short built-in explanation, so help still works when the
 * manual is not found, and a pointer into the user manual. The manual itself is not copied or rewritten here: the existing manuals stay the source of truth.
 */
public final class StudioHelp {
  public record Topic(String id, String title, String body) { }

  private static final Map<String, Topic> TOPICS = new LinkedHashMap<>();
  // Academy v25 tools/check_release.py defines the Help contract. Keep legacy
  // bookmarks as written so the Academy can reveal the original disclosure.
  private static final Set<String> ACADEMY_ALIASES = Set.of("inspectors", "transport", "synthetic-review", "synthetic-status");

  private static void add(final String id, final String title, final String body) {
    TOPICS.put(id, new Topic(id, title, body));
  }

  static {
    add("getting-started", "Getting started", "Click a body part in the list or in the 3D view, then rotate it with the sliders or the rings. Use 'What do you want to fix?' to be led through a common job. Ctrl+Z undoes anything. Your work is autosaved; press Ctrl+S to save.");
    add("experience-modes", "Beginner, Intermediate and Advanced", "The View box changes which controls and previews you see. Studio keeps your keys, undo history and blend settings when you change views. Advanced shows everything with its technical names.");
    add("rotate-joints", "Rotate joints", "Pick a body part, then drag the coloured rings in the 3D view or use the X (bend), Y (twist) and Z (bend) sliders. 'Anatomical limits' stops impossible bends; 'Mirror' copies the change to the other side.");
    add("hands-feet", "Move hands and feet", "Choose 'Move hands and feet' in the top bar, pick an arm or leg, then drag the arrows on the hand or foot. The elbow or knee bends automatically. A warning appears when the target is out of reach.");
    add("weapon", "Position the weapon", "Select the weapon, then drag its arrows and rings, or snap it to a hand. If the character holds it with two hands, open the grip section (Intermediate) so both hands follow the weapon.");
    add("contacts", "Plant a foot or anchor a hand", "Press Plant Foot or Anchor Hand while the foot or hand is where it should stay. Then move the character or bend the body: the planted foot stays put and the knee bends. If it cannot reach, it is marked in orange and the leg is never stretched and the character is never moved. Release lets it move again. This is an editing aid only: the game is not told about it and nothing detects the ground. A hand that a two-hand weapon grip holds cannot be anchored.");
    add("apply-contacts", "Apply contacts to keys", "Keys > Apply Contacts to Keyframes writes the planted feet and anchored hands into your animation as ordinary corrections, on the keys you selected or across the playback range (which adds keys where there are none). You see how many keys will change before you confirm. Only the joints of the held limbs are written; the character's position, the weapon and every other joint are untouched. Keys whose contact cannot be reached are left unchanged. Undo restores everything.");
    add("live-game", "Live Game contributor lesson", "Connect to the contributor game and select a deployed character. Connecting never changes the game. Live Observation follows prepared playback. Edit This Animation opens a timeline while keeping your work safe. Preview temporarily replaces the active correction for a matching animation. Restore returns to the game's active baseline. Export for the Game writes a correction that ordinary Play HD can load on restart.");
    add("move-character", "Move the entire character", "Use the Up/down, Left/right and Forward/back sliders while nothing but the character is selected. For animations, choose the scope 'Move entire character' so a key changes nothing else.");
    add("timeline", "Playing and correcting an animation", "Play with the Space bar. Step to a frame, change the pose, then press 'Add correction' (K) to make a key. In Beginner, compare with Original and My Edits. Changing the pose in Original switches to My Edits and keeps the change. 'Back to original here' clears the correction at this frame.");
    add("scopes", "What a correction changes", "The scope decides which parts a key saves: only the joints you move, a whole body part, the whole body, only the weapon, or the entire character's position. The line under the scope always names what will change. Nothing else is altered.");
    add("keyframes", "Working with several keyframes", "Click a key to select it, Ctrl+click to add or remove, Shift+click for a range. The Keys menu copies, pastes, duplicates, moves and deletes them, and adjusts a joint across all of them. Every action is one undo step and never overwrites another key.");
    add("blend", "Fading a correction in and out", "Open Blending in Intermediate or Advanced. Fade ranges set where corrections enter and leave. Strength sets how much of the correction is applied. Hold pose keeps each key until the next one. Choose Blended to preview the saved settings. Beginner keeps those settings for export.");
    add("grips", "Weapon grips", "Capture where each hand holds the weapon, then choose which one drives the other. 'Save grip adjustments to keyframes' turns the result into ordinary keys for the chosen frames.");
    add("saving", "Saving", "Save (Ctrl+S) rewrites the project's current file; it is available once the project has a file. Save As (Ctrl+Shift+S) writes a new file and continues in it, and asks before replacing one. Saving keeps your editable work; Export for the Game writes the file the game reads. Autosave keeps a recovery copy.");
    add("compare", "Compare a pose with its reference", "In Beginner, Original shows the loaded animation and My Edits shows your full correction. To preview a project's saved strength and fades, switch to Intermediate and choose Blended. Advanced also offers Baseline only, Corrected and Blended.");
    add("technical", "Technical details", "Advanced mode shows the skeleton hierarchy, attachment modes, timing and identity details, and the battle clip tools. Technical names are kept in tooltips in the other modes.");
    add("character-library", "Character Library", "Use the Character Library to choose a character or a prepared animation.");
    add("imported-character-authoring", "Author with an imported character", "Select the Imported Character tab to choose animations and work on a Studio project.");
    add("retained-frame-draft", "Retained frame drafts", "Return to the draft to keep editing its frame, or discard it when you no longer need it.");
    add("fade-controls", "Fade controls", "Use the fade range controls to blend a correction in and out.");
    add("custom-weapon-placement", "Custom weapon placement", "Choose the weapon's shaft direction and adjust its placement before saving.");
    add("eligible-for-review", "Eligible for review", "Use the Coverage filter to find entries whose evidence is eligible for review.");
    add("open-full-manual", "Using Studio Help", "Use contextual Help or F1 for the part of the editor you are using.");
  }

  private StudioHelp() { }

  public static Map<String, Topic> topics() {
    return TOPICS;
  }

  public static Topic topic(final String id) {
    final Topic t = TOPICS.get(id);
    return t != null ? t : TOPICS.get("getting-started");
  }

  static Path academyEntry() {
    return Path.of(System.getProperty("posestudio.home", ".")).toAbsolutePath().normalize().resolve("academy/index.html");
  }

  static Path prepareLiveContributorLesson(final Path helpDirectory) throws IOException {
    final Path lesson = Files.createDirectories(helpDirectory).resolve("live-game-contributor-m3-4b2.html");
    try(final var body = StudioHelp.class.getResourceAsStream("/hdposestudio/live-game-contributor.html")) {
      if(body == null) {
        throw new IOException("The bundled Live Game lesson is missing.");
      }
      Files.copy(body, lesson, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    return lesson;
  }

  static URI academyUri(final Path entry, final String id) {
    final String page = entry.toUri().toASCIIString();
    if(id == null) {
      return URI.create(page);
    }
    final String anchor = TOPICS.containsKey(id) || ACADEMY_ALIASES.contains(id) ? id : "getting-started";
    return URI.create(page + '#' + anchor);
  }

  static synchronized void openAcademy(final Path entry, final URI destination) throws IOException {
    final String anchor = destination.getFragment();
    if(anchor == null) {
      Desktop.getDesktop().open(entry.toFile());
      return;
    }
    // Windows ShellExecute interprets a fragment as part of a local filename.
    // Open an ordinary HTML file and let its browser resolve the relative link.
    final Path links = Files.createDirectories(entry.getParent().resolve("../state/help").normalize());
    final Path link = links.resolve(anchor + ".html");
    final String target = "../../academy/index.html#" + anchor;
    Files.writeString(link, "<!doctype html><html lang=\"en\"><meta charset=\"utf-8\">"
      + "<title>Opening Academy Help</title><meta http-equiv=\"refresh\" content=\"0; url=" + target + "\">"
      + "<p><a href=\"" + target + "\">Open Academy Help</a></p></html>");
    Desktop.getDesktop().open(link.toFile());
  }

  /**
   * The user manual: {@code -Dposestudio.manual=<file>}, then the {@code HD_POSE_STUDIO_MANUAL} variable, then {@code manual_path} in the preference file, then the manual folders of this workspace found by
   * walking up from {@code start}. Returns null when none exists (the built-in topic text is shown instead).
   */
  private static boolean isObsoleteReleaseNote(final Path p) {
    final String norm = p.toAbsolutePath().normalize().toString().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
    return norm.endsWith("/hd-pose-studio-manual-13-1/readme.md");
  }

  public static Path manualPath(final Path start) {
    final String prop = System.getProperty("posestudio.manual");
    final Path configured = readableManual(prop);
    if(configured != null) {
      return configured;
    }
    final Path env = readableManual(System.getenv("HD_POSE_STUDIO_MANUAL"));
    if(env != null) {
      return env;
    }
    try {
      final Path prefs = ExperienceMode.prefsPath();
      if(Files.exists(prefs)) {
        final JsonObject o = JsonParser.parseString(Files.readString(prefs)).getAsJsonObject();
        if(o.has("manual_path")) {
          final Path mp = Path.of(o.get("manual_path").getAsString());
          if(Files.isRegularFile(mp) && !isObsoleteReleaseNote(mp)) {
            return mp;
          }
        }
      }
    } catch(final Exception ignored) {
      // fall through to the search
    }
    final String home = System.getProperty("posestudio.home");
    if(home != null) {
      final Path bundled = readableManual(Path.of(home, "docs", "USER_MANUAL.md").toString());
      if(bundled != null) {
        return bundled;
      }
    }
    Path p = start == null ? null : start.toAbsolutePath();
    while(p != null) {
      for(final String rel : new String[] {"docs/hd-pose-studio-manual-9-1/USER_MANUAL.md", "docs/hd-pose-studio-manual-9/USER_MANUAL_PHASE9.md", "docs/hd-pose-studio-manual-8-1g/USER_MANUAL.md"}) {
        final Path c = p.resolve(rel);
        if(Files.isRegularFile(c)) {
          return c;
        }
      }
      p = p.getParent();
    }
    return null;
  }

  private static Path readableManual(final String value) {
    if(value != null && !value.isBlank()) {
      try {
        final Path path = Path.of(value);
        if(Files.isRegularFile(path) && Files.isReadable(path) && !isObsoleteReleaseNote(path)) {
          return path;
        }
      } catch(final IllegalArgumentException | SecurityException ignored) {
        // Continue to the next configured or bundled fallback.
      }
    }
    return null;
  }
}
