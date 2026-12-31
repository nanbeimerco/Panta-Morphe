// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;

/** The ten number keys above QWERTY are a source of mistakes, never a target. */
final class KeyErrors {
    static final String NUMBERS = "1234567890", TOP = "qwertyuiop";
    private static final int[] POSITION=new int[26];
    static {
        String letters=TOP+" asdfghjkl zxcvbnm";
        for(int i=0;i<26;i++)POSITION[i]=letters.indexOf('a'+i);
    }
    private static final java.util.Set<String> COUNTERS=new java.util.HashSet<>(java.util.Arrays.asList((
            "つ にち ねん がつ じ じはん じかん じかんはん ふん ぷん びょう しゅう しゅうかん かげつ "+
            "えん まん まんえん おく ひゃく せん せんえん こ にん めい さい かい だい はい ほん ぼん ぽん "+
            "ひき ぴき びき まい けん つめ ばん ばんめ わり ぱーせんと さつ そく ちゃく ばい か ど こめ "+
            "じょう れつ きろ せんち みり いんち ぐらむ めーとる くらい ぐらい かいめ かこく もじ てん "+
            "つずつ ぶん えんくらい じごろ じから じまで じだい こずつ").split(" ")));
    private static final java.util.Set<String> ORDINALS=new java.util.HashSet<>(java.util.Arrays.asList(
            "しょう","せつ","ぶ","わ","もん","こう","へん","じ","い","しあい","ごう","まく","せん","き","しゅう"));
    static final int FAR = 999;
    private KeyErrors() {}

    static char narrow(char c) {
        return c >= '０' && c <= '９' || c >= 'ａ' && c <= 'ｚ' ? (char)(c - 0xfee0) : c;
    }

    static boolean digit(char c) { return c >= '0' && c <= '9'; }

    static boolean hasNumber(String s) {
        for (int i=0; i<s.length(); i++) if (digit(narrow(s.charAt(i)))) return true;
        return false;
    }

    static boolean countExpression(String s) {
        for (int i=s.length()-1;i>=0;i--) if (digit(narrow(s.charAt(i)))) {
            // An unfinished Latin syllable immediately before a number (e.g. s7)
            // is evidence of a misplaced key rather than a Japanese counter.
            if (i>0) {
                char left=narrow(s.charAt(i-1));
                if (left>='a' && left<='z') return false;
            }
            String rest=s.substring(i+1);
            boolean ordinal=i>=2 && s.startsWith("だい",i-2);
            if (COUNTERS.contains(rest) || ordinal && ORDINALS.contains(rest)) return true;
            for (String suffix:new String[]{"まで","から","だけ","です","でした","ごろ","くらい","ずつ",
                    "ぐらい","は","を","の","で","に","も","が","と","め","ぶん","いじょう","いか"}) {
                if (!rest.endsWith(suffix)) continue;
                String unit=rest.substring(0,rest.length()-suffix.length());
                if (COUNTERS.contains(unit) || ordinal && ORDINALS.contains(unit)) return true;
            }
            break;
        }
        return false;
    }

    // Never interpret runs of digits, identifiers, amounts or punctuation as a word.
    static String mixedKeys(String s, boolean ja, boolean compact) {
        if (s == null || s.length() < 3 || s.length() > JapanesePrediction.MAX) return null;
        StringBuilder out = new StringBuilder();
        int digits = 0, kana = 0;
        for (int i=0; i<s.length(); i++) {
            char c = narrow(s.charAt(i));
            if (digit(c)) {
                if (++digits > 2 || (i>0 && digit(out.charAt(i-1)))) return null;
            } else if (ja && c >= 'ぁ' && c <= 'ゖ') {
                kana++;
            } else if (!ja && i==0 && c >= 'A' && c <= 'Z') {
                c = Character.toLowerCase(c);
            } else if (c < 'a' || c > 'z') return null;
            out.append(c);
        }
        if (digits == 0 || (ja && (kana == 0 || countExpression(s)))) return null;
        String keys = ja ? RomajiDetector.lettersForReading(out.toString(), compact) : out.toString();
        if (keys == null || keys.length() > JapanesePrediction.MAX ||
            keys.length() < (digits==1 ? 4 : 7)) return null;
        return keys;
    }

    static int verticalCost(char number, char target) {
        int x = TOP.indexOf(target);
        if (x<0) return FAR;
        int d = Math.abs(NUMBERS.indexOf(number) - x);
        return d == 0 ? 6 : d == 1 ? 10 : FAR;
    }

    // Repeated offsets on the same horizontal row, with other fingers still on target.
    static int drift(String input, String word) {
        if (input.length()!=word.length() || input.length()<7) return FAR;
        int direction=0, count=0;
        for (int i=0; i<input.length(); i++) {
            char a=input.charAt(i), b=word.charAt(i);
            if (a==b) continue;
            if(a<'a'||a>'z'||b<'a'||b>'z')return FAR;
            int delta=POSITION[b-'a']-POSITION[a-'a'];
            if (Math.abs(delta)!=1 || direction!=0 && direction!=delta) return FAR;
            direction=delta;
            count++;
        }
        return count>=3 && count*3<=input.length()*2 ? 12 + 3*count : FAR;
    }

    /** Every consonant remains in place, but the finger skipped several vowels. */
    static int vowels(String input,String word) {
        int gap=word.length()-input.length();
        if (gap<2 || gap>4 || input.length()<5 || input.length()<gap*3/2) return FAR;
        int i=0, consonants=0;
        for (int j=0; j<word.length(); j++) {
            char c=word.charAt(j);
            boolean vowel="aiueo".indexOf(c)>=0;
            if (!vowel) consonants++;
            if (i<input.length() && c==input.charAt(i)) i++;
            else if (!vowel) return FAR;
        }
        return i==input.length() && consonants>=3 ? gap*6 : FAR;
    }

    /** Match with missing letters, plus adjacent-key slips. A digit must map to the top row.
     * No delete+insert shortcut is allowed to turn a non-adjacent key into a substitution. */
    static int gaps(String input, String target, String[] near, int limit, int[][] work) {
        int n=input.length(), m=target.length();
        if (m<n || m-n>3 || (m-n)*10>limit) return FAR;
        // With no gap, only an aligned substitution or a transposed
        // pair fits. Keep the two preceding scores in registers.
        if (m==n) {
            int prev=0,older=0;
            for(int i=0;i<n;i++) {
                char x=input.charAt(i), y=target.charAt(i);
                int best=prev+(x==y ? 0 : digit(x) ? verticalCost(x,y) :
                        near[x-'a'].indexOf(y)>=0 ? 8 : FAR);
                if (i>0 && input.charAt(i-1)==y && target.charAt(i-1)==x)
                    best=Math.min(best,older+7);
                if (best>limit && prev+7>limit) return FAR;
                older=prev;
                prev=best;
            }
            return prev<=limit ? prev : FAR;
        }
        int prevMin=0;
        int[] prev=work[0], row=work[1], older=work[2];
        for (int j=0; j<=m-n; j++) prev[j]=10*j;
        for (int i=1; i<=n; i++) {
            char x=input.charAt(i-1);
            int minimum=FAR;
            for (int j=i; j<=i+(m-n); j++) {
                char y=target.charAt(j-1);
                int cost=x==y ? 0 : digit(x) ? verticalCost(x,y) :
                    near[x-'a'].indexOf(y)>=0 ? 8 : FAR;
                int best=prev[j-1]+cost;
                if (j>i) best=Math.min(best,row[j-1]+10);
                if (i>1 && input.charAt(i-2)==y && target.charAt(j-2)==x)
                    best=Math.min(best,older[j-2]+7);
                row[j]=best;
                minimum=Math.min(minimum,best);
            }
            if (minimum>limit && prevMin+7>limit) return FAR;
            prevMin=minimum;
            int[] tmp=older; older=prev; prev=row; row=tmp;
        }
        return prev[m] <= limit ? prev[m] : FAR;
    }

    /** The best two distinct answers. Tie-breaking is stable across JVM and ART. */
    static final class Picks {
        String first, second;
        int best=FAR, next=FAR;
        void add(String value, int score) {
            if (score>=FAR || value==null) return;
            if (value.equals(first)) { best=Math.min(best,score); return; }
            if (score<best || (score==best && value.compareTo(first)<0)) {
                second=first; next=best;
                first=value; best=score;
            } else if (score<next || (score==next && value.compareTo(second)<0)) {
                second=value; next=score;
            }
        }
        QwertyCorrection.Match offer() {
            if (first==null) return null;
            return new QwertyCorrection.Match(first, next-best<=9 ? second : null,false);
        }
    }
}
