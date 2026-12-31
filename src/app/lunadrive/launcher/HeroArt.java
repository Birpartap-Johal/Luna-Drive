package app.lunadrive.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** The car picture (Johal's Swift cutout, or his own picture) as two
    pre-rendered layers of identical geometry: the plain car, and the
    studio floor beneath it (v1.2.3, grounding mockup B, Johal's pick
    30 Dec 2026). The car sits in perspective, so its ground line
    slopes up from the front tyre to the rear tyre; the old
    horizontal shadow/reflection strip ignored that line and the car
    looked like it was gliding/floating. The floor layer now anchors
    to the diagonal tyre line (Logic.FRONT_TYRE / REAR_TYRE):
    soft horizon glow + theme-coloured floor sheen, perspective
    shadow pool, dark contact patches directly under both tyres, and
    a sheared, squashed reflection whose tyre contacts reflect onto
    themselves. Johal's earlier rule still holds: during the welcome
    animation there is just the car picture — no floor/shadow
    sliding with it; floor+shadow+reflection fade in together only
    after landing. Standing home draws both layers at full strength;
    moving state draws no floor (Gauge fades it out first). Own
    picture gets a generic soft contact shadow + floor sheen under
    its bottom edge, reasonable for any aspect.
    Both layers are pre-rendered once on a software canvas (the
    Topway firmware lesson: no saveLayer/DST_IN in the frame loop);
    per-frame work is one or two scaled drawBitmaps, zero
    allocations. Layers are box.width() wide and box.height() *
    COMP_H tall: the car occupies the top box, floor spills below. */
final class HeroArt {
    private HeroArt() {}

    static final float COMP_H = 1.22f;

    /** Home reflection (v1.6.2, 31 Dec 2026): original B-studio
        method Johal praised in v1.2.3, adapted to the new no-blue
        car. Ground line level under the front, rising along the
        tyre line to the rear wheel, level behind it; each column
        mirrors about that ground line with the original 0.38
        squash, so bumper/plate/tyres reflect and both tyre
        contacts reflect onto themselves. Sharp, no blur, and
        slightly opaque only: baked alpha peaks at 104/255 at the
        contact line and fades to nothing 0.16 car-heights below
        it — the solid contour reflection before this read as
        melting down the side. Baked offline, previewed on navy
        and dark before shipping. */
    private static Bitmap reflBmp;
    static void setReflection(Bitmap b) { if (b != null && b != reflBmp) { reflBmp = b; cachedPlain = null; } }
    // Car trim 634x379; reflection canvas same width, 254 tall,
    // its top sits at 208/379 of car height (transparent above
    // each column's ground line).
    static final float REFL_DX = 0f, REFL_DY = 208f / 379f;
    static final float REFL_W = 1f, REFL_H = 254f / 379f;
    private static final RectF REFL_DST = new RectF();
    /** Draw Johal's reflection under a car box, scaling with it. */
    static void drawReflection(Canvas c, RectF box, float alpha) {
        if (reflBmp == null || alpha <= 0.01f) return;
        float w = box.width(), h = box.height();
        REFL_DST.set(box.left + REFL_DX * w, box.top + REFL_DY * h,
                box.left + (REFL_DX + REFL_W) * w, box.top + (REFL_DY + REFL_H) * h);
        PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha)));
        c.drawBitmap(reflBmp, null, REFL_DST, PAINT);
        PAINT.setAlpha(255);
    }

    private static Bitmap cachedPlain;
    private static Bitmap cachedFloor;
    private static Bitmap cachedFor;
    private static int cachedW;
    private static int cachedFloorColour;
    private static boolean cachedBundled;
    private static int cachedMode;
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final RectF DST = new RectF();

    /** Render (or reuse) both layers at at least widthPx wide. Call
        before the animation starts so the first frame never pays. */
    static void prewarm(Bitmap car, int widthPx, boolean bundled, int floorColour, int mode) {
        layers(car, widthPx, bundled, floorColour, mode);
    }

    private static void layers(Bitmap car, int widthPx, boolean bundled, int floorColour, int mode) {
        if (car == null) return;
        int w = Math.max(2, widthPx);
        if (cachedPlain != null && cachedFor == car && cachedW >= w
                && cachedBundled == bundled && cachedFloorColour == floorColour && cachedMode == mode) return;
        int h = Math.max(2, Math.round(w * car.getHeight() / (float) car.getWidth()));
        int compH = Math.round(h * COMP_H);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // Plain car layer: the picture only, nothing under it.
        Bitmap plain = Bitmap.createBitmap(w, compH, Bitmap.Config.ARGB_8888);
        new Canvas(plain).drawBitmap(car, null, new RectF(0, 0, w, h), paint);

        Bitmap floor = Bitmap.createBitmap(w, compH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(floor);
        if (bundled) bundledFloor(c, car, w, h, floorColour, mode, paint);
        else genericFloor(c, car, w, h, floorColour, mode, paint);

        cachedPlain = plain;
        cachedFloor = floor;
        cachedFor = car;
        cachedW = w;
        cachedBundled = bundled;
        cachedFloorColour = floorColour;
        cachedMode = mode;
    }


    // Light-button modes (Johal, 30 Dec 2026): navy = mockup B as
    // approved; dark Classic = deep shadow, restrained golden glow.
    // (White mode removed completely in v1.2.4.)
    // Mode values come from Palette.floorMode().
    static final int MODE_NAVY = 0, MODE_DARK = 1;
    private static int sheen(int mode, int navy) {
        return mode == MODE_DARK ? navy * 62 / 100 : navy;
    }
    private static int shadow(int mode, int navy) {
        return mode == MODE_DARK ? Math.min(240, navy * 128 / 100) : navy;
    }
    private static int shadowColour(int mode) {
        return 0xFF000000;
    }
    private static int reflAlpha(int mode) {
        // Fallback only (baked reflection missing): faded, never solid.
        return mode == MODE_DARK ? 56 : 72;
    }

    /** Soft elliptical radial pool centred (cx,cy), radii (rx,ry),
        colour with centre alpha fading to nothing at the edge. */
    private static void pool(Canvas c, Paint paint, float cx, float cy,
                             float rx, float ry, int colour, int alpha) {
        int rgb = colour & 0x00FFFFFF;
        paint.setShader(new RadialGradient(cx, cy, rx,
                new int[] {(alpha << 24) | rgb,
                           ((alpha * 55 / 100) << 24) | rgb,
                           rgb},
                new float[] {0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        c.save();
        c.scale(1f, ry / rx, cx, cy);
        c.drawCircle(cx, cy, rx, paint);
        c.restore();
        paint.setShader(null);
    }

    /** Mockup B for the bundled Swift: horizon glow along the
        diagonal, floor sheen pool, perspective shadow, tyre contact
        patches, sheared reflection. Drawn back to front. */
    private static void bundledFloor(Canvas c, Bitmap car, int w, int h,
                                     int floorColour, int mode, Paint paint) {
        float fx = (float) Logic.FRONT_TYRE_X * w, fy = (float) Logic.FRONT_TYRE_Y * h;
        float rx2 = (float) Logic.REAR_TYRE_X * w, ry2 = (float) Logic.REAR_TYRE_Y * h;

        // Horizon glow: soft elongated pool rising toward the rear
        // wheel, theme-coloured, no hard line or band edge.
        pool(c, paint, w * 0.56f, h * 0.88f, w * 0.58f, h * 0.14f,
                floorColour, sheen(mode, 42));

        // Floor sheen: broad pool under the car plus a brighter core
        // under the front/centre, like a studio floor catching light.
        pool(c, paint, w * 0.48f, h * 0.97f, w * 0.54f, h * 0.17f, floorColour, sheen(mode, 66));
        pool(c, paint, w * 0.52f, h * 0.995f, w * 0.36f, h * 0.10f, floorColour, sheen(mode, 58));

        // Perspective shadow: elongated pool along the tyre line
        // (front bumper to rear wheel) plus the main pool under the
        // body. Rotated ellipse for the diagonal stretch.
        float ang = (float) Math.toDegrees(Math.atan2(ry2 - fy, rx2 - fx));
        c.save();
        c.rotate(ang, (fx + rx2) / 2f, (fy + ry2) / 2f);
        pool(c, paint, (fx + rx2) / 2f - w * 0.10f, (fy + ry2) / 2f + h * 0.015f,
                w * 0.46f, h * 0.075f, shadowColour(mode), shadow(mode, 118));
        c.restore();
        pool(c, paint, w * 0.46f, h * 0.975f, w * 0.50f, h * 0.082f, shadowColour(mode), shadow(mode, 132));

        // B-studio ground-line reflection, exact shared-canvas
        // geometry. Alpha is baked into the asset (peak 104/255,
        // fading with depth); dark Classic takes it down a touch.
        if (reflBmp != null) {
            RectF rb = new RectF(REFL_DX * w, REFL_DY * h,
                    (REFL_DX + REFL_W) * w, (REFL_DY + REFL_H) * h);
            paint.setAlpha(mode == MODE_DARK ? 190 : 255);
            c.drawBitmap(reflBmp, null, rb, paint);
            paint.setAlpha(255);
        } else reflection(c, car, w, h, paint, true, mode);

        // Contact patches last, darkest, directly under both tyres:
        // this is what makes the tyres visibly touch the ground.
        pool(c, paint, fx, fy + h * 0.006f, w * 0.088f, h * 0.030f, shadowColour(mode), shadow(mode, 205));
        pool(c, paint, rx2, ry2 + h * 0.006f, w * 0.058f, h * 0.024f, shadowColour(mode), shadow(mode, 195));
    }

    /** Generic grounding for Johal's own picture: floor sheen,
        soft contact shadow under the bottom edge, plain squashed
        reflection. No assumed tyre positions. */
    private static void genericFloor(Canvas c, Bitmap car, int w, int h,
                                     int floorColour, int mode, Paint paint) {
        pool(c, paint, w * 0.5f, h * 0.99f, w * 0.54f, h * 0.15f, floorColour, sheen(mode, 60));
        pool(c, paint, w * 0.5f, h * 1.0f, w * 0.38f, h * 0.09f, floorColour, sheen(mode, 50));
        reflection(c, car, w, h, paint, false, mode);
        pool(c, paint, w * 0.5f, h * 0.99f, w * 0.47f, h * 0.058f, shadowColour(mode), shadow(mode, 175));
        pool(c, paint, w * 0.5f, h * 0.995f, w * 0.34f, h * 0.036f, shadowColour(mode), shadow(mode, 150));
    }

    /** Squashed mirror reflection, pre-rendered on this software
        canvas (saveLayer + DST_IN fade is exact here; it never runs
        in the frame loop). Bundled: sheared to the tyre line.
        Generic: straight mirror under the bottom edge. */
    private static void reflection(Canvas c, Bitmap car, int w, int h,
                                   Paint paint, boolean sheared, int mode) {
        float top = sheared ? h * 0.60f : h * 0.985f;
        RectF strip = new RectF(0, top, w, h * COMP_H);
        int layer = c.saveLayer(strip, null);
        c.save();
        c.clipRect(strip);
        Matrix m = new Matrix();
        if (sheared) {
            float fx = (float) Logic.FRONT_TYRE_X * w, fy = (float) Logic.FRONT_TYRE_Y * h;
            float shear = (float) Logic.reflectionShear(w / (float) h);
            // y' = -squash*y + shear*(x-fx) + (fy + squash*fy):
            // front tyre contact maps onto itself; shear chosen so
            // the rear contact does too.
            m.setValues(new float[] {
                    1f, 0f, 0f,
                    shear, (float) -Logic.REFL_SQUASH,
                    fy + (float) Logic.REFL_SQUASH * fy - shear * fx,
                    0f, 0f, 1f});
        } else {
            m.setValues(new float[] {
                    1f, 0f, 0f,
                    0f, -0.32f, h * 0.985f + 0.32f * h * 0.985f,
                    0f, 0f, 1f});
        }
        c.concat(m);
        paint.setAlpha(reflAlpha(mode));
        c.drawBitmap(car, null, new RectF(0, 0, w, h), paint);
        c.restore();
        paint.setAlpha(255);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        float fadeTop = sheared ? h * 0.70f : h * 0.985f;
        paint.setShader(new LinearGradient(0, fadeTop, 0, h * COMP_H,
                new int[] {0xE6FFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                new float[] {0f, 0.68f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(strip, paint);
        paint.setShader(null);
        paint.setXfermode(null);
        c.restoreToCount(layer);
    }

    private static void dst(RectF box) {
        DST.set(box.left, box.top, box.right, box.top + box.height() * COMP_H);
    }

    /** Draw car + floor at full strength (standing home panel). */
    static void draw(Canvas c, Bitmap car, RectF box, float alpha,
                     boolean bundled, int floorColour, int mode) {
        draw(c, car, box, alpha, 1f, bundled, floorColour, mode);
    }

    /** Draw the car in box; floorAlpha 0 = car picture only (welcome
        animation centre/glide, Johal's rule), 1 = floor fully in
        after landing / standing. */
    static void draw(Canvas c, Bitmap car, RectF box, float alpha, float floorAlpha,
                     boolean bundled, int floorColour, int mode) {
        if (car == null || box.width() <= 0 || box.height() <= 0 || alpha <= 0.01f) return;
        layers(car, Math.round(box.width()), bundled, floorColour, mode);
        if (cachedPlain == null) return;
        dst(box);
        if (floorAlpha > 0.01f && cachedFloor != null) {
            PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha * floorAlpha)));
            c.drawBitmap(cachedFloor, null, DST, PAINT);
        }
        PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha)));
        c.drawBitmap(cachedPlain, null, DST, PAINT);
        PAINT.setAlpha(255);
    }

    /** Floor layer only, at its standing box: Gauge keeps the floor
        planted while the car shrinks/slides away into the speed, and
        fades it out fast so the moving state has no floor. */
    static void drawFloor(Canvas c, Bitmap car, RectF box, float alpha,
                          boolean bundled, int floorColour, int mode) {
        if (car == null || box.width() <= 0 || alpha <= 0.01f) return;
        layers(car, Math.round(box.width()), bundled, floorColour, mode);
        if (cachedFloor == null) return;
        dst(box);
        PAINT.setAlpha(Math.round(255 * Math.min(1f, alpha)));
        c.drawBitmap(cachedFloor, null, DST, PAINT);
        PAINT.setAlpha(255);
    }

    /** Car picture only (Gauge transition; floor drawn separately). */
    static void drawCar(Canvas c, Bitmap car, RectF box, float alpha,
                        boolean bundled, int floorColour, int mode) {
        draw(c, car, box, alpha, 0f, bundled, floorColour, mode);
    }
}
