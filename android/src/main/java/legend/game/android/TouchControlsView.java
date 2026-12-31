package legend.game.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import legend.core.platform.AndroidInput;
import legend.core.platform.input.InputAxis;
import legend.core.platform.input.InputButton;
import legend.core.platform.input.TouchFaceButtonStyle;
import legend.core.platform.input.TouchMoveControl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * On-screen gamepad overlay. Draws a d-pad and/or a floating analog stick
 * (left, per the Touch Movement Control config) and a PlayStation face-button
 * diamond (right) plus shoulder/select/start, kept inside the pillarboxed
 * margins of the 4:3 game image. The d-pad supports sliding and diagonals,
 * emitting DPAD_* buttons; the stick anchors under the thumb anywhere in the
 * left zone outside the d-pad and drags emit LEFT_X/LEFT_Y axis values. The
 * face-button cluster can be moved by dragging its centre grip and a solo
 * d-pad by dragging its own grip; both are resized by
 * pinching there; the result is persisted via AndroidInput.reportFaceLayout.
 * Emits gamepad button/axis events
 * (deviceId -1) into the AndroidInput queue; touches that hit nothing are
 * left for the touch-to-mouse path. Hides itself when a physical gamepad
 * reports input, reappears on the next touch.
 */
public class TouchControlsView extends View {
  /** Fraction of stick radius below which a deflection reads as centred. */
  private static final float STICK_DEADZONE = 0.06f;
  /** D-pad unit offsets/disc radius; diagonal fires when an axis component exceeds this fraction. */
  private static final float DPAD_OFF_DP = 46f;
  private static final float DPAD_R_DP = 24f;
  private static final float DPAD_DIAG_MIN = 0.5f;
  private static final float MIN_DPAD_SCALE = 0.5f;
  private static final float MAX_DPAD_SCALE = 2.0f;
  /** Normalized config positions outside 0..1 mean "auto" (per-mode default). */
  private static final float DPAD_POS_AUTO = 2.0f;
  /** Centre grip never shrinks below this radius regardless of d-pad scale. */
  private static final float DPAD_HUB_MIN_DP = 16f;
  /** A second finger this far beyond the d-pad bound still joins the pinch. */
  private static final float DPAD_PINCH_EXTRA_DP = 150f;
  private static final float MIN_FACE_SCALE = 0.5f;
  private static final float MAX_FACE_SCALE = 2.0f;
  /** Face-cluster unit offsets, multiplied by the (scaled) diamond offset. */
  private static final float FACE_OFF_DP = 48f;
  private static final float FACE_R_DP = 26f;
  /** Centre grip never shrinks below this radius regardless of cluster scale. */
  private static final float FACE_HUB_MIN_DP = 24f;
  /** A second finger this far beyond the cluster bound still joins the pinch. */
  private static final float FACE_PINCH_EXTRA_DP = 56f;

  private static final int GOLD = Color.rgb(212, 175, 55);
  private static final int CREAM = Color.rgb(235, 225, 200);
  private static final int DARK = Color.rgb(20, 20, 28);
  private static final int SYMBOL_TRIANGLE = Color.rgb(140, 230, 210);
  private static final int SYMBOL_CROSS = Color.rgb(150, 180, 255);
  private static final int SYMBOL_SQUARE = Color.rgb(255, 160, 200);
  private static final int SYMBOL_CIRCLE = Color.rgb(255, 140, 140);
  private static final int LETTER_RED = Color.rgb(255, 90, 80);
  private static final int LETTER_YELLOW = Color.rgb(255, 210, 60);
  private static final int LETTER_GREEN = Color.rgb(120, 220, 120);
  private static final int LETTER_BLUE = Color.rgb(110, 170, 255);

  /** A control zone for round buttons, pill buttons, and trigger axes. */
  private static final class Ctrl {
    final String label;
    float x;
    float y;
    float r;
    /** Pill dimensions; when pw > 0 the control is a rounded rect, not a circle. */
    float pw;
    float ph;
    InputButton button;
    InputAxis axis;
    /** Face-cluster member: unit diamond offsets (-1..1) around the centre. */
    float ox;
    float oy;

    Ctrl(final String label) {
      this.label = label;
    }

    static Ctrl button(final String label, final InputButton button) {
      final Ctrl c = new Ctrl(label);
      c.button = button;
      return c;
    }

    static Ctrl axis(final String label, final InputAxis axis) {
      final Ctrl c = new Ctrl(label);
      c.axis = axis;
      return c;
    }
  }

  private final List<Ctrl> controls = new ArrayList<>();
  private final Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint symbolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint letterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Path triPath = new Path();
  private final RectF tmpRect = new RectF();

  /** Face-button glyph style pushed from the Controls config (game thread -> UI). */
  private volatile TouchFaceButtonStyle faceButtonStyle = TouchFaceButtonStyle.PLAYSTATION;
  /** Opacity multiplier for the face buttons and d-pad, from Controls config. */
  private volatile float opacity = 1.0f;
  /** Face-cluster position (fraction of view) and scale, pushed from config. */
  private volatile float faceCxN = 0.91f;
  private volatile float faceCyN = 0.70f;
  private volatile float faceScaleN = 1.0f;

  /** Face-cluster state in view pixels, refreshed by layoutFaceCluster(). */
  private final List<Ctrl> faceCtrls = new ArrayList<>();
  private float faceCx;
  private float faceCy;
  private float faceScale = 1.0f;
  private float faceBoundR;
  private float faceHubR;

  /** Move/resize gesture on the face cluster: -1 when not owned. */
  private int faceMovePointerId = -1;
  private int faceScalePointerId = -1;
  private float faceMoveX;
  private float faceMoveY;
  private float faceScaleX;
  private float faceScaleY;
  private float grabDX;
  private float grabDY;
  private float pinchStartDist;
  private float pinchStartScale;
  private float pinchStartCx;
  private float pinchStartCy;
  private float pinchStartMidX;
  private float pinchStartMidY;

  /** pointerId -> x,y for fingers that landed on a control or the d-pad */
  private final SparseArray<float[]> active = new SparseArray<>();
  /** Tokens (InputButton / InputAxis) currently held by active pointers */
  private final Set<Object> heldTokens = new HashSet<>();
  private boolean gestureConsumed;

  /** D-pad cluster state in view pixels, refreshed by layoutDpad(). */
  private final List<Ctrl> dpadCtrls = new ArrayList<>();
  private float dpadCx;
  private float dpadCy;
  private float dpadBoundR;
  /** Centre dead zone: a touch inside this radius presses no direction. */
  private float dpadDeadR;
  /** Centre grip radius: a touch inside drags the d-pad instead of pressing. */
  private float dpadHubR;
  /** pointerIds owned by the d-pad (each contributes its own direction). */
  private final Set<Integer> dpadPointers = new HashSet<>();

  /** D-pad position/scale pushed from config; x/y outside 0..1 mean "auto". */
  private volatile float dpadCxN = DPAD_POS_AUTO;
  private volatile float dpadCyN = DPAD_POS_AUTO;
  /** Persisted stick-home position, band-normalized; >= 1 means auto/default. */
  private volatile float stickCxN = DPAD_POS_AUTO;
  private volatile float stickCyN = DPAD_POS_AUTO;

  private volatile float dpadScaleN = 1.0f;
  private float dpadScale = 1.0f;

  /** Move/resize gesture on the d-pad: -1 when not owned. */
  private int dpadMovePointerId = -1;
  private int dpadScalePointerId = -1;
  private float dpadMoveX;
  private float dpadMoveY;
  private float dpadScaleX;
  private float dpadScaleY;
  private float dpadGrabDX;
  private float dpadGrabDY;
  private float dpadPinchStartDist;
  private float dpadPinchStartScale;
  private float dpadPinchStartCx;
  private float dpadPinchStartCy;
  private float dpadPinchStartMidX;
  private float dpadPinchStartMidY;

  /** Floating stick: -1 when no finger owns it. */
  private int stickPointerId = -1;
  private float stickAnchorX;
  private float stickAnchorY;
  /** Knob deflection in -1..1 */
  private float stickDeflX;
  private float stickDeflY;
  private float lastStickAxisX;
  private float lastStickAxisY;

  /** Rest position and travel radius of the stick base. */
  private float stickHomeX;
  private float stickHomeY;
  private float stickR;
  /** Left-side region in which a touchdown claims the stick. */
  private float stickZoneTop;
  private float stickZoneRight;
  private float stickZoneBottom;

  /** Which movement controls are shown, from the Controls config. */
  private volatile TouchMoveControl moveControl = TouchMoveControl.BOTH;

  private float dp;

  public TouchControlsView(final Context context) {
    super(context);
    this.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    this.setContentDescription("Touch controls");
    this.discPaint.setStyle(Paint.Style.FILL);
    this.rimPaint.setStyle(Paint.Style.STROKE);
    this.rimPaint.setColor(GOLD);
    this.sheenPaint.setStyle(Paint.Style.STROKE);
    this.sheenPaint.setColor(Color.argb(140, 255, 240, 190));
    this.sheenPaint.setStrokeCap(Paint.Cap.ROUND);
    this.labelPaint.setColor(CREAM);
    this.labelPaint.setTextAlign(Paint.Align.CENTER);
    this.labelPaint.setFakeBoldText(true);
    this.symbolPaint.setStyle(Paint.Style.STROKE);
    this.symbolPaint.setStrokeCap(Paint.Cap.ROUND);
    this.letterPaint.setTextAlign(Paint.Align.CENTER);
    this.letterPaint.setFakeBoldText(true);
    AndroidInput.overlay = this;
  }

  /** Called on the UI thread by AndroidPlatformManager when the Controls config changes. */
  public void setFaceButtonStyle(final TouchFaceButtonStyle style) {
    this.faceButtonStyle = style;
    this.invalidate();
  }

  /** Called on the UI thread by AndroidPlatformManager when the Controls config changes. */
  public void setOpacity(final float opacity) {
    this.opacity = opacity;
    this.invalidate();
  }

  /** Called on the UI thread by AndroidPlatformManager when the Controls config changes. */
  public void setMoveControl(final TouchMoveControl mode) {
    this.moveControl = mode;
    if(this.dp != 0) {
      this.layout();
    }
    this.invalidate();
  }

  /** Called on the UI thread by AndroidPlatformManager when the persisted stick home changes. */
  public void setStickLayout(final float normalizedX, final float normalizedY) {
    this.stickCxN = normalizedX;
    this.stickCyN = normalizedY;
    if(this.dp != 0) {
      this.layout();
      this.invalidate();
    }
  }

  /** Called on the UI thread by AndroidPlatformManager when the persisted d-pad layout changes. */
  public void setDpadLayout(final float normalizedX, final float normalizedY, final float scale) {
    this.dpadCxN = normalizedX;
    this.dpadCyN = normalizedY;
    this.dpadScaleN = scale;
    if(this.dp != 0) {
      this.dpadScale = Math.max(MIN_DPAD_SCALE, Math.min(MAX_DPAD_SCALE, scale));
      this.layoutDpad();
      this.invalidate();
    }
  }

  /** Called on the UI thread by AndroidPlatformManager when the persisted face-cluster layout changes. */
  public void setFaceLayout(final float normalizedX, final float normalizedY, final float scale) {
    this.faceCxN = normalizedX;
    this.faceCyN = normalizedY;
    this.faceScaleN = scale;
    if(this.dp != 0) {
      this.faceCx = normalizedX * this.getWidth();
      // Positions are normalized to the controls band, not the full view
      this.faceCy = this.layoutTop + normalizedY * this.layoutH;
      this.faceScale = Math.max(MIN_FACE_SCALE, Math.min(MAX_FACE_SCALE, scale));
      this.layoutFaceCluster();
      this.invalidate();
    }
  }

  /** Top of the controls band: 0 in landscape; in portrait the game is a
   *  4:3 band across the top and all controls live below it. Folded is the
   *  half-opened foldable layout: game on the top half, dashboard centred
   *  4:3 on the bottom half, controls split into the two side strips. */
  private float layoutTop;
  private float layoutH;
  private boolean portrait;
  private volatile boolean folded;
  /** Side-strip geometry in folded mode, refreshed by layout(). */
  private float foldLeftCx;
  private float foldRightCx;
  private float foldSideW;

  /** Half-opened foldable layout toggle — UI thread via MainActivity. */
  public void setFolded(final boolean folded) {
    this.folded = folded;
    if(this.dp != 0) {
      this.layout();
    }
    this.invalidate();
  }

  private float foldDashW() {
    return Math.min(this.getWidth(), this.layoutH * (4f / 3f));
  }

  private void layout() {
    final float w = this.getWidth();
    final float h = this.getHeight();
    this.portrait = h > w && !this.folded;
    final boolean portrait = this.portrait;
    this.layoutTop = this.folded ? h * 0.5f : (portrait ? w * 0.75f : 0.0f);
    this.layoutH = h - this.layoutTop;
    if(this.folded) {
      this.foldSideW = (w - this.foldDashW()) / 2f;
      this.foldLeftCx = this.foldSideW / 2f;
      this.foldRightCx = w - this.foldSideW / 2f;
    }
    this.dp = this.getResources().getDisplayMetrics().density;
    this.labelPaint.setTextSize(14 * this.dp);
    this.rimPaint.setStrokeWidth(2.2f * this.dp);
    this.sheenPaint.setStrokeWidth(2.5f * this.dp);
    this.symbolPaint.setStrokeWidth(2.5f * this.dp);

    this.controls.clear();
    this.faceCtrls.clear();
    this.dpadCtrls.clear();

    this.dpadCtrls.add(this.faceCtrl("", InputButton.DPAD_UP, 0, -1));
    this.dpadCtrls.add(this.faceCtrl("", InputButton.DPAD_RIGHT, 1, 0));
    this.dpadCtrls.add(this.faceCtrl("", InputButton.DPAD_DOWN, 0, 1));
    this.dpadCtrls.add(this.faceCtrl("", InputButton.DPAD_LEFT, -1, 0));
    this.dpadScale = Math.max(MIN_DPAD_SCALE, Math.min(MAX_DPAD_SCALE, this.dpadScaleN));
    this.layoutDpad();

    // Floating stick rests in the left pillarbox margin and anchors anywhere
    // in the left zone; controls keep priority so the zone may overlap them.
    // Portrait: the locked layout the user positioned (upper-left rest ring)
    this.stickHomeX = this.folded ? this.foldLeftCx : w * (this.moveControl == TouchMoveControl.STICK ? (portrait ? 0.26f : 0.175f) : (portrait ? 0.26f : 0.08f));
    this.stickHomeY = this.folded ? this.layoutTop + this.layoutH * 0.34f : this.layoutTop + this.layoutH * (this.moveControl == TouchMoveControl.STICK ? (portrait ? 0.45f : 0.70f) : (portrait ? 0.29f : 0.62f));
    if(!portrait && !this.folded && this.stickCxN >= 0.0f && this.stickCxN <= 1.0f && this.stickCyN >= 0.0f && this.stickCyN <= 1.0f) {
      this.stickHomeX = this.stickCxN * w;
      this.stickHomeY = this.layoutTop + this.stickCyN * this.layoutH;
    }
    this.stickR = 60 * this.dp;
    // Folded keeps the stick in the left strip — the dashboard box is off-limits.
    this.stickZoneRight = this.folded ? this.foldSideW : w * 0.30f;
    // Portrait and folded bands are shallow — give the stick the whole band
    // instead of a sliver
    this.stickZoneTop = this.layoutTop + this.layoutH * (portrait || this.folded ? 0.0f : 0.25f);
    this.stickZoneBottom = this.layoutTop + this.layoutH * (portrait || this.folded ? 1.0f : 0.92f);

    // Face-button diamond; position/scale come from config (drag the centre
    // gap to move, pinch to resize)
    // Portrait uses the fixed band layout the user positioned — bigger
    // cluster, centre-right. Persisted positions only apply in landscape.
    this.faceScale = portrait ? 1.3f : this.folded ? Math.max(0.85f, Math.min(1.25f, this.layoutH / (360f * this.dp))) : Math.max(MIN_FACE_SCALE, Math.min(MAX_FACE_SCALE, this.faceScaleN));
    if(portrait) {
      this.faceCx = w * 0.70f;
      this.faceCy = this.layoutTop + this.layoutH * 0.43f;
    } else if(this.folded) {
      this.faceCx = this.foldRightCx;
      this.faceCy = this.layoutTop + this.layoutH * 0.45f;
    } else if(this.faceMovePointerId == -1 && this.faceScalePointerId == -1) {
      this.faceCx = this.faceCxN * w;
      this.faceCy = this.layoutTop + this.faceCyN * this.layoutH;
    }
    this.faceCtrls.add(this.faceCtrl("\u2715", InputButton.A, 0, 1));    // bottom
    this.faceCtrls.add(this.faceCtrl("\u25cb", InputButton.B, 1, 0));    // right
    this.faceCtrls.add(this.faceCtrl("\u25a1", InputButton.X, -1, 0));   // left
    this.faceCtrls.add(this.faceCtrl("\u25b3", InputButton.Y, 0, -1));   // top
    this.layoutFaceCluster();
    this.controls.addAll(this.faceCtrls);

    // Shoulder pills along the top edge (folded: centred pairs in each strip)
    final float sw = 72 * this.dp;
    final float sh = 34 * this.dp;
    final float sy = sh / 2 + this.layoutTop + this.layoutH * (this.folded ? 0.06f : 0.02f);
    final Ctrl l2 = Ctrl.axis("L2", InputAxis.LEFT_TRIGGER);
    l2.x = this.folded ? this.foldLeftCx - sw / 2 - 7 * this.dp : w * 0.04f + sw / 2; l2.y = sy; l2.pw = sw; l2.ph = sh;
    this.controls.add(l2);
    final Ctrl l1 = Ctrl.button("L1", InputButton.LEFT_BUMPER);
    l1.x = l2.x + sw + 14 * this.dp; l1.y = sy; l1.pw = sw; l1.ph = sh;
    this.controls.add(l1);
    final Ctrl r2 = Ctrl.axis("R2", InputAxis.RIGHT_TRIGGER);
    r2.x = this.folded ? this.foldRightCx + sw / 2 + 7 * this.dp : w * 0.96f - sw / 2; r2.y = sy; r2.pw = sw; r2.ph = sh;
    this.controls.add(r2);
    final Ctrl r1 = Ctrl.button("R1", InputButton.RIGHT_BUMPER);
    r1.x = r2.x - sw - 14 * this.dp; r1.y = sy; r1.pw = sw; r1.ph = sh;
    this.controls.add(r1);

    // Select / Start pills at the bottom edge — centred normally, pushed to
    // the far left/right sides in folded mode
    final float mw = 58 * this.dp;
    final float mh = 26 * this.dp;
    final float my = this.layoutTop + this.layoutH * (this.portrait ? 0.95f : this.folded ? 0.90f : 0.94f);
    final float mcx = w * 0.5f;
    final Ctrl select = Ctrl.button("SEL", InputButton.SELECT);
    select.x = this.folded ? w * 0.02f + mw / 2 : mcx - mw / 2 - 8 * this.dp; select.y = my; select.pw = mw; select.ph = mh;
    this.controls.add(select);
    final Ctrl start = Ctrl.button("STA", InputButton.START);
    start.x = this.folded ? w * 0.98f - mw / 2 : mcx + mw / 2 + 8 * this.dp; start.y = my; start.pw = mw; start.ph = mh;
    this.controls.add(start);
  }

  private void add(final Ctrl c) {
    this.controls.add(c);
  }

  private Ctrl ctrl(final String label, final InputButton button, final float x, final float y, final float r) {
    final Ctrl c = Ctrl.button(label, button);
    c.x = x; c.y = y; c.r = r;
    return c;
  }

  private Ctrl faceCtrl(final String label, final InputButton button, final float ox, final float oy) {
    final Ctrl c = Ctrl.button(label, button);
    c.ox = ox;
    c.oy = oy;
    return c;
  }

  /** Positions the face-button discs around the current centre/scale. */
  private void layoutFaceCluster() {
    final float w = this.getWidth();
    final float h = this.getHeight();
    final float off = FACE_OFF_DP * this.dp * this.faceScale;
    final float br = FACE_R_DP * this.dp * this.faceScale;
    this.faceBoundR = off + br + 14 * this.dp;
    // The empty middle shrinks to ~11dp at min scale — too small to grab.
    // Guarantee a minimum-radius grip; at large scales it just fills the gap.
    this.faceHubR = Math.max(off - br, FACE_HUB_MIN_DP * this.dp);

    // Keep the cluster centre where at least part of it stays reachable;
    // portrait has no pillar margin, so the whole cluster stays on-screen
    final float fEdge = this.faceBoundR * (this.portrait || this.folded ? 1.0f : 0.4f);
    this.faceCx = Math.max(fEdge, Math.min(w - fEdge, this.faceCx));
    this.faceCy = Math.max(this.layoutTop + fEdge, Math.min(this.layoutTop + this.layoutH - fEdge, this.faceCy));

    for(final Ctrl c : this.faceCtrls) {
      c.x = this.faceCx + c.ox * off;
      c.y = this.faceCy + c.oy * off;
      c.r = br;
    }
  }

  /** D-pad is moveable/resizable when it's the solo movement control, or in
   *  portrait where the band layout invites custom positioning. */
  /** Portrait layout is fixed; only a landscape solo d-pad is adjustable. */
  private boolean dpadAdjustable() {
    return this.moveControl == TouchMoveControl.DPAD && !this.portrait && !this.folded;
  }

  /** Positions the d-pad discs around the current centre/scale. */
  private void layoutDpad() {
    final float w = this.getWidth();
    final float h = this.getHeight();
    // Portrait locks to the user's larger pad; only a landscape solo d-pad
    // uses the adjustable scale
    final float scale = this.portrait ? 1.45f : this.folded ? Math.max(0.85f, Math.min(1.25f, this.layoutH / (360f * this.dp))) : (this.dpadAdjustable() ? this.dpadScale : 1.0f);
    final float off = DPAD_OFF_DP * this.dp * scale;
    final float br = DPAD_R_DP * this.dp * scale;
    this.dpadBoundR = off + br + 12 * this.dp;
    this.dpadDeadR = Math.max(10 * this.dp, off - br);
    this.dpadHubR = Math.max(this.dpadDeadR + 6 * this.dp, DPAD_HUB_MIN_DP * this.dp);

    // Position: only a solo d-pad is moveable, so the user-placed config
    // position applies in DPAD mode only; otherwise the per-mode default —
    // BOTH sits low-right of the stick, a solo d-pad centres between them.
    // A drag in progress owns the centre until it persists on release.
    if(this.dpadMovePointerId == -1) {
      if(this.folded) {
        this.dpadCx = this.foldLeftCx;
        this.dpadCy = this.layoutTop + this.layoutH * 0.74f;
      } else if(this.dpadAdjustable() && this.dpadCxN >= 0.0f && this.dpadCxN <= 1.0f && this.dpadCyN >= 0.0f && this.dpadCyN <= 1.0f) {
        this.dpadCx = this.dpadCxN * w;
        this.dpadCy = this.layoutTop + this.dpadCyN * this.layoutH;
      } else {
        this.dpadCx = w * (this.moveControl == TouchMoveControl.DPAD ? (this.portrait ? 0.26f : 0.175f) : (this.portrait ? 0.32f : 0.27f));
        this.dpadCy = this.layoutTop + this.layoutH * (this.moveControl == TouchMoveControl.DPAD ? (this.portrait ? 0.45f : 0.70f) : (this.portrait ? 0.70f : 0.78f));
      }
    }

    // Keep the centre where at least part of it stays reachable;
    // portrait has no pillar margin, so the whole pad stays on-screen
    final float dEdge = this.dpadBoundR * (this.portrait || this.folded ? 1.0f : 0.4f);
    this.dpadCx = Math.max(dEdge, Math.min(w - dEdge, this.dpadCx));
    this.dpadCy = Math.max(this.layoutTop + dEdge, Math.min(this.layoutTop + this.layoutH - dEdge, this.dpadCy));

    for(final Ctrl c : this.dpadCtrls) {
      c.x = this.dpadCx + c.ox * off;
      c.y = this.dpadCy + c.oy * off;
      c.r = br;
    }
  }

  private boolean inDpad(final float x, final float y) {
    final float dx = x - this.dpadCx;
    final float dy = y - this.dpadCy;
    return dx * dx + dy * dy <= this.dpadBoundR * this.dpadBoundR;
  }

  /** Add the direction button(s) for a d-pad pointer position. */
  private void collectDpad(final float x, final float y, final Set<Object> tokens) {
    final float dx = x - this.dpadCx;
    final float dy = y - this.dpadCy;
    final float len2 = dx * dx + dy * dy;
    if(len2 <= this.dpadDeadR * this.dpadDeadR) {
      return;
    }

    // Both axes past the threshold on a 45° touch yields a diagonal
    final float diag = len2 * DPAD_DIAG_MIN * DPAD_DIAG_MIN;
    if(dx * dx > diag) {
      tokens.add(dx > 0 ? InputButton.DPAD_RIGHT : InputButton.DPAD_LEFT);
    }
    if(dy * dy > diag) {
      tokens.add(dy > 0 ? InputButton.DPAD_DOWN : InputButton.DPAD_UP);
    }
  }

  private boolean inDpadHub(final float x, final float y) {
    final float dx = x - this.dpadCx;
    final float dy = y - this.dpadCy;
    return dx * dx + dy * dy <= this.dpadHubR * this.dpadHubR;
  }

  private boolean inDpadPinchZone(final float x, final float y) {
    final float dx = x - this.dpadCx;
    final float dy = y - this.dpadCy;
    final float r = this.dpadBoundR + DPAD_PINCH_EXTRA_DP * this.dp;
    return dx * dx + dy * dy <= r * r;
  }

  /** Apply the latest move/scale pointer positions to the d-pad. */
  private void updateDpadGesture() {
    if(this.dpadMovePointerId == -1) {
      return;
    }

    if(this.dpadScalePointerId != -1) {
      // Anchor the pinch to the two-finger midpoint, same as the face cluster
      final float midX = (this.dpadMoveX + this.dpadScaleX) * 0.5f;
      final float midY = (this.dpadMoveY + this.dpadScaleY) * 0.5f;
      this.dpadCx = this.dpadPinchStartCx + midX - this.dpadPinchStartMidX;
      this.dpadCy = this.dpadPinchStartCy + midY - this.dpadPinchStartMidY;

      final float dist = Math.max(1.0f, (float)Math.hypot(this.dpadScaleX - this.dpadMoveX, this.dpadScaleY - this.dpadMoveY));
      this.dpadScale = Math.max(MIN_DPAD_SCALE, Math.min(MAX_DPAD_SCALE, this.dpadPinchStartScale * dist / this.dpadPinchStartDist));
    } else {
      this.dpadCx = this.dpadMoveX - this.dpadGrabDX;
      this.dpadCy = this.dpadMoveY - this.dpadGrabDY;
    }

    this.layoutDpad();
    this.invalidate();
  }

  /** Hand the normalized d-pad position/scale to the game thread for config persistence. */
  private void persistDpadLayout() {
    final float w = this.getWidth();
    final float h = this.getHeight();
    if(w > 0 && h > 0) {
      AndroidInput.reportDpadLayout(this.dpadCx / w, (this.dpadCy - this.layoutTop) / this.layoutH, this.dpadScale);
    }
  }


  private boolean inFaceCluster(final float x, final float y) {
    final float dx = x - this.faceCx;
    final float dy = y - this.faceCy;
    return dx * dx + dy * dy <= this.faceBoundR * this.faceBoundR;
  }

  private boolean inFaceHub(final float x, final float y) {
    final float dx = x - this.faceCx;
    final float dy = y - this.faceCy;
    return dx * dx + dy * dy <= this.faceHubR * this.faceHubR;
  }

  private boolean inFacePinchZone(final float x, final float y) {
    final float dx = x - this.faceCx;
    final float dy = y - this.faceCy;
    final float r = this.faceBoundR + FACE_PINCH_EXTRA_DP * this.dp;
    return dx * dx + dy * dy <= r * r;
  }

  @Override
  protected void onSizeChanged(final int w, final int h, final int oldw, final int oldh) {
    if(oldw > 0 && oldh > 0 && (h > w) != (oldh > oldw)) {
      // Control positions are rebuilt for the other orientation — release
      // everything so a finger held across the flip doesn't keep a stale
      // press or silently remap under the new layout
      this.releaseAllInputs();
    }
    this.layout();
  }

  private void releaseAllInputs() {
    for(final Object token : this.heldTokens) {
      this.emit(token, false);
    }
    this.heldTokens.clear();
    this.active.clear();
    this.dpadPointers.clear();
    this.releaseStick();
    this.faceMovePointerId = -1;
    this.faceScalePointerId = -1;
    this.dpadMovePointerId = -1;
    this.dpadScalePointerId = -1;
    this.gestureConsumed = false;
  }

  /** Called from AndroidInput when a physical gamepad reports input. */
  public void onPhysicalGamepadInput() {
    this.post(() -> this.setVisibility(GONE));
  }

  /**
   * Feed a touch event through the overlay. Returns true if this gesture
   * owns a control (caller should not route it to the mouse path).
   */
  public boolean handleTouch(final MotionEvent ev) {
    if(this.getVisibility() != VISIBLE) {
      this.setVisibility(VISIBLE);
    }

    switch(ev.getActionMasked()) {
      case MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        final int idx = ev.getActionIndex();
        final int id = ev.getPointerId(idx);
        final float x = ev.getX(idx);
        final float y = ev.getY(idx);
        if(this.faceMovePointerId != -1 && this.faceScalePointerId == -1 && this.inFacePinchZone(x, y)) {
          // Second finger while dragging the cluster: pinch to resize
          this.faceScalePointerId = id;
          this.faceScaleX = x;
          this.faceScaleY = y;
          this.pinchStartDist = Math.max(1.0f, (float)Math.hypot(x - this.faceMoveX, y - this.faceMoveY));
          this.pinchStartScale = this.faceScale;
          this.pinchStartCx = this.faceCx;
          this.pinchStartCy = this.faceCy;
          this.pinchStartMidX = (x + this.faceMoveX) * 0.5f;
          this.pinchStartMidY = (y + this.faceMoveY) * 0.5f;
        } else if(this.dpadAdjustable() && this.dpadScalePointerId == -1 && this.inDpadPinchZone(x, y)
            && (this.dpadMovePointerId != -1 || this.dpadPointers.size() == 1)) {
          // Second finger joins the pinch to resize. A lone direction-holding
          // finger converts into the move anchor so resize doesn't need the
          // small centre grip.
          if(this.dpadMovePointerId == -1) {
            this.dpadMovePointerId = this.dpadPointers.iterator().next();
            this.dpadPointers.remove(this.dpadMovePointerId);
            final float[] pos = this.active.get(this.dpadMovePointerId);
            this.dpadMoveX = pos[0];
            this.dpadMoveY = pos[1];
          }
          this.dpadGrabDX = this.dpadMoveX - this.dpadCx;
          this.dpadGrabDY = this.dpadMoveY - this.dpadCy;
          this.dpadScalePointerId = id;
          this.dpadScaleX = x;
          this.dpadScaleY = y;
          this.dpadPinchStartDist = Math.max(1.0f, (float)Math.hypot(x - this.dpadMoveX, y - this.dpadMoveY));
          this.dpadPinchStartScale = this.dpadScale;
          this.dpadPinchStartCx = this.dpadCx;
          this.dpadPinchStartCy = this.dpadCy;
          this.dpadPinchStartMidX = (x + this.dpadMoveX) * 0.5f;
          this.dpadPinchStartMidY = (y + this.dpadMoveY) * 0.5f;
        } else if(!this.portrait && !this.folded && this.faceMovePointerId == -1 && this.inFaceHub(x, y)) {
          // Centre grip is claimed before the buttons: it may overlap the
          // inner edge of the discs at small scales, which is the tradeoff
          // for keeping a shrunken cluster grabbable.
          this.faceMovePointerId = id;
          this.faceMoveX = x;
          this.faceMoveY = y;
          this.grabDX = x - this.faceCx;
          this.grabDY = y - this.faceCy;
          this.gestureConsumed = true;
        } else if(this.dpadMovePointerId == -1 && this.dpadAdjustable() && this.inDpadHub(x, y)) {
          // D-pad centre grip (solo mode only): drag to move it, like the face-cluster hub
          this.dpadMovePointerId = id;
          this.dpadMoveX = x;
          this.dpadMoveY = y;
          this.dpadGrabDX = x - this.dpadCx;
          this.dpadGrabDY = y - this.dpadCy;
          this.gestureConsumed = true;
        } else if(this.hit(x, y) != null) {
          this.gestureConsumed = true;
          this.active.put(id, new float[] {x, y});
        } else if(this.moveControl != TouchMoveControl.STICK && this.inDpad(x, y)) {
          this.dpadPointers.add(id);
          this.gestureConsumed = true;
          this.active.put(id, new float[] {x, y});
          this.invalidate();
        } else if(this.moveControl != TouchMoveControl.DPAD && this.stickPointerId == -1 && this.inStickZone(x, y)) {
          this.stickPointerId = id;
          this.stickAnchorX = x;
          this.stickAnchorY = y;
          this.gestureConsumed = true;
          this.active.put(id, new float[] {x, y});
          this.invalidate();
        } else if(!this.portrait && !this.folded && this.faceMovePointerId == -1 && this.inFaceCluster(x, y)) {
          // Finger in the empty middle of the diamond: drag to move the cluster
          this.faceMovePointerId = id;
          this.faceMoveX = x;
          this.faceMoveY = y;
          this.grabDX = x - this.faceCx;
          this.grabDY = y - this.faceCy;
          this.gestureConsumed = true;
        }
      }

      case MotionEvent.ACTION_MOVE -> {
        for(int i = 0; i < ev.getPointerCount(); i++) {
          final int pid = ev.getPointerId(i);
          final float[] pos = this.active.get(pid);
          if(pos != null) {
            pos[0] = ev.getX(i);
            pos[1] = ev.getY(i);
          } else if(pid == this.faceMovePointerId) {
            this.faceMoveX = ev.getX(i);
            this.faceMoveY = ev.getY(i);
          } else if(pid == this.faceScalePointerId) {
            this.faceScaleX = ev.getX(i);
            this.faceScaleY = ev.getY(i);
          } else if(pid == this.dpadMovePointerId) {
            this.dpadMoveX = ev.getX(i);
            this.dpadMoveY = ev.getY(i);
          } else if(pid == this.dpadScalePointerId) {
            this.dpadScaleX = ev.getX(i);
            this.dpadScaleY = ev.getY(i);
          }
        }
        this.updateFaceGesture();
        this.updateDpadGesture();
      }

      case MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
        final int idx = ev.getActionIndex();
        final int id = ev.getPointerId(idx);
        // POINTER_UP ends one finger; UP/CANCEL end the whole gesture.
        // CANCEL's action index isn't meaningful and an UP can still carry
        // stale secondary pointers, so drop every tracked pointer — a stray
        // entry keeps its held button latched (constant menu scrolling).
        final boolean gestureOver = ev.getActionMasked() != MotionEvent.ACTION_POINTER_UP;
        this.active.remove(id);
        this.dpadPointers.remove(id);
        if(gestureOver) {
          this.active.clear();
          this.dpadPointers.clear();
        }
        if(gestureOver || id == this.stickPointerId) {
          this.releaseStick();
        }

        if(this.faceMovePointerId != -1 && (gestureOver || id == this.faceMovePointerId)) {
          this.faceMovePointerId = -1;
          this.faceScalePointerId = -1;
          this.persistFaceLayout();
        } else if(gestureOver || id == this.faceScalePointerId) {
          this.faceScalePointerId = -1;
        }
        if(this.dpadMovePointerId != -1 && (gestureOver || id == this.dpadMovePointerId)) {
          this.dpadMovePointerId = -1;
          this.dpadScalePointerId = -1;
          this.persistDpadLayout();
        } else if(gestureOver || id == this.dpadScalePointerId) {
          this.dpadScalePointerId = -1;
        }
      }
    }

    if(!this.gestureConsumed) {
      return false;
    }

    this.updateHeldTokens();

    if(this.active.size() == 0 && this.faceMovePointerId == -1 && this.dpadMovePointerId == -1 || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
      this.gestureConsumed = false;
    }

    return true;
  }

  /** Apply the latest move/scale pointer positions to the cluster. */
  private void updateFaceGesture() {
    if(this.faceMovePointerId == -1) {
      return;
    }

    if(this.faceScalePointerId != -1) {
      // Anchor the pinch to the two-finger midpoint rather than finger 1 —
      // both fingers contribute to translation, so the cluster doesn't
      // wobble if one finger jitters.
      final float midX = (this.faceMoveX + this.faceScaleX) * 0.5f;
      final float midY = (this.faceMoveY + this.faceScaleY) * 0.5f;
      this.faceCx = this.pinchStartCx + midX - this.pinchStartMidX;
      this.faceCy = this.pinchStartCy + midY - this.pinchStartMidY;

      final float dist = Math.max(1.0f, (float)Math.hypot(this.faceScaleX - this.faceMoveX, this.faceScaleY - this.faceMoveY));
      this.faceScale = Math.max(MIN_FACE_SCALE, Math.min(MAX_FACE_SCALE, this.pinchStartScale * dist / this.pinchStartDist));
    } else {
      this.faceCx = this.faceMoveX - this.grabDX;
      this.faceCy = this.faceMoveY - this.grabDY;
    }

    this.layoutFaceCluster();
    this.invalidate();
  }

  /** Hand the normalized cluster position/scale to the game thread for config persistence. */
  private void persistFaceLayout() {
    final float w = this.getWidth();
    final float h = this.getHeight();
    if(w > 0 && h > 0) {
      AndroidInput.reportFaceLayout(this.faceCx / w, (this.faceCy - this.layoutTop) / this.layoutH, this.faceScale);
    }
  }

  private void releaseStick() {
    this.stickPointerId = -1;
    this.stickDeflX = 0;
    this.stickDeflY = 0;
    if(this.lastStickAxisX != 0) {
      this.lastStickAxisX = 0;
      AndroidInput.gamepadAxis(AndroidInput.TOUCH_DEVICE_ID, InputAxis.LEFT_X, 0);
    }
    if(this.lastStickAxisY != 0) {
      this.lastStickAxisY = 0;
      AndroidInput.gamepadAxis(AndroidInput.TOUCH_DEVICE_ID, InputAxis.LEFT_Y, 0);
    }
    this.invalidate();
  }


  /** Recompute deflection for the owning finger and emit changed axes. */
  private void updateStick(final float x, final float y) {
    float dx = (x - this.stickAnchorX) / this.stickR;
    float dy = (y - this.stickAnchorY) / this.stickR;
    final float len = (float)Math.sqrt(dx * dx + dy * dy);
    if(len > 1.0f) {
      dx /= len;
      dy /= len;
    }
    if(Math.abs(dx) < STICK_DEADZONE) {
      dx = 0;
    }
    if(Math.abs(dy) < STICK_DEADZONE) {
      dy = 0;
    }

    this.stickDeflX = dx;
    this.stickDeflY = dy;

    if(dx != this.lastStickAxisX) {
      this.lastStickAxisX = dx;
      AndroidInput.gamepadAxis(AndroidInput.TOUCH_DEVICE_ID, InputAxis.LEFT_X, dx);
    }
    if(dy != this.lastStickAxisY) {
      this.lastStickAxisY = dy;
      AndroidInput.gamepadAxis(AndroidInput.TOUCH_DEVICE_ID, InputAxis.LEFT_Y, dy);
    }

    this.invalidate();
  }

  private void updateHeldTokens() {
    final Set<Object> tokens = new HashSet<>();

    for(int i = 0; i < this.active.size(); i++) {
      if(this.active.keyAt(i) == this.stickPointerId) {
        final float[] pos = this.active.valueAt(i);
        this.updateStick(pos[0], pos[1]);
        continue;
      }

      if(this.dpadPointers.contains(this.active.keyAt(i))) {
        final float[] pos = this.active.valueAt(i);
        this.collectDpad(pos[0], pos[1], tokens);
        continue;
      }

      final float[] pos = this.active.valueAt(i);
      final Ctrl c = this.hit(pos[0], pos[1]);
      if(c == null) {
        continue;
      }

      if(c.axis != null) {
        tokens.add(c.axis);
      } else if(c.button != null) {
        tokens.add(c.button);
      }
    }

    for(final Object token : tokens) {
      if(this.heldTokens.add(token)) {
        this.emit(token, true);
      }
    }

    final Set<Object> released = new HashSet<>(this.heldTokens);
    released.removeAll(tokens);
    for(final Object token : released) {
      this.heldTokens.remove(token);
      this.emit(token, false);
    }

    if(!released.isEmpty() || !tokens.isEmpty()) {
      this.invalidate();
    }
  }

  private void emit(final Object token, final boolean down) {
    if(token instanceof final InputButton button) {
      AndroidInput.gamepadButton(AndroidInput.TOUCH_DEVICE_ID, button, down);
    } else if(token instanceof final InputAxis axis) {
      AndroidInput.gamepadAxis(AndroidInput.TOUCH_DEVICE_ID, axis, down ? 1.0f : 0.0f);
    }
  }

  /* ---- Accessibility --------------------------------------------------
   * The controls are drawn directly on canvas, so the system sees this as
   * one opaque view. Virtual nodes expose each control with its real bounds
   * and a name — required for TalkBack/switch access, and it makes the UI
   * introspectable for automation (uiautomator reports every control's
   * rect). Purely additive: nothing about layout or drawing changes. ---- */

  /** Node ids: pressable controls, d-pad directions, then the drag surfaces
   *  (stick zone, cluster grips). Recomputed per query so a moved/resized
   *  control always reports its current rect. */
  private int nodeCount() {
    int n = this.controls.size() + this.dpadCtrls.size();
    if(this.moveControl != TouchMoveControl.DPAD) {
      n++;
    }
    if(!this.portrait && !this.folded) {
      n++;
    }
    if(this.dpadAdjustable()) {
      n++;
    }
    return n;
  }

  private Rect nodeBounds(final int id) {
    int i = id;
    if(i < 0) {
      return null;
    }
    if(i < this.controls.size()) {
      return ctrlBounds(this.controls.get(i));
    }
    i -= this.controls.size();
    if(i < this.dpadCtrls.size()) {
      return ctrlBounds(this.dpadCtrls.get(i));
    }
    i -= this.dpadCtrls.size();
    if(this.moveControl != TouchMoveControl.DPAD && i-- == 0) {
      return new Rect(0, (int)this.stickZoneTop, (int)this.stickZoneRight, (int)this.stickZoneBottom);
    }
    if(!this.portrait && !this.folded && i-- == 0) {
      return discRect(this.faceCx, this.faceCy, this.faceHubR);
    }
    if(this.dpadAdjustable() && i == 0) {
      return discRect(this.dpadCx, this.dpadCy, this.dpadHubR);
    }
    return null;
  }

  private String nodeLabel(final int id) {
    int i = id;
    if(i < this.controls.size()) {
      return ctrlLabel(this.controls.get(i));
    }
    i -= this.controls.size();
    if(i < this.dpadCtrls.size()) {
      return ctrlLabel(this.dpadCtrls.get(i));
    }
    i -= this.dpadCtrls.size();
    if(this.moveControl != TouchMoveControl.DPAD && i-- == 0) {
      return "Left analog stick";
    }
    if(!this.portrait && !this.folded && i-- == 0) {
      return "Move face buttons";
    }
    if(this.dpadAdjustable() && i == 0) {
      return "Move d-pad";
    }
    return null;
  }

  private static Rect ctrlBounds(final Ctrl c) {
    if(c.pw > 0) {
      return new Rect((int)(c.x - c.pw / 2), (int)(c.y - c.ph / 2), (int)(c.x + c.pw / 2), (int)(c.y + c.ph / 2));
    }
    return discRect(c.x, c.y, c.r);
  }

  private static Rect discRect(final float cx, final float cy, final float r) {
    return new Rect((int)(cx - r), (int)(cy - r), (int)(cx + r), (int)(cy + r));
  }

  private static String ctrlLabel(final Ctrl c) {
    if(c.button != null) {
      return switch(c.button) {
        case A -> "Cross";
        case B -> "Circle";
        case X -> "Square";
        case Y -> "Triangle";
        case DPAD_UP -> "D-pad up";
        case DPAD_DOWN -> "D-pad down";
        case DPAD_LEFT -> "D-pad left";
        case DPAD_RIGHT -> "D-pad right";
        case SELECT -> "Select";
        case START -> "Start";
        case LEFT_BUMPER -> "L1";
        case RIGHT_BUMPER -> "R1";
        default -> c.button.name();
      };
    }
    if(c.axis == InputAxis.LEFT_TRIGGER) {
      return "L2";
    }
    if(c.axis == InputAxis.RIGHT_TRIGGER) {
      return "R2";
    }
    return c.label;
  }

  /** Feed a brief tap at view coords through the normal touch path. */
  private void tapAt(final float x, final float y) {
    final long now = SystemClock.uptimeMillis();
    final MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
    this.handleTouch(down);
    down.recycle();
    this.postDelayed(() -> {
      final MotionEvent up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, x, y, 0);
      this.handleTouch(up);
      up.recycle();
    }, 60);
  }

  private final AccessibilityNodeProvider nodeProvider = new AccessibilityNodeProvider() {
    @Override
    public AccessibilityNodeInfo createAccessibilityNodeInfo(final int virtualViewId) {
      if(virtualViewId == HOST_VIEW_ID) {
        final AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
        TouchControlsView.this.onInitializeAccessibilityNodeInfo(info);
        for(int i = 0; i < TouchControlsView.this.nodeCount(); i++) {
          info.addChild(TouchControlsView.this, i);
        }
        return info;
      }

      final Rect bounds = TouchControlsView.this.nodeBounds(virtualViewId);
      final String label = TouchControlsView.this.nodeLabel(virtualViewId);
      if(bounds == null || label == null) {
        return null;
      }

      final AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
      info.setSource(TouchControlsView.this, virtualViewId);
      info.setParent(TouchControlsView.this);
      info.setPackageName(TouchControlsView.this.getContext().getPackageName());
      info.setClassName("android.widget.Button");
      info.setContentDescription(label);
      info.setBoundsInParent(bounds);
      info.setVisibleToUser(true);
      info.setEnabled(true);
      info.setFocusable(true);
      info.setClickable(true);
      info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
      return info;
    }

    @Override
    public boolean performAction(final int virtualViewId, final int action, final Bundle arguments) {
      if(action == AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.getId()) {
        final Rect bounds = TouchControlsView.this.nodeBounds(virtualViewId);
        if(bounds != null) {
          TouchControlsView.this.tapAt(bounds.centerX(), bounds.centerY());
          return true;
        }
      }
      return false;
    }
  };

  @Override
  public AccessibilityNodeProvider getAccessibilityNodeProvider() {
    return this.nodeProvider;
  }

  private boolean inStickZone(final float x, final float y) {
    return x < this.stickZoneRight && y > this.stickZoneTop && y < this.stickZoneBottom;
  }


  private Ctrl hit(final float x, final float y) {
    for(final Ctrl c : this.controls) {
      final float dx = x - c.x;
      final float dy = y - c.y;
      if(c.pw > 0) {
        if(Math.abs(dx) <= c.pw / 2 && Math.abs(dy) <= c.ph / 2) {
          return c;
        }
      } else if(dx * dx + dy * dy <= c.r * c.r) {
        return c;
      }
    }
    return null;
  }

  @Override
  protected void onDraw(final Canvas canvas) {
    if(this.dp == 0) {
      return;
    }

    // D-pad: bridging centre disc makes the four discs read as one pad
    if(this.moveControl != TouchMoveControl.STICK) {
      this.halo(canvas, this.dpadCx, this.dpadCy, this.dpadBoundR, GOLD, this.a(24));
      final float padR = this.dpadDeadR + 4 * this.dp;
      this.discPaint.setColor(Color.argb(this.a(120), Color.red(DARK), Color.green(DARK), Color.blue(DARK)));
      canvas.drawCircle(this.dpadCx, this.dpadCy, padR, this.discPaint);
      this.rimPaint.setColor(Color.argb(this.a(45), 255, 255, 255));
      canvas.drawCircle(this.dpadCx, this.dpadCy, padR, this.rimPaint);
      this.rimPaint.setColor(GOLD);
      for(final Ctrl c : this.dpadCtrls) {
        this.drawDiscButton(canvas, c, this.heldTokens.contains(c.button));
      }
      if(this.dpadAdjustable()) {
        this.drawGrip(canvas, this.dpadCx, this.dpadCy, this.dpadScale);
      }
    }

    // Floating stick: base sits at the rest position while idle, at the
    // anchor while owned.
    if(this.moveControl != TouchMoveControl.DPAD) {
      final float baseX = this.stickPointerId != -1 ? this.stickAnchorX : this.stickHomeX;
      final float baseY = this.stickPointerId != -1 ? this.stickAnchorY : this.stickHomeY;
      this.halo(canvas, baseX, baseY, this.stickR * 1.35f, GOLD, this.a(24));
      this.discPaint.setColor(Color.argb(this.a(120), Color.red(DARK), Color.green(DARK), Color.blue(DARK)));
      canvas.drawCircle(baseX, baseY, this.stickR, this.discPaint);
      this.rimPaint.setColor(Color.argb(this.a(45), 255, 255, 255));
      canvas.drawCircle(baseX, baseY, this.stickR, this.rimPaint);
      this.rimPaint.setColor(GOLD);

      // Thumb orb: dark disc, gold rim, top sheen
      final float nx = baseX + this.stickDeflX * this.stickR;
      final float ny = baseY + this.stickDeflY * this.stickR;
      final float nr = this.stickR * 0.45f;
      this.discPaint.setColor(Color.argb(this.a(235), Color.red(DARK), Color.green(DARK), Color.blue(DARK)));
      canvas.drawCircle(nx, ny, nr, this.discPaint);
      this.rimPaint.setAlpha(this.a(255));
      canvas.drawCircle(nx, ny, nr, this.rimPaint);
      this.rimPaint.setAlpha(255);
      this.tmpRect.set(nx - nr + 4 * this.dp, ny - nr + 4 * this.dp, nx + nr - 4 * this.dp, ny + nr - 4 * this.dp);
      this.sheenPaint.setAlpha(this.a(140));
      canvas.drawArc(this.tmpRect, 200f, 140f, false, this.sheenPaint);
      this.sheenPaint.setAlpha(140);
    }

    for(final Ctrl c : this.controls) {
      final boolean held = this.heldTokens.contains(c.button != null ? c.button : c.axis);
      if(c.pw > 0) {
        this.drawPill(canvas, c, held);
      } else {
        this.drawDiscButton(canvas, c, held);
      }
    }

    this.drawGrip(canvas, this.faceCx, this.faceCy, this.faceScale);
  }

  /** Centre grip: ring + four outward ticks suggest move/resize. Drawn at a
   * minimum size so it stays visible when the cluster is shrunken. */
  private void drawGrip(final Canvas canvas, final float cx, final float cy, final float scale) {
    final float gr = Math.max(7 * this.dp * scale, 10 * this.dp);
    this.rimPaint.setAlpha(this.a(55));
    canvas.drawCircle(cx, cy, gr, this.rimPaint);
    final float t0 = gr * 0.45f;
    final float t1 = gr * 0.8f;
    for(int i = 0; i < 4; i++) {
      final float dx = (float)Math.cos(Math.PI / 4 + i * Math.PI / 2);
      final float dy = (float)Math.sin(Math.PI / 4 + i * Math.PI / 2);
      canvas.drawLine(cx + dx * t0, cy + dy * t0, cx + dx * t1, cy + dy * t1, this.rimPaint);
    }
    this.rimPaint.setAlpha(255);
  }

  /** Soft radial glow behind a control. */
  private void halo(final Canvas canvas, final float x, final float y, final float r, final int color, final int alpha) {
    this.haloPaint.setShader(new RadialGradient(x, y, r,
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT,
        Shader.TileMode.CLAMP));
    canvas.drawCircle(x, y, r, this.haloPaint);
  }

  /** Rounded-rect control (shoulders, select/start). */
  private void drawPill(final Canvas canvas, final Ctrl c, final boolean held) {
    this.discPaint.setColor(Color.argb(this.a(held ? 235 : 190), Color.red(DARK), Color.green(DARK), Color.blue(DARK)));
    this.tmpRect.set(c.x - c.pw / 2, c.y - c.ph / 2, c.x + c.pw / 2, c.y + c.ph / 2);
    canvas.drawRoundRect(this.tmpRect, c.ph / 2, c.ph / 2, this.discPaint);
    this.rimPaint.setAlpha(this.a(held ? 255 : 180));
    canvas.drawRoundRect(this.tmpRect, c.ph / 2, c.ph / 2, this.rimPaint);
    this.rimPaint.setAlpha(255);
    this.labelPaint.setAlpha(this.a(held ? 255 : 240));
    canvas.drawText(c.label, c.x, c.y - (this.labelPaint.descent() + this.labelPaint.ascent()) / 2, this.labelPaint);
  }

  /** Base alpha scaled by the configured touch-controls opacity. */
  private int a(final int base) {
    return Math.round(base * this.opacity);
  }

  /** Round control (face buttons): dark disc, gold rim, sheen, PS symbol. */
  private void drawDiscButton(final Canvas canvas, final Ctrl c, final boolean held) {
    this.halo(canvas, c.x, c.y, c.r * 1.6f, GOLD, this.a(26));
    this.discPaint.setColor(Color.argb(this.a(held ? 240 : 200), Color.red(DARK), Color.green(DARK), Color.blue(DARK)));
    canvas.drawCircle(c.x, c.y, c.r, this.discPaint);
    this.rimPaint.setAlpha(this.a(held ? 255 : 190));
    canvas.drawCircle(c.x, c.y, c.r, this.rimPaint);
    this.rimPaint.setAlpha(255);
    this.tmpRect.set(c.x - c.r + 3 * this.dp, c.y - c.r + 3 * this.dp, c.x + c.r - 3 * this.dp, c.y + c.r - 3 * this.dp);
    this.sheenPaint.setAlpha(this.a(140));
    canvas.drawArc(this.tmpRect, 200f, 130f, false, this.sheenPaint);
    this.sheenPaint.setAlpha(140);
    this.drawFaceSymbol(canvas, c);
  }

  /** Face-button symbol in the configured style, drawn procedurally. */
  private void drawFaceSymbol(final Canvas canvas, final Ctrl c) {
    // D-pad arrows: stroked triangle rotated to the direction
    if(c.button == InputButton.DPAD_UP || c.button == InputButton.DPAD_DOWN || c.button == InputButton.DPAD_LEFT || c.button == InputButton.DPAD_RIGHT) {
      final float s = c.r * 0.34f;
      final float rot = switch(c.button) {
        case InputButton.DPAD_RIGHT -> 90;
        case InputButton.DPAD_DOWN -> 180;
        case InputButton.DPAD_LEFT -> 270;
        default -> 0;
      };
      this.symbolPaint.setColor(CREAM);
      this.symbolPaint.setAlpha(this.a(235));
      this.triPath.reset();
      this.triPath.moveTo(c.x, c.y - s);
      this.triPath.lineTo(c.x + s * 0.9f, c.y + s * 0.7f);
      this.triPath.lineTo(c.x - s * 0.9f, c.y + s * 0.7f);
      this.triPath.close();
      canvas.save();
      canvas.rotate(rot, c.x, c.y);
      canvas.drawPath(this.triPath, this.symbolPaint);
      canvas.restore();
      return;
    }

    if(this.faceButtonStyle == TouchFaceButtonStyle.XBOX) {
      // Xbox layout: Y top, B right, A bottom, X left
      final String letter = switch(c.button) {
        case InputButton.Y -> "Y";
        case InputButton.B -> "B";
        case InputButton.A -> "A";
        default -> "X";
      };
      this.drawLetter(canvas, c, letter, switch(c.button) {
        case InputButton.Y -> LETTER_YELLOW;
        case InputButton.B -> LETTER_RED;
        case InputButton.A -> LETTER_GREEN;
        default -> LETTER_BLUE;
      });
      return;
    }

    if(this.faceButtonStyle == TouchFaceButtonStyle.SWITCH) {
      // Nintendo layout: X top, A right, B bottom, Y left
      final String letter = switch(c.button) {
        case InputButton.Y -> "X";
        case InputButton.B -> "A";
        case InputButton.A -> "B";
        default -> "Y";
      };
      this.drawLetter(canvas, c, letter, switch(c.button) {
        case InputButton.Y -> LETTER_BLUE;
        case InputButton.B -> LETTER_RED;
        case InputButton.A -> LETTER_YELLOW;
        default -> LETTER_GREEN;
      });
      return;
    }

    // PlayStation symbols
    final float s = c.r * 0.32f;
    if(c.button == InputButton.Y) {
      this.symbolPaint.setColor(SYMBOL_TRIANGLE);
      this.symbolPaint.setAlpha(this.a(255));
      this.triPath.reset();
      this.triPath.moveTo(c.x, c.y - s);
      this.triPath.lineTo(c.x + s * 0.9f, c.y + s * 0.7f);
      this.triPath.lineTo(c.x - s * 0.9f, c.y + s * 0.7f);
      this.triPath.close();
      canvas.drawPath(this.triPath, this.symbolPaint);
    } else if(c.button == InputButton.B) {
      this.symbolPaint.setColor(SYMBOL_CIRCLE);
      this.symbolPaint.setAlpha(this.a(255));
      canvas.drawCircle(c.x, c.y, s * 0.85f, this.symbolPaint);
    } else if(c.button == InputButton.A) {
      this.symbolPaint.setColor(SYMBOL_CROSS);
      this.symbolPaint.setAlpha(this.a(255));
      canvas.drawLine(c.x - s, c.y - s, c.x + s, c.y + s, this.symbolPaint);
      canvas.drawLine(c.x + s, c.y - s, c.x - s, c.y + s, this.symbolPaint);
    } else if(c.button == InputButton.X) {
      this.symbolPaint.setColor(SYMBOL_SQUARE);
      this.symbolPaint.setAlpha(this.a(255));
      this.tmpRect.set(c.x - s * 0.85f, c.y - s * 0.85f, c.x + s * 0.85f, c.y + s * 0.85f);
      canvas.drawRect(this.tmpRect, this.symbolPaint);
    }
  }

  private void drawLetter(final Canvas canvas, final Ctrl c, final String letter, final int color) {
    this.letterPaint.setColor(color);
    this.letterPaint.setAlpha(this.a(255));
    this.letterPaint.setTextSize(c.r * 0.95f);
    canvas.drawText(letter, c.x, c.y - (this.letterPaint.descent() + this.letterPaint.ascent()) / 2, this.letterPaint);
  }

  @Override
  protected void onDetachedFromWindow() {
    super.onDetachedFromWindow();
    if(AndroidInput.overlay == this) {
      AndroidInput.overlay = null;
    }
  }
}
