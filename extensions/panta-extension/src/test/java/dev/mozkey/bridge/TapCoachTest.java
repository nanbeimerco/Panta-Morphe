// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;
import static dev.mozkey.bridge.SettingsScreensTest.find;
import static dev.mozkey.bridge.SettingsScreensTest.shows;
import dev.mozkey.bridge.TapCalibration.Profile;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w400dp-h800dp-mdpi",manifest=Config.NONE)
public class TapCoachTest {
    private TutorialActivity a;
    private View screen;
    private TapCoach coach;
    private QwertyInputTest.Ime ime;
    private final Map<Character,RectF> keys=new HashMap<>();
    private final RectF eight=new RectF(273,0,311,46);

    static void tick(){
        ShadowLooper.idleMainLooper(450,TimeUnit.MILLISECONDS);
    }
    static void drain()throws Exception{
        CountDownLatch done=new CountDownLatch(1);
        java.lang.reflect.Field worker=TapProfiles.class.getDeclaredField("worker");
        worker.setAccessible(true);
        ((java.util.concurrent.Executor)worker.get(null)).execute(done::countDown);
        assertTrue(done.await(8,TimeUnit.SECONDS));
        tick();
    }
    static void press(View screen,String label){
        TextView button=find(screen,label);
        assertNotNull(label,button);
        assertTrue(label,button.performClick());tick();
    }
    static TapCoach open(TutorialActivity a)throws Exception{
        View root=a.getWindow().getDecorView();
        press(root,TapCoach.TITLE);
        drain();
        Field f=TutorialActivity.class.getDeclaredField("coach");
        f.setAccessible(true);
        TapCoach c=(TapCoach)f.get(a);
        assertNotNull(c);
        return c;
    }
    static void bind(TutorialActivity a,QwertyInputTest.Ime ime)throws Exception{
        bind(a,ime,TapCalibration.DRILLS[0][1]);
    }
    private static void bind(TutorialActivity a,QwertyInputTest.Ime ime,String target)throws Exception{
        View screen=a.getWindow().getDecorView();
        TextView t=find(screen,target);
        assertNotNull(t);
        assertTrue(t.onCheckIsTextEditor());
        assertTrue(t.hasFocus());
        if(!t.hasWindowFocus()){
            Object impl=View.class.getMethod("getViewRootImpl").invoke(t);
            Method focus=impl.getClass().getDeclaredMethod("windowFocusChanged",boolean.class);
            focus.setAccessible(true);focus.invoke(impl,true);tick();
        }
        assertTrue(t.hasWindowFocus());
        ime.info=new EditorInfo();
        ime.info.packageName=a.getPackageName();
        ime.active=t.onCreateInputConnection(ime.info);
        assertNotNull(ime.active);
        assertNotNull(TapCoach.current(ime));
        assertTrue(Tutorial.active());
    }
    @Before public void setup()throws Exception{
        ime=Robolectric.buildService(QwertyInputTest.Ime.class).get();
        Settings.prefs(ime).edit().clear().putString(Settings.QWERTY_JA,"suggest").commit();
        InputMode.forget();
        drain();TapProfiles.invalidate();
        a=Robolectric.buildActivity(TutorialActivity.class).setup().get();
        screen=a.getWindow().getDecorView();
        coach=open(a);
        String[] rows={"qwertyuiop","asdfghjkl","zxcvbnm"};
        for(int y=0;y<rows.length;y++){
            for(int x=0;x<rows[y].length();x++){
                keys.put(rows[y].charAt(x),new RectF(39*x,48*(y+1),39*x+38,48*(y+1)+46));
            }
        }
    }
    @After public void close()throws Exception{
        if(coach!=null)coach.dispose();
        if(a!=null)a.finish();
        drain();
        TapProfiles.invalidate();
        Settings.prefs(ime).edit().clear().commit();
        tick();
        assertFalse(Tutorial.active());
    }
    private void start()throws Exception{
        press(screen,"測定を始める");
        bind(a,ime);
    }
    private void contact(char ch,float dx,float dy,int end,float move){
        RectF r=keys.get(ch);
        float x=r.centerX()+r.width()*dx,y=r.centerY()+r.height()*dy;
        MotionEvent down=MotionEvent.obtain(10,11,MotionEvent.ACTION_DOWN,x,y,0);
        assertTrue(coach.down(down,keys,1));down.recycle();
        MotionEvent up=MotionEvent.obtain(10,14,end,x+move,y,0);
        coach.finishContact(up);up.recycle();
    }
    private void tap(char ch){contact(ch,.23f,-.16f,MotionEvent.ACTION_UP,0);}
    private void complete(){
        for(String[] d:TapCalibration.DRILLS)
            for(char ch:d[1].toCharArray())tap(ch);
        tick();
        assertTrue(shows(screen,"測定が終わりました"));
        assertNull(TapCoach.current(ime));
        assertFalse(Tutorial.active());
    }
    private File file(boolean wide){
        return TapProfiles.file(a,wide).getBaseFile();
    }
    private void apply(boolean wide,Profile fit,boolean expected)throws Exception{
        Boolean[] saved=new Boolean[1];
        TapProfiles.save(a,wide,fit,TapProfiles.generation(),b->saved[0]=b);
        drain();assertEquals(expected,saved[0]);
    }

    @Test public void asksBeforeWritingReopensAndDeletesOnlyThisOrientation()throws Exception{
        assertFalse(file(false).exists());
        start();complete();
        assertFalse(file(false).exists());
        press(screen,"保存せずに戻る");
        assertNull(TapProfiles.current(false));
        start();complete();
        press(screen,"この調整を保存");drain();
        assertTrue(shows(screen,"調整を保存しました"));
        assertEquals(62,file(false).length());
        assertEquals(62,TapProfiles.payloadBytes());
        assertFalse(file(true).exists());
        Profile fit=TapProfiles.current(false);
        assertTrue(fit.shift('i',false)>0);
        assertTrue(fit.shift('o',true)<0);
        apply(true,TapCalibrationTest.train(-.18f,0),true);
        TapProfiles.invalidate();TapProfiles.warm(a);drain();
        assertArrayEquals(fit.encoded(),TapProfiles.current(false).encoded());
        assertTrue(TapProfiles.current(true).shift('i',false)<0);
        assertEquals(124,TapProfiles.payloadBytes());
        press(screen,"もう一度測る");bind(a,ime);tap('a');
        press(screen,"中止");
        assertArrayEquals(fit.encoded(),TapProfiles.current(false).encoded());
        press(screen,"この向きの調整を消す");
        ((AlertDialog)ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        drain();
        assertNull(TapProfiles.current(false));assertFalse(file(false).exists());
        assertNotNull(TapProfiles.current(true));assertTrue(file(true).exists());
        press(screen,"使い方に戻る");
        assertTrue(shows(screen,TapCoach.TITLE));
        coach=open(a);
        start();
        a.onBackPressed();tick();
        assertFalse(Tutorial.active());
        assertTrue(shows(screen,TapCoach.TITLE));
    }

    @Test public void extraPracticeCombinesBothRoundsOnlyWithConsent()throws Exception{
        start();complete();
        press(screen,"追加で10語を測る");
        bind(a,ime,TapCalibration.MORE[0][1]);
        assertTrue(shows(screen,"91 / 210 打"));
        assertFalse(file(false).exists());
        for(String[] word:TapCalibration.MORE)
            for(char c:word[1].toCharArray())contact(c,-.11f,.08f,MotionEvent.ACTION_UP,0);
        assertTrue(shows(screen,"210 打"));
        assertFalse(shows(screen,"追加で10語を測る"));
        assertFalse(file(false).exists());
        press(screen,"この調整を保存");drain();
        // First round was right, second was slightly left. Keeping the two
        // rounds together prevents an abrupt reversal from the last batch.
        Profile p=TapProfiles.current(false);
        assertTrue(p.shift('a',false)>=0 && p.shift('a',false)<13);
        assertEquals(62,file(false).length());
    }

    @Test public void staleSavesCannotUndoEraseAndCorruptedRecordsAreIgnored()throws Exception{
        Profile fit=TapCalibrationTest.train(.25f,0);
        apply(false,fit,true);apply(true,fit,true);
        try(java.io.RandomAccessFile out=new java.io.RandomAccessFile(file(false),"rw")){
            out.seek(13);out.writeByte(123);
        }
        TapProfiles.invalidate();TapProfiles.warm(a);drain();
        assertNull(TapProfiles.current(false));
        assertNotNull(TapProfiles.current(true));
        long stale=TapProfiles.generation();
        apply(false,null,true);apply(true,null,true);TapProfiles.invalidate();
        assertNull(TapProfiles.current(true));
        Boolean[] saved=new Boolean[1];
        TapProfiles.save(a,true,fit,stale,ok->saved[0]=ok);
        drain();
        assertEquals(Boolean.FALSE,saved[0]);
        assertFalse(file(false).exists());assertFalse(file(true).exists());
        assertEquals(0,TapProfiles.payloadBytes());
        assertNull(TapProfiles.current(true));
    }

    @Test public void historyRestrictionsBlockTraining()throws Exception{
        Profile fit=TapCalibrationTest.train(.25f,0);
        Settings.prefs(a).edit().clear().putBoolean("use_history_suggest",false).commit();
        apply(false,fit,false);
        Settings.prefs(a).edit().clear().putString("history_learning_level","NO_HISTORY").commit();
        apply(false,fit,false);
        press(screen,"測定を始める");
        assertTrue(shows(screen,"測定には"));
        assertFalse(Tutorial.active());
    }

    @Test public void rejectsOtherFieldsProtectedInputDragsAndOldContacts()throws Exception{
        start();EditorInfo e=ime.info;
        String owner=e.packageName;
        e.packageName="another.app";assertNull(TapCoach.current(ime));
        e.packageName=owner;e.fieldId++;assertNull(TapCoach.current(ime));
        e.fieldId--;e.imeOptions|=EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        assertNull(TapCoach.current(ime));
        e.imeOptions=0;e.inputType|=InputType.TYPE_TEXT_VARIATION_PASSWORD;
        assertNull(TapCoach.current(ime));
        e.inputType=InputType.TYPE_CLASS_TEXT;
        e.privateImeOptions="another-target";assertNull(TapCoach.current(ime));
        e.privateImeOptions=Tutorial.FIELD;assertSame(coach,TapCoach.current(ime));
        e.privateImeOptions=null;
        assertTrue(Tutorial.isField(e));
        assertSame(coach,TapCoach.current(ime));
        int id=e.fieldId;e.fieldId=View.NO_ID;
        assertSame(coach,TapCoach.current(ime)); // independent marker survives
        android.os.Bundle tag=e.extras;e.extras=null;
        assertNull(TapCoach.current(ime)); // neither a marker nor a field ID
        e.fieldId=id;e.privateImeOptions=Tutorial.FIELD;
        assertSame(coach,TapCoach.current(ime));
        e.extras=new android.os.Bundle(tag);
        e.extras.putInt("dev.mozkey.bridge.tap_lesson",id+1);
        assertNull(TapCoach.current(ime));
        e.extras=tag;
        contact('a',0,0,MotionEvent.ACTION_CANCEL,0);
        contact('a',0,0,MotionEvent.ACTION_UP,32);
        tap('p');
        assertTrue(shows(screen,"もう一度タップ"));
        assertTrue(shows(screen,"　　0 / "));
        tap('a');tap('o');assertTrue(shows(screen,"　　2 / "));
        press(screen,"この語をやり直す");
        assertTrue(shows(screen,"　　0 / "));
        coach.pause();assertNull(TapCoach.current(ime));
        assertFalse(file(false).exists());
        start();
        EditorInfo fresh=ime.info;
        ime.info=e;assertNull(TapCoach.current(ime));
        ime.info=fresh;assertSame(coach,TapCoach.current(ime));
    }

    private void twoThumbs(int action,char first,char second){
        MotionEvent.PointerProperties[] ids=new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] c=new MotionEvent.PointerCoords[2];
        for(int i=0;i<2;i++){
            ids[i]=new MotionEvent.PointerProperties();ids[i].id=i;
            ids[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            RectF box=keys.get(i==0?first:second);
            c[i]=new MotionEvent.PointerCoords();c[i].x=box.centerX();c[i].y=box.centerY();
        }
        MotionEvent e=MotionEvent.obtain(1,3,action,2,ids,c,0,0,1,1,0,0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
        if(e.getActionMasked()==MotionEvent.ACTION_POINTER_DOWN)assertTrue(coach.down(e,keys,1));
        else coach.finishContact(e);
        e.recycle();
    }

    @Test public void overlappingThumbsKeepDownOrderAndWindowLossDropsPending()throws Exception{
        start();
        RectF r=keys.get('a');
        MotionEvent first=MotionEvent.obtain(1,2,MotionEvent.ACTION_DOWN,r.centerX(),r.centerY(),0);
        assertTrue(coach.down(first,keys,1));first.recycle();
        int second=1<<MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        twoThumbs(MotionEvent.ACTION_POINTER_DOWN|second,'a','o');
        assertTrue(shows(screen,"　　1 / "));
        twoThumbs(MotionEvent.ACTION_POINTER_UP|second,'a','o');
        assertTrue(shows(screen,"　　2 / "));
        MotionEvent up=MotionEvent.obtain(1,5,MotionEvent.ACTION_UP,r.centerX(),r.centerY(),0);
        coach.finishContact(up);up.recycle();
        r=keys.get('i');
        MotionEvent next=MotionEvent.obtain(6,7,MotionEvent.ACTION_DOWN,r.centerX(),r.centerY(),0);
        assertTrue(coach.down(next,keys,1));next.recycle();
        a.onWindowFocusChanged(false);
        up=MotionEvent.obtain(6,8,MotionEvent.ACTION_UP,r.centerX(),r.centerY(),0);
        coach.finishContact(up);up.recycle();
        assertTrue(shows(screen,"　　2 / "));
        tap('i');assertTrue(shows(screen,"　　3 / "));
    }

    private char near(Profile p,char hit,float u,float v){
        RectF r=hit=='8'?eight:keys.get(hit);
        return TapGeometry.neighbor(p,keys,r,hit,r.left+u*r.width(),r.top+v*r.height(),1);
    }

    @Test public void actualKeyRectanglesControlAlignmentAndDrift(){
        Profile p=TapCalibrationTest.train(.22f,-.21f);
        assertEquals('i',near(p,'o',.15f,.5f));
        assertEquals('k',near(p,'i',.5f,.89f));
        assertEquals('i',near(p,'8',.5f,.68f));
        assertEquals(0,near(p,'8',.5f,.5f));
        assertEquals(0,near(p,'o',.15f,.14f)); // corner
        assertEquals(0,near(p,'o',.5f,.5f));
        assertEquals(0,near(p,'u',.85f,.5f));
        assertEquals(0,near(p,'k',.5f,.12f));
        assertEquals(0,near(p,'o',-.1f,.5f));
        keys.get('i').offset(-19,0);
        assertEquals(0,near(p,'8',.6f,.68f));
        assertEquals(0,near(p,'o',.15f,.5f));
        keys.get('q').right=70;
        assertEquals(0,near(p,'p',.15f,.5f));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void drawsCompactScreens()throws Exception{
        Bitmap out=Bitmap.createBitmap(1080,620,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(out);
        canvas.drawColor(new SettingsActivity.Palette(a).background);
        for(int i=0;i<3;i++){
            if(i==1)start();
            if(i==2)complete();
            int h=i==1?320:620;
            coach.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
            coach.layout(0,0,360,h);
            canvas.save();canvas.translate(i*360,0);
            canvas.clipRect(0,0,360,h);coach.draw(canvas);canvas.restore();
        }
        File dest=new File("build/tap-lesson.png");
        dest.getParentFile().mkdirs();
        try(FileOutputStream stream=new FileOutputStream(dest)){
            assertTrue(out.compress(Bitmap.CompressFormat.PNG,100,stream));
        }
    }
}
