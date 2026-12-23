package legend.game.posestudio;

import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import legend.game.npc.NpcRegistry;
import legend.game.npc.NpcResolver;
import legend.game.npc.NpcRule;
import legend.game.npc.NpcTargetSnapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class StudioNpcRules extends VBox {
  private final ComboBox<NpcRule> rules = new ComboBox<>();
  private final Label status = new Label();
  private final Label details = new Label();
  private final Button useDefault = new Button("Use default for selected rule");
  private final Button rollback = new Button("Restore previous revision");
  private final Button disable = new Button("Disable all NPC rules");
  private Path state;
  private NpcRegistry.History history;
  private NpcRegistry.Receipt receipt;

  StudioNpcRules() {
    super(6);
    this.rules.setPromptText("Choose an NPC rule");
    this.rules.setConverter(new javafx.util.StringConverter<>() {
      @Override public String toString(final NpcRule rule) {
        return rule == null ? "" : rule.id() + " · " + rule.scope() + " · " + (rule.packageId() == null ? "Use default" : rule.packageId());
      }
      @Override public NpcRule fromString(final String text) { throw new UnsupportedOperationException("Read-only selector"); }
    });
    this.details.setWrapText(true);
    this.status.setWrapText(true);
    this.rules.valueProperty().addListener((o, a, b) -> this.describe());
    this.useDefault.setOnAction(e -> this.edit(false, false));
    this.rollback.setOnAction(e -> this.edit(true, false));
    this.disable.setOnAction(e -> this.edit(false, true));
    final Button refresh = new Button("Refresh NPCs");
    refresh.setOnAction(e -> this.refresh(this.state));
    this.getChildren().addAll(new Label("Restart Play HD to apply verified NPC packages. Legacy packages are dry runs."), this.rules,
      new HBox(7, this.useDefault, this.rollback, this.disable, refresh), this.details, this.status);
  }

  void refresh(final Path state) {
    this.state = state;
    this.receipt = null;
    this.history = null;
    this.rules.getItems().clear();
    try {
      if(state == null) throw new IOException("Choose a prepared game environment to manage NPC rules.");
      this.history = NpcRegistry.read(state);
      this.rules.getItems().setAll(this.history.current().rules());
      final var last = NpcRegistry.lastReceipt(state);
      if(last != null && NpcRegistry.revisionPin(this.history.current()).equals(last.revisionPin())) this.receipt = last;
      this.status.setText("Revision " + this.history.current().number() + (this.history.current().disabled() ? " · Disabled" : ""));
      this.rules.getSelectionModel().selectFirst();
    } catch(final IOException e) {
      this.status.setText("NPC rules unavailable: " + e.getMessage());
    }
    this.describe();
  }

  private void describe() {
    final NpcRule selected = this.rules.getValue();
    this.useDefault.setDisable(this.history == null || selected == null || selected.packageId() == null);
    this.rollback.setDisable(this.history == null || this.history.previous() == null);
    this.disable.setDisable(this.history == null || this.history.current().disabled() || this.history.current().rules().isEmpty());
    final String selection = selected == null ? "" : "Selected rule: " + selected.id() + " · " + selected.qualifiers()
      + "\nPackage: " + (selected.packageId() == null ? "Use default" : selected.packageId() + " @ " + selected.packageSha()) + '\n';
    this.details.setText(selection + (this.receipt == null ? "No current NPC receipt." : "Last NPC decision: " + this.receipt.recordedAt()
      + " · " + location(this.receipt.target()) + "\n" + decision(this.receipt.decision())));
  }

  private void edit(final boolean restore, final boolean disableAll) {
    final var selected = this.rules.getValue();
    final long expected = this.history.current().number();
    try {
      if(restore) NpcRegistry.rollback(this.state, expected);
      else NpcRegistry.publish(this.state, expected, old -> new NpcRegistry.Revision(expected, disableAll || old.disabled(),
        disableAll ? old.rules() : old.rules().stream().map(rule -> rule == selected
          || rule.id().equals(selected.id()) ? new NpcRule(rule.id(), rule.scope(), rule.modelSha(), rule.timSha(), rule.qualifiers(), null, null) : rule).toList()));
      this.refresh(this.state);
    } catch(final IOException e) {
      this.status.setText(e.getMessage());
    }
  }

  private record Match(NativeActorCatalog.Row row, NpcTargetSnapshot target) {
    @Override public String toString() { return this.row.name() + " · " + location(this.target); }
  }
  private record Catalog(List<Match> choices, List<Match> field) { }

  static void author(final Window owner, final Path retail, final NativeActorCatalog.Row indexed,
                     final NpcTargetSnapshot live, final Predicate<NativeActorCatalog.Row> offline,
                     final BooleanSupplier stillCurrent) {
    final Path state = StudioPackagePanel.configuredState();
    if(state == null || retail == null) {
      error(owner, "Choose a game environment and extracted retail files before authoring NPC rules.");
      return;
    }
    if(live != null && !live.eligible()) {
      error(owner, "This live actor is reserved or does not have verified retail NPC provenance.");
      return;
    }
    final Dialog<Void> progress = new Dialog<>();
    progress.initOwner(owner);
    progress.setTitle("Scan retail NPC appearances");
    progress.getDialogPane().setContent(new Label("Reading catalog identities and checking retail TIM files…"));
    progress.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
    final var task = new Task<Catalog>() {
      @Override protected Catalog call() throws IOException {
        final var files = new NativeResourceFiles(retail);
        final var hashes = new HashMap<String, String>();
        final List<Match> field = new ArrayList<>();
        final List<Match> choices = new ArrayList<>();
        for(final var row : NativeActorCatalog.field(files, Map.of())) {
          if(this.isCancelled()) return null;
          if(row.texture() == null) continue;
          final String texture = hash(files, hashes, row.texture(), true);
          if(texture.isEmpty()) continue;
          final var target = NativeActorCatalog.npcTarget(row, hash(files, hashes, row.model(), false), texture);
          final var match = new Match(row, target);
          field.add(match);
          if(live == null && (indexed != null ? sameLocation(indexed, row) : offline.test(row)) && target.eligible()) choices.add(match);
        }
        return new Catalog(choices, field);
      }
    };
    task.setOnSucceeded(e -> {
      progress.close();
      if(stillCurrent.getAsBoolean()) showAuthor(owner, state, task.getValue(), live, stillCurrent);
      else error(owner, "The selected actor changed. Select its current entry and try again.");
    });
    task.setOnFailed(e -> {
      progress.close();
      error(owner, task.getException().getMessage());
    });
    progress.setOnCloseRequest(e -> { if(task.isRunning()) task.cancel(); });
    progress.show();
    Thread.ofVirtual().name("npc-catalog-scan").start(task);
  }

  private static String hash(final NativeResourceFiles files, final Map<String, String> hashes, final String path, final boolean tim) throws IOException {
    if(!hashes.containsKey(path)) {
      final byte[] bytes = files.read(path);
      final boolean verified = !tim || NpcTargetSnapshot.validRetailTim(bytes);
      hashes.put(path, verified ? StudioCharacterGlb.sha256(bytes) : "");
    }
    return hashes.get(path);
  }

  private static boolean sameLocation(final NativeActorCatalog.Row a, final NativeActorCatalog.Row b) {
    return a.modelIndex() == b.modelIndex() && a.scene().cut() == b.scene().cut() && a.scene().disc() == b.scene().disc()
      && a.archiveBank() == b.archiveBank() && a.chapterBranch() == b.chapterBranch();
  }

  private static void showAuthor(final Window owner, final Path state, final Catalog catalog,
                                 final NpcTargetSnapshot live, final BooleanSupplier stillCurrent) {
    try {
      if(live == null && catalog.choices().isEmpty()) throw new IOException("No eligible retail appearance was found for this catalog row.");
      final var history = NpcRegistry.read(state);
      final var dialog = new Dialog<ButtonType>();
      dialog.initOwner(owner);
      dialog.setTitle("Author NPC rule");
      final var publish = new ButtonType("Publish NPC rule", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
      dialog.getDialogPane().getButtonTypes().addAll(publish, ButtonType.CANCEL);
      final var targetChoice = new ComboBox<Match>();
      targetChoice.getItems().setAll(catalog.choices());
      targetChoice.getSelectionModel().selectFirst();
      final var scope = new ComboBox<NpcRule.Scope>();
      scope.getItems().add(NpcRule.Scope.SCENE);
      if(live != null) scope.getItems().add(NpcRule.Scope.PLACED_ACTOR);
      scope.setValue(live == null ? NpcRule.Scope.SCENE : NpcRule.Scope.PLACED_ACTOR);
      final var options = new ComboBox<String>();
      final var packages = NpcRegistry.packages(state);
      options.getItems().add("Use default");
      packages.forEach(p -> options.getItems().add(p.id()));
      options.getSelectionModel().selectFirst();
      final var preview = new TextArea();
      preview.setEditable(false);
      preview.setPrefColumnCount(75);
      preview.setPrefRowCount(9);
      final var outcomes = new Label();
      outcomes.setWrapText(true);
      final Runnable show = () -> {
        final var target = live != null ? live : targetChoice.getValue().target();
        final var matching = catalog.field().stream().filter(m -> target.model_sha256().equals(m.target().model_sha256())
          && target.tim_sha256().equals(m.target().tim_sha256())).toList();
        preview.setText("Global appearance: " + matching.size() + " matching catalog rows. "
          + (matching.size() > 1 ? "Collision: a global rule can affect multiple rows." : "") + "\n"
          + String.join("\n", matching.stream().map(Match::toString).toList()));
        if(!matching.isEmpty() && !scope.getItems().contains(NpcRule.Scope.GLOBAL_APPEARANCE)) scope.getItems().add(NpcRule.Scope.GLOBAL_APPEARANCE);
        if(matching.isEmpty()) {
          if(scope.getValue() == NpcRule.Scope.GLOBAL_APPEARANCE) scope.setValue(NpcRule.Scope.SCENE);
          scope.getItems().remove(NpcRule.Scope.GLOBAL_APPEARANCE);
        }
        final var result = NpcResolver.resolve(target, history.current().activeRules());
        outcomes.setText("Current rules: " + decision(result));
      };
      targetChoice.valueProperty().addListener((o, a, b) -> show.run());
      show.run();
      final var pane = new VBox(8, new Label(live != null ? location(live) : "Offline appearance (placement and spawn are unproven)."));
      if(live == null) pane.getChildren().add(targetChoice);
      pane.getChildren().addAll(new Label("Check catalog matches before choosing Global appearance:"), preview,
        new HBox(8, new Label("Scope"), scope, new Label("Package"), options), outcomes);
      dialog.getDialogPane().setContent(pane);
      if(dialog.showAndWait().orElse(ButtonType.CANCEL) != publish) return;
      if(!stillCurrent.getAsBoolean()) throw new IOException("The actor changed; no rule was published.");
      final var target = live != null ? live : targetChoice.getValue().target();
      final int selection = options.getSelectionModel().getSelectedIndex();
      final var pkg = selection == 0 ? null : packages.get(selection - 1);
      final var draft = NpcRule.forTarget("npc-" + UUID.randomUUID(), scope.getValue(), target, pkg == null ? null : pkg.id(), pkg == null ? null : pkg.sha256());
      final String id = history.current().rules().stream().filter(existing -> existing.sameSelector(draft)).map(NpcRule::id).findFirst().orElse(draft.id());
      final var rule = new NpcRule(id, draft.scope(), draft.modelSha(), draft.timSha(), draft.qualifiers(), draft.packageId(), draft.packageSha());
      NpcRegistry.publish(state, history.current().number(), old -> {
        final var rules = new ArrayList<>(old.rules().stream().filter(existing -> !existing.sameSelector(rule)).toList());
        rules.add(rule);
        return new NpcRegistry.Revision(old.number(), old.disabled(), rules);
      });
    } catch(final IOException | IllegalArgumentException e) {
      error(owner, e.getMessage());
    }
  }

  private static String decision(final NpcResolver.Decision decision) {
    return decision.outcome() + " · Matching: " + decision.matching() + " · Winner: "
      + (decision.winner() == null ? "none" : decision.winner()) + (decision.packageId() == null ? "" : " · Package: " + decision.packageId());
  }

  private static String location(final NpcTargetSnapshot target) {
    return "Disc " + target.disc() + " · Bank " + target.archive_bank() + " · Branch " + target.chapter_branch()
      + " · Cut " + target.cut() + " · Model " + target.sobjIndex_12e()
      + (target.sobjIndex_130() == null ? "" : " · Scene " + target.scene() + " · Placed actor " + target.sobjIndex_130());
  }

  private static void error(final Window owner, final String message) {
    final var alert = new Alert(Alert.AlertType.ERROR, message);
    alert.initOwner(owner);
    alert.setHeaderText("NPC rule unavailable");
    alert.show();
  }
}
