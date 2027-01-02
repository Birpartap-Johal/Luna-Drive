package app.lunadrive.launcher;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.nio.file.Files;

/** Isolated hardware-video compatibility test. Does not change welcome playback. */
public final class TextureTestActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final String VIDEO_URL =
            "https://raw.githubusercontent.com/Birpartap-Johal/Luna-Drive/main/assets-b64/vanish_test.mp4.b64";
    private static final int VIDEO_BYTES = 335422;
    private static final String VIDEO_SHA = "3e29279800c1cc0c93c2d7a8dc7832da999b7949dfb2af4097f877c1189ff084";
    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private TextureView texture;
    private TextView status;
    private Surface surface;
    private MediaPlayer player;
    private File video;
    private long started, firstUpdate = -1, lastUpdate = -1, largestGap;
    private int updates;
    private boolean prepared, rendering, done;
    private final Runnable timeout = () -> finishTest("timeout");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        started = SystemClock.elapsedRealtime();
        Diag.init(getApplicationContext());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(this);
        root.addView(texture, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(18);
        status.setGravity(Gravity.CENTER);
        status.setText("Preparing TextureView video test — tap to exit");
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        root.setOnClickListener(v -> finishTest("tap"));
        texture.setOnClickListener(v -> finishTest("tap"));
        status.setOnClickListener(v -> finishTest("tap"));
        setContentView(root);
        Diag.log("TextureTest start hwAccelerated=" + root.isHardwareAccelerated());
        main.postDelayed(timeout, 60000);
        new Thread(this::fetchVideo, "texture-test-fetch").start();
    }

    private boolean valid(byte[] bytes) throws Exception {
        if (bytes.length != VIDEO_BYTES) return false;
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return VIDEO_SHA.equals(hex.toString());
    }

    private void fetchVideo() {
        HttpURLConnection connection = null;
        File tmp = null;
        try {
            File file = new File(getCacheDir(), "vanish_test.mp4");
            if (!file.isFile() || file.length() != VIDEO_BYTES || !valid(Files.readAllBytes(file.toPath()))) {
                connection = (HttpURLConnection) new URL(VIDEO_URL).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = connection.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        if (out.size() > 500000) throw new IllegalStateException("unexpected video size");
                    }
                }
                byte[] bytes = Base64.decode(out.toByteArray(), Base64.DEFAULT);
                if (!valid(bytes)) throw new IllegalStateException("video checksum mismatch");
                tmp = File.createTempFile("texture-test-", ".mp4", getCacheDir());
                try (FileOutputStream fos = new FileOutputStream(tmp)) { fos.write(bytes); }
                if (!tmp.renameTo(file)) throw new IllegalStateException("cache rename failed");
            }
            runOnUiThread(() -> { if (!done) { video = file; maybePlay(); } });
        } catch (Exception e) {
            runOnUiThread(() -> { if (!done) {
                Diag.log("TextureTest download/cache error: " + e);
                status.setText("Video unavailable — turn on hotspot and retry. Tap to exit.");
                main.removeCallbacks(timeout);
                main.postDelayed(timeout, 6000);
            } });
        } finally {
            if (tmp != null) tmp.delete();
            if (connection != null) connection.disconnect();
        }
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        if (done) return;
        surface = new Surface(st);
        Diag.log("TextureTest texture available " + w + "x" + h
                + " hwAccelerated=" + texture.isHardwareAccelerated());
        maybePlay();
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        finishTest("texture-destroyed");
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {
        if (done || !prepared) return;
        long now = SystemClock.elapsedRealtime();
        if (firstUpdate < 0) {
            firstUpdate = now;
            Diag.log("TextureTest first texture update at " + (now - started) + "ms");
        }
        if (lastUpdate >= 0) largestGap = Math.max(largestGap, now - lastUpdate);
        lastUpdate = now;
        updates++;
    }

    private void maybePlay() {
        if (done || video == null || surface == null || player != null) return;
        try {
            MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setDataSource(video.getAbsolutePath());
            mp.setSurface(surface);
            mp.setOnPreparedListener(p -> {
                if (done || p != player) return;
                prepared = true;
                int w = p.getVideoWidth(), h = p.getVideoHeight();
                if (w > 0 && h > 0 && root.getWidth() > 0 && root.getHeight() > 0) {
                    float scale = Math.min(root.getWidth() / (float) w, root.getHeight() / (float) h);
                    texture.setLayoutParams(new FrameLayout.LayoutParams(
                            Math.round(w * scale), Math.round(h * scale), Gravity.CENTER));
                }
                Diag.log("TextureTest prepared " + w + "x" + h + " duration=" + p.getDuration() + "ms");
                status.setVisibility(android.view.View.GONE);
                p.start();
                main.removeCallbacks(timeout);
                main.postDelayed(timeout, p.getDuration() + 8000L);
            });
            mp.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendering = true;
                Diag.log("TextureTest info what=" + what + " extra=" + extra);
                return true;
            });
            mp.setOnCompletionListener(p -> finishTest("complete"));
            mp.setOnErrorListener((p, what, extra) -> {
                Diag.log("TextureTest error " + what + "/" + extra);
                finishTest("player-error");
                return true;
            });
            mp.prepareAsync();
        } catch (Exception e) {
            Diag.log("TextureTest setup error: " + e);
            finishTest("setup-error");
        }
    }

    private void finishTest(String why) {
        if (done) return;
        done = true;
        main.removeCallbacks(timeout);
        String result = "TextureTest finish=" + why + " prepared=" + prepared
                + " renderingStart=" + rendering + " textureUpdates=" + updates
                + " maxUpdateGapMs=" + largestGap + " totalMs=" + (SystemClock.elapsedRealtime() - started);
        Diag.log(result);
        Store.prefs(this).edit().putString("texture test result", result).apply();
        release();
        finish();
    }
    private void release() {
        if (player != null) {
            try { player.release(); } catch (RuntimeException ignored) {}
            player = null;
        }
        if (surface != null) { surface.release(); surface = null; }
    }
    @Override protected void onPause() {
        super.onPause();
        finishTest("paused");
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        done = true;
        release();
        super.onDestroy();
    }
}
