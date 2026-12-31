package legend.game.android;

import legend.game.inventory.screens.HorizontalAlign;
import legend.game.inventory.screens.controls.Checkbox;
import legend.game.saves.BoolConfigEntry;
import legend.game.saves.ConfigCategory;
import legend.game.saves.ConfigCollection;
import legend.game.saves.ConfigStorageLocation;

/**
 * Options &gt; Other toggle: keep the game window visible above the
 * keyguard (and wake the screen at launch), the original always-on port
 * behaviour. Off by default so the lockscreen works like every other app.
 * Mirrors into the AndroidEnv pref that MainActivity reads in onCreate —
 * takes effect on next launch.
 */
public class ShowOverLockscreenConfigEntry extends BoolConfigEntry {
  public ShowOverLockscreenConfigEntry() {
    super(false, ConfigStorageLocation.GLOBAL, ConfigCategory.OTHER);

    this.setEditControl((current, gameState) -> {
      final Checkbox checkbox = new Checkbox();
      checkbox.setHorizontalAlign(HorizontalAlign.RIGHT);
      checkbox.setChecked(AndroidEnv.showOverLockscreen());
      checkbox.onToggled(val -> gameState.setConfig(this, val));
      return checkbox;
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

  @Override
  public void onChange(final ConfigCollection configCollection, final Boolean oldValue, final Boolean newValue) {
    super.onChange(configCollection, oldValue, newValue);
    AndroidEnv.setShowOverLockscreen(newValue);
  }
}
