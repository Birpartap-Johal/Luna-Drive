package app.lunadrive.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.BitmapFactory;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.audiofx.Visualizer;
import android.media.session.MediaController;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import java.util.Locale;

/** Full-screen music player: four in-player themes, navigation palette sets opening theme. */
public class MusicActivity extends Activity {
    private static final int RECORD = 7;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Media media;
    private PlayerView view;
    private Visualizer visualizer;
    private boolean resumed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        overridePendingTransition(0, 0);
        getWindow().setWindowAnimations(0);
        hideBars();
        media = new Media(this, () -> { if (view != null) view.snapshotDirty = true; });
        view = new PlayerView();
        setContentView(view);
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        hideBars();
        media.start();
        view.showControls();
        view.startLoop();
        maybeVisualizer();
    }

    @Override protected void onPause() {
        resumed = false;
        view.stopLoop();
        stopVisualizer(); stopMic();
        media.stop();
        super.onPause();
    }

    @Override protected void onDestroy() {
        view.stopLoop();
        stopVisualizer(); stopMic();
        super.onDestroy();
    }

    @Override public void onBackPressed() { finish(); }

    // ---- Visualizer: reacts to the music output. Android gates it
    // behind the microphone permission even though nothing is
    // recorded; explain that plainly before asking (Johal rule).
    private boolean permissionDialogShown;
    private void maybeVisualizer() {
        boolean dancing = Store.prefs(this).getBoolean("dancing bars", true);
        boolean granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        Diag.log("Music waves stage 1 permission check: dancing=" + dancing + " recordAudio=" + granted
                + " askedV3=" + Store.prefs(this).getBoolean("visualizer asked v3", false)
                + " micWaves=" + Store.prefs(this).getBoolean("mic waves", true));
        if (!dancing) { Diag.log("Music waves off in Settings; not asking"); return; }
        if (granted) { Diag.log("Music waves permission pre-granted; no dialog needed"); startVisualizer(); return; }
        if (Store.prefs(this).getBoolean("visualizer asked v3", false)) {
            Diag.log("Music waves permission already asked (v3); Settings -> Dancing bars re-asks");
            return;
        }
        if (permissionDialogShown) return;
        permissionDialogShown = true;
        // Post after resume: showing in onResume before window
        // focus lost the dialog on vendor firmware (never asked).
        main.postDelayed(() -> {
            if (!resumed || isFinishing()) { permissionDialogShown = false; return; }
            Diag.log("Music waves permission explanation shown on player open");
            new AlertDialog.Builder(this)
                .setTitle("Dancing bars")
                .setMessage("To make the bars and waves move with the music, Android needs the microphone permission. First Luna reads the music output directly. Only if that is silent (Bluetooth can bypass it) does it use the microphone to hear the speakers and move the bars. Nothing is recorded or saved. Without it, the bars move gently on their own.")
                .setPositiveButton("Allow", (d, w) -> {
                    Store.prefs(this).edit().putBoolean("visualizer asked v3", true).apply();
                    Diag.log("Music waves permission requested");
                    requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, RECORD);
                })
                .setNegativeButton("Not now", (d, w) -> {
                    Store.prefs(this).edit().putBoolean("visualizer asked v3", true).apply();
                    Diag.log("Music waves permission declined for now");
                })
                .setOnDismissListener(d -> permissionDialogShown = false)
                .show();
        }, 450);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == RECORD) {
            boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            Diag.log("Music waves permission result granted=" + ok);
            if (ok && resumed) startVisualizer();
        }
    }

    private void startVisualizer() {
        if (visualizer != null) return;
        try {
            Visualizer v = new Visualizer(0); // whole music output mix
            int[] range = Visualizer.getCaptureSizeRange();
            v.setCaptureSize(Math.min(1024, range[1]));
            v.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override public void onWaveFormDataCapture(Visualizer vis, byte[] wave, int rate) {}
                @Override public void onFftDataCapture(Visualizer vis, byte[] fft, int rate) {
                    view.onFft(fft);
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true);
            v.setEnabled(true);
            visualizer = v;
            Diag.log("Music waves stage 2: visualizer started, listening for FFT");
        } catch (RuntimeException e) {
            Diag.log("Music waves stage 2 failed: visualizer unavailable: " + e + "; beat fallback"); startMicIfChosen();
            visualizer = null; // idle animation carries the look
        }
    }

    private void stopVisualizer() {
        if (visualizer == null) return;
        try { visualizer.setEnabled(false); } catch (RuntimeException ignored) {}
        visualizer.release();
        visualizer = null;
    }

    // Mic ambient fallback: ONLY if Johal turned Mic waves on
    // (default off). Hears speakers when Bluetooth bypasses mix.
    private volatile boolean micRunning;
    private Thread micThread;
    void startMicIfChosen() {
        if (micRunning) return;
        if (!Store.prefs(this).getBoolean("mic waves", true)) { Diag.log("Music waves stage 3 skipped: mic off in Settings"); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Diag.log("Music waves stage 3 skipped: no microphone permission"); return; }
        micRunning = true;
        Diag.log("Music waves stage 3: microphone fallback (visualizer silent)");
        micThread = new Thread(() -> {
            android.media.AudioRecord rec = null;
            try {
                int rate = 16000;
                int buf = Math.max(4096, android.media.AudioRecord.getMinBufferSize(rate,
                        android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT));
                rec = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, rate,
                        android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, buf);
                short[] data = new short[1024];
                rec.startRecording();
                while (micRunning) {
                    int n = rec.read(data, 0, data.length);
                    if (n <= 0) continue;
                    // Goertzel-lite: energy in 12 log bands via DFT bins.
                    float[] bands = new float[12];
                    for (int b = 0; b < 12; b++) {
                        double freq = 60 * Math.pow(2, b * 0.55);
                        double w = 2 * Math.PI * freq / rate, cw = Math.cos(w), coeff = 2 * cw;
                        double s0 = 0, s1 = 0, s2 = 0;
                        for (int i = 0; i < n; i++) { s0 = data[i] / 32768.0 + coeff * s1 - s2; s2 = s1; s1 = s0; }
                        bands[b] = (float) Math.min(1, Math.sqrt(Math.max(0, s1 * s1 + s2 * s2 - coeff * s1 * s2)) / n * 6); // lower mic gain: was saturating every band
                    }
                    view.onMicBands(bands);
                }
            } catch (RuntimeException e) { Diag.log("mic waves unavailable: " + e); }
            finally { if (rec != null) { try { rec.stop(); } catch (RuntimeException ignored) {} rec.release(); } }
        }, "luna-mic-waves");
        micThread.start();
    }
    private void stopMic() { micRunning = false; }

    // ---- The player surface: everything drawn, touch by zones ----
    private final class PlayerView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Perf (Johal: very laggy/choppy on unit): 48 bars, vsync
        // Choreographer loop, FFT-frame interpolation, snapshot
        // state at 4Hz, pre-rendered static/art layers, no per-frame
        // allocations, metadata or art decoding in onDraw.
        private static final int BARS = 48;
        private final float[] levels = new float[BARS];
        private final float[] targets = new float[BARS];
        private final float[] prevTargets = new float[BARS];
        private final float[] interp = new float[BARS];
        private long fftPrevAt, fftNextAt;
        private final Object fftLock = new Object();
        private final float[] barCos = new float[BARS], barSin = new float[BARS];
        private final float[] barPts = new float[BARS * 4];
        private final int[] barColsNavy = new int[BARS], barColsGold = new int[BARS];
        private final RectF tmpRect = new RectF();
        private final Path clipPath = new Path();
        private final Typeface tfBold = Typeface.create("sans-serif-medium", Typeface.BOLD);
        private final Typeface tfNormal = Typeface.create("sans-serif", Typeface.NORMAL);
        private final Typeface tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        private PorterDuffColorFilter iconFilter; private int iconFilterColour;
        // Snapshot (refreshed 4Hz / on media change, never per frame)
        volatile boolean snapshotDirty = true;
        private long snapAt; private MediaController snapMc;
        private String snapTitle = "Nothing playing", snapArtist = "Play music in any app";
        private String snapTitleShort, snapArtistShort, snapWaveTitle;
        private Bitmap snapArt; private int snapStyle;
        private Bitmap fallbackArt; private int fallbackStyle = -1;
        private String snapSource = "", snapArtistOnly = "";
        private boolean snapGold, snapPlaying, snapDancing; private long snapDur, snapPos, snapPosAt;
        private Bitmap staticBmp, artBmp; private int staticKey, artKey;
        private double wavePhase, wavePhase2;
        private final android.graphics.Paint.FontMetrics fmCache = new android.graphics.Paint.FontMetrics();
        private String fmtPos = "", fmtDur = ""; private long fmtPosSec = -1, fmtDurSec = -1;
        private volatile boolean fftLive;
        private long fftAt, shownAt = SystemClock.uptimeMillis(), lastFrame;
        private float controls = 1f; // 1 shown, 0 hidden (animated)
        private boolean looping;
        private float seekTouchX = -1;
        private boolean seeking; private String seekTitle; private long seekDuration;
        private android.media.session.MediaSession.Token seekToken;
        private float fftRms; private float agcGain = 1f; private long silentSince; private boolean silentLogged;
        private int pressed; // 1 prev 2 play 3 next
        private final Bitmap icPlay = icon(R.drawable.ic_lucide_play);
        private final Bitmap icPause = icon(R.drawable.ic_lucide_pause);
        private final Bitmap icPrev = icon(R.drawable.ic_lucide_skip_back);
        private final Bitmap icNext = icon(R.drawable.ic_lucide_skip_forward);
        private final android.graphics.drawable.Drawable icSun = getDrawable(R.drawable.ic_sun).mutate();
        private final Bitmap icChevron = icon(R.drawable.ic_lucide_chevron_left);
        private Bitmap icon(int res) { return BitmapFactory.decodeResource(getResources(), res); }
        private void drawIcon(Canvas c, Bitmap b, float cx, float cy, float size, int colour, float alpha) {
            if (b == null) return;
            if (iconFilter == null || iconFilterColour != colour) {
                iconFilter = new PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN);
                iconFilterColour = colour;
            }
            paint.setColorFilter(iconFilter);
            paint.setAlpha((int) (255 * alpha));
            tmpRect.set(cx - size/2, cy - size/2, cx + size/2, cy + size/2);
            c.drawBitmap(b, null, tmpRect, paint);
            paint.setColorFilter(null); paint.setAlpha(255);
        }

        PlayerView() { super(MusicActivity.this); setClickable(true);
            snapStyle = Logic.openingPlayerStyle(Store.prefs(MusicActivity.this).getInt("theme", 1));
            for (int i = 0; i < BARS; i++) {
                double a = i * 2 * Math.PI / BARS - Math.PI / 2;
                barCos[i] = (float) Math.cos(a); barSin[i] = (float) Math.sin(a);
                barColsNavy[i] = blend(0xFFFFFFFF, 0xFF4FD8C8, i / (float) BARS);
                barColsGold[i] = blend(0xFFFFFFFF, 0xFFD6BC80, i / (float) BARS);
            }
        }

        void startLoop() {
            if (looping) return;
            looping = true;
            lastFrame = SystemClock.uptimeMillis();
            snapshotDirty = true;
            Choreographer.getInstance().postFrameCallback(frameCb);
        }
        void stopLoop() { looping = false; Choreographer.getInstance().removeFrameCallback(frameCb); }
        private final Choreographer.FrameCallback frameCb = new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) {
                if (!looping) return;
                frame.run();
                Choreographer.getInstance().postFrameCallback(this);
            }
        };
        void showControls() { shownAt = SystemClock.uptimeMillis(); }

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!looping) return;
                long now = SystemClock.uptimeMillis();
                float dt = Math.min(64, now - lastFrame) / 1000f;
                lastFrame = now;
                boolean wantShown = snapStyle != Logic.PLAYER_GLASS || seeking || now - shownAt < Logic.PLAYER_HIDE_MS;
                controls += ((wantShown ? 1f : 0f) - controls) * Math.min(1f, dt * 6f);
                if (Math.abs(controls - (wantShown ? 1f : 0f)) < 0.01f) controls = wantShown ? 1f : 0f;
                if (snapshotDirty || now - snapAt >= 1000) refreshSnapshot(now);
                wavePhase += dt * 2.1; wavePhase2 += dt * 3.0; // vigorous (Johal), dt-continuous = smooth // phase continuity, no time jumps
                boolean playing = playingNow();
                boolean silent = Logic.visualizerSilent(fftRms, playing,
                        silentSince == 0 ? 0 : now - silentSince);
                if (silent && !silentLogged) { silentLogged = true;
                    Diag.log("Music waves stage 2 silent >1.5s while playing (Bluetooth bypass?), trying mic");
                    startMicIfChosen();
                    if (!micRunning) Diag.log("Music waves stage 4: beat-synth fallback (mic unavailable/off)"); }
                boolean live = fftLive && now - fftAt < 600 && !silent; // decoupled from play/pause icon state
                long pos = snapMc == null ? now : positionNow(now);
                // Interpolate between FFT frames (capture ~10-20Hz)
                // so bars/waves move continuously at display rate.
                float fk = fftNextAt > fftPrevAt
                        ? Math.min(1f, (now - fftPrevAt) / (float) Math.max(50, fftNextAt - fftPrevAt)) : 1f;
                fk = fk * fk * (3 - 2 * fk); // smoothstep
                synchronized (fftLock) {
                    for (int i = 0; i < BARS; i++)
                        interp[i] = prevTargets[i] + (targets[i] - prevTargets[i]) * fk;
                }
                for (int i = 0; i < levels.length; i++) {
                    float target = live ? interp[i]
                            : playing ? Logic.beatLevel(pos, 120, i, levels.length)
                            : 0.16f + 0.13f * (float) Math.sin(now / 620.0 + i * 0.55)
                                    * (float) Math.sin(now / 1700.0 + i * 0.13);
levels[i] = Logic.smoothLevel(levels[i], target, dt);
                }
                invalidate();
            }
        };

        private void shiftTargets() {
            long now = SystemClock.uptimeMillis();
            float fk = fftNextAt > fftPrevAt
                    ? Math.min(1f, (now - fftPrevAt) / (float) Math.max(50, fftNextAt - fftPrevAt)) : 1f;
            fk = fk * fk * (3 - 2 * fk);
            for (int i = 0; i < BARS; i++)
                prevTargets[i] = prevTargets[i] + (targets[i] - prevTargets[i]) * fk;
            fftPrevAt = now;
            fftNextAt = now + 90; // expected next FFT frame; interp spans it
        }
        void onFft(byte[] fft) { synchronized (fftLock) { onFftLocked(fft); } }
        private void onFftLocked(byte[] fft) {
            shiftTargets();
            // FFT pairs (real, imag); band i maps log-scale over bins.
            int bins = fft.length / 2;
            for (int i = 0; i < targets.length; i++) {
                double f0 = Math.pow(bins, i / (double) targets.length);
                double f1 = Math.pow(bins, (i + 1) / (double) targets.length);
                int a = Math.max(1, (int) f0), b = Math.min(bins - 1, Math.max(a + 1, (int) f1));
                float peak = 0;
                for (int k = a; k < b; k++) {
                    float mag = (float) Math.hypot(fft[2 * k], fft[2 * k + 1]) / 128f;
                    if (mag > peak) peak = mag;
                }
                float bassBoost = 1.25f - 0.5f * i / (float) targets.length; targets[i] = peak * bassBoost;
            }
            float peak = 0; for (float t : targets) peak = Math.max(peak, t);
            fftRms = peak;
            // Slow AGC toward a 0.55 peak (was instant 0.85 every
            // frame: bars pinned at max, no bass variation).
            if (peak > 0.03f) {
                float want = Math.max(0.35f, Math.min(1.4f, 0.55f / peak));
                agcGain += (want - agcGain) * (want < agcGain ? 0.25f : 0.03f);
            }
            for (int i = 0; i < targets.length; i++)
                targets[i] = Logic.barLevel(targets[i] * agcGain);
            long now = SystemClock.uptimeMillis();
            if (peak < 0.02f) { if (silentSince == 0) silentSince = now; }
            else { silentSince = 0; silentLogged = false; }
            fftLive = true;
            fftAt = now;
        }
        void onMicBands(float[] bands) { synchronized (fftLock) { onMicLocked(bands); } }
        private void onMicLocked(float[] bands) {
            shiftTargets();
            for (int i = 0; i < targets.length; i++)
                targets[i] = Logic.barLevel(bands[Math.min(bands.length - 1, i * bands.length / targets.length)] * (1.15f - 0.4f * i / (float) targets.length));
            fftRms = 1f; silentSince = 0; fftLive = true;
            fftAt = SystemClock.uptimeMillis();
        }

        private MediaController controller() { return snapMc; }
        private long positionNow(long now) {
            long pos = snapPos + (snapPlaying ? Math.max(0, now - snapPosAt) : 0);
            return snapDur > 0 ? Math.min(pos, snapDur) : Math.max(0, pos);
        }
        private void refreshSnapshot(long now) {
            snapshotDirty = false; snapAt = now;
            snapGold = Store.prefs(MusicActivity.this).getInt("theme", 1) == 0;
            snapDancing = Store.prefs(MusicActivity.this).getBoolean("dancing bars", true);
            snapMc = media.allowed ? media.current() : null;
            Media.Meta meta = Media.meta(MusicActivity.this, snapMc); // one session, one read
            String t = meta.title;
            snapTitle = t != null ? t : snapMc == null ? "Nothing playing" : "Song title unavailable";
            snapSource = snapMc == null ? "Music" : (snapMc.getPackageName().contains("bt") || snapMc.getPackageName().contains("bluetooth")) ? "Bluetooth Audio" : Apps.name(MusicActivity.this, snapMc.getPackageName());
            snapArtistOnly = meta.artist == null ? (snapMc == null ? "Play music in any app" : "Artist unavailable") : meta.artist;
            if (snapMc == null) snapArtist = "Play music in any app";
            else {
                String a = meta.artist;
                String app = Apps.name(MusicActivity.this, snapMc.getPackageName());
                snapArtist = a == null ? app : a + "  \u2022  " + app;
            }
            snapArt = meta.art;
            snapPlaying = Media.playingNow(MusicActivity.this, snapMc);
            snapDur = meta.duration;
            snapPos = snapMc == null ? 0 : Media.position(snapMc);
            snapPosAt = now;
            snapTitleShort = null; snapArtistShort = null; snapWaveTitle = null; // re-ellipsize once
        }
        private boolean playOverride; private long playOverrideUntil;
        private boolean playingNow() {
            if (SystemClock.uptimeMillis() < playOverrideUntil) return playOverride;
            return snapPlaying;
        }
        private int style() { return snapStyle; }
        private boolean golden() { return snapGold; }

        // Geometry helpers in design units scaled from 1280x800.
        private float sx(float v) { return v * getWidth() / 1280f; }
        private float sy(float v) { return v * getHeight() / 800f; }

        @Override protected void onDraw(Canvas c) {
            if (style() == Logic.PLAYER_GLASS) { drawGlass(c); drawBack(c); }
            else drawPremium(c);
            drawThemeButton(c);
        }

        private void drawBack(Canvas c) {
            // Labelled Home pill, icon+text centred as one group.
            paint.setTypeface(tfBold);
            paint.setTextSize(sy(25));
            float tw = paint.measureText("Home");
            float icon = sx(30), gap = sx(6), pad = sx(22);
            float w = pad * 2 + icon + gap + tw, h = sy(56);
            float x0 = sx(56), y0 = sy(40); // safe margin, pill was cut at left edge
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb((int) (120 + 80 * controls), 16, 22, 34));
            tmpRect.set(x0, y0, x0 + w, y0 + h); c.drawRoundRect(tmpRect, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(1.5f));
            paint.setColor(Color.argb((int) (90 + 90 * controls), 255, 255, 255));
            tmpRect.set(x0, y0, x0 + w, y0 + h); c.drawRoundRect(tmpRect, h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.FILL);
            float cy = y0 + h / 2;
            drawIcon(c, icChevron, x0 + pad + icon / 2, cy, icon, Color.WHITE, 0.65f + 0.35f * controls);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * (0.65f + 0.35f * controls)));
            paint.getFontMetrics(fmCache); android.graphics.Paint.FontMetrics fm = fmCache;
            c.drawText("Home", x0 + pad + icon + gap, cy - (fm.ascent + fm.descent) / 2, paint);
            paint.setAlpha(255);
        }

        private String title() { return snapTitle; }
        private String artistLine() { return snapArtist; }

        private void text(Canvas c, String s, float cx, float y, float size, int colour,
                          boolean bold, float alpha, float spacing) {
            paint.setTypeface(bold ? tfBold : tfNormal);
            paint.setTextSize(sy(size));
            paint.setLetterSpacing(spacing);
            paint.setColor(colour);
            paint.setAlpha((int) (255 * alpha));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(s, cx, sy(y), paint);
            paint.setLetterSpacing(0f);
            paint.setAlpha(255);
        }

        private String ellipsize(String s, float maxW) {
            if (paint.measureText(s) <= maxW) return s;
            while (s.length() > 1 && paint.measureText(s + "…") > maxW)
                s = s.substring(0, s.length() - 1);
            return s + "…";
        }

        // ---- Minimal glass (sample-4 theme; tint follows Luna theme) ----
        private int layerKey() {
            int k = getWidth() * 31 + getHeight();
            k = k * 31 + snapStyle; k = k * 31 + (snapGold ? 1 : 0);
            k = k * 31 + System.identityHashCode(snapArt);
            k = k * 31 + snapTitle.hashCode(); k = k * 31 + snapArtist.hashCode(); k = k * 31 + snapSource.hashCode();
            return k;
        }
        private void ensureStatic() {
            int key = layerKey();
            if (staticBmp != null && key == staticKey) return;
            staticKey = key;
            int W = Math.max(2, getWidth()), H = Math.max(2, getHeight());
            if (staticBmp == null || staticBmp.getWidth() != W || staticBmp.getHeight() != H)
                staticBmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(staticBmp);
            if (snapStyle != Logic.PLAYER_GLASS) {
                drawPremiumStatic(c, W, H);
                return;
            } else {
                boolean gold = snapGold;
                c.drawColor(gold ? 0xFF0D0B09 : 0xFF0A1420);
                if (snapArt != null && !snapArt.isRecycled()) {
                    float sc = Math.max(W / (float) snapArt.getWidth(), H / (float) snapArt.getHeight()) * 1.15f;
                    float bw = snapArt.getWidth() * sc, bh = snapArt.getHeight() * sc;
                    paint.setAlpha(120);
                    tmpRect.set((W-bw)/2, (H-bh)/2, (W+bw)/2, (H+bh)/2);
                    c.drawBitmap(snapArt, null, tmpRect, paint);
                    paint.setAlpha(255);
                }
                paint.setShader(new LinearGradient(0, 0, 0, H,
                        gold ? 0xE60D0B09 : 0xE60A1420, gold ? 0xF20D0B09 : 0xF2081018, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, W, H, paint);
                paint.setShader(null);
                // Top-right, opposite the Home pill: centred it
                // drifted right (letter-spacing) into the bars.
                text(c, "LUNA  MUSIC", sx(1080), 48, 19,
                        gold ? 0xFF9A8A72 : 0xFF7E93A3, true, 1f, 0.12f);
            }
            // Pre-rendered circular art (or sample fallback) + ring.
            int d = Math.max(2, Math.round(sx(184)));
            int ak = d * 31 + System.identityHashCode(snapArt);
            if (artBmp == null || ak != artKey) {
                artKey = ak;
                artBmp = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888);
                Canvas ac = new Canvas(artBmp);
                float r = d / 2f;
                clipPath.reset(); clipPath.addCircle(r, r, r, Path.Direction.CW);
                ac.save(); ac.clipPath(clipPath);
                if (snapArt != null && !snapArt.isRecycled()) {
                    float scale = Math.max(d / (float) snapArt.getWidth(), d / (float) snapArt.getHeight());
                    float w = snapArt.getWidth() * scale, h = snapArt.getHeight() * scale;
                    tmpRect.set(r - w/2, r - h/2, r + w/2, r + h/2);
                    ac.drawBitmap(snapArt, null, tmpRect, paint);
                } else {
                    paint.setShader(new LinearGradient(r, 0, r, d, 0xFF0B2440, 0xFF0E3A4A, Shader.TileMode.CLAMP));
                    ac.drawCircle(r, r, r, paint); paint.setShader(null);
                    paint.setColor(0xFFFFFFFF);
                    for (int i = 0; i < 46; i++) {
                        float a = i * 2.399f, rr = r * (0.15f + 0.8f * ((i * 37 % 100) / 100f));
                        paint.setAlpha(90 + (i * 53 % 150));
                        ac.drawCircle(r + (float) Math.cos(a) * rr, r + (float) Math.sin(a) * rr, sx(1.8f), paint);
                    }
                    paint.setAlpha(255); paint.setColor(0xFFF4F7FA);
                    ac.drawCircle(r + r * 0.42f, r - r * 0.48f, r * 0.20f, paint);
                    paint.setColor(0xFF0D2C46);
                    ac.drawCircle(r + r * 0.52f, r - r * 0.56f, r * 0.18f, paint);
                }
                ac.restore();
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(3));
                paint.setColor(Color.argb(200, 255, 255, 255));
                ac.drawCircle(r, r, r - sx(1.5f), paint);
                paint.setStyle(Paint.Style.FILL);
            }
        }

        private void drawGlass(Canvas c) {
            ensureStatic();
            c.drawBitmap(staticBmp, 0, 0, null);
            int accent = snapGold ? 0xFFD6BC80 : 0xFF4FD8C8;
            float cx = sx(640);
            float cy = sy(302) + (sy(238) - sy(302)) * controls; // clear of top + LUNA MUSIC
            float r = sx(92);
            // Radial bars batched: 8 colour groups of drawLines.
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(sx(4));
            float inner = r + sx(14);
            for (int i = 0; i < BARS; i++) {
                float outer = inner + sx(12 + 46 * levels[i]);
                barPts[i*4] = cx + barCos[i] * inner; barPts[i*4+1] = cy + barSin[i] * inner;
                barPts[i*4+2] = cx + barCos[i] * outer; barPts[i*4+3] = cy + barSin[i] * outer;
            }
            int[] cols = snapGold ? barColsGold : barColsNavy;
            for (int g = 0; g < 8; g++) {
                paint.setColor(cols[g * BARS / 8]);
                c.drawLines(barPts, g * BARS / 8 * 4, BARS / 8 * 4, paint);
            }
            tmpRect.set(cx - r, cy - r, cx + r, cy + r);
            c.drawBitmap(artBmp, null, tmpRect, paint);
            float nameY = 486 + (548 - 486) * (1 - controls); // clear gap below bars (Johal v1.5.4)
            if (snapTitleShort == null) {
                paint.setTypeface(tfBold); paint.setTextSize(sy(46));
                snapTitleShort = ellipsize(snapTitle, sx(980));
                paint.setTypeface(tfNormal); paint.setTextSize(sy(26));
                snapArtistShort = ellipsize(snapArtist, sx(980));
            }
            text(c, snapTitleShort, cx, nameY, 46, 0xFFFFFFFF, true, 1f, 0f);
            text(c, snapArtistShort, cx, nameY + 42, 26,
                    snapGold ? 0xFFCBC0BC : 0xFF9FB4C2, false, 1f, 0f);
            if (controls > 0.02f) {
                drawTimeline(c, sx(290), sx(990), sy(628), accent, controls);
                drawControls(c, cx, sy(716), accent, true);
            }
        }

        // All three new themes use a cached static layer (art, background, typography).
        // The only per-frame work is a small set of waveform strokes and controls.
        private final Typeface serif = Typeface.create("serif", Typeface.NORMAL);
        private final Path ribbon = new Path();
        private int accent() { return style() == Logic.PLAYER_OBSIDIAN ? 0xFFF1C68A : style() == Logic.PLAYER_AURORA ? 0xFFBFEAFF : 0xFF24DBF1; }
        private int pale() { return style() == Logic.PLAYER_OBSIDIAN ? 0xFFF4E5D1 : 0xFFD6FAFF; }
        private float controlX() { return sx(style() == Logic.PLAYER_GLASS || style() == Logic.PLAYER_AURORA ? 640 : style() == Logic.PLAYER_OBSIDIAN ? 890 : 947); }
        private float controlY() { return sy(style() == Logic.PLAYER_GLASS ? 716 : style() == Logic.PLAYER_AURORA ? 690 : 616); }
        private float controlGap() { return sx(style() == Logic.PLAYER_GLASS ? 130 : style() == Logic.PLAYER_AURORA ? 215 : 178); }
        private float timelineLeft() { return sx(style() == Logic.PLAYER_GLASS ? 290 : style() == Logic.PLAYER_AURORA ? 164 : style() == Logic.PLAYER_OBSIDIAN ? 566 : 716); }
        private float timelineRight() { return sx(style() == Logic.PLAYER_GLASS ? 990 : style() == Logic.PLAYER_AURORA ? 1118 : style() == Logic.PLAYER_OBSIDIAN ? 1242 : 1176); }
        private float timelineY() { return sy(style() == Logic.PLAYER_GLASS ? 628 : style() == Logic.PLAYER_AURORA ? 588 : style() == Logic.PLAYER_OBSIDIAN ? 487 : 498); }

        private void resetPaint() {
            paint.setShader(null); paint.setColorFilter(null); paint.setAlpha(255);
            paint.setStyle(Paint.Style.FILL); paint.setLetterSpacing(0); paint.setColor(Color.WHITE);
            paint.setFilterBitmap(true);
        }
        private Bitmap premiumArt() {
            if (snapArt != null && !snapArt.isRecycled()) return snapArt;
            if (fallbackStyle != style() || fallbackArt == null) {
                fallbackStyle = style();
                fallbackArt = icon(style() == Logic.PLAYER_OBSIDIAN ? R.drawable.music_obsidian :
                        style() == Logic.PLAYER_AURORA ? R.drawable.music_aurora : R.drawable.music_midnight);
            }
            return fallbackArt;
        }
        private void cover(Canvas c, Bitmap b, float x, float y, float w, float h, float radius) {
            if (b == null) return;
            float scale = Math.max(w / b.getWidth(), h / b.getHeight());
            float bw = b.getWidth() * scale, bh = b.getHeight() * scale;
            c.save();
            tmpRect.set(x, y, x+w, y+h); clipPath.reset(); clipPath.addRoundRect(tmpRect, radius, radius, Path.Direction.CW);
            c.clipPath(clipPath); tmpRect.set(x+(w-bw)/2, y+(h-bh)/2, x+(w+bw)/2, y+(h+bh)/2);
            c.drawBitmap(b, null, tmpRect, paint); c.restore();
        }
        private void leftText(Canvas c, String value, float x, float y, float size, int color, Typeface face, float width) {
            paint.setTypeface(face); paint.setTextSize(sy(size)); paint.setTextAlign(Paint.Align.LEFT); paint.setColor(color);
            c.drawText(ellipsize(value, sx(width)), sx(x), sy(y), paint);
        }
        private void drawPremiumStatic(Canvas c, int W, int H) {
            resetPaint();
            boolean gold = style() == Logic.PLAYER_OBSIDIAN, aurora = style() == Logic.PLAYER_AURORA;
            Bitmap b = premiumArt();
            c.drawColor(gold ? 0xFF100F0E : 0xFF040C1A);
            if (aurora && b != null) {
                Bitmap small = Bitmap.createScaledBitmap(b, 10, 10, true);
                paint.setAlpha(235); tmpRect.set(0,0,W,H); c.drawBitmap(small,null,tmpRect,paint); paint.setAlpha(255);
                if (small != b) small.recycle();
                c.drawColor(0xA60A1728);
                tmpRect.set(sx(24),sy(539),sx(1256),sy(775));
                paint.setColor(0x433A516C); c.drawRoundRect(tmpRect,sx(30),sx(30),paint);
                paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(1.2f)); paint.setColor(0x776B91AF);
                c.drawRoundRect(tmpRect,sx(30),sx(30),paint); paint.setStyle(Paint.Style.FILL);
            } else if (gold) {
                paint.setShader(new LinearGradient(0,0,W,H, new int[]{0xFF171615,0xFF0D0D0D,0xFF1B1713},null,Shader.TileMode.CLAMP));
                c.drawRect(0,0,W,H,paint); paint.setShader(null);
                paint.setColor(0xFFBC9662); paint.setStrokeWidth(sx(1)); paint.setStyle(Paint.Style.STROKE);
                ribbon.reset(); ribbon.moveTo(sx(790),sy(121)); ribbon.quadTo(sx(1050),sy(48),sx(1280),sy(14)); c.drawPath(ribbon,paint);
                ribbon.reset(); ribbon.moveTo(0,sy(695)); ribbon.quadTo(sx(300),sy(778),sx(700),sy(800)); c.drawPath(ribbon,paint);
                paint.setStyle(Paint.Style.FILL);
            } else {
                paint.setShader(new LinearGradient(0,0,W,H,new int[]{0xFF040C1A,0xFF061423,0xFF081E35},null,Shader.TileMode.CLAMP));
                c.drawRect(0,0,W,H,paint); paint.setShader(null);
            }
            float ax=aurora?84:gold?30:34, ay=aurora?121:gold?143:133, d=aurora?368:gold?485:574, rad=aurora?13:gold?14:32;
            resetPaint(); cover(c,b,sx(ax),sy(ay),sx(d),sy(d),sx(rad));
            if (gold || aurora) {
                paint.setColor(gold?0xFF655A50:0xFFBBDCF7); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(1.1f));
                tmpRect.set(sx(ax),sy(ay),sx(ax+d),sy(ay+d)); c.drawRoundRect(tmpRect,sx(rad),sx(rad),paint); paint.setStyle(Paint.Style.FILL);
            }
            float x=aurora?513:gold?565:665, width=1240-x;
            Typeface titleFace=gold?serif:tfBold;
            leftText(c,snapSource,x,aurora?165:170,24,gold?0xFFC4AE95:0xFFB7CBDC,gold?serif:tfNormal,width);
            leftText(c,snapTitle,x,aurora?253:gold?251:268, gold?59:60,0xFFF7F8FA,titleFace,width);
            leftText(c,snapArtistOnly,x,aurora?309:gold?299:322,34,gold?0xFFC4AE95:0xFFA8B6C8,gold?serif:tfNormal,width);
            drawIcon(c,icChevron,sx(58),sy(55),sx(39),gold?accent():Color.WHITE,1);
            leftText(c,"Music",98,66,34,Color.WHITE,gold?serif:tfNormal,200);
            resetPaint();
        }
        private void drawThemeButton(Canvas c) {
            resetPaint();
            float x=sx(1220), y=sy(48);
            paint.setColor(0x402F4155); c.drawCircle(x,y,sx(27),paint);
            int tint=style()==Logic.PLAYER_GLASS?(snapGold?0xFFD6BC80:0xFF4FD8C8):accent();
            icSun.setTint(tint);
            int r=Math.round(sx(17)); icSun.setBounds(Math.round(x)-r,Math.round(y)-r,Math.round(x)+r,Math.round(y)+r); icSun.draw(c);
            resetPaint();
        }
        private void drawPremium(Canvas c) {
            ensureStatic(); c.drawBitmap(staticBmp,0,0,null); resetPaint();
            boolean gold=style()==Logic.PLAYER_OBSIDIAN, aurora=style()==Logic.PLAYER_AURORA;
            float x0=sx(aurora?502:gold?565:655), x1=sx(1240), y=sy(aurora?391:gold?429:419);
            boolean dancing=snapDancing;
            if (aurora) {
                for(int layer=0;layer<3;layer++) {
                    ribbon.reset();
                    for(int i=0;i<=72;i++) {
                        float f=i/72f, env=(float)Math.sin(Math.PI*f), level=levels[Math.min(levels.length-1,(int)(f*(levels.length-1)))];
                        float a=dancing?0.35f+0.65f*level:0.55f;
                        float yy=y+sy((float)(Math.sin(f*24-wavePhase+layer*.65)*36*env*a));
                        float xx=x0+(x1-x0)*f;
                        if(i==0) ribbon.moveTo(xx,yy); else ribbon.lineTo(xx,yy);
                    }
                    paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(layer==2?2.6f:12-layer*4));
                    paint.setColor(layer==2?0xFFC9F0FF:layer==1?0x443A8BFF:0x203A8BFF); c.drawPath(ribbon,paint);
                }
                paint.setStyle(Paint.Style.FILL);
            } else {
                int count=gold?36:58; paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeWidth(sx(gold?2.5f:2.2f));
                for(int i=0;i<count;i++) {
                    float f=i/(float)(count-1), x=x0+(x1-x0)*f;
                    float env=(float)Math.pow(Math.sin(Math.PI*f),1.1), level=levels[i*levels.length/count];
                    float h=sy(2+env*(gold?88:56)*(dancing?level:0.20f));
                    paint.setColor(blend(gold?0xFF795433:0xFF07516B,accent(),0.3f+0.7f*env));
                    c.drawLine(x,y,x,y-h,paint);
                }
                if(gold) { paint.setColor(0xFF926D43); paint.setStrokeWidth(sx(1)); c.drawLine(x0,y,x1,y,paint); }
            }
            drawTimeline(c,timelineLeft(),timelineRight(),timelineY(),accent(),1);
            float cx=controlX(),cy=controlY(),gap=controlGap(),r=sx(aurora?56:gold?49:52);
            drawIcon(c,icPrev,cx-gap,cy,sx(52)*(pressed==1?.9f:1),Color.WHITE,1);
            drawIcon(c,icNext,cx+gap,cy,sx(52)*(pressed==3?.9f:1),Color.WHITE,1);
            paint.setColor(aurora?0x405A749C:pale()); c.drawCircle(cx,cy,r,paint);
            if (gold || aurora) { paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(2)); paint.setColor(accent()); c.drawCircle(cx,cy,r+sx(gold?7:0),paint); paint.setStyle(Paint.Style.FILL); }
            drawIcon(c,playingNow()?icPause:icPlay,cx,cy,sx(53)*(pressed==2?.9f:1),aurora?Color.WHITE:0xFF111820,1);
            resetPaint();
        }

        private int blend(int a, int b, float t) {
            return Color.rgb(
                    (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                    (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                    (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
        }

        private void drawTimeline(Canvas c, float x0, float x1, float y, int accent, float alpha) {
            long dur = snapDur;
            long pos = snapMc == null ? 0 : positionNow(SystemClock.uptimeMillis());
            float frac = dur > 0 ? Math.min(1f, pos / (float) dur) : 0f;
            if (seeking && dur > 0) { frac = Logic.seekFraction(seekTouchX, x0, x1); pos = (long)(frac * dur); }
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(sy(6));
            paint.setColor(Color.argb((int) (160 * alpha), 255, 255, 255));
            c.drawLine(x0, y, x1, y, paint);
            if (accent == 0) paint.setShader(new LinearGradient(x0, 0, x1, 0,
                    0xFF2DD4BF, 0xFF3B82F6, Shader.TileMode.CLAMP));
            else paint.setColor(accent);
            paint.setAlpha((int) (255 * alpha));
            c.drawLine(x0, y, x0 + (x1 - x0) * frac, y, paint);
            paint.setStyle(Paint.Style.FILL);
            if (dur > 0) c.drawCircle(x0 + (x1 - x0) * frac, y, sy(9), paint);
            paint.setShader(null);
            paint.setAlpha(255);
            paint.setTypeface(tfNormal);
            paint.setTextSize(sy(23));
            paint.setColor(Color.argb((int) (220 * alpha), 210, 222, 235));
            paint.setTextAlign(Paint.Align.LEFT);
            if (pos / 1000 != fmtPosSec) { fmtPosSec = pos / 1000; fmtPos = Logic.fmtTime(pos); }
            boolean inline = style()==Logic.PLAYER_MIDNIGHT || style()==Logic.PLAYER_AURORA;
            if (inline) paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(fmtPos, inline?x0-sx(20):x0, y + sy(inline?8:38), paint);
            paint.setTextAlign(Paint.Align.RIGHT);
            if (dur / 1000 != fmtDurSec) { fmtDurSec = dur / 1000; fmtDur = dur > 0 ? Logic.fmtTime(dur) : "--:--"; }
            if (inline) paint.setTextAlign(Paint.Align.LEFT);
            c.drawText(fmtDur, inline?x1+sx(20):x1, y + sy(inline?8:38), paint);
            paint.setAlpha(255);
        }

        private void drawControls(Canvas c, float cx, float cy, int accent, boolean filledPlay) {
            boolean playing = playingNow();
            drawSkip(c, cx - sx(130), cy, -1, accent);
            drawSkip(c, cx + sx(130), cy, 1, accent);
            float r = sx(46);
            if (filledPlay) {
                paint.setColor(accent);
                paint.setAlpha((int) (255 * controls));
                c.drawCircle(cx, cy, r, paint);
                paint.setAlpha(255);
                drawPlayPause(c, cx, cy, playing, 0xFF10202A);
            } else {
                paint.setColor(Color.argb((int) (110 * controls), 10, 12, 30));
                c.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(sx(2));
                paint.setColor(Color.argb((int) (160 * controls), 255, 255, 255));
                c.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.FILL);
                drawPlayPause(c, cx, cy, playing, Color.WHITE);
            }
        }

        private void drawPlayPause(Canvas c, float cx, float cy, boolean playing, int colour) {
            float size = sx(52) * (pressed == 2 ? 0.9f : 1f);
            drawIcon(c, playing ? icPause : icPlay, cx, cy, size, colour, controls);
        }

        private void drawSkip(Canvas c, float cx, float cy, int dir, int accent) {
            paint.setColor(Color.argb((int) (110 * controls), 10, 16, 28));
            c.drawCircle(cx, cy, sx(38), paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(1.5f));
            paint.setColor(Color.argb((int) (130 * controls), 255, 255, 255));
            c.drawCircle(cx, cy, sx(38), paint);
            paint.setStyle(Paint.Style.FILL);
            boolean hit = pressed == (dir < 0 ? 1 : 3);
            drawIcon(c, dir < 0 ? icPrev : icNext, cx, cy, sx(44) * (hit ? 0.9f : 1f), Color.WHITE, controls);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x=e.getX(), y=e.getY();
            float x0=timelineLeft(), x1=timelineRight(), ty=timelineY();
            float cx=controlX(), cy=controlY(), gap=controlGap();
            switch(e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (x<sx(270) && y<sy(110)) { finish(); return true; }
                    if (x>sx(1160) && y<sy(105)) {
                        snapStyle=Logic.nextPlayerStyle(snapStyle); seeking=false; pressed=0;
                        showControls(); controls=1; invalidate();
                        android.widget.Toast.makeText(MusicActivity.this,Logic.PLAYER_STYLES[snapStyle],android.widget.Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    if(style()==Logic.PLAYER_GLASS && controls<.5f) { showControls(); return true; }
                    showControls();
                    if(snapMc!=null && snapDur>0 && Math.abs(y-ty)<sy(40) && x>=x0-sx(30) && x<=x1+sx(30)) {
                        seeking=true; seekTouchX=x; seekTitle=snapTitle; seekDuration=snapDur;
                        seekToken=snapMc.getSessionToken(); invalidate(); return true;
                    }
                    if(Math.abs(y-cy)<sy(62)) {
                        if(Math.abs(x-cx)<sx(70)) { pressed=2; playOverride=!playingNow(); playOverrideUntil=SystemClock.uptimeMillis()+2500; media.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); }
                        else if(Math.abs(x-(cx-gap))<sx(70)) { pressed=1; media.press(KeyEvent.KEYCODE_MEDIA_PREVIOUS); }
                        else if(Math.abs(x-(cx+gap))<sx(70)) { pressed=3; media.press(KeyEvent.KEYCODE_MEDIA_NEXT); }
                    }
                    invalidate(); return true;
                case MotionEvent.ACTION_MOVE:
                    if(seeking) { seekTouchX=x; showControls(); invalidate(); }
                    return true;
                case MotionEvent.ACTION_UP:
                    pressed=0;
                    if(seeking && snapMc!=null && seekToken.equals(snapMc.getSessionToken()) && seekTitle.equals(snapTitle) && seekDuration==snapDur) {
                        media.seekTo(snapMc,(long)(Logic.seekFraction(x,x0,x1)*seekDuration)); snapshotDirty=true;
                    }
                    seeking=false; seekTouchX=-1; showControls(); invalidate(); return true;
                case MotionEvent.ACTION_CANCEL:
                    pressed=0; seeking=false; seekTouchX=-1; invalidate(); return true;
                default: return true;
            }
        }
    }
}
