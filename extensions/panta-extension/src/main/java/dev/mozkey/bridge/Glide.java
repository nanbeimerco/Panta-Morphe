package dev.mozkey.bridge;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;
import android.view.inputmethod.EditorInfo;
import android.inputmethodservice.InputMethodService;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Glide (swipe) input on the Japanese romaji QWERTY keys, decoded by Sumire
 * (KazumaProject/JapaneseKeyboard, MIT): libsumire.so and its models in assets/mozkey/glide/.
 *
 * A touch that starts on a letter key goes to Gboard as usual; once it travels far enough it is
 * taken back from Gboard (a cancel) and becomes a glide. While it moves, the strip shows, faint,
 * the reading a release would type (the model reads the whole path again and again; what it
 * settles on often differs from the keys crossed, rightly). On release the reading is typed into
 * Gboard once, as romaji key taps, so the sentence, live conversion and candidates are Gboard's
 * and Mozkey's own. Resting a beat on Backspace deletes the preview's last character and the
 * glide goes on; released off the keyboard, nothing is typed.
 */
final class Glide {
    private static final String TAG = "MozkeyBridge";
    private static final String ASSET_LIB = "mozkey/libsumire.so";
    private static final String ASSET_SGM = "mozkey/glide/sumire_glide_v1.sgm";
    private static final String ASSET_SLM = "mozkey/glide/sumire_kana_v1.slm";
    private static final long DECODE_EVERY_MS = 90;
    private static final long BS_FIRST_MS = 450;
    private static final long BS_REPEAT_MS = 380;
    private static final long TRAIL_MS = 300;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    private static native long nativeCreate(byte[] sgm, byte[] slm);
    private static native void nativeSetLayout(long handle, float[] coords, byte[] mask);
    private static native String[] nativeDecode(long handle, float[] packed, int topK);

    private static volatile long handle;
    private static volatile boolean loading, failed;

    private static Frame frame;
    private static View gboard;
    private static Overlay overlay;

    // ---- keys (wrapper coordinates: the key views, which reach past the key as drawn)
    private static final Map<Character, RectF> keys = new HashMap<>();
    private static RectF backspace;
    private static boolean deleteKeyRecognized;
    private static final RectF letters = new RectF();
    private static String layoutKey = "";
    private static String lastKeysTrace = "";
    private static View sampleKey;                       // a letter key view, to measure the drawn key
    private static final RectF drawnInset = new RectF();  // view edge to drawn key, per side
    private static float drawnRadius = -1;
    private static String measuredFor = "";

    // ---- touch
    private static final int IDLE = 0, TRACK = 1, GLIDE = 2, SWALLOW = 3;
    /**
     * Treat brief movement as tap drift unless the path traversed several keys.
     * A second finger within this interval still means two-finger typing.
     */
    private static final long SHORT_GLIDE_MS = 150;
    private static int state = IDLE;
    private static float downX, downY;
    private static long tBase;              // event times are kept relative to the touch's start
    private static boolean injecting;
    // Only the active stroke may deliver delayed input. A restarted connection
    // may reuse the same EditorInfo and a new keyboard may reuse the same IME.
    private static TouchTarget gesture;

    private static final class TouchTarget {
        final Frame keyboard = frame;
        final View board = gboard;
        final InputMethodService ime;
        final EditorInfo field;
        final InputConnection connection;
        final int fieldId, inputType;
        final char first;
        final RectF bounds;

        TouchTarget(InputMethodService ime, EditorInfo field, char first) {
            this.ime = ime;
            this.field = field;
            this.fieldId = field.fieldId;
            this.inputType = field.inputType;
            this.connection = ime.getCurrentInputConnection();
            this.first = first;
            this.bounds = new RectF(keys.get(first));
        }

        boolean current() {
            return this == gesture && keyboard != null && frame == keyboard && gboard == board
                    && keyboard.isShown() && ime == SegmentStrip.service()
                    && field == ime.getCurrentInputEditorInfo() && fieldId == field.fieldId
                    && inputType == field.inputType && EditorPolicy.interactive(ime)
                    && connection != null && connection == ime.getCurrentInputConnection();
        }
    }

    // ---- glide
    private static final List<float[]> seg = new ArrayList<>();      // {x, y, t} of this part
    private static final List<float[]> trail = new ArrayList<>();
    private static String committed = "";   // the reading of parts before Backspace rests
    private static String live = "";        // this part's reading, as a release would type it
    private static boolean decodeBusy;
    private static long lastDecodeAt;
    private static int generation;
    private static boolean inBs, cancelZone;
    private static long bsEnterAt, bsNextAt;
    private static String bsBase;           // the reading before the finger went for Backspace
    private static boolean bsTouched;       // Backspace deleted something in this rest
    private static boolean waitLetter;      // after a rest on Backspace: a new part starts on a letter
    private static int bsCount;             // Backspace rests in this glide (records: its parts)
    private static float[] lastCoords = new float[27 * 2];  // the layout Sumire has (records)
    private static byte[] lastMask = new byte[27];

    private Glide() {}

    // ------------------------------------------------------------------ hooks

    /** The wrapper over Gboard's view: hands touches to the glide first. */
    static final class Frame extends FrameLayout {
        private final PhraseSwipe erase = new PhraseSwipe(this);
        private int lesson; // target ID only, never keep a dismissed activity alive
        private boolean swallowing;

        // Route touches only while the optional lesson owns its exact target.
        // Let the language switch and the keyboard picker keep working.
        private boolean teaching(MotionEvent ev) {
            int a=ev.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN){lesson=0;swallowing=false;}
            if(!swallowing && a!=MotionEvent.ACTION_DOWN)return false;
            TapCoach now=TapCoach.current(SegmentStrip.service());
            boolean held=swallowing;
            if(held && (now==null || lesson!=now.targetId())){
                // Do not deliver the remainder of a cancelled gesture to the next editor.
                lesson=0;
                if(a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_CANCEL)swallowing=false;
                return true;
            }
            if(now==null)return false;
            if(a==MotionEvent.ACTION_DOWN || a==MotionEvent.ACTION_POINTER_DOWN){
                if(!scanKeys() || !japanese() || !romaji() || !qwertyOrder()){
                    now.layoutHelp();return held;
                }
                int i=ev.getActionIndex();
                float x=ev.getX(i),y=ev.getY(i);
                if(SegmentStrip.onStrip(x,y) || letterAt(x,y)==0 && !onNumberRow(x,y))return held;
                int id=now.targetId();
                if(now.down(ev,keys,getResources().getDisplayMetrics().density)){
                    lesson=id;swallowing=true;return true;
                }
                return held;
            }
            now.finishContact(ev);
            if(a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_CANCEL){lesson=0;swallowing=false;}
            return true;
        }

        @Override
        protected void onDetachedFromWindow() {
            lesson=0;swallowing=false;
            erase.reset();
            super.onDetachedFromWindow();
        }

        Frame(Context c) {
            super(c);
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != VISIBLE) {
                lesson=0;swallowing=false;
                if (erase != null) erase.stop();
                SoftCommit.qwertyKey(null, false);
                if (this == frame) {
                    LiveTyping.end();
                    clearPrevious();
                    gesture = null;
                    main.removeCallbacks(TICK);
                    ++generation;
                    state = IDLE;
                }
                SegmentStrip.invalidatePick();
            }
            TutorialNotice.window(visibility == VISIBLE);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (injecting) return super.dispatchTouchEvent(ev);
            if(teaching(ev))return true;
            GlassLayer.touch(ev);
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && !SegmentStrip.onStrip(ev.getX(), ev.getY())) {
                SegmentStrip.invalidatePick();
                TutorialNotice.typed();
            }
            return FitKeyboard.active() ? FitKeyboard.onTouch(ev) : pass(ev);
        }

        /** A touch on Gboard's own keys: Enter swipe, long presses and glides first, then Gboard. */
        boolean pass(MotionEvent ev) {
            boolean swiped;
            try {
                swiped = EnterSwipe.onTouch(ev);
            } catch (Throwable t) {
                Log.e(TAG, "enter swipe touch", t);
                swiped = false;
            }
            if (swiped) return true;
            if (erase.route(ev)) return true;
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) SoftCommit.newTouch();
            int action = ev.getActionMasked();
            scannedKeys = false;
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                int idx = ev.getActionIndex();
                float x = ev.getX(idx), y = ev.getY(idx);
                if (!SegmentStrip.onStrip(x, y)) {
                    try {
                        classifyKey(x, y);
                        if (action == MotionEvent.ACTION_DOWN && this == frame &&
                                scannedKeys &&
                                deleteKeyRecognized && backspace.contains(x,y) &&
                                erase.start(ev,keyWidth(),keyHeight())) {
                            state = IDLE;
                            gesture = null;
                            return true;
                        }
                    } catch (RuntimeException unavailable) {
                        SoftCommit.qwertyKey(null, false);
                    }
                }
            } else if (action == MotionEvent.ACTION_CANCEL) SoftCommit.qwertyKey(null, false);
            boolean held;
            try {
                held = LongPress.onTouch(ev);
            } catch (Throwable t) {
                Log.e(TAG, "long press touch", t);
                held = false;
            }
            if (held) {
                SoftCommit.qwertyKey(null, false);
                return true;
            }
            boolean mine;
            try {
                mine = onTouch(ev);
            } catch (Throwable t) {
                Log.e(TAG, "glide touch", t);
                state = IDLE;
                mine = false;
            }
            if (mine) SoftCommit.qwertyKey(null, false);
            return mine || super.dispatchTouchEvent(ev);
        }

        boolean toGboard(MotionEvent ev) {
            return super.dispatchTouchEvent(ev);
        }
    }

    /** Called when the strip wraps Gboard's view. */
    static void attach(Frame f, View gboardView) {
        if (frame != f || gboard != gboardView) {
            if (frame != null) frame.erase.stop();
            clearPrevious();
            gesture = null;
            main.removeCallbacks(TICK);
            ++generation;
            state = IDLE;
        }
        frame = f;
        gboard = gboardView;
        EnterSwipe.attach(f, gboardView);
        LongPress.attach(f, gboardView);
        if (InputMode.simple()) return;  // it types through Mozkey
        if (!DataAssets.hasAsset(f.getContext(), ASSET_SGM)) return;  // built without glide
        if (overlay == null || overlay.getContext() != f.getContext()) overlay = new Overlay(f.getContext());
        if (overlay.getParent() instanceof ViewGroup) ((ViewGroup) overlay.getParent()).removeView(overlay);
        f.addView(overlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        load(f.getContext().getApplicationContext() != null ? f.getContext().getApplicationContext() : f.getContext());
        showIdle();
    }

    /** A long-press popup took this touch: a glide may not start from it. */
    static void dropTouch() {
        if (state == TRACK) { state = IDLE; gesture = null; }
    }

    /** Settings changed: the prompt shows or goes. */
    static void onSettingsChanged() {
        main.post(() -> {
            pairStep = 0;
            lastGlide = null;
            if (frame != null && state == IDLE) showIdle();
        });
    }

    /** Between glides: the prompt in prompt mode, else the sentence. */
    private static void showIdle() {
        if (frame != null && GlideLog.promptMode(frame.getContext())) {
            Context ctx = frame.getContext();
            String text = promptReading(ctx);
            if (GlideLog.pairMode(ctx)) {
                String[] parts = GlideLog.pairParts(GlideLog.prompt(ctx));
                text = pairStep == 0 ? "［" + parts[0] + "］" + parts[1] : parts[0] + "［" + parts[1] + "］";
            }
            SegmentStrip.glidePreview("お題 " + GlideLog.promptNumber(ctx) + "/" + GlideLog.promptCount(ctx)
                + "　" + text);
        } else {
            SegmentStrip.glidePreview(null);
        }
    }

    private static String promptReading(Context ctx) {
        String p = GlideLog.prompt(ctx);
        if (GlideLog.pairMode(ctx)) return GlideLog.pairParts(p)[pairStep];
        return p.substring(p.indexOf(':') + 1);
    }

    private static void load(Context ctx) {
        if (handle != 0 || loading || failed) return;
        loading = true;
        worker.execute(() -> {
            try {
                if (DataAssets.hasAsset(ctx, ASSET_LIB)) {
                    // Local test builds carry the library as an asset.
                    File lib = DataAssets.extractAsset(ctx, ASSET_LIB, new File(DataAssets.dataDir(ctx), "libsumire.so"));
                    System.load(lib.getAbsolutePath());
                } else {
                    System.loadLibrary("sumire");  // lib/arm64-v8a/ (MozkeyNativeLibsResourcePatch)
                }
                long h = nativeCreate(readAsset(ctx, ASSET_SGM), readAsset(ctx, ASSET_SLM));
                if (h == 0) throw new IllegalStateException("nativeCreate failed");
                handle = h;
                MozkeyBridge.trace("glide engine loaded");
            } catch (Throwable t) {
                failed = true;
                Log.e(TAG, "glide engine", t);
                MozkeyBridge.trace("glide engine failed " + t);
            } finally {
                loading = false;
            }
        });
    }

    private static byte[] readAsset(Context ctx, String path) throws Exception {
        try (InputStream in = ctx.getAssets().open(path)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(1 << 20);
            byte[] b = new byte[1 << 16];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------------ touch

    // Android may batch most of a quick curve into the first MOVE or final
    // UP. Consume those samples once, in timestamp order, even while tracking.
    private static void history(MotionEvent ev) {
        for(int i=0;i<ev.getHistorySize();i++) {
            float x=ev.getHistoricalX(i),y=ev.getHistoricalY(i);
            long time=ev.getHistoricalEventTime(i);
            if (time<tBase) continue;
            if (state==TRACK) {
                seg.add(new float[]{x,y,time-tBase});
                if (Math.hypot(x-downX,y-downY)>=keyWidth()*.6f) startGlide(ev);
            } else if (state==GLIDE) move(x,y,time);
        }
    }

    // Called on DOWN once the native decoder is ready. This is also the
    // boundary used by the host tests, which have no Android native decoder.
    static void beginTrack(float x, float y, long t) {
        // Docked only for now: floating keys can sit in a window of their own.
        InputMethodService ime = SegmentStrip.service();
        if (SegmentStrip.keyboardTop() < 0 || !EditorPolicy.interactive(ime)
                || !glideEnabled(frame.getContext(), gboardPref(GBOARD_GLIDE))
                || !japanese() || (!scannedKeys && !scanKeys()) || !romaji()) return;
        char first = letterAt(x, y);
        if (first == 0) return;
        gesture = new TouchTarget(ime, ime.getCurrentInputEditorInfo(), first);
        if (gesture.connection == null) { gesture = null; return; }
        state = TRACK;
        downX = x;
        downY = y;
        tBase = t;
        seg.clear();
        trail.clear();
        seg.add(new float[] {x, y, 0});
    }

    private static boolean onTouch(MotionEvent ev) {
        if (overlay == null) return false;
        int action = ev.getActionMasked();
        float x = ev.getX(), y = ev.getY();
        long t = ev.getEventTime();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                state = IDLE;
                gesture = null;
                if (handle != 0) beginTrack(x, y, t);
                return false;
            }
            case MotionEvent.ACTION_MOVE:
                if (state == SWALLOW) return true;
                if (state==TRACK || state==GLIDE) history(ev);
                if (state == TRACK) {
                    seg.add(new float[] {x, y, t - tBase});
                    if (Math.hypot(x - downX, y - downY) < keyWidth() * 0.6f) return false;
                    startGlide(ev);
                    return true;
                }
                if (state == GLIDE) {
                    move(x, y, t);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (state == TRACK) { state = IDLE; gesture = null; }
                if (state == GLIDE && t - tBase < SHORT_GLIDE_MS && bsCount == 0) {
                    // Typing with two fingers, not a glide: the first finger's key, then this one's.
                    int i = ev.getActionIndex();
                    asTaps(new float[] {downX, downY}, new float[] {ev.getX(i), ev.getY(i)}, "second finger");
                    state = SWALLOW;  // the rest of this touch is spent
                    return true;
                }
                return state == GLIDE || state == SWALLOW;
            case MotionEvent.ACTION_POINTER_UP:
                return state == GLIDE || state == SWALLOW;
            case MotionEvent.ACTION_UP: {
                if (state==TRACK || state==GLIDE) history(ev);
                int s = state;
                if (s==GLIDE && !inBs && !waitLetter && !seg.isEmpty()) {
                    float[] end=seg.get(seg.size()-1);
                    if (end[0]!=x || end[1]!=y) move(x,y,t);
                }
                state = IDLE;
                if (s == GLIDE) {
                    int mode=bsCount==0 && !cancelZone ?
                            StrokeIntent.classify(seg,t-tBase,keyWidth(),keyHeight()) : StrokeIntent.SEND;
                    if(mode==StrokeIntent.TAP)asTaps(new float[]{downX,downY},null,"tap drift");
                    else finish(false,mode==StrokeIntent.OFFER);
                    return true;
                }
                if (s == TRACK) gesture = null;
                return s == SWALLOW;
            }
            case MotionEvent.ACTION_CANCEL: {
                int s = state;
                state = IDLE;
                gesture = null;
                if (s == GLIDE) finish(true,false);
                return s == GLIDE || s == SWALLOW;
            }
            default:
                return state == GLIDE || state == SWALLOW;
        }
    }

    /**
     * Not a glide after all: drops it (Gboard had its touch cancelled) and taps the keys under
     * [first] and [second] (null: none) instead.
     */
    private static void asTaps(float[] first, float[] second, String why) {
        main.removeCallbacks(TICK);
        final int gen = ++generation;
        final TouchTarget target = gesture;
        MozkeyBridge.trace("glide -> taps (" + why + ")");
        reset();
        List<RectF> taps = new ArrayList<>();
        taps.add(new RectF(first[0], first[1], first[0], first[1]));
        if (second != null) taps.add(new RectF(second[0], second[1], second[0], second[1]));
        main.post(() -> {
            if (target == null || gen != generation || target != gesture) return;
            try {
                if (!target.current() || !japanese() || !scanKeys() || !romaji()
                        || !target.bounds.equals(keys.get(target.first))) return;
                tapAll(taps, target);
            } finally {
                if (gesture == target) gesture = null;
            }
        });
    }

    private static void startGlide(MotionEvent ev) {
        LiveTyping.leave();
        MotionEvent c = MotionEvent.obtain(ev);
        c.setAction(MotionEvent.ACTION_CANCEL);
        frame.toGboard(c);
        c.recycle();
        state = GLIDE;
        generation++;
        committed = "";
        live = "";
        bsBase = null;
        inBs = cancelZone = waitLetter = false;
        bsCount = 0;
        decodeBusy = false;
        lastDecodeAt = 0;
        for (float[] p : seg) trail.add(p);
        showPreview();
        overlay.invalidate();
        requestDecode();
        main.removeCallbacks(TICK);
        main.post(TICK);
    }

    private static void showPreview() {
        if (frame != null && GlideLog.promptMode(frame.getContext())) {
            SegmentStrip.glidePreview(promptReading(frame.getContext()) + " ← " + committed + live);
            return;
        }
        SegmentStrip.glidePreview(committed + live);
    }

    private static void move(float x, float y, long t) {
        trail.add(new float[] {x, y, t - tBase});
        boolean out = y < letters.top - keyHeight() * 1.3f || y > frame.getHeight() + keyHeight()
            || x < letters.left - keyWidth() || x > letters.right + keyWidth();
        if (out != cancelZone) {
            cancelZone = out;
            overlay.invalidate();
        }
        boolean bs = backspace != null && backspace.contains(x, y);
        if (bs && !inBs) enterBs(t);
        else if (!bs && inBs) leaveBs();
        if (inBs) {
            checkBs(t);
            return;
        }
        if (waitLetter) {
            if (letterAt(x, y) == 0) return;
            waitLetter = false;
            seg.clear();
            live = "";
        }
        seg.add(new float[] {x, y, t - tBase});
        if (t - lastDecodeAt >= DECODE_EVERY_MS) requestDecode();
    }

    /**
     * The finger reached Backspace: read the path again up to where it turned for Backspace,
     * so keys only crossed on the way are not part of what gets deleted from.
     */
    private static void enterBs(long t) {
        bsCount++;
        inBs = true;
        bsTouched = false;
        bsEnterAt = t;
        bsNextAt = t + BS_FIRST_MS;
        bsBase = null;
        overlay.invalidate();
        final String before = committed;
        if (waitLetter) {  // nothing glided since the last rest
            bsBase = before;
            return;
        }
        List<float[]> part = new ArrayList<>(seg.subList(0, cutBeforeBs()));
        if (part.size() < 2) {
            bsBase = part.isEmpty() ? before : before + live;
            return;
        }
        final int gen = generation;
        final float[] packed = pack(part);
        worker.execute(() -> {
            String[] rows = decode(packed, 1);
            main.post(() -> {
                if (gen != generation || !inBs) return;
                bsBase = before + best(rows);
                committed = before;
                live = best(rows);
                showPreview();
            });
        });
    }

    /** Where the path turned last before it went straight for Backspace. */
    private static int cutBeforeBs() {
        int n = seg.size();
        if (n < 4) return n;
        float[] e = seg.get(n - 1);
        double heading = Math.atan2(e[1] - seg.get(n - 3)[1], e[0] - seg.get(n - 3)[0]);
        for (int i = n - 3; i >= 1; i--) {
            float[] a = seg.get(i - 1), b = seg.get(i);
            if (Math.hypot(b[0] - a[0], b[1] - a[1]) < 1) continue;
            double h = Math.atan2(b[1] - a[1], b[0] - a[0]);
            double d = Math.abs(Math.atan2(Math.sin(h - heading), Math.cos(h - heading)));
            if (d > Math.toRadians(40)) return i + 1;
        }
        return n;
    }

    /**
     * A beat on Backspace: the preview's last character goes. With nothing in the preview, the
     * sentence's last character goes instead (a Backspace tap).
     */
    private static void checkBs(long t) {
        if (!inBs || t < bsNextAt || bsBase == null || gesture == null || !gesture.current()) return;
        bsNextAt = t + BS_REPEAT_MS;
        if (bsBase.isEmpty()) {
            tapBackspace(1);
        } else {
            bsBase = bsBase.substring(0, bsBase.offsetByCodePoints(bsBase.length(), -1));
        }
        committed = bsBase;
        live = "";
        seg.clear();
        bsTouched = true;
        waitLetter = true;
        showPreview();
        overlay.bsPulse(SystemClock.uptimeMillis());
        overlay.invalidate();
    }

    private static void leaveBs() {
        inBs = false;
        overlay.invalidate();
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            if (state != GLIDE) return;
            if (inBs) checkBs(SystemClock.uptimeMillis());
            overlay.invalidate();
            main.postDelayed(this, 16);
        }
    };

    // ------------------------------------------------------------------ decoding

    /** While the finger moves: the whole read, as a release would make it, for the preview. */
    private static void requestDecode() {
        if (decodeBusy || seg.size() < 2 || handle == 0) return;
        decodeBusy = true;
        lastDecodeAt = SystemClock.uptimeMillis();
        final int gen = generation;
        final float[] packed = pack(seg);
        worker.execute(() -> {
            long t0 = SystemClock.uptimeMillis();
            String[] rows = decode(packed, 1);
            final long took = SystemClock.uptimeMillis() - t0;
            main.post(() -> {
                decodeBusy = false;
                if (took > slowest) {
                    slowest = took;
                    MozkeyBridge.trace("glide decode " + took + " ms, " + packed.length / 3 + " points");
                }
                if (gen != generation || state != GLIDE || inBs || waitLetter) return;
                live = best(rows);
                showPreview();
            });
        });
    }

    private static long slowest;

    private static String[] decode(float[] packed, int topK) {
        long h = handle;
        if (h == 0 || packed.length < 6) return new String[0];
        synchronized (Glide.class) {
            return nativeDecode(h, packed, topK);
        }
    }

    /** Sumire's best readings reranked with Mozc (tuned on recorded glides: glide_eval.py rerank). */
    private static final int RERANK_TOP = 8;
    private static final double RERANK_LM = 0.5;      // weight of Sumire's kana LM (its CTC score keeps 1)
    private static final double RERANK_MOZC = 1e-3;   // per unit of Mozc conversion cost
    private static final double RERANK_UNCONVERTED = 30;

    /**
     * The reading to type: the best of Sumire's rows by ctc + a*lm - b*mozc, where mozc is the cost
     * Mozc adds converting the reading after [context]. Runs on the worker; Sumire's own best when
     * Mozc cannot answer.
     */
    private static String rerank(String[] rows, String context) {
        List<String> readings = new ArrayList<>();
        List<double[]> scores = new ArrayList<>();
        for (String r : rows) {
            if (r.startsWith("#")) continue;
            String[] f = r.split("\t");
            if (f.length < 4 || f[0].isEmpty()) continue;
            try {
                scores.add(new double[] {Double.parseDouble(f[2]), Double.parseDouble(f[3])});
            } catch (NumberFormatException e) {
                continue;
            }
            readings.add(f[0]);
        }
        if (readings.size() < 2) return best(rows);
        long t0 = System.nanoTime();
        String[] lines = MozkeyBridge.readingCosts(context, readings).split("\n");
        if (lines.length < readings.size() + 1) return best(rows);
        long base = costOf(lines[0]);
        int pick = 0;
        double top = -Double.MAX_VALUE;
        for (int i = 0; i < readings.size(); i++) {
            long c = costOf(lines[i + 1]);
            double mozc = c >= 0 && base >= 0 ? (c - base) * RERANK_MOZC : RERANK_UNCONVERTED;
            double s = scores.get(i)[0] + RERANK_LM * scores.get(i)[1] - mozc;
            if (s > top) {
                top = s;
                pick = i;
            }
        }
        MozkeyBridge.trace("glide rerank " + (System.nanoTime() - t0) / 1000000 + " ms, pick " + pick);
        return readings.get(pick);
    }

    private static long costOf(String line) {
        int tab = line.indexOf('\t');
        try {
            return Long.parseLong(tab < 0 ? line : line.substring(0, tab));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String best(String[] rows) {
        for (String r : rows) {
            if (r.startsWith("#")) continue;
            int tab = r.indexOf('\t');
            String k = tab >= 0 ? r.substring(0, tab) : r;
            if (!k.isEmpty()) return k;
        }
        return "";
    }

    /** Points as Sumire wants them: [x, y, dt] normalized to the letter keys' bounds. */
    private static float[] pack(List<float[]> pts) {
        float w = Math.max(1f, letters.width()), h = Math.max(1f, letters.height());
        float[] out = new float[pts.size() * 3];
        float prev = pts.isEmpty() ? 0 : pts.get(0)[2];
        for (int i = 0; i < pts.size(); i++) {
            float[] p = pts.get(i);
            out[i * 3] = clamp((p[0] - letters.left) / w, -0.15f, 1.15f);
            out[i * 3 + 1] = clamp((p[1] - letters.top) / h, -0.15f, 1.15f);
            out[i * 3 + 2] = i == 0 ? 0 : clamp(p[2] - prev, 0, 500);
            prev = p[2];
        }
        return out;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ------------------------------------------------------------------ release

    /** Released: the reading goes into the sentence, once; off the keyboard, nothing does. */
    private static void finish(boolean cancelled,boolean tentative) {
        main.removeCallbacks(TICK);
        final int gen = ++generation;
        final TouchTarget target = gesture;
        if (cancelled || cancelZone || target == null || !target.current()) {
            gesture = null;
            MozkeyBridge.trace("glide cancelled");
            reset();
            return;
        }
        final String before = committed;
        final float[] packed = !waitLetter && seg.size() >= 2 ? pack(seg) : null;
        inBs = false;
        // The base decoder is an input method. Evaluation
        // and rewriting a previous glide require a prediction-capable field.
        final boolean predictions = QwertyInput.safe(target.field);
        final boolean logging = predictions && GlideLog.on();
        final Context ctx = frame.getContext();
        final boolean prompt = predictions && GlideLog.promptMode(ctx);
        final String label = prompt ? promptReading(ctx) : null;
        final boolean pairSecond = prompt && GlideLog.pairMode(ctx) && pairStep == 1;
        // The previous glide, when it is still the end of the sentence: this one may correct it.
        Last previous=lastGlide;
        final Last last=previous!=null && previous.field.get()==target.field ? previous : null;
        lastGlide = null;
        final boolean rerankOn = Settings.bool(ctx, Settings.GLIDE_RERANK, true);
        final int strokeEpoch = SegmentStrip.glideEpoch();
        final InputMethodService ime = SegmentStrip.service();
        final QwertyCorrection predictor = prompt || !before.isEmpty() || bsCount != 0
                ? null : QwertyInput.predictor(ime);
        // Two-part prompts measure the joint reading whatever the setting says.
        final boolean jointOn = predictions && (Settings.bool(ctx, Settings.GLIDE_JOINT, false) || pairSecond);
        final String context = prompt ? (pairSecond && last != null ? last.ctx + last.typed : "")
            : SegmentStrip.currentReading();
        final boolean lite=Settings.bool(ctx,Settings.QWERTY_LITE,false);
        final boolean full=!lite;
        final boolean reviewOn=full && Settings.bool(ctx,Settings.QWERTY_GLIDE_REVIEW,true);
        if(tentative && !prompt && (!reviewOn || predictor==null)) {
            asTaps(new float[]{downX,downY},null,"short stroke review off");
            return;
        }
        final boolean canJoin = (!tentative || prompt) && jointOn && last != null && before.isEmpty() && packed != null
            && context.equals(last.ctx + last.typed);
        final float[] coords = lastCoords.clone();
        final byte[] mask = lastMask.clone();
        final int parts = bsCount + 1;
        worker.execute(() -> {
            String[] rows = packed != null ? decode(packed, RERANK_TOP) : new String[0];
            final String pick = packed == null ? "" : rerankOn ? rerank(rows, context + before) : best(rows);
            final String[] joined = canJoin ? joint(last.ctx, last.rows, last.typed, rows, pick) : null;
            GlideAlternatives review=reviewOn && predictor!=null && joined==null && !pick.isEmpty()
                    ? new GlideAlternatives() : null;
            final QwertyCorrection.Match proposal=joined==null
                    ? JapaneseGlide.predict(predictor,pick,rows,packed,coords,full,review) : null;
            final String suggestion=review!=null
                    ? review.suggest(pick,packed,proposal) : null;
            final BriefPaths.Plan brief=review!=null
                    ? BriefPaths.plan(review.shortTrace,pick,packed,suggestion==null ? proposal
                        : JapaneseGlide.append(pick,proposal,suggestion)) : null;
            main.post(() -> {
                if (gen != generation) return;
                if (gesture != target) {
                    if (state == IDLE) reset();
                    return;
                }
                // Both the touch owner and the live sentence must still
                // match before a delayed joint decode can send backspaces.
                boolean valid = target.current() && japanese() && romaji()
                        && (prompt || currentDraft(strokeEpoch,context));
                gesture = null;
                if (!valid) {
                    reset();
                    return;
                }
                if(tentative && !prompt) {
                    reset();
                    QwertyCorrection.Match offered=suggestion==null ? proposal
                            : JapaneseGlide.append(pick,proposal,suggestion);
                    if(brief!=null)offered=brief.apply(pick,offered);
                    offerQuick(strokeEpoch,context,predictor,pick,offered);
                    return;
                }
                String prev = joined != null ? joined[0] : null;
                String next = joined != null ? joined[1] : pick;
                String reading = before + next;
                MozkeyBridge.trace("glide -> " + reading.length() + " chars"
                    + (joined != null ? ", joint " + (prev.equals(last.typed) ? "kept" : "fixed") : ""));
                int id = 0;
                if (logging && packed != null) {
                    id = GlideLog.glide(prompt ? "prompt" : "natural", label, context, coords, mask, packed, rows,
                        reading, parts);
                    if (joined != null) GlideLog.joint(last.id, id, last.ctx, last.typed, prev, pick, next);
                }
                String ctxAfter = (joined!=null ? last.ctx + prev : context);
                if (predictions && packed != null && before.isEmpty() && (!next.isEmpty() || prompt)) lastGlide = new Last(ctxAfter, next, rows, id, target.field);
                if (prompt) {
                    // Nothing goes into the editor: the result shows, then the next prompt.
                    reset();
                    if (GlideLog.pairMode(ctx) && pairStep == 0) {
                        pairStep = 1;
                        boolean ok = reading.equals(label);
                        SegmentStrip.glidePreview((ok ? "○ " : "× ") + reading + "　→ 続けて後半");
                        final int shown = generation;
                        main.postDelayed(() -> {
                            if (shown == generation && state == IDLE) showIdle();
                        }, 600);
                        return;
                    }
                    String shownText;
                    boolean ok;
                    if (pairSecond) {
                        String[] want = GlideLog.pairParts(GlideLog.prompt(ctx));
                        String p1 = prev != null ? prev : last != null ? last.typed : "";
                        ok = p1.equals(want[0]) && reading.equals(want[1]);
                        shownText = p1 + "｜" + reading + (ok ? "" : "　→ " + want[0] + "｜" + want[1])
                            + (prev != null && !prev.equals(last.typed) ? "（前半を修正）" : "");
                        pairStep = 0;
                        lastGlide = null;
                    } else {
                        ok = reading.equals(label);
                        shownText = reading + (ok ? "" : "　→ " + label);
                        lastGlide = null;
                    }
                    SegmentStrip.glidePreview((ok ? "○ " : "× ") + shownText);
                    GlideLog.nextPrompt(ctx);
                    final int shown = generation;
                    main.postDelayed(() -> {
                        if (shown == generation && state == IDLE) showIdle();
                    }, ok ? 700 : 1800);
                    return;
                }
                reset();  // the strip shows the sentence again; the reading follows as typed
                if (prev != null && !prev.equals(last.typed)) {
                    // The previous glide read better another way with this one after it: retype it.
                    tapBackspace(last.typed.length());
                    type(prev + reading);
                } else if (!reading.isEmpty()) {
                    if (predictor!=null && lite!=Settings.bool(ime,Settings.QWERTY_LITE,false)) {

                        type(reading);
                        return;
                    }
                    typePrediction(reading,context,predictor,proposal,suggestion,brief);
                } else if (proposal!=null) {
                    offerEmpty(strokeEpoch,context,predictor,proposal);
                }
            });
        });
    }

    static void offerEmpty(int epoch, String context, QwertyCorrection predictor,
                           QwertyCorrection.Match proposal) {
        showManual(epoch,context,predictor,StrokeIntent.quickChoices(null,proposal),false);
    }

    private static boolean reviewing(InputMethodService ime) {
        return ime!=null && Settings.bool(ime,Settings.QWERTY_GLIDE_REVIEW,true) &&
                !Settings.bool(ime,Settings.QWERTY_LITE,false);
    }

    static void offerQuick(int epoch,String context,QwertyCorrection predictor,String raw,
                           QwertyCorrection.Match match) {
        InputMethodService ime=SegmentStrip.service();
        if(!reviewing(ime))return;
        String[] choices=StrokeIntent.quickChoices(raw,match);
        showManual(epoch,context,predictor,choices,true);
    }

    private static void showManual(int epoch,String context,QwertyCorrection predictor,
                            String[] proposal,boolean quick) {
        InputMethodService ime=SegmentStrip.service();
        if (proposal==null || predictor==null || QwertyInput.predictor(ime)!=predictor ||
                !context.equals(SegmentStrip.currentReading())) return;
        final EditorInfo source=ime.getCurrentInputEditorInfo();
        final int gen=generation;
        SegmentStrip.offerGlide(epoch,proposal,value -> {
            if (frame==null || ime!=SegmentStrip.service() || gen!=generation || quick && !reviewing(ime) ||
                    source!=ime.getCurrentInputEditorInfo() || QwertyInput.predictor(ime)!=predictor ||
                    !context.equals(SegmentStrip.currentReading()) || !japanese() ||
                    !glideEnabled(ime,gboardPref(GBOARD_GLIDE)) || !scanKeys() || !romaji()) return;
            StringBuilder shown=new StringBuilder();
            for (String[] part:SegmentStrip.shown()) shown.append(part[0]);
            lastGlide=null;
            SoftCommit.qwertyGlide(context+value,null,shown.toString());
            type(value);
        });
    }

    static boolean glideEnabled(Context ctx, boolean system) {
        String mode = Settings.string(ctx, Settings.GLIDE_MODE, "follow");
        return "on".equals(mode) || (!"off".equals(mode) && system);
    }

    /** Preserve Sumire and Mozc unless a clear shape was found in the opt-in auto mode. */
    static void typePrediction(String reading, String context, QwertyCorrection predictor,
                               QwertyCorrection.Match proposal) {
        typePrediction(reading,context,predictor,proposal,null,null);
    }

    static void typePrediction(String reading,String context,QwertyCorrection predictor,
                               QwertyCorrection.Match proposal,String suggestion,
                               BriefPaths.Plan brief) {
        InputMethodService ime = SegmentStrip.service();
        if (predictor == null || QwertyInput.predictor(ime) != predictor) {
            type(reading);
            return;
        }
        // A delayed decode may arrive after a tap, a selection or a new
        // conversion. Never splice an old suggestion into a different prefix.
        if (!context.equals(SegmentStrip.currentReading())) return;
        StringBuilder shown=new StringBuilder();
        for (String[] part:SegmentStrip.shown()) shown.append(part[0]);
        String prefix=shown.toString();
        if (suggestion!=null && (proposal==null || !proposal.confident) &&
                Settings.bool(ime,Settings.QWERTY_GLIDE_REVIEW,true) &&
                !Settings.bool(ime,Settings.QWERTY_LITE,false)) {
            proposal=JapaneseGlide.append(reading,proposal,suggestion);
        }
        if (brief!=null &&
                Settings.bool(ime,Settings.QWERTY_GLIDE_REVIEW,true) &&
                !Settings.bool(ime,Settings.QWERTY_LITE,false)) {
            proposal=brief.apply(reading,proposal);
        }
        boolean automatic=proposal!=null && proposal.confident && QwertyCorrection.AUTO.equals(
                Settings.string(ime, Settings.QWERTY_JA, QwertyCorrection.OFF));
        String chosen=automatic ? proposal.value : reading;
        if (automatic) lastGlide=null;
        // Send only the last reading through live conversion. Keep an exact
        // displayed prefix for a one-tap undo and any manual alternative.
        QwertyCorrection.Match offer=proposal==null ? null : new QwertyCorrection.Match(
                prefix+(automatic ? reading : proposal.value),
                proposal.alternative==null ? null : prefix+proposal.alternative,
                proposal.reserve==null ? null : prefix+proposal.reserve,
                proposal.extra==null ? null : prefix+proposal.extra,false);
        SoftCommit.qwertyGlide(context+chosen,offer,prefix);
        type(chosen);
    }

    // ------------------------------------------------------------------ the glide before

    /** A glide typed at the end of the sentence: [ctx] before it, its reading and Sumire's rows. */
    private static final class Last {
        final String ctx, typed;
        final String[] rows;
        final int id;

        final java.lang.ref.WeakReference<EditorInfo> field;
        Last(String ctx,String typed,String[] rows,int id,EditorInfo source) {
            field=new java.lang.ref.WeakReference<>(source);
            this.ctx = ctx;
            this.typed = typed;
            this.rows = rows;
            this.id = id;
        }
    }

    private static volatile Last lastGlide;
    static void clearPrevious() { lastGlide=null; }
    static boolean currentDraft(int epoch,String context) {
        return epoch==SegmentStrip.glideEpoch() && context.equals(SegmentStrip.currentReading());
    }
    private static int pairStep;  // prompt mode, two-part prompts: 0 the first part, 1 the second

    static final int JOINT_PREV = 3;
    static final int JOINT_NEXT = 3;
    static final double JOINT_VARIANT = 2.0;  // Sumire gives no evidence for an added or dropped small tsu

    /**
     * The previous glide and this one read together: their best few readings (the previous one's
     * also with a small tsu added or dropped) scored as Sumire's two scores plus Mozc's cost of
     * converting both after [ctx]. Returns {previous, this} or null when Mozc cannot answer.
     */
    static String[] joint(String ctx, String[] prevRows, String prevTyped, String[] rows, String pick) {
        Map<String, Double> prev = topScores(prevRows, JOINT_PREV, prevTyped);
        Map<String, Double> next = topScores(rows, JOINT_NEXT, pick);
        if (!prev.containsKey(prevTyped) || !next.containsKey(pick)) return null;
        double typedScore = prev.get(prevTyped);
        for (String v : sokuonVariants(prevTyped)) {
            if (!prev.containsKey(v)) prev.put(v, typedScore - JOINT_VARIANT);
        }
        List<String> ps = new ArrayList<>(), ns = new ArrayList<>(), combos = new ArrayList<>();
        for (String p : prev.keySet()) {
            for (String n : next.keySet()) {
                ps.add(p);
                ns.add(n);
                combos.add(p + n);
            }
        }
        long t0 = System.nanoTime();
        String[] lines = MozkeyBridge.readingCosts(ctx, combos).split("\n");
        if (lines.length < combos.size() + 1) return null;
        int best = -1;
        double top = -Double.MAX_VALUE;
        for (int i = 0; i < combos.size(); i++) {
            long c = costOf(lines[i + 1]);
            double mozc = c >= 0 ? c * RERANK_MOZC : 1000;
            double s = prev.get(ps.get(i)) + next.get(ns.get(i)) - mozc;
            if (s > top) {
                top = s;
                best = i;
            }
        }
        MozkeyBridge.trace("glide joint " + combos.size() + " in " + (System.nanoTime() - t0) / 1000000 + " ms");
        return best < 0 ? null : new String[] {ps.get(best), ns.get(best)};
    }

    /** Sumire's score (ctc + a*lm) of the best [k] rows, and of [keep] whatever its rank. */
    private static Map<String, Double> topScores(String[] rows, int k, String keep) {
        List<String> rs = new ArrayList<>();
        List<Double> sc = new ArrayList<>();
        for (String r : rows) {
            if (r.startsWith("#")) continue;
            String[] f = r.split("\t");
            if (f.length < 4 || f[0].isEmpty() || rs.contains(f[0])) continue;
            try {
                sc.add(Double.parseDouble(f[2]) + RERANK_LM * Double.parseDouble(f[3]));
            } catch (NumberFormatException e) {
                continue;
            }
            rs.add(f[0]);
        }
        Integer[] order = new Integer[rs.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (x, y) -> Double.compare(sc.get(y), sc.get(x)));
        Map<String, Double> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < order.length && out.size() < k; i++) out.put(rs.get(order[i]), sc.get(order[i]));
        int j = rs.indexOf(keep);
        if (j >= 0) out.put(keep, sc.get(j));
        return out;
    }

    /** [r] with one small tsu added (before a k/s/t/p kana) or dropped. */
    static List<String> sokuonVariants(String r) {
        List<String> out = new ArrayList<>();
        for (int i = 1; i < r.length(); i++) {
            char before = r.charAt(i - 1);
            String roma = INPUT.get((int) r.charAt(i));
            if (before == 'っ' || before == 'ん' || before == 'ー' || roma == null) continue;
            if ("kstp".indexOf(roma.charAt(0)) >= 0) out.add(r.substring(0, i) + "っ" + r.substring(i));
        }
        for (int i = 0; i < r.length(); i++) {
            if (r.charAt(i) == 'っ') out.add(r.substring(0, i) + r.substring(i + 1));
        }
        return out;
    }

    private static void reset() {
        seg.clear();
        committed = "";
        live = "";
        bsBase = null;
        inBs = cancelZone = waitLetter = false;
        bsCount = 0;
        showIdle();
        if (overlay != null) overlay.invalidate();
    }

    // ------------------------------------------------------------------ typing into Gboard

    /** Types [kana] on Gboard as romaji key taps (each kana its own keys). */
    private static void type(String kana) {
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < kana.length(); ) {
            int cp = kana.codePointAt(i);
            i += Character.charCount(cp);
            String s = INPUT.get(cp);
            if (s != null) r.append(s);
        }
        List<RectF> taps = new ArrayList<>();
        for (int i = 0; i < r.length(); i++) {
            RectF k = keys.get(r.charAt(i));
            if (k == null) {
                MozkeyBridge.trace("glide no key for '" + r.charAt(i) + "'");
                return;
            }
            taps.add(k);
        }
        tapAll(taps);
    }

    private static final long DEMO_MS = 55;

    /**
     * The tutorial's sentence typed key by key, to be seen; [done] after the last one, unless
     * [go] says no in between. False when this is no Japanese QWERTY (nothing is typed).
     */
    static boolean demo(String kana, java.util.function.BooleanSupplier go, Runnable done) {
        if (frame == null || SegmentStrip.keyboardTop() < 0 || !japanese() || !scanKeys() || !romaji()) return false;
        final StringBuilder r = new StringBuilder();
        for (int i = 0; i < kana.length(); i++) {
            String s = INPUT.get((int) kana.charAt(i));
            if (s == null) return false;
            r.append(s);
        }
        for (int i = 0; i < r.length(); i++) if (!keys.containsKey(r.charAt(i))) return false;
        MozkeyBridge.trace("tutorial types " + r);
        main.post(new Runnable() {
            int at;

            @Override public void run() {
                if (!go.getAsBoolean()) return;
                RectF k = at < r.length() ? keys.get(r.charAt(at++)) : null;
                if (k == null) {
                    done.run();
                    return;
                }
                tapAll(java.util.Collections.singletonList(k));
                main.postDelayed(this, DEMO_MS);
            }
        });
        return true;
    }

    private static void tapBackspace(int n) {
        if (backspace == null || n <= 0) return;
        List<RectF> taps = new ArrayList<>();
        for (int i = 0; i < n; i++) taps.add(backspace);
        tapAll(taps);
    }

    private static void tapAll(List<RectF> taps) {
        tapAll(taps, null);
    }

    private static void tapAll(List<RectF> taps, TouchTarget replay) {
        final Frame destination = frame;
        if (destination == null || taps.isEmpty()) return;
        injecting = true;
        try {
            for (RectF k : taps) {
                if (frame != destination || (replay != null && !replay.current())) return;
                if (replay != null) {
                    // Recovered taps still need the actual key and edge evidence.
                    if (QwertyInput.available(replay.ime)) classifyScannedKey(k.centerX(), k.centerY());
                    else SoftCommit.qwertyKey(null, false);
                }
                long down = SystemClock.uptimeMillis();
                MotionEvent d = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, k.centerX(), k.centerY(), 0);
                try { destination.dispatchTouchEvent(d); } finally { d.recycle(); }
                boolean valid = frame == destination && (replay == null || replay.current());
                if (!valid) SoftCommit.qwertyKey(null, false);
                MotionEvent u = MotionEvent.obtain(down, down + 8, valid ? MotionEvent.ACTION_UP :
                        MotionEvent.ACTION_CANCEL, k.centerX(), k.centerY(), 0);
                try { destination.dispatchTouchEvent(u); } finally { u.recycle(); }
                if (!valid) return;
            }
        } finally {
            injecting = false;
        }
    }

    /** Romaji typed for each kana (small kana with x, ん as nn: each kana its own keys). */
    private static final Map<Integer, String> INPUT = new HashMap<>();

    static {
        String[] rows = {
            "あa", "いi", "うu", "えe", "おo", "かka", "きki", "くku", "けke", "こko",
            "さsa", "しsi", "すsu", "せse", "そso", "たta", "ちti", "つtu", "てte", "とto",
            "なna", "にni", "ぬnu", "ねne", "のno", "はha", "ひhi", "ふhu", "へhe", "ほho",
            "まma", "みmi", "むmu", "めme", "もmo", "やya", "ゆyu", "よyo",
            "らra", "りri", "るru", "れre", "ろro", "わwa", "をwo", "んnn",
            "がga", "ぎgi", "ぐgu", "げge", "ごgo", "ざza", "じzi", "ずzu", "ぜze", "ぞzo",
            "だda", "ぢdi", "づdu", "でde", "どdo", "ばba", "びbi", "ぶbu", "べbe", "ぼbo",
            "ぱpa", "ぴpi", "ぷpu", "ぺpe", "ぽpo", "ぁxa", "ぃxi", "ぅxu", "ぇxe", "ぉxo",
            "ゃxya", "ゅxyu", "ょxyo", "っxtu", "ゎxwa", "ゔvu", "ー-",
        };
        for (String s : rows) {
            int cp = s.codePointAt(0);
            INPUT.put(cp, s.substring(Character.charCount(cp)));
        }
    }

    // ------------------------------------------------------------------ the keyboard

    private static String lastSubtype = "";

    // Gboard's own settings: "Glide typing" and "Glide trail" (both on unless turned off).
    private static final String GBOARD_GLIDE = "enable_gesture_input";
    private static final String GBOARD_TRAIL = "pref_gesture_preview_trail";
    private static boolean trailOn = true;
    private static String lastPrefs = "";

    /**
     * Reads one of Gboard's settings; also refreshes the trail setting for this glide. Gboard keeps
     * its default preferences in device-protected storage (readable before the first unlock), not
     * in the app's usual data directory: read them there, falling back to the usual file.
     */
    private static boolean gboardPref(String key) {
        try {
            Context ctx = frame.getContext();
            String name = ctx.getPackageName() + "_preferences";
            Context de = ctx.createDeviceProtectedStorageContext();
            java.util.Map<String, ?> all = de.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            java.util.Map<String, ?> ce = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            Object glide = pick(all, ce, GBOARD_GLIDE), trail = pick(all, ce, GBOARD_TRAIL);
            trailOn = trail == null || !"false".equals(trail.toString());
            String seen = glide + "/" + trail + " de=" + all.get(GBOARD_GLIDE) + "/" + all.get(GBOARD_TRAIL)
                + " ce=" + ce.get(GBOARD_GLIDE) + "/" + ce.get(GBOARD_TRAIL) + " de keys=" + all.size();
            if (!seen.equals(lastPrefs)) {
                lastPrefs = seen;
                MozkeyBridge.trace("glide gboard prefs glide=" + seen);
            }
            Object v = pick(all, ce, key);
            return v == null || !"false".equals(v.toString());
        } catch (Throwable t) {
            return true;
        }
    }

    private static Object pick(java.util.Map<String, ?> de, java.util.Map<String, ?> ce, String key) {
        Object v = de.get(key);
        return v != null ? v : ce.get(key);
    }

    /** Gboard's current language is Japanese (its QWERTY then types romaji into Mozkey). */
    private static boolean japanese() {
        InputMethodSubtype st = null;
        try {
            InputMethodManager imm = (InputMethodManager) frame.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            st = imm != null ? imm.getCurrentInputMethodSubtype() : null;
        } catch (Throwable ignored) {}
        String tag = st == null ? "" : (st.getLanguageTag() + "/" + st.getLocale() + "/" + st.getMode());
        if (!tag.equals(lastSubtype)) {
            lastSubtype = tag;
            MozkeyBridge.trace("glide subtype " + tag);
        }
        if (st == null) return true;
        String lang = st.getLanguageTag();
        if (lang == null || lang.isEmpty()) lang = st.getLocale();
        return lang == null || lang.isEmpty() || lang.startsWith("ja");
    }

    /** The page's key that goes to the other letters, by its name: 'a' to English, 'k' to kana, or 0. */
    private static char pageKey;
    private static RectF alphabetKey;
    private static String lastRomaji = "";

    /**
     * The letters type romaji now, after scanKeys(): not the English page (あa), Shift-English, a
     * password, or a field of Gboard's own (its translation, its emoji search).
     */
    private static boolean romaji() {
        int mode = pageKey == 0 ? MozkeyBridge.inputMode() : -1;
        String not = SegmentStrip.shiftEnglish() ? "Shift-English"
            : SoftCommit.inPasswordField() ? "a password"
            : SegmentStrip.isInlineEditorActive() ? "Gboard's own field"
            : pageKey == 'k' || mode == HALF_ASCII || mode == FULL_ASCII ? "the English page" : "";
        if (!not.equals(lastRomaji)) {
            lastRomaji = not;
            MozkeyBridge.trace("glide " + (not.isEmpty() ? "on" : "off: " + not));
        }
        return not.isEmpty();
    }

    private static final int HALF_ASCII = 3, FULL_ASCII = 4;  // commands.proto CompositionMode

    private static float keyWidth() {
        RectF q = keys.get('q');
        return q != null ? q.width() : dp(30);
    }

    private static float keyHeight() {
        RectF q = keys.get('q');
        return q != null ? q.height() : dp(44);
    }

    private static char letterAt(float x, float y) {
        for (Map.Entry<Character, RectF> e : keys.entrySet()) {
            if (e.getKey() >= 'a' && e.getKey() <= 'z' && e.getValue().contains(x, y)) return e.getKey();
        }
        return 0;
    }

    /**
     * Whether Gboard shows letter or kana keys now (false on its symbol and number keys): at
     * least ten keys labelled with one Latin letter or kana.
     */
    static boolean lettersShowing() {
        if (gboard == null || !gboard.isAttachedToWindow()) return true;
        int n = 0;
        java.util.ArrayDeque<View> todo = new java.util.ArrayDeque<>();
        todo.add(gboard);
        while (!todo.isEmpty() && n < 10) {
            View v = todo.poll();
            if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) continue;
            if (v.getClass().getSimpleName().equals("SoftKeyView")) {
                String l = label(v).trim();
                if (l.length() == 1) {
                    char c = Character.toLowerCase(l.charAt(0));
                    if ((c >= 'a' && c <= 'z') || (c >= 0x3041 && c <= 0x30FF)) n++;
                }
                continue;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) todo.add(g.getChildAt(i));
            }
        }
        return n >= 10;
    }

    private static boolean scannedKeys;
    private static final List<RectF> separators = new ArrayList<>();
    private static final List<RectF> numberRow = new ArrayList<>();
    private static final Map<Character,RectF> numberKeys=new HashMap<>();

    private static char edgeNeighbor(char source,float x,float y) {
        RectF r=KeyErrors.digit(source) ? numberKeys.get(source) : keys.get(source);
        if (r==null || r.width()<1 || r.height()<1) return 0;
        float best=Float.POSITIVE_INFINITY;
        char winner=0;
        for(char c='a';c<='z';c++) {
            if (c==source || KeyErrors.digit(source) && KeyErrors.verticalCost(source,c)>10) continue;
            RectF other=keys.get(c);
            if (other==null) continue;
            float w=(r.width()+other.width())*.5f, h=(r.height()+other.height())*.5f;
            float d=TouchEvidence.proximity((x-r.centerX())/w,(y-r.centerY())/h,
                    (other.centerX()-r.centerX())/w,(other.centerY()-r.centerY())/h);
            if (d<best) { winner=c; best=d; }
        }
        return winner;
    }

    // Only a narrow band at a shared horizontal boundary is strong evidence.
    // The number row can have a different height; use its own bottom quarter.
    private static char rimNeighbor(char source,float x,float y,char edge) {
        boolean number=KeyErrors.digit(source);
        RectF r=number ? numberKeys.get(source) : keys.get(source);
        if (r==null || !r.contains(x,y) || r.width()<1 || r.height()<1) return 0;
        if (number) {
            if (y<r.bottom-r.height()*.25f) return 0;
            char below=KeyErrors.TOP.charAt(KeyErrors.NUMBERS.indexOf(source));
            RectF other=keys.get(below);
            return other!=null && x>=other.left && x<other.right &&
                    Math.abs(other.top-r.bottom)<=r.height()*.18f ? below : 0;
        }
        if (edge==0 || Math.min(x-r.left,r.right-x)>r.width()*.08f) return 0;
        RectF other=keys.get(edge);
        if (other==null || Math.abs(r.centerY()-other.centerY())>r.height()*.2f) return 0;
        float gap=x<r.centerX()?r.left-other.right:other.left-r.right;
        return Math.abs(gap)<=r.width()*.16f ? edge : 0;
    }

    private static boolean onNumberRow(float x, float y) {
        RectF q=keys.get('q');
        if (q==null || y>=q.top || x<letters.left || x>=letters.right) return false;
        for (RectF r:numberRow) if (r.contains(x,y)) return true;
        return false;
    }

    private static void classifyKey(float x, float y) {
        InputMethodService service=SegmentStrip.service();
        // Find the layout once. Neither glide nor timing depends on the
        // correction model being ready or either delete switch being on.
        if (!EditorPolicy.interactive(service) || !scanKeys(x,y)) {
            LiveTyping.leave();
            SoftCommit.qwertyKey(null, false);
            return;
        }
        scannedKeys = true;
        if (!QwertyInput.available(service)) {
            // Keep the pause before live conversion without forwarding a
            // letter, position or calibration hint to the correction path.
            SoftCommit.qwertyKey(null, false);
            if (qwertyOrder() && letterAt(x,y)!=0 && japanese() && romaji()) LiveTyping.tap(service);
            else LiveTyping.leave();
            return;
        }
        classifyScannedKey(x,y);
    }

    private static boolean qwertyOrder() {
        RectF previous=null;
        for(int i=0;i<KeyErrors.TOP.length();i++) {
            RectF k=keys.get(KeyErrors.TOP.charAt(i));
            if(k==null || previous!=null && k.centerX()<=previous.centerX())return false;
            previous=k;
        }
        return true;
    }

    private static void classifyScannedKey(float x,float y) {
        // Reject QWERTZ, AZERTY and other layouts with 26 letters.
        if(!qwertyOrder()){SoftCommit.qwertyKey(null,false);return;}
        if(alphabetKey!=null && alphabetKey.contains(x,y)){
            SoftCommit.qwertyAlphabetPage();
            return;
        }
        for (RectF r : separators) {
            if (r.contains(x, y)) { SoftCommit.qwertyKey(null, true); return; }
        }
        char primary=letterAt(x,y);
        if (primary==0 && (!onNumberRow(x,y) ||
                !Settings.bool(frame.getContext(),Settings.QWERTY_NUMBERS,true))) {
            SoftCommit.qwertyKey(null,false);
            return;
        }
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
            frame.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        InputMethodSubtype st = imm == null ? null : imm.getCurrentInputMethodSubtype();
        String tag = st == null ? "" : st.getLanguageTag();
        if (st != null && (tag == null || tag.isEmpty())) tag = st.getLocale();
        QwertyCorrection.Language lang=null;
        if (tag != null && tag.startsWith("en")) lang=QwertyCorrection.Language.ENGLISH;
        else if (tag == null || tag.isEmpty() || tag.startsWith("ja"))
            lang=romaji() ? QwertyCorrection.Language.JAPANESE : QwertyCorrection.Language.ENGLISH;
        if (primary==0) for (Map.Entry<Character,RectF> e:numberKeys.entrySet()) {
            if(e.getValue().contains(x,y)) { primary=e.getKey(); break; }
        }
        char edge=edgeNeighbor(primary,x,y);
        char rim=lang==QwertyCorrection.Language.JAPANESE ? rimNeighbor(primary,x,y,edge) : 0;
        char fitted=0;
        if(rim==0 && lang==QwertyCorrection.Language.JAPANESE){
            InputMethodService ime=SegmentStrip.service();
            TapCalibration.Profile profile=TapProfiles.active(ime);
            if(profile!=null) {
                RectF key=KeyErrors.digit(primary)?numberKeys.get(primary):keys.get(primary);
                fitted=TapGeometry.neighbor(profile,keys,key,primary,x,y,
                            frame.getResources().getDisplayMetrics().density);
            }
        }
        SoftCommit.qwertyKey(lang,false,primary,edge,rim,fitted);
    }

    // Word-boundary classification only. EnterSwipe and SoftCommit own all Enter actions.
    static boolean enterLabel(String name) {
        switch(name) {
            case "改行": case "確定": case "決定": case "エンター": case "送信": case "検索":
            case "完了": case "次へ": case "実行": case "移動": case "enter": case "return":
            case "send": case "search": case "done": case "next": case "go": case "↵":
            case "⏎": return true;
            default: return false;
        }
    }

    /** Finds the letter keys (and Backspace) in Gboard's view; false when this is no QWERTY. */
    private static boolean scanKeys() { return scanKeys(Float.NaN,Float.NaN); }

    private static boolean scanKeys(float downX,float downY) {
        if (gboard == null || frame == null || !gboard.isAttachedToWindow()) return false;
        int[] f = new int[2], p = new int[2];
        frame.getLocationInWindow(f);
        List<View> found = new ArrayList<>();
        java.util.ArrayDeque<View> todo = new java.util.ArrayDeque<>();
        todo.add(gboard);
        float minW = dp(20), maxW = frame.getWidth() * 0.2f, minH = dp(30), maxH = dp(90);
        while (!todo.isEmpty()) {
            View v = todo.poll();
            if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
            String name = v.getClass().getSimpleName();
            if (name.equals("SoftKeyView") || (name.contains("Key") && !(v instanceof ViewGroup)
                    && v.getWidth() >= minW && v.getWidth() <= maxW && v.getHeight() >= minH && v.getHeight() <= maxH)) {
                found.add(v);
                continue;
            }
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) todo.add(g.getChildAt(i));
            }
        }
        Map<Character, RectF> map = new HashMap<>();
        RectF bs = null;
        List<RectF> rects = new ArrayList<>();
        Map<RectF, String> names = new java.util.IdentityHashMap<>();
        pageKey = 0;
        alphabetKey=null;
        separators.clear();
        numberRow.clear();
        numberKeys.clear();
        StringBuilder trace = new StringBuilder("glide keys");
        for (View v : found) {
            v.getLocationInWindow(p);
            RectF r = new RectF(p[0] - f[0], p[1] - f[1], p[0] - f[0] + v.getWidth(), p[1] - f[1] + v.getHeight());
            String l = label(v).trim().toLowerCase(java.util.Locale.ROOT);
            // Keep these out of the letter map. Sumire expects exactly 26 letters and '-'.
            if (l.length()==1 && KeyErrors.digit(KeyErrors.narrow(l.charAt(0))) &&
                    r.width()>=minW && r.width()<=maxW && r.height()>=dp(16) && r.height()<=maxH) {
                numberRow.add(r);
                numberKeys.put(KeyErrors.narrow(l.charAt(0)),r);
                continue;
            }
            if (l.equals("空白") || l.startsWith("スペース") || enterLabel(l) || l.equals("space") || l.startsWith("space "))
                separators.add(r);
            if (l.equals("アルファベット入力キーボード")) {pageKey = 'a';alphabetKey=r;}
            else if (l.equals("かな入力キーボード") && pageKey == 0) pageKey = 'k';
            if (r.width() < minW || r.width() > maxW || r.height() < minH || r.height() > maxH) continue;
            rects.add(r);
            names.put(r, l);
            boolean letter = l.length() == 1 && l.charAt(0) >= 'a' && l.charAt(0) <= 'z';
            if (letter || l.equals("削除")) {  // only the keys themselves: never the candidates typed
                trace.append(' ').append(l).append('@').append(Math.round(r.left)).append(',').append(Math.round(r.top));
            }
            if (letter) map.put(l.charAt(0), r);
            if (letter && l.charAt(0) == 'g') sampleKey = v;
            else if (l.equals("ー") || l.equals("-") || l.contains("長音")) map.put('-', r);
            else if (l.contains("削除") || l.contains("delete") || l.contains("backspace")) bs = r;
        }
        if (map.size() < 26) {
            geometry(rects, map);
            if (!mayBeLetters(map, names)) map.clear();  // a page of symbols laid out alike
        }
        if (bs == null) bs = rowEnd(rects, map.get('m'));
        String t = trace.toString();
        if (!t.equals(lastKeysTrace)) {
            lastKeysTrace = t;
            MozkeyBridge.trace(t);
            MozkeyBridge.trace("glide letters=" + map.size() + " bs=" + bs);
        }
        if (map.size() < 26) {
            keys.clear();
            return false;
        }
        keys.clear();
        keys.putAll(map);
        backspace = bs;
        deleteKeyRecognized = bs != null && bs.contains(downX,downY) && deleteKey(map,bs,names);
        measureDrawnKey();
        letters.set(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE);
        for (Map.Entry<Character, RectF> e : keys.entrySet()) letters.union(e.getValue());
        float[] coords = new float[27 * 2];
        byte[] mask = new byte[27];
        StringBuilder sig = new StringBuilder();
        for (Map.Entry<Character, RectF> e : keys.entrySet()) {
            char c = e.getKey();
            int i = c == '-' ? 26 : c - 'a';
            RectF r = e.getValue();
            coords[i * 2] = clamp((r.centerX() - letters.left) / letters.width(), 0, 1);
            coords[i * 2 + 1] = clamp((r.centerY() - letters.top) / letters.height(), 0, 1);
            mask[i] = 1;
        }
        lastCoords = coords;
        lastMask = mask;
        for (float c : coords) sig.append(Math.round(c * 1000)).append(',');
        String s = sig.toString();
        if (!s.equals(layoutKey) && handle != 0) {
            layoutKey = s;
            synchronized (Glide.class) {
                nativeSetLayout(handle, coords, mask);
            }
        }
        return true;
    }

    private static String label(View v) {
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0) return cd.toString();
        if (v instanceof TextView) return String.valueOf(((TextView) v).getText());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String s = label(g.getChildAt(i));
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    /** Without labels: QWERTY rows by place (10 keys, 9 or 10, then shift + 7 + backspace). */
    private static void geometry(List<RectF> rects, Map<Character, RectF> map) {
        List<List<RectF>> rows = new ArrayList<>();
        List<RectF> sorted = new ArrayList<>(rects);
        sorted.sort((a, b) -> a.centerY() != b.centerY() ? Float.compare(a.centerY(), b.centerY()) : Float.compare(a.left, b.left));
        for (RectF r : sorted) {
            List<RectF> row = rows.isEmpty() ? null : rows.get(rows.size() - 1);
            if (row == null || Math.abs(row.get(0).centerY() - r.centerY()) > r.height() / 2) {
                row = new ArrayList<>();
                rows.add(row);
            }
            row.add(r);
        }
        for (List<RectF> row : rows) row.sort((a, b) -> Float.compare(a.left, b.left));
        for (int i = 0; i + 2 < rows.size(); i++) {
            List<RectF> a = rows.get(i), b = rows.get(i + 1), c = rows.get(i + 2);
            if (a.size() != 10 || (b.size() != 9 && b.size() != 10) || c.size() != 9) continue;
            map.clear();
            String r1 = "qwertyuiop", r2 = "asdfghjkl", r3 = "zxcvbnm";
            for (int k = 0; k < 10; k++) map.put(r1.charAt(k), a.get(k));
            for (int k = 0; k < 9; k++) map.put(r2.charAt(k), b.get(k));
            if (b.size() == 10) map.put('-', b.get(9));
            for (int k = 0; k < 7; k++) map.put(r3.charAt(k), c.get(k + 1));
            return;
        }
    }

    /** Keys taken for letters by their place alone: not when ten of them have other names. */
    static boolean mayBeLetters(Map<Character, RectF> map, Map<RectF, String> names) {
        int others = 0;
        for (Map.Entry<Character, RectF> e : map.entrySet()) {
            char c = e.getKey();
            String n = names.get(e.getValue());
            if (c >= 'a' && c <= 'z' && n != null && !n.isEmpty() && n.charAt(n.length() - 1) != c) others++;
        }
        return others < 10;
    }

    // Only claim a DOWN on a recognised QWERTY delete key. Glide's more
    // permissive row-end fallback is not enough for a destructive gesture.
    private static boolean deleteKey(Map<Character,RectF> layout,RectF bs,Map<RectF,String> names) {
        RectF m=layout.get('m');
        if(bs==null || m==null || bs.left<m.right-1 ||
                Math.abs(bs.centerY()-m.centerY())>m.height()*.48f)return false;
        int labels=0;
        float prior=-1;
        for(String row:new String[]{"qwertyuiop","asdfghjkl","zxcvbnm"}){
            float x=-1,y=0;
            for(int i=0;i<row.length();i++) {
                char c=row.charAt(i);
                RectF key=layout.get(c);
                if(key==null || key.centerX()<=x)return false;
                if(i==0)y=key.centerY();
                if(Math.abs(key.centerY()-y)>key.height()*.48f)return false;
                String label=names.get(key);
                if(label!=null && label.length()==1 && label.charAt(0)>='a' && label.charAt(0)<='z') {
                    if(label.charAt(0)!=c)return false;
                    labels++;
                }
                x=key.centerX();
            }
            if(y<=prior)return false;
            prior=y;
        }
        String name=names.get(bs);
        return name!=null && (name.startsWith("削除") || name.startsWith("後退") ||
                name.startsWith("バックスペース") || name.startsWith("delete") ||
                name.startsWith("backspace") || name.equals("⌫") ||
                name.isEmpty() && labels==26 && bs.width()>=m.width()*1.25f &&
                bs.contains(layout.get('p').centerX(),bs.centerY()));
    }

    private static RectF rowEnd(List<RectF> rects, RectF m) {
        if (m == null) return null;
        RectF best = null;
        for (RectF r : rects) {
            if (Math.abs(r.centerY() - m.centerY()) < m.height() / 2 && r.left > m.right
                    && (best == null || r.left > best.left)) best = r;
        }
        return best;
    }

    private static float dp(float v) {
        Context c = frame != null ? frame.getContext() : null;
        return c == null ? v * 3 : TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    /**
     * Gboard's key views reach past the key as drawn (the gaps between keys are theirs): draws a
     * letter key once and finds where it is painted and how round its corners are.
     */
    private static void measureDrawnKey() {
        View v = sampleKey;
        if (v == null || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        String sig = v.getWidth() + "x" + v.getHeight();
        if (sig.equals(measuredFor)) return;
        measuredFor = sig;
        int w = v.getWidth(), h = v.getHeight();
        Bitmap b = null;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            v.draw(new Canvas(b));
            int l = w, t = h, r = -1, bo = -1;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if ((b.getPixel(x, y) >>> 24) < 0x80) continue;
                    if (x < l) l = x;
                    if (x > r) r = x;
                    if (y < t) t = y;
                    if (y > bo) bo = y;
                }
            }
            if (r - l < w * 0.5f || bo - t < h * 0.4f) {  // the key is painted by someone else
                drawnInset.set(w * 0.08f, h * 0.01f, w * 0.08f, h * 0.20f);
                drawnRadius = -1;
                MozkeyBridge.trace("glide key shape not found, default insets");
                return;
            }
            drawnInset.set(l, t, w - 1 - r, h - 1 - bo);
            int d = 0;  // along the corner's diagonal to the paint: r = d / (1 - 1/sqrt 2)
            while (d < Math.min(r - l, bo - t) / 2 && (b.getPixel(l + d, t + d) >>> 24) < 0x80) d++;
            drawnRadius = d / 0.2929f;
            MozkeyBridge.trace("glide key drawn inset=" + drawnInset + " radius=" + drawnRadius);
        } catch (Throwable e) {
            MozkeyBridge.trace("glide key measure failed " + e);
        } finally {
            if (b != null) b.recycle();
        }
    }

    // ------------------------------------------------------------------ drawing

    /** The trail, and Backspace's rest (Material 3 Expressive motion). */
    static final class Overlay extends View {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private long bsPulseAt;

        Overlay(Context c) {
            super(c);
            setWillNotDraw(false);
            setClickable(false);
            setFocusable(false);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        void bsPulse(long now) {
            bsPulseAt = now;
        }

        private float d(float v) {
            return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
        }

        private static int alpha(int color, float a) {
            return (Math.round(255 * Math.max(0f, Math.min(1f, a))) << 24) | (color & 0xFFFFFF);
        }

        /** M3 Expressive spatial spring, approximated (a little overshoot). */
        private static float spring(float t) {
            t = Math.max(0f, Math.min(1f, t));
            return (float) (1 - Math.exp(-6 * t) * Math.cos(9 * t));
        }

        /** The key as drawn inside its view's bounds [r]. */
        private static RectF drawn(RectF r) {
            return new RectF(r.left + drawnInset.left, r.top + drawnInset.top,
                r.right - drawnInset.right, r.bottom - drawnInset.bottom);
        }

        @Override
        protected void onDraw(Canvas c) {
            int accent = SegmentStrip.colors(getContext())[5];
            long now = SystemClock.uptimeMillis();
            boolean animating = false;
            float radius = drawnRadius > 0 ? drawnRadius : d(10);

            // trail (red while a release would cancel)
            if (state == GLIDE) {
                while (!trail.isEmpty() && now - tBase - trail.get(0)[2] > TRAIL_MS) trail.remove(0);
                // Gboard's "Glide trail" off: only the red warning that a release would cancel.
                if (trail.size() > 1 && (cancelZone || trailOn)) {
                    path.reset();
                    path.moveTo(trail.get(0)[0], trail.get(0)[1]);
                    for (int i = 1; i < trail.size(); i++) path.lineTo(trail.get(i)[0], trail.get(i)[1]);
                    stroke.setStrokeWidth(d(6));
                    stroke.setColor(alpha(cancelZone ? 0xFFB3261E : accent, 0.35f));
                    c.drawPath(path, stroke);
                }
                animating = true;
            }

            stroke.setStrokeWidth(d(2));
            // Backspace: fills from the left while the finger rests; morphs rounder, pulses on delete
            if (state == GLIDE && inBs && backspace != null) {
                float p = Math.min(1f, (now - (bsTouched ? bsNextAt - BS_REPEAT_MS : bsEnterAt))
                    / (float) (bsTouched ? BS_REPEAT_MS : BS_FIRST_MS));
                float pulse = now - bsPulseAt < 300 ? (float) Math.sin((now - bsPulseAt) / 300f * Math.PI) : 0f;
                RectF b = drawn(backspace);
                float sh = 1f - 0.08f * pulse;
                float cx = b.centerX(), cy = b.centerY();
                b.set(cx - b.width() / 2 * sh, cy - b.height() / 2 * sh, cx + b.width() / 2 * sh, cy + b.height() / 2 * sh);
                float br = radius + (b.height() / 2 - radius) * spring(Math.min(1f, (now - bsEnterAt) / 340f));
                c.save();
                Path clip = new Path();
                clip.addRoundRect(b, br, br, Path.Direction.CW);
                c.clipPath(clip);
                fill.setColor(alpha(accent, 0.28f));
                c.drawRect(b.left, b.top, b.left + b.width() * p, b.bottom, fill);
                c.restore();
                stroke.setColor(alpha(accent, 0.9f));
                c.drawRoundRect(b, br, br, stroke);
                animating = true;
            }
            if (animating) postInvalidateOnAnimation();
        }
    }
}
