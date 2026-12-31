// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.icu.text.BreakIterator;
import dev.mozkey.bridge.meltype.JapaneseLexicon;
import java.util.List;
import java.util.Locale;

/** Boundaries for one leftward gesture. No editor text leaves the call. */
final class PhraseBreaks {
    static final int WINDOW=192, AFTER=16, LIMIT=16;
    private static final int MAX_UNIT=48;
    private static final String CLOSE="。、，．！？…‥」』）】〉》〕］”’.,!?:;)]}";
    private static final String OPEN="「『（【〈《〔［“‘([{";
    private static final String PARTICLES="|は|が|を|に|の|で|と|も|へ|や|には|では|から|まで|より|でも|なら|だけ|とは|";
    private PhraseBreaks(){}

    private static boolean line(int c) {
        return c=='\n'||c=='\r'||c==0x2028||c==0x2029;
    }
    private static boolean space(int c) {
        return !line(c) && (Character.isWhitespace(c)||Character.isSpaceChar(c));
    }
    private static boolean kana(int c) {
        return c>=0x3041 && c<=0x309f;
    }
    private static boolean kata(int c) {
        return c>=0x30a1 && c<=0x30ff || c>=0xff66 && c<=0xff9f;
    }
    private static boolean han(int c) {
        return c==0x3005 || Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN;
    }
    private static boolean lexical(int c) {
        return Character.isLetterOrDigit(c) || c=='_' || kana(c) || kata(c) || han(c);
    }
    private static boolean particle(String s) {
        return s.length()<=3 && PARTICLES.contains("|"+s+"|");
    }
    private static boolean dependent(String s) {
        return JapaneseLexicon.isFunctionWord(s) || particle(s)
                || "|ま|ませ|ました|まし|しま|しまっ|っ|んで|てい|み|こう|ざ|ございます|だっ|よう|ろう|".contains("|"+s+"|");
    }
    // ICU splits at word boundaries, including particles, fragments of
    // inflections and the successive nouns of a compound. Merge those pieces.
    private static boolean join(String a,String b,String remaining) {
        int end=a.codePointBefore(a.length()), start=b.codePointAt(0);
        if(!lexical(end) || !lexical(start))return false;
        if(a.equals("お") || a.equals("ご"))return han(start) || kata(start) || remaining.startsWith("ざい");
        if(remaining.startsWith("ござい") || remaining.startsWith("くださ"))return true;
        if(particle(a)) {
            if(a.equals("が") && b.equals("っ"))return true;
            if(a.equals("で") && (b.equals("す") || b.equals("し") || b.equals("した")))return true;
            return b.equals("は") || b.equals("も") || b.equals("の") || b.equals("に");
        }
        if(particle(b) && !remaining.startsWith("がっ"))return true;
        if(dependent(b))return true;
        if(kana(start)) {
            if(han(end) && b.length()<=2)return true;  // okurigana
            if(a.endsWith("っ") || a.equals("て") || a.endsWith("って") || a.endsWith("んで"))
                return b.length()<=2;
            return false;
        }
        if(han(start) || kata(start))return han(end) || kata(end) || Character.isDigit(end);
        return !(kana(end) || han(end) || kata(end));
    }

    // Extra checks for old ICU versions and a cursor inside a cluster.
    private static boolean intact(String s,int at) {
        if(at<0 || at>s.length())return false;
        if(at==0 || at==s.length())return true;
        int a=s.codePointBefore(at),b=s.codePointAt(at);
        int type=Character.getType(b);
        if(Character.isHighSurrogate(s.charAt(at-1)) || Character.isLowSurrogate(s.charAt(at)))return false;
        return a!=0x200d && b!=0x200d && !(a=='\r' && b=='\n') &&
                type!=Character.NON_SPACING_MARK && type!=Character.COMBINING_SPACING_MARK &&
                type!=Character.ENCLOSING_MARK && !(b>=0x1f3fb && b<=0x1f3ff) &&
                !(b>=0xe0020 && b<=0xe007f);
    }

    private static int previous(BreakIterator chars,String text,int at) {
        int p=chars.preceding(at);
        while(p>0 && !intact(text,p))p=chars.preceding(p);
        return p;
    }

    /** A sequence of UTF-16 lengths, nearest to the cursor first. */
    static int[] plan(String before,String after,boolean clipped,String composing,List<String[]> shown) {
        int[] lengths=new int[LIMIT];
        if(before.isEmpty() || before.length()>WINDOW || after.length()>AFTER)return lengths;
        String text=before+after;
        BreakIterator chars=BreakIterator.getCharacterInstance(Locale.JAPANESE);
        chars.setText(text);
        int end=before.length();
        if(!chars.isBoundary(end) || !intact(text,end) || Character.isHighSurrogate(before.charAt(end-1)))
            return lengths;
        boolean[] marks=new boolean[end+1];
        int open=before.length()-composing.length();
        boolean live=open>=0 && !composing.isEmpty() && before.endsWith(composing)
                && chars.isBoundary(open) && intact(text,open);
        if(!composing.isEmpty() && !live)return lengths;

        // The live engine is authoritative only if every part matches the
        // visible soft commit. A stale strip must never point into other text.
        boolean useParts=live && shown!=null && shown.size()>1 && shown.size()<=64;
        if(useParts){
            int pos=open;
            for(String[] s:shown){
                if(s==null || s.length==0 || s[0]==null || s[0].isEmpty() ||
                        !before.startsWith(s[0],pos) || !chars.isBoundary(pos) || !intact(text,pos)){
                    useParts=false; break;
                }
                marks[pos]=true;
                pos+=s[0].length();
            }
            useParts&=pos==end;
        }
        if(!useParts)java.util.Arrays.fill(marks,false);
        if(live)marks[open]=true;
        int stop=useParts?open:end;
        if(stop>0)words(before,chars,marks,stop);
        if(live)marks[open]=true;

        for(int j=0;j<lengths.length && end>0;j++) {
            int at=end;
            int floor=live && end>open?open:0;
            int p=previous(chars,text,at);
            if(p<floor)break;
            if(line(text.codePointAt(p)))at=p;
            else {
                while(p>=floor && space(text.codePointAt(p))) { at=p;p=previous(chars,text,at); }
                while(p>=floor && CLOSE.indexOf(text.codePointAt(p))>=0 && at-p==1) { at=p;p=previous(chars,text,at); }
                if(p>=floor && !line(text.codePointAt(p)) && !space(text.codePointAt(p))) {
                    at=p;
                    int clusterEnd=chars.following(at);
                    boolean keycap=clusterEnd>at && text.charAt(clusterEnd-1)==0x20e3;
                    if(!keycap && lexical(text.codePointAt(at)) && at>floor) {
                        while(at>floor && !marks[at]) {
                            int prev=previous(chars,text,at);
                            if(prev<floor || line(text.codePointAt(prev)) || space(text.codePointAt(prev)))break;
                            at=prev;
                        }
                        int prev=previous(chars,text,at);
                        if(prev>=floor && OPEN.indexOf(text.codePointAt(prev))>=0)at=prev;
                    }
                }
            }
            if(at<0 || at>=end || at==0 && clipped || end-at>MAX_UNIT ||
                    !chars.isBoundary(at) || !intact(text,at))break;
            for(int i=at;i<end;i++) {
                char c=text.charAt(i);
                if(Character.isHighSurrogate(c)){
                    if(++i==end || !Character.isLowSurrogate(text.charAt(i)))return lengths;
                }else if(Character.isLowSurrogate(c))return lengths;
            }
            lengths[j]=end-at;
            end=at;
        }
        return lengths;
    }

    // In all-hiragana writing the ICU dictionary can recognise a different
    // noun spanning the subject marker and the following verb stem. Only
    // repair an unambiguous subject/object + progressive construction. Do
    // not cross script boundaries, other particles or the live conversion.
    private static void kanaProgressive(String s,boolean[] marks,int limit) {
        for(int p=0;p<limit;) {
            if(!kana(s.charAt(p))){p++;continue;}
            int a=p;
            while(p<limit && kana(s.charAt(p)))p++;
            if(p-a<6 || p-a>24 || a>0 && lexical(s.codePointBefore(a)))continue;
            String run=s.substring(a,p);
            int stem=Math.max(run.lastIndexOf("てい"),run.lastIndexOf("でい"));
            if(stem<4 || !"|る|るよ|るね|た|たよ|ます|ますか|ました|ません|ましたか|".contains("|"+run.substring(stem+2)+"|"))continue;
            int part=-1;
            for(int i=1;i<stem;i++) {
                char c=run.charAt(i);
                if("はをが".indexOf(c)<0 || c=='が' && run.charAt(i+1)=='っ')continue;
                if(part>=0){part=-1;break;}
                part=i;
            }
            if(part<2 || part>6 || stem-part<2 || stem-part>6)continue;
            // Do not merge a preceding adverb when the noun was
            // already segmented correctly. The verb can still be split.
            if(!marks[a+part+1] && !marks[a+part])java.util.Arrays.fill(marks,a+1,a+part+1,false);
            marks[a+part+1]=true;
            java.util.Arrays.fill(marks,a+part+2,p,false);
        }
    }

    private static void words(String before,BreakIterator chars,boolean[] marks,int end) {
        BreakIterator it=BreakIterator.getWordInstance(Locale.JAPANESE);
        it.setText(before.substring(0,end));
        String prior="";
        int p=it.first();
        for(int q=it.next();q!=BreakIterator.DONE;q=it.next()){
            String token=before.substring(p,q);
            if(chars.isBoundary(p) && intact(before,p) && (p==0 || !join(prior,token,before.substring(p,end))))
                marks[p]=true;
            prior=token;
            p=q;
        }
        kanaProgressive(before,marks,end);
    }
}
