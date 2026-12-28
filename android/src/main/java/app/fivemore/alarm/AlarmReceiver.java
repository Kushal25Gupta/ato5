package app.fivemore.alarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/** Non-exported target of the exact alarm PendingIntent. */
public final class AlarmReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context context, Intent intent) {
    Uri data = intent.getData();
    if (data == null || !AndroidClock.SCHEME.equals(data.getScheme())) return;
    String token = data.getSchemeSpecificPart();
    if (token == null || token.isEmpty()) return;
    try {
      if (!Coordinator.fire(context, token)) return;
      if (context.startForegroundService(new Intent(context, RingService.class)) != null) {
        return;
      }
    } catch (RuntimeException failure) {
      // Report a generic failure below without exposing the event ID or OS details.
    }
    Coordinator.problem(context, "Alarm delivery failed. Check alarm and notification access.");
  }
}
