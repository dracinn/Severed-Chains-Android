package legend.game.android;

import legend.game.SItem;
import legend.game.inventory.Item;
import legend.game.inventory.UseItemResponse;
import legend.game.modding.events.inventory.RepeatItemReturnEvent;
import legend.game.submap.SMap;
import legend.game.wmap.WMap;
import legend.lodmod.LodMod;
import legend.lodmod.items.RecoverHpItem;
import legend.lodmod.items.RecoverMpItem;
import legend.lodmod.items.RecoverSpItem;

import static legend.core.GameEngine.EVENTS;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.EngineStates.engineStateOnceLoaded_8004dd24;
import static legend.game.Scus94491BpeSegment_800b.characterIndices_800bdbb8;
import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;

/** Runs once on the game thread. Re-resolve the stack and targets after the touch. */
final class FieldUse {
  private FieldUse() {}

  static String apply(final PartyFeed.Use request) {
    final var state = gameState_800babc8;
    final boolean exploring = currentEngineState_8004dd04 instanceof SMap field
      && field.smapLoadingStage_800cb430 == legend.game.submap.SubmapState.RENDER_SUBMAP_12 && !state.indicatorsDisabled_4e3
      || currentEngineState_8004dd04 instanceof WMap map && map.wmapState_800bb10c == legend.game.wmap.WmapState.PLAY;
    if(!exploring || engineStateOnceLoaded_8004dd24 != null) return "Use items during exploration";
    final var bag = state.items_2e9;
    for(int slot = 0; slot < bag.getSize(); slot++) {
      final var stack = bag.get(slot);
      if(stack.isEmpty() || !stack.getRegistryId().toString().equals(request.item())) continue;
      SItem.cacheCharacterSlots();
      if(!stack.canBeUsed(Item.UsageLocation.MENU) || !stack.canBeUsedNow(Item.UsageLocation.MENU)) return "Cannot use this item now";
      final boolean all = stack.canTarget(Item.TargetType.ALL);
      if(all != request.target().isEmpty()) return "Target changed";
      boolean used = false;
      for(int i = 0; i < characterIndices_800bdbb8.size(); i++) {
        final int id = characterIndices_800bdbb8.getInt(i);
        final var character = state.charData_32c.get(id);
        if(!all && (!state.charIds_88.contains(id) || !character.template.getRegistryId().toString().equals(request.target()))) continue;
        final Item item = stack.getItem();
        if(item instanceof RecoverHpItem && character.stats.getStat(LodMod.HP_STAT.get()).isFull()) continue;
        if(item instanceof RecoverMpItem && (!character.canUseSpells() || character.stats.getStat(LodMod.MP_STAT.get()).isFull())) continue;
        if(item instanceof RecoverSpItem && (!character.hasDragoon() || character.stats.getStat(LodMod.SP_STAT.get()).isFull())) continue;
        final UseItemResponse response = new UseItemResponse();
        stack.useInMenu(response, id);
        used |= response.success;
        if(!all) break;
      }
      if(!used) return "No effect";
      final var event = EVENTS.postEvent(new RepeatItemReturnEvent(stack, stack.isRepeat()));
      if(!event.returnItem) SItem.takeItemFromSlot(slot, 1);
      return "Item used";
    }
    return "Item no longer available";
  }
}
