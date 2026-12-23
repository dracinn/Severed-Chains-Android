package legend.game.posestudio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;
import legend.game.posestudio.ExplorerIndex.Label;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Phase 13: decides whether an inventory entry can be opened in the existing editor and, if so, with exactly what. Opening reuses the Studio's context switcher (rig, weapon, clip) or the
 * imported-character opener. The index locates clips, and the files on disk supply their identity.
 */
public final class ExplorerOpen {
  static final String STATIC_ACTOR_NOTE = "Static actor reference. Active animation, visibility and story state depend on the game run.";
  /** What to open. {@code intakeDir} is set for an imported character (opened by the existing imported-character opener), otherwise rig/weapon/clip go to the context switcher. */
  public record Plan(Entry entry, Path rigDir, Path weaponDir, Path clipFile, String characterId, Path intakeDir, String summary) { }

  public record Result(Plan plan, String refusal) {
    public boolean ok() {
      return this.plan != null;
    }
  }

  private ExplorerOpen() { }

  private static Result no(final String why) {
    return new Result(null, why);
  }

  private static Result yes(final Plan p) {
    return new Result(p, "");
  }

  public static Result resolve(final Entry e, final ExplorerIndex idx) {
    if(e == null) {
      return no("Nothing is selected.");
    }
    switch(e.kind()) {
      case BATTLE_CLIP:
        return clip(e);
      case BATTLE_MODEL:
        if(!e.has(Label.SUPPORTED)) {
          return no(why(e, "LOD Character Studio cannot open this model."));
        }
        return rig(e, "Open the HD battle model of " + e.title() + " (no animation chosen).");
      case BATTLE_ANIM: {
        if(!e.has(Label.SUPPORTED)) {
          return no(why(e, "This animation cannot be opened."));
        }
        final List<Entry> clips = idx.childrenOf(e.id()).stream().filter(c -> c.kind() == Kind.BATTLE_CLIP).toList();
        if(clips.size() == 1) {
          return clip(clips.get(0));
        }
        return no("This animation has " + clips.size() + " exported clips (one per slot or baseline). Choose one of them in the list.");
      }
      case FIELD_MODEL:
      case FIELD_ACTOR:
        if(e.attr("rigDir").isEmpty()) {
          return no("This model has no HD rig in the workspace, so LOD Character Studio has nothing to show for it. It is listed so you can see where the original model is used. Fingerprint " + e.attr("fingerprint8") + ".");
        }
        return rig(e, "Open the HD field rig " + e.attr("rigSpec") + " in a static pose. Use File → Load Animation for a separate compatible clip.");
      case IMPORTED: {
        if(!e.has(Label.SUPPORTED)) {
          return no(why(e, "This imported character cannot be opened yet."));
        }
        final Path dir = Path.of(e.attr("intakeDir"));
        if(!Files.isDirectory(dir)) {
          return no("The folder of this imported character is no longer there: " + dir);
        }
        return yes(new Plan(e, null, null, null, e.attr("asset_id"), dir, "Open the imported character " + e.title() + " (its saved profile decides how)."));
      }
      case PACKAGE: {
        final Entry imp = idx.get("imported:" + e.attr("imported_character_id"));
        if(imp != null && imp.has(Label.SUPPORTED)) {
          return resolve(imp, idx);
        }
        return no("A package is a development artifact for the game, not something LOD Character Studio opens, and the imported character it was built from (" + e.attr("imported_character_id") + ") is not among the known intakes.");
      }
      case CHARACTER:
        return no("A character groups several models. Choose one of its variants, a battle model or an animation.");
      case FIELD_CUT:
        return no("A scene lists its models. Choose one of the models in it to open its rig (if there is one).");
      case WEAPON:
        return no("A weapon is attached to a character, not opened alone. Open a character first.");
      default:
        return no(why(e, "This entry is for browsing only."));
    }
  }

  private static String why(final Entry e, final String dflt) {
    final String r = e.attr("unavailable_reason");
    return r.isEmpty() ? dflt : r;
  }

  private static Result rig(final Entry e, final String summary) {
    final Path rig = Path.of(e.attr("rigDir"));
    if(!Files.isRegularFile(rig.resolve("bind.json")) || !Files.isRegularFile(rig.resolve("mesh.trls"))) {
      return no("The rig folder is no longer where the index recorded it (" + rig + "). Refresh the index.");
    }
    final String w = e.attr("weaponDir");
    final Path weapon = w.isEmpty() ? null : Path.of(w);
    if(weapon != null && !Files.isDirectory(weapon)) {
      return no("The weapon folder is no longer where the index recorded it (" + weapon + "). Refresh the index.");
    }
    return yes(new Plan(e, rig, weapon, null, e.attr("rigSpec"), null, summary));
  }

  private static Result clip(final Entry e) {
    if(!e.has(Label.SUPPORTED)) {
      return no(why(e, "This clip cannot be opened."));
    }
    final Path clip = Path.of(e.attr("clipFile"));
    final Path rigDir = e.attr("rigDir").isEmpty() ? null : Path.of(e.attr("rigDir"));
    if(!Files.isRegularFile(clip)) {
      return no("The exported clip file is no longer there: " + clip + ". Refresh the index.");
    }
    if(rigDir == null || !Files.isRegularFile(rigDir.resolve("bind.json"))) {
      return no("The HD rig for this clip is not available, so it cannot be shown.");
    }
    final String nativeProblem;
    try {
      final JsonObject c = JsonParser.parseString(Files.readString(clip)).getAsJsonObject();
      final JsonObject b = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"))).getAsJsonObject();
      final String clipSha = c.has("native_model_sha256") ? c.get("native_model_sha256").getAsString() : "";
      final String rigSha = b.has("native_sha256") ? b.get("native_sha256").getAsString() : "";
      nativeProblem = ReplaySupport.nativeModelProblem(clipSha, rigSha);
    } catch(final IOException | RuntimeException ex) {
      return no("The animation or rig file could not be read (" + ex.getMessage() + ").");
    }
    final String w = e.attr("weaponDir");
    final Path weapon = w.isEmpty() ? null : Path.of(w);
    return yes(new Plan(e, rigDir, weapon != null && Files.isDirectory(weapon) ? weapon : null, clip, e.attr("rigSpec"), null, "Open " + e.title() + " on the HD battle rig " + e.attr("rigSpec") + "."
      + (nativeProblem == null ? "" : " " + nativeProblem + " You can edit and save a Studio project. Game correction export and live preview are unavailable.")));
  }
}
