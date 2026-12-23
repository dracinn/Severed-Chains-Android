package legend.game.tmd;

import legend.core.renderer.Obj;
import legend.game.unpacker.FileData;

/** Native TMD part with the game's lazily allocated draw object. */
public class TmdObjTable1c extends TmdPart {
  Obj obj;

  public TmdObjTable1c(final String name, final FileData data, final FileData baseOffset) {
    super(name, data, baseOffset);
  }

  public Obj getObj() {
    if(this.obj == null) {
      this.obj = TmdObjLoader.fromObjTable(this.name, this);
    }

    return this.obj;
  }

  public void delete() {
    if(this.obj != null) {
      this.obj.delete();
    }

    this.obj = null;
  }

  @Override
  public String toString() {
    return this.name + ' ' + super.toString();
  }

  /** Kept on TmdObjTable1c, where upstream Severed Chains declares it, so existing compiled mods keep linking. */
  public record Primitive(int offset, int width, int header, byte[][] data) { }
}
