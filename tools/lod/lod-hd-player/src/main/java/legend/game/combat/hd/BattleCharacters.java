package legend.game.combat.hd;

import java.util.List;

/**
 * The one table of the nine playable characters' normal battle forms, shared byte for byte by the Engine and HD Pose Studio.
 * Anything that depends on "which character" reads it, so that a workflow cannot silently cover only some of them.
 */
public final class BattleCharacters {
  /** How the character's weapon is drawn: a rigid HD prop on one native part, a bow built from two native limb parts, or bare fists. */
  public enum Weapon { SWORD, SPEAR, RAPIER, HAMMER, AXE, BOW, FISTS }

  /**
   * @param propPart native part of the rigid prop (bows use parts 2 to 4; -1 when there is no single prop part)
   * @param weaponProperty system property naming the built-in HD weapon of a release launch, or null for bare hands
   */
  public record Entry(String id, String displayName, int charId, int nativeParts, int propPart, int rightHandPart, int leftHandPart,
                      Weapon weapon, String weaponProperty, String nativeModelSha256, String nativeFingerprint) {
    public boolean isBow() {
      return this.weapon == Weapon.BOW;
    }

    /** The system property of the built-in (production) HD body. */
    public String bodyProperty() {
      return this.id + ".battle.hdAssets";
    }

    public String weaponName() {
      return switch(this.weapon) {
        case SWORD -> "sword";
        case SPEAR -> "spear";
        case RAPIER -> "rapier";
        case HAMMER -> "hammer";
        case AXE -> "axe";
        case BOW -> "bow";
        case FISTS -> "bare hands";
      };
    }
  }

  /** Ordered by character id; {@code ALL.get(charId)} is that character. */
  public static final List<Entry> ALL = List.of(
    new Entry("dart", "Dart", 0, 17, 14, 6, 5, Weapon.SWORD, "dart.battle.hdSword",
      "c8b7ebc75104ccc9fe00f38f51a044b90bdf45fff33d41980f520a41754e30be", "e7d3a079f1398a89081bfdd4f25949638ca379772aa1bd5747ab89d74451b63a"),
    new Entry("lavitz", "Lavitz", 1, 16, 3, 7, 6, Weapon.SPEAR, "lavitz.battle.hdSpear",
      "c8e63b90f6746fe853d50dcab787b8672643371ca6692d1f2a735d226e8d532e", "d34a9526b547adb54ec2e81b44f668f350d5a7d770a1eb0c716e4eaa719abfac"),
    new Entry("shana", "Shana", 2, 20, -1, 11, 10, Weapon.BOW, "shana.battle.hdBow",
      "d0d6548673cf0d393dbdb7778529e83903cf722f338147a7bf47a2b7f7419b46", "673f1045f09177c250a6c525cc8d636e834d49f6b22c1ed74b9810333bf05ef0"),
    new Entry("rose", "Rose", 3, 19, 18, 9, 8, Weapon.RAPIER, "rose.battle.hdRapier",
      "dc75a4fa821271a139bf520ff2bbb296e482a880b7a81b25b6f3f3d98e70325a", "1f4e987a1112032756c6f115d7826f37c49369e60f26698a63960ca7690146ef"),
    new Entry("haschel", "Haschel", 4, 17, -1, 6, 5, Weapon.FISTS, null,
      "285ec5c257b9a94b6fc27d902be5135f3b377f19c020a085771049b61576e885", "e1df09be55c360960a1749fad83dcd5fd625bb8b78790c1a7109325fb996acb8"),
    new Entry("albert", "Albert", 5, 21, 3, 7, 6, Weapon.SPEAR, "albert.battle.hdSpear",
      "4bd848d0cb1aba98371129c07297ee93cdc49ae8790d48420b96acd69844b0ab", "e4e973bce895a5587234ff8c85c2083f5ab7ebb86673685afb8e14a291ec24e7"),
    new Entry("meru", "Meru", 6, 22, 21, 7, 6, Weapon.HAMMER, "meru.battle.hdHammer",
      "84341ec030afdb03d69cb08114acf34edcb3438f386cb580bf6503a331ab4691", "dfe348fb348145f8ac8e6e808655f73707551d045d7ff6575423eb5859947ca7"),
    new Entry("kongol", "Kongol", 7, 18, 9, 6, 5, Weapon.AXE, "kongol.battle.hdAxe",
      "91a721a87b9d2b025932e23303067c25dc65519f59333ca001164a9822e631f5", "120fc28f2858e4584c90286a0a9014c87b541a54afa4384420da0d2fe67ba5d8"),
    new Entry("miranda", "Miranda", 8, 19, -1, 10, 9, Weapon.BOW, "miranda.battle.hdBow",
      "7e7a46251b49ea39f2608695ae742957f58fc586e8e5def3181e8c42aeff5bfa", "6cca34746e9dac2464090df0d24474476f08fb62ad80ecd709f72796b8f44059")
  );

  private BattleCharacters() { }

  /** The character with this id, or null. */
  public static Entry byId(final String id) {
    for(final Entry entry : ALL) {
      if(entry.id().equals(id)) {
        return entry;
      }
    }
    return null;
  }

  /** The character with this game character id, or null. */
  public static Entry byCharId(final int charId) {
    return charId >= 0 && charId < ALL.size() ? ALL.get(charId) : null;
  }
}
