package legend.game.posestudio;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;

/** Playback of native reference keys, with no commands sent to the game. */
final class NativeActorPlayback extends VBox {
  private final ComboBox<NativeActorAnimations.Entry> clips = new ComboBox<>();
  private final ComboBox<NativeActorAnimations.Entry> recent = new ComboBox<>();
  private final Button openLive = new Button("Open live animation");
  private final Button play = new Button("Play");
  private final Button previous = new Button("Previous key");
  private final Button next = new Button("Next key");
  private final Button reset = new Button("Reset");
  private final CheckBox follow = new CheckBox("Follow live reference");
  private final Slider slider = new Slider();
  private final Label status = new Label();
  private final Label frame = new Label();
  private final Timeline timer = new Timeline(new KeyFrame(Duration.millis(1000 / NativeActorAnimations.KEYS_PER_SECOND), event -> this.step(1)));
  private final LinkedHashMap<NativeActors.Asset, LinkedHashSet<String>> history = new LinkedHashMap<>(8, 0.75f, true);
  private final NativeActorViewport viewport;
  private final ThreadPoolExecutor worker;
  private Path root;
  private NativeActorPreview.Locator locator;
  private NativeActors.Animation live;
  private StudioNativeReference.NativeClip reference;
  private StudioNativeReference.NativeClip clip;
  private String fingerprint;
  private long revision;
  private Future<?> pending;
  private boolean refreshing;
  private List<NativeActorAnimations.Entry> inventory = List.of();

  NativeActorPlayback(final NativeActorViewport viewport, final ThreadPoolExecutor worker) {
    super(4);
    this.viewport = viewport;
    this.worker = worker;
    this.clips.setPromptText("Native animations");
    this.recent.setPromptText("Recently observed");
    this.status.setWrapText(true);
    this.slider.setBlockIncrement(1);
    this.slider.setPrefWidth(240);
    this.slider.valueProperty().addListener((observable, old, value) -> this.render(value.intValue()));
    this.timer.setCycleCount(Timeline.INDEFINITE);
    this.clips.setOnAction(event -> {
      if(!this.refreshing) {
        this.select(this.clips.getValue(), null);
      }
    });
    this.recent.setOnAction(event -> {
      if(!this.refreshing && this.recent.getValue() != null) {
        this.clips.getSelectionModel().select(this.recent.getValue());
      }
    });
    this.openLive.setOnAction(event -> {
      if(this.live != null && this.live.source() != null) {
        final var current = this.live;
        this.select(this.inventory.stream().filter(entry -> current.source().equals(entry.source()) && current.slot() == entry.slot()).findFirst().orElse(null), current);
      }
    });
    this.play.setOnAction(event -> {
      this.follow.setSelected(false);
      if(this.timer.getStatus() == Timeline.Status.RUNNING) {
        this.pause();
      } else {
        this.timer.play();
        this.play.setText("Pause");
      }
    });
    this.previous.setOnAction(event -> this.stepManually(-1));
    this.next.setOnAction(event -> this.stepManually(1));
    this.reset.setOnAction(event -> {
      this.pause();
      this.follow.setSelected(false);
      this.slider.setValue(0);
    });
    this.follow.setOnAction(event -> {
      this.pause();
      this.sync();
    });
    this.slider.setOnMousePressed(event -> {
      this.pause();
      this.follow.setSelected(false);
    });
    this.getChildren().addAll(new FlowPane(6, 5, this.clips, this.recent, this.openLive, this.follow),
      new FlowPane(6, 5, this.play, this.previous, this.next, this.reset, this.slider, this.frame), this.status);
    this.clear();
  }

  List<NativeActorAnimations.Entry> inventory() {
    return this.inventory;
  }

  void attach(final Path root, final NativeActorPreview.Locator locator, final StudioNativeReference.NativeClip reference) {
    this.clear();
    this.root = root;
    this.locator = locator;
    this.reference = reference;
    this.setVisible(true);
    this.setManaged(true);
    this.status.setText("Reading native animation inventory…");
    final long generation = this.revision;
    this.pending = this.worker.submit(() -> {
      try {
        final var entries = NativeActorAnimations.inventory(new NativeResourceFiles(root), locator);
        Platform.runLater(() -> {
          if(this.revision == generation) {
            this.setInventory(entries);
            this.status.setText(entries.isEmpty() ? "No native animation resources are available." : entries.size() + " native animation entries");
          }
        });
      } catch(final IOException | RuntimeException ex) {
        this.error(generation, ex.getMessage());
      }
    });
  }

  void updateLive(final NativeActors.Animation live) {
    this.live = live;
    this.openLive.setDisable(this.locator == null || live == null || live.source() == null);
    if(this.locator != null && live != null && live.source() != null) {
      final var entries = this.history.computeIfAbsent(this.locator.asset(), ignored -> new LinkedHashSet<>());
      if(this.history.size() > 32) {
        this.history.pollFirstEntry();
      }
      if(entries.add(live.source())) {
        if(entries.size() > 12) {
          entries.removeFirst();
        }
        this.refreshRecent();
      }
    }
    this.sync();
  }

  void clear() {
    this.cancel();
    this.pause();
    this.clip = null;
    this.fingerprint = null;
    this.locator = null;
    this.live = null;
    this.reference = null;
    this.follow.setSelected(false);
    this.setInventory(List.of());
    this.updateControls();
    this.setVisible(false);
    this.setManaged(false);
  }

  private void setInventory(final List<NativeActorAnimations.Entry> entries) {
    this.inventory = entries;
    this.refreshing = true;
    try {
      this.clips.getItems().setAll(entries);
      this.refreshRecent();
    } finally {
      this.refreshing = false;
    }
    this.clips.setDisable(entries.isEmpty());
  }

  private void refreshRecent() {
    final var sources = this.locator == null ? null : this.history.get(this.locator.asset());
    final List<NativeActorAnimations.Entry> entries = sources == null ? List.of() : this.inventory.stream().filter(entry -> sources.contains(entry.source())).toList();
    if(!this.recent.getItems().equals(entries)) {
      this.recent.getItems().setAll(entries);
    }
    this.recent.setDisable(entries.isEmpty());
  }

  private void select(final NativeActorAnimations.Entry entry, final NativeActors.Animation observed) {
    if(this.locator == null || entry == null && observed == null) {
      return;
    }
    this.cancel();
    this.pause();
    this.follow.setSelected(false);
    this.clip = null;
    this.fingerprint = null;
    this.viewport.pose(this.reference, 0);
    this.updateControls();
    final long generation = this.revision;
    final Path selectedRoot = this.root;
    final var model = this.locator.asset();
    this.status.setText("Decoding native animation…");
    this.pending = this.worker.submit(() -> {
      try {
        final var files = new NativeResourceFiles(selectedRoot);
        final var descriptor = entry == null ? NativeActorAnimations.describe(files, "live", observed.slot(), observed.source(), model.parts()) : entry;
        final var decoded = NativeActorAnimations.load(files, descriptor, model.parts());
        final String decodedFingerprint = NativeActorAnimations.fingerprint(decoded);
        if(observed != null && !decodedFingerprint.equals(observed.fingerprint())) {
          throw new IOException("This live animation differs from the local retail transform sequence.");
        }
        Platform.runLater(() -> {
          if(this.revision != generation) {
            return;
          }
          if(entry == null) {
            final var updated = new ArrayList<>(this.inventory);
            updated.add(descriptor);
            this.setInventory(List.copyOf(updated));
          }
          this.refreshing = true;
          this.clips.getSelectionModel().select(descriptor);
          this.refreshing = false;
          this.clip = decoded;
          this.fingerprint = decodedFingerprint;
          this.slider.setMax(decoded.keyCount() - 1);
          this.slider.setValue(observed == null ? 0 : Math.clamp(observed.keyPosition(), 0, decoded.keyCount() - 1));
          this.render((int)this.slider.getValue());
          this.status.setText("Native reference playback · 15 keys/s");
          this.updateControls();
        });
      } catch(final IOException | RuntimeException ex) {
        this.error(generation, ex.getMessage());
      }
    });
  }

  private void error(final long generation, final String message) {
    Platform.runLater(() -> {
      if(this.revision == generation) {
        this.status.setText(message == null ? "Native animation unavailable." : message);
      }
    });
  }

  private void sync() {
    final boolean matches = this.live != null && this.fingerprint != null && this.fingerprint.equals(this.live.fingerprint())
      && this.clips.getValue() != null && this.clips.getValue().source().equals(this.live.source());
    this.follow.setDisable(!matches);
    if(!matches) {
      this.follow.setSelected(false);
    } else if(this.follow.isSelected()) {
      this.slider.setValue(this.live.keyPosition());
    }
  }

  private void stepManually(final int delta) {
    this.pause();
    this.follow.setSelected(false);
    this.step(delta);
  }

  private void step(final int delta) {
    if(this.clip != null) {
      this.slider.setValue(Math.floorMod((int)this.slider.getValue() + delta, this.clip.keyCount()));
    }
  }

  private void render(final int index) {
    if(this.clip != null) {
      this.viewport.pose(this.clip, index);
      this.frame.setText("Key %d / %d".formatted(index + 1, this.clip.keyCount()));
    }
  }

  private void updateControls() {
    for(final var control : List.of(this.play, this.previous, this.next, this.reset, this.slider)) {
      control.setDisable(this.clip == null);
    }
    if(this.clip == null) {
      this.frame.setText("");
    }
    this.sync();
  }

  private void pause() {
    this.timer.stop();
    this.play.setText("Play");
  }

  private void cancel() {
    this.revision++;
    if(this.pending != null) {
      this.pending.cancel(true);
      this.worker.purge();
      this.pending = null;
    }
  }
}
