package app.lunadrive.launcher;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import java.io.InputStream;

/** Per-animation, preloaded PCM. Exactly one 900ms cycle, no compressed
    decoder/seek/loop gap. Never shares a player with another greeting. */
final class LogoShineAudio {
    static final int RATE = 44100, FRAMES = 39690, BYTES = FRAMES * 4;
    private AudioTrack track;
    private boolean closed, playing;
    private long starts;
    LogoShineAudio(Context context) {
        Context app = context.getApplicationContext();
        new Thread(() -> prepare(app), "logo-pcm-prepare").start();
    }
    private void prepare(Context c) {
        AudioTrack p = null;
        try {
            byte[] pcm = new byte[BYTES];
            try (InputStream in = c.getResources().openRawResource(R.raw.s_logo_shine)) {
                int off = 0;
                while (off < pcm.length) {
                    int n = in.read(pcm, off, pcm.length - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != pcm.length || in.read() != -1) throw new IllegalStateException("wrong shine PCM size");
            }
            p = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(BYTES).build();
            if (p.write(pcm, 0, pcm.length) != pcm.length ||
                    p.setLoopPoints(0, FRAMES, 11) != AudioTrack.SUCCESS)
                throw new IllegalStateException("shine loop not initialized");
            synchronized (this) {
                if (!closed) { track = p; p = null; }
            }
        } catch (Throwable e) { Diag.log("Logo shine prepare unavailable: " + e); }
        finally { if (p != null) try { p.release(); } catch (RuntimeException ignored) {} }
    }
    synchronized boolean ready() { return track != null; }
    /** Called only while a visible shine is active. A late preparation
        or resume starts at the current visual phase, never at zero. */
    synchronized void advance(long phaseMs) {
        if (closed || track == null || playing) return;
        try {
            int offset = Logic.logoAudioFrame(phaseMs, RATE);
            if (track.setPlaybackHeadPosition(offset) != AudioTrack.SUCCESS)
                throw new IllegalStateException("shine phase seek");
            track.setVolume(1f); // approved asset already has its final low gain
            track.play(); playing = true; starts++;
            Diag.log("Logo shine start phase=" + phaseMs + "ms count=" + starts);
        } catch (RuntimeException e) { Diag.log("Logo shine start failed: " + e); close(); }
    }
    synchronized void pause() {
        if (!playing || track == null) return;
        try { track.pause(); } catch (RuntimeException ignored) {}
        playing = false;
    }
    synchronized void close() {
        if (closed) return;
        closed = true; playing = false;
        AudioTrack p = track; track = null;
        if (p != null) {
            try { p.setVolume(0f); p.pause(); } catch (RuntimeException ignored) {}
            // Release native resources off the render thread.
            new Thread(() -> { try { p.release(); } catch (RuntimeException ignored) {} },
                    "logo-pcm-release").start();
        }
    }
}
