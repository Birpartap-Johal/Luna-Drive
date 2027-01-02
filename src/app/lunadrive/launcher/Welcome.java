package app.lunadrive.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.PowerManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

/** An optional greeting. Johal's spec: it plays EVERY time the screen turns on
    (wake from off), however short the stop, and on a genuine cold boot. It must
    never play while navigating around with the screen already on.

    v6 fix: earlier builds also greeted on activity start, unlock, power events
    and some resumes, so it fired mid-navigation.
    v8 fix: v6 required a recorded screen-off before it would greet on
    screen-on. If the process was dead/frozen when ignition went off (common
    on head units: power cut, no clean SCREEN_OFF), no arm was recorded and
    every later screen-on was ignored — the welcome "stopped working", and
    nothing brought Luna Drive to the front on wake either, so it only appeared
    after a button press. Now a genuine ACTION_SCREEN_ON always greets (that
    broadcast only fires on wake, never while navigating with the screen on)
    and brings HomeActivity to the front if Luna Drive is the default home app.
    The recorded screen-off is still used for the resume/start fallback and
    for logging how long the screen was off. BOOT_COMPLETED (Boot.java)
    covers a full reboot. Every arm/greeting/suppression/front-bring is
    logged to diagnostics; no pop-ups. */
final class Welcome {
    /** v1.6.45 (Johal: music muffled like in-call ducking):
        MediaPlayer.create() leaves default attrs; on the Topway
        unit that can route/duck like a call. Every welcome
        player is built explicitly as USAGE_MEDIA /
        CONTENT_TYPE_MUSIC so it plays on the music path at
        full fidelity. */
    static MediaPlayer createMediaPlayer(Context c, int res) {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            AssetFileDescriptor afd = c.getResources().openRawResourceFd(res);
            if (afd == null) { mp.release(); return null; }
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mp.prepare();
            return mp;
        } catch (Exception e) {
            Diag.log("Welcome createMediaPlayer failed: " + e);
            try { mp.release(); } catch (RuntimeException ignored) {}
            return null;
        }
    }
    static final int OFF = 0, SPOKEN = 1; // own recording removed v1.6.30 (Johal)
    /** Exact words of the bundled system voice (res/raw/welcome_voice.mp3,
        transcribed v1.3.4 after Johal spotted the settings subtitle quoting
        a different line). Settings subtitle and the TTS fallback both use
        this, so the three can never drift apart again. */
    static final String LINE = "Welcome to Suzuki Swift. Please fasten your seatbelt, drive safely.";
    private static BroadcastReceiver screen;
    /** Set (elapsedRealtime) when a genuine screen-off is seen; consumed by the
        next screen-on. A new key name, so a stale flag left by v5's power-event
        triggers cannot cause one last spurious greeting after updating. */
    private static final String ARMED = "screen off armed";
    private static final String ARMED_WALL = "screen off wall";
    private static final String ARMED_BOOT = "screen off boot";
    /** Anti-double-play guard, persisted so it survives process death.
        v9 fix: after sitting overnight the unit cold-boots, so SCREEN_ON,
        BOOT_COMPLETED and activity-start can each greet, seconds apart and
        sometimes in different processes — the old 2s in-memory guard let
        two through. 60s covers a whole boot sequence. A genuine recorded
        screen-off clears the guard (see arm), so Johal's spec — greet on
        every wake, however short the stop — still holds. */
    private static final String LAST_GREET = "last greet elapsed";
    private static final String LAST_GREET_BOOT = "last greet boot";
    private static long lastScreenOn = -1;
    private static long lastScreenOff = -1;
    /** v1.6.37 wake state machine. The dynamic SCREEN_ON receiver
        dies with the process, and vendor sleep can freeze it, so a
        long screen-off could wake with NO trigger at all (Johal:
        guard removal changed nothing — wrong door). Polling
        PowerManager from the sticky DriveService + resume paths
        is the backstop; this state dedupes the paths so one wake
        greets once, while a recorded dark after a greet re-arms. */
    private static Boolean lastInteractive;
    private static long wakeHandledAt = -1;
    private static final String DECISION = "last wake decision";
    static String lastDecision(Context c) {
        return Store.prefs(c).getString(DECISION, "No wake seen yet");
    }
    private static void decision(Context app, String d) {
        Store.prefs(app).edit().putString(DECISION, d).commit();
        Diag.log("Wake decision: " + d);
    }
    /** True if this wake was already handled by another path and
        no dark screen has been recorded since. */
    private static synchronized boolean wakeAlreadyHandled(long now) {
        return wakeHandledAt > 0 && now - wakeHandledAt < Logic.DUP_CLAIM_MS
                && lastScreenOff <= wakeHandledAt
                && (appCtx == null || Store.prefs(appCtx).getLong(ARMED, 0) == 0);
    }
    private static Context appCtx;
    /** True if a screen-off was seen after t (elapsedRealtime). Lets
        HomeActivity tell a wake resume (cover must wait for the
        greeting) from a quick app-switch return (uncover at once). */
    static boolean screenOffSince(long t) { return lastScreenOff > t; }
    /** When greet/suppress was last decided; lets HomeActivity stop
        holding the cover once a wake greeting is known suppressed
        (interval/muted) instead of waiting out the grace. */
    private static long greetDecidedAt = -1;
    static boolean greetDecidedSince(long t) { return greetDecidedAt > t; }
    static boolean darkAfterDecision() { return lastScreenOff > greetDecidedAt; }
    /** HomeActivity re-decides the dark cover the moment a greeting
        is decided/suppressed; without this a suppressed wake sat
        black for the whole 8s cover grace (Johal, v1.6.7). */
    static Runnable decidedListener;
    private static void markDecided() {
        greetDecidedAt = SystemClock.elapsedRealtime();
        Runnable r = decidedListener;
        if (r != null) new Handler(Looper.getMainLooper()).post(r);
    }
    /** One-line intro trace (v1.2.5): cover/anim/audio events with
        elapsed offsets, flushed as a single Diag line at animation
        finish or uncover — Diag.log commits prefs synchronously, so
        logging each event live would stall the very frames being
        measured. */
    private static final StringBuilder TRACE = new StringBuilder();
    private static long traceT0 = -1;
    static synchronized void trace(String event) {
        long now = SystemClock.elapsedRealtime();
        if (traceT0 < 0 || now - traceT0 > 60000) { TRACE.setLength(0); traceT0 = now; }
        if (TRACE.length() > 400) return;
        if (TRACE.length() > 0) TRACE.append(' ');
        TRACE.append(event).append('@').append(now - traceT0);
    }
    static synchronized String drainTrace() {
        String s = TRACE.toString();
        TRACE.setLength(0);
        traceT0 = -1;
        return s;
    }
    /** HomeActivity registers this to show the welcome animation. */
    static Runnable animListener;
    /** v1.6.44: intro playing until this elapsedRealtime; GPS watchdog/save defer. */
    static volatile long introBusyUntil;
    static boolean introBusy() { return SystemClock.elapsedRealtime() < introBusyUntil; }
    /** Defaults: longer chime, animation, voice and (v1.2.7, the
        intro bed now exists) background music all ON. Existing
        installs are switched on once by migrateV127. */
    static boolean pref(Context c, String k) {
        return Store.prefs(c).getBoolean(k, true);
    }
    static int soundChoice(Context c) {
        return Logic.welcomeSound(Store.prefs(c).getInt("welcome sound", Logic.SOUND_CHIME_MUSIC));
    }
    /** Effective welcome sound incl. voice mode (voice Off
        forces Music only). Gates S-logo chime only, not supplied video audio. */
    static int effectiveSound(Context c) {
        return Logic.effectiveWelcomeSound(soundChoice(c), choice(c));
    }
    /** v1.3.0 migration, run before ANY greeting can read prefs
        (boot receiver included): old chime/music/anim switches
        become the Welcome sound toggle; animation always on. */
    static synchronized void migrate(Context c) {
        Context app = c.getApplicationContext();
        // v1.6.59 (Johal): S loading/shine music removed completely.
        if (Store.prefs(app).contains("logo shine sound"))
            Store.prefs(app).edit().remove("logo shine sound").commit();
        // v1.6.36 (Johal): guard feature removed completely.
        if (Store.prefs(app).contains("double intro guard")
                || Store.prefs(app).contains("guard interval")) {
            Store.prefs(app).edit().remove("double intro guard")
                    .remove("guard interval").commit();
        }
        if (Store.prefs(app).getInt("voice", SPOKEN) == 2) {
            Store.prefs(app).edit().putInt("voice", SPOKEN).commit();
            Diag.init(app);
            Diag.log("Luna Drive v1.6.30: own recording removed, voice=System");
        }
        if (Store.prefs(app).getBoolean("v130", false)) return;
        boolean chime = pref(app, "welcome chime"), music = pref(app, "welcome music");
        int sound = Store.prefs(app).contains("welcome sound") ? soundChoice(app) : Logic.migratedWelcomeSound(chime, music);
        Store.prefs(app).edit().putInt("welcome sound", sound)
                .putBoolean("welcome anim", true)
                .remove("welcome chime").remove("welcome music")
                .putBoolean("v130", true).commit();
        Diag.init(app);
        Diag.log("Luna Drive v1.3.0: welcome sound=" + Logic.WELCOME_SOUNDS[sound]);
    }

    /** Superseded in v1.2.0: the longer Car Home chime is wanted again;
        HomeActivity.migrateV120 sets the toggles once. Kept as a no-op
        so old call sites stay harmless. */
    static void migrateIntroSound(Context c) {}

    /** Pending welcome animation (elapsedRealtime of the greeting, -1 =
        none). v1.0.3 fix: the greeting can fire before HomeActivity exists
        (boot receiver), before it is resumed, or before first layout —
        previously the animation was silently dropped or wiped by the
        first build(), so Johal only ever saw a static picture. Now the
        greeting records a pending animation and HomeActivity consumes it
        once resumed AND laid out. Expires so a stale greeting never
        animates minutes later mid-drive. */
    private static volatile long pendingAnimAt = -1;
    private static final long ANIM_EXPIRY = 20000;
    static void requestAnim() { pendingAnimAt = SystemClock.elapsedRealtime(); }
    static boolean hasPendingAnim() {
        if (pendingAnimAt < 0) return false;
        if (SystemClock.elapsedRealtime() - pendingAnimAt > ANIM_EXPIRY) { pendingAnimAt = -1; return false; }
        return true;
    }
    static boolean consumePendingAnim() {
        boolean had = hasPendingAnim();
        pendingAnimAt = -1;
        return had;
    }
    /** A recorded screen-off is waiting: the next resume/screen-on
        will greet, so HomeActivity holds its dark cover (no home
        flash before the animation, Johal v1.2.1). */
    static boolean armed(Context c) { return Store.prefs(c).getLong(ARMED, 0) != 0; }
    private Welcome() {}

    static int choice(Context c) {
        // Saved 2 = own recording (removed v1.6.30) -> System.
        return Logic.voiceChoice(Store.prefs(c).getInt("voice", SPOKEN));
    }

    /** Johal's welcome interval: minimum minutes the screen must have been
        off before the greeting plays. 0 = None (every wake, his old spec). */
    static final int[] INTERVALS = Logic.WELCOME_INTERVALS;
    static int intervalMinutes(Context c) {
        int m = Store.prefs(c).getInt("welcome interval", 0);
        return Logic.welcomeInterval(m);
    }
    static String intervalLabel(Context c) {
        int m = intervalMinutes(c);
        return m == 0 ? "None" : m == 60 ? "1 hour" : m + " min";
    }
    /** True if this wake may greet under the interval. awayMs < 0 means the
        off duration is unknown (screen-off missed while process was dead):
        greet only when interval is None, otherwise stay silent rather than
        greeting on every short stop. Cold boot also requires recorded off time. */
    private static boolean intervalAllows(Context c, long awayMs, String why) {
        int m = intervalMinutes(c);
        if (Logic.welcomeIntervalAllows(m, awayMs)) return true;
        decision(c, "Suppressed by Welcome interval " + m + " min (off "
                + (awayMs < 0 ? "unknown" : (awayMs / 1000) + "s") + ") — " + why);
        markDecided();
        return false;
    }

    private static int bootCount(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }
    private static long recordedOffDuration(Context c) {
        android.content.SharedPreferences p = Store.prefs(c);
        int boot = bootCount(c);
        int offBoot = p.getInt(ARMED_BOOT, p.getInt("boot", -1));
        return Logic.screenOffDuration(p.getLong(ARMED, 0), p.getLong(ARMED_WALL, 0), offBoot,
                SystemClock.elapsedRealtime(), System.currentTimeMillis(), boot);
    }
    private static void clearArm(Context c) {
        Store.prefs(c).edit().remove(ARMED).remove(ARMED_WALL).remove(ARMED_BOOT).commit();
    }

    /** Activity created. Greets only for a genuine cold boot (new boot count,
        within three minutes of booting, as upstream did) or if a screen-off was
        recorded and the screen is already back on (process was dead for the
        screen-on broadcast). Recreating the activity while navigating, with the
        screen on throughout, does not greet. */
    static void maybe(Context c) {
        Context app = c.getApplicationContext();
        Diag.init(app);
        migrate(app);
        migrateIntroSound(app);
        watch(app); // Re-register if the process/activity was recreated.
        // Clear v5 trigger state so it can never fire under the new rules.
        Store.prefs(app).edit().remove("screen off").remove("paused at")
                .remove("paused plugged").remove("welcome at").apply();
        int boot = Settings.Global.getInt(app.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        boolean newBoot = Store.prefs(app).getInt("boot", -1) != boot;
        if (newBoot && !Store.prefs(app).contains(ARMED_BOOT)) clearArm(app); // old elapsed-only record cannot survive reboot
        Store.prefs(app).edit().putInt("boot", boot).apply();
        if (newBoot) {
            if (SystemClock.elapsedRealtime() <= 180000) { greet(app, "cold boot", true); return; }
        }
        if (!consumeArm(app, "start after screen off")) pollScreenState(app, "activity start");
    }

    /** Watch for the display sleeping and waking. Safe to call again. The
        receiver stays registered for the life of the process (not unregistered
        when the activity is destroyed), so a wake is still seen if Android
        tore the home activity down while another app was in front. */
    static void watch(Context c) {
        if (screen != null) return;
        final Context app = c.getApplicationContext();
        appCtx = app;
        Diag.init(app);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                String a = i.getAction();
                if (Intent.ACTION_SCREEN_OFF.equals(a)) {
                    arm(app, "screen off");
                } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                    onScreenOn(app);
                } else if (Intent.ACTION_USER_PRESENT.equals(a)) {
                    onUserPresent(app);
                } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
                    Diag.log("Welcome: power connected (ignition?)");
                    // Only act if this is part of a wake (screen just came on);
                    // plugging in while navigating another app must not yank
                    // Luna Drive to the front.
                    long now = SystemClock.elapsedRealtime();
                    if (lastScreenOn >= 0 && now - lastScreenOn < 15000) bringFront(app, "power connected just after wake");
                } else if (Intent.ACTION_POWER_DISCONNECTED.equals(a)) {
                    Diag.log("Welcome: power disconnected");
                }
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        try {
            app.registerReceiver(r, f);
            screen = r;
            Diag.log("Welcome: screen receiver registered, default home=" + defaultHome(app));
        } catch (RuntimeException e) {
            screen = null; // Next maybe()/resumed() will retry.
            Diag.log("Welcome: receiver registration failed: " + e);
        }
    }

    /** Genuine wake. Always greet (even if the screen-off was missed while
        the process was dead) and come to the front. This broadcast never
        fires while navigating with the screen already on. */
    private static void onScreenOn(Context app) {
        appCtx = app;
        long nowOn = SystemClock.elapsedRealtime();
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            Diag.log("Welcome: ignored SCREEN_ON while still dark — waiting for wake poll");
            return;
        }
        lastInteractive = Boolean.TRUE;
        if (wakeAlreadyHandled(nowOn)) {
            decision(app, "SCREEN_ON duplicate of wake already handled "
                    + ((nowOn - wakeHandledAt) / 1000) + "s ago — single intro kept");
            bringFront(app, "screen on (duplicate)");
            return;
        }
        lastScreenOn = nowOn;
        trace("screen-on");
        long awayMs = recordedOffDuration(app);
        clearArm(app);
        String why = awayMs >= 0 ? "screen on, off " + (awayMs / 1000) + "s"
                : "screen on, no reliable screen-off recorded";
        // A second SCREEN_ON alone is not proof of a new sleep.
        // Keep unknown duration unknown, even when notifications arrive late.
        armStopToken++; // wake: cancel arm()'s delayed intro stop
        stopAudioFromLongSleep(awayMs);
        wakeHandledAt = nowOn;
        decision(app, "SCREEN_ON received — " + why + ", interval "
                + intervalLabel(app));
        if (intervalAllows(app, awayMs, why)) greet(app, why, false, awayMs);
        bringFront(app, "screen on");
    }

    /** Unlock/user-present: some vendor sleeps deliver this but
        not SCREEN_ON. Only greet with dark evidence, so unlocking
        during navigation never fires the intro. */
    private static void onUserPresent(Context app) {
        appCtx = app;
        long now = SystemClock.elapsedRealtime();
        lastInteractive = Boolean.TRUE;
        if (wakeAlreadyHandled(now)) return;
        if (Store.prefs(app).getLong(ARMED, 0) != 0 || lastScreenOff > wakeHandledAt) {
            decision(app, "USER_PRESENT with recorded screen-off — greeting");
            onScreenOn(app);
        } else {
            decision(app, "USER_PRESENT, no screen-off recorded — no intro (not a wake)");
        }
    }

    /** Backstop wake detector (v1.6.37), polled by the sticky
        DriveService every 2s and on resume/start. Catches wakes
        where SCREEN_ON was missed: process frozen/killed during
        a long off, vendor backlight sleep with no broadcast.
        Dark->light transition greets; light->light never does,
        so navigating with the screen on is safe. */
    static void pollScreenState(Context c, String source) {
        Context app = c.getApplicationContext();
        appCtx = app;
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm == null) return;
        boolean light = pm.isInteractive();
        long now = SystemClock.elapsedRealtime();
        if (!light) {
            if (lastInteractive == null || lastInteractive) arm(app, source + " saw screen dark");
            lastInteractive = Boolean.FALSE;
            return;
        }
        boolean wasDark = (lastInteractive != null && !lastInteractive)
                || Store.prefs(app).getLong(ARMED, 0) != 0;
        lastInteractive = Boolean.TRUE;
        if (!wasDark || wakeAlreadyHandled(now)) return;
        decision(app, "Wake found by " + source + " poll (SCREEN_ON missed) — greeting");
        onScreenOn(app);
    }

    /** Full reboot / ignition boot broadcast: greet and come to the front
        without waiting for a button press, even if not default home. */
    static void onBoot(Context app, String action) {
        Diag.init(app);
        migrate(app);
        watch(app);
        Diag.log("Welcome: boot broadcast " + action + ", default home=" + defaultHome(app));
        greet(app, "boot " + action, true);
        bringFront(app, "boot", true);
    }

    private static String defaultHome(Context app) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = app.getPackageManager()
                    .resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            return ri == null || ri.activityInfo == null ? "none" : ri.activityInfo.packageName;
        } catch (RuntimeException e) { return "unknown"; }
    }

    private static void bringFront(Context app, String why) { bringFront(app, why, false); }

    /** Bring HomeActivity forward on wake/boot only. On screen-on we only do
        this if Luna Drive is the default home app (otherwise the user chose
        another launcher); on boot we always try, as autostart. Android 10+
        background-activity-start rules may block this on stock firmware if
        Luna Drive is not the default home/role holder — the attempt and any
        failure are logged; head-unit firmware is usually more permissive,
        and being default home is the reliable fix. */
    private static void bringFront(Context app, String why, boolean force) {
        // On ignition the vendor sends SCREEN_ON/power/boot signals
        // in quick succession. Launching an already resumed home
        // pauses it and re-enters onResume mid-animation; a preview
        // never suffers that churn. Actual background wakes still
        // go through the original default-home check.
        if (HomeActivity.welcomeAlreadyForeground()) {
            Diag.log("Welcome: already foreground, skipped redundant launch on " + why);
            return;
        }
        String def = defaultHome(app);
        boolean isDefault = app.getPackageName().equals(def);
        if (!force && !isDefault) {
            Diag.log("Welcome: not bringing to front on " + why + " — default home is " + def + ", not Luna Drive");
            return;
        }
        try {
            Intent i = new Intent(app, HomeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            app.startActivity(i);
            Diag.log("Welcome: brought Luna Drive to front on " + why + " (default home=" + def + ")");
        } catch (RuntimeException e) {
            Diag.log("Welcome: bring-to-front blocked on " + why + ": " + e);
        }
    }

    /** The home screen came back. Greets only if a screen-off was recorded and
        the screen is on again (the wake broadcast was missed, e.g. the process
        was dead). Returning from another app or from settings with the screen
        on throughout does not greet. */
    static void resumed(Context c) { resumed(c, 0, false); }

    /** Resume backstop: if the activity paused with the screen
        dark (or a screen-off was seen while paused), this resume
        IS the wake even if every broadcast was missed. Returning
        from another app (screen on throughout) never greets. */
    static void resumed(Context c, long pausedAt, boolean pausedDark) {
        Context app = c.getApplicationContext();
        appCtx = app;
        watch(app);
        if (consumeArm(app, "resume after screen off")) return;
        long now = SystemClock.elapsedRealtime();
        // A previously handled pause must not be reused after the receiver
        // has already consumed that wake. Use observed dark time rather than
        // treating the entire activity pause as a sleep.
        if (pausedAt > 0 && pausedAt > wakeHandledAt
                && (pausedDark || screenOffSince(pausedAt))
                && !wakeAlreadyHandled(now)) {
            PowerManager pm = app.getSystemService(PowerManager.class);
            if (pm != null && !pm.isInteractive()) return;
            long darkAt = pausedDark ? pausedAt : lastScreenOff;
            long away = darkAt > 0 && darkAt <= now ? now - darkAt : -1;
            wakeHandledAt = now;
            lastInteractive = Boolean.TRUE;
            decision(app, "Resume after dark pause (off ~" + (away / 1000)
                    + "s, broadcasts missed) — greeting");
            armStopToken++;
            stopAudioFromLongSleep(away);
            if (intervalAllows(app, away, "resume after dark pause"))
                greet(app, "resume after dark pause, off ~" + (away / 1000) + "s", false, away);
            return;
        }
        pollScreenState(app, "resume");
    }

    /** Activity paused. Only a pause with the screen already dark counts as a
        screen-off (some head units pause without a clean SCREEN_OFF). Pausing
        to open another app with the screen on arms nothing. */
    static void paused(Context c) {
        Context app = c.getApplicationContext();
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) { arm(app, "paused with screen dark"); return; }
        // Pause often arrives just before the screen actually goes dark;
        // recheck shortly. Opening another app keeps the screen on, so
        // this still arms nothing while navigating.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            PowerManager p2 = app.getSystemService(PowerManager.class);
            if (p2 != null && !p2.isInteractive()) arm(app, "paused, screen then went dark");
        }, 700);
    }

    /** HomeActivity's 1s ticker saw the screen dark while resumed
        (v1.6.32): vendor backlight sleep can skip both SCREEN_OFF
        and onPause, leaving no arm and awayMs unknown at wake.
        arm() no-ops if already armed, so polling is harmless. */
    static void noteScreenDark(Context c) { arm(c.getApplicationContext(), "ticker saw screen dark"); }

    /** Cancels arm()'s delayed intro stop when the screen returns. */
    private static int armStopToken;
    private static void stopAudioFromLongSleep(long awayMs) {
        Audio old = audio;
        if (old != null && Logic.oldAudioAfterLongSleep(old.armedAt, SystemClock.elapsedRealtime(), awayMs))
            old.stopNow("old audio from long sleep");
    }
    private static void arm(Context app, String why) {
        appCtx = app;
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm != null && pm.isInteractive()) {
            // A queued SCREEN_OFF can be delivered after the unit is awake.
            // It must not mint a new sleep session.
            Diag.log("Welcome: ignored stale dark signal — " + why);
            return;
        }
        lastInteractive = Boolean.FALSE;
        HomeActivity.prepareDarkWake();
        Diag.init(app);
        // v1.6.13: arm() must NEVER clear the anti-double guard.
        // Clearing it on any screen-off was the double intro after
        // long idle: cold-boot greet, vendor off/on settling
        // flicker, guard gone, second greet. Logic.greetSuppressed
        // now decides from the recorded off time instead — a
        // genuine off after the intro finished re-greets, a flicker
        // during it does not.
        long armedAt = Store.prefs(app).getLong(ARMED, 0);
        long lastGreet = Store.prefs(app).getLong(LAST_GREET, -1);
        // v1.6.37: a stale arm from before the last greet (never
        // consumed) must not keep its old timestamp — it made the
        // next genuine cycle look like a same-start duplicate and
        // suppressed it for 15 min. Refresh it to this dark start.
        if (armedAt == 0 || Store.prefs(app).getInt(ARMED_BOOT, bootCount(app)) != bootCount(app)
                || (Store.prefs(app).getInt(LAST_GREET_BOOT, -1) == bootCount(app) && armedAt <= lastGreet)) {
            // Only record the beginning, not repeated polls of the same dark screen.
            lastScreenOff = SystemClock.elapsedRealtime();
            trace("screen-off");
            // commit, not apply: power may be cut right after this.
            Store.prefs(app).edit()
                    .putLong(ARMED, lastScreenOff)
                    .putLong(ARMED_WALL, System.currentTimeMillis())
                    .putInt(ARMED_BOOT, bootCount(app))
                    .commit();
            Diag.log("Welcome: " + why + ", next screen-on will greet");
        }
        // No intro to a dark screen — but not instantly: a settling
        // flicker back on within a few seconds must not kill the
        // intro and then replay it (two intro sounds). Stop only
        // if the screen is still off after the grace.
        Audio a = audio;
        if (a != null) {
            int token = ++armStopToken;
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (token == armStopToken && audio == a
                        && Store.prefs(app).getLong(ARMED, 0) != 0) {
                    PowerManager power = app.getSystemService(PowerManager.class);
                    if (power != null && !power.isInteractive()) a.stopNow("screen off");
                }
            }, lastGreet >= 0 && SystemClock.elapsedRealtime() - lastGreet < Logic.STARTUP_SETTLE_MS
                    ? Logic.STARTUP_DARK_MIN_MS : 3500);
        }
    }

    /** If a screen-off is recorded and the screen is on now, consume it and
        greet. Returns whether an arm was consumed. */
    private static boolean consumeArm(Context app, String why) {
        long off = Store.prefs(app).getLong(ARMED, 0);
        if (off == 0) return false;
        PowerManager pm = app.getSystemService(PowerManager.class);
        if (pm != null && !pm.isInteractive()) return false; // Still off; keep waiting.
        long away = recordedOffDuration(app);
        clearArm(app);
        if (wakeAlreadyHandled(SystemClock.elapsedRealtime())) return true;
        wakeHandledAt = SystemClock.elapsedRealtime();
        lastInteractive = Boolean.TRUE;
        armStopToken++;
        stopAudioFromLongSleep(away);
        decision(app, "Recorded screen-off consumed — " + why + ", off " + (away / 1000) + "s");
        if (intervalAllows(app, away, why)) greet(app, why + ", off " + (away / 1000) + "s", false, away);
        return true;
    }

    /** Could a cold-boot greeting still arrive (BOOT_COMPLETED lagging
        first layout)? True only early in a boot where nothing has
        greeted yet and the intro is not muted/all-off. HomeActivity
        holds the dark cover for Logic.coverGraceMs meanwhile, so
        the dashboard never flashes before the S logo (v1.2.5). */
    static boolean bootGreetPending(Context c) {
        if (SystemClock.elapsedRealtime() > 180000) return false;
        if (Store.prefs(c).getBoolean("muted", false)) return false;
        int boot = Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        long last = Store.prefs(c).getLong(LAST_GREET, -1);
        int lastBoot = Store.prefs(c).getInt(LAST_GREET_BOOT, -1);
        return !(lastBoot == boot && last >= 0 && last <= 180000);
    }

    /** Play the greeting, unless off or muted. The reason is logged either way,
        so a screenshot of Music diagnostics shows what fired it. */
    private static void greet(Context c, String why, boolean bootTrigger) {
        greet(c, why, bootTrigger, -1);
    }

    /** bootTrigger: cold-boot/activity-start and BOOT_COMPLETED are the same
        start, however far apart a slow boot puts them. If either already
        greeted early in this boot (elapsed < 3 min at that greeting), the
        other never greets again this boot. A genuine screen-off clears the
        record in arm(), and an elapsed-clock reset (reboot) also clears it
        implicitly, so the next overnight start still greets. */
    private static long lastGreetClaimAt = -1;
    /** In-memory mirror of the persisted guard (v1.6.13): a claim
        is only re-taken inside the window on a genuine re-arm
        (off after the intro finished, away >=3s). The old
        resetClaimIfAway cleared the claim for ANY >3s flicker —
        exactly the long-idle double intro. */
    private static synchronized boolean claimGreet(Context c, long now, long awayMs) {
        if (lastGreetClaimAt >= 0
                && Logic.greetSuppressed(now, lastGreetClaimAt, false, awayMs)) return false;
        lastGreetClaimAt = now; return true;
    }
    private static synchronized void greet(final Context c, String why, boolean bootTrigger, long awayMs) {
        Diag.init(c);
        migrate(c);
        if (Store.prefs(c).getBoolean("muted", false)) { markDecided(); decision(c.getApplicationContext(), "Suppressed: muted — " + why); return; }
        long now = SystemClock.elapsedRealtime();
        int boot = Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
        long last = Store.prefs(c).getLong(LAST_GREET, -1);
        int lastBoot = Store.prefs(c).getInt(LAST_GREET_BOOT, -1);
        if (lastBoot != boot) last = -1;
        if (bootTrigger) {
            PowerManager pm = c.getSystemService(PowerManager.class);
            if (pm != null && !pm.isInteractive()) { markDecided(); return; }
            if (last >= 0 && Logic.greetSuppressed(now,last,true,-1)) { markDecided(); return; }
            if (wakeAlreadyHandled(now)) { markDecided(); return; }
            awayMs = recordedOffDuration(c);
            clearArm(c);
            if (!intervalAllows(c, awayMs, why)) { wakeHandledAt=now; return; }
        }
        if (Logic.greetSuppressed(now, last, bootTrigger, awayMs)) {
            markDecided();
            decision(c.getApplicationContext(), "Suppressed: same wake / startup settling - " + why);
            Diag.log("Welcome suppressed (duplicate, no cycle"
                    + ", greeted " + ((now - last) / 1000)
                    + "s ago, away=" + (awayMs == -2 ? "genuine-unknown" : awayMs < 0 ? "none" : (awayMs / 1000) + "s")
                    + ", boot=" + bootTrigger + "): " + why);
            return;
        }
        // Single-instance claim (v1.5.0): concurrent triggers
        // (BOOT_COMPLETED + SCREEN_ON + activity start after long
        // idle) race the persisted guard; in-memory claim + live
        // audio check make exactly one greeting win, others log.
        // v1.6.32: a genuine >=8s stop (or proven cycle) replaces
        // a still-fading music tail instead of being eaten by it;
        // beginAudio hard-stops the old greeting.
        Audio live = audio;
        if (live != null && !live.finished && now - lastGreetClaimAt < Logic.DUP_CLAIM_MS
                && awayMs == -1) {
            markDecided();
            decision(c.getApplicationContext(), "Suppressed: intro audio already live — " + why);
            return;
        }
        if (!claimGreet(c, now, awayMs)) {
            // Claim held: ALWAYS suppress (v1.6.7). The old boot
            // exception fell through and greeted a second time
            // when BOOT_COUNT changed between triggers — Johal's
            // music intro followed by a chime-only intro.
            markDecided();
            decision(c.getApplicationContext(), "Suppressed: greeting already claimed this wake — " + why);
            return;
        }
        Store.prefs(c).edit().putLong(LAST_GREET, now).putInt(LAST_GREET_BOOT, boot).commit();
        decision(c.getApplicationContext(), "Intro playing — " + why);
        wakeHandledAt = now;
        lastInteractive = Boolean.TRUE;
        greetDecidedAt = now;
        trace("greet");
        beginIntro(c);
    }

    /** Settings preview (Johal, 1 Jan 2027): play the selected
        intro style now, full sound, without turning the car off
        and on again. Deliberately bypasses the welcome interval
        and the duplicate protection — and deliberately does
        NOT touch them either: LAST_GREET, the in-memory claim
        and the screen-off arm are all left exactly as they were,
        so a genuine ignition start afterwards still greets
        normally and a preview can never eat it. Everything else
        is the genuine greeting path (beginIntro): same audio
        arming, same animation attach, tap-to-skip, reverse
        camera wins via pause, black watchdog in HomeActivity.
        If a genuine wake lands mid-preview its greeting replaces
        the preview (beginAudio hard-stops the old audio and
        showWelcomeAnim finishes the old animation). */
    static synchronized void preview(Context c) {
        Diag.init(c);
        migrate(c);
        // v1.6.30: never download the HQ pack during a playing
        // intro (decode+network together hung frames). Download
        // is the explicit Settings HQ row / Update tap instead.
        Diag.log("Welcome preview from Settings (interval untouched)");
        trace("preview");
        beginIntro(c);
    }

    /** Arm intro audio, then attach the animation. Shared by a
        genuine greeting and the Settings preview so the two can
        never drift apart. */
    private static void beginIntro(Context c) {
        // Arm the intro audio BEFORE the animation attaches, so its
        // first-frame (logo) and car-in callbacks find it waiting:
        // chime with the logo, voice as the car fades in (v1.2.5).
        requestAnim(); // Recorded before arming; idle work must yield immediately.
        beginAudio(c, true,
                () -> Diag.log("Welcome: greeting FAILED to play (recording/TTS) — check Welcome voice setting"));
        // Synchronous on the main thread: posting let the home
        // screen draw for a frame before the animation attached
        // (the brief home flash Johal saw on v1.2.1).
        if (animListener != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) animListener.run();
            else new Handler(Looper.getMainLooper()).post(animListener);
        }
        else Diag.log("Welcome: animation pending (no home screen yet)");
    }

    /** Intro audio (Johal, 30 Dec 2026): the chime plays ONLY while
        the S logo is there — it starts on the animation's first
        drawn frame — and the welcome voice starts as the car fades
        in, over the chime's ducked tail, not after the chime ends.
        Background music (song instrumental intro, v1.2.8) starts
        at the logo moment, ducked under the chime/voice, rises
        after the voice, then cosine-fades 8.8-11.0s and stops
        (approved v1.3.3 timeline; never loops). Modes: Off =
        music only, System = Chime + Music / Music only toggle,
        The voice is the bundled recording (TTS fallback only). MediaPlayer.create() prepares synchronously and
        can block on the Topway unit, so prepare/play is off-main
        (on-main stalls froze the glide, v1.2.1). */
    private static volatile Audio audio;
    /** Greeting generation (v1.3.2): every beginAudio bumps it and
        stops the previous greeting first — including one still
        fading out, which finish() used to dereference while its
        looping bed kept playing under the next greeting (Johal
        heard chime and music twice, then music looping on). */
    private static volatile int audioGeneration;

    private static final class Audio {
        final Context c;
        final Runnable failed;
        final int gen;
        final long armedAt = SystemClock.elapsedRealtime();
        final Handler main = new Handler(Looper.getMainLooper());
        AudioManager am;
        AudioAttributes attrs;
        AudioFocusRequest focus;
        MediaPlayer chime, bed, voice;
        MediaPlayer preparedBed, preparedChime; // pre-prepared at arm (v1.5.2)
        TextToSpeech tts;
        float bedLevel;
        int bedFadeToken;
        /** Bumped by rearm/stop/finish: async prepares and
            callbacks captured under an old epoch must release
            their player instead of starting it. This was the
            orphan-bed bug: rearm reset musicStarted while a
            prepare thread was in flight, the thread then started
            its bed, replay started a second, and the first looped
            forever with no reference to stop it. */
        int epoch;
        boolean chimeStarted, voiceStarted, musicStarted, finished, tapFaded, pictureStarted;
        boolean suppressChime, animExpected, settledSeen, animEnded;
        long logoAt;
        int musicFinishToken, watchdogToken;
        final int sound; final float level; final int voiceChoice; final int style;
        Audio(Context c, Runnable failed, int gen) {
            this.c = c; this.failed = failed; this.gen = gen;
            voiceChoice = choice(c);
            sound = Logic.effectiveWelcomeSound(soundChoice(c), voiceChoice);
            style = Logic.introStyle(Store.prefs(c).getInt("intro style", Logic.INTRO_CURRENT));
            level = Logic.introMusicLevel(style);
            // Focus/attrs eagerly, on the arming thread: v1.3.0
            // read am/attrs in carShown() while the logo threads
            // were still creating them and the welcome was silent.
            focus();
        }
        // Arm only after the new generation is installed. No MediaPlayer
        // preparation on the render thread. Chime + Music / Music only
        // (Johal v1.6.59: S loading/shine music removed, chime back).
        private int bedResource() {
            return style == Logic.INTRO_VANISH ? R.raw.vanish_music_bed : R.raw.music_bed;
        }
        private boolean chimeAllowed() {
            return Logic.mayPlayWelcomeChime(sound, soundChoice(c), choice(c));
        }
        void prepare() {
            if (!Logic.welcomeMusicPlays(voiceChoice)) return;
            new Thread(() -> {
                MediaPlayer b = createMediaPlayer(c, bedResource());
                MediaPlayer ch = chimeAllowed()
                        ? createMediaPlayer(c, R.raw.chime) : null;
                synchronized (this) {
                    if (!live() || musicStarted) {
                        if (b != null) b.release();
                    } else preparedBed = b;
                    if (!live() || chimeStarted || !chimeAllowed()) {
                        if (ch != null) ch.release();
                    } else preparedChime = ch;
                }
                Diag.log("Welcome audio gen=" + gen + ": background music prepared");
            }, "welcome-prepare").start();
        }
        synchronized boolean current(int ep) {
            return Logic.audioCurrent(gen, audioGeneration, ep, epoch, finished) && audio == this;
        }
        synchronized boolean live() { return !finished && audio == this && gen == audioGeneration; }

        boolean audible() {
            PowerManager pm = c.getSystemService(PowerManager.class);
            return (pm == null || pm.isInteractive())
                    && !Store.prefs(c).getBoolean("muted", false);
        }
        synchronized void focus() {
            if (am != null) return;
            am = c.getSystemService(AudioManager.class);
            attrs = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            if (am == null) { Diag.log("Welcome audio gen=" + gen + ": no AudioManager"); return; }
            // v1.6.45: GAIN_TRANSIENT, not MAY_DUCK — MAY_DUCK let
            // phone/Bluetooth music keep playing ducked under the
            // intro (muffled mix); transient gain pauses it.
            // Listener logs any duck/loss so Intro diagnostic
            // shows if the unit ducks us like a call.
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(change ->
                            Diag.log("Welcome audio gen=" + gen + ": focus change=" + change
                                    + " mode=" + am.getMode()))
                    .build();
            int r = am.requestAudioFocus(focus);
            Diag.log("Welcome audio gen=" + gen + ": focus result=" + r + " mode=" + am.getMode()
                    + " sound=" + Logic.WELCOME_SOUNDS[sound]
                    + " voice=" + voiceChoice + " level=" + level);
        }
        /** Logo on screen: chime now, and only now (never with
            the music intro fades in under it from the same moment. */
        void logoShown() {
            final int ep;
            synchronized (this) {
                if (chimeStarted || !live()) return;
                if (!audible()) {
                    Diag.log("Welcome audio gen=" + gen + ": logo shown but not audible");
                    return; // a replay can still sound
                }
                chimeStarted = true;
                logoAt = SystemClock.elapsedRealtime();
                ep = epoch;
            }
            trace(sound == Logic.SOUND_CHIME_MUSIC ? "chime+music" : "music-only");
            Diag.log("Welcome audio gen=" + gen + " epoch=" + ep + ": logo, voice=" + voiceChoice
                    + " sound=" + Logic.WELCOME_SOUNDS[sound]
                    + " music=" + Logic.welcomeMusicPlays(voiceChoice));
            // Approved 9s timeline, anchored at the logo (v1.3.3):
            // fade starts at 6.8s and the bed stops/releases at
            // 9.0s, whatever the 5.2s animation or voice completion
            // do. Epoch check makes a re-armed replay's old timer
            // inert; finish() is idempotent.
            // Music stays 4s after the car settles at home, then
            // fades (per style; Current video intro is longer).
            if (!animExpected) scheduleMusicFinish(Logic.musicFadeAtMs(style), ep);
            if (animExpected) armWatchdog(Logic.musicFadeAtMs(style) + 8000 + Logic.LOGO_LOAD_MAX_MS
                    + Logic.MUSIC_FADE_OUT_COS_MS + 1500);
            // Music WITH the S logo, not late (Johal video
            // 31 Dec): pre-prepared players start synchronously
            // on the logo frame — start() is cheap, prepare was
            // the slow part and already done at arm. Only an
            // unprepared fallback goes off-main.
            boolean bedReady;
            synchronized (this) { bedReady = preparedBed != null; }
            if (bedReady) startBed(ep);
            else new Thread(() -> { focus(); startBed(ep); }, "welcome-music").start();
            if (!chimeAllowed()) return;
            boolean chimeReady;
            synchronized (this) { chimeReady = preparedChime != null; }
            Runnable startChime = () -> {
                focus();
                MediaPlayer ch;
                synchronized (this) { ch = preparedChime; preparedChime = null; }
                if (ch == null) ch = createMediaPlayer(c, R.raw.chime);
                if (ch == null) return;
                synchronized (this) {
                    if (!current(ep) || chime != null) { ch.release(); return; }
                    chime = ch;
                }
                ch.setVolume(Logic.CHIME_LEVEL, Logic.CHIME_LEVEL);
                ch.setOnCompletionListener(x -> { x.release(); synchronized (this) { if (chime == x) chime = null; } });
                ch.setOnErrorListener((x, w, e) -> { x.release(); synchronized (this) { if (chime == x) chime = null; } return true; });
                synchronized (this) {
                    if (!current(ep)) { if (chime == ch) chime = null; ch.release(); return; }
                    if (!chimeAllowed() || !audible() || suppressChime || SystemClock.elapsedRealtime() - logoAt > 1400) {
                        // Chime ONLY for the S logo: a late prepare /
                        // missed-logo fallback must not chime over car.
                        if (chime == ch) chime = null; ch.release();
                        Diag.log("Welcome audio gen=" + gen + ": chime suppressed (logo gone)");
                        return;
                    }
                    if (voiceStarted) ch.setVolume(Logic.CHIME_DUCK_LEVEL, Logic.CHIME_DUCK_LEVEL);
                    Diag.log("Welcome audio gen=" + gen + ": chime start");
                    ch.start();
                }
            };
            if (chimeReady) startChime.run();
            else new Thread(startChime, "welcome-chime").start();
        }
        void videoShown() {
            final int ep;
            synchronized (this) {
                if (!live() || pictureStarted) return;
                pictureStarted = true; ep = epoch;
            }
            if (!audible()) return;
            Diag.log("Welcome audio gen=" + gen + ": picture started");
            // Bed already started with the S logo (chime feature);
            // only start it here if the logo path missed it.
            if (musicStarted) return;
            scheduleMusicFinish(Math.max(0, Logic.musicFadeAtMs(style) - 1400), ep);
            if (preparedBed != null) startBed(ep);
            else new Thread(() -> startBed(ep), "welcome-music-picture").start();
        }
        /** Music fade anchored to ACTUAL settle (dummy run): nominal
            logo timeline is only the fallback. Late video / frame
            stalls shift settle, so carSettled() reschedules fade to
            settle+4s; nominal timer defers while an expected
            animation has neither settled nor ended (bounded). */
        void scheduleMusicFinish(long delayMs, int ep) {
            final int token;
            synchronized (this) { token = ++musicFinishToken; }
            main.postDelayed(() -> {
                synchronized (this) { if (token != musicFinishToken) return; }
                if (!current(ep)) return;
                boolean defer;
                synchronized (this) {
                    defer = animExpected && !settledSeen && !animEnded
                            && SystemClock.elapsedRealtime() - logoAt
                                    < Logic.musicFadeAtMs(style) + 8000 + Logic.LOGO_LOAD_MAX_MS;
                }
                if (defer) { scheduleMusicFinish(500, ep); return; }
                finish();
            }, delayMs);
        }
        void armWatchdog(long delayMs) {
            final int token;
            synchronized (this) { token = ++watchdogToken; }
            main.postDelayed(() -> {
                synchronized (this) { if (token != watchdogToken) return; }
                if (audio == this) stopNow("watchdog");
            }, delayMs);
        }
        void carSettled() {
            final int ep;
            synchronized (this) {
                if (finished || tapFaded || !Logic.welcomeMusicPlays(voiceChoice)) return;
                settledSeen = true; ep = epoch;
            }
            long fadeIn = 4000;
            try { MediaPlayer b; synchronized (this) { b = bed; }
                if (b != null && b.getDuration() > 0)
                    fadeIn = Math.max(0, Math.min(4000,
                        b.getDuration() - b.getCurrentPosition() - Logic.MUSIC_FADE_OUT_COS_MS));
            } catch (RuntimeException ignored) {}
            Diag.log("Welcome audio gen=" + gen + ": car settled, music fade in " + fadeIn + "ms");
            scheduleMusicFinish(fadeIn, ep);
            armWatchdog(4000 + Logic.MUSIC_FADE_OUT_COS_MS + 1500);
        }
        /** Start the bed (off-main), fading in to the chime-duck
            level; carShown() raises it under the voice. NOT
            looping (v1.3.2): the 15s intro outlasts the welcome,
            and looping is how it played back and back after the
            intro ended. Hard stop is finish()/watchdog. */
        void startBed(int ep) {
            synchronized (this) {
                if (musicStarted || !current(ep) || !Logic.welcomeMusicPlays(voiceChoice)) return;
                musicStarted = true;
            }
            MediaPlayer b;
            synchronized (this) { b = preparedBed; preparedBed = null; }
            if (b == null) b = createMediaPlayer(c, bedResource());
            if (b == null) return;
            // v1.6.39 (Johal: singer starts at the end, wants
            // music only, perfectly looped): the old 0-23s clip
            // contained the vocal from ~15s. The bed asset is now
            // pre-rendered seamless: song straight 0-11.3s, then
            // 3s level-matched crossfades back by the 6.4s phrase
            // period (v1.6.40, Johal could feel the 0.5s joins;
            // now one join before the settle+4 fade ends) to 28s
            // — no singer ever, no audible
            // join, no MediaPlayer loop gap. Player stays
            // non-looping; fade = settle+4s as before.
            // v1.6.46 (Johal: background loop suddenly shut off,
            // no fade): bed asset is 20s; when lag delays settle,
            // settle+4 fade lands past 20s and the player simply
            // completed mid-fade. Loop the seamless bed so the
            // fade always owns the ending; finish()/watchdog
            // hard-stop it, so it can never play on forever.
            b.setLooping(false); // v1.6.48 Johal: original straight bed, never restart/stop-play
            b.setVolume(0f, 0f);
            b.setOnCompletionListener(x -> { x.release(); synchronized (this) { if (bed == x) bed = null; } });
            b.setOnErrorListener((x, w, e) -> { x.release(); synchronized (this) { if (bed == x) bed = null; } return true; });
            boolean carAlready, tap;
            synchronized (this) {
                if (!current(ep) || bed != null || !audible()) { b.release(); musicStarted = false; return; }
                bed = b;
                carAlready = voiceStarted;
                tap = tapFaded;
                Diag.log("Welcome audio gen=" + gen + ": music start");
                b.start();
            }
            if (tap) { fadeBed(0f, Logic.MUSIC_TAP_FADE_MS); scheduleBedStop(Logic.MUSIC_TAP_FADE_MS + 100); return; }
            float target = carAlready && voiceChoice != OFF ? level * Logic.MUSIC_VOICE_DUCK
                    : sound == Logic.SOUND_CHIME_MUSIC ? level * Logic.MUSIC_CHIME_DUCK : level;
            fadeBed(target, Logic.MUSIC_FADE_IN_MS);
        }
        /** Car fading in: voice now, chime ducked under it. */
        void carShown() {
            final int ep;
            synchronized (this) {
                if (voiceStarted || !live()) return;
                voiceStarted = true;
                ep = epoch;
            }
            trace("voice");
            if (animExpected && !pictureStarted && !tapFaded) videoShown();
            focus();
            if (!audible()) { finish(); return; }
            MediaPlayer ch;
            synchronized (this) { ch = chime; }
            if (ch != null) fade(ch, Logic.CHIME_LEVEL, Logic.CHIME_DUCK_LEVEL, 250);
            if (!tapFaded) fadeBed(voiceChoice == OFF ? level : level * Logic.MUSIC_VOICE_DUCK, Logic.MUSIC_RISE_MS);
            if (Logic.welcomeMusicPlays(voiceChoice) && !tapFaded)
                new Thread(() -> { focus(); startBed(ep); }, "welcome-music-retry").start();
            if (voiceChoice == OFF) return; // logo timeline fades/stops the music
            Diag.log("Welcome audio gen=" + gen + ": voice start choice=" + voiceChoice);
            playVoice(ep, () -> {
                synchronized (this) { if (!current(ep)) return; }
                if (!tapFaded) fadeBed(level, Logic.MUSIC_RISE_MS);
                // Music modes end on the logo timeline (fade
                // 8.8-11.0s).
            });
        }
        /** Fade the bed to a level; a newer fade supersedes any
            running one (tap-skip then voice-end must not raise it). */
        void fadeBed(float to, long ms) {
            final int token;
            final float from;
            synchronized (this) { token = ++bedFadeToken; from = bedLevel; }
            long t0 = SystemClock.elapsedRealtime();
            Runnable step = new Runnable() {
                @Override public void run() {
                    MediaPlayer b;
                    synchronized (Audio.this) {
                        if (token != bedFadeToken) return;
                        b = bed;
                    }
                    float k = Math.min(1f, (SystemClock.elapsedRealtime() - t0) / (float) ms);
                    if (b == null) { if (k < 1f) main.postDelayed(this, 25); return; }
                    float v = Logic.fadeLevel(from, to, k);
                    synchronized (Audio.this) { bedLevel = v; }
                    try { b.setVolume(v, v); } catch (RuntimeException e) { return; }
                    if (k < 1f) main.postDelayed(this, 50);
                }
            };
            main.post(step);
        }
        /** Stop+release the bed after a fade, identity-checked so
            a newer greeting's bed is never touched. */
        void scheduleBedStop(long delayMs) {
            MediaPlayer b;
            synchronized (this) { b = bed; }
            if (b == null) return;
            main.postDelayed(() -> {
                synchronized (this) { if (bed == b) bed = null; }
                try { b.stop(); } catch (RuntimeException ignored) {}
                try { b.release(); } catch (RuntimeException ignored) {}
            }, delayMs);
        }
        /** Tap-skip: music out fast and STOPPED (not looping
            silently), voice is left to finish. */
        synchronized void tapSkip() {
            if (finished) return;
            tapFaded = true;
            trace("music-tap-fade");
            fadeBed(0f, Logic.MUSIC_TAP_FADE_MS);
            scheduleBedStop(Logic.MUSIC_TAP_FADE_MS + 100);
        }
        /** Welcome over: music fades out properly, then stops,
            releases and abandons focus. The Audio stays the
            current one until the fade completes, so a new
            greeting stops this tail instead of overlapping it. */
        void finish() {
            MediaPlayer b, ch;
            synchronized (this) {
                if (finished) return;
                finished = true;
                epoch++; // stale prepares/callbacks can no longer start anything
                b = bed; ch = chime;
                if (preparedBed != null) { preparedBed.release(); preparedBed = null; }
                if (preparedChime != null) { preparedChime.release(); preparedChime = null; }
            }
            trace("audio-done");
            Diag.log("Welcome audio gen=" + gen + ": finish, music fade-out then stop");
            if (ch != null) fade(ch, Logic.CHIME_DUCK_LEVEL, 0f, 400);
            if (b != null) {
                // v1.6.50: original straight bed (15.15s) can end
                // before a 2.2s fade completes on a laggy wake —
                // fade inside the remaining bed, never cut off.
                long fadeMs = Logic.MUSIC_FADE_OUT_COS_MS;
                try { int rem = b.getDuration() - b.getCurrentPosition();
                      if (rem > 0) fadeMs = Math.max(300, Math.min(fadeMs, rem)); }
                catch (RuntimeException ignored) {}
                fadeBed(0f, fadeMs);
                main.postDelayed(() -> {
                    synchronized (this) { if (bed == b) bed = null; }
                    try { b.stop(); } catch (RuntimeException ignored) {}
                    try { b.release(); } catch (RuntimeException ignored) {}
                    stopNow("fade completed"); // release chime, voice and focus too
                }, Logic.MUSIC_FADE_OUT_COS_MS); // stop/release after fade
            } else {
                stopNow("finish without bed");
            }
        }
        synchronized void abandonFocus() {
            if (am != null && focus != null) { am.abandonAudioFocusRequest(focus); focus = null; }
            // A stuck stream mute (mute tile / power cut while
            // muted) leaves phone music playing silently until
            // the Bluetooth app is opened (Johal v1.3.0). If Luna
            // is not deliberately muted, clear it after welcome.
            try {
                if (am != null && am.isStreamMute(AudioManager.STREAM_MUSIC)
                        && !Store.prefs(c).getBoolean("muted", false)) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_UNMUTE, 0);
                    Diag.log("Welcome audio: cleared stuck STREAM_MUSIC mute");
                }
            } catch (RuntimeException ignored) {}
        }
        /** Pause-early (reverse camera / overlay <700ms): the
            animation replays, so the audio must re-arm with it.
            Epoch bump invalidates any prepare still in flight —
            v1.3.1 let that thread start an orphan looping bed
            under the replay's bed (music twice, looping on). */
        synchronized void rearm() {
            // Pause-early replay must never re-sound an intro that
            // already started: resetting chimeStarted here played
            // chime+music a second time on the replay (v1.6.13).
            // Keep the live audio; carShown() still adds the voice.
            if (finished || voiceStarted || chimeStarted || musicStarted || pictureStarted) return;
            epoch++;
            bedFadeToken++;
            MediaPlayer b = bed, ch = chime; bed = null; chime = null;
            if (preparedBed != null) { preparedBed.release(); preparedBed = null; }
            if (preparedChime != null) { preparedChime.release(); preparedChime = null; }
            if (b != null) try { b.release(); } catch (RuntimeException ignored) {}
            if (ch != null) try { ch.release(); } catch (RuntimeException ignored) {}
            chimeStarted = false; musicStarted = false; tapFaded = false; bedLevel = 0f;
            Diag.log("Welcome audio gen=" + gen + ": re-armed for animation replay, epoch=" + epoch);
        }
        /** Screen off / replaced / watchdog: stop everything now. */
        void stopNow() { stopNow("stop"); }
        void stopNow(String why) {
            MediaPlayer b, ch, v;
            TextToSpeech t;
            MediaPlayer pb, pc;
            synchronized (this) {
                // Always epoch-bump + release prepared players
                // (v1.6.35): the old early return when finished
                // with main players null left the epoch live and
                // pre-prepared bed/chime unreleased, so a stale
                // generation could still sound (double music).
                finished = true;
                epoch++;
                bedFadeToken++;
                b = bed; ch = chime; v = voice; t = tts;
                pb = preparedBed; pc = preparedChime;
                bed = null; chime = null; voice = null; tts = null;
                preparedBed = null; preparedChime = null;
                if (audio == this) audio = null;
            }
            if (pb != null) try { pb.release(); } catch (RuntimeException ignored) {}
            if (pc != null) try { pc.release(); } catch (RuntimeException ignored) {}
            Diag.log("Welcome audio gen=" + gen + ": hard stop (" + why + ")");
            if (b != null) { try { b.stop(); } catch (RuntimeException ignored) {} try { b.release(); } catch (RuntimeException ignored) {} }
            if (ch != null) try { ch.release(); } catch (RuntimeException ignored) {}
            if (v != null) try { v.release(); } catch (RuntimeException ignored) {}
            if (t != null) try { t.shutdown(); } catch (RuntimeException ignored) {}
            synchronized (this) { abandonFocus(); }
        }

        // ---- Voice, owned by this greeting generation ----
        void playVoice(int ep, Runnable done) {
            // System voice IS the bundled recording (the line the
            // samples and subtitle quote); TTS speaking the same
            // LINE is only the fallback if it will not play.
            // Before v1.3.4 System was TTS-only saying different
            // words — Johal: "not what you say in the intro".
            if (voiceChoice == SPOKEN) {
                new Thread(() -> playBundled(ep, done, true), "welcome-voice").start();
                return;
            }
            new Thread(() -> playBundled(ep, done), "welcome-voice").start();
        }
        /** Start a voice player only if this greeting/epoch is
            still live and no voice is already playing. */
        boolean startVoice(int ep, MediaPlayer p, Runnable done, boolean ttsFallback) {
            p.setVolume(1f, 1f);
            boolean[] fell = {false};
            p.setOnCompletionListener(x -> {
                x.release();
                synchronized (this) { if (voice == x) voice = null; }
                if (current(ep)) done.run();
            });
            p.setOnErrorListener((x, what, extra) -> {
                Diag.log("Welcome gen=" + gen + ": voice error what=" + what + " extra=" + extra);
                x.release();
                synchronized (this) { if (voice == x) voice = null; }
                if (ttsFallback && !fell[0] && current(ep)) { fell[0] = true; speak(ep, done); }
                else if (current(ep)) done.run();
                return true;
            });
            synchronized (this) {
                if (!current(ep) || voice != null || !audible()) { p.release(); return false; }
                voice = p;
                p.start();
                return true;
            }
        }
        void playBundled(int ep, Runnable done) { playBundled(ep, done, false); }
        void playBundled(int ep, Runnable done, boolean ttsFallback) {
            MediaPlayer p = createMediaPlayer(c, R.raw.welcome_voice);
            if (p == null) {
                if (!current(ep)) return;
                if (ttsFallback) speak(ep, done);
                else { if (failed != null) failed.run(); done.run(); }
                return;
            }
            startVoice(ep, p, done, ttsFallback);
        }
        void speak(int ep, Runnable done) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                main.post(() -> speak(ep, done));
                return;
            }
            TextToSpeech[] t = new TextToSpeech[1];
            t[0] = new TextToSpeech(c, status -> main.post(() -> {
                synchronized (this) {
                    if (!current(ep) || !audible()) { t[0].shutdown(); return; }
                    tts = t[0];
                }
                if (status != TextToSpeech.SUCCESS || t[0].setLanguage(java.util.Locale.ENGLISH) < 0) {
                    Diag.log("Welcome: TTS unavailable status=" + status);
                    synchronized (this) { if (tts == t[0]) tts = null; }
                    t[0].shutdown();
                    if (current(ep)) { if (failed != null) failed.run(); done.run(); }
                    return;
                }
                t[0].setAudioAttributes(attrs);
                t[0].setSpeechRate(.92f);
                t[0].setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    private void end() { main.post(() -> {
                        synchronized (Audio.this) { if (tts == t[0]) tts = null; }
                        t[0].shutdown();
                        if (current(ep)) done.run();
                    }); }
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { end(); }
                    @Override public void onError(String id) { end(); }
                });
                if (am != null && focus != null) am.requestAudioFocus(focus);
                if (t[0].speak(LINE, TextToSpeech.QUEUE_FLUSH, null, "welcome") != TextToSpeech.SUCCESS) {
                    synchronized (this) { if (tts == t[0]) tts = null; }
                    t[0].shutdown();
                    if (current(ep)) { if (failed != null) failed.run(); done.run(); }
                }
            }));
        }
    }

    /** Arm intro audio for a greeting. Exactly one greeting's
        audio exists at a time: the previous one — even mid
        fade-out — is hard-stopped first, and the generation
        bump makes its callbacks inert. A watchdog force-stops
        at Logic.AUDIO_MAX_MS so music can never loop on after
        the welcome. With the animation on, phase callbacks
        drive it; a fallback timer plays the same sequence if
        the animation never attaches. */
    private static void beginAudio(Context c, boolean animExpected, Runnable failed) {
        migrate(c);
        Audio a;
        synchronized (Welcome.class) {
            Audio old = audio;
            if (old != null) old.stopNow("replaced by new greeting");
            a = new Audio(c.getApplicationContext(), failed, ++audioGeneration);
            audio = a;
        }
        a.animExpected = animExpected;
        Diag.log("Welcome audio gen=" + a.gen + " armed, animExpected=" + animExpected);
        a.prepare();
        Handler main = new Handler(Looper.getMainLooper());
        a.armWatchdog(Logic.AUDIO_MAX_MS + (animExpected ? Logic.LOGO_LOAD_MAX_MS : 0));
        if (animExpected) {
            // A delayed cold-start/logo is not permission to start the
            // car music. The picture callback or bounded watchdog owns it.
        } else {
            a.logoShown();
            main.postDelayed(() -> { if (audio == a) a.carShown(); }, Logic.introVoiceAtMs(a.style));
        }
    }

    /** Animation phase callbacks, wired by HomeActivity. */
    static int audioToken() { Audio a = audio; return a == null ? -1 : a.gen; }
    private static Audio audioFor(int token) {
        Audio a = audio;
        return a != null && a.gen == token ? a : null;
    }
    static void logoShown(int token) { Audio a = audioFor(token); if (a != null) a.logoShown(); }
    static void videoShown(int token) { Audio a = audioFor(token); if (a != null) a.videoShown(); }
    static void carShown(int token) { Audio a = audioFor(token); if (a != null) a.carShown(); }
    static void carSettled(int token) { Audio a = audioFor(token); if (a != null) a.carSettled(); }
    /** Animation ended. Complete does NOT end the audio: the
        animation lands at 5.2s but Johal's approved music runs
        to 11.0s (fade 8.8-11.0s on the logo timeline; own
        recording ends after itself). Cutting music at animation
        end was the "too short" bug. Replaced = a newer greeting
        owns the audio; the old animation must not fire its
        callbacks. Pause-early = replay re-sounds via rearm. */
    static void animFinished(int token, String reason) {
        Audio a = audioFor(token);
        if (a == null) return;
        if ("replaced".equals(reason)) return;
        if ("pause-early".equals(reason)) { a.rearm(); return; }
        a.animEnded = true; // nominal music timer may now fire
        if (!"tap".equals(reason) && !"complete".equals(reason)) {
            a.stopNow("animation " + reason);
            return;
        }
        if (!a.chimeStarted) return;
        if ("tap".equals(reason)) {
            a.tapSkip();
            a.scheduleMusicFinish(1500, a.epoch);
        } else if (!a.settledSeen && !a.tapFaded) {
            a.carSettled(); // failsafe: completion still preserves the music tail
        }
    }

    /** Settings preview: same sequence, immediately. */
    static void play(Context c, Runnable failed) {
        beginAudio(c, false, failed);
    }

    private static void fade(MediaPlayer p, float from, float to, long ms) {
        Handler main = new Handler(Looper.getMainLooper());
        long t0 = SystemClock.elapsedRealtime();
        Runnable step = new Runnable() {
            @Override public void run() {
                float k = Math.min(1f, (SystemClock.elapsedRealtime() - t0) / (float) ms);
                float v = Logic.fadeLevel(from, to, k); try { p.setVolume(v, v); } catch (RuntimeException e) { return; }
                if (k < 1f) main.postDelayed(this, 25);
            }
        };
        main.post(step);
    }
}
