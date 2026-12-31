package legend.game.android;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.UnderlineSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Single pre-launch screen for both states of the app — minimal design:
 * logo, one primary action, a status line, and quiet links into bottom
 * sheets.
 *
 * Normal mode (game data present): Launch + renderer status + "Graphics
 * options"/"Don't show again" links; a recovery banner appears while a
 * previous Vulkan init death is latched.
 *
 * Setup mode (no unpacked game data, or force_setup): the same shell but
 * the status card tracks the four LoD disc images (SAF multi-pick imports
 * into the ISOs dir); the primary button adapts — "Choose disc images…" →
 * "Continue anyway" → "Start" — and "Setup options" opens a sheet with
 * shared-storage access, storage location and game-data location.
 *
 * In both modes the primary action first runs the game-data prep (unpack
 * + script patches, formerly on the engine's loading eye) behind a
 * progress bar, then boots the game.
 */
public final class LauncherView extends FrameLayout {
  private static final String TAG = "SC-Setup";
  static final int PICK_ISOS = 41;

  private static final int COLOUR_BG = 0xff0b0e14;
  private static final int COLOUR_CARD = 0xff141a24;
  private static final int COLOUR_CARD_HI = 0xff24304a;
  private static final int COLOUR_SHEET = 0xff10151f;
  private static final int COLOUR_LINE = 0xff263043;
  private static final int COLOUR_TEXT = 0xffe8ecf2;
  private static final int COLOUR_DIM = 0xff9aa7b8;
  private static final int COLOUR_FAINT = 0xff5f6c80;
  private static final int COLOUR_GOLD = 0xffd8b45a;
  private static final int COLOUR_ON_GOLD = 0xff131a24;
  private static final int COLOUR_ACCENT = 0xff8ab4ff;
  private static final int COLOUR_GREEN = 0xff7bd88f;
  private static final int COLOUR_ERR = 0xffff8a80;
  private static final int COLOUR_WARN = 0xffffb86b;
  private static final int COLOUR_WARN_BG = 0xff241d12;
  private static final int COLOUR_WARN_LINE = 0xff4a3a2e;
  private static final int COLOUR_WARN_TEXT = 0xffd8c9a8;
  private static final int COLOUR_DIMMER = 0x8c04060a;
  private static final int COLOUR_RIPPLE = 0x22ffffff;

  private final Activity activity;
  private final Runnable onLaunch;
  private final boolean setupMode;
  /** Max width for center-column content — capped at the screen width so
   *  fixed-dp widgets don't clip off-screen on low-DPI phones. */
  private int contentWidth;

  private final View dim;
  private View optionsSheet;
  private View driverSheet;
  private View setupSheet;
  private final LinearLayout banner;
  private TextView statusLine;
  private TextView driverValue;
  private TextView[] segButtons;
  private LinearLayout driverRows;
  private LinearLayout links;
  private final String[] segValues = {"auto", "vulkan", "gles"};

  // --- Prep state (unpack + patch, moved out of the engine boot) -------
  private LinearLayout preparePanel;
  private ProgressBar prepareBar;
  private TextView prepareStatus;
  private TextView preparePct;
  private TextView prepareCancel;
  private volatile boolean preparing;
  private Thread prepareThread;

  // --- Setup state -------------------------------------------------------
  private Button primary;
  private LinearLayout setupLinks;
  private final TextView[] discSubs = new TextView[4];
  private final TextView[] discBadges = new TextView[4];
  private TextView unrecognized;
  private LinearLayout importPanel;
  private ProgressBar progressBar;
  private TextView progressText;
  private TextView storageValue;
  private TextView storageAction;
  private TextView saveLocValue;
  private TextView gameDataValue;
  private String saveLocKey;
  private String saveLocPath;
  private volatile boolean cancelImport;
  private Thread importThread;
  private int discsFound;

  /** Re-scan the ISO dirs so files dropped in by other means show up. */
  private final Runnable rescanTick = new Runnable() {
    @Override
    public void run() {
      LauncherView.this.rescan();
      LauncherView.this.postDelayed(this, 2000);
    }
  };

  public LauncherView(final Activity activity, final Runnable onLaunch, final boolean setupMode) {
    super(activity);
    this.activity = activity;
    this.onLaunch = onLaunch;
    this.setupMode = setupMode;
    this.setBackgroundColor(COLOUR_BG);

    // Refresh the driver pool before listing: bundled assets + user
    // drop-ins from Documents/Severed Chains/drivers/.
    TurnipLibs.sync();

    // Center-column widgets cap at screen width minus padding so nothing
    // renders off-screen on narrow/low-DPI phones.
    this.contentWidth = Math.min(this.dp(480),
      this.getResources().getDisplayMetrics().widthPixels - this.dp(48));

    // --- Center column -----------------------------------------------------
    final ScrollView scroll = new ScrollView(activity);
    scroll.setFillViewport(true);
    this.addView(scroll, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    final LinearLayout col = new LinearLayout(activity);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
    col.setPadding(this.dp(24), this.dp(24), this.dp(24), this.dp(48));
    scroll.addView(col);

    // Crash-recovery banner — only while a previous Vulkan init death is
    // latched; Launch still stays primary underneath it.
    this.banner = new LinearLayout(activity);
    this.banner.setOrientation(LinearLayout.HORIZONTAL);
    this.banner.setGravity(Gravity.CENTER_VERTICAL);
    this.banner.setBackground(this.rounded(COLOUR_WARN_BG, 12, COLOUR_WARN_LINE, 1));
    this.banner.setPadding(this.dp(16), this.dp(10), this.dp(16), this.dp(10));
    final LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
      Math.min(this.dp(460), this.contentWidth), ViewGroup.LayoutParams.WRAP_CONTENT);
    bannerLp.bottomMargin = this.dp(20);
    col.addView(this.banner, bannerLp);

    final TextView warnIcon = this.text("!", COLOUR_WARN, 15, true);
    warnIcon.setPadding(0, 0, this.dp(10), 0);
    this.banner.addView(warnIcon);
    this.banner.addView(this.bannerText(), new LinearLayout.LayoutParams(
      0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

    final ImageView logo = new ImageView(activity);
    logo.setImageResource(activity.getResources().getIdentifier(
      "sc_logo", "drawable", activity.getPackageName()));
    logo.setAdjustViewBounds(true);
    final LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
      Math.min(this.dp(340), this.contentWidth), ViewGroup.LayoutParams.WRAP_CONTENT);
    logoLp.bottomMargin = this.dp(18);
    col.addView(logo, logoLp);

    if(this.setupMode) {
      this.buildSetupColumn(col);
    } else {
      this.buildLauncherColumn(col);
    }

    // --- Footer ------------------------------------------------------------
    final LinearLayout footer = new LinearLayout(activity);
    footer.setPadding(this.dp(20), 0, this.dp(20), this.dp(14));
    final FrameLayout.LayoutParams footerLp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
    this.addView(footer, footerLp);
    // Hidden developer-mode unlock: 7 taps on the version line (release
    // builds; debug builds always have developer diagnostics).
    final TextView version = this.text("v" + GameLog.appVersion() + " · logs in Documents/Severed Chains/logs", COLOUR_FAINT, 10, false);
    version.setOnClickListener(v -> this.onVersionTap());
    footer.addView(version);

    // --- Scrim + bottom sheets ---------------------------------------------
    this.dim = new View(activity);
    this.dim.setBackgroundColor(COLOUR_DIMMER);
    this.dim.setVisibility(GONE);
    this.dim.setOnClickListener(v -> this.closeSheets());
    this.addView(this.dim, new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    this.optionsSheet = this.buildOptionsSheet();
    this.driverSheet = this.buildDriverSheet();
    this.refresh();

    if(this.setupMode) {
      this.setupSheet = this.buildSetupSheet();
      this.rescan();
      this.postDelayed(this.rescanTick, 2000);
      this.post(this::maybePromptStorage);
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    this.removeCallbacks(this.rescanTick);
    this.stopBarPulse();
    super.onDetachedFromWindow();
  }

  private int versionTaps;
  private long lastVersionTapMs;

  /** 7 taps on the footer unlocks developer diagnostics in release builds. */
  private void onVersionTap() {
    if(legend.game.android.diagnostics.DiagnosticsManager.access()
        == legend.game.android.diagnostics.DiagnosticsAccess.DEVELOPER) {
      return;
    }
    final long now = System.currentTimeMillis();
    if(now - this.lastVersionTapMs > 2000) {
      this.versionTaps = 0;
    }
    this.lastVersionTapMs = now;
    if(++this.versionTaps >= 7) {
      this.versionTaps = 0;
      AndroidEnv.setDevDiagnostics(true);
      Toast.makeText(this.activity, "Developer diagnostics enabled — see Diagnostics",
        Toast.LENGTH_LONG).show();
    } else if(this.versionTaps >= 3) {
      Toast.makeText(this.activity, (7 - this.versionTaps) + " taps to developer mode",
        Toast.LENGTH_SHORT).show();
    }
  }

  // ---------------------------------------------------------------------
  // Launcher mode
  // ---------------------------------------------------------------------

  private void buildLauncherColumn(final LinearLayout col) {
    this.primary = this.primaryButton("Launch");
    final LinearLayout.LayoutParams launchLp = new LinearLayout.LayoutParams(
      Math.min(this.dp(280), this.contentWidth), this.dp(52));
    launchLp.bottomMargin = this.dp(14);
    col.addView(this.primary, launchLp);
    this.primary.setOnClickListener(v -> this.startPrepare());

    this.statusLine = this.text("", COLOUR_DIM, 12, false);
    this.statusLine.setGravity(Gravity.CENTER);
    col.addView(this.spaced(this.statusLine, 0, 0, 0, 18));

    this.buildPreparePanel(col);

    this.links = new LinearLayout(activity);
    this.links.setGravity(Gravity.CENTER);
    col.addView(this.links);
    final TextView options = this.link("Graphics options");
    options.setOnClickListener(v -> this.openSheet(this.optionsSheet));
    this.links.addView(options);
    this.links.addView(this.text("", 0, 11, false), new LinearLayout.LayoutParams(this.dp(18), 1));
    final TextView diagnostics = this.link("Diagnostics");
    diagnostics.setOnClickListener(v -> this.activity.startActivity(
      new android.content.Intent(this.activity, legend.game.android.diagnostics.ui.DiagnosticsActivity.class)));
    this.links.addView(diagnostics);
    final TextView spacer = this.text("", 0, 11, false);
    this.links.addView(spacer, new LinearLayout.LayoutParams(this.dp(18), 1));
    final TextView dontShow = this.link("Don't show again");
    dontShow.setOnClickListener(v -> {
      AndroidEnv.setSkipLauncher(true);
      Toast.makeText(this.activity,
        "Won't show next time — changing renderer in Options brings it back",
        Toast.LENGTH_LONG).show();
    });
    this.links.addView(dontShow);
  }

  // ---------------------------------------------------------------------
  // Game-data prep (unpack + patch) — runs here with a progress bar
  // instead of on the engine's loading eye.
  // ---------------------------------------------------------------------

  private void buildPreparePanel(final LinearLayout col) {
    this.preparePanel = new LinearLayout(this.activity);
    this.preparePanel.setOrientation(LinearLayout.VERTICAL);
    this.preparePanel.setBackground(this.rounded(COLOUR_SHEET, 12, COLOUR_LINE, 1));
    this.preparePanel.setPadding(this.dp(16), this.dp(12), this.dp(16), this.dp(10));
    this.preparePanel.setVisibility(GONE);
    final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      this.contentWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = this.dp(14);
    col.addView(this.preparePanel, lp);

    this.preparePanel.addView(this.spaced(this.tag("PREPARING GAME DATA"), 0, 0, 0, 8));

    this.prepareBar = this.progressBar();
    this.preparePanel.addView(this.prepareBar, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, this.dp(6)));

    final LinearLayout meta = new LinearLayout(this.activity);
    meta.setGravity(Gravity.CENTER_VERTICAL);
    meta.setPadding(0, this.dp(6), 0, 0);
    this.preparePanel.addView(meta);
    this.prepareStatus = this.text("", COLOUR_TEXT, 11.5f, false);
    meta.addView(this.prepareStatus, new LinearLayout.LayoutParams(
      0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    this.preparePct = this.text("", COLOUR_DIM, 11, false);
    meta.addView(this.preparePct);

    this.prepareCancel = this.link("Cancel");
    this.prepareCancel.setPadding(0, this.dp(8), 0, 0);
    this.prepareCancel.setOnClickListener(v -> {
      // Unblocks the "waiting for discs" poll; other phases run to a safe
      // point and the detached result is simply discarded (a partial tree
      // has no version marker, so the next attempt redoes it).
      legend.game.unpacker.Unpacker.stop();
      this.endPrepare(null);
    });
    this.preparePanel.addView(this.prepareCancel);
  }

  private void startPrepare() {
    if(this.preparing) {
      return;
    }
    this.preparing = true;
    this.primary.setVisibility(GONE);
    this.statusLine.setVisibility(GONE);
    if(this.links != null) {
      this.links.setVisibility(GONE);
    }
    if(this.setupLinks != null) {
      this.setupLinks.setVisibility(GONE);
    }
    this.prepareStatus.setTextColor(COLOUR_TEXT);
    this.prepareStatus.setText("");
    this.preparePct.setText("");
    this.prepareBar.setProgress(0);
    this.startBarPulse(this.prepareBar);
    this.prepareCancel.setText("Cancel");
    this.preparePanel.setVisibility(VISIBLE);

    this.prepareThread = new Thread(() -> {
      try {
        AndroidEnv.prepareGameData(new AndroidEnv.PrepareListener() {
          @Override
          public void onStatus(final String status) {
            LauncherView.this.post(() -> LauncherView.this.prepareStatus.setText(status));
          }

          @Override
          public void onProgress(final int permille) {
            LauncherView.this.post(() -> {
              if(permille < 0) {
                LauncherView.this.startBarPulse(LauncherView.this.prepareBar);
                LauncherView.this.preparePct.setText("");
              } else {
                LauncherView.this.stopBarPulse();
                LauncherView.this.prepareBar.setProgress(Math.min(1000, permille));
                LauncherView.this.preparePct.setText(permille / 10 + "%");
              }
            });
          }
        });
        if(LauncherView.this.preparing && !LauncherView.this.activity.isFinishing()) {
          LauncherView.this.post(LauncherView.this.onLaunch);
        }
      } catch(final legend.game.unpacker.UnpackerStoppedRuntimeException e) {
        // Cancel path — quietly restore the launcher.
        LauncherView.this.post(() -> LauncherView.this.endPrepare(null));
      } catch(final Exception e) {
        Log.e(TAG, "Game data prep failed", e);
        LauncherView.this.post(() -> LauncherView.this.endPrepare(e));
      }
    }, "game-prepare");
    this.prepareThread.start();
  }

  /** Restore the launcher controls (cancel/success-silent path) or keep
   *  the panel up with the failure message until the user backs out. */
  private void endPrepare(final Exception error) {
    this.preparing = false;
    this.stopBarPulse();
    if(error == null) {
      this.preparePanel.setVisibility(GONE);
      this.primary.setVisibility(VISIBLE);
      this.statusLine.setVisibility(VISIBLE);
      if(this.links != null) {
        this.links.setVisibility(VISIBLE);
      }
      if(this.setupLinks != null) {
        this.setupLinks.setVisibility(VISIBLE);
      }
      return;
    }

    this.prepareStatus.setTextColor(COLOUR_ERR);
    this.prepareStatus.setText(error instanceof com.github.difflib.patch.PatchFailedException
      ? legend.game.i18n.I18n.translate("unpacker.patching_failed")
      : error.getMessage() != null ? error.getMessage() : String.valueOf(error));
    this.prepareCancel.setText("Back");
  }

  // ---------------------------------------------------------------------
  // Setup mode — center column
  // ---------------------------------------------------------------------

  private void buildSetupColumn(final LinearLayout col) {
    // Game-data status card — disc rows + unrecognized files note.
    final LinearLayout card = new LinearLayout(this.activity);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setBackground(this.rounded(COLOUR_CARD, 12, COLOUR_LINE, 1));
    card.setPadding(this.dp(18), this.dp(14), this.dp(18), this.dp(14));
    final LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
      this.contentWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
    cardLp.bottomMargin = this.dp(18);
    col.addView(card, cardLp);

    card.addView(this.spaced(this.tag("GAME DATA REQUIRED"), 0, 0, 0, 8));
    for(int i = 0; i < 4; i++) {
      final LinearLayout row = new LinearLayout(this.activity);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(0, this.dp(3), 0, this.dp(3));
      card.addView(row);

      final TextView badge = this.text(String.valueOf(i + 1), COLOUR_DIM, 11, true);
      badge.setGravity(Gravity.CENTER);
      badge.setBackground(this.rounded(COLOUR_SHEET, 10, COLOUR_LINE, 1));
      row.addView(badge, new LinearLayout.LayoutParams(this.dp(22), this.dp(22)));
      this.discBadges[i] = badge;

      final TextView sub = this.text("Disc " + (i + 1) + " — not provided", COLOUR_DIM, 11.5f, false);
      sub.setSingleLine(true);
      sub.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
      sub.setPadding(this.dp(10), 0, 0, 0);
      row.addView(sub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
      this.discSubs[i] = sub;
    }

    this.unrecognized = this.text("", COLOUR_ERR, 10.5f, false);
    this.unrecognized.setPadding(0, this.dp(6), 0, 0);
    this.unrecognized.setVisibility(GONE);
    card.addView(this.unrecognized);

    this.statusLine = this.text("", COLOUR_DIM, 12, false);
    this.statusLine.setGravity(Gravity.CENTER);
    col.addView(this.spaced(this.statusLine, 0, 0, 0, 14));

    // Import progress — appears while SAF picks are copying in.
    this.importPanel = new LinearLayout(this.activity);
    this.importPanel.setOrientation(LinearLayout.VERTICAL);
    this.importPanel.setBackground(this.rounded(COLOUR_SHEET, 12, COLOUR_LINE, 1));
    this.importPanel.setPadding(this.dp(16), this.dp(12), this.dp(16), this.dp(12));
    this.importPanel.setVisibility(GONE);
    final LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(
      this.contentWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
    importLp.bottomMargin = this.dp(14);
    col.addView(this.importPanel, importLp);

    this.progressBar = this.progressBar();
    this.importPanel.addView(this.progressBar, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, this.dp(6)));

    this.progressText = this.text("", COLOUR_TEXT, 12, false);
    this.progressText.setPadding(0, this.dp(6), 0, 0);
    this.importPanel.addView(this.progressText);

    final TextView cancel = this.link("Cancel import");
    cancel.setOnClickListener(v -> this.cancelImport = true);
    cancel.setPadding(0, this.dp(8), 0, 0);
    this.importPanel.addView(cancel);

    this.primary = this.primaryButton("Choose disc images…");
    final LinearLayout.LayoutParams primaryLp = new LinearLayout.LayoutParams(
      Math.min(this.dp(280), this.contentWidth), this.dp(52));
    primaryLp.bottomMargin = this.dp(14);
    col.addView(this.primary, primaryLp);

    this.buildPreparePanel(col);

    this.setupLinks = new LinearLayout(this.activity);
    this.setupLinks.setGravity(Gravity.CENTER);
    col.addView(this.setupLinks);
    this.refreshSetupLinks();
  }

  private void refreshSetupLinks() {
    this.setupLinks.removeAllViews();

    if(this.discsFound > 0) {
      final TextView pick = this.link("Choose disc images…");
      pick.setOnClickListener(v -> this.launchPicker());
      this.setupLinks.addView(pick);
      this.setupLinks.addView(this.text("", 0, 11, false),
        new LinearLayout.LayoutParams(this.dp(18), 1));
    }

    final TextView options = this.link("Setup options");
    options.setOnClickListener(v -> this.openSheet(this.setupSheet));
    this.setupLinks.addView(options);
    this.setupLinks.addView(this.text("", 0, 11, false),
      new LinearLayout.LayoutParams(this.dp(18), 1));
    final TextView gfx = this.link("Graphics options");
    gfx.setOnClickListener(v -> this.openSheet(this.optionsSheet));
    this.setupLinks.addView(gfx);
    this.setupLinks.addView(this.text("", 0, 11, false),
      new LinearLayout.LayoutParams(this.dp(18), 1));
    // Diagnostics stays reachable even when the engine never boots.
    final TextView diagnostics = this.link("Diagnostics");
    diagnostics.setOnClickListener(v -> this.activity.startActivity(
      new android.content.Intent(this.activity, legend.game.android.diagnostics.ui.DiagnosticsActivity.class)));
    this.setupLinks.addView(diagnostics);
  }

  /** Updates the primary button + links for the current disc count. */
  private void refreshSetupPrimary() {
    if(this.discsFound == 0) {
      this.primary.setText("Choose disc images…");
      this.primary.setOnClickListener(v -> this.launchPicker());
    } else {
      this.primary.setText(this.discsFound == 4 ? "Start" : "Continue anyway");
      this.primary.setOnClickListener(v -> this.startPrepare());
    }
    this.refreshSetupLinks();
  }

  private View buildSetupSheet() {
    final LinearLayout sheet = this.sheetShell();
    this.addView(sheet, this.sheetLp());

    // Shared storage — grants Documents/Severed Chains for ISOs + saves.
    final LinearLayout row1 = this.sheetRow(true);
    final LinearLayout stLines = new LinearLayout(this.activity);
    stLines.setOrientation(LinearLayout.VERTICAL);
    row1.addView(stLines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    stLines.addView(this.text("Shared storage", COLOUR_TEXT, 12.5f, false));
    this.storageValue = this.text("", COLOUR_DIM, 10.5f, false);
    stLines.addView(this.storageValue);
    this.storageAction = this.link("Enable");
    this.storageAction.setTextColor(COLOUR_GOLD);
    this.storageAction.setOnClickListener(v -> this.requestStorageAccess());
    row1.addView(this.storageAction);
    sheet.addView(row1);

    // Storage location — radio dialog covering Saves, ISOs, logs and
    // driver drop-ins.
    final LinearLayout row2 = this.sheetRow(true);
    final LinearLayout svLines = new LinearLayout(this.activity);
    svLines.setOrientation(LinearLayout.VERTICAL);
    row2.addView(svLines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    svLines.addView(this.text("Storage location", COLOUR_TEXT, 12.5f, false));
    this.saveLocValue = this.text("", COLOUR_DIM, 10.5f, false);
    svLines.addView(this.saveLocValue);
    row2.addView(this.text("▾", COLOUR_ACCENT, 12, false));
    row2.setOnClickListener(v -> this.pickSaveLocation());
    sheet.addView(row2);

    // Game-data location — only while a removable volume exists.
    if(AndroidEnv.dataRootFor("sd") != null) {
      final LinearLayout row3 = this.sheetRow(true);
      final LinearLayout gdLines = new LinearLayout(this.activity);
      gdLines.setOrientation(LinearLayout.VERTICAL);
      row3.addView(gdLines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
      gdLines.addView(this.text("Game data location", COLOUR_TEXT, 12.5f, false));
      this.gameDataValue = this.text("", COLOUR_DIM, 10.5f, false);
      gdLines.addView(this.gameDataValue);
      row3.addView(this.text("▾", COLOUR_ACCENT, 12, false));
      row3.setOnClickListener(v -> this.pickGameDataLocation());
      sheet.addView(row3);
      this.updateGameDataValue();
    }

    final TextView note = this.text(
      String.format(Locale.US, "Free space: %.1f GB (about 3 GB needed) · crash and debug logs live in Documents/Severed Chains/logs",
        new StatFs(this.activity.getFilesDir().getAbsolutePath()).getAvailableBytes() / 1e9),
      COLOUR_FAINT, 10, false);
    note.setPadding(this.dp(4), this.dp(2), this.dp(4), 0);
    sheet.addView(note);

    this.updateStorageValue();
    this.updateSaveLocationValue();
    return sheet;
  }

  // ---------------------------------------------------------------------
  // Setup — storage + location pickers + dialogs
  // ---------------------------------------------------------------------

  /** All-files access for the public Documents folders (or legacy WRITE on API <=28). */
  private void requestStorageAccess() {
    if(Build.VERSION.SDK_INT >= 30) {
      try {
        this.activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
          Uri.parse("package:" + this.activity.getPackageName())));
      } catch(final ActivityNotFoundException e) {
        this.activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
      }
    } else {
      this.activity.requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 42);
    }
  }

  /** One-time prompt for shared storage access on first run; the setup
   *  sheet's "Enable" link remains afterwards as the fallback entry point. */
  private void maybePromptStorage() {
    final File shown = new File(this.activity.getFilesDir(), "storage-prompt-shown");
    if(AndroidEnv.hasSharedStorageAccess() || shown.isFile()) {
      return;
    }

    new AlertDialog.Builder(this.activity, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle("Enable shared storage?")
      .setMessage("Severed Chains uses Documents/Severed Chains for saves, disc images, logs and Vulkan driver drop-ins, so you can manage files with any file manager and keep saves if the app is uninstalled.\n\nYou can also do this later from Setup options.")
      .setPositiveButton("Enable access", (d, w) -> {
        this.markShown(shown);
        this.requestStorageAccess();
      })
      .setNegativeButton("Not now", (d, w) -> this.markShown(shown))
      .show();
  }

  private void markShown(final File flag) {
    try {
      //noinspection ResultOfMethodCallIgnored
      flag.createNewFile();
    } catch(final IOException ignored) { }
  }

  private void updateStorageValue() {
    final boolean granted = AndroidEnv.hasSharedStorageAccess();
    this.storageValue.setText(granted
      ? "enabled — Saves, ISOs, logs and drivers live in Documents/Severed Chains"
      : "disabled — files stay in private app storage");
    this.storageAction.setVisibility(granted ? GONE : VISIBLE);
  }

  private void updateSaveLocationValue() {
    // savesPath() may write-probe the SD — only recompute when the chosen
    // location or mounted root changes, not on every rescan tick.
    final boolean granted = AndroidEnv.hasSharedStorageAccess();
    final File root = AndroidEnv.sdCardRoot();
    final String key = AndroidEnv.saveLocation() + "|" + granted + "|" + (root != null ? root.getAbsolutePath() : "-");
    if(!key.equals(this.saveLocKey)) {
      this.saveLocKey = key;
      this.saveLocPath = AndroidEnv.savesPath().toString();
    }
    final String name = switch(AndroidEnv.saveLocation()) {
      case "internal" -> "internal app storage";
      case "sd" -> "SD card";
      case "documents" -> "Documents/Severed Chains";
      default -> AndroidEnv.hasSharedStorageAccess() ? "Documents/Severed Chains" : "internal (default until storage access is granted)";
    };
    this.saveLocValue.setText(name + " · saves, ISOs, logs, drivers");
  }

  private void updateGameDataValue() {
    if(this.gameDataValue == null) {
      return;
    }
    final boolean sd = "sd".equals(AndroidEnv.gameDataLocation()) && AndroidEnv.dataRootFor("sd") != null;
    final File root = AndroidEnv.gameDataRoot();
    this.gameDataValue.setText((sd ? "SD card" : "internal") + " · " + new File(root, "files").getAbsolutePath());
  }

  /** Radio picker for where user-facing dirs (saves, ISOs, logs, driver
   *  drop-ins) live. Documents is the default; SD appears only while a
   *  removable volume is mounted. */
  private void pickSaveLocation() {
    final List<String> labels = new ArrayList<>();
    final List<String> values = new ArrayList<>();
    labels.add("Shared storage (default) — Documents/Severed Chains");
    values.add("auto");
    labels.add("Internal app storage — private, removed on uninstall");
    values.add("internal");
    final File sd = AndroidEnv.sdSavesTarget();
    if(sd != null) {
      labels.add("SD card — " + sd.getParent() + "/…");
      values.add("sd");
    }

    int checked = values.indexOf(AndroidEnv.saveLocation());
    if(checked < 0) {
      checked = 0;
    }

    new AlertDialog.Builder(this.activity, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle("Storage location")
      .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, w) -> {
        AndroidEnv.setSaveLocation(values.get(w));
        d.dismiss();
        this.saveLocKey = null;
        this.updateSaveLocationValue();
      })
      .setNegativeButton("Cancel", null)
      .show();
  }

  /** Radio picker for where the unpacked files/ tree lives. Internal is
   *  always offered; SD only while a removable volume is mounted. A change
   *  flags a verified move of the tree at the next launch. */
  private void pickGameDataLocation() {
    final List<String> labels = new ArrayList<>();
    final List<String> values = new ArrayList<>();
    labels.add("Internal app storage — private, removed on uninstall");
    values.add("internal");
    final File sd = AndroidEnv.dataRootFor("sd");
    if(sd != null) {
      labels.add("SD card — " + sd.getAbsolutePath());
      values.add("sd");
    }

    int checked = values.indexOf("sd".equals(AndroidEnv.gameDataLocation()) ? "sd" : "internal");
    if(checked < 0) {
      checked = 0;
    }

    new AlertDialog.Builder(this.activity, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle("Game data location")
      .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, w) -> {
        AndroidEnv.setGameDataLocation(values.get(w));
        d.dismiss();
        this.updateGameDataValue();
      })
      .setNegativeButton("Cancel", null)
      .show();
  }

  // ---------------------------------------------------------------------
  // Setup — disc picker + import
  // ---------------------------------------------------------------------

  private void launchPicker() {
    final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
      .addCategory(Intent.CATEGORY_OPENABLE)
      .setType("*/*")
      .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    this.activity.startActivityForResult(intent, PICK_ISOS);
  }

  /** Called from MainActivity.onActivityResult while this view is showing. */
  public void onPickerResult(final int requestCode, final int resultCode, final Intent data) {
    if(requestCode != PICK_ISOS || resultCode != Activity.RESULT_OK || data == null) {
      return;
    }

    final List<Uri> uris = new ArrayList<>();
    final ClipData clip = data.getClipData();
    if(clip != null) {
      for(int i = 0; i < clip.getItemCount(); i++) {
        uris.add(clip.getItemAt(i).getUri());
      }
    } else if(data.getData() != null) {
      uris.add(data.getData());
    }

    if(!uris.isEmpty()) {
      this.importUris(uris);
    }
  }

  private void importUris(final List<Uri> uris) {
    if(this.importThread != null) {
      return;
    }

    this.cancelImport = false;
    this.post(() -> this.importPanel.setVisibility(VISIBLE));
    this.importThread = new Thread(() -> {
      for(int i = 0; i < uris.size() && !this.cancelImport; i++) {
        this.copyIso(uris.get(i), i + 1, uris.size());
      }

      this.post(() -> {
        this.importThread = null;
        this.importPanel.setVisibility(GONE);
        this.rescan();
      });
    }, "iso-import");
    this.importThread.start();
  }

  private void copyIso(final Uri uri, final int index, final int count) {
    String name = null;
    long size = -1;
    try(final Cursor cursor = this.activity.getContentResolver().query(uri, null, null, null, null)) {
      if(cursor != null && cursor.moveToFirst()) {
        final int nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
        final int sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE);
        if(nameCol >= 0) {
          name = cursor.getString(nameCol);
        }
        if(sizeCol >= 0) {
          size = cursor.getLong(sizeCol);
        }
      }
    } catch(final RuntimeException e) {
      Log.w(TAG, "Failed to query picked file metadata", e);
    }

    if(name == null || name.isEmpty()) {
      name = "disc-" + index + ".bin";
    }
    name = new File(name).getName(); // strip any path components

    // When shared storage access is granted, stage into Documents/Severed
    // Chains/ISOs so the files stay user-managed; the unpacker scans both.
    final File destDir = AndroidEnv.isoDestDir();
    //noinspection ResultOfMethodCallIgnored
    destDir.mkdirs();

    final File existing = new File(destDir, name);
    if(size > 0 && existing.isFile() && existing.length() == size) {
      this.updateProgress(index, count, name + " already imported", 1.0f);
      return;
    }

    final File dest = existing.exists() ? this.uniqueName(destDir, name) : existing;
    final File part = new File(destDir, dest.getName() + ".part");

    try(final InputStream in = this.activity.getContentResolver().openInputStream(uri);
        final FileOutputStream out = new FileOutputStream(part)) {
      if(in == null) {
        throw new IOException("Could not open picked file");
      }

      final byte[] buffer = new byte[256 * 1024];
      long copied = 0;
      int read;
      while((read = in.read(buffer)) >= 0) {
        if(this.cancelImport) {
          break;
        }
        out.write(buffer, 0, read);
        copied += read;
        if(size > 0) {
          final float frac = copied / (float)size;
          this.updateProgress(index, count, name, frac);
        } else {
          this.updateProgress(index, count, name + " (" + copied / 1_048_576 + " MB)", -1);
        }
      }

      if(this.cancelImport || (size > 0 && copied < size)) {
        part.delete();
        this.updateProgress(index, count, this.cancelImport ? "Import cancelled" : "Import truncated — try again", -1);
        return;
      }

      if(!part.renameTo(dest)) {
        part.delete();
        throw new IOException("Failed to move imported file into place");
      }

      final long total = copied;
      this.updateProgress(index, count, name + " (" + total / 1_048_576 + " MB) done", 1.0f);
      Log.i(TAG, "Imported " + dest);
    } catch(final IOException | RuntimeException e) {
      Log.e(TAG, "ISO import failed", e);
      part.delete();
      final String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
      this.updateProgress(index, count, "Import failed: " + msg, -1);
    }
  }

  private File uniqueName(final File dir, final String name) {
    final int dot = name.lastIndexOf('.');
    final String base = dot > 0 ? name.substring(0, dot) : name;
    final String ext = dot > 0 ? name.substring(dot) : "";

    for(int i = 1; ; i++) {
      final File candidate = new File(dir, base + " (" + i + ")" + ext);
      if(!candidate.exists()) {
        return candidate;
      }
    }
  }

  private void updateProgress(final int index, final int count, final String text, final float frac) {
    this.post(() -> {
      this.progressText.setText("File " + index + "/" + count + ": " + text);
      if(frac >= 0) {
        this.stopBarPulse();
        this.progressBar.setProgress((int)(frac * 1000));
      } else {
        this.startBarPulse(this.progressBar);
      }
    });
  }

  /** Thin rounded gold bar matching the launcher palette — the stock
   *  holo/material progress drawable is a thick grey slab that clashes
   *  with the card styling. "Indeterminate" is a ping-pong sweep driven
   *  by {@link #startBarPulse}, not a system drawable. */
  private ProgressBar progressBar() {
    // progressBarStyleHorizontal gives determinate behaviour (a bare
    // ProgressBar defaults to indeterminate-only); only its progress
    // drawable is replaced — the pulse animator covers "indeterminate".
    final ProgressBar bar = new ProgressBar(this.activity, null, android.R.attr.progressBarStyleHorizontal);
    bar.setMax(1000);

    final GradientDrawable track = new GradientDrawable();
    track.setColor(COLOUR_LINE);
    track.setCornerRadius(this.dp(3));
    final GradientDrawable fill = new GradientDrawable();
    fill.setColor(COLOUR_GOLD);
    fill.setCornerRadius(this.dp(3));

    final android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
      new android.graphics.drawable.Drawable[] {
        track,
        new android.graphics.drawable.ClipDrawable(fill, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL),
      });
    layers.setId(0, android.R.id.background);
    layers.setId(1, android.R.id.progress);
    bar.setProgressDrawable(layers);
    bar.setIndeterminate(false);
    return bar;
  }

  private android.animation.ValueAnimator barPulse;

  private void startBarPulse(final ProgressBar bar) {
    if(this.barPulse == null) {
      this.barPulse = android.animation.ValueAnimator.ofInt(0, 1000);
      this.barPulse.setDuration(1400);
      this.barPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
      this.barPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
    }
    this.barPulse.cancel();
    this.barPulse.removeAllUpdateListeners();
    this.barPulse.addUpdateListener(a -> bar.setProgress((Integer)a.getAnimatedValue()));
    this.barPulse.start();
  }

  private void stopBarPulse() {
    if(this.barPulse != null) {
      this.barPulse.cancel();
    }
  }

  // ---------------------------------------------------------------------
  // Setup — disc scan
  // ---------------------------------------------------------------------

  private void rescan() {
    this.updateStorageValue();
    this.updateSaveLocationValue();
    this.updateGameDataValue();

    final File[] discs = new File[4];
    final DiscImage.Info[] infos = new DiscImage.Info[4];
    final List<String> other = new ArrayList<>();
    int found = 0;

    for(final java.nio.file.Path dir : AndroidEnv.isoDirs()) {
      final File[] files = dir.toFile().listFiles();
      if(files == null) {
        continue;
      }

      for(final File file : files) {
        if(!file.isFile() || file.getName().endsWith(".part")) {
          continue;
        }

        final DiscImage.Info info = DiscImage.detect(file.toPath());
        final int slot = info.disc() - 1;

        if(info.kind() == DiscImage.Kind.US && slot >= 0 && (discs[slot] == null || infos[slot].kind() == DiscImage.Kind.OTHER_REGION)) {
          // A US disc displaces a wrong-region file claiming its slot
          if(discs[slot] != null) {
            other.add(discs[slot].getName());
          }
          discs[slot] = file;
          infos[slot] = info;
        } else if(info.kind() == DiscImage.Kind.OTHER_REGION && slot >= 0 && discs[slot] == null) {
          // Occupies the slot so the user sees which disc it is, but flags the region
          discs[slot] = file;
          infos[slot] = info;
        } else {
          other.add(file.getName());
        }
      }
    }

    for(final DiscImage.Info info : infos) {
      if(info != null && info.kind() == DiscImage.Kind.US) {
        found++;
      }
    }

    // The same file can be visible in both scanned dirs (internal + public);
    // don't list names already claimed by a disc slot as unrecognized.
    other.removeIf(name -> {
      for(final File disc : discs) {
        if(disc != null && disc.getName().equals(name)) {
          return true;
        }
      }
      return false;
    });

    for(int i = 0; i < 4; i++) {
      final TextView badge = this.discBadges[i];
      final TextView sub = this.discSubs[i];
      if(discs[i] == null) {
        badge.setTextColor(COLOUR_DIM);
        sub.setText("Disc " + (i + 1) + " — not provided");
        sub.setTextColor(COLOUR_DIM);
      } else if(infos[i].kind() == DiscImage.Kind.US) {
        badge.setTextColor(COLOUR_GREEN);
        sub.setText("Disc " + (i + 1) + " — " + discs[i].getName());
        sub.setTextColor(COLOUR_DIM);
      } else {
        badge.setTextColor(COLOUR_ERR);
        sub.setText("Disc " + (i + 1) + " — " + discs[i].getName() + " (wrong region " + infos[i].region() + ")");
        sub.setTextColor(COLOUR_ERR);
      }
    }

    if(other.isEmpty()) {
      this.unrecognized.setVisibility(GONE);
    } else {
      this.unrecognized.setText("Unrecognized files: " + String.join(", ", other));
      this.unrecognized.setVisibility(VISIBLE);
    }

    this.statusLine.setText(found == 4
      ? "All discs found — first start unpacks the game data (~3 GB)"
      : found + "/4 discs found — the game data unpacks on Start");

    if(found != this.discsFound) {
      this.discsFound = found;
      this.refreshSetupPrimary();
    }
  }

  // ---------------------------------------------------------------------
  // Sheets — graphics options + driver picker (normal mode)
  // ---------------------------------------------------------------------

  private View buildOptionsSheet() {
    final LinearLayout sheet = this.sheetShell();
    this.addView(sheet, this.sheetLp());

    final boolean vulkanAvailable = AngleLibs.dir() != null;

    // Renderer row: label + segmented control
    final LinearLayout row1 = this.sheetRow(false);
    row1.setLayoutParams(new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    row1.addView(this.tag("RENDERER"), new LinearLayout.LayoutParams(
      0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    final LinearLayout seg = new LinearLayout(activity);
    seg.setBackground(this.rounded(0xff101722, 10, COLOUR_LINE, 1));
    final String[] labels = {"Auto", "Vulkan", "OpenGL ES"};
    this.segButtons = new TextView[3];
    for(int i = 0; i < 3; i++) {
      final int idx = i;
      if(!vulkanAvailable && "vulkan".equals(this.segValues[i])) {
        continue;
      }
      final TextView b = this.text(labels[i], COLOUR_DIM, 12, false);
      b.setPadding(this.dp(13), this.dp(6), this.dp(13), this.dp(6));
      b.setOnClickListener(v -> {
        AndroidEnv.setRendererBackend(this.segValues[idx]);
        this.refresh();
        this.toast("Renderer set — applies on next launch");
      });
      this.segButtons[i] = b;
      seg.addView(b);
    }
    row1.addView(seg);
    sheet.addView(row1);

    // Driver row — opens the second sheet
    final LinearLayout row2 = this.sheetRow(true);
    row2.addView(this.tag("VULKAN DRIVER"), new LinearLayout.LayoutParams(
      0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    this.driverValue = this.text("", COLOUR_ACCENT, 12, false);
    row2.addView(this.driverValue);
    row2.setOnClickListener(v -> {
      this.populateDriverRows();
      this.openSheet(this.driverSheet);
    });
    sheet.addView(row2);

    final LinearLayout foot = new LinearLayout(activity);
    foot.setPadding(this.dp(4), this.dp(2), this.dp(4), 0);
    sheet.addView(foot);
    final TextView reset = this.link("Reset to automatic");
    reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
    reset.setOnClickListener(v -> {
      AndroidEnv.setRendererBackend("auto");
      AndroidEnv.setVulkanDriver("auto");
      this.refresh();
      this.toast("Reset to automatic");
    });
    foot.addView(reset, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    foot.addView(this.text("applies on next launch", COLOUR_FAINT, 10, false));
    return sheet;
  }

  private View buildDriverSheet() {
    final LinearLayout sheet = this.sheetShell();
    this.addView(sheet, this.sheetLp());
    sheet.addView(this.spaced(this.tag("VULKAN DRIVER"), 0, 0, 0, 8));
    this.driverRows = new LinearLayout(activity);
    this.driverRows.setOrientation(LinearLayout.VERTICAL);
    sheet.addView(this.driverRows);
    final TextView hint = this.text(
      "Add drivers: copy vulkan.*.so to Documents/Severed Chains/drivers/",
      COLOUR_FAINT, 10, false);
    hint.setPadding(this.dp(4), this.dp(6), this.dp(4), 0);
    sheet.addView(hint);
    return sheet;
  }

  private void populateDriverRows() {
    this.driverRows.removeAllViews();
    this.driverRows.addView(this.driverRow("auto", "Automatic",
      "matches driver to your GPU — picks " + pretty(TurnipLibs.resolve("auto")), null));
    this.driverRows.addView(this.driverRow("system", "System",
      "vendor Vulkan driver (kgsl)", "Stable"));
    for(final String name : TurnipLibs.drivers()) {
      this.driverRows.addView(this.driverRow(name, name,
        TurnipLibs.isBundled(name) ? "bundled with app" : "from Documents/drivers/",
        TurnipLibs.isBundled(name) ? "Bundled" : "Imported"));
    }
  }

  private View driverRow(final String value, final String title, final String sub, final String chip) {
    final LinearLayout row = this.sheetRow(true);
    row.setPadding(this.dp(12), this.dp(9), this.dp(12), this.dp(9));
    final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = this.dp(7);
    row.setLayoutParams(lp);

    final TextView radio = new TextView(this.activity);
    radio.setTag("radio");
    radio.setBackground(this.radioDrawable(value.equals(AndroidEnv.vulkanDriver())));
    row.addView(radio, new LinearLayout.LayoutParams(this.dp(15), this.dp(15)));

    final LinearLayout lines = new LinearLayout(activity);
    lines.setOrientation(LinearLayout.VERTICAL);
    lines.setPadding(this.dp(10), 0, this.dp(8), 0);
    row.addView(lines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    lines.addView(this.text(title, COLOUR_TEXT, 12.5f, false));
    lines.addView(this.text(sub, COLOUR_DIM, 10.5f, false));

    if(chip != null) {
      final TextView badge = this.text(chip, "Stable".equals(chip) ? COLOUR_GREEN : COLOUR_DIM, 10, false);
      badge.setBackground(this.rounded(0, 10, "Stable".equals(chip) ? 0xff2e4a37 : COLOUR_LINE, 1));
      badge.setPadding(this.dp(9), this.dp(3), this.dp(9), this.dp(3));
      row.addView(badge);
    }

    row.setOnClickListener(v -> {
      AndroidEnv.setVulkanDriver(value);
      this.refresh();
      this.openSheet(this.optionsSheet);   // back to options sheet
      this.toast("Driver set — applies on next launch");
    });
    return row;
  }

  // ---------------------------------------------------------------------
  // State
  // ---------------------------------------------------------------------

  private void refresh() {
    final boolean failed = AndroidEnv.angleFailed() && "vulkan".equals(AndroidEnv.rendererBackend());
    this.banner.setVisibility(failed ? VISIBLE : GONE);

    final String backend = AndroidEnv.rendererBackend();
    final String gpu = TurnipLibs.gpuName();
    final String status;
    if(failed) {
      status = "OpenGL ES · system driver · after Vulkan failure";
    } else if("gles".equals(backend)) {
      status = "OpenGL ES · system driver";
    } else if("vulkan".equals(backend)) {
      status = "Vulkan · " + pretty(TurnipLibs.resolve(AndroidEnv.vulkanDriver()))
        + (gpu != null ? " · for " + gpu : "");
    } else {
      status = "Automatic · tries Vulkan first, GLES on failure";
    }
    if(!this.setupMode) {
      // In setup mode statusLine carries the disc count — rescan() owns it
      this.statusLine.setText(status);
    }

    final String sel = AndroidEnv.vulkanDriver();
    this.driverValue.setText("auto".equals(sel)
      ? "auto → " + pretty(TurnipLibs.resolve(sel)) + " ▾"
      : pretty(sel) + " ▾");

    for(int i = 0; i < this.segButtons.length; i++) {
      final TextView b = this.segButtons[i];
      if(b == null) {
        continue;
      }
      final boolean on = this.segValues[i].equals(backend);
      b.setTextColor(on ? COLOUR_TEXT : COLOUR_DIM);
      b.getPaint().setFakeBoldText(on);
      b.setBackground(on ? this.rounded(COLOUR_CARD_HI, 9, 0, 0) : null);
    }
  }

  private TextView bannerText() {
    final String plain = "Vulkan didn't finish starting last time — OpenGL ES is selected this launch. ";
    final String link = "Try Vulkan again";
    final SpannableString s = new SpannableString(plain + link);
    final int start = plain.length();
    s.setSpan(new UnderlineSpan(), start, start + link.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    s.setSpan(new android.text.style.ForegroundColorSpan(COLOUR_ACCENT),
      start, start + link.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    final TextView view = this.text(s, COLOUR_WARN_TEXT, 11.5f, false);
    view.setOnClickListener(v -> {
      // Re-selecting the backend clears the latched angle_failed flag.
      AndroidEnv.setRendererBackend("vulkan");
      this.refresh();
    });
    return view;
  }

  // ---------------------------------------------------------------------
  // Sheet mechanics
  // ---------------------------------------------------------------------

  private LinearLayout sheetShell() {
    final LinearLayout sheet = new LinearLayout(this.activity);
    sheet.setOrientation(LinearLayout.VERTICAL);
    sheet.setBackground(this.topRounded(COLOUR_SHEET, 16, COLOUR_LINE, 1));
    sheet.setPadding(this.dp(20), this.dp(10), this.dp(20), this.dp(18));
    sheet.setVisibility(GONE);
    sheet.setClickable(true);

    final View grab = new View(this.activity);
    grab.setBackground(this.rounded(0xff2a3547, 4, 0, 0));
    final LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(this.dp(36), this.dp(4));
    grabLp.gravity = Gravity.CENTER_HORIZONTAL;
    grabLp.bottomMargin = this.dp(12);
    sheet.addView(grab, grabLp);
    return sheet;
  }

  private GradientDrawable topRounded(final int colour, final int radiusDp, final int strokeColour, final int strokeDp) {
    final GradientDrawable drawable = this.rounded(colour, radiusDp, strokeColour, strokeDp);
    drawable.setCornerRadii(new float[] {
      this.dp(radiusDp), this.dp(radiusDp), this.dp(radiusDp), this.dp(radiusDp), 0, 0, 0, 0
    });
    return drawable;
  }

  private FrameLayout.LayoutParams sheetLp() {
    final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
    // Centered sheet on wide screens; near-full-width on narrow ones —
    // margins clamp so the sheet never renders off-screen at low DPI.
    final int margin = Math.min(this.dp(160), Math.max(this.dp(8),
      (this.getResources().getDisplayMetrics().widthPixels - this.dp(440)) / 2));
    lp.leftMargin = lp.rightMargin = margin;
    return lp;
  }

  private void openSheet(final View sheet) {
    if(this.optionsSheet != sheet && this.optionsSheet != null) {
      this.optionsSheet.setVisibility(GONE);
    }
    if(this.driverSheet != sheet && this.driverSheet != null) {
      this.driverSheet.setVisibility(GONE);
    }
    if(this.setupSheet != sheet && this.setupSheet != null) {
      this.setupSheet.setVisibility(GONE);
    }
    this.dim.setVisibility(VISIBLE);
    sheet.setVisibility(VISIBLE);
    sheet.post(() -> {
      sheet.setTranslationY(sheet.getHeight());
      sheet.animate().translationY(0).setDuration(220).start();
    });
  }

  private void closeSheets() {
    this.dim.setVisibility(GONE);
    if(this.optionsSheet != null) {
      this.optionsSheet.setVisibility(GONE);
    }
    if(this.driverSheet != null) {
      this.driverSheet.setVisibility(GONE);
    }
    if(this.setupSheet != null) {
      this.setupSheet.setVisibility(GONE);
    }
  }

  // ---------------------------------------------------------------------
  // Widget helpers
  // ---------------------------------------------------------------------

  private LinearLayout sheetRow(final boolean card) {
    final LinearLayout row = new LinearLayout(this.activity);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    if(card) {
      row.setBackground(this.rounded(COLOUR_CARD, 10, COLOUR_LINE, 1));
      row.setPadding(this.dp(12), this.dp(9), this.dp(12), this.dp(9));
      final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      lp.bottomMargin = this.dp(7);
      row.setLayoutParams(lp);
    } else {
      row.setPadding(0, 0, 0, this.dp(7));
    }
    return row;
  }

  private TextView tag(final String label) {
    final TextView view = this.text(label, COLOUR_FAINT, 10.5f, false);
    view.setLetterSpacing(0.1f);
    return view;
  }

  private TextView link(final String label) {
    final TextView view = this.text(label, COLOUR_DIM, 11.5f, false);
    view.setPaintFlags(view.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
    return view;
  }

  private Button primaryButton(final String label) {
    final Button button = new Button(this.activity);
    button.setText(label);
    button.setAllCaps(false);
    button.setTextColor(COLOUR_ON_GOLD);
    button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
    button.getPaint().setFakeBoldText(true);
    button.setBackground(new RippleDrawable(ColorStateList.valueOf(COLOUR_RIPPLE),
      this.rounded(COLOUR_GOLD, 26, 0, 0), null));
    button.setPadding(this.dp(20), 0, this.dp(20), 0);
    return button;
  }

  private GradientDrawable radioDrawable(final boolean on) {
    final GradientDrawable d = new GradientDrawable();
    d.setShape(GradientDrawable.OVAL);
    d.setStroke(this.dp(2), on ? COLOUR_GOLD : COLOUR_FAINT);
    if(on) {
      d.setColor(COLOUR_GOLD);
    }
    return d;
  }

  private static String pretty(final String name) {
    if("system".equals(name)) {
      return "system driver";
    }
    String s = name;
    if(s.startsWith("vulkan.")) {
      s = s.substring(7);
    }
    if(s.endsWith(".so")) {
      s = s.substring(0, s.length() - 3);
    }
    return s;
  }

  private void toast(final String msg) {
    Toast.makeText(this.activity, msg, Toast.LENGTH_SHORT).show();
  }

  private View spaced(final View view, final int l, final int t, final int r, final int b) {
    final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.setMargins(this.dp(l), this.dp(t), this.dp(r), this.dp(b));
    view.setLayoutParams(lp);
    return view;
  }

  private TextView text(final CharSequence label, final int colour, final float sp, final boolean bold) {
    final TextView view = new TextView(this.activity);
    view.setText(label);
    view.setTextColor(colour);
    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    if(bold) {
      view.getPaint().setFakeBoldText(true);
    }
    return view;
  }

  private GradientDrawable rounded(final int colour, final int radiusDp, final int strokeColour, final int strokeDp) {
    final GradientDrawable drawable = new GradientDrawable();
    drawable.setColor(colour);
    drawable.setCornerRadius(this.dp(radiusDp));
    if(strokeDp > 0) {
      drawable.setStroke(this.dp(strokeDp), strokeColour);
    }
    return drawable;
  }

  private int dp(final int value) {
    return (int)(value * this.getResources().getDisplayMetrics().density);
  }
}
