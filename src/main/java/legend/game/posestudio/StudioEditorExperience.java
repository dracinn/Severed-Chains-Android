package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Applies experience modes, guide tasks and inspector capability labels. */
final class StudioEditorExperience {
  private final PoseStudioView editorView;

  StudioEditorExperience(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  void tag(final javafx.scene.Node n, final ExperienceMode min, final String name) {
    editorView.modeNodes.put(name, n);
    editorView.modeRules.add(() -> PoseStudioView.showNode(n, editorView.mode.atLeast(min)));
  }

  void rule(final String name, final javafx.scene.Node n, final java.util.function.BooleanSupplier shown) {
    editorView.modeNodes.put(name, n);
    editorView.modeRules.add(() -> PoseStudioView.showNode(n, shown.getAsBoolean()));
  }

  ExperienceMode experienceMode() {
    return editorView.mode;
  }

  boolean isControlShown(final String name) {
    final javafx.scene.Node n = editorView.modeNodes.get(name);
    return n != null && n.isVisible() && n.isManaged();
  }

  java.util.Set<String> controlNames() {
    return editorView.modeNodes.keySet();
  }

  void setExperienceMode(final ExperienceMode m) {
    editorView.mode = m;
    if(editorView.modeBox.getValue() != m) {
      editorView.modeBox.setValue(m);
    }
    editorView.guideLabel.setVisible(false);
    editorView.guideLabel.setManaged(false);
    this.applyExperienceMode();
    ExperienceMode.save(m);
    editorView.say("View: " + m.label + ". " + m.description);
  }

  private boolean ikSupported() {
    return editorView.ik != null && editorView.ik.chain(StudioIK.Limb.RIGHT_ARM) != null && editorView.ik.chain(StudioIK.Limb.LEFT_ARM) != null;
  }

  private boolean battleCapable() {
    return editorView.rig.isBattleRig || (editorView.clip != null && editorView.clip.isBattle());
  }

  String w(final String advanced, final String friendly) {
    return editorView.mode == ExperienceMode.ADVANCED ? advanced : friendly;
  }

  void applyExperienceMode() {
    final boolean adv = editorView.mode == ExperienceMode.ADVANCED;
    for(final Runnable r : editorView.modeRules) {
      r.run();
    }
    // capability-aware (non-Advanced hides what this character or animation cannot do; Advanced keeps the full existing set)
    PoseStudioView.showNode(editorView.btnModeIk, adv || this.ikSupported());
    PoseStudioView.showNode(editorView.btnBakeGrips, editorView.mode.atLeast(ExperienceMode.INTERMEDIATE) && editorView.weapon != null && (editorView.clip == null || this.replaySupport().weapon()));
    // tabs
    final java.util.List<Tab> want = new java.util.ArrayList<>();
    for(final var feature : editorView.inspectorTabList.entrySet()) {
      final boolean shown = switch(feature.getKey()) {
        case IK -> adv || this.ikSupported();
        case WEAPON -> adv || (editorView.weapon != null && (editorView.weapon.imported || editorView.clip == null || this.replaySupport().weapon()));
        case BATTLE -> adv || (editorView.mode.atLeast(ExperienceMode.INTERMEDIATE) && this.battleCapable());
        default -> true;
      };
      if(shown) {
        want.add(feature.getValue());
      }
    }
    editorView.inspectorTabList.get(PoseStudioView.InspectorTab.IK).setText(this.w("IK", "Hands & feet"));
    editorView.inspectorTabList.get(PoseStudioView.InspectorTab.BATTLE).setText(this.w("Battle", "Character Library"));
    if(!want.equals(editorView.inspectorTabs.getTabs())) {
      final Tab sel = editorView.inspectorTabs.getSelectionModel().getSelectedItem();
      editorView.inspectorTabs.getTabs().setAll(want);
      editorView.inspectorTabs.getSelectionModel().select(sel != null && want.contains(sel) ? sel : want.get(0));
    }
    // wording (the persisted names, enum values and file fields never change)
    editorView.btnModeFk.setText(this.w("FK — Rotate joints", "Rotate joints"));
    editorView.btnModeIk.setText(this.w("IK — Move hands and feet", "Move hands and feet"));
    editorView.btnModeFk.setTooltip(PoseStudioView.tip("Rotate joints: pick a body part and turn it with the sliders or the coloured rings. (Technical name: forward kinematics, FK.)"));
    editorView.btnModeIk.setTooltip(PoseStudioView.tip("Move hands and feet: drag a hand or foot and the elbow or knee follows. (Technical name: inverse kinematics, IK.)"));
    editorView.btnInsertKey.setText(this.w("Insert Key", "Add correction"));
    editorView.btnInsertKey.setTooltip(PoseStudioView.tip("Add or update the correction at this frame (K). The scope determines which parts of the pose are recorded."));
    editorView.btnDeleteKey.setText(this.w("Delete Key", "Delete correction"));
    editorView.btnResetFrame.setText(this.w("Clear Frame Key", "Back to original here"));
    editorView.btnResetNative.setText(this.w("Clear All Keys", "Remove all my corrections"));
    editorView.btnResetNative.setTooltip(PoseStudioView.tip("Delete every correction you made. The animation goes back to the original (or the loaded baseline). You can undo this."));
    editorView.btnModeNative.setText(this.w("Baseline only", "Original"));
    final boolean beginner = editorView.mode == ExperienceMode.BEGINNER;
    editorView.btnModeCorrected.setText(beginner ? "My Edits" : this.w("Corrected", "Full Strength"));
    editorView.btnModeBlended.setText(this.w("Blended", "Blended"));
    editorView.blendRangeBox.setText(this.w("Use fade range", "Blend Corrections In and Out"));
    editorView.btnModeNative.setTooltip(PoseStudioView.tip("Show the animation without your corrections, for comparison. Your corrections are not deleted. (Technical name: baseline only.)"));
    editorView.btnModeCorrected.setTooltip(PoseStudioView.tip(beginner
      ? "Show and edit your corrections. To see any saved blending, switch to Intermediate and choose Blended."
      : "Show the animation with your corrections applied fully."));
    final boolean battleTimeline = editorView.clip != null && editorView.clip.isBattle();
    editorView.btnModeBlended.setTooltip(PoseStudioView.tip(battleTimeline
      ? "Preview the battle correction with its fade and strength. Fractional poses are interpolated from the loaded keys. The game samples native animation and applies its battle pose stages on each draw."
      : editorView.clip != null && editorView.rig.bindVersion == 3
      ? "Preview the field correction with its fade and strength. Root keys add visual displacement to the native animation. A grounded root key uses the model's rest floor. Scene scripts, production poses, and fractional samples can differ in the game."
      : "Show the animation with your corrections applied through their fade in/out and strength settings."));
    editorView.loopBox.setTooltip(PoseStudioView.tip(battleTimeline
      ? "Repeat the selected Studio range. Battle scripts select the playing clip, control its end and can interpolate from the last native key to the first."
      : "Repeat the selected Studio range."));
    editorView.nativeGhostBox.setText(this.w("Baseline Ghost", "Show original skeleton"));
    editorView.nativeGhostBox.setTooltip(PoseStudioView.tip("Draw the original (uncorrected) skeleton as a faint overlay so you can see how far your correction moved things. (Technical name: baseline ghost.)"));
    editorView.btnBakeGrips.setText(this.w("Bake Grips...", "Save grip adjustments to keyframes..."));
    editorView.btnBakeGrips.setTooltip(PoseStudioView.tip("Turn the two-handed grip you set up into ordinary keyframes across the chosen frames, so the game replays it. (Technical name: bake grips.) Needs a weapon and a two-hand grip mode."));
    editorView.btnExportCorr.setText(this.w("Export for the Game (Correction)...", "Export for the Game..."));
    editorView.btnExportCorr.setTooltip(PoseStudioView.tip("Write the file the game reads to replay your corrections (*.animcorr.json). It asks where to save and never replaces a file without asking. For imported characters and for field animations the game uses it only inside a built and activated package. (Technical name: export correction.) This is different from Save, which keeps your work so you can continue editing."));
    editorView.btnSaveAnim.setTooltip(PoseStudioView.tip("Save keeps your animation and all your corrections in the project file so you can continue later (Ctrl+S). The first time, use Save As to name it. It is NOT the file the game reads: use Export for the Game for that."));
    editorView.modeNodes.putIfAbsent("ik.targetLabel", editorView.ikTargetLabel);
    editorView.modeNodes.putIfAbsent("timeline.insertKey", editorView.btnInsertKey);
    editorView.modeNodes.putIfAbsent("quick.fk", editorView.btnModeFk);
    editorView.modeNodes.putIfAbsent("quick.ik", editorView.btnModeIk);
    editorView.modeNodes.putIfAbsent("timeline.showOriginal", editorView.btnModeNative);
    editorView.moveSectionLabel.setText(editorView.selected == PoseStudioView.WEAPON ? "Weapon position (cm)" : this.w("Pelvis position (cm)", "Character position (cm)"));
    editorView.modeNodes.putIfAbsent("weapon.snapPrimary", editorView.btnSnapPrimary);
    editorView.modeNodes.putIfAbsent("weapon.snapSecondary", editorView.btnSnapSecondary);
    editorView.modeNodes.putIfAbsent("pose.moveSection", editorView.moveSectionLabel);
    editorView.modeNodes.putIfAbsent("status", editorView.status);
    editorView.modeNodes.putIfAbsent("timeline.provenanceLabel", editorView.provenanceLabel);
    editorView.modeNodes.putIfAbsent("timeline.notice", editorView.noticeLabel);
    editorView.modeNodes.putIfAbsent("timeline.scopeEffect", editorView.scopeEffectLabel);
    editorView.ikTargetLabel.setText(this.w("IK Target (cm):", "Which hand or foot?"));
    editorView.ikIntroLabel.setText(this.w("Switch to 'IK — Move hands and feet' in the top bar (or below) to drag hands/feet.", "Choose 'Move hands and feet' in the top bar, pick which hand or foot below, then drag the arrows in the 3D view. The elbow or knee follows."));
    if(editorView.weapon != null) {
      editorView.btnSnapPrimary.setText(this.w("Snap RightHand", "Attach weapon to " + StudioEditorExperience.handWords(editorView.weapon.handJoint)));
      editorView.btnSnapSecondary.setText(this.w("Snap LeftHand", "Attach weapon to " + StudioEditorExperience.handWords(editorView.weapon.handJoint2)));
      editorView.btnSnapPrimary.setTooltip(PoseStudioView.tip("Move the weapon into this hand's grip. (Technical name: snap weapon to hand joint.)"));
      editorView.btnSnapSecondary.setTooltip(PoseStudioView.tip("Move the weapon into this hand's grip. (Technical name: snap weapon to hand joint.)"));
    }
    this.refreshLimbCells();
    this.refreshPartsList();
    this.refreshScopeCells();
    this.updateCapabilityState();
    this.updateScopeEffect();
    this.updateGuidePanel();
    if(beginner && editorView.previewMode == PoseStudioView.PreviewMode.BLENDED) {
      editorView.correctionKeys.setPreviewMode(PoseStudioView.PreviewMode.CORRECTED);
    }
    editorView.timelineControls.updateTimelineUi();
    editorView.windowLayout.fitTimeline();
  }

  private static String handWords(final String joint) {
    return joint != null && joint.startsWith("Left") ? "left hand" : "right hand";
  }

  /** Limb names in the lists: hand or foot outside Advanced (the IK targets are the ends of the limbs), the technical names in Advanced. */
  private String limbWords(final StudioIK.Limb l) {
    if(editorView.mode == ExperienceMode.ADVANCED) {
      return l.label;
    }
    return switch(l) {
      case RIGHT_ARM -> "Right hand";
      case LEFT_ARM -> "Left hand";
      case RIGHT_LEG -> "Right foot";
      case LEFT_LEG -> "Left foot";
    };
  }

  private void refreshLimbCells() {
    for(final ComboBox<StudioIK.Limb> box : java.util.List.of(editorView.ikLimbBox, editorView.primaryHandBox, editorView.secondaryHandBox)) {
      box.setCellFactory(lv -> this.limbCell());
      box.setButtonCell(this.limbCell());
    }
  }

  private javafx.scene.control.ListCell<StudioIK.Limb> limbCell() {
    return new javafx.scene.control.ListCell<>() {

      protected void updateItem(final StudioIK.Limb item, final boolean empty) {
        super.updateItem(item, empty);
        this.setText(empty || item == null ? null : StudioEditorExperience.this.limbWords(item));
      }
    };
  }

  String limbLabel(final StudioIK.Limb l) {
    return this.limbWords(l);
  }

  private void refreshScopeCells() {
    editorView.scopeBox.setCellFactory(lv -> this.scopeCell());
    editorView.scopeBox.setButtonCell(this.scopeCell());
  }

  private javafx.scene.control.ListCell<StudioCorrectionLayer.Scope> scopeCell() {
    return new javafx.scene.control.ListCell<>() {
      @Override
      protected void updateItem(final StudioCorrectionLayer.Scope item, final boolean empty) {
        super.updateItem(item, empty);
        if(empty || item == null) {
          this.setText(null);
          this.setTooltip(null);
        } else {
          this.setText(editorView.mode.scopeLabel(item));
          this.setTooltip(PoseStudioView.tip(ExperienceMode.scopeEffect(item, editorView.regionBox.getValue() != null ? editorView.regionBox.getValue() : BodyRegion.FULL_BODY, null)));
        }
      }
    };
  }

  /** The 'what will a key change' line: always shows the active scope's effect, whichever mode is on. */
  void updateScopeEffect() {
    final boolean show = editorView.clip != null && editorView.scopeBox.getValue() != null;
    editorView.scopeEffectLabel.setVisible(show);
    editorView.scopeEffectLabel.setManaged(show);
    if(show) {
      final String jn = editorView.selected >= 0 && editorView.selected < editorView.rig.jointCount ? editorView.rig.names[editorView.selected] : (editorView.selected == PoseStudioView.WEAPON ? "weapon" : null);
      editorView.scopeEffectLabel.setText("What a key will change. "
        + ExperienceMode.scopeEffect(editorView.scopeBox.getValue(), editorView.regionBox.getValue() != null ? editorView.regionBox.getValue() : BodyRegion.FULL_BODY, editorView.mode == ExperienceMode.ADVANCED ? jn : null));
    }
    this.updateGuidePanel();
  }

  String scopeEffectText() {
    return editorView.scopeEffectLabel.isVisible() ? editorView.scopeEffectLabel.getText() : "";
  }

  void buildPartsList() {
    final String[][] parts = {
      {"Head", "Head"}, {"Neck", "Neck"}, {"Chest and back", "Spine", "Spine1", "Spine2", "Chest"}, {"Hips", "Hips"},
      {"Left upper arm", "LeftArm"}, {"Left forearm", "LeftForeArm"}, {"Left hand", "LeftHand"},
      {"Right upper arm", "RightArm"}, {"Right forearm", "RightForeArm"}, {"Right hand", "RightHand"},
      {"Left thigh", "LeftUpLeg"}, {"Left shin", "LeftLeg"}, {"Left foot", "LeftFoot"},
      {"Right thigh", "RightUpLeg"}, {"Right shin", "RightLeg"}, {"Right foot", "RightFoot"}
    };
    for(final String[] p : parts) {
      for(int k = 1; k < p.length; k++) {
        final int j = editorView.rig.indexOf(p[k]);
        if(j >= 0) {
          editorView.partsList.getItems().add(p[0]);
          editorView.partJoints.add(j);
          break;
        }
      }
    }
    if(editorView.weapon != null) {
      editorView.partsList.getItems().add("Weapon");
      editorView.partJoints.add(PoseStudioView.WEAPON);
    }
    editorView.partsList.setMinWidth(0);
    editorView.partsList.setTooltip(PoseStudioView.tip("Click a body part to select it, then rotate it with the sliders or the rings in the 3D view. You can also click the part in the 3D view."));
    editorView.partsList.getSelectionModel().selectedIndexProperty().addListener((o, a, b) -> {
      if(!editorView.partsSync && b != null && b.intValue() >= 0 && b.intValue() < editorView.partJoints.size() && editorView.partJoints.get(b.intValue()) != editorView.selected) {
        editorView.viewport.select(editorView.partJoints.get(b.intValue()));
      }
    });
  }

  void syncPartsList(final int joint) {
    editorView.partsSync = true;
    try {
      final int i = editorView.partJoints.indexOf(joint);
      if(i >= 0) {
        editorView.partsList.getSelectionModel().select(i);
      } else {
        editorView.partsList.getSelectionModel().clearSelection();
      }
    } finally {
      editorView.partsSync = false;
    }
  }

  String guidedTaskUnavailable(final PoseStudioView.GuidedTask t) {
    final ReplaySupport rs = this.replaySupport();
    final String note = rs.note().isEmpty() ? "The game cannot replay this for the loaded animation." : rs.note();
    return switch(t) {
      case POSTURE -> rs.joints() ? null : note;
      case HAND_FOOT -> !this.ikSupported() ? "This character has no arm or leg chains for moving hands and feet." : (rs.joints() ? null : note);
      case WEAPON_PLACEMENT -> editorView.weapon == null ? "This character has no weapon loaded." : (rs.weapon() ? null : note);
      case WEAPON_GRIP -> editorView.weapon == null ? "This character has no weapon loaded." : (!this.ikSupported() ? "This character has no arm chains for a grip." : (rs.weapon() ? null : note));
      case MOVE_CHARACTER -> rs.root() ? null : note;
      case FOOT_PLACEMENT -> !this.ikSupported() || (editorView.ik.chain(StudioIK.Limb.LEFT_LEG) == null && editorView.ik.chain(StudioIK.Limb.RIGHT_LEG) == null) ? "This character has no leg chains for planting a foot." : (rs.joints() ? null : note);
      case ANIMATION_SEGMENT -> editorView.clip == null ? "Open an animation first (Load Animation)." : (rs.joints() ? null : note);
    };
  }

  private void showScopeVisibly(final StudioCorrectionLayer.Scope scope, final BodyRegion region) {
    editorView.scopeBox.setValue(scope);
    if(region != null) {
      editorView.regionBox.setValue(region);
    }
  }

  String startGuidedTask(final PoseStudioView.GuidedTask t) {
    final String why = this.guidedTaskUnavailable(t);
    if(why != null) {
      editorView.say("Not available: " + t.label + ". " + why);
      editorView.poseEdits.notice("Not available: " + t.label + ". " + why);
      return why;
    }
    final StringBuilder note = new StringBuilder();
    final String steps;
    switch(t) {
      case POSTURE -> {
        editorView.gizmos.setIkMode(false);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.POSE);
        if(editorView.clip != null) {
          this.showScopeVisibly(StudioCorrectionLayer.Scope.SELECTED_JOINTS, null);
        }
        steps = "1) Click a body part in the list or the 3D view. 2) Rotate it with the sliders or the coloured rings. 3) " + (editorView.clip != null ? "Press Add correction (K) to save it at this frame." : "Press Save to keep the pose.");
      }
      case HAND_FOOT -> {
        editorView.gizmos.setIkMode(true);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.IK);
        if(editorView.clip != null) {
          this.showScopeVisibly(StudioCorrectionLayer.Scope.SELECTED_JOINTS, null);
        }
        steps = "1) Pick the arm or leg (Hands & feet tab). 2) Drag the arrows on the hand or foot. A warning shows if it is out of reach. 3) " + (editorView.clip != null ? "Press Add correction (K)." : "Press Save.");
      }
      case WEAPON_PLACEMENT -> {
        editorView.gizmos.setIkMode(false);
        editorView.viewport.select(PoseStudioView.WEAPON);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.WEAPON);
        if(editorView.clip != null) {
          this.showScopeVisibly(StudioCorrectionLayer.Scope.WEAPON_ONLY, null);
        }
        steps = "1) The weapon is selected. 2) Drag its arrows and rings, or use Snap to a hand. 3) " + (editorView.clip != null ? "Press Add correction (K)." : "Press Save.");
      }
      case WEAPON_GRIP -> {
        if(editorView.mode == ExperienceMode.BEGINNER) {
          this.setExperienceMode(ExperienceMode.INTERMEDIATE);
          note.append(" (View switched to Intermediate to show the grip controls; your work is unchanged.)");
        }
        editorView.gizmos.setIkMode(false);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.WEAPON);
        if(editorView.clip != null) {
          this.showScopeVisibly(StudioCorrectionLayer.Scope.BODY_AND_WEAPON, null);
        }
        steps = "1) Choose a two-hand grip under 'Constraint'. 2) Capture 1st and 2nd hand while the weapon is where you want it. 3) " + (editorView.clip != null ? "Use 'Save grip adjustments to keyframes' for the frames you want." : "Press Save.");
      }
      case MOVE_CHARACTER -> {
        editorView.viewport.select(-1);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.POSE);
        if(editorView.clip != null) {
          if(editorView.clip.isBattle()) {
            this.showScopeVisibly(StudioCorrectionLayer.Scope.ROOT_TRANSLATION_ONLY, null);
          } else {
            this.showScopeVisibly(StudioCorrectionLayer.Scope.SELECTED_REGION, BodyRegion.HIPS_ROOT);
          }
        }
        steps = "1) With no body part selected, use the Left/right, Up/down and Forward/back sliders. 2) " + (editorView.clip != null ? "Press Add correction (K) at each frame." : "Press Save.");
      }
      case FOOT_PLACEMENT -> {
        editorView.gizmos.setIkMode(true);
        editorView.selectInspectorTab(PoseStudioView.InspectorTab.IK);
        editorView.gizmos.selectIkLimb(editorView.ik.chain(StudioIK.Limb.LEFT_LEG) != null ? StudioIK.Limb.LEFT_LEG : StudioIK.Limb.RIGHT_LEG);
        if(editorView.clip != null) {
          this.showScopeVisibly(StudioCorrectionLayer.Scope.SELECTED_JOINTS, null);
        }
        steps = "1) Pick the foot under \"Which hand or foot?\". 2) With the foot where it should stay, press Plant Foot. 3) Move the character (Character position sliders) or bend the body: the foot stays put and the knee bends. The foot turns orange if it cannot reach; nothing is stretched. 4) " + (editorView.clip != null ? "Press Add correction (K) at each frame that needs it; for many frames use Keys > Apply Contacts to Keyframes (Intermediate view)." : "Press Save.") + " Release Foot lets it move again.";
      }
      case ANIMATION_SEGMENT -> {
        if(editorView.mode == ExperienceMode.BEGINNER) {
          this.setExperienceMode(ExperienceMode.INTERMEDIATE);
          note.append(" (View switched to Intermediate to show range and multi-key tools; your work is unchanged.)");
        }
        editorView.setTimelineCollapsed(false, true);
        editorView.btnTimelineMore.setSelected(true);
        this.applyExperienceMode();
        steps = "1) Set the playback Range to the segment (More timeline options). 2) Step through it, fix the pose and press Add correction (K) on the frames that need it. 3) Compare with Original / Corrected. Use the Keys menu to select, copy or move several keys.";
      }
      default -> steps = "";
    }
    editorView.activeTask = t;
    editorView.guideTitle.setText(t.label);
    editorView.guideDesc.setText(t.tooltip);
    editorView.guideSteps.setText(steps + note);
    this.updateScopeEffect();
    this.updateGuidePanel();
    editorView.say(t.label + " started.");
    return t.label + ": " + steps + note;
  }

  javafx.scene.control.MenuButton buildGuideMenuButton() {
    final javafx.scene.control.MenuButton mb = new javafx.scene.control.MenuButton("What do you want to fix?");
    mb.setTooltip(PoseStudioView.tip("Pick a common job and the editor selects the right tools and shows what will change. It only opens existing controls; nothing is saved until you press Add correction or Save."));
    final java.util.Map<PoseStudioView.GuidedTask, javafx.scene.control.CustomMenuItem> items = new java.util.EnumMap<>(PoseStudioView.GuidedTask.class);
    for(final PoseStudioView.GuidedTask t : PoseStudioView.GuidedTask.values()) {
      final Label l = new Label(t.label);
      Tooltip.install(l, PoseStudioView.tip(t.tooltip));
      final javafx.scene.control.CustomMenuItem mi = new javafx.scene.control.CustomMenuItem(l, true);
      mi.setOnAction(e -> this.startGuidedTask(t));
      items.put(t, mi);
      mb.getItems().add(mi);
    }
    mb.setOnShowing(e -> {
      for(final var en : items.entrySet()) {
        final String why = this.guidedTaskUnavailable(en.getKey());
        en.getValue().setDisable(why != null);
        if(en.getValue().getContent() instanceof Label lab) {
          Tooltip.install(lab, PoseStudioView.tip(why != null ? "Not available: " + why : en.getKey().tooltip));
        }
      }
    });
    editorView.modeNodes.put("quick.guide", mb);
    return mb;
  }

  String contextHelpTopic() {
    return switch(editorView.selectedInspectorTab()) {
      case IK -> editorView.activeTask == PoseStudioView.GuidedTask.FOOT_PLACEMENT || editorView.contacts.anyLocked() ? "contacts" : "hands-feet";
      case WEAPON -> "weapon";
      case BATTLE -> "character-library";
      case DISPLAY -> "compare";
      case LIVE_GAME -> "live-game";
      case IMPORTED -> "imported-character-authoring";
      case DIAGNOSTICS, PACKAGE -> "technical";
      case POSE -> editorView.clip != null ? "timeline" : "rotate-joints";
    };
  }

  String friendlyClipName() {
    if(editorView.clip == null) {
      return "";
    }
    if(editorView.clip.isBattle() && editorView.clip.additionId != null && !editorView.clip.additionId.isBlank()) {
      // reliable metadata first: the clip's own addition id (albert_harpoon -> Harpoon); the id stays in the Advanced details
      String id = editorView.clip.additionId;
      final String prefix = editorView.clip.character + "_";
      if(id.startsWith(prefix) && id.length() > prefix.length()) {
        id = id.substring(prefix.length());
      }
      final String words = id.replace('_', ' ').replace('-', ' ').trim();
      if(!words.isEmpty()) {
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
      }
    }
    String base = editorView.clipFile != null ? editorView.clipFile.getFileName().toString() : "";
    for(final String suffix : new String[] {".json", ".anim", ".production", ".working"}) {
      while(base.endsWith(suffix)) {
        base = base.substring(0, base.length() - suffix.length());
      }
    }
    final java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([A-Za-z][A-Za-z\\- ]*?)-(\\d+)$").matcher(base);
    if(editorView.clip.isBattle() && m.matches()) {
      final String words = m.group(1).replace('-', ' ').trim();
      return Character.toUpperCase(words.charAt(0)) + words.substring(1) + " (slot " + m.group(2) + ")";
    }
    if(!editorView.clip.isBattle() && editorView.clip.slot >= 0) {
      return "Field animation (slot " + editorView.clip.slot + (editorView.clip.cut >= 0 ? ", cut " + editorView.clip.cut : "") + ")";
    }
    return editorView.clip.isBattle() ? "Battle animation" + (editorView.clip.slot >= 0 ? " (slot " + editorView.clip.slot + ")" : "") : "Animation";
  }

  ReplaySupport replaySupport() {
    return ReplaySupport.of(editorView.rig, editorView.clip, editorView.weapon);
  }

  void updateCapabilityState() {
    final ReplaySupport rs = this.replaySupport();
    final boolean nonAdv = editorView.mode != ExperienceMode.ADVANCED;
    final boolean battle = editorView.clip != null && editorView.clip.isBattle();
    editorView.modeNodes.putIfAbsent("pose.floorLock", editorView.groundBox);
    PoseStudioView.showNode(editorView.groundBox, !(nonAdv && battle));
    final boolean rootBlocked = nonAdv && battle && !editorView.rig.imported && !rs.root() && editorView.selected != PoseStudioView.WEAPON;
    for(int k = 0; k < 3; k++) {
      if(editorView.moveSliders[k] != null) {
        editorView.moveSliders[k].setDisable(rootBlocked);
      }
      if(editorView.moveSpinners[k] != null) {
        editorView.moveSpinners[k].setDisable(rootBlocked);
      }
    }
    final String correctionProblem = editorView.clip == null || !rs.joints() ? null : ReplaySupport.correctionProblem(editorView.rig, editorView.clip, editorView.weapon);
    final String replayMessage = correctionProblem == null ? rs.note() : "Game correction export and live preview are unavailable. " + correctionProblem;
    editorView.replayNote.setText(replayMessage);
    PoseStudioView.showNode(editorView.replayNote, editorView.clip != null && !replayMessage.isEmpty());
    this.updateGuidePanel();
  }

  /** The Weapon entry of the Beginner body-part list only when the game can replay weapon corrections for the loaded animation. */
  private void refreshPartsList() {
    final boolean want = editorView.weapon != null && (editorView.clip == null || this.replaySupport().weapon());
    final int wi = editorView.partJoints.indexOf(PoseStudioView.WEAPON);
    editorView.partsSync = true;
    try {
      if(want && wi < 0) {
        editorView.partsList.getItems().add("Weapon");
        editorView.partJoints.add(PoseStudioView.WEAPON);
      } else if(!want && wi >= 0) {
        editorView.partsList.getItems().remove(wi);
        editorView.partJoints.remove(wi);
      }
    } finally {
      editorView.partsSync = false;
    }
  }

  void buildGuidePanel() {
    for(final Label l : java.util.List.of(editorView.guideHint, editorView.guideTitle, editorView.guideDesc, editorView.guideSteps, editorView.guideScope, editorView.replayNote)) {
      l.setWrapText(true);
      l.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    }
    editorView.guideTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
    editorView.guideDesc.setStyle("-fx-text-fill: #3d4a5a;");
    editorView.guideSteps.setStyle("-fx-font-size: 12px;");
    editorView.guideScope.setStyle("-fx-text-fill: #9a1fb4; -fx-font-size: 12px;");
    editorView.replayNote.setStyle("-fx-text-fill: #8a4b00; -fx-font-weight: bold; -fx-font-size: 12px;");
    editorView.guideHint.setText("Not sure where to start? Open \"What do you want to fix?\" in the top bar.");
    editorView.guideHint.setTooltip(PoseStudioView.tip("Pick a common job there and the editor selects the right tools and shows what will change."));
    editorView.replayNote.setTooltip(PoseStudioView.tip("What the game can and cannot replay for the loaded character and animation. Editing and previewing still work."));
    editorView.btnGuideClose.setTooltip(PoseStudioView.tip("Hide this guide. Nothing is changed or undone."));
    editorView.btnGuideClose.setOnAction(e -> {
      editorView.activeTask = null;
      this.updateGuidePanel();
    });
    editorView.guideScope.textProperty().bind(editorView.scopeEffectLabel.textProperty());
    editorView.guideBox.setPadding(new Insets(8));
    editorView.guideBox.setStyle("-fx-background-color: #eaf3ff; -fx-border-color: #b7cfe8; -fx-border-radius: 3;");
    editorView.guideBox.getChildren().addAll(editorView.replayNote, editorView.guideHint, editorView.guideTitle, editorView.guideDesc, editorView.guideSteps, editorView.guideScope, editorView.btnGuideClose);
    editorView.modeNodes.put("guide.panel", editorView.guideBox);
    editorView.modeNodes.put("guide.title", editorView.guideTitle);
    editorView.modeNodes.put("guide.steps", editorView.guideSteps);
    editorView.modeNodes.put("guide.hint", editorView.guideHint);
    editorView.modeNodes.put("guide.replayNote", editorView.replayNote);
    PoseStudioView.showNode(editorView.replayNote, false);
    this.updateGuidePanel();
  }

  void updateGuidePanel() {
    final boolean active = editorView.activeTask != null;
    PoseStudioView.showNode(editorView.guideHint, !active && editorView.mode == ExperienceMode.BEGINNER);
    PoseStudioView.showNode(editorView.guideTitle, active);
    PoseStudioView.showNode(editorView.guideDesc, active);
    PoseStudioView.showNode(editorView.guideSteps, active);
    PoseStudioView.showNode(editorView.guideScope, active && editorView.scopeEffectLabel.isVisible());
    PoseStudioView.showNode(editorView.btnGuideClose, active);
    PoseStudioView.showNode(editorView.guideBox, active || (editorView.selectedInspectorTab() != PoseStudioView.InspectorTab.DIAGNOSTICS
      && (editorView.guideHint.isVisible() || editorView.replayNote.isVisible())));
  }

  PoseStudioView.GuidedTask activeGuidedTask() {
    return editorView.activeTask;
  }

  /** Wraps every instructional or status label that sits directly in a vertical box, so long text breaks onto lines instead of being cut off. */
  static void wrapLabels(final javafx.scene.Parent p) {
    for(final javafx.scene.Node n : p.getChildrenUnmodifiable()) {
      if(n instanceof Label l && p instanceof VBox) {
        l.setWrapText(true);
        l.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
      }
      if(n instanceof javafx.scene.Parent c) {
        StudioEditorExperience.wrapLabels(c);
      }
    }
  }

  String editingFingerprint() {
    final StringBuilder sb = new StringBuilder();
    sb.append(java.util.Arrays.deepToString(editorView.pose.euler)).append(java.util.Arrays.toString(editorView.pose.rootOffset)).append(java.util.Arrays.toString(editorView.pose.weaponPos)).append(java.util.Arrays.toString(editorView.pose.weaponEuler)).append(editorView.pose.ground).append('\n');
    for(final var k : editorView.correctionLayer.keyframes) {
      sb.append(k.keyPos).append(java.util.Arrays.toString(k.activeJoints)).append(k.hasRootOffset).append(k.hasWeaponPos).append(k.hasWeaponRot).append(k.weaponAttachMode)
        .append(java.util.Arrays.deepToString(k.pose.euler)).append(java.util.Arrays.toString(k.pose.rootOffset)).append(java.util.Arrays.toString(k.pose.weaponPos)).append(java.util.Arrays.toString(k.handRelPos)).append('\n');
    }
    final StudioCorrectionLayer l = editorView.correctionLayer;
    sb.append(l.blendInStart).append(l.blendInEnd).append(l.blendOutStart).append(l.blendOutEnd).append(l.strength).append(l.easing).append(l.holdPose).append(l.blendRangeEnabled).append('\n');
    sb.append(editorView.selectedKeys).append(editorView.playheadKeyPos).append(editorView.scopeBox.getValue()).append(editorView.regionBox.getValue()).append(editorView.weaponModeBox.getValue()).append(editorView.previewMode).append(editorView.ikMode).append(editorView.selected).append('\n');
    sb.append(editorView.limits.isSelected()).append(editorView.mirror.isSelected()).append(editorView.autoKeyBox.isSelected()).append(editorView.groundBox.isSelected()).append(editorView.nativeGhostBox.isSelected()).append(editorView.loopBox.isSelected()).append(editorView.timelineTrack.zoom().getValue()).append('\n');
    sb.append(editorView.contactEdits.contactsFingerprint()).append('\n');
    sb.append(editorView.weaponConstraint.mode).append(editorView.weaponConstraint.primary.locked).append(editorView.weaponConstraint.secondary.locked).append(editorView.weaponConstraint.primary.maintainOrientation).append('\n');
    sb.append(editorView.undo.size()).append('/').append(editorView.redo.size()).append('/').append(editorView.unsavedFrameEdits);
    return sb.toString();
  }

  java.util.List<String> visibleTabTitles() {
    final java.util.List<String> out = new java.util.ArrayList<>();
    for(final Tab t : editorView.inspectorTabs.getTabs()) {
      out.add(t.getText());
    }
    return out;
  }

  String labelOf(final String name) {
    editorView.modeNodes.putIfAbsent("timeline.insertKey", editorView.btnInsertKey);
    editorView.modeNodes.putIfAbsent("quick.fk", editorView.btnModeFk);
    editorView.modeNodes.putIfAbsent("quick.ik", editorView.btnModeIk);
    editorView.modeNodes.putIfAbsent("timeline.showOriginal", editorView.btnModeNative);
    final javafx.scene.Node n = editorView.modeNodes.get(name);
    if(n instanceof javafx.scene.control.Labeled lab) {
      return lab.getText();
    }
    return null;
  }

  String timeLabelText() {
    return editorView.timeLabel.getText();
  }

  boolean wrapsText(final String name) {
    return editorView.modeNodes.get(name) instanceof Label l && l.isWrapText();
  }

  java.util.List<String> unwrappedInspectorLabels() {
    final java.util.List<String> out = new java.util.ArrayList<>();
    for(final Tab t : editorView.inspectorTabList.values()) {
      if(t.getContent() instanceof ScrollPane sp && sp.getContent() instanceof javafx.scene.Parent p) {
        StudioEditorExperience.collectUnwrapped(p, out);
      }
    }
    return out;
  }

  private static void collectUnwrapped(final javafx.scene.Parent p, final java.util.List<String> out) {
    for(final javafx.scene.Node n : p.getChildrenUnmodifiable()) {
      if(n instanceof Label l && p instanceof VBox && !l.isWrapText()) {
        out.add(l.getText());
      }
      if(n instanceof javafx.scene.Parent c) {
        StudioEditorExperience.collectUnwrapped(c, out);
      }
    }
  }

  String labelOfText(final String name) {
    return editorView.modeNodes.get(name) instanceof Label l ? l.getText() : "";
  }

  String statusText() {
    return editorView.status.getText();
  }

  java.util.List<String> partsListItems() {
    return new java.util.ArrayList<>(editorView.partsList.getItems());
  }

  void closeGuideForTest() {
    editorView.btnGuideClose.fire();
  }

  void selectInspectorTabForTest(final int index) {
    editorView.selectInspectorTab(PoseStudioView.InspectorTab.values()[index]);
  }

  StudioCorrectionLayer.Scope currentScope() {
    return editorView.scopeBox.getValue();
  }

  void setTimelineMoreOptions(final boolean on) {
    editorView.btnTimelineMore.setSelected(on);
    this.applyExperienceMode();
  }

  /** While the Package tab is on screen, re-reads what a running game has drawn: a first draw, a replacement or an exit. */
  void pollGameStatus(final long now) {
    if(editorView.packagePanel == null || now - editorView.lastGameStatusCheck < 2_000_000_000L) {
      return;
    }
    editorView.lastGameStatusCheck = now;
    final var selected = editorView.inspectorTabs.getSelectionModel().getSelectedItem();
    final Window window = editorView.documentWindow();
    if(!editorView.windowLayout.isRightCollapsed() && selected != null && selected.getUserData() == PoseStudioView.InspectorTab.PACKAGE
        && window != null && window.isShowing() && !(window instanceof javafx.stage.Stage stage && stage.isIconified())) {
      editorView.packagePanel.poll();
    }
  }
}
