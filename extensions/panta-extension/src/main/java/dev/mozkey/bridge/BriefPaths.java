// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;

/** Tiny start/end index for short readings. All scoring stays on the glide
 * worker. No keyboard buffer, editor text or persistent path statistics. */
final class BriefPaths {
    private static final BriefPaths INDEX=load();
    private final int[] offset=new int[677];
    private final int[] keys;
    private static BriefPaths load() {
        try {
            String[] parts=BriefData.chunks();
            return new BriefPaths(java.util.Base64.getDecoder().decode(String.join("", parts)));
        } catch (RuntimeException|LinkageError unavailable) {return null;}
    }

    private BriefPaths(byte[] bytes) {
        if(bytes.length!=BriefData.BYTES || (bytes.length-4)%3!=0 || bytes[0]!='P' ||
                bytes[1]!='S' || bytes[2]!='H' || bytes[3]!='1')throw new IllegalArgumentException();
        keys=new int[(bytes.length-4)/3];
        int prev=-1;
        for(int i=0;i<keys.length;i++) {
            int at=4+3*i;
            int code=(bytes[at]&255)|((bytes[at+1]&255)<<8)|((bytes[at+2]&255)<<16);
            int n=(code>>>20)+2;
            if(n>4)throw new IllegalArgumentException();
            for(int j=0;j<n;j++)if((code>>>(5*j)&31)>=26)throw new IllegalArgumentException();
            int bin=(code&31)*26+(code>>>(5*(n-1))&31);
            if(bin<prev)throw new IllegalArgumentException();
            while(prev<bin)offset[++prev]=i;
            keys[i]=code;
        }
        while(prev<676)offset[++prev]=keys.length;
    }

    static final class Picks {
        final String[] words=new String[6];
        final float[] costs=new float[6],shape=new float[6];
        final int[] ranks=new int[6],lengths=new int[6];
        int count;
        float rawCost=99f;
        void add(String word,float cost,int rank,int length,boolean raw,float geometry) {
            if(raw)rawCost=Math.min(rawCost,cost);
            int end=0;
            while(end<count && !word.equals(words[end]))end++;
            if(end<count && costs[end]<=cost)return;
            if(end==words.length && cost>=costs[end-1])return;
            if(end==count && count<words.length)count++;
            int j=Math.min(end,count-1);
            while(j>0 && costs[j-1]>cost) {
                words[j]=words[j-1]; costs[j]=costs[j-1];shape[j]=shape[j-1]; ranks[j]=ranks[j-1]; lengths[j]=lengths[j-1];
                j--;
            }
            words[j]=word;costs[j]=cost;shape[j]=geometry;ranks[j]=rank;lengths[j]=length;
        }
    }

    static Picks rank(JapaneseGlide trace,String raw,float[] packed) {
        if(INDEX==null || trace==null || packed==null || packed.length<9 ||
                raw==null || raw.isEmpty() || trace.length<.85f || trace.length>28f)return null;
        return INDEX.find(trace,raw,packed);
    }

    private Picks find(JapaneseGlide path,String raw,float[] trail) {
        Picks out=null;
        char[] letters=null;
        RomajiDetector detector=null;
        for(int a=0;a<26;a++) {
            if(!path.possibleStart(a))continue;
            for(int b=0;b<26;b++) {
                int bin=26*a+b;
                float endpoint=path.endpoints(a,b);
                if(endpoint>.91f)continue;
                for(int i=offset[bin];i<offset[bin+1];i++) {
                    int code=keys[i],n=(code>>>20)+2;
                    float shape=path.briefCost(code,n,endpoint);
                    if(shape>.55f)continue;
                    if(out==null) {out=new Picks();letters=new char[4];detector=new RomajiDetector();}
                    for(int j=0;j<n;j++)letters[j]=(char)('a'+(code>>>(5*j)&31));
                    String spelling=new String(letters,0,n);
                    String word=detector.candidateKana(spelling);
                    if(word==null || word.length()<2)continue;
                    int pos=path.nativePosition(word);
                    float route=path.route(spelling,trail,null);
                    float value=shape+.18f*Math.min(.5f,route);
                    float adjusted=value-(pos==0?.065f:pos<3?.045f:pos<8?.026f:0);
                    out.add(word,adjusted,pos,n,word.equals(raw),value);
                }
            }
        }
        return out!=null && out.count>0?out:null;
    }

    private static final class Network {
        static final RomanRank MODEL=load();
        static RomanRank load() {
            try {
                String[] parts=BriefRankWeights.chunks();
                RomanRank m=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", parts)));
                return m.inputs==BriefFeatures.DIMS?m:null;
            } catch(RuntimeException|LinkageError unavailable) {return null;}
        }
    }

    static float[] scores(JapaneseGlide trace,Picks p,float[] packed) {
        RomanRank net=Network.MODEL;
        if(net==null)return null;
        float[][] rows=BriefFeatures.inputs(trace,p,packed);
        if(rows==null)return null;
        float[] logits=new float[p.count];
        for(int i=0;i<p.count;i++)logits[i]=rows[i]==null?-12f:net.score(rows[i]);
        return logits;
    }

    // Evaluated before returning to the input thread. It may protect a
    // plausible short reading or fill open slots. It cannot select a word.
    static final class Plan {
        final String word;
        final boolean protect,lead;
        final Plan more;
        Plan(String word,boolean protect,boolean lead) {
            this(word,protect,lead,null);
        }
        Plan(String word,boolean protect,boolean lead,Plan more) {
            this.word=word;this.protect=protect;this.lead=lead;this.more=more;
        }
        QwertyCorrection.Match apply(String raw,QwertyCorrection.Match base) {
            QwertyCorrection.Match first=primary(raw,base);
            return more==null ? first:more.apply(raw,first);
        }
        Plan then(Plan tail) {
            return new Plan(word,protect,lead,more==null?tail:more.then(tail));
        }
        private QwertyCorrection.Match primary(String raw,QwertyCorrection.Match base) {
            if(base!=null && base.confident && !protect)return base;
            if(word==null || word.equals(raw) || has(base,word))
                return protect && base!=null && base.confident?
                        new QwertyCorrection.Match(base.value,base.alternative,base.reserve,base.extra,false):base;
            if(base==null)return new QwertyCorrection.Match(word,false);
            if(base.extra!=null)return base;
            if(lead)return new QwertyCorrection.Match(word,base.value,base.alternative,base.reserve,false);
            if(base.reserve!=null)return new QwertyCorrection.Match(base.value,base.alternative,base.reserve,word,false);
            return QwertyCorrection.Match.append(raw,base,word);
        }
    }

    private static boolean has(QwertyCorrection.Match m,String word) {
        return m!=null && (word.equals(m.value) || word.equals(m.alternative) ||
                word.equals(m.reserve) || word.equals(m.extra));
    }

    // Try a missed interior key only in free manual slots. Use the actual
    // keyboard and compare the path projected through the remaining 2-3 keys.
    // The endpoints are never removed, and no prior candidate is evicted.
    static Plan plan(JapaneseGlide trace,String raw,float[] packed,QwertyCorrection.Match original) {
        Plan prior=normalPlan(trace,raw,packed,original);
        if(INDEX==null || trace==null || raw==null || raw.length()>2 || raw.isEmpty() ||
                packed==null || packed.length<9 || trace.length<.85f || trace.length>18f ||
                original!=null && (original.confident || original.extra!=null))return prior;
        QwertyCorrection.Match base=prior==null?original:prior.apply(raw,original);
        if(base!=null && (base.confident || base.extra!=null))return prior;
        if(intact(trace,raw)<.20f || trace.leadingCost()<.035f)return prior;
        if(base!=null && (intact(trace,base.value)<.056f ||
                base.alternative!=null && intact(trace,base.alternative)<.056f))return prior;
        Picks extra=INDEX.gaps(trace,raw,base);
        if(extra==null || extra.count==0)return prior;
        Plan third=extra.count>2 && base==null && extra.costs[2]-extra.costs[0]<.055f
                ?new Plan(extra.words[2],false,false):null;
        Plan tail=new Plan(extra.words[0],false,false);
        if(extra.count>1 && extra.costs[1]-extra.costs[0]<.08f && (base==null || base.reserve==null))
            tail=new Plan(extra.words[0],false,false,new Plan(extra.words[1],false,false,third));
        return prior==null?tail:prior.then(tail);
    }

    private static float intact(JapaneseGlide path,String raw) {
        if(raw.length()>3)return Float.MAX_VALUE;
        float best=Float.MAX_VALUE;
        String normal=RomajiDetector.lettersForReading(raw,false);
        for(int j=0;j<2;j++){
            String spelling=j==0?normal:RomajiDetector.lettersForReading(raw,true);
            if(spelling==null || spelling.length()<2 || spelling.length()>5 ||
                    j>0 && spelling.equals(normal))continue;
            int code=0;
            for(int k=0;k<spelling.length();k++) {
                int key=spelling.charAt(k)-'a';
                if(key<0 || key>=26)return best;
                code|=key<<(5*k);
            }
            float endpoint=path.endpoints(code&31,code>>>(5*(spelling.length()-1))&31);
            best=Math.min(best,path.briefCost(code,spelling.length(),endpoint));
        }
        return best;
    }

    private Picks gaps(JapaneseGlide path,String raw,QwertyCorrection.Match current) {
        Picks out=null;
        RomajiDetector converter=null;
        char[] letters=null;
        for(int a=0;a<26;a++) {
            if(!path.possibleStart(a))continue;
            for(int b=0;b<26;b++) {
                float endpoint=path.endpoints(a,b);
                if(endpoint>.20f)continue;
                int bin=a*26+b;
                for(int i=offset[bin];i<offset[bin+1];i++) {
                    int code=keys[i],n=(code>>>20)+2;
                    if(n<3)continue;
                    float best=Float.MAX_VALUE;
                    for(int skip=1;skip<n-1;skip++){
                        int at=5*skip,key=code>>>at&31;
                        if(key==(code>>>(at-5)&31) || key==(code>>>(at+5)&31))continue;
                        int mask=(1<<at)-1;
                        int shorter=(code&mask)|((code>>>5)&~mask);
                        float shape=path.briefCost(shorter,n-1,endpoint);
                        if(shape>.15f)continue;
                        float miss=path.nearest(key);
                        float score=shape+.007f*Math.min(7f,miss);
                        if(score<best)best=score;
                    }
                    if(best>.16f)continue;
                    if(out==null) {out=new Picks();letters=new char[4];converter=new RomajiDetector();}
                    for(int k=0;k<n;k++)letters[k]=(char)('a'+(code>>>(5*k)&31));
                    String word=converter.candidateKana(new String(letters,0,n));
                    if(word==null || word.length()<2 || word.equals(raw) || has(current,word))continue;
                    int pos=path.nativePosition(word);
                    float cost=best-(pos<3?.04f:pos<8?.02f:0);
                    out.add(word,cost,pos,n,false,best);
                }
            }
        }
        return out;
    }

    private static Plan normalPlan(JapaneseGlide trace,String raw,float[] packed,QwertyCorrection.Match original) {
        Picks p=rank(trace,raw,packed);
        if(p==null)return null;
        float best=p.costs[0],other=trace.leadingCost();
        boolean guard=original!=null && original.confident && !original.value.equals(p.words[0])
                && best<=.22f && best<=other+.04f;
        // A clipped path can collapse into a short double consonant.
        // Withhold auto-selection when this was not the first native
        // reading and the timing model sees no strong evidence for it.
        if(!guard && original!=null && original.confident && original.value.equals(p.words[0])
                && p.ranks[0]>0 && p.lengths[0]<=4 && original.value.indexOf('っ')>=0) {
            float[] check=scores(trace,p,packed);
            if(check!=null && check[0]<1.5f)return new Plan(null,true,false);
        }
        Plan keep=guard?new Plan(null,true,false):null;
        if(original!=null && original.confident && !guard || best>.32f || best>other)return keep;
        float[] z=scores(trace,p,packed);
        if(z==null)return keep;
        Plan normal=choose(p,raw,original,z,other,guard,keep);
        // A three-key spelling competes with far more four-key words.
        // Offer one additional, non-selected alternative only where it fits.
        if(raw.length()>2 || original!=null && (original.confident ||
                original.extra!=null || normal!=null && normal.word!=null && original.reserve!=null))
            return normal;
        boolean possible=false;
        for(int i=0;i<p.count;i++)
            if(p.lengths[i]==3 && p.costs[i]<=.35f && p.costs[i]<=other+.105f &&
                    !raw.equals(p.words[i]) && !has(original,p.words[i]) &&
                    (normal==null || !p.words[i].equals(normal.word)))possible=true;
        if(!possible)return normal;
        float[] opt=z.clone();
        // Correct the training odds, ln((1/2)/(60/1068)), for a second
        // proposal. Do not change the primary probabilities or order.
        for(int i=0;i<p.count;i++)if(p.lengths[i]==3)opt[i]+=2.2f;
        Plan next=choose(p,raw,original,opt,other,false,null);
        if(next==null || next.word==null || normal!=null && next.word.equals(normal.word))return normal;
        for(int i=0;i<p.count;i++)if(next.word.equals(p.words[i]) && p.lengths[i]==3) {
            Plan tail=new Plan(next.word,false,false);
            return normal==null?tail:new Plan(normal.word,normal.protect,normal.lead,tail);
        }
        return normal;
    }

    private static Plan choose(Picks p,String raw,QwertyCorrection.Match original,float[] z,
                               float other,boolean guard,Plan keep) {
        float[] value=new float[p.count];
        for(int j=0;j<p.count;j++) {
            value[j]=p.costs[j]-.045f*Math.max(-4f,Math.min(5f,z[j]))-(p.ranks[j]<8?.03f:0);
        }
        float first=0f;
        for(int k=0;k<Math.min(3,p.count);k++) {
            int i=0;
            for(int j=1;j<p.count;j++)if(value[j]<value[i])i=j;
            if(k==0)first=value[i];
            else if(value[i]>first+.045f)break;
            value[i]=Float.MAX_VALUE;
            String w=p.words[i];
            float cost=p.costs[i];
            if(raw.equals(w) || has(original,w) || cost>.35f || cost>other+.105f)continue;
            if(k==0) {
                if(z[i]<-1f && !(cost<.03f || p.ranks[i]<8 && cost<.13f))continue;
                if(cost>.18f && z[i]<1f && p.ranks[i]>=8)continue;
            } else {
                if(z[i]<-1.25f && p.ranks[i]>=8 || z[i]<-3f && p.ranks[i]>=3 || cost>.21f)continue;
            }
            // A short path can be a clipped longer reading. Keep the native order
            // unless both the decoded length and the independent model agree.
            boolean lead=k==0 && raw.length()<=2 && z[i]>=1.5f && (cost+.10f<other || p.ranks[i]<4 && cost<.045f);
            return new Plan(w,guard,lead);
        }
        return keep;
    }
}
