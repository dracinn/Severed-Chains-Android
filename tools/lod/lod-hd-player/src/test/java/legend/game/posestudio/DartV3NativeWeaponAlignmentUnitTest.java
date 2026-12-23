package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Hermetic unit tests for {@link StudioWeapon}'s palm-crease fallback, hilt-bounds grip offset,
 * and {@link StudioWeapon#snapOriginForTarget(Vector3f, float[])}.
 */
class DartV3NativeWeaponAlignmentUnitTest {
  private static void writeMinimalTrls(final Path path) throws IOException {
    final int vCount = 3, iCount = 3;
    final ByteBuffer b = ByteBuffer.allocate(16 + vCount * 32 + iCount * 4).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x534c5254).putInt(1).putInt(vCount).putInt(iCount);
    // positions (y spans 0..1 to avoid zero-height rejection)
    b.putFloat(0f).putFloat(0f).putFloat(0f);
    b.putFloat(1f).putFloat(1f).putFloat(0f);
    b.putFloat(0f).putFloat(0.5f).putFloat(0.2f);
    // normals
    for(int i = 0; i < vCount; i++) {
      b.putFloat(0f).putFloat(0f).putFloat(1f);
    }
    // uvs
    for(int i = 0; i < vCount; i++) {
      b.putFloat(0f).putFloat(0f);
    }
    // indices
    b.putInt(0).putInt(1).putInt(2);
    Files.write(path, b.array());
  }

  private static void writeTinyPng(final Path path) throws IOException {
    final BufferedImage img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
    ImageIO.write(img, "png", path.toFile());
  }

  private static JsonArray vec3(final double x, final double y, final double z) {
    final JsonArray a = new JsonArray();
    a.add(x);
    a.add(y);
    a.add(z);
    return a;
  }

  private static Path writeV3RigBind(final Path rigDir, final double scale) throws IOException {
    Files.createDirectories(rigDir);
    final JsonObject bind = new JsonObject();
    bind.addProperty("version", 3);
    bind.addProperty("mode", "source_rig_preserve_lengths");
    bind.addProperty("scale", scale);
    final JsonArray names = new JsonArray();
    names.add("RightHand");
    names.add("RightHandMiddle1");
    names.add("LeftHand");
    names.add("LeftHandMiddle1");
    bind.add("joint_names", names);
    final JsonArray pivots = new JsonArray();
    pivots.add(vec3(0.01, 0.55, 0.19));
    pivots.add(vec3(0.03, 0.49, 0.21));
    pivots.add(vec3(0.01, 0.55, -0.19));
    pivots.add(vec3(0.03, 0.49, -0.21));
    bind.add("source_pivots", pivots);
    Files.writeString(rigDir.resolve("bind.json"), bind.toString());
    return rigDir;
  }

  private static Path writeV2RigBind(final Path rigDir, final double scale) throws IOException {
    Files.createDirectories(rigDir);
    final JsonObject bind = new JsonObject();
    bind.addProperty("version", 2);
    bind.addProperty("scale", scale);
    Files.writeString(rigDir.resolve("bind.json"), bind.toString());
    return rigDir;
  }

  @Test
  void derivesPalmCreaseAndHiltGripOffsetWhenAttachOmitsHandPoint(@TempDir final Path tmp) throws Exception {
    final double scale = 1300.0;
    final Path rigDir = writeV3RigBind(tmp.resolve("rig"), scale);
    final Path weaponDir = Files.createDirectories(tmp.resolve("sword"));
    writeMinimalTrls(weaponDir.resolve("mesh.trls"));
    writeTinyPng(weaponDir.resolve("basecolor.png"));

    final JsonObject attach = new JsonObject();
    attach.addProperty("version", 1);
    attach.addProperty("prop", "test-sword");
    attach.addProperty("native_part", 14);
    attach.addProperty("guard_x", 50.0);
    attach.addProperty("tip_x", 876.0);
    attach.addProperty("centre_y", 13.0);
    final JsonObject ext = new JsonObject();
    final JsonArray extX = new JsonArray();
    extX.add(-290.0);
    extX.add(876.0);
    ext.add("X", extX);
    attach.add("extent_native", ext);
    Files.writeString(weaponDir.resolve("attach.json"), attach.toString());

    final StudioWeapon weapon = new StudioWeapon(weaponDir, rigDir, true);
    assertFalse(weapon.hasExplicitHandPoint);
    assertEquals("RightHand", weapon.handJoint);
    assertEquals("LeftHand", weapon.handJoint2);
    // lerp((0.01, 0.55, 0.19), (0.03, 0.49, 0.21), 0.65)
    assertEquals(0.023f, weapon.handPoint[0], 1e-5f);
    assertEquals(0.511f, weapon.handPoint[1], 1e-5f);
    assertEquals(0.203f, weapon.handPoint[2], 1e-5f);
    assertEquals(0.023f, weapon.handPoint2[0], 1e-5f);
    assertEquals(0.511f, weapon.handPoint2[1], 1e-5f);
    assertEquals(-0.203f, weapon.handPoint2[2], 1e-5f);

    // grip midpoint = (-290 + 50)/2 = -120, centre_y = 13 -> source frame diag(1, -1, -1) / scale
    assertEquals(-120f / (float)scale, weapon.gripOffsetSource.x, 1e-6f);
    assertEquals(-13f / (float)scale, weapon.gripOffsetSource.y, 1e-6f);
    assertEquals(0f, weapon.gripOffsetSource.z, 1e-6f);
    assertEquals(0f, weapon.shaftAxisSource.distance(new Vector3f(1f, 0f, 0f)), 1e-6f);

    final Vector3f handTarget = new Vector3f(0.18f, 0.85f, -0.12f);
    final float[] euler = {25f, -40f, 15f};
    final Vector3f origin = weapon.snapOriginForTarget(handTarget, euler);
    final Matrix3f rot = StudioRig.eulerMatrix(euler[0], euler[1], euler[2]);
    final Vector3f posedGrip = rot.transform(new Vector3f(weapon.gripOffsetSource)).add(origin);
    assertEquals(0f, posedGrip.distance(handTarget), 1e-5f, "grip midpoint must land on handTarget after rotation");
  }

  @Test
  void preservesExplicitHandPointShaftAxisAndV2Fallback(@TempDir final Path tmp) throws Exception {
    final Path v3Rig = writeV3RigBind(tmp.resolve("rig-v3"), 1200.0);
    final Path v2Rig = writeV2RigBind(tmp.resolve("rig-v2"), 1200.0);

    final Path explicitWeapon = Files.createDirectories(tmp.resolve("spear"));
    writeMinimalTrls(explicitWeapon.resolve("mesh.trls"));
    writeTinyPng(explicitWeapon.resolve("basecolor.png"));
    final JsonObject a = new JsonObject();
    a.addProperty("mode", "rigid_part");
    a.addProperty("native_part", 3);
    a.add("shaft_axis_local", vec3(0, 0, 1));
    a.add("hand_joint_point", vec3(-0.25, 0.45, 0.01));
    Files.writeString(explicitWeapon.resolve("attach.json"), a.toString());

    final StudioWeapon spear = new StudioWeapon(explicitWeapon, v3Rig, true);
    assertTrue(spear.hasExplicitHandPoint);
    assertArrayEquals(new float[] {-0.25f, 0.45f, 0.01f}, spear.handPoint, 1e-6f);
    assertEquals(0f, spear.gripOffsetSource.length(), 1e-6f);
    final Vector3f target = new Vector3f(0.3f, 0.9f, -0.1f);
    assertEquals(0f, spear.snapOriginForTarget(target, new float[] {10f, 20f, 30f}).distance(target), 1e-6f);

    final Path hiltWeapon = Files.createDirectories(tmp.resolve("hilt-v2"));
    writeMinimalTrls(hiltWeapon.resolve("mesh.trls"));
    writeTinyPng(hiltWeapon.resolve("basecolor.png"));
    final JsonObject b = new JsonObject();
    b.addProperty("native_part", 14);
    b.addProperty("guard_x", 50.0);
    final JsonObject ext = new JsonObject();
    final JsonArray ex = new JsonArray();
    ex.add(-290.0);
    ex.add(876.0);
    ext.add("X", ex);
    b.add("extent_native", ext);
    Files.writeString(hiltWeapon.resolve("attach.json"), b.toString());

    final StudioWeapon v2Sword = new StudioWeapon(hiltWeapon, v2Rig, true);
    assertFalse(v2Sword.hasExplicitHandPoint);
    assertArrayEquals(new float[] {0f, 0f, 0f}, v2Sword.handPoint, 1e-6f, "V2 bind without Middle1 keeps zero handPoint");
  }
}
