package app.lunadrive.launcher;

import android.content.Context;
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
        if (cur && van) return "Ready";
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
            } finally { fetching = false; }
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
