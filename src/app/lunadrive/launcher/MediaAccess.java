package app.lunadrive.launcher;

import android.app.Notification;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.LinkedHashMap;

/** Media-session permission and matching media notification metadata only.
    No general notification text is read, stored or sent anywhere. */
public class MediaAccess extends NotificationListenerService {
    static final class Song {
        final MediaSession.Token token; final String pkg,key,title,artist;
        final long at;
        Song(MediaSession.Token t,String p,String k,String n,String a,long when) {
            token=t;pkg=p;key=k;title=n;artist=a;at=when;
        }
    }
    private static final LinkedHashMap<MediaSession.Token,Song> songs=new LinkedHashMap<>();
    static synchronized Song song(MediaSession.Token token,String pkg) {
        Song s=songs.get(token);
        return s!=null && pkg.equals(s.pkg)?s:null;
    }
    private static synchronized void cache(StatusBarNotification sbn) {
        if(sbn==null) return;
        Notification n=sbn.getNotification();
        if(n==null || n.extras==null) return;
        Bundle b=n.extras;
        // Reject non-media notifications before accessing any text.
        Object obj=b.get(Notification.EXTRA_MEDIA_SESSION);
        if(!(obj instanceof MediaSession.Token)) return;
        MediaSession.Token token=(MediaSession.Token)obj;
        CharSequence title=b.getCharSequence(Notification.EXTRA_TITLE), artist=b.getCharSequence(Notification.EXTRA_TEXT);
        String t=Logic.cleanSongText(title==null?null:title.toString());
        if(t==null) return;
        String a=Logic.cleanArtist(artist==null?null:artist.toString());
        songs.put(token,new Song(token,sbn.getPackageName(),sbn.getKey(),t,a,android.os.SystemClock.elapsedRealtime()));
        while(songs.size()>12) songs.remove(songs.keySet().iterator().next());
    }
    @Override public void onListenerConnected() {
        super.onListenerConnected();
        Diag.init(this);
        Diag.log("Welcome: media listener connected, ensuring screen receiver");
        Welcome.watch(getApplicationContext());
        try { for(StatusBarNotification n:getActiveNotifications()) cache(n); } catch(RuntimeException ignored) {}
    }
    @Override public void onNotificationPosted(StatusBarNotification n) { cache(n); }
    @Override public void onNotificationRemoved(StatusBarNotification n) {
        synchronized(MediaAccess.class) { songs.values().removeIf(s->s.key.equals(n.getKey())); }
    }
    @Override public void onListenerDisconnected() {
        synchronized(MediaAccess.class) { songs.clear(); }
        super.onListenerDisconnected();
    }
}
