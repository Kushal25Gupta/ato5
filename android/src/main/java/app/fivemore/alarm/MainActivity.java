package app.fivemore.alarm;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Owns platform requests and the one-alarm confirmation flow, not the scheduling policy. */
public final class MainActivity extends Activity
    implements TonightScreen.Actions, PlanScreen.Actions, SettingsScreen.Actions {
  private static final int OPEN_EVENT = 1, NOTIFICATIONS = 2, LOCATION_PERM = 3;
  private static final int TONIGHT = 0, PLAN = 1, SETTINGS = 2;
  private static final int[] TABS = {R.string.tonight, R.string.plan, R.string.settings};
  private static final int[] ICONS = {R.drawable.moon, R.drawable.plan, R.drawable.gear};
  private final Button[] navButtons = new Button[TABS.length];
  private Theme theme;
  private Editors editors;
  private TonightScreen tonight;
  private PlanScreen plan;
  private SettingsScreen settings;
  private ScrollView scroll;
  private LocalDateTime pickup;
  private Planner.Mode mode = Planner.Mode.BALANCED;
  private SharedPreferences history, locationPrefs;
  private int activeTab = TONIGHT;
  private Uri readingCalendar;
  private Dialog prompt;
  private Bundle promptArgs;
  private boolean resumed;
  private final Runnable tick = this::refresh;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    history = getSharedPreferences("prep_history", MODE_PRIVATE);
    locationPrefs = getSharedPreferences("location_profile", MODE_PRIVATE);
    pickup = LocalDateTime.now().plusDays(1).toLocalDate().atTime(8, 0);
    if (state != null) {
      pickup = LocalDateTime.parse(state.getString("pickup"));
      mode = Planner.Mode.valueOf(state.getString("mode"));
      activeTab = state.getInt("tab", TONIGHT);
    }
    theme = new Theme(this);
    editors = new Editors(theme, this::refresh);
    tonight = new TonightScreen(theme, this);
    plan = new PlanScreen(theme, editors, this);
    settings = new SettingsScreen(theme, editors, this);
    plan.loadLocation(locationPrefs);
    plan.restore(state);
    createShell();
    editors.restore(state);
    selectTab(activeTab);
    if (state != null) {
      Bundle args = state.getBundle("prompt");
      if (args != null) {
        showPrompt(args);
        if (state.containsKey("picker")) prompt.onRestoreInstanceState(state.getBundle("picker"));
      }
      if (state.containsKey("reading")) readCalendar(Uri.parse(state.getString("reading")));
    }
  }

  private void createShell() {
    getWindow().setDecorFitsSystemWindows(false);
    LinearLayout shell = theme.column();
    shell.setBackgroundColor(theme.pageBg);
    shell.setGravity(Gravity.CENTER_HORIZONTAL);
    shell.setOnApplyWindowInsetsListener((view, insets) -> {
      Insets i =
          insets.getInsets(
              WindowInsets.Type.systemBars()
                  | WindowInsets.Type.displayCutout()
                  | WindowInsets.Type.ime());
      view.setPadding(i.left, i.top, i.right, i.bottom);
      return insets;
    });
    scroll = new ScrollView(this);
    scroll.setId(R.id.page_scroll);
    scroll.setVerticalScrollBarEnabled(false);
    int width = getResources().getConfiguration().screenWidthDp;
    shell.addView(
        scroll, new LinearLayout.LayoutParams(width > 600 ? theme.dp(600) : MATCH_PARENT, 0, 1f));
    FrameLayout pages = new FrameLayout(this);
    int side = theme.dp(width < 360 ? 14 : 20);
    pages.setPadding(side, theme.dp(2), side, theme.dp(16));
    scroll.addView(pages);
    pages.addView(tonight.root, MATCH_PARENT, WRAP_CONTENT);
    pages.addView(plan.root, MATCH_PARENT, WRAP_CONTENT);
    pages.addView(settings.root, MATCH_PARENT, WRAP_CONTENT);

    LinearLayout nav = theme.line();
    nav.setBackground(theme.rounded(theme.cardBg, 46));
    nav.setElevation(theme.dp(7));
    nav.setOutlineSpotShadowColor(0x55374c6b);
    nav.setPadding(theme.dp(6), theme.dp(6), theme.dp(6), theme.dp(6));
    LinearLayout.LayoutParams bar =
        new LinearLayout.LayoutParams(width >= 490 ? theme.dp(426) : MATCH_PARENT, WRAP_CONTENT);
    bar.setMargins(side, theme.dp(8), side, theme.dp(10));
    shell.addView(nav, bar);
    for (int i = 0; i < TABS.length; i++) {
      final int index = i;
      Button tab = new Button(this, null, 0);
      tab.setAllCaps(false);
      tab.setText(TABS[i]);
      tab.setContentDescription(getString(R.string.tab_description, getString(TABS[i])));
      tab.setTextSize(12);
      tab.setGravity(Gravity.CENTER);
      tab.setMinHeight(theme.dp(56));
      tab.setCompoundDrawablePadding(theme.dp(2));
      tab.setPadding(theme.dp(3), theme.dp(5), theme.dp(3), theme.dp(5));
      tab.setOnClickListener(v -> selectTab(index));
      navButtons[i] = tab;
      nav.addView(tab, theme.flexible());
    }
    setContentView(shell);
    int flags =
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
    getWindow().getInsetsController().setSystemBarsAppearance(theme.dark ? 0 : flags, flags);
  }

  private void selectTab(int tab) {
    View[] pages = {tonight.root, plan.root, settings.root};
    boolean changed = activeTab != tab;
    activeTab = tab;
    for (int i = 0; i < pages.length; i++) {
      boolean selected = i == tab;
      pages[i].setVisibility(selected ? View.VISIBLE : View.GONE);
      int color = selected ? theme.accent : theme.muted;
      Button b = navButtons[i];
      b.setBackground(theme.ripple(selected ? theme.tint : Color.TRANSPARENT, 36));
      b.setCompoundDrawablesRelative(null, theme.icon(ICONS[i], 23, color), null, null);
      b.setTextColor(color);
      b.setTypeface(Typeface.create(Typeface.DEFAULT, selected ? 700 : 500, false));
      b.setSelected(selected);
    }
    if (changed) {
      pages[tab].setAlpha(.55f);
      pages[tab].animate().alpha(1f).setDuration(150).start();
    }
    scroll.scrollTo(0, 0);
    refresh();
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    out.putString("pickup", pickup.toString());
    out.putString("mode", mode.name());
    out.putInt("tab", activeTab);
    editors.save(out);
    plan.save(out);
    if (readingCalendar != null) out.putString("reading", readingCalendar.toString());
    if (prompt != null && prompt.isShowing()) {
      out.putBundle("prompt", promptArgs);
      if (prompt instanceof DatePickerDialog || prompt instanceof TimePickerDialog)
        out.putBundle("picker", prompt.onSaveInstanceState());
    }
    super.onSaveInstanceState(out);
  }

  @Override
  protected void onDestroy() {
    if (prompt != null) prompt.dismiss();
    editors.close();
    super.onDestroy();
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    refresh();
  }

  @Override
  protected void onPause() {
    resumed = false;
    scroll.removeCallbacks(tick);
    super.onPause();
  }

  private void refresh() {
    attempt(() -> {
      NotificationManager manager = getSystemService(NotificationManager.class);
      boolean notifications = manager.areNotificationsEnabled() && RingService.channelEnabled(this);
      boolean exact = getSystemService(AlarmManager.class).canScheduleExactAlarms();
      boolean ready = AndroidClock.ready(this);
      int count = samples().size();
      PlanScreen.Draft draft = plan.bind(pickup, mode, count);
      Coordinator.Snapshot snap = Coordinator.snapshot(this);
      boolean ringing = false;
      for (StatusBarNotification notice : manager.getActiveNotifications()) {
        if (Notification.CATEGORY_ALARM.equals(notice.getNotification().category)) ringing = true;
      }
      tonight.bind(snap, draft, ready, ringing);
      settings.bind(notifications, exact, ready, count);
      scroll.removeCallbacks(tick);
      if (resumed) {
        long now = System.currentTimeMillis();
        long next = snap.active ? snap.wakeMillis - now : 60000 - now % 60000;
        long delay = ringing || next <= 0 ? 2000 : Math.min(next + 250, 60000);
        scroll.postDelayed(tick, delay);
      }
    });
  }

  @Override
  public void onOpenPlan() {
    selectTab(PLAN);
  }

  @Override
  public void onOpenSettings() {
    selectTab(SETTINGS);
  }

  @Override
  public void onTurnOff() {
    Coordinator.Snapshot snap = Coordinator.snapshot(this);
    confirm(R.string.turn_off_question,
        snap.repeating ? getString(R.string.stop_repeat, snap.statusText) : snap.statusText,
        R.string.turn_off);
  }

  @Override
  public void onDismissRinging() {
    boolean stopped = stopService(new Intent(this, RingService.class));
    report(getString(stopped ? R.string.dismissed : R.string.no_ring));
  }

  @Override
  public void onUseGps() {
    attempt(this::fetchDeviceLocation);
  }

  @Override
  public void onCalculateWalkFromCoords() {
    attempt(() -> {
      plan.computeAndApplyWalk();
      plan.saveLocation(locationPrefs);
      refresh();
    });
  }

  @Override
  public void onPickDate() {
    showPrompt(args(R.string.pickup_date));
  }

  @Override
  public void onPickTime() {
    showPrompt(args(R.string.pickup_time));
  }

  @Override
  public void onModeChanged(Planner.Mode next) {
    mode = next;
    refresh();
  }

  @Override
  public void onSuggestPrep() {
    attempt(() -> {
      Integer n = Planner.suggest(mode, samples(), plan.minimumMinutes());
      if (n == null) {
        message(
            getString(mode == Planner.Mode.MANUAL ? R.string.enter_manual : R.string.need_samples));
        return;
      }
      Bundle args = args(R.string.use_suggestion);
      args.putInt("minutes", n);
      args.putString("title", getString(R.string.suggestion, theme.minutes(n)));
      args.putString("body", getString(R.string.suggestion_hint));
      showPrompt(args);
    });
  }

  @Override
  public void onPreviewWakeUp() {
    attempt(() -> {
      plan.saveLocation(locationPrefs);
      ZoneId zone = ZoneId.systemDefault();
      int days = plan.repeatDays();
      review(Repeat.manual(pickup, zone, days), days);
    });
  }

  @Override
  public void onAllowNotifications() {
    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
    } else onNotificationSettings();
  }

  @Override
  public void onNotificationSettings() {
    attempt(() ->
        startActivity(
            new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
  }

  @Override
  public void onExactAlarmSettings() {
    attempt(() ->
        startActivity(
            new Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:" + getPackageName()))));
  }

  @Override
  public void onRestoreSaved() {
    confirm(
        R.string.restore_question,
        getString(R.string.restore_body, Coordinator.status(this)),
        R.string.restore);
  }

  @Override
  public void onAddSample(int n) {
    attempt(() -> {
      if (n < 1 || n > 240) throw new IllegalArgumentException(getString(R.string.prep_bounds));
      List<Integer> list = samples();
      if (list.size() >= 50) list.remove(0);
      list.add(n);
      history.edit().putString("minutes", TextUtils.join(",", list)).apply();
      refresh();
    });
  }

  @Override
  public void onEraseHistory() {
    confirm(R.string.erase_question, getString(R.string.erase_body), R.string.erase);
  }

  @Override
  public void onUnlinkCalendar() {
    confirm(R.string.unlink_question, getString(R.string.unlink_body), R.string.unlink);
  }

  @Override
  public void onCheckAlarm() {
    report(Coordinator.status(this));
  }

  @Override
  public void onTestRing() {
    confirm(R.string.test_question, getString(R.string.test_body), R.string.start_test);
  }

  private String stamp(Instant instant, ZoneId zone) {
    android.icu.text.DateFormat fmt =
        android.icu.text.DateFormat.getInstanceForSkeleton(
            DateFormat.is24HourFormat(this) ? "yMMMEdHms" : "yMMMEdhms", theme.locale);
    fmt.setTimeZone(android.icu.util.TimeZone.getTimeZone(zone.getId()));
    return getString(
        R.string.stamp,
        fmt.format(Date.from(instant)),
        zone.getId(),
        zone.getRules().getOffset(instant).toString());
  }

  private void review(Planner.Pickup event, int days) {
    String source =
        event.id.equals("manual")
            ? getString(R.string.manual_source)
            : getString(R.string.calendar_source, event.revision);
    int action = event.cancelled ? R.string.apply_cancellation : R.string.set_alarm;
    if (days != 0) {
      action = R.string.set_repeat;
      source = getString(R.string.review_repeat, Repeat.describe(days, theme.locale), event.zone.getId());
    } else if (!event.cancelled) source = getString(R.string.review_once, source);
    Bundle args = args(action);
    args.putInt("days", days);
    args.putString("id", event.id);
    args.putLong("revision", event.revision);
    args.putString("zone", event.zone.getId());
    if (event.cancelled) {
      args.putString("title", getString(R.string.cancel_question));
      args.putString("body", getString(R.string.cancel_body, source, Coordinator.status(this)));
    } else {
      int p = plan.prepMinutes(),
          w = plan.walkMinutes(),
          b = plan.bufferMinutes(),
          min = plan.minimumMinutes();
      Instant wake = Planner.wake(event, p, w, b, min);
      if (!wake.isAfter(Instant.now()))
        throw new IllegalArgumentException(getString(R.string.future_wake));
      args.putLong("time", event.time.toEpochMilli());
      args.putInt("prep", p);
      args.putInt("walk", w);
      args.putInt("buffer", b);
      args.putInt("minimum", min);
      String location = plan.locationLine();
      if (!location.isEmpty()) source = getString(R.string.with_location, source, location);
      args.putString("title", getString(R.string.review));
      args.putString(
          "body",
          getString(
              R.string.review_details,
              source,
              stamp(wake, ZoneId.systemDefault()),
              stamp(event.time, event.zone),
              theme.minutes(p),
              theme.minutes(w),
              theme.minutes(b),
              theme.minutes(min),
              Coordinator.status(this)));
    }
    showPrompt(args);
  }

  @Override
  public void onImportCalendar() {
    if (readingCalendar != null) return;
    attempt(() ->
        startActivityForResult(
            new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/calendar"),
            OPEN_EVENT));
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request != OPEN_EVENT || result != RESULT_OK) return;
    Uri uri = data == null ? null : data.getData();
    if (uri == null || !"content".equals(uri.getScheme())) {
      message(getString(R.string.invalid_document));
      return;
    }
    readCalendar(uri);
  }

  private void readCalendar(Uri uri) {
    readingCalendar = uri;
    new Thread(
            () -> {
              final Planner.Pickup event;
              try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                event = PickupCalendar.parse(input);
              } catch (IOException | RuntimeException error) {
                finishRead(() -> message(getString(R.string.invalid_event)));
                return;
              }
              // A selected file never inherits a repeating manual draft.
              finishRead(() -> review(event, 0));
            },
            "read-pickup")
        .start();
  }

  private void finishRead(Runnable action) {
    runOnUiThread(() -> {
      if (isFinishing() || isDestroyed()) return;
      readingCalendar = null;
      attempt(action);
    });
  }

  private List<Integer> samples() {
    List<Integer> result = new ArrayList<>();
    for (String s : history.getString("minutes", "").split(",")) {
      if (!s.isEmpty()) result.add(Integer.valueOf(s));
    }
    return result;
  }

  private void attempt(Runnable action) {
    try {
      action.run();
    } catch (RuntimeException e) {
      message(
          e instanceof IllegalArgumentException && e.getMessage() != null
              ? e.getMessage()
              : getString(R.string.unavailable));
    }
  }

  /** Recreate the review, never the side effect, after rotation. */
  private Bundle args(int action) {
    Bundle args = new Bundle();
    args.putInt("action", action);
    return args;
  }

  private void confirm(int title, String body, int action) {
    Bundle args = args(action);
    args.putString("title", getString(title));
    args.putString("body", body);
    showPrompt(args);
  }

  private void showPrompt(Bundle args) {
    if (prompt != null) prompt.dismiss();
    promptArgs = args;
    int action = args.getInt("action");
    if (action == R.string.pickup_date) {
      prompt =
          new DatePickerDialog(
              this,
              (view, y, m, d) -> {
                pickup = LocalDateTime.of(y, m + 1, d, pickup.getHour(), pickup.getMinute());
                refresh();
              },
              pickup.getYear(),
              pickup.getMonthValue() - 1,
              pickup.getDayOfMonth());
    } else if (action == R.string.pickup_time) {
      prompt =
          new TimePickerDialog(
              this,
              (view, h, m) -> {
                pickup = pickup.withHour(h).withMinute(m);
                refresh();
              },
              pickup.getHour(),
              pickup.getMinute(),
              DateFormat.is24HourFormat(this));
    } else {
      Dialog alert = new Dialog(this);
      alert.requestWindowFeature(Window.FEATURE_NO_TITLE);
      alert.setTitle(args.getString("title"));
      LinearLayout content = theme.column();
      int pad = theme.dp(22);
      content.setPadding(pad, pad, pad, theme.dp(14));
      content.setBackground(theme.rounded(theme.pageBg, 28));
      TextView title = theme.label(args.getString("title"), 24, 700, theme.ink);
      title.setAccessibilityHeading(true);
      theme.add(content, title, 0);
      TextView body = theme.label(args.getString("body"), 16, 400, theme.ink);
      body.setLineSpacing(theme.dp(3), 1);
      theme.add(content, body, 14);
      theme.button(
          content,
          action,
          true,
          () -> {
            alert.dismiss();
            attempt(() -> apply(args));
          });
      if (action != android.R.string.ok)
        theme.button(content, R.string.back, false, alert::dismiss);
      ScrollView wrapper = new ScrollView(this);
      wrapper.addView(content);
      alert.setContentView(wrapper);
      alert.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
      alert.getWindow().setDimAmount(0.5f);
      prompt = alert;
    }
    prompt.show();
    if (!(prompt instanceof DatePickerDialog || prompt instanceof TimePickerDialog)) {
      int width = Math.min(480, getResources().getConfiguration().screenWidthDp - 36);
      prompt.getWindow().setLayout(theme.dp(width), WRAP_CONTENT);
    }
  }

  private void apply(Bundle args) {
    int action = args.getInt("action");
    if (action == R.string.turn_off) report(Coordinator.cancel(this));
    else if (action == R.string.restore) report(Coordinator.recover(this));
    else if (action == R.string.unlink) report(Coordinator.unlink(this));
    else if (action == R.string.erase) {
      history.edit().clear().apply();
      refresh();
    } else if (action == R.string.use_suggestion) {
      plan.setPrepMinutes(args.getInt("minutes"));
      refresh();
    } else if (action == R.string.start_test) {
      report(Coordinator.test(this));
      selectTab(TONIGHT);
    } else if (action == R.string.set_alarm || action == R.string.set_repeat || action == R.string.apply_cancellation) {
      boolean cancel = action == R.string.apply_cancellation;
      Planner.Pickup event =
          new Planner.Pickup(
              args.getString("id"),
              args.getLong("revision"),
              cancel ? null : Instant.ofEpochMilli(args.getLong("time")),
              ZoneId.of(args.getString("zone")),
              cancel);
      report(
          Coordinator.schedule(
              this,
              event,
              args.getInt("prep"),
              args.getInt("walk"),
              args.getInt("buffer"),
              args.getInt("minimum"),
              action == R.string.set_repeat ? args.getInt("days") : 0));
      selectTab(TONIGHT);
    }
  }

  private void fetchDeviceLocation() {
    boolean fine =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
    boolean coarse =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
    if (!fine && !coarse) {
      requestPermissions(
          new String[] {
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
          },
          LOCATION_PERM);
      return;
    }
    LocationManager lm = getSystemService(LocationManager.class);
    Location best = null;
    if (lm != null) {
      for (String provider : lm.getProviders(true)) {
        try {
          Location loc = lm.getLastKnownLocation(provider);
          if (loc != null && (best == null || loc.getTime() > best.getTime())) best = loc;
        } catch (SecurityException ignored) {
          // A provider may not be available with approximate permission.
        }
      }
    }
    if (best == null) {
      message(getString(R.string.no_fix));
      return;
    }
    plan.setHomeCoords(best.getLatitude(), best.getLongitude());
    plan.saveLocation(locationPrefs);
    refresh();
  }

  @Override
  public void onRequestPermissionsResult(int code, String[] perms, int[] grants) {
    super.onRequestPermissionsResult(code, perms, grants);
    if (code == LOCATION_PERM) {
      boolean ok = false;
      for (int g : grants) if (g == PackageManager.PERMISSION_GRANTED) ok = true;
      if (ok) attempt(this::fetchDeviceLocation);
      else message(getString(R.string.declined));
    } else refresh();
  }

  private void message(String body) {
    confirm(R.string.wordmark, body, android.R.string.ok);
  }

  private void report(String body) {
    refresh();
    message(body);
  }
}
