package app.lunadrive.launcher;

import android.service.notification.NotificationListenerService;

/** Exists only so Android allows reading what is playing. It never looks at a notification.
    The system binds this early (boot/wake), so it is also a reliable place to
    (re)register Welcome's screen receiver even if HomeActivity was never opened
    after the process was killed during sleep. */
public class MediaAccess extends NotificationListenerService {
    @Override public void onListenerConnected() {
        super.onListenerConnected();
        Diag.init(this);
        Diag.log("Welcome: media listener connected, ensuring screen receiver");
        Welcome.watch(getApplicationContext());
    }
}
