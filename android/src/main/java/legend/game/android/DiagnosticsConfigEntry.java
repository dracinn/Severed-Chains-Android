package legend.game.android;

import android.content.Intent;

import legend.game.inventory.screens.controls.Button;
import legend.game.saves.BoolConfigEntry;
import legend.game.saves.ConfigCategory;
import legend.game.saves.ConfigStorageLocation;

/**
 * Options &gt; Other row that opens the native diagnostics screen — the
 * in-game entry point to log viewing, crash history and report export.
 * The stored value is unused; the "Open" button is the whole control.
 */
public class DiagnosticsConfigEntry extends BoolConfigEntry {
  public DiagnosticsConfigEntry() {
    super(false, ConfigStorageLocation.GLOBAL, ConfigCategory.OTHER);

    this.setEditControl((current, gameState) -> {
      final Button button = new Button(() -> "Open");
      button.onPressed(() -> {
        final android.content.Context context = AndroidEnv.context();
        if(context != null) {
          final Intent intent = new Intent(context,
            legend.game.android.diagnostics.ui.DiagnosticsActivity.class);
          intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
          context.startActivity(intent);
        }
      });
      return button;
    });
  }

  @Override
  public boolean hasHelp() {
    return true;
  }

  @Override
  public boolean availableInBattle() {
    return false;
  }
}
