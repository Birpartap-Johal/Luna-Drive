package app.lunadrive.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The home screen. All positions are in the units of {@link Logic.Grid}, which fits them to any display. */
public class HomeActivity extends Activity {
    private static final int LOCATION = 1, PICTURE = 2, SOUND = 3, BLUETOOTH = 4;
    private static final int[] LIMITS = {0, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private Palette p;
    private Typeface figures, bold, medium;
    /** Fills the window; root is drawn again inside it whenever the size changes. */
    private FrameLayout frame;
    private FrameLayout root;
    private Logic.Grid grid = new Logic.Grid(1280, 660);
    private Gauge gauge;
    private TextView range, rangeText, song, songState, aqi, aqiWord, wxTitle, wxText, muteText;
    private final TextView[] stat = new TextView[3], statText = new TextView[3], rowTitle = new TextView[2], rowText = new TextView[2];
    private final ImageView[] rowIcon = new ImageView[2];
    private ImageView prev, play, next, wxIcon, muteIcon, appsIcon;
    private TextView appsText, autoText, autoValue, updateValue;
    private String autoName;
    private TextView clockText, dateText, speedText, speedSub, fuelVal, fuelSub, fuelAvg, songTime;
    private ImageView songArt;
    private View speedBar, songBar, fuelBar;
    private float speedShare, songShare, fuelShare;
    private final TextView[] tripVal = new TextView[5];
    private MapTile mapTile;
    private WelcomeAnim welcomeAnim;
    private int wxTop;
    private View aqiStripe, wxPanel, weatherTile, muteTile;
    private FrameLayout sheet;
    private String sheetName;

    private Media media;
    private Fuel fuel;
    private Weather weather;
    private boolean fuelLog;
    private boolean visible, fetching, reading, muted, showHidden;
    private long nextWeather, fuelRead, asked;

    // ---- Life ----
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        bold = font("barlow_semibold.ttf", "sans-serif-medium");
        medium = font("barlow_medium.ttf", "sans-serif-medium");
        figures = font("barlow_semicondensed.ttf", "sans-serif-condensed");
        // Metric unless Johal himself chose otherwise in Settings: head units
        // often report a US locale, which silently gave mph/mi and Fahrenheit.
        Logic.units = Store.prefs(this).getBoolean("units chosen", false)
                ? Math.max(0, Math.min(Logic.UNITS.length - 1, Store.prefs(this).getInt("units", Logic.METRIC)))
                : Logic.METRIC;
        Logic.h24 = android.text.format.DateFormat.is24HourFormat(this);
        Diag.init(this);
        media = new Media(this, this::showMedia);
        Rpm.get(this).start();
        if (TwBt.used()) TwBt.get(this); // Open the Topway BT channel early.
        fuel = Fuel.saved(this);
        fuelLog = Fuel.installed(this);
        weather = Weather.saved(this);
        DriveService.log(this);
        Auto.listen(this);
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        // Newer Android draws apps behind its own bars; keep clear of them.
        frame.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(), i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> main.post(this::fit));
        setContentView(frame);
        if (Store.prefs(this).getBoolean("muted", false)) volume(true); // The power went while muted.
        Store.prefs(this).edit().putBoolean("muted", false).apply();
        Welcome.animListener = this::showWelcomeAnim;
        Welcome.watch(getApplicationContext()); // Greet on wake too: this display sleeps instead of rebooting.
        Welcome.maybe(getApplicationContext());
    }

    /** Lays the screen out again if the room for it changed: first start, turned, or split screen. */
    private void fit() {
        int w = frame.getWidth() - frame.getPaddingLeft() - frame.getPaddingRight(), h = frame.getHeight() - frame.getPaddingTop() - frame.getPaddingBottom();
        if (w <= 0 || h <= 0 || root != null && root.getTag().equals(w + "x" + h)) return;
        String open = sheetName;
        grid = new Logic.Grid(w, h);
        build();
        root.setTag(w + "x" + h);
        if (!Store.prefs(this).getBoolean("set up", false)) openSettings();
        else if ("All apps".equals(open)) openApps();
        else if ("Settings".equals(open)) openSettings();
        else if (Auto.NAME.equals(open)) openAuto();
        maybeShowPendingAnim();
    }

    private Typeface font(String file, String otherwise) {
        try { return Typeface.createFromAsset(getAssets(), file); } catch (RuntimeException e) { return Typeface.create(otherwise, otherwise.endsWith("condensed") ? Typeface.BOLD : Typeface.NORMAL); }
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        Welcome.resumed(this);
        Install.asked = 0; // The driver is back from it.
        Logic.h24 = android.text.format.DateFormat.is24HourFormat(this);
        DriveService.start(this);
        DriveService.onChange = this::showCar;
        media.start();
        boolean had = fuelLog;
        fuelLog = Fuel.installed(this);
        boolean other = had != fuelLog || autoText != null && !autoName.equals(Auto.name(this)); // An app came or went.
        if (root != null && (other || "Settings".equals(sheetName))) {
            boolean settings = "Settings".equals(sheetName);
            if (other) { build(); fitTag(); }
            if (settings) openSettings();
        }
        Auto.onChange = this::showAuto;
        if (Auto.NAME.equals(sheetName)) openAuto();
        showAuto();
        Auto.check(this);
        if (fuelLog && SystemClock.elapsedRealtime() > fuelRead) readFuel();
        if (!fuelLog) DriveService.log(this).forgetBefore(Store.now() - 40 * 86400000L);
        main.removeCallbacks(everySecond);
        main.post(everySecond);
        main.post(this::maybeShowPendingAnim); // Greeting may have fired before we were ready.
    }

    @Override protected void onPause() {
        visible = false;
        // Reverse camera / anything else wins instantly while paused. But a
        // transient pause in the wake sequence (animation unseen or barely
        // started) re-arms it for the resume instead of eating it (v1.0.3).
        if (welcomeAnim != null && !welcomeAnim.isFinished() && welcomeAnim.shownMs() < 700)
            Welcome.requestAnim();
        hideWelcomeAnim();
        Welcome.paused(this);
        DriveService.onChange = Auto.onChange = null;
        main.removeCallbacks(everySecond);
        media.stop();
        super.onPause();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closeSheet(); }

    @Override protected void onDestroy() {
        if (muted) muted(false);
        getSystemService(AudioManager.class).abandonAudioFocus(focus);
        Auto.stop(this);
        Welcome.animListener = null; // A pending animation survives for the next instance.
        // Welcome's screen receiver stays registered for the life of the process,
        // so a wake is still seen if this activity was torn down in the meantime.
        background.shutdown();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        DriveService.start(this);
        if (code == BLUETOOTH) Rpm.get(this).restart();
        // An answer this quick means Android showed nothing, because it was refused for good. Only the system's own page can allow it now.
        if (code == LOCATION && SystemClock.elapsedRealtime() - asked < 500 && !located() && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            go(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", getPackageName(), null)));
        }
        nextWeather = 0;
        if ("Settings".equals(sheetName)) openSettings();
    }

    private boolean located() { return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }

    @Override public void onBackPressed() { closeSheet(); }

    private final Runnable everySecond = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            main.postDelayed(this, 1000 - SystemClock.elapsedRealtime() % 1000);
            if (root == null) return;
            if (p.gradA == 0 && wantLight() != p.light) rebuild(); // NaviBar blue is always dark; without this guard it rebuilt every second.
            showCar();
            showMedia();
            if (Install.percent >= 0 || Auto.NAME.equals(sheetName) || "Settings".equals(sheetName)) showAuto();
            long t = SystemClock.elapsedRealtime();
            if (t > nextWeather && !fetching) fetchWeather();
        }
    };

    // ---- Background work ----
    private void readFuel() {
        if (reading) return;
        reading = true;
        background.execute(() -> {
            Fuel f = Fuel.read(getApplicationContext());
            main.post(() -> {
                reading = false;
                fuelRead = SystemClock.elapsedRealtime() + (f == null ? 0 : 30 * 60000);
                if (f == null) return;
                fuel = f;
                if (f.has("as_of")) DriveService.log(this).forgetBefore(f.time("as_of"));
                showCar();
            });
        });
    }

    private void fetchWeather() {
        double[] at = place();
        if (at == null) { nextWeather = SystemClock.elapsedRealtime() + 10000; showWeather(); return; }
        fetching = true;
        background.execute(() -> {
            Weather w = Weather.fetch(getApplicationContext(), at[0], at[1]);
            main.post(() -> {
                fetching = false;
                // Offline right after startup is normal: the connection takes a moment.
                nextWeather = SystemClock.elapsedRealtime() + (w == null ? 20000 : 15 * 60000);
                if (w != null) weather = w;
                showWeather();
            });
        });
    }

    /** Last known position, else the one saved before, else null. */
    private double[] place() {
        Location best = null;
        try {
            LocationManager m = getSystemService(LocationManager.class);
            for (String provider : m.getProviders(true)) {
                Location l = m.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) best = l;
            }
        } catch (SecurityException e) { /* Not allowed yet. */ }
        if (best != null) Store.prefs(this).edit().putFloat("lat", (float) best.getLatitude()).putFloat("lon", (float) best.getLongitude()).apply();
        if (!Store.prefs(this).contains("lat")) return null;
        return new double[] {Store.prefs(this).getFloat("lat", 0), Store.prefs(this).getFloat("lon", 0)};
    }

    /** Dark by default, never auto (Johal, 29 Dec 2026): the day palette
        used to take over in the morning. The Light button on the home screen
        is the only way to light mode, and it stays as he left it. */
    private boolean wantLight() { return Store.prefs(this).getBoolean("light manual", false); }

    /** One speed-warning threshold for both the red speed and the beep.
        Falls back to the old overspeed pref (default 100) until first set. */
    private int speedLimit() {
        return Store.prefs(this).contains("limit") ? Store.prefs(this).getInt("limit", 0)
                : Store.prefs(this).getInt("overspeed", 100);
    }

    // ---- Building blocks ----
    private int px(float units) { return Math.round(units * grid.scale); }

    private <V extends View> V put(ViewGroup in, V v, int x, int y, int w, int h) {
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(Math.max(1, px(x + w) - px(x)), Math.max(1, px(y + h) - px(y)));
        l.leftMargin = px(x);
        l.topMargin = px(y);
        in.addView(v, l);
        return v;
    }

    private FrameLayout panel(int which) { int[] a = grid.at[which]; return panel(root, a[0], a[1], a[2], a[3]); }

    private FrameLayout panel(ViewGroup in, int x, int y, int w, int h) { return panel(in, x, y, w, h, 18); }

    private FrameLayout panel(ViewGroup in, int x, int y, int w, int h, int radius) {
        FrameLayout f = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable();
        // Glass tile like the mockup: faint translucent fill over the one
        // background, thin light border.
        if (p.gradA != 0) { g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            g.setColors(new int[] {0x4A2A3A42, 0x33141E24}); g.setStroke(px(1), 0x38FFFFFF); }
        else g.setColor(p.panel);
        g.setCornerRadius(px(radius));
        f.setBackground(g);
        f.setClipToOutline(true);
        return put(in, f, x, y, w, h);
    }

    private TextView text(ViewGroup in, String s, int x, int y, int w, int h, int size, Typeface face, int colour, int gravity) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTypeface(face);
        t.setTextColor(colour);
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setGravity(gravity | Gravity.CENTER_VERTICAL);
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return put(in, t, x, y, w, h);
    }

    private ImageView icon(ViewGroup in, int res, int x, int y, int size, int colour) {
        ImageView i = new ImageView(this);
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        i.setImageResource(res);
        i.setImageTintList(ColorStateList.valueOf(colour));
        return put(in, i, x, y, size, size);
    }

    private FrameLayout button(ViewGroup in, String label, int x, int y, int w, int h, Runnable tap) {
        FrameLayout b = new FrameLayout(this);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4796786E), null, new ColorDrawable(Color.WHITE)));
        b.setContentDescription(label);
        b.setOnClickListener(v -> tap.run());
        return put(in, b, x, y, w, h);
    }

    private void line(ViewGroup in, int x, int y, int w, int h) {
        View v = new View(this);
        v.setBackgroundColor(p.line);
        put(in, v, x, y, w, h);
    }

    private static void set(TextView t, String s) { if (!TextUtils.equals(t.getText(), s)) t.setText(s); }

    private static void tint(ImageView i, int colour) { i.setImageTintList(ColorStateList.valueOf(colour)); }

    // ---- The screen ----
    /** Draws everything again in new colours or units, keeping an open sheet open. */
    private void rebuild() {
        String open = sheetName;
        Object size = root.getTag();
        build();
        root.setTag(size);
        if ("Settings".equals(open)) openSettings(); else if ("All apps".equals(open)) openApps(); else if (Auto.NAME.equals(open)) openAuto();
    }

    /** Greeting/preview wants the animation. If the screen is not ready
        (not resumed, or first layout/build still pending) it stays pending
        and maybeShowPendingAnim() shows it the moment we are ready —
        instead of being wiped by build()'s removeAllViews (v1.0.3 fix for
        "animation never plays, just a solid picture"). */
    private void showWelcomeAnim() {
        if (!Welcome.pref(this, "welcome anim") || frame == null) return;
        if (!visible || root == null || frame.getWidth() <= 0) {
            if (!Welcome.hasPendingAnim()) Welcome.requestAnim(); // Don't refresh the expiry.
            main.postDelayed(this::maybeShowPendingAnim, 150);
            return;
        }
        Welcome.consumePendingAnim();
        hideWelcomeAnim();
        welcomeAnim = new WelcomeAnim(this, this::hideWelcomeAnim);
        frame.addView(welcomeAnim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        welcomeAnim.bringToFront();
    }

    private void maybeShowPendingAnim() {
        if (!Welcome.hasPendingAnim() || welcomeAnim != null) return;
        if (!visible || root == null || frame == null || frame.getWidth() <= 0) {
            main.postDelayed(this::maybeShowPendingAnim, 150); // Bounded by the pending expiry.
            return;
        }
        showWelcomeAnim();
    }

    private void hideWelcomeAnim() {
        if (welcomeAnim != null && welcomeAnim.getParent() != null) ((ViewGroup) welcomeAnim.getParent()).removeView(welcomeAnim);
        welcomeAnim = null;
    }

    /** Luna Drive home (Johal's layout, 30 Dec 2026): hero Swift centred on a
        glowing ring, Speed + full Trip left, Now Playing / Map / Fuel Log
        right, clock+date top-left, weather top-right, floating dock with
        Home/Apps/Music/Maps + two quick-use app slots (hold to change).
        No Settings button (hidden in All apps). Designed in 1280x660 units:
        the usable area of his 1280x800 display above the factory NaviBar. */
    private void build() {
        p = new Palette(wantLight(), Store.prefs(this).getInt("theme", 1));
        sheet = null;
        sheetName = null;
        root = new FrameLayout(this);
        root.setTag("");
        root.setBackgroundColor(p.bg);
        frame.setBackgroundColor(p.light ? Color.BLACK : p.bg);

        // Responsive geometry (v1.0.1): positions anchor to grid.dw/dh, the
        // design units actually visible, NOT a fixed 1280x660. v1.0.0 scaled
        // to fit height and left the extra width empty on Johal's display,
        // whose usable area above the NaviBar is much wider than 1280x660.
        int DW = grid.dw, DH = grid.dh;
        int sideW = Math.max(248, Math.min(520, Math.round(DW * 0.21f)));
        int dockY = DH - 128, bottom = dockY - 12, top = 92;
        int rightX = DW - 16 - sideW;
        int heroX = 16 + sideW + 16, heroW = rightX - 16 - heroX, heroH = bottom - top;
        if (p.gradA != 0) put(root, new BgView(DW, DH, heroX + heroW / 2, bottom), 0, 0, DW, DH);

        // Top bar: clock + date left, weather right (anchored to real edge).
        clockText = text(root, "", 28, 6, 420, 62, 54, figures, p.ink, Gravity.START);
        dateText = text(root, "", 30, 66, 460, 28, 22, medium, p.soft, Gravity.START);
        wxIcon = icon(root, R.drawable.ic_cloud, DW - 330, 22, 44, p.accent);
        wxTitle = text(root, "", DW - 276, 10, 248, 44, 38, bold, p.ink, Gravity.END);
        wxText = text(root, "", DW - 276, 54, 248, 26, 20, medium, p.soft, Gravity.END);
        aqi = aqiWord = null; aqiStripe = wxPanel = null;
        weatherTile = button(root, "Weather", DW - 356, 0, 340, 92, this::openWeather);

        // Left: Speed tile over Trip tile; both share the column height.
        int colH = bottom - top, speedH = Math.max(148, colH * 36 / 100), tripY = top + speedH + 12, tripH = bottom - tripY;
        FrameLayout speed = panel(root, 16, top, sideW, speedH);
        text(speed, "SPEED", 24, 16, sideW - 48, 26, 19, bold, p.soft, Gravity.START);
        speedBar = arc(speed, 24, 44, sideW - 48, speedH - 96, () -> speedShare);
        speedText = text(speed, "--", 24, speedH - 92, sideW - 150, 84, 80, figures, p.ink, Gravity.START);
        speedSub = text(speed, Logic.speedUnit(), sideW - 118, speedH - 52, 96, 30, 24, medium, p.soft, Gravity.START);
        button(speed, "Speed", 0, 0, sideW, speedH, () -> {});

        // Left: Trip tile, all the info Car Home showed.
        FrameLayout trip = panel(root, 16, tripY, sideW, tripH);
        icon(trip, R.drawable.ic_maps, 22, 12, 26, p.soft);
        text(trip, "TRIP", 58, 12, sideW - 80, 26, 19, bold, p.soft, Gravity.START);
        String[] labels = {"this trip", "time", "Avg. speed", "last 7 days"};
        int colW = (sideW - 44) / 2, rowH = Math.max(78, (tripH - 92) / 2);
        for (int i = 0; i < 4; i++) {
            int x = 22 + (i % 2) * colW, y = 48 + (i / 2) * rowH;
            tripVal[i] = text(trip, "--", x, y, colW - 4, 42, 34, figures, p.ink, Gravity.START);
            text(trip, labels[i], x, y + 44, colW - 4, 24, 18, medium, p.soft, Gravity.START);
        }
        line(trip, 22, 48 + rowH - 8, sideW - 44, 1);
        line(trip, 22 + colW - 6, 52, 1, rowH * 2 - 24);
        tripVal[4] = null;

        // Centre: transparent hero Swift, large, sitting on the glowing
        // ring drawn by BgView — no card, exactly like the mockup.
        ImageView hero = new ImageView(this);
        hero.setScaleType(ImageView.ScaleType.FIT_CENTER);
        hero.setImageResource(R.drawable.hero_cutout);
        // True aspect from the image itself (v1.0.3: the old cutout was
        // stretched and the hardcoded 1280x801 box matched the stretch).
        android.graphics.drawable.Drawable hd = hero.getDrawable();
        float carAspect = hd != null && hd.getIntrinsicWidth() > 0
                ? hd.getIntrinsicHeight() / (float) hd.getIntrinsicWidth() : 0.62f;
        int carW = Math.round(heroW * 0.98f), carH = Math.round(carW * carAspect);
        if (carH > heroH) { carH = heroH; carW = Math.round(carH / carAspect); }
        put(root, hero, heroX + (heroW - carW) / 2, bottom - carH + 8, carW, carH);
        gauge = null;

        // Right column: Now Playing over the T-Link launcher tile.
        // (Map + Fuel Log removed at Johal's request, 30 Dec 2026.)
        int musicH = Math.max(186, Math.min(colH * 54 / 100, colH - 132)), linkY = top + musicH + 12, linkH = bottom - linkY;
        FrameLayout music = panel(root, rightX, top, sideW, musicH);
        text(music, "NOW PLAYING", 24, 16, sideW - 48, 26, 18, bold, p.soft, Gravity.START);
        FrameLayout now = button(music, "Open the music app", 0, 42, sideW, 56, this::openPlayer);
        songArt = icon(now, R.drawable.ic_music, 24, 2, 52, p.accent);
        song = text(now, "", 92, 2, sideW - 114, 32, 25, bold, p.ink, Gravity.START);
        songState = text(now, "", 92, 34, sideW - 114, 22, 19, medium, p.soft, Gravity.START);
        songBar = bar(music, 24, musicH - 88, sideW - 48, () -> songShare);
        songTime = text(music, "", 24, musicH - 72, sideW - 48, 22, 16, medium, p.soft, Gravity.START);
        now.setOnLongClickListener(v -> { openDiag(); return true; });
        int bw = sideW / 3, by = musicH - 56;
        prev = icon(button(music, "Previous song", 0, by, bw, 54, () -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)), R.drawable.ic_prev, (bw - 40) / 2, 7, 40, p.accent);
        play = icon(button(music, "Play or pause", bw, by - 4, bw, 58, () -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)), R.drawable.ic_play, (bw - 50) / 2, 4, 50, p.accent);
        next = icon(button(music, "Next song", 2 * bw, by, sideW - 2 * bw, 54, () -> key(KeyEvent.KEYCODE_MEDIA_NEXT)), R.drawable.ic_next, (bw - 40) / 2, 7, 40, p.accent);
        mapTile = null; fuelVal = fuelSub = fuelAvg = null; fuelBar = null;

        // Right: T-Link (phone mirroring / CarPlay) launcher tile.
        FrameLayout link = panel(root, rightX, linkY, sideW, linkH);
        String linkId = Apps.tlink(this);
        Drawable linkIcon = null; String linkName = "T-Link";
        if (linkId != null) try {
            android.content.pm.ActivityInfo a = getPackageManager().getActivityInfo(ComponentName.unflattenFromString(linkId), 0);
            linkName = a.loadLabel(getPackageManager()).toString(); linkIcon = a.loadIcon(getPackageManager());
        } catch (PackageManager.NameNotFoundException e) { linkId = null; }
        int iconSize = Math.min(84, Math.max(48, linkH - 36));
        ImageView li = icon(link, R.drawable.ic_phone, 26, (linkH - iconSize) / 2, iconSize, p.accent);
        if (linkIcon != null) { li.setImageTintList(null); li.setImageDrawable(linkIcon); }
        text(link, linkName, 42 + iconSize, linkH / 2 - 40, sideW - 58 - iconSize, 38, 30, bold, p.ink, Gravity.START);
        text(link, linkId != null ? "Phone mirroring" : "Not installed", 42 + iconSize, linkH / 2 + 2, sideW - 58 - iconSize, 28, 20, medium, p.soft, Gravity.START);
        final String openId = linkId;
        button(link, linkName, 0, 0, sideW, linkH, () -> { if (openId != null) go(Apps.intent(openId)); else say("T-Link isn't installed"); });

        // Bottom floating dock, centred: Home / Apps / Music / Maps + quick-use slots.
        int dockW = Math.min(DW - 32, Math.max(800, Math.min(1120, Math.round(DW * 0.62f))));
        FrameLayout dock = panel(root, (DW - dockW) / 2, dockY, dockW, 112, 56);
        dockItem(dock, dockW, 0, "Home", R.drawable.ic_car, () -> closeSheet());
        dockItem(dock, dockW, 1, "Apps", R.drawable.ic_apps, () -> { if (sheet != null) closeSheet(); else openApps(); });
        dockItem(dock, dockW, 2, "Music", R.drawable.ic_music, this::openPlayer);
        dockItem(dock, dockW, 3, "Maps", R.drawable.ic_maps, this::openMaps);
        quickSlot(dock, dockW, 4, Apps.VIDEOS, "Videos", R.drawable.ic_video);
        quickSlot(dock, dockW, 5, Apps.BLUETOOTH, "Bluetooth", R.drawable.ic_bluetooth);
        muteTile = null; muteText = null; muteIcon = null;
        autoText = null;

        frame.removeAllViews();
        frame.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // A rebuild must never wipe a showing welcome animation (v1.0.3).
        if (welcomeAnim != null) {
            frame.addView(welcomeAnim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            welcomeAnim.bringToFront();
        }
        showCar();
        showWeather();
        showMedia();
    }


    /** Thin teal progress line with a dot, like the mockup's speed/music bars. */
    private View bar(ViewGroup in, int x, int y, int w, java.util.function.Supplier<Float> share) {
        View v = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                float f = Math.max(0f, Math.min(1f, share.get()));
                paint.setColor(0xFF3D4E57); paint.setStrokeWidth(px(4)); paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                c.drawLine(px(2), px(7), px(w - 2), px(7), paint);
                paint.setColor(0xFF2FE6D8);
                c.drawLine(px(2), px(7), px(2 + (w - 4) * f), px(7), paint);
                c.drawCircle(px(2 + (w - 4) * f), px(7), px(6), paint);
            }
        };
        return put(in, v, x, y, w, 14);
    }

    /** Speed arc like the mockup: track + teal progress sweep. */
    private View arc(ViewGroup in, int x, int y, int w, int h, java.util.function.Supplier<Float> share) {
        View v = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                float f = Math.max(0f, Math.min(1f, share.get()));
                float d = Math.min(getWidth(), getHeight() * 2f), left = (getWidth() - d) / 2f, top = getHeight() - d / 2f;
                android.graphics.RectF box = new android.graphics.RectF(left + px(8), top + px(8), left + d - px(8), top + d - px(8));
                paint.setStrokeWidth(px(9)); paint.setColor(0xFF2C3E47);
                c.drawArc(box, 180, 180, false, paint);
                paint.setColor(0xFF2FE6D8);
                if (f > 0.004f) c.drawArc(box, 180, 180 * f, false, paint);
            }
        };
        return put(in, v, x, y, w, h);
    }

    /** Mockup background: charcoal gradient, subtle teal waves, floor glow
        and the glowing ring under the car. Drawn once, full window. */
    private final class BgView extends View {
        private final int dw, dh, cx, floorY;
        BgView(int dw, int dh, int cx, int floorY) { super(HomeActivity.this); this.dw = dw; this.dh = dh; this.cx = cx; this.floorY = floorY; }
        @Override protected void onDraw(android.graphics.Canvas c) {
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new android.graphics.LinearGradient(0, 0, 0, getHeight(),
                    new int[] {0xFF1B242E, 0xFF10181F, 0xFF08161B}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            // Spotlight halo behind the car (soft radial, no hard edge).
            float spotR = px(Math.min(dw * 0.34f, 620));
            paint.setShader(new android.graphics.RadialGradient(px(cx), px(floorY - dh * 0.34f), spotR,
                    new int[] {0x3D9FD8D2, 0x1A2E6B72, 0x00000000}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(px(cx), px(floorY - dh * 0.34f), spotR, paint);
            paint.setShader(null);
            // Teal wave contours sweeping behind the car.
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            for (int i = 0; i < 9; i++) {
                paint.setStrokeWidth(px(1.3f));
                paint.setColor(0xFF2A7A82);
                paint.setAlpha(Math.max(0, 78 - i * 9));
                android.graphics.Path path = new android.graphics.Path();
                float base = dh * (0.26f + i * 0.05f);
                path.moveTo(0, px(base + 90));
                path.cubicTo(px(dw * 0.28f), px(base - 130), px(dw * 0.55f), px(base + 150), px(dw * 0.78f), px(base - 60));
                path.cubicTo(px(dw * 0.90f), px(base - 150), px(dw), px(base - 90), px(dw), px(base - 40));
                c.drawPath(path, paint);
            }
            paint.setAlpha(255);
            // Floor: soft teal glow pool + realistic blurred shadow under the
            // car. No stroked ring (Johal: the line looked fake).
            float rx = px(Math.min(dw * 0.30f, 560)), ry = px(64), cy = px(floorY + 6);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setShader(new android.graphics.RadialGradient(px(cx), cy, rx,
                    new int[] {0x592FE6D8, 0x262FE6D8, 0x00000000}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.save(); c.scale(1f, ry / rx, px(cx), cy); c.drawCircle(px(cx), cy, rx, paint); c.restore();
            paint.setShader(new android.graphics.RadialGradient(px(cx), cy, rx * 0.86f,
                    new int[] {0xB3000000, 0x59000000, 0x00000000}, new float[] {0f, 0.62f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.save(); c.scale(1f, (ry * 0.72f) / (rx * 0.86f), px(cx), cy); c.drawCircle(px(cx), cy, rx * 0.86f, paint); c.restore();
            paint.setShader(null);
        }
    }

    private void dockItem(ViewGroup in, int dockW, int n, String name, int icon, Runnable tap) {
        int w = dockW / 6, x = n * w;
        FrameLayout b = button(in, name, x, 0, w, 112, tap);
        if (n == 0 && p.gradA != 0) { // Home: subtle teal underline only, no filled box.
            View under = new View(this); under.setBackgroundColor(0xFF2FE6D8);
            put(b, under, (w - 44) / 2, 104, 44, 4);
        }
        ImageView i = icon(b, icon, (w - 44) / 2, 18, 44, n == 0 && p.gradA != 0 ? 0xFF2FE6D8 : p.ink);
        TextView label = text(b, name, 2, 68, w - 4, 26, 20, bold, n == 0 && p.gradA != 0 ? 0xFF2FE6D8 : p.ink, Gravity.CENTER);
        if (n == 1) { appsIcon = i; appsText = label; }
    }

    /** Quick-use app slot like Car Home: tap opens, hold to change the app. */
    private void quickSlot(ViewGroup in, int dockW, int n, int slot, String name, int icon) {
        String chosen = Store.prefs(this).getString("button " + slot, null), label = name;
        Drawable own = null;
        if (chosen != null && chosen.equals(Apps.button(this, slot))) {
            try {
                android.content.pm.ActivityInfo a = getPackageManager().getActivityInfo(ComponentName.unflattenFromString(chosen), 0);
                label = a.loadLabel(getPackageManager()).toString();
                own = a.loadIcon(getPackageManager());
            } catch (PackageManager.NameNotFoundException e) { /* Removed since. */ }
        }
        int w = dockW / 6, x = n * w;
        FrameLayout b = button(in, label, x, 0, w, 112, () -> openButton(slot, name));
        ImageView i = icon(b, icon, (w - 44) / 2, 18, 44, p.ink);
        if (own != null) { i.setImageTintList(null); i.setImageDrawable(own); }
        text(b, label, 2, 68, w - 4, 26, 20, bold, p.ink, Gravity.CENTER);
        b.setOnLongClickListener(v -> { chooseButton(slot, name); return true; });
    }

    /** Half of the space Map has when it is alone. Returns the lower line. */
    private TextView half(ViewGroup in, int n, String name, String sub, int icon, Runnable tap) {
        int w = grid.at[Logic.MAP][2] / 2, h = grid.at[Logic.MAP][3] - 96, y = (h - 126) / 2;
        FrameLayout b = button(in, name, n * w, 0, w, h, tap);
        icon(b, icon, (w - 58) / 2, y, 58, p.accent);
        text(b, name, 4, y + 64, w - 8, 34, 28, bold, p.ink, Gravity.CENTER);
        return text(b, sub, 4, y + 99, w - 8, 27, 21, medium, p.soft, Gravity.CENTER);
    }

    private ImageView shortcut(ViewGroup in, int n, String name, int icon, Runnable tap) {
        int[] a = grid.at[Logic.APPS];
        int w = a[2] / 3, h = a[3] / 2, x = n % 3 * w, y = n / 3 * h, t = (h - 78) / 2;
        FrameLayout b = button(in, name, x, y, w, h, tap);
        ImageView i = icon(b, icon, (w - 46) / 2, t, 46, p.accent);
        TextView label = text(b, name, 2, t + 51, w - 4, 26, 20, bold, p.ink, Gravity.CENTER);
        if (n == 5) { appsIcon = i; appsText = label; }
        return i;
    }

    /** One of the four buttons the driver can point at any app: hold it to change. */
    private void appButton(ViewGroup in, int n, int slot, String name, int icon) {
        String chosen = Store.prefs(this).getString("button " + slot, null), label = name;
        Drawable own = null;
        if (chosen != null && chosen.equals(Apps.button(this, slot))) {
            try {
                android.content.pm.ActivityInfo a = getPackageManager().getActivityInfo(ComponentName.unflattenFromString(chosen), 0);
                label = a.loadLabel(getPackageManager()).toString();
                own = a.loadIcon(getPackageManager());
            } catch (PackageManager.NameNotFoundException e) { /* Removed since: the usual app takes over. */ }
        }
        ImageView i = shortcut(in, n, label, icon, () -> openButton(slot, name));
        if (own != null) { i.setImageTintList(null); i.setImageDrawable(own); }
        ((View) i.getParent()).setOnLongClickListener(v -> { chooseButton(slot, name); return true; });
    }

    private void openButton(int slot, String name) {
        String id = Apps.button(this, slot);
        if (id != null && Apps.pkg(id).equals(Apps.FUEL)) { openFuel(null); return; }
        if (id != null && go(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName.unflattenFromString(id)))) return;
        if (slot == Apps.BLUETOOTH && go(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return;
        chooseButton(slot, name);
    }

    private void chooseButton(int slot, String name) {
        openPicker("App for " + name, a -> {
            Store.prefs(this).edit().putString("button " + slot, a.id).apply();
            rebuild();
            say("Hold the button to change it");
        });
    }

    // ---- What it shows ----
    private static String figure(double v, int decimals) { return String.format(Locale.ROOT, "%." + decimals + "f", v); }

    private void showCar() {
        if (root == null || speedText == null) return;
        Logic.Trip t = DriveService.trip;
        int limit = speedLimit();
        double v = Logic.dist(DriveService.kmh);
        boolean over = limit > 0 && v > limit;
        set(speedText, v < 0 ? "--" : String.valueOf(Math.round(v)));
        speedText.setTextColor(over ? p.over : p.ink); // Red over the limit (Johal's spec).
        set(speedSub, v < 0 ? "no GPS" : Logic.speedUnit());
        speedShare = v < 0 ? 0 : (float) Math.min(1, v / 180.0);
        if (speedBar != null) speedBar.invalidate();
        // Clock + date (top-left).
        java.time.ZonedDateTime now = java.time.Instant.ofEpochMilli(Store.now()).atZone(java.time.ZoneId.systemDefault());
        set(clockText, Store.clockSet(this) ? now.format(java.time.format.DateTimeFormatter.ofPattern(Logic.h24 ? "HH:mm" : "h:mm a", Locale.ENGLISH)) : "--:--");
        set(dateText, Store.clockSet(this) ? now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)) : "");
        // Trip tile: this trip / time / Avg. speed / fuel used / last 7 days.
        long mins = t.minutes();
        double kmpl = fuelLog ? fuel.kmpl() : 0;
        set(tripVal[0], figure(Logic.dist(t.km), 1) + " " + Logic.distUnit());
        set(tripVal[1], mins + " min");
        set(tripVal[2], mins > 0 && t.km > 0 ? Math.round(Logic.dist(t.km) / (mins / 60.0)) + " " + Logic.speedUnit() : "--");
        long midnight = now.toLocalDate().atStartOfDay(now.getZone()).toInstant().toEpochMilli();
        set(tripVal[3], Math.round(Logic.dist(DriveService.log(this).since(midnight - 6 * 86400000L))) + " " + Logic.distUnit());
    }

    private void stats(String... s) {
        for (int i = 0; i < 3; i++) {
            if (!TextUtils.equals(stat[i].getText(), s[i * 2])) {
                stat[i].setText(s[i * 2]);
                stat[i].setTextSize(TypedValue.COMPLEX_UNIT_PX, px(s[i * 2].length() > 8 ? 28 : 36)); // Large amounts of money.
            }
            set(statText[i], s[i * 2 + 1]);
        }
    }

    private void row(int n, String title, String sub, int icon, boolean warn) {
        if (!TextUtils.equals(rowTitle[n].getText(), title)) {
            rowTitle[n].setText(title);
            rowIcon[n].setImageResource(icon);
            ((View) rowTitle[n].getParent()).setContentDescription(title + ", " + sub);
        }
        set(rowText[n], sub);
        rowText[n].setTextColor(warn ? p.warn : p.soft);
    }

    private void tapRow(int n) {
        boolean drive = DriveService.trip.mode == Logic.Trip.DRIVE;
        if (drive || n == 1 && !fuelLog) { nearby(drive && n == 1 ? "parking" : "fuel station"); return; }
        if (n == 1) { openFuel("reminders"); return; }
        if (Store.prefs(this).getLong("parked", 0) != 0) Store.prefs(this).edit().remove("parked").apply();
        else if (DriveService.trip.mode == Logic.Trip.PARKED || !fuelLog) Store.prefs(this).edit().putLong("parked", Store.now()).apply();
        else { openFuel("refuel"); return; }
        showCar();
    }

    private int drawable(String icon) { return getResources().getIdentifier("ic_" + icon, "drawable", getPackageName()); }

    private void showWeather() {
        if (root == null || wxTitle == null) return;
        Weather w = weather;
        long age = w == null ? Long.MAX_VALUE : Math.max(0, Store.now() - w.at);
        if (w == null || age > 2 * 3600000L || !Store.clockSet(this)) w = null;
        boolean alert = w != null && w.sky.alert != null && age < 3600000L;
        set(wxTitle, w == null ? "Weather" : alert ? w.sky.alert : Logic.deg(w.temp) + Logic.degUnit());
        set(wxText, w == null ? (fetching ? "Loading" : "No internet") : w.sky.text);
        wxIcon.setImageResource(drawable(w == null ? "offline" : w.sky.icon));
        tint(wxIcon, p.accent);
    }

    private void showMedia() {
        if (root == null) return;
        MediaController m = media.allowed ? media.current() : null;
        boolean on = m != null ? Media.playing(m) : !media.allowed && getSystemService(AudioManager.class).isMusicActive();
        if (!media.allowed) {
            set(song, "Show song names");
            set(songState, "Tap to allow");
        } else if (m == null) {
            set(song, "Nothing playing");
            set(songState, media.lastApp().isEmpty() ? "Play music in any app" : "Play opens " + Apps.name(this, media.lastApp()));
        } else {
            String title = Media.title(m), app = Apps.name(this, m.getPackageName());
            set(song, title == null ? app : title);
            android.media.MediaMetadata d = m.getMetadata();
            CharSequence artist = d == null ? null : d.getText(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            set(songState, artist != null && artist.length() > 0 ? artist.toString() : (muted ? "Muted in " : on ? "Playing in " : "Paused in ") + app);
            Bitmap art = d == null ? null : d.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (art == null && d != null) art = d.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
            if (songArt != null) {
                if (art != null) { songArt.setImageTintList(null); songArt.setImageBitmap(art); }
                else { songArt.setImageResource(R.drawable.ic_music); tint(songArt, p.accent); }
            }
            long dur = d == null ? 0 : d.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
            PlaybackState ps = m.getPlaybackState();
            long pos = ps == null ? 0 : Math.max(0, ps.getPosition());
            // Topway Bluetooth session can report position/duration swapped
            // (Johal's photo: "3:25 / 0:03", bar full). A real position can
            // never exceed the duration, so swap them back when it does.
            if (dur > 0 && pos > dur) { long tmp = pos; pos = dur; dur = tmp; }
            songShare = dur > 0 ? (float) Math.max(0, Math.min(1, pos / (double) dur)) : 0;
            if (songTime != null) set(songTime, dur > 0 ? Logic.timer(pos) + "  /  " + Logic.timer(dur) : "");
            if (songBar != null) songBar.invalidate();
        }
        play.setImageResource(on && !muted ? R.drawable.ic_pause : R.drawable.ic_play);
        // v2: prev/next stay bright whenever a session exists; media-key fallbacks can
        // skip even when the session does not advertise skip actions.
        tint(prev, !media.allowed || m != null ? p.accent : p.line);
        tint(next, !media.allowed || m != null ? p.accent : p.line);
    }

    private void showMute() {
        if (root == null || muteTile == null) return;
        int ink = muted ? Color.WHITE : p.ink;
        GradientDrawable mg = (GradientDrawable) muteTile.getBackground();
        if (muted) mg.setColor(p.alert);
        else if (p.gradA != 0) mg.setColor(0x45000000);
        else mg.setColor(p.panel);
        muteText.setTextColor(ink);
        set(muteText, muted ? "Unmute" : "Mute");
        ((View) muteText.getParent()).setContentDescription(muted ? "Unmute" : "Mute");
        muteIcon.setImageResource(muted ? R.drawable.ic_muted : R.drawable.ic_sound);
        tint(muteIcon, ink);
    }

    // ---- Android Auto, with the separate app Open Headunit or another one the display has ----
    private void showAuto() {
        boolean ours = Auto.app(this).equals(Auto.APP);
        if (visible && Install.message != null) { Toast.makeText(this, Install.message, Toast.LENGTH_LONG).show(); Install.message = null; }
        if (visible && Install.question != null) {
            // Not while Android installs it, because a second yes would break that. An older question must close first, or Android shows that one again.
            if (!Install.running(this, Install.asksFor) && go(Install.question.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))) Install.asked = SystemClock.elapsedRealtime();
            Install.question = null;
        } else if (visible && Auto.waiting && Auto.on(this) && ours) { Auto.waiting = false; go(Auto.screen()); }
        if (autoValue != null && Auto.NAME.equals(sheetName)) set(autoValue, autoValue());
        if (updateValue != null && "Settings".equals(sheetName)) set(updateValue, updateValue());
        if (autoText != null) set(autoText, ours && Install.percent(Auto.APP) >= 0 ? "Loading " + Install.percent + "%" : Auto.open(this) == null ? Install.running(this, Auto.APP) ? "Installing" : "Tap to set up" : ours && Auto.live ? "Phone connected" : "Tap to open");
    }

    private void tapAuto() {
        Intent i = Auto.open(this);
        if (Auto.live && Auto.app(this).equals(Auto.APP) && go(Auto.screen()) || i != null && go(i)) { if (muted) say("The sound is still muted"); } else openAuto();
    }

    private String autoValue() {
        return Install.percent(Auto.APP) >= 0 ? Install.percent + "%" : !Apps.installed(this, Auto.APP) ? Install.running(this, Auto.APP) ? "Installing" : "Install" : Auto.app(this).equals(Auto.APP) ? "Open" : "Use this";
    }

    private String updateValue() {
        int n = Install.percent(getPackageName());
        return n == 0 ? "Checking" : n > 0 ? n + "%" : Install.running(this, getPackageName()) ? "Installing" : Install.newest ? "Up to date" : "Update";
    }

    private void openAuto() {
        FrameLayout s = openSheet(Auto.NAME);
        boolean ours = Auto.app(this).equals(Auto.APP);
        settingY = 98;
        autoValue = setting(s, "Open Headunit", "Free app by Andr\u00e9 Rinas, 23 MB from GitHub", autoValue(), () -> {
            if (Install.percent(Auto.APP) >= 0) return;
            if (!Apps.installed(this, Auto.APP)) { useForAuto(Auto.APP); Install.start(this, Auto.APP); }
            else if (ours) tapAuto();
            else useForAuto(Auto.APP);
        });
        setting(s, "Use another app", "If this display has one, such as ZLink or AutoKit", ours ? "Choose" : Auto.name(this), () -> openPicker("Choose an app", a -> useForAuto(Apps.pkg(a.id).equals(Auto.APP) ? Auto.APP : a.id)));
        setting(s, "Button next to Map", "Hold it to come back to this page", Auto.on(this) ? "On" : "Off", () -> autoButton(!Auto.on(this)));
        setting(s, "How to connect", "See " + Auto.HELP, "Open", () -> { if (!go(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://" + Auto.HELP)))) say("On your phone, open " + Auto.HELP); });
    }

    private void useForAuto(String app) {
        Store.prefs(this).edit().putString("auto app", app).apply();
        autoButton(true);
    }

    private void autoButton(boolean on) {
        Store.prefs(this).edit().putBoolean("auto", on).apply();
        build();
        fitTag();
        openAuto();
    }

    // ---- Music and sound ----
    private void openPlayer() {
        if (!media.allowed) {
            allowSongs();
            return;
        }
        MediaController m = media.current();
        openApp(m == null ? media.lastApp() : m.getPackageName());
    }

    private void openApp(String pkg) {
        if (pkg.equals(Auto.APP) && Auto.live && go(Auto.screen())) return;
        if (pkg.isEmpty()) { openButton(Apps.MUSIC, "Music"); return; }
        if (pkg.equals("com.android.bluetooth")) { openButton(Apps.BLUETOOTH, "Bluetooth"); return; }
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null || !go(i)) openButton(Apps.MUSIC, "Music");
    }

    private void allowSongs() {
        if (!go(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) say("This display's settings have no page for notification access");
    }

    private void key(int code) {
        boolean sent = media.press(code);
        if (sent || code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return;
        // Nothing was playing. If the last player does not wake up by itself, open it.
        main.postDelayed(() -> {
            if (visible && !Media.playing(media.current()) && !getSystemService(AudioManager.class).isMusicActive()) openApp(media.lastApp());
        }, 2500);
    }

    /**
     * Mute holds audio focus: players pause, then resume when it is released. Many car displays refuse volume changes
     * from added apps, so this works where a volume mute would not. The volume is muted too, where that is allowed.
     */
    private final AudioManager.OnAudioFocusChangeListener focus = change -> {
        // Something else was started on purpose, so we are no longer muting. Short prompts give focus back by themselves.
        if (change == AudioManager.AUDIOFOCUS_LOSS) muted(false);
    };

    private void mute() {
        AudioManager am = getSystemService(AudioManager.class);
        if (muted) { am.abandonAudioFocus(focus); muted(false); return; }
        muted(am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
    }

    private void volume(boolean on) {
        try {
            getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC, on ? AudioManager.ADJUST_UNMUTE : AudioManager.ADJUST_MUTE, 0);
        } catch (RuntimeException e) { /* Not allowed here: pausing the player is enough. */ }
    }

    private void muted(boolean on) {
        muted = on;
        volume(!on);
        Store.prefs(this).edit().putBoolean("muted", on).apply();
        showMute();
        showMedia();
    }

    // ---- Opening things ----
    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private void openMaps() {
        String m = Apps.maps(this);
        Intent i = m != null ? getPackageManager().getLaunchIntentForPackage(m) : Apps.installed(this, Auto.APP) ? null : new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("geo:0,0"));
        if (i == null || !go(i)) say("Install a maps app first, such as Google Maps");
    }

    private boolean go(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | (Intent.ACTION_MAIN.equals(i.getAction()) ? Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED : 0)));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void openFuel(String page) {
        fuelRead = 0; // Something may have been added, so ask again on the way back.
        Intent i = new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(Apps.FUEL, "app.fuellog.MainActivity")).putExtra("dark", !p.light);
        if (page != null) i.putExtra("open", page);
        if (!go(i)) say("Fuel log isn't installed");
    }

    private void nearby(String what) { map(Apps.search(this, what), what); }

    /** If the chosen app can't show places, any other maps app may, but not Open Headunit, which would only open itself. */
    private void map(Intent i, String to) {
        boolean ohu = Apps.installed(this, Auto.APP);
        String other = ohu ? Apps.anyMap(this) : null;
        boolean none = ohu && other == null;
        if (none && Apps.maps(this) == null || (Auto.APP.equals(i.getPackage()) || !go(i)) && (none || !go(Apps.place(to).setPackage(other)))) say("Install a maps app first, such as Google Maps");
    }

    /** Work and Home: directions to a place saved here, or to the one saved in the maps app. Hold to change. */
    private void place(ViewGroup in, String name, int x, int y, int w, int h) {
        FrameLayout b = button(in, name, x, y, w, h, () -> {
            String to = Store.prefs(this).getString("place " + name, null);
            if (to == null) choosePlace(name);
            else map(Apps.directions(this, to), to);
        });
        b.setOnLongClickListener(v -> { choosePlace(name); return true; });
        text(b, name, 0, 0, w, h, 30, bold, p.ink, Gravity.CENTER);
    }

    private void choosePlace(String name) {
        FrameLayout s = openSheet("Where is " + name.toLowerCase(Locale.ROOT) + "?");
        choice(s, 98, "The car is there now", "Save this place", R.drawable.ic_pin, () -> {
            Location l = null;
            try { l = getSystemService(LocationManager.class).getLastKnownLocation(LocationManager.GPS_PROVIDER); } catch (RuntimeException e) { /* Handled below. */ }
            if (l == null || SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() > 60_000_000_000L) say(located() ? "No GPS signal here. Try again outside" : "Allow location in Settings first");
            else savePlace(name, String.format(Locale.ROOT, "%.6f,%.6f", l.getLatitude(), l.getLongitude()));
        });
        choice(s, 240, "Use my maps app", "Searches for the place you saved there as " + name, R.drawable.ic_maps, () -> savePlace(name, name));
    }

    private void choice(FrameLayout in, int y, String title, String sub, int icon, Runnable tap) {
        int w = grid.at[Logic.SHEET][2];
        FrameLayout b = button(in, title, 0, y, w, 140, tap);
        text(b, title, 32, 32, w - 180, 42, 34, bold, p.ink, Gravity.START);
        text(b, sub, 32, 76, w - 180, 30, 24, medium, p.soft, Gravity.START);
        icon(b, icon, w - 100, 38, 64, p.accent);
        line(in, 0, y + 140, w, 2);
    }

    private void savePlace(String name, String to) {
        Store.prefs(this).edit().putString("place " + name, to).apply();
        closeSheet();
        say(name + " saved. Hold the button to change it");
    }

    // ---- Sheets over the larger side of the screen ----
    private FrameLayout openSheet(String name) {
        boolean again = name.equals(sheetName);
        if (sheet != null) { root.removeView(sheet); sheet = null; }
        sheetName = name;
        int w = grid.at[Logic.SHEET][2];
        sheet = panel(Logic.SHEET);
        // Sheets sit OVER the home screen, so unlike home panels they must
        // be opaque — the translucent NaviBar panel overlay made Settings
        // unreadable (Johal's photo, 29 Dec 2026).
        // NaviBar blue (Johal, 29 Dec 2026): sheet = the same gradient
        // with the same translucent black as the home cards over it, so
        // its black matches the cards exactly, but opaque underneath so
        // the home screen never shows through.
        if (p.gradA != 0) {
            GradientDrawable under = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {p.gradA, p.gradB});
            under.setCornerRadius(px(14));
            GradientDrawable over = new GradientDrawable();
            over.setColor(0x45000000);
            over.setCornerRadius(px(14));
            sheet.setBackground(new LayerDrawable(new Drawable[] {under, over}));
        } else {
            GradientDrawable sb = new GradientDrawable();
            sb.setColor(p.panel);
            sb.setCornerRadius(px(14));
            sheet.setBackground(sb);
        }
        sheet.setClickable(true);
        text(sheet, name, 32, 12, name.equals("All apps") ? 290 : w - 150, 72, 52, figures, p.ink, Gravity.START);
        icon(button(sheet, "Close", w - 100, 0, 100, 96, this::closeSheet), R.drawable.ic_close, 29, 27, 42, p.accent);
        line(sheet, w - 102, 0, 2, 96);
        line(sheet, 0, 96, w, 2);
        // No open animation: on Johal's display the alpha/translation
        // animation ghosted and flickered over the gradient home screen
        // (video, 29 Dec 2026). Sheets appear instantly instead.
        appsText.setText("Close");
        appsIcon.setImageResource(R.drawable.ic_close);
        return sheet;
    }

    private void closeSheet() {
        if (sheet == null) return;
        FrameLayout s = sheet;
        Store.prefs(this).edit().putBoolean("set up", true).apply(); // Settings is the first page until then, so it has been seen.
        sheet = null;
        sheetName = null;
        if (s.getParent() != null) ((ViewGroup) s.getParent()).removeView(s); // Instant, like opening.
        appsText.setText("Apps");
        appsIcon.setImageResource(R.drawable.ic_apps);
    }

    private void openWeather() {
        if (weather == null || Store.now() - weather.at > 2 * 3600000L) {
            nextWeather = 0;
            say(place() == null ? "Allow location in Settings to see the weather here" : "Needs internet. Trying again");
            return;
        }
        FrameLayout s = openSheet("Next few hours");
        int n = weather.hours.length, all = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3], top = 98 + (h - 98 - 420) / 2;
        for (int i = 0; i < n; i++) {
            int w = all / n, x = i * w;
            if (i > 0) line(s, x, 98, 2, h - 158);
            text(s, weather.hours[i][0], x, top, w, 34, 26, medium, p.soft, Gravity.CENTER);
            icon(s, drawable(weather.hours[i][1]), x + (w - 72) / 2, top + 80, 72, p.accent);
            text(s, weather.hours[i][2], x, top + 200, w, 60, 54, figures, p.ink, Gravity.CENTER);
            text(s, weather.hours[i][3], x + 4, top + 280, w - 8, 30, 21, medium, p.soft, Gravity.CENTER);
        }
        line(s, 0, h - 60, all, 2);
        text(s, "Weather and air quality from Open-Meteo.com", 32, h - 48, all - 64, 36, 20, medium, p.soft, Gravity.START);
    }

    /** Option box from holding the gauge while moving: Speed or RPM. */
    private void openGaugeChoice() {
        FrameLayout s = openSheet("Gauge");
        boolean rpmMode = Store.prefs(this).getBoolean("gauge rpm", false);
        settingY = 98;
        setting(s, "Speed", "GPS speed in " + Logic.speedUnit(), rpmMode ? "" : "✓", () -> {
            Store.prefs(this).edit().putBoolean("gauge rpm", false).apply();
            closeSheet();
            showCar();
        });
        setting(s, "RPM", "Engine revs from the OBD2 dongle", rpmMode ? "✓" : "", () -> {
            Store.prefs(this).edit().putBoolean("gauge rpm", true).apply();
            closeSheet();
            showCar();
        });
    }

    /** Asks for BLUETOOTH_CONNECT (Android 12+) if RPM needs it. True if already allowed. */
    private boolean bluetoothOk() {
        if (Rpm.get(this).hasPermission()) return true;
        requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, BLUETOOTH);
        return false;
    }

    /** Cycles through paired Bluetooth devices (plus none) as the RPM dongle. */
    private void cycleRpmDevice() {
        if (!bluetoothOk()) { say("Allow Bluetooth so Luna Drive can see the dongle"); return; }
        Rpm rpm = Rpm.get(this);
        java.util.List<android.bluetooth.BluetoothDevice> bonded = rpm.bonded();
        String cur = rpm.address();
        String next = "";
        boolean past = cur.isEmpty();
        for (android.bluetooth.BluetoothDevice d : bonded) {
            if (past) { next = d.getAddress(); break; }
            if (cur.equals(d.getAddress())) past = true;
        }
        Store.prefs(this).edit().putString("rpm device", next).apply();
        Diag.log("RPM dongle chosen: " + (next.isEmpty() ? "none" : next));
        rpm.restart();
        openSettings();
    }

    /** Hidden diagnostics: no pop-ups, just this screen to screenshot. */
    private void openDiag() {
        FrameLayout s = openSheet("Music diagnostics");
        int w = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3];
        ScrollView scroll = new ScrollView(this);
        TextView t = new TextView(this);
        t.setText("Version " + Install.version(this) + "\nRPM: " + Rpm.get(this).status()
                + " value=" + Rpm.get(this).value()
                + "\nGPS: provider=" + DriveService.lastProvider
                + " accuracy=" + (DriveService.lastAccuracy < 0 ? "unknown" : Math.round(DriveService.lastAccuracy) + "m")
                + " speed=" + (DriveService.kmh < 0 ? "--" : Math.round(DriveService.kmh) + " km/h")
                + "\n\n" + Diag.text());
        t.setTextSize(19);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextColor(p.ink);
        t.setPadding(px(32), px(16), px(32), px(32));
        scroll.addView(t);
        put(s, scroll, 0, 98, w, h - 98);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---- Settings, which is also the first thing a new user sees ----
    private int settingY;

    private void togglePref(String k) {
        Store.prefs(this).edit().putBoolean(k, !Welcome.pref(this, k)).apply();
    }

    private void openSettings() {
        ScrollView old = sheet == null || !"Settings".equals(sheetName) ? null : sheet.findViewWithTag("list");
        int at = old == null ? 0 : old.getScrollY();
        FrameLayout s = openSheet("Settings"), list = new FrameLayout(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setTag("list");
        scroll.addView(list);
        settingY = 0;
        android.content.pm.ResolveInfo home = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        boolean isHome = home != null && home.activityInfo.packageName.equals(getPackageName());
        setting(list, "Location", "For speed, distance and local weather", located() ? "On" : "Allow", () -> {
            asked = SystemClock.elapsedRealtime();
            if (!located()) requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
        });
        setting(list, "Song names", "Needs notification access. No notification is read", media.allowed ? "On" : "Allow", this::allowSongs);
        setting(list, "Home screen", "Open Luna Drive when the display starts", isHome ? "On" : "Choose", () -> { if (!go(new Intent(Settings.ACTION_HOME_SETTINGS)) && !go(new Intent(Settings.ACTION_SETTINGS))) say("Press the home button and choose Luna Drive"); });
        setting(list, Auto.NAME, "Maps, music and calls from an Android phone", Auto.on(this) ? "On" : "Set up", this::openAuto);
        int shape = Store.prefs(this).getInt("car shape", 0);
        if (shape >= CarArt.SHAPE.length) shape = 0; // Corrupted pref must not crash Settings.
        int colourPref = Math.max(0, Math.min(CarArt.COLOUR.length - 1, Store.prefs(this).getInt("car colour", 1)));
        final int shapeShown = shape;
        setting(list, "Your car", "Shape and colour, or your own picture", shapeShown < 0 ? "Your picture" : CarArt.COLOUR[colourPref] + " " + CarArt.SHAPE[shapeShown].toLowerCase(Locale.ROOT).replace("suv", "SUV"), this::openCar);
        setting(list, "Units", "Fuel log itself always uses km, litres and kg", Logic.UNITS[Logic.units], () -> {
            Logic.units = (Logic.units + 1) % Logic.UNITS.length;
            Store.prefs(this).edit().putInt("units", Logic.units).putBoolean("units chosen", true).remove("limit").remove("overspeed").apply();
            weather = Weather.saved(this);
            rebuild();
        });
        int limit = speedLimit();
        boolean limitKnown = false;
        for (int v : LIMITS) if (v == limit) limitKnown = true;
        if (!limitKnown) limit = 100; // Corrupted pref: fall back to the default.
        final int limitShown = limit;
        setting(list, "Speed warning", "Speed turns red and beeps above this", limitShown == 0 ? "Off" : limitShown + " " + Logic.speedUnit(), () -> {
            int i = 0;
            while (i < LIMITS.length - 1 && LIMITS[i] != limitShown) i++;
            int next = LIMITS[(i + 1) % LIMITS.length];
            Store.prefs(this).edit().putInt("limit", next).putInt("overspeed", next).apply();
            openSettings();
        });
        int theme = Math.max(0, Math.min(Palette.THEMES.length - 1, Store.prefs(this).getInt("theme", 1)));
        setting(list, "Appearance", "Classic, or blue to match the factory bar", Palette.THEMES[theme], () -> {
            Store.prefs(this).edit().putInt("theme", (theme + 1) % Palette.THEMES.length).apply();
            rebuild(); // Keeps Settings open so the change is visible at once.
        });
        String maps = Apps.maps(this);
        setting(list, "Maps app", "Used by Map, Work, Home and nearby places", maps == null ? "Choose" : Apps.name(this, maps), () -> openPicker("Maps app", a -> {
            Store.prefs(this).edit().putString("maps", Apps.pkg(a.id)).apply();
            build();
            fitTag();
            openSettings();
        }));
        setting(list, "Welcome voice", "Plays when the screen turns on", new String[] {"Off", "Spoken", "Your recording"}[Welcome.choice(this)], this::openVoice);
        setting(list, "Welcome interval", "Screen must be off at least this long", Welcome.intervalLabel(this), () -> {
            int cur = Welcome.intervalMinutes(this), i = 0;
            while (i < Welcome.INTERVALS.length - 1 && Welcome.INTERVALS[i] != cur) i++;
            Store.prefs(this).edit().putInt("welcome interval", Welcome.INTERVALS[(i + 1) % Welcome.INTERVALS.length]).apply();
            openSettings();
        });
        setting(list, "Welcome animation", "Badge, SWIFT, your car slides in", Welcome.pref(this, "welcome anim") ? "On" : "Off", () -> { togglePref("welcome anim"); openSettings(); });
        setting(list, "Welcome chime", "Plays alone, before the music", Welcome.pref(this, "welcome chime") ? "On" : "Off", () -> { togglePref("welcome chime"); openSettings(); });
        setting(list, "Welcome music", "Background music under the voice", Welcome.pref(this, "welcome music") ? "On" : "Off", () -> { togglePref("welcome music"); openSettings(); });
        setting(list, "Preview welcome", "Animation and voice (chime/music if on)", "Play", () -> { closeSheet(); showWelcomeAnim(); Welcome.play(getApplicationContext(), () -> say("Welcome sound could not play")); });
        updateValue = setting(list, "Update Luna Drive", "Version " + Install.version(this) + ". Gets the newest from GitHub", updateValue(), () -> Install.start(this, getPackageName()));
        Rpm rpm = Rpm.get(this);
        setting(list, "Engine RPM", "From an ELM327 OBD2 Bluetooth dongle. " + rpm.status(), rpm.enabled() ? "On" : "Off", () -> {
            if (!bluetoothOk()) { say("Allow Bluetooth so Luna Drive can reach the dongle"); return; }
            Store.prefs(this).edit().putBoolean("rpm on", !rpm.enabled()).apply();
            rpm.restart();
            openSettings();
        });
        setting(list, "RPM dongle", "Pair it in Bluetooth settings first, then tap to choose", rpm.deviceName(), this::cycleRpmDevice);
        setting(list, "Music diagnostics", "What the music buttons tried. For a screenshot", "Open", this::openDiag);
        setting(list, "About and privacy", "What leaves this display, and credits", "Open", this::openAbout);
        list.setMinimumHeight(px(settingY));
        put(s, scroll, 0, 98, grid.at[Logic.SHEET][2], grid.at[Logic.SHEET][3] - 98);
        if (at > 0) scroll.post(() -> scroll.scrollTo(0, at));
    }

    private void fitTag() { root.setTag((frame.getWidth() - frame.getPaddingLeft() - frame.getPaddingRight()) + "x" + (frame.getHeight() - frame.getPaddingTop() - frame.getPaddingBottom())); }

    /** Returns the word on the right. */
    private TextView setting(FrameLayout in, String title, String sub, String value, Runnable tap) {
        int w = grid.at[Logic.SHEET][2], y = settingY;
        FrameLayout b = button(in, title + ", " + value, 0, y, w, 104, tap);
        text(b, title, 32, 18, w - 370, 36, 30, bold, p.ink, Gravity.START);
        text(b, sub, 32, 56, w - 370, 28, 21, medium, p.soft, Gravity.START);
        TextView v = text(b, value, w - 332, 0, 300, 104, 26, bold, value.equals("On") ? p.soft : p.accent, Gravity.END);
        line(in, 0, y + 104, w, 2);
        settingY += 106;
        return v;
    }

    private void saveCar(int shape, int colour) {
        Store.prefs(this).edit().putInt("car shape", shape).putInt("car colour", colour).apply();
        build();
        fitTag();
        openCar();
    }

    private void openCar() {
        int w = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3], shape = Math.min(CarArt.SHAPE.length - 1, Store.prefs(this).getInt("car shape", 0)), colour = Math.max(0, Math.min(CarArt.COLOUR.length - 1, Store.prefs(this).getInt("car colour", 1))), third = w / 3;
        boolean own = shape < 0;
        FrameLayout s = openSheet("Your car");
        for (int i = 0; i < 3; i++) {
            int n = i;
            CarArt art = new CarArt(i, colour, null);
            FrameLayout b = button(s, CarArt.SHAPE[i], i * third, 98, third, 212, () -> saveCar(n, colour));
            float k = grid.scale;
            put(b, new View(this) {
                @Override protected void onDraw(android.graphics.Canvas c) { c.scale(k, k); art.draw(c, 0, 0, 255); }
            }, (third - 236) / 2, 24, 236, 124);
            text(b, CarArt.SHAPE[i], 0, 160, third, 34, 26, bold, n == shape ? p.ink : p.soft, Gravity.CENTER);
            if (n == shape) mark(s, i * third + third / 2 - 40, 302, 80);
        }
        line(s, 0, 310, w, 2);
        int step = (w - 40) / 8;
        for (int i = 0; i < 8; i++) {
            int n = i;
            FrameLayout b = button(s, CarArt.COLOUR[i], 20 + i * step, 312, step, 152, () -> saveCar(Math.max(0, shape), n));
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(CarArt.PAINT[i]);
            g.setStroke(px(2), p.line);
            View dot = new View(this);
            dot.setBackground(g);
            put(b, dot, (step - 60) / 2, 28, 60, 60);
            text(b, CarArt.COLOUR[i], 0, 100, step, 30, 21, bold, !own && n == colour ? p.ink : p.soft, Gravity.CENTER);
            if (!own && n == colour) mark(s, 20 + i * step + step / 2 - 30, 456, 60);
        }
        line(s, 0, 464, w, 2);
        FrameLayout b = button(s, "Use your own picture", 0, 466, w, Math.min(162, h - 466), () -> pick(PICTURE, "image/*"));
        text(b, "Use your own picture", 32, 40, w - 180, 40, 32, bold, p.ink, Gravity.START);
        text(b, own ? "In use now. Tap to change it" : "A picture with a clear background looks best", 32, 84, w - 180, 30, 23, medium, p.soft, Gravity.START);
        icon(b, R.drawable.ic_plus, w - 96, 49, 60, p.accent);
    }

    private void mark(ViewGroup in, int x, int y, int w) {
        View v = new View(this);
        v.setBackgroundColor(p.accent);
        put(in, v, x, y, w, 6);
    }

    private void openVoice() {
        FrameLayout s = openSheet("Welcome voice");
        choice(s, 98, "Off", "No welcome sound", R.drawable.ic_muted, () -> voice(Welcome.OFF));
        choice(s, 240, "Spoken by this display", "\u201cWelcome aboard. All systems are ready.\u201d", R.drawable.ic_sound, () -> voice(Welcome.SPOKEN));
        choice(s, 382, "Your own recording", "Choose a short sound file", R.drawable.ic_plus, () -> pick(SOUND, "audio/*"));
    }

    private void voice(int choice) {
        Store.prefs(this).edit().putInt("voice", choice).apply();
        openSettings();
        if (choice != Welcome.OFF && !muted) Welcome.play(getApplicationContext(), () -> say(choice == Welcome.OWN ? "This display can't play that file" : "This display has no voice installed. Use your own recording"));
    }

    private void openAbout() {
        FrameLayout s = openSheet("About and privacy");
        int w = grid.at[Logic.SHEET][2];
        String[] lines = {
            "Luna Drive has no account, no ads and no tracking. Your trips, places and settings stay on this display.",
            "For weather, your position to about 1 km goes to Open-Meteo.com.",
            "Work, Home and nearby places open in your maps app, which then knows where you go.",
            "Only Update and Install contact GitHub, when you tap them.",
            "Notification access is used only to see which song is playing.",
            "Weather and air quality data by Open-Meteo.com, licence CC BY 4.0.",
            "Speed comes from GPS. Trust your car's own speedometer.",
            "Open Headunit, by Andr\u00e9 Rinas (AGPL-3.0), shows Android Auto. Google made or approved neither app.",
        };
        TextView t = text(s, TextUtils.join("\n\n", lines), 32, 120, w - 64, grid.at[Logic.SHEET][3] - 140, 23, medium, p.ink, Gravity.START);
        t.setSingleLine(false);
        t.setGravity(Gravity.TOP | Gravity.START);
    }

    // ---- The driver's own picture and sound, copied into this app so the original can be moved ----
    private void pick(int what, String type) {
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type), what);
        } catch (RuntimeException e) {
            say("This display has no app for choosing files");
        }
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri from = data.getData();
        background.execute(() -> {
            boolean ok = what == PICTURE ? copyPicture(from) : copySound(from);
            main.post(() -> {
                if (root == null) build(); // Android closed the app while the file was being chosen.
                if (!ok) say(what == PICTURE ? "Couldn't open that picture" : "Couldn't use that file. Choose a sound under 5 MB");
                else if (what == PICTURE) saveCar(-1, Store.prefs(this).getInt("car colour", 1));
                else voice(Welcome.OWN);
            });
        });
    }

    private boolean copyPicture(android.net.Uri from) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(from)) { BitmapFactory.decodeStream(in, null, o); }
            if (o.outWidth <= 0) return false;
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1400) o.inSampleSize *= 2;
            Bitmap b;
            try (InputStream in = getContentResolver().openInputStream(from)) { b = BitmapFactory.decodeStream(in, null, o); }
            if (b == null) return false;
            float k = Math.min(1, 700f / Math.max(b.getWidth(), b.getHeight()));
            b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true);
            File part = new File(getFilesDir(), "part");
            try (OutputStream out = new FileOutputStream(part)) { b.compress(Bitmap.CompressFormat.PNG, 100, out); }
            return part.renameTo(CarArt.file(this));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private boolean copySound(android.net.Uri from) {
        File part = new File(getFilesDir(), "part");
        try (InputStream in = getContentResolver().openInputStream(from); OutputStream out = new FileOutputStream(part)) {
            byte[] b = new byte[16384];
            long all = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                all += n;
                if (all > 5_000_000) return false;
                out.write(b, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return part.renameTo(Welcome.file(this));
    }

    // ---- All apps ----
    private void openApps() {
        showHidden = false;
        FrameLayout s = openSheet("All apps");
        int w = grid.at[Logic.SHEET][2];
        toggle(s, w - 550, () -> showHidden ? "Hide extras" : "Show hidden", () -> { showHidden = !showHidden; loadApps(s); });
        toggle(s, w - 326, () -> "Settings", () -> { Install.newest = false; openSettings(); });
        loadApps(s);
    }

    private void toggle(ViewGroup in, int x, java.util.function.Supplier<String> label, Runnable tap) {
        TextView[] t = new TextView[1];
        FrameLayout b = button(in, label.get(), x, 0, 224, 96, () -> { tap.run(); t[0].setText(label.get()); });
        t[0] = text(b, label.get(), 0, 0, 224, 96, 22, bold, p.accent, Gravity.CENTER);
    }

    /** Asked for each time, so new installs appear by themselves. Hold an app to hide it or bring it back. */
    private void loadApps(FrameLayout s) {
        load(s, showHidden, a -> { closeSheet(); if (!go(a.intent())) say("Couldn't open " + a.name); }, a -> {
            Set<String> hidden = Apps.hidden(this);
            boolean hide = hidden.add(a.id);
            if (!hide) hidden.remove(a.id);
            Store.prefs(this).edit().putStringSet("hidden", hidden).apply();
            say(a.name + (hide ? " hidden. Find it under Show hidden" : " is back"));
            loadApps(s);
        });
    }

    private void openPicker(String title, java.util.function.Consumer<Apps.App> chosen) { load(openSheet(title), true, chosen, null); }

    private void load(FrameLayout s, boolean all, java.util.function.Consumer<Apps.App> tap, java.util.function.Consumer<Apps.App> hold) {
        background.execute(() -> {
            List<Apps.App> list = Apps.list(getApplicationContext(), all);
            main.post(() -> { if (sheet == s) showApps(s, list, tap, hold); });
        });
    }

    private void showApps(FrameLayout s, List<Apps.App> list, java.util.function.Consumer<Apps.App> tap, java.util.function.Consumer<Apps.App> hold) {
        View old = s.findViewWithTag("list");
        if (old != null) s.removeView(old);
        int w = grid.at[Logic.SHEET][2], columns = w / 170, cw = w / columns;
        GridView g = new GridView(this);
        g.setTag("list");
        g.setNumColumns(columns);
        g.setSelector(new ColorDrawable(Color.TRANSPARENT));
        g.setPadding(0, px(6), 0, px(28));
        g.setClipToPadding(false);
        g.setVerticalFadingEdgeEnabled(true);
        g.setFadingEdgeLength(px(56));
        g.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return list.size(); }
            @Override public Object getItem(int n) { return list.get(n); }
            @Override public long getItemId(int n) { return n; }
            @Override public View getView(int n, View v, ViewGroup parent) {
                Apps.App a = list.get(n);
                FrameLayout cell = new FrameLayout(HomeActivity.this);
                cell.setLayoutParams(new GridView.LayoutParams(px(cw), px(152)));
                FrameLayout b = button(cell, a.name, 0, 0, cw, 152, () -> tap.accept(a));
                if (hold != null) b.setOnLongClickListener(x -> { hold.accept(a); return true; });
                ImageView i = icon(b, R.drawable.ic_apps, (cw - 64) / 2, 25, 64, p.accent);
                if (a.own != null) { i.setImageTintList(null); i.setImageDrawable(a.own); } else i.setImageResource(a.icon);
                text(b, a.name, 6, 103, cw - 12, 28, 23, bold, a.hidden ? p.soft : p.ink, Gravity.CENTER);
                if (a.hidden) b.setAlpha(.5f);
                return cell;
            }
        });
        put(s, g, 0, 98, w, grid.at[Logic.SHEET][3] - 98);
    }
}
