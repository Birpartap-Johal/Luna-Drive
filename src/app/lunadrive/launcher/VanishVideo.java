package app.lunadrive.launcher;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.SystemClock;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Native decoder for Vanish only. A hardware sibling of the software
 * WelcomeAnim, never drawn manually into its canvas. All state is UI-thread owned. */
final class VanishVideo implements TextureView.SurfaceTextureListener {
    final TextureView view;
    private final FrameLayout parent;
    private MediaPlayer player;
    private Surface surface;
    boolean prepared, started, completed, failed, closed, paused;
    int updates, duration = 9000;
    long startedAt, lastUpdate, maxGap;
    private long lastTimestamp;
    String failure = "";
    private int videoW, videoH;

    VanishVideo(FrameLayout parent) {
        this.parent = parent;
        view = new TextureView(parent.getContext());
        view.setOpaque(true);
        view.setClickable(false);
        view.setFocusable(false);
        // Keep a real, visible hardware layer below the opaque logo while preparing.
        view.setElevation(23f);
        view.setSurfaceTextureListener(this);
        parent.addView(view, new FrameLayout.LayoutParams(-1, -1));
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        if (closed || failed) return;
        try {
            surface = new Surface(st);
            Context c = view.getContext();
            MediaPlayer mp = new MediaPlayer();
            player = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            try (AssetFileDescriptor fd = c.getResources().openRawResourceFd(R.raw.vanish_video)) {
                if (fd == null) throw new IllegalStateException("missing bundled video");
                mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            }
            mp.setSurface(surface);
            mp.setVolume(0f, 0f);
            mp.setOnVideoSizeChangedListener((p, vw, vh) -> {
                if (p == player && !closed) { videoW = vw; videoH = vh; crop(); }
            });
            mp.setOnPreparedListener(p -> {
                if (p != player || closed || failed) return;
                videoW = p.getVideoWidth(); videoH = p.getVideoHeight();
                duration = p.getDuration();
                if (videoW <= 0 || videoH <= 0 || duration <= 0) { fail("invalid video metadata"); return; }
                crop();
                prepared = true;
                Diag.log("VanishTexture prepared " + videoW + "x" + videoH + " duration=" + duration);
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (p == player && !closed) fail("player " + what + "/" + extra);
                return true;
            });
            mp.setOnCompletionListener(p -> {
                if (p == player && !closed && !failed) completed = true;
            });
            mp.prepareAsync();
        } catch (Exception e) { fail("prepare " + e); }
    }
    private void crop() {
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0 || videoW <= 0 || videoH <= 0) return;
        float scale = Math.max(w / (float) videoW, h / (float) videoH);
        Matrix matrix = new Matrix();
        matrix.setScale(videoW * scale / w, videoH * scale / h, w / 2f, h / 2f);
        view.setTransform(matrix);
    }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) { crop(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        if (!closed && !completed) fail("surface lost");
        return true;
    }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {
        long timestamp = st.getTimestamp();
        if (closed || failed || !started || paused || timestamp == 0 || timestamp == lastTimestamp) return;
        lastTimestamp = timestamp;
        long now = SystemClock.elapsedRealtime();
        if (updates > 0) maxGap = Math.max(maxGap, now - lastUpdate);
        lastUpdate = now;
        if (updates++ == 0) {
            // First real video buffer, not simply MEDIA_INFO_RENDERING_START.
            view.setElevation(25f);
            view.setAlpha(0.01f);
            try { volume(); } catch (RuntimeException e) { fail("volume " + e); return; }
            Diag.log("VanishTexture first frame after " + (now - startedAt) + "ms");
        }
    }
    private void volume() {
        if (player == null) return;
        Context c = view.getContext();
        boolean audible = !Store.prefs(c).getBoolean("muted", false)
                && Logic.videoAudioPlays(Welcome.soundChoice(c), Welcome.choice(c));
        player.setVolume(audible ? .8f : 0f, audible ? .8f : 0f);
    }
    void start() {
        if (!prepared || started || failed || closed || paused) return;
        try {
            started = true;
            startedAt = SystemClock.elapsedRealtime();
            view.setElevation(25f);
            view.setAlpha(.01f); // visible hardware layer before first decoded buffer
            player.start();
        } catch (RuntimeException e) { fail("start " + e); }
    }
    int position() {
        if (completed) return duration;
        if (!started || failed || closed) return 0;
        try { return player.getCurrentPosition(); }
        catch (RuntimeException e) { fail("position " + e); return 0; }
    }
    void pause() {
        if (closed || failed || completed || paused) return;
        paused = true;
        if (started) try { player.pause(); } catch (RuntimeException e) { fail("pause " + e); }
    }
    void resume() {
        if (closed || failed || completed || !paused) return;
        paused = false;
        if (started) try {
            startedAt = lastUpdate = SystemClock.elapsedRealtime();
            player.start();
        } catch (RuntimeException e) { fail("resume " + e); }
    }
    void fail(String why) {
        if (closed || failed) return;
        failure = why;
        failed = true;
        close();
    }
    void close() {
        if (closed) return;
        closed = true;
        view.setAlpha(0f);
        view.setSurfaceTextureListener(null);
        if (player != null) {
            try { player.release(); } catch (RuntimeException ignored) {}
            player = null;
        }
        if (surface != null) { surface.release(); surface = null; }
        // May be called during WelcomeAnim.draw(): defer hierarchy mutation.
        parent.post(() -> { if (view.getParent() == parent) parent.removeView(view); });
        Diag.log("VanishTexture closed completed=" + completed + " updates=" + updates
                + " maxGapMs=" + maxGap + " failure=" + failure);
    }
}
