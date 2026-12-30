package legend.game.android;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;

/**
 * One-shot restart trampoline running in the dedicated `:phoenix` process.
 *
 * Title-screen Quit ends the engine loop on a thread whose process must die —
 * upstream statics never reset, so the engine cannot re-enter Main.main
 * in-process. A PendingIntent relaunch is BAL-blocked on modern Android
 * (background process may not start an Activity), so instead we start this
 * Activity while the main process is still foreground, it kills the main
 * pid, then launches a fresh MainActivity from a still-live foreground
 * context and destroys itself.
 */
public final class PhoenixActivity extends Activity {
  public static final String EXTRA_MAIN_PID = "phoenix_main_pid";

  @Override
  protected void onCreate(final Bundle state) {
    super.onCreate(state);
    final int mainPid = getIntent().getIntExtra(EXTRA_MAIN_PID, -1);
    if(mainPid > 0) {
      Process.killProcess(mainPid);
    }
    // Give AMS a beat to remove the dead MainActivity record — launching
    // into a singleTask task whose record is still (stale) alive just
    // brings the dying task to front and the app lands on home instead.
    try {
      Thread.sleep(250);
    } catch(final InterruptedException ignored) {
      Thread.currentThread().interrupt();
    }
    final Intent next = new Intent(this, MainActivity.class);
    // Quit always lands on the launcher — skip_launcher must not bounce the
    // user straight back into the game they just quit.
    next.putExtra("force_launcher", true);
    next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    startActivity(next);
    finish();
    Process.killProcess(Process.myPid());
  }
}
