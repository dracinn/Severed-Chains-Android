package legend.game.posestudio;

import javafx.application.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StudioBeginnerWorkflowTest {
  @Test
  void editingFromOriginalKeepsTheGestureAndTheUntouchedCorrection(@TempDir final Path tmp) throws Exception {
    onFx(tmp, () -> {
      final PoseStudioView view = open(tmp);
      try {
        view.setLimits(false);
        view.setAutoKeyForTest(true);
        view.setPlayheadKeyPos(2);
        view.select(1);
        view.setEuler(1, 12, 15, 0);
        view.select(2);
        view.setEuler(2, 20, 0, 0);

        view.btnModeNative.fire();
        assertEquals(PoseStudioView.PreviewMode.NATIVE, view.previewMode());
        view.select(1);
        view.setEuler(1, 40, 0, 0);
        assertTrue(view.btnModeCorrected.isSelected(), "the first edit selects My Edits");
        assertEquals(PoseStudioView.PreviewMode.CORRECTED, view.previewMode());
        assertArrayEquals(new float[] {40, 15, 0}, view.pose().euler[1], 0.02f);
        assertEquals(20, view.pose().euler[2][0], 0.02f);
        final var key = view.correctionLayer().findAt(2, 0.05f);
        assertNotNull(key);
        assertArrayEquals(view.pose().euler[1], key.pose.euler[1], 0.02f);
        assertEquals(20, key.pose.euler[2][0], 0.02f);

        view.undo();
        assertEquals(12, view.correctionLayer().findAt(2, 0.05f).pose.euler[1][0], 0.02f);
        view.redo();
        assertEquals(40, view.correctionLayer().findAt(2, 0.05f).pose.euler[1][0], 0.02f);

        view.btnModeNative.fire();
        view.flush();
        view.gizmos.beginRingDrag(0, view.sub.getWidth() / 2, view.sub.getHeight() / 2);
        view.gizmos.rotateAboutAxis(7f * PoseStudioView.DEG);
        assertTrue(view.btnModeCorrected.isSelected(), "a viewport drag selects My Edits");
        assertEquals(15f, view.pose().euler[1][1], 0.02f, "first move reveals the other axis");

        view.gizmos.rotateAboutAxis(11f * PoseStudioView.DEG);
        assertEquals(15f, view.pose().euler[1][1], 0.02f, "second move keeps the other axis");
        view.gizmos.endRingDrag();
        final var dragged = view.correctionLayer().findAt(2, 0.05f);
        assertEquals(11f, Math.abs(dragged.pose.euler[1][0]), 0.02f);
        assertEquals(15f, dragged.pose.euler[1][1], 0.02f);
        assertEquals(20f, dragged.pose.euler[2][0], 0.02f);
      } finally {
        view.dispose();
      }
      return null;
    });
  }

  @Test
  void beginnerPreservesSavedBlendingAndOtherViewsExposeIt(@TempDir final Path tmp) throws Exception {
    onFx(tmp, () -> {
      final PoseStudioView view = open(tmp);
      try {
        assertTrue(view.isControlShown("timeline.showOriginal"));
        assertEquals("My Edits", view.labelOf("timeline.showEdits"));
        assertFalse(view.isControlShown("timeline.showBlended"));
        assertFalse(view.isControlShown("timeline.blendToggle"));
        assertFalse(view.isControlShown("timeline.simpleBlend"));
        assertFalse(view.isControlShown("timeline.savedBlend"));
        assertTrue(view.unverifiedDraftMessage().contains("switch Preview to My Edits"));

        view.setLimits(false);
        view.setPlayheadKeyPos(2);
        view.select(1);
        view.setEuler(1, 25, 0, 0);
        view.setExperienceMode(ExperienceMode.INTERMEDIATE);
        assertTrue(view.isControlShown("timeline.showBlended"));
        assertTrue(view.isControlShown("timeline.blendToggle"));
        view.btnTimelineBlend.fire();
        view.blendRangeBox.fire();
        // Use the same enabled controls as a user to set the values before saving.
        view.blendInEndSpin.getValueFactory().setValue(1.0);
        view.blendOutStartSpin.getValueFactory().setValue(3.0);
        view.strengthSlider.setValue(40);
        view.setExperienceMode(ExperienceMode.ADVANCED);
        assertTrue(view.isControlShown("timeline.showBlended"));
        assertTrue(view.isControlShown("timeline.blendToggle"));
        assertTrue(view.unverifiedDraftMessage().contains("switch Preview to Corrected"));
        view.btnModeBlended.fire();
        assertEquals(PoseStudioView.PreviewMode.BLENDED, view.previewMode());
        assertEquals(10f, view.pose().euler[1][0], 0.02f);

        view.setExperienceMode(ExperienceMode.BEGINNER);
        assertTrue(view.btnModeCorrected.isSelected());
        assertEquals(25f, view.pose().euler[1][0], 0.02f);
        assertTrue(view.isControlShown("timeline.savedBlend"));
        assertFalse(view.isControlShown("timeline.blendToggle"));
        final Path project = tmp.resolve("saved.animproj.json");
        assertTrue(view.saveProjectChecked(project, false));
        view.setDiscardAnswerForTest(action -> true);
        view.correctionLayer().strength = 1;
        view.correctionLayer().blendRangeEnabled = false;
        assertTrue(view.openProject(project, false, false), view.recentMessagesText());
        assertEquals(0.4f, view.correctionLayer().strength, 0.0001f);
        assertTrue(view.correctionLayer().blendRangeEnabled);
        assertEquals(1f, view.correctionLayer().blendInEnd, 0.0001f);
        assertEquals(3f, view.correctionLayer().blendOutStart, 0.0001f);
        assertTrue(view.isControlShown("timeline.savedBlend"));
      } finally {
        view.dispose();
      }
      return null;
    });
  }

  @Test
  void editingFromOriginalWithAutoKeyOffKeepsTheExistingDraft(@TempDir final Path tmp) throws Exception {
    onFx(tmp, () -> {
      final PoseStudioView view = open(tmp);
      try {
        view.setLimits(false);
        view.setAutoKeyForTest(false);
        view.setPlayheadKeyPos(3);
        view.select(2);
        view.setEuler(2, 55, 0, 0);

        view.btnModeNative.fire();
        assertEquals(0f, view.pose().euler[2][0], 0.02f, "Original hides the draft");
        view.select(1);
        view.setEuler(1, 32, 0, 0);
        assertTrue(view.btnModeCorrected.isSelected());
        assertEquals(32f, view.pose().euler[1][0], 0.02f);
        assertEquals(55f, view.pose().euler[2][0], 0.02f, "the existing draft remains visible");
        assertTrue(view.correctionLayer().keyframes.isEmpty(), "Auto Key remains off");

        view.btnInsertKey.fire();
        final var key = view.correctionLayer().findAt(3, 0.05f);
        assertNotNull(key);
        assertEquals(32f, key.pose.euler[1][0], 0.02f);
        assertEquals(55f, key.pose.euler[2][0], 0.02f);
      } finally {
        view.dispose();
      }
      return null;
    });
  }

  private static PoseStudioView open(final Path tmp) throws Exception {
    final StudioRig rig = StudioAutoFixUnitTest.rig(Files.createDirectory(tmp.resolve("rig")));
    final Path animation = tmp.resolve("clip.anim.json");
    StudioAutoFixUnitTest.clip(rig).write(rig, animation);
    final PoseStudioView view = new PoseStudioView(rig, null, tmp, true, null, animation);
    assertNotNull(view.clip(), view.recentMessagesText());
    assertEquals(ExperienceMode.BEGINNER, view.experienceMode());
    return view;
  }

  private static void onFx(final Path tmp, final java.util.concurrent.Callable<Void> action) throws Exception {
    try {
      Platform.startup(() -> Platform.setImplicitExit(false));
    } catch(final IllegalStateException alreadyStarted) {
      // The Asset tier can share a JavaFX toolkit with other view tests.
    }
    final FutureTask<Void> task = new FutureTask<>(() -> {
      final String key = "posestudio.experiencePrefs";
      final String old = System.setProperty(key, tmp.resolve("experience.json").toString());
      try {
        ExperienceMode.save(ExperienceMode.BEGINNER);
        return action.call();
      } finally {
        if(old == null) {
          System.clearProperty(key);
        } else {
          System.setProperty(key, old);
        }
      }
    });
    Platform.runLater(task);
    task.get(90, TimeUnit.SECONDS);
  }
}
