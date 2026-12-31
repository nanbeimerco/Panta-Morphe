package dev.mozkey.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import dev.mozkey.bridge.meltype.LanguageMemory;
import java.io.File;
import java.lang.reflect.Field;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

/** The settings' screens: the learned words, and that they open on older Androids. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h800dp-xhdpi")
public class SettingsScreensTest {
    private LanguageMemory memory;

    @Before public void setUp() throws Exception {
        memory = new LanguageMemory(File.createTempFile("learned", ".tsv"));
        setMemory(memory);
    }

    @After public void tearDown() throws Exception {
        setMemory(null);
    }

    private static void setMemory(LanguageMemory m) throws Exception {
        Field f = MeltypeBridge.class.getDeclaredField("memory");
        f.setAccessible(true);
        f.set(null, m);
    }

    static TextView find(View v, String s) {
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(s)) return (TextView) v;
        if (!(v instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            TextView t = find(((ViewGroup) v).getChildAt(i), s);
            if (t != null) return t;
        }
        return null;
    }

    static boolean shows(View v, String s) {
        return find(v, s) != null;
    }

    /** Taps what says [s], or the row it is in. */
    private static void tap(View root, String s) {
        View v = find(root, s);
        assertNotNull("no " + s, v);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        v.performClick();
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static View dialog() {
        Dialog d = ShadowDialog.getLatestDialog();
        assertTrue(d.isShowing());
        View v = d.getWindow().getDecorView();
        v.measure(View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.AT_MOST));
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
        return v;
    }

    @Test public void aLearnedWordIsDeletedAfterAQuestion() {
        memory.remember("mario", true, true, null);
        memory.remember("saga", false, true, null);
        SettingsActivity a = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        View root = a.getWindow().getDecorView();
        ShadowLooper.idleMainLooper(12, java.util.concurrent.TimeUnit.SECONDS);  // no dictionary here to wait for
        tap(root, "学習した日英の語を管理");
        View list = dialog();
        assertTrue(shows(list, "saga → 日本語"));
        tap(list, "mario → 英語");
        assertEquals(2, memory.count());  // not at the tap
        assertTrue(shows(dialog(), "「mario → 英語」を削除しますか？"));
        tap(dialog(), "キャンセル");
        assertEquals(2, memory.count());

        tap(root, "学習した日英の語を管理");
        tap(dialog(), "mario → 英語");
        tapButton("削除");
        assertEquals(1, memory.count());
        assertFalse(a.isFinishing());
        assertSame(root, a.getWindow().getDecorView());
        assertTrue(shows(root, "1 語を学習済み"));  // the same screen, where it was scrolled to

        tap(root, "学習した日英の語を管理");
        tap(dialog(), "すべて削除");
        assertEquals(1, memory.count());
        tapButton("削除");
        assertEquals(0, memory.count());
        assertTrue(shows(root, "学習した語はまだありません"));
        tap(root, "学習した日英の語を管理");
        assertTrue(shows(dialog(), "覚えた語はここに並びます"));
    }

    private static void tapButton(String s) {
        tapExactly(dialog(), s);
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static boolean tapExactly(View v, String s) {
        if (v instanceof TextView && ((TextView) v).getText().toString().equals(s)) return v.performClick();
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
                if (tapExactly(((ViewGroup) v).getChildAt(i), s)) return true;
            }
        }
        return false;
    }

    private static SettingsActivity home() {
        return Robolectric.buildActivity(SettingsActivity.class).setup().get();
    }

    private static View button(View root, String label) {
        View v = exactLabel(root, label);
        assertNotNull("no " + label, v);
        while (!v.hasOnClickListeners()) v = (View) v.getParent();
        return v;
    }

    private static void pick(View root, String label) {
        View v = button(root, label);
        assertTrue(label, v.isEnabled() && v.getVisibility() == View.VISIBLE);
        assertTrue(v.performClick());
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static SettingsActivity open(SettingsActivity from, String label) {
        pick(from.getWindow().getDecorView(), label);
        Intent launch = org.robolectric.Shadows.shadowOf(from).getNextStartedActivity();
        assertNotNull(launch);
        assertEquals(SettingsActivity.class.getName(), launch.getComponent().getClassName());
        return Robolectric.buildActivity(SettingsActivity.class, launch).setup().get();
    }

    private static SettingsActivity correction() {
        return open(home(), "打ち間違い補正");
    }

    @Test public void simpleModeAndAnUnknownPageUseTheMainMenu() {
        SettingsActivity a = home();
        Intent request = new Intent(a, SettingsActivity.class)
                .putExtra("dev.mozkey.bridge.inputPage", "other");
        View root = Robolectric.buildActivity(SettingsActivity.class, request).setup().get().getWindow().getDecorView();
        assertTrue(shows(root, "入力方式"));
        Settings.prefs(a).edit().putString(Settings.INPUT_MODE, Settings.MODE_SIMPLE).apply();
        request.putExtra("dev.mozkey.bridge.inputPage", "CORRECTION");
        View simple = Robolectric.buildActivity(SettingsActivity.class, request).setup().get().getWindow().getDecorView();
        assertTrue(shows(simple, "入力方式"));
        assertFalse(shows(simple, "打ち間違い補正"));
        assertFalse(shows(simple, "日本語（ローマ字）"));
    }

    @Test public void additionsAreOptInAndOpeningThePageWritesNothing() {
        android.content.SharedPreferences prefs=Settings.prefs(RuntimeEnvironment.getApplication());
        assertFalse(prefs.contains(Settings.ENTER));
        SettingsActivity a=home();
        assertFalse(prefs.contains(Settings.ENTER));
        java.util.Map<String,?> before=new java.util.HashMap<>(prefs.getAll());
        SettingsActivity c=open(a, "打ち間違い補正");
        open(c, "QWERTYの詳細");
        open(a, "グライド入力と削除");
        assertEquals(before,prefs.getAll());
        assertEquals("off",InputOptions.value(prefs,InputOptions.item(Settings.QWERTY_JA)));
        assertEquals("off",InputOptions.value(prefs,InputOptions.item(Settings.QWERTY_EN)));
        assertEquals("off",InputOptions.value(prefs,InputOptions.item(Settings.SWIPE_STEP)));
        assertEquals(0,LiveTyping.millis(a));
    }

    @Test public void qwertyModeCanBeChangedIndependently() {
        SettingsActivity a = correction();
        View root = a.getWindow().getDecorView();
        pick(root, "日本語（ローマ字）");
        assertTrue(shows(dialog(), "数字を文字に直すには候補を選びます"));
        pick(dialog(), "確定時に自動補正");
        pick(root, "英語");
        pick(dialog(), "オフ");
        assertEquals("off", Settings.string(a, Settings.QWERTY_EN, "suggest"));
        assertEquals("auto", Settings.string(a, Settings.QWERTY_JA, "suggest"));
    }

    @Test public void livePauseIsSeparateFromExistingSettings() {
        SettingsActivity a = open(correction(), "QWERTYの詳細");
        View root = a.getWindow().getDecorView();
        pick(root, "ライブ変換までの待ち時間");
        pick(dialog(), "0.65秒");
        assertEquals(650, LiveTyping.millis(a));
        pick(root, "ライブ変換までの待ち時間");
        pick(dialog(), "追加の待ち時間なし");
        assertEquals(0, LiveTyping.millis(a));
        assertFalse(button(root, "入力途中の読みを保つ").isEnabled());
        assertTrue(shows(root, "待ち時間を設定すると使えます"));
        pick(root, "ライブ変換までの待ち時間");
        pick(dialog(), "0.25秒");
        assertTrue(button(root, "入力途中の読みを保つ").isEnabled());
        assertTrue(Settings.on(Settings.prefs(a), Settings.QWERTY_KEEP_READING));
        assertFalse(Settings.prefs(a).contains("live_conversion_delay_msec"));
    }

    private static TextView exactLabel(View v,String value){
        if(v instanceof TextView && value.contentEquals(((TextView)v).getText()))return (TextView)v;
        if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){
            TextView child=exactLabel(((ViewGroup)v).getChildAt(i),value);
            if(child!=null)return child;
        }
        return null;
    }

    @Test public void changeJapaneseStrengthAndGlideFromSettings() {
        SettingsActivity page = correction();
        pick(page.getWindow().getDecorView(), "日本語（ローマ字）");
        pick(dialog(), "候補だけ表示");
        SettingsActivity a = open(page, "QWERTYの詳細");
        View root = a.getWindow().getDecorView();
        pick(root, "補正の処理量");
        pick(dialog(), "フル");
        assertTrue(QwertyInput.deepEnabled(a, false, false));
        pick(root, "補正の処理量");
        pick(dialog(), "超軽量");
        assertEquals("on", Settings.string(a, Settings.QWERTY_DEEP, "auto"));
        assertTrue(Settings.on(Settings.prefs(a), Settings.QWERTY_LITE));
        pick(root, "補正の処理量");
        pick(dialog(), "標準");
        assertFalse(Settings.on(Settings.prefs(a), Settings.QWERTY_LITE));
        assertFalse(QwertyInput.deepEnabled(a, false, true));
        pick(root, "前後の文字からミスを推定");
        assertFalse(Settings.bool(a, Settings.QWERTY_NET, true));
        pick(root, "日本語の補正を強化");
        assertFalse(Settings.bool(a, Settings.QWERTY_STRONG, true));
        assertFalse(button(root, "前後の文字からミスを推定").isEnabled());
        View gestures = open(home(), "グライド入力と削除").getWindow().getDecorView();
        pick(gestures, "日本語のグライド入力");
        pick(dialog(), "オフ");
        assertEquals(View.GONE, button(gestures, "指の動きで候補を追加").getVisibility());
        assertFalse(Glide.glideEnabled(a, true));
        pick(gestures, "日本語のグライド入力");
        pick(dialog(), "オン");
        assertTrue(Glide.glideEnabled(a, false));
        assertEquals(View.VISIBLE, button(gestures, "指の動きで候補を追加").getVisibility());
    }

    @Test public void phraseDeleteCanBeAdjustedFromTheLiveSettingsScreen() {
        SettingsActivity a = open(home(), "グライド入力と削除");
        View root = a.getWindow().getDecorView();
        assertFalse(Settings.on(Settings.prefs(a), Settings.SWIPE_DELETE));
        pick(root, "QWERTYのスワイプ距離");
        assertTrue(shows(root, "削除キーを左にスワイプして削除"));
        assertTrue(shows(dialog(), "すぐに消えます"));
        assertTrue(shows(dialog(), "戻した分だけ復元します"));
        pick(dialog(), "長め");
        pick(root, "QWERTYのスワイプ距離");
        pick(dialog(), "オフ");
        assertFalse(Settings.on(Settings.prefs(a), Settings.SWIPE_DELETE));
        assertEquals("wide", Settings.string(a, Settings.SWIPE_STEP, "normal"));
        pick(root, "QWERTYのスワイプ距離");
        pick(dialog(), "短め");
        assertTrue(Settings.on(Settings.prefs(a), Settings.SWIPE_DELETE));
        assertEquals("short", Settings.string(a, Settings.SWIPE_STEP, "normal"));
        assertEquals("follow", Settings.string(a, Settings.GLIDE_MODE, "follow"));
    }

    @Test public void thousandsOfLearnedWords() {
        for (int i = 0; i < 1500; i++) {
            memory.remember("w" + (char) ('a' + i / 676) + (char) ('a' + i / 26 % 26) + (char) ('a' + i % 26), true, true, null);
        }
        SettingsActivity a = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        tap(a.getWindow().getDecorView(), "学習した日英の語を管理");
        View d = dialog();
        ListView l = list(d);
        assertEquals(1500, l.getCount());
        assertTrue("" + l.getChildCount(), l.getChildCount() > 3 && l.getChildCount() < 40);
        TextView close = find(d, "閉じる");  // under the list, on the screen
        Rect r = new Rect();
        close.getDrawingRect(r);
        ((ViewGroup) d).offsetDescendantRectToMyCoords(close, r);
        assertTrue(r + " in " + d.getHeight(), r.bottom <= d.getHeight() && r.height() > 0);
    }

    private static ListView list(View v) {
        if (v instanceof ListView) return (ListView) v;
        if (!(v instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            ListView l = list(((ViewGroup) v).getChildAt(i));
            if (l != null) return l;
        }
        return null;
    }

    private void openAll() {
        ActivityController<SettingsActivity> s = Robolectric.buildActivity(SettingsActivity.class).setup();
        View root = s.get().getWindow().getDecorView();
        assertTrue(shows(root, "日本語入力"));
        tap(root, "キーの長押し");
        assertTrue(shows(dialog(), "キーの長押し"));
        ShadowDialog.getLatestDialog().dismiss();
        s.recreate().pause().stop().destroy();
        for (int screen : new int[] {TutorialActivity.HUB, TutorialActivity.WELCOME, 0}) {
            Intent i = new Intent(RuntimeEnvironment.getApplication(), TutorialActivity.class)
                .putExtra(TutorialActivity.SCREEN, screen);
            Robolectric.buildActivity(TutorialActivity.class, i).setup().pause().stop().destroy();
        }
    }

    /** Older than Android 10, whose own classes are not here: it has none of the newer calls either. */
    @Test @Config(sdk = 28) public void openOnAndroid9() {
        openAll();
    }

    @Test @Config(sdk = 30) public void openOnAndroid11() {
        openAll();
    }

    @Test public void openOnAndroid14() {
        openAll();
    }
}
