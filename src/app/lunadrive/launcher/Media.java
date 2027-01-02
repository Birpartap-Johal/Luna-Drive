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
    

    private static final class Track {
        String titleField,displayField,choice,stale,callbackBaseFp;
        long pos=-1,dur=-1,blockedAt,notificationAt,callbackAt;
        boolean initialized,resetConfirmed;
        MediaMetadata callbackData;
    }
    private static final java.util.LinkedHashMap<MediaSession.Token,Track> tracks=new java.util.LinkedHashMap<>();
    private static Track track(MediaController m) {
        Track t=tracks.get(m.getSessionToken());
        if(t==null) { t=new Track(); tracks.put(m.getSessionToken(),t);
            while(tracks.size()>12) tracks.remove(tracks.keySet().iterator().next()); }
        return t;
    }
    private static boolean topway(MediaController m) { return m!=null && "com.tw.bt".equals(m.getPackageName()); }
    private static TwBt.Clock vendorClock(MediaController m) { return topway(m)?TwBt.recentClock():null; }
    private static MediaMetadata metadata(MediaController m) {
        if(m==null) return null;
        Track t=track(m);
        MediaMetadata d=m.getMetadata();
        // A callback is genuine new data even if getMetadata() lags behind it.
        if(t.callbackData!=null && (d==null || java.util.Objects.equals(fingerprint(d),t.callbackBaseFp))) return t.callbackData;
        return d;
    }
    private static long reportedPosition(MediaController m,MediaMetadata d) {
        TwBt.Clock tw=vendorClock(m);
        if(tw!=null) return tw.pos;
        PlaybackState ps=m.getPlaybackState();
        if(ps==null || ps.getPosition()<0) return -1;
        long dur=d==null?0:d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long p=Logic.normalizePosition(ps.getPosition(),dur);
        long limit=Logic.credibleDuration(dur,Math.max(0,ps.getPosition()));
        return limit>0 && p>limit+1500?-1:p;
    }
    private static long reportedDuration(MediaController m,MediaMetadata d) {
        TwBt.Clock tw=vendorClock(m);
        if (tw!=null) return tw.dur;
        PlaybackState ps=m.getPlaybackState();
        long raw=d==null?0:d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        // Duration is independent of a stale or extrapolated position.
        return Logic.credibleDuration(raw,0);
    }
    private static void blockOld(Track t,long now,boolean confirmed) {
        if(t.choice!=null && t.stale==null) { t.stale=t.choice; t.blockedAt=now; t.resetConfirmed=confirmed; }
        if(confirmed && t.stale!=null) t.resetConfirmed=true;
    }
    private static String fingerprint(MediaMetadata d) {
        if(d==null) return null;
        return str(d.getText(MediaMetadata.METADATA_KEY_TITLE))+"|"+
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))+"|"+
                str(d.getText(MediaMetadata.METADATA_KEY_MEDIA_ID))+"|"+
                d.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }
    /** Poll both title fields and trusted position independently; never carry a
        previous title over a detected track boundary. */
    private void pollTrackChange(MediaController m,boolean musicActive) {
        MediaMetadata d=metadata(m);
        Track t=track(m);
        long now=android.os.SystemClock.elapsedRealtime(), pos=reportedPosition(m,d),dur=reportedDuration(m,d);
        String raw=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_TITLE));
        String display=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        String candidate=t.initialized?Logic.freshTitle(t.titleField,t.displayField,t.choice,raw,display):Logic.songTitle(display,raw,null,null);
        String fp=fingerprint(d);
        String previousFp=fingerprints.put(m.getSessionToken(),fp);
        boolean reset=t.pos>=0 && pos>=0 && !seekingNow && (Logic.positionReset(t.pos,pos) || (t.stale!=null && pos<5000 && t.pos-pos>2500));
        boolean durationChanged=t.dur>0 && dur>0 && Math.abs(t.dur-dur)>2500;
        if((reset || durationChanged) && t.initialized && topway(m)) {
            if(java.util.Objects.equals(candidate,t.choice)) blockOld(t,now,true);
            clearAnchor();
            TwBt.get(c).refreshMusicInfo();
        }
        MediaAccess.Song n=MediaAccess.song(m.getSessionToken(),m.getPackageName());
        // Prefer a fresh, matching media notification when the session fields have not advanced.
        boolean freshNotification=n!=null && n.at>t.notificationAt;
        if(freshNotification) {
            t.notificationAt=n.at;
            if((candidate==null || java.util.Objects.equals(candidate,t.choice) || t.stale!=null)
                    && (!java.util.Objects.equals(n.title,t.stale))
                    && (t.stale==null || n.at>=t.blockedAt)) candidate=n.title;
        } else if(n!=null && t.choice!=null && t.choice.equals(n.title)
                && java.util.Objects.equals(raw,t.titleField) && java.util.Objects.equals(display,t.displayField)) candidate=t.choice;
        if(t.stale!=null && candidate!=null && !t.stale.equalsIgnoreCase(candidate)) {
            t.stale=null; t.resetConfirmed=false;
        } else if(t.stale!=null && !t.resetConfirmed && now-t.blockedAt>8000) {
            // A command with no evidence of a new track may have been ignored.
            t.stale=null;
        }
        boolean changed=Logic.trackChanged(previousFp,fp) || reset || durationChanged || !java.util.Objects.equals(candidate,t.choice);
        t.titleField=raw; t.displayField=display; t.choice=candidate; t.initialized=true;
        if(pos>=0) t.pos=pos;
        if(dur>0) t.dur=dur;
        if(changed && (musicActive || playing(m))) {
            metaAt.put(m.getSessionToken(),now); newest=m.getSessionToken();
            if(m.getSessionToken().equals(artToken)) { artToken=null;artFingerprint=null;cachedArt=null; }
            Diag.log("Media track update pkg="+m.getPackageName()+" reset="+reset+" duration="+dur+" pos="+pos+" title="+clip(t.stale==null?t.choice:null));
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
                    Track t=track(m); t.callbackBaseFp=fingerprint(m.getMetadata()); t.callbackData=d; t.callbackAt=android.os.SystemClock.elapsedRealtime();
                    pollTrackChange(m,true);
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
        for (MediaController m : watched) pollTrackChange(m, musicActive);
        for (MediaController m : watched) {
            if(topway(m) && musicActive && (m.getPackageName().equals(last) || playing(m))) {
                TwBt.get(c).refreshMusicInfo();
            }
            if (playing(m) || (musicActive && ((title(m) != null && metaAt.containsKey(m.getSessionToken()))
                    || (topway(m) && m.getPackageName().equals(last))))) {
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
                        || (playing(m) && !playing(first))
                        || (playing(m)==playing(first) && (at>firstMeta ||
                        (at==firstMeta && topway(m) && m.getPackageName().equals(last))))) {
                    first = m; firstMeta = at;
                }
            } else if (m.getPackageName().equals(Auto.APP)) {
                if (Auto.live || phoneLast) phone = m; // It also has a player while it waits for a phone.
            } else if (paused == null && m.getPackageName().equals(last)) {
                paused = m;
            }
        }
        return first != null ? remember(first) : phone != null && (phoneLast || paused == null) ? phone : paused;
    }

    /** The phone only until Luna Drive closes: without it, Open Headunit has nothing to play. */
    private MediaController remember(MediaController m) {
        if(topway(m)) TwBt.get(c).refreshMusicInfo();
        phoneLast = m.getPackageName().equals(Auto.APP);
        if (!phoneLast && !m.getPackageName().equals(lastApp())) Store.prefs(c).edit().putString("player", m.getPackageName()).apply();
        return m;
    }

    String lastApp() { return Store.prefs(c).getString("player", ""); }

    static String title(MediaController m) {
        Track t=track(m);
        if(t.initialized) return t.stale!=null?null:t.choice;
        MediaMetadata d=metadata(m);
        return d==null?null:titleOf(d);
    }
    private static String titleOf(MediaMetadata d) {
        // Title fields only: subtitle/artist are never spliced in.
        return Logic.songTitle(
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)),
                str(d.getText(MediaMetadata.METADATA_KEY_TITLE)), null, null);
    }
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
        MediaMetadata d=metadata(m);
        if(d==null) { out.title=title(m); out.duration=reportedDuration(m,null); return out; }
        String rawTitle = str(d.getText(MediaMetadata.METADATA_KEY_TITLE));
        String rawDisplay = str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        out.title = title(m);
        // Artist fields only, same metadata object.
        out.artist = Logic.songArtist(out.title,
                str(d.getText(MediaMetadata.METADATA_KEY_ARTIST)),
                str(d.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)),
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)));
        long rawDur=d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos=reportedPosition(m,d);
        out.duration=reportedDuration(m,d);
        Track t=track(m);
        MediaAccess.Song n=MediaAccess.song(m.getSessionToken(),m.getPackageName());
        if(n!=null && out.title!=null && out.title.equals(n.title) && n.artist!=null) out.artist=n.artist;
        if(t.stale!=null) { out.artist=null; out.title=null; }

        if (rawDur > 0 && out.duration == 0 && rawDur != lastBogusDur) {
            lastBogusDur = rawDur;
            Diag.log("Media bogus duration " + rawDur + "ms pos=" + pos
                    + " pkg=" + m.getPackageName() + " title=" + clip(out.title));
        }
        if (wantArt && t.stale==null && out.title!=null && out.title.equals(titleOf(d))) out.art = artOf(ctx, m, d); // home widget skips art decode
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
        if(m==null) return -1;
        return reportedPosition(m,metadata(m));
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
        if(raw<0) raw=anchorToken!=null && anchorToken.equals(m.getSessionToken())?Math.max(0,anchorLastRaw):0;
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
    private String seekLabel;
    private long seekLabelUntil;
    String seekStatus() { return android.os.SystemClock.uptimeMillis()<seekLabelUntil?seekLabel:null; }
    private void status(String label,long ms) { seekLabel=label;seekLabelUntil=android.os.SystemClock.uptimeMillis()+ms;onChange.run(); }
    private void cancelSeek() {
        seekSeq++;
        if(activeSeekRelease!=null) { Runnable r=activeSeekRelease;activeSeekRelease=null;r.run(); }
        if(seekingNow) clearAnchor();
        seekingNow=false; seekLabelUntil=0;
    }
    void seekTo(MediaController m,long targetMs,long displayedDuration) {
        if(m==null) return;
        cancelSeek(); pressSeq++;
        int seq=seekSeq;
        long dur=duration(m);
        if(dur<=0) dur=displayedDuration;
        if(dur<=0) { status("Track length unavailable",3000); return; }
        final long target=Math.max(0,Math.min(dur-500,targetMs)),before=rawPosition(m);
        final String track=title(m);
        Diag.log("seek target="+target+" rawBefore="+before+" dur="+dur+" pkg="+m.getPackageName()+" actions="+(m.getPlaybackState()==null?0:m.getPlaybackState().getActions()));
        seekingNow=true;status("Seeking…",20000);
        try { m.getTransportControls().seekTo(target); } catch(Throwable ignored) {}
        if(topway(m)) TwBt.get(c).refreshMusicInfo();
        // Keep displayed position tied to evidence; do not fake the target.
        main.postDelayed(()->seekVerify(m,target,before,track,0,seq),1500);
    }
    private boolean sameSeek(MediaController m,String track,int seq) {
        if(seq!=seekSeq) return false;
        MediaController active=current();
        if(active==null || !m.getSessionToken().equals(active.getSessionToken()) ||
                (track!=null && title(m)!=null && !track.equals(title(m)))) {cancelSeek();return false;}
        return true;
    }
    private void finishSeek(boolean landed) {
        seekingNow=false;clearAnchor();status(landed?"Seek complete":"Seek unavailable on this Bluetooth connection",landed?1300:4000);
    }
    private void seekVerify(MediaController m,long target,long before,String track,int route,int seq) {
        if(!sameSeek(m,track,seq)) return;
        long now=rawPosition(m);
        boolean landed=now>=0 && Math.abs(now-target)<4000;
        Diag.log("seek route "+route+" raw="+now+" target="+target+" TW="+(vendorClock(m)!=null)+" landed="+landed);
        if(landed) {finishSeek(true);return;}
        if(route>=5 || now<0 && before<0) {finishSeek(false);return;}
        MediaMetadata md=metadata(m);
        long rawDur=md==null?0:md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if(route==0 && rawDur>=30 && rawDur<=7200 && topway(m) && vendorClock(m)==null) {
            try {m.getTransportControls().seekTo(target/1000);} catch(Throwable ignored) {}
            main.postDelayed(()->seekVerify(m,target,before,track,1,seq),1500);return;
        }
        int next=route<=1?2:route+1;
        long base=now>=0?now:before, delta=target-base;
        int key=delta>=0?KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:KeyEvent.KEYCODE_MEDIA_REWIND;
        long hold=Logic.seekHoldMs(delta);
        boolean wasPlaying=playingNow(c,m);
        Runnable after=()->{if(topway(m)) TwBt.get(c).refreshMusicInfo();
            main.postDelayed(()->seekVerify(m,target,before,track,next,seq),1500);};
        if(next==2 && can(m,key==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD?PlaybackState.ACTION_FAST_FORWARD:PlaybackState.ACTION_REWIND)) {
            // Session's declared scan action: restore the original play state when released.
            try {
                if(key==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) m.getTransportControls().fastForward(); else m.getTransportControls().rewind();
                Runnable release=()->{try {if(wasPlaying)m.getTransportControls().play();else m.getTransportControls().pause();}catch(Throwable ignored){}};
                activeSeekRelease=release;
                main.postDelayed(()->{if(activeSeekRelease==release){activeSeekRelease=null;release.run();}if(seq==seekSeq)after.run();},hold);return;
            } catch(Throwable ignored) {}
        }
        // Session button first, then A2DP and then system button; each released before next.
        int sentRoute=next==2?3:next;
        int channel=sentRoute-3;
        holdKey(m,key,hold,channel,seq,track,()->{
            if(topway(m)) TwBt.get(c).refreshMusicInfo();
            main.postDelayed(()->seekVerify(m,target,before,track,sentRoute,seq),1500);
        });
    }
    private void holdKey(MediaController m,int key,long hold,int channel,int seq,String track,Runnable after) {
        long t0=android.os.SystemClock.uptimeMillis();
        java.util.function.BiConsumer<Integer,Integer> send=(action,repeat)->{
            try {
                KeyEvent e=new KeyEvent(t0,android.os.SystemClock.uptimeMillis(),action,key,repeat);
                if(channel==0) m.dispatchMediaButtonEvent(e);
                else if(channel==1 && topway(m)) TwBt.get(c).a2dpEvent(e);
                else c.getSystemService(AudioManager.class).dispatchMediaKeyEvent(e);
            }catch(Throwable ignored){}
        };
        send.accept(KeyEvent.ACTION_DOWN,0);
        Runnable release=()->send.accept(KeyEvent.ACTION_UP,0);activeSeekRelease=release;
        for(int i=1;i<hold/500;i++){
            final int r=i;main.postDelayed(()->{if(sameSeek(m,track,seq))send.accept(KeyEvent.ACTION_DOWN,r);},i*500L);
        }
        main.postDelayed(()->{if(activeSeekRelease==release){activeSeekRelease=null;release.run();}if(seq==seekSeq)after.run();},hold);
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
        if (ps != null) { s.state = ps.getState(); s.actions = ps.getActions(); }
        s.pos=rawPosition(m);
        AudioManager am = c.getSystemService(AudioManager.class);
        s.musicActive = am != null && am.isMusicActive();
        MediaMetadata d = m.getMetadata();
        if (d != null) {
            CharSequence t = d.getText(MediaMetadata.METADATA_KEY_TITLE);
            CharSequence a = d.getText(MediaMetadata.METADATA_KEY_ARTIST);
            s.title = titleOf(d);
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
        if(key==KeyEvent.KEYCODE_MEDIA_NEXT && topway(m)) {
            blockOld(track(m),android.os.SystemClock.elapsedRealtime(),false);
            TwBt.get(c).refreshMusicInfo(); onChange.run();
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
