// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.QwertyCorrection.Match;
import dev.mozkey.bridge.meltype.RomajiDetector;

/** A candidate can be assembled from predicted letters even when the whole word
 * has never been stored. A dictionary hit gives evidence, but is not mandatory. */
final class NeuralCorrection {
    private final RomanNet network;
    private final ReadingIndex index;
    private final RomajiDetector roman=new RomajiDetector();

    NeuralCorrection(RomanNet network) {
        this.network=network;
        this.index=network!=null && !network.lite ? ReadingIndex.INSTANCE : null;
    }

    // The first pass sometimes fills both slots without requesting
    // model scores. Compare interpretations for the last manual chip.
    Match reserve(QwertyCorrection model,String typed,String spelling,Match base,
                  java.util.function.BooleanSupplier cancelled) {
        if(network==null || network.lite || index==null || model.compoundReading(typed) ||
                model.shortCompound(typed) || model.modifierPhrase(typed))return base;
        if(spelling==null) {
            String normalized=RomajiDetector.normalizedReading(typed);
            if(normalized==null)return base;
            spelling=RomajiDetector.lettersForReading(normalized,false);
        }
        if(spelling==null || spelling.length()<5 || spelling.length()>22 || model.englishWord(spelling))return base;
        int kana=0;
        for(int i=0;i<typed.length();i++)if(typed.charAt(i)>='ぁ' && typed.charAt(i)<='ゖ')kana++;
        if(kana<2 || kana==typed.length() && spelling.length()<6)return base;
        int node=index.root;
        for(int i=0;i<spelling.length() && node>=0;i++)node=index.next(node,spelling.charAt(i)-'a');
        if(node>=0)return base;
        RomanRank.Evidence extra=new RomanRank.Evidence();
        extra.keys=spelling;
        extra.kana=kana;
        extra.logits=network.scores(spelling,cancelled);
        Match offered=extra.joint(model,typed,base,cancelled);
        return extra.complete(model,typed,offered,cancelled);
    }

    boolean confirms(String keys,String target) {
        if (network==null || keys.length()<5) return false;
        RomanNet.Guess[] choices=network.decode(keys);
        return choices.length>0 && choices[0].keys.equals(target) && choices[0].gain>=1.5f &&
                (choices.length==1 || choices[0].gain-choices[1].gain>=1f);
    }

    Match augment(QwertyCorrection model,String typed,Match base,float[] bias) {
        return augment(model,typed,base,bias,null);
    }

    Match augment(QwertyCorrection model,String typed,Match base,float[] bias,
                  java.util.function.BooleanSupplier cancelled) {
        return augment(model,typed,base,bias,cancelled,null);
    }

    Match augment(QwertyCorrection model,String typed,Match base,float[] bias,
                  java.util.function.BooleanSupplier cancelled,RomanRank.Evidence evidence) {
        return augment(model,typed,base,bias,cancelled,evidence,null);
    }
    Match augment(QwertyCorrection model,String typed,Match base,float[] bias,
                  java.util.function.BooleanSupplier cancelled,RomanRank.Evidence evidence,RomanRank.Evidence owner) {
        if (network==null || typed==null || typed.length()<3 || typed.length()>28 ||
                base!=null && (base.confident || base.alternative!=null) || model.knownReading(typed)) return base;
        boolean digit=KeyErrors.hasNumber(typed);
        String normalized=digit ? null : RomajiDetector.normalizedReading(typed);
        if (!digit && normalized==null) return base;
        String keys=digit ? KeyErrors.mixedKeys(typed,true,false) :
                RomajiDetector.lettersForReading(normalized,false);
        if (keys==null || keys.length()<5 || keys.length()>RomanNet.LIMIT || model.englishWord(keys)) return base;
        if (digit && base!=null) return base;
        if ("はもがにをでとへねよのやかな".indexOf(typed.charAt(typed.length()-1))>=0 &&
                model.knownReading(typed.substring(0,typed.length()-1))) return base;
        int kana=0;
        for (int i=0;i<typed.length();i++) if (typed.charAt(i)>='ぁ' && typed.charAt(i)<='ゖ') kana++;
        if (kana==0 || digit && kana<2) return base;
        boolean kanaOnly=kana==typed.length();
        if (kanaOnly && keys.length()<6) return base;
        float[] logits=network.scores(keys,cancelled);
        if (logits==null) return base;
        if (evidence!=null && !network.lite && keys.length()<=22) {
            // Letter-only ranks use zero-based alphabet indices. Numeric
            // evidence has its own alignment and shares this one forward pass.
            if (digit) evidence.numberKeys=keys;
            else evidence.keys=keys;
            evidence.kana=kana;
            evidence.logits=bias==null ? logits : logits.clone();
        }
        if(owner!=null && keys.equals(owner.keys))owner.teacher=bias==null ? logits : logits.clone();
        RomanNet.Guess[] free=network.decode(keys,null,logits);
        Match normal=offer(model,typed,keys,base,kana,digit,free);
        // Apply previously accepted substitutions to the extra search before
        // considering more speculative dictionary alternatives. Preserve the first
        // two ordinary choices if there is no slot left.
        if (bias!=null && (normal==null || normal.alternative==null)) {
            outer: for(int i=0;i<keys.length();i++) {
                int symbol=RomanNet.ALPHABET.indexOf(keys.charAt(i))*26;
                for(int k=symbol;k<symbol+26;k++) if (bias[k]>0) {
                    normal=offer(model,typed,keys,normal,kana,digit,network.decode(keys,bias,logits));
                    break outer;
                }
            }
        }
        if (index!=null && (normal==null || normal.alternative==null) && free.length>0 &&
                keys.length()>=6 && kana>=2) {
            RomanNet.Guess[] guided=network.decode(keys,null,logits,index);
            normal=guidedOffer(model,typed,keys,normal,kanaOnly,digit,free[0].gain,guided);
        }
        return normal;
    }

    // A fully checked alternative spelling is auxiliary evidence only.
    // Reuse the small model and both numeric rankers. No second large pass.
    Match alternate(QwertyCorrection model,String typed,String keys,int kana,Match base,
                    java.util.function.BooleanSupplier cancelled,RomanRank.Evidence e) {
        if (network==null || network.lite || index==null) return base;
        e.kana=kana;
        e.keys=keys;
        e.logits=network.scores(keys,cancelled);
        if (e.logits==null) return base;
        Match ranked=e.offer(model,typed,base,cancelled);
        return e.offer(model,typed,ranked,cancelled,true);
    }

    private Match guidedOffer(QwertyCorrection model,String typed,String keys,Match base,
                              boolean kanaOnly,boolean digit,float best,RomanNet.Guess[] guesses) {
        KeyErrors.Picks picks=new KeyErrors.Picks();
        for (RomanNet.Guess g:guesses) {
            if (g.gain<best-(kanaOnly ? 6.5f : 9f) || g.edits==0 || g.keys.length()<5 ||
                    g.keys.equals(keys) || g.keys.startsWith(keys) || g.edits>(keys.length()<8 ? 2 : 3)) continue;
            if (kanaOnly && (g.gain<(g.edits==1 ? -4.75f : -1.5f))) continue;
            if (!digit && g.gain< -6f) continue;
            RomajiDetector.RomajiAnalysis converted=roman.analyzeWord(g.keys);
            String word=converted.kana;
            if (!converted.isValid || !converted.partial.isEmpty() || word.equals(typed) ||
                    word.length()<4 || !model.knownReading(word) || base!=null && word.equals(base.value)) continue;
            picks.add(word,Math.max(0,Math.round(5*(best-g.gain)))+g.edits);
        }
        if (picks.first==null) return base;
        return base==null ? picks.offer() : new Match(base.value,picks.first,false);
    }

    private Match offer(QwertyCorrection model,String typed,String keys,Match base,
                        int kana,boolean digit,RomanNet.Guess[] guesses) {
        boolean kanaOnly=kana==typed.length();
        KeyErrors.Picks offered=new KeyErrors.Picks();
        float best=guesses.length==0 ? 0 : guesses[0].gain;
        for (RomanNet.Guess g:guesses) {
            if (g.gain<best-(kanaOnly?5.5f:7f) || g.edits==0 || g.keys.length()<4 || g.keys.equals(keys)) continue;
            if (g.keys.startsWith(keys) && !digit) continue; // do not complete an unfinished syllable
            RomajiDetector.RomajiAnalysis analysis=roman.analyzeWord(g.keys);
            String word=analysis.kana;
            if (!analysis.isValid || !analysis.partial.isEmpty() || word.equals(typed) ||
                    word.length()<3 || base!=null && word.equals(base.value)) continue;
            boolean known=model.knownReading(word);
            if (digit && !known) continue;
            if (kanaOnly && (!known || g.gain<(g.edits==1 ? -3.5f : -.5f))) continue;
            // Only propose a novel reading if the original contains an unresolved key
            // and the model strongly prefers this path to leaving that key in place.
            if (!known && (base!=null || kana<2 || g.gain<5.5f || g.gain<best-.05f ||
                    g.edits>2 || guesses.length>1 && guesses[1].gain>best-.85f)) continue;
            if (known && !digit && g.gain< -5f) continue;
            int score=Math.round(5*(best-g.gain)) + (known ? 0 : 24) + g.edits;
            offered.add(word,score);
        }
        if (offered.first==null) return base;
        return base==null ? offered.offer() : new Match(base.value,offered.first,false);
    }
}
