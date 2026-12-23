package legend.core.audio.opus;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class OpusTagsTest {
  @Test
  void vendorAndCommentsHaveUtf8ByteLengths() {
    final var tags = new OpusTags();
    tags.addComment("title=Caf\u00e9 \uD83C\uDFB5");
    tags.addComment("tracknumber=2");

    final var payload = ByteBuffer.wrap(tags.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
    payload.position(8);
    assertString(payload, "Severed Chains");
    assertEquals(3, payload.getInt());
    assertString(payload, "encoder=libopus 0, opus 0");
    assertString(payload, "title=Caf\u00e9 \uD83C\uDFB5");
    assertString(payload, "tracknumber=2");
    assertFalse(payload.hasRemaining());
  }

  private static void assertString(final ByteBuffer payload, final String value) {
    final byte[] expected = value.getBytes(StandardCharsets.UTF_8);
    assertEquals(expected.length, payload.getInt(), value);
    final byte[] actual = new byte[expected.length];
    payload.get(actual);
    assertArrayEquals(expected, actual, value);
  }
}
