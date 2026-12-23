package legend.game.posestudio;

import javafx.geometry.Point2D;
import javafx.scene.PerspectiveCamera;
import javafx.scene.PointLight;
import javafx.scene.SubScene;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;
import org.joml.Vector3f;

/** Orbits and projects the Studio viewport in rig coordinates, keeping the headlight with the camera. */
final class StudioViewportCamera {
  static final double SCENE_SCALE = 100.0;
  private static final float DEG = (float)(Math.PI / 180.0);

  private final PerspectiveCamera camera = new PerspectiveCamera(true);
  private final PointLight headlight = new PointLight(Color.gray(0.85));
  private final Vector3f forward;
  private final Runnable onMoved;
  // camera (orbit about a target, in the source frame)
  private final Vector3f target = new Vector3f();
  private final float homeDistance;
  private float yaw;
  private float pitch = 0.12f;
  private float distance;
  private double lastX;
  private double lastY;

  StudioViewportCamera(final Vector3f forward, final float minY, final float maxY, final Runnable onMoved) {
    this.forward = forward;
    this.onMoved = onMoved;
    this.target.set(0, (minY + maxY) / 2, 0);
    this.homeDistance = (float)((maxY - minY) * SCENE_SCALE * 2.4);
    this.distance = this.homeDistance;
    this.camera.setNearClip(1);
    this.camera.setFarClip(8000);
    this.camera.setFieldOfView(30);
  }

  PerspectiveCamera camera() {
    return this.camera;
  }

  PointLight headlight() {
    return this.headlight;
  }

  float distance() {
    return this.distance;
  }

  Vector3f[] cameraBasis() {
    final Vector3f eye = this.eyeSource();
    final Vector3f forward = new Vector3f(this.target).sub(eye).normalize();
    final Vector3f up = new Vector3f(0, 1, 0);
    final Vector3f right = new Vector3f(forward).cross(up).normalize();
    final Vector3f camUp = new Vector3f(right).cross(forward).normalize();
    return new Vector3f[] {right, camUp, forward};
  }

  Vector3f eyeSource() {
    final Vector3f f = this.forward;
    final Vector3f side = new Vector3f(0, 1, 0).cross(f).normalize();
    final float c = (float)Math.cos(this.pitch);
    final Vector3f dir = new Vector3f(f).mul((float)Math.cos(this.yaw) * c).fma((float)Math.sin(this.yaw) * c, side).fma((float)Math.sin(this.pitch), new Vector3f(0, 1, 0));
    return new Vector3f(this.target).fma(this.distance / (float)SCENE_SCALE, dir);
  }

  void setView(final float yawDegrees, final float pitchDegrees) {
    this.yaw = yawDegrees * DEG;
    this.pitch = pitchDegrees * DEG;
    this.distance = this.homeDistance;
    this.updateCamera();
  }

  void updateCamera() {
    final Vector3f[] b = this.cameraBasis();
    final Vector3f eye = this.eyeSource();
    // scene frame: (x, -y, -z); camera looks down +Z with Y down
    final Vector3f right = new Vector3f(b[0].x, -b[0].y, -b[0].z);
    final Vector3f down = new Vector3f(-b[1].x, b[1].y, b[1].z);
    final Vector3f fwd = new Vector3f(b[2].x, -b[2].y, -b[2].z);
    final Vector3f origin = new Vector3f((float)(eye.x * SCENE_SCALE), (float)(-eye.y * SCENE_SCALE), (float)(-eye.z * SCENE_SCALE));
    this.camera.getTransforms().setAll(new Affine(
      right.x, down.x, fwd.x, origin.x,
      right.y, down.y, fwd.y, origin.y,
      right.z, down.z, fwd.z, origin.z
    ));
    this.headlight.setTranslateX(origin.x + down.x * -60);
    this.headlight.setTranslateY(origin.y + down.y * -60);
    this.headlight.setTranslateZ(origin.z + down.z * -60);
    this.onMoved.run();
  }

  void installControls(final SubScene sub, final Pane viewPane) {
    sub.setOnMousePressed(e -> {
      this.lastX = e.getX();
      this.lastY = e.getY();
      viewPane.requestFocus();
    });
    sub.setOnMouseDragged(e -> {
      final double dx = e.getX() - this.lastX;
      final double dy = e.getY() - this.lastY;
      this.lastX = e.getX();
      this.lastY = e.getY();
      if(e.getButton() == MouseButton.PRIMARY) {
        this.yaw -= (float)(dx * 0.008);
        this.pitch = Math.max(-1.5f, Math.min(1.5f, this.pitch + (float)(dy * 0.008)));
      } else {
        final Vector3f[] b = this.cameraBasis();
        final float k = this.distance / (float)SCENE_SCALE * 0.0016f * 1.0f;
        this.target.fma((float)(-dx) * k, b[0]).fma((float)dy * k, b[1]);
      }
      this.updateCamera();
    });
    sub.setOnScroll(e -> {
      this.distance = Math.max(this.homeDistance * 0.15f, Math.min(this.homeDistance * 4f, this.distance * (float)Math.pow(0.9985, e.getDeltaY())));
      this.updateCamera();
    });
  }

  float zoomFactor() {
    return Math.max(0.25f, this.distance / this.homeDistance);
  }

  /** Viewport position of a point in the rig's source frame; null if it is behind the camera. */
  Point2D projectLocal(final Vector3f src, final SubScene sub) {
    final Vector3f[] b = this.cameraBasis();
    final Vector3f rel = new Vector3f(src).sub(this.eyeSource());
    final float z = rel.dot(b[2]);
    if(z <= 0) {
      return null;
    }
    final double h = sub.getHeight();
    final double tan = Math.tan(Math.toRadians(this.camera.getFieldOfView()) / 2);
    return new Point2D(sub.getWidth() / 2 + rel.dot(b[0]) / z / tan * (h / 2), h / 2 - rel.dot(b[1]) / z / tan * (h / 2));
  }

  /** Looks at the model from the direction {@code dir} (source frame, from the model toward the camera), for tests and the "view along axis" shortcut. */
  void lookFrom(final Vector3f dir) {
    final Vector3f d = new Vector3f(dir).normalize();
    final Vector3f side = new Vector3f(0, 1, 0).cross(this.forward).normalize();
    this.pitch = (float)Math.asin(Math.max(-1, Math.min(1, d.y)));
    this.yaw = (float)Math.atan2(d.dot(side), d.dot(this.forward));
    this.distance = this.homeDistance;
    this.updateCamera();
  }
}
