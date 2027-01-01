package app.lunadrive.launcher;

import android.content.Context;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Hidden music diagnostics (Settings > Music diagnostics, or hold the song title).
    No pop-ups: lines are only shown on that screen, for a screenshot. */
final class Diag {
    private static final int MAX = 60;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static Context app;
    private static long lastTwReply; private static int twSuppressed;
    private static long lastCommit;

    static synchronized void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        String saved = Store.prefs(app).getString("diag", "");
        if (!saved.isEmpty()) for (String l : saved.split("\n")) LINES.addLast(l);
        while (LINES.size() > MAX) LINES.removeFirst();
    }

    static synchronized void log(String s) {
        // TWUtil replies can spam dozens of lines and evict the useful press
        // lines: keep at most one every 5 s, summarising the rest.
        if (s.startsWith("TW reply")) {
            long now = System.currentTimeMillis();
            if (now - lastTwReply < 5000) { twSuppressed++; return; }
            if (twSuppressed > 0) { s += " (+" + twSuppressed + " more TW replies suppressed)"; twSuppressed = 0; }
            lastTwReply = now;
        }
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(new Date(Store.now())) + " " + s;
        LINES.addLast(line);
        while (LINES.size() > MAX) LINES.removeFirst();
        // commit, not apply: power can vanish without warning, and the last
        // lines are exactly the ones that matter after a sudden cut.
        // v1.6.44: sync commit on EVERY line stalled intro decode
        // (GPS watchdog + drift logs mid-video). Commit at most
        // every 5s; apply() otherwise (still persisted async).
        // v1.6.48: no prefs I/O at all while intro plays; lines
        // stay in memory and the next post-intro log persists them.
        if (app != null && !Welcome.introBusy()) {
            long nowMs = System.currentTimeMillis();
            android.content.SharedPreferences.Editor e =
                    Store.prefs(app).edit().putString("diag", String.join("\n", LINES));
            if (nowMs - lastCommit > 5000) { lastCommit = nowMs; e.commit(); } else e.apply();
        }
    }

    // v1.6.49: Intro diagnostic sections separate (Johal):
    // GPS lines no longer bury intro lines in screenshots.
    static synchronized String sectionText(boolean gps) {
        StringBuilder b = new StringBuilder();
        for (String l : LINES) {
            boolean isGps = l.contains(" GPS ") || l.contains("GPS watchdog") || l.contains("GPS listen");
            if (isGps == gps) { if (b.length() > 0) b.append('\n'); b.append(l); }
        }
        return b.length() == 0 ? "Nothing yet." : b.toString();
    }
    static synchronized String text() {
        return LINES.isEmpty() ? "Nothing yet. Tap play, next or previous on the music panel, then come back here."
                : String.join("\n", LINES);
    }
}
