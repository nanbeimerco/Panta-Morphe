// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.Arrays;

/** Candidate geometry and local timing. No dictionary index, letter IDs,
 * recognition ranks, source reading, region or editor text are features. */
final class BriefFeatures {
    static final int DIMS=88;
    private static float sq(float x){return x*x;}
    static float[][] inputs(JapaneseGlide path,BriefPaths.Picks p,float[] samples) {
        GlideAlternatives geometry=new GlideAlternatives();
        geometry.trace=path;
        for(int j=0;j<p.count;j++)geometry.add(p.words[j],p.shape[j],4,false);
        float[][] x=geometry.evidence(samples);
        if(x==null)return null;
        float[][] out=new float[p.count][];
        for(int i=0;i<p.count;i++) {
            int j=0;
            while(j<p.count && !geometry.words[j].equals(p.words[i]))j++;
            if(j==p.count || x[j]==null)continue;
            String k=RomajiDetector.lettersForReading(p.words[i],false);
            if(k==null || k.length()<2 || k.length()>8)continue;
            float[] row=Arrays.copyOf(x[j],DIMS);
            if(timing(row,k,path.keyCenters(),samples))out[i]=row;
        }
        return out;
    }

    private static boolean timing(float[] v,String keys,float[] centers,float[] p) {
        int n=keys.length(),points=p.length/3,step=(points+127)/128;
        float total=0f;
        for(int j=0;j<points;j+=step)total+=Math.min(75f,p[3*j+2]);
        if(!(total>=1f))return false;
        float head=0f,end=0f,ideal=0f;
        int last=-1;
        for(int i=0;i<n;i++) {
            int u=2*(keys.charAt(i)-'a');
            if(u<0 || u>=52)return false;
            if(last>=0)ideal+=(float)Math.hypot(centers[last]-centers[u],centers[last+1]-centers[u+1]);
            last=u;
        }
        if(!(ideal>0f))return false;
        float votes=0f,worst=0f,slow=0f,offset=0f,progress=0f,missing=0f,repeated=0f,interior=0f;
        int turns=0,seen=0,prior=-1;
        for(int i=0;i<n;i++) {
            int u=2*(keys.charAt(i)-'a');
            if(u==prior)continue;
            float x=centers[u],y=centers[u+1];
            if(prior>=0)progress+=(float)Math.hypot(x-centers[prior],y-centers[prior+1]);
            int next=i+1;
            while(next<n && keys.charAt(next)==keys.charAt(i))next++;
            float here=0f,block=0f,best=0f,distance=100f,at=0f,elapsed=0f;
            for(int j=0;j<points;j+=step) {
                float d=sq(p[j*3]*10-x)+sq(p[j*3+1]*3-y);
                float t=Math.min(75f,p[j*3+2]);
                elapsed+=t;
                if(d<.16f) {block+=t;here+=t;}else block=0f;
                best=Math.max(best,block);
                float cost=d+.26f*sq(elapsed/total-progress/ideal);
                if(cost<distance){distance=cost;at=elapsed;}
            }
            if(i==0)head=here;
            if(next==n)end=here;
            if(next>i+1)repeated+=here;
            if(i>0 && next<n){interior+=here;turns++;}
            offset+=Math.abs(at/total-progress/ideal);
            worst=Math.max(worst,distance);votes+=here;slow=Math.max(slow,best);
            if(here==0)missing++;
            prior=u;seen++;
        }
        v[72]=Math.min(1500,total);v[73]=total/(1+v[15]);v[74]=total/n;
        v[75]=head/total;v[76]=end/total;v[77]=slow/total;
        v[78]=repeated/total;v[79]=repeated;v[80]=missing/seen;v[81]=votes/total;
        v[82]=offset/seen;v[83]=worst;v[84]=interior/total;v[85]=interior/Math.max(1,turns);
        v[86]=keys.charAt(0)==keys.charAt(1)?1:0;
        v[87]=keys.charAt(n-1)==keys.charAt(n-2)?1:0;
        return true;
    }
}
