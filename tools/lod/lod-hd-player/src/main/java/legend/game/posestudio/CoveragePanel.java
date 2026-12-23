package legend.game.posestudio;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import legend.game.posestudio.CoverageModel.Filter;
import legend.game.posestudio.CoverageModel.Row;
import legend.game.posestudio.CoverageStore.Decision;
import legend.game.posestudio.CoverageStore.Review;
import legend.game.posestudio.CoverageStore.Status;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;

/** Coverage uses the Scene Explorer index and hands supported rows back to its existing open workflow. */
final class CoveragePanel extends VBox {
  private final SceneExplorerPanel.Host host;
  private final CoverageStore store;
  private final ComboBox<String> character = new ComboBox<>();
  private final ComboBox<String> domain = new ComboBox<>();
  private final ComboBox<String> disc = new ComboBox<>();
  private final ComboBox<Status> status = new ComboBox<>();
  private final javafx.scene.control.CheckBox eligibleOnly = new javafx.scene.control.CheckBox("Eligible for review");
  private final TextField cut = new TextField();
  private final TextField scene = new TextField();
  private final ListView<Row> list = new ListView<>();
  private final TextArea evidence = new TextArea();
  private final Label message = new Label("Coverage is loaded on first use.");
  private final Label count = new Label();
  private final Label reviewReason = new Label();
  private final Label referenceKind = new Label();
  private final Button refresh = new Button("Refresh coverage");
  private final Button cancel = new Button("Cancel refresh");
  private final Button open = new Button("Open character for posing");
  private final Button review = new Button("Record visual review");
  private final Button report = new Button("Export report");
  private final Button structured = new Button("Export JSON");
  private ExplorerIndex index;
  private List<Row> rows = List.of();
  private List<Row> filtered = List.of();
  private boolean writable;
  private boolean busy;
  private boolean disposed;
  private boolean active;
  private boolean updatingFilters;
  private Refresh refreshJob;

  CoveragePanel(final SceneExplorerPanel.Host host, final Path path) {
    super(8);
    this.host = host;
    this.store = new CoverageStore(path);
    this.setPadding(new Insets(10));
    this.setId("coverage-panel");
    this.message.setWrapText(true);
    this.count.setWrapText(true);
    this.reviewReason.setWrapText(true);
    for(final Label explanation : List.of(this.message, this.count, this.reviewReason)) {
      explanation.setMinHeight(Label.USE_PREF_SIZE);
    }
    this.character.setPromptText("Any character");
    this.character.setAccessibleText("Character");
    this.character.setId("coverage-character");
    this.domain.getItems().addAll("Field and battle", "Field", "Battle");
    this.domain.setValue("Field and battle");
    this.domain.setAccessibleText("Domain");
    this.disc.getItems().addAll("Any disc", "1", "2", "3", "4");
    this.disc.setValue("Any disc");
    this.disc.setAccessibleText("Disc");
    this.cut.setPromptText("Cut");
    this.cut.setAccessibleText("Cut number");
    this.cut.setPrefColumnCount(4);
    this.scene.setPromptText("Scene");
    this.scene.setAccessibleText("Exact scene number or recorded battle scene");
    this.scene.setPrefColumnCount(8);
    this.status.getItems().setAll(Status.values());
    this.status.setPromptText("Any evidence");
    this.status.setAccessibleText("Evidence classification");
    this.status.setId("coverage-status");
    this.eligibleOnly.setId("coverage-eligible-only");
    this.eligibleOnly.setAccessibleText("Show only local assets and animations eligible for visual review");
    this.eligibleOnly.setTooltip(new javafx.scene.control.Tooltip("Show only local assets and supported animations where Record visual review is available (hides read-only static scene references and historical notes)."));
    this.eligibleOnly.selectedProperty().addListener((obs, was, now) -> this.filter());
    final Button reset = new Button("Clear filters");
    reset.setOnAction(event -> {
      this.character.setValue("Any character");
      this.domain.setValue("Field and battle");
      this.disc.setValue("Any disc");
      this.cut.clear();
      this.scene.clear();
      this.status.setValue(null);
      this.eligibleOnly.setSelected(false);
    });
    final FlowPane filters = new FlowPane(6, 6, this.character, this.domain, this.disc, this.cut, this.scene, this.status, this.eligibleOnly, reset);
    for(final ComboBox<?> combo : List.of(this.character, this.domain, this.disc, this.status)) {
      combo.valueProperty().addListener((obs, was, now) -> this.filter());
    }
    this.cut.textProperty().addListener((obs, was, now) -> this.filter());
    this.scene.textProperty().addListener((obs, was, now) -> this.filter());
    this.list.setId("coverage-results");
    this.list.setAccessibleText("Coverage results");
    this.list.setPrefHeight(195);
    this.list.setMinHeight(75);
    this.list.getSelectionModel().selectedItemProperty().addListener((obs, was, now) -> this.showSelection());
    this.evidence.setId("coverage-evidence");
    this.evidence.setAccessibleText("Coverage supporting evidence and review history");
    this.evidence.setEditable(false);
    this.evidence.setWrapText(true);
    this.evidence.setPrefRowCount(6);
    this.evidence.setMinHeight(70);
    VBox.setVgrow(this.evidence, Priority.ALWAYS);
    this.refresh.setId("coverage-refresh");
    this.refresh.setOnAction(event -> this.refresh(true));
    this.cancel.setOnAction(event -> {
      if(this.refreshJob != null && this.refreshJob.cancel()) {
        this.message.setText("Cancelling coverage refresh…");
      }
    });
    this.open.setId("coverage-open");
    this.open.setOnAction(event -> {
      final Row selected = this.list.getSelectionModel().getSelectedItem();
      if(selected != null) {
        final var plan = ExplorerOpen.resolve(selected.entry(), this.index);
        if(plan.plan() != null) {
          this.host.open(plan.plan());
        }
      }
    });
    this.review.setOnAction(event -> this.review());
    this.review.setId("coverage-review");
    this.report.setOnAction(event -> this.export(false));
    this.structured.setOnAction(event -> this.export(true));
    final Label heading = new Label("Coverage filters");
    heading.setStyle("-fx-font-weight: bold;");
    final Label intro = new Label("Coverage tracks remaster progress across game scenes, historical records, and local assets. Select a local asset or supported animation (or tick Eligible for review) to record a visual review; static scene references and historical notes are read-only.");
    intro.setWrapText(true);
    intro.setStyle("-fx-font-size: 11px; -fx-text-fill: #475569;");
    intro.setMinHeight(USE_PREF_SIZE);
    this.referenceKind.setWrapText(true);
    this.referenceKind.setMinHeight(USE_PREF_SIZE);
    this.getChildren().addAll(heading, intro, filters, this.count, this.list, this.referenceKind, this.open, this.evidence,
      new FlowPane(6, 6, this.review, this.refresh, this.cancel, this.report, this.structured), this.reviewReason, this.message);
    this.buttons();
  }

  void index(final ExplorerIndex next) {
    this.index = next;
    if(this.active) {
      this.refresh(false);
    }
  }

  void show() {
    this.active = true;
    if(this.index != null && this.rows.isEmpty()) {
      this.refresh(false);
    } else {
      this.showSelection();
    }
  }

  void dispose() {
    this.disposed = true;
    if(this.refreshJob != null) {
      this.refreshJob.cancel();
    }
  }

  void refresh(final boolean explicit) {
    if(this.disposed || this.index == null || this.busy) {
      return;
    }
    final ExplorerIndex snapshot = this.index;
    final Refresh refresh = new Refresh();
    this.refreshJob = refresh;
    this.run("Reconciling coverage…", () -> {
      final List<CoverageStore.Fact> facts = CoverageStore.projectFacts();
      final var loaded = this.store.load();
      final var merged = CoverageStore.put(loaded.data(), facts);
      final List<Row> view = CoverageModel.reconcile(snapshot, merged);
      refresh.finishReading();
      if(explicit && loaded.writable()) {
        final var saved = this.store.change(data -> CoverageStore.put(data, facts));
        return new Result(snapshot, CoverageModel.reconcile(snapshot, saved.data()), saved.warning(), true);
      }
      return new Result(snapshot, view, loaded.warning(), loaded.writable());
    });
  }

  void recordLive(final LiveSnapshot snapshot, final String actor) {
    if(this.disposed) {
      return;
    }
    if(this.index == null || this.busy) {
      this.host.say("Wait for the coverage index before recording a battle observation.");
      return;
    }
    final ExplorerIndex indexSnapshot = this.index;
    this.run("Recording battle observation…", () -> {
      final var observation = CoverageModel.live(snapshot, actor, Instant.now());
      final var saved = this.store.change(data -> CoverageStore.put(data, List.of(observation)));
      return this.result(indexSnapshot, saved);
    });
  }

  private record Result(ExplorerIndex index, List<Row> rows, String message, boolean writable) { }

  static final class Refresh {
    private boolean cancelled;
    private boolean finishing;

    synchronized boolean cancel() {
      if(this.finishing) {
        return false;
      }
      this.cancelled = true;
      return true;
    }

    synchronized void finishReading() throws IOException {
      if(this.cancelled) {
        throw new IOException("Coverage refresh cancelled. The previous view and store are unchanged.");
      }
      this.finishing = true;
    }
  }

  private Result result(final ExplorerIndex snapshot, final CoverageStore.Loaded saved) throws IOException {
    final var merged = CoverageStore.put(saved.data(), CoverageStore.projectFacts());
    return new Result(snapshot, CoverageModel.reconcile(snapshot, merged), saved.warning(), saved.writable());
  }

  private void run(final String progress, final Callable<Result> work) {
    this.busy = true;
    this.message.setText(progress);
    this.buttons();
    final Thread worker = new Thread(() -> {
      try {
        final Result result = work.call();
        Platform.runLater(() -> {
          if(this.disposed) {
            return;
          }
          this.busy = false;
          this.refreshJob = null;
          if(result.index() != this.index) {
            this.refresh(false);
            return;
          }
          this.rows = result.rows();
          this.writable = result.writable();
          final String selected = this.character.getValue();
          final var names = this.rows.stream().map(r -> r.target().character()).filter(s -> !s.isBlank()).distinct().sorted().toList();
          this.updatingFilters = true;
          try {
            this.character.getItems().setAll("Any character");
            this.character.getItems().addAll(names);
            this.character.setValue(names.contains(selected) ? selected : "Any character");
          } finally {
            this.updatingFilters = false;
          }
          final String notice = result.message().isBlank() ? "Coverage ready. Select a result to inspect its evidence." : result.message();
          this.message.setText(notice);
          if(progress.startsWith("Recording battle")) {
            this.host.say(result.message().isBlank() ? "Battle observation recorded." : notice);
          }
          this.filter();
        });
      } catch(final Exception ex) {
        Platform.runLater(() -> {
          if(this.disposed) {
            return;
          }
          this.busy = false;
          this.refreshJob = null;
          this.message.setText(ex.getMessage());
          this.host.say("Coverage: " + ex.getMessage());
          this.buttons();
        });
      }
    }, "scene-explorer-coverage");
    worker.setDaemon(true);
    worker.start();
  }

  private void filter() {
    if(this.updatingFilters) {
      return;
    }
    final String selected = this.character.getValue();
    final String side = this.domain.getValue();
    final String d = this.disc.getValue();
    final String cutText = this.cut.getText().trim();
    int cutNumber = -1;
    if(!cutText.isEmpty()) {
      try {
        cutNumber = Integer.parseUnsignedInt(cutText);
        if(cutNumber < 0) {
          cutNumber = -2;
        }
      } catch(final NumberFormatException invalid) {
        cutNumber = -2;
      }
    }
    final var filter = new Filter(selected == null || selected.equals("Any character") ? "" : selected,
      side == null || side.equals("Field and battle") ? "" : side,
      d == null || d.equals("Any disc") ? 0 : Integer.parseInt(d), cutNumber, this.scene.getText().trim(), this.status.getValue());
    final Row keep = this.list.getSelectionModel().getSelectedItem();
    final boolean reviewOnly = this.eligibleOnly.isSelected();
    this.filtered = cutNumber == -2 ? List.of()
      : this.rows.stream().filter(filter::matches).filter(r -> !reviewOnly || CoverageModel.eligible(r)).toList();
    this.list.getSelectionModel().clearSelection();
    this.list.getItems().setAll(this.filtered);
    this.count.setText(cutNumber == -2 ? "Enter a valid cut number." : this.filtered.isEmpty()
      ? "No Coverage records match these filters." : CoverageModel.count(this.filtered).toString());
    if(keep != null) {
      this.filtered.stream().filter(r -> r.target().id().equals(keep.target().id())).findFirst()
        .ifPresent(r -> this.list.getSelectionModel().select(r));
    }
    this.showSelection();
  }

  void showSelection() {
    final Row selected = this.list.getSelectionModel().getSelectedItem();
    this.evidence.setText(selected == null ? "Choose a result to see its classifications and evidence." :
      CoverageReport.details(selected, this.index, this.host.mode()));
    this.evidence.positionCaret(0);
    this.buttons();
  }

  private void buttons() {
    final Row selected = this.list.getSelectionModel().getSelectedItem();
    final var plan = selected == null ? null : ExplorerOpen.resolve(selected.entry(), this.index).plan();
    final boolean animation = plan != null && plan.clipFile() != null;
    this.open.setText(animation ? "Open animation for editing" : "Open character for posing");
    this.open.setDisable(plan == null);
    this.open.setVisible(plan != null);
    this.open.setManaged(plan != null);
    final boolean staticActor = selected != null && selected.entry() != null && selected.entry().kind() == ExplorerIndex.Kind.FIELD_ACTOR;
    this.referenceKind.setText(staticActor ? ExplorerOpen.STATIC_ACTOR_NOTE : animation ? "Compatible animation reference. Opens one clip in the timeline." : "");
    this.referenceKind.setVisible(staticActor || animation);
    this.referenceKind.setManaged(staticActor || animation);
    this.review.setDisable(this.busy || !this.writable || selected == null || !CoverageModel.eligible(selected));
    this.reviewReason.setText(selected == null ? "Select a Coverage record to see its review eligibility."
      : !CoverageModel.eligible(selected) ? CoverageModel.reviewRestriction(selected)
      : this.busy ? "Review is available after the current Coverage operation."
      : !this.writable ? "Review is unavailable while the Coverage store is read-only."
      : CoverageModel.reviewRestriction(selected));
    this.refresh.setDisable(this.busy || this.index == null);
    this.cancel.setDisable(this.refreshJob == null);
    this.report.setDisable(this.busy || this.filtered.isEmpty());
    this.structured.setDisable(this.report.isDisabled());
  }

  private void review() {
    final Row row = this.list.getSelectionModel().getSelectedItem();
    if(row == null || !CoverageModel.eligible(row)) {
      return;
    }
    final String shownVersion;
    try {
      shownVersion = CoverageModel.requireReviewVersion(row, null);
    } catch(final IOException ex) {
      this.message.setText(ex.getMessage());
      return;
    }
    final Dialog<ButtonType> dialog = new Dialog<>();
    dialog.initOwner(this.getScene().getWindow());
    dialog.setTitle("Record a human visual review");
    dialog.setHeaderText(row.target().title());
    final Label scope = new Label("Scope: " + row.target().scope().name().toLowerCase(Locale.ROOT)
      + "\n" + row.target().id() + "\nLocal editor payload " + shownVersion.substring(0, 12)
      + "\nThe decision applies to the linked local rig, weapon and clip files.");
    scope.setWrapText(true);
    final ComboBox<Decision> decision = new ComboBox<>();
    decision.setAccessibleText("Review decision");
    decision.getItems().setAll(Decision.values());
    decision.setPromptText("Choose a decision");
    final TextField note = new TextField();
    note.setPromptText("Optional note (500 characters)");
    final var confirmed = new javafx.scene.control.CheckBox("I visually reviewed this exact version and scope");
    final var requiresConfirmation = decision.valueProperty().isEqualTo(Decision.APPROVED);
    confirmed.visibleProperty().bind(requiresConfirmation);
    confirmed.managedProperty().bind(requiresConfirmation);
    final var content = new VBox(8, scope, decision, note, confirmed);
    content.setPrefWidth(470);
    dialog.getDialogPane().setContent(content);
    dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
    dialog.getDialogPane().lookupButton(ButtonType.OK).disableProperty().bind(decision.valueProperty().isNull()
      .or(note.textProperty().length().greaterThan(500)).or(requiresConfirmation.and(confirmed.selectedProperty().not())));
    if(dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
      return;
    }
    final ExplorerIndex snapshot = this.index;
    final Decision chosen = decision.getValue();
    final String comment = note.getText().trim();
    this.run("Saving visual review…", () -> {
      final String version = CoverageModel.requireReviewVersion(row, shownVersion);
      final var record = new Review(UUID.randomUUID().toString(), row.target(), version, chosen,
        Instant.now().toString(), comment);
      final var saved = this.store.change(data -> CoverageStore.append(data, record));
      return this.result(snapshot, saved);
    });
  }

  private void export(final boolean json) {
    final FileChooser chooser = new FileChooser();
    chooser.setTitle("Export filtered coverage" + (json ? " evidence" : " report"));
    chooser.setInitialFileName(json ? "coverage.json" : "coverage.md");
    final var file = chooser.showSaveDialog(this.getScene().getWindow());
    if(file == null) {
      return;
    }
    final Path destination = file.toPath();
    final List<Row> snapshot = this.filtered;
    final List<Row> allRows = this.rows;
    final boolean canWrite = this.writable;
    final ExplorerIndex sourceIndex = this.index;
    this.run("Exporting coverage…", () -> {
      if(this.store.reserved(destination)) {
        throw new IOException("Choose a report filename outside the coverage store.");
      }
      CoverageStore.write(destination, json ? CoverageReport.json(snapshot, sourceIndex) : CoverageReport.markdown(snapshot, sourceIndex));
      return new Result(sourceIndex, allRows, "Exported " + destination, canWrite);
    });
  }

  void focus(final String characterName, final String discNumber, final String cutNumber) {
    this.character.setValue(characterName);
    this.disc.setValue(discNumber);
    this.cut.setText(cutNumber);
  }

  ListView<Row> results() {
    return this.list;
  }

  boolean busy() {
    return this.busy;
  }
}
