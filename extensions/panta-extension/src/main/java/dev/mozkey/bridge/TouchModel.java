// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.Locale;
import static dev.mozkey.bridge.QwertyCorrection.*;

/** Only the in-progress reading and edge hints from this IME participate. */
final class TouchModel {
    private final RomajiDetector romaji=new RomajiDetector();

    Match apply(QwertyCorrection model,Language lang,String typed,Match base,
                TouchEvidence touch,boolean extended) {
        if (touch==null || touch.count==0 || typed==null || typed.length()<3 ||
                typed.length()>28 || touch.length<4 || lang==null) return base;
        boolean ja=lang==Language.JAPANESE, numeric=KeyErrors.hasNumber(typed);
        boolean title=!ja && typed.charAt(0)>='A' && typed.charAt(0)<='Z';
        String keys,alt=null;
        if (ja) {
            if (model.knownReading(typed)) return base;
            String text=numeric ? typed : RomajiDetector.normalizedReading(typed);
            if (text==null || model.knownReading(text)) return base;
            keys=numeric ? KeyErrors.mixedKeys(text,true,false) : RomajiDetector.lettersForReading(text,false);
            alt=numeric ? KeyErrors.mixedKeys(text,true,true) : RomajiDetector.lettersForReading(text,true);
            if (keys!=null && model.englishWord(keys) || alt!=null && model.englishWord(alt)) return base;
        } else {
            keys=numeric ? KeyErrors.mixedKeys(typed,false,false) : title ? typed.toLowerCase(Locale.ROOT) : typed;
            if (keys==null || model.englishWord(keys)) return base;
            for(int i=title ? 1 : 0;i<typed.length();i++) {
                char c=KeyErrors.narrow(typed.charAt(i));
                if (!(c>='a' && c<='z' || KeyErrors.digit(c))) return base;
            }
        }
        if (!touch.matches(keys)) {
            if (!touch.matches(alt)) return base;
            keys=alt;
        }
        KeyErrors.Picks picks=new KeyErrors.Picks();
        for (int mask=1;mask<1<<touch.count;mask++) {
            int edits=Integer.bitCount(mask);
            if (edits>1 && keys.length()<(ja ? 6 : 4) || edits==3 && keys.length()<9) continue;
            String candidate=touch.change(keys,mask);
            if (KeyErrors.hasNumber(candidate)) continue;
            if (!ja) {
                if (model.englishWord(candidate)) {
                    String s=title ? Character.toUpperCase(candidate.charAt(0))+candidate.substring(1) : candidate;
                    picks.add(s,edits*3+model.englishPenalty(candidate));
                } else if (edits==1 && !numeric) model.englishGap(candidate,title,picks,11);
                continue;
            }
            consider(model,typed,candidate,picks,3*edits);
            if (edits==1 && candidate.length()>=5 && candidate.length()<24) {
                if (extended && candidate.length()>=6) gap(model,typed,candidate,picks);
            }
        }
        Match hint=picks.offer();
        if (hint==null || hint.value.equals(typed)) return base;
        if (base==null) return hint;
        if (hint.value.equals(base.value)) {
            if (base.confident || base.alternative!=null || hint.alternative==null) return base;
            return hint;
        }
        // A different interpretation of the gesture never creates an automatic
        // edit. Keep the ordinary first choice available even on a near miss.
        if (picks.best>=10) return base.alternative!=null || base.confident ? base :
                new Match(base.value,hint.value,false);
        return new Match(hint.value,base.value,false);
    }

    // Alternate spellings can produce exactly the same displayed kana.
    // Reconstruct only a path of the right length and observed edge keys,
    // then require the actual composer to reproduce the entire open draft.
    String align(String typed,TouchEvidence touch,String a,String b) {
        if (touch==null || touch.count==0 || touch.incomplete() || touch.length<4 ||
                touch.length>22 || typed==null || typed.length()>22) return null;
        String text=RomajiDetector.normalizedReading(typed);
        if (text==null) return null;
        String best=touch.restored(a);
        if (best!=null && roundTrip(best,text)) return best;
        best=touch.restored(b);
        if (best!=null && !best.equals(touch.restored(a)) && roundTrip(best,text)) return best;
        Alternatives options=new Alternatives(text,touch);
        options.walk(0,0,0);
        return options.ambiguous || options.budget<0 ? null : options.best;
    }

    // Reconstruct an alternative only if a unique spelling has the actual
    // length and class bits and replays as this precise, still-open reading.
    String spelling(String text,TouchEvidence touch,String canonical) {
        if (!touch.hasLength() || touch.compatible(canonical)) return null;
        Alternatives choices=new Alternatives(text,touch,true);
        choices.walk(0,0,0);
        return choices.ambiguous || choices.budget<0 ? null : choices.best;
    }

    private boolean roundTrip(String keys,String text) {
        return roundTrip(keys,text,false);
    }
    private boolean roundTrip(String keys,String text,boolean finalN) {
        RomajiDetector.TokenizedInput read=romaji.tokenize(keys,false);
        int i=0;
        for (RomajiDetector.CompositionUnit u:read.units) {
            if (!text.startsWith(u.kana,i)) return false;
            i+=u.kana.length();
        }
        // The native composer may already have rendered a final single n
        // as kana. Only a unique, key-for-key match from the strict worker
        // may use it. Never relax the synchronous edge/tap path.
        if(finalN && i+1==text.length() && read.pending.equals("n") && text.charAt(i)=='ん'
                && !keys.endsWith("nn")) return true;
        return i+read.pending.length()==text.length() && text.startsWith(read.pending,i);
    }

    private final class Alternatives {
        final String text;
        final TouchEvidence touch;
        final boolean strict;
        final char[] path;
        int budget=240,checks=0;
        String best;
        boolean ambiguous;
        Alternatives(String text,TouchEvidence touch) { this(text,touch,false); }
        Alternatives(String text,TouchEvidence touch,boolean strict) {
            this.strict=strict;
            this.text=text;
            this.touch=touch;
            path=new char[touch.length];
        }
        boolean agrees(int i,char c) {
            return strict ? touch.compatible(i,c) : touch.agrees(i,c);
        }
        void append(int at,int n,String part,int repeated,int advance) {
            if (n+part.length()+repeated>path.length) return;
            if (repeated>0) {
                char c=part.charAt(0);
                if ("aiueon".indexOf(c)>=0) return;
                // A conventional "tch" and a doubled "cch" are both
                // parsed as a small tsu followed by the same syllable.
                if(strict && part.startsWith("ch") && agrees(n,'t')) {
                    path[n]='t';
                    append(at,n+1,part,0,advance);
                }
                for(int j=0;j<repeated;j++) {
                    if(!agrees(n,c))return;
                    path[n++]=c;
                }
            }
            for (int i=0;i<part.length();i++) {
                char c=part.charAt(i);
                if (!agrees(n,c)) return;
                path[n++]=c;
            }
            walk(at+advance,n,0);
        }
        void walk(int at,int n,int repeated) {
            if (ambiguous || --budget<0) return;
            if (at==text.length()) {
                if (n!=path.length || repeated>0) return;
                String keys=new String(path);
                if (keys.equals(best)) return;
                if (++checks>8) { ambiguous=true; return; }
                if (!roundTrip(keys,text,strict)) return;
                if (best==null) best=keys;
                else ambiguous=true;
                return;
            }
            if (n==path.length) return;
            char c=text.charAt(at);
            if (c>='a' && c<='z') {
                append(at,n,text.substring(at,at+1),repeated,1);
                return;
            }
            if (c=='ん') {
                append(at,n,"n",repeated,1);
                append(at,n,"nn",repeated,1);
            }
            if (c=='っ' && repeated<(strict?3:1)) walk(at+1,n,repeated+1);
            for(int advance=Math.min(text.length()-at,2);advance>0;advance--) {
                java.util.List<String> forms=RomajiDetector.spellingsForUnit(text.substring(at,at+advance));
                if (forms!=null) for(int i=0;i<forms.size();i++) append(at,n,forms.get(i),repeated,advance);
            }
        }
    }

    // After both networks have supplied their choices, use positional hints
    // only in empty slots. A late match can never become an automatic edit.
    Match finish(QwertyCorrection model,String typed,Match base,TouchEvidence touch,
                 java.util.function.BooleanSupplier cancelled) {
        if (touch==null || touch.count==0 || touch.incomplete() || touch.length<6 || touch.length>22 ||
                typed==null || typed.length()<3 || base!=null && (base.confident || base.alternative!=null) ||
                ReadingIndex.INSTANCE==null || model.compoundReading(typed) || model.modifierPhrase(typed))
            return base;
        boolean numeric=KeyErrors.hasNumber(typed);
        String text=numeric ? typed : RomajiDetector.normalizedReading(typed);
        if (text==null) return base;
        int kana=0;
        for (int i=0;i<text.length();i++) if (text.charAt(i)>='ぁ' && text.charAt(i)<='ゖ') kana++;
        if (kana<2 || kana==text.length() && touch.length<8) return base;
        String a=numeric ? KeyErrors.mixedKeys(text,true,false) : RomajiDetector.lettersForReading(text,false);
        String b=numeric ? KeyErrors.mixedKeys(text,true,true) : RomajiDetector.lettersForReading(text,true);
        if (a!=null && model.englishWord(a) || b!=null && model.englishWord(b)) return base;
        String keys=touch.matches(a) ? a : touch.matches(b) ? b : null;
        boolean restored=keys==null;
        if (restored && !numeric) keys=align(text,touch,a,b);
        if (keys==null || model.englishWord(keys)) return base;
        Mixed search=new Mixed(model,typed,keys,cancelled);
        if (restored) for(int mask=1;mask<1<<touch.count;mask++) {
            String changed=touch.change(keys,mask);
            int edits=Integer.bitCount(mask);
            if (edits==3 && keys.length()<9) continue;
            consider(model,typed,changed,search.picks,3*edits);
        }
        for (int edges=1;edges<=2;edges++) {
            if (edges>touch.count || edges==2 && keys.length()<7) break;
            for (int mask=1;mask<1<<touch.count;mask++) {
                if (Integer.bitCount(mask)!=edges || search.budget<=0) continue;
                String changed=touch.change(keys,mask);
                search.walk(changed,search.index.root,0,0,0,edges*3,edges==1 && keys.length()>=8);
            }
        }
        Match next=search.picks.offer();
        if (next==null || cancelled!=null && cancelled.getAsBoolean()) return base;
        if (base==null) return next;
        String second=base.value.equals(next.value) ? next.alternative : next.value;
        return second==null ? base : new Match(base.value,second,false);
    }

    // Bounded traversal. The observed edges are fixed at their positions.
    // Try one extra omission, transpose, duplicate, stray tap or neighbour.
    // On longer words a gap may accompany a transpose or a neighbour.
    private final class Mixed {
        final ReadingIndex index=ReadingIndex.INSTANCE;
        final QwertyCorrection model;
        final String typed,raw;
        final java.util.function.BooleanSupplier cancelled;
        final KeyErrors.Picks picks=new KeyErrors.Picks();
        final char[] path;
        int budget=4608;
        Mixed(QwertyCorrection model,String typed,String keys,
              java.util.function.BooleanSupplier cancelled) {
            this.model=model;
            this.typed=typed;
            this.raw=keys;
            this.cancelled=cancelled;
            path=new char[keys.length()+1];
        }

        void walk(String s,int node,int at,int len,int op,int cost,boolean pair) {
            if (node<0 || --budget<0) return;
            if ((budget&127)==0 && cancelled!=null && cancelled.getAsBoolean()) { budget=0; return; }
            if (at==s.length()) {
                if (op!=0 && index.complete(node) && len>=5)
                    consider(model,typed,new String(path,0,len),picks,cost);
                return;
            }
            char c=s.charAt(at);
            boolean digit=KeyErrors.digit(c);
            if (!digit) {
                path[len]=c;
                walk(s,index.next(node,c-'a'),at+1,len+1,op,cost,pair);
            }
            if (op!=0 && (!pair || op>=3)) return;
            if (op!=1 && !digit) {
                // Only an internal omission. Never complete an unfinished
                // final syllable simply because its continuation is known.
                for(int bits=index.outgoing(node);bits!=0 && budget>0;bits&=bits-1) {
                    int h=Integer.numberOfTrailingZeros(bits);
                    path[len]=(char)('a'+h);
                    walk(s,index.next(node,h),at,len+1,op+1,cost+10,pair);
                }
            }
            if (op==2 || raw.charAt(at)!=c) return;
            if (digit) {
                int n=KeyErrors.NUMBERS.indexOf(c);
                for(int j=Math.max(0,n-1);j<=Math.min(9,n+1);j++) {
                    char k=KeyErrors.TOP.charAt(j);
                    path[len]=k;
                    walk(s,index.next(node,k-'a'),at+1,len+1,3,cost+KeyErrors.verticalCost(c,k),false);
                }
                return;
            }
            if (op==0) {
                boolean repeated=at>0 && s.charAt(at-1)==c || at+1<s.length() && s.charAt(at+1)==c;
                walk(s,node,at+1,len,3,cost+(repeated ? 6 : 11),false);
            }
            if (at+1<s.length() && c!=s.charAt(at+1) && s.charAt(at+1)==raw.charAt(at+1) &&
                    !KeyErrors.digit(s.charAt(at+1))) {
                char next=s.charAt(at+1);
                int j=index.next(node,next-'a');
                if (j>=0) {
                    path[len]=next;
                    path[len+1]=c;
                    walk(s,index.next(j,c-'a'),at+2,len+2,op+2,cost+7,pair);
                }
            }
            String neighbors=NEIGHBORS[c-'a'];
            for (int j=0;j<neighbors.length();j++) {
                char v=neighbors.charAt(j);
                path[len]=v;
                walk(s,index.next(node,v-'a'),at+1,len+1,op+2,cost+8,pair);
            }
        }
    }

    private void consider(QwertyCorrection model,String original,String keys,
                          KeyErrors.Picks out,int score) {
        RomajiDetector.RomajiAnalysis a=romaji.analyzeWord(keys);
        if (!a.isValid || !a.partial.isEmpty() || a.kana.length()<3 || a.kana.equals(original)) return;
        if (model.knownReading(a.kana))
            out.add(a.kana,score+model.japanesePenalty(a.kana));
    }

    // The high-frequency list is small. Before automatic replacement, ask
    // whether the entire public reading index has a plausible competing word.
    // One missed letter can look like a completely valid stretch of kana.
    Match checkCompeting(QwertyCorrection model,String typed,Match base,boolean resolved) {
        String text=RomajiDetector.normalizedReading(typed);
        if (text==null || typed.length()<4 || typed.length()>22) return base;
        String keys=RomajiDetector.lettersForReading(text,false);
        String target=RomajiDetector.lettersForReading(base.value,false);
        if (keys==null || target==null || keys.length()<5 || keys.length()>22 ||
                model.englishWord(keys)) return base;
        int i=0;
        while (i<keys.length() && i<target.length() && keys.charAt(i)==target.charAt(i)) i++;
        KeyErrors.Picks found=new KeyErrors.Picks();
        gap(model,typed,keys,found);
        String compact=RomajiDetector.lettersForReading(text,true);
        if(compact!=null && !keys.equals(compact) && compact.length()>=5)
            gap(model,typed,compact,found);
        if(keys.length()>target.length() && found.first==null) near(model,typed,keys,found);
        // Do not let a single unresolved key at the end of a genuine prefix
        // replace the rest of the input. It may simply be the next syllable.
        char last=text.charAt(text.length()-1);
        boolean open=!resolved && last>='a' && last<='z' &&
                (prefix(keys) || compact!=null && !keys.equals(compact) && prefix(compact));
        String other=base.value.equals(found.first) ? found.second : found.first;
        if(other!=null && !other.equals(base.alternative)) {
            return new Match(base.value,base.alternative==null ? other : base.alternative,
                    base.alternative==null ? null : other,false);
        }
        if(open)return new Match(base.value,base.alternative,false);
        if(resolved || keys.length()<=target.length() || i>0 && keys.length()==target.length()+1 &&
                keys.charAt(i)==keys.charAt(i-1) && keys.regionMatches(i+1,target,i,target.length()-i))return base;
        if (found.first==null && i<target.length() && keys.length()==target.length()+1 &&
                keys.regionMatches(i+1,target,i,target.length()-i) && ReadingIndex.INSTANCE!=null) {
            // Deleting a stray consonant looks cheap, but that tap can
            // represent a nearby consonant with its missing vowel.
            int node=ReadingIndex.INSTANCE.root;
            for(int at=0;at<i && node>=0;at++)
                node=ReadingIndex.INSTANCE.next(node,keys.charAt(at)-'a');
            String near=NEIGHBORS[keys.charAt(i)-'a'];
            for(int j=0;node>=0 && j<near.length();j++) {
                char c=near.charAt(j);
                int next=ReadingIndex.INSTANCE.next(node,c-'a');
                for(int k=0;next>=0 && k<5;k++) {
                    char vowel="aiueo".charAt(k);
                    int end=ReadingIndex.INSTANCE.next(next,vowel-'a');
                    for(int at=i+1;end>=0 && at<keys.length();at++)
                        end=ReadingIndex.INSTANCE.next(end,keys.charAt(at)-'a');
                    if (end>=0 && ReadingIndex.INSTANCE.complete(end))
                        consider(model,typed,keys.substring(0,i)+c+vowel+keys.substring(i+1),found,12);
                }
            }
        }
        if (found.first==null && keys.length()==target.length()+1 && ReadingIndex.INSTANCE!=null)
            swapped(model,typed,keys,found);
        if (found.first==null || found.first.equals(base.value)) return base;
        return new Match(base.value,found.first,false);
    }

    private void near(QwertyCorrection model,String original,String s,KeyErrors.Picks found) {
        ReadingIndex index=ReadingIndex.INSTANCE;
        if(index==null)return;
        int node=index.root;
        for(int i=0;i<s.length() && node>=0;i++) {
            char c=s.charAt(i);
            String options=NEIGHBORS[c-'a'];
            for(int j=0;j<options.length();j++){
                char y=options.charAt(j);
                int p=index.next(node,y-'a');
                for(int k=i+1;p>=0 && k<s.length();k++)p=index.next(p,s.charAt(k)-'a');
                if(p>=0 && index.complete(p))
                    consider(model,original,s.substring(0,i)+y+s.substring(i+1),found,8);
            }
            if(i>0 && s.charAt(i-1)==c) {
                int p=node;
                for(int k=i+1;p>=0 && k<s.length();k++)p=index.next(p,s.charAt(k)-'a');
                if(p>=0 && index.complete(p))
                    consider(model,original,s.substring(0,i)+s.substring(i+1),found,7);
            }
            node=index.next(node,c-'a');
        }
    }

    private static boolean prefix(String keys) {
        ReadingIndex index=ReadingIndex.INSTANCE;
        if(index==null)return false;
        int node=index.root;
        for(int j=0;node>=0 && j<keys.length();j++)node=index.next(node,keys.charAt(j)-'a');
        return node>=0 && index.outgoing(node)!=0;
    }

    // Dropping an unresolved consonant can turn a legitimate transposition
    // into a different word. Keep the longer word if one reversed pair and
    // at most one other neighbouring key restore a complete reading.
    private void swapped(QwertyCorrection model,String original,String keys,KeyErrors.Picks out) {
        ReadingIndex index=ReadingIndex.INSTANCE;
        char[] chars=keys.toCharArray();
        for(int i=0;i+1<chars.length;i++) {
            char a=chars[i],b=chars[i+1];
            if(a==b)continue;
            chars[i]=b;
            chars[i+1]=a;
            int state=index.root;
            for(int j=0;j<chars.length && state>=0;j++) {
                char x=chars[j];
                if(j!=i && j!=i+1) {
                    String near=NEIGHBORS[x-'a'];
                    for(int k=0;k<near.length();k++) {
                        char v=near.charAt(k);
                        int node=index.next(state,v-'a');
                        for(int t=j+1;node>=0&&t<chars.length;t++)node=index.next(node,chars[t]-'a');
                        if(node>=0 && index.complete(node)) {
                            chars[j]=v;
                            consider(model,original,new String(chars),out,15);
                            chars[j]=x;
                        }
                    }
                }
                state=index.next(state,x-'a');
            }
            if(state>=0 && index.complete(state))
                consider(model,original,new String(chars),out,7);
            chars[i]=a;
            chars[i+1]=b;
        }
    }

    // A missing key plus a wrong neighbour. Traverse only surviving dictionary
    // prefixes and never insert a last letter into an unfinished syllable.
    private void gap(QwertyCorrection model,String original,String s,KeyErrors.Picks out) {
        ReadingIndex index=ReadingIndex.INSTANCE;
        if (index==null) return;
        int node=index.root;
        for(int i=0;i<s.length() && node>=0;i++) {
            for(int c=0;c<26;c++) {
                int p=index.next(node,c);
                for(int j=i;p>=0 && j<s.length();j++) p=index.next(p,s.charAt(j)-'a');
                if(p>=0 && index.complete(p))
                    consider(model,original,s.substring(0,i)+(char)('a'+c)+s.substring(i),out,11);
            }
            node=index.next(node,s.charAt(i)-'a');
        }
    }
}
