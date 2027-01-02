package app.lunadrive.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Independent bounded diagnostic histories. Disk writes happen only on a worker
    and never start while the welcome animation is active. */
final class Diag {
    private static final int MAX=64, MAX_CHARS=600;
    private static final java.util.List<ArrayDeque<String>> LINES=new java.util.ArrayList<>();
    static { for(int i=0;i<Logic.DIAG_KEYS.length;i++) LINES.add(new ArrayDeque<>()); }
    private static Context app;
    private static Handler worker;
    private static int dirty;
    private static boolean scheduled,migrate;
    private static long lastTwReply;
    private static int twSuppressed;
    private static String lastTimingKey; private static long lastTimingLine;
    private static final SimpleDateFormat FORMAT=new SimpleDateFormat("MM-dd HH:mm:ss",Locale.ROOT);

    static synchronized void init(Context c) {
        if(app!=null)return;
        app=c.getApplicationContext();
        SharedPreferences prefs=Store.prefs(app);
        for(int i=0;i<LINES.size();i++) {
            String saved=prefs.getString("diag."+Logic.DIAG_KEYS[i],"");
            if(!saved.isEmpty()) for(String l:saved.split("\n")) append(i,l);
        }
        String old=prefs.getString("diag","");
        if(!old.isEmpty()) {
            for(String l:old.split("\n")) {
                String message=l.length()>15?l.substring(15):l;
                int cat=Logic.diagnosticSection(message);
                append(cat,l); dirty|=1<<cat;
            }
            migrate=true;
        }
        HandlerThread thread=new HandlerThread("luna-diag",android.os.Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();worker=new Handler(thread.getLooper());
        schedule();
    }
    private static void append(int section,String line) {
        ArrayDeque<String> q=LINES.get(section);
        q.addLast(line.length()>MAX_CHARS?line.substring(0,MAX_CHARS):line);
        while(q.size()>MAX)q.removeFirst();
    }
    static synchronized void log(String message) {
        if(message==null)return;
        String s=message.replace('\n',' ').replace('\r',' ');
        if(s.startsWith("TW reply")) {
            long now=android.os.SystemClock.elapsedRealtime();
            if(lastTwReply!=0 && now-lastTwReply<5000){twSuppressed++;return;}
            if(twSuppressed>0){s+=" (+"+twSuppressed+" more TW replies suppressed)";twSuppressed=0;}
            lastTwReply=now;
        }
        if(s.startsWith("Timing ")) {
            String key=s.replaceAll(" age=[0-9]+$","");
            long now=android.os.SystemClock.elapsedRealtime();
            if(key.equals(lastTimingKey) && now-lastTimingLine<6000)return;
            if(now-lastTimingLine<1000)return; // collapse same-tick bursts from multiple controllers
            lastTimingKey=key;lastTimingLine=now;
        }
        int section=Logic.diagnosticSection(s);
        append(section,FORMAT.format(new Date(Store.now()))+" "+s);
        dirty|=1<<section;
        schedule();
    }
    private static void schedule() {
        if(worker!=null && !scheduled && (dirty!=0 || migrate)){scheduled=true;worker.postDelayed(Diag::flush,2200);}
    }
    private static void flush() {
        Context ctx; int bits; boolean removeOld; String[] payload=new String[LINES.size()];
        synchronized(Diag.class) {
            scheduled=false;
            if(Welcome.introBusy()){schedule();return;}
            ctx=app;bits=dirty;removeOld=migrate;
            dirty=0;migrate=false;
            for(int i=0;i<LINES.size();i++)if((bits&(1<<i))!=0)payload[i]=String.join("\n",LINES.get(i));
        }
        if(ctx!=null && (bits!=0 || removeOld)){
            if(Welcome.introBusy()){
                synchronized(Diag.class){dirty|=bits;migrate|=removeOld;schedule();}
                return;
            }
            boolean ok=false;
            try{
                SharedPreferences.Editor editor=Store.prefs(ctx).edit();
                for(int i=0;i<payload.length;i++)if(payload[i]!=null)editor.putString("diag."+Logic.DIAG_KEYS[i],payload[i]);
                if(removeOld)editor.remove("diag");
                ok=editor.commit();
            }catch(RuntimeException ignored){}
            synchronized(Diag.class){if(!ok){dirty|=bits;migrate|=removeOld;}schedule();}
        }
    }
    static synchronized int count(int section){return LINES.get(section).size();}
    static synchronized String sectionText(int section){
        ArrayDeque<String> q=LINES.get(section);
        return q.isEmpty()?"No events recorded yet.":String.join("\n",q);
    }
}
