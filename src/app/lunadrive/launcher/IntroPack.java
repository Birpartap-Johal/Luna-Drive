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
    limit (896x504, 15fps, q42) and the v1.6.28 crossfade blend
    ghosted checker dots across the car. The HQ pack — 1280x720,
    24fps, q62 individual WebP frames, drawn sharp with NO blend —
    is too large for the APK channel, so it lives in the repo as
    packs/*.zip.b64 and is fetched once, only on an explicit tap
    (Update Luna Drive or Preview welcome intro, hotspot on),
    then cached in filesDir across updates. Bundled frames remain
    the offline fallback: no pack, no internet, no problem — the
    intro still plays, just at bundled quality. */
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
        return new File(new File(c.getFilesDir(), "intro_hq"), dirName(style));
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
            HttpURLConnection h = (HttpURLConnection) new URL(
                    BASE + name + "?t=" + System.currentTimeMillis()).openConnection();
            h.setConnectTimeout(20000); h.setReadTimeout(30000);
            h.setUseCaches(false);
            h.setRequestProperty("Cache-Control", "no-cache");
            h.setRequestProperty("User-Agent", "LunaDrive");
            h.setRequestProperty("Accept-Encoding", "identity");
            h.setRequestProperty("Accept", "application/vnd.github.raw");
            try {
                if (h.getResponseCode() != 200) throw new IOException("GitHub " + h.getResponseCode());
                int all = h.getContentLength();
                if (all <= 0 || all > 12_000_000) throw new IOException("Bad pack size " + all);
                try (InputStream in = java.util.Base64.getMimeDecoder().wrap(h.getInputStream());
                     OutputStream out = new FileOutputStream(tmpZip)) {
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                }
            } finally { h.disconnect(); }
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
