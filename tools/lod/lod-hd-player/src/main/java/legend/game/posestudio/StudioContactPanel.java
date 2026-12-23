package legend.game.posestudio;

import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import org.joml.Vector3f;

import static legend.game.posestudio.PoseStudioView.limbName;
import static legend.game.posestudio.PoseStudioView.mkAlert;
import static legend.game.posestudio.PoseStudioView.showNode;
import static legend.game.posestudio.PoseStudioView.tip;

/** Builds the environmental contact controls and the contact-to-key confirmation dialog. */
final class StudioContactPanel {
  private final PoseStudioView editor;

  private final VBox contactBox = new VBox(6);
  private final Label contactTitle = new Label("Plant a foot or anchor a hand");
  private final Label contactIntro = new Label();
  private final Button btnPlantFoot = new Button("Plant Foot");
  private final Button btnReleaseFoot = new Button("Release Foot");
  private final Button btnAnchorHand = new Button("Anchor Hand");
  private final Button btnReleaseHand = new Button("Release Hand");
  private final Label contactStatus = new Label();
  private final Spinner<Double> planeSpin = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(-250, 250, 0, 1));
  private final CheckBox showPlaneBox = new CheckBox("Show reference plane");
  private final Button btnSnapPlane = new Button("Move contact to plane");
  private final CheckBox contactOrientBox = new CheckBox("Keep foot/hand angle");
  private final Button btnRecapture = new Button("Capture current position");
  private final Button btnResetContact = new Button("Reset contact");
  private final Button btnApplyContacts = new Button("Apply contacts to keys...");
  @SuppressWarnings("unchecked")
  private final Spinner<Double>[] contactTargetSpin = new Spinner[3];
  private final Spinner<Double> contactSoleSpin = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(0, 60, 0, 0.5));
  private final Label contactDetail = new Label();
  private final javafx.beans.property.SimpleBooleanProperty contactApplyDisabled = new javafx.beans.property.SimpleBooleanProperty(true);

  StudioContactPanel(final PoseStudioView editor) {
    this.editor = editor;
  }

  ReadOnlyBooleanProperty applyDisabledProperty() {
    return this.contactApplyDisabled;
  }

  /** The limb the contact buttons act on: the one chosen in "Which hand or foot?" (same side, matching leg or arm). */
  private StudioIK.Limb contactLimbFor(final boolean foot) {
    StudioIK.Limb l = this.editor.contactLimbSelector().getValue() != null ? this.editor.contactLimbSelector().getValue() : StudioIK.Limb.LEFT_LEG;
    if(l.isLeg != foot) {
      final boolean left = l == StudioIK.Limb.LEFT_ARM || l == StudioIK.Limb.LEFT_LEG;
      l = foot ? (left ? StudioIK.Limb.LEFT_LEG : StudioIK.Limb.RIGHT_LEG) : (left ? StudioIK.Limb.LEFT_ARM : StudioIK.Limb.RIGHT_ARM);
    }
    return l;
  }

  /** "Apply Contacts to Keyframes" dialog: choose selected keys or the playback range, see the counts first, then confirm. */
  void applyContactsDialog() {
    final String why = this.editor.contactApplyBlocked();
    if(why != null) {
      this.editor.say("Apply contacts: " + why);
      this.editor.notice("Apply contacts: " + why);
      return;
    }
    final java.util.List<Float> selection = this.editor.operandKeys();
    final int rs = this.editor.contactRangeStart();
    final int re = this.editor.contactRangeEnd();
    final String selLabel = "Only my selected keys (" + selection.size() + "); no keys are added";
    final String rangeLabel = "Every key in the playback range " + rs + " to " + re + "; adds new keys where there is none";
    final ComboBox<String> choice = new ComboBox<>();
    choice.getItems().setAll(selLabel, rangeLabel);
    choice.setValue(selection.isEmpty() ? rangeLabel : selLabel);
    final Label summary = new Label();
    summary.setWrapText(true);
    summary.setPrefWidth(420);
    final Runnable refresh = () -> {
      final boolean range = choice.getValue().equals(rangeLabel);
      final StudioContactApply.Plan p = this.editor.previewContactApply(range ? StudioContactApply.rangePositions(rs, re) : selection, range);
      summary.setText("Before you confirm: " + p.changedExisting().size() + " existing key(s) will change and " + p.newKeys().size() + " new key(s) will be created"
        + (p.alreadyHeld() > 0 ? "; " + p.alreadyHeld() + " already hold the contact" : "")
        + (p.skippedNoKey() > 0 ? "; " + p.skippedNoKey() + " selected position(s) have no key" : "")
        + (p.unreachable() > 0 ? "; " + p.unreachable() + " key(s) cannot reach the contact and stay as they are (" + p.firstUnreachableReason() + ")" : "")
        + ". Only the joints of the held limbs are written; the character's position, the weapon and every other joint are untouched. Undo restores everything.");
    };
    choice.valueProperty().addListener((o, a, b) -> refresh.run());
    refresh.run();
    final VBox content = new VBox(8, new Label("Apply the planted contacts to:"), choice, summary);
    final Alert a = mkAlert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
    a.setHeaderText("Apply Contacts to Keyframes");
    a.getDialogPane().setContent(content);
    if(a.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
      return;
    }
    final boolean range = choice.getValue().equals(rangeLabel);
    this.editor.applyContactsToKeys(range ? StudioContactApply.rangePositions(rs, re) : selection, range);
  }

  // ---- contact interface (progressive disclosure: Beginner buttons and plain status; Intermediate plane, range and angle; Advanced coordinates and numbers)

  @SuppressWarnings("unchecked")
  VBox buildContactSection() {
    final String foot = "Plant Foot", hand = "Anchor Hand";
    this.contactTitle.setStyle("-fx-font-weight: bold;");
    this.contactIntro.setText("Keep a foot or hand where it is while you move the body. 1) Choose the foot or hand above. 2) Press Plant Foot or Anchor Hand while it is where it should stay. 3) Move the character or rotate the body: the planted foot stays and the knee bends. A warning says when it cannot reach; the leg is never stretched.");
    this.btnPlantFoot.setText(foot);
    this.btnAnchorHand.setText(hand);
    this.btnPlantFoot.setTooltip(tip("Holds the chosen foot at the place it is now. Move the pelvis or body and the foot stays put. Editor only: the game is not told about it. (Technical name: contact constraint on the leg's IK chain.)"));
    this.btnReleaseFoot.setTooltip(tip("Stops holding the foot. It stays where it is now."));
    this.btnAnchorHand.setTooltip(tip("Holds the chosen hand where it is now while you move the body. Not available for a hand that a two-hand weapon grip is holding."));
    this.btnReleaseHand.setTooltip(tip("Stops holding the hand. It stays where it is now."));
    this.btnPlantFoot.setOnAction(e -> this.editor.plantContact(this.contactLimbFor(true)));
    this.btnReleaseFoot.setOnAction(e -> this.editor.releaseContact(this.contactLimbFor(true)));
    this.btnAnchorHand.setOnAction(e -> this.editor.plantContact(this.contactLimbFor(false)));
    this.btnReleaseHand.setOnAction(e -> this.editor.releaseContact(this.contactLimbFor(false)));
    this.contactStatus.setWrapText(true);

    this.planeSpin.setEditable(true);
    this.planeSpin.setPrefWidth(80);
    this.planeSpin.setTooltip(tip("Height of the flat reference plane in the scene (cm). It is only a guide for placing contacts; nothing detects terrain. Default: the character's rest floor."));
    this.planeSpin.valueProperty().addListener((o, a, b) -> {
      if(!this.editor.controlEventsSuppressed() && b != null && Math.abs(b / 100.0 - this.editor.contactPlaneHeight()) > 1e-4) {
        this.editor.setContactPlaneHeight(b.floatValue() / 100f);
      }
    });
    this.showPlaneBox.setTooltip(tip("Draw the reference plane in the 3D view."));
    this.showPlaneBox.setOnAction(e -> this.editor.setContactPlaneVisible(this.showPlaneBox.isSelected()));
    this.btnSnapPlane.setTooltip(tip("Put the chosen contact's held spot on the reference plane (its left/right and forward/back position stay). The limb follows if it can reach."));
    this.btnSnapPlane.setOnAction(e -> this.editor.snapContactToPlane(this.editor.contactLimbSelector().getValue()));
    this.btnRecapture.setTooltip(tip("Hold the chosen contact at the place it is now (use after moving the foot or hand by hand)."));
    this.btnRecapture.setOnAction(e -> this.editor.recaptureContact(this.editor.contactLimbSelector().getValue()));
    this.btnResetContact.setTooltip(tip("Forget the chosen contact completely (spot, angle lock and contact point)."));
    this.btnResetContact.setOnAction(e -> this.editor.resetContact(this.editor.contactLimbSelector().getValue()));
    this.contactOrientBox.setTooltip(tip("Keep the foot's or hand's own angle fixed in the scene while the limb moves (uses the hands-and-feet tool's orientation support). It is reported when the ankle or wrist limit prevents it."));
    this.contactOrientBox.setOnAction(e -> {
      if(!this.editor.controlEventsSuppressed()) {
        this.editor.setContactOrientationLock(this.editor.contactLimbSelector().getValue(), this.contactOrientBox.isSelected());
      }
    });
    this.btnApplyContacts.setTooltip(tip("Write the held contacts into your animation as ordinary corrections, on the keys you selected or across the playback range. You see how many keys change first. Only the joints of the held limbs are written."));
    this.btnApplyContacts.setOnAction(e -> this.applyContactsDialog());

    final String[] axes = {"X", "Y", "Z"};
    final FlowPane targetRow = new FlowPane(4, 4);
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      final Spinner<Double> sp = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(-250, 250, 0, 0.5));
      sp.setEditable(true);
      sp.setPrefWidth(76);
      sp.valueProperty().addListener((o, a, b) -> {
        final StudioIK.Limb l = this.editor.contactLimbSelector().getValue();
        if(this.editor.controlEventsSuppressed() || b == null || l == null || !this.editor.contacts().of(l).captured) {
          return;
        }
        final Vector3f t = new Vector3f(this.editor.contacts().of(l).targetWorld);
        final float m = b.floatValue() / 100f;
        if(Math.abs((axis == 0 ? t.x : axis == 1 ? t.y : t.z) - m) < 1e-5f) {
          return;
        }
        if(axis == 0) t.x = m;
        else if(axis == 1) t.y = m;
        else t.z = m;
        this.editor.setContactTarget(l, t);
      });
      this.contactTargetSpin[k] = sp;
      targetRow.getChildren().addAll(new Label(axes[k] + ":"), sp);
    }
    this.contactSoleSpin.setEditable(true);
    this.contactSoleSpin.setPrefWidth(76);
    this.contactSoleSpin.setTooltip(tip("How far below the foot joint the held point is (cm). Measured from the rig's foot weights when possible; type a value to place it by hand."));
    this.contactSoleSpin.valueProperty().addListener((o, a, b) -> {
      final StudioIK.Limb l = this.editor.contactLimbSelector().getValue();
      if(!this.editor.controlEventsSuppressed() && b != null && l != null && this.editor.contacts().of(l).captured && Math.abs(b / 100.0 + this.editor.contacts().of(l).offsetLocal.y) > 1e-4) {
        this.editor.setContactSoleDrop(l, b.floatValue());
      }
    });
    this.contactDetail.setWrapText(true);

    final FlowPane mainRow = new FlowPane(6, 4, this.btnPlantFoot, this.btnReleaseFoot, this.btnAnchorHand, this.btnReleaseHand);
    final FlowPane planeRow = new FlowPane(6, 4, new Label("Reference height (cm):"), this.planeSpin, this.showPlaneBox, this.btnSnapPlane);
    final FlowPane toolsRow = new FlowPane(6, 4, this.contactOrientBox, this.btnRecapture, this.btnResetContact, this.btnApplyContacts);
    final FlowPane soleRow = new FlowPane(6, 4, new Label("Contact point below joint (cm):"), this.contactSoleSpin);
    final VBox advBox = new VBox(4, new Label("Held spot in the scene (cm):"), targetRow, soleRow, this.contactDetail);
    this.contactBox.setStyle("-fx-background-color: #f1f6ee; -fx-padding: 8; -fx-border-color: #bcd0b3; -fx-border-radius: 3;");
    this.contactBox.getChildren().addAll(this.contactTitle, this.contactIntro, mainRow, this.contactStatus, planeRow, toolsRow, advBox);
    this.editor.tag(planeRow, ExperienceMode.INTERMEDIATE, "contact.plane");
    this.editor.tag(toolsRow, ExperienceMode.INTERMEDIATE, "contact.tools");
    this.editor.tag(advBox, ExperienceMode.ADVANCED, "contact.advanced");
    this.editor.rule("contact.box", this.contactBox, () -> this.editor.experienceMode() == ExperienceMode.ADVANCED || (this.editor.contactSolver() != null && (this.editor.contactSolver().chain(StudioIK.Limb.LEFT_LEG) != null || this.editor.contactSolver().chain(StudioIK.Limb.RIGHT_LEG) != null || this.editor.contactSolver().chain(StudioIK.Limb.LEFT_ARM) != null) && (this.editor.clip() == null || this.editor.replaySupport().joints())));
    this.editor.registerModeControl("contact.plant", this.btnPlantFoot);
    this.editor.registerModeControl("contact.releaseFoot", this.btnReleaseFoot);
    this.editor.registerModeControl("contact.anchor", this.btnAnchorHand);
    this.editor.registerModeControl("contact.releaseHand", this.btnReleaseHand);
    this.editor.registerModeControl("contact.status", this.contactStatus);
    this.editor.registerModeControl("contact.apply", this.btnApplyContacts);
    this.editor.registerModeControl("contact.intro", this.contactIntro);
    this.editor.contactLimbSelector().valueProperty().addListener((o, a, b) -> this.refreshContactUi());
    return this.contactBox;
  }

  /** Plain-English status of every contact (the same facts in every view; Advanced adds the measured error). */
  String contactStatusText() {
    final StringBuilder sb = new StringBuilder();
    final boolean adv = this.editor.experienceMode() == ExperienceMode.ADVANCED;
    for(final StudioContacts.Contact c : this.editor.contacts().all()) {
      if(!c.captured) {
        continue;
      }
      if(sb.length() > 0) {
        sb.append('\n');
      }
      final String n = limbName(c.limb);
      if(!c.locked) {
        sb.append(n).append(": released (its spot is remembered).");
      } else if(c.reachable) {
        sb.append(n).append(" is ").append(c.limb.isLeg ? "planted" : "anchored").append(" and holding").append(adv ? String.format(" (error %.2f mm)", c.errorM * 1000f) : ".");
        if(!c.orientationHeld()) {
          sb.append(String.format(" Its angle could not be kept (off by %.0f degrees: the %s limit stops it).", c.orientErrorDeg, c.limb.isLeg ? "ankle" : "wrist"));
        }
      } else {
        sb.append(n).append(" cannot reach its spot: it is ").append(String.format("%.1f cm", c.errorM * 100f)).append(" away (").append(c.reason).append("). The ").append(c.limb.isLeg ? "leg" : "arm").append(" was not stretched and the character was not moved; move the spot closer, lower the body, or release it.");
      }
    }
    if(sb.length() == 0) {
      return "Nothing is planted yet.";
    }
    return sb.toString();
  }

  void refreshContactUi() {
    final StudioIK.Limb l = this.editor.contactLimbSelector().getValue();
    final boolean hasLegs = this.editor.contactSolver() != null && (this.editor.contactSolver().chain(StudioIK.Limb.LEFT_LEG) != null || this.editor.contactSolver().chain(StudioIK.Limb.RIGHT_LEG) != null);
    this.contactStatus.setText(this.contactStatusText());
    boolean anyUnreachable = false;
    for(final StudioContacts.Contact c : this.editor.contacts().locked()) {
      anyUnreachable |= !c.reachable;
    }
    this.contactStatus.setStyle(anyUnreachable ? "-fx-text-fill: #c45d00; -fx-font-weight: bold;" : "-fx-text-fill: #1b7a36;");
    final StudioIK.Limb footLimb = l == null ? null : this.contactLimbFor(true);
    final StudioIK.Limb handLimb = l == null ? null : this.contactLimbFor(false);
    this.btnPlantFoot.setDisable(footLimb == null || this.editor.contactSolver().chain(footLimb) == null);
    this.btnReleaseFoot.setDisable(footLimb == null || !this.editor.contacts().of(footLimb).locked);
    this.btnAnchorHand.setDisable(handLimb == null || this.editor.contactSolver().chain(handLimb) == null);
    this.btnReleaseHand.setDisable(handLimb == null || !this.editor.contacts().of(handLimb).locked);
    showNode(this.btnPlantFoot, hasLegs);
    showNode(this.btnReleaseFoot, hasLegs);
    final boolean prev = this.editor.controlEventsSuppressed();
    this.editor.setControlEventsSuppressed(true);
    try {
      this.planeSpin.getValueFactory().setValue(Math.round(this.editor.contactPlaneHeight() * 1000) / 10.0);
      this.showPlaneBox.setSelected(this.editor.contacts().showPlane);
      if(l != null) {
        final StudioContacts.Contact c = this.editor.contacts().of(l);
        this.contactOrientBox.setSelected(c.lockOrientation);
        this.contactOrientBox.setDisable(!c.captured);
        this.btnSnapPlane.setDisable(!c.captured);
        this.btnRecapture.setDisable(this.editor.contactSolver().chain(l) == null);
        this.btnResetContact.setDisable(!c.captured);
        for(int k = 0; k < 3; k++) {
          this.contactTargetSpin[k].getValueFactory().setValue(Math.round((k == 0 ? c.targetWorld.x : k == 1 ? c.targetWorld.y : c.targetWorld.z) * 1000) / 10.0);
          this.contactTargetSpin[k].setDisable(!c.captured);
        }
        this.contactSoleSpin.getValueFactory().setValue(Math.round(-c.offsetLocal.y * 1000) / 10.0);
        this.contactSoleSpin.setDisable(!c.captured || !l.isLeg);
        this.contactDetail.setText(c.captured
          ? String.format("%s: contact point from the %s; orientation %s%s; last error %.2f mm (%s).", limbName(l), c.offsetSource.label, c.lockOrientation ? "locked" : "free", c.lockOrientation ? String.format(" (off %.1f deg)", c.orientErrorDeg) : "", c.errorM * 1000f, c.locked ? (c.reachable ? "holding" : "unreachable") : "released")
          : limbName(l) + ": no contact captured.");
      }
    } finally {
      this.editor.setControlEventsSuppressed(prev);
    }
    this.contactApplyDisabled.set(this.editor.contactApplyBlocked() != null);
    this.btnApplyContacts.setDisable(this.editor.contactApplyBlocked() != null);
  }
}
