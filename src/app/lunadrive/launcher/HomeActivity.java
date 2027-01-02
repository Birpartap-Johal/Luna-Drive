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
    private static final int LOCATION = 1, BLUETOOTH = 4;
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
    private int wxTop;
    private View aqiStripe, wxPanel, weatherTile, muteTile;
    private FrameLayout sheet;
    private WelcomeAnim welcomeAnim;
    // Widgets are static, always (Johal, 31 Dec 2026: bounce/
    // entrance removed completely — it blacked the glide).
    /** When the activity paused mid-animation (v1.2.3 glide fix):
        a transient pause (vendor overlay, reverse-camera check,
        system dialog) must not kill the glide and dump Johal on the
        home screen — the animation is kept and resumed, its frame
        clock caps the gap so it continues where it left off. */
    private long animPausedAt;
    private Runnable animListenerRef;
    /** Opaque dark cover held while the welcome-animation decision
        is pending, so the first frame on cold start/wake is never
        the home screen flashing before the animation (Johal,
        v1.2.1). Removed synchronously when the animation attaches
        or the decision is "no animation" — a quick return with the
        screen on throughout never sees it. */
    private View cover;
    private boolean coverHeld;
    /** v1.2.5 home-flash fix: when we paused and whether the screen
        was already dark, plus the wake/cold-boot grace deadline.
        onResume can run before the SCREEN_ON/BOOT greeting arrives;
        uncovering then flashed the dashboard before the S logo. */
    private long pausedAt;
    private boolean pausedScreenDark;
    private long resumeAt;
    private long coverBaseAt;
    private boolean animFirstFrameSeen;
    private final Runnable uncoverCheck = () -> decideCover("grace-end");
    private long animAttachedAt;
    /** v1.6.20 black-screen watchdog (Johal: pitch black after
        updating to v1.6.19): the cover/animation must NEVER hold
        black indefinitely. Every stall path found in audit —
        animation attached but never drawn (vendor window/compositor
        after an update install), pending animation waiting on a
        root that never builds, cover grace re-armed by pause/resume
        cycles, animation clock frozen — ends here: finish the
        animation / drop the cover and show the dashboard. Normal
        intros (Vanish longest, ~13s) are untouched: limits are
        first-frame 3s, total style duration + 8s, cover-only 9s. */
    private final Runnable blackWatchdog = new Runnable() {
        @Override public void run() {
            main.postDelayed(this, 1000);
            if (!visible || frame == null) return;
            long now = SystemClock.elapsedRealtime();
            if (animRunning()) {
                long attached = animAttachedAt > 0 ? now - animAttachedAt : 0;
                long cap = welcomeAnim.durMs() + 8000 + Logic.LOGO_LOAD_MAX_MS; // live duration incl. capped late-video shift
                if (!animFirstFrameSeen && attached > 1000 && attached <= 6000) {
                    // v1.6.22: black intro, sound only (Johal, all styles).
                    // The opaque cover was being re-held OVER the running
                    // animation (decideCover/build/onPause re-added it and
                    // bringToFront is not honoured reliably on the vendor
                    // compositor once a TextureView child exists), so the
                    // S logo/video drew underneath pitch black while the
                    // independent audio timers played. Cover now never
                    // coexists with a running animation; force it off and
                    // repaint before ever giving up on the intro.
                    // Revive, never just kill: a wake detach/rebuild
                    // can leave the view unparented or unlaid-out
                    // while audio plays (Johal v1.6.32).
                    if (welcomeAnim.getParent() == null)
                        frame.addView(welcomeAnim, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    welcomeAnim.setVisibility(View.VISIBLE);
                    welcomeAnim.bringToFront();
                    welcomeAnim.requestLayout();
                    welcomeAnim.invalidate();
                    if (attached > 2500) removeCover();
                }
                if ((!animFirstFrameSeen && attached > 6000) || attached > cap) {
                    Diag.log("Black watchdog: finishing stalled animation attached="
                            + attached + "ms firstFrame=" + animFirstFrameSeen);
                    welcomeAnim.finish("black-watchdog");
                }
                return;
            }
            if (coverHeld && coverBaseAt > 0 && now - coverBaseAt > 9000) {
                Diag.log("Black watchdog: dropping held cover, pending="
                        + Welcome.hasPendingAnim() + " root=" + (root != null));
                Welcome.consumePendingAnim();
                if (root == null && frame.getWidth() > 0) fit();
                removeCover();
            }
        }
    };
    private android.graphics.Bitmap hero;
    private boolean movingShown;
    private long stillSince;
    private String sheetName;

    private Media media;
    private Fuel fuel;
    private Weather weather;
    private boolean fuelLog;
    private boolean visible, fetching, reading, muted, showHidden;
    private static HomeActivity resumedHome;
    private boolean wakeRefreshPending;
    private boolean twWarmed, recoverBtAfterIntro;
    static void prepareDarkWake() {
        HomeActivity h = resumedHome;
        if (h != null && !h.animRunning()) { h.coverBaseAt=0; h.holdCover(); }
    }
    // Main-thread only: a redundant startActivity during SCREEN_ON can
    // pause/resume an already visible intro on Topway firmware.
    static boolean welcomeAlreadyForeground() {
        HomeActivity h = resumedHome;
        return h != null && h.visible && h.frame != null && h.frame.isAttachedToWindow()
                && h.frame.getWindowVisibility() == View.VISIBLE;
    }
    private boolean introOwnsStartup() {
        return animRunning() || Welcome.hasPendingAnim() || Welcome.introBusy() || coverHeld;
    }
    private final Runnable wakeRefresh = new Runnable() {
        @Override public void run() {
            if (!visible || !wakeRefreshPending) return;
            if (introOwnsStartup()) {
                main.postDelayed(this, 250);
                return;
            }
            wakeRefreshPending = false;
            refreshHomeAfterWake();
        }
    };
    private void scheduleWakeRefresh(boolean deferred) {
        wakeRefreshPending = true;
        main.removeCallbacks(wakeRefresh);
        if (deferred || introOwnsStartup()) main.postDelayed(wakeRefresh, 250);
        else wakeRefresh.run();
    }
    private void refreshHomeAfterWake() {
        // The original GPS start is deferred only if an intro is playing;
        // an existing DriveService continues receiving fixes throughout.
        DriveService.start(this);
        if (!twWarmed) {
            twWarmed = true;
            try { if (TwBt.used()) TwBt.get(this); }
            catch (Throwable e) { Diag.log("init TwBt failed: " + e); }
        }
        if (media == null) {
            try { media = new Media(this, this::showMedia); }
            catch (Throwable e) { Diag.log("media retry failed: " + e); }
        }
        if (media != null) media.start();
        // Retain the Bluetooth source recovery, but do it after the
        // welcome has finished instead of fighting its audio focus.
        MediaController cur = media != null && media.allowed ? media.current() : null;
        if (recoverBtAfterIntro && !Media.voiceActive(this) && cur != null && Media.playing(cur)
                && "com.tw.bt".equals(cur.getPackageName()) && TwBt.used())
            TwBt.get(this).selectSource();
        recoverBtAfterIntro = false;
        boolean had = fuelLog;
        fuelLog = Fuel.installed(this);
        boolean other = had != fuelLog || autoText != null && !autoName.equals(Auto.name(this));
        if (root != null && (other || "Settings".equals(sheetName))) {
            boolean settings = "Settings".equals(sheetName);
            if (other) { build(); fitTag(); }
            if (settings) openSettings();
        }
        if (Auto.NAME.equals(sheetName)) openAuto();
        showAuto();
        Auto.check(this);
        if (fuelLog && SystemClock.elapsedRealtime() > fuelRead) readFuel();
        if (!fuelLog) DriveService.log(this).forgetBefore(Store.now() - 40 * 86400000L);
        showCar();
        showWeather();
        showMedia();
        main.removeCallbacks(everySecond);
        main.post(everySecond);
        Diag.log("Wake home refresh resumed after intro");
    }
    private long nextWeather, fuelRead, asked;
    private boolean playOverride; private long playOverrideUntil;
    static final int RECORD_AUDIO = 71;

    // ---- Life ----
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // No window transition and no preview snapshot: the first
        // visible frame is the dark cover / S logo, never a retained
        // home-screen frame (Johal, v1.2.5).
        overridePendingTransition(0, 0);
        getWindow().setWindowAnimations(0);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
        getWindow().getDecorView().setBackgroundColor(0xFF000000);
        Welcome.trace("create");
        frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        cover = new View(this);
        cover.setClickable(true);
        cover.setBackgroundColor(0xFF000000);
        coverHeld = true;
        frame.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame); // dark first frame before any init (v1.6.5 white-screen guard)
        resumeAt = SystemClock.elapsedRealtime();
        main.postDelayed(blackWatchdog, 1000); // v1.6.20: black can never persist
        bold = font("barlow_semibold.ttf", "sans-serif-medium");
        medium = font("barlow_medium.ttf", "sans-serif-medium");
        figures = font("barlow_semicondensed.ttf", "sans-serif-condensed");
        Logic.units = Store.prefs(this).getBoolean("units chosen", false)
                ? Math.max(0, Math.min(Logic.UNITS.length - 1, Store.prefs(this).getInt("units", Logic.METRIC)))
                : Logic.METRIC; // Head units often report a US locale; Johal is metric.
        Logic.h24 = android.text.format.DateFormat.is24HourFormat(this);
        Diag.init(this);
        migrateV120();
        migrateV121();
        migrateV124();
        migrateV127();
        Welcome.migrate(this);
        // v1.6.20: an init failure after the dark first frame used
        // to crash-loop on pitch black. Each block is guarded; the
        // dashboard + watchdog still come up.
        // Constructor only stores context; session enumeration starts
        // after the greeting via refreshHomeAfterWake.
        try { media = new Media(this, this::showMedia); }
        catch (Throwable e) { Diag.log("init media failed: " + e); }
        try {
            fuel = Fuel.saved(this);
            fuelLog = Fuel.installed(this);
            weather = Weather.saved(this);
            DriveService.log(this);
            Auto.listen(this);
        } catch (Throwable e) { Diag.log("init services failed: " + e); }
        // Newer Android draws apps behind its own bars; keep clear of them.
        frame.setOnApplyWindowInsetsListener((v, i) -> {
            // Top status bar hidden fullscreen (Johal, 30 Dec 2026); the
            // vendor NaviBar inset at the bottom is still honoured.
            v.setPadding(i.getSystemWindowInsetLeft(), 0, i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        hideStatusBar();
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> main.post(this::fit));
        if (Store.prefs(this).getBoolean("muted", false)) volume(true); // The power went while muted.
        Store.prefs(this).edit().putBoolean("muted", false).apply();
        animListenerRef = this::showWelcomeAnim;
        Welcome.animListener = animListenerRef;
        Welcome.decidedListener = () -> decideCover("greet-decided");
        Welcome.watch(getApplicationContext()); // Greet on wake too: this display sleeps instead of rebooting.
        Welcome.maybe(getApplicationContext());
    }

    /** Lays the screen out again if the room for it changed: first start, turned, or split screen. */
    private void fit() {
        int w = frame.getWidth() - frame.getPaddingLeft() - frame.getPaddingRight(), h = frame.getHeight() - frame.getPaddingTop() - frame.getPaddingBottom();
        if (w <= 0 || h <= 0 || root != null && root.getTag().equals(w + "x" + h)) return;
        String open = sheetName;
        grid = new Logic.Grid(w, h);
        try { build(); } catch (Throwable e) {
            Diag.log("build failed: " + e);
            root = new FrameLayout(this); root.setTag(w + "x" + h);
            root.setBackgroundColor(0xFF0A0D16);
            frame.addView(root, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            removeCover(); return;
        }
        root.setTag(w + "x" + h);
        if (!Store.prefs(this).getBoolean("set up", false)) openSettings();
        else if ("All apps".equals(open)) openApps();
        else if ("Settings".equals(open)) openSettings();
        else if (Auto.NAME.equals(open)) openAuto();
        maybeShowPendingAnim();
        decideCover("fit");
    }

    /** Uncover only when no greeting can still be on its way.
        v1.2.5: onResume/fit used to uncover immediately when no
        animation was pending YET — but on wake the SCREEN_ON
        broadcast (and on cold boot, BOOT_COMPLETED) can arrive
        after resume/first layout, so the dashboard flashed before
        greet() attached the animation. Now a wake/cold-boot resume
        holds the dark cover for Logic.coverGraceMs; the greeting,
        when it lands, attaches the animation over the cover. A
        quick return with the screen on throughout uncovers at
        once. While the animation runs the cover stays UNDER it
        until its first frame is drawn. */
    private void decideCover(String where) {
        android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
        if (power != null && !power.isInteractive() && !animRunning()) {
            holdCover(); coverBaseAt=0; main.removeCallbacks(uncoverCheck); return;
        }
        if (animRunning()) {
            // Cover UNDER the animation until its first frame is
            // drawn (v1.6.26): removing it at attach let a
            // dashboard frame flash before the S logo; holding it
            // OVER was the v1.6.21 black intro. Under + elevation
            // is neither. Once the logo has drawn, cover goes.
            removeCover();
            return;
        }
        if (Welcome.hasPendingAnim()) { holdCover(); return; }
        boolean decided = Welcome.greetDecidedSince(pausedAt) && !Welcome.darkAfterDecision();
        boolean wake = !decided && (Welcome.armed(this) || pausedScreenDark
                || Welcome.screenOffSince(pausedAt));
        long grace = Logic.coverGraceMs(true, false,
                wake, !decided && Welcome.bootGreetPending(this));
        // Process was dead while the display slept: activity is
        // recreated on wake before SCREEN_ON lands, wake flags
        // all read false, and uncovering here flashed home
        // before the intro attached (Johal, 1 Jan 2027). Hold a
        // short grace on a fresh create with no decision yet;
        // a decided greeting uncovers at once via the listener.
        if (grace == 0 && !decided && pausedAt == 0) grace = 4500; // v1.6.46: 1500 expired before wake poll attached anim — purple root before S (Johal video 96b7)
        if (coverBaseAt == 0) coverBaseAt = SystemClock.elapsedRealtime();
        long base = coverBaseAt;
        long left = base + grace - SystemClock.elapsedRealtime();
        if (grace > 0 && left > 0) {
            holdCover();
            main.removeCallbacks(uncoverCheck);
            main.postDelayed(uncoverCheck, left);
            Welcome.trace("cover-grace-" + where);
            return;
        }
        if (coverHeld) {
            if (grace > 0 && !decided) Diag.log("Cover safety cap hit, uncovering: " + where);
            removeCover();
            coverBaseAt = 0;
            Diag.log("Intro trace[" + Welcome.drainTrace() + "] uncovered=" + where);
        }
    }

    private void holdCover() {
        if (frame == null || cover == null) return;
        if (animRunning()) { removeCover(); return; }
        if (root != null) root.setVisibility(View.INVISIBLE);
        frame.setBackgroundColor(Color.BLACK);
        if (coverHeld && cover.getParent() == frame) return;
        if (!coverHeld) Welcome.trace("cover-held");
        coverHeld = true;
        cover.setElevation(0f);
        if (cover.getParent() != null) ((ViewGroup) cover.getParent()).removeView(cover);
        frame.addView(cover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void removeCover() {
        if (coverHeld) Welcome.trace("cover-removed");
        coverHeld = false;
        if (!animRunning()) { if (root != null) root.setVisibility(View.VISIBLE); if (frame != null) frame.setBackgroundColor(0xFF0A0D16); }
        if (cover != null && cover.getParent() != null)
            ((ViewGroup) cover.getParent()).removeView(cover);
    }

    /** Hide the top Android status bar (Johal, 30 Dec 2026); a swipe
        from the edge shows it briefly, then it hides again. The factory
        NaviBar is vendor-controlled and left alone. */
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
        if (hasFocus) {
            Welcome.pollScreenState(this, "window focus");
            hideStatusBar();
            main.post(this::maybeShowPendingAnim);
        }
    }

    /** One-time v1.2.0 migration (360 turn, 30 Dec 2026): NaviBar blue
        default, longer chime on, background music off until Johal finds
        his replacement, animation on. Trip prefs keys are unchanged
        ("km", "drive history", "drive open"), so his lending-monitor
        history carries over untouched. */
    private void migrateV120() {
        if (Store.prefs(this).getBoolean("v120", false)) return;
        Store.prefs(this).edit()
                .putInt("theme", 1)
                .putBoolean("welcome chime", true)
                .putBoolean("welcome music", false)
                .putBoolean("welcome anim", true)
                .remove("gauge rpm").remove("rpm on").remove("rpm device")
                .putBoolean("v120", true).apply();
        Diag.log("Luna Drive v1.2.0: Car Home base, NaviBar blue, longer chime on, music off");
    }

    /** One-time v1.2.1 migration (Johal, 30 Dec 2026): the v1.1.1
        built-in Equalizer/Bluetooth/Tlink picker entries are gone —
        they already show as grid tiles — so any slot still pointing at
        a built-in id is cleared back to the Car Home default for that
        slot (the EQ tile keeps working via the THIRD-slot default). */
    private void migrateV121() {
        if (Store.prefs(this).getBoolean("v121", false)) return;
        android.content.SharedPreferences.Editor e = Store.prefs(this).edit();
        for (int i = 0; i < 4; i++) {
            if (Apps.builtin(Store.prefs(this).getString("button " + i, null))) e.remove("button " + i);
            if (Apps.builtin(Store.prefs(this).getString("rail " + i, null))) e.remove("rail " + i);
        }
        e.putBoolean("v121", true).apply();
        Diag.log("Luna Drive v1.2.1: sheets back to Car Home left side, built-in picker extras removed");
    }

    /** One-time v1.2.4 migration (Johal, 30 Dec 2026): white/light
        mode removed completely. A saved white look (Classic theme +
        old "light manual" flag) switches to NaviBar blue; the flag
        itself is deleted so no white path can be reached again. */
    private void migrateV124() {
        if (Store.prefs(this).getBoolean("v124", false)) return;
        boolean wasWhite = Store.prefs(this).getInt("theme", 1) == 0
                && Store.prefs(this).getBoolean("light manual", false);
        int theme = Logic.migratedTheme(Store.prefs(this).getInt("theme", 1), wasWhite);
        Store.prefs(this).edit().putInt("theme", theme)
                .remove("light manual").putBoolean("v124", true).apply();
        Diag.log("Luna Drive v1.2.4: white mode removed" + (wasWhite ? ", was white -> NaviBar blue" : ""));
    }

    /** Standing vs moving for the left panel, with hysteresis so GPS
        jitter under Johal's shed never flickers the dots: moving shows
        at once once the trip is in DRIVE or speed is real; standing
        returns only after 8 s below 3 km/h. */
    private boolean movingNow(boolean drive, double kmh) {
        long now = SystemClock.elapsedRealtime();
        if (drive || kmh >= 6) { movingShown = true; stillSince = 0; }
        else if (kmh >= 0 && kmh < 3) {
            if (stillSince == 0) stillSince = now;
            else if (now - stillSince >= 8000) movingShown = false;
        } else stillSince = 0; // No signal / in-between: keep last state.
        return movingShown;
    }

    /** One-time v1.2.7 migration (Johal, 30 Dec 2026): the
        background intro bed exists now, so switch Background
        music on (it was parked off in v1.2.0 waiting for his
        track). He can turn it off / set volume in Settings ->
        Welcome intro. */
    private void migrateV127() {
        if (Store.prefs(this).getBoolean("v127", false)) return;
        Store.prefs(this).edit()
                .putBoolean("welcome music", true)
                .putBoolean("v127", true).apply();
        Diag.log("Luna Drive v1.2.7: background intro music on");
    }

    private boolean introWindowReady() {
        // Focus is diagnostic only: vendor overlays may temporarily hold it.
        return visible && frame != null && root != null && frame.isAttachedToWindow()
                && frame.getWindowVisibility() == View.VISIBLE
                && frame.getWidth() > 0 && frame.getHeight() > 0;
    }
    private final Runnable retryIntro = this::maybeShowPendingAnim;
    private void retryIntroWhenReady() {
        main.removeCallbacks(retryIntro);
        main.postDelayed(retryIntro, 150);
    }
    private void showWelcomeAnim() {
        animPausedAt = 0; // a fresh greeting is not the kept animation
        if (frame == null) return;
        if (!introWindowReady()) {
            if (!Welcome.hasPendingAnim()) Welcome.requestAnim();
            holdCover(); // Dark until the animation can attach: no home flash.
            retryIntroWhenReady();
            return;
        }
        main.removeCallbacks(retryIntro);
        Welcome.consumePendingAnim();
        recoverBtAfterIntro = true;
        Welcome.trace("intro-window-ready focus=" + frame.hasWindowFocus());
        if (welcomeAnim != null) welcomeAnim.finish("replaced");
        hideWelcomeAnim();
        closeSheet();
        if (gauge != null) gauge.hideCar(true); // animation car is the only car until it lands
        Palette pal = p != null ? p : new Palette(Store.prefs(this).getInt("theme", 1));
        final WelcomeAnim[] self = new WelcomeAnim[1];
        final int audioToken = Welcome.audioToken();
        welcomeAnim = new WelcomeAnim(this, carBitmap(), bundledCar(),
                pal.floorColour(), pal.floorMode(), pal.glowColour(), carHomeBox(), Logic.introStyle(Store.prefs(this).getInt("intro style", Logic.INTRO_CURRENT)),
                () -> { Welcome.animFinished(audioToken, self[0] == null ? "" : self[0].finishReason);
                        if (welcomeAnim == self[0]) hideWelcomeAnim(); });
        self[0] = welcomeAnim;
        // Sound follows the picture (Johal, v1.2.5): chime on the
        // first drawn frame (logo there), voice as the car fades in.
        // Black parent + hidden root replace the separate cover
        // for the duration of the intro.
        animFirstFrameSeen = false;
        welcomeAnim.firstFrame = () -> {
            animFirstFrameSeen = true;
            Welcome.trace("anim-first-frame");
            Welcome.logoShown(audioToken);
            // No hierarchy changes during draw; the animation owns the screen.
        };
        welcomeAnim.carIn = () -> {
            Welcome.trace("anim-car-in");
            Welcome.carShown(audioToken);
        };
        welcomeAnim.pictureShown = () -> Welcome.videoShown(audioToken);
        welcomeAnim.drawn = () -> { animFirstFrameSeen = true; };
        welcomeAnim.glideStart = () -> frame.post(() -> {
            if (welcomeAnim != self[0]) return;
            if (root != null) root.setVisibility(View.VISIBLE);
            frame.setBackgroundColor(0xFF0A0D16);
        });
        welcomeAnim.landed = () -> { if (gauge != null) gauge.hideCar(false); }; // handoff crossfade, no flash
        welcomeAnim.settled = () -> Welcome.carSettled(audioToken); // music tail = settle + 4s, actual not nominal
        animAttachedAt = SystemClock.elapsedRealtime();
        welcomeAnim.setElevation(24f);
        frame.addView(welcomeAnim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        welcomeAnim.bringToFront();
        welcomeAnim.attachTexture(frame);
        if (root != null) root.setVisibility(View.INVISIBLE); // light: no dashboard raster under intro until glide
        frame.setBackgroundColor(Color.BLACK);
        // Root is hidden and the parent is black: a second cover layer is
        // unnecessary and can obscure a valid animation on vendor HWUI.
        removeCover();
        welcomeAnim.invalidate();
        frame.post(() -> { if (welcomeAnim == self[0]) welcomeAnim.invalidate(); });
        Welcome.trace("anim-attached");
    }

    private void maybeShowPendingAnim() {
        if (welcomeAnim != null) { Welcome.consumePendingAnim(); return; }
        if (!Welcome.hasPendingAnim()) return;
        if (!introWindowReady()) {
            retryIntroWhenReady();
            return;
        }
        showWelcomeAnim();
    }

    private boolean animRunning() {
        return welcomeAnim != null && !welcomeAnim.isFinished();
    }

    private void hideWelcomeAnim() {
        if (root != null) root.setVisibility(View.VISIBLE);
        if (frame != null) frame.setBackgroundColor(0xFF0A0D16);
        if (welcomeAnim != null && welcomeAnim.getParent() != null) ((ViewGroup) welcomeAnim.getParent()).removeView(welcomeAnim);
        welcomeAnim = null;
        if (Welcome.hasPendingAnim()) holdCover(); else removeCover();
        if (gauge != null) gauge.hideCar(false); // landed: home car takes over, same box/composite
        if (root != null && visible) showCar(); // stats/speed fresh at landing
        if (visible) maybeShowPendingAnim();
        if (wakeRefreshPending && visible) {
            main.removeCallbacks(wakeRefresh);
            main.post(wakeRefresh);
        }
        IntroPack.prepareFastAsync(getApplicationContext());
    }

    /** Where the standing car sits in the left panel, in frame pixels:
        the welcome animation settles the car exactly here. */
    private android.graphics.RectF carHomeBox() {
        int[] a = grid.at[Logic.CAR];
        float w = a[2], h = a[3];
        // Same geometry build() and Gauge use for the standing car:
        // fitted into 416x276 centred at gauge (220,196), aspect kept,
        // so the glide's end frame matches the home panel exactly.
        float g = Math.min(1.7f, Math.min(w / 440f, (h - 258) / 370f));
        float top = Math.max(0, (h - 128 - 338 * g - 134) / 2);
        float gx = (w - 440 * g) / 2;
        android.graphics.Bitmap car = carBitmap();
        float aspect = car == null ? 416f / 270f : car.getWidth() / (float) car.getHeight();
        float cw = Math.min(416, 232 * aspect), ch = cw / aspect;
        float x = frame.getPaddingLeft() + px(a[0] + gx + (220 - cw / 2) * g);
        float y = frame.getPaddingTop() + px(a[1] + top + (192 - ch / 2) * g); // matches Gauge standing box
        return new android.graphics.RectF(x, y, x + px(cw * g), y + px(ch * g));
    }

    /** Per-drive history for the lending monitor (kept from Luna). */
    private void openTripHistory() {
        FrameLayout s = openSheet("Trip history");
        int w = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3];
        ScrollView scroll = new ScrollView(this);
        FrameLayout list = new FrameLayout(this);
        java.util.List<Logic.DriveHistory.Drive> drives = DriveService.history(this).all();
        int y = 0;
        if (drives.isEmpty()) {
            text(list, "No drives recorded yet", 32, 24, w - 64, 36, 26, medium, p.soft, Gravity.START);
            y = 84;
        }
        java.text.SimpleDateFormat day = new java.text.SimpleDateFormat("EEE d MMM", Locale.ENGLISH);
        java.text.SimpleDateFormat hm = new java.text.SimpleDateFormat(Logic.h24 ? "HH:mm" : "h:mm a", Locale.ENGLISH);
        for (int i = drives.size() - 1; i >= 0; i--) {
            Logic.DriveHistory.Drive d = drives.get(i);
            String when = day.format(new java.util.Date(d.start)) + "  " + hm.format(new java.util.Date(d.start))
                    + " - " + hm.format(new java.util.Date(d.end));
            text(list, when, 32, y + 14, w - 320, 34, 26, bold, p.ink, Gravity.START);
            text(list, d.minutes() + " min", 32, y + 52, w - 320, 28, 21, medium, p.soft, Gravity.START);
            text(list, figure(Logic.dist(d.km), 1) + " " + Logic.distUnit(), w - 300, y + 14, 268, 40, 32, figures, p.ink, Gravity.END);
            line(list, 32, y + 96, w - 64, 2);
            y += 98;
        }
        list.setMinimumHeight(px(y + 16));
        scroll.addView(list);
        put(s, scroll, 0, 98, w, h - 98);
    }

    /** The car picture everywhere — welcome animation centre stage,
        the glide, and the standing home panel: Johal's own picture
        when he picked one ("car shape" -1, file in app storage so it
        persists across updates), otherwise the bundled Swift cutout
        (-2, or any drawn-shape choice). Decoded downscaled, cached,
        re-read only when the file changes. */
    private android.graphics.Bitmap carBitmap() {
        if (hero == null) {
            hero = BitmapFactory.decodeResource(getResources(), R.drawable.hero_cutout);
        }
        return hero;
    }

    private boolean bundledCar() { return true; }

    private Typeface font(String file, String otherwise) {
        try { return Typeface.createFromAsset(getAssets(), file); } catch (RuntimeException e) { return Typeface.create(otherwise, otherwise.endsWith("condensed") ? Typeface.BOLD : Typeface.NORMAL); }
    }

    @Override protected void onResume() {
        super.onResume();
        hideStatusBar();
        visible = true;
        resumedHome = this;
        resumeAt = SystemClock.elapsedRealtime();
        coverBaseAt = 0;
        Welcome.trace("resume");
        WelcomeAnim keptAnim = welcomeAnim;
        Welcome.resumed(this, pausedAt, pausedScreenDark);
        Install.asked = 0; // The driver is back from it.
        Logic.h24 = android.text.format.DateFormat.is24HourFormat(this);
        boolean introMayStart = Welcome.hasPendingAnim() || animRunning()
                || (!Welcome.greetDecidedSince(pausedAt)
                    && (Welcome.armed(this) || pausedScreenDark || Welcome.bootGreetPending(this)));
        DriveService.onChange = () -> { if (!introOwnsStartup()) showCar(); };
        Auto.onChange = this::showAuto;
        // Stuck mute/focus reconciliation: if Luna is not
        // deliberately muted but the stream is, phone music
        // plays silently until the Bluetooth app is opened.
        if (!muted && Store.prefs(this).getBoolean("muted", false)) {
            Store.prefs(this).edit().putBoolean("muted", false).apply();
            volume(true);
            getSystemService(AudioManager.class).abandonAudioFocus(focus);
            Diag.log("Resume: cleared stuck muted state");
        }
        // No package scans, media session enumeration, fuel reads,
        // Android Auto status probes, or competing controller setup
        // until the real wake intro has released its rendering budget.
        main.removeCallbacks(everySecond);
        main.postDelayed(everySecond, 1000);
        // Synchronous, before first draw after resume: attach the
        // animation now or uncover now. Posting this let the home
        // screen flash for a frame first (Johal, v1.2.1).
        if (welcomeAnim != null && welcomeAnim == keptAnim && !welcomeAnim.isFinished()) {
            // Kept across a transient pause (v1.2.3 glide fix): the
            // frame clock caps the paused gap, so the glide resumes
            // where it left off instead of dumping Johal home. A
            // long absence ends it quietly; a fresh greeting, if
            // pending, starts a new one below.
            if (animPausedAt > 0 && SystemClock.elapsedRealtime() - animPausedAt > 45000)
                welcomeAnim.finish("pause-expired");
            else {
                // Cover until the animation redraws after this
                // wake: firstFrameSeen from before the sleep let
                // the purple root show through a dead animation
                // (Johal v1.6.32). Watchdog base resets too, so a
                // long sleep cannot cap-kill the kept intro.
                animFirstFrameSeen = false;
                animAttachedAt = SystemClock.elapsedRealtime();
                holdCover(); // under, never over
                if (gauge != null) gauge.hideCar(true);
                welcomeAnim.bringToFront();
                welcomeAnim.resumeVideo();
                welcomeAnim.invalidate();
            }
            animPausedAt = 0;
        }
        maybeShowPendingAnim();
        decideCover("resume"); // v1.2.5: never uncover ahead of a wake greeting
        scheduleWakeRefresh(introMayStart);
        IntroPack.prepareFastAsync(getApplicationContext());
    }

    @Override protected void onPause() {
        visible = false;
        if (resumedHome == this) resumedHome = null;
        wakeRefreshPending = false;
        main.removeCallbacks(wakeRefresh);
        pausedAt = SystemClock.elapsedRealtime();
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        pausedScreenDark = pm != null && !pm.isInteractive();
        Welcome.trace("pause");
        // Reverse camera / anything else wins instantly while paused
        // (it covers us), but the animation is KEPT, not killed
        // (v1.2.3 glide fix): v1.2.2 removed it on any pause, so a
        // transient vendor overlay/dialog mid-glide dumped Johal
        // straight onto the home screen — glide starts, then home.
        // On resume it continues from the same frame (clock caps
        // the gap), or expires quietly after a long absence. A
        // pause before it was seen still re-arms a fresh greeting.
        if (welcomeAnim != null && !welcomeAnim.isFinished()) {
            animFirstFrameSeen = false; // wake must redraw before uncovering
            // Keep the same animation/audio instance through startup flicker.
            // A genuine new sleep/wake claims a new intro in Welcome instead.
            animPausedAt = SystemClock.elapsedRealtime();
            welcomeAnim.pauseVideo();
        }
        // Cover up before we leave: if the screen goes off, the wake
        // frame is dark, never the home screen flashing before the
        // animation. Removed synchronously on resume if no
        // animation is due, so app-switch returns see no delay.
        // Always when animation is on: the screen-off arm may not be
        // recorded yet at pause time, and guessing wrong is exactly
        // the home flash. Resume decides synchronously.
        if (!animRunning() && Logic.holdCover(true, false,
                true, Welcome.armed(this), false)) holdCover();
        Welcome.paused(this);
        DriveService.onChange = Auto.onChange = null;
        main.removeCallbacks(everySecond);
        if (media != null) media.stop();
        super.onPause();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (!animRunning() && !Welcome.hasPendingAnim()) closeSheet();
    }

    @Override protected void onDestroy() {
        visible = false;
        if (resumedHome == this) resumedHome = null;
        wakeRefreshPending = false;
        if (animRunning()) welcomeAnim.finish("activity-destroyed");
        if (muted) muted(false);
        getSystemService(AudioManager.class).abandonAudioFocus(focus);
        Auto.stop(this);
        main.removeCallbacksAndMessages(null);
        if (Welcome.animListener == animListenerRef) { Welcome.animListener = null; Welcome.decidedListener = null; }
        // Welcome's screen receiver stays registered for the life of the process,
        // so a wake is still seen if this activity was torn down in the meantime.
        background.shutdown();
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        if (!introOwnsStartup()) DriveService.start(this);
        else if (visible) scheduleWakeRefresh(true);
        // An answer this quick means Android showed nothing, because it was refused for good. Only the system's own page can allow it now.
        if (code == LOCATION && SystemClock.elapsedRealtime() - asked < 500 && !preciseLocated() && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            go(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", getPackageName(), null)));
        }
        nextWeather = 0;
        if ("Settings".equals(sheetName)) openSettings();
    }

    /** Settings -> Dancing bars turned on: explain, then ask
        again even if refused before (Johal, v1.5.1). */
    private void askDancingPermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Diag.log("Music waves permission already granted (Settings re-ask)");
            openSettings(); return;
        }
        Diag.log("Music waves permission explanation shown from Settings");
        new android.app.AlertDialog.Builder(this)
                .setTitle("Dancing bars")
                .setMessage("To make the bars and waves move with the music, Android needs the microphone permission. Luna reads the music output first; only if that is silent does it use the microphone to hear the speakers. Nothing is recorded or saved.")
                .setPositiveButton("Allow", (d, w) -> {
                    Store.prefs(this).edit().putBoolean("visualizer asked v3", true).apply();
                    Diag.log("Music waves permission requested from Settings");
                    requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, RECORD_AUDIO);
                })
                .setNegativeButton("Not now", (d, w) -> {
                    Store.prefs(this).edit().putBoolean("visualizer asked v3", true).apply();
                    openSettings();
                })
                .show();
    }

    private boolean located() { return DriveService.hasLocation(this); }
    private boolean preciseLocated() { return DriveService.hasFine(this); }

    @Override public void onBackPressed() { closeSheet(); }

    private final Runnable everySecond = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            main.postDelayed(this, 1000 - SystemClock.elapsedRealtime() % 1000);
            // v1.6.32: vendor backlight sleep may skip SCREEN_OFF
            // and onPause; record the dark screen so the wake
            // knows how long it was off (guard-off greet).
            android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
            if (pm != null && !pm.isInteractive()) { Welcome.noteScreenDark(HomeActivity.this); return; }
            if (root == null) return;
            if (introOwnsStartup()) return; // Dashboard redraws under the fading
                                       // ground stall the glide on the vendor
                                       // GPU; updates resume when it lands.
            showCar();
            showMedia(); // passive session snapshots keep titles following natural track changes
            if (Install.percent >= 0 || Auto.NAME.equals(sheetName) || "Settings".equals(sheetName)) showAuto();
            long t = SystemClock.elapsedRealtime();
            if (t > nextWeather && !fetching) fetchWeather();
            if (fuelLog && t > fuelRead) readFuel();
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
                fuelRead = SystemClock.elapsedRealtime() + (f == null ? 60000 : 30 * 60000);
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
                try {
                    Location l = m.getLastKnownLocation(provider);
                    if (l != null && (best == null || l.getElapsedRealtimeNanos() > best.getElapsedRealtimeNanos())) best = l;
                } catch (RuntimeException ignored) {
                    // Coarse-only permission cannot read GPS last-known; other providers still can.
                }
            }
        } catch (RuntimeException e) { /* Not allowed yet / no manager. */ }
        if (best != null) Store.prefs(this).edit().putFloat("lat", (float) best.getLatitude()).putFloat("lon", (float) best.getLongitude()).apply();
        if (!Store.prefs(this).contains("lat")) return null;
        return new double[] {Store.prefs(this).getFloat("lat", 0), Store.prefs(this).getFloat("lon", 0)};
    }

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

    private FrameLayout panel(ViewGroup in, int x, int y, int w, int h) {
        FrameLayout f = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable();
        // NaviBar blue (Johal, 29 Dec 2026): ONE gradient across the whole
        // screen, not a fresh gradient inside every panel. Panels are a
        // faint translucent overlay so the single root gradient shows
        // through continuously, with a hairline to keep sections apart.
        if (p.gradA != 0) { g.setColor(0x45000000); g.setStroke(px(1), 0x26FFFFFF); } // Translucent black card, like the factory launcher (Johal, 29 Dec 2026).
        else g.setColor(p.panel);
        g.setCornerRadius(px(14));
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
        // Static from the start, ellipsis at the end — never
        // marquee (Johal photo: title looked mid-scroll).
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setHorizontallyScrolling(false);
        t.setMarqueeRepeatLimit(0);
        t.setSelected(false);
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

    private static void set(TextView t, String s) {
        if (!TextUtils.equals(t.getText(), s)) { t.setText(s); t.setScrollX(0); }
    }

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

    private void build() {
        View oldRoot = root;
        p = new Palette(Store.prefs(this).getInt("theme", 1));
        sheet = null;
        sheetName = null;
        root = new FrameLayout(this);
        root.setTag("");
        if (p.gradA != 0) {
            GradientDrawable rg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[] {p.gradA, p.gradB});
            root.setBackground(rg);
        } else root.setBackgroundColor(p.bg);
        frame.setBackgroundColor(0xFF0A0D16); // cover colour, never palette flash

        // The car, the meter around it, and three figures.
        int w = grid.at[Logic.CAR][2], h = grid.at[Logic.CAR][3];
        FrameLayout car = panel(Logic.CAR);
        float g = Math.min(1.7f, Math.min(w / 440f, (h - 258) / 370f));
        int gw = Math.round(440 * g), gh = Math.round(370 * g), base = h - 128, up = Math.round(338 * g), top = Math.max(0, (base - up - 134) / 2);
        gauge = put(car, new Gauge(this, p, figures, bold, CarArt.chosen(this), g * grid.scale, carBitmap(), bundledCar()), (w - gw) / 2, top, gw, gh);
        if (welcomeAnim != null) gauge.hideCar(true);
        // No RPM/OBD in Luna Drive until Johal has a dongle.
        FrameLayout level = button(car, "Fuel left", 0, top + up, w, 130, () -> {
            if (!fuelLog) say("Fuel log is not installed"); else if (fuel.has("litres_left")) nearby(fuel.cng() ? "CNG station" : "fuel station"); else openFuel("refuel");
        });
        range = text(level, "", 0, 16, w, 84, 72, figures, p.ink, Gravity.CENTER);
        rangeText = text(level, "", 0, 100, w, 29, 24, medium, p.ink, Gravity.CENTER);
        line(car, 20, base, w - 40, 2);
        for (int i = 0; i < 3; i++) {
            int x = 20 + i * (w - 40) / 3, sw = (w - 40) / 3;
            stat[i] = text(car, "", x, base + 20, sw, 42, 36, figures, p.ink, Gravity.CENTER);
            statText[i] = text(car, "", x, base + 62, sw, 24, 19, medium, p.soft, Gravity.CENTER);
        }
        button(car, "Figures", 0, base + 2, w, 126, () -> { if (fuelLog) openFuel("dashboard"); });

        // Maps, with two places.
        w = grid.at[Logic.MAP][2];
        h = grid.at[Logic.MAP][3] - 96;
        FrameLayout go = panel(Logic.MAP);
        String maps = Apps.maps(this), mapsName = maps == null ? "your maps app" : Apps.name(this, maps);
        autoText = null;
        if (Auto.on(this)) { // Two equal buttons.
            half(go, 0, "Map", mapsName, R.drawable.ic_maps, this::openMaps);
            line(go, w / 2 - 1, 0, 2, h);
            autoText = half(go, 1, autoName = Auto.name(this), "", R.drawable.ic_auto, this::tapAuto);
            ((View) autoText.getParent()).setOnLongClickListener(v -> { openAuto(); return true; });
        } else {
            FrameLayout map = button(go, "Open " + mapsName, 0, 0, w, h, this::openMaps);
            text(map, "Map", 28, h / 2 - 61, w - 170, 88, 68, figures, p.ink, Gravity.START);
            text(map, "Open " + mapsName, 28, h / 2 + 23, w - 150, 28, 23, medium, p.soft, Gravity.START);
            icon(map, R.drawable.ic_maps, w - 112, h / 2 - 42, 84, p.accent);
        }
        line(go, 0, h, w, 2);
        line(go, w / 2 - 1, h, 2, 96);
        place(go, "Work", 0, h + 2, w / 2 - 1, 94);
        place(go, "Home", w / 2 + 1, h + 2, w - w / 2 - 1, 94);

        // Air and weather.
        w = grid.at[Logic.AIR][2];
        h = grid.at[Logic.AIR][3];
        int mid = Math.round(w * .43f), y = (h - 112) / 2;
        FrameLayout air = panel(Logic.AIR);
        aqiStripe = put(air, new View(this), 0, 0, 12, h);
        aqi = text(air, "", 28, y + 15, mid - 30, 56, 56, figures, p.ink, Gravity.START);
        aqiWord = text(air, "", 28, y + 71, mid - 30, 26, 20, medium, p.soft, Gravity.START);
        wxPanel = put(air, new View(this), mid, 0, w - mid, h);
        line(air, mid, 0, 2, h);
        wxIcon = icon(air, R.drawable.ic_cloud, mid + 18, y + 31, 50, p.accent);
        wxTop = y;
        wxTitle = text(air, "", mid + 80, y + 16, w - mid - 84, 48, 46, bold, p.ink, Gravity.START);
        wxText = text(air, "", mid + 80, y + 64, w - mid - 84, 26, 21, medium, p.soft, Gravity.START);
        weatherTile = button(air, "Weather", 0, 0, w, h, this::openWeather);

        // Two lines that change with the drive.
        w = grid.at[Logic.ROWS][2];
        h = grid.at[Logic.ROWS][3] / 2;
        FrameLayout rows = panel(Logic.ROWS);
        for (int i = 0; i < 2; i++) {
            int n = i;
            FrameLayout r = button(rows, "", 0, i * h, w, h, () -> tapRow(n));
            rowTitle[i] = text(r, "", 28, h / 2 - 34, w - 118, 36, 30, bold, p.ink, Gravity.START);
            rowText[i] = text(r, "", 28, h / 2 + 5, w - 118, 26, 21, medium, p.soft, Gravity.START);
            rowIcon[i] = icon(r, R.drawable.ic_pump, w - 76, h / 2 - 24, 48, p.accent);
        }
        line(rows, 0, h - 1, w, 2);

        // What is playing.
        w = grid.at[Logic.MUSIC][2];
        h = grid.at[Logic.MUSIC][3];
        int side = Math.round(w * .3f), centre = w - 2 * side, bh = h - 96;
        FrameLayout music = panel(Logic.MUSIC);
        FrameLayout now = button(music, "Open the music app", 0, 0, w, 96, this::openPlayer);
        song = text(now, "", 24, 14, w - 48, 36, 28, bold, p.ink, Gravity.START);
        songState = text(now, "", 24, 50, w - 48, 28, 21, medium, p.soft, Gravity.START);
        now.setOnLongClickListener(v -> { openDiag(); return true; });
        prev = icon(button(music, "Previous song", 0, 96, side, bh, () -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)), R.drawable.ic_prev, (side - 52) / 2, bh / 2 - 26, 52, p.accent);
        play = icon(button(music, "Play or pause", side, 96, centre, bh, () -> key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)), R.drawable.ic_play, (centre - 92) / 2, bh / 2 - 46, 92, p.accent);
        next = icon(button(music, "Next song", side + centre, 96, side, bh, () -> key(KeyEvent.KEYCODE_MEDIA_NEXT)), R.drawable.ic_next, (side - 52) / 2, bh / 2 - 26, 52, p.accent);

        w = grid.at[Logic.MUTE][2];
        h = grid.at[Logic.MUTE][3];
        muteTile = panel(Logic.MUTE);
        FrameLayout m = button((ViewGroup) muteTile, "Mute", 0, 0, w, h, this::mute);
        muteIcon = icon(m, R.drawable.ic_sound, w / 2 - 86, h / 2 - 30, 60, p.ink);
        muteText = text(m, "", w / 2 - 6, h / 2 - 25, w / 2, 50, 38, bold, p.ink, Gravity.START);

        FrameLayout apps = panel(Logic.APPS);
        appButton(apps, 0, Apps.VIDEOS, "YouTube", R.drawable.ic_youtube);
        appButton(apps, 1, Apps.MUSIC, "Music", R.drawable.ic_music);
        appButton(apps, 2, Apps.THIRD, fuelLog ? "Fuel log" : "EQ", fuelLog ? R.drawable.ic_pump : R.drawable.ic_eq);
        appButton(apps, 3, Apps.BLUETOOTH, "Bluetooth", R.drawable.ic_bluetooth);
        shortcut(apps, 4, "Light", R.drawable.ic_sun, () -> {
            // Johal, 30 Dec 2026: white mode removed completely —
            // the Light button toggles NaviBar blue <-> Classic
            // golden-on-black, nothing else.
            int cur = Store.prefs(this).getInt("theme", 1);
            Store.prefs(this).edit().putInt("theme", Logic.nextTheme(cur)).apply();
            rebuild();
        });
        shortcut(apps, 5, "All apps", R.drawable.ic_apps, () -> { if (sheet != null) closeSheet(); else openApps(); });

        if (oldRoot != null && oldRoot.getParent() == frame) frame.removeView(oldRoot);
        frame.addView(root, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (coverHeld && cover != null && welcomeAnim == null) {
            root.setVisibility(View.INVISIBLE);
            frame.setBackgroundColor(Color.BLACK);
            if (cover.getParent() != null) ((ViewGroup) cover.getParent()).removeView(cover);
            frame.addView(cover, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (welcomeAnim != null) {
            // A rebuild mid-animation (layout/insets change on cold
            // start, theme, resume) must not detach the animation or
            // resurrect the dashboard car: the animation car is the
            // only car on screen until it lands (Johal, 30 Dec 2026).
            gauge.hideCar(true);
            root.setVisibility(welcomeAnim.glideStarted() ? View.VISIBLE : View.INVISIBLE);
            if (!welcomeAnim.glideStarted()) frame.setBackgroundColor(Color.BLACK);
            welcomeAnim.setHomeBox(carHomeBox()); // landing follows resize/rebuild
            // NEVER remove/re-add a running animation here: the
            // detach recycled its bitmaps and stopped frame
            // decode, leaving a transparent intro on wake
            // (Johal v1.6.32). It is already a frame child.
            if (welcomeAnim.getParent() != frame) {
                if (welcomeAnim.getParent() != null)
                    ((ViewGroup) welcomeAnim.getParent()).removeView(welcomeAnim);
                frame.addView(welcomeAnim, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            welcomeAnim.setElevation(24f);
            welcomeAnim.bringToFront();
            removeCover();
            welcomeAnim.invalidate();
        }
        gauge.driving(movingNow(DriveService.trip.mode == Logic.Trip.DRIVE, DriveService.kmh), false);
        // Pre-built under the animation: no refresh stall mid-glide.
        if (welcomeAnim == null) { showCar(); showWeather(); showMedia(); showMute(); showAuto(); }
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
        String chosen = Store.prefs(this).getString("button " + slot, null);
        // EQ grid tile (as in Johal's Car Home photo): no app chosen for
        // the third slot, so it opens the vendor equalizer directly.
        if (slot == Apps.THIRD && !fuelLog && (chosen == null || Apps.builtin(chosen))) { openBuiltin(Apps.EQ); return; }
        String id = Apps.button(this, slot);
        if (id != null && Apps.pkg(id).equals(Apps.FUEL)) { openFuel(null); return; }
        if (id != null && go(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName.unflattenFromString(id)))) return;
        if (slot == Apps.BLUETOOTH && go(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return;
        chooseButton(slot, name);
    }

    /** EQ grid tile only: the vendor equalizer has no launcher icon,
        so it is opened by intent rather than as a listed app. */
    private void openBuiltin(String id) {
        Intent eq = Apps.equalizer(this);
        if (eq == null || !go(eq)) say("No equalizer found on this display");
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
        if (root == null || animRunning()) return;
        Logic.Trip t = DriveService.trip;
        boolean drive = t.mode == Logic.Trip.DRIVE;
        int limit = speedLimit();
        double v = Logic.dist(DriveService.kmh), kmpl = fuelLog ? fuel.kmpl() : 0, since = 0;
        boolean over = limit > 0 && v > limit;
        gauge.speed(v < 0 ? "--" : String.valueOf(Math.round(v)), v < 0 ? "no GPS signal" : over ? Logic.speedUnit() + ", limit " + limit : Logic.speedUnit(), over);
        gauge.driving(movingNow(drive, DriveService.kmh), visible);
        String tripKm = figure(Logic.dist(t.km), 1) + " " + Logic.distUnit(), minutes = t.minutes() + " min";

        if (fuelLog) {
            range.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(72));
            range.setTypeface(figures);
            since = fuel.has("as_of") ? DriveService.log(this).since(fuel.time("as_of")) : 0;
            double litres = fuel.litres(since);
            boolean cng = fuel.cng();
            boolean known = !Double.isNaN(litres);
            double km = known ? litres * kmpl : 0;
            boolean low = known && (kmpl > 0 ? km < 60 : litres < (cng ? 2 : 5));
            gauge.level(known ? Math.round(litres / fuel.tank() * 200) / 200.0 : 0, low, true);
            set(range, !known ? "--" : kmpl > 0 ? Math.round(Logic.dist(km)) + " " + Logic.distUnit() : Math.round(Logic.volume(litres, cng)) + " " + Logic.volumeUnit(cng));
            range.setTextColor(low ? p.warn : p.ink);
            set(rangeText, !known ? "Tap to add a refuel" : low ? (cng ? "Low CNG" : "Low fuel") + ", tap to find a station" : (fuel.num("litres_known") == 0 ? "or more of " : "of ") + (cng ? "CNG left" : "fuel left"));
            if (t.mode != Logic.Trip.READY) {
                stats(tripKm, "this trip", minutes, "time", kmpl > 0 ? figure(Logic.volume(t.km / kmpl, cng), 1) + " " + Logic.volumeUnit(cng) : "--", cng ? "CNG used" : "fuel used");
            } else {
                boolean service = fuel.has("service_km_left");
                double left = fuel.num("service_km_left") - since;
                stats(kmpl > 0 ? figure(Logic.economy(kmpl, cng), 1) : "--", Logic.economyUnit(cng),
                    fuel.has("month_fuel") ? Logic.money(fuel.text("currency"), fuel.num("month_fuel")) : "--", "this month",
                    service ? Math.abs(Math.round(Logic.dist(left))) + " " + Logic.distUnit() : "--", service && left < 0 ? "service late" : "to service");
            }
        } else {
            // Without Fuel log: date big with this trip's average speed under
            // it (Johal: the factory bar and status bar already show the time,
            // three clocks is overkill), and dots that follow the speed.
            gauge.level(drive && v > 0 ? Math.round(v / (Logic.units == Logic.METRIC ? 160 : 100) * Logic.DOTS) / (double) Logic.DOTS : 0, over, false);
            range.setTextColor(p.ink);
            range.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(40));
            range.setTypeface(bold);
            boolean set = Store.clockSet(this);
            java.time.ZonedDateTime now = java.time.Instant.ofEpochMilli(Store.now()).atZone(java.time.ZoneId.systemDefault());
            set(range, set ? now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH)) : "--");
            long mins = t.minutes();
            set(rangeText, mins > 0 && t.km > 0 ? "Avg. speed " + Math.round(Logic.dist(t.km) / (mins / 60.0)) + " " + Logic.speedUnit() : "Avg. speed --");
            long midnight = now.toLocalDate().atStartOfDay(now.getZone()).toInstant().toEpochMilli();
            Logic.DriveLog log = DriveService.log(this);
            String week = Math.round(Logic.dist(log.since(midnight - 6 * 86400000L))) + " " + Logic.distUnit();
            if (t.mode != Logic.Trip.READY) stats(tripKm, "this trip", minutes, "time", week, "last 7 days");
            else stats(Math.round(Logic.dist(log.since(midnight))) + " " + Logic.distUnit(), "today", week, "last 7 days", Math.round(Logic.dist(log.total)) + " " + Logic.distUnit(), "since installed");
        }
        long timer = Store.prefs(this).getLong("parked", 0);
        if (drive && timer != 0) { Store.prefs(this).edit().remove("parked").apply(); timer = 0; }
        if (drive) {
            row(0, "Fuel station", "Nearest on the map", R.drawable.ic_pump, false);
            row(1, "Parking", "Nearest on the map", R.drawable.ic_park, false);
            return;
        }
        if (timer != 0) {
            long gone = Store.now() - timer;
            row(0, gone < 0 ? "Parked" : "Parked " + Logic.timer(gone), "Tap to stop", R.drawable.ic_clock, false);
        } else if (t.mode == Logic.Trip.PARKED || !fuelLog) {
            row(0, "Parking timer", "Tap to start", R.drawable.ic_clock, false);
        } else {
            long zone = TimeZone.getDefault().getOffset(Store.now());
            String ago = fuel.has("last_fill") && Store.clockSet(this) ? Logic.ago(Store.now() + zone, fuel.time("last_fill") + zone) : "";
            row(0, "Log fuel", ago.isEmpty() ? "Add a refuel" : "Last filled " + ago, R.drawable.ic_pump, false);
        }
        String service = fuel.text("service_status"), paper = fuel.text("doc_status");
        if (!fuelLog) {
            row(1, "Fuel station", "Nearest on the map", R.drawable.ic_pump, false);
        } else if (!paper.isEmpty() && (!paper.equals("OK") || service.isEmpty() || service.equals("OK"))) {
            row(1, fuel.text("doc_title"), Logic.expiry((long) fuel.num("doc_days_left")), R.drawable.ic_paper, !paper.equals("OK"));
        } else if (!service.isEmpty()) {
            row(1, fuel.text("service_title"), service.equals("OVERDUE") ? "Overdue" : service.equals("DUE_SOON") ? "Due soon" : "Not due yet", R.drawable.ic_car, !service.equals("OK"));
        } else {
            row(1, "Papers and service", "Add the dates in Fuel log", R.drawable.ic_paper, false);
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
        // Static cached weather is safe to paint during the initial build;
        // never redraw it while the intro owns the window.
        if (root == null || animRunning()) return;
        Weather w = weather;
        long age = w == null ? Long.MAX_VALUE : Math.max(0, Store.now() - w.at);
        // Until the clock is set, the age is unknown, so an old reading is not passed off as a new one.
        if (w == null || age > 2 * 3600000L || !Store.clockSet(this)) w = null;
        boolean known = w != null && w.aqi > 0, alert = w != null && w.sky.alert != null && age < 3600000L, old = w != null && age > 30 * 60000L;
        int band = known ? Logic.band(w.aqi, w.india ? Logic.AQI_TOP : Logic.US_TOP) : 0;
        String word = known ? (w.india ? Logic.AQI_WORD : Logic.US_WORD)[band] : "not known";
        aqiStripe.setBackgroundColor(known ? Logic.AQI_COLOUR[band] : p.line);
        set(aqi, known ? String.valueOf(w.aqi) : "--");
        set(aqiWord, "AQI " + word);
        wxPanel.setBackgroundColor(alert ? p.warn : Color.TRANSPARENT);
        boolean small = w == null || alert;
        ((FrameLayout.LayoutParams) wxTitle.getLayoutParams()).topMargin = px(wxTop + (small ? 24 : 16));
        wxTitle.getLayoutParams().height = px(small ? 34 : 48);
        wxTitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(small ? 26 : 46));
        wxTitle.setText(w == null ? "Weather" : alert ? w.sky.alert : Logic.deg(w.temp));
        wxText.setText(w == null ? (fetching ? "Loading" : !located() && !Store.prefs(this).contains("lat") ? "Needs location" : "No internet") : old && !alert ? age / 60000 + " min ago" : w.sky.alert != null && !alert ? "" : w.sky.text);
        wxTitle.setTextColor(alert ? p.warnInk : p.ink);
        wxText.setTextColor(alert ? p.warnInk : p.soft);
        wxIcon.setImageResource(drawable(w == null ? "offline" : w.sky.icon));
        tint(wxIcon, alert ? p.warnInk : p.accent);
        weatherTile.setContentDescription((known ? "Air quality " + w.aqi + ", " + word : "Air quality not known") + ". " + wxTitle.getText() + ", " + wxText.getText());
    }

    private void showMedia() {
        if (root == null || media == null || animRunning()) return;
        if (introOwnsStartup()) {
            // Seed the newly built home tile from local state only.
            // Avoid MediaSession/Bluetooth IPC until after the intro.
            if (song.getText().length() == 0) {
                set(song, media.allowed ? "Nothing playing" : "Show song names");
                set(songState, media.allowed ? "Play music in any app" : "Tap to allow");
            }
            return;
        }
        MediaController m = media.allowed ? media.current() : null;
        boolean on = SystemClock.elapsedRealtime() < playOverrideUntil ? playOverride : Media.playingNow(this, m);
        if (!media.allowed) {
            set(song, "Show song names");
            set(songState, "Tap to allow");
        } else if (m == null) {
            set(song, "Nothing playing");
            set(songState, media.lastApp().isEmpty() ? "Play music in any app" : "Play opens " + Apps.name(this, media.lastApp()));
        } else {
            Media.Meta meta = Media.meta(this, m, false); // one session, one read, no field mixing
            String title = meta.title, app = Apps.name(this, m.getPackageName());
            set(song, title == null ? (meta.awaitingTitle ? "Song info updating" : app) : title);
            set(songState, (muted ? "Muted in " : on ? "Playing in " : "Paused in ") + app);
        }
        play.setImageResource(on && !muted ? R.drawable.ic_pause : R.drawable.ic_play);
        // v2: prev/next stay bright whenever a session exists; media-key fallbacks can
        // skip even when the session does not advertise skip actions.
        tint(prev, !media.allowed || m != null ? p.accent : p.line);
        tint(next, !media.allowed || m != null ? p.accent : p.line);
    }

    private void showMute() {
        if (root == null) return;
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
        if (introOwnsStartup()) {
            if (!animRunning() && autoText != null && autoText.getText().length() == 0)
                set(autoText, "Tap to open");
            return;
        }
        boolean ours = Auto.app(this).equals(Auto.APP);
        if (visible && Install.message != null) { Toast.makeText(this, Install.message, Toast.LENGTH_LONG).show(); Install.message = null; }
        if (visible && Install.question != null) {
            // Not while Android installs it, because a second yes would break that. An older question must close first, or Android shows that one again.
            if (!Install.running(this, Install.asksFor)
                    && go(Install.question.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))) {
                Install.asked = SystemClock.elapsedRealtime();
                Install.question = null; // only after it actually launched
            }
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
        // Johal, 31 Dec 2026: tapping the music widget opens Luna's
        // own full-screen player; the widget buttons still control
        // playback directly.
        go(new Intent(this, MusicActivity.class));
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
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            // Optimistic icon: Bluetooth state can lag/stay NONE,
            // so flip at once and reconcile after 2.5s.
            playOverride = !Media.playingNow(this, media.allowed ? media.current() : null);
            playOverrideUntil = SystemClock.elapsedRealtime() + 2500;
            showMedia();
            main.postDelayed(this::showMedia, 2600);
        }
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
        Intent i = new Intent(Intent.ACTION_MAIN).setComponent(new ComponentName(Apps.FUEL, "app.fuellog.MainActivity")).putExtra("dark", true);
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
            LocationManager lm = getSystemService(LocationManager.class);
            if (lm != null) {
                for (String provider : new String[] {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                        LocationManager.FUSED_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
                    try {
                        Location candidate = lm.getLastKnownLocation(provider);
                        if (candidate != null && (l == null || candidate.getElapsedRealtimeNanos() > l.getElapsedRealtimeNanos())) l = candidate;
                    } catch (RuntimeException ignored) { /* Provider/permission unavailable; try the next. */ }
                }
            }
            if (l == null || SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() > 60_000_000_000L) say(located() ? "No GPS signal here. Try again outside" : "Allow location in Settings first");
            else savePlace(name, String.format(Locale.ROOT, "%.6f,%.6f", l.getLatitude(), l.getLongitude()));
        });
        choice(s, 240, "Use my maps app", "Searches for the place you saved there as " + name, R.drawable.ic_maps, () -> savePlace(name, name));
    }

    private void choice(FrameLayout in, int y, String title, String sub, int icon, Runnable tap) {
        int w = grid.at[Logic.SHEET][2];
        FrameLayout b = button(in, title, 0, y, w, 140, tap);
        text(b, title, 32, 32, w - 180, 42, 34, bold, p.ink, Gravity.START);
        boolean twoLines = sub.contains("\n");
        TextView subView = text(b, sub, 32, twoLines ? 72 : 76, w - 180, twoLines ? 56 : 30, 24, medium, p.soft, Gravity.START);
        if (twoLines) { subView.setSingleLine(false); subView.setMaxLines(2); }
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
        appsText.setText("All apps");
        appsIcon.setImageResource(R.drawable.ic_apps);
    }

    private void openWeather() {
        if (weather == null || Store.now() - weather.at > 2 * 3600000L) {
            nextWeather = 0;
            say(place() == null ? "Allow location in Settings to see the weather here" : "Needs internet. Trying again");
            return;
        }
        FrameLayout s = openSheet("Next few hours");
        int n = weather.hours.length;
        if (n == 0) { say("Hourly weather not available yet"); return; }
        int all = grid.at[Logic.SHEET][2], h = grid.at[Logic.SHEET][3], top = 98 + (h - 98 - 420) / 2;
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

    /** The music shortcut and Intro diagnostic both open the same category list. */
    private void openDiag() { openDiagnosticSection(Logic.DIAG_METADATA); }
    private void openIntroDiag() {
        FrameLayout s=openSheet("Diagnostics");
        int w=grid.at[Logic.SHEET][2],h=grid.at[Logic.SHEET][3];
        ScrollView scroll=new ScrollView(this); FrameLayout list=new FrameLayout(this);scroll.addView(list);
        int y=0;
        for(int i=0;i<Logic.DIAG_TITLES.length;i++){
            final int cat=i;
            FrameLayout row=button(list,Logic.DIAG_TITLES[i],0,y,w,88,()->openDiagnosticSection(cat));
            text(row,Logic.DIAG_TITLES[i],32,0,w-200,88,31,bold,p.ink,Gravity.START);
            text(row,Diag.count(i)+" entries  ›",w-245,0,210,88,23,medium,p.accent,Gravity.END);
            line(list,0,y+88,w,2);y+=90;
        }
        list.setMinimumHeight(px(y));
        put(s,scroll,0,98,w,h-98);
    }
    private void openDiagnosticSection(int cat) {
        FrameLayout s=openSheet("Diagnostics");
        int w=grid.at[Logic.SHEET][2],h=grid.at[Logic.SHEET][3];
        FrameLayout back=button(s,"Back to diagnostic sections",0,98,230,72,this::openIntroDiag);
        text(back,"‹ Sections",24,0,200,72,26,bold,p.accent,Gravity.START);
        text(s,Logic.DIAG_TITLES[cat],240,98,w-405,72,28,bold,p.ink,Gravity.START);
        FrameLayout refresh=button(s,"Refresh diagnostic",w-155,98,155,72,()->openDiagnosticSection(cat));
        text(refresh,"Refresh",0,0,145,72,24,medium,p.accent,Gravity.END);
        line(s,0,170,w,2);
        ScrollView scroll=new ScrollView(this); TextView t=new TextView(this);
        String extra="";
        if(cat==Logic.DIAG_INTRO) extra=Store.prefs(this).getString("intro diag","No intro finished yet on this version.")+"\n\n"+
                Store.prefs(this).getString("texture test result","Video test not run yet.")+"\n\n";
        if(cat==Logic.DIAG_SYSTEM) extra=DriveService.diag()+"\n\n";
        t.setText("Version "+Install.version(this)+" • "+Diag.count(cat)+" entries\n\n"+extra+Diag.sectionText(cat));
        t.setTextSize(19);t.setTypeface(android.graphics.Typeface.MONOSPACE);t.setTextColor(p.ink);
        t.setPadding(px(32),px(16),px(32),px(32));scroll.addView(t);put(s,scroll,0,172,w,h-172);
        if(cat!=Logic.DIAG_INTRO)scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---- Settings, which is also the first thing a new user sees ----
    private int settingY;

    /** Grouped sections (Johal, 30 Dec 2026): the intro sound rows
        looked scattered among unrelated rows. Welcome intro first,
        all of it together — animation, chime, voice, background
        music, interval — then Appearance, Driving, System. */
    private void section(FrameLayout in, String title) {
        int w = grid.at[Logic.SHEET][2], y = settingY;
        TextView t = text(in, title.toUpperCase(Locale.ROOT), 32, y + 22, w - 64, 34, 22, bold, p.accent, Gravity.START);
        t.setLetterSpacing(0.14f);
        line(in, 32, y + 62, w - 64, 2);
        settingY += 70;
    }

    private void openSettings() {
        ScrollView old = sheet == null || !"Settings".equals(sheetName) ? null : sheet.findViewWithTag("list");
        int at = old == null ? 0 : old.getScrollY();
        FrameLayout s = openSheet("Settings"), list = new FrameLayout(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setTag("list");
        scroll.addView(list);
        settingY = 0;

        // ---- Welcome intro: six rows, nothing scattered (v1.3.0;
        // Preview row added v1.6.24 at Johal's request) ----
        section(list, Logic.SETTINGS_SECTIONS[0]);
        int introStyle = Logic.introStyle(Store.prefs(this).getInt("intro style", Logic.INTRO_CURRENT));
        setting(list, "Intro style", "Original OG · Vanish video", Logic.INTRO_STYLES[introStyle], () -> {
            Store.prefs(this).edit().putInt("intro style", Logic.nextIntroStyle(introStyle)).apply();
            openSettings();
        });
        setting(list, "Preview welcome intro",
                "Play " + Logic.INTRO_STYLES[introStyle] + " now — full sound, tap to skip",
                "Play", () -> {
            // Explicit tap = he wants to hear it: clear a deliberate
            // mute first, or the preview would play silent (the
            // audio layer refuses to sound while muted).
            if (muted) mute(); // toggle: abandons mute focus, restores volume
            // showWelcomeAnim closes this sheet as the intro
            // attaches over the dashboard; tap skips, and the
            // duplicate protection is untouched (Welcome.preview).
            Welcome.preview(getApplicationContext());
        });
        setting(list, "TextureView video test",
                "Experimental Vanish video — hotspot on first run, tap to exit",
                "Play", () -> startActivity(new Intent(this, TextureTestActivity.class)));
        setting(list, "Vanish fallback frames",
                IntroPack.ready(this, Logic.INTRO_VANISH)
                        ? "HQ backup frames (1280\u00d7800) if video decoder fails"
                        : "Optional HQ backup frames (hotspot on)",
                IntroPack.statusLabel(this), () -> {
            IntroPack.ensureAsync(getApplicationContext());
            say(IntroPack.ready(this, Logic.INTRO_VANISH)
                    ? "Crystal-clear frames already downloaded"
                    : "Downloading crystal-clear frames \u2014 keep hotspot on");
            main.postDelayed(() -> { if (sheet != null && "Settings".equals(sheetName)) openSettings(); }, 4000);
        });
        int sound = Welcome.soundChoice(this);
        int voiceChoice = Welcome.choice(this);
        setting(list, "Welcome sound", voiceChoice == Welcome.OFF
                ? "Music only — no voice"
                : "Chime with the S logo + background music, or music only", Logic.WELCOME_SOUNDS[sound], () -> {
            Store.prefs(this).edit().putInt("welcome sound", Logic.nextWelcomeSound(sound)).commit(); // commit: ignition power cut must not revert it (v1.6.35)
            openSettings();
        });
        setting(list, "Welcome voice", "Off: music only · System: voice + music", new String[] {"Off", "System"}[Welcome.choice(this)], this::openVoice);
        setting(list, "Welcome interval", "Screen must be off at least this long", Welcome.intervalLabel(this), () -> {
            String[] labels=new String[Welcome.INTERVALS.length]; int selected=0;
            for (int i=0;i<labels.length;i++) {
                int min=Welcome.INTERVALS[i];
                labels[i]=min==0?"None":min==60?"1 hour":min+" min";
                if(min==Welcome.intervalMinutes(this))selected=i;
            }
            new android.app.AlertDialog.Builder(this).setTitle("Welcome interval")
                    .setSingleChoiceItems(labels,selected,(dialog,which)->{
                        Store.prefs(this).edit().putInt("welcome interval", Welcome.INTERVALS[which]).commit();
                        dialog.dismiss(); openSettings();
                    }).setNegativeButton("Cancel",null).show();
        });
        setting(list, "Intro diagnostic", "Separate logs for intro, music, wake, GPS and system", "Open", this::openIntroDiag);

        // ---- Music ----
        section(list, Logic.SETTINGS_SECTIONS[2]);
        boolean dancing = Store.prefs(this).getBoolean("dancing bars", true);
        setting(list, "Dancing bars", "Bars and waves move with the music", dancing ? "On" : "Off", () -> {
            Store.prefs(this).edit().putBoolean("dancing bars", !dancing)
                    .putBoolean("visualizer asked v3", false).apply();
            if (!dancing) askDancingPermission(); else openSettings();
        });
        boolean micWaves = Store.prefs(this).getBoolean("mic waves", true);
        setting(list, "Mic waves", "Mic fallback where supported; bypassed on Topway Bluetooth", micWaves ? "On" : "Off", () -> {
            Store.prefs(this).edit().putBoolean("mic waves", !micWaves).apply();
            openSettings();
        });

        // ---- Driving ----
        section(list, Logic.SETTINGS_SECTIONS[3]);
        setting(list, "Units", "Fuel log itself always uses km, litres and kg", Logic.UNITS[Logic.units], () -> {
            Logic.units = (Logic.units + 1) % Logic.UNITS.length;
            int oldLimit = speedLimit();
            int newLimit = oldLimit == 0 ? 0 : Logic.units == Logic.METRIC
                    ? Math.round(oldLimit * 1.609f / 10) * 10 : Math.round(oldLimit / 1.609f / 10) * 10;
            Store.prefs(this).edit().putInt("units", Logic.units).putBoolean("units chosen", true)
                    .putInt("limit", newLimit).putInt("overspeed", newLimit).apply();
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
        String maps = Apps.maps(this);
        setting(list, "Maps app", "Used by Map, Work, Home and nearby places", maps == null ? "Choose" : Apps.name(this, maps), () -> openPicker("Maps app", a -> {
            Store.prefs(this).edit().putString("maps", Apps.pkg(a.id)).apply();
            build();
            fitTag();
            openSettings();
        }));
        setting(list, "Trip history", "Each drive: when, how long, how far", "Open", this::openTripHistory);

        // ---- System ----
        section(list, Logic.SETTINGS_SECTIONS[4]);
        setting(list, "Location", preciseLocated() ? "Precise GPS for speed, distance and weather"
                : located() ? "Approximate only. Tap for precise GPS" : "For speed, distance and local weather",
                preciseLocated() ? "On" : located() ? "Approximate" : "Allow", () -> {
            asked = SystemClock.elapsedRealtime();
            if (!preciseLocated()) requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
        });
        setting(list, "Song names", "Reads matching media notification song info only", media.allowed ? "On" : "Allow", this::allowSongs);
        android.content.pm.ResolveInfo home = getPackageManager().resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        boolean isHome = home != null && home.activityInfo.packageName.equals(getPackageName());
        setting(list, "Home screen", "Open Luna Drive when the display starts", isHome ? "On" : "Choose", () -> { if (!go(new Intent(Settings.ACTION_HOME_SETTINGS)) && !go(new Intent(Settings.ACTION_SETTINGS))) say("Press the home button and choose Luna Drive"); });
        setting(list, Auto.NAME, "Maps, music and calls from an Android phone", Auto.on(this) ? "On" : "Set up", this::openAuto);
        updateValue = setting(list, "Update Luna Drive", "Version " + Install.version(this) + ". Gets the newest from GitHub", updateValue(), () -> Install.start(this, getPackageName()));
        setting(list, "Music diagnostics", "Song metadata and playback timing logs", "Open", this::openDiag);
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

    private void openVoice() {
        FrameLayout s = openSheet("Welcome voice");
        choice(s, 98, "Off", "No voice — background music only", R.drawable.ic_muted, () -> voice(Welcome.OFF));
        choice(s, 240, "System voice", "\u201c" + Welcome.LINE.replace(". ", ".\n") + "\u201d", R.drawable.ic_sound, () -> voice(Welcome.SPOKEN));
    }

    private void voice(int choice) {
        Store.prefs(this).edit().putInt("voice", choice).commit();
        openSettings();
        if (!muted) Welcome.play(getApplicationContext(), () -> say("This display has no voice installed"));
    }

    private void openAbout() {
        FrameLayout s = openSheet("About and privacy");
        int w = grid.at[Logic.SHEET][2];
        String[] lines = {
            "Luna Drive has no account, no ads and no tracking. Your trips, places and settings stay on this display.",
            "For weather, your position to about 1 km goes to Open-Meteo.com.",
            "Work, Home and nearby places open in your maps app, which then knows where you go.",
            "Only Update and Install contact GitHub, when you tap them.",
            "Notification access reads only media-session song information and matching media notification title/artist. Other notification text is not read or saved.",
            "Weather and air quality data by Open-Meteo.com, licence CC BY 4.0.",
            "Speed comes from GPS. Trust your car's own speedometer.",
            "Open Headunit, by Andr\u00e9 Rinas (AGPL-3.0), shows Android Auto. Google made or approved neither app.",
        };
        TextView t = text(s, TextUtils.join("\n\n", lines), 32, 120, w - 64, grid.at[Logic.SHEET][3] - 140, 23, medium, p.ink, Gravity.START);
        t.setSingleLine(false);
        t.setGravity(Gravity.TOP | Gravity.START);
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
