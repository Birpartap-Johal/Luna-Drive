package app.lunadrive.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Live map card: OpenStreetMap raster tiles drawn directly (no Google SDK,
    no API key), cached on disk so it still shows the area offline.
    Hotspot-only internet is fine: tiles refresh when available, the cached
    view stays otherwise. Tap handling is the activity's job. */
final class MapTile extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap tile;
    private String key = "";
    private boolean loading;

    MapTile(Context c) { super(c); }

    /** Show the area around lat/lon at zoom 15. Safe to call every second. */
    void show(double lat, double lon) {
        if (lat == 0 && lon == 0) return;
        int z = 15;
        int x = (int) Math.floor((lon + 180) / 360 * (1 << z));
        double latRad = Math.toRadians(lat);
        int y = (int) Math.floor((1 - Math.log(Math.tan(latRad) + 1 / Math.cos(latRad)) / Math.PI) / 2 * (1 << z));
        String k = z + "/" + x + "/" + y;
        if (k.equals(key)) return;
        key = k;
        File cache = new File(getContext().getCacheDir(), "tile_" + z + "_" + x + "_" + y + ".png");
        if (cache.exists()) {
            Bitmap b = BitmapFactory.decodeFile(cache.getPath());
            if (b != null) { tile = b; invalidate(); return; }
        }
        if (loading) return;
        loading = true;
        new Thread(() -> {
            try {
                HttpURLConnection h = (HttpURLConnection) new URL(
                        "https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png").openConnection();
                h.setRequestProperty("User-Agent", "LunaDrive/1.0 (personal car launcher)");
                h.setConnectTimeout(8000);
                h.setReadTimeout(8000);
                try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(cache)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                }
                Bitmap b = BitmapFactory.decodeFile(cache.getPath());
                post(() -> { loading = false; if (b != null && k.equals(key)) { tile = b; invalidate(); } });
            } catch (Exception e) {
                post(() -> loading = false); // Offline: keep whatever we had.
            }
        }).start();
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (tile != null) {
            // Cover-crop the square tile into the card.
            float scale = Math.max(w / (float) tile.getWidth(), h / (float) tile.getHeight());
            float dw = tile.getWidth() * scale, dh = tile.getHeight() * scale;
            paint.setAlpha(255);
            c.drawBitmap(tile, null, new RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint);
            // Darken slightly so the label stays readable.
            paint.setColor(0x33000000);
            c.drawRect(0, 0, w, h, paint);
            // Centre dot = roughly here.
            paint.setColor(0xFF2FE6D8);
            c.drawCircle(w / 2f, h / 2f, 7, paint);
            paint.setColor(Color.WHITE);
            c.drawCircle(w / 2f, h / 2f, 3.5f, paint);
        } else {
            paint.setColor(0xFFB8CCDD);
            paint.setTextSize(Math.min(w, h) * 0.09f);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("Map loads with internet", w / 2f, h / 2f, paint);
        }
    }
}
