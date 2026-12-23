package legend.game.submap;

import legend.core.renderer.Obj;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.npc.NpcTargetSnapshot;
import legend.game.types.Model124;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;

/** Per-instance draw handoff. Construct only after the live form and its reference pose have been verified. */
public final class NpcFieldDraw implements Obj.OpaqueDrawGuard {
  @FunctionalInterface
  public interface Submission {
    /** Return true only after the HD body has been queued. */
    boolean queue() throws IOException;
  }

  private final NpcAnalysisProfile profile;
  private final long covered;
  private boolean failed;

  @Override public boolean failed() { return this.failed; }

  @Override public void onDrawFailure(final Throwable failure) {
    if(this.failed) return;
    this.failed = true;
    LogManager.getLogger(NpcFieldDraw.class).warn("NPC draw failed. Using native rendering for this instance.", failure);
  }

  public NpcFieldDraw(final NpcAnalysisProfile profile) {
    this.profile = profile;
    long mask = 0;
    for(final int part : profile.drivers().values()) mask |= 1L << part;
    this.covered = mask;
  }

  /** The caller owns actor visibility and the live placement. Always run the native pass for retained parts. */
  public boolean render(final Model124 model, final NpcTargetSnapshot target, final Submission body, final Runnable nativePass) {
    final long original = model.partInvisible_f4;
    boolean submitted = false;
    try {
      if(!this.failed && target != null && target.sobjIndex_130() != null && target.eligible()
        && !target.nativeSubmitted() && this.profile.modelSha().equals(target.model_sha256())
        && this.profile.modelSha().equals(model.nativeModelSha256) && model.modelParts_00 != null
        && model.modelParts_00.length == this.profile.partCount() && (original & this.covered) == 0) {
        try {
          submitted = body.queue();
        } catch(final IOException | RuntimeException | LinkageError failure) {
          this.onDrawFailure(failure);
        }
      }
      model.partInvisible_f4 = submitted ? original | this.covered : original;
      nativePass.run();
      return submitted;
    } finally {
      model.partInvisible_f4 = original;
    }
  }
}
