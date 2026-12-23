package legend.game.tmd;

import legend.game.unpacker.FileData;

public class Tmd {
  public final String name;

  public final TmdHeader header;
  public final TmdObjTable1c[] objTable;

  public Tmd(final String name, final FileData data) {
    this.name = name;
    this.header = new TmdHeader(data);
    this.objTable = TmdPart.readTables(name, data, this.header, TmdObjTable1c::new, TmdObjTable1c[]::new);
  }

  @Override
  public String toString() {
    return this.name + ' ' + super.toString();
  }
}
