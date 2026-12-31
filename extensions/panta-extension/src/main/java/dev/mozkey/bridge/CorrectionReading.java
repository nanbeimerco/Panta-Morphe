// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.util.List;

/** An explicit correction changes the reading of the open Japanese sentence.
 * The engine owns both the new surface and the candidate list. Never replay keys. */
final class CorrectionReading {
    final String original, before, after, prefix, merge, restore;
    final int index, changed;

    private CorrectionReading(String original, String before, String after, String prefix,
                              int index, String merge, String restore, int changed) {
        this.original=original;
        this.before=before;
        this.after=after;
        this.prefix=prefix;
        this.index=index;
        this.merge=merge;
        this.restore=restore;
        this.changed=changed;
    }

    static CorrectionReading plan(QwertyInput.Choice pick, String reading, List<String[]> parts) {
        if (pick==null || !pick.explicit || !pick.selected || reading==null || parts.isEmpty()) return null;
        String value=pick.at(pick.index);
        if (value==null || value.isEmpty() || value.length()>64 || reading.length()>64) return null;
        StringBuilder shown=new StringBuilder(), keys=new StringBuilder(), spec=new StringBuilder();
        int index=0, keep=0, prior=0;
        for (int i=0;i<parts.size();i++) {
            String[] p=parts.get(i);
            if (p.length<3 || !"0".equals(p[2]) || !safe(p[0]) || !safe(p[1])) return null;
            shown.append(p[0]);
            keys.append(p[1]);
            // Keep whole preceding segments, with their actual surface, including kanji.
            if (i+1<parts.size() && value.length()>shown.length() && value.startsWith(shown.toString())
                    && (pick.prefixLength>0 ? shown.length()<=pick.prefixLength : !p[0].equals(p[1]))) {
                index=i+1;
                keep=shown.length();
                prior=keys.length();
            }
        }
        if (!pick.original.contentEquals(shown) || !reading.contentEquals(keys)) return null;
        String tail=value.substring(keep);
        if (!kana(tail)) return null;
        String target=reading.substring(0,prior)+tail;
        if (target.equals(reading)) return null;
        int change=prior;
        while (change<target.length()-1 && change<reading.length()
                && target.charAt(change)==reading.charAt(change)) change++;

        // A typo can split one word into several segments. First group just those
        // segments, keeping the old surface unchanged until the engine accepts it.
        if (parts.size()>index+1) {
            for (int i=0;i<index;i++) {
                String[] p=parts.get(i);
                spec.append("K\t").append(p[1]).append('\t').append(p[0]).append('\n');
            }
            spec.append("K\t").append(reading.substring(prior)).append('\t')
                    .append(pick.original.substring(keep)).append('\n');
        }
        return new CorrectionReading(pick.original,reading,target,value.substring(0,keep),
                index,spec.toString(),"A\t"+tail,change);
    }

    private static boolean safe(String s) {
        return !s.isEmpty() && s.indexOf('\n')<0 && s.indexOf('\r')<0 && s.indexOf('\t')<0;
    }

    static boolean kana(String text) {
        if (text.isEmpty()) return false;
        for (int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if (c!='ー' && (c<'ぁ' || c>'ゖ') && (c<'ァ' || c>'ヶ')) return false;
        }
        return true;
    }

    boolean grouped(List<String[]> parts) {
        return parts.size()==index+1 && matches(parts,original,before)
                && original.substring(prefix.length()).equals(parts.get(index)[0]);
    }

    /** Locate the segment containing the edit after Mozc has segmented the new reading. */
    int focus(List<String[]> parts, String written) {
        if (!matches(parts,written,after)) return -1;
        int pos=0;
        for (int i=0;i<parts.size();i++) {
            pos+=parts.get(i)[1].length();
            if (pos>changed) return i;
        }
        return -1;
    }

    private boolean matches(List<String[]> parts, String written, String reading) {
        if (!written.startsWith(prefix)) return false;
        StringBuilder surface=new StringBuilder(), phonetic=new StringBuilder();
        for (String[] p:parts) {
            if (p.length<2 || !safe(p[0]) || !safe(p[1])) return false;
            surface.append(p[0]);
            phonetic.append(p[1]);
        }
        return written.contentEquals(surface) && reading.contentEquals(phonetic);
    }

}
