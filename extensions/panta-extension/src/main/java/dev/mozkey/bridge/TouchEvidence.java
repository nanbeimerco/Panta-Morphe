// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

/**
 * Up to three ambiguous edges in the open composition, a count and
 * bit masks for NN boundaries, repeated vowels and spelling classes.
 * No coordinates, text buffer, timestamps or disk state.
 * A hit is usable only when its position AND the source key agree with the IME.
 */
final class TouchEvidence {
    private final int[] position=new int[3];
    private final char[] source=new char[3], neighbor=new char[3];
    int length, count;
    private boolean overflow;
    private int nnVowels,consecutiveN,repeated,lastVowel,spelling,shape;

    // Distinguish equally pronounced alternatives (ti/chi, si/ci, la/xa,
    // hu/fu, zi/ji). Two category bits per position keep the alternatives
    // separate without storing a second copy of the key sequence.
    private static boolean alternate(char c) { return "lhczwn".indexOf(c)>=0; }
    private static boolean cluster(char c) { return "sywz".indexOf(c)>=0; }
    boolean hasLength() { return !overflow && length>=5 && length<=22; }
    boolean compatible(int at,char c) {
        return alternate(c)==((spelling&(1<<at))!=0) && cluster(c)==((shape&(1<<at))!=0) && agrees(at,c);
    }
    boolean compatible(String keys) {
        if (keys==null || length!=keys.length()) return false;
        for (int i=0;i<length;i++) if (!compatible(i,keys.charAt(i))) return false;
        return true;
    }

    void reset() {
        while (count>0) {
            int i=--count;
            position[i]=0;
            source[i]=neighbor[i]=0;
        }
        length=nnVowels=consecutiveN=repeated=lastVowel=spelling=shape=0;
        overflow=false;
    }

    void tap(char primary,char other) {
        if (length<0 || length>=RomanNet.LIMIT || RomanNet.ALPHABET.indexOf(primary)<0) {
            reset();
            length=-1;
            return;
        }
        if (alternate(primary)) spelling|=1<<length;
        if (cluster(primary)) shape|=1<<length;
        if (consecutiveN==2 && "aiueoy".indexOf(primary)>=0) nnVowels|=1<<length;
        consecutiveN=primary=='n' ? consecutiveN+1 : 0;
        int v=1+"aiueo".indexOf(primary);
        if (v>0 && v==lastVowel) repeated|=1<<length;
        lastVowel=v;
        if (other>='a' && other<='z' && other!=primary) {
            if (count==source.length) overflow=true;
            else {
                position[count]=length;
                source[count]=primary;
                neighbor[count++]=other;
            }
        }
        length++;
    }

    // Keep only aligned edge hints in the cancellable worker. Never retain
    // taps from a subsequent draft or a reference to the editor.
    TouchEvidence edges() {
        if (count==0 || overflow) return null;
        return snapshot();
    }

    TouchEvidence snapshot() {
        if (overflow || count==0 && !hasLength()) return null;
        TouchEvidence other=new TouchEvidence();
        other.count=count;
        other.length=length;
        other.spelling=spelling;
        other.shape=shape;
        System.arraycopy(position,0,other.position,0,count);
        System.arraycopy(source,0,other.source,0,count);
        System.arraycopy(neighbor,0,other.neighbor,0,count);
        return other;
    }

    // Too many competing boundaries to justify guessing a further error.
    boolean incomplete() { return overflow; }

    boolean agrees(int at,char c) {
        for (int i=0;i<count;i++) if (position[i]==at) return c==source[i];
        return true;
    }

    String restored(String keys) {
        if (keys==null || length!=keys.length()) return null;
        char[] result=keys.toCharArray();
        for (int j=0;j<count;j++) result[position[j]]=source[j];
        return new String(result);
    }

    // For centre taps only, the last word can use a class mask even if it
    // contains an alias absent from both built-in romanisation conventions.
    // No boundary or repeat from the prefix is copied in this case.
    TouchEvidence after(String prefix) {
        if (prefix==null || prefix.isEmpty() || count!=0 || overflow ||
                prefix.length()+5>length || length-prefix.length()>22 ||
                prefix.endsWith("n")) return null;
        for(int i=0;i<prefix.length();i++) if(!compatible(i,prefix.charAt(i))) return null;
        TouchEvidence right=new TouchEvidence();
        right.length=length-prefix.length();
        right.spelling=spelling>>>prefix.length();
        right.shape=shape>>>prefix.length();
        return right;
    }

    // An open, phonetic composition can include already converted
    // segments. Carry no observations from the converted prefix.
    TouchEvidence suffix(String all,int start) {
        if (overflow || all==null || all.length()!=length || start<=0 || start>=length ||
                count>0 && !matches(all) || nnVowels!=0 && !matchesN(all) ||
                repeated!=0 && !matchesRepeat(all)) return null;
        TouchEvidence right=new TouchEvidence();
        right.length=length-start;
        right.spelling=spelling>>>start;
        right.shape=shape>>>start;
        right.nnVowels=(nnVowels>>>start)&~3;
        right.repeated=(repeated>>>start)&~1;
        for(int j=0;j<count;j++) if(position[j]>=start) {
            int k=right.count++;
            right.position[k]=position[j]-start;
            right.source[k]=source[j];
            right.neighbor[k]=neighbor[j];
        }
        return right.active() ? right : null;
    }

    boolean active() { return count>0 || nnVowels!=0 || repeated!=0; }
    boolean repeatedVowel() { return repeated!=0; }
    boolean matchesRepeat(String keys) {
        if (repeated==0 || keys==null || keys.length()!=length) return false;
        int mask=0;
        for (int i=1;i<keys.length();i++)
            if (keys.charAt(i)==keys.charAt(i-1) && "aiueo".indexOf(keys.charAt(i))>=0) mask|=1<<i;
        return mask==repeated;
    }

    boolean ambiguousN() { return nnVowels!=0; }
    boolean matchesN(String keys) {
        if (nnVowels==0 || keys==null || keys.length()!=length) return false;
        int mask=0;
        for(int i=2;i<keys.length();i++)
            if (keys.charAt(i-1)=='n' && keys.charAt(i-2)=='n' && "aiueoy".indexOf(keys.charAt(i))>=0)
                mask|=1<<i;
        return mask==nnVowels;
    }

    // Coordinates in units of this key's width/height, with (0,0) at its centre.
    // The nearest other key is eligible only near the actual shared edge.
    static float proximity(float x,float y,float dx,float dy) {
        float span=dx*dx+dy*dy;
        if (span<.45f || span>2.35f) return Float.POSITIVE_INFINITY;
        float difference=span-2*(x*dx+y*dy);
        if (difference<-.25f || difference>.35f || x*x+y*y<.105f)
            return Float.POSITIVE_INFINITY;
        return difference;
    }

    boolean matches(String keys) {
        if (keys==null || length!=keys.length() || count==0) return false;
        for (int i=0;i<count;i++) if (keys.charAt(position[i])!=source[i]) return false;
        return true;
    }

    String change(String keys,int mask) {
        char[] result=keys.toCharArray();
        for (int j=0;j<count;j++) if ((mask&(1<<j))!=0) result[position[j]]=neighbor[j];
        return new String(result);
    }
}
