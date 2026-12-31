// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.view.View;
import android.content.SharedPreferences;
import dev.mozkey.bridge.meltype.DictionaryLoader;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static dev.mozkey.bridge.CorrectionBenchmark.*;
import static dev.mozkey.bridge.TapCoachTest.press;
import static dev.mozkey.bridge.SettingsScreensTest.shows;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h760dp-mdpi",manifest=Config.NONE)
public class CorrectionBenchmarkTest {
    private static Timing time(int ms) {
        long[] t=new long[30];
        for (int i=0;i<30;i++) t[i]=(i<26?ms/2:i==26?ms:300)*1000000L;
        return new Timing(t);
    }

    @Test public void recommendsOnlyMeasuredLevelsWithTailBudget() {
        Result q=new Result();
        assertEquals(-1,q.recommendation());
        q.times[0]=time(49);
        assertEquals(0,q.recommendation());
        q.times[1]=time(35);
        assertEquals(1,q.recommendation());
        q.times[2]=time(36);
        assertEquals(1,q.recommendation());
        assertEquals(18000000L,q.times[2].median);
        assertEquals(36000000L,q.times[2].p90);
        q.times[2]=time(34);
        assertEquals(2,q.recommendation());
        q.times[1]=q.times[2]=null;
        assertTrue(q.summary().contains("グライド"));
    }

    @Test public void realCandidatePathsAndCancellation() throws Exception {
        QwertyCorrection model=QwertyCorrection.configured(DictionaryLoader.fromZipFile(new File(
                System.getProperty("qwerty.dict","../../patches/src/main/resources/panta/meltype/meltype_dict.zip"))),false,false);
        Result r=new Result();
            measure(r,model,true,()->true);
            assertEquals(-1,r.recommendation());
            measure(r,model,true,()->false);
            for (Timing time:r.times) {
                assertNotNull(r.note,time);
                assertTrue(time.p90>=time.median);
            }
            assertTrue(r.summary().contains("ms"));
        Result limited=new Result();
        measure(limited,model,false,()->false);
        assertNotNull(limited.times[1]);
        assertNull(limited.times[2]);
    }

    @Test public void tutorialOffersSeparateOptInWithoutChangingLearningOrCorrectionModes() {
        TutorialActivity a=Robolectric.buildActivity(TutorialActivity.class).setup().get();
        SharedPreferences p=Settings.prefs(a);
        try {
            p.edit().clear()
                    .putString(Settings.QWERTY_JA,"off").putBoolean(Settings.QWERTY_LITE,true).commit();
            View root=a.getWindow().getDecorView();
            Map<String,?> before=new HashMap<>(p.getAll());
            press(root,"補正の速さを測る");
            assertTrue(shows(root,"測定する"));
            Result q=new Result();
            q.times[0]=time(2);
            q.times[1]=time(9);
            q.times[2]=time(22);
            a.showScores(q);
            assertEquals(before,p.getAll());
            assertTrue(shows(root,"QWERTY のおすすめ　フル"));
            press(root,"QWERTY に適用");
            assertEquals("on",p.getString(Settings.QWERTY_DEEP,""));
            assertFalse(p.getBoolean(Settings.QWERTY_LITE,true));
            assertEquals("off",p.getString(Settings.QWERTY_JA,""));
            a.onBackPressed();
            assertTrue(shows(root,"補正の速さを測る"));
            a.show(TutorialActivity.FINISH);
            press(root,"補正の速さを測る");
            assertTrue(shows(root,"測定する"));
            press(root,"使い方に戻る");
            assertTrue(shows(root,"補正の速さを測る"));
        } finally {
            p.edit().clear().commit();
            a.finish();
        }
    }
}
