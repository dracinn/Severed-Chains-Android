package legend.game.posestudio;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * M5-F.1: runs a long operation off the JavaFX thread with visible feedback (message, busy cursor, disabled controls through {@link #busy})
 * and returns its result or failure on the JavaFX thread. A failure is never swallowed: it is logged and shown beside the control.
 */
final class StudioBusy {
  final BooleanProperty busy = new SimpleBooleanProperty();
  private final Label message;
  private final Node scope;

  StudioBusy(final Label message, final Node scope) {
    this.message = message;
    this.scope = scope;
  }

  /** A completion step that may fail with a checked exception. */
  interface Done<T> {
    void accept(T value) throws Exception;
  }

  <T> void run(final String progress, final String operation, final String[] assets, final Callable<T> work, final Done<T> done) {
    if(this.busy.get()) {
      return;
    }
    this.busy.set(true);
    this.message.setStyle("-fx-text-fill: #444444;");
    this.message.setText(progress);
    this.scope.setCursor(Cursor.WAIT);
    final Task<T> task = new Task<>() {
      @Override
      protected T call() throws Exception {
        return work.call();
      }
    };
    task.setOnSucceeded(e -> {
      this.finish();
      try {
        this.message.setText("");
        done.accept(task.getValue());
      } catch(final Exception | LinkageError ex) {
        this.fail(operation, ex, assets);
      }
    });
    task.setOnFailed(e -> {
      this.finish();
      this.fail(operation, task.getException(), assets);
    });
    final Thread t = new Thread(task, "studio-busy-" + operation);
    t.setDaemon(true);
    t.start();
  }

  void fail(final String operation, final Throwable t, final String... assets) {
    this.message.setStyle("-fx-text-fill: #b00020; -fx-font-weight: bold;");
    this.message.setText(StudioFailure.report(operation, t, assets));
  }

  private void finish() {
    this.scope.setCursor(Cursor.DEFAULT);
    this.busy.set(false);
  }

  static boolean onFx() {
    return Platform.isFxApplicationThread();
  }
}
