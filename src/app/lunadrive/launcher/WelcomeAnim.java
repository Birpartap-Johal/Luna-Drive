package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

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
    Frame budget: hardware layer, every bitmap/shader pre-rendered in
    onSizeChanged, zero allocations in onDraw, vsync-driven
    postInvalidateOnAnimation — one scaled drawBitmap per element. */
final class WelcomeAnim extends View {
    // Phase boundaries in ms from first draw. No dark hold.
    static final long LOGO_IN_END = 400;     // S fades in at once
    static final long SHINE_START = 300;     // shine sweeps L -> R
    static final long SHINE_END = 1200;
    static final long LOGO_OUT_START = 1250; // S fades out
    static final long LOGO_OUT_END = 1700;
    static final long CAR_IN_START = 1400;   // car fades in at centre;
                                             // chime starts here (Welcome)
    static final long CAR_IN_END = 2350;
    static final long GLIDE_START = 2650;    // centre -> home, one motion
    static final long GLIDE_END = 4400;      // landed in home position
    static final long REFL_START = 4450;     // reflection fades in only
    static final long REFL_END = 5100;       // after landing, at home
    static final long DUR = 5150;

    private final Bitmap car;
    private final RectF homeBox;
    private final Runnable done;
    private final Paint groundPaint = new Paint();
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF centreBox = new RectF();
    private final RectF logoBox = new RectF();
    private final RectF box = new RectF();
    private final Matrix shineMatrix = new Matrix();
    private Bitmap chromeS;   // pre-rendered chrome badge at logo size
    private Bitmap maskS;     // same size, alpha mask for the shine
    private LinearGradient shineShader;
    private float shineBandW;
    /** Clock starts at first draw, not construction (v1.0.3 fix). */
    private long start = -1;
    private boolean finished;

    WelcomeAnim(Context c, Bitmap car, RectF homeBox, Runnable done) {
        super(c);
        this.car = car;
        this.homeBox = homeBox;
        this.done = done;
        setClickable(true);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    }

    @Override public boolean onTouchEvent(MotionEvent e) { finish(); return true; }

    long shownMs() { return start < 0 ? 0 : SystemClock.elapsedRealtime() - start; }
    boolean isFinished() { return finished; }

    void finish() {
        if (finished) return;
        finished = true;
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
        if (W <= 0 || H <= 0) return;
        groundPaint.setShader(new LinearGradient(0, 0, W, H,
                new int[] {0xFF10131F, 0xFF0A0D16}, null, Shader.TileMode.CLAMP));
        if (car != null) {
            fit(centreBox, W / 2f, H / 2f - H * 0.03f, W * 0.62f, H * 0.80f,
                    car.getWidth() / (float) car.getHeight());
            // Pre-render the car composite at centre size: the glide and
            // the home panel then reuse it, never re-rendering mid-frame.
            HeroArt.prewarm(car, Math.round(centreBox.width()));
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
            maskS = chromeS;
            shineBandW = logoBox.width() * 0.30f;
            shineShader = new LinearGradient(-shineBandW, 0, shineBandW, 0,
                    new int[] {0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF},
                    new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
            shinePaint.setShader(shineShader);
        }
    }

    @Override protected void onDraw(Canvas c) {
        if (finished) return;
        if (start < 0) start = SystemClock.elapsedRealtime();
        long t = SystemClock.elapsedRealtime() - start;
        if (t >= DUR) { finish(); return; }
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) { postInvalidateOnAnimation(); return; }

        float glide = ease(seg(t, GLIDE_START, GLIDE_END));
        // Dark ground lifts during the glide so the real dashboard
        // fades in around the car; fully gone on the end frame.
        int groundAlpha = Math.round(255 * (1 - glide));
        if (groundAlpha > 0) {
            groundPaint.setAlpha(groundAlpha);
            c.drawRect(0, 0, W, H, groundPaint);
        }

        // Suzuki S: fades in immediately, shine L -> R, fades out as
        // the car fades in.
        float logoAlpha = Math.min(ease(seg(t, 0, LOGO_IN_END)),
                1 - ease(seg(t, LOGO_OUT_START, LOGO_OUT_END)));
        if (logoAlpha > 0.01f && chromeS != null) {
            bmpPaint.setAlpha(Math.round(255 * logoAlpha));
            c.drawBitmap(chromeS, null, logoBox, bmpPaint);
            float sweep = seg(t, SHINE_START, SHINE_END);
            if (sweep > 0 && sweep < 1) {
                float bandX = lerp(logoBox.left - logoBox.width() * 0.25f,
                        logoBox.right + logoBox.width() * 0.25f, sweep);
                shineMatrix.setTranslate(bandX, 0);
                shineShader.setLocalMatrix(shineMatrix);
                shinePaint.setAlpha(Math.round(255 * logoAlpha));
                int layer = c.saveLayer(logoBox, null);
                c.drawRect(logoBox, shinePaint);
                c.drawBitmap(maskS, null, logoBox, maskPaint);
                c.restoreToCount(layer);
            }
            bmpPaint.setAlpha(255);
        }

        // The car: fades in at centre (no slide-in), holds, then one
        // continuous glide to the exact standing home box.
        float carAlpha = ease(seg(t, CAR_IN_START, CAR_IN_END));
        if (carAlpha > 0.01f && car != null) {
            if (glide <= 0 || homeBox == null) {
                box.set(centreBox);
            } else {
                box.set(lerp(centreBox.left, homeBox.left, glide),
                        lerp(centreBox.top, homeBox.top, glide),
                        lerp(centreBox.right, homeBox.right, glide),
                        lerp(centreBox.bottom, homeBox.bottom, glide));
            }
            // Car picture only until landed; reflection ramps in
            // after arrival at home (never slides with the car).
            float reflAlpha = ease(seg(t, REFL_START, REFL_END));
            HeroArt.draw(c, car, box, carAlpha, reflAlpha);
        }
        postInvalidateOnAnimation();
    }
}
