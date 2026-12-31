// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.QwertyCorrection.Match;

/** Evidence for omitted keys among an existing set of alternative readings.
 * Compare both networks on the original taps. No new network pass, string
 * identity, user data or position history. The model sees numeric rows only. */
final class OmissionInput {
    static final int DIMS=212, LIMIT=24;
    private static final String LEFT="qwertasdfgzxcvb", VOWELS="aiueo";
    final int size;
    private final RomanSearch q;
    private final String keys;
    private final float[] teacher;
    private final float[] scores;
    private final boolean[] visible;
    private final float[] context=new float[24];
    private final DriftPath.Rival first,second,firstLarge,secondLarge;
    private final int firstIndex,secondIndex;

    static boolean gap(RomanSearch.Hit h) {
        return h.features[56]>=1 && h.features[56]<=2 && h.features[58]==0 && h.features[59]==0;
    }
    static boolean shown(Match m,String word) {
        return m!=null && (word.equals(m.value)||word.equals(m.alternative)||word.equals(m.reserve));
    }

    static boolean useful(RomanSearch q,Match base) {
        if(q==null || q.size==0 || base!=null && (base.reserve!=null || base.confident))return false;
        for(int i=0;i<Math.min(q.size,LIMIT);i++)
            if(gap(q.hits[i]) && !shown(base,q.hits[i].word))return true;
        return false;
    }

    OmissionInput(RomanRank joint,RomanSearch search,String keys,Match base,float[] teacher,float[] primary) {
        first=base==null?null:DriftPath.compare(base.value,keys,primary);
        second=base==null?null:DriftPath.compare(base.alternative,keys,primary);
        firstLarge=base==null?null:DriftPath.compare(base.value,keys,teacher);
        secondLarge=base==null?null:DriftPath.compare(base.alternative,keys,teacher);
        int a=-1,bx=-1;
        this.q=search; this.keys=keys; this.teacher=teacher;
        this.size=Math.min(search.size,LIMIT);
        this.scores=new float[size];this.visible=new boolean[size];
        int best=-1;
        context[0]=-18;context[1]=-18;context[2]=-18;context[3]=-18;
        context[4]=-18;context[5]=-18;context[6]=-18;context[7]=-18;
        for(int i=0;i<size;i++) {
            RomanSearch.Hit h=q.hits[i];
            float z=scores[i]=Math.max(-18f,Math.min(18f,joint.score(q,i)));
            if(z>context[0]) {context[1]=context[0];context[0]=z;best=i;}
            else if(z>context[1])context[1]=z;
            boolean current=visible[i]=shown(base,h.word);
            if(current) {
                context[2]=Math.max(context[2],z);
                int b=h.word.equals(base.value) ? 3 : 4;
                if(b==3)a=i;else bx=i;
                context[b]=z;
                context[18+2*(b-3)]=h.features[56];
                context[19+2*(b-3)]=h.features[10];
                context[12]++;
            } else {
                context[5]=Math.max(context[5],z);
            }
            int b=gap(h)?6:7;
            context[b]=Math.max(context[b],z);
            if(b==6)context[8]++;
            if(h.features[53]>0)context[9]++;
            if(z>0)context[10]++;
            if(z>-2)context[11]++;
        }
        firstIndex=a;secondIndex=bx;
        context[13]=base==null?0:base.alternative==null?1:2;
        context[14]=best;
        context[15]=best>=0 && visible[best]?1:0;
        context[16]=base==null?0:base.value.length();
        context[17]=base==null||base.alternative==null?0:base.alternative.length();
        context[22]=q.size;
        context[23]=teacher==null?0:1;
    }

    private void aligned(float[] f,RomanSearch.Hit h) {
        int len=keys.length(),ng=0;
        long code=h.edits;
        // This class only receives insertions and adjacent substitutions.
        // Insertions are packed right to left. Preserve their order even
        // if both missing keys shared a single gap.
        int last=-1;
        while(code!=0) {
            int pos=(int)(code>>>5)&31;
            int ch=(int)code&31;
            int b=120+ng*12;
            char y=(char)('a'+ch);
            char prev=pos>0?keys.charAt(pos-1):0,next=pos<len?keys.charAt(pos):0;
            f[b]=pos/(float)len;
            f[b+1]=prev==y?1:0;f[b+2]=next==y?1:0;
            f[b+3]=VOWELS.indexOf(y)>=0?1:0;
            f[b+4]=y=='n'?1:0;
            f[b+5]=prev!=0 && LEFT.indexOf(prev)>=0 == (LEFT.indexOf(y)>=0)?1:0;
            f[b+6]=next!=0 && LEFT.indexOf(next)>=0 == (LEFT.indexOf(y)>=0)?1:0;
            f[b+7]=prev!=0 && QwertyCorrection.NEIGHBORS[ch].indexOf(prev)>=0?1:0;
            f[b+8]=next!=0 && QwertyCorrection.NEIGHBORS[ch].indexOf(next)>=0?1:0;
            if(teacher!=null) {
                int at=(pos+1)*RomanNet.OUTPUT+27;
                float m=teacher[at+26];int rank=0;
                for(int j=0;j<27;j++){
                    m=Math.max(m,teacher[at+j]);
                    if(teacher[at+j]>teacher[at+ch])rank++;
                }
                f[b+9]=teacher[at+ch]-teacher[at+26];
                f[b+10]=teacher[at+ch]-m;
                f[b+11]=rank;
            }
            if(last!=-1) {
                f[144]=last-pos;
                f[145]=last==pos?1:0;
                f[146]=f[123]==f[135]?1:0;
            }
            last=pos;ng++;
            code>>>=13;
        }
        if(teacher==null)return;
        int offset=0;
        for(int i=0;i<len;i++) {
            int at=(1+i)*RomanNet.OUTPUT;
            int a=keys.charAt(i)-'a';
            if(last==i)offset++;
            if(ng==2 && ((h.edits>>>5)&31)==i)offset++;
            int b=h.keys.charAt(i+offset)-'a';
            float m=teacher[at+a];
            for(int j=0;j<27;j++)m=Math.max(m,teacher[at+j]);
            if(a!=b){
                f[147]+=teacher[at+b]-teacher[at+a];
                f[148]+=teacher[at+b]-m;
            }
            f[149]+=m-teacher[at+a];
            f[150]=Math.max(f[150],m-teacher[at+a]);
            if(m>teacher[at+a])f[151]++;
        }
        f[152]=f[129]+f[141]+f[147];
        f[153]=f[152]-f[0];
        f[154]=f[130]+f[142]+f[148];
        f[155]=f[152]-f[149];
    }

    // Explain each already-visible word with the same edit costs. Strong
    // alternatives are hard negatives, including words outside the beam.
    private void rival(float[] f,int at,DriftPath.Rival r,DriftPath.Rival large,int rank) {
        if(r==null)return;
        f[at]=1;f[at+1]=r.edits;f[at+2]=r.cost;f[at+3]=r.logit;
        f[at+4]=r.matched;f[at+5]=r.prefix;f[at+6]=r.suffix;
        f[at+7]=r.length;f[at+8]=r.syllables;
        f[at+9]=r.edits-f[10];f[at+10]=r.cost-2*f[56]-f[57];
        f[at+11]=r.logit-f[0];f[at+12]=r.logit-(f[0]-f[1]);
        f[at+13]=r.length-f[5];f[at+14]=r.length-f[71];
        f[at+15]=r.edits<=2 ? 1:0;
        if(large!=null) {
            f[at+16]=large.logit;f[at+17]=large.logit-r.logit;
            f[at+18]=large.logit-f[152];f[at+19]=large.logit-f[149];
        }
        f[at+20]=rank;
        if(rank<0)return;
        RomanSearch.Hit other=q.hits[rank];
        f[at+21]=other.features[0]-f[0];
        f[at+22]=other.prior-f[72];
        f[at+23]=other.features[56];
        f[at+24]=other.features[57];
        f[at+25]=other.features[58]+other.features[59];
        f[at+26]=other.features[53];
        f[at+27]=other.features[68]-f[68];
    }

    String word(int index) {return q.hits[index].word;}

    Match finish(QwertyCorrection model,String draft,Match base,RomanRank rank,
                 java.util.function.BooleanSupplier cancelled) {
        if(rank==null)return base;
        int winner=-1;
        float best=-Float.MAX_VALUE,runner=best;
        for(int i=0;i<size;i++) {
            if(cancelled!=null && cancelled.getAsBoolean())return base;
            float[] f=features(i);
            if(f==null)continue;
            float score=rank.score(f);
            if(score<=runner || model.preserveCompound(draft,new Match(word(i),false))==null)continue;
            if(score>best) {runner=best;best=score;winner=i;}
            else runner=score;
        }
        if(winner<0 || best<-.6f || best-runner<.45f || cancelled!=null && cancelled.getAsBoolean())
            return base;
        // The same one-key omission can explain hundreds of words.
        // Require support from the original decoder and give a plausible
        // visible reading priority over an uncertain extra suggestion.
        RomanSearch.Hit top=q.hits[winner];
        if(best<.5f && (top.features[0]<-7f-2f*top.features[53] ||
                context[2]>.5f && scores[winner]<context[2]-.65f))return base;
        return Match.append(draft,base,word(winner));
    }

    float[] features(int i) {
        RomanSearch.Hit h=q.hits[i];
        if(visible[i] || !gap(h) || h.edits==0)return null;
        float[] f=new float[DIMS];
        System.arraycopy(h.features,0,f,0,76);
        f[76]=Math.min(14,size); f[77]=i;
        f[78]=h.prior-q.hits[0].prior;
        f[79]=size==1?12f:Math.min(12,h.prior-q.hits[i==0?1:0].prior);
        System.arraycopy(context,0,f,80,24);
        f[104]=scores[i];f[105]=scores[i]-context[0];f[106]=scores[i]-context[2];
        f[107]=scores[i]-context[5]; f[108]=scores[i]-context[6];f[109]=scores[i]-context[7];
        float runner=-18f,mass=0;
        for(int j=0;j<size;j++)if(i!=j) {
            if(scores[j]>scores[i])f[110]++;
            if(gap(q.hits[j]) && scores[j]>scores[i])f[111]++;
            if(!visible[j])runner=Math.max(runner,scores[j]);
            mass+=Math.exp(Math.min(12f,scores[j]-scores[i]));
        }
        f[112]=scores[i]-runner;
        f[113]=(float)(1./(1.+mass));
        f[114]=h.word.length()-context[16];
        f[115]=h.word.length()-context[17];
        f[116]=h.features[56]-context[18];
        f[117]=h.features[10]-context[19];
        f[118]=h.features[56]-context[20];
        f[119]=h.features[10]-context[21];
        aligned(f,h);
        rival(f,156,first,firstLarge,firstIndex);
        rival(f,184,second,secondLarge,secondIndex);
        return f;
    }
}
