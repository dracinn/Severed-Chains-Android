package legend.game.posestudio;

import javafx.geometry.Point3D;
import javafx.scene.AmbientLight;
import javafx.scene.Group;
import javafx.scene.PerspectiveCamera;
import javafx.scene.SceneAntialiasing;
import javafx.scene.SubScene;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.CullFace;
import javafx.scene.shape.DrawMode;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.shape.VertexFormat;
import javafx.scene.transform.Affine;
import javafx.scene.transform.Rotate;
import javafx.scene.transform.Translate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Dedicated native part scene with its own camera and reference pose. */
final class NativeActorViewport extends StackPane {
  private final Group model = new Group();
  private final Translate center = new Translate();
  private final Rotate pitch = new Rotate(0, Rotate.X_AXIS);
  private final Rotate yaw = new Rotate(0, Rotate.Y_AXIS);
  private final Group pivot = new Group(this.model);
  private final Group pan = new Group(this.pivot);
  private final PerspectiveCamera camera = new PerspectiveCamera(true);
  private final SubScene scene = new SubScene(new Group(this.pan, new AmbientLight(Color.WHITE)), 600, 500, true, SceneAntialiasing.BALANCED);
  private final List<Group> parts = new ArrayList<>();
  private double radius = 1;
  private double lastX;
  private double lastY;

  NativeActorViewport() {
    this.setMinSize(0, 0);
    this.setPrefSize(600, 460);
    this.model.getTransforms().add(this.center);
    this.pivot.getTransforms().addAll(this.pitch, this.yaw);
    this.scene.setFill(Color.web("#1a202a"));
    this.scene.setCamera(this.camera);
    this.scene.widthProperty().bind(this.widthProperty());
    this.scene.heightProperty().bind(this.heightProperty());
    this.getChildren().add(this.scene);
    this.scene.setOnMousePressed(event -> {
      this.lastX = event.getSceneX();
      this.lastY = event.getSceneY();
    });
    this.scene.setOnMouseDragged(event -> {
      final double dx = event.getSceneX() - this.lastX;
      final double dy = event.getSceneY() - this.lastY;
      this.lastX = event.getSceneX();
      this.lastY = event.getSceneY();
      if(event.isMiddleButtonDown() || event.isSecondaryButtonDown() || event.isShiftDown()) {
        final double unitsPerPixel = -this.camera.getTranslateZ() / Math.max(1, this.scene.getHeight());
        this.pan.setTranslateX(this.pan.getTranslateX() + dx * unitsPerPixel);
        this.pan.setTranslateY(this.pan.getTranslateY() + dy * unitsPerPixel);
      } else {
        this.yaw.setAngle(this.yaw.getAngle() + dx * 0.5);
        this.pitch.setAngle(Math.clamp(this.pitch.getAngle() - dy * 0.5, -90, 90));
      }
    });
    this.scene.setOnScroll(event -> this.camera.setTranslateZ(-Math.clamp(
      -this.camera.getTranslateZ() * Math.exp(-event.getDeltaY() / 300), this.radius * 0.3, this.radius * 75)));
    this.frame();
  }

  void clear() {
    this.model.getChildren().clear();
    this.parts.clear();
  }

  void show(final NativeActorPreview.Reference reference, final double sx, final double sy, final double sz) {
    this.clear();
    this.model.setScaleX(validScale(sx));
    this.model.setScaleY(validScale(sy));
    this.model.setScaleZ(validScale(sz));
    final var materials = new HashMap<NativeActorPreview.Material, PhongMaterial>();
    for(final var part : reference.model().parts()) {
      final Group nodes = new Group();
      for(final var batch : part.batches()) {
        final var view = new MeshView(mesh(batch.triangles()));
        view.setCullFace(part.backfaceCulling() ? CullFace.BACK : CullFace.NONE);
        view.setMaterial(materials.computeIfAbsent(batch.material(), material -> material(material, reference.model().textures().get(material))));
        nodes.getChildren().add(view);
      }
      this.parts.add(nodes);
    }
    this.model.getChildren().setAll(this.parts);
    this.pose(reference.pose(), 0);
    this.reset();
  }

  void pose(final StudioNativeReference.NativeClip clip, final int key) {
    for(int i = 0; i < this.parts.size(); i++) {
      final Group part = this.parts.get(i);
      if(clip == null) {
        part.getTransforms().clear();
      } else {
        final short[] sample = clip.poses[key][i];
        final double[] m = StudioNativeReference.rotation(sample[0], sample[1], sample[2]);
        part.getTransforms().setAll(new Affine(m[0], m[1], m[2], sample[3], m[3], m[4], m[5], sample[4], m[6], m[7], m[8], sample[5]));
      }
    }
  }

  void highlight(final int part) {
    for(int i = 0; i < this.parts.size(); i++) {
      final DrawMode mode = part < 0 || i == part ? DrawMode.FILL : DrawMode.LINE;
      for(final var mesh : this.parts.get(i).getChildren()) {
        ((MeshView)mesh).setDrawMode(mode);
      }
    }
  }

  void reset() {
    this.view(0);
    this.frame();
  }

  void view(final double degrees) {
    this.yaw.setAngle(degrees);
    this.pitch.setAngle(0);
  }

  void frame() {
    final var bounds = this.model.getBoundsInLocal();
    if(!bounds.isEmpty()) {
      this.center.setX(-(bounds.getMinX() + bounds.getMaxX()) / 2);
      this.center.setY(-(bounds.getMinY() + bounds.getMaxY()) / 2);
      this.center.setZ(-(bounds.getMinZ() + bounds.getMaxZ()) / 2);
      this.radius = Math.max(1, Math.hypot(Math.hypot(bounds.getWidth() * this.model.getScaleX(), bounds.getHeight() * this.model.getScaleY()), bounds.getDepth() * this.model.getScaleZ()) / 2);
    }
    final double aspect = Math.max(0.35, Math.min(1, this.getWidth() / Math.max(1, this.getHeight())));
    this.camera.setTranslateZ(-this.radius * 4.7 / aspect);
    this.camera.setNearClip(Math.max(0.01, this.radius / 500));
    this.camera.setFarClip(this.radius * 100);
    this.pan.setTranslateX(0);
    this.pan.setTranslateY(0);
  }

  private static double validScale(final double component) {
    return Double.isFinite(component) && component > 0 ? component : 1;
  }

  private static PhongMaterial material(final NativeActorPreview.Material material, final NativeActorPreview.Texture texture) {
    final int rgb = material.colour();
    final double opacity = texture == null && material.translucent() ? 0.5 : 1;
    final var result = new PhongMaterial(Color.rgb(rgb >>> 16 & 255, rgb >>> 8 & 255, rgb & 255, opacity));
    result.setSpecularColor(Color.BLACK);
    if(texture != null) {
      final var image = new WritableImage(texture.width(), texture.height());
      image.getPixelWriter().setPixels(0, 0, texture.width(), texture.height(), PixelFormat.getIntArgbInstance(), texture.argb(), 0, texture.width());
      result.setDiffuseMap(image);
    }
    return result;
  }

  private static TriangleMesh mesh(final List<NativeActorPreview.Triangle> triangles) {
    final var mesh = new TriangleMesh(VertexFormat.POINT_NORMAL_TEXCOORD);
    final int corners = triangles.size() * 3;
    final float[] points = new float[corners * 3];
    final float[] normals = new float[corners * 3];
    final float[] uv = new float[corners * 2];
    final int[] faces = new int[corners * 3];
    int index = 0;
    for(final var triangle : triangles) {
      final var a = triangle.a();
      final var b = triangle.b();
      final var c = triangle.c();
      final var faceNormal = new Point3D(b.x() - a.x(), b.y() - a.y(), b.z() - a.z())
        .crossProduct(c.x() - a.x(), c.y() - a.y(), c.z() - a.z()).normalize();
      for(final var p : List.of(a, b, c)) {
        final int position = index * 3;
        points[position] = p.x();
        points[position + 1] = p.y();
        points[position + 2] = p.z();
        final boolean hasNormal = p.nx() != 0 || p.ny() != 0 || p.nz() != 0;
        normals[position] = hasNormal ? p.nx() : (float)faceNormal.getX();
        normals[position + 1] = hasNormal ? p.ny() : (float)faceNormal.getY();
        normals[position + 2] = hasNormal ? p.nz() : (float)faceNormal.getZ();
        uv[index * 2] = p.u();
        uv[index * 2 + 1] = p.v();
        faces[position] = index;
        faces[position + 1] = index;
        faces[position + 2] = index;
        index++;
      }
    }
    mesh.getPoints().setAll(points);
    mesh.getNormals().setAll(normals);
    mesh.getTexCoords().setAll(uv);
    mesh.getFaces().setAll(faces);
    return mesh;
  }
}
