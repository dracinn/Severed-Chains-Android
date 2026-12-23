package legend.game.posestudio;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Editor-only window and panel layout preferences, stored separately from character poses and animation projects.
 */
public final class StudioLayoutPrefs {
  public static final int VERSION = 1;

  public double windowWidth = 1440;
  public double windowHeight = 860;
  public boolean maximized = false;
  public double leftDivider = 0.16;
  public double rightDivider = 0.74;
  public double timelineDivider = 0.70;
  public boolean leftCollapsed = false;
  public boolean rightCollapsed = false;
  public boolean timelineCollapsed = false;
  public boolean timelineCollapsedExplicit = false;
  public int selectedTab = 0;
  public String selectedTabId = "";
  /** True until the user drags the timeline divider: the timeline then takes the height its content needs. */
  public boolean timelineAuto = true;
  public boolean blendingExpanded = false;

  public static Path defaultPath() {
    return Path.of(System.getProperty("user.home"), ".hd-pose-studio", "layout.json");
  }

  public static StudioLayoutPrefs defaults() {
    return new StudioLayoutPrefs();
  }

  public static StudioLayoutPrefs load() {
    return load(defaultPath());
  }

  public static StudioLayoutPrefs load(final Path file) {
    final StudioLayoutPrefs p = new StudioLayoutPrefs();
    if(file == null || !Files.exists(file)) {
      return p;
    }
    try {
      final JsonObject o = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
      if(o.has("window_width")) p.windowWidth = clamp(o.get("window_width").getAsDouble(), 820, 3840);
      if(o.has("window_height")) p.windowHeight = clamp(o.get("window_height").getAsDouble(), 560, 2160);
      if(o.has("maximized")) p.maximized = o.get("maximized").getAsBoolean();
      if(o.has("left_divider")) p.leftDivider = clamp(o.get("left_divider").getAsDouble(), 0.08, 0.40);
      if(o.has("right_divider")) p.rightDivider = clamp(o.get("right_divider").getAsDouble(), 0.55, 0.92);
      if(o.has("timeline_divider")) p.timelineDivider = clamp(o.get("timeline_divider").getAsDouble(), 0.35, 0.90);
      if(o.has("left_collapsed")) p.leftCollapsed = o.get("left_collapsed").getAsBoolean();
      if(o.has("right_collapsed")) p.rightCollapsed = o.get("right_collapsed").getAsBoolean();
      if(o.has("timeline_collapsed")) p.timelineCollapsed = o.get("timeline_collapsed").getAsBoolean();
      if(o.has("timeline_collapsed_explicit")) p.timelineCollapsedExplicit = o.get("timeline_collapsed_explicit").getAsBoolean();
      if(o.has("selected_tab")) p.selectedTab = Math.max(0, Math.min(3, o.get("selected_tab").getAsInt()));
      if(o.has("selected_tab_id")) p.selectedTabId = o.get("selected_tab_id").getAsString();
      if(o.has("blending_expanded")) p.blendingExpanded = o.get("blending_expanded").getAsBoolean();
      // A layout saved before this setting existed keeps its divider only if the user had moved it from the old default.
      p.timelineAuto = o.has("timeline_auto") ? o.get("timeline_auto").getAsBoolean() : Math.abs(p.timelineDivider - 0.70) < 0.002;
    } catch(final Exception ignored) {
      return new StudioLayoutPrefs();
    }
    return p;
  }

  public static void save(final StudioLayoutPrefs p) {
    save(p, defaultPath());
  }

  public static void save(final StudioLayoutPrefs p, final Path file) {
    if(p == null || file == null) {
      return;
    }
    try {
      Files.createDirectories(file.getParent());
      final JsonObject o = new JsonObject();
      o.addProperty("version", VERSION);
      o.addProperty("window_width", p.windowWidth);
      o.addProperty("window_height", p.windowHeight);
      o.addProperty("maximized", p.maximized);
      o.addProperty("left_divider", p.leftDivider);
      o.addProperty("right_divider", p.rightDivider);
      o.addProperty("timeline_divider", p.timelineDivider);
      o.addProperty("left_collapsed", p.leftCollapsed);
      o.addProperty("right_collapsed", p.rightCollapsed);
      o.addProperty("timeline_collapsed", p.timelineCollapsed);
      o.addProperty("timeline_collapsed_explicit", p.timelineCollapsedExplicit);
      o.addProperty("selected_tab", p.selectedTab);
      o.addProperty("timeline_auto", p.timelineAuto);
      o.addProperty("blending_expanded", p.blendingExpanded);
      if(p.selectedTabId != null && !p.selectedTabId.isBlank()) {
        o.addProperty("selected_tab_id", p.selectedTabId);
      }
      Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(o), StandardCharsets.UTF_8);
    } catch(final Exception ignored) {
      // layout preferences are non-critical
    }
  }

  private static double clamp(final double v, final double lo, final double hi) {
    return Double.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : lo;
  }
}
