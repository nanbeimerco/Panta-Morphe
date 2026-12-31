// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.DictionaryLoader;
import dev.mozkey.bridge.meltype.PackedWordSet;
import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Physical QWERTY slips in the open composition. No editor access or learning. */
final class QwertyCorrection {
    enum Language { JAPANESE, ENGLISH }
    static final String OFF = "off", SUGGEST = "suggest", AUTO = "auto";
    static final class Match {
        final String value, alternative;
        // One extra manual choice. Never displace a visible suggestion.
        final String reserve;
        // Fourth manual option for short swipes and verified gaps in a tapped spelling.
        final String extra;
        final boolean confident;
        Match(String value, boolean confident) {
            this(value, null, confident);
        }
        Match(String value, String alternative, boolean confident) {
            this(value,alternative,null,confident);
        }
        Match(String value,String alternative,String reserve,boolean confident) {
            this(value,alternative,reserve,null,confident);
        }
        Match(String value,String alternative,String reserve,String extra,boolean confident) {
            this.extra=extra;
            this.value = value;
            this.alternative = alternative;
            this.reserve=reserve;
            this.confident = confident;
        }

        static Match append(String raw,Match current,String word) {
            if(word==null)return current;
            if(word.equals(raw))return current!=null && current.confident ?
                    new Match(current.value,current.alternative,current.reserve,false):current;
            if(current==null)return new Match(word,false);
            if(word.equals(current.value) || word.equals(current.alternative) ||
                    word.equals(current.reserve))return current;
            if(current.alternative==null)return new Match(current.value,word,false);
            if(!raw.isEmpty() && current.reserve==null)
                return new Match(current.value,current.alternative,word,false);
            return current;
        }
    }

    // A small prior for unambiguous everyday corrections. Other dictionary hits are tap-only.
    private static final Set<String> EVERYDAY = words(
        "the and that this with from what when where which would could should have will about " +
        "there their they your some just like want today tomorrow yesterday because please thanks " +
        "thank hello world good great morning evening night sorry message email tomorrow really " +
        "right how work working busy back home time call meeting next week weekend later soon " +
        "people friend again here going very more much need wait ready still happy first " +
        "think know already something always after before between better enough quick brown " +
        "keyboard typing type test example input text phone computer language english japanese " +
        "correct correction autocorrect spelling password problem issue answer question receive " +
        "information important available beautiful definitely different through together " +
        "address update schedule support project application system settings download install " +
        "send sent welcome everyone school office station train dinner lunch coffee");
    private static final Set<String> KANA = words(
        "ありがとう ありがとうございます ありがとうございました おはよう おはようございます " +
        "こんにちは こんばんは すみません おやすみ おやすみなさい おねがい おねがいします " +
        "よろしく よろしくおねがいします おつかれさま おつかれさまです だいじょうぶ " +
        "わかりました しつれいします りょうかい りょうかいです きょう あした あさって " +
        "にほんご にゅうりょく かくにん れんらく おめでとう できます できる したい " +
        "できること できました ございます たのしい はじめまして いってきます またあした " +
        "かえります おくります かいぎ じかん ほんとうに いつも すごい きのう");
    static final String[] NEIGHBORS = neighbors();
    private final PackedWordSet english, listed, readings, otherReadings;
    private final Set<String> phrases = new HashSet<>(KANA);
    private final RomajiDetector converter = new RomajiDetector();
    private final Map<Integer, List<Spelling>> byPrefix = new HashMap<>();
    private final Set<String> dictionaryPhrases = new HashSet<>();
    final JapanesePrediction prediction;
    private final NeuralCorrection neural,secondary;
    private final boolean emptyOnly;
    private final TouchModel touchModel=new TouchModel();

    int japanesePenalty(String word) {
        return KANA.contains(word) ? 0 : phrases.contains(word) ? 1 :
                readings.contains(word) ? 2 : 3;
    }
    int englishPenalty(String word) { return EVERYDAY.contains(word) ? 0 : listed.contains(word) ? 1 : 3; }

    // Even a plausible short transposition can be a two-finger slip for a
    // different common word. In that case offer the choices without replacing.
    private static boolean competingShortWord(String s,String best) {
        if (s.length()!=4) return false;
        for (String word:EVERYDAY) {
            if (word.length()!=4 || word.equals(best)) continue;
            int cost=0;
            for(int j=0;j<4;j++) {
                char a=s.charAt(j),b=word.charAt(j);
                if (a!=b) cost+=NEIGHBORS[a-'a'].indexOf(b)>=0 ? 1 : 8;
            }
            if (cost==2) return true;
        }
        return false;
    }

    // Bounded English fallback when a key was omitted. Keep prefixes, proper
    // nouns, mixed case, identifiers and legitimate short words unchanged.
    void englishGap(String keys,boolean title,KeyErrors.Picks picks,int cost) {
        if (keys.length()<5 || keys.length()>=20 || englishWord(keys) ||
                english.hasPrefix(keys) || listed.hasPrefix(keys)) return;
        StringBuilder b=new StringBuilder(keys);
        for(int i=0;i<keys.length();i++) {
            b.insert(i,'a');
            for(char c='a';c<='z';c++) {
                b.setCharAt(i,c);
                if (!english.contains(b) && !listed.contains(b)) continue;
                String w=b.toString();
                if (title) w=Character.toUpperCase(w.charAt(0))+w.substring(1);
                picks.add(w,cost+englishPenalty(b.toString()));
            }
            b.deleteCharAt(i);
        }
    }
    private static final class Lite {
        static final NeuralCorrection NETWORK=new NeuralCorrection(RomanModels.Ultra.NETWORK);
    }

    private static final class Standard {
        static final NeuralCorrection NETWORK=new NeuralCorrection(RomanModels.Standard.NETWORK);
    }

    QwertyCorrection(DictionaryLoader data) {
        this(data,Standard.NETWORK);
    }

    QwertyCorrection(DictionaryLoader data,RomanNet net) {
        this(data,new NeuralCorrection(net));
    }

    static QwertyCorrection configured(DictionaryLoader data,boolean useNet,boolean lite) {
        // Warm the selected PQR2 model and its shared spelling index on the loader.
        // Keep the standard slot independent so a settings change needs no restart.
        NeuralCorrection loaded=useNet ? (lite ? Lite.NETWORK : Standard.NETWORK) : null;
        return new QwertyCorrection(data,lite ? null : loaded);
    }

    private QwertyCorrection(DictionaryLoader data,NeuralCorrection preferred) {
        this(data,preferred,null,false);
    }

    QwertyCorrection(DictionaryLoader data,RomanNet primary,RomanNet backstop,boolean emptyOnly) {
        this(data,new NeuralCorrection(primary),backstop==null ? null : new NeuralCorrection(backstop),emptyOnly);
    }

    private QwertyCorrection(DictionaryLoader data,NeuralCorrection preferred,
                              NeuralCorrection secondary,boolean emptyOnly) {
        neural=preferred;
        this.secondary=secondary;
        this.emptyOnly=emptyOnly;
        english = PackedWordSet.fromLines(data.read("english-words.txt"));
        listed = PackedWordSet.fromWords(DictionaryLoader.parseWords(data.read("english.txt") +
            "\n" + data.read("english-readable.txt") + "\n" + data.read("propernouns.txt") +
            "\n" + data.read("countries.txt")));
        readings = PackedWordSet.fromLines(data.read("readings.txt") + "\n" +
            data.read("readings-extra.txt") + "\n" + data.read("phrases.txt"), true);
        otherReadings = PackedWordSet.fromLines(data.read("readings-rare.txt") + "\n" +
            data.read("names.txt") + "\n" + data.read("katakana.txt"), true);
        for (String word : DictionaryLoader.parseWords(data.read("japanese.txt"))) {
            String s = toKana(word);
            if (allKana(s)) dictionaryPhrases.add(s);
        }
        phrases.addAll(dictionaryPhrases);
        prediction = new JapanesePrediction(phrases, KANA, data, NEIGHBORS);
        for (String word : dictionaryPhrases) {
            String standard = RomajiDetector.lettersForReading(word, false);
            String compact = RomajiDetector.lettersForReading(word, true);
            addSpelling(word, standard);
            if (compact != null && !compact.equals(standard)) addSpelling(word, compact);
        }
    }

    private String toKana(String keys) {
        // Word parsing distinguishes kon-nichi from a deliberately separated nn + i.
        RomajiDetector.RomajiAnalysis word = converter.analyzeWord(keys);
        if (word.isValid && word.partial.isEmpty()) return word.kana;
        return converter.convertLenient(keys, true);
    }

    private static Set<String> words(String text) {
        return new HashSet<>(Arrays.asList(text.split(" ")));
    }

    // Row offsets in standard key widths. Avoid the long diagonal on staggered rows.
    private static String[] neighbors() {
        String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        double[] offsets = {0, .25, .75};
        String[] out = new String[26];
        for (int r = 0; r < rows.length; r++) {
            for (int i = 0; i < rows[r].length(); i++) {
                StringBuilder near = new StringBuilder();
                for (int s = 0; s < rows.length; s++) {
                    if (Math.abs(s - r) > 1) continue;
                    for (int j = 0; j < rows[s].length(); j++) {
                        if (r == s ? Math.abs(i - j) == 1 :
                            Math.abs(i + offsets[r] - j - offsets[s]) <= .76) {
                            near.append(rows[s].charAt(j));
                        }
                    }
                }
                out[rows[r].charAt(i) - 'a'] = near.toString();
            }
        }
        return out;
    }

    private static boolean allKana(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 'ぁ' || c > 'ゖ') return false;
        }
        return !s.isEmpty();
    }

    boolean englishWord(String word) {
        return english.contains(word) || listed.contains(word) || EVERYDAY.contains(word);
    }
    static Set<String> everyday(boolean ja){return ja ? KANA : EVERYDAY;}

    boolean knownReading(String reading) {
        return phrases.contains(reading) || readings.contains(reading) || otherReadings.contains(reading);
    }

    private static final String[] PARTICLES=("なら から まで だけ こそ より でも かも への では には へも にも "+
            "だよ だね だな です ですか だから じゃない ですけど だった だったよ でした ですね だろう にしよう でしたか").split(" ");
    private static final String[] ENDINGS=("ます ました ません ましょう ましょうか ませんか ませんでした ますね ますよ "+
            "ますか ましたか ましたね ましたよ たい たいよ たくない たいです たいんだけど たかった ながら そう そうです").split(" ");

    // Recover the dictionary form of a productive Japanese inflection. This
    // protects an ordinary stem + ending even when the whole word is absent.
    private boolean verbStem(String stem) {
        if (stem.isEmpty()) return false;
        if (knownReading(stem) || knownReading(stem+"る")) return true;
        int n=stem.length()-1;
        int t="いきぎしちにびみり".indexOf(stem.charAt(n));
        if (t<0) return false;
        String root=stem.substring(0,n);
        return knownReading(root+"うくぐすつぬぶむる".charAt(t)) ||
                t==3 && (root.isEmpty() || knownReading(root) || knownReading(root+"する"));
    }

    // Honorific + known word, already converted as a single kanji segment.
    // The same phonetic prefix by itself is insufficient evidence.
    boolean convertedHonorific(String display,String reading,List<String[]> pieces) {
        if(pieces==null || pieces.size()!=1 || reading==null || reading.length()<3 ||
                reading.length()>16 || display==null || display.length()<2 ||
                "おご".indexOf(reading.charAt(0))<0 || display.charAt(0)!=reading.charAt(0) ||
                !allKana(reading))return false;
        String[] only=pieces.get(0);
        if(only==null || only.length<2 || !display.equals(only[0]) || !reading.equals(only[1]))return false;
        char c=display.charAt(1);
        return c>='一' && c<='鿿' && knownReading(reading.substring(1));
    }

    boolean protectedForm(String s) {
        if (s==null || s.length()<3 || s.length()>64) return false;
        if (KeyErrors.hasNumber(s)) {
            int end=s.length()-1;
            if (KeyErrors.countExpression(s)) return true;
            int column=KeyErrors.NUMBERS.indexOf(KeyErrors.narrow(s.charAt(end)));
            if (column<0 || !knownReading(s.substring(0,end))) return false;
            String keys=RomajiDetector.lettersForReading(s.substring(0,end),false);
            if (keys!=null) {
                RomajiDetector.RomajiAnalysis exact=converter.analyzeWord(keys+KeyErrors.TOP.charAt(column));
                if (exact.isValid && exact.partial.isEmpty() && phrases.contains(exact.kana)) return false;
            }
            return true;
        }
        if (!allKana(s)) return false;
        for (String ending:ENDINGS) if (s.endsWith(ending) && s.length()>ending.length() &&
                verbStem(s.substring(0,s.length()-ending.length()))) return true;
        for (String ending:PARTICLES) if (s.length()>=ending.length()+2 && s.endsWith(ending) &&
                knownReading(s.substring(0,s.length()-ending.length()))) return true;
        return false;
    }

    /** A separator need not mean that an unfinished syllable was accidental. */
    private boolean continuing(String typed,String proposal) {
        char first=KeyErrors.narrow(typed.charAt(0));
        char last=KeyErrors.narrow(typed.charAt(typed.length()-1));
        if ((typed.startsWith(proposal) && last>='a' && last<='z') ||
                (typed.endsWith(proposal) && first>='a' && first<='z')) return true;
        if (!allKana(typed)) {
            if(last<'a'||last>'z')return false;
            String text=RomajiDetector.normalizedReading(typed);
            if(text==null)return false;
            int at=text.length();
            while(at>0 && text.charAt(at-1)>='a' && text.charAt(at-1)<='z')at--;
            // A kana prefix followed by an unfinished digraph can still
            // be a verb ending, including the start of a polite past tense.
            if(at<2 || at==text.length() || text.length()-at>3)return false;
            for(String ending:ENDINGS) {
                for(int n=1;n<ending.length() && n<at;n++) {
                    if(!text.regionMatches(at-n,ending,0,n) || !proposal.regionMatches(0,text,0,at-n))continue;
                    String keys=RomajiDetector.lettersForReading(ending.substring(n),false);
                    if(keys!=null && keys.startsWith(text.substring(at)))return true;
                }
            }
            return false;
        }
        if (readings.hasPrefix(typed) || otherReadings.hasPrefix(typed)) return true;
        // Productive forms such as a verb stem followed by a partial polite ending
        // may not appear in the packed word lists at all.
        for (String ending:ENDINGS) {
            for (int len=2;len<ending.length() && len<typed.length();len++) {
                int offset=typed.length()-len;
                if (typed.regionMatches(offset,ending,0,len) &&
                        (proposal.regionMatches(0,typed,0,offset) || verbStem(typed.substring(0,offset))))
                    return true;
            }
        }
        return false;
    }

    // A fully resolved kana string may already express the intended reading.
    // Outside the small everyday set, require a clear repeat/transposition or
    // independent confirmation of the very same spelling by the edit network.
    // A missing consonant can look convincing even when both sides of
    // a word boundary are valid. Keep the proposal selectable in that case.
    private boolean ambiguousVowel(String typed, String proposal) {
        int n = typed.length();
        if (n < 5 || n > RomanNet.LIMIT || proposal.length() != n) return false;
        int at = 0;
        while (at < n && typed.charAt(at) == proposal.charAt(at)) at++;
        if (at < 2 || at == n || "あいうえお".indexOf(typed.charAt(at)) < 0 ||
                !typed.regionMatches(at + 1, proposal, at + 1, n - at - 1)) return false;
        for (int split = Math.min(at, n - 3); split >= 2; split--) {
            if (knownReading(typed.substring(0, split)) && knownReading(typed.substring(split))) return true;
        }
        return false;
    }

    private boolean unambiguousKana(String text,String proposal,NeuralCorrection verifier) {
        if (!allKana(text)) return true;
        if (ambiguousVowel(text, proposal)) return false;
        if (KANA.contains(proposal)) return true;
        if (!knownReading(proposal)) return false;
        String a=RomajiDetector.lettersForReading(text,false);
        String b=RomajiDetector.lettersForReading(proposal,false);
        if (a==null || b==null || a.length()>RomanNet.LIMIT || b.isEmpty()) return false;
        int i=0;
        while (i<a.length() && i<b.length() && a.charAt(i)==b.charAt(i)) i++;
        if (a.length()==b.length()+1 && i>0 && a.charAt(i)==a.charAt(i-1) &&
                a.regionMatches(i+1,b,i,b.length()-i)) return true;
        if (a.length()==b.length() && i+1<a.length() && a.charAt(i)==b.charAt(i+1) &&
                a.charAt(i+1)==b.charAt(i) && a.regionMatches(i+2,b,i+2,b.length()-i-2)) return true;
        return verifier!=null && verifier.confirms(a,b);
    }

    // Index only the bundled Japanese phrase list for two edits. Both Hepburn
    // and compact spellings fit in small buckets, even for a long dictionary.
    private static final class Spelling {
        final String kana, keys;
        Spelling(String kana, String keys) { this.kana = kana; this.keys = keys; }
    }

    private static int bucket(String keys) {
        int id = keys.length();
        for (int i = 0; i < 3; i++) id = id * 26 + keys.charAt(i) - 'a';
        return id;
    }

    private void addSpelling(String word, String keys) {
        if (keys == null || keys.length() < 8 || keys.length() > 32 || word.length() < 4) return;
        byPrefix.computeIfAbsent(bucket(keys), unused -> new ArrayList<>()).add(new Spelling(word, keys));
    }

    // Bounded edit distance for equal-length spellings with an intact prefix.
    // Each adjacent substitution or adjacent transposition costs one. A transposition
    // uses both positions; a distant substitution cannot be paid for with two edits.
    private static boolean twoEdits(String typed, String word) {
        int changes = 0;
        for (int i = 3; i < typed.length(); i++) {
            char a = typed.charAt(i), b = word.charAt(i);
            if (a == b) continue;
            if (++changes > 2) return false;
            if (i + 1 < typed.length() && a == word.charAt(i + 1) && b == typed.charAt(i + 1)) {
                i++;
            } else if (NEIGHBORS[a - 'a'].indexOf(b) < 0) return false;
        }
        return changes == 2;
    }

    // Offer a phonetic spelling for a final Japanese particle only when both
    // spellings actually occur in the bundled dictionary. Never invent a form.
    private String phoneticVariant(String word) {
        int end = word.length() - 1;
        char last = word.charAt(end);
        char sound = last == 'は' ? 'わ' : last == 'へ' ? 'え' : last == 'を' ? 'お' : 0;
        if (sound == 0) return null;
        String other = word.substring(0, end) + sound;
        return dictionaryPhrases.contains(other) ? other : null;
    }

    private Match twoSlips(String original, String keys, String compact) {
        if (!allKana(original) || original.length() < 4 || keys.length() < 8 ||
                englishWord(keys) || (compact != null && englishWord(compact))) return null;
        String winner = null;
        boolean strong = false;
        for (int n = 0; n < 2; n++) {
            String input = n == 0 ? keys : compact;
            if (input == null || input.length() < 8 || (n == 1 && input.equals(keys))) continue;
            List<Spelling> candidates = byPrefix.get(bucket(input));
            if (candidates == null) continue;
            for (Spelling candidate : candidates) {
                if (!twoEdits(input, candidate.keys)) continue;
                if (winner != null && !winner.equals(candidate.kana)) return null;
                winner = candidate.kana;
                // Strong changes also need an intact five-letter stem, everyday
                // status, and independent support from the common readings list.
                strong |= input.length() >= 9 && input.regionMatches(0, candidate.keys, 0, 5)
                    && KANA.contains(winner) && readings.contains(winner);
            }
        }
        return winner == null ? null : new Match(winner, phoneticVariant(winner), strong);
    }

    // The original single-edit pass takes priority. Never break its ties with a longer search.
    private final class Search {
        final boolean ja;
        final String original;
        int best;
        boolean tie;
        String winner;
        Search(boolean ja, String original) { this.ja = ja; this.original = original; }

        void consider(char[] letters, boolean swap) {
            String word = new String(letters);
            if (ja) {
                word = converter.candidateKana(word);
                if (word==null || word.equals(original) ||
                    !(phrases.contains(word) || readings.contains(word))) return;
            } else if (!englishWord(word)) return;
            int rank = (ja ? (KANA.contains(word) ? 7 : phrases.contains(word) ? 4 : 1)
                           : (EVERYDAY.contains(word) ? 7 : listed.contains(word) ? 4 : 1))
                       + (swap ? 1 : 0);
            if (rank > best) {
                winner = word;
                best = rank;
                tie = false;
            } else if (rank == best && !word.equals(winner)) tie = true;
        }

        void search(String keys) {
            char[] buf = keys.toCharArray();
            for (int i = 0; i < buf.length; i++) {
                char c = buf[i];
                if (i > 0 && buf[i - 1] != c) {
                    buf[i] = buf[i - 1];
                    buf[i - 1] = c;
                    consider(buf, true);
                    buf[i - 1] = buf[i];
                }
                if (buf.length >= 4) {
                    String near = NEIGHBORS[c - 'a'];
                    for (int j = 0; j < near.length(); j++) {
                        buf[i] = near.charAt(j);
                        consider(buf, false);
                    }
                }
                buf[i] = c;
            }
            // An unconsumed consonant in the middle often means a missing vowel.
            // Only offer this for Japanese, never complete a pending last syllable.
            if (ja && !allKana(original)) {
                for (int i = 1; i < keys.length(); i++) {
                    if ("aiueo".indexOf(keys.charAt(i - 1)) >= 0 || "aiueo".indexOf(keys.charAt(i)) >= 0) continue;
                    for (char vowel : "aiueo".toCharArray()) {
                        consider((keys.substring(0, i) + vowel + keys.substring(i)).toCharArray(), false);
                    }
                }
            }
        }
    }

    Match suggest(Language language, String typed) {
        return suggest(language, typed, true);
    }

    Match suggest(Language language, String typed, boolean enhanced) {
        return suggest(language,typed,enhanced,true,null);
    }

    Match suggest(Language language,String typed,boolean enhanced,boolean contextual,float[] bias) {
        return suggest(language,typed,enhanced,contextual,bias,false);
    }

    Match suggest(Language language,String typed,boolean enhanced,boolean contextual,float[] bias,boolean lite) {
        return suggest(language,typed,enhanced,contextual,bias,lite,null);
    }

    Match suggest(Language language,String typed,boolean enhanced,boolean contextual,float[] bias,
                  boolean lite,TouchEvidence touch) {
        return suggest(language,typed,enhanced,contextual,bias,lite,touch,secondary);
    }

    Match suggest(Language language,String typed,boolean enhanced,boolean contextual,float[] bias,
                  boolean lite,TouchEvidence touch,NeuralCorrection secondPass) {
        return evaluate(language,typed,enhanced,contextual,bias,lite,touch,secondPass,false);
    }

    // Use the same candidate generator on the input path and in standalone
    // comparisons. Only the dictionary and edge hints need an immediate result.
    Match immediate(Language language,String typed,boolean enhanced,boolean contextual,
                    boolean lite,TouchEvidence touch) {
        return evaluate(language,typed,enhanced,contextual,null,lite,touch,null,true);
    }

    private NeuralCorrection network(boolean lite) {
        return lite ? Lite.NETWORK : neural!=null ? neural : Standard.NETWORK;
    }

    private Match evaluate(Language language,String typed,boolean enhanced,boolean contextual,float[] bias,
                  boolean lite,TouchEvidence touch,NeuralCorrection secondPass,boolean defer) {
        Match nn=touch!=null && touch.ambiguousN() && language==Language.JAPANESE && enhanced ?
                doubleN(typed,touch) : null;
        if (nn!=null && phrases.contains(nn.value)) return nn;
        if (language==Language.JAPANESE && enhanced && typed!=null && typed.length()>=3 && typed.length()<=32 &&
                "はもがにをでとへねよのやかな".indexOf(typed.charAt(typed.length()-1))>=0 &&
                knownReading(typed.substring(0,typed.length()-1))) return null;
        if (language==Language.JAPANESE && protectedForm(typed)) return null;
        NeuralCorrection active=enhanced && contextual && language==Language.JAPANESE ?
                network(lite) : null;
        Match base=dictionary(language,typed,enhanced);
        if (language==Language.JAPANESE && base!=null && base.confident &&
                (continuing(typed,base.value) || !unambiguousKana(typed,base.value,active)))
            base=new Match(base.value,base.alternative,false);
        if (language==Language.JAPANESE && base!=null && base.confident) {
            // A small vowel can represent a legitimate foreign name or several
            // different mistyped yōon. Do not silently choose the most common one.
            for (int i=0;i<typed.length();i++) if ("ぁぃぅぇぉ".indexOf(typed.charAt(i))>=0) {
                base=new Match(base.value,base.alternative,false);
                break;
            }
        }
        if (active!=null && base!=null && base.confident)
            base=touchModel.checkCompeting(this,typed,base,allKana(typed));
        if (nn!=null && (base==null || !base.confident)) return nn;
        if (touch!=null && (language==Language.ENGLISH || enhanced))
            base=touchModel.apply(this,language,typed,base,touch,active!=null);
        if (language==Language.ENGLISH) return EnglishSlips.fill(this,english,listed,EVERYDAY,typed,base);
        if (language==Language.JAPANESE && (touch==null || touch.count==0)) base=preserveCompound(typed,base);
        // A leading key can distinguish two legitimate nouns. Preserve the
        // exact choice set but withhold automatic selection when a full kana
        // reading would lose its first key. A true double tap stays eligible.
        if(language==Language.JAPANESE && base!=null && base.confident && allKana(typed)) {
            String raw=RomajiDetector.lettersForReading(typed,false);
            String word=RomajiDetector.lettersForReading(base.value,false);
            if(raw!=null && word!=null && !word.isEmpty() && raw.length()==word.length()+1 &&
                    raw.charAt(0)!=raw.charAt(1) && raw.endsWith(word))
                base=new Match(base.value,base.alternative,base.reserve,base.extra,false);
        }
        if (active!=null && touch!=null && touch.count==0 && base!=null &&
                base.confident && !allKana(typed))
            base=MissedKeys.guard(this,typed,base,touch);
        if (active==null) return base;
        if (defer) return base;
        return enrich(typed,base,bias,lite,touch,secondPass,null,null);
    }

    private String alternateSpelling(String typed,TouchEvidence touch) {
        if (touch==null || !touch.hasLength() || typed.length()>22) return null;
        String text=RomajiDetector.normalizedReading(typed);
        if (text==null) return null;
        String canonical=RomajiDetector.lettersForReading(text,false);
        if (touch.compatible(canonical) || canonical!=null && englishWord(canonical) ||
                compoundReading(typed) || shortCompound(typed) || modifierPhrase(typed)) return null;
        String keys=touchModel.spelling(text,touch,canonical);
        return keys==null || englishWord(keys) ? null : keys;
    }

    static Match firstChoice(String word,Match result) {
        if (result==null) return new Match(word,false);
        if (word.equals(result.value)) return result;
        String extra=word.equals(result.alternative) ? result.reserve : result.alternative;
        return new Match(word,result.value,extra,false);
    }

    // One path for the editor and for batch evaluation. Expedite verified
    // spellings and missing syllables only when no chip has been offered yet.
    // Once a chip appears its position is final for the lifetime of the draft.
    Match enrich(String typed,Match base,float[] bias,boolean lite,TouchEvidence touch,
                 NeuralCorrection helper,java.util.function.BooleanSupplier cancelled,
                 java.util.function.Consumer<Match> preview) {
        Match existing=ranked(typed,base,bias,lite,touch,helper,cancelled,preview);
        if(lite || helper==null || touch==null || base!=null && base.confident)return existing;
        return MissedKeys.fill(this,typed,existing,touch,cancelled);
    }

    private Match ranked(String typed,Match base,float[] bias,boolean lite,TouchEvidence touch,
                 NeuralCorrection helper,java.util.function.BooleanSupplier cancelled,
                 java.util.function.Consumer<Match> preview) {
        if (!extraAllowed(typed,base)) {
            if (canAppend(typed,base,helper!=null)) {
                String spell=alternateSpelling(typed,touch);
                Match fixed=base;
                if(fixed.reserve!=null || cancelled!=null && cancelled.getAsBoolean())return fixed;
                return network(lite).reserve(this,typed,spell,fixed,cancelled);
            }
            return delayed(typed,base,bias,lite,cancelled,null);
        }
        RomanRank.Evidence primary=new RomanRank.Evidence(),aligned=null;
        boolean deep=helper!=null;
        String spell=alternateSpelling(typed,touch);
        Match early=null;
        if (spell!=null) {
            int kana=0;
            for(int i=0;i<typed.length();i++) if(typed.charAt(i)>='ぁ' && typed.charAt(i)<='ゖ') kana++;
            if(kana>=2 && (kana!=typed.length() || spell.length()>=6)) {
                aligned=new RomanRank.Evidence();
                Match hit=network(lite).alternate(this,typed,spell,kana,null,cancelled,aligned);
                if (deep && base==null && touch.count==0 && hit!=null && hit.alternative==null &&
                        aligned.confidence>=1.25f) {
                    early=hit;
                    if (preview!=null) preview.accept(hit);
                }
            }
        }
        if (cancelled!=null && cancelled.getAsBoolean()) return base;
        Match result=delayed(typed,base,bias,lite,cancelled,primary);
        if (cancelled!=null && cancelled.getAsBoolean()) return result;
        NumberRecovery numbers=deep && primary.numberKeys!=null && primary.numberKeys.length()>=6 ?
                new NumberRecovery(primary.numberKeys,primary.kana,primary.logits):null;
        if(numbers!=null && result==null && early==null && aligned==null &&
                (touch==null || touch.count==0)) {
            Match fast=numbers.early(this,typed,cancelled);
            if(fast!=null) {
                early=fast;
                if(preview!=null)preview.accept(fast);
                if(cancelled!=null && cancelled.getAsBoolean())return fast;
            }
        }
        // When none of the standard paths has a proposal, try a coherent
        // hand offset before running the teacher. Keep the second pass for
        // alternatives. Never preview over a prior choice.
        Match firstDrift=null;
        if (early==null && deep && result==null && numbers==null && touch!=null && touch.count==0) {
            RomanRank.Evidence e=aligned==null ? primary : aligned;
            if(touch.compatible(e.keys)) {
                Match fast=e.joint(this,typed,null,cancelled);
                if((fast==null || aligned==null && fast.alternative==null) &&
                        e.offer(this,typed,null,cancelled)==null &&
                        e.offer(this,typed,null,cancelled,true)==null) {
                    if(fast!=null) {
                        early=fast;
                        if(preview!=null)preview.accept(fast);
                    } else {
                        firstDrift=e.earlyDrift(this,typed,cancelled);
                        if(firstDrift!=null && preview!=null)preview.accept(firstDrift);
                    }
                }
            }
        }
        java.util.function.Consumer<Match> notify=early==null && firstDrift==null ? preview : null;
        if (notify!=null && result!=null && result!=base && !result.confident) notify.accept(result);
        Match last=extraAllowed(typed,result) ?
                refine(typed,result,helper,bias,cancelled,primary,notify) : result;
        if (notify!=null && last!=null && last!=result && !last.confident) notify.accept(last);
        if (cancelled!=null && cancelled.getAsBoolean()) return last;
        last=finishTouches(typed,last,touch,cancelled);
        if(aligned!=null) {
            last=aligned.offer(this,typed,last,cancelled);
            last=aligned.offer(this,typed,last,cancelled,true);
        }
        if (deep) last=(aligned==null ? primary : aligned).joint(this,typed,last,cancelled);
        if (early!=null) last=firstChoice(early.value,last);
        if(numbers!=null &&
                (last==null || !last.confident && last.reserve==null) &&
                (cancelled==null || !cancelled.getAsBoolean()))
            return numbers.finish(this,typed,last,cancelled);
        Match checked=deep ? (aligned==null ? primary : aligned).complete(this,typed,last,cancelled) : last;
        Match settled=firstDrift==null ? checked : firstChoice(firstDrift.value,checked);
        if(deep && firstDrift==null && numbers==null && (settled==null ||
                !settled.confident && settled.reserve==null) && (cancelled==null || !cancelled.getAsBoolean())) {
            RomanRank.Evidence input=aligned==null ? primary:aligned;
            settled=input.addOmission(this,typed,settled,cancelled);
        }
        // A visible ん may have been just one tap. If its strict spelling
        // exhausted the candidates, reuse the already computed evidence for
        // canonical nn. Do not run inference twice or displace a visible chip.
        if(deep && settled==null && aligned!=null && typed.endsWith("ん") &&
                spell.endsWith("n") && !spell.endsWith("nn") &&
                (cancelled==null || !cancelled.getAsBoolean())) {
            Match fallback=primary.joint(this,typed,null,cancelled);
            if(fallback==null)fallback=primary.complete(this,typed,null,cancelled);
            if(fallback==null)fallback=primary.addOmission(this,typed,null,cancelled);
            if(fallback!=null && !fallback.confident)settled=fallback;
        }
        return settled;
    }

    Match finishTouches(String typed,Match current,TouchEvidence touch,
                        java.util.function.BooleanSupplier cancelled) {
        if (touch==null || touch.count==0 || touch.incomplete() ||
                !extraAllowed(typed,current) || cancelled!=null && cancelled.getAsBoolean()) return current;
        return touchModel.finish(this,typed,current,touch,cancelled);
    }

    // The editor and the standalone benchmark use this same cascade. Only
    // manual choices may be added, and an already visible chip keeps its slot.
    Match refine(String typed,Match base,NeuralCorrection helper,float[] bias,
                 java.util.function.BooleanSupplier cancelled,RomanRank.Evidence evidence,
                 java.util.function.Consumer<Match> preview) {
        if (evidence==null || base!=null && (base.confident || base.alternative!=null) ||
                cancelled!=null && cancelled.getAsBoolean()) return base;
        if (helper==null) return evidence.offer(this,typed,base,cancelled);
        Match early=evidence.offer(this,typed,null,cancelled);
        if (early!=null && early.alternative==null && evidence.confidence>=6f &&
                (base==null || base.value.equals(early.value))) return base==null ? early : base;
        // Show one strong alignment as soon as possible. Leave room for
        // the full network to supply its own interpretation, if different.
        boolean fast=base==null && early!=null && evidence.confidence>=1.5f;
        if (fast && preview!=null) preview.accept(new Match(early.value,false));
        if (cancelled!=null && cancelled.getAsBoolean()) return base;
        Match more=base!=null && emptyOnly ? base :
                preserveCompound(typed,helper.augment(this,typed,base,bias,cancelled,null,evidence));
        if (cancelled!=null && cancelled.getAsBoolean()) return base;
        if (!fast && preview!=null && more!=null && more!=base && more.alternative==null)
            preview.accept(more);
        Match ranked=evidence.offer(this,typed,more,cancelled);
        if (fast && ranked!=null && !early.value.equals(ranked.value))
            return new Match(early.value,ranked.value,false);
        if (!fast && preview!=null && ranked!=null && ranked!=more && ranked.alternative==null)
            preview.accept(ranked);
        return evidence.offer(this,typed,ranked,cancelled,true);
    }

    Match delayed(String typed,Match base,float[] bias,boolean lite,
                  java.util.function.BooleanSupplier cancelled,RomanRank.Evidence evidence) {
        return complete(typed,base,network(lite),bias,cancelled,evidence);
    }

    private Match complete(String typed,Match base,NeuralCorrection active,float[] bias,
                          java.util.function.BooleanSupplier cancelled,RomanRank.Evidence evidence) {
        Match result=active==null ? base : preserveCompound(typed,
                active.augment(this,typed,base,bias,cancelled,evidence));
        if (cancelled!=null && cancelled.getAsBoolean()) return base;
        return result;
    }

    // Some composition engines consume both Ns before a vowel, leaving
    // ん + vowel. Only an actual pair of N taps at the matching position
    // may propose the other interpretation. Neither interpretation is forced.
    private Match doubleN(String typed,TouchEvidence touch) {
        if (typed==null || typed.length()<3 || typed.length()>28 || !allKana(typed) ||
                typed.indexOf('ん')<0 || knownReading(typed)) return null;
        for (int k=0;k<2;k++) {
            String keys=RomajiDetector.lettersForReading(typed,k==1);
            if (!touch.matchesN(keys) || englishWord(keys)) continue;
            String other=converter.candidateKana(keys);
            if (other!=null && !other.equals(typed) && knownReading(other))
                return new Match(other,phoneticVariant(other),false);
        }
        return null;
    }

    // A modifier and a common noun are often written as a single draft.
    // A speculative edit to either half is particularly distracting here.
    boolean compoundReading(String typed) {
        for (int i=3;i<=typed.length()-3;i++) {
            if (knownReading(typed.substring(0,i)) && knownReading(typed.substring(i))) return true;
        }
        return false;
    }

    // A common noun followed by a short noun (e.g. "あおぞら" + "ねこ")
    // is a productive compound even when no single dictionary entry exists.
    boolean shortCompound(String typed) {
        int n=typed.length();
        return n>=5 && allKana(typed) && readings.contains(typed.substring(0,n-2)) &&
                readings.contains(typed.substring(n-2));
    }

    boolean modifierPhrase(String typed) {
        if (typed.length()<5 || typed.length()>24 || !allKana(typed)) return false;
        for(int i=3;i<=typed.length()-2;i++) {
            if ("いなの".indexOf(typed.charAt(i-1))<0) continue;
            String a=typed.substring(0,i),b=typed.substring(i);
            if ((readings.contains(a) || phrases.contains(a)) &&
                    (readings.contains(b) || phrases.contains(b))) return true;
        }
        return false;
    }

    // If an intact pair of common readings forms a valid compound, avoid
    // dropping part of it to make a shorter word. Preserve duplicate-key
    // repairs and all high-confidence changes.
    Match preserveCompound(String typed,Match result) {
        if (result==null || result.confident || typed==null || typed.length()<5 ||
                typed.length()>24 || result.value.length()>=typed.length() || !allKana(typed) ||
                typed.indexOf('っ')>=0) return result;
        for (int i=1;i<typed.length();i++) if (typed.charAt(i)==typed.charAt(i-1)) return result;
        for (int i=3;i<=typed.length()-2;i++) {
            String a=typed.substring(0,i);
            if (result.value.length()+1==typed.length() && !a.endsWith("い")) continue;
            if (!readings.contains(a) && !phrases.contains(a)) continue;
            String b=typed.substring(i);
            if (!readings.contains(b) && !phrases.contains(b)) continue;
            return result.alternative!=null && result.alternative.length()>=typed.length() ?
                    new Match(result.alternative,false) : null;
        }
        return result;
    }

    boolean canAppend(String typed,Match m,boolean deep) {
        return deep && m!=null && !m.confident && m.alternative!=null && m.reserve==null &&
                extraAllowed(typed,null) && !KeyErrors.hasNumber(typed);
    }

    // The asynchronous path enters here after the immediate path has run.
    // Repeat its early exits, since a protected reading also has a null result.
    boolean extraAllowed(String typed,Match result) {
        if (typed==null || typed.length()<3 || typed.length()>28 ||
                result!=null && (result.confident || result.alternative!=null) ||
                knownReading(typed) || protectedForm(typed)) return false;
        return "はもがにをでとへねよのやかな".indexOf(typed.charAt(typed.length()-1))<0 ||
                !knownReading(typed.substring(0,typed.length()-1));
    }

    private Match dictionary(Language language,String typed,boolean enhanced) {
        if (typed != null && typed.length() <= 64 && KeyErrors.hasNumber(typed)) {
            if (language == null) return null;
            Match whole = numberRow(language,typed);
            if (whole != null || language != Language.JAPANESE || !enhanced) return whole;
            for (int cut=typed.length()-3; cut>=Math.max(2,typed.length()-20); cut--) {
                if ("はもにをがでとへ、。！？　".indexOf(typed.charAt(cut-1))<0) continue;
                String prefix=typed.substring(0,cut);
                if (!japanesePrefix(prefix)) continue;
                Match suffix=numberRow(language,typed.substring(cut));
                if (suffix!=null && suffix.value.length()>=4)
                    return new Match(prefix+suffix.value,
                        suffix.alternative==null ? null : prefix+suffix.alternative,false);
            }
            return null;
        }
        if (!enhanced || language != Language.JAPANESE) return basic(language, typed, false);
        if (typed == null || typed.length() < 3 || typed.length() > 64) return null;
        // Leave a known phrase followed by a regular particle alone.
        if ("はもがにをでとへねよのやかな".indexOf(typed.charAt(typed.length()-1)) >= 0
                && knownReading(typed.substring(0,typed.length()-1))) return null;
        Match whole = basic(language, typed, true);
        if (whole != null && whole.confident) return whole;
        // Use the active composition only. A particle or punctuation can end
        // a prefix that must stay byte-for-byte intact, even if it has kanji.
        if (knownReading(typed)) return whole;
        if (whole == null) whole = rescue(typed);
        if (typed.length() < 6) return whole;
        int tried = 0;
        for (int cut = typed.length()-3; cut >= Math.max(2, typed.length()-20) && tried < 3; cut--) {
            if ("はもにをがでとへ、。！？　".indexOf(typed.charAt(cut-1)) < 0) continue;
            String prefix = typed.substring(0, cut);
            if (!japanesePrefix(prefix)) continue;
            String end = typed.substring(cut);
            if (knownReading(end)) continue;
            tried++;
            Match match = basic(language, end, true);
            if (match == null) match = rescue(end);
            if (match == null || !phrases.contains(match.value) || match.value.length() < 4) continue;
            if (whole != null && !match.confident) return whole;
            return new Match(prefix + match.value,
                match.alternative == null ? null : prefix + match.alternative, match.confident);
        }
        return whole;
    }

    private Match rescue(String text) {
        if (text.length()>28) return null;
        String s=RomajiDetector.normalizedReading(text);
        if (s==null || knownReading(s)) return null;
        String keys=RomajiDetector.lettersForReading(s,false), shortKeys=RomajiDetector.lettersForReading(s,true);
        if (keys==null || keys.length()<5 || keys.length()>32 || englishWord(keys) ||
                (shortKeys!=null && englishWord(shortKeys)) || knownReading(toKana(keys))) return null;
        return prediction.rescue(keys,shortKeys,false);
    }

    private Match numberRow(Language language,String text) {
        boolean ja=language==Language.JAPANESE;
        String keys=KeyErrors.mixedKeys(text,ja,false);
        if (keys==null) return null;
        String compact=ja ? KeyErrors.mixedKeys(text,true,true) : null;
        String without=keys.replaceAll("[0-9]","");
        boolean validWithout=without.length()>=4 && (englishWord(without) || ja && knownReading(toKana(without)));
        KeyErrors.Picks picks=new KeyErrors.Picks();
        if (ja) {
            Match phrase=prediction.rescue(keys,compact,true);
            if (phrase!=null) {
                picks.add(phrase.value,0);
                picks.add(phrase.alternative,6);
            }
        }
        // Also search the much larger spelling dictionaries when the only error was vertical.
        boolean title=!ja && Character.isUpperCase(text.charAt(0));
        expandNumbers(keys.toCharArray(),0,ja,title,0,picks);
        if (compact!=null && !keys.equals(compact))
            expandNumbers(compact.toCharArray(),0,true,false,0,picks);
        if (validWithout && (picks.first==null || !ja &&
                !EVERYDAY.contains(picks.first.toLowerCase(Locale.ROOT)) ||
                ja && !phrases.contains(picks.first))) return null;
        return picks.offer();
    }

    private void expandNumbers(char[] raw,int pos,boolean ja,boolean title,int penalty,KeyErrors.Picks out) {
        while (pos<raw.length && !KeyErrors.digit(raw[pos])) pos++;
        if (pos==raw.length) {
            String word=new String(raw);
            if (ja) {
                word=converter.candidateKana(word);
                if (word==null || !(phrases.contains(word) || readings.contains(word))) return;
            } else if (!englishWord(word)) return;
            if (title) word=Character.toUpperCase(word.charAt(0))+word.substring(1);
            out.add(word,penalty+(ja ? phrases.contains(word) ? 0 : 5 :
                EVERYDAY.contains(word.toLowerCase(Locale.ROOT)) ? 0 : 3));
            return;
        }
        char digit=raw[pos];
        int center=KeyErrors.NUMBERS.indexOf(digit);
        for (int i=Math.max(0,center-1); i<=Math.min(9,center+1); i++) {
            raw[pos]=KeyErrors.TOP.charAt(i);
            expandNumbers(raw,pos+1,ja,title,penalty+(center==i ? 0 : 4),out);
        }
        raw[pos]=digit;
    }

    private static boolean japanesePrefix(String text) {
        for (int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            if (!(c >= 'ぁ' && c <= 'ヿ') && !(c >= '一' && c <= '鿿')
                    && "、。！？　".indexOf(c) < 0) return false;
        }
        return true;
    }

    private Match basic(Language language, String typed, boolean enhanced) {
        if (typed == null || typed.length() < 3 || typed.length() > 28 || language == null) return null;
        boolean ja = language == Language.JAPANESE;
        boolean title = false;
        String s = typed;
        if (ja) {
            s = RomajiDetector.normalizedReading(typed);
            if (s == null || knownReading(s)) return null;
        } else {
            title = s.charAt(0) >= 'A' && s.charAt(0) <= 'Z';
            if (title) s = s.toLowerCase(Locale.ROOT);
            for (int i = 0; i < typed.length(); i++) {
                char c = typed.charAt(i);
                if (i == 0 && title) continue;
                if (c < 'a' || c > 'z') return null;
            }
            if (englishWord(s) || (s.length() == 3 && !s.equals("teh") && !s.equals("adn"))) return null;
            if (s.length()>=6 && (english.hasPrefix(s) || listed.hasPrefix(s))) return null;
        }
        String keys = ja ? RomajiDetector.lettersForReading(s, false) : s;
        if (keys == null || keys.length() > 32 || (ja && keys.length() < (enhanced ? 4 : 5))) return null;
        // Some composition paths consume both n's before a vowel. The same
        // spelling can already represent a valid reading on the other path.
        if (ja && s.indexOf('ん') >= 0 && knownReading(toKana(keys))) return null;
        String compact = ja ? RomajiDetector.lettersForReading(s, true) : null;
        if (ja && enhanced) {
            if (englishWord(keys) || (compact != null && englishWord(compact))) return null;
            Match hit = prediction.find(keys, compact);
            if (hit != null) {
                String sameSound = phoneticVariant(hit.value);
                return new Match(hit.value, sameSound != null ? sameSound : hit.alternative, hit.confident);
            }
            if (keys.length() < 5) return null;
        }
        Search search = new Search(ja, s);
        search.search(keys);
        if (ja) {
            String alt = compact;
            if (alt != null && !alt.equals(keys) && alt.length() <= 32) search.search(alt);
            if (search.winner == null && !search.tie) return twoSlips(s, keys, alt);
        }
        if (search.tie || search.winner == null) {
            if (ja || search.tie) return null;
            KeyErrors.Picks extra=new KeyErrors.Picks();
            englishGap(keys,title,extra,0);
            return extra.offer();
        }
        String out = search.winner;
        // Automatic changes are reserved for the short list of everyday words.
        boolean confident = search.best >= 7 && (ja ? keys.length() >= 6 :
            s.length() >= 5 || s.equals("teh") || s.equals("adn") || search.best == 8);
        if (confident && !ja && competingShortWord(s,out)) confident=false;
        if (title) out = Character.toUpperCase(out.charAt(0)) + out.substring(1);
        return new Match(out, confident);
    }
}
