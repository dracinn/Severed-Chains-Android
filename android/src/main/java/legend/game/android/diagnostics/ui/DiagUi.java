package legend.game.android.diagnostics.ui;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shared palette + view builders for the diagnostics screens — the same
 * dark/gold language as LauncherView so the subsystem doesn't look foreign.
 */
final class DiagUi {
  static final int BG = 0xff0b0e14;
  static final int CARD = 0xff141a24;
  static final int SHEET = 0xff10151f;
  static final int LINE = 0xff263043;
  static final int TEXT = 0xffe8ecf2;
  static final int DIM = 0xff9aa7b8;
  static final int FAINT = 0xff5f6c80;
  static final int GOLD = 0xffd8b45a;
  static final int ON_GOLD = 0xff131a24;
  static final int ACCENT = 0xff8ab4ff;
  static final int GREEN = 0xff7bd88f;
  static final int ERR = 0xffff8a80;
  static final int WARN = 0xffffb86b;
  static final int RIPPLE = 0x22ffffff;

  private DiagUi() { }

  static int dp(final View v, final int dp) {
    return (int)(dp * v.getResources().getDisplayMetrics().density);
  }

  static int dp(final Activity a, final int dp) {
    return (int)(dp * a.getResources().getDisplayMetrics().density);
  }

  static GradientDrawable rounded(final int colour, final int radiusDp, final int strokeColour, final int strokeDp, final float density) {
    final GradientDrawable d = new GradientDrawable();
    d.setColor(colour);
    d.setCornerRadius(radiusDp * density);
    if(strokeDp > 0) {
      d.setStroke((int)(strokeDp * density), strokeColour);
    }
    return d;
  }

  static GradientDrawable rounded(final View v, final int colour, final int radiusDp, final int strokeColour, final int strokeDp) {
    return rounded(colour, radiusDp, strokeColour, strokeDp, v.getResources().getDisplayMetrics().density);
  }

  static TextView text(final Activity a, final CharSequence s, final int colour, final float sp, final boolean bold) {
    final TextView t = new TextView(a);
    t.setText(s);
    t.setTextColor(colour);
    t.setTextSize(sp);
    if(bold) {
      t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
    }
    return t;
  }

  static TextView tag(final Activity a, final String s) {
    final TextView t = text(a, s, FAINT, 10.5f, true);
    t.setLetterSpacing(0.12f);
    return t;
  }

  static TextView link(final Activity a, final String s) {
    final TextView t = text(a, s, ACCENT, 12.5f, false);
    t.setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 8));
    final GradientDrawable content = rounded(t, android.graphics.Color.TRANSPARENT, 8, 0, 0);
    t.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE), content, null));
    return t;
  }

  static Button button(final Activity a, final String label, final boolean primary) {
    final Button b = new Button(a);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(13);
    final float d = a.getResources().getDisplayMetrics().density;
    if(primary) {
      b.setTextColor(ON_GOLD);
      b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),
        rounded(GOLD, 10, 0, 0, d), null));
    } else {
      b.setTextColor(TEXT);
      b.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
        rounded(CARD, 10, LINE, 1, d), null));
    }
    return b;
  }

  /** A card container with the standard border/padding. */
  static LinearLayout card(final Activity a) {
    final LinearLayout card = new LinearLayout(a);
    card.setOrientation(LinearLayout.VERTICAL);
    final float d = a.getResources().getDisplayMetrics().density;
    card.setBackground(rounded(CARD, 12, LINE, 1, d));
    card.setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12));
    return card;
  }

  /** A tappable list row: title + optional subtitle + chevron. */
  static LinearLayout row(final Activity a, final String title, final String sub, final boolean chevron) {
    final LinearLayout row = new LinearLayout(a);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(a, 4), dp(a, 10), dp(a, 4), dp(a, 10));
    row.setBackground(new RippleDrawable(ColorStateList.valueOf(RIPPLE),
      new ColorDrawable(android.graphics.Color.TRANSPARENT), null));

    final LinearLayout lines = new LinearLayout(a);
    lines.setOrientation(LinearLayout.VERTICAL);
    row.addView(lines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    lines.addView(text(a, title, TEXT, 13.5f, false));
    if(sub != null && !sub.isEmpty()) {
      lines.addView(text(a, sub, DIM, 11f, false));
    }
    if(chevron) {
      row.addView(text(a, "›", FAINT, 16, false));
    }
    return row;
  }

  /** Standard activity scaffold: dark root + scrollable column. */
  static LinearLayout scaffold(final Activity a, final String title, final String subtitle) {
    final android.widget.ScrollView scroll = new android.widget.ScrollView(a);
    scroll.setFillViewport(true);
    final LinearLayout col = new LinearLayout(a);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setPadding(dp(a, 20), dp(a, 20), dp(a, 20), dp(a, 32));
    scroll.addView(col);

    final TextView t = text(a, title, TEXT, 20, true);
    col.addView(t);
    if(subtitle != null) {
      final TextView s = text(a, subtitle, DIM, 12, false);
      s.setPadding(0, dp(a, 2), 0, dp(a, 14));
      col.addView(s);
    } else {
      col.addView(new View(a), new LinearLayout.LayoutParams(1, dp(a, 14)));
    }

    final LinearLayout root = new LinearLayout(a);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(BG);
    root.addView(scroll, new LinearLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    a.setContentView(root);
    return col;
  }
}
