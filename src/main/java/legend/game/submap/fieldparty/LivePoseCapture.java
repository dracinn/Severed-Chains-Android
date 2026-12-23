package legend.game.submap.fieldparty;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Vector3f;

/**
 * Phase 11B: turns the joint affines the engine just rendered (after every production stage and any live preview) into a Pose Studio pose ({@code joints} as Euler angles and {@code root_offset_m}). It reuses
 * {@link ExportProductionPreview#writeBody}, the conversion of the offline production baseline export, so a live capture and an offline capture of the same state are identical. The result is a copy of plain
 * values; nothing in it refers to an engine object. Call on the thread that owns the skin (the render thread) right after {@code skin.apply}.
 */
public final class LivePoseCapture {
  private final FieldPartyRigSkin skin;
  private final int[] order;
  private final Matrix3f[] frames;
  private final Vector3f[] pivots;
  private final Vector3f rootTarget;
  private final int rootJoint;
  private final float scale;

  public LivePoseCapture(final FieldPartyRigSkin skin, final JsonObject bind) {
    this.skin = skin;
    final int n = skin.joints();
    this.scale = skin.scale();
    this.order = skin.jointOrder();
    this.frames = PoseStudioFieldPose.buildFrames(skin, this.order);
    final JsonArray pv = bind.getAsJsonArray("source_pivots");
    this.pivots = new Vector3f[n];
    for(int j = 0; j < n; j++) {
      final JsonArray a = pv.get(j).getAsJsonArray();
      this.pivots[j] = new Vector3f(a.get(0).getAsFloat(), a.get(1).getAsFloat(), a.get(2).getAsFloat());
    }
    final JsonArray rt = bind.getAsJsonArray("root_target");
    this.rootTarget = new Vector3f(rt.get(0).getAsFloat(), rt.get(1).getAsFloat(), rt.get(2).getAsFloat());
    int root = -1;
    for(int j = 0; j < n; j++) {
      if(skin.parentOf(j) < 0) {
        root = j;
      }
    }
    this.rootJoint = root;
  }

  /** The pose object ({@code joints}, {@code root_offset_m}) of the skin's current rendered state. */
  public JsonObject capture() {
    final int n = this.skin.joints();
    final float[] affines = new float[n * 12];
    for(int j = 0; j < n; j++) {
      System.arraycopy(this.skin.jointAffine(j), 0, affines, j * 12, 12);
    }
    final JsonObject pose = new JsonObject();
    ExportProductionPreview.writeBody(pose, this.skin, this.order, this.frames, this.pivots, this.rootJoint, this.rootTarget, this.scale, affines);
    return pose;
  }
}
