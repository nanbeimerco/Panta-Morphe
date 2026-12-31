// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import dev.mozkey.bridge.QwertyCorrection.Match;
import java.util.function.BooleanSupplier;

/**
 * Extra manual choice for Japanese drafts with one or two number-row hits.
 * Each digit must align to the key below it or one column either side. The
 * two remaining edits can explain missed, swapped, repeated or adjacent keys.
 * All inputs are confined to one cancellable pass over the open composition.
 */
final class NumberRecovery {
    static final int DIMS=76,KEEP=12;
    private static final int[] NEAR=new int[26];
    static {
        for(int j=0;j<26;j++)for(char c:QwertyCorrection.NEIGHBORS[j].toCharArray())
            NEAR[j]|=1<<(c-'a');
    }
    static final class Hit {
        final String word;
        final float prior;
        final float[] data;
        Hit(String w,float p,float[] f){word=w;prior=p;data=f;}
    }
    final String keys;
    private final int n,kana;
    private final float[] scores;
    final Hit[] hits=new Hit[KEEP];
    int size;
    private final ReadingIndex index=ReadingIndex.INSTANCE;
    private final RomajiDetector roman=new RomajiDetector();
    private QwertyCorrection model;
    private String typed;
    private BooleanSupplier cancel;
    private final char[] path;
    private final int[] at=new int[4],letter=new int[4],kind=new int[4];
    private final float[] gain=new float[4],loss=new float[4];
    private final float[] top,margin;
    private float potential,peak;
    private int changed,budget=16384;
    private boolean searched;

    NumberRecovery(String keys,int kana,float[] scores) {
        this.keys=keys; n=keys.length(); this.kana=kana; this.scores=scores;
        path=new char[n+2]; top=new float[2*n+1];margin=new float[2*n+1];
    }

    private static int head(int h) {return (1+h/2)*RomanNet.OUTPUT+(h%2==0 ? 27 : 0);}

    void search(QwertyCorrection q,String draft,BooleanSupplier cancelled) {
        if(searched)return;
        searched=true;
        if(index==null || n<6 || n>22 || kana<2 || scores==null ||
                cancelled!=null && cancelled.getAsBoolean())return;
        StringBuilder plain=new StringBuilder(n);
        int digits=0;
        for(int i=0;i<n;i++) {
            char c=keys.charAt(i);
            if(KeyErrors.digit(c))digits++;
            else if(c>='a' && c<='z')plain.append(c);
            else return;
        }
        if(digits<1 || digits>2 || plain.length()<5)return;
        String bare=plain.toString(),reading=roman.candidateKana(bare);
        if(q.englishWord(bare) || reading!=null && q.knownReading(reading))return;
        for(int h=0;h<=2*n;h++) {
            int offset=head(h);
            char c=h%2==0?0:keys.charAt(h/2);
            boolean digit=KeyErrors.digit(c);
            float best=-Float.MAX_VALUE,next=best;
            for(int j=0;j<27;j++) {
                if(digit && (j==26 || KeyErrors.verticalCost(c,(char)('a'+j))==KeyErrors.FAR))continue;
                float v=scores[offset+j];
                if(v>=best){next=best;best=v;}else if(v>next)next=v;
            }
            top[h]=best; margin[h]=best-next;
            if(!digit) {
                float improvement=best-scores[offset+(h%2==0?26:c-'a')];
                if(improvement>0)changed++;
                potential+=improvement;
                peak=Math.max(peak,improvement);
            }
        }
        model=q; typed=draft; cancel=cancelled;
        walk(index.root,0,0,0,0);
    }

    private void edit(int k,int i,int action,int to) {
        int h=2*i+(action==2?0:1),offset=head(h);
        at[k]=i; kind[k]=action; letter[k]=to;
        float v=scores[offset+to];
        loss[k]=v-top[h];
        gain[k]=action==0 ? loss[k] : v-scores[offset+(action==2 ? 26 : keys.charAt(i)-'a')];
        if(action==4) {
            int nxt=head(h+2);
            float u=scores[nxt+keys.charAt(i)-'a'];
            loss[k]+=u-top[h+2];
            gain[k]+=u-scores[nxt+to];
        }
    }

    private void walk(int state,int i,int pos,int e,int d) {
        if(--budget<0)return;
        if((budget&127)==0 && cancel!=null && cancel.getAsBoolean()){budget=0;return;}
        if(i==n && index.complete(state))save(pos,e,d);
        int mask=index.outgoing(state);
        if(i<n) {
            char c=keys.charAt(i);
            if(KeyErrors.digit(c)) {
                int x=KeyErrors.NUMBERS.indexOf(c);
                for(int j=Math.max(0,x-1);j<=Math.min(9,x+1);j++) {
                    char y=KeyErrors.TOP.charAt(j);
                    int next=index.next(state,y-'a');
                    if(next<0)continue;
                    path[pos]=y;
                    edit(2+d,i,0,y-'a');
                    walk(next,i+1,pos+1,e,d+1);
                }
            } else {
                int x=c-'a',next=index.next(state,x);
                if(next>=0) {
                    path[pos]=c;
                    walk(next,i+1,pos+1,e,d);
                }
                if(e>=2)return;
                if(i+1<n && keys.charAt(i+1)!=c && !KeyErrors.digit(keys.charAt(i+1))) {
                    int y=keys.charAt(i+1)-'a',a=index.next(state,y),b=a<0?-1:index.next(a,x);
                    if(b>=0) {
                        path[pos]=keys.charAt(i+1); path[pos+1]=c;
                        edit(e,i,4,y);
                        walk(b,i+2,pos+2,e+1,d);
                    }
                }
                for(int near=NEAR[x]&mask;near!=0 && budget>0;near&=near-1) {
                    int y=Integer.numberOfTrailingZeros(near);
                    path[pos]=(char)('a'+y);
                    edit(e,i,1,y);
                    walk(index.next(state,y),i+1,pos+1,e+1,d);
                }
                if(i>0 && c==keys.charAt(i-1)) {
                    edit(e,i,3,26);
                    walk(state,i+1,pos,e+1,d);
                }
            }
        }
        if(e==2 || e==1 && kind[0]==3 && at[0]+1==i)return;
        for(int m=mask;m!=0 && budget>0;m&=m-1) {
            int y=Integer.numberOfTrailingZeros(m);
            path[pos]=(char)('a'+y);
            edit(e,i,2,y);
            walk(index.next(state,y),i,pos+1,e+1,d);
        }
    }
    private void save(int len,int e,int d) {
        if(len<6 || d==0)return;
        float dLoss=loss[2]+(d==2?loss[3]:0),editGain=0,editLoss=0;
        for(int j=0;j<e;j++){editGain+=gain[j];editLoss+=loss[j];}
        boolean pair=e==2 && kind[0]==2 && kind[1]==2 && at[0]==at[1];
        float prior=editGain+dLoss-.8f*e;
        if(pair)prior-=.8f*Math.min(gain[0],gain[1]);
        if(size==KEEP && prior<=hits[KEEP-1].prior)return;
        String word=roman.candidateKana(new String(path,0,len));
        if(word==null || word.length()<4 || !model.knownReading(word))return;
        int i=0;
        while(i<size && hits[i].prior>=prior) {
            if(word.equals(hits[i].word))return;
            i++;
        }
        int end=i;
        while(end<size && !word.equals(hits[end].word))end++;
        if(end==size && size<KEEP)size++;
        end=Math.min(KEEP-1,end);
        if(i<end)System.arraycopy(hits,i,hits,i+1,end-i);
        float[] f=new float[DIMS];
        f[0]=n;f[1]=kana;f[2]=typed.length()-kana-d;f[3]=d;f[4]=e;
        f[5]=len-n;f[6]=word.length()-typed.length();f[7]=dLoss;
        f[8]=editGain;f[9]=editLoss;f[10]=editGain+dLoss-potential;
        f[11]=peak;f[12]=changed;f[13]=potential;f[14]=pair?1:0;
        f[15]=typed.indexOf('っ')<0?0:1;f[16]=typed.indexOf('ん')<0?0:1;
        f[17]=e==2?(at[1]-at[0])/(float)n:0;
        f[18]=prior;f[19]=word.indexOf('っ')<0?0:1;
        for(int j=0;j<d;j++) {
            int k=2+j,x=24+8*j,p=at[k];
            char y=(char)('a'+letter[k]);
            f[x]=loss[k];f[x+1]=margin[2*p+1];
            f[x+2]=KeyErrors.verticalCost(keys.charAt(p),y)==6?1:0;
            f[x+3]="aiueo".indexOf(y)>=0?1:0;
            f[x+4]=p/(float)n;f[x+5]=p==0?1:0;f[x+6]=p==n-1?1:0;
            f[x+7]=p>0 && "aiueo".indexOf(keys.charAt(p-1))>=0?1:0;
        }
        for(int j=0;j<e;j++) {
            int x=40+12*j,p=at[j],distance=p-at[2];
            if(d==2 && Math.abs(p-at[3])<Math.abs(distance))distance=p-at[3];
            f[x]=gain[j];f[x+1]=loss[j];f[x+2]=margin[2*p+(kind[j]==2?0:1)];
            f[x+2+kind[j]]=1;
            f[x+7]="aiueo".indexOf('a'+letter[j])>=0?1:0;
            f[x+8]=p/(float)n;f[x+9]=p==0 || p>=n-1?1:0;
            f[x+10]=distance==1?1:0;f[x+11]=Math.abs(distance)/(float)n;
        }
        hits[i]=new Hit(word,prior,f);
    }

    float[] features(int j,Match base) {
        float[] f=hits[j].data;
        f[20]=size;f[21]=j;f[22]=hits[j].prior-hits[0].prior;
        f[23]=size==1?12f:Math.min(12f,hits[j].prior-hits[j==0?1:0].prior);
        if(base!=null) {
            f[64]=1;f[65]=base.alternative==null?0:1;
            for(int b=0;b<size;b++) {
                Hit other=hits[b];
                int x=other.word.equals(base.value)?66:other.word.equals(base.alternative)?71:-1;
                if(x<0)continue;
                f[x]=1;f[x+1]=b;f[x+2]=other.prior-hits[j].prior;
                f[x+3]=other.data[4];f[x+4]=other.data[7];
            }
        }
        return f;
    }

    private static final class Scorer {
        static final RomanRank NET=load();
        static RomanRank load() {
            try {
                String[] chunks=NumberRankWeights.chunks();
                RomanRank net=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return net.inputs==DIMS?net:null;
            } catch(RuntimeException | LinkageError invalid) {return null;}
        }
    }

    Match early(QwertyCorrection q,String draft,BooleanSupplier cancelled) {
        search(q,draft,cancelled);
        if(size!=1 || budget<=0 || cancelled!=null && cancelled.getAsBoolean())return null;
        RomanRank net=Scorer.NET;
        if(net==null)return null;
        float score=net.score(features(0,null));
        // The smaller model and a complete geometric search agree. Surface
        // that reading while the teacher checks for other possibilities.
        return score>=4f ? new Match(hits[0].word,false) : null;
    }

    Match finish(QwertyCorrection q,String draft,Match base,BooleanSupplier cancelled) {
        if(base!=null && (base.confident || base.reserve!=null))return base;
        search(q,draft,cancelled);
        if(size==0 || cancelled!=null && cancelled.getAsBoolean())return base;
        RomanRank net=Scorer.NET;
        if(net==null)return base;
        float best=-Float.MAX_VALUE,next=-Float.MAX_VALUE;
        String word=null;
        for(int j=0;j<size;j++) {
            String w=hits[j].word;
            if(base!=null && (w.equals(base.value) || w.equals(base.alternative)))continue;
            float score=net.score(features(j,base));
            if(score>best) {
                next=best;best=score;word=w;
            } else next=Math.max(next,score);
        }
        // Require stronger evidence when the first pass already has answers.
        float cutoff=base==null?0f:base.alternative==null?.5f:.85f;
        if(word==null || best<cutoff || best-next<.2f)return base;
        return Match.append(draft,base,word);
    }
}
