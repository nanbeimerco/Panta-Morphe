// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.inputmethodservice.InputMethodService;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * Backspace on a verified QWERTY or twelve-key layout. Some hosts delete on DOWN, so a
 * CANCEL after the first MOVE would be too late. Retain only that initial event
 * until a tap, a normal press-and-hold or an intentional left drag is clear.
 */
final class PhraseSwipe {
    private static final int IDLE=0, PENDING=1, DRAG=2, FORWARDED=3, DISCARDED=4;
    private static final int HOLD_MS=210;
    private final Glide.Frame frame;
    private final Runnable hold=this::longPress;
    private int state, width, height, pointer, steps;
    private float first, stride, vertical, slop, hysteresis, excess;
    private MotionEvent down;
    private InputMethodService ime;
    private EditorInfo field;
    private SoftCommit connection;
    private SoftCommit.EraseSession session;

    PhraseSwipe(Glide.Frame frame) { this.frame=frame; }

    static boolean allowed(InputMethodService ime) {
        return EditorPolicy.interactive(ime)
                && Settings.bool(ime,Settings.SWIPE_DELETE,false);
    }

    boolean start(MotionEvent event,float keyWidth,float keyHeight) {
        InputMethodService service=SegmentStrip.service();
        if(!allowed(service) || !frame.isShown() || event.getPointerCount()!=1 ||
                event.getToolType(0)==MotionEvent.TOOL_TYPE_MOUSE)return false;
        InputConnection ic=service.getCurrentInputConnection();
        if(!(ic instanceof SoftCommit))return false;
        SoftCommit sc=(SoftCommit)ic;
        SoftCommit.EraseSession snapshot=sc.armErase();
        if(snapshot==null)return false;

        float density=frame.getResources().getDisplayMetrics().density;
        String distance=Settings.string(service,Settings.SWIPE_STEP,"normal");
        float unit=Math.max(26*density,Math.min(keyWidth,52*density));
        float scale="wide".equals(distance)?1.5f:"short".equals(distance)?.78f:1f;
        slop=Math.min(unit*.25f,ViewConfiguration.get(frame.getContext()).getScaledTouchSlop());
        first=Math.max(slop*2.2f,Math.max(19*density,unit*.73f*scale));
        stride=Math.max(slop*2.5f,unit*1.08f*scale);
        hysteresis=Math.min(first*.5f,Math.max(slop,stride*.28f));
        vertical=Math.max(slop*2f,keyHeight*.72f);
        width=frame.getWidth();
        height=frame.getHeight();
        ime=service;
        field=service.getCurrentInputEditorInfo();
        connection=sc;
        session=snapshot;
        pointer=event.getPointerId(0);
        steps=0;
        excess=0;
        down=MotionEvent.obtainNoHistory(event);
        state=PENDING;
        frame.postDelayed(hold,HOLD_MS);
        return true;
    }

    // At the beginning of a short field, extra leftward travel must not
    // become a dead zone on the return trip. Slide the origin with the finger.
    private float dragDistance(float left) {
        left=Math.max(0f,Math.min(left,down.getX()));
        if(session.count>0) {
            float last=first+(session.count-1)*stride;
            excess=Math.max(Math.min(excess,left),left-last-stride*.42f);
        }
        return left-excess;
    }

    private boolean current() {
        return ime==SegmentStrip.service() && frame.isShown() && frame.getWidth()==width &&
                frame.getHeight()==height && field==ime.getCurrentInputEditorInfo() &&
                connection==ime.getCurrentInputConnection() && allowed(ime);
    }

    private void longPress() {
        if(state!=PENDING)return;
        try {
            if(!current() || !connection.samePress(ime,session)) { discard();return; }
            state=FORWARDED;
            frame.toGboard(down);
        } catch(RuntimeException lost) { discard(); }
    }

    private void discard() {
        frame.removeCallbacks(hold);
        boolean forwarded=state==FORWARDED;
        state=DISCARDED;
        if(forwarded && down!=null) {
            MotionEvent cancel=MotionEvent.obtainNoHistory(down);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            try { frame.toGboard(cancel); } catch(RuntimeException detached) { /* stale host */ }
            finally { cancel.recycle(); }
        }
        release();
    }

    private void release() {
        if(down!=null)down.recycle();
        down=null;
        connection=null;
        if(session!=null)session.clearText();
        session=null;
        field=null;
        ime=null;
    }

    void stop() {
        if(state!=IDLE && state!=DISCARDED)discard();
    }

    void reset() {
        stop();
        state=IDLE;
    }

    /** Returns true until the end of a stream claimed on DOWN. */
    boolean route(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){ reset();return false; }
        if(state==IDLE)return false;
        boolean end=action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL;
        try {
            if(state==DISCARDED)return true;
            if(action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN ||
                    action==MotionEvent.ACTION_POINTER_UP || event.getPointerCount()!=1 ||
                    event.getPointerId(0)!=pointer || !current() ||
                    action==MotionEvent.ACTION_UP && (event.getFlags()&MotionEvent.FLAG_CANCELED)!=0) {
                discard();return true;
            }
            if(state==FORWARDED) {
                frame.toGboard(event);
                return true;
            }
            if(action!=MotionEvent.ACTION_MOVE && action!=MotionEvent.ACTION_UP)return true;
            int want=steps;
            // Follow the final position even when both directions are batched.
            // Cross a slightly different threshold on the way back so finger
            // jitter cannot repeatedly delete and reinsert a word.
            for(int i=0;i<=event.getHistorySize();i++) {
                boolean last=i==event.getHistorySize();
                float x=last?event.getX():event.getHistoricalX(i);
                float y=last?event.getY():event.getHistoricalY(i);
                float left=down.getX()-x, dy=Math.abs(y-down.getY());
                if(!Float.isFinite(x) || !Float.isFinite(y) || (state==PENDING && (x<0 || x>width)) ||
                        dy>vertical || state==PENDING && left< -Math.max(2*slop,first*.8f)) {
                    discard();return true;
                }
                if(state==PENDING && dy>2*slop && dy>left){ discard();return true; }
                if(state==PENDING && (Math.abs(left)>slop*1.5f || dy>slop*1.5f))frame.removeCallbacks(hold);
                if(state==PENDING && left>=first) {
                    if(dy>left*.76f) { discard();return true; }
                    frame.removeCallbacks(hold);
                    state=DRAG;
                    Glide.clearPrevious();
                }
                if(state==DRAG) {
                    left=dragDistance(left);
                    while(want<PhraseBreaks.LIMIT && left>=first+want*stride)want++;
                    while(want>0 && left<first+(want-1)*stride-hysteresis)want--;
                }
            }
            if(state==DRAG && want!=steps) {
                SoftCommit.EraseSession live=session;
                int before=live.next;
                if(!connection.moveErase(ime,live,want) || live!=session) { discard();return true; }
                if(live.next!=before)frame.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                // The first read reveals how many complete units are available.
                dragDistance(down.getX()-event.getX());
                steps=live.next;
            } else if(end && state==PENDING && Math.abs(event.getX()-down.getX())<=slop*1.75f
                    && Math.abs(event.getY()-down.getY())<=slop*1.75f) {
                // Forward a tap at its actual key, never on a neighbouring letter.
                if(!connection.samePress(ime,session)) { discard();return true; }
                state=FORWARDED;
                frame.toGboard(down);
                if(!current()) { discard();return true; }
                MotionEvent up=MotionEvent.obtainNoHistory(event);
                try {
                    up.setLocation(down.getX(),down.getY());
                    frame.toGboard(up);
                } finally { up.recycle(); }
            }
            return true;
        } catch(RuntimeException invalidated) {
            // Never retry a destructive operation and never log editor text.
            discard();
            return true;
        } finally {
            if(end) { frame.removeCallbacks(hold);release();state=IDLE; }
        }
    }
}
