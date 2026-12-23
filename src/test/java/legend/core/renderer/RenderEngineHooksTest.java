package legend.core.renderer;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderEngineHooksTest {
  @Test
  void onlyGuardedOpaqueDrawsRecoverAndStaySuppressedAfterFailure() {
    final var failure = new LinkageError("replacement draw failure");
    final var guard = new GuardedMesh();
    final var stock = new MeshObj("unguarded", new Mesh[0]);
    final var queue = new QueuedModelTmd(null, null, null, null) {
      @Override
      void useTexture() {
        assertEquals(0, this.startVertex);
        this.startVertex++;
      }

      @Override
      void render(final Translucency translucency, final int layer) {
        assertNull(translucency);
        assertEquals(2, layer);
        assertEquals(1, this.startVertex);
        throw failure;
      }
    };
    try {
      queue.obj = guard;
      RenderEngineHooks.drawOpaque(queue, 2);
      assertSame(failure, guard.failure);
      RenderEngineHooks.drawOpaque(queue, 2);
      assertEquals(1, queue.startVertex);

      queue.obj = stock;
      queue.startVertex = 0;
      assertSame(failure, assertThrows(LinkageError.class, () -> RenderEngineHooks.drawOpaque(queue, 2)));
    } finally {
      guard.delete();
      stock.delete();
    }
  }

  @Test
  void qualificationRecordingPreservesNameIntervalsAndCommitBoundary(@TempDir final Path temp) throws IOException {
    final Path capture = temp.resolve("frame-timing.jfr");
    final var timing = new RenderEngineHooks.FrameTiming();
    try(final var recording = new Recording()) {
      recording.enable("legend.QualificationFrame");
      recording.start();
      timing.commit(timing.begin(false));
      timing.commit(timing.begin(true));
      timing.begin(true); // An interrupted draw does not commit.
      timing.commit(timing.begin(true));
      recording.stop();
      recording.dump(capture);
    }
    final var frames = RecordingFile.readAllEvents(capture).stream()
      .filter(event -> event.getEventType().getName().equals("legend.QualificationFrame"))
      .toList();
    assertEquals(2, frames.size());
    assertEquals(0L, frames.get(0).getLong("interval"));
    assertTrue(frames.get(1).getLong("interval") > 0);
  }

  private static final class GuardedMesh extends MeshObj implements Obj.OpaqueDrawGuard {
    Throwable failure;

    GuardedMesh() {
      super("guarded", new Mesh[0]);
    }

    @Override
    public boolean failed() {
      return this.failure != null;
    }

    @Override
    public void onDrawFailure(final Throwable cause) {
      this.failure = cause;
    }
  }
}
