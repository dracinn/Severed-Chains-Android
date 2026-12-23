package legend.game.posestudio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.scene.image.Image;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.shape.VertexFormat;
import javafx.scene.transform.Affine;
import legend.game.combat.trellis.TrellisMeshData;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Optional rigid weapon prop loaded from a runtime prop folder (mesh.trls, basecolor.png, optional attach.json).
 * Converts native part-local units into the rig's source frame (metres, +Y up) using the rig's bind scale.
 */
public final class StudioWeapon {
  public final String name;
  public final float[] sourcePositions;
  public final int[] indices;
  public final MeshView meshView;
  /** SHA-256 of the prop folder's manifest.json (which pins mesh, texture and attach hashes); empty when the folder has none. Written to correction files as weapon_sha256 so the engine can verify the exact prop. */
  public String manifestSha256;
  public String handJoint;
  /** attach.json {@code mode} ("rigid_part" for a one-part prop, "two_part" for a bow); empty when the folder has no attach.json. The game's replay reads the same field. */
  public final String attachMode;
  /** attach.json carries a shaft frame (the other half of the engine's rigid-prop test). */
  public final boolean hasShaftFrame;
  /** attach.json native_part (>= 0 for single-part rigid battle props such as Dart's part-14 sword). */
  public final int nativePart;
  public final float[] handPoint = new float[3];
  /** True when attach.json explicitly supplied {@code hand_joint_point} (or the weapon was custom-imported); false when derived as a palm-crease fallback. */
  public final boolean hasExplicitHandPoint;
  /** Phase 12A: true for a weapon made by the custom weapon importer. It is Studio-only: it has its own identity (manifest hash) and is never a game asset. */
  public final boolean imported;
  /** Import id (folder name) of an imported weapon; empty otherwise. */
  public final String importId;

  /** The prop folder this weapon was loaded from. */
  public Path dir;

  /**
   * Live placement of an imported weapon: new geometry, shaft axis, holding hands and identity. The identity is the hash of the manifest the same placement would save, so a project or correction
   * made now can never be mistaken for one made with other geometry.
   */
  public void applyBaked(final StudioWeaponImporter.Baked b, final StudioWeaponImporter.Placement p) {
    this.reshapeSource(b.sourcePositions);
    this.shaftAxisSource.set(b.shaftAxisSource);
    this.handJoint = p.hand();
    this.handJoint2 = p.otherHand();
    System.arraycopy(p.handPoint(), 0, this.handPoint, 0, 3);
    System.arraycopy(p.handPoint2(), 0, this.handPoint2, 0, 3);
    this.manifestSha256 = b.manifestSha256;
  }

  /**
   * Replaces the geometry in place (same vertex count) with new source-frame positions in metres. Used by the live placement controls of an imported weapon; topology, UVs and texture are untouched.
   */
  public void reshapeSource(final float[] newSourceMetres) {
    if(newSourceMetres.length != this.sourcePositions.length) {
      throw new IllegalArgumentException("Vertex count changed");
    }
    final float[] pts = new float[newSourceMetres.length];
    for(int i = 0; i < newSourceMetres.length; i += 3) {
      this.sourcePositions[i] = newSourceMetres[i];
      this.sourcePositions[i + 1] = newSourceMetres[i + 1];
      this.sourcePositions[i + 2] = newSourceMetres[i + 2];
      pts[i] = newSourceMetres[i] * 100f;
      pts[i + 1] = -newSourceMetres[i + 1] * 100f;
      pts[i + 2] = -newSourceMetres[i + 2] * 100f;
    }
    ((TriangleMesh)this.meshView.getMesh()).getPoints().setAll(pts);
  }

  /** Same test as the game's battle replay ({@code HdBattleProp.isRigid} / {@code isRigidPart}): not a two-part (bow) prop, and either a shaft frame or single-part rigid battle attachment is present. */
  public boolean replaysAsRigidProp() {
    return !"two_part".equals(this.attachMode) && (this.hasShaftFrame || this.nativePart >= 0);
  }
  public String handJoint2;
  public final float[] handPoint2 = new float[3];
  /**
   * Shaft axis in the weapon's own (mesh) frame, in the Studio source frame (+Y up, +Z forward), unit length. Taken from attach.json {@code shaft_axis_local} (native part frame, flipped by
   * diag(1,-1,-1) like the mesh); +X when the prop declares none (field props), which is the previous behaviour. Phase 8.1F.3B: lets shaft-aligning helpers work for Z-aligned battle props.
   */
  public final Vector3f shaftAxisSource = new Vector3f(1f, 0f, 0f);
  /** Grip centre in the weapon's own source frame (metres); zero unless attach.json declares hilt bounds without a custom shaft origin. */
  public final Vector3f gripOffsetSource = new Vector3f();

  public StudioWeapon(final Path dir, final Path rigDir, final boolean blockingTexture) throws IOException {
    final JsonObject bind = JsonParser.parseString(Files.readString(rigDir.resolve("bind.json"))).getAsJsonObject();
    float rigScale = bind.has("scale") ? bind.get("scale").getAsFloat() : 100f;
    boolean isImported = false;
    String impId = "";

    String propName = dir.getFileName().toString();
    String hj = "RightHand";
    String hj2 = "LeftHand";
    String mode = "";
    boolean shaftFrame = false;
    boolean explicitHand = false;
    boolean explicitHand2 = false;
    int partIdx = -1;
    JsonObject attachObj = null;
    final Path attachPath = dir.resolve("attach.json");
    if(Files.exists(attachPath)) {
      final JsonObject a = JsonParser.parseString(Files.readString(attachPath)).getAsJsonObject();
      attachObj = a;
      if(a.has("prop")) {
        propName = a.get("prop").getAsString();
      }
      if(a.has("hand_joint")) {
        hj = a.get("hand_joint").getAsString();
      }
      if(a.has("mode") && a.get("mode").isJsonPrimitive()) {
        mode = a.get("mode").getAsString();
      }
      if(a.has("native_part") && a.get("native_part").isJsonPrimitive()) {
        partIdx = a.get("native_part").getAsInt();
      }
      shaftFrame = a.has("shaft_axis_local") && a.get("shaft_axis_local").isJsonArray();
      // Phase 12A: a Studio-only imported weapon stores its mesh at a fixed scale (native units per metre) instead of the production rigs' per-rig scale.
      if(a.has("imported") && a.get("imported").isJsonPrimitive() && a.get("imported").getAsBoolean()) {
        isImported = true;
        if(a.has("import_id") && a.get("import_id").isJsonPrimitive()) {
          impId = a.get("import_id").getAsString();
        }
        if(a.has("mesh_units_per_metre") && a.get("mesh_units_per_metre").isJsonPrimitive()) {
          final float u = a.get("mesh_units_per_metre").getAsFloat();
          if(!Float.isFinite(u) || u <= 0f) {
            throw new IOException("Imported weapon attach.json has an invalid mesh_units_per_metre");
          }
          rigScale = u;
        }
      }
      if(a.has("hand_joint_point")) {
        readVec3(a.getAsJsonArray("hand_joint_point"), this.handPoint);
        explicitHand = true;
      }
      if(a.has("hand_joint_2") && a.get("hand_joint_2").isJsonPrimitive()) {
        hj2 = a.get("hand_joint_2").getAsString();
      }
      if(a.has("hand_joint_2_point")) {
        readVec3(a.getAsJsonArray("hand_joint_2_point"), this.handPoint2);
        explicitHand2 = true;
      }
      if(a.has("shaft_axis_local") && a.get("shaft_axis_local").isJsonArray() && a.getAsJsonArray("shaft_axis_local").size() >= 3) {
        final float[] axis = new float[3];
        readVec3(a.getAsJsonArray("shaft_axis_local"), axis);
        final Vector3f v = new Vector3f(axis[0], -axis[1], -axis[2]);   // native part frame -> Studio source frame
        if(v.isFinite() && v.lengthSquared() > 1e-8f) {
          this.shaftAxisSource.set(v.normalize());
        }
      }
    }
    final float invScale = 1f / rigScale;
    if(!isImported) {
      if(!explicitHand) {
        computeBindPalmFallback(bind, hj, this.handPoint);
      }
      if(!explicitHand2) {
        computeBindPalmFallback(bind, hj2, this.handPoint2);
      }
      if(!shaftFrame && attachObj != null && attachObj.has("guard_x") && attachObj.has("extent_native")
          && attachObj.get("extent_native").isJsonObject()) {
        final JsonObject ext = attachObj.getAsJsonObject("extent_native");
        if(ext.has("X") && ext.get("X").isJsonArray() && ext.getAsJsonArray("X").size() >= 2) {
          final float pommelX = ext.getAsJsonArray("X").get(0).getAsFloat();
          final float guardX = attachObj.get("guard_x").getAsFloat();
          final float centreY = attachObj.has("centre_y") && attachObj.get("centre_y").isJsonPrimitive()
            ? attachObj.get("centre_y").getAsFloat() : 0f;
          if(Float.isFinite(pommelX) && Float.isFinite(guardX) && Float.isFinite(centreY) && guardX > pommelX) {
            this.gripOffsetSource.set(0.5f * (pommelX + guardX) * invScale, -centreY * invScale, 0f);
          }
        }
      }
    }
    this.hasExplicitHandPoint = explicitHand || isImported;
    this.imported = isImported;
    this.importId = impId;
    this.name = propName;
    this.handJoint = hj;
    this.attachMode = mode;
    this.hasShaftFrame = shaftFrame;
    this.nativePart = partIdx;
    this.handJoint2 = hj2;
    String manifestSha = "";
    final Path manifestPath = dir.resolve("manifest.json");
    if(Files.exists(manifestPath)) {
      try {
        manifestSha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifestPath)));
      } catch(final java.security.NoSuchAlgorithmException e) {
        throw new IOException(e);
      }
    }
    this.manifestSha256 = manifestSha;
    this.dir = dir;

    final TrellisMeshData data = TrellisMeshData.read(dir.resolve("mesh.trls"));
    final int vCount = data.vertices().length / 16;
    this.sourcePositions = new float[vCount * 3];
    final float[] points = new float[vCount * 3];
    final float[] normals = new float[vCount * 3];
    final float[] texCoords = new float[vCount * 2];
    for(int i = 0; i < vCount; i++) {
      final int o = i * 16;
      // Native frame (y down, z back) -> source frame (y up, z forward): diag(1, -1, -1) / rigScale
      final float sx = data.vertices()[o] * invScale;
      final float sy = -data.vertices()[o + 1] * invScale;
      final float sz = -data.vertices()[o + 2] * invScale;
      this.sourcePositions[i * 3] = sx;
      this.sourcePositions[i * 3 + 1] = sy;
      this.sourcePositions[i * 3 + 2] = sz;
      // Scene frame (cm, JavaFX Y-down): (100*sx, -100*sy, -100*sz); diag(1,-1,-1)^2 = I for normals
      points[i * 3] = sx * 100f;
      points[i * 3 + 1] = -sy * 100f;
      points[i * 3 + 2] = -sz * 100f;
      normals[i * 3] = data.vertices()[o + 3];
      normals[i * 3 + 1] = data.vertices()[o + 4];
      normals[i * 3 + 2] = data.vertices()[o + 5];
      texCoords[i * 2] = data.vertices()[o + 7];
      texCoords[i * 2 + 1] = data.vertices()[o + 8];
    }
    this.indices = data.indices();
    final int[] faces = new int[this.indices.length * 3];
    for(int i = 0; i < this.indices.length; i++) {
      faces[i * 3] = this.indices[i];
      faces[i * 3 + 1] = this.indices[i];
      faces[i * 3 + 2] = this.indices[i];
    }

    // Explicit normals keep the Prism hardware vertex buffer fixed at vCount (< 65,535) even on >50k-tri props like Miranda's bow.
    final TriangleMesh mesh = new TriangleMesh(VertexFormat.POINT_NORMAL_TEXCOORD);
    mesh.getPoints().setAll(points);
    mesh.getNormals().setAll(normals);
    mesh.getTexCoords().setAll(texCoords);
    mesh.getFaces().setAll(faces);

    final Path texPath = dir.resolve("basecolor.png");
    final Image tex;
    if(blockingTexture) {
      try(InputStream in = Files.newInputStream(texPath)) {
        tex = new Image(in, 2048, 2048, true, true);
      }
    } else {
      tex = new Image(texPath.toUri().toString(), 2048, 2048, true, true, true);
    }
    final PhongMaterial mat = new PhongMaterial();
    mat.setDiffuseMap(tex);
    mat.setSpecularColor(javafx.scene.paint.Color.gray(0.18));
    mat.setSpecularPower(16);

    this.meshView = new MeshView(mesh);
    this.meshView.setMaterial(mat);
  }

  private static void readVec3(final JsonArray a, final float[] out) {
    if(a == null || a.size() < 3) {
      return;
    }
    for(int i = 0; i < 3; i++) {
      out[i] = a.get(i).getAsFloat();
    }
  }

  /** Derives a palm-crease fallback {@code lerp(Hand, HandMiddle1, 0.65)} from {@code bind.json} when {@code attach.json} omits {@code hand_joint_point}. */
  private static boolean computeBindPalmFallback(final JsonObject bind, final String handJointName, final float[] out) {
    if(bind == null || handJointName == null || !bind.has("joint_names") || !bind.has("source_pivots")) {
      return false;
    }
    final JsonArray names = bind.getAsJsonArray("joint_names");
    final JsonArray pivots = bind.getAsJsonArray("source_pivots");
    int handIdx = -1, midIdx = -1;
    final String midName = handJointName + "Middle1";
    for(int i = 0; i < names.size(); i++) {
      final String n = names.get(i).getAsString();
      if(handJointName.equals(n)) {
        handIdx = i;
      } else if(midName.equals(n)) {
        midIdx = i;
      }
    }
    if(handIdx < 0 || midIdx < 0 || handIdx >= pivots.size() || midIdx >= pivots.size()) {
      return false;
    }
    final float[] h = new float[3], m = new float[3];
    readVec3(pivots.get(handIdx).getAsJsonArray(), h);
    readVec3(pivots.get(midIdx).getAsJsonArray(), m);
    for(int c = 0; c < 3; c++) {
      if(!Float.isFinite(h[c]) || !Float.isFinite(m[c])) {
        return false;
      }
      out[c] = h[c] + 0.65f * (m[c] - h[c]);
    }
    return true;
  }

  /** Returns the weapon origin in source coordinates (metres) that places {@link #gripOffsetSource} onto {@code handTargetWorld} at {@code weaponEulerDeg}. */
  public Vector3f snapOriginForTarget(final Vector3f handTargetWorld, final float[] weaponEulerDeg) {
    final Vector3f origin = new Vector3f(handTargetWorld);
    if(this.gripOffsetSource.lengthSquared() > 1e-12f && weaponEulerDeg != null && weaponEulerDeg.length >= 3) {
      final Matrix3f rot = StudioRig.eulerMatrix(weaponEulerDeg[0], weaponEulerDeg[1], weaponEulerDeg[2]);
      origin.sub(rot.transform(new Vector3f(this.gripOffsetSource)));
    }
    return origin;
  }

  /** Computes the posed hand target in source coordinates (metres). */
  public static Vector3f handWorldTarget(final StudioRig rig, final Matrix3f[] rot, final Vector3f[] pos, final String jointName, final float[] localPoint) {
    final int j = rig.indexOf(jointName);
    if(j < 0) {
      return null;
    }
    // localPoint is in the source rest frame relative to the joint pivot? No, source mesh rest coordinates!
    // Offset from joint rest pivot to localPoint, rotated by rot[j], added to posed joint pivot pos[j]:
    final Vector3f off = localPoint[0] == 0 && localPoint[1] == 0 && localPoint[2] == 0
      ? new Vector3f()
      : rot[j].transform(new Vector3f(localPoint[0], localPoint[1], localPoint[2]).sub(rig.pivots[j]));
    return new Vector3f(pos[j]).add(off);
  }

  /** Builds a strictly rigid JavaFX {@link Affine} in scene space (cm) from source-frame Euler angles (deg) and position (m). */
  public static Affine buildAffine(final float[] eulerDeg, final float[] posM) {
    final float ex = Float.isFinite(eulerDeg[0]) ? eulerDeg[0] : 0f;
    final float ey = Float.isFinite(eulerDeg[1]) ? eulerDeg[1] : 0f;
    final float ez = Float.isFinite(eulerDeg[2]) ? eulerDeg[2] : 0f;
    final float px = Float.isFinite(posM[0]) ? posM[0] : 0f;
    final float py = Float.isFinite(posM[1]) ? posM[1] : 0f;
    final float pz = Float.isFinite(posM[2]) ? posM[2] : 0f;
    final Matrix3f raw = StudioRig.eulerMatrix(ex, ey, ez);
    final Matrix3f m = new Matrix3f().set(new Quaternionf().setFromUnnormalized(raw));
    // Convert rotation M_src from source frame (x, y, z) to scene frame (x, -y, -z): F * M_src * F
    final Vector3f c0 = m.getColumn(0, new Vector3f());
    final Vector3f c1 = m.getColumn(1, new Vector3f());
    final Vector3f c2 = m.getColumn(2, new Vector3f());
    return new Affine(
      c0.x, -c1.x, -c2.x, px * 100.0,
      -c0.y, c1.y, c2.y, -py * 100.0,
      -c0.z, c1.z, c2.z, -pz * 100.0
    );
  }

  /** Updates the MeshView transform in JavaFX scene space from source-frame Euler angles (deg) and position (m). */
  public void applyTransform(final float[] eulerDeg, final float[] posM) {
    this.meshView.getTransforms().setAll(buildAffine(eulerDeg, posM));
  }

  /** Computes Euler angles (deg) aligning local +X (shaft axis) to {@code dirSource}. */
  public static float[] eulerForShaftDir(final Vector3f dirSource) {
    return eulerForShaftDir(dirSource, new Vector3f(1, 0, 0));
  }

  /** As above for a prop whose shaft lies on {@code localAxis} (unit, weapon mesh frame, Studio source frame): the returned rotation maps {@code localAxis} onto {@code dirSource}. */
  public static float[] eulerForShaftDir(final Vector3f dirSource, final Vector3f localAxis) {
    final Vector3f d = new Vector3f(dirSource);
    if(d.lengthSquared() < 1e-8f) {
      return new float[3];
    }
    d.normalize();
    final Quaternionf q = new Quaternionf().rotationTo(new Vector3f(localAxis).normalize(), d);
    final Matrix3f m = new Matrix3f().set(q);
    return StudioRig.eulerAngles(m);
  }
}
