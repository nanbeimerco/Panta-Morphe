// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.util.List;
import java.nio.charset.StandardCharsets;
import dev.mozkey.bridge.meltype.RomajiDetector;

/**
 * Compare a single swipe with the actual key centres for dictionary spellings.
 * All distances use key units. Only the current trace is needed, on the glide worker.
 */
final class JapaneseGlide {
    private static final int N = 32;
    private final float[] input = new float[N*2], ideal = new float[N*2];
    private final float[] waypoints = new float[JapanesePrediction.MAX*2];
    private final float[] centers;
    private final String[] rows;
    final float length;
    private final float[] nearest=new float[26], arc=new float[26*26], progress=new float[JapanesePrediction.MAX];
    private final float[] normalized=new float[52];
    private final float[] keySpan=new float[26*26],scaledSpan=new float[26*26];
    private final byte[] routeKeys=new byte[JapanesePrediction.MAX];
    private final float[] startDistance=new float[26],endDistance=new float[26];
    private final float[] roundedArc=new float[JapanesePrediction.MAX];
    private final byte[] commonKeys=new byte[JapanesePrediction.MAX];
    private final RomajiDetector roman=new RomajiDetector();
    private int prior,nextPrior,held,stationary;
    private boolean partial,refining,tryCorners;
    private String next;
    private GlideAlternatives options;
    float rawScore=Float.MAX_VALUE;
    private String raw;
    private float score = Float.MAX_VALUE, second = Float.MAX_VALUE;
    float leadingCost() { return score; }
    private String word;
    private String corner;
    private float cornerCost=Float.MAX_VALUE;

    JapaneseGlide(float[] packed, float[] coords, String[] rows) {
        centers = coords;
        this.rows = rows;
        length = sample(packed, 3, packed.length/3, input);
        for(int c=0;c<26;c++) {
            float x=centers[2*c]*10,y=centers[2*c+1]*3;
            float best=Float.MAX_VALUE;
            for(int j=2;j<input.length;j+=2) {
                float a=input[j-2],b=input[j-1],dx=input[j]-a,dy=input[j+1]-b;
                float f=Math.max(0f,Math.min(1f,((x-a)*dx+(y-b)*dy)/(dx*dx+dy*dy+.00001f)));
                best=Math.min(best,d2(x,y,a+dx*f,b+dy*f));
            }
            nearest[c]=best;
            // Arc length alone loses a stationary repeated letter. Retain
            // only a bit for a short dwell at a key, never raw samples.
            if (best<.65f) {
                float time=0f;
                int still=0;
                for (int j=3;j<packed.length;j+=3) {
                    float sx=packed[j]*10,sy=packed[j+1]*3,dt=packed[j+2];
                    float step=d2(sx,sy,packed[j-3]*10,packed[j-2]*3);
                    if (dt>0f && dt<=50f && d2(sx,sy,x,y)<.10f && step<.0025f) {
                        time+=dt;
                        still=step<.00004f ? still+1 : 0;
                        if(time>=12f) held|=1<<c;
                        if(still>=2) { stationary|=1<<c; break; }
                    } else { time=0f;still=0; }
                }
            }
            startDistance[c]=d2(input[0],input[1],x,y);
            endDistance[c]=d2(input[2*N-2],input[2*N-1],x,y);
            normalized[c*2]=x;
            normalized[c*2+1]=y;
            for(int j=0;j<c;j++) {
                int a=c*26+j,b=j*26+c;
                float u=normalized[j*2],v=normalized[j*2+1];
                arc[a]=arc[b]=(float)Math.sqrt(d2(x,y,u,v));
                // Retain both rounding orders used by sample(): length
                // scales a delta; interpolation subtracts scaled positions.
                keySpan[a]=keySpan[b]=norm((coords[2*c]-coords[2*j])*10,(coords[2*c+1]-coords[2*j+1])*3);
                scaledSpan[a]=scaledSpan[b]=norm(x-u,y-v);
            }
        }
    }

    static QwertyCorrection.Match predict(QwertyCorrection model, String raw, String[] rows,
                                           float[] stroke, float[] coords) {
        return predict(model,raw,rows,stroke,coords,true);
    }

    static QwertyCorrection.Match predict(QwertyCorrection model,String raw,String[] rows,
                                          float[] stroke,float[] coords,boolean full) {
        if (!full) return predict(model,raw,rows,stroke,coords,false,null);
        GlideAlternatives review=new GlideAlternatives();
        QwertyCorrection.Match base=predict(model,raw,rows,stroke,coords,true,review);
        return review.finish(raw,stroke,base);
    }

    static QwertyCorrection.Match predict(QwertyCorrection model,String raw,String[] rows,
                                          float[] stroke,float[] coords,boolean full,
                                          GlideAlternatives review) {
        if (model == null || raw == null || stroke == null || stroke.length < 9 ||
                coords == null || coords.length < 52 || stroke.length % 3 != 0) return null;
        JapaneseGlide path = new JapaneseGlide(stroke, coords, rows);
        if(full && review!=null && !raw.isEmpty() && path.length>=.85f && path.length<=28f)review.shortTrace=path;
        if(stroke.length<12)return null;
        if (!(path.length>=1.85f && path.length<=140f)) return null;
        boolean shortLoop=path.length<2.5f;
        if (shortLoop) {
            // A short out-and-back stroke can only add a manual option.
            // Do not change the IME's swipe/tap gate.
            float sx=path.input[0],sy=path.input[1],far=0f;
            for(int j=2;j<path.input.length;j+=2)
                far=Math.max(far,d2(sx,sy,path.input[j],path.input[j+1]));
            if (stroke.length<15 || far<.81f ||
                    d2(sx,sy,path.input[2*N-2],path.input[2*N-1])>.10f) return null;
        }
        path.raw=raw;
        if (review!=null && full && path.length>=3 && !raw.isEmpty()) {
            review.trace=path;
            path.options=review;
        }
        path.tryCorners=full && !shortLoop && path.length>=3f && !raw.isEmpty();
        model.prediction.comparePaths(path);
        if (shortLoop) {
            if (raw.isEmpty() || path.word==null || path.score>.055f || path.partial ||
                    path.rawScore<=path.score+.04f || path.word.equals(raw)) return null;
            return new QwertyCorrection.Match(path.word,false);
        }
        // Keep the confidence of a clear everyday trajectory independently
        // of its separation from infrequent entries in the large index.
        String common=path.word;
        float coreMargin=path.second-path.score;
        boolean decisive=common!=null && path.prior<=2 && path.score<.232f &&
                coreMargin>(path.partial?.10f:.15f) && path.rawScore>path.score+.12f &&
                (!model.knownReading(raw) || path.score<.115f);
        String retained=null;
        if (full && PathRanker.INSTANCE!=null) {
            PathRanker.INSTANCE.compare(path);
            if (!decisive && path.score>.115f && path.rawScore>.12f && path.length>=4f) {
        // Retain a credible everyday spelling when a
                // speculative corner repair would otherwise erase both choices.
                String anchor=path.prior<=2 && path.score<=.42f ? path.word :
                        path.nextPrior<=2 && path.second<=.44f &&
                        path.second-path.score<.13f ? path.next : null;
                float oldScore=path.score;
                path.refining=true;
                model.prediction.comparePaths(path);
                PathRanker.INSTANCE.skipped(path);
                if (anchor!=null && !raw.equals(anchor) && !anchor.equals(path.word) &&
                        !anchor.equals(path.next) && oldScore-path.score<.15f) {
                    retained=anchor;
                }
            }
        }
        if (raw.isEmpty()) {
            // Sumire returned no reading. Only a deliberate tap can insert
            // a shape-only fallback, even when automatic correction is on.
            if (path.word==null || path.score>.30f || path.length<4f || path.word.length()<3) return null;
            String other=path.next!=null && path.second<.32f && path.second-path.score<.11f ?
                    path.next : null;
            return new QwertyCorrection.Match(path.word,other,false);
        }
        if (path.word!=null && path.score<=.48f) {
            if (raw.equals(path.word) || path.rawScore<=path.score+.040f) return null;
            float lead=path.second-path.score;
            boolean certain=path.prior<=2 && !path.partial && path.score<.18f && lead>.16f;
            if (model.knownReading(raw)) certain&=path.score<.04f && lead>.19f;
            // A near-exact, unabridged trace for an everyday word still wins
            // over a distant reading introduced by the large spelling index.
            if (!path.partial && path.prior==0 && path.score<.023f &&
                    lead>.115f && path.rawScore>path.score+.18f) certain=true;
            if (decisive && path.word.equals(common) && path.rawScore>path.score+.12f &&
                    (lead>.05f || path.prior==0 && (!model.knownReading(raw) || lead>.035f))) certain=true;
            // Require independent support from the native list before a
            // close trace can promote an indexed reading in automatic mode.
            if (path.prior==7 && path.score<.105f && lead>.15f && path.inBeam(path.word)
                    && !model.knownReading(raw) && path.word.length()>=4) certain=true;
            // Even when the shape seems unambiguous, a valid reading
            // may explain it just as well with one missed turn.
            if (certain && model.knownReading(raw) && (path.plausibleReading(raw) ||
                    path.partial || path.prior>0 && path.score>.04f && lead<.10f)) certain=false;
            if (path.word.length()<3) certain=false;
            String other=lead<.13f && path.second<=.48f && !raw.equals(path.next) ? path.next : null;
            if (retained!=null && !certain) other=retained;
            String reserve=null;
            if (full && !certain && path.corner!=null && retained==null &&
                    !path.corner.equals(path.word) && path.cornerCost<=.135f &&
                    (other==null || path.nextPrior>2 && path.cornerCost<.10f &&
                            path.cornerCost+(path.inBeam(other) ? .057f : .027f)<path.second)) {
                if (other==null) other=path.corner;
                else if (!other.equals(path.corner)) reserve=path.corner;
            }
            return new QwertyCorrection.Match(path.word,other,reserve,certain);
        }
        // A noisy gesture is not licence to invent a word. Require support from
        // both the typo model and Sumire's own N-best list for a fallback offer.
        if (model.knownReading(raw)) return null;
        QwertyCorrection.Match hit = model.suggest(QwertyCorrection.Language.JAPANESE,raw,true,false,null,false);
        return hit != null && path.inBeam(hit.value)
            ? new QwertyCorrection.Match(hit.value, hit.alternative, false) : null;
    }

    // Align samples to successive segments of the ideal swipe. At each
    // sample the finger stays on its segment or advances at the next bend.
    // A third state crosses one skipped key. The reverse loop reuses three
    // scratch arrays, with at most 128 samples and no retained trail.

    float route(String keys,float[] trail,float[] stats) {
        if(keys==null || keys.length()<2 || keys.length()>JapanesePrediction.MAX)return 99f;
        int m=0,prior=-1;
        for(int i=0;i<keys.length();i++) {
            int c=keys.charAt(i)-'a';
            if(c<0 || c>=26)return 99;
            if(c!=prior)commonKeys[m++]=(byte)c;
            prior=c;
        }
        if(m<2)return 99;
        int points=trail.length/3;
        int step=(points+127)/128;
        float[] costs=progress,skip=roundedArc,used=ideal;
        java.util.Arrays.fill(costs,1e6f);
        java.util.Arrays.fill(skip,1e6f);
        java.util.Arrays.fill(used,1e6f);
        costs[0]=0;
        skip[0]=.6f;
        for(int j=0;j<points;j+=step) {
            float x=trail[j*3]*10f,y=trail[j*3+1]*3f;
            for(int i=m-2;i>=0;i--) {
                int a=2*commonKeys[i],b=2*commonKeys[i+1];
                float u=normalized[a],v=normalized[a+1];
                float regular=segment(x,y,u,v,b);
                float c=costs[i],d=used[i],shortcut=skip[i];
                if(i>0) {
                    float turn=1.1f*d2(x,y,u,v);
                    c=Math.min(c,costs[i-1]+turn);
                    d=Math.min(d,used[i-1]+turn);
                    if(i>1)d=Math.min(d,skip[i-2]+turn);
                    shortcut=Math.min(shortcut,costs[i-1]+turn+.6f);
                }
                costs[i]=c+regular;
                used[i]=d+regular;
                if (i+2<m)skip[i]=shortcut+segment(x,y,u,v,2*commonKeys[i+2]);
            }
        }
        float value=costs[m-2];
        if(m>=4)value=Math.min(value,Math.min(used[m-2],skip[m-3]));
        float count=(points+step-1)/step;
        if(stats!=null) {
            stats[0]=Math.min(2f,costs[m-2]/count);
            stats[1]=Math.min(2f,m<4 ? 2f : Math.min(used[m-2],skip[m-3])/count);
        }
        return value/count;
    }

    float[] keyCenters() { return normalized; }
    float nearest(int c) { return nearest[c]; }
    boolean heldAt(int c) { return (held&(1<<c))!=0; }

    private float segment(float x,float y,float u,float v,int b) {
        float dx=normalized[b]-u,dy=normalized[b+1]-v;
        float dot=Math.max(0f,Math.min(1f,((x-u)*dx+(y-v)*dy)/(dx*dx+dy*dy+.00001f)));
        return d2(x,y,u+dot*dx,v+dot*dy);
    }

    private void compareSource(String kana,String keys) {
        if(keys==null || keys.length()<2 || keys.length()>commonKeys.length)return;
        for(int i=0;i<keys.length();i++)if(keys.charAt(i)<'a' || keys.charAt(i)>'z')return;
        float cost=endpoints(keys.charAt(0)-'a',keys.charAt(keys.length()-1)-'a');
        if(cost<=1f)scoreReading(new JapanesePrediction.Entry(kana,keys,3),cost);
    }

    private void scoreReading(JapanesePrediction.Entry e,float cost) {
        int n=e.keys.length();
        float bound=0,peak=0;
        for(int i=0;i<n;i++) {
            int k=e.keys.charAt(i)-'a';
            if(k<0 || k>=26)return;
            commonKeys[i]=(byte)e.keys.charAt(i);
            bound+=nearest[k];
            peak=Math.max(peak,nearest[k]);
        }
        if(bound<n*.33f && peak<1.5f)compareIndexed(commonKeys,0,n,cost,e.word,e.prior);
        if(score>.077f && cost<.61f && bound-peak<n*.30f)
            compareSkipping(commonKeys,0,n,cost,e.word,e.prior);
    }

    static QwertyCorrection.Match append(String raw,QwertyCorrection.Match normal,String extra) {
        return QwertyCorrection.Match.append(raw,normal,extra);
    }

    private boolean plausibleReading(String text) {
        String a=RomajiDetector.lettersForReading(text,false);
        if (nearSource(a)) return true;
        String b=RomajiDetector.lettersForReading(text,true);
        return b!=null && !b.equals(a) && nearSource(b);
    }

    private boolean nearSource(String s) {
        if (s==null || s.length()<4 || s.length()>JapanesePrediction.MAX) return false;
        for(int i=0;i<s.length();i++) if (s.charAt(i)<'a' || s.charAt(i)>'z') return false;
        float end=endpoints(s.charAt(0)-'a',s.charAt(s.length()-1)-'a');
        if (end>.61f) return false;
        for(int skip=-1;skip<s.length()-1;skip++) {
            if(skip==0) continue;
            int n=0;
            for(int i=0;i<s.length();i++) if (i!=skip) {
                int k=s.charAt(i)-'a';
                routeKeys[n++]=(byte)k;
            }
            if (scorePath(n,end,0,false)<.15f) return true;
        }
        return false;
    }

    boolean possibleStart(int key) {return startDistance[key]<=.91f;}

    int nativePosition(String word) {
        int k=0;
        if(rows!=null)for(String row:rows) {
            if(row.startsWith("#"))continue;
            if(row.equals(word) || row.startsWith(word) && row.length()>word.length() &&
                    row.charAt(word.length())=='\t')return k;
            k++;
        }
        return 99;
    }

    float briefCost(int code,int n,float endpoint) {
        for(int i=0;i<n;i++) {
            int k=code>>>(5*i)&31;
            if(nearest[k]>1.18f)return Float.MAX_VALUE;
            routeKeys[i]=(byte)k;
        }
        return scorePath(n,endpoint,0,false);
    }

    boolean inBeam(String candidate) {
        if (rows != null) for (String row : rows) {
            if (row.equals(candidate) || (row.startsWith(candidate) &&
                    row.length() > candidate.length() && row.charAt(candidate.length()) == '\t')) return true;
        }
        return false;
    }

    float endpoints(int start,int end) {
        return startDistance[start]+endDistance[end];
    }

    // A moving finger rounds a bend rather than stopping at every letter.
    // Pull each turn towards both neighbours, in physical key units. The
    // endpoint keys stay fixed. This path is only used for manual offers.
    private void rounded(byte[] keys,int p,int n,float endpoints,String label,int prior) {
        int count=0,priorKey=-1;
        float span=0f;
        for(int i=0;i<n;i++) {
            int k=keys[p+i]-'a';
            if (k==priorKey) continue;
            int j=i+1;
            while(j<n && keys[p+j]==keys[p+i]) j++;
            float x=normalized[k*2],y=normalized[k*2+1];
            if (count>0 && j<n) {
                int nextKey=keys[p+j]-'a';
                float a=.34f/Math.max(1.2f,arc[k*26+priorKey]);
                float b=.34f/Math.max(1.2f,arc[k*26+nextKey]);
                x+=a*(normalized[priorKey*2]-x)+b*(normalized[nextKey*2]-x);
                y+=a*(normalized[priorKey*2+1]-y)+b*(normalized[nextKey*2+1]-y);
            }
            if(count>0) span+=(float)Math.sqrt(d2(x,y,waypoints[count*2-2],waypoints[count*2-1]));
            roundedArc[count]=span;
            waypoints[2*count]=x;
            waypoints[2*count+1]=y;
            count++;
            priorKey=k;
        }
        float ratio=Math.abs(span-length)/length;
        if (span<2 || count<4 || ratio>.31f) return;
        int j=1;
        float error=0f;
        for(int i=4;i<N-1;i+=4) {
            float at=i*(span/(N-1));
            while(j<count-1 && roundedArc[j]<at) j++;
            float f=(at-roundedArc[j-1])/Math.max(.00001f,roundedArc[j]-roundedArc[j-1]);
            int a=2*j-2;
            float x=waypoints[a]+f*(waypoints[a+2]-waypoints[a]);
            float y=waypoints[a+1]+f*(waypoints[a+3]-waypoints[a+1]);
            error+=d2(x,y,input[2*i],input[2*i+1]);
            if (error>5.4f) return;
        }
        j=1;
        for (int i=0;i<N;i++) {
            float at=i*(span/(N-1));
            while(j<count-1 && roundedArc[j]<at) j++;
            float f=(at-roundedArc[j-1])/Math.max(.00001f,roundedArc[j]-roundedArc[j-1]);
            int a=2*j-2;
            ideal[i*2]=waypoints[a]+f*(waypoints[a+2]-waypoints[a]);
            ideal[i*2+1]=waypoints[a+1]+f*(waypoints[a+3]-waypoints[a+1]);
        }
        float v=shape(endpoints,ratio,prior,false)+.035f;
        if (v>.47f || v>second+.04f) return;
        String word=label!=null ? label : roman.candidateKana(new String(keys,p,n,StandardCharsets.US_ASCII));
        if (word!=null && word.length()>=(label==null?4:3)) rank(word,v,8,true);
    }

    void compareSkipping(byte[] keys,int p,int n,float endpoints) {
        compareSkipping(keys,p,n,endpoints,null,8);
    }

    private void compareSkipping(byte[] keys,int p,int n,float endpoints,String label,int weight) {
        int missing=-1,prev=keys[p]-'a';
        float distance=0,bound=0,peak=0f;
        for(int j=0;j<n;j++) {
            int letter=keys[p+j]-'a';
            float d=nearest[letter];
            if (d>1.1f) {
                missing=missing==-1 ? j : -2;
                peak=Math.max(peak,d);
                if (missing==-2 && peak>2.3f) return;
            }
            bound+=d;
            if (bound-peak>.44f*n) return;
            distance+=arc[prev*26+letter];
            progress[j]=distance;
            prev=letter;
        }
        if (distance<length*.76f) return;
        if (peak<2.3f && distance>=length*.98f && distance<=length*1.95f)
            rounded(keys,p,n,endpoints,label,weight);
        if (n<6 || missing==-2 || missing==0 || missing==n-1 || bound-peak>.29f*n) return;
        int first=missing<0?1:missing, last=missing<0?n-2:missing;
        for(int skip=first;skip<=last;skip++) {
            int a=keys[p+skip-1]-'a',x=keys[p+skip]-'a',b=keys[p+skip+1]-'a';
            float delta=arc[a*26+x]+arc[x*26+b]-arc[a*26+b];
            if (delta<.40f) continue;
            float span=distance-delta,ratio=Math.abs(span-length)/length;
            if (span<2f || ratio>.24f) continue;
            // Compare seven positions before spending time resampling all points.
            int j=1;
            float total=0f;
            for(int i=4;i<N-1;i+=4) {
                float at=i*(span/(N-1));
                while (j<n-1 && (j==skip || progress[j]-(j>skip ? delta:0f)<at)) j++;
                int k=j==skip+1 ? j-2:j-1;
                float lo=progress[k]-(k>skip?delta:0f),hi=progress[j]-(j>skip?delta:0f);
                float f=(at-lo)/Math.max(.00001f,hi-lo);
                int u=2*(keys[p+k]-'a'),v=2*(keys[p+j]-'a');
                float px=normalized[u]+f*(normalized[v]-normalized[u]);
                float py=normalized[u+1]+f*(normalized[v+1]-normalized[u+1]);
                total+=d2(px,py,input[2*i],input[2*i+1]);
                if(total>3.6f) break;
            }
            if (total>3.6f) continue;
            int pos=0;
            for(int i=0;i<n;i++) if (i!=skip) {
                routeKeys[pos++]=(byte)(keys[p+i]-'a');
            }
            float s=scorePath(n-1,endpoints,weight,true);
            if (s>.37f || s>second+.04f) continue;
            String word=label!=null ? label : roman.candidateKana(new String(keys,p,n,StandardCharsets.US_ASCII));
            if (word!=null && word.length()>=4) rank(word,s,weight,true);
            break;
        }
    }

    void compareIndexed(byte[] keys,int p,int n,float endpoints) {
        compareIndexed(keys,p,n,endpoints,null,7);
    }

    private void compareIndexed(byte[] keys,int p,int n,float endpoints,String label,int weight) {
        float bound=0,distance=0;
        int prev=keys[p]-'a';
        for(int j=0;j<n;j++) {
            int k=keys[p+j]-'a';
            float d=nearest[k];
            if (d>(label==null?1.15f:1.5f)) return;
            bound+=d;
            if (bound>n*(label==null?.29f:.33f)) return;
            distance+=arc[prev*26+k];
            progress[j]=distance;
            prev=k;
        }
        float ratio=Math.abs(distance-length)/length;
        if (distance<1 || ratio>.70f) return;
        // Reject gross shape mismatches at seven arc-length locations first.
        // An indexed candidate has no skipped waypoints. Reuse its exact arc
        // table for full sampling, including repeated keys of zero length.
        int cursor=1;
        float error=0;
        for(int i=4;i<N-1;i+=4) {
            float at=i*(distance/(N-1));
            while(cursor<n-1 && progress[cursor]<at) cursor++;
            int a=2*(keys[p+cursor-1]-'a'),b=2*(keys[p+cursor]-'a');
            float f=(at-progress[cursor-1])/Math.max(.00001f,progress[cursor]-progress[cursor-1]);
            float x=normalized[a]+f*(normalized[b]-normalized[a]);
            float y=normalized[a+1]+f*(normalized[b+1]-normalized[a+1]);
            error+=d2(x,y,input[2*i],input[2*i+1]);
            if (error>(label==null?11f:24f)) return;
        }
        cursor=1;
        for(int i=0;i<N;i++) {
            float at=i*(distance/(N-1));
            while(cursor<n-1 && (progress[cursor]<at || progress[cursor]==progress[cursor-1])) cursor++;
            int a=2*(keys[p+cursor-1]-'a'),b=2*(keys[p+cursor]-'a');
            float f=(at-progress[cursor-1])/Math.max(.00001f,progress[cursor]-progress[cursor-1]);
            ideal[2*i]=normalized[a]+f*(normalized[b]-normalized[a]);
            ideal[2*i+1]=normalized[a+1]+f*(normalized[b+1]-normalized[a+1]);
        }
        float value=shape(endpoints,ratio,weight,false);
        if (value>Math.min(.68f,second+.05f)) return;
        if (label!=null) { rank(label,value,weight,false); return; }
        String spelling=new String(keys,p,n,StandardCharsets.US_ASCII);
        RomajiDetector.RomajiAnalysis a=roman.analyzeWord(spelling);
        if (a.isValid && a.partial.isEmpty()) rank(a.kana,value,7,false);
    }

    void compare(List<JapanesePrediction.Entry> entries) {
        for (JapanesePrediction.Entry e : entries) {
            String k = e.keys;
            int n = k.length();
            float endpoints=endpoints(k.charAt(0)-'a',k.charAt(n-1)-'a');
            if (endpoints > 2.4f) continue;
            if (refining) {
                if (endpoints>.55f || n<5 || n>commonKeys.length) continue;
                float bound=0f;
                for (int i=0;i<n;i++) {
                    commonKeys[i]=(byte)k.charAt(i);
                    float d=nearest[commonKeys[i]-'a'];
                    if (d>2.3f) { bound=Float.MAX_VALUE; break; }
                    bound+=d;
                }
                if (bound<n*.45f) rounded(commonKeys,0,n,endpoints,e.word,e.prior);
                continue;
            }
            evaluate(e, endpoints, -1);
            // A finger sometimes cuts a corner. For longer words with both
            // endpoints anchored, compare paths skipping one internal key.
            if (endpoints < .52f && n >= 5) {
                boolean rankSkip=n>=7 && score>.10f;
                for (int skip=1; skip<n-1; skip++) {
                    if (rankSkip) evaluate(e, endpoints, skip);
                    else if (tryCorners) corner(e,endpoints,skip);
                }
            }
        }
    }

    // A short word may lose a corner entirely. Track this result separately so
    // this hypothesis cannot lower the confidence bar for automatic commits.
    private void corner(JapanesePrediction.Entry e,float endpoints,int skip) {
        String s=e.keys;
        if (e.word.length()<3 || e.word.equals(raw)) return;
        int a=s.charAt(skip-1)-'a',b=s.charAt(skip)-'a',c=s.charAt(skip+1)-'a';
        if (arc[a*26+b]+arc[b*26+c]-arc[a*26+c]<.35f) return;
        int n=0;
        for(int i=0;i<s.length();i++) if (i!=skip) {
            int ch=s.charAt(i)-'a';
            if (nearest[ch]>.68f) return;
            routeKeys[n++]=(byte)ch;
        }
        rememberCorner(e,scorePath(n,endpoints,e.prior,false));
    }

    private void rememberCorner(JapanesePrediction.Entry e,float cost) {
        if (cost>.17f || e.word.equals(raw) || e.word.length()<3) return;
        if (inBeam(e.word)) cost-=.035f;
        if (cost<cornerCost || cost==cornerCost && e.word.compareTo(corner)<0) {
            corner=e.word;
            cornerCost=cost;
        }
    }

    private void evaluate(JapanesePrediction.Entry e, float endpoints, int skip) {
        int n=0;
        for (int i=0; i<e.keys.length(); i++) {
            if (i == skip) continue;
            routeKeys[n++]=(byte)(e.keys.charAt(i)-'a');
        }
        float score=scorePath(n,endpoints,e.prior,skip>=0);
        if (skip<0 && score<.025f && endpoints<.012f) {
            // Collinear or doubled keys can produce identical polylines.
            // A small tie-break favours the shorter explanation unless
            // there is timing evidence for the repeated key.
            int duplicates=0,matched=0;
            for (int i=1;i<n;i++) if(e.keys.charAt(i-1)==e.keys.charAt(i)) {
                duplicates++;
                if((stationary&(1<<(e.keys.charAt(i)-'a')))!=0) matched++;
            }
            score+=Math.max(-.006f,Math.min(.006f,n*.00015f+duplicates*.0008f-matched*.003f));
        }
        else if (e.word.indexOf('ー')>=0 && !inBeam(e.word)) {
            // Unmarked traces frequently pass straight through the same
            // vowels. A stretch is less likely without a pause on that vowel.
            boolean marked=false;
            for(int i=1;i<n;i++) if(e.keys.charAt(i-1)==e.keys.charAt(i) &&
                    (held&(1<<(e.keys.charAt(i)-'a')))!=0) {marked=true;break;}
            if (!marked) score+=.065f;
        }
        if (tryCorners && skip>=0 && score<.315f) rememberCorner(e,score-.145f);
        rank(e.word,score,e.prior,skip>=0);
    }

    private static float norm(double dx,double dy) {
        return (float)Math.sqrt(dx*dx+dy*dy);
    }

    private float scorePath(int n,float endpoints,int prior,boolean skip) {
        float span=0f;
        for(int i=1;i<n;i++)span+=keySpan[routeKeys[i-1]*26+routeKeys[i]];
        float ratio=Math.abs(span-length)/length;
        if(ratio>.7f)return Float.MAX_VALUE;
        float walked=0;
        int cursor=0;
        for(int i=1;i<n;i++) {
            int a=routeKeys[i-1],b=routeKeys[i];
            float d=scaledSpan[a*26+b];
            if(d<.00001f)continue;
            float x=normalized[a*2],y=normalized[a*2+1];
            float dx=normalized[b*2]-x,dy=normalized[b*2+1]-y;
            while(cursor<N && cursor*span/(N-1)<=walked+d) {
                float f=(cursor*span/(N-1)-walked)/d;
                ideal[cursor*2]=x+f*dx;
                ideal[cursor*2+1]=y+f*dy;
                cursor++;
            }
            walked+=d;
        }
        int end=routeKeys[n-1]*2;
        while(cursor<N) {
            ideal[cursor*2]=normalized[end];
            ideal[cursor*2+1]=normalized[end+1];
            cursor++;
        }
        return shape(endpoints,ratio,prior,skip);
    }

    private float shape(float endpoints,float ratio,int prior,boolean skip) {
        float total=0;
        // A shift by one or two samples already costs .035 or .140.
        // Nonnegative squared distances cannot beat a smaller aligned cost.
        for(int i=0;i<2*N;i+=2) {
            float x=input[i],y=input[i+1];
            float best=d2(x,y,ideal[i],ideal[i+1]);
            if(best>.035f) {
                if(i>=2)best=Math.min(best,d2(x,y,ideal[i-2],ideal[i-1])+.035f);
                if(i<2*N-2)best=Math.min(best,d2(x,y,ideal[i+2],ideal[i+3])+.035f);
                if(best>.14f) {
                    if(i>=4)best=Math.min(best,d2(x,y,ideal[i-4],ideal[i-3])+.14f);
                    if(i<2*N-4)best=Math.min(best,d2(x,y,ideal[i+4],ideal[i+5])+.14f);
                }
            }
            total+=best;
            if(total>N*.75f)return Float.MAX_VALUE;
        }
        return total/N+endpoints*.18f+ratio*ratio*.36f+prior*.006f+(skip?.145f:0f);
    }

    private void rank(String candidate,float value,int prior,boolean partial) {
        if (value>.75f) return;
        if (options!=null && value<.58f) options.add(candidate,value,prior,partial);
        if (inBeam(candidate)) value-=.035f;
        if (candidate.equals(raw)) rawScore=Math.min(rawScore,value);
        if (value<score || value==score && candidate.compareTo(word)<0) {
            if (!candidate.equals(word)) { second=score; next=word; nextPrior=this.prior; }
            score=value;
            word=candidate;
            this.prior=prior;
            this.partial=partial;
        } else if (!candidate.equals(word) && (value<second ||
                value==second && candidate.compareTo(next)<0)) {
            second=value;
            next=candidate;
            nextPrior=prior;
        }
    }

    private static float d2(float ax, float ay, float bx, float by) {
        return (ax-bx)*(ax-bx)+(ay-by)*(ay-by);
    }

    /** Equally spaced points on a polyline. Holding a key need not duplicate its letter. */
    private static float sample(float[] p, int stride, int count, float[] out) {
        float length = 0;
        for (int i=1; i<count; i++) {
            int a = i*stride;
            length += (float)Math.hypot((p[a]-p[a-stride])*10, (p[a+1]-p[a-stride+1])*3);
        }
        float walked = 0;
        int cursor = 0;
        for (int i=1; i<count; i++) {
            int b=i*stride, a=b-stride;
            float x=p[a]*10, y=p[a+1]*3, dx=p[b]*10-x, dy=p[b+1]*3-y;
            float d=(float)Math.hypot(dx,dy);
            if (d<.00001f) continue;
            while (cursor<N && cursor*length/(N-1) <= walked+d) {
                float f=(cursor*length/(N-1)-walked)/d;
                out[2*cursor]=x+f*dx;
                out[2*cursor+1]=y+f*dy;
                cursor++;
            }
            walked+=d;
        }
        while (cursor<N) {
            out[2*cursor]=10*p[(count-1)*stride];
            out[2*cursor+1]=3*p[(count-1)*stride+1];
            cursor++;
        }
        return length;
    }
}
