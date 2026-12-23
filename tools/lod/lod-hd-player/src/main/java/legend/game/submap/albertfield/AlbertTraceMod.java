package legend.game.submap.albertfield;

import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SubmapObject210;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static legend.core.GameEngine.EVENTS;
import static legend.core.GameEngine.SCRIPTS;

/** Read-only trace of animation slots on cut 93 objects. Enabled only with -DalbertTrace.out=file. Changes nothing. */
@Mod(id = "albert_trace", version = "^3.0.0")
public final class AlbertTraceMod {
  private final Map<Integer, String> last = new HashMap<>();
  private final Map<Integer, Boolean> turns = new HashMap<>();
  private PrintWriter out;
  private long frame;
  private boolean active;

  public AlbertTraceMod() {
    if(System.getProperty("albertTrace.out") != null) EVENTS.register(this);
  }

  @EventListener
  public void loaded(SubmapLoadEvent event) {
    active = event.getSubmap() instanceof RetailSubmap retail && retail.cut == 93;
    last.clear();
    if(active && out == null) {
      try {
        out = new PrintWriter(Files.newBufferedWriter(Path.of(System.getProperty("albertTrace.out")), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND), true);
      } catch(IOException error) { active = false; return; }
    }
    if(active) {
      out.println("# load cut93");
      var objects = event.submapObjects;
      for(int i = 0; i < objects.size(); i++) {
        var model = objects.get(i).model;
        out.println("# object " + i + " parts=" + (model == null ? -1 : model.tmdPtr_00.tmd.objTable.length));
      }
    }
  }

  @EventListener
  public void lifecycle(ScriptLifecycleEvent event) {
    if(!active || event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK) return;
    var state = SCRIPTS.getState(event.scriptIndex);
    if(state == null || !(state.innerStruct_00 instanceof SubmapObject210 actor)) return;
    var model = actor.model_00;
    if(model == null) return;
    frame++;
    int parts = model.modelParts_00.length;
    String line = "obj=" + actor.sobjIndex_12e + " script=" + event.scriptIndex + " parts=" + parts + " anim=" + actor.animIndex_132
      + " keys=" + model.totalFrames_9a + " hidden=" + actor.hidden_128 + " mask=" + (model.partInvisible_f4 != 0)
      + " moving=" + (actor.movementTicks_144 > 0) + " rot=" + (actor.rotationFrames_188 > 0);
    boolean turning = actor.rotationFrames_188 > 0;
    if(turning && !Boolean.TRUE.equals(turns.put(actor.sobjIndex_12e, true))) {
      out.println("TURN obj=" + actor.sobjIndex_12e + " frames=" + actor.rotationFrames_188 + " amount=" + actor.rotationAmount_17c
        + " totalYdeg=" + Math.toDegrees(actor.rotationAmount_17c.y * actor.rotationFrames_188) + " anim=" + actor.animIndex_132);
    } else if(!turning) turns.put(actor.sobjIndex_12e, false);
    if(!line.equals(last.put(actor.sobjIndex_12e, line))) out.println("f=" + frame + " " + line + " key=" + model.currentKeyframe_94);
  }
}
