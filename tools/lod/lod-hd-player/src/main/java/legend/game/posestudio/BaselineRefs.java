package legend.game.posestudio;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Phase 8.1F.3C.3: the native and production baseline files a project was authored against ({@code baseline_refs} block of an {@code .animproj.json}). The project still embeds the active baseline clip,
 * so it loads without these files; the references only let the Native / Production selector find the sibling file again after Load Project. A reference is used only after the file's clip identity
 * (native fingerprint, clip sha, key count) matches the embedded clip, so a missing, moved, replaced or incompatible file is ignored with a stated reason, never trusted.
 */
public final class BaselineRefs {
  public final String active;            // "native" | "production"
  public final String nativeFile;        // absolute path, may be empty
  public final String productionFile;    // absolute path, may be empty
  public final String nativeSha;         // file sha256 at save time, may be empty
  public final String productionSha;

  public record Resolution(Path clipFile, List<String> notes) { }

  public BaselineRefs(final String active, final String nativeFile, final String productionFile, final String nativeSha, final String productionSha) {
    this.active = active;
    this.nativeFile = nativeFile == null ? "" : nativeFile;
    this.productionFile = productionFile == null ? "" : productionFile;
    this.nativeSha = nativeSha == null ? "" : nativeSha;
    this.productionSha = productionSha == null ? "" : productionSha;
  }

  /** References for a clip loaded from {@code clipFile} (either baseline file; the sibling is included only if it exists). Null when the clip has no file. */
  public static BaselineRefs of(final StudioClip clip, final Path clipFile) {
    if(clip == null || clipFile == null) {
      return null;
    }
    final boolean production = clip.isProduction();
    final Path sibling = ProductionBaseline.siblingFile(clipFile);
    final Path nat = production ? sibling : clipFile, prod = production ? clipFile : sibling;
    return new BaselineRefs(production ? "production" : "native", describe(nat), describe(prod), shaOf(nat), shaOf(prod));
  }

  private static String describe(final Path p) {
    return p != null && Files.isRegularFile(p) ? p.toAbsolutePath().normalize().toString() : "";
  }

  private static String shaOf(final Path p) {
    try {
      return p != null && Files.isRegularFile(p) ? ProductionBaseline.sha256(Files.readAllBytes(p)) : "";
    } catch(final IOException e) {
      return "";
    }
  }

  public JsonObject toJson() {
    final JsonObject o = new JsonObject();
    o.addProperty("active", this.active);
    o.addProperty("native_file", this.nativeFile);
    o.addProperty("production_file", this.productionFile);
    o.addProperty("native_file_sha256", this.nativeSha);
    o.addProperty("production_file_sha256", this.productionSha);
    return o;
  }

  public static BaselineRefs fromJson(final JsonObject o) {
    if(o == null) {
      return null;
    }
    return new BaselineRefs(str(o, "active"), str(o, "native_file"), str(o, "production_file"), str(o, "native_file_sha256"), str(o, "production_file_sha256"));
  }

  private static String str(final JsonObject o, final String k) {
    return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
  }

  /**
   * Finds the file the loaded {@code clip} (the project's embedded active baseline) came from, so the selector can reach its sibling. Candidates: the recorded file for the active baseline, then the same
   * file name next to the project file. A candidate is accepted only if it parses, has the clip's native identity and the right baseline kind, and (for production) passes
   * {@link ProductionBaseline#validate}. The result's clipFile is null when none qualifies; the project and its authored keys are unaffected either way.
   */
  public static Resolution resolve(final StudioRig rig, final StudioWeapon weapon, final StudioClip clip, final BaselineRefs refs, final Path projectFile) {
    return resolve(rig, weapon, clip, refs, projectFile, null);
  }

  /** Resolves private path strings as filename hints within the supplied library and beside the project. */
  static Resolution resolve(final StudioRig rig, final StudioWeapon weapon, final StudioClip clip, final BaselineRefs refs,
                            final Path projectFile, final List<Path> libraryFiles) {
    final List<String> notes = new ArrayList<>();
    if(refs == null || refs.active.isEmpty()) {
      notes.add("project has no baseline references (older project): Native/Production switching needs the clip reloaded");
      return new Resolution(null, notes);
    }
    final boolean production = clip.isProduction();
    if(production != "production".equals(refs.active)) {
      notes.add("project baseline references disagree with the embedded clip (" + refs.active + " vs " + (production ? "production" : "native") + ")");
    }
    final String recorded = production ? refs.productionFile : refs.nativeFile;
    final String recordedSha = production ? refs.productionSha : refs.nativeSha;
    final var candidates = new LinkedHashSet<Path>();
    if(!recorded.isEmpty()) {
      final String filename = StudioDocumentAssets.filename(recorded);
      if(libraryFiles == null) {
        candidates.add(Path.of(recorded));
      } else if(!filename.isEmpty() && !filename.equals(".") && !filename.equals("..")) {
        for(final Path file : libraryFiles) {
          if(filename.equalsIgnoreCase(file.getFileName().toString())) {
            candidates.add(file);
          }
        }
      }
      if(projectFile != null && projectFile.toAbsolutePath().getParent() != null) {
        if(!filename.isEmpty() && !filename.equals(".") && !filename.equals("..")) {
          candidates.add(projectFile.toAbsolutePath().getParent().resolve(filename));
        }
      }
    } else {
      notes.add("no " + (production ? "production" : "native") + " file was recorded in the project");
    }
    for(final Path c : candidates) {
      if(!Files.isRegularFile(c)) {
        notes.add("baseline file not found: " + c);
        continue;
      }
      final String why = incompatibility(rig, weapon, clip, c, production);
      if(why != null) {
        notes.add("baseline file ignored (" + c.getFileName() + "): " + why);
        continue;
      }
      if(!recordedSha.isEmpty() && !recordedSha.equals(shaOf(c))) {
        if(libraryFiles != null) {
          notes.add("baseline file " + c.getFileName() + " differs from the saved content");
          continue;
        }
        notes.add("baseline file " + c.getFileName() + " changed since the project was saved (same native identity, different content)");
      }
      return new Resolution(c, notes);
    }
    if(notes.isEmpty()) {
      notes.add("the saved baseline file was not found in the Studio library or beside the project");
    }
    return new Resolution(null, notes);
  }

  private static String incompatibility(final StudioRig rig, final StudioWeapon weapon, final StudioClip clip, final Path file, final boolean production) {
    final StudioClip other;
    try {
      other = StudioClip.parse(rig, Files.readString(file));
    } catch(final Exception ex) {
      return "unreadable: " + ex.getMessage();
    }
    if(other.isProduction() != production) {
      return "is a " + (other.isProduction() ? "production" : "native") + " clip, expected " + (production ? "production" : "native");
    }
    if(!other.keyframeFingerprint.equals(clip.keyframeFingerprint) || !other.clipSha.equals(clip.clipSha) || other.keyframeCount() != clip.keyframeCount()) {
      return "different native animation (identity differs)";
    }
    if(!java.util.Objects.equals(other.calibrationFingerprint(), clip.calibrationFingerprint())) {
      return "different recorded calibration identity";
    }
    if(production) {
      final ProductionBaseline.Check check = ProductionBaseline.validate(other, rig, weapon, null, null);
      if(!check.ok()) {
        return "incompatible production baseline: " + String.join("; ", check.errors());
      }
    }
    return null;
  }
}
