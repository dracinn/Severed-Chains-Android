package legend.game.posestudio;

import com.google.gson.JsonObject;
import legend.game.combat.hd.UserBattleReplacement;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The saved correction exports of one imported Dart character, each checked by the same validator a package build uses. */
final class StudioCorrectionList {
  private static final String SUFFIX = ".animcorr.json";

  /**
   * One export. {@code problem} is null when it is compatible; then {@code correction} and {@code animation} are set.
   * {@code rejected} marks a file or folder refused for what it is on disk, so its content was never read.
   */
  record Row(Path file, StudioCharacterPackage.Correction correction, StudioNativeClips.ClipSpec animation, String problem, boolean rejected) {
    boolean compatible() {
      return this.problem == null;
    }

    String describe(final boolean field) {
      final String domain = field ? "Field" : "Battle";
      final String filename = this.file.getFileName().toString();
      if(!this.compatible()) {
        return filename + "\n" + domain + (this.rejected ? " · Rejected: " : " · Not compatible: ") + this.problem;
      }
      final var doc = this.correction.document();
      final String fingerprint = StudioCharacterProfile.str(doc, "keyframe_fingerprint");
      final StringBuilder identity = new StringBuilder(domain);
      if(!this.animation.formId().isEmpty()) {
        identity.append(" · ").append(this.animation.formId()).append(" model");
      }
      if(this.animation.slot() >= 0) {
        identity.append(" · slot ").append(this.animation.slot());
      }
      identity.append(" · ").append(fingerprint, 0, Math.min(12, fingerprint.length()));
      return this.animation.label() + "\n" + identity + " · Compatible\n" + filename;
    }
  }

  /** {@code others} counts exports for other models or the other domain, which are not listed. */
  record Scan(List<Row> rows, int others) { }

  private StudioCorrectionList() { }

  /** Fixed order for display and for the package, independent of the order files were picked in. */
  static List<Path> ordered(final Collection<Path> files) {
    final Set<Path> unique = new LinkedHashSet<>();
    for(final Path file : files) {
      unique.add(file.toAbsolutePath().normalize());
    }
    return unique.stream().sorted(Comparator.<Path, String>comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)).thenComparing(Path::toString)).toList();
  }

  /** Looks in the corrections folder and its character folders; {@code chosen} files are always listed. */
  static Scan scan(final Path correctionsDir, final Collection<Path> chosen, final Path intakeDir, final Path gameFiles, final boolean field) throws IOException {
    final var intake = StudioCharacterIntake.open(intakeDir);
    final Set<Path> picked = new LinkedHashSet<>(ordered(chosen));
    final Set<Path> found = new LinkedHashSet<>(picked);
    final Set<Path> refusedFolders = new LinkedHashSet<>();
    if(correctionsDir != null && Files.exists(correctionsDir, LinkOption.NOFOLLOW_LINKS)) {
      final Path top = correctionsDir.toAbsolutePath().normalize();
      for(final Path folder : list(top, found, refusedFolders)) {
        list(folder, found, refusedFolders);
      }
    }
    found.addAll(refusedFolders);
    final List<Row> rows = new ArrayList<>();
    int others = 0;
    for(final Path file : ordered(found)) {
      if(refusedFolders.contains(file)) {
        rows.add(new Row(file, null, null, "link or redirected folder, not searched", true));
        continue;
      }
      try {
        final var match = StudioCharacterPackage.matchSavedCorrection(intakeDir, gameFiles, file, field);
        rows.add(new Row(file, match.correction(), match.animation(), null, false));
      } catch(final StudioCharacterPackage.RejectedFile e) {
        rows.add(new Row(file, null, null, e.getMessage(), true));
      } catch(final IOException | RuntimeException e) {
        if(picked.contains(file) || belongsHere(file, intake, field)) {
          rows.add(new Row(file, null, null, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), false));
        } else {
          others++;
        }
      }
    }
    return new Scan(List.copyOf(rows), others);
  }

  /**
   * Adds the exports directly in an ordinary folder and returns its subfolders. A folder that is a link or otherwise
   * redirected is recorded and not listed. A plain file where a folder was expected holds nothing.
   */
  private static List<Path> list(final Path folder, final Set<Path> exports, final Set<Path> refused) throws IOException {
    try {
      UserBattleReplacement.requirePlain(folder, true);
    } catch(final IOException notPlain) {
      refused.add(folder);
      return List.of();
    }
    final List<Path> folders = new ArrayList<>();
    try(var entries = Files.newDirectoryStream(folder)) {
      for(final Path entry : entries) {
        if(entry.getFileName().toString().endsWith(SUFFIX)) {
          exports.add(entry);
        } else {
          final var attributes = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
          if(!attributes.isRegularFile()) {
            folders.add(entry);   // checked before it is listed: a junction reads as neither file nor folder here
          }
        }
      }
    }
    return folders;
  }

  /** Whether a rejected export was meant for this model and domain, so that its reason is worth showing. */
  private static boolean belongsHere(final Path file, final StudioCharacterIntake.Intake intake, final boolean field) {
    final boolean ownFolder = file.getParent() != null && intake.id.equals(String.valueOf(file.getParent().getFileName()));
    try {
      final JsonObject doc = StudioCharacterPackage.readCorrection(file);
      return (ownFolder || intake.sourceSha256.equals(StudioCharacterProfile.str(doc, "source_sha256")))
        && (field ? "field" : "battle").equalsIgnoreCase(StudioCharacterProfile.str(doc, "domain"));
    } catch(final IOException | RuntimeException unreadable) {
      return ownFolder;
    }
  }

  /** Picks that cannot go in one package together. Nothing is chosen for the user. */
  static List<String> conflicts(final List<StudioCharacterPackage.Correction> selected) {
    final List<String> out = new ArrayList<>();
    for(int i = 0; i < selected.size(); i++) {
      for(int j = i + 1; j < selected.size(); j++) {
        final var a = selected.get(i);
        final var b = selected.get(j);
        if(a.name().equalsIgnoreCase(b.name())) {
          out.add("Two selected files are named " + a.name() + SUFFIX + ". Keep one.");
        } else if(overlap(a.document(), b.document())) {
          out.add("These correct the same animation: " + a.name() + SUFFIX + " and " + b.name() + SUFFIX + ". Keep one.");
        }
      }
    }
    return out;
  }

  /** Whether the game could apply either document to the same drawn animation (it takes the first match). */
  private static boolean overlap(final JsonObject a, final JsonObject b) {
    if(!StudioCharacterProfile.str(a, "keyframe_fingerprint").equals(StudioCharacterProfile.str(b, "keyframe_fingerprint"))) {
      return false;
    }
    if(!"field".equalsIgnoreCase(StudioCharacterProfile.str(a, "domain"))) {
      return true;
    }
    // A field correction applies to the model forms it names; without any, to the standing and sword models.
    final Set<String> formsA = forms(a);
    final Set<String> formsB = forms(b);
    final boolean unscoped = formsA.isEmpty() && formsB.isEmpty();
    final Set<String> effectiveA = formsA.isEmpty() ? Set.of("standing", "sword") : formsA;
    final Set<String> effectiveB = formsB.isEmpty() ? Set.of("standing", "sword") : formsB;
    return effectiveA.stream().anyMatch(effectiveB::contains)
      && samePlace(a, b, "cut") && samePlace(a, b, "scene") && (!unscoped || samePlace(a, b, "slot"));
  }

  private static Set<String> forms(final JsonObject doc) {
    final Set<String> out = new LinkedHashSet<>();
    if(doc.has("activation") && doc.getAsJsonObject("activation").has("forms")) {
      doc.getAsJsonObject("activation").getAsJsonArray("forms").forEach(f -> out.add(f.getAsString()));
    }
    return out;
  }

  /** An unset place means everywhere. */
  private static boolean samePlace(final JsonObject a, final JsonObject b, final String key) {
    final JsonObject first = a.has("activation") ? a.getAsJsonObject("activation") : new JsonObject();
    final JsonObject second = b.has("activation") ? b.getAsJsonObject("activation") : new JsonObject();
    return !first.has(key) || !second.has(key) || first.get(key).equals(second.get(key));
  }
}
