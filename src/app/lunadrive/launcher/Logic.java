package app.lunadrive.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/** The rules behind the home screen. Plain Java with no Android in it, so test/LogicTest.java can check it on a computer. */
final class Logic {
    private Logic() {}

    // ---- Air quality, on India's scale (CPCB breakpoints, 24 hour averages in µg/m³) ----
    private static final double[][] PM25 = {{30, 50}, {60, 100}, {90, 200}, {120, 300}, {250, 400}, {380, 500}};
    private static final double[][] PM10 = {{50, 50}, {100, 100}, {250, 200}, {350, 300}, {430, 400}, {510, 500}};
    static final int[] AQI_TOP = {50, 100, 200, 300, 400, 500};
    static final String[] AQI_WORD = {"good", "satisfactory", "moderate", "poor", "very poor", "severe"};
    static final int[] AQI_COLOUR = {0xFF4FA84B, 0xFF9CC24A, 0xFFE8CF2E, 0xFFEE9330, 0xFFE2392F, 0xFFA01C4C};

    private static double sub(double v, double[][] table) {
        double lo = 0, index = 0;
        for (double[] step : table) {
            if (v <= step[0]) return index + (v - lo) * (step[1] - index) / (step[0] - lo);
            lo = step[0];
            index = step[1];
        }
        return 500;
    }

    /** 0 means not known: India's rule asks for at least 16 of the 24 hours. */
    static int aqi(double[] pm25, double[] pm10) {
        double a = average(pm25), b = average(pm10);
        if (Double.isNaN(a) && Double.isNaN(b)) return 0;
        double worst = Math.max(Double.isNaN(a) ? 0 : sub(a, PM25), Double.isNaN(b) ? 0 : sub(b, PM10));
        return (int) Math.max(1, Math.round(worst));
    }

    private static double average(double[] hours) {
        double sum = 0;
        int n = 0;
        for (double h : hours) if (!Double.isNaN(h) && h >= 0) { sum += h; n++; }
        return n < 16 ? Double.NaN : sum / n;
    }

    /** The US scale, used outside India. */
    static final int[] US_TOP = {50, 100, 150, 200, 300, 500};
    static final String[] US_WORD = {"good", "moderate", "poor", "unhealthy", "very bad", "hazardous"};

    static int band(int aqi, int[] top) {
        for (int i = 0; i < top.length; i++) if (aqi <= top[i]) return i;
        return top.length - 1;
    }

    // ---- Units ----
    static final int METRIC = 0, US = 1, UK = 2;
    static final String[] UNITS = {"km, km/h, °C", "Miles, mph, °F", "Miles, mph, °C"};
    static int units = METRIC;
    static boolean h24;

    static int unitsFor(String country) { return country.equals("US") || country.equals("LR") ? US : country.equals("GB") ? UK : METRIC; }
    static double dist(double km) { return units == METRIC ? km : km / 1.609344; }
    static String distUnit() { return units == METRIC ? "km" : "mi"; }
    static String speedUnit() { return units == METRIC ? "km/h" : "mph"; }
    static String deg(double celsius) { return Math.round(units == US ? celsius * 9 / 5 + 32 : celsius) + "°"; }
    static String degUnit() { return units == US ? "F" : "C"; }
    /** Plausible air temperature in Celsius; anything else is bad data (e.g. Fahrenheit mislabelled). */
    static boolean saneTemp(double celsius) { return celsius >= -50 && celsius <= 55; }
    // CNG is sold by the kilogram everywhere, so with kg only the distance follows the units.
    static double volume(double amount, boolean cng) { return cng ? amount : volume(amount); }
    static String volumeUnit(boolean cng) { return cng ? "kg" : volumeUnit(); }
    static double economy(double kmpl, boolean cng) { return cng ? dist(kmpl) : economy(kmpl); }
    static String economyUnit(boolean cng) { return !cng ? economyUnit() : units == METRIC ? "km per kg" : "miles per kg"; }
    static double volume(double litres) { return units == METRIC ? litres : litres / (units == US ? 3.785411784 : 4.54609); }
    static String volumeUnit() { return units == METRIC ? "L" : "gal"; }
    static double economy(double kmpl) { return units == METRIC ? kmpl : dist(kmpl) * (units == US ? 3.785411784 : 4.54609); }
    static String economyUnit() { return units == METRIC ? "km per litre" : "miles per gal"; }
    static String hour(int h) { return h24 ? String.format(Locale.ROOT, "%02d:00", h) : (h % 12 == 0 ? 12 : h % 12) + (h < 12 ? " AM" : " PM"); }

    // ---- The layout: seven panels that fill any screen ----
    static final int CAR = 0, MAP = 1, AIR = 2, ROWS = 3, MUSIC = 4, MUTE = 5, APPS = 6, SHEET = 7;

    /**
     * Drawn for 1280x660 (or 912x1046 upright) and then enlarged or reduced as a whole to the largest size that fits.
     * Whatever is left over is shared between the panels, so there are no bars at the sides.
     */
    static final class Grid {
        final boolean tall;
        /** Real pixels for each layout unit. */
        final float scale;
        /** Design units across/down the visible area. One of these equals the
            design size (1280 or 660 wide, 912 or 1046 tall); the other grows
            with the screen's aspect, so layout code that anchors to dw/dh
            fills the whole window instead of leaving an empty strip when the
            usable area (e.g. above a factory NaviBar) is wider than 1280x660. */
        final int dw, dh;
        /** x, y, width and height of each panel, in layout units. */
        final int[][] at = new int[8][];

        Grid(int width, int height) {
            float wide = Math.min(width / 1280f, height / 660f), up = Math.min(width / 912f, height / 1046f);
            tall = up > wide;
            scale = Math.max(.1f, tall ? up : wide);
            dw = Math.max(tall ? 912 : 1280, Math.round(width / scale));
            dh = Math.max(tall ? 1046 : 660, Math.round(height / scale));
            int w = dw, h = dh, g = 12, m = 16;
            int ex = w - (tall ? 912 : 1280), ey = h - (tall ? 1046 : 660);
            if (tall) {
                int l = 440 + ex / 2, r = w - 2 * m - g - l, x = m + l + g, more = Math.round(ey * .6f);
                int car = 628 + more, map = 250 + Math.round(more * .4f), air = 112 + Math.round(more * .2f);
                int y = m + car + g, rest = h - m - y, music = Math.round((rest - g) * .69f);
                at[CAR] = new int[] {m, m, l, car};
                at[MAP] = new int[] {x, m, r, map};
                at[AIR] = new int[] {x, m + map + g, r, air};
                at[ROWS] = new int[] {x, m + map + air + 2 * g, r, car - map - air - 2 * g};
                at[APPS] = new int[] {m, y, l, rest};
                at[MUSIC] = new int[] {x, y, r, music};
                at[MUTE] = new int[] {x, y + music + g, r, rest - music - g};
                at[SHEET] = new int[] {m, m, w - 2 * m, car}; // Car Home original: left-anchored sheet (Johal, 30 Dec 2026).
            } else {
                int a = 440 + Math.round(ex * .34f), b = 428 + Math.round(ex * .36f), c = w - 2 * m - 2 * g - a - b;
                int h1 = 250 + Math.round(ey * .4f), h2 = 112 + Math.round(ey * .2f), h3 = h - 2 * m - 2 * g - h1 - h2;
                int x2 = m + a + g, x3 = x2 + b + g, y2 = m + h1 + g, y3 = y2 + h2 + g;
                at[CAR] = new int[] {m, m, a, h - 2 * m};
                at[MAP] = new int[] {x2, m, b, h1};
                at[AIR] = new int[] {x2, y2, b, h2};
                at[ROWS] = new int[] {x2, y3, b, h3};
                at[MUSIC] = new int[] {x3, m, c, h1};
                at[MUTE] = new int[] {x3, y2, c, h2};
                at[APPS] = new int[] {x3, y3, c, h3};
                at[SHEET] = new int[] {m, m, a + g + b, h - 2 * m}; // Car Home original: sheet over the left panels, not centred.
            }
        }
    }

    // ---- Weather: an alert only when it matters, most dangerous first ----
    static final class Sky {
        /** Null when there is nothing to warn about. */
        String alert;
        String text;
        String icon;
    }

    /**
     * rain and codes are 15 minute steps: [0] is the 15 minutes up to now, [1] the next 15 minutes, up to [4].
     * Visibility in metres, NaN when unknown.
     */
    static Sky sky(double temp, int code, double visibility, double gust, boolean day, double[] rain, int[] codes) {
        Sky s = new Sky();
        String t = deg(temp);
        boolean cold = temp <= 1, snowing = code >= 71 && code <= 77 || code == 85 || code == 86;
        int storm = -1, wet = -1;
        for (int i = 0; i < codes.length && i <= 4 && storm < 0; i++) if (codes[i] >= 95) storm = i;
        if (code >= 95) storm = 0;
        for (int i = 1; i < rain.length && i <= 4 && wet < 0; i++) if (rain[i] >= 0.2) wet = i;
        boolean raining = rain.length > 0 && rain[0] >= 0.1;
        if (visibility < 500) {
            s.alert = visibility < 200 ? "Dense fog" : "Fog";
            s.text = "See " + Math.max(10, Math.round(visibility * (units == METRIC ? 1 : 1.0936) / 10) * 10) + (units == METRIC ? " m, " : " yd, ") + t;
            s.icon = "fog";
        } else if (storm >= 0) {
            s.alert = storm == 0 ? "Storm now" : "Storm soon";
            s.text = when(storm, "Drive slowly") + ", " + t;
            s.icon = "storm";
        } else if (code == 56 || code == 57 || code == 66 || code == 67) {
            s.alert = "Icy rain";
            s.text = "Slippery, " + t;
            s.icon = "snow";
        } else if (snowing) {
            s.alert = "Snow";
            s.text = "Now, " + t;
            s.icon = "snow";
        } else if (raining && cold) {
            s.alert = "Icy roads";
            s.text = "Slippery, " + t;
            s.icon = "snow";
        } else if (raining && rain[0] >= 1.9) {
            s.alert = "Heavy rain";
            s.text = "Now, " + t;
            s.icon = "rain";
        } else if (!raining && wet > 0) {
            s.alert = cold ? "Snow soon" : "Rain soon";
            s.text = when(wet, "") + ", " + t;
            s.icon = cold ? "snow" : "rain";
        } else if (gust >= 50) {
            s.alert = "Strong wind";
            s.text = Math.round(dist(gust)) + " " + speedUnit() + ", " + t;
            s.icon = "wind";
        } else if (temp >= 42) {
            s.alert = "Very hot";
            s.text = t + " outside";
            s.icon = "hot";
        } else {
            s.text = word(code);
            s.icon = icon(code, day);
        }
        return s;
    }

    private static String when(int step, String now) {
        return step == 0 ? now : step == 1 ? "In a few min" : "In " + (step - 1) * 15 + " min";
    }

    static String word(int c) {
        return c <= 1 ? "Clear" : c == 2 ? "Some cloud" : c == 3 ? "Cloudy" : c <= 48 ? "Misty" : c <= 57 ? "Drizzle"
            : c <= 67 ? "Rain" : c <= 77 ? "Snow" : c <= 82 ? "Rain" : c <= 86 ? "Snow" : "Storm";
    }

    static String icon(int c, boolean day) {
        return c <= 1 ? (day ? "sun" : "moon") : c <= 3 ? "cloud" : c <= 48 ? "fog" : c >= 95 ? "storm" : c >= 71 && c <= 77 || c == 85 || c == 86 ? "snow" : "rain";
    }

    // ---- Day or night, from the sun's height above the horizon ----
    static boolean isDay(long now, double lat, double lon) {
        double d = now / 86400000.0 - 10957.5; // Days since noon on 1 January 2000, UTC.
        double g = Math.toRadians(357.529 + 0.98560028 * d), q = 280.459 + 0.98564736 * d;
        double l = Math.toRadians(q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2 * g)), e = Math.toRadians(23.439);
        double ra = Math.atan2(Math.cos(e) * Math.sin(l), Math.cos(l)), dec = Math.asin(Math.sin(e) * Math.sin(l));
        double hour = Math.toRadians((18.697374558 + 24.06570982441908 * d) % 24 * 15 + lon) - ra, la = Math.toRadians(lat);
        return Math.toDegrees(Math.asin(Math.sin(la) * Math.sin(dec) + Math.cos(la) * Math.cos(dec) * Math.cos(hour))) > -0.833;
    }

    // ---- Kilometres driven, remembered with their time so fuel used since any refuel can be worked out ----
    static final class DriveLog {
        private final List<long[]> times = new ArrayList<>();
        private final List<Double> totals = new ArrayList<>();
        double total;

        static DriveLog parse(String saved) {
            DriveLog l = new DriveLog();
            try {
                for (String part : saved.split(";")) {
                    if (part.isEmpty()) continue;
                    int i = part.indexOf(':');
                    if (i < 0) l.total = Double.parseDouble(part);
                    else l.mark(Long.parseLong(part.substring(0, i)), Double.parseDouble(part.substring(i + 1)));
                }
            } catch (NumberFormatException e) { /* Keep what was readable. */ }
            if (!l.totals.isEmpty()) l.total = Math.max(l.total, l.totals.get(l.totals.size() - 1));
            return l;
        }

        String save() {
            StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "%.3f", total));
            for (int i = 0; i < times.size(); i++) b.append(String.format(Locale.ROOT, ";%d:%.3f", times.get(i)[0], totals.get(i)));
            return b.toString();
        }

        void add(long time, double km) {
            if (times.isEmpty()) mark(time, total);
            total += km;
            if (total - totals.get(totals.size() - 1) >= 2) mark(time, total);
        }

        /** A new time earlier than the last one means the clock moved back; the kilometres still count. */
        private void mark(long time, double at) {
            if (!times.isEmpty()) time = Math.max(time, times.get(times.size() - 1)[0]);
            times.add(new long[] {time});
            totals.add(at);
        }

        double since(long asOf) {
            if (times.isEmpty()) return 0;
            int i = times.size() - 1;
            while (i >= 0 && times.get(i)[0] > asOf) i--;
            if (i < 0) return total - totals.get(0);
            return total - totals.get(i);
        }

        /** Forgets the detail from before the last refuel, which is never needed again. */
        void forgetBefore(long asOf) {
            while (times.size() > 1 && (times.get(1)[0] <= asOf || times.size() > 3000)) { times.remove(0); totals.remove(0); }
        }

        int size() { return times.size(); }
    }

    // ---- Per-drive history: when each drive started/ended and how far it
    // went, so Johal can check how long and how many kilometres the car did
    // while lent out. Stored as "startMs:endMs:km;..." newest last, capped.
    static final class DriveHistory {
        static final int MAX = 60;
        static final class Drive {
            final long start, end; final double km;
            Drive(long start, long end, double km) { this.start = start; this.end = end; this.km = km; }
            long minutes() { return Math.max(1, Math.round((end - start) / 60000.0)); }
        }
        private final List<Drive> drives = new ArrayList<>();

        static DriveHistory parse(String saved) {
            DriveHistory h = new DriveHistory();
            if (saved == null) return h;
            for (String part : saved.split(";")) {
                if (part.isEmpty()) continue;
                String[] f = part.split(":");
                if (f.length != 3) continue;
                try {
                    long a = Long.parseLong(f[0]), b = Long.parseLong(f[1]);
                    double km = Double.parseDouble(f[2]);
                    if (a > 0 && b >= a && km >= 0 && km < 100000) h.drives.add(new Drive(a, b, km));
                } catch (NumberFormatException e) { /* Skip the unreadable entry. */ }
            }
            h.trim();
            return h;
        }

        String save() {
            StringBuilder b = new StringBuilder();
            for (Drive d : drives) {
                if (b.length() > 0) b.append(';');
                b.append(String.format(Locale.ROOT, "%d:%d:%.2f", d.start, d.end, d.km));
            }
            return b.toString();
        }

        /** Records a finished drive. Tiny shuffles (moving the car a few
            metres) are not drives worth remembering. */
        boolean add(long start, long end, double km) {
            if (start <= 0 || end < start || km < 0.3 && end - start < 120000) return false;
            drives.add(new Drive(start, end, Math.max(0, km)));
            trim();
            return true;
        }

        private void trim() { while (drives.size() > MAX) drives.remove(0); }
        Drive last() { return drives.isEmpty() ? null : drives.get(drives.size() - 1); }
        List<Drive> all() { return drives; }
        int size() { return drives.size(); }
    }

    // ---- Driving, or parked ----
    static final class Trip {
        static final int READY = 0, DRIVE = 1, PARKED = 2;
        int mode = READY;
        double km;
        private long started, still = -1, parked, last;
        private int fast;

        /** Times are milliseconds since the display started. kmh is below 0 when there is no satellite signal. Returns true on a change. */
        boolean update(long now, double kmh, double addKm) {
            int before = mode;
            last = now;
            fast = kmh > 8 ? fast + 1 : 0;
            if (fast >= 2 && mode != DRIVE) {
                // A long red light or jam is still the same trip.
                if (mode == READY || now - parked > 10 * 60000L) { km = 0; started = now; }
                mode = DRIVE;
            }
            km += addKm;
            if (mode == DRIVE) {
                if (kmh >= 3) still = -1;
                else if (still < 0) still = now;
                else if (now - still >= (kmh < 0 ? 120000 : 60000)) { mode = PARKED; parked = still; }
            }
            if (mode != DRIVE) still = -1;
            return mode != before;
        }

        long minutes() { return mode == READY ? 0 : Math.max(1, Math.round(((mode == DRIVE ? last : parked) - started) / 60000.0)); }
    }

    /** Stationary GPS gate (Johal, 1 Jan 2027: parked speed
        showed 6/8/4 km/h). Vendor speed at standstill wanders
        well past a simple deadband, so motion is a state with
        hysteresis: enter only on a believable moving fix
        (>=11 km/h reported or displacement-derived, accuracy
        permitting), leave after 3 consecutive near-still fixes.
        While not moving, display speed and distance are zero;
        once moving, genuine slow speed still shows. */
    static final class SpeedGate {
        boolean moving;
        private int stillFixes;
        double apply(double rawKmh, double derivedKmh, double accuracyM) {
            if (!moving) {
                boolean believable = accuracyM <= 25 || rawKmh >= 15 || derivedKmh >= 11;
                if (believable && (rawKmh >= 11 || derivedKmh >= 11)) {
                    moving = true; stillFixes = 0;
                } else return 0;
            }
            if (rawKmh < 4 && derivedKmh < 4) {
                if (++stillFixes >= 3) { moving = false; stillFixes = 0; return 0; }
            } else stillFixes = 0;
            return rawKmh;
        }
        void reset() { moving = false; stillFixes = 0; }
    }

    /** Kilometres between two position reports. Ignores the small drift GPS shows while standing still. */
    static double kmBetween(double seconds, double metres, boolean hasSpeed, double metresPerSecond, double accuracy) {
        if (seconds <= 0 || seconds > 1800) return 0;
        if (hasSpeed && seconds <= 5) return metresPerSecond < 0.8 ? 0 : metresPerSecond * seconds / 1000;
        // After a gap such as an underpass, use the straight line, if it is believable.
        return accuracy < 50 && metres > 50 && metres / seconds < 45 ? metres / 1000 : 0;
    }

    // ---- Downloads ----
    /** Copies a file and fails unless it is exactly the one expected: its size, and its sum if there is one. Reports the percentage done. */
    static void copyExactly(InputStream in, OutputStream out, int size, String sha256, IntConsumer percent) throws IOException {
        MessageDigest d;
        try { d = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        byte[] b = new byte[65536];
        int all = 0, last = 0;
        for (int n; (n = in.read(b)) > 0; ) {
            all += n;
            if (all > size) break;
            d.update(b, 0, n);
            out.write(b, 0, n);
            int now = (int) (all * 100L / size);
            if (now != last) percent.accept(last = now);
        }
        if (all != size || sha256 != null && !String.format(Locale.ROOT, "%064x", new BigInteger(1, d.digest())).equals(sha256)) throw new IOException("Not the expected file");
    }

    /** "1.2.3" from an address that ends in /releases/tag/v1.2.3 */
    static String release(String address) throws IOException {
        String v = address.substring(address.lastIndexOf('/') + 1);
        if (!address.contains("/releases/tag/") || !v.matches("v\\d{1,6}(\\.\\d{1,6}){0,3}")) throw new IOException("No release");
        return v.substring(1);
    }

    /** Whether version a comes after version b, number by number: 1.10 is after 1.9, and 1.1 is the same as 1.1.0. */
    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int m = i < x.length ? num(x[i]) : 0, n = i < y.length ? num(y[i]) : 0;
            if (m != n) return m > n;
        }
        return false;
    }

    /** Leading number of a version part ("12-johal" -> 12, junk -> 0): never throws. */
    private static int num(String part) {
        int v = 0; boolean any = false;
        for (int i = 0; i < part.length() && Character.isDigit(part.charAt(i)); i++) { v = v * 10 + part.charAt(i) - '0'; any = true; }
        return any ? v : 0;
    }

    // ---- Fuel meter ----
    static final int DOTS = 84;

    /** Lit columns of dots for one of the five rows, giving the slanted edge of the design. */
    static int lit(double share, int row) {
        int steps = (int) Math.round(Math.max(0, Math.min(1, share)) * DOTS);
        if (steps == 0) return 0;
        long lean = Math.round((4 - row * 2) * Math.min(1, (DOTS - steps) / 8.0));
        return (int) Math.max(1, Math.min(DOTS, steps + lean));
    }

    // ---- Startup voice ----
    /** Plays unless the car was off for under ten minutes. An unset clock says nothing about the gap, so it plays. */
    static boolean welcome(long now, long lastAlive) { return lastAlive == 0 || now < lastAlive || now - lastAlive >= 10 * 60000L; }

    // ---- Words ----
    /** Both times already shifted to local time, so "yesterday" changes at midnight here. */
    static String ago(long now, long then) {
        long days = Math.floorDiv(now, 86400000L) - Math.floorDiv(then, 86400000L);
        return days < 0 ? "" : days == 0 ? "today" : days == 1 ? "yesterday" : days + " days ago";
    }

    static String expiry(long days) {
        return days < 0 ? "Expired " + -days + (days == -1 ? " day ago" : " days ago") : days == 0 ? "Expires today" : days == 1 ? "Expires tomorrow" : "Expires in " + days + " days";
    }

    static String timer(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    // ---- Welcome animation timing (v1.2.2 hardware fixes) ----
    /** Frame-driven animation clock. Johal's Topway unit stalled the
        main thread mid-animation (MediaPlayer prepare, dashboard
        rebuild on insets change) and the old wall-clock timeline
        jumped straight past the glide: car centre, then home, no
        slide. This clock only advances by the time between actual
        drawn frames, capped per frame, so a stall SLOWS the
        animation instead of skipping phases. */
    static final class AnimClock {
        // 48ms cap (v1.2.3): even at a few fps on the vendor GPU the
        // 1.8s glide renders as many small visible steps in slow
        // motion, never a jump. Johal: glide started, then home.
        static final long MAX_FRAME_MS = 48;
        private long t;
        private long lastFrame = -1;
        int frames;
        int stalls;
        long maxDelta;
        /** Call once per drawn frame with a monotonic timestamp;
            returns animation time in ms. First frame is t=0. */
        long frame(long nowMs) { return frame(nowMs, MAX_FRAME_MS); }
        /** v1.6.50 (Johal ac517: wake stalls=25 maxDelta=653,
            preview stalls=0; headlight music drift-paused and
            HQ fell back to bundled dots): during the steady
            video segment the cap is larger so the picture
            timeline tracks wall time / headlight audio after a
            wake stall instead of slow-motioning behind it
            (frames skip, like any video player). Logo/glide/
            appearance keep the small cap for smooth motion. */
        long frame(long nowMs, long capMs) {
            frames++;
            if (lastFrame < 0) { lastFrame = nowMs; return t; }
            long delta = Math.max(0, nowMs - lastFrame);
            lastFrame = nowMs;
            if (delta > maxDelta) maxDelta = delta;
            if (delta > 100) stalls++;
            t += Math.min(delta, capMs);
            return t;
        }
        long time() { return t; }
        /** Pause/resume (reverse camera, detach): next frame
            must not count the paused gap, even with the large
            steady-video catch-up cap. */
        void resetGap() { lastFrame = -1; }
        /** v1.6.52 logo hold: freeze timeline at the S while
            wake decode catches up; lastFrame already updated
            by frame(), so release never jumps. */
        void holdAt(long maxT) { if (t > maxT) t = maxT; }
        void setTime(long timeMs) { t = Math.max(0, timeMs); }
    }

    /** Shine strength at a pixel: the band only ever shines where
        the badge itself is opaque. Zero badge alpha = zero shine,
        so no rectangle can show around the logo (Johal: "only the
        logo to shine"). */
    static int shineAlpha(int badgeAlpha, int bandAlpha) {
        return Math.max(0, Math.min(255, badgeAlpha)) * Math.max(0, Math.min(255, bandAlpha)) / 255;
    }

    /** Dark cover over the home screen while the welcome-animation
        decision is pending, so the first frame on cold start/wake
        is never the dashboard flashing before the animation
        (Johal, v1.2.1). Held only when an animation may be due;
        a quick return with the screen on throughout uncovers at
        once, with no dark delay. */
    static boolean holdCover(boolean animOn, boolean muted, boolean pendingAnim,
                             boolean armedScreenOff, boolean coldBootDue) {
        return animOn && (pendingAnim || armedScreenOff || coldBootDue); // muted pref must never disable flash protection (audit v1.4.0)
    }

    /** v1.2.5 (Johal: intro STILL flashes home before the S logo):
        how long the dark cover stays up after resume/first layout
        while a greeting may still be on its way. Root cause of the
        remaining flash: on wake, onResume ran BEFORE the SCREEN_ON
        broadcast (and before BOOT_COMPLETED on cold boot), saw no
        pending animation yet, and uncovered the dashboard for the
        frames until greet() fired and attached the animation. The
        cover now waits out a short grace on any wake/cold-boot
        resume; a quick return with the screen on throughout
        (wakeMayGreet and coldBootMayGreet both false) still
        uncovers at once, with no dark delay. */
    static long coverGraceMs(boolean animOn, boolean muted,
                             boolean wakeMayGreet, boolean coldBootMayGreet) {
        if (!animOn) return 0; // muted no longer zeroes grace (audit v1.4.0)
        // Decision-driven: grace is only a long safety cap while no
        // greeting decision has arrived; a decided-suppressed
        // greeting uncovers at once via greetDecidedSince.
        if (coldBootMayGreet || wakeMayGreet) return 8000;
        return 0;
    }

    // ---- Intro sound timing (Johal, 30 Dec 2026) ----
    /** Chime plays ONLY while the S logo is there: it starts on the
        animation's first drawn frame (logo fading in), not as the
        car comes in. The welcome voice starts as the car fades in,
        over the chime's tail (chime ducked), not after it ends. */
    static final long INTRO_CHIME_AT_MS = 0;    // logo first frame
    static final long INTRO_VOICE_AT_MS = 1400; // Original: car fade-in start
    /** v1.6.30 (Johal video): System voice starts when the Swift
        first clearly appears. Original car fades in at 1.4s.
        Current/Vanish: S logo 1.4s, then his video — silhouette
        ~2.5s in, car clearly there ~2.8s in, so voice at
        1.4+2.8=4.2s. Background music still starts at the S logo
        in every style; only the voice moves. */
    static long introVoiceAtMs(int style) {
        return introStyle(style) == INTRO_ORIGINAL ? INTRO_VOICE_AT_MS : 4200;
    }
    /** Fixed intro gain: keep Original at its previous default and
        use the mastered Vanish bed at unity. System volume and the
        separate voice/chime ducking and fades still apply. */
    static float introMusicLevel(int style) {
        return introStyle(style) == INTRO_ORIGINAL ? 0.57f : 1f;
    }
    /** Under the chime (logo phase) the bed sits at this
        fraction of its voice level, so the chime stays clear. */
    static final float MUSIC_CHIME_DUCK = 0.6f;
    /** Welcome sound toggle (v1.3.0, Johal approved samples):
        Chime + Music, or Music only the whole welcome. Music is
        in both; the separate chime/music switches are gone. */
    static final int SOUND_CHIME_MUSIC = 0, SOUND_MUSIC_ONLY = 1;
    static final String[] WELCOME_SOUNDS = {"Chime + Music", "Music only"};
    static int welcomeSound(int saved) { return saved == SOUND_MUSIC_ONLY ? SOUND_MUSIC_ONLY : SOUND_CHIME_MUSIC; }
    static int nextWelcomeSound(int cur) { return welcomeSound(cur) == SOUND_CHIME_MUSIC ? SOUND_MUSIC_ONLY : SOUND_CHIME_MUSIC; }
    /** Welcome voice modes (v1.6.30, Johal: remove own recording;
        a different voice will be made by Tsukiyomi and pushed in
        an update instead):
        0 Off — background music only, no chime, no voice.
        1 System — system voice + music; the Chime+Music /
          Music only toggle applies only here.
        Saved 2 (own recording, pre-v1.6.30) migrates to System. */
    static final int VOICE_OFF = 0, VOICE_SYSTEM = 1;
    static int voiceChoice(int saved) {
        return saved == VOICE_OFF ? VOICE_OFF : VOICE_SYSTEM;
    }
    static int effectiveWelcomeSound(int saved, int voiceChoice) {
        return voiceChoice(voiceChoice) == VOICE_SYSTEM ? welcomeSound(saved) : SOUND_MUSIC_ONLY;
    }
    // Both the greeting snapshot and current saved choice must permit a chime.
    static boolean mayPlayWelcomeChime(int snapshot, int saved, int voiceChoice) {
        return snapshot == SOUND_CHIME_MUSIC
                && effectiveWelcomeSound(saved, voiceChoice) == SOUND_CHIME_MUSIC;
    }
    // Kill pre-sleep audio on a real long wake, never a new session
    // already armed by the first of two wake notifications.
    static boolean oldAudioAfterLongSleep(long armedAt, long now, long awayMs) {
        return awayMs >= STARTUP_DARK_MIN_MS && awayMs <= now && armedAt <= now - awayMs;
    }
    /** Supplied Current/Vanish video audio is part of those
        intro styles and ALWAYS plays while the style plays,
        even in Music only / voice Off (Johal v1.6.42: the
        Vanish disappearance music had gone). Music only gates
        only the separate S-logo chime (Welcome.Audio), never
        the supplied video sound. Master mute still wins. */
    static boolean videoAudioPlays(int saved, int voiceChoice) {
        return true;
    }
    static boolean welcomeMusicPlays(int voiceChoice) {
        return true; // Off and System both keep the background music
    }
    /** v1.6.43 frame-lag (Johal diag: drawn frame stuck at
        idx 7 while timeline moved on; preview lagging, headlight
        music misaligned): HQ decode that falls more than ~0.45s
        behind the timeline must fall back to bundled frames
        instead of holding a stale mist frame for the segment.
        First-frame deadline alone never latched once any frame
        had drawn. */
    static boolean frameLagFallback(boolean hq, int timelineIdx, int drawnIdx, int fps) {
        // v1.6.52 (Johal 8f96: purple blank whole Vanish segment,
        // appearance back): v1.6.50 removing this fallback left
        // a held early-mist frame owning the screen when wake
        // decode stalled. Restored, but only for a truly stuck
        // decode (>1.5s of picture behind timeline); the logo
        // hold below means a healthy wake never reaches it, so
        // no flash/dots switch on the normal path.
        return drawnIdx >= 0 && fps > 0
                && timelineIdx - drawnIdx > fps * 3 / 2;
    }
    /** Bounded logo loading: native-size immutable frames, never the
        entire 9s video in RAM. Use a conservative fraction of the device
        heap and free system memory; never exceed 36 frames (~141 MiB). */
    static int introBufferCapacity(long heapMax, long systemAvailable) {
        long frameBytes = 1280L * 800 * 4;
        long budget = Math.min(heapMax / 3, systemAvailable / 6);
        int n = (int) Math.max(16, Math.min(36, budget / frameBytes));
        return n - n % 2;
    }
    static int introBufferTarget(int capacity) { return capacity - 2; }
    /** Two decoders work concurrently; if measured wall time predicts
        more lost frames than the prebuffer can cover, choose a half-size
        24fps decode before playback (never change size mid-video). */
    static boolean introNeedsLightDecode(long totalMs, int samples, int fps, long durationMs, int buffer) {
        if (samples < 12 || totalMs <= 0 || fps <= 0 || buffer <= 0) return false;
        double throughput = 2000.0 * samples / totalMs;
        return (fps - throughput) * durationMs / 1000.0 > buffer - 4;
    }

    static final long LOGO_LOAD_MAX_MS = 7200;
    static final long LOGO_LOAD_FALLBACK_MS = 4500;
    static final long LOGO_LOAD_MIN_MS = 0; // finish the current sweep as soon as assets are ready
    static final long LOGO_SWEEP_MS = 900;
    static int logoAudioFrame(long phaseMs, int sampleRate) {
        return (int)(Math.floorMod(phaseMs, LOGO_SWEEP_MS) * sampleRate / 1000);
    }
    /** Separate visual clock: picture/audio timeline stays held while
        the shine travels left-to-right. Release only at the right edge
        of a sweep; a hard timeout can always release on the next draw. */
    static final class LogoLoading {
        long sweepMs = 700; // existing shine phase when timeline reaches 1000ms
        long elapsed;
        int sweeps;
        boolean released;
        void tick(long deltaMs, boolean ready, boolean timedOut) {
            if (released) return;
            long d = Math.max(0, deltaMs); // logo and its PCM sound use elapsed time
            elapsed += d;
            if (timedOut) { released = true; sweepMs = LOGO_SWEEP_MS; return; }
            sweepMs += d;
            if (sweepMs >= LOGO_SWEEP_MS) {
                sweeps += (int)(sweepMs / LOGO_SWEEP_MS);
                if (ready && elapsed >= LOGO_LOAD_MIN_MS) {
                    released = true; sweepMs = LOGO_SWEEP_MS;
                } else sweepMs %= LOGO_SWEEP_MS;
            }
        }
        float sweep() { return sweepMs / (float) LOGO_SWEEP_MS; }
    }
    /** Decode threads skip stale frames (v1.6.43): jump to the
        parity-aligned frame at/after the timeline's current
        frame (minus one, so the held frame can refresh), never
        decode in order from 0 after a fallback/lag. */
    static int decodeSkipTo(int i, int timelineIdx, int parity) {
        int target = Math.max(i, timelineIdx - 1);
        if ((target & 1) != parity) target++;
        return target;
    }
    /** Headlight-music drift (v1.6.43): re-seek video audio to
        the picture timeline when it drifts beyond this. */
    static final long VIDEO_AUDIO_DRIFT_MS = 300;
    static boolean videoAudioDrift(long audioPosMs, long pictureIntoMs) {
        return Math.abs(audioPosMs - pictureIntoMs) > VIDEO_AUDIO_DRIFT_MS;
    }
    /** Hard ceiling for one greeting's audio, from arming: the
        music must end just after the welcome, never loop on
        (Johal v1.3.1). 14s covers the 4s missed-logo fallback
        plus the approved 9s timeline and a small margin; the
        normal path stops at INTRO_AUDIO_TOTAL_MS from the logo. */
    static final long AUDIO_MAX_MS = 22000;
    /** Intro picture finished (Current video intro lands ~10.2s,
        done 11.2s): a genuine screen-off after this re-greets,
        even while the music tail is still fading. Decoupled from
        AUDIO_MAX_MS (watchdog) so the longer music cannot
        suppress a genuine short stop. */
    static final long INTRO_DONE_MS = 14000;
    static final int[] WELCOME_INTERVALS = {0, 5, 10, 15, 20, 25, 30, 40, 60};
    static int welcomeInterval(int saved) {
        for (int v : WELCOME_INTERVALS) if (v == saved) return v;
        return 0;
    }
    static boolean welcomeIntervalAllows(int saved, long awayMs) {
        int m = welcomeInterval(saved);
        return m == 0 || awayMs >= m * 60000L;
    }
    /** Same boot: monotonic clock includes deep sleep. Across reboots the
        recorded wall timestamp is the only available evidence; unknown,
        backward or implausibly large clock jumps do not establish an interval. */
    static long screenOffDuration(long offElapsed, long offWall, int offBoot,
                                  long nowElapsed, long nowWall, int nowBoot) {
        if (offElapsed <= 0) return -1;
        if (offBoot == nowBoot && offElapsed <= nowElapsed) return nowElapsed - offElapsed;
        if (offBoot >= 0 && nowBoot > offBoot && offWall > 0 && nowWall >= offWall
                && nowWall - offWall <= 365L * 86400000L) return nowWall - offWall;
        return -1;
    }
    /** A vendor clock is corroborated by consecutive, plausibly progressing
        samples, independently of the frequently missing Android media duration.
        Unchanged positions alone are not proof that a clock is running. */
    static boolean coherentClockPair(long oldPos,long oldDur,long oldAt,long pos,long dur,long at) {
        long dt=at-oldAt, delta=pos-oldPos;
        return oldPos>=0 && pos>=0 && pos<=dur && oldDur>0 && dur>0
                && Math.abs(dur-oldDur)<=1000 && dt>=100 && dt<=15000
                && delta>0 && delta<=dt*2+2000;
    }
    static boolean matchingClock(long p,long d,long q,long e) {
        return p>=0 && q>=0 && d>0 && e>0 && Math.abs(d-e)<=2500 && Math.abs(p-q)<=3000;
    }
    static boolean usableTimeline(long pos, long dur, long age, boolean awaitingTitle) {
        return !awaitingTitle && pos >= 0 && dur > 0 && pos <= dur && age >= 0 && age <= 5000;
    }
    /** Don't accidentally use the artist as the title when the firmware swaps metadata. */
    static String checkedTitle(String raw, boolean topway, String... nonTitles) {
        String t = topway ? topwaySongText(raw) : cleanSongText(raw);
        if (t == null) return null;
        for (String v : nonTitles) {
            String a = cleanSongText(v);
            if (a != null && t.equalsIgnoreCase(a)) return null;
        }
        return t;
    }
    /** Wake identity survives process recreation via the persisted claim.
        A late vendor SCREEN_ON is not proof of an intervening sleep.
        Allow an unobserved cycle only after startup has fully settled;
        real, observed off/on cycles can still greet much sooner.
        During startup, a short dark flicker is not a fresh ignition. */
    static final long DUP_CLAIM_MS = 45000;
    static final long STARTUP_SETTLE_MS = 30000;
    static final long STARTUP_DARK_MIN_MS = 8000;
    static final long DARK_MIN_MS = 500;
    static boolean greetSuppressed(long now, long last, boolean bootTrigger) {
        return greetSuppressed(now, last, bootTrigger, -1);
    }
    static boolean greetSuppressed(long now, long last, boolean bootTrigger, long awayMs) {
        if (last < 0 || now < last) return false; // first wake / clock reset
        long since = now - last;
        // A boot broadcast is another notification, not a dark transition.
        if (bootTrigger) return since < 900000;
        if (awayMs >= 0 && awayMs <= since && now - awayMs > last) {
            long offAfterClaim = since - awayMs;
            long minimum = offAfterClaim < STARTUP_SETTLE_MS
                    ? STARTUP_DARK_MIN_MS : DARK_MIN_MS;
            return awayMs < minimum;
        }
        // Unknown (-1/-2) or stale arm: never interrupt a startup.
        return since < DUP_CLAIM_MS;
    }
    /** A player/callback may act only for the live greeting
        generation and epoch (rearm/stop bump the epoch). */
    static boolean audioCurrent(int gen, int currentGen, int epoch, int currentEpoch, boolean finished) {
        return !finished && gen == currentGen && epoch == currentEpoch;
    }
    /** Old separate toggles -> toggle, preserving chime intent:
        chime was off means Music only, whatever music was. */
    static int migratedWelcomeSound(boolean chimeOn, boolean musicOn) {
        return chimeOn ? SOUND_CHIME_MUSIC : SOUND_MUSIC_ONLY;
    }
    /** Chime lowered again (Johal v1.3.3 approved sample) to
        0.4x original, ducked to 0.12 under the voice. */
    static final float CHIME_LEVEL = 0.4f;
    static final float CHIME_DUCK_LEVEL = 0.12f;
    /** Music under the voice sits at this fraction of full
        (sample: 0.45 under voice, 0.57 full at Medium). */
    static final float MUSIC_VOICE_DUCK = 0.79f;
    /** Approved welcome timeline (Johal v1.3.3, 9s sample
        "perfect"): music starts with the logo at t=0, voice
        1.4-6.08s, music rises after the voice, cosine fade
        8.8-11.0s, then stop/release — never loop. Applies to
        Off and both System modes. */
    static final long INTRO_MUSIC_FADE_AT_MS = 8800;
    static final long MUSIC_FADE_OUT_COS_MS = 2200;
    static final long INTRO_AUDIO_TOTAL_MS =
            INTRO_MUSIC_FADE_AT_MS + MUSIC_FADE_OUT_COS_MS; // 11000
    /** Music stays 4s after the car has settled at home, then
        fades (Johal, 1 Jan 2027). Settled = glide end per style:
        Current video intro 1.4s S + 7s video + 1.8s glide =
        10.2s; Original 4.45s (fade 8.45s, total ~10.65s — the
        normal length); Vanish appearance ends 12.7s. The bed asset
        is a pre-rendered seamless instrumental loop of his song
        (straight 0-11.3s, then one 3s level-matched crossfade
        back by the song's 6.4s phrase period, repeats to 28s,
        vocal from ~15s never included — Johal v1.6.40: he could
        still feel the v1.6.39 0.5s joins), faded/stopped
        by finish. */
    static long introSettledMs(int style) {
        switch (introStyle(style)) {
            case INTRO_VANISH: return 12700;
            case INTRO_ORIGINAL: return 4450;
            default: return 10200;
        }
    }
    static long musicFadeAtMs(int style) { return introSettledMs(style) + 4000; }
    /** Overspeed threshold in km/h: whitelist the STORED value
        first (mph list in mph units), then convert — converting
        first reset most mph limits to 100 km/h (audit v1.3.0). */
    static int overspeedKmh(int stored, boolean mph) {
        int[] ok = {0, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130};
        boolean known = false;
        for (int v : ok) if (v == stored) known = true;
        if (!known) stored = 100;
        return mph && stored != 0 ? Math.round(stored * 1.609344f) : stored;
    }
    static float fadeCos(float k) {
        k = Math.max(0f, Math.min(1f, k));
        return 0.5f - 0.5f * (float) Math.cos(Math.PI * k);
    }
    static float fadeLevel(float from, float to, float k) {
        return from + (to - from) * fadeCos(k);
    }
    /** Now Playing text (v1.3.1, Johal: name not showing properly):
        vendor Bluetooth sessions often report a generic title
        ("Bluetooth", app name, "Unknown") with the real song in
        another field, or whitespace/zero-width padding. Unicode
        (Punjabi/Hindi) is kept. v1.3.3 photo: title started
        mid-word ("anyan you.) [Gtct Rex]kmli...") with artist
        "96" — shifted/garbled vendor fields, not marquee (the
        TextView is ellipsize-END). So candidates are scored:
        a clean TITLE beats a garbled DISPLAY_TITLE, bracket/ID
        junk is stripped, and a purely numeric artist is rejected. */
    static String cleanSongText(String s) {
        if (s == null) return null;
        String t = s.replaceAll("[\\u0000-\\u001F\\u007F\\u200B-\\u200F\\uFEFF\\uFFFD]", " ")
                .replaceAll("\\s+", " ").trim();
        // Bracket/ID junk: long spaceless [id] tokens, and a
        // bracket segment glued straight onto a lowercase fragment
        // ("[Gtct Rex]kmli" — two fields overlapped). Legit tags
        // like "[Remix]" / "[Official Video]" survive.
        t = t.replaceAll("\\[[A-Za-z0-9_-]{8,}\\]", " ")
                .replaceAll("\\[[^\\]]*\\](?=[a-z])", " ")
                .replaceAll("\\s+", " ").trim()
                .replaceAll("^[\\s\\-\\u2013\\u2014|\\u2022\\u00B7:;,.]+", "").trim();
        if (t.isEmpty() || !t.matches(".*[\\p{L}\\p{N}].*")) return null;
        String low = t.toLowerCase(Locale.ROOT);
        if (low.equals("unknown") || low.equals("unknown title")
                || low.equals("unknown artist") || low.equals("<unknown>")
                || low.equals("bluetooth") || low.equals("com.tw.bt")
                || low.equals("no title") || low.equals("null")) return null;
        if (isJunkIdTitle(t) || t.matches("[0-9a-fA-F]{16,}") || t.matches("[A-Za-z0-9_-]{20,}") && t.matches(".*[A-Z].*") && t.matches(".*[a-z].*") && t.matches(".*[0-9].*")) return null;
        return t;
    }
    /** A device-specific corrupt fragment Johal actually observed, not a
        general spelling or case filter. Real short, uppercase and multilingual songs remain valid. */
    static String topwaySongText(String raw) {
        String t=cleanSongText(raw);
        if(t==null)return null;
        String compact=t.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]","");
        if(compact.matches("[0-9]*l?elowet(hermane)?[0-9]*") ||
                compact.contains("elowet") && compact.contains("hermane")) return null;
        return t;
    }
    /** Vendor ID leaked into the title field (Johal v1.5.6:
        "fMP104717" in widget and player). A single spaceless
        token mixing letters with a long digit run is an ID, not
        a song. Legit spaceless names survive: "Blink182" (short
        digit run), "LOA" (no digits), anything with spaces. */
    static boolean isJunkIdTitle(String t) {
        if (t == null || t.contains(" ") || t.length() < 7) return false;
        int digits = 0, run = 0, maxRun = 0;
        boolean letter = false;
        for (char ch : t.toCharArray()) {
            if (Character.isDigit(ch)) { digits++; maxRun = Math.max(maxRun, ++run); }
            else { run = 0; if (Character.isLetter(ch)) letter = true; }
        }
        return letter && maxRun >= 4 && digits * 5 >= t.length() * 2;
    }
    /** Credible track length (Johal v1.5.6: timeline claimed
        0:13 for a full song). Vendor Bluetooth metadata sends
        bogus short durations; a sub-30s "song" or a position
        already past the claimed end means unknown: hide the
        timeline (0) until a credible duration arrives. */
    /** Track-change fingerprint: vendor Bluetooth sessions often
        change the song WITHOUT onMetadataChanged (Johal 31 Dec:
        playing Nimbus, screen stale garbled previous title).
        Title/artist/duration change, or position resetting near
        zero from deep in a track, means re-read metadata and
        treat that session as freshest; the other session is stale. */
    static boolean trackChanged(String oldFp, String newFp) {
        return oldFp != null && newFp != null && !oldFp.equals(newFp);
    }
    static boolean positionReset(long oldPos, long newPos) {
        return oldPos > 20000 && newPos >= 0 && newPos < 5000;
    }
    static long credibleDuration(long durMs, long posMs) {
        // Vendor AVRCP stacks report duration (and position) in
        // SECONDS, not ms (Johal 31 Dec: timeline wrong/looping,
        // seek dead — a 213s song arrived as "213", was rejected
        // as bogus, duration stayed 0 and seek never fired).
        // A raw duration of 30..7200 with position inside it is
        // seconds; convert. Genuine ms durations are >=30000.
        if (durMs >= 30 && durMs <= 7200 && posMs >= 0 && posMs <= durMs + 10)
            return durMs * 1000;
        if (durMs < 30000) return 0;
        if (posMs > durMs + 1500) return 0;
        return durMs;
    }
    /** Position in ms, converting the seconds-reporting vendor
        stack above (position and duration arrive in the same
        unit). Milliseconds pass through unchanged. */
    // Observed Topway reply 71: duration is ms; position can carry a high-bit flag.
    // Only plausible, bounded pairs are used; never decode a random negative sentinel.
    static long twPosition(int raw, int duration) {
        if (duration < 30000 || duration > 12*60*60*1000 || raw == -1) return -1;
        long p = raw & 0x7fffffffL;
        return p <= (long)duration + 1500 ? Math.min(p, duration) : -1;
    }

    static String freshTitle(String oldTitle, String oldDisplay, String priorChoice, String rawTitle, String rawDisplay) {
        String t=cleanSongText(rawTitle), d=cleanSongText(rawDisplay);
        boolean tc=!java.util.Objects.equals(oldTitle,rawTitle), dc=!java.util.Objects.equals(oldDisplay,rawDisplay);
        if (tc && !dc && t!=null) return t;
        if (dc && !tc && d!=null) return d;
        if (!tc && !dc && priorChoice!=null && (priorChoice.equals(t) || priorChoice.equals(d))) return priorChoice;
        return songTitle(rawDisplay,rawTitle,null,null);
    }

    static long normalizePosition(long rawPos, long rawDur) {
        if (rawPos < 0) return 0;
        if (rawDur >= 30 && rawDur <= 7200 && rawPos <= rawDur + 10)
            return rawPos * 1000;
        return rawPos;
    }
    /** Displayed position when the vendor raw position is frozen
        (stale PAUSED Bluetooth session): keep our own clock
        anchored at the last credible vendor value instead of
        resetting to the frozen value every snapshot — that
        reset looped the timeline inside one second (Johal
        31 Dec). A changed vendor value (seek/track change/
        credible advance) re-anchors; paused freezes display. */
    static long anchoredPosition(long anchorPos, long anchorAt, long vendorPos,
                                 boolean vendorChanged, boolean playing,
                                 long now, long durMs) {
        long pos;
        if (vendorChanged || anchorPos < 0) pos = vendorPos;
        else if (playing) pos = Math.max(anchorPos + Math.max(0, now - anchorAt), vendorPos);
        else pos = anchorPos;
        if (pos < 0) pos = 0;
        return durMs > 0 ? Math.min(pos, durMs) : pos;
    }
    /** Artist must contain a letter: "96" (track/year shifted
        into the artist field, Johal photo) is not an artist. */
    static String cleanArtist(String s) {
        String t = cleanSongText(s);
        if (t == null || !t.matches(".*\\p{L}.*")) return null;
        String low = t.toLowerCase(Locale.ROOT);
        if (low.matches("(track|disc|cd|side)\\s*\\d+")) return null;
        if (t.matches("\\d+:\\d{2}(:\\d{2})?")) return null; // duration
        return t;
    }
    private static int songScore(String t, int fieldBonus) {
        int score = fieldBonus;
        int open = 0, close = 0, bOpen = 0, bClose = 0;
        for (char ch : t.toCharArray()) {
            if (ch == '(') open++; else if (ch == ')') close++;
            else if (ch == '[') bOpen++; else if (ch == ']') bClose++;
        }
        if (open != close) score -= 3;      // mid-word fragment
        if (bOpen != bClose) score -= 3;
        if (t.contains(".)")) score -= 2;   // tail of a cut sentence
        if (t.matches(".*\\][a-z].*")) score -= 3; // overlapped fields
        if (!t.matches(".*\\p{L}.*")) score -= 5;  // numeric only
        if (t.length() > 90) score -= 1;
        // Overlapped-field fragment token ("Mlsone" in Johal's
        // merged "Turn Mlsone you love is gone", 31 Dec): a word
        // with a 3+ consonant run and few vowels is vendor buffer
        // overlap, not a word. Legit names ("Schmidt", "Flynn")
        // take one small penalty only, never rejection.
        for (String w : t.split(" ")) {
            String letters = w.replaceAll("[^\\p{L}]", "");
            if (letters.length() < 5) continue;
            int vowels = 0, run = 0, maxRun = 0;
            for (char ch : letters.toLowerCase(Locale.ROOT).toCharArray()) {
                if ("aeiou".indexOf(ch) >= 0) { vowels++; run = 0; }
                else maxRun = Math.max(maxRun, ++run);
            }
            if (maxRun >= 3 && vowels * 3 < letters.length()) score -= 2;
        }
        return score;
    }
    private static int commonAffix(String a, String b, boolean suffix) {
        int n = Math.min(a.length(), b.length()), i = 0;
        while (i < n) {
            char x = suffix ? a.charAt(a.length() - 1 - i) : a.charAt(i);
            char y = suffix ? b.charAt(b.length() - 1 - i) : b.charAt(i);
            if (Character.toLowerCase(x) != Character.toLowerCase(y)) break;
            i++;
        }
        return i;
    }
    /** Title from ONE session's title fields only (Johal 31 Dec:
        "Turn Mlsone you love is gone" for "Someone you love is
        gone" — fields/sessions were being mixed). Subtitle and
        artist are NEVER title candidates. When TITLE and
        DISPLAY_TITLE disagree and one is the other with a junk
        prefix/suffix glued on (long shared suffix/prefix, the
        vendor overlap signature), the shorter clean field wins
        whole — fields are chosen, never merged or spliced. */
    static String songTitle(String display, String title, String subtitle, String artist) {
        String t = cleanSongText(title), d = cleanSongText(display);
        if (t == null) return d;
        if (d == null || t.equalsIgnoreCase(d)) return t;
        String shorter = t.length() <= d.length() ? t : d;
        String longer = shorter == t ? d : t;
        int shared = Math.max(commonAffix(t, d, true), commonAffix(t, d, false));
        if (shared >= 12 && shared * 2 >= shorter.length()) return shorter;
        // No overlap signature: real TITLE wins unless it is
        // clearly the garbled field and DISPLAY_TITLE is clean.
        return songScore(d, 1) > songScore(t, 2) + 2 ? d : t;
    }
    /** First valid artist candidate that is not the title.
        Subtitle often reads "Artist • Album": take the artist part. */
    static String songArtist(String title, String... candidates) {
        for (String raw : candidates) {
            if (raw == null) continue;
            String a = cleanArtist(raw.split("\\s*\\u2022\\s*")[0]);
            if (a != null && !a.equalsIgnoreCase(title)) return a;
        }
        return null;
    }
    static final long MUSIC_FADE_IN_MS = 400;
    /** Bed rises from chime-duck to full as the car/voice arrive. */
    static final long MUSIC_RISE_MS = 600;
    static final long MUSIC_FADE_OUT_MS = 1200;
    static final long MUSIC_TAP_FADE_MS = 600;
    /** Voice off uses the same logo-anchored timeline: fade
        starts INTRO_MUSIC_FADE_AT_MS after the logo, which is
        this long after the car/voice point. */
    static final long MUSIC_SOLO_MS =
            INTRO_MUSIC_FADE_AT_MS - INTRO_VOICE_AT_MS; // 7400
    /** Settings sections, in order (v1.2.5: intro sound rows were
        scattered among unrelated rows; they now sit together under
        Welcome intro, first, where Johal looks for them). */
    static final String[] SETTINGS_SECTIONS = {
            "Welcome intro", "Appearance", "Music", "Driving", "System" };

    // ---- Intro styles (Johal, 31 Dec 2026) ----
    static final int INTRO_CURRENT = 0, INTRO_ORIGINAL = 1, INTRO_VANISH = 2;
    static final String[] INTRO_STYLES = {"Vanish", "Original", "Vanish"};
    // Shared centre-crop geometry: native video and its last still must
    // have identical framing, even when the display's aspect changes.
    static float videoCoverScale(int viewW, int viewH, int videoW, int videoH) {
        return Math.max(viewW / (float) videoW, viewH / (float) videoH);
    }
    static int introStyle(int saved) { return saved == INTRO_ORIGINAL ? INTRO_ORIGINAL : INTRO_VANISH; }
    static int nextIntroStyle(int cur) { return introStyle(cur) == INTRO_ORIGINAL ? INTRO_VANISH : INTRO_ORIGINAL; }

    static final int DIAG_INTRO=0, DIAG_WAKE=1, DIAG_AUDIO=2, DIAG_METADATA=3, DIAG_TIMING=4,
            DIAG_CONTROLS=5, DIAG_BT=6, DIAG_GPS=7, DIAG_SYSTEM=8;
    static final String[] DIAG_KEYS={"intro","wake","welcome_audio","music_metadata","music_timing","music_controls","bluetooth","gps","system"};
    static final String[] DIAG_TITLES={"Intro video","Wake / startup","Welcome audio","Song metadata","Playback timing","Music controls","Bluetooth","GPS","System"};
    static int diagnosticSection(String msg) {
        String s=msg==null?"":msg.toLowerCase(Locale.ROOT);
        if(s.startsWith("welcome audio") || s.startsWith("welcome createmediaplayer") ||
                s.startsWith("welcome gen=") || s.contains("video audio") || s.contains("greeting failed") ||
                s.contains("tts unavailable")) return DIAG_AUDIO;
        if(s.startsWith("welcomeanim") || s.startsWith("intro") || s.startsWith("vanishtexture") ||
                s.startsWith("texturetest") || s.startsWith("black watchdog") || s.startsWith("cover safety")) return DIAG_INTRO;
        if(s.startsWith("welcome:") || s.startsWith("wake ") || s.startsWith("welcome suppressed") ||
                s.startsWith("welcome preview")) return DIAG_WAKE;
        if(s.startsWith("gps")) return DIAG_GPS;
        if(s.startsWith("seek") || s.startsWith("timing") || s.startsWith("media bogus duration")) return DIAG_TIMING;
        if(s.startsWith("media track") || s.startsWith("media raw") || s.startsWith("media title") ||
                s.startsWith("media metadata")) return DIAG_METADATA;
        if(s.startsWith("press") || s.startsWith("music waves") || s.startsWith("mic waves")) return DIAG_CONTROLS;
        if(s.startsWith("tw ") || s.startsWith("twutil") || s.startsWith("a2dp") || s.startsWith("init twbt")) return DIAG_BT;
        return DIAG_SYSTEM;
    }
    // Validated timing pairs: do not guess position from a stale clock or clamp a wildly invalid position to the end.
    static long sessionDuration(long rawDuration) {
        if(rawDuration>=30 && rawDuration<=7200)return rawDuration*1000;
        return rawDuration>=1000 && rawDuration<=12L*60*60*1000?rawDuration:-1;
    }
    static long sessionReportedPosition(long rawPosition,long rawDuration) {
        long d=sessionDuration(rawDuration);
        if(rawPosition<0 || d<=0)return -1;
        long p=rawPosition;
        if(rawDuration>=30 && rawDuration<=7200 && p<=rawDuration+2)p*=1000;
        return p<=d+1500?Math.min(p,d):-1;
    }
    static long verifiedSessionPosition(long position,long duration,long updateAge,float speed,boolean playing) {
        if(position<0 || duration<=0)return -1;
        if(playing && speed>0 && speed<=2 && updateAge>=0 && updateAge<=duration && position+updateAge*speed<=duration+1500)
            return Math.min(duration,position+(long)(updateAge*speed));
        return position;
    }
    static String keepReportedTitle(String lastGood,String candidate) {
        return candidate!=null?candidate:lastGood;
    }

    // ---- Music player styles (Johal, 31 Dec 2026) ----
    static final int PLAYER_GLASS = 0, PLAYER_MIDNIGHT = 1, PLAYER_OBSIDIAN = 2;
    static final String[] PLAYER_STYLES = {"Minimal Glass", "Midnight Glass", "Obsidian"};
    static int playerStyle(int saved) { return saved >= 0 && saved < PLAYER_STYLES.length ? saved : PLAYER_GLASS; }
    static int nextPlayerStyle(int cur) {
        return (playerStyle(cur) + 1) % PLAYER_STYLES.length;
    }
    static int openingPlayerStyle(int theme) { return theme == 0 ? PLAYER_OBSIDIAN : PLAYER_MIDNIGHT; }
    /** Controls fade after this long untouched; a tap wakes them. */
    static final long PLAYER_HIDE_MS = 5000;

    static String fmtTime(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return (s / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", s % 60);
    }

    static float seekFraction(float x, float x0, float x1) {
        if (x1 <= x0) return 0f;
        return Math.max(0f, Math.min(1f, (x - x0) / (x1 - x0)));
    }

    /** FF/REW hold for a seek delta: AVRCP scan runs roughly
        6x on Johal's iPhone; clamp so a tap never scans forever. */
    static long seekHoldMs(long deltaMs) {
        return Math.max(400, Math.min(5000, Math.abs(deltaMs) / 6));
    }
    /** Seek landed: near target, or moved most of the way there
        (vendor position reporting is coarse/stale). */
    static boolean seekLanded(long before, long now, long target) {
        if (Math.abs(now - target) < 4000) return true;
        long total = Math.abs(target - before);
        return total > 8000 && Math.abs(now - target) < total * 0.35;
    }

    private static float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    /** Visualizer silence: FFT present but ~zero while playing
        (Bluetooth sink bypasses Android mix) for over 1.5s. */
    /** Playback truth: audible music or advancing position beats a
        stale PAUSED state from a vendor Bluetooth session. */
    static boolean playbackTruth(boolean explicitPlaying, boolean musicActive, boolean positionAdvancing) {
        return explicitPlaying || musicActive || positionAdvancing;
    }
    /** Frame-rate independent smoothing: fast attack, soft release. */
    static float smoothLevel(float cur, float target, float dtSeconds) {
        float rate = target > cur ? 18f : 9f; // release fast enough to fall between bass beats
        return cur + (target - cur) * Math.min(1f, Math.max(0f, dtSeconds) * rate);
    }
    /** Soft-knee bar level: loud bass compresses instead of
        clipping at max, so beat-to-beat variation stays visible
        (Johal: Minimal glass bars always max, 31 Dec 2026). */
    static float barLevel(float raw) {
        float r = Math.max(0f, raw);
        return Math.min(0.92f, r / (r + 0.55f) * 1.25f);
    }
    static boolean visualizerSilent(float rms, boolean playing, long silentForMs) {
        return playing && rms < 0.02f && silentForMs > 1500;
    }
    /** Honest beat-synth fallback level for a band: pulse locked
        to media position at estimated BPM, bass bands strongest. */
    static float beatLevel(long posMs, int bpm, int band, int bands) {
        double beatMs = 60000.0 / Math.max(40, Math.min(200, bpm));
        double phase = (posMs % (long) beatMs) / beatMs;
        double pulse = Math.exp(-phase * 5.0);
        double frac = bands <= 1 ? 0 : band / (double) (bands - 1);
        double shape = 0.25 + 0.75 * Math.exp(-frac * 3.0);
        double wave = 0.5 + 0.5 * Math.sin(posMs / 480.0 + band * 0.45);
        return (float) Math.max(0.05, Math.min(0.88, (0.12 + 0.68 * pulse) * shape * (0.55 + 0.45 * wave)));
    }
    /** Badge glow pulse: gentle breathing 0.72..1.0 over the logo
        phase, never strobing. t in animation ms. */
    static float glowPulse(long t) {
        return 0.86f + 0.14f * (float) Math.sin(t / 340.0);
    }

    // ---- Studio-floor grounding (v1.2.3, mockup B) ----
    /** Tyre contact points of the bundled Swift cutout, as fractions
        of the car box (x of width, y of height). The car sits in
        perspective, so the ground line slopes UP from the front tyre
        to the rear tyre; the old horizontal reflection strip ignored
        that line and the car looked like it was gliding (Johal,
        30 Dec 2026). Shadow, contact patches and the sheared
        reflection all anchor to these two points. */
    static final double FRONT_TYRE_X = 0.59, FRONT_TYRE_Y = 0.99;
    static final double REAR_TYRE_X = 0.93, REAR_TYRE_Y = 0.77;

    /** Ground-line height (fraction of box height) at xFrac of box
        width: level under the front of the car, then rising along
        the tyre line to the rear wheel, level again behind it. */
    static double groundY(double xFrac) {
        if (xFrac <= FRONT_TYRE_X) return FRONT_TYRE_Y;
        if (xFrac >= REAR_TYRE_X) return REAR_TYRE_Y;
        double k = (xFrac - FRONT_TYRE_X) / (REAR_TYRE_X - FRONT_TYRE_X);
        return FRONT_TYRE_Y + k * (REAR_TYRE_Y - FRONT_TYRE_Y);
    }

    /** Shear for the floor reflection (dy per dx, in pixels for a
        box of aspect w/h): the mirror is squashed by REFL_SQUASH and
        sheared so both tyre contact points reflect onto themselves
        on the diagonal ground line instead of a horizontal strip. */
    static final double REFL_SQUASH = 0.38; // original B-studio squash (v1.2.3)
    static double reflectionShear(double aspect) {
        double dy = REAR_TYRE_Y - FRONT_TYRE_Y;
        double dx = REAR_TYRE_X - FRONT_TYRE_X;
        // y' = -squash*y + shear*x + c, with both contacts fixed:
        // shear (in y-fractions per x-fraction) = dy*(1+squash)/dx,
        // converted to pixels by dividing by the box aspect.
        return dy * (1 + REFL_SQUASH) / dx / aspect;
    }

    /** Floor/shadow/reflection strength while the speedometer takes
        over (shown 0 = standing car, 1 = speed): the floor belongs
        to the standing state only, so it is gone well before the
        dots arrive — moving state has no floor. */
    static float groundAlpha(float shown) {
        return Math.max(0f, Math.min(1f, 1f - shown * 2.8f));
    }

    /** Floor sheen colour from the theme accent: NaviBar blue gets
        its teal (blend of the bar gradient end toward the lit-dot
        cyan), Classic gets its own golden accent — never teal on
        the golden Classic. Pure ARGB math
        so it is unit-testable. */
    static int floorColour(int gradB, int lit, int accent) {
        if (gradB != 0) return blend(gradB, lit, 0.38f);
        return blend(accent, 0xFF000000, 0.35f);
    }

    /** Light button (v1.2.4): navy (1) <-> Classic dark (0) only.
        White mode is gone; there is no third stop. */
    static int nextTheme(int theme) { return theme == 1 ? 0 : 1; }

    /** v1.2.4 migration: a saved white/light look (Classic theme with
        the old "light manual" flag) becomes NaviBar blue; every other
        saved theme is kept, clamped to the two that exist. */
    static int migratedTheme(int theme, boolean wasWhite) {
        if (wasWhite) return 1;
        return theme == 0 ? 0 : 1;
    }

    static int blend(int a, int b, float k) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - k) + ((b >> 16) & 0xFF) * k);
        int g = Math.round(((a >> 8) & 0xFF) * (1 - k) + ((b >> 8) & 0xFF) * k);
        int bl = Math.round((a & 0xFF) * (1 - k) + (b & 0xFF) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** Whole amounts. Lakh and crore grouping for rupees, thousands for the rest. */
    static String money(String sign, double v) {
        int step = sign.equals("₹") ? 2 : 3;
        String d = String.valueOf(Math.round(Math.abs(v)));
        StringBuilder out = new StringBuilder(d.length() > 3 ? d.substring(d.length() - 3) : d);
        for (int end = d.length() - 3; end > 0; end -= step) out.insert(0, d.substring(Math.max(0, end - step), end) + ",");
        return (v <= -0.5 ? "-" : "") + sign + out;
    }
}
