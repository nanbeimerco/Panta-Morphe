// SPDX-License-Identifier: GPL-3.0-or-later
// Derived from Meltype (https://github.com/yksr-melt/Meltype)
// Copyright (C) 2026 Meltype Contributors
package dev.mozkey.bridge.meltype;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Standard romaji analyzer and lenient converter.
 * Ported from Meltype's RomajiDetector, SpellingTrie, and CompositionText.Normalize.
 */
public final class RomajiDetector {

    public static final class RomajiToken {
        public final String romaji;
        public final String kana;

        public RomajiToken(String romaji, String kana) {
            this.romaji = romaji;
            this.kana = kana;
        }
    }

    public static final class RomajiAnalysis {
        public final boolean isValid;
        public final List<RomajiToken> tokens;
        public final String partial;
        public final String kana;

        public RomajiAnalysis(boolean isValid, List<RomajiToken> tokens, String partial) {
            this.isValid = isValid;
            this.tokens = tokens;
            this.partial = partial;
            StringBuilder sb = new StringBuilder();
            for (RomajiToken t : tokens) sb.append(t.kana);
            this.kana = sb.toString();
        }
    }

    public static final class CompositionUnit {
        public final String kana;
        public final String raw;

        public CompositionUnit(String kana, String raw) {
            this.kana = kana;
            this.raw = raw;
        }
    }

    public static final class TokenizedInput {
        public final List<CompositionUnit> units;
        public final String pending;

        public TokenizedInput(List<CompositionUnit> units, String pending) {
            this.units = units;
            this.pending = pending;
        }
    }

    private static final class TrieNode {
        final Map<Character, TrieNode> next = new HashMap<>(4);
        String kana;
    }

    private static final class SpellingTrie {
        final TrieNode root = new TrieNode();

        void put(String spelling, String kana) {
            TrieNode node = root;
            for (int i = 0; i < spelling.length(); i++) {
                char c = spelling.charAt(i);
                TrieNode child = node.next.get(c);
                if (child == null) {
                    child = new TrieNode();
                    node.next.put(c, child);
                }
                node = child;
            }
            node.kana = kana;
        }

        int longestLen;
        String longestKana;

        void matchLongest(String text, int start) {
            longestLen = 0;
            longestKana = null;
            TrieNode node = root;
            for (int i = start; i < text.length(); i++) {
                node = node.next.get(text.charAt(i));
                if (node == null) break;
                if (node.kana != null) {
                    longestLen = i - start + 1;
                    longestKana = node.kana;
                }
            }
        }

        boolean isPrefix(String text, int start) {
            TrieNode node = root;
            for (int i = start; i < text.length(); i++) {
                node = node.next.get(text.charAt(i));
                if (node == null) return false;
            }
            return !node.next.isEmpty();
        }
    }

    private static final String[][] TABLE = {
        {"あ", "a"}, {"い", "i", "yi"}, {"う", "u", "whu", "wu"}, {"え", "e"}, {"お", "o"},
        {"か", "ka"}, {"き", "ki"}, {"く", "ku"}, {"け", "ke"}, {"こ", "ko"},
        {"きゃ", "kya"}, {"きゅ", "kyu"}, {"きょ", "kyo"},
        {"さ", "sa"}, {"し", "shi", "si"}, {"す", "su"}, {"せ", "se", "ce"}, {"そ", "so"},
        {"しゃ", "sha", "sya"}, {"しゅ", "shu", "syu"}, {"しょ", "sho", "syo"}, {"しぇ", "she", "sye"},
        {"た", "ta"}, {"ち", "chi", "ti"}, {"つ", "tsu", "tu"}, {"て", "te"}, {"と", "to"},
        {"ちゃ", "cha", "tya", "cya"}, {"ちゅ", "chu", "tyu", "cyu"}, {"ちょ", "cho", "tyo", "cyo"}, {"ちぇ", "che", "tye", "cye"},
        {"てゃ", "tha"}, {"てゅ", "thu"}, {"てょ", "tho"},
        {"な", "na"}, {"に", "ni"}, {"ぬ", "nu"}, {"ね", "ne"}, {"の", "no"},
        {"にゃ", "nya"}, {"にゅ", "nyu"}, {"にょ", "nyo"}, {"にぃ", "nyi"}, {"にぇ", "nye"},
        {"は", "ha"}, {"ひ", "hi"}, {"ふ", "fu", "hu"}, {"へ", "he"}, {"ほ", "ho"},
        {"ひゃ", "hya"}, {"ひゅ", "hyu"}, {"ひょ", "hyo"},
        {"ふぁ", "fa", "hwa"}, {"ふぃ", "fi", "fyi", "hwi"}, {"ふぇ", "fe", "fye", "hwe"}, {"ふぉ", "fo", "hwo"},
        {"ふゃ", "fya"}, {"ふゅ", "fyu"}, {"ふょ", "fyo"},
        {"ま", "ma"}, {"み", "mi"}, {"む", "mu"}, {"め", "me"}, {"も", "mo"},
        {"みゃ", "mya"}, {"みゅ", "myu"}, {"みょ", "myo"},
        {"や", "ya"}, {"ゆ", "yu"}, {"よ", "yo"},
        {"ら", "ra"}, {"り", "ri"}, {"る", "ru"}, {"れ", "re"}, {"ろ", "ro"},
        {"りゃ", "rya"}, {"りゅ", "ryu"}, {"りょ", "ryo"},
        {"わ", "wa"}, {"を", "wo"}, {"うぉ", "who"},
        {"うぁ", "wha"},
        {"が", "ga"}, {"ぎ", "gi"}, {"ぐ", "gu"}, {"げ", "ge"}, {"ご", "go"},
        {"ぎゃ", "gya"}, {"ぎゅ", "gyu"}, {"ぎょ", "gyo"},
        {"ざ", "za"}, {"じ", "ji", "zi"}, {"ず", "zu"}, {"ぜ", "ze"}, {"ぞ", "zo"},
        {"じゃ", "ja", "jya", "zya"}, {"じゅ", "ju", "jyu", "zyu"}, {"じょ", "jo", "jyo", "zyo"}, {"じぇ", "je", "jye", "zye"},
        {"だ", "da"}, {"ぢ", "di"}, {"づ", "du"}, {"で", "de"}, {"ど", "do"},
        {"でゃ", "dha"}, {"でゅ", "dhu"}, {"でょ", "dho"},
        {"ぢゃ", "dya"}, {"ぢゅ", "dyu"}, {"ぢょ", "dyo"},
        {"ば", "ba"}, {"び", "bi"}, {"ぶ", "bu"}, {"べ", "be"}, {"ぼ", "bo"},
        {"びゃ", "bya"}, {"びゅ", "byu"}, {"びょ", "byo"},
        {"ぱ", "pa"}, {"ぴ", "pi"}, {"ぷ", "pu"}, {"ぺ", "pe"}, {"ぽ", "po"},
        {"ぴゃ", "pya"}, {"ぴゅ", "pyu"}, {"ぴょ", "pyo"},
        {"とぁ", "twa"}, {"とぃ", "twi"}, {"とぇ", "twe"}, {"とぅ", "twu"}, {"とぉ", "two"},
        {"どぁ", "dwa"}, {"どぃ", "dwi"}, {"どぇ", "dwe"}, {"どぅ", "dwu"}, {"どぉ", "dwo"},
        {"きぃ", "kyi"}, {"きぇ", "kye"}, {"ぎぃ", "gyi"}, {"ぎぇ", "gye"},
        {"しぃ", "syi"}, {"じぃ", "zyi", "jyi"}, {"ぢぃ", "dyi"}, {"ぢぇ", "dye"},
        {"ひぃ", "hyi"}, {"ひぇ", "hye"}, {"びぃ", "byi"}, {"びぇ", "bye"}, {"ぴぃ", "pyi"}, {"ぴぇ", "pye"},
        {"みぃ", "myi"}, {"みぇ", "mye"}, {"りぃ", "ryi"}, {"りぇ", "rye"},
        {"くぃ", "kwi"}, {"くぅ", "kwu"}, {"くぇ", "kwe"}, {"くぉ", "kwo"},
        {"ぐぃ", "gwi"}, {"ぐぅ", "gwu"}, {"ぐぇ", "gwe"}, {"ぐぉ", "gwo"},
        {"すぁ", "swa"}, {"すぃ", "swi"}, {"すぅ", "swu"}, {"すぇ", "swe"}, {"すぉ", "swo"},
        {"ずぁ", "zwa"}, {"ずぃ", "zwi"}, {"ずぅ", "zwu"}, {"ずぇ", "zwe"}, {"ずぉ", "zwo"},
    };

    private static final String[][] COMPOSITION_TABLE = {
        {"ぁ", "xa", "la"}, {"ぃ", "xi", "li", "xyi", "lyi"}, {"ぅ", "xu", "lu"}, {"ぇ", "xe", "le", "xye", "lye"}, {"ぉ", "xo", "lo"},
        {"ゃ", "xya", "lya"}, {"ゅ", "xyu", "lyu"}, {"ょ", "xyo", "lyo"}, {"っ", "xtu", "ltu", "xtsu", "ltsu"}, {"ゎ", "xwa", "lwa"},
        {"ゕ", "xka", "lka"}, {"ゖ", "xke", "lke"}, {"ん", "xn"},
        {"ゔぁ", "va"}, {"ゔぃ", "vi"}, {"ゔ", "vu"}, {"ゔぇ", "ve"}, {"ゔぉ", "vo"},
        {"いぇ", "ye"}, {"うぃ", "wi", "whi"}, {"うぇ", "we", "whe"},
        {"ゐ", "wyi"}, {"ゑ", "wye"},
        {"てぃ", "thi"}, {"でぃ", "dhi"}, {"てゅ", "thu"}, {"でゅ", "dhu"}, {"とぅ", "twu"}, {"どぅ", "dwu"},
        {"てゃ", "tha"}, {"てぇ", "the"}, {"てょ", "tho"}, {"でゃ", "dha"}, {"でぇ", "dhe"}, {"でょ", "dho"},
        {"にぃ", "nyi"}, {"にぇ", "nye"}, {"とぁ", "twa"}, {"とぃ", "twi"}, {"とぇ", "twe"},
        {"どぁ", "dwa"}, {"どぃ", "dwi"}, {"どぇ", "dwe"}, {"くぃ", "qi"}, {"くぇ", "qe"}, {"くぉ", "qo"},
        {"か", "ca"}, {"し", "ci"}, {"く", "cu"}, {"こ", "co"},
        {"ちぃ", "cyi", "tyi"},
        {"くぁ", "kwa"}, {"ぐぁ", "gwa"}, {"つぁ", "tsa"}, {"つぃ", "tsi"}, {"つぇ", "tse"}, {"つぉ", "tso"},
    };

    // Unit words after numbers (e.g., 50cc, 51km) matching Meltype's CompositionText.UnitWords.
    private static final Set<String> UNIT_WORDS = new HashSet<>(Arrays.asList(
        "mm", "cm", "km", "mg", "kg", "ml", "dl", "kl", "cc", "ms", "ns", "us", "hz", "khz", "mhz", "ghz",
        "kb", "mb", "gb", "tb", "pb", "px", "pt", "em", "rem", "dp", "sp", "fps", "bpm", "rpm", "dpi", "ppi",
        "st", "nd", "rd", "th", "am", "pm", "gbps", "mbps", "kbps", "mah", "wh", "kwh"
    ));

    private static final SpellingTrie SPELLINGS = buildTrie(false);
    private static final SpellingTrie COMPOSITION_SPELLINGS = buildTrie(true);

    // Inverse of the existing IME table. Derive possible keys from the current reading,
    // without keeping a second buffer of letters or looking at the editor's history.
    private static final Map<String, String> LONG = new HashMap<>(), SHORT = new HashMap<>();
    static {
        for (String[][] table : new String[][][] {TABLE, COMPOSITION_TABLE}) {
            for (String[] row : table) {
                LONG.putIfAbsent(row[0], row[1]);
                for (int i = 1; i < row.length; i++) {
                    if (!SHORT.containsKey(row[0]) || row[i].length() < SHORT.get(row[0]).length()) {
                        SHORT.put(row[0], row[i]);
                    }
                }
            }
        }
    }

    private static final class AlternativeSpellings {
        static final Map<String,List<String>> WORDS=new HashMap<>();
        static {
            for (String[][] table : new String[][][]{TABLE,COMPOSITION_TABLE}) {
                for (String[] row:table) {
                    List<String> keys=WORDS.computeIfAbsent(row[0],w->new ArrayList<>());
                    for(int i=1;i<row.length;i++) if (!keys.contains(row[i])) keys.add(row[i]);
                }
            }
            WORDS.replaceAll((k,v)->java.util.Collections.unmodifiableList(v));
        }
    }

    /** Read-only aliases for one unit in the composition table. */
    public static List<String> spellingsForUnit(String unit) {
        return AlternativeSpellings.WORDS.get(unit);
    }

    public static String normalizedReading(String text) {
        boolean kana = false;
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'ａ' && c <= 'ｚ') c -= 0xfee0;
            if (c >= 'ぁ' && c <= 'ゖ') kana = true;
            else if (c < 'a' || c > 'z') return null;
            b.append(c);
        }
        return kana ? b.toString() : null;
    }

    public static String lettersForReading(String text, boolean compact) {
        Map<String, String> table = compact ? SHORT : LONG;
        StringBuilder keys = new StringBuilder();
        boolean doubleNext = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 'っ') {
                if (doubleNext) return null;
                doubleNext = true;
                continue;
            }
            String hit;
            if (c == 'ん') {
                char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
                hit = next == 0 || "あいうえおやゆよん".indexOf(next) >= 0 ? "nn" : "n";
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) hit = String.valueOf(c);
            else {
                hit = i + 1 < text.length() ? table.get(text.substring(i, i + 2)) : null;
                if (hit != null) i++;
                else hit = table.get(String.valueOf(c));
                if (hit == null) return null;
            }
            if (doubleNext) keys.append(hit.charAt(0));
            doubleNext = false;
            keys.append(hit);
        }
        return doubleNext ? null : keys.toString();
    }

    private static SpellingTrie buildTrie(boolean includeComposition) {
        SpellingTrie trie = new SpellingTrie();
        for (String[] row : TABLE) {
            for (int i = 1; i < row.length; i++) trie.put(row[i], row[0]);
        }
        if (includeComposition) {
            for (String[] row : COMPOSITION_TABLE) {
                for (int i = 1; i < row.length; i++) trie.put(row[i], row[0]);
            }
        }
        return trie;
    }

    private static boolean isVowel(char c) {
        return c == 'a' || c == 'i' || c == 'u' || c == 'e' || c == 'o';
    }

    private static boolean isConsonant(char c) {
        return c >= 'a' && c <= 'z' && !isVowel(c);
    }

    private static boolean isSyllabicN(String s, int i) {
        if (s.charAt(i) != 'n' || i + 1 >= s.length()) return false;
        char next = s.charAt(i + 1);
        return next == 'n' || (isConsonant(next) && next != 'y');
    }

    private static int syllabicNLength(String s, int i, boolean composition) {
        if (s.charAt(i + 1) == 'n') {
            if (composition || i + 2 >= s.length()) return 2;
            char after = s.charAt(i + 2);
            if (!isVowel(after) && after != 'y') return 2;
        }
        return 1;
    }

    private static boolean isDoubledConsonant(String s, int i) {
        char c = s.charAt(i);
        if (i + 1 >= s.length() || !isConsonant(c) || c == 'n') return false;
        char next = s.charAt(i + 1);
        return next == c || (c == 't' && next == 'c' && i + 2 < s.length() && s.charAt(i + 2) == 'h');
    }

    public RomajiAnalysis analyze(String letters) {
        return analyzeInternal(letters, true, false);
    }

    public RomajiAnalysis analyzeFragment(String letters) {
        return analyzeInternal(letters, false, true);
    }

    /**
     * Allocation-light version of analyzeWord + convertLenient for the
     * dictionary's kana-only search. An unparsed latin character disqualifies
     * an entire hit, so we can stop before tokenising the rest of the word.
     * Does not change how the user's actual composition is tokenised.
     */
    public String candidateKana(String s) {
        if (s==null || s.isEmpty()) return null;
        StringBuilder out=new StringBuilder(s.length());
        if (kanaOnly(s,false,out)) return out.toString();
        out.setLength(0);
        return kanaOnly(s,true,out) ? out.toString() : null;
    }

    private static boolean kanaOnly(String s,boolean composition,StringBuilder out) {
        TrieNode root=(composition ? COMPOSITION_SPELLINGS : SPELLINGS).root;
        for (int i=0,len=s.length();i<len;) {
            char c=s.charAt(i);
            if (c<'a' || c>'z') return false;
            if (c=='n' && i+1==len) {
                out.append('ん');
                return true;
            }
            if (isSyllabicN(s,i)) {
                if (!composition && i==0) return false;
                out.append('ん');
                i+=syllabicNLength(s,i,composition);
                continue;
            }
            if (composition && c=='w' && s.startsWith("ww",i) &&
                    (i+2==len || s.charAt(i+2)=='w')) return false;
            if (isDoubledConsonant(s,i)) {
                if (!composition && i==0) return false;
                out.append('っ');
                i++;
                continue;
            }
            TrieNode node=root;
            String best=null;
            int next=i;
            for(int j=i;j<len;j++) {
                node=node.next.get(s.charAt(j));
                if (node==null) break;
                if (node.kana!=null) { best=node.kana; next=j+1; }
            }
            if (best==null) return false;
            for(int j=0;j<best.length();j++) {
                char k=best.charAt(j);
                if (k<'ぁ' || k>'ゖ') return false;
            }
            out.append(best);
            i=next;
        }
        return true;
    }

    public RomajiAnalysis analyzeWord(String word) {
        RomajiAnalysis a = analyze(word);
        return (a.isValid && "n".equals(a.partial)) ? analyze(word + "n") : a;
    }

    private RomajiAnalysis analyzeInternal(String s, boolean strictStart, boolean composition) {
        List<RomajiToken> tokens = new ArrayList<>();
        SpellingTrie spellings = composition ? COMPOSITION_SPELLINGS : SPELLINGS;
        int i = 0;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') {
                return new RomajiAnalysis(false, tokens, "");
            }
            if (isSyllabicN(s, i)) {
                if (i == 0 && strictStart) return new RomajiAnalysis(false, tokens, "");
                int consumed = syllabicNLength(s, i, composition);
                tokens.add(new RomajiToken(s.substring(i, i + consumed), "ん"));
                i += consumed;
                continue;
            }
            if (composition && s.startsWith("ww", i)) {
                // As Mozc's table: www is a w and ww waiting on (草www), not っっw.
                if (i + 2 == len) return new RomajiAnalysis(true, tokens, "ww");
                if (s.charAt(i + 2) == 'w') {
                    tokens.add(new RomajiToken("w", "w"));
                    i += 1;
                    continue;
                }
            }
            if (isDoubledConsonant(s, i)) {
                if (i == 0 && strictStart) return new RomajiAnalysis(false, tokens, "");
                tokens.add(new RomajiToken(String.valueOf(c), "っ"));
                i += 1;
                continue;
            }
            int matchLen;
            String matchKana;
            synchronized (spellings) {
                spellings.matchLongest(s, i);
                matchLen = spellings.longestLen;
                matchKana = spellings.longestKana;
            }
            if (matchKana != null) {
                tokens.add(new RomajiToken(s.substring(i, i + matchLen), matchKana));
                i += matchLen;
                continue;
            }
            String rest = s.substring(i);
            boolean isPrefix;
            synchronized (spellings) {
                isPrefix = spellings.isPrefix(s, i);
            }
            if (isPrefix || "n".equals(rest) || "tc".equals(rest)) {
                return new RomajiAnalysis(true, tokens, rest);
            }
            return new RomajiAnalysis(false, tokens, "");
        }
        return new RomajiAnalysis(true, tokens, "");
    }

    public String convertLenient(String letters, boolean isFinal) {
        StringBuilder sb = new StringBuilder();
        String rest = letters;
        while (!rest.isEmpty()) {
            RomajiAnalysis a = analyzeInternal(rest, false, true);
            for (RomajiToken t : a.tokens) sb.append(t.kana);
            if (a.isValid) {
                sb.append(isFinal && "n".equals(a.partial) ? "ん" : a.partial);
                break;
            }
            int consumed = 0;
            for (RomajiToken t : a.tokens) consumed += t.romaji.length();
            sb.append(rest.charAt(consumed));
            rest = rest.substring(consumed + 1);
        }
        return sb.toString();
    }

    /**
     * Converts a raw typed ASCII string (letters, digits, symbols) into Meltype CompositionUnits
     * plus any pending trailing consonant sequence. Mirrors CompositionText.Normalize.
     */
    public TokenizedInput tokenize(String raw, boolean isFinal) {
        List<CompositionUnit> units = new ArrayList<>();
        StringBuilder pending = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (pending.length() == 1 && pending.charAt(0) == 'z') {
                String zSym = mozcZSymbol(c);
                if (zSym != null) {
                    pending.setLength(0);
                    units.add(new CompositionUnit(zSym, "z" + c));
                    continue;
                }
            }
            if (Chars.isAsciiLetter(c)) {
                pending.append(c);
                normalizePending(units, pending, false);
            } else {
                flushPendingBeforeNonLetter(units, pending);
                String s = String.valueOf(c);
                units.add(new CompositionUnit(japaneseSymbolFor(c, units), s));
            }
        }
        if (isFinal && pending.length() > 0) {
            normalizePending(units, pending, true);
        }
        return new TokenizedInput(units, pending.toString());
    }

    private void flushPendingBeforeNonLetter(List<CompositionUnit> units, StringBuilder pending) {
        if (pending.length() == 0) return;
        String rest = pending.toString();
        pending.setLength(0);
        if ("n".equalsIgnoreCase(rest) || "nn".equalsIgnoreCase(rest)) {
            units.add(new CompositionUnit("ん", rest));
        } else {
            for (int i = 0; i < rest.length(); i++) {
                String ch = String.valueOf(rest.charAt(i));
                units.add(new CompositionUnit(ch, ch));
            }
        }
    }

    private void normalizePending(List<CompositionUnit> units, StringBuilder pending, boolean isFinal) {
        while (pending.length() > 0) {
            String original = pending.toString();
            RomajiAnalysis a = analyzeFragment(Chars.toLowerAscii(original));
            int pos = 0;
            for (RomajiToken t : a.tokens) {
                String typed = original.substring(pos, pos + t.romaji.length());
                units.add(new CompositionUnit("w".equals(t.kana) ? typed : t.kana, typed));
                pos += t.romaji.length();
            }
            if (a.isValid) {
                String rest = original.substring(pos);
                pending.setLength(0);
                if (isFinal && !rest.isEmpty()) {
                    if ("n".equalsIgnoreCase(rest) || "nn".equalsIgnoreCase(rest)) {
                        units.add(new CompositionUnit("ん", rest));
                    } else {
                        for (int i = 0; i < rest.length(); i++) {
                            String ch = String.valueOf(rest.charAt(i));
                            units.add(new CompositionUnit(ch, ch));
                        }
                    }
                } else {
                    pending.append(rest);
                }
                return;
            }
            String ch = String.valueOf(original.charAt(pos));
            units.add(new CompositionUnit(ch, ch));
            pending.setLength(0);
            pending.append(original.substring(pos + 1));
        }
    }

    private static String mozcZSymbol(char c) {
        switch (c) {
            case 'h': return "←";
            case 'j': return "↓";
            case 'k': return "↑";
            case 'l': return "→";
            case '-': return "〜";
            case '.': return "…";
            case ',': return "‥";
            case '/': return "・";
            case '[': return "『";
            case ']': return "』";
            default: return null;
        }
    }

    private static String japaneseSymbolFor(char c, List<CompositionUnit> prev) {
        switch (c) {
            case '-': return "ー";
            case ',': return "、";
            case '.': return "。";
            // '/' stays '/': it comes from the ?123 page (Gboard's Japanese QWERTY has no
            // '/' letter key), which the engine types as is too (mozcjni.cc, AS_IS).
            // Rebuilt as ・, a Meltype sentence turned 15km/h into 15km・h. z/ still gives ・.
            case '/': return "/";
            case '[': return "「";
            case ']': return "」";
            default: return String.valueOf(c);
        }
    }

    public static boolean isUnitWord(String lower) {
        return UNIT_WORDS.contains(lower);
    }
}
