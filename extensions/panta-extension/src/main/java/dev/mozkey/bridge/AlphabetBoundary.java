// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.view.inputmethod.EditorInfo;

/**
 * A single open Japanese composition, just before the user taps the
 * alphabet page. A lone terminal n can reappear as ASCII when mode changes.
 * Only reuse the already visible conversion and only as a manual choice.
 */
final class AlphabetBoundary {
    private final EditorInfo source;
    private final String surface, stem;
    private final long expiry;
    private int letters;
    private char last;

    private AlphabetBoundary(EditorInfo source,String surface,String stem,long now) {
        this.source=source; this.surface=surface; this.stem=stem; expiry=now+6000;
    }

    static AlphabetBoundary start(EditorInfo editor,String shown,String reading,long now) {
        if(editor==null || reading==null || shown==null || shown.isEmpty() || shown.length()>32 ||
                reading.length()<3 || reading.length()>32 || !reading.endsWith("ん"))return null;
        for(int i=0;i<reading.length();i++) {
            char c=reading.charAt(i);
            if((c<'ぁ'||c>'ゖ') && c!='ー')return null;
        }
        for(int i=0;i<shown.length();i++) {
            char c=shown.charAt(i);
            if((c<'ぁ'||c>'ゖ') && (c<'ァ'||c>'ヺ') && (c<'一'||c>'鿿') && c!='ー' && c!='々')return null;
        }
        return new AlphabetBoundary(editor,shown,reading.substring(0,reading.length()-1),now);
    }
    boolean advance(EditorInfo editor,char c,long now) {
        if(editor!=source || now>expiry || letters>=16 || c<'a' || c>'z')return false;
        letters++;last=c;return true;
    }

    String proposal(String display,String reading,long now) {
        if(now>expiry || letters==0 || reading==null || display==null ||
                reading.length()!=stem.length()+1+letters || !reading.startsWith(stem) ||
                reading.charAt(stem.length())!='n')return null;
        String suffix=reading.substring(stem.length()+1);
        for(int i=0;i<suffix.length();i++){
            char c=suffix.charAt(i);
            if((c<'a'||c>'z') && (c<'A'||c>'Z'))return null;
        }
        if(Character.toLowerCase(suffix.charAt(letters-1))!=last || !display.endsWith("n"+suffix))return null;
        String prefix=display.substring(0,display.length()-letters-1);
        if(!prefix.equals(stem)) {
            // A leading kanji segment can remain converted. It must match
            // exactly, and the unconverted kana must end at the same boundary.
            int i=0;
            while(i<prefix.length() && i<surface.length() && prefix.charAt(i)==surface.charAt(i))i++;
            if(i==0 || i==prefix.length() || !stem.endsWith(prefix.substring(i)))return null;
        }
        String restored=surface+suffix;
        return restored.equals(display)?null:restored;
    }
}
