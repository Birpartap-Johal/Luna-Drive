package app.lunadrive.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Ignition on with a full reboot: bring Luna Drive to the front and greet,
    without waiting for Johal to press a button. Sleep-wake (no reboot) is
    handled by Welcome's screen-on receiver. */
public class Boot extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Welcome.onBoot(c.getApplicationContext(), i == null ? "boot" : i.getAction());
    }
}
