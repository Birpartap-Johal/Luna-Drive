package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Process;
import android.os.SystemClock;
import android.os.PowerManager;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Crystal-clear intro frames (v1.6.29, Johal: low-bitrate dots).
    The bundled frames are capped by the updater/GitHub push size
    limit (896x504, 15fps, q42). v1.6.30 (Johal: still not crisp,
    check the real cause): his 1920x1080 sources were downscaled
    to 1280x720 then UPSCALED by the 1280x800 screen (cover-fit
    1422x800, bilinear) — measured 62% of source sharpness. The
    HQ pack is now EXACT 1280x800 (centre crop 1728x1080 from
    the 1080p source — aspect preserved, car never stretched —
    Lanczos downscale, mild unsharp, WebP q82, 24fps), drawn 1:1
    with no runtime scaling/filtering. Too large for the APK
    channel, so it lives in the repo as packs/*.zip.b64, fetched
    once only on an explicit tap (Update Luna Drive or the
    Settings crystal-clear row, hotspot on — never during a
    playing intro), cached in filesDir/intro_hq2 across updates
    (v2 dir: a v1.6.29 1280x720 cache can never be mistaken for
    these frames, and rollback keeps its own cache). Bundled
    frames remain the offline fallback. */
final class IntroPack {
    static final int HQ_FPS = 24;
    private static final String BASE =
            "https://api.github.com/repos/Birpartap-Johal/Luna-Drive/contents/packs/";
    private static volatile boolean fetching;
    private static volatile boolean preparingFast;
    private static final int JPEG_QUALITY = 97;
    private static final long MIN_FREE_BYTES = 120L * 1024 * 1024;

    // Lossy WebP -> high-quality, same-size JPEG cache, generated once on
    // idle home. JPEG is substantially cheaper to decode; the original
    // HQ pack remains untouched and is always the per-frame fallback.
    private static File fastDir(Context c, int style) {
        return new File(new File(c.getFilesDir(), "intro_fast_j97_v1"), dirName(style));
    }
    static boolean fastReady(Context c, int style) {
        return ready(c, style) && new File(fastDir(c, style), "complete").isFile();
    }
    static File fastFrame(Context c, int style, int idx) {
        return new File(fastDir(c, style), String.format(java.util.Locale.ROOT, "f%03d.jpg", idx + 1));
    }
    static synchronized void prepareFastAsync(Context any) {
        if (preparingFast || fetching) return;
        Context c = any.getApplicationContext();
        int preferred = Logic.introStyle(Store.prefs(c).getInt("intro style", Logic.INTRO_CURRENT));
        int first = preferred == Logic.INTRO_VANISH ? Logic.INTRO_VANISH : Logic.INTRO_CURRENT;
        int second = first == Logic.INTRO_VANISH ? Logic.INTRO_CURRENT : Logic.INTRO_VANISH;
        if ((!ready(c, first) || fastReady(c, first)) &&
                (!ready(c, second) || fastReady(c, second))) return;
        preparingFast = true;
        Thread worker = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                SystemClock.sleep(2000);
                prepareFast(c, first);
                prepareFast(c, second);
            } catch (Throwable e) {
                Diag.log("Intro fast cache failed, original kept: " + e);
            } finally {
                synchronized (IntroPack.class) { preparingFast = false; }
            }
        }, "intro-fast-cache");
        worker.start();
    }

    private static void prepareFast(Context c, int style) throws IOException {
        if (!ready(c, style) || fastReady(c, style)) return;
        File d = fastDir(c, style);
        if (!d.isDirectory() && !d.mkdirs()) return;
        int count = style == Logic.INTRO_VANISH ? 216 : 168;
        PowerManager power = c.getSystemService(PowerManager.class);
        for (int i = 0; i < count; i++) {
            // Do not compete with any greeting or pack download. At most
            // one already-started frame can overlap a new wake.
            while (Welcome.introBusy() || Welcome.hasPendingAnim() || fetching ||
                    (power != null && !power.isInteractive())) SystemClock.sleep(250);
            if (d.getUsableSpace() < MIN_FREE_BYTES) {
                Diag.log("Intro fast cache deferred: low storage");
                return;
            }
            File dest = fastFrame(c, style, i);
            if (dest.isFile() && dest.length() > 0) continue; // resume interrupted preparation
            File src = frame(c, style, i);
            if (src == null) return;
            Bitmap b = BitmapFactory.decodeFile(src.getPath());
            if (b == null) return;
            File tmp = new File(d, dest.getName() + ".tmp");
            try {
                if (b.getWidth() != 1280 || b.getHeight() != 800) return;
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    if (!b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out))
                        throw new IOException("JPEG encode failed");
                }
                if (!tmp.renameTo(dest)) throw new IOException("JPEG cache rename");
            } finally {
                b.recycle(); // private cache-generation bitmap, never published
                tmp.delete();
            }
            SystemClock.sleep(30); // yield to the normal home UI
        }
        File marker = new File(d, "complete.tmp");
        try (FileOutputStream out = new FileOutputStream(marker)) { out.write(1); }
        if (!marker.renameTo(new File(d, "complete"))) throw new IOException("cache marker rename");
        Diag.log("Intro fast cache ready " + dirName(style) + " " + count + " frames");
    }

    private IntroPack() {}

    static String dirName(int style) {
        return style == Logic.INTRO_VANISH ? "intro_vanish" : "intro_current";
    }

    private static File dir(Context c, int style) {
        return new File(new File(c.getFilesDir(), "intro_hq2"), dirName(style));
    }

    /** Frame file if the HQ pack for this style is complete, else null. */
    static File frame(Context c, int style, int idx) {
        File d = dir(c, style);
        if (!new File(d, "complete").exists()) return null;
        File f = new File(d, String.format(java.util.Locale.ROOT, "f%03d.webp", idx + 1));
        return f.exists() ? f : null;
    }

    static boolean ready(Context c, int style) {
        return new File(dir(c, style), "complete").exists();
    }

    static boolean fetching() { return fetching; }

    /** Settings row value (v1.6.30): Johal can see whether the
        crystal-clear pack actually loaded — before, a missing
        pack silently meant bundled quality, Vanish looking worse
        because its pack is larger and landed later. */
    static String statusLabel(Context c) {
        boolean cur = ready(c, Logic.INTRO_CURRENT), van = ready(c, Logic.INTRO_VANISH);
        if (cur && van) return fastReady(c, Logic.INTRO_CURRENT) && fastReady(c, Logic.INTRO_VANISH)
                ? "Ready (optimized)" : preparingFast ? "Optimizing..." : "Ready";
        if (fetching) return "Downloading\u2026";
        if (cur || van) return "Half \u2014 tap";
        return "Download";
    }

    /** Fetch both packs in the background (explicit tap only).
        Safe to call repeatedly; no-op when complete or running. */
    static void ensureAsync(Context any) {
        Context c = any.getApplicationContext();
        if (fetching) return;
        if (ready(c, Logic.INTRO_CURRENT) && ready(c, Logic.INTRO_VANISH)) return;
        fetching = true;
        new Thread(() -> {
            try {
                fetch(c, Logic.INTRO_CURRENT);
                fetch(c, Logic.INTRO_VANISH);
            } finally { fetching = false; prepareFastAsync(c); }
        }, "intro-pack").start();
    }

    private static void fetch(Context c, int style) {
        if (ready(c, style)) return;
        String name = dirName(style) + "_hq.zip.b64";
        File tmpZip = new File(c.getCacheDir(), name + ".zip");
        try {
            // Pack is split in two repo files (.1/.2): a single
            // 7-9MB snapshot push hit GitHub HTTP 413 (v1.6.30).
            // Parts are base64 text split on a line boundary;
            // decode each and append to the zip in order.
            try (OutputStream out = new FileOutputStream(tmpZip)) {
                for (int part = 1; part <= 2; part++) {
                    HttpURLConnection h = (HttpURLConnection) new URL(
                            BASE + name + "." + part + "?t=" + System.currentTimeMillis()).openConnection();
                    h.setConnectTimeout(20000); h.setReadTimeout(30000);
                    h.setUseCaches(false);
                    h.setRequestProperty("Cache-Control", "no-cache");
                    h.setRequestProperty("User-Agent", "LunaDrive");
                    h.setRequestProperty("Accept-Encoding", "identity");
                    h.setRequestProperty("Accept", "application/vnd.github.raw");
                    try {
                        if (h.getResponseCode() != 200) throw new IOException("GitHub " + h.getResponseCode());
                        int all = h.getContentLength();
                        if (all <= 0 || all > 6_000_000) throw new IOException("Bad pack part size " + all);
                        try (InputStream in = java.util.Base64.getMimeDecoder().wrap(h.getInputStream())) {
                            byte[] buf = new byte[65536];
                            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                        }
                    } finally { h.disconnect(); }
                }
            }
            File d = dir(c, style);
            File staging = new File(d.getParentFile(), dirName(style) + ".tmp");
            deleteTree(staging);
            if (!staging.mkdirs()) throw new IOException("mkdir pack");
            int count = 0;
            try (ZipInputStream zin = new ZipInputStream(new FileInputStream(tmpZip))) {
                ZipEntry e;
                byte[] buf = new byte[65536];
                while ((e = zin.getNextEntry()) != null) {
                    String n = new File(e.getName()).getName(); // no path escape
                    if (!n.matches("f\\d{3}\\.webp")) continue;
                    try (OutputStream out = new FileOutputStream(new File(staging, n))) {
                        for (int r; (r = zin.read(buf)) > 0; ) out.write(buf, 0, r);
                    }
                    count++;
                }
            }
            int want = style == Logic.INTRO_VANISH ? 216 : 168;
            if (count != want) throw new IOException("Pack frames " + count + "/" + want);
            // Exact-native guard: a stale/wrong pack (e.g. the
            // v1.6.29 1280x720 set) must never be marked complete.
            android.graphics.BitmapFactory.Options bo = new android.graphics.BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(new File(staging, "f001.webp").getPath(), bo);
            if (bo.outWidth != 1280 || bo.outHeight != 800)
                throw new IOException("Pack frame size " + bo.outWidth + "x" + bo.outHeight);
            new FileOutputStream(new File(staging, "complete")).close();
            deleteTree(d);
            if (!staging.renameTo(d)) throw new IOException("pack rename");
            Diag.log("IntroPack " + dirName(style) + " HQ ready (" + count + " frames)");
        } catch (Exception e) {
            Diag.log("IntroPack " + dirName(style) + " fetch failed: " + e
                    + " (bundled frames stay)");
        } finally { tmpZip.delete(); }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
