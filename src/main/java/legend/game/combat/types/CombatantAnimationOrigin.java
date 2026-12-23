package legend.game.combat.types;

/**
 * Authoritative origin metadata for a loaded battle animation slot on a combatant.
 * Populated from the game's own animation-loading events so the development bridge
 * never infers Addition identity from decoded keyframe fingerprints alone.
 */
public record CombatantAnimationOrigin(
  String kind,
  String additionId,
  String additionName,
  int drgnGroup,
  int nativeSlot
) {
  public static CombatantAnimationOrigin standard(final int nativeSlot) {
    return new CombatantAnimationOrigin("standard", "", "", -1, nativeSlot);
  }

  public static CombatantAnimationOrigin addition(final String additionId, final String additionName, final int drgnGroup, final int nativeSlot) {
    return new CombatantAnimationOrigin(
      "addition",
      additionId == null ? "" : additionId,
      additionName == null ? "" : additionName,
      drgnGroup,
      nativeSlot
    );
  }

  public CombatantAnimationOrigin withSlot(final int slot) {
    return new CombatantAnimationOrigin(this.kind, this.additionId, this.additionName, this.drgnGroup, slot);
  }

  public String displayName() {
    if("addition".equals(this.kind)) {
      final String base = !this.additionName.isBlank() ? this.additionName : this.additionId;
      if(base.isBlank()) {
        return "";
      }
      return this.nativeSlot >= 0 ? base + " (slot " + this.nativeSlot + ")" : base;
    }
    if("standard".equals(this.kind) && this.nativeSlot >= 0) {
      return switch(this.nativeSlot) {
        case 0 -> "Idle / Ready Stance (slot 0)";
        case 1 -> "Damage Reaction (slot 1)";
        case 5 -> "Guard (slot 5)";
        case 10 -> "Dispirited Idle (slot 10)";
        case 11 -> "Low-HP Idle (slot 11)";
        case 14 -> "Dead / Stunned (slot 14)";
        case 29 -> "Standard Battle Clip 29 (slot 29)";
        default -> "Standard Battle Clip " + this.nativeSlot;
      };
    }
    return "";
  }
}
