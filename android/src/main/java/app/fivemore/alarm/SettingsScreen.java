package app.fivemore.alarm;

import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Permissions are read from Android; local history and repair tools open only on request. */
final class SettingsScreen {
  interface Actions {
    void onAllowNotifications();

    void onNotificationSettings();

    void onExactAlarmSettings();

    void onRestoreSaved();

    void onAddSample(int minutes);

    void onEraseHistory();

    void onUnlinkCalendar();

    void onCheckAlarm();

    void onTestRing();

    void onDismissRinging();
  }

  final LinearLayout root;
  private final Theme t;
  private final Theme.Row notificationRow, exactRow, historyRow;
  private final TextView accessStatus, sampleCount;

  SettingsScreen(Theme t, Editors editors, Actions actions) {
    this.t = t;
    root = t.page(R.string.settings);
    LinearLayout access = t.group(root, 0);
    notificationRow =
        t.row(
            access,
            R.drawable.bell,
            t.accent,
            R.string.notifications,
            actions::onAllowNotifications);
    exactRow =
        t.row(
            access, R.drawable.clock_face, t.blue, R.string.alarms, actions::onExactAlarmSettings);
    accessStatus = t.note(root, "", 10);
    LinearLayout tools = t.section(root, R.string.your_alarm);
    t.row(tools, R.drawable.shield, t.green, R.string.check_alarm, actions::onCheckAlarm);
    t.row(tools, R.drawable.sound, t.plum, R.string.test_ring, actions::onTestRing);
    t.row(
        tools,
        R.drawable.restore,
        t.blue,
        R.string.recovery,
        () -> editors.open(R.string.recovery));
    LinearLayout local = t.section(root, R.string.local_data);
    historyRow =
        t.row(
            local,
            R.drawable.timer,
            t.accent,
            R.string.prep_history,
            () -> editors.open(R.string.prep_history));
    t.row(local, R.drawable.unlink, t.red, R.string.unlink_calendar, actions::onUnlinkCalendar);
    t.note(root, t.text(R.string.local_note), 10);

    LinearLayout recovery = editors.form(R.string.recovery);
    t.note(recovery, t.text(R.string.restore_hint), 10);
    LinearLayout repairs = t.group(recovery, 14);
    t.row(
        repairs,
        R.drawable.gear,
        t.blue,
        R.string.notification_settings,
        actions::onNotificationSettings);
    t.row(repairs, R.drawable.restore, t.green, R.string.restore, actions::onRestoreSaved);
    // Always offer a fallback stop action, including when notifications are blocked.
    t.row(repairs, R.drawable.bell_off, t.red, R.string.dismiss, actions::onDismissRinging);

    LinearLayout history = editors.form(R.string.prep_history);
    sampleCount = t.note(history, "", 10);
    t.note(history, t.text(R.string.history_hint), 8);
    EditText sample = t.minuteField(history, 105, R.string.actual_prep, "");
    t.button(
        history,
        R.string.add_sample,
        true,
        () -> {
          int value;
          try {
            value = Integer.parseInt(sample.getText().toString());
          } catch (NumberFormatException e) {
            value = 0;
          }
          if (value < 1 || value > 240) {
            sample.requestFocus();
            sample.setError(t.text(R.string.prep_bounds));
            return;
          }
          actions.onAddSample(value);
          sample.setText("");
        });
    t.button(history, R.string.erase_history, false, actions::onEraseHistory).setTextColor(t.red);
  }

  void bind(boolean notificationsOn, boolean exactAllowed, boolean ready, int samples) {
    notificationRow.detail(t.text(notificationsOn ? R.string.allowed : R.string.off));
    exactRow.detail(t.text(exactAllowed ? R.string.allowed : R.string.off));
    accessStatus.setText(ready ? R.string.access_ready : R.string.access_hint);
    accessStatus.setTextColor(ready ? t.muted : t.accent);
    historyRow.detail(t.text(R.string.count_50, samples));
    sampleCount.setText(t.text(R.string.saved_count, samples));
  }
}
