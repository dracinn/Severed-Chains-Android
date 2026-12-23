package legend.game.release;

import legend.core.audio.opus.OpusFile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetailAudioTest {
  private static final String ARCHIVE = "XA/LODXA00.XA";
  private static final String NAME = ARCHIVE + "/1.opus";
  private static final int PACKETS = 120;
  private static final int PAGES = 5;
  private static final byte CELT_20_MS = (byte)(31 << 3);
  private static final byte CELT_10_MS = (byte)(30 << 3);
  private static final RetailAudio.Expected EXPECTED = new RetailAudio.Expected(1, PACKETS, 0);

  @Test
  void bundledProfileCoversEveryConvertedTrack() throws IOException {
    final var files = RetailAudio.load(ReleaseRuntime.resource(RetailAudio.RESOURCE));
    assertEquals(41, files.size());
    assertEquals(new RetailAudio.Expected(1, 822, 265_999), files.get(NAME));
    assertEquals(2, files.get("XA/LODXA03.XA/1.opus").channels());
    new RetailNativeProfile(ReleaseRuntime.resource("retail-native-profile-v1.json"));
    assertThrows(IOException.class, () -> RetailAudio.load(new byte[] {'{', '}'}));
  }

  @Test
  void referenceAndDifferentlyEncodedAudioAreAccepted() throws IOException {
    final byte[] reference = audio(1, PACKETS, CELT_20_MS, 300, 1);
    final String sha256 = identity(reference);
    assertTrue(matches(reference, sha256));
    // The stream serial is random for every extraction.
    assertTrue(matches(audio(1, PACKETS, CELT_20_MS, 300, 1), sha256));

    final byte[] sameSize = audio(1, PACKETS, CELT_20_MS, 300, 2);
    assertNotEquals(sha256, identity(sameSize));
    assertFalse(matches(sameSize, sha256));
    // 255 and 510 bytes end with a zero lacing value.
    for(final int size : new int[] {1, 255, 290, 510}) {
      assertFalse(matches(audio(1, PACKETS, CELT_20_MS, size, 3), sha256));
    }
  }

  @Test
  void damagedAudioIsRejected() {
    final byte[] variant = audio(1, PACKETS, CELT_20_MS, 300, 2);
    final byte[] flipped = variant.clone();
    flipped[flipped.length / 2] ^= 1;
    assertRejected(flipped, "Invalid Ogg CRC");
    assertRejected(Arrays.copyOf(variant, variant.length - 1), "Truncated Ogg packet");
    assertRejected(new byte[0], "Unexpected Ogg page count");
  }

  @Test
  void wrongLengthOrFormatIsRejected() {
    // Same page count, one packet short or long.
    assertRejected(audio(1, PACKETS - 1, CELT_20_MS, 300, 2), "Unexpected audio length");
    assertRejected(audio(1, PACKETS + 1, CELT_20_MS, 300, 2), "Unexpected audio length");
    assertRejected(audio(1, PACKETS + 50, CELT_20_MS, 300, 2), "Unexpected Ogg page count");
    assertRejected(audio(2, PACKETS, CELT_20_MS, 300, 2), "Unexpected Opus header");
    assertRejected(audio(1, PACKETS, CELT_10_MS, 300, 2), "Invalid Opus packet");
    assertRejected(audio(1, PACKETS, (byte)(CELT_20_MS | 1), 300, 2), "Invalid Opus packet");
    assertRejected(audio(1, PACKETS, CELT_20_MS, 0, 2), "Invalid Opus packet");
  }

  @Test
  void sameLengthTracksCannotBeSwapped() throws IOException {
    assertRejected(audio(1, PACKETS, CELT_20_MS, 300, 2, "tracknumber=3", "album=" + ARCHIVE), "Different audio track");
    assertRejected(audio(1, PACKETS, CELT_20_MS, 300, 2, "tracknumber=2", "album=XA/LODXA01.XA"), "Different audio track");
    assertRejected(audio(1, PACKETS, CELT_20_MS, 300, 2, "tracknumber=", "album=" + ARCHIVE), "Different audio track");
    assertRejected(audio(1, PACKETS, CELT_20_MS, 300, 2), "Different audio track", "XA/LODXA00.XA/2.opus");
    // An Arabic-Indic digit from an extraction made before the comments became locale-neutral.
    assertFalse(matches(audio(1, PACKETS, CELT_20_MS, 300, 2, "tracknumber=\u0662", "album=" + ARCHIVE), "0".repeat(64)));
  }

  @Test
  void malformedTagsAreRejected() {
    // Offsets of the vendor length, comment count and first comment length.
    for(final int delta : new int[] {1, -1, Integer.MIN_VALUE}) {
      for(final int offset : new int[] {8, 8 + 4 + 14, 8 + 4 + 14 + 4}) {
        final var structure = new RetailAudio.Structure(NAME, EXPECTED);
        final byte[] tags = tags();
        final var fields = ByteBuffer.wrap(tags).order(ByteOrder.LITTLE_ENDIAN);
        fields.putInt(offset, fields.getInt(offset) + delta);
        structure.page(1, 0, new byte[] {(byte)tags.length}, tags);
        final var failure = assertThrows(IOException.class, structure::requireSound);
        assertEquals("Invalid Opus tags", failure.getMessage());
      }
    }
  }

  /** The second page of a short file holds only the tags. */
  private static byte[] tags() {
    final byte[] audio = audio(1, 1, CELT_20_MS, 1, 0);
    final int page = 27 + 1 + 19;
    final int size = audio[page + 27] & 255;
    return Arrays.copyOfRange(audio, page + 28, page + 28 + size);
  }

  private static byte[] audio(final int channels, final int packets, final byte toc, final int size, final int seed) {
    return audio(channels, packets, toc, size, seed, "tracknumber=2", "album=" + ARCHIVE);
  }

  private static byte[] audio(final int channels, final int packets, final byte toc, final int size, final int seed, final String... comments) {
    final var file = new OpusFile((byte)channels, (short)312, 37_800);
    for(final String comment : comments) {
      file.addComment(comment);
    }
    for(int packet = 0; packet < packets; packet++) {
      final byte[] data = new byte[size];
      Arrays.fill(data, (byte)(seed * 31 + packet));
      if(size != 0) {
        data[0] = toc;
      }
      file.addOpusSegment(data);
    }
    return file.toBytes();
  }

  private static String identity(final byte[] audio) throws IOException {
    return RetailNativeProfile.oggIdentity(new ByteArrayInputStream(audio), PAGES);
  }

  private static boolean matches(final byte[] audio, final String sha256) throws IOException {
    return matches(audio, sha256, NAME);
  }

  private static boolean matches(final byte[] audio, final String sha256, final String name) throws IOException {
    return RetailNativeProfile.matchesReference(new ByteArrayInputStream(audio), name, sha256, PAGES, EXPECTED);
  }

  private static void assertRejected(final byte[] audio, final String reason) {
    assertRejected(audio, reason, NAME);
  }

  private static void assertRejected(final byte[] audio, final String reason, final String name) {
    final var failure = assertThrows(IOException.class, () -> matches(audio, "0".repeat(64), name));
    assertTrue(failure.getMessage().contains(reason), failure.getMessage());
  }
}
