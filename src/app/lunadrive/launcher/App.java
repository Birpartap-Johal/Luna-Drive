package app.lunadrive.launcher;

import android.app.Application;

/** Process entry (v1.6.37): register the screen receiver as early
    as the process exists, whichever component Android started us
    for. The dynamic SCREEN_ON receiver dies with the process;
    registering only from HomeActivity meant a process restarted
    by the system during a long sleep could miss the wake. */
public class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Diag.init(this);
        Welcome.migrate(this);
        Welcome.watch(getApplicationContext());
    }
}
