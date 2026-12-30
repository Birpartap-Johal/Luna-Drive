package app.lunadrive.launcher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Engine RPM from an ELM327 OBD2 Bluetooth dongle (SPP), PID 010C:
 * reply "41 0C A B" -> rpm = (256*A + B) / 4. This is the universal route:
 * Topway's TWUtil/CAN channels expose no documented RPM message to
 * third-party apps, and a CAN decoder box (if fitted) feeds the factory
 * apps, not a public API. Degrades to -1 ("--") with no dongle chosen,
 * not paired, or not answering. No pop-ups; status goes to Diag.
 */
final class Rpm {
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static Rpm instance;
    private final Context app;
    private volatile int rpm = -1;
    private volatile String status = "off";
    private Thread thread;
    private volatile boolean run;
    private volatile int generation;
    private volatile BluetoothSocket liveSocket;

    private Rpm(Context c) { app = c.getApplicationContext(); Diag.init(app); }

    static synchronized Rpm get(Context c) {
        if (instance == null) instance = new Rpm(c);
        return instance;
    }

    boolean enabled() { return Store.prefs(app).getBoolean("rpm on", true); }

    /** Android 12+ needs BLUETOOTH_CONNECT granted at runtime or every
        Bluetooth call throws SecurityException (empty picker, dead RPM). */
    boolean hasPermission() {
        return Build.VERSION.SDK_INT < 31
                || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }
    String address() { return Store.prefs(app).getString("rpm device", ""); }
    int value() { return enabled() ? rpm : -1; }
    String status() { return hasPermission() ? status : "Bluetooth permission needed"; }

    /** Bonded Bluetooth devices, for the settings picker. */
    List<BluetoothDevice> bonded() {
        List<BluetoothDevice> out = new ArrayList<>();
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null && a.getBondedDevices() != null) out.addAll(a.getBondedDevices());
        } catch (Throwable t) {
            Diag.log("RPM bonded list failed: " + t.getClass().getSimpleName());
        }
        return out;
    }

    String deviceName() {
        if (!hasPermission()) return "Allow Bluetooth";
        String addr = address();
        if (addr.isEmpty()) return "Choose dongle";
        for (BluetoothDevice d : bonded()) {
            if (addr.equals(d.getAddress())) {
                String n = null;
                try { n = d.getName(); } catch (Throwable ignored) { }
                return n == null ? addr : n;
            }
        }
        return addr;
    }

    synchronized void start() {
        if (!hasPermission()) { status = "Bluetooth permission needed"; rpm = -1; return; }
        if (!enabled() || address().isEmpty()) { status = address().isEmpty() ? "no dongle chosen" : "off"; rpm = -1; return; }
        if (thread != null && thread.isAlive()) return;
        run = true;
        final int gen = ++generation;
        thread = new Thread(() -> loop(gen), "rpm-obd");
        thread.setDaemon(true);
        thread.start();
    }

    synchronized void restart() {
        // Bump the generation and close the socket: interrupt alone does not
        // break a blocked connect()/read, and the old thread must never wake
        // up alongside the new one fighting over the same dongle.
        generation++;
        run = false;
        BluetoothSocket s = liveSocket;
        liveSocket = null;
        if (s != null) { try { s.close(); } catch (Throwable ignored) { } }
        if (thread != null) thread.interrupt();
        thread = null;
        rpm = -1;
        start();
    }

    private boolean alive(int gen) { return run && gen == generation; }

    private void loop(int gen) {
        while (alive(gen)) {
            BluetoothSocket socket = null;
            try {
                BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
                if (a == null) { status = "no Bluetooth"; return; }
                BluetoothDevice d = a.getRemoteDevice(address());
                status = "connecting";
                try {
                    socket = d.createRfcommSocketToServiceRecord(SPP);
                    socket.connect();
                } catch (Throwable e) {
                    // Many ELM327 clones need the insecure/fallback channel.
                    try { if (socket != null) socket.close(); } catch (Throwable ignored) { }
                    java.lang.reflect.Method m = d.getClass().getMethod("createRfcommSocket", int.class);
                    socket = (BluetoothSocket) m.invoke(d, 1);
                    socket.connect();
                }
                liveSocket = socket;
                if (!alive(gen)) { try { socket.close(); } catch (Throwable ignored) { } return; }
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                Diag.log("RPM dongle connected " + address());
                for (String cmd : new String[]{"ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0"}) {
                    String r = ask(in, out, cmd, 3000);
                    Diag.log("RPM " + cmd + " -> " + trim(r));
                }
                status = "reading";
                int misses = 0;
                while (alive(gen)) {
                    String r = ask(in, out, "010C", 1500);
                    int v = parse(r);
                    if (v >= 0) { rpm = v; misses = 0; }
                    else if (++misses > 6) throw new java.io.IOException("no 010C reply: " + trim(r));
                    Thread.sleep(400);
                }
            } catch (Throwable t) {
                rpm = -1;
                status = "waiting (" + t.getClass().getSimpleName() + ")";
                Diag.log("RPM link lost: " + t.getClass().getSimpleName()
                        + (t.getMessage() != null ? " " + t.getMessage() : ""));
            } finally {
                if (liveSocket == socket) liveSocket = null;
                try { if (socket != null) socket.close(); } catch (Throwable ignored) { }
            }
            if (!alive(gen)) return;
            try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
        }
    }

    private static String trim(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    /** Sends a command and reads until the ELM327 '>' prompt or timeout. */
    private static String ask(InputStream in, OutputStream out, String cmd, int timeoutMs) throws Exception {
        out.write((cmd + "\r").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.flush();
        StringBuilder sb = new StringBuilder();
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (in.available() > 0) {
                int b = in.read();
                if (b < 0) break;
                if (b == '>') break;
                sb.append((char) b);
            } else {
                Thread.sleep(20);
            }
        }
        return sb.toString();
    }

    static int parse(String reply) {
        if (reply == null) return -1;
        String hex = reply.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(java.util.Locale.ROOT);
        int at = hex.indexOf("410C");
        if (at < 0 || hex.length() < at + 8) return -1;
        try {
            int a = Integer.parseInt(hex.substring(at + 4, at + 6), 16);
            int b = Integer.parseInt(hex.substring(at + 6, at + 8), 16);
            return (256 * a + b) / 4;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
