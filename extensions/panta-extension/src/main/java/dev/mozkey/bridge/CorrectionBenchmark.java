// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.app.ActivityManager;
import android.content.Context;
import dev.mozkey.bridge.meltype.DictionaryLoader;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Optional synthetic candidate search. No editor, user lexicon, or persistence. */
final class CorrectionBenchmark {
    static final String[] LABELS={"超軽量","標準","フル"};
    // The two layouts already use different stored values.
    private static final String[] VALUES={"lite","off","on"};
    private static final String[] ROMAN={"ありがつお","こんいりじゃ","おねがいしあす","きかう","ものｍｒし",
            "とうきょお","こんばｂは","ありが5う","おつかれさな","にほんふぉ"};
    private static final int ROUNDS=3;
    private static final long BUDGET_NS=9_000_000_000L;
    // End-to-end engine work can run off the UI thread. Reserve time for rendering.
    static final long TARGET_NS=35_000_000L;

    static final class Timing {
        final long median, p90;
        Timing(long[] times) {
            Arrays.sort(times);
            median=times[(times.length-1)/2];
            p90=times[(times.length*9+9)/10-1];
        }
        String describe() {
            return String.format(Locale.JAPAN,"%.1f / %.1f ms",median/1e6,p90/1e6);
        }
    }

    static final class Result {
        final Timing[] times=new Timing[3];
        String note="";

        int recommendation() {
            if (times[0]==null) return -1;
            for (int i=2;i>0;i--) {
                if (times[i]!=null && times[i].p90<=TARGET_NS) return i;
            }
            return 0;
        }

        String summary() {
            int best=recommendation();
            if (best<0) return note.isEmpty() ? "測定できませんでした" : note;
            StringBuilder b=new StringBuilder();
            for (int i=0;i<times.length;i++) {
                if (times[i]!=null) b.append(LABELS[i]).append("　").append(times[i].describe()).append('\n');
            }
            if (times[best].p90>TARGET_NS) b.append("超軽量でも時間がかかります。ほかのアプリを閉じて再測定できます。\n");
            if (!note.isEmpty()) b.append(note).append('\n');
            if (best==0) b.append("超軽量にするとグライド入力の追加候補も止まります。\n");
            return b.toString().trim();
        }

        String current(Context c) {
            Settings.Item setting=InputOptions.item(Settings.QWERTY_DEEP);
            String value=InputOptions.value(Settings.prefs(c),setting);
            for(int i=0;i<3;i++) if(VALUES[i].equals(value))return LABELS[i];
            return "端末に合わせる";
        }

        void apply(Context c) {
            int index=recommendation();
            if (index<0) return;
            InputOptions.select(Settings.prefs(c),
                    InputOptions.item(Settings.QWERTY_DEEP),
                    VALUES[index]);
        }
    }

    private static boolean room(Context ctx,int mib) {
        Runtime vm=Runtime.getRuntime();
        if (vm.maxMemory()-vm.totalMemory()+vm.freeMemory() < (long)mib*1024*1024) return false;
        ActivityManager am=(ActivityManager)ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am==null) return false;
        ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        return !info.lowMemory;
    }

    private static QwertyCorrection dictionary(Context c) throws IOException {
        QwertyCorrection loaded=QwertyInput.loadedModel();
        if (loaded!=null) return loaded;
        try(InputStream in=c.getAssets().open("mozkey/meltype/meltype_dict.zip")) {
            return QwertyCorrection.configured(DictionaryLoader.fromZipStream(in),false,true);
        }
    }

    static Result run(Context c,BooleanSupplier cancelled) {
        Result result=new Result();
        try {
            if (!room(c,16)) {
                result.note="空きメモリが少ないため、測定を見送りました";
                return result;
            }
            QwertyCorrection model=dictionary(c);
            boolean full=QwertyInput.supportsLarge(c) && room(c,48);
            if (!full) result.note="端末のメモリまたは Android のバージョンを考慮し、大型モデルの測定を省きました。";
            measure(result,model,full,cancelled);
        } catch (IOException | RuntimeException | LinkageError | OutOfMemoryError failure) {
            result.note="モデルを準備できませんでした。ほかのアプリを閉じて再測定してください。";
        }
        return result;
    }

    static void measure(Result result,QwertyCorrection model,boolean full,BooleanSupplier cancelled) {
        final long start=System.nanoTime();
        String[] cases=ROMAN;
        for(int level=0;level<(full?3:2);level++) {
            if(cancelled.getAsBoolean())return;
            boolean lite=level==0, deep=level==2;
            NeuralCorrection helper=null;
            RomanNet net=lite ? RomanModels.Ultra.NETWORK : deep ? RomanModels.Full.NETWORK : RomanModels.Standard.NETWORK;
            if (net==null) throw new IllegalStateException();
            if (deep) helper=new NeuralCorrection(net);
            long[] samples=new long[ROUNDS*cases.length];
            for(int pass=-1;pass<ROUNDS;pass++) {
                for(int i=0;i<cases.length;i++) {
                    if(cancelled.getAsBoolean())return;
                    if(System.nanoTime()-start>BUDGET_NS) {
                        result.note="測定時間の上限に達したため、完了した結果だけを使います。";
                        return;
                    }
                    String s=cases[(i+pass+1)%cases.length];
                    long t=System.nanoTime();
                    model.suggest(QwertyCorrection.Language.JAPANESE,s,true,true,null,lite,null,helper);

                    // The first pass warms up the model, indexes and runtime.
                    if(pass>=0) samples[pass*cases.length+i]=System.nanoTime()-t;
                }
            }
            result.times[level]=new Timing(samples);
        }
    }
}
