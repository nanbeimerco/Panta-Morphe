// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Small, read-only scorer of numeric alignment features (no word IDs). */
final class RomanRank {
    private static final int A=48,B=16;
    final int inputs;
    private static final class Holder {
        static final RomanRank MODEL=load();
        private static RomanRank load() {
            try {
                String[] chunks=RomanRankWeights.chunks();
                return new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
            } catch (RuntimeException | LinkageError invalid) { return null; }
        }
    }

    private static final class Wide {
        static final RomanRank MODEL=load();
        private static RomanRank load() {
            try {
                String[] chunks=RomanWideWeights.chunks();
                RomanRank model=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return model.inputs==60 ? model : null;
            } catch (RuntimeException | LinkageError invalid) { return null; }
        }
    }

    private static final class Joint {
        static final RomanRank MODEL=load();
        private static RomanRank load() {
            try {
                String[] chunks=RomanJointWeights.chunks();
                RomanRank model=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return model.inputs==80 ? model : null;
            } catch (RuntimeException | LinkageError invalid) { return null; }
        }
    }

    private static final class Reserve {
        static final RomanRank MODEL=load();
        private static RomanRank load() {
            try {
                String[] chunks=RomanReserveWeights.chunks();
                RomanRank model=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return model.inputs==ReserveInput.DIMS ? model : null;
            } catch (RuntimeException | LinkageError invalid) { return null; }
        }
    }

    private static final class Missing {
        static final RomanRank NET=load();
        private static RomanRank load() {
            try {
                String encoded=String.join("",OmissionWeights.chunks());
                byte[] data=java.util.Base64.getDecoder().decode(encoded);
                if(data.length!=OmissionWeights.BYTES)return null;
                RomanRank net=new RomanRank(data);
                return net.inputs==OmissionInput.DIMS ? net:null;
            } catch(RuntimeException | LinkageError invalid){return null;}
        }
    }

    private static final class Drift {
        static final RomanRank NET=load();
        private static RomanRank load() {
            try {
                String[] chunks=RivalRankWeights.chunks();
                RomanRank net=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return net.inputs==DriftPath.DIMS?net:null;
            } catch(RuntimeException | LinkageError invalid){return null;}
        }
    }

    /** Per-call scratch, only for the current reading. No editor or state is retained. */
    static final class Evidence {
        String keys,numberKeys;
        float[] logits;
        int kana;
        private RomanSearch initial,extended,combined;
        // Only the current inference has access to these two score arrays.
        // This path has no automatic mode and never replaces an earlier chip.
        float[] teacher;
        QwertyCorrection.Match addOmission(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                          java.util.function.BooleanSupplier cancelled) {
            if (offsetUsed || typed.length() < 4) return base;
            OmissionInput input=omissions(base);
            return input==null ? base:input.finish(model,typed,base,Missing.NET,cancelled);
        }

        OmissionInput omissions(QwertyCorrection.Match base) {
            if(confidence>=6f || keys==null || keys.length()>19 || Joint.MODEL==null ||
                    !OmissionInput.useful(combined,base))return null;
            return new OmissionInput(Joint.MODEL,combined,keys,base,teacher,logits);
        }
        private DriftPath drift;
        private boolean offsetUsed;
        float confidence;

        // Score competing edit patterns on one scale, reusing the small net's
        // activations. The existing choices are immutable. Costlier third
        // alternatives are confined to the large-model path.
        QwertyCorrection.Match joint(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                     java.util.function.BooleanSupplier cancelled) {
            if (logits==null || keys==null || keys.length()<5 || keys.length()>22 || kana<2 ||
                    kana==typed.length() && keys.length()<6 ||
                    base!=null && (base.confident || base.reserve!=null ||
                            confidence>=6f) || cancelled!=null && cancelled.getAsBoolean() ||
                    ReadingIndex.INSTANCE==null || model.compoundReading(typed) || model.shortCompound(typed) ||
                    model.modifierPhrase(typed))
                return base;
            // Leave an intact beginning for the IME's normal completions.
            ReadingIndex index=ReadingIndex.INSTANCE;
            int node=index.root;
            for(int i=0;i<keys.length() && node>=0;i++) node=index.next(node,keys.charAt(i)-'a');
            if(node>=0) return base;
            RomanRank rank=Joint.MODEL;
            if(rank==null) return base;
            if (combined==null) combined=new RomanSearch(model,typed,keys,kana,logits,cancelled,true,true);
            RomanSearch q=combined;
            if (q.size==0 || cancelled!=null && cancelled.getAsBoolean()) return base;
            float cutoff=base==null ? (kana==typed.length() ? 0f : -1f) :
                    base.alternative!=null ? .1f : -.2f;
            float best=-Float.MAX_VALUE,runner=-Float.MAX_VALUE;
            String first=null,second=null;
            for(int i=0;i<Math.min(12,q.size);i++) {
                String word=q.hits[i].word;
                if (base!=null && (base.value.equals(word) || word.equals(base.alternative))) continue;
                float score=rank.score(q,i);
                if(score<cutoff || model.preserveCompound(typed,new QwertyCorrection.Match(word,false))==null)
                    continue;
                if(score>best) {
                    runner=best; second=first;
                    best=score; first=word;
                } else if(score>runner) { runner=score; second=word; }
            }
            if(first==null || cancelled!=null && cancelled.getAsBoolean()) return base;
            if(base==null) return new QwertyCorrection.Match(first,second,false);
            if(base.alternative==null) return new QwertyCorrection.Match(base.value,first,false);
            return new QwertyCorrection.Match(base.value,base.alternative,first,false);
        }

        // A final candidate must justify its slot against every choice
        // already presented. This model never replaces or selects a chip.
        QwertyCorrection.Match complete(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                        java.util.function.BooleanSupplier cancelled) {
            base=reserveChoice(model,typed,base,cancelled);
            if(combined==null || confidence>=6f || keys==null || keys.length()<5 || keys.length()>19 ||
                    base!=null && (base.confident || base.reserve!=null) ||
                    cancelled!=null && cancelled.getAsBoolean())return base;
            if(drift==null)drift=new DriftPath(model,typed,keys,kana,logits,cancelled);
            QwertyCorrection.Match result=drift.finish(base,Drift.NET);
            offsetUsed=result!=base;
            return result;
        }

        QwertyCorrection.Match earlyDrift(QwertyCorrection model,String typed,
                                           java.util.function.BooleanSupplier cancelled) {
            if(combined==null || confidence>=6f || keys==null || keys.length()<5 || keys.length()>19 ||
                    cancelled!=null && cancelled.getAsBoolean() ||
                    reserveChoice(model,typed,null,cancelled)!=null)return null;
            drift=new DriftPath(model,typed,keys,kana,logits,cancelled);
            return drift.finish(null,Drift.NET,true);
        }

        QwertyCorrection.Match reserveChoice(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                         java.util.function.BooleanSupplier cancelled) {
            if(combined==null || combined.size==0 || confidence>=6f ||
                    base!=null && (base.confident || base.reserve!=null) ||
                    cancelled!=null && cancelled.getAsBoolean())return base;
            RomanRank rank=Reserve.MODEL;
            if(rank==null || Joint.MODEL==null)return base;
            ReserveInput in=new ReserveInput(Joint.MODEL,combined,base);
            String winner=null;
            float first=-Float.MAX_VALUE,runner=-Float.MAX_VALUE;
            for(int i=0;i<in.size;i++) {
                float[] f=in.features(i);
                if(f==null)continue;
                String word=combined.hits[i].word;
                float s=rank.score(f);
                if(s<=runner || model.preserveCompound(typed,
                        new QwertyCorrection.Match(word,false))==null)continue;
                if(s>first) {runner=first;first=s;winner=word;}
                else runner=s;
            }
            if(winner==null || cancelled!=null && cancelled.getAsBoolean())return base;
            float threshold=base==null ? 0f : base.alternative==null ? .10f : .20f;
            if(first<threshold || first-runner<.15f)return base;
            if(base==null)return new QwertyCorrection.Match(winner,false);
            return base.alternative==null ? new QwertyCorrection.Match(base.value,winner,false) :
                    new QwertyCorrection.Match(base.value,base.alternative,winner,false);
        }

        QwertyCorrection.Match offer(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                     java.util.function.BooleanSupplier cancelled) {
            return offer(model,typed,base,cancelled,false);
        }

        QwertyCorrection.Match offer(QwertyCorrection model,String typed,QwertyCorrection.Match base,
                                     java.util.function.BooleanSupplier cancelled,boolean wide) {
            if (logits==null || keys==null || keys.length()>22 || keys.length()<5 ||
                    base!=null && (base.confident || base.alternative!=null) ||
                    cancelled!=null && cancelled.getAsBoolean() ||
                    kana==typed.length() && model.modifierPhrase(typed)) return base;
            if (wide && kana==typed.length() && model.compoundReading(typed)) return base;
            RomanRank rank=wide ? Wide.MODEL : Holder.MODEL;
            if (rank==null) return base;
            RomanSearch q=wide ? extended : initial;
            if (q==null) {
                q=new RomanSearch(model,typed,keys,kana,logits,cancelled,wide);
                if (wide) extended=q;
                else initial=q;
            }
            if (q.size==0 || cancelled!=null && cancelled.getAsBoolean()) return base;
            // A valid prefix may be the beginning of a much longer word.
            // Do not let a weak alignment crowd out normal completion.
            float threshold=q.prefix() ? 2f : kana==typed.length() ? .4f : -.65f;
            if (base!=null) threshold=Math.max(.25f,threshold);
            // Wide matching runs last, for unused slots only. A correct
            // first answer, a prefix or an all-kana reading needs stronger
            // evidence. This stage never makes a selection automatically.
            if (wide) threshold=q.prefix() ? 3f : base!=null ? 2f : kana==typed.length() ? 1f : .5f;
            String first=null,second=null;
            float best=-Float.MAX_VALUE,next=-Float.MAX_VALUE;
            for(int i=0;i<Math.min(wide ? 8 : 10,q.size);i++) {
                String word=q.hits[i].word;
                if (base!=null && base.value.equals(word)) continue;
                float score=rank.score(q,i);
                if (score<threshold || model.preserveCompound(typed,
                        new QwertyCorrection.Match(word,false))==null) continue;
                if (score>best) {
                    next=best; second=first;
                    best=score; first=word;
                } else if (score>next) { second=word; next=score; }
            }
            if (first==null) return base;
            if (!wide) confidence=best;
            return base==null ? new QwertyCorrection.Match(first,second,false) :
                    new QwertyCorrection.Match(base.value,first,false);
        }
    }
    private final float[] mean,scale,w1,b1,w2,b2,w3;
    private final float b3;
    RomanRank(byte[] data) {
        ByteBuffer in=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int kind=in.getInt();
        if (kind==0x314b5250) inputs=44;
        else if (kind==0x324b5250) inputs=60;
        else if (kind==0x334b5250) inputs=80;
        else if (kind==0x344b5250) inputs=96;
        else if (kind==0x354b5250) inputs=72;
        else if (kind==0x364b5250) inputs=76;
        else if (kind==0x374b5250) inputs=84;
        else if (kind==0x384b5250) inputs=116;
        else if (kind==0x394b5250) inputs=88;
        else if (kind==0x424b5250) inputs=212;
        else throw new IllegalArgumentException("Invalid ranking model");
        mean=read(in,inputs);
        scale=read(in,inputs);
        w1=read(in,inputs*A); b1=read(in,A);
        w2=read(in,A*B); b2=read(in,B);
        w3=read(in,B); b3=in.getFloat();
        if (in.hasRemaining() || !Float.isFinite(b3)) throw new IllegalArgumentException("Invalid coefficients");
    }
    private static float[] read(ByteBuffer in,int count) {
        float[] a=new float[count];
        for(int i=0;i<count;i++) {
            float x=in.getFloat();
            if (!Float.isFinite(x)) throw new IllegalArgumentException("Expected finite coefficients");
            a[i]=x;
        }
        return a;
    }
    private static void linear(float[] x,float[] w,float[] b,float[] y) {
        int off=0;
        for (int j=0;j<y.length;j++) {
            float sum=b[j];
            for(int i=0;i<x.length;i++) sum+=x[i]*w[off++];
            y[j]=Math.max(0f,sum);
        }
    }
    float score(float[] features) {
        float[] x=new float[inputs],a=new float[A],b=new float[B];
        for(int j=0;j<inputs;j++) x[j]=Math.max(-8f,Math.min(8f,(features[j]-mean[j])*scale[j]));
        linear(x,w1,b1,a);
        linear(a,w2,b2,b);
        float output=b3;
        for(int i=0;i<B;i++) output+=b[i]*w3[i];
        return output;
    }
    float score(RomanSearch query,int i) {
        RomanSearch.Hit h=query.hits[i];
        float[] x=new float[inputs];
        int n=h.features.length;
        if (inputs!=n+4) throw new IllegalArgumentException("Feature shape");
        System.arraycopy(h.features,0,x,0,n);
        x[n]=Math.min(14,query.size);
        x[n+1]=i;
        x[n+2]=h.prior-query.hits[0].prior;
        x[n+3]=query.size==1?12f:Math.min(12f,h.prior-query.hits[i==0?1:0].prior);
        return score(x);
    }
}
