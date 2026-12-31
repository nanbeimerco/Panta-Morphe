// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

/**
 * Supervised QWERTY calibration. The target is the letter highlighted by the
 * lesson, never inferred from text in an editor. Normalised, clipped moments
 * exist only until the lesson is saved or dismissed. The resulting settings
 * are small, signed allowances in hundredths of a key, not touch samples.
 */
final class TapCalibration {
    private TapCalibration() {}
    static final String[][] DRILLS={
        {"あおいそら","aoisora"},
        {"えきまで","ekimade"},
        {"あさのひかり","asanohikari"},
        {"ゆきだるま","yukidaruma"},
        {"よるのうみ","yorunoumi"},
        {"なつやすみ","natuyasumi"},
        {"とどいたはこ","todoitahako"},
        {"おみやげ","omiyage"},
        {"わたしのて","watasinote"},
        {"かえりみち","kaerimiti"}
    };
    // Optional second pass includes more consonants, small kana, doubled
    // consonants and common spellings not seen in the quick measurement.
    static final String[][] MORE={
        {"つめたいみず","tsumetaimizu"},
        {"あたたかいおちゃ","atatakaiotya"},
        {"みじかいえんぴつ","mijikaienpitu"},
        {"たてもののそと","tatemononosoto"},
        {"はじめてのたび","hajimetenotabi"},
        {"きっぷをかう","kippuwokau"},
        {"ちずをみる","chizuwomiru"},
        {"まつりのたいこ","maturinotaiko"},
        {"そらをとぶ","sorawotobu"},
        {"ひるやすみ","hiruyasumi"}
    };
    static int taps(){return count(DRILLS);}
    static int count(String[][] drills) {
        int n=0;
        for (String[] word:drills) n+=word[1].length();
        return n;
    }

    private static final int KEYS=26, LEFT=KEYS, RIGHT=KEYS+1;
    private static int side(char key) {
        return "qwertasdfgzxcv".indexOf(key)>=0 ? LEFT:RIGHT;
    }

    private static final class Moment {
        int count;
        double sum,square;
        void add(float x) {
            double v=Math.max(-.55,Math.min(.55,x));
            count++;
            sum+=v;
            square+=v*v;
        }
        void merge(Moment m) {
            count+=m.count;
            sum+=m.sum;
            square+=m.square;
        }
        // Estimate the hand prior without counting this same key twice.
        // A consistent opposite movement can override the prior. No single
        // observation can produce a large allowance on an unfamiliar key.
        byte allowance(Moment hand) {
            int other=hand.count-count;
            double prior=(hand.sum-sum)/(other+10.);
            double own=count==0?0:sum/count;
            double variance=count==0?0:Math.max(0,square/count-own*own);
            double estimate=(sum+4*prior)/(count+4.);
            if(count<2){
                // One stray tap is not a personal tendency. Use only the
                // other letters on this side, and abstain on disagreement.
                if(own*prior<0 && Math.abs(own)>.08)return 0;
                estimate=prior;
            }
            double noise=.032+.45*Math.sqrt((variance*count+.08)/((count+2.)*(count+4.)));
            double shift=Math.max(0,Math.abs(estimate)-noise);
            if(count<2)shift=Math.min(.08,shift);
            if(shift<.025)return 0;
            return (byte)Math.round(Math.copySign(Math.min(.20,shift)*100,estimate));
        }
    }

    static final class Sample {
        private final Moment[] x=new Moment[KEYS+2],y=new Moment[KEYS+2];
        int count;
        Sample() {
            for(int i=0;i<x.length;i++){x[i]=new Moment();y[i]=new Moment();}
        }
        // Reject a different target or a skipped letter. Allow a miss at
        // the neighbouring edge; counting only correct keys biases the fit.
        boolean add(char goal,float dx,float dy) {
            if(goal<'a' || goal>'z' || !Float.isFinite(dx) || !Float.isFinite(dy) ||
                    dx*dx+dy*dy>.81f || Math.abs(dx)>.80f || Math.abs(dy)>.80f)return false;
            int at=goal-'a',h=side(goal);
            x[at].add(dx);y[at].add(dy);x[h].add(dx);y[h].add(dy);
            count++;
            return true;
        }
        void merge(Sample word) {
            for(int i=0;i<x.length;i++){x[i].merge(word.x[i]);y[i].merge(word.y[i]);}
            count+=word.count;
        }
        Profile fit(int widthDp,int heightDp) {
            if(count<taps() || x[LEFT].count<20 || x[RIGHT].count<20 ||
                    !Profile.validSize(widthDp,heightDp))return null;
            byte[] correction=new byte[KEYS*2];
            for(int i=0;i<KEYS;i++){
                int h=side((char)('a'+i));
                correction[i]=x[i].allowance(x[h]);
                correction[KEYS+i]=y[i].allowance(y[h]);
            }
            return new Profile(widthDp,heightDp,correction);
        }
    }

    static final class Profile {
        final int width,height;
        private final byte[] offsets;
        Profile(int width,int height,byte[] offsets) {
            if(!validSize(width,height) || offsets.length!=2*KEYS)throw new IllegalArgumentException();
            for(byte v:offsets)if(v < -20 || v>20)throw new IllegalArgumentException();
            this.width=width;this.height=height;this.offsets=offsets.clone();
        }
        static boolean validSize(int w,int h) {
            return w>=16 && w<=160 && h>=16 && h<=120;
        }
        boolean matches(float w,float h) {
            return Math.abs(w-width)<=width*.18f && Math.abs(h-height)<=height*.22f;
        }
        int shift(char target,boolean vertical) {
            return offsets[(vertical?KEYS:0)+target-'a'];
        }
        byte[] encoded(){return offsets.clone();}

        // dx/dy are the signed drift needed to reach the hit key from the
        // intended key. Existing confirmed substitution votes can strengthen
        // an observed tendency, never create one in a different direction.
        float band(char hit,char target,boolean vertical,int direction) {
            int travel=direction*shift(target,vertical);
            if(travel<=0)return 0;
            float extra=travel*.01f;
            if(hit>='a' && hit<='z'){
                // Consider both sides of the boundary. If this letter itself
                // is usually hit near that edge, the evidence is ambiguous.
                // Reinforce coherent drift only slightly, never beyond 4%.
                int same=direction*shift(hit,vertical);
                // Competing tendencies still justify a manual alternative.
                // Do not cancel a measured drift completely at a shared edge.
                if(same<0)extra=Math.max(extra*.5f,extra+same*.01f);
                else extra+=Math.min(.04f,same*.0025f);
            }
            if(KeyErrors.digit(hit))return Math.min(.40f,.25f+extra);
            return Math.min(.28f,(vertical?.045f:.08f)+extra);
        }
    }
}
