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
    private TextView pillSpeed, pillSpeedSub, pillDate, pillDateSub, pillTemp, tlinkSub;
    private final TextView[] tripStat = new TextView[3], tripStatLabel = new TextView[3];
    private View volBar, slashView;
    private android.graphics.Bitmap heroBitmap;
    private android.graphics.RectF heroBox;
    private WelcomeAnim welcomeAnim;
    private int wxTop;
    private View aqiStripe, wxPanel, muteTile;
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
        // System sans only (light figures, medium emphasis): clean
        // premium type, no bundled font files.
        bold = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        medium = Typeface.create("sans-serif", Typeface.NORMAL);
        figures = Typeface.create("sans-serif-light", Typeface.NORMAL);
        // Metric unless Johal himself chose otherwise in Settings: head units
        // often report a US locale, which silently gave mph/mi and Fahrenheit.
        Logic.units = Store.prefs(this).getBoolean("units chosen", false)
                ? Math.max(0, Math.min(Logic.UNITS.length - 1, Store.prefs(this).getInt("units", Logic.METRIC)))
                : Logic.METRIC;
        Logic.h24 = android.text.format.DateFormat.is24HourFormat(this);
        Diag.init(this);
        media = new Media(this, this::showMedia);
        // No RPM until Johal has an OBD2 dongle.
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
            // Top status bar is hidden immersive (Johal, 30 Dec 2026);
            // the vendor NaviBar inset at the bottom is still honoured.
            v.setPadding(i.getSystemWindowInsetLeft(), 0, i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        hideStatusBar();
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

    /** Fullscreen like the reference picture: hide the top Android
        status bar; a swipe from the edge shows it briefly, then it
        hides again. The factory NaviBar is vendor-controlled and is
        left alone (its inset is honoured in onCreate). */
    private void hideStatusBar() {
        try {
            android.view.Window w = getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    c.hide(android.view.WindowInsets.Type.statusBars());
                }
            }
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        } catch (RuntimeException e) { /* Vendor bar stays; layout still fits. */ }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideStatusBar();
    }

    @Override protected void onResume() {
        super.onResume();
        hideStatusBar();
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

    private FrameLayout panel(ViewGroup in, int x, int y, int w, int h) { return panel(in, x, y, w, h, 20); }

    private FrameLayout panel(ViewGroup in, int x, int y, int w, int h, int radius) {
        FrameLayout f = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable();
        // Glass tile like the mockup: faint translucent fill over the one
        // background, thin light border.
        if (p.gradA != 0) { g.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
            g.setColors(new int[] {0xE61E293B, 0xE00F172A}); g.setStroke(px(1), 0x4694B8DC); }
        else g.setColor(p.panel);
        g.setCornerRadius(px(radius));
        f.setBackground(g);
        f.setClipToOutline(true);
        if (radius > 0) f.setElevation(px(6));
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
        welcomeAnim = new WelcomeAnim(this, heroBox, this::hideWelcomeAnim);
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

    /** Luna Drive home v1.1.0 (Johal's exact spec, 30 Dec 2026, from
        the reference picture he sent): left rail with four long-press
        changeable app slots (Bluetooth, Music, YouTube, Phone), All
        apps, Light at the bottom, no clock; "1.3 DDiS" over big
        "SWIFT" top centre, no SPORT/ENGINE; his studio Swift centre;
        right column Tlink widget + Trip widget + Music widget; bottom
        pills Speed / Today / Outside. Designed in 1280x660 units
        above the factory NaviBar, anchored to real dw/dh. */
    private void build() {
        p = new Palette(wantLight(), Store.prefs(this).getInt("theme", 1));
        sheet = null;
        sheetName = null;
        appsText = null;
        appsIcon = null;
        root = new FrameLayout(this);
        root.setTag("");
        root.setBackgroundColor(p.bg);
        frame.setBackgroundColor(p.bg);

        int DW = grid.dw, DH = grid.dh;
        int railW = 96, rightW = Math.max(320, Math.min(392, Math.round(DW * 0.285f)));
        int rightX = DW - 16 - rightW;
        int centreX = railW + 8, centreW = rightX - 16 - centreX;
        int pillsY = DH - 16 - 64;
        int heroW = Math.min(centreW, 780);
        int heroH = Math.round(heroW * 541f / 807f); // Cutout aspect, true proportions.
        int heroAvail = pillsY - 118;
        if (heroH > heroAvail) { heroH = heroAvail; heroW = Math.round(heroH * 807f / 541f); }
        int heroX = centreX + (centreW - heroW) / 2, heroY = 112 + Math.max(0, (heroAvail - heroH) / 2);
        heroBox = new android.graphics.RectF(px(heroX), px(heroY), px(heroX + heroW), px(heroY + heroH));
        if (p.gradA != 0) put(root, new BgView(DW, DH, centreX + centreW / 2, heroY + heroH), 0, 0, DW, DH);
        put(root, new HeroView(), heroX, heroY, heroW, heroH);

        // Top centre: engine over model, letterspaced like the picture.
        text(root, "1 . 3   D D i S", centreX, 16, centreW, 26, 19, bold, p.soft, Gravity.CENTER);
        text(root, "S W I F T", centreX, 42, centreW, 52, 44, bold, p.ink, Gravity.CENTER);

        // Left rail: four changeable app slots, All apps, Light.
        FrameLayout rail = panel(root, 0, 0, railW, DH, 0);
        String[] railNames = {"Bluetooth", "Music", "YouTube", "Phone"};
        int[] railIcons = {R.drawable.ic_bluetooth, R.drawable.ic_music, R.drawable.ic_youtube, R.drawable.ic_phone};
        for (int i = 0; i < 4; i++) railSlot(rail, i, railNames[i], railIcons[i], 28 + i * 104, railW);
        FrameLayout appsBtn = button(rail, "All apps", 0, 28 + 4 * 104, railW, 96,
                () -> { if (sheet != null) closeSheet(); else openApps(); });
        appsIcon = icon(appsBtn, R.drawable.ic_apps, (railW - 40) / 2, 14, 40, p.ink);
        appsText = text(appsBtn, "Apps", 2, 60, railW - 4, 26, 19, bold, p.soft, Gravity.CENTER);
        FrameLayout lightBtn = button(rail, "Light. Change appearance", 0, DH - 96, railW, 96, this::cycleLight);
        icon(lightBtn, R.drawable.ic_sun, (railW - 38) / 2, 16, 38, p.soft);
        text(lightBtn, "Light", 2, 60, railW - 4, 26, 19, bold, p.soft, Gravity.CENTER);

        // Right column: Tlink, Trip, Music.
        int colH = DH - 32, tlinkH = 104, tripH = 176, musicH = colH - tlinkH - tripH - 24;
        FrameLayout tlink = panel(root, rightX, 16, rightW, tlinkH);
        icon(tlink, R.drawable.ic_carplay, 22, 26, 52, p.accent);
        text(tlink, "Tlink", 92, 24, rightW - 116, 40, 34, bold, p.ink, Gravity.START);
        tlinkSub = text(tlink, "Tap to connect CarPlay", 92, 66, rightW - 116, 24, 18, medium, p.soft, Gravity.START);
        button(tlink, "Tlink. Tap to connect CarPlay", 0, 0, rightW, tlinkH, this::openTlink);

        FrameLayout trip = panel(root, rightX, 16 + tlinkH + 12, rightW, tripH);
        icon(trip, R.drawable.ic_maps, 22, 18, 26, p.accent);
        text(trip, "TRIP", 58, 18, rightW - 82, 26, 17, bold, p.soft, Gravity.START);
        // Car Home-style stats: value over label, three across. Which
        // three depends on READY vs DRIVE/PARKED (see showCar).
        int statW = (rightW - 44) / 3;
        for (int i = 0; i < 3; i++) {
            tripStat[i] = text(trip, "—", 22 + i * statW, 60, statW - 6, 48, 36, bold, p.ink, Gravity.START);
            tripStatLabel[i] = text(trip, "", 23 + i * statW, 110, statW - 6, 22, 15, medium, p.soft, Gravity.START);
        }
        button(trip, "Trip. Tap for trip history", 0, 0, rightW, tripH, this::openTripHistory);

        FrameLayout music = panel(root, rightX, 16 + tlinkH + 12 + tripH + 12, rightW, musicH);
        FrameLayout artBg = new FrameLayout(this);
        GradientDrawable ag = new GradientDrawable();
        ag.setColor(p.accent); ag.setCornerRadius(px(14));
        artBg.setBackground(ag);
        put(music, artBg, 22, 20, 58, 58);
        songArt = icon(artBg, R.drawable.ic_music, 11, 11, 36, 0xFFFFFFFF);
        FrameLayout now = button(music, "Open the music app", 0, 0, rightW, 96, this::openPlayer);
        song = text(now, "Nothing playing", 96, 20, rightW - 118, 36, 26, bold, p.ink, Gravity.START);
        songState = text(now, "Play music in any app", 96, 58, rightW - 118, 26, 19, medium, p.soft, Gravity.START);
        now.setOnLongClickListener(v -> { openDiag(); return true; });
        songBar = bar(music, 22, 112, rightW - 44, () -> songShare);
        songTime = text(music, "", 22, 130, rightW - 44, 22, 16, medium, p.soft, Gravity.START);
        int bw = rightW / 3, by = musicH - 150;
        prev = icon(button(music, "Previous song", 0, by, bw, 76, () -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)), R.drawable.ic_prev, (bw - 42) / 2, 17, 42, p.ink);
        play = icon(button(music, "Play or pause", bw, by - 6, bw, 88, () -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)), R.drawable.ic_play, (bw - 54) / 2, 17, 54, p.ink);
        next = icon(button(music, "Next song", 2 * bw, by, rightW - 2 * bw, 76, () -> key(KeyEvent.KEYCODE_MEDIA_NEXT)), R.drawable.ic_next, (bw - 42) / 2, 17, 42, p.ink);
        volBar = volumeBar(music, 22, musicH - 52, rightW - 44);
        fuelVal = fuelSub = fuelAvg = null; fuelBar = null;
        speedText = speedSub = null; speedBar = null;
        for (int i = 0; i < tripVal.length; i++) tripVal[i] = null;
        clockText = dateText = null; wxTitle = wxText = null; wxIcon = null;
        aqi = aqiWord = null; aqiStripe = wxPanel = null;
        muteTile = null; muteText = null; muteIcon = null;
        autoText = null;

        // Bottom pills: Speed (slash segments) / Date / Outside.
        int pillW = Math.min(252, (centreW - 24) / 3);
        int pillsX = centreX + (centreW - (3 * pillW + 24)) / 2;
        FrameLayout sp = panel(root, pillsX, pillsY, pillW, 64, 32);
        icon(sp, R.drawable.ic_car, 18, 8, 26, p.accent);
        pillSpeed = text(sp, "0 " + Logic.speedUnit(), 52, 4, pillW - 64, 30, 25, bold, p.ink, Gravity.START);
        pillSpeedSub = text(sp, "SPEED", pillW - 96, 9, 80, 20, 14, bold, p.soft, Gravity.END);
        slashView = new SlashView();
        put(sp, slashView, 20, 38, pillW - 40, 20);
        FrameLayout dp = panel(root, pillsX + pillW + 12, pillsY, pillW, 64, 32);
        icon(dp, R.drawable.ic_clock, 20, 17, 30, p.accent);
        pillDate = text(dp, "—", 60, 8, pillW - 72, 34, 27, bold, p.ink, Gravity.START);
        pillDateSub = text(dp, "", 61, 42, pillW - 72, 18, 14, bold, p.soft, Gravity.START);
        pillTemp = pill(pillsX + 2 * (pillW + 12), pillsY, pillW, R.drawable.ic_temp, "OUTSIDE");
        button(root, "Outside weather. Tap for the next few hours", pillsX + 2 * (pillW + 12), pillsY, pillW, 64, this::openWeather);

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

    /** Speed monitor: a row of slash segments lighting up in red as
        speed rises (Johal's idea, 30 Dec 2026): NaviBar blue normally,
        red past the warning threshold. Full row at the speed
        warning threshold (default 100 km/h); dim grey when unlit or
        GPS is still searching. */
    private final class SlashView extends View {
        SlashView() { super(HomeActivity.this); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            int n = 14;
            double v = Logic.dist(DriveService.kmh);
            int limit = speedLimit() > 0 ? speedLimit() : 100;
            int lit = v < 0 ? 0 : (int) Math.round(Math.min(1, v / limit) * n);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setStrokeWidth(px(5));
            float step = getWidth() / (float) n;
            for (int i = 0; i < n; i++) {
                paint.setColor(i < lit ? (v > limit ? 0xFFE23642 : 0xFF3E7BFA) : 0xFF39434F); // Blue normally, red overspeed (Johal).
                float x = i * step + step * 0.22f;
                c.drawLine(x, getHeight() - px(2), x + step * 0.42f, px(2), paint);
            }
        }
    }

    /** One bottom pill: red icon, big value, small label. Returns value. */
    private TextView pill(int x, int y, int w, int iconRes, String label) {
        FrameLayout f = panel(root, x, y, w, 64, 32);
        icon(f, iconRes, 20, 17, 30, p.accent);
        TextView v = text(f, "—", 60, 8, w - 72, 34, 27, bold, p.ink, Gravity.START);
        text(f, label, 61, 42, w - 72, 18, 14, bold, p.soft, Gravity.START);
        return v;
    }

    /** Left-rail app slot: tap opens, hold changes the app (persisted). */
    private void railSlot(FrameLayout rail, int slot, String name, int iconRes, int y, int railW) {
        String id = Apps.rail(this, slot);
        String label = name;
        Drawable own = null;
        boolean chosen = Store.prefs(this).getString("rail " + slot, null) != null;
        if (Apps.builtin(id)) { label = Apps.builtinName(id); iconRes = Apps.builtinIcon(id); }
        else if (id != null && chosen) {
            try {
                android.content.pm.ActivityInfo a = getPackageManager().getActivityInfo(ComponentName.unflattenFromString(id), 0);
                label = a.loadLabel(getPackageManager()).toString();
                own = a.loadIcon(getPackageManager());
            } catch (PackageManager.NameNotFoundException e) { /* Usual app takes over. */ }
        }
        FrameLayout b = button(rail, label + ". Hold to change app", 0, y, railW, 96, () -> openRail(slot, name));
        ImageView i = icon(b, iconRes, (railW - 40) / 2, 12, 40, slot == 0 && !chosen ? p.accent : p.ink);
        if (own != null) { i.setImageTintList(null); i.setImageDrawable(own); }
        text(b, label, 0, 58, railW, 26, label.length() > 7 ? 15 : 18, bold, p.soft, Gravity.CENTER);
        b.setOnLongClickListener(v -> { chooseRail(slot, name); return true; });
    }

    private void openRail(int slot, String name) {
        String id = Apps.rail(this, slot);
        if (Apps.EQ.equals(id)) {
            Intent eq = Apps.equalizer(this);
            if (eq != null && go(eq)) return;
            say("No equalizer found on this display");
            return;
        }
        if (Apps.BT.equals(id)) { if (go(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return; }
        if (Apps.TLINK.equals(id)) { openTlink(); return; }
        if (id != null && go(Apps.intent(id))) return;
        if (slot == 0 && go(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return;
        say(name + " isn't installed. Hold the button to choose another app");
    }

    private void chooseRail(int slot, String name) {
        openPicker("App for " + name, a -> {
            Store.prefs(this).edit().putString("rail " + slot, a.id).apply();
            rebuild();
            say("Hold the button to change it");
        });
    }

    private void openTlink() {
        String id = Apps.tlink(this);
        if (id != null && go(Apps.intent(id))) return;
        say("Tlink isn't installed on this display");
    }

    /** Light button: Luna showroom -> Classic dark -> showroom. Dark
        variants only (v1.1.1): the white car's cutout fringe showed
        badly on the old light theme, and the black showroom screen Johal
        chose is a black theme. */
    private void cycleLight() {
        int theme = Store.prefs(this).getInt("theme", 1);
        boolean light = false;
        theme = theme == 1 ? 0 : 1;
        Store.prefs(this).edit().putInt("theme", theme).putBoolean("light manual", light).apply();
        rebuild();
    }

    /** Volume slider for the music widget (touch to set). */
    private View volumeBar(ViewGroup in, int x, int y, int w) {
        View v = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                AudioManager am = getSystemService(AudioManager.class);
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                float f = am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                paint.setColor(0xFF33404F); paint.setStrokeWidth(px(4)); paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                c.drawLine(px(2), px(14), px(w - 2), px(14), paint);
                paint.setColor(p.accent);
                c.drawLine(px(2), px(14), px(2 + (w - 4) * f), px(14), paint);
                c.drawCircle(px(2 + (w - 4) * f), px(14), px(7), paint);
            }
            @Override public boolean onTouchEvent(android.view.MotionEvent e) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN
                        || e.getAction() == android.view.MotionEvent.ACTION_MOVE) {
                    AudioManager am = getSystemService(AudioManager.class);
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    float f = Math.max(0f, Math.min(1f, e.getX() / Math.max(1, getWidth())));
                    try { am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(f * max), 0); }
                    catch (RuntimeException ex) { /* Vendor may refuse; slider still shows state. */ }
                    invalidate();
                    return true;
                }
                return super.onTouchEvent(e);
            }
        };
        v.setContentDescription("Volume");
        return put(in, v, x, y, w, 30);
    }

    /** Trip history sheet: every recorded drive, newest first — the
        lending-the-car check (how long, how many kilometres). */
    private void openTripHistory() {
        FrameLayout s = openSheet("Trip history");
        Logic.Trip t = DriveService.trip;
        double avg = t.minutes() > 0 ? Logic.dist(t.km) / (t.minutes() / 60.0) : 0;
        Logic.DriveHistory.Drive lastDrive = DriveService.history(this).last();
        text(s, "Avg. speed " + Math.round(avg) + " " + Logic.speedUnit()
                + "    ·    Last drive " + (lastDrive == null ? "—"
                        : driveWhen(lastDrive.start) + " · " + figure(Logic.dist(lastDrive.km), 1)
                        + " " + Logic.distUnit() + " · " + duration(lastDrive.minutes())),
                32, 92, grid.at[Logic.SHEET][2] - 64, 30, 22, medium, p.soft, Gravity.START);
        int w = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3];
        java.util.List<Logic.DriveHistory.Drive> drives = DriveService.history(this).all();
        if (drives.isEmpty()) {
            text(s, "No drives recorded yet. They will appear here after a drive.", 32, 140, w - 64, 40, 26, medium, p.soft, Gravity.START);
            return;
        }
        ScrollView scroll = new ScrollView(this);
        FrameLayout list = new FrameLayout(this);
        int y = 0;
        for (int i = drives.size() - 1; i >= 0; i--) {
            Logic.DriveHistory.Drive d = drives.get(i);
            text(list, driveWhen(d.start), 32, y + 16, w - 340, 36, 27, bold, p.ink, Gravity.START);
            text(list, figure(Logic.dist(d.km), 1) + " " + Logic.distUnit() + "  ·  " + duration(d.minutes()),
                    w - 332, y + 16, 300, 36, 27, figures, p.ink, Gravity.END);
            line(list, 32, y + 66, w - 64, 1);
            y += 68;
        }
        list.setMinimumHeight(px(y));
        scroll.addView(list);
        put(s, scroll, 0, 98, w, h - 98);
    }

    private static String duration(long mins) {
        return mins >= 60 ? (mins / 60) + " h " + (mins % 60) + " min" : mins + " min";
    }

    /** "Today 6:42 PM", "Yesterday 6:42 PM", else "28 Dec, 6:42 PM". */
    private String driveWhen(long at) {
        if (!Store.clockSet(this)) return "—";
        java.time.ZonedDateTime then = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault());
        java.time.LocalDate today = java.time.Instant.ofEpochMilli(Store.now()).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        String time = then.format(java.time.format.DateTimeFormatter.ofPattern(Logic.h24 ? "HH:mm" : "h:mm a", Locale.ENGLISH));
        if (then.toLocalDate().equals(today)) return "Today " + time;
        if (then.toLocalDate().equals(today.minusDays(1))) return "Yesterday " + time;
        return then.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)) + ", " + time;
    }

    /** Compact driveWhen for the tile: "Yest 6:42 PM", "Today 6:42 PM". */
    private String driveWhenShort(long at) {
        return driveWhen(at).replace("Yesterday", "Yest");
    }

    /** The hero Swift, feather-masked (shared drawing with the welcome). */
    private final class HeroView extends View {
        HeroView() { super(HomeActivity.this); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            if (heroBitmap == null)
                heroBitmap = BitmapFactory.decodeResource(getResources(), R.drawable.hero_cutout);
            HeroArt.draw(c, heroBitmap, new android.graphics.RectF(0, 0, getWidth(), getHeight()), 1f);
        }
    }

    /** Thin progress line with a dot for the media card. */
    private View bar(ViewGroup in, int x, int y, int w, java.util.function.Supplier<Float> share) {
        View v = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                float f = Math.max(0f, Math.min(1f, share.get()));
                paint.setColor(0xFF33404F); paint.setStrokeWidth(px(4)); paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                c.drawLine(px(2), px(7), px(w - 2), px(7), paint);
                paint.setColor(p.accent);
                c.drawLine(px(2), px(7), px(2 + (w - 4) * f), px(7), paint);
                c.drawCircle(px(2 + (w - 4) * f), px(7), px(6), paint);
            }
        };
        return put(in, v, x, y, w, 14);
    }

    /** Showroom background: near-black gradient, soft spotlight halo behind
        the car, faint floor glow. No ring line, no waves — minimal chrome. */
    private final class BgView extends View {
        private final int dw, dh, cx, floorY;
        BgView(int dw, int dh, int cx, int floorY) { super(HomeActivity.this); this.dw = dw; this.dh = dh; this.cx = cx; this.floorY = floorY; }
        @Override protected void onDraw(android.graphics.Canvas c) {
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new android.graphics.LinearGradient(0, 0, 0, getHeight(),
                    new int[] {0xFF0D1220, 0xFF0A0E16, 0xFF05070C}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            float spotR = px(Math.min(dw * 0.36f, 640));
            paint.setShader(new android.graphics.RadialGradient(px(cx), px(floorY - dh * 0.38f), spotR,
                    new int[] {0x2E8FA3C8, 0x142A3A5C, 0x00000000}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(px(cx), px(floorY - dh * 0.38f), spotR, paint);
            paint.setShader(null);
            float rx = px(Math.min(dw * 0.30f, 560)), ry = px(56), cy = px(floorY + 4);
            paint.setShader(new android.graphics.RadialGradient(px(cx), cy, rx,
                    new int[] {0x338FA3C8, 0x1A8FA3C8, 0x00000000}, new float[] {0f, 0.55f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.save(); c.scale(1f, ry / rx, px(cx), cy); c.drawCircle(px(cx), cy, rx, paint); c.restore();
            paint.setShader(null);
            // Subtle NaviBar corner glows: teal low right, purple low left.
            float gr = px(420);
            paint.setShader(new android.graphics.RadialGradient(getWidth(), getHeight(), gr,
                    new int[] {0x2600C8B4, 0x00000000}, new float[] {0f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(getWidth(), getHeight(), gr, paint);
            paint.setShader(new android.graphics.RadialGradient(0, getHeight(), gr,
                    new int[] {0x224B3A8F, 0x00000000}, new float[] {0f, 1f}, android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(0, getHeight(), gr, paint);
            paint.setShader(null);
        }
    }
    /** Legacy callers (music/Bluetooth fallbacks) map onto rail slots. */
    private void openButton(int slot, String name) {
        openRail(slot == Apps.BLUETOOTH ? 0 : 1, name);
    }

    // ---- What it shows ----
    private static String figure(double v, int decimals) { return String.format(Locale.ROOT, "%." + decimals + "f", v); }

    private void showCar() {
        if (root == null || tripStat[0] == null) return;
        Logic.Trip t = DriveService.trip;
        int limit = speedLimit();
        double v = Logic.dist(DriveService.kmh);
        boolean over = limit > 0 && v > limit;
        boolean clockOk = Store.clockSet(this);
        java.time.ZonedDateTime now = java.time.Instant.ofEpochMilli(Store.now()).atZone(java.time.ZoneId.systemDefault());
        long midnight = now.toLocalDate().atStartOfDay(now.getZone()).toInstant().toEpochMilli();
        double todayKm = clockOk ? DriveService.log(this).since(midnight) : 0;
        double weekKm = clockOk ? DriveService.log(this).since(midnight - 6 * 86400000L) : 0;
        // Trip widget like Car Home: standing/just started shows the
        // totals; driving (and just parked) shows this trip live.
        String unit = " " + Logic.distUnit();
        if (t.mode == Logic.Trip.READY) {
            tripStats(figure(Logic.dist(todayKm), 1) + unit, "today",
                    figure(Logic.dist(weekKm), 1) + unit, "last 7 days",
                    Math.round(Logic.dist(DriveService.log(this).total)) + unit, "since installed");
        } else {
            tripStats(figure(Logic.dist(t.km), 1) + unit, "this trip",
                    duration(t.minutes()), "time",
                    figure(Logic.dist(weekKm), 1) + unit, "last 7 days");
        }
        // Tlink widget honest state.
        if (tlinkSub != null) set(tlinkSub, Apps.tlink(this) != null ? "Tap to connect CarPlay" : "Not installed");
        // Bottom pills.
        set(pillSpeed, (v < 0 ? "0" : String.valueOf(Math.round(v))) + " " + Logic.speedUnit());
        pillSpeed.setTextColor(over ? p.over : p.ink);
        set(pillSpeedSub, v < 0 ? "GPS…" : "SPEED");
        if (slashView != null) slashView.invalidate();
        set(pillDate, clockOk ? now.format(java.time.format.DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)) : "—");
        set(pillDateSub, clockOk ? now.format(java.time.format.DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)).toUpperCase(Locale.ENGLISH) : "WAITING FOR TIME");
    }

    private void tripStats(String... s) {
        for (int i = 0; i < 3; i++) {
            set(tripStat[i], s[i * 2]);
            tripStat[i].setTextSize(TypedValue.COMPLEX_UNIT_PX, px(s[i * 2].length() > 8 ? 28 : 36));
            set(tripStatLabel[i], s[i * 2 + 1]);
        }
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
        if (root == null || pillTemp == null) return;
        Weather w = weather;
        long age = w == null ? Long.MAX_VALUE : Math.max(0, Store.now() - w.at);
        if (w == null || age > 2 * 3600000L || !Store.clockSet(this)) w = null;
        set(pillTemp, w == null ? "—" : Logic.deg(w.temp) + Logic.degUnit());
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
            if (songArt != null) { songArt.setImageResource(R.drawable.ic_music); tint(songArt, 0xFFFFFFFF); }
            songShare = 0;
            if (songTime != null) set(songTime, "");
            if (songBar != null) songBar.invalidate();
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
                else { songArt.setImageResource(R.drawable.ic_music); tint(songArt, 0xFFFFFFFF); }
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
        if (volBar != null) volBar.invalidate();
        tint(prev, !media.allowed || m != null ? p.ink : p.line);
        tint(next, !media.allowed || m != null ? p.ink : p.line);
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
        if (appsText != null) appsText.setText("Close");
        if (appsIcon != null) appsIcon.setImageResource(R.drawable.ic_close);
        return sheet;
    }

    private void closeSheet() {
        if (sheet == null) return;
        FrameLayout s = sheet;
        Store.prefs(this).edit().putBoolean("set up", true).apply(); // Settings is the first page until then, so it has been seen.
        sheet = null;
        sheetName = null;
        if (s.getParent() != null) ((ViewGroup) s.getParent()).removeView(s); // Instant, like opening.
        if (appsText != null) appsText.setText("All apps");
        if (appsIcon != null) appsIcon.setImageResource(R.drawable.ic_apps);
        showCar();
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

    /** Hidden diagnostics: no pop-ups, just this screen to screenshot. */
    private void openDiag() {
        FrameLayout s = openSheet("Music diagnostics");
        int w = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3];
        ScrollView scroll = new ScrollView(this);
        TextView t = new TextView(this);
        t.setText("Version " + Install.version(this)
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
        setting(list, "Appearance", "Showroom red, or Classic", Palette.THEMES[theme], () -> {
            Store.prefs(this).edit().putInt("theme", (theme + 1) % Palette.THEMES.length).apply();
            rebuild(); // Keeps Settings open so the change is visible at once.
        });
        String maps = Apps.maps(this);
        setting(list, "Maps app", "Used by Work, Home and nearby places", maps == null ? "Choose" : Apps.name(this, maps), () -> openPicker("Maps app", a -> {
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
        setting(list, "Welcome animation", "Badge, light line, your car rises in", Welcome.pref(this, "welcome anim") ? "On" : "Off", () -> { togglePref("welcome anim"); openSettings(); });
        setting(list, "Welcome chime", "Plays alone, before the music", Welcome.pref(this, "welcome chime") ? "On" : "Off", () -> { togglePref("welcome chime"); openSettings(); });
        setting(list, "Welcome music", "Background music under the voice", Welcome.pref(this, "welcome music") ? "On" : "Off", () -> { togglePref("welcome music"); openSettings(); });
        setting(list, "Preview welcome", "Animation and voice (chime/music if on)", "Play", () -> { closeSheet(); showWelcomeAnim(); Welcome.play(getApplicationContext(), () -> say("Welcome sound could not play")); });
        updateValue = setting(list, "Update Luna Drive", "Version " + Install.version(this) + ". Gets the newest from GitHub", updateValue(), () -> Install.start(this, getPackageName()));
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
        load(s, showHidden, a -> { closeSheet(); if (Apps.TLINK.equals(a.id)) openTlink(); else if (Apps.EQ.equals(a.id)) { Intent eq = Apps.equalizer(this); if (eq == null || !go(eq)) say("No equalizer found on this display"); } else if (!go(a.intent())) say("Couldn't open " + a.name); }, a -> {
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
