// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import dev.mozkey.bridge.QwertyCorrection.Match;

/** One short-lived list built while comparing a single swipe. Only numeric
 * shape statistics go to the scorer. No word ID, previous input or locale. */
final class GlideAlternatives {
    static final int MAX=12,DIMS=72;
    JapaneseGlide trace,shortTrace;
    final String[] words=new String[MAX];
    final float[] cost=new float[MAX],order=new float[MAX];
    final int[] prior=new int[MAX];
    final boolean[] partial=new boolean[MAX];
    int n;
    void add(String word,float value,int weight,boolean cut) {
        float adjusted=value-(weight<=2 ? .076f : 0f);
        if(n==MAX && adjusted>=order[MAX-1])return;
        int i=0;
        while(i<n && !words[i].equals(word)) i++;
        if(i<n && adjusted>=order[i])return;
        if(i==n && n<MAX)n++;
        if(i==MAX)i--;
        for(;i>0 && order[i-1]>adjusted;i--) {
            order[i]=order[i-1];
            cost[i]=cost[i-1];
            prior[i]=prior[i-1];
            partial[i]=partial[i-1];
            words[i]=words[i-1];
        }
        words[i]=word;
        order[i]=adjusted;
        cost[i]=value;
        prior[i]=weight;
        partial[i]=cut;
    }
    private static float sq(float x) { return x*x; }
    private static float dist(float dx,float dy) { return (float)Math.sqrt(dx*dx+dy*dy); }
    // Approximate finger reversals and pauses. Normalize by key size rather
    // than screen resolution or duration. Sampling and comparisons are bounded.
    private int samples;
    private final float[] x=new float[128],y=new float[128],bend=new float[128],speed=new float[128];
    float[][] evidence(float[] stroke) {
        if(trace==null || n==0 || stroke==null)return null;
        float span=0,curvature=0,maxHop=0,elapsed=0;
        int count=stroke.length/3;
        int step=(count+127)/128;
        samples=(count+step-1)/step;
        for(int j=0;j<samples;j++) {
            int p=(j==samples-1 ? count-1 : j*step)*3;
            x[j]=stroke[p]*10;
            y[j]=stroke[p+1]*3;
            elapsed+=Math.min(100,Math.max(0,stroke[p+2]));
            if(j>0) {
                speed[j]=dist(x[j]-x[j-1],y[j]-y[j-1]);
                span+=speed[j];
                maxHop=Math.max(maxHop,speed[j]);
            }
        }
        if(!(span>=1f))return null;
        int pauses=0,bends=0;
        float peak=0;
        for(int j=1;j<samples-1;j++) {
            int a=Math.max(0,j-2),b=Math.min(j+2,samples-1);
            float dx=x[j]-x[a],dy=y[j]-y[a],u=x[b]-x[j],v=y[b]-y[j];
            float turn=1-(dx*u+dy*v)/(.0001f+dist(dx,dy)*dist(u,v));
            curvature+=turn;
            bend[j]=turn;
            peak=Math.max(turn,peak);
            if(turn>1f)bends++;
            if(speed[j]+speed[j+1]<.24f)pauses++;
        }
        float[][] rows=new float[n][];
        for(int i=0;i<n;i++) {
            String w=words[i];
            String a=RomajiDetector.lettersForReading(w,false),b=RomajiDetector.lettersForReading(w,true);
            if(a==null || a.length()<2 || a.length()>JapanesePrediction.MAX)continue;
            float[] direct=new float[2],alt=new float[2];
            float d=trace.route(a,stroke,direct);
            boolean pair=b!=null && b.length()>=2 && !b.equals(a);
            float e=pair ? trace.route(b,stroke,alt) : d;
            if(!(Math.min(d,e)<2f))continue;
            float[] v=rows[i]=new float[DIMS];
            v[0]=cost[i]; v[1]=order[i];v[2]=i;v[3]=prior[i];
            v[4]=partial[i]?1:0;v[5]=prior[i]<=2?1:0;v[6]=w.length();
            v[7]=pair?1:0;v[8]=Math.min(d,e);v[9]=Math.min(1,Math.abs(d-e));
            v[10]=(d<=e?direct:alt)[0];v[11]=(d<=e?direct:alt)[1];
            v[12]=v[10]-v[11];v[13]=v[10]+v[0];v[14]=v[8]+v[0];
            v[15]=span;v[16]=samples;v[17]=span/samples;v[18]=maxHop;
            v[19]=Math.min(60,elapsed/Math.max(1,samples));v[20]=curvature;v[21]=peak;v[22]=bends;
            v[23]=pauses;v[24]=curvature/span;v[25]=n;
            geometry(v,d<=e?a:b,span);
        }
        int[] compare={0,1,8,10,11,14,28,33,37,39,40,41,42,43,44,45,46,47};
        for(int i=0;i<n;i++) {
            float[] v=rows[i];
            if(v==null)continue;
            for(int k=0;k<compare.length;k++) {
                int c=compare[k];
                float min=Float.MAX_VALUE;
                for(int j=0;j<n;j++)if(i!=j && rows[j]!=null)min=Math.min(min,rows[j][c]);
                v[48+k]=min==Float.MAX_VALUE?-.5f:Math.max(-4f,Math.min(4f,v[c]-min));
            }
            for(int j=0;j<n;j++)if(i!=j && rows[j]!=null) {
                if(rows[j][0]<v[0]+.02f)v[66]++;
                if(rows[j][8]<v[8]+.01f)v[67]++;
                if(rows[j][14]<v[14])v[68]++;
                if(rows[j][10]<v[10])v[69]++;
                if(rows[j][43]<v[43])v[70]++;
                if(prior[j]<=2 && order[j]<order[i]+.06f)v[71]++;
            }
        }
        return rows;
    }
    private void geometry(float[] v,String keys,float span) {
        float[] c=trace.keyCenters();
        float ideal=0f,near=0f,worst=0f,dist=0f,marked=0f,pointWorst=0f;
        float turns=0f,miss=0f,missing=0f,reversal=0f,dt=0f,md=0f;
        int repeats=0,held=0,seen=0;
        int prior=-1,left=-1;
        for(int j=0;j<keys.length();j++) {
            int k=keys.charAt(j)-'a';
            if(k<0 || k>=26)return;
            if(prior==k) {
                repeats++;
                if(trace.heldAt(k))held++;
                continue;
            }
            seen++;
            float u=c[2*k],z=c[2*k+1];
            float d=trace.nearest(k);
            near+=d;worst=Math.max(worst,d);
            float vx=0,vy=0;
            if(prior>=0) {
                vx=u-c[2*prior];vy=z-c[2*prior+1];
                ideal+=dist(vx,vy);
            }
            int next=j+1;
            while(next<keys.length() && keys.charAt(next)==keys.charAt(j))next++;
            float angle=0f;
            if(next<keys.length() && prior>=0) {
                int a=keys.charAt(next)-'a';
                if(a<0 || a>=26)return;
                float dx=c[2*a]-u,dy=c[2*a+1]-z;
                angle=1-(dx*vx+dy*vy)/(dist(dx,dy)*dist(vx,vy)+.0001f);
                turns+=angle;
                if(angle>1.35f)reversal++;
            }
            float point=20f,corner=20f;
            int nearest=0;
            for(int t=0;t<samples;t++) {
                float delta=sq(u-x[t])+sq(z-y[t]);
                if(delta<point) {point=delta;nearest=t;}
                float q=delta+.14f*sq(bend[t]-angle);
                if(t>0 && t+1<samples)q+=.09f*(speed[t]+speed[t+1]);
                corner=Math.min(corner,q);
            }
            if(left>=nearest)dt++;
            left=nearest;
            dist+=point;
            pointWorst=Math.max(pointWorst,point);
            marked+=corner;
            md=Math.max(corner,md);
            miss+=point*angle;
            if(point>.44f)missing++;
            prior=k;
        }
        v[26]=keys.length();v[27]=seen;v[28]=Math.abs(ideal-span)/span;v[29]=ideal/span;
        v[30]=repeats;v[31]=held;v[32]=turns;v[33]=Math.abs(turns-v[20])/seen;
        v[34]=reversal;v[35]=dt;v[36]=missing;v[37]=worst;
        v[38]=near/seen;v[39]=(near-worst)/seen;v[40]=dist/seen;v[41]=(dist-pointWorst)/seen;
        v[42]=pointWorst;v[43]=marked/seen;v[44]=(marked-md)/seen;v[45]=miss/seen;
        v[46]=trace.endpoints(keys.charAt(0)-'a',keys.charAt(keys.length()-1)-'a');
        v[47]=v[8]+v[43]*.5f+v[1]*.35f;
    }

    private static final class Holder {
        static final RomanRank NET=load();
        static RomanRank load() {
            try {
                String[] chunks=GlideRankWeights.chunks();
                RomanRank rank=new RomanRank(java.util.Base64.getDecoder().decode(String.join("", chunks)));
                return rank.inputs==DIMS ? rank : null;
            } catch(RuntimeException | LinkageError invalid) {return null;}
        }
    }

    Match finish(String raw,float[] trail,Match base) {
        String word=suggest(raw,trail,base);
        Match existing=word==null?base:JapaneseGlide.append(raw,base,word);
        BriefPaths.Plan plan=BriefPaths.plan(shortTrace,raw,trail,existing);
        return plan==null?existing:plan.apply(raw,existing);
    }

    String suggest(String raw,float[] trail,Match base) {
        if(trace==null || n==0 || base!=null && (base.confident || base.reserve!=null)
                || raw==null || raw.isEmpty())return null;
        // Early exit before alignment when every remaining explanation is
        // either already visible or unsupported against a credible native pick.
        boolean guarded=base==null && trace.rawScore<=.55f;
        boolean open=false;
        for(int i=0;i<n;i++) {
            String w=words[i];
            if(w.length()<3 || w.equals(raw) || base!=null &&
                    (w.equals(base.value) || w.equals(base.alternative)))continue;
            if(!guarded || trace.inBeam(w)) {open=true;break;}
        }
        if(!open)return null;
        RomanRank rank=Holder.NET;
        if(rank==null)return null;
        float[][] features=evidence(trail);
        if(features==null)return null;
        int best=-1;
        float top=-Float.MAX_VALUE,second=-Float.MAX_VALUE;
        for(int j=0;j<n;j++) {
            if(features[j]==null)continue;
            float s=rank.score(features[j]);
            if(s>top) {second=top;top=s;best=j;}
            else if(s>second)second=s;
        }
        if(best<0 || top<0f || top-second<.55f)return null;
        String word=words[best];
        if(word.length()<3 || word.equals(raw) || base!=null &&
                (word.equals(base.value)||word.equals(base.alternative)))return null;
        if(guarded && !trace.inBeam(word))return null;
        return word;
    }
}
