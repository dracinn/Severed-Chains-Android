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
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** Search and bookmarks for native entries, usable with the game closed. */
final class NativeActorLibraryPane extends VBox implements AutoCloseable {
  private enum Category {
    BOOKMARKS("Bookmarks"), RECENT("Recently discovered"), BATTLE("Battle enemies"), FIELD("Field objects"), PARTY("Playable characters");
    private final String label;
    Category(final String label) { this.label = label; }
    @Override public String toString() { return this.label; }
  }

  private record Row(String title, String searchable, NativeActorCatalog.Target target, NativeActorCatalog.Row indexed) {
    @Override public String toString() { return this.title; }
  }

  private final ComboBox<Category> category = new ComboBox<>();
  private final TextField search = new TextField();
  private final ListView<Row> entries = new ListView<>();
  private final Label status = new Label("Index retail resources to browse assets.");
  private final Button index = new Button("Index local assets");
  private final LinkedHashMap<NativeActorCatalog.Appearance, NativeActorCatalog.Target> recent = new LinkedHashMap<>();
  private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
    final Thread thread = new Thread(runnable, "Studio native catalog");
    thread.setDaemon(true);
    return thread;
  });
  private final Supplier<Path> root;
  private final Path statePath = NativeActorBookmarks.defaultPath();
  private NativeActorBookmarks.State state = NativeActorBookmarks.EMPTY;
  private NativeActorCatalog.Result catalog;
  private Future<?> pending;
  private long generation;
  private boolean stateReadable = true;

  NativeActorLibraryPane(final Supplier<Path> root, final BiConsumer<NativeActorCatalog.Target, NativeActorCatalog.Row> open) {
    super(7);
    this.root = root;
    this.setPadding(new Insets(9));
    this.setPrefWidth(270);
    this.category.getItems().setAll(Category.values());
    this.category.getSelectionModel().select(Category.BOOKMARKS);
    this.category.setOnAction(event -> this.filter());
    this.search.setPromptText("Search actors, IDs, scenes, notes");
    this.search.textProperty().addListener((observable, before, after) -> this.filter());
    this.status.setWrapText(true);
    this.entries.setPlaceholder(new Label("No matching assets"));
    this.entries.setOnMouseClicked(event -> {
      if(event.getClickCount() == 2) {
        this.open(open);
      }
    });
    final Button openButton = new Button("Open native model");
    openButton.disableProperty().bind(this.entries.getSelectionModel().selectedItemProperty().isNull());
    openButton.setOnAction(event -> this.open(open));
    this.index.setOnAction(event -> this.index());
    VBox.setVgrow(this.entries, Priority.ALWAYS);
    this.getChildren().addAll(this.category, this.search, this.entries, new FlowPane(5, 5, openButton, this.index), this.status);
    try {
      this.state = NativeActorBookmarks.read(this.statePath);
    } catch(final IOException ex) {
      this.stateReadable = false;
      this.status.setText(ex.getMessage());
    }
    this.filter();
  }

  Path savedRetail() {
    final String configured = this.state.retailFolder();
    if(configured == null || configured.isBlank()) {
      return null;
    }
    try {
      return Path.of(configured);
    } catch(final IllegalArgumentException ex) {
      return null;
    }
  }

  void changeRetail(final Path folder) {
    this.generation++;
    if(this.pending != null) {
      this.pending.cancel(true);
    }
    this.catalog = null;
    this.index.setDisable(false);
    this.status.setText("Index the selected retail folder to browse assets.");
    this.save(new NativeActorBookmarks.State(1, folder.toString(), this.state.bookmarks()));
    this.filter();
  }

  void discover(final NativeActorCatalog.Target target) {
    final var appearance = target.appearance();
    if(!this.recent.containsKey(appearance)) {
      this.recent.put(appearance, target);
      if(this.recent.size() > 128) {
        this.recent.pollFirstEntry();
      }
      if(this.category.getValue() == Category.RECENT) {
        this.filter();
      }
    }
  }

  void bookmark(final Window owner, final NativeActorCatalog.Target target) {
    final var current = NativeActorBookmarks.find(this.state, target);
    final var dialog = new Dialog<ButtonType>();
    dialog.initOwner(owner);
    dialog.setTitle("Native actor bookmark");
    dialog.setHeaderText(target.name());
    final TextField nickname = new TextField(current == null ? "" : current.nickname());
    final TextArea notes = new TextArea(current == null ? "" : current.notes());
    notes.setPrefRowCount(3);
    final TextField tags = new TextField(current == null ? "" : current.tags());
    dialog.getDialogPane().setContent(new VBox(5, new Label("Friendly name"), nickname, new Label("Notes"), notes, new Label("Tags"), tags));
    dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
    if(dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
      return;
    }
    final var bookmarks = new ArrayList<>(this.state.bookmarks());
    bookmarks.remove(current);
    bookmarks.add(new NativeActorBookmarks.Bookmark(target, nickname.getText().strip(), notes.getText().strip(), tags.getText().strip()));
    this.save(new NativeActorBookmarks.State(1, this.state.retailFolder(), List.copyOf(bookmarks)));
    this.filter();
  }

  private void save(final NativeActorBookmarks.State next) {
    if(!this.stateReadable) {
      this.status.setText("The bookmark file could not be read. Its original contents were kept.");
      return;
    }
    try {
      NativeActorBookmarks.write(this.statePath, next);
      this.state = next;
    } catch(final IOException ex) {
      this.status.setText("Could not save native bookmarks. " + ex.getMessage());
    }
  }

  private void index() {
    final Path input = this.root.get();
    if(input == null) {
      this.status.setText("Choose the extracted retail files first.");
      return;
    }
    final long revision = ++this.generation;
    final var explorer = PoseStudioApp.sceneExplorer();
    final ExplorerIndex existing = explorer == null ? null : explorer.index();
    this.index.setDisable(true);
    this.status.setText("Indexing retail model locators…");
    this.pending = this.worker.submit(() -> {
      try {
        final var result = NativeActorCatalog.scan(new NativeResourceFiles(input), existing);
        Platform.runLater(() -> {
          if(this.generation == revision) {
            this.catalog = result;
            this.index.setDisable(false);
            this.status.setText("%d enemy, %d field, %d playable · %d with unresolved materials or sources"
              .formatted(result.enemies(), result.field(), result.party(), result.unresolved()));
            this.filter();
          }
        });
      } catch(final IOException | RuntimeException ex) {
        Platform.runLater(() -> {
          if(this.generation == revision) {
            this.index.setDisable(false);
            this.status.setText("Catalog unavailable. " + ex.getMessage());
          }
        });
      }
    });
  }

  private void filter() {
    final var selected = this.category.getValue();
    final List<Row> rows = new ArrayList<>();
    if(selected == Category.BOOKMARKS) {
      for(final var mark : this.state.bookmarks()) {
        final String title = mark.nickname() == null || mark.nickname().isBlank() ? mark.target().name() : mark.nickname();
        rows.add(row(title, mark.target(), mark.notes() + " " + mark.tags()));
      }
    } else if(selected == Category.RECENT) {
      for(final var item : this.recent.reversed().values()) {
        rows.add(row(item.name(), item, ""));
      }
    } else if(this.catalog != null) {
      final String type = selected == Category.BATTLE ? "enemy" : selected == Category.FIELD ? "object" : "party";
      for(final var item : this.catalog.rows()) {
        if(item.category().equals(type)) {
          final String title = item.name() + (selected == Category.FIELD
            ? " · Disc " + item.scene().disc() + " · Cut " + item.scene().cut() + " · Bank " + item.archiveBank()
              + " · Branch " + item.chapterBranch() + " · Model " + item.modelIndex() : "");
          rows.add(new Row(title, title + " " + item.nativeId() + " " + item.model(), null, item));
        }
      }
    }
    final String term = this.search.getText().strip().toLowerCase(Locale.ROOT);
    this.entries.getItems().setAll(rows.stream().filter(row -> row.searchable().toLowerCase(Locale.ROOT).contains(term)).toList());
  }

  private static Row row(final String title, final NativeActorCatalog.Target target, final String notes) {
    final var context = target.scene();
    final var locator = target.locator();
    final String scene = context == null || !"field".equals(context.domain()) ? ""
      : " · Cut " + context.cut() + (context.spawn() < 0 ? "" : " · Scene " + context.spawn()) + " · Model " + locator.loadedModelIndex();
    return new Row(title + scene, title + " " + target.name() + " " + locator.asset().model().path() + " " + locator.nativeId() + scene + " " + notes, target, null);
  }

  private void open(final BiConsumer<NativeActorCatalog.Target, NativeActorCatalog.Row> open) {
    final Row chosen = this.entries.getSelectionModel().getSelectedItem();
    if(chosen != null) {
      open.accept(chosen.target(), chosen.indexed());
    }
  }

  @Override public void close() {
    this.generation++;
    this.worker.shutdownNow();
  }
}
