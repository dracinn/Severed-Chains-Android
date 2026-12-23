package legend.game.posestudio;

import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Stage;
import javafx.stage.Window;
import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Phase 13: the Scene Explorer window. A dedicated window (the editor's inspector gains no new permanent panel): search and filters on top, the grouped inventory on the left, the details and the
 * Open action on the right, and a Live tab that relates one snapshot of the running game to the inventory. All of it reads the shared {@link ExplorerIndex}; the three experience modes only change
 * the wording and the amount of detail. Opening goes through the editor's own context switcher and unsaved-changes check (the {@link Host}); nothing is substituted when an identity cannot be resolved.
 */
public final class SceneExplorerPanel {
  /** What the explorer needs from the editor window. */
  public interface Host {
    ExperienceMode mode();

    /** Opens a resolved plan in the editor (after the editor's own unsaved-changes question). Returns false when the user kept their edits or the opening failed; the host says why. */
    boolean open(ExplorerOpen.Plan plan);

    /** The latest immutable live snapshot, or null when not connected. */
    LiveSnapshot live();

    default String contextNotice(final ExplorerOpen.Plan plan) {
      return "";
    }

    /** Selects the live actor and asks the game for the pose it is drawing (the existing Capture Current Pose). */
    void captureLive(String instanceId);

    Path workspace();

    Window owner();

    void say(String text);
  }

  private static final String BANNER = "Scene inventory filters affect the tree. Coverage has its own filters.";

  private final Host host;
  private final ExplorerIndexBuilder.Roots roots;
  private final Path cacheFile;
  private final Stage stage = new Stage();
  private final TextField search = new TextField();
  private final TextField exactCut = new TextField(), animationFile = new TextField(), animationSlot = new TextField();
  private final ComboBox<String> discBox = new ComboBox<>(), domainBox = new ComboBox<>(), characterBox = new ComboBox<>();
  private final CheckBox supportedOnly = new CheckBox("Only what LOD Character Studio can open");
  private final Button refresh = new Button("Refresh index"), cancel = new Button("Cancel");
  private final ProgressBar progress = new ProgressBar(0);
  private final Label progressText = new Label(), status = new Label(), banner = new Label(BANNER), resultCount = new Label();
  private final TreeView<Entry> tree = new TreeView<>();
  private final VBox detail = new VBox(8);
  private final TextArea technical = new TextArea();
  private final Button openButton = new Button("Open character for posing");
  private final Label openWhy = new Label();
  private final Button copyCommand = new Button("Copy export command");
  private final Label liveSummary = new Label(), liveCaveat = new Label();
  private final ListView<ExplorerLive.Actor> liveList = new ListView<>();
  private final Button liveRefresh = new Button("Refresh from the game"), liveOpen = new Button("Open this character in LOD Character Studio"), liveCapture = new Button("Capture its current pose"), liveShow = new Button("Show in inventory");
  private final Button liveRecord = new Button("Record battle observation");
  private final Label liveWhy = new Label();
  private final TabPane rightTabs = new TabPane();
  private final Tab detailTab = new Tab("Inspect scene details");
  private final CoveragePanel coverage;

  private volatile ExplorerIndex index;
  private ExplorerStore.Job job;
  private Task<ExplorerStore.Loaded> cacheLoad;
  private boolean disposed;
  private ExplorerSearch.Result result;
  private Entry selected;
  private boolean updatingFilters;
  private ExplorerLive.View liveView;
  private ExperienceMode shownMode;
  private final SimpleBooleanProperty busy = new SimpleBooleanProperty();

  public SceneExplorerPanel(final Host host, final ExplorerIndexBuilder.Roots roots, final Path cacheFile) {
    this.host = host;
    this.roots = roots;
    this.cacheFile = cacheFile;
    this.coverage = new CoveragePanel(host, cacheFile.resolveSibling("coverage").resolve("coverage-v1.json"));
    this.build();
  }

  // ------------------------------------------------------------------------------------------ layout

  private void build() {
    this.stage.setTitle("LOD Character Studio — Scene Explorer");
    this.search.setPromptText("Character, cut number, model fingerprint or animation name");
    this.search.setId("explorer.search");
    this.search.setAccessibleText("Broad inventory search");
    this.search.textProperty().addListener((o, a, b) -> this.applySearch());
    this.discBox.getItems().addAll("Any disc", "Disc 1", "Disc 2", "Disc 3", "Disc 4");
    this.discBox.setValue("Any disc");
    this.discBox.setId("explorer.disc");
    this.discBox.setAccessibleText("Inventory disc");
    this.domainBox.getItems().addAll("Field and battle", "Field scenes only", "Battle only");
    this.domainBox.setValue("Field and battle");
    this.domainBox.setId("explorer.domain");
    this.domainBox.setAccessibleText("Inventory domain");
    this.characterBox.setId("explorer.character");
    this.characterBox.setAccessibleText("Inventory character");
    this.characterBox.getItems().add("Any character");
    this.characterBox.setValue("Any character");
    this.supportedOnly.setId("explorer.supported");
    for(final ComboBox<String> c : List.of(this.discBox, this.domainBox, this.characterBox)) {
      c.setOnAction(e -> this.applySearch());
    }
    this.supportedOnly.setOnAction(e -> this.applySearch());
    this.search.setTooltip(PoseStudioView.tip("Numbers can match several kinds of identifiers. Use Exact cut, DRGN0 file or Slot to search a specific identifier."));

    this.refresh.setId("explorer.refresh");
    this.refresh.setTooltip(PoseStudioView.tip("Rebuild the index from the existing catalog, Community Database, game-file availability, rigs and exported clips. The catalog itself is maintained outside Studio."));
    this.refresh.setOnAction(e -> this.startBuild());
    this.cancel.setId("explorer.cancel");
    this.cancel.setVisible(false);
    this.cancel.setManaged(false);
    this.cancel.setOnAction(e -> {
      final ExplorerStore.Job j = this.job;
      if(j != null) {
        j.cancel();
        this.progressText.setText("Cancelling...");
      }
    });
    this.progress.setPrefWidth(180);
    this.progress.setVisible(false);
    this.progress.setManaged(false);
    this.status.setWrapText(true);
    this.banner.setWrapText(true);
    this.banner.setTextFill(Color.web("#6b7280"));
    this.banner.setFont(Font.font(11));

    final FlowPane filters = new FlowPane(8, 4, this.discBox, this.domainBox, this.characterBox, this.supportedOnly);
    final FlowPane identifierFilters = new FlowPane(8, 4,
      this.identifier("Exact cut", "explorer-exact-cut", this.exactCut),
      this.identifier("Exact DRGN0 animation file", "explorer.animation-file", this.animationFile),
      this.identifier("Exact animation slot", "explorer.animation-slot", this.animationSlot));
    this.resultCount.setWrapText(true);
    final HBox idxRow = new HBox(8, this.refresh, this.progress, this.progressText, this.cancel, this.status);
    HBox.setHgrow(this.status, Priority.ALWAYS);
    final Label searchLabel = new Label("Broad inventory search");
    searchLabel.setLabelFor(this.search);
    final HBox searchRow = new HBox(8, searchLabel, this.search);
    searchRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
    HBox.setHgrow(this.search, Priority.ALWAYS);
    final VBox top = new VBox(6, this.banner, searchRow, identifierFilters, filters, this.resultCount, idxRow);
    top.setPadding(new Insets(10, 10, 6, 10));

    this.tree.setShowRoot(false);
    this.tree.setId("explorer.tree");
    this.tree.setAccessibleText("Scene inventory results");
    this.tree.setCellFactory(tv -> new TreeCell<>() {
      @Override
      protected void updateItem(final Entry e, final boolean empty) {
        super.updateItem(e, empty);
        if(empty || e == null) {
          this.setText(null);
          this.setGraphic(null);
          this.setStyle("");
          return;
        }
        final String badge = ExplorerDetails.badge(e);
        this.setText(ExplorerDetails.treeLabel(e) + (badge.isEmpty() ? "" : "   [" + badge + "]"));
        this.setStyle(e.has(ExplorerIndex.Label.MISSING) ? "-fx-text-fill: #b45309;" : e.has(ExplorerIndex.Label.SUPPORTED) ? "-fx-text-fill: #166534;" : "-fx-text-fill: #374151;");
      }
    });
    this.tree.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> this.select(b == null ? null : b.getValue()));
    this.tree.setMinWidth(260);

    this.detail.setPadding(new Insets(10));
    final ScrollPane detailScroll = new ScrollPane(this.detail);
    detailScroll.setFitToWidth(true);
    this.technical.setEditable(false);
    this.technical.setWrapText(false);
    this.technical.setFont(Font.font("Consolas", 11));
    this.technical.setPrefRowCount(10);
    this.technical.setId("explorer.technical");
    this.openButton.setId("explorer.open");
    this.openButton.setMaxWidth(Double.MAX_VALUE);
    this.openButton.setOnAction(e -> this.openSelected());
    this.openWhy.setWrapText(true);
    this.openWhy.setId("explorer.openWhy");
    this.copyCommand.setId("explorer.copyCommand");
    this.copyCommand.setOnAction(e -> {
      if(this.selected != null && !this.selected.attr("export_command").isEmpty()) {
        final ClipboardContent cc = new ClipboardContent();
        cc.putString(this.selected.attr("export_command"));
        Clipboard.getSystemClipboard().setContent(cc);
        this.host.say("Export command copied. Run it in PowerShell from the workspace root, then press Refresh index.");
      }
    });
    this.detailTab.setContent(detailScroll);
    this.detailTab.setId("explorer-details-tab");
    this.detailTab.setClosable(false);
    final Tab liveTab = new Tab("Live Game", scroll(this.buildLiveTab()));
    liveTab.setId("explorer-live-tab");
    liveTab.setClosable(false);
    liveTab.setOnSelectionChanged(event -> {
      if(liveTab.isSelected()) {
        this.refreshLive();
      }
    });
    final Tab coverageTab = new Tab("Coverage", scroll(this.coverage));
    coverageTab.setId("explorer-coverage-tab");
    coverageTab.setClosable(false);
    coverageTab.setOnSelectionChanged(event -> {
      if(coverageTab.isSelected()) {
        this.coverage.show();
      }
    });
    this.rightTabs.getTabs().addAll(this.detailTab, liveTab, coverageTab);
    this.rightTabs.setId("explorer.tabs");
    this.rightTabs.setMinWidth(300);

    final SplitPane split = new SplitPane(this.tree, this.rightTabs);
    split.setOrientation(Orientation.HORIZONTAL);
    split.setDividerPositions(0.45);
    split.setId("explorer.split");
    final javafx.scene.layout.BorderPane root = new javafx.scene.layout.BorderPane();
    root.setTop(top);
    root.setCenter(split);
    final Scene scene = new Scene(root, 1040, 700);
    this.stage.setScene(scene);
    this.stage.setMinWidth(820);
    this.stage.setMinHeight(560);
    if(this.host.owner() != null) {
      this.stage.initOwner(this.host.owner());
    }
    this.stage.focusedProperty().addListener((o, a, b) -> {
      if(b && this.shownMode != this.host.mode()) {
        this.select(this.selected);   // the experience mode may have changed in the editor
        this.coverage.showSelection();
      }
    });
    this.select(null);
  }

  private static ScrollPane scroll(final javafx.scene.Node content) {
    final ScrollPane scroll = new ScrollPane(content);
    scroll.setFitToWidth(true);
    scroll.setFitToHeight(true);
    return scroll;
  }

  private HBox identifier(final String title, final String id, final TextField field) {
    final Label label = new Label(title);
    label.setLabelFor(field);
    field.setAccessibleText(title);
    field.setId(id);
    field.setPrefColumnCount(5);
    field.textProperty().addListener((o, a, b) -> this.applySearch());
    return new HBox(4, label, field);
  }

  private VBox buildLiveTab() {
    this.liveSummary.setWrapText(true);
    this.liveCaveat.setWrapText(true);
    this.liveCaveat.setTextFill(Color.web("#6b7280"));
    this.liveList.setId("explorer.liveList");
    this.liveList.setPrefHeight(200);
    this.liveList.setCellFactory(lv -> new ListCell<>() {
      @Override
      protected void updateItem(final ExplorerLive.Actor a, final boolean empty) {
        super.updateItem(a, empty);
        this.setText(empty || a == null ? null : a.character() + "  ·  " + (a.rendered() ? "recent HD callback" : "no recent HD callback") + "  ·  " + (a.studioRig() ? "LOD Character Studio rig available" : "no LOD Character Studio rig"));
      }
    });
    this.liveList.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> this.liveSelected(b));
    this.liveRefresh.setId("explorer.liveRefresh");
    this.liveRefresh.setOnAction(e -> this.refreshLive());
    this.liveOpen.setId("explorer.liveOpen");
    this.liveOpen.setOnAction(e -> {
      final ExplorerLive.Actor a = this.liveList.getSelectionModel().getSelectedItem();
      final ExplorerIndex idx = this.index;
      if(a == null || idx == null || a.studioEntryId().isEmpty()) {
        return;
      }
      final ExplorerOpen.Result r = ExplorerOpen.resolve(idx.get(a.studioEntryId()), idx);
      if(!r.ok()) {
        this.liveWhy.setText(r.refusal());
        return;
      }
      this.host.open(r.plan());
      this.refreshLive();
    });
    this.liveCapture.setId("explorer.liveCapture");
    this.liveCapture.setOnAction(e -> {
      final ExplorerLive.Actor a = this.liveList.getSelectionModel().getSelectedItem();
      if(a != null) {
        this.host.captureLive(a.instanceId());
      }
    });
    this.liveShow.setId("explorer.liveShow");
    this.liveShow.setOnAction(e -> {
      final ExplorerLive.Actor a = this.liveList.getSelectionModel().getSelectedItem();
      if(a != null && !a.studioEntryId().isEmpty()) {
        this.selectEntry(a.studioEntryId());
        this.rightTabs.getSelectionModel().select(this.detailTab);
      }
    });
    this.liveWhy.setWrapText(true);
    final Label intro = new Label("Observe actors reported by the development battle bridge. The HD callback occurs before renderer submission. Opening another editor context ends the connection.");
    intro.setWrapText(true);
    this.liveRecord.setId("coverage-live-record");
    this.liveRecord.setOnAction(event -> {
      final ExplorerLive.Actor actor = this.liveList.getSelectionModel().getSelectedItem();
      if(actor != null) {
        this.coverage.recordLive(this.host.live(), actor.instanceId());
      }
    });
    final VBox box = new VBox(8, intro, this.liveRefresh, this.liveSummary, this.liveList, new FlowPane(8, 8, this.liveOpen, this.liveCapture, this.liveShow, this.liveRecord), this.liveWhy, this.liveCaveat);
    box.setPadding(new Insets(10));
    this.refreshLive();
    return box;
  }

  // ------------------------------------------------------------------------------------------ index lifecycle

  /** Shows the window and loads the cache in the background. */
  public void show() {
    if(this.disposed) {
      return;
    }
    this.stage.show();
    this.stage.toFront();
    if(this.index == null && this.job == null && this.cacheLoad == null) {
      this.loadCache();
    }
  }

  /** Releases the application-owned Explorer on Studio shutdown. Hiding preserves its index and search state. */
  void dispose() {
    if(this.disposed) {
      return;
    }
    this.disposed = true;
    if(this.cacheLoad != null) {
      this.cacheLoad.cancel();
      this.cacheLoad = null;
    }
    if(this.job != null) {
      this.job.cancel();
      this.job = null;
    }
    this.coverage.dispose();
    this.stage.hide();
    this.stage.setScene(null);
  }

  public Stage stage() {
    return this.stage;
  }

  private void loadCache() {
    this.status.setText("Reading the saved index...");
    this.refresh.setDisable(true);
    final Task<ExplorerStore.Loaded> task = new Task<>() {
      @Override
      protected ExplorerStore.Loaded call() {
        return ExplorerStore.loadFor(SceneExplorerPanel.this.roots, SceneExplorerPanel.this.cacheFile, null);
      }
    };
    this.cacheLoad = task;
    task.setOnSucceeded(e -> {
      if(this.cacheLoad == task) {
        this.cacheLoad = null;
        this.refresh.setDisable(false);
        this.cacheLoaded(task.getValue());
      }
    });
    task.setOnFailed(e -> {
      if(this.cacheLoad == task) {
        this.cacheLoad = null;
        this.refresh.setDisable(false);
        this.status.setText("The saved index could not be read: " + task.getException().getMessage());
      }
    });
    final Thread t = new Thread(task, "scene-explorer-load");
    t.setDaemon(true);
    t.start();
  }

  private void cacheLoaded(final ExplorerStore.Loaded l) {
    switch(l.state()) {
      case FRESH -> {
        this.setIndex(l.index());
        this.status.setText("Index ready: " + l.index().entries.size() + " entries. Catalog and metadata fingerprints match. Refresh after game-file changes.");
      }
      case STALE -> {
        this.setIndex(l.index());
        this.status.setText("Stale index shown: " + l.reason() + " Press Refresh index to update it.");
        this.status.setTextFill(Color.web("#b45309"));
      }
      case MISSING, DAMAGED -> {
        this.status.setText(l.reason() + " Building it now (one time, in the background).");
        this.startBuild();
      }
    }
  }

  /** Starts a background rebuild with progress and cancel; the current index stays usable meanwhile. */
  public void startBuild() {
    if(this.disposed || this.cacheLoad != null || this.job != null) {
      return;
    }
    this.busy.set(true);
    this.refresh.setDisable(true);
    this.progress.setVisible(true);
    this.progress.setManaged(true);
    this.cancel.setVisible(true);
    this.cancel.setManaged(true);
    this.progress.setProgress(0);
    this.status.setTextFill(Color.BLACK);
    this.job = ExplorerStore.startBuild(this.roots, this.cacheFile, new ExplorerStore.Listener() {
      @Override
      public void progress(final String phase, final double fraction) {
        SceneExplorerPanel.this.postBuildUpdate(() -> {
          SceneExplorerPanel.this.progress.setProgress(fraction);
          SceneExplorerPanel.this.progressText.setText(phase + "...");
        });
      }

      @Override
      public void done(final ExplorerIndex idx) {
        SceneExplorerPanel.this.postBuildUpdate(() -> {
          SceneExplorerPanel.this.finishBuild();
          SceneExplorerPanel.this.setIndex(idx);
          SceneExplorerPanel.this.status.setText("Index built: " + idx.entries.size() + " entries, saved for next time.");
        });
      }

      @Override
      public void failed(final String message) {
        SceneExplorerPanel.this.postBuildUpdate(() -> {
          SceneExplorerPanel.this.finishBuild();
          SceneExplorerPanel.this.status.setText("The index could not be built: " + message);
        });
      }

      @Override
      public void cancelled() {
        SceneExplorerPanel.this.postBuildUpdate(() -> {
          SceneExplorerPanel.this.finishBuild();
          SceneExplorerPanel.this.status.setText("Indexing cancelled. The previous index (if any) is unchanged.");
        });
      }
    });
  }

  private void postBuildUpdate(final Runnable update) {
    Platform.runLater(() -> {
      if(!this.disposed) {
        update.run();
      }
    });
  }

  private void finishBuild() {
    this.job = null;
    this.busy.set(false);
    this.refresh.setDisable(false);
    this.progress.setVisible(false);
    this.progress.setManaged(false);
    this.cancel.setVisible(false);
    this.cancel.setManaged(false);
    this.progressText.setText("");
  }

  /** Test hook and normal path: installs an index and redraws everything. */
  public void setIndex(final ExplorerIndex idx) {
    this.index = idx;
    this.coverage.index(idx);
    final String keep = this.characterBox.getValue();
    this.updatingFilters = true;
    try {
      this.characterBox.getItems().setAll("Any character");
      for(final Entry e : idx.childrenOf("root:characters")) {
        if(e.kind() == Kind.CHARACTER) {
          this.characterBox.getItems().add(e.title());
        }
      }
      this.characterBox.setValue(this.characterBox.getItems().contains(keep) ? keep : "Any character");
    } finally {
      this.updatingFilters = false;
    }
    this.applySearch();
    this.refreshLive();
  }

  // ------------------------------------------------------------------------------------------ search and tree

  private ExplorerSearch.Filters filters() {
    final String d = this.discBox.getValue();
    final int disc = d == null || d.startsWith("Any") ? 0 : Integer.parseInt(d.substring(d.length() - 1));
    final String dm = this.domainBox.getValue();
    final String domain = dm == null || dm.startsWith("Field and") ? "" : dm.startsWith("Field") ? "field" : "battle";
    final String ch = this.characterBox.getValue();
    String key = "";
    if(ch != null && !ch.startsWith("Any") && this.index != null) {
      for(final Entry e : this.index.childrenOf("root:characters")) {
        if(e.kind() == Kind.CHARACTER && e.title().equals(ch)) {
          key = e.character();
        }
      }
    }
    return new ExplorerSearch.Filters(disc, domain, key, this.supportedOnly.isSelected());
  }

  /** Runs the current query and filters over the index and rebuilds the tree. */
  public void applySearch() {
    if(this.updatingFilters) {
      return;
    }
    final ExplorerIndex idx = this.index;
    if(idx == null) {
      this.tree.setRoot(null);
      return;
    }
    final String keep = this.selected == null ? null : this.selected.id();
    final var ids = new ExplorerSearch.Identifiers(number(this.exactCut), number(this.animationFile), number(this.animationSlot));
    this.result = ExplorerSearch.search(idx, this.search.getText(), this.filters(), ids);
    final boolean filtering = this.result.visible() != null;
    this.resultCount.setText(ids.invalid() ? "Enter a whole non-negative number in the exact identifier fields."
      : !filtering ? "" : this.result.matches().isEmpty()
        ? "No inventory entries match. Clear an identifier or widen the inventory filters."
        : this.result.matches().size() + (this.result.matches().size() == 1 ? " match" : " matches"));
    final TreeItem<Entry> root = new TreeItem<>();
    for(final Entry r : idx.roots()) {
      if(!filtering || this.result.visible().contains(r.id())) {
        root.getChildren().add(new LazyItem(r, idx, this.result.visible()));
      }
    }
    this.tree.setRoot(root);
    if(filtering && this.result.matches().size() <= 120) {
      this.expandAll(root);
    }
    if(keep != null && idx.get(keep) != null && (!filtering || this.result.visible().contains(keep))) {
      this.selectEntry(keep);
    }
  }

  private static Integer number(final TextField field) {
    final String value = field.getText().strip();
    if(value.isEmpty()) {
      return null;
    }
    try {
      return Integer.parseInt(value);
    } catch(final NumberFormatException invalid) {
      return -1;
    }
  }

  private void expandAll(final TreeItem<Entry> item) {
    for(final TreeItem<Entry> c : item.getChildren()) {
      if(!((LazyItem)c).leaf()) {
        c.setExpanded(true);
        this.expandAll(c);
      }
    }
  }

  /** A tree item that creates its children the first time it is opened (the inventory has about 14,000 entries). */
  private static final class LazyItem extends TreeItem<Entry> {
    private final ExplorerIndex idx;
    private final Set<String> visible;
    private boolean loadedKids;

    LazyItem(final Entry e, final ExplorerIndex idx, final Set<String> visible) {
      super(e);
      this.idx = idx;
      this.visible = visible;
    }

    boolean leaf() {
      return this.idx.childrenOf(this.getValue().id()).stream().noneMatch(c -> this.visible == null || this.visible.contains(c.id()));
    }

    @Override
    public boolean isLeaf() {
      return this.leaf();
    }

    @Override
    public javafx.collections.ObservableList<TreeItem<Entry>> getChildren() {
      if(!this.loadedKids) {
        this.loadedKids = true;
        final List<TreeItem<Entry>> kids = new ArrayList<>();
        for(final Entry c : this.idx.childrenOf(this.getValue().id())) {
          if(this.visible == null || this.visible.contains(c.id())) {
            kids.add(new LazyItem(c, this.idx, this.visible));
          }
        }
        super.getChildren().setAll(kids);
      }
      return super.getChildren();
    }
  }

  /** Selects an entry by id, expanding its ancestors (clears a filter that would hide it). */
  public boolean selectEntry(final String id) {
    final ExplorerIndex idx = this.index;
    if(idx == null || idx.get(id) == null) {
      return false;
    }
    if(this.result != null && this.result.visible() != null && !this.result.visible().contains(id)) {
      this.exactCut.clear();
      this.animationFile.clear();
      this.animationSlot.clear();
      this.search.setText("");
      this.discBox.setValue("Any disc");
      this.domainBox.setValue("Field and battle");
      this.characterBox.setValue("Any character");
      this.supportedOnly.setSelected(false);
      this.applySearch();
    }
    final List<String> path = new ArrayList<>();
    for(Entry e = idx.get(id); e != null; e = e.parent() == null ? null : idx.get(e.parent())) {
      path.add(0, e.id());
    }
    TreeItem<Entry> cur = this.tree.getRoot();
    for(final String p : path) {
      TreeItem<Entry> next = null;
      for(final TreeItem<Entry> c : cur.getChildren()) {
        if(c.getValue().id().equals(p)) {
          next = c;
          break;
        }
      }
      if(next == null) {
        return false;
      }
      cur = next;
      if(!p.equals(id)) {
        cur.setExpanded(true);
      }
    }
    this.tree.getSelectionModel().select(cur);
    this.tree.scrollTo(this.tree.getSelectionModel().getSelectedIndex());
    return true;
  }

  // ------------------------------------------------------------------------------------------ details and open

  private void select(final Entry e) {
    this.selected = e;
    this.shownMode = this.host.mode();
    this.detail.getChildren().clear();
    if(e == null || this.index == null) {
      final Label hint = new Label(this.index == null ? "The inventory is loading." : "Select a scene, character, model or animation on the left.");
      hint.setWrapText(true);
      this.detail.getChildren().addAll(hint);
      this.openButton.setDisable(true);
      this.openWhy.setText("");
      return;
    }
    final ExplorerDetails.Details d = ExplorerDetails.describe(e, this.index, this.shownMode);
    final Label title = new Label(d.title());
    title.setFont(Font.font(null, FontWeight.BOLD, 17));
    title.setWrapText(true);
    title.setId("explorer.title");
    final Label kind = new Label(d.kindLine());
    kind.setTextFill(Color.web("#6b7280"));
    final FlowPane chips = new FlowPane(6, 4);
    for(final String c : d.chips()) {
      final Label l = new Label(c);
      l.setStyle("-fx-background-color: #eef2f7; -fx-padding: 2 8 2 8; -fx-background-radius: 9; -fx-font-size: 11px;");
      chips.getChildren().add(l);
    }
    final Label summary = new Label(d.summary());
    summary.setWrapText(true);
    summary.setId("explorer.summary");
    final ExplorerOpen.Result r = ExplorerOpen.resolve(e, this.index);
    this.openButton.setText(r.ok() && r.plan().clipFile() != null ? "Open animation for editing" : "Open character for posing");
    this.openButton.setDisable(!r.ok());
    this.openWhy.setWrapText(true);
    this.openWhy.setText(r.ok() ? (r.plan().summary() + " " + this.host.contextNotice(r.plan())).strip() : r.refusal());
    this.openWhy.setTextFill(r.ok() ? Color.web("#166534") : Color.web("#b45309"));
    this.detail.getChildren().addAll(title, kind, chips, summary);
    if(e.kind() == ExplorerIndex.Kind.FIELD_ACTOR) {
      final Button npc = new Button("Author NPC rule…");
      npc.setOnAction(event -> StudioNpcRules.author(npc.getScene().getWindow(), this.roots.gameFiles(), null, null,
        row -> Integer.toString(row.archiveBank()).equals(e.attr("bank")) && Integer.toString(row.modelIndex()).equals(e.attr("model_index"))
          && ("DRGN" + (20 + row.scene().disc())).equals(e.attr("archive"))
          && row.scene().cut() == e.cut() && row.scene().disc() == e.disc(), () -> this.selected == e));
      this.detail.getChildren().add(npc);
    }
    if(r.ok()) {
      this.detail.getChildren().add(this.openButton);
    }
    this.detail.getChildren().add(this.openWhy);
    for(final String[] f : d.facts()) {
      final Label k = new Label(f[0]);
      k.setTextFill(Color.web("#6b7280"));
      k.setFont(Font.font(11));
      final Label v = new Label(f[1]);
      v.setWrapText(true);
      this.detail.getChildren().add(new VBox(0, k, v));
    }
    if(!d.technical().isEmpty()) {
      final Label h = new Label("Technical details and provenance");
      h.setFont(Font.font(null, FontWeight.BOLD, 12));
      this.technical.setText(d.technical());
      this.detail.getChildren().addAll(h, this.technical);
    }
    if(!e.attr("export_command").isEmpty() && this.shownMode.atLeast(ExperienceMode.INTERMEDIATE)) {
      this.detail.getChildren().add(this.copyCommand);
    }
    final Label note = new Label("Names marked \"community name\" come from the TLoD Assets Manager database and are not verified by the game.");
    note.setWrapText(true);
    note.setTextFill(Color.web("#6b7280"));
    note.setFont(Font.font(11));
    this.detail.getChildren().add(note);
  }

  /** Opens the selected entry through the editor. Returns the refusal text when it cannot be opened. */
  public String openSelected() {
    final ExplorerOpen.Result r = ExplorerOpen.resolve(this.selected, this.index);
    if(!r.ok()) {
      this.openWhy.setText(r.refusal());
      this.host.say("Not opened: " + r.refusal());
      return r.refusal();
    }
    final boolean wasConnected = this.host.live() != null;
    final boolean ok = this.host.open(r.plan());
    this.refreshLive();
    if(ok) {
      this.host.say("Scene Explorer opened: " + r.plan().summary()
        + (this.liveView.connected() || !wasConnected ? "" : " Live Game disconnected. Use Connect in the editor."));
    }
    return "";
  }

  // ------------------------------------------------------------------------------------------ live

  public void refreshLive() {
    final ExplorerLive.View v = ExplorerLive.of(this.host.live(), this.index);
    this.liveView = v;
    final StringBuilder b = new StringBuilder();
    b.append(v.connected() ? "Connected. " : "").append(v.sceneNote());
    if(v.connected() && !v.scene().isEmpty()) {
      b.append("\nScene reported by the game: ").append(v.scene());
    }
    b.append("\n").append(v.actors().size()).append(" actor").append(v.actors().size() == 1 ? "" : "s").append(" observed in this snapshot.");
    this.liveSummary.setText(b.toString());
    this.liveCaveat.setText(v.caveat());
    final ExplorerLive.Actor keep = this.liveList.getSelectionModel().getSelectedItem();
    this.liveList.getItems().setAll(v.actors());
    if(keep != null) {
      for(final ExplorerLive.Actor a : v.actors()) {
        if(a.instanceId().equals(keep.instanceId())) {
          this.liveList.getSelectionModel().select(a);
        }
      }
    }
    this.liveSelected(this.liveList.getSelectionModel().getSelectedItem());
  }

  private void liveSelected(final ExplorerLive.Actor a) {
    final boolean has = a != null;
    this.liveOpen.setDisable(!has || !a.studioRig());
    this.liveCapture.setDisable(!has);
    this.liveShow.setDisable(!has || a.studioEntryId().isEmpty());
    this.liveRecord.setDisable(!has || this.liveView == null || !"battle".equalsIgnoreCase(this.liveView.domain()));
    this.liveWhy.setText(!has ? "" : a.note() + " Draw state: " + a.renderedBasis() + ". Engine animation index " + a.engineAnimIndex() + " (animation name: " + a.animationNameStatus() + ").");
  }

  // ------------------------------------------------------------------------------------------ test and screenshot hooks

  /** Redraws the details (for example after the experience mode changed in the editor). */
  public void refreshDetails() {
    this.select(this.selected);
    this.coverage.showSelection();
  }

  public ExplorerIndex index() {
    return this.index;
  }

  public ExplorerSearch.Result result() {
    return this.result;
  }

  public Entry selected() {
    return this.selected;
  }

  public ExplorerLive.View liveView() {
    return this.liveView;
  }

  public String statusText() {
    return this.status.getText();
  }

  public boolean building() {
    return this.busy.get();
  }

  public ExplorerStore.Job job() {
    return this.job;
  }

  public TextField searchField() {
    return this.search;
  }

  public TreeView<Entry> tree() {
    return this.tree;
  }

  public Button openButton() {
    return this.openButton;
  }

  public String openWhyText() {
    return this.openWhy.getText();
  }

  public VBox detailBox() {
    return this.detail;
  }

  public TabPane tabs() {
    return this.rightTabs;
  }

  CoveragePanel coverage() {
    return this.coverage;
  }

  public ListView<ExplorerLive.Actor> liveList() {
    return this.liveList;
  }

  public Button refreshButton() {
    return this.refresh;
  }

  public Button cancelButton() {
    return this.cancel;
  }

  public ComboBox<String> discBox() {
    return this.discBox;
  }

  public ComboBox<String> domainBox() {
    return this.domainBox;
  }

  public ComboBox<String> characterBox() {
    return this.characterBox;
  }

  public CheckBox supportedBox() {
    return this.supportedOnly;
  }

  public void applyFilters(final Runnable r) {
    r.run();
    this.applySearch();
  }

  /** Names of the controls, for the control inventory. */
  public static List<String> controlNames() {
    return List.of("explorer.search", "explorer.disc", "explorer.domain", "explorer.character", "explorer.supported", "explorer.refresh", "explorer.cancel", "explorer.tree", "explorer.open",
      "explorer.copyCommand", "explorer.tabs", "explorer.liveRefresh", "explorer.liveList", "explorer.liveOpen", "explorer.liveCapture", "explorer.liveShow");
  }
}
