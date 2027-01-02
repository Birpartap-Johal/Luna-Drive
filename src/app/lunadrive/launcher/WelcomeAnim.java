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
    private static volatile java.lang.ref.SoftReference<Bitmap[]> cachedAppearance = new java.lang.ref.SoftReference<>(null);
    private static volatile int cachedAppearanceSample;
    private boolean appearanceDecisionMade;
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
    // Voice when the Swift first clearly appears (v1.6.30):
    // Original 1.4s, Current/Vanish 4.2s (1.4 logo + 2.8 video).
    private long carInT() { return Logic.introVoiceAtMs(style); }
    // v1.6.27 (10000% fix): NO video surface at all. Every
    // surface path failed on Johal's Topway unit — manual
    // TextureView.draw (v1.6.24 static plate), animated WebP
    // delta glitch (v1.6.25), TextureView child (v1.6.26:
    // never rendered, fallback plate + audio killed). The
    // videos are now INDIVIDUAL WebP frames decoded by a paced
    // background thread into a ring buffer and drawn on the
    // normal canvas — the exact path the S logo, car cutout
    // and Vanish appearance frames already prove works on
    // this unit. Video audio is a separate MP3 (Johal's
    // chimes/dings) started on the same timeline frame the
    // first picture frame shows: sync by timeline, and audio
    // can never be killed by a picture failure.
    // v1.6.29: crossfade blend REMOVED (ghosted checker dots).
    // v1.6.30 crisp+lag (Johal video): HQ pack is EXACT
    // 1280x800 q82 (centre crop from 1080p, aspect preserved,
    // never stretched) drawn 1:1, no scale/filter pass — the
    // old 1280x720 pack was upscaled by the 800px screen.
    // Lag: two decode threads (even/odd frames, each owns its
    // ring slots), smaller ring, inBitmap reuse (no 4MB alloc
    // churn/GC per frame), first frames pre-decoded during the
    // S logo, no pack download during a playing intro.
    // Bundled fallback stays 896x504/15fps cover-fit.
    private static final int SEQ_FPS = 15; // v1.6.44: deeper pre-decode headroom during logo
    private volatile int seqFps = SEQ_FPS;
    private boolean seqHq;
    private boolean seqReduced; // light 24fps decode selected only before playback
    private boolean seqFast; // snapshot for the whole decode generation
    private final int seqRing;
    private final IntroFrameBuffer<Bitmap> seqFrames;
    private volatile boolean seqStop, seqFailed;
    private volatile int seqGen; // bumped on fallback/stop: old decode threads exit
    private boolean seqFallbackTried;
    private volatile long seqDeadlineBase = VIDEO_START; // per decode attempt
    private volatile int seqLastIdx = -1;

    private volatile int seqDrawnIdx = -1; // frame actually drawn (deadline key, v1.6.34)
    private int seqDrawnCount; // video frames actually painted (finish log, v1.6.39)
    // v1.6.41 intro diagnostic counters, persisted at finish for
    // Settings > Intro diagnostic. On-screen DIAG strip removed
    // v1.6.43 at Johal's request after it identified frame lag.
    private final java.util.concurrent.atomic.AtomicInteger diagDecodeOk = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger diagDecodeFail = new java.util.concurrent.atomic.AtomicInteger();
    private int diagDrawCalls, diagPlateDrawn, diagUniqueFrames, diagMaxFrameLag;
    private final java.util.concurrent.atomic.AtomicLong decodeWallTotal = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong decodeCpuTotal = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicInteger decodeSamples = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger fastCacheMisses = new java.util.concurrent.atomic.AtomicInteger();
    private long drawCostTotal, drawCostMax;
    private int drawCostSamples;
    // v1.6.52 logo hold + decode diagnosis (Johal 8f96 purple
    // blank, appearance back): timeline freezes at the S until
    // enough contiguous frames are decoded; timeout falls back
    // HQ -> bundled -> plate instead of starting into emptiness.
    private boolean logoHoldReleased;
    private boolean pictureStarted;
    private final Logic.LogoLoading logoLoading = new Logic.LogoLoading();
    private long logoLastDraw = -1;
    private long logoPausedAt = -1;
    private volatile boolean appearDecodeDone;
    private volatile int appearReadyCount;
    private volatile boolean seqAudioUnavailable;
    private String logoReleaseReason = "none";
    private long logoHoldStartWall = -1, diagLogoHoldMs = -1;
    private int diagReadyAtRelease = -1;
    private long decodeStartWall = -1;
    private volatile long diagFirstDecodeMs = -1, diagReadyMs = -1;
    private int lastDrawnSeen = -1;
    private long lastDrawnAdvanceWall = -1;
    private volatile boolean diagCanvasHw;
    private volatile String diagFrameInfo = "none";
    private final Paint basePaint = new Paint();
    private MediaPlayer seqAudio;
    private volatile boolean seqAudioReady;
    private boolean seqAudioStarted, seqAudioPaused, seqAudioDriftPaused;
    private long seqAudioSyncT; // last drift check (anim ms)
    private volatile long effT; // decode threads pace on this: plain long went stale on wake (v1.6.34)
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
    Runnable firstFrame, carIn, glideStart, landed, settled, pictureShown;
    Runnable drawn; // every successful draw (wake cover lift, v1.6.33)
    private boolean settledFired;
    long durMs() { return durT(); } // frame timeline never shifts (watchdog cap)
    private boolean landedFired;
    private Bitmap wipeBmp;
    private final RectF wipeDst = new RectF(); // pre-rendered black fade band (landing wipe)
    private boolean carInFired, glideFired, firstFired;
    private final Paint groundPaint = new Paint();
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF centreBox = new RectF();
    private final RectF plateDst = new RectF(); // 1280x720 plate/bundled cover-fit, aspect kept
    private final RectF frameDst = new RectF(); // HQ exact-native dst (1280x800 design)
    private final Paint seqPaint = new Paint(); // no filter at 1:1 (crisp); filter only while gliding
    private final RectF logoBox = new RectF();
    private final RectF box = new RectF();
    private Bitmap chromeS;   // pre-rendered chrome badge at logo size
    private static Bitmap cacheChrome, cacheGlow, cachePlate; private static Bitmap[] cacheShine;
    private static String cacheKey; private boolean cachedAssets;
    private Bitmap glowBmp;   // pre-rendered soft glow behind badge (v1.2.6)
    private final RectF glowBox = new RectF();
    private Bitmap groundBmp;
    private Bitmap plateBmp;
    private Bitmap bgBmp; // blue mist, Vanish style // Johal composite plate (magic centre) // pre-rendered dark ground (no per-frame gradient shader)
    /** Shine pre-rendered masked to the badge alpha, frame by frame,
        on a software canvas (see class comment): only the logo
        shines, never a rectangle around it. */
    private Bitmap[] shineFrames;
    private static final int SHINE_FRAMES = 24; // half-size masked frames: smoother, less total raster work
    /** Frame-driven clock: starts at first draw, capped per frame. */
    private final Logic.AnimClock clock = new Logic.AnimClock();
    private volatile boolean finished;
    private boolean paused;
    String finishReason = "";
    private boolean driving;
    private final long[] phaseAt = {-1, -1, -1, -1}; // logo, car, glide, landed (wall ms from first frame)
    private int glideFrames;      // drawn frames inside the glide phase
    private long maxGlideStep;    // largest anim-time step during glide
    private long lastT = -1;
    private long firstFrameWall = -1;
    private long lastInvalidateWall;
    private long lastDrawWall;
    private int requestedVideoIndex = -1;
    private volatile int cbStyle; // frameCb cannot read final style pre-init
    private final Choreographer.FrameCallback frameCb = frameTimeNanos -> {
        if (finished || !driving) return;
        // v1.6.44 (Johal flashing/not smooth): software-layer
        // full-view raster at 60Hz redrew the same 24fps video
        // frame 2-3x, saturating CPU so decode fell behind,
        // HQ fell back to bundled (dots) and frames flashed.
        // During the steady video segment redraw at ~30Hz;
        // logo/glide/appearance keep full rate.
        long now = SystemClock.elapsedRealtime();
        long t = effT;
        long steadyEnd = cbStyle == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_START) : VIDEO_START + VIDEO_DUR + shift;
        boolean steadyVideo = cbStyle != Logic.INTRO_ORIGINAL
                && t >= VIDEO_START + 300 && t < steadyEnd;
        boolean heldLogo = !logoHoldReleased && cbStyle != Logic.INTRO_ORIGINAL
                && t == LOGO_OUT_START;
        // Request a draw on the next source-frame boundary, not a
        // 33ms wall-clock poll (at 60Hz that quantizes to 33/50ms).
        // The software layer need not redraw an unchanged full-screen image.
        boolean needsDraw = !steadyVideo;
        if (steadyVideo && this.textureVideo != null) {
            needsDraw = now - lastInvalidateWall >= 80; // native layer animates independently
        } else if (steadyVideo) {
            int target = seqIdxAt(t + Math.max(0, now - lastDrawWall));
            if (target != requestedVideoIndex || now - lastInvalidateWall >= 65) {
                requestedVideoIndex = target;
                needsDraw = true;
            }
        } else if (heldLogo) needsDraw = now - lastInvalidateWall >= 30;
        else if (cbStyle == Logic.INTRO_VANISH && t >= vt(VANISH_IN_START) && t < vt(VANISH_IN_END))
            needsDraw = now - lastInvalidateWall >= 33;
        if (!paused && needsDraw) {
            lastInvalidateWall = now;
            invalidate();
        }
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
        cbStyle = this.style;
        this.done = done;
        long available = 512L * 1024 * 1024;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo info = new android.app.ActivityManager.MemoryInfo();
            if (am != null) { am.getMemoryInfo(info); available = info.availMem; }
        } catch (RuntimeException ignored) {}
        seqRing = Logic.introBufferCapacity(Runtime.getRuntime().maxMemory(), available);
        seqFrames = new IntroFrameBuffer<>(seqRing);
        setClickable(true);
        setWillNotDraw(false); // FrameLayout defaults willNotDraw; logo/overlay must draw
        setElevation(24f);
        // v1.6.39 (Johal wake video): S logo drew, then the whole
        // Current video segment was the purple dashboard root, then
        // the glide car drew — despite an opaque black base rect
        // drawn first in draw(). The animation canvas itself was
        // compositing transparent on wake (vendor HWUI + mutable
        // inBitmap-reused 1280x800 frames being overwritten by the
        // decode threads while the GPU held them). Software layer
        // rasterizes synchronously on the CPU: what draw() paints
        // is what shows, bitmap reuse can never race the GPU, and
        // an opaque black background means the root can never show
        // through even between draws. 1:1 frame blit is memcpy-
        // class; redundant fullscreen fills removed below.
        setBackgroundColor(0xFF000000);
        Welcome.introBusyUntil = SystemClock.elapsedRealtime() + durT() + Logic.LOGO_LOAD_MAX_MS + 5000; // bounded loading + playback
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        if (this.style == Logic.INTRO_VANISH) seqStop = true; // native video prepares after attachment
    }
    private VanishVideo textureVideo;
    private boolean textureCompleted;
    private volatile Bitmap textureEndFrame;
    private final RectF textureEndDst = new RectF();
    private String textureResult = "not-used";
    private long textureFallbackHold = -1;
    void attachTexture(FrameLayout parent) {
        if (style != Logic.INTRO_VANISH || textureVideo != null || finished) return;
        if (!parent.isHardwareAccelerated()) {
            textureResult = "no-hardware-window";
            setupFrames();
            return;
        }
        textureVideo = new VanishVideo(parent);
        decodeStartWall = SystemClock.elapsedRealtime();
        textureResult = "preparing";
        // Decode the single matching end still while the logo is on.
        // No bitmap decoding is required for the moving native video.
        Thread endLoader = new Thread(this::loadTextureEndFrame, "vanish-end-frame");
        endLoader.setPriority(Thread.NORM_PRIORITY - 1);
        endLoader.start();
    }
    private void loadTextureEndFrame() {
        if (finished || textureEndFrame != null) return;
        try {
            Bitmap b = BitmapFactory.decodeResource(getResources(), R.drawable.vanish_video_end);
            synchronized (this) {
                if (!finished && textureEndFrame == null) textureEndFrame = b;
            }
        } catch (Throwable e) { Diag.log("VanishTexture end-frame load failed: " + e); }
    }
    private void textureFallback(String reason) {
        if (textureVideo == null) return;
        textureVideo.fail(reason);
        textureResult = "fallback: " + reason;
        textureVideo = null;
        seqDeadlineBase = Math.max(effT, VIDEO_START);
        setupFrames();
        if (logoHoldReleased) textureFallbackHold = SystemClock.elapsedRealtime();
    }
    /** Drive car and handoff events from native media time, not canvas stalls. */
    private long textureTime(long t, long wall) {
        if (textureVideo == null) {
            if (textureFallbackHold >= 0) {
                if (seqFrames.latest(seqIdxAt(effT)) == null && wall - textureFallbackHold < 1800) {
                    clock.setTime(effT);
                    return effT;
                }
                textureFallbackHold = -1;
                seqDeadlineBase = Math.max(effT, VIDEO_START);
            }
            return t;
        }
        VanishVideo v = textureVideo;
        if (v.failed) { textureFallback(v.failure); clock.setTime(effT); return effT; }
        if (t < VIDEO_START && !v.started) return t;
        v.start();
        if (!v.started || v.updates == 0) {
            if (v.failed || (v.started && wall - v.startedAt >= 2200))
                textureFallback(v.failed ? v.failure : "no texture frames");
            clock.setTime(VIDEO_START);
            return VIDEO_START;
        }
        int pos = v.position();
        if (v.failed || (!v.completed && wall - v.lastUpdate > 2200)) {
            textureFallback(v.failed ? v.failure : "video stalled");
            clock.setTime(effT);
            return effT;
        }
        startPicture();
        textureResult = "playing (TextureView)";
        if (v.completed || pos >= v.duration - 20) {
            textureResult = "complete (" + v.updates + " updates, max gap " + v.maxGap + "ms)";
            textureCompleted = true;
            // In the unlikely event the preload has not finished, never
            // substitute the differently cropped legacy background.
            if (textureEndFrame == null) loadTextureEndFrame();
            v.close();
            textureVideo = null;
            clock.setTime(VANISH_BG_OUT_START);
            return VANISH_BG_OUT_START;
        }
        v.view.setAlpha(Math.max(.01f, ease(seg(pos, 0, 250))));
        long mediaT = Math.max(effT, VIDEO_START + Math.min(VANISH_VIDEO_DUR - 1, pos));
        clock.setTime(mediaT);
        return mediaT;
    }
    private boolean appearDecodeStarted;
    private void startAppearDecode() {
        if (appearDecodeStarted) return;
        appearDecodeStarted = true;
        // Alpha clip only occupies the home tile, not the full screen.
        // 540px decoded width exceeds that tile on the 1280x800 headunit;
        // larger tiles retain the old higher resolution.
        final int sample = homeBox != null && homeBox.width() <= 500 ? 2 : 1;
        Bitmap[] cached = cachedAppearanceSample == sample ? cachedAppearance.get() : null;
        if (cached != null) { appearFrames = cached; appearReadyCount = APPEAR_FRAMES; appearDecodeDone = true; Diag.log("WelcomeAnim reused appearance cache"); return; }
        // Only one worker, and never compete when the main video is
        // starved of decoded frames, unless appearance deadline is near.
        Thread th = new Thread(() -> {
            Bitmap[] frames = new Bitmap[APPEAR_FRAMES];
            int ok = 0;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.ARGB_8888; // keep alpha
                o.inSampleSize = sample;
                if (sample == 1) { o.inScaled = true; o.inDensity = 576; o.inTargetDensity = 448; }
                for (int i = 0; i < APPEAR_FRAMES && !finished; i++) {
                    while (!finished && !seqStop && effT < vt(VANISH_IN_START) - 2000
                            && seqFrames.readyAhead(seqIdxAt(effT)) < 8) {
                        SystemClock.sleep(30);
                    }
                    if (finished) break;
                    try (java.io.InputStream in = getContext().getAssets().open(
                            String.format(java.util.Locale.ROOT, "vanish_appear/f%02d.webp", i + 1))) {
                        frames[i] = BitmapFactory.decodeStream(in, null, o);
                        if (frames[i] != null) {
                            ok++;
                            appearReadyCount = ok;
                            if (i % 4 == 3) synchronized (this) { if (!finished) appearFrames = frames.clone(); }
                        }
                    }
                }
            } catch (Throwable e) { Diag.log("WelcomeAnim appear frames failed: " + e); }
            synchronized (this) {
                if (finished) return;
                if (ok == APPEAR_FRAMES) {
                    cachedAppearance = new java.lang.ref.SoftReference<>(frames);
                    cachedAppearanceSample = sample;
                }
                if (ok > 0) appearFrames = frames;
                appearDecodeDone = true;
            }
            Diag.log("WelcomeAnim appear frames ready " + ok + "/" + APPEAR_FRAMES);
        }, "vanish-appear-decode");
        th.setPriority(Thread.NORM_PRIORITY - 1);
        th.start();
    }

    private int seqCount() { return (int) (videoDur() * seqFps / 1000); }
    private int seqIdxAt(long t) {
        // v1.6.49: timeline index ALWAYS. Using drawn idx here
        // froze idx on the first painted frame (drawn=max(last=idx)),
        // holding early mist/purple while audio ran to 8728ms
        // with picture into=41ms (Johal diag). Audio aligns to
        // painted frame separately in maybeStartSeqAudio.
        long into = t - VIDEO_START;
        if (into < 0) return -1;
        return (int) Math.min(seqCount() - 1, into * seqFps / 1000);
    }
    private void setupFrames() {
        decodeStartWall = SystemClock.elapsedRealtime();
        seqStop = false;
        seqHq = IntroPack.ready(getContext(), style);
        seqFast = seqHq && IntroPack.fastReady(getContext(), style);
        if (seqHq) seqFps = IntroPack.HQ_FPS;
        Diag.log("WelcomeAnim frames " + (seqHq ? "HQ pack 1280x800/24fps exact" : "bundled 896x504/15fps") + " fastJPEG=" + seqFast);
        startDecodeThreads();
        // Video audio (Johal's chimes/dings), prepared off-main
        // during the logo, started by the draw timeline at
        // VIDEO_START. Raw names kept from the MP4 era for
        // resource-ID stability; content is MP3.
        // v1.6.42: supplied video audio always plays with the
        // Current/Vanish style, even Music only / voice Off;
        // only the S-logo chime is gated by that setting.
        if (!Logic.videoAudioPlays(Welcome.soundChoice(getContext()),
                Welcome.choice(getContext()))) { seqAudioUnavailable = true; return; }
        new Thread(() -> {
            try {
                MediaPlayer mp = Welcome.createMediaPlayer(getContext(),
                        style == Logic.INTRO_VANISH ? R.raw.vanish_disappear : R.raw.welcome_video);
                if (mp == null) { seqAudioUnavailable = true; Diag.log("WelcomeAnim video audio create null"); return; }
                mp.setVolume(0.8f, 0.8f);
                mp.setOnErrorListener((x, w, e) -> { Diag.log("WelcomeAnim video audio error " + w + "/" + e); return true; });
                synchronized (this) {
                    if (finished) { mp.release(); return; }
                    seqAudio = mp; seqAudioReady = true;
                }
                Diag.log("WelcomeAnim video audio ready");
            } catch (Throwable e) { seqAudioUnavailable = true; Diag.log("WelcomeAnim video audio failed: " + e); }
        }, "intro-audio").start();
    }
    /** Contiguous decoded frames from frame 0 currently in
        the ring (logo-hold readiness, v1.6.52). */
    private int contiguousReady() { return seqFrames.contiguousReady(); }
    /** Keep the actual intro timeline frozen, but animate the existing
        shine independently. Preload the appearance and video audio too.
        Never downgrade HQ just because the larger buffer is not full. */
    private long logoHoldGate(long t, long wall) {
        if (logoHoldReleased || style == Logic.INTRO_ORIGINAL) return t;
        if (t < LOGO_OUT_START) return t;
        if (textureVideo != null && (textureVideo.failed ||
                (logoHoldStartWall >= 0 && wall - logoHoldStartWall >= Logic.LOGO_LOAD_FALLBACK_MS
                        && !textureVideo.prepared))) {
            textureFallback(textureVideo.failed ? textureVideo.failure : "prepare timeout");
        }
        boolean nativeVideo = textureVideo != null;
        int ready = nativeVideo && textureVideo.prepared ? Logic.introBufferTarget(seqRing) : contiguousReady();
        int target = Logic.introBufferTarget(seqRing);
        if (logoHoldStartWall < 0) {
            logoHoldStartWall = wall;
            logoLastDraw = wall - Math.max(0, t - LOGO_OUT_START);
            Diag.log("WelcomeAnim loading logo target=" + target + " ready=" + ready + " hq=" + seqHq);
        }
        long held = wall - logoHoldStartWall;
        if (seqHq && !seqReduced && !seqFailed && held >= 850 && held < 4200
                && Logic.introNeedsLightDecode(decodeWallTotal.get(), decodeSamples.get(),
                        seqFps, videoDur(), seqRing)) {
            seqReduced = true;
            Diag.log("WelcomeAnim adaptive light decode 640x400/24fps (HQ cannot keep up)");
            startDecodeThreads();
            ready = contiguousReady();
        }
        // Let the two video workers fill their ring first; while they
        // wait for playback, decode the whole transparent appearance.
        if (style == Logic.INTRO_VANISH && !appearDecodeStarted &&
                (nativeVideo || ready >= target || seqFailed || held >= 2500))
            startAppearDecode();
        if (held >= Logic.LOGO_LOAD_FALLBACK_MS && ready < 8 && seqHq && !seqFailed) {
            seqFallback("loading logo: too few HQ frames " + ready);
            ready = contiguousReady();
        }
        boolean appearanceReady = style != Logic.INTRO_VANISH || (appearDecodeDone && appearReadyCount == APPEAR_FRAMES);
        boolean audioReady = nativeVideo ? textureVideo.prepared : seqAudioReady || seqAudioUnavailable;
        boolean allReady = (ready >= target || seqFailed) && appearanceReady && audioReady;
        boolean timedOut = held >= Logic.LOGO_LOAD_MAX_MS;
        if (timedOut && !nativeVideo && ready == 0 && !seqFailed) {
            // Don't start a new decode generation after the deadline.
            seqFailed = true; seqStop = true; seqFrames.stop();
        }
        logoLoading.tick(wall - logoLastDraw, allReady, timedOut);
        logoLastDraw = wall;
        clock.holdAt(LOGO_OUT_START);
        if (logoLoading.released) {
            logoHoldReleased = true;
            logoReleaseReason = timedOut ? "timeout" : "ready";
            diagReadyAtRelease = ready;
            diagLogoHoldMs = held;
            if (decodeStartWall > 0) diagReadyMs = wall - decodeStartWall;
            Diag.log("WelcomeAnim loading logo released " + logoReleaseReason
                    + " buffer=" + ready + "/" + target + " appearance=" + appearReadyCount
                    + "/" + (style == Logic.INTRO_VANISH ? APPEAR_FRAMES : 0)
                    + " audioReady=" + audioReady + " heldMs=" + held
                    + " sweeps=" + logoLoading.sweeps + " hq=" + seqHq);
        }
        return LOGO_OUT_START;
    }
    /** HQ decode died/late on wake (v1.6.31, Johal Vanish pitch
        black, audio fine): fall back to the bundled frames so
        the disappearance still plays; plate only if bundled
        also fails. Crisp HQ path itself is untouched. */
    private void seqFallback(String why) {
        if (seqFailed) return;
        if (seqHq && !seqFallbackTried) {
            seqFallbackTried = true;
            seqDeadlineBase = Math.max(effT, VIDEO_START); // bundled gets its own 600ms
            Diag.log("WelcomeAnim HQ frames " + why + ", bundled fallback");
            seqHq = false; seqFast = false; seqReduced = false; seqFps = SEQ_FPS;
            seqLastIdx = -1;
            // Preserve painted position across fps change so
            // audio alignment never resets to into~0.
            seqDrawnIdx = seqDrawnIdx < 0 ? -1 : seqDrawnIdx * SEQ_FPS / IntroPack.HQ_FPS;
            lastDrawnSeen = seqDrawnIdx;
            lastDrawnAdvanceWall = SystemClock.elapsedRealtime();
            startDecodeThreads();
        } else {
            seqFailed = true;
            seqStop = true;
            seqFrames.stop();
            Diag.log("WelcomeAnim frames " + why + ", plate fallback");
        }
    }
    private void startDecodeThreads() {
        if (finished) return;
        seqStop = false; // a transient detach must never kill decode for good (v1.6.33)
        final int gen = ++seqGen;
        seqFrames.begin(gen);
        final String dir = IntroPack.dirName(style);
        final boolean hq = seqHq;
        final boolean fast = seqFast;
        final boolean reduced = seqReduced;
        final int count = seqCount();
        final int fps = seqFps;
        // Two decode threads, even/odd frames: a single thread
        // decoding 1MP WebP at 24fps on the Topway chip fell
        // behind when the car brightened (Johal: hanging).
        // The ring is even; each thread publishes one parity.
        // Published bitmaps are immutable and never reused.
        final int[] okCount = {0, 0};
        for (int parity = 0; parity < 2; parity++) {
            final int par = parity;
            Thread th = new Thread(() -> {
                try {
                    // Explicit foreground scheduling while these two short-lived
                    // workers decode. Do not use realtime or audio priorities.
                    try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_FOREGROUND); }
                    catch (RuntimeException ignored) { /* OEM may disallow a boost. */ }
                    // v1.6.43: start at the timeline, not frame 0 —
                    // a mid-segment fallback used to waste the wake
                    // CPU budget decoding stale frames in order.
                    int startAt = Logic.decodeSkipTo(par, decodeIdxAt(effT, fps, count), par);
                    for (int i = startAt; i < count && !seqStop && gen == seqGen; i += 2) {
                        // Fell behind while decoding: skip stale
                        // frames instead of grinding through them.
                        int skip = Logic.decodeSkipTo(i, decodeIdxAt(effT, fps, count), par);
                        if (skip > i) { i = skip; if (i >= count) break; }
                        while (!seqStop && gen == seqGen && i > decodeIdxAt(effT, fps, count) + seqRing - 1) {
                            try { Thread.sleep(15); } catch (InterruptedException e) { return; }
                        }
                        if (seqStop || gen != seqGen) return;
                        // v1.6.51: NO inBitmap reuse, ever.
                        // v1.6.48 and v1.6.50 reuse both gave
                        // Johal a black/invisible video segment
                        // on the Topway unit (ed427) while diag
                        // said frames drawn. Fresh bitmap per
                        // frame is the proven path (v1.6.43
                        // video shown, v1.6.49 frames moving).
                        long decodeWall = SystemClock.elapsedRealtime();
                        long decodeCpu = SystemClock.currentThreadTimeMillis();
                        Bitmap b = decodeFrame(dir, i, hq, fast, reduced);
                        decodeWallTotal.addAndGet(SystemClock.elapsedRealtime() - decodeWall);
                        decodeCpuTotal.addAndGet(SystemClock.currentThreadTimeMillis() - decodeCpu);
                        decodeSamples.incrementAndGet();
                        if (b == null) { diagDecodeFail.incrementAndGet(); continue; }
                        if (!seqFrames.publish(gen, i, b)) { b.recycle(); return; }
                        if (diagDecodeOk.getAndIncrement() == 0 && decodeStartWall > 0)
                            diagFirstDecodeMs = SystemClock.elapsedRealtime() - decodeStartWall;
                        synchronized (okCount) { okCount[0]++; }
                    }
                } catch (Throwable e) {
                    // OutOfMemoryError here used to kill the thread
                    // silently: completion never reached 2,
                    // seqFailed never latched, black owned the
                    // screen for the whole video (Johal v1.6.30).
                    Diag.log("WelcomeAnim decode thread died: " + e);
                } finally {
                    synchronized (okCount) {
                        if (++okCount[1] == 2 && !seqStop && gen == seqGen) {
                            if (okCount[0] == 0) {
                                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                                    if (!finished && !seqStop && gen == seqGen) seqFallback("ALL failed");
                                });
                            }
                            else Diag.log("WelcomeAnim frames decoded " + okCount[0] + "/" + count);
                        }
                    }
                }
            }, "intro-frames-" + par);
            th.setPriority(Thread.NORM_PRIORITY); // v1.6.50: decode must not starve main/audio on wake
            th.start();
        }
    }
    /** Decode one frame into a FRESH bitmap (v1.6.51:
        inBitmap reuse removed completely — black video on
        Johal's unit in v1.6.48 and v1.6.50). */
    private static int decodeIdxAt(long t, int fps, int count) {
        long into = t - VIDEO_START;
        return into < 0 ? -1 : (int) Math.min(count - 1, into * fps / 1000);
    }
    private Bitmap decodeFrame(String dir, int i, boolean hq, boolean fast, boolean reduced) {
        int expectedW = reduced ? 640 : 1280, expectedH = reduced ? 400 : 800;
        if (fast) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inMutable = false;
                o.inPreferredConfig = Bitmap.Config.RGB_565; // opaque video only, half bandwidth
                o.inSampleSize = reduced ? 2 : 1;
                Bitmap b = BitmapFactory.decodeFile(IntroPack.fastFrame(getContext(), style, i).getPath(), o);
                if (b != null && b.getWidth() == expectedW && b.getHeight() == expectedH) return b;
                if (b != null) b.recycle();
            } catch (Throwable ignored) { /* Original WebP remains available. */ }
            fastCacheMisses.incrementAndGet();
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                java.io.File hf = hq ? IntroPack.frame(getContext(), style, i) : null;
                if (hq && hf == null) return null; // never mix 15fps assets into the 24fps timeline
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inMutable = false;
                o.inPreferredConfig = Bitmap.Config.RGB_565; // opaque video only
                o.inSampleSize = reduced ? 2 : 1;
                if (hf != null) {
                    Bitmap b = BitmapFactory.decodeFile(hf.getPath(), o);
                    if (b != null && b.getWidth() == expectedW && b.getHeight() == expectedH) return b;
                    if (b != null) b.recycle();
                    continue;
                }
                try (java.io.InputStream in = getContext().getAssets().open(String.format(
                                java.util.Locale.ROOT, "%s/f%03d.webp", dir, i + 1))) {
                    Bitmap b = BitmapFactory.decodeStream(in, null, o);
                    // v1.6.44: no per-frame getPixel probe (flush/
                    // stall on mutable bitmaps); size check only.
                    if (b != null && !b.isRecycled() && (hq ? b.getWidth() == expectedW && b.getHeight() == expectedH : b.getWidth() > 0 && b.getHeight() > 0))
                        return b;
                    if (b != null) Diag.log("WelcomeAnim frame " + i + " transparent/bad "
                            + b.getWidth() + "x" + b.getHeight());
                }
            } catch (Throwable e) { // incl. OutOfMemoryError on wake
                if (attempt == 1) Diag.log("WelcomeAnim frame " + i + " failed: " + e);
            }
        }
        return null;
    }
    /** Start video audio when the picture timeline reaches
        VIDEO_START *and a frame/plate is actually on screen*
        (v1.6.43: starting on timeline alone left headlight
        music ahead of a lagging/held frame in preview), seek-
        aligned to the picture; then drift-check once a second
        and re-seek if audio runs ahead of the capped frame
        clock. Called from drawFrames after painting. */
    private void startPicture() {
        if (!pictureStarted) {
            pictureStarted = true;
            if (pictureShown != null) pictureShown.run();
        }
    }
    private void maybeStartSeqAudio(long t) {
        if (paused || t < VIDEO_START || t > VIDEO_START + videoDur()) return;
        startPicture();
        if (!seqAudioStarted && Store.prefs(getContext()).getBoolean("muted", false)) {
            seqAudioStarted = true; return;
        }
        MediaPlayer mp;
        synchronized (this) { mp = seqAudioReady ? seqAudio : null; }
        if (mp == null) return; // retry next frame; picture never waits
        long into = seqDrawnIdx >= 0 ? seqDrawnIdx * 1000L / seqFps : t - VIDEO_START; // align to painted frame, not capped clock
        try {
            if (!seqAudioStarted) {
                seqAudioStarted = true;
                seqAudioSyncT = t;
                if (into > 120) mp.seekTo((int) into);
                mp.start();
                Diag.log("WelcomeAnim video audio start into=" + into + "ms");
            } else if (!seqAudioPaused && t - seqAudioSyncT >= 1000) {
                seqAudioSyncT = t;
                // v1.6.50: NO drift pause/resume — Johal heard
                // the headlight music stop and restart (ac517).
                // No re-seek either (error -38 history). The
                // catch-up AnimClock keeps picture on wall time,
                // so audio started aligned stays aligned.
                int pos = mp.getCurrentPosition();
                if (Math.abs(pos - into) > 600)
                    Diag.log("WelcomeAnim video audio drift pos=" + pos + " into=" + into + " (no pause)");
            }
        } catch (RuntimeException e) { Diag.log("WelcomeAnim video audio sync failed: " + e); }
    }
    /** Reverse camera / pause wins: video audio pauses with
        the animation (frame clock caps the gap), resumes after. */
    void pauseVideo() {
        paused = true;
        if (textureVideo != null) textureVideo.pause();
        if (logoPausedAt < 0) logoPausedAt = SystemClock.elapsedRealtime();
        clock.resetGap(); // paused gap never jumps the timeline
        MediaPlayer mp; synchronized (this) { mp = seqAudio; }
        if (mp != null && seqAudioStarted && !seqAudioPaused) {
            try { if (mp.isPlaying()) { mp.pause(); seqAudioPaused = true; } }
            catch (RuntimeException ignored) {}
        }
    }
    void resumeVideo() {
        paused = false;
        if (textureVideo != null) textureVideo.resume();
        if (logoPausedAt >= 0 && logoHoldStartWall >= 0 && !logoHoldReleased) {
            long now = SystemClock.elapsedRealtime();
            logoHoldStartWall += Math.max(0, now - logoPausedAt);
            logoLastDraw = now;
        }
        logoPausedAt = -1;
        if (lastDrawnAdvanceWall >= 0) lastDrawnAdvanceWall = SystemClock.elapsedRealtime();
        clock.resetGap();
        invalidate();
        MediaPlayer mp; synchronized (this) { mp = seqAudio; }
        if (mp != null && seqAudioPaused && !finished) {
            try { mp.start(); seqAudioPaused = false; } catch (RuntimeException ignored) {}
        }
    }
    private void releaseVideo() {
        if (textureVideo != null) { textureVideo.close(); textureVideo = null; }
        seqStop = true; seqGen++;
        seqFrames.stop();
        MediaPlayer mp; synchronized (this) { mp = seqAudio; seqAudio = null; seqAudioReady = false; }
        if (mp != null) { try { mp.release(); } catch (RuntimeException ignored) {} }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!finished) {
            // Revive after a transient detach (build() re-add,
            // window sleep on wake): decode/audio/bitmaps must
            // come back, or the intro draws transparent/black
            // while music plays (Johal v1.6.32 wake video).
            if (textureVideo == null && !textureCompleted && !"not-used".equals(textureResult)) seqStop = false;
            if (getWidth() > 0 && getHeight() > 0
                    && (groundBmp == null || chromeS == null)) {
                try { sizeChanged(getWidth(), getHeight(), 0, 0); }
                catch (Throwable e) { Diag.log("WelcomeAnim revive size failed: " + e); }
            }
            if (!driving) {
                driving = true;
                Choreographer.getInstance().postFrameCallback(frameCb);
            }
        }
        invalidate();
        post(this::invalidate);
    }

    @Override protected void onDetachedFromWindow() {
        driving = false;
        clock.resetGap();
        Choreographer.getInstance().removeFrameCallback(frameCb);
        if (!finished) {
            // Transient detach (dashboard rebuild re-adding this
            // view, vendor window sleep): keep bitmaps, frame
            // decode and video audio alive. v1.6.31 recycled
            // everything here, so a wake rebuild left a dead,
            // transparent animation over the purple root while
            // the music played and home appeared ~0.5s later.
            super.onDetachedFromWindow();
            return;
        }
        releaseVideo();
        // Recycle everything this animation owns (v1.6.31):
        // retained 1280x800 ring/ground/plate bitmaps starved
        // the NEXT wake's HQ decode into OOM. Car is shared
        // with the dashboard: never recycled here.
        seqFrames.clear();
        seqLastIdx = -1;
        if (groundBmp != null) { groundBmp.recycle(); groundBmp = null; }
        if (!cachedAssets) {
        if (plateBmp != null) { plateBmp.recycle(); plateBmp = null; }
        if (chromeS != null) { chromeS.recycle(); chromeS = null; }
        if (glowBmp != null && !glowBmp.isRecycled()) { glowBmp.recycle(); glowBmp = null; }
        }
        if (wipeBmp != null) { wipeBmp.recycle(); wipeBmp = null; }
        if (!cachedAssets && shineFrames != null) {
            for (Bitmap f : shineFrames) if (f != null) f.recycle();
            shineFrames = null;
        }
        synchronized (this) { appearFrames = null; textureEndFrame = null; }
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
        Welcome.introBusyUntil = 0;
        finishReason = reason;
        driving = false;
        releaseVideo();
        Choreographer.getInstance().removeFrameCallback(frameCb);
        // One summary line only: Diag.log commits prefs synchronously,
        // so logging per phase would itself stall the animation.
        try { Store.prefs(getContext()).edit()
                .putString("intro diag", diagSummary(reason)).apply(); } catch (Throwable ignored) {}
        Diag.log("WelcomeAnim done reason=" + reason + " t=" + clock.time()
                + " frames=" + clock.frames + " glideFrames=" + glideFrames
                + " maxGlideStep=" + maxGlideStep
                + " stalls=" + clock.stalls + " maxDelta=" + clock.maxDelta
                + " videoDrawn=" + seqDrawnCount + " seqFailed=" + seqFailed
                + " phases(logo,car,glide,landed)=" + phaseAt[0] + "," + phaseAt[1]
                + "," + phaseAt[2] + "," + phaseAt[3]
                + " trace[" + Welcome.drainTrace() + "]");
        seqFrames.clear();
        synchronized (this) { appearFrames = null; textureEndFrame = null; }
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
        String key = W + "x" + H + "/" + style + "/" + glowColour;
        if (key.equals(cacheKey) && cacheChrome != null && !cacheChrome.isRecycled()) {
            chromeS = cacheChrome; glowBmp = cacheGlow; shineFrames = cacheShine; plateBmp = cachePlate;
            cachedAssets = true;
            groundBmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            wipeBmp = Bitmap.createBitmap(256, 1, Bitmap.Config.ARGB_8888);
            Paint wp2 = new Paint(); wp2.setShader(new LinearGradient(0,0,256,0,new int[]{0,0xFF000000,0},new float[]{0f,.5f,1f},Shader.TileMode.CLAMP));
            new Canvas(wipeBmp).drawRect(0,0,256,1,wp2);
            float ps2 = Math.max(W/1280f,H/720f);
            plateDst.set((W-1280f*ps2)/2f,(H-720f*ps2)/2f,(W+1280f*ps2)/2f,(H+720f*ps2)/2f);
            if (car != null) {
                if (bundled && plateBmp != null) centreBox.set(plateDst.left+307f*ps2,plateDst.top+153f*ps2,plateDst.left+987f*ps2,plateDst.top+553f*ps2);
                else fit(centreBox,W/2f,H/2f-H*0.03f,W*0.62f,H*0.80f,car.getWidth()/(float)car.getHeight());
            }
            float size2 = Math.min(W,H)*0.46f;
            fit(logoBox,W/2f,H/2f,size2,size2,chromeS.getWidth()/(float)chromeS.getHeight());
            return;
        }
        if (W == oldW && H == oldH && groundBmp != null && !groundBmp.isRecycled()
                && chromeS != null && !chromeS.isRecycled()
                && (style == Logic.INTRO_ORIGINAL
                    || (plateBmp != null && !plateBmp.isRecycled()))) return; // no re-render storm
        groundPaint.setShader(new LinearGradient(0, 0, W, H,
                new int[] {0xFF000000, 0xFF000000}, null, Shader.TileMode.CLAMP));
        groundBmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888); // light: was fullscreen bitmap, base rect covers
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
            int gw = Math.max(2, Math.round(lw * 1.15f)), gh = Math.max(2, Math.round(lh * 1.15f)); // v1.6.50: soft glow at half res, drawn scaled
            glowBmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
            if (glowBmp != null && !glowBmp.isRecycled()) {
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
            int sw = Math.max(2, lw / 2), sh = Math.max(2, lh / 2);
            Bitmap shineMask = Bitmap.createScaledBitmap(chromeS, sw, sh, true);
            float bandW = sw * 0.30f;
            Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint mask = new Paint(Paint.FILTER_BITMAP_FLAG);
            mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            for (int i = 0; i < SHINE_FRAMES; i++) {
                float sweep = (i + 0.5f) / SHINE_FRAMES;
                float bandX = lerp(-sw * 0.25f, sw * 1.25f, sweep);
                Bitmap f = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
                Canvas fc = new Canvas(f);
                band.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, 0,
                        new int[] {0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF},
                        new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                fc.drawRect(0, 0, sw, sh, band);
                fc.drawBitmap(shineMask, 0, 0, mask);
                shineFrames[i] = f;
            }
            if (shineMask != chromeS) shineMask.recycle();
        }
        storeCache(W,H);
    }

    private void storeCache(int W,int H){ cacheKey=W+"x"+H+"/"+style+"/"+glowColour; cacheChrome=chromeS; cacheGlow=glowBmp; cacheShine=shineFrames; cachePlate=plateBmp; cachedAssets=true; }
    @Override public void draw(Canvas c) {
        if (finished) return;
        long drawEntered = SystemClock.elapsedRealtime();
        try {
            int W = getWidth(), H = getHeight();
            if (W <= 0 || H <= 0) return;
            diagDrawCalls++; diagCanvasHw = c.isHardwareAccelerated();
            long wall = SystemClock.elapsedRealtime();
            lastDrawWall = wall;
            if (firstFrameWall < 0) firstFrameWall = wall;
            long cap = style == Logic.INTRO_ORIGINAL ? (effT < LOGO_OUT_END ? 1000 : Logic.AnimClock.MAX_FRAME_MS)
                    : effT >= VIDEO_START - 200 && effT < (style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_START) : glideStartT())
                    ? 1000 // steady video: wall-clock like a video player; stalls skip frames, never slow-mo behind headlight audio
                    : effT < LOGO_OUT_END ? 1000 : Logic.AnimClock.MAX_FRAME_MS; // S never slow-motions
            long t = paused ? clock.time() : clock.frame(wall, cap);
            if (!paused) {
                t = logoHoldGate(t, wall);
                if (style == Logic.INTRO_VANISH) t = textureTime(t, wall);
            }
            // Keep the logo and initial video decoder ahead of appearance
            // work; launch once after the first ready pack (or plate fallback).
            if (!paused && style == Logic.INTRO_VANISH && !appearDecodeStarted
                    && logoHoldReleased)
                startAppearDecode();
            effT = t;
            if (groundBmp == null || groundBmp.isRecycled() || chromeS == null
                    || chromeS.isRecycled()
                    || (style != Logic.INTRO_ORIGINAL && (plateBmp == null || plateBmp.isRecycled()))) {
                try { sizeChanged(W, H, 0, 0); }
                catch (Throwable e) { Diag.log("WelcomeAnim draw revive failed: " + e); }
            }
            // Opaque base UNDER everything until glide/bg-out
            // (v1.6.34): if frames/plate/ground all miss on a
            // wake, purple dashboard root never shows through.
            long baseOut = style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_START) : glideStartT();
            int baseAlpha = Math.round(255 * (1 - ease(seg(t, baseOut, baseOut + 350))));
            // The previous frame is not proof of opacity in this draw.
            boolean opaquePicture = style != Logic.INTRO_ORIGINAL && !seqFailed
                    && t >= VIDEO_START + 250 && t < baseOut
                    && seqFrames.readyAhead(seqIdxAt(t) - 1) > 0;
            if (baseAlpha > 0 && !opaquePicture) {
                basePaint.setColor(0xFF000000); basePaint.setAlpha(baseAlpha);
                c.drawRect(0, 0, W, H, basePaint);
            }
            boolean videoUnder = drawFrames(c, t, W, H);
            if (!finished) drawOverlay(c, t, videoUnder, wall);
            if (!finished && !firstFired) {
                firstFired = true;
                if (firstFrame != null) firstFrame.run();
            }
            if (!finished && drawn != null) drawn.run();
        } catch (Throwable e) { // v1.6.20: never sit pitch black on a draw failure
            Diag.log("WelcomeAnim draw failed: " + e);
            finish("draw-failed");
        } finally {
            long cost = SystemClock.elapsedRealtime() - drawEntered;
            drawCostTotal += cost;
            drawCostMax = Math.max(drawCostMax, cost);
            drawCostSamples++;
        }
    }
    String diagSummary(String reason) {
        String tags = seqFrames.tags();
        return "style=" + Logic.INTRO_STYLES[style] + " reason=" + reason
                + "\nvideoBackend=" + textureResult + "\nview=" + getWidth() + "x" + getHeight() + " canvasHw=" + diagCanvasHw
                + " layer=" + getLayerType() + " drawCalls=" + diagDrawCalls
                + "\nhq=" + seqHq + " lightDecode=" + seqReduced + " fastJPEG=" + seqFast + " fps=" + seqFps + " decodeOk=" + diagDecodeOk
                + " decodeFail=" + diagDecodeFail + " seqFailed=" + seqFailed
                + " fallbackTried=" + seqFallbackTried
                + "\ndecodeAvgWallMs=" + decodeWallTotal.get() / Math.max(1, decodeSamples.get())
                + " decodeAvgCpuMs=" + decodeCpuTotal.get() / Math.max(1, decodeSamples.get())
                + " fastMisses=" + fastCacheMisses.get()
                + "\ndrawAvgMs=" + drawCostTotal / Math.max(1, drawCostSamples)
                + " drawMaxMs=" + drawCostMax
                + "\nvideoDrawn=" + seqDrawnCount + " unique=" + diagUniqueFrames
                + " maxLagFrames=" + diagMaxFrameLag + " plateDrawn=" + diagPlateDrawn
                + " lastIdx=" + seqLastIdx + " drawnIdx=" + seqDrawnIdx
                + "\nframe=" + diagFrameInfo + " ringTags=" + tags
                + "\nlogoHoldMs=" + diagLogoHoldMs + " release=" + logoReleaseReason
                + " sweeps=" + logoLoading.sweeps + " bufferTarget=" + Logic.introBufferTarget(seqRing)
                + " appearanceReady=" + appearReadyCount + " appearanceDone=" + appearDecodeDone
                + " readyAtRelease=" + diagReadyAtRelease
                + " firstDecodeMs=" + diagFirstDecodeMs + " readyMs=" + diagReadyMs
                + "\nplate=" + (plateBmp == null ? "null" : plateBmp.getWidth() + "x" + plateBmp.getHeight())
                + " ground=" + (groundBmp == null ? "null" : groundBmp.getWidth() + "x" + groundBmp.getHeight())
                + " chrome=" + (chromeS == null ? "null" : "ok");
    }
    /** Frame-sequence under-layer (Current/Vanish): black base,
        then the current decoded frame fullscreen cover-fit with
        the fade envelope; Current frames follow the glide
        transform so video car and cutout car coincide (no
        ghost, no pop). Returns true while frames own the
        screen; false lets the plate fallback draw instead. */
    private boolean drawFrames(Canvas c, long t, int W, int H) {
        // Inspect the current queue before considering a fallback, and
        // choose the geometry only after the format decision.
        if (textureVideo == null && !textureCompleted && textureFallbackHold < 0 && style != Logic.INTRO_ORIGINAL && !paused && !seqFailed && t >= VIDEO_START) {
            IntroFrameBuffer.Frame<Bitmap> candidate = seqFrames.latest(seqIdxAt(t));
            if (candidate == null && t >= seqDeadlineBase + 600)
                seqFallback("no drawn frame by deadline");
            else if (candidate != null && candidate.index <= seqDrawnIdx
                    && t < VIDEO_START + videoDur()
                    && Logic.frameLagFallback(seqHq, seqIdxAt(t), seqDrawnIdx, seqFps)
                    && lastDrawnAdvanceWall > 0
                    && SystemClock.elapsedRealtime() - lastDrawnAdvanceWall > 900)
                seqFallback("decode stall drawn=" + seqDrawnIdx + " idx=" + seqIdxAt(t));
        }
        // Fullscreen cover-fit from the LIVE view size every
        // frame: cached geometry measured against a stale size
        // left the video inset with dashboard on the right
        // (Johal, v1.6.25).
        float ps = Math.max(W / 1280f, H / 720f);
        plateDst.set((W - 1280f * ps) / 2f, (H - 720f * ps) / 2f,
                (W + 1280f * ps) / 2f, (H + 720f * ps) / 2f);
        if (seqHq && !seqFailed) {
            // Exact-native HQ frames (1280x800 design, centre
            // crop from 1080p): uniform scale only, centred —
            // on Johal's 1280x800 panel this is 1:1, no scaling,
            // no stretch, car proportions preserved. Car box in
            // cropped coords: x270-1026, y170-614 (measured from
            // the 1280x720 box through the centre crop).
            float hs = Math.max(W / 1280f, H / 800f);
            frameDst.set((W - 1280f * hs) / 2f, (H - 800f * hs) / 2f,
                    (W + 1280f * hs) / 2f, (H + 800f * hs) / 2f);
            if (style == Logic.INTRO_CURRENT)
                centreBox.set(frameDst.left + 270f * hs, frameDst.top + 170f * hs,
                        frameDst.left + 1026f * hs, frameDst.top + 614f * hs);
        } else {
            frameDst.set(plateDst);
            if (bundled && plateBmp != null && style == Logic.INTRO_CURRENT)
                centreBox.set(plateDst.left + 307f * ps, plateDst.top + 153f * ps,
                        plateDst.left + 987f * ps, plateDst.top + 553f * ps);
        }
        if (style == Logic.INTRO_ORIGINAL) return false;
        long outStart = style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_START) : glideStartT();
        long outEnd = style == Logic.INTRO_VANISH ? vt(VANISH_BG_OUT_END) : glideStartT() + 900;
        if (t < VIDEO_START || t >= outEnd) return false;
        if (textureVideo != null) return true; // real video lives above this canvas
        if (textureCompleted) {
            // Last decoded frame of the exact bundled MP4. Use the same
            // centre-crop transform as TextureView, not the old 16:9 plate.
            Bitmap end = textureEndFrame;
            if (end != null && !end.isRecycled()) {
                int ew = end.getWidth(), eh = end.getHeight();
                float scale = Logic.videoCoverScale(W, H, ew, eh);
                textureEndDst.set((W - ew * scale) / 2f, (H - eh * scale) / 2f,
                        (W + ew * scale) / 2f, (H + eh * scale) / 2f);
                bmpPaint.setAlpha(Math.round(255 * (1 - ease(seg(t, outStart, outEnd)))));
                c.drawBitmap(end, null, textureEndDst, bmpPaint);
                bmpPaint.setAlpha(255);
            }
            return true;
        }
        if (seqFailed) {
            // Plate fallback owns it (Current end frame / Vanish
            // empty mist); audio above still plays regardless.
            if (style == Logic.INTRO_VANISH && plateBmp != null && !plateBmp.isRecycled()) {
                float pa = ease(seg(t, VIDEO_START, VIDEO_START + 250))
                        * (1 - ease(seg(t, outStart, outEnd)));
                bmpPaint.setAlpha(Math.round(255 * pa));
                c.drawBitmap(plateBmp, null, plateDst, bmpPaint); diagPlateDrawn++;
                bmpPaint.setAlpha(255);
                maybeStartSeqAudio(t);
                return true;
            }
            maybeStartSeqAudio(t);
            return false;
        }
        // Black under the frames is draw()'s opaque base (plus the
        // view's black background): no second fullscreen fill —
        // software raster (v1.6.39) pays per fill.
        int idx = seqIdxAt(t);
        IntroFrameBuffer.Frame<Bitmap> ready = idx < 0 ? null : seqFrames.latest(idx);
        Bitmap frame = ready == null ? null : ready.value;
        if (ready != null) seqLastIdx = ready.index;
        if (frame == null || frame.isRecycled()) {
            // First frames still decoding: mist/end plate, never
            // pitch black (Johal v1.6.30 Vanish wake).
            if (plateBmp != null && !plateBmp.isRecycled()) {
                float pa = ease(seg(t, VIDEO_START, VIDEO_START + 250))
                        * (1 - ease(seg(t, outStart, outEnd)));
                bmpPaint.setAlpha(Math.round(255 * pa));
                c.drawBitmap(plateBmp, null, plateDst, bmpPaint); diagPlateDrawn++;
                bmpPaint.setAlpha(255);
                // Temporary plate is not a decoded picture: audio starts
                // on the first real painted frame, or on permanent fallback.
            }
            return true;
        }
        float va = ease(seg(t, VIDEO_START, VIDEO_START + 250))
                * (1 - ease(seg(t, outStart, outEnd)));
        if (va <= 0.01f) return true;
        boolean glide = style == Logic.INTRO_CURRENT && t >= glideStartT()
                && homeBox != null && centreBox.width() > 0;
        if (glide) {
            float g = ease(seg(t, glideStartT(), glideEndT()));
            float sc = lerp(centreBox.width(), homeBox.width(), g) / centreBox.width();
            c.save();
            c.translate(lerp(centreBox.centerX(), homeBox.centerX(), g),
                    lerp(centreBox.centerY(), homeBox.centerY(), g));
            c.scale(sc, sc);
            c.translate(-centreBox.centerX(), -centreBox.centerY());
        }
        seqPaint.setAlpha(Math.round(255 * va));
        seqPaint.setFilterBitmap(glide || seqReduced); // 1:1 exact draw unfiltered = crisp; glide shrink filters
        if (seqDrawnCount % 24 == 0) {
            diagFrameInfo = frame.getWidth() + "x" + frame.getHeight()
                    + " cfg=" + frame.getConfig() + " mut=" + frame.isMutable()
                    + " dst=" + (int) frameDst.left + "," + (int) frameDst.top
                    + "-" + (int) frameDst.right + "," + (int) frameDst.bottom
                    + " va=" + Math.round(va * 100);
        }
        c.drawBitmap(frame, null, frameDst, seqPaint); // one sharp frame, no blend
        seqDrawnCount++;
        if (seqLastIdx > seqDrawnIdx) diagUniqueFrames++;
        diagMaxFrameLag = Math.max(diagMaxFrameLag, idx - seqLastIdx);
        seqDrawnIdx = Math.max(seqDrawnIdx, seqLastIdx);
        if (seqDrawnIdx > lastDrawnSeen) {
            lastDrawnSeen = seqDrawnIdx;
            lastDrawnAdvanceWall = SystemClock.elapsedRealtime();
        }
        if (glide) c.restore();
        seqPaint.setAlpha(255);
        maybeStartSeqAudio(t); // audio follows painted picture (v1.6.43)
        return true;
    }

    private void drawOverlay(Canvas c, long t, boolean videoUnder, long wall) {
        int W = getWidth(), H = getHeight();
        if (style == Logic.INTRO_ORIGINAL && t >= LOGO_OUT_END) startPicture();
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
        if (!videoUnder && groundAlpha > 0 && groundBmp != null && !groundBmp.isRecycled()) {
            bmpPaint.setAlpha(groundAlpha);
            c.drawRect(0, 0, W, H, bmpPaint);
            bmpPaint.setAlpha(255);
        }

        // Magic centre (v1.5.0): Johal's composite plate emerges
        // from black — background a hair first (dim plate), then
        // full brightening as car fades in; crossfades out on glide.
        if (!videoUnder && plateBmp != null && !plateBmp.isRecycled() && style != Logic.INTRO_VANISH) { // Vanish plate drawn under video above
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
        if (logoAlpha > 0.01f && chromeS != null && !chromeS.isRecycled()) {
            if (glowBmp != null && !glowBmp.isRecycled()) {
                float bloom = 0.82f + 0.18f * ease(seg(t, 0, 750));
                float gw = logoBox.width() * 2.3f * bloom, gh = logoBox.height() * 2.3f * bloom;
                float cx = logoBox.centerX(), cy = logoBox.centerY();
                glowBox.set(cx - gw / 2, cy - gh / 2, cx + gw / 2, cy + gh / 2);
                bmpPaint.setAlpha(Math.round(255 * logoAlpha * (style != Logic.INTRO_ORIGINAL && t >= LOGO_OUT_START ? Logic.glowPulse(LOGO_OUT_START) : Logic.glowPulse(t)) * 0.95f));
                c.drawBitmap(glowBmp, null, glowBox, bmpPaint);
            }
            bmpPaint.setAlpha(Math.round(255 * logoAlpha));
            c.drawBitmap(chromeS, null, logoBox, bmpPaint);
            float sweep = style != Logic.INTRO_ORIGINAL && t >= LOGO_OUT_START
                    ? logoLoading.sweep() : seg(t, SHINE_START, SHINE_END);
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
            if (t >= vt(VANISH_IN_START) && !seqStop) {
                seqStop = true;
                seqFrames.clear(); // release native bitmaps before home reappearance
            }
            if (homeBox != null && t >= vt(VANISH_IN_START)) {
                // Appearance video has NO sound (Johal):
                // only disappearance/current video audio plays.
                float handoff = 1 - ease(seg(t, vt(VANISH_HANDOFF), vt(VANISH_DUR)));
                float shadowA = ease(seg(t, vt(VANISH_IN_START), vt(VANISH_IN_END))) * handoff;
                if (car != null && shadowA > 0.01f)
                    HeroArt.drawFloor(c, car, homeBox, shadowA, bundled, floorColour, floorMode);
                if (!appearanceDecisionMade) {
                    appearanceDecisionMade = true;
                    Bitmap[] available = appearFrames;
                    // Never pop from a cutout to video partway through the
                    // reappearance. Partial sequence with a valid first frame
                    // can still progress using nearest decoded frames.
                    appearFallbackLatched = available == null || available[0] == null;
                }
                Bitmap[] frames = appearFallbackLatched ? null : appearFrames;
                int fi = (int) Math.min(APPEAR_FRAMES - 1,
                        Math.max(0, (t - vt(VANISH_IN_START)) * APPEAR_FRAMES
                                / (VANISH_IN_END - VANISH_IN_START)));
                // v1.6.51: never latch to cutout — if frames
                // land mid-appearance they take over; missing
                // frame holds nearest earlier one.
                Bitmap cur = null;
                if (frames != null) for (int k = fi; k >= 0 && cur == null; k--) cur = frames[k];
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
        if (wipeBmp != null && !wipeBmp.isRecycled() && homeBox != null && t >= reflStartT() && t < dur) {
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
