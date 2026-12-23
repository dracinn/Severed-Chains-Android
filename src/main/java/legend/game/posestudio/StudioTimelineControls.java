package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;

/** Builds the playback and correction controls and binds them to the timeline. */
final class StudioTimelineControls {
  private final PoseStudioView editorView;
  private final Label savedBlendHint = new Label("This project keeps its saved blending for game export. Switch to Intermediate to preview or adjust it.");

  StudioTimelineControls(final PoseStudioView editorView) {
    this.editorView = editorView;
  }

  /** True while the keyboard focus is in a control that uses these keys itself (text fields, spinners, drop-downs, sliders, the joint tree). */
  private static boolean focusInEditor(final javafx.scene.input.KeyEvent e) {
    return e.getTarget() instanceof TextInputControl || e.getTarget() instanceof javafx.scene.control.ComboBoxBase<?>
      || e.getTarget() instanceof Spinner<?> || e.getTarget() instanceof Slider || e.getTarget() instanceof TreeView<?>;
  }

  boolean handleTimelineShortcut(final javafx.scene.input.KeyEvent e) {
    if(StudioTimelineControls.focusInEditor(e)) {
      return false;
    }
    final KeyCode c = e.getCode();
    if(e.isControlDown() && !e.isAltDown()) {
      switch(c) {
        case A -> { editorView.correctionKeys.selectAllKeys(); return true; }
        case C -> { editorView.correctionKeys.copySelectedKeys(); return true; }
        case V -> { editorView.correctionKeys.pasteKeys(); return true; }
        case D -> { editorView.correctionKeys.duplicateCorrectiveKeyDialog(); return true; }
        case I -> { editorView.correctionKeys.importPoseDialog(); return true; }
        case LEFT -> { this.stepCorrectiveKey(-1); return true; }
        case RIGHT -> { this.stepCorrectiveKey(1); return true; }
        default -> { return false; }
      }
    }
    if(e.isAltDown() && !e.isControlDown() && (c == KeyCode.LEFT || c == KeyCode.RIGHT)) {
      editorView.correctionKeys.moveSelectedKeys((c == KeyCode.LEFT ? -1f : 1f) * (e.isShiftDown() ? 1f : 0.5f));
      return true;
    }
    if(e.isControlDown() || e.isAltDown()) {
      return false;
    }
    switch(c) {
      case DELETE, BACK_SPACE -> { editorView.correctionKeys.deleteSelectedKeys(); return true; }
      case ESCAPE -> { editorView.correctionKeys.clearKeySelection(); return true; }
      case LEFT -> { this.setPlaying(false); this.stepFrame(-1); return true; }
      case RIGHT -> { this.setPlaying(false); this.stepFrame(1); return true; }
      case HOME -> { this.setPlaying(false); editorView.drafts.setPlayheadKeyPos(this.rangeStart()); return true; }
      case END -> { this.setPlaying(false); editorView.drafts.setPlayheadKeyPos(this.rangeEnd()); return true; }
      case PLUS, ADD, EQUALS -> { editorView.timelineTrack.zoom().setValue(Math.min(editorView.timelineTrack.zoom().getMax(), editorView.timelineTrack.zoom().getValue() * 1.25)); return true; }
      case MINUS, SUBTRACT -> { editorView.timelineTrack.zoom().setValue(Math.max(editorView.timelineTrack.zoom().getMin(), editorView.timelineTrack.zoom().getValue() * 0.8)); return true; }
      case DIGIT0, NUMPAD0, F -> { this.zoomToSelectionOrFit(); return true; }
      default -> { return false; }
    }
  }

  void stepCorrectiveKey(final int dir) {
    if(editorView.clip == null || editorView.correctionLayer.keyframes.isEmpty()) {
      return;
    }
    editorView.correctionLayer.sort();
    StudioCorrectionLayer.CorrectiveKeyframe pick = null;
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : editorView.correctionLayer.keyframes) {
      if(dir > 0 && kf.keyPos > editorView.playheadKeyPos + StudioKeyOps.COLLISION) {
        pick = kf;
        break;
      }
      if(dir < 0 && kf.keyPos < editorView.playheadKeyPos - StudioKeyOps.COLLISION) {
        pick = kf;
      }
    }
    if(pick != null) {
      this.setPlaying(false);
      editorView.drafts.setPlayheadKeyPos(pick.keyPos);
    }
  }

  StudioWindowLayout.Timeline buildTimelinePanel() {
    editorView.btnFirst.setTooltip(PoseStudioView.tip("Stop and return to the start of the playback range"));
    editorView.btnFirst.setOnAction(e -> { this.setPlaying(false); editorView.drafts.setPlayheadKeyPos(this.rangeStart()); });
    editorView.btnPrevKey.setTooltip(PoseStudioView.tip("Previous native keyframe"));
    editorView.btnPrevKey.setOnAction(e -> { this.setPlaying(false); this.stepKeyframe(-1); });
    editorView.btnPrevFrame.setTooltip(PoseStudioView.tip("Previous frame (1 native playback tick)"));
    editorView.btnPrevFrame.setOnAction(e -> { this.setPlaying(false); this.stepFrame(-1); });
    editorView.btnPlay.setPrefWidth(64);
    editorView.btnPlay.setTooltip(PoseStudioView.tip("Play or pause animation (Space)"));
    editorView.btnPlay.setOnAction(e -> this.setPlaying(!editorView.playing));
    editorView.btnNextFrame.setTooltip(PoseStudioView.tip("Next frame (1 native playback tick)"));
    editorView.btnNextFrame.setOnAction(e -> { this.setPlaying(false); this.stepFrame(1); });
    editorView.btnNextKey.setTooltip(PoseStudioView.tip("Next native keyframe"));
    editorView.btnNextKey.setOnAction(e -> { this.setPlaying(false); this.stepKeyframe(1); });
    editorView.btnLast.setTooltip(PoseStudioView.tip("Jump to end of playback range"));
    editorView.btnLast.setOnAction(e -> {
      if(editorView.clip != null) {
        this.setPlaying(false);
        editorView.drafts.setPlayheadKeyPos(this.rangeEnd());
      }
    });
    editorView.speedBox.getItems().addAll("0.25x", "0.5x", "1x", "2x");
    editorView.speedBox.setValue("1x");
    editorView.speedBox.setOnAction(e -> {
      final String v = editorView.speedBox.getValue();
      if(v != null && v.endsWith("x")) {
        editorView.playbackSpeed = Double.parseDouble(v.substring(0, v.length() - 1));
      }
    });

    editorView.rangeStartSpin.setPrefWidth(62);
    editorView.rangeEndSpin.setPrefWidth(62);
    editorView.rangeStartSpin.setTooltip(PoseStudioView.tip("Playback range start keyframe"));
    editorView.rangeEndSpin.setTooltip(PoseStudioView.tip("Playback range end keyframe"));
    editorView.rangeStartSpin.valueProperty().addListener((o, a, b) -> {
      if(b != null && editorView.rangeEndSpin.getValue() != null && b > editorView.rangeEndSpin.getValue()) {
        editorView.rangeEndSpin.getValueFactory().setValue(b);
      }
      editorView.timelineTrack.redraw();
    });
    editorView.rangeEndSpin.valueProperty().addListener((o, a, b) -> {
      if(b != null && editorView.rangeStartSpin.getValue() != null && b < editorView.rangeStartSpin.getValue()) {
        editorView.rangeStartSpin.getValueFactory().setValue(b);
      }
      editorView.timelineTrack.redraw();
    });

    editorView.timelineTrack.configureZoom();

    editorView.timeLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #e6edf3;");
    editorView.provenanceLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #9aa5b4;");
    editorView.unsavedLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #ff9a2e;");
    editorView.btnLoadAnim.setOnAction(e -> editorView.documents.chooseAndLoadClip());
    editorView.btnSaveAnim.setTooltip(PoseStudioView.tip("Save the project to the file it was loaded from or last saved to (Ctrl+S). Use Save As the first time."));
    editorView.btnSaveAnim.setOnAction(e -> editorView.documents.saveProject());
    editorView.btnLoadProject.setTooltip(PoseStudioView.tip("Load Animation Project (*.animproj.json)"));
    editorView.btnLoadProject.setOnAction(e -> editorView.projectDialogs.chooseAndLoadProject());
    editorView.btnExportCorr.setText("Export Correction...");
    editorView.btnExportCorr.setTooltip(PoseStudioView.tip("Export the corrective keys as an Animation Correction (*.animcorr.json): choose the destination, existing files are never overwritten without confirmation"));
    editorView.btnExportCorr.setOnAction(e -> editorView.projectDialogs.exportCorrectionFile());
    editorView.btnSaveAs.setTooltip(PoseStudioView.tip("Save the project to a new file and continue working in it (Ctrl+Shift+S)."));
    editorView.btnSaveAs.setOnAction(e -> editorView.documents.saveProjectAs());
    editorView.btnResetNative.setText("Clear All Keys");
    editorView.btnResetNative.setTooltip(PoseStudioView.tip("Delete every corrective key. The loaded baseline (Native or Production) stays loaded and is what you see afterwards; it does not switch to Native"));
    editorView.btnResetNative.setOnAction(e -> editorView.documents.confirmResetToNative());

    editorView.weaponModeBox.getItems().setAll(StudioCorrectionLayer.WeaponAttachMode.values());
    editorView.weaponModeBox.setValue(StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE);
    editorView.weaponModeBox.setTooltip(PoseStudioView.tip("Weapon attachment mode for corrective keyframes"));
    editorView.weaponModeBox.setOnAction(e -> {
      if(editorView.weaponModeBox.getValue() == StudioCorrectionLayer.WeaponAttachMode.HAND_RELATIVE) {
        editorView.correctionKeys.captureActiveHandRelative();
      }
    });

    final HBox fileGroup = new HBox(4, editorView.btnLoadAnim, editorView.btnLoadProject, editorView.btnSaveAnim, editorView.btnSaveAs, editorView.btnExportCorr);
    fileGroup.setAlignment(Pos.CENTER_LEFT);
    // Phase 9.1: the secondary playback controls live in their own row (always shown in Advanced, behind 'More timeline options' in Intermediate, hidden in Beginner)
    final FlowPane moreRow = new FlowPane(6, 4,
      new Label("Speed:"), editorView.speedBox,
      new Label("Range:"), editorView.rangeStartSpin, new Label("-"), editorView.rangeEndSpin,
      new Label("Zoom:"), editorView.timelineTrack.zoom(), editorView.holdPoseBox,
      new Label("Weapon mode"), editorView.weaponModeBox, editorView.btnResetNative
    );
    moreRow.setAlignment(Pos.CENTER_LEFT);
    editorView.btnTimelineMore.setAccessibleText("More timeline options");
    editorView.btnTimelineMore.setStyle("-fx-font-weight: bold;");
    editorView.btnTimelineMore.textProperty().bind(javafx.beans.binding.Bindings.when(editorView.btnTimelineMore.selectedProperty())
      .then("▾ More timeline options").otherwise("▸ More timeline options"));
    editorView.btnTimelineMore.setTooltip(PoseStudioView.tip("Show speed, playback range, zoom and advanced key controls."));
    editorView.btnTimelineMore.setOnAction(e -> editorView.experience.applyExperienceMode());
    editorView.modeNodes.put("timeline.loadProject", editorView.btnLoadProject);
    editorView.experience.tag(editorView.btnSaveAs, ExperienceMode.BEGINNER, "timeline.saveAs");
    editorView.modeNodes.put("timeline.export", editorView.btnExportCorr);
    editorView.modeNodes.put("timeline.saveProject", editorView.btnSaveAnim);
    editorView.experience.rule("timeline.more", editorView.btnTimelineMore, () -> editorView.mode == ExperienceMode.INTERMEDIATE);
    editorView.experience.rule("timeline.moreRow", moreRow, () -> editorView.mode == ExperienceMode.ADVANCED || (editorView.mode == ExperienceMode.INTERMEDIATE && editorView.btnTimelineMore.isSelected()));

    // M2 editing & preview mode row
    editorView.btnInsertKey.setTooltip(PoseStudioView.tip("Insert or update a corrective keyframe at the playhead (K)"));
    editorView.btnInsertKey.setOnAction(e -> editorView.correctionKeys.insertOrUpdateCorrectiveKey());
    editorView.btnDeleteKey.setTooltip(PoseStudioView.tip("Delete the selected corrective keys (or the key at the playhead when none is selected) (Delete)"));
    editorView.btnDeleteKey.setOnAction(e -> editorView.correctionKeys.deleteSelectedKeys());
    editorView.btnCopyKey.setTooltip(PoseStudioView.tip("Copy the selected corrective keys (or the key at the playhead) (Ctrl+C)"));
    editorView.btnCopyKey.setOnAction(e -> editorView.correctionKeys.copySelectedKeys());
    editorView.btnPasteKey.setTooltip(PoseStudioView.tip("Paste the copied keys with the earliest on the playhead; refuses when a key is already there (Ctrl+V)"));
    editorView.btnPasteKey.setOnAction(e -> editorView.correctionKeys.pasteKeys());
    editorView.btnDupKey.setTooltip(PoseStudioView.tip("Duplicate the selected keys shifted by an offset (Ctrl+D)"));
    editorView.btnDupKey.setOnAction(e -> editorView.correctionKeys.duplicateCorrectiveKeyDialog());
    editorView.btnMoveKeys.setTooltip(PoseStudioView.tip("Move the selected keys by an offset, keeping their spacing (Alt+Left / Alt+Right nudge by half a key, Shift+Alt by a key)"));
    editorView.btnMoveKeys.setOnAction(e -> editorView.correctionKeys.moveKeysDialog());
    editorView.btnImportPose.setTooltip(PoseStudioView.tip("Import a saved *.pose.json as a corrective key at the playhead, limited to the selected Scope (Ctrl+I)"));
    editorView.btnImportPose.setOnAction(e -> editorView.correctionKeys.importPoseDialog());
    editorView.btnAdjust.setOnAction(e -> editorView.correctionKeys.adjustDialog());
    editorView.noticeLabel.setVisible(false);
    editorView.noticeLabel.setManaged(false);
    editorView.noticeLabel.setWrapText(true);
    editorView.noticeLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    editorView.provenanceLabel.setWrapText(true);
    editorView.provenanceLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    editorView.unsavedLabel.setWrapText(true);
    editorView.btnReturnToDraft.setTooltip(PoseStudioView.tip("Jump back to the exact fractional playhead position of the retained frame draft and restore its editable pose."));
    editorView.btnReturnToDraft.setOnAction(e -> editorView.drafts.returnToRetainedDraft());
    editorView.btnDiscardDraft.setTooltip(PoseStudioView.tip("Discard the unsaved frame draft and return to the loaded animation pose."));
    editorView.btnDiscardDraft.setOnAction(e -> editorView.drafts.discardFrameDraft());
    editorView.draftBar.setAlignment(Pos.CENTER_LEFT);
    editorView.draftBar.getChildren().setAll(editorView.unsavedLabel, editorView.btnReturnToDraft, editorView.btnDiscardDraft);
    editorView.draftBar.managedProperty().bind(editorView.unsavedLabel.textProperty().isNotEmpty());
    editorView.draftBar.visibleProperty().bind(editorView.draftBar.managedProperty());
    PoseStudioView.showNode(editorView.btnReturnToDraft, false);
    PoseStudioView.showNode(editorView.btnDiscardDraft, false);
    editorView.noticeTimer.setOnFinished(e -> { editorView.noticeLabel.setVisible(false); editorView.noticeLabel.setManaged(false); });
    editorView.selectionLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #e879f9;");
    editorView.selectionLabel.setTooltip(PoseStudioView.tip("How many of your own (corrective) keys are selected. Click a key to select it, Ctrl+click to add or remove one, Shift+click to select everything in between. The cyan line is the playhead, not a selection."));
    editorView.btnResetFrame.setText("Clear Frame Key");
    editorView.btnResetFrame.setTooltip(PoseStudioView.tip("Delete the corrective key at the playhead (and discard unkeyed edits). The frame returns to the loaded baseline (Native or Production), not to Native"));
    editorView.btnResetFrame.setOnAction(e -> editorView.drafts.resetFrameToNative());
    editorView.btnBakeGrips.setTooltip(PoseStudioView.tip("Bake two-handed weapon grip constraints across the playback range into standard corrective keyframes"));
    editorView.btnBakeGrips.setOnAction(e -> {
      if(editorView.clip == null || !editorView.weaponConstraint.isTwoHandedActive()) {
        editorView.say("Enable a Two-Hand Grip mode with a loaded animation before baking");
        return;
      }
      final int s = this.rangeStart();
      final int end = this.rangeEnd();
      final int count = Math.max(1, end - s + 1);
      final Alert confirm = PoseStudioView.mkAlert(Alert.AlertType.CONFIRMATION,
        String.format("Bake two-handed grip constraints across keys %d..%d (%d corrective keyframes)?", s, end, count),
        ButtonType.OK, ButtonType.CANCEL);
      confirm.setHeaderText("Bake Grip Constraints to Range");
      confirm.showAndWait().ifPresent(r -> {
        if(r == ButtonType.OK) {
          editorView.poseEdits.bakeGripConstraints(s, end, 1.0f);
        }
      });
    });
    editorView.autoKeyBox.setSelected(StudioDraftWorkflow.autoKeyPreference());
    editorView.autoKeyBox.setTooltip(PoseStudioView.tip("On: every pose change you make while paused is saved as a correction at this frame (Undo reverses it). Playing, scrubbing, preview, blending and camera changes record nothing.\nOff: press K to keep a change."));
    editorView.autoKeyBox.textProperty().bind(javafx.beans.binding.Bindings.when(editorView.autoKeyBox.selectedProperty()).then("Auto Key ● recording").otherwise("Auto Key off"));
    editorView.autoKeyBox.setAccessibleText("Auto Key: record pose changes as corrections automatically");
    editorView.autoKeyBox.setOnAction(e -> {
      editorView.autoKeyBox.setStyle(StudioDraftWorkflow.autoKeyStyle(editorView.autoKeyBox.isSelected()));
      StudioDraftWorkflow.saveAutoKeyPreference(editorView.autoKeyBox.isSelected());
      editorView.say(editorView.autoKeyBox.isSelected() ? "Auto Key on: pose changes are recorded as corrections." : "Auto Key off: press K to keep a pose change.");
    });

    editorView.scopeBox.getItems().setAll(StudioCorrectionLayer.Scope.values());
    editorView.scopeBox.setValue(StudioCorrectionLayer.Scope.SELECTED_JOINTS);
    editorView.scopeBox.setTooltip(PoseStudioView.tip("Which joints or weapon channels are captured in corrective keyframes"));
    editorView.regionBox.getItems().setAll(BodyRegion.values());
    editorView.regionBox.setValue(BodyRegion.LEFT_ARM);
    editorView.regionBox.setTooltip(PoseStudioView.tip("Body region used when Scope is 'Selected body region'"));
    editorView.scopeBox.valueProperty().addListener((o, a, b) -> editorView.experience.updateScopeEffect());
    editorView.regionBox.valueProperty().addListener((o, a, b) -> editorView.experience.updateScopeEffect());

    editorView.btnModeNative.setToggleGroup(editorView.previewGroup);
    editorView.btnModeCorrected.setToggleGroup(editorView.previewGroup);
    editorView.btnModeBlended.setToggleGroup(editorView.previewGroup);
    editorView.correctionKeys.selectPreviewMode(editorView.previewMode);
    editorView.btnModeNative.setOnAction(e -> editorView.correctionKeys.setPreviewMode(PoseStudioView.PreviewMode.NATIVE));
    editorView.btnModeCorrected.setOnAction(e -> editorView.correctionKeys.setPreviewMode(PoseStudioView.PreviewMode.CORRECTED));
    editorView.btnModeBlended.setOnAction(e -> editorView.correctionKeys.setPreviewMode(PoseStudioView.PreviewMode.BLENDED));
    editorView.experience.tag(editorView.btnModeBlended, ExperienceMode.INTERMEDIATE, "timeline.showBlended");
    editorView.experience.tag(editorView.btnModeCorrected, ExperienceMode.BEGINNER, "timeline.showEdits");
    editorView.btnModeNative.setText("Baseline only");
    editorView.btnModeNative.setTooltip(PoseStudioView.tip("Show the loaded baseline pose (Native or Production) with your corrective keys hidden. This is NOT the Native/Production baseline selector (Battle tab)"));
    editorView.btnModeCorrected.setTooltip(PoseStudioView.tip("Show the baseline with corrective keys applied at full strength"));
    editorView.btnModeBlended.setTooltip(PoseStudioView.tip("Show the baseline with corrective keys applied through the blend range and strength"));
    editorView.nativeGhostBox.setText("Baseline Ghost");
    editorView.nativeGhostBox.setTooltip(PoseStudioView.tip("Show semi-transparent skeleton overlay of the loaded baseline pose (Native or Production), without your corrections"));
    editorView.nativeGhostBox.setOnAction(e -> editorView.viewport.updateOverlay());

    final javafx.scene.control.MenuButton keysMenu = editorView.correctionKeys.buildKeysMenuButton();
    final Label scopeLabel = new Label("Scope:");
    // Preview choice and correction authoring share one row; both stay visible without scrolling.
    for(final ToggleButton choice : new ToggleButton[] {editorView.btnModeNative, editorView.btnModeCorrected, editorView.btnModeBlended}) {
      choice.getStyleClass().add("preview-choice");
    }
    final Label previewLabel = StudioTimelineControls.timelineLabel("Preview", editorView.btnModeNative);
    previewLabel.setTooltip(PoseStudioView.tip("Only changes what you look at here. It never changes your corrections or what is exported."));
    final HBox previewGroupBox = new HBox(2, previewLabel, editorView.btnModeNative, editorView.btnModeCorrected, editorView.btnModeBlended);
    previewGroupBox.setAlignment(Pos.CENTER_LEFT);
    HBox.setMargin(previewLabel, new Insets(0, 4, 0, 0));
    final HBox scopeGroup = new HBox(4, scopeLabel, editorView.scopeBox, editorView.regionBox);
    scopeGroup.setAlignment(Pos.CENTER_LEFT);
    editorView.experience.tag(keysMenu, ExperienceMode.INTERMEDIATE, "timeline.keysMenu");
    editorView.experience.tag(editorView.selectionLabel, ExperienceMode.INTERMEDIATE, "timeline.selection");
    editorView.experience.tag(editorView.autoKeyBox, ExperienceMode.BEGINNER, "timeline.autoKey");   // on by default, so every level can see and turn it off
    editorView.experience.tag(scopeLabel, ExperienceMode.INTERMEDIATE, "timeline.scopeLabel");
    editorView.experience.tag(editorView.scopeBox, ExperienceMode.INTERMEDIATE, "timeline.scope");
    editorView.experience.tag(editorView.regionBox, ExperienceMode.INTERMEDIATE, "timeline.region");
    editorView.experience.tag(editorView.nativeGhostBox, ExperienceMode.INTERMEDIATE, "timeline.ghost");

    // M3 blending row
    editorView.blendRangeBox.setSelected(false);
    editorView.blendRangeBox.setTooltip(PoseStudioView.tip("Apply these fade ranges in the blended preview and in supported runtime exports. With the range off, strength applies across the clip."));
    editorView.blendRangeBox.setOnAction(e -> {
      if(editorView.syncingBlendControls) return;
      editorView.poseEdits.forceUndoPoint();
      editorView.correctionLayer.blendRangeEnabled = editorView.blendRangeBox.isSelected();
      editorView.drafts.applyPlayheadPose();
    });
    this.wireFadeSpinner(editorView.blendInStartSpin, v -> editorView.correctionLayer.blendInStart = v,
      "Key where the animation starts transitioning smoothly from the original pose into your corrections.");
    this.wireFadeSpinner(editorView.blendInEndSpin, v -> editorView.correctionLayer.blendInEnd = v,
      "Key where your corrections reach full strength.");
    this.wireFadeSpinner(editorView.blendOutStartSpin, v -> editorView.correctionLayer.blendOutStart = v,
      "Key where your corrections start transitioning smoothly back to the original pose.");
    this.wireFadeSpinner(editorView.blendOutEndSpin, v -> editorView.correctionLayer.blendOutEnd = v,
      "Key where the animation returns completely to the original pose.");
    editorView.strengthSlider.setPrefWidth(95);
    editorView.strengthSlider.valueProperty().addListener((o, a, b) -> {
      editorView.strengthLabel.setText(Math.round(b.doubleValue()) + "%");
      this.editBlendValue(b, v -> editorView.correctionLayer.strength = v / 100f);
    });
    editorView.easingBox.setTooltip(PoseStudioView.tip("How your correction fades in and out at the Blend In / Blend Out ranges: Linear is a steady ramp, Smoothstep eases in and out. It does not change how the animation moves between two of your keys."));
    editorView.holdPoseBox.setTooltip(PoseStudioView.tip("Hold each of your keys until the next one, then jump (no gradual change between your keys). Off = the pose changes smoothly from one key to the next."));
    editorView.strengthSlider.setTooltip(PoseStudioView.tip("Scales the correction in the blended preview and in supported runtime exports. At 0% only the baseline remains."));
    editorView.easingBox.getItems().setAll(StudioCorrectionLayer.Easing.values());
    editorView.easingBox.setValue(StudioCorrectionLayer.Easing.SMOOTHSTEP);
    editorView.easingBox.setOnAction(e -> {
      if(!editorView.syncingBlendControls && editorView.easingBox.getValue() != null) {
        editorView.poseEdits.forceUndoPoint();
        editorView.correctionLayer.easing = editorView.easingBox.getValue();
        editorView.drafts.applyPlayheadPose();
      }
    });
    editorView.holdPoseBox.setOnAction(e -> {
      if(editorView.syncingBlendControls) return;
      editorView.poseEdits.forceUndoPoint();
      editorView.correctionLayer.holdPose = editorView.holdPoseBox.isSelected();
      editorView.drafts.applyPlayheadPose();
    });

    editorView.blendRangeBox.setText("Apply fade to corrected keys");
    editorView.blendRangeBox.setTooltip(PoseStudioView.tip("Smoothly fade your corrected keys in and out using the fade range, strength and easing. These settings are saved into exported game corrections."));
    final FlowPane correctionControls = new FlowPane(6, 4, editorView.blendRangeBox,
      StudioTimelineControls.timelineLabel("Strength", editorView.strengthSlider), editorView.strengthSlider, editorView.strengthLabel,
      StudioTimelineControls.timelineLabel("Easing", editorView.easingBox), editorView.easingBox,
      new HBox(4, StudioTimelineControls.timelineLabel("Fade-in start", editorView.blendInStartSpin), editorView.blendInStartSpin),
      new HBox(4, StudioTimelineControls.timelineLabel("Fade-in end", editorView.blendInEndSpin), editorView.blendInEndSpin),
      new HBox(4, StudioTimelineControls.timelineLabel("Fade-out start", editorView.blendOutStartSpin), editorView.blendOutStartSpin),
      new HBox(4, StudioTimelineControls.timelineLabel("Fade-out end", editorView.blendOutEndSpin), editorView.blendOutEndSpin));
    correctionControls.setAlignment(Pos.CENTER_LEFT);
    // The blending settings fold away; the level rule is on the wrapper and the user's open/closed choice on the row inside it.
    final Label blendHint = new Label("These settings do not show while Preview is not Blended. They are still saved in exported corrections.");
    blendHint.setWrapText(true);
    blendHint.setStyle("-fx-text-fill: #ffd166; -fx-font-size: 11px;");
    blendHint.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    blendHint.managedProperty().bind(editorView.btnModeBlended.selectedProperty().not());
    blendHint.visibleProperty().bind(blendHint.managedProperty());
    final VBox blendPanel = new VBox(2, blendHint, correctionControls);
    blendPanel.managedProperty().bind(editorView.btnTimelineBlend.selectedProperty());
    blendPanel.visibleProperty().bind(blendPanel.managedProperty());
    final VBox blendSection = new VBox(blendPanel);
    editorView.btnTimelineBlend.textProperty().bind(javafx.beans.binding.Bindings.when(editorView.btnTimelineBlend.selectedProperty())
      .then("▾ Blending").otherwise("▸ Blending"));
    editorView.btnTimelineBlend.setAccessibleText("Blending settings");
    editorView.btnTimelineBlend.setTooltip(PoseStudioView.tip("Show or hide strength, easing and the fade-in / fade-out range of your corrections."));
    editorView.btnTimelineBlend.setOnAction(e -> editorView.windowLayout.fitTimeline());
    editorView.experience.tag(blendSection, ExperienceMode.INTERMEDIATE, "timeline.blendRow");
    editorView.experience.tag(editorView.btnTimelineBlend, ExperienceMode.INTERMEDIATE, "timeline.blendToggle");

    editorView.inspector.buildTrackTree();
    editorView.trackTree.setPrefWidth(190);
    editorView.trackTree.setMinWidth(140);
    editorView.trackTree.setPrefHeight(96);
    editorView.trackTree.setShowRoot(false);
    editorView.trackTree.setStyle("-fx-control-inner-background: #181b20; -fx-text-fill: #d0d7de;");
    editorView.trackTree.expandedItemCountProperty().addListener((o, a, b) -> editorView.timelineTrack.redraw());

    editorView.timelineTrack.install();

    final HBox tracksArea = new HBox(4, editorView.trackTree, editorView.timelineTrack.content());
    HBox.setHgrow(editorView.timelineTrack.content(), Priority.ALWAYS);
    VBox.setVgrow(tracksArea, Priority.ALWAYS);

    final HBox playbackGroup = new HBox(4, editorView.btnPlay, editorView.btnFirst, editorView.btnPrevKey, editorView.btnPrevFrame, editorView.btnNextFrame, editorView.btnNextKey, editorView.btnLast, editorView.loopBox);
    playbackGroup.setAlignment(Pos.CENTER_LEFT);
    for(final ButtonBase b : new ButtonBase[] {editorView.btnFirst, editorView.btnPrevKey, editorView.btnPrevFrame, editorView.btnNextFrame, editorView.btnNextKey, editorView.btnLast}) {
      b.setAccessibleText(b.getTooltip().getText());
    }
    final FlowPane provRow = new FlowPane(6, 4, playbackGroup, StudioTimelineControls.timelineSeparator(), fileGroup, StudioTimelineControls.timelineSeparator(), editorView.timeLabel);
    provRow.setAlignment(Pos.CENTER_LEFT);
    final Label optionSeparator = StudioTimelineControls.timelineSeparator();
    editorView.experience.tag(optionSeparator, ExperienceMode.INTERMEDIATE, "timeline.optionSeparator");
    final FlowPane authorRow = new FlowPane(6, 4,
      previewGroupBox, editorView.nativeGhostBox, StudioTimelineControls.timelineSeparator(),
      editorView.btnInsertKey, editorView.btnDeleteKey, editorView.btnResetFrame, editorView.btnBakeGrips, keysMenu, editorView.selectionLabel, editorView.autoKeyBox, scopeGroup, optionSeparator,
      editorView.btnTimelineBlend, editorView.btnTimelineMore);
    authorRow.setAlignment(Pos.CENTER_LEFT);
    editorView.loopBox.setStyle("-fx-text-fill: #c8d1dc;");
    editorView.nativeGhostBox.setStyle("-fx-text-fill: #c8d1dc;");
    editorView.autoKeyBox.setStyle(StudioDraftWorkflow.autoKeyStyle(editorView.autoKeyBox.isSelected()));
    scopeLabel.setStyle("-fx-text-fill: #c8d1dc;");
    for(final FlowPane row : new FlowPane[] {moreRow, correctionControls}) {
      for(final var node : row.getChildren()) {
        if(node instanceof Label l) {
          l.setStyle("-fx-text-fill: #c8d1dc;");
        } else if(node instanceof CheckBox cb) {
          cb.setStyle("-fx-text-fill: #c8d1dc;");
        }
      }
    }

    editorView.guideLabel.setWrapText(true);
    editorView.guideLabel.setMaxWidth(900);
    editorView.guideLabel.setStyle("-fx-text-fill: #cfe8ff; -fx-font-size: 12px;");
    editorView.scopeEffectLabel.setWrapText(true);
    editorView.scopeEffectLabel.setMaxWidth(Double.MAX_VALUE);
    editorView.scopeEffectLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    editorView.scopeEffectLabel.setStyle("-fx-text-fill: #e879f9; -fx-font-size: 12px;");
    editorView.scopeEffectLabel.setTooltip(PoseStudioView.tip("What a key you save right now will change. It follows the Scope. Nothing outside this is touched."));
    editorView.guideLabel.setManaged(false);
    editorView.guideLabel.setVisible(false);
    editorView.experience.tag(editorView.trackTree, ExperienceMode.INTERMEDIATE, "timeline.tracks");
    editorView.experience.tag(editorView.provenanceLabel, ExperienceMode.ADVANCED, "timeline.provenance");
    editorView.experience.tag(editorView.btnBakeGrips, ExperienceMode.INTERMEDIATE, "timeline.bake");
    final VBox timelineBody = new VBox(4, blendSection, moreRow, editorView.scopeEffectLabel, tracksArea, editorView.provenanceLabel);
    final ScrollPane timelineBodyScroll = new ScrollPane(timelineBody);
    timelineBodyScroll.setFitToWidth(true);
    timelineBodyScroll.setFitToHeight(true);
    timelineBodyScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    timelineBodyScroll.setStyle("-fx-background: #1f2329; -fx-background-color: #1f2329;");
    VBox.setVgrow(timelineBodyScroll, Priority.ALWAYS);

    this.savedBlendHint.setWrapText(true);
    this.savedBlendHint.getStyleClass().add("timeline-saved-blend");
    this.savedBlendHint.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    editorView.modeNodes.put("timeline.savedBlend", this.savedBlendHint);
    PoseStudioView.showNode(this.savedBlendHint, false);
    final VBox timelinePrimary = new VBox(4, provRow, authorRow, this.savedBlendHint, editorView.draftBar, editorView.noticeLabel);
    timelinePrimary.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    final VBox box = new VBox(4, timelinePrimary, timelineBodyScroll);
    box.setPadding(new Insets(6, 10, 6, 10));
    box.setMinHeight(36);
    box.setStyle("-fx-background-color: #1f2329; -fx-border-color: #363c46; -fx-border-width: 1 0 0 0;");
    return new StudioWindowLayout.Timeline(box, timelinePrimary, timelineBody, timelineBodyScroll);
  }

  private static Label timelineSeparator() {
    final Label separator = new Label("│");
    separator.getStyleClass().add("timeline-separator");
    return separator;
  }

  private static Label timelineLabel(final String text, final javafx.scene.Node control) {
    final Label label = new Label(text);
    label.setLabelFor(control);
    label.setStyle("-fx-text-fill: #c8d1dc;");
    return label;
  }

  private void wireFadeSpinner(final Spinner<Double> sp, final java.util.function.Consumer<Float> setter, final String tooltipText) {
    sp.setPrefWidth(62);
    sp.setEditable(true);
    sp.setTooltip(PoseStudioView.tip(tooltipText));
    sp.valueProperty().addListener((o, a, b) -> {
      sp.getEditor().setStyle("");
      this.editBlendValue(b, setter);
    });
    sp.getEditor().textProperty().addListener((o, oldText, newText) -> {
      if(editorView.syncingBlendControls) {
        return;
      }
      final String trimmed = newText == null ? "" : newText.trim();
      final Double parsed = StudioTimelineControls.parseFadeDouble(trimmed);
      if(parsed != null) {
        sp.getEditor().setStyle("");
        if(sp.getValue() == null || Math.abs(sp.getValue() - parsed) > 1e-6) {
          sp.getValueFactory().setValue(parsed);
        }
      } else {
        sp.getEditor().setStyle("-fx-border-color: #d97706; -fx-border-width: 1.5; -fx-border-radius: 2;");
      }
    });
    sp.focusedProperty().addListener((o, was, isNow) -> {
      if(!isNow) {
        this.commitFadeSpinner(sp);
      }
    });
    sp.getEditor().setOnAction(e -> this.commitFadeSpinner(sp));
  }

  private static Double parseFadeDouble(final String text) {
    if(text == null || text.isEmpty()) {
      return null;
    }
    try {
      final double v = Double.parseDouble(text);
      return Double.isFinite(v) && v >= 0.0 && v <= 1000.0 ? v : null;
    } catch(final NumberFormatException ignored) {
      return null;
    }
  }

  private void commitFadeSpinner(final Spinner<Double> sp) {
    final Double parsed = StudioTimelineControls.parseFadeDouble(sp.getEditor().getText() == null ? "" : sp.getEditor().getText().trim());
    if(parsed != null) {
      sp.getEditor().setStyle("");
      if(sp.getValue() == null || Math.abs(sp.getValue() - parsed) > 1e-6) {
        sp.getValueFactory().setValue(parsed);
      }
    } else if(sp.getValue() != null) {
      // Revert invalid/incomplete text to the last valid value without mutating the underlying fade setting.
      editorView.syncingBlendControls = true;
      try {
        sp.getEditor().setText(sp.getValueFactory().getConverter().toString(sp.getValue()));
        sp.getEditor().setStyle("");
      } finally {
        editorView.syncingBlendControls = false;
      }
    }
  }

  void commitPendingFadeEdits() {
    this.commitFadeSpinner(editorView.blendInStartSpin);
    this.commitFadeSpinner(editorView.blendInEndSpin);
    this.commitFadeSpinner(editorView.blendOutStartSpin);
    this.commitFadeSpinner(editorView.blendOutEndSpin);
  }

  Spinner<Double> fadeSpinnerForTest(final int index) {
    return switch(index) {
      case 0 -> editorView.blendInStartSpin;
      case 1 -> editorView.blendInEndSpin;
      case 2 -> editorView.blendOutStartSpin;
      default -> editorView.blendOutEndSpin;
    };
  }

  private void editBlendValue(final Number value, final java.util.function.Consumer<Float> set) {
    if(value != null && !editorView.syncingBlendControls) {
      editorView.poseEdits.recordUndo();
      set.accept(value.floatValue());
      editorView.drafts.applyPlayheadPose();
    }
  }

  void refreshBlendControls() {
    editorView.syncingBlendControls = true;
    try {
      editorView.blendRangeBox.setSelected(editorView.correctionLayer.blendRangeEnabled);
      editorView.blendInStartSpin.getValueFactory().setValue((double)editorView.correctionLayer.blendInStart);
      editorView.blendInEndSpin.getValueFactory().setValue((double)editorView.correctionLayer.blendInEnd);
      editorView.blendOutStartSpin.getValueFactory().setValue((double)editorView.correctionLayer.blendOutStart);
      editorView.blendOutEndSpin.getValueFactory().setValue((double)editorView.correctionLayer.blendOutEnd);
      editorView.strengthSlider.setValue(editorView.correctionLayer.strength * 100.0);
      editorView.easingBox.setValue(editorView.correctionLayer.easing);
      editorView.holdPoseBox.setSelected(editorView.correctionLayer.holdPose);
    } finally {
      editorView.syncingBlendControls = false;
    }
  }

  void setPlaying(final boolean playing) {
    if(playing) {
      this.commitPendingFadeEdits();
    }
    editorView.playing = playing && editorView.clip != null && editorView.clip.keyframeCount() > 1;
    if(editorView.playing && editorView.playheadKeyPos >= this.rangeEnd()) {
      editorView.drafts.setPlayheadKeyPos(this.rangeStart());
    }
    editorView.lastPlaybackNanos = 0;
    this.updateTimelineUi();
  }

  void stepKeyframe(final int delta) {
    if(editorView.clip == null) {
      return;
    }
    final int current = delta < 0 ? (int)Math.ceil(editorView.playheadKeyPos - 1e-3f) : (int)Math.floor(editorView.playheadKeyPos + 1e-3f);
    final int next = Math.max(0, Math.min(editorView.clip.keyframeCount() - 1, current + delta));
    editorView.drafts.setPlayheadKeyPos(next);
  }

  void stepFrame(final int deltaTicks) {
    if(editorView.clip == null) {
      return;
    }
    final int currentTick = Math.round(editorView.playheadKeyPos * 2f);
    final int maxTick = (editorView.clip.keyframeCount() - 1) * 2;
    final int nextTick = Math.max(0, Math.min(maxTick, currentTick + deltaTicks));
    editorView.drafts.setPlayheadKeyPos(nextTick * 0.5f);
  }

  int rangeStart() {
    if(editorView.clip == null) {
      return 0;
    }
    final Integer v = editorView.rangeStartSpin.getValue();
    return v == null ? 0 : Math.max(0, Math.min(editorView.clip.keyframeCount() - 1, v));
  }

  int rangeEnd() {
    if(editorView.clip == null) {
      return 0;
    }
    final Integer v = editorView.rangeEndSpin.getValue();
    return v == null ? editorView.clip.keyframeCount() - 1 : Math.max(this.rangeStart(), Math.min(editorView.clip.keyframeCount() - 1, v));
  }

  void pressTimelineTrack(final MouseEvent e) {
    this.setPlaying(false);
    final float clickedKey = editorView.timelineTrack.xToKeyPos(e.getX());
    if(e.getY() >= 26 && editorView.clip != null) {
      final StudioCorrectionLayer.CorrectiveKeyframe hit = editorView.correctionLayer.findAt(clickedKey, editorView.timelineTrack.keyHitRadius());
      if(hit != null) {
        // Phase 9: Ctrl toggles, Shift selects a range, a plain click selects this key only (and keeps a multi-selection when it starts a group drag)
        final boolean modifier = e.isControlDown() || e.isShiftDown();
        if(modifier || !editorView.selectedKeys.contains(hit.keyPos)) {
          editorView.correctionKeys.selectKey(hit.keyPos, e.isControlDown(), e.isShiftDown());
        }
        editorView.draggingKeyframe = modifier ? null : hit;
        if(editorView.draggingKeyframe != null) {
          editorView.dragStartPositions = new java.util.ArrayList<>(editorView.selectedKeys);
          editorView.dragGrabKey = hit.keyPos;
          editorView.dragUndoPushed = false;
          editorView.dragSnapshot = editorView.poseEdits.editorSnapshot();
        }
        editorView.drafts.setPlayheadKeyPos(hit.keyPos);
        return;
      }
    }
    editorView.draggingKeyframe = null;
    if(!e.isControlDown() && !e.isShiftDown() && !editorView.selectedKeys.isEmpty()) {
      editorView.selectedKeys.clear();
      editorView.selectionAnchor = null;
    }
    editorView.correctionKeys.scrubTimeline(e.getX(), e.isShiftDown());
  }

  void dragTimelineTrack(final MouseEvent e) {
    if(editorView.draggingKeyframe != null && editorView.clip != null) {
      // group drag: the whole selection moves by the same offset (spacing preserved); a move that would collide or leave the clip is not applied (the keys stay at the last valid place)
      final float target = Math.max(0f, Math.min(editorView.clip.keyframeCount() - 1, editorView.timelineTrack.xToKeyPos(e.getX())));
      final float snapped = e.isShiftDown() ? Math.round(target) : StudioKeyOps.snap(target);
      final float delta = snapped - editorView.dragGrabKey;
      final PoseStudioView.EditorSnapshot orig = editorView.dragSnapshot;
      final StudioCorrectionLayer trial = orig.layer().copy();
      final StudioKeyOps.Result r = StudioKeyOps.move(trial, editorView.dragStartPositions, delta, editorView.clip.keyframeCount());
      if(r.ok()) {
        if(!editorView.dragUndoPushed) {
          editorView.undo.push(orig);
          editorView.redo.clear();
          editorView.dragUndoPushed = true;
        }
        final java.util.List<Float> moved = r.positions();
        editorView.correctionLayer.set(trial);
        editorView.selectedKeys.clear();
        editorView.selectedKeys.addAll(moved);
        editorView.selectionAnchor = editorView.selectedKeys.first();
        editorView.drafts.setPlayheadKeyPos(editorView.dragGrabKey + StudioKeyOps.snap(delta));
        editorView.autosave.playFromStart();
      } else if(Math.abs(delta) > 1e-4f) {
        editorView.say(r.message());
      }
    } else {
      editorView.correctionKeys.scrubTimeline(e.getX(), e.isShiftDown());
    }
  }

  void releaseTimelineTrack() {
    editorView.draggingKeyframe = null;
    editorView.dragSnapshot = null;
  }

  boolean isTimelineKeySelected(final float keyPos) {
    return editorView.selectedKeys.contains(keyPos);
  }

  void zoomToSelectionOrFit() {
    editorView.timelineTrack.zoomToSelectionOrFit(editorView.selectedKeys);
  }

  void tickPlayback(final long now) {
    if(!editorView.playing || editorView.clip == null) {
      editorView.lastPlaybackNanos = 0;
      return;
    }
    if(editorView.lastPlaybackNanos == 0) {
      editorView.lastPlaybackNanos = now;
      return;
    }
    final double dt = Math.min(0.1, (now - editorView.lastPlaybackNanos) / 1_000_000_000.0);
    editorView.lastPlaybackNanos = now;
    final int startKey = this.rangeStart();
    final int endKey = this.rangeEnd();
    if(endKey <= startKey) {
      this.setPlaying(false);
      return;
    }
    editorView.drafts.parkFrameDraft();
    if(editorView.playheadKeyPos < startKey) {
      editorView.playheadKeyPos = startKey;
    }
    editorView.playheadKeyPos += (float)(dt * editorView.clip.fps * editorView.playbackSpeed);
    if(editorView.playheadKeyPos >= endKey) {
      if(editorView.loopBox.isSelected()) {
        editorView.playheadKeyPos = startKey + ((editorView.playheadKeyPos - startKey) % (endKey - startKey));
      } else {
        editorView.playheadKeyPos = endKey;
        editorView.playing = false;
      }
    }
    editorView.drafts.applyPlayheadPose();
  }

  void updateTimelineUi() {
    if(!editorView.playing && !editorView.samplingClip) {
      editorView.drafts.refreshDocumentTitle();
    }
    final boolean hasClip = editorView.clip != null;
    final boolean showSavedBlend = hasClip && editorView.mode == ExperienceMode.BEGINNER
      && (editorView.correctionLayer.blendRangeEnabled || editorView.correctionLayer.strength != 1f);
    if(this.savedBlendHint.isManaged() != showSavedBlend) {
      PoseStudioView.showNode(this.savedBlendHint, showSavedBlend);
      editorView.windowLayout.fitTimeline();
    }
    final boolean multi = hasClip && editorView.clip.keyframeCount() > 1;
    editorView.btnFirst.setDisable(!multi);
    editorView.btnPrevKey.setDisable(!multi);
    editorView.btnPrevFrame.setDisable(!multi);
    editorView.btnPlay.setDisable(!multi);
    editorView.btnNextFrame.setDisable(!multi);
    editorView.btnNextKey.setDisable(!multi);
    editorView.btnLast.setDisable(!multi);
    editorView.loopBox.setDisable(!multi);
    editorView.speedBox.setDisable(!multi);
    editorView.rangeStartSpin.setDisable(!multi);
    editorView.rangeEndSpin.setDisable(!multi);
    editorView.timelineTrack.zoom().setDisable(!multi);
    // Save needs a file to write to; until then Save As is the way (Ctrl+S opens it too).
    editorView.btnSaveAnim.setDisable(!hasClip || editorView.currentProjectFile == null);
    editorView.menuSave.setDisable(!hasClip || editorView.currentProjectFile == null);
    editorView.btnSaveAs.setDisable(!hasClip);
    editorView.menuSaveAs.setDisable(!hasClip);
    editorView.btnExportCorr.setDisable(!hasClip);
    editorView.btnResetNative.setDisable(!hasClip);
    editorView.weaponModeBox.setDisable(!hasClip || editorView.weapon == null);
    editorView.btnInsertKey.setDisable(!hasClip);
    editorView.correctionKeys.pruneSelection();
    final boolean hasOperand = hasClip && !editorView.correctionKeys.operandKeys().isEmpty();
    editorView.btnDeleteKey.setDisable(!hasOperand);
    editorView.btnCopyKey.setDisable(!hasOperand);
    editorView.btnPasteKey.setDisable(!hasClip || editorView.keyClipboard == null || editorView.keyClipboard.isEmpty());
    editorView.btnDupKey.setDisable(!hasOperand);
    editorView.btnMoveKeys.setDisable(!hasOperand);
    editorView.btnAdjust.setDisable(!hasOperand);
    editorView.btnImportPose.setDisable(!hasClip);
    editorView.selectionLabel.setText(editorView.selectedKeys.isEmpty()
      ? (hasClip ? "No keys selected (click a key; Ctrl toggles, Shift selects a range)" : "")
      : editorView.selectedKeys.size() + " key(s) selected: " + String.format("%.1f..%.1f", editorView.selectedKeys.first(), editorView.selectedKeys.last()));
    editorView.timelineTrack.ensurePlayheadVisible();
    editorView.btnResetFrame.setDisable(!hasClip);
    editorView.btnPlay.setText(editorView.playing ? "Pause" : "Play");

    if(editorView.unsavedFrameEdits) {
      editorView.unsavedLabel.setText(StudioDraftWorkflow.unverified(editorView.retainedDraft)
        ? "Older draft at key " + StudioDraftWorkflow.formatDraftKeyPos(editorView.playheadKeyPos) + ": view only, cannot be added as a correction"
        : "Frame draft at key " + StudioDraftWorkflow.formatDraftKeyPos(editorView.playheadKeyPos) + " · " + editorView.btnInsertKey.getText() + " (K)");
      PoseStudioView.showNode(editorView.btnReturnToDraft, false);
      PoseStudioView.showNode(editorView.btnDiscardDraft, true);
    } else if(editorView.drafts.hasRetainedDraftAway()) {
      final float retainedPos = editorView.retainedDraft.get("key_pos").getAsFloat();
      editorView.unsavedLabel.setText("Retained frame draft at key " + StudioDraftWorkflow.formatDraftKeyPos(retainedPos)
        + " (current playhead: " + StudioDraftWorkflow.formatDraftKeyPos(editorView.playheadKeyPos) + ")");
      PoseStudioView.showNode(editorView.btnReturnToDraft, true);
      PoseStudioView.showNode(editorView.btnDiscardDraft, true);
    } else {
      editorView.unsavedLabel.setText("");
      PoseStudioView.showNode(editorView.btnReturnToDraft, false);
      PoseStudioView.showNode(editorView.btnDiscardDraft, false);
    }

    final String rigName = editorView.rig.rigDir.getFileName() != null ? editorView.rig.rigDir.getFileName().toString() : editorView.rig.rigDir.toString();
    final String shaShort = editorView.rig.sourceSha.length() > 8 ? editorView.rig.sourceSha.substring(0, 8) : editorView.rig.sourceSha;
    final String weaponName = editorView.weapon != null ? editorView.weapon.name : "None";
    if(!hasClip) {
      editorView.timeLabel.setText("Static pose (no animation loaded)");
      editorView.provenanceLabel.setText(String.format("Character: %s  |  Rig: %s (%s)  |  Weapon: %s  |  Mode: Static Pose",
        editorView.rig.character, rigName, shaShort, weaponName));
    } else {
      final int nearestKey = Math.round(editorView.playheadKeyPos);
      final boolean isNativeKey = Math.abs(editorView.playheadKeyPos - nearestKey) < 0.05f;
      final int tick = Math.round(editorView.playheadKeyPos * 2f);
      final float t = editorView.playheadKeyPos / editorView.clip.fps;
      final float dur = editorView.clip.durationSec();
      final int pct = Math.round(editorView.correctionLayer.blendWeightAt(editorView.playheadKeyPos) * 100f);
      if(editorView.clip.isBattle()) {
        editorView.timeLabel.setText(String.format("Key %.2f/%d (%s)  |  %.2fs/%.2fs preview  |  Blend %d%%",
          editorView.playheadKeyPos, editorView.clip.keyframeCount() - 1,
          Math.abs(editorView.playheadKeyPos - nearestKey) <= 1e-4f ? "Key sample" : "Interpolated", t, dur, pct));
      } else {
        editorView.timeLabel.setText(String.format("Key %d/%d (%s)  |  Tick %d/%d  |  %.2fs/%.2fs  |  Blend %d%%",
          nearestKey, editorView.clip.keyframeCount() - 1, isNativeKey ? "Native Key" : "Interpolated",
          tick, editorView.clip.totalFrames, t, dur, pct));
      }
      if(editorView.mode != ExperienceMode.ADVANCED) {
        editorView.timeLabel.setText(String.format("%s  |  Key %d of %d  |  %.2fs of %.2fs", editorView.experience.friendlyClipName(), nearestKey, editorView.clip.keyframeCount() - 1, t, dur));
      }
      final String cutScene = editorView.clip.isBattle()
        ? ("Battle" + (editorView.clip.additionId.isEmpty() ? "" : " (" + editorView.clip.additionId + ")"))
        : (editorView.clip.cut >= 0 ? ("Cut " + editorView.clip.cut + (editorView.clip.scene >= 0 ? " Scene " + editorView.clip.scene : "")) : "Cut —");
      final String slotStr = editorView.clip.slot >= 0 ? (editorView.clip.isBattle() ? "BattleSlot " : "Slot ") + editorView.clip.slot : "Slot —";
      final String srcFile = editorView.clip.nativeAnimFile.isEmpty() ? "—" : Path.of(editorView.clip.nativeAnimFile).getFileName().toString();
      final String modelFp = !editorView.clip.nativeModelSha.isEmpty() ? editorView.clip.nativeModelSha.substring(0, Math.min(8, editorView.clip.nativeModelSha.length())) : shaShort;
      editorView.provenanceLabel.setText(String.format("Domain: %s  |  Char: %s  |  Model: %s  |  %s  |  %s (%s)  |  Key: %d  |  Rig: %s (%s)  |  Weapon: %s  |  Corrective Keys: %d",
        editorView.clip.domain, editorView.rig.character, modelFp, cutScene, slotStr, srcFile, nearestKey, rigName, shaShort, weaponName, editorView.correctionLayer.keyframes.size())
        + "  |  Project: " + (editorView.currentProjectFile == null ? "(not saved yet)" : editorView.currentProjectFile.getFileName().toString()));
    }
    editorView.experience.updateScopeEffect();
    editorView.timelineTrack.redraw();
  }
}
