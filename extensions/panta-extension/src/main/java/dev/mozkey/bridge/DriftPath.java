// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import dev.mozkey.bridge.QwertyCorrection.Match;
import java.util.function.BooleanSupplier;

/**
 * Coherent QWERTY offsets. Multiple adjacent slips can be explained by
 * a single hand position, or by opposite offsets for the two thumbs.
 * This search never sees a touch coordinate. It reuses the forward pass
 * on the current composition and can only fill an empty manual slot.
 */
final class DriftPath {
    private static final int[] CHOICES=new int[26],BACK=new int[26],LEFTWARD=new int[26],RIGHTWARD=new int[26];
    private static final boolean[] LEFT=new boolean[26];
    private static final int VOWELS=JapanesePrediction.mask("aiueo");
    static final int DIMS=116,KEEP=12;
    static {
        String keys=" qwertyuiop asdfghjkl zxcvbnm ";
        // A neighbour may be alphabetically later than the touched letter.
        for(int x=0;x<26;x++)LEFT[x]="qwertasdfgzxcvb".indexOf('a'+x)>=0;
        for(int x=0;x<26;x++) {
            char c=(char)('a'+x);
            int at=keys.indexOf(c);
            for(int dir:new int[]{-1,1}) {
                int y=keys.charAt(at+dir)-'a';
                if(y<0)continue;
                CHOICES[x]|=1<<y;
                if(dir<0)BACK[x]=y;
                // Two uniform directions and two mirrored directions.
                (dir<0 ? LEFTWARD : RIGHTWARD)[x]=dir<0?(LEFT[y]?5:9):(LEFT[y]?10:6);
            }
        }
    }
    static final class Hit {
        final String word;
        final float prior;
        final float[] f;
        Hit(String word,float prior,float[] f) { this.word=word;this.prior=prior;this.f=f; }
    }
    private final QwertyCorrection q;
    private final ReadingIndex index=ReadingIndex.INSTANCE;
    private final String draft,keys;
    private final int kana,n;
    private final float[] logits,top;
    private final char[] path;
    private final BooleanSupplier cancelled;
    private final RomajiDetector roman=new RomajiDetector();
    private final int[] positions=new int[24],symbols=new int[24],ops=new int[24];
    private final float[] gains=new float[24],losses=new float[24];
    private int budget=12288;
    private float potential,peak;
    private int changed,vowelCount;
    final Hit[] hits=new Hit[KEEP];
    int size;
    DriftPath(QwertyCorrection model,String text,String spelling,int count,float[] scores,BooleanSupplier cancel) {
        q=model;draft=text;keys=spelling;kana=count;logits=scores;cancelled=cancel;
        n=keys.length();top=new float[2*n+1];path=new char[n+4];
    }

    static int head(int i,boolean gap) {return (1+i)*RomanNet.OUTPUT+(gap?27:0);}

    // The early pass runs without rivals and does not touch the rival
    // features. The final pass may compare with one settled set of choices.
    private boolean searched;
    void search() {
        if(searched)return;
        searched=true;
        if(index==null || n<5 || n>19 || kana<2 || logits==null ||
                cancelled!=null && cancelled.getAsBoolean())return;
        for(int i=0;i<n;i++) {
            int x=keys.charAt(i)-'a';
            if(x<0 || x>=26)return;
            if((VOWELS&(1<<x))!=0)vowelCount++;
        }
        for(int h=0;h<=2*n;h++) {
            int at=head(h/2,h%2==0);
            int old=h%2==0 ? 26 : keys.charAt(h/2)-'a';
            float best=logits[at+old];
            for(int j=0;j<27;j++)best=Math.max(best,logits[at+j]);
            float gain=best-logits[at+old];
            if(gain>0)changed++;
            peak=Math.max(peak,gain);
            potential+=gain;top[h]=best;
        }
        if(n>=7)walk(index.root,0,0,0,0,15,0);
        if(n<=15 && kana<draft.length() && vowelCount*3<=n+2) {
            budget=Math.min(4096,budget);
            vowels(index.root,0,0,0);
        }
    }

    private void record(int k,int i,int y,int op) {
        positions[k]=i;
        symbols[k]=y;
        ops[k]=op;
    }

    private void measure(int k) {
        int i=positions[k],y=symbols[k],op=ops[k];
        int at=head(i,op==2);
        float score=logits[at+y];
        gains[k]=score-logits[at+(op==2?26:keys.charAt(i)-'a')];
        losses[k]=score-top[2*i+(op==2?0:1)];
    }

    private boolean stop() {
        if(--budget<0)return true;
        if((budget&127)==0 && cancelled!=null && cancelled.getAsBoolean()) {budget=0;return true;}
        return false;
    }

    private void walk(int state,int i,int p,int e,int special,int modes,int moved) {
        if(stop() || moved+n-i<3)return;
        if(i==n && e>=4 && index.complete(state))save(p,e,modes,special);
        int outgoing=index.outgoing(state);
        if(i<n) {
            char c=keys.charAt(i);
            int x=c-'a';
            int next=index.next(state,x);
            if(next>=0) {
                path[p]=c;
                walk(next,i+1,p+1,e,special,modes,moved);
            }
            for(int m=outgoing&CHOICES[x];m!=0 && budget>0;m&=m-1) {
                int y=Integer.numberOfTrailingZeros(m);
                int allowed=modes&(LEFTWARD[x]!=0 && BACK[x]==y?LEFTWARD[x]:RIGHTWARD[x]);
                if(allowed==0)continue;
                path[p]=(char)('a'+y);
                record(e,i,y,1);
                walk(index.next(state,y),i+1,p+1,e+1,special,allowed,moved+1);
            }
            if(special==0 && i>0 && c==keys.charAt(i-1)) {
                record(e,i,26,3);
                walk(state,i+1,p,e+1,3,modes,moved);
            }
        }
        if(special==0 && budget>0) {
            for(int m=outgoing;m!=0 && budget>0;m&=m-1) {
                int y=Integer.numberOfTrailingZeros(m);
                path[p]=(char)('a'+y);
                record(e,i,y,2);
                walk(index.next(state,y),i,p+1,e+1,2,modes,moved);
            }
        }
    }

    private void vowels(int state,int i,int p,int e) {
        if(stop())return;
        if(i==n && e>=3 && index.complete(state))save(p,e,0,4);
        if(i<n) {
            int x=keys.charAt(i)-'a',next=index.next(state,x);
            if(next>=0) {
                path[p]=keys.charAt(i);
                vowels(next,i+1,p+1,e);
            }
        }
        if(e>=4 || e>0 && positions[e-1]==i)return;
        for(int m=index.outgoing(state)&VOWELS;m!=0 && budget>0;m&=m-1) {
            int y=Integer.numberOfTrailingZeros(m);
            path[p]=(char)('a'+y);
            record(e,i,y,2);
            vowels(index.next(state,y),i,p+1,e+1);
        }
    }

    private void save(int length,int edits,int modes,int special) {
        if(length<8 || edits<3 || edits*5>length*4 && special!=4)return;
        float sum=0,relative=0;
        for(int j=0;j<edits;j++) {measure(j);sum+=gains[j];relative+=losses[j];}
        float prior=sum-.75f*edits-(special==4 || (modes&3)!=0?0:.9f);
        if(size==KEEP && hits[KEEP-1].prior>=prior)return;
        String word=roman.candidateKana(new String(path,0,length));
        if(word==null || word.length()<4 || word.equals(draft) || !q.knownReading(word))return;
        int i=0;
        while(i<size && hits[i].prior>=prior) {
            if(hits[i].word.equals(word))return;
            i++;
        }
        int end=i;
        while(end<size && !hits[end].word.equals(word))end++;
        if(end==size && size<KEEP)size++;
        end=Math.min(KEEP-1,end);
        if(end>i)System.arraycopy(hits,i,hits,i+1,end-i);
        float[] f=new float[DIMS];
        f[0]=n;f[1]=kana;f[2]=draft.length()-kana;
        f[3]=draft.length()==kana?1:0;f[4]=length-n;f[5]=word.length()-draft.length();
        f[6]=edits;f[7]=edits/(float)n;f[8]=sum;f[9]=relative;f[10]=sum-potential;
        f[11]=prior;f[12]=changed;f[13]=peak;f[14]=potential;f[15]=vowelCount;
        f[16]=special==4?1:0;f[17]=special==2?1:0;f[18]=special==3?1:0;
        f[19]=(modes&3)!=0?1:0;f[20]=Integer.bitCount(modes)>1?1:0;
        f[21]=positions[0]/(float)n;f[22]=positions[edits-1]/(float)n;
        f[23]=(positions[edits-1]-positions[0]+1)/(float)edits;
        int left=0,leftChanges=0,vowels=0,supported=0,consecutive=0,longest=0,streak=0;
        int types=0,repeats=0;
        float low=Float.MAX_VALUE,high=-Float.MAX_VALUE,worst=0f;
        for(int j=0;j<length;j++)if(LEFT[path[j]-'a'])left++;
        for(int j=0;j<edits;j++) {
            int k=positions[j],y=symbols[j];
            if(ops[j]==1 && LEFT[y])leftChanges++;
            if((VOWELS&(1<<y))!=0)vowels++;
            if(gains[j]>0)supported++;
            if(j>0 && positions[j-1]+1==k){consecutive++;streak++;}else streak=1;
            longest=Math.max(longest,streak);
            if(y<26)types|=1<<y;
            if(k>0 && k<n && keys.charAt(k)==keys.charAt(k-1))repeats++;
            low=Math.min(low,gains[j]);high=Math.max(high,gains[j]);worst=Math.min(worst,losses[j]);
            if(ops[j]!=1 && special!=4) {
                f[56]=k/(float)n;f[57]=gains[j];f[58]=losses[j];
                f[59]=(VOWELS&(1<<y))!=0?1:0;
            }
        }
        f[24]=left;f[25]=leftChanges;
        f[26]=special==4?0:Math.max(leftChanges/(float)Math.max(1,left),
                (edits-leftChanges-(special==0?0:1))/(float)Math.max(1,length-left));
        f[27]=consecutive;f[28]=longest;f[29]=vowels;f[30]=supported;
        f[31]=Integer.bitCount(types);
        for(int k=0;k<4;k++) {
            int j=k<3?k:edits-1;
            if(j>=edits || k==3 && edits<4)continue;
            int b=32+k*6;
            f[b]=gains[j];f[b+1]=losses[j];f[b+2]=positions[j]/(float)n;
            f[b+3]=(VOWELS&(1<<symbols[j]))!=0?1:0;
            f[b+4]=ops[j]==1?1:0;
            f[b+5]=positions[j]==0 || positions[j]>=n-1?1:0;
        }
        f[60]=low;f[61]=high;f[62]=worst;f[63]=repeats;
        f[64]=draft.indexOf('ん')>=0?1:0;f[65]=draft.indexOf('っ')>=0?1:0;
        f[66]=word.indexOf('っ')>=0?1:0;f[67]=word.indexOf('ん')>=0?1:0;
        hits[i]=new Hit(word,prior,f);
    }

    // Compare how readily each earlier suggestion explains the same taps.
    // An intact, one-edit or two-edit reading deserves priority over a
    // competing four-key interpretation even if that path looks regular.
    static final class Rival {
        int edits,cost,matched,prefix,suffix,syllables,length;
        float logit;
        Rival(String s,String input,float[] scores) {
            int n=input.length(),m=s.length();
            length=m;
            while(prefix<n && prefix<m && input.charAt(prefix)==s.charAt(prefix))prefix++;
            while(suffix<n-prefix && suffix<m-prefix &&
                    input.charAt(n-1-suffix)==s.charAt(m-1-suffix))suffix++;
            for(int i=0;i<Math.min(n,m);i++)if(input.charAt(i)==s.charAt(i))matched++;
            for(int j=0;j<m;j++)if((VOWELS&(1<<(s.charAt(j)-'a')))!=0)syllables++;
            int cols=m+1,rows=3*cols;
            int[] dist=new int[rows],penalty=new int[rows];
            float[] score=new float[rows];
            for(int j=1;j<=m;j++) {
                dist[j]=j;penalty[j]=j*2;
                score[j]=score[j-1]+scores[head(0,true)+s.charAt(j-1)-'a']-scores[head(0,true)+26];
            }
            for(int i=1;i<=n;i++) {
                int a=i%3*cols,b=(i+2)%3*cols,c=(i+1)%3*cols;
                int x=input.charAt(i-1)-'a',key=head(i-1,false),gap=head(i,true);
                float drop=scores[key+26]-scores[key+x];
                dist[a]=i;penalty[a]=i*2;score[a]=score[b]+drop;
                for(int j=1;j<=m;j++) {
                    int y=s.charAt(j-1)-'a';
                    int delta=x==y?0:1;
                    int p=x==y?0:QwertyCorrection.NEIGHBORS[x].indexOf('a'+y)>=0 ? 1:4;
                    int d=Math.min(dist[b+j-1]+delta,1+Math.min(dist[b+j],dist[a+j-1]));
                    int v=Math.min(penalty[b+j-1]+p,2+Math.min(penalty[b+j],penalty[a+j-1]));
                    if(i>=2 && j>=2 && input.charAt(i-2)-'a'==y && s.charAt(j-2)-'a'==x) {
                        d=Math.min(d,1+dist[c+j-2]);
                        v=Math.min(v,1+penalty[c+j-2]);
                    }
                    dist[a+j]=d;penalty[a+j]=v;
                    score[a+j]=Math.max(score[b+j-1]+(scores[key+y]-scores[key+x]),
                            Math.max(score[b+j]+drop,score[a+j-1]+(scores[gap+y]-scores[gap+26])));
                }
            }
            int idx=n%3*cols+m;
            edits=dist[idx];cost=penalty[idx];logit=score[idx];
        }
        boolean beats(Rival b) {
            return b==null || cost<b.cost || cost==b.cost && (edits<b.edits || edits==b.edits && logit>b.logit);
        }
        void copy(float[] f,int k) {
            f[k]=1;f[k+1]=edits;f[k+2]=cost;f[k+3]=logit;f[k+4]=matched;
            f[k+5]=prefix;f[k+6]=suffix;f[k+7]=length;f[k+8]=syllables;
            f[k+9]=edits-f[6];f[k+10]=cost-f[6];f[k+11]=logit-f[8];
            f[k+12]=logit-f[14];f[k+13]=length-f[0];f[k+14]=length-f[0]-f[4];
            f[k+15]=edits<=2?1:0;
        }
    }

    private Rival rival(String word) {return compare(word,keys,logits);}

    static Rival compare(String word,String keys,float[] logits) {
        if(word==null || logits==null)return null;
        Rival best=null;
        String first=RomajiDetector.lettersForReading(word,false);
        for(int i=0;i<2;i++) {
            String s=i==0?first:RomajiDetector.lettersForReading(word,true);
            if(s==null || i==1 && s.equals(first) || s.isEmpty() || s.length()>24)continue;
            boolean ok=true;
            for(int j=0;j<s.length();j++)if(s.charAt(j)<'a'||s.charAt(j)>'z'){ok=false;break;}
            if(!ok)continue;
            Rival r=new Rival(s,keys,logits);
            if(r.beats(best))best=r;
        }
        return best;
    }
    private Rival upper,lower;
    private boolean compared;

    float[] features(int i,Match base) {
        Hit h=hits[i];
        float[] f=h.f;
        f[68]=size;f[69]=i;f[70]=h.prior-hits[0].prior;
        f[71]=size==1?12f:Math.min(12,h.prior-hits[i==0?1:0].prior);
        if(base!=null) {
            if(!compared) {
                upper=rival(base.value); lower=rival(base.alternative); compared=true;
            }
            if(upper!=null)upper.copy(f,84);
            if(lower!=null)lower.copy(f,100);
            f[72]=1;f[73]=base.alternative!=null?1:0;
            for(int j=0;j<size;j++) {
                Hit other=hits[j];
                int b=other.word.equals(base.value)?74:other.word.equals(base.alternative)?79:-1;
                if(b<0)continue;
                f[b]=1;f[b+1]=other.prior-h.prior;f[b+2]=other.f[6];f[b+3]=other.f[16];f[b+4]=other.f[19];
            }
        }
        return f;
    }

    Match finish(Match base,RomanRank net) {
        return finish(base,net,false);
    }

    Match finish(Match base,RomanRank net,boolean preview) {
        search();
        if(size==0 || cancelled!=null && cancelled.getAsBoolean())return base;
        if(net==null)return base;
        float best=-Float.MAX_VALUE,next=best;
        int winner=-1;
        for(int i=0;i<size;i++) {
            String word=hits[i].word;
            if(base!=null && (word.equals(base.value) || word.equals(base.alternative)))continue;
            float score=net.score(features(i,base));
            if(score>best) {next=best;best=score;winner=i;}
            else next=Math.max(next,score);
        }
        if(winner<0 || cancelled!=null && cancelled.getAsBoolean())return base;
        // Demand stronger evidence to compete with a reading already offered.
        // A drift hit only fills a spare manual slot, even in automatic mode.
        float threshold=base==null?1.2f:2.5f;
        if(best<threshold || best-next<.25f)return base;
        String value=hits[winner].word;
        if(preview && (best<3f || best-next<1f))return base;
        if(q.preserveCompound(draft,new Match(value,false))==null)return base;
        return Match.append(draft,base,value);
    }
}
