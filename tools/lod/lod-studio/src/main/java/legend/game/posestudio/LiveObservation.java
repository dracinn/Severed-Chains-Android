package legend.game.posestudio;

import javafx.application.Platform;
import javafx.scene.Group;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.shape.VertexFormat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Read-only prepared playback. It owns its display pose and has no access to the editor document. */
final class LiveObservation implements AutoCloseable {
  private static final int CLIP_CACHE_SIZE = 12;
  private static final int CHARACTER_CACHE_SIZE = 3;

  private record Actor(Path library, String character, int bindVersion, String modelFingerprint) { }
  private record Animation(Actor actor, String kind, String addition, int group, int slot, String fingerprint, int keys, int frames) { }
  private record Prepared(Body body, ProductionBaseline.Reference reference) { }

  private final Group scene = new Group();
  private final Label status = new Label();
  private final ExecutorService loader = Executors.newSingleThreadExecutor(runnable -> {
    final Thread thread = new Thread(runnable, "Studio prepared playback");
    thread.setDaemon(true);
    return thread;
  });
  // Accessed only by the single loader thread. The UI owns the pose and attached scene nodes.
  private final Map<Actor, Body> bodies = new LinkedHashMap<>(CHARACTER_CACHE_SIZE, 0.75f, true);
  private final Map<Animation, Prepared> clips = new LinkedHashMap<>(CLIP_CACHE_SIZE, 0.75f, true);
  private Animation animation;
  private LiveSnapshot.Instance observed;
  private Prepared prepared;
  private long request;
  private Future<?> pending;
  private long lastDraw = Long.MIN_VALUE;

  LiveObservation() {
    this.scene.setMouseTransparent(true);
    this.status.setWrapText(true);
    this.status.setMouseTransparent(true);
  }

  Group scene() {
    return this.scene;
  }

  Label status() {
    return this.status;
  }

  void observe(final Path library, final LiveSnapshot.Instance target) {
    if(target == null || library == null || target.clipFingerprint().isEmpty() || target.nativeFingerprint().isEmpty()) {
      this.clear(target == null ? "Waiting for a supported live character." : "A prepared playback reference is unavailable for this animation.");
      return;
    }
    final Actor actor = new Actor(library, target.character(), target.rigVersion(), target.nativeFingerprint());
    final Animation next = new Animation(actor, target.animKind(), target.animAdditionId(), target.animDrgnGroup(), target.animNativeSlot(),
      target.clipFingerprint(), target.keyCount(), target.totalFrames());
    this.observed = target;
    if(next.equals(this.animation)) {
      this.render();
      return;
    }
    this.clear("Loading prepared playback…");
    this.animation = next;
    this.observed = target;
    final long generation = this.request;
    this.pending = this.loader.submit(() -> {
      try {
        final Prepared result = this.load(next, target);
        Platform.runLater(() -> {
          if(this.request == generation) {
            this.prepared = result;
            this.scene.getChildren().setAll(result.body().model);
            this.render();
          }
        });
      } catch(final IOException | RuntimeException failure) {
        Platform.runLater(() -> {
          if(this.request == generation) {
            this.status.setText("Prepared playback unavailable. " + failure.getMessage());
          }
        });
      }
    });
  }

  private Prepared load(final Animation key, final LiveSnapshot.Instance target) throws IOException {
    final Prepared cached = this.clips.get(key);
    if(cached != null) {
      return cached;
    }
    final Actor actor = key.actor();
    final BattleTimelineResolver.Resolution resolved = BattleTimelineResolver.resolve(actor.library(), actor.character(), key.kind(), key.addition(),
      target.animAdditionName(), key.group(), key.slot(), key.fingerprint(), actor.modelFingerprint(), null);
    if(resolved.status() != BattleTimelineResolver.Status.RESOLVED || resolved.character() == null) {
      throw new IOException(resolved.message());
    }
    Body body = this.bodies.get(actor);
    if(body == null) {
      body = new Body(resolved.character());
      if(body.rig.bindVersion != actor.bindVersion()) {
        throw new IOException("The prepared rig differs from the live character.");
      }
      this.bodies.put(actor, body);
      if(this.bodies.size() > CHARACTER_CACHE_SIZE) {
        final Actor removed = this.bodies.keySet().iterator().next();
        this.bodies.remove(removed);
        this.clips.keySet().removeIf(clip -> clip.actor().equals(removed));
      }
    }
    final ProductionBaseline.Reference reference = ProductionBaseline.liveReference(resolved.clipFile(), body.rig, body.weapon);
    if(!reference.clip().keyframeFingerprint.equals(key.fingerprint()) || reference.clip().keyframeCount() != key.keys()
      || reference.clip().totalFrames != key.frames()) {
      throw new IOException("The prepared clip differs from the live animation.");
    }
    final Prepared result = new Prepared(body, reference);
    this.clips.put(key, result);
    if(this.clips.size() > CLIP_CACHE_SIZE) {
      this.clips.remove(this.clips.keySet().iterator().next());
    }
    return result;
  }

  private void render() {
    if(this.prepared == null || this.observed == null) {
      return;
    }
    if(this.observed.drawSerial() != this.lastDraw) {
      this.prepared.body().render(this.prepared.reference().clip(), this.observed.keyPos());
      this.lastDraw = this.observed.drawSerial();
    }
    final String correction = this.observed.activeCorrectionLoaded() || "applying".equals(this.observed.previewState())
      ? " Prepared playback excludes installed corrections and temporary previews." : "";
    this.status.setText("Prepared playback · " + this.prepared.reference().label() + correction);
  }

  void clear(final String message) {
    if(this.pending != null) {
      this.pending.cancel(true);
      this.pending = null;
    }
    this.request++;
    this.animation = null;
    this.observed = null;
    this.prepared = null;
    this.lastDraw = Long.MIN_VALUE;
    this.scene.getChildren().clear();
    this.status.setText(message);
  }

  @Override
  public void close() {
    this.clear("");
    this.loader.shutdownNow();
  }

  private static final class Body {
    private final StudioRig rig;
    private final StudioWeapon weapon;
    private final StudioPose pose;
    private final TriangleMesh mesh = new TriangleMesh(VertexFormat.POINT_NORMAL_TEXCOORD);
    private final Group model;
    private final float[] points;
    private final float[] normals;
    private final float[] sceneNormals;
    private final float restFloor;

    private Body(final BattleAssetCatalog.BattleCharacter character) throws IOException {
      this.rig = new StudioRig(character.rigDir(), character.id());
      this.weapon = character.weaponDir() == null ? null : new StudioWeapon(character.weaponDir(), character.rigDir(), false);
      this.pose = new StudioPose(this.rig.jointCount);
      this.points = new float[this.rig.vertexCount * 3];
      this.normals = new float[this.points.length];
      this.sceneNormals = new float[this.points.length];
      float floor = Float.POSITIVE_INFINITY;
      for(int vertex = 1; vertex < this.rig.restPositions.length; vertex += 3) {
        floor = Math.min(floor, this.rig.restPositions[vertex]);
      }
      this.restFloor = floor;
      this.mesh.getTexCoords().setAll(this.rig.uvs);
      final int[] faces = new int[this.rig.indices.length * 3];
      for(int i = 0; i < this.rig.indices.length; i++) {
        faces[i * 3] = this.rig.indices[i];
        faces[i * 3 + 1] = this.rig.indices[i];
        faces[i * 3 + 2] = this.rig.indices[i];
      }
      this.mesh.getFaces().setAll(faces);
      final MeshView body = new MeshView(this.mesh);
      final PhongMaterial material = new PhongMaterial(Color.gray(0.82));
      final Path texture = StudioRig.textureFile(character.rigDir());
      if(texture != null) {
        material.setDiffuseMap(new Image(texture.toUri().toString(), 2048, 2048, true, true, true));
        material.setDiffuseColor(Color.WHITE);
      }
      body.setMaterial(material);
      this.model = new Group(body);
      if(this.weapon != null) {
        this.model.getChildren().add(this.weapon.meshView);
      }
    }

    private void render(final StudioClip clip, final float key) {
      clip.sample(key, this.pose);
      final var rotations = this.rig.rotations(this.pose.euler);
      final var positions = clip.skinJointPositions(this.rig, rotations, key);
      this.rig.skin(rotations, positions, this.points, this.normals, clip.usesDualQuaternionSkinning());
      float height = this.pose.rootOffset[1];
      if(this.pose.ground) {
        float floor = Float.POSITIVE_INFINITY;
        for(int vertex = 1; vertex < this.points.length; vertex += 3) {
          floor = Math.min(floor, this.points[vertex]);
        }
        height = this.restFloor - floor;
      }
      for(int i = 0; i < this.points.length; i += 3) {
        this.points[i] = (this.points[i] + this.pose.rootOffset[0]) * 100.0f;
        this.points[i + 1] = -(this.points[i + 1] + height) * 100.0f;
        this.points[i + 2] = -(this.points[i + 2] + this.pose.rootOffset[2]) * 100.0f;
        this.sceneNormals[i] = this.normals[i];
        this.sceneNormals[i + 1] = -this.normals[i + 1];
        this.sceneNormals[i + 2] = -this.normals[i + 2];
      }
      this.mesh.getNormals().setAll(this.sceneNormals);
      this.mesh.getPoints().setAll(this.points);
      if(this.weapon != null) {
        this.weapon.applyTransform(this.pose.weaponEuler, this.pose.weaponPos);
        this.weapon.meshView.setVisible(this.pose.weaponVisible);
      }
    }
  }
}
