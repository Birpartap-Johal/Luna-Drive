package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

/** Startup animation (Johal's spec, 30 Dec 2026, the "360 turn"):
    a short dark interval so the whole thing can be seen, then the
    silver SWIFT wordmark alone on a dark background with a shine
    sweeping left to right like the boot animation, then the Swift
    slides in to centre (the longer chime starts as it comes in,
    then the welcome voice — timed in Welcome), then the car glides
    from centre to its left-panel spot while the dashboard fades in
    around it. Tap skips. No ring under the car, no abrupt shrink.
    The wordmark is drawn in code (silver gradient + moving shine);
    no lifted artwork. */
final class WelcomeAnim extends View {
    // Phase boundaries in ms from first draw.
    static final long INTERVAL_END = 900;    // dark hold
    static final long LOGO_END = 2300;       // silver SWIFT + shine
    static final long CENTRE_END = 3400;     // car in to centre
    static final long DUR = 5200;            // settle into dashboard
    private final Bitmap hero;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    /** Where the standing car sits on the dashboard, in this view's
        pixels. The animation ends exactly here. */
    private final RectF homeBox;
    /** Clock starts at first draw, not construction (v1.0.3 fix). */
    private long start = -1;
    private final Runnable done;
    private boolean finished;

    WelcomeAnim(Context c, RectF homeBox, Runnable done) {
        super(c);
        this.homeBox = homeBox;
        this.done = done;
        hero = BitmapFactory.decodeResource(c.getResources(), R.drawable.hero_cutout);
        setClickable(true);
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
    /** Ease in-out cubic: gentle at both ends, no abrupt shrink. */
    private static float ease(float v) {
        v = clamp(v);
        return v < .5f ? 4 * v * v * v : 1 - (float) Math.pow(-2 * v + 2, 3) / 2;
    }
    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    @Override protected void onDraw(Canvas c) {
        if (finished) return;
        if (start < 0) start = SystemClock.elapsedRealtime();
        long t = SystemClock.elapsedRealtime() - start;
        if (t >= DUR) { finish(); return; }
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) { postInvalidateOnAnimation(); return; }

        // Dashboard fade-in during the settle phase: the overlay's dark
        // ground lifts so the real UI shows through around the car.
        float settle = ease(seg(t, CENTRE_END, DUR));
        int groundAlpha = Math.round(255 * (1 - settle));
        if (groundAlpha > 0) {
            paint.setShader(new LinearGradient(0, 0, W, H,
                    new int[] {0xFF10131F, 0xFF0A0D16}, null, Shader.TileMode.CLAMP));
            paint.setAlpha(groundAlpha);
            c.drawRect(0, 0, W, H, paint);
            paint.setShader(null);
            paint.setAlpha(255);
        }

        // Silver SWIFT wordmark with a shine sweeping left to right.
        float logoIn = ease(seg(t, INTERVAL_END, INTERVAL_END + 450));
        float logoOut = 1 - ease(seg(t, LOGO_END - 250, LOGO_END + 350));
        float logoAlpha = Math.min(logoIn, logoOut);
        if (logoAlpha > 0.01f) drawWordmark(c, W, H, t, logoAlpha);

        // The car: slides/rises in to centre, holds, glides home.
        float in = ease(seg(t, LOGO_END, CENTRE_END));
        if (in > 0 && hero != null) {
            float aspect = hero.getWidth() / (float) hero.getHeight();
            float cw = Math.min(W * 0.62f, H * 1.05f * aspect);
            float ch = cw / aspect;
            RectF centre = new RectF((W - cw) / 2, (H - ch) / 2 - H * 0.03f,
                    (W + cw) / 2, (H + ch) / 2 - H * 0.03f);
            // Entry: from lower-right, slightly offset, fading in.
            RectF from = new RectF(centre.left + W * 0.10f, centre.top + H * 0.06f,
                    centre.right + W * 0.10f, centre.bottom + H * 0.06f);
            RectF box = new RectF(
                    lerp(from.left, centre.left, in), lerp(from.top, centre.top, in),
                    lerp(from.right, centre.right, in), lerp(from.bottom, centre.bottom, in));
            if (settle > 0 && homeBox != null) {
                box = new RectF(
                        lerp(box.left, homeBox.left, settle), lerp(box.top, homeBox.top, settle),
                        lerp(box.right, homeBox.right, settle), lerp(box.bottom, homeBox.bottom, settle));
            }
            HeroArt.draw(c, hero, box, Math.min(1f, in * 1.6f));
        }
        postInvalidateOnAnimation();
    }

    private void drawWordmark(Canvas c, int W, int H, long t, float alpha) {
        String word = "SWIFT";
        float size = Math.min(W * 0.16f, H * 0.30f);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(size);
        paint.setTextAlign(Paint.Align.LEFT);
        // Letter-spacing via manual advance so it reads like a badge.
        float spacing = size * 0.34f;
        float[] widths = new float[word.length()];
        float total = 0;
        for (int i = 0; i < word.length(); i++) {
            widths[i] = paint.measureText(word, i, i + 1);
            total += widths[i] + spacing;
        }
        total -= spacing;
        float x = (W - total) / 2, y = H / 2 + size * 0.36f;
        // Silver vertical gradient.
        paint.setShader(new LinearGradient(0, y - size, 0, y,
                new int[] {0xFFF4F6F8, 0xFFC9CED6, 0xFF8E959F, 0xFFE3E7EC},
                new float[] {0f, 0.45f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        paint.setAlpha(Math.round(255 * alpha));
        float cx = x;
        for (int i = 0; i < word.length(); i++) {
            c.drawText(word, i, i + 1, cx, y, paint);
            cx += widths[i] + spacing;
        }
        // Shine: a bright band sweeping left to right across the letters.
        float sweep = seg(t, INTERVAL_END + 250, LOGO_END - 150);
        if (sweep > 0 && sweep < 1) {
            float bandX = lerp(x - total * 0.25f, x + total * 1.25f, sweep);
            float bandW = total * 0.28f;
            int layer = c.saveLayer(x - 4, y - size - 4, x + total + 4, y + size * 0.3f, null);
            paint.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, 0,
                    new int[] {0x00FFFFFF, 0xE6FFFFFF, 0x00FFFFFF},
                    new float[] {0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            paint.setAlpha(Math.round(255 * alpha));
            cx = x;
            for (int i = 0; i < word.length(); i++) {
                c.drawText(word, i, i + 1, cx, y, paint);
                cx += widths[i] + spacing;
            }
            c.restoreToCount(layer);
        }
        paint.setShader(null);
        paint.setAlpha(255);
    }
}
