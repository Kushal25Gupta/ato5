package app.fivemore.alarm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/** Device-protected scheduling state excludes addresses, coordinates and preparation history. */
final class Coordinator {
  private static final String FAILURE = "Could not confirm the change. Check your backup alarm.";

  static final class Journal implements Planner.Store {
    private final AtomicFile file;

    Journal(Context context) {
      file =
          new AtomicFile(
              new File(context.createDeviceProtectedStorageContext().getFilesDir(), "alarm-v1"));
    }

    public Planner.State load() {
      Planner.State state = new Planner.State();
      if (!file.getBaseFile().exists()) return state;
      try (DataInputStream in = new DataInputStream(file.openRead())) {
        state.token = in.readUTF();
        state.event = in.readUTF();
        state.wake = in.readLong();
        state.cleanup = in.readUTF();
        state.note = in.readUTF();
        int count = in.readInt();
        if (count < 0 || count > 256) throw new IOException("Invalid revision count");
        for (int i = 0; i < count; i++) state.seen.put(in.readUTF(), in.readLong());
        state.repeat = Repeat.read(in);
        if (state.repeat != null && (!state.active() || !state.event.equals("manual")))
          throw new IOException("Invalid repeat source");
        return state;
      } catch (IOException e) {
        throw new IllegalStateException(FAILURE, e);
      }
    }

    public void save(Planner.State state) {
      FileOutputStream raw = null;
      try {
        raw = file.startWrite();
        DataOutputStream out = new DataOutputStream(raw);
        out.writeUTF(state.token);
        out.writeUTF(state.event);
        out.writeLong(state.wake);
        out.writeUTF(state.cleanup);
        out.writeUTF(state.note);
        out.writeInt(state.seen.size());
        for (Map.Entry<String, Long> e : state.seen.entrySet()) {
          out.writeUTF(e.getKey());
          out.writeLong(e.getValue());
        }
        if (state.repeat != null) state.repeat.write(out);
        out.flush();
        file.finishWrite(raw);
      } catch (IOException e) {
        if (raw != null) file.failWrite(raw);
        throw new IllegalStateException(FAILURE, e);
      }
    }
  }

  private static Planner planner(Context c) {
    return new Planner(new AndroidClock(c), new Journal(c));
  }

  static synchronized String test(Context c) {
    try {
      if (new Journal(c).load().active()) return "An alarm is already saved. Test not started.";
      long now = System.currentTimeMillis();
      Planner.Pickup test =
          new Planner.Pickup(
              "manual", 0, Instant.ofEpochMilli(now + 180000L), ZoneId.systemDefault(), false);
      return planner(c).confirm(test, 1, 0, 1, 1, now);
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }

  static synchronized String schedule(
      Context c, Planner.Pickup pickup, int prep, int walk, int buffer, int minimum, int days) {
    try {
      return planner(c).confirm(pickup, prep, walk, buffer, minimum, System.currentTimeMillis(), days);
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }

  static synchronized String cancel(Context c) {
    try {
      return planner(c).cancel(false);
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }

  static synchronized String unlink(Context c) {
    try {
      return planner(c).cancel(true);
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }

  static synchronized String recover(Context c) {
    try {
      return planner(c).recover(System.currentTimeMillis());
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }

  static synchronized boolean fire(Context c, String token) {
    return planner(c).fire(token, System.currentTimeMillis());
  }

  static synchronized void problem(Context c, String message) {
    try {
      Journal journal = new Journal(c);
      Planner.State state = journal.load();
      state.note = state.repeat == null ? message : message + " Check the next repeat and restore if needed.";
      journal.save(state);
    } catch (RuntimeException ignored) {
      /* Status reports a storage error on next open. */
    }
  }

  static final class Snapshot {
    final boolean active;
    final boolean calendarLinked, repeating, needsAttention;
    final long wakeMillis;
    final String statusText;

    Snapshot(Planner.State s, String statusText) {
      active = s.active();
      calendarLinked = active && !s.event.equals("manual") && !s.event.isEmpty();
      repeating = s.repeat != null;
      needsAttention = !s.note.isEmpty() || !s.cleanup.isEmpty();
      wakeMillis = active ? s.wake : 0L;
      this.statusText = statusText;
    }
  }

  static synchronized Snapshot snapshot(Context c) {
    String text = status(c);
    try {
      return new Snapshot(new Journal(c).load(), text);
    } catch (RuntimeException failure) {
      return new Snapshot(new Planner.State(), text);
    }
  }

  static synchronized String status(Context c) {
    try {
      Planner.State s = new Journal(c).load();
      if (!s.cleanup.isEmpty()) return "Interrupted update. Tap Restore to reconcile the device.";
      if (!s.active()) return s.note.isEmpty() ? "No alarm scheduled." : s.note;
      String time =
          Instant.ofEpochMilli(s.wake)
              .atZone(ZoneId.systemDefault())
              .format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy · HH:mm:ss z"));
      if (s.repeat != null) {
        Repeat rule = s.repeat;
        time = "Pickup: " + Repeat.describe(rule.days, Locale.getDefault()) + " · "
            + rule.time + " " + rule.zone + " · wake " + rule.leadMinutes + " min before.\nWake: " + time;
      }
      if (!AndroidClock.ready(c))
        return time + " · Not protected. Check notification and exact alarm access, then restore. Keep a backup.";
      if (s.wake <= System.currentTimeMillis())
        return time + " · Wake time passed. Verify delivery.";
      if (!s.note.isEmpty()) return time + " · " + s.note;
      AlarmManager.AlarmClockInfo next = c.getSystemService(AlarmManager.class).getNextAlarmClock();
      PendingIntent expected =
          PendingIntent.getActivity(
              c,
              0,
              new Intent(c, MainActivity.class)
                  .setData(Uri.fromParts(AndroidClock.SCHEME, s.token, null)),
              PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
      if (next != null
          && next.getTriggerTime() == s.wake
          && expected != null
          && expected.equals(next.getShowIntent()))
        return time + " · Confirmed as Android’s next alarm.";
      return time
          + " · Requested, not independently verified. Android shows only the next alarm. Keep a"
          + " backup.";
    } catch (RuntimeException failure) {
      return FAILURE;
    }
  }
}
