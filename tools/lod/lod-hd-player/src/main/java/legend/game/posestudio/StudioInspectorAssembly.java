package legend.game.posestudio;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.TreeItem;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.time.format.DateTimeFormatter;

/** Builds the editor window, inspector panels, and application menus. */
final class StudioInspectorAssembly {
  private final PoseStudioView editorView;

  StudioInspectorAssembly(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  @SuppressWarnings("unchecked")
  void buildUi() {
    editorView.showSkeleton.setSelected(true);
    editorView.showModel.setSelected(true);
    editorView.limits.setSelected(true);
    final ToggleGroup axes = new ToggleGroup();
    editorView.localAxes.setToggleGroup(axes);
    editorView.worldAxes.setToggleGroup(axes);
    editorView.localAxes.setSelected(true);
    final Runnable overlayChanged = () -> {
      editorView.meshView.setVisible(editorView.showModel.isSelected());
      editorView.viewport.updateOverlay();
    };
    editorView.showSkeleton.setOnAction(e -> overlayChanged.run());
    editorView.showFingers.setOnAction(e -> { this.rebuildTree(); overlayChanged.run(); });
    editorView.showModel.setOnAction(e -> overlayChanged.run());
    editorView.showWeapon.setSelected(true);
    editorView.showWeapon.setOnAction(e -> editorView.viewport.markDirty());
    editorView.localAxes.setOnAction(e -> editorView.viewport.updateGizmo());
    editorView.worldAxes.setOnAction(e -> editorView.viewport.updateGizmo());
    editorView.limits.setOnAction(e -> this.refreshControls());

    editorView.tree.setShowRoot(true);
    editorView.tree.setPrefWidth(230);
    editorView.tree.setCellFactory(tv -> new javafx.scene.control.TreeCell<>() {
      @Override
      protected void updateItem(final Integer item, final boolean empty) {
        super.updateItem(item, empty);
        if(empty || item == null) {
          this.setText(null);
        } else {
          final float[] e = editorView.pose.euler[item];
          final boolean moved = e[0] != 0 || e[1] != 0 || e[2] != 0;
          this.setText(editorView.rig.names[item] + (moved ? "  *" : ""));
        }
      }
    });
    editorView.tree.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
      if(b != null && b.getValue() != editorView.selected) {
        editorView.viewport.select(b.getValue());
      }
    });
    this.rebuildTree();

    final VBox poseTabBox = new VBox(8);
    poseTabBox.setPadding(new Insets(8));
    final Label title = new Label("LOD Character Studio - " + editorView.rig.character);
    title.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
    editorView.jointLabel.setStyle("-fx-font-weight: bold;");
    poseTabBox.getChildren().addAll(title, new Label("Click a joint in the view or list, then drag rings or sliders."), editorView.jointLabel);

    final String[] hints = {"X (bend)", "Y (twist)", "Z (bend)"};
    final VBox rows = new VBox(4);
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      final Slider s = new Slider(-180, 180, 0);
      s.setMinWidth(90);
      s.setPrefWidth(135);
      HBox.setHgrow(s, Priority.ALWAYS);
      final Spinner<Double> sp = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(-180, 180, 0, 1));
      sp.setEditable(true);
      sp.setPrefWidth(78);
      editorView.sliders[k] = s;
      editorView.spinners[k] = sp;
      editorView.axisLabels[k] = new Label(hints[k]);
      editorView.axisLabels[k].setPrefWidth(72);
      final boolean[] sync = {false};
      s.valueProperty().addListener((o, a, b) -> {
        if(sync[0] || editorView.suppress) {
          return;
        }
        sync[0] = true;
        sp.getValueFactory().setValue(Math.round(b.doubleValue() * 10) / 10.0);
        sync[0] = false;
        editorView.poseEdits.fromControls(axis);
      });
      sp.valueProperty().addListener((o, a, b) -> {
        if(sync[0] || editorView.suppress || b == null) {
          return;
        }
        sync[0] = true;
        s.setValue(b);
        sync[0] = false;
        editorView.poseEdits.fromControls(axis);
      });
      final HBox row = new HBox(6, editorView.axisLabels[k], s, sp);
      row.setAlignment(Pos.CENTER_LEFT);
      rows.getChildren().add(row);
    }
    poseTabBox.getChildren().add(rows);

    // pelvis or weapon position (cm) and the floor lock
    editorView.moveSectionLabel.setStyle("-fx-font-weight: bold;");
    poseTabBox.getChildren().add(editorView.moveSectionLabel);
    final String[] moveNames = {"Left / right", "Up / down", "Forward / back"};
    final VBox moveRows = new VBox(4);
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      final Slider s = new Slider(-80, 80, 0);
      s.setMinWidth(90);
      s.setPrefWidth(135);
      HBox.setHgrow(s, Priority.ALWAYS);
      final Spinner<Double> sp = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(-80, 80, 0, 1));
      sp.setEditable(true);
      sp.setPrefWidth(78);
      editorView.moveSliders[k] = s;
      editorView.moveSpinners[k] = sp;
      final Label l = new Label(moveNames[k]);
      l.setPrefWidth(92);
      final boolean[] sync = {false};
      s.valueProperty().addListener((o, a, b) -> {
        if(sync[0] || editorView.suppress) {
          return;
        }
        sync[0] = true;
        sp.getValueFactory().setValue(Math.round(b.doubleValue() * 10) / 10.0);
        sync[0] = false;
        editorView.poseEdits.moveFromControls(axis, b.floatValue());
      });
      sp.valueProperty().addListener((o, a, b) -> {
        if(sync[0] || editorView.suppress || b == null) {
          return;
        }
        sync[0] = true;
        s.setValue(b);
        sync[0] = false;
        editorView.poseEdits.moveFromControls(axis, b.floatValue());
      });
      final HBox row = new HBox(6, l, s, sp);
      row.setAlignment(Pos.CENTER_LEFT);
      moveRows.getChildren().add(row);
    }
    editorView.groundBox.setSelected(true);
    editorView.groundBox.setWrapText(true);
    editorView.groundBox.setOnAction(e -> {
      editorView.poseEdits.forceUndoPoint();
      editorView.pose.ground = editorView.groundBox.isSelected();
      editorView.poseEdits.afterBulkChange(editorView.pose.ground ? "Feet locked to the floor" : "Floor lock off");
    });
    poseTabBox.getChildren().addAll(moveRows, editorView.groundBox);

    final Button resetJoint = new Button("Reset joint");
    resetJoint.setOnAction(e -> editorView.poseEdits.resetSelected());
    final Button resetAll = new Button("Reset all");
    resetAll.setOnAction(e -> editorView.poseEdits.resetAll());
    final Button undoButton = new Button("Undo");
    undoButton.setOnAction(e -> editorView.poseEdits.undo());
    final Button redoButton = new Button("Redo");
    redoButton.setOnAction(e -> editorView.poseEdits.redo());
    poseTabBox.getChildren().addAll(
      new FlowPane(6, 4, resetJoint, resetAll, undoButton, redoButton),
      editorView.mirror,
      editorView.limits
    );

    final Button save = new Button("Save Pose");
    save.setTooltip(PoseStudioView.tip("Save the pose you see now as a single pose file (*.pose.json) that you can import into an animation later. This is NOT your animation project: use Save or Save As for that."));
    save.setOnAction(e -> editorView.writeFile(editorView.savedFile, true));
    final Button load = new Button("Load saved pose");
    load.setOnAction(e -> editorView.documents.loadSaved());
    final Button export = new Button("Export pose copy");
    export.setTooltip(PoseStudioView.tip("Save a dated copy of the current pose file. Not the animation project and not the file the game reads."));
    export.setOnAction(e -> editorView.export());
    editorView.status.setWrapText(true);
    editorView.experience.tag(export, ExperienceMode.INTERMEDIATE, "pose.export");
    poseTabBox.getChildren().addAll(new FlowPane(6, 4, save, load, export), editorView.status);

    final ToggleGroup modeGroup = new ToggleGroup();
    editorView.btnModeFk.setToggleGroup(modeGroup);
    editorView.btnModeIk.setToggleGroup(modeGroup);
    editorView.btnModeFk.setSelected(true);
    editorView.btnModeFk.setOnAction(e -> editorView.gizmos.setIkMode(false));
    editorView.btnModeIk.setOnAction(e -> editorView.gizmos.setIkMode(true));

    editorView.ikLimbBox.getItems().setAll(StudioIK.Limb.values());
    editorView.ikLimbBox.setValue(StudioIK.Limb.RIGHT_ARM);
    editorView.ikLimbBox.setOnAction(e -> {
      if(!editorView.suppress && editorView.ikMode && editorView.ikLimbBox.getValue() != null) {
        editorView.gizmos.selectIkLimb(editorView.ikLimbBox.getValue());
      }
    });
    final FlowPane ikTargetRow = new FlowPane(4, 4);
    final String[] ikAxisNames = {"X", "Y", "Z"};
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      final Spinner<Double> sp = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(-250, 250, 0, 1));
      sp.setEditable(true);
      sp.setPrefWidth(72);
      sp.valueProperty().addListener((o, a, b) -> {
        if(editorView.suppress || b == null || !editorView.ikMode || editorView.activeIkLimb == null) {
          return;
        }
        editorView.poseEdits.forceUndoPoint();
        final float m = b.floatValue() / 100f;
        if(axis == 0) editorView.ikTargetWorld.x = m;
        else if(axis == 1) editorView.ikTargetWorld.y = m;
        else editorView.ikTargetWorld.z = m;
        editorView.gizmos.solveIkFromTarget();
      });
      editorView.ikTargetSpinners[k] = sp;
      ikTargetRow.getChildren().addAll(new Label(ikAxisNames[k] + ":"), sp);
    }
    editorView.experience.tag(ikTargetRow, ExperienceMode.INTERMEDIATE, "ik.target");
    editorView.experience.tag(editorView.ikMaintainOrientBox, ExperienceMode.INTERMEDIATE, "ik.orientation");
    editorView.experience.tag(editorView.ikInfoLabel, ExperienceMode.ADVANCED, "ik.info");
    editorView.ikMaintainOrientBox.setOnAction(e -> editorView.gizmos.setIkMaintainOrientation(editorView.ikMaintainOrientBox.isSelected()));
    editorView.ikPoleSlider.setMinWidth(90);
    editorView.ikPoleSlider.setPrefWidth(135);
    HBox.setHgrow(editorView.ikPoleSlider, Priority.ALWAYS);
    editorView.ikPoleSlider.valueProperty().addListener((o, a, b) -> {
      if(!editorView.suppress && editorView.ikMode && editorView.activeIkLimb != null) {
        editorView.gizmos.setIkPoleRollDegrees(b.floatValue());
      }
    });
    final Button flipPole = new Button("Flip");
    flipPole.setOnAction(e -> {
      final float next = ((editorView.ikPoleRollDeg + 180f + 180f) % 360f) - 180f;
      editorView.ikPoleSlider.setValue(next);
    });
    final Button resetIkBtn = new Button("Reset Target");
    resetIkBtn.setOnAction(e -> editorView.gizmos.resetIkTarget());
    editorView.ikInfoLabel.setWrapText(true);
    editorView.ikReachLabel.setWrapText(true);
    editorView.ikPanel.setStyle("-fx-background-color: #eef1f5; -fx-padding: 8; -fx-border-color: #c5ccd6; -fx-border-radius: 3;");
    final HBox poleRow = new HBox(6, new Label("Elbow/Knee:"), editorView.ikPoleSlider, flipPole);
    editorView.experience.tag(poleRow, ExperienceMode.INTERMEDIATE, "ik.elbow");
    editorView.ikPanel.getChildren().addAll(
      new FlowPane(6, 4, editorView.ikTargetLabel, editorView.ikLimbBox, resetIkBtn),
      ikTargetRow,
      editorView.ikMaintainOrientBox,
      poleRow,
      editorView.ikInfoLabel,
      editorView.ikReachLabel
    );
    // In Rotate joints the drag-only controls are greyed out and the panel says how to switch. Plant Foot and Anchor Hand stay usable.
    for(final javafx.scene.Node dragOnly : new javafx.scene.Node[] {ikTargetRow, editorView.ikMaintainOrientBox, poleRow, resetIkBtn}) {
      dragOnly.disableProperty().bind(editorView.btnModeFk.selectedProperty());
    }
    final Label switchHint = new Label("To drag a hand or foot, switch to 'Move hands and feet'. The greyed controls work only there.");
    switchHint.setWrapText(true);
    switchHint.setStyle("-fx-text-fill: #7a3e00; -fx-font-size: 13px; -fx-font-weight: bold;");
    final Button switchToIk = new Button("Switch to Move hands and feet");
    switchToIk.setOnAction(e -> editorView.gizmos.setIkMode(true));
    final VBox switchBox = new VBox(4, switchHint, switchToIk);
    switchBox.managedProperty().bind(editorView.btnModeFk.selectedProperty());
    switchBox.visibleProperty().bind(switchBox.managedProperty());
    editorView.ikPanel.getChildren().addFirst(switchBox);
    final VBox ikTabBox = new VBox(8, editorView.ikIntroLabel, editorView.ikPanel, editorView.contactPanel.buildContactSection());
    ikTabBox.setPadding(new Insets(8));

    final VBox weaponTabBox = new VBox(8);
    weaponTabBox.setPadding(new Insets(8));
    if(editorView.weapon != null) {
      final Button selectWeapon = new Button("Select weapon");
      selectWeapon.setOnAction(e -> editorView.viewport.select(PoseStudioView.WEAPON));
      final Button snapRight = editorView.btnSnapPrimary;
      snapRight.setOnAction(e -> editorView.poseEdits.snapWeaponToHand(editorView.weapon.handJoint, editorView.weapon.handPoint));
      final Button snapLeft = editorView.btnSnapSecondary;
      snapLeft.setOnAction(e -> editorView.poseEdits.snapWeaponToHand(editorView.weapon.handJoint2, editorView.weapon.handPoint2));
      final Button aimTwo = new Button("Aim Left -> Right");
      aimTwo.setOnAction(e -> editorView.poseEdits.aimWeaponTwoHand());
      editorView.experience.tag(aimTwo, ExperienceMode.INTERMEDIATE, "weapon.aim");
      weaponTabBox.getChildren().add(new FlowPane(6, 4, new Label("Weapon (" + editorView.weapon.name + "):"), selectWeapon, snapRight, snapLeft, aimTwo));

      // Two-handed weapon constraint panel (Phase 7)
      editorView.weaponConstraintModeBox.getItems().setAll(StudioWeaponConstraint.Mode.values());
      editorView.weaponConstraintModeBox.setValue(editorView.weaponConstraint.mode);
      editorView.weaponConstraintModeBox.setTooltip(PoseStudioView.tip("Hand Driven: primary hand drives weapon & secondary arm follows via IK.\nWeapon Driven: weapon drives both hands via IK."));
      editorView.weaponConstraintModeBox.setOnAction(e -> {
        if(!editorView.suppress && editorView.weaponConstraintModeBox.getValue() != null) {
          editorView.poseEdits.setWeaponConstraintMode(editorView.weaponConstraintModeBox.getValue());
        }
      });

      editorView.primaryHandBox.getItems().setAll(StudioIK.Limb.RIGHT_ARM, StudioIK.Limb.LEFT_ARM);
      editorView.primaryHandBox.setValue(editorView.weaponConstraint.primary.limb);
      editorView.primaryHandBox.setOnAction(e -> {
        if(!editorView.suppress && editorView.primaryHandBox.getValue() != null) {
          editorView.weaponConstraint.setPrimaryLimb(editorView.primaryHandBox.getValue());
          this.refreshWeaponConstraintControls();
        }
      });
      editorView.secondaryHandBox.getItems().setAll(StudioIK.Limb.LEFT_ARM, StudioIK.Limb.RIGHT_ARM);
      editorView.secondaryHandBox.setValue(editorView.weaponConstraint.secondary.limb);
      editorView.secondaryHandBox.setOnAction(e -> {
        if(!editorView.suppress && editorView.secondaryHandBox.getValue() != null) {
          editorView.weaponConstraint.setSecondaryLimb(editorView.secondaryHandBox.getValue());
          this.refreshWeaponConstraintControls();
        }
      });

      final Button capPri = new Button("Capture 1st");
      capPri.setOnAction(e -> editorView.poseEdits.captureWeaponGrip(true));
      final Button capSec = new Button("Capture 2nd");
      capSec.setOnAction(e -> editorView.poseEdits.captureWeaponGrip(false));
      final Button selPri = new Button("Hand");
      selPri.setOnAction(e -> { final var c = editorView.ik.chain(editorView.weaponConstraint.primary.limb); if(c != null) editorView.viewport.select(c.end); });
      final Button selSec = new Button("Hand");
      selSec.setOnAction(e -> { final var c = editorView.ik.chain(editorView.weaponConstraint.secondary.limb); if(c != null) editorView.viewport.select(c.end); });
      final Button rstPri = new Button("Reset");
      rstPri.setOnAction(e -> { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.primary.reset(); this.refreshWeaponConstraintControls(); editorView.viewport.updateOverlay(); });
      final Button rstSec = new Button("Reset");
      rstSec.setOnAction(e -> { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.secondary.reset(); this.refreshWeaponConstraintControls(); editorView.viewport.updateOverlay(); });

      editorView.lockPrimaryBox.setOnAction(e -> { if(!editorView.suppress) { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.primary.locked = editorView.lockPrimaryBox.isSelected(); editorView.viewport.updateOverlay(); }});
      editorView.lockSecondaryBox.setOnAction(e -> { if(!editorView.suppress) { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.secondary.locked = editorView.lockSecondaryBox.isSelected(); editorView.viewport.updateOverlay(); }});
      editorView.orientPrimaryBox.setSelected(true);
      editorView.orientPrimaryBox.setOnAction(e -> { if(!editorView.suppress) { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.primary.maintainOrientation = editorView.orientPrimaryBox.isSelected(); if(editorView.weaponConstraint.mode == StudioWeaponConstraint.Mode.TWO_HAND_WEAPON_DRIVEN) editorView.poseEdits.solveWeaponConstraint(); }});
      editorView.orientSecondaryBox.setSelected(true);
      editorView.orientSecondaryBox.setOnAction(e -> { if(!editorView.suppress) { editorView.poseEdits.forceUndoPoint(); editorView.weaponConstraint.secondary.maintainOrientation = editorView.orientSecondaryBox.isSelected(); if(editorView.weaponConstraint.isTwoHandedActive()) editorView.poseEdits.solveWeaponConstraint(); }});

      final VBox gripPanel = new VBox(5,
        new FlowPane(4, 4, new Label("Constraint:"), editorView.weaponConstraintModeBox),
        new FlowPane(4, 4, new Label("1st:"), editorView.primaryHandBox, capPri, selPri, rstPri),
        new FlowPane(6, 4, editorView.lockPrimaryBox, editorView.orientPrimaryBox, editorView.primaryErrLabel),
        new FlowPane(4, 4, new Label("2nd:"), editorView.secondaryHandBox, capSec, selSec, rstSec),
        new FlowPane(6, 4, editorView.lockSecondaryBox, editorView.orientSecondaryBox, editorView.secondaryErrLabel)
      );
      gripPanel.setStyle("-fx-background-color: #eef1f5; -fx-padding: 6; -fx-border-color: #c5ccd6; -fx-border-radius: 3;");
      editorView.experience.tag(gripPanel, ExperienceMode.INTERMEDIATE, "weapon.grips");
      weaponTabBox.getChildren().add(gripPanel);
    } else {
      weaponTabBox.getChildren().add(new Label("No weapon loaded for this character."));
    }
    if(editorView.weapon != null && editorView.weapon.imported) {
      editorView.weaponImportUi = new WeaponImportUi(editorView, editorView.weapon);
      weaponTabBox.getChildren().add(0, editorView.weaponImportUi.build());
    } else {
      final Button importWeapon = new Button("Import Custom Weapon...");
      importWeapon.setTooltip(PoseStudioView.tip("Preview a textured .glb and install the saved revision from the Weapon tab."));
      importWeapon.setOnAction(e -> WeaponImportUi.showImportDialog(editorView));
      weaponTabBox.getChildren().add(importWeapon);
    }

    final VBox displayTabBox = new VBox(8);
    displayTabBox.setPadding(new Insets(8));
    final FlowPane showPane = editorView.weapon != null
      ? new FlowPane(8, 4, editorView.showModel, editorView.showSkeleton, editorView.showFingers, editorView.showWeapon)
      : new FlowPane(8, 4, editorView.showModel, editorView.showSkeleton, editorView.showFingers);
    final FlowPane views = new FlowPane(6, 4);
    views.getChildren().add(new Label("Camera:"));
    final String[] names = {"Front", "Back", "Left", "Right", "Top"};
    final float[][] angles = {{0, 7}, {180, 7}, {90, 7}, {-90, 7}, {0, 85}};
    for(int i = 0; i < names.length; i++) {
      final float[] a = angles[i];
      final Button b = new Button(names[i]);
      b.setOnAction(e -> editorView.setView(a[0], a[1]));
      views.getChildren().add(b);
    }
    final HBox gizmoRow = new HBox(10, new Label("Gizmo:"), editorView.localAxes, editorView.worldAxes);
    editorView.experience.tag(gizmoRow, ExperienceMode.ADVANCED, "display.gizmo");
    editorView.experience.tag(editorView.showFingers, ExperienceMode.INTERMEDIATE, "display.fingers");
    displayTabBox.getChildren().addAll(
      new Label("Visibility:"), showPane,
      gizmoRow,
      views
    );

    final VBox battleTabBox = editorView.battlePanel.build();

    editorView.inspectorTabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
    editorView.inspectorTabs.setMinWidth(0);
    editorView.inspectorTabs.setPrefWidth(340);
    editorView.inspectorTabs.setAccessibleText("LOD Character Studio inspector");
    editorView.inspectorTabs.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
      editorView.experience.updateGuidePanel();
      if(editorView.packagePanel != null && b != null && b.getUserData() == PoseStudioView.InspectorTab.PACKAGE) {
        editorView.packagePanel.shown();
      }
    });
    this.addInspectorTab(PoseStudioView.InspectorTab.POSE, "Pose", poseTabBox);
    this.addInspectorTab(PoseStudioView.InspectorTab.IK, "IK", ikTabBox);
    this.addInspectorTab(PoseStudioView.InspectorTab.WEAPON, "Weapon", weaponTabBox);
    this.addInspectorTab(PoseStudioView.InspectorTab.BATTLE, "Battle", battleTabBox);
    this.addInspectorTab(PoseStudioView.InspectorTab.DISPLAY, "Display", displayTabBox);
    this.addInspectorTab(PoseStudioView.InspectorTab.LIVE_GAME, "Live Game", editorView.liveGame.buildLiveTab());
    if(editorView.rig.imported) {
      editorView.importedPanel = new ImportedCharacterPanel(editorView, editorView.rig);
      this.addInspectorTab(PoseStudioView.InspectorTab.IMPORTED, "Imported Character", editorView.importedPanel.build());
      editorView.diagnosticsPanel = new StudioDiagnosticsPanel(editorView, editorView.rig);
      this.addInspectorTab(PoseStudioView.InspectorTab.DIAGNOSTICS, "Diagnostics", editorView.diagnosticsPanel.build());
      editorView.packagePanel = new StudioPackagePanel(editorView, editorView.rig);   // Phase 12C
      this.addInspectorTab(PoseStudioView.InspectorTab.PACKAGE, "Package", editorView.packagePanel.build());
    }
    editorView.inspectorTabs.getTabs().setAll(editorView.inspectorTabList.values());
    editorView.selectInspectorTab(editorView.importedPanel == null ? PoseStudioView.InspectorTab.POSE : PoseStudioView.InspectorTab.IMPORTED);

    editorView.tree.setMinWidth(0);
    editorView.experience.buildPartsList();
    final Label skeletonLabel = new Label("Skeleton");
    final Label partsLabel = new Label("Body part");
    editorView.experience.tag(skeletonLabel, ExperienceMode.INTERMEDIATE, "left.skeletonLabel");
    editorView.experience.tag(editorView.tree, ExperienceMode.INTERMEDIATE, "left.skeleton");
    editorView.experience.rule("left.partsLabel", partsLabel, () -> editorView.mode == ExperienceMode.BEGINNER);
    editorView.experience.rule("left.parts", editorView.partsList, () -> editorView.mode == ExperienceMode.BEGINNER);
    final VBox leftPane = new VBox(4, skeletonLabel, partsLabel, editorView.partsList, editorView.tree);
    leftPane.setPadding(new Insets(6));
    leftPane.setMinWidth(0);
    leftPane.setPrefWidth(220);
    VBox.setVgrow(editorView.tree, Priority.ALWAYS);
    VBox.setVgrow(editorView.partsList, Priority.ALWAYS);

    editorView.viewPane.setMinSize(160, 140);
    editorView.viewPane.setFocusTraversable(true); // so Ctrl+Z / Ctrl+S work after clicking in the view

    // The latest status message, over the 3D view so it can be read whichever inspector tab is open. It takes no layout space.
    final Label statusBar = new Label();
    statusBar.setId("studio-status-bar");
    statusBar.getStyleClass().add("studio-status-bar");
    statusBar.textProperty().bind(editorView.status.textProperty());
    statusBar.setVisible(false);
    // shown for a while after each new message, then out of the way of the character
    final javafx.animation.PauseTransition statusTimer = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(9));
    statusTimer.setOnFinished(e -> statusBar.setVisible(false));
    editorView.status.textProperty().addListener((o, a, b) -> {
      statusBar.setVisible(b != null && !b.isEmpty());
      statusTimer.playFromStart();
      if(b != null && !b.isEmpty()) {
        editorView.recentMessages.addFirst(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + b);
        while(editorView.recentMessages.size() > 100) {
          editorView.recentMessages.removeLast();
        }
      }
    });
    statusBar.setWrapText(true);
    statusBar.setMouseTransparent(true);
    statusBar.setViewOrder(-1);
    statusBar.maxWidthProperty().bind(editorView.viewPane.widthProperty());
    statusBar.prefWidthProperty().bind(editorView.viewPane.widthProperty());
    statusBar.layoutYProperty().bind(editorView.viewPane.heightProperty().subtract(statusBar.heightProperty()));
    editorView.viewPane.getChildren().add(statusBar);


    editorView.experience.buildGuidePanel();
    editorView.inspectorTabs.getStyleClass().add("studio-inspector");
    editorView.inspectorTabs.setFocusTraversable(false);
    editorView.inspectorBox.getChildren().setAll(editorView.guideBox, new InspectorTabBar(editorView.inspectorTabs), editorView.inspectorTabs);
    VBox.setVgrow(editorView.inspectorTabs, Priority.ALWAYS);
    // The expanded inspector is never narrower than its tab rows, so no tab can be cut off.
    editorView.inspectorBox.setMinWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
    editorView.inspectorBox.setPrefWidth(340);
    editorView.root.getStylesheets().add(java.util.Objects.requireNonNull(PoseStudioView.class.getResource("studio.css"), "studio.css").toExternalForm());
    editorView.windowLayout.installHorizontal(leftPane, editorView.viewPane, editorView.inspectorBox);

    editorView.windowLayout.installTimeline(editorView.timelineControls.buildTimelinePanel());

    final Button quickUndo = new Button("Undo");
    quickUndo.setOnAction(e -> editorView.poseEdits.undo());
    final Button quickRedo = new Button("Redo");
    quickRedo.setOnAction(e -> editorView.poseEdits.redo());
    final Button quickReset = new Button("Reset Pose");
    quickReset.setOnAction(e -> editorView.poseEdits.resetAll());
    editorView.windowLayout.installPanelToggles(editorView.root);
    editorView.modeBox.getItems().setAll(ExperienceMode.values());
    editorView.modeBox.setValue(editorView.mode);
    editorView.modeBox.setTooltip(PoseStudioView.tip("How much of the editor you see. Beginner: the essentials. Intermediate: everything for animation corrections. Advanced: the full toolset with technical names. Switching never changes your pose, keys, undo history or settings, and your choice is remembered."));
    editorView.modeBox.setOnAction(e -> { if(editorView.modeBox.getValue() != null && editorView.modeBox.getValue() != editorView.mode) { editorView.experience.setExperienceMode(editorView.modeBox.getValue()); } });
    final javafx.scene.control.MenuButton guideMenu = editorView.experience.buildGuideMenuButton();
    final javafx.scene.control.MenuButton helpMenu = editorView.buildHelpMenuButton();
    quickUndo.setTooltip(PoseStudioView.tip("Undo the last change (Ctrl+Z)."));
    quickRedo.setTooltip(PoseStudioView.tip("Redo the change you just undid (Ctrl+Y)."));
    quickReset.setTooltip(PoseStudioView.tip("Put the whole pose back to the original for this frame. You can undo it."));
    final Label modeLabel = new Label("Mode:");
    final Label levelLabel = new Label("View:");
    final Button quickImport = new Button("Import Character…");
    quickImport.setId("quick-import-character");
    quickImport.setTooltip(PoseStudioView.tip("Bring your own .glb character into the game: choose the file, check its skeleton, calibrate and connect the original animations."));
    quickImport.setOnAction(e -> CharacterImportUi.showImportDialog(editorView));
    final Button quickPackage = new Button("Package…");
    quickPackage.setId("quick-package");
    quickPackage.getStyleClass().add("primary-action");
    quickPackage.setTooltip(PoseStudioView.tip("Build this imported character into a package and activate it for the game."));
    quickPackage.setOnAction(e -> editorView.showPackageTab());
    PoseStudioView.showNode(quickPackage, editorView.rig.imported);
    final FlowPane quickBar = new FlowPane(4, 4,
      levelLabel, editorView.modeBox, new Label("|"), modeLabel, editorView.btnModeFk, editorView.btnModeIk,
      guideMenu, quickUndo, quickRedo, quickReset, helpMenu
    );
    editorView.windowLayout.addPanelButtons(quickBar);
    quickBar.getStyleClass().add("quick-bar");
    quickBar.setPadding(new Insets(4, 6, 4, 6));
    quickBar.setStyle("-fx-background-color: #e8ecf2; -fx-border-color: #c5ccd6; -fx-border-width: 0 0 1 0;");

    // The character workflow sits at the right end of the menu row: always visible, and no extra toolbar height.
    editorView.menuBar = this.buildMenuBar();
    HBox.setHgrow(editorView.menuBar, Priority.ALWAYS);
    final HBox workflow = new HBox(4, quickImport, quickPackage);
    workflow.setAlignment(Pos.CENTER_RIGHT);
    workflow.setPadding(new Insets(1, 6, 1, 6));
    workflow.getStyleClass().add("quick-bar");
    final HBox menuRow = new HBox(editorView.menuBar, workflow);
    menuRow.getStyleClass().add("menu-row");
    final VBox topBox = new VBox(menuRow, quickBar);
    editorView.root.setTop(topBox);
    editorView.root.setCenter(editorView.windowLayout.content());
    editorView.root.setOnKeyPressed(e -> {
      if(editorView.liveGame.isObserving()) {
        if(e.getCode() == KeyCode.ESCAPE) {
          editorView.setObserving(false);
          e.consume();
        } else if(e.getCode() == KeyCode.F1) {
          editorView.editorHelp.show("live-game");
          e.consume();
        }
        return;
      }
      if(e.getCode() == KeyCode.SPACE && !(e.getTarget() instanceof TextInputControl) && editorView.clip != null) {
        editorView.timelineControls.setPlaying(!editorView.playing);
        e.consume();
      } else if(e.getCode() == KeyCode.K && !e.isControlDown() && !(e.getTarget() instanceof TextInputControl) && editorView.clip != null) {
        editorView.correctionKeys.insertOrUpdateCorrectiveKey();
        e.consume();
      } else if(e.isControlDown() && e.getCode() == KeyCode.Z) {
        if(e.isShiftDown()) {
          editorView.poseEdits.redo();
        } else {
          editorView.poseEdits.undo();
        }
      } else if(e.isControlDown() && e.getCode() == KeyCode.Y) {
        editorView.poseEdits.redo();
      } else if(e.isControlDown() && e.getCode() == KeyCode.S) {
        if(editorView.clip != null) {
          if(e.isShiftDown()) {
            editorView.documents.saveProjectAs();
          } else {
            editorView.documents.saveProject();
          }
        } else {
          editorView.writeFile(editorView.savedFile, true);
        }
        e.consume();
      } else if(e.getCode() == KeyCode.F1) {
        editorView.editorHelp.show(editorView.experience.contextHelpTopic());
        e.consume();
      } else if(editorView.clip != null && editorView.timelineControls.handleTimelineShortcut(e)) {
        e.consume();
      }
    });
  }

  private void addInspectorTab(final PoseStudioView.InspectorTab feature, final String title, final VBox content) {
    if(feature == PoseStudioView.InspectorTab.DIAGNOSTICS) {
      this.registerInspectorTab(feature, title, content);
      return;
    }
    StudioEditorExperience.wrapLabels(content);
    final ScrollPane sp = new ScrollPane(content);
    sp.setFitToWidth(true);
    sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    sp.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
    sp.setStyle("-fx-background-color: transparent;");
    this.registerInspectorTab(feature, title, sp);
  }

  private void registerInspectorTab(final PoseStudioView.InspectorTab feature, final String title, final javafx.scene.Node content) {
    final Tab tab = new Tab(title, content);
    tab.setUserData(feature);
    tab.setId("inspector-" + feature.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
    editorView.inspectorTabList.put(feature, tab);
  }

  private MenuBar buildMenuBar() {
    final Menu fileMenu = new Menu("File");
    final MenuItem mLoadAnim = new MenuItem("Load Animation...");
    mLoadAnim.setOnAction(e -> editorView.documents.chooseAndLoadClip());
    final MenuItem mLoadProj = new MenuItem("Open Project...");
    mLoadProj.setOnAction(e -> editorView.projectDialogs.chooseAndLoadProject());
    final MenuItem mImportCorr = new MenuItem("Import Game Correction...");
    mImportCorr.setOnAction(e -> editorView.projectDialogs.chooseCorrectionImport());
    final MenuItem mRecoverPrevious = new MenuItem("Recover Previous Project...");
    mRecoverPrevious.setOnAction(e -> editorView.projectDialogs.choosePreviousProject());
    final MenuItem mRecover = new MenuItem("Recover Interrupted Session...");
    mRecover.setOnAction(e -> editorView.projectDialogs.chooseRecovery());
    final MenuItem mSavePose = new MenuItem("Save Pose (single pose file)");
    mSavePose.setOnAction(e -> { if(editorView.clip != null) editorView.documents.writeClipFile(editorView.animSavedFile, true); else editorView.writeFile(editorView.savedFile, true); });
    editorView.menuSave.setOnAction(e -> editorView.documents.saveProject());
    editorView.menuSaveAs.setOnAction(e -> editorView.documents.saveProjectAs());
    final MenuItem mExportPose = new MenuItem("Export Pose Copy (not the game file)");
    mExportPose.setOnAction(e -> editorView.export());
    final MenuItem mExportCorr = new MenuItem("Export for the Game...");
    mExportCorr.setOnAction(e -> editorView.projectDialogs.exportCorrectionFile());
    final MenuItem mCorrectionFolder = new MenuItem("Set Game Corrections Folder...");
    mCorrectionFolder.setOnAction(e -> editorView.liveGame.chooseGameCorrectionsFolder());
    final MenuItem mImportWeapon = new MenuItem("Import Custom Weapon...");
    mImportWeapon.setOnAction(e -> WeaponImportUi.showImportDialog(editorView));
    final MenuItem mOpenImported = new MenuItem("Open Imported Weapon...");
    mOpenImported.setOnAction(e -> WeaponImportUi.showOpenDialog(editorView));
    final MenuItem mImportCharacter = new MenuItem("Import Custom Character...");
    mImportCharacter.setOnAction(e -> CharacterImportUi.showImportDialog(editorView));
    final MenuItem mOpenCharacter = new MenuItem("Open Imported Character...");
    mOpenCharacter.setOnAction(e -> CharacterImportUi.showOpenDialog(editorView));
    final MenuItem mExplorer = new MenuItem("Scene Explorer...  (Ctrl+Shift+E)");
    mExplorer.setAccelerator(new javafx.scene.input.KeyCodeCombination(KeyCode.E, javafx.scene.input.KeyCombination.SHORTCUT_DOWN, javafx.scene.input.KeyCombination.SHIFT_DOWN));
    mExplorer.setOnAction(e -> PoseStudioApp.showSceneExplorer(editorView));
    final MenuItem mNativeActors = new MenuItem("Native Actor Inspection…");
    mNativeActors.setOnAction(e -> PoseStudioApp.showNativeActors(editorView));
    final MenuItem mReplacements = new MenuItem("Character Replacements...");
    mReplacements.setOnAction(e -> StudioReplacementsDialog.show(editorView));
    fileMenu.getItems().addAll(mExplorer, mNativeActors, new SeparatorMenuItem(), mLoadAnim, mLoadProj, editorView.menuSave, editorView.menuSaveAs, mRecoverPrevious, mRecover,
      new SeparatorMenuItem(), mImportCorr, mExportCorr, mCorrectionFolder, new SeparatorMenuItem(), mSavePose, mExportPose, new SeparatorMenuItem(), mImportWeapon,
      mOpenImported, new SeparatorMenuItem(), mImportCharacter, mOpenCharacter, mReplacements);
    if(editorView.rig.imported) {
      final MenuItem mPackage = new MenuItem("Build or Activate Package...");
      mPackage.setOnAction(e -> editorView.showPackageTab());
      fileMenu.getItems().add(mPackage);
    }

    final Menu editMenu = new Menu("Edit");
    final MenuItem mUndo = new MenuItem("Undo (Ctrl+Z)");
    mUndo.setOnAction(e -> editorView.poseEdits.undo());
    final MenuItem mRedo = new MenuItem("Redo (Ctrl+Y)");
    mRedo.setOnAction(e -> editorView.poseEdits.redo());
    final MenuItem mResetJoint = new MenuItem("Reset Joint");
    mResetJoint.setOnAction(e -> editorView.poseEdits.resetSelected());
    final MenuItem mResetPose = new MenuItem("Reset Pose");
    mResetPose.setOnAction(e -> editorView.poseEdits.resetAll());
    editMenu.getItems().addAll(mUndo, mRedo, new SeparatorMenuItem(), mResetJoint, mResetPose);

    final Menu animMenu = new Menu("Animation");
    final MenuItem mPlay = new MenuItem("Play / Pause (Space)");
    mPlay.setOnAction(e -> { if(editorView.clip != null) editorView.timelineControls.setPlaying(!editorView.playing); });
    final MenuItem mInsert = new MenuItem("Insert / Update Key (K)");
    mInsert.setOnAction(e -> editorView.correctionKeys.insertOrUpdateCorrectiveKey());
    final MenuItem mDelete = new MenuItem("Delete Key");
    mDelete.setOnAction(e -> editorView.correctionKeys.deleteCorrectiveKey());
    final MenuItem mBake = new MenuItem("Save grip adjustments to keyframes...");
    mBake.setOnAction(e -> editorView.btnBakeGrips.fire());
    final MenuItem mResetFrame = new MenuItem("Clear Frame Key (back to loaded baseline)");
    mResetFrame.setOnAction(e -> editorView.drafts.resetFrameToNative());
    animMenu.getItems().addAll(mPlay, new SeparatorMenuItem(), mInsert, mDelete, mBake, new SeparatorMenuItem(), mResetFrame);

    final Menu viewMenu = new Menu("View");
    editorView.windowLayout.addPanelMenuItems(viewMenu);
    final Menu camMenu = new Menu("Camera Preset");
    final String[] camNames = {"Front", "Back", "Left", "Right", "Top"};
    final float[][] camAngles = {{0, 7}, {180, 7}, {90, 7}, {-90, 7}, {0, 85}};
    for(int i = 0; i < camNames.length; i++) {
      final float[] a = camAngles[i];
      final MenuItem ci = new MenuItem(camNames[i]);
      ci.setOnAction(e -> editorView.setView(a[0], a[1]));
      camMenu.getItems().add(ci);
    }
    final MenuItem mResetLayout = new MenuItem("Reset Layout");
    mResetLayout.setOnAction(e -> editorView.resetLayout());
    final MenuItem mMessages = new MenuItem("Recent Messages...");
    mMessages.setOnAction(e -> editorView.showRecentMessages());
    viewMenu.getItems().addAll(new SeparatorMenuItem(), camMenu, new SeparatorMenuItem(), mResetLayout, mMessages);
    if(editorView.rig.imported) {
      final MenuItem mDiagnostics = new MenuItem("Open Diagnostics");
      mDiagnostics.setOnAction(e -> {
        editorView.setRightCollapsed(false);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.DIAGNOSTICS);
      });
      viewMenu.getItems().add(mDiagnostics);
    }

    final Menu helpMenu = new Menu("Help");
    final MenuItem mShortcuts = new MenuItem("Keyboard Shortcuts & Usage");
    mShortcuts.setOnAction(e -> {
      final Alert a = PoseStudioView.mkAlert(Alert.AlertType.INFORMATION,
        "Orbit: Left-drag viewport  |  Pan: Right/Middle-drag  |  Zoom: Wheel\n"
          + "Play/Pause: Space  |  Insert/Update Key: K\n"
          + "Undo: Ctrl+Z  |  Redo: Ctrl+Y / Ctrl+Shift+Z  |  Save project: Ctrl+S  |  Save As: Ctrl+Shift+S\n"
          + "Timeline: click a key to select; Ctrl+click toggles; Shift+click selects a range; Ctrl+A all; Esc none\n"
          + "Keys: Ctrl+C copy | Ctrl+V paste at playhead | Ctrl+D duplicate | Delete remove | Alt+Left/Right move (Shift = whole key) | Ctrl+I import pose\n"
          + "Navigate: Left/Right frame | Ctrl+Left/Right previous/next key | Home/End range ends | + / - zoom | 0 or F fit/selection | Ctrl+wheel zoom\n"
          + "Use FK/IK mode in the top bar; drag SplitPane dividers to resize panels.",
        ButtonType.OK);
      a.setHeaderText("LOD Character Studio Controls");
      a.showAndWait();
    });
    helpMenu.getItems().addAll(editorView.editorHelp.helpMenuItems());
    helpMenu.getItems().add(new SeparatorMenuItem());
    helpMenu.getItems().add(mShortcuts);
    return new MenuBar(fileMenu, editMenu, animMenu, viewMenu, helpMenu);
  }

  void buildTrackTree() {
    final TreeItem<PoseStudioView.TrackNode> rootItem = new TreeItem<>(new PoseStudioView.TrackNode("Tracks", null, -1));
    for(final BodyRegion region : BodyRegion.values()) {
      final TreeItem<PoseStudioView.TrackNode> item = new TreeItem<>(new PoseStudioView.TrackNode(region.label, region, -1));
      if(region != BodyRegion.FULL_BODY && region != BodyRegion.WEAPON_POS && region != BodyRegion.WEAPON_ROT) {
        for(int j = 0; j < editorView.rig.jointCount; j++) {
          if(region.containsJoint(editorView.rig.names[j])) {
            item.getChildren().add(new TreeItem<>(new PoseStudioView.TrackNode("  " + editorView.rig.names[j], region, j)));
          }
        }
      }
      rootItem.getChildren().add(item);
    }
    editorView.trackTree.setRoot(rootItem);
  }

  private void rebuildTree() {
    final boolean fingers = editorView.showFingers.isSelected();
    final TreeItem<Integer>[] items = new TreeItem[editorView.rig.jointCount];
    TreeItem<Integer> rootItem = null;
    for(int j = 0; j < editorView.rig.jointCount; j++) {
      if(editorView.rig.names[j].equals("neutral_bone") || (!fingers && editorView.rig.isFinger(j))) {
        continue;
      }
      items[j] = new TreeItem<>(j);
      items[j].setExpanded(true);
    }
    for(int j = 0; j < editorView.rig.jointCount; j++) {
      if(items[j] == null) {
        continue;
      }
      if(editorView.rig.parents[j] < 0) {
        rootItem = items[j];
      } else if(items[editorView.rig.parents[j]] != null) {
        items[editorView.rig.parents[j]].getChildren().add(items[j]);
      }
    }
    editorView.tree.setRoot(rootItem);
    if(editorView.selected >= 0) {
      final TreeItem<Integer> item = editorView.viewport.findItem(rootItem, editorView.selected);
      if(item != null) {
        editorView.tree.getSelectionModel().select(item);
      }
    }
  }

  void refreshControls() {
    editorView.suppress = true;
    try {
      final boolean isWeapon = editorView.selected == PoseStudioView.WEAPON && editorView.weapon != null;
      editorView.moveSectionLabel.setText(isWeapon ? "Weapon position (cm)" : editorView.experience.w("Pelvis position (cm)", "Character position (cm)"));
      final StudioPose shown = editorView.drafts.drawnPose();   // so a held draft's numbers can be read and typed back
      final float[] activePos = isWeapon ? shown.weaponPos : shown.rootOffset;
      for(int k = 0; k < 3; k++) {
        final double cm = Math.round(activePos[k] * 1000) / 10.0;
        editorView.moveSliders[k].setValue(cm);
        editorView.moveSpinners[k].getValueFactory().setValue(cm);
      }
      editorView.groundBox.setSelected(shown.ground);
      editorView.moveSliders[1].setDisable(!isWeapon && shown.ground);
      editorView.moveSpinners[1].setDisable(!isWeapon && shown.ground);
      if(isWeapon) {
        editorView.jointLabel.setText("Weapon: " + editorView.weapon.name);
        for(int k = 0; k < 3; k++) {
          editorView.sliders[k].setMin(-180);
          editorView.sliders[k].setMax(180);
          final SpinnerValueFactory.DoubleSpinnerValueFactory f = (SpinnerValueFactory.DoubleSpinnerValueFactory)editorView.spinners[k].getValueFactory();
          f.setMin(-180);
          f.setMax(180);
          editorView.sliders[k].setValue(shown.weaponEuler[k]);
          f.setValue(Math.round(shown.weaponEuler[k] * 10) / 10.0);
        }
        return;
      }
      if(editorView.selected < 0) {
        editorView.jointLabel.setText("No joint selected");
        return;
      }
      final float[] e = shown.euler[editorView.selected];
      final String mirrorName = editorView.rig.mirrorOf[editorView.selected] >= 0 && editorView.rig.mirrorOf[editorView.selected] != editorView.selected ? "   (mirror: " + editorView.rig.names[editorView.rig.mirrorOf[editorView.selected]] + ")" : "";
      editorView.jointLabel.setText(editorView.rig.names[editorView.selected] + mirrorName);
      for(int k = 0; k < 3; k++) {
        final double lo = editorView.limits.isSelected() ? editorView.rig.limitLow(editorView.selected, k) : -180;
        final double hi = editorView.limits.isSelected() ? editorView.rig.limitHigh(editorView.selected, k) : 180;
        editorView.sliders[k].setMin(lo);
        editorView.sliders[k].setMax(hi);
        final SpinnerValueFactory.DoubleSpinnerValueFactory f = (SpinnerValueFactory.DoubleSpinnerValueFactory)editorView.spinners[k].getValueFactory();
        f.setMin(lo);
        f.setMax(hi);
        editorView.sliders[k].setValue(e[k]);
        f.setValue(Math.round(e[k] * 10) / 10.0);
      }
      this.updateIkControls();
      this.refreshWeaponConstraintControls();
    } finally {
      editorView.suppress = false;
    }
    editorView.tree.refresh();
  }

  void refreshWeaponConstraintControls() {
    if(editorView.weapon == null) {
      return;
    }
    final boolean prev = editorView.suppress;
    editorView.suppress = true;
    try {
      editorView.weaponConstraintModeBox.setValue(editorView.weaponConstraint.mode);
      editorView.primaryHandBox.setValue(editorView.weaponConstraint.primary.limb);
      editorView.secondaryHandBox.setValue(editorView.weaponConstraint.secondary.limb);
      editorView.lockPrimaryBox.setSelected(editorView.weaponConstraint.primary.locked);
      editorView.lockSecondaryBox.setSelected(editorView.weaponConstraint.secondary.locked);
      editorView.orientPrimaryBox.setSelected(editorView.weaponConstraint.primary.maintainOrientation);
      editorView.orientSecondaryBox.setSelected(editorView.weaponConstraint.secondary.maintainOrientation);
      editorView.primaryErrLabel.setText(StudioInspectorAssembly.formatGripErr(editorView.weaponConstraint.primary));
      editorView.secondaryErrLabel.setText(StudioInspectorAssembly.formatGripErr(editorView.weaponConstraint.secondary));
    } finally {
      editorView.suppress = prev;
    }
  }

  private static String formatGripErr(final StudioWeaponConstraint.Grip g) {
    return g.statusText();
  }

  void updateIkControls() {
    editorView.refreshContactUi();
    if(!editorView.ikMode) {
      editorView.ikReachLabel.setText("");
      return;
    }
    final boolean prevSuppress = editorView.suppress;
    editorView.suppress = true;
    try {
      if(editorView.activeIkLimb != null) {
        editorView.ikLimbBox.setValue(editorView.activeIkLimb);
        editorView.ikTargetSpinners[0].getValueFactory().setValue(Math.round(editorView.ikTargetWorld.x * 1000) / 10.0);
        editorView.ikTargetSpinners[1].getValueFactory().setValue(Math.round(editorView.ikTargetWorld.y * 1000) / 10.0);
        editorView.ikTargetSpinners[2].getValueFactory().setValue(Math.round(editorView.ikTargetWorld.z * 1000) / 10.0);
        editorView.ikPoleSlider.setValue(editorView.ikPoleRollDeg);
        final StudioIK.Chain c = editorView.ik.chain(editorView.activeIkLimb);
        if(c != null) {
          final String jointsNote = editorView.ikMaintainOrientBox.isSelected()
            ? c.limb.upperName + ", " + c.limb.midName + ", " + c.limb.endName
            : c.limb.upperName + ", " + c.limb.midName;
          editorView.ikInfoLabel.setText("Chain: " + c.limb.upperName + " -> " + c.limb.midName + " -> " + c.limb.endName + "  |  Key joints: " + jointsNote);
          final float errCm = editorView.ikResult.reachErrorM * 100f;
          if(!editorView.ikResult.solved || editorView.ikResult.reachable) {
            editorView.ikReachLabel.setText(String.format("Status: Reachable (err %.2f cm)", errCm));
            editorView.ikReachLabel.setStyle("-fx-text-fill: #1b7a36; -fx-font-weight: bold;");
          } else {
            editorView.ikReachLabel.setText(String.format("Status: Unreachable — clamped (err %.2f cm)", errCm));
            editorView.ikReachLabel.setStyle("-fx-text-fill: #c45d00; -fx-font-weight: bold;");
          }
        }
      }
    } finally {
      editorView.suppress = prevSuppress;
    }
  }
}
