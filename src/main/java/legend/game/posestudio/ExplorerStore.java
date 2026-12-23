package legend.game.posestudio;

import legend.game.posestudio.ExplorerIndex.Source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Phase 13: the cached index on disk. The cache lives under {@code pose-studio/outputs/scene-explorer/} (override: {@code -Dposestudio.explorer.cache=<file>}), never in the game installation. Opening the
 * Studio reads the cache and compares the source fingerprints; nothing is re-read from the game until the user asks (Refresh) or the cache is missing. A stale cache is still shown, marked as stale.
 */
public final class ExplorerStore {
  public enum State { FRESH, STALE, MISSING, DAMAGED }

  /** {@code changed} names the source ids whose fingerprint differs (stale), or the reason a cache is unusable. */
  public record Loaded(State state, ExplorerIndex index, String reason, List<String> changed) { }

  private ExplorerStore() { }

  public static Path defaultCache(final Path workspace) {
    final String p = System.getProperty("posestudio.explorer.cache", "");
    if(!p.isBlank()) {
      return Path.of(p).toAbsolutePath().normalize();
    }
    return workspace.resolve("pose-studio").resolve("outputs").resolve("scene-explorer").resolve("scene-index-v1.json");
  }

  /** Reads the cache and judges it against the current fingerprints. Never builds and never throws. */
  public static Loaded load(final Path cacheFile, final List<Source> current) {
    if(!Files.isRegularFile(cacheFile)) {
      return new Loaded(State.MISSING, null, "No index has been built yet.", List.of());
    }
    final ExplorerIndex idx;
    try {
      idx = ExplorerIndex.read(cacheFile);
    } catch(final IOException | RuntimeException ex) {
      return new Loaded(State.DAMAGED, null, "The saved index cannot be used (" + ex.getMessage() + "). Rebuild it.", List.of());
    }
    final List<String> changed = diff(idx.sources, current);
    if(changed.isEmpty()) {
      return new Loaded(State.FRESH, idx, "Index matches the current source files.", List.of());
    }
    return new Loaded(State.STALE, idx, "Source data changed since the index was built: " + String.join(", ", changed) + ".", changed);
  }

  static List<String> diff(final List<Source> saved, final List<Source> current) {
    final List<String> changed = new ArrayList<>();
    for(final Source c : current) {
      Source s = null;
      for(final Source x : saved) {
        if(x.id().equals(c.id())) {
          s = x;
          break;
        }
      }
      if(s == null || !s.equals(c)) {
        changed.add(c.id());
      }
    }
    for(final Source s : saved) {
      if(current.stream().noneMatch(c -> c.id().equals(s.id()))) {
        changed.add(s.id());
      }
    }
    return changed;
  }

  /** Builds and saves synchronously (tests, scripts). A cancelled build writes nothing. */
  public static ExplorerIndex rebuild(final ExplorerIndexBuilder.Roots roots, final Path cacheFile, final ExplorerIndexBuilder.Sink sink) throws IOException {
    final ExplorerIndex idx = new ExplorerIndexBuilder(roots, sink).build();
    idx.write(cacheFile);
    return idx;
  }

  public interface Listener {
    void progress(String phase, double fraction);

    void done(ExplorerIndex index);

    void failed(String message);

    void cancelled();
  }

  /** A background build with progress and cancellation. The listener is called on the build thread (the UI hops to the FX thread). */
  public static final class Job {
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final Thread thread;
    private volatile boolean finished;

    Job(final ExplorerIndexBuilder.Roots roots, final Path cacheFile, final Listener l) {
      this.thread = new Thread(() -> {
        try {
          final ExplorerIndex idx = rebuild(roots, cacheFile, new ExplorerIndexBuilder.Sink() {
            @Override
            public void progress(final String phase, final double fraction) {
              l.progress(phase, fraction);
            }

            @Override
            public boolean cancelled() {
              return Job.this.cancel.get();
            }
          });
          l.done(idx);
        } catch(final CancellationException ex) {
          l.cancelled();
        } catch(final IOException | RuntimeException ex) {
          l.failed(ex.getMessage() == null ? ex.toString() : ex.getMessage());
        } finally {
          this.finished = true;
        }
      }, "scene-explorer-index");
      this.thread.setDaemon(true);
    }

    public void cancel() {
      this.cancel.set(true);
    }

    public boolean finished() {
      return this.finished;
    }

    public Thread thread() {
      return this.thread;
    }
  }

  public static Job startBuild(final ExplorerIndexBuilder.Roots roots, final Path cacheFile, final Listener l) {
    final Job j = new Job(roots, cacheFile, l);
    j.thread.start();
    return j;
  }

  /** Convenience for the view: loads, or reports the state through {@code sink} without building. */
  public static Loaded loadFor(final ExplorerIndexBuilder.Roots roots, final Path cacheFile, final Consumer<String> log) {
    final Loaded l = load(cacheFile, new ExplorerIndexBuilder(roots, null).fingerprint());
    if(log != null) {
      log.accept(l.reason());
    }
    return l;
  }
}
