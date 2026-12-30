package app.lunadrive.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.PathInterpolator;

/** Dotted fuel meter with the car inside. When driving, the car slides up and the speed takes its place. */
final class Gauge extends View {
    private static final float CX = 220, CY = 262, START = 158, SWEEP = 224;
    private final Palette p;
    private final CarArt car;
    /** The car picture (bundled Swift cutout or Johal's own), shown
        big while standing (no dots), fitted into 416x276 at (220,196)
        with its aspect kept — HomeActivity.carHomeBox mirrors this so
        the welcome glide lands exactly here. */
    private final Bitmap hero;
    /** Bundled Swift cutout (diagonal tyre-line floor) vs Johal's own
        picture (generic contact shadow). */
    private final boolean bundled;
    private final RectF heroBox = new RectF();
    private final RectF floorBox = new RectF();
    private final float scale;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path hole = new Path();
    private final Typeface figures, words;
    /** The dots change rarely, so they are drawn once and kept. */
    private Bitmap dots;
    private double share = -1;
    private boolean low, driving, letters;
    private String speed = "", unit = "";
    private boolean over;
    /** 0 shows the car, 1 shows the speed. */
    private float shown;
    /** While the welcome animation glides its own car in, the standing
        car here stays hidden — otherwise it ghosts through the fading
        ground as a second car (Johal's "disappears, appears on left"). */
    private boolean hideCar;

    void hideCar(boolean hide) {
        if (hideCar != hide) { hideCar = hide; invalidate(); }
    }
    private ValueAnimator slide;

    Gauge(Context c, Palette p, Typeface figures, Typeface words, CarArt car, float scale, Bitmap hero, boolean bundled) {
        super(c);
        this.p = p;
        this.figures = figures;
        this.words = words;
        this.car = car;
        this.hero = hero;
        this.bundled = bundled;
        this.scale = scale;
        hole.addCircle(CX, CY, 149, Path.Direction.CW);
    }

    /** letters: show E and F. Without Fuel log the dots follow the speed instead. */
    void level(double share, boolean low, boolean letters) {
        if (share == this.share && low == this.low && letters == this.letters && dots != null) return;
        this.letters = letters;
        this.share = share;
        this.low = low;
        if (dots == null) dots = Bitmap.createBitmap(Math.max(1, Math.round(440 * scale)), Math.max(1, Math.round(370 * scale)), Bitmap.Config.ARGB_8888); else dots.eraseColor(0);
        Canvas c = new Canvas(dots);
        c.scale(scale, scale);
        Paint k = new Paint(Paint.ANTI_ALIAS_FLAG);
        k.setStyle(Paint.Style.STROKE);
        k.setStrokeWidth(4.8f);
        for (int row = 0; row < 5; row++) {
            float r = 192 - row * 9, step = (float) Math.toRadians(SWEEP / Logic.DOTS) * r;
            RectF box = new RectF(CX - r, CY - r, CX + r, CY + r);
            k.setPathEffect(new DashPathEffect(new float[] {4.8f, step - 4.8f}, 0));
            Path all = new Path();
            all.addArc(box, START, SWEEP + 275 / r);
            k.setColor(p.dot);
            c.drawPath(all, k);
            int lit = Logic.lit(Double.isNaN(share) ? 0 : share, row);
            if (lit == 0) continue;
            Path on = new Path();
            on.addArc(box, START, lit == Logic.DOTS ? SWEEP + 275 / r : (lit - 1) * (SWEEP / Logic.DOTS) + 320 / r);
            k.setColor(low ? p.lowDots() : p.lit);
            c.drawPath(on, k);
        }
        invalidate();
        if (!letters) return;
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setTypeface(figures);
        t.setTextSize(22);
        t.setTextAlign(Paint.Align.CENTER);
        t.setColor(low ? p.warn : p.soft);
        c.drawText("E", 58, 358, t);
        t.setColor(p.soft);
        c.drawText("F", 382, 358, t);
    }

    void speed(String speed, String unit, boolean over) {
        if (speed.equals(this.speed) && unit.equals(this.unit) && over == this.over) return;
        this.speed = speed;
        this.unit = unit;
        this.over = over;
        if (shown > 0) invalidate();
    }

    void driving(boolean on, boolean animate) {
        if (on == driving && (slide != null || shown == (on ? 1 : 0))) return;
        driving = on;
        if (slide != null) slide.cancel();
        if (!animate) { shown = on ? 1 : 0; invalidate(); return; }
        slide = ValueAnimator.ofFloat(shown, on ? 1 : 0);
        slide.setDuration(750);
        slide.setInterpolator(new PathInterpolator(.3f, .6f, .25f, 1));
        slide.addUpdateListener(a -> { shown = (float) a.getAnimatedValue(); invalidate(); });
        slide.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { if (slide == a) slide = null; }
            @Override public void onAnimationCancel(android.animation.Animator a) { if (slide == a) slide = null; }
        });
        slide.start();
    }

    @Override protected void onDetachedFromWindow() {
        if (slide != null) { slide.cancel(); slide = null; shown = driving ? 1 : 0; }
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas c) {
        // Dots belong to the moving state only (Johal, 30 Dec 2026):
        // standing still the car picture shows bigger with no arc
        // around it; in motion the speedometer and dots return.
        if (dots != null && shown > 0) {
            paint.setAlpha(Math.round(255 * shown));
            c.drawBitmap(dots, 0, 0, paint);
            paint.setAlpha(255);
        }
        c.save();
        c.scale(scale, scale);
        if (shown < 1 && !hideCar) {
            float alpha = Math.max(0, 1 - shown * 1.4f);
            if (hero != null) {
                // Big standing car on its studio floor (mockup B;
                // lowered 4px so the tyres sit on the contact
                // patches), shrinking/sliding up as speed takes over.
                // The floor stays planted at the standing box and
                // fades out fast — moving state has no floor.
                float aspect = hero.getWidth() / (float) hero.getHeight();
                float sw = Math.min(416, 276 * aspect), sh = sw / aspect;
                floorBox.set(CX - sw / 2, 200 - sh / 2, CX + sw / 2, 200 + sh / 2);
                float ground = Logic.groundAlpha(shown);
                if (ground > 0.01f)
                    HeroArt.drawFloor(c, hero, floorBox, alpha * ground, bundled, p.floorColour(), p.floorMode());
                float w = sw * (1 - 0.36f * shown), h = w / aspect;
                float cx = CX, cy = 200 - 46 * shown;
                heroBox.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
                HeroArt.drawCar(c, hero, heroBox, alpha, bundled, p.floorColour(), p.floorMode());
            } else {
                c.save();
                c.clipPath(hole);
                car.draw(c, 102, 160 - 110 * shown, Math.round(255 * alpha));
                c.restore();
            }
        }
        if (shown > 0) {
            c.save();
            c.clipPath(hole);
            int alpha = Math.round(255 * Math.max(0, shown * 1.4f - .4f));
            float y = 110 * (1 - shown);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setColor(over ? p.over : p.gaugeInk);
            paint.setAlpha(alpha);
            paint.setTypeface(figures);
            paint.setTextSize(138);
            c.drawText(speed, CX, 240 + y, paint);
            paint.setTypeface(words);
            paint.setTextSize(24);
            c.drawText(unit, CX, 296 + y, paint);
            paint.setAlpha(255);
            c.restore();
        }
        c.restore();
    }
}
