// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.inputmethod.EditorInfo;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A live conversion is useful after a pause. While a romaji word is still
 * growing, keep the native composition (including its cursor and segments)
 * authoritative. Never manufacture a second editor string or buffer keys.
 */
final class LiveTyping {
    private LiveTyping() {}
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final AtomicLong session=new AtomicLong(), edits=new AtomicLong();
    private static volatile WeakReference<EditorInfo> field=new WeakReference<>(null);
    private static volatile int pause;
    private static volatile boolean adaptive;
    private static volatile int cadence=175;
    private static volatile long last;
    private static volatile boolean protect;
    private static volatile long owner=-1;

    static boolean eligible(InputMethodService ime) {
        // Stock correction requests and touch evidence stay on the
        // stricter path even when the editor accepts composition timing.
        return EditorPolicy.interactive(ime) && QwertyInput.safe(ime.getCurrentInputEditorInfo());
    }

    static int millis(Context c) {
        if ("0".equals(Settings.string(c, Settings.QWERTY_PAUSE, "0"))) return 0;
        int value=Settings.integer(c,Settings.QWERTY_PAUSE,400);
        if(value==0)return 0;
        if(value!=250 && value!=400 && value!=650 && value!=1000)value=400;
        return Math.max(value,Math.min(3000,Settings.integer(c,"live_conversion_delay_msec",0)));
    }

    // A session is an editor lifetime. A new request in the very same
    // editor (even with identical text) must not match an older one.
    static void invalidate() { edits.incrementAndGet(); }
    static void end() {
        long id=session.incrementAndGet();
        invalidate();
        if(pause>0) main.post(()->{
            if(session.get()==id && owner!=id) leave();
        });
    }
    static void leave(){
        if(pause==0)return;
        InputMethodService ime=SegmentStrip.service();
        pause=0;
        field.clear();
        owner=-1;
        protect=false;
        last=0;
        cadence=175;
        invalidate();
        if(ime!=null)MozkeyBridge.setSettings(Settings.engineText(ime));
    }
    static void resetSettings(Context ctx) {
        session.incrementAndGet();
        invalidate();
        pause=0;
        field.clear();
        owner=-1;
        protect=false;
        last=0;
        cadence=175;
        MozkeyBridge.setSettings(Settings.engineText(ctx));
    }

    /** Called before the key reaches the native engine. No key values are kept. */
    static void tap(InputMethodService ime) {
        invalidate();
        if(!EditorPolicy.interactive(ime)){leave();return;}
        EditorInfo now=ime.getCurrentInputEditorInfo();
        if(now==null){leave();return;}
        if(now!=field.get() || owner!=session.get()){
            int ms=millis(ime);
            if(ms==0){leave();return;}
            boolean strict=Settings.bool(ime,Settings.QWERTY_KEEP_READING,true);
            boolean changed=pause!=ms || strict!=protect;
            adaptive="auto".equals(Settings.string(ime,Settings.QWERTY_PAUSE,"auto"));
            cadence=175;
            last=0;
            pause=ms;
            protect=strict;
            field=new WeakReference<>(now);
            owner=session.get();
            if(changed)MozkeyBridge.setSettings(Settings.liveText(ime,ms,strict));
        }
        long at=SystemClock.uptimeMillis();
        if(adaptive && last>0)cadence=nextCadence(cadence,at-last);
        last=at;
    }
    // Keep one smoothed interval for this sentence. Ignore overlaps and long pauses.
    static int nextCadence(int previous,long gap) {
        return gap<40 || gap>550 ? previous : (previous*2+(int)gap)/3;
    }
    static int quietMillis() {
        return adaptive ? Math.max(pause,Math.min(650,cadence*2)) : pause;
    }
    static boolean active(InputMethodService ime) {
        return pause>0 && owner==session.get() && EditorPolicy.interactive(ime) && field.get()==ime.getCurrentInputEditorInfo();
    }
    static boolean protects(InputMethodService ime){return protect && active(ime);}

    static final class Ticket {
        private final long birth=session.get(), change=edits.get();
        private final WeakReference<EditorInfo> info;
        final boolean guarded;
        Ticket(InputMethodService ime) {
            info=new WeakReference<>(ime==null?null:ime.getCurrentInputEditorInfo());
            guarded=active(ime);
        }
        private boolean sameSession(InputMethodService ime) {
            return birth==session.get() && ime!=null && info.get()!=null &&
                    info.get()==ime.getCurrentInputEditorInfo() && guarded==active(ime);
        }
        boolean current(InputMethodService ime) {
            return change==edits.get() && sameSession(ime);
        }
        // Outside guarded romaji, the native callback deliberately polls the
        // newest draft on the first deadline. Never carry it across editors.
        boolean enginePoll(InputMethodService ime) {
            return (!guarded || change==edits.get()) && sameSession(ime);
        }
        long due(long now,int nativeDelay) {
            long due=now+Math.max(0,nativeDelay);
            return guarded ? Math.max(due,last+quietMillis()) : due;
        }
    }
    // A trailing consonant such as "sh" cannot yet be Japanese. A final
    // "n" is different: it can stand for ん and is allowed after the pause.
    static boolean unfinished(String reading) {
        if(reading==null || reading.isEmpty())return false;
        char c=reading.charAt(reading.length()-1);
        if(c>='ａ' && c<='ｚ')c-='ａ'-'a';
        return c>='a' && c<='z' && "aiueon".indexOf(c)<0;
    }
}
