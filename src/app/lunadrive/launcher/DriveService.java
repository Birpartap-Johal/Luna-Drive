package app.lunadrive.launcher;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Follows speed and distance by GPS while the car is on, whichever app is in front. */
public class DriveService extends Service implements LocationListener {
    static final Logic.Trip trip = new Logic.Trip();
    static Logic.DriveLog log;
    /** Finished drives (start/end/km) for the trip monitor. */
    static Logic.DriveHistory history;
    // The drive in progress, for history: wall-clock start, kilometres
    // already banked before a process restart, and trip.km at segment start.
    private long driveStartWall;
    private double driveBaseKm, driveTripAtStart;
    /** km/h, or -1 without a satellite signal. */
    static double kmh = -1;
    /** Last accepted fix accuracy in metres (-1 unknown) and provider, for diagnostics. */
    static volatile float lastAccuracy = -1;
    static volatile String lastProvider = "none";
    static volatile String permissionState = "unknown";
    static volatile String listeningProviders = "none";
    static volatile String enabledProviders = "unknown";
    static volatile String gpsState = "not started";
    static volatile String lastError = "none";
    static volatile long lastFixAt;
    static Runnable onChange;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Location last;
    private long lastFix, lastSave;
    private double smoothKmh = -1; // Smoothed display speed; -1 = no signal.
    private final Logic.SpeedGate speedGate = new Logic.SpeedGate(); // parked jitter reads 0 (v1.6.26)
    private boolean listening;
    private final Set<String> registered = new LinkedHashSet<>();
    private String fallbackProvider;
    private boolean gpsEnabled = true;
    private boolean fallbackActive;
    private long listenStartedAt, lastListenAttempt, lastRelisten, gpsSeenAt;
    // Overspeed chime state: warned stays true while above the threshold, and
    // only re-arms once speed falls at least 5 km/h below it (hysteresis, so
    // hovering at the threshold cannot chime again and again).
    private boolean overspeedWarned;
    private int overspeedFixes; // Consecutive fixes above: one bad fix must not chime.
    private AudioTrack chimeTrack;
    private final Runnable releaseChime = () -> {
        if (chimeTrack != null) { try { chimeTrack.release(); } catch (RuntimeException ignored) { } chimeTrack = null; }
    };

    static Logic.DriveLog log(Context c) {
        if (log == null) log = Logic.DriveLog.parse(Store.prefs(c).getString("km", ""));
        return log;
    }

    static Logic.DriveHistory history(Context c) {
        if (history == null) history = Logic.DriveHistory.parse(Store.prefs(c).getString("drive history", ""));
        return history;
    }

    static boolean hasFine(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasCoarse(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasLocation(Context c) { return hasFine(c) || hasCoarse(c); }

    private void notePermission() {
        permissionState = hasFine(this) ? "precise" : hasCoarse(this) ? "approximate" : "denied";
    }

    static String diag() {
        long age = lastFixAt > 0 ? Math.max(0, SystemClock.elapsedRealtime() - lastFixAt) / 1000 : -1;
        return "GPS: permission=" + permissionState
                + " listening=" + listeningProviders
                + " enabled=" + enabledProviders
                + " state=" + gpsState
                + " provider=" + lastProvider
                + " accuracy=" + (lastAccuracy < 0 ? "unknown" : Math.round(lastAccuracy) + "m")
                + " fixAge=" + (age < 0 ? "never" : age + "s")
                + " speed=" + (kmh < 0 ? "--" : Math.round(kmh) + " km/h")
                + " error=" + lastError;
    }

    /** Newer Android allows this only with a location permission, and only from the screen in front.
        Approximate location is enough to start; GPS itself is requested only with precise permission. */
    static void start(Context c) {
        if (!hasLocation(c)) return;
        try { c.startForegroundService(new Intent(c, DriveService.class)); } catch (RuntimeException e) { /* Tried again the next time the home screen shows. */ }
    }

    @Override public void onCreate() {
        super.onCreate();
        log(this);
        restoreOpenDrive(); // power-cut drive: resume or close into history
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("drive", "Trip and speed", NotificationManager.IMPORTANCE_MIN));
        try {
            startForeground(1, new Notification.Builder(this, "drive").setSmallIcon(R.drawable.ic_maps).setContentTitle("Following your trip").build());
        } catch (RuntimeException e) { // Android restarted it in the background, which newer versions refuse.
            stopSelf();
            return;
        }
        // v1.6.37: sticky foreground service = wake backstop.
        Welcome.watch(getApplicationContext());
        Welcome.pollScreenState(getApplicationContext(), "drive service start");
        main.post(tick);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) { listen(false); return START_STICKY; }

    /** Closed from the recent apps list: stop using GPS. */
    @Override public void onTaskRemoved(Intent i) { save(); stopSelf(); }

    @Override public void onDestroy() {
        main.removeCallbacks(tick);
        main.removeCallbacks(releaseChime);
        releaseChime.run();
        try { getSystemService(LocationManager.class).removeUpdates(this); } catch (RuntimeException ignored) {}
        listening = false;
        registered.clear();
        listeningProviders = "none";
        gpsState = "stopped";
        kmh = -1;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private List<String> desiredProviders(LocationManager lm) {
        List<String> out = new ArrayList<>();
        // GPS first on this Topway unit: fused can exist yet never deliver a
        // fix, which was the v1.6.20 failure. Register one fallback too, but
        // onLocationChanged arbitrates so fixes cannot double-count distance.
        if (hasFine(this)) out.add(LocationManager.GPS_PROVIDER);
        // Register both possible fallbacks; only fallbackProvider is accepted
        // at a time, so a disabled/dead network provider can yield to fused
        // (and vice versa) without alternating fixes double-counting.
        try { if (lm.getProvider(LocationManager.NETWORK_PROVIDER) != null) out.add(LocationManager.NETWORK_PROVIDER); }
        catch (RuntimeException ignored) { }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                if (lm.getProvider(LocationManager.FUSED_PROVIDER) != null
                        && !out.contains(LocationManager.FUSED_PROVIDER)) out.add(LocationManager.FUSED_PROVIDER);
            } catch (RuntimeException ignored) { }
        }
        return out;
    }

    private void refreshProviderDiag(LocationManager lm) {
        listeningProviders = registered.isEmpty() ? "none" : String.join("+", registered);
        List<String> enabled = new ArrayList<>();
        if (lm != null) {
            for (String p : registered) {
                try { if (lm.isProviderEnabled(p)) enabled.add(p); } catch (RuntimeException ignored) { }
            }
            try { gpsEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER); }
            catch (RuntimeException ignored) { }
        }
        enabledProviders = enabled.isEmpty() ? "none" : String.join("+", enabled);
        if (fallbackProvider == null || !registered.contains(fallbackProvider)
                || (lm != null && !enabled.contains(fallbackProvider))) {
            for (String p : registered) {
                if (!LocationManager.GPS_PROVIDER.equals(p) && enabled.contains(p)) { fallbackProvider = p; break; }
            }
        }
        boolean live = lastFixAt > 0 && SystemClock.elapsedRealtime() - lastFixAt < 8000;
        gpsState = !listening ? "not listening"
                : live ? "live " + lastProvider
                : fallbackActive ? "fallback " + fallbackProvider
                : registered.contains(LocationManager.GPS_PROVIDER) ? (gpsEnabled ? "waiting for GPS" : "GPS off, fallback ready")
                : "approximate fallback";
    }

    private void listen(boolean force) {
        notePermission();
        Diag.init(this);
        long now = SystemClock.elapsedRealtime();
        lastListenAttempt = now;
        if (!hasLocation(this)) {
            gpsState = "permission denied";
            lastError = "location permission denied";
            return;
        }
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm == null) {
            gpsState = "no LocationManager";
            lastError = "LocationManager unavailable";
            return;
        }
        List<String> desired = desiredProviders(lm);
        if (!force && listening && registered.containsAll(desired)
                && desired.containsAll(registered)) {
            refreshProviderDiag(lm);
            return;
        }
        // Permission upgrade/downgrade changes the desired set; removeUpdates
        // is all-or-nothing for this listener, so rebuild the registration.
        if (force || (listening && !desired.containsAll(registered))) {
            try { lm.removeUpdates(this); } catch (RuntimeException ignored) { }
            registered.clear();
            listening = false;
            lastRelisten = now;
        }
        for (String provider : desired) {
            if (registered.contains(provider)) continue;
            try {
                // minTime 0: take every fix the receiver produces (usually 1 Hz).
                lm.requestLocationUpdates(provider, 0, 0, this);
                registered.add(provider);
                if (!LocationManager.GPS_PROVIDER.equals(provider) && fallbackProvider == null) fallbackProvider = provider;
            } catch (RuntimeException e) {
                lastError = provider + ": " + e.getClass().getSimpleName();
                Diag.log("GPS listen failed " + lastError);
            }
        }
        listening = !registered.isEmpty();
        if (listening && (force || listenStartedAt == 0)) listenStartedAt = now;
        if (!registered.contains(LocationManager.GPS_PROVIDER)) fallbackActive = fallbackProvider != null;
        refreshProviderDiag(lm);
        Diag.log("GPS listen" + (force ? " (relisten)" : "") + ": permission=" + permissionState
                + " providers=" + listeningProviders + " enabled=" + enabledProviders);
    }

    /** Notices a lost signal, keeps providers alive, and saves now and then
        because the power goes without warning. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Welcome.pollScreenState(getApplicationContext(), "drive service");
            long t = SystemClock.elapsedRealtime();
            // v1.6.44: GPS watchdog/relisten/save + diag commits
            // during the intro steal CPU from frame decode
            // (Johal diag: stalls + audio -38 mid-video). Defer
            // the whole tick body until the intro settles.
            if (Welcome.introBusy()) { main.postDelayed(this, 2000); return; }
            notePermission();
            if (!hasLocation(DriveService.this)) {
                if (listening) {
                    try { getSystemService(LocationManager.class).removeUpdates(DriveService.this); }
                    catch (RuntimeException ignored) { }
                    registered.clear();
                    listening = false;
                    listeningProviders = "none";
                    gpsState = "permission denied";
                    Diag.log("GPS stopped: location permission removed");
                }
            } else if (!listening) {
                if (t - lastListenAttempt > 15000) listen(false);
            } else {
                LocationManager lm = getSystemService(LocationManager.class);
                refreshProviderDiag(lm);
                long gpsBase = Math.max(listenStartedAt, gpsSeenAt);
                if (!fallbackActive && fallbackProvider != null
                        && registered.contains(LocationManager.GPS_PROVIDER)
                        && gpsBase > 0 && t - gpsBase > 12000) {
                    fallbackActive = true;
                    refreshProviderDiag(lm);
                    Diag.log("GPS watchdog: no GPS fix for 12s, accepting " + fallbackProvider + " fallback");
                }
                long fixBase = Math.max(listenStartedAt, lastFix);
                if (fixBase > 0 && t - fixBase > 60000 && t - lastRelisten > 60000) {
                    Diag.log("GPS watchdog: no accepted fix for 60s, relistening");
                    listen(true);
                }
            }
            if (lastFix > 0 && t - lastFix > 8000) {
                boolean wasLive = kmh >= 0;
                overspeedFixes = 0; // Stale speed never chimes; warned stays until a real fix re-arms it.
                kmh = -1;
                smoothKmh = -1; speedGate.reset();
                int before = trip.mode;
                boolean modeChanged = trip.update(t, -1, 0);
                if (modeChanged) { noteMode(before); save(); }
                if (wasLive || modeChanged) changed();
            } else if (lastFix == 0 && kmh >= 0) {
                kmh = -1;
                smoothKmh = -1; speedGate.reset();
            }
            if (t - lastSave > 30000) save();
            // v1.6.46: poll fast while dark so wake is caught
            // ~0.7s after screen-on, not up to 2s (purple root
            // before S, Johal video 96b7).
            android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
            main.postDelayed(this, pm != null && !pm.isInteractive() ? 700 : 2000);
        }
    };

    @Override public void onLocationChanged(Location l) {
        long t = SystemClock.elapsedRealtime();
        String provider = l.getProvider();
        boolean gps = LocationManager.GPS_PROVIDER.equals(provider);
        if (gps) {
            gpsSeenAt = t;
            if (fallbackActive) {
                fallbackActive = false;
                refreshProviderDiag(getSystemService(LocationManager.class));
                Diag.log("GPS recovered: fallback off");
            }
        } else if (fallbackProvider != null && !fallbackProvider.equals(provider)) {
            return; // Registered spare fallback only; accepting both would double-count.
        } else if (registered.contains(LocationManager.GPS_PROVIDER) && gpsEnabled && !fallbackActive) {
            long gpsBase = Math.max(listenStartedAt, gpsSeenAt);
            if (gpsBase > 0 && t - gpsBase < 12000) return; // GPS gets first chance; no double-counting.
            fallbackActive = true;
            refreshProviderDiag(getSystemService(LocationManager.class));
            Diag.log("GPS fallback accepted: " + provider);
        }
        if (last != null && t - lastFix < 700) return; // Burst/echo fix: would double-count distance.
        // Filter junk fixes, the main cause of a jumpy speed needle.
        // Approximate/network fixes are naturally coarse, so their ceiling
        // is higher; GPS keeps the strict 40 m gate.
        float accuracyLimit = gps ? 40 : 200;
        if (l.hasAccuracy() && l.getAccuracy() > accuracyLimit && last != null && t - lastFix < 10000) return;
        if (last != null) {
            double dt = (l.getElapsedRealtimeNanos() - last.getElapsedRealtimeNanos()) / 1e9;
            if (dt <= 0) return; // Same or older fix, e.g. fused echoing GPS.
            if (dt < 10 && last.distanceTo(l) / dt > 55) return; // >198 km/h jump.
        }
        Store.satelliteTime(this, l.getTime());
        double km = 0;
        if (last != null) {
            km = Logic.kmBetween((l.getElapsedRealtimeNanos() - last.getElapsedRealtimeNanos()) / 1e9, last.distanceTo(l), l.hasSpeed(), l.getSpeed(), l.hasAccuracy() ? l.getAccuracy() : 999);
        }
        double derivedKmh = 0; long lastFixPrev = lastFix;
        if (last != null) {
            double dt = (l.getElapsedRealtimeNanos() - last.getElapsedRealtimeNanos()) / 1e9;
            if (dt > 0) derivedKmh = last.distanceTo(l) / dt * 3.6;
        }
        last = l;
        lastFix = t;
        lastFixAt = t;
        lastError = "none";
        lastAccuracy = l.hasAccuracy() ? l.getAccuracy() : -1;
        if (l.getProvider() != null) lastProvider = l.getProvider();
        double raw = l.hasSpeed() ? l.getSpeed() * 3.6
                : lastFixPrev > 0 ? derivedKmh : 0; // provider without speed: distance/dt
        // Stationary gate: parked vendor speed wanders to 8 km/h
        // (Johal video); only believable motion opens the gate.
        raw = speedGate.apply(raw, derivedKmh, l.hasAccuracy() ? l.getAccuracy() : 999);
        if (!speedGate.moving) km = 0; // jitter adds no trip distance
        // Exponential smoothing: fast to follow real acceleration, slow to
        // chase one bad fix. Big genuine changes still land within ~2 s.
        if (smoothKmh < 0 || Math.abs(raw - smoothKmh) > 25) smoothKmh = raw;
        else smoothKmh += (raw - smoothKmh) * 0.45;
        kmh = smoothKmh < 1 ? 0 : smoothKmh;
        checkOverspeed();
        if (km > 0) log.add(l.getTime(), km);
        int before = trip.mode;
        if (trip.update(t, kmh, km)) { noteMode(before); save(); }
        changed();
    }

    private void save() {
        lastSave = SystemClock.elapsedRealtime();
        android.content.SharedPreferences.Editor e = Store.prefs(this).edit()
                .putString("km", log.save())
                .putString("drive history", history(this).save());
        // The open drive is saved as we go (start:lastSeen:km) because the
        // power usually goes without warning; on the next start it is either
        // resumed (quick restart) or closed into history (car was off).
        if (driveStartWall > 0)
            e.putString("drive open", driveStartWall + ":" + Store.now() + ":"
                    + String.format(java.util.Locale.ROOT, "%.2f", driveKm()));
        else e.remove("drive open");
        e.apply();
        Store.alive(this);
    }

    private double driveKm() { return driveBaseKm + Math.max(0, trip.km - driveTripAtStart); }

    /** Trip mode changed: open a history segment on DRIVE, close it on PARKED. */
    private void noteMode(int before) {
        if (before != Logic.Trip.DRIVE && trip.mode == Logic.Trip.DRIVE) {
            if (driveStartWall == 0) { // Fresh segment (not a restored one).
                driveStartWall = Store.now();
                driveBaseKm = 0;
                driveTripAtStart = trip.km;
            }
        } else if (before != Logic.Trip.PARKED && trip.mode == Logic.Trip.PARKED && driveStartWall > 0) {
            // Parked was declared after ~1 min still; end the drive there.
            long end = Math.max(driveStartWall, Store.now() - 60000);
            if (history(this).add(driveStartWall, end, driveKm()))
                Diag.log("Drive recorded: " + String.format(java.util.Locale.ROOT, "%.1f", driveKm()) + " km");
            driveStartWall = 0;
            driveBaseKm = 0;
        }
    }

    /** A drive left open by a power cut: resume it if the car was only off
        briefly, otherwise close it into history at its last seen time. */
    private void restoreOpenDrive() {
        String open = Store.prefs(this).getString("drive open", null);
        if (open == null || driveStartWall > 0) return;
        String[] f = open.split(":");
        if (f.length != 3) return;
        try {
            long start = Long.parseLong(f[0]), seen = Long.parseLong(f[1]);
            double km = Double.parseDouble(f[2]);
            if (start <= 0 || seen < start) return;
            if (Store.clockSet(this) && Store.now() - seen > 10 * 60000L) {
                if (history(this).add(start, seen, km))
                    Diag.log("Drive closed after power cut: " + String.format(java.util.Locale.ROOT, "%.1f", km) + " km");
                Store.prefs(this).edit().remove("drive open")
                        .putString("drive history", history(this).save()).apply();
            } else {
                driveStartWall = start;
                driveBaseKm = km;
                driveTripAtStart = trip.km;
            }
        } catch (NumberFormatException e) { /* Unreadable: ignore it. */ }
    }

    private static void changed() { if (onChange != null) onChange.run(); }

    @Override public void onStatusChanged(String p, int s, Bundle b) {
        Diag.log("GPS provider status: " + p + "=" + s);
    }

    @Override public void onProviderEnabled(String p) {
        Diag.log("GPS provider enabled: " + p);
        if (LocationManager.GPS_PROVIDER.equals(p)) {
            gpsEnabled = true;
            fallbackActive = false;
            gpsSeenAt = 0;
            listenStartedAt = SystemClock.elapsedRealtime(); // Give GPS its 12s first chance again.
        }
        if (!LocationManager.GPS_PROVIDER.equals(p)
                && (!registered.contains(LocationManager.GPS_PROVIDER) || !gpsEnabled)) {
            fallbackProvider = p;
            fallbackActive = true;
        }
        listen(false); // Re-register if this provider was missing; harmless if already listening.
        refreshProviderDiag(getSystemService(LocationManager.class));
        changed();
    }

    @Override public void onProviderDisabled(String p) {
        Diag.log("GPS provider disabled: " + p);
        if (LocationManager.GPS_PROVIDER.equals(p)) {
            gpsEnabled = false;
            fallbackActive = fallbackProvider != null && registered.contains(fallbackProvider);
            if (!fallbackActive) { kmh = -1; smoothKmh = -1; speedGate.reset(); overspeedFixes = 0; }
        } else if (p != null && p.equals(fallbackProvider)
                && (!registered.contains(LocationManager.GPS_PROVIDER) || !gpsEnabled)) {
            fallbackProvider = null; // refreshProviderDiag picks an enabled spare, if any.
            fallbackActive = false;
            kmh = -1; smoothKmh = -1; speedGate.reset(); overspeedFixes = 0;
        }
        // Keep the listener registered: Android then tells us when the
        // provider comes back instead of leaving GPS dead until restart.
        refreshProviderDiag(getSystemService(LocationManager.class));
        if (!gpsEnabled && fallbackProvider != null) fallbackActive = true;
        refreshProviderDiag(getSystemService(LocationManager.class));
        changed();
    }

    /** One soft chime on crossing the Overspeed warning threshold, using the
        same smoothed speed the gauge shows. No repeat while staying above;
        re-arms only 5 km/h below the threshold. Two consecutive fixes above
        are required, so a single GPS spike stays silent. */
    private void checkOverspeed() {
        // Same threshold as the red speed warning; old pref until first set.
        int limit = Store.prefs(this).contains("limit") ? Store.prefs(this).getInt("limit", 0)
                : Store.prefs(this).getInt("overspeed", 100);
        limit = Logic.overspeedKmh(limit, Store.prefs(this).getInt("units", 0) != 0);
        if (limit == 0) { overspeedWarned = false; overspeedFixes = 0; return; }
        if (kmh < 0) { overspeedFixes = 0; return; } // No signal: never chime, never re-arm on missing data.
        // Re-arm 2 below, not 5: testing around the threshold, slowing
        // only a little then speeding up again stayed silent and felt
        // random (Johal, 30 Dec 2026).
        if (kmh <= limit - 2) { overspeedWarned = false; overspeedFixes = 0; return; }
        if (kmh <= limit) { overspeedFixes = 0; return; } // Hysteresis band: state unchanged.
        if (overspeedWarned) return;
        // One fix is enough when clearly over; two only for a marginal
        // crossing, so brief exceedances are not missed between fixes.
        if (kmh <= limit + 2 && ++overspeedFixes < 2) return;
        overspeedWarned = true;
        overspeedFixes = 0;
        if (Store.prefs(this).getBoolean("muted", false)) {
            Diag.log("Overspeed chime suppressed (muted): " + Math.round(kmh) + " km/h, warning at " + limit);
            return;
        }
        Diag.log("Overspeed chime: " + Math.round(kmh) + " km/h, warning at " + limit);
        chime();
    }

    /** Johal's chosen tone (29 Dec 2026): the Hyundai-style sample F he
        approved, reduced to a single beep at his request — one 1319 Hz note
        with a quiet 2638 Hz harmonic (0.5 / 0.15), 8 ms attack, exponential
        decay over about 0.6 s. Synthesized, no file. Played as media, so
        the display volume and mute still govern it. */
    private void chime() {
        try {
            int rate = 44100, frames = (int) (rate * 0.7); // 0.7 s; decay done by ~0.6 s.
            short[] samples = new short[frames];
            for (int i = 0; i < frames; i++) {
                double t = i / (double) rate;
                double attack = Math.min(1, t / 0.008);
                double decay = Math.exp(-t * 6);
                double tail = Math.min(1, (frames - i) / (0.020 * rate)); // No click at the end.
                double v = (0.5 * Math.sin(2 * Math.PI * 1319 * t) + 0.15 * Math.sin(2 * Math.PI * 2638 * t)) * attack * decay * tail;
                samples[i] = (short) Math.round(v * Short.MAX_VALUE * 0.72);
            }
            main.removeCallbacks(releaseChime);
            releaseChime.run();
            chimeTrack = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(samples.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            chimeTrack.write(samples, 0, samples.length);
            chimeTrack.play();
            main.postDelayed(releaseChime, 900);
        } catch (RuntimeException e) {
            Diag.log("Overspeed chime failed: " + e.getClass().getSimpleName());
            releaseChime.run();
        }
    }
}
