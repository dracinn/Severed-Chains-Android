package legend.game.posestudio;

import com.google.gson.Gson;
import legend.game.combat.hd.BattleCharacters;
import legend.game.combat.hd.FieldFamilyCatalog;
import legend.game.combat.hd.UrobolusFieldHdModel;
import legend.game.combat.hd.UserBattleReplacement;
import legend.game.combat.hd.UserFieldReplacement;
import legend.game.devbridge.NativeAssetIdentity;
import legend.game.npc.BuiltInNpcs;
import legend.game.npc.NpcRegistry;
import legend.game.submap.NpcFieldDraw;
import legend.game.npc.NpcAnalysisProfile;
import legend.game.types.Model124;
import legend.core.gte.ModelPart10;
import org.joml.Vector3d;
import legend.game.npc.NpcResolver;
import legend.game.npc.NpcRule;
import legend.game.npc.NpcTargetSnapshot;
import legend.game.npc.UserNpcReplacement;
import legend.game.submap.feyrbrand.FeyrbrandSkin;
import legend.game.submap.fieldparty.FruegelMod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static legend.game.npc.NpcResolver.Outcome.*;
import static legend.game.npc.NpcRule.Scope.*;
import static legend.game.npc.NpcTargetSnapshot.Provenance.*;
import static org.junit.jupiter.api.Assertions.*;

class NpcReplacementTest {
  // Exact offline appearance pair from the Bale/forest study. Placement indices and scripts here are controlled fixtures.
  private static final String MODEL = "212dfd5f315dc3a7bf20519bb16f6519e98ff799f8e09a3037ff190521321d4f";
  private static final String TIM = "219e053286081147855f85bebf357173963dd433db4ced89577a15f7e9ad06b1";
  private static final String SCRIPT = "c".repeat(64);
  @TempDir Path state;

  @AfterEach void reset() { UserNpcReplacement.activate(null, false); }

  @Test void npcAttachmentMeasuresAChildInItsParentsRotatingFrame() {
    final var standing = clip(0, new short[]{0, 0, 0, 4, 3, 1}, new short[]{0, 0, 0, 14, 3, 1});
    final var turned = clip(1, new short[]{0, 0, 1024, 4, 3, 1}, new short[]{0, 0, 0, 4, 13, 1});
    final var heldOut = clip(2, new short[]{0, 0, -1024, -7, 4, 2}, new short[]{0, 0, 0, -7, -6, 2});
    final var shifted = clip(3, new short[]{0, 0, 0, 4, 3, 1}, new short[]{0, 0, 0, 18, 3, 1});
    final var fit = List.of(standing, turned);
    final var measurements = StudioNpcAttachmentEvidence.measure(0, 1, 100, fit, List.of(heldOut, shifted));

    assertEquals(2, measurements.get(0).slot());
    assertEquals(0, measurements.get(0).p90OverHeight(), 1e-12);
    assertEquals(0.04, measurements.get(1).p90OverHeight(), 1e-12);
    assertTrue(measurements.get(1).p90OverHeight() > StudioNpcAttachmentEvidence.MAX_AUTOMATIC_RESIDUAL);
    assertThrows(IllegalArgumentException.class,
      () -> StudioNpcAttachmentEvidence.measure(0, 1, 100, fit, List.of(standing)));
  }

  private static StudioNativeReference.NativeClip clip(final int slot, final short[] parent, final short[] child) {
    final var clip = new StudioNativeReference.NativeClip();
    clip.slot = slot;
    clip.partCount = 2;
    clip.poses = new short[][][]{{parent, child}};
    return clip;
  }

  private static NpcTargetSnapshot target(final Integer placed, final int index, final int cut, final int bank,
                                          final int branch, final String model, final String tim,
                                          final NpcTargetSnapshot.Provenance provenance, final boolean hd) {
    return new NpcTargetSnapshot(placed, index, 1, bank, branch, cut, placed == null ? null : 0,
      placed == null ? null : SCRIPT, model, tim, provenance, true, hd, false);
  }

  private static NpcTargetSnapshot bale(final int placed) { return target(placed, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false); }

  @Test void scopeSeparatesBaleFromGhostAndSameCutTwins() {
    final var bale = bale(3);
    final var ghost = target(6, 6, 624, 611, 0, MODEL, TIM, VERIFIED_RETAIL, false);
    final var offline = target(null, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false);
    final var global = NpcRule.forTarget("global", GLOBAL_APPEARANCE, bale, null, null);
    final var scene = NpcRule.forTarget("bale", SCENE, offline, null, null);
    final var placed = NpcRule.forTarget("one", PLACED_ACTOR, bale, null, null);
    assertThrows(IllegalArgumentException.class, () -> NpcRule.forTarget("offline", PLACED_ACTOR, offline, null, null));
    final var rules = List.of(global, scene, placed);
    assertEquals("one", NpcResolver.resolve(bale, rules).winner());
    assertEquals("bale", NpcResolver.resolve(bale(5), rules).winner());
    assertEquals("global", NpcResolver.resolve(ghost, rules).winner());
    assertEquals("global", NpcResolver.resolve(target(3, 3, 66, 203, 1, MODEL, TIM, VERIFIED_RETAIL, false), rules).winner());
    assertEquals("global", NpcResolver.resolve(target(3, 3, 66, 206, 0, MODEL, TIM, VERIFIED_RETAIL, false), rules).winner());
    assertEquals(NO_MATCH, NpcResolver.resolve(target(3, 3, 66, 203, 0, MODEL, "5".repeat(64), VERIFIED_RETAIL, false), rules).outcome());
  }

  @Test void supersetWinsButOverlappingIncomparableRulesFailClosed() {
    final var base = NpcRule.forTarget("base", SCENE, target(null, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false), null, null);
    final var withScene = narrow(base, "scene", NpcRule.Key.SCENE, "0");
    final var withIndex = narrow(base, "index", NpcRule.Key.MODEL_INDEX, "3");
    assertEquals("scene", NpcResolver.resolve(bale(3), List.of(withScene, base)).winner());
    final var conflict = NpcResolver.resolve(bale(3), List.of(withScene, base, withIndex));
    assertEquals(CONFLICT, conflict.outcome());
    assertEquals(List.of("base", "index", "scene"), conflict.matching());
    assertNull(conflict.winner());
    assertThrows(IllegalArgumentException.class, () -> new NpcRegistry.Revision(1, false, List.of(withScene, withIndex)));
  }

  @Test void aTimHeaderAloneDoesNotProveRetailTexture() {
    final byte[] tim = java.nio.ByteBuffer.allocate(22).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      .putInt(0x10).putInt(2).putInt(14).putInt(0).putShort((short)1).putShort((short)1).array();
    assertTrue(NpcTargetSnapshot.validRetailTim(tim));
    assertFalse(NpcTargetSnapshot.validRetailTim(java.util.Arrays.copyOf(tim, 20)));
    final byte[] padded = java.util.Arrays.copyOf(tim, 28);
    padded[8] = 16;
    assertTrue(NpcTargetSnapshot.validRetailTim(padded));
    padded[27] = 1;
    assertFalse(NpcTargetSnapshot.validRetailTim(padded));
    tim[4] = 10; // CLUT flag set, but there is only one block.
    assertFalse(NpcTargetSnapshot.validRetailTim(tim));
  }

  private static NpcRule narrow(final NpcRule base, final String id, final NpcRule.Key key, final String value) {
    final var qualifiers = new TreeMap<>(base.qualifiers());
    qualifiers.put(key, value);
    return new NpcRule(id, SCENE, MODEL, TIM, qualifiers, null, null);
  }

  @Test void reservationsAndUnverifiedProvenanceOverrideEveryRule() {
    final var rule = NpcRule.forTarget("global", GLOBAL_APPEARANCE, bale(3), null, null);
    for(final var provenance : List.of(MISSING_MODEL, MISSING_TIM, EXTERNAL_TEXTURE, OVERLAY)) {
      assertEquals(INELIGIBLE, NpcResolver.resolve(target(3, 3, 66, 203, 0, MODEL, TIM, provenance, false), List.of(rule)).outcome());
    }
    assertEquals(INELIGIBLE, NpcResolver.resolve(bale(0), List.of(rule)).outcome());
    assertEquals(INELIGIBLE, NpcResolver.resolve(target(3, 16, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false), List.of(rule)).outcome());
    assertEquals(INELIGIBLE, NpcResolver.resolve(target(3, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, true), List.of(rule)).outcome());
    assertEquals(9, FieldFamilyCatalog.all().size());
    for(final var family : FieldFamilyCatalog.all()) for(final var form : family.forms()) {
      assertFalse(target(3, 3, 66, 203, 0, form.modelSha256(), TIM, VERIFIED_RETAIL, false).eligible());
      for(final String alias : form.alternateModelSha256()) assertFalse(target(3, 3, 66, 203, 0, alias, TIM, VERIFIED_RETAIL, false).eligible());
    }
    final var row = new NativeActorCatalog.Row("Offline field fixture", "Field", "model", "texture", 3, -1,
      new NativeActors.Scene("field", 1, 1, 66, -1, -1, -1), "available", 203, 0);
    assertTrue(NativeActorCatalog.npcTarget(row, MODEL, TIM).eligible());
    for(final String hash : List.of("0fc981d7da33af7e4953ca88ef937cc6c4e3c0dacf0e8303925140221dfe9317",
      "8b10b09677ed27b9ed65a0d92989ac0b40496ecb1bace57b372b82fbe4e1866e",
      "ddc09e178c39add18bac53ce04b066088aa6b459b58062c4592f5134b3013c84",
      FeyrbrandSkin.NATIVE_SHA, UrobolusFieldHdModel.FIELD_NATIVE_SHA,
      FruegelMod.ARMED_NATIVE_SHA, FruegelMod.UNARMED_NATIVE_SHA)) {
      assertFalse(target(3, 3, 66, 203, 0, hash, TIM, VERIFIED_RETAIL, false).eligible(), hash);
      assertFalse(NativeActorCatalog.npcTarget(row, hash, TIM).eligible(), hash);
    }
  }

  @Test void publishRollbackAndTamperChecksKeepPriorRevision() throws IOException {
    final Path directory = Files.createDirectories(this.state.resolve(NpcRegistry.DIRECTORY).resolve("test-npc"));
    final Path manifest = directory.resolve("manifest.json");
    final String contents = "{\"schema\":\"npc-dry-run-package-v1\",\"id\":\"test-npc\"}";
    Files.writeString(manifest, contents);
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, bale(3), "test-npc", NativeAssetIdentity.hash(Files.readAllBytes(manifest)));
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    assertEquals(List.of(rule), NpcRegistry.read(this.state).current().rules());
    assertThrows(IOException.class, () -> NpcRegistry.publish(this.state, 0, old -> NpcRegistry.EMPTY));
    Files.writeString(manifest, contents + '\n');
    assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
    assertThrows(IOException.class, () -> NpcRegistry.publish(this.state, 1, old -> old));
    Files.writeString(manifest, contents);
    final var rollback = NpcRegistry.rollback(this.state, 1);
    assertEquals(2, rollback.current().number());
    assertTrue(rollback.current().rules().isEmpty());
    assertEquals(List.of(rule), rollback.previous().rules());
    assertEquals(rollback, NpcRegistry.read(this.state));
    final Path registry = this.state.resolve(NpcRegistry.DIRECTORY).resolve("npc-replacements-v1.json");
    Files.writeString(registry, Files.readString(registry).replace("npc-replacements-v1", "wrong-schema"));
    UserNpcReplacement.activate(this.state, true);
    assertFalse(UserNpcReplacement.hasActiveRules());
    assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
  }

  @Test void hashValidMalformedRegistryDisablesPreviouslyActiveNpcRules() throws IOException {
    final var rule = NpcRule.forTarget("valid-rule", GLOBAL_APPEARANCE, bale(3), null, null);
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    final Path file = this.state.resolve(NpcRegistry.DIRECTORY).resolve("npc-replacements-v1.json");
    final String valid = Files.readString(file);
    final var gson = new Gson();
    final String invalidId = gson.toJson(rule).replace("\"valid-rule\"", "\"BAD ID\"");
    for(final String payload : List.of("{\"current\":{\"number\":0,\"disabled\":false}}",
      "{\"current\":{\"number\":0,\"disabled\":false,\"rules\":[" + invalidId + "]}}")) {
      Files.writeString(file, valid);
      UserNpcReplacement.activate(this.state, true);
      assertTrue(UserNpcReplacement.hasActiveRules());

      Files.writeString(file, gson.toJson(Map.of("schema", "npc-replacements-v1", "payload", payload,
        "sha256", NativeAssetIdentity.hash(payload.getBytes(StandardCharsets.UTF_8)))));
      final IOException error = assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
      assertInstanceOf(RuntimeException.class, error.getCause());
      assertDoesNotThrow(() -> UserNpcReplacement.activate(this.state, true));
      assertFalse(UserNpcReplacement.hasActiveRules());
    }
  }

  @Test void dryRunDiscardsReceiptOnSwapAndReloadAndNativeDoesNotReadState() throws IOException {
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, bale(3), null, null);
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    UserNpcReplacement.activate(this.state.resolve("not-even-an-existing-directory"), false);
    assertFalse(UserNpcReplacement.hasActiveRules());
    UserNpcReplacement.activate(this.state, true);
    assertTrue(UserNpcReplacement.hasActiveRules());
    final Object scene = new Object();
    frame(scene, bale(3));
    assertEquals(USE_DEFAULT, NpcRegistry.lastReceipt(this.state).decision().outcome());
    UserNpcReplacement.invalidatePlacement(scene, 3);
    assertNull(NpcRegistry.lastReceipt(this.state));
    frame(scene, target(3, 4, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false));
    assertNull(NpcRegistry.lastReceipt(this.state));
    frame(scene, bale(3));
    assertEquals("rule", NpcRegistry.lastReceipt(this.state).decision().winner());
    UserNpcReplacement.invalidateScene(scene);
    assertNull(NpcRegistry.lastReceipt(this.state));
    frame(new Object(), bale(3));
    assertNotNull(NpcRegistry.lastReceipt(this.state));
    NpcRegistry.publish(this.state, 1, old -> new NpcRegistry.Revision(1, true, old.rules()));
    UserNpcReplacement.activate(this.state, true);
    assertFalse(UserNpcReplacement.hasActiveRules());
    assertNull(NpcRegistry.lastReceipt(this.state));
  }

  private static void frame(final Object scene, final NpcTargetSnapshot target) {
    UserNpcReplacement.beginFrame();
    UserNpcReplacement.observe(scene, target);
    UserNpcReplacement.finishFrame();
  }

  @Test void npcRegistryDoesNotChangeAnyPartySelectionPath() throws IOException {
    Files.writeString(this.state.resolve(".hd-state-v1"), "sc-hd-m3-2b");
    final Path root = Files.createDirectory(UserBattleReplacement.root(this.state));
    final var markers = new TreeMap<Path, String>();
    for(final var character : BattleCharacters.ALL) {
      assertNull(UserBattleReplacement.selected(this.state, character.id()));
      markers.put(root.resolve(UserBattleReplacement.selectionName(character.id())), "battle-" + character.id());
    }
    for(final String character : UserFieldReplacement.characters()) {
      assertNull(UserFieldReplacement.selected(this.state, character));
      markers.put(root.resolve(UserFieldReplacement.selectionName(character)), "field-" + character);
    }
    assertEquals(18, markers.size());
    for(final var marker : markers.entrySet()) Files.writeString(marker.getKey(), marker.getValue());
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, bale(3), null, null);
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    UserNpcReplacement.activate(this.state, true);
    frame(new Object(), bale(3));
    NpcRegistry.rollback(this.state, 1);
    for(final var marker : markers.entrySet()) assertEquals(marker.getValue(), Files.readString(marker.getKey()));
    try(final var entries = Files.list(root)) {
      assertEquals(markers.keySet(), new java.util.HashSet<>(entries.toList()));
    }
  }

  @Test @Tag("filesystem-privilege") void linkedNpcManifestIsRejected() throws IOException {
    final Path pkg = Files.createDirectories(this.state.resolve(NpcRegistry.DIRECTORY).resolve("test-npc"));
    final Path target = Files.writeString(this.state.resolve("manifest.json"),
      "{\"schema\":\"npc-dry-run-package-v1\",\"id\":\"test-npc\"}");
    final Path manifest = pkg.resolve("manifest.json");
    try {
      Files.createSymbolicLink(manifest, target);
    } catch(final java.nio.file.FileSystemException unavailable) {
      org.junit.jupiter.api.Assumptions.abort("Host could not create the file symlink: " + unavailable.getReason());
    }
    assertThrows(IOException.class, () -> NpcRegistry.packages(this.state));
  }

  private legend.game.npc.NpcAnalysisProfile profile() {
    final var drivers = new TreeMap<String, Integer>();
    for(final String role : new java.util.TreeSet<>(legend.game.npc.NpcAnalysisProfile.ROLES)) {
      drivers.put(role, drivers.size());
    }
    final var jointDrivers = java.util.stream.IntStream.range(0, 45).mapToObj(index -> index % 15).toList();
    return new legend.game.npc.NpcAnalysisProfile(legend.game.npc.NpcAnalysisProfile.VERSION, MODEL, MODEL, 15, MODEL, MODEL, 0,
      legend.game.npc.NpcAnalysisProfile.Disposition.MANUALLY_CONFIRMED, drivers, List.of(), jointDrivers);
  }

  @Test void analysisPackagePinsAreSharedByStudioAndPlayer() throws IOException {
    final byte[] glb = {1, 2, 3};
    final var pkg = NpcRegistry.installAnalysis(this.state, "analysis", this.profile(), glb);
    final Path dir = this.state.resolve(NpcRegistry.DIRECTORY).resolve(pkg.id());
    final Path source = dir.resolve("source.glb");
    assertEquals(this.profile(), NpcRegistry.packages(this.state).getFirst().profile());
    assertThrows(IOException.class, () -> NpcRegistry.installAnalysis(this.state, pkg.id(), this.profile(), glb));
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, bale(3), pkg.id(), pkg.sha256());
    final var payload = NpcRegistry.loadForRendering(this.state, rule);
    assertArrayEquals(glb, payload.sourceGlb());
    assertEquals(this.profile(), payload.profile());
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    final var target = bale(3);
    final var preview = NpcResolver.resolve(target, NpcRegistry.read(this.state).current().activeRules());
    UserNpcReplacement.activate(this.state, true);
    frame(new Object(), target);
    assertEquals(preview, NpcRegistry.lastReceipt(this.state).decision());
    assertEquals(NpcResolver.Outcome.DRY_RUN_MATCH, preview.outcome());
    assertEquals(target, NpcRegistry.lastReceipt(this.state).target());

    Files.write(source, new byte[] {4, 5, 6});
    assertThrows(IOException.class, () -> NpcRegistry.loadForRendering(this.state, rule));
    assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
    UserNpcReplacement.activate(this.state, false);
    assertFalse(UserNpcReplacement.hasActiveRules());
    UserNpcReplacement.activate(this.state, true);
    assertFalse(UserNpcReplacement.hasActiveRules());
    Files.delete(source);
    assertThrows(IOException.class, () -> NpcRegistry.packages(this.state));
    Files.write(source, glb);
    Files.writeString(dir.resolve("unlisted.json"), "{}");
    assertThrows(IOException.class, () -> NpcRegistry.packages(this.state));
    Files.delete(dir.resolve("unlisted.json"));
    Files.writeString(dir.resolve("profile.json"), "{}");
    assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
  }

  @Test void confirmationBindsEvidenceAxisAndReanalyzedDrivers() throws IOException {
    final var gson = new Gson();
    final var drivers = this.profile().drivers();
    final var file = this.state.resolve("confirm.json");
    final String axis = "left-negative-x";
    Files.writeString(file, gson.toJson(new StudioNpcAnalysisCommand.Confirmation(MODEL, axis, drivers, List.of())));
    assertThrows(IOException.class, () -> StudioNpcAnalysisCommand.readConfirmation(file.toString(), TIM, axis, gson));
    assertThrows(IOException.class, () -> StudioNpcAnalysisCommand.readConfirmation(file.toString(), MODEL, "left-positive-x", gson));
    Files.writeString(file, gson.toJson(Map.of("evidenceSha", MODEL, "drivers", drivers, "retainedParts", List.of())));
    assertEquals(drivers, StudioNpcAnalysisCommand.readConfirmation(file.toString(), MODEL, axis, gson).drivers());
    final var changed = new TreeMap<>(drivers);
    changed.put("LeftHand", drivers.get("RightHand"));
    changed.put("RightHand", drivers.get("LeftHand"));
    final var proposal = new StudioNpcAnalyzer.Assignment(drivers, 0, new StudioNpcAnalyzer.Features(0, 0, 0, 0, 0));
    final var result = new StudioNpcAnalyzer.Result(StudioNpcAnalyzer.Outcome.MANUAL_CONFIRMATION, proposal, null, List.of(), Map.of());
    final var error = assertThrows(IOException.class, () -> StudioNpcAnalyzer.profile(new byte[0], new double[0][][],
      null, 0, result, changed, List.of(), MODEL, null));
    assertTrue(error.getMessage().contains("corrected assignment"));
  }

  @Test void wrongNativeModelIsRejectedAtPublishAndLoad() throws IOException {
    final var pkg = NpcRegistry.installAnalysis(this.state, "analysis", this.profile(), new byte[]{1});
    final var other = target(3, 3, 66, 203, 0, SCRIPT, TIM, VERIFIED_RETAIL, false);
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, other, pkg.id(), pkg.sha256());
    assertThrows(IOException.class, () -> NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule))));
    assertThrows(IOException.class, () -> NpcRegistry.loadForRendering(this.state, rule));
    assertEquals(NpcRegistry.EMPTY, NpcRegistry.read(this.state).current());
  }

  @Test void liveWinnerHonoursScopeNativeBypassAndExistingOwners() throws IOException {
    final var pkg = NpcRegistry.installAnalysis(this.state, "analysis", this.profile(), new byte[]{1});
    final var actor = bale(3);
    final var rule = NpcRule.forTarget("specific", PLACED_ACTOR, actor, pkg.id(), pkg.sha256());
    NpcRegistry.publish(this.state, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    final var model = new Model124("fixture");
    model.nativeModelSha256 = MODEL;
    UserNpcReplacement.activate(this.state, false);
    assertNull(UserNpcReplacement.winner(actor));
    assertFalse(UserNpcReplacement.watches(model));
    UserNpcReplacement.activate(this.state, true);
    assertEquals(rule, UserNpcReplacement.winner(actor));
    assertNull(UserNpcReplacement.winner(bale(4)));
    assertNull(UserNpcReplacement.winner(target(null, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, false)));
    assertTrue(UserNpcReplacement.watches(model));
    UserNpcReplacement.submitHd(model);
    assertFalse(UserNpcReplacement.watches(model));
    UserNpcReplacement.beginFrame();
    assertTrue(UserNpcReplacement.watches(model));
    UserNpcReplacement.submitNpc(model);
    assertFalse(UserNpcReplacement.watches(model));
    assertTrue(NpcTargetSnapshot.reservedModel(legend.game.submap.fieldparty.FieldPartyModel.LLOYD_CLOAKED.nativeSha()));
  }

  /** A release folder and catalog holding one built-in batch, made the way the batch tool makes them. */
  private com.google.gson.JsonObject release(final Path root, final String batch, final NpcRule.Scope scope, final byte[] glb) throws IOException {
    final Path author = Files.createDirectories(this.state.resolve("author-" + batch));
    final var pkg = NpcRegistry.installAnalysis(author, batch + "-body", this.profile(), glb);
    final Path folder = Files.createDirectories(root.resolve("assets/npc/" + batch));
    Files.move(author.resolve(NpcRegistry.DIRECTORY).resolve(pkg.id()), folder.resolve(pkg.id()));
    final var assets = new com.google.gson.JsonObject();
    for(final String name : List.of("manifest.json", "profile.json", "source.glb")) {
      assets.addProperty("assets/npc/" + batch + '/' + pkg.id() + '/' + name, "manifest.json".equals(name) ? pkg.sha256() : "0".repeat(64));
    }
    final var rules = new com.google.gson.JsonArray();
    rules.add(new Gson().toJsonTree(NpcRule.forTarget(batch, scope, bale(3), pkg.id(), pkg.sha256())));
    final var batches = new com.google.gson.JsonObject();
    batches.add(batch, rules);
    final var catalog = new com.google.gson.JsonObject();
    catalog.add("assets", assets);
    catalog.add("npc_batches", batches);
    return catalog;
  }

  @Test void shippedCatalogDeclaresTheThreeFarmers() throws IOException {
    try(final var in = legend.game.release.ReleaseRuntime.class.getResourceAsStream("release-catalog-v1.json")) {
      final var catalog = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
      final var ids = BuiltInNpcs.read(this.state, catalog).rules().stream().map(NpcRule::id).toList();
      assertTrue(ids.containsAll(List.of("farmer-olive", "farmer-plum", "farmer-umber")), ids.toString());
      catalog.remove("npc_batches");
      assertTrue(BuiltInNpcs.read(this.state, catalog).rules().isEmpty());
    }
  }

  @Test void builtInNpcsNeedNoUserFilesAndStayOutOfNativeMode() throws IOException {
    final Path root = this.state.resolve("release");
    final Path user = Files.createDirectory(this.state.resolve("user"));
    final byte[] glb = {7, 8, 9};
    final var builtIn = BuiltInNpcs.read(root, this.release(root, "batch", GLOBAL_APPEARANCE, glb));
    final var model = new Model124("fixture");
    model.nativeModelSha256 = MODEL;

    UserNpcReplacement.activate(user, false, builtIn);
    assertFalse(UserNpcReplacement.hasActiveRules());
    assertFalse(UserNpcReplacement.watches(model));
    assertNull(UserNpcReplacement.winner(bale(3)));

    UserNpcReplacement.activate(user, true, builtIn);
    assertTrue(UserNpcReplacement.watches(model));
    final var winner = UserNpcReplacement.winner(bale(3));
    assertEquals("batch", winner.id());
    assertArrayEquals(glb, UserNpcReplacement.load(winner).sourceGlb());
    assertNull(UserNpcReplacement.winner(target(3, 3, 66, 203, 0, MODEL, "5".repeat(64), VERIFIED_RETAIL, false)));
    assertNull(UserNpcReplacement.winner(target(3, 3, 66, 203, 0, MODEL, TIM, VERIFIED_RETAIL, true)));
    assertFalse(UserNpcReplacement.drewNpc(model));
    UserNpcReplacement.submitNpc(model);
    assertTrue(UserNpcReplacement.drewNpc(model));
    frame(new Object(), bale(3));
    try(final var files = Files.list(user)) {
      assertEquals(0, files.count(), "Built-in NPCs must not write into the user's state");
    }

    Files.write(root.resolve("assets/npc/batch/batch-body/source.glb"), new byte[]{1});
    assertThrows(IOException.class, () -> UserNpcReplacement.load(winner));
  }

  @Test void anyMatchingUserRuleBeatsAMoreSpecificBuiltInOne() throws IOException {
    final Path root = this.state.resolve("release");
    final var builtIn = BuiltInNpcs.read(root, this.release(root, "batch", PLACED_ACTOR, new byte[]{1}));
    final Path user = Files.createDirectory(this.state.resolve("user"));
    final byte[] mine = {5, 5};
    final var pkg = NpcRegistry.installAnalysis(user, "mine", this.profile(), mine);
    final var rule = NpcRule.forTarget("mine", GLOBAL_APPEARANCE, bale(3), pkg.id(), pkg.sha256());
    NpcRegistry.publish(user, 0, old -> new NpcRegistry.Revision(0, false, List.of(rule)));
    UserNpcReplacement.activate(user, true, builtIn);
    assertEquals(rule, UserNpcReplacement.winner(bale(3)));
    assertArrayEquals(mine, UserNpcReplacement.load(rule).sourceGlb());
    final Object scene = new Object();
    frame(scene, bale(3));
    assertEquals("mine", NpcRegistry.lastReceipt(user).decision().winner());

    // "Use default" keeps the original actor, as it did before any NPC shipped.
    NpcRegistry.publish(user, 1, old -> new NpcRegistry.Revision(1, false, List.of(NpcRule.forTarget("mine", GLOBAL_APPEARANCE, bale(3), null, null))));
    UserNpcReplacement.activate(user, true, builtIn);
    assertNull(UserNpcReplacement.winner(bale(3)));

    // Turning the user's rules off, or damaging them, returns to the release's NPC.
    NpcRegistry.publish(user, 2, old -> new NpcRegistry.Revision(2, true, old.rules()));
    UserNpcReplacement.activate(user, true, builtIn);
    assertEquals("batch", UserNpcReplacement.winner(bale(3)).id());
    Files.writeString(user.resolve(NpcRegistry.DIRECTORY).resolve("npc-replacements-v1.json"), "{}");
    UserNpcReplacement.activate(user, true, builtIn);
    assertEquals("batch", UserNpcReplacement.winner(bale(3)).id());
  }

  @Test void moreBatchesAreDataOnlyAndBadCatalogEntriesAreRejected() throws IOException {
    final Path root = this.state.resolve("release");
    final var catalog = this.release(root, "first", GLOBAL_APPEARANCE, new byte[]{1});
    final var second = this.release(root, "second", SCENE, new byte[]{2});
    second.getAsJsonObject("assets").entrySet().forEach(e -> catalog.getAsJsonObject("assets").add(e.getKey(), e.getValue()));
    catalog.getAsJsonObject("npc_batches").add("second", second.getAsJsonObject("npc_batches").get("second"));
    final var both = BuiltInNpcs.read(root, catalog);
    UserNpcReplacement.activate(Files.createDirectory(this.state.resolve("user")), true, both);
    assertEquals("second", UserNpcReplacement.winner(bale(3)).id());
    assertArrayEquals(new byte[]{2}, UserNpcReplacement.load(UserNpcReplacement.winner(bale(3))).sourceGlb());
    assertEquals("first", UserNpcReplacement.winner(target(6, 6, 624, 611, 0, MODEL, TIM, VERIFIED_RETAIL, false)).id());

    final var duplicate = catalog.deepCopy();
    duplicate.getAsJsonObject("npc_batches").getAsJsonArray("first").add(duplicate.getAsJsonObject("npc_batches").getAsJsonArray("first").get(0));
    assertThrows(IOException.class, () -> BuiltInNpcs.read(root, duplicate));
    final var unpinned = catalog.deepCopy();
    unpinned.getAsJsonObject("assets").addProperty("assets/npc/first/first-body/manifest.json", "1".repeat(64));
    assertThrows(IOException.class, () -> BuiltInNpcs.read(root, unpinned));
    final var reserved = catalog.deepCopy();
    reserved.getAsJsonObject("npc_batches").getAsJsonArray("first").get(0).getAsJsonObject().addProperty("modelSha", FeyrbrandSkin.NATIVE_SHA);
    assertThrows(IOException.class, () -> BuiltInNpcs.read(root, reserved));
  }

  @Test void repinnedMalformedProfileCannotBindOverlappingDrivers() throws IOException {
    final var pkg = NpcRegistry.installAnalysis(this.state, "analysis", this.profile(), new byte[]{1});
    final var dir = this.state.resolve(NpcRegistry.DIRECTORY).resolve(pkg.id());
    final var profile = dir.resolve("profile.json");
    final var manifest = dir.resolve("manifest.json");
    final var tree = com.google.gson.JsonParser.parseString(Files.readString(profile)).getAsJsonObject();
    tree.getAsJsonObject("drivers").addProperty("LeftFoot", this.profile().drivers().get("RightFoot"));
    Files.writeString(profile, tree.toString());
    final var pins = com.google.gson.JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
    pins.getAsJsonObject("files").addProperty("profile.json", NativeAssetIdentity.hash(Files.readAllBytes(profile)));
    Files.writeString(manifest, pins.toString());
    final var rule = NpcRule.forTarget("rule", PLACED_ACTOR, bale(3), pkg.id(), NativeAssetIdentity.hash(Files.readAllBytes(manifest)));
    final var error = assertThrows(IOException.class, () -> NpcRegistry.loadForRendering(this.state, rule));
    assertTrue(error.getMessage().contains("Malformed NPC NpcAnalysisProfile"));
  }

  @Test void maskHandoffPreservesRetainedPartsAndRestoresOnFailure() {
    final var base = this.profile();
    final var profile = new NpcAnalysisProfile(base.version(), MODEL, MODEL, 17, MODEL, MODEL, 0, base.disposition(),
      base.drivers(), List.of(15, 16), base.jointDrivers());
    final var draw = new NpcFieldDraw(profile);
    final var model = new Model124("npc");
    model.nativeModelSha256 = MODEL;
    model.modelParts_00 = new ModelPart10[17];
    model.partInvisible_f4 = 1L << 16;
    final var live = new NpcTargetSnapshot(3, 3, 1, 203, 0, 66, 0, SCRIPT, MODEL, TIM, VERIFIED_RETAIL, false, false, false);
    final Runnable nativeOnly = () -> assertEquals(1L << 16, model.partInvisible_f4);
    assertTrue(draw.render(model, live, () -> true, () -> assertEquals(0x17fffL, model.partInvisible_f4)));
    nativeOnly.run();
    assertThrows(IllegalStateException.class, () -> draw.render(model, live, () -> true, () -> { throw new IllegalStateException(); }));
    nativeOnly.run();
    assertFalse(draw.render(model, live, () -> false, nativeOnly));
    final var reserved = new NpcTargetSnapshot(3, 3, 1, 203, 0, 66, 0, SCRIPT, MODEL, TIM, VERIFIED_RETAIL, false, false, true);
    assertFalse(draw.render(model, reserved, () -> fail("Reserved actor"), nativeOnly));
    model.partInvisible_f4 |= 1;
    assertFalse(draw.render(model, live, () -> fail("Partial hide"), () -> assertEquals(0x10001L, model.partInvisible_f4)));
    model.partInvisible_f4 = 1L << 16;
    assertFalse(draw.render(model, live, () -> { throw new IOException("injected submission failure"); }, nativeOnly));
    assertFalse(draw.render(model, live, () -> fail("Failed instance retried"), nativeOnly));
    assertTrue(new NpcFieldDraw(profile).render(model, live, () -> true, () -> assertEquals(0x17fffL, model.partInvisible_f4)));
  }

  @Test void lateDrawFailureRestoresNativeMaskWithoutQuarantiningSibling() {
    final var base = this.profile();
    final var profile = new NpcAnalysisProfile(base.version(), MODEL, MODEL, 17, MODEL, MODEL, 0, base.disposition(),
      base.drivers(), List.of(15, 16), base.jointDrivers());
    final var first = new NpcFieldDraw(profile);
    final var sibling = new NpcFieldDraw(profile);
    final var model = new Model124("npc");
    model.nativeModelSha256 = MODEL;
    model.modelParts_00 = new ModelPart10[17];
    model.partInvisible_f4 = 1L << 16;
    final var target = new NpcTargetSnapshot(3, 3, 1, 203, 0, 66, 0, SCRIPT, MODEL, TIM, VERIFIED_RETAIL, false, false, false);
    final var otherTarget = new NpcTargetSnapshot(4, 4, 1, 203, 0, 66, 0, SCRIPT, MODEL, TIM, VERIFIED_RETAIL, false, false, false);
    assertTrue(first.render(model, target, () -> true, () -> assertEquals(0x17fffL, model.partInvisible_f4)));
    first.onDrawFailure(new IllegalStateException("injected draw failure after submission"));
    assertTrue(first.failed());
    assertFalse(first.render(model, target, () -> fail("Quarantined body queued"), () -> assertEquals(1L << 16, model.partInvisible_f4)));
    assertTrue(sibling.render(model, otherTarget, () -> true, () -> assertEquals(0x17fffL, model.partInvisible_f4)));
    assertFalse(sibling.failed());
    assertEquals(1L << 16, model.partInvisible_f4);
  }

  @Test void branchAndBoundMatchesUnprunedSearchIncludingTiedHands() {
    final int[][] positions = {{0,0}, {0,-20}, {0,-40}, {7,5}, {7,25}, {7,45}, {-7,5}, {-7,25}, {-7,45},
      {16,-25}, {22,-10}, {25,3}, {-16,-25}, {-22,-10}, {-25,3}, {25,3}};
    for(final int extraOffset : List.of(0, 4)) {
      final var origins = new Vector3d[positions.length];
      final var surfaces = new Vector3d[positions.length][];
      final var clip = new StudioNativeReference.NativeClip();
      clip.partCount = positions.length;
      clip.poses = new short[1][positions.length][6];
      for(int i = 0; i < positions.length; i++) {
        final int x = positions[i][0] + (i == 15 ? extraOffset : 0);
        origins[i] = new Vector3d(x, positions[i][1], 0);
        surfaces[i] = new Vector3d[]{origins[i]};
        clip.poses[0][i][3] = (short)x;
        clip.poses[0][i][4] = (short)positions[i][1];
      }
      final var search = new StudioNpcAnalyzer.Search(origins, surfaces, 100, List.of(clip), true);
      final var costs = new java.util.ArrayList<Double>();
      enumerateAssignments(search, 0, 0, costs);
      costs.sort(Double::compare);
      assertTrue(costs.size() > 2);
      search.visit(0, 0, 0);
      assertFalse(search.exhausted);
      assertEquals(costs.get(0), search.best.cost(), 1e-12);
      assertEquals(costs.get(1), search.second.cost(), 1e-12);
      if(extraOffset == 0) assertEquals(search.best.cost(), search.second.cost());
    }
  }

  private static void enumerateAssignments(final StudioNpcAnalyzer.Search search, final int role, final int used,
                                           final List<Double> costs) {
    final int[] parents = {-1,0,1,0,3,4,0,6,7,1,9,10,1,12,13};
    if(role == parents.length) {
      costs.add(search.assignment().cost());
      return;
    }
    for(int part = 0; part < search.origins.length; part++) {
      if((used & 1 << part) != 0 || role > 0 && !search.plausible(role, search.chosen[parents[role]], part)) continue;
      search.chosen[role] = part;
      enumerateAssignments(search, role + 1, used | 1 << part, costs);
    }
  }

  @Test @Tag("filesystem-privilege") void linkedNpcPayloadIsRejectedEvenWithThePinnedBytes() throws IOException {
    final byte[] glb = {1, 2, 3};
    final var pkg = NpcRegistry.installAnalysis(this.state, "analysis", this.profile(), glb);
    final Path payload = this.state.resolve(NpcRegistry.DIRECTORY).resolve(pkg.id()).resolve("source.glb");
    final Path target = Files.write(this.state.resolve("source.glb"), glb);
    Files.delete(payload);
    try {
      Files.createSymbolicLink(payload, target);
    } catch(final java.nio.file.FileSystemException unavailable) {
      org.junit.jupiter.api.Assumptions.abort("Host could not create the file symlink: " + unavailable.getReason());
    }
    assertThrows(IOException.class, () -> NpcRegistry.packages(this.state));
  }

  @Test @Tag("filesystem-junction") void linkedNpcRootAndLinkedPackageAreRejected() throws Exception {
    final Path destination = Files.createDirectory(this.state.resolve("destination"));
    final Path root = this.state.resolve(NpcRegistry.DIRECTORY);
    link(root, destination);
    assertThrows(IOException.class, () -> NpcRegistry.read(this.state));
    Files.delete(root);
    Files.createDirectory(root);
    link(root.resolve("test-npc"), destination);
    assertThrows(IOException.class, () -> NpcRegistry.packages(this.state));
    Files.delete(root.resolve("test-npc"));
  }

  private static void link(final Path link, final Path destination) throws Exception {
    if(System.getProperty("os.name").startsWith("Windows")) {
      final var process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), destination.toString())
        .redirectErrorStream(true).start();
      final String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset());
      assertEquals(0, process.waitFor(), output);
    } else Files.createSymbolicLink(link, destination);
  }
}
