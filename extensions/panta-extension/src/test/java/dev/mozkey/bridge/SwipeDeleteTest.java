// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import static org.junit.Assert.*;
import static android.view.MotionEvent.*;
import android.app.Activity;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.SurroundingText;
import android.widget.FrameLayout;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/** Only synthetic input. Dispatch DOWN/MOVE/UP through the same frame as the keyboard.
 * The underlying key intentionally deletes on DOWN, to catch leaked presses. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w400dp-h800dp-mdpi",manifest=Config.NONE)
public class SwipeDeleteTest {
    public static class Ime extends InputMethodService {
        EditorInfo info=normal();
        InputConnection active;
        @Override public InputConnection getCurrentInputConnection(){return active;}
        @Override public EditorInfo getCurrentInputEditorInfo(){return info;}
    }
    static EditorInfo normal(){
        EditorInfo e=new EditorInfo();
        e.inputType=InputType.TYPE_CLASS_TEXT;
        e.packageName="test.editor";
        return e;
    }
    static final class SoftKeyView extends View {
        SoftKeyView(Activity h,String name){super(h);setContentDescription(name);}
    }
    static final class Editor extends BaseInputConnection {
        int reads, writes, rightDeletes;
        boolean deny, stall, legacy, unavailable, oversized, denyRestore;
        int restores;
        @Override public boolean commitText(CharSequence text,int cursor) {
            restores++;
            return !denyRestore && super.commitText(text,cursor);
        }
        Runnable beforeRead;
        Editor(Ime ime){super(new View(ime),true);}
        @Override public SurroundingText getSurroundingText(int b,int a,int flags){
            reads++;
            if(beforeRead!=null){Runnable r=beforeRead;beforeRead=null;r.run();}
            if(oversized)return super.getSurroundingText(1000,1000,flags);
            return legacy?null:super.getSurroundingText(b,a,flags);
        }
        @Override public CharSequence getTextBeforeCursor(int n,int flags){
            reads++;
            return unavailable?null:super.getTextBeforeCursor(n,flags);
        }
        @Override public CharSequence getTextAfterCursor(int n,int flags){
            reads++;
            return unavailable?null:super.getTextAfterCursor(n,flags);
        }
        @Override public boolean deleteSurroundingText(int b,int a){
            writes++;
            rightDeletes+=a;
            return !deny && (stall || super.deleteSurroundingText(b,a));
        }
    }
    private Activity host;
    private Ime ime;
    private Editor editor;
    private InputConnection ic;
    private FrameLayout keys;
    private Glide.Frame root;
    private View bs;
    private int downs,ups,cancels;
    private long time;
    private static Field field(Class<?> c,String name)throws Exception{
        Field f=c.getDeclaredField(name); f.setAccessible(true);return f;
    }
    @SuppressWarnings("unchecked")
    private List<String[]> parts()throws Exception{
        return (List<String[]>)field(SegmentStrip.class,"segments").get(null);
    }
    private View key(String label,int x,int y,int width){
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(width,46);
        lp.leftMargin=x;lp.topMargin=y;
        View v=new SoftKeyView(host,label);
        keys.addView(v,lp);
        return v;
    }
    private void connect(String text){
        editor=new Editor(ime);
        if(!text.isEmpty())editor.commitText(text,1);
        ime.active=ic=SoftCommit.wrap(editor);
        SoftCommit.fixSelection(0,0,text.length(),text.length(),-1,-1);
        editor.restores=editor.reads=editor.writes=0;
    }
    @Before public void setUp()throws Exception{
        ime=Robolectric.buildService(Ime.class).get();
        field(SegmentStrip.class,"service").set(null,ime);
        field(QwertyInput.class,"model").set(null,null);
        Settings.prefs(ime).edit().clear().putBoolean(Settings.SWIPE_DELETE,true).commit();
        InputMode.forget();
        host=Robolectric.buildActivity(Activity.class).setup().get();
        keys=new FrameLayout(host);
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};
        for(int j=0;j<3;j++)for(int i=0;i<rows[j].length();i++)
            key(rows[j].substring(i,i+1),39*i,500+48*j,38);
        bs=key("削除",320,596,70);
        bs.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==ACTION_DOWN){downs++;ic.deleteSurroundingText(1,0);}
            if(e.getActionMasked()==ACTION_UP)ups++;
            if(e.getActionMasked()==ACTION_CANCEL)cancels++;
            return true;
        });
        root=new Glide.Frame(host);
        root.addView(keys);
        Glide.attach(root,keys);
        host.setContentView(root,new ViewGroup.LayoutParams(400,800));
        root.measure(View.MeasureSpec.makeMeasureSpec(400,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));
        root.layout(0,0,400,800);
        connect("私は学校に行きました。");
    }
    @After public void tearDown()throws Exception{
        root.dispatchWindowFocusChanged(false);
        host.finish();
        ShadowLooper.idleMainLooper(1,TimeUnit.SECONDS);
        for(String n:new String[]{"current","currentTarget"})field(SoftCommit.class,n).set(null,null);
        for(String n:new String[]{"frame","gboard","sampleKey","gesture","overlay"})field(Glide.class,n).set(null,null);
        field(SegmentStrip.class,"service").set(null,null);
        parts().clear();
        Settings.prefs(ime).edit().clear().commit();
        InputMode.forget();
    }
    private void send(int action,float x,float y){
        if(action==ACTION_DOWN)time=100;
        MotionEvent ev=MotionEvent.obtain(100,time+=17,action,x,y,0);
        try{root.dispatchTouchEvent(ev);}finally{ev.recycle();}
    }
    private void down(){send(ACTION_DOWN,357,616);}
    private void move(float x){send(ACTION_MOVE,x,616);}
    private void up(float x){send(ACTION_UP,x,616);}
    private void pref(String key,String value){Settings.prefs(ime).edit().putString(key,value).commit();}
    private String text(){return editor.getEditable().toString();}
    private void idle(int ms){ShadowLooper.idleMainLooper(ms,TimeUnit.MILLISECONDS);}

    @Test public void hysteresisRestoresAndAllowsRepeat(){
        down();move(344);
        assertEquals("私は学校に行きました。",text());
        assertEquals(0,editor.reads);
        move(320);assertEquals("私は学校に",text());
        move(323);move(328);
        assertEquals(0,editor.restores);
        move(348);assertEquals("私は学校に行きました。",text());
        move(320);idle(800);
        assertEquals("私は学校に",text());
        move(279);assertEquals("私は",text());
        move(239);assertEquals("",text());
        up(239);
        assertEquals(4,editor.writes);assertEquals(1,editor.restores);assertEquals(0,downs);assertEquals(0,ups);
    }
    @Test public void restoreFromEmptyThenReverse() {
            connect("私は学校に行きました。");
        int y=616;
            send(ACTION_DOWN,357,y);
            send(ACTION_MOVE,220,y);assertEquals("",text());
            send(ACTION_MOVE,277,y);assertEquals("私は",text());
            send(ACTION_MOVE,308,y);assertEquals("私は学校に",text());
            send(ACTION_MOVE,357,y);assertEquals("私は学校に行きました。",text());
            send(ACTION_MOVE,308,y);assertEquals("私は学校に",text());
            send(ACTION_UP,357,y);assertEquals("私は学校に行きました。",text());
            assertEquals(0,editor.rightDeletes);
            assertEquals(0,downs);
    }

    @Test public void draggingBeyondStartDoesNotRequireRetracingEmptySpace() {
        connect("one two");
        down();move(42);assertEquals("",text());
        move(47);assertEquals("",text());
        move(83);assertEquals("one ",text());
        move(124);assertEquals("one two",text());
        move(357);move(320);assertEquals("one ",text());
        up(357);assertEquals("one two",text());
    }

    @Test public void searchUrlAndWebFieldsAllowOnlyEditing() {
        int[] types={InputType.TYPE_TEXT_VARIATION_URI,InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                InputType.TYPE_TEXT_VARIATION_FILTER,InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE,
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
                        InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE};
        for(int type:types) {
            ime.info=normal();
            ime.info.imeOptions=EditorInfo.IME_ACTION_SEARCH;
            ime.info.inputType|=type;
            for(boolean old:new boolean[]{false,true}) {
                connect("one two three");
                editor.legacy=old;
                assertFalse(QwertyInput.safe(ime.info));
                down();move(277);assertEquals("one ",text());
                move(320);assertEquals("one two ",text());
                up(357);assertEquals("one two three",text());
                assertEquals(0,downs);
                assertEquals(0,editor.rightDeletes);
            }
        }
        ime.info.packageName="com.android.chrome";
        ime.info.inputType=0x280011;
        ime.info.imeOptions=0x12000002;
        connect("one two");
        down();move(320);assertEquals("one ",text());
        up(357);assertEquals("one two",text());

    }

    @Test public void restoreExactTextAndCursorBeforeSuffix() {
        for(String suffix:new String[]{"e\u0301","👩‍💻","🧑🏽‍💻","🇯🇵","hello!  ","行きました。"}) {
            String before="first "+suffix;
            connect(before+"右側");
            int cursor=before.length();
            editor.setSelection(cursor,cursor);SoftCommit.fixSelection(0,0,cursor,cursor,-1,-1);
            down();move(320);
            assertFalse(text().equals(before+"右側"));assertTrue(text().endsWith("右側"));
            up(357);assertEquals(before+"右側",text());
            assertEquals(cursor,android.text.Selection.getSelectionStart(editor.getEditable()));
            assertEquals(0,editor.rightDeletes);
        }
    }

    @Test public void oversizedAnswerClipsOnBothSidesAndRestores() {
        String before="first ".repeat(60)+"long word";
        String after=" end".repeat(30);
        connect(before+after);editor.oversized=true;
        editor.setSelection(before.length(),before.length());
        SoftCommit.fixSelection(0,0,before.length(),before.length(),-1,-1);
        down();move(320);assertEquals(before.substring(0,before.length()-4)+after,text());
        move(277);assertEquals("first ".repeat(60)+after,text());
        move(357);up(357);
        assertEquals(before+after,text());assertEquals(1,editor.restores);
    }

    @Test public void undoNeverCrossesAnEditSelectionFieldOrRelease() {
        connect("one two");down();move(320);editor.getEditable().replace(0,3,"xxx");up(357);
        assertEquals("xxx ",text());assertEquals(0,editor.restores);
        connect("one two");down();move(320);editor.setSelection(1,1);up(357);
        assertEquals("one ",text());assertEquals(0,editor.restores);
        connect("one");down();move(320);assertEquals("",text());
        editor.commitText("other",1);editor.setSelection(0,5);up(357);
        assertEquals("other",text());assertEquals(1,editor.restores);
        connect("one two");down();move(320);ime.info=normal();up(357);
        assertEquals("one ",text());
        connect("one two");down();move(320);editor.beforeRead=()->connect("new");up(357);
        assertEquals("new",text());assertEquals(0,editor.restores);
        connect("one two");down();move(320);send(ACTION_CANCEL,357,616);
        assertEquals("one ",text());assertEquals(0,editor.restores);
        connect("one two");down();move(320);up(320);down();move(390);up(390);
        assertEquals("one ",text());assertEquals(0,editor.restores);
    }

    @Test public void rejectedOrStaleEditsNeverDuplicateText() {
        connect("one two");editor.stall=true;down();move(320);up(357);
        assertEquals("one two",text());assertEquals(0,editor.restores);
        connect("one two");down();move(320);editor.denyRestore=true;
        move(357);move(320);up(357);
        assertEquals("one ",text());assertEquals(1,editor.restores);
    }

    @Test public void restoresDisplayedSegmentsWithoutLearningOrExtraCommit()throws Exception{
        connect("前");ic.setComposingText("東京都交通局",1);
        parts().add(new String[]{"東京都","とうきょうと","0"});
        parts().add(new String[]{"交通局","こうつうきょく","1"});
        down();move(277);assertEquals("前",text());
        move(320);assertEquals("前東京都",text());
        up(357);assertEquals("前東京都交通局",text());
        assertFalse(SoftCommit.sentenceOpen());
        ic.commitText("東京都交通局",1);
        assertEquals("前東京都交通局",text());
    }

    @Test public void crossingThreeInOneFrameIsOneEdit(){
        connect("one two three four");
        down();move(239);
        assertEquals("one ",text());assertEquals(1,editor.writes);
        up(239);assertEquals(0,downs);
    }
    @Test public void lateBatchedMoveAndBacktrack(){
        connect("one two three four");
        down();
        MotionEvent ev=MotionEvent.obtain(100,130,ACTION_MOVE,277,616,0);
        try {ev.addBatch(143,332,616,1,1,0);root.dispatchTouchEvent(ev);}
        finally {ev.recycle();}
        assertEquals("one two three ",text());move(277);up(277);
        assertEquals("one two ",text());assertEquals(2,editor.writes);
    }
    @Test public void fastFlickWithNoIntermediateSample(){
        down();up(320);
        assertEquals("私は学校に",text());assertEquals(0,downs);
    }
    @Test public void tapAndLongPressStayNative(){
        down();move(352);up(353);
        assertEquals("私は学校に行きました",text());
        assertEquals(1,downs);assertEquals(1,ups);
        down();idle(260);
        assertEquals(2,downs);
        up(357);assertEquals(2,ups);assertEquals(0,cancels);
    }
    @Test public void slowButMovingSwipeDoesNotBecomeLongPress(){
        down();move(338);idle(300);
        assertEquals(0,downs);assertEquals(0,editor.writes);
        move(311);assertEquals("私は学校に",text());up(311);
        down();move(337);up(337);
        assertEquals("私は学校に",text());assertEquals(0,downs);
    }
    @Test public void cancellationDoesNotAddOrRepeat(){
        down();send(ACTION_CANCEL,357,616);idle(300);assertEquals(0,editor.writes);
        down();move(320);send(ACTION_CANCEL,201,616);idle(300);
        assertEquals("私は学校に",text());assertEquals(1,editor.writes);
    }
    @Test public void offPassesThroughOnDown(){
        pref(Settings.SWIPE_DELETE,"false");
        down();assertEquals(1,downs);
        move(239);up(239);assertEquals("私は学校に行きました",text());
    }
    @Test public void distanceSelectableWithoutRestart(){
        pref(Settings.SWIPE_STEP,"wide");
        down();move(320);assertEquals("私は学校に行きました。",text());
        move(309);assertEquals("私は学校に",text());up(309);
        pref(Settings.SWIPE_STEP,"short");
        down();move(332);assertEquals("私は",text());up(332);
    }
    @Test public void movingUpOrRightDoesNotDelete(){
        down();send(ACTION_MOVE,313,543);up(313);
        down();move(387);up(387);
        assertEquals(0,editor.writes);
    }
    @Test public void switchedEditorOrRestartConsumesRemainder(){
        down();move(320);assertEquals("私は学校に",text());
        Editor prior=editor;
        connect("別の入力欄");move(230);up(230);
        assertEquals("別の入力欄",text());assertEquals(1,prior.writes);
        down();ime.info=normal();move(240);up(240);assertEquals(0,editor.writes);
    }
    @Test public void selectionOrTypingDuringDragStopsIt(){
        down();move(320);editor.setSelection(0,2);move(279);up(279);
        assertEquals("私は学校に",text());assertEquals(1,editor.writes);
        connect("one two three");
        down();move(320);ic.commitText("four",1);move(279);up(279);
        assertEquals("one two four",text());
    }
    @Test public void switchingInsideReadAndDelayedAcks(){
        down();Editor old=editor;
        editor.beforeRead=()->connect("safe");move(279);up(279);
        assertEquals(0,old.writes);assertEquals("safe",text());
        connect("one two three");
        down();move(320);SoftCommit.fixSelection(13,13,8,8,-1,-1);
        move(279);up(279);assertEquals("one ",text());
    }
    @Test public void cannotReadRejectedWriteAndSilentEditor(){
        down();editor.legacy=editor.unavailable=true;move(320);move(230);up(230);
        assertEquals(0,editor.writes);
        connect("one two three");editor.deny=true;
        down();move(320);move(230);up(230);
        assertEquals(1,editor.writes);assertEquals("one two three",text());
        connect("one two three");editor.stall=true;
        down();move(320);move(230);up(230);
        assertEquals(1,editor.writes);assertEquals("one two three",text());
    }
    @Test public void protectedFieldsNeverReadForTheGesture(){
        bs.setOnTouchListener((v,e)->{if(e.getAction()==ACTION_DOWN)downs++;return true;});
        for(int type:new int[]{InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD}){
            ime.info.inputType=InputType.TYPE_CLASS_TEXT|type;down();move(239);up(239);
        }
        ime.info=normal();ime.info.imeOptions=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        down();move(239);up(239);
        assertEquals(6,downs);assertEquals(0,editor.reads);assertEquals(0,editor.writes);
    }
    @Test public void punctuationKeyAndAzertyStayNative(){
        bs.setContentDescription("。");down();up(357);assertEquals(1,downs);
        bs.setContentDescription("Delete");
        keys.getChildAt(0).setContentDescription("a");keys.getChildAt(10).setContentDescription("q");
        down();assertEquals(2,downs);up(357);
    }
    @Test public void legacyEditorCursorRightHandSideSurvives(){
        connect("東京駅で友達と待ち合わせします。右の文");
        int pos=text().indexOf("右");
        editor.setSelection(pos,pos);SoftCommit.fixSelection(0,0,pos,pos,-1,-1);
        editor.legacy=true;
        down();move(320);assertEquals("東京駅で友達と右の文",text());
        move(279);assertEquals("東京駅で右の文",text());up(279);
        assertEquals(0,editor.rightDeletes);
    }
    @Test public void activeSegmentsAreAuthoritativeAndStaleEchoCannotRestore()throws Exception{
        connect("前");
        String draft="東京都交通局";
        assertTrue(ic.setComposingText(draft,1));
        parts().add(new String[]{"東京都","とうきょうと","0"});
        parts().add(new String[]{"交通局","こうつうきょく","1"});
        down();move(320);assertEquals("前東京都",text());
        assertFalse(SoftCommit.sentenceOpen());
        ic.setComposingText(draft,1);ic.commitText(draft,1);
        assertEquals("前東京都",text());
        move(279);assertEquals("前",text());up(279);
        ic.finishComposingText();ic.setComposingText("次",1);assertEquals("前次",text());
    }
    @Test public void staleSegmentsDoNotOverrideActualText()throws Exception{
        connect("既存");
        ic.setComposingText("学校に行きました。",1);
        parts().add(new String[]{"学","がく","0"});
        parts().add(new String[]{"生","せい","1"});
        down();move(320);assertEquals("既存学校に",text());move(279);up(279);
        assertEquals("既存",text());
    }
    @Test public void reusingSameConnectionDoesNotPermitNewFieldDuringRead(){
        editor.beforeRead=()->ime.info=normal();
        down();move(320);up(320);assertEquals(0,editor.writes);
        down();ime.info.fieldId++;move(320);up(320);assertEquals(0,editor.writes);
        down();ic.setSelection(0,0);idle(340);up(357);assertEquals(0,downs);
    }
    @Test public void stationaryHoldAfterDeletionHasNoTimerOrRetainedText()throws Exception{
        down();move(320);idle(800);move(319);up(319);idle(500);
        assertEquals(1,editor.writes);assertEquals(0,downs);
        Object swipe=field(Glide.Frame.class,"erase").get(root);
        for(String n:new String[]{"ime","connection","session","field","down"})
            assertNull(n,field(PhraseSwipe.class,n).get(swipe));
    }
    @Test public void secondPointerAndChangingDimensionsDiscardTheStream(){
        down();send(ACTION_POINTER_DOWN,350,616);move(239);up(239);
        assertEquals(0,editor.writes);
        down();root.layout(0,0,380,800);move(239);up(239);
        assertEquals(0,editor.writes);
    }
    @Test public void nativeLongPressCancellationAndDisabledDuringGesture(){
        down();idle(260);send(ACTION_CANCEL,350,616);
        assertEquals(1,downs);assertEquals(1,cancels);
        down();pref(Settings.SWIPE_DELETE,"false");move(320);up(320);
        assertEquals(1,editor.writes);
    }
    @Test public void noRightHandDeletionForBracketPairs(){
        connect("前()");editor.setSelection(2,2);SoftCommit.fixSelection(3,3,2,2,-1,-1);
        down();move(320);up(320);
        assertEquals("前)",text());assertEquals(0,editor.rightDeletes);
    }
    @Test public void newTapCanRetypeTheSameUnconfirmedSentence(){
        connect("前");ic.setComposingText("いぬ",1);
        down();move(321);up(321);assertEquals("前",text());
        send(ACTION_DOWN,18,517);send(ACTION_UP,18,517);
        ic.setComposingText("いぬ",1);assertEquals("前いぬ",text());
    }
    @Test public void cursorOrTextChangesBetweenSteps(){
        connect("one two three");
        down();move(320);editor.setSelection(4,4);move(279);up(279);
        assertEquals("one two ",text());assertEquals(1,editor.writes);
        connect("one two three");
        down();move(320);editor.getEditable().replace(0,3,"xyz");move(279);up(279);
        assertEquals("xyz two ",text());assertEquals(1,editor.writes);
    }
    @Test public void recognitionWithUsLabelsAndWideUnlabelledDelete(){
        bs.setContentDescription("Backspace");down();move(320);up(320);assertEquals("私は学校に",text());
        bs.setContentDescription("");down();move(320);up(320);assertEquals("私は",text());
    }
    @Test public void kanaAmbiguityAndSmallAlphabet(){
        boundaries("ねこが","ねています");
        boundaries("こどもが","あそんでいる");
        boundaries("みずを","のんでいます");
        boundaries("こんにちは","世界");
        boundaries("おはようございます");
        boundaries("ありがとうございます");
        boundaries("abc","1️⃣");
        boundaries("私は","学校に","行きました。");
    }

    private static void boundaries(String... parts){
        String text=String.join("",parts);
        int[] lengths=PhraseBreaks.plan(text,"",false,"",null);
        int end=text.length();
        for(int i=0;i<parts.length;i++){
            assertEquals(text,parts[parts.length-1-i],text.substring(end-lengths[i],end));
            end-=lengths[i];
        }
        assertEquals(0,end);
        assertEquals(0,lengths[parts.length]);
    }
    @Test public void japaneseEnglishAndMixed(){
        boundaries("今日は","いい","天気ですね。");
        boundaries("私は","コーヒーを","飲んでいます");
        boundaries("家族と","映画を","見に","行った");
        boundaries("新しい","キーボードを","使ってみました");
        boundaries("わたしは","がっこうに","いきます");
        boundaries("Pantaの","Pixel10Proで","打つ");
        boundaries("来週から","会社で","仕事を","始めます");
        boundaries("明日の","朝は","自転車で","出かけよう。");
        boundaries("hello ","world!  ");
        boundaries("you ","don't ","know.");
        boundaries("テスト。","\r\n","ABC123!","😀");
    }
    @Test public void oneCompleteGraphemeAtATime(){
        boundaries("前","👩‍💻","🇯🇵","👨‍👩‍👧‍👦","🙋🏽‍♂️","❤️");
        boundaries("テスト ","e\u0301");
        boundaries("か\u3099","😀");
        for(String[] x:new String[][]{{"a\uD83D","\uDC4D"},{"e","\u0301"},{"👩","‍💻"},{"😃","\uFE0F"},{"\r","\n"}})
            assertEquals(0,PhraseBreaks.plan(x[0],x[1],false,"",null)[0]);
    }
    @Test public void clippedRunAndLongTokenStopAtSafeBoundary(){
        assertEquals(0,PhraseBreaks.plan("word","",true,"",null)[0]);
        int[] p=PhraseBreaks.plan("clipped word","",true,"",null);
        assertEquals(4,p[0]);assertEquals(0,p[1]);
        assertEquals(0,PhraseBreaks.plan("x".repeat(49),"",false,"",null)[0]);
        assertEquals(0,PhraseBreaks.plan("a","",false,"bad",null)[0]);
        assertEquals(0,PhraseBreaks.plan("","",false,"",null)[0]);
    }
}
