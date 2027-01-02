package app.lunadrive.launcher;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** v1.6.57 tiny SurfaceView hardware-video test (Johal, 2 Jan 2027):
    plays the Vanish disappearance MP4 fullscreen via SurfaceView +
    MediaPlayer hardware decode, tap to exit, auto-exit at end.
    Test only — no intro path uses this. The MP4 is fetched once
    from the repo (hotspot on) and cached, keeping the APK inside
    the updater size limit. Results land in Settings > Intro
    diagnostic (INTRO section) for a screenshot: if the picture
    shows and rendering-start logs, hardware video composites on
    the Topway; black/purple = it does not. */
public final class SurfaceTestActivity extends Activity implements SurfaceHolder.Callback {
    private static final String VIDEO_URL =
            "https://raw.githubusercontent.com/Birpartap-Johal/Luna-Drive/main/assets-b64/vanish_test.mp4.b64";
    private MediaPlayer player;
    private SurfaceHolder holder;
    private File videoFile;
    private long startWall;
    private boolean prepared, finished;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        SurfaceView view = new SurfaceView(this);
        view.setBackgroundColor(Color.BLACK);
        view.getHolder().addCallback(this);
        view.setOnClickListener(v -> finishTest("tap"));
        setContentView(view);
        startWall = SystemClock.elapsedRealtime();
        Diag.log("SurfaceTest start");
        new Thread(this::fetchVideo, "surface-test-fetch").start();
    }

    private void fetchVideo() {
        try {
            File f = new File(getCacheDir(), "vanish_test.mp4");
            if (!f.exists() || f.length() < 10000) {
                Diag.log("SurfaceTest downloading video (hotspot on)");
                HttpURLConnection c = (HttpURLConnection) new URL(VIDEO_URL).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                byte[] mp4 = Base64.decode(out.toByteArray(), Base64.DEFAULT);
                try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(mp4); }
                Diag.log("SurfaceTest video downloaded " + mp4.length + " bytes at "
                        + (SystemClock.elapsedRealtime() - startWall) + "ms");
            } else {
                Diag.log("SurfaceTest video cached " + f.length() + " bytes");
            }
            videoFile = f;
            runOnUiThread(this::maybePlay);
        } catch (Throwable e) {
            Diag.log("SurfaceTest download failed (hotspot?): " + e);
            runOnUiThread(() -> finishTest("download-failed"));
        }
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        holder = h;
        Diag.log("SurfaceTest surfaceCreated " + h.getSurfaceFrame().width()
                + "x" + h.getSurfaceFrame().height()
                + " at " + (SystemClock.elapsedRealtime() - startWall) + "ms");
        maybePlay();
    }

    private void maybePlay() {
        if (finished || holder == null || videoFile == null || player != null) return;
        try {
            player = new MediaPlayer();
            player.setDataSource(videoFile.getAbsolutePath());
            player.setSurface(holder.getSurface());
            player.setOnPreparedListener(mp -> {
                prepared = true;
                Diag.log("SurfaceTest prepared " + mp.getVideoWidth() + "x" + mp.getVideoHeight()
                        + " dur=" + mp.getDuration() + "ms at "
                        + (SystemClock.elapsedRealtime() - startWall) + "ms");
                mp.start();
            });
            player.setOnInfoListener((mp, what, extra) -> {
                // 3 = MEDIA_INFO_VIDEO_RENDERING_START: first frame on screen.
                Diag.log("SurfaceTest info what=" + what + " extra=" + extra
                        + " at " + (SystemClock.elapsedRealtime() - startWall) + "ms");
                return true;
            });
            player.setOnCompletionListener(mp -> finishTest("complete"));
            player.setOnErrorListener((mp, what, extra) -> {
                Diag.log("SurfaceTest ERROR what=" + what + " extra=" + extra);
                finishTest("error");
                return true;
            });
            player.prepareAsync();
        } catch (Throwable e) {
            Diag.log("SurfaceTest setup failed: " + e);
            finishTest("setup-failed");
        }
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int ht) {
        Diag.log("SurfaceTest surfaceChanged " + w + "x" + ht);
    }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        Diag.log("SurfaceTest surfaceDestroyed prepared=" + prepared);
        release();
    }

    private void finishTest(String why) {
        if (finished) return;
        finished = true;
        Diag.log("SurfaceTest finish why=" + why + " prepared=" + prepared
                + " total=" + (SystemClock.elapsedRealtime() - startWall) + "ms");
        release();
        finish();
    }

    private void release() {
        if (player != null) {
            try { player.release(); } catch (RuntimeException ignored) {}
            player = null;
        }
    }

    @Override protected void onDestroy() {
        release();
        super.onDestroy();
    }
}
