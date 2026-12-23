package legend.game.posestudio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Which field animation slots a character is calibrated from, on a synthetic shared bank. */
class FieldCalibrationClipsTest {
  private static final int PARTS = 15;

  @TempDir Path files;

  /** A one-key clip in the native layout. */
  private static byte[] clip(final int parts, final int marker) {
    final ByteBuffer out = ByteBuffer.allocate(16 + parts * 12).order(ByteOrder.LITTLE_ENDIAN);
    out.putShort(12, (short)parts).putShort(14, (short)2);
    out.putShort(16, (short)marker);
    return out.array();
  }

  private List<StudioNativeReference.NativeClip> read(final String index) throws IOException {
    Files.createDirectories(this.files.resolve("BANK"));
    Files.writeString(this.files.resolve("BANK/mrg"), index);
    return StudioNativeReference.fieldCalibrationClips(new NativeResourceFiles(this.files), "BANK", 10, 4, PARTS);
  }

  private void write(final int member, final byte[] bytes) throws IOException {
    Files.createDirectories(this.files.resolve("BANK"));
    Files.write(this.files.resolve("BANK/" + member), bytes);
  }

  @Test
  void anotherCharactersClipWithTheSamePartCountIsNotUsed() throws IOException {
    this.write(10, clip(PARTS, 1));
    this.write(2, clip(PARTS, 2));
    final var clips = this.read("10=10;1\n11=2;0\n12=10;0\n13=2;0\n");
    assertEquals(1, clips.size());
    assertEquals(10, clips.getFirst().member);
    assertEquals(0, clips.getFirst().slot);
  }

  @Test
  void anUnusableFirstSlotDoesNotHideALaterValidOne() throws IOException {
    this.write(10, clip(PARTS + 2, 1));
    this.write(11, clip(PARTS, 2));
    final var clips = this.read("10=10;1\n11=11;1\n12=;0\n13=11;0\n");
    assertEquals(List.of(11), clips.stream().map(c -> c.member).toList(), "the repeated alias is read once, the blank slot is unused");
    assertEquals(1, clips.getFirst().slot);
  }

  @Test
  void aMissingMemberAndAMalformedOwnClipAreErrors() throws IOException {
    this.write(10, clip(PARTS, 1));
    assertThrows(IOException.class, () -> this.read("10=10;1\n11=11;1\n12=;0\n13=;0\n"), "slot 1 names a file that is not there");
    this.write(11, new byte[] {1, 2, 3});
    assertThrows(IOException.class, () -> this.read("10=10;1\n11=11;1\n12=;0\n13=;0\n"), "slot 1 holds a damaged clip of the character's own");
    assertEquals(1, this.read("10=10;1\n11=;0\n12=;0\n13=;0\n").size(), "the same file is ignored when no slot uses it");
  }

  @Test
  void aBorrowedClipIsLabelledInNamedSlotsToo() {
    assertEquals("Standing Idle", StudioNativeClips.clipLabel(0, true, "10", false));
    assertEquals("Walk (another character's clip)", StudioNativeClips.clipLabel(1, true, "32", true));
    assertEquals("Field slot 8 (alias of 725/10)", StudioNativeClips.clipLabel(8, true, "10", false));
    assertEquals("Field slot 9 (alias of 725/32, another character's clip)", StudioNativeClips.clipLabel(9, true, "32", true));
    assertEquals("Field slot 9", StudioNativeClips.clipLabel(9, false, "9", false));
  }
}
