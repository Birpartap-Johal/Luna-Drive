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
    private static MediaSession.Token selectedToken;
    private static String selectedPackage;
    private boolean selecting, changeQueued, manualRefresh;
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
            signalChange();
        }
    }

    /** A deliberate refresh reads fresh Android sessions only. No media keys,
        vendor Bluetooth commands, source switches or notification writes. */
    boolean refreshSong() {
        if (voiceActive(c)) return false;
        try {
            MediaSessionManager mgr = c.getSystemService(MediaSessionManager.class);
            watch(mgr.getActiveSessions(new ComponentName(c, MediaAccess.class)));
            allowed = true;
            for (MediaController m:watched) {
                Track t=track(m); t.callbackData=null; t.callbackBaseFp=null;
                t.callbackAt=0; t.notificationAt=0;
            }
            manualRefresh=true;
            try { current(); } finally { manualRefresh=false; }
            signalChange();
            Diag.log("Media title manually refreshed: sessions="+watched.size());
            return true;
        } catch (RuntimeException e) {
            Diag.log("Media title refresh failed: "+e.getClass().getSimpleName());
            return false;
        }
    }
    void stop() {
        pressSeq++; // discard pending playback-button fallback
        main.removeCallbacksAndMessages(null);changeQueued=false;
        if (listening) c.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(changed);
        listening = false;
        watch(null);
    }

    private void watch(List<MediaController> now) {
        for (MediaController m : watched) m.unregisterCallback(callback(m));
        watched.clear();
        callbacks.clear();
        if (now != null) {
            java.util.HashSet<MediaSession.Token> seen=new java.util.HashSet<>();
            for (MediaController m : now) {
                if (m.getPackageName().equals("com.android.server.telecom") || !seen.add(m.getSessionToken())) continue;
                watched.add(m);
                m.registerCallback(callback(m));
            }
        }
        signalChange();
    }

    private void signalChange() {
        if(changeQueued)return;
        changeQueued=true;
        main.postDelayed(()->{changeQueued=false;onChange.run();},80);
    }
    private final java.util.Map<MediaController, MediaController.Callback> callbacks = new java.util.HashMap<>();

    

    private static final class Track {
        String titleField,displayField,choice,artist,callbackBaseFp,lastNotificationTitle,lastFingerprint;
        String timeSource="none";
        long pos=-1,dur=-1,callbackAt,notificationAt,lastTimingLogAt,metadataAt,waitingSince,titleAt,timingAt=-1;
        boolean initialized,awaitingTitle,titleAwaitConfirmed,timingVerified;
        MediaMetadata callbackData;
    }
    private static final java.util.LinkedHashMap<MediaSession.Token,Track> tracks=new java.util.LinkedHashMap<>(48,0.75f,true);
    private static Track track(MediaController m) {
        Track t=tracks.get(m.getSessionToken());
        if(t==null) { t=new Track(); tracks.put(m.getSessionToken(),t);
            while(tracks.size()>48) {
                MediaSession.Token victim=null;
                for(MediaSession.Token token:tracks.keySet())if(!token.equals(selectedToken)){victim=token;break;}
                if(victim==null)break;tracks.remove(victim);
            } }
        return t;
    }
    private static boolean topway(MediaController m) { return m!=null && "com.tw.bt".equals(m.getPackageName()); }
    private static TwBt.Clock vendorClock(MediaController m) { return topway(m)?TwBt.recentClock():null; }
    private static MediaMetadata metadata(MediaController m) {
        if(m==null) return null;
        Track t=track(m);
        MediaMetadata d=m.getMetadata();
        // A callback is genuine new data even if getMetadata() lags behind it.
        if(t.callbackData!=null && android.os.SystemClock.elapsedRealtime()-t.callbackAt<=5000 &&
                (d==null || java.util.Objects.equals(fingerprint(d),t.callbackBaseFp))) return t.callbackData;
        return d;
    }
    private static String fingerprint(MediaMetadata d) {
        if(d==null) return null;
        return str(d.getText(MediaMetadata.METADATA_KEY_TITLE))+"|"+
                str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))+"|"+
                str(d.getText(MediaMetadata.METADATA_KEY_MEDIA_ID))+"|"+
                d.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }
    /** Read the stock firmware's actual reported clock if available; do not
        fabricate a running clock from AudioManager.isMusicActive(). */
    private static void updateTiming(MediaController m,Track t,MediaMetadata d,long now,boolean titleChanged) {
        PlaybackState ps=m.getPlaybackState();
        long rawDuration=d==null?0:d.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long rawPosition=ps==null?-1:ps.getPosition();
        long sessionDur=topway(m)?Logic.sessionDuration(rawDuration):
                rawDuration>0 && rawDuration<=12L*60*60*1000?rawDuration:-1;
        long sessionPos=topway(m)?Logic.sessionReportedPosition(rawPosition,rawDuration):
                rawPosition>=0 && sessionDur>0 && rawPosition<=sessionDur+1500?Math.min(rawPosition,sessionDur):-1;
        TwBt.Clock tw=vendorClock(m);
        long oldPos=t.pos,oldDur=t.dur;
        String previousSource=t.timeSource;
        if(titleChanged) {
            t.metadataAt=now;t.pos=-1;t.dur=-1;t.timeSource="none";t.timingVerified=false;
        }
        long sessionAge=ps==null?-1:now-ps.getLastPositionUpdateTime();
        boolean sessionFresh=sessionPos>=0 && sessionDur>0 && sessionAge>=0 && sessionAge<=5000;
        // Prefer the actual stock Bluetooth clock. It can be confirmed either
        // by two advancing TW71 packets or a fresh, independently matching
        // Android session. Do not require a title or artist to show valid time.
        boolean coherentTw=tw!=null && (tw.confirmed || (sessionFresh && Logic.matchingClock(tw.pos,tw.dur,sessionPos,sessionDur)))
                && (t.metadataAt==0 || tw.at>=t.metadataAt || (tw.pos<8000 && tw.at>=t.metadataAt-1200));
        if(coherentTw) {
            t.pos=tw.pos;t.dur=tw.dur;t.timeSource="TW71";t.timingAt=tw.at;t.timingVerified=true;
        } else if(sessionFresh && (!topway(m) || (rawDuration>=30000 && sessionPos>0))
                && (!titleChanged || sessionPos<8000)) {
            t.pos=topway(m)?sessionPos:Logic.verifiedSessionPosition(sessionPos,sessionDur,sessionAge,
                    ps==null?0:ps.getPlaybackSpeed(),ps!=null&&ps.getState()==PlaybackState.STATE_PLAYING);
            t.dur=sessionDur;t.timeSource="session";t.timingAt=ps.getLastPositionUpdateTime();t.timingVerified=true;
        } else if(!titleChanged && "TW71".equals(previousSource) && t.timingVerified
                && now-t.timingAt<=12000 && tw==null) {
            // Keep the last verified observation for the brief packet gap;
            // never fabricate a clock or silently switch to stale session data.
        } else {
            t.pos=-1;t.dur=-1;t.timingAt=-1;t.timeSource="none";t.timingVerified=false;
        }
        if(!titleChanged && topway(m) && "TW71".equals(t.timeSource) && "TW71".equals(previousSource)
                && oldPos>=0 && t.pos>=0 && Logic.positionReset(oldPos,t.pos)
                && oldDur>0 && t.dur>0 && (t.awaitingTitle || Math.abs(oldDur-t.dur)>2500)) {
            // Timing shows a different-length track, but no title yet. Keep the previous
            // reported title labelled as awaiting an update; never erase the name on a seek.
            t.awaitingTitle=true;t.titleAwaitConfirmed=true;t.waitingSince=now;
        }
        if((selectedToken==null || selectedToken.equals(m.getSessionToken())) &&
                now-t.lastTimingLogAt>=2500 && (titleChanged || !previousSource.equals(t.timeSource) || now-t.lastTimingLogAt>=6000)) {
            t.lastTimingLogAt=now;
            Diag.log("Timing pkg="+m.getPackageName()+" source="+t.timeSource+" shown="+t.pos+"/"+t.dur+
                    " sessionRaw="+rawPosition+"/"+rawDuration+" TW="+(tw==null?"none":tw.pos+"/"+tw.dur+" age="+(now-tw.at)));
        }
    }
    /** Only genuine metadata changes replace a valid name; clock jumps never
        blank the title. The matching notification is secondary metadata. */
    private void pollTrackChange(MediaController m,boolean musicActive) {
        if (voiceActive(c)) return;
        MediaMetadata d=metadata(m);
        Track t=track(m);
        long now=android.os.SystemClock.elapsedRealtime();
        String rawOriginal=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_TITLE));
        String displayOriginal=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        String artistField=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_ARTIST));
        String albumArtist=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
        String subtitle=d==null?null:str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
        String raw=Logic.checkedTitle(rawOriginal,topway(m),artistField,albumArtist,subtitle);
        String display=Logic.checkedTitle(displayOriginal,topway(m),artistField,albumArtist,subtitle);
        boolean fieldsChanged=!java.util.Objects.equals(raw,t.titleField)||!java.util.Objects.equals(display,t.displayField);
        String candidate=manualRefresh || !t.initialized?Logic.songTitle(display,raw,null,null):
                fieldsChanged?Logic.freshTitle(t.titleField,t.displayField,t.choice,raw,display):t.choice;
        MediaAccess.Song n=MediaAccess.song(m.getSessionToken(),m.getPackageName());
        if(n!=null && n.at>t.notificationAt) {
            String nTitle=Logic.checkedTitle(n.title,topway(m),n.artist,artistField,albumArtist);
            boolean nChanged=!java.util.Objects.equals(nTitle,t.lastNotificationTitle);
            t.notificationAt=n.at;t.lastNotificationTitle=nTitle;
            if(nTitle!=null && (candidate==null || (!manualRefresh && nChanged && (!fieldsChanged || java.util.Objects.equals(candidate,t.choice))))) candidate=nTitle;
        }
        boolean hasFreshCandidate=candidate!=null && (raw!=null || display!=null || (n!=null && candidate.equals(Logic.checkedTitle(n.title,topway(m),n.artist,artistField,albumArtist))));
        candidate=Logic.keepReportedTitle(t.choice,candidate);
        boolean titleChanged=t.initialized && !java.util.Objects.equals(candidate,t.choice) && candidate!=null;
        String fp=fingerprint(d),oldFp=t.lastFingerprint;t.lastFingerprint=fp;
        boolean changed=titleChanged || Logic.trackChanged(oldFp,fp);
        if(candidate!=null && (t.choice==null || titleChanged)) t.titleAt=now;
        if(titleChanged){t.awaitingTitle=false;t.titleAwaitConfirmed=false;t.artist=null;}
        if(topway(m) && (raw==null && display==null) && !hasFreshCandidate && t.choice!=null) {
            if(!t.awaitingTitle)t.waitingSince=now;
            t.awaitingTitle=true;t.titleAwaitConfirmed=true;
        } else if(titleChanged || (manualRefresh && hasFreshCandidate && !t.titleAwaitConfirmed)) {
            t.awaitingTitle=false;t.titleAwaitConfirmed=false;
        }
        t.titleField=raw;t.displayField=display;t.choice=candidate;t.initialized=true;
        if(d!=null && candidate!=null && (candidate.equals(Logic.cleanSongText(raw)) || candidate.equals(Logic.cleanSongText(display)))) {
            String artist=Logic.songArtist(candidate,str(d.getText(MediaMetadata.METADATA_KEY_ARTIST)),
                    str(d.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)),str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)));
            if(artist!=null)t.artist=artist;
        }
        if(n!=null && candidate!=null && candidate.equals(n.title) && n.artist!=null)t.artist=n.artist;
        updateTiming(m,t,d,now,titleChanged);
        if(t.awaitingTitle && !t.titleAwaitConfirmed && now-t.waitingSince>15000)t.awaitingTitle=false;
        if(changed && (musicActive||playing(m))) {
            if(m.getSessionToken().equals(artToken)){artToken=null;artFingerprint=null;cachedArt=null;}
            Diag.log("Media track update pkg="+m.getPackageName()+" title="+clip(t.choice)+" artist="+clip(t.artist)+" titleField="+clip(rawOriginal)+" displayField="+clip(displayOriginal));
            signalChange();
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
                    was = is;
                    signalChange();
                }
                @Override public void onMetadataChanged(MediaMetadata d) {
                    if (voiceActive(c)) return;
                    Track t=track(m); t.callbackBaseFp=fingerprint(m.getMetadata()); t.callbackData=d; t.callbackAt=android.os.SystemClock.elapsedRealtime();
                    pollTrackChange(m,true);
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
                    signalChange();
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
    private static MediaSession.Token lastPosToken;
    private static boolean posAdvancing;
    static boolean positionAdvancing(MediaController m) {
        if (m == null) return false;
        long now = android.os.SystemClock.elapsedRealtime();
        long pos = position(m);
        if(pos<0)return false;
        if(!m.getSessionToken().equals(lastPosToken)){lastPosToken=m.getSessionToken();lastPosSample=pos;lastPosAt=now;posAdvancing=false;return false;}
        if (lastPosSample >= 0 && now - lastPosAt >= 450) {
            long d = pos - lastPosSample;
            posAdvancing = d > 200 && d < (now - lastPosAt) * 2 + 1500;
            lastPosSample = pos; lastPosAt = now;
        } else if (lastPosSample < 0) { lastPosSample = pos; lastPosAt = now; }
        return posAdvancing;
    }
    static boolean voiceActive(Context c) {
        try {
            if (c==null) return false;
            AudioManager am = c.getSystemService(AudioManager.class);
            return am != null && (am.getMode() >= AudioManager.MODE_RINGTONE || am.isBluetoothScoOn());
        } catch (RuntimeException e) { return false; }
    }

    static boolean playingNow(Context c, MediaController m) {
        if (voiceActive(c)) return playing(m);
        AudioManager am = c.getSystemService(AudioManager.class);
        boolean active = am != null && am.isMusicActive();
        return Logic.playbackTruth(playing(m), active, positionAdvancing(m));
    }

    /** The phone in Android Auto was the last one playing. */
    private boolean phoneLast;

    /** Home and MusicActivity use a shared selected token. A newly created
        controller wrapper or temporary audio-focus event does not change it. */
    MediaController current() {
        if(selecting) {
            for(MediaController m:watched) if(m.getSessionToken().equals(selectedToken))return m;
            return null;
        }
        if (voiceActive(c)) {
            for (MediaController m:watched) if (m.getSessionToken().equals(selectedToken)) return m;
            for (MediaController m:watched) if (m.getPackageName().equals(selectedPackage) && track(m).choice != null) return m;
            return null;
        }
        selecting=true;
        try {
            boolean musicActive=c.getSystemService(AudioManager.class).isMusicActive();
            String last=lastApp();
            for(MediaController m:watched)pollTrackChange(m,musicActive);
            MediaController pinned=null,best=null,localPlaying=null,phone=null;
            long bestScore=Long.MIN_VALUE;
            for(MediaController m:watched) {
                if(m.getSessionToken().equals(selectedToken))pinned=m;
                Track t=track(m);
                boolean valid=t.choice!=null;
                boolean active=playing(m);
                if(Auto.APP.equals(m.getPackageName()) && (Auto.live||phoneLast))phone=m;
                if(active && valid && !topway(m) && !m.getPackageName().equals(selectedPackage))localPlaying=m;
                if(!valid && !active && !m.getPackageName().equals(last))continue;
                long score=(active?10000:0)+(valid?6000:0)+(m.getPackageName().equals(last)?4000:0)
                        +(m.getPackageName().equals(selectedPackage)?3000:0)+Math.max(0,1000-(android.os.SystemClock.elapsedRealtime()-t.titleAt)/1000);
                if(score>bestScore){best=m;bestScore=score;}
            }
            if(pinned!=null) {
                Track old=track(pinned);
                // Another app explicitly playing a real track can take over; a voice call/unknown focus cannot.
                if(localPlaying!=null && !playing(pinned) && !musicActive && !topway(pinned)) return remember(localPlaying);
                if(localPlaying!=null && !playing(pinned) && !topway(localPlaying) &&
                        !localPlaying.getPackageName().equals(pinned.getPackageName()) && track(localPlaying).titleAt>old.titleAt+1000)
                    return remember(localPlaying);
                for (MediaController m:watched) {
                    Track next=track(m);
                    if (m!=pinned && m.getPackageName().equals(pinned.getPackageName()) && playing(m)
                            && next.choice!=null && !next.awaitingTitle && next.titleAt>old.titleAt+1500
                            && (old.awaitingTitle || !playing(pinned))) return remember(m);
                }
                if (manualRefresh && best!=null && track(best).choice!=null && !track(best).awaitingTitle
                        && (!playing(pinned) || old.awaitingTitle || old.choice==null)) return remember(best);
                if(old.choice!=null || best==null || title(best)==null || playing(pinned)&&!playing(best))return remember(pinned);
                // Replace a title-less duplicate with a controller carrying real metadata.
                return remember(best);
            }
            if(best!=null)return remember(best);
            return phone==null?null:remember(phone);
        } finally {selecting=false;}
    }

    private MediaController remember(MediaController m) {
        if(!m.getSessionToken().equals(selectedToken)) {
            selectedToken=m.getSessionToken();selectedPackage=m.getPackageName();
            Diag.log("Media metadata selected pkg="+selectedPackage+" title="+clip(title(m))+" controllers="+watched.size());
        }
        phoneLast=m.getPackageName().equals(Auto.APP);
        if(!phoneLast && !m.getPackageName().equals(lastApp()))Store.prefs(c).edit().putString("player",m.getPackageName()).apply();
        return m;
    }

    String lastApp() { return Store.prefs(c).getString("player", ""); }

    static String title(MediaController m) {
        Track t=track(m);
        if(t.initialized) return t.choice;
        MediaMetadata d=metadata(m);
        return d==null?null:topway(m)?Logic.songTitle(Logic.topwaySongText(str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))),Logic.topwaySongText(str(d.getText(MediaMetadata.METADATA_KEY_TITLE))),null,null):titleOf(d);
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
        String title,artist;
        long duration=-1,position=-1;
        boolean awaitingTitle;
        android.graphics.Bitmap art;
    }
    static Meta meta(Context ctx,MediaController m){return meta(ctx,m,true);}
    static Meta meta(Context ctx,MediaController m,boolean wantArt){
        Meta out=new Meta();
        if(m==null)return out;
        Track t=track(m);
        MediaMetadata d=metadata(m);
        out.title=t.awaitingTitle ? null : title(m);out.artist=t.artist;out.awaitingTitle=t.awaitingTitle;
        long age=android.os.SystemClock.elapsedRealtime()-t.timingAt;
        boolean fresh=t.timingVerified && t.pos>=0 && t.dur>0 && t.pos<=t.dur
                && age>=0 && age<=("TW71".equals(t.timeSource)?12000:5000);
        if (fresh && !voiceActive(ctx!=null ? ctx : appCtx)) {
            out.duration=t.dur;out.position=t.pos;
        }
        if(wantArt && d!=null && out.title!=null &&
                (out.title.equals(Logic.cleanSongText(str(d.getText(MediaMetadata.METADATA_KEY_TITLE)))) ||
                 out.title.equals(Logic.cleanSongText(str(d.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))))))
            out.art=artOf(ctx,m,d);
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

    static long duration(MediaController m){return m==null?-1:track(m).dur;}
    static long rawPosition(MediaController m){return m==null?-1:track(m).pos;}
    static long position(MediaController m){return rawPosition(m);}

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
        if (seq != pressSeq || voiceActive(c)) return;
        String[] names = topway ? TOPWAY_ROUTES : ROUTES;
        if (route > 0 && changed(before, snap(m), key, android.os.SystemClock.uptimeMillis() - startedAt)) {
            Diag.log("press#" + seq + " route " + names[route - 1] + " WORKED (state/title changed) after "
                    + (android.os.SystemClock.uptimeMillis() - startedAt) + "ms, no more routes sent");
            signalChange();
            return;
        }
        if (route >= names.length) {
            Diag.log("press#" + seq + " no route worked for " + m.getPackageName()
                    + " after " + (android.os.SystemClock.uptimeMillis() - startedAt) + "ms");
            signalChange();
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
            signalChange(); return;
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
        Diag.init(c);
        if (voiceActive(c)) { ++pressSeq; Diag.log("Media command suppressed during voice/call mode"); return true; }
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
            Track t=track(m);t.awaitingTitle=true;t.titleAwaitConfirmed=false;t.waitingSince=android.os.SystemClock.elapsedRealtime();
            signalChange();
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
