// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import org.junit.Test;
import static org.junit.Assert.*;
import dev.mozkey.bridge.TapCalibration.Profile;
import dev.mozkey.bridge.TapCalibration.Sample;

public class TapCalibrationTest {
    // Controlled offsets, independent of the words used in the candidate replay.
    static Profile train(float dx,float dy){
        Sample all=new Sample();
        int n=0;
        for(String[] drill:TapCalibration.DRILLS) {
            Sample word=new Sample();
            for(char c:drill[1].toCharArray()) {
                assertTrue(word.add(c,dx+((n*13)%9-4)*.015f,dy+((n*7)%11-5)*.012f));
                n++;
            }
            all.merge(word);
        }
        assertEquals(TapCalibration.taps(),all.count);
        Profile fit=all.fit(38,46);
        assertNotNull(fit);
        return fit;
    }

    @Test public void promptsAndRomajiAgree(){
        dev.mozkey.bridge.meltype.RomajiDetector parser=new dev.mozkey.bridge.meltype.RomajiDetector();
        java.util.Set<String> words=new java.util.HashSet<>();
        assertEquals(91,TapCalibration.taps());
        assertEquals(119,TapCalibration.count(TapCalibration.MORE));
        for(String[][] lesson:new String[][][]{TapCalibration.DRILLS,TapCalibration.MORE}){
            for(String[] word:lesson){
                assertTrue(words.add(word[0]));
                assertEquals(word[1],word[0],parser.convertLenient(word[1],true));
            }
        }
    }

    @Test public void rejectsBadSamplesAndIncompleteLessons(){
        Sample s=new Sample();
        assertFalse(s.add('a',.9f,0));
        assertFalse(s.add('a',.64f,.64f));
        assertFalse(s.add('a',Float.NaN,0));
        assertFalse(s.add('a',0,Float.NEGATIVE_INFINITY));
        assertFalse(s.add('9',0,0));
        assertEquals(0,s.count);
        assertTrue(s.add('a',.65f,.05f)); // a real boundary miss
        assertNull(s.fit(38,46));
        for(int i=0;i<120;i++)s.add('a',.2f,.2f);
        assertNull(s.fit(38,46)); // insufficient coverage
        assertFalse(Profile.validSize(5,42));
        assertFalse(Profile.validSize(34,200));
    }

    @Test public void noInventedDirectionFromJitterOrASingleWildTap(){
        assertArrayEquals(new byte[52],train(0,0).encoded());
        Sample s=new Sample();
        for(String[] d:TapCalibration.DRILLS)
            for(char c:d[1].toCharArray())assertTrue(s.add(c,c=='g'?.71f:0,0));
        assertArrayEquals(new byte[52],s.fit(38,46).encoded());
    }

    @Test public void sameMissHasDifferentWeightForDifferentPeople(){
        Profile right=train(.24f,-.18f),left=train(-.24f,.18f);
        assertTrue(right.matches(39,43));
        assertFalse(right.matches(65,46));
        assertFalse(right.matches(38,30));
        assertTrue(right.band('o','i',false,1)>.18f);
        assertEquals(0,left.band('o','i',false,1),0);
        assertTrue(left.band('u','i',false,-1)>.18f);
        assertEquals(0,right.band('u','i',false,-1),0);
        assertTrue(right.band('8','i',true,-1)>.31f);
        assertEquals(0,left.band('8','i',true,-1),0);
        assertTrue(right.shift('q',false)<=8); // unseen letter
        assertTrue(Math.abs(right.shift('a',false))>8);
        for(byte v:train(.68f,.35f).encoded())assertTrue(Math.abs((int)v)<=20);
    }

    /** Directional or key-specific drift, superimposed noise, independent held-out taps.
     * This measures the geometry gate alone, before dictionary/commit guards. */
    @Test public void noisyProfilesAcrossBothHands(){
        final String rows=" qwertyuiop asdfghjkl zxcvbnm ";
        final String letters="aiueokstnhmyrwgzdbpjfc";
        final int users=60;
        int[] correct=new int[3],distractors=new int[3];
        for(int group=0;group<3;group++)for(int rounds=1;rounds<=2;rounds++){
            java.util.Random rnd=new java.util.Random(174511L+group*237+rounds*11);
            for(int u=0;u<users;u++){
                double average=new double[]{.135,.038,.19}[group];
                double different=new double[]{.097,.175,.034}[group];
                double left=rnd.nextGaussian()*average,right=rnd.nextGaussian()*average;
                double[] shift=new double[26],noise=new double[26];
                for(int j=0;j<26;j++){
                    double side="qwertasdfgzxcv".indexOf((char)('a'+j))<0?right:left;
                    shift[j]=Math.min(.36,Math.max(-.36,side+rnd.nextGaussian()*different));
                    noise[j]=.135+rnd.nextDouble()*.096;
                }
                Sample s=new Sample();
                for(int k=0;k<rounds;k++){
                    for(String[] word:k==0?TapCalibration.DRILLS:TapCalibration.MORE){
                        for(char c:word[1].toCharArray()){
                            int j=c-'a';
                            float dx=(float)(shift[j]+rnd.nextGaussian()*noise[j]);
                            if(rnd.nextInt(75)==0)dx+=rnd.nextGaussian()*.45;
                            while(!s.add(c,dx,(float)rnd.nextGaussian()*.14f))
                                dx=(float)(shift[j]+rnd.nextGaussian()*noise[j]);
                        }
                    }
                }
                Profile p=s.fit(38,46);
                for(int i=0;i<480;i++){
                    char desired=letters.charAt(rnd.nextInt(letters.length()));
                    int j=desired-'a';
                    double x=shift[j]+rnd.nextGaussian()*noise[j];
                    if(Math.abs(x)>.89)continue;
                    int dir=x<0?-1:1;
                    char adjacent=rows.charAt(rows.indexOf(desired)+dir);
                    if(adjacent==' ')continue;
                    boolean miss=Math.abs(x)>.50;
                    double distance=Math.abs(.5-Math.abs(x));
                    char hit=miss?adjacent:desired,goal=miss?desired:adjacent;
                    int sign=miss?dir:-dir;
                    double one=.08+.01*Math.max(0,sign*p.shift(goal,false));
                    double both=p.band(hit,goal,false,sign);
                    int[] bin=miss?correct:distractors;
                    if(distance<=.08)bin[0]++;
                    if(distance<=one)bin[1]++;
                    if(distance<=Math.max(.08,both))bin[2]++;
                }
            }
        }
        assertTrue(correct[2]>correct[0] && correct[2]>=correct[1]);
        assertTrue(distractors[2]<distractors[1]);
    }

    @Test public void checksTheHitAndIntendedSideOfTheBoundary(){
        byte[] values=new byte[52];
        values['i'-'a']=12;
        float single=new Profile(38,46,values).band('o','i',false,1);
        values['o'-'a']=16;
        assertTrue(new Profile(38,46,values).band('o','i',false,1)>single);
        values['o'-'a']=-8;
        assertTrue(new Profile(38,46,values).band('o','i',false,1)<single);
        values['o'-'a']=-12;
        float competing=new Profile(38,46,values).band('o','i',false,1);
        assertTrue(competing>.08f && competing<single);
        Sample both=new Sample();
        for(String[][] prompts:new String[][][]{TapCalibration.DRILLS,TapCalibration.MORE})
            for(String[] word:prompts)
                for(char c:word[1].toCharArray())assertTrue(both.add(c,c=='o'?-.27f:.22f,-.15f));
        Profile measured=both.fit(36,43);
        float band=measured.band('o','i',false,1);
        assertTrue(band>=.145f && band<.23f);
    }

    @Test public void oneKeyCanReverseAHandPrior(){
        Sample s=new Sample();
        for(String[] d:TapCalibration.DRILLS)
            for(char c:d[1].toCharArray())
                assertTrue(s.add(c,c=='o'?-.29f:.2f,0));
        Profile fit=s.fit(38,46);
        assertTrue(fit.shift('o',false)<0);
        assertTrue(fit.shift('i',false)>0);
        assertEquals(0,fit.band('p','o',false,1),0);
        assertEquals(0,fit.band('8','i',true,-1),0);
        byte[] copy=fit.encoded();
        copy[14]=20;
        assertTrue(fit.shift('o',false)<0);
        copy[0]=21;
        assertThrows(IllegalArgumentException.class,()->new Profile(38,46,copy));
    }
}
