package app.fivemore.alarm;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.icu.text.MeasureFormat;
import android.icu.util.Measure;
import android.icu.util.MeasureUnit;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.AttributedCharacterIterator;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Locale;

/** Shared visual language and controls for the three alarm surfaces. */
final class Theme {
  static final int NAVY = 0xff17243c;
  static final int PEACH = 0xffffb47f;
  static final int WHITE = 0xfffffaf5;

  final Context context;
  final boolean dark;
  final int pageBg, cardBg, ink, muted, accent, tint, divider, blue, plum, green, red;
  final Locale locale;
  private final MeasureFormat units;

  Theme(Context context) {
    this.context = context;
    dark = context.getResources().getConfiguration().isNightModeActive();
    pageBg = dark ? 0xff0e131f : 0xfff6f5f2;
    cardBg = dark ? 0xff1b2332 : Color.WHITE;
    ink = dark ? 0xfff6f5fc : NAVY;
    muted = dark ? 0xffb1bdce : 0xff596477;
    accent = dark ? PEACH : 0xffab431b;
    tint = dark ? 0xff50322b : 0xffffe6d4;
    blue = dark ? 0xff9cc6ff : 0xff235f9d;
    plum = dark ? 0xffc4b2ff : 0xff6946a0;
    green = dark ? 0xff80dbc4 : 0xff147362;
    red = dark ? 0xffffa5a1 : 0xffb52c36;
    divider = dark ? 0xff343d4c : 0xffe5e6ea;
    locale = context.getResources().getConfiguration().getLocales().get(0);
    units = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT);
  }

  String text(int id, Object... args) {
    return context.getString(id, args);
  }

  int dp(int n) {
    return Math.round(n * context.getResources().getDisplayMetrics().density);
  }

  String minutes(long n) {
    return units.formatMeasures(new Measure(n, MeasureUnit.MINUTE));
  }

  String duration(long minutes) {
    return minutes < 60
        ? minutes(minutes)
        : units.formatMeasures(
            new Measure(minutes / 60, MeasureUnit.HOUR),
            new Measure(minutes % 60, MeasureUnit.MINUTE));
  }

  String day(LocalDate date) {
    ZoneId zone = ZoneId.systemDefault();
    String skeleton = date.getYear() == LocalDate.now().getYear() ? "MMMEd" : "yMMMEd";
    return android.icu.text.DateFormat.getInstanceForSkeleton(skeleton, locale)
        .format(Date.from(date.atStartOfDay(zone).toInstant()));
  }

  // Format the entered wall clock without silently shifting a nonexistent DST time.
  String time(LocalDateTime value) {
    java.text.DateFormat fmt = DateFormat.getTimeFormat(context);
    fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
    return fmt.format(Date.from(value.toInstant(ZoneOffset.UTC)));
  }

  /** Keep the system clock convention and shrink just its AM/PM marker, wherever it occurs. */
  CharSequence largeTime(Instant when) {
    java.text.DateFormat fmt = DateFormat.getTimeFormat(context);
    Date date = Date.from(when);
    SpannableString result = new SpannableString(fmt.format(date));
    AttributedCharacterIterator it = fmt.formatToCharacterIterator(date);
    for (int i = it.getBeginIndex(); i < it.getEndIndex(); i = it.getRunLimit()) {
      it.setIndex(i);
      if (it.getAttribute(java.text.DateFormat.Field.AM_PM) != null) {
        result.setSpan(
            new RelativeSizeSpan(0.41f), i, it.getRunLimit(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      }
    }
    return result;
  }

  GradientDrawable rounded(int fill, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(dp(radius));
    return d;
  }

  RippleDrawable ripple(int fill, int radius) {
    return new RippleDrawable(
        ColorStateList.valueOf(dark ? 0x35ffffff : 0x2209152b),
        rounded(fill, radius),
        rounded(Color.WHITE, radius));
  }

  Drawable icon(int id, int size, int color) {
    Drawable d = context.getDrawable(id).mutate();
    d.setBounds(0, 0, dp(size), dp(size));
    d.setTint(color);
    return d;
  }

  LinearLayout column() {
    LinearLayout box = new LinearLayout(context);
    box.setOrientation(LinearLayout.VERTICAL);
    return box;
  }

  LinearLayout line() {
    LinearLayout row = new LinearLayout(context);
    row.setGravity(Gravity.CENTER_VERTICAL);
    return row;
  }

  void add(LinearLayout parent, View child, int top) {
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
    params.topMargin = dp(top);
    parent.addView(child, params);
  }

  LinearLayout.LayoutParams flexible() {
    return new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
  }

  TextView label(CharSequence title, int size, int weight, int color) {
    TextView t = new TextView(context);
    t.setText(title);
    t.setTextSize(size);
    t.setTextColor(color);
    t.setTypeface(Typeface.create(Typeface.DEFAULT, weight, false));
    t.setIncludeFontPadding(false);
    t.setLetterSpacing(size >= 28 ? -0.04f : -0.012f);
    return t;
  }

  TextView clock(LinearLayout parent, int size, int color) {
    TextView clock = label("", size, 500, color);
    clock.setLetterSpacing(-0.055f);
    clock.setFontFeatureSettings("tnum");
    clock.setMaxLines(1);
    clock.setAutoSizeTextTypeUniformWithConfiguration(22, size, 1, TypedValue.COMPLEX_UNIT_DIP);
    add(parent, clock, 2);
    return clock;
  }

  LinearLayout page(int title) {
    LinearLayout root = column();
    LinearLayout bar = line();
    bar.setPadding(dp(3), dp(12), dp(3), dp(17));
    TextView heading = label(text(title), 36, 750, ink);
    heading.setAccessibilityHeading(true);
    bar.addView(heading, flexible());
    TextView mark = label(text(R.string.wordmark), 23, 800, accent);
    mark.setLetterSpacing(-0.065f);
    bar.addView(mark);
    add(root, bar, 0);
    return root;
  }

  TextView note(LinearLayout parent, CharSequence text, int gap) {
    TextView v = label(text, 14, 400, muted);
    v.setLineSpacing(dp(2), 1);
    v.setPadding(dp(6), 0, dp(6), 0);
    add(parent, v, gap);
    return v;
  }

  LinearLayout group(LinearLayout parent, int gap) {
    LinearLayout box = column();
    box.setBackground(rounded(cardBg, 23));
    box.setClipToOutline(true);
    add(parent, box, gap);
    return box;
  }

  LinearLayout section(LinearLayout parent, int title) {
    TextView v = label(text(title), 17, 650, ink);
    v.setAccessibilityHeading(true);
    v.setPaddingRelative(dp(5), 0, 0, 0);
    add(parent, v, 22);
    return group(parent, 10);
  }

  Button button(LinearLayout parent, int label, boolean primary, Runnable action) {
    Button b = new Button(context, null, 0);
    b.setAllCaps(false);
    b.setText(label);
    b.setTextSize(17);
    b.setTypeface(Typeface.create(Typeface.DEFAULT, 650, false));
    b.setLetterSpacing(-0.012f);
    b.setTextColor(primary ? (dark ? NAVY : Color.WHITE) : accent);
    b.setBackground(ripple(primary ? (dark ? PEACH : NAVY) : tint, 40));
    b.setMinHeight(dp(primary ? 56 : 50));
    b.setPadding(dp(16), dp(10), dp(16), dp(10));
    b.setGravity(Gravity.CENTER);
    b.setOnClickListener(v -> action.run());
    add(parent, b, 14);
    return b;
  }

  EditText input(int id, int type, int hint) {
    EditText field = new EditText(context);
    field.setId(id);
    field.setInputType(type);
    field.setTextColor(ink);
    field.setHintTextColor(muted);
    if (hint != 0) field.setHint(hint);
    field.setTextSize(16);
    field.setSingleLine(true);
    GradientDrawable fill = rounded(cardBg, 14);
    fill.setStroke(
        Math.max(1, dp(1)),
        new ColorStateList(
            new int[][] {{android.R.attr.state_focused}, {}}, new int[] {accent, divider}));
    field.setBackground(fill);
    field.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
    // setSingleLine resets TextView's minimum to one line. Apply the touch target last.
    field.setMinHeight(dp(50));
    field.setMinimumHeight(dp(50));
    return field;
  }

  EditText minuteField(LinearLayout parent, int id, int title, String initial) {
    LinearLayout row = line();
    add(parent, row, 10);
    TextView name = label(text(title), 16, 500, ink);
    name.setLabelFor(id);
    row.addView(name, flexible());
    EditText input = input(id, android.text.InputType.TYPE_CLASS_NUMBER, 0);
    input.setSelectAllOnFocus(true);
    input.setGravity(Gravity.CENTER);
    input.setText(initial);
    input.setMinEms(3);
    input.setMaxEms(5);
    row.addView(input, WRAP_CONTENT, WRAP_CONTENT);
    return input;
  }

  /** A single accessible control per inset-list row, including its current value. */
  final class Row extends LinearLayout {
    private final TextView title, detail;
    private final ImageView accessory;

    Row(LinearLayout parent, int symbol, int color, int label, boolean stacked, Runnable action) {
      super(Theme.this.context);
      if (parent.getChildCount() > 0) {
        View rule = new View(context);
        rule.setBackgroundColor(divider);
        LayoutParams p = new LayoutParams(MATCH_PARENT, Math.max(1, dp(1) / 2));
        p.setMarginStart(dp(61));
        parent.addView(rule, p);
      }
      setGravity(Gravity.CENTER_VERTICAL);
      setPaddingRelative(dp(15), dp(10), dp(13), dp(10));
      setMinimumHeight(dp(stacked ? 68 : 58));
      setBackground(ripple(Color.TRANSPARENT, 0));
      setFocusable(true);
      setScreenReaderFocusable(true);
      setOnClickListener(v -> action.run());
      ImageView image = new ImageView(context);
      image.setImageDrawable(icon(symbol, 20, color));
      image.setBackground(rounded((color & 0xffffff) | (dark ? 0x24000000 : 0x19000000), 11));
      image.setPadding(dp(7), dp(7), dp(7), dp(7));
      LayoutParams iconLp = new LayoutParams(dp(34), dp(34));
      iconLp.setMarginEnd(dp(12));
      addView(image, iconLp);
      LinearLayout words = stacked ? column() : line();
      addView(words, flexible());
      title = label(text(label), 16, 500, ink);
      detail = label("", stacked ? 14 : 15, 400, muted);
      if (stacked) {
        add(words, title, 0);
        add(words, detail, 3);
      } else {
        words.addView(title, flexible());
        detail.setGravity(Gravity.END);
        detail.setMaxWidth(
            dp(Math.max(90, context.getResources().getConfiguration().screenWidthDp / 3)));
        words.addView(detail);
      }
      detail.setVisibility(GONE);
      accessory = new ImageView(context);
      accessory.setImageDrawable(icon(R.drawable.chevron, 16, muted));
      LayoutParams lp = new LayoutParams(dp(16), dp(16));
      lp.setMarginStart(dp(6));
      addView(accessory, lp);
      add(parent, this, 0);
    }

    @Override
    public CharSequence getAccessibilityClassName() {
      return Button.class.getName();
    }

    void title(int id) {
      title.setText(id);
    }

    void detail(String value) {
      detail.setText(value);
      detail.setVisibility(value.isEmpty() ? GONE : VISIBLE);
    }

    void checked(boolean checked) {
      accessory.setImageDrawable(icon(R.drawable.check, 16, accent));
      accessory.setVisibility(checked ? VISIBLE : INVISIBLE);
      setSelected(checked);
      title.setTextColor(checked ? accent : ink);
    }
  }

  Row row(LinearLayout parent, int icon, int color, int label, Runnable action) {
    return new Row(parent, icon, color, label, false, action);
  }

  Row summary(LinearLayout parent, int icon, int color, int label, Runnable action) {
    return new Row(parent, icon, color, label, true, action);
  }

  /** Editors own their fields even when closed. Reattach them to the current dialog on demand. */
  Dialog sheet(int title, LinearLayout body, Runnable onClose) {
    if (body.getParent() != null) ((ViewGroup) body.getParent()).removeView(body);
    Dialog d = new Dialog(context);
    d.requestWindowFeature(Window.FEATURE_NO_TITLE);
    d.setTitle(title);
    LinearLayout frame = column();
    frame.setBackground(rounded(pageBg, 28));
    frame.setPadding(dp(20), dp(12), dp(20), dp(20));
    LinearLayout top = line();
    TextView heading = label(text(title), 22, 700, ink);
    heading.setAccessibilityHeading(true);
    top.addView(heading, flexible());
    Button done = button(top, R.string.done, false, d::dismiss);
    done.setLayoutParams(new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
    done.setMinWidth(dp(72));
    add(frame, top, 0);
    ScrollView scroll = new ScrollView(context);
    scroll.setId(R.id.editor_scroll);
    scroll.addView(body);
    frame.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f));
    d.setContentView(frame);
    Window w = d.getWindow();
    w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    w.setDimAmount(0.42f);
    d.setOnDismissListener(dialog -> onClose.run());
    d.show();
    w.setLayout(
        dp(Math.min(540, context.getResources().getConfiguration().screenWidthDp - 16)),
        WRAP_CONTENT);
    return d;
  }
}
