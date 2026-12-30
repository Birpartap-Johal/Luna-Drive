package app.lunadrive.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

/** Johal's Swift as a clean transparent cutout (807x541, segmented from
    his studio shot with rembg/isnet, verified zoomed: complete bumpers,
    wheels and side skirt, no halo, no baked shadow). It has NO
    background of its own — the app background shows around it exactly,
    which is what Johal asked for (30 Dec 2026). One drawing routine
    shared by home and the welcome animation so the animation settles
    into the exact home position. Floor shadow/reflection are drawn
    here, separately, never baked into the asset. */
final class HeroArt {
    private HeroArt() {}

    /** Headlamp centres in the cutout, as fractions of its size. */
    static final float[][] LAMPS = {{0.025f, 0.503f}, {0.462f, 0.543f}};

    static void draw(Canvas c, Bitmap hero, RectF box, float alpha) {
        if (hero == null || box.width() <= 0 || box.height() <= 0 || alpha <= 0.01f) return;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        // Soft floor shadow: blurred dark pool under the tyres, no ring.
        float cx = box.centerX(), floorY = box.bottom - box.height() * 0.015f;
        float rx = box.width() * 0.42f, ry = box.height() * 0.07f;
        paint.setShader(new RadialGradient(cx, floorY, rx,
                new int[] {0x99000000, 0x4D000000, 0x00000000},
                new float[] {0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        paint.setAlpha((int) (255 * alpha));
        c.save();
        c.scale(1f, ry / rx, cx, floorY);
        c.drawCircle(cx, floorY, rx, paint);
        c.restore();
        paint.setShader(null);

        // Faint floor reflection: the cutout mirrored under the tyres,
        // fading out fast. Alpha-aware, so no background patch shows.
        float reflH = box.height() * 0.14f;
        RectF refl = new RectF(box.left, floorY, box.right, floorY + reflH);
        int layer = c.saveLayer(refl, null);
        c.save();
        c.clipRect(refl);
        c.scale(1f, -1f, 0, floorY);
        paint.setAlpha((int) (64 * alpha));
        c.drawBitmap(hero, null, box, paint);
        c.restore();
        paint.setAlpha(255);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        paint.setShader(new android.graphics.LinearGradient(0, floorY, 0, floorY + reflH,
                new int[] {0xFFFFFFFF, 0x00FFFFFF}, new float[] {0f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(refl, paint);
        paint.setShader(null);
        paint.setXfermode(null);
        c.restoreToCount(layer);

        // The car itself, untouched, true proportions.
        paint.setAlpha((int) (255 * alpha));
        c.drawBitmap(hero, null, box, paint);
    }
}
