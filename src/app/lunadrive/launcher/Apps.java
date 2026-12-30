package app.lunadrive.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Finds the apps on this display. Car displays differ, so nothing here depends on one maker's apps. */
final class Apps {
    static final String FUEL = "fuellog.mileage", GOOGLE_MAPS = "com.google.android.apps.maps";
    static final int VIDEOS = 0, MUSIC = 1, THIRD = 2, BLUETOOTH = 3;
    private static final String[] MAPS = {GOOGLE_MAPS, "com.google.android.apps.mapslite", "com.waze", "com.mmi.maps", "app.organicmaps", "net.osmand", "net.osmand.plus"};
    private static final String[][] FIRST = {
        {"com.google.android.youtube", "org.schabi.newpipe", "InfinityLoop1309.NewPipeEnhanced", "org.videolan.vlc"},
        {"com.spotify.music", "com.google.android.apps.youtube.music", "com.jio.media.jiobeats", "com.gaana", "com.metrolist.music", "org.oxycblt.auxio"},
        {FUEL}, {},
    };
    /** Makers name their own apps differently, but nearly always with one of these words. */
    private static final Pattern[] LIKE = {
        Pattern.compile("video"), Pattern.compile("music"), Pattern.compile("radio|\\.fm(\\.|$)"), Pattern.compile("bluetooth|\\.bt(\\.|$)|btphone"),
    };
    private static final Map<String, Object[]> KNOWN = new HashMap<>();
    static {
        Object[][] k = {
            {FUEL, "Fuel log", R.drawable.ic_pump}, {"com.android.settings", "Settings", R.drawable.ic_settings}, {"com.android.vending", "Play Store", R.drawable.ic_store},
            {GOOGLE_MAPS, "Google Maps", R.drawable.ic_pin}, {"com.android.chrome", "Chrome", R.drawable.ic_web}, {"com.android.bluetooth", "Bluetooth", R.drawable.ic_bluetooth},
        };
        for (Object[] o : k) KNOWN.put((String) o[0], new Object[] {o[1], o[2]});
    }

    static final class App {
        String name, id;
        int icon;
        Drawable own;
        boolean hidden;
        Intent intent() { return Apps.intent(id); }
    }

    private Apps() {}

    /** Built-in entries with no launcher icon of their own
        (Johal, 30 Dec 2026: Equalizer was missing from the picker
        because the vendor EQ app has no CATEGORY_LAUNCHER activity,
        and the picker only listed launcher apps). */
    static final String EQ = "builtin:equalizer", BT = "builtin:bluetooth", TLINK = "builtin:tlink";
    static boolean builtin(String id) { return id != null && id.startsWith("builtin:"); }
    static String builtinName(String id) { return EQ.equals(id) ? "Equalizer" : BT.equals(id) ? "Bluetooth" : "Tlink"; }
    static int builtinIcon(String id) { return EQ.equals(id) ? R.drawable.ic_eq : BT.equals(id) ? R.drawable.ic_bluetooth : R.drawable.ic_carplay; }

    static Intent intent(String id) {
        if (EQ.equals(id)) return equalizerIntent();
        if (BT.equals(id)) return new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS);
        if (TLINK.equals(id)) return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName.unflattenFromString(id));
    }

    /** System audio-effect panel; vendor EQ apps usually answer this
        even with no launcher icon. */
    static Intent equalizerIntent() {
        return new Intent("android.media.action.DISPLAY_AUDIO_EFFECT_CONTROL_PANEL")
                .putExtra("android.media.extra.AUDIO_SESSION", 0)
                .putExtra("android.media.extra.PACKAGE_NAME", "app.lunadrive.launcher")
                .putExtra("android.media.extra.CONTENT_TYPE", 2);
    }

    private static final String[] EQ_PKGS = {"com.android.musicfx", "com.tw.eq", "com.tw.equalizer",
            "com.topway.eq", "com.syu.eq", "com.fyt.eq", "com.ts.eq", "com.nwd.eq", "com.junsun.eq"};

    /** Equalizer intent that resolves on this unit, or null. Tries the
        system panel, then known vendor EQ packages (launch intent, then
        any MAIN activity in the package). */
    static Intent equalizer(Context c) {
        PackageManager pm = c.getPackageManager();
        Intent panel = equalizerIntent();
        if (pm.resolveActivity(panel, 0) != null) return panel;
        for (String pkg : EQ_PKGS) {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null) return launch;
            List<ResolveInfo> acts = pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).setPackage(pkg), 0);
            if (!acts.isEmpty()) return new Intent(Intent.ACTION_MAIN)
                    .setComponent(new ComponentName(pkg, acts.get(0).activityInfo.name));
        }
        return null;
    }

    static List<ResolveInfo> all(Context c) {
        List<ResolveInfo> out = new ArrayList<>(c.getPackageManager().queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
        out.removeIf(r -> r.activityInfo.packageName.equals(c.getPackageName()));
        return out;
    }

    static String id(ResolveInfo r) { return new ComponentName(r.activityInfo.packageName, r.activityInfo.name).flattenToString(); }

    static Set<String> hidden(Context c) { return new HashSet<>(Store.prefs(c).getStringSet("hidden", new HashSet<>())); }

    /** Slow with many apps: not for the main thread. */
    static List<App> list(Context c, boolean withHidden) {
        PackageManager pm = c.getPackageManager();
        Set<String> hidden = hidden(c);
        List<App> out = new ArrayList<>();
        for (ResolveInfo r : all(c)) {
            App a = new App();
            a.id = id(r);
            a.hidden = hidden.contains(a.id);
            if (a.hidden && !withHidden) continue;
            Object[] k = KNOWN.get(r.activityInfo.packageName);
            a.name = k != null ? (String) k[0] : r.loadLabel(pm).toString();
            if (k != null) a.icon = (Integer) k[1]; else a.own = r.loadIcon(pm);
            out.add(a);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        // Built-ins first so Equalizer/Bluetooth/Tlink are always
        // pickable even when they have no launcher icon.
        List<App> withBuiltins = new ArrayList<>();
        for (String id : new String[] {EQ, BT, TLINK}) {
            App a = new App(); a.id = id; a.name = builtinName(id); a.icon = builtinIcon(id);
            withBuiltins.add(a);
        }
        withBuiltins.addAll(out);
        return withBuiltins;
    }

    static String name(Context c, String pkg) {
        Object[] k = KNOWN.get(pkg);
        if (k != null) return (String) k[0];
        try { return c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)).toString(); } catch (PackageManager.NameNotFoundException e) { return "another app"; }
    }

    static String pkg(String id) { return id.substring(0, id.indexOf('/')); }

    static boolean installed(Context c, String pkg) { return c.getPackageManager().getLaunchIntentForPackage(pkg) != null; }

    /** The app for one of the four buttons: the driver's choice, else a likely one, else null. */
    static String button(Context c, int slot) {
        List<ResolveInfo> all = all(c);
        String chosen = Store.prefs(c).getString("button " + slot, null);
        if (builtin(chosen)) return chosen;
        if (chosen != null) for (ResolveInfo r : all) if (id(r).equals(chosen)) return chosen;
        for (String pkg : FIRST[slot]) for (ResolveInfo r : all) if (r.activityInfo.packageName.equals(pkg)) return id(r);
        for (ResolveInfo r : all) if (LIKE[slot].matcher(r.activityInfo.packageName.toLowerCase(Locale.ROOT)).find()) return id(r);
        return null;
    }

    /** Left-rail slots (Johal, 30 Dec 2026): Bluetooth, Music, YouTube,
        Phone by default; every slot long-press changeable ("rail i"). */
    private static final String[][] RAIL_FIRST = {
        {"com.tw.bt", "com.android.bluetooth"},
        {"com.spotify.music", "com.google.android.apps.youtube.music", "com.jio.media.jiobeats", "com.gaana", "com.metrolist.music", "org.oxycblt.auxio"},
        {"com.google.android.youtube", "org.schabi.newpipe", "InfinityLoop1309.NewPipeEnhanced"},
        {"com.tw.bt", "com.android.dialer", "com.google.android.dialer"},
    };
    private static final Pattern[] RAIL_LIKE = {
        Pattern.compile("bluetooth|\\.bt(\\.|$)|btphone"), Pattern.compile("music"),
        Pattern.compile("youtube"), Pattern.compile("phone|dialer|btphone"),
    };

    static String rail(Context c, int slot) {
        List<ResolveInfo> all = all(c);
        String chosen = Store.prefs(c).getString("rail " + slot, null);
        if (builtin(chosen)) return chosen;
        if (chosen != null) for (ResolveInfo r : all) if (id(r).equals(chosen)) return chosen;
        for (String pkg : RAIL_FIRST[slot]) for (ResolveInfo r : all) if (r.activityInfo.packageName.equals(pkg)) return id(r);
        for (ResolveInfo r : all) if (RAIL_LIKE[slot].matcher(r.activityInfo.packageName.toLowerCase(Locale.ROOT)).find()) return id(r);
        return null;
    }

    /** T-Link phone-mirroring app (Johal's display), by package or label, else null. */
    static String tlink(Context c) {
        String[] pkgs = {"com.zjinnova.zlink", "cn.manstep.phonemirrorBox", "com.carplay.tlink", "com.suding.speedplay"};
        List<ResolveInfo> all = all(c);
        for (String pkg : pkgs) for (ResolveInfo r : all) if (r.activityInfo.packageName.equals(pkg)) return id(r);
        Pattern like = Pattern.compile("t-?link|zlink|phonemirror|carlink");
        PackageManager pm = c.getPackageManager();
        for (ResolveInfo r : all)
            if (like.matcher(r.activityInfo.packageName.toLowerCase(Locale.ROOT)).find()
                    || like.matcher(r.loadLabel(pm).toString().toLowerCase(Locale.ROOT)).find()) return id(r);
        return null;
    }

    /** The package used for maps, or null to let Android choose. */
    static String maps(Context c) {
        String chosen = Store.prefs(c).getString("maps", null);
        return chosen != null && installed(c, chosen) ? chosen : anyMap(c);
    }

    /**
     * A known maps app, or null to let Android choose. With Open Headunit on the display Android may not, because that
     * answers for places too but only opens itself: then it is the driver's usual one, else any, else null for none.
     */
    static String anyMap(Context c) {
        for (String m : MAPS) if (installed(c, m)) return m;
        if (!installed(c, Auto.APP)) return null;
        PackageManager pm = c.getPackageManager();
        List<ResolveInfo> can = new ArrayList<>(pm.queryIntentActivities(place(""), PackageManager.MATCH_DEFAULT_ONLY));
        ResolveInfo usual = pm.resolveActivity(place(""), PackageManager.MATCH_DEFAULT_ONLY);
        if (usual != null) can.add(0, usual); // Without a usual one this is Android's own chooser, which has no icon.
        for (ResolveInfo r : can) {
            String pkg = r.activityInfo.packageName;
            if (!pkg.equals(Auto.APP) && installed(c, pkg)) return pkg;
        }
        return null;
    }

    static Intent search(Context c, String what) { return place(what).setPackage(maps(c)); }

    static Intent place(String to) { return new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(to))); }

    /** Turn-by-turn where the maps app allows it; other apps show the place first. */
    static Intent directions(Context c, String to) {
        String m = maps(c);
        boolean point = to.matches("-?[0-9.]+,-?[0-9.]+");
        if (GOOGLE_MAPS.equals(m) || "com.google.android.apps.mapslite".equals(m)) return new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(to))).setPackage(m);
        if ("com.waze".equals(m) && point) return new Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=" + to + "&navigate=yes")).setPackage(m);
        return new Intent(Intent.ACTION_VIEW, Uri.parse(point ? "geo:" + to + "?q=" + to : "geo:0,0?q=" + Uri.encode(to))).setPackage(m);
    }
}
