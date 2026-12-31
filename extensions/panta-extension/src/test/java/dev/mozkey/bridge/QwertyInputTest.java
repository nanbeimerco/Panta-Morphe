// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import static org.junit.Assert.*;
import static dev.mozkey.bridge.QwertyCorrection.Language.*;
import android.app.Activity;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.TextView;
import dev.mozkey.bridge.meltype.DictionaryLoader;
import dev.mozkey.bridge.meltype.RomajiDetector;
import java.util.Locale;
import java.io.File;
import java.lang.reflect.Field;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** Synthetic editors and keyboard views only. No device, app data or user dictionary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w400dp-h800dp-mdpi", manifest = Config.NONE)
public class QwertyInputTest {
    public static class Ime extends InputMethodService {
        EditorInfo info = normal();
        InputConnection active;
        Runnable reply;
        @Override public void onUpdateSelection(int os,int oe,int ns,int ne,int cs,int ce) {
            if (reply!=null) reply.run();
        }
        @Override public InputConnection getCurrentInputConnection() { return active; }
        @Override public EditorInfo getCurrentInputEditorInfo() { return info; }
    }
    private static EditorInfo normal() {
        EditorInfo e = new EditorInfo();
        e.packageName = "test.editor";
        e.inputType = InputType.TYPE_CLASS_TEXT;
        return e;
    }
    private static QwertyCorrection model;
    private Ime ime;
    private InputConnection ic;
    private BaseInputConnection editor;
    private Activity host;
    private View root;
    private FrameLayout keys;

    private static Field field(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name); f.setAccessible(true); return f;
    }

    @BeforeClass public static void dictionary() throws Exception {
        model = new QwertyCorrection(DictionaryLoader.fromZipFile(new File(System.getProperty(
            "qwerty.dict", "../../patches/src/main/resources/panta/meltype/meltype_dict.zip"))));
    }
    @Before public void start() throws Exception {
        ime = Robolectric.buildService(Ime.class).get();
        field(SegmentStrip.class, "service").set(null, ime);
        field(QwertyInput.class, "model").set(null, model);
        Settings.prefs(ime).edit().clear().putString(Settings.QWERTY_JA,"suggest")
                .putString(Settings.QWERTY_EN,"suggest").putString(Settings.QWERTY_PAUSE,"auto").commit();
        InputMode.forget();
        connection();
    }
    private void connection() {
        editor = new BaseInputConnection(new View(ime), true);
        ic = SoftCommit.wrap(editor);
        SoftCommit.fixSelection(0, 0, 0, 0, -1, -1);
    }
    @After public void close() throws Exception {
        SoftCommit.qwertyKey(null, false);
        ic.finishComposingText();
        if (host != null) host.finish();
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
        field(SoftCommit.class, "current").set(null, null);
        field(SoftCommit.class, "currentTarget").set(null, null);
        field(SegmentStrip.class, "service").set(null, null);
        // The IME keeps the last keyboard across editors. Don't let a later test
        // post renders to the strip of a finished synthetic keyboard.
        if (host != null) {
            for (String name : new String[]{"wrapper", "strip", "gboardView", "correctionRow"})
                field(SegmentStrip.class, name).set(null, null);
            for (String name : new String[]{"frame", "gboard", "sampleKey", "gesture", "overlay"})
                field(Glide.class, name).set(null, null);
        }
        field(QwertyInput.class, "model").set(null, null);
        Settings.prefs(ime).edit().clear().commit();
    }

    @Test public void liveDelayOverridesRemainTransientAndRespectLongerWait() {
        mode("live_conversion_delay_msec","1500");
        mode("live_conversion_min_key_length","3");
        Settings.prefs(ime).edit().putBoolean("use_zenz_strict_reading_preservation",false).commit();
        assertEquals(1500,LiveTyping.millis(ime));
        String cfg=Settings.liveText(ime,1500,true);
        assertTrue(cfg.contains("live_conversion_delay_msec=1500\n"));
        assertTrue(cfg.contains("live_conversion_min_key_length=3\n"));
        assertTrue(cfg.contains("use_zenz_strict_reading_preservation=true\n"));
        assertFalse(cfg.contains("use_zenz_strict_reading_preservation=false"));
        assertTrue(Settings.engineText(ime).contains("use_zenz_strict_reading_preservation=false\n"));
        mode(Settings.QWERTY_PAUSE,"0");
        LiveTyping.tap(ime);
        assertFalse(LiveTyping.active(ime));
        assertEquals(0,LiveTyping.millis(ime));
        assertEquals(175,LiveTyping.nextCadence(175,18));
        assertEquals(175,LiveTyping.nextCadence(175,1700));
        assertEquals(230,LiveTyping.nextCadence(175,340));
        assertTrue(LiveTyping.unfinished("にほんg"));
        assertTrue(LiveTyping.unfinished("にゅうｒｙ"));
        assertFalse(LiveTyping.unfinished("かくにn"));
        assertFalse(LiveTyping.unfinished("にほんご"));
    }

    @Test public void manualChoiceInvalidatesEarlierCallbacksAndRequiresReadingAndSurface(){
        LiveTyping.tap(ime);
        QwertyInput draft=new QwertyInput();
        draft.key(ime,JAPANESE,false,'n',(char)0);
        draft.compose(ime,"かくにn","かくにn",false);
        assertFalse(draft.awaitingChoice(ime,"かくにn",true));
        assertTrue(draft.sameNativeCommit("確認","確認\tかくにん\n"));
        assertTrue(draft.sameNativeCommit("書くにん","書く\tかく\nにん\tにん"));
        assertFalse(draft.sameNativeCommit("確認","確認\tかくしん"));
        assertFalse(draft.sameNativeCommit("確信","確認\tかくにん"));
        assertFalse(draft.sameNativeCommit("確認","確認\tかくにん\n余計"));
        assertFalse(draft.sameNativeCommit("確認","確認\tかくにん\tx"));
        assertFalse(draft.sameNativeCommit("確認",""));
    }

    @Test public void protectedStockSuggestionOnlyAppendsAndCannotAutoReplace() {
        mode(Settings.QWERTY_JA,"auto");
        LiveTyping.tap(ime);
        QwertyInput draft=new QwertyInput();
        draft.key(ime,JAPANESE,false,'u',(char)0);
        draft.compose(ime,"ありがとう","ありがとう",false);
        assertFalse(draft.stockOption(ime,"ありがとう","ありがと","arigatou\tありがたい"));
        assertFalse(draft.stockOption(ime,"ありがとう","ありがとう","malformed"));
        assertFalse(draft.stockOption(ime,"ありがとう","ありがとう","arigatou\tありがたい\tmore"));
        assertFalse(draft.stockOption(ime,"ありがとう","ありがとう","arigatou\t1234"));
        assertTrue(draft.stockOption(ime,"ありがとう","ありがとう","arigatou\tありがたい"));
        assertFalse(draft.choice().selected);
        assertEquals("ありがとう",draft.commit(ime,"ありがとう","ありがとう",true,false));
    }

    @Test public void explicitDraftIsFixedBeforePendingEngineChanges()throws Exception{
        keyboard(true,false);
        String shown=japaneseTaps("KONNIRIJA",false);
        LiveTyping.Ticket late=new LiveTyping.Ticket(ime);
        assertTrue(late.current(ime));
        tapVisibleForm("こんにちは");
        assertFalse(late.current(ime));
        SoftCommit.qwertyKey(null,true);
        assertTrue(ic.commitText(shown,1));
        assertEquals("こんにちは",text());
    }
    private void mode(String key, String value) { Settings.prefs(ime).edit().putString(key, value).commit(); }
    private void type(QwertyCorrection.Language lang, String... drafts) {
        for (String draft : drafts) {
            SoftCommit.qwertyKey(lang, false);
            assertTrue(ic.setComposingText(draft, 1));
        }
    }
    private void space(String s) {
        SoftCommit.qwertyKey(null, true);
        ic.commitText(s, 1);
        ic.commitText(" ", 1);
    }

    @Test public void englishMultipleMistakesAreManualAndKeepTitleCase() throws Exception {
        keyboard(false,false);
        mode(Settings.QWERTY_EN,"auto");
        for (String[] pair:new String[][]{{"Kryboarf","Keyboard"},{"kyboarf","keyboard"},
                {"seettings","settings"},{"jeklo","hello"}}) {
            String raw=pair[0];
            for (int i=1;i<=raw.length();i++) type(ENGLISH,raw.substring(0,i));
            QwertyInput.Choice chip=SoftCommit.qwertyChoice();
            assertNotNull(raw,chip);
            assertEquals(pair[1],chip.replacement);
            assertFalse(chip.selected);
            assertEquals(raw,text());
            boolean select=!"seettings".equals(raw);
            if (select) tapVisibleForm(pair[1]);
            space(raw);
            assertEquals((select?pair[1]:raw)+" ",text());
            connection();
        }
        mode(Settings.QWERTY_EN,"off");
        type(ENGLISH,"kryboarf");
        assertNull(SoftCommit.qwertyChoice());
        space("kryboarf");
        assertEquals("kryboarf ",text());
    }

    @Test public void englishPrefixesAndTechnicalCompoundsAreLeftIntact() {
        for (String s:new String[]{"Gboard","gboard","SwiftKey","swiftkey","GitHub","UIUX",
                "OpenAI","Pixel10Pro","kotlin","docker","application","developmen","keyboar",
                "https://keyboard.invalid","id_example","tcp1234","typescript","fooBar"})
            assertNull(s,model.suggest(ENGLISH,s));
    }

    @Test public void englishAutoIsDeferredUntilSpaceAndPreservesCase() {
        mode(Settings.QWERTY_EN, "auto");
        type(ENGLISH, "H", "He", "Hel", "Hell", "Hellp");
        assertEquals("Hellp", text());
        assertEquals("Hello", SoftCommit.qwertyChoice().replacement);
        space("Hellp");
        assertEquals("Hello ", text());
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void tiesAndWeakMatchesNeverAutoCommit() {
        mode(Settings.QWERTY_EN, "auto");
        for (String s : new String[]{"wajt", "tedt", "senf"}) assertNull(s, model.suggest(ENGLISH,s));
        type(ENGLISH, "helo");
        assertFalse(SoftCommit.qwertyChoice().selected);
        space("helo");
        assertEquals("helo ", text());
    }

    @Test public void typingFurtherCancelsTheOldCandidate() {
        mode(Settings.QWERTY_EN, "auto");
        type(ENGLISH, "wrold");
        assertTrue(SoftCommit.qwertyChoice().selected);
        type(ENGLISH, "wrold2");
        assertNull(SoftCommit.qwertyChoice());
        space("wrold2");
        assertEquals("wrold2 ", text());
    }
    @Test public void sameWordCorrectedWithTextAttributeAndPunctuation() {
        mode(Settings.QWERTY_EN, "auto");
        SoftCommit.qwertyKey(ENGLISH, false);
        ic.setComposingText("wrold", 1, null);
        ic.commitText("wrold!", 1, null);
        assertEquals("world!", text());
    }
    @Test public void realWordNotReplacedAndAmbiguousOrPrivateInputNotSuggested() {
        for (String word : new String[]{"form", "from", "their", "the", "NASA", "iPhone", "xx@example.com",
                 "github.com", "https://wrold", "a1b2", "x", "ok", "A_B", "abc-xyz", "help", "hello", "👍"})
            assertNull(word, model.suggest(ENGLISH, word));
        for (String word : new String[]{"ありがとう", "おはよう", "こんにちは", "こんにちは。", "日本語", "hello", "おk1", "ABC"})
            assertNull(word, model.suggest(JAPANESE, word));
        assertNull(model.suggest(ENGLISH, "ありがとい"));
    }
    @Test public void japaneseNeighborsTranspositionAndLostVowel() {
        assertEquals("ありがとう", model.suggest(JAPANESE, "ありがｔぷ").value);
        assertEquals("ありがとう", model.suggest(JAPANESE, "ありがつお").value);
        assertEquals("できること", model.suggest(JAPANESE, "できrこと").value);
        assertEquals("おはよう", model.suggest(JAPANESE, "おはよい").value);
        mode(Settings.QWERTY_JA, "auto");
        type(JAPANESE, "あ", "あり", "ありが", "ありがつ", "ありがつお");
        assertEquals("ありがつお", text());
        SoftCommit.qwertyKey(null, true);
        ic.finishComposingText();
        assertEquals("ありがとう", text());
    }
    @Test public void gboardExplicitCandidateTakesPriority() {
        mode(Settings.QWERTY_JA, "auto");
        type(JAPANESE, "ありがつお");
        ic.commitText("有難う", 1);
        assertEquals("有難う", text());
    }
    @Test public void liveKanjiIsNeverRewrittenAutomatically() {
        mode(Settings.QWERTY_JA, "auto");
        type(JAPANESE, "日本ふぉ");
        SoftCommit.qwertyReading("日本ふぉ", "にほんふぉ");
        assertFalse(SoftCommit.qwertyChoice().selected);
        space("日本ふぉ");
        assertEquals("日本ふぉ\u3000", text()); // original Panta Japanese spacing
    }
    @Test public void userCanKeepOriginalDespiteAuto() {
        mode(Settings.QWERTY_EN, "auto");
        type(ENGLISH, "teh");
        QwertyInput.Choice choice = SoftCommit.qwertyChoice();
        assertTrue(choice.selected);
        assertTrue(SoftCommit.qwertySelect(choice, false));
        space("teh");
        assertEquals("teh ", text());
    }
    @Test public void userSelectionIsNotAppliedToLongerOrNewWord() {
        type(ENGLISH, "teh");
        QwertyInput.Choice old = SoftCommit.qwertyChoice();
        assertTrue(SoftCommit.qwertySelect(old, true));
        type(ENGLISH, "tehran");
        assertFalse(SoftCommit.qwertySelect(old, true));
        space("tehran");
        assertEquals("tehran ", text());
    }
    @Test public void noAutoOnFocusLossChangedFieldOrPlainPaste() {
        mode(Settings.QWERTY_EN, "auto");
        type(ENGLISH, "teh");
        ic.finishComposingText();
        assertEquals("teh", text());
        connection();
        type(ENGLISH, "teh");
        ime.info = normal();
        space("teh");
        assertEquals("teh ", text());
        connection();
        ic.commitText("wrold ", 1);
        assertEquals("wrold ", text());
    }
    @Test public void separateSettingsAndDisableBeforeCommit() {
        mode(Settings.QWERTY_EN, "off");
        type(ENGLISH, "teh");
        assertNull(SoftCommit.qwertyChoice());
        connection();
        type(JAPANESE, "ありがつお");
        assertFalse(SoftCommit.qwertyChoice().selected);
        SoftCommit.qwertySelect(SoftCommit.qwertyChoice(), true);
        mode(Settings.QWERTY_JA, "off");
        space("ありがつお");
        assertEquals("ありがつお\u3000", text());
    }
    @Test public void cursorMovementInvalidatesASelectedCorrection() {
        type(ENGLISH, "wrold");
        assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(), true));
        ic.setSelection(2, 2);
        assertNull(SoftCommit.qwertyChoice());
        ic.finishComposingText();
        assertEquals("wrold", text());
    }

    @Test public void changingOnlyTheEnglishModeDoesNotEnableJapaneseAuto() {
        mode(Settings.QWERTY_EN, "auto");
        type(JAPANESE, "おはよい");
        space("おはよい");
        assertEquals("おはよい\u3000", text());
    }

    static final class SoftKeyView extends View {
        SoftKeyView(Activity a, String name) { super(a); setContentDescription(name); }
    }
    private void addKey(String label, int x, int y, int width) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, 46);
        lp.leftMargin = x; lp.topMargin = y;
        keys.addView(new SoftKeyView(host, label), lp);
    }
    private void keyboard(boolean japanese, boolean twelve) throws Exception {
        keyboard(japanese,twelve,false);
    }
    private void keyboard(boolean japanese, boolean twelve, boolean numbers) throws Exception {
        host = Robolectric.buildActivity(Activity.class).setup().get();
        keys = new FrameLayout(host);
        String[] rows = twelve ? new String[]{"あかさ", "たなは", "まやら", "わ、。"} :
            new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        for (int y = 0; y < rows.length; y++)
            for (int x = 0; x < rows[y].length(); x++)
                addKey(rows[y].substring(x, x+1), x * 39, 500 + y * 48, 38);
        addKey(japanese ? "アルファベット入力キーボード" : "かな入力キーボード", 0, 700, 48);
        addKey("スペース", 100, 700, 160);
        if (numbers) for (int i=0; i<10; i++) addKey(KeyErrors.NUMBERS.substring(i,i+1),39*i,452,38);
        root = SegmentStrip.wrap(ime, keys);
        host.setContentView(root, new ViewGroup.LayoutParams(400,800));
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        root.layout(0,0,400,800);
        assertTrue(root instanceof Glide.Frame);
        InputMethodService.Insets in = new InputMethodService.Insets();
        in.contentTopInsets = 440; in.visibleTopInsets = 440;
        SegmentStrip.fixInsets(ime, in);
    }
    private void key(int x, int y) {
        for (int a : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent ev = MotionEvent.obtain(10, 11+a, a, x, y, 0);
            root.dispatchTouchEvent(ev);
            ev.recycle();
        }
    }

    @Test public void realKeyboardFrameChoiceButtonAndCommit() throws Exception {
        keyboard(false, false);
        key(60,520);
        ic.setComposingText("wrold",1);
        ShadowLooper.idleMainLooper();
        QwertyInput.Choice c = SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertFalse(c.selected);
        TextView button = SettingsScreensTest.find(root, "world");
        assertNotNull(button);
        assertTrue(button.isShown());
        assertTrue(button.performClick());
        assertTrue(SoftCommit.qwertyChoice().selected);
        key(140,720);
        ic.finishComposingText();
        ic.commitText(" ",1);
        assertEquals("world ", text());
    }
    @Test public void actualTapOnSuggestionAfterFiveKeys() throws Exception {
        keyboard(false, false);
        String word = "wrold";
        String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
        for (int i = 0; i < word.length(); i++) {
            int row = 0;
            while (rows[row].indexOf(word.charAt(i)) < 0) row++;
            key(39 * rows[row].indexOf(word.charAt(i)) + 19, 520 + 48 * row);
            // Simulate the successive compositions sent by the host IME.
            ic.setComposingText(word.substring(0, i + 1), 1);
            ShadowLooper.idleMainLooper(80, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(word, text());
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        root.layout(0,0,400,800);
        TextView button = SettingsScreensTest.find(root, "world");
        assertNotNull(button);
        int[] at = new int[2], origin = new int[2];
        button.getLocationInWindow(at);
        root.getLocationInWindow(origin);
        int x = at[0] - origin[0] + button.getWidth()/2;
        int y = at[1] - origin[1] + button.getHeight()/2;
        assertTrue(SegmentStrip.onStrip(x, y));
        key(x, y);
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertTrue(SoftCommit.qwertyChoice().selected);
        assertEquals(word, text());
        key(140,720);
        ic.commitText(word, 1);
        ic.commitText(" ", 1);
        assertEquals("world ", text());
    }
    @Test public void romajiLayoutSpaceAndNoDoubleInsert() throws Exception {
        keyboard(true, false);
        mode(Settings.QWERTY_JA, "auto");
        key(60,520);
        ic.setComposingText("おはよい",1);
        ShadowLooper.idleMainLooper();
        assertTrue(SoftCommit.qwertyChoice().selected);
        key(140,720);
        ic.commitText("おはよい",1);
        assertEquals("おはよう", text());
    }

    // The touch actually has to land on a child of Glide.Frame. Only the host's
    // composition callback is simulated here, including the kana for o-h-a-y-o-u.
    private void compareEdge(boolean japanese, int offset, boolean suggest, String lastKey,
                             String beforeCommit, String offer, String afterCommit) throws Exception {
        keyboard(japanese, false);
        mode(japanese ? Settings.QWERTY_JA : Settings.QWERTY_EN, suggest ? "suggest" : "auto");
        StringBuilder taps = new StringBuilder();
        String prefix = japanese ? "ohayo" : "hell";
        String[] partials = {"お", "おh", "おは", "おはy", "おはよ"};
        for (int index = 0; index < keys.getChildCount(); index++) {
            View v = keys.getChildAt(index);
            String label = v.getContentDescription().toString();
            if (label.length() != 1) continue;
            v.setOnClickListener(clicked -> {
                taps.append(label);
                String draft = taps.toString();
                if (japanese) {
                    if (taps.length() <= partials.length) draft = partials[taps.length() - 1];
                    else if (draft.equals("ohayou")) draft = "おはよう";
                    else if (draft.equals("ohayoi")) draft = "おはよい";
                    else fail("unexpected key target " + draft);
                }
                assertTrue(ic.setComposingText(draft, 1));
            });
        }
        for (int i = 0; i < prefix.length(); i++) {
            int slot = "qwertyuiopasdfghjklzxcvbnm".indexOf(prefix.charAt(i));
            View v = keys.getChildAt(slot);
            key(v.getLeft() + v.getWidth() / 2, v.getTop() + v.getHeight() / 2);
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        assertEquals(prefix, taps.toString());
        View target = keys.getChildAt("qwertyuiop".indexOf(japanese ? 'u' : 'o'));
        key(target.getLeft() + offset, target.getTop() + target.getHeight() / 2);
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(prefix + lastKey, taps.toString());
        assertEquals(beforeCommit, text());
        QwertyInput.Choice c = SoftCommit.qwertyChoice();
        View bar = (View) field(SegmentStrip.class, "correctionRow").get(null);
        if (offer == null) {
            assertNull(c);
            assertFalse(bar.isShown());
        } else {
            assertEquals(offer, c.replacement);
            assertEquals(!suggest, c.selected);
            assertTrue(bar.isShown());
            assertTrue(SettingsScreensTest.find(bar, beforeCommit).isShown());
            assertTrue(SettingsScreensTest.find(bar, offer).isShown());
            assertEquals(beforeCommit, text());
        }
        key(140,720);
        ic.commitText(beforeCommit, 1);
        ic.commitText(" ", 1);
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(afterCommit, text());
        assertFalse(bar.isShown());
        assertNull(SoftCommit.qwertyChoice());
    }

    // Width 38, pitch 39: x=37 is the last pixel of O, x=39 the first of P.
    @Test public void englishCenter() throws Exception {
        compareEdge(false, 19, false, "o", "hello", null, "hello ");
    }
    @Test public void englishInsideRightEdge() throws Exception {
        compareEdge(false, 37, false, "o", "hello", null, "hello ");
    }
    @Test public void englishJustAcrossEdge() throws Exception {
        compareEdge(false, 39, false, "p", "hellp", "hello", "hello ");
    }
    @Test public void englishNeighborCenterSameCorrection() throws Exception {
        compareEdge(false, 58, false, "p", "hellp", "hello", "hello ");
    }
    @Test public void englishEdgeSuggestionDoesNotReplace() throws Exception {
        compareEdge(false, 39, true, "p", "hellp", "hello", "hellp ");
    }
    @Test public void japaneseCenter() throws Exception {
        compareEdge(true, 19, false, "u", "おはよう", null, "おはよう\u3000");
    }
    @Test public void japaneseInsideRightEdge() throws Exception {
        compareEdge(true, 37, false, "u", "おはよう", null, "おはよう\u3000");
    }
    @Test public void japaneseJustAcrossEdge() throws Exception {
        compareEdge(true, 39, false, "i", "おはよい", "おはよう", "おはよう\u3000");
    }
    @Test public void japaneseEdgeSuggestionDoesNotReplace() throws Exception {
        compareEdge(true, 39, true, "i", "おはよい", "おはよう", "おはよい\u3000");
    }

    private static String japaneseDraft(String raw, boolean fragment) {
        RomajiDetector r = new RomajiDetector();
        if (fragment) {
            // Key labels in these fixtures are capitalised. Kana mode emits lowercase
            // letters for an incomplete syllable, including one in the middle of a word.
            RomajiDetector.TokenizedInput input = r.tokenize(raw.toLowerCase(Locale.ROOT), false);
            StringBuilder b = new StringBuilder();
            for (RomajiDetector.CompositionUnit item : input.units) b.append(item.kana);
            return b.append(input.pending.toLowerCase(Locale.ROOT)).toString();
        }
        RomajiDetector.RomajiAnalysis a = r.analyze(raw.toLowerCase(Locale.ROOT));
        assertTrue("valid kana in fixture", a.isValid);
        return a.kana + a.partial;
    }

    // Uppercase in a test case specifies key labels. Only kana-mode compositions
    // are supplied by the synthetic host, never a copy of the test's raw key string.
    private String japaneseTaps(String labels, boolean fragment) throws Exception {
        StringBuilder typed = new StringBuilder();
        for (int i = 0; i < 26; ++i) {
            View v = keys.getChildAt(i);
            v.setOnClickListener(k -> {
                typed.append(k.getContentDescription().toString().toUpperCase(Locale.ROOT));
                assertTrue(ic.setComposingText(japaneseDraft(typed.toString(), fragment), 1));
            });
        }
        for (char c : labels.toCharArray()) {
            View v = keys.getChildAt("QWERTYUIOPASDFGHJKLZXCVBNM".indexOf(c));
            key(v.getLeft() + v.getWidth()/2, v.getTop() + v.getHeight()/2);
            ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        assertEquals(labels, typed.toString());
        assertEquals(japaneseDraft(labels, fragment), text());
        return text();
    }

    private String edgeTaps(boolean japanese,String keysIn,String directions) {
        StringBuilder typed=new StringBuilder();
        assertEquals(keysIn.length(),directions.length());
        for(int i=0;i<26;i++) keys.getChildAt(i).setOnClickListener(k -> {
            typed.append(k.getContentDescription().toString());
            assertTrue(ic.setComposingText(japanese ? japaneseDraft(typed.toString(),true) : typed.toString(),1));
        });
        for(int i=0;i<keysIn.length();i++) {
            View v=keys.getChildAt("qwertyuiopasdfghjklzxcvbnm".indexOf(keysIn.charAt(i)));
            int edge=directions.charAt(i)=='<' ? 1 : directions.charAt(i)=='>' ? v.getWidth()-2 : v.getWidth()/2;
            key(v.getLeft()+edge,v.getTop()+v.getHeight()/2);
            ShadowLooper.idleMainLooper(65,java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        assertEquals(keysIn,typed.toString());
        return text();
    }

    @Test public void edgeIsEvidenceOnlyAndOriginalCommitsInAuto() throws Exception {
        keyboard(false,false);
        mode(Settings.QWERTY_EN,"auto");
        String shown=edgeTaps(false,"sest","..<.");
        assertEquals("sest",shown);
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertEquals("seat",c.replacement);
        assertFalse(c.selected);
        key(140,720);
        ic.commitText(shown,1);
        assertEquals("sest",text());
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void middleAndDisabledEdgeDoNotResolveAnAmbiguousTap() throws Exception {
        keyboard(false,false);
        assertEquals("sest",edgeTaps(false,"sest","...."));
        assertNull(SoftCommit.qwertyChoice());
        SoftCommit.qwertyKey(null,false);
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,false).commit();
        assertEquals("sest",edgeTaps(false,"sest","..<."));
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void typingWithTwoEdgesInRomajiDisplaysTapOnlyChoice() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        String shown=edgeTaps(true,"gesohesi","....<..>");
        assertEquals("げそへし",shown);
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertEquals("げそげそ",c.replacement);
        assertFalse(c.selected);
        tapVisibleForm("げそげそ");
        assertEquals(shown,text());
        finishJapanese(shown,"げそげそ");
    }

    @Test public void missingKeyAndEdgeUseTheSameOfferedWordAsTheChip() throws Exception {
        keyboard(true,false);
        String shown=edgeTaps(true,"otoarihiiku",".......>...");
        assertEquals("おとありひいく",shown);
        assertNotNull(SoftCommit.qwertyChoice());
        tapVisibleForm("おとまりほいく");
        finishJapanese(shown,"おとまりほいく");
    }

    @Test public void edgeWithAdditionalMistakesUsesManualSlotOnly() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"off");
        for (String[] row:new String[][]{{"htiikumei","...>.....","ひとくめい"},
                {"aukitonn",">.......","すいとん"},{"goouritsukonn",">............","ほうりつこん"},
                {"sjimoyashili",".<........<.","しもやしき"},
                {"aodaleito","....<..<.","あおだけいろ"},
                {"anganaki","....>...","ながまき"}}) {
            connection();
            String shown=edgeTaps(true,row[0],row[1]);
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(shown,c);
            assertFalse(c.selected);
            assertTrue(shown+" -> "+c.replacement+" "+c.alternative,
                    row[2].equals(c.replacement) || row[2].equals(c.alternative));
            if (row[0].equals("anganaki")) {
                assertEquals("ながなき",c.replacement);
                assertEquals(row[2],c.alternative);
            }
            assertEquals(shown,text());
            if (row[0].equals("goouritsukonn")) finishJapanese(shown,shown);
            else {
                tapVisibleForm(row[2]);
                assertEquals(shown,text());
                finishJapanese(shown,row[2]);
            }
        }
    }

    @Test public void recoverAlternativeSpellingFromCentresWithoutAutoCommit() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"off");
        for(String[] row:new String[][]{{"kentiusagyou","けんとうさぎょう"},
                {"awadaci","あわだち"},{"monomrsi","ものもらい"},{"gyolasu","ぎょかす"},
                {"shirabedsu","しらべだす"},{"miqtsukeru","みをつける"},{"loyekitsi","こてきたい"}}) {
            connection();
            String shown=edgeTaps(true,row[0],"......................".substring(0,row[0].length()));
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(row[0]+" "+shown,c);
            assertFalse(c.selected);
            assertTrue(row[0]+" "+c.replacement+"/"+c.alternative,
                    row[1].equals(c.replacement) || row[1].equals(c.alternative));
            assertEquals(shown,text());
            if (row[0].equals("gyolasu")) finishJapanese(shown,shown);
            else {
                tapVisibleForm(row[1]);
                assertEquals(shown,text());
                finishJapanese(shown,row[1]);
            }
        }
    }

    @Test public void aliasOnlyFromMatchingUnfinishedComposition() throws Exception {
        String keys="kentiusagyou";
        TouchEvidence taps=new TouchEvidence();
        for(char c:keys.toCharArray()) taps.tap(c,(char)0);
        TouchEvidence copy=taps.snapshot();
        assertNull(taps.edges());
        taps.reset();
        assertNull(taps.snapshot());
        assertTrue(copy.compatible(keys));
        String text=japaneseDraft(keys,true),normal=RomajiDetector.lettersForReading(text,false);
        TouchModel model=new TouchModel();
        assertEquals(keys,model.spelling(text,copy,normal));
        assertNull(model.spelling(text+"は",copy,normal));
        assertNull(model.spelling(text,copy,keys));
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        for(String pref:new String[]{Settings.QWERTY_TOUCH,Settings.QWERTY_NET,Settings.QWERTY_STRONG,Settings.QWERTY_LITE}) {
            connection();
            boolean lite=Settings.QWERTY_LITE.equals(pref);
            Settings.prefs(ime).edit().putBoolean(pref,lite).commit();
            String shown=edgeTaps(true,keys,"............");
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            if (lite) {
                // The 96-wide student also consumes matching key spellings.
                assertNotNull(c);
                assertFalse(c.selected);
                assertTrue("けんとうさぎょう".equals(c.replacement) || "けんとうさぎょう".equals(c.alternative));
            } else {
                assertTrue(pref,c==null || !"けんとうさぎょう".equals(c.replacement) && !"けんとうさぎょう".equals(c.alternative));
            }
            finishJapanese(shown,shown);
            Settings.prefs(ime).edit().putBoolean(pref,!lite).commit();
        }
    }

    @Test public void doubleConsonantsAndRareSpellingsAreReplayedExactly() {
        TouchModel engine=new TouchModel();
        for(String keys:new String[]{"tchitousgi","kyouikulai","buyuuxetsurinn","seiyiujakyanagi",
                "hatsunsi","kkkadokusenb","sekkkendai","tsuuitu","senwuku"}) {
            String typed=japaneseDraft(keys,true);
            String canonical=RomajiDetector.lettersForReading(typed,false);
            TouchEvidence t=new TouchEvidence();
            for(char ch:keys.toCharArray())t.tap(ch,(char)0);
            TouchEvidence saved=t.snapshot();
            t.reset();
            assertTrue(saved.compatible(keys));
            assertEquals(keys,keys,engine.spelling(typed,saved,canonical));
            assertNull(engine.spelling(typed+"を",saved,canonical));
            assertNull(t.snapshot());
        }
    }

    @Test public void aliasRequiresRoundTripAndCompetingEdgesAreBounded() {
        TouchModel engine=new TouchModel();
        for (String[] pair:new String[][]{{"jihushou","..b....."},{"kaikluba","....o..."},
                {"sjimoyashili",".h........k."},{"aodaleito","....k..r."}}) {
            TouchEvidence taps=new TouchEvidence();
            for(int i=0;i<pair[0].length();i++) {
                char next=pair[1].charAt(i);
                taps.tap(pair[0].charAt(i),next=='.'?(char)0:next);
            }
            String text=japaneseDraft(pair[0],true);
            String a=RomajiDetector.lettersForReading(text,false);
            String b=RomajiDetector.lettersForReading(text,true);
            assertEquals(pair[0],engine.align(text,taps,a,b));
            assertNull(engine.align(text+"ね",taps,a,b));
            assertNull(engine.align("メール@example.org",taps,a,b));
        }
        TouchEvidence competing=new TouchEvidence();
        for(char c:"aaaaa".toCharArray()) competing.tap(c,'s');
        assertTrue(competing.incomplete());
        assertNull(competing.edges());
        competing.reset();
        competing.tap('a','s');
        assertFalse(competing.incomplete());
        assertNotNull(competing.edges());
    }

    @Test public void delayedEdgeDoesNotCrossSettingsOrMoveToAnotherWord() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"off");
        for(int test=0;test<5;test++) {
            Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,test!=1)
                    .putBoolean(Settings.QWERTY_LITE,test==2).commit();
            connection();
            String shown=edgeTaps(true,"htiikumei",test==0 ? "........." : "...>.....");
            if(test==3) Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,false).commit();
            if(test==4) Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_LITE,true).commit();
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            if (test==0 || test==2) {
                // The centre path now recognises ti even though the IME's
                // ordinary reverse mapping spells ち as chi. No edge is needed.
                assertNotNull(c);
                assertFalse(c.selected);
                assertTrue("ひとくめい".equals(c.replacement) || "ひとくめい".equals(c.alternative));
            } else if (c!=null) {
                assertFalse("case "+test,c.selected);
                assertNotEquals("case "+test,"ひとくめい",c.replacement);
                assertNotEquals("ひとくめい",c.alternative);
            }
            finishJapanese(shown,shown);
        }
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,true).putBoolean(Settings.QWERTY_LITE,false).commit();
        connection();
        String onCenter=edgeTaps(true,"aukitonn","........");
        finishExtra();
        QwertyInput.Choice centered=SoftCommit.qwertyChoice();
        if (centered!=null) {
            assertNotEquals("すいとん",centered.replacement);
            assertNotEquals("すいとん",centered.alternative);
        }
        finishJapanese(onCenter,onCenter);
        TouchEvidence hints=new TouchEvidence();
        String in="htiikumei";
        for (int i=0;i<in.length();i++) hints.tap(in.charAt(i),i==3?'o':(char)0);
        TouchEvidence snapshot=hints.edges();
        hints.reset();
        assertTrue(snapshot.matches(in));
        assertFalse(hints.matches(in));
        assertFalse(snapshot.matches("htipkumei"));
        assertNull(model.finishTouches("りんご5こ",null,snapshot,null));
        assertNull(model.finishTouches("hちいくめい",null,snapshot,()->true));
    }

    private void finishJapanese(String input, String expected) {
        key(140,720);
        ic.commitText(input, 1);
        ShadowLooper.idleMainLooper(150, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(expected, text());
        assertNull(SoftCommit.qwertyChoice());
    }

    private void tapVisibleForm(String value) throws Exception {
        tapVisibleForm(value,value);
    }

    private void tapVisibleForm(String label,String value) throws Exception {
        tapVisibleForm(label,value,400);
    }

    private void tapVisibleForm(String label,String value,int width) throws Exception {
        pressVisibleForm(label,value,width);
        QwertyInput.Choice choice = SoftCommit.qwertyChoice();
        assertTrue(choice.explicit);
        assertEquals(value, choice.at(choice.index));
    }

    private void pressVisibleForm(String label,String value,int width) throws Exception {
        ShadowLooper.idleMainLooper(350, java.util.concurrent.TimeUnit.MILLISECONDS);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        root.layout(0,0,width,800);
        View bar = (View) field(SegmentStrip.class, "correctionRow").get(null);
        TextView v = SettingsScreensTest.find(bar, label);
        assertNotNull(v);
        assertTrue(v.getContentDescription().toString().endsWith(value));
        assertTrue(v.isShown());
        assertTrue(v.getWidth() > 0);
        int[] target = new int[2], origin = new int[2];
        v.getLocationInWindow(target);
        root.getLocationInWindow(origin);
        int x = target[0] - origin[0] + v.getWidth()/2;
        int y = target[1] - origin[1] + v.getHeight()/2;
        assertTrue(SegmentStrip.onStrip(x,y));
        key(x,y);
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @Test public void correctedReadingsRespectSegmentBoundariesAndRejectStaleDrafts() {
        QwertyInput.Choice word=new QwertyInput.Choice("私は帰化犬","私はきかい",null,null,1,true,null,2);
        String old="私は\tわたしは\t0\n帰化\tきか\t0\n犬\tいぬ\t0\n";
        CorrectionReading r=CorrectionReading.plan(word,"わたしはきかいぬ",SegmentStrip.parseSegments(old));
        assertNotNull(r);
        assertEquals(1,r.index);
        assertEquals("K\tわたしは\t私は\nK\tきかいぬ\t帰化犬\n",r.merge);
        assertFalse(r.grouped(SegmentStrip.parseSegments(old)));
        assertTrue(r.grouped(SegmentStrip.parseSegments("私は\tわたしは\n帰化犬\tきかいぬ")));
        assertEquals("A\tきかい",r.restore);
        assertEquals(1,r.focus(SegmentStrip.parseSegments("私は\tわたしは\n機会\tきかい"),"私は機会"));
        assertEquals(-1,r.focus(SegmentStrip.parseSegments("私は\tわたしは\n機会\tきかい"),"私は帰化犬"));
        assertNull(CorrectionReading.plan(word,"わたしはきかい",SegmentStrip.parseSegments(old)));
        assertNull(CorrectionReading.plan(word,"わたしはきかいぬ",SegmentStrip.parseSegments(old.replace("0","1"))));
        for(String bad:new String[]{"機械","kikai","き\nかい","き\tかい","きかう"}) {
            QwertyInput.Choice c=new QwertyInput.Choice("聞かう",bad,null,1,true);
            assertNull(CorrectionReading.plan(c,"きかう",SegmentStrip.parseSegments("聞かう\tきかう")));
        }
        for (QwertyInput.Choice c:new QwertyInput.Choice[]{
                new QwertyInput.Choice("きかう","きかい",null,0,true),
                new QwertyInput.Choice("きかう","きかい",null,1,false)})
            assertNull(CorrectionReading.plan(c,"きかう",SegmentStrip.parseSegments("きかう\tきかう")));
    }

    // The native library is arm64-only. Echo its three MOVE_CURSOR replies through
    // the actual InputConnection, including the temporary empty preedit.
    @org.robolectric.annotation.Implements(value=MozkeyBridge.class,isInAndroidSdk=false)
    public static class ReadingEngine {
        static int section=-1, focus=-1;
        static String restore;
        static boolean aside;
        @org.robolectric.annotation.Implementation public static boolean isBound(){return true;}
        @org.robolectric.annotation.Implementation public static boolean requestStash(int i){
            section=i;
            return true;
        }
        @org.robolectric.annotation.Implementation public static boolean stashed(){return aside;}
        @org.robolectric.annotation.Implementation public static void requestRestore(String s){
            restore=s;
            if (s==null) aside=false;
        }
        @org.robolectric.annotation.Implementation public static void requestFocus(int i){focus=i;}
        @org.robolectric.annotation.Implementation public static String takeCommitSegments(){return "機械\tきかい\n";}
    }

    private void offerReading() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"suggest");
        mode(Settings.QWERTY_PAUSE,"650");
        MozkeyBridge.testSegments="きかう\tきかう\t0\n";
        SoftCommit.qwertyKey(JAPANESE,false,'u',(char)0);
        assertTrue(ic.setComposingText("きかう",1));
        SoftCommit.stockOption("きかう","kikau\tきかい");
        assertNotNull(SoftCommit.qwertyChoice());
        ReadingEngine.section=ReadingEngine.focus=-1;
        ReadingEngine.restore=null;
        ReadingEngine.aside=false;
    }

    @Test @org.robolectric.annotation.Config(shadows=ReadingEngine.class)
    public void thirdRowTapReopensNativeHomophonesBeforeConfirming() throws Exception {
        offerReading();
        ime.reply=()->{
            if (ReadingEngine.section>=0) {
                assertEquals(0,ReadingEngine.section);
                ReadingEngine.section=-1;
                ReadingEngine.aside=true;
                MozkeyBridge.testSegments="";
                assertTrue(ic.setComposingText("",1));
                assertTrue(ic.finishComposingText());
                assertEquals("きかう",text());
            } else if (ReadingEngine.restore!=null) {
                assertEquals("A\tきかい",ReadingEngine.restore);
                ReadingEngine.restore=null;
                ReadingEngine.aside=false;
                MozkeyBridge.testSegments="機会\tきかい\t0\n";
                assertTrue(ic.setComposingText("機会",1));
            } else if (ReadingEngine.focus==0) {
                MozkeyBridge.testSegments="機会\tきかい\t1\n";
            }
        };
        try {
            pressVisibleForm("きかい","きかい",400);
            assertEquals("機会",text());
            assertEquals(0,ReadingEngine.focus);
            assertEquals("きかい",SegmentStrip.currentReading());
            assertNull(SoftCommit.qwertyChoice());
            MozkeyBridge.testSegments="機械\tきかい\t1\n";
            assertTrue(ic.setComposingText("機械",1)); // native row two
            SoftCommit.qwertyKey(null,true);
            assertTrue(ic.commitText("機械",1));
            assertEquals("機械",text());
        } finally {
            MozkeyBridge.testSegments="";
            ime.reply=null;
        }
    }

    @Test @org.robolectric.annotation.Config(shadows=ReadingEngine.class)
    public void nextTouchCannotBeMistakenForAnEmptyEngineReply() throws Exception {
        offerReading();
        try {
            assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(),true));
            ReadingEngine.aside=true;
            SoftCommit.newTouch();
            SoftCommit.qwertyKey(null,false);
            assertTrue(ic.setComposingText("",1));
            assertEquals("",text());
            assertFalse(ReadingEngine.aside);
            ShadowLooper.idleMainLooper(700,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertEquals(-1,ReadingEngine.focus);
            assertNull(ReadingEngine.restore);
        } finally {
            MozkeyBridge.testSegments="";
            ReadingEngine.aside=false;
        }
    }

    @Test @org.robolectric.annotation.Config(shadows=ReadingEngine.class)
    public void editorRestartCancelsReopenEvenForIdenticalText() throws Exception {
        offerReading();
        try {
            QwertyInput.Choice choice=SoftCommit.qwertyChoice();
            assertTrue(SoftCommit.qwertySelect(choice,true));
            assertEquals(0,ReadingEngine.section);
            ReadingEngine.aside=true;
            connection();
            assertTrue(ic.setComposingText("きかう",1));
            ShadowLooper.idleMainLooper(700,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(ReadingEngine.aside);
            assertEquals(-1,ReadingEngine.section);
            assertNull(ReadingEngine.restore);
            assertEquals(-1,ReadingEngine.focus);
            assertEquals("きかう",text());
        } finally {
            MozkeyBridge.testSegments="";
        }
    }

    @Test public void twoSlipsThroughNineKeysAcrossAllModes() throws Exception {
        keyboard(true, false);
        for (String setting : new String[]{"suggest", "auto", "off"}) {
            for (boolean fragment : new boolean[]{false, true}) {
                connection();
                mode(Settings.QWERTY_JA, setting);
                String shown = japaneseTaps("KONNIRIJA", fragment);
                assertEquals(fragment ? "こんいりじゃ" : "こんにりじゃ", shown);
                QwertyInput.Choice c = SoftCommit.qwertyChoice();
                if ("off".equals(setting)) {
                    assertNull(c);
                } else {
                    assertNotNull(c);
                    assertEquals(3, c.size());
                    assertEquals("こんにちは", c.replacement);
                    assertEquals("こんにちわ", c.alternative);
                    assertEquals("auto".equals(setting), c.selected);
                    View bar = (View) field(SegmentStrip.class, "correctionRow").get(null);
                    for (int i = 0; i < c.size(); i++)
                        assertTrue(SettingsScreensTest.find(bar, c.at(i)).isShown());
                }
                assertEquals(shown, text());
                finishJapanese(shown, "auto".equals(setting) ? "こんにちは" : shown);
            }
        }
    }

    @Test public void thirdFormIsTappableAndDeferred() throws Exception {
        keyboard(true, false);
        for (String setting : new String[]{"suggest", "auto"}) {
            connection();
            mode(Settings.QWERTY_JA, setting);
            String typed = japaneseTaps("KONNIRIJA", false);
            tapVisibleForm("こんにちわ");
            assertEquals(typed, text());
            finishJapanese(typed, "こんにちわ");
        }
    }

    @Test public void eitherOriginalOrFirstFormCanBeSelected() throws Exception {
        keyboard(true, false);
        mode(Settings.QWERTY_JA, "auto");
        String typed = japaneseTaps("KONNIRIJA", true);
        tapVisibleForm(typed);
        finishJapanese(typed, typed);
        connection();
        mode(Settings.QWERTY_JA, "suggest");
        typed = japaneseTaps("KONNIRIJA", false);
        tapVisibleForm("こんにちは");
        finishJapanese(typed, "こんにちは");
    }

    @Test public void alternativeCannotLeakIntoANewWordOrField() {
        type(JAPANESE, "こんにりじゃ");
        QwertyInput.Choice c = SoftCommit.qwertyChoice();
        assertFalse(SoftCommit.qwertySelect(c, 3));
        assertTrue(SoftCommit.qwertySelect(c, 2));
        type(JAPANESE, "こんにりじゃない");
        assertFalse(SoftCommit.qwertySelect(c, 2));
        ic.commitText("こんにりじゃない", 1);
        assertEquals("こんにりじゃない", text());
        connection();
        type(JAPANESE, "こんにりじゃ");
        assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(), 2));
        ime.info = normal();
        ic.commitText("こんにりじゃ", 1);
        assertEquals("こんにりじゃ", text());
    }

    @Test public void otherPhrasesAndDistantKeys() {
        QwertyCorrection.Match second = model.suggest(JAPANESE, japaneseDraft("KONVANJA", true));
        assertEquals("こんばんは", second.value);
        assertEquals("こんばんわ", second.alternative);
        assertFalse(second.confident);
        QwertyCorrection.Match third = model.suggest(JAPANESE, japaneseDraft("ARIGAYOI", false));
        assertEquals("ありがとう", third.value);
        assertFalse(third.confident);
        assertNull(model.suggest(JAPANESE, japaneseDraft("KONNIRIKA", false)));
    }

    @Test public void transpositionPlusNeighborIsOnlySuggestedForShorterInput() throws Exception {
        keyboard(true, false);
        mode(Settings.QWERTY_JA, "auto");
        String draft = japaneseTaps("ARIGAYUO", false);
        assertEquals("ありがゆお", draft);
        assertEquals("ありがとう", SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        finishJapanese(draft, draft);
    }

    @Test public void bundledCommonReadingsAndEnglishWordsAreNeverChanged() throws Exception {
        DictionaryLoader data = DictionaryLoader.fromZipFile(new File(System.getProperty(
            "qwerty.dict", "../../patches/src/main/resources/panta/meltype/meltype_dict.zip")));
        int ja = 0, en = 0;
        for (String line : DictionaryLoader.dataLines(data.read("readings.txt"))) {
            int tab = line.indexOf('\t');
            String word = (tab >= 0 ? line.substring(0, tab) : line).trim();
            if (word.length() < 3 || word.length() > 28) continue;
            assertNull(word, model.suggest(JAPANESE, word));
            ja++;
        }
        for (String line : DictionaryLoader.dataLines(data.read("english-words.txt"))) {
            String word = line.trim();
            if (word.length() < 3 || word.length() > 28) continue;
            assertNull(word, model.suggest(ENGLISH, word));
            en++;
        }
        assertTrue(ja > 10000);
        assertTrue(en > 190000);
    }

    @Test public void twoPhysicalNsCanOfferANonDestructiveAlternative() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        for(String[] pair:new String[][]{{"KONNICHIWA","こんにちわ"},{"KONNITIHA","こんにちは"},
                {"ONNANOKO","おんなのこ"}}) {
            String raw=japaneseTaps(pair[0],true);
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(raw,c);
            assertFalse(c.selected);
            assertEquals(pair[1],c.replacement);
            assertEquals(raw,text());
            if (pair[0].equals("KONNITIHA")) {
                tapVisibleForm(pair[1]);
                finishJapanese(raw,pair[1]);
            } else finishJapanese(raw,raw);
            connection();
        }
        String known=japaneseTaps("KONNICHIWA",false);
        assertEquals("こんにちわ",known);
        assertNull(SoftCommit.qwertyChoice());
        finishJapanese(known,known);
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,false).commit();
        String raw=japaneseTaps("KONNICHIWA",true);
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
        finishJapanese(raw,raw);
    }

    @Test public void realWordsAndTechnicalTermsArePreserved() {
        for (String s : new String[]{"KONNITIHA","KONNICHIHA","KONNICHIWA","KONNITIWA",
                 "KONBANHA","KONBANWA","ARIGATOU","OHAYOU","NIHONGO","YOROSIKU"}) {
            for (boolean fragment : new boolean[]{false, true})
                assertNull(s, model.suggest(JAPANESE, japaneseDraft(s, fragment)));
        }
        for (String s : new String[]{"KONNIRIJA","konnirija","GitHub","SwiftKey","Gboard","Android",
                "Kotlin","Python","TypeScript","JavaScript","Kubernetes","HTTP","USB","OAuth2","Wi-Fi",
                "git_commit","C++","Node.js","SDK","API","ADB","adb","Pixel10Pro"}) {
            assertNull(s, model.suggest(ENGLISH, s));
            assertNull(s, model.suggest(JAPANESE, s));
        }
        assertNull(model.suggest(JAPANESE, "こんにりじゃ2"));
        assertNull(model.suggest(JAPANESE, "こんにりじゃAPI"));
        mode(Settings.QWERTY_JA, "auto");
        type(JAPANESE, "KONNIRIJA");
        ic.commitText("KONNIRIJA", 1);
        assertEquals("KONNIRIJA", text());
    }

    @Test public void sensitiveFieldAndExistingConversionWinForTwoEdits() {
        mode(Settings.QWERTY_JA, "auto");
        ime.info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        type(JAPANESE, "こんにりじゃ");
        assertNull(SoftCommit.qwertyChoice());
        ime.info = normal();
        connection();
        type(JAPANESE, "今日りじゃ");
        SoftCommit.qwertyReading("今日りじゃ", "こんにりじゃ");
        assertFalse(SoftCommit.qwertyChoice().selected);
        ic.commitText("今日は", 1);
        assertEquals("今日は", text());
    }

    @Test public void missingConsonantsDoublesAndMixedSlips() {
        String[][] examples = {{"ARIGTOU", "ありがとう"}, {"ARIGGATOU","ありがとう"},
            {"KONITIHA","こんにちは"}, {"ARIGATOUGOZIMASU","ありがとうございます"},
            {"ARUGSTOU","ありがとう"}, {"ARIGATPI","ありがとう"}, {"ONEGAISMASU","おねがいします"}};
        for (String[] pair: examples) {
            String reading = japaneseDraft(pair[0], true);
            QwertyCorrection.Match m = model.suggest(JAPANESE, reading);
            assertNotNull(pair[0]+" "+reading, m);
            assertEquals(pair[0],pair[1],m.value);
        }
        assertNull(model.suggest(JAPANESE,"あしたは"));
        assertNull(model.suggest(JAPANESE,"にほんごで"));
        assertNull(model.suggest(JAPANESE,"ありがとう！"));
        assertNull(model.suggest(JAPANESE,"a@ありgとう"));
    }

    @Test public void missingVowelAndTwoSlipsPassThroughTapAndCommit() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA, "auto");
        String draft = japaneseTaps("ARIGTOU",true);
        assertEquals("ありgとう", draft);
        assertEquals("ありがとう",SoftCommit.qwertyChoice().replacement);
        assertTrue(SoftCommit.qwertyChoice().selected);
        finishJapanese(draft,"ありがとう");
        connection();
        draft=japaneseTaps("ARUGSTOU",true);
        assertEquals("ありがとう",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(),true));
        finishJapanese(draft,"ありがとう");
    }

    @Test public void missingKanaCanHaveTwoLegitimateReadings() {
        for (String[] p: new String[][]{{"たんじょいび","たんじょうび","おたんじょうび"},
                                      {"さよなた","さよなら","さようなら"}}) {
            QwertyCorrection.Match m = model.suggest(JAPANESE,p[0]);
            assertNotNull(m);
            assertEquals(p[1], m.value);
            assertEquals(p[2], m.alternative);
            assertFalse(m.confident);
        }
    }

    @Test public void strongerOptionCanBeReverted() throws Exception {
        keyboard(true,false);
        String draft=japaneseTaps("KONITIHA",true);
        assertEquals("こんにちは",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        finishJapanese(draft,draft);
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_STRONG,false).commit();
        draft=japaneseTaps("KONITIHA",true);
        assertNull(SoftCommit.qwertyChoice());
        finishJapanese(draft,draft);
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_STRONG,true).commit();
        mode(Settings.QWERTY_JA,"auto");
        draft=japaneseTaps("KONITIHA",true);
        finishJapanese(draft,"こんにちは");
    }

    @Test public void delayedWordKeepsVisibleJapanesePrefixAndOnlyChangesOnTap() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object previous=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_JA,"auto");
            mode(Settings.QWERTY_DEEP,"on");
            for (String[] c:new String[][]{{"今日も","きょうも","せんtくもんp","せんたくもの"},
                    {"私の","わたしの","しんじゃまえん","しんかんせん"},
                    {"明日は","あしたは","せdshs","せっしゃ"},
                    {"あしたは","あしたは","まちあせ","まちあわせ"},
                    {"はい、","はい、","あおぞらdrんしゃ","あおぞらでんしゃ"}}) {
                for(boolean choose:new boolean[]{false,true}) {
                    connection();
                    String shown=c[0]+c[2],expected=c[0]+c[3];
                    type(JAPANESE,shown);
                    SoftCommit.qwertyReading(shown,c[1]+c[2]);
                    finishExtra();
                    QwertyInput.Choice option=SoftCommit.qwertyChoice();
                    assertNotNull(shown,option);
                    assertEquals(expected,option.replacement);
                    assertFalse(option.selected);
                    assertEquals(shown,text());
                    if(choose) tapVisibleForm(expected);
                    finishJapanese(shown,choose?expected:shown);
                }
            }
        } finally { weights.set(null,previous); }
    }

    @Test public void mixedEdgeAfterKanjiHasNoPrefixKeystrokes() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"off");
        for(boolean choose:new boolean[]{true,false}) {
            connection();
            String phonetic=edgeTaps(true,"kyoumohtiikumei","<........>.....");
            assertEquals("きょうもhちいくめい",phonetic);
            String visible="今日もhちいくめい";
            assertTrue(ic.setComposingText(visible,1));
            SoftCommit.qwertyReading(visible,phonetic);
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(c);
            assertFalse(c.selected);
            assertEquals("今日もひとくめい",c.replacement);
            if (choose) tapVisibleForm(c.replacement);
            finishJapanese(visible,choose?c.replacement:visible);
        }
    }

    @Test public void prefixHintsNeverBecomeSuffixHints() {
        String left="kyoumo",right="htiikumei",all=left+right;
        JapaneseTail span=JapaneseTail.locate(model,"今日もhちいくめい","きょうもhちいくめい",null);
        assertNotNull(span);
        for(int i=0;i<3;i++) {
            TouchEvidence tap=new TouchEvidence();
            for(int j=0;j<all.length();j++) {
                char c=i==2 && j==0 ? 'o' : all.charAt(j);
                tap.tap(c,j==0?'j': j==9 && i!=0 ? 'o':(char)0);
            }
            TouchEvidence cut=span.hints(tap);
            if (i==0) {
                // The suffix has its own doubled i, but no edge of its own.
                assertNotNull(cut);
                assertTrue(cut.matchesRepeat(right));
                assertEquals(0,cut.count);
                assertNull(cut.edges());
            } else if (i==2) assertNull(cut);
            else {
                assertNotNull(cut);
                assertTrue(cut.matches(right));
                assertEquals(1,cut.count);
                assertEquals("htiokumei",cut.change(right,1));
                tap.reset();
                assertTrue(cut.matches(right));
            }
        }
        TouchEvidence onlyLeft=new TouchEvidence();
        String plain="kyoumoaukitonn";
        for(int i=0;i<plain.length();i++) onlyLeft.tap(plain.charAt(i),i==0?'j':(char)0);
        assertNull(onlyLeft.suffix(plain,6));
        TouchEvidence t=new TouchEvidence();
        for(char c:"houumonnai".toCharArray()) t.tap(c,(char)0);
        TouchEvidence joined=t.suffix("houumonnai",3);
        assertTrue(joined.ambiguousN());
        assertFalse(joined.repeatedVowel());
        assertNull(t.suffix("houumonnai",7));
    }

    // Fixed keyboard geometry. Normal imprecision on the other letters can
    // supply more than three weak edges, even in an otherwise accurate word.
    private void rimKey(char c,int offset) {
        String[] rows={"1234567890","qwertyuiop","asdfghjkl","zxcvbnm"};
        for(int y=0;y<rows.length;y++){
            int x=rows[y].indexOf(c);
            if(x>=0){
                key(x*39+(y==0?19:offset),452+48*y+(y==0?38:20));
                return;
            }
        }
        fail("unknown key");
    }

    private void rimDraft(String taps,String edges,String draft) {
        for(int i=0;i<taps.length();i++) {
            char c=taps.charAt(i);
            rimKey(c,edges.charAt(i)=='!'?2:33);
        }
        assertTrue(ic.setComposingText(draft,1));
    }

    @Test public void narrowBoundarySurvivesEarlierWeakTapsAndRequiresSelection() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        for(boolean select:new boolean[]{false,true}){
            connection();
            rimDraft("yasumomasu",".....!....","やすもます");
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(c);assertFalse(c.selected);
            int at=1;
            while(at<c.size() && !"やすみます".equals(c.at(at)))at++;
            assertTrue(at<c.size());
            if(select)assertTrue(SoftCommit.qwertySelect(c,at));
            SoftCommit.qwertyKey(null,true);
            ic.commitText("やすもます",1);
            assertEquals(select?"やすみます":"やすもます",text());
        }
    }

    @Test public void bottomNumberRimCanRestoreAShortSyllableButNotAnAmount() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        rimDraft("ak8","...","あk8");
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);assertFalse(c.selected);
        assertTrue("あき".equals(c.replacement) || "あき".equals(c.alternative));
        SoftCommit.qwertyKey(null,true);
        ic.commitText("あk8",1);
        assertEquals("あk8",text());
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NUMBERS,false).commit();
        rimDraft("ak8","...","あk8");
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void narrowRimIsScopedToAnEnabledCurrentDraft() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"suggest");
        String draft="やすもます";
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,false).commit();
        rimDraft("yasumomasu",".....!....",draft);
        assertNull(SoftCommit.qwertyChoice());
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_TOUCH,true).commit();
        connection();
        rimDraft("yasumomasu",".....!....",draft);
        QwertyInput.Choice old=SoftCommit.qwertyChoice();
        assertNotNull(old);
        connection();
        assertFalse(SoftCommit.qwertySelect(old,1));
        mode(Settings.QWERTY_JA,"off");
        rimDraft("yasumomasu",".....!....",draft);
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void lessonThroughKeyboardFrameThenFittedCandidateNeedsSelection()throws Exception{
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        TapProfiles.invalidate();
        TutorialActivity a=Robolectric.buildActivity(TutorialActivity.class).setup().get();
        TapCoach coach=TapCoachTest.open(a);
        try{
            assertNull(TapProfiles.active(ime));
            TapCoachTest.press(a.getWindow().getDecorView(),"測定を始める");
            TapCoachTest.bind(a,ime);
            for(String[] d:TapCalibration.DRILLS)
                for(char c:d[1].toCharArray())rimKey(c,29);
            TapCoachTest.tick();
            assertFalse(Tutorial.active());
            assertEquals("",text());
            assertNull(TapProfiles.current(false));
            TapCoachTest.press(a.getWindow().getDecorView(),"この調整を保存");
            TapCoachTest.drain();
            ime.info=normal();
            assertTrue(TapProfiles.active(ime).shift('i',false)>=12);
            for(boolean select:new boolean[]{false,true}){
                connection();
                for(char c:"yasumomasu".toCharArray())rimKey(c,c=='o'?6:19);
                assertTrue(ic.setComposingText("やすもます",1));
                QwertyInput.Choice choice=SoftCommit.qwertyChoice();
                assertNotNull(choice);
                assertFalse(choice.selected);
                int at=1;
                while(at<choice.size() && !"やすみます".equals(choice.at(at)))at++;
                assertTrue(at<choice.size());
                if(select)assertTrue(SoftCommit.qwertySelect(choice,at));
                SoftCommit.qwertyKey(null,true);
                ic.commitText("やすもます",1);
                assertEquals(select?"やすみます":"やすもます",text());
            }
        }finally{
            coach.dispose();a.finish();TapProfiles.invalidate();
        }
    }

    @Test public void unmarkedConvertedNounKeepsItsSurfaceWhenChoosingACorrection() throws Exception {
        mode(Settings.QWERTY_JA,"auto");
        keyboard(true,false);
        String shown="本日せんtくもんp",reading="ほんじつせんtくもんp";
        java.util.List<String[]> parts=java.util.Arrays.asList(
                new String[]{"本日","ほんじつ","0"},new String[]{"せんtくもんp","せんtくもんp","0"});
        assertNull(JapaneseTail.convertedEnd(model,"昨日せんtくもんp",reading,parts));
        assertNull(JapaneseTail.convertedEnd(model,shown,"あしたせんtくもんp",parts));
        parts.get(0)[2]="1";
        assertNull(JapaneseTail.convertedEnd(model,shown,reading,parts));
        parts.get(0)[2]="0";
        type(JAPANESE,shown);
        SoftCommit.qwertySegments(shown,reading,parts,false);
        finishExtra();
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertEquals("本日せんたくもの",c.replacement);
        assertFalse(c.selected);
        tapVisibleForm(c.label(1),c.replacement);
        SoftCommit.qwertyKey(null,true);
        assertTrue(ic.commitText(shown,1));
        assertEquals("本日せんたくもの",text());
    }

    @Test public void convertedTailUsesOnlyAnExactSegmentMapping() throws Exception {
        String shown="今日も洗tくもんp",source="きょうもせんtくもんp";
        java.util.List<String[]> pieces=java.util.Arrays.asList(
                new String[]{"今日も","きょうも","0"},new String[]{"洗","せん","0"},
                new String[]{"tくもんp","tくもんp","0"});
        assertNull(JapaneseTail.locate(model,shown,source,null));
        assertNull(JapaneseTail.locate(model,"明日も洗tくもんp",source,pieces));
        mode(Settings.QWERTY_JA,"auto");
        type(JAPANESE,shown);
        SoftCommit.qwertySegments(shown,source,pieces,false);
        finishExtra();
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertEquals("今日もせんたくもの",c.replacement);
        assertFalse(c.selected);
        SoftCommit.qwertySegments(shown,source,pieces,true);
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
        space(shown);
        assertEquals(shown+" ",text()); // Half width after an ASCII p.
    }

    @Test public void apparentParticlesInsideWordsKeepTheirWholeWordCandidate() throws Exception {
        Field field=field(QwertyInput.class,"large");
        Object before=field.get(null);
        try {
            field.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            mode(Settings.QWERTY_DEEP,"on");
            for(String[] pair:new String[][]{{"こうとyどうぶつ","こうとうどうぶつ"},
                    {"あめのsじた","あめのした"},{"すごにをきかせる","すごみをきかせる"},
                    {"ゆびをつmwる","ゆびをつめる"},{"ともだちにはんるううdぷたい","ともだちにはんりゅうどうたい"}}) {
                type(JAPANESE,pair[0]);
                finishExtra();
                assertNotNull(pair[0],SoftCommit.qwertyChoice());
                assertEquals(pair[1],SoftCommit.qwertyChoice().replacement);
            }
            // The second syllable after a noun may be は, not part of a particle.
            type(JAPANESE,"私のはくわしょうせつ");
            SoftCommit.qwertyReading("私のはくわしょうせつ","わたしのはくわしょうせつ");
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
        } finally { field.set(null,before); }
    }

    @Test public void unavailableBoundaryOrNewInputCancelsTailWork() throws Exception {
        for(String x:new String[]{"あしたはしんかんせん","わたしのあさごはん","IDもせんtくもんp",
                "abc、しんじゃまえん","ねこは3ひき","あなたのSwiftKey","今日もりんご5こ"}) {
            type(JAPANESE,x);
            finishExtra();
            assertNull(x,SoftCommit.qwertyChoice());
        }
        type(JAPANESE,"今日もせんtくもんp");
        type(JAPANESE,"今日もせんたくもの");
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
        type(JAPANESE,"今日もせんtくもんp");
        ime.info=normal();
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NET,false).commit();
        type(JAPANESE,"今日もせんtくもんp");
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void correctionOfSuffixPreservesPrefixAndCursor() {
        mode(Settings.QWERTY_JA, "auto");
        type(JAPANESE,"今日もありgとう");
        assertEquals("今日もありがとう",SoftCommit.qwertyChoice().replacement);
        space("今日もありgとう");
        assertEquals("今日もありがとう\u3000",text());
        connection();
        type(JAPANESE,"今日もありgとう");
        SoftCommit.qwertyReading("今日もありgとう","きょうもありgとう");
        assertEquals("今日もありがとう",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(),true));
        ic.finishComposingText();
        assertEquals("今日もありがとう",text());
        connection();
        type(JAPANESE,"きょうもありgとう");
        assertNotNull(SoftCommit.qwertyChoice());
        ic.setSelection(1,1);
        assertNull(SoftCommit.qwertyChoice());
    }

    private static float[] layout() {
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};
        float[] coords=new float[54];
        for(int y=0;y<3;y++) for(int x=0;x<rows[y].length();x++) {
            int i=2*(rows[y].charAt(x)-'a');
            coords[i]=(x+.5f+(10-rows[y].length())*.5f)/10;
            coords[i+1]=(y+.5f)/3;
        }
        return coords;
    }

    private static QwertyCorrection.Match swipe(String typed, String reading) {
        float[] c=layout(), path=new float[typed.length()*3];
        for(int i=0;i<typed.length();i++) {
            int j=2*(typed.charAt(i)-'a');
            path[3*i]=c[j]; path[3*i+1]=c[j+1]; path[3*i+2]=i==0?0:95;
        }
        return JapaneseGlide.predict(model,reading,new String[]{reading+"\t0\t1\t0"},path,c);
    }

    @Test public void pathSupportsAlternativeSpellingsAndSkippedCorner() {
        assertEquals("よろしく",swipe("yoroshiku","よろしい").value);
        assertEquals("こんにちは",swipe("konnitiha","こもちは").value);
        assertEquals("こんにちわ",swipe("konnichiwa","こみちわ").value);
        assertEquals("ありがとう",swipe("arigtou","ありぎょう").value);
        assertNull(swipe("arigatou","ありがとう"));
        assertNull(swipe("aaaaaaa","あああ"));
        assertNull(JapaneseGlide.predict(model,"あ",new String[0],null,layout()));
    }

    private void glideKeys() throws Exception { glideKeys("",""); }

    private void glideKeys(String prefix,String context) throws Exception {
        keyboard(true,false);
        key(60,520);
        StringBuilder taps=new StringBuilder();
        if (!prefix.isEmpty()) {
            @SuppressWarnings("unchecked")
            java.util.List<String[]> s=(java.util.List<String[]>)field(SegmentStrip.class,"segments").get(null);
            s.clear();
            s.add(new String[]{prefix,context,"0"});
        }
        for (int i=0;i<26;i++) {
            View key=keys.getChildAt(i);
            key.setOnTouchListener((v,e) -> {
                if (e.getActionMasked()==MotionEvent.ACTION_UP) {
                    taps.append(v.getContentDescription());
                    String draft=japaneseDraft(taps.toString(),true);
                    ic.setComposingText(prefix+draft,1);
                    if (!prefix.isEmpty()) SoftCommit.qwertyReading(prefix+draft,context+draft);
                }
                return true;
            });
        }
    }

    private TextView recoveryButton(String value) throws Exception {
        ShadowLooper.idleMainLooper(150,java.util.concurrent.TimeUnit.MILLISECONDS);
        View row=(View)field(SegmentStrip.class,"segRow").get(null);
        TextView v=SettingsScreensTest.find(row,value);
        assertNotNull(v);
        assertTrue(v.isShown() && v.getWidth()>0);
        return v;
    }

    private void pressRecovery(TextView v) {
        int[] target=new int[2],origin=new int[2];
        v.getLocationInWindow(target);
        root.getLocationInWindow(origin);
        int x=target[0]-origin[0]+v.getWidth()/2;
        int y=target[1]-origin[1]+v.getHeight()/2;
        assertTrue(SegmentStrip.onStrip(x,y));
        key(x,y);
        ShadowLooper.idleMainLooper(100,java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @Test public void emptyNativeReadingOffersAnExplicitChoiceEvenInAuto() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        QwertyCorrection.Match candidate=swipe("yoroshiku","");
        assertEquals("よろしく",candidate.value);
        assertFalse(candidate.confident);
        Glide.offerEmpty(SegmentStrip.glideEpoch(),"",model,candidate);
        TextView choice=recoveryButton("よろしく");
        assertEquals("",text());
        pressRecovery(choice);
        assertEquals("よろしく",text());
        choice.performClick();
        finishJapanese("よろしく","よろしく");
        assertNull(swipe("aaaaaaaa",""));
    }

    @Test public void quickGlidesOfferOnlyAndNeverInsertOnRelease() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        QwertyCorrection.Match m=new QwertyCorrection.Match("とっき","といき","とくい","とき",true);
        assertArrayEquals(new String[]{"とき","とっき","といき","とくい","とい"},
                StrokeIntent.quickChoices("とい",m));
        Glide.offerQuick(SegmentStrip.glideEpoch(),"",model,"とい",m);
        TextView chip=recoveryButton("とき");
        assertEquals("",text());
        pressRecovery(chip);
        assertEquals("とき",text());
        chip.performClick();
        finishJapanese("とき","とき");
    }

    @Test public void pendingQuickGlideExpiresWhenReviewIsDisabled() throws Exception {
        glideKeys();
        QwertyCorrection.Match m=new QwertyCorrection.Match("とき",true);
        Glide.offerQuick(SegmentStrip.glideEpoch(),"",model,"とい",m);
        TextView chip=recoveryButton("とき");
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_GLIDE_REVIEW,false).commit();
        chip.performClick();
        assertEquals("",text());
        Glide.offerQuick(SegmentStrip.glideEpoch(),"",model,"とい",m);
        assertNull(field(SegmentStrip.class,"pickGlide").get(null));
    }

    @Test public void delayedGlideCannotAppendAfterTheDraftWasReplaced() throws Exception {
        glideKeys();
        int before=SegmentStrip.glideEpoch();
        assertTrue(Glide.currentDraft(before,""));
        assertFalse(Glide.currentDraft(before,"い"));
        SegmentStrip.onSentenceClosed();
        assertFalse(Glide.currentDraft(before,""));
        Glide.typePrediction("よろしい","い",model,new QwertyCorrection.Match("よろしく",true));
        assertEquals("",text());
    }

    @Test public void emptyNativeAlternativePreservesExistingKanji() throws Exception {
        glideKeys("今日も","きょうも");
        Glide.offerEmpty(SegmentStrip.glideEpoch(),"きょうも",model,
                new QwertyCorrection.Match("よろしい","よろしく",false));
        pressRecovery(recoveryButton("よろしく"));
        assertEquals("今日もよろしく",text());
    }

    @Test public void emptyNativeReadingCannotFollowEditorOrSettingChanges() throws Exception {
        glideKeys();
        QwertyCorrection.Match c=swipe("yoroshiku","");
        for(int i=0;i<5;i++) {
            ime.info=normal();
            mode(Settings.QWERTY_JA,"auto");
            Glide.offerEmpty(SegmentStrip.glideEpoch(),"",model,c);
            TextView stale=recoveryButton("よろしく");
            if (i==0) ime.info=normal();
            if (i==1) ime.info.inputType|=InputType.TYPE_TEXT_VARIATION_PASSWORD;
            if (i==2) mode(Settings.QWERTY_JA,"off");
            if (i==3) ShadowLooper.idleMainLooper(4100,java.util.concurrent.TimeUnit.MILLISECONDS);
            if (i==4) SegmentStrip.onSentenceChanged();
            stale.performClick();
            assertEquals("",text());
        }
    }

    @Test public void nextKeyDismissesBlankGestureIncludingSlowResults() throws Exception {
        glideKeys();
        QwertyCorrection.Match c=swipe("yoroshiku","");
        int epoch=SegmentStrip.glideEpoch();
        Glide.offerEmpty(epoch,"",model,c);
        TextView stale=recoveryButton("よろしく");
        key(96,520);
        assertEquals("え",text());
        stale.performClick();
        Glide.offerEmpty(epoch,"",model,c);
        assertNull(field(SegmentStrip.class,"pickGlide").get(null));
        assertEquals("え",text());
    }

    @Test public void glideSuggestionGoesThroughActualKeyAndChoiceViews() throws Exception {
        glideKeys();
        Glide.typePrediction("よろしい","",model,swipe("yoroshiku","よろしい"));
        ShadowLooper.idleMainLooper(200,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals("よろしい",text());
        assertEquals("よろしく",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        tapVisibleForm("よろしく");
        finishJapanese("よろしい","よろしく");
    }

    @Test public void curveReviewHonoursDisabledOrLightModeAfterTheWorkerFinishes() throws Exception {
        for(String setting:new String[]{Settings.QWERTY_GLIDE_REVIEW,Settings.QWERTY_LITE}) {
            connection();
            glideKeys();
            Settings.prefs(ime).edit().putBoolean(setting,setting.equals(Settings.QWERTY_LITE)).commit();
            Glide.typePrediction("かいひ","",model,null,"かいぎ",null);
            ShadowLooper.idleMainLooper(220,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertEquals("かいひ",text());
            assertNull(SoftCommit.qwertyChoice());
            finishJapanese("かいひ","かいひ");
            Settings.prefs(ime).edit().remove(setting).commit();
        }
    }

    @Test public void skippedCornerKeepsTheFirstTwoAndCanBeTapped() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        Glide.typePrediction("おがう","",model,new QwertyCorrection.Match("おはつ","おだつ","おはよう",false));
        ShadowLooper.idleMainLooper(200,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals("おがう",text());
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertEquals(4,c.size());
        assertEquals("おはつ",c.at(1));
        assertEquals("おだつ",c.at(2));
        assertEquals("おはよう",c.at(3));
        assertFalse(c.selected);
        tapVisibleForm("おはよう");
        assertEquals("おがう",text());
        finishJapanese("おがう","おはよう");
        assertFalse(SoftCommit.qwertySelect(c,3));
    }

    @Test public void shortGlideLabelsPreserveLongCommittedKanji() throws Exception {
        String prefix="明日も早くから";
        String reading="あしたもはやくから";
        glideKeys(prefix,reading);
        Glide.typePrediction("おがう",reading,model,new QwertyCorrection.Match("おはつ","おだつ","おはよう",false));
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertEquals(4,c.size());
        assertEquals(prefix+"おはよう",c.at(3));
        assertEquals("…おはよう",c.label(3));
        tapVisibleForm(c.label(3),prefix+"おはよう");
        finishJapanese(prefix+"おがう",prefix+"おはよう");
    }

    @Test public void shortPathFifthChipAtNarrowWidthUsesFullPrefix() throws Exception {
        String prefix="今日の",context="きょうの";
        glideKeys(prefix,context);
        mode(Settings.QWERTY_JA,"auto");
        typeBrief(context);
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertEquals(5,c.size());
        assertFalse(c.selected);
        assertEquals("…とき",c.label(4));
        assertFalse(SoftCommit.qwertySelect(c,5));
        tapVisibleForm("…とき",prefix+"とき",320);
        assertEquals(prefix+"とい",text());
        finishJapanese(prefix+"とい",prefix+"とき");
        assertFalse(SoftCommit.qwertySelect(c,4));
    }

    @Test public void shortPathCanReturnToRawBeforeCommit() throws Exception {
        glideKeys();
        typeBrief("");
        tapVisibleForm("とき");
        tapVisibleForm("とい");
        finishJapanese("とい","とい");
    }

    @Test public void shortPathIsManualEvenWhenAutoIsOn() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        typeBrief("");
        assertFalse(SoftCommit.qwertyChoice().selected);
        finishJapanese("とい","とい");
    }

    @Test public void shortPlanCannotSurviveTurningReviewOff() throws Exception {
        glideKeys();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_GLIDE_REVIEW,false).commit();
        typeBrief("");
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertTrue(c==null || c.size()<5);
        finishJapanese("とい","とい");
    }

    @Test public void shapeConflictCanWithdrawButCannotEnableAuto() {
        QwertyCorrection.Match base=new QwertyCorrection.Match("なつ",true);
        BriefPaths.Plan p=new BriefPaths.Plan(null,true,false);
        QwertyCorrection.Match protectedMatch=p.apply("あつ",base);
        assertFalse(protectedMatch.confident);
        assertEquals("なつ",protectedMatch.value);
        assertSame(base,new BriefPaths.Plan("いつ",false,true).apply("あつ",base));
        BriefPaths.Plan tail=new BriefPaths.Plan("いる",false,false);
        BriefPaths.Plan two=new BriefPaths.Plan("いつ",false,false,tail);
        QwertyCorrection.Match prior=new QwertyCorrection.Match("いち","いえ",false);
        QwertyCorrection.Match all=two.apply("あつ",prior);
        assertEquals("いち",all.value);
        assertEquals("いえ",all.alternative);
        assertEquals("いつ",all.reserve);
        assertEquals("いる",all.extra);
        assertFalse(all.confident);
        assertSame(all,two.apply("あつ",all));
        assertSame(base,two.apply("あつ",base));
        assertNull(two.apply("いる",prior).extra);
        assertNull(p.apply("あつ",null));
    }

    @Test public void validReadingsExplainStrokesWithASkippedTurn() {
        for (String original:new String[]{"ほうはいこう","しんかんせん","おはよう","まちあわせ","ありがとう"}) {
            String keys=RomajiDetector.lettersForReading(original,false);
            assertTrue(model.knownReading(original));
            for(int i=1;i<keys.length()-1;i++) {
                String omitted=keys.substring(0,i)+keys.substring(i+1);
                QwertyCorrection.Match result=swipe(omitted,original);
                if (result!=null) assertFalse(omitted+" "+original+" "+result.value,result.confident);
            }
        }
    }

    @Test public void glideAutoUsesLiveInputWithoutDuplicatingText() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        Glide.typePrediction("よろしい","",model,swipe("yoroshiku","よろしい"));
        assertEquals("よろしく",text());
        finishJapanese("よろしく","よろしく");
    }

    @Test public void originalGlideReadingCanBeRestoredAfterAuto() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"auto");
        Glide.typePrediction("よろしい","",model,new QwertyCorrection.Match("よろしく",true));
        assertEquals("よろしく",text());
        assertEquals("よろしい",SoftCommit.qwertyChoice().replacement);
        tapVisibleForm("よろしい");
        finishJapanese("よろしく","よろしい");
    }

    @Test public void autoGlideCanUndoOnlyTheLastReadingAfterKanji() throws Exception {
        glideKeys("今日も","きょうも");
        mode(Settings.QWERTY_JA,"auto");
        Glide.typePrediction("よろしい","きょうも",model,new QwertyCorrection.Match("よろしく","よろしくね",true));
        assertEquals("今日もよろしく",text());
        assertEquals("今日もよろしい",SoftCommit.qwertyChoice().replacement);
        assertEquals("今日もよろしくね",SoftCommit.qwertyChoice().alternative);
        tapVisibleForm("今日もよろしい");
        finishJapanese("今日もよろしく","今日もよろしい");
    }

    @Test public void changingKanjiCancelsTheOldGlideAlternative() throws Exception {
        glideKeys("今日も","きょうも");
        Glide.typePrediction("よろしい","きょうも",model,new QwertyCorrection.Match("よろしく",false));
        assertEquals("今日もよろしく",SoftCommit.qwertyChoice().replacement);
        ic.setComposingText("京もよろしい",1);
        SoftCommit.qwertyReading("京もよろしい","きょうもよろしい");
        assertNull(SoftCommit.qwertyChoice());
        finishJapanese("京もよろしい","京もよろしい");
    }

    @Test public void secondGlideChoiceCommitsExactlyOnce() throws Exception {
        glideKeys();
        Glide.typePrediction("よろしい","",model,new QwertyCorrection.Match("よろしく","よろしくね",false));
        assertEquals("よろしい",text());
        assertEquals("よろしくね",SoftCommit.qwertyChoice().alternative);
        tapVisibleForm("よろしくね");
        finishJapanese("よろしい","よろしくね");
    }

    // Start at the boundary between native-model readiness and touch tracking.
    // The following MOVE, CANCEL, UP and recovered taps all use Glide.Frame.
    private final StringBuilder received = new StringBuilder();
    private void replayKeyboard() throws Exception {
        keyboard(true,false);
        ime.active = ic;
        field(Glide.class,"overlay").set(null, new Glide.Overlay(host));
        for (int i=0; i<26; i++) {
            View v = keys.getChildAt(i);
            v.setOnTouchListener((key,ev) -> {
                if (ev.getActionMasked() == MotionEvent.ACTION_UP) received.append(key.getContentDescription());
                return true;
            });
        }
    }
    private void sendSlideEvent(int action, int x, int y, long t) {
        MotionEvent ev = MotionEvent.obtain(100,t,action,x,y,0);
        try { root.dispatchTouchEvent(ev); } finally { ev.recycle(); }
    }
    // An address/search editor and a plain field that delegates completion
    // to its host must not require either delete switch or a correction model.
    private static EditorInfo searchBox() {
        EditorInfo box=normal();
        box.inputType=0x280011; // URI + NO_SUGGESTIONS, including a newer flag
        box.imeOptions=0x12000002; // GO, NO_EXTRACT_UI, NO_FULLSCREEN
        return box;
    }

    @Test public void addressBarDrawsPathOnlyWhenGboardTrailEnabled() throws Exception {
        replayKeyboard();
        ime.info=searchBox();
        android.content.SharedPreferences prefs=host.createDeviceProtectedStorageContext()
                .getSharedPreferences(host.getPackageName()+"_preferences",0);
        final int[] paths={0};
        android.graphics.Canvas canvas=new android.graphics.Canvas(){
            @Override public void drawPath(android.graphics.Path path, android.graphics.Paint paint){
                paths[0]++;
                assertTrue("positive stroke",paint.getStrokeWidth()>0);
                assertTrue("visible stroke",(paint.getColor()>>>24)>0);
            }
        };
        Glide.Overlay overlay=(Glide.Overlay)field(Glide.class,"overlay").get(null);
        try {
            for(boolean visible:new boolean[]{false,true}){
                prefs.edit().putBoolean("pref_gesture_preview_trail",visible).commit();
                long t=android.os.SystemClock.uptimeMillis();
                sendSlideEvent(MotionEvent.ACTION_DOWN,55,520,t);
                Glide.beginTrack(55,520,t);
                sendSlideEvent(MotionEvent.ACTION_MOVE,155,520,t+60);
                try {
                    assertEquals("tracking",2,field(Glide.class,"state").getInt(null));
                    assertEquals("trail setting",visible,field(Glide.class,"trailOn").getBoolean(null));
                    paths[0]=0;
                    overlay.onDraw(canvas);
                    assertEquals("paths drawn",visible?1:0,paths[0]);
                } finally {
                    sendSlideEvent(MotionEvent.ACTION_CANCEL,155,520,t+70);
                }
            }
        } finally {
            prefs.edit().remove("pref_gesture_preview_trail").commit();
        }
    }

    @Test public void addressBarRespectsGlideOffAndRejectsChangedField() throws Exception {
        replayKeyboard();
        ime.info=searchBox();
        mode(Settings.GLIDE_MODE,"off");
        sendSlideEvent(MotionEvent.ACTION_DOWN,55,520,100);
        Glide.beginTrack(55,520,100);
        assertNull(field(Glide.class,"gesture").get(null));
        sendSlideEvent(MotionEvent.ACTION_CANCEL,55,520,122);
        mode(Settings.GLIDE_MODE,"on");
        queueSlip();ime.info.fieldId++;finishSlip();
        assertEquals("",received.toString());
        queueSlip();ime.info.inputType=InputType.TYPE_CLASS_TEXT;finishSlip();
        assertEquals("",received.toString());
    }

    private void startSlip() throws Exception {
        sendSlideEvent(MotionEvent.ACTION_DOWN,55,520,100);
        Glide.beginTrack(55,520,100);
        sendSlideEvent(MotionEvent.ACTION_MOVE,81,520,170);
        assertEquals(2,field(Glide.class,"state").getInt(null));
    }
    private void queueSlip() throws Exception {
        startSlip();
        sendSlideEvent(MotionEvent.ACTION_UP,82,520,198);
        assertEquals("",received.toString());
    }
    private void finishSlip() {
        ShadowLooper.idleMainLooper(120,java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    @Test public void movingAcrossBoundaryRestoresJustTheOriginalKey() throws Exception {
        replayKeyboard();
        queueSlip();
        finishSlip();
        assertEquals("w",received.toString());
        assertNull(field(Glide.class,"gesture").get(null));
    }
    @Test public void changedConnectionDiscardsRecoveredKeyEvenWithSameEditorInfo() throws Exception {
        replayKeyboard();
        startSlip();
        ime.active = new BaseInputConnection(new View(ime),true);
        sendSlideEvent(MotionEvent.ACTION_UP,82,520,198);
        finishSlip();
        assertEquals("",received.toString());
    }

    @Test public void newFieldOrKeyLayoutRejectsQueuedTap() throws Exception {
        replayKeyboard();
        queueSlip();
        ime.info = normal();
        finishSlip();
        assertEquals("",received.toString());
        queueSlip();
        keys.getChildAt(1).offsetLeftAndRight(39);
        finishSlip();
        assertEquals("",received.toString());
    }

    private void addSecondFinger() {
        MotionEvent.PointerProperties[] pp = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for(int i=0;i<2;i++) {
            pp[i] = new MotionEvent.PointerProperties();
            pp[i].id = i;
            pp[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = i==0 ? 81 : 135;
            coords[i].y = 520;
            coords[i].pressure = coords[i].size = 1;
        }
        for(int action:new int[]{MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_POINTER_UP}) {
            MotionEvent event = MotionEvent.obtain(100,action==MotionEvent.ACTION_POINTER_DOWN?175:189,
                    action | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,pp,coords,
                    0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
            try { root.dispatchTouchEvent(event); } finally { event.recycle(); }
        }
        sendSlideEvent(MotionEvent.ACTION_UP,82,520,198);
    }
    @Test public void overlappingThumbsRecoverBothDownKeysInOrder() throws Exception {
        replayKeyboard();
        startSlip();
        addSecondFinger();
        finishSlip();
        assertEquals("wr",received.toString());
    }
    @Test public void fieldChangedByFirstThumbDiscardsSecond() throws Exception {
        replayKeyboard();
        keys.getChildAt(1).setOnTouchListener((v,ev) -> {
            if (ev.getActionMasked()==MotionEvent.ACTION_UP) {
                received.append('w');
                ime.info=normal();
            }
            return true;
        });
        startSlip();
        addSecondFinger();
        finishSlip();
        assertEquals("w",received.toString());
    }
    @Test public void slowReleaseDriftStillRestoresTheHeldKey() throws Exception {
        replayKeyboard();
        sendSlideEvent(MotionEvent.ACTION_DOWN,55,520,100);
        Glide.beginTrack(55,520,100);
        sendSlideEvent(MotionEvent.ACTION_MOVE,57,525,245);
        sendSlideEvent(MotionEvent.ACTION_MOVE,81,521,324);
        sendSlideEvent(MotionEvent.ACTION_UP,82,520,342);
        finishSlip();
        assertEquals("w",received.toString());
    }
    @Test public void sparseCurveNeedsEvidenceBeyondSmallStraightSlip() {
        java.util.List<float[]> path=java.util.Arrays.asList(new float[]{0,0,0},new float[]{55,43,42},
                new float[]{110,36,98});
        assertFalse(StrokeIntent.swipe(path,98,39,48));
        path=java.util.Arrays.asList(new float[]{0,0,0},new float[]{28,23,22},
                new float[]{55,43,42},new float[]{110,36,98});
        assertEquals(StrokeIntent.OFFER,StrokeIntent.classify(path,98,39,48));
        assertEquals(StrokeIntent.SEND,StrokeIntent.classify(path,198,39,48));
        assertTrue(StrokeIntent.swipe(path,98,39,48));
        assertFalse(StrokeIntent.swipe(path,41,39,48));
        assertFalse(StrokeIntent.swipe(java.util.Arrays.asList(new float[]{0,0,0},
                new float[]{30,13,50},new float[]{60,14,120}),120,39,48));
        assertTrue(StrokeIntent.swipe(java.util.Arrays.asList(new float[]{0,0,0},
                new float[]{0,-27,81},new float[]{0,-48,185}),185,39,48));
        assertFalse(StrokeIntent.swipe(java.util.Arrays.asList(new float[]{0,0,0},
                new float[]{0,-3,130},new float[]{4,-31,198}),198,39,48));
    }

    @Test public void fastGlideNeedsEnoughMovementToRuleOutTapJitter() {
        java.util.List<float[]> path=java.util.Arrays.asList(new float[]{0,0},new float[]{42,35},
                new float[]{142,48},new float[]{165,18});
        assertTrue(StrokeIntent.swipe(path,110,39,48));
        assertFalse(StrokeIntent.swipe(path,35,39,48));
        assertFalse(StrokeIntent.swipe(java.util.Arrays.asList(new float[]{0,0},new float[]{4,3},
                new float[]{16,7},new float[]{29,8}),140,39,48));
        assertFalse(StrokeIntent.swipe(java.util.Collections.emptyList(),100,39,48));
    }

    @Test public void glideRespectsOffAndSensitiveEditors() throws Exception {
        glideKeys();
        mode(Settings.QWERTY_JA,"off");
        assertNull(QwertyInput.predictor(ime));
        Glide.typePrediction("よろしい","",model,swipe("yoroshiku","よろしい"));
        assertEquals("よろしい",text());
        assertNull(SoftCommit.qwertyChoice());
        mode(Settings.QWERTY_JA,"auto");
        ime.info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        assertNull(QwertyInput.predictor(ime));
    }

    @Test public void glideSettingFollowsSystemOrOverridesIt() {
        assertTrue(Glide.glideEnabled(ime,true));
        assertFalse(Glide.glideEnabled(ime,false));
        mode(Settings.GLIDE_MODE,"on");
        assertTrue(Glide.glideEnabled(ime,false));
        mode(Settings.GLIDE_MODE,"off");
        assertFalse(Glide.glideEnabled(ime,true));
    }

    @Test public void manyOmittedVowelsAndConsistentDirectionAreSuggestions() {
        for (String[] pair:new String[][] {{"ARGTU","ありがとう"},{"ONEGISMS","おねがいします"},
                {"YPRPSJOLU","よろしく"}}) {
            QwertyCorrection.Match m=model.suggest(JAPANESE,japaneseDraft(pair[0],true));
            assertNotNull(pair[0],m);
            assertEquals(pair[0],pair[1],m.value);
            assertFalse(m.confident);
        }
    }

    private String numericTaps(String keysPressed) throws Exception {
        StringBuilder input=new StringBuilder();
        for (char c:keysPressed.toCharArray()) {
            int offset="qwertyuiopasdfghjklzxcvbnm".indexOf(c);
            if (offset<0) offset=28+KeyErrors.NUMBERS.indexOf(c);
            View v=keys.getChildAt(offset);
            key(v.getLeft()+v.getWidth()/2,v.getTop()+v.getHeight()/2);
            ic.setComposingText(japaneseDraft(input.append(c).toString(),true),1);
            ShadowLooper.idleMainLooper(70,java.util.concurrent.TimeUnit.MILLISECONDS);
        }
        return japaneseDraft(input.toString(),true);
    }

    @Test public void numberAndFurtherErrorsReachAllThreeManualSlots() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"on");
        Field weights=field(QwertyInput.class,"large");
        Object previous=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            for (String[] pair:new String[][] {{"6akaytsuku","たかくつく","1"},
                    {"tagayy8","いたがゆい","2"},{"jouh9uho","じょうほうほご","3"}}) {
                for(boolean choose:new boolean[]{false,true}) {
                    connection();
                    String draft=numericTaps(pair[0]);
                    finishExtra();
                    assertEquals(draft,text());
                    QwertyInput.Choice c=SoftCommit.qwertyChoice();
                    assertNotNull(pair[0],c);
                    assertFalse(c.selected);
                    assertEquals(pair[0],pair[1],c.at(Integer.parseInt(pair[2])));
                    if(choose)tapVisibleForm(pair[1]);
                    finishJapanese(draft,choose?pair[1]:draft);
                }
            }
        } finally { weights.set(null,previous); }
    }

    @Test public void numberRecoveryStopsOnLateOptOutAndNeverChangesDigitsByItself() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"on");
        Field weights=field(QwertyInput.class,"large");
        Object previous=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            String draft=numericTaps("6akaytsuku");
            finishExtra();
            assertNotNull(SoftCommit.qwertyChoice());
            assertTrue(SoftCommit.qwertySelect(SoftCommit.qwertyChoice(),1));
            Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NUMBERS,false).commit();
            finishJapanese(draft,draft);
            for(String setting:new String[]{Settings.QWERTY_NUMBERS,Settings.QWERTY_NET,
                    Settings.QWERTY_LITE,Settings.QWERTY_DEEP}) {
                connection();
                Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NUMBERS,true)
                        .putBoolean(Settings.QWERTY_NET,true).putBoolean(Settings.QWERTY_LITE,false)
                        .putString(Settings.QWERTY_DEEP,"on").commit();
                if(setting.equals(Settings.QWERTY_DEEP))mode(setting,"off");
                else Settings.prefs(ime).edit().putBoolean(setting,setting.equals(Settings.QWERTY_LITE)).commit();
                draft=numericTaps("6akaytsuku");
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertTrue(setting,c==null || !c.selected && !"たかくつく".equals(c.replacement) &&
                        !"たかくつく".equals(c.alternative) && !"たかくつく".equals(c.reserve));
                finishJapanese(draft,draft);
            }
        } finally { weights.set(null,previous); }
    }

    @Test public void ordinalWordsAreProtectedEvenWhenTheModelRecognizesAnotherWord() {
        for(String s:new String[]{"だい3しょう","だい３しょうから","だい9い","だい３ごう","だい1もんです",
                "だい5わ","だい４ぶ","だい8せつ","だい２しあい","だい1まく","だい6へんまで"}) {
            assertTrue(s,KeyErrors.countExpression(s));
            assertNull(s,KeyErrors.mixedKeys(s,true,false));
            assertNull(s,model.suggest(JAPANESE,s));
        }
    }

    @Test public void fiveOnTheNumberRowIsIncludedButOnlyOnRequest() throws Exception {
        keyboard(true,false,true);
        mode(Settings.QWERTY_JA,"auto");
        for (boolean choose : new boolean[]{false,true}) {
            connection();
            numericTaps("ariga5u");
            assertEquals("ありが5う",text());
            assertFalse(SoftCommit.qwertyChoice().selected);
            assertEquals("ありがとう",SoftCommit.qwertyChoice().replacement);
            if (choose) tapVisibleForm("ありがとう");
            finishJapanese("ありが5う",choose ? "ありがとう" : "ありが5う");
        }
    }

    @Test public void lastTapOnANumberAndLateOptOut() throws Exception {
        keyboard(false,false,true);
        mode(Settings.QWERTY_EN,"auto");
        key(39*8+19,473);
        ic.setComposingText("hell9",1);
        assertEquals("hello",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        SoftCommit.qwertySelect(SoftCommit.qwertyChoice(),true);
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NUMBERS,false).commit();
        space("hell9");
        assertEquals("hell9 ",text());
        connection();
        type(JAPANESE,"ありが５う");
        assertNull(SoftCommit.qwertyChoice());
        type(ENGLISH,"wrold");
        assertEquals("world",SoftCommit.qwertyChoice().replacement);
    }

    @Test public void numbersAreOnlyOfferedInPlausibleWords() {
        for(String s:new String[]{"ありが５う","ありが5おう","ありが４おう","ありがｔ９う"}) {
            QwertyCorrection.Match m=model.suggest(JAPANESE,s);
            assertNotNull(s,m);
            assertEquals(s,"ありがとう",m.value);
            assertFalse(m.confident);
        }
        assertEquals("今日もありがとう",model.suggest(JAPANESE,"今日もありが５う").value);
        assertEquals("おはよう",model.suggest(JAPANESE,"おは6う").value);
        assertEquals("Hello",model.suggest(ENGLISH,"H３llo").value);
        for(String s:new String[]{"2026","１２３４","11月12日","電話03","りんご5こ","2じかん","1,000円",
                "￥５００","Pixel10Pro","OAuth2","WiFi6","Android17","v1.0","Kotlin2","3D","2FA",
                "2026-12-28","12:40","ありがとう2","user5@example.org","https://w9rld","a1b2"}) {
            assertNull(s,model.suggest(JAPANESE,s));
            assertNull(s,model.suggest(ENGLISH,s));
        }
    }

    @Test public void incompleteWordsAreNotTruncatedOrChangedEvenInAutoMode() {
        mode(Settings.QWERTY_JA,"auto");
        for (String s:new String[]{"ていしゅつb","ていしゅつｂ","まちまし","おくりまし",
                "きょうしつk","よろしくおねがいしまし","きょうろよう","のいつける","まちじゅあす",
                "んいつける","はなはあずかしい","jかなしい","ｊかなしい","kありがとう","sたのしい"}) {
            connection();
            type(JAPANESE,s);
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertTrue(s,c==null || !c.selected);
            space(s);
            assertEquals(s,text().substring(0,text().length()-1));
        }
    }

    @Test public void candidateSearchMatchesOriginalKanaParser() {
        RomajiDetector converter=new RomajiDetector();
        java.util.Random rng=new java.util.Random(476093);
        for (int i=0;i<41000;i++) {
            StringBuilder input=new StringBuilder();
            if (i<17576) {
                int x=i;
                for(int j=0;j<3;j++,x/=26) input.append((char)('a'+x%26));
            } else {
                int size=1+rng.nextInt(28);
                String alphabet="aaeeiiuuooannnyywwkstthcghmbpdrfjzxlv";
                for(int j=0;j<size;j++) input.append(alphabet.charAt(rng.nextInt(alphabet.length())));
            }
            String s=input.toString();
            RomajiDetector.RomajiAnalysis word=converter.analyzeWord(s);
            String kana=word.isValid && word.partial.isEmpty() ? word.kana : converter.convertLenient(s,true);
            for(int j=0;j<kana.length();j++) if (kana.charAt(j)<'ぁ'||kana.charAt(j)>'ゖ') {
                kana=null;
                break;
            }
            assertEquals(s,kana,converter.candidateKana(s));
        }
    }

    @Test public void naturalEndingsAndCountersNeedNoOfferEvenWithNeuralEnhancement() {
        mode(Settings.QWERTY_JA,"auto");
        for (String s:new String[]{"まちません","はいりましょう","はじめたい","たべました","はなしから",
                "きょう5","あした９","1にち","3いんち","2かいめ","あさ5じ","りんご５こ","3ねんまで",
                "１にんずつ","2ふん","3ほん","4がつ","7じはん","はなしだよ","わたしなら"}) {
            connection();
            assertNull(s,model.suggest(JAPANESE,s));
            type(JAPANESE,s);
            assertNull(s,SoftCommit.qwertyChoice());
            space(s);
            // The existing IME uses a narrow space after ASCII, wide after kana.
            assertEquals(s+(s.charAt(s.length()-1)<128 ? " " : "　"),text());
        }
        for(String[] pair:new String[][]{{"あかる8","あかるい"},{"ありが５う","ありがとう"},
                {"でs7か","ですか"},{"ぎj7つ","ぎじゅつ"}}) {
            QwertyCorrection.Match m=model.suggest(JAPANESE,pair[0]);
            assertNotNull(pair[0],m);
            assertEquals(pair[0],pair[1],m.value);
            assertFalse(m.confident);
        }
    }

    @Test public void neuralUnknownReadingInCandidateBarRequiresSelection() throws Exception {
        assertFalse(model.knownReading("あおぞらでんしゃ"));
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        // The simulated looper advances 100 ms per key. Hold the worker
        // until the immediate candidate bar is checked, independent of CPU speed.
        java.util.concurrent.CountDownLatch hold=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch active=new java.util.concurrent.CountDownLatch(1);
        finishExtra();
        extraQueue().execute(()->{
            active.countDown();
            try { hold.await(10,java.util.concurrent.TimeUnit.SECONDS); }
            catch(InterruptedException stopped) { Thread.currentThread().interrupt(); }
        });
        String raw;
        try {
            assertTrue(active.await(5,java.util.concurrent.TimeUnit.SECONDS));
            raw=japaneseTaps("AOZORADRNSHA",true);
            assertNull(SoftCommit.qwertyChoice());
        } finally { hold.countDown(); }
        finishExtra();
        assertNull(model.suggest(JAPANESE,raw,true,false,null));
        assertEquals("あおぞらでんしゃ",SoftCommit.qwertyChoice().replacement);
        assertFalse(SoftCommit.qwertyChoice().selected);
        finishJapanese(raw,raw);
        connection();
        raw=japaneseTaps("AOZORADRNSHA",true);
        finishExtra();
        tapVisibleForm("あおぞらでんしゃ");
        finishJapanese(raw,"あおぞらでんしゃ");
        connection();
        Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NET,false).commit();
        raw=japaneseTaps("AOZORADRNSHA",true);
        assertNull(SoftCommit.qwertyChoice());
        finishJapanese(raw,raw);
    }

    @Test public void modelAddsMissingAndAdjacentKeysWithoutAutomaticEdits() {
        assertFalse(model.suggest(JAPANESE,"りぃうかい").confident);
        for(String[] pair:new String[][]{{"せんtくもんp","せんたくもの"},
                {"しょんkんせん","しんかんせん"},{"なつまtsり","なつまつり"},
                {"ひこうきgも","ひこうきぐも"},{"hpしぞらさんぽ","ほしぞらさんぽ"}}) {
            assertNull(pair[0],model.suggest(JAPANESE,pair[0],true,false,null));
            QwertyCorrection.Match m=model.suggest(JAPANESE,pair[0]);
            assertNotNull(pair[0],m);
            assertFalse(m.confident);
            assertEquals(pair[0],pair[1],m.value);
            assertNull(pair[1],model.suggest(JAPANESE,pair[1]));
        }
    }

    @Test public void leadingKeyOfKanaNounNeedsConfirmation() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        for(String[] row:new String[][]{{"iryoukai","いりょうかい","りょうかい"},
                {"zashita","ざした","あした"}}) {
            connection();
            String typed=edgeTaps(true,row[0],"........".substring(0,row[0].length()));
            assertEquals(row[1],typed);
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(c);
            assertFalse(c.selected);
            assertEquals(row[2],c.replacement);
            finishJapanese(typed,typed);
        }
    }

    private static java.util.concurrent.ThreadPoolExecutor extraQueue() throws Exception {
        return (java.util.concurrent.ThreadPoolExecutor)field(QwertyInput.class,"extraWorker").get(null);
    }

    private static void finishExtra() throws Exception {
        java.util.concurrent.ThreadPoolExecutor queue=extraQueue();
        long until=System.nanoTime()+10_000_000_000L;
        while (!queue.getQueue().isEmpty() && System.nanoTime()<until) Thread.sleep(1);
        assertTrue(queue.getQueue().isEmpty());
        queue.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    @Test public void delayedModelCannotChangeANewFieldModeSelectionOrCommit() throws Exception {
        Field field=field(QwertyInput.class,"large");
        Object before=field.get(null);
        try {
            field.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            mode(Settings.QWERTY_DEEP,"on");
            mode(Settings.QWERTY_JA,"auto");
            String raw="むさびりくう";
            type(JAPANESE,raw);
            mode(Settings.QWERTY_DEEP,"off");
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            mode(Settings.QWERTY_DEEP,"on");
            type(JAPANESE,raw);
            ime.info=normal();
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            type(JAPANESE,raw);
            ime.info.inputType|=InputType.TYPE_TEXT_VARIATION_PASSWORD;
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            ime.info=normal();
            type(JAPANESE,raw);
            type(JAPANESE,"ありgとう");
            QwertyInput.Choice first=SoftCommit.qwertyChoice();
            assertNotNull(first);
            assertTrue(SoftCommit.qwertySelect(first,0));
            finishExtra();
            assertTrue(SoftCommit.qwertyChoice().explicit);
            assertFalse(SoftCommit.qwertyChoice().selected);
            type(JAPANESE,raw);
            space(raw);
            finishExtra();
            assertEquals(raw+"　",text());
            assertNull(SoftCommit.qwertyChoice());
        } finally { field.set(null,before); }
    }

    @Test public void stalledWorkerNeverBlocksTypingOrQueuesOldReadings() throws Exception {
        Field field=field(QwertyInput.class,"large");
        Object before=field.get(null);
        java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ThreadPoolExecutor queue=extraQueue();
        try {
            field.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            mode(Settings.QWERTY_DEEP,"on");
            mode(Settings.QWERTY_JA,"auto");
            queue.execute(()->{
                started.countDown();
                try { release.await(8,java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(3,java.util.concurrent.TimeUnit.SECONDS));
            for(int i=0;i<12;i++) type(JAPANESE,"むさびりくう");
            assertEquals(1,queue.getQueue().size());
            assertEquals("むさびりくう",text());
            assertNull(SoftCommit.qwertyChoice());
            type(JAPANESE,"ありがとう");
            assertTrue(queue.getQueue().isEmpty());
            type(JAPANESE,"むさびりくう");
            release.countDown();
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(c);
            assertFalse(c.selected);
            assertTrue(SoftCommit.qwertySelect(c,1));
            assertTrue(ic.commitText("むさびりくう",1));
            assertEquals("むさぼりくう",text());
        } finally { release.countDown(); field.set(null,before); }
    }

    @Test public void largeModelFillsOnlyAnUnusedSlotAndFollowsSwitches() throws Exception {
        assertFalse(QwertyInput.deepEnabled(ime,false,false));
        assertTrue(QwertyInput.deepEnabled(ime,false,true));
        assertFalse(QwertyInput.deepEnabled(ime,true,true));
        mode(Settings.QWERTY_DEEP,"on");
        assertTrue(QwertyInput.deepEnabled(ime,false,false));
        assertFalse(QwertyInput.deepEnabled(ime,true,true));
        assertTrue(RomanNet.BUILT_IN_BYTES<=1_000_000_000L);
        assertNotNull(RomanModels.Full.NETWORK);
        Field field=field(QwertyInput.class,"large");
        Object previous=field.get(null);
        try {
            field.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            mode(Settings.QWERTY_JA,"auto");
            type(JAPANESE,"むさびりくう");
            assertNull(SoftCommit.qwertyChoice());
            finishExtra();
            assertNotNull(SoftCommit.qwertyChoice());
            assertEquals("むさぼりくう",SoftCommit.qwertyChoice().replacement);
            assertFalse(SoftCommit.qwertyChoice().selected);
            mode(Settings.QWERTY_DEEP,"off");
            assertFalse(QwertyInput.deepEnabled(ime,false,true));
            // The compact ranker can now solve this word independently.
            type(JAPANESE,"むさびりくう");
            finishExtra();
            assertEquals("むさぼりくう",SoftCommit.qwertyChoice().replacement);
            assertFalse(SoftCommit.qwertyChoice().selected);
            type(JAPANESE,"きょうひす");
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            mode(Settings.QWERTY_DEEP,"on");
            type(JAPANESE,"きょうひす");
            finishExtra();
            assertEquals("きょうしつ",SoftCommit.qwertyChoice().replacement);
            assertFalse(SoftCommit.qwertyChoice().selected);
            type(JAPANESE,"ありがとう");
            assertNull(SoftCommit.qwertyChoice());
            Settings.prefs(ime).edit().putBoolean(Settings.QWERTY_NET,false).commit();
            type(JAPANESE,"むさびりくう");
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
        } finally { field.set(null,previous); }
    }

    @Test public void omissionRescoreDoesNotCommitUntilSelected() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object previous=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_DEEP,"on");
            for(String mode:new String[]{"auto",QwertyCorrection.SUGGEST}) {
                mode(Settings.QWERTY_JA,mode);
                for (String[] pair:new String[][]{{"MONOMORI","ものもらい","2"},
                        {"MIIKAKO","みみかき","2"},{"SHAWTA","しゃれた","3"}}) {
                    for(boolean select:new boolean[]{false,true}) {
                        connection();
                        String draft=japaneseTaps(pair[0],true);
                        finishExtra();
                        QwertyInput.Choice c=SoftCommit.qwertyChoice();
                        assertNotNull(pair[0],c);
                        assertEquals(pair[0],pair[1],c.at(Integer.parseInt(pair[2])));
                        assertFalse(c.selected);
                        assertEquals(draft,text());
                        if(select)tapVisibleForm(pair[1]);
                        finishJapanese(draft,select?pair[1]:draft);
                    }
                }
            }
            mode(Settings.QWERTY_JA,"off");
            connection();
            String raw=japaneseTaps("MIIKAKO",true);
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            finishJapanese(raw,raw);
        } finally {weights.set(null,previous);}
    }

    @Test public void threeSlipsAndTwoConsecutiveOmissionsStayManualAcrossTapAndCommit() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object previous=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_JA,"auto");
            mode(Settings.QWERTY_DEEP,"on");
            for (String[] pair:new String[][]{{"MACHIASE","まちあわせ"},{"SHINJAMAENN","しんかんせん"},
                    {"STAKUMONO","せんたくもの"},{"DOUBIRAUENN","どうぶつえん"}}) {
                String draft=japaneseTaps(pair[0],true);
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertNotNull(pair[0],c);
                assertEquals(pair[1],c.replacement);
                assertFalse(c.selected);
                assertEquals(draft,text());
                if ("STAKUMONO".equals(pair[0])) finishJapanese(draft,draft);
                else {
                    tapVisibleForm(pair[1]);
                    finishJapanese(draft,pair[1]);
                }
                connection();
            }
            mode(Settings.QWERTY_DEEP,"off");
            String draft=japaneseTaps("SHINJAMAENN",true);
            finishExtra();
            assertNull(SoftCommit.qwertyChoice());
            finishJapanese(draft,draft);
        } finally {
            weights.set(null,previous);
        }
    }

    @Test public void rankerHandlesTwoSlipsAndOmissionsThroughRealKeyViews() throws Exception {
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        mode(Settings.QWERTY_DEEP,"off");
        for (String[] pair:new String[][]{{"SHINJNSENN","しんかんせん"},{"MACHIWADE","まちあわせ"},
                {"SEBAKUMONO","せんたくもの"}}) {
            String raw=japaneseTaps(pair[0],true);
            finishExtra();
            QwertyInput.Choice c=SoftCommit.qwertyChoice();
            assertNotNull(raw,c);
            assertEquals(pair[1],c.replacement);
            assertFalse(c.selected);
            assertEquals(raw,text());
            if ("SEBAKUMONO".equals(pair[0])) finishJapanese(raw,raw);
            else {
                tapVisibleForm(pair[1]);
                finishJapanese(raw,pair[1]);
            }
            connection();
        }
        for(String s:new String[]{"しろいねこ","あかいうた","おおきなうた","あさひうた"})
            assertNull(s,model.suggest(JAPANESE,s));
    }

    @Test public void jointRankerSuppliesOmissionsAndKeepsChoicesStable() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object old=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_JA,"auto");
            mode(Settings.QWERTY_DEEP,"on");
            for (String[] pair:new String[][]{{"ATEGOMI","かていごみ"},{"SEOOMU","せおいこむ"},
                    {"TAUYUUS","つゆくさ"},{"TOTTSUKUAUI","とっつきやすい"},{"KYOUHISU","きょうしつ"}}) {
                connection();
                String draft=japaneseTaps(pair[0],true);
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertNotNull(pair[0],c);
                assertEquals(pair[0],pair[1],c.replacement);
                assertFalse(c.selected);
                tapVisibleForm(pair[1]);
                assertEquals(draft,text());
                finishJapanese(draft,pair[1]);
            }
            for (int i=0;i<=3;i++) {
                connection();
                String draft=japaneseTaps("DAISUAKU",true);
                QwertyInput.Choice first=SoftCommit.qwertyChoice();
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertNotNull(c);
                assertEquals(4,c.size());
                assertFalse(c.selected);
                assertEquals("だいすうがく",c.reserve);
                if (i==1 && first!=null) {
                    assertTrue(c.includes(first));
                    assertTrue(SoftCommit.qwertySelect(first,1));
                } else if (i>0) tapVisibleForm(c.at(i));
                assertEquals(draft,text());
                finishJapanese(draft,c.at(i));
                assertFalse(SoftCommit.qwertySelect(c,1));
            }
            for (String setting:new String[]{Settings.QWERTY_NET,Settings.QWERTY_LITE,Settings.QWERTY_DEEP}) {
                connection();
                boolean lite=setting.equals(Settings.QWERTY_LITE);
                if (setting.equals(Settings.QWERTY_DEEP)) mode(setting,"off");
                else Settings.prefs(ime).edit().putBoolean(setting,lite).commit();
                String draft=japaneseTaps("DAISUAKU",true);
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertTrue(setting,c==null || c.reserve==null);
                finishJapanese(draft,draft);
                if (setting.equals(Settings.QWERTY_DEEP)) mode(setting,"on");
                else Settings.prefs(ime).edit().putBoolean(setting,!lite).commit();
            }
        } finally { weights.set(null,old); }
    }

    @Test public void pressedOldTokenIsValidOnlyWhileChipsAreAppended() {
        QwertyInput.Choice a=new QwertyInput.Choice("よあかた","よかった",null,0,false);
        QwertyInput.Choice b=new QwertyInput.Choice("よあかた","よかった","おやかた",0,false,a);
        QwertyInput.Choice c=new QwertyInput.Choice("よあかた","よかった","おやかた","よあけがた",0,false,b,0);
        assertTrue(c.includes(a)); assertTrue(c.includes(b)); assertTrue(c.includes(c));
        assertFalse(a.includes(c)); assertFalse(c.includes(null));
        assertFalse(c.includes(new QwertyInput.Choice("よあかた","よかった",null,0,false)));
    }

    @Test public void supplementalSlotPreservesFirstTapButNotAStaleChip() throws Exception {
        mode(Settings.QWERTY_JA,"suggest");
        mode(Settings.QWERTY_DEEP,"off");
        type(JAPANESE,"きれかr");
        QwertyInput.Choice old=SoftCommit.qwertyChoice();
        assertNotNull(old);
        assertEquals("これから",old.replacement);
        finishExtra();
        assertTrue(SoftCommit.qwertySelect(old,1));
        assertEquals("これから",SoftCommit.qwertyChoice().replacement);
        type(JAPANESE,"きれかr");
        assertFalse(SoftCommit.qwertySelect(old,1));
    }

    @Test public void readingIndexAndPackedLinesPreserveDictionaryBoundaries() {
        dev.mozkey.bridge.meltype.PackedWordSet set=dev.mozkey.bridge.meltype.PackedWordSet.fromLines(
                "# first\nかえる\t0\r\nあるく\nやま\nはしる\t2\nあるく\n",true);
        assertEquals(4,set.count());
        assertTrue(set.contains("かえる"));
        assertTrue(set.contains("はしる"));
        assertTrue(set.hasPrefix("ある"));
        assertFalse(set.contains("かえる\t0"));
        assertNotNull(ReadingIndex.INSTANCE);
        assertFalse(ReadingIndex.INSTANCE.complete(ReadingIndex.INSTANCE.root));
    }

    private void stateBeforeEnglish(String shown,String reading,char last,boolean picked) {
        SoftCommit.qwertyKey(JAPANESE,false,last,(char)0);
        assertTrue(ic.setComposingText(shown,1));
        SoftCommit.qwertySegments(shown,reading,java.util.Collections.singletonList(
                new String[]{shown,reading,"0"}),picked);
        SoftCommit.qwertyAlphabetPage();
    }
    private void mixedDraft(String raw,String en){
        for(int i=0;i<en.length();i++) {
            SoftCommit.qwertyKey(ENGLISH,false,Character.toLowerCase(en.charAt(i)),(char)0);
            assertTrue(ic.setComposingText(raw+en.substring(0,i+1),1));
        }
    }

    @Test public void mixedFinalNOnKeyboardOffersPreviousJapaneseSurfaceOnlyByTap() throws Exception {
        keyboard(true,false);
        Settings.prefs(ime).edit().putString(Settings.QWERTY_JA,"auto").putString(Settings.QWERTY_EN,"auto").commit();
        key(214,616); // N
        ic.setComposingText("パソコン",1);
        SoftCommit.qwertySegments("パソコン","ぱそこん",java.util.Collections.singletonList(
                new String[]{"パソコン","ぱそこん","0"}),false);
        key(20,719);
        keys.getChildAt(26).setContentDescription("かな入力キーボード");
        String suffix="USB";
        for(int i=0;i<suffix.length();i++){
            int[] xs={253,58,175},ys={520,568,616};
            key(xs[i],ys[i]);
            ic.setComposingText("ぱそこn"+suffix.substring(0,i+1),1);
        }
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);
        assertFalse(c.selected);
        assertEquals("パソコンUSB",c.replacement);
        assertEquals("ぱそこnUSB",text());
        tapVisibleForm("パソコンUSB");
        key(140,720);
        assertTrue(ic.commitText("ぱそこnUSB",1));
        assertEquals("パソコンUSB",text());
    }

    @Test public void mixedPrefixMustBeExactAndCapturedOnTheSameEditor() {
        stateBeforeEnglish("写真","しゃしん",'n',false);
        mixedDraft("しゃすn","JPEG");
        assertNull(SoftCommit.qwertyChoice());
        connection();
        stateBeforeEnglish("写真","しゃしん",'n',false);
        ime.info=normal();
        mixedDraft("しゃしn","JPEG");
        assertNull(SoftCommit.qwertyChoice());
        connection();
        stateBeforeEnglish("写真","しゃしん",'n',false);
        SoftCommit.qwertyKey(null,false);
        mixedDraft("しゃしn","JPEG");
        assertNull(SoftCommit.qwertyChoice());
    }

    @Test public void mixedDigitsUrlsExpiryAndLiteralNRemainUnchanged() {
        assertNull(AlphabetBoundary.start(ime.info,"n","ん",0));
        assertNull(AlphabetBoundary.start(ime.info,"Node","のーどん",0));
        assertNull(AlphabetBoundary.start(ime.info,"写真","しゃし",0));
        for(String s:new String[]{"3","@",".","-","/"," "}) {
            AlphabetBoundary b=AlphabetBoundary.start(ime.info,"通信","つうしん",100);
            assertFalse(b.advance(ime.info,s.charAt(0),101));
        }
        AlphabetBoundary b=AlphabetBoundary.start(ime.info,"通信","つうしん",100);
        assertFalse(b.advance(ime.info,'a',7000));
        stateBeforeEnglish("写真","しゃしん",'i',false);
        mixedDraft("しゃしn","JPEG");
        assertNull(SoftCommit.qwertyChoice());
    }
    @Test public void mixedRetainsPriorKanjiAndExactLatinCase() {
        stateBeforeEnglish("電子連","でんしれん",'n',false);
        mixedDraft("電子れn","AI");
        SoftCommit.qwertySegments("電子れnAI","でんしれnAI",java.util.Arrays.asList(
                new String[]{"電子","でんし","0"},new String[]{"れnAI","れnAI","0"}),false);
        QwertyInput.Choice c=SoftCommit.qwertyChoice();
        assertNotNull(c);assertEquals("電子連AI",c.replacement);
        assertTrue(SoftCommit.qwertySelect(c,1));
        SoftCommit.qwertyKey(null,true);
        assertTrue(ic.commitText("電子れnAI。",1));
        assertEquals("電子連AI。",text());
    }
    @Test public void mixedNeverDuplicatesAnAlreadyCorrectConversion() {
        stateBeforeEnglish("パソコン","ぱそこん",'n',false);
        mixedDraft("パソコン","USB");
        assertNull(SoftCommit.qwertyChoice());
        SoftCommit.qwertyKey(null,true);
        assertTrue(ic.commitText("パソコンUSB",1));
        assertEquals("パソコンUSB",text());
    }
    @Test public void singleNRequiresACompleteUniqueKeyMatch() {
        TouchModel engine=new TouchModel();
        TouchEvidence keys=new TouchEvidence();
        for(char c:"hikrimn".toCharArray())keys.tap(c,(char)0);
        String text="ひkりmん",normal=RomajiDetector.lettersForReading(text,false);
        assertEquals("hikrimnn",normal);
        assertEquals("hikrimn",engine.spelling(text,keys,normal));
        assertNull(engine.spelling("ひkりmんを",keys,normal));
        keys.tap('n',(char)0);
        assertNull(engine.spelling(text,keys,normal));
    }
    @Test public void convertedSingleNCandidateRequiresManualTap() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object saved=weights.get(null);
        try{
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_JA,"auto");
            mode(Settings.QWERTY_DEEP,"on");
            for(boolean pick:new boolean[]{false,true}) {
                connection();
                edgeTaps(true,"hikrimn",".......");
                ic.setComposingText("非k里mん",1);
                SoftCommit.qwertySegments("非k里mん","ひkりmん",java.util.Arrays.asList(
                        new String[]{"非k","ひk","0"},new String[]{"里","り","0"},new String[]{"mん","mん","0"}),false);
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertNotNull(c);assertFalse(c.selected);
                assertTrue(c.replacement+"/"+c.alternative+"/"+c.reserve, "ひかりもの".equals(c.replacement) || "ひかりもの".equals(c.alternative) ||
                        "ひかりもの".equals(c.reserve));
                if(pick)tapVisibleForm("ひかりもの");
                SoftCommit.qwertyKey(null,true);
                assertTrue(ic.commitText("非k里mん",1));
                assertEquals(pick?"ひかりもの":"非k里mん",text());
            }
        }finally{weights.set(null,saved);}
    }
    @Test public void honorificOnOneConvertedSegmentKeepsOriginal() throws Exception {
        java.util.List<String[]> parts=java.util.Collections.singletonList(new String[]{"お寿司","おすし","0"});
        assertTrue(model.convertedHonorific("お寿司","おすし",parts));
        assertFalse(model.convertedHonorific("おすし","おすし",parts));
        assertFalse(model.convertedHonorific("お寿司","おすs",parts));
        assertFalse(model.convertedHonorific("お寿司","おすし",java.util.Arrays.asList(
                new String[]{"お","お","0"},new String[]{"寿司","すし","0"})));
        keyboard(true,false);
        mode(Settings.QWERTY_JA,"auto");
        edgeTaps(true,"osushi","......");
        ic.setComposingText("お寿司",1);
        SoftCommit.qwertySegments("お寿司","おすし",parts,false);
        finishExtra();
        assertNull(SoftCommit.qwertyChoice());
        SoftCommit.qwertyKey(null,true);
        ic.commitText("お寿司",1);
        assertEquals("お寿司",text());
    }
    @Test public void crossingReturnMayOfferButDoesNotSendALetter() {
        java.util.List<float[]> hook=java.util.Arrays.asList(new float[]{0,0,0},new float[]{.1f,.36f,48},
            new float[]{.21f,.73f,128},new float[]{-.08f,.42f,193},new float[]{-.32f,.17f,273});
        assertEquals(StrokeIntent.OFFER,StrokeIntent.classify(hook,273,1,1));
        java.util.List<float[]> slip=java.util.Arrays.asList(new float[]{0,0,0},new float[]{.01f,.02f,85},
            new float[]{.05f,.17f,194},new float[]{.21f,.77f,216},new float[]{-.32f,.17f,274});
        assertEquals(StrokeIntent.TAP,StrokeIntent.classify(slip,274,1,1));
    }

    @Test public void twoMissingKeysRemainManualInFourthSlot() throws Exception {
        Field weights=field(QwertyInput.class,"large");
        Object prior=weights.get(null);
        try {
            weights.set(null,new NeuralCorrection(RomanModels.Full.NETWORK));
            keyboard(true,false);
            mode(Settings.QWERTY_JA,"auto");
            mode(Settings.QWERTY_DEEP,"on");
            for(boolean pick:new boolean[]{false,true}) {
                connection();
                String shown=edgeTaps(true,"urireru",".......");
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertNotNull(c);assertFalse(c.selected);
                assertEquals(5,c.size());
                assertEquals("うりきれる",c.at(4));
                assertFalse(SoftCommit.qwertySelect(c,5));
                if(pick)tapVisibleForm(c.label(4),"うりきれる",320);
                finishJapanese(shown,pick?"うりきれる":shown);
                assertFalse(SoftCommit.qwertySelect(c,4));
            }
            for(String guard:new String[]{Settings.QWERTY_TOUCH,Settings.QWERTY_STRONG,
                    Settings.QWERTY_NET,Settings.QWERTY_LITE}) {
                connection();
                boolean lite=guard.equals(Settings.QWERTY_LITE);
                Settings.prefs(ime).edit().putBoolean(guard,lite).commit();
                String shown=edgeTaps(true,"urireru",".......");
                finishExtra();
                QwertyInput.Choice c=SoftCommit.qwertyChoice();
                assertTrue(guard,c==null || c.extra==null);
                finishJapanese(shown,shown);
                Settings.prefs(ime).edit().putBoolean(guard,!lite).commit();
            }
        } finally { weights.set(null,prior); }
    }

    @Test public void aSlipOnReleaseRemainsATapAtDifferentKeySizes() {
        for(float scale:new float[]{.8f,1f,1.65f}) {
            float w=39*scale,h=48*scale;
            for(int ms:new int[]{190,262,360}) {
                java.util.List<float[]> slip=new java.util.ArrayList<>();
                java.util.List<float[]> intended=new java.util.ArrayList<>();
                for(int k=0;k<=16;k++){
                    double f=k/16.0;
                    float at=(float)Math.round(ms*f);
                    float drift=1.11f*(float)Math.pow(f,3);
                    float glide=1.11f*(float)(.5-.5*Math.cos(f*Math.PI));
                    slip.add(new float[]{w*4,h*(2+drift),at});
                    intended.add(new float[]{w*4,h*(2+glide),at});
                }
                assertEquals(StrokeIntent.TAP,StrokeIntent.classify(slip,ms,w,h));
                assertEquals(StrokeIntent.SEND,StrokeIntent.classify(intended,ms,w,h));
            }
            java.util.List<float[]> roll=java.util.Arrays.asList(
                new float[]{0,0,0},new float[]{w*.66f,0,50},
                new float[]{w*.80f,h*.06f,102},new float[]{w*.44f,0,190},new float[]{w*.11f,0,236});
            assertEquals(StrokeIntent.TAP,StrokeIntent.classify(roll,236,w,h));
        }
    }

    private String text() { return editor.getEditable().toString(); }
    private void saveFit(float dx,float dy)throws Exception{
        java.util.concurrent.atomic.AtomicBoolean saved=new java.util.concurrent.atomic.AtomicBoolean();
        TapProfiles.save(ime,false,TapCalibrationTest.train(dx,dy),
                TapProfiles.generation(),saved::set);
        TapCoachTest.drain();ShadowLooper.idleMainLooper(30,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertTrue(saved.get());
    }
    private void typeBrief(String context) throws Exception {
        String[] rows=GlideSamples.rows(2);
        float[] path=GlideSamples.stroke(2);
        GlideAlternatives review=new GlideAlternatives();
        QwertyCorrection.Match before=JapaneseGlide.predict(model,rows[0],rows,path,
                GlideSamples.layout(),true,review);
        String spare=review.suggest(rows[0],path,before);
        QwertyCorrection.Match ordinary=spare==null ? before : JapaneseGlide.append(rows[0],before,spare);
        BriefPaths.Plan plan=BriefPaths.plan(review.shortTrace,rows[0],path,ordinary);
        assertNotNull(plan);
        assertEquals("とき",plan.word);
        assertEquals("とき",plan.apply(rows[0],ordinary).extra);
        Glide.typePrediction(rows[0],context,model,before,spare,plan);
        ShadowLooper.idleMainLooper(180,java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @Test public void twoValidReadingsKeepAmbiguousVowelCorrectionManual() throws Exception {
        keyboard(true, false);
        mode(Settings.QWERTY_JA, "auto");
        String draft = japaneseTaps("MATAAITA", false);
        assertEquals("またあいた", draft);
        finishExtra();
        QwertyInput.Choice offer = SoftCommit.qwertyChoice();
        assertNotNull(offer);
        assertFalse(offer.selected);
        assertEquals("またあした", offer.replacement);
        finishJapanese(draft, draft);
    }
}
