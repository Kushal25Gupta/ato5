package app.fivemore.alarm;

import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneId;

/** The only time presented as a saved alarm comes from the alarm journal, never the draft. */
final class TonightScreen {
  interface Actions {
    void onTurnOff();

    void onDismissRinging();

    void onOpenPlan();

    void onImportCalendar();

    void onOpenSettings();
  }

  final LinearLayout root;
  private final Theme t;
  private final TextView state, clock, caption, receipt;
  private final Button primary;
  private final Theme.Row planRow, accessRow;
  private final Actions actions;
  private boolean saved, ringing;

  TonightScreen(Theme t, Actions actions) {
    this.t = t;
    this.actions = actions;
    root = t.page(R.string.tonight);
    LinearLayout scene = Skyline.panel(t, root, false);
    int fg = t.dark ? Theme.WHITE : Theme.NAVY;
    state = t.label("", 15, 600, fg);
    state.setCompoundDrawablePadding(t.dp(7));
    t.add(scene, state, 0);
    clock = t.clock(scene, 78, fg);
    caption = t.label("", 15, 500, fg);
    caption.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    t.add(scene, caption, 0);
    primary =
        t.button(
            root,
            R.string.plan_pickup,
            true,
            () -> {
              if (ringing) actions.onDismissRinging();
              else if (saved) actions.onTurnOff();
              else actions.onOpenPlan();
            });
    receipt = t.note(root, "", 12);
    LinearLayout group = t.group(root, 18);
    planRow = t.summary(group, R.drawable.train, t.blue, R.string.pickup, actions::onOpenPlan);
    t.row(
        group, R.drawable.import_file, t.plum, R.string.import_calendar, actions::onImportCalendar);
    accessRow =
        t.row(group, R.drawable.shield, t.accent, R.string.alarm_access, actions::onOpenSettings);
  }

  void bind(Coordinator.Snapshot snap, PlanScreen.Draft draft, boolean ready, boolean isRinging) {
    saved = snap.active && snap.wakeMillis > 0;
    ringing = isRinging;
    Instant wake = saved ? Instant.ofEpochMilli(snap.wakeMillis) : draft.wake;
    boolean unknown =
        !saved
            && (snap.statusText.startsWith("Interrupted update.")
                || snap.statusText.startsWith("Could not confirm"));
    int label =
        ringing
            ? R.string.alarm_ringing
            : unknown
                ? R.string.check_status
                : !saved
                    ? R.string.alarm_off
                    : snap.repeating ? R.string.saved_repeat
                    : snap.calendarLinked ? R.string.saved_calendar : R.string.saved_alarm;
    state.setText(label);
    state.setCompoundDrawablesRelative(
        t.icon(
            ringing ? R.drawable.sound : saved ? R.drawable.bell : R.drawable.bell_off,
            18,
            state.getCurrentTextColor()),
        null,
        null,
        null);
    if (ringing) {
      clock.setText(t.largeTime(Instant.now()));
      caption.setText(R.string.current_time);
    } else if (wake == null) {
      clock.setText(R.string.no_time);
      caption.setText(draft.issue);
    } else {
      clock.setText(t.largeTime(wake));
      String date = t.day(wake.atZone(ZoneId.systemDefault()).toLocalDate());
      if (!saved) {
        caption.setText(t.text(R.string.preview_on, date));
      } else {
        long ms = snap.wakeMillis - System.currentTimeMillis();
        if (ms <= 0) caption.setText(R.string.time_passed);
        else if (!ready || snap.needsAttention) caption.setText(t.text(R.string.not_protected, date));
        else
          caption.setText(
              t.text(
                  R.string.countdown,
                  date,
                  ms < 60000 ? t.text(R.string.under_minute) : t.duration((ms + 59999) / 60000)));
      }
    }
    primary.setText(ringing ? R.string.dismiss : saved ? R.string.turn_off : R.string.plan_pickup);
    // A journal entry alone is not proof that the OS accepted the request. Preserve its full
    // receipt.
    boolean showReceipt = saved || !snap.statusText.equals("No alarm scheduled.");
    receipt.setVisibility(showReceipt ? View.VISIBLE : View.GONE);
    if (showReceipt) receipt.setText(snap.statusText);
    planRow.title(saved ? R.string.plan_new : R.string.draft_pickup);
    planRow.detail(draft.summary);
    accessRow.detail(t.text(ready ? R.string.allowed : R.string.needs_setup));
  }
}
