package legend.game.android;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Pre-launch screen — minimal single-tap design: title, Launch, a one-line
 * status of the effective renderer/driver, and two quiet links ("Graphics
 * options" opens a bottom sheet with the renderer segmented control and
 * the Vulkan-driver row; that row opens a second sheet listing drivers).
 * Choices land in the same prefs the Options screen writes; they apply to
 * the boot that follows Launch. When the last Vulkan boot died mid-init a
 * recovery banner explains the GLES fallback and offers "Try Vulkan again".
 */
public final class LauncherView extends FrameLayout {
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
  private static final int COLOUR_WARN = 0xffffb86b;
  private static final int COLOUR_WARN_BG = 0xff241d12;
  private static final int COLOUR_WARN_LINE = 0xff4a3a2e;
  private static final int COLOUR_WARN_TEXT = 0xffd8c9a8;
  private static final int COLOUR_DIMMER = 0x8c04060a;
  private static final int COLOUR_RIPPLE = 0x22ffffff;

  private final Activity activity;
  private final Runnable onLaunch;

  private final View dim;
  private View optionsSheet;
  private View driverSheet;
  private final LinearLayout banner;
  private final TextView statusLine;
  private TextView driverValue;
  private TextView[] segButtons;
  private LinearLayout driverRows;
  private final String[] segValues = {"auto", "vulkan", "gles"};

  public LauncherView(final Activity activity, final Runnable onLaunch) {
    super(activity);
    this.activity = activity;
    this.onLaunch = onLaunch;
    this.setBackgroundColor(COLOUR_BG);

    // Refresh the driver pool before listing: bundled assets + user
    // drop-ins from Documents/Severed Chains/drivers/.
    TurnipLibs.sync();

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
      this.dp(460), ViewGroup.LayoutParams.WRAP_CONTENT);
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
      this.dp(340), ViewGroup.LayoutParams.WRAP_CONTENT);
    logoLp.bottomMargin = this.dp(18);
    col.addView(logo, logoLp);

    final Button launch = this.primaryButton("Launch");
    final LinearLayout.LayoutParams launchLp = new LinearLayout.LayoutParams(this.dp(280), this.dp(52));
    launchLp.bottomMargin = this.dp(14);
    col.addView(launch, launchLp);
    launch.setOnClickListener(v -> this.onLaunch.run());

    this.statusLine = this.text("", COLOUR_DIM, 12, false);
    this.statusLine.setGravity(Gravity.CENTER);
    col.addView(this.spaced(this.statusLine, 0, 0, 0, 18));

    final LinearLayout links = new LinearLayout(activity);
    links.setGravity(Gravity.CENTER);
    col.addView(links);
    final TextView options = this.link("Graphics options");
    options.setOnClickListener(v -> this.openSheet(this.optionsSheet));
    links.addView(options);
    final TextView spacer = this.text("", 0, 11, false);
    links.addView(spacer, new LinearLayout.LayoutParams(this.dp(18), 1));
    final TextView dontShow = this.link("Don't show again");
    dontShow.setOnClickListener(v -> {
      AndroidEnv.setSkipLauncher(true);
      Toast.makeText(this.activity,
        "Won't show next time — changing renderer in Options brings it back",
        Toast.LENGTH_LONG).show();
    });
    links.addView(dontShow);

    // --- Footer ------------------------------------------------------------
    final LinearLayout footer = new LinearLayout(activity);
    footer.setPadding(this.dp(20), 0, this.dp(20), this.dp(14));
    final FrameLayout.LayoutParams footerLp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
    this.addView(footer, footerLp);
    final TextView version = this.text("v" + GameLog.appVersion() + " · logs in Documents/Severed Chains/logs", COLOUR_FAINT, 10, false);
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
  }

  // ---------------------------------------------------------------------
  // Sheets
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
    this.statusLine.setText(status);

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

  private FrameLayout.LayoutParams sheetLp() {
    final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
    lp.leftMargin = lp.rightMargin = this.dp(160);   // centered sheet on landscape
    return lp;
  }

  private void openSheet(final View sheet) {
    if(this.optionsSheet != sheet) {
      this.optionsSheet.setVisibility(GONE);
    }
    if(this.driverSheet != sheet) {
      this.driverSheet.setVisibility(GONE);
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
    this.optionsSheet.setVisibility(GONE);
    this.driverSheet.setVisibility(GONE);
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

  private GradientDrawable topRounded(final int colour, final int radiusDp, final int strokeColour, final int strokeDp) {
    final GradientDrawable drawable = this.rounded(colour, radiusDp, strokeColour, strokeDp);
    drawable.setCornerRadii(new float[] {
      this.dp(radiusDp), this.dp(radiusDp), this.dp(radiusDp), this.dp(radiusDp), 0, 0, 0, 0});
    return drawable;
  }

  private RippleDrawable ripple(final GradientDrawable content) {
    return new RippleDrawable(ColorStateList.valueOf(COLOUR_RIPPLE), content, null);
  }

  private Button primaryButton(final String label) {
    final Button button = new Button(this.activity);
    button.setText(label);
    button.setAllCaps(false);
    button.setTextColor(COLOUR_ON_GOLD);
    button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
    button.getPaint().setFakeBoldText(true);
    button.setBackground(this.ripple(this.rounded(COLOUR_GOLD, 12, 0, 0)));
    return button;
  }

  private int dp(final int value) {
    return (int)(value * this.getResources().getDisplayMetrics().density);
  }
}
