package legend.game.posestudio;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Stage 3 batch planner behaviour that needs no game files or rig. */
class StudioAutoFixBatchUnitTest {

  private static final StudioAnimDiagnostics.Config CFG = new StudioAnimDiagnostics.Config();

  private static StudioAutoFixBatch.BatchPlan plan(final List<StudioAutoFixBatch.Item> items, final StudioAnimDiagnostics.Progress progress) {
    return StudioAutoFixBatch.plan(null, items, CFG, StudioAnimDiagnostics.Context.none(), "profile", progress);
  }

  @Test
  void duplicateOrBlankLabelsAreRejectedBeforeAnyPlanning() {
    final var a = new StudioAutoFixBatch.Item("same", null, null, null);
    final var b = new StudioAutoFixBatch.Item("same", null, null, null);
    assertThrows(IllegalArgumentException.class, () -> plan(List.of(a, b), null));
    assertThrows(IllegalArgumentException.class, () -> plan(List.of(new StudioAutoFixBatch.Item(" ", null, null, null)), null));
    assertThrows(IllegalArgumentException.class, () -> plan(List.of(new StudioAutoFixBatch.Item(null, null, null, null)), null));
  }

  @Test
  void aClipThatCannotBePlannedIsRecordedAndDoesNotStopTheBatch() {
    final var batch = plan(List.of(
      new StudioAutoFixBatch.Item("missing-a", null, null, null),
      new StudioAutoFixBatch.Item("missing-b", null, new StudioCorrectionLayer(), null)), null);
    assertEquals(2, batch.items().size());
    for(final var i : batch.items()) {
      assertEquals(StudioAutoFixBatch.Status.ERROR, i.status());
      assertNull(i.plan());
    }
    assertFalse(batch.hasFixes());
    assertEquals(0, batch.totalEdits());
    assertTrue(batch.summaryText().contains("could not be planned"), batch.summaryText());
  }

  @Test
  void cancellationMarksTheRemainingClipsWithoutPlanningThem() {
    final AtomicInteger asked = new AtomicInteger();
    final var progress = new StudioAnimDiagnostics.Progress() {
      @Override
      public void update(final double fraction, final String text) { }

      @Override
      public boolean cancelled() {
        // The first check (before clip 0) is false; every later check reports cancellation.
        return asked.getAndIncrement() > 0;
      }
    };
    final var batch = plan(List.of(
      new StudioAutoFixBatch.Item("first", null, null, null),
      new StudioAutoFixBatch.Item("second", null, null, null),
      new StudioAutoFixBatch.Item("third", null, null, null)), progress);
    assertEquals(StudioAutoFixBatch.Status.ERROR, batch.item("first").status());
    assertEquals(StudioAutoFixBatch.Status.CANCELLED, batch.item("second").status());
    assertEquals(StudioAutoFixBatch.Status.CANCELLED, batch.item("third").status());
  }

  @Test
  void batchHashIsStableAndIndependentOfInputOrderButSensitiveToOutcome() {
    final var a = new StudioAutoFixBatch.Item("alpha", null, null, null);
    final var b = new StudioAutoFixBatch.Item("beta", null, new StudioCorrectionLayer(), null);
    final var one = plan(List.of(a, b), null);
    final var two = plan(List.of(b, a), null);
    final var again = plan(List.of(a, b), null);
    assertEquals(one.batchHash(), again.batchHash());
    assertEquals(one.batchHash(), two.batchHash());
    assertNotEquals(one.batchHash(), plan(List.of(a), null).batchHash());
  }

  @Test
  void applyDoesNothingUnlessTheCallerNamesClipsAndRefusesUnplannableOnes() {
    final var batch = plan(List.of(new StudioAutoFixBatch.Item("alpha", null, null, null)), null);
    final var layer = new StudioCorrectionLayer();
    final Map<String, StudioCorrectionLayer> live = new HashMap<>();
    live.put("alpha", layer);
    assertTrue(StudioAutoFixBatch.apply(batch, live, Set.of()).isEmpty(), "an empty selection applies nothing");
    final var named = StudioAutoFixBatch.apply(batch, live, Set.of("alpha", "ghost"));
    assertEquals(2, named.size());
    assertTrue(named.stream().noneMatch(StudioAutoFixBatch.ApplyResult::applied));
    assertTrue(layer.keyframes.isEmpty());
    assertTrue(named.stream().anyMatch(r -> r.label().equals("ghost") && r.reason().contains("not part of this batch")));
  }
}
