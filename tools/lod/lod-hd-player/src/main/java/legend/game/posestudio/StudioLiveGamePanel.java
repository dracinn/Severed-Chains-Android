package legend.game.posestudio;

import javafx.geometry.Insets;
import javafx.scene.Group;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static legend.game.posestudio.PoseStudioView.WEAPON;
import static legend.game.posestudio.PoseStudioView.mkAlert;
import static legend.game.posestudio.PoseStudioView.tip;

/** Owns the Live Game panel, observation mode, connection, preview, capture and follow state. */
final class StudioLiveGamePanel {
  private final PoseStudioView editor;

  StudioLiveGamePanel(final PoseStudioView editor) {
    this.editor = editor;
  }

  Group observationScene() {
    return this.liveObservation.scene();
  }

  void closeObservation() {
    this.liveObservation.close();
  }

  LiveSnapshot snapshot() {
    return this.liveStatus.state() == LiveGameClient.State.CONNECTED ? this.liveSnap : null;
  }

  boolean hasConnection() {
    return this.liveStatus.state() == LiveGameClient.State.CONNECTED
      || this.liveStatus.state() == LiveGameClient.State.CONNECTING
      || this.liveClient != null && this.liveClient.isRunning();
  }

  void reconnectFrom(final StudioLiveGamePanel previous) {
    this.liveSessionFile = previous.liveSessionFile;
    this.liveChosenGame = previous.liveChosenGame;
    this.liveSessionField.setText(this.liveSessionFile == null ? "" : this.liveSessionFile.toString());
    this.editor.selectInspectorTab(PoseStudioView.InspectorTab.LIVE_GAME);
    this.liveConnect();
  }

  void captureInstance(final String instanceId) {
    this.liveSelectedId = instanceId;
    this.liveCaptureNow();
    this.editor.selectInspectorTab(PoseStudioView.InspectorTab.LIVE_GAME);
  }

  boolean isObserving() {
    return this.observing;
  }

  // ================= Phase 11A: Live Game (read-only connection to a development game; changes nothing in the editor and nothing in the game) =================

  private LiveGameClient liveClient;
  /** The session file the user chose (launch option or the Advanced box), or null = automatic discovery of the running game (Phase 11B). */
  private Path liveSessionFile = launchSessionFile();
  /** Automatic discovery: where the games register, the latest scan, and the game the user picked when several run. */
  private Path liveRegistryDir = SessionDiscovery.defaultRegistryDir();
  private volatile SessionDiscovery.Result liveDiscovery = new SessionDiscovery.Result(java.util.List.of(), java.util.List.of());
  private volatile Path liveChosenGame;
  private final ComboBox<String> liveGameBox = new ComboBox<>();
  /** Phase 11B preview and capture state (all written on the JavaFX thread or volatile). */
  private volatile LiveGameClient.PreviewEvent livePreviewEvent;
  private volatile long livePreviewSentRevision;
  private volatile String livePreviewInstance = "";
  private long livePreviewTargetGeneration;
  private long liveRestoreRequestedNanos;
  private final Object liveCallbacks = new Object();
  private long liveConnectionGeneration;
  private volatile com.google.gson.JsonObject liveCapture;
  private volatile String liveCaptureMessage = "";
  private final Label livePreviewStatus = new Label();
  private final Label liveCaptureStatus = new Label();
  private final Button btnLivePreview = new Button("Preview in Game");
  private final Button btnLiveRestore = new Button("Restore Game Baseline");
  private final Button btnLiveCapture = new Button("Capture Current Pose");
  private final Button btnLiveImport = new Button("Import Captured Pose as Key...");
  /** Phase 11C: follow the game's rendered key, pause, resume and step the game. */
  private final CheckBox liveFollowBox = new CheckBox("Follow game animation");
  private final Button btnLiveStopFollow = new Button("Stop following");
  private final Button btnLivePause = new Button("Pause game");
  private final Button btnLiveResume = new Button("Resume game");
  private final Button btnLiveStepKey = new Button("Step forward (1 key)");
  private final Button btnLiveStepTick = new Button("Step 1 tick");
  private final Label liveFollowStatus = new Label();
  private final Label liveGameStatus = new Label();
  private final Label liveSyncInfo = new Label();
  private volatile LiveGameClient.GameEvent liveGameEvent;
  private String liveFollowSuspended = "";
  private long liveFollowMoves;
  private float liveFollowLastKey = -1f;
  private volatile LiveGameClient.Status liveStatus = new LiveGameClient.Status(LiveGameClient.State.DISCONNECTED, "Not connected.", "", false, "", "", 0, java.util.List.of());
  private volatile LiveSnapshot liveSnap;
  private String liveSelectedId;
  private final java.util.concurrent.atomic.AtomicBoolean livePending = new java.util.concurrent.atomic.AtomicBoolean();
  private final Label liveStatusLabel = new Label("Not connected.");
  private final Label liveMessage = new Label();
  private final Label liveCharacter = new Label();
  private final Label liveAnimation = new Label();
  private final Label liveLatchedLabel = new Label();
  private final Label liveModeLabel = new Label("Animation Editing");
  private final Label liveKey = new Label();
  private final Label liveCompat = new Label();
  private final Label liveTiming = new Label();
  private final Label liveDiag = new Label();
  private final Button btnLiveConnect = new Button("Connect");
  private final Button btnLiveDisconnect = new Button("Disconnect");
  private final Button btnLivePin = new Button("Pin Current Animation");
  private final Button btnLiveOpenTimeline = new Button("Open Selected Animation for Editing");
  private final Button btnLiveEditCurrent = new Button("Edit Current In-Game Animation");
  private final Button btnLiveObserve = new Button("Return to Live Observation");
  private final Button btnLiveResumeEditing = new Button("Resume Editing");
  private final ComboBox<LiveSnapshot.Instance> liveRecentBox = new ComboBox<>();
  private final ComboBox<BattleTimelineResolver.PreparedPhase> livePhaseBox = new ComboBox<>();
  private VBox livePhaseSubBox;
  private final LiveObservation liveObservation = new LiveObservation();
  private boolean observing;
  private String livePhaseFamily = "";
  private String liveHistorySession = "";
  private LiveSnapshot.Instance livePhaseTarget;
  private final Button btnLivePinRecent = new Button("Pin Recent");
  private static final int LIVE_RECENT_MAX = 12;
  private final java.util.Map<String, java.util.List<LiveSnapshot.Instance>> liveRecentByChar = new java.util.LinkedHashMap<>();
  private volatile LiveSnapshot.Instance liveLatched;
  private final ComboBox<String> liveInstanceBox = new ComboBox<>();
  private final javafx.scene.control.TextField liveSessionField = new javafx.scene.control.TextField();
  /** Test seam: builds the client (default: the real one). */
  private java.util.function.BiFunction<Path, LiveGameClient.Listener, LiveGameClient> liveClientFactory = (p, l) -> new LiveGameClient(p, l, 250);
  /** Test seam: builds the client that discovers the game by itself (default: the real one). */
  private java.util.function.BiFunction<LiveGameClient.SessionResolver, LiveGameClient.Listener, LiveGameClient> liveAutoClientFactory = (r, l) -> new LiveGameClient(r, l, 250);

  /** The session file named at launch ({@code -Dposestudio.liveSession}, the launcher's {@code -LiveSession}), or null: Studio then finds the running game by itself. */
  static Path launchSessionFile() {
    final String p = System.getProperty("posestudio.liveSession");
    return p != null && !p.isBlank() ? Path.of(p) : null;
  }

  VBox buildLiveTab() {
    this.liveStatusLabel.setStyle("-fx-font-weight: bold;");
    this.btnLiveConnect.setTooltip(tip("Connect to the development game that is running with the live bridge. Studio finds it by itself; connecting changes nothing in the game or in your work here."));
    this.btnLiveDisconnect.setTooltip(tip("Close the connection. A preview you started is removed and the game shows its production animation again."));
    this.btnLivePreview.setTooltip(tip("Show your corrective keys on the character in the running game, temporarily. Nothing is saved to the game: Restore, Disconnect or closing Studio puts the production animation back."));
    this.btnLiveRestore.setTooltip(tip("Remove the preview. The game returns to its active baseline, including an installed correction when one applies."));
    this.btnLiveCapture.setTooltip(tip("Ask the game for the pose it is drawing right now for the chosen character. Nothing is added to your animation until you import it."));
    this.btnLiveImport.setTooltip(tip("Add the captured pose as a corrective key at the playhead. You are asked first; nothing changes before you confirm."));
    this.btnLivePreview.setOnAction(e -> this.livePreviewInGame());
    this.btnLiveRestore.setOnAction(e -> this.liveRestoreProduction());
    this.btnLiveCapture.setOnAction(e -> this.liveCaptureNow());
    this.btnLiveImport.setOnAction(e -> this.liveImportCaptured());
    this.liveGameBox.setPromptText("Which game?");
    this.liveGameBox.setTooltip(tip("More than one development game is running with the live bridge. Choose the one to connect to."));
    this.liveGameBox.setOnAction(e -> {
      if(!this.editor.controlEventsSuppressed() && this.liveGameBox.getValue() != null) {
        for(final SessionDiscovery.Candidate c : this.liveDiscovery.live()) {
          if(c.label().equals(this.liveGameBox.getValue())) {
            this.liveChosenGame = c.file();
          }
        }
      }
    });
    this.btnLiveConnect.setOnAction(e -> {
      if(this.editor.clip() == null) {
        this.setObserving(true);
      }
      this.liveConnect();
    });
    this.btnLiveDisconnect.setOnAction(e -> this.liveDisconnect());
    this.btnLivePin.setTooltip(tip("Pin the character's currently playing animation so rapid game transitions do not lose your selection."));
    this.btnLiveOpenTimeline.setTooltip(tip("Open the prepared timeline for the selected phase, recent animation or current animation."));
    this.liveRecentBox.setPromptText("Choose an animation");
    this.liveRecentBox.setTooltip(tip("Choose an animation you saw earlier in this battle session."));
    this.liveRecentBox.setConverter(new javafx.util.StringConverter<>() {
      @Override public String toString(final LiveSnapshot.Instance value) { return value == null ? "" : liveRecentLabel(value); }
      @Override public LiveSnapshot.Instance fromString(final String value) { return null; }
    });
    this.liveRecentBox.setOnAction(e -> {
      if(!this.editor.controlEventsSuppressed()) {
        this.livePhaseFamily = "";
        this.refreshLive();
      }
    });
    this.livePhaseBox.setPromptText("Choose an Addition phase");
    this.livePhaseBox.setConverter(new javafx.util.StringConverter<>() {
      @Override public String toString(final BattleTimelineResolver.PreparedPhase phase) {
        if(phase == null) {
          return "";
        }
        final boolean observed = livePhaseObserved(phase);
        return "Phase " + phase.number() + " (slot " + phase.slot() + ") · " + (observed ? "Observed" : "Prepared");
      }
      @Override public BattleTimelineResolver.PreparedPhase fromString(final String value) { return null; }
    });
    this.btnLivePinRecent.setTooltip(tip("Pin the selected animation from the recent history without changing your open editor project."));
    this.btnLivePin.setOnAction(e -> this.livePinCurrent());
    this.btnLiveOpenTimeline.setOnAction(e -> this.liveOpenSelection());
    this.btnLiveEditCurrent.setOnAction(e -> this.openObservedTimeline(this.liveSelected(this.liveSnap), null));
    this.btnLiveObserve.setOnAction(e -> this.setObserving(true));
    this.btnLiveResumeEditing.setOnAction(e -> this.setObserving(false));
    this.btnLivePinRecent.setOnAction(e -> this.livePinRecent());
    this.liveInstanceBox.setTooltip(tip("Which character in the game to look at."));
    this.liveInstanceBox.setOnAction(e -> {
      if(!this.editor.controlEventsSuppressed() && this.liveInstanceBox.getValue() != null) {
        final LiveSnapshot s = this.liveSnap;
        if(s != null) {
          for(final LiveSnapshot.Instance i : s.instances()) {
            if(this.liveInstanceLabel(i).equals(this.liveInstanceBox.getValue())) {
              if(!i.id().equals(this.liveSelectedId)) {
                this.restoreBeforeLiveChange();
                this.liveLatched = null;
                this.liveCapture = null;
                this.liveCaptureMessage = "";
                this.livePreviewEvent = null;
                this.livePhaseFamily = "";
                this.liveRecentBox.setValue(null);
              }
              this.liveSelectedId = i.id();
              if(this.editor.clip() == null && !this.observing) {
                this.setObserving(true);
              }
              break;
            }
          }
          this.refreshLive();
        }
      }
    });
    this.liveSessionField.setText(this.liveSessionFile == null ? "" : this.liveSessionFile.toString());
    this.liveSessionField.setPromptText("automatic: leave empty to find the running game");
    this.liveSessionField.setTooltip(tip("Leave empty and Studio finds the running game by itself. Paste a session file only to connect to one particular game."));
    // The box is applied on Enter, when it loses focus, and always when Connect is pressed (a pasted path used to be ignored until Enter).
    this.liveSessionField.setOnAction(e -> this.applyLiveSessionFieldText());
    this.liveSessionField.focusedProperty().addListener((o, was, now) -> {
      if(!now) {
        this.applyLiveSessionFieldText();
      }
    });
    final Label sessionLabel = new Label("Session file (optional):");
    final FlowPane buttons = new FlowPane(6, 4, this.btnLiveConnect, this.btnLiveDisconnect);
    final FlowPane modeButtons = new FlowPane(6, 4, this.btnLiveObserve, this.btnLiveResumeEditing);
    final FlowPane previewButtons = new FlowPane(6, 4, this.btnLivePreview, this.btnLiveRestore);
    final FlowPane captureButtons = new FlowPane(6, 4, this.btnLiveCapture, this.btnLiveImport);
    final Label phaseSubLabel = new Label("Choose phase (optional)");
    phaseSubLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #3d4a5a;");
    this.livePhaseSubBox = new VBox(3, phaseSubLabel, this.livePhaseBox);
    this.livePhaseSubBox.setPadding(new Insets(0, 0, 0, 14));
    this.livePhaseSubBox.setVisible(false);
    this.livePhaseSubBox.setManaged(false);
    this.liveGameBox.setVisible(false);
    this.liveGameBox.setManaged(false);
    final FlowPane followButtons = new FlowPane(6, 4, this.liveFollowBox, this.btnLiveStopFollow);
    final FlowPane gameButtons = new FlowPane(6, 4, this.btnLivePause, this.btnLiveResume, this.btnLiveStepKey, this.btnLiveStepTick);
    this.liveFollowBox.setTooltip(tip("Move the playhead to where the game is in the animation, while the game plays the animation loaded here. It only moves the playhead: no key is created, changed or deleted, and your animation is not replaced."));
    this.liveFollowBox.setOnAction(e -> {
      this.liveFollowSuspended = "";
      this.refreshLive();
    });
    this.btnLiveStopFollow.setTooltip(tip("Stop following the game and go back to editing on your own. Nothing changes in your work."));
    this.btnLiveStopFollow.setOnAction(e -> this.liveStopFollowing());
    this.btnLivePause.setOnAction(e -> this.liveGamePause());
    this.btnLiveResume.setOnAction(e -> this.liveGameResume());
    this.btnLiveStepKey.setOnAction(e -> this.liveGameStep(true));
    this.btnLiveStepTick.setOnAction(e -> this.liveGameStep(false));
    this.liveFollowBox.setText("Follow selected animation's playhead");
    final javafx.scene.control.TitledPane diagnostics = new javafx.scene.control.TitledPane("Live Game diagnostics", new VBox(6, this.liveKey, this.liveTiming, this.liveSyncInfo,
      sessionLabel, this.liveSessionField, new FlowPane(6, 4, this.btnLivePin, this.btnLivePinRecent), this.liveDiag));
    diagnostics.setExpanded(false);
    final Button nativeActors = new Button("Live Actors…");
    nativeActors.setOnAction(event -> PoseStudioApp.showNativeActors(this.editor));
    final VBox box = new VBox(8, this.liveStatusLabel, buttons, this.liveGameBox, this.liveMessage, nativeActors,
      new Label("Live character"), this.liveInstanceBox, this.liveCharacter, this.liveModeLabel, modeButtons,
      this.liveObservation.status(), this.liveAnimation, this.btnLiveEditCurrent, this.liveLatchedLabel,
      new Label("Recently observed animations"), this.liveRecentBox, this.livePhaseSubBox, this.btnLiveOpenTimeline,
      this.liveCompat, previewButtons, this.livePreviewStatus,
      followButtons, this.liveFollowStatus, gameButtons, this.liveGameStatus, captureButtons, this.liveCaptureStatus, diagnostics);
    box.setPadding(new Insets(8));
    for(final Label l : java.util.List.of(this.liveMessage, this.liveCharacter, this.liveAnimation, this.liveLatchedLabel, this.liveKey, this.liveCompat, this.liveTiming, this.liveDiag, this.livePreviewStatus, this.liveCaptureStatus, this.liveFollowStatus, this.liveGameStatus, this.liveSyncInfo)) {
      l.setWrapText(true);
    }
    this.liveCharacter.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
    this.liveCompat.setStyle("-fx-text-fill: #3d4a5a;");
    this.liveDiag.setStyle("-fx-font-family: monospace; -fx-font-size: 11px; -fx-text-fill: #555e6b;");
    this.editor.registerModeControl("live.instance", this.liveInstanceBox);
    this.editor.tag(captureButtons, ExperienceMode.INTERMEDIATE, "live.capture");
    this.editor.registerModeControl("live.follow", followButtons);
    this.editor.registerModeControl("live.followStatus", this.liveFollowStatus);
    this.editor.registerModeControl("live.game", gameButtons);
    this.editor.registerModeControl("live.gameStatus", this.liveGameStatus);
    this.editor.tag(this.btnLiveStepTick, ExperienceMode.INTERMEDIATE, "live.stepTick");
    this.editor.tag(this.liveSyncInfo, ExperienceMode.INTERMEDIATE, "live.sync");
    this.editor.tag(this.liveCaptureStatus, ExperienceMode.INTERMEDIATE, "live.captureStatus");
    this.editor.registerModeControl("live.preview", previewButtons);
    this.editor.registerModeControl("live.previewStatus", this.livePreviewStatus);
    this.livePreviewStatus.setStyle("-fx-text-fill: #1f4f7a;");
    this.editor.tag(diagnostics, ExperienceMode.ADVANCED, "live.diagnosticsPanel");
    this.editor.tag(this.liveTiming, ExperienceMode.ADVANCED, "live.timing");
    this.editor.tag(this.liveDiag, ExperienceMode.ADVANCED, "live.diagnostics");
    this.editor.tag(this.liveSessionField, ExperienceMode.ADVANCED, "live.sessionFile");
    this.editor.tag(sessionLabel, ExperienceMode.ADVANCED, "live.sessionLabel");
    this.editor.registerModeControl("live.status", this.liveStatusLabel);
    this.editor.registerModeControl("live.character", this.liveCharacter);
    this.editor.registerModeControl("live.animation", this.liveAnimation);
    this.editor.registerModeControl("live.key", this.liveKey);
    this.editor.registerModeControl("live.compat", this.liveCompat);
    this.editor.registerModeControl("live.connect", this.btnLiveConnect);
    this.editor.registerModeControl("live.disconnect", this.btnLiveDisconnect);
    this.refreshLive();
    return box;
  }

  void setObserving(final boolean value) {
    if(this.observing == value) {
      return;
    }
    if(value) {
      this.restoreBeforeLiveChange();
    }
    this.observing = value;
    this.liveModeLabel.setText(value ? "Live Observation" : "Animation Editing");
    this.liveFollowBox.setSelected(false);
    this.editor.setLiveObservationUi(value);
    if(!value) {
      this.liveObservation.clear("");
    }
    this.refreshLive();
  }

  /** The path typed or pasted into the session file box, without surrounding quotes ("Copy as path") or spaces; null when empty. */
  static String cleanSessionPathText(final String raw) {
    if(raw == null) {
      return null;
    }
    String t = raw.trim();
    while(t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\"")) || (t.startsWith("'") && t.endsWith("'")))) {
      t = t.substring(1, t.length() - 1).trim();
    }
    return t.isEmpty() ? null : t;
  }

  /** Makes the session file box the file Connect will use. Returns false (with a message) when the text is not a usable path. */
  boolean applyLiveSessionFieldText() {
    final String t = cleanSessionPathText(this.liveSessionField.getText());
    if(t == null) {
      if(this.liveSessionFile != null) {
        this.setLiveSessionFile(null);   // an empty box means automatic discovery (Phase 11B)
      }
      return true;
    }
    final Path p;
    try {
      p = Path.of(t);
    } catch(final java.nio.file.InvalidPathException ex) {
      this.liveStatus = new LiveGameClient.Status(LiveGameClient.State.ERROR, "The session file box does not hold a valid path: " + ex.getReason() + ".", "bad_path", true, "", "", 0, java.util.List.of());
      this.refreshLive();
      return false;
    }
    if(!p.equals(this.liveSessionFile)) {
      this.setLiveSessionFile(p);
    }
    return true;
  }

  /** Points the next connection at another session file (disconnects first). */
  void setLiveSessionFile(final Path p) {
    this.liveDisconnect();
    this.liveSessionFile = p;
    this.liveSessionField.setText(p == null ? "" : p.toString());
  }

  /** Starts the read-only connection. Changes nothing in the editor (animation, keys, playhead, settings stay exactly as they are). */
  void liveConnect() {
    if(this.editor.isDisposed() || this.liveClient != null && this.liveClient.isRunning()) {
      return;
    }
    if(!this.applyLiveSessionFieldText()) {
      return;
    }
    this.liveShutdown();
    this.liveSelectedId = null;
    final long generation = this.liveConnectionGeneration;
    final LiveGameClient.Listener listener = new LiveGameClient.Listener() {
      @Override
      public void onStatus(final LiveGameClient.Status status) {
        publishLive(generation, () -> {
          if(status.state() != LiveGameClient.State.CONNECTED) {
            resetLiveSession();
          }
          liveStatus = status;
        });
      }

      @Override
      public void onSnapshot(final LiveSnapshot snapshot) {
        publishLive(generation, () -> liveSnap = snapshot);
      }

      @Override
      public void onPreview(final LiveGameClient.PreviewEvent event) {
        publishLive(generation, () -> livePreviewEvent = event);
      }

      @Override
      public void onGame(final LiveGameClient.GameEvent event) {
        publishLive(generation, () -> liveGameEvent = event);
      }

      @Override
      public void onCapture(final LiveGameClient.CaptureEvent event) {
        publishLive(generation, () -> {
          liveCapture = event.ok() ? event.capture() : null;
          liveCaptureMessage = event.ok() ? "" : "The game could not capture the pose: " + event.message();
        });
      }
    };
    this.liveClient = this.liveSessionFile != null ? this.liveClientFactory.apply(this.liveSessionFile, listener) : this.liveAutoClientFactory.apply(this::resolveLiveSession, listener);
    this.liveClient.connect();
    this.editor.say("Live Game: connecting.");
  }

  void liveDisconnect() {
    this.liveShutdown();
    this.liveFollowSuspended = "";
    this.liveStatus = new LiveGameClient.Status(LiveGameClient.State.DISCONNECTED, "Not connected.", "", false, "", "", 0, java.util.List.of());
    this.refreshLive();
  }

  private void resetLiveSession() {
    this.liveSnap = null;
    this.liveLatched = null;
    this.livePreviewEvent = null;
    this.livePreviewSentRevision = 0;
    this.livePreviewInstance = "";
    this.livePreviewTargetGeneration = 0;
    this.liveRestoreRequestedNanos = 0;
    this.liveCapture = null;
    this.liveCaptureMessage = "";
    this.liveGameEvent = null;
  }

  private void publishLive(final long generation, final Runnable update) {
    synchronized(this.liveCallbacks) {
      if(this.editor.isDisposed() || generation != this.liveConnectionGeneration) {
        return;
      }
      update.run();
    }
    this.postLiveRefresh();
  }

  /** Ends the worker thread (window close, context switch). Idempotent. */
  void liveShutdown() {
    synchronized(this.liveCallbacks) {
      this.liveConnectionGeneration++;
      this.resetLiveSession();
    }
    final LiveGameClient client = this.liveClient;
    this.liveClient = null;
    if(client != null) {
      client.close();
    }
  }

  private void postLiveRefresh() {
    if(!this.editor.isDisposed() && this.livePending.compareAndSet(false, true)) {
      try {
        javafx.application.Platform.runLater(() -> {
          this.livePending.set(false);
          if(!this.editor.isDisposed()) {
            this.refreshLive();
          }
        });
      } catch(final IllegalStateException toolkitGone) {
        this.livePending.set(false);
      }
    }
  }

  // ---- Phase 11B: automatic discovery, correction preview, pose capture -----------------------------------------------------------------------------

  /**
   * Chooses the session file at every connection attempt (runs on the client's thread): the file the user named, else the one running game found in the registry. Several running games are never resolved by a
   * guess: the user picks one in the Game list (the choice is remembered while it is still running); until then this reports "ambiguous" so the panel asks.
   */
  private Path resolveLiveSession() throws LiveGameClient.SessionException {
    if(this.editor.isDisposed()) {
      throw new LiveGameClient.SessionException("session_closed", "The editor closed.", true);
    }
    if(this.liveSessionFile != null) {
      return this.liveSessionFile;
    }
    final SessionDiscovery.Result r = SessionDiscovery.scan(this.liveRegistryDir, SessionDiscovery.legacySessionFile());
    this.liveDiscovery = r;
    this.postLiveRefresh();
    if(r.live().isEmpty()) {
      throw new LiveGameClient.SessionException("session_missing", "No running game with the live bridge was found" + (r.stale().isEmpty() ? "" : " (" + r.stale().size() + " leftover entr" + (r.stale().size() == 1 ? "y" : "ies") + " of a game that is no longer running " + (r.stale().size() == 1 ? "was" : "were") + " ignored)")
        + ". Start the development game with the live bridge (see Help); Studio connects as soon as it appears.", false);
    }
    if(r.live().size() == 1) {
      return r.live().get(0).file();
    }
    final Path chosen = this.liveChosenGame;
    if(chosen != null && r.live().stream().anyMatch(c -> c.file().equals(chosen))) {
      return chosen;
    }
    throw new LiveGameClient.SessionException("ambiguous_session", "More than one game is running with the live bridge (" + r.live().size() + "). Choose one in the Game list, then press Connect. Studio never picks one for you.", true);
  }

  /** Why Preview in Game cannot run now, in plain words, or null when it can. Never silently does something else. */
  String livePreviewBlocked() {
    return this.livePreviewBlocked(this.liveSnap);
  }

  private String livePreviewBlocked(final LiveSnapshot snapshot) {
    if(this.observing) {
      return "Open an animation for editing before previewing a correction.";
    }
    if(this.editor.clip() != null && !this.editor.clip().isBattle()) {
      return "Only battle animations can be previewed in the game.";
    }
    final String correctionProblem = ReplaySupport.correctionProblem(this.editor.rig(), this.editor.clip(), this.editor.selectedWeapon());
    if(correctionProblem != null) {
      return correctionProblem;
    }
    if(this.editor.correctionScope() != null) {
      final BodyRegion region = this.editor.liveRegion() == null ? BodyRegion.FULL_BODY : this.editor.liveRegion();
      final String scopeProblem = this.editor.replaySupport().scopeProblem(this.editor.correctionScope(), region, this.editor.selected() == WEAPON);
      if(scopeProblem != null) {
        return scopeProblem + ".";
      }
    }
    final LiveGameClient c = this.liveClient;
    if(c == null || this.liveStatus.state() != LiveGameClient.State.CONNECTED) {
      return "connect to the game first.";
    }
    if(!c.supportsPreview()) {
      return "this game does not offer the correction preview (start it with the live bridge of this version).";
    }
    final LiveSnapshot.Instance sel = this.liveSelected(snapshot);
    if(sel == null) {
      return "there is no supported character in the game right now.";
    }
    if(this.editor.rig().imported) {
      final String problem = ReplaySupport.liveImportedProblem(this.editor.rig(), this.editor.clip(), sel);
      if(problem != null) {
        return problem;
      }
    } else if(!sel.character().equalsIgnoreCase(this.editor.rig().character)) {
      return "the game character (" + sel.character() + ") is not the character open here (" + this.editor.rig().character + ").";
    }
    if(!sel.nativeFingerprint().isEmpty() && !this.editor.rig().nativeModelFingerprint.isEmpty()
      && !sel.nativeFingerprint().equals(this.editor.rig().nativeModelFingerprint)) {
      return "The game is using a different native model than the loaded rig.";
    }
    if(this.editor.hasUnsavedFrameEdits()) {
      return this.editor.authoringBlocked();
    }
    if(this.editor.hasRetainedDraft()) {
      return "Return to your retained draft or discard it before previewing.";
    }
    if(this.editor.correctionLayer().keyframes.isEmpty()) {
      return "there are no corrective keys yet: save at least one key (or import a pose) first.";
    }
    return null;
  }

  /** Sends the current corrective keys to the character chosen in the game, temporarily. Nothing is written to the game's files; Restore, Disconnect or closing Studio removes it. */
  void livePreviewInGame() {
    final String why = this.livePreviewBlocked(this.liveSnap);
    if(why != null) {
      this.editor.say("Preview in Game: " + why);
      this.livePreviewEvent = new LiveGameClient.PreviewEvent("blocked", 0, "", "blocked", "Cannot preview: " + why);
      this.refreshLive();
      return;
    }
    if(this.editor.hasUnsavedFrameEdits() && !this.commitDraftForPreview()) {
      return;
    }
    final LiveSnapshot snapshot = this.liveSnap;
    final LiveSnapshot.Instance sel = this.liveSelected(snapshot);
    final com.google.gson.JsonObject payload;
    try {
      payload = StudioProjectIO.buildCorrectionPackage(this.editor.rig(), this.editor.clip(), this.editor.correctionLayer(), this.editor.selectedWeapon(), this.editor.correctionScope());
    } catch(final RuntimeException e) {
      this.editor.say("Preview in Game: the correction could not be built: " + e.getMessage());
      return;
    }
    payload.remove("rig_dir");           // a path on this computer: the game has no use for it and never opens a path it is sent
    payload.remove("native_anim_file");
    final long revision = this.liveClient.nextRevision();
    this.livePreviewEvent = null;
    if(!this.liveClient.submitPreview(snapshot, sel, revision, this.editor.clip().keyframeFingerprint, payload)) {
      this.editor.say("Preview in Game: the connection is busy, try again in a moment.");
      return;
    }
    this.livePreviewSentRevision = revision;
    this.livePreviewInstance = sel.id();
    this.livePreviewTargetGeneration = sel.targetGeneration();
    this.liveRestoreRequestedNanos = 0;
    this.editor.say("Preview sent to " + sel.character() + ".");
    this.refreshLive();
  }

  private boolean commitDraftForPreview() {
    final LiveSnapshot.Instance before = this.liveSelected(this.liveSnap);
    final ButtonType commit = new ButtonType("Commit and Preview", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
    final Alert dialog = mkAlert(Alert.AlertType.CONFIRMATION,
      "Apply this adjustment to the current animation key and preview it in the game?", commit, ButtonType.CANCEL);
    dialog.setTitle("Commit and Preview");
    final var window = this.editor.documentWindow();
    if(window != null) {
      dialog.initOwner(window);
    }
    if(dialog.showAndWait().orElse(ButtonType.CANCEL) != commit) {
      return false;
    }
    final LiveSnapshot.Instance after = this.liveSelected(this.liveSnap);
    if(after == null || before == null || !before.id().equals(after.id()) || before.targetGeneration() != after.targetGeneration()
      || this.livePreviewBlocked(this.liveSnap) != null || !this.editor.hasUnsavedFrameEdits()) {
      this.editor.say("The live target or draft changed. Review the adjustment before previewing.");
      return false;
    }
    this.editor.insertOrUpdateCorrectiveKey();
    return !this.editor.hasUnsavedFrameEdits() && !this.editor.correctionLayer().keyframes.isEmpty();
  }

  /** Removes this Studio's preview: the game shows its production animation again. */
  void liveRestoreProduction() {
    if(!this.requestLiveRestore()) {
      this.editor.say("Restore Game Baseline: not connected, or nothing to restore.");
    }
  }

  private boolean requestLiveRestore() {
    final LiveGameClient c = this.liveClient;
    final LiveSnapshot snapshot = this.liveSnap;
    final LiveSnapshot.Instance sel = this.liveSelected(snapshot);
    final String instanceId = !this.livePreviewInstance.isEmpty() ? this.livePreviewInstance
      : (sel != null && isLivePreviewActive(sel) ? sel.id() : "");
    final long targetGen = !this.livePreviewInstance.isEmpty() ? this.livePreviewTargetGeneration
      : (sel != null ? sel.targetGeneration() : 0);
    if(c == null || !c.controlling() || instanceId.isEmpty()
      || !c.restorePreview(snapshot, instanceId, targetGen)) {
      return false;
    }
    this.livePreviewInstance = instanceId;
    this.livePreviewTargetGeneration = targetGen;
    this.livePreviewSentRevision = 0;
    this.liveRestoreRequestedNanos = System.nanoTime();
    this.editor.say("Restore requested. The game will resume its active baseline.");
    return true;
  }

  private static boolean isLivePreviewActive(final LiveSnapshot.Instance sel) {
    if(sel == null) {
      return false;
    }
    final String state = sel.previewState();
    return "applying".equals(state) || "armed".equals(state) || "submitted".equals(state);
  }

  private void restoreBeforeLiveChange() {
    if(!this.livePreviewInstance.isEmpty() && this.hasConnection()) {
      // Closing the lease reliably clears its overlay even when a restore request is queued or refused.
      this.liveDisconnect();
      this.liveConnect();
    }
  }

  /** Asks the game for the pose it is drawing for the chosen character. Adds nothing to the animation. */
  void liveCaptureNow() {
    final LiveGameClient c = this.liveClient;
    final LiveSnapshot snapshot = this.liveSnap;
    final LiveSnapshot.Instance sel = this.liveSelected(snapshot);
    if(c == null || sel == null || this.liveStatus.state() != LiveGameClient.State.CONNECTED) {
      this.editor.say("Capture Current Pose: connect to the game and choose a character first.");
      return;
    }
    this.liveCapture = null;
    this.liveCaptureMessage = "Asking the game for the pose it is drawing...";
    if(!c.requestCapture(snapshot, sel)) {
      this.liveCaptureMessage = "The connection is busy, try again in a moment.";
    }
    this.refreshLive();
  }

  /** Why the captured pose cannot be imported as a corrective key now, or null. */
  String liveImportBlocked() {
    final com.google.gson.JsonObject c = this.liveCapture;
    if(c == null) {
      return "capture a pose first.";
    }
    if(this.editor.clip() == null) {
      return "load an animation first (a captured pose imports as a corrective key at the playhead).";
    }
    if(this.editor.rig().imported) {
      return "imported characters cannot import live-game captures.";
    }
    final String authoring = this.editor.authoringBlocked();
    if(authoring != null) {
      return authoring;
    }
    if(!c.has("source_sha256") || !this.editor.rig().sourceSha.equals(c.get("source_sha256").getAsString())) {
      return "the pose was captured from a different HD body than the one open here.";
    }
    final String clipFp = c.has("clip") && c.get("clip").isJsonObject() && c.getAsJsonObject("clip").has("fingerprint") ? c.getAsJsonObject("clip").get("fingerprint").getAsString() : "";
    if(this.editor.clip().keyframeFingerprint.isEmpty() || !this.editor.clip().keyframeFingerprint.equals(clipFp)) {
      return "the game was playing a different animation from the one loaded here when it was captured.";
    }
    final StudioCorrectionLayer.Scope scope = this.editor.correctionScope();
    if(scope == StudioCorrectionLayer.Scope.WEAPON_ONLY || scope == StudioCorrectionLayer.Scope.BODY_AND_WEAPON
      || (scope == StudioCorrectionLayer.Scope.SELECTED_JOINTS && this.editor.selected() == WEAPON)
      || (scope == StudioCorrectionLayer.Scope.SELECTED_REGION && (this.editor.liveRegion() == BodyRegion.WEAPON_POS || this.editor.liveRegion() == BodyRegion.WEAPON_ROT))) {
      return "a live capture carries the body only, not the weapon: choose a body scope.";
    }
    return null;
  }

  /** The captured pose as a Studio pose document (body joints and character position only). */
  private String capturedPoseText(final com.google.gson.JsonObject capture) {
    final com.google.gson.JsonObject pose = capture.getAsJsonObject("pose");
    final com.google.gson.JsonObject o = new com.google.gson.JsonObject();
    o.addProperty("version", StudioPose.VERSION);
    o.addProperty("format", "hd-pose-studio");
    o.addProperty("character", this.editor.rig().character);
    o.addProperty("source_sha256", this.editor.rig().sourceSha);
    o.add("joints", pose.getAsJsonObject("joints"));
    o.add("root_offset_m", pose.getAsJsonArray("root_offset_m"));
    o.addProperty("ground", true);
    return o.toString();
  }

  /**
   * The explicit import: adds the captured pose as ONE corrective key at the playhead (what the scope covers only; the rest stays the baseline), refusing to replace a key unless {@code replace}. The Import button
   * asks the user first; capturing alone never touches the animation.
   */
  StudioKeyOps.Result importCapturedPose(final boolean replace) {
    final String why = this.liveImportBlocked();
    if(why != null) {
      this.editor.say("Import Captured Pose refused: " + why);
      return new StudioKeyOps.Result(false, "Import refused: " + why, java.util.List.of(), 0, 0, 0);
    }
    return this.editor.importPoseText(this.capturedPoseText(this.liveCapture), "the live capture", replace);
  }

  private void liveImportCaptured() {
    final String why = this.liveImportBlocked();
    if(why != null) {
      this.editor.say("Import Captured Pose: " + why);
      return;
    }
    final boolean exists = this.editor.correctionLayer().findAt(this.editor.playheadKeyPos(), StudioKeyOps.COLLISION) != null;
    final com.google.gson.JsonObject c = this.liveCapture;
    final String kind = "preview_corrected".equals(c.has("kind") ? c.get("kind").getAsString() : "") ? "with a preview applied (not the production pose)" : "production only";
    final Alert a = mkAlert(Alert.AlertType.CONFIRMATION, String.format("Add the captured pose (%s) as a corrective key at the playhead, key %.1f? Scope: %s.%s", kind, this.editor.playheadKeyPos(), this.editor.correctionScope().label,
      exists ? " A key already exists there: it will be replaced (Undo restores it)." : " Undo removes it."), ButtonType.OK, ButtonType.CANCEL);
    a.setHeaderText("Import the captured pose?");
    if(a.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
      this.editor.say("Import Captured Pose cancelled: nothing was changed.");
      return;
    }
    this.importCapturedPose(exists);
  }

  /** The plain-words preview status for the selected character: what was sent, what the game acknowledged, what it applies. */
  String livePreviewStatusText(final LiveSnapshot.Instance sel) {
    final LiveGameClient.PreviewEvent ev = this.livePreviewEvent;
    final long sent = this.livePreviewSentRevision;
    final String state = sel == null ? "none" : sel.previewState();
    if(ev != null && "lease_lost".equals(ev.kind())) {
      return ev.message();
    }
    if(ev != null && "uncertain".equals(ev.kind())) {
      return ev.message();
    }
    if(sel != null && sent > 0 && sel.previewRejected() == sent && sel.id().equals(this.livePreviewInstance)
      && sel.targetGeneration() == this.livePreviewTargetGeneration && this.liveClient != null && sel.previewRequestOwner().equals(this.liveClient.controllerOwner())) {
      return "The game dropped preview revision " + sent + " before applying it (" + sel.previewRejectionCode() + ").";
    }
    if(ev != null && ("rejected".equals(ev.kind()) || "restore_rejected".equals(ev.kind()) || "control_denied".equals(ev.kind()) || "blocked".equals(ev.kind()))) {
      final String kept = sel != null && ("applying".equals(state) || "armed".equals(state)) ? " The game still reports preview revision " + sel.previewApplied() + "." : "";
      return ("blocked".equals(ev.kind()) ? ev.message() : "The game refused the preview: " + ev.message()) + kept;
    }
    return switch(state) {
      case "applying" -> "Showing in the game (revision " + sel.previewApplied() + ", " + sel.previewFrames() + " frames so far).";
      case "armed" -> "Sent and acknowledged (revision " + sel.previewApplied() + "). The game is waiting for its matching animation.";
      case "submitted" -> "Sent to the game (revision " + sel.previewSubmitted() + "), waiting for it to apply.";
      case "restoring" -> "Restoring the game baseline…";
      case "unsupported" -> sel == null ? "" : "This game does not offer the correction preview.";
      default -> sent > 0 && ev != null && "submitted".equals(ev.kind()) && ev.revision() == sent ? "Accepted by the game (revision " + sent + "); waiting for its next frame to apply it."
        : sent > 0 ? "Sent (revision " + sent + "); waiting for the game's answer."
        : ev != null && "restoring".equals(ev.kind()) ? "Game baseline restored." : "Not previewing. The game is using its active baseline.";
    };
  }

  /** The plain-words capture status. */
  String liveCaptureStatusText() {
    final com.google.gson.JsonObject c = this.liveCapture;
    if(c == null) {
      return this.liveCaptureMessage;
    }
    final String kind = "preview_corrected".equals(c.has("kind") ? c.get("kind").getAsString() : "") ? "with a temporary preview" : "without a temporary preview";
    final float key = c.has("timing") && c.get("timing").isJsonObject() && c.getAsJsonObject("timing").has("key_pos") ? c.getAsJsonObject("timing").get("key_pos").getAsFloat() : -1f;
    final String why = this.liveImportBlocked();
    return String.format("Captured %s at game key %.1f, %s. %s", c.has("character") ? c.get("character").getAsString() : "?", key, kind, why == null ? "It can be imported as a corrective key at the playhead." : "Cannot import: " + why);
  }

  /** Screenshot hook (selftest only): shows a labelled fixture snapshot of the loaded clip as if a game were connected. It is NOT a real game and nothing connects. */
  void selftestLive() {
    final String fp = this.editor.clip() != null ? this.editor.clip().keyframeFingerprint : "";
    final int keys = this.editor.clip() != null ? this.editor.clip().keyframeCount() : 44;
    final LiveSnapshot.Instance i = new LiveSnapshot.Instance("battle-p0-c5", this.editor.rig().character.isEmpty() ? "Albert" : Character.toUpperCase(this.editor.rig().character.charAt(0)) + this.editor.rig().character.substring(1), 5, 0, 3, "fixture-native-fp", 21, fp, keys, keys * 2, 13, 0, 2, 12.5f, 4242, 16, 17,
      true, true, true, false, "unavailable", "unavailable");
    this.liveStatus = new LiveGameClient.Status(LiveGameClient.State.CONNECTED, "Connected (screenshot fixture: no game is running).", "", false, "fixture-session", "fixture-engine", 1, java.util.List.of("snapshot", "ping", "domain.battle"));
    this.liveSnap = new LiveSnapshot("fixture-session", 1, "fixture-engine", "ok", "battle", "ok", "", "battle stage 0, encounter 0", java.util.List.of(i), System.nanoTime());
    this.editor.selectInspectorTab(PoseStudioView.InspectorTab.LIVE_GAME);
    this.refreshLive();
  }

  javafx.scene.control.TextField liveSessionFieldForTest() {
    return this.liveSessionField;
  }

  Button liveConnectButtonForTest() {
    return this.btnLiveConnect;
  }

  Path liveSessionFileForTest() {
    return this.liveSessionFile;
  }

  void setSessionForTest(final Path p) {
    this.setLiveSessionFile(p);
  }


  String liveDiagnosticsForTest() {
    return this.liveDiag.getText();
  }

  int liveInstanceCountForTest() {
    return this.liveInstanceBox.getItems().size();
  }

  void selectLiveInstanceForTest(final String id) {
    this.liveSelectedId = id;
    this.refreshLive();
  }

  LiveGameClient liveClientForTest() {
    return this.liveClient;
  }

  void setLiveClientFactoryForTest(final java.util.function.BiFunction<Path, LiveGameClient.Listener, LiveGameClient> f) {
    this.liveClientFactory = f;
  }

  void setLiveRegistryDirForTest(final Path dir) {
    this.liveRegistryDir = dir;
  }

  void setLiveAutoClientFactoryForTest(final java.util.function.BiFunction<LiveGameClient.SessionResolver, LiveGameClient.Listener, LiveGameClient> f) {
    this.liveAutoClientFactory = f;
  }

  java.util.List<String> liveGameChoicesForTest() {
    return new java.util.ArrayList<>(this.liveGameBox.getItems());
  }

  boolean liveGameChoiceVisibleForTest() {
    return this.liveGameBox.isVisible();
  }

  void chooseLiveGameForTest(final int index) {
    this.liveChosenGame = this.liveDiscovery.live().get(index).file();
  }

  String livePreviewStatusForTest() {
    return this.livePreviewStatus.getText();
  }

  String liveCaptureStatusForTest() {
    return this.liveCaptureStatus.getText();
  }

  boolean liveButtonDisabledForTest(final String which) {
    return switch(which) {
      case "preview" -> this.btnLivePreview.isDisabled();
      case "restore" -> this.btnLiveRestore.isDisabled();
      case "capture" -> this.btnLiveCapture.isDisabled();
      case "import" -> this.btnLiveImport.isDisabled();
      default -> throw new IllegalArgumentException(which);
    };
  }

  boolean liveNodeVisibleForTest(final String id) {
    final javafx.scene.Node n = this.editor.liveControl(id);
    return n != null && n.isVisible();
  }

  void setLiveCaptureForTest(final com.google.gson.JsonObject c) {
    this.liveCapture = c;
    this.refreshLive();
  }

  /** Pins the selected character's currently playing animation so rapid clip transitions do not lose it. Never changes the open editor project. */
  boolean livePinCurrent() {
    final LiveSnapshot.Instance sel = this.liveSelected(this.liveSnap);
    if(sel == null || sel.clipFingerprint().isEmpty()) {
      this.editor.say("Pin Current Animation: no active battle animation to pin.");
      return false;
    }
    this.liveLatched = sel;
    final String name = !sel.animName().isEmpty() ? sel.animName() : sel.character() + " clip";
    this.editor.say("Pinned live animation: " + name + ".");
    this.refreshLive();
    return true;
  }

  LiveSnapshot.Instance liveLatchedForTest() {
    return this.liveLatched;
  }

  private static String liveRecentKey(final LiveSnapshot.Instance i) {
    return i.clipFingerprint() + "|" + i.animKind() + "|" + i.animAdditionId() + "|" + i.animNativeSlot();
  }

  private static String liveRecentLabel(final LiveSnapshot.Instance i) {
    final String base = !i.animName().isEmpty()
      ? i.animName()
      : (i.character() + " clip " + i.clipFingerprint().substring(0, Math.min(8, i.clipFingerprint().length())));
    return base + " (" + i.keyCount() + " keys)";
  }

  private void recordLiveRecent(final LiveSnapshot.Instance sel) {
    if(sel == null || sel.character().isEmpty() || sel.clipFingerprint().isEmpty()) {
      return;
    }
    final String charKey = sel.character().toLowerCase(java.util.Locale.ROOT);
    final java.util.List<LiveSnapshot.Instance> list = this.liveRecentByChar.computeIfAbsent(charKey, k -> new java.util.ArrayList<>());
    final String key = liveRecentKey(sel);
    for(int idx = 0; idx < list.size(); idx++) {
      if(liveRecentKey(list.get(idx)).equals(key)) {
        list.remove(idx);
        break;
      }
    }
    list.add(0, sel);
    while(list.size() > LIVE_RECENT_MAX) {
      list.remove(list.size() - 1);
    }
  }

  private void refreshLiveRecentBox(final LiveSnapshot.Instance sel) {
    final boolean prev = this.editor.controlEventsSuppressed();
    this.editor.setControlEventsSuppressed(true);
    try {
      final String charKey = sel != null ? sel.character().toLowerCase(java.util.Locale.ROOT)
        : (this.liveLatched != null ? this.liveLatched.character().toLowerCase(java.util.Locale.ROOT) : "");
      final java.util.List<LiveSnapshot.Instance> list = this.liveRecentByChar.getOrDefault(charKey, java.util.List.of());
      final LiveSnapshot.Instance current = this.liveRecentBox.getValue();
      if(!this.liveRecentBox.getItems().stream().map(StudioLiveGamePanel::liveRecentKey).toList()
        .equals(list.stream().map(StudioLiveGamePanel::liveRecentKey).toList())) {
        this.liveRecentBox.getItems().setAll(list);
        this.liveRecentBox.setValue(current == null ? null : list.stream()
          .filter(entry -> liveRecentKey(entry).equals(liveRecentKey(current))).findFirst().orElse(null));
      }
      this.btnLivePinRecent.setDisable(list.isEmpty());
    } finally {
      this.editor.setControlEventsSuppressed(prev);
    }
  }

  private void refreshLivePhases(final LiveSnapshot.Instance current) {
    final LiveSnapshot.Instance recent = this.liveRecentBox.getValue();
    final LiveSnapshot.Instance anchor = recent == null ? current : recent;
    if(anchor == null || !"addition".equals(anchor.animKind())) {
      if(anchor == null || recent != null || this.livePhaseTarget == null || !anchor.id().equals(this.livePhaseTarget.id())) {
        this.livePhaseTarget = null;
        this.livePhaseFamily = "";
        this.livePhaseBox.getItems().clear();
      }
    } else {
      final String family = anchor.id() + "/" + anchor.animDrgnGroup() + "/" + anchor.animAdditionId();
      if(!family.equals(this.livePhaseFamily)) {
        this.livePhaseTarget = anchor;
        this.livePhaseFamily = family;
        this.livePhaseBox.getItems().setAll(BattleTimelineResolver.preparedPhases(BattleAssetCatalog.findWorkspaceRoot(this.editor.rig().rigDir), anchor));
        this.livePhaseBox.setValue(null);
      }
    }
    final boolean hasPhases = !this.livePhaseBox.getItems().isEmpty();
    this.livePhaseBox.setVisible(hasPhases);
    this.livePhaseBox.setManaged(hasPhases);
    if(this.livePhaseSubBox != null) {
      this.livePhaseSubBox.setVisible(hasPhases);
      this.livePhaseSubBox.setManaged(hasPhases);
    }
  }

  private boolean livePhaseObserved(final BattleTimelineResolver.PreparedPhase phase) {
    final LiveSnapshot.Instance anchor = this.livePhaseTarget;
    if(anchor == null) {
      return false;
    }
    return this.liveRecentForTest(anchor.character()).stream().anyMatch(entry -> entry.animDrgnGroup() == anchor.animDrgnGroup()
      && entry.animAdditionId().equals(anchor.animAdditionId()) && entry.animNativeSlot() == phase.slot()
      && entry.clipFingerprint().equals(phase.fingerprint()));
  }

  private boolean liveOpenSelection() {
    final var phase = this.livePhaseBox.getValue();
    if(phase != null && this.livePhaseTarget != null) {
      return this.openObservedTimeline(this.livePhaseTarget, phase);
    }
    final var recent = this.liveRecentBox.getValue();
    return recent == null ? this.liveOpenFullTimeline() : this.openObservedTimeline(recent, null);
  }

  /** Pins the selected entry from the bounded recent-animation history without touching the open editor project. */
  boolean livePinRecent() {
    final int idx = this.liveRecentBox.getSelectionModel().getSelectedIndex();
    return this.livePinRecentAt(idx);
  }

  boolean livePinRecentAt(final int idx) {
    final LiveSnapshot.Instance sel = this.liveSelected(this.liveSnap);
    final String charKey = sel != null ? sel.character().toLowerCase(java.util.Locale.ROOT)
      : (this.liveLatched != null ? this.liveLatched.character().toLowerCase(java.util.Locale.ROOT) : "");
    final java.util.List<LiveSnapshot.Instance> list = this.liveRecentByChar.getOrDefault(charKey, java.util.List.of());
    if(idx < 0 || idx >= list.size()) {
      this.editor.say("Pin Recent: choose a recently observed animation first.");
      return false;
    }
    final LiveSnapshot.Instance chosen = list.get(idx);
    this.liveLatched = chosen;
    this.editor.say("Pinned recent animation: " + liveRecentLabel(chosen) + ".");
    this.refreshLive();
    return true;
  }

  java.util.List<LiveSnapshot.Instance> liveRecentForTest(final String character) {
    if(character == null) {
      return java.util.List.of();
    }
    return java.util.List.copyOf(this.liveRecentByChar.getOrDefault(character.toLowerCase(java.util.Locale.ROOT), java.util.List.of()));
  }

  static Path configuredCorrectionsDir() {
    try {
      final Path preference = correctionFolderPreference();
      if(Files.isRegularFile(preference)) {
        final Path chosen = Path.of(Files.readString(preference).strip());
        if(Files.isDirectory(chosen)) {
          return chosen;
        }
      }
    } catch(final IOException | RuntimeException ignored) {
      // Fall back to the launcher setting when the saved preference is unavailable.
    }
    final String dir = System.getProperty("posestudio.correctionsDir");
    if(dir != null && !dir.isBlank()) {
      return Path.of(dir).toAbsolutePath().normalize();
    }
    // Nothing chosen: the matching companion's corrections folder, when it already exists.
    final Path state = StudioCompanion.detectState();
    return state != null && Files.isDirectory(state.resolve("corrections")) ? state.resolve("corrections") : null;
  }

  private static Path correctionFolderPreference() {
    return ExperienceMode.prefsPath().toAbsolutePath().resolveSibling("game-corrections-folder.txt");
  }

  void chooseGameCorrectionsFolder() {
    final javafx.stage.DirectoryChooser chooser = new javafx.stage.DirectoryChooser();
    chooser.setTitle("Choose the game's state/corrections folder");
    final Path initial = configuredCorrectionsDir();
    if(initial != null && Files.isDirectory(initial)) {
      chooser.setInitialDirectory(initial.toFile());
    }
    final java.io.File chosen = chooser.showDialog(this.editor.documentWindow());
    if(chosen == null) {
      return;
    }
    try {
      final Path folder = chosen.toPath().toRealPath();
      AuthoringFile.requireUserDestination(folder.resolve("correction.animcorr.json"));
      final Path preference = correctionFolderPreference();
      Files.createDirectories(preference.getParent());
      Files.writeString(preference, folder.toString());
      this.editor.say("Game corrections folder set to " + folder + ".");
    } catch(final IOException failure) {
      this.editor.say("Could not set the game corrections folder. " + failure.getMessage());
    }
  }

  /** Imports a verified persistent correction into the current open timeline, distinguishing engine-active vs unapplied local files. */

  /**
   * Opens the complete prepared editable timeline (and matching character/weapon plus any verified persistent correction)
   * for the pinned live animation (or the currently observed animation if none is pinned). Preserves unsaved edits via the
   * existing project guard and refuses ambiguous or mismatched timelines.
   */
  boolean liveOpenFullTimeline() {
    final LiveSnapshot.Instance target = this.liveLatched != null ? this.liveLatched : this.liveSelected(this.liveSnap);
    return this.openObservedTimeline(target, null);
  }

  private boolean openObservedTimeline(final LiveSnapshot.Instance target, final BattleTimelineResolver.PreparedPhase phase) {
    if(target == null) {
      this.editor.say("Connect to the game and select an active character first.");
      return false;
    }
    final Path wsRoot = BattleAssetCatalog.findWorkspaceRoot(this.editor.rig().rigDir);
    final LiveSnapshot.Instance current = this.liveSelected(this.liveSnap);
    final boolean sameTarget = current != null && current.id().equals(target.id()) && current.targetGeneration() == target.targetGeneration();
    final boolean liveIdentity = sameTarget && (phase == null
      ? liveRecentKey(current).equals(liveRecentKey(target))
      : current.animDrgnGroup() == target.animDrgnGroup() && current.animNativeSlot() == phase.slot() && current.clipFingerprint().equals(phase.fingerprint()));
    final boolean recentEngineActive = !liveIdentity && sameTarget && phase == null && target.activeCorrectionLoaded();
    final BattleTimelineResolver.Resolution res = liveIdentity
      ? BattleTimelineResolver.resolve(wsRoot, current, configuredCorrectionsDir())
      : BattleTimelineResolver.resolve(wsRoot, target.character(), target.animKind(), target.animAdditionId(), target.animAdditionName(),
        target.animDrgnGroup(), phase == null ? target.animNativeSlot() : phase.slot(),
        phase == null ? target.clipFingerprint() : phase.fingerprint(), target.nativeFingerprint(), configuredCorrectionsDir(),
        recentEngineActive, recentEngineActive ? target.activeCorrectionSha256() : "");
    if(res.status() != BattleTimelineResolver.Status.RESOLVED || res.clipFile() == null || res.character() == null) {
      this.editor.say(res.message());
      return false;
    }
    try {
      final Path rigDir = res.character().rigDir().toAbsolutePath().normalize();
      final Path weaponDir = res.character().weaponDir();
      final boolean sameRig = this.editor.rig().rigDir.equals(rigDir);
      final StudioRig selectedRig = sameRig ? this.editor.rig() : new StudioRig(rigDir, res.character().id());
      final StudioWeapon selectedWeapon = weaponDir == null ? null : sameRig && this.editor.selectedWeapon() != null && this.editor.selectedWeapon().dir.equals(weaponDir)
        ? this.editor.selectedWeapon() : new StudioWeapon(weaponDir, rigDir, false);
      final ProductionBaseline.Reference reference = ProductionBaseline.liveReference(res.clipFile(), selectedRig, selectedWeapon);
      final String expected = phase == null ? target.clipFingerprint() : phase.fingerprint();
      if(!expected.equals(reference.clip().keyframeFingerprint) || selectedRig.bindVersion != target.rigVersion()) {
        throw new IOException("The prepared timeline or rig differs from the live target.");
      }
      final StudioCorrectionLayer layer = this.readLiveCorrection(res, liveIdentity ? current : target, selectedRig, selectedWeapon, reference.clip());
      if(!this.editor.allowDocumentReplacement("open " + res.displayName())) {
        return false;
      }
      this.restoreBeforeLiveChange();
      this.editor.installDocument(new StudioDocumentAssets.Context(selectedRig, selectedWeapon), view -> {
        view.openLiveTimeline(reference, layer);
        view.say(res.displayName() + " · " + reference.label() + " · " + res.message()
          + (layer != null ? " Loaded the active game correction."
            : res.correctionState() == BattleTimelineResolver.CorrectionState.LOCAL_EXPORT_UNAPPLIED
              ? " A local export is available through Import Game Correction." : ""));
      });
      this.liveLatched = target;
      return true;
    } catch(final Exception ex) {
      this.editor.say("Could not open the animation. " + ex.getMessage());
      return false;
    }
  }

  private StudioCorrectionLayer readLiveCorrection(final BattleTimelineResolver.Resolution result, final LiveSnapshot.Instance observed,
                                                   final StudioRig selectedRig, final StudioWeapon selectedWeapon, final StudioClip selectedClip) throws IOException {
    if(result.correctionFile() == null || result.correctionState() != BattleTimelineResolver.CorrectionState.ENGINE_ACTIVE) {
      return null;
    }
    final byte[] bytes = AuthoringFile.read(result.correctionFile()).bytes();
    if(bytes == null || !ProductionBaseline.sha256(bytes).equalsIgnoreCase(observed.activeCorrectionSha256())) {
      throw new IOException("The active game correction changed on disk. Refresh the selection or restart the game.");
    }
    final var json = StudioProjectIO.decode(bytes);
    final var context = new StudioDocumentAssets(selectedRig, selectedWeapon, false).context(json, json);
    final StudioCorrectionLayer layer = StudioProjectIO.importCorrection(selectedRig, selectedClip, json, result.correctionFile());
    final boolean usesWeapon = layer.keyframes.stream().anyMatch(key -> key.hasWeaponPos || key.hasWeaponRot);
    if(context.rig() != selectedRig || usesWeapon && context.weapon() != selectedWeapon) {
      throw new IOException("The correction requires a different rig or weapon.");
    }
    return layer;
  }

  /** Test seam: shows this status and snapshot as if the client had delivered them. */
  void injectLiveForTest(final LiveGameClient.Status status, final LiveSnapshot snap) {
    this.liveStatus = status;
    this.liveSnap = snap;
    this.refreshLive();
  }

  private String liveInstanceLabel(final LiveSnapshot.Instance i) {
    return i.character() + (i.partyIndex() >= 0 ? " (party slot " + (i.partyIndex() + 1) + ")" : "") + " [" + i.id() + "]";
  }

  /** Respect the user's selection and prefer the loaded character for an automatic selection. */
  private LiveSnapshot.Instance liveSelected(final LiveSnapshot s) {
    if(s == null || s.instances().isEmpty()) {
      return null;
    }
    final LiveSnapshot.Instance chosen = this.liveSelectedId == null ? null : s.find(this.liveSelectedId);
    if(chosen != null) {
      return chosen;
    }
    if(ReplaySupport.supportsImportedBattle(this.editor.rig())) {
      return s.instances().stream().filter(i -> ReplaySupport.liveImportedProblem(this.editor.rig(), null, i) == null).findFirst().orElse(s.instances().getFirst());
    }
    return s.instances().stream().filter(i -> this.editor.rig().character.equalsIgnoreCase(i.character()) && this.editor.rig().bindVersion == i.rigVersion()
      && !this.editor.rig().nativeModelFingerprint.isEmpty() && this.editor.rig().nativeModelFingerprint.equals(i.nativeFingerprint())).findFirst().orElse(s.instances().getFirst());
  }

  /** Plain-English compatibility of the game's character and clip with what is loaded here. Never claims a match it did not check. */
  String liveCompatibilityText(final LiveSnapshot.Instance i) {
    if(ReplaySupport.supportsImportedBattle(this.editor.rig())) {
      final String problem = ReplaySupport.liveImportedProblem(this.editor.rig(), this.editor.clip(), i);
      return problem != null ? problem : this.editor.clip() == null ? "The imported battle package matches. Open a native animation to preview a correction."
        : "The imported battle package and native animation match. Joint and root corrections can be previewed.";
    }
    final boolean sameChar = i.character().equalsIgnoreCase(this.editor.rig().character);
    final StringBuilder sb = new StringBuilder();
    sb.append(sameChar ? "The game character matches the character open here." : "The game character (" + i.character() + ") is not the character open here (" + this.editor.rig().character + ").");
    if(this.editor.clip() == null) {
      sb.append(" No animation is loaded here to compare.");
    } else if(!this.editor.clip().keyframeFingerprint.isEmpty() && this.editor.clip().keyframeFingerprint.equals(i.clipFingerprint())) {
      sb.append(" The game is playing the animation loaded here (").append(this.editor.friendlyClipName()).append(").");
    } else if(this.editor.clip().keyframeFingerprint.isEmpty()) {
      sb.append(" The loaded animation has no fingerprint, so it cannot be compared with the game's.");
    } else {
      sb.append(" The game is playing a different animation from the one loaded here.");
    }
    if(i.capJoints() && !i.capWeapon()) {
      sb.append(" The game can replay joint corrections for this character (not weapon corrections).");
    } else if(i.capJoints()) {
      sb.append(" The game can replay joint, weapon and character-position corrections for this character.");
    }
    return sb.toString();
  }

  /** The text shown for the selected instance, for tests and for the three views. */
  String liveInfoText() {
    final StringBuilder sb = new StringBuilder();
    sb.append(this.liveCharacter.getText()).append('\n').append(this.liveAnimation.getText()).append('\n').append(this.liveKey.getText()).append('\n').append(this.liveCompat.getText());
    return sb.toString();
  }

  String liveStatusText() {
    return this.liveStatusLabel.getText() + " | " + this.liveMessage.getText();
  }

  // ---- Phase 11C: follow the game's playhead, pause, resume and step the game ----------------------------------------------------------------------------

  /** Why the playhead cannot follow the selected game character now (character, rig or animation differ), or null when it can. Identity checks only; nothing is loaded or replaced. */
  String liveFollowIncompatibility(final LiveSnapshot.Instance sel) {
    if(sel == null) {
      return "there is no supported character in the game right now";
    }
    if(this.editor.clip() == null) {
      return "no animation is loaded here";
    }
    if(!sel.character().equalsIgnoreCase(this.editor.rig().character)) {
      return "the game character (" + sel.character() + ") is not the character open here (" + this.editor.rig().character + ")";
    }
    if(sel.rigVersion() != this.editor.rig().bindVersion || (sel.rigVersion() != 3 && sel.rigVersion() != 2)) {
      return "the game character uses a different rig version";
    }
    if(this.editor.clip().keyframeFingerprint.isEmpty() || !this.editor.clip().keyframeFingerprint.equals(sel.clipFingerprint())) {
      return "the game is playing a different animation from the one loaded here";
    }
    return null;
  }

  /** Stops following; nothing in the animation, the keys or the game changes. */
  void liveStopFollowing() {
    this.liveFollowBox.setSelected(false);
    this.liveFollowSuspended = "";
    this.refreshLive();
  }

  /** Test and follow seam: turns following on or off exactly like the checkbox. */
  void setLiveFollowForTest(final boolean on) {
    this.liveFollowBox.setSelected(on);
    this.liveFollowSuspended = "";
    this.refreshLive();
  }

  String liveFollowStatusForTest() {
    return this.liveFollowStatus.getText();
  }

  String liveGameStatusForTest() {
    return this.liveGameStatus.getText();
  }

  String liveSyncInfoForTest() {
    return this.liveSyncInfo.getText();
  }

  boolean liveGameButtonDisabledForTest(final String which) {
    return switch(which) {
      case "pause" -> this.btnLivePause.isDisabled();
      case "resume" -> this.btnLiveResume.isDisabled();
      case "stepKey" -> this.btnLiveStepKey.isDisabled();
      case "stepTick" -> this.btnLiveStepTick.isDisabled();
      case "stopFollow" -> this.btnLiveStopFollow.isDisabled();
      default -> throw new IllegalArgumentException(which);
    };
  }

  long liveFollowMovesForTest() {
    return this.liveFollowMoves;
  }




  /** Moves the playhead to the game's rendered key. Read-only for the work: it goes through the same sampling path as scrubbing, which suppresses Auto Key, and creates no key, undo step, autosave or selection change. */
  private void followPlayhead(final float keyPos) {
    final float position = this.editor.followLivePlayhead(keyPos);
    this.liveFollowMoves++;
    this.liveFollowLastKey = position;
  }

  void liveGamePause() {
    if(this.liveClient == null || !this.liveClient.pauseGame(this.liveSnap)) {
      this.editor.say("Pause game: not connected, or the connection is busy.");
      return;
    }
    this.editor.say("Pause game: asked the game to pause its battle (the screen keeps drawing).");
  }

  void liveGameResume() {
    if(this.liveClient == null || !this.liveClient.resumeGame(this.liveSnap)) {
      this.editor.say("Resume game: not connected, or the connection is busy.");
      return;
    }
    this.editor.say("Resume game: asked the game to continue.");
  }

  /** {@code key}: advance one animation key (the selected character's frames per key, in engine ticks); otherwise one engine tick. They are different units and are never mixed up. */
  void liveGameStep(final boolean key) {
    final LiveSnapshot.Instance sel = this.liveSelected(this.liveSnap);
    final int ticks = key && sel != null ? Math.max(1, sel.framesPerKey()) : 1;
    if(this.liveClient == null || !this.liveClient.stepGame(this.liveSnap, ticks)) {
      this.editor.say("Step: not connected, or the connection is busy.");
      return;
    }
    this.editor.say("Step: asked the game to run " + ticks + " engine tick(s)" + (key ? " (one animation key)" : "") + " and pause again.");
  }

  private void refreshLiveFollowPart(final LiveGameClient.Status st, final LiveSnapshot snap, final LiveSnapshot.Instance sel) {
    final boolean connected = st.state() == LiveGameClient.State.CONNECTED && this.liveClient != null;
    final LiveSnapshot.Game g = snap != null ? snap.game() : LiveSnapshot.Game.UNKNOWN;
    final boolean bridgePause = g.known() && "bridge".equals(g.pausedBy());
    final boolean gamePause = g.known() && "game".equals(g.pausedBy());
    final boolean mine = connected && this.liveClient.controlling() && g.owner().equals(this.liveClient.controllerOwner());
    String why = null;
    if(!connected) {
      why = "Connect to the game first.";
    } else if(!this.liveClient.supportsPause()) {
      why = "This game does not offer pausing (start it with the live bridge of this version).";
    } else if(sel == null) {
      why = "There is no supported character in the game right now.";
    } else if(gamePause) {
      why = "The game is paused by something else (a scene change or another tool); Studio does not take that over.";
    }
    final String noPause = why;
    final String needPause = why != null ? why : !bridgePause || !mine ? "Pause the game with this Studio first." : null;
    final boolean paused = bridgePause;
    this.btnLivePause.setDisable(noPause != null || paused);
    this.btnLiveResume.setDisable(!mine);
    this.btnLiveStepKey.setDisable(needPause != null);
    this.btnLiveStepTick.setDisable(needPause != null);
    this.btnLivePause.setTooltip(tip(noPause != null ? "Cannot pause: " + noPause : paused ? "The game is already paused." : "Pause the battle in the game (its scripts, damage, enemies and animations stop; the screen keeps drawing). Studio releases the pause by itself if it disconnects."));
    this.btnLiveResume.setTooltip(tip(mine && gamePause ? "Release Studio's pause. The game's pause remains." : mine ? "Let the game continue." : "This Studio holds no pause."));
    this.btnLiveStepKey.setTooltip(tip(needPause != null ? "Cannot step: " + needPause : "Advance the paused game by one animation key: " + (sel == null ? "?" : Math.max(1, sel.framesPerKey())) + " engine ticks of the chosen character. The game pauses again."));
    this.btnLiveStepTick.setTooltip(tip(needPause != null ? "Cannot step: " + needPause : "Advance the paused game by one engine tick (one script frame): half an animation key at the usual speed. The game pauses again."));

    final String incompat = this.liveFollowIncompatibility(sel);
    final boolean following = this.liveFollowBox.isSelected();
    this.btnLiveStopFollow.setDisable(!following);
    String status;
    if(!connected) {
      status = following ? "Following is on: it starts when you are connected." : "";
    } else if(!following) {
      status = "Not following the game: the playhead is yours.";
    } else if(incompat != null) {
      status = "Following is suspended: " + incompat + ". It resumes by itself when the game plays the animation loaded here again.";
    } else {
      final long age = snap == null ? Long.MAX_VALUE : (System.nanoTime() - snap.receivedNanos()) / 1_000_000L;
      if(age > 2000) {
        status = "Following is waiting: the game's data is out of date.";
      } else if(this.editor.hasUnsavedFrameEdits()) {
        status = "Following is paused: you have unsaved pose changes on this frame. Save them (Insert Key) or discard them (Reset Pose), then following continues. Nothing was discarded.";
      } else {
        if(Math.abs(sel.keyPos() - this.editor.playheadKeyPos()) > 1e-4f) {
          this.followPlayhead(sel.keyPos());
        }
        status = String.format("Following the game at key %.2f of %d.", sel.keyPos(), sel.keyCount() - 1);
      }
    }
    this.liveFollowSuspended = following && incompat != null ? incompat : "";
    this.liveFollowStatus.setText(status);

    String gs;
    final LiveGameClient.GameEvent ev = this.liveGameEvent;
    if(!connected) {
      gs = "";
    } else if(!g.known()) {
      gs = "The game did not report whether it is paused.";
    } else if(bridgePause) {
      gs = (mine ? "Game paused by this Studio" : "Game paused by another Studio (" + g.owner() + ")") + (sel == null ? "" : String.format(" at key %.2f", sel.keyPos()))
        + ". Step forward (1 key) = " + (sel == null ? "?" : Math.max(1, sel.framesPerKey())) + " engine ticks; Step 1 tick = one script frame. " + g.ticksStepped() + " tick(s) stepped so far.";
    } else if(gamePause) {
      gs = "The game is paused by something else (a scene change or another tool). Studio does not change that.";
    } else {
      gs = "Game running.";
    }
    if(connected && ev != null && "rejected".equals(ev.kind())) {
      gs += " The game refused the last request: " + ev.message();
    } else if(connected && ev != null && "uncertain".equals(ev.kind())) {
      gs += " " + ev.message();
    }
    this.liveGameStatus.setText(gs);

    if(this.editor.experienceMode() != ExperienceMode.BEGINNER) {
      this.liveSyncInfo.setText(sel == null ? "" : String.format("Synchronization: game key %.2f (counter %d, sub-frame %d of %d), Studio playhead %.2f; %s.", sel.keyPos(), sel.counter(), sel.subFrame(), sel.framesPerKey(), this.editor.playheadKeyPos(),
        !following ? "not following" : incompat != null ? "suspended (" + incompat + ")" : "following"));
    }
  }

  /** The Phase 11B part of the panel: which game (only when several run), preview and capture buttons and their status lines. */
  private void refreshLivePreviewPart(final LiveGameClient.Status st, final LiveSnapshot.Instance sel) {
    final java.util.List<SessionDiscovery.Candidate> games = this.liveDiscovery.live();
    final boolean ambiguous = this.liveSessionFile == null && games.size() > 1 && st.state() != LiveGameClient.State.CONNECTED;
    final boolean prev = this.editor.controlEventsSuppressed();
    this.editor.setControlEventsSuppressed(true);
    try {
      this.liveGameBox.getItems().clear();
      if(ambiguous) {
        for(final SessionDiscovery.Candidate c : games) {
          this.liveGameBox.getItems().add(c.label());
        }
        for(final SessionDiscovery.Candidate c : games) {
          if(c.file().equals(this.liveChosenGame)) {
            this.liveGameBox.setValue(c.label());
          }
        }
      }
    } finally {
      this.editor.setControlEventsSuppressed(prev);
    }
    this.liveGameBox.setVisible(ambiguous);
    this.liveGameBox.setManaged(ambiguous);
    final boolean connected = st.state() == LiveGameClient.State.CONNECTED && this.liveClient != null;
    final boolean canPreview = connected && !this.observing && this.liveClient.supportsPreview();
    this.btnLivePreview.setText(this.editor.hasUnsavedFrameEdits() ? "Commit and Preview" : "Preview in Game");
    this.btnLivePreview.setDisable(!canPreview || sel == null);
    final boolean hasActivePreview = !this.livePreviewInstance.isEmpty() || isLivePreviewActive(sel);
    this.btnLiveRestore.setDisable(!canPreview || !this.liveClient.controlling() || !hasActivePreview);
    this.btnLiveCapture.setDisable(!canPreview || sel == null);
    this.btnLiveImport.setDisable(this.liveCapture == null);
    this.livePreviewStatus.setText(connected ? this.livePreviewStatusText(sel) : "");
    this.liveCaptureStatus.setText(connected ? this.liveCaptureStatusText() : "");
  }

  void refreshLive() {
    final LiveGameClient.Status st = this.liveStatus;
    final LiveSnapshot snap = this.liveSnap;
    final boolean adv = this.editor.experienceMode() == ExperienceMode.ADVANCED;
    final String word = switch(st.state()) {
      case CONNECTED -> "Connected";
      case CONNECTING -> "Waiting for the game";
      case ERROR -> "Cannot connect";
      case DISCONNECTED -> "Not connected";
    };
    this.liveStatusLabel.setText(word);
    this.liveStatusLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: " + switch(st.state()) {
      case CONNECTED -> "#1b7a36";
      case ERROR -> "#c45d00";
      case CONNECTING -> "#8a6d00";
      case DISCONNECTED -> "#555e6b";
    } + ";");
    final boolean running = this.liveClient != null && this.liveClient.isRunning();
    this.btnLiveConnect.setDisable(running || st.state() == LiveGameClient.State.CONNECTED);
    this.btnLiveDisconnect.setDisable(st.state() == LiveGameClient.State.DISCONNECTED && !running);
    String msg = st.message();
    final long ageMs = snap == null ? 0 : (System.nanoTime() - snap.receivedNanos()) / 1_000_000L;
    final boolean stale = snap != null && st.state() == LiveGameClient.State.CONNECTED && ageMs > 2000;
    if(stale) {
      msg += " No update for " + (ageMs / 1000) + " s: the information below may be out of date.";
    }
    this.liveMessage.setText(msg);

    final LiveSnapshot.Instance sel = st.state() == LiveGameClient.State.CONNECTED ? this.liveSelected(snap) : null;
    if(snap != null && !this.livePreviewInstance.isEmpty()) {
      final LiveSnapshot.Instance previewTarget = snap.find(this.livePreviewInstance);
      final boolean targetGone = previewTarget == null || previewTarget.targetGeneration() != this.livePreviewTargetGeneration;
      final boolean restored = this.liveRestoreRequestedNanos != 0 && snap.receivedNanos() > this.liveRestoreRequestedNanos
        && this.livePreviewEvent != null && "restoring".equals(this.livePreviewEvent.kind())
        && previewTarget != null && "none".equals(previewTarget.previewState());
      if(targetGone || restored) {
        this.livePreviewInstance = "";
        this.livePreviewTargetGeneration = 0;
        this.liveRestoreRequestedNanos = 0;
      }
    }
    if(snap != null && !this.liveHistorySession.equals(snap.sessionId())) {
      this.liveHistorySession = snap.sessionId();
      this.liveRecentByChar.clear();
      this.liveLatched = null;
      this.livePhaseFamily = "";
    }
    this.btnLiveObserve.setVisible(!this.observing);
    this.btnLiveObserve.setManaged(!this.observing);
    this.btnLiveResumeEditing.setVisible(this.observing);
    this.btnLiveResumeEditing.setManaged(this.observing);
    this.liveObservation.status().setVisible(this.observing);
    this.liveObservation.status().setManaged(this.observing);
    if(this.observing) {
      if(stale) {
        this.liveObservation.clear("Waiting for an updated game observation.");
      } else {
        this.liveObservation.observe(sel == null ? null : BattleAssetCatalog.findWorkspaceRoot(this.editor.rig().rigDir), sel);
      }
    }
    this.refreshLivePreviewPart(st, sel);
    this.refreshLiveFollowPart(st, snap, this.observing ? null : sel);
    final boolean prev = this.editor.controlEventsSuppressed();
    this.editor.setControlEventsSuppressed(true);
    try {
      final var actors = snap == null || st.state() != LiveGameClient.State.CONNECTED ? java.util.List.<String>of()
        : snap.instances().stream().map(this::liveInstanceLabel).toList();
      if(!this.liveInstanceBox.getItems().equals(actors)) {
        this.liveInstanceBox.getItems().setAll(actors);
      }
      this.liveInstanceBox.setValue(sel == null ? null : this.liveInstanceLabel(sel));
    } finally {
      this.editor.setControlEventsSuppressed(prev);
    }
    if(sel == null) {
      this.liveCharacter.setText(st.state() == LiveGameClient.State.CONNECTED
        ? (snap != null && snap.nativeActors().version() == 1
          ? "No HD battle character is being observed. Open Live Actors to inspect native models."
          : snap != null && !snap.domainReason().isEmpty() ? "No supported character to show. " + snap.domainReason() : "No supported character to show.")
        : (st.state() == LiveGameClient.State.DISCONNECTED ? "Start a development game with the live bridge enabled, then press Connect." : ""));
      if(this.liveSelectedId != null && snap != null && st.state() == LiveGameClient.State.CONNECTED && snap.find(this.liveSelectedId) == null) {
        this.liveCharacter.setText("The character you were looking at is no longer in the game. " + this.liveCharacter.getText());
      }
      this.liveAnimation.setText("Currently playing in game · Unavailable");
      this.btnLivePin.setDisable(true);
      this.liveKey.setText("");
      this.liveCompat.setText("");
      this.liveTiming.setText("");
    } else {
      this.recordLiveRecent(sel);
      this.liveCharacter.setText(this.liveSelectedId != null && snap.find(this.liveSelectedId) == null ? sel.character() + " (the character you chose is no longer in the game)" : sel.character());
      final boolean same = this.editor.clip() != null && !this.editor.clip().keyframeFingerprint.isEmpty() && this.editor.clip().keyframeFingerprint.equals(sel.clipFingerprint());
      final String liveName = !sel.animName().isEmpty() ? sel.animName() : (same ? this.editor.friendlyClipName() : "Animation name unavailable");
      this.liveAnimation.setText("Currently playing in game · " + liveName);
      this.btnLivePin.setDisable(sel.clipFingerprint().isEmpty());
      final int shown = (int)Math.floor(sel.keyPos());
      this.liveKey.setText("Key " + shown + " of " + (sel.keyCount() - 1));
      this.liveCompat.setText(this.liveCompatibilityText(sel));
      this.liveTiming.setText(String.format("Rendered key position %.2f (counter %d, sub-frame %d of %d per key). Last draw %d ms ago. Engine animation index %s.", sel.keyPos(), sel.counter(), sel.subFrame(), sel.framesPerKey(), sel.ageMs(),
        sel.engineAnimIndex() < 0 ? "not reported" : Integer.toString(sel.engineAnimIndex())));
    }
    this.refreshLiveRecentBox(sel);
    this.refreshLivePhases(sel);
    this.liveLatchedLabel.setText("Animation being edited · " + (this.editor.clip() == null ? "None" : this.editor.rig().character + " · " + this.editor.friendlyClipName()));
    this.btnLiveEditCurrent.setDisable(stale || sel == null || sel.clipFingerprint().isEmpty());
    this.btnLiveOpenTimeline.setDisable(this.liveLatched == null && this.liveRecentBox.getValue() == null
      && (sel == null || sel.clipFingerprint().isEmpty()));
    if(adv) {
      final StringBuilder d = new StringBuilder();
      d.append("state=").append(st.state()).append(" code=").append(st.code().isEmpty() ? "-" : st.code()).append(" protocol=").append(st.protocol()).append('\n');
      d.append("session=").append(st.sessionId().isEmpty() ? "-" : st.sessionId()).append(" engine=").append(st.engineId().isEmpty() ? "-" : st.engineId()).append('\n');
      d.append("capabilities=").append(st.capabilities()).append('\n');
      if(this.liveClient != null) {
        d.append("requests=").append(this.liveClient.requests.get()).append(" errors=").append(this.liveClient.errors.get()).append(" reconnects=").append(this.liveClient.reconnects.get()).append(" rtt=").append(this.liveClient.lastRttMillis()).append(" ms\n");
      }
      if(snap != null) {
        d.append("snapshot seq=").append(snap.seq()).append(" domain=").append(snap.domainStatus()).append(':').append(snap.domain().isEmpty() ? "-" : snap.domain()).append(" scene=").append(snap.sceneText()).append('\n');
      }
      if(sel != null) {
        d.append("instance=").append(sel.id()).append(" rig v").append(sel.rigVersion()).append(" parts=").append(sel.nativeParts()).append('\n');
        d.append("native model fp=").append(sel.nativeFingerprint()).append('\n');
        d.append("clip fp=").append(sel.clipFingerprint()).append(" keys=").append(sel.keyCount()).append(" frames=").append(sel.totalFrames()).append('\n');
        d.append("draw serial=").append(sel.drawSerial()).append(" animation name=").append(sel.animationNameStatus()).append(" playback=").append(sel.playbackStatus()).append('\n');
        d.append("preview state=").append(sel.previewState()).append(" submitted rev=").append(sel.previewSubmitted()).append(" applied rev=").append(sel.previewApplied()).append(" owner=").append(sel.previewOwner().isEmpty() ? "-" : sel.previewOwner()).append(" frames=").append(sel.previewFrames()).append(" armed clip=").append(sel.previewClip().isEmpty() ? "-" : sel.previewClip()).append('\n');
        d.append("this Studio controls=").append(this.liveClient != null && this.liveClient.controlling()).append(" sent rev=").append(this.livePreviewSentRevision).append(" lease and limits come from the game's hello");
        if(snap != null) {
          final LiveSnapshot.Game gm = snap.game();
          d.append("\n").append("game pause: known=").append(gm.known()).append(" paused=").append(gm.paused()).append(" by=").append(gm.pausedBy()).append(" owner=").append(gm.owner().isEmpty() ? "-" : gm.owner()).append(" ticks stepped=").append(gm.ticksStepped()).append(" pending=").append(gm.stepsPending());
        }
        if(sel != null) {
          d.append("\n").append(String.format("rendered key=%.4f counter=%d sub=%d per key=%d; studio playhead=%.4f", sel.keyPos(), sel.counter(), sel.subFrame(), sel.framesPerKey(), this.editor.playheadKeyPos()));
        }
        d.append("\n").append("follow: on=").append(this.liveFollowBox.isSelected()).append(" moves=").append(this.liveFollowMoves).append(" last followed key=").append(String.format("%.4f", this.liveFollowLastKey)).append(" suspended=").append(this.liveFollowSuspended.isEmpty() ? "no" : this.liveFollowSuspended);
      }
      this.liveDiag.setText(d.toString());
    }
  }
}
