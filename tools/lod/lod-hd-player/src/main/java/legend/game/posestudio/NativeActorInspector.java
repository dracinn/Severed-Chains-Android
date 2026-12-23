package legend.game.posestudio;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** An actor window with no editor document or game-control operations. */
final class NativeActorInspector implements AutoCloseable {
  private record Row(NativeActors.Key key, String title) {
    @Override public String toString() { return this.title; }
  }

  private final Stage stage = new Stage();
  private final NativeActorViewport viewport = new NativeActorViewport();
  private final ListView<Row> actors = new ListView<>();
  private final CheckBox allLoaded = new CheckBox("All loaded actors");
  private final Label scene = new Label();
  private final Label status = new Label("Select an actor to inspect its native model.");
  private final Label details = new Label();
  private final Label liveAnimation = new Label();
  private final ComboBox<String> part = new ComboBox<>();
  private final Button bookmark = new Button("Bookmark actor…");
  private final Button export = new Button("Export Native Reference…");
  private final Button npcRule = new Button("Author NPC rule…");
  private NativeActorCatalog.Row indexedTarget;
  private final Timeline refreshTimer = new Timeline(new KeyFrame(Duration.millis(250), event -> this.refresh()));
  private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), runnable -> {
    final Thread thread = new Thread(runnable, "Studio native preview");
    thread.setDaemon(true);
    return thread;
  });
  private final NativeActorPlayback playback = new NativeActorPlayback(this.viewport, this.worker);
  private final NativeActorLibraryPane library = new NativeActorLibraryPane(() -> this.retail, this::selectLibrary);
  private final java.util.concurrent.ExecutorService exporter = java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
    final Thread thread = new Thread(runnable, "Studio native export");
    thread.setDaemon(true);
    return thread;
  });
  private final TabPane sources = new TabPane();
  private final LinkedHashMap<NativeActors.Asset, NativeActorPreview.Model> cache = new LinkedHashMap<>(8, 0.75f, true);
  private final Supplier<LiveSnapshot> live;
  private final Supplier<ExperienceMode> mode;
  private Path retail = StudioNativeReference.locateGameFiles();
  private Future<?> pending;
  private NativeActors.Key selection;
  private NativeActorPreview.Reference reference;
  private NativeActorCatalog.Target activeTarget;
  private boolean exporting;
  private long request;
  private boolean updatingRows;

  NativeActorInspector(final Window owner, final Supplier<LiveSnapshot> live, final Supplier<ExperienceMode> mode) {
    this.live = live;
    this.mode = mode;
    if(this.retail == null) {
      this.retail = this.library.savedRetail();
    }
    if(owner != null) {
      this.stage.initOwner(owner);
    }
    this.stage.setTitle("Native Actor Inspection");
    this.actors.setPrefWidth(250);
    this.actors.setPlaceholder(new Label("No matching live actors"));
    final Button retailButton = button("Choose retail files", this::chooseRetail);
    final VBox left = new VBox(8, this.scene, this.allLoaded, this.actors);
    left.setPadding(new Insets(9));
    VBox.setVgrow(this.actors, javafx.scene.layout.Priority.ALWAYS);
    this.part.setPromptText("Model parts");
    this.part.setOnAction(event -> this.viewport.highlight(this.part.getSelectionModel().getSelectedIndex() - 1));
    this.bookmark.setDisable(true);
    this.bookmark.setOnAction(event -> {
      if(this.activeTarget != null) {
        this.library.bookmark(this.stage, this.activeTarget);
        this.sources.getSelectionModel().select(1);
      }
    });
    this.export.setDisable(true);
    this.export.setOnAction(event -> this.export());
    this.npcRule.setDisable(true);
    this.npcRule.setOnAction(event -> this.authorNpcRule());
    final FlowPane controls = new FlowPane(7, 6, button("Reset view", this.viewport::reset), button("Frame model", this.viewport::frame),
      button("Front", () -> this.viewport.view(0)), button("Rear", () -> this.viewport.view(180)),
      button("Left", () -> this.viewport.view(90)), button("Right", () -> this.viewport.view(-90)), this.part, this.bookmark, this.export, this.npcRule);
    final VBox footer = new VBox(6, controls, this.status, this.liveAnimation, this.playback, this.details);
    footer.setPadding(new Insets(8));
    this.status.setWrapText(true);
    this.details.setWrapText(true);
    this.liveAnimation.setWrapText(true);
    this.sources.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
    this.sources.getTabs().addAll(new Tab("Live Actors", left), new Tab("Actor Library", this.library));
    final BorderPane root = new BorderPane(this.viewport, null, null, footer, this.sources);
    root.setTop(new FlowPane(7, 6, retailButton));
    BorderPane.setMargin(root.getTop(), new Insets(6, 9, 6, 9));
    this.stage.setScene(new Scene(root, 1060, 720, true));
    this.allLoaded.setOnAction(event -> this.refresh());
    this.actors.getSelectionModel().selectedItemProperty().addListener((observable, old, row) -> {
      if(!this.updatingRows && row != null) {
        this.select(row.key());
      }
    });
    this.refreshTimer.setCycleCount(Timeline.INDEFINITE);
    this.stage.setOnHidden(event -> {
      this.refreshTimer.stop();
      this.clearSelection("Select an actor to inspect its native model.");
    });
  }

  void show() {
    this.stage.show();
    if(this.live.get() == null) {
      this.sources.getSelectionModel().select(1);
    }
    this.stage.toFront();
    this.refresh();
    this.refreshTimer.play();
  }

  private void chooseRetail() {
    final DirectoryChooser chooser = new DirectoryChooser();
    chooser.setTitle("Choose the extracted retail files folder");
    if(this.retail != null && this.retail.toFile().isDirectory()) {
      chooser.setInitialDirectory(this.retail.toFile());
    }
    final var folder = chooser.showDialog(this.stage);
    if(folder != null) {
      this.retail = folder.toPath();
      final NativeActors.Key current = this.selection;
      final NativeActorCatalog.Target offline = current == null ? this.activeTarget : null;
      this.library.changeRetail(this.retail);
      this.clearSelection("Retail files folder selected.");
      if(current != null) {
        this.select(current);
      } else if(offline != null) {
        this.selectLibrary(offline, null);
      }
    }
  }

  private void refresh() {
    final LiveSnapshot snapshot = this.live.get();
    final var nativeActors = snapshot == null ? NativeActors.Snapshot.UNAVAILABLE : snapshot.nativeActors();
    final var context = nativeActors.scene();
    this.scene.setText(context != null ? context.domain().equals("field") ? "Cut " + context.cut() + " · Scene " + context.spawn() : "Battle " + context.encounter()
      : snapshot == null ? "Connect through Live Game" : nativeActors.version() == 0 ? "Live actor discovery requires v0.2 Engine" : "Waiting for gameplay");
    final List<Row> visible = nativeActors.actors().stream()
      .filter(actor -> this.allLoaded.isSelected() || actor.rendered() && !actor.inactive())
      .map(actor -> new Row(nativeActors.key(snapshot.sessionId(), actor), label(actor))).toList();
    for(final var actor : nativeActors.actors()) {
      if(actor.asset() != null && !actor.inactive()) {
        this.library.discover(target(actor, context));
      }
    }
    if(!this.actors.getItems().equals(visible)) {
      this.updatingRows = true;
      try {
        this.actors.getItems().setAll(visible);
        for(final var row : visible) {
          if(row.key().equals(this.selection)) {
            this.actors.getSelectionModel().select(row);
            break;
          }
        }
      } finally {
        this.updatingRows = false;
      }
    }
    if(this.selection == null) {
      return;
    }
    final var selected = this.find(this.selection);
    if(selected == null) {
      this.clearSelection("The selected live actor is no longer active. Select its current entry.");
      return;
    }
    final var clip = selected.animation();
    this.liveAnimation.setText(clip != null && clip.slot() >= 0 ? "Live animation %02d · key %.1f".formatted(clip.slot(), clip.keyPosition()) : "Live animation unresolved");
    this.playback.updateLive(clip);
    if(this.mode.get() == ExperienceMode.ADVANCED) {
      final var asset = selected.asset();
      this.details.setText("Script " + selected.scriptSlot() + " · Lifetime " + selected.lifetime() + " · Model " + selected.modelGeneration()
        + (asset == null ? "" : "\n" + asset.model().path() + " · " + asset.parts() + " parts\n" + asset.model().sha256()));
    } else {
      this.details.setText("");
    }
  }

  private NativeActors.Actor find(final NativeActors.Key key) {
    final LiveSnapshot snapshot = this.live.get();
    return snapshot == null ? null : snapshot.nativeActors().find(snapshot.sessionId(), key);
  }

  private void select(final NativeActors.Key key) {
    final var selected = this.find(key);
    this.clearSelection("Resolving native model…");
    if(selected == null) {
      this.status.setText("The selected live actor is no longer active.");
      return;
    }
    this.selection = key;
    if(selected.asset() == null) {
      this.status.setText(selected.unavailableReason());
      return;
    }
    this.load(target(selected, this.live.get().nativeActors().scene()), null, key);
  }

  private static NativeActorCatalog.Target target(final NativeActors.Actor actor, final NativeActors.Scene scene) {
    final var locator = new NativeActorPreview.Locator(actor.asset(), actor.loadedModelIndex(), actor.nativeId());
    final String name = actor.name() == null || actor.name().isBlank() ? "Actor " + actor.actorSlot() : actor.name();
    return new NativeActorCatalog.Target(name, actor.category(), locator, scene, actor.scaleX(), actor.scaleY(), actor.scaleZ());
  }

  private void selectLibrary(final NativeActorCatalog.Target target, final NativeActorCatalog.Row indexed) {
    this.clearSelection("Resolving native model…");
    this.load(target, indexed, null);
  }

  private void load(final NativeActorCatalog.Target target, final NativeActorCatalog.Row indexed, final NativeActors.Key key) {
    final long generation = this.request;
    final Path source = this.retail;
    this.pending = this.worker.submit(() -> {
      try {
        final var files = new NativeResourceFiles(source);
        final var resolved = target == null ? NativeActorCatalog.identify(files, indexed) : target;
        final var locator = resolved.locator();
        var model = this.cache.get(locator.asset());
        if(model == null) {
          model = NativeActorPreview.load(files, locator.asset());
          this.cache.put(locator.asset(), model);
          if(this.cache.size() > 4) {
            this.cache.pollFirstEntry();
          }
        } else {
          NativeActorPreview.verifyFiles(files, locator.asset());
        }
        final var result = NativeActorPreview.reference(files, model, locator);
        Platform.runLater(() -> {
          if(this.request == generation && (key == null || this.find(key) != null) && this.stage.isShowing()) {
            this.indexedTarget = indexed;
            this.display(result, resolved);
          }
        });
      } catch(final IOException | RuntimeException | LinkageError ex) {
        Platform.runLater(() -> {
          if(this.request == generation && (key == null || this.find(key) != null)) {
            this.status.setText("Native preview unavailable. " + ex.getMessage());
          }
        });
      }
    });
  }

  private void display(final NativeActorPreview.Reference result, final NativeActorCatalog.Target target) {
    this.reference = result;
    this.activeTarget = target;
    this.viewport.show(result, target.scaleX(), target.scaleY(), target.scaleZ());
    this.part.getItems().setAll("All " + result.model().parts().size() + " native parts");
    for(final var modelPart : result.model().parts()) {
      this.part.getItems().add("Part %02d".formatted(modelPart.index()));
    }
    this.part.getSelectionModel().selectFirst();
    this.status.setText(result.poseWarning().isEmpty() ? target.name() + " · " + result.model().parts().size() + " native parts" : result.poseWarning());
    this.playback.attach(this.retail, target.locator(), result.pose());
    final var selected = this.selection == null ? null : this.find(this.selection);
    this.playback.updateLive(selected == null ? null : selected.animation());
    this.bookmark.setDisable(false);
    this.export.setDisable(this.exporting);
    this.npcRule.setDisable(!"field".equals(target.scene().domain()) || this.selection != null && (selected == null || selected.npcTarget() == null));
  }

  private void authorNpcRule() {
    final var target = this.activeTarget;
    final var key = this.selection;
    final var actor = key == null ? null : this.find(key);
    final var live = actor == null ? null : actor.npcTarget();
    if(target == null || key != null && live == null) {
      this.status.setText("The selected actor has no current retail NPC identity.");
      return;
    }
    final long generation = this.request;
    StudioNpcRules.author(this.stage, this.retail, this.indexedTarget, live,
      row -> row.scene().cut() == target.scene().cut() && row.scene().disc() == target.scene().disc()
        && row.modelIndex() == target.locator().loadedModelIndex() && row.model().equals(target.locator().asset().model().path()),
      () -> {
        final var current = key == null ? null : this.find(key);
        return this.request == generation && (key == null || current != null && live.equals(current.npcTarget()));
      });
  }

  private void export() {
    if(this.activeTarget == null || this.reference == null || this.exporting) {
      return;
    }
    final var chooser = new DirectoryChooser();
    chooser.setTitle("Choose a local folder for the native reference");
    final var folder = chooser.showDialog(this.stage);
    if(folder == null) {
      return;
    }
    final var input = this.retail;
    final var target = this.activeTarget;
    final var preview = this.reference;
    final var observed = this.playback.inventory();
    final long generation = this.request;
    this.exporting = true;
    this.export.setDisable(true);
    this.status.setText("Exporting native reference and full animation sequences…");
    this.exporter.submit(() -> {
      String outcome;
      try {
        final var files = new NativeResourceFiles(input);
        final var inventory = new java.util.ArrayList<>(NativeActorAnimations.inventory(files, target.locator()));
        for(final var clip : observed) {
          if(inventory.stream().noneMatch(entry -> entry.source().equals(clip.source()) && entry.slot() == clip.slot())) {
            inventory.add(clip);
          }
        }
        final Path written = NativeReferenceExport.export(folder.toPath(), files, target.name(), target.locator(), target.scene(), preview, inventory);
        outcome = "Native reference exported to " + written;
      } catch(final IOException | RuntimeException ex) {
        outcome = "Native reference export failed. " + ex.getMessage();
      }
      final String result = outcome;
      Platform.runLater(() -> {
        this.exporting = false;
        this.export.setDisable(this.reference == null);
        if(this.request == generation) {
          this.status.setText(result);
        }
      });
    });
  }

  private void clearSelection(final String text) {
    this.request++;
    if(this.pending != null) {
      this.pending.cancel(true);
      this.worker.purge();
      this.pending = null;
    }
    this.selection = null;
    this.reference = null;
    this.activeTarget = null;
    this.indexedTarget = null;
    this.npcRule.setDisable(true);
    this.bookmark.setDisable(true);
    this.export.setDisable(true);
    this.playback.clear();
    this.viewport.clear();
    this.part.getItems().clear();
    this.status.setText(text);
    this.details.setText("");
    this.liveAnimation.setText("");
  }

  private static String label(final NativeActors.Actor actor) {
    final String name = actor.name() == null || actor.name().isBlank() ? "Actor " + actor.actorSlot() : actor.name();
    final String slot = "enemy".equals(actor.category()) ? "Enemy " + (actor.actorSlot() + 1) + " · " : "";
    final String status = actor.inactive() ? "Inactive" : actor.hidden() ? "Hidden" : actor.hdSubmitted() ? "HD submitted"
      : actor.nativeSubmitted() ? "Native submitted" : actor.loaded() ? "Loaded" : "Loading";
    return slot + name + " · " + status;
  }

  private static Button button(final String title, final Runnable action) {
    final Button button = new Button(title);
    button.setOnAction(event -> action.run());
    return button;
  }

  @Override public void close() {
    this.stage.close();
    this.worker.shutdownNow();
    this.exporter.shutdownNow();
    this.library.close();
  }
}
