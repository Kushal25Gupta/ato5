package app.fivemore.alarm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** One bounded ringing session; stopService and notification dismissal both tear it down. */
public final class RingService extends Service {
  private static final String CHANNEL = "ringing";
  private static final String DISMISS = "app.fivemore.alarm.DISMISS";
  private static final int ICON = android.R.drawable.ic_lock_idle_alarm;
  private static final long LIMIT_MS = 5 * 60 * 1000L;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final Runnable timeout = this::stopSelf;
  private Ringtone tone;
  private PowerManager.WakeLock wakeLock;

  static boolean channelEnabled(Context context) {
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
    if (channel == null) {
      channel = new NotificationChannel(CHANNEL, "Alarms", NotificationManager.IMPORTANCE_HIGH);
      channel.setSound(null, null); // Playback is managed separately on the alarm stream.
      manager.createNotificationChannel(channel);
      channel = manager.getNotificationChannel(CHANNEL);
    }
    return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
  }

  private Notification notification() {
    PendingIntent dismiss =
        PendingIntent.getService(
            this,
            0,
            new Intent(this, RingService.class).setAction(DISMISS),
            PendingIntent.FLAG_IMMUTABLE);
    PendingIntent open =
        PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Builder(this, CHANNEL)
        .setSmallIcon(ICON)
        .setContentTitle("Alarm ringing")
        .setCategory(Notification.CATEGORY_ALARM)
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        .setOngoing(true)
        .setContentIntent(open)
        .setDeleteIntent(dismiss)
        .addAction(
            new Notification.Action.Builder(Icon.createWithResource(this, ICON), "Dismiss", dismiss)
                .build())
        .build();
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    if (intent == null || DISMISS.equals(intent.getAction())) {
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    try {
      channelEnabled(this);
      startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
      if (tone != null) return START_NOT_STICKY;
      wakeLock =
          getSystemService(PowerManager.class)
              .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FiveMore:Ring");
      wakeLock.acquire(LIMIT_MS + 5000L);
      handler.postDelayed(timeout, LIMIT_MS);
      tone =
          RingtoneManager.getRingtone(
              this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM));
      if (tone == null) throw new IllegalStateException("No alarm tone");
      tone.setAudioAttributes(
          new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
      tone.setLooping(true);
      tone.play();
      if (!tone.isPlaying()) throw new IllegalStateException("Playback unavailable");
    } catch (RuntimeException failure) {
      stopSelf();
      Coordinator.problem(this, "Alarm could not ring. Check alarm sound and volume.");
    }
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy() {
    handler.removeCallbacks(timeout);
    try {
      if (tone != null) tone.stop();
    } finally {
      if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
      stopForeground(STOP_FOREGROUND_REMOVE);
      super.onDestroy();
    }
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
