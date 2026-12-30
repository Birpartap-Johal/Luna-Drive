package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

/** Luna Drive welcome animation (~3.2s, Canvas, vsync-driven via
    postInvalidateOnAnimation): Suzuki-style badge glow -> SWIFT letters
    light up -> light sweep -> hero Swift rises/scales in -> headlight
    flare -> "Welcome back, Johal" -> fade out to home.
    Any touch skips instantly; the activity also removes it on pause, so a
    reverse-camera / ignition interruption always wins. Original code. */
final class WelcomeAnim extends View {
    private static final long DUR = 3200;
    private final Bitmap hero;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** Clock starts at first draw, not construction (v1.0.3): any delay
        between creating the view and it reaching the screen used to eat
        the animation. -1 = not started yet. */
    private long start = -1;
    private final Runnable done;
    private boolean finished;

    WelcomeAnim(Context c, Runnable done) {
        super(c);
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

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (start < 0) start = SystemClock.elapsedRealtime();
        float t = (SystemClock.elapsedRealtime() - start) / (float) DUR;
        if (t >= 1f) { finish(); return; }
        float u = Math.min(w / 1280f, h / 700f);
        float cx = w / 2f;
        // Overall fade-out in the last 12%.
        float master = 1f - seg(t, 0.88f, 1f);

        // Background: NaviBar purple-navy -> teal gradient.
        paint.setShader(new android.graphics.LinearGradient(0, 0, w, 0,
                0xFF141A20, 0xFF0C2126, Shader.TileMode.CLAMP));
        paint.setAlpha(255);
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // 1) Badge: glowing ring with S, fades as car arrives.
        float badgeIn = ease(seg(t, 0f, 0.16f));
        float badgeOut = 1f - seg(t, 0.34f, 0.5f);
        float badgeA = badgeIn * badgeOut * master;
        if (badgeA > 0.01f) {
            float r = 54 * u * (0.8f + 0.2f * badgeIn);
            float by = h * 0.34f;
            paint.setShader(new RadialGradient(cx, by, r * 2.6f,
                    new int[] {0x662FE6D8, 0x00000000}, null, Shader.TileMode.CLAMP));
            paint.setAlpha((int) (255 * badgeA));
            c.drawCircle(cx, by, r * 2.6f, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3.5f * u);
            paint.setColor(0xFF2FE6D8);
            paint.setAlpha((int) (255 * badgeA));
            c.drawCircle(cx, by, r, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD | Typeface.ITALIC));
            paint.setTextSize(64 * u);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("S", cx, by + 23 * u, paint);
        }

        // 2) SWIFT letters light up one by one under the badge.
        String word = "SWIFT";
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(44 * u);
        paint.setTextAlign(Paint.Align.CENTER);
        float spacing = 52 * u, x0 = cx - spacing * 2;
        for (int i = 0; i < word.length(); i++) {
            float li = ease(seg(t, 0.10f + i * 0.045f, 0.22f + i * 0.045f)) * badgeOut * master;
            if (li <= 0.01f) continue;
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * li));
            c.drawText(word.substring(i, i + 1), x0 + i * spacing, h * 0.34f + 110 * u, paint);
        }

        // 3) Light sweep across the middle.
        float sweep = seg(t, 0.30f, 0.52f);
        if (sweep > 0f && sweep < 1f) {
            float sx = -w * 0.2f + sweep * w * 1.4f;
            paint.setShader(new android.graphics.LinearGradient(sx - 160 * u, 0, sx + 160 * u, 0,
                    new int[] {0x00000000, 0x552FE6D8, 0x00000000}, null, Shader.TileMode.CLAMP));
            paint.setAlpha((int) (255 * master));
            c.drawRect(0, h * 0.18f, w, h * 0.82f, paint);
            paint.setShader(null);
        }

        // 4) Hero car rises + scales in, soft rounded mask via clip.
        float carIn = ease(seg(t, 0.36f, 0.72f));
        if (hero != null && carIn > 0.01f) {
            float cw = w * 0.62f * (0.92f + 0.08f * carIn);
            float ch = cw * hero.getHeight() / (float) hero.getWidth();
            float left = cx - cw / 2f;
            float top = h * 0.52f - ch / 2f + (1f - carIn) * 90 * u;
            // Glowing ring under the car.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3f * u);
            paint.setColor(0xFF2FE6D8);
            paint.setAlpha((int) (200 * carIn * master));
            c.drawOval(new RectF(cx - cw * 0.42f, top + ch * 0.86f, cx + cw * 0.42f, top + ch * 1.02f), paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha((int) (255 * carIn * master));
            c.drawBitmap(hero, null, new RectF(left, top, left + cw, top + ch), paint); // Transparent cutout: no card.

            // 5) Headlight flare (approx. lamp positions in the hero image).
            float flare = seg(t, 0.68f, 0.78f) * (1f - seg(t, 0.86f, 0.98f));
            if (flare > 0.01f) {
                float[][] lamps = {{0.05f, 0.53f}, {0.50f, 0.60f}};
                for (float[] lamp : lamps) {
                    float lx = left + cw * lamp[0], ly = top + ch * lamp[1];
                    float lr = 90 * u * flare;
                    paint.setShader(new RadialGradient(lx, ly, Math.max(1f, lr),
                            new int[] {0xCCFFF6D8, 0x00000000}, null, Shader.TileMode.CLAMP));
                    paint.setAlpha((int) (255 * flare * master));
                    c.drawCircle(lx, ly, lr, paint);
                    paint.setShader(null);
                }
            }
        }

        // 6) Greeting text.
        float greet = ease(seg(t, 0.66f, 0.82f)) * master;
        if (greet > 0.01f) {
            paint.setColor(Color.WHITE);
            paint.setAlpha((int) (255 * greet));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextSize(40 * u);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("Welcome back, Johal", cx, h * 0.90f, paint);
        }
        paint.setAlpha(255);
        postInvalidateOnAnimation();
    }
}
