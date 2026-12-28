package app.fivemore.alarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** A fixed instant stays fixed across timezone changes; no live ETA or network required. */
public final class RecoveryReceiver extends BroadcastReceiver {
  @Override
  public void onReceive(Context context, Intent intent) {
    Coordinator.recover(context);
  }
}
