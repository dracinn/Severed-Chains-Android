package legend.game.android;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.List;
import java.util.TreeMap;

/** Device-local observations and shortcuts, independent of campaign saves. */
final class FieldJournal {
  record Entry(String name, int hp, String element, String weakness, String icon, String area, int xp, int gold, String loot) {}
  private final SharedPreferences prefs;
  private final TreeMap<String, Entry> entries = new TreeMap<>();
  List<Entry> catalog = List.of();

  FieldJournal(final Context context) {
    this.prefs = context.getSharedPreferences("sc_field_journal", Context.MODE_PRIVATE);
    for(final var pair : this.prefs.getAll().entrySet()) {
      if(!pair.getKey().startsWith("enemy/") || !(pair.getValue() instanceof String value)) continue;
      try {
        final JSONArray row = new JSONArray(value);
        this.entries.put(pair.getKey(), new Entry(row.getString(0), row.getInt(1), row.getString(2),
          row.getString(3), row.getString(4), row.getString(5), row.optInt(6, -1), row.optInt(7, -1), row.optString(8, "")));
      } catch(final JSONException ignored) {
        // A future encounter will replace an unreadable entry.
      }
    }
    this.catalog = List.copyOf(this.entries.values());
  }

  void encounter(final PartyDashboard.Enemy enemy, final String area) {
    final String icon = enemy.icon() == null ? "" : enemy.icon();
    final String key = "enemy/" + enemy.name() + "/" + icon;
    final Entry entry = new Entry(enemy.name(), enemy.maxHp(), enemy.element(), enemy.weakTo(), icon, area, enemy.xp(), enemy.gold(), enemy.loot());
    if(entry.equals(this.entries.get(key))) return;
    this.entries.put(key, entry);
    this.catalog = List.copyOf(this.entries.values());
    final JSONArray row = new JSONArray().put(entry.name()).put(entry.hp()).put(entry.element())
      .put(entry.weakness()).put(icon).put(area).put(entry.xp()).put(entry.gold()).put(entry.loot());
    this.prefs.edit().putString(key, row.toString()).apply();
  }

  boolean pinned(final String id) { return this.prefs.getBoolean("pin/" + id, false); }

  void toggle(final String id) {
    this.prefs.edit().putBoolean("pin/" + id, !this.pinned(id)).apply();
  }
}
