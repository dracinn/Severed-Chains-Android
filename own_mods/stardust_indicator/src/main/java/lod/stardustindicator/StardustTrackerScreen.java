package lod.stardustindicator;

import legend.core.gte.MV;
import legend.core.lang.RawText;
import legend.core.platform.input.InputAction;
import legend.game.inventory.ItemIcon;
import legend.game.inventory.InventoryEntry;
import legend.game.inventory.screens.InputPropagation;
import legend.game.inventory.screens.MenuScreen;
import legend.game.inventory.screens.controls.Background;
import legend.game.inventory.screens.controls.Glyph;
import legend.game.inventory.screens.controls.ItemList;
import legend.game.inventory.screens.controls.Label;
import legend.game.inventory.screens.controls.ListBox;
import legend.game.textures.TextureAtlasIcon;
import legend.game.types.MenuEntryStruct04;
import org.legendofdragoon.modloader.registries.RegistryId;

import javax.annotation.Nullable;

import static legend.core.GameEngine.getTextureAtlas;
import static legend.game.FullScreenEffects.startFadeEffect;
import static legend.game.Menus.deallocateRenderables;
import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;
import static legend.game.modding.coremod.CoreMod.INPUT_ACTION_MENU_BACK;
import static legend.game.modding.coremod.CoreMod.INPUT_ACTION_MENU_LEFT;
import static legend.game.modding.coremod.CoreMod.INPUT_ACTION_MENU_RIGHT;
import static legend.game.sound.Audio.playMenuSound;

/** Scrollable checklist of the 50 stardust, in the Goods screen's two-column list style. */
public class StardustTrackerScreen extends MenuScreen {
  // Canonical stardust order: "Location|Location detail" pairs.
  private static final String[] ENTRIES = {
    "Seles|Headstone in the\ncemetery",
    "Bale|Well in Slambert\nPlaza",
    "Bale|Spears in the\nweapon shop",
    "Bale|Forge, castle\nfirst floor",
    "Bale|Castle 3F, upper-\nleft room",
    "Bale|Underground wine\nstash",
    "Bale|Lavitz's house\nkitchen",
    "Hoax|Fireplace, upper-\nleft house",
    "Hoax|Kaiser's HQ,\nlower-left",
    "Marshland|Seventh Fort\nfireplace",
    "Lohan|Bookstore\nfurnace",
    "Lohan|Armor in Dabas'\nshop",
    "Lohan|Basket outside\nthe Arena",
    "Lohan|Jar by the town\nentrance",
    "Kazas|Barrels, first\nhouse left",
    "Kazas|Up the ladder,\nfirst right",
    "Kazas|Weapon shop,\nleft of counter",
    "Kazas|Slums house\nbookcase",
    "Kazas|Slums shop, bottom-\nleft barrel",
    "Kazas|Slums shop, stairs\nbarrel",
    "Fletz|Crates outside\nthe bar",
    "Fletz|Roof between\nthe bridges",
    "Fletz|Weapons in the\nweapon shop",
    "Fletz|Gems in the\njewelry shop",
    "Fletz|Telescope in the\nitem shop",
    "Donau|Pool left of\nthe entrance",
    "Donau|Sink in the\nmayor's house",
    "Twin Castle|Statue by first\nsave point",
    "Twin Castle|Right-hand\ntower base",
    "Gigantos|Candle in the\nthrone room",
    "Queen Fury|Furnace room\nwheelbarrow",
    "Queen Fury|Pipe in sleeping\nquarters hall",
    "Lidiera|Mayor's house,\ntop right",
    "Fueno|Painting in the\nclinic",
    "Fueno|Barrels in the\nhotel",
    "Furni|Barrels, first\nhouse right",
    "Furni|Teo's basement\nmetal bowl",
    "Neet|Lamp post right\nof the entrance",
    "Wingly Forest|Guaraha's\nroom, top right",
    "Wingly Forest|Pillar below\nthe healing room",
    "Deningrad|Right tarp at\nthe shops",
    "Deningrad|Left tarp at\nthe shops",
    "Deningrad|Hotel 2F rope\npulley",
    "Deningrad|Rubble to\nShana's room",
    "Deningrad|Rubble to the\nsignet room",
    "Vellweb|Dragoon tower\naltar",
    "Ulara|Bed of roses",
    "Ulara|Pots in the\nweapon shop",
    "Ulara|Biting plants\npond by Miata",
    "Rouge|Pot past\nMartel's room",
  };

  private static final int FLAG_BASE = 0x1c3;

  /**
   * scriptFlags2 index (FLAG_BASE + n) for each entry above. The game's flag
   * order is not the canonical location order — mapped from each stardust's
   * touched-object table entry in its DRGN2x submap script (rooms identified
   * via NEWROOT.RDT + the community DRGN file-mapping sheets).
   */
  private static final int[] FLAG_INDEX = {
    0x00, 0x01, 0x04, 0x05, 0x06, 0x02, 0x03, 0x07, 0x08, 0x09, // Seles - Marshland
    0x0a, 0x0b, 0x0d, 0x0c,                                     // Lohan
    0x0e, 0x0f, 0x10, 0x11, 0x12, 0x13,                         // Kazas
    0x17, 0x14, 0x18, 0x16, 0x15,                               // Fletz
    0x1b, 0x1c, 0x19, 0x1a,                                     // Donau, Twin Castle
    0x1d, 0x1f, 0x1e,                                           // Gigantos, Queen Fury
    0x20, 0x21, 0x22,                                           // Lidiera, Fueno
    0x23, 0x24,                                                 // Furni
    0x2a, 0x2b, 0x2c,                                           // Neet, Wingly Forest
    0x25, 0x26, 0x27, 0x28, 0x29,                               // Deningrad
    0x2d,                                                       // Vellweb
    0x2f, 0x30, 0x2e,                                           // Ulara
    0x31,                                                       // Rouge
  };

  private final Runnable unload;
  private final ItemList<StardustEntry> leftList;
  private final ItemList<StardustEntry> rightList;
  private final Label description = new Label(RawText.BLANK);

  private final MV mv = new MV();
  private TextureAtlasIcon sparkle;

  private static final class StardustEntry implements InventoryEntry<StardustEntry> {
    private final int flag;
    private final String name;
    private final String hint;
    private final boolean found;

    private StardustEntry(final int flag, final String name, final String hint, final boolean found) {
      this.flag = flag;
      this.name = name;
      this.hint = hint;
      this.found = found;
    }

    private String name() {
      return this.name;
    }

    private String hint() {
      return this.hint;
    }

    private boolean found() {
      return this.found;
    }

    @Override
    public RegistryId getRegistryId() {
      return StardustIndicatorMod.SPARKLE_ICON_ID;
    }

    @Override
    public ItemIcon getIcon() {
      return null;
    }

    @Override
    public String getNameTranslationKey() {
      return "stardustindicator.stardust_tracker.name";
    }

    @Override
    public String getDescriptionTranslationKey() {
      return "stardustindicator.stardust_tracker.description";
    }

    @Override
    public int getSize() {
      return 1;
    }

    @Override
    public int getMaxSize() {
      return 1;
    }

    @Override
    public boolean isEmpty() {
      return false;
    }
  }

  public StardustTrackerScreen(final Runnable unload) {
    deallocateRenderables(0xff);
    startFadeEffect(2, 10);

    this.unload = unload;

    final ListBox.Highlight<MenuEntryStruct04<StardustEntry>> description = item -> this.description.setText(item == null ? RawText.BLANK : new RawText(item.item_00.hint()));

    this.leftList = new ItemList<>(entry -> entry.item_00.name(), null, this::renderIcon, null, null, null);
    this.leftList.setPos(8, 15);
    this.leftList.setTitle(new RawText("Stardust Tracker"));

    this.rightList = new ItemList<>(entry -> entry.item_00.name(), null, this::renderIcon, null, null, null);
    this.rightList.setPos(188, 15);

    this.leftList.onHoverIn(() -> this.setFocus(this.leftList));
    this.leftList.onGotFocus(() -> {
      this.leftList.showHighlight();
      this.rightList.hideHighlight();
      this.description.show();
      description.highlight(this.leftList.getSelectedItem());
    });
    this.leftList.onInputActionPressed((action, repeat) -> {
      if(action == INPUT_ACTION_MENU_RIGHT.get()) {
        playMenuSound(1);
        this.setFocus(this.rightList);
        this.rightList.select(this.leftList.getSelectedIndex());
        return InputPropagation.HANDLED;
      }

      return InputPropagation.PROPAGATE;
    });
    this.leftList.onHighlight(description);

    this.rightList.onHoverIn(() -> this.setFocus(this.rightList));
    this.rightList.onGotFocus(() -> {
      this.leftList.hideHighlight();
      this.rightList.showHighlight();
      description.highlight(this.rightList.getSelectedItem());
    });
    this.rightList.onInputActionPressed((action, repeat) -> {
      if(action == INPUT_ACTION_MENU_LEFT.get()) {
        playMenuSound(1);
        this.setFocus(this.leftList);
        this.leftList.select(this.rightList.getSelectedIndex());
        return InputPropagation.HANDLED;
      }

      return InputPropagation.PROPAGATE;
    });
    this.rightList.onHighlight(description);

    this.addControl(new Background());
    this.addControl(Glyph.glyph(91)).setPos(194, 173); // Description pane

    this.description.setPos(194, 178);

    addControl(this.leftList);
    addControl(this.rightList);
    addControl(this.description);

    this.setFocus(this.leftList);

    int count = 0;
    for(int i = 0; i < ENTRIES.length; i++) {
      final String[] parts = ENTRIES[i].split("\\|", 2);
      final int flag = FLAG_BASE + FLAG_INDEX[i];
      final boolean found = gameState_800babc8.scriptFlags2_bc.get(flag);
      if(found) {
        count++;
      }

      final MenuEntryStruct04<StardustEntry> item = new MenuEntryStruct04<>(new StardustEntry(flag, (i + 1) + ". " + parts[0], parts[1], found));

      if(i % 2 == 0) {
        this.leftList.add(item);
      } else {
        this.rightList.add(item);
      }
    }

    this.rightList.setTitle(new RawText(count + " / " + ENTRIES.length));

    description.highlight(this.leftList.getSelectedItem());
  }

  /** Sparkle icon in the row's icon slot for found stardust; empty for missing. */
  private void renderIcon(final MenuEntryStruct04<StardustEntry> entry, final int x, final int y, final int flags) {
    if(!entry.item_00.found()) {
      return;
    }

    if(this.sparkle == null) {
      this.sparkle = getTextureAtlas().getIcon(StardustIndicatorMod.SPARKLE_ICON_ID);
    }

    if(this.sparkle == null) {
      return;
    }

    this.mv.transfer.set(x - 6.0f, y - 1.0f, 35.0f);
    this.mv.scaling(12.0f, 12.0f, 1.0f);
    this.sparkle.render(this.mv);
  }

  private void menuEscape() {
    playMenuSound(3);
    this.unload.run();
  }

  @Override
  public InputPropagation inputActionPressed(final InputAction action, final boolean repeat) {
    if(super.inputActionPressed(action, repeat) == InputPropagation.HANDLED) {
      return InputPropagation.HANDLED;
    }

    if(action == INPUT_ACTION_MENU_BACK.get() && !repeat) {
      this.menuEscape();
      return InputPropagation.HANDLED;
    }

    return InputPropagation.PROPAGATE;
  }

  @Override
  protected void render() {

  }
}
