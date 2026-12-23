package legend.game.posestudio;

import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.geometry.Point2D;
import javafx.scene.AmbientLight;
import javafx.scene.DepthTest;
import javafx.scene.Group;
import javafx.scene.Parent;
import javafx.scene.SceneAntialiasing;
import javafx.scene.SubScene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeView;
import javafx.scene.image.Image;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.CullFace;
import javafx.scene.shape.Cylinder;
import javafx.scene.shape.MeshView;
import javafx.scene.shape.Sphere;
import javafx.scene.shape.TriangleMesh;
import javafx.scene.shape.VertexFormat;
import javafx.util.Duration;
import org.joml.Matrix3f;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * HD Pose Studio: a 3D viewport of a rigged HD character with a skeleton overlay, click-to-select joints, a rotation gizmo (three rings) and per-joint
 * X/Y/Z controls. Standalone JavaFX (no game process); the pose is saved as JSON ({@link StudioPose}).
 * <p>
 * Scene frame: JavaFX is Y-down, so the rig (Y-up, metres) is shown at centimetres rotated 180 degrees about X: (x, y, z) -> (100x, -100y, -100z). That keeps handedness.
 * All interaction maths (rays, ring drags) is done in the rig's own source frame.
 */
public final class PoseStudioView extends StudioEditorCommands {
  // Apply the TD-55 workaround to this Haschel battle calibration from the first static pose.
  private static final String HASCHEL_BATTLE_CALIBRATION = "35f89f0f2d8287ba3927bbd846e21742d4823dcaab2f48ab3eabc1bf128cc715";
  public static final int WEAPON = -2;
  static final double S = StudioViewportCamera.SCENE_SCALE;
  static final float DEG = (float)(Math.PI / 180.0);

  final StudioRig rig;
  final boolean blockingTexture;
  final javafx.beans.property.ReadOnlyStringWrapper documentTitle = new javafx.beans.property.ReadOnlyStringWrapper();
  final StudioPose pose;
  final Path saveDir;
  /** The folder given at launch; recovery copies stay there for every character. */
  final Path launchDir;
  final StudioWeapon weapon;

  // model
  final float[] skinPos;
  final float[] skinNrm;
  final float[] meshPoints;
  final TriangleMesh mesh;
  final boolean explicitNormals;
  final float[] meshNormals;
  final MeshView meshView;
  Matrix3f[] rot;
  Vector3f[] pos;
  /** Joint positions as drawn, for the skeleton markers only: {@link #pos} except while a held draft is inspected. */
  Vector3f[] markerPos;

  // scene
  final SubScene sub;
  final Pane viewPane = new Pane();
  private final Group modelGroup = new Group();
  private final Group overlay = new Group();
  final Sphere[] markers;
  final Cylinder[] bones;
  final Sphere[] nativeMarkers;
  final Cylinder[] nativeBones;
  final Group gizmo = new Group();
  final MeshView[] rings = new MeshView[3];
  final PhongMaterial[] ringMaterial = new PhongMaterial[3];
  final PhongMaterial[] ringHot = new PhongMaterial[3];
  final Group ikGizmo = new Group();
  final Cylinder[] ikAxisShafts = new Cylinder[3];
  final Sphere[] ikAxisTips = new Sphere[3];
  final Sphere ikTargetSphere = new Sphere(1.0);
  final StudioViewportRendering viewport = new StudioViewportRendering(this);
  final PhongMaterial matIkReachable = this.viewport.flatTranslucent(Color.web("#4dd96b"), 0.85);
  final PhongMaterial matIkUnreachable = this.viewport.flatTranslucent(Color.web("#ff9933"), 0.90);
  final PhongMaterial matJoint = this.viewport.flat(Color.web("#e8d27a"));
  final PhongMaterial matFinger = this.viewport.flat(Color.web("#9fd0e8"));
  final PhongMaterial matSelected = this.viewport.flat(Color.web("#ff9a2e"));
  final PhongMaterial matBone = this.viewport.flat(Color.web("#b9c0c8"));
  private final PhongMaterial matNativeGhost = this.viewport.flat(Color.web("#4da6ff", 0.35));

  final StudioViewportCamera viewportCamera;
  final float restMinY;
  final float unit; // character height in scene cm / 100: sizes of markers and the gizmo scale with it

  // selection and editing
  int selected = -1;
  boolean dirty = true;
  boolean suppress;
  long lastEditNanos;
  record EditorSnapshot(StudioPose pose, StudioCorrectionLayer layer, StudioWeaponConstraint constraint, StudioContacts contacts,
                                boolean frameEdited, float playhead, com.google.gson.JsonObject retainedDraft,
                                Basis basis, java.util.BitSet touched, PreviewMode previewMode) { }
  final Deque<EditorSnapshot> undo = new ArrayDeque<>();
  final Deque<EditorSnapshot> redo = new ArrayDeque<>();
  /** The undo point of an edit not yet accepted, and the redo steps it displaced, so a refused edit leaves no trace. */
  EditorSnapshot pendingGesture;
  java.util.List<EditorSnapshot> pendingRedo = java.util.List.of();

  /**
   * What the preview showed at the playhead before any edit or draft, and the channels where that is a partly blended
   * correction (not editable there). Channels are those of {@link StudioKeyCompose}.
   */
  record Basis(float playhead, StudioPose shown, java.util.BitSet locked) { }
  Basis basis;
  /** The channels the user has edited at the playhead since it was last redrawn. */
  java.util.BitSet touched = new java.util.BitSet();
  boolean editRefused;

  // ring drag
  int dragAxis = -1;
  Vector3f dragNormal;
  Vector3f dragCenter;
  Vector3f dragStart;
  float[] dragEuler;
  Matrix3f dragParent;
  boolean dragLinear;
  double dragStartX;
  double dragStartY;
  double dragRadiusPx;
  Point2D dragTangent;
  Float frozenShiftY;
  float lastShiftY;

  // ui
  final BorderPane root = new BorderPane();
  final TreeView<Integer> tree = new TreeView<>();
  final Label jointLabel = new Label("No joint selected");
  final Label status = new Label("");
  final Label noticeLabel = new Label("");
  // Phase 9.1: experience modes (display only; nothing here is authoring state)
  ExperienceMode mode = ExperienceMode.load();
  final java.util.List<Runnable> modeRules = new java.util.ArrayList<>();
  final java.util.Map<String, javafx.scene.Node> modeNodes = new java.util.LinkedHashMap<>();
  final ComboBox<ExperienceMode> modeBox = new ComboBox<>();
  final ToggleButton btnTimelineMore = new ToggleButton("More timeline options");
  final ToggleButton btnTimelineBlend = new ToggleButton("Blending");
  final Label guideLabel = new Label("");
  final Label ikTargetLabel = new Label("IK Target (cm):");
  final VBox inspectorBox = new VBox(4);
  final VBox guideBox = new VBox(4);
  final Label guideHint = new Label("");
  final Label guideTitle = new Label("");
  final Label guideDesc = new Label("");
  final Label guideSteps = new Label("");
  final Label guideScope = new Label("");
  final Label replayNote = new Label("");
  final Button btnGuideClose = new Button("Close guide");
  GuidedTask activeTask;
  final StudioEditorHelp editorHelp;
  final StudioProjectDialogs projectDialogs;
  final StudioLiveGamePanel liveGame = new StudioLiveGamePanel(this);
  final Label ikIntroLabel = new Label("");
  final Button btnSnapPrimary = new Button("Snap RightHand");
  final Button btnSnapSecondary = new Button("Snap LeftHand");
  final Label scopeEffectLabel = new Label("");
  final javafx.scene.control.ListView<String> partsList = new javafx.scene.control.ListView<>();
  enum InspectorTab { POSE, IK, WEAPON, BATTLE, DISPLAY, LIVE_GAME, IMPORTED, DIAGNOSTICS, PACKAGE }

  final java.util.Map<InspectorTab, Tab> inspectorTabList = new java.util.EnumMap<>(InspectorTab.class);
  final java.util.List<Integer> partJoints = new java.util.ArrayList<>();
  boolean partsSync;
  final PauseTransition noticeTimer = new PauseTransition(Duration.seconds(7));
  volatile boolean disposed;
  private final AnimationTimer frameTimer = new AnimationTimer() {
    @Override
    public void handle(final long now) {
      PoseStudioView.this.timelineControls.tickPlayback(now);
      PoseStudioView.this.viewport.flush();
      PoseStudioView.this.experience.pollGameStatus(now);
    }
  };
  long lastGameStatusCheck;
  /** Status messages of this window, newest first, so a long or replaced one can still be read. */
  final java.util.ArrayDeque<String> recentMessages = new java.util.ArrayDeque<>();
  private final java.util.Set<javafx.scene.control.Dialog<?>> importDialogs = new java.util.HashSet<>();
  final Slider[] sliders = new Slider[3];
  final Spinner<Double>[] spinners = new Spinner[3];
  final Label[] axisLabels = new Label[3];
  final Slider[] moveSliders = new Slider[3];
  final Spinner<Double>[] moveSpinners = new Spinner[3];
  final CheckBox groundBox = new CheckBox("Keep the lowest point on the floor (Up / down is automatic)");
  final CheckBox mirror = new CheckBox("Mirror to the opposite side");
  final CheckBox limits = new CheckBox("Anatomical limits");
  final CheckBox showSkeleton = new CheckBox("Skeleton");
  final CheckBox showFingers = new CheckBox("Fingers");
  final CheckBox showModel = new CheckBox("Model");
  final CheckBox showWeapon = new CheckBox("Weapon");
  final Label moveSectionLabel = new Label("Pelvis position (cm)");
  final RadioButton localAxes = new RadioButton("Bone axes");
  final RadioButton worldAxes = new RadioButton("World axes");
  final StudioIK ik;
  // Phase 10: environmental contacts (editor only)
  final StudioContacts contacts = new StudioContacts();
  boolean contactBusy;
  boolean contactAction;
  final StudioContactPanel contactPanel = new StudioContactPanel(this);
  final javafx.scene.shape.Box contactPlane = new javafx.scene.shape.Box(260, 0.4, 260);
  final Sphere[] contactMarkers = new Sphere[StudioIK.Limb.values().length];
  final PhongMaterial matContactHeld = this.viewport.flatTranslucent(Color.web("#2d9cdb"), 0.90);
  boolean ikMode;
  StudioIK.Limb activeIkLimb;
  final Vector3f ikTargetWorld = new Vector3f();
  final Vector3f ikBasePoleDir = new Vector3f(0, 0, -1);
  final Vector3f ikPoleDir = new Vector3f(0, 0, -1);
  float ikPoleRollDeg;
  final Matrix3f ikMaintainRot = new Matrix3f();
  final StudioIK.SolveResult ikResult = new StudioIK.SolveResult();
  int ikDragAxis = -1;
  Vector3f ikDragAxisVec;
  Vector3f ikDragNormal;
  Vector3f ikDragStartHit;
  Vector3f ikDragStartTarget;
  final ToggleButton btnModeFk = new ToggleButton("FK — Rotate joints");
  final ToggleButton btnModeIk = new ToggleButton("IK — Move hands and feet");
  final ComboBox<StudioIK.Limb> ikLimbBox = new ComboBox<>();
  @SuppressWarnings("unchecked")
  final Spinner<Double>[] ikTargetSpinners = new Spinner[3];
  final CheckBox ikMaintainOrientBox = new CheckBox("Maintain Orientation");
  final Slider ikPoleSlider = new Slider(-180, 180, 0);
  final Label ikInfoLabel = new Label("Select a hand or foot");
  final Label ikReachLabel = new Label("");
  final VBox ikPanel = new VBox(5);
  final StudioWeaponConstraint weaponConstraint = new StudioWeaponConstraint();
  final Sphere primaryGripMarker = new Sphere(1.0);
  final Sphere secondaryGripMarker = new Sphere(1.0);
  int selectedGripIndex = -1;
  final ComboBox<StudioWeaponConstraint.Mode> weaponConstraintModeBox = new ComboBox<>();
  final ComboBox<StudioIK.Limb> primaryHandBox = new ComboBox<>();
  final ComboBox<StudioIK.Limb> secondaryHandBox = new ComboBox<>();
  final CheckBox lockPrimaryBox = new CheckBox("Lock");
  final CheckBox lockSecondaryBox = new CheckBox("Lock");
  final CheckBox orientPrimaryBox = new CheckBox("Keep Orient");
  final CheckBox orientSecondaryBox = new CheckBox("Keep Orient");
  final Label primaryErrLabel = new Label("Primary: not captured");
  final Label secondaryErrLabel = new Label("Secondary: not captured");
  final Button btnBakeGrips = new Button("Bake Grips...");
  final StudioWindowLayout windowLayout = new StudioWindowLayout();
  final TabPane inspectorTabs = new TabPane();
  MenuBar menuBar;
  final PauseTransition autosave = new PauseTransition(Duration.millis(500));
  final Path workingFile;
  /** True after the user chose Discard for a pose with no animation open. */
  boolean discardedPose;
  final Path savedFile;
  final Path animWorkingFile;
  final Path animSavedFile;

  // timeline / playback & non-destructive correction layer (M2/M3)
  public enum PreviewMode { NATIVE, CORRECTED, BLENDED }

  StudioClip clip;
  final StudioPose nativeSamplePose;
  final StudioCorrectionLayer correctionLayer = new StudioCorrectionLayer();
  private StudioCorrectionLayer.CorrectiveKeyframe clipboardKeyframe;
  StudioCorrectionLayer.CorrectiveKeyframe draggingKeyframe;
  // Phase 9: multi-key selection (key positions, so it survives undo copies), clipboard, group drag, project file
  final java.util.TreeSet<Float> selectedKeys = new java.util.TreeSet<>();
  Float selectionAnchor;
  StudioKeyOps.Clipboard keyClipboard;
  java.util.List<Float> dragStartPositions;
  float dragGrabKey;
  boolean dragUndoPushed;
  EditorSnapshot dragSnapshot;
  Path currentProjectFile;
  String projectFileRevision;
  String savedPoseRevision;
  String workingPoseRevision;
  String savedClipRevision;
  final DocumentTransition<AuthoringState> document = new DocumentTransition<>();
  Path recoveryFile;
  String recoveryRevision = "";
  AuthoringState recoveredState;
  String recoveryOriginal = "";
  BaselineRefs projectBaselineRefs;

  record AuthoringState(boolean production, String baselineRevision, com.google.gson.JsonObject content) { }
  final Label selectionLabel = new Label("");
  final Button btnImportPose = new Button("Import Pose...");
  final Button btnMoveKeys = new Button("Move...");
  final Button btnAdjust = new Button("Adjust...");
  float playheadKeyPos;
  boolean playing;
  boolean samplingClip;
  boolean unsavedFrameEdits;
  com.google.gson.JsonObject retainedDraft;
  /** The pose as last shown or recorded: a redraw request that leaves it unchanged is not an edit. */
  StudioPose shownPose;
  boolean syncingBlendControls;
  PreviewMode previewMode = this.mode == ExperienceMode.BEGINNER ? PreviewMode.CORRECTED : PreviewMode.BLENDED;
  long lastPlaybackNanos;
  double playbackSpeed = 1.0;

  final Button btnFirst = new Button("|< Stop");
  final Button btnPrevKey = new Button("<K");
  final Button btnPrevFrame = new Button("<F");
  final Button btnPlay = new Button("Play");
  final Button btnNextFrame = new Button("F>");
  final Button btnNextKey = new Button("K>");
  final Button btnLast = new Button(">|");
  final CheckBox loopBox = new CheckBox("Loop");
  final ComboBox<String> speedBox = new ComboBox<>();
  final Spinner<Integer> rangeStartSpin = new Spinner<>(0, 0, 0);
  final Spinner<Integer> rangeEndSpin = new Spinner<>(0, 0, 0);
  final Label timeLabel = new Label("Static pose (no animation loaded)");
  final Label provenanceLabel = new Label("");
  final Label unsavedLabel = new Label("");
  final Button btnReturnToDraft = new Button("Return to draft");
  final Button btnDiscardDraft = new Button("Discard draft");
  final FlowPane draftBar = new FlowPane(6, 4);
  boolean handlingRetainedDraftConflict;
  enum DraftConflictChoice { RETURN_TO_DRAFT, DISCARD_AND_EDIT, CANCEL }
  java.util.function.Supplier<DraftConflictChoice> draftConflictAnswerForTest;
  final Button btnLoadAnim = new Button("Load Animation...");
  final Button btnSaveAnim = new Button("Save");
  final MenuItem menuSave = new MenuItem("Save (Ctrl+S)");
  final MenuItem menuSaveAs = new MenuItem("Save As... (Ctrl+Shift+S)");
  final Button btnLoadProject = new Button("Load Project...");
  final Button btnExportCorr = new Button("Export Correction");
  final Button btnSaveAs = new Button("Save As...");
  final Button btnResetNative = new Button("Reset to Native");
  final ComboBox<StudioCorrectionLayer.WeaponAttachMode> weaponModeBox = new ComboBox<>();
  final float[] activeHandRelPos = new float[3];
  final float[] activeHandRelEuler = new float[3];
  boolean hasActiveHandRelative;

  // M2 controls
  final Button btnInsertKey = new Button("Insert Key");
  final Button btnDeleteKey = new Button("Delete Key");
  final Button btnCopyKey = new Button("Copies the selected keys (or the key under the playhead) so they can be pasted elsewhere. The gaps between them are remembered.");
  final Button btnPasteKey = new Button("Pastes the copied keys so the first one lands on the playhead. If any key is already at one of those spots nothing is pasted, so you never lose work by accident.");
  final Button btnDupKey = new Button("Duplicate...");
  final Button btnResetFrame = new Button("Reset Frame");
  final CheckBox autoKeyBox = new CheckBox("Auto Key");
  final ComboBox<StudioCorrectionLayer.Scope> scopeBox = new ComboBox<>();
  final ComboBox<BodyRegion> regionBox = new ComboBox<>();
  final TreeView<TrackNode> trackTree = new TreeView<>();

  // M3 controls
  final ToggleGroup previewGroup = new ToggleGroup();
  final ToggleButton btnModeNative = new ToggleButton("Native");
  final ToggleButton btnModeCorrected = new ToggleButton("Corrected");
  final ToggleButton btnModeBlended = new ToggleButton("Blended");
  final CheckBox nativeGhostBox = new CheckBox("Native Ghost");
  final CheckBox blendRangeBox = new CheckBox("Use fade range");
  final Spinner<Double> blendInStartSpin = new Spinner<>(0.0, 1000.0, 0.0, 1.0);
  final Spinner<Double> blendInEndSpin = new Spinner<>(0.0, 1000.0, 0.0, 1.0);
  final Spinner<Double> blendOutStartSpin = new Spinner<>(0.0, 1000.0, 0.0, 1.0);
  final Spinner<Double> blendOutEndSpin = new Spinner<>(0.0, 1000.0, 0.0, 1.0);
  final Slider strengthSlider = new Slider(0.0, 100.0, 100.0);
  final Label strengthLabel = new Label("100%");
  final ComboBox<StudioCorrectionLayer.Easing> easingBox = new ComboBox<>();
  final CheckBox holdPoseBox = new CheckBox("Hold Pose");

  final Group trajectoryGroup = new Group();
  @FunctionalInterface
  public interface ContextSwitcher {
    void switchTo(Path rigDir, Path weaponDir, Path animFile, String character) throws Exception;

    default void switchToWithCorrection(final Path rigDir, final Path weaponDir, final Path animFile, final String character,
                                        final Path correctionFile, final String displayName, final BattleTimelineResolver.CorrectionState corrState) throws Exception {
      this.switchTo(rigDir, weaponDir, animFile, character);
    }

    default void switchDocument(final StudioRig rig, final StudioWeapon weapon, final java.util.function.Consumer<PoseStudioView> install) throws Exception {
      throw new IOException("This window cannot open a document for a different character, rig or weapon.");
    }
  }
  private ContextSwitcher contextSwitcher;
  final StudioBattlePanel battlePanel = new StudioBattlePanel(this);
  Path clipFile;
  final StudioTimelineTrack timelineTrack = new StudioTimelineTrack(this);

  record TrackNode(String label, BodyRegion region, int jointIndex) {
    @Override public String toString() { return this.label; }
  }

  final StudioDraftWorkflow drafts = new StudioDraftWorkflow(this);
  final StudioEditorExperience experience = new StudioEditorExperience(this);
  final StudioPoseEdits poseEdits = new StudioPoseEdits(this);
  final StudioGizmoInteraction gizmos = new StudioGizmoInteraction(this);
  final StudioContactEditing contactEdits = new StudioContactEditing(this);
  final StudioInspectorAssembly inspector = new StudioInspectorAssembly(this);
  final StudioTimelineControls timelineControls = new StudioTimelineControls(this);
  final StudioCorrectionKeys correctionKeys = new StudioCorrectionKeys(this);
  final StudioDocumentWorkflow documents = new StudioDocumentWorkflow(this);

  @Override
  PoseStudioView editorView() {
    return this;
  }

  boolean writeFile(final Path target, final boolean announce) {
    return this.documents.writeFile(target, announce);
  }

  void export() {
    this.documents.export();
  }

  public PoseStudioView(final StudioRig rig, final Path textureFile, final Path saveDir, final boolean blockingTexture) {
    this(rig, textureFile, saveDir, blockingTexture, null, null);
  }

  public PoseStudioView(final StudioRig rig, final Path textureFile, final Path saveDir, final boolean blockingTexture, final StudioWeapon weapon) {
    this(rig, textureFile, saveDir, blockingTexture, weapon, null);
  }

  public PoseStudioView(final StudioRig rig, final Path textureFile, final Path saveDir, final boolean blockingTexture, final StudioWeapon weapon, final Path animFile) {
    this.rig = rig;
    this.blockingTexture = blockingTexture;
    this.ik = new StudioIK(rig);
    this.pose = new StudioPose(rig.jointCount);
    this.nativeSamplePose = new StudioPose(rig.jointCount);
    this.launchDir = saveDir;
    final StudioFolders.Choice folder = StudioFolders.choose(saveDir, rig);
    this.saveDir = folder.folder();
    this.editorHelp = new StudioEditorHelp(this.saveDir, this.experience::contextHelpTopic, this::say, this.poseEdits::notice);
    this.projectDialogs = new StudioProjectDialogs(this, this.saveDir);
    if(!folder.note().isEmpty()) {
      javafx.application.Platform.runLater(() -> this.say(folder.note()));
    }
    this.weapon = weapon;
    this.workingFile = this.saveDir.resolve(rig.character + ".working.pose.json");
    this.savedFile = this.saveDir.resolve(rig.character + ".pose.json");
    this.animWorkingFile = this.saveDir.resolve(rig.character + ".working.anim.json");
    this.animSavedFile = this.saveDir.resolve(rig.character + ".anim.json");

    this.skinPos = new float[rig.vertexCount * 3];
    this.skinNrm = new float[rig.vertexCount * 3];
    this.meshPoints = new float[rig.vertexCount * 3];
    // Keep the native mesh layout fixed across pose changes so high-poly rigs (e.g. Miranda, Haschel, Albert) never split past Prism's 65,535-vertex D3D9 limit.
    final boolean allowExplicitNormals = !Boolean.getBoolean("posestudio.computedNormals");
    this.explicitNormals = allowExplicitNormals && rig.restNormals != null && rig.restNormals.length == rig.vertexCount * 3;
    this.meshNormals = this.explicitNormals ? new float[rig.vertexCount * 3] : null;
    this.mesh = new TriangleMesh(this.explicitNormals ? VertexFormat.POINT_NORMAL_TEXCOORD : VertexFormat.POINT_TEXCOORD);
    this.mesh.getTexCoords().setAll(rig.uvs);
    final int stride = this.explicitNormals ? 3 : 2;
    final int[] faces = new int[rig.indices.length * stride];
    for(int i = 0; i < rig.indices.length; i++) {
      for(int k = 0; k < stride; k++) {
        faces[i * stride + k] = rig.indices[i];
      }
    }
    this.mesh.getFaces().setAll(faces);
    final int[] smoothing = new int[rig.indices.length / 3];
    java.util.Arrays.fill(smoothing, 1);
    this.mesh.getFaceSmoothingGroups().setAll(smoothing);
    this.meshView = new MeshView(this.mesh);
    this.meshView.setCullFace(Boolean.getBoolean("posestudio.noCull") ? CullFace.NONE : CullFace.BACK);
    this.meshView.setMouseTransparent(true);
    final PhongMaterial skin = new PhongMaterial(Color.gray(0.82));
    skin.setSpecularColor(Color.gray(0.08));
    if(textureFile != null && Files.exists(textureFile)) {
      final Image image = new Image(textureFile.toUri().toString(), 2048, 2048, true, true, !blockingTexture);
      skin.setDiffuseMap(image);
      skin.setDiffuseColor(Color.WHITE);
    }
    this.meshView.setMaterial(skin);
    this.modelGroup.getChildren().add(this.meshView);
    if(this.weapon != null) {
      this.weapon.meshView.setOnMouseClicked(e -> {
        if(e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
          this.viewport.select(WEAPON);
        }
        e.consume();
      });
      this.weapon.meshView.setOnMousePressed(MouseEvent::consume);
      this.modelGroup.getChildren().add(this.weapon.meshView);
    }

    float minY = Float.MAX_VALUE;
    float maxY = -Float.MAX_VALUE;
    for(int i = 0; i < rig.vertexCount; i++) {
      minY = Math.min(minY, rig.restPositions[i * 3 + 1]);
      maxY = Math.max(maxY, rig.restPositions[i * 3 + 1]);
    }
    this.unit = (float)((maxY - minY) * S / 100.0);
    this.restMinY = minY;
    this.viewportCamera = new StudioViewportCamera(rig.forward, minY, maxY, () -> {
      if(this.pos != null) {
        this.viewport.updateOverlay();
      }
    });

    // joint markers and bones (+ optional semi-transparent native ghost skeleton)
    this.markers = new Sphere[rig.jointCount];
    this.bones = new Cylinder[rig.jointCount];
    this.nativeMarkers = new Sphere[rig.jointCount];
    this.nativeBones = new Cylinder[rig.jointCount];
    for(int j = 0; j < rig.jointCount; j++) {
      if(rig.names[j].equals("neutral_bone")) {
        continue;
      }
      final int joint = j;
      final Sphere m = new Sphere(1.0, 12);
      m.setMaterial(this.matJoint);
      m.setDepthTest(DepthTest.DISABLE);
      m.setOnMouseClicked(e -> {
        if(e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
          this.viewport.select(joint);
        }
        e.consume();
      });
      m.setOnMousePressed(MouseEvent::consume);
      this.markers[j] = m;

      final Sphere nm = new Sphere(1.0, 8);
      nm.setMaterial(this.matNativeGhost);
      nm.setDepthTest(DepthTest.DISABLE);
      nm.setMouseTransparent(true);
      nm.setVisible(false);
      this.nativeMarkers[j] = nm;
      this.overlay.getChildren().add(nm);

      if(rig.parents[j] >= 0 && !rig.names[rig.parents[j]].equals("neutral_bone")) {
        final Cylinder b = new Cylinder(0.3, 1.0, 6);
        b.setMaterial(this.matBone);
        b.setDepthTest(DepthTest.DISABLE);
        b.setMouseTransparent(true);
        this.bones[j] = b;
        this.overlay.getChildren().add(b);

        final Cylinder nb = new Cylinder(0.22, 1.0, 6);
        nb.setMaterial(this.matNativeGhost);
        nb.setDepthTest(DepthTest.DISABLE);
        nb.setMouseTransparent(true);
        nb.setVisible(false);
        this.nativeBones[j] = nb;
        this.overlay.getChildren().add(nb);
      }
    }
    for(final Sphere m : this.markers) {
      if(m != null) {
        this.overlay.getChildren().add(m);
      }
    }

    // gizmo (semi-transparent rings with larger diameter so the joint/hand behind remains clearly visible)
    final Color[] axisColors = {Color.web("#ff4d4d"), Color.web("#4dd96b"), Color.web("#4d8dff")};
    for(int k = 0; k < 3; k++) {
      final int axis = k;
      this.ringMaterial[k] = this.viewport.flatTranslucent(axisColors[k], 0.45);
      this.ringHot[k] = this.viewport.flatTranslucent(axisColors[k].interpolate(Color.WHITE, 0.45), 0.85);
      final MeshView ring = new MeshView(StudioViewportRendering.torus(1.0, 0.045, 72, 10));
      ring.setMaterial(this.ringMaterial[k]);
      ring.setCullFace(CullFace.NONE);
      ring.setDepthTest(DepthTest.DISABLE);
      ring.setOnMouseEntered(e -> ring.setMaterial(this.ringHot[axis]));
      ring.setOnMouseExited(e -> {
        if(this.dragAxis != axis) {
          ring.setMaterial(this.ringMaterial[axis]);
        }
      });
      ring.setOnMousePressed(e -> {
        if(e.getButton() == MouseButton.PRIMARY) {
          final javafx.geometry.Point2D p = this.viewport.toViewPoint(e.getSceneX(), e.getSceneY());
          this.gizmos.beginRingDrag(axis, p.getX(), p.getY());
        }
        e.consume();
      });
      ring.setOnMouseDragged(e -> {
        if(this.dragAxis == axis) {
          final javafx.geometry.Point2D p = this.viewport.toViewPoint(e.getSceneX(), e.getSceneY());
          this.gizmos.dragRing(p.getX(), p.getY());
        }
        e.consume();
      });
      ring.setOnMouseReleased(e -> {
        this.gizmos.endRingDrag();
        ring.setMaterial(this.ringMaterial[axis]);
        e.consume();
      });
      this.rings[k] = ring;
      this.gizmo.getChildren().add(ring);
    }
    this.gizmo.setVisible(false);
    this.overlay.getChildren().add(this.gizmo);
    this.viewport.buildIkGizmo(axisColors);
    this.overlay.getChildren().add(this.ikGizmo);
    this.contactPlane.setMaterial(this.viewport.flatTranslucent(Color.web("#7a8ca8"), 0.22));
    this.contactPlane.setCullFace(CullFace.NONE);
    this.contactPlane.setVisible(false);
    this.contactPlane.setMouseTransparent(true);
    this.overlay.getChildren().add(this.contactPlane);
    for(int i = 0; i < this.contactMarkers.length; i++) {
      final Sphere m = new Sphere(1.0);
      m.setMaterial(this.matContactHeld);
      m.setCullFace(CullFace.NONE);
      m.setDepthTest(DepthTest.DISABLE);
      m.setMouseTransparent(true);
      m.setVisible(false);
      this.contactMarkers[i] = m;
      this.overlay.getChildren().add(m);
    }
    this.viewport.buildGripMarkers();
    this.overlay.getChildren().addAll(this.primaryGripMarker, this.secondaryGripMarker, this.trajectoryGroup);

    final Group world = new Group(this.modelGroup, this.liveGame.observationScene(), new AmbientLight(Color.gray(0.5)), this.viewportCamera.headlight(), this.overlay, this.viewportCamera.camera());
    this.sub = new SubScene(world, 800, 700, true, SceneAntialiasing.BALANCED);
    this.sub.setCamera(this.viewportCamera.camera());
    this.sub.setFill(Color.web("#2b2f36"));
    this.viewPane.getChildren().add(this.sub);
    this.sub.widthProperty().bind(this.viewPane.widthProperty());
    this.sub.heightProperty().bind(this.viewPane.heightProperty());
    this.viewportCamera.installControls(this.sub, this.viewPane);

    this.inspector.buildUi();
    this.autosave.setOnFinished(e -> {
      if(this.clip != null) {
        this.documents.snapshotForRecovery();
      } else {
        this.discardedPose = false;
        this.documents.writeFile(this.workingFile, false);
      }
    });
    this.documents.tryLoadSaved(animFile);
    this.document.saved(this.drafts.authoringState());
    this.experience.applyExperienceMode();
    this.viewport.recompute();
    this.viewportCamera.updateCamera();
    this.timelineControls.updateTimelineUi();
    this.frameTimer.start();
  }

  public Parent root() {
    return this.root;
  }

  public StudioPose pose() {
    return this.pose;
  }

  public StudioRig rig() {
    return this.rig;
  }

  public SubScene subScene() {
    return this.sub;
  }

  public int selected() {
    return this.selected;
  }

  public void setContextSwitcher(final ContextSwitcher switcher) {
    this.contextSwitcher = switcher;
  }

  /** Releases resources owned by this editor. Call on the JavaFX thread. */
  public void dispose() {
    if(this.disposed) {
      return;
    }
    this.disposed = true;
    this.playing = false;
    this.frameTimer.stop();
    this.autosave.stop();
    this.autosave.setOnFinished(null);
    this.noticeTimer.stop();
    this.noticeTimer.setOnFinished(null);
    this.contextSwitcher = null;
    if(this.diagnosticsPanel != null) {
      this.diagnosticsPanel.dispose();
    }
    if(this.importedPanel != null) {
      this.importedPanel.dispose();
    }
    for(final var dialog : java.util.List.copyOf(this.importDialogs)) {
      dialog.close();
    }
    this.liveShutdown();
    this.liveGame.closeObservation();
    this.sub.widthProperty().unbind();
    this.sub.heightProperty().unbind();
    this.viewPane.getChildren().remove(this.sub);
  }

  boolean isDisposed() {
    return this.disposed;
  }

  void showImportDialog(final javafx.scene.control.Dialog<?> dialog, final Runnable onHidden) {
    if(this.disposed) {
      return;
    }
    this.importDialogs.add(dialog);
    dialog.setOnHidden(e -> {
      this.importDialogs.remove(dialog);
      onHidden.run();
    });
    dialog.show();
  }

  WeaponImportUi weaponImportUi;
  ImportedCharacterPanel importedPanel;

  /** Test hook: whether the viewport mesh gives JavaFX explicit normals. */
  boolean meshUsesExplicitNormals() {
    return this.explicitNormals;
  }

  /** Test hook: the titles of the inspector tabs in the order shown. */
  java.util.List<String> inspectorTabTitles() {
    return this.inspectorTabs.getTabs().stream().map(Tab::getText).toList();
  }

  /** Test hook: the Imported tab of a calibrated imported character (null otherwise). */
  ImportedCharacterPanel importedPanel() {
    return this.importedPanel;
  }

  StudioDiagnosticsPanel diagnosticsPanel;

  /** Phase 12B.2 hook: the Diagnostics tab of a calibrated imported character (null otherwise). */
  StudioDiagnosticsPanel diagnosticsPanel() {
    return this.diagnosticsPanel;
  }

  /** Phase 12B.2: the file of the loaded clip (null when it was not loaded from a file). */
  Path clipFileForDiagnostics() {
    return this.clipFile;
  }

  /** Phase 12B.2: the loaded weapon (null when none). */
  StudioWeapon weaponForDiagnostics() {
    return this.weapon;
  }

  /** Phase 12C hook: the Package tab of a calibrated imported character (null otherwise). */
  StudioPackagePanel packagePanel() {
    return this.packagePanel;
  }

  StudioPackagePanel packagePanel;

  /** Phase 12C: the correction scope chosen in the editor (recorded in a packaged correction). */
  StudioCorrectionLayer.Scope scopeForPackage() {
    final StudioCorrectionLayer.Scope s = this.scopeBox.getValue();
    return s != null ? s : StudioCorrectionLayer.Scope.SELECTED_JOINTS;
  }

  /** Phase 12B.2: runs {@code r} whenever the experience level is applied (wording of lists that depend on it). */
  void addModeRule(final Runnable r) {
    this.modeRules.add(r);
  }

  Path saveDirForImport() {
    return this.saveDir;
  }

  void importSay(final String text) {
    this.say(text);
  }

  /** Phase 12B.1: opens a calibrated imported character (rig folder, optional first animation) in this window. */
  void importSwitchCharacter(final Path rigDir, final Path animFile, final String character) throws Exception {
    this.switchDocumentContext(rigDir, null, animFile, character, "open an imported character");
  }

  void openPreparedImportedCharacter(final Path rigDir, final String character) throws Exception {
    if(this.contextSwitcher == null) {
      this.say("Cannot load the imported character here (no character switcher in this window).");
      return;
    }
    this.contextSwitcher.switchTo(rigDir, null, null, character);
    if(!this.disposed) {
      this.drafts.endAuthoringSession();
    }
  }

  /** The workspace root, found from the rig that is open. */
  Path explorerWorkspace() {
    return BattleAssetCatalog.findWorkspaceRoot(this.rig.rigDir);
  }

  void explorerSay(final String text) {
    this.say(text);
  }

  String explorerContextNotice(final ExplorerOpen.Plan plan) {
    if(this.hasLiveConnection() && (plan.intakeDir() != null || plan.clipFile() == null
      || !this.rig.rigDir.equals(plan.rigDir().toAbsolutePath().normalize()))) {
      return "Opening this editor context restores any temporary preview and reconnects to the game.";
    }
    return "";
  }

  /**
   * Opens what the Scene Explorer resolved, through the same switcher and unsaved-changes question as the Battle tab. Returns false when the user kept their edits or nothing could be opened;
   * nothing is substituted.
   */
  boolean explorerOpen(final ExplorerOpen.Plan plan) {
    try {
      if(plan.intakeDir() != null) {
        CharacterImportUi.openSaved(this, plan.intakeDir());   // asks about unsaved edits itself and explains refusals
        return true;
      }
      if(this.contextSwitcher == null) {
        this.say("Cannot open here: this window has no character switcher.");
        return false;
      }
      if(plan.clipFile() != null && this.rig.rigDir.equals(plan.rigDir().toAbsolutePath().normalize())) {
        return this.documents.loadClip(plan.clipFile());
      }
      return this.switchDocumentContext(plan.rigDir(), plan.weaponDir(), plan.clipFile(), plan.characterId(), "open " + plan.entry().title());
    } catch(final Exception ex) {
      this.say("Scene Explorer could not open " + plan.entry().title() + ": " + ex.getMessage());
      return false;
    }
  }

  boolean switchDocumentContext(final Path rigDir, final Path weaponDir, final Path clipFile, final String character, final String action) throws Exception {
    return this.switchDocumentContext(rigDir, weaponDir, clipFile, character, action, null, "", BattleTimelineResolver.CorrectionState.NONE);
  }

  boolean switchDocumentContext(final Path rigDir, final Path weaponDir, final Path clipFile, final String character, final String action,
                                final Path correctionFile, final String displayName, final BattleTimelineResolver.CorrectionState corrState) throws Exception {
    if(this.contextSwitcher == null || !this.drafts.allowDocumentReplacement(action)) {
      return false;
    }
    this.contextSwitcher.switchToWithCorrection(rigDir, weaponDir, clipFile, character, correctionFile, displayName, corrState);
    if(!this.disposed) {
      this.drafts.endAuthoringSession();
    }
    return true;
  }

  void importSwitch(final Path rigDir, final Path weaponDir, final String character) throws Exception {
    this.switchDocumentContext(rigDir, weaponDir, null, character, "open an imported weapon");
  }

  /** Test and screenshot hook: the placement panel of a loaded imported weapon (null otherwise). */
  WeaponImportUi weaponImportUi() {
    return this.weaponImportUi;
  }

  /** Test and screenshot hook: brings the named inspector tab (for example "Weapon") to the front. */
  boolean selectInspectorTab(final String text) {
    for(final Tab t : this.inspectorTabs.getTabs()) {
      if(text.equals(t.getText())) {
        this.inspectorTabs.getSelectionModel().select(t);
        return true;
      }
    }
    return false;
  }

  boolean selectInspectorTab(final InspectorTab feature) {
    final Tab tab = this.inspectorTabList.get(feature);
    if(tab != null && this.inspectorTabs.getTabs().contains(tab)) {
      this.inspectorTabs.getSelectionModel().select(tab);
      return true;
    }
    return false;
  }

  InspectorTab selectedInspectorTab() {
    final Tab tab = this.inspectorTabs.getSelectionModel().getSelectedItem();
    return tab == null ? InspectorTab.POSE : (InspectorTab)tab.getUserData();
  }

  /** Called once after an imported weapon was loaded: puts it into the chosen hand so it can be seen at once. */
  public void attachImportedWeapon() {
    if(this.weapon != null && this.weapon.imported) {
      this.poseEdits.snapWeaponToHand(this.weapon.handJoint, this.weapon.handPoint);
      this.say("Imported weapon " + this.weapon.name + " is shown in the " + this.weapon.handJoint + ". " + StudioWeaponImporter.STATUS_TEXT);
    }
  }

  /** On unless the user has turned it off. */
  static boolean autoKeyPreference() {
    return StudioDraftWorkflow.autoKeyPreference();
  }

  /**
   * Marks a draft from an older version that cannot be read safely ({@link StudioKeyCompose#legacyEdits}). It stays
   * exactly as stored, can be looked at or discarded, and never becomes a correction. The mark travels with the draft, so
   * saving, reopening, undo and later changes to the keys cannot turn it into a trusted draft.
   *
   * <p>Isolation: its values never enter {@link #pose}. Only {@link #drawnPose()} reads them, for the 3D view and the
   * number boxes. Everything that keys, solves, captures or writes works from {@link #pose}.
   */
  static final String UNVERIFIED_DRAFT = "unverified_legacy";
  String unverifiedDraftMessage() {
    return "This unsaved draft was saved by an older version and may hold partly blended values, so it cannot be added as a correction. "
      + "Your stored corrections are unchanged. To continue, press Discard draft, switch Preview to " + this.btnModeCorrected.getText()
      + " and make the change again. Use Save As first to keep a copy of the draft.";
  }

  static final String UNVERIFIED_POSE_FILE_MESSAGE = "No pose file was written: this frame shows an older view-only draft. "
    + "Move to another frame, or press Discard draft, then save the pose.";

  /** Test hook (Phase 13): answers the "discard unsaved edits?" question without a dialog. Null in normal use. */
  java.util.function.Predicate<String> discardAnswerForTest;

  static void showNode(final javafx.scene.Node n, final boolean visible) {
    n.setVisible(visible);
    n.setManaged(visible);
  }

  public enum GuidedTask {
    POSTURE("Correct body posture", "Pick a body part and rotate its joints."),
    HAND_FOOT("Reposition a hand or foot", "Drag a hand or foot; the elbow or knee follows."),
    WEAPON_PLACEMENT("Correct weapon placement", "Move and turn the weapon."),
    WEAPON_GRIP("Correct weapon grip", "Set where each hand holds the weapon."),
    MOVE_CHARACTER("Move the whole character", "Shift the entire character without changing the pose."),
    ANIMATION_SEGMENT("Correct an animation segment", "Fix several frames of a loaded animation."),
    FOOT_PLACEMENT("Fix foot placement", "Keep a foot (or hand) planted while you move the body.");

    public final String label;
    public final String tooltip;

    GuidedTask(final String label, final String tooltip) {
      this.label = label;
      this.tooltip = tooltip;
    }
  }

  /** The plain text of a help topic (test hook). */
  String helpTopicText(final String id) {
    return this.editorHelp.helpTopicText(id);
  }

  Path manualFile() {
    return this.editorHelp.manualFile();
  }

  void openHelpTopic(final String id) {
    this.editorHelp.openHelpTopic(id);
  }

  void setHelpOpenerForTest(final java.util.function.Consumer<String> opener) {
    this.editorHelp.setHelpOpenerForTest(opener);
  }

  void setManualOpenerForTest(final java.util.function.Consumer<Path> opener) {
    this.editorHelp.setManualOpenerForTest(opener);
  }

  /** The menu item with this label (test hook; walks the menu bar). */
  MenuItem findMenuItem(final String label) {
    final java.util.ArrayDeque<MenuItem> todo = new java.util.ArrayDeque<>();
    if(this.menuBar != null) {
      todo.addAll(this.menuBar.getMenus());
    }
    while(!todo.isEmpty()) {
      final MenuItem mi = todo.poll();
      if(label.equals(mi.getText())) {
        return mi;
      }
      if(mi instanceof Menu m) {
        todo.addAll(m.getItems());
      }
    }
    return null;
  }

  javafx.scene.control.MenuButton buildHelpMenuButton() {
    final javafx.scene.control.MenuButton button = this.editorHelp.buildHelpMenuButton();
    this.modeNodes.put("quick.help", button);
    return button;
  }

  static Tooltip tip(final String text) {
    final Tooltip t = new Tooltip(text);
    t.setWrapText(true);
    t.setMaxWidth(380);
    t.setShowDelay(Duration.millis(350));
    t.setShowDuration(Duration.seconds(40));
    return t;
  }

  /** An alert whose text wraps and whose window can grow, so long explanations are never cut off. */
  static Alert mkAlert(final Alert.AlertType type, final String message, final ButtonType... buttons) {
    final Alert a = new Alert(type, message, buttons);
    a.setResizable(true);
    a.getDialogPane().setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
    a.getDialogPane().setMinWidth(440);
    return a;
  }

  void setLiveObservationUi(final boolean value) {
    this.timelineControls.setPlaying(false);
    this.modelGroup.setVisible(!value);
    this.overlay.setVisible(!value);
    this.windowLayout.setEditingPanelsDisabled(value);
    this.root.getTop().setDisable(value);
    final Tab liveTab = this.inspectorTabList.get(InspectorTab.LIVE_GAME);
    for(final Tab tab : this.inspectorTabs.getTabs()) {
      if(tab != liveTab) {
        tab.setDisable(value);
      }
    }
    if(value) {
      this.selectInspectorTab(InspectorTab.LIVE_GAME);
    }
  }

  void openLiveTimeline(final ProductionBaseline.Reference reference, final StudioCorrectionLayer layer) {
    this.documents.installClipFile(reference.file(), reference.clip());
    if(layer != null) {
      this.correctionLayer.set(layer);
      this.drafts.applyPlayheadPose();
      this.timelineControls.refreshBlendControls();
      this.timelineControls.updateTimelineUi();
    }
    this.setObserving(false);
    this.setTimelineCollapsed(false, false);
  }

  float followLivePlayhead(final float keyPos) {
    final int last = this.clip.keyframeCount() - 1;
    this.playing = false;
    this.drafts.parkFrameDraft();
    this.playheadKeyPos = Math.max(0f, Math.min(last, keyPos));
    this.drafts.applyPlayheadPose();
    return this.playheadKeyPos;
  }

  boolean controlEventsSuppressed() {
    return this.suppress;
  }

  void setControlEventsSuppressed(final boolean suppress) {
    this.suppress = suppress;
  }

  boolean hasUnsavedFrameEdits() {
    return this.unsavedFrameEdits;
  }

  boolean hasRetainedDraft() {
    return this.retainedDraft != null;
  }

  StudioWeapon selectedWeapon() {
    return this.weapon;
  }

  StudioCorrectionLayer.Scope correctionScope() {
    return this.scopeBox.getValue();
  }

  BodyRegion liveRegion() {
    return this.regionBox.getValue();
  }

  void registerModeControl(final String id, final javafx.scene.Node control) {
    this.modeNodes.put(id, control);
  }

  javafx.scene.Node liveControl(final String id) {
    return this.modeNodes.get(id);
  }

  // Live Game entry points used by the editor, Explorer and fixtures.

  static Path launchSessionFile() {
    return StudioLiveGamePanel.launchSessionFile();
  }

  static String cleanSessionPathText(final String raw) {
    return StudioLiveGamePanel.cleanSessionPathText(raw);
  }

  float playheadKeyPosForTest() {
    return this.playheadKeyPos;
  }

  static Path configuredCorrectionsDir() {
    return StudioLiveGamePanel.configuredCorrectionsDir();
  }

  boolean unsavedFrameEditsForTest() {
    return this.unsavedFrameEdits;
  }

  CheckBox autoKeyBoxForTest() {
    return this.autoKeyBox;
  }

  void setAutoKeyForTest(final boolean on) {
    this.autoKeyBox.setSelected(on);
  }

  public StudioContacts contacts() {
    return this.contacts;
  }

  static String limbName(final StudioIK.Limb l) {
    return StudioContactEditing.limbName(l);
  }

  static String contactApplySummary(final StudioContactApply.Plan p) {
    return StudioContactEditing.contactApplySummary(p);
  }

  StudioIK contactSolver() {
    return this.ik;
  }

  ComboBox<StudioIK.Limb> contactLimbSelector() {
    return this.ikLimbBox;
  }

  int contactRangeStart() {
    return this.rangeStartSpin.getValue() == null ? 0 : this.rangeStartSpin.getValue();
  }

  int contactRangeEnd() {
    return this.rangeEndSpin.getValue() == null ? 0 : this.rangeEndSpin.getValue();
  }

  public void setView(final float yawDegrees, final float pitchDegrees) {
    this.viewportCamera.setView(yawDegrees, pitchDegrees);
  }

  public TabPane inspectorTabs() {
    return this.inspectorTabs;
  }

  public boolean isLeftCollapsed() {
    return this.windowLayout.isLeftCollapsed();
  }

  public boolean isRightCollapsed() {
    return this.windowLayout.isRightCollapsed();
  }

  public boolean isTimelineCollapsed() {
    return this.windowLayout.isTimelineCollapsed();
  }

  public void setLeftCollapsed(final boolean collapsed) {
    this.windowLayout.setLeftCollapsed(collapsed);
  }

  public void setRightCollapsed(final boolean collapsed) {
    this.windowLayout.setRightCollapsed(collapsed);
  }

  public void setTimelineCollapsed(final boolean collapsed, final boolean explicit) {
    this.windowLayout.setTimelineCollapsed(collapsed, explicit);
  }

  public void applyLayoutPrefs(final StudioLayoutPrefs prefs) {
    if(prefs == null) {
      return;
    }
    this.windowLayout.applyPrefs(this.root.getWidth(), prefs, this.btnTimelineBlend);
    if(this.rig.imported) {
      // Freshly mounted imported characters land on Imported Character unless the caller already had an imported-specific tab selected.
      InspectorTab desired = InspectorTab.IMPORTED;
      if(prefs.selectedTabId != null && !prefs.selectedTabId.isBlank()) {
        try {
          final InspectorTab parsed = InspectorTab.valueOf(prefs.selectedTabId);
          if(parsed == InspectorTab.IMPORTED || parsed == InspectorTab.DIAGNOSTICS || parsed == InspectorTab.PACKAGE) {
            desired = parsed;
          }
        } catch(final IllegalArgumentException ignored) { }
      }
      if(!this.selectInspectorTab(desired)) {
        this.selectInspectorTab(InspectorTab.IMPORTED);
      }
    } else if(prefs.selectedTabId != null && !prefs.selectedTabId.isBlank()) {
      boolean selectedSemantic = false;
      try {
        selectedSemantic = this.selectInspectorTab(InspectorTab.valueOf(prefs.selectedTabId));
      } catch(final IllegalArgumentException ignored) { }
      if(!selectedSemantic) {
        this.inspectorTabs.getSelectionModel().select(Math.max(0, Math.min(Math.max(0, this.inspectorTabs.getTabs().size() - 1), prefs.selectedTab)));
      }
    } else {
      this.inspectorTabs.getSelectionModel().select(Math.max(0, Math.min(3, prefs.selectedTab)));
    }
  }

  public StudioLayoutPrefs captureLayoutPrefs() {
    final StudioLayoutPrefs p = this.windowLayout.capturePrefs();
    p.blendingExpanded = this.btnTimelineBlend.isSelected();
    p.selectedTab = Math.max(0, this.inspectorTabs.getSelectionModel().getSelectedIndex());
    p.selectedTabId = this.selectedInspectorTab().name();
    return p;
  }

  /** Opens the Package tab, bringing the inspector back first if it was hidden. */
  void showPackageTab() {
    this.setRightCollapsed(false);
    this.selectInspectorTab(InspectorTab.PACKAGE);
  }

  public void resetLayout() {
    final StudioLayoutPrefs def = StudioLayoutPrefs.defaults();
    def.timelineCollapsed = false;
    this.applyLayoutPrefs(def);
    this.say("Layout reset to defaults");
  }

  public StudioClip clip() {
    return this.clip;
  }

  public float playheadKeyPos() {
    return this.playheadKeyPos;
  }

  public boolean isPlaying() {
    return this.playing;
  }

  public StudioCorrectionLayer correctionLayer() {
    return this.correctionLayer;
  }

  public PreviewMode previewMode() {
    return this.previewMode;
  }

  static String formatDraftKeyPos(final float keyPos) {
    return StudioDraftWorkflow.formatDraftKeyPos(keyPos);
  }

  static StudioClip readClip(final StudioRig rig, final StudioWeapon weapon, final Path file) throws IOException {
    return StudioDocumentWorkflow.readClip(rig, weapon, file);
  }

  static Path normalizeProjectPath(final Path chosen) {
    return StudioDocumentWorkflow.normalizeProjectPath(chosen);
  }

  static Path normalizeAuthoringPath(final Path chosen, final String extension) {
    return StudioDocumentWorkflow.normalizeAuthoringPath(chosen, extension);
  }

  Window documentWindow() {
    return this.root.getScene() == null ? null : this.root.getScene().getWindow();
  }

  enum ProjectSource { PROJECT, INTERRUPTED, PREVIOUS }

  record ProjectCandidate(StudioDocumentAssets.Context context, StudioProjectIO.LoadedProject project, StudioWeaponConstraint constraint, StudioContacts contacts,
                                  BaselineRefs.Resolution baseline, StudioProjectIO.Draft draft, String revision,
                                  Path source, String originalProject) { }

  void installDocument(final StudioDocumentAssets.Context context, final java.util.function.Consumer<PoseStudioView> install) throws Exception {
    if(context.rig() == this.rig && context.weapon() == this.weapon) {
      install.accept(this);
    } else if(this.contextSwitcher != null) {
      this.contextSwitcher.switchDocument(context.rig(), context.weapon(), install);
    } else {
      throw new IOException("This window cannot open a document for a different character, rig or weapon.");
    }
  }

  /**
   * What the user still has to do before the game uses an export. The game reads loose files for battle only, from the corrections folder
   * and the game character's folder inside it ({@code character}); everything else goes through a package.
   */
  static String exportUseText(final boolean imported, final boolean battle, final Path file, final Path configured, final String character) {
    return StudioDocumentWorkflow.exportUseText(imported, battle, file, configured, character);
  }

  static String projectFilename(final String character, final String animation, final StudioClip clip) {
    return StudioDocumentWorkflow.projectFilename(character, animation, clip);
  }

  static String correctionFilename(final String character, final String animation, final StudioClip clip) {
    return StudioDocumentWorkflow.correctionFilename(character, animation, clip);
  }

  static boolean inCorrectionsDirectory(final Path file, final Path configured) {
    return StudioDocumentWorkflow.inCorrectionsDirectory(file, configured);
  }

  String recentMessagesText() {
    return this.recentMessages.isEmpty() ? "No messages yet." : String.join("\n\n", this.recentMessages);
  }

  void showRecentMessages() {
    final javafx.scene.control.TextArea text = new javafx.scene.control.TextArea(this.recentMessagesText());
    text.setEditable(false);
    text.setWrapText(true);
    text.setPrefSize(640, 360);
    final Alert box = mkAlert(Alert.AlertType.INFORMATION, "", ButtonType.CLOSE);
    box.initOwner(this.documentWindow());
    box.setTitle("Recent Messages");
    box.setHeaderText("Recent messages, newest first");
    box.getDialogPane().setContent(text);
    box.setResizable(true);
    box.show();
  }

  void say(final String text) {
    this.status.setText(text);
    if(text != null && (text.contains("refused") || text.startsWith("Nothing adjusted") || text.startsWith("No corrective keys") || text.contains("no corrective key selected"))) {
      this.poseEdits.notice(text);
    }
  }

  Path battleClipFile() {
    return this.clipFile;
  }

  boolean canSwitchBattleContext() {
    return this.contextSwitcher != null;
  }

}
