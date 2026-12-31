// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.RomajiDetector;

/** Normalize only the live draft or the original engine's proposed reading. */
final class QwertyReading {
    private static final int MAX = JapanesePrediction.MAX;
    private QwertyReading() {}

    static String kana(String s) {
        if (s==null || s.isEmpty() || s.length()>MAX) return null;
        StringBuilder b=new StringBuilder();
        for (int i=0; i<s.length(); i++) {
            char c=s.charAt(i);
            if (c>='ァ' && c<='ヶ') c-=0x60;
            if (c=='ー' && i>0) {
                String prev=RomajiDetector.lettersForReading(b.toString(),false);
                if (prev==null || prev.isEmpty()) return null;
                int vowel="aiueo".indexOf(prev.charAt(prev.length()-1));
                if (vowel<0) return null;
                c="あいうえお".charAt(vowel);
            }
            if (c<'ぁ' || c>'ゖ') return null;
            b.append(c);
        }
        return b.toString();
    }

    static String trigger(String typed) {
        if (typed == null || typed.length() < 3 || typed.length() > MAX) return null;
        if (KeyErrors.hasNumber(typed)) return KeyErrors.mixedKeys(typed, true, false);
        String normalized=RomajiDetector.normalizedReading(typed);
        if (normalized==null) normalized=kana(typed);
        if (normalized==null) return null;
        String raw=RomajiDetector.lettersForReading(normalized,false);
        return raw!=null && raw.length()<=MAX ? raw : null;
    }
}
