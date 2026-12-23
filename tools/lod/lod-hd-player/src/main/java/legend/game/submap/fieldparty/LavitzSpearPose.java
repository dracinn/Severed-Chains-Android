package legend.game.submap.fieldparty;

import legend.core.gte.MV;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import legend.game.types.TmdAnimationFile;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

import static legend.core.MathHelper.psxDegToRad;
import static legend.game.Graphics.vsyncMode_8007a3b8;

/** The authored spear adjustment for the native action first reviewed in cut 656. */
final class LavitzSpearPose {
  private static final String RESOURCE = "/field_party_hd_probe/lavitz-spear/";
  private static final String CLIP = "7e9c0eb4203eec88c305aeb5ad9478cda0835c2f8e2d7adfd0be25d375e67a7f";
  private static final String GO_CLIP = "fd58ece0a90d58a058d3c9ad3c788db28dd51618e784f753036ed7630044ed2e"; // 13 (12 in cut 657)
  // Armed carry actions in the Greham dialogue. Slot numbers are local to this bank.
  private static final Set<String> DIALOGUE_CLIPS = Set.of(
    "eacf95b2b5c1de38c3eed87c4a512d75252e49b538a12af67095d5dfbfcd45fb", // 10, “Both!!” hold
    "c20912cbda14e36479875ec470b47ea98563191015fbbe78263eba8792c6f22d", // 11, reaction
    GO_CLIP, // 13, reaction / cut 657 “Go!!”
    "413fffd09e15302f8546a0a15ac63e645426cbe147672d8ee833b0a97a8c21af", // 14, sustained ready stance
    "8bd8da0545d945b8b9a52a94bbe27df2cc15c5ed4d3c326cb0e9594f0ec51357"  // 16, armed step
  );
  private static final int KEYS = 9;
  private static final int PARTS = 16;
  private static final float POSE_KEY = 6.5f;
  private static final float BLEND_START = 2.0f;
  private static final float GRIP_FULL = 5f;
  private static final float GRIP_RELEASE = 8.5f;
  private static final float GRIP_END = 11.5f;
  private static final Matrix3f NATIVE_AXES = new Matrix3f().scaling(1, -1, -1);

  private record DialoguePose(Quaternionf[] arms, Matrix3f weaponFromHand, Vector3f weaponPositionFromPivot, float shaftGrip) { }

  private final int[] order;
  private final int hand;
  private final int supportHand;
  private final Vector3f palm;
  private final Vector3f supportPalm;
  private final Quaternionf[] deltas;
  private final DialoguePose defaultDialogue;
  private final DialoguePose goDialogue;
  private final Matrix3f[] local;
  private Keyframe0c[][] lastClip;
  private boolean matches;
  private boolean dialogueClip;
  private boolean goClip;
  private float dialogueProgress;
  private float dialogueBlend;
  private float weight;
  private float gripWeight;
  private float previousKey;
  private float releaseKey = GRIP_END;

  LavitzSpearPose(final FieldPartyRigSkin rig, final String sourceSha, final Vector3f loweredGrip) throws IOException {
    final var reference = load("reference.pose.json", rig, sourceSha);
    final var authored = load("authored.pose.json", rig, sourceSha);
    final var authoredGo = load("authored-go.pose.json", rig, sourceSha);
    this.hand = rig.jointIndex("RightHand");
    this.supportHand = rig.jointIndex("LeftHand");
    if(this.hand < 0 || this.supportHand < 0) {
      throw new IOException("Lavitz spear pose requires both hands");
    }
    this.palm = new Vector3f(loweredGrip);
    final var handPivot = rig.pivotOf(this.hand);
    this.supportPalm = new Vector3f(loweredGrip).sub(handPivot).mul(-1, 1, 1).add(rig.pivotOf(this.supportHand));
    this.order = rig.jointOrder();
    final var frames = PoseStudioFieldPose.buildFrames(rig, this.order);
    final var referenceLocal = reference.localRotations(frames);
    final var authoredLocal = authored.localRotations(frames);
    this.deltas = new Quaternionf[rig.joints()];
    this.local = new Matrix3f[rig.joints()];
    for(final int joint : this.order) {
      this.local[joint] = new Matrix3f();
      if(!referenceLocal[joint].equals(authoredLocal[joint], 1e-6f)) {
        final var delta = referenceLocal[joint].transpose().mul(authoredLocal[joint]);
        this.deltas[joint] = new Quaternionf().setFromNormalized(delta).normalize();
      }
    }
    this.defaultDialogue = buildDialoguePose(rig, frames, authored, authoredLocal);
    this.goDialogue = buildDialoguePose(rig, frames, authoredGo, authoredGo.localRotations(frames));
  }

  private DialoguePose buildDialoguePose(
    final FieldPartyRigSkin rig,
    final Matrix3f[] frames,
    final PoseStudioFieldPose authored,
    final Matrix3f[] authoredLocal
  ) throws IOException {
    final var weapon = authored.weapon();
    if(weapon == null || !weapon.visible()) {
      throw new IOException("Lavitz spear pose requires a visible spear");
    }
    final var arms = new Quaternionf[rig.joints()];
    final var authoredWorld = new Matrix3f[rig.joints()];
    for(final int joint : this.order) {
      if(rig.isInSubtree(joint, rig.jointIndex("LeftShoulder")) || rig.isInSubtree(joint, rig.jointIndex("RightShoulder"))) {
        arms[joint] = new Quaternionf().setFromNormalized(authoredLocal[joint]).normalize();
      }
      final int parent = rig.parentOf(joint);
      authoredWorld[joint] = parent < 0 ? authoredLocal[joint] : new Matrix3f(authoredWorld[parent]).mul(authoredLocal[joint]);
    }
    final var handPosition = rig.chainPositions(authoredWorld)[this.hand].div(rig.scale()).add(authored.rootOffset());
    for(final int joint : this.order) {
      if(rig.parentOf(joint) < 0) {
        handPosition.add(rig.pivotOf(joint));
        break;
      }
    }
    final var inverseHand = new Matrix3f(authoredWorld[this.hand]).transpose();
    final float[] angles = weapon.euler();
    final var authoredWeapon = PoseStudioFieldPose.eulerMatrix(angles[0], angles[1], angles[2]);
    final var weaponFromHand = new Matrix3f(inverseHand).mul(authoredWeapon);
    final var weaponPositionFromPivot = inverseHand.transform(new Vector3f(weapon.posM()).sub(handPosition));
    final var handPivot = rig.pivotOf(this.hand);
    final var authoredPalm = authoredWorld[this.hand].transform(new Vector3f(this.palm).sub(handPivot)).add(handPosition);
    final float shaftGrip = authoredPalm.sub(new Vector3f(weapon.posM())).dot(authoredWeapon.getColumn(0, new Vector3f())) * rig.scale();
    return new DialoguePose(arms, weaponFromHand, weaponPositionFromPivot, shaftGrip);
  }

  private static PoseStudioFieldPose load(final String name, final FieldPartyRigSkin rig, final String sourceSha) throws IOException {
    try(final var stream = LavitzSpearPose.class.getResourceAsStream(RESOURCE + name)) {
      if(stream == null) {
        throw new IOException("Missing Lavitz spear pose " + name);
      }
      return PoseStudioFieldPose.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8), name, rig, sourceSha);
    }
  }

  static boolean matchesClip(final TmdAnimationFile animation) {
    return animation != null && approvedClip(clipHash(animation.partTransforms_10));
  }

  private static boolean approvedClip(final String hash) {
    return CLIP.equals(hash) || DIALOGUE_CLIPS.contains(hash);
  }

  private static String clipHash(final Keyframe0c[][] keys) {
    if(keys == null || (keys.length != KEYS && keys.length != 8 && keys.length != 5) || keys[0].length != PARTS) {
      return "";
    }
    // Hash only the PS1 pose data. Different submaps load this clip into different slots.
    final var data = ByteBuffer.allocate(keys.length * PARTS * 12).order(ByteOrder.LITTLE_ENDIAN);
    final float angleUnit = psxDegToRad(1);
    for(final var key : keys) {
      for(final var part : key) {
        data.putShort((short)Math.round(part.rotate_00.x / angleUnit));
        data.putShort((short)Math.round(part.rotate_00.y / angleUnit));
        data.putShort((short)Math.round(part.rotate_00.z / angleUnit));
        data.putShort((short)part.translate_06.x);
        data.putShort((short)part.translate_06.y);
        data.putShort((short)part.translate_06.z);
      }
    }
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data.array()));
    } catch(final NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  void prepare(final Model124 model) {
    final int framesPerKey = Math.round((4 / vsyncMode_8007a3b8) * model.interpolationScale);
    final int subframes = Math.max(1, model.disableInterpolation_a2 ? framesPerKey / 2 : framesPerKey);
    final float key = model.currentKeyframe_94 + (float)model.subFrameIndex / subframes;
    final boolean changedClip = this.lastClip != model.keyframes_90;
    if(this.matches && this.previousKey >= GRIP_RELEASE && (changedClip || key < this.previousKey)) {
      // Finish relaxing the grip across the clip boundary while the same actor still holds the spear.
      this.releaseKey = this.previousKey;
    }
    if(changedClip) {
      this.lastClip = model.keyframes_90;
      final String hash = clipHash(this.lastClip);
      this.matches = CLIP.equals(hash);
      this.dialogueClip = approvedClip(hash);
      this.goClip = GO_CLIP.equals(hash);
    }
    // A script can pause Lavitz's animation for dialogue. Keep the grip for the duration of that hold.
    final float dialogueStep = 1f / (2 * subframes);
    this.dialogueProgress = Math.max(0, Math.min(1, this.dialogueProgress + (this.dialogueClip ? dialogueStep : -dialogueStep)));
    this.dialogueBlend = smooth(this.dialogueProgress);
    this.previousKey = key;
    final float exiting = release(this.releaseKey);
    // Keep the edited forearm and grip through the hold, then release them together.
    final float pose = key < GRIP_RELEASE ? smooth((key - BLEND_START) / (POSE_KEY - BLEND_START)) : release(key);
    final float grip = key < GRIP_RELEASE ? smooth((key - BLEND_START) / (GRIP_FULL - BLEND_START)) : release(key);
    this.weight = Math.max(this.matches ? pose : 0, exiting);
    this.gripWeight = Math.max(Math.max(this.matches ? grip : 0, exiting), this.dialogueBlend);
    this.releaseKey = Math.min(GRIP_END, this.releaseKey + 1f / subframes);
  }

  private static float release(final float key) {
    return smooth((GRIP_END - key) / (GRIP_END - GRIP_RELEASE));
  }

  private static float smooth(final float progress) {
    final float t = Math.max(0, Math.min(1, progress));
    return t * t * (3 - 2 * t);
  }

  void apply(final FieldPartyRigSkin rig, final Matrix3f[] mappings, final Model124 model) {
    if(this.weight == 0 && this.dialogueBlend == 0) {
      return;
    }

    for(final int joint : this.order) {
      final int parent = rig.parentOf(joint);
      if(parent < 0) {
        this.local[joint].set(mappings[joint]);
      } else {
        mappings[parent].transpose(this.local[joint]).mul(mappings[joint]);
      }
    }
    final DialoguePose activeDialogue = this.goClip ? this.goDialogue : this.defaultDialogue;
    final var delta = new Quaternionf();
    final var rotation = new Matrix3f();
    for(final int joint : this.order) {
      final var jointLocal = this.local[joint];
      final var held = activeDialogue.arms()[joint];
      if(this.deltas[joint] != null) {
        final float amount = held == null ? Math.max(this.weight, this.dialogueBlend) : this.weight;
        jointLocal.mul(rotation.set(delta.identity().slerp(this.deltas[joint], amount)));
      }
      if(held != null && this.dialogueBlend > 0) {
        jointLocal.set(delta.setFromNormalized(jointLocal).slerp(held, this.dialogueBlend));
      }
      final int parent = rig.parentOf(joint);
      if(parent < 0) {
        mappings[joint].set(jointLocal);
      } else {
        mappings[parent].mul(jointLocal, mappings[joint]);
      }
    }
  }

  void placeWeapon(final Model124 model, final FieldPartyModel body, final MV handWorld, final MV supportWorld, final MV world) {
    if((this.weight == 0 && this.gripWeight == 0) || !body.jointWorld(this.hand, model, handWorld)) {
      return;
    }
    final DialoguePose activeDialogue = this.goClip ? this.goDialogue : this.defaultDialogue;
    final float scale = world.getColumn(0, new Vector3f()).length();
    final float weaponWeight = Math.max(this.weight, this.dialogueBlend);
    if(weaponWeight > 0) {
      final var rig = body.rig();
      final var targetPosition = handWorld.transform(rig.pivotOf(this.hand).add(activeDialogue.weaponPositionFromPivot())).add(handWorld.transfer);
      final var targetRotation = new Matrix3f(handWorld).scale(1 / rig.scale()).mul(activeDialogue.weaponFromHand()).mul(NATIVE_AXES);
      final var rotation = new Quaternionf().setFromUnnormalized(world);
      final var target = new Quaternionf().setFromUnnormalized(targetRotation);
      world.set(new Matrix3f().set(rotation.slerp(target, weaponWeight)).scale(scale));
      world.transfer.lerp(targetPosition, weaponWeight);
    }
    if(this.gripWeight == 0 || scale < 1e-6f || !body.jointWorld(this.supportHand, model, supportWorld)) {
      return;
    }
    final var right = handWorld.transform(new Vector3f(this.palm)).add(handWorld.transfer);
    final var left = supportWorld.transform(new Vector3f(this.supportPalm)).add(supportWorld.transfer);
    final var acrossHands = left.sub(right);
    if(acrossHands.lengthSquared() < 1e-6f) {
      return;
    }
    final var axis = world.getColumn(0, new Vector3f()).div(scale);
    final float nativeStation = new Vector3f(right).sub(world.transfer).dot(axis) / scale;
    final float station = nativeStation + (activeDialogue.shaftGrip() - nativeStation) * this.gripWeight;
    // Interpolate the grip point, then aim around it. Blending the prop origin lets the shaft slide away from both hands.
    final var contact = new Vector3f(world.transfer).fma(station * scale, axis).lerp(right, this.gripWeight);
    final var aim = new Quaternionf().rotationTo(axis, acrossHands.normalize());
    final var correction = new Quaternionf().slerp(aim, this.gripWeight);
    world.set(new Matrix3f().set(correction).mul(world));
    world.transfer.set(contact).sub(world.transform(new Vector3f(station, 0, 0)));
  }
}
