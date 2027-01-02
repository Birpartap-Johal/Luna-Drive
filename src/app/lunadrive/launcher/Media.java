package app.lunadrive.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.List;

/** Follows whichever app is playing, and controls that app. */
final class Media {
    private final Context c;
    private final Runnable onChange;
    private final List<MediaController> watched = new ArrayList<>();
    private MediaSession.Token newest;
    private boolean listening;
    /** False until notification access is allowed; the buttons then work as plain media keys. */
    boolean allowed;

    private static Context appCtx;
    Media(Context c, Runnable onChange) { this.c = c; this.onChange = onChange; appCtx = c.getApplicationContext(); }

    private final MediaSessionManager.OnActiveSessionsChangedListener changed = this::watch;

    void start() {
        MediaSessionManager m = c.getSystemService(MediaSessionManager.class);
        ComponentName me = new ComponentName(c, MediaAccess.class);
        try {
            if (!listening) m.addOnActiveSessionsChangedListener(changed, me);
            listening = allowed = true;
            watch(m.getActiveSessions(me));
        } catch (SecurityException e) {
            allowed = false;
            onChange.run();
        }
    }

    void stop() {
        pressSeq++; cancelSeek(); // release in-flight scan before dropping callbacks
        main.removeCallbacksAndMessages(null);
        if (listening) c.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(changed);
        listening = false;
        watch(null);
    }

    private void watch(List<MediaController> now) {
        for (MediaController m : watched) m.unregisterCallback(callback(m));
        watched.clear();
        callbacks.clear();
        if (now != null) {
            for (MediaController m : now) {
                if (m.getPackageName().equals("com.android.server.telecom")) continue; // Headset button, not music.
                watched.add(m);
                m.registerCallback(callback(m));
            }
        }
        onChange.run();
    }

    private final java.util.Map<MediaController, MediaController.Callback> callbacks = new java.util.HashMap<>();
    private final java.util.Map<MediaSession.Token, Long> metaAt = new java.util.HashMap<>();
    private final java.util.Map<MediaSession.Token, String> fingerprints = new java.util.HashMap<>();
    private final java.util.Map<MediaSession.Token, Long> lastPositions = new java.util.HashMap<>();

    /** Poll-based track-change detection (see Logic.trackChanged):
        called from current() on every refresh, so a song change
        with no metadata callback still refreshes within a second
        and the changed session wins over any stale one. */
    private void pollTrackChange(MediaController m, boolean musicActive) {
        MediaMetadata d = m.getMetadata();
        if (d == null) return;
        String fp = str(d.getText(MediaMetadata.METADATA_KEY_TITLE)) + "|"
                + str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)) + "|"
                + str(d.getText(MediaMetadata.METADATA_KEY_ARTIST)) + "|"
                + d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        MediaSession.Token tok = m.getSessionToken();
        String old = fingerprints.put(tok, fp);
        PlaybackState ps = m.getPlaybackState();
        long pos = ps == null ? -1 : ps.getPosition();
        Long oldPos = lastPositions.put(tok, pos);
        boolean changed = Logic.trackChanged(old, fp)
                || (oldPos != null && Logic.positionReset(oldPos, pos));
        if (changed && (musicActive || playing(m))) {
            metaAt.put(tok, android.os.SystemClock.elapsedRealtime());
            newest = tok;
            if (tok.equals(artToken)) { artToken = null; artFingerprint = null; cachedArt = null; }
            if (tok.equals(cleanToken)) { cleanToken = null; cleanTitle = null; cleanArtist = null; cleanDur = -1; } // old name must not stick
            Diag.log("Media track-change poll pkg=" + m.getPackageName() + " title=" + clip(title(m)));
            onChange.run();
        }
    }

    private MediaController.Callback callback(MediaController m) {
        MediaController.Callback k = callbacks.get(m);
        if (k == null) {
            k = new MediaController.Callback() {
                private boolean was = playing(m);
                @Override public void onPlaybackStateChanged(PlaybackState s) {
                    pollTrackChange(m, true); // position/duration jump = re-read metadata
                    boolean is = playing(m);
                    if (is && !was) newest = m.getSessionToken();
                    was = is;
                    onChange.run();
                }
                @Override public void onMetadataChanged(MediaMetadata d) {
                    metaAt.put(m.getSessionToken(), android.os.SystemClock.elapsedRealtime());
                    newest = m.getSessionToken(); // track change: this session is freshest, reject stale
                    // Garbled vendor fields (Johal photo v1.3.3):
                    // log the raw fields once per change so the
                    // next diagnostics photo shows which field lied.
                    if (d != null) {
                        String rawArtist = str(d.getText(MediaMetadata.METADATA_KEY_ARTIST));
                        String rawTitle = str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
                        boolean badArtist = rawArtist != null && Logic.cleanArtist(rawArtist) == null;
                        boolean badTitle = rawTitle != null && (rawTitle.matches(".*\\][a-z].*")
                                || Logic.isJunkIdTitle(rawTitle.trim())
                                || Logic.isJunkIdTitle(String.valueOf(d.getText(MediaMetadata.METADATA_KEY_TITLE)).trim()));
                        if (badArtist || badTitle) Diag.log("Media raw pkg=" + m.getPackageName()
                                + " display=" + clip(rawTitle)
                                + " title=" + clip(str(d.getText(MediaMetadata.METADATA_KEY_TITLE)))
                                + " subtitle=" + clip(str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)))
                                + " artist=" + clip(rawArtist)
                                + " albumArtist=" + clip(str(d.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))));
                    }
                    onChange.run();
                }
            };
            callbacks.put(m, k);
        }
        return k;
    }

    static boolean playing(MediaController m) {
        PlaybackState s = m == null ? null : m.getPlaybackState();
        return s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
    }

    /** Icon truth (v1.5.1): explicit playing/paused states win;
        Bluetooth sessions often report NONE/null while music is
        audibly playing, which left the button a triangle forever.
        Unknown state falls back to whether music is active. */
    // Position-advancing detector: vendor BT sessions can report
    // PAUSED forever while the song audibly plays (Johal v1.5.2:
    // bars only moved in "play mode", button showed paused).
    private static long lastPosSample = -1, lastPosAt;
    private static boolean posAdvancing;
    static boolean positionAdvancing(MediaController m) {
        if (m == null) return false;
        long now = android.os.SystemClock.elapsedRealtime();
        long pos = position(m);
        if (lastPosSample >= 0 && now - lastPosAt >= 450) {
            long d = pos - lastPosSample;
            posAdvancing = d > 200 && d < (now - lastPosAt) * 2 + 1500;
            lastPosSample = pos; lastPosAt = now;
        } else if (lastPosSample < 0) { lastPosSample = pos; lastPosAt = now; }
        return posAdvancing;
    }
    static boolean playingNow(Context c, MediaController m) {
        AudioManager am = c.getSystemService(AudioManager.class);
        boolean active = am != null && am.isMusicActive();
        return Logic.playbackTruth(playing(m), active, positionAdvancing(m));
    }

    /** The phone in Android Auto was the last one playing. */
    private boolean phoneLast;

    /** The newest app playing; else the one used last, even if paused; else a connected phone; else null. */
    MediaController current() {
        MediaController first = null, paused = null, phone = null;
        String last = lastApp();
        long firstMeta = -1;
        boolean musicActive = c.getSystemService(AudioManager.class).isMusicActive();
        for (MediaController m : watched) {
            pollTrackChange(m, musicActive);
            if (playing(m) || (musicActive && ((title(m) != null && metaAt.containsKey(m.getSessionToken()))
                    || (m.getPackageName().equals(last) && m.getPackageName().contains("bt"))))) {
                // Newest wins outright only while actually playing:
                // a stale paused session must not beat the session
                // really playing (mixed/wrong song name, 31 Dec).
                if (playing(m) && m.getSessionToken().equals(newest)) return remember(m);
                // Several sessions can claim playing (stale vendor
                // session + real Bluetooth one): prefer a real
                // song title, then freshest metadata — otherwise
                // the name shown is the wrong/stale one.
                long at = metaAt.containsKey(m.getSessionToken())
                        ? metaAt.get(m.getSessionToken()) : 0;
                if (first == null
                        || (title(first) == null && title(m) != null)
                        || (title(m) != null && at > firstMeta)) {
                    first = m; firstMeta = at;
                }
            } else if (m.getPackageName().equals(Auto.APP)) {
                if (Auto.live || phoneLast) phone = m; // It also has a player while it waits for a phone.
            } else if (paused == null && m.getPackageName().equals(last) && title(m) != null) {
                paused = m;
            }
        }
        return first != null ? remember(first) : phone != null && (phoneLast || paused == null) ? phone : paused;
    }

    /** The phone only until Luna Drive closes: without it, Open Headunit has nothing to play. */
    private MediaController remember(MediaController m) {
        phoneLast = m.getPackageName().equals(Auto.APP);
        if (!phoneLast && !m.getPackageName().equals(lastApp())) Store.prefs(c).edit().putString("player", m.getPackageName()).apply();
        return m;
    }

    String lastApp() { return Store.prefs(c).getString("player", ""); }

    static String title(MediaController m) {
        MediaMetadata d = m.getMetadata();
        return d == null ? null : titleOf(d);
    }
    private static String titleOf(MediaMetadata d) {
        // Title fields only: subtitle/artist are never spliced in.
        return Logic.songTitle(
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)),
                str(d.getText(MediaMetadata.METADATA_KEY_TITLE)), null, null);
    }
    // Last clean title, same session AND same artist/duration:
    // vendor fields flicker to a junk ID mid-track, but a new
    // track on the same session must never inherit the old name.
    private static MediaSession.Token cleanToken;
    private static String cleanTitle, cleanArtist;
    private static long cleanDur = -1;

    /** One atomic metadata snapshot of ONE session (Johal 31 Dec:
        merged "Turn Mlsone you love is gone"). Title, artist,
        duration and art all come from a single getMetadata()
        call on the single chosen controller, so a track change
        mid-refresh can never mix the old song's fields with the
        new song's. Callers must use this, not separate reads. */
    static final class Meta {
        String title, artist;
        long duration;
        android.graphics.Bitmap art;
    }
    static Meta meta(Context ctx, MediaController m) { return meta(ctx, m, true); }
    static Meta meta(Context ctx, MediaController m, boolean wantArt) {
        Meta out = new Meta();
        if (m == null) return out;
        MediaMetadata d = m.getMetadata(); // the one and only read
        if (d == null) return out;
        String rawTitle = str(d.getText(MediaMetadata.METADATA_KEY_TITLE));
        String rawDisplay = str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        out.title = titleOf(d);
        // Artist fields only, same metadata object.
        out.artist = Logic.songArtist(out.title,
                str(d.getText(MediaMetadata.METADATA_KEY_ARTIST)),
                str(d.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)),
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)));
        long rawDur = d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        PlaybackState ps = m.getPlaybackState();
        long pos = ps == null ? 0 : Math.max(0, ps.getPosition());
        out.duration = Logic.credibleDuration(rawDur, pos);
        if (rawDur > 0 && out.duration == 0 && rawDur != lastBogusDur) {
            lastBogusDur = rawDur;
            Diag.log("Media bogus duration " + rawDur + "ms pos=" + pos
                    + " pkg=" + m.getPackageName() + " title=" + clip(out.title));
        }
        if (wantArt) out.art = artOf(ctx, m, d); // home widget skips art decode
        // Merged-field evidence: title fields disagreeing is the
        // overlap signature; log raw once per distinct pair.
        String pair = rawTitle + "|" + rawDisplay;
        if (rawTitle != null && rawDisplay != null && !rawTitle.equals(rawDisplay)
                && !pair.equals(lastTitlePair)) {
            lastTitlePair = pair;
            Diag.log("Media title fields differ pkg=" + m.getPackageName()
                    + " title=" + clip(rawTitle) + " display=" + clip(rawDisplay)
                    + " chose=" + clip(out.title));
        }
        if (out.title != null) {
            cleanToken = m.getSessionToken(); cleanTitle = out.title;
            cleanArtist = out.artist; cleanDur = rawDur;
        } else if (cleanTitle != null && m.getSessionToken().equals(cleanToken)
                && (out.artist == null || out.artist.equals(cleanArtist))
                && (rawDur <= 0 || cleanDur <= 0 || rawDur == cleanDur)) {
            out.title = cleanTitle; // junk flicker, same track only
        } else {
            String pkg = m.getPackageName();
            if (pkg.contains("bt") || pkg.contains("bluetooth")) out.title = "Bluetooth Music";
        }
        return out;
    }
    private static String lastTitlePair;
    static String displayTitle(MediaController m) { return meta(null, m).title; }
    static String artist(MediaController m) { return meta(null, m).artist; }
    private static String str(CharSequence t) { return t == null ? null : t.toString(); }
    private static String clip(String s) {
        return s == null ? "null" : s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    static boolean can(MediaController m, long action) { return m != null && m.getPlaybackState() != null && (m.getPlaybackState().getActions() & action) != 0; }

    /** Album art if the session sends any (Bluetooth often does not). */
    static android.graphics.Bitmap art(MediaController m) { return art(null, m); }
    static android.graphics.Bitmap art(Context ctx, MediaController m) {
        return m == null ? null : meta(ctx, m).art;
    }
    private static MediaSession.Token artToken;
    private static String artFingerprint;
    private static android.graphics.Bitmap cachedArt;
    private static android.graphics.Bitmap artOf(Context ctx, MediaController m, MediaMetadata d) {
        if (d == null) return null;
        String artUri = d.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        String altUri = d.getString(MediaMetadata.METADATA_KEY_ART_URI);
        String fp = titleOf(d) + "|" + d.getString(MediaMetadata.METADATA_KEY_ARTIST) + "|" +
                d.getLong(MediaMetadata.METADATA_KEY_DURATION) + "|" + artUri + "|" + altUri;
        boolean same = m.getSessionToken().equals(artToken) && fp.equals(artFingerprint);
        // Avoid repeatedly decoding URI art or re-rendering static layers.
        if (same && cachedArt != null && !cachedArt.isRecycled()) return cachedArt;
        android.graphics.Bitmap b = d.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = d.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b != null && (b.getWidth() < 32 || b.getHeight() < 32)) b = null;
        if (b == null && ctx != null && !same) {
            for (String uri : new String[]{artUri, altUri}) {
                if (uri == null || uri.isEmpty()) continue;
                try {
                    android.net.Uri u = android.net.Uri.parse(uri);
                    if (!"content".equals(u.getScheme()) && !"android.resource".equals(u.getScheme()) && !"file".equals(u.getScheme())) continue;
                    android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
                    opts.inJustDecodeBounds = true;
                    try (java.io.InputStream in = ctx.getContentResolver().openInputStream(u)) {
                        if (in != null) android.graphics.BitmapFactory.decodeStream(in,null,opts);
                    }
                    if(opts.outWidth < 32 || opts.outHeight < 32) continue;
                    opts.inJustDecodeBounds = false; opts.inSampleSize = Math.max(1, Math.max(opts.outWidth,opts.outHeight)/720);
                    try (java.io.InputStream in = ctx.getContentResolver().openInputStream(u)) {
                        if (in != null) b = android.graphics.BitmapFactory.decodeStream(in,null,opts);
                    }
                } catch (Exception ignored) {}
                if (b != null) break;
            }
        }
        if (b != null && Math.max(b.getWidth(),b.getHeight()) > 960) {
            float f=960f/Math.max(b.getWidth(),b.getHeight());
            b=android.graphics.Bitmap.createScaledBitmap(b,Math.max(1,(int)(b.getWidth()*f)),Math.max(1,(int)(b.getHeight()*f)),true);
        }
        artToken=m.getSessionToken(); artFingerprint=fp; cachedArt=b;
        return b;
    }

    private static long lastBogusDur = -1;
    static long duration(MediaController m) { return m == null ? 0 : meta(null, m).duration; }

    /** Vendor raw position in ms (seconds-reporting stacks
        normalized), extrapolated by playback speed when the
        vendor gives one. This is evidence, not display: it can
        sit frozen for a whole track on stale-PAUSED Bluetooth
        sessions while the song audibly plays. */
    static long rawPosition(MediaController m) {
        PlaybackState s = m == null ? null : m.getPlaybackState();
        if (s == null || s.getPosition() < 0) return 0;
        MediaMetadata d = m.getMetadata();
        long rawDur = d == null ? 0 : d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos = Logic.normalizePosition(s.getPosition(), rawDur);
        if (s.getPlaybackSpeed() > 0 && s.getLastPositionUpdateTime() > 0) {
            long elapsed = android.os.SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime();
            if (elapsed > 0 && elapsed < 3600000) pos += (long) (elapsed * s.getPlaybackSpeed());
        }
        long dur = duration(m);
        return dur > 0 ? Math.min(pos, dur) : Math.max(0, pos);
    }

    // Display anchor (Johal 31 Dec: timeline looped inside one
    // second, wrong timing). The vendor raw position froze
    // while state said PAUSED, snapshot extrapolation added
    // ~1s, next snapshot reset to the frozen value. Now: a
    // changed vendor value re-anchors; a frozen one lets our
    // own clock run while music is audibly playing.
    private static MediaSession.Token anchorToken;
    private static long anchorPos = -1, anchorAt, anchorLastRaw = -1;
    private static boolean anchorWasPlaying;
    private static long anchorHoldUntil, anchorTarget = -1; // seek in flight: vendor ticks must not snap display back
    static synchronized long position(MediaController m) {
        if (m == null) return 0;
        long now = android.os.SystemClock.elapsedRealtime();
        long raw = rawPosition(m);
        PlaybackState s = m.getPlaybackState();
        boolean audible = playing(m) || (s != null && s.getPlaybackSpeed() > 0)
                || (appCtx != null && appCtx.getSystemService(AudioManager.class).isMusicActive());
        MediaSession.Token tok = m.getSessionToken();
        boolean same = tok != null && tok.equals(anchorToken) && anchorPos >= 0;
        boolean vendorChanged = !same || raw != anchorLastRaw;
        // Seek anchor hold (Johal video 31 Dec: drag snapped back):
        // while seek routes run, the vendor position keeps ticking
        // from the OLD place; that tick used to re-anchor the
        // display straight back before any route could land.
        // Hold the optimistic target until raw evidence lands near
        // it (then vendor truth resumes) or verify gives up.
        if (same && now < anchorHoldUntil) {
            if (vendorChanged && anchorTarget >= 0 && Math.abs(raw - anchorTarget) < 4000) {
                anchorHoldUntil = 0; anchorTarget = -1;
                anchorPos = raw; anchorAt = now;
            } else {
                vendorChanged = false; // ignore old-place ticks
            }
        }
        if (!same) { anchorToken = tok; anchorPos = raw; anchorAt = now; anchorHoldUntil = 0; anchorTarget = -1; }
        else if (vendorChanged) { anchorPos = raw; anchorAt = now; }
        else if (audible && !anchorWasPlaying) {
            // Resume after pause: displayed position froze at
            // anchorPos; restart our clock from now, no jump.
            anchorAt = now;
        }
        long pos = Logic.anchoredPosition(anchorPos, anchorAt, raw,
                vendorChanged, audible, now, duration(m));
        if (!audible) { anchorPos = pos; anchorAt = now; } // freeze display while paused
        anchorLastRaw = raw;
        anchorWasPlaying = audible;
        return pos;
    }
    /** Optimistic seek anchor: timeline jumps to the target at
        once; if the vendor later reports a changed raw value
        elsewhere (seek ignored), position() snaps back to
        vendor truth. Verify uses raw evidence, never this. */
    static synchronized void noteSeek(MediaController m, long targetMs) {
        if (m == null) return;
        anchorToken = m.getSessionToken();
        anchorPos = Math.max(0, targetMs);
        anchorAt = android.os.SystemClock.elapsedRealtime();
        anchorLastRaw = rawPosition(m);
        anchorWasPlaying = true;
        anchorTarget = anchorPos;
        anchorHoldUntil = anchorAt + 20000; // routes + holds worst case; verify clears on resolve
    }
    static synchronized void clearAnchor() { anchorPos = -1; anchorLastRaw = -1; anchorToken = null; anchorHoldUntil = 0; anchorTarget = -1; }

    /** Seek working, not removed (Johal 31 Dec, still failing
        v1.6.1): routes in sequence, verifying position moved
        toward target before trying the next, correction passes
        for scan overshoot/undershoot, no toast ever:
        1 transport seekTo (AVRCP absolute, advertised or not)
        2 transport fastForward/rewind scan, stopped at hold end
        3 session-button + A2DP FF/REW hold with repeat events
          (a single DOWN is ignored by some AVRCP stacks)
        4 system media-key FF/REW hold with repeats
        Diag records which route landed. */
    private int seekSeq;
    private Runnable activeSeekRelease;
    private boolean seekingNow;
    private void cancelSeek() {
        seekSeq++;
        if (activeSeekRelease != null) { Runnable r=activeSeekRelease; activeSeekRelease=null; r.run(); }
        if (seekingNow) clearAnchor();
        seekingNow=false;
    }
    void seekTo(MediaController m, long targetMs) {
        if (m == null) return;
        cancelSeek();
        int seq=seekSeq;
        long dur=duration(m);
        if(dur<=0) return;
        targetMs=Math.max(0,Math.min(dur,targetMs));
        final long target=targetMs, before=rawPosition(m);
        final String track=title(m);
        Diag.log("seek target="+target+" before="+before+" dur="+dur+" pkg="+m.getPackageName());
        try { m.getTransportControls().seekTo(target); } catch (Throwable ignored) {}
        seekingNow=true; noteSeek(m,target);
        main.postDelayed(() -> seekVerify(m,target,before,track,0,seq),1200);
    }
    private boolean sameSeek(MediaController m,String track,int seq) {
        if(seq != seekSeq) return false;
        MediaController active=current();
        if(active==null || !m.getSessionToken().equals(active.getSessionToken()) ||
                (track!=null && title(m)!=null && !track.equals(title(m)))) { cancelSeek(); return false; }
        return true;
    }
    private void seekVerify(MediaController m,long target,long before,String track,int route,int seq) {
        if(!sameSeek(m,track,seq)) return;
        long now=rawPosition(m);
        boolean landed=Math.abs(now-target)<4000;
        Diag.log("seek route"+route+" rawPos="+now+" target="+target+" landed="+landed);
        if(landed) { seekingNow=false; clearAnchor(); onChange.run(); return; }
        if(route>=4) { seekingNow=false; clearAnchor(); onChange.run(); return; }
        MediaMetadata md=m.getMetadata();
        long rawDur=md==null?0:md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if(route==0 && rawDur>=30 && rawDur<=7200 && m.getPackageName().contains("bt")) {
            try { m.getTransportControls().seekTo(target/1000); } catch(Throwable ignored) {}
            main.postDelayed(() -> seekVerify(m,target,before,track,1,seq),1200); return;
        }
        int next=route==0?2:route+1;
        long delta=target-now;
        int key=delta>=0?KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:KeyEvent.KEYCODE_MEDIA_REWIND;
        long hold=Logic.seekHoldMs(delta);
        // Separate session, vendor, and system routes; never broadcast simultaneous holds.
        int channel=next-2;
        holdKey(m,key,hold,channel,seq,track,() ->
                main.postDelayed(() -> seekVerify(m,target,before,track,next,seq),800));
    }
    private void holdKey(MediaController m,int key,long hold,int channel,int seq,String track,Runnable after) {
        long t0=android.os.SystemClock.uptimeMillis();
        java.util.function.BiConsumer<Integer,Integer> send=(action,repeat)->{
            try {
                KeyEvent e=new KeyEvent(t0,android.os.SystemClock.uptimeMillis(),action,key,repeat);
                if(channel==0) m.dispatchMediaButtonEvent(e);
                else if(channel==1 && m.getPackageName().contains("bt")) TwBt.get(c).a2dpKeyDown(key,action==KeyEvent.ACTION_DOWN);
                else c.getSystemService(AudioManager.class).dispatchMediaKeyEvent(e);
            } catch(Throwable ignored) {}
        };
        send.accept(KeyEvent.ACTION_DOWN,0);
        Runnable release=()->send.accept(KeyEvent.ACTION_UP,0);
        activeSeekRelease=release;
        for(int i=1;i<hold/500;i++) {
            final int r=i; main.postDelayed(()->{if(sameSeek(m,track,seq)) send.accept(KeyEvent.ACTION_DOWN,r);},i*500L);
        }
        main.postDelayed(()->{
            if(activeSeekRelease==release) { activeSeekRelease=null; release.run(); }
            if(seq==seekSeq) after.run();
        },hold);
    }

    // ---- v2: aggressive control for Bluetooth / vendor head-unit sessions ----
    // Johal's display shows the iPhone song ("LOA / Paused in Bluetooth") with prev/next
    // dimmed (no skip actions advertised) and play doing nothing. v1 only sent a
    // media-button event to com.android.bluetooth; the session is probably a vendor
    // Bluetooth app, or that route is ignored. So now every press tries routes in
    // sequence, checking after each whether anything actually changed, and stops at
    // the first route that works — so play/pause cannot toggle twice and next cannot
    // skip twice unless state reporting lags over a second.
    private final Handler main = new Handler(Looper.getMainLooper());
    private int pressSeq;

    private static final class Snap {
        int state = -1; String title, artist; long pos = -1, actions; boolean musicActive;
    }

    private Snap snap(MediaController m) {
        Snap s = new Snap();
        PlaybackState ps = m.getPlaybackState();
        if (ps != null) { s.state = ps.getState(); s.pos = ps.getPosition(); s.actions = ps.getActions(); }
        AudioManager am = c.getSystemService(AudioManager.class);
        s.musicActive = am != null && am.isMusicActive();
        MediaMetadata d = m.getMetadata();
        if (d != null) {
            CharSequence t = d.getText(MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = d.getText(MediaMetadata.METADATA_KEY_ARTIST);
            s.title = t == null ? null : t.toString();
            s.artist = a == null ? null : a.toString();
        }
        return s;
    }

    private static boolean changed(Snap before, Snap after, int key, long elapsedMs) {
        if (before.musicActive != after.musicActive) return true; // pause/play landed even if vendor state stale
        if (before.state != after.state) return true;
        if (!java.util.Objects.equals(before.title, after.title)) return true;
        if (!java.util.Objects.equals(before.artist, after.artist)) return true;
        if ((key == KeyEvent.KEYCODE_MEDIA_NEXT || key == KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                && before.pos >= 0 && after.pos >= 0) {
            long delta = after.pos - before.pos;
            // Normal playback advances position by about the elapsed time;
            // that alone must NOT count as the route working, or a failed
            // route looks successful at the 5 s check and fallbacks never run.
            // Worked = position reset near the start (previous/next landed),
            // jumped backwards, or leapt far beyond plain playback.
            if (after.pos < 4000 && before.pos > 8000) return true;
            if (delta < -4000) return true;
            if (delta > elapsedMs + 4000) return true;
        }
        return false;
    }

    private void systemKey(int key) {
        AudioManager a = c.getSystemService(AudioManager.class);
        a.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        a.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    }

    private void sessionButton(MediaController m, int key) {
        m.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        m.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    }

    private void transport(MediaController m, int key, boolean wasPlaying) {
        MediaController.TransportControls t = m.getTransportControls();
        if (key == KeyEvent.KEYCODE_MEDIA_NEXT) t.skipToNext();
        else if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) t.skipToPrevious();
        else if (wasPlaying) t.pause(); else t.play();
    }

    /** Tries each route in turn, stopping when the song actually responds,
        so play/pause never toggles twice and next never skips twice.
        v8: Johal still got double-skip on v7. Diagnostics showed different
        routes "winning" on different presses (transport once, session button
        after 4620ms another time) — several sequential commands were landing
        late on the iPhone, so one press acted twice. For Topway (com.tw.bt)
        we now send ONE route only per press: session button first (proven in
        the latest diagnostics), then wait a generous 2.5s for any
        state/title change. Only if absolutely nothing changed in that window
        do we try transport as a single fallback (another 2.5s wait), then
        TWUtil as last resort. A2DP sink and system key are dropped for
        Topway: they never won and only added late-landing duplicates.
        A second press during the window is allowed (he may press next twice
        on purpose): it supersedes the first press's pending fallback via
        pressSeq, and itself sends exactly one command. */
    private static final String[] TOPWAY_ROUTES = {"session button", "transport", "TWUtil module"};
    private static final String[] ROUTES = {"system key", "session button", "transport"};
    private static final long TOPWAY_WAIT_MS = 2500;

    private void routes(MediaController m, int key, int explicit, boolean wasPlaying,
                        Snap before, int seq, int route, boolean topway, long startedAt) {
        if (seq != pressSeq) return;
        String[] names = topway ? TOPWAY_ROUTES : ROUTES;
        if (route > 0 && changed(before, snap(m), key, android.os.SystemClock.uptimeMillis() - startedAt)) {
            Diag.log("press#" + seq + " route " + names[route - 1] + " WORKED (state/title changed) after "
                    + (android.os.SystemClock.uptimeMillis() - startedAt) + "ms, no more routes sent");
            onChange.run();
            return;
        }
        if (route >= names.length) {
            Diag.log("press#" + seq + " no route worked for " + m.getPackageName()
                    + " after " + (android.os.SystemClock.uptimeMillis() - startedAt) + "ms");
            onChange.run();
            return;
        }
        if (route > 0) {
            Diag.log("press#" + seq + " route " + names[route - 1] + " no change after "
                    + (android.os.SystemClock.uptimeMillis() - startedAt) + "ms, trying " + names[route]);
        }
        // TWUtil cmd 0 is a blind play/pause TOGGLE: as a late
        // fallback it re-played music Johal had just paused
        // (v1.5.4). Never use it for play/pause; explicit routes only.
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && "TWUtil module".equals(names[route])) {
            Diag.log("press#" + seq + " TWUtil toggle skipped for play/pause (pause stays paused)");
            onChange.run(); return;
        }
        boolean sent;
        switch (names[route]) {
            case "TWUtil module": sent = TwBt.get(c).press(explicit); break; // explicit PLAY/PAUSE, never toggle (v1.5.5 auto-play bug)         // Topway module (com.tw.bt)
            case "A2DP sink": sent = TwBt.get(c).a2dpKey(explicit); break;      // A2DP sink media key
            case "system key": systemKey(explicit); sent = true; break;
            // Explicit PLAY/PAUSE (not toggle) for the session button too;
            // identical to key for next/previous, which is what was proven.
            case "session button": sessionButton(m, explicit); sent = true; break;
            default: transport(m, key, wasPlaying); sent = true; break;
        }
        Diag.log("press#" + seq + " route " + names[route] + (sent ? " sent (single command)" : " not sent"));
        if (!sent) { routes(m, key, explicit, wasPlaying, before, seq, route + 1, topway, startedAt); return; }
        // Topway: generous 2.5s window before any fallback, so a slow-but-
        // successful command is never duplicated by the next route.
        long wait = topway ? TOPWAY_WAIT_MS : 1200;
        main.postDelayed(() -> routes(m, key, explicit, wasPlaying, before, seq, route + 1, topway, startedAt), wait);
    }

    /** Returns false if there was nothing to control, so the caller can open an app instead. */
    boolean press(int key) {
        cancelSeek();
        Diag.init(c);
        MediaController m = allowed ? current() : null;
        if (m == null) {
            Diag.log("press key=" + key + " no session (allowed=" + allowed + ")");
            boolean active = c.getSystemService(AudioManager.class).isMusicActive();
            int explicit = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    ? (active ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY) : key;
            boolean sent = TwBt.get(c).press(explicit);
            if (!sent) { systemKey(explicit); sent = true; }
            return active || sent; // a command went out: don't also open the player
        }
        boolean wasPlaying = playingNow(c, m);
        // Explicit play/pause beats toggle for AVRCP to an iPhone; toggle is a later route.
        int explicit = key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                ? (wasPlaying ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY) : key;
        boolean topway = "com.tw.bt".equals(m.getPackageName());
        Snap before = snap(m);
        Diag.log("press key=" + key + " pkg=" + m.getPackageName() + " state=" + before.state
                + " actions=" + before.actions + " title=" + before.title);
        routes(m, key, explicit, wasPlaying, before, ++pressSeq, 0, topway, android.os.SystemClock.uptimeMillis());
        return true;
    }
}
