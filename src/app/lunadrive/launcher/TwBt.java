package app.lunadrive.launcher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.view.KeyEvent;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Bluetooth music control on Topway (TS-series) head units, whose phone link
 * runs in a module served by the firmware class android.tw.john.TWUtil as
 * channel 8 — the same channel the factory com.tw.bt app opens. Command 20
 * (REQUEST_AV_PLAY) takes 0 = play/pause, 2 = next, 3 = previous;
 * 40465,192,8 makes Bluetooth the unit's audio source. Interface read from
 * the stock app by the MibDroid/TheCarLauncher project (github.com/LazarC11).
 *
 * v4 fixes a v3 bug: writes were queued with postAtTime(elapsedRealtime),
 * but Handler clocks run on uptimeMillis. On a display that sleeps instead
 * of rebooting, elapsedRealtime is far ahead of uptime, so the queued writes
 * sat in the future and never ran during the test. v4 also opens eagerly on
 * the worker thread, sends the reference project's opening queries, records
 * open/write return values and module replies in Diag, and reopens after a
 * failed write. Also tries BluetoothA2dpSink.sendMediaKeyEvent as a second
 * route for units on Android's own Bluetooth stack.
 */
final class TwBt {
    private static final String CLS = "android.tw.john.TWUtil";
    private static final short[] IDS = {262, 267, 274, 513, 515, 769, 1296, (short) 40456, (short) 40477};
    private static final int GET_PAIR_INFO = 3, GET_HFP_INFO = 8,
            REQUEST_AV_PLAY = 20, REQUEST_NAME = 30, MSG_ACTIVITY = 40465;
    private static final int PROFILE_A2DP_SINK = 11;
    private static final long GAP_MS = 60;

    private static TwBt instance;
    private final Handler worker;
    private final Handler incoming = new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message m) {
            if (m.what == 71) {
                long p=Logic.twPosition(m.arg1,m.arg2);
                if (p>=0) {
                    long now=android.os.SystemClock.elapsedRealtime();
                    Clock old=clock;
                    boolean advancing=old!=null && Logic.coherentClockPair(old.pos,old.dur,old.at,p,m.arg2,now);
                    // A pause can retain the previous confirmed reading, but
                    // repeating zero/frozen values cannot confirm a new track.
                    boolean pausedMatch=old!=null && old.confirmed && p==old.pos && Math.abs(m.arg2-old.dur)<=1000 && now-old.at<=12000;
                    clock=new Clock(p,m.arg2,now,advancing || pausedMatch,advancing);
                } else clock=null;
            }
            String extra = "";
            try {
                if (m.obj != null) {
                    Object o3 = m.obj.getClass().getField("obj3").get(m.obj);
                    if (o3 instanceof byte[]) extra = " " + new String((byte[]) o3);
                    else if (o3 instanceof String) extra = " " + o3;
                }
            } catch (Throwable ignored) { }
            Diag.log("TW reply what=" + m.what + " arg1=" + m.arg1 + " arg2=" + m.arg2 + extra);
        }
    };
    static final class Clock {
        final long pos,dur,at;
        final boolean confirmed,advancing;
        Clock(long p,long d,long t,boolean verified,boolean moving) {
            pos=p;dur=d;at=t;confirmed=verified;advancing=moving;
        }
    }
    private volatile Clock clock;
    static Clock recentClock() {
        TwBt t=instance; Clock x=t==null?null:t.clock;
        return x!=null && android.os.SystemClock.elapsedRealtime()-x.at<=12000?x:null;
    }
    // v1.6.68: passive playback-clock listener. No repeated GET_AV_INFO
    // requests; these may compete with the factory Bluetooth application.
    private Object tw;
    /** Last known channel state, updated by the worker; press() reports this. */
    private volatile boolean openState;
    private Method write1, write2, write3;
    private long lastOpenTry, nextAt;
    private volatile Object a2dpSink;

    private final Context app;
    private TwBt(Context c) {
        app = c.getApplicationContext();
        Diag.init(c);
        HandlerThread t = new HandlerThread("tw-bt");
        t.start();
        worker = new Handler(t.getLooper());
        // Open eagerly, like the reference project, so the channel and its
        // passive listener is ready long before the first button tap.
        worker.post(() -> {
            Diag.log("TW module used()=" + used() + " persist.tw.bt.module=" + moduleProp());
            open();
        });
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null) a.getProfileProxy(c.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    a2dpSink = proxy;
                    Diag.log("A2DP sink proxy connected");
                }
                public void onServiceDisconnected(int profile) { a2dpSink = null; }
            }, PROFILE_A2DP_SINK);
        } catch (Throwable e) {
            Diag.log("A2DP sink proxy failed: " + e.getClass().getSimpleName());
        }
    }

    static synchronized TwBt get(Context c) {
        if (instance == null) instance = new TwBt(c);
        return instance;
    }

    private static int moduleProp() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            return (Integer) sp.getMethod("getInt", String.class, int.class)
                    .invoke(null, "persist.tw.bt.module", 2);
        } catch (Throwable t) {
            return -99;
        }
    }

    static boolean used() {
        try {
            Class.forName(CLS);
        } catch (Throwable t) {
            return false;
        }
        int module = moduleProp();
        return module == -99 || module != 0;
    }

    private synchronized boolean open() {
        if (tw != null) { openState = true; return true; }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastOpenTry < 5000) return false;
        lastOpenTry = now;
        try {
            Class<?> k = Class.forName(CLS);
            Object o = k.getConstructor(int.class).newInstance(8);
            Object r;
            try {
                r = k.getMethod("open", short[].class, int.class).invoke(o, IDS, 115200);
            } catch (NoSuchMethodException e) {
                r = k.getMethod("open", short[].class).invoke(o, (Object) IDS);
            }
            Diag.log("TWUtil(8) open returned " + r);
            k.getMethod("start").invoke(o);
            k.getMethod("addHandler", String.class, Handler.class).invoke(o, "CarHomeBt", incoming);
            write1 = k.getMethod("write", int.class);
            write2 = k.getMethod("write", int.class, int.class);
            write3 = k.getMethod("write", int.class, int.class, int.class);
            tw = o;
            openState = true;
            // Passive listener only: never query HFP, pairing or media status.
            return true;
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null
                    ? t.getCause() : t;
            Diag.log("TWUtil(8) open failed: " + c.getClass().getSimpleName()
                    + (c.getMessage() != null ? " " + c.getMessage() : ""));
            tw = null;
            openState = false;
            return false;
        }
    }

    /** Queues a command (argc 1: what; 2: what, a1; 3: what, a1, a2), one every 60 ms.
        Handler time is uptimeMillis — NOT elapsedRealtime (the v3 bug). */
    private synchronized void send(final int what, final int a1, final int a2, final int argc) {
        long now = android.os.SystemClock.uptimeMillis();
        nextAt = Math.max(now, nextAt + GAP_MS);
        worker.postAtTime(() -> {
            if (Media.voiceActive(app)) { Diag.log("TW command suppressed during voice/call mode"); return; }
            Object o;
            Method m1, m2, m3;
            synchronized (TwBt.this) {
                if (tw == null && !open()) {
                    Diag.log("TW write " + what + " skipped: channel closed");
                    return;
                }
                o = tw; m1 = write1; m2 = write2; m3 = write3;
            }
            try {
                Object r = argc >= 3 ? m3.invoke(o, what, a1, a2)
                        : argc == 2 ? m2.invoke(o, what, a1) : m1.invoke(o, what);
                Diag.log("TW write " + what + "," + a1 + (argc >= 3 ? "," + a2 : "") + " returned " + r);
            } catch (Throwable t) {
                Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null
                        ? t.getCause() : t;
                Diag.log("TW write " + what + " failed: " + c.getClass().getSimpleName()
                        + (c.getMessage() != null ? " " + c.getMessage() : ""));
                synchronized (TwBt.this) { tw = null; openState = false; }
            }
        }, nextAt);
    }

    /** Sends the Topway module command. Returns false if TWUtil is not on this unit. */
    boolean press(int key) {
        if (Media.voiceActive(app)) return false;
        if (key != KeyEvent.KEYCODE_MEDIA_NEXT && key != KeyEvent.KEYCODE_MEDIA_PREVIOUS) return false;
        if (!used()) {
            Diag.log("TW press skipped: module not used on this unit");
            return false;
        }
        // Report the last known state: if the channel is not open, say so
        // (and kick a reopen) so Media falls through to the next route
        // instead of waiting on a command that will never be sent.
        if (!openState) {
            worker.post(() -> open());
            Diag.log("TW press not sent: channel not open yet");
            return false;
        }
        int cmd = key == KeyEvent.KEYCODE_MEDIA_NEXT ? 2
                : key == KeyEvent.KEYCODE_MEDIA_PREVIOUS ? 3 : 0;
        Diag.log("TW press key=" + key + " cmd=" + cmd);
        send(MSG_ACTIVITY, 192, 8, 3); // Bluetooth becomes the audio source.
        send(REQUEST_AV_PLAY, cmd, 0, 2);
        return true;
    }

    /** Make Bluetooth the unit's audio source again — the same
        nudge opening the factory Bluetooth app gives. Phone
        music can play silently after welcome/mute focus changes
        until this is sent (Johal v1.3.0). No play/pause command,
        so playback itself is never toggled. */
    void selectSource() {
        if (!used() || !openState || Media.voiceActive(app)) return;
        Diag.log("TW select Bluetooth audio source");
        send(MSG_ACTIVITY, 192, 8, 3);
    }

    /** A2DP-sink key down/up separately, for FF/REW seek holds. */
    boolean a2dpKeyDown(int key, boolean down) {
        long now=android.os.SystemClock.uptimeMillis();
        return a2dpEvent(new KeyEvent(now,now,down?KeyEvent.ACTION_DOWN:KeyEvent.ACTION_UP,key,0));
    }
    boolean a2dpEvent(KeyEvent event) {
        try {
            if (a2dpSink == null) return false;
            Method connected = a2dpSink.getClass().getMethod("getConnectedDevices");
            List<?> devices = (List<?>) connected.invoke(a2dpSink);
            if (devices == null || devices.isEmpty()) return false;
            Method send = a2dpSink.getClass().getMethod("sendMediaKeyEvent", BluetoothDevice.class, KeyEvent.class);
            for (Object d : devices) send.invoke(a2dpSink,d,event);
            return true;
        } catch (Throwable t) { return false; }
    }

    /** Hidden A2DP-sink media key, for units using Android's Bluetooth stack. */
    boolean a2dpKey(int key) {
        try {
            if (a2dpSink == null) {
                Diag.log("A2DP sink: no proxy");
                return false;
            }
            Method connected = a2dpSink.getClass().getMethod("getConnectedDevices");
            List<?> devices = (List<?>) connected.invoke(a2dpSink);
            if (devices == null || devices.isEmpty()) {
                Diag.log("A2DP sink: no connected devices");
                return false;
            }
            Method send = a2dpSink.getClass().getMethod("sendMediaKeyEvent", BluetoothDevice.class, KeyEvent.class);
            for (Object d : devices) {
                Object r1 = send.invoke(a2dpSink, d, new KeyEvent(KeyEvent.ACTION_DOWN, key));
                Object r2 = send.invoke(a2dpSink, d, new KeyEvent(KeyEvent.ACTION_UP, key));
                Diag.log("A2DP sink key=" + key + " returned " + r1 + "/" + r2);
            }
            return true;
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null
                    ? t.getCause() : t;
            Diag.log("A2DP sink failed: " + c.getClass().getSimpleName()
                    + (c.getMessage() != null ? " " + c.getMessage() : ""));
            return false;
        }
    }
}
