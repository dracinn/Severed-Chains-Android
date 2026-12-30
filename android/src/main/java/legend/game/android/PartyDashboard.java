package legend.game.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;

/** Interactive lower-screen companion dashboard. Logical canvas is 1240 x 1080. */
public final class PartyDashboard extends View {
  public record Star(String area, String hint, boolean found) {}
  public record Point(float x, float z) {}
  public record Tile(List<Point> vertices, int flags) {}
  public record Pin(Point pos, String label, int destination) {}
  public record Floor(int cut, List<Tile> tiles, List<Pin> pins) {}
  public record Room(Floor current, Point player, List<Floor> visited) {}
  public record Gear(String name, String description, List<Integer> stats) {}
  public record Comparison(int slot, Gear equipped, List<Gear> options) {}
  public record Progress(int xp, int next, int dxp, int nextD) {}
  public record Supply(String id, String name, String description, int count, boolean field, boolean battle, boolean all) {}
  public record Info(String location, String chapter, int gold, int stardust, List<Star> stars, Room room, List<Supply> supplies) {}

  public record Mastery(String name, int level, int max, int xp, int target, boolean complete,
                        int hits, int sp, int damage) {}
  public record Details(String id, Mastery addition, List<String> gear, List<String> effects, Comparison comparison, Progress progress) {}

  public record Member(String name, int level, int dLevel, int hp, int maxHp, int mp, int maxMp,
                       int sp, int maxSp, String status, boolean dragoon, int elementColor,
                       Bitmap portrait, Details details, boolean acting) {
    Member inactive() {
      return acting ? new Member(name, level, dLevel, hp, maxHp, mp, maxMp, sp, maxSp, status,
        dragoon, elementColor, portrait, details, false) : this;
    }

    public Member(final String name, final int level, final int hp, final int maxHp,
                  final int mp, final int maxMp, final int sp, final int maxSp, final String status) {
      this(name, level, 0, hp, maxHp, mp, maxMp, sp, maxSp, status, false, GOLD, null, null, false);
    }
  }

  public record Enemy(String name, int hp, int maxHp, String element, int elementColor,
                      String weakTo, int weakColor, String status, String icon, int xp, int gold, String loot) {}

  public record Turn(String name, boolean enemy, String icon, boolean forced, boolean targeted) {
    public Turn(final String name, final boolean enemy) {
      this(name, enemy, null, false, false);
    }
  }

  public record MapNode(String name, float x, float y, boolean current, boolean visited) {}

  public static final class MapData {
    private final String title;
    private final String subtitle;
    private final boolean worldMap;
    private final MapNode[] nodes;
    private final float playerX;
    private final float playerY;

    public MapData(final String title, final String subtitle, final boolean worldMap,
                   final MapNode[] nodes, final float playerX, final float playerY) {
      this.title = title;
      this.subtitle = subtitle;
      this.worldMap = worldMap;
      this.nodes = nodes.clone();
      this.playerX = playerX;
      this.playerY = playerY;
    }

    @Override public boolean equals(final Object o) {
      if(this == o) return true;
      if(!(o instanceof final MapData other)) return false;
      return this.worldMap == other.worldMap
        && Float.compare(this.playerX, other.playerX) == 0
        && Float.compare(this.playerY, other.playerY) == 0
        && this.title.equals(other.title)
        && this.subtitle.equals(other.subtitle)
        && Arrays.equals(this.nodes, other.nodes);
    }

    @Override public int hashCode() {
      return Arrays.hashCode(this.nodes) * 31 + this.title.hashCode();
    }
  }

  public static final class Snapshot {
    private final Member[] party;
    private final Turn[] turns;
    private final Enemy[] enemies;
    private final Info info;
    private final MapData map;
    private final boolean preview;

    public Snapshot(final Member[] party, final Turn[] turns, final boolean preview) {
      this(party, turns, new Enemy[0], null, null, preview);
    }

    public Snapshot(final Member[] party, final Turn[] turns, final Info info, final boolean preview) {
      this(party, turns, new Enemy[0], info, null, preview);
    }

    public Snapshot(final Member[] party, final Turn[] turns, final Enemy[] enemies,
                    final Info info, final MapData map, final boolean preview) {
      this.party = party.clone();
      this.turns = turns.clone();
      this.enemies = enemies == null ? new Enemy[0] : enemies.clone();
      this.info = info;
      this.map = map;
      this.preview = preview;
    }
  }

  private static final int BG_DARK = 0xff070e1d;
  private static final int GOLD = 0xffedce91;
  private static final int GOLD_BRIGHT = 0xffffe39c;
  private static final int WHITE = 0xfff5f5ed;
  private static final int MUTED = 0xffa7bdd4;
  private static final int STAR_BLUE = 0xffb8e4ff;
  private static final int RED = 0xffff8378;
  private static final int YELLOW = 0xfff5d45d;
  private static final int GREEN = 0xff5ce0b5;
  private static final int BLUE = 0xff66baff;
  private static final int ENEMY_BLUE = 0xff4ea4ff;
  private static final int FRAME_LIGHT = 0xffd5d3c6;
  private static final int FRAME_DARK = 0xff556782;
  private static final int FRAME_INNER = 0xff283e63;
  private static final Typeface HEADING = Typeface.create("serif", Typeface.BOLD);
  private static final Typeface LABEL = Typeface.create("sans-serif-medium", Typeface.NORMAL);

  private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
  private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final HashMap<String, Bitmap> icons = new HashMap<>();
  private final RectF destination = new RectF();
  private final Path starPath = new Path();
  private final LinearGradient headerGrad = new LinearGradient(0, 0, 0, 94, 0xff16336e, 0xff091738, Shader.TileMode.CLAMP);
  private final LinearGradient cardGrad = new LinearGradient(0, 0, 0, 216, 0xff132c60, 0xff091636, Shader.TileMode.CLAMP);
  private final LinearGradient dragoonGrad = new LinearGradient(0, 0, 0, 216, 0xff1d3875, 0xff0d1c44, Shader.TileMode.CLAMP);
  private final LinearGradient actingGrad = new LinearGradient(0, 0, 0, 190, 0xff384875, 0xff19254c, Shader.TileMode.CLAMP);
  private final LinearGradient enemyGrad = new LinearGradient(0, 0, 0, 148, 0xff341827, 0xff1a0d17, Shader.TileMode.CLAMP);
  private final LinearGradient mapGrad = new LinearGradient(0, 0, 0, 910, 0xff0d2044, 0xff071228, Shader.TileMode.CLAMP);
  private final LinearGradient modalGrad = new LinearGradient(0, 0, 0, 740, 0xff16336e, 0xff081533, Shader.TileMode.CLAMP);

  // Interactive hit rectangles in logical 1240 x height space
  private final RectF btnMap = new RectF();
  private final RectF btnSettings = new RectF();
  private final RectF modalBox = new RectF();
  private final RectF btnClose = new RectF();
  private final RectF[] settingRows = new RectF[6];

  private float drawOffsetX;
  private float drawOffsetY;
  private float drawScale = 1f;

  private Snapshot data;
  private volatile Snapshot drawn;
  private volatile boolean showingMap;
  private volatile boolean settingsOpen;
  private volatile String inspected;
  private int effectsPage;
  private volatile int gearSlot = -1;
  private enum Tool { PARTY, ITEMS, BESTIARY, XP }
  private volatile Tool tool = Tool.PARTY;
  private final FieldJournal journal;
  private int filter;
  private Supply selectedSupply;
  private boolean usingItem;
  private String itemMessage = "";

  void itemResult(final String message) {
    this.usingItem = false;
    this.selectedSupply = null;
    this.itemMessage = message;
    this.invalidate();
  }
  private final List<Supply> visibleItems = new java.util.ArrayList<>();
  private final RectF shortcuts = new RectF();
  private static final String[] FILTERS = {"ALL", "FIELD", "BATTLE", "PINNED"};

  boolean inventoryOpen() { return this.tool == Tool.ITEMS; }

  private volatile boolean starsOpen;
  private boolean missingOnly;
  private boolean atlas;
  private boolean follow;
  private int browseCut = -1;
  private int liveCut = -1;
  private String pinText = "";
  private record Hit(float x, float y, Pin pin) {}
  private final java.util.ArrayList<Hit> pinHits = new java.util.ArrayList<>();
  private final RectF floorsButton = new RectF();
  private final RectF zoom = new RectF();
  private int page;
  private int pages;
  private final RectF starButton = new RectF();
  private final RectF switchMap = new RectF();

  boolean mapOpen() { return this.showingMap; }

  int comparisonSlot(final String id) {
    return id.equals(this.inspected) ? this.gearSlot : -1;
  }

  private final RectF[] cards = {new RectF(), new RectF(), new RectF()};
  private final RectF nextEffects = new RectF();
  private static final String[] SLOTS = {"Weapon", "Helmet", "Armour", "Boots", "Accessory"};

  private Member selected() {
    if(this.inspected != null && this.data != null) {
      for(final Member m : this.data.party) {
        if(m.details() != null && this.inspected.equals(m.details().id())) return m;
      }
    }
    return null;
  }

  boolean coversParty() {
    return this.tool != Tool.PARTY || this.starsOpen || this.inspected != null || this.settingsOpen || this.showingMap;
  }
  private boolean lastWorldMap;

  boolean hasDrawn(final Snapshot snapshot) {
    return snapshot != null && this.drawn == snapshot;
  }

  boolean isShowingPartyStats(final Snapshot snapshot) {
    // Keep the action bar stable while a newer HP or turn snapshot waits for the UI thread.
    final Snapshot displayed = this.drawn;
    return snapshot != null && snapshot.party.length > 0 && displayed != null
      && displayed.party.length > 0 && !this.coversParty();
  }

  public PartyDashboard(final Context context) {
    super(context);
    this.journal = new FieldJournal(context);
    DashboardPrefs.load(context);
    this.setBackgroundColor(BG_DARK);
    for(int i = 0; i < this.settingRows.length; i++) this.settingRows[i] = new RectF();
  }

  public void bind(final Snapshot data) {
    this.data = data;
    if(data == null) this.itemResult("");
    if(data == null || data.info == null) this.tool = Tool.PARTY;
    else if(!data.preview) {
      for(final Enemy enemy : data.enemies) this.journal.encounter(enemy, data.info.location());
    }
    final boolean worldNow = data != null && data.map != null && data.map.worldMap;
    if(worldNow != this.lastWorldMap) {
      this.lastWorldMap = worldNow;
      if(DashboardPrefs.autoWorldMap()) {
        this.showingMap = worldNow;
      }
    }
    if(this.showingMap || this.selected() == null) this.inspected = null;
    if(this.inspected == null) this.gearSlot = -1;
    if(data == null || data.info == null) this.starsOpen = false;
    if(data == null) {
      this.icons.clear();
    } else {
      for(final Turn turn : data.turns) this.loadIcon(turn.icon());
      for(final Enemy enemy : data.enemies) this.loadIcon(enemy.icon());
    }
    this.invalidate();
  }

  private void loadIcon(final String relPath) {
    if(relPath == null || this.icons.containsKey(relPath)) return;
    final File file = new File(this.getContext().getFilesDir(), "mods/iconturnorder/" + relPath);
    this.icons.put(relPath, file.exists() ? BitmapFactory.decodeFile(file.getPath()) : null);
  }

  @Override public boolean onTouchEvent(final MotionEvent event) {
    if(event.getAction() != MotionEvent.ACTION_UP) return true;
    final float lx = (event.getX() - this.drawOffsetX) / this.drawScale;
    final float ly = (event.getY() - this.drawOffsetY) / this.drawScale;

    if(this.tool != Tool.PARTY) {
      if(this.usingItem) return true;
      if(this.selectedSupply != null) {
        if(this.btnClose.contains(lx, ly)) this.selectedSupply = null;
        else if(lx >= 90 && lx <= 1150 && ly >= 300 && ly < 840) {
          final int index = (int)((ly - 300) / 180);
          if((ly - 300) % 180 < 148 && index < (this.selectedSupply.all() ? 1 : this.data.party.length)) {
            final String target = this.selectedSupply.all() ? "" : this.data.party[index].details().id();
            this.usingItem = PartyFeed.requestUse(this, new PartyFeed.Use(this.data, this.selectedSupply.id(), target));
          }
        }
        this.invalidate();
        return true;
      }
      this.itemMessage = "";
      if(this.btnClose.contains(lx, ly)) this.tool = Tool.PARTY;
      else if(this.tool == Tool.ITEMS && ly >= 150 && ly <= 222 && lx >= 72 && lx < 1168) {
        this.filter = (int)((lx - 72) / 274);
        this.page = 0;
      } else if(this.tool == Tool.ITEMS && ly >= 240 && ly < 926 && lx >= 60 && lx <= 1180) {
        final int index = this.page * 7 + (int)((ly - 240) / 98);
        if(index < this.visibleItems.size()) {
          final Supply item = this.visibleItems.get(index);
          if(lx < 165) this.journal.toggle(item.id());
          else if(!item.field() || this.data.enemies.length > 0 || this.data.turns.length > 0) this.itemMessage = "Use the battle command menu";
          else this.selectedSupply = item;
        }
      } else if(ly >= 938 && ly <= 1050 && this.pages > 1) {
        if(lx < 380) this.page = (this.page + this.pages - 1) % this.pages;
        if(lx > 860) this.page = (this.page + 1) % this.pages;
      }
      this.invalidate();
      return true;
    }
    if(this.starsOpen || this.gearSlot >= 0) {
      if(this.btnClose.contains(lx, ly)) {
        this.starsOpen = false;
        this.gearSlot = -1;
      } else if(this.starsOpen && ly >= 145 && ly <= 230 && lx >= 820) {
        this.missingOnly = !this.missingOnly;
        this.page = 0;
      } else if(ly >= 938 && ly <= 1050 && this.pages > 1) {
        if(lx < 380) this.page = (this.page + this.pages - 1) % this.pages;
        if(lx > 860) this.page = (this.page + 1) % this.pages;
      }
      this.invalidate();
      return true;
    }
    if(this.inspected != null) {
      if(this.btnClose.contains(lx, ly)) this.inspected = null;
      else if(lx >= 36 && lx <= 1204 && ly >= 514 && ly < 789) {
        this.gearSlot = (int)((ly - 514) / 55);
        this.page = 0;
        this.pages = 1;
      }
      else if(this.nextEffects.contains(lx, ly)) this.effectsPage++;
      this.invalidate();
      return true;
    }
    if(this.settingsOpen) {
      if(this.btnClose.contains(lx, ly) || !this.modalBox.contains(lx, ly)) {
        this.settingsOpen = false;
        this.invalidate();
        return true;
      }
      final Context ctx = this.getContext();
      if(this.settingRows[0].contains(lx, ly)) DashboardPrefs.cycleTurnRoute(ctx);
      else if(this.settingRows[1].contains(lx, ly)) DashboardPrefs.toggleHideUpperBattleHud(ctx);
      else if(this.settingRows[2].contains(lx, ly)) DashboardPrefs.toggleEnemies(ctx);
      else if(this.settingRows[3].contains(lx, ly)) DashboardPrefs.toggleExploration(ctx);
      else if(this.settingRows[4].contains(lx, ly)) DashboardPrefs.togglePortraits(ctx);
      else if(this.settingRows[5].contains(lx, ly)) DashboardPrefs.toggleAutoWorldMap(ctx);
      this.invalidate();
      return true;
    }

    if(this.shortcuts.contains(lx, ly) && this.data != null && this.data.info != null) {
      this.tool = lx < 426 ? Tool.ITEMS : lx < 816 ? Tool.BESTIARY : Tool.XP;
      this.page = 0;
      this.filter = 0;
      this.invalidate();
      return true;
    }
    if(!this.showingMap && this.data != null && this.drawn == this.data) {
      for(int i = 0; i < Math.min(3, this.data.party.length); i++) {
        final Details details = this.data.party[i].details();
        if(details != null && this.cards[i].contains(lx, ly)) {
          this.inspected = details.id();
          this.effectsPage = 0;
          this.invalidate();
          return true;
        }
      }
    }
    if(this.starButton.contains(lx, ly) && this.data != null && this.data.info != null) {
      this.starsOpen = true;
      this.missingOnly = false;
      this.page = 0;
      final List<Star> stars = this.data.info.stars();
      for(int i = 0; i < stars.size(); i++) {
        if(this.data.info.location().equalsIgnoreCase(stars.get(i).area())) {
          this.page = i / 9;
          break;
        }
      }
      this.invalidate();
      return true;
    }
    if(this.showingMap && this.data != null && this.data.info != null && this.data.info.room() != null) {
      final Room room = this.data.info.room();
      if(this.floorsButton.contains(lx, ly)) {
        int index = 0;
        final int cut = this.browseCut < 0 ? room.current().cut() : this.browseCut;
        for(int i = 0; i < room.visited().size(); i++) if(room.visited().get(i).cut() == cut) index = i;
        this.browseCut = room.visited().get((index + 1) % room.visited().size()).cut();
        this.pinText = room.visited().size() == 1 ? "No other rooms explored here" : "";
        this.follow = false;
        this.invalidate();
        return true;
      }
      if(ly >= 230 && ly <= 956 && !this.atlas) {
        Hit nearest = null;
        double distance = 56;
        for(final Hit hit : this.pinHits) {
          final double d = Math.hypot(lx - hit.x(), ly - hit.y());
          if(d < distance) { distance = d; nearest = hit; }
        }
        this.pinText = "";
        if(nearest != null) {
          final Pin pin = nearest.pin();
          this.pinText = pin.label();
          if(pin.destination() >= 2) {
            this.pinText += "   /   Unexplored";
            for(final Floor floor : room.visited()) if(floor.cut() == pin.destination()) {
              this.browseCut = floor.cut();
              this.follow = false;
              this.pinText = "";
              break;
            }
          }
        }
        this.invalidate();
        return true;
      }
    }
    if(this.showingMap && this.zoom.contains(lx, ly)) {
      if(this.browseCut >= 0 && this.browseCut != this.liveCut) this.browseCut = -1;
      else this.follow = !this.follow;
      this.pinText = "";
      this.invalidate();
      return true;
    }
    if(this.showingMap && this.switchMap.contains(lx, ly)) {
      this.atlas = !this.atlas;
      this.invalidate();
      return true;
    }
    if(this.btnSettings.contains(lx, ly)) {
      this.settingsOpen = true;
      this.invalidate();
      return true;
    }
    if(this.btnMap.contains(lx, ly) && this.data != null && this.data.map != null) {
      this.browseCut = -1;
      this.pinText = "";
      this.atlas = false;
      this.showingMap = !this.showingMap;
      this.invalidate();
      return true;
    }
    return true;
  }

  @Override protected void onDraw(final Canvas canvas) {
    super.onDraw(canvas);
    final int count = this.data == null ? 0 : Math.min(3, this.data.party.length);
    final boolean hasEnemies = count > 0 && DashboardPrefs.showEnemies() && this.data.enemies.length > 0;
    final int turns = count == 0 ? 0 : this.data.turns.length;
    final boolean mapView = this.showingMap && this.data != null && this.data.map != null;

    final Member detail = this.selected();
    final boolean tools = count > 0 && this.data.info != null && !mapView && !this.settingsOpen;
    final float extra = tools ? 86 : 0;
    final float logicalH;
    if(mapView || this.settingsOpen || detail != null || this.starsOpen || this.tool != Tool.PARTY) {
      logicalH = 1080f;
    } else if(hasEnemies) {
      final int cardStep = 186;
      logicalH = extra + 114 + Math.max(1, count) * cardStep + 188 + (turns == 0 ? 12 : 196);
    } else {
      logicalH = extra + 132 + Math.max(1, count) * 232 + (turns == 0 ? 12 : 212);
    }
    final float scale = Math.min(this.getWidth() / 1240f, this.getHeight() / logicalH);
    this.drawScale = scale;
    this.drawOffsetX = (this.getWidth() - 1240f * scale) / 2f;
    this.drawOffsetY = (this.getHeight() - logicalH * scale) / 2f;

    canvas.save();
    canvas.translate(this.drawOffsetX, this.drawOffsetY);
    canvas.scale(scale, scale);

    this.starButton.setEmpty();
    this.switchMap.setEmpty();
    this.zoom.setEmpty();
    this.pinHits.clear();
    this.floorsButton.setEmpty();
    this.shortcuts.setEmpty();
    if(this.tool != Tool.PARTY) {
      if(this.tool == Tool.ITEMS) this.items(canvas);
      else if(this.tool == Tool.BESTIARY) this.bestiary(canvas);
      else this.experience(canvas);
      canvas.restore();
      this.drawn = this.data;
      return;
    }
    if(this.starsOpen || detail != null) {
      if(this.starsOpen) this.stars(canvas, this.data.info);
      else if(this.gearSlot >= 0) this.comparison(canvas, detail);
      else this.sheet(canvas, detail);
      canvas.restore();
      this.drawn = this.data;
      return;
    }

    final int headerH = hasEnemies && !mapView ? 86 : 94;
    this.header(canvas, count, headerH, mapView);

    if(mapView) {
      final Room room = this.data.info == null ? null : this.data.info.room();
      if(room != null && !this.atlas) this.room(canvas, room);
      else this.drawMapView(canvas, this.data.map, headerH + 34);
      if(room != null) {
        this.switchMap.set(930, 143, 1176, 215);
        this.button(canvas, this.atlas ? "ROOM" : "ATLAS", 930, 143, 246, 72);
      }
    } else {
      final int bodyY = 18 + headerH + 14;
      if(count == 0) {
        this.panel(canvas, 36, bodyY, 1168, 216, this.cardGrad, FRAME_LIGHT, FRAME_DARK);
        this.label(canvas, "Waiting for party data", 620, bodyY + 120, 40, WHITE, Paint.Align.CENTER, 1080);
      } else {
        final int cardH = hasEnemies ? 174 : 216;
        final int step = hasEnemies ? 186 : 232;
        for(int i = 0; i < count; i++) {
          this.cards[i].set(36, bodyY + step * i, 1204, bodyY + step * i + cardH);
          this.row(canvas, this.data.party[i], bodyY + step * i, cardH);
        }
        int nextY = bodyY + count * step;
        if(hasEnemies) {
          this.drawEnemies(canvas, this.data.enemies, nextY + 2);
          nextY += 186;
        }
        if(turns > 0) {
          this.sequence(canvas, nextY + 2, turns, hasEnemies);
        }
      }
    }

    if(this.settingsOpen) {
      this.drawSettingsModal(canvas, logicalH);
    } else if(tools) {
      final int top = (int)logicalH - 86;
      this.shortcuts.set(36, top, 1204, top + 70);
      this.button(canvas, "ITEMS", 36, top, 378, 70);
      this.button(canvas, "BESTIARY", 430, top, 380, 70);
      this.button(canvas, "XP TRACKER", 826, top, 378, 70);
    }
    canvas.restore();
    this.drawn = this.data;
  }

  private void header(final Canvas canvas, final int count, final int h, final boolean mapView) {
    final int y = 18;
    this.panel(canvas, 36, y, 1168, h, this.headerGrad, FRAME_LIGHT, FRAME_DARK);
    final Info info = this.data == null ? null : this.data.info;
    final boolean showExpl = DashboardPrefs.showExploration() && info != null;
    final boolean hasLocation = showExpl && info.location() != null && !info.location().isEmpty();

    if(hasLocation) {
      this.text(canvas, info.location(), 60, y + (h == 86 ? 41 : 45), h == 86 ? 32 : 36, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 470);
      final String sub = info.chapter() != null && !info.chapter().isEmpty() ? info.chapter() : count + " OF 3";
      this.label(canvas, sub, 60, y + h - 16, 22, MUTED, Paint.Align.LEFT, 470);
    } else {
      this.text(canvas, "Party", 60, y + h / 2 + 14, 42, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 360);
    }

    // Touch buttons on far right: [MAP/PARTY] + [⚙]
    final int btnH = h - 24;
    final int btnY = y + 12;
    this.btnSettings.set(1118, btnY, 1188, btnY + btnH);
    this.box(canvas, this.btnSettings.left, this.btnSettings.top, this.btnSettings.width(), btnH, 0x66061024);
    this.strokeBox(canvas, this.btnSettings.left, this.btnSettings.top, this.btnSettings.width(), btnH, GOLD);
    this.drawGearIcon(canvas, this.btnSettings.centerX(), this.btnSettings.centerY(), 18);

    final boolean mapAvailable = this.data != null && this.data.map != null;
    if(mapAvailable) {
      this.btnMap.set(996, btnY, 1106, btnY + btnH);
      this.box(canvas, this.btnMap.left, this.btnMap.top, this.btnMap.width(), btnH, mapView ? 0x66275885 : 0x66061024);
      this.strokeBox(canvas, this.btnMap.left, this.btnMap.top, this.btnMap.width(), btnH, mapView ? STAR_BLUE : GOLD);
      this.label(canvas, mapView ? "PARTY" : "MAP", this.btnMap.centerX(), this.btnMap.centerY() + 9, 24,
        mapView ? STAR_BLUE : GOLD_BRIGHT, Paint.Align.CENTER, 96);
    } else {
      this.btnMap.setEmpty();
    }

    if(showExpl) {
      final float rightEdge = mapAvailable ? 982f : 1104f;
      // Stardust badge
      final float sdW = 166f;
      final float sdX = rightEdge - sdW;
      this.starButton.set(sdX, btnY, sdX + sdW, btnY + btnH);
      this.box(canvas, sdX, btnY, sdW, btnH, 0x55040b18);
      this.strokeBox(canvas, sdX, btnY, sdW, btnH, GOLD);
      this.drawStardust(canvas, sdX + 26, btnY + btnH / 2f, 15);
      this.label(canvas, Math.max(0, info.stardust()) + "/50", sdX + sdW - 14, btnY + btnH / 2f + 10, 26, STAR_BLUE, Paint.Align.RIGHT, 110);

      // Gold badge
      final float gW = 246f;
      final float gX = sdX - 12 - gW;
      this.box(canvas, gX, btnY, gW, btnH, 0x55040b18);
      this.strokeBox(canvas, gX, btnY, gW, btnH, 0xff5a6d8c);
      this.drawCoin(canvas, gX + 26, btnY + btnH / 2f, 15);
      final String goldText = String.format(Locale.US, "%,d G", Math.max(0, info.gold()));
      this.label(canvas, goldText, gX + gW - 14, btnY + btnH / 2f + 10, 26, GOLD_BRIGHT, Paint.Align.RIGHT, 184);
    } else if(count == 0 || (this.data != null && this.data.preview)) {
      final String mode = count == 0 ? "CONNECTED" : "PREVIEW  /  " + count + " OF 3";
      this.label(canvas, mode, 1100, btnY + btnH / 2f + 10, 26, MUTED, Paint.Align.RIGHT, 460);
    }
  }

  private void row(final Canvas canvas, final Member member, final int y, final int h) {
    final boolean compact = h < 190;
    final boolean down = member.hp() == 0;
    final boolean showPortrait = DashboardPrefs.showPortraits();
    final int accent = down ? RED : member.dragoon() ? member.elementColor() : (member.dLevel() > 0 ? member.elementColor() : GOLD);
    final int borderTop = member.dragoon() && !down ? member.elementColor() : FRAME_LIGHT;
    final int borderBot = member.dragoon() && !down ? member.elementColor() : FRAME_DARK;
    final boolean acting = member.acting() && !down;
    this.panel(canvas, 36, y, 1168, h, acting ? this.actingGrad : member.dragoon() && !down ? this.dragoonGrad : this.cardGrad, borderTop, borderBot);
    this.box(canvas, 39, y + 3, 7, h - 6, accent);

    if(acting) {
      // A bright double edge spans the whole card, even with portraits disabled.
      this.paint.setStyle(Paint.Style.STROKE);
      this.paint.setStrokeWidth(10);
      this.paint.setColor(0xffffbd22);
      canvas.drawRect(37, y + 1, 1203, y + h - 1, this.paint);
      this.paint.setStyle(Paint.Style.FILL);
      this.strokeBox(canvas, 41, y + 5, 1158, h - 10, 0xfffff6ad);
    }

    int tx = 64;
    if(showPortrait) {
      final int pSize = compact ? 132 : 164;
      final int px = 60;
      final int py = y + (h - pSize) / 2;
      this.box(canvas, px - 3, py - 3, pSize + 6, pSize + 6, member.dragoon() && !down ? member.elementColor() : FRAME_LIGHT);
      this.box(canvas, px, py, pSize, pSize, 0xff091326);
      if(member.portrait() != null) {
        this.destination.set(px + 2, py + 2, px + pSize - 2, py + pSize - 2);
        this.paint.setColor(WHITE);
        canvas.drawBitmap(member.portrait(), null, this.destination, this.paint);
      } else {
        final String initial = member.name() != null && !member.name().isEmpty() ? member.name().substring(0, 1).toUpperCase(Locale.US) : "?";
        this.text(canvas, initial, px + pSize / 2f, py + pSize * 0.64f, compact ? 58 : 72, accent, HEADING, Paint.Align.CENTER, pSize - 16);
      }
      if(down) this.box(canvas, px + 2, py + 2, pSize - 4, pSize - 4, 0x88380a0e);
      tx = px + pSize + 22;
    }

    // Identity column
    final float nameW = 552 - tx - (acting ? 36 : 0);
    final String name = member.name();
    this.paint.setTypeface(HEADING);
    this.paint.setTextSize(compact ? 26 : 30);
    final boolean wrapped = this.paint.measureText(name) > nameW;
    if(wrapped) {
      final int fit = this.paint.breakText(name, true, nameW, null);
      final int space = name.lastIndexOf(' ', fit);
      final int split = space > 0 ? space : fit;
      this.text(canvas, name.substring(0, split), tx, y + (compact ? 38 : 48), compact ? 25 : 29, WHITE, HEADING, Paint.Align.LEFT, nameW);
      this.text(canvas, name.substring(split).trim(), tx, y + (compact ? 68 : 82), compact ? 25 : 29, WHITE, HEADING, Paint.Align.LEFT, nameW);
    } else {
      this.text(canvas, name, tx, y + (compact ? 54 : 66), compact ? 36 : 42, WHITE, HEADING, Paint.Align.LEFT, nameW);
    }

    if(acting) {
      final float end = tx + (wrapped ? nameW : Math.min(nameW, this.paint.measureText(name)));
      this.paint.setColor(0xffffda52);
      canvas.drawCircle(end + 22, y + (wrapped ? (compact ? 30 : 38) : (compact ? 42 : 52)), compact ? 10 : 12, this.paint);
    }

    final int lvY = y + (compact ? 104 : 124);
    this.label(canvas, "Lv. " + member.level(), tx, lvY, compact ? 27 : 30, MUTED, Paint.Align.LEFT, 126);
    if(member.dLevel() > 0) {
      final int bx = tx + 118;
      final int by = lvY - (compact ? 25 : 28);
      final int bh = compact ? 34 : 38;
      this.box(canvas, bx, by, 124, bh, 0x44000000 | (member.elementColor() & 0x00ffffff));
      this.strokeBox(canvas, bx, by, 124, bh, member.elementColor());
      this.label(canvas, "D'LV " + member.dLevel(), bx + 62, by + bh - 9, compact ? 23 : 25, WHITE, Paint.Align.CENTER, 114);
    }

    final String status = down ? "KO" : member.status();
    if(status != null && !status.isEmpty()) {
      final int statusColor = down ? RED : member.dragoon() ? member.elementColor() : GOLD_BRIGHT;
      this.label(canvas, status.toUpperCase(Locale.US), tx, y + (compact ? 148 : 180), compact ? 24 : 27, statusColor, Paint.Align.LEFT, 526 - tx);
    } else if(member.details() != null) {
      final Mastery move = member.details().addition();
      final String caption = move == null ? "Equipment" : move.name() + "  " + (move.complete() ? "★" : "Lv." + move.level());
      this.label(canvas, caption, tx, y + (compact ? 148 : 180), compact ? 23 : 25, GOLD, Paint.Align.LEFT, 526 - tx);
    }
    if(member.details() != null) this.label(canvas, "›", 551, y + (compact ? 148 : 180), 34, GOLD, Paint.Align.RIGHT, 24);

    // Vitals gauges
    final int g1 = y + (compact ? 48 : 58);
    final int g2 = y + (compact ? 98 : 120);
    final int g3 = y + (compact ? 148 : 182);
    final int hpColor = member.hp() <= member.maxHp() / 4 ? RED : GREEN;
    this.gauge(canvas, "HP", member.hp(), member.maxHp(), g1, hpColor, compact);
    this.gauge(canvas, "MP", member.mp(), member.maxMp(), g2, BLUE, compact);
    final int spColor = member.dragoon() ? member.elementColor() : GOLD_BRIGHT;
    this.gauge(canvas, "SP", member.sp(), member.maxSp(), g3, spColor, compact);
  }

  private void gauge(final Canvas canvas, final String name, final int value, final int max,
                     final int y, final int color, final boolean compact) {
    if(max <= 0 || value < 0) return;
    this.label(canvas, name, 576, y, compact ? 26 : 29, color, Paint.Align.LEFT, 58);
    final int bh = compact ? 18 : 20;
    this.box(canvas, 646, y - bh - 1, 314, bh, 0xff070f21);
    this.strokeBox(canvas, 646, y - bh - 1, 314, bh, 0xff3b5274);
    final float fill = 310f * Math.min(value, max) / max;
    if(fill > 0) this.box(canvas, 648, y - bh + 1, fill, bh - 4, color);
    this.label(canvas, value + " / " + max, 1176, y, compact ? 28 : 31, WHITE, Paint.Align.RIGHT, 204);
  }

  private void drawEnemies(final Canvas canvas, final Enemy[] enemies, final int y) {
    this.label(canvas, "ENEMIES", 44, y + 26, 24, RED, Paint.Align.LEFT, 240);
    this.box(canvas, 176, y + 18, 1024, 2, 0xff5e3645);
    final int count = Math.min(4, enemies.length);
    final float gap = 12f;
    final float cardW = (1168f - gap * (count - 1)) / count;
    final int cardY = y + 36;
    final int cardH = 140;

    for(int i = 0; i < count; i++) {
      final Enemy e = enemies[i];
      final float x = 36 + i * (cardW + gap);
      this.panel(canvas, x, cardY, cardW, cardH, this.enemyGrad, 0xffa86a7b, 0xff4a2534);
      final float pct = e.maxHp() > 0 ? Math.max(0f, Math.min(1f, (float)e.hp() / e.maxHp())) : 0f;
      final int hpColor = pct <= 0.25f ? RED : (pct <= 0.5f ? YELLOW : ENEMY_BLUE);

      float textX = x + 16;
      final Bitmap icon = this.icons.get(e.icon());
      if(icon != null) {
        final float isize = 54f;
        this.destination.set(x + 14, cardY + 12, x + 14 + isize, cardY + 12 + isize);
        this.paint.setColor(WHITE);
        canvas.drawBitmap(icon, null, this.destination, this.paint);
        textX = x + 14 + isize + 12;
      }

      final float nameW = x + cardW - 14 - textX;
      this.text(canvas, e.name(), textX, cardY + 38, count <= 2 ? 28 : 24, WHITE, HEADING, Paint.Align.LEFT, nameW);

      // Element & Weakness badges
      float pillX = textX;
      final float pillY = cardY + 46;
      if(e.element() != null && !e.element().isEmpty()) {
        final String el = e.element().toUpperCase(Locale.US);
        final float pw = Math.min(110f, Math.max(72f, el.length() * 14f + 16f));
        this.box(canvas, pillX, pillY, pw, 24, 0x44000000 | (e.elementColor() & 0x00ffffff));
        this.strokeBox(canvas, pillX, pillY, pw, 24, e.elementColor());
        this.label(canvas, el, pillX + pw / 2f, pillY + 18, 17, WHITE, Paint.Align.CENTER, pw - 8);
        pillX += pw + 8;
      }
      if(e.weakTo() != null && !e.weakTo().isEmpty() && pillX + 86 < x + cardW - 10) {
        final String wk = "WK " + e.weakTo().toUpperCase(Locale.US);
        final float ww = Math.min(x + cardW - 12 - pillX, Math.max(96f, wk.length() * 12.5f + 14f));
        this.box(canvas, pillX, pillY, ww, 24, 0x44000000 | (e.weakColor() & 0x00ffffff));
        this.strokeBox(canvas, pillX, pillY, ww, 24, e.weakColor());
        this.label(canvas, wk, pillX + ww / 2f, pillY + 18, 17, e.weakColor(), Paint.Align.CENTER, ww - 8);
      }

      // Enemy HP bar
      final float barX = x + 16;
      final float barW = cardW - 32;
      final float barY = cardY + 84;
      this.box(canvas, barX, barY, barW, 18, 0xff0d0810);
      this.strokeBox(canvas, barX, barY, barW, 18, 0xff6b4454);
      if(pct > 0f) this.box(canvas, barX + 2, barY + 2, (barW - 4) * pct, 14, hpColor);

      // HP numbers + status
      final String hpStr = String.format(Locale.US, "%,d / %,d", e.hp(), e.maxHp());
      this.label(canvas, hpStr, x + cardW - 16, cardY + 126, 22, WHITE, Paint.Align.RIGHT, barW * 0.65f);
      if(e.status() != null && !e.status().isEmpty()) {
        this.label(canvas, e.status().toUpperCase(Locale.US), barX, cardY + 126, 20, GOLD_BRIGHT, Paint.Align.LEFT, barW * 0.45f);
      } else {
        this.label(canvas, Math.round(pct * 100f) + "%", barX, cardY + 126, 21, MUTED, Paint.Align.LEFT, 80);
      }
    }
  }

  private void sequence(final Canvas canvas, final int y, final int count, final boolean compact) {
    this.label(canvas, "TURN ORDER", 44, y + (compact ? 28 : 36), compact ? 24 : 26, GOLD, Paint.Align.LEFT, 400);
    this.box(canvas, 224, y + (compact ? 20 : 26), 976, 2, 0xff465978);
    final float width = 1176f / Math.max(4, count);
    final int tileY = y + (compact ? 40 : 54);
    final int tileH = compact ? 132 : 136;
    for(int i = 0; i < count; i++) {
      final Turn turn = this.data.turns[i];
      final float x = 36 + i * width;
      final float tileW = width - 10;
      final int color = turn.forced() ? RED : turn.targeted() ? GOLD_BRIGHT : turn.enemy() ? RED : GREEN;
      if(turn.targeted()) this.box(canvas, x - 4, tileY - 4, tileW + 8, tileH + 8, GOLD_BRIGHT);
      this.box(canvas, x, tileY, tileW, tileH, turn.enemy() ? 0xff361e2a : 0xff112e3b);
      this.strokeBox(canvas, x, tileY, tileW, tileH, turn.targeted() ? GOLD_BRIGHT : FRAME_DARK);
      this.box(canvas, x, tileY, tileW, 5, color);
      final float center = x + tileW / 2;
      final Bitmap icon = this.icons.get(turn.icon());
      final String order = (turn.forced() ? "! " : "") + (i == 0 ? "NEXT" : Integer.toString(i + 1));
      if(icon != null) {
        final float half = Math.min(80, (width - 18) / 2);
        this.destination.set(center - half, tileY + 10, center + half, tileY + 10 + half);
        this.paint.setColor(WHITE);
        canvas.drawBitmap(icon, null, this.destination, this.paint);
      }
      this.label(canvas, order, center, tileY + (icon == null ? 36 : tileH - 12), 24, color, Paint.Align.CENTER, tileW - 10);
      if(icon == null) {
        final int ink = turn.forced() || turn.targeted() ? color : WHITE;
        final float available = tileW - 16;
        this.paint.setTextSize(28);
        final int split = turn.name().lastIndexOf(' ', this.paint.breakText(turn.name(), true, available, null));
        if(split > 0 && this.paint.measureText(turn.name()) > available) {
          this.label(canvas, turn.name().substring(0, split), center, tileY + 76, 27, ink, Paint.Align.CENTER, available);
          this.label(canvas, turn.name().substring(split + 1), center, tileY + 109, 27, ink, Paint.Align.CENTER, available);
        } else {
          this.label(canvas, turn.name(), center, tileY + 92, 29, ink, Paint.Align.CENTER, available);
        }
      }
    }
  }

  private void drawMapView(final Canvas canvas, final MapData map, final int y) {
    final int h = 1054 - y;
    this.panel(canvas, 36, y, 1168, h, this.mapGrad, FRAME_LIGHT, FRAME_DARK);

    // Map banner
    this.text(canvas, map.title, 64, y + 48, 36, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 700);
    this.label(canvas, map.subtitle, 64, y + 82, 24, MUTED, Paint.Align.LEFT, 960);
    this.box(canvas, 56, y + 98, 1128, 2, 0xff3b5274);

    // Chart area
    final float left = 110f;
    final float top = y + 148f;
    final float width = 1020f;
    final float height = h - 220f;

    // Subtle navigation grid
    this.paint.setStyle(Paint.Style.STROKE);
    this.paint.setStrokeWidth(1.5f);
    this.paint.setColor(0x286ea8dc);
    for(int gx = 0; gx <= 4; gx++) {
      final float xx = left + width * gx / 4f;
      canvas.drawLine(xx, top - 20, xx, top + height + 20, this.paint);
    }
    for(int gy = 0; gy <= 3; gy++) {
      final float yy = top + height * gy / 3f;
      canvas.drawLine(left - 24, yy, left + width + 24, yy, this.paint);
    }
    this.paint.setStyle(Paint.Style.FILL);

    // Compass rose in top-right of chart
    this.drawCompass(canvas, 1134, y + 178, 30);

    // Route lines connecting nodes sequentially
    if(map.nodes.length > 1) {
      this.paint.setStyle(Paint.Style.STROKE);
      this.paint.setStrokeWidth(map.worldMap ? 4f : 2.5f);
      this.paint.setColor(map.worldMap ? 0x88edce91 : 0x5575a4d4);
      for(int i = 0; i < map.nodes.length - 1; i++) {
        final MapNode a = map.nodes[i];
        final MapNode b = map.nodes[i + 1];
        canvas.drawLine(left + a.x() * width, top + a.y() * height,
          left + b.x() * width, top + b.y() * height, this.paint);
      }
      this.paint.setStyle(Paint.Style.FILL);
    }

    // Draw nodes and labels
    for(final MapNode node : map.nodes) {
      final float nx = left + node.x() * width;
      final float ny = top + node.y() * height;
      final int dotColor = node.current() ? GOLD_BRIGHT : (node.visited() ? STAR_BLUE : 0xff70849e);
      if(node.current()) {
        this.paint.setColor(0x44ffe39c);
        canvas.drawCircle(nx, ny, 24, this.paint);
      }
      this.paint.setColor(0xff060e1f);
      canvas.drawCircle(nx, ny, 13, this.paint);
      this.paint.setColor(dotColor);
      canvas.drawCircle(nx, ny, 9, this.paint);

      // Label backdrop + text
      final float ly = ny > top + height - 38 ? ny - 22 : ny + 34;
      this.label(canvas, node.name(), nx, ly, 23, node.current() ? GOLD_BRIGHT : WHITE, Paint.Align.CENTER, 240);
    }

    // Live player beacon on World Map
    if(map.worldMap || map.playerX >= 0f) {
      final float px = left + map.playerX * width;
      final float py = top + map.playerY * height;
      this.paint.setColor(0x555ce0b5);
      canvas.drawCircle(px, py, 26, this.paint);
      this.paint.setColor(WHITE);
      canvas.drawCircle(px, py, 11, this.paint);
      this.paint.setColor(GREEN);
      canvas.drawCircle(px, py, 7, this.paint);
    }

    // Legend footer
    final int legY = y + h - 22;
    this.paint.setColor(GREEN);
    canvas.drawCircle(68, legY - 8, 7, this.paint);
    this.label(canvas, map.worldMap ? "You" : "Current", 84, legY, 21, MUTED, Paint.Align.LEFT, 140);
    this.paint.setColor(STAR_BLUE);
    canvas.drawCircle(228, legY - 8, 7, this.paint);
    this.label(canvas, "Visited", 244, legY, 21, MUTED, Paint.Align.LEFT, 140);
    this.paint.setColor(0xff70849e);
    canvas.drawCircle(378, legY - 8, 7, this.paint);
    this.label(canvas, "Unvisited", 394, legY, 21, MUTED, Paint.Align.LEFT, 160);
    this.label(canvas, "Tap PARTY above to return", 1176, legY, 21, GOLD, Paint.Align.RIGHT, 420);
  }

  private void drawCompass(final Canvas canvas, final float cx, final float cy, final float r) {
    this.paint.setStyle(Paint.Style.STROKE);
    this.paint.setStrokeWidth(2f);
    this.paint.setColor(0x66edce91);
    canvas.drawCircle(cx, cy, r, this.paint);
    canvas.drawLine(cx, cy - r - 6, cx, cy + r + 6, this.paint);
    canvas.drawLine(cx - r - 6, cy, cx + r + 6, cy, this.paint);
    this.paint.setStyle(Paint.Style.FILL);
    this.label(canvas, "N", cx, cy - r - 10, 20, GOLD_BRIGHT, Paint.Align.CENTER, 40);
  }

  private void button(final Canvas c, final String title, final int x, final int y, final int w, final int h) {
    this.box(c, x, y, w, h, 0xff0b1b3e);
    this.strokeBox(c, x, y, w, h, GOLD);
    this.label(c, title, x + w / 2f, y + h / 2f + 10, 28, GOLD_BRIGHT, Paint.Align.CENTER, w - 18);
  }

  private void pageHeader(final Canvas c, final String title, final String back, final int count) {
    this.pages = Math.max(1, count);
    this.page = Math.min(this.page, this.pages - 1);
    this.panel(c, 36, 22, 1168, 1032, this.mapGrad, FRAME_LIGHT, FRAME_DARK);
    this.text(c, title, 74, 101, 44, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 810);
    this.btnClose.set(920, 48, 1164, 128);
    this.button(c, back, 920, 48, 244, 80);
    if(this.pages > 1) {
      this.button(c, "PREVIOUS", 72, 945, 280, 82);
      this.button(c, "NEXT", 888, 945, 280, 82);
      this.label(c, (this.page + 1) + " / " + this.pages, 620, 998, 30, MUTED, Paint.Align.CENTER, 360);
    }
  }

  private void items(final Canvas c) {
    if(this.selectedSupply != null) {
      this.pageHeader(c, this.selectedSupply.name(), "CANCEL", 1);
      this.label(c, this.selectedSupply.description(), 94, 186, 30, MUTED, Paint.Align.LEFT, 1050);
      this.label(c, "Tap a target to use one item", 94, 255, 30, GOLD, Paint.Align.LEFT, 1040);
      for(int i = 0; i < (this.selectedSupply.all() ? 1 : this.data.party.length); i++) {
        final Member m = this.data.party[i];
        final String target = this.selectedSupply.all() ? "Use on all party members" : m.name() + "     HP " + m.hp() + "/" + m.maxHp()
          + "     MP " + m.mp() + "/" + m.maxMp() + "     SP " + m.sp() + "/" + m.maxSp();
        this.button(c, target, 90, 300 + i * 180, 1060, 148);
      }
      return;
    }
    this.visibleItems.clear();
    for(final Supply item : this.data.info.supplies()) {
      if(this.filter == 1 && !item.field() || this.filter == 2 && !item.battle()
        || this.filter == 3 && !this.journal.pinned(item.id())) continue;
      this.visibleItems.add(item);
    }
    this.visibleItems.sort(java.util.Comparator.comparing(item -> !this.journal.pinned(item.id())));
    this.pageHeader(c, "Items", "PARTY", (this.visibleItems.size() + 6) / 7);
    this.label(c, this.itemMessage.isEmpty() ? "Tap box to pin  /  Tap name to use" : this.itemMessage, 860, 94, 26, MUTED, Paint.Align.RIGHT, 525);
    for(int i = 0; i < FILTERS.length; i++) {
      this.button(c, FILTERS[i], 72 + 274 * i, 150, 264, 72);
      if(i == this.filter) this.box(c, 72 + 274 * i, 216, 264, 6, GOLD);
    }
    if(this.visibleItems.isEmpty()) this.label(c, this.filter == 3 ? "Pin an item from All to see it here" : "No items in this category",
      620, 490, 34, MUTED, Paint.Align.CENTER, 1060);
    for(int i = 0; i < 7 && this.page * 7 + i < this.visibleItems.size(); i++) {
      final Supply item = this.visibleItems.get(this.page * 7 + i);
      final int y = 240 + i * 98;
      this.box(c, 72, y, 1090, 1, FRAME_DARK);
      if(this.journal.pinned(item.id())) this.drawStardust(c, 104, y + 45, 20);
      else this.strokeBox(c, 90, y + 31, 28, 28, MUTED);
      this.text(c, item.name(), 150, y + 40, 34, WHITE, HEADING, Paint.Align.LEFT, 685);
      this.label(c, item.description(), 150, y + 78, 26, MUTED, Paint.Align.LEFT, 990);
      this.label(c, item.field() ? item.battle() ? "Field / Battle" : "Field" : item.battle() ? "Battle" : "",
        1000, y + 40, 25, STAR_BLUE, Paint.Align.RIGHT, 170);
      this.label(c, "x " + item.count(), 1150, y + 40, 31, GOLD_BRIGHT, Paint.Align.RIGHT, 140);
    }
  }

  private void bestiary(final Canvas c) {
    final List<FieldJournal.Entry> entries = this.journal.catalog;
    this.pageHeader(c, "Bestiary", "PARTY", (entries.size() + 3) / 4);
    this.label(c, entries.size() + " encountered on this device", 72, 183, 29, STAR_BLUE, Paint.Align.LEFT, 1020);
    if(entries.isEmpty()) this.label(c, "Enemies appear here as you encounter them", 620, 510, 34, MUTED, Paint.Align.CENTER, 1050);
    for(int i = 0; i < 4 && this.page * 4 + i < entries.size(); i++) {
      final var entry = entries.get(this.page * 4 + i);
      final int y = 209 + 181 * i;
      this.box(c, 72, y, 1090, 1, FRAME_DARK);
      if(!entry.icon().isEmpty()) {
        this.loadIcon(entry.icon());
        final Bitmap icon = this.icons.get(entry.icon());
        if(icon != null) {
          this.destination.set(74, y + 32, 186, y + 88);
          c.drawBitmap(icon, null, this.destination, null);
        }
      }
      this.text(c, entry.name(), 210, y + 49, 36, WHITE, HEADING, Paint.Align.LEFT, 630);
      this.label(c, entry.hp() + " HP", 1150, y + 49, 32, GREEN, Paint.Align.RIGHT, 300);
      this.label(c, entry.xp() < 0 ? "Encounter again for rewards" : entry.xp() + " XP     " + entry.gold() + " G",
        76, y + 148, 27, STAR_BLUE, Paint.Align.LEFT, 420);
      if(entry.xp() >= 0) this.label(c, entry.loot().isEmpty() ? "No drops" : entry.loot(),
        1150, y + 148, 27, GOLD_BRIGHT, Paint.Align.RIGHT, 645);
      this.label(c, entry.area(), 210, y + 94, 26, MUTED, Paint.Align.LEFT, 425);
      this.label(c, (entry.element().isEmpty() ? "Neutral" : entry.element()) +
        (entry.weakness().isEmpty() ? "" : "    Weak to " + entry.weakness()), 1150, y + 94, 27, GOLD, Paint.Align.RIGHT, 505);
    }
  }

  private void experience(final Canvas c) {
    this.pageHeader(c, "Experience", "PARTY", 1);
    int y = 150;
    for(final Member m : this.data.party) {
      if(m.details() == null) continue;
      final Progress p = m.details().progress();
      this.panel(c, 68, y, 1104, 275, this.cardGrad, FRAME_LIGHT, FRAME_DARK);
      this.text(c, m.name(), 104, y + 57, 40, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 940);
      this.xpLine(c, y + 116, "Lv. " + m.level(), p.xp(), p.next(), GREEN);
      if(m.dLevel() > 0) this.xpLine(c, y + 209, "Dragoon Lv. " + m.dLevel(), p.dxp(), p.nextD(), GOLD);
      else this.label(c, "Dragoon unavailable", 104, y + 209, 30, MUTED, Paint.Align.LEFT, 900);
      y += 292;
    }
  }

  private void xpLine(final Canvas c, final int y, final String level, final int xp, final int target, final int color) {
    this.label(c, level, 104, y, 31, WHITE, Paint.Align.LEFT, 300);
    this.label(c, xp + (target > 0 ? " / " + target : "") + " XP", 735, y, 29, MUTED, Paint.Align.RIGHT, 360);
    this.label(c, target > 0 ? Math.max(0, target - xp) + " to next" : "MAX", 1136, y, 30, color, Paint.Align.RIGHT, 370);
    this.box(c, 104, y + 17, 1032, 15, BG_DARK);
    this.box(c, 104, y + 17, 1032 * (target > 0 ? Math.min(1f, xp / (float)target) : 1f), 15, color);
  }

  private void stars(final Canvas c, final Info info) {
    int found = 0;
    for(final Star star : info.stars()) if(star.found()) found++;
    final int total = info.stars().size();
    final int remaining = total - found;
    this.pageHeader(c, "Stardust", "BACK", ((this.missingOnly ? remaining : total) + 8) / 9);
    this.label(c, found + " / " + total + " found     " + remaining + " remaining", 74, 201, 31, STAR_BLUE, Paint.Align.LEFT, 680);
    this.button(c, this.missingOnly ? "SHOW ALL" : "MISSING ONLY", 838, 152, 326, 70);
    int row = -this.page * 9;
    for(final Star star : info.stars()) {
      if(this.missingOnly && star.found()) continue;
      if(row >= 9) break;
      if(row >= 0) {
        final int y = 244 + row * 76;
        if(info.location().equalsIgnoreCase(star.area())) this.box(c, 60, y, 1120, 75, 0xff21447a);
        this.box(c, 62, y, 1116, 1, 0xff41557b);
        if(star.found()) this.drawStardust(c, 98, y + 37, 19);
        else this.strokeBox(c, 84, y + 23, 28, 28, GOLD);
        this.label(c, star.area(), 144, y + 48, 29, star.found() ? MUTED : GOLD_BRIGHT, Paint.Align.LEFT, 367);
        this.label(c, star.hint(), 524, y + 48, 28, star.found() ? MUTED : WHITE, Paint.Align.LEFT, 640);
      }
      row++;
    }
    if(remaining == 0 && this.missingOnly) this.label(c, "All Stardust collected", 620, 520, 42, GOLD, Paint.Align.CENTER, 1000);
  }

  private static final String[] STATS = {"Attack", "Magic attack", "Defence", "Magic defence", "Speed"};

  private void comparison(final Canvas c, final Member member) {
    final Comparison compare = member.details().comparison();
    final boolean ready = compare != null && compare.slot() == this.gearSlot;
    this.pageHeader(c, member.name() + "   /   " + SLOTS[this.gearSlot], "BACK", ready ? compare.options().size() : 1);
    if(!ready) return;
    final Gear worn = compare.equipped();
    final Gear other = compare.options().isEmpty() ? null : compare.options().get(this.page);
    this.label(c, "EQUIPPED", 76, 202, 25, STAR_BLUE, Paint.Align.LEFT, 500);
    this.label(c, "INVENTORY", 642, 202, 25, STAR_BLUE, Paint.Align.LEFT, 500);
    for(int side = 0; side < 2; side++) {
      final Gear gear = side == 0 ? worn : other;
      final int x = 76 + 566 * side;
      this.text(c, gear == null ? "No compatible alternatives" : gear.name(), x, 265, 38, WHITE, HEADING, Paint.Align.LEFT, 518);
      if(gear != null) {
        final String desc = gear.description();
        this.paint.setTypeface(LABEL);
        this.paint.setTextSize(26);
        int split = this.paint.breakText(desc, true, 515, null);
        if(split < desc.length() && desc.lastIndexOf(' ', split) > 0) split = desc.lastIndexOf(' ', split);
        this.label(c, desc.substring(0, split), x, 320, 26, MUTED, Paint.Align.LEFT, 518);
        this.label(c, desc.substring(split).trim(), x, 357, 26, MUTED, Paint.Align.LEFT, 518);
      }
    }
    this.label(c, "BASE EQUIPMENT STATS", 76, 433, 26, GOLD, Paint.Align.LEFT, 650);
    for(int i = 0; i < STATS.length; i++) {
      final int y = 512 + 86 * i;
      this.box(c, 76, y - 54, 1088, 1, 0xff41557b);
      this.label(c, STATS[i], 76, y, 33, MUTED, Paint.Align.LEFT, 360);
      final int value = worn.stats().get(i);
      this.label(c, String.valueOf(value), 550, y, 34, WHITE, Paint.Align.RIGHT, 154);
      if(other != null) {
        final int next = other.stats().get(i);
        final int delta = next - value;
        this.label(c, String.valueOf(next), 830, y, 34, WHITE, Paint.Align.RIGHT, 160);
        this.label(c, (delta > 0 ? "+" : "") + delta, 1154, y, 34, delta > 0 ? GREEN : delta < 0 ? RED : MUTED, Paint.Align.RIGHT, 220);
      }
    }
  }

  private void room(final Canvas c, final Room room) {
    this.panel(c, 36, 128, 1168, 926, this.mapGrad, FRAME_LIGHT, FRAME_DARK);
    if(this.liveCut != room.current().cut()) {
      this.liveCut = room.current().cut();
      this.browseCut = -1;
      this.pinText = "";
    }
    Floor floor = room.current();
    for(final Floor candidate : room.visited()) if(candidate.cut() == this.browseCut) floor = candidate;
    final boolean live = floor.cut() == this.liveCut;
    this.text(c, "Room " + floor.cut() + (live ? "" : " (visited)"), 66, 191, 32, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 320);
    this.floorsButton.set(396, 143, 646, 215);
    this.button(c, "ROOMS  " + room.visited().size(), 396, 143, 250, 72);
    this.zoom.set(664, 143, 910, 215);
    this.button(c, !live ? "CURRENT" : this.follow ? "FIT ROOM" : "ZOOM IN", 664, 143, 246, 72);
    final Point origin = live ? room.player() : floor.tiles().get(0).vertices().get(0);
    float minX = origin.x(), maxX = minX, minZ = origin.z(), maxZ = minZ;
    for(final Pin pin : floor.pins()) {
      minX = Math.min(minX, pin.pos().x()); maxX = Math.max(maxX, pin.pos().x());
      minZ = Math.min(minZ, pin.pos().z()); maxZ = Math.max(maxZ, pin.pos().z());
    }
    for(final Tile tile : floor.tiles()) {
      for(final Point p : tile.vertices()) {
        minX = Math.min(minX, p.x());
        maxX = Math.max(maxX, p.x());
        minZ = Math.min(minZ, p.z());
        maxZ = Math.max(maxZ, p.z());
      }
    }
    final float scale = (this.follow ? 3f : 1f) * Math.min(1030 / Math.max(1, maxX - minX), 656 / Math.max(1, maxZ - minZ));
    final float ox = 620 - (this.follow ? room.player().x() : (minX + maxX) / 2) * scale;
    final float oy = 593 - (this.follow ? room.player().z() : (minZ + maxZ) / 2) * scale;
    c.save();
    c.clipRect(56, 230, 1184, 956);
    final Path path = new Path();
    for(final Tile tile : floor.tiles()) {
      path.rewind();
      for(final Point p : tile.vertices()) {
        if(p == tile.vertices().get(0)) path.moveTo(ox + p.x() * scale, oy + p.z() * scale);
        else path.lineTo(ox + p.x() * scale, oy + p.z() * scale);
      }
      path.close();
      this.paint.setStyle(Paint.Style.FILL);
      this.paint.setColor((tile.flags() & 8) != 0 ? 0xff753944 : (tile.flags() & 16) != 0 ? GOLD : (tile.flags() & 32) != 0 ? GREEN : 0xff41669a);
      c.drawPath(path, this.paint);
      this.paint.setStyle(Paint.Style.STROKE);
      this.paint.setStrokeWidth(2);
      this.paint.setColor(0xff91aed0);
      c.drawPath(path, this.paint);
    }
    this.paint.setStyle(Paint.Style.FILL);
    for(final Pin pin : floor.pins()) {
      final float x = ox + pin.pos().x() * scale, y = oy + pin.pos().z() * scale;
      if(x < 56 || x > 1184 || y < 230 || y > 956) continue;
      this.pinHits.add(new Hit(x, y, pin));
      final String icon = switch(pin.label()) {
        case "Save point" -> "S";
        case "Treasure" -> "T";
        case "Blocked" -> "X";
        case "Shop / Inn" -> "$";
        default -> ">";
      };
      final int colour = switch(icon) {
        case "S" -> STAR_BLUE;
        case "T" -> GOLD_BRIGHT;
        case "X" -> RED;
        default -> GREEN;
      };
      this.paint.setColor(BG_DARK);
      c.drawCircle(x, y, 27, this.paint);
      this.paint.setColor(colour);
      c.drawCircle(x, y, 23, this.paint);
      this.text(c, icon, x, y + 11, 30, BG_DARK, HEADING, Paint.Align.CENTER, 40);
    }
    if(live) {
      final float x = ox + room.player().x() * scale, y = oy + room.player().z() * scale;
      this.paint.setColor(BG_DARK);
      c.drawCircle(x, y, 16, this.paint);
      this.paint.setColor(WHITE);
      c.drawCircle(x, y, 11, this.paint);
    }
    c.restore();
    this.label(c, this.pinText.isEmpty() ? "S  Save point      T  Treasure      >  Exit      X  Blocked      $  Shop / Inn" : this.pinText,
      620, 1008, 28, GOLD_BRIGHT, Paint.Align.CENTER, 1100);
  }

  private void sheet(final Canvas canvas, final Member m) {
    final Details details = m.details();
    this.panel(canvas, 36, 22, 1168, 154, this.headerGrad, FRAME_LIGHT, FRAME_DARK);
    final boolean showPortrait = m.portrait() != null && DashboardPrefs.showPortraits();
    if(showPortrait) {
      this.destination.set(54, 36, 180, 162);
      canvas.drawBitmap(m.portrait(), null, this.destination, null);
    }
    final int left = showPortrait ? 208 : 74;
    this.text(canvas, m.name(), left, 89, 48, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 740);
    this.label(canvas, "Lv. " + m.level() + "     HP  " + m.hp() + " / " + m.maxHp() + "     MP  " + m.mp() + " / " + m.maxMp(),
      left, 139, 30, WHITE, Paint.Align.LEFT, 750);
    this.btnClose.set(976, 53, 1176, 145);
    this.strokeBox(canvas, 976, 53, 200, 92, GOLD);
    this.label(canvas, "‹  PARTY", 1076, 110, 30, WHITE, Paint.Align.CENTER, 176);

    this.panel(canvas, 36, 192, 1168, 240, this.cardGrad, FRAME_LIGHT, FRAME_DARK);
    this.label(canvas, "ADDITION", 72, 241, 26, STAR_BLUE, Paint.Align.LEFT, 320);
    final Mastery move = details.addition();
    if(move == null) {
      this.label(canvas, "No Addition equipped", 72, 323, 36, MUTED, Paint.Align.LEFT, 900);
    } else {
      this.text(canvas, move.name(), 72, 303, 42, WHITE, HEADING, Paint.Align.LEFT, 694);
      this.label(canvas, (move.complete() ? "MASTERED     " : "") + "Lv. " + move.level() + " / " + move.max(),
        1164, 297, 31, GOLD_BRIGHT, Paint.Align.RIGHT, 390);
      this.box(canvas, 74, 329, 1090, 15, 0xff050d20);
      final float progress = move.complete() ? 1f : Math.min(1f, Math.max(0, move.xp()) / (float)Math.max(1, move.target()));
      this.box(canvas, 74, 329, 1090 * progress, 15, GOLD);
      this.label(canvas, move.hits() + " hits     " + move.sp() + " SP     " + move.damage() + "% damage",
        72, 395, 29, WHITE, Paint.Align.LEFT, 620);
      this.label(canvas, move.xp() + (move.target() > 0 ? " / " + move.target() : "") + " XP",
        1164, 395, 30, GOLD_BRIGHT, Paint.Align.RIGHT, 440);
    }

    this.panel(canvas, 36, 448, 1168, 360, this.cardGrad, FRAME_LIGHT, FRAME_DARK);
    this.label(canvas, "EQUIPMENT", 72, 497, 26, STAR_BLUE, Paint.Align.LEFT, 500);
    for(int i = 0; i < SLOTS.length; i++) {
      final int y = 552 + 55 * i;
      this.box(canvas, 72, y - 38, 1092, 1, 0xff41557b);
      this.label(canvas, SLOTS[i], 72, y, 30, MUTED, Paint.Align.LEFT, 290);
      this.text(canvas, details.gear().get(i), 1118, y, 33, WHITE, HEADING, Paint.Align.RIGHT, 730);
      this.label(canvas, "\u203a", 1162, y, 35, GOLD, Paint.Align.RIGHT, 32);
    }

    this.panel(canvas, 36, 824, 1168, 232, this.cardGrad, FRAME_LIGHT, FRAME_DARK);
    this.label(canvas, "STATUS EFFECTS", 72, 875, 26, STAR_BLUE, Paint.Align.LEFT, 500);
    final List<String> effects = details.effects();
    final int pages = Math.max(1, (effects.size() + 5) / 6);
    this.effectsPage %= pages;
    this.nextEffects.setEmpty();
    if(pages > 1) {
      this.nextEffects.set(896, 832, 1188, 898);
      this.label(canvas, "NEXT   " + (this.effectsPage + 1) + " / " + pages + "  ›", 1164, 876, 28, GOLD, Paint.Align.RIGHT, 250);
    }
    if(effects.isEmpty() || m.hp() == 0) {
      this.label(canvas, m.hp() == 0 ? "Knocked out" : "No active effects", 72, 953, 34, m.hp() == 0 ? RED : MUTED, Paint.Align.LEFT, 900);
    } else {
      for(int i = 0; i < 6 && i + this.effectsPage * 6 < effects.size(); i++) {
        this.label(canvas, effects.get(i + this.effectsPage * 6), 72 + (i % 2) * 560, 927 + i / 2 * 50, 30, GOLD_BRIGHT, Paint.Align.LEFT, 530);
      }
    }
  }

  private void drawSettingsModal(final Canvas canvas, final float logicalH) {
    this.box(canvas, 0, 0, 1240, logicalH, 0xaa030712);
    final float mw = 860f;
    final float mh = 760f;
    final float mx = (1240f - mw) / 2f;
    final float my = (logicalH - mh) / 2f;
    this.modalBox.set(mx, my, mx + mw, my + mh);
    this.panel(canvas, mx, my, mw, mh, this.modalGrad, GOLD_BRIGHT, FRAME_DARK);

    this.text(canvas, "Dashboard Settings", mx + 36, my + 60, 40, GOLD_BRIGHT, HEADING, Paint.Align.LEFT, 580);
    this.btnClose.set(mx + mw - 146, my + 20, mx + mw - 26, my + 74);
    this.box(canvas, this.btnClose.left, this.btnClose.top, this.btnClose.width(), this.btnClose.height(), 0x66061024);
    this.strokeBox(canvas, this.btnClose.left, this.btnClose.top, this.btnClose.width(), this.btnClose.height(), GOLD);
    this.label(canvas, "CLOSE", this.btnClose.centerX(), this.btnClose.centerY() + 9, 24, WHITE, Paint.Align.CENTER, 108);
    this.box(canvas, mx + 28, my + 90, mw - 56, 2, 0xff5a6d8c);

    final String[] titles = {
      "Turn Order Display",
      "Upper Battle Status Bar",
      "Battle Enemy Info Panel",
      "Exploration Header (Gold / Stardust)",
      "Character Portraits",
      "Auto-Switch to World Map"
    };
    final String[] values = {
      DashboardPrefs.turnRouteLabel(),
      DashboardPrefs.hideUpperBattleHud() ? "HIDDEN" : "VISIBLE",
      DashboardPrefs.showEnemies() ? "ON" : "OFF",
      DashboardPrefs.showExploration() ? "ON" : "OFF",
      DashboardPrefs.showPortraits() ? "ON" : "OFF",
      DashboardPrefs.autoWorldMap() ? "ON" : "OFF"
    };
    final boolean[] active = {
      DashboardPrefs.turnRoute() != DashboardPrefs.TURN_UPPER,
      DashboardPrefs.hideUpperBattleHud(),
      DashboardPrefs.showEnemies(),
      DashboardPrefs.showExploration(),
      DashboardPrefs.showPortraits(),
      DashboardPrefs.autoWorldMap()
    };

    for(int i = 0; i < titles.length; i++) {
      final float ry = my + 114 + i * 96;
      this.settingRows[i].set(mx + 32, ry, mx + mw - 32, ry + 80);
      this.box(canvas, this.settingRows[i].left, ry, this.settingRows[i].width(), 80, 0x55061024);
      this.strokeBox(canvas, this.settingRows[i].left, ry, this.settingRows[i].width(), 80, 0xff4d6488);
      this.label(canvas, titles[i], mx + 58, ry + 50, 29, WHITE, Paint.Align.LEFT, 520);

      final float vx = mx + mw - 246;
      final int pillColor = active[i] ? GREEN : MUTED;
      this.box(canvas, vx, ry + 16, 194, 48, active[i] ? 0x335ce0b5 : 0x33607080);
      this.strokeBox(canvas, vx, ry + 16, 194, 48, pillColor);
      this.label(canvas, values[i], vx + 97, ry + 49, 24, active[i] ? WHITE : MUTED, Paint.Align.CENTER, 182);
    }
    this.label(canvas, "Changes apply immediately and are saved automatically", mx + mw / 2f, my + mh - 24, 22, MUTED, Paint.Align.CENTER, mw - 60);
  }

  private void drawGearIcon(final Canvas canvas, final float cx, final float cy, final float r) {
    this.paint.setStyle(Paint.Style.STROKE);
    this.paint.setStrokeWidth(4.5f);
    this.paint.setColor(GOLD_BRIGHT);
    canvas.drawCircle(cx, cy, r * 0.56f, this.paint);
    for(int i = 0; i < 8; i++) {
      final double a = i * Math.PI / 4.0;
      final float x1 = cx + (float)Math.cos(a) * (r * 0.68f);
      final float y1 = cy + (float)Math.sin(a) * (r * 0.68f);
      final float x2 = cx + (float)Math.cos(a) * r;
      final float y2 = cy + (float)Math.sin(a) * r;
      canvas.drawLine(x1, y1, x2, y2, this.paint);
    }
    this.paint.setStyle(Paint.Style.FILL);
  }

  private void panel(final Canvas canvas, final float x, final float y, final float w, final float h,
                     final Shader fill, final int topBevel, final int bottomBevel) {
    this.box(canvas, x - 2, y - 2, w + 4, h + 4, 0xff030712);
    canvas.save();
    canvas.translate(x, y);
    this.fillPaint.setShader(fill);
    canvas.drawRect(0, 0, w, h, this.fillPaint);
    this.fillPaint.setShader(null);
    canvas.restore();
    this.box(canvas, x, y, w, 3, topBevel);
    this.box(canvas, x, y, 3, h, topBevel);
    this.box(canvas, x, y + h - 3, w, 3, bottomBevel);
    this.box(canvas, x + w - 3, y, 3, h, bottomBevel);
    this.strokeBox(canvas, x + 3, y + 3, w - 6, h - 6, FRAME_INNER);
  }

  private void drawCoin(final Canvas canvas, final float cx, final float cy, final float r) {
    this.paint.setStyle(Paint.Style.FILL);
    this.paint.setColor(0xffb5862e);
    canvas.drawCircle(cx, cy, r, this.paint);
    this.paint.setColor(GOLD_BRIGHT);
    canvas.drawCircle(cx, cy, r - 3, this.paint);
    this.paint.setColor(0xffc99838);
    canvas.drawCircle(cx, cy, r - 6, this.paint);
    this.paint.setColor(0xfffff2c6);
    canvas.drawCircle(cx - 3.5f, cy - 3.5f, 2.8f, this.paint);
  }

  private void drawStardust(final Canvas canvas, final float cx, final float cy, final float r) {
    this.starPath.reset();
    final float inner = r * 0.34f;
    this.starPath.moveTo(cx, cy - r);
    this.starPath.lineTo(cx + inner, cy - inner);
    this.starPath.lineTo(cx + r, cy);
    this.starPath.lineTo(cx + inner, cy + inner);
    this.starPath.lineTo(cx, cy + r);
    this.starPath.lineTo(cx - inner, cy + inner);
    this.starPath.lineTo(cx - r, cy);
    this.starPath.lineTo(cx - inner, cy - inner);
    this.starPath.close();
    this.paint.setStyle(Paint.Style.FILL);
    this.paint.setColor(0x5575c8ff);
    canvas.drawCircle(cx, cy, r * 0.85f, this.paint);
    this.paint.setColor(STAR_BLUE);
    canvas.drawPath(this.starPath, this.paint);
    this.paint.setColor(WHITE);
    canvas.drawCircle(cx, cy, r * 0.24f, this.paint);
  }

  private void box(final Canvas canvas, final float x, final float y, final float width, final float height, final int color) {
    this.paint.setStyle(Paint.Style.FILL);
    this.paint.setColor(color);
    canvas.drawRect(x, y, x + width, y + height, this.paint);
  }

  private void strokeBox(final Canvas canvas, final float x, final float y, final float width, final float height, final int color) {
    this.paint.setStyle(Paint.Style.STROKE);
    this.paint.setStrokeWidth(2);
    this.paint.setColor(color);
    canvas.drawRect(x + 1, y + 1, x + width - 1, y + height - 1, this.paint);
    this.paint.setStyle(Paint.Style.FILL);
  }

  private void label(final Canvas canvas, final String value, final float x, final float y, final int size,
                     final int color, final Paint.Align align, final float width) {
    this.text(canvas, value, x, y, size, color, LABEL, align, width);
  }

  private void text(final Canvas canvas, final String value, final float x, final float y, final int size,
                    final int color, final Typeface face, final Paint.Align align, final float width) {
    this.paint.setStyle(Paint.Style.FILL);
    this.paint.setTypeface(face);
    this.paint.setTextAlign(align);
    this.paint.setColor(color);
    this.paint.setTextSize(size);
    final float measured = this.paint.measureText(value);
    if(measured > width) this.paint.setTextSize(Math.max(17f, size * width / measured));
    canvas.drawText(TextUtils.ellipsize(value, this.paint, width, TextUtils.TruncateAt.END).toString(), x, y, this.paint);
  }
}
