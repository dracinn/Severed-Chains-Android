package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;

import static legend.game.posestudio.PoseStudioView.readClip;
import static legend.game.posestudio.PoseStudioView.showNode;
import static legend.game.posestudio.PoseStudioView.tip;

/** Builds the battle library and displays the loaded animation's native or production reference. */
final class StudioBattlePanel {
  private final PoseStudioView editor;
  private final CheckBox showTrajectory = new CheckBox("Show Root Trajectory");
  private final CheckBox battleRootMotionBox = new CheckBox("Preserve Battle Root Y (No Grounding)");
  /** Phase 8.1F.3C.2: Native / Production baseline of the loaded battle clip (the production file sits next to the native one as x.production.anim.json). */
  private final ComboBox<String> baselineBox = new ComboBox<>();
  private final Label baselineNote = new Label();
  private final ComboBox<BattleAssetCatalog.BattleCharacter> battleCharBox = new ComboBox<>();
  private final ComboBox<BattleAssetCatalog.BattleClipEntry> battleClipBox = new ComboBox<>();
  private Path battleClipWorkspace;
  private boolean clipSyncing;
  private boolean baselineUpdating;
  private final Label battleMetaLabel = new Label("No battle clip loaded");
  private final javafx.scene.control.ListView<String> battleTimingList = new javafx.scene.control.ListView<>();

  StudioBattlePanel(final PoseStudioView editor) {
    this.editor = editor;
  }

  boolean showsTrajectory() {
    return this.showTrajectory.isSelected();
  }

  VBox build() {
    final Path wsRoot = BattleAssetCatalog.findWorkspaceRoot(this.editor.rig().rigDir);
    final java.util.List<BattleAssetCatalog.BattleCharacter> chars = BattleAssetCatalog.discoverCharacters(wsRoot);

    final ComboBox<String> sourceModeBox = new ComboBox<>();
    sourceModeBox.getItems().addAll("Battle", "Field");
    sourceModeBox.setValue(this.editor.rig().isBattleRig || (this.editor.clip() != null && this.editor.clip().isBattle()) ? "Battle" : "Field");
    sourceModeBox.setMaxWidth(Double.MAX_VALUE);

    final ComboBox<BattleAssetCatalog.BattleCharacter> charBox = this.battleCharBox;
    charBox.getItems().setAll(chars);
    charBox.setMaxWidth(Double.MAX_VALUE);
    charBox.setValue(null);
    for(final BattleAssetCatalog.BattleCharacter bc : chars) {
      if(!this.editor.rig().imported && bc.id().equalsIgnoreCase(this.editor.rig().character)) {
        charBox.setValue(bc);
        break;
      }
    }
    if(charBox.getValue() == null && !chars.isEmpty()) {
      charBox.setValue(chars.get(0));
    }

    final ComboBox<BattleAssetCatalog.BattleClipEntry> clipBox = this.battleClipBox;
    clipBox.setMaxWidth(Double.MAX_VALUE);
    this.battleClipWorkspace = wsRoot;
    final Label libraryIntro = new Label("Choose a prepared character and animation. For your own model, use Imported Character → Animations for Current Character.");
    libraryIntro.setWrapText(true);
    libraryIntro.setStyle("-fx-font-size: 11px; -fx-text-fill: #475569;");

    final Label replacementNotice = new Label();
    replacementNotice.setWrapText(true);
    replacementNotice.setStyle("-fx-font-size: 11px; -fx-text-fill: #9a3412; -fx-background-color: #fff7ed; -fx-padding: 4 6 4 6; -fx-border-color: #fdba74; -fx-border-radius: 3;");
    replacementNotice.setId("library-replacement-notice");

    final Button btnLoadBattle = new Button("Load Selected Battle Clip");
    btnLoadBattle.setId("library-open-button");
    btnLoadBattle.setMaxWidth(Double.MAX_VALUE);
    btnLoadBattle.setOnAction(e -> this.loadSelectedBattleClip());

    final Runnable updateLibraryAction = () -> {
      final BattleAssetCatalog.BattleCharacter bc = charBox.getValue();
      final BattleAssetCatalog.BattleClipEntry ce = clipBox.getValue();
      final boolean replaces = bc != null && !this.editor.rig().rigDir.equals(bc.rigDir().toAbsolutePath().normalize());
      if(bc == null) {
        btnLoadBattle.setText("Open Selected Character & Clip");
        replacementNotice.setText("");
        showNode(replacementNotice, false);
        return;
      }
      final String clipPart = ce == null ? "" : friendlyLibraryClipLabel(ce);
      btnLoadBattle.setText(replaces
        ? ("Open " + bc.name() + (clipPart.isEmpty() ? "" : " — " + clipPart))
        : (clipPart.isEmpty() ? "Open Selected Clip" : "Open " + clipPart));
      replacementNotice.setText(replaces
        ? "Replaces current character (" + this.editor.rig().character + ") with " + bc.name() + "."
        : "");
      showNode(replacementNotice, replaces);
    };
    final Runnable refreshClips = () -> {
      clipBox.getItems().clear();
      final BattleAssetCatalog.BattleCharacter bc = charBox.getValue();
      if(bc != null) {
        clipBox.getItems().addAll(BattleAssetCatalog.discoverClips(wsRoot, bc.id()));
        if(!clipBox.getItems().isEmpty()) {
          clipBox.setValue(clipBox.getItems().get(0));
        }
      }
      this.syncClipSelector(bc != null ? bc.id() : null);
      updateLibraryAction.run();
    };
    charBox.setOnAction(e -> refreshClips.run());
    clipBox.setOnAction(e -> updateLibraryAction.run());
    refreshClips.run();

    final Button btnOpenCustomClip = new Button("Browse Battle Clip (.anim.json)...");
    btnOpenCustomClip.setMaxWidth(Double.MAX_VALUE);
    btnOpenCustomClip.setOnAction(e -> this.editor.chooseAndLoadClip());

    this.battleRootMotionBox.setSelected(true);
    this.battleRootMotionBox.setTooltip(tip("Keep the character's vertical battle height (such as jumps and leaps) instead of snapping the lowest point to the floor."));
    this.battleRootMotionBox.setOnAction(e -> {
      this.editor.setBattleGrounding(this.battleRootMotionBox.isSelected());
    });

    this.showTrajectory.setSelected(true);
    this.showTrajectory.setTooltip(tip("Draw the 3D path showing how the character's root/hips move across the loaded battle animation."));
    this.showTrajectory.setOnAction(e -> this.editor.refreshBattleTrajectory());

    this.battleMetaLabel.setWrapText(true);
    this.battleMetaLabel.setStyle("-fx-font-size: 11px;");
    final Label scopeNotice = new Label("Each timeline represents one animation phase. Shana and Miranda replay body joint corrections.");
    scopeNotice.setWrapText(true);
    scopeNotice.setStyle("-fx-font-size: 11px; -fx-text-fill: #555e6b;");

    this.battleTimingList.setPrefHeight(130);
    this.battleTimingList.setStyle("-fx-font-family: monospace; -fx-font-size: 11px;");

    this.baselineBox.getItems().setAll("Native", "Production");
    this.baselineBox.setMaxWidth(Double.MAX_VALUE);
    this.baselineBox.setTooltip(tip("Which baseline you author on: Native (decoded clip) or Production (captured engine state). Needs the clip's .anim.json and .production.anim.json next to each other. Not the same as the Show: Baseline only / Corrected / Blended buttons"));
    this.baselineBox.setOnAction(e -> {
      if(this.baselineUpdating || this.editor.clip() == null) {
        return;
      }
      this.editor.switchBaseline("Production".equals(this.baselineBox.getValue()));
      this.refresh();   // restores the box when the switch was refused
    });
    this.refresh();

    final javafx.scene.control.TitledPane details = new javafx.scene.control.TitledPane("Animation and rig details",
      new VBox(6, this.battleRootMotionBox, this.showTrajectory, this.battleMetaLabel,
        new Label("Read-Only Timing Reference"), this.battleTimingList));
    details.setExpanded(false);
    this.editor.tag(details, ExperienceMode.ADVANCED, "battle.details");
    final VBox box = new VBox(8,
      libraryIntro,
      new Label("Source Mode:"), sourceModeBox,
      new Label("Battle Character:"), charBox,
      new Label("Battle Clip:"), clipBox,
      replacementNotice,
      btnLoadBattle, btnOpenCustomClip,
      new Label("Reference for editing"), this.baselineBox, this.baselineNote, scopeNotice, details
    );
    box.setPadding(new Insets(8));
    return box;
  }

  private static String friendlyLibraryClipLabel(final BattleAssetCatalog.BattleClipEntry ce) {
    if(ce == null) {
      return "";
    }
    if(ce.additionId() != null && !ce.additionId().isBlank()) {
      String id = ce.additionId().trim();
      final String prefix = ce.characterId() == null ? "" : ce.characterId() + "_";
      if(!prefix.isEmpty() && id.toLowerCase(java.util.Locale.ROOT).startsWith(prefix.toLowerCase(java.util.Locale.ROOT)) && id.length() > prefix.length()) {
        id = id.substring(prefix.length());
      }
      final String words = id.replace('_', ' ').replace('-', ' ').trim();
      if(!words.isEmpty()) {
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
      }
    }
    String base = ce.clipFile() != null ? ce.clipFile().getFileName().toString() : ce.label();
    for(final String suffix : new String[] {".json", ".anim", ".production", ".working"}) {
      while(base.endsWith(suffix)) {
        base = base.substring(0, base.length() - suffix.length());
      }
    }
    final String words = base.replace('_', ' ').replace('-', ' ').trim();
    return words.isEmpty() ? ce.label() : Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  boolean loadSelectedBattleClip() {
    final BattleAssetCatalog.BattleCharacter bc = this.battleCharBox.getValue();
    final BattleAssetCatalog.BattleClipEntry ce = this.battleClipBox.getValue();
    if(bc == null) {
      this.editor.say("No battle character selected");
      this.editor.notice("No battle character selected");
      return false;
    }
    try {
      final Path targetRigDir = bc.rigDir().toAbsolutePath().normalize();
      final Path clipPath = ce != null ? ce.clipFile() : null;
      if(this.editor.rig().rigDir.equals(targetRigDir) && clipPath != null) {
        return this.editor.loadClip(clipPath);
      }
      if(this.editor.canSwitchBattleContext()) {
        if(clipPath != null) {
          // Validate target rig and clip compatibility before prompting/replacing the active document.
          final StudioRig targetRig = new StudioRig(targetRigDir, bc.id());
          final StudioWeapon targetWeapon = bc.weaponDir() == null ? null : new StudioWeapon(bc.weaponDir(), targetRigDir, true);
          readClip(targetRig, targetWeapon, clipPath);
        }
        return this.editor.switchDocumentContext(bc.rigDir(), bc.weaponDir(), clipPath, bc.id(), "open another battle character");
      }
      if(clipPath != null) {
        return this.editor.loadClip(clipPath);
      }
      return false;
    } catch(final Exception ex) {
      final String msg = "Battle switch failed: " + ex.getMessage();
      this.editor.say(msg);
      this.editor.notice(msg);
      return false;
    }
  }

  /** Test hook: selects a library character by id and refreshes its clip list. */
  boolean selectBattleCharacterForTest(final String characterId) {
    for(final BattleAssetCatalog.BattleCharacter bc : this.battleCharBox.getItems()) {
      if(bc.id().equalsIgnoreCase(characterId)) {
        this.battleCharBox.setValue(bc);
        if(this.battleCharBox.getOnAction() != null) {
          this.battleCharBox.getOnAction().handle(new javafx.event.ActionEvent());
        }
        return true;
      }
    }
    return false;
  }

  /** Test hook: the clips currently offered in the Battle Clip selector. */
  java.util.List<BattleAssetCatalog.BattleClipEntry> shownClipEntriesForTest() {
    return new java.util.ArrayList<>(this.battleClipBox.getItems());
  }

  /** The Battle Clip box shows the clip that is actually loaded (its discovered entry, or a "(loaded)" entry built from the clip's own metadata), never just the first file of the folder. */
  private void syncClipSelector(final String characterId) {
    if(this.editor.clip() == null || this.clipSyncing || this.battleClipWorkspace == null) {
      return;
    }
    if(this.editor.rig().imported) {
      this.clipSyncing = true;
      try {
        this.battleClipBox.getItems().removeIf(en -> en.label().endsWith("(loaded)"));
      } finally {
        this.clipSyncing = false;
      }
      return;   // never inject an imported character's clip into a native library character's clip list
    }
    if(characterId == null || characterId.isBlank() || this.editor.clip().character == null || !characterId.equalsIgnoreCase(this.editor.clip().character)) {
      return;   // another character is selected in the box: keep its own clip list
    }
    this.clipSyncing = true;
    try {
      final var items = this.battleClipBox.getItems();
      items.removeIf(en -> en.label().endsWith("(loaded)"));
      final BattleAssetCatalog.BattleClipEntry entry = BattleAssetCatalog.entryForLoaded(items, this.editor.clip(), this.editor.battleClipFile());
      if(!items.contains(entry)) {
        items.add(0, entry);
      }
      this.battleClipBox.setValue(entry);
    } finally {
      this.clipSyncing = false;
    }
  }

  /** Test hook: the entry the Battle Clip box currently shows. */
  BattleAssetCatalog.BattleClipEntry shownClipEntry() {
    return this.battleClipBox.getValue();
  }

  boolean baselineSelectorEnabled() {
    return !this.baselineBox.isDisabled();
  }

  void refresh() {
    this.battleTimingList.getItems().clear();
    if(this.editor.clip() == null) {
      this.battleMetaLabel.setText("Static pose (" + this.editor.rig().character + ", bind v" + this.editor.rig().bindVersion + ")"
        + (this.editor.rig().calibrationFingerprint.isEmpty() ? "" : "\nRig calibration: " + this.editor.rig().calibrationFingerprint));
      this.battleRootMotionBox.setSelected(!this.editor.pose().ground);
      return;
    }
    this.battleRootMotionBox.setSelected(!this.editor.pose().ground);
    final StringBuilder meta = new StringBuilder();
    meta.append("Domain: ").append(this.editor.clip().domain)
      .append(" | Char: ").append(this.editor.clip().character)
      .append(" (bind v").append(this.editor.rig().bindVersion).append(")\n");
    if(!this.editor.rig().calibrationFingerprint.isEmpty()) {
      meta.append("Rig calibration: ").append(this.editor.rig().calibrationFingerprint).append('\n');
    }
    if(!this.editor.clip().additionId.isEmpty()) {
      meta.append("Addition: ").append(this.editor.clip().additionId).append(" | ");
    }
    if(!this.editor.clip().battleClipType.isEmpty()) {
      meta.append("Type: ").append(this.editor.clip().battleClipType).append(" | ");
    }
    if(!this.editor.clip().drgnDir.isEmpty()) {
      meta.append("DRGN: ").append(this.editor.clip().drgnDir).append(" | ");
    }
    if(this.editor.clip().slot >= 0) {
      meta.append("Slot: ").append(this.editor.clip().slot).append(" | ");
    }
    meta.append(String.format("Keys: %d | Frames: %d @ %.1f fps", this.editor.clip().keyframeCount(), this.editor.clip().totalFrames, this.editor.clip().fps));
    meta.append('\n').append(ProductionBaseline.describe(this.editor.clip()));
    meta.append(this.editor.clip().usesDualQuaternionSkinning()
      ? "\nStudio deformation: dual quaternion (DQS)"
      : "\nStudio deformation: linear blend (LBS)");
    meta.append("\nStudio timing uses the selected playback range. Fractional poses are interpolated previews. Battle scripts control clip changes and loop timing.");
    if(this.editor.selectedWeapon() != null && this.editor.selectedWeapon().replaysAsRigidProp() && !this.editor.selectedWeapon().imported && (this.editor.rig().bindVersion == 3 || (this.editor.rig().bindVersion == 2 && "dart".equalsIgnoreCase(this.editor.rig().character))) && !this.editor.rig().imported) {
      meta.append(this.editor.clip().isProduction()
        ? "\nBlended estimates native carry across the shaft using the captured holder. The game also limits grip travel at the shaft ends and recalculates wrist reach. Grip constraints are Studio authoring tools. Bake their result to replay it."
        : "\nBlended uses decoded weapon samples. A matching Production capture is needed to estimate native carry and check the holder. The game recalculates wrist reach.");
    }
    if(this.editor.clip().isProduction()) {
      for(final String w : ProductionBaseline.validate(this.editor.clip(), this.editor.rig(), this.editor.selectedWeapon(), null, null).warnings()) {
        meta.append("\n! ").append(w);
      }
    }
    this.baselineUpdating = true;
    this.baselineBox.setValue(this.editor.clip().isProduction() ? "Production" : "Native");
    final boolean noSibling = this.editor.battleClipFile() == null || !Files.isRegularFile(ProductionBaseline.siblingFile(this.editor.battleClipFile())) || ProductionBaseline.siblingFile(this.editor.battleClipFile()).equals(this.editor.battleClipFile());
    this.baselineBox.setDisable(noSibling);
    this.baselineNote.setText(noSibling ? (this.editor.clip().isProduction() ? "The native reference is unavailable for this animation."
      : "Production capture unavailable. Studio is showing the native reference.") : "");
    this.baselineNote.setVisible(noSibling);
    this.baselineNote.setManaged(noSibling);
    this.baselineUpdating = false;
    final BattleAssetCatalog.BattleCharacter selectedChar = this.battleCharBox.getValue();
    this.syncClipSelector(selectedChar != null ? selectedChar.id() : null);
    this.battleMetaLabel.setText(meta.toString());

    for(int i = 0; i < this.editor.clip().keyframeCount(); i++) {
      final StudioClip.Keyframe kf = this.editor.clip().keyframes.get(i);
      final float[] ro = kf.pose.rootOffset;
      this.battleTimingList.getItems().add(String.format("k%02d  %.3fs  root=(%+.2f, %+.2f, %+.2f)m",
        kf.index, kf.timeSec, ro[0], ro[1], ro[2]));
    }
    this.editor.updateTrajectoryOverlay();
  }
}
