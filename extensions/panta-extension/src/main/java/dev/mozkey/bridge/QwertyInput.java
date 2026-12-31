// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.content.Context;
import android.inputmethodservice.InputMethodService;
import android.os.SystemClock;
import android.view.inputmethod.EditorInfo;
import dev.mozkey.bridge.QwertyCorrection.Language;
import dev.mozkey.bridge.meltype.DictionaryLoader;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import android.os.Handler;
import android.os.Looper;
import dev.mozkey.bridge.QwertyCorrection.Match;

/**
 * One IME composition. Only SoftCommit accesses mutable instance state, under its lock.
 * No key history, surrounding text queries, network access, or logging of entered text.
 */
final class QwertyInput {
    private static volatile QwertyCorrection model;
    private static boolean loading;
    private static volatile boolean capable,preparing,failedLarge;
    private static volatile NeuralCorrection large;

    static QwertyCorrection loadedModel() { return model; }

    static boolean supportsLarge(Context c) {
        if (android.os.Build.VERSION.SDK_INT<33) return false;
        try {
            android.app.ActivityManager manager=(android.app.ActivityManager)
                    c.getSystemService(Context.ACTIVITY_SERVICE);
            if (manager==null || manager.isLowRamDevice()) return false;
            android.app.ActivityManager.MemoryInfo memory=new android.app.ActivityManager.MemoryInfo();
            manager.getMemoryInfo(memory);
            return memory.totalMem>=5_500_000_000L;
        } catch (RuntimeException unavailable) { return false; }
    }

    static boolean deepEnabled(Context c,boolean lite,boolean capable) {
        if (lite) return false;
        String preference=Settings.string(c,Settings.QWERTY_DEEP,"auto");
        return "on".equals(preference) || "auto".equals(preference) && capable;
    }

    private static synchronized void warmLarge() {
        if (large!=null || preparing || failedLarge) return;
        preparing=true;
        new Thread(() -> {
            try {
                RomanNet net=RomanModels.Full.NETWORK;
                if (net!=null) large=new NeuralCorrection(net);
                else failedLarge=true;
            } catch (LinkageError | RuntimeException | OutOfMemoryError unavailable) {
                failedLarge=true; // The primary model can keep serving suggestions.
            } finally { preparing=false; }
        },"panta-qwerty-second").start();
    }
    // Keep at most one queued draft. A rapid series of taps should not make
    // more recent input wait for a backlog of obsolete model evaluations.
    private static final ThreadPoolExecutor extraWorker=new ThreadPoolExecutor(0,1,15,
            TimeUnit.SECONDS,new ArrayBlockingQueue<>(1),
            r -> new Thread(r,"panta-qwerty-extra"),new ThreadPoolExecutor.DiscardOldestPolicy());

    // Contains neither an editor nor an IME reference. A result can only fill
    // a free slot for the current draft. The worker never changes composition.
    static final class Supplement implements Runnable {
        final QwertyCorrection primary;
        final NeuralCorrection helper;
        final String reading,mode;
        final Match base;
        final boolean usedTouch,lite;
        final TouchEvidence edges,fallbackHints;
        final JapaneseTail fallback;
        volatile boolean cancelled,usingFallback;
        Supplement(QwertyCorrection primary,NeuralCorrection helper,String reading,Match base,
                   String mode, TouchEvidence hints, boolean lite,
                   JapaneseTail fallback) {
            this.primary=primary;
            this.helper=helper;
            this.reading=reading;
            this.base=base;
            this.mode=mode;
            this.usedTouch=hints!=null;
            this.edges=hints==null ? null : hints.snapshot();
            this.fallback=fallback;
            this.fallbackHints=fallback==null ? null : fallback.hints(hints);
            this.lite=lite;
        }
        @Override public void run() {
            try {
                if (cancelled) return;
                Match last=primary.enrich(reading,base,null,lite,edges,helper,()->cancelled,this::offer);
                if (last!=null && last!=base && !last.confident && !cancelled) offer(last);
                // A kana particle can be part of a longer word. Only try
                // that split if no candidate for the whole word survived.
                if (cancelled || posted!=null || last!=null || fallback==null) return;
                String word=fallback.reading;
                Match first=primary.immediate(Language.JAPANESE,word,true,true,lite,fallbackHints);
                if (cancelled) return;
                Match hit=primary.enrich(word,first,null,lite,fallbackHints,helper,()->cancelled,null);
                if (hit!=null && !cancelled) {
                    usingFallback=true;
                    offer(new Match(hit.value,hit.alternative,hit.reserve,hit.extra,false));
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // Failed inference cannot affect the current editor.
            }
        }
        private Match posted;
        private void offer(Match result) {
            if (cancelled || result==posted || result.confident ||
                    posted!=null && result.value.equals(posted.value) && result.alternative==null) return;
            posted=result;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!cancelled) SoftCommit.qwertySupplement(this,result);
            });
        }
    }

    private Supplement extra;
    private void cancelExtra() {
        if (extra!=null) {
            extra.cancelled=true;
            extraWorker.remove(extra);
            extra=null;
        }
    }
    private EditorInfo field;
    private Language language;
    private Choice pending;
    private String lastDisplay, lastReading;
    private JapaneseTail tail;
    private List<String[]> segments;
    private String glideReading,glidePrefix="";
    private QwertyCorrection.Match glideMatch;
    private long letterUntil, boundaryUntil;
    private boolean terminalN;
    private AlphabetBoundary alphabet;
    private static boolean mixedEnabled(InputMethodService ime) {
        return available(ime) && Settings.bool(ime,Settings.QWERTY_STRONG,true) &&
            !QwertyCorrection.OFF.equals(Settings.string(ime,Settings.QWERTY_JA,QwertyCorrection.OFF)) &&
            !QwertyCorrection.OFF.equals(Settings.string(ime,Settings.QWERTY_EN,QwertyCorrection.OFF));
    }
    void alphabetPage(InputMethodService ime,String display) {
        long now=SystemClock.uptimeMillis();
        AlphabetBoundary saved=null;
        if(terminalN && language==Language.JAPANESE && field!=null && now<=letterUntil &&
                (pending==null || !pending.explicit) && glideReading==null && display.equals(lastDisplay) &&
                mixedEnabled(ime) && field==ime.getCurrentInputEditorInfo())
            saved=AlphabetBoundary.start(field,display,lastReading,now);
        clear();
        alphabet=saved;
    }
    private final TouchEvidence touch=new TouchEvidence();
    private final RimTaps rims=new RimTaps();
    private RimTaps adjusted;

    static final class Choice {
        final String original, replacement, alternative, reserve, extra;
        final int index, prefixLength;
        final boolean selected, explicit;
        // When a third chip appears mid-tap, the original two are still
        // valid for this exact draft. Never accept a stale view after a key.
        final Choice previous;
        Choice(String original, String replacement, String alternative, int index, boolean explicit) {
            this(original,replacement,alternative,index,explicit,null);
        }
        Choice(String original,String replacement,String alternative,int index,boolean explicit,Choice previous) {
            this(original,replacement,alternative,null,index,explicit,previous,0);
        }
        Choice(String original,String replacement,String alternative,String reserve,int index,
               boolean explicit,Choice previous,int prefixLength) {
            this(original,replacement,alternative,reserve,null,index,explicit,previous,prefixLength);
        }
        Choice(String original,String replacement,String alternative,String reserve,String extra,int index,
               boolean explicit,Choice previous,int prefixLength) {
            this.prefixLength=prefixLength;
            this.extra=extra;
            this.previous=previous;
            this.reserve=reserve;
            this.original = original;
            this.replacement = replacement;
            this.alternative = alternative;
            this.index = index;
            this.selected = index != 0;
            this.explicit = explicit;
        }
        static Choice offer(String original,Match match,int index,int prefix,Choice earlier) {
            String first=match.value, second=match.alternative, third=match.reserve;
            if(original.equals(second) || first.equals(second)) second=null;
            if(original.equals(third) || first.equals(third) || third!=null && third.equals(second)) third=null;
            if(second==null) { second=third; third=null; }
            String fourth=match.extra;
            if(fourth!=null && (fourth.equals(original) || fourth.equals(first) ||
                    fourth.equals(second) || fourth.equals(third)))fourth=null;
            if(second==null){second=fourth;fourth=null;}
            else if(third==null){third=fourth;fourth=null;}
            return new Choice(original,first,second,third,fourth,index,false,earlier,prefix);
        }

        // Only a growing strip may retain tokens from the same draft.
        // Every earlier slot must still be present and in the same order.
        boolean extendsStrip(Choice old) {
            if(old==null)return true;
            if(old.explicit || old.selected || old.size()>=size())return false;
            for(int i=0;i<old.size();i++)if(!old.at(i).equals(at(i)))return false;
            return true;
        }
        boolean includes(Object earlier) {
            for (Choice c=this;c!=null;c=c.previous) if (c==earlier) return true;
            return false;
        }
        int size() { return alternative==null ? 2 : reserve==null ? 3 : extra==null ? 4 : 5; }
        String at(int i) { return i==0 ? original : i==1 ? replacement : i==2 ? alternative : i==3 ? reserve : extra; }

        String label(int i) {
            String value=at(i);
            if (reserve==null || prefixLength<2 || prefixLength>=value.length() ||
                    prefixLength>=original.length() || !value.regionMatches(0,original,0,prefixLength) ||
                    Character.isLowSurrogate(value.charAt(prefixLength))) return value;
            return "…"+value.substring(prefixLength);
        }
    }

    static synchronized void load(Context ctx) {
        if (InputMode.simple() || ctx == null ||
                QwertyCorrection.OFF.equals(Settings.string(ctx, Settings.QWERTY_JA, QwertyCorrection.OFF)) &&
                QwertyCorrection.OFF.equals(Settings.string(ctx, Settings.QWERTY_EN, QwertyCorrection.OFF))) return;
        TapProfiles.warm(ctx);
        if (model != null || loading || InputMode.simple()) return;
        Context app = ctx.getApplicationContext();
        if (app == null) return;
        loading = true;
        new Thread(() -> {
            try (InputStream stream = app.getAssets().open("mozkey/meltype/meltype_dict.zip")) {
                boolean enabled=Settings.bool(app,Settings.QWERTY_STRONG,true) &&
                        Settings.bool(app,Settings.QWERTY_NET,true) &&
                        !QwertyCorrection.OFF.equals(Settings.string(app,Settings.QWERTY_JA,QwertyCorrection.OFF));
                boolean lite=Settings.bool(app,Settings.QWERTY_LITE,false);
                capable=supportsLarge(app);
                model=QwertyCorrection.configured(DictionaryLoader.fromZipStream(stream),enabled,lite);
                if (enabled && deepEnabled(app,lite,capable)) warmLarge();
                if (!lite && Settings.bool(app,Settings.QWERTY_STRONG,true) &&
                        !QwertyCorrection.OFF.equals(Settings.string(app,Settings.QWERTY_JA,QwertyCorrection.OFF)) &&
                        !"off".equals(Settings.string(app,Settings.GLIDE_MODE,"follow"))) PathRanker.warm();
            } catch (Exception ignored) {
                // A missing dictionary leaves normal typing untouched.
            } finally {
                synchronized (QwertyInput.class) { loading = false; }
            }
        }, "panta-qwerty-dictionary").start();
    }

    static boolean safe(EditorInfo e) {
        return EditorPolicy.predictions(e);
    }

    static boolean available(InputMethodService ime) {
        return model != null && EditorPolicy.interactive(ime) && safe(ime.getCurrentInputEditorInfo());
    }

    static QwertyCorrection predictor(InputMethodService ime) {
        if (!available(ime) || !Settings.bool(ime, Settings.QWERTY_STRONG, true) ||
            QwertyCorrection.OFF.equals(Settings.string(ime, Settings.QWERTY_JA, QwertyCorrection.OFF)))
            return null;
        return model;
    }

    void clear() {
        resetTouch();
        clearChoice();
    }

    private void clearChoice() {
        terminalN=false;
        alphabet=null;
        cancelExtra();
        field = null;
        language = null;
        pending = null;
        lastDisplay = lastReading = null;
        tail=null;
        segments = null;
        glideReading = null;
        glidePrefix = "";
        glideMatch = null;
        letterUntil = boundaryUntil = 0;
    }

    void key(InputMethodService ime, Language lang, boolean separator) {
        key(ime,lang,separator,(char)0,(char)0);
    }

    void key(InputMethodService ime,Language lang,boolean separator,char primary,char edge) {
        key(ime,lang,separator,primary,edge,(char)0);
    }

    private void resetTouch() {
        touch.reset();
        rims.clear();
        if(adjusted!=null){adjusted.clear();adjusted=null;}
    }

    void key(InputMethodService ime,Language lang,boolean separator,char primary,char edge,char rim) {
        key(ime,lang,separator,primary,edge,rim,(char)0);
    }

    void key(InputMethodService ime,Language lang,boolean separator,char primary,char edge,
             char rim,char fitted) {
        if (!available(ime)) { clear(); return; }
        EditorInfo e = ime.getCurrentInputEditorInfo();
        if (separator && e == field) {
            cancelExtra();
            resetTouch();
            boundaryUntil = SystemClock.uptimeMillis() + 900;
            letterUntil = 0;
            return;
        }
        long now=SystemClock.uptimeMillis();
        if (field!=e || language!=lang || now>letterUntil || glideReading!=null ||
                primary==0 || pending!=null && pending.explicit) resetTouch();
        AlphabetBoundary handoff=alphabet;
        if(lang!=Language.ENGLISH || pending!=null && pending.explicit || handoff!=null &&
            (!mixedEnabled(ime) || !handoff.advance(e,primary,now)))handoff=null;
        clearChoice();
        if (lang == null) return;
        terminalN=lang==Language.JAPANESE && primary=='n';
        alphabet=handoff;
        field = e;
        language = lang;
        letterUntil = now + 1200;
        if (primary!=0 && !QwertyCorrection.OFF.equals(mode(ime)) &&
                Settings.bool(ime,Settings.QWERTY_TOUCH,true) &&
                (lang!=Language.JAPANESE || Settings.bool(ime,Settings.QWERTY_STRONG,true))) {
            touch.tap(primary,edge);
            if (lang==Language.JAPANESE) {
                if(fitted!=0 && adjusted==null)adjusted=rims.copy();
                if(adjusted!=null)adjusted.tap(primary,rim==0?fitted:rim);
                rims.tap(primary,rim);
            }
        } else resetTouch();
    }

    private boolean numbersEnabled(InputMethodService ime){
        return Settings.bool(ime,Settings.QWERTY_NUMBERS,true);
    }

    void glide(InputMethodService ime,String expected,QwertyCorrection.Match match,String prefix) {
        key(ime, Language.JAPANESE, false);
        if (field == null || predictor(ime) == null) return;
        glideReading = expected;
        glidePrefix = prefix;
        glideMatch = match;
    }

    private String mode(InputMethodService ime) {
        if (field == null || language == null || !available(ime) || field != ime.getCurrentInputEditorInfo())
            return QwertyCorrection.OFF;
        if(alphabet!=null && !mixedEnabled(ime))return QwertyCorrection.OFF;
        String key = language == Language.ENGLISH ? Settings.QWERTY_EN : Settings.QWERTY_JA;
        return Settings.prefs(ime).getString(key, QwertyCorrection.OFF);
    }

    private static boolean sameKanjiPrefix(String display, String replacement) {
        for (int i = 0; i < display.length() && i < replacement.length(); i++) {
            char c = display.charAt(i);
            if (c != replacement.charAt(i)) break;
            if (c >= '一' && c <= '鿿') return true;
        }
        return false;
    }

    private Choice convertedRim(String display,String reading,List<String[]> pieces) {
        Choice prior=rims.converted(model,display,reading,pieces);
        return prior==null && adjusted!=null
                ? adjusted.converted(model,display,reading,pieces) : prior;
    }

    void compose(InputMethodService ime, String display, String reading, boolean converted) {
        compose(ime,display,reading,converted,null);
    }

    void compose(InputMethodService ime,String display,String reading,boolean converted,List<String[]> pieces) {
        cancelExtra();
        if (pending != null && pending.explicit && pending.original.equals(display)) return;
        if (converted && tail==null && pending != null && pending.original.equals(display) &&
                language == Language.JAPANESE && sameKanjiPrefix(display, pending.replacement)) {
            // A suffix proposal made from the display already has the original kanji prefix.
            // Don't replace it with the phonetic rendering on the next live-conversion update.
            pending = new Choice(display,pending.replacement,pending.alternative,pending.reserve,pending.extra,0,false,null,pending.prefixLength);
            lastReading = reading;
            return;
        }
        if (letterUntil == 0 || SystemClock.uptimeMillis() > letterUntil) {
            resetTouch();
            if (lastDisplay != null && !lastDisplay.equals(display)) clear();
            return;
        }
        pending = null;
        tail=null;
        String mode = mode(ime);
        if (QwertyCorrection.OFF.equals(mode) || display.isEmpty() || display.length() > 64) {
            resetTouch();
            return;
        }
        if(alphabet!=null && language==Language.ENGLISH) {
            String candidate=alphabet.proposal(display,reading,SystemClock.uptimeMillis());
            lastDisplay=display;
            lastReading=reading;
            if(candidate!=null)pending=new Choice(display,candidate,null,0,false);
            return;
        }
        if (language == Language.ENGLISH && converted) return;
        if ((KeyErrors.hasNumber(reading) || KeyErrors.hasNumber(display)) &&
                !numbersEnabled(ime)) return;
        if (glideReading != null && (!reading.equals(glideReading) ||
                !display.startsWith(glidePrefix) || display.length()<=glidePrefix.length())) return;
        if (!display.equals(lastDisplay)) segments = null;
        lastDisplay = display;
        lastReading = reading;
        if (glideReading != null) {
            // Gboard builds the reading with successive composition updates.
            // A proposal belongs only to the complete reading of this specific glide.
            if (glideMatch == null) return;
            // Conversion may replace any candidate by the actual display.
            // Compact without reordering or carrying its automatic flag over.
            String[] candidates=new String[4];
            int count=0;
            next: for(String word:new String[]{glideMatch.value,glideMatch.alternative,
                    glideMatch.reserve,glideMatch.extra}) {
                if(word==null || word.equals(display))continue;
                for(int i=0;i<count;i++)if(word.equals(candidates[i]))continue next;
                candidates[count++]=word;
            }
            if(count==0)return;
            int index=!converted && glideMatch.confident && QwertyCorrection.AUTO.equals(mode)
                    && candidates[0].equals(glideMatch.value) ? 1 : 0;
            pending=new Choice(display,candidates[0],candidates[1],candidates[2],candidates[3],
                    index,false,null,glidePrefix.length());
            return;
        }
        boolean enhanced=language==Language.JAPANESE && Settings.bool(ime, Settings.QWERTY_STRONG, true);
        boolean honorific=enhanced && converted && model.convertedHonorific(display,reading,pieces);
        boolean useNet=enhanced && !honorific && Settings.bool(ime,Settings.QWERTY_NET,true);
        if (touch.length!=0 && !Settings.bool(ime,Settings.QWERTY_TOUCH,true)) resetTouch();
        if(adjusted!=null && (!enhanced || TapProfiles.active(ime)==null)){
            adjusted.clear();adjusted=null;
        }
        boolean lite=useNet && Settings.bool(ime,Settings.QWERTY_LITE,false);
        boolean deep=useNet && deepEnabled(ime,lite,capable);
        if (deep && large==null && !preparing && !failedLarge) warmLarge();
        TouchEvidence hints=touch.active() || useNet && touch.length>=5 ? touch : null;
        JapaneseTail span=useNet ? JapaneseTail.locate(model,display,reading,pieces) : null;
        if(useNet && converted && pieces!=null) {
            JapaneseTail end=JapaneseTail.convertedEnd(model,display,reading,pieces);
            // A particle can delimit a longer, partially converted word.
            // Do not mistake a particle inside the open word for a better cut.
            if(end!=null && (span==null || span.prefix.length()>end.prefix.length())) {
                if(end.protect()) {
                    pending=convertedRim(display,reading,pieces);
                    return;
                }
                tail=end;
                hints=tail.hints(touch);
            }
        }
        String query=tail==null ? reading : tail.reading;
        Match m=honorific ? null : model.immediate(language,query,enhanced,useNet,lite,hints);
        JapaneseTail fallback=null;
        if (useNet && tail==null) {
            if (span!=null && span.protect()) return;
            if (span!=null && span.routeFirst(m)) tail=span;
            else if (m==null && span!=null && !span.known) fallback=span;
            if (tail!=null) {
                // Pass only the open last word to the worker.
                query=tail.reading;
                hints=tail.hints(touch);
                m=model.immediate(language,query,true,true,lite,hints);
            }
        }
        // Add only to the current unpicked reading. An explicit selection,
        // a converted surface and the already converted prefix take precedence.
        if (enhanced && !honorific && (m==null || !m.confident && m.reserve==null) &&
                query.equals(tail==null ? display : tail.surface)) {
            String repair=rims.repair(model,query);
            if(repair==null && adjusted!=null)repair=adjusted.repair(model,query);
            if (repair!=null) m=Match.append(query,m,repair);
        }
        if (useNet && (m==null || !m.value.equals(tail==null?display:tail.surface)) &&
                (model.extraAllowed(query,m) || model.canAppend(query,m,deep && large!=null))) {
            extra=new Supplement(model,deep ? large : null,query,m,mode,hints,lite,fallback);
            extraWorker.execute(extra);
        }
        if (tail!=null) m=tail.join(m);
        if (m == null || m.value.equals(display)) {
            if (useNet && converted && tail==null)
                pending=convertedRim(display,reading,pieces);
            return;
        }
        boolean auto = !converted && m.confident && !KeyErrors.hasNumber(display) &&
                       QwertyCorrection.AUTO.equals(mode);
        pending=Choice.offer(display,m,auto?1:0,tail==null ? 0 : tail.prefix.length(),null);
    }

    boolean supplement(InputMethodService ime,String display,Supplement task,Match result) {
        if (task!=extra || task.cancelled || model!=task.primary || result==null || result.confident ||
                language!=Language.JAPANESE || glideReading!=null || !display.equals(lastDisplay) ||
                !task.reading.equals(tail==null ? lastReading : tail.reading) ||
                tail!=null && !tail.whole.equals(lastReading) || SystemClock.uptimeMillis()>letterUntil ||
                !task.mode.equals(mode(ime)) || !Settings.bool(ime,Settings.QWERTY_STRONG,true) ||
                !Settings.bool(ime,Settings.QWERTY_NET,true) ||
                task.lite!=Settings.bool(ime,Settings.QWERTY_LITE,false) ||
                task.helper!=null && !deepEnabled(ime,task.lite,capable) ||
                task.usedTouch && !Settings.bool(ime,Settings.QWERTY_TOUCH,true) ||
                (KeyErrors.hasNumber(display) || KeyErrors.hasNumber(lastReading)) &&
                        !Settings.bool(ime,Settings.QWERTY_NUMBERS,true)) return false;
        JapaneseTail span=task.usingFallback ? task.fallback : tail;
        if (span!=null && !span.whole.equals(lastReading)) return false;
        if (span!=null) result=span.join(result);
        if (result==null || display.equals(result.value)) return false;
        Choice next=Choice.offer(display,result,0,span==null ? 0 : span.prefix.length(),pending);
        if(!next.extendsStrip(pending))return false;
        if (task.usingFallback) tail=span;
        pending=next;
        return true;
    }

    private static QwertyInput.Choice append(QwertyInput.Choice pending,Match more,String shown,int prefix) {
        if(more==null || pending!=null && (pending.explicit || pending.size()>=5))return null;
        String[] slots=new String[4];
        int n=0;
        if(pending!=null)for(int j=1;j<pending.size();j++)slots[n++]=pending.at(j);
        int before=n;
        next: for(String c:new String[]{more.value,more.alternative,more.reserve,more.extra}){
            if(c==null || c.equals(shown))continue;
            for(int k=0;k<n;k++)if(c.equals(slots[k]))continue next;
            slots[n++]=c;
            if(n==slots.length)break;
        }
        if(before==n)return null;
        return new QwertyInput.Choice(shown,slots[0],slots[1],slots[2],slots[3],
                pending==null?0:pending.index,false,pending,prefix);
    }

    Choice choice() { return pending; }

    /** The stock spellchecker can be enabled independently of our correction mode.
     * In reading-preserving mode its reply is a manual chip, never a replacement.
     * Do not convert an existing kanji prefix back to kana for an entire sentence. */
    boolean stockOption(InputMethodService ime,String display,String reading,String response) {
        if(!LiveTyping.protects(ime) || language!=Language.JAPANESE || glideReading!=null ||
                !display.equals(lastDisplay) || !reading.equals(lastReading) || tail!=null ||
                QwertyCorrection.OFF.equals(mode(ime)) || pending!=null && pending.explicit ||
                (segments!=null && segments.size()>1 && !display.equals(reading)))return false;
        int tab=response.indexOf('\t');
        if(tab<=0 || response.length()>132 || response.indexOf('\t',tab+1)>=0)return false;
        String corrected=response.substring(tab+1);
        if(corrected.equals(reading) || QwertyReading.kana(corrected)==null ||
                Math.abs(corrected.length()-reading.length())>2 || reading.length()<2 ||
                QwertyReading.trigger(reading)==null)return false;
        Choice next=append(pending,new Match(corrected,false),display,0);
        if(next==null)return false;
        pending=next;
        return true;
    }

    void segments(String shown,String reading,List<String[]> parts,boolean picked) {
        if(picked){terminalN=false;alphabet=null;}
        if (picked || tail!=null && !tail.whole.equals(reading)) {
            cancelExtra(); pending=null; tail=null;
        }
        if (lastDisplay==null || !lastDisplay.equals(shown) || language!=Language.JAPANESE) return;
        segments=parts;
        lastReading=reading;
    }

    Choice visible(InputMethodService ime, String written) {
        if (pending != null && (!pending.original.equals(written) || QwertyCorrection.OFF.equals(mode(ime)) ||
                KeyErrors.hasNumber(written) && !numbersEnabled(ime)))
            clear();
        return pending;
    }

    boolean select(Choice choice, int index) {
        if (pending==null || choice==null || !pending.includes(choice) ||
                index<0 || index>=choice.size() || index>=pending.size() ||
                !choice.at(index).equals(pending.at(index))) return false;
        cancelExtra();
        pending = new Choice(pending.original,pending.replacement,pending.alternative,pending.reserve,pending.extra,index,true,null,pending.prefixLength);
        return true;
    }

    boolean awaitingChoice(InputMethodService ime,String written,boolean separator){
        return pending!=null && pending.explicit && language==Language.JAPANESE &&
                glideReading==null && LiveTyping.active(ime) &&
                field==ime.getCurrentInputEditorInfo() && written.equals(lastDisplay) &&
                written.equals(pending.original) && lastReading!=null &&
                (separator || boundaryUntil>0 && SystemClock.uptimeMillis()<=boundaryUntil) &&
                !QwertyCorrection.OFF.equals(mode(ime));
    }

    // Enter before the idle timer can convert a kana draft for the first time.
    // A matching display alone is insufficient: the native commit must attest
    // both the whole new surface and the same reading as the selected draft.
    boolean sameNativeCommit(String incoming,String proof) {
        if(proof==null || proof.isEmpty() || proof.length()>600 || incoming.isEmpty() ||
                lastReading==null || lastReading.isEmpty())return false;
        StringBuilder display=new StringBuilder(),reading=new StringBuilder();
        for(String line:proof.split("\n")) {
            int cut=line.indexOf('\t');
            if(cut<=0 || cut==line.length()-1 || line.indexOf('\t',cut+1)!=-1)return false;
            display.append(line,0,cut);reading.append(line,cut+1,line.length());
        }
        if(!incoming.contentEquals(display))return false;
        String from=lastReading, to=reading.toString();
        if(from.length()!=to.length())return false;
        for(int i=0;i<from.length();i++){
            char a=from.charAt(i),b=to.charAt(i);
            if(a>='ａ' && a<='ｚ')a-=0xfee0;
            if(b>='ａ' && b<='ｚ')b-=0xfee0;
            if(a!=b && !(a=='n' && b=='ん' && i==from.length()-1))return false;
        }
        return true;
    }

    /** Consume a choice exactly once, even on an invalid boundary. */
    String commit(InputMethodService ime, String written, String value, boolean separator, boolean finishing) {
        try {
            return prepare(ime,written,value,separator,finishing);
        } finally {
            clear();
        }
    }

    CorrectionReading conversion(InputMethodService ime) {
        if (language!=Language.JAPANESE || pending==null || !pending.selected || !pending.explicit
                || QwertyCorrection.OFF.equals(mode(ime)) || !MozkeyBridge.isBound()
                || MozkeyBridge.cursorInside() || MozkeyBridge.temporaryAscii()) return null;
        return CorrectionReading.plan(pending,lastReading,SegmentStrip.parseSegments(MozkeyBridge.segments()));
    }

    private String prepare(InputMethodService ime, String written, String value, boolean separator, boolean finishing) {
        Choice c = pending;
        if (field==null || !written.equals(lastDisplay) || !value.startsWith(written) ||
                c!=null && !written.equals(c.original)) return null;
        String mode = mode(ime);
        if (QwertyCorrection.OFF.equals(mode)) return null;
        if (KeyErrors.hasNumber(written) && !numbersEnabled(ime)) return null;
        String tail = value.substring(written.length());
        if (!tail.isEmpty() && (tail.length() != 1 || " \n　。、!?！？,.".indexOf(tail.charAt(0)) < 0)) return null;
        boolean boundary = separator || !tail.isEmpty() ||
            (boundaryUntil > 0 && SystemClock.uptimeMillis() <= boundaryUntil);
        boolean manual=c!=null && c.explicit;
        if (finishing && !manual && !boundary) return null; // e.g. focus loss
        boolean auto=c!=null && !manual && c.selected && boundary && QwertyCorrection.AUTO.equals(mode);
        String result=manual || auto ? c.at(c.index) : written;
        return result+tail;
    }
}
