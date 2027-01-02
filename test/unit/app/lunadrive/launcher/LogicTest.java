package app.lunadrive.launcher;

import static org.junit.Assert.*;
import java.util.Arrays;
import org.junit.Test;

public class LogicTest {
    static double[] h(double v) { double[] a = new double[24]; Arrays.fill(a, v); return a; }
    static final double[] DRY = {0, 0, 0, 0, 0};
    static final int[] CALM = {0, 0, 0, 0, 0};
    static Logic.Sky sky(double t, int c, double vis, double gust, double[] r, int[] k) { return Logic.sky(t, c, vis, gust, true, r, k); }

    @Test public void aqiMatchesIndianBands() {
        assertEquals(50, Logic.aqi(h(30), h(20)));
        assertEquals(100, Logic.aqi(h(60), h(20)));
        assertEquals(300, Logic.aqi(h(120), h(20)));
        assertEquals(200, Logic.aqi(h(10), h(250)));
        assertEquals(412, Logic.aqi(h(266), h(289)), 1);   // Delhi, 24 December 2026
        assertEquals(500, Logic.aqi(h(900), h(900)));
        assertEquals("severe", Logic.AQI_WORD[Logic.band(412, Logic.AQI_TOP)]);
        assertEquals("satisfactory", Logic.AQI_WORD[Logic.band(100, Logic.AQI_TOP)]);
        assertEquals("moderate", Logic.AQI_WORD[Logic.band(101, Logic.AQI_TOP)]);
    }
    @Test public void aqiNeedsEnoughHours() {
        double[] few = h(Double.NaN); for (int i = 0; i < 15; i++) few[i] = 100;
        assertEquals(0, Logic.aqi(few, h(Double.NaN)));
        few[15] = 100; assertTrue(Logic.aqi(few, h(Double.NaN)) > 0);
        assertEquals(50, Logic.aqi(h(Double.NaN), h(50)));
    }
    @Test public void calmWeatherHasNoAlert() {
        Logic.Sky s = sky(24, 0, 5000, 16, DRY, CALM);
        assertNull(s.alert); assertEquals("Clear", s.text); assertEquals("sun", s.icon);
        assertEquals("moon", Logic.sky(12, 0, 5000, 5, false, DRY, CALM).icon);
        assertNull(sky(41.9, 0, 5000, 49, DRY, CALM).alert);
        assertNull(sky(20, 45, 900, 5, DRY, CALM).alert);
        assertNull("unknown visibility is not fog", sky(20, 0, Double.NaN, 5, DRY, CALM).alert);
        assertNull("light rain already falling is no news", sky(20, 61, 5000, 5, new double[] {0.5, 0.5, 0.5, 0, 0}, CALM).alert);
    }
    @Test public void alerts() {
        Logic.Sky f = sky(9, 45, 150, 5, DRY, CALM);
        assertEquals("Dense fog", f.alert); assertEquals("See 150 m, 9°", f.text);
        assertEquals("Fog", sky(9, 45, 200, 5, DRY, CALM).alert);
        assertEquals("Fog", sky(9, 45, 499, 5, DRY, CALM).alert);
        Logic.Sky r = sky(24, 3, 5000, 5, new double[] {0, 0, 0, 0.4, 1}, CALM);
        assertEquals("Rain soon", r.alert); assertEquals("In 30 min, 24°", r.text);
        assertEquals("Heavy rain", sky(24, 65, 5000, 5, new double[] {3, 3, 3, 3, 3}, CALM).alert);
        assertEquals("Storm soon", sky(27, 3, 5000, 5, new double[] {0, 0, 1, 1, 1}, new int[] {3, 3, 95, 95, 95}).alert);
        assertEquals("Storm now", sky(27, 96, 5000, 90, DRY, CALM).alert);
        assertEquals("Strong wind", sky(45, 0, 5000, 50, DRY, CALM).alert);
        assertEquals("Very hot", sky(42, 0, 5000, 10, DRY, CALM).alert);
        assertEquals("fog comes first", "Dense fog", sky(9, 95, 100, 90, new double[] {5, 5, 5, 5, 5}, CALM).alert);
    }
    static long ist(int y, int mo, int d, int h, int mi) { return java.time.ZonedDateTime.of(y, mo, d, h, mi, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli(); }
    @Test public void sunriseAndSunsetInDelhi() { // 24 Dec: about 7:11 and 17:30. 21 June: about 5:24 and 19:22.
        assertFalse(Logic.isDay(ist(2026, 12, 24, 7, 3), 28.6, 77.2)); assertTrue(Logic.isDay(ist(2026, 12, 24, 7, 19), 28.6, 77.2));
        assertTrue(Logic.isDay(ist(2026, 12, 24, 17, 22), 28.6, 77.2)); assertFalse(Logic.isDay(ist(2026, 12, 24, 17, 38), 28.6, 77.2));
        assertFalse(Logic.isDay(ist(2026, 6, 21, 5, 16), 28.6, 77.2)); assertTrue(Logic.isDay(ist(2026, 6, 21, 5, 32), 28.6, 77.2));
        assertTrue(Logic.isDay(ist(2026, 6, 21, 19, 14), 28.6, 77.2)); assertFalse(Logic.isDay(ist(2026, 6, 21, 19, 30), 28.6, 77.2));
    }
    @Test public void kilometresSinceARefuel() {
        Logic.DriveLog l = new Logic.DriveLog();
        assertEquals(0, l.since(0), 0);
        for (int i = 1; i <= 1000; i++) l.add(i * 1000L, 0.05);           // 50 km
        assertEquals(50, l.since(0), 1e-6);
        assertEquals(25, l.since(500_000), 2.1);
        assertEquals(0, l.since(2_000_000), 2.1);
        Logic.DriveLog back = Logic.DriveLog.parse(l.save());
        assertEquals(l.total, back.total, 0.001); assertEquals(l.since(500_000), back.since(500_000), 0.002);
        back.forgetBefore(500_000);
        assertTrue(back.size() < l.size()); assertEquals(l.since(500_000), back.since(500_000), 0.002);
    }
    @Test public void driveLogSurvivesBadData() {
        assertEquals(0, Logic.DriveLog.parse("").total, 0);
        assertEquals(12.5, Logic.DriveLog.parse("12.5;1000:x").total, 0);
        Logic.DriveLog l = new Logic.DriveLog(); l.add(5_000_000, 3); l.add(1_000, 3);   // clock jumped back
        assertEquals(6, l.total, 0); assertEquals(6, l.since(0), 0);
    }
    @Test public void tripStartsStopsAndSurvivesAJam() {
        Logic.Trip t = new Logic.Trip(); long n = 0;
        assertFalse("one odd reading is not driving", t.update(n += 1000, 30, 0)); assertFalse(t.update(n += 1000, 0, 0));
        t.update(n += 1000, 20, 0.005); assertTrue(t.update(n += 1000, 20, 0.005)); assertEquals(Logic.Trip.DRIVE, t.mode);
        for (int i = 0; i < 600; i++) t.update(n += 1000, 36, 0.01);
        assertEquals(6, t.km, 0.02); assertEquals(10, t.minutes());
        for (int i = 0; i < 59; i++) t.update(n += 1000, 0, 0);
        assertEquals("a short stop is still driving", Logic.Trip.DRIVE, t.mode);
        t.update(n += 1000, 0, 0); t.update(n += 1000, 0, 0); assertEquals(Logic.Trip.PARKED, t.mode); assertEquals(10, t.minutes());
        for (int i = 0; i < 300; i++) t.update(n += 1000, 0, 0);
        t.update(n += 1000, 20, 0); t.update(n += 1000, 20, 0); assertEquals("five minutes in a jam: same trip", 6, t.km, 0.02);
        for (int i = 0; i < 700; i++) t.update(n += 1000, 0, 0);
        t.update(n += 1000, 20, 0); t.update(n += 1000, 20, 0); assertEquals("after a long stop: new trip", 0, t.km, 0.001);
        for (int i = 0; i < 100; i++) t.update(n += 1000, -1, 0);
        assertEquals("no signal in an underpass", Logic.Trip.DRIVE, t.mode);
    }
    @Test public void distanceIgnoresDriftAndJumps() {
        assertEquals(0.01, Logic.kmBetween(1, 9, true, 10, 5), 1e-9);
        assertEquals(0, Logic.kmBetween(1, 3, true, 0.5, 5), 0);
        assertEquals(0.6, Logic.kmBetween(60, 600, true, 10, 10), 1e-9);
        assertEquals("a jump", 0, Logic.kmBetween(10, 5000, false, 0, 10), 0);
        assertEquals(0, Logic.kmBetween(-1, 100, true, 10, 5), 0);
    }
    @Test public void meter() {
        for (int r = 0; r < 5; r++) { assertEquals(0, Logic.lit(0, r)); assertEquals(84, Logic.lit(1, r)); assertEquals(84, Logic.lit(1.4, r)); assertTrue(Logic.lit(0.01, r) >= 1); }
        assertTrue(Logic.lit(0.5, 0) > Logic.lit(0.5, 4));
    }
    @Test public void welcomeVoice() {
        long now = 1_800_000_000_000L;
        assertTrue(Logic.welcome(now, 0)); assertFalse(Logic.welcome(now, now - 9 * 60000)); assertTrue(Logic.welcome(now, now - 10 * 60000)); assertTrue(Logic.welcome(1_640_000_000_000L, now));
    }
    @Test public void words() {
        assertEquals("1:05", Logic.timer(65_000)); assertEquals("1:01:05", Logic.timer(3_665_000)); assertEquals("0:00", Logic.timer(-5));
        assertEquals("Expires in 12 days", Logic.expiry(12)); assertEquals("Expired 1 day ago", Logic.expiry(-1)); assertEquals("Expires today", Logic.expiry(0));
        assertEquals("₹1,02,940", Logic.money("₹", 102940)); assertEquals("₹2,940", Logic.money("₹", 2940.4)); assertEquals("₹0", Logic.money("₹", 0)); assertEquals("₹999", Logic.money("₹", 999)); assertEquals("₹1,23,45,678", Logic.money("₹", 12345678));
        assertEquals("yesterday", Logic.ago(86400000L * 5 + 1, 86400000L * 5 - 1)); assertEquals("6 days ago", Logic.ago(86400000L * 9, 86400000L * 3)); assertEquals("", Logic.ago(0, 86400000L * 3));
    }
    @Test public void usAirQuality() {
        assertEquals("good", Logic.US_WORD[Logic.band(50, Logic.US_TOP)]); assertEquals("moderate", Logic.US_WORD[Logic.band(51, Logic.US_TOP)]);
        assertEquals("unhealthy", Logic.US_WORD[Logic.band(151, Logic.US_TOP)]); assertEquals("hazardous", Logic.US_WORD[Logic.band(900, Logic.US_TOP)]);
        assertEquals(Logic.US_TOP.length, Logic.US_WORD.length);
    }
    @Test public void winterAlerts() {
        assertEquals("Snow", sky(-2, 73, 5000, 5, DRY, CALM).alert); assertEquals("snow", Logic.icon(73, true));
        assertEquals("Icy rain", sky(0, 66, 5000, 5, DRY, CALM).alert);
        assertEquals("Icy roads", sky(1, 61, 5000, 5, new double[] {0.5, 0, 0, 0, 0}, CALM).alert);
        assertEquals("Snow soon", sky(-1, 3, 5000, 5, new double[] {0, 0, 1, 1, 1}, CALM).alert);
    }
    @Test public void cngStaysInKg() {
        try {
            assertEquals("kg", Logic.volumeUnit(true)); assertEquals("L", Logic.volumeUnit(false)); assertEquals("km per kg", Logic.economyUnit(true)); assertEquals(26, Logic.economy(26, true), 1e-9);
            Logic.units = Logic.US;
            assertEquals(6, Logic.volume(6, true), 1e-9); assertEquals("miles per kg", Logic.economyUnit(true)); assertEquals(16.2, Logic.economy(26, true), .05);
            assertEquals("gal", Logic.volumeUnit(false)); assertEquals(35.3, Logic.economy(15, false), .05);
        } finally { Logic.units = Logic.METRIC; }
    }
    @Test public void units() {
        try {
            assertEquals(Logic.US, Logic.unitsFor("US")); assertEquals(Logic.UK, Logic.unitsFor("GB")); assertEquals(Logic.METRIC, Logic.unitsFor("IN"));
            Logic.units = Logic.US;
            assertEquals(62.1, Logic.dist(100), .05); assertEquals("70\u00b0", Logic.deg(21)); assertEquals(35.3, Logic.economy(15), .05); assertEquals(1, Logic.volume(3.785411784), 1e-9);
            assertTrue("no signal stays below zero", Logic.dist(-1) < 0);
            Logic.units = Logic.UK;
            assertEquals("21\u00b0", Logic.deg(21)); assertEquals(42.4, Logic.economy(15), .05);
        } finally { Logic.units = Logic.METRIC; }
        assertEquals("$1,234,567", Logic.money("$", 1234567)); assertEquals("\u20b912,34,567", Logic.money("\u20b9", 1234567)); assertEquals("$950", Logic.money("$", 950));
    }
    /** Any window a car display could give: panels inside the screen, none overlapping, none smaller than designed. */
    @Test public void panelsFitEveryScreen() {
        int[][] least = {{440, 628}, {428, 250}, {396, 112}, {396, 242}, {356, 250}, {356, 112}, {356, 242}, {880, 628}};
        for (int w = 320; w <= 3840; w += 47) for (int h = 240; h <= 2400; h += 41) {
            Logic.Grid g = new Logic.Grid(w, h);
            for (int i = 0; i < 8; i++) {
                int[] a = g.at[i]; String at = w + "x" + h + " panel " + i;
                assertTrue(at, a[0] >= 16 && a[1] >= 16 && (a[0] + a[2]) * g.scale <= w + 1 && (a[1] + a[3]) * g.scale <= h + 1);
                assertTrue(at + " too small", a[2] >= (i == 1 ? 396 : least[i][0]) - 1 && a[3] >= least[i][1] - 3);
                for (int j = 0; j < i && i < 7; j++) { int[] b = g.at[j]; assertFalse(at + " covers " + j, a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3]); }
            }
        }
    }
    // Downloads
    private static String copy(byte[] in, int size, String sum) {
        java.util.List<Integer> done = new java.util.ArrayList<>();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try { Logic.copyExactly(new java.io.ByteArrayInputStream(in), out, size, sum, done::add); } catch (java.io.IOException e) { return "refused"; }
        assertArrayEquals(in, out.toByteArray());
        assertEquals("ends at 100%", 100, (int) done.get(done.size() - 1));
        return "copied";
    }
    @Test public void onlyTheExactFileIsInstalled() throws Exception {
        byte[] file = new byte[200_000];
        for (int i = 0; i < file.length; i++) file[i] = (byte) (i * 31);
        StringBuilder sum = new StringBuilder();
        for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest(file)) sum.append(String.format("%02x", b));
        assertEquals("copied", copy(file, file.length, sum.toString()));
        assertEquals("cut short", "refused", copy(java.util.Arrays.copyOf(file, 199_999), file.length, sum.toString()));
        assertEquals("too long", "refused", copy(java.util.Arrays.copyOf(file, 200_001), file.length, sum.toString()));
        file[100_000]++;
        assertEquals("one byte changed", "refused", copy(file, file.length, sum.toString()));
        assertEquals("no sum given", "copied", copy(file, file.length, null));
        assertEquals("no sum given, cut short", "refused", copy(java.util.Arrays.copyOf(file, 199_999), file.length, null));
        // A sum that starts with zeros must keep them: SHA-256 of "39" begins with 0b.
        assertEquals("copied", copy("39".getBytes(), 2, "0b918943df0962bc7a1824c0555a389347b4febdc7cf9d1254406d80ce44e3f9"));
    }

    @Test public void findsTheNewestRelease() throws Exception {
        assertEquals("1.0.1", Logic.release("/mrtanmaypandey/car-home/releases/tag/v1.0.1"));
        for (String no : new String[] {"/mrtanmaypandey/car-home/releases", "/mrtanmaypandey/car-home/releases/tag/v1.2-beta", "/mrtanmaypandey/car-home/releases/tag/v", "/login", ""}) {
            try { Logic.release(no); fail(no); } catch (java.io.IOException expected) { }
        }
        assertTrue(Logic.newer("1.1.0", "1.0.1"));
        assertTrue("numbers, not letters", Logic.newer("1.10.0", "1.9.9"));
        assertTrue(Logic.newer("1.1.1", "1.1"));
        assertFalse("the same", Logic.newer("1.1", "1.1.0"));
        assertFalse("older", Logic.newer("1.0.1", "1.1.0"));
        assertFalse("older", Logic.newer("1.9", "2.0"));
    }

    @Test public void gridFillsWideUsableArea() {
        // Johal's display: usable area above the NaviBar is far wider than
        // 1280x660, so dw must grow past 1280 (v1.0.0 left the right empty).
        for (int[] z : new int[][] {{1280, 660}, {1920, 720}, {1024, 600}, {1920, 540}, {1280, 800}}) {
            Logic.Grid g = new Logic.Grid(z[0], z[1]);
            assertTrue(z[0] + "x" + z[1] + " dw", g.dw >= 1280);
            assertTrue(z[0] + "x" + z[1] + " dh", g.dh >= 660);
            // Scaled design units cover the whole window (within rounding).
            assertTrue(Math.abs(g.dw * g.scale - z[0]) <= g.scale + 1);
            assertTrue(Math.abs(g.dh * g.scale - z[1]) <= g.scale + 1);
            int[] sheet = g.at[Logic.SHEET];
            assertTrue(sheet[0] >= 0 && sheet[0] + sheet[2] <= g.dw);
            assertTrue(sheet[1] >= 0 && sheet[1] + sheet[3] <= g.dh);
        }
        assertEquals(1280, new Logic.Grid(1280, 660).dw);
        assertTrue(new Logic.Grid(1920, 540).dw > 2000);
    }

    @Test public void sheetOpensOnLeftLikeCarHome() {
        // Johal, 30 Dec 2026: All apps/Settings opened in the middle in
        // Luna v1.2.0; original Car Home opens them on the left-hand side.
        Logic.Grid g = new Logic.Grid(1280, 660);
        int[] sheet = g.at[Logic.SHEET];
        assertEquals(16, sheet[0]); // left margin, not centred
        assertEquals(440 + 12 + 428, sheet[2]); // over car + map columns
        assertEquals(16, sheet[1]);
        assertEquals(660 - 32, sheet[3]);
        // Wider usable area (above factory NaviBar): still left-anchored.
        Logic.Grid wide = new Logic.Grid(1920, 660);
        assertEquals(16, wide.at[Logic.SHEET][0]);
        // Upright: original Car Home sheet geometry too.
        Logic.Grid tall = new Logic.Grid(912, 1046);
        assertEquals(16, tall.at[Logic.SHEET][0]);
        assertEquals(912 - 32, tall.at[Logic.SHEET][2]);
    }

    @Test public void temperatureSanity() {
        assertTrue(Logic.saneTemp(14)); assertTrue(Logic.saneTemp(-10)); assertTrue(Logic.saneTemp(45));
        assertFalse(Logic.saneTemp(57)); // 57F mislabelled as Celsius (Johal's photo).
        assertFalse(Logic.saneTemp(Double.NaN));
        Logic.units = Logic.METRIC; assertEquals("C", Logic.degUnit());
        Logic.units = Logic.US; assertEquals("F", Logic.degUnit());
        Logic.units = Logic.METRIC;
    }

    @Test public void driveHistoryRoundTrips() {
        Logic.DriveHistory h = new Logic.DriveHistory();
        assertNull(h.last());
        assertFalse("a shuffle across the driveway is not a drive", h.add(1000, 31000, 0.05));
        assertTrue(h.add(1_700_000_000_000L, 1_700_002_460_000L, 18.64));
        assertTrue(h.add(1_700_100_000_000L, 1_700_101_800_000L, 4.2));
        Logic.DriveHistory back = Logic.DriveHistory.parse(h.save());
        assertEquals(2, back.size());
        assertEquals(4.2, back.last().km, 0.001);
        assertEquals(30, back.last().minutes());
        assertEquals(41, back.all().get(0).minutes());
        // Corrupt entries are skipped, good ones kept.
        Logic.DriveHistory messy = Logic.DriveHistory.parse("junk;5:4:9;1700000000000:1700000600000:2.5;;1:2:x");
        assertEquals(1, messy.size());
        assertEquals(2.5, messy.last().km, 0.001);
        assertEquals(0, Logic.DriveHistory.parse(null).size());
        assertEquals(0, Logic.DriveHistory.parse("").size());
        // Capped: oldest fall off.
        Logic.DriveHistory many = new Logic.DriveHistory();
        for (int i = 0; i < 80; i++) many.add(1_700_000_000_000L + i * 3600000L, 1_700_000_000_000L + i * 3600000L + 1800000L, 5);
        assertEquals(Logic.DriveHistory.MAX, many.size());
    }

    @Test public void animClockSlowsThroughStallsInsteadOfSkippingGlide() {
        Logic.AnimClock c = new Logic.AnimClock();
        assertEquals(0, c.frame(1000));            // first drawn frame
        assertEquals(33, c.frame(1033));           // normal 30fps
        // Main thread stalls 3s mid-glide (MediaPlayer/rebuild on the
        // unit): animation advances one capped frame, not 3s, so the
        // glide phase (2650-4450) can never be jumped over.
        assertEquals(33 + Logic.AnimClock.MAX_FRAME_MS, c.frame(4033));
        assertEquals(1, c.stalls);
        assertEquals(3000, c.maxDelta);
        // Steady frames then walk through the whole glide.
        long now = 4033;
        while (c.time() < 4450) { now += 33; c.frame(now); }
        assertTrue(c.time() >= 4450 && c.time() < 4450 + 33);
    }

    @Test public void shineOnlyWhereBadgeIsOpaque() {
        assertEquals(0, Logic.shineAlpha(0, 255));      // no box around logo
        assertEquals(0, Logic.shineAlpha(0, 128));
        assertEquals(255, Logic.shineAlpha(255, 255));
        assertEquals(128, Logic.shineAlpha(255, 128));
        assertEquals(64, Logic.shineAlpha(128, 128));
    }

    @Test public void groundLineFollowsTyreLine() {
        // Level under the front, rising to the rear tyre, level behind.
        assertEquals(Logic.FRONT_TYRE_Y, Logic.groundY(0), 0.001);
        assertEquals(Logic.FRONT_TYRE_Y, Logic.groundY(Logic.FRONT_TYRE_X), 0.001);
        assertEquals(Logic.REAR_TYRE_Y, Logic.groundY(Logic.REAR_TYRE_X), 0.001);
        assertEquals(Logic.REAR_TYRE_Y, Logic.groundY(1), 0.001);
        double mid = Logic.groundY((Logic.FRONT_TYRE_X + Logic.REAR_TYRE_X) / 2);
        assertTrue(mid < Logic.FRONT_TYRE_Y && mid > Logic.REAR_TYRE_Y);
        // Shear is negative (ground rises to the right) and stronger
        // for wider boxes.
        assertTrue(Logic.reflectionShear(1.54) < 0);
        assertTrue(Math.abs(Logic.reflectionShear(2.0)) < Math.abs(Logic.reflectionShear(1.0)));
    }

    @Test public void floorGoneInMovingState() {
        assertEquals(1f, Logic.groundAlpha(0f), 0.001);
        assertEquals(0f, Logic.groundAlpha(0.5f), 0.001);
        assertEquals(0f, Logic.groundAlpha(1f), 0.001);
    }

    @Test public void floorColourPerTheme() {
        // NaviBar: teal family (green/blue above red).
        int navy = Logic.floorColour(0xFF16454A, 0xFF2FE6D8, 0xFFFFFFFF);
        assertTrue(((navy >> 8) & 0xFF) > ((navy >> 16) & 0xFF));
        assertTrue((navy & 0xFF) > ((navy >> 16) & 0xFF));
        // Classic golden: warm, red above blue — never teal.
        int gold = Logic.floorColour(0, 0xFFE23642, 0xFFD6BC80);
        assertTrue(((gold >> 16) & 0xFF) > (gold & 0xFF));
    }

    @Test public void lightButtonTogglesNavyAndDarkOnly() {
        // v1.2.4: white mode gone — two stops, toggling forever.
        assertEquals(0, Logic.nextTheme(1));
        assertEquals(1, Logic.nextTheme(0));
        assertEquals(1, Logic.nextTheme(Logic.nextTheme(1)));
    }

    @Test public void whiteModeMigratesToNavy() {
        assertEquals(1, Logic.migratedTheme(0, true));  // was white
        assertEquals(0, Logic.migratedTheme(0, false)); // Classic dark kept
        assertEquals(1, Logic.migratedTheme(1, false)); // navy kept
        assertEquals(1, Logic.migratedTheme(7, false)); // junk clamped
    }

    @Test public void coverHeldOnlyWhenAnimationMayBeDue() {
        assertTrue(Logic.holdCover(true, false, true, false, false));
        assertTrue(Logic.holdCover(true, false, false, true, false));
        assertTrue(Logic.holdCover(true, false, false, false, true));
        // Quick return, screen on throughout: no dark delay.
        assertFalse(Logic.holdCover(true, false, false, false, false));
        assertFalse(Logic.holdCover(false, false, true, true, true));
        assertTrue(Logic.holdCover(true, true, true, true, true)); // muted never disables cover
    }

    @Test public void coverWaitsOutWakeGreetingRace() {
        // v1.2.5: onResume can beat the SCREEN_ON greeting, so a wake
        // resume holds the cover briefly; cold boot waits longer for
        // BOOT_COMPLETED; quick app-switch return uncovers at once.
        assertTrue(Logic.coverGraceMs(true, false, true, false) >= 2000);
        assertTrue(Logic.coverGraceMs(true, false, false, true) >= 6000); // safety cap
        assertEquals(0, Logic.coverGraceMs(true, false, false, false));
        assertEquals(0, Logic.coverGraceMs(false, false, true, true));
        assertTrue(Logic.coverGraceMs(true, true, true, true) >= 6000); // muted ignored
    }

    @Test public void introSoundTiming() {
        // Chime with the logo (t=0), voice as the car fades in.
        assertEquals(0, Logic.INTRO_CHIME_AT_MS);
        assertEquals(1400, Logic.INTRO_VOICE_AT_MS);
        assertTrue(Logic.INTRO_VOICE_AT_MS > Logic.INTRO_CHIME_AT_MS);
    }

    @Test public void backgroundMusicLevels() {
        assertEquals(0.57f, Logic.introMusicLevel(Logic.INTRO_ORIGINAL), 0.0001f);
        assertEquals(1f, Logic.introMusicLevel(Logic.INTRO_VANISH), 0.0001f);
        assertEquals(1f, Logic.introMusicLevel(99), 0.0001f);
        assertEquals(400, Logic.MUSIC_FADE_IN_MS);
        assertTrue(Logic.MUSIC_CHIME_DUCK > 0f && Logic.MUSIC_CHIME_DUCK < 1f);
        assertTrue(Logic.MUSIC_TAP_FADE_MS < Logic.MUSIC_FADE_OUT_MS);
    }

    @Test public void settingsSectionsGrouped() {
        assertEquals("Welcome intro", Logic.SETTINGS_SECTIONS[0]);
        assertEquals("Appearance", Logic.SETTINGS_SECTIONS[1]);
        assertEquals("Music", Logic.SETTINGS_SECTIONS[2]);
        assertEquals("Driving", Logic.SETTINGS_SECTIONS[3]);
        assertEquals("System", Logic.SETTINGS_SECTIONS[4]);
    }

    @Test public void seekHoldAndLanded() {
        assertEquals(400, Logic.seekHoldMs(1000));
        assertEquals(1000, Logic.seekHoldMs(6000));
        assertEquals(5000, Logic.seekHoldMs(120000));
        assertEquals(1000, Logic.seekHoldMs(-6000));
        assertTrue(Logic.seekLanded(0, 57000, 60000));
        assertTrue(Logic.seekLanded(0, 45000, 60000)); // moved most of way
        assertFalse(Logic.seekLanded(0, 2000, 60000));
        assertFalse(Logic.seekLanded(60000, 58000, 0));
    }

    @Test public void visualizerSilenceAndBeatFallback() {
        assertTrue(Logic.visualizerSilent(0f, true, 2000));
        assertFalse(Logic.visualizerSilent(0.5f, true, 2000));
        assertFalse(Logic.visualizerSilent(0f, false, 2000));
        assertFalse(Logic.visualizerSilent(0f, true, 500));
        float bass = Logic.beatLevel(0, 120, 0, 72);
        float treble = Logic.beatLevel(0, 120, 71, 72);
        assertTrue(bass > treble && bass <= 1f && treble >= 0.05f);
    }

    @Test public void badgeGlowPulseGentle() {
        for (long t = 0; t < 3000; t += 16) {
            float g = Logic.glowPulse(t);
            assertTrue(g >= 0.7f && g <= 1.0f);
        }
    }

    @Test public void welcomeSoundToggle() {
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.welcomeSound(0));
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.welcomeSound(1));
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.welcomeSound(99));
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.nextWelcomeSound(0));
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.nextWelcomeSound(1));
        assertEquals("Chime + Music", Logic.WELCOME_SOUNDS[0]);
        assertEquals("Music only", Logic.WELCOME_SOUNDS[1]);
        // Migration preserves chime intent in all four old combos.
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.migratedWelcomeSound(true, true));
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.migratedWelcomeSound(true, false));
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.migratedWelcomeSound(false, true));
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.migratedWelcomeSound(false, false));
        // Voice modes v1.6.30: Off=music only, System=toggle
        // applies; own recording removed, saved 2 -> System.
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.effectiveWelcomeSound(0, Logic.VOICE_OFF));
        assertEquals(Logic.SOUND_CHIME_MUSIC, Logic.effectiveWelcomeSound(0, Logic.VOICE_SYSTEM));
        assertEquals(Logic.SOUND_MUSIC_ONLY, Logic.effectiveWelcomeSound(1, Logic.VOICE_SYSTEM));
        assertEquals(Logic.VOICE_OFF, Logic.voiceChoice(0));
        assertEquals(Logic.VOICE_SYSTEM, Logic.voiceChoice(1));
        assertEquals(Logic.VOICE_SYSTEM, Logic.voiceChoice(2));
        assertEquals(Logic.VOICE_SYSTEM, Logic.voiceChoice(99));
        assertTrue(Logic.welcomeMusicPlays(Logic.VOICE_OFF));
        assertTrue(Logic.welcomeMusicPlays(Logic.VOICE_SYSTEM));
        // v1.6.35: video chimes/dings are chime — only effective
        // Chime + Music plays them. Music only and voice Off:
        // zero chime anywhere (Johal long-idle overlap).
        assertTrue(Logic.videoAudioPlays(0, Logic.VOICE_SYSTEM));
        assertTrue(Logic.videoAudioPlays(1, Logic.VOICE_SYSTEM)); // Music only: video audio still plays
        assertTrue(Logic.videoAudioPlays(0, Logic.VOICE_OFF));
        assertTrue(Logic.videoAudioPlays(1, Logic.VOICE_OFF));
        // v1.6.52: fallback restored only for truly stuck decode
        // (>1.5s behind); healthy lag never switches (flash+dots).
        assertFalse(Logic.frameLagFallback(true, 28, 7, 24));
        assertFalse(Logic.frameLagFallback(true, 43, 7, 24));
        assertTrue(Logic.frameLagFallback(true, 44, 7, 24));
        assertTrue(Logic.frameLagFallback(true, 200, 7, 24));
        assertTrue(Logic.frameLagFallback(false, 99, 7, 15));
        assertFalse(Logic.frameLagFallback(true, 99, -1, 24));
        // Buffer sized for the head unit, never unbounded.
        assertEquals(16, Logic.introBufferCapacity(128L << 20, 256L << 20));
        assertEquals(20, Logic.introBufferCapacity(256L << 20, 512L << 20));
        assertEquals(36, Logic.introBufferCapacity(1024L << 20, 2048L << 20));
        assertEquals(34, Logic.introBufferTarget(36));
        // Decode skip: parity-aligned jump to timeline, never stale.
        assertEquals(0, Logic.decodeSkipTo(0, -1, 0));
        assertEquals(1, Logic.decodeSkipTo(1, -1, 1));
        assertEquals(40, Logic.decodeSkipTo(8, 41, 0));
        assertEquals(41, Logic.decodeSkipTo(9, 41, 1));
        assertEquals(50, Logic.decodeSkipTo(50, 41, 0));
        // Headlight-music drift re-sync threshold.
        assertFalse(Logic.videoAudioDrift(1300, 1000));
        assertTrue(Logic.videoAudioDrift(1301, 1000));
        assertTrue(Logic.videoAudioDrift(699, 1000));
        // Voice starts when the Swift appears (v1.6.30): Original
        // car fade-in 1.4s; Current/Vanish 1.4 logo + 2.8 video.
        assertEquals(1400, Logic.introVoiceAtMs(Logic.INTRO_ORIGINAL));
        assertEquals(4200, Logic.introVoiceAtMs(Logic.INTRO_CURRENT));
        assertEquals(4200, Logic.introVoiceAtMs(Logic.INTRO_VANISH));
        // Single-instance generation/epoch guard + hard ceiling.
        assertTrue(Logic.audioCurrent(3, 3, 1, 1, false));
        assertFalse(Logic.audioCurrent(2, 3, 1, 1, false));
        assertFalse(Logic.audioCurrent(3, 3, 0, 1, false));
        assertFalse(Logic.audioCurrent(3, 3, 1, 1, true));
        assertEquals(22000, Logic.AUDIO_MAX_MS);
        assertEquals(14000, Logic.INTRO_DONE_MS);
        // Music stays 4s after settled, per style (1 Jan 2027).
        assertEquals(16700, Logic.musicFadeAtMs(Logic.INTRO_CURRENT));
        assertEquals(Logic.INTRO_VANISH, Logic.introStyle(Logic.INTRO_CURRENT));
        assertEquals(Logic.INTRO_VANISH, Logic.introStyle(-1));
        assertEquals(Logic.INTRO_ORIGINAL, Logic.nextIntroStyle(Logic.INTRO_VANISH));
        assertEquals(Logic.INTRO_VANISH, Logic.nextIntroStyle(Logic.INTRO_ORIGINAL));
        assertEquals(8450, Logic.musicFadeAtMs(Logic.INTRO_ORIGINAL));
        assertEquals(16700, Logic.musicFadeAtMs(Logic.INTRO_VANISH));
        // One wake: delayed vendor notifications, process restarts, and
        // unknown-cycle markers must not let the intro start a second time.
        long L = 36000000L;
        for (long d : new long[]{0, 1000, 5000, 8000, 14000, 25000, 44000}) {
            assertTrue(Logic.greetSuppressed(L + d, L, false, -1));
            assertTrue(Logic.greetSuppressed(L + d, L, false, -2));
        }
        assertTrue(Logic.greetSuppressed(L + 1000, L, false, 500));
        assertTrue(Logic.greetSuppressed(L + 7000, L, false, 5000));
        assertTrue(Logic.greetSuppressed(L + 20000, L, false, 1000));
        assertFalse(Logic.greetSuppressed(L + 20000, L, false, 15000));
        assertFalse(Logic.greetSuppressed(L + 35000, L, false, 1000));
        assertFalse(Logic.greetSuppressed(L + 95000, L, false, 30000));
        assertFalse(Logic.greetSuppressed(L + 660000, L, false, 60000));
        assertTrue(Logic.greetSuppressed(L + 20000, L, true, 15000));
        assertTrue(Logic.greetSuppressed(L + 30000, L, true));
        assertTrue(Logic.greetSuppressed(L + 20000, L, false, 30000));
        assertFalse(Logic.greetSuppressed(L + 45000, L, false, -1));
        assertFalse(Logic.greetSuppressed(5000, 60000, true));
        assertFalse(Logic.greetSuppressed(900000, -1, true));
        // Approved v1.3.3 sample: chime 0.4x, duck 0.12, music
        // fade 8.8-11.0s, total 9s, never loop.
        assertEquals(0.4f, Logic.CHIME_LEVEL, 0.001f);
        assertEquals(0.12f, Logic.CHIME_DUCK_LEVEL, 0.001f);
        assertEquals(8800, Logic.INTRO_MUSIC_FADE_AT_MS);
        assertEquals(2200, Logic.MUSIC_FADE_OUT_COS_MS);
        assertEquals(11000, Logic.INTRO_AUDIO_TOTAL_MS);
        assertEquals(7400, Logic.MUSIC_SOLO_MS);
        assertEquals(0f, Logic.fadeCos(0f), 0.001f);
        assertEquals(0.5f, Logic.fadeCos(0.5f), 0.001f);
        assertEquals(1f, Logic.fadeCos(1f), 0.001f);
        float prev = -1;
        for (float k = 0; k <= 1; k += 0.05f) { float v = Logic.fadeCos(k); assertTrue(v >= prev); prev = v; }
    }

    @Test public void overspeedMphWhitelist() {
        assertEquals(100, Logic.overspeedKmh(100, false));
        assertEquals(97, Logic.overspeedKmh(60, true));
        assertEquals(64, Logic.overspeedKmh(40, true));
        assertEquals(0, Logic.overspeedKmh(0, true));
        assertEquals(100, Logic.overspeedKmh(999, false));
    }

    @Test public void songTitleCleaning() {
        assertEquals("LOA", Logic.songTitle("LOA", null, null, null));
        assertEquals("Real Song", Logic.songTitle("Bluetooth", "Real Song", null, null));
        assertEquals(null, Logic.songTitle("Unknown", "", "Real Song", null)); // subtitle never a title (no field mixing)
        assertEquals(null, Logic.songTitle(null, null, null, "Artist Name")); // artist never a title
        assertEquals(null, Logic.songTitle("Bluetooth", "unknown", "", null));
        assertEquals("ਪੰਜਾਬੀ ਗਾਣਾ", Logic.cleanSongText("  ਪੰਜਾਬੀ   ਗਾਣਾ "));
        assertEquals(null, Logic.cleanSongText(" \u200B "));
        // Johal photo v1.3.3: garbled DISPLAY_TITLE loses to a
        // clean TITLE; bracket junk glued to a fragment is cut.
        assertEquals("Real Song", Logic.songTitle(
                "anyan you.) [Gtct Rex]kmli long tail", "Real Song", null, "96"));
        assertEquals("anyan you.) kmli long tail",
                Logic.cleanSongText("anyan you.) [Gtct Rex]kmli long tail"));
        assertEquals("Song", Logic.cleanSongText("Song [dQw4w9WgXcQ]"));
        assertEquals("Song [Remix]", Logic.cleanSongText("Song [Remix]"));
        assertEquals("Song [Official Video]", Logic.cleanSongText("Song [Official Video]"));
        // Numeric artist rejected; subtitle/writer fallbacks used.
        assertEquals(null, Logic.cleanArtist("96"));
        assertEquals(null, Logic.cleanArtist("Track 3"));
        assertEquals("Diljit Dosanjh", Logic.cleanArtist("Diljit Dosanjh"));
        assertEquals("Real Artist", Logic.songArtist("Real Song", "96", null, "Real Artist • Album"));
        assertEquals(null, Logic.songArtist("Real Song", "96", "Real Song", null));
        // Johal v1.5.6: vendor ID "fMP104717" as title, both
        // widget and player. Junk IDs rejected, legit names kept.
        assertEquals(null, Logic.cleanSongText("fMP104717"));
        assertEquals(null, Logic.songTitle("fMP104717", "fMP104717", null, null));
        assertEquals("Real Song", Logic.songTitle("fMP104717", "Real Song", null, null));
        assertEquals("Blink182", Logic.cleanSongText("Blink182"));
        assertEquals("7 Years", Logic.cleanSongText("7 Years"));
        assertEquals("LOA", Logic.cleanSongText("LOA"));
        assertEquals(null, Logic.cleanArtist("fMP104717"));
        // Johal 31 Dec merged title: one field had the previous
        // song glued onto this one. The clean field wins whole,
        // whichever field it is; fields are never spliced.
        assertEquals("Someone you love is gone", Logic.songTitle(
                "Someone you love is gone", "Turn Mlsone you love is gone", null, null));
        assertEquals("Someone you love is gone", Logic.songTitle(
                "Turn Mlsone you love is gone", "Someone you love is gone", null, null));
        // Legit differing fields with no overlap: TITLE wins.
        assertEquals("Real Song (Remix)", Logic.songTitle(
                "Real Song", "Real Song (Remix)", null, null));
    }

    @Test public void credibleDuration() {
        // Johal v1.5.6: timeline claimed 0:13 for a full song.
        assertEquals(0, Logic.credibleDuration(13000, 13000));
        assertEquals(0, Logic.credibleDuration(0, 0));
        assertEquals(0, Logic.credibleDuration(-1, 0));
        assertEquals(0, Logic.credibleDuration(180000, 200000)); // pos past end
        assertEquals(180000, Logic.credibleDuration(180000, 60000));
        assertEquals(30000, Logic.credibleDuration(30000, 0));
        // Johal 31 Dec: seconds-reporting vendor stack. 213s song
        // as raw 213 was rejected, duration 0, seek never fired.
        assertEquals(213000, Logic.credibleDuration(213, 45));
        assertEquals(213000, Logic.credibleDuration(213, 0));
        assertEquals(0, Logic.credibleDuration(13, 13)); // still bogus short
        assertEquals(45000, Logic.normalizePosition(45, 213));
        assertEquals(45000, Logic.normalizePosition(45000, 213000)); // ms passthrough
        assertEquals(0, Logic.normalizePosition(-1, 213));
    }
    @Test public void anchoredPositionNoLoop() {
        // Frozen vendor raw at 45s, playing: display clock runs
        // from the anchor, never resets to 45s (the 1s loop).
        assertEquals(46000, Logic.anchoredPosition(45000, 1000, 45000, false, true, 2000, 213000));
        assertEquals(47000, Logic.anchoredPosition(45000, 1000, 45000, false, true, 3000, 213000));
        // Vendor changed (seek/track): re-anchor to vendor truth.
        assertEquals(90000, Logic.anchoredPosition(45000, 1000, 90000, true, true, 3000, 213000));
        // Paused: display freezes.
        assertEquals(45000, Logic.anchoredPosition(45000, 1000, 45000, false, false, 9000, 213000));
        // Capped at duration.
        assertEquals(213000, Logic.anchoredPosition(212000, 1000, 212000, false, true, 9000, 213000));
    }
    @Test public void trackChangedPoll() {
        assertTrue(Logic.trackChanged("a|a|x|180000", "Nimbus|Nimbus|y|200000"));
        assertFalse(Logic.trackChanged("a|a|x|180000", "a|a|x|180000"));
        assertFalse(Logic.trackChanged(null, "a"));
        assertTrue(Logic.positionReset(120000, 2000));
        assertFalse(Logic.positionReset(10000, 2000));
    }

    @Test public void diagnosticCategoriesSeparateNoise() {
        assertEquals(Logic.DIAG_AUDIO,Logic.diagnosticSection("WelcomeAnim video audio start"));
        assertEquals(Logic.DIAG_INTRO,Logic.diagnosticSection("WelcomeAnim frames decoded"));
        assertEquals(Logic.DIAG_WAKE,Logic.diagnosticSection("Wake decision:"));
        assertEquals(Logic.DIAG_TIMING,Logic.diagnosticSection("seek route 1"));
        assertEquals(Logic.DIAG_METADATA,Logic.diagnosticSection("Media track update"));
        assertEquals(Logic.DIAG_BT,Logic.diagnosticSection("TW reply what=71"));
        assertEquals(Logic.DIAG_GPS,Logic.diagnosticSection("GPS watchdog"));
    }
    @Test public void topwayRejectsReportedCorruptFragmentNotRealSongs() {
        assertNull(Logic.topwaySongText("E L O W E T ! H E R M A N E"));
        assertNull(Logic.topwaySongText("LELOWET!HERMANE"));
        assertNull(Logic.topwaySongText("ELOWET"));
        assertEquals("Stacy",Logic.topwaySongText("Stacy"));
        assertEquals("DREAM FUNK - Slowed",Logic.topwaySongText("DREAM FUNK - Slowed"));
        assertEquals("ਪੰਜਾਬੀ ਗਾਣਾ",Logic.topwaySongText("ਪੰਜਾਬੀ ਗਾਣਾ"));
    }
    @Test public void reportedTimingRejectsImpossiblePosition() {
        assertEquals(184000,Logic.sessionDuration(184));
        assertEquals(14000,Logic.sessionReportedPosition(14,184));
        assertEquals(17700,Logic.sessionReportedPosition(17700,184));
        assertEquals(-1,Logic.sessionReportedPosition(999999,184000));
        assertEquals(-1,Logic.sessionReportedPosition(-1,184000));
        assertEquals(11000,Logic.verifiedSessionPosition(10000,184000,1000,1,true));
        assertEquals(10000,Logic.verifiedSessionPosition(10000,184000,999999,1,true));
        assertEquals("Current",Logic.keepReportedTitle("Current",null));
        assertEquals("Next",Logic.keepReportedTitle("Current","Next"));
        assertEquals(0,Logic.twPosition(Integer.MIN_VALUE,184000));
    }
    @Test public void twClockRejectsInvalidAndClearsFlag() {
        assertEquals(11736,Logic.twPosition(-2147471912,184000));
        assertEquals(173203,Logic.twPosition(173203,184000));
        assertEquals(-1,Logic.twPosition(-1,184000));
        assertEquals(-1,Logic.twPosition(333000,184000));
    }
    @Test public void titleTracksFreshFieldRatherThanStaleTitle() {
        assertEquals("New Song",Logic.freshTitle("Old Song","Old Song","Old Song","Old Song","New Song"));
        assertEquals("New Song",Logic.freshTitle("Old Song","New Song","New Song","Old Song","New Song"));
        assertEquals("Next Song",Logic.freshTitle("Old Song","New Song","New Song","Next Song","New Song"));
    }
    @Test public void playerStyleSetting() {
        assertEquals(Logic.PLAYER_GLASS, Logic.playerStyle(99));
        assertEquals(Logic.PLAYER_MIDNIGHT, Logic.openingPlayerStyle(1));
        assertEquals(Logic.PLAYER_OBSIDIAN, Logic.openingPlayerStyle(0));
        assertEquals(Logic.PLAYER_MIDNIGHT, Logic.nextPlayerStyle(Logic.PLAYER_GLASS));
        assertEquals(Logic.PLAYER_OBSIDIAN, Logic.nextPlayerStyle(Logic.PLAYER_MIDNIGHT));
        assertEquals(Logic.PLAYER_GLASS, Logic.nextPlayerStyle(Logic.PLAYER_OBSIDIAN));
        assertEquals(3, Logic.PLAYER_STYLES.length);
        assertEquals(5000, Logic.PLAYER_HIDE_MS);
        assertEquals("0:00", Logic.fmtTime(0));
        assertEquals("1:24", Logic.fmtTime(84000));
        assertEquals("3:31", Logic.fmtTime(211000));
        assertEquals(0f, Logic.seekFraction(100, 250, 1030), 0.001f);
        assertEquals(0.5f, Logic.seekFraction(640, 250, 1030), 0.001f);
        assertEquals(1f, Logic.seekFraction(2000, 250, 1030), 0.001f);
    }

    @Test public void speedGateParkedJitter() {
        Logic.SpeedGate g = new Logic.SpeedGate();
        // Johal parked video: 6/8/4 km/h standing still reads 0.
        assertEquals(0, g.apply(6, 2, 10), 0);
        assertEquals(0, g.apply(8, 3, 10), 0);
        assertEquals(0, g.apply(4, 1, 10), 0);
        assertFalse(g.moving);
        // Poor accuracy alone never opens the gate.
        assertEquals(0, g.apply(12, 2, 60), 0);
        // Genuine motion opens it; slow driving then shows.
        assertEquals(14, g.apply(14, 13, 10), 0);
        assertTrue(g.moving);
        assertEquals(7, g.apply(7, 7, 10), 0);
        // Three near-still fixes close it again.
        g.apply(2, 1, 10); g.apply(1, 0, 10);
        assertEquals(0, g.apply(0, 0, 10), 0);
        assertFalse(g.moving);
        assertEquals(0, g.apply(8, 2, 10), 0); // jitter after stop stays 0
    }

    @Test public void playbackTruthAndSmoothing() {
        assertTrue(Logic.playbackTruth(false, true, false)); // stale PAUSED, music audible
        assertTrue(Logic.playbackTruth(false, false, true)); // position advancing
        assertFalse(Logic.playbackTruth(false, false, false));
        float v=0; for(int i=0;i<60;i++) v=Logic.smoothLevel(v,1f,1f/60f);
        assertTrue(v>0.95f && v<=1f);
        assertTrue(Logic.smoothLevel(1f,0f,1f/60f)>0.8f); // release falls between beats
        assertTrue(Logic.barLevel(0.2f) < Logic.barLevel(0.6f));
        assertTrue(Logic.barLevel(2f) <= 0.92f); // loud bass compresses, never pins
    }
    @org.junit.Test public void logoLoadingFinishesSweepRatherThanRestartingTimeline() {
        Logic.LogoLoading g = new Logic.LogoLoading();
        for (int i = 0; i < 15; i++) g.tick(80, false, false);
        assertFalse(g.released);
        assertTrue(g.sweeps >= 1);
        g.tick(10, true, false);
        assertFalse(g.released);
        for (int i = 0; i < 20 && !g.released; i++) g.tick(80, true, false);
        assertTrue(g.released);
        assertEquals(1f, g.sweep(), 0f);
    }
    @Test public void logoLoadingReadyEndsFirstSweep() {
        Logic.LogoLoading g = new Logic.LogoLoading();
        g.tick(199, true, false);
        assertFalse(g.released);
        g.tick(1, true, false);
        assertTrue(g.released);
        assertEquals(1, g.sweeps);
    }
    @org.junit.Test public void logoLoadingTimeoutCannotHang() {
        Logic.LogoLoading g = new Logic.LogoLoading();
        g.tick(50, false, true);
        assertTrue(g.released);
        assertEquals(1f, g.sweep(), 0f);
    }
    @Test public void logoPcmExactlyMatchesSweepAndPreservesPhaseAfterStalls() {
        assertEquals(39690, Logic.LOGO_SWEEP_MS * 44100 / 1000);
        assertEquals(0, Logic.logoAudioFrame(0, 44100));
        assertEquals(19845, Logic.logoAudioFrame(450, 44100));
        assertEquals(0, Logic.logoAudioFrame(900, 44100));
        assertEquals(19845, Logic.logoAudioFrame(1350, 44100));
        Logic.LogoLoading g = new Logic.LogoLoading();
        g.tick(1100, false, false);
        assertEquals(2, g.sweeps);
        assertEquals(0, g.sweepMs);
        assertFalse(g.released);
        g.tick(900, true, false);
        assertTrue(g.released);
    }
    @Test public void lightDecodeOnlyWhenBufferedThroughputCannotKeepUp() {
        assertFalse(Logic.introNeedsLightDecode(1300, 10, 24, 9000, 16));
        assertFalse(Logic.introNeedsLightDecode(840, 12, 24, 9000, 16));
        assertTrue(Logic.introNeedsLightDecode(1560, 12, 24, 9000, 16));
        assertFalse(Logic.introNeedsLightDecode(1080, 12, 24, 9000, 36));
    }
    @org.junit.Test public void videoCoverGeometry() {
        assertEquals(1f, Logic.videoCoverScale(1280, 800, 1280, 800), .0001f);
        assertEquals(1.6f, Logic.videoCoverScale(1280, 800, 800, 500), .0001f);
        assertEquals(1.5f, Logic.videoCoverScale(1920, 1080, 1280, 800), .0001f);
        assertEquals(1.25f, Logic.videoCoverScale(800, 1000, 1280, 800), .0001f);
    }
    @org.junit.Test public void wakeAudioIsolation() {
        assertTrue(Logic.oldAudioAfterLongSleep(1000, 60000, 50000));
        assertFalse(Logic.oldAudioAfterLongSleep(59000, 60000, 50000));
        assertFalse(Logic.oldAudioAfterLongSleep(1000, 60000, 2000));
        assertFalse(Logic.oldAudioAfterLongSleep(1000, 60000, -1));
        assertFalse(Logic.mayPlayWelcomeChime(Logic.SOUND_CHIME_MUSIC, Logic.SOUND_MUSIC_ONLY, Logic.VOICE_SYSTEM));
        assertFalse(Logic.mayPlayWelcomeChime(Logic.SOUND_MUSIC_ONLY, Logic.SOUND_CHIME_MUSIC, Logic.VOICE_SYSTEM));
        assertFalse(Logic.mayPlayWelcomeChime(Logic.SOUND_CHIME_MUSIC, Logic.SOUND_CHIME_MUSIC, Logic.VOICE_OFF));
        assertTrue(Logic.mayPlayWelcomeChime(Logic.SOUND_CHIME_MUSIC, Logic.SOUND_CHIME_MUSIC, Logic.VOICE_SYSTEM));
    }

    @Test public void welcomeIntervalsRespectActualDarkDuration() {
        assertArrayEquals(new int[]{0,5,10,15,20,25,30,40,60},Logic.WELCOME_INTERVALS);
        for (int m:Logic.WELCOME_INTERVALS) {
            assertEquals(m,Logic.welcomeInterval(m));
            if (m==0) { assertTrue(Logic.welcomeIntervalAllows(m,-1)); continue; }
            assertFalse(Logic.welcomeIntervalAllows(m,-1));
            assertFalse(Logic.welcomeIntervalAllows(m,m*60000L-1));
            assertTrue(Logic.welcomeIntervalAllows(m,m*60000L));
        }
        assertEquals(0,Logic.welcomeInterval(99));
    }
    @Test public void screenOffClockHandlesDeepSleepAndReboot() {
        assertEquals(1800000L,Logic.screenOffDuration(1000,10000000,7,1801000,10000001,7));
        assertEquals(3600000L,Logic.screenOffDuration(1000,10000000,7,20,13600000,8));
        assertEquals(-1,Logic.screenOffDuration(1000,0,7,20,13600000,8));
        assertEquals(-1,Logic.screenOffDuration(1000,10000000,7,20,9999999,8));
        assertEquals(-1,Logic.screenOffDuration(0,0,7,50000,13600000,7));
    }
    @Test public void invalidTitleAndTimelineNeverBecomePresentation() {
        assertNull(Logic.checkedTitle("EloweT!hermane, MC Caja, another",true));
        assertNull(Logic.checkedTitle("An Artist",true,"An Artist"));
        assertEquals("Stacy",Logic.checkedTitle("Stacy",true,"An Artist"));
        assertTrue(Logic.usableTimeline(26000,230000,200,false));
        assertFalse(Logic.usableTimeline(26000,230000,5001,false));
        assertFalse(Logic.usableTimeline(26000,230000,200,true));
        assertFalse(Logic.usableTimeline(-1,230000,200,false));
        assertFalse(Logic.usableTimeline(231000,230000,200,false));
    }

    @Test public void independentVendorTimingSamplesConfirmProgress() {
        assertTrue(Logic.coherentClockPair(26478,230000,1000,28478,230000,3000));
        assertTrue(Logic.coherentClockPair(11736,184000,1000,18981,184000,8245));
        assertFalse(Logic.coherentClockPair(10000,230000,1000,10000,230000,3000));
        assertFalse(Logic.coherentClockPair(100000,230000,1000,2000,230000,3000));
        assertFalse(Logic.coherentClockPair(10000,230000,1000,20000,184000,3000));
        assertFalse(Logic.coherentClockPair(10000,230000,1000,100000,230000,3000));
        assertTrue(Logic.matchingClock(26000,230000,27000,230000));
        assertFalse(Logic.matchingClock(26000,230000,0,230000));
    }
}
