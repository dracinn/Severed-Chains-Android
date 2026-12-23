package legend.game.npc;

import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.hd.UrobolusFieldHdModel;
import legend.game.submap.feyrbrand.FeyrbrandSkin;
import legend.game.submap.fieldparty.FruegelMod;

/** Placement identity and the currently loaded appearance are deliberately separate. */
public record NpcTargetSnapshot(Integer sobjIndex_130, int sobjIndex_12e, int disc, int archive_bank,
                                int chapter_branch, int cut, Integer scene, String placement_script_sha256,
                                String model_sha256, String tim_sha256, Provenance provenance,
                                boolean nativeSubmitted, boolean hdSubmitted, boolean reserved) {
  public enum Provenance { VERIFIED_RETAIL, MISSING_MODEL, MISSING_TIM, OVERLAY, EXTERNAL_TEXTURE }

  public NpcTargetSnapshot { java.util.Objects.requireNonNull(provenance); }

  public static boolean validRetailTim(final byte[] bytes) {
    if(bytes.length < 20) return false;
    final var data = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    if(data.getInt(0) != 0x10) return false;
    final int flags = data.getInt(4);
    if((flags & ~0xf) != 0 || (flags & 7) > 3) return false;
    final int first = timBlockEnd(data, 8);
    if(first < 0) return false;
    final int end = (flags & 8) == 0 ? first : timBlockEnd(data, first);
    if(end < 0) return false;
    for(int i = end; i < bytes.length; i++) if(bytes[i] != 0) return false;
    return true;
  }

  private static int timBlockEnd(final java.nio.ByteBuffer data, final int start) {
    if(start > data.limit() - 12) return -1;
    final int size = data.getInt(start);
    final int width = Short.toUnsignedInt(data.getShort(start + 8));
    final int height = Short.toUnsignedInt(data.getShort(start + 10));
    // Retail blocks can be larger than the rectangle; the next block uses the stored size.
    return width > 0 && height > 0 && size >= 12 + 2L * width * height && size <= data.limit() - start
      ? start + size : -1;
  }

  public boolean eligible() {
    return this.provenance == Provenance.VERIFIED_RETAIL && !this.reserved && !this.hdSubmitted
      && (this.sobjIndex_130 == null || this.sobjIndex_130 > 0 && this.sobjIndex_130 < 20 && this.scene != null
        && this.scene >= 0 && NpcRule.sha(this.placement_script_sha256))
      && this.sobjIndex_12e >= 0 && this.sobjIndex_12e < 20 && this.sobjIndex_12e != 16 && this.disc >= 1 && this.disc <= 4
      && this.archive_bank >= 5 && this.archive_bank <= 24578 && (this.archive_bank - 5) % 3 == 0
      && this.chapter_branch >= 0 && this.chapter_branch <= 1
      && this.cut >= 0 && this.cut < 1024 && NpcRule.sha(this.model_sha256) && NpcRule.sha(this.tim_sha256)
      && !reservedModel(this.model_sha256);
  }

  public static boolean reservedModel(final String sha) {
    return sha != null && (switch(sha) {
      case "0fc981d7da33af7e4953ca88ef937cc6c4e3c0dacf0e8303925140221dfe9317", // King Albert
           "ddc09e178c39add18bac53ce04b066088aa6b459b58062c4592f5134b3013c84",
           "8b10b09677ed27b9ed65a0d92989ac0b40496ecb1bace57b372b82fbe4e1866e", // Plos
           "702acec4c015da8552fb291735ae7ac518249617ddda9fe95bdf26a3b66a79dd", // Cloaked Lloyd
           FeyrbrandSkin.NATIVE_SHA, UrobolusFieldHdModel.FIELD_NATIVE_SHA,
           FruegelMod.ARMED_NATIVE_SHA, FruegelMod.UNARMED_NATIVE_SHA -> true;
      default -> PartyModels.SHA.contains(sha);
    });
  }

  public static boolean reservedGeometry(final String fingerprint) {
      return switch(fingerprint) {
        case "98506a2e8c733b515c75a995aaa383dbe75b1ab507e5c4ea582476772b9619bc",
             "1078a30970d3d5c190aa70bc80db3e90e002db16731778f592116f583213c779",
             "fabec47acef76a425af74dd5c951a4362b9315deb75ce42fa4601dba8f3f0d6e" -> true;
        default -> false;
      };
  }

  private static final class PartyModels {
    private static final java.util.Set<String> SHA = FieldFamilyCatalog.all().stream().flatMap(f -> f.forms().stream())
      .flatMap(form -> java.util.stream.Stream.concat(java.util.stream.Stream.of(form.modelSha256()), form.alternateModelSha256().stream()))
      .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }
}
