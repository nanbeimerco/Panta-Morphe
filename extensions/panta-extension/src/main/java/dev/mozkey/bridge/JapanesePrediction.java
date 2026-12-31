// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import dev.mozkey.bridge.meltype.DictionaryLoader;
import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shared read-only index. Scores only the open Japanese composition or a single glide. */
final class JapanesePrediction {
    static final int MAX = 32;
    private static final int FAR = 999;
    private final Map<Integer,List<Entry>> common = new HashMap<>();
    private final Map<Integer,List<Entry>> readings = new HashMap<>();
    private final String[] neighbors;

    static final class Entry {
        final String word, keys;
        final int letters, prior;
        Entry(String word, String keys, int prior) {
            this.word = word;
            this.keys = keys;
            this.prior = prior;
            this.letters = mask(keys);
        }
    }

    JapanesePrediction(Set<String> phrases, Set<String> everyday, DictionaryLoader data, String[] neighbors) {
        this.neighbors = neighbors;
        for (String word : new java.util.TreeSet<>(phrases)) index(word, everyday.contains(word) ? 0 : 2);
        for (String line : DictionaryLoader.dataLines(data.read("readings.txt"))) {
            int tab = line.indexOf('\t');
            String word = (tab < 0 ? line : line.substring(0, tab)).trim();
            if (word.length() >= 4 && !phrases.contains(word) && kana(word)) index(word, 7);
        }
    }

    private static boolean kana(String word) {
        for (int i = 0; i < word.length(); i++)
            if (word.charAt(i) < 'ぁ' || word.charAt(i) > 'ゖ') return false;
        return true;
    }

    private void index(String word, int prior) {
        String a = RomajiDetector.lettersForReading(word, false);
        String b = RomajiDetector.lettersForReading(word, true);
        add(word, a, prior);
        if (b != null && !b.equals(a)) add(word, b, prior);
    }

    private void add(String word, String keys, int prior) {
        if (keys == null || keys.length() > MAX || keys.length() < 4) return;
        int size = keys.length();
        Map<Integer,List<Entry>> map = prior < 6 ? common : readings;
        int id = prior < 6 ? size : group(size, keys);
        map.computeIfAbsent(id, ignored -> new ArrayList<>()).add(new Entry(word, keys, prior));
    }

    private static int group(int length, String keys) {
        return (length * 26 + keys.charAt(0) - 'a') * 26 + keys.charAt(1) - 'a';
    }

    void comparePaths(JapaneseGlide path) {
        for (List<Entry> entries : common.values()) path.compare(entries);
    }

    // Additional search is always tap-only. Check repeated horizontal offsets, longer
    // omissions and the number row without widening the auto-commit distance.
    QwertyCorrection.Match rescue(String keys, String compact, boolean number) {
        KeyErrors.Picks out = new KeyErrors.Picks();
        int[][] work = new int[3][MAX+1];
        rescue(keys,number,out,work);
        if (compact != null && !compact.equals(keys)) rescue(compact,number,out,work);
        // Both x and l introduce a small kana on a QWERTY keyboard.
        if (keys!=null && keys.indexOf('x')>=0) rescue(keys.replace('x','l'),number,out,work);
        return out.offer();
    }

    private void rescue(String keys, boolean number, KeyErrors.Picks out, int[][] work) {
        if (keys==null || keys.length()>MAX || keys.length()<(number ? 4 : 5)) return;
        int n=keys.length();
        int limit=number ? (n<6 ? 16 : 22) : (n<6 ? 30 : n<8 ? 27 : 32);
        for (int len=n; len<=Math.min(MAX,n+(number ? 1 : 4)); len++) {
            List<Entry> words=common.get(len);
            if (words==null) continue;
            for (Entry e:words) {
                if (!number && n<6 && e.prior!=0 && len!=n+1) continue;
                if (!number && len==n && n<7) continue;
                int cost=KeyErrors.gaps(keys,e.keys,neighbors,limit,work);
                if (!number && n<6 && e.prior!=0 && cost>18) continue;
                if (!number && len>=n+2) cost=Math.min(cost,KeyErrors.vowels(keys,e.keys));
                if (!number && cost>=KeyErrors.FAR && n==len) cost=KeyErrors.drift(keys,e.keys);
                if (cost>=KeyErrors.FAR || cost==0) continue;
                if (!number && cost>=24 && e.prior>0 &&
                        keys.charAt(0)!=e.keys.charAt(0) && keys.charAt(n-1)!=e.keys.charAt(len-1)) continue;
                out.add(e.word,cost + e.prior);
            }
        }
    }

    static int mask(String s) {
        int m = 0;
        for (int i = 0; i < s.length(); i++) m |= 1 << (s.charAt(i) - 'a');
        return m;
    }

    /** Weighted, bounded optimal-string-alignment distance. The three rows belong to this query. */
    static int distance(String in, String target, int limit, int[][] buf, String[] neighbors) {
        int n=in.length(),m=target.length(),diff=m-n;
        // At least 7 per deletion and 10 per insertion. A path with
        // I-D=diff can never leave this band and still meet the budget.
        if (diff*10>limit || -diff*7>limit) return FAR;
        int remove=(limit-10*diff)/17,add=diff+remove;
        int[] older=buf[0], previous=buf[1],row=buf[2];
        for (int j=0;j<=Math.min(m,add);j++) previous[j]=j*10;
        int prevMin=0;
        for(int i=1;i<=n;i++) {
            char x=in.charAt(i-1);
            String adjacent=neighbors[x-'a'];
            int extra=i>1 && x==in.charAt(i-2) ? 7 : 10;
            int low=Math.max(1,i-remove),high=Math.min(m,i+add);
            row[low-1]=i<=remove ? i*10 : FAR;
            if (i+add<=m) previous[high]=FAR;
            int minimum=row[low-1];
            for(int j=low;j<=high;j++) {
                char y=target.charAt(j-1);
                int sub=x==y ? 0 : adjacent.indexOf(y)>=0 ? 8 : FAR;
                int best=Math.min(previous[j-1]+sub,Math.min(previous[j]+extra,row[j-1]+10));
                if (i>=2 && j>=2 && x==target.charAt(j-2) && y==in.charAt(i-2))
                    best=Math.min(best,older[j-2]+7);
                minimum=Math.min(minimum,row[j]=best);
            }
            // A transposition can cross a row whose minimum alone is too high.
            if (minimum>limit && prevMin+7>limit) return FAR;
            prevMin=minimum;
            int[] tmp=older; older=previous; previous=row; row=tmp;
        }
        return previous[m]<=limit ? previous[m] : FAR;
    }

    private final class Query {
        final int[][] work = new int[3][MAX+1];
        Entry first, second;
        int score = FAR, next = FAR, edits = FAR;
        boolean prefix;

        void scan(String keys) {
            if (keys == null || keys.length() < 4 || keys.length() > MAX) return;
            int n = keys.length(), bits = mask(keys);
            int limit = n >= 10 ? 28 : n >= 6 ? 20 : 10;
            for (int len = Math.max(4,n-2); len <= Math.min(MAX,n+2); len++) {
                check(common.get(len), keys, bits, limit);
                if (n >= 6 && Math.abs(n-len) <= 1)
                    check(readings.get(group(len, keys)), keys, bits, 10);
            }
        }

        void check(List<Entry> words, String keys, int bits, int limit) {
            if (words == null) return;
            int maxChanges = limit / 8;
            for (Entry w : words) {
                if (Integer.bitCount(w.letters & ~bits) > maxChanges ||
                        Integer.bitCount(bits & ~w.letters) > maxChanges) continue;
                int distance = distance(keys, w.keys, limit, work,neighbors);
                if (distance > limit) continue;
                // A single arbitrary substitution also has an insert/delete alignment.
                // Exclude it when the mismatched keys have no common edge.
                if (distance >= 20 && keys.length() == w.keys.length()) {
                    int mismatches = 0;
                    for (int j=0; j<keys.length(); j++)
                        if (keys.charAt(j) != w.keys.charAt(j)) mismatches++;
                    if (mismatches <= 1) continue;
                }
                int rank = distance + w.prior;
                if (rank < score) {
                    if (first != null && !first.word.equals(w.word)) {
                        second = first;
                        next = score;
                    }
                    first = w;
                    score = rank;
                    edits = distance;
                    prefix = w.keys.startsWith(keys);
                } else if (rank < next && !first.word.equals(w.word)) {
                    second = w;
                    next = rank;
                }
            }
        }
    }

    // Distinct everyday readings can differ by a single kana, including a prefix
    // or a prolonged vowel. Missing that kana must not force the shorter wording.
    private static boolean oneKanaLonger(String shorter, String longer) {
        if (longer.length() != shorter.length() + 1) return false;
        int i = 0;
        while (i < shorter.length() && shorter.charAt(i) == longer.charAt(i)) i++;
        return longer.regionMatches(i + 1, shorter, i, shorter.length() - i);
    }

    QwertyCorrection.Match find(String keys, String compact) {
        Query q = new Query();
        q.scan(keys);
        if (compact != null && !compact.equals(keys)) q.scan(compact);
        // The same displayed じ can have been generated by ji or zi.
        if (keys.contains("ji")) q.scan(keys.replace("ji","zi"));
        if (compact != null && !compact.equals(keys) && compact.contains("ji"))
            q.scan(compact.replace("ji","zi"));
        Entry w = q.first;
        if (w == null || q.edits == 0 || q.score == q.next) return null;
        int length = Math.min(compact == null ? keys.length() : compact.length(), w.keys.length());
        boolean certain = w.prior < 6 && q.next - q.score >= (w.prior==0 ? 5 : 11) && !q.prefix &&
            ((q.edits <= 10 && length >= 6 && (w.prior == 0 || length >= 8)) ||
             (q.edits <= 18 && length >= 9));
        boolean longer = q.second != null && q.second.prior < 6 && q.next - q.score <= 12 &&
                         oneKanaLonger(w.word, q.second.word);
        String second = q.second != null && (longer || q.next-q.score <= (w.prior==0 ? 4 : 10))
            ? q.second.word : null;
        return new QwertyCorrection.Match(w.word, second, certain && !longer);
    }
}
