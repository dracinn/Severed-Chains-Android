package legend.game.devbridge;

import legend.game.tmd.TmdObjTable1c;
import legend.game.unpacker.FileData;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Version 1 fingerprints agree with Studio's local retail reader. */
public final class NativeAssetIdentity {
  private NativeAssetIdentity() { }

  public record Source(String path, String sha256) {
    public static Source of(final String path, final FileData data) {
      return new Source(path, hash(data.getBytes()));
    }
  }

  public static String physicalMember(final String directory, final int member, final FileData data) {
    return directory + '/' + (data.realFileIndex() >= 0 ? data.realFileIndex() : member);
  }

  public static String hash(final byte[] bytes) {
    return HexFormat.of().formatHex(digest().digest(bytes));
  }

  public static String partLayout(final TmdObjTable1c[] parts) {
    final MessageDigest digest = digest();
    final ByteBuffer values = ByteBuffer.allocate(16);
    digest.update(values.putInt(parts.length).array(), 0, Integer.BYTES);
    for(final TmdObjTable1c part : parts) {
      values.clear();
      values.putInt(part.n_vert_04).putInt(part.n_normal_0c).putInt(part.n_primitive_14).putInt(part.scale_18);
      digest.update(values.array());
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch(final NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
