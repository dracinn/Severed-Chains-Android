package legend.game.posestudio;

import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phase 12B.2: the "Diagnostics" inspector tab of a calibrated imported character. It analyses the animation that is loaded (with the user's corrections, if any) or all of the character's original
 * battle animations, lists what was found, jumps to the frame and joint of a finding, and compares the corrected animation with the saved baseline analysis. Analysis runs on a background thread on
 * private snapshots, reports progress, can be cancelled, and never changes a pose, a key or a weight: correcting is done with the existing editing tools. Reports are saved automatically next to the
 * character's project data (see {@link StudioDiagnosticsStore}).
 *
 * <p>One panel for the three experience levels: Beginner sees plain sentences and a next action, Intermediate adds frame, joint and region details, the baseline comparison and the main thresholds,
 * Advanced adds the measurements, every threshold, fingerprints and the export of the results. Only visibility and wording differ.
 */
final class StudioDiagnosticsPanel {
  static final String REPLAY_BASELINE_VARIANT = "replay-baseline";

  /** A finding as listed, with how it relates to the baseline when a comparison exists. */
  record Row(StudioAnimDiagnostics.Finding finding, String tag) { }

  /** One analysed original clip of the inventory. */
  record ClipRow(StudioDiagnosticsStore.ClipOutcome outcome) {
    @Override
    public String toString() {
      final var o = this.outcome;
      if(!o.ok()) {
        return o.spec().label() + " · Unavailable";
      }
      return o.spec().label() + " · " + findingCount(o.result());
    }
  }

  private static String findingCount(final StudioAnimDiagnostics.Result result) {
    final int defects = result.count(StudioAnimDiagnostics.Kind.DEFINITE);
    final int warnings = result.count(StudioAnimDiagnostics.Kind.HEURISTIC);
    return defects == 0 && warnings == 0 ? "No findings"
      : defects + (defects == 1 ? " defect, " : " defects, ") + warnings + (warnings == 1 ? " warning" : " warnings");
  }

  private record Bundle(StudioAnimDiagnostics.Result result, StudioAnimDiagnostics.Result baseline, StudioAnimDiagnostics.Comparison comparison, Path saved) { }

  private final PoseStudioView view;
  private final StudioRig rig;
  private final Path intakeDir;
  private final StudioNativeProfiles.Profile profile;
  private final Path files;
  private final String profileIdentity;
  private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
    final Thread t = new Thread(r, "pose-studio-diagnostics");
    t.setDaemon(true);
    return t;
  });
  private StudioAnimDiagnostics.Prepared prepared;
  final StudioAnimDiagnostics.Config cfg = new StudioAnimDiagnostics.Config();
  final SimpleBooleanProperty running = new SimpleBooleanProperty();
  private ProgressTask<?> activeTask;
  private boolean currentClipAnalysis;
  private boolean disposed;
  private boolean populating;

  final Button analyze = new Button("Analyze this animation");
  final Button analyzeAll = new Button("Analyze all original animations");
  final Button cancelButton = new Button("Cancel");
  final Button previous = new Button("Previous finding");
  final Button next = new Button("Next finding");
  final Button openClip = new Button("Open animation in timeline");
  final Button previewFixes = new Button("Preview safe fixes...");
  final Button exportButton = new Button("Export results...");
  final ProgressBar progress = new ProgressBar(0);
  final Label status = new Label();
  final Label batchSummary = new Label();
  final Label summary = new Label();
  final javafx.scene.control.CheckBox deep = new javafx.scene.control.CheckBox("Deep body contact scan (slower)");
  final javafx.scene.control.CheckBox nativeGroup = new javafx.scene.control.CheckBox();
  private final List<Row> secondary = new ArrayList<>();
  final Label shadowSummary = new Label();
  final Label comparison = new Label();
  final ListView<Row> findings = new ListView<>();
  final ListView<ClipRow> inventory = new ListView<>();
  final Label detail = new Label();
  final TextArea technical = new TextArea();
  final Spinner<Integer> stretchWarn = new Spinner<>(1, 100000, 20);
  final Spinner<Integer> samplesPerKey = new Spinner<>(1, 4, 2);
  final Spinner<Double> rotationStep = new Spinner<>(30.0, 180.0, 170.0, 5.0);
  final Spinner<Double> slideTravel = new Spinner<>(0.01, 1.0, 0.06, 0.01);
  private final Tab resultsTab = new Tab("Findings");
  private final TabPane sections = new TabPane();

  private StudioAnimDiagnostics.Result current;
  private StudioAnimDiagnostics.Result baseline;
  private StudioAutoFix.AutoFixPlan lastPlan;
  java.util.function.Function<StudioAutoFix.AutoFixPlan, Boolean> fixConfirmHandler;
  private boolean currentProduction;
  private List<StudioDiagnosticsStore.ClipOutcome> lastInventory = List.of();

  StudioDiagnosticsPanel(final PoseStudioView view, final StudioRig rig) {
    this.view = view;
    this.rig = rig;
    this.intakeDir = StudioDiagnosticsStore.intakeDirOf(rig);
    this.files = StudioNativeReference.locateGameFiles();
    StudioNativeProfiles.Profile p = null;
    String identity = "";
    if(this.intakeDir != null) {
      try {
        final var d = StudioCharacterProfile.read(this.intakeDir);
        if(d != null) {
          p = StudioNativeProfiles.byId(d.originalCharacter);
          identity = d.identity();
        } else {
          p = StudioNativeProfiles.byId(StudioCharacterIntake.open(this.intakeDir).profileId);
        }
      } catch(final IOException | RuntimeException e) {
        // the panel then says what is missing
      }
    }
    this.profile = p;
    this.profileIdentity = identity;
  }

  // ---- layout ---------------------------------------------------------------------------------------------------------------------------------------------------------

  VBox build() {
    this.analyze.setMaxWidth(Double.MAX_VALUE);
    this.analyzeAll.setMaxWidth(Double.MAX_VALUE);
    this.analyze.setTooltip(PoseStudioView.tip("Checks the animation that is loaded now, including your corrections. Run it again after correcting to see what changed."));
    this.analyzeAll.setTooltip(PoseStudioView.tip("Checks every original animation of this character that the game files provide (idle, standard clips, retail Additions). It can take a minute; you can cancel."));
    this.cancelButton.setDisable(true);
    this.cancelButton.setTooltip(PoseStudioView.tip("Stops the analysis that is running. A cancelled analysis is not saved."));
    this.progress.setPrefWidth(90);
    this.progress.visibleProperty().bind(this.running);
    this.progress.managedProperty().bind(this.running);
    this.cancelButton.visibleProperty().bind(this.running);
    this.cancelButton.managedProperty().bind(this.running);
    this.status.setWrapText(true);
    this.status.setStyle("-fx-font-size: 11px;");
    this.summary.setWrapText(true);
    this.summary.setStyle("-fx-font-weight: bold;");
    this.batchSummary.setWrapText(true);
    this.status.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    this.summary.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    this.batchSummary.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    this.comparison.setWrapText(true);
    this.comparison.setStyle("-fx-font-size: 11px;");
    this.comparison.managedProperty().bind(this.comparison.textProperty().isNotEmpty());
    this.comparison.visibleProperty().bind(this.comparison.managedProperty());
    this.findings.setMinHeight(40);
    this.findings.setPrefHeight(100);
    this.findings.setAccessibleText("Findings for the selected report");
    this.findings.setPlaceholder(new Label("Select an analyzed animation."));
    this.findings.setCellFactory(lv -> new ListCell<>() {
      @Override
      protected void updateItem(final Row r, final boolean empty) {
        super.updateItem(r, empty);
        setText(empty || r == null ? null : StudioDiagnosticsPanel.this.describe(r));
        setWrapText(true);
        setPrefWidth(0);
      }
    });
    this.findings.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
      if(!this.populating && b != null) {
        this.jumpTo(b.finding());
      }
      this.refreshNavigation();
    });
    this.inventory.setMinHeight(52);
    this.inventory.setPrefHeight(72);
    this.inventory.setAccessibleText("Original animation reports");
    this.inventory.setPlaceholder(new Label("Run Analyze all original animations."));
    this.inventory.setCellFactory(lv -> new ListCell<>() {
      @Override
      protected void updateItem(final ClipRow row, final boolean empty) {
        super.updateItem(row, empty);
        setText(empty || row == null ? null : row.toString());
        setWrapText(true);
        setPrefWidth(0);
      }
    });
    this.inventory.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
      if(!this.populating) {
        this.inspectInventoryRow(b);
      }
      this.refreshNavigation();
    });
    this.openClip.setDisable(true);
    this.openClip.setMaxWidth(Double.MAX_VALUE);
    this.openClip.setTooltip(PoseStudioView.tip("Loads the selected original into the timeline. Select a finding to seek once the matching animation is loaded."));
    this.openClip.setOnAction(e -> this.openSelectedClip());
    this.previewFixes.setDisable(true);
    this.previewFixes.setMaxWidth(Double.MAX_VALUE);
    this.previewFixes.setTooltip(PoseStudioView.tip("Computes a non-destructive dry-run preview of safe body-joint fixes (invalid authored values and isolated correction-only spikes). Nothing changes until you confirm Apply."));
    this.previewFixes.setOnAction(e -> this.previewSafeFixes());
    this.previous.setOnAction(e -> this.step(-1));
    this.next.setOnAction(e -> this.step(1));
    this.previous.setTooltip(PoseStudioView.tip("Select the previous finding. Animation findings seek only in a matching open clip."));
    this.next.setTooltip(PoseStudioView.tip("Select the next finding. Animation findings seek only in a matching open clip."));
    this.analyze.setOnAction(e -> this.analyzeCurrent());
    this.analyzeAll.setOnAction(e -> this.analyzeInventory());
    this.cancelButton.setOnAction(e -> this.cancelRequest());
    this.detail.setWrapText(true);
    this.detail.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    this.detail.setAccessibleText("Selected finding measurements");
    this.technical.setEditable(false);
    this.technical.setWrapText(true);
    this.technical.setPrefRowCount(8);
    this.technical.setStyle("-fx-font-family: monospace; -fx-font-size: 10px;");
    this.exportButton.setMaxWidth(Double.MAX_VALUE);
    this.exportButton.setTooltip(PoseStudioView.tip("Writes the inventory results (counts, fingerprints, thresholds) as JSON and a text summary into this character's diagnostics folder."));
    this.exportButton.setOnAction(e -> this.exportResults());

    final FlowPane nav = new FlowPane(6, 4, this.previous, this.next);
    final Label cfgTitle = new Label("Threshold settings · distances are fractions of body height");
    cfgTitle.setWrapText(true);
    cfgTitle.setStyle("-fx-font-size: 11px;");
    final VBox cfgBox = new VBox(4, cfgTitle,
      labelled("Joint turn between two frames (degrees):", this.rotationStep),
      labelled("Stretched triangle edges to report:", this.stretchWarn),
      labelled("Planted-foot drift to report:", this.slideTravel),
      labelled("Poses checked between frames:", this.samplesPerKey));
    for(final Spinner<?> s : List.of(this.rotationStep, this.stretchWarn, this.slideTravel, this.samplesPerKey)) {
      s.setEditable(true);
      s.setPrefWidth(95);
    }
    final Label techTitle = new Label("Measurements and report provenance");
    techTitle.setStyle("-fx-font-size: 11px;");
    final VBox techBox = new VBox(4, techTitle, this.exportButton, this.technical);
    VBox.setVgrow(this.technical, Priority.ALWAYS);
    final VBox invBox = new VBox(4, this.batchSummary, this.openClip, this.inventory);

    this.view.tagForImport(cfgBox, ExperienceMode.INTERMEDIATE, "diagnostics.thresholds");
    this.view.tagForImport(techBox, ExperienceMode.ADVANCED, "diagnostics.technical");
    final VBox comparisonBox = new VBox(this.comparison);
    this.view.tagForImport(comparisonBox, ExperienceMode.BEGINNER, "diagnostics.comparison");
    this.view.addModeRule(() -> {
      this.findings.refresh();
      this.refreshDetail();
    });
    this.view.tagForImport(this.analyzeAll, ExperienceMode.BEGINNER, "diagnostics.analyzeAll");
    this.view.tagForImport(invBox, ExperienceMode.BEGINNER, "diagnostics.inventory");

    nativeGroup.setManaged(false);
    nativeGroup.setVisible(false);
    nativeGroup.setOnAction(e -> {
      if(nativeGroup.isSelected()) findings.getItems().addAll(secondary);
      else findings.getItems().removeAll(secondary);
      refreshNavigation();
    });
    shadowSummary.setWrapText(true);
    shadowSummary.managedProperty().bind(shadowSummary.visibleProperty());
    shadowSummary.setVisible(false);
    final VBox results = new VBox(4, invBox, this.summary, shadowSummary, this.previewFixes, nativeGroup, this.findings, nav, comparisonBox, this.detail);
    VBox.setVgrow(this.findings, Priority.ALWAYS);
    this.resultsTab.setContent(sectionScroll(results, true));
    final FlowPane analysis = new FlowPane(6, 4, this.analyzeAll, this.analyze, this.cancelButton, this.progress);
    final Tab analyzeTab = new Tab("Analyze", sectionScroll(new VBox(6, analysis, deep, this.status, cfgBox), false));
    final Tab reportTab = new Tab("Report & export", techBox);
    this.sections.getTabs().setAll(analyzeTab, this.resultsTab);
    this.sections.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
    this.sections.setAccessibleText("Diagnostics sections");
    this.view.addModeRule(() -> {
      final var mode = this.view.experienceMode();
      final List<Tab> visible = mode == ExperienceMode.ADVANCED ? List.of(analyzeTab, this.resultsTab, reportTab)
        : List.of(analyzeTab, this.resultsTab);
      if(!this.sections.getTabs().equals(visible)) {
        final Tab selected = this.sections.getSelectionModel().getSelectedItem();
        this.sections.getTabs().setAll(visible);
        this.sections.getSelectionModel().select(visible.contains(selected) ? selected : this.resultsTab);
      }
    });
    final VBox box = new VBox(this.sections);
    VBox.setVgrow(this.sections, Priority.ALWAYS);
    box.setPadding(new Insets(4, 6, 4, 6));
    if(this.intakeDir == null || this.profile == null) {
      this.analyze.setDisable(true);
      this.analyzeAll.setDisable(true);
      this.status.setText("Diagnostics need a calibrated imported character with its saved folder.");
    } else if(this.files == null) {
      this.analyzeAll.setDisable(true);
      this.status.setText("The game's extracted files were not found, so only the loaded animation can be analysed (set -Dposestudio.gameFiles).");
    } else {
      this.status.setText("Load an animation in the Imported tab, then analyze it; or analyze all original animations.");
    }
    this.running.addListener((o, a, b) -> {
      this.analyze.setDisable(b || this.intakeDir == null || this.profile == null);
      this.analyzeAll.setDisable(b || this.files == null || this.intakeDir == null || this.profile == null);
      this.cancelButton.setDisable(!b);
      this.refreshNavigation();
    });
    this.refreshNavigation();
    this.refreshDetail();
    this.refreshTechnical();
    return box;
  }

  private static ScrollPane sectionScroll(final VBox content, final boolean fill) {
    content.setPadding(new Insets(4));
    final ScrollPane pane = new ScrollPane(content);
    pane.setFitToWidth(true);
    pane.setFitToHeight(fill);
    pane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    return pane;
  }

  private static HBox labelled(final String text, final javafx.scene.Node n) {
    final Label l = new Label(text);
    l.setStyle("-fx-font-size: 11px;");
    l.setWrapText(true);
    l.setPrefWidth(185);
    l.setLabelFor(n);
    final HBox h = new HBox(6, l, n);
    h.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
    return h;
  }

  // ---- wording by experience level ---------------------------------------------------------------------------------------------------------------------------------------------

  String describe(final Row r) {
    final var f = r.finding();
    final String tag = r.tag().isEmpty() ? "" : "[" + r.tag() + "] ";
    final String kind = f.isDefinite() ? "DEFECT" : "warning";
    return switch(this.view.experienceMode()) {
      case BEGINNER -> tag + (f.isDefinite() ? "Technical defect" : "Heuristic warning")
        + (f.startKey() < 0 ? " · Model" : " · Animation") + " · " + f.plain();
      case INTERMEDIATE -> tag + kind + " | " + (f.startKey() < 0 ? "model" : f.startKey() == f.endKey() ? "frame " + f.startKey() : "frames " + f.startKey() + "-" + f.endKey()) + " | "
        + (f.jointName().isEmpty() ? f.region() : f.jointName()) + " | " + f.code().label;
      case ADVANCED -> tag + f.id() + " | " + kind + " | " + String.format(Locale.ROOT, "%.4f", f.value()) + " (limit " + String.format(Locale.ROOT, "%.4f", f.threshold()) + " " + f.unit() + ")";
    };
  }

  private void refreshDetail() {
    final Row r = this.findings.getSelectionModel().getSelectedItem();
    if(r == null) {
      this.detail.setText("");
      return;
    }
    final var f = r.finding();
    final StringBuilder sb = new StringBuilder(f.plain()).append("\n\nWhat you can do: ").append(f.action()).append("\n");
    if(this.view.experienceMode().atLeast(ExperienceMode.INTERMEDIATE)) {
      sb.append("\nKind: ").append(f.kind().label).append(f.startKey() >= 0 ? "\nFrames: " + f.startKey() + " to " + f.endKey() + " (open first: " + f.peakKey() + ")" : "\nAbout the model, not one frame")
        .append(f.jointName().isEmpty() ? "" : "\nJoint: " + f.jointName()).append(f.region().isEmpty() ? "" : "\nRegion: " + f.region()).append('\n');
    }
    if(this.view.experienceMode().atLeast(ExperienceMode.INTERMEDIATE)) {
      sb.append("\nMeasured: ").append(String.format(Locale.ROOT, "%.4f", f.value())).append(" ").append(f.unit()).append(", threshold ").append(String.format(Locale.ROOT, "%.4f", f.threshold())).append("\n")
        .append(f.detail()).append('\n');
    }
    if(this.view.experienceMode() == ExperienceMode.ADVANCED) {
      sb.append("Id: ").append(f.id()).append('\n');
    }
    if(f.startKey() >= 0 && !this.matchesLoadedClip(this.current)) {
      sb.append("\nOpen the matching animation in the timeline to seek to this finding.");
    }
    sb.append("\nWarnings are measurements to inspect. A strike, jump or release may cross a threshold.");
    this.detail.setText(sb.toString());
  }

  private void refreshTechnical() {
    final StringBuilder sb = new StringBuilder();
    sb.append("diagnostics version ").append(StudioAnimDiagnostics.VERSION).append('\n');
    sb.append("character ").append(this.rig.importedId).append('\n').append("profile ").append(this.profileIdentity.isEmpty() ? "(none)" : this.profileIdentity).append('\n');
    sb.append("rig fingerprint ").append(this.rig.rigFingerprint).append('\n');
    if(this.current != null) {
      sb.append("clip ").append(this.current.clipLabel).append(" (").append(this.current.variant).append("), ").append(this.current.keys).append(" frames, ").append(this.current.samples).append(" poses\n");
      sb.append("input fingerprint ").append(this.current.inputFingerprint).append('\n').append("result fingerprint ").append(this.current.fingerprint).append('\n');
      this.current.measures.forEach((k, v) -> sb.append(String.format(Locale.ROOT, "  %-40s %.4f%n", k, v)));
      this.current.notes.forEach(n -> sb.append("note: ").append(n).append('\n'));
    }
    sb.append("thresholds ").append(this.current == null ? this.cfg.toJson() : this.current.config.toJson()).append('\n');
    this.technical.setText(sb.toString());
  }

  // ---- analysis -------------------------------------------------------------------------------------------------------------------------------------------------------------

  private void readConfig() {
    this.cfg.deepCollision = deep.isSelected();
    this.cfg.rotationStepDeg = this.rotationStep.getValue();
    this.cfg.stretchWarnEdges = this.stretchWarn.getValue();
    this.cfg.slideHeights = this.slideTravel.getValue();
    this.cfg.samplesPerKey = this.samplesPerKey.getValue();
    if(this.cfg.slideHeights >= this.cfg.slideMaxHeights) {
      this.cfg.slideMaxHeights = this.cfg.slideHeights * 4;
    }
  }

  /** A short file-name label of the loaded clip: its file name, else its Addition and slot. */
  private String labelOf(final StudioClip clip) {
    final Path f = this.view.clipFileForDiagnostics();
    if(f != null) {
      return f.getFileName().toString().replaceAll("\\.anim\\.json$|\\.json$", "");
    }
    return clip.additionId.isEmpty() ? "clip-" + clip.slot : clip.additionId + "-" + clip.slot;
  }

  private StudioAnimDiagnostics.Context context() {
    final var w = this.view.weaponForDiagnostics();
    final StudioAnimDiagnostics.GripReference grip = w != null && w.handJoint != null ? new StudioAnimDiagnostics.GripReference(w.handJoint, w.handPoint.clone()) : null;
    return new StudioAnimDiagnostics.Context(StudioDiagnosticsStore.unmappedJoints(this.rig, this.intakeDir), grip);
  }

  private synchronized StudioAnimDiagnostics.Prepared prepared() {
    if(this.prepared == null) {
      this.prepared = new StudioAnimDiagnostics.Prepared(this.rig);
    }
    return this.prepared;
  }

  private void begin(final String text) {
    this.running.set(true);
    this.progress.progressProperty().unbind();
    this.progress.setProgress(0);
    this.status.setText(text);
  }

  private static StudioAnimDiagnostics.Progress range(StudioAnimDiagnostics.Progress parent,double start,double length) {
    return new StudioAnimDiagnostics.Progress() {
      public boolean cancelled() { return parent.cancelled(); }
      public void update(double fraction,String text) {
        if(fraction<1) parent.update(start+length*fraction,text);
      }
    };
  }

  private StudioAnimDiagnostics.Progress progressFor(final ProgressTask<?> task) {
    return new StudioAnimDiagnostics.Progress() {
      @Override
      public void update(final double fraction, final String text) {
        task.push(fraction, text);
      }

      @Override
      public boolean cancelled() {
        return task.cancellationRequested();
      }
    };
  }

  /** A task that can report progress from its own body. */
  private abstract static class ProgressTask<T> extends Task<T> {
    private volatile boolean cancelRequested;
    private boolean publishing;

    boolean cancellationRequested() {
      return this.cancelRequested || this.isCancelled();
    }

    synchronized boolean requestCancellation() {
      if(this.publishing) {
        return false;
      }
      this.cancelRequested = true;
      return true;
    }

    synchronized boolean beginPublication() {
      if(this.cancellationRequested()) {
        return false;
      }
      this.publishing = true;
      return true;
    }

    void push(final double fraction, final String text) {
      this.updateProgress(fraction, 1.0);
      this.updateMessage(text);
    }
  }

  /** Cancels a clip-specific analysis and invalidates its findings when a new document takes over. */
  void documentChanged() {
    if(this.currentClipAnalysis) {
      this.cancelActiveTask();
      this.status.setText("Analysis cancelled because another animation was opened.");
    }
    this.inspectInventoryRow(this.inventory.getSelectionModel().getSelectedItem());
  }

  void dispose() {
    if(!this.disposed) {
      this.disposed = true;
      this.cancelActiveTask();
      this.executor.shutdownNow();
    }
  }

  private void cancelActiveTask() {
    final ProgressTask<?> task = this.activeTask;
    if(task != null) {
      this.finishTask();
      task.cancel(true);
    }
  }

  private void finishTask() {
    this.activeTask = null;
    this.currentClipAnalysis = false;
    this.progress.progressProperty().unbind();
    this.running.set(false);
  }

  static boolean shouldOmitGrip(boolean corrected, StudioAnimDiagnostics.Context supplied, ReplaySampler source) {
    return corrected && supplied != null && supplied.grip() != null && !source.gripObservable();
  }

  /** Analyses the loaded animation (with the corrections of the correction layer). Returns false when nothing could be started. */
  boolean analyzeCurrent() {
    if(this.disposed || this.running.get() || this.intakeDir == null || this.profile == null) {
      return false;
    }
    final StudioClip clip = this.view.clip();
    if(clip == null) {
      this.status.setText("There is no animation loaded. Choose one in the Imported tab first.");
      return false;
    }
    this.readConfig();
    final StudioAnimDiagnostics.Config config = this.cfg.copy();
    final boolean corrected = !this.view.correctionLayer().keyframes.isEmpty();
    final String label = this.labelOf(clip);
    final StudioClip snap = StudioAnimDiagnostics.snapshot(clip);
    final var weapon=this.view.weaponForDiagnostics();
    final var nativeSource=new ReplaySampler(this.rig,snap,null,weapon);
    final var source=corrected ? new ReplaySampler(this.rig,snap,this.view.correctionLayer(),weapon) : nativeSource;
    final var supplied=this.context();
    final boolean gripOmitted = shouldOmitGrip(corrected, supplied, source);
    final var ctx = gripOmitted ? new StudioAnimDiagnostics.Context(supplied.unmappedJoint(), null) : supplied;
    this.begin("Analysing " + label + (corrected ? " with your corrections..." : "..."));
    final ProgressTask<Bundle> task = new ProgressTask<>() {
      @Override
      protected Bundle call() throws Exception {
        final StudioAnimDiagnostics.Progress prog = StudioDiagnosticsPanel.this.progressFor(this);
        final var r = StudioAnimDiagnostics.analyzeClip(StudioDiagnosticsPanel.this.prepared(), snap, source, label, corrected ? "corrected" : REPLAY_BASELINE_VARIANT, config, ctx, StudioDiagnosticsPanel.this.profileIdentity,
            range(prog,0,corrected?.5:1));
        if(gripOmitted && r.shadow != null) {
          r.shadow.coverage.add("GRIP_NOT_CHECKED");
        }
        if(!r.complete) {
          return new Bundle(r, null, null, null);
        }
        StudioAnimDiagnostics.Result base = null;
        StudioAnimDiagnostics.Comparison cmp = null;
        if(corrected) {
          base = StudioDiagnosticsStore.load(StudioDiagnosticsPanel.this.intakeDir, label, REPLAY_BASELINE_VARIANT);
          if(!StudioAnimDiagnostics.reusableBaseline(base,r,nativeSource,StudioDiagnosticsPanel.this.rig,config,ctx,StudioDiagnosticsPanel.this.profileIdentity)) {
            // no usable baseline for this clip, calibration and thresholds: analyse the original now
            base = StudioAnimDiagnostics.analyzeClip(StudioDiagnosticsPanel.this.prepared(), snap, nativeSource, label, REPLAY_BASELINE_VARIANT, config, ctx, StudioDiagnosticsPanel.this.profileIdentity,range(prog,.5,.5));
            if(base.complete && !this.cancellationRequested()) {
              StudioDiagnosticsStore.save(StudioDiagnosticsPanel.this.intakeDir, base);
            }
          }
          if(base.complete) {
            cmp = StudioAnimDiagnostics.compare(base, r);
          }
        }
        if(!this.cancellationRequested()) prog.update(1,"Done");
        final Path saved = this.cancellationRequested() ? null : StudioDiagnosticsStore.save(StudioDiagnosticsPanel.this.intakeDir, r);
        return new Bundle(r, base, cmp, saved);
      }
    };
    this.attach(task, true, this::showBundle);
    return true;
  }

  /** Analyses all original clips of the character. */
  boolean analyzeInventory() {
    if(this.disposed || this.running.get() || this.intakeDir == null || this.profile == null || this.files == null) {
      return false;
    }
    this.readConfig();
    final StudioAnimDiagnostics.Config config = this.cfg.copy();
    final StudioAnimDiagnostics.Context ctx = this.context();
    this.begin("Analysing all original animations...");
    final ProgressTask<List<StudioDiagnosticsStore.ClipOutcome>> task = new ProgressTask<>() {
      @Override
      protected List<StudioDiagnosticsStore.ClipOutcome> call() throws Exception {
        final var out = StudioDiagnosticsStore.analyzeInventory(StudioDiagnosticsPanel.this.rig, StudioDiagnosticsPanel.this.profile, StudioDiagnosticsPanel.this.files,
          StudioDiagnosticsPanel.this.rig.rigDir.resolveSibling("clips"), config, ctx, StudioDiagnosticsPanel.this.profileIdentity, StudioDiagnosticsPanel.this.progressFor(this));
        if(!this.beginPublication()) {
          return out;
        }
        for(final var o : out) {
          if(this.isCancelled()) {
            break;
          }
          if(o.ok()) {
            StudioDiagnosticsStore.save(StudioDiagnosticsPanel.this.intakeDir, o.result());
          }
        }
        return out;
      }
    };
    this.attach(task, false, out -> {
      if(task.cancellationRequested()) {
        this.status.setText("Cancelled. Previous reports remain available.");
        return;
      }
      this.lastInventory = out;
      this.populating = true;
      this.inventory.getItems().setAll(out.stream().map(ClipRow::new).toList());
      this.inventory.getSelectionModel().clearSelection();
      this.populating = false;
      final long analyzed = out.stream().filter(StudioDiagnosticsStore.ClipOutcome::ok).count();
      final long withFindings = out.stream().filter(o -> o.ok() && !o.result().findings.isEmpty()).count();
      final long unavailable = out.size() - analyzed;
      this.batchSummary.setText(analyzed + " analyzed · " + withFindings + " with findings"
        + (unavailable == 0 ? "" : " · " + unavailable + " unavailable"));
      this.status.setText("Select an animation report to inspect its findings.");
      this.inspectInventoryRow(null);
      this.sections.getSelectionModel().select(this.resultsTab);
    });
    return true;
  }

  private <T> void attach(final ProgressTask<T> task, final boolean currentClip, final java.util.function.Consumer<T> onDone) {
    this.activeTask = task;
    this.currentClipAnalysis = currentClip;
    this.progress.progressProperty().bind(task.progressProperty());
    task.messageProperty().addListener((o, a, b) -> {
      if(b != null && this.activeTask == task) {
        this.status.setText(b);
      }
    });
    task.setOnSucceeded(e -> {
      if(this.activeTask == task) {
        this.progress.progressProperty().unbind();
        this.progress.setProgress(task.cancellationRequested() ? 0 : 1);
        try {
          onDone.accept(task.getValue());
        } finally {
          this.finishTask();
        }
      }
    });
    task.setOnFailed(e -> {
      if(this.activeTask == task) {
        this.finishTask();
        this.progress.setProgress(0);
        final Throwable t = task.getException();
        this.status.setText("The analysis failed: " + (t == null ? "unknown error" : t.getMessage()));
      }
    });
    task.setOnCancelled(e -> {
      if(this.activeTask == task) {
        this.finishTask();
      }
    });
    this.executor.execute(task);
  }

  private void showBundle(final Bundle b) {
    if(!b.result().complete || b.saved() == null) {
      this.status.setText("Cancelled. The incomplete analysis was not saved or compared.");
      this.summary.setText("Analysis cancelled.");
      return;
    }
    this.populating = true;
    this.inventory.getSelectionModel().clearSelection();
    this.populating = false;
    this.currentProduction = this.view.clip().isProduction();
    this.showReport(b.result(), b.baseline(), b.comparison(), b.result().clipLabel, true);
    this.status.setText("Done in " + b.result().samples + " poses. Saved in this character’s diagnostics folder.");
    this.sections.getSelectionModel().select(this.resultsTab);
  }

  void showShadow(ShadowReport shadow) {
    shadowSummary.setVisible(shadow!=null);
    if(shadow==null) return;
    String mode=shadow.coverage.contains("PROJECT_ONLY")?"Project only · game replay unavailable"
        :shadow.coverage.contains("REPLAY_EVALUATED")?"Replay evaluated":"Advisory measurements";
    if(!shadow.droppedChannels.isEmpty()) mode+="\nExcluded from replay · "+String.join(", ",shadow.droppedChannels);
    if(shadow.coverage.contains("SHADOW_FAILED")) mode+="\nAdvisory analysis failed · legacy findings retained";
    if(shadow.coverage.contains("ROOT_CONTACT_INELIGIBLE")) mode+="\nSkin constraints unmodeled · root/contact fidelity not verified";
    if(shadow.coverage.contains("GRIP_NOT_CHECKED") || shadow.coverage.contains("GRIP_UNOBSERVABLE"))
      mode+="\nCorrected clip · grip not checked (unsupported prop, unsupported correction calibration or field root shift)";
    shadowSummary.setText(mode+"\n"+shadow.events.size()+" observations"
        +(shadow.coverage.contains("GROUND_COVERAGE_UNKNOWN")?" · support unknown":"")
        +(!shadow.cacheable()?" · incomplete":""));
    String tip=String.join(", ",shadow.coverage)+"\n"+shadow.metrics.entrySet().stream().limit(12).toList()
        +"\n"+shadow.events.entrySet().stream().limit(12).toList();
    shadowSummary.setTooltip(new Tooltip(tip.length()>1200?tip.substring(0,1199)+"…":tip));
  }

  private void showReport(final StudioAnimDiagnostics.Result r, final StudioAnimDiagnostics.Result base,
                          final StudioAnimDiagnostics.Comparison cmp, final String label, final boolean seek) {
    this.current = r;
    this.baseline = base;
    final List<Row> rows = new ArrayList<>();
    secondary.clear();
    nativeGroup.setSelected(false);
    for(final var f : r.findings) {
      String tag = "";
      if(cmp != null) {
        tag = cmp.introduced().contains(f) ? "NEW" : "STILL";
      }
      String cause = r.shadow==null ? null : r.shadow.collapsedCause(f);
      if(r.shadow!=null && "ANGLE_MATCH_REVIEW_REQUIRED".equals(r.shadow.sources.get(f.id())))
        tag=(tag+" Review · native angle only").trim();
      if(cause==null) rows.add(new Row(f, tag));
      else secondary.add(new Row(f, (tag+" "+cause).trim()));
    }
    if(cmp != null) {
      for(final var f : cmp.resolved()) {
        rows.add(new Row(f, "RESOLVED"));
      }
    }
    this.populating = true;
    nativeGroup.setText("Show native-supported motion ("+secondary.size()+")");
    nativeGroup.setVisible(!secondary.isEmpty());
    nativeGroup.setManaged(!secondary.isEmpty());
    showShadow(r.shadow);
    this.findings.getItems().setAll(rows);
    this.findings.getSelectionModel().select(rows.isEmpty() ? -1 : 0);
    this.findings.scrollTo(0);
    this.populating = false;
    this.summary.setText(label + (r.variant.equals("corrected") ? " (corrected)" : " (original)") + " · " + findingCount(r));
    this.findings.setPlaceholder(new Label("This report has no findings."));
    this.comparison.setText(cmp != null ? "Compared with the original: " + cmp.plain()
      : r.variant.equals("corrected") ? "No comparison was possible." : "");
    this.refreshTechnical();
    this.refreshNavigation();
    if(seek && !rows.isEmpty()) {
      this.jumpTo(rows.get(0).finding());
    } else {
      this.refreshDetail();
    }
  }

  private void inspectInventoryRow(final ClipRow row) {
    this.currentProduction = false;
    if(row == null) {
      this.clearReport("", "Select an analyzed animation.");
      return;
    }
    final var outcome = row.outcome();
    if(!outcome.ok()) {
      this.clearReport("Animation unavailable · " + outcome.spec().label(), outcome.error());
      return;
    }
    final var analyzed = outcome.result();
    try {
      final var saved = StudioDiagnosticsStore.load(this.intakeDir, analyzed.clipLabel, "native");
      if(saved == null || !saved.complete) {
        this.clearReport("Report unavailable", "Run the batch again to save a complete report.");
      } else if(!saved.fingerprint.equals(analyzed.fingerprint) || !saved.clipSha.equals(analyzed.clipSha)
        || !saved.keyframeFingerprint.equals(analyzed.keyframeFingerprint) || !this.sameCalibration(saved)) {
        this.clearReport("Report is stale", "Run the batch again to refresh the selected report.");
      } else {
        // The completed result retains the full thresholds and notes for this exact saved fingerprint.
        this.showReport(analyzed, null, null, outcome.spec().label(), false);
      }
    } catch(final IOException e) {
      this.clearReport("Report unavailable", e.getMessage());
    }
  }

  private void clearReport(final String title, final String why) {
    this.current = null;
    this.baseline = null;
    secondary.clear();
    nativeGroup.setVisible(false);
    nativeGroup.setManaged(false);
    shadowSummary.setVisible(false);
    this.findings.getItems().clear();
    this.summary.setText(title);
    this.findings.setPlaceholder(new Label(title.isEmpty() ? why : "No report to display."));
    this.detail.setText(title.isEmpty() ? "" : why);
    this.comparison.setText("");
    this.refreshNavigation();
    this.refreshTechnical();
  }

  private boolean sameCalibration(final StudioAnimDiagnostics.Result result) {
    return result.rigFingerprint.equals(this.rig.rigFingerprint) && result.profileIdentity.equals(this.profileIdentity);
  }

  private boolean matchesLoadedClip(final StudioAnimDiagnostics.Result result) {
    return this.matchesClip(result, this.view.clip());
  }

  private boolean matchesClip(final StudioAnimDiagnostics.Result result, final StudioClip clip) {
    return result != null && clip != null && this.sameCalibration(result) && !result.clipSha.isBlank()
      && result.clipSha.equals(clip.clipSha) && result.keyframeFingerprint.equals(clip.keyframeFingerprint)
      && result.keys == clip.keyframeCount() && this.currentProduction == clip.isProduction();
  }

  private boolean canPreviewSafeFixes() {
    if(this.running.get() || this.current == null || !this.matchesLoadedClip(this.current)) {
      return false;
    }
    if(!"corrected".equals(this.current.variant) || this.view.correctionLayer().keyframes.isEmpty()) {
      return false;
    }
    final var shadow = this.current.shadow;
    if(shadow == null || shadow.coverage.contains("PROJECT_ONLY") || shadow.coverage.contains("SHADOW_FAILED")
      || shadow.coverage.contains("JOINT_CAPS_UNMODELED") || shadow.coverage.contains("FOOT_PLANT_UNMODELED")
      || !shadow.droppedChannels.isEmpty()) {
      return false;
    }
    final boolean nonFiniteOnly = this.current.count(StudioAnimDiagnostics.Code.NONFINITE_POSE) > 0
      && shadow.coverage.contains("INVALID_SAMPLE");
    if(!nonFiniteOnly && (this.current.analysisFingerprint == null || this.current.analysisFingerprint.isBlank())) {
      return false;
    }
    for(final var f : this.current.findings) {
      if(f.code() == StudioAnimDiagnostics.Code.NONFINITE_POSE) {
        return true;
      }
      if(f.code() == StudioAnimDiagnostics.Code.ROTATION_SPIKE
        && StudioAutoFix.VERIFIED_BODY_JOINTS.contains(f.jointName())
        && !shadow.sources.containsKey(f.id())) {
        return true;
      }
    }
    return false;
  }

  /** Runs a non-destructive single-clip Stage 2 dry-run plan and opens the confirmation preview. */
  boolean previewSafeFixes() {
    if(this.disposed || this.running.get() || this.intakeDir == null || this.profile == null) {
      return false;
    }
    final StudioClip clip = this.view.clip();
    if(clip == null || !this.canPreviewSafeFixes()) {
      return false;
    }
    this.readConfig();
    final StudioAnimDiagnostics.Config config = this.cfg.copy();
    final String label = this.labelOf(clip);
    final StudioClip snap = StudioAnimDiagnostics.snapshot(clip);
    final StudioCorrectionLayer layerSnap = this.view.correctionLayer().copy();
    final StudioWeapon weapon = this.view.weaponForDiagnostics();
    final StudioAnimDiagnostics.Context supplied = this.context();
    final String expectedFp = this.current != null && !this.current.analysisFingerprint.isBlank()
      ? this.current.analysisFingerprint : null;
    this.begin("Computing safe fix preview for " + label + "...");
    final ProgressTask<StudioAutoFix.AutoFixPlan> task = new ProgressTask<>() {
      @Override
      protected StudioAutoFix.AutoFixPlan call() {
        return StudioAutoFix.plan(
          StudioDiagnosticsPanel.this.prepared(), snap, layerSnap, weapon, label,
          config, supplied, StudioDiagnosticsPanel.this.profileIdentity, expectedFp,
          StudioDiagnosticsPanel.this.progressFor(this));
      }
    };
    this.attach(task, true, plan -> this.handleFixPreview(task, plan));
    return true;
  }

  javafx.scene.control.Dialog<javafx.scene.control.ButtonType> buildFixPreviewDialog(final StudioAutoFix.AutoFixPlan plan) {
    final var dialog = new javafx.scene.control.Dialog<javafx.scene.control.ButtonType>();
    dialog.setTitle("Preview safe fixes");
    dialog.setHeaderText(plan.hasFixes()
      ? "Review proposed changes to the authored correction layer (" + plan.edits().size() + " edit" + (plan.edits().size() == 1 ? "" : "s") + ")"
      : "No eligible safe fixes");
    final var applyType = new javafx.scene.control.ButtonType("Apply", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
    if(plan.hasFixes()) {
      dialog.getDialogPane().getButtonTypes().setAll(applyType, javafx.scene.control.ButtonType.CANCEL);
    } else {
      dialog.getDialogPane().getButtonTypes().setAll(javafx.scene.control.ButtonType.CLOSE);
    }
    final var area = new TextArea(plan.summaryText());
    area.setEditable(false);
    area.setWrapText(true);
    area.setPrefColumnCount(68);
    area.setPrefRowCount(16);
    area.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");
    dialog.getDialogPane().setContent(area);
    dialog.setResizable(true);
    return dialog;
  }

  private void handleFixPreview(final ProgressTask<?> task, final StudioAutoFix.AutoFixPlan plan) {
    if(task.cancellationRequested() || this.disposed || plan == null || this.view.clip() == null
      || (plan.beforeResult() != null && !this.matchesClip(plan.beforeResult(), this.view.clip()))) {
      this.status.setText("Safe fix preview cancelled.");
      return;
    }
    this.lastPlan = plan;
    final boolean applyConfirmed;
    if(this.fixConfirmHandler != null) {
      applyConfirmed = Boolean.TRUE.equals(this.fixConfirmHandler.apply(plan));
    } else {
      final var dialog = this.buildFixPreviewDialog(plan);
      final var chosen = dialog.showAndWait();
      applyConfirmed = plan.hasFixes() && chosen.isPresent()
        && chosen.get().getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE;
    }
    if(!plan.hasFixes()) {
      this.status.setText(plan.eligible() ? "No eligible safe fixes found." : "Auto-fix unavailable: " + plan.eligibilityProblem());
      return;
    }
    if(!applyConfirmed) {
      this.status.setText("Safe fix preview cancelled. No changes were made.");
      return;
    }
    if(!this.view.applyAutoFixPlan(plan)) {
      this.status.setText("Apply refused: the correction layer changed since preview. Re-analyze and preview again.");
      return;
    }
    this.status.setText("Applied " + plan.edits().size() + " safe fix" + (plan.edits().size() == 1 ? "" : "es") + ". Refreshing diagnostics...");
    Platform.runLater(this::analyzeCurrent);
  }

  private void refreshNavigation() {
    final int currentIndex = this.findings.getSelectionModel().getSelectedIndex();
    this.previous.setDisable(currentIndex <= 0);
    this.next.setDisable(currentIndex + 1 >= this.findings.getItems().size());
    final ClipRow row = this.inventory.getSelectionModel().getSelectedItem();
    this.openClip.setDisable(this.running.get() || row == null || row.outcome().result() != this.current || this.current == null);
    this.previewFixes.setDisable(!this.canPreviewSafeFixes());
  }

  // ---- navigation -----------------------------------------------------------------------------------------------------------------------------------------------------------

  /** Moves the playhead to the finding's frame and selects its joint (when it has one). The pose is not changed. */
  void jumpTo(final StudioAnimDiagnostics.Finding f) {
    if(this.matchesLoadedClip(this.current)) {
      if(f.startKey() >= 0) {
        this.view.setPlaying(false);
        this.view.setPlayheadKeyPos(f.peakKey());
      }
      if(f.joint() >= 0 && f.joint() < this.rig.jointCount) {
        this.view.select(f.joint());
      }
    }
    this.refreshDetail();
  }

  void step(final int dir) {
    final int to = this.findings.getSelectionModel().getSelectedIndex() + dir;
    if(to < 0 || to >= this.findings.getItems().size()) {
      return;
    }
    this.findings.getSelectionModel().select(to);
    this.findings.scrollTo(to);
  }

  /** Opens the selected original clip via the editor's document transition guard. */
  void openSelectedClip() {
    final ClipRow row = this.inventory.getSelectionModel().getSelectedItem();
    if(row == null || !row.outcome().ok() || this.running.get()) {
      return;
    }
    try {
      final int selected = this.findings.getSelectionModel().getSelectedIndex();
      this.inspectInventoryRow(row);
      if(this.current == null) {
        return;
      }
      if(!this.matchesLoadedClip(this.current)) {
        final Path file = StudioNativeClips.generate(this.rig.rigDir, this.rig, row.outcome().spec(), this.profile, this.files, this.rig.rigDir.resolveSibling("clips"), this.rig.importedId);
        final StudioClip loaded = StudioClip.parse(this.rig, Files.readString(file));
        if(!this.matchesClip(this.current, loaded)) {
          this.clearReport("Report is stale", "The original clip changed. Reanalyze before opening it from this report.");
          return;
        }
        if(!this.view.loadClip(file)) {
          return;
        }
      }
      this.status.setText("Opened " + row.outcome().spec().label() + ".");
      if(selected >= 0 && selected < this.findings.getItems().size()) {
        this.populating = true;
        this.findings.getSelectionModel().select(selected);
        this.populating = false;
        this.findings.scrollTo(selected);
        this.jumpTo(this.findings.getItems().get(selected).finding());
      }
    } catch(final IOException | RuntimeException e) {
      this.clearReport("Could not open the animation", e.getMessage());
    }
  }

  // ---- export -----------------------------------------------------------------------------------------------------------------------------------------------------------------

  /** Writes the inventory summary (JSON and text) next to the per-clip reports. */
  Path exportResults() {
    if(this.intakeDir == null || this.lastInventory.isEmpty()) {
      this.status.setText("Analyze all original animations first; there is nothing to export yet.");
      return null;
    }
    try {
      final Path dir = StudioDiagnosticsStore.dirOf(this.intakeDir);
      Files.createDirectories(dir);
      final Path json = dir.resolve("inventory-summary.json");
      final String text = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(StudioDiagnosticsStore.inventoryJson(this.lastInventory, this.rig.rigFingerprint, this.profileIdentity));
      Files.writeString(json, text, java.nio.charset.StandardCharsets.UTF_8);
      Files.writeString(dir.resolve("inventory-summary.txt"), StudioDiagnosticsStore.summarize(this.lastInventory), java.nio.charset.StandardCharsets.UTF_8);
      this.status.setText("Exported to " + this.intakeDir.relativize(json) + " and inventory-summary.txt.");
      return json;
    } catch(final IOException e) {
      this.status.setText("Export failed: " + e.getMessage());
      return null;
    }
  }

  // ---- test and screenshot hooks ---------------------------------------------------------------------------------------------------------------------------------------

  StudioAnimDiagnostics.Result currentResult() {
    return this.current;
  }

  StudioAnimDiagnostics.Result baselineResult() {
    return this.baseline;
  }

  StudioAutoFix.AutoFixPlan lastAutoFixPlan() {
    return this.lastPlan;
  }

  List<Row> rows() {
    return this.findings.getItems();
  }

  void cancelRequest() {
    if(this.activeTask != null && !this.activeTask.requestCancellation()) {
      this.status.setText("Saving completed reports…");
    }
  }

  /** Control names for the control inventory. */
  static List<String> controlNames() {
    return List.of("diagnostics.analyzeAll", "diagnostics.inventory", "diagnostics.comparison", "diagnostics.thresholds", "diagnostics.technical");
  }
}
