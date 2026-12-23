package legend.game.posestudio;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;

import java.util.NavigableSet;

import static legend.game.posestudio.PoseStudioView.tip;

/** Timeline tracks, zoom and scrolling. Key edits and undo remain in the editor. */
final class StudioTimelineTrack {
  private final PoseStudioView editor;
  private final Slider zoomSlider = new Slider(1.0, 16.0, 1.0);
  private final Canvas timelineCanvas = new Canvas(800, 120);

  private final Pane timelineTrackPane = new Pane(this.timelineCanvas);
  private final ScrollPane timelineScroll = new ScrollPane(this.timelineTrackPane);

  StudioTimelineTrack(final PoseStudioView editor) {
    this.editor = editor;
  }

  Slider zoom() {
    return this.zoomSlider;
  }

  ScrollPane content() {
    return this.timelineScroll;
  }

  void configureZoom() {
    this.zoomSlider.setPrefWidth(80);
    this.zoomSlider.setTooltip(tip("Timeline zoom"));
    this.zoomSlider.valueProperty().addListener((o, a, b) -> this.updateTrackSize());

  }

  void install() {
    this.timelineTrackPane.setMinHeight(96);
    this.timelineTrackPane.setPrefHeight(104);
    this.timelineCanvas.heightProperty().bind(this.timelineTrackPane.heightProperty());
    this.timelineScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
    this.timelineScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    this.timelineScroll.setFitToHeight(true);
    this.timelineScroll.setStyle("-fx-background: #181b20; -fx-background-color: #181b20; -fx-border-color: #2d333b;");
    this.timelineScroll.viewportBoundsProperty().addListener((o, a, b) -> this.updateTrackSize());
    this.timelineCanvas.widthProperty().addListener((o, a, b) -> this.redraw());
    this.timelineCanvas.heightProperty().addListener((o, a, b) -> this.redraw());
    this.timelineTrackPane.setOnMousePressed(this.editor::pressTimelineTrack);
    this.timelineTrackPane.setOnMouseDragged(this.editor::dragTimelineTrack);
    this.timelineTrackPane.setOnMouseReleased(e -> this.editor.releaseTimelineTrack());
    this.timelineTrackPane.setOnScroll(e -> {
      if(e.isControlDown() && this.editor.clip() != null) {
        final double z = this.zoomSlider.getValue() * (e.getDeltaY() > 0 ? 1.25 : 0.8);
        this.zoomSlider.setValue(Math.max(this.zoomSlider.getMin(), Math.min(this.zoomSlider.getMax(), z)));
        e.consume();
      }
    });
  }

  void updateTrackSize() {
    final double vw = this.timelineScroll.getViewportBounds() != null ? this.timelineScroll.getViewportBounds().getWidth() : 800.0;
    final double baseW = Math.max(300.0, vw - 2.0);
    final double zoomed = baseW * this.zoomSlider.getValue();
    this.timelineTrackPane.setPrefWidth(zoomed);
    this.timelineTrackPane.setMinWidth(zoomed);
    this.timelineCanvas.setWidth(zoomed);
    this.redraw();
  }

  /** Scrolls the zoomed timeline so the playhead is in view (centred when it is outside the viewport). */
  void ensurePlayheadVisible() {
    if(this.editor.clip() == null || this.editor.clip().keyframeCount() < 2 || this.zoomSlider.getValue() <= 1.0001) {
      return;
    }
    final double vw = this.timelineScroll.getViewportBounds() != null ? this.timelineScroll.getViewportBounds().getWidth() : 800.0;
    final double total = this.timelineTrackPane.getPrefWidth();
    if(total <= vw + 1.0) {
      return;
    }
    final double px = 16.0 + (this.editor.playheadKeyPos() / Math.max(1, this.editor.clip().keyframeCount() - 1)) * (total - 32.0);
    final double left = this.timelineScroll.getHvalue() * (total - vw);
    if(px < left + 24.0 || px > left + vw - 24.0) {
      this.timelineScroll.setHvalue(Math.max(0.0, Math.min(1.0, (px - vw / 2.0) / (total - vw))));
    }
  }

  /** Corrective-key hit radius in key units: about 8 px at the current zoom, kept between 0.1 and 0.5 keys. */
  float keyHitRadius() {
    if(this.editor.clip() == null) {
      return 0.35f;
    }
    final double trackW = Math.max(1.0, this.timelineCanvas.getWidth() - 32.0);
    final double keys = 8.0 / trackW * Math.max(1, this.editor.clip().keyframeCount() - 1);
    return (float)Math.max(0.1, Math.min(0.5, keys));
  }

  /** Zoom to fit the whole clip (zoom 1) or to the selected keys (with a margin). */
  void zoomToSelectionOrFit(final NavigableSet<Float> selectedKeys) {
    if(this.editor.clip() == null || this.editor.clip().keyframeCount() < 2) {
      return;
    }
    if(selectedKeys.size() < 2) {
      this.zoomSlider.setValue(1.0);
      return;
    }
    final double span = Math.max(1.0, selectedKeys.last() - selectedKeys.first() + 2.0);
    final double z = Math.max(1.0, Math.min(this.zoomSlider.getMax(), (this.editor.clip().keyframeCount() - 1) / span));
    this.zoomSlider.setValue(z);
    this.updateTrackSize();
    this.timelineScroll.setHvalue(0.0);
    this.ensurePlayheadVisible();
  }

  float xToKeyPos(final double mouseX) {
    final double pad = 16.0;
    final double w = Math.max(1.0, this.timelineCanvas.getWidth() - pad * 2);
    final float frac = (float)Math.max(0.0, Math.min(1.0, (mouseX - pad) / w));
    return frac * Math.max(1, this.editor.clip().keyframeCount() - 1);
  }

  void redraw() {
    final double w = this.timelineCanvas.getWidth();
    final double h = this.timelineCanvas.getHeight();
    if(w <= 0 || h <= 0) {
      return;
    }
    final GraphicsContext g = this.timelineCanvas.getGraphicsContext2D();
    g.setFill(Color.web("#181b20"));
    g.fillRect(0, 0, w, h);

    final double pad = 16.0;
    final double trackW = Math.max(1.0, w - pad * 2);
    final double nativeY = 16.0;
    final double corrY = 44.0;
    final double blendTop = 62.0;
    final double blendBot = h - 8.0;

    g.setStroke(Color.web("#3a424e"));
    g.setLineWidth(2.0);
    g.strokeLine(pad, nativeY, pad + trackW, nativeY);
    g.strokeLine(pad, corrY, pad + trackW, corrY);

    if(this.editor.clip() == null) {
      return;
    }
    final int count = this.editor.clip().keyframeCount();
    final int last = Math.max(1, count - 1);
    final double rx0 = pad + (this.editor.rangeStart() / (double)last) * trackW;
    final double rx1 = pad + (this.editor.rangeEnd() / (double)last) * trackW;
    g.setFill(Color.web("#253342"));
    g.fillRect(rx0, nativeY - 7, Math.max(2, rx1 - rx0), 14);

    // Blend-weight curve (M3)
    if(!this.editor.correctionLayer().keyframes.isEmpty() && blendBot > blendTop + 4) {
      g.setStroke(Color.web("#3fb950"));
      g.setLineWidth(1.5);
      final int steps = 64;
      double prevX = pad;
      double prevY = blendBot - this.editor.correctionLayer().blendWeightAt(0) * (blendBot - blendTop);
      for(int s = 1; s <= steps; s++) {
        final float kp = (s / (float)steps) * last;
        final double x = pad + (s / (double)steps) * trackW;
        final double y = blendBot - this.editor.correctionLayer().blendWeightAt(kp) * (blendBot - blendTop);
        g.strokeLine(prevX, prevY, x, y);
        prevX = x;
        prevY = y;
      }
    }

    // Native keyframes (slate-blue diamonds)
    final int activeKey = Math.round(this.editor.playheadKeyPos());
    for(int i = 0; i < count; i++) {
      final double x = count == 1 ? pad + trackW * 0.5 : pad + (i / (double)last) * trackW;
      final boolean isCur = i == activeKey && Math.abs(this.editor.playheadKeyPos() - activeKey) < 0.05f;
      g.setFill(isCur ? Color.web("#4dd9ff") : Color.web("#6e849c"));
      final double r = isCur ? 6.0 : 4.5;
      g.fillPolygon(new double[] {x, x + r, x, x - r}, new double[] {nativeY - r, nativeY, nativeY + r, nativeY}, 4);
    }

    // Corrective keyframes (bright amber circles/squares, draggable)
    for(final StudioCorrectionLayer.CorrectiveKeyframe kf : this.editor.correctionLayer().keyframes) {
      final double x = count == 1 ? pad + trackW * 0.5 : pad + (kf.keyPos / last) * trackW;
      final boolean isCur = Math.abs(kf.keyPos - this.editor.playheadKeyPos()) < 0.05f;
      final boolean isSel = this.editor.isTimelineKeySelected(kf.keyPos);
      if(isSel) {
        // selected: a larger square with a white outline (the playhead stays the cyan line; the key under it is yellow)
        g.setFill(isCur ? Color.web("#ffd166") : Color.web("#e879f9"));
        g.fillRect(x - 8, corrY - 8, 16, 16);
        g.setStroke(Color.WHITE);
        g.setLineWidth(2.5);
        g.strokeRect(x - 8, corrY - 8, 16, 16);
      } else {
        g.setFill(isCur ? Color.web("#ffd166") : Color.web("#ff9a2e"));
        g.fillOval(x - 6.5, corrY - 6.5, 13, 13);
        g.setStroke(Color.web("#1f2329"));
        g.setLineWidth(1.5);
        g.strokeOval(x - 6.5, corrY - 6.5, 13, 13);
      }
    }

    final double px = count == 1 ? pad + trackW * 0.5 : pad + (this.editor.playheadKeyPos() / last) * trackW;
    g.setStroke(Color.web("#4dd9ff"));
    g.setLineWidth(2.0);
    g.strokeLine(px, 4, px, h - 4);
    g.setFill(Color.web("#4dd9ff"));
    g.fillPolygon(new double[] {px - 5, px + 5, px}, new double[] {2, 2, 9}, 3);
  }
}
