package legend.game.posestudio;

import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Label;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Phase 13: relates one immutable live snapshot (the existing read-only bridge, protocol unchanged) to the inventory. It keeps four things apart:
 * static references (the index), actors observed at runtime (the snapshot's instances), actors with a recent HD callback (the bridge reports its serial and age), and actors the
 * Studio has a rig for. One snapshot never proves absence.
 */
public final class ExplorerLive {
  public record Actor(String instanceId, String character, int charId, boolean rendered, String renderedBasis, int engineAnimIndex, String animationNameStatus, String studioEntryId, boolean studioRig, String note) { }

  public record View(boolean connected, String domain, String domainStatus, String scene, String sceneNote, List<Actor> actors, String caveat) { }

  /** Age limit for a recent HD callback. */
  public static final long DRAWN_NOW_MS = 2000;

  private ExplorerLive() { }

  public static View of(final LiveSnapshot s, final ExplorerIndex idx) {
    final String caveat = "This is one snapshot of the running game. An actor missing here may still appear in this scene at another moment; the list says nothing about what a scene can ever contain.";
    if(s == null) {
      return new View(false, "", "unknown", "", "Not connected to a running game. Connect on the Live Game tab (a development game started with the bridge on).", List.of(), caveat);
    }
    final boolean battle = "battle".equalsIgnoreCase(s.domain());
    final StringBuilder note = new StringBuilder();
    if(!battle) {
      note.append("The bridge reports the domain as \"").append(s.domain().isEmpty() ? "unknown" : s.domain()).append("\" (").append(s.domainStatus()).append(")");
      if(s.domainReason() != null && !s.domainReason().isEmpty()) {
        note.append(": ").append(s.domainReason());
      }
      note.append(". Live submap observation is not available in this version; field scenes are shown from the static inventory only.");
    } else {
      note.append("A battle: ").append(s.sceneText()).append(". Stage names come from the community database via the stage number (the engine loads DRGN0 file 2497 + stage).");
      Entry stage = null;
      final int sn = stageNumber(s.sceneText());
      if(idx != null && sn >= 0) {
        for(final Entry e : idx.entries) {
          if(e.kind() == ExplorerIndex.Kind.STAGE && Integer.toString(sn).equals(e.attr("stage_id"))) {
            stage = e;
            break;
          }
        }
      }
      if(stage != null) {
        note.append(" Stage ").append(stage.attr("stage_id")).append(" is listed as \"").append(stage.title()).append("\" (community name, unverified).");
      }
    }
    final List<Actor> actors = new ArrayList<>();
    for(final LiveSnapshot.Instance i : s.instances()) {
      final String key = i.character() == null ? "" : i.character().toLowerCase(Locale.ROOT);
      final Entry model = idx == null ? null : idx.get("bmodel:" + key + ":normal");
      final boolean rig = model != null && model.has(Label.SUPPORTED);
      final boolean drawn = i.drawSerial() > 0 && i.ageMs() >= 0 && i.ageMs() <= DRAWN_NOW_MS;
      final String basis = i.drawSerial() <= 0 ? "no HD callback recorded" : "last HD callback " + i.ageMs() + " ms ago";
      final String n = model == null ? "No battle model of this name is in the inventory." : (rig ? "LOD Character Studio has an HD rig for this character." : "The inventory knows this character but LOD Character Studio has no rig for it.");
      actors.add(new Actor(i.id(), i.character(), i.charId(), drawn, basis, i.engineAnimIndex(), i.animationNameStatus(), model == null ? "" : model.id(), rig, n));
    }
    return new View(true, s.domain(), s.domainStatus(), s.sceneText(), note.toString(), List.copyOf(actors), caveat);
  }

  private static int stageNumber(final String sceneText) {
    // "battle stage 7, encounter 12"
    final java.util.regex.Matcher m = java.util.regex.Pattern.compile("stage (-?\\d+)").matcher(sceneText == null ? "" : sceneText);
    return m.find() ? Integer.parseInt(m.group(1)) : -1;
  }
}
