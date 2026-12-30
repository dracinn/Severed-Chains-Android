package legend.game.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Presentation;
import android.hardware.display.DisplayManager;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import java.util.ArrayList;

/** Activity-owned. All calls and display callbacks run on the UI thread. */
public final class SecondaryDisplayController implements DisplayManager.DisplayListener {
  private static final String TAG = "SC-Display";
  private final Activity activity;
  private final DisplayManager manager;
  private boolean started;
  private boolean enabled;
  private Presentation panel;
  private PartyDashboard dashboard;
  private PartyDashboard.Snapshot snapshot;

  public void bind(final PartyDashboard.Snapshot snapshot) {
    this.snapshot = snapshot;
    if(this.dashboard != null) this.dashboard.bind(snapshot);
  }
  private AlertDialog chooser;
  private int selected = Display.INVALID_DISPLAY;
  private boolean cancelled;

  public SecondaryDisplayController(final Activity activity) {
    this.activity = activity;
    this.manager = activity.getSystemService(DisplayManager.class);
  }

  public void start() {
    if(!this.started) {
      this.started = true;
      this.manager.registerDisplayListener(this, null);
    }
    this.refresh();
  }

  public void stop() {
    if(this.started) {
      this.started = false;
      this.manager.unregisterDisplayListener(this);
    }
    this.dismiss();
  }

  public void setEnabled(final boolean enabled) {
    this.enabled = enabled;
    if(!enabled) {
      this.selected = Display.INVALID_DISPLAY;
      this.cancelled = false;
    }
    this.refresh();
  }

  private void dismiss() {
    if(this.chooser != null) {
      this.chooser.dismiss();
      this.chooser = null;
    }
    if(this.panel != null) {
      this.panel.dismiss();
      this.panel = null;
      this.dashboard = null;
      if(this.activity instanceof final MainActivity main) {
        main.setTouchControlsSuppressed(false);
      }
      Log.i(TAG, "Secondary display released");
    }
  }

  public void refresh() {
    if(!this.started || !this.enabled || this.activity.isFinishing() || this.activity.isDestroyed()) {
      this.dismiss();
      return;
    }

    final int host = this.activity.getWindowManager().getDefaultDisplay().getDisplayId();
    final ArrayList<Display> candidates = new ArrayList<>();
    Display target = null;
    for(final Display display : this.manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
      if(display.getDisplayId() == host || !display.isValid()) continue;
      candidates.add(display);
      if(display.getDisplayId() == this.selected) target = display;
    }
    if(target == null && candidates.size() == 1 && this.selected == Display.INVALID_DISPLAY) {
      target = candidates.get(0);
    }
    if(target == null) {
      if(this.panel != null) this.dismiss();
      if(!candidates.isEmpty() && this.chooser == null && !this.cancelled) {
        final String[] names = new String[candidates.size()];
        for(int i = 0; i < names.length; i++) {
          final Display display = candidates.get(i);
          names[i] = display.getName() + " (" + display.getDisplayId() + ")";
        }
        this.chooser = new AlertDialog.Builder(this.activity)
          .setTitle("Choose second screen")
          .setItems(names, (dialog, index) -> {
            this.selected = candidates.get(index).getDisplayId();
            this.chooser = null;
            this.refresh();
          })
          .setOnCancelListener(dialog -> {
            this.cancelled = true;
            this.chooser = null;
          }).show();
      }
      return;
    }

    if(target.getState() != Display.STATE_ON) {
      this.dismiss();
      return;
    }
    if(this.panel != null && this.panel.isShowing()
      && this.panel.getDisplay().getDisplayId() == target.getDisplayId()) return;
    this.dismiss();
    try {
      final Presentation next = new Presentation(this.activity, target);
      next.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
      final PartyDashboard view = new PartyDashboard(next.getContext());
      view.addOnAttachStateChangeListener(new PartyFeed(view));
      view.bind(this.snapshot);
      next.setContentView(view);
      next.setOnDismissListener(dialog -> {
        if(this.panel == next) {
          this.panel = null;
          this.dashboard = null;
        }
      });
      next.show();
      this.panel = next;
      this.dashboard = view;
      if(this.activity instanceof final MainActivity main) {
        main.setTouchControlsSuppressed(true);
      }
      Log.i(TAG, "Connected display " + target.getDisplayId());
    } catch(final WindowManager.InvalidDisplayException | WindowManager.BadTokenException | SecurityException ex) {
      Log.w(TAG, "Secondary display unavailable", ex);
    }
  }

  @Override public void onDisplayAdded(final int id) {
    this.resetChooser();
    this.refresh();
  }

  @Override public void onDisplayRemoved(final int id) {
    this.resetChooser();
    this.refresh();
  }

  private void resetChooser() {
    if(this.chooser != null) this.chooser.dismiss();
    this.chooser = null;
    this.cancelled = false;
  }

  @Override public void onDisplayChanged(final int id) {
    this.refresh();
  }
}
