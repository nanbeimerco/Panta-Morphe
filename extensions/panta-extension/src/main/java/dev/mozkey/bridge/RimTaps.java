// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.List;

/**
 * A narrow boundary can survive a run of ordinary off-centre taps. Keep
 * three source/alternative pairs, counted backwards from the current end.
 * The other taps contribute two bits of spelling class, never a key log.
 * Nothing leaves this composition, even for the background ranker.
 */
final class RimTaps {
    private static final int WIDTH=16;
    private final int[] offset=new int[3];
    private final char[] hit=new char[3], near=new char[3];
    private int size,span,classes;
    private final RomajiDetector parser=new RomajiDetector();

    void clear() {
        while(size>0) {
            --size;
            offset[size]=hit[size]=near[size]=0;
        }
        span=classes=0;
    }

    private static int group(char c) {
        return KeyErrors.digit(c)?3:"aiueo".indexOf(c)>=0?1:"nywh".indexOf(c)>=0?2:0;
    }

    // Fork only when a learned boundary supplies new evidence. The ordinary
    // path keeps its three original observations and always has first refusal.
    RimTaps copy() {
        RimTaps other=new RimTaps();
        other.size=size;other.span=span;other.classes=classes;
        System.arraycopy(offset,0,other.offset,0,size);
        System.arraycopy(hit,0,other.hit,0,size);
        System.arraycopy(near,0,other.near,0,size);
        return other;
    }

    void tap(char primary,char neighbor) {
        if(RomanNet.ALPHABET.indexOf(primary)<0){clear();return;}
        classes=(classes<<2)|group(primary);
        span=Math.min(WIDTH,span+1);
        for(int i=0;i<size;i++)offset[i]++;
        if(size>0 && offset[size-1]>=WIDTH) {
            --size;
            offset[size]=hit[size]=near[size]=0;
        }
        if(neighbor<'a' || neighbor>'z' || neighbor==primary)return;
        size=Math.min(size+1,hit.length);
        for(int i=size-1;i>0;i--) {
            offset[i]=offset[i-1];hit[i]=hit[i-1];near[i]=near[i-1];
        }
        offset[0]=0;hit[0]=primary;near[0]=neighbor;
    }

    // Only use a right-aligned spelling which accounts for every recent
    // class and every boundary inside this word. A prefix is never replayed.
    private int aligned(String keys) {
        if(keys==null || keys.length()>span || keys.length()<3)return 0;
        int n=keys.length();
        for(int i=0;i<n;i++)if(group(keys.charAt(n-1-i))!=((classes>>>(2*i))&3))return 0;
        int count=0;
        while(count<size && offset[count]<n) {
            if(keys.charAt(n-1-offset[count])!=hit[count])return 0;
            count++;
        }
        return count;
    }

    private static boolean particle(QwertyCorrection model,String word) {
        int last=word.length()-1;
        return last>=2 && "はもにをがでとのへ".indexOf(word.charAt(last))>=0 &&
                model.knownReading(word.substring(0,last));
    }

    // An unfinished polite ending may be repaired, but never completed.
    private static boolean inflection(QwertyCorrection model,String word) {
        return word.length()>=4 && word.endsWith("まし") && model.protectedForm(word+"た");
    }

    // A live conversion can present the damaged ending as multiple kanji.
    // Only reconsider it for a broken digit syllable or two close boundaries
    // restoring a polite inflection. Keep the exact visible prefix. No guess
    // about a boundary is made from the length of a kanji string.
    QwertyInput.Choice converted(QwertyCorrection model,String display,String full,
                                List<String[]> parts) {
        if(size==0 || parts==null || parts.isEmpty() || parts.size()>64 ||
                full==null || full.length()>64 || model.knownReading(full) ||
                model.protectedForm(full))return null;
        boolean numeric=KeyErrors.hasNumber(full);
        if(!numeric && size<2)return null;
        int source=0,shown=0;
        for(String[] p:parts) {
            if(p==null || p.length<3 || !"0".equals(p[2]) || p[0]==null || p[1]==null ||
                    p[0].isEmpty() || p[1].isEmpty() || !display.startsWith(p[0],shown) ||
                    !full.startsWith(p[1],source))return null;
            source+=p[1].length();shown+=p[0].length();
        }
        if(source!=full.length() || shown!=display.length())return null;
        for(int i=parts.size()-1;i>=0 && i>=parts.size()-3;i--) {
            source-=parts.get(i)[1].length();
            shown-=parts.get(i)[0].length();
            if(full.length()-source>WIDTH)break;
            String suffix=full.substring(source);
            if(numeric && (!KeyErrors.hasNumber(suffix) || !KeyErrors.hasNumber(display.substring(shown))))continue;
            String corrected=repair(model,suffix,!numeric);
            if(corrected==null || !numeric && !inflection(model,corrected))continue;
            String value=display.substring(0,shown)+corrected;
            if(value.equals(display))return null;
            return new QwertyInput.Choice(display,value,null,null,0,false,null,shown);
        }
        return null;
    }

    String repair(QwertyCorrection model,String typed) {
        return repair(model,typed,false);
    }

    private String repair(QwertyCorrection model,String typed,boolean doubleHit) {
        if(size==0 || typed==null || typed.length()<3 || typed.length()>WIDTH ||
                model.knownReading(typed) || model.protectedForm(typed) || particle(model,typed) || inflection(model,typed))return null;
        StringBuilder text=new StringBuilder();
        int digits=0,kana=0;
        for(int i=0;i<typed.length();i++){
            char c=KeyErrors.narrow(typed.charAt(i));
            if(KeyErrors.digit(c)){
                // A single interrupted romaji syllable, never an amount,
                // counter, date or a run of numbers.
                if(++digits>1 || i==0 || "kstnhmyrwgzdbpfjvc".indexOf(text.charAt(i-1))<0)return null;
            }else if(c>='ぁ' && c<='ゖ')kana++;
            else if(c<'a'||c>'z')return null;
            text.append(c);
        }
        if(kana==0 || digits==0 && kana<2)return null;
        String raw=text.toString();
        String a=RomajiDetector.lettersForReading(raw,false),b=RomajiDetector.lettersForReading(raw,true);
        int ca=aligned(a),cb=aligned(b);
        if(ca==0 && cb==0 || ca>0 && cb>0 && !a.equals(b))return null;
        String keys=ca>0?a:b;
        int count=ca>0?ca:cb;
        if(model.englishWord(keys) || digits==0 && keys.length()<5)return null;
        String unique=null;
        for(int mask=1;mask<(1<<count);mask++){
            int edits=Integer.bitCount(mask);
            if(doubleHit && edits<2 || edits>1 && keys.length()<6 || edits==3 && keys.length()<9)continue;
            char[] changed=keys.toCharArray();
            for(int j=0;j<count;j++)if((mask&(1<<j))!=0)
                changed[keys.length()-1-offset[j]]=near[j];
            String word=new String(changed);
            if(KeyErrors.hasNumber(word))continue;
            RomajiDetector.RomajiAnalysis result=parser.analyzeWord(word);
            if(!result.isValid || !result.partial.isEmpty() || result.kana.equals(raw))continue;
            String candidate=result.kana;
            if(!model.knownReading(candidate) && !model.protectedForm(candidate) &&
                    !inflection(model,candidate) && !(digits>0 && particle(model,candidate)))continue;
            if(unique!=null && !unique.equals(candidate))return null;
            unique=candidate;
        }
        return unique;
    }
}
