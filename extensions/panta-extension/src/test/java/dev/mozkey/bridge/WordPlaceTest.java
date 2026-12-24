package dev.mozkey.bridge;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Map;
import java.util.function.Function;
import org.junit.Test;

public class WordPlaceTest {
    private static final Function<String, String> KANA = Map.of("dorumagedonn", "どるまげどん",
        "kyouhai", "きょうはい", "yo", "よ", "hyoutenkan", "ひょうてんかん")::get;

    @Test public void japaneseUpToACapital() {
        assertArrayEquals(new String[] {"どるまげどん", "X"}, WordPlace.head("dorumagedonnX", KANA));
        assertArrayEquals(new String[] {"きょうはい", "OS"}, WordPlace.head("kyouhaiOS", KANA));
        for (String s : new String[] {"iOS", "eSIM", "dorumagedonn", "Rose", "iPhone", "X", "", "yoX", "どX"}) {
            assertNull(s, WordPlace.head(s, KANA));
        }
    }

    @Test public void readingOfASegment() {
        assertEquals("ひょうてんかん", WordPlace.reading("ひょうてんかん", KANA));
        assertEquals("ひょうてんかん", WordPlace.reading("hyoutenkan", KANA));
        assertEquals("どるまげどんX", WordPlace.reading("dorumagedonnX", KANA));
        assertEquals("どるまげどんX", WordPlace.reading("どるまげどんX", KANA));
        assertEquals("どるまげどん", WordPlace.kana("どるまげどんX"));
        assertEquals("", WordPlace.reading("Rose", KANA));
        assertEquals("", WordPlace.reading("3じ", KANA));
        assertEquals("", WordPlace.reading("", KANA));
    }

    private static void place(String value, String full, String reading, String word, String spec) {
        assertEquals(spec, WordPlace.spec(value, full, reading, word).replace('\n', '|').replace('\t', ':'));
    }

    @Test public void theRestStays() {
        place("票転換", "ひょうてんかん", "ひょうてんかん", "標点間", "K:ひょうてんかん:標点間");
        place("票転換を", "ひょうてんかんを", "ひょうてんかん", "標点間", "K:ひょうてんかん:標点間|K:を:を");
        place("お票転換", "おひょうてんかん", "ひょうてんかん", "標点間", "K:お:お|K:ひょうてんかん:標点間");
        place("票転換方法", "ひょうてんかんほうほう", "ひょうてんかん", "標点間", "K:ひょうてんかん:標点間|A:ほうほう");
        place("dorumagedonnX", "どるまげどんX", "どるまげどん", "ドルマゲドン", "K:どるまげどん:ドルマゲドン|K:X:X");
    }

    @Test public void theReadingCorrected() {
        place("標点間を", "ひょうてんあいだを", "ひょうてんかん", "標点間", "K:ひょうてんかん:標点間|K:を:を");
        // を kept in the reading: it is of the word.
        place("標点間を", "ひょうてんあいだを", "ひょうてんかんを", "標点間を", "K:ひょうてんかんを:標点間を");
        // Typed on: no particle was taken off.
        place("木の", "きの", "きのこ", "茸", "K:きのこ:茸");
        place("ドルマX", "どるまX", "どらま", "ドラマ", "K:どらま:ドラマ|K:X:X");
        place("Rose", "", "ろーず", "薔薇", "K:ろーず:薔薇");
    }
}
