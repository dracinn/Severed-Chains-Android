package legend.game.posestudio;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Weight Optimizer V3: the owner-facing comparison of the model's own skin weights, the F.2C repair and the optimizer, inside the Imported Character inspector. The optimization runs on a background
 * thread with progress and a Cancel button; the rig and every calibrated file stay untouched until Accept. The three skins are shown in the same viewport on the same pose and playhead (a selector
 * swaps the skin held in memory), and the skin that was shown before comes back when nothing is accepted. Accept is a human decision that stays disabled until the candidate has been viewed on an
 * original animation; it publishes exactly the previewed weights ({@link StudioSkinPromotion}) and is reversible with Revert.
 */
final class OptimizerComparisonPanel {
  private final PoseStudioView view;
  private final StudioRig rig;
  private final Path files;
  private final Path intake;
  final Button run = new Button("Compare skin weights (Original Weights, Conservative Repair, Advanced Optimization)...");
  final Button cancel = new Button("Cancel");
  final ProgressBar bar = new ProgressBar(0);
  final Label phase = new Label();
  final Label table = new Label();
  final Label current = new Label();
  final Label status = new Label();
  final RadioButton original = new RadioButton("Original Weights");
  final RadioButton f2c = new RadioButton("Conservative Repair");
  final RadioButton optimizer = new RadioButton("Advanced Optimization");
  final Button accept = new Button("Use Advanced Optimization...");
  final Button revert = new Button("Back to Original Weights...");
  private final ToggleGroup group = new ToggleGroup();
  /** Set once the panel's view is closed: its jobs then write and show nothing. */
  private final AtomicBoolean closed = new AtomicBoolean();
  private AtomicBoolean cancelled = new AtomicBoolean();
  private StudioRepairComparison.Comparison comparison;
  private boolean previewed;
  private boolean previewedCandidateOn;
  private boolean working;
  private boolean syncing;
  /** The skin the viewport showed before a preview replaced it; null when there is nothing to put back. */
  private int[] baseJoints;
  private float[] baseWeights;
  /** The calibration the open rig was loaded from; a newer one is never overwritten. */
  private String openedCalibration;
  private String unavailable;

  OptimizerComparisonPanel(final PoseStudioView view, final StudioRig rig, final Path files, final Path intake) {
    this.view = view;
    this.rig = rig;
    this.files = files;
    this.intake = intake;
  }

  VBox build() {
    final Label title = new Label("Skin weight processing");
    title.setStyle("-fx-font-weight: bold;");
    final Label note = new Label("Compares three skins on the same animation: Original Weights (your model's imported skin, the recommended starting point), Conservative Repair (localized, seam-aware weight adjustments) and Advanced Optimization (multiple animation poses and constrained mathematical optimization). The calculation runs in the background (about two minutes) and can be cancelled. "
      + "Nothing is applied until you press the button below, which is only available after you have looked at Advanced Optimization on an original animation.");
    note.setWrapText(true);
    note.setStyle("-fx-font-size: 10px;");
    this.run.setId("optimizer.run");
    this.cancel.setId("optimizer.cancel");
    this.accept.setId("optimizer.accept");
    this.revert.setId("optimizer.revert");
    this.original.setId("optimizer.skin.original");
    this.f2c.setId("optimizer.skin.f2c");
    this.optimizer.setId("optimizer.skin.optimizer");
    this.bar.setId("optimizer.progress");
    this.table.setId("optimizer.table");
    this.status.setId("optimizer.status");
    this.phase.setId("optimizer.phase");
    this.current.setId("optimizer.current");
    this.run.setMaxWidth(Double.MAX_VALUE);
    this.accept.setMaxWidth(Double.MAX_VALUE);
    this.revert.setMaxWidth(Double.MAX_VALUE);
    this.cancel.setMaxWidth(Double.MAX_VALUE);
    this.bar.setMaxWidth(Double.MAX_VALUE);
    this.phase.setStyle("-fx-font-size: 10px;");
    this.current.setStyle("-fx-font-size: 11px;");
    this.current.setWrapText(true);
    this.table.setStyle("-fx-font-family: monospace; -fx-font-size: 10px;");
    this.status.setWrapText(true);
    this.status.setStyle("-fx-font-size: 10px;");
    this.original.setToggleGroup(this.group);
    this.f2c.setToggleGroup(this.group);
    this.optimizer.setToggleGroup(this.group);
    this.original.setUserData(0);
    this.f2c.setUserData(1);
    this.optimizer.setUserData(2);
    this.selectCalibratedSkin();
    this.group.selectedToggleProperty().addListener((o, a, b) -> {
      if(b != null && this.comparison != null && !this.syncing) {
        this.showSkin((int)b.getUserData());
      }
    });
    this.accept.setTooltip(PoseStudioView.tip("Rebuilds the rig with exactly the Advanced Optimization weights you previewed. Original animations stay available; corrections saved on other skin weights need a new visual review. Reversible."));
    this.revert.setTooltip(PoseStudioView.tip("Rebuilds the rig from the Original Weights (your model's imported skin weights)."));
    this.cancel.setDisable(true);
    this.setSelectorEnabled(false);
    this.accept.setDisable(true);
    this.bar.setVisible(false);
    this.bar.setManaged(false);
    this.run.setOnAction(e -> this.start());
    this.cancel.setOnAction(e -> {
      this.cancelled.set(true);
      this.phase.setText("Cancelling... A skin that is already being saved is still applied.");
    });
    this.accept.setOnAction(e -> this.acceptCandidate());
    this.revert.setOnAction(e -> this.revertToSource());
    this.unavailable = StudioOptimizerEligibility.problem(this.rig, this.files, this.intake);
    try {
      this.openedCalibration = StudioSkinPromotion.calibrationIdentity(this.intake);
    } catch(final IOException e) {
      this.unavailable = "The calibrated rig could not be read: " + e.getMessage();
    }
    if(this.unavailable != null) {
      this.run.setDisable(true);
      this.status.setText("Comparison not available: " + this.unavailable);
    }
    this.refreshCurrent();
    final VBox box = new VBox(4, title, note, this.current, this.run, this.bar, this.phase, this.cancel, this.table, this.original, this.f2c, this.optimizer, this.accept, this.revert, this.status);
    this.view.tagForImport(box, ExperienceMode.ADVANCED, "imported.optimizer");
    return box;
  }

  private void setSelectorEnabled(final boolean on) {
    this.original.setDisable(!on);
    this.f2c.setDisable(!on);
    this.optimizer.setDisable(!on);
  }

  private String calibratedMode() {
    try {
      final StudioCharacterProfile.Data d = StudioCharacterProfile.read(this.intake);
      if(d != null && d.repairMode != null && !d.repairMode.isEmpty()) {
        return d.repairMode;
      }
    } catch(final IOException e) {
      // shown as the default
    }
    return "OFF";
  }

  /** Marks the skin the calibration uses, without swapping anything. */
  private void selectCalibratedSkin() {
    this.syncing = true;
    this.group.selectToggle(switch(this.calibratedMode()) {
      case "ON" -> this.f2c;
      case "OPTIMIZER" -> this.optimizer;
      default -> this.original;
    });
    this.syncing = false;
  }

  /** Shows which skin the saved calibration currently uses and whether the one-way button is meaningful. */
  void refreshCurrent() {
    final String mode = this.calibratedMode();
    this.current.setText("Skin used by this calibration: " + switch(mode) {
      case "ON" -> "Conservative Repair.";
      case "OPTIMIZER" -> "Advanced Optimization.";
      default -> "Original Weights (the model's imported skin, unmodified).";
    });
    this.revert.setDisable(this.working || this.files == null || this.openedCalibration == null || "OFF".equals(mode));
  }

  private void start() {
    if(this.working || this.closed.get() || this.unavailable != null) {
      return;
    }
    this.restorePreview();
    this.baseJoints = this.rig.skinJoints();
    this.baseWeights = this.rig.skinWeights();
    this.working = true;
    final AtomicBoolean cancelRequest = new AtomicBoolean();
    this.cancelled = cancelRequest;
    this.comparison = null;
    this.previewed = false;
    this.previewedCandidateOn = false;
    this.selectCalibratedSkin();
    this.setSelectorEnabled(false);
    this.accept.setDisable(true);
    this.run.setDisable(true);
    this.revert.setDisable(true);
    this.cancel.setDisable(false);
    this.bar.setProgress(0);
    this.bar.setVisible(true);
    this.bar.setManaged(true);
    this.phase.setText("Starting...");
    this.table.setText("");
    this.status.setText("");
    final int vertexCount = this.rig.vertexCount, jointCount = this.rig.jointCount;
    final Task<StudioRepairComparison.Comparison> task = new Task<>() {
      @Override
      protected StudioRepairComparison.Comparison call() throws Exception {
        final java.util.function.BooleanSupplier abandoned = () -> cancelRequest.get() || OptimizerComparisonPanel.this.closed.get();
        final StudioRepairComparison.Comparison c = StudioRepairComparison.compute(OptimizerComparisonPanel.this.intake, OptimizerComparisonPanel.this.files,
          (ph, f) -> Platform.runLater(() -> {
            if(!abandoned.getAsBoolean()) {
              OptimizerComparisonPanel.this.bar.setProgress(f);
              OptimizerComparisonPanel.this.phase.setText(ph);
            }
          }), abandoned);
        if(c.source().joints().length != vertexCount * 4) {
          throw new IOException("The stored model no longer matches the open rig. Open the character again.");
        }
        if(!c.cached()) {
          StudioRepairComparison.store(OptimizerComparisonPanel.this.intake, c, vertexCount, jointCount, abandoned);
        }
        return c;
      }
    };
    task.setOnSucceeded(e -> {
      if(this.closed.get()) {
        return;
      }
      this.finishRun();
      this.comparison = task.getValue();
      this.showTable();
      this.setSelectorEnabled(true);
      this.status.setText(this.comparison.candidateUsable()
        ? (this.comparison.cached() ? "Loaded the saved comparison. " : "") + "Choose a skin below and play an original animation to look at it. Nothing has been applied."
        : "Advanced Optimization did not produce a usable result: " + this.comparison.report().reason() + " Nothing was changed.");
      this.refreshAccept();
    });
    task.setOnFailed(e -> {
      if(this.closed.get()) {
        return;
      }
      this.finishRun();
      this.restorePreview();
      final Throwable ex = task.getException();
      this.status.setText(ex instanceof CancellationException ? "Cancelled. Nothing was changed." : "The comparison failed: " + (ex == null ? "unknown error" : ex.getMessage()) + " Nothing was changed.");
      if(!(ex instanceof CancellationException)) {
        ex.printStackTrace();
      }
    });
    final Thread t = new Thread(task, "optimizer-comparison");
    t.setDaemon(true);
    t.start();
  }

  private void finishRun() {
    this.working = false;
    this.run.setDisable(this.unavailable != null);
    this.cancel.setDisable(true);
    this.bar.setVisible(false);
    this.bar.setManaged(false);
    this.phase.setText("");
    this.refreshCurrent();
  }

  private void showTable() {
    final var c = this.comparison;
    final var s = c.source().metrics();
    final var f = c.f2c().metrics();
    final var o = c.optimizer().metrics();
    final StringBuilder b = new StringBuilder();
    b.append(String.format(Locale.ROOT, "%-24s %13s %13s %13s%n", "", "Original", "Conservative", "Advanced"));
    b.append(String.format(Locale.ROOT, "%-24s %13d %13d %13d%n", "worst-pose torn edges", s.worstKeyTorn(), f.worstKeyTorn(), o.worstKeyTorn()));
    b.append(String.format(Locale.ROOT, "%-24s %13.1f %13.1f %13.1f%n", "longest tear (units)", s.longest(), f.longest(), o.longest()));
    b.append(String.format(Locale.ROOT, "%-24s %13d %13d %13d%n", "open seams", s.openSeams(), f.openSeams(), o.openSeams()));
    b.append(String.format(Locale.ROOT, "%-24s %13d %13d %13d%n", "collapsed triangles", s.collapsedWorst(), f.collapsedWorst(), o.collapsedWorst()));
    b.append(String.format(Locale.ROOT, "%-24s %13d %13d %13d%n", "vertices changed", s.editedVertices(), f.editedVertices(), o.editedVertices()));
    final var r = c.report();
    b.append(String.format(Locale.ROOT, "Advanced Optimization: %s; region %d nodes; cap exception nodes %d, beyond the cap %d", r.state(), r.regionNodes(), r.exemptNodes(), r.capViolationNodes()));
    this.table.setText(b.toString());
  }

  /** Puts back the skin the viewport showed before the preview, and marks the calibrated choice again. */
  private void restorePreview() {
    if(this.baseJoints == null) {
      return;
    }
    if(this.rig.useSkin(this.baseJoints, this.baseWeights) && !this.view.isDisposed()) {
      this.view.refreshAfterSkinSwap();
      this.selectCalibratedSkin();
    }
  }

  /** The panel's view is closing: stop its jobs and put the previewed skin back. */
  void dispose() {
    this.closed.set(true);
    this.cancelled.set(true);
    this.restorePreview();
  }

  private void showSkin(final int index) {
    final var c = this.comparison;
    if(c == null) {
      return;
    }
    final var s = index == 1 ? c.f2c() : index == 2 ? c.optimizer() : c.source();
    if(!this.applySkin(s)) {
      return;
    }
    if(index == 2) {
      this.previewedCandidateOn = true;
    }
    this.status.setText("Showing: " + s.label() + ". " + (this.view.clip() == null ? "Play an original animation (Native Animation Library) to compare it in motion." : ""));
    this.refreshAccept();
  }

  private boolean applySkin(final StudioRepairComparison.SkinSet s) {
    if(!this.rig.useSkin(s.joints(), s.weights())) {
      this.status.setText("This skin does not match the open rig; reopen the character and compare again.");
      return false;
    }
    this.view.refreshAfterSkinSwap();
    return true;
  }

  /** Called when the active clip changes (the candidate counts as viewed once it was shown while an original animation was active). */
  void clipChanged() {
    this.refreshAccept();
  }

  private void refreshAccept() {
    if(this.previewedCandidateOn && this.optimizer.isSelected() && this.view.clip() != null) {
      this.previewed = true;
    }
    final boolean ok = this.comparison != null && this.comparison.candidateUsable() && this.previewed && !this.working;
    this.accept.setDisable(!ok);
    if(this.comparison != null && this.comparison.candidateUsable() && !this.previewed) {
      this.accept.setTooltip(PoseStudioView.tip("Available after you have looked at Advanced Optimization on an original animation."));
    }
  }

  private void acceptCandidate() {
    this.publish(StudioCharacterCalibration.RepairMode.OPTIMIZER, this.comparison, "use Advanced Optimization");
  }

  private void revertToSource() {
    this.publish(StudioCharacterCalibration.RepairMode.OFF, null, "go back to Original Weights");
  }

  private void publish(final StudioCharacterCalibration.RepairMode mode, final StudioRepairComparison.Comparison chosen, final String what) {
    if(this.working || this.closed.get() || !this.view.importConfirmDiscard(what)) {
      return;
    }
    // The rebuild runs in the background, so edits made during it need their own confirmation before the reload.
    final Object confirmed = this.view.authoringStamp();
    this.working = true;
    final AtomicBoolean cancelRequest = new AtomicBoolean();
    this.cancelled = cancelRequest;
    this.run.setDisable(true);
    this.accept.setDisable(true);
    this.revert.setDisable(true);
    this.setSelectorEnabled(false);
    this.cancel.setDisable(false);
    this.phase.setText(mode == StudioCharacterCalibration.RepairMode.OPTIMIZER ? "Applying the previewed skin and rebuilding the rig..." : "Rebuilding the rig from the original skin...");
    final String importedId = this.rig.importedId;
    final Task<Void> task = new Task<>() {
      @Override
      protected Void call() throws Exception {
        StudioSkinPromotion.promote(OptimizerComparisonPanel.this.intake, OptimizerComparisonPanel.this.files, mode, chosen, OptimizerComparisonPanel.this.openedCalibration,
          () -> cancelRequest.get() || OptimizerComparisonPanel.this.closed.get());
        return null;
      }
    };
    task.setOnSucceeded(e -> {
      if(this.closed.get()) {
        return;
      }
      this.working = false;
      this.baseJoints = null;
      this.baseWeights = null;
      this.cancel.setDisable(true);
      this.phase.setText("");
      if(!confirmed.equals(this.view.authoringStamp()) && !this.view.importConfirmDiscard("reopen the character")) {
        this.status.setText("Applied. The character was not reopened, so your newer edits are kept. Reopen the character when you are ready.");
        return;
      }
      this.status.setText("Applied. Reopening the character...");
      try {
        this.view.openPreparedImportedCharacter(StudioCharacterIntake.calibratedRigDir(this.intake), importedId);
      } catch(final Exception ex) {
        this.status.setText("Applied, but the character could not be reopened: " + ex.getMessage());
      }
    });
    task.setOnFailed(e -> {
      if(this.closed.get()) {
        return;
      }
      this.finishRun();
      this.restorePreview();
      this.setSelectorEnabled(this.comparison != null);
      this.refreshAccept();
      final Throwable ex = task.getException();
      this.status.setText(ex instanceof CancellationException ? "Cancelled before anything was written. The calibration is unchanged."
        : "Not applied: " + (ex == null ? "unknown error" : ex.getMessage()));
    });
    final Thread t = new Thread(task, "optimizer-apply");
    t.setDaemon(true);
    t.start();
  }
}
