package legend.game.posestudio;

import legend.core.MathHelper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Retail transform sequences, independent of HD calibration and document clip formats. */
final class NativeActorAnimations {
  static final int TICKS_PER_SECOND = 30;
  static final int TICKS_PER_KEY = 2;
  static final double KEYS_PER_SECOND = (double)TICKS_PER_SECOND / TICKS_PER_KEY;
  record Entry(String group, int slot, String source, String sha256, int keys, int frames, String unavailable) {
    boolean supported() { return this.unavailable.isEmpty(); }
    @Override public String toString() {
      return ("attack".equals(this.group) ? "Attack animation " : "Animation ") + "%02d".formatted(this.slot)
        + (this.supported() ? " · " + this.keys + " keys" : " · Unavailable");
    }
  }

  private NativeActorAnimations() { }

  static List<Entry> inventory(final NativeResourceFiles files, final NativeActorPreview.Locator locator) throws IOException {
    final List<Entry> clips = new ArrayList<>();
    final boolean field = "field".equals(locator.asset().domain());
    final String bank = NativeActorPreview.modelDirectory(locator.asset());
    append(files, clips, field ? "field" : "standard", bank, locator.firstAnimationMember(), locator.asset().parts());
    if(!field && "combatant".equals(locator.asset().variant()) && locator.nativeId() >= 0 && locator.nativeId() < 512) {
      append(files, clips, "attack", "SECT/DRGN0.BIN/" + (3593 + locator.nativeId()), 0, locator.asset().parts());
    }
    return List.copyOf(clips);
  }

  private static void append(final NativeResourceFiles files, final List<Entry> clips, final String group,
                             final String directory, final int member, final int parts) throws IOException {
    final var aliases = files.memberMap(directory);
    for(int slot = 0; slot < 32; slot++) {
      if(Thread.currentThread().isInterrupted()) {
        throw new IOException("Native animation resolution was cancelled.");
      }
      final int index = member + slot;
      final String physical = files.member(directory, aliases, index);
      if(physical != null) {
        clips.add(describe(files, group, slot, physical, parts));
      } else if(aliases.getOrDefault(index, -1) >= 0) {
        clips.add(new Entry(group, slot, directory + '/' + index, "", 0, 0, "The indexed native animation member is missing."));
      }
    }
  }

  static Entry describe(final NativeResourceFiles files, final String group, final int slot, final String source, final int parts) {
    String sha = "";
    try {
      final byte[] bytes = files.read(source);
      sha = StudioCharacterGlb.sha256(bytes);
      final var info = StudioNativeReference.inspectClip(bytes, parts);
      return new Entry(group, slot, source, info.sha256(), info.keys(), info.frames(), "");
    } catch(final IOException | IllegalArgumentException ex) {
      return new Entry(group, slot, source, sha, 0, 0, ex.getMessage() == null ? "Native animation unavailable." : ex.getMessage());
    }
  }

  static StudioNativeReference.NativeClip load(final NativeResourceFiles files, final Entry entry, final int parts) throws IOException {
    if(!entry.supported()) {
      throw new IOException(entry.unavailable());
    }
    final var clip = StudioNativeReference.readClip(entry.source(), files.read(entry.source()), parts);
    if(!entry.sha256().equals(clip.sha256) || clip.keyCount() != entry.keys() || clip.totalFrames != entry.frames()) {
      throw new IOException("Native animation changed after indexing. Reopen the model to refresh the animation list.");
    }
    return clip;
  }

  static String fingerprint(final StudioNativeReference.NativeClip clip) {
    try {
      final MessageDigest hash = MessageDigest.getInstance("SHA-256");
      hash.update(ByteBuffer.allocate(8).putInt(clip.keyCount()).putInt(clip.partCount).array());
      final ByteBuffer part = ByteBuffer.allocate(24);
      for(final short[][] key : clip.poses) {
        for(final short[] transform : key) {
          part.clear();
          part.putFloat(MathHelper.psxDegToRad(transform[0])).putFloat(MathHelper.psxDegToRad(transform[1])).putFloat(MathHelper.psxDegToRad(transform[2]));
          part.putFloat(transform[3]).putFloat(transform[4]).putFloat(transform[5]);
          hash.update(part.array());
        }
      }
      return HexFormat.of().formatHex(hash.digest());
    } catch(final NoSuchAlgorithmException ex) {
      throw new IllegalStateException(ex);
    }
  }
}
