package legend.game.posestudio;

import legend.game.posestudio.CoverageStore.Context;
import legend.game.posestudio.CoverageStore.Data;
import legend.game.posestudio.CoverageStore.Decision;
import legend.game.posestudio.CoverageStore.Fact;
import legend.game.posestudio.CoverageStore.Review;
import legend.game.posestudio.CoverageStore.Scope;
import legend.game.posestudio.CoverageStore.Status;
import legend.game.posestudio.CoverageStore.Target;
import legend.game.posestudio.ExplorerIndex.Entry;
import legend.game.posestudio.ExplorerIndex.Kind;
import legend.game.posestudio.ExplorerIndex.Label;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;

/** Joins evidence to discovery for display. Claims never propagate between variants, actors or scopes. */
final class CoverageModel {
  record Row(Target target, Entry entry, Set<Status> statuses, List<Fact> facts,
             List<Review> reviews, String version, List<String> issues, String gap) {
    @Override
    public String toString() {
      return this.target.title() + (this.target.disc() > 0 ? " · disc " + this.target.disc() : "")
        + (this.target.cut() >= 0 ? " · cut " + this.target.cut() : "")
        + (this.target.scene().isBlank() ? "" : " · scene " + this.target.scene())
        + (this.target.actor().isBlank() ? "" : " · actor/model " + this.target.actor())
        + " · " + (this.gap.isBlank() ? this.statuses.stream().map(Status::toString)
        .filter(s -> !s.equals(Status.DISCOVERED.label) && !s.equals(Status.SOURCE.label)).findFirst().orElse("Discovered") : this.gap);
    }
  }

  record Filter(String character, String domain, int disc, int cut, String scene, Status status) {
    boolean matches(final Row row) {
      final Target t = row.target();
      return (this.character.isBlank() || this.character.equalsIgnoreCase(t.character()))
        && (this.domain.isBlank() || this.domain.equalsIgnoreCase(t.domain()))
        && (this.disc == 0 || this.disc == t.disc()) && (this.cut < 0 || this.cut == t.cut())
        && (this.scene.isBlank() || this.scene.equalsIgnoreCase(t.scene()))
        && (this.status == null || row.statuses().contains(this.status));
    }
  }

  record Counts(long cutReferences, long actorReferences, long variants, long animations,
                long appearances, long observed, long hdDrawn, long approvedAppearances,
                long hiddenOnly, long unavailable, long blocked, long unverified, long corrections) {
    @Override
    public String toString() {
      return this.cutReferences + " cut references · " + this.actorReferences + " static actor references · "
        + this.variants + " model variants · " + this.animations + " animation entries\n"
        + this.appearances + " appearance records · " + this.observed + " observed · "
        + this.hdDrawn + " HD draws verified · " + this.approvedAppearances + " with a recorded visual approval · "
        + this.hiddenOnly + " hidden-only\n"
        + this.unavailable + " unavailable · " + this.blocked + " blocked · " + this.unverified + " unverified · "
        + this.corrections + " with compatible corrections";
    }
  }

  private CoverageModel() { }

  static List<Row> reconcile(final ExplorerIndex index, final Data data) throws IOException {
    final var entries = new TreeMap<String, Target>();
    final var facts = new TreeMap<String, List<Fact>>();
    final var reviews = new TreeMap<String, List<Review>>();
    final var versions = new TreeMap<String, String>();
    for(final Entry e : index.entries) {
      if(covered(e)) {
        entries.put(e.id(), target(e));
      }
    }
    for(final Fact f : data.facts()) {
      entries.putIfAbsent(f.target().id(), f.target());
      facts.computeIfAbsent(f.target().id(), key -> new ArrayList<>()).add(f);
    }
    for(final Review r : data.reviews()) {
      entries.putIfAbsent(r.target().id(), r.target());
      reviews.computeIfAbsent(r.target().id(), key -> new ArrayList<>()).add(r);
    }
    final var rows = new ArrayList<Row>();
    for(final Target t : entries.values()) {
      final Entry link = index.get(t.entryId());
      final Entry e = compatible(t, link) ? link : null;
      final List<Fact> evidence = List.copyOf(facts.getOrDefault(t.id(), List.of()));
      final List<Review> history = List.copyOf(reviews.getOrDefault(t.id(), List.of()));
      final List<String> issues = new ArrayList<>();
      final var statuses = EnumSet.noneOf(Status.class);
      if(e != null && e.id().equals(t.id())) {
        statuses.add(Status.DISCOVERED);
        if(e.has(Label.MISSING)) {
          statuses.add(Status.UNAVAILABLE);
        }
        if(e.has(Label.SOURCE) && e.kind() != Kind.BATTLE_ANIM) {
          statuses.add(Status.SOURCE);
        }
        if(!reviewRig(e).isBlank() && e.has(Label.SUPPORTED)) {
          statuses.add(Status.HD_ASSET);
        }
      }
      if(!t.entryId().isBlank() && e == null) {
        issues.add("The original Explorer link is missing or the native model changed. Evidence applies to the recorded identity.");
      }
      for(final Fact f : evidence) {
        if(f.target().equals(t) || compatible(f.target(), e) && sameScope(f.target(), t)) {
          statuses.addAll(f.statuses());
        } else {
          issues.add("Evidence " + f.id() + " refers to a different identity or scope.");
        }
      }
      String current = "";
      if(!history.isEmpty()) {
        if(e != null) {
          if(!versions.containsKey(e.id())) {
            versions.put(e.id(), version(e));
          }
          current = versions.get(e.id());
        }
        final Review latest = history.getLast();
        if(current.isBlank() || !current.equals(latest.version())) {
          issues.add("The latest decision is historical. The current asset version needs review.");
        } else {
          switch(latest.decision()) {
            case APPROVED -> statuses.add(Status.APPROVED);
            case DEFERRED -> statuses.add(Status.DEFERRED);
            case DEFECT -> statuses.add(Status.DEFECT);
            case WITHDRAWN -> statuses.add(Status.WITHDRAWN);
          }
        }
      }
      if(statuses.contains(Status.SOURCE) && statuses.contains(Status.UNAVAILABLE)) {
        issues.add("Source availability conflicts. Inspect both claims and dates.");
      }
      if(statuses.contains(Status.HIDDEN) && statuses.contains(Status.HD_DRAW)) {
        issues.add("Hidden and drawn claims overlap. Their evidence may cover different visits.");
      }
      if(statuses.contains(Status.APPROVED) && statuses.contains(Status.DEFECT)) {
        issues.add("Both approval and a defect are recorded. Inspect their versions and scopes.");
      }
      if(!statuses.contains(Status.HD_DRAW) && !statuses.contains(Status.APPROVED)) {
        statuses.add(Status.UNVERIFIED);
      }
      rows.add(new Row(t, e, java.util.Collections.unmodifiableSet(statuses), evidence, history, current,
        List.copyOf(issues), gap(t, statuses)));
    }
    return List.copyOf(rows);
  }

  private static boolean covered(final Entry e) {
    return switch(e.kind()) {
      case FIELD_CUT, FIELD_ACTOR, FIELD_MODEL, BATTLE_MODEL, BATTLE_ANIM, BATTLE_CLIP, ENEMY, IMPORTED, PACKAGE -> true;
      default -> false;
    };
  }

  static Target target(final Entry e) {
    final Scope scope = switch(e.kind()) {
      case FIELD_CUT -> Scope.SCENE;
      case FIELD_ACTOR, BATTLE_ANIM, ENEMY -> Scope.INVENTORY;
      case BATTLE_CLIP -> Scope.ANIMATION;
      default -> Scope.ASSET;
    };
    final Context context = e.kind() == Kind.PACKAGE ? Context.TEMPORARY_PACKAGE : Context.DISCOVERY;
    return new Target(e.id(), e.id(), e.title(), e.character(), e.domain(), e.disc(), e.cut(), "",
      e.attr("model_index"), model(e), first(e.attr("clip_sha256"), e.attr("drgn0_file")),
      first(e.attr("package_id"), e.attr("rigSpec")), scope, context);
  }

  private static boolean compatible(final Target target, final Entry entry) {
    return entry != null && target.domain().equals(entry.domain())
      && (target.model().isBlank() || target.model().equals(model(entry)))
      && (target.disc() == 0 || target.disc() == entry.disc())
      && (target.cut() < 0 || target.cut() == entry.cut());
  }

  private static boolean sameScope(final Target a, final Target b) {
    return a.scope() == b.scope() && a.context() == b.context() && a.scene().equals(b.scene())
      && a.actor().equals(b.actor()) && a.animation().equals(b.animation()) && a.asset().equals(b.asset());
  }

  private static String model(final Entry e) {
    return first(e.attr("native_sha256"), e.attr("native_model_sha256"));
  }

  private static String first(final String a, final String b) {
    return a.isBlank() ? b : a;
  }

  private static String gap(final Target t, final Set<Status> s) {
    if(s.contains(Status.DEFECT)) {
      return "Needs correction";
    }
    if(s.contains(Status.BLOCKED) || s.contains(Status.UNAVAILABLE)) {
      return "Blocked or unavailable";
    }
    if(s.contains(Status.INTEGRATED) && !s.contains(Status.HD_DRAW)) {
      return "Integrated; HD drawing unverified";
    }
    if(s.contains(Status.HD_DRAW) && !s.contains(Status.APPROVED)) {
      return "HD draw verified; visual review open";
    }
    if(t.scope() == Scope.ANIMATION && s.contains(Status.DISCOVERED) && !s.contains(Status.CORRECTION)) {
      return "Compatible correction unconfirmed";
    }
    return "";
  }

  static int priority(final Row row) {
    return switch(row.gap()) {
      case "Needs correction" -> 0;
      case "Blocked or unavailable" -> 1;
      case "Integrated; HD drawing unverified" -> 2;
      case "HD draw verified; visual review open" -> 3;
      default -> 4;
    };
  }

  static Counts count(final List<Row> rows) {
    final List<Row> appearances = rows.stream().filter(r -> r.target().scope() == Scope.APPEARANCE).toList();
    return new Counts(rows.stream().filter(r -> r.entry() != null && r.entry().id().equals(r.target().id())
      && List.of(Kind.FIELD_CUT, Kind.FIELD_ACTOR).contains(r.entry().kind()))
      .map(r -> r.target().disc() + ":" + r.target().cut()).distinct().count(),
      rows.stream().filter(r -> r.entry() != null && r.entry().kind() == Kind.FIELD_ACTOR && r.entry().id().equals(r.target().id())).count(),
      rows.stream().filter(r -> r.entry() != null && r.entry().id().equals(r.target().id()))
        .filter(r -> r.entry().kind() == Kind.FIELD_MODEL || r.entry().kind() == Kind.BATTLE_MODEL
          || r.entry().kind() == Kind.FIELD_ACTOR && !r.target().model().isBlank())
        .map(r -> r.target().domain().equals("field") ? "field:" + r.target().model() : r.entry().id()).distinct().count(),
      rows.stream().filter(r -> r.target().scope() == Scope.ANIMATION || r.entry() != null && r.entry().kind() == Kind.BATTLE_ANIM).count(),
      appearances.size(), count(appearances, Status.OBSERVED), count(appearances, Status.HD_DRAW), count(appearances, Status.APPROVED),
      rows.stream().filter(r -> r.statuses().contains(Status.HIDDEN) && !r.statuses().contains(Status.HD_DRAW)).count(),
      count(rows, Status.UNAVAILABLE), count(rows, Status.BLOCKED), count(rows, Status.UNVERIFIED), count(rows, Status.CORRECTION));
  }

  private static long count(final List<Row> rows, final Status status) {
    return rows.stream().filter(r -> r.statuses().contains(status)).count();
  }

  static boolean eligible(final Row row) {
    final Entry e = row.entry();
    if(e == null || reviewRig(e).isBlank()) {
      return false;
    }
    return switch(row.target().scope()) {
      case ASSET -> row.target().id().equals(e.id()) && List.of(Kind.FIELD_MODEL, Kind.BATTLE_MODEL, Kind.IMPORTED).contains(e.kind());
      case ANIMATION -> e.kind() == Kind.BATTLE_CLIP;
      case APPEARANCE -> row.statuses().contains(Status.HD_DRAW) && e.kind() == Kind.FIELD_ACTOR;
      default -> false;
    };
  }

  static String reviewRestriction(final Row row) {
    if(eligible(row)) {
      return "A new review applies to the linked local editor payload and this scope.";
    }
    return switch(row.target().context()) {
      case LIVE_UNKNOWN -> "Review unavailable. The battle callback does not identify a reviewable payload or confirm render completion.";
      case TEMPORARY_PACKAGE -> "Review unavailable. This recorded development package does not have a reviewable local editor link.";
      default -> switch(row.target().scope()) {
        case SCENE, INVENTORY -> "Review unavailable for a static reference. Select a specific asset or supported animation.";
        case APPEARANCE -> "Review unavailable. This appearance needs verified drawing and an exact linked field actor.";
        default -> "Review unavailable. This record lacks a supported local editor payload for its scope.";
      };
    };
  }

  static String requireReviewVersion(final Row row, final String confirmedVersion) throws IOException {
    if(!eligible(row)) {
      throw new IOException(reviewRestriction(row));
    }
    final String actual = version(row.entry());
    if(actual.isBlank()) {
      throw new IOException("The linked editor payload is missing. Refresh the index before reviewing.");
    }
    if(confirmedVersion != null && !confirmedVersion.equals(actual)) {
      throw new IOException("The local payload changed during review. Reopen the record and review the current version.");
    }
    return actual;
  }

  /** Fingerprint the actual local editor payload, not just its filename or modification time. */
  static String version(final Entry e) throws IOException {
    final String rigDir = reviewRig(e);
    if(rigDir.isBlank()) {
      return "";
    }
    final List<Path> files = new ArrayList<>();
    for(final String dir : List.of(rigDir, e.attr("weaponDir"))) {
      if(!dir.isBlank()) {
        try(var children = Files.list(Path.of(dir))) {
          files.addAll(children.filter(Files::isRegularFile).sorted().toList());
        } catch(final java.nio.file.NoSuchFileException ex) {
          return "";
        }
      }
    }
    if(!e.attr("clipFile").isBlank()) {
      files.add(Path.of(e.attr("clipFile")));
    }
    if(e.kind() == Kind.IMPORTED) {
      final Path intake = Path.of(e.attr("intakeDir"));
      files.add(intake.resolve("import.json"));
      if(Files.isRegularFile(intake.resolve("profile.json"))) {
        files.add(intake.resolve("profile.json"));
      }
    }
    if(!Files.isRegularFile(Path.of(rigDir).resolve("bind.json"))) {
      return "";
    }
    final var digest = CoverageStore.digest();
    for(final Path file : files) {
      digest.update(file.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
      digest.update((byte)0);
      final var content = CoverageStore.digest();
      try(var stream = new java.security.DigestInputStream(Files.newInputStream(file), content)) {
        stream.transferTo(java.io.OutputStream.nullOutputStream());
      } catch(final java.nio.file.NoSuchFileException ex) {
        return "";
      }
      digest.update(content.digest());
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  private static String reviewRig(final Entry e) {
    if(e.kind() == Kind.IMPORTED && e.has(Label.SUPPORTED) && !e.attr("intakeDir").isBlank()) {
      return Path.of(e.attr("intakeDir")).resolve("calibrated/battle/rig").toString();
    }
    return e.attr("rigDir");
  }

  static Fact live(final LiveSnapshot snapshot, final String actor, final Instant recorded) throws IOException {
    if(snapshot == null || !"battle".equalsIgnoreCase(snapshot.domain()) || snapshot.sessionId().isBlank()
      || System.nanoTime() - snapshot.receivedNanos() > java.util.concurrent.TimeUnit.SECONDS.toNanos(10)) {
      throw new IOException("Refresh from the game to get a current battle snapshot.");
    }
    final LiveSnapshot.Instance i = snapshot.find(actor);
    if(i == null || i.id().isBlank()) {
      throw new IOException("This actor is no longer in the latest snapshot.");
    }
    final boolean drawSignal = i.drawSerial() > 0 && i.ageMs() >= 0
      && i.ageMs() + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - snapshot.receivedNanos()) <= ExplorerLive.DRAWN_NOW_MS;
    final String animation = i.clipFingerprint().isBlank()
      ? i.engineAnimIndex() < 0 ? "" : "engine slot " + i.engineAnimIndex() : i.clipFingerprint();
    final String id = "live:" + CoverageStore.hash(String.join("|", snapshot.sessionId(), i.id(), snapshot.sceneText(), i.nativeFingerprint(), animation));
    final Target target = new Target(id, "", i.character() + " — " + snapshot.sceneText(),
      i.character().toLowerCase(Locale.ROOT), "battle", 0, -1, snapshot.sceneText(), i.id(),
      i.nativeFingerprint(), animation, "", Scope.APPEARANCE, Context.LIVE_UNKNOWN);
    return new Fact(id + (drawSignal ? ":hd-signal" : ":observed"), target, List.of(Status.OBSERVED),
      "Read-only development bridge, session " + snapshot.sessionId(), snapshot.engineId(),
      recorded.toString(), "First recorded sample in this bucket. HD draw serial " + i.drawSerial()
      + ", snapshot draw age " + i.ageMs() + " ms. "
      + (drawSignal ? "Recent HD draw callback before renderer submission. " : "No recent HD draw callback. ")
      + "Render completion, package and production identity are unknown.");
  }

}
