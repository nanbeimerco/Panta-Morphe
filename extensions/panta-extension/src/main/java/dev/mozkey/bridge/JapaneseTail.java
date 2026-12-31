// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import java.util.List;
import dev.mozkey.bridge.meltype.RomajiDetector;
import static dev.mozkey.bridge.QwertyCorrection.Match;

/** A single, explicitly bounded last word inside the open Japanese composition.
 * Never requests text before the cursor. The prefix is not an input to the model. */
final class JapaneseTail {
    final String prefix,reading,surface,whole;
    final boolean marked,known;
    private JapaneseTail(QwertyCorrection model,String display,String full,int visible,int source,boolean known) {
        prefix=display.substring(0,visible);
        reading=full.substring(source);
        surface=display.substring(visible);
        whole=full;
        this.known=known;
        char last=prefix.charAt(visible-1);
        boolean separated=!prefix.equals(full.substring(0,source)) || PUNCT.indexOf(last)>=0 ||
                last=='は' && visible>=4 && "のでにと".indexOf(full.charAt(source-2))<0 &&
                model.knownReading(full.substring(0,source-1));
        for(int i=0;!separated && i<visible;i++) {
            char c=prefix.charAt(i);
            separated=c>='一' && c<='鿿';
        }
        marked=separated;
    }

    boolean protect() {
        return known && (marked || reading.length()>=5 && prefix.length()>=4);
    }
    boolean routeFirst(Match direct) {
        return !known && (marked || whole.length()>28) &&
                (direct==null || !direct.value.startsWith(prefix) ||
                direct.alternative!=null && !direct.alternative.startsWith(prefix));
    }

    // Align the whole reading first. The offset is a romaji key count,
    // never a kanji count. If several offsets fit, do not guess a boundary.
    TouchEvidence hints(TouchEvidence touch) {
        if (touch==null || touch.incomplete() || touch.length<6 || known) return null;
        String left=whole.substring(0,whole.length()-reading.length());
        if (RomajiDetector.normalizedReading(left)==null) return null;
        String a=RomajiDetector.lettersForReading(left,false), b=RomajiDetector.lettersForReading(left,true);
        boolean digit=KeyErrors.hasNumber(reading);
        String text=digit ? reading : RomajiDetector.normalizedReading(reading);
        if (text==null) return null;
        String c=digit ? KeyErrors.mixedKeys(text,true,false) : RomajiDetector.lettersForReading(text,false);
        String d=digit ? KeyErrors.mixedKeys(text,true,true) : RomajiDetector.lettersForReading(text,true);
        TouchEvidence matched=null;
        if (touch.active()) for(int i=0;i<2;i++) {
            String prefix=i==0?a:b;
            if (prefix==null || i>0 && prefix.equals(a)) continue;
            for(int j=0;j<2;j++) {
                String suffix=j==0?c:d;
                if (suffix==null || j>0 && suffix.equals(c) ||
                        prefix.length()+suffix.length()!=touch.length) continue;
                TouchEvidence right=touch.suffix(prefix+suffix,prefix.length());
                if (right==null) continue;
                if (matched!=null && matched.length!=right.length) return null;
                matched=right;
            }
        }
        if (matched!=null || digit || touch.count>0) return matched;
        TouchEvidence ca=touch.after(a),cb=touch.after(b);
        if (ca!=null && cb!=null && ca.length!=cb.length) return null;
        return ca!=null ? ca : cb;
    }

    Match join(Match m) {
        if (m==null) return null;
        String a=m.value,b=m.alternative,c=m.reserve;
        if (surface.equals(c) || c!=null && (c.equals(a) || c.equals(b))) c=null;
        if (surface.equals(b) || b!=null && b.equals(a)) b=null;
        if (a==null || a.equals(surface)) { a=b; b=null; }
        if (a==null) { a=c; c=null; }
        if (b==null) { b=c; c=null; }
        String d=m.extra;
        if(d!=null && (d.equals(surface) || d.equals(a) || d.equals(b) || d.equals(c)))d=null;
        if(a==null){a=d;d=null;}
        else if(b==null){b=d;d=null;}
        else if(c==null){c=d;d=null;}
        if (a==null || a.equals(surface) || a.isEmpty()) return null;
        return new Match(prefix+a,b==null ? null : prefix+b,c==null ? null : prefix+c,d==null?null:prefix+d,false);
    }

    private static final String PUNCT="、。！？　";
    private static final String POST="はもにをがでとのへ";
    private static final String[] LONG={"からの","までは","から","まで","では","には","のは","でも","にも","への","とは","ではなく"};

    private static boolean japanese(String s) {
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if (!(c>='ぁ' && c<='ヿ') && !(c>='一' && c<='鿿') &&
                    PUNCT.indexOf(c)<0 && c!='々') return false;
        }
        return true;
    }

    private static boolean boundary(QwertyCorrection model,String prefix) {
        int n=prefix.length();
        if (n<2 || !japanese(prefix)) return false;
        char last=prefix.charAt(n-1);
        if (PUNCT.indexOf(last)>=0) return true;
        int stem=POST.indexOf(last)>=0 ? n-1 : -1;
        for(String part:LONG) if(prefix.endsWith(part)) { stem=n-part.length(); break; }
        if(stem<1) return false;
        char c=prefix.charAt(stem-1);
        if (c>='一' && c<='鿿') return true;
        int start=stem;
        while (start>0 && PUNCT.indexOf(prefix.charAt(start-1))<0) start--;
        return stem-start>=2 && model.knownReading(prefix.substring(start,stem));
    }

    // A live converter can change the number of visible characters. Only
    // use its boundaries if every segment matches both strings exactly.
    private static int mapped(String display,String full,List<String[]> parts,int cut) {
        if (parts==null || parts.size()<2 || parts.size()>64) return -1;
        int shown=0,source=0,bound=-1;
        for(String[] p:parts) {
            if(p==null || p.length<2 || p[0]==null || p[1]==null || p[0].isEmpty() ||
                    p[1].isEmpty() || !display.startsWith(p[0],shown) || !full.startsWith(p[1],source))
                return -1;
            shown+=p[0].length();
            source+=p[1].length();
            if(source==cut) bound=shown;
        }
        return shown==display.length() && source==full.length() ? bound : -1;
    }

    // A converted noun and its unfinished neighbour need not be separated
    // by a particle. Trust only a complete, unpicked segment mapping. Never
    // treat a kana count as an offset into the visible kanji string.
    static JapaneseTail convertedEnd(QwertyCorrection model,String display,String full,
                                     List<String[]> parts) {
        if(parts==null || parts.size()<2 || parts.size()>64 || display==null || full==null ||
                full.length()<5 || full.length()>64 || display.length()>64) return null;
        for(String[] p:parts) if(p==null || p.length<3 || !"0".equals(p[2])) return null;
        String input=parts.get(parts.size()-1)[1];
        if(input==null || input.isEmpty() || input.length()>28) return null;
        int source=full.length()-input.length();
        if(source<2) return null;
        int visible=mapped(display,full,parts,source);
        if(visible<1) return null;
        char last=display.charAt(visible-1);
        if(last<'一' || last>'鿿' || !japanese(display.substring(0,visible)) ||
                !japanese(full.substring(0,source))) return null;
        int kana=0;
        for(int i=0;i<input.length();i++) {
            char c=input.charAt(i), k=KeyErrors.narrow(c);
            if(c>='ぁ' && c<='ゖ') kana++;
            else if(!(k>='a' && k<='z') && !KeyErrors.digit(k) && c!='ー') return null;
        }
        // A recognised compound, a protected ending, a very short fragment
        // or a final segment already converted to kanji is not a typo hint.
        boolean keep=kana<2 || !display.endsWith(input) || !model.extraAllowed(input,null) ||
                model.knownReading(full) || model.protectedForm(full);
        return new JapaneseTail(model,display,full,visible,source,keep);
    }

    static JapaneseTail locate(QwertyCorrection model,String display,String full,
                               List<String[]> parts) {
        if(display==null || full==null || full.length()<5 || full.length()>64 ||
                display.length()>64 || model.knownReading(full) || model.protectedForm(full)) return null;
        // Only one candidate span is ever evaluated, even for a long sentence.
        JapaneseTail found=null;
        int count=0;
        for(int i=full.length()-1;i>=2 && full.length()-i<=28;i--) {
            char c=full.charAt(i);
            if(c>='ぁ' && c<='ゖ') count++;
            else {
                char k=KeyErrors.narrow(c);
                if (!(k>='a' && k<='z') && !KeyErrors.digit(k) && c!='ー') break;
            }
            if(count==0 || full.length()-i<3 || count==1 && full.length()-i<4) continue;
            char sep=full.charAt(i-1);
            if(PUNCT.indexOf(sep)<0 && POST.indexOf(sep)<0 && sep!='ら' && sep!='く') continue;
            String input=full.substring(i);
            int at=display.endsWith(input) ? display.length()-input.length() : mapped(display,full,parts,i);
            if(at<2 || at>=display.length() || display.charAt(at-1)!=sep) continue;
            String left=display.substring(0,at);
            if(!japanese(left) || !japanese(full.substring(0,i)) ||
                    !boundary(model,left) && !boundary(model,full.substring(0,i))) continue;
            boolean known=model.knownReading(input);
            // A second particle might be the first syllable of the next
            // word. Keep an exact suffix under either interpretation.
            if (known) return new JapaneseTail(model,display,full,at,i,true);
            if (found==null && model.extraAllowed(input,null))
                found=new JapaneseTail(model,display,full,at,i,false);
        }
        return found;
    }
}
