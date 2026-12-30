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
    static Runnable onChange;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Location last;
    private long lastFix, lastSave;
    private double smoothKmh = -1; // Smoothed display speed; -1 = no signal.
    private boolean listening;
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

    /** Newer Android allows this only with the location permission, and only from the screen in front. */
    static void start(Context c) {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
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
        main.post(tick);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) { listen(); return START_STICKY; }

    /** Closed from the recent apps list: stop using GPS. */
    @Override public void onTaskRemoved(Intent i) { save(); stopSelf(); }

    @Override public void onDestroy() {
        main.removeCallbacks(tick);
        main.removeCallbacks(releaseChime);
        releaseChime.run();
        try { getSystemService(LocationManager.class).removeUpdates(this); } catch (RuntimeException ignored) {}
        listening = false;
        kmh = -1;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private void listen() {
        if (listening || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        LocationManager lm = getSystemService(LocationManager.class);
        // ONE provider only: registering GPS and fused together double-counted
        // distance (each fix added speed x dt). Prefer fused on Android 12+
        // (blends sensors, steadier on head units), else raw GPS.
        String provider = LocationManager.GPS_PROVIDER;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try { if (lm.getProvider(LocationManager.FUSED_PROVIDER) != null) provider = LocationManager.FUSED_PROVIDER; }
            catch (RuntimeException ignored) { }
        }
        try {
            // minTime 0: take every fix the receiver produces (usually 1 Hz)
            // instead of asking Android to thin them to one a second.
            lm.requestLocationUpdates(provider, 0, 0, this);
            listening = true;
            lastProvider = provider;
            Diag.init(this);
            Diag.log("GPS provider: " + provider);
        } catch (RuntimeException e) {
            if (!LocationManager.GPS_PROVIDER.equals(provider)) {
                try {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, this);
                    listening = true;
                    lastProvider = LocationManager.GPS_PROVIDER;
                } catch (RuntimeException ignored) { /* No GPS: fuel meter without speed. */ }
            }
        }
    }

    /** Notices a lost signal, and saves now and then because the power goes without warning. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long t = SystemClock.elapsedRealtime();
            if (t - lastFix > 8000) {
                overspeedFixes = 0; // Stale speed never chimes; warned stays until a real fix re-arms it.
                kmh = -1;
                smoothKmh = -1;
                int before = trip.mode;
                if (trip.update(t, -1, 0)) { noteMode(before); save(); }
                changed();
            }
            if (t - lastSave > 30000) save();
            main.postDelayed(this, 2000);
        }
    };

    @Override public void onLocationChanged(Location l) {
        long t = SystemClock.elapsedRealtime();
        if (last != null && t - lastFix < 700) return; // Burst/echo fix: would double-count distance.
        // Filter junk fixes, the main cause of a jumpy speed needle:
        // very poor accuracy, duplicates from the second provider, and
        // teleports (implied speed no Swift will ever do).
        if (l.hasAccuracy() && l.getAccuracy() > 40 && last != null && t - lastFix < 10000) return;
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
        lastAccuracy = l.hasAccuracy() ? l.getAccuracy() : -1;
        if (l.getProvider() != null) lastProvider = l.getProvider();
        double raw = l.hasSpeed() ? l.getSpeed() * 3.6
                : lastFixPrev > 0 ? derivedKmh : 0; // provider without speed: distance/dt
        if (raw < 3) raw = 0; // Standing still: GPS wander is not motion.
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

    @Override public void onStatusChanged(String p, int s, Bundle b) {}
    @Override public void onProviderEnabled(String p) {}
    @Override public void onProviderDisabled(String p) { kmh = -1; smoothKmh = -1; overspeedFixes = 0; listening = false; changed(); }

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
