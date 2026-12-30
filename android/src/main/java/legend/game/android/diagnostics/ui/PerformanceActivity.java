package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

import legend.game.android.diagnostics.capture.GraphicsDiagnostics;
import legend.game.android.diagnostics.capture.PerformanceDiagnostics;

import java.util.Locale;

/**
 * Developer performance screen: frame-time stats over the recent ring,
 * a scrolling heap graph, and renderer identity. Refreshes twice a second.
 * GPU timing is deliberately absent — no reliable cross-vendor GLES query.
 */
public class PerformanceActivity extends Activity {
  private LinearLayout column;
  private HeapGraph graph;

  private final Runnable ticker = new Runnable() {
    @Override
    public void run() {
      PerformanceActivity.this.refresh();
      if(PerformanceActivity.this.column != null) {
        PerformanceActivity.this.column.postDelayed(this, 500);
      }
    }
  };

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    this.column = DiagUi.scaffold(this, "Performance", null);

    final LinearLayout statsCard = DiagUi.card(this);
    statsCard.setTag("stats");
    this.column.addView(statsCard);

    this.column.addView(spacer(14));

    final LinearLayout heapCard = DiagUi.card(this);
    heapCard.addView(DiagUi.tag(this, "HEAP (last 10 min)"));
    this.graph = new HeapGraph(this);
    heapCard.addView(this.graph, new LinearLayout.LayoutParams(
      android.view.ViewGroup.LayoutParams.MATCH_PARENT, DiagUi.dp(this, 120)));
    this.column.addView(heapCard);

    this.column.postDelayed(this.ticker, 500);
  }

  @Override
  protected void onDestroy() {
    if(this.column != null) {
      this.column.removeCallbacks(this.ticker);
    }
    super.onDestroy();
  }

  private void refresh() {
    if(this.column == null) {
      return;
    }
    final LinearLayout statsCard = this.column.findViewWithTag("stats");
    if(statsCard == null) {
      return;
    }
    statsCard.removeAllViews();
    statsCard.addView(DiagUi.tag(this, "FRAME TIMES (recent window)"));

    final PerformanceDiagnostics.Stats st = PerformanceDiagnostics.frameStats();
    if(st.frames == 0) {
      statsCard.addView(DiagUi.text(this, "No frames sampled — start the game.", DiagUi.DIM, 12, false));
    } else {
      statsCard.addView(DiagUi.text(this, String.format(Locale.US,
        "%.1f FPS avg · %.1f FPS 1%% low%n"
          + "avg %.2f ms · p50 %.2f · p95 %.2f · p99 %.2f · max %.2f",
        st.avgFps, st.onePctLowFps, st.avgMs, st.p50Ms, st.p95Ms, st.p99Ms, st.maxMs),
        DiagUi.TEXT, 12.5f, false));
    }

    statsCard.addView(DiagUi.tag(this, "RUNTIME"));
    statsCard.addView(DiagUi.text(this, sampleHeap(), DiagUi.TEXT, 12.5f, false));
    statsCard.addView(DiagUi.text(this, "Renderer: " + GraphicsDiagnostics.backend()
        + " · GPU timing: unavailable on GLES",
      DiagUi.DIM, 11f, false));

    this.graph.invalidate();
  }

  private static String sampleHeap() {
    final Runtime rt = Runtime.getRuntime();
    final long used = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
    final long max = rt.maxMemory() / (1024 * 1024);
    return String.format(Locale.US, "Heap %d / %d MB · threads %d",
      used, max, Thread.activeCount());
  }

  private View spacer(final int dp) {
    final View v = new View(this);
    v.setLayoutParams(new LinearLayout.LayoutParams(1, DiagUi.dp(this, dp)));
    return v;
  }

  /** Scrolling heap-usage sparkline from the sampler ring. */
  private static final class HeapGraph extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();

    HeapGraph(final android.content.Context context) {
      super(context);
      this.line.setColor(DiagUi.GOLD);
      this.line.setStrokeWidth(3f);
      this.fill.setColor(0x22d8b45a);
      this.grid.setColor(0x1affffff);
      this.grid.setStrokeWidth(1f);
    }

    @Override
    protected void onDraw(final Canvas canvas) {
      super.onDraw(canvas);
      final int w = this.getWidth();
      final int h = this.getHeight();
      canvas.drawColor(Color.TRANSPARENT);
      canvas.drawLine(0, h / 2f, w, h / 2f, this.grid);

      final long[][] series = PerformanceDiagnostics.heapSeries(240);
      if(series.length < 2) {
        return;
      }
      long max = 1;
      for(final long[] s : series) {
        max = Math.max(max, s[1]);
      }
      final float stepX = w / (float)(series.length - 1);
      float prevX = 0, prevY = h - (float)series[0][1] / max * (h - 8) - 4;
      for(int i = 1; i < series.length; i++) {
        final float x = i * stepX;
        final float y = h - (float)series[i][1] / max * (h - 8) - 4;
        canvas.drawLine(prevX, prevY, x, y, this.line);
        prevX = x;
        prevY = y;
      }
    }
  }
}
