// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.util.List;

/** Distances in key units, measured on the active keyboard. */
final class StrokeIntent {
    private StrokeIntent() {}
    static final int TAP=0, SEND=1, OFFER=2;
    static boolean swipe(List<float[]> path,long duration,float width,float height) {
        return classify(path,duration,width,height)!=TAP;
    }
    static int classify(List<float[]> path,long duration,float width,float height) {
        if(duration<52 || path.size()<2 || width<1 || height<1)return TAP;
        float[] start=path.get(0),last=start;
        double release=0;
        double far=0,walk=0,early=0,smooth=0;
        float[] anchor=start,peak=start;
        int steps=0;
        for(int i=1;i<path.size();i++) {
            float[] p=path.get(i);
            double delta=Math.hypot((p[0]-last[0])/width,(p[1]-last[1])/height);
            if(delta>.09)steps++;
            walk+=delta;
            double radius=Math.hypot((p[0]-start[0])/width,(p[1]-start[1])/height);
            if(radius>far){far=radius;peak=p;}
            if (p.length>2 && last.length>2) {
                double at=duration*.85;
                if(duration>=150 && last[2]<at && at<=p[2] && path.get(path.size()-1).length>=2) {
                    double f=(at-last[2])/(p[2]-last[2]);
                    float[] finish=path.get(path.size()-1);
                    release=Math.hypot((last[0]+(p[0]-last[0])*f-finish[0])/width,
                            (last[1]+(p[1]-last[1])*f-finish[1])/height);
                }
                double half=duration*.55;
                if(p[2]<=half)early=Math.max(early,radius);
                else if(last[2]<half) {
                    double f=(half-last[2])/(p[2]-last[2]);
                    early=Math.max(early,Math.hypot((last[0]+(p[0]-last[0])*f-start[0])/width,
                            (last[1]+(p[1]-last[1])*f-start[1])/height));
                }
            }
            double jump=Math.hypot((p[0]-anchor[0])/width,(p[1]-anchor[1])/height);
            if(jump>=.19 || i+1==path.size()){smooth+=jump;anchor=p;}
            last=p;
        }
        // A held key may slip only at release. Keep short deliberate swipes
        // (even one row apart), as well as paths that return to the start.
        // Use distance after removing tiny wiggles for the latter.
        if(duration>=150) {
            // A late, accelerating slip covers little distance in the first
            // half, then at least 28% in the final 15%. Require enough
            // samples and leave wider paths and deliberate curves alone.
            if(path.size()>=6 && far<=1.26 && early<=far*.34 && release>=far*.28)return TAP;
            if(far>=1.10 || smooth>=1.65)return SEND;
            double end=Math.hypot((last[0]-start[0])/width,(last[1]-start[1])/height);
            if(end>=.55 && far>=.62 && (early>=.34 || far>=1))return SEND;
            // A short out-and-back gesture can finish on the same key, or
            // cross the outbound line. A late slip or straight finger roll
            // rarely has both an early departure and a real return stroke.
            // Ambiguous returns may only open the manual review strip.
            if(duration>=180 && steps>=3 && early>=.40 && far>=.60 && end<.45 && peak!=last) {
                double dx=(peak[0]-start[0])/width,dy=(peak[1]-start[1])/height;
                double rx=(last[0]-peak[0])/width,ry=(last[1]-peak[1])/height;
                double sideways=Math.abs(dx*ry-dy*rx)/far;
                if(Math.hypot(rx,ry)>=.35 && sideways>=.24)
                    return OFFER;
            }
            return TAP;
        }
        if(steps>=3 && far>=1.65 && walk>=3.25)return SEND;
        // Sparse samples can still span several letter keys. A shorter
        // stroke needs evidence of a bend, not just a fast straight flick.
        // These shorter strokes have no reliable first reading. Do not
        // type anything until the user explicitly taps a completion.
        if(steps>=3 && (duration>=72 || far>=3.30) && far>=2.13 && walk>=2.38)return OFFER;
        return duration>=82 && steps>=3 && far>=1.32 && smooth>=2.24 && smooth-far>=.64 ? OFFER : TAP;
    }

    static String[] quickChoices(String raw,QwertyCorrection.Match match) {
        // A new short-path suggestion, even the fourth, remains reachable.
        // Never silently choose a kana, even with automatic correction on.
        String[] values=new String[6];
        int n=0;
        next:for(String word:new String[]{match==null?null:match.extra,
                match==null?null:match.value,match==null?null:match.alternative,
                match==null?null:match.reserve,raw}) {
            if(word==null || word.isEmpty())continue;
            for(int j=0;j<n;j++)if(word.equals(values[j]))continue next;
            values[n++]=word;
            if(n==values.length)break;
        }
        return n==0?null:java.util.Arrays.copyOf(values,n);
    }
}
