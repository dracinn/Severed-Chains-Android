package legend.game.posestudio;

import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.Menu;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.VBox;

/** Owns the main window's split panes, collapsible panels, and persisted divider positions. */
final class StudioWindowLayout {
  record Timeline(VBox wrapper, VBox primary, VBox body, ScrollPane bodyScroll) { }

  /** The tallest the timeline gets on its own; dragging the divider overrides it. */
  private static final double TIMELINE_AUTO_MAX = 214;
  private boolean timelineAuto = true;
  private double autoTimelinePosition = -1;
  private static final double NARROW_WIDTH = 960;
  private boolean leftAutoCollapsed;
  private boolean leftChosenByUser;

  private final SplitPane horizontalSplit = new SplitPane();
  private final SplitPane verticalSplit = new SplitPane();
  private VBox leftPane;
  private VBox inspectorBox;
  private VBox timelineWrapper;
  private VBox timelinePrimary;
  private VBox timelineBody;
  private ScrollPane timelineBodyScroll;
  private final Button btnToggleLeft = new Button("◀ Skeleton");
  private final Button btnToggleRight = new Button("Inspector ▶");
  private final Button btnToggleTimeline = new Button("▼ Timeline");
  private CheckMenuItem menuShowLeft;
  private CheckMenuItem menuShowRight;
  private CheckMenuItem menuShowTimeline;
  private boolean leftCollapsed;
  private boolean rightCollapsed;
  private boolean timelineCollapsed;
  private boolean timelineCollapsedExplicit;
  private double savedLeftDivider = 0.16;
  private double savedRightDivider = 0.74;
  private double savedTimelineDivider = 0.70;

  void installHorizontal(final VBox leftPane, final Pane viewport, final VBox inspectorBox) {
    this.leftPane = leftPane;
    this.inspectorBox = inspectorBox;
    this.horizontalSplit.setOrientation(Orientation.HORIZONTAL);
    this.horizontalSplit.getItems().setAll(this.leftPane, viewport, this.inspectorBox);
    this.horizontalSplit.setDividerPositions(this.savedLeftDivider, this.savedRightDivider);
    SplitPane.setResizableWithParent(this.leftPane, false);
    SplitPane.setResizableWithParent(this.inspectorBox, false);
  }

  void installTimeline(final Timeline timeline) {
    this.timelineWrapper = timeline.wrapper();
    this.timelinePrimary = timeline.primary();
    this.timelineBody = timeline.body();
    this.timelineBodyScroll = timeline.bodyScroll();
    this.verticalSplit.setOrientation(Orientation.VERTICAL);
    this.verticalSplit.getItems().setAll(this.horizontalSplit, this.timelineWrapper);
    this.verticalSplit.setDividerPositions(this.savedTimelineDivider);
    SplitPane.setResizableWithParent(this.timelineWrapper, false);
    this.setTimelineCollapsed(false, false);
    this.verticalSplit.heightProperty().addListener((o, a, b) -> Platform.runLater(this::fitTimeline));
    this.timelineWrapper.widthProperty().addListener((o, a, b) -> Platform.runLater(this::fitTimeline));
  }

  SplitPane content() {
    return this.verticalSplit;
  }

  void installPanelToggles(final BorderPane root) {
    this.btnToggleLeft.setOnAction(e -> {
      this.leftChosenByUser = true;
      this.leftAutoCollapsed = false;
      this.setLeftCollapsed(!this.leftCollapsed);
    });
    // In a narrow window the skeleton panel gives its room to the 3D view; the Skeleton button brings it back.
    root.widthProperty().addListener((o, a, b) -> {
      if(b.doubleValue() > 0 && !this.leftChosenByUser) {
        if(b.doubleValue() < NARROW_WIDTH && !this.leftCollapsed) {
          this.leftAutoCollapsed = true;
          this.setLeftCollapsed(true);
        } else if(b.doubleValue() >= NARROW_WIDTH && this.leftAutoCollapsed) {
          this.leftAutoCollapsed = false;
          this.setLeftCollapsed(false);
        }
      }
    });
    this.btnToggleRight.setOnAction(e -> this.setRightCollapsed(!this.rightCollapsed));
    this.btnToggleTimeline.setOnAction(e -> this.setTimelineCollapsed(!this.timelineCollapsed, true));
  }

  void addPanelButtons(final FlowPane toolbar) {
    toolbar.getChildren().addAll(this.btnToggleLeft, this.btnToggleRight, this.btnToggleTimeline);
  }

  void addPanelMenuItems(final Menu menu) {
    this.menuShowLeft = new CheckMenuItem("Show Skeleton Panel");
    this.menuShowLeft.setSelected(!this.leftCollapsed);
    this.menuShowLeft.setOnAction(e -> {
      this.leftChosenByUser = true;
      this.leftAutoCollapsed = false;
      this.setLeftCollapsed(!this.menuShowLeft.isSelected());
    });
    this.menuShowRight = new CheckMenuItem("Show Inspector Panel");
    this.menuShowRight.setSelected(!this.rightCollapsed);
    this.menuShowRight.setOnAction(e -> this.setRightCollapsed(!this.menuShowRight.isSelected()));
    this.menuShowTimeline = new CheckMenuItem("Show Timeline");
    this.menuShowTimeline.setSelected(!this.timelineCollapsed);
    this.menuShowTimeline.setOnAction(e -> this.setTimelineCollapsed(!this.menuShowTimeline.isSelected(), true));
    menu.getItems().addAll(this.menuShowLeft, this.menuShowRight, this.menuShowTimeline);
  }

  void setEditingPanelsDisabled(final boolean disabled) {
    this.timelineWrapper.setDisable(disabled);
    this.leftPane.setDisable(disabled);
  }

  boolean isTimelineCollapsedExplicit() {
    return this.timelineCollapsedExplicit;
  }

  boolean isLeftCollapsed() {
    return this.leftCollapsed;
  }

  boolean isRightCollapsed() {
    return this.rightCollapsed;
  }

  boolean isTimelineCollapsed() {
    return this.timelineCollapsed;
  }

  void setLeftCollapsed(final boolean collapsed) {
    if(this.leftCollapsed == collapsed) {
      return;
    }
    if(!this.leftCollapsed && this.horizontalSplit.getDividers().size() > 0) {
      this.savedLeftDivider = this.horizontalSplit.getDividers().get(0).getPosition();
    }
    this.leftCollapsed = collapsed;
    if(collapsed) {
      this.horizontalSplit.getItems().remove(this.leftPane);
    } else if(!this.horizontalSplit.getItems().contains(this.leftPane)) {
      this.horizontalSplit.getItems().add(0, this.leftPane);
      this.horizontalSplit.setDividerPosition(0, this.savedLeftDivider);
    }
    this.btnToggleLeft.setText(collapsed ? "▶ Skeleton" : "◀ Skeleton");
    if(this.menuShowLeft != null) this.menuShowLeft.setSelected(!collapsed);
  }

  void setRightCollapsed(final boolean collapsed) {
    if(this.rightCollapsed == collapsed) {
      return;
    }
    if(!this.rightCollapsed && !this.horizontalSplit.getDividers().isEmpty()) {
      final int last = this.horizontalSplit.getDividers().size() - 1;
      this.savedRightDivider = this.horizontalSplit.getDividers().get(last).getPosition();
    }
    this.rightCollapsed = collapsed;
    if(collapsed) {
      this.horizontalSplit.getItems().remove(this.inspectorBox);
    } else if(!this.horizontalSplit.getItems().contains(this.inspectorBox)) {
      this.horizontalSplit.getItems().add(this.inspectorBox);
      final int last = this.horizontalSplit.getDividers().size() - 1;
      if(last >= 0) {
        this.horizontalSplit.setDividerPosition(last, this.savedRightDivider);
      }
    }
    this.btnToggleRight.setText(collapsed ? "◀ Inspector" : "Inspector ▶");
    if(this.menuShowRight != null) this.menuShowRight.setSelected(!collapsed);
  }

  void setTimelineCollapsed(final boolean collapsed, final boolean explicit) {
    if(explicit) {
      this.timelineCollapsedExplicit = collapsed;
    }
    if(!this.timelineCollapsed && !this.verticalSplit.getDividers().isEmpty()) {
      this.rememberTimelineDivider();
    }
    this.timelineCollapsed = collapsed;
    if(this.timelineBodyScroll != null) {
      this.timelineBodyScroll.setVisible(!collapsed);
      this.timelineBodyScroll.setManaged(!collapsed);
    }
    if(!this.verticalSplit.getDividers().isEmpty()) {
      if(!collapsed && !this.timelineAuto) {
        this.verticalSplit.setDividerPosition(0, this.savedTimelineDivider);
      } else {
        this.fitTimeline();
      }
    }
    this.btnToggleTimeline.setText(collapsed ? "▲ Timeline" : "▼ Timeline");
    if(this.menuShowTimeline != null) this.menuShowTimeline.setSelected(!collapsed);
  }

  void applyPrefs(final double windowWidth, final StudioLayoutPrefs prefs, final ToggleButton blendToggle) {
    this.timelineCollapsedExplicit = prefs.timelineCollapsedExplicit;
    this.leftAutoCollapsed = !prefs.leftCollapsed && windowWidth > 0 && windowWidth < NARROW_WIDTH;
    this.leftChosenByUser = prefs.leftCollapsed;
    this.setLeftCollapsed(prefs.leftCollapsed || this.leftAutoCollapsed);
    this.setRightCollapsed(prefs.rightCollapsed);
    final boolean wantTimelineCollapsed = prefs.timelineCollapsed && prefs.timelineCollapsedExplicit;
    this.setTimelineCollapsed(wantTimelineCollapsed, false);
    this.savedLeftDivider = prefs.leftDivider;
    this.savedRightDivider = prefs.rightDivider;
    this.savedTimelineDivider = prefs.timelineDivider;
    this.timelineAuto = prefs.timelineAuto;
    this.autoTimelinePosition = -1;
    blendToggle.setSelected(prefs.blendingExpanded);
    if(!this.leftCollapsed) {
      this.horizontalSplit.setDividerPosition(0, this.savedLeftDivider);
    }
    if(!this.rightCollapsed) {
      this.horizontalSplit.setDividerPosition(this.horizontalSplit.getDividers().size() - 1, this.savedRightDivider);
    }
    if(!this.timelineCollapsed && !this.timelineAuto) {
      this.verticalSplit.setDividerPosition(0, this.savedTimelineDivider);
    } else {
      this.fitTimeline();
    }
  }

  StudioLayoutPrefs capturePrefs() {
    final StudioLayoutPrefs p = new StudioLayoutPrefs();
    if(!this.leftCollapsed && !this.horizontalSplit.getDividers().isEmpty()) {
      this.savedLeftDivider = this.horizontalSplit.getDividers().get(0).getPosition();
    }
    if(!this.rightCollapsed && !this.horizontalSplit.getDividers().isEmpty()) {
      this.savedRightDivider = this.horizontalSplit.getDividers().get(this.horizontalSplit.getDividers().size() - 1).getPosition();
    }
    if(!this.timelineCollapsed && !this.verticalSplit.getDividers().isEmpty()) {
      this.rememberTimelineDivider();
    }
    p.timelineAuto = this.timelineAuto;
    p.leftDivider = this.savedLeftDivider;
    p.rightDivider = this.savedRightDivider;
    p.timelineDivider = this.savedTimelineDivider;
    p.leftCollapsed = this.leftCollapsed && !this.leftAutoCollapsed;
    p.rightCollapsed = this.rightCollapsed;
    p.timelineCollapsed = this.timelineCollapsed;
    p.timelineCollapsedExplicit = this.timelineCollapsedExplicit;
    return p;
  }

  /** A divider that is no longer where the automatic height put it was dragged by the user, and is kept. */
  private void rememberTimelineDivider() {
    final double position = this.verticalSplit.getDividers().get(0).getPosition();
    if(this.timelineAuto && this.autoTimelinePosition >= 0 && Math.abs(position - this.autoTimelinePosition) > 0.012) {
      this.timelineAuto = false;
    }
    if(!this.timelineAuto) {
      this.savedTimelineDivider = position;
    }
  }

  /**
   * While the user has not dragged the timeline divider, the timeline is as tall as its content needs, up to a fixed limit, so a
   * taller window gives the extra room to the 3D view. The playback and correction rows are never cut off.
   */
  void fitTimeline() {
    if(this.timelineWrapper == null || this.verticalSplit.getDividers().isEmpty()) {
      return;
    }
    final double total = this.verticalSplit.getHeight();
    final double width = this.timelineWrapper.getWidth() - 20;
    if(total <= 0 || width <= 0 || !this.timelineAuto && !this.timelineCollapsed) {
      return;
    }
    this.timelineWrapper.applyCss();
    final double primary = Math.ceil(this.timelinePrimary.prefHeight(width)) + 14;
    double height = primary;
    if(!this.timelineCollapsed) {
      final double content = primary + 4 + Math.ceil(this.timelineBody.prefHeight(width));
      height = Math.max(primary, Math.min(content, Math.min(TIMELINE_AUTO_MAX, total * 0.40)));
    }
    this.autoTimelinePosition = 1 - (height + 4) / total;
    this.verticalSplit.setDividerPosition(0, this.autoTimelinePosition);
  }
}
