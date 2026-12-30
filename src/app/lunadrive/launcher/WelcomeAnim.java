package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

/** Luna Drive welcome animation (~3.6s, Canvas, vsync-driven via
    postInvalidateOnAnimation): badge glow -> morphs to a line of light ->
    hero Swift rises from the dark -> headlight flare -> "Welcome back,
    Johal" -> the overlay fades with the car already sitting in its exact
    home position/size, so there is no abrupt shrink into the home screen.
    Any touch skips instantly; the activity also removes it on pause, so a
    reverse-camera / ignition interruption always wins. Original code and
    Johal's own studio image; no ring ellipse, soft shadow only. */
final class WelcomeAnim extends View {
    private static final long DUR = 3600;
    private final Bitmap hero;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** Where the car sits on the home screen, in this view's pixels. The
        animation ends exactly here. Null = centre it sensibly. */
    private final RectF homeBox;
    /** Clock starts at first draw, not construction (v1.0.3): any delay
        between creating the view and it reaching the screen used to eat
        the animation. -1 = not started yet. */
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

    /** Milliseconds actually on screen (0 if never drawn). */
    long shownMs() { return start < 0 ? 0 : SystemClock.elapsedRealtime() - start; }
    boolean isFinished() { return finished; }

    void finish() {
        if (finished) return;
        finished = true;
        if (done != null) done.run();
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }
    private static float seg(float t, float a, float b) { return clamp((t - a) / (b - a)); }
    /** Ease-out cubic: fast start, gentle landing. */
    private static float ease(float v) { v = clamp(v); return 1f - (1f - v) * (1f - v) * (1f - v); }
    private static float lerp(float a, float b, float k) { return a + (b - a) * k; }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (start < 0) start = SystemClock.elapsedRealtime();
        float t = (SystemClock.elapsedRealtime() - start) / (float) DUR;
        if (t >= 1f) { finish(); return; }
        float u = Math.min(w / 1280f, h / 700f);
        float cx = w / 2f;
        // The overlay (background + greeting) fades in the last stretch;
        // the car does not fade or move at the end, it is already home.
        float overlay = 1f - seg(t, 0.86f, 1f);

        // Background: premium near-black showroom, faint teal depth.
        paint.setShader(new LinearGradient(0, 0, 0, h,
                new int[] {0xFF0D1218, 0xFF090D11, 0xFF05080A},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        paint.setAlpha((int) (255 * overlay));
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // 1) Badge glow with SWIFT letters, then morph to a line of light.
        float badgeIn = ease(seg(t, 0f, 0.16f));
        float morph = ease(seg(t, 0.30f, 0.46f));
        float badgeA = badgeIn * (1f - seg(t, 0.44f, 0.54f)) * overlay;
        float by = h * 0.34f;
        if (badgeA > 0.01f) {
            float r = 62 * u * (0.82f + 0.18f * badgeIn);
            // Halo.
            paint.setShader(new RadialGradient(cx, by, r * 2.8f,
                    new int[] {0x4D7FD8D2, 0x00000000}, null, Shader.TileMode.CLAMP));
            paint.setAlpha((int) (255 * badgeA));
            c.drawCircle(cx, by, r * 2.8f, paint);
            paint.setShader(null);
            // Ring flattening into a line: rx grows, ry collapses.
            float rx = lerp(r, w * 0.30f, morph), ry = Math.max(1.5f * u, r * (1f - morph));
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(lerp(3.5f, 2f, morph) * u);
            paint.setColor(0xFFBFE8E2);
            paint.setAlpha((int) (255 * badgeA));
            c.drawOval(new RectF(cx - rx, by - ry, cx + rx, by + ry), paint);
            paint.setStyle(Paint.Style.FILL);
            // S fades as the morph takes over.
            float sA = badgeA * (1f - morph);
            if (sA > 0.01f) {
                paint.setColor(Color.WHITE);
                paint.setAlpha((int) (255 * sA));
                paint.setTypeface(Typeface.create("sans-serif-light", Typeface.ITALIC));
                paint.setTextSize(74 * u);
                paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("S", cx, by + 27 * u, paint);
            }
        }
        // SWIFT letters light up one by one, fade with the morph.
        String word = "SWIFT";
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        paint.setTextSize(46 * u);
        paint.setTextAlign(Paint.Align.CENTER);
        float spacing = 58 * u, x0 = cx - spacing * 2;
        for (int i = 0; i < word.length(); i++) {
            float li = ease(seg(t, 0.10f + i * 0.045f, 0.22f + i * 0.045f)) * (1f - morph) * overlay;
            if (li <= 0.01f) continue;
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * li));
            c.drawText(word.substring(i, i + 1), x0 + i * spacing, by + 128 * u, paint);
        }

        // 2) The line of light sweeps wider as the car rises through it.
        float line = seg(t, 0.42f, 0.62f) * (1f - seg(t, 0.66f, 0.80f));
        if (line > 0.01f) {
            float half = lerp(w * 0.30f, w * 0.46f, ease(seg(t, 0.42f, 0.62f)));
            paint.setShader(new LinearGradient(cx - half, 0, cx + half, 0,
                    new int[] {0x00000000, 0x99CFF2EC, 0x00000000}, null, Shader.TileMode.CLAMP));
            paint.setAlpha((int) (255 * line * overlay));
            c.drawRect(cx - half, by - 1.5f * u, cx + half, by + 1.5f * u, paint);
            paint.setShader(null);
        }

        // 3) Hero car rises from dark into its exact home box.
        RectF home = homeBox != null && homeBox.width() > 0 ? homeBox : fallbackBox(w, h);
        float carIn = ease(seg(t, 0.40f, 0.78f));
        if (hero != null && carIn > 0.01f) {
            float scale = lerp(0.94f, 1f, carIn);
            float cw = home.width() * scale, ch = home.height() * scale;
            float left = home.centerX() - cw / 2f;
            float top = home.bottom - ch + (1f - carIn) * 64 * u;
            RectF box = new RectF(left, top, left + cw, top + ch);
            HeroArt.draw(c, hero, box, carIn);

            // 4) Headlight flare at the lamp positions on his image.
            float flare = seg(t, 0.72f, 0.82f) * (1f - seg(t, 0.88f, 0.98f));
            if (flare > 0.01f) {
                for (float[] lamp : HeroArt.LAMPS) {
                    float lx = box.left + box.width() * lamp[0];
                    float ly = box.top + box.height() * lamp[1];
                    float lr = 96 * u * flare;
                    paint.setShader(new RadialGradient(lx, ly, Math.max(1f, lr),
                            new int[] {0xD9FFF3D6, 0x00000000}, null, Shader.TileMode.CLAMP));
                    paint.setAlpha((int) (255 * flare));
                    c.drawCircle(lx, ly, lr, paint);
                    paint.setShader(null);
                }
            }
        }

        // 5) Greeting, large, clear above the car.
        float greet = ease(seg(t, 0.70f, 0.84f)) * overlay;
        if (greet > 0.01f) {
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * greet));
            paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
            paint.setTextSize(56 * u);
            paint.setTextAlign(Paint.Align.CENTER);
            float gy = Math.max(76 * u, home.top - 34 * u);
            c.drawText("Welcome back, Johal", cx, gy, paint);
        }
        paint.setAlpha(255);
        postInvalidateOnAnimation();
    }

    private RectF fallbackBox(int w, int h) {
        float cw = w * 0.54f, ch = cw * 648f / 1152f;
        return new RectF((w - cw) / 2f, h * 0.78f - ch, (w + cw) / 2f, h * 0.78f);
    }
}
