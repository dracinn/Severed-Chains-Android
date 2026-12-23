package legend.game.tmd;

import legend.core.MathHelper;
import legend.game.unpacker.FileData;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;

/** CPU-side TMD part, including the native packet boundaries. */
public class TmdPart {
  public final String name;

  public final Vector3f[] vert_top_00;
  public final int n_vert_04;
  public final Vector3f[] normal_top_08;
  public final int n_normal_0c;
  // Typed with the upstream TmdObjTable1c.Primitive so binaries built against Severed Chains still link (getfield resolves through the subclass).
  public final TmdObjTable1c.Primitive[] primitives_10;
  public final int n_primitive_14;
  public final int scale_18;

  public TmdPart(final String name, final FileData data, final FileData baseOffset) {
    this.name = name;

    final FileData verts = baseOffset.slice(data.readInt(0x0));
    final FileData normals = baseOffset.slice(data.readInt(0x8));
    final FileData primitives = baseOffset.slice(data.readInt(0x10));
    int primitivesOffset = 0;

    this.n_vert_04 = data.readInt(0x4);
    this.n_normal_0c = data.readInt(0xc);
    this.n_primitive_14 = data.readInt(0x14);

    this.vert_top_00 = new Vector3f[this.n_vert_04];
    Arrays.setAll(this.vert_top_00, i -> verts.readSvec3_0(i * 0x8, new Vector3f()));

    for(int i = 0; i < this.vert_top_00.length; i++) {
      this.vert_top_00[i] = verts.readSvec3_0(i * 0x8, new Vector3f());
    }

    this.normal_top_08 = new Vector3f[this.n_normal_0c];
    Arrays.setAll(this.normal_top_08, i -> normals.readSvec3_12(i * 0x8, new Vector3f()));

    final List<TmdObjTable1c.Primitive> primitivesList = new ArrayList<>();
    TmdPacketLayout.updateTmdPacketIlen(primitives, this.n_primitive_14, mode -> {
      throw new IllegalArgumentException("Unsupported TMD primitive mode 0x" + Integer.toHexString(mode));
    });

    for(int primitiveIndex = 0; primitiveIndex < this.n_primitive_14; ) {
      final int startOffset = primitivesOffset;
      final int header = primitives.readInt(primitivesOffset);
      final int count = header & 0xffff;

      final int packetSize = TmdPacketLayout.primitivePacketSize(header);
      final byte[][] packetData = new byte[count][];

      for(int i = 0; i < count; i++) {
        primitivesOffset += 4;
        packetData[i] = new byte[packetSize];
        primitives.read(primitivesOffset, packetData[i], 0, packetSize);
        primitivesOffset += packetSize;
      }

      primitivesOffset = MathHelper.roundUp(primitivesOffset, 4);

      primitivesList.add(new TmdObjTable1c.Primitive(startOffset, packetSize, header, packetData));
      primitiveIndex += count;
    }

    this.primitives_10 = primitivesList.toArray(TmdObjTable1c.Primitive[]::new);

    this.scale_18 = data.readInt(0x18);
  }

  @FunctionalInterface
  public interface Factory<T extends TmdPart> {
    T create(String name, FileData table, FileData base);
  }

  public static <T extends TmdPart> T[] readTables(final String name, final FileData data, final TmdHeader header,
                                                   final Factory<T> factory, final IntFunction<T[]> allocate) {
    final FileData base = data.slice(0x8);
    final T[] parts = allocate.apply(header.nobj);
    Arrays.setAll(parts, i -> factory.create(name + " obj " + i, base.slice(i * 0x1c), base));
    return parts;
  }
}
