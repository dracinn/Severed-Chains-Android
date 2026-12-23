package legend.game.posestudio;

import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Routes contextual help to the Academy and preserves the interim manual fallback. */
final class StudioEditorHelp {
  private final Path saveDir;
  private final Supplier<String> contextTopic;
  private final Consumer<String> say;
  private final Consumer<String> notice;
  private Consumer<String> helpOpener = this::openHelpTopic;
  private Consumer<Path> manualOpener = this::openInSystem;

  StudioEditorHelp(final Path saveDir, final Supplier<String> contextTopic, final Consumer<String> say, final Consumer<String> notice) {
    this.saveDir = saveDir;
    this.contextTopic = contextTopic;
    this.say = say;
    this.notice = notice;
  }

  void show(final String topic) {
    this.helpOpener.accept(topic);
  }

  String helpTopicText(final String id) {
    final StudioHelp.Topic t = StudioHelp.topic(id);
    return t.title() + "\n\n" + t.body();
  }

  /** The configured or discovered user manual, or null. */
  Path manualFile() {
    return StudioHelp.manualPath(this.saveDir);
  }

  void openHelpTopic(final String id) {
    if("live-game".equals(id)) {
      try {
        final Path help = ExperienceMode.prefsPath().toAbsolutePath().getParent().resolve("help");
        this.openInSystem(StudioHelp.prepareLiveContributorLesson(help));
        return;
      } catch(final IOException failure) {
        this.say.accept(failure.getMessage());
      }
    }
    final Path entry = StudioHelp.academyEntry();
    if(!Files.isRegularFile(entry) || !Files.isReadable(entry)) {
      this.openManual(id, "Academy not found or unreadable at " + entry + ". Restore the academy folder from the Studio ZIP.");
      return;
    }
    final java.net.URI uri = StudioHelp.academyUri(entry, id);
    final Thread browser = new Thread(() -> {
      try {
        StudioHelp.openAcademy(entry, uri);
        javafx.application.Platform.runLater(() -> this.say.accept("Opened Academy Help: " + uri));
      } catch(final Exception ex) {
        javafx.application.Platform.runLater(() -> this.openManual(id, "Could not open Academy at " + entry
          + ". Check the default browser or open index.html directly. " + ex.getMessage()));
      }
    }, "open-academy");
    browser.setDaemon(true);
    browser.start();
  }

  private void openManual(final String topicId, final String reason) {
    final Path m = this.manualFile();
    if(m == null) {
      final String message = reason + " The interim manual was not found. Restore docs/USER_MANUAL.md or set HD_POSE_STUDIO_MANUAL to its path.";
      this.say.accept(message);
      this.notice.accept(message + "\n\n" + this.helpTopicText(topicId));
      return;
    }
    final String message = reason + " Opening the interim manual at " + m + ".";
    this.say.accept(message);
    this.notice.accept(message);
    this.manualOpener.accept(m);
  }

  /** The default manual opener: the system's default program for the file (off the UI thread). */
  private void openInSystem(final Path m) {
    final Thread th = new Thread(() -> {
      try {
        java.awt.Desktop.getDesktop().open(m.toFile());
      } catch(final Exception ex) {
        final String windows = System.getenv("SystemRoot");
        if(System.getProperty("os.name").startsWith("Windows") && windows != null) {
          try {
            final Path notepad = Path.of(windows, "System32", "notepad.exe");
            new ProcessBuilder(notepad.toString(), m.toAbsolutePath().toString()).start();
            return;
          } catch(final IOException fallback) {
            ex.addSuppressed(fallback);
          }
        }
        final String message = "Could not open the interim manual. Open " + m + " in a text editor. " + ex.getMessage();
        javafx.application.Platform.runLater(() -> {
          this.say.accept(message);
          this.notice.accept(message);
        });
      }
    }, "open-manual");
    th.setDaemon(true);
    th.start();
  }

  void setHelpOpenerForTest(final java.util.function.Consumer<String> opener) {
    this.helpOpener = opener;
  }

  void setManualOpenerForTest(final java.util.function.Consumer<Path> opener) {
    this.manualOpener = opener;
  }

  MenuButton buildHelpMenuButton() {
    final MenuButton mb = new MenuButton("Help");
    mb.setTooltip(PoseStudioView.tip("Explanations of what each part of the editor does (F1 opens help for where you are working), and the full user manual."));
    mb.getItems().addAll(this.helpMenuItems());
    return mb;
  }

  List<MenuItem> helpMenuItems() {
    final java.util.List<MenuItem> items = new java.util.ArrayList<>();
    final MenuItem ctx = new MenuItem("Help for where I am working  (F1)");
    ctx.setOnAction(e -> this.show(this.contextTopic.get()));
    final MenuItem man = new MenuItem("Open the full user manual");
    man.setOnAction(e -> this.openHelpTopic(null));
    final Menu topics = new Menu("Help topics");
    for(final StudioHelp.Topic t : StudioHelp.topics().values()) {
      final MenuItem mi = new MenuItem(t.title());
      mi.setOnAction(e -> this.show(t.id()));
      topics.getItems().add(mi);
    }
    items.add(ctx);
    items.add(man);
    items.add(topics);
    return items;
  }
}
