// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.function.BooleanSupplier;

/**
 * Bounded edit traversal over the same compact public spelling index
 * used for constrained decoding. Score edits in the original alignment so
 * a low-confidence prefix cannot prune every later dictionary match.
 */
final class RomanSearch {
    static final int FEATURES=40, WIDE_FEATURES=56;
    final boolean wide,combined;
    static final int KEEP=32;
    private static final int[] EDGES=new int[26];
    static {
        for(int i=0;i<26;i++) for(char c:QwertyCorrection.NEIGHBORS[i].toCharArray())
            EDGES[i]|=1<<(c-'a');
    }
    static final class Hit {
        final String keys,word;
        final float[] features;
        final float prior;
        final long edits;
        Hit(String keys,String word,float[] features,float prior,long edits) {
            this.edits=edits;
            this.keys=keys;
            this.word=word;
            this.features=features;
            this.prior=prior;
        }
    }
    private final QwertyCorrection model;
    private final ReadingIndex index=ReadingIndex.INSTANCE;
    private final RomajiDetector roman=new RomajiDetector();
    private final String typed,keys;
    private final int n;
    private final int kana;
    private final float[] scores;
    private final char[] path;
    private final BooleanSupplier cancelled;
    private final int[] op=new int[3],offset=new int[3],to=new int[3];
    private final float[] delta=new float[3],relative=new float[3],margin=new float[3];
    private final boolean[] vowel=new boolean[3];
    private float potential,peak,runner;
    private int changed;
    private int budget=16000;
    private final float[] top;
    final Hit[] hits=new Hit[KEEP];
    int size;

    RomanSearch(QwertyCorrection model,String typed,String keys,int kana,float[] logits,BooleanSupplier cancelled) {
        this(model,typed,keys,kana,logits,cancelled,false);
    }
    RomanSearch(QwertyCorrection model,String typed,String keys,int kana,float[] logits,BooleanSupplier cancelled,
                boolean wide) {
        this(model,typed,keys,kana,logits,cancelled,wide,false);
    }

    RomanSearch(QwertyCorrection model,String typed,String keys,int kana,float[] logits,BooleanSupplier cancelled,
                boolean wide,boolean combined) {
        this.wide=wide;
        this.combined=combined;
        if (wide) budget=combined ? 32768 : 24576;
        this.model=model;
        this.typed=typed;
        this.keys=keys;
        this.scores=logits;
        this.kana=kana;
        this.cancelled=cancelled;
        n=keys.length();
        path=new char[n+(wide ? 3 : 2)];
        top=new float[2*n+1];
        if (index==null || n<5 || n>22 || kana==0) return;
        for(int i=0;i<n;i++) if (keys.charAt(i)<'a' || keys.charAt(i)>'z') return;
        for(int h=0;h<=2*n;h++) {
            int at=head(h/2,h%2==0);
            int same=h%2==0 ? 26 : keys.charAt(h/2)-'a';
            float best=scores[at+same];
            for(int j=0;j<27;j++) best=Math.max(best,scores[at+j]);
            float gain=best-scores[at+same];
            if (gain>0) changed++;
            potential+=gain;
            if (gain>=peak) { runner=peak; peak=gain; }
            else runner=Math.max(runner,gain);
            top[h]=best;
        }
        walk(index.root,0,0,0);
    }
    static RomanSearch from(QwertyCorrection model,RomanNet net,String typed) {
        return from(model,net,typed,false);
    }
    static RomanSearch from(QwertyCorrection model,RomanNet net,String typed,boolean wide) {
        if (!model.extraAllowed(typed,null) || KeyErrors.hasNumber(typed)) return null;
        String normalized=RomajiDetector.normalizedReading(typed);
        if (normalized==null) return null;
        String keys=RomajiDetector.lettersForReading(normalized,false);
        if (keys==null || keys.length()<5 || keys.length()>22 || model.englishWord(keys)) return null;
        int kana=0;
        for(int i=0;i<typed.length();i++) if (typed.charAt(i)>='ぁ' && typed.charAt(i)<='ゖ') kana++;
        if (kana==0 || kana==typed.length() && keys.length()<6) return null;
        return new RomanSearch(model,typed,keys,kana,net.scores(keys),null,wide);
    }

    private int prefixState;
    boolean prefix() {
        if(prefixState==0)prefixState=prefixExists()?1:-1;
        return prefixState>0;
    }
    private boolean prefixExists() {
        int state=index.root;
        for(int i=0;i<n;i++) {
            state=index.next(state,keys.charAt(i)-'a');
            if(state<0) return false;
        }
        return index.outgoing(state)!=0;
    }

    private static int head(int i,boolean gap) { return (i+1)*RomanNet.OUTPUT+(gap?27:0); }

    private void edit(int e,int kind,int i,int letter) {
        op[e]=kind;
        offset[e]=i;
        to[e]=letter;
    }

    // Most paths fail before reaching a word. Compute feature values only
    // for complete spellings; traversal order and budgets stay identical.
    private void measure(int e) {
        int i=offset[e],letter=to[e],kind=op[e];
        boolean gap=kind==2;
        vowel[e]=letter<26 && "aiueo".indexOf('a'+letter)>=0;
        int pos=head(i,gap), prev=gap ? 26 : keys.charAt(i)-'a';
        delta[e]=scores[pos+letter]-scores[pos+prev];
        relative[e]=scores[pos+letter]-top[2*i+(gap?0:1)];
        margin[e]=top[2*i+(gap?0:1)]-scores[pos+prev];
        if (kind==4) {
            int next=head(i+1,false);
            delta[e]+=scores[next+prev]-scores[next+letter];
            relative[e]+=scores[next+prev]-top[2*i+3];
            margin[e]+=top[2*i+3]-scores[next+letter];
        }
    }

    private void tail(int state,int i,int pos,int e,int special) {
        for (int j=i;j<n;j++) {
            state=index.next(state,keys.charAt(j)-'a');
            if (state<0) return;
        }
        if (!index.complete(state)) return;
        if(i<n)keys.getChars(i,n,path,pos);
        save(pos+n-i,e,special);
    }

    // A final edit has exactly one remaining continuation. Avoid creating
    // its edit record unless the unchanged suffix is a complete spelling.
    private void branch(int state,int i,int pos,int e,int kind,int key,int letter) {
        if (e+1<(wide?3:2)) {
            edit(e,kind,key,letter);
            walk(state,i,pos,e+1);
            return;
        }
        if (--budget<0) return;
        if ((budget&127)==0 && cancelled!=null && cancelled.getAsBoolean()) { budget=0; return; }
        for(int j=i;j<n;j++) {
            state=index.next(state,keys.charAt(j)-'a');
            if(state<0)return;
        }
        if(!index.complete(state))return;
        edit(e,kind,key,letter);
        if(i<n)keys.getChars(i,n,path,pos);
        save(pos+n-i,e+1,combined && pair(e+1)?2:0);
    }

    private void walk(int state,int i,int pos,int e) {
        if (--budget<0) return;
        if ((budget&127)==0 && cancelled!=null && cancelled.getAsBoolean()) { budget=0; return; }
        if ((!wide || combined) && i==n && e>0 && index.complete(state)) save(pos,e,combined && pair(e) ? 2 : 0);
        int next=index.outgoing(state);
        if (i<n) {
            int x=keys.charAt(i)-'a';
            // Follow the exact path first. It also supplies the prefix for
            // edits near the end, which occur often during composition.
            if ((next&(1<<x))!=0) {
                path[pos]=(char)('a'+x);
                walk(index.next(state,x),i+1,pos+1,e);
            }
            // One distant key, or three local mistakes. Do not combine a
            // distant substitution with other edits in the wider pass.
            if (wide && e==0) {
                int rest=next&~(EDGES[x]|1<<x);
                while (rest!=0 && --budget>0) {
                    int q=Integer.numberOfTrailingZeros(rest);
                    rest&=rest-1;
                    path[pos]=(char)('a'+q);
                    edit(e,1,i,q);
                    tail(index.next(state,q),i+1,pos+1,1,1);
                }
            }
            int near=next&EDGES[x];
            while (near!=0 && budget>0) {
                int q=Integer.numberOfTrailingZeros(near);
                near&=near-1;
                path[pos]=(char)('a'+q);
                branch(index.next(state,q),i+1,pos+1,e,1,i,q);
            }
            if (i+1<n && keys.charAt(i)!=keys.charAt(i+1)) {
                int q=keys.charAt(i+1)-'a';
                int a=index.next(state,q), b=a<0 ? -1 : index.next(a,x);
                if (b>=0) {
                    path[pos]=(char)('a'+q);
                    path[pos+1]=(char)('a'+x);
                    branch(b,i+2,pos+2,e,4,i,q);
                }
            }
            if (n>=6 && (e==0 || op[e-1]!=2 || offset[e-1]!=i)) {
                branch(state,i+1,pos,e,3,i,26);
            }
        }
        // Consecutive missing keys share a single gap in the network.
        // Keep a separate indicator so the scorer can learn its calibration.
        boolean pair=wide && (e==1 && op[0]==2 && offset[0]==i ||
                combined && e==2 && op[1]==2 && offset[1]==i && !pair(e));
        if (i==n && e==0 || e>0 && (op[e-1]==2 && offset[e-1]==i && !pair ||
                op[e-1]==3 && offset[e-1]+1==i)) return;
        while (next!=0 && budget>0) {
            int q=Integer.numberOfTrailingZeros(next);
            next&=next-1;
            path[pos]=(char)('a'+q);
            if (pair && !combined) {
                --budget;
                edit(e,2,i,q);
                tail(index.next(state,q),i,pos+1,2,2);
            } else branch(index.next(state,q),i,pos+1,e,2,i,q);
        }
    }

    private boolean pair(int e) {
        for(int j=1;j<e;j++) if(op[j-1]==2 && op[j]==2 && offset[j-1]==offset[j]) return true;
        return false;
    }

    private void save(int length,int e,int special) {
        if (length<5) return;
        for(int j=0;j<e;j++)measure(j);
        float gain=delta[0]+(e>=2 ? delta[1] : 0)+(e==3 ? delta[2] : 0);
        float prior=gain-.65f*e;
        if (combined) {
            // The network can insert one letter at a time. Avoid ruling out
            // a missed syllable because both letters share the same logit.
            if (special==2) for(int j=1;j<e;j++) {
                if(op[j]==2 && op[j-1]==2 && offset[j-1]==offset[j])
                    prior-=Math.min(delta[j-1],delta[j])*.8f;
            }
            prior-=Math.max(0,e-1)*.6f;
        }
        if (size==KEEP && prior<=hits[KEEP-1].prior) return;
        String k=new String(path,0,length);
        if (k.startsWith(keys)) return;
        String word=roman.candidateKana(k);
        if (word==null || word.length()<4 || word.equals(typed) || !model.knownReading(word)) return;
        int at=0;
        while (at<size && hits[at].prior>=prior) {
            if (hits[at].word.equals(word)) return;
            at++;
        }
        int end=at;
        while (end<size && !hits[end].word.equals(word)) end++;
        if (end==size && size<KEEP) size++;
        if (end>=KEEP) end=KEEP-1;
        if (end>at) System.arraycopy(hits,at,hits,at+1,end-at);
        float[] f=new float[combined ? 76 : wide ? WIDE_FEATURES : FEATURES];
        f[0]=gain;
        f[1]=gain-potential;
        f[2]=peak;
        f[3]=runner;
        f[4]=changed;
        f[5]=n;
        f[6]=kana==typed.length()?1:0;
        f[7]=typed.length()-kana;
        f[8]=length-n;
        f[9]=word.length()-typed.length();
        f[10]=e;
        f[11]=e>=2 ? (offset[e-1]-offset[0])/(float)n : 0f;
        f[12]=KeyErrors.vowels(keys,k)!=KeyErrors.FAR ? 1:0;
        f[13]=word.indexOf('っ')>=0 ? 1:0;
        f[14]=typed.indexOf('ん')>=0 ? 1:0;
        f[15]=typed.indexOf('っ')>=0 ? 1:0;
        for(int j=0;j<e;j++) {
            int b=16+12*j,i=offset[j];
            f[b]=delta[j];
            f[b+1]=relative[j];
            f[b+2]=margin[j];
            f[b+2+op[j]]=1f;
            f[b+7]=vowel[j]?1:0;
            f[b+8]=i/(float)n;
            f[b+9]=i==0 ? 1:0;
            f[b+10]=i>=n-1 ? 1:0;
            f[b+11]=i>0 && (keys.charAt(i-1)-'a'==to[j] ||
                    i<n && keys.charAt(i-1)==keys.charAt(i)) ? 1:0;
        }
        if (wide) {
            f[52]=special==1 ? 1f : 0f;
            f[53]=special==2 ? 1f : 0f;
            f[54]=prefix() ? 1f : 0f;
            f[55]=e==3 ? (offset[1]-offset[0])/(float)n : 0f;
        }
        if (combined) {
            int gaps=0,neighbors=0,swaps=0,extras=0;
            int side=0,diag=0,sameShift=0,nearSpace=0;
            int sameType=0,consonants=0,leadingVowel=0,matchPrevious=0;
            for (int j=0;j<e;j++) {
                int i=offset[j],kind=op[j];
                if (kind==2) {
                    gaps++;
                    if (i<n && vowel[j]==("aiueo".indexOf(keys.charAt(i))>=0)) sameType++;
                    if (!vowel[j]) consonants++;
                    if (i==0 && vowel[j]) leadingVowel++;
                    if (i>0 && keys.charAt(i-1)-'a'==to[j]) matchPrevious++;
                } else if (kind==1) {
                    neighbors++;
                    int move=horizontal(keys.charAt(i),(char)('a'+to[j]));
                    if (move!=0) { side++; sameShift+=move; } else diag++;
                } else if (kind==3) extras++;
                else swaps++;
                if (j>0 && i-offset[j-1]<=1) nearSpace++;
            }
            f[56]=gaps; f[57]=neighbors; f[58]=swaps; f[59]=extras;
            f[60]=side; f[61]=diag; f[62]=Math.abs(sameShift); f[63]=nearSpace;
            f[64]=sameType; f[65]=consonants; f[66]=leadingVowel; f[67]=matchPrevious;
            f[68]=model.japanesePenalty(word);
            f[69]=e>1 && op[0]==2 && op[1]==2 ? 1:0;
            f[70]=e>1 && offset[0]==0 && offset[e-1]>=n-1 ? 1:0;
            f[71]=length;
            f[72]=prior;
            f[73]=kana;
            f[74]=word.length();
            f[75]=KeyErrors.drift(keys,k)<KeyErrors.FAR ? 1:0;
        }
        hits[at]=new Hit(k,word,f,prior,combined ? edits(op,offset,to,e) : 0);
    }

    private static int horizontal(char a,char b) {
        String row="qwertyuiop asdfghjkl zxcvbnm";
        int d=row.indexOf(b)-row.indexOf(a);
        return Math.abs(d)==1 ? d : 0;
    }

    /** Compact gap and transposition positions for the omission ranker. */
    private static long edits(int[] type,int[] pos,int[] target,int count) {
        long code=0;
        for(int j=0;j<count;j++) if(type[j]==2 || type[j]==4)
            code=(code<<13)|(type[j]<<10)|(pos[j]<<5)|target[j];
        return code;
    }
}
