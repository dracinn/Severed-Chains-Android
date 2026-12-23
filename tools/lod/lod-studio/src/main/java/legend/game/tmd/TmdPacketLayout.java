package legend.game.tmd;

import legend.core.MathHelper;
import legend.game.unpacker.FileData;

import java.util.function.IntConsumer;

/** Shared packet sizing and grouping for native TMD consumers. */
public final class TmdPacketLayout {
  private TmdPacketLayout() { }

  public static void updateTmdPacketIlen(final FileData primitives, final int count, final IntConsumer unsupportedMode) {
    int primitivesSinceLastChange = 0;
    int mode = 0;
    int flag = 0;

    int packetIndex = 0;
    int packetStartIndex = 0;

    //LAB_8003e638
    for(int primitiveIndex = 0; primitiveIndex < count; primitiveIndex++) {
      final int previousMode = mode;
      final int previousFlag = flag;

      // Primitive: mode, flag, ilen, olen
      final int primitive = primitives.readInt(packetIndex);

      mode = primitive >>> 24 & 0xff;
      flag = primitive >>> 16 & 0xff;

      if(previousMode != 0) {
        if(mode != previousMode || flag != previousFlag) {
          //LAB_8003e668
          primitives.writeShort(packetStartIndex, primitivesSinceLastChange);
          primitivesSinceLastChange = 0;
          packetStartIndex = packetIndex;
        }
      }

      //LAB_8003e674
      //LAB_8003e678
      switch(mode & 0xfd) {
        case 0x20: // setPolyF3
          if((flag & 0x4) == 0) {
            packetIndex += 0x10;
            break;
          }

        case 0x31:
        case 0x24: // setPolyFT3
          packetIndex += 0x18;
          break;

        case 0x30: // setPolyG3
          if((flag & 0x4) == 0) {
            packetIndex += 0x14;
            break;
          }

        case 0x34: // setPolyGT3
        case 0x39:
        case 0x25:
          packetIndex += 0x1c;
          break;

        case 0x28: // setPolyF4
          if((flag & 0x4L) == 0) {
            packetIndex += 0x14;
            break;
          }

        case 0x2d:
        case 0x2c: // setPolyFT4
          packetIndex += 0x20;
          break;

        case 0x29:
        case 0x21:
          packetIndex += 0x10;
          break;

        case 0x3d:
          packetIndex += 0x2c;
          break;

        case 0x38: // setPolyG4
          if((flag & 0x4) == 0) {
            packetIndex += 0x18;
            break;
          }

        case 0x3c: // setPolyGT4
        case 0x35:
          packetIndex += 0x24;
          break;

        case 0x23:
        case 0x26:
        case 0x27:
        case 0x2a:
        case 0x2b:
        case 0x2e:
        case 0x2f:
        case 0x32:
        case 0x33:
        case 0x36:
        case 0x37:
        case 0x3a:
        case 0x3b:
        case 0x22:
          unsupportedMode.accept(mode);
          break;
      }

      //LAB_8003e714
      primitivesSinceLastChange++;
    }

    //LAB_8003e724
    primitives.writeShort(packetStartIndex, primitivesSinceLastChange);
  }

  public static int primitivePacketSize(final int command) {
    final int primitiveId = command >>> 24;
    final boolean gradated = (command & 0x4_0000) != 0;
    final boolean normals = (command & 0x1_0000) == 0;
    final boolean shaded = (primitiveId & 0b1_0000) != 0;
    final boolean quad = (primitiveId & 0b1000) != 0;
    final boolean textured = (primitiveId & 0b100) != 0;
    final boolean lit = (primitiveId & 0b1) == 0;

    if(textured && gradated) {
      throw new RuntimeException("Invalid primitive type");
    }

    if(!textured && !lit) {
      throw new RuntimeException("Invalid primitive type");
    }

    final int vertexCount = quad ? 4 : 3;

    int bytes = vertexCount * 2;

    if(normals) {
      bytes += (shaded ? vertexCount : 1) * 2;
    }

    if(gradated || !lit) {
      bytes += vertexCount * 4;
    } else if(!textured) {
      bytes += 4;
    }

    if(textured) {
      bytes += vertexCount * 4;
    }

    return MathHelper.roundUp(bytes, 4);
  }
}
