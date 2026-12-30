package legend.game.android.displayprobe;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;
import legend.game.android.SecondaryDisplayController;
import legend.game.android.PartyDashboard;
import legend.game.android.PartyDashboard.Member;
import legend.game.android.PartyDashboard.Turn;

public final class ProbeActivity extends Activity {
  private static final String TAG = "SCDisplayProbe";
  private Presentation panel;
  private SecondaryDisplayController controller;
  private TextView primary;
  private String input = "Press a controller button";
  private int fixture = 3;

  private void showFixture() {
    final Member[] party = {
      new Member("Dart", 32, 1840, 2410, 64, 100, 375, 500, ""),
      new Member("Rose", 31, 328, 1900, 0, 80, 100, 300, "Poison"),
      new Member("Extraordinarily Long Name", 60, 0, 9999, 100, 100, 0, 0, "")
    };
    final Turn[] turns = {
      new Turn("Dart", false), new Turn("Guard A", true), new Turn("Rose", false),
      new Turn("Guard B", true), new Turn("Dart", false), new Turn("Wolf", true),
      new Turn("Rose", false), new Turn("Captain", true)
    };
    controller.bind(new PartyDashboard.Snapshot(java.util.Arrays.copyOf(party, fixture),
      fixture == 3 ? turns : new Turn[0], true));
    primary.setText("Party preview   /   " + fixture + " members\nTap to change party size");
  }

  @Override
  protected void onCreate(final Bundle state) {
    super.onCreate(state);
    primary = pattern(this, 0xff142743);
    setContentView(primary);
    if(getIntent().getBooleanExtra("dashboard", false)) {
      controller = new SecondaryDisplayController(this);
      controller.setEnabled(true);
      showFixture();
      primary.setOnClickListener(view -> {
        fixture = (fixture + 1) % 4;
        showFixture();
      });
      return;
    }
    if(getIntent().getBooleanExtra("lifecycle", false)) {
      controller = new SecondaryDisplayController(this);
      primary.setText("Tap to enable second screen");
      primary.setOnClickListener(view -> {
        view.setSelected(!view.isSelected());
        controller.setEnabled(view.isSelected());
        primary.setText(view.isSelected() ? "Tap to disable second screen" : "Tap to enable second screen");
      });
      return;
    }
    final DisplayManager manager = getSystemService(DisplayManager.class);
    final Display[] targets = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
    for(final Display display : manager.getDisplays()) {
      Log.i(TAG, display.toString());
    }
    if(targets.length != 1 || targets[0].getDisplayId() == Display.DEFAULT_DISPLAY) {
      primary.setText("Expected one secondary presentation display. Found " + targets.length);
      return;
    }
    panel = new Presentation(this, targets[0]);
    panel.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
    final TextView secondary = pattern(panel.getContext(), 0xff075348);
    panel.setContentView(secondary);
    secondary.setOnClickListener(view -> {
      input = "Lower touch received";
      Log.i(TAG, input);
    });
    panel.setOnDismissListener(dialog -> {
      Log.i(TAG, "Presentation dismissed");
      primary.setText("Display disconnected. Relaunch to retry.");
      panel = null;
    });
    try {
      panel.show();
      secondary.post(new Runnable() {
        @Override public void run() {
          if(panel == null || !secondary.isAttachedToWindow()) return;
          final long tick = SystemClock.elapsedRealtime() / 1000;
          final String info = "Display " + secondary.getDisplay().getDisplayId() + "   "
            + secondary.getWidth() + " x " + secondary.getHeight() + "   tick " + tick;
          secondary.setText("SEVERED CHAINS   /   LOWER\n" + info + "\n" + input);
          primary.setText("PRIMARY   /   " + primary.getWidth() + " x " + primary.getHeight()
            + "\nFocus " + hasWindowFocus() + "\n" + input + "\nBack exits the probe");
          Log.i(TAG, info + " primaryFocus=" + hasWindowFocus());
          secondary.postDelayed(this, 1000);
        }
      });
    } catch(final WindowManager.InvalidDisplayException | SecurityException ex) {
      Log.e(TAG, "Presentation unavailable", ex);
      primary.setText(ex.toString());
      panel = null;
    }
  }

  private static TextView pattern(final Context context, final int color) {
    final TextView text = new TextView(context);
    text.setGravity(Gravity.CENTER);
    text.setBackgroundColor(color);
    text.setTextSize(22);
    text.setTextColor(0xffffffff);
    return text;
  }

  @Override public boolean dispatchKeyEvent(final KeyEvent event) {
    if(KeyEvent.isGamepadButton(event.getKeyCode())) {
      input = KeyEvent.keyCodeToString(event.getKeyCode()) + " on primary";
      Log.i(TAG, input);
      return true;
    }
    return super.dispatchKeyEvent(event);
  }

  @Override protected void onStart() {
    super.onStart();
    if(controller != null) controller.start();
  }

  @Override protected void onResume() {
    super.onResume();
    if(controller != null) controller.refresh();
  }

  @Override protected void onStop() {
    if(controller != null) controller.stop();
    super.onStop();
  }

  @Override protected void onDestroy() {
    if(panel != null) panel.dismiss();
    super.onDestroy();
  }
}
