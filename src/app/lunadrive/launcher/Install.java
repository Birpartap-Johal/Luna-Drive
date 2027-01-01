package app.lunadrive.launcher;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Downloads an app and hands it to Android, which asks the driver before it installs.
 * Only after a tap, and only for two apps: a newer Luna Drive, and Open Headunit.
 */
final class Install {
    /** Johal's own update channel: raw files in his public GitHub repo.
        version.txt holds one plain version (e.g. 1.2.13); LunaDrive.apk.b64 is
        that build's APK as base64 text. Android still refuses any update not
        signed with this app's key, so the public repo cannot be abused. */
    // Via the GitHub API, not raw.githubusercontent: the raw CDN kept
    // serving the previous version for minutes after a publish, so a
    // fresh update read as "up to date" (29 Dec 2026). The API serves
    // the file as committed; tap-only checks stay far under its limits.
    private static final String BASE = "https://api.github.com/repos/Birpartap-Johal/Luna-Drive/contents/";

    /** The app that percent is about, and the session Android has of it, else -1. */
    private static String app = "";
    private static volatile int session = -1;
    /** 0 to 100 from the tap until Android answers, else -1. Shown once a second. */
    static volatile int percent = -1;
    /** Luna Drive was looked up and this is the newest. */
    static boolean newest;
    /** Android's question whether to install, until the driver has seen it, and the app it is about. */
    static Intent question;
    static String asksFor;
    /** When that question was opened, else 0. A slow display takes a while to show it, and a second tap would start over. */
    static long asked;
    /** What the driver should know, until it has been shown. */
    static String message;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private Install() {}

    static int percent(String pkg) { return pkg.equals(app) ? percent : -1; }

    /** How far Android says an install is: it has the whole file at .8, and the driver has said yes at .9. The same from Android 8 to 16. */
    private static final float WHOLE = .79f, AGREED = .85f;

    /** The driver has said yes and Android is at work. */
    static boolean running(Context c, String pkg) {
        for (PackageInstaller.SessionInfo s : c.getPackageManager().getPackageInstaller().getMySessions()) if (pkg.equals(s.getAppPackageName()) && s.getProgress() > AGREED) return true;
        return false;
    }

    static void start(Context any, String pkg) {
        if (percent >= 0) {
            if (!pkg.equals(app)) { message = "Wait until the other download has finished"; Auto.changed(); }
            return;
        }
        if (asked != 0 && SystemClock.elapsedRealtime() - asked < 5000) return;
        Context c = any.getApplicationContext();
        boolean self = pkg.equals(c.getPackageName());
        app = pkg;
        percent = 0;
        session = -1;
        newest = false;
        Auto.changed();
        new Thread(() -> {
            boolean asked = false, same = false;
            String wrong = null;
            try {
                if (running(c, pkg)) { askAgain(c, pkg, true); asked = true; }
                else {
                    if (!self) {
                        if (!askAgain(c, pkg, true)) fetch(c, pkg, Auto.FILE, Auto.SIZE, Auto.SHA256);
                        asked = true;
                    } else {
                        IntroPack.ensureAsync(c); // HQ intro pack, same explicit tap (v1.6.29)
                        String there = fetchVersion();
                        same = !Logic.newer(there, version(c));
                        Diag.init(c);
                        Diag.log("Update check: here=" + version(c) + " there=" + there + (same ? " (newest)" : " (downloading)"));
                        if (!same) {
                            askAgain(c, pkg, false);
                            fetchB64(c, pkg, fresh(BASE + "LunaDrive.apk.b64"));
                            asked = true;
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                asked = false;
                wrong = self ? "Couldn't get the update. Check the internet, the date and the free space" : "Couldn't download it. Check the internet, the date and the free space";
            }
            boolean wait = asked, done = same;
            String said = wrong;
            main.post(() -> {
                if (!wait) percent = -1;
                if (said != null) message = said;
                newest = done;
                Auto.changed();
            });
        }).start();
    }

    static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return ""; }
    }

    /** The newest version on Johal's channel, from version.txt. */
    private static String fetchVersion() throws IOException {
        HttpURLConnection h = open(fresh(BASE + "version.txt"));
        try {
            if (h.getResponseCode() != 200) throw new IOException("GitHub answered " + h.getResponseCode());
            try (InputStream in = h.getInputStream()) {
                java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[64];
                for (int n; (n = in.read(b)) > 0 && all.size() < 64; ) all.write(b, 0, n);
                String v = all.toString(java.nio.charset.StandardCharsets.US_ASCII.name()).trim();
                if (!v.matches("\\d{1,6}(\\.\\d{1,6}){0,3}")) throw new IOException("Bad version file: " + v);
                return v;
            }
        } finally {
            h.disconnect();
        }
    }

    /** Downloads the base64 APK to cache (percent shown), decodes it, then
        hands the exact-size file to the installer session. */
    private static void fetchB64(Context c, String pkg, String url) throws IOException {
        File b64 = new File(c.getCacheDir(), "update.apk.b64");
        File apk = new File(c.getCacheDir(), "update.apk");
        try {
            HttpURLConnection h = open(url);
            try {
                if (h.getResponseCode() != 200) throw new IOException("GitHub answered " + h.getResponseCode());
                int all = h.getContentLength();
                if (all <= 0 || all > 20_000_000) throw new IOException("Bad size " + all);
                try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(b64)) {
                    byte[] buf = new byte[65536];
                    int done = 0;
                    for (int n; (n = in.read(buf)) > 0; ) {
                        out.write(buf, 0, n);
                        done += n;
                        percent = Math.min(99, (int) (done * 100L / all));
                    }
                    if (done != all) throw new IOException("Short download " + done + "/" + all);
                }
            } finally {
                h.disconnect();
            }
            try (InputStream in = java.util.Base64.getMimeDecoder().wrap(new FileInputStream(b64));
                 OutputStream out = new FileOutputStream(apk)) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            } catch (IllegalArgumentException e) {
                throw new IOException("Update file is not valid base64");
            }
            long size = apk.length();
            if (size < 10000) throw new IOException("Update file too small: " + size);
            try (InputStream in = new FileInputStream(apk)) {
                if (in.read() != 'P' || in.read() != 'K') throw new IOException("Update file is not an APK");
            }
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (pi == null || !pkg.equals(pi.packageName)) throw new IOException("Update APK is for another app");
            percent = 99;
            installFile(c, pkg, apk, (int) size);
        } finally {
            b64.delete();
            apk.delete();
        }
    }

    /** Streams a local file of known size into an installer session and commits. */
    private static void installFile(Context c, String pkg, File file, int size) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        int id = -1;
        try {
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(pkg);
            p.setSize(size);
            id = installer.createSession(p);
            try (PackageInstaller.Session s = installer.openSession(id)) {
                try (InputStream in = new FileInputStream(file); OutputStream out = s.openWrite("app", 0, size)) {
                    Logic.copyExactly(in, out, size, null, n -> { });
                    s.fsync(out);
                }
                commit(c, s, id, pkg);
                id = -1;
            }
        } finally {
            if (id >= 0) installer.abandonSession(id);
        }
    }

    /** GitHub's raw CDN caches for minutes, which once made a fresh update
        read as "up to date". A unique query on each tap-only check bypasses
        that cache. Nothing checks on wake; only the Update row calls this. */
    private static String fresh(String url) { return url + "?t=" + System.currentTimeMillis(); }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(20000);
        h.setReadTimeout(20000);
        h.setUseCaches(false);
        h.setRequestProperty("Cache-Control", "no-cache");
        h.setRequestProperty("User-Agent", "LunaDrive"); // Else Android sends the display's model.
        h.setRequestProperty("Accept-Encoding", "identity"); // Else the size may be missing.
        if (url.startsWith("https://api.github.com/")) h.setRequestProperty("Accept", "application/vnd.github.raw");
        return h;
    }

    /** True if Android has the whole file already, because its question was closed: it asks again, and nothing is downloaded twice. Anything else left over is thrown away. */
    private static boolean askAgain(Context c, String pkg, boolean keep) {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : installer.getMySessions()) {
            if (!pkg.equals(old.getAppPackageName())) continue;
            try {
                if (keep && old.getProgress() > WHOLE) {
                    try (PackageInstaller.Session s = installer.openSession(old.getSessionId())) { commit(c, s, old.getSessionId(), pkg); }
                    return true;
                }
                installer.abandonSession(old.getSessionId()); // It still takes up space.
            } catch (IOException | RuntimeException e) { /* Already gone. */ }
        }
        return false;
    }

    /** Android's answers come to the receiver below, which reads the app from the action. */
    private static void commit(Context c, PackageInstaller.Session s, int id, String pkg) {
        session = id;
        if (pkg.equals(c.getPackageName())) Store.prefs(c).edit().putBoolean("updating", true).commit(); // Android stops this app without warning.
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0); // Android writes its answer into it.
        s.commit(PendingIntent.getBroadcast(c, 0, new Intent(c, Answer.class).setAction(pkg), flags).getIntentSender());
    }

    /** With a sum, only that exact file goes to Android. A size of 0 means the one GitHub gives. */
    private static void fetch(Context c, String pkg, String url, int size, String sha256) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        HttpURLConnection h = open(url);
        int id = -1;
        try (InputStream in = h.getInputStream()) {
            int all = size > 0 ? size : h.getContentLength();
            if (all <= 0) throw new IOException("No size");
            PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(pkg);
            p.setSize(all);
            id = installer.createSession(p);
            try (PackageInstaller.Session s = installer.openSession(id)) {
                try (OutputStream out = s.openWrite("app", 0, all)) {
                    Logic.copyExactly(in, out, all, sha256, n -> percent = n);
                    s.fsync(out);
                }
                commit(c, s, id, pkg);
                id = -1;
            }
        } finally {
            h.disconnect();
            if (id >= 0) installer.abandonSession(id);
        }
    }

    /** Android's answers while installing, and its notice after an update of Luna Drive. Not exported, so no other app can send one. */
    public static final class Answer extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) { updated(c); return; }
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            boolean now = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) == session; // Else it is about the other app, or a leftover that was thrown away.
            if (now) { percent = -1; asked = 0; }
            boolean self = c.getPackageName().equals(i.getAction());
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                question = i.getParcelableExtra(Intent.EXTRA_INTENT);
                asksFor = i.getAction();
            } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                message = status == PackageInstaller.STATUS_FAILURE_STORAGE ? "Not enough free space. Remove an app or some files and try again" : self ? "This display didn't install the update. Check Music diagnostics, then try Update again" : "This display didn't install it. The page under How to connect has other ways";
            }
            Auto.changed();
        }

        /** Runs in the new version. Up to Android 9 another home screen may have come up while this one was being replaced. */
        private static void updated(Context c) {
            message = "Luna Drive is now version " + version(c);
            boolean asked = Store.prefs(c).getBoolean("updating", false);
            Store.prefs(c).edit().remove("updating").apply();
            if (asked && Build.VERSION.SDK_INT < 29) {
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ResolveInfo r = c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
                // Android opens a named screen as an ordinary app. As the home screen it must stay unnamed, or there would be two of it.
                if (r == null || !r.activityInfo.packageName.equals(c.getPackageName())) home.setClass(c, HomeActivity.class);
                c.startActivity(home);
            }
            Auto.changed();
        }
    }
}
