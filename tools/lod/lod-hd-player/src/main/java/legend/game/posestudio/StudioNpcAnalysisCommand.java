package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.npc.NpcRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Headless Studio entry point for inspecting and confirming an NPC driver proposal. */
final class StudioNpcAnalysisCommand {
  private static final String USAGE = "--analyze-npc <retail-root> <model-locator> <animation-start> "
    + "<fit-slots> <held-out-slots> <fit-first-reference-key> <infer-side|left-positive-x|left-negative-x> "
    + "[<confirmation-json|-> <source.glb> <state-directory> <package-id>]";

  record Confirmation(String evidenceSha, String leftAxis, Map<String, Integer> drivers, List<Integer> retainedParts) { }

  private StudioNpcAnalysisCommand() { }

  static void run(final String[] args) throws IOException {
    if(args.length != 8 && args.length != 12) throw new IOException(USAGE);
    final var json = new GsonBuilder().setStrictness(com.google.gson.Strictness.STRICT).setPrettyPrinting().create();
    final var files = new NativeResourceFiles(Path.of(args[1]));
    final String locator = args[2];
    final int slash = locator.lastIndexOf('/');
    if(slash < 1) throw new IOException("Supply a model member in an extracted field archive");
    final byte[] model = files.read(locator);
    final var vertices = StudioNativeReference.readModelVertices(model);
    final var clips = StudioNativeReference.fieldCalibrationClips(files, locator.substring(0, slash),
      Integer.parseInt(args[3]), 32, vertices.length);
    final var fit = select(clips, args[4]);
    final var heldOut = select(clips, args[5]);
    final int key = Integer.parseInt(args[6]);
    boolean leftPositive = switch(args[7]) {
      case "infer-side", "left-positive-x" -> true;
      case "left-negative-x" -> false;
      default -> throw new IOException(USAGE);
    };
    var result = StudioNpcAnalyzer.analyze(vertices, fit, heldOut, key, leftPositive, false);
    String axisSource = "infer-side".equals(args[7]) ? "unverified default" : "command line";
    if("infer-side".equals(args[7]) && result.proposal() != null) {
      final int forward = StudioNpcAnalyzer.toeForwardSign(vertices, fit, result.proposal());
      if(forward != 0) {
        axisSource = "inferred from feet";
        leftPositive = forward < 0;
        result = StudioNpcAnalyzer.analyze(vertices, fit, heldOut, key, leftPositive, true);
      }
    }
    final String modelSha = StudioCharacterGlb.sha256(model);
    final String axis = leftPositive ? "left-positive-x" : "left-negative-x";
    final var orderedPins = new java.util.ArrayList<>(List.of(NpcAnalysisProfile.VERSION, modelSha, axis, Integer.toString(key)));
    fit.forEach(clip -> orderedPins.add("fit:" + clip.sha256));
    heldOut.forEach(clip -> orderedPins.add("held-out:" + clip.sha256));
    final String evidenceSha = StudioCharacterGlb.sha256(String.join("\n", orderedPins).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    final var report = new java.util.TreeMap<String, Object>();
    report.put("modelSha", modelSha);
    report.put("leftAxis", axis);
    report.put("axisSource", axisSource);
    report.put("evidenceSha", evidenceSha);
    report.put("result", result);
    System.out.println(json.toJson(report));
    if(result.outcome() == StudioNpcAnalyzer.Outcome.MANUAL_CONFIRMATION || args.length == 12 && !"-".equals(args[8])) {
      System.err.println("Confirm anatomical left: " + axis + " (" + axisSource
        + "). Check the driver map and include leftAxis in the confirmation JSON. Rerun with the opposite axis if needed.");
    }
    if(args.length == 8) return;

    final Confirmation confirmation = readConfirmation(args[8], evidenceSha, axis, json);
    if(confirmation == null) {
      if(result.outcome() != StudioNpcAnalyzer.Outcome.AUTOMATIC) {
        throw new IOException("This evidence does not qualify for automatic package creation");
      }
    } else {
      result = StudioNpcAnalyzer.analyze(vertices, fit, heldOut, key, leftPositive, true, confirmation.drivers());
      if(result.outcome() == StudioNpcAnalyzer.Outcome.ABSTAIN) {
        throw new IOException("Confirmed mapping did not pass evidence validation: " + result.reasons());
      }
    }
    final Path source = Path.of(args[9]);
    final byte[] glb;
    try(final var stream = Files.newInputStream(source, StandardOpenOption.READ)) {
      glb = stream.readNBytes(Math.toIntExact(StudioCharacterGlb.MAX_FILE_BYTES + 1));
    }
    final var imported = StudioCharacterGlb.read(glb, source.getFileName().toString());
    if(!imported.ok()) throw new IOException("NPC GLB validation failed: " + imported.errors());
    final var jointRoles = StudioCharacterMapper.map(imported.model);
    if(!jointRoles.accepted()) {
      throw new IOException("Resolve the imported GLB joint roles before installing a dry-run package");
    }
    final NpcAnalysisProfile profile = StudioNpcAnalyzer.profile(model, vertices, fit.getFirst(), key, result,
      confirmation == null ? null : confirmation.drivers(), confirmation == null ? List.of() : confirmation.retainedParts(),
      evidenceSha, jointRoles);
    final Path state = Path.of(args[10]).toAbsolutePath().normalize();
    files.checkReferenceDestination(state);
    final var installed = NpcRegistry.installAnalysis(state, args[11], profile, glb);
    System.out.println(json.toJson(installed));
  }

  static Confirmation readConfirmation(final String file, final String evidenceSha, final String axis,
                                               final com.google.gson.Gson json) throws IOException {
    if("-".equals(file)) return null;
    final Confirmation confirmation;
    try(final var stream = Files.newInputStream(Path.of(file))) {
      final byte[] bytes = stream.readNBytes(8193);
      if(bytes.length > 8192) throw new IOException("NPC confirmation file exceeds 8 KiB");
      confirmation = json.fromJson(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), Confirmation.class);
    }
    // Older confirmations bind the side through evidenceSha alone.
    if(confirmation == null || !evidenceSha.equals(confirmation.evidenceSha())
      || confirmation.leftAxis() != null && !axis.equals(confirmation.leftAxis())
      || confirmation.drivers() == null || confirmation.retainedParts() == null) {
      throw new IOException("Confirmation must bind the inspected evidence and classify every native part");
    }
    return confirmation;
  }

  private static List<StudioNativeReference.NativeClip> select(final List<StudioNativeReference.NativeClip> clips,
                                                              final String slots) {
    return Arrays.stream(slots.split(",", -1)).mapToInt(Integer::parseInt)
      .mapToObj(slot -> clips.stream().filter(clip -> clip.slot == slot && !clip.bpe).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unavailable owned standard animation slot " + slot))).toList();
  }
}
