package app.fivemore.alarm;

import android.content.SharedPreferences;
import android.icu.text.MeasureFormat;
import android.icu.util.Measure;
import android.icu.util.MeasureUnit;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The plan overview reads the same draft as the final scheduling dialog. */
final class PlanScreen {
  interface Actions {
    void onUseGps();

    void onCalculateWalkFromCoords();

    void onPickDate();

    void onPickTime();

    void onImportCalendar();

    void onModeChanged(Planner.Mode mode);

    void onSuggestPrep();

    void onPreviewWakeUp();
  }

  static final class Draft {
    final Instant wake;
    final String summary;
    final String issue;

    Draft(Instant wake, String summary, String issue) {
      this.wake = wake;
      this.summary = summary;
      this.issue = issue;
    }
  }

  final LinearLayout root;
  private final Theme t;
  private final Actions actions;
  private final TextView preview, caption, sampleHint, geoStatus;
  private final Theme.Row date, time, repeat, places, mode, allowances, expand;
  private final Map<DayOfWeek, CheckBox> days = new EnumMap<>(DayOfWeek.class);
  private final Map<Integer, Theme.Row> presets = new HashMap<>();
  private final Map<Planner.Mode, Theme.Row> choices = new EnumMap<>(Planner.Mode.class);
  private final EditText cityField, homeField, homeLat, homeLon, pickupField, pickupLat, pickupLon;
  private final EditText prep, walk, buffer, minimum;
  private final LinearLayout coordinatePanel;

  PlanScreen(Theme t, Editors editors, Actions actions) {
    this.t = t;
    this.actions = actions;
    root = t.page(R.string.plan);
    LinearLayout hero = Skyline.panel(t, root, true);
    TextView heading = t.label(t.text(R.string.preview), 14, 600, Theme.PEACH);
    heading.setCompoundDrawablesRelative(
        t.icon(R.drawable.sunrise, 18, Theme.PEACH), null, null, null);
    heading.setCompoundDrawablePadding(t.dp(6));
    t.add(hero, heading, 0);
    preview = t.clock(hero, 49, Theme.WHITE);
    caption = t.label("", 14, 400, Theme.WHITE);
    t.add(hero, caption, 2);

    LinearLayout pickup = t.group(root, 15);
    date = t.row(pickup, R.drawable.calendar, t.accent, R.string.pickup_date, actions::onPickDate);
    time = t.row(pickup, R.drawable.clock_face, t.blue, R.string.pickup_time, actions::onPickTime);
    repeat = t.summary(pickup, R.drawable.restore, t.plum, R.string.repeat, () -> editors.open(R.string.repeat));
    repeatEditor(editors.form(R.string.repeat));
    places =
        t.summary(
            pickup, R.drawable.pin, t.green, R.string.places, () -> editors.open(R.string.places));
    LinearLayout timing = t.group(root, 14);
    mode = t.row(timing, R.drawable.moon, t.plum, R.string.mode, () -> editors.open(R.string.mode));
    allowances =
        t.summary(
            timing,
            R.drawable.timer,
            t.accent,
            R.string.allowances,
            () -> editors.open(R.string.allowances));
    t.button(root, R.string.review, true, actions::onPreviewWakeUp);
    t.row(
        t.group(root, 14),
        R.drawable.import_file,
        t.blue,
        R.string.import_calendar,
        actions::onImportCalendar);
    t.note(root, t.text(R.string.import_hint), 9);

    LinearLayout location = editors.form(R.string.places);
    t.note(location, t.text(R.string.places_hint), 8);
    cityField = textField(location, 201, R.string.city, R.string.city_hint, false);
    homeField = textField(location, 202, R.string.home_address, R.string.home_hint, false);
    pickupField = textField(location, 205, R.string.station, R.string.station_hint, false);
    expand =
        t.row(
            t.group(location, 14),
            R.drawable.pin,
            t.blue,
            R.string.coordinates,
            this::toggleCoordinates);
    coordinatePanel = t.column();
    t.add(location, coordinatePanel, 0);
    t.note(coordinatePanel, t.text(R.string.gps_hint), 12);
    EditText[] home = coordinates(203, R.string.home_lat, R.string.home_lon);
    homeLat = home[0];
    homeLon = home[1];
    t.button(coordinatePanel, R.string.use_gps, false, actions::onUseGps);
    EditText[] target = coordinates(206, R.string.pickup_lat, R.string.pickup_lon);
    pickupLat = target[0];
    pickupLon = target[1];
    t.button(coordinatePanel, R.string.compute, true, actions::onCalculateWalkFromCoords);
    geoStatus = t.note(coordinatePanel, "", 10);
    geoStatus.setTextColor(t.accent);
    geoStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    geoStatus.setVisibility(View.GONE);
    showCoordinates(false);

    LinearLayout modes = editors.form(R.string.mode);
    t.note(modes, t.text(R.string.mode_hint), 8);
    LinearLayout options = t.group(modes, 14);
    choice(options, Planner.Mode.SLEEP_LOVER, R.drawable.moon, t.plum, R.string.sleep_desc);
    choice(options, Planner.Mode.BALANCED, R.drawable.sunrise, t.accent, R.string.balanced_desc);
    choice(options, Planner.Mode.NEVER_LATE, R.drawable.shield, t.green, R.string.never_desc);
    choice(options, Planner.Mode.MANUAL, R.drawable.sliders, t.blue, R.string.manual_desc);
    sampleHint = t.note(modes, "", 12);
    t.button(modes, R.string.suggest, true, actions::onSuggestPrep);

    LinearLayout minutes = editors.form(R.string.allowances);
    t.note(minutes, t.text(R.string.minute_hint), 8);
    prep = t.minuteField(minutes, 101, R.string.prep, "20");
    walk = t.minuteField(minutes, 102, R.string.walk, "3");
    buffer = t.minuteField(minutes, 103, R.string.buffer, "5");
    minimum = t.minuteField(minutes, 104, R.string.minimum, "10");
    t.note(minutes, t.text(R.string.minimum_hint), 12);
  }

  private void repeatEditor(LinearLayout form) {
    t.note(form, t.text(R.string.repeat_hint), 8);
    LinearLayout options = t.group(form, 12);
    presets.put(0, t.row(options, R.drawable.calendar, t.blue, R.string.once, () -> selectDays(0)));
    presets.put(Repeat.WEEKDAYS, t.row(options, R.drawable.plan, t.green, R.string.weekdays, () -> selectDays(Repeat.WEEKDAYS)));
    presets.put(Repeat.DAILY, t.row(options, R.drawable.restore, t.plum, R.string.daily, () -> selectDays(Repeat.DAILY)));
    LinearLayout custom = t.section(form, R.string.pickup_days);
    for (DayOfWeek day : DayOfWeek.values()) {
      CheckBox check = new CheckBox(t.context);
      check.setId(300 + day.getValue()); // Editors saves the checked state across rotation.
      check.setText(day.getDisplayName(TextStyle.FULL, t.locale));
      check.setTextColor(t.ink);
      check.setTextSize(16);
      check.setMinHeight(t.dp(50));
      check.setPaddingRelative(t.dp(10), 0, t.dp(12), 0);
      days.put(day, check);
      t.add(custom, check, 0);
    }
    for (CheckBox check : days.values()) check.setOnCheckedChangeListener((box, checked) -> updatePresets());
    updatePresets();
  }

  private void updatePresets() {
    int mask = repeatDays();
    for (Map.Entry<Integer, Theme.Row> preset : presets.entrySet()) {
      preset.getValue().checked(preset.getKey() == mask);
    }
  }

  private void selectDays(int mask) {
    for (DayOfWeek day : DayOfWeek.values()) days.get(day).setChecked((mask & Repeat.bit(day)) != 0);
  }

  int repeatDays() {
    int mask = 0;
    for (DayOfWeek day : DayOfWeek.values()) if (days.get(day).isChecked()) mask |= Repeat.bit(day);
    return mask;
  }

  private void toggleCoordinates() {
    showCoordinates(coordinatePanel.getVisibility() != View.VISIBLE);
    if (coordinatePanel.getVisibility() == View.VISIBLE) {
      coordinatePanel.post(() ->
          homeLat.requestRectangleOnScreen(
              new android.graphics.Rect(0, 0, homeLat.getWidth(), homeLat.getHeight())));
    }
  }

  private void showCoordinates(boolean visible) {
    coordinatePanel.setVisibility(visible ? View.VISIBLE : View.GONE);
    expand.detail(t.text(visible ? R.string.hide : R.string.show));
  }

  void save(Bundle state) {
    state.putBoolean("coords", coordinatePanel.getVisibility() == View.VISIBLE);
    state.putCharSequence("geoStatus", geoStatus.getText());
  }

  void restore(Bundle state) {
    if (state == null) return;
    showCoordinates(state.getBoolean("coords"));
    geoStatus.setText(state.getCharSequence("geoStatus", ""));
    geoStatus.setVisibility(geoStatus.length() > 0 ? View.VISIBLE : View.GONE);
  }

  private EditText textField(LinearLayout parent, int id, int label, int hint, boolean coord) {
    TextView name = t.label(t.text(label), 14, 500, t.muted);
    name.setLabelFor(id);
    t.add(parent, name, 12);
    int type =
        coord
            ? InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_SIGNED
                | InputType.TYPE_NUMBER_FLAG_DECIMAL
            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS;
    EditText input = t.input(id, type, hint);
    t.add(parent, input, 5);
    return input;
  }

  private EditText[] coordinates(int startId, int lat, int lon) {
    LinearLayout pair = t.line();
    t.add(coordinatePanel, pair, 0);
    LinearLayout a = t.column();
    LinearLayout b = t.column();
    LinearLayout.LayoutParams p = t.flexible();
    p.setMarginEnd(t.dp(8));
    pair.addView(a, p);
    pair.addView(b, t.flexible());
    return new EditText[] {
      textField(a, startId, lat, 0, true), textField(b, startId + 1, lon, 0, true)
    };
  }

  private int modeTitle(Planner.Mode value) {
    switch (value) {
      case SLEEP_LOVER:
        return R.string.sleep;
      case NEVER_LATE:
        return R.string.never;
      case BALANCED:
        return R.string.balanced;
      default:
        return R.string.manual;
    }
  }

  private void choice(
      LinearLayout parent, Planner.Mode value, int icon, int color, int description) {
    Theme.Row row =
        t.summary(parent, icon, color, modeTitle(value), () -> actions.onModeChanged(value));
    row.detail(t.text(description));
    choices.put(value, row);
  }

  void loadLocation(SharedPreferences prefs) {
    cityField.setText(prefs.getString("city", ""));
    homeField.setText(prefs.getString("home_addr", ""));
    homeLat.setText(prefs.getString("home_lat", ""));
    homeLon.setText(prefs.getString("home_lon", ""));
    pickupField.setText(prefs.getString("pickup_addr", ""));
    pickupLat.setText(prefs.getString("pickup_lat", ""));
    pickupLon.setText(prefs.getString("pickup_lon", ""));
  }

  void saveLocation(SharedPreferences prefs) {
    prefs
        .edit()
        .putString("city", value(cityField))
        .putString("home_addr", value(homeField))
        .putString("home_lat", value(homeLat))
        .putString("home_lon", value(homeLon))
        .putString("pickup_addr", value(pickupField))
        .putString("pickup_lat", value(pickupLat))
        .putString("pickup_lon", value(pickupLon))
        .apply();
  }

  void setHomeCoords(double lat, double lon) {
    homeLat.setText(String.format(Locale.ROOT, "%.5f", lat));
    homeLon.setText(String.format(Locale.ROOT, "%.5f", lon));
    geoStatus.setVisibility(View.VISIBLE);
    geoStatus.setText(R.string.home_updated);
  }

  void computeAndApplyWalk() {
    double lat1 = LocationMath.parseCoord(value(homeLat), -90, 90, t.text(R.string.home_lat));
    double lon1 = LocationMath.parseCoord(value(homeLon), -180, 180, t.text(R.string.home_lon));
    double lat2 = LocationMath.parseCoord(value(pickupLat), -90, 90, t.text(R.string.pickup_lat));
    double lon2 = LocationMath.parseCoord(value(pickupLon), -180, 180, t.text(R.string.pickup_lon));
    double meters = LocationMath.haversineMeters(lat1, lon1, lat2, lon2);
    int mins = LocationMath.walkMinutes(meters);
    walk.setText(Integer.toString(mins));
    String distance =
        MeasureFormat.getInstance(t.locale, MeasureFormat.FormatWidth.SHORT)
            .formatMeasures(new Measure(Math.round(meters), MeasureUnit.METER));
    geoStatus.setVisibility(View.VISIBLE);
    geoStatus.setText(t.text(R.string.walk_updated, distance, t.minutes(mins)));
  }

  Draft bind(LocalDateTime pickup, Planner.Mode active, int count) {
    ZoneId zone = ZoneId.systemDefault();
    int mask = repeatDays();
    date.title(mask == 0 ? R.string.pickup_date : R.string.start_date);
    date.detail(t.day(pickup.toLocalDate()));
    repeat.detail(mask == 0 ? t.text(R.string.once) : Repeat.describe(mask, t.locale));
    String pickupTime = t.time(pickup);
    time.detail(pickupTime);
    String location = locationLine();
    places.detail(location.isEmpty() ? t.text(R.string.optional_places) : location);
    mode.detail(t.text(modeTitle(active)));
    for (Map.Entry<Planner.Mode, Theme.Row> choice : choices.entrySet()) {
      choice.getValue().checked(choice.getKey() == active);
    }
    sampleHint.setText(
        t.text(count >= 10 ? R.string.samples_ready : R.string.samples_needed, count));
    Instant wake = null;
    String issue = "";
    String summary = t.text(R.string.draft_date, t.day(pickup.toLocalDate()), pickupTime);
    try {
      Planner.Pickup event = Repeat.manual(pickup, zone, mask);
      int p = prepMinutes();
      int min = minimumMinutes();
      int w = walkMinutes();
      int b = bufferMinutes();
      wake = Planner.wake(event, p, w, b, min);
      int effectivePrep = Math.max(p, min);
      allowances.detail(
          t.text(R.string.breakdown, t.minutes(effectivePrep), t.minutes(w), t.minutes(b)));
      summary = t.text(R.string.draft_time, pickupTime, t.minutes(effectivePrep + w + b));
      if (mask != 0) summary += " · " + Repeat.describe(mask, t.locale);
      if (!wake.isAfter(Instant.now())) {
        issue = t.text(R.string.future_wake);
        wake = null;
      }
    } catch (IllegalArgumentException e) {
      issue = e.getMessage();
      allowances.detail(t.text(R.string.review_fields));
    }
    preview.setText(wake == null ? t.text(R.string.no_time) : t.largeTime(wake));
    caption.setText(
        wake == null
            ? issue
            : t.text(R.string.draft_date, t.day(wake.atZone(zone).toLocalDate()), zone.getId()));
    return new Draft(wake, summary, issue);
  }

  void setPrepMinutes(int minutes) {
    prep.setText(Integer.toString(minutes));
  }

  int prepMinutes() {
    return parse(prep);
  }

  int walkMinutes() {
    return parse(walk);
  }

  int bufferMinutes() {
    return parse(buffer);
  }

  int minimumMinutes() {
    return parse(minimum);
  }

  String locationLine() {
    String c = value(cityField), h = value(homeField), p = value(pickupField);
    if (h.isEmpty() && p.isEmpty()) return c;
    String route =
        t.text(
            R.string.route,
            h.isEmpty() ? t.text(R.string.home) : h,
            p.isEmpty() ? t.text(R.string.pickup) : p);
    return c.isEmpty() ? route : t.text(R.string.city_route, c, route);
  }

  private static String value(EditText input) {
    return input.getText().toString().trim();
  }

  private int parse(EditText field) {
    try {
      return Integer.parseInt(value(field));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(t.text(R.string.whole_minutes));
    }
  }
}
