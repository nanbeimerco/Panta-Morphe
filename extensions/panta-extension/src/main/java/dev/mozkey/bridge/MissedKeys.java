// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import dev.mozkey.bridge.QwertyCorrection.Match;
import java.util.function.BooleanSupplier;

/**
 * Last pass for one gap of one or two keys. A gap has to explain the
 * ENTIRE spelling; no substitutions or edits at a second position. Only
 * return suggestions when all distinct remaining forms fit in free slots.
 * Uses the existing immutable index. General candidate discovery runs on
 * the worker. Only an imminent auto-correction of mixed kana and letters
 * asks the same bounded index for a competing reading on the input path.
 */
final class MissedKeys {
    private MissedKeys(){}
    private static final int LIMIT=2;

    // An unresolved consonant can belong to an omitted syllable. When an
    // entire competing word explains the same confirmed keys, let the user
    // decide. Never change a word made up of kana, a digit or an edge hint.
    static Match guard(QwertyCorrection model,String typed,Match base,TouchEvidence touch) {
        if(typed==null || typed.length()>20 || touch.length<5 || touch.length>20 ||
                base.extra!=null)return base;
        for(int i=0;i<typed.length();i++) {
            char c=typed.charAt(i);
            if(c<'a' || c>'z')continue;
            Match manual=new Match(base.value,base.alternative,base.reserve,false);
            Match other=fill(model,typed,manual,touch,null);
            return other==manual?base:other;
        }
        return base;
    }

    static Match fill(QwertyCorrection model,String typed,Match base,
                      TouchEvidence touch,BooleanSupplier cancelled) {
        if(touch==null || touch.count!=0 || !touch.hasLength() || touch.length>20 ||
                base==null && touch.length<6 ||
                typed==null || typed.length()<3 || typed.length()>20 ||
                base!=null && (base.confident || base.extra!=null) ||
                cancelled!=null && cancelled.getAsBoolean())return base;
        if(!model.extraAllowed(typed,null) || model.compoundReading(typed) ||
                model.shortCompound(typed) || model.modifierPhrase(typed))return base;
        String text=RomajiDetector.normalizedReading(typed);
        if(text==null)return base;
        int kana=0;
        for(int i=0;i<text.length();i++)if(text.charAt(i)>='ぁ' && text.charAt(i)<='ゖ')kana++;
        if(kana<2)return base;
        String keys=RomajiDetector.lettersForReading(text,false);
        if(keys==null)return base;
        if(!touch.compatible(keys))keys=new TouchModel().spelling(text,touch,keys);
        if(keys==null || model.englishWord(keys))return base;
        for(int i=0;i<keys.length();i++)if(keys.charAt(i)<'a' || keys.charAt(i)>'z')return base;
        ReadingIndex index=ReadingIndex.INSTANCE;
        if(index==null || tail(index,index.root,keys,0)>=0)return base;
        // No suggestion for exact spellings or unfinished prefixes. At
        // least one actual key must also follow the gap (including a
        // possible final n). The user keeps typing their own word.
        int room=base!=null && base.reserve!=null?1:LIMIT;
        int begin=index.root;
        String first=null,second=null;
        RomajiDetector detector=null;
        for(int i=0;i<keys.length() && begin>=0;i++) {
            if(cancelled!=null && cancelled.getAsBoolean())return base;
            int left=index.outgoing(begin);
            for(;left!=0;left&=left-1){
                int a=Integer.numberOfTrailingZeros(left);
                int step=index.next(begin,a);
                int right=index.outgoing(step);
                // Bit 26 represents the path that inserts just one key.
                for(int combination=right|(1<<26);combination!=0;combination&=combination-1){
                    int b=Integer.numberOfTrailingZeros(combination);
                    int node=tail(index,b==26?step:index.next(step,b),keys,i);
                    if(node<0 || !index.complete(node))continue;
                    if(detector==null)detector=new RomajiDetector();
                    String insert=String.valueOf((char)('a'+a));
                    if(b!=26)insert+=(char)('a'+b);
                    String word=detector.candidateKana(keys.substring(0,i)+insert+keys.substring(i));
                    if(word==null || word.length()<4 || word.equals(typed) ||
                            word.equals(first) || word.equals(second) || !model.knownReading(word) ||
                            base!=null && (word.equals(base.value) || word.equals(base.alternative) ||
                            word.equals(base.reserve)))continue;
                    if(model.preserveCompound(typed,new Match(word,false))==null)continue;
                    if(first==null)first=word;
                    else if(room>=2 && second==null)second=word;
                    else return base;
                }
            }
            begin=index.next(begin,keys.charAt(i)-'a');
        }
        if(first==null || cancelled!=null && cancelled.getAsBoolean())return base;
        if(base==null)return new Match(first,second,false);
        if(base.alternative==null)return new Match(base.value,first,second,false);
        if(base.reserve==null)return new Match(base.value,base.alternative,first,second,false);
        return new Match(base.value,base.alternative,base.reserve,first,false);
    }

    private static int tail(ReadingIndex index,int node,String keys,int i) {
        while(node>=0 && i<keys.length())node=index.next(node,keys.charAt(i++)-'a');
        return node;
    }
}
