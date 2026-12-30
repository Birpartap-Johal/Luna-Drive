package app.lunadrive.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** The car picture (Johal's Swift cutout, or his own picture) as two
    pre-rendered layers of identical geometry: the plain car, and the
    floor shadow + reflection strip beneath it. Johal, 30 Dec 2026:
    during the welcome animation there is just the car picture — the
    reflection must not slide with it; it fades in only once the car
    has landed in its home position on the left. So WelcomeAnim draws
    the plain layer through fade-in/hold/glide, then ramps the
    reflection layer in after landing; the standing home panel draws
    both at full strength. Same box, same pixels for the car itself,
    so landing never pops. Pre-rendered once: per-frame work is one
    or two hardware-scaled drawBitmaps, no allocations in the frame
    loop (the old per-frame reflection layer made v1.2.0 choppy).
    Layers are box.width() wide and box.height() * COMP_H tall: the
    car occupies the top box, shadow/reflection spill below. */
final class HeroArt {
    private HeroArt() {}

    static final float COMP_H = 1.14f;

    private static Bitmap cachedPlain;
    private static Bitmap cachedRefl;
    private static Bitmap cachedFor;
    private static int cachedW;
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final RectF DST = new RectF();

    /** Render (or reuse) both layers at at least widthPx wide. Call
        before the animation starts so the first frame never pays. */
    static void prewarm(Bitmap car, int widthPx) { layers(car, widthPx); }

    private static void layers(Bitmap car, int widthPx) {
        if (car == null) return;
        int w = Math.max(2, widthPx);
        if (cachedPlain != null && cachedFor == car && cachedW >= w) return;
        int h = Math.max(2, Math.round(w * car.getHeight() / (float) car.getWidth()));
        int compH = Math.round(h * COMP_H);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Plain car layer: the picture only, nothing under it.
        Bitmap plain = Bitmap.createBitmap(w, compH, Bitmap.Config.ARGB_8888);
        new Canvas(plain).drawBitmap(car, null, new RectF(0, 0, w, h), paint);

        // Reflection layer: soft floor shadow (one long pool under the
        // whole car, front bumper to rear wheel, no ring) plus the
        // full-length floor reflection. The mirror is squashed toward
        // the floor (x0.38) so the rear wheel — higher in the picture
        // than the front — still lands inside the strip instead of
        // being clipped away. Even fade.
        Bitmap reflBmp = Bitmap.createBitmap(w, compH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(reflBmp);
        float cx = w / 2f, floorY = h * 0.985f, rx = w * 0.49f, ry = h * 0.075f;
        paint.setShader(new RadialGradient(cx, floorY, rx,
                new int[] {0xA6000000, 0x59000000, 0x00000000},
                new float[] {0f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.save();
        c.scale(1f, ry / rx, cx, floorY);
        c.drawCircle(cx, floorY, rx, paint);
        c.restore();
        paint.setShader(null);
        float reflH = h * 0.14f;
        RectF refl = new RectF(0, floorY, w, floorY + reflH);
        int layer = c.saveLayer(refl, null);
        c.save();
        c.clipRect(refl);
        c.scale(1f, -0.38f, 0, floorY);
        paint.setAlpha(84);
        c.drawBitmap(car, null, new RectF(0, 0, w, h), paint);
        c.restore();
        paint.setAlpha(255);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        paint.setShader(new LinearGradient(0, floorY, 0, floorY + reflH,
                new int[] {0xE6FFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(refl, paint);
        paint.setShader(null);
        paint.setXfermode(null);
        c.restoreToCount(layer);

        cachedPlain = plain;
        cachedRefl = reflBmp;
        cachedFor = car;
        cachedW = w;
    }

    /** Draw the car in box with its reflection at full strength
        (standing home panel). */
    static void draw(Canvas c, Bitmap car, RectF box, float alpha) {
        draw(c, car, box, alpha, 1f);
    }

    /** Draw the car in box; reflAlpha 0 = car picture only (welcome
        animation until landing), 1 = reflection fully in. */
    static void draw(Canvas c, Bitmap car, RectF box, float alpha, float reflAlpha) {
        if (car == null || box.width() <= 0 || box.height() <= 0 || alpha <= 0.01f) return;
        layers(car, Math.round(box.width()));
        if (cachedPlain == null) return;
        DST.set(box.left, box.top, box.right, box.top + box.height() * COMP_H);
        if (reflAlpha > 0.01f && cachedRefl != null) {
            PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha * reflAlpha)));
            c.drawBitmap(cachedRefl, null, DST, PAINT);
        }
        PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha)));
        c.drawBitmap(cachedPlain, null, DST, PAINT);
        PAINT.setAlpha(255);
    }
}
