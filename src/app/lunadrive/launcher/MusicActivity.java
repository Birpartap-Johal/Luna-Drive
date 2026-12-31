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
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;
import java.util.Locale;

/** Full-screen music player (Johal, 31 Dec 2026): two styles in
    Settings -> Music. Minimal glass (circle art, radial bars) and
    Music waves (dotted wave mesh, photo colours). Controls fade
    after ~5s idle; a tap brings them back. Own drawing code only. */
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
        media = new Media(this, () -> { if (view != null) view.invalidate(); });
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
                        bands[b] = (float) Math.min(1, Math.sqrt(Math.max(0, s1 * s1 + s2 * s2 - coeff * s1 * s2)) / n * 14);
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
        private final float[] levels = new float[72];   // smoothed band levels 0..1
        private final float[] targets = new float[72];
        private volatile boolean fftLive;
        private long fftAt, shownAt = SystemClock.uptimeMillis(), lastFrame;
        private float controls = 1f; // 1 shown, 0 hidden (animated)
        private boolean looping;
        private float seekTouchX = -1;
        private float fftRms; private long silentSince; private boolean silentLogged;
        private int pressed; // 1 prev 2 play 3 next
        private final Bitmap icPlay = icon(R.drawable.ic_lucide_play);
        private final Bitmap icPause = icon(R.drawable.ic_lucide_pause);
        private final Bitmap icPrev = icon(R.drawable.ic_lucide_skip_back);
        private final Bitmap icNext = icon(R.drawable.ic_lucide_skip_forward);
        private final Bitmap icChevron = icon(R.drawable.ic_lucide_chevron_left);
        private Bitmap icon(int res) { return BitmapFactory.decodeResource(getResources(), res); }
        private void drawIcon(Canvas c, Bitmap b, float cx, float cy, float size, int colour, float alpha) {
            if (b == null) return;
            paint.setColorFilter(new PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN));
            paint.setAlpha((int) (255 * alpha));
            c.drawBitmap(b, null, new RectF(cx - size/2, cy - size/2, cx + size/2, cy + size/2), paint);
            paint.setColorFilter(null); paint.setAlpha(255);
        }

        PlayerView() { super(MusicActivity.this); setClickable(true); }

        void startLoop() {
            if (looping) return;
            looping = true;
            lastFrame = SystemClock.uptimeMillis();
            main.post(frame);
        }
        void stopLoop() { looping = false; main.removeCallbacks(frame); }
        void showControls() { shownAt = SystemClock.uptimeMillis(); }

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!looping) return;
                long now = SystemClock.uptimeMillis();
                float dt = Math.min(64, now - lastFrame) / 1000f;
                lastFrame = now;
                boolean wantShown = now - shownAt < Logic.PLAYER_HIDE_MS;
                controls += ((wantShown ? 1f : 0f) - controls) * Math.min(1f, dt * 6f);
                if (Math.abs(controls - (wantShown ? 1f : 0f)) < 0.01f) controls = wantShown ? 1f : 0f;
                boolean playing = playingNow();
                boolean silent = Logic.visualizerSilent(fftRms, playing,
                        silentSince == 0 ? 0 : now - silentSince);
                if (silent && !silentLogged) { silentLogged = true;
                    Diag.log("Music waves stage 2 silent >1.5s while playing (Bluetooth bypass?), trying mic");
                    startMicIfChosen();
                    if (!micRunning) Diag.log("Music waves stage 4: beat-synth fallback (mic unavailable/off)"); }
                boolean live = fftLive && now - fftAt < 600 && !silent; // decoupled from play/pause icon state
                MediaController mc = controller();
                long pos = mc == null ? now : Media.position(mc);
                for (int i = 0; i < levels.length; i++) {
                    float target = live ? targets[i]
                            : playing ? Logic.beatLevel(pos, 120, i, levels.length)
                            : 0.16f + 0.13f * (float) Math.sin(now / 620.0 + i * 0.55)
                                    * (float) Math.sin(now / 1700.0 + i * 0.13);
levels[i] = Logic.smoothLevel(levels[i], target, dt);
                }
                invalidate();
                main.postDelayed(this, 16); // ~60fps, no choppy 30fps steps
            }
        };

        void onFft(byte[] fft) {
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
                float bassBoost = 1.9f - 1.1f * i / (float) targets.length; targets[i] = Math.min(1f, peak * bassBoost);
            }
            float peak = 0; for (float t : targets) peak = Math.max(peak, t);
            fftRms = peak;
            // AGC: quiet sources still dance, loud ones don't pin.
            if (peak > 0.03f) { float g = Math.min(2.2f, 0.85f / peak);
                for (int i = 0; i < targets.length; i++) targets[i] = Math.min(1f, targets[i] * g); }
            long now = SystemClock.uptimeMillis();
            if (peak < 0.02f) { if (silentSince == 0) silentSince = now; }
            else { silentSince = 0; silentLogged = false; }
            fftLive = true;
            fftAt = now;
        }
        void onMicBands(float[] bands) {
            for (int i = 0; i < targets.length; i++)
                targets[i] = Math.min(1f, bands[Math.min(bands.length - 1, i * bands.length / targets.length)] * (1.5f - 0.7f * i / (float) targets.length));
            fftRms = 1f; silentSince = 0; fftLive = true;
            fftAt = SystemClock.uptimeMillis();
        }

        private MediaController controller() { return media.allowed ? media.current() : null; }
        private boolean playOverride; private long playOverrideUntil;
        private boolean playingNow() {
            if (SystemClock.uptimeMillis() < playOverrideUntil) return playOverride;
            return Media.playingNow(MusicActivity.this, controller());
        }
        private int style() { return Logic.playerStyle(Store.prefs(MusicActivity.this).getInt("player style", Logic.PLAYER_GLASS)); }
        private boolean golden() { return Store.prefs(MusicActivity.this).getInt("theme", 1) == 0; }

        // Geometry helpers in design units scaled from 1280x800.
        private float sx(float v) { return v * getWidth() / 1280f; }
        private float sy(float v) { return v * getHeight() / 800f; }

        @Override protected void onDraw(Canvas c) {
            if (style() == Logic.PLAYER_WAVES) drawWaves(c); else drawGlass(c);
            drawBack(c);
        }

        private void drawBack(Canvas c) {
            // Labelled Home pill, icon+text centred as one group.
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            paint.setTextSize(sy(25));
            float tw = paint.measureText("Home");
            float icon = sx(30), gap = sx(6), pad = sx(22);
            float w = pad * 2 + icon + gap + tw, h = sy(56);
            float x0 = sx(28), y0 = sy(28);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb((int) (120 + 80 * controls), 16, 22, 34));
            c.drawRoundRect(new RectF(x0, y0, x0 + w, y0 + h), h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(sx(1.5f));
            paint.setColor(Color.argb((int) (90 + 90 * controls), 255, 255, 255));
            c.drawRoundRect(new RectF(x0, y0, x0 + w, y0 + h), h / 2, h / 2, paint);
            paint.setStyle(Paint.Style.FILL);
            float cy = y0 + h / 2;
            drawIcon(c, icChevron, x0 + pad + icon / 2, cy, icon, Color.WHITE, 0.65f + 0.35f * controls);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * (0.65f + 0.35f * controls)));
            android.graphics.Paint.FontMetrics fm = paint.getFontMetrics();
            c.drawText("Home", x0 + pad + icon + gap, cy - (fm.ascent + fm.descent) / 2, paint);
            paint.setAlpha(255);
        }

        private String title() {
            MediaController m = controller();
            String t = m == null ? null : Media.title(m);
            return t == null ? "Nothing playing" : t;
        }
        private String artistLine() {
            MediaController m = controller();
            if (m == null) return "Play music in any app";
            String a = Media.artist(m);
            String app = Apps.name(MusicActivity.this, m.getPackageName());
            return a == null ? app : a + "  •  " + app;
        }

        private void text(Canvas c, String s, float cx, float y, float size, int colour,
                          boolean bold, float alpha, float spacing) {
            paint.setTypeface(bold ? Typeface.create("sans-serif-medium", Typeface.BOLD)
                                   : Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(sy(size));
            paint.setLetterSpacing(spacing);
            paint.setColor(colour);
            paint.setAlpha((int) (255 * alpha));
            paint.setTextAlign(Paint.Align.CENTER);
            String shown = ellipsize(s, sx(980));
            c.drawText(shown, cx, sy(y), paint);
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
        private void drawGlass(Canvas c) {
            boolean gold = golden();
            int accent = gold ? 0xFFD6BC80 : 0xFF4FD8C8;
            // Immersive full-bleed: blurred-art feel via scaled art
            // + dark veil, no panel box (Johal).
            MediaController mc = controller();
            Bitmap bgArt = mc == null ? null : Media.art(MusicActivity.this, mc);
            if (bgArt != null && !bgArt.isRecycled()) {
                float sc = Math.max(getWidth() / (float) bgArt.getWidth(), getHeight() / (float) bgArt.getHeight()) * 1.15f;
                float bw = bgArt.getWidth() * sc, bh = bgArt.getHeight() * sc;
                paint.setAlpha(120);
                c.drawBitmap(bgArt, null, new RectF((getWidth()-bw)/2, (getHeight()-bh)/2, (getWidth()+bw)/2, (getHeight()+bh)/2), paint);
                paint.setAlpha(255);
            }
            paint.setShader(new LinearGradient(0, 0, 0, getHeight(),
                    gold ? 0xE60D0B09 : 0xE60A1420, gold ? 0xF20D0B09 : 0xF2081018, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            text(c, "LUNA  MUSIC", sx(640), 30, 19,
                    gold ? 0xFF9A8A72 : 0xFF7E93A3, true, 1f, 0.12f);

            // Circle: up top with controls, centre when they hide.
            float cx = sx(640);
            float cyShown = sy(222), cyHidden = sy(298);
            float cy = cyHidden + (cyShown - cyHidden) * controls;
            float r = sx(92);
            // Radial bars, big around the smaller circle.
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int i = 0; i < levels.length; i++) {
                double a = i * 2 * Math.PI / levels.length - Math.PI / 2;
                float inner = r + sx(14);
                float outer = inner + sx(14 + 58 * levels[i]);
                int col = blend(0xFFFFFFFF, accent, i / (float) levels.length);
                paint.setColor(col);
                paint.setStrokeWidth(sx(4));
                c.drawLine(cx + (float) Math.cos(a) * inner, cy + (float) Math.sin(a) * inner,
                        cx + (float) Math.cos(a) * outer, cy + (float) Math.sin(a) * outer, paint);
            }
            drawArt(c, cx, cy, r, accent);
            // Name + artist underneath, always.
            float nameY = 452 + (512 - 452) * (1 - controls); // clear below bars
            text(c, title(), cx, nameY, 46, 0xFFFFFFFF, true, 1f, 0f);
            text(c, artistLine(), cx, nameY + 42, 26,
                    gold ? 0xFFCBC0BC : 0xFF9FB4C2, false, 1f, 0f);
            if (controls > 0.02f) {
                drawTimeline(c, sx(290), sx(990), sy(628), accent, controls);
                drawControls(c, cx, sy(716), accent, true);
            }
        }

        private void drawArt(Canvas c, float cx, float cy, float r, int accent) {
            MediaController m = controller();
            Bitmap art = m == null ? null : Media.art(MusicActivity.this, m);
            c.save();
            Path clip = new Path();
            clip.addCircle(cx, cy, r, Path.Direction.CW);
            c.clipPath(clip);
            if (art != null && !art.isRecycled()) {
                float scale = Math.max(2 * r / art.getWidth(), 2 * r / art.getHeight());
                float w = art.getWidth() * scale, h = art.getHeight() * scale;
                c.drawBitmap(art, null, new RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), paint);
            } else {
                // Sample fallback (glass-shown): dark navy, stars, crescent.
                paint.setShader(new LinearGradient(cx, cy - r, cx, cy + r,
                        0xFF0B2440, 0xFF0E3A4A, Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, r, paint);
                paint.setShader(null);
                paint.setColor(0xFFFFFFFF);
                for (int i = 0; i < 46; i++) {
                    float a = i * 2.399f, rr = r * (0.15f + 0.8f * ((i * 37 % 100) / 100f));
                    paint.setAlpha(90 + (i * 53 % 150));
                    c.drawCircle(cx + (float) Math.cos(a) * rr, cy + (float) Math.sin(a) * rr, sx(1.8f), paint);
                }
                paint.setAlpha(255);
                paint.setColor(0xFFF4F7FA);
                c.drawCircle(cx + r * 0.42f, cy - r * 0.48f, r * 0.20f, paint);
                paint.setColor(0xFF0D2C46);
                c.drawCircle(cx + r * 0.52f, cy - r * 0.56f, r * 0.18f, paint);
            }
            c.restore();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(sx(3));
            paint.setColor(Color.argb(200, 255, 255, 255));
            c.drawCircle(cx, cy, r, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        // ---- Music waves (Johal's photo colours) ----
        private void drawWaves(Canvas c) {
            c.drawColor(0xFF05051A);
            // Stars, deterministic.
            paint.setColor(0xFF8FA3C8);
            for (int i = 0; i < 90; i++) {
                float x = (i * 173 % 1280), y = (i * 97 % 420);
                paint.setAlpha(60 + (i * 37 % 120));
                c.drawCircle(sx(x), sy(y), sx(1.6f), paint);
            }
            paint.setAlpha(255);
            // Gradient letter-spaced title, centre.
            String t = title().toUpperCase(Locale.ROOT);
            paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            float size = t.length() > 22 ? 44 : 62;
            paint.setTextSize(sy(size));
            paint.setLetterSpacing(0.22f);
            String shown = ellipsize(t, sx(1080));
            float w = paint.measureText(shown);
            paint.setShader(new LinearGradient(sx(640) - w / 2, 0, sx(640) + w / 2, 0,
                    new int[] {0xFF22D3EE, 0xFF3B82F6, 0xFF8B5CF6, 0xFFEC4899},
                    null, Shader.TileMode.CLAMP));
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText(shown, sx(640), sy(310), paint);
            paint.setShader(null);
            paint.setLetterSpacing(0f);
            MediaController m = controller();
            String a = m == null ? null : Media.artist(m);
            text(c, a == null ? artistLine() : a, sx(640), 362, 30, 0xFFD7E3F2, false, 1f, 0f);

            // Dotted wave mesh along the bottom, reacting to levels.
            long now = SystemClock.uptimeMillis();
            float bass = 0;
            for (int i = 0; i < 10; i++) bass += levels[i];
            bass /= 10;
            int rows = 26, cols = 130;
            for (int row = 0; row < rows; row++) {
                for (int col = 0; col < cols; col++) {
                    float fx = col / (float) (cols - 1);
                    int band = Math.min(levels.length - 1, (int) (fx * levels.length));
                    double wave = Math.sin(fx * 9 + now / 900.0 + row * 0.32)
                            + 0.6 * Math.sin(fx * 17 - now / 640.0);
                    float amp = 26 + 120 * levels[band] + 50 * bass;
                    float y = 800 - row * 9.5f - (float) (wave * amp * (1 - row / (float) rows * 0.55f))
                            - 60 * (float) Math.sin(fx * Math.PI);
                    if (y > 805) continue;
                    paint.setColor(waveColour(fx));
                    paint.setAlpha(90 + (int) (165 * (1 - row / (float) rows)));
                    c.drawCircle(sx(fx * 1280), sy(y), sx(2.1f), paint);
                }
            }
            paint.setAlpha(255);
            if (controls > 0.02f) {
                drawTimeline(c, sx(250), sx(1030), sy(618), 0xFFFF3B30, controls);
                drawControls(c, sx(640), sy(688), 0xFFFFFFFF, false);
            }
        }

        private int waveColour(float fx) {
            int[] stops = {0xFF06B6D4, 0xFF3B82F6, 0xFF8B5CF6, 0xFFEC4899};
            float pos = Math.min(0.999f, fx) * (stops.length - 1);
            int i = (int) pos;
            return blend(stops[i], stops[i + 1], pos - i);
        }

        private int blend(int a, int b, float t) {
            return Color.rgb(
                    (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                    (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                    (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
        }

        private void drawTimeline(Canvas c, float x0, float x1, float y, int accent, float alpha) {
            MediaController m = controller();
            long dur = m == null ? 0 : Media.duration(m);
            long pos = m == null ? 0 : Media.position(m);
            float frac = dur > 0 ? Math.min(1f, pos / (float) dur) : 0f;
            if (seekTouchX >= 0) frac = Logic.seekFraction(seekTouchX, x0, x1);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(sy(6));
            paint.setColor(Color.argb((int) (160 * alpha), 255, 255, 255));
            c.drawLine(x0, y, x1, y, paint);
            paint.setColor(accent);
            paint.setAlpha((int) (255 * alpha));
            c.drawLine(x0, y, x0 + (x1 - x0) * frac, y, paint);
            paint.setStyle(Paint.Style.FILL);
            c.drawCircle(x0 + (x1 - x0) * frac, y, sy(11), paint);
            paint.setAlpha(255);
            paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            paint.setTextSize(sy(23));
            paint.setColor(Color.argb((int) (220 * alpha), 210, 222, 235));
            paint.setTextAlign(Paint.Align.LEFT);
            c.drawText(Logic.fmtTime(pos), x0, y + sy(38), paint);
            paint.setTextAlign(Paint.Align.RIGHT);
            c.drawText(dur > 0 ? Logic.fmtTime(dur) : "--:--", x1, y + sy(38), paint);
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
            float x = e.getX(), y = e.getY();
            boolean waves = style() == Logic.PLAYER_WAVES;
            float controlsY = sy(waves ? 688 : 716);
            float tlY = sy(waves ? 618 : 628);
            float tlX0 = sx(waves ? 250 : 290), tlX1 = sx(waves ? 1030 : 990);
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                // Back button always works.
                if (x < sx(230) && y < sy(110)) { finish(); return true; } // Home pill
                if (controls < 0.5f) { showControls(); return true; } // tap wakes controls
                showControls();
                if (Math.abs(y - controlsY) < sy(62)) {
                    if (Math.abs(x - sx(640)) < sx(70)) { pressed = 2;
                        playOverride = !playingNow(); playOverrideUntil = SystemClock.uptimeMillis() + 2500;
                        media.press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); invalidate(); }
                    else if (Math.abs(x - sx(510)) < sx(70)) { pressed = 1; media.press(KeyEvent.KEYCODE_MEDIA_PREVIOUS); }
                    else if (Math.abs(x - sx(770)) < sx(70)) { pressed = 3; media.press(KeyEvent.KEYCODE_MEDIA_NEXT); }
                    return true;
                }
                if (Math.abs(y - tlY) < sy(46) && x >= tlX0 - sx(30) && x <= tlX1 + sx(30)) {
                    seekTouchX = x;
                    return true;
                }
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_MOVE && seekTouchX >= 0) {
                seekTouchX = x;
                showControls();
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) pressed = 0;
            if (e.getAction() == MotionEvent.ACTION_UP && seekTouchX >= 0) {
                MediaController m = controller();
                long dur = m == null ? 0 : Media.duration(m);
                if (m != null && dur > 0) {
                    if (!Media.seek(m, (long) (Logic.seekFraction(seekTouchX, tlX0, tlX1) * dur)))
                        Toast.makeText(MusicActivity.this, "This player does not allow seeking", Toast.LENGTH_SHORT).show();
                }
                seekTouchX = -1;
                showControls();
                return true;
            }
            return true;
        }
    }
}
