// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.PackedWordSet;
import dev.mozkey.bridge.QwertyCorrection.Match;

/** Bounded second pass for English. Reuses the packed spelling dictionary.
 * Nothing here can select a correction or change the editor.
 */
final class EnglishSlips {
    private static final int NEAR=1, SWAP=2, MISSING=3, EXTRA=4;
    private final QwertyCorrection model;
    private final PackedWordSet words;
    private final StringBuilder buffer;
    private final KeyErrors.Picks picks=new KeyErrors.Picks();
    private final boolean title;
    private final Match base;
    private int budget=3200;

    // For very short fragments use only a small set of common words.
    // These additions never enter the automatic-correction vocabulary.
    private static final String[] SHORT=("able act also area away bank bed begin best book boy build buy care carry " +
            "check child city class close cold come copy costs cover dance data date day days deal dear done " +
            "door draw dream drink drive each early earth easy eat end enjoy enter error ever every eyes face fact fall far fast feel find food " +
            "form four free full game give glad goal green group grow guess hand hard help high hold hope house idea " +
            "into join jump keep kind last learn leave left lend less life line list live long look lost love " +
            "main make many matter mean media meet might mind miss money move music name near never nice note often once open other " +
            "over page paper part pass past pay place plan play point power read real reply rest road room save say " +
            "seat seem sell share short show side since sleep small sound start stay stop story study such sure take " +
            "talk teach team tell tend thing three times title town true turn under until use used visit walk watch " +
            "water well went were white whole wish word words write year young").split(" ");

    static Match fill(QwertyCorrection model,PackedWordSet words,PackedWordSet listed,
                      java.util.Set<String> common,String raw,Match base) {
        if (raw==null || raw.length()<4 || raw.length()>18 ||
                base!=null && (base.confident || base.alternative!=null)) return base;
        boolean title=raw.charAt(0)>='A' && raw.charAt(0)<='Z';
        for(int i=title ? 1 : 0;i<raw.length();i++) {
            char c=raw.charAt(i);
            if (c<'a' || c>'z') return base;
        }
        String text=title ? raw.toLowerCase(java.util.Locale.ROOT) : raw;
        if (model.englishWord(text) || words.hasPrefix(text) || listed.hasPrefix(text)) return base;
        if (text.length()<6) {
            KeyErrors.Picks shortList=new KeyErrors.Picks();
            int[][] work=new int[3][8];
            for(String word:common) small(text,word,title,shortList,work);
            for(String word:SHORT) small(text,word,title,shortList,work);
            if (shortList.best<15 || shortList.first==null || shortList.best==shortList.next) return base;
            if (base==null) return new Match(shortList.first,false);
            return shortList.first.equals(base.value) ? base : new Match(base.value,shortList.first,false);
        }
        // Initials before a word and concatenated dictionary words are
        // common in brand names and technical writing.
        int n=text.length();
        if (text.charAt(0)!=text.charAt(1) && words.contains(text,1,n)) return base;
        for (int pos=3;pos<=n-3;pos++)
            if (words.contains(text,0,pos) && words.contains(text,pos,n)) return base;
        EnglishSlips q=new EnglishSlips(model,words,text,title,base);
        q.run();
        if (q.picks.first==null) return base;
        return base==null ? q.picks.offer() : new Match(base.value,q.picks.first,false);
    }

    private static void small(String text,String word,boolean title,KeyErrors.Picks picks,int[][] work) {
        if (word.length()<text.length() || word.length()>text.length()+1 || word.startsWith(text)) return;
        int cost=KeyErrors.gaps(text,word,QwertyCorrection.NEIGHBORS,18,work);
        if (cost>18) return;
        picks.add(title ? Character.toUpperCase(word.charAt(0))+word.substring(1) : word,cost);
    }

    private EnglishSlips(QwertyCorrection model,PackedWordSet words,String keys,boolean title,Match base) {
        this.model=model;
        this.words=words;
        this.buffer=new StringBuilder(keys);
        this.title=title;
        this.base=base;
    }

    private void accept(int cost) {
        if (--budget<0 || !words.contains(buffer)) return;
        String w=buffer.toString();
        int rank=model.englishPenalty(w);
        if (title) w=Character.toUpperCase(w.charAt(0))+w.substring(1);
        if (base==null || !base.value.equals(w)) picks.add(w,cost+rank*2);
    }

    private void run() {
        int n=buffer.length();
        // Removing one accidental tap is cheapest next to a duplicate.
        for (int i=0;i<n;i++) {
            char c=buffer.charAt(i);
            buffer.deleteCharAt(i);
            accept(i>0 && buffer.charAt(i-1)==c ? 6 : 10);
            buffer.insert(i,c);
        }
        if (picks.best<=12) return;
        for (int i=0;i<n && budget>0;i++) {
            if (i>0 && !words.hasPrefix(buffer,0,i)) break;
            char c=buffer.charAt(i);
            String near=QwertyCorrection.NEIGHBORS[c-'a'];
            for(int j=0;j<near.length() && budget>0;j++) {
                buffer.setCharAt(i,near.charAt(j));
                second(i+1,NEAR);
                // Missing final letter plus a slip earlier in an otherwise
                // valid word. Never finish an intact prefix.
                if (budget>0 && words.hasPrefix(buffer)) {
                    buffer.append('a');
                    for(char gap='a';gap<='z' && budget>0;gap++) {
                        buffer.setCharAt(n,gap);
                        accept(19);
                    }
                    buffer.setLength(n);
                }
            }
            buffer.setCharAt(i,c);
            if (i+1<n && buffer.charAt(i+1)!=c) {
                char y=buffer.charAt(i+1);
                buffer.setCharAt(i,y);
                buffer.setCharAt(i+1,c);
                // One of the transposed keys may itself be a neighbour.
                substitute(i,15);
                substitute(i+1,15);
                second(i+2,SWAP);
                buffer.setCharAt(i,c);
                buffer.setCharAt(i+1,y);
            }
            buffer.insert(i,'a');
            for (char gap='a';gap<='z' && budget>0;gap++) {
                buffer.setCharAt(i,gap);
                second(i+1,MISSING);
            }
            buffer.deleteCharAt(i);
            if (n>=8 && i>0 && c==buffer.charAt(i-1)) {
                buffer.deleteCharAt(i);
                second(i,EXTRA);
                buffer.insert(i,c);
            }
        }
    }

    private void substitute(int i,int cost) {
        char x=buffer.charAt(i);
        String near=QwertyCorrection.NEIGHBORS[x-'a'];
        for(int k=0;k<near.length() && budget>0;k++) {
            buffer.setCharAt(i,near.charAt(k));
            accept(cost);
        }
        buffer.setCharAt(i,x);
    }

    private void second(int from,int first) {
        for(int i=from;i<buffer.length() && budget>0;i++) {
            if (--budget<0 || !words.hasPrefix(buffer,0,i)) return;
            char x=buffer.charAt(i);
            substitute(i,first==NEAR ? 16 : first==MISSING ? 18 : 15);
            if (first!=NEAR) continue;
            if(i+1<buffer.length() && x!=buffer.charAt(i+1)) {
                char y=buffer.charAt(i+1);
                buffer.setCharAt(i,y);
                buffer.setCharAt(i+1,x);
                accept(15);
                buffer.setCharAt(i,x);
                buffer.setCharAt(i+1,y);
            }
            buffer.insert(i,'a');
            for(char c='a';c<='z' && budget>0;c++) {
                buffer.setCharAt(i,c);
                accept(18);
            }
            buffer.deleteCharAt(i);
            if (i>0 && x==buffer.charAt(i-1)) {
                buffer.deleteCharAt(i);
                accept(15);
                buffer.insert(i,x);
            }
        }
    }
}
