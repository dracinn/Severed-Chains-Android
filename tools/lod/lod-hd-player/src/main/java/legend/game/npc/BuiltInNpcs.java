package legend.game.npc;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * NPC replacements that ship with a release. They come only from the npc_batches section of the release catalog, so a new
 * batch needs packages and catalog entries, never code. The packages stay with the release assets, outside the user's registry.
 */
public final class BuiltInNpcs {
  public static final BuiltInNpcs NONE = new BuiltInNpcs(List.of(), Map.of());
  private static final String FOLDER = "assets/npc/";

  private final List<NpcRule> rules;
  private final Map<String, Path> batches;

  private BuiltInNpcs(final List<NpcRule> rules, final Map<String, Path> batches) {
    // A revision applies the registry's own checks for duplicate and conflicting rules.
    this.rules = new NpcRegistry.Revision(0, false, rules).rules();
    this.batches = Map.copyOf(batches);
  }

  /** The release preflight has already checked every catalog asset against its pin. */
  public static BuiltInNpcs read(final Path release, final JsonObject catalog) throws IOException {
    final JsonObject section = catalog.getAsJsonObject("npc_batches");
    if(section == null) return NONE;
    final JsonObject assets = catalog.getAsJsonObject("assets");
    final var rules = new ArrayList<NpcRule>();
    final var batches = new HashMap<String, Path>();
    for(final var batch : section.entrySet()) {
      final String name = batch.getKey();
      if(!NpcRule.id(name)) throw new IOException("Invalid built-in NPC batch name: " + name);
      final Path folder = release.resolve("assets").resolve("npc").resolve(name);
      for(final var entry : batch.getValue().getAsJsonArray()) {
        final NpcRule rule = NpcRegistry.parse(entry.toString().getBytes(StandardCharsets.UTF_8), NpcRule.class);
        if(rule.packageId() == null || NpcTargetSnapshot.reservedModel(rule.modelSha())) {
          throw new IOException("Ineligible built-in NPC rule: " + rule.id());
        }
        final String root = FOLDER + name + '/' + rule.packageId() + '/';
        final var pin = assets.get(root + "manifest.json");
        if(pin == null || !pin.getAsString().equals(rule.packageSha()) || !assets.has(root + "profile.json") || !assets.has(root + "source.glb")) {
          throw new IOException("Built-in NPC package is missing from the release assets: " + rule.packageId());
        }
        final Path other = batches.putIfAbsent(rule.packageId(), folder);
        if(other != null && !other.equals(folder)) throw new IOException("Built-in NPC package ID used by two batches: " + rule.packageId());
        rules.add(rule);
      }
    }
    try {
      return new BuiltInNpcs(rules, batches);
    } catch(final IllegalArgumentException conflict) {
      throw new IOException("Built-in NPC batches conflict: " + conflict.getMessage(), conflict);
    }
  }

  public List<NpcRule> rules() { return this.rules; }

  public NpcRegistry.RenderPayload load(final NpcRule rule) throws IOException {
    if(!this.rules.contains(rule)) throw new IOException("Inactive built-in NPC rule");
    return NpcRegistry.loadPackage(this.batches.get(rule.packageId()), rule);
  }
}
