package legend.game.android.diagnostics.capture;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

/**
 * Lightweight performance sampling for the diagnostics UI and reports:
 * a ring of recent frame times fed from AndroidWindow.tick plus a slow
 * background sampler for heap/GC state. GPU timing is marked unavailable
 * — GLES drivers don't expose a reliable cross-vendor query.
 */
public final class PerformanceDiagnostics {
  private static final int FRAME_RING = 1000;
  private static final int SAMPLE_RING = 300;
  private static final long SAMPLE_MS = 2_000;

  private static final long[] frameNs = new long[FRAME_RING];
  private static int frameIndex;
  private static int frameCount;

  private static final Sample[] samples = new Sample[SAMPLE_RING];
  private static int sampleIndex;
  private static int sampleCount;
  private static Thread sampler;

  private static final class Sample {
    long timeMs;
    long heapUsedBytes;
    long heapMaxBytes;
    int threads;
    long gcCount;
    long gcTimeMs;
  }

  private PerformanceDiagnostics() { }

  /** Per-frame hook — called from AndroidWindow.tick (render thread). */
  public static void frame(final long deltaNs) {
    frameNs[frameIndex] = deltaNs;
    frameIndex = (frameIndex + 1) % FRAME_RING;
    if(frameCount < FRAME_RING) {
      frameCount++;
    }
  }

  /** Starts the slow sampler; idempotent. */
  public static void startSampler() {
    if(sampler != null) {
      return;
    }
    sampler = new Thread(PerformanceDiagnostics::sampleLoop, "sc-perf-sampler");
    sampler.setDaemon(true);
    sampler.start();
  }

  private static void sampleLoop() {
    while(true) {
      final Sample s = new Sample();
      s.timeMs = System.currentTimeMillis();
      final Runtime rt = Runtime.getRuntime();
      s.heapMaxBytes = rt.maxMemory();
      s.heapUsedBytes = rt.totalMemory() - rt.freeMemory();
      s.threads = Thread.activeCount();
      try {
        for(final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
          final long c = gc.getCollectionCount();
          final long t = gc.getCollectionTime();
          if(c >= 0) {
            s.gcCount += c;
          }
          if(t >= 0) {
            s.gcTimeMs += t;
          }
        }
      } catch(final RuntimeException | Error ignored) { }
      synchronized(samples) {
        samples[sampleIndex] = s;
        sampleIndex = (sampleIndex + 1) % SAMPLE_RING;
        if(sampleCount < SAMPLE_RING) {
          sampleCount++;
        }
      }
      try {
        Thread.sleep(SAMPLE_MS);
      } catch(final InterruptedException e) {
        return;
      }
    }
  }

  /** Snapshot of frame-time stats over the ring window. */
  public static Stats frameStats() {
    final Stats st = new Stats();
    if(frameCount == 0) {
      return st;
    }
    final long[] copy = new long[frameCount];
    final int start = frameCount < FRAME_RING ? 0 : frameIndex;
    for(int i = 0; i < frameCount; i++) {
      copy[i] = frameNs[(start + i) % FRAME_RING];
    }
    Arrays.sort(copy);
    st.frames = frameCount;
    long ringSum = 0;
    for(final long ns : copy) {
      ringSum += ns;
    }
    st.avgMs = ringSum / (double)frameCount / 1e6;
    st.p50Ms = copy[frameCount / 2] / 1e6;
    st.p95Ms = copy[(int)(frameCount * 0.95)] / 1e6;
    st.p99Ms = copy[(int)(frameCount * 0.99)] / 1e6;
    st.maxMs = copy[frameCount - 1] / 1e6;
    // 1% low: average of the worst 1% of frames
    final int lowN = Math.max(1, frameCount / 100);
    long lowSum = 0;
    for(int i = frameCount - lowN; i < frameCount; i++) {
      lowSum += copy[i];
    }
    st.onePctLowFps = 1e9 / (lowSum / (double)lowN);
    st.avgFps = st.avgMs > 0 ? 1000.0 / st.avgMs : 0;
    return st;
  }

  public static final class Stats {
    public int frames;
    public double avgMs, p50Ms, p95Ms, p99Ms, maxMs;
    public double avgFps, onePctLowFps;
  }

  /** Recent heap/GC samples, oldest first. */
  public static long[][] heapSeries(final int max) {
    synchronized(samples) {
      final int n = Math.min(sampleCount, max);
      final long[][] out = new long[n][2];
      final int start = (sampleIndex - n + SAMPLE_RING) % SAMPLE_RING;
      for(int i = 0; i < n; i++) {
        final Sample s = samples[(start + i) % SAMPLE_RING];
        out[i][0] = s.timeMs;
        out[i][1] = s.heapUsedBytes;
      }
      return out;
    }
  }

  public static Sample latestSample() {
    synchronized(samples) {
      return sampleCount == 0 ? null : samples[(sampleIndex - 1 + SAMPLE_RING) % SAMPLE_RING];
    }
  }

  /** Frame times + heap/GC samples as CSV for the exported report. */
  public static String csv() {
    final StringBuilder sb = new StringBuilder(4096);
    sb.append("time_ms,heap_used_bytes,heap_max_bytes,threads,gc_count,gc_time_ms\n");
    synchronized(samples) {
      final int start = sampleCount < SAMPLE_RING ? 0 : sampleIndex;
      for(int i = 0; i < sampleCount; i++) {
        final Sample s = samples[(start + i) % SAMPLE_RING];
        if(s == null) {
          continue;
        }
        sb.append(String.format(Locale.US, "%d,%d,%d,%d,%d,%d%n",
          s.timeMs, s.heapUsedBytes, s.heapMaxBytes, s.threads, s.gcCount, s.gcTimeMs));
      }
    }
    sb.append("\nframe_ns\n");
    final int start = frameCount < FRAME_RING ? 0 : frameIndex;
    for(int i = 0; i < frameCount; i++) {
      sb.append(frameNs[(start + i) % FRAME_RING]).append('\n');
    }
    return sb.toString();
  }
}
