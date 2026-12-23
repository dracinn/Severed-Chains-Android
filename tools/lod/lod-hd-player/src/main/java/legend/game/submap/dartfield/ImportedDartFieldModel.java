package legend.game.submap.dartfield;

import legend.core.gte.MV;
import legend.core.renderer.BufferUsage;
import legend.core.renderer.Mesh;
import legend.core.renderer.MeshObj;
import legend.core.renderer.QueuedModelTmd;
import legend.core.renderer.Texture;
import legend.core.renderer.VertexOrder;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.release.ReleaseRuntime;
import legend.game.submap.fieldparty.FieldAnimationCorrection;
import legend.game.submap.fieldparty.FieldPartyRigSkin;
import legend.game.types.Model124;

import java.nio.file.Path;
import java.util.List;

import static legend.core.GameEngine.RENDERER;
import static legend.game.Graphics.GsGetLw;

/**
 * Runtime renderer for one native field form replaced by a verified imported Dart field package.
 */
public final class ImportedDartFieldModel {
  private final String packageId;
  private final String formId;
  private final boolean userSelected;
  private final FieldPartyRigSkin rig;
  private final List<FieldAnimationCorrection> corrections;
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final MV root = new MV();

  private int activeCut = -1;
  private int activeScene = -1;
  private int activeSlot = -1;
  private boolean drawRecorded;

  public long queuedFrames;
  public long lastSkinNanos;
  public long lastUploadNanos;
  public volatile boolean lastCorrectionApplied;
  /** Sword on the animated native hand part 6 for sword forms, else null. */
  private DartFieldSword sword;
  /** Cut 703 chase only ({@link DartV3ChaseFit}); the sword delta stays null for every other form. */
  private boolean chaseFit;
  private DartFieldSkin.HandDelta swordDelta;
  /** Diagnostics: largest upward correction applied by the chase fit, in native units. */
  public float maxChaseLift;
  public long swordQueuedFrames;
  /** Diagnostics: HD RightHand joint relative to native hand part 6, expressed in part 6's local frame. A constant value means the native sword rides the animated hand rigidly. */
  public final org.joml.Vector3f swordOffset = new org.joml.Vector3f();
  public volatile boolean swordOffsetValid;
  private final MV handWorld = new MV();
  private final org.joml.Vector3f attachScratch = new org.joml.Vector3f();

  ImportedDartFieldModel(
    final String packageId,
    final Path payload,
    final TrellisMeshData data,
    final FieldPartyRigSkin rig,
    final List<FieldAnimationCorrection> corrections,
    final boolean userSelected,
    final String formId
  ) {
    this.packageId = packageId;
    this.formId = formId;
    this.rig = rig;
    this.corrections = List.copyOf(corrections);
    this.userSelected = userSelected;

    if(!this.corrections.isEmpty()) {
      this.rig.setCorrector((skin, mappings, model) -> {
        for(final var corr : this.corrections) {
          if(corr.matchesImportedForm(this.activeCut, this.activeScene, this.activeSlot, model, this.formId)
            && corr.evaluate(FieldAnimationCorrection.keyPosForModel(model), skin, mappings)) {
            this.lastCorrectionApplied = true;
            return;
          }
        }
        skin.clearVisualRootShift();
        this.lastCorrectionApplied = false;
      });
    }

    Texture loaded = null;
    Mesh made = null;
    try {
      loaded = Texture.filteredPng("Imported Dart field base color", payload.resolve("basecolor.png"));
      final int[] adjacency = new int[data.indices().length * 2];
      for(int i = 0; i < data.indices().length; i++) {
        adjacency[i * 2] = data.indices()[i];
        adjacency[i * 2 + 1] = data.indices()[i];
      }
      made = RENDERER.api().makeMesh("Imported Dart field mesh", VertexOrder.TRIANGLES_ADJACENCY, legend.game.combat.trellis.HdLighting.vertices(data), adjacency, true, false, null, BufferUsage.DYNAMIC);
      int offset = 0;
      final int[] sizes = {4, 3, 2, 1, 1, 4, 1};
      for(int i = 0; i < sizes.length; i++) {
        made.attribute(i, offset, sizes[i], 16);
        offset += sizes[i];
      }
      this.object = new MeshObj("Imported Dart field mesh", new Mesh[] {made}, false);
      this.mesh = made;
      this.texture = loaded;
    } catch(final Throwable t) {
      if(made != null) {
        made.delete();
      }
      if(loaded != null) {
        loaded.delete();
      }
      throw t;
    }
  }

  /** Takes ownership of the native sword; it is drawn after the body and released with it. */
  void attachSword(final DartFieldSword nativeSword) {
    if(this.sword != null) {
      nativeSword.delete();
      throw new IllegalStateException("Sword already attached");
    }
    this.sword = nativeSword;
  }

  void enableChaseFit() {
    this.chaseFit = true;
  }

  public boolean hasSword() {
    return this.sword != null;
  }

  private void recordSwordAttachment(final Model124 model) {
    final int joint = this.rig.jointIndex("RightHand");
    if(joint < 0 || model.modelParts_00.length <= 6) {
      this.swordOffsetValid = false;
      return;
    }
    GsGetLw(model.modelParts_00[6].coord2_04, this.handWorld);
    this.attachScratch.set(this.rig.jointPosition(joint));
    this.root.transform(this.attachScratch);
    this.attachScratch.add(this.root.transfer).sub(this.handWorld.transfer);
    new org.joml.Matrix3f(this.handWorld).transpose().transform(this.attachScratch);
    if(!Float.isFinite(this.attachScratch.x) || !Float.isFinite(this.attachScratch.y) || !Float.isFinite(this.attachScratch.z)) {
      this.swordOffsetValid = false;
      return;
    }
    this.swordOffset.set(this.attachScratch);
    this.swordOffsetValid = true;
  }

  public String packageId() {
    return this.packageId;
  }

  /** Field family form this body replaces. */
  public String formId() {
    return this.formId;
  }

  public FieldPartyRigSkin rig() {
    return this.rig;
  }

  public int loadedCorrections() {
    return this.corrections.size();
  }

  public void update(final Model124 model, final int cut, final int scene, final int animation) {
    this.activeCut = cut;
    this.activeScene = scene;
    this.activeSlot = animation;
    this.lastCorrectionApplied = false;
    long start = System.nanoTime();
    this.rig.setMotionSlot(animation);
    this.rig.apply(model, this.mesh.vertices());
    float lift = 0.0f;
    if(this.chaseFit) {
      final float shift = DartV3ChaseFit.lift(model, this.mesh.vertices());
      DartV3ChaseFit.apply(this.mesh.vertices(), shift);
      this.maxChaseLift = Math.max(this.maxChaseLift, -shift);
      final int hand = this.rig.jointIndex("RightHand");
      this.swordDelta = hand < 0 ? null : DartV3ChaseFit.swordDelta(model, this.rig.jointPosition(hand), shift);
      lift = shift;
    }
    if(this.sword != null) {
      // With fingers to hold it, the handle goes into the curled hand; this replaces the chase placement rather than adding to it.
      final var grip = this.rig.swordGrip();
      final var centre = this.sword.gripCentre();
      if(grip != null && centre != null) {
        this.swordDelta = DartFieldSword.gripDelta(model, centre, grip.add(0.0f, lift, 0.0f));
      }
    }
    this.lastSkinNanos = System.nanoTime() - start;
    start = System.nanoTime();
    this.mesh.update();
    this.lastUploadNanos = System.nanoTime() - start;
  }

  public void queue(final Model124 model) {
    this.queue(model, null);
  }

  public void queue(final Model124 model, final Texture nativeTexture) {
    GsGetLw(model.coord2_14, this.root);
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(this.object, this.root, QueuedModelTmd.class).texture(this.texture, 0), model);
    this.queuedFrames++;
    if(this.sword != null) {
      // The HD body is empty-handed and the native hand is hidden, so this is the only sword drawn. As for production
      // Dart V2, it is the HD sword when -Ddartfield.swordProp supplies one and the native sword subset otherwise.
      this.sword.queue(model, nativeTexture, this.swordDelta);
      this.swordQueuedFrames++;
      this.recordSwordAttachment(model);
    }
    if(this.userSelected && !this.drawRecorded) {
      this.drawRecorded = true;
      ReleaseRuntime.recordFieldReplacementDraw(this.packageId);
    }
  }

  public void delete() {
    if(this.sword != null) {
      this.sword.delete();
      this.sword = null;
    }
    this.object.delete();
    this.texture.delete();
  }
}
