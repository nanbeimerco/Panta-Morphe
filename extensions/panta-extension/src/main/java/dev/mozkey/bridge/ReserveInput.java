// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.QwertyCorrection.Match;

/**
 * Numeric evidence for an extra choice after the primary models have filled
 * their slots. Readings identify duplicate choices only. No word identity,
 * user preferences or device signals are features.
 */
final class ReserveInput {
    static final int DIMS=96, LIMIT=12;
    final int size;
    private final RomanSearch search;
    private final float[] scores;
    private final boolean[] visible;
    private final float[] context=new float[12];

    ReserveInput(RomanRank rank,RomanSearch q,Match base) {
        search=q;
        size=Math.min(LIMIT,q.size);
        scores=new float[size];
        visible=new boolean[size];
        float best=-18,runner=-18,shown=-18,a=-18,b=-18;
        int top=-1,strong=0,similar=0,count=0;
        for(int i=0;i<size;i++) {
            String word=q.hits[i].word;
            float s=scores[i]=Math.max(-18f,Math.min(18f,rank.score(q,i)));
            if(s>best) { runner=best;best=s;top=i; }
            else runner=Math.max(runner,s);
            if(s>=0)strong++;
            if(s>=-2)similar++;
            if(base!=null && (word.equals(base.value) || word.equals(base.alternative))) {
                visible[i]=true;
                count++;
                shown=Math.max(shown,s);
                if(word.equals(base.value))a=s;else b=s;
            }
        }
        context[0]=best;context[1]=runner;context[2]=shown;context[3]=a;context[4]=b;
        context[5]=base==null?0:base.alternative==null?1:2;
        context[6]=top;context[7]=strong;context[8]=similar;context[9]=count;
        context[10]=top>=0 && visible[top]?1:0;
        context[11]=base==null?0:base.value.length();
    }

    float[] features(int i) {
        if(visible[i] || scores[i]<-5.5f)return null;
        RomanSearch.Hit h=search.hits[i];
        float[] x=new float[DIMS];
        System.arraycopy(h.features,0,x,0,76);
        x[76]=Math.min(14,search.size);
        x[77]=i;
        x[78]=h.prior-search.hits[0].prior;
        x[79]=size==1?12f:Math.min(12f,h.prior-search.hits[i==0?1:0].prior);
        System.arraycopy(context,0,x,80,12);
        x[92]=scores[i];
        x[93]=scores[i]-(context[6]==i?context[1]:context[0]);
        x[94]=scores[i]-context[2];
        float mass=0;
        for(int j=0;j<size;j++)if(j!=i)mass+=Math.exp(Math.min(12,scores[j]-scores[i]));
        x[95]=(float)(1./(1.+mass));
        return x;
    }
}
