package legend.game.posestudio;

import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.stage.FileChooser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static legend.game.posestudio.PoseStudioView.configuredCorrectionsDir;
import static legend.game.posestudio.PoseStudioView.mkAlert;

/** File choosers, overwrite/recovery prompts, and game-correction export for the Studio editor. */
final class StudioProjectDialogs {
  private final PoseStudioView editor;
  private final Path saveDir;

  StudioProjectDialogs(final PoseStudioView editor, final Path saveDir) {
    this.editor = editor;
    this.saveDir = saveDir;
  }

  static Path normalizeProjectPath(final Path chosen) {
    return normalizeAuthoringPath(chosen, ".animproj");
  }

  static Path normalizeAuthoringPath(final Path chosen, final String extension) {
    final String suffix = extension + ".json";
    final String filename = chosen.getFileName().toString();
    final String lower = filename.toLowerCase(java.util.Locale.ROOT);
    if(lower.endsWith(suffix) && (Files.isRegularFile(chosen) || !lower.endsWith(extension + suffix) && !lower.endsWith(suffix + suffix))) {
      return chosen;
    }
    final String trailingDocumentExtensions = "(?i)(?:" + java.util.regex.Pattern.quote(extension) + "|\\.json|\\.)+$";
    final String stem = filename.replaceFirst(trailingDocumentExtensions, "");
    return chosen.resolveSibling((stem.isEmpty() ? "Untitled" : stem) + suffix);
  }

  static String exportUseText(final boolean imported, final boolean battle, final Path file, final Path configured, final String character) {
    final String packaged = "To use it in the game: in the Package tab, select it under Include Saved Corrections, build and activate the replacement package, then restart Play HD.";
    if(!battle) {
      return "The game does not load field corrections from a folder. " + (imported ? packaged : "A field correction reaches the game only inside a built and activated package.");
    }
    final Path parent = file.toAbsolutePath().normalize().getParent();
    final Path root = configured == null ? null : configured.toAbsolutePath().normalize();
    final boolean searched = root != null && (parent.equals(root) || parent.equals(root.resolve(character)));
    if(imported && !searched) {
      return "The game does not read the file from this folder. " + packaged;
    }
    if(root == null) {
      return "No game corrections folder is configured in Studio. Move the file into the corrections folder of your game environment, then restart the game.";
    }
    if(!searched) {
      return "The game does not look in this folder. Move the file to " + root + " and restart the game.";
    }
    if(!loadableCorrectionName(file)) {
      return "The game requires the lowercase .animcorr.json extension. Rename this export before restarting the game.";
    }
    final Path off = root.resolveSibling("corrections.disabled");
    if(Files.exists(off)) {
      return "Loose corrections are turned off by " + off + ". Remove it, then restart the game.";
    }
    return "The game loads this battle correction from its corrections folder at the next launch"
      + (imported ? " while the matching replacement is active, even though it is not in the package." : ". No package is needed.");
  }

  static String projectFilename(final String character, final String animation, final StudioClip clip) {
    final String domain = clip.isBattle() ? "battle" : "field";
    final String described = correctionFilename("x", animation, clip);
    final String rest = described.substring(2, described.length() - ".animcorr.json".length()).replaceFirst("^" + domain + "-", "");
    return filenamePart(character.replaceFirst("^imported-character-", "")) + "-" + domain + "-" + rest + ".animproj.json";
  }

  static String correctionFilename(final String character, final String animation, final StudioClip clip) {
    final String fallbackFingerprint = clip.keyframeFingerprint.isEmpty() ? clip.clipSha : clip.keyframeFingerprint;
    final String identity = clip.isBattle() && clip.slot >= 0 ? "-slot" + clip.slot
      : !clip.isBattle() && clip.cut >= 0 && clip.scene >= 0 && clip.slot >= 0
        ? "-cut" + clip.cut + "-scene" + clip.scene + (clip.fieldActorSlot() < 0 ? "" : "-actor" + clip.fieldActorSlot()) + "-slot" + clip.slot
        : fallbackFingerprint.isEmpty() ? "" : "-" + fallbackFingerprint.substring(0, Math.min(12, fallbackFingerprint.length()));
    final String label = animation.replaceFirst("(?i)\\s*\\(slot \\d+\\)$", "");
    return filenamePart(character) + "-" + filenamePart(label) + identity + ".animcorr.json";
  }

  static boolean inCorrectionsDirectory(final Path file, final Path configured) {
    if(configured == null) {
      return false;
    }
    try {
      return file.toRealPath().startsWith(configured.toRealPath());
    } catch(final IOException e) {
      return false;
    }
  }

  private static String filenamePart(final String label) {
    final String sanitized = label.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    return sanitized.isEmpty() ? "animation" : sanitized;
  }

  private static boolean loadableCorrectionName(final Path file) {
    return file.getFileName().toString().endsWith(".animcorr.json");
  }

  boolean saveProjectAs() {
    if(this.editor.clip() == null) return false;
    final FileChooser fc = new FileChooser();
    fc.setTitle("Save Animation Project As");
    fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LOD Character Studio Project (*.animproj.json)", "*.animproj.json"));
    fc.setInitialFileName(this.suggestedProjectName());
    final Path dir = this.editor.currentProjectFile() != null && this.editor.currentProjectFile().toAbsolutePath().getParent() != null ? this.editor.currentProjectFile().toAbsolutePath().getParent() : this.saveDir;
    if(Files.isDirectory(dir)) fc.setInitialDirectory(dir.toFile());
    final java.io.File chosen = fc.showSaveDialog(this.editor.documentWindow());
    if(chosen == null) {
      this.editor.say("Save cancelled");
      return false;
    }
    Path out = normalizeProjectPath(chosen.toPath());
    final String expected;
    try {
      expected = this.editor.projectDestinationRevision(out);
    } catch(final IOException e) {
      this.editor.say("Project save failed: " + e.getMessage());
      return false;
    }
    if(!expected.isEmpty()) {
      final Alert ask = mkAlert(Alert.AlertType.CONFIRMATION, out.toAbsolutePath() + "\nalready exists. Replace it with the current project?", ButtonType.OK, ButtonType.CANCEL);
      ask.setHeaderText("Overwrite existing project?");
      if(ask.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
        this.editor.say("Save cancelled: existing file kept");
        return false;
      }
    }
    return this.editor.saveProjectChecked(out, expected);
  }

  String suggestedProjectName() {
    return this.editor.currentProjectFile() != null ? this.editor.currentProjectFile().getFileName().toString()
      : projectFilename(this.editor.rig().character, this.editor.friendlyClipName(), this.editor.clip());
  }

  void chooseAndLoadProject() {
    final FileChooser fc = new FileChooser();
    fc.setTitle("Open Project");
    fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LOD Character Studio Project (*.animproj.json)", "*.animproj.json"));
    if(Files.isDirectory(this.saveDir)) fc.setInitialDirectory(this.saveDir.toFile());
    final java.io.File chosen = fc.showOpenDialog(this.editor.documentWindow());
    if(chosen != null) {
      this.editor.openSelectedProject(chosen.toPath());
    }
  }

  void chooseRecovery() {
    if(!Files.isDirectory(this.editor.recoveryDirectory())) {
      this.editor.say("No recovery snapshots in " + this.editor.recoveryDirectory());
      return;
    }
    final FileChooser chooser = new FileChooser();
    chooser.setTitle("Recover Interrupted Session");
    chooser.setInitialDirectory(this.editor.recoveryDirectory().toFile());
    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Animation recovery snapshots", "*.animproj.json", "*.animproj.json.previous"));
    final java.io.File file = chooser.showOpenDialog(this.editor.documentWindow());
    if(file != null) {
      this.editor.openRecoverySnapshot(file.toPath(), false);
    }
  }

  void choosePreviousProject() {
    final FileChooser chooser = new FileChooser();
    chooser.setTitle("Recover Previous Project");
    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Previous project saves (*.animproj.json.previous)", "*.animproj.json.previous"));
    final Path directory = this.editor.currentProjectFile() == null ? this.saveDir : this.editor.currentProjectFile().toAbsolutePath().getParent();
    if(Files.isDirectory(directory)) {
      chooser.setInitialDirectory(directory.toFile());
    }
    final java.io.File file = chooser.showOpenDialog(this.editor.documentWindow());
    if(file != null) {
      this.editor.openRecoverySnapshot(file.toPath(), true);
    }
  }

  void chooseCorrectionImport() {
    final FileChooser chooser = new FileChooser();
    chooser.setTitle("Import Game Correction");
    chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Game corrections (*.animcorr.json)", "*.animcorr.json"));
    final Path directory = configuredCorrectionsDir();
    if(directory != null && Files.isDirectory(directory)) {
      chooser.setInitialDirectory(directory.toFile());
    }
    final java.io.File file = chooser.showOpenDialog(this.editor.documentWindow());
    if(file != null) {
      this.editor.importGameCorrection(file.toPath(), true);
    }
  }

  void exportCorrectionFile() {
    final String problem = ReplaySupport.correctionProblem(this.editor.rig(), this.editor.clip(), this.editor.selectedWeapon());
    if(problem != null) {
      this.editor.say("Export for the Game is unavailable. " + problem);
      return;
    }
    if(this.editor.correctionLayer().keyframes.isEmpty()) {
      this.editor.say("Nothing to export: there are no corrective keys");
      final Alert none = mkAlert(Alert.AlertType.INFORMATION, "There are no corrective keys to export. Add or bake keys first." + this.editor.uncommittedDraftNote(), ButtonType.OK);
      none.setHeaderText("Export Correction");
      none.showAndWait();
      return;
    }
    java.util.List<String> sharedAdditions = java.util.List.of();
    if(this.editor.clip() != null && this.editor.clip().isBattle() && !this.editor.clip().keyframeFingerprint.isEmpty()) {
      final Path wsRoot = BattleAssetCatalog.findWorkspaceRoot(this.editor.rig().rigDir);
      sharedAdditions = BattleTimelineResolver.sharedAdditionNames(wsRoot, this.editor.rig().character, this.editor.clip().keyframeFingerprint);
      if(sharedAdditions.size() > 1) {
        final String msg = "This native battle animation clip is shared identically across " + sharedAdditions.size()
          + " Additions for " + this.editor.rig().character + ":\n\n  • " + String.join("\n  • ", sharedAdditions)
          + "\n\nPersistent battle corrections are matched by decoded animation fingerprint, so exporting this correction will apply to ALL of the Additions listed above whenever this shared animation plays.\n\nProceed with export?";
        final Alert scopeAlert = mkAlert(Alert.AlertType.CONFIRMATION, msg, ButtonType.OK, ButtonType.CANCEL);
        scopeAlert.setHeaderText("Shared native animation scope");
        if(scopeAlert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
          this.editor.say("Export cancelled after shared animation scope disclosure.");
          return;
        }
      }
    }
    final FileChooser fc = new FileChooser();
    fc.setTitle("Export for the Game");
    fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LOD Character Studio Correction (*.animcorr.json)", "*.animcorr.json"));
    fc.setInitialFileName(correctionFilename(this.editor.rig().character, this.editor.friendlyClipName(), this.editor.clip()));
    final Path configured = configuredCorrectionsDir();
    final Path exportRoot = configured == null ? Path.of(System.getProperty("user.home"), "HD Pose Studio", "corrections") : configured;
    try {
      final Path characterDir = exportRoot.resolve(filenamePart(StudioFolders.nativeName(this.editor.rig())));
      AuthoringFile.requireUserDestination(characterDir.resolve(fc.getInitialFileName()));
      Files.createDirectories(characterDir);
      fc.setInitialDirectory(characterDir.toFile());
    } catch(final IOException e) {
      this.editor.say("Cannot use the default corrections folder. Choose another location. " + e.getMessage());
    }
    final java.io.File chosen = fc.showSaveDialog(this.editor.documentWindow());
    if(chosen == null) {
      this.editor.say("Export cancelled");
      return;
    }
    final Path out = normalizeAuthoringPath(chosen.toPath(), ".animcorr").toAbsolutePath().normalize();
    final String expected;
    try {
      expected = AuthoringFile.read(out).revision();
    } catch(final IOException e) {
      this.editor.say("Export correction failed: " + e.getMessage());
      return;
    }
    if(!expected.isEmpty()) {
      final Alert ask = mkAlert(Alert.AlertType.CONFIRMATION, out.toAbsolutePath() + "\nalready exists. Replace it?", ButtonType.OK, ButtonType.CANCEL);
      ask.setHeaderText("Overwrite existing correction?");
      if(ask.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
        this.editor.say("Export cancelled: existing file kept");
        return;
      }
    }
    final StudioProjectIO.ExportResult r;
    try {
      r = StudioProjectIO.exportCorrection(this.editor.rig(), this.editor.clip(), this.editor.correctionLayer(), this.editor.selectedWeapon(), this.editor.correctionScope(), out, expected);
    } catch(final IOException e) {
      this.editor.say("Export correction failed: " + e.getMessage());
      return;
    }
    if(r != null) {
      final String activation = exportUseText(this.editor.rig().imported, this.editor.clip().isBattle(), r.file(), configured,
        filenamePart(this.editor.rig().imported ? this.editor.rig().importedNativeCharacter : this.editor.rig().character));
      final String affected = sharedAdditions.size() > 1 ? "\nApplies whenever the shared animation plays in " + String.join(", ", sharedAdditions) + "." : "";
      final ButtonType folder = new ButtonType("Open Folder");
      final Alert done = mkAlert(Alert.AlertType.INFORMATION,
        this.editor.rig().character + " · " + this.editor.friendlyClipName() + "\n" + r.file() + "\n\n" + activation + affected
          + "\n\nUse Save or Save As to keep your editable work." + this.editor.uncommittedDraftNote(), folder, ButtonType.OK);
      this.editor.say("Game correction exported. " + activation);
      done.setHeaderText("Game correction exported");
      if(done.showAndWait().orElse(ButtonType.OK) == folder) {
        try {
          java.awt.Desktop.getDesktop().open(r.file().getParent().toFile());
        } catch(final IOException | RuntimeException e) {
          this.showDocumentFailure("Could not open the folder. " + r.file().getParent());
        }
      }
    }
  }

  void showDocumentFailure(final String text) {
    this.editor.say(text);
    if(this.editor.documentWindow() != null && this.editor.documentWindow().isShowing()) {
      final Alert problem = mkAlert(Alert.AlertType.ERROR, text, ButtonType.OK);
      problem.initOwner(this.editor.documentWindow());
      problem.setHeaderText(null);
      problem.showAndWait();
    }
  }

  boolean confirmRecovery(final Path path, final String originalProject, final int keys, final boolean recoverPrevious) {
    final ButtonType recover = new ButtonType("Recover", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
    final boolean previous = path.getFileName().toString().endsWith(".previous");
    final String original = originalProject.isEmpty() ? "Unsaved project" : StudioDocumentAssets.filename(originalProject);
    final Alert dialog = mkAlert(Alert.AlertType.CONFIRMATION,
      (previous ? "Previous snapshot: " : "Snapshot: ") + path.getFileName() + "\n"
        + "Original project: " + original + "\n"
        + "\nUse Save As to choose where to save the recovered project.", recover, ButtonType.CANCEL);
    dialog.initOwner(this.editor.documentWindow());
    dialog.setTitle(recoverPrevious ? "Recover Previous Project" : "Recover Interrupted Session");
    dialog.setHeaderText("Recover " + keys + (keys == 1 ? " corrective key?" : " corrective keys?"));
    return dialog.showAndWait().orElse(ButtonType.CANCEL) == recover;
  }
}
