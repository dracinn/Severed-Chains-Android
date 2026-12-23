package legend.game.combat.trellis;

import legend.core.gte.MV;
import legend.core.renderer.Obj;
import legend.core.renderer.QueuedModelStandard;
import legend.core.renderer.QueuedModelTmd;
import legend.core.renderer.RenderEngine;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;

import java.util.concurrent.atomic.AtomicBoolean;

import static legend.core.GameEngine.GTE;
import static legend.game.Graphics.lightColourMatrix_800c3508;
import static legend.game.Graphics.lightDirectionMatrix_800c34e8;

/**
 * Shared PS1 scene-lighting configuration for HD character and weapon meshes.
 *
 * <p>By default HD meshes use lit textured rendering (flag 3: {@code LIT_FLAG | TEXTURED_FLAG}) with full vertex
 * colour ({@code 1.0f} RGBA), matching Severed Chains' native lit textured TMD path ({@code TmdCpuMesh}) so PS1 GTE
 * directional and ambient scene lighting modulates HD characters identically to native PS1 actors. Set
 * {@code -Dhd.lighting=unlit} for the legacy unlit path (flag 2, {@code 1.0f} RGBA) or
 * {@code -Dhd.lighting.scale=<float>} (in {@code (0, 2]}) to tune the lit vertex colour scale.
 */
public final class HdLighting {
  private static final Logger LOGGER = LogManager.getLogger(HdLighting.class);
  private static final AtomicBoolean WARNED_INVALID_PROP_BASIS = new AtomicBoolean();
  public static final float DEFAULT_LIT_COLOUR_SCALE = 1.0f;

  private HdLighting() { }

  public static boolean isLit() {
    return !"unlit".equalsIgnoreCase(System.getProperty("hd.lighting", "lit").trim());
  }

  public static float litColourScale() {
    final String raw = System.getProperty("hd.lighting.scale");
    if(raw == null || raw.isBlank()) {
      return DEFAULT_LIT_COLOUR_SCALE;
    }
    try {
      final float parsed = Float.parseFloat(raw.trim());
      if(Float.isFinite(parsed) && parsed > 0.0f && parsed <= 2.0f) {
        return parsed;
      }
    } catch(final NumberFormatException ignored) {
      // Report invalid numeric and out-of-range values together below.
    }
    LOGGER.warn("Ignoring invalid hd.lighting.scale '{}'; using {}", raw, DEFAULT_LIT_COLOUR_SCALE);
    return DEFAULT_LIT_COLOUR_SCALE;
  }

  public static float[] vertices(final TrellisMeshData data) {
    return vertices(data.vertices());
  }

  public static float[] vertices(final float[] vertices) {
    final boolean lit = isLit();
    final float scale = lit ? litColourScale() : 1.0f;
    final float flag = lit ? 3.0f : 2.0f;
    for(int offset = 0; offset + 15 < vertices.length; offset += 16) {
      vertices[offset + 11] *= scale;
      vertices[offset + 12] *= scale;
      vertices[offset + 13] *= scale;
      vertices[offset + 15] = flag;
    }
    return vertices;
  }

  public static QueuedModelTmd apply(final QueuedModelTmd queued) {
    return queued
      .lightDirection(lightDirectionMatrix_800c34e8)
      .lightColour(lightColourMatrix_800c3508)
      .backgroundColour(GTE.backgroundColour);
  }

  public static QueuedModelStandard queueStandard(final RenderEngine renderer, final Obj object, final Matrix4f world, final MV root) {
    return renderer.queueModel(object, world, root, QueuedModelStandard.class)
      .lightDirection(lightDirectionMatrix_800c34e8)
      .lightColour(lightColourMatrix_800c3508)
      .backgroundColour(GTE.backgroundColour);
  }

  public static QueuedModelStandard queueStandardRigidProp(final RenderEngine renderer, final Obj object, final Matrix4f world, final MV root, final MV propRotation) {
    if(isLit() && !"false".equalsIgnoreCase(System.getProperty("hd.lighting.propPartRotation", "true").trim())) {
      world.normalize3x3(propRotation);
      propRotation.transfer.zero();
      // Only use a proper rotation, not a degenerate, reflected or sheared frame.
      if(propRotation.isFinite() && Math.abs(propRotation.determinant() - 1.0f) <= 1.0e-4f) {
        return queueStandard(renderer, object, world, propRotation);
      }
      if(WARNED_INVALID_PROP_BASIS.compareAndSet(false, true)) {
        LOGGER.warn("HD rigid prop has no usable rotation basis; using character-root lighting");
      }
    }
    return queueStandard(renderer, object, world, root);
  }
}
