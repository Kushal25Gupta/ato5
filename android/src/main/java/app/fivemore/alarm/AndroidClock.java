package app.fivemore.alarm;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

/** OS boundary. Tokens are opaque event IDs, never labels or user data. */
final class AndroidClock implements Planner.Clock {
  static final String SCHEME = "fivemore-alarm";
  private final Context context;
  private final AlarmManager alarms;

  AndroidClock(Context context) {
    this.context = context.getApplicationContext();
    alarms = this.context.getSystemService(AlarmManager.class);
  }

  static boolean ready(Context context) {
    try {
      return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
              == PackageManager.PERMISSION_GRANTED
          && context.getSystemService(NotificationManager.class).areNotificationsEnabled()
          && RingService.channelEnabled(context)
          && context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    } catch (SecurityException denied) {
      return false;
    }
  }

  private PendingIntent operation(String token, int flags) {
    Intent fire =
        new Intent(context, AlarmReceiver.class).setData(Uri.fromParts(SCHEME, token, null));
    return PendingIntent.getBroadcast(context, 0, fire, PendingIntent.FLAG_IMMUTABLE | flags);
  }

  @Override
  public boolean install(String token, long wakeMillis) {
    if (!ready(context) || wakeMillis <= System.currentTimeMillis()) return false;
    PendingIntent show;
    try {
      Intent open =
          new Intent(context, MainActivity.class).setData(Uri.fromParts(SCHEME, token, null));
      show = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE);
      alarms.setAlarmClock(new AlarmManager.AlarmClockInfo(wakeMillis, show), operation(token, 0));
    } catch (SecurityException revoked) {
      return false;
    }
    // setAlarmClock returns void. Only the device's earliest alarm is readable,
    // and that snapshot may lag a replacement. No per-event receipt exists.
    try {
      AlarmManager.AlarmClockInfo next = alarms.getNextAlarmClock();
      if (next != null && show.equals(next.getShowIntent()) && next.getTriggerTime() == wakeMillis)
        return true;
      return alarms.canScheduleExactAlarms();
    } catch (SecurityException unavailable) {
      return ready(context);
    }
  }

  @Override
  public void cancel(String token) {
    PendingIntent existing = operation(token, PendingIntent.FLAG_NO_CREATE);
    if (existing != null) alarms.cancel(existing);
  }
}
