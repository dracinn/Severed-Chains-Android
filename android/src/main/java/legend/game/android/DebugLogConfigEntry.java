package legend.game.android;

import legend.game.inventory.screens.HorizontalAlign;
import legend.game.inventory.screens.controls.Checkbox;
import legend.game.saves.BoolConfigEntry;
import legend.game.saves.ConfigCategory;
import legend.game.saves.ConfigCollection;
import legend.game.saves.ConfigStorageLocation;

/**
 * Options &gt; Other toggle that writes a verbose engine log
 * (debug-&lt;ts&gt;.log) into Documents/Severed Chains/logs/ — the same
 * output debug builds always produce, for release users reporting bugs
 * that don't crash. Mirrors into the AndroidEnv pref that
 * {@link GameLog#verboseEnabled()} reads at boot; enabling also attaches
 * the appender immediately so logging starts mid-session, while disabling
 * takes effect on next launch.
 */
public class DebugLogConfigEntry extends BoolConfigEntry {
  public DebugLogConfigEntry() {
    super(false, ConfigStorageLocation.GLOBAL, ConfigCategory.OTHER);

    this.setEditControl((current, gameState) -> {
      final Checkbox checkbox = new Checkbox();
      checkbox.setHorizontalAlign(HorizontalAlign.RIGHT);
      checkbox.setChecked(AndroidEnv.debugLogging());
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
    AndroidEnv.setDebugLogging(newValue);
    if(newValue) {
      // Attach now — full boot logs still require a restart, but from this
      // point on the session's engine output is captured.
      GameLog.attachVerboseAppender();
    }
  }
}
