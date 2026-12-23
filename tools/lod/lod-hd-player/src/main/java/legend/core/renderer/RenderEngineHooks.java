package legend.core.renderer;

import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Threshold;
import jdk.jfr.Timespan;

final class RenderEngineHooks {
  private RenderEngineHooks() { }

  static void drawOpaque(final QueuedModel<?, ?> entry, final int layer) {
    if(entry.obj instanceof final Obj.OpaqueDrawGuard guard) {
      if(!guard.failed()) {
        try {
          entry.useTexture();
          entry.render(null, layer);
        } catch(final RuntimeException | LinkageError failure) {
          guard.onDrawFailure(failure);
        }
      }
    } else {
      entry.useTexture();
      entry.render(null, layer);
    }
  }

  static final class FrameTiming {
    private long previousFrame;

    Event begin(final boolean recordFrames) {
      final QualificationFrame measurement = recordFrames ? new QualificationFrame() : null;
      if(measurement != null && measurement.isEnabled()) {
        final long now = System.nanoTime();
        measurement.interval = this.previousFrame == 0 ? 0 : now - this.previousFrame;
        this.previousFrame = now;
        measurement.begin();
      }
      return measurement;
    }

    void commit(final Event measurement) {
      if(measurement != null) {
        measurement.commit();
      }
    }
  }

  @Name("legend.QualificationFrame")
  @StackTrace(false)
  @Threshold("0 ns")
  @Label("Qualification render frame")
  static final class QualificationFrame extends Event {
    @Timespan(Timespan.NANOSECONDS)
    long interval;
  }
}
