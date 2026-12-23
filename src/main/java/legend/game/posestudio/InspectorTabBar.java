package legend.game.posestudio;

import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Two fixed rows of buttons that show every inspector tab at once. The {@link TabPane} stays the model (tab order, selection,
 * ids, titles); its own header, which hides tabs behind an overflow arrow, is hidden by the stylesheet.
 */
final class InspectorTabBar extends VBox {
  /** Tabs on the second row, in the order they are shown. Everything else is an editing tab on the first row. */
  private static final List<String> CHARACTER_ROW = List.of("IMPORTED", "PACKAGE", "DIAGNOSTICS", "LIVE_GAME");
  private static final List<String> EDIT_ROW = List.of("POSE", "IK", "WEAPON", "DISPLAY", "BATTLE");

  private final TabPane tabs;
  private final HBox editRow = new HBox(2);
  private final HBox characterRow = new HBox(2);
  private final Map<Tab, ToggleButton> buttons = new LinkedHashMap<>();
  private final ChangeListener<String> titleListener = (o, a, b) -> this.refreshCaptions();

  InspectorTabBar(final TabPane tabs) {
    super(2, new HBox(), new HBox());
    this.tabs = tabs;
    this.getChildren().setAll(this.editRow, this.characterRow);
    this.getStyleClass().add("inspector-tab-bar");
    this.setPadding(new Insets(4, 4, 2, 4));
    this.setMinWidth(Region.USE_PREF_SIZE);
    this.setAccessibleRole(AccessibleRole.TAB_PANE);
    this.setAccessibleText("Inspector tabs");
    tabs.getTabs().addListener((ListChangeListener<Tab>)c -> this.rebuild());
    tabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> this.refreshSelection());
    this.addEventFilter(KeyEvent.KEY_PRESSED, this::onKey);
    this.rebuild();
  }

  private static String featureOf(final Tab tab) {
    return tab.getUserData() instanceof Enum<?> e ? e.name() : "";
  }

  private void rebuild() {
    this.buttons.keySet().forEach(tab -> tab.textProperty().removeListener(this.titleListener));
    this.buttons.clear();
    this.fill(this.editRow, EDIT_ROW);
    this.fill(this.characterRow, CHARACTER_ROW);
    this.refreshCaptions();
    this.refreshSelection();
  }

  private void fill(final HBox row, final List<String> order) {
    final List<ToggleButton> shown = new ArrayList<>();
    for(final String feature : order) {
      for(final Tab tab : this.tabs.getTabs()) {
        if(featureOf(tab).equals(feature)) {
          final ToggleButton button = new ToggleButton();
          button.setId("tab-button-" + feature.toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
          button.getStyleClass().add("inspector-tab-button");
          button.setMinWidth(Region.USE_PREF_SIZE);
          button.setMnemonicParsing(false);
          button.setAccessibleRole(AccessibleRole.TAB_ITEM);
          button.setOnAction(e -> {
            this.tabs.getSelectionModel().select(tab);
            this.refreshSelection();
          });
          tab.textProperty().addListener(this.titleListener);
          this.buttons.put(tab, button);
          shown.add(button);
        }
      }
    }
    row.getChildren().setAll(shown);
  }

  private void refreshCaptions() {
    this.buttons.forEach((tab, button) -> {
      final String title = tab.getText();
      button.setText("Character Library".equals(title) ? "Library" : title);
      button.setAccessibleText(title + " tab");
      button.setTooltip(PoseStudioView.tip(title));
    });
  }

  private void refreshSelection() {
    final Tab selected = this.tabs.getSelectionModel().getSelectedItem();
    this.buttons.forEach((tab, button) -> button.setSelected(tab == selected));
  }

  /** Arrow keys, Home and End move between tabs, as they did on the TabPane header. Modified keys are left to the timeline. */
  private void onKey(final KeyEvent e) {
    final List<Tab> order = new ArrayList<>(this.buttons.keySet());
    final int at = order.indexOf(this.tabs.getSelectionModel().getSelectedItem());
    final boolean plain = !e.isControlDown() && !e.isAltDown() && !e.isShiftDown() && !e.isMetaDown();
    final int to;
    if(e.getCode() == KeyCode.TAB && e.isControlDown()) {
      to = Math.floorMod(at + (e.isShiftDown() ? -1 : 1), order.size());
    } else if(plain && (e.getCode() == KeyCode.LEFT || e.getCode() == KeyCode.UP)) {
      to = Math.floorMod(at - 1, order.size());
    } else if(plain && (e.getCode() == KeyCode.RIGHT || e.getCode() == KeyCode.DOWN)) {
      to = Math.floorMod(at + 1, order.size());
    } else if(plain && e.getCode() == KeyCode.HOME) {
      to = 0;
    } else if(plain && e.getCode() == KeyCode.END) {
      to = order.size() - 1;
    } else {
      // Space on the tab that is already open keeps meaning Play / Pause, as it does after clicking elsewhere in the editor.
      if(plain && e.getCode() == KeyCode.SPACE && e.getTarget() instanceof ToggleButton b && b.isSelected() && this.getParent() != null) {
        this.getParent().fireEvent(e.copyFor(this.getParent(), this.getParent()));
        e.consume();
      }
      return;
    }
    if(!order.isEmpty()) {
      this.tabs.getSelectionModel().select(order.get(to));
      this.buttons.get(order.get(to)).requestFocus();
    }
    e.consume();
  }
}
