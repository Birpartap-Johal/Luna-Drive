package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.RadialGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.content.res.AssetFileDescriptor;
import android.media.MediaPlayer;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

/** Startup animation (Johal's revised spec, 30 Dec 2026, after v1.2.0
    felt "cheap" and choppy): NO interval — it plays the moment the
    screen turns on. First the original Suzuki "S" (the steering-wheel
    badge, segmented from Johal steering-wheel photo — factory
    silhouette and bevel facets) on a dark ground, shine L to R.
    Then the car FADES IN at centre — no sliding in from the side —
    as the longer chime starts, welcome voice after (timed in
    Welcome). Then one continuous, very smooth glide from centre to
    its exact standing home position while the dashboard fades in
    around it. The car picture only during the animation: no
    reflection sliding with it (Johal, 30 Dec 2026) — the reflection
    fades in only after the car has landed at home, ending on the
    same layers/box the home panel draws, so there is no pop.
    Tap skips; reverse camera / pause wins via HomeActivity.
    Frame budget: hardware layer, every bitmap pre-rendered in
    onSizeChanged, zero allocations in onDraw, Choreographer-driven.
    v1.2.2 hardware fixes (Johal's Topway unit): the shine is
    pre-rendered into alpha-masked frames on a software canvas —
    hardware saveLayer + DST_IN left a shining rectangle around
    the logo on vendor firmware; and the timeline is a frame-driven
    Logic.AnimClock capped per frame, so a main-thread stall
    (MediaPlayer prepare, dashboard rebuild) slows the animation
    instead of wall-clock-jumping past the glide.
    Badge glow bloom/pulse behind the S. Widgets are static:
    bounce/entrance removed completely (Johal, 31 Dec 2026 —
    it blacked the screen during the glide). */
final class WelcomeAnim extends FrameLayout {
    // Phase boundaries in ms from first draw. No dark hold.
    static final long LOGO_IN_END = 400;     // S fades in at once
    static final long SHINE_START = 300;     // shine sweeps L -> R
    static final long SHINE_END = 1200;
    static final long LOGO_OUT_START = 1000; // S fully gone before car/plate appear (no overlap, Johal video 31 Dec)
    static final long LOGO_OUT_END = 1400;
    static final long CAR_IN_START = Logic.INTRO_VOICE_AT_MS; // car fades
                                             // in at centre; welcome voice
                                             // starts here (Johal, v1.2.5).
                                             // Chime starts at logo, t=0.
    static final long CAR_IN_END = 2350;
    static final long GLIDE_START = 2650;    // centre -> home, one motion
    static final long GLIDE_END = 4450;      // 1.8s glide, generous on weak units      // landed in home position
    static final long REFL_START = 4500;     // reflection fades in only
    static final long REFL_END = 5150;       // after landing, at home
    static final long HANDOFF_START = 5200; // gauge car shows, overlay fades over it
    static final long DUR = 5450;
    // Vanish style (Johal videos, 1 Jan 2027): S logo, then his
    // 9s disappearance video (car in, lights, vanishes, empty
    // blue-mist background left), background lifts revealing home
    // with EMPTY left car space, then his ProRes 4444 appearance
    // (alpha preserved as a WebP frame sequence — Android video
    // alpha is unreliable on vendor decoders) reappears the car
    // exactly in the home box, black shadow settling under it.
    // Appearance animates 0-1.5s then holds static; 1.8s used.
    static final long VANISH_VIDEO_DUR = 9000;
    static final long VANISH_BG_OUT_START = 10400; // 1.4 S + 9 video
    static final long VANISH_BG_OUT_END = 10900;   // empty home revealed
    static final long VANISH_IN_START = 10900;
    static final long VANISH_IN_END = 12700;       // 1.8s appearance
    static final long VANISH_HANDOFF = 12700;      // gauge car under overlay
    static final long VANISH_DUR = 12950;
    static final int APPEAR_FRAMES = 43;           // 24fps x 1.8s
    private long vt(long x) { return x + shift; }  // vanish phases shift with late video
    private volatile Bitmap[] appearFrames;
    private boolean appearFallbackLatched; // decode late/incomplete: cutout fade, never pop-switch
    // Current style (Johal, 1 Jan 2027): S logo + chime, then his
    // 7s video (chimes/dings in its audio stay), then the SAME car
    // glides centre -> left widgets, no pop. Glide timing shifts
    // if the video starts/completes late, so the glide always
    // begins from the video's actual end frame.
    static final long VIDEO_START = 1400;
    static final long VIDEO_DUR = 7000;
    private long shift; // added to glide/refl/handoff/dur (Current)
    private long glideStartT() { return style == Logic.INTRO_CURRENT ? VIDEO_START + VIDEO_DUR + shift : GLIDE_START; }
    private long glideEndT() { return glideStartT() + (GLIDE_END - GLIDE_START); }
    private long reflStartT() { return glideEndT() + (REFL_START - GLIDE_END); }
    private long reflEndT() { return glideEndT() + (REFL_END - GLIDE_END); }
    private long handoffT() { return glideEndT() + (HANDOFF_START - GLIDE_END); }
    private long durT() { return style == Logic.INTRO_VANISH ? vt(VANISH_DUR) : glideEndT() + (DUR - GLIDE_END); }
    private long videoDur() { return style == Logic.INTRO_VANISH ? VANISH_VIDEO_DUR : VIDEO_DUR; }
    private long carInT() { return style == Logic.INTRO_VANISH ? 3900 : CAR_IN_START; }
    // v1.6.26: intro videos play as a 20fps still-WebP frame
    // sequence drawn on the normal canvas, indexed by the
    // animation timeline. Animated WebP (v1.6.25) glitched on
    // Johal's Topway decoder (delta-blend blocks, double car)
    // and ran on its own clock, so the video sound drifted.
    // Still frames are the path his appearance frames already
    // proved on-unit; frame index = timeline, audio starts on
    // the first drawn frame (seeked if prepare was late), so
    // picture and dings stay locked. A decoder thread runs
    // ~18 frames ahead, starting during the S logo.
    static final int SEQ_FPS = 20;
    private MediaPlayer videoPlayer; // audio only
    private boolean videoReady, videoStarted, videoDone, videoFailed, videoPaused;
    private long videoStartT = -1;
    private long effT; // timeline time after the first-frame hold
    private long holdMs, lastRawT = -1;
    private final java.util.TreeMap<Integer, Bitmap> seqFrames = new java.util.TreeMap<>();
    private volatile int seqDecoded = -1;
    private volatile boolean seqFailed, seqStarted;
    private int seqDrawn = -1;
    private int seqCount() { return style == Logic.INTRO_VANISH ? 180 : 140; }
    private String seqDir() { return style == Logic.INTRO_VANISH ? "intro_vanish" : "intro_current"; }
    private final Bitmap car;
    private final int style; // Logic.INTRO_*
    private final boolean bundled;
    private final int floorColour;
    private final int floorMode;
    private final int glowColour;
    private RectF homeBox;
    void setHomeBox(RectF b) { homeBox = b; }
    private final Runnable done;
    /** Phase callbacks (v1.2.5): firstFrame fires on the first drawn
        frame (logo appearing — chime starts, dark cover can go);
        carIn fires when the car starts fading in (welcome voice
        starts). Sound is driven by what is actually on screen, so
        a stalled frame clock keeps sound and picture together. */
    Runnable firstFrame, carIn, glideStart, landed, settled;
    private boolean settledFired;
    long durMs() { return durT() + holdMs; } // live duration incl. late-video shift (watchdog cap)
    private boolean landedFired;
    private Bitmap wipeBmp;
    private final RectF wipeDst = new RectF(); // pre-rendered black fade band (landing wipe)
    private boolean carInFired, glideFired, firstFired;
    private final Paint groundPaint = new Paint();
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF centreBox = new RectF();
    private final RectF plateDst = new RectF(); // cover-fit, aspect kept
    private final RectF logoBox = new RectF();
    private final RectF box = new RectF();
    private Bitmap chromeS;   // pre-rendered chrome badge at logo size
    private Bitmap glowBmp;   // pre-rendered soft glow behind badge (v1.2.6)
    private final RectF glowBox = new RectF();
    private Bitmap groundBmp;
    private Bitmap plateBmp;
    private Bitmap bgBmp; // blue mist, Vanish style // Johal composite plate (magic centre) // pre-rendered dark ground (no per-frame gradient shader)
    /** Shine pre-rendered masked to the badge alpha, frame by frame,
        on a software canvas (see class comment): only the logo
        shines, never a rectangle around it. */
    private Bitmap[] shineFrames;
    private static final int SHINE_FRAMES = 28;
    /** Frame-driven clock: starts at first draw, capped per frame. */
    private final Logic.AnimClock clock = new Logic.AnimClock();
    private boolean finished;
    String finishReason = "";
    private boolean driving;
    private final long[] phaseAt = {-1, -1, -1, -1}; // logo, car, glide, landed (wall ms from first frame)
    private int glideFrames;      // drawn frames inside the glide phase
    private long maxGlideStep;    // largest anim-time step during glide
    private long lastT = -1;
    private long firstFrameWall = -1;
    private final Choreographer.FrameCallback frameCb = frameTimeNanos -> {
        if (finished || !driving) return;
        invalidate();
        Choreographer.getInstance().postFrameCallback(this.frameCb);
    };

    WelcomeAnim(Context c, Bitmap car, boolean bundled, int floorColour, int floorMode,
                int glowColour, RectF homeBox, int style, Runnable done) {
        super(c);
        this.car = car;
        this.bundled = bundled;
        this.floorColour = floorColour;
        this.floorMode = floorMode;
        this.glowColour = glowColour;
        this.homeBox = homeBox;
        this.style = Logic.introStyle(style);
        this.done = done;
        setClickable(true);
        setWillNotDraw(false); // FrameLayout defaults willNotDraw; logo/overlay must draw
        setElevation(24f);
        if (style == Logic.INTRO_CURRENT || style == Logic.INTRO_VANISH) {
            startSeqDecoder(); // decode during the S logo
            prepareAudio();
        }
        if (style == Logic.INTRO_VANISH) {
            // Pre-decode appearance frames during the 9s
            // disappearance video so reappearance never pays a
            // decode stall. Scaled to ~448px wide (home box size).
            new Thread(() -> {
                Bitmap[] frames = new Bitmap[APPEAR_FRAMES];
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inScaled = true; o.inDensity = 576; o.inTargetDensity = 448;
                    for (int i = 0; i < APPEAR_FRAMES; i++) {
                        java.io.InputStream in = getContext().getAssets().open(
                                String.format(java.util.Locale.ROOT, "vanish_appear/f%02d.webp", i + 1));
                        frames[i] = BitmapFactory.decodeStream(in, null, o);
                        in.close();
                    }
                } catch (Exception e) { Diag.log("WelcomeAnim appear frames failed: " + e); }
                int ok = 0; for (Bitmap f : frames) if (f != null) ok++;
                if (ok == APPEAR_FRAMES) appearFrames = frames;
                else Diag.log("WelcomeAnim appear frames incomplete " + ok + "/" + APPEAR_FRAMES + " (cutout fallback)");
            }, "vanish-appear-decode").start();
        }
        // No full-screen hardware layer: it forced a second
        // full-screen render+composite every frame on the vendor
        // GPU. Everything drawn here is a pre-rendered bitmap, so
        // the window's own hardware canvas is the cheap path.
    }

    private void startSeqDecoder() {
        new Thread(() -> {
            try {
                for (int i = 0; i < seqCount() && !finished; i++) {
                    while (!finished && i - Math.max(seqDrawn, 0) > 18) Thread.sleep(20);
                    if (finished) return;
                    java.io.InputStream in = getContext().getAssets().open(
                            String.format(java.util.Locale.ROOT, "%s/f%03d.webp", seqDir(), i + 1));
                    Bitmap f = BitmapFactory.decodeStream(in);
                    in.close();
                    if (f == null) throw new java.io.IOException("frame " + i + " undecodable");
                    synchronized (seqFrames) { seqFrames.put(i, f); }
                    seqDecoded = i;
                }
            } catch (Exception e) {
                seqFailed = true;
                Diag.log("WelcomeAnim intro frames failed: " + e);
            }
        }, "intro-frame-decode").start();
    }
    private void prepareAudio() {
        if (videoPlayer != null || finished) return;
        try {
            MediaPlayer mp = new MediaPlayer();
            AssetFileDescriptor afd = getResources().openRawResourceFd(style == Logic.INTRO_VANISH ? R.raw.vanish_disappear : R.raw.welcome_video);
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mp.setVolume(0.8f, 0.8f); // video chimes/dings stay (Johal)
            mp.setOnPreparedListener(x -> { videoReady = true; maybeStartVideo(); });
            mp.setOnCompletionListener(x -> { videoDone = true; });
            mp.setOnErrorListener((x, w, e) -> {
                videoFailed = true; videoDone = true;
                Diag.log("WelcomeAnim video audio error what=" + w + " extra=" + e);
                return true;
            });
            videoPlayer = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            videoFailed = true; videoDone = true;
            Diag.log("WelcomeAnim video audio prepare failed: " + e);
        }
    }
    private void maybeStartVideo() {
        if (videoStarted || finished) return;
        if (!videoReady || videoPlayer == null) return;
        if (effT < VIDEO_START) return; // first frame drawn calls again
        if (effT > VIDEO_START + videoDur()) { videoFailed = true; videoDone = true; releaseAudio(); return; }
        videoStarted = true;
        videoStartT = effT;
        try {
            // Audio prepare late: seek to where the frames already
            // are, so dings align with picture instead of trailing.
            long into = effT - VIDEO_START;
            if (into > 150) videoPlayer.seekTo((int) into);
            videoPlayer.start();
        } catch (RuntimeException e) { videoFailed = true; videoDone = true; }
        Diag.log("WelcomeAnim video audio start t=" + videoStartT);
    }
    /** Reverse camera / pause wins: video (and its dings) pause
        with the animation, resume where they left off. */
    void pauseVideo() {
        if (videoPlayer != null && videoStarted && !videoDone && !videoPaused) {
            try { videoPlayer.pause(); videoPaused = true; } catch (RuntimeException ignored) {}
        }
    }
    void resumeVideo() {
        if (videoPlayer != null && videoPaused && !finished) {
            try { videoPlayer.start(); videoPaused = false; } catch (RuntimeException ignored) {}
        }
    }
    private void releaseAudio() {
        if (videoPlayer != null) {
            try { videoPlayer.release(); } catch (RuntimeException ignored) {}
            videoPlayer = null;
        }
    }
    private void releaseVideo() {
        releaseAudio();
        synchronized (seqFrames) {
            for (Bitmap f : seqFrames.values()) if (f != null && !f.isRecycled()) f.recycle();
            seqFrames.clear();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!finished && !driving) {
            driving = true;
            Choreographer.getInstance().postFrameCallback(frameCb);
        }
        invalidate();
        post(this::invalidate);
    }

    @Override protected void onDetachedFromWindow() {
        driving = false;
        releaseVideo();
        if (appearFrames != null) { for (Bitmap f : appearFrames) if (f != null) f.recycle(); appearFrames = null; }
        Choreographer.getInstance().removeFrameCallback(frameCb);
        super.onDetachedFromWindow();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // Deliberate tap skips. Ignore the wake touch itself and any
        // phantom event in the first moments (screen-on touch noise
        // on head units must not kill the glide before it starts).
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && clock.time() > 600)
            finish("tap");
        return true;
    }

    long shownMs() { return clock.time(); }
    boolean isFinished() { return finished; }
    boolean glideStarted() { return glideFired; }

    void finish() { finish("complete"); }

    /** Every exit path names itself in the Diag line (v1.2.3): Johal
        reported the glide starting then suddenly home on v1.2.2, so
        the next test must show whether it completed, was tapped,
        paused out, or replaced — plus how many frames the glide
        actually rendered and its largest time step. */
    void finish(String reason) {
        if (finished) return;
        finished = true;
        finishReason = reason;
        driving = false;
        releaseVideo();
        Choreographer.getInstance().removeFrameCallback(frameCb);
        // One summary line only: Diag.log commits prefs synchronously,
        // so logging per phase would itself stall the animation.
        Diag.log("WelcomeAnim done reason=" + reason + " t=" + clock.time()
                + " frames=" + clock.frames + " glideFrames=" + glideFrames
                + " maxGlideStep=" + maxGlideStep
                + " stalls=" + clock.stalls + " maxDelta=" + clock.maxDelta
                + " phases(logo,car,glide,landed)=" + phaseAt[0] + "," + phaseAt[1]
                + "," + phaseAt[2] + "," + phaseAt[3]
                + " trace[" + Welcome.drainTrace() + "]");
        if (done != null) done.run();
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static float seg(long t, long a, long b) { return clamp((t - a) / (float) (b - a)); }
    /** Ease in-out cubic: gentle at both ends, one continuous motion. */
    private static float ease(float v) {
        v = clamp(v);
        return v < .5f ? 4 * v * v * v : 1 - (float) Math.pow(-2 * v + 2, 3) / 2;
    }
    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    /** Fit a bitmap of the given aspect into maxW x maxH, centred. */
    private static void fit(RectF out, float cx, float cy, float maxW, float maxH, float aspect) {
        float w = Math.min(maxW, maxH * aspect), h = w / aspect;
        out.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
    }

    @Override protected void onSizeChanged(int W, int H, int oldW, int oldH) {
        super.onSizeChanged(W, H, oldW, oldH);
        try { sizeChanged(W, H, oldW, oldH); }
        catch (Throwable e) { Diag.log("WelcomeAnim size failed (OOM?): " + e); }
    }
    private void sizeChanged(int W, int H, int oldW, int oldH) {
        if (W <= 0 || H <= 0) return;
        if (W == oldW && H == oldH && groundBmp != null) return; // no re-render storm
        groundPaint.setShader(new LinearGradient(0, 0, W, H,
                new int[] {0xFF000000, 0xFF000000}, null, Shader.TileMode.CLAMP));
        groundBmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        new Canvas(groundBmp).drawRect(0, 0, W, H, groundPaint);
        groundPaint.setShader(null);
        // Landing wipe band: soft black gradient, transparent ->
        // black -> transparent, pre-rendered once (no per-frame
        // shader allocation). Swept right-to-left over the car
        // panel on landing instead of the old landing flash.
        wipeBmp = Bitmap.createBitmap(256, 1, Bitmap.Config.ARGB_8888);
        Paint wp = new Paint();
        wp.setShader(new LinearGradient(0, 0, 256, 0,
                new int[] {0x00000000, 0xFF000000, 0x00000000},
                new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(wipeBmp).drawRect(0, 0, 256, 1, wp);
        if (bundled && style == Logic.INTRO_CURRENT) {
            // End-frame plate: fallback if video fails, and the
            // exact frame the glide crossfades from.
            plateBmp = BitmapFactory.decodeResource(getResources(), R.drawable.welcome_video_end);
        }
        if (style == Logic.INTRO_VANISH) {
            // Empty-mist end frame: fallback if video fails.
            plateBmp = BitmapFactory.decodeResource(getResources(), R.drawable.vanish_end);
        }
        if (style == Logic.INTRO_VANISH) { float ps = Math.max(W / 1280f, H / 720f); plateDst.set((W - 1280f * ps) / 2f, (H - 720f * ps) / 2f, (W + 1280f * ps) / 2f, (H + 720f * ps) / 2f); }
        if (car != null) {
            if (bundled && plateBmp != null) {
                // Plate cover-fitted (uniform scale, centred crop):
                // never stretched, whatever the display aspect.
                // Car box exactly where it sits in Johal's plate
                // (1280x800 design coords, smaller car 260,147-1020,612 on Johal bg,
                // plate = background+reflection only = car aspect), so takeover is seamless
                // and the car is never stretched or clipped (v1.5.1).
                // Video is 1280x720; car sits at x307-987, y153-553
                // in its end frame (measured). centreBox = that box
                // cover-fitted, so the glide starts exactly where
                // the video car stands — no pop, no jump.
                float ps = Math.max(W / 1280f, H / 720f);
                float px = (W - 1280f * ps) / 2f, py = (H - 720f * ps) / 2f;
                plateDst.set(px, py, px + 1280f * ps, py + 720f * ps);
                centreBox.set(px + 307f * ps, py + 153f * ps, px + 987f * ps, py + 553f * ps);
            } else fit(centreBox, W / 2f, H / 2f - H * 0.03f, W * 0.62f, H * 0.80f,
                    car.getWidth() / (float) car.getHeight());
            // Pre-render the car composite at centre size: the glide and
            // the home panel then reuse it, never re-rendering mid-frame.
            HeroArt.prewarm(car, Math.round(centreBox.width()), bundled, floorColour, floorMode);
        }
        // Factory chrome Suzuki S, segmented from Johal steering-wheel
        // photo (silhouette + bevel facets baked into the asset);
        // scaled once at display size. Its alpha is the shine mask.
        Bitmap badge = BitmapFactory.decodeResource(getResources(), R.drawable.suzuki_s);
        if (badge != null) {
            float size = Math.min(W, H) * 0.46f;
            fit(logoBox, W / 2f, H / 2f, size, size,
                    badge.getWidth() / (float) badge.getHeight());
            int lw = Math.max(2, Math.round(logoBox.width()));
            int lh = Math.max(2, Math.round(logoBox.height()));
            chromeS = Bitmap.createScaledBitmap(badge, lw, lh, true);
            // Soft glow bloom behind the badge:
            // radial gradient pre-rendered once, theme-tinted.
            int gw = Math.round(lw * 2.3f), gh = Math.round(lh * 2.3f);
            glowBmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
            if (glowBmp != null) {
            Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            int gc = glowColour & 0x00FFFFFF;
            glowPaint.setShader(new RadialGradient(gw / 2f, gh / 2f, gw / 2f,
                    new int[] {0xB3000000 | gc, 0x66000000 | gc, 0x00000000 | gc}, // v1.6.25: clearly visible backlit glow (was ~46/255 effective, looked gone)
                    new float[] {0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            new Canvas(glowBmp).drawRect(0, 0, gw, gh, glowPaint);
            }
            // Pre-render the shine masked to the badge alpha on a
            // SOFTWARE canvas, where PorterDuff DST_IN is exact.
            // Hardware saveLayer+DST_IN on the Topway firmware left
            // the whole logo-box rectangle shining (Johal, v1.2.1).
            shineFrames = new Bitmap[SHINE_FRAMES];
            float bandW = lw * 0.30f;
            Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint mask = new Paint(Paint.FILTER_BITMAP_FLAG);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            for (int i = 0; i < SHINE_FRAMES; i++) {
                float sweep = (i + 0.5f) / SHINE_FRAMES;
                float bandX = lerp(-lw * 0.25f, lw * 1.25f, sweep);
                Bitmap f = Bitmap.createBitmap(lw, lh, Bitmap.Config.ARGB_8888);
                Canvas fc = new Canvas(f);
                band.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, 0,
                        new int[] {0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF},
                        new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                fc.drawRect(0, 0, lw, lh, band);
                fc.drawBitmap(chromeS, 0, 0, mask);
                shineFrames[i] = f;
            }
        }
    }

    @Override public void draw(Canvas c) {
        if (finished) return;
        try { drawInner(c); }
        catch (Throwable e) { // v1.6.20: never sit pitch black on a draw failure
            Diag.log("WelcomeAnim draw failed: " + e);
            finish("draw-failed");
        }
    }
    private void drawInner(Canvas c) {
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        long wall = SystemClock.elapsedRealtime();
        if (firstFrameWall < 0) firstFrameWall = wall;
        long rawT = clock.frame(wall);
        // Hold the timeline at the video start until the first
        // frame is decoded (max 1.5s): frames and their audio
        // then start together, never sound-first or picture-late.
        if (style != Logic.INTRO_ORIGINAL && !seqStarted && !seqFailed
                && rawT - holdMs >= VIDEO_START && seqDecoded < 0
                && holdMs < 1500 && lastRawT >= 0) holdMs += rawT - lastRawT;
        lastRawT = rawT;
        long t = rawT - holdMs;
        effT = t;
        if (style != Logic.INTRO_ORIGINAL && !seqFailed && !seqStarted
                && t >= VIDEO_START && seqDecoded < 0 && holdMs >= 1500) {
            seqFailed = true; // plate fallback owns it; audio still plays
            Diag.log("WelcomeAnim intro frames never ready, plate fallback");
        }
        if (style != Logic.INTRO_ORIGINAL && seqFailed && t >= VIDEO_START) maybeStartVideo();
        // Fullscreen cover-fit computed from the LIVE view size
        // every frame. The cached plateDst could be measured
        // against a stale/smaller size, leaving the video inset
        // with dashboard showing on the right (Johal, v1.6.25).
        float ps = Math.max(W / 1280f, H / 720f);
        plateDst.set((W - 1280f * ps) / 2f, (H - 720f * ps) / 2f,
                (W + 1280f * ps) / 2f, (H + 720f * ps) / 2f);
        if (bundled && plateBmp != null && style == Logic.INTRO_CURRENT)
            centreBox.set(plateDst.left + 307f * ps, plateDst.top + 153f * ps,
                    plateDst.left + 987f * ps, plateDst.top + 553f * ps);
        long videoOutStart = style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_START) : glideStartT();
        long videoOutEnd = style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_END) : glideStartT() + 900;
        boolean seqWindow = style != Logic.INTRO_ORIGINAL && !seqFailed
                && t >= VIDEO_START && t < videoOutEnd;
        if (seqWindow) {
            // Black under the sequence: dashboard never shows
            // through a fade or an edge. Lifts with the ground
            // timing at glide/background-out so the dashboard
            // reveals around the travelling car, no black veil.
            float lift = ease(seg(t, videoOutStart, videoOutStart + 350));
            bmpPaint.setAlpha(Math.round(255 * (1 - lift)));
            bmpPaint.setColor(0xFF000000);
            c.drawRect(0, 0, W, H, bmpPaint);
            bmpPaint.setAlpha(255);
        }
        if (style == Logic.INTRO_VANISH && plateBmp != null && t >= VIDEO_START && t < videoOutEnd) {
            // Empty-mist plate UNDER the disappearance frames.
            float pa = ease(seg(t, VIDEO_START, VIDEO_START + 250))
                    * (1 - ease(seg(t, videoOutStart, videoOutEnd)));
            bmpPaint.setAlpha(Math.round(255 * pa));
            c.drawBitmap(plateBmp, null, plateDst, bmpPaint);
            bmpPaint.setAlpha(255);
        }
        if (seqWindow) {
            float va = ease(seg(t, VIDEO_START, VIDEO_START + 250))
                    * (1 - ease(seg(t, videoOutStart, videoOutEnd)));
            int idx = (int) Math.min(seqCount() - 1, (t - VIDEO_START) * SEQ_FPS / 1000);
            Bitmap frame = null; int frameIdx = -1;
            synchronized (seqFrames) {
                java.util.Map.Entry<Integer, Bitmap> e = seqFrames.floorEntry(idx);
                if (e != null) { frame = e.getValue(); frameIdx = e.getKey(); }
                // Recycle frames the timeline has passed.
                java.util.Iterator<java.util.Map.Entry<Integer, Bitmap>> it =
                        seqFrames.entrySet().iterator();
                while (it.hasNext()) {
                    java.util.Map.Entry<Integer, Bitmap> en = it.next();
                    if (en.getKey() < frameIdx - 1) {
                        if (en.getValue() != null && !en.getValue().isRecycled())
                            en.getValue().recycle();
                        it.remove();
                    } else break;
                }
            }
            if (frame != null && !frame.isRecycled()) {
                seqDrawn = frameIdx;
                if (!seqStarted) { seqStarted = true; maybeStartVideo(); }
                if (va > 0.01f) {
                    RectF dst = plateDst;
                    if (style == Logic.INTRO_CURRENT && t >= glideStartT() && homeBox != null && centreBox.width() > 0) {
                        // Frames follow the glide box exactly, so
                        // frame car and cutout car coincide through
                        // the crossfade — no ghost double car. The
                        // black under-layer is already down; the
                        // dashboard reveals as ground lifts in the
                        // overlay... ground is suppressed while
                        // videoUnder, so fade the black out here.
                        float g = ease(seg(t, glideStartT(), glideEndT()));
                        float sc = lerp(centreBox.width(), homeBox.width(), g) / centreBox.width();
                        float bcx = lerp(centreBox.centerX(), homeBox.centerX(), g);
                        float bcy = lerp(centreBox.centerY(), homeBox.centerY(), g);
                        dst = new RectF(bcx + (plateDst.left - centreBox.centerX()) * sc,
                                bcy + (plateDst.top - centreBox.centerY()) * sc,
                                bcx + (plateDst.right - centreBox.centerX()) * sc,
                                bcy + (plateDst.bottom - centreBox.centerY()) * sc);
                    }
                    bmpPaint.setAlpha(Math.round(255 * va));
                    c.drawBitmap(frame, null, dst, bmpPaint);
                    bmpPaint.setAlpha(255);
                }
            }
        }
        boolean videoUnder = seqWindow;
        drawOverlay(c, t, videoUnder, wall);
    }

    private void drawOverlay(Canvas c, long t, boolean videoUnder, long wall) {
        int W = getWidth(), H = getHeight();
        if (!carInFired && t >= carInT()) {
            carInFired = true;
            if (carIn != null) carIn.run(); // car starts fading in now
        }
        if (phaseAt[0] < 0) phaseAt[0] = wall - firstFrameWall;
        if (phaseAt[1] < 0 && t >= carInT()) phaseAt[1] = wall - firstFrameWall;
        if (phaseAt[2] < 0 && t >= glideStartT()) phaseAt[2] = wall - firstFrameWall;
        if (phaseAt[3] < 0 && t >= glideEndT()) phaseAt[3] = wall - firstFrameWall;
        if (t >= glideStartT() && t <= glideEndT()) {
            glideFrames++;
            if (lastT >= glideStartT()) maxGlideStep = Math.max(maxGlideStep, t - lastT);
        }
        lastT = t;
        long dur = durT();
        if (t >= dur) { finish("complete"); return; }

        float glide = ease(seg(t, glideStartT(), glideEndT()));
        // Dark ground lifts FAST at glide start (first 350ms) so the
        // real dashboard is visible under the glide. Fading the black
        // ground over the whole 1.8s glide left a black veil over the
        // widgets for most of it (Johal, v1.6.5: "black thingy").
        // Ground stays fully opaque until glide starts: no home flash.
        int groundAlpha = style == Logic.INTRO_VANISH
                ? (plateBmp != null && t >= VIDEO_START ? 0 // mist plate owns ground; black over it = black gap
                        : Math.round(255 * (1 - ease(seg(t, vt(VANISH_BG_OUT_START), vt(VANISH_BG_OUT_END))))))
                : Math.round(255 * (1 - ease(seg(t, glideStartT(), glideStartT() + 350))));
        if (!videoUnder && groundAlpha > 0 && groundBmp != null) {
            bmpPaint.setAlpha(groundAlpha);
            c.drawBitmap(groundBmp, 0, 0, bmpPaint);
            bmpPaint.setAlpha(255);
        }

        // Magic centre (v1.5.0): Johal's composite plate emerges
        // from black — background a hair first (dim plate), then
        // full brightening as car fades in; crossfades out on glide.
        if (!videoUnder && plateBmp != null && style != Logic.INTRO_VANISH) { // Vanish plate drawn under video above
            float pa = style == Logic.INTRO_VANISH
                    ? ease(seg(t, VIDEO_START, VIDEO_START + 250)) * (1 - ease(seg(t, vt(VANISH_BG_OUT_START), vt(VANISH_BG_OUT_END))))
                    : ease(seg(t, CAR_IN_START, CAR_IN_END))
                    * (1 - ease(seg(t, glideStartT(), glideStartT() + 900))); // end-frame out over 900ms of glide: no car pop
            if (pa > 0.01f) {
                bmpPaint.setAlpha(Math.round(255 * pa));
                RectF dst = plateDst;
                if (style == Logic.INTRO_CURRENT && t >= glideStartT() && homeBox != null && centreBox.width() > 0) {
                    // Same glide-follow transform as the video, so
                    // the fallback plate car never ghosts.
                    float sc = box.width() > 0 ? lerp(centreBox.width(), homeBox.width(), glide) / centreBox.width() : 1f;
                    float bcx = lerp(centreBox.centerX(), homeBox.centerX(), glide);
                    float bcy = lerp(centreBox.centerY(), homeBox.centerY(), glide);
                    dst = new RectF(bcx + (plateDst.left - centreBox.centerX()) * sc,
                            bcy + (plateDst.top - centreBox.centerY()) * sc,
                            bcx + (plateDst.right - centreBox.centerX()) * sc,
                            bcy + (plateDst.bottom - centreBox.centerY()) * sc);
                }
                c.drawBitmap(plateBmp, null, dst, bmpPaint);
                bmpPaint.setAlpha(255);
            }
        }

        // Suzuki S: fades in immediately, shine L -> R, fades out as
        // the car fades in.
        float logoAlpha = Math.min(ease(seg(t, 0, LOGO_IN_END)),
                1 - ease(seg(t, LOGO_OUT_START, LOGO_OUT_END)));
        if (logoAlpha > 0.01f && chromeS != null) {
            if (glowBmp != null) {
                float bloom = 0.82f + 0.18f * ease(seg(t, 0, 750));
                float gw = logoBox.width() * 2.3f * bloom, gh = logoBox.height() * 2.3f * bloom;
                float cx = logoBox.centerX(), cy = logoBox.centerY();
                glowBox.set(cx - gw / 2, cy - gh / 2, cx + gw / 2, cy + gh / 2);
                bmpPaint.setAlpha(Math.round(255 * logoAlpha * Logic.glowPulse(t) * 0.95f));
                c.drawBitmap(glowBmp, null, glowBox, bmpPaint);
            }
            bmpPaint.setAlpha(Math.round(255 * logoAlpha));
            c.drawBitmap(chromeS, null, logoBox, bmpPaint);
            float sweep = seg(t, SHINE_START, SHINE_END);
            if (sweep > 0 && sweep < 1 && shineFrames != null) {
                int fi = Math.min(SHINE_FRAMES - 1, (int) (sweep * SHINE_FRAMES));
                shinePaint.setAlpha(Math.round(255 * logoAlpha));
                c.drawBitmap(shineFrames[fi], null, logoBox, shinePaint);
            }
            bmpPaint.setAlpha(255);
        }


        if (style == Logic.INTRO_VANISH) {
            // Vanish videos (Johal): disappearance video plays
            // above (videoUnder) / empty-mist plate fallback, its
            // background lifts revealing home with empty car space
            // (gauge car hidden), then the alpha appearance frames
            // reappear the car exactly in the home box — final
            // frame car bbox mapped onto homeBox, so handoff to
            // the gauge car has no pop. Black shadow settles under
            // it as it appears (no reflection).
            if (homeBox != null && t >= vt(VANISH_IN_START)) {
                // Appearance video has NO sound (Johal):
                // only disappearance/current video audio plays.
                float handoff = 1 - ease(seg(t, vt(VANISH_HANDOFF), vt(VANISH_DUR)));
                float shadowA = ease(seg(t, vt(VANISH_IN_START), vt(VANISH_IN_END))) * handoff;
                if (car != null && shadowA > 0.01f)
                    HeroArt.drawFloor(c, car, homeBox, shadowA, bundled, floorColour, floorMode);
                Bitmap[] frames = appearFrames;
                if (frames == null) appearFallbackLatched = true;
                int fi = (int) Math.min(APPEAR_FRAMES - 1,
                        Math.max(0, (t - vt(VANISH_IN_START)) * APPEAR_FRAMES
                                / (VANISH_IN_END - VANISH_IN_START)));
                Bitmap cur = (!appearFallbackLatched && frames != null) ? frames[fi] : null;
                if ((cur == null || cur.isRecycled()) && car != null && handoff > 0.01f) {
                    // Frames still decoding: fade the cutout in
                    // rather than popping when they land.
                    HeroArt.drawCar(c, car, homeBox,
                            ease(seg(t, vt(VANISH_IN_START), vt(VANISH_IN_END))) * handoff,
                            bundled, floorColour, floorMode);
                }
                if (cur != null && !cur.isRecycled() && handoff > 0.01f) {
                    Bitmap f = cur;
                    if (f != null && !f.isRecycled()) {
                        // Crop 440,210 1080x650; final car bbox in
                        // crop 20,17-1054,629 maps onto homeBox.
                        float sx = homeBox.width() / 1034f, sy = homeBox.height() / 612f;
                        box.set(homeBox.left - 20f * sx, homeBox.top - 17f * sy,
                                homeBox.left + 1060f * sx, homeBox.top + 633f * sy);
                        bmpPaint.setAlpha(Math.round(255 * handoff));
                        c.drawBitmap(f, null, box, bmpPaint);
                        bmpPaint.setAlpha(255);
                    }
                }
            }
            if (!settledFired && t >= vt(VANISH_IN_END)) { settledFired = true; if (settled != null) settled.run(); }
            if (!landedFired && t >= vt(VANISH_HANDOFF)) { landedFired = true; if (landed != null) landed.run(); }
            if (!firstFired) { firstFired = true; if (firstFrame != null) firstFrame.run(); }
            if (!glideFired && t >= vt(VANISH_BG_OUT_START)) { glideFired = true; if (glideStart != null) glideStart.run(); }
            return;
        }

        // The car: fades in at centre (no slide-in), holds, then one
        // continuous glide to the exact standing home box.
        // With a plate, its car IS the centre car: drawing the cutout
        // over it double-drew a mismatched ghost that popped when the
        // plate faded. Cutout crossfades in only as plate fades out.
        float carAlpha = plateBmp != null
                ? ease(seg(t, glideStartT(), glideStartT() + 900))
                : ease(seg(t, CAR_IN_START, CAR_IN_END));
        if (carAlpha > 0.01f && car != null) {
            if (glide <= 0 || homeBox == null) {
                box.set(centreBox); // plain fade-in at centre, no rise/scale
            } else {
                box.set(lerp(centreBox.left, homeBox.left, glide),
                        lerp(centreBox.top, homeBox.top, glide),
                        lerp(centreBox.right, homeBox.right, glide),
                        lerp(centreBox.bottom, homeBox.bottom, glide));
            }
            // Car picture only until landed; black contact shadow
            // ramp in together after arrival at home (never slide
            // with the car — Johal's rule).
            float floorAlpha = ease(seg(t, reflStartT(), reflEndT()))
                    * (1 - ease(seg(t, handoffT(), dur))); // overlay shadow fades as gauge shadow takes over: no double-dark flash
            // Home shadow fades in only after landing via
            // floorAlpha (never slides with the car).
            float handoff = 1 - ease(seg(t, handoffT(), dur));
            HeroArt.draw(c, car, box, carAlpha * handoff, floorAlpha, bundled, floorColour, floorMode);
        }
        // Landing effect (Johal, 31 Dec): soft black fade wipe
        // sweeping right-to-left over the car panel as the shadow
        // settles — intentional, subtle, replaces the landing
        // flash. Peak alpha low; gone before handoff completes.
        if (wipeBmp != null && homeBox != null && t >= reflStartT() && t < dur) {
            float k = seg(t, reflStartT(), dur);
            float bandW = homeBox.width() * 0.85f;
            float cx = lerp(homeBox.right + bandW / 2, homeBox.left - bandW / 2, ease(k));
            float env = (float) Math.sin(Math.PI * Math.min(1f, k * 1.15f));
            bmpPaint.setAlpha(Math.round(88 * env));
            wipeDst.set(cx - bandW / 2, homeBox.top - homeBox.height() * 0.12f,
                    cx + bandW / 2, homeBox.bottom + homeBox.height() * 0.22f);
            c.save();
            c.clipRect(homeBox.left - 24, homeBox.top - homeBox.height() * 0.12f,
                    homeBox.right + 24, homeBox.bottom + homeBox.height() * 0.22f);
            c.drawBitmap(wipeBmp, null, wipeDst, bmpPaint);
            c.restore();
            bmpPaint.setAlpha(255);
        }
        if (!settledFired && t >= glideEndT()) { settledFired = true; if (settled != null) settled.run(); }
        if (!landedFired && t >= handoffT()) {
            landedFired = true;
            if (landed != null) landed.run(); // gauge car in under fading overlay
        }
        if (!firstFired) { firstFired = true; if (firstFrame != null) firstFrame.run(); }
        if (!glideFired && t >= glideStartT()) {
            glideFired = true;
            if (glideStart != null) glideStart.run(); // ground lifts: cover can go now
        }
    }
}
