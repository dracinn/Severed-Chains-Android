package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import legend.game.combat.hd.BattleCharacters;
import legend.game.combat.hd.ImportedBattlePackageIntegrity;
import legend.game.combat.hd.UserBattleReplacement;
import legend.game.combat.hd.UserFieldReplacement;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One place to see and change which imported models the game will use: the battle form and field family of all nine characters. It only changes the per-character selection files; built packages,
 * built-in HD models and corrections are never touched.
 */
final class StudioReplacementsDialog {
  /** Row id of Dart's field replacement; the other field rows are {@code <character>-field} and battle rows use the character id. */
  static final String DART_FIELD = "dart-field";

  /** The field character a row stands for, or null for a battle row. */
  private static String fieldCharacter(final String rowId) {
    return DART_FIELD.equals(rowId) ? "dart-native" : rowId.endsWith("-field") ? rowId : null;
  }

  /** One row's controls. */
  static final class Row {
    final String id;
    final String name;
    final Label active = new Label();
    final ComboBox<String> stored = new ComboBox<>();
    final Button enable = new Button("Use this");
    final Button disable = new Button("Use built-in");

    private Row(final String id, final String name) {
      this.id = id;
      this.name = name;
    }
  }

  final Map<String, Row> rows = new LinkedHashMap<>();
  final Label environment = new Label();
  final Label status = new Label();
  final Button choose = new Button("Choose Game Environment...");
  final Button restoreAll = new Button("Use Built-in Models for Everyone");
  private final StudioNpcRules npc = new StudioNpcRules();
  private Path state;

  StudioReplacementsDialog(final Path state) {
    this.state = state;
    for(final BattleCharacters.Entry c : BattleCharacters.ALL) {
      this.rows.put(c.id(), new Row(c.id(), c.displayName() + " · Battle"));
    }
    this.rows.put(DART_FIELD, new Row(DART_FIELD, "Dart · Field"));
    for(final BattleCharacters.Entry c : BattleCharacters.ALL) {
      if(!"dart".equals(c.id())) {
        this.rows.put(c.id() + "-field", new Row(c.id() + "-field", c.displayName() + " · Field"));
      }
    }
  }

  VBox build() {
    final GridPane grid = new GridPane();
    grid.setHgap(8);
    grid.setVgap(4);
    int line = 0;
    boolean fieldSection = false;
    for(final Row row : this.rows.values()) {
      if(line == 0 || !fieldSection && fieldCharacter(row.id) != null) {
        fieldSection = fieldCharacter(row.id) != null;
        grid.add(heading(fieldSection ? "Outside battle (walking around)" : "In battle"), 0, line++, 5, 1);
        grid.addRow(line++, new Label("Character"), new Label("Selected for next launch"), new Label("Your imported packages"));
      }
      row.active.setWrapText(true);
      row.active.setPrefWidth(250);
      row.stored.setPrefWidth(240);
      row.stored.setPromptText("Choose a package");
      row.stored.setAccessibleText(row.name + " packages");
      row.stored.setCellFactory(this::packageCell);
      row.stored.setButtonCell(this.packageCell(null));
      row.stored.valueProperty().addListener((o, a, b) -> row.enable.setDisable(b == null));
      row.enable.setOnAction(e -> this.enable(row.id, row.stored.getValue()));
      row.disable.setOnAction(e -> this.disable(row.id));
      grid.addRow(line++, new Label(row.name.substring(0, row.name.indexOf(" · "))), row.active, row.stored, row.enable, row.disable);
    }
    grid.add(heading("Independent battle weapons"), 0, line++, 5, 1);
    for(var c : BattleCharacters.ALL) {
      if(c.weaponProperty() == null) continue;
      Label active = new Label();
      Button reset = new Button("Use built-in weapon");
      reset.setOnAction(event -> {
        try {
          legend.game.combat.hd.UserWeaponReplacement.disable(this.state, c);
          ReplaySupport.forgetWeaponVerifications();
          this.refresh();
        } catch(Exception error) {
          this.status.setText(error.getMessage());
        }
      });
      this.weaponRows.add(() -> {
        reset.setDisable(this.state == null);
        try {
          var selected = this.state == null ? null : legend.game.combat.hd.UserWeaponReplacement.selected(this.state, c);
          active.setText(selected == null ? "Built-in" : selected.name());
        } catch(Exception invalid) {
          active.setText("Invalid package (built-in fallback)");
        }
      });
      grid.addRow(line++, new Label(c.displayName()), active, reset);
    }
    grid.add(heading("NPCs"), 0, line++, 5, 1);
    grid.add(this.npc, 0, line, 5, 1);
    // Buttons, names and headings keep their full text; the two flexible columns give way first.
    for(final var node : grid.getChildren()) {
      if(node instanceof Button button) {
        button.setMinWidth(Region.USE_PREF_SIZE);
      } else if(node instanceof Label label && !label.isWrapText()) {
        label.setMinWidth(Region.USE_PREF_SIZE);
      }
    }
    for(final Row row : this.rows.values()) {
      row.active.setMinWidth(140);
      row.stored.setMinWidth(160);
    }
    this.environment.setWrapText(true);
    this.status.setWrapText(true);
    final Label note = new Label("Changes take effect the next time you start Play HD. Going back to a built-in model keeps your packages.");
    note.setWrapText(true);
    this.choose.setOnAction(e -> this.chooseEnvironment());
    this.restoreAll.setOnAction(e -> this.restoreAll());
    final Label intro = new Label("Each character has two models: one for battles and one for walking around. \"Built-in\" is the game's own model; \"Imported\" is yours.");
    intro.setWrapText(true);
    final ScrollPane list = new ScrollPane(grid);
    list.setFitToWidth(true);
    list.setPrefViewportHeight(430);
    list.setPrefViewportWidth(860);
    final VBox box = new VBox(10, intro, this.environment, this.choose, list, this.restoreAll, note, this.status);
    box.setPadding(new Insets(8));
    this.refresh();
    return box;
  }

  private static Label heading(final String text) {
    final Label label = new Label(text);
    label.setStyle("-fx-font-weight: bold; -fx-padding: 8 0 2 0;");
    return label;
  }

  private ListCell<String> packageCell(final ListView<String> list) {
    return new ListCell<>() {
      @Override
      protected void updateItem(final String name, final boolean empty) {
        super.updateItem(name, empty);
        this.setText(empty || name == null ? null : StudioReplacementsDialog.this.label(name));
      }
    };
  }

  private String label(final String packageId) {
    return this.state == null ? packageId : StudioDisplayNames.packageLabel(this.state.resolve(UserBattleReplacement.DIRECTORY).resolve(packageId));
  }

  private final List<Runnable> weaponRows = new ArrayList<>();

  void refresh() {
    this.npc.refresh(this.state);
    if(this.state != null) ReplaySupport.weaponState = this.state;
    this.weaponRows.forEach(Runnable::run);
    final String versionNote = StudioCompanion.versionNote(this.state);
    this.environment.setText(this.state == null ? "No game environment chosen. Choose the \"state\" folder of the game that Play HD launches."
      : "Game environment: " + this.state + (versionNote.isEmpty() ? "" : "\n" + versionNote));
    this.restoreAll.setDisable(this.state == null);
    // Every package is verified once here, not once per row.
    final List<Listed> packages = this.listPackages();
    for(final Row row : this.rows.values()) {
      row.stored.getItems().clear();
      row.stored.setValue(null);
      row.stored.setDisable(this.state == null);
      row.enable.setDisable(true);
      row.disable.setDisable(true);
      if(this.state == null) {
        row.active.setText("Unknown");
        continue;
      }
      try {
        final String field = fieldCharacter(row.id);
        if(packages == null) {
          throw new IOException("The package folder could not be read");
        }
        row.stored.getItems().setAll(packages.stream().filter(listed -> listed.belongsTo(field, row.id)).map(Listed::name).toList());
        final Path selection = UserBattleReplacement.root(this.state).resolve(field != null ? UserFieldReplacement.selectionName(field) : UserBattleReplacement.selectionName(row.id));
        row.disable.setDisable(!AssetPublication.exists(selection));
        final var selected = field != null ? UserFieldReplacement.selected(this.state, field) : UserBattleReplacement.selected(this.state, row.id);
        row.active.setText(selected == null ? "Built-in" : "Imported: " + this.label(selected.packageId()));
      } catch(final IOException | RuntimeException e) {
        row.active.setText("Built-in (the selected package failed its check)");
      }
    }
  }

  /** A stored package folder; {@code character} is null when it fails verification. */
  private record Listed(String name, boolean field, String character) {
    /** The same rows StudioBattleReplacement.stored and StudioFieldReplacement.stored give: a damaged package is offered to battle rows, where enabling it explains the problem. */
    boolean belongsTo(final String fieldCharacter, final String rowId) {
      return fieldCharacter != null ? this.field && fieldCharacter.equals(this.character) : this.character == null || !this.field && rowId.equals(this.character);
    }
  }

  /** Null when there is no environment or its package folder cannot be read. */
  private List<Listed> listPackages() {
    if(this.state == null) {
      return null;
    }
    try {
      final Path root = UserBattleReplacement.root(this.state);
      if(!AssetPublication.exists(root)) {
        return List.of();
      }
      try(var entries = Files.list(root)) {
        return entries.map(p -> p.getFileName().toString()).filter(UserBattleReplacement::packageName).sorted().map(name -> {
          try {
            final var verified = ImportedBattlePackageIntegrity.verify(root.resolve(name));
            return new Listed(name, verified.isField(), verified.character());
          } catch(final IOException e) {
            return new Listed(name, false, null);
          }
        }).toList();
      }
    } catch(final IOException | RuntimeException e) {
      return null;
    }
  }

  void enable(final String id, final String packageName) {
    final Row row = this.rows.get(id);
    try {
      final String field = fieldCharacter(id);
      if(field != null) {
        StudioFieldReplacement.activate(this.state, packageName, field);
      } else {
        StudioBattleReplacement.activate(this.state, packageName, id);
      }
      this.refresh();
      final String note = field != null ? "" : StudioBattleReplacement.bowNote(this.state, packageName, id);
      this.status.setText(row.name + ": your imported model is enabled. Restart Play HD to see it." + (note.isEmpty() ? "" : "\n" + note));
    } catch(final IOException | RuntimeException e) {
      this.status.setText(row.name + ": not enabled; the previous selection was kept. " + e.getMessage());
    }
  }

  void disable(final String id) {
    final Row row = this.rows.get(id);
    try {
      this.deselect(id);
      this.refresh();
      this.status.setText(row.name + ": back to the built-in model the next time you start Play HD.");
    } catch(final IOException | RuntimeException e) {
      this.status.setText(row.name + ": could not be disabled. " + e.getMessage());
    }
  }

  void restoreAll() {
    final List<String> failed = new ArrayList<>();
    for(final Row row : this.rows.values()) {
      try {
        this.deselect(row.id);
      } catch(final IOException | RuntimeException e) {
        failed.add(row.name + " (" + e.getMessage() + ")");
      }
    }
    this.refresh();
    this.status.setText(failed.isEmpty() ? "Every character uses its built-in model at the next launch." : "Not restored: " + String.join(", ", failed));
  }

  private void deselect(final String id) throws IOException {
    if(fieldCharacter(id) != null) {
      StudioFieldReplacement.disable(this.state, fieldCharacter(id));
    } else {
      StudioBattleReplacement.disable(this.state, id);
    }
  }

  private void chooseEnvironment() {
    final DirectoryChooser chooser = new DirectoryChooser();
    chooser.setTitle("Choose the game environment (the \"state\" folder used by Play HD)");
    final var chosen = chooser.showDialog(this.choose.getScene().getWindow());
    if(chosen == null) {
      return;
    }
    try {
      final Path folder = StudioCompanion.stateOf(chosen.toPath().toAbsolutePath().normalize());
      StudioPackagePanel.rememberState(folder);
      this.state = folder;
      this.status.setText("");
      this.refresh();
    } catch(final IOException | RuntimeException e) {
      this.status.setText("Could not use this game environment. " + e.getMessage());
    }
  }

  static void show(final PoseStudioView view) {
    final StudioReplacementsDialog content = new StudioReplacementsDialog(StudioPackagePanel.configuredState());
    final Dialog<Void> dialog = new Dialog<>();
    dialog.setTitle("Character Replacements");
    dialog.setHeaderText("Choose which models the game uses");
    dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
    dialog.getDialogPane().setContent(content.build());
    dialog.setResizable(true);
    dialog.initOwner(view.root().getScene() != null ? view.root().getScene().getWindow() : null);
    view.showImportDialog(dialog, () -> { });
  }
}
