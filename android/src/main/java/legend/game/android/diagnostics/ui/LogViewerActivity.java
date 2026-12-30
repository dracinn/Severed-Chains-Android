package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import legend.game.android.diagnostics.DiagnosticsAccess;
import legend.game.android.diagnostics.DiagnosticsCategory;
import legend.game.android.diagnostics.DiagnosticsEvent;
import legend.game.android.diagnostics.DiagnosticsManager;
import legend.game.android.diagnostics.storage.DiagnosticsStorage;
import legend.game.android.diagnostics.storage.LogRepository;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Structured log viewer over session .jsonl files. Players get the
 * warnings-and-errors view; developer mode adds the full stream, category
 * filter and regex search. "Follow" tails the live session file.
 */
public class LogViewerActivity extends Activity {
  public static final String EXTRA_SESSION_FILE = "session_file"; // e.g. "session-….jsonl"
  public static final String EXTRA_MIN_SEVERITY = "min_severity";  // e.g. "WARN"

  private static final int PAGE = 300;
  private static final int MAX_LOADED = 3000;
  private static final long FOLLOW_MS = 1_000;

  private final List<DiagnosticsEvent> loaded = new ArrayList<>();
  private final List<DiagnosticsEvent> visible = new ArrayList<>();
  private DiagnosticsStorage.Entry sessionFile;
  private EventAdapter adapter;
  private ListView list;

  private DiagnosticsEvent.Severity minSeverity = DiagnosticsEvent.Severity.WARN;
  private DiagnosticsCategory category; // null = all
  private String query = "";
  private Pattern queryPattern;
  private boolean queryIsRegex;
  private boolean follow;
  private int loadedOffset; // events skipped from file head

  private TextView countLine;
  private TextView followToggle;

  private final Runnable followTick = new Runnable() {
    @Override
    public void run() {
      if(LogViewerActivity.this.follow) {
        LogViewerActivity.this.loadNewTail();
      }
      LogViewerActivity.this.list.postDelayed(this, FOLLOW_MS);
    }
  };

  @Override
  protected void onCreate(final Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    final LinearLayout col = DiagUi.scaffold(this, "Log viewer", null);

    // Resolve which file to show
    final String requested = this.getIntent().getStringExtra(EXTRA_SESSION_FILE);
    if(requested != null) {
      for(final DiagnosticsStorage.Entry e : LogRepository.sessions()) {
        if(e.name.equals(requested)) {
          this.sessionFile = e;
          break;
        }
      }
    }
    if(this.sessionFile == null) {
      this.sessionFile = LogRepository.currentSessionJsonl();
    }
    if(this.sessionFile == null) {
      final List<DiagnosticsStorage.Entry> sessions = LogRepository.sessions();
      if(!sessions.isEmpty()) {
        this.sessionFile = sessions.get(sessions.size() - 1);
      }
    }
    if(this.sessionFile == null) {
      col.addView(DiagUi.text(this, "No session logs found.", DiagUi.DIM, 13, false));
      return;
    }

    final String sevExtra = this.getIntent().getStringExtra(EXTRA_MIN_SEVERITY);
    if(sevExtra != null) {
      try {
        this.minSeverity = DiagnosticsEvent.Severity.valueOf(sevExtra);
      } catch(final IllegalArgumentException ignored) { }
    }
    final boolean dev = DiagnosticsManager.access() == DiagnosticsAccess.DEVELOPER;
    this.follow = requested == null; // tail live only for the implicit current session

    col.addView(DiagUi.text(this, this.sessionFile.name, DiagUi.FAINT, 10.5f, false));

    // --- Filter bar -----------------------------------------------------
    final HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
    chipsScroll.setHorizontalScrollBarEnabled(false);
    final LinearLayout chips = new LinearLayout(this);
    chips.setOrientation(LinearLayout.HORIZONTAL);
    chipsScroll.addView(chips);
    col.addView(chipsScroll);

    for(final DiagnosticsEvent.Severity s : new DiagnosticsEvent.Severity[] {
        DiagnosticsEvent.Severity.WARN, DiagnosticsEvent.Severity.ERROR}) {
      final TextView chip = this.chip(s == DiagnosticsEvent.Severity.WARN ? "Warn+" : "Errors", () -> {
        this.minSeverity = s;
        this.refilter();
      });
      chips.addView(chip);
    }
    if(dev) {
      chips.addView(this.chip("All", () -> {
        this.minSeverity = DiagnosticsEvent.Severity.TRACE;
        this.refilter();
      }));
      chips.addView(this.chip("Fatal/Error only", () -> {
        this.minSeverity = DiagnosticsEvent.Severity.ERROR;
        this.refilter();
      }));
    }

    this.followToggle = this.chip(this.follow ? "Following ▸" : "Follow", () -> {
      this.follow = !this.follow;
      this.followToggle.setText(this.follow ? "Following ▸" : "Follow");
    });
    chips.addView(this.followToggle);

    // --- Dev: category + search -----------------------------------------
    if(dev) {
      final LinearLayout filters = new LinearLayout(this);
      filters.setOrientation(LinearLayout.HORIZONTAL);
      filters.setGravity(Gravity.CENTER_VERTICAL);
      filters.setPadding(0, DiagUi.dp(this, 8), 0, 0);
      col.addView(filters);

      final Spinner catSpinner = new Spinner(this);
      final List<String> cats = new ArrayList<>();
      cats.add("All categories");
      for(final DiagnosticsCategory c : DiagnosticsCategory.values()) {
        cats.add(c.name());
      }
      final ArrayAdapter<String> catAdapter = new ArrayAdapter<>(this,
        android.R.layout.simple_spinner_dropdown_item, cats);
      catSpinner.setAdapter(catAdapter);
      filters.addView(catSpinner, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
      catSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
        @Override public void onItemSelected(final AdapterView<?> p, final View v, final int pos, final long id) {
          LogViewerActivity.this.category = pos == 0 ? null : DiagnosticsCategory.values()[pos - 1];
          LogViewerActivity.this.refilter();
        }
        @Override public void onNothingSelected(final AdapterView<?> p) { }
      });

      final EditText search = new EditText(this);
      search.setHint("search /regex/");
      search.setSingleLine(true);
      search.setTextSize(12);
      search.setTextColor(DiagUi.TEXT);
      search.setHintTextColor(DiagUi.FAINT);
      filters.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
      search.addTextChangedListener(new TextWatcher() {
        @Override public void beforeTextChanged(final CharSequence s, final int a, final int b, final int c) { }
        @Override public void onTextChanged(final CharSequence s, final int a, final int b, final int c) { }
        @Override public void afterTextChanged(final Editable e) {
          LogViewerActivity.this.setQuery(e.toString());
        }
      });
    }

    this.countLine = DiagUi.text(this, "", DiagUi.FAINT, 10.5f, false);
    this.countLine.setPadding(0, DiagUi.dp(this, 6), 0, DiagUi.dp(this, 4));
    col.addView(this.countLine);

    // --- List ------------------------------------------------------------
    this.adapter = new EventAdapter();
    this.list = new ListView(this);
    this.list.setAdapter(this.adapter);
    this.list.setDivider(null);
    this.list.setDividerHeight(0);
    col.addView(this.list, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, DiagUi.dp(this, 420)));

    this.list.setOnItemClickListener((p, v, pos, id) -> this.showDetail(this.visible.get(pos)));
    this.list.setOnItemLongClickListener((p, v, pos, id) -> {
      final DiagnosticsEvent ev = this.visible.get(pos);
      final ClipboardManager cm = (ClipboardManager)this.getSystemService(Context.CLIPBOARD_SERVICE);
      cm.setPrimaryClip(ClipData.newPlainText("log", ev.toJson().toString()));
      Toast.makeText(this, "Event copied", Toast.LENGTH_SHORT).show();
      return true;
    });

    final android.widget.Button more = DiagUi.button(this, "Load earlier entries", false);
    col.addView(more);
    more.setOnClickListener(v -> this.loadEarlier());

    this.loadAll();
    this.list.postDelayed(this.followTick, FOLLOW_MS);
  }

  @Override
  protected void onDestroy() {
    if(this.list != null) {
      this.list.removeCallbacks(this.followTick);
    }
    super.onDestroy();
  }

  // -------------------------------------------------------------------
  // Loading + filtering
  // -------------------------------------------------------------------

  /** First load: the file's tail (bounded), then "Load earlier" pages back. */
  private void loadAll() {
    this.loaded.clear();
    final List<DiagnosticsEvent> tail = LogRepository.tailEvents(this.sessionFile, MAX_LOADED);
    this.loadedOffset = (int)Math.max(0, LogRepository.lineCount(this.sessionFile) - tail.size());
    this.loaded.addAll(tail);
    this.refilter();
  }

  private void loadEarlier() {
    if(this.loadedOffset <= 0) {
      Toast.makeText(this, "Start of log reached", Toast.LENGTH_SHORT).show();
      return;
    }
    final int from = Math.max(0, this.loadedOffset - PAGE);
    final List<DiagnosticsEvent> earlier = LogRepository.readEvents(this.sessionFile, from, this.loadedOffset - from);
    this.loaded.addAll(0, earlier);
    this.loadedOffset = from;
    this.refilter();
  }

  /** Live tail: re-read the file tail if it grew. */
  private void loadNewTail() {
    final long total = LogRepository.lineCount(this.sessionFile);
    final long end = this.loadedOffset + this.loaded.size();
    if(total > end) {
      this.loaded.addAll(LogRepository.readEvents(this.sessionFile, (int)end, (int)(total - end)));
      this.refilter();
      this.list.setSelection(this.adapter.getCount() - 1);
    }
  }

  private void setQuery(final String q) {
    this.query = q;
    this.queryIsRegex = q.length() > 2 && q.startsWith("/") && q.endsWith("/");
    this.queryPattern = null;
    if(this.queryIsRegex) {
      try {
        this.queryPattern = Pattern.compile(q.substring(1, q.length() - 1), Pattern.CASE_INSENSITIVE);
      } catch(final PatternSyntaxException e) {
        this.queryPattern = null;
      }
    }
    this.refilter();
  }

  private void refilter() {
    this.visible.clear();
    for(final DiagnosticsEvent ev : this.loaded) {
      if(!ev.severity.atLeast(this.minSeverity)) {
        continue;
      }
      if(this.category != null && ev.category != this.category) {
        continue;
      }
      if(!this.query.isEmpty()) {
        if(this.queryIsRegex) {
          if(this.queryPattern == null || !this.queryPattern.matcher(ev.message).find()) {
            continue;
          }
        } else if(!ev.message.toLowerCase(Locale.US).contains(this.query.toLowerCase(Locale.US))
          && !ev.source.toLowerCase(Locale.US).contains(this.query.toLowerCase(Locale.US))) {
          continue;
        }
      }
      this.visible.add(ev);
    }
    this.adapter.notifyDataSetChanged();
    this.countLine.setText(this.visible.size() + " of " + this.loaded.size() + " loaded events"
      + (this.loadedOffset > 0 ? " · " + this.loadedOffset + " earlier" : ""));
  }

  private void showDetail(final DiagnosticsEvent ev) {
    final String body = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(ev.timestampMs))
      + "\n" + ev.severity + " · " + ev.category + " · " + ev.source + " · " + ev.thread
      + "\n\n" + ev.message
      + (ev.exception != null ? "\n\n" + ev.exception : "");
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
      .setTitle(ev.severity + " — " + ev.source)
      .setMessage(body)
      .setPositiveButton("Close", null)
      .show();
  }

  private TextView chip(final String label, final Runnable action) {
    final TextView chip = DiagUi.link(this, label);
    chip.setOnClickListener(v -> action.run());
    return chip;
  }

  // -------------------------------------------------------------------

  private final class EventAdapter extends BaseAdapter {
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    @Override public int getCount() {
      return LogViewerActivity.this.visible.size();
    }
    @Override public Object getItem(final int pos) {
      return LogViewerActivity.this.visible.get(pos);
    }
    @Override public long getItemId(final int pos) {
      return pos;
    }

    @Override
    public View getView(final int pos, final View convert, final ViewGroup parent) {
      final LinearLayout row;
      TextView line1, line2;
      if(convert instanceof LinearLayout && convert.getTag() != null) {
        row = (LinearLayout)convert;
        final TextView[] views = (TextView[])convert.getTag();
        line1 = views[0];
        line2 = views[1];
      } else {
        row = new LinearLayout(LogViewerActivity.this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(DiagUi.dp(LogViewerActivity.this, 10), DiagUi.dp(LogViewerActivity.this, 6),
          DiagUi.dp(LogViewerActivity.this, 10), DiagUi.dp(LogViewerActivity.this, 6));
        line1 = new TextView(LogViewerActivity.this);
        line1.setTextSize(11.5f);
        line1.setSingleLine(true);
        line1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        line2 = new TextView(LogViewerActivity.this);
        line2.setTextSize(10f);
        line2.setSingleLine(true);
        line2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        line2.setTextColor(DiagUi.FAINT);
        row.addView(line1);
        row.addView(line2);
        row.setTag(new TextView[] {line1, line2});
      }

      final DiagnosticsEvent ev = LogViewerActivity.this.visible.get(pos);
      line1.setText(this.fmt.format(new Date(ev.timestampMs)) + "  " + ev.message);
      line1.setTextColor(switch(ev.severity) {
        case FATAL, ERROR -> DiagUi.ERR;
        case WARN -> DiagUi.WARN;
        case DEBUG, TRACE -> DiagUi.FAINT;
        default -> DiagUi.TEXT;
      });
      line2.setText(ev.severity + " · " + ev.category + " · " + ev.source);
      return row;
    }
  }
}
