package app.lunadrive.launcher;

import android.app.Activity;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;

/** v1.6.57 tiny SurfaceView hardware-video test (Johal, 2 Jan 2027):
    plays the Vanish disappearance MP4 fullscreen via SurfaceView +
    MediaPlayer hardware decode, tap to exit, auto-exit at end.
    Test only — no intro path uses this. Results land in
    Settings > Intro diagnostic (INTRO section) for a screenshot:
    if the picture shows and rendering-start logs, hardware video
    composites on the Topway; black/purple = it does not. */
public final class SurfaceTestActivity extends Activity implements SurfaceHolder.Callback {
    private MediaPlayer player;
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
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        Diag.log("SurfaceTest surfaceCreated " + holder.getSurfaceFrame().width()
                + "x" + holder.getSurfaceFrame().height()
                + " at " + (SystemClock.elapsedRealtime() - startWall) + "ms");
        try {
            player = new MediaPlayer();
            AssetFileDescriptor afd = getResources().openRawResourceFd(R.raw.vanish_test);
            player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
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

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
        Diag.log("SurfaceTest surfaceChanged " + w + "x" + h);
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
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
