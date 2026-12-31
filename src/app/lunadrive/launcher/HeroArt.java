package app.lunadrive.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** The car picture as two pre-rendered layers of identical
    geometry: the plain car, and a soft black contact shadow
    beneath it, plus a faded reflection rendered offline with
    the premium stack (scikit-image column mirror about the
    ground line, horizontal wet streaks only — no melting;
    v1.6.3, Johal 31 Dec 2026).
    The car sits in perspective, so the shadow anchors to the
    diagonal tyre line (Logic.FRONT_TYRE / REAR_TYRE): an
    elongated perspective pool along that line, a soft underbody
    pool, and dark contact patches directly under both tyres.
    No floor sheen/glow. During the welcome
    animation there is just the car picture — the shadow fades
    in only after landing; standing home draws both layers;
    moving state draws no shadow (Gauge fades it out first).
    Layers are pre-rendered once on a software canvas; per-frame
    work is one or two scaled drawBitmaps, zero allocations.
    Layers are box.width() wide and box.height() * COMP_H tall:
    the car occupies the top box, shadow spills below. */
final class HeroArt {
    private HeroArt() {}

    static final float COMP_H = 1.22f;

    /** Baked reflection (premium-stack render_reflection.py):
        canvas 634x254, top at 208/379 of car height, alpha peaks
        ~97/255 at the contact line fading with depth. */
    private static Bitmap reflBmp;
    static void setReflection(Bitmap b) { if (b != null && b != reflBmp) { reflBmp = b; cachedPlain = null; } }
    static final float REFL_DY = 208f / 379f, REFL_H = 254f / 379f;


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
    private static int shadow(int mode, int navy) {
        return mode == MODE_DARK ? Math.min(240, navy * 128 / 100) : navy;
    }
    private static int shadowColour(int mode) {
        return 0xFF000000;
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

    /** Black contact shadow for the bundled Swift: perspective
        pool along the tyre line, soft underbody pool, tyre contact
        patches, faded reflection between. No sheen. */
    private static void bundledFloor(Canvas c, Bitmap car, int w, int h,
                                     int floorColour, int mode, Paint paint) {
        float fx = (float) Logic.FRONT_TYRE_X * w, fy = (float) Logic.FRONT_TYRE_Y * h;
        float rx2 = (float) Logic.REAR_TYRE_X * w, ry2 = (float) Logic.REAR_TYRE_Y * h;

        // Perspective shadow: elongated pool along the tyre line
        // (front bumper to rear wheel), rotated for the diagonal.
        float ang = (float) Math.toDegrees(Math.atan2(ry2 - fy, rx2 - fx));
        c.save();
        c.rotate(ang, (fx + rx2) / 2f, (fy + ry2) / 2f);
        pool(c, paint, (fx + rx2) / 2f - w * 0.10f, (fy + ry2) / 2f + h * 0.015f,
                w * 0.46f, h * 0.075f, shadowColour(mode), shadow(mode, 118));
        c.restore();
        // Main soft pool under the body, underlining the whole car.
        pool(c, paint, w * 0.46f, h * 0.975f, w * 0.50f, h * 0.082f, shadowColour(mode), shadow(mode, 132));
        pool(c, paint, w * 0.48f, h * 0.99f, w * 0.42f, h * 0.055f, shadowColour(mode), shadow(mode, 110));

        // Faded reflection over the shadow, under the contact patches.
        if (reflBmp != null) {
            RectF rb = new RectF(0, REFL_DY * h, w, (REFL_DY + REFL_H) * h);
            paint.setAlpha(mode == MODE_DARK ? 190 : 255);
            c.drawBitmap(reflBmp, null, rb, paint);
            paint.setAlpha(255);
        }

        // Contact patches last, darkest, directly under both tyres:
        // this is what makes the tyres visibly touch the ground.
        pool(c, paint, fx, fy + h * 0.006f, w * 0.088f, h * 0.030f, shadowColour(mode), shadow(mode, 205));
        pool(c, paint, rx2, ry2 + h * 0.006f, w * 0.058f, h * 0.024f, shadowColour(mode), shadow(mode, 195));
    }

    /** Generic grounding: soft black contact shadow under the
        bottom edge only. No assumed tyre positions. */
    private static void genericFloor(Canvas c, Bitmap car, int w, int h,
                                     int floorColour, int mode, Paint paint) {
        pool(c, paint, w * 0.5f, h * 0.99f, w * 0.47f, h * 0.058f, shadowColour(mode), shadow(mode, 175));
        pool(c, paint, w * 0.5f, h * 0.995f, w * 0.34f, h * 0.036f, shadowColour(mode), shadow(mode, 150));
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
