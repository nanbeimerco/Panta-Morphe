// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Map;
import dev.mozkey.bridge.TapCalibration.Profile;
import dev.mozkey.bridge.TapCalibration.Sample;

/** Optional supervised lesson on the user's own keyboard. No editable text,
 * history, export or access to the editor of another screen. */
final class TapCoach extends ScrollView {
    static final String TITLE="QWERTYの指のずれを調整";
    private static final String ID="dev.mozkey.bridge.tap_lesson";
    private static TapCoach live;
    private final Activity owner;
    private final SettingsActivity.Palette c;
    private final Tutorial.Listener listener;
    private final Runnable back;
    private final LinearLayout body;
    private final boolean wide;
    private boolean disposed,working,measuring;
    private int step,at,width,height;
    private Sample done,word;
    private String[][] drills;
    private int targetCount;
    private long epoch;
    private Target target;
    private TextView progress,heading,feedback;

    TapCoach(Activity a,SettingsActivity.Palette colors,Tutorial.Listener lesson,Runnable back) {
        super(a);
        owner=a;c=colors;listener=lesson;this.back=back;
        wide=TapProfiles.wide(a);
        setFillViewport(true);
        body=new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20),dp(8),dp(20),dp(22));
        addView(body,new LayoutParams(-1,-2));
        TapProfiles.whenReady(a,()->{if(!disposed && !measuring && !working)home(null);});
    }

    private int dp(int value){return TutorialViews.dp(owner,value);}
    private LinearLayout.LayoutParams lp(int above){
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);
        l.topMargin=dp(above);return l;
    }
    private TextView label(String s,int sp,int ink,int gap,boolean bold) {
        TextView v=new TextView(owner);
        v.setText(s);v.setTextSize(sp);v.setTextColor(ink);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        body.addView(v,lp(gap));return v;
    }
    private TextView button(String text,boolean primary,Runnable action) {
        TextView v=TutorialViews.button(owner,text,primary?c.primary:c.surfaceHighest,
                primary?c.onPrimary:c.onSurface,action);
        v.setPadding(dp(8),0,dp(8),0);
        v.setAutoSizeTextTypeUniformWithConfiguration(12,16,1,TypedValue.COMPLEX_UNIT_SP);
        return v;
    }
    private void clearPage() {body.removeAllViews();scrollTo(0,0);}
    private String orientation(){return wide?"横画面":"縦画面";}
    private void home(String message) {
        clearPage();
        Profile saved=TapProfiles.current(wide);
        label("使い方　/　日本語 QWERTY",14,c.primary,0,true);
        label("指のずれを調整",28,c.onSurface,8,true);
        label("いつもの持ち方で10語打つと、指のずれを補正候補に反映できます。あとで10語追加できます。",16,c.onSurfaceVariant,12,false);
        label(orientation()+(saved==null?"　未調整":"　調整済み"),17,c.primary,20,true);
        if(saved!=null)label(describe(saved),15,c.onSurface,6,false);
        if(message!=null)label(message,15,c.primary,12,true);
        String reason=reason();
        if(reason==null) {
            body.addView(button(saved==null?"測定を始める":"もう一度測る",true,()->start(null)),lp(20));
        } else label(reason,15,c.onSurface,16,true);
        if(saved!=null)body.addView(button("この向きの調整を消す",false,this::confirmClear),lp(8));
        label("保存するのはキーごとの調整値とキーの大きさだけです。入力文やタッチ座標は保存しません。縦と横は別々に測れます。",14,c.onSurfaceVariant,14,false);
        if(!Settings.bool(owner,Settings.QWERTY_FIT,true))label("現在は「指のずれの調整を使う」がオフです。",14,c.primary,8,true);
        body.addView(button("使い方に戻る",false,back),lp(12));
    }

    private String reason(){
        if(InputMode.simple())return "日本語入力をライブ変換に切り替えてから、もう一度開いてください。";
        if(!TapProfiles.allowed(owner))return "測定には「学習」と「入力履歴から予測」をオンにしてください。";
        if(QwertyCorrection.OFF.equals(Settings.string(owner,Settings.QWERTY_JA,QwertyCorrection.OFF)) ||
                !Settings.bool(owner,Settings.QWERTY_STRONG,true) || !Settings.bool(owner,Settings.QWERTY_TOUCH,true))
            return "日本語の補正をオンにして、「日本語の補正を強化」と「隣の文字も候補に出す」を有効にしてください。";
        return null;
    }

    private void confirmClear(){
        new AlertDialog.Builder(owner).setTitle(orientation()+"の調整を消しますか？")
                .setMessage("もう一方の向きの調整値は残ります。")
            .setNegativeButton("戻る",null).setPositiveButton("消す",(d,i)->{
                epoch=TapProfiles.generation();save(null);
            }).show();
    }

    private void start(Sample first){
        if(disposed || working || measuring)return;
        if(reason()!=null){home(null);return;}
        if(first!=null && epoch!=TapProfiles.generation()){
            home("設定が変わりました。最初から測ってください。");return;
        }
        if(live!=null && live!=this)live.pause();
        clearPage();
        if(first==null){
            epoch=TapProfiles.generation();
            width=height=0;
        }
        done=first==null?new Sample():first;
        drills=first==null?TapCalibration.DRILLS:TapCalibration.MORE;
        targetCount=done.count+TapCalibration.count(drills);
        word=new Sample();at=step=0;
        measuring=true;live=this;
        Tutorial.set(owner,listener);
        progress=label("",14,c.primary,0,true);
        heading=label("",25,c.onSurface,8,true);
        target=new Target();
        body.addView(target,lp(8));
        feedback=label("",15,c.onSurfaceVariant,8,false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(TutorialViews.group(owner,new float[]{1,1},
                button("この語をやり直す",false,this::retry),
                button("中止",false,()->{stop();home("保存せずに中止しました。");})),lp(14));
        String current=android.provider.Settings.Secure.getString(owner.getContentResolver(),
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
        if(current!=null && !current.isEmpty() && !current.startsWith(owner.getPackageName()+"/")){
            label("測定にはPantaの日本語QWERTYを選んでください。",15,c.primary,12,true);
            body.addView(button("キーボードを選ぶ",false,()->{
                InputMethodManager m=owner.getSystemService(InputMethodManager.class);
                if(m!=null)m.showInputMethodPicker();
            }),lp(6));
        }
        showWord();target.requestFocus();
        Target field=target;
        post(()->{
            if(measuring && target==field && !disposed){
                InputMethodManager m=owner.getSystemService(InputMethodManager.class);
                if(m!=null){m.restartInput(field);m.showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);}
            }
        });
    }

    private String spelling(){return drills[step][1];}
    private void showWord(){
        String s=spelling();
        progress.setText((drills==TapCalibration.MORE?"追加　":"")+(step+1)+" / "+drills.length+
                "　　"+(done.count+word.count)+" / "+targetCount+" 打");
        heading.setText(drills[step][0]);
        SpannableString letters=new SpannableString(s);
        if(at>0)letters.setSpan(new ForegroundColorSpan(c.primary),0,at,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        letters.setSpan(new BackgroundColorSpan(c.primary),at,at+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        letters.setSpan(new ForegroundColorSpan(c.onPrimary),at,at+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        target.setText(letters);
        feedback.setText(at==0?"日本語QWERTYで、表示どおりにタップしてください。":"次は「"+s.charAt(at)+"」　そのまま続けてください。");
    }

    private void retry(){
        if(!measuring)return;
        clearPoint();word=new Sample();at=0;showWord();target.requestFocus();
    }

    private void results(Profile profile) {
        Sample first=drills==TapCalibration.DRILLS ? done:null;
        stop();clearPage();
        label(orientation()+"　/　"+targetCount+" 打",14,c.primary,0,true);
        label("測定が終わりました",26,c.onSurface,10,true);
        label(describe(profile),17,c.onSurface,16,true);
        label("測定した傾向から、辞書や活用に合う候補を増やします。追加候補は選んだときだけ反映されます。",16,c.onSurfaceVariant,12,false);
        body.addView(button("この調整を保存",true,()->save(profile)),lp(22));
        if(first!=null){
            body.addView(button("追加で10語を測る",false,()->start(first)),lp(8));
            label("測定回数が少ないキーも含め、計20語で調整します。",14,c.onSurfaceVariant,6,false);
        }
        body.addView(button("保存せずに戻る",false,()->home(null)),lp(8));
    }

    private static String describe(Profile profile){
        StringBuilder s=new StringBuilder();
        int first=-1;
        for(int pass=0;pass<2;pass++) {
            int selected=-1,best=0,delta=0;
            for(int i=0;i<52;i++){
                if(i%26==first)continue;
                int v=profile.shift((char)('a'+i%26),i>=26);
                if(Math.abs(v)>best){selected=i;best=Math.abs(v);delta=v;}
            }
            if(selected<0)break;
            first=selected%26;
            if(s.length()>0)s.append("　");
            s.append((char)('A'+first)).append(" は").append(selected<26?(delta>0?"右":"左"):(delta>0?"下":"上")).append("寄り");
        }
        return s.length()==0?"目立つずれはありません。標準の判定を使います。":s.toString();
    }

    private void save(Profile profile){
        if(disposed || working)return;
        working=true;clearPage();label("更新中…",18,c.onSurface,22,false);
        TapProfiles.save(owner,wide,profile,epoch,ok->{
            working=false;
            if(disposed)return;
            home(!ok?"更新できませんでした。学習設定と空き容量をご確認ください。":
                    profile==null?"標準の判定に戻しました。":"この向きの調整を保存しました。");
        });
    }

    void pause(){
        if(measuring){
            stop();
            if(!disposed)home("測定を中止しました。保存されている調整は変わりません。");
        }
    }
    void dispose(){disposed=true;stop();}
    private void stop(){
        if(!measuring)return;
        measuring=false;
        if(live==this){live=null;Tutorial.set(owner,null);}
        clearPoint();done=word=null;
        InputMethodManager m=owner.getSystemService(InputMethodManager.class);
        if(target!=null){
            target.clearFocus();
            if(m!=null)m.hideSoftInputFromWindow(target.getWindowToken(),0);
        }
        target=null;
    }

    // This is a keyboard anchor, not an editor. Only the lesson's prescribed
    // letters are ever shown. A different IME cannot feed training samples.
    private final class Target extends TextView {
        boolean connected;
        Target(){
            super(owner);
            setId(View.generateViewId());setFocusableInTouchMode(true);setFocusable(true);
            setSaveEnabled(false);setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            if(Build.VERSION.SDK_INT>=30)setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
            setTextSize(28);setTextColor(c.onSurface);setGravity(Gravity.CENTER);
            setTypeface(Typeface.MONOSPACE);setSingleLine(true);setMinimumHeight(dp(62));
            setAutoSizeTextTypeUniformWithConfiguration(15,28,1,TypedValue.COMPLEX_UNIT_SP);
            setPadding(dp(8),dp(5),dp(8),dp(5));
            GradientDrawable pill=new GradientDrawable();
            pill.setColor(c.surfaceHighest);pill.setCornerRadius(dp(20));setBackground(pill);
            setOnClickListener(v->{
                requestFocus();InputMethodManager m=owner.getSystemService(InputMethodManager.class);
                if(m!=null)m.showSoftInput(this,InputMethodManager.SHOW_IMPLICIT);
            });
        }
        @Override public boolean onCheckIsTextEditor(){return true;}
        @Override public InputConnection onCreateInputConnection(EditorInfo out){
            if(!measuring || target!=this)return null;
            out.inputType=InputType.TYPE_CLASS_TEXT;
            out.imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_ACTION_NONE;
            out.fieldId=getId();out.privateImeOptions=Tutorial.FIELD;
            if(out.extras==null)out.extras=new Bundle();
            out.extras.putInt(ID,getId());
            out.initialSelStart=out.initialSelEnd=0;
            connected=true;
            return new BaseInputConnection(this,false);
        }
    }

    // Both the keyboard and the activity live in this process. Require the
    // exact foreground target for each contact, including a second thumb.
    static TapCoach current(InputMethodService ime) {
        TapCoach t=live;
        if(t==null || ime==null || !Tutorial.active() || Looper.myLooper()!=Looper.getMainLooper() ||
                !t.measuring || t.disposed || t.target==null || !t.target.isShown() ||
                !t.target.hasWindowFocus() || !t.target.hasFocus() || t.owner.isFinishing() ||
                t.epoch!=TapProfiles.generation() || !TapProfiles.allowed(ime) ||
                TapProfiles.wide(ime)!=t.wide)return null;
        EditorInfo e=ime.getCurrentInputEditorInfo();
        return t.identify(e)?t:null;
    }

    // Some IMEs drop privateImeOptions or send a sentinel field ID. Verify
    // the generated ID independently. Never accept just a package and focus.
    static boolean target(EditorInfo e){
        if(Looper.myLooper()!=Looper.getMainLooper())return false;
        TapCoach t=live;
        return t!=null && t.measuring && t.target!=null && t.target.hasFocus() &&
                t.target.hasWindowFocus() && t.target.isShown() && t.identify(e);
    }

    private boolean identify(EditorInfo e){
        if(!target.connected || !QwertyInput.safe(e) ||
                !owner.getPackageName().equals(e.packageName) &&
                !owner.getApplicationInfo().packageName.equals(e.packageName))return false;
        int id=target.getId();
        if(e.fieldId!=id && e.fieldId!=View.NO_ID && e.fieldId!=0)return false;
        try {
            String opt=e.privateImeOptions;
            boolean marked=Tutorial.FIELD.equals(opt);
            if(!marked && opt!=null && !opt.isEmpty())return false;
            if(e.extras!=null && e.extras.containsKey(ID))return e.extras.getInt(ID)==id;
            if(e.fieldId!=id)return false;
            if(marked)return true;
            InputMethodManager m=owner.getSystemService(InputMethodManager.class);
            return m!=null && m.isActive(target);
        }catch(RuntimeException unavailable){return false;}
    }

    int targetId(){return target==null ? 0 : target.getId();}
    void focusLost(){clearPoint();}

    void layoutHelp(){
        if(measuring)feedback.setText("日本語のQWERTY配列に切り替えてください。");
    }

    // Retain just a normalised pending contact until release. A large drag
    // drops the contact. With overlapping thumbs, keep the order of presses.
    private int pointer=-1;
    private float dx,dy;
    private RectF box;
    private void clearPoint(){pointer=-1;box=null;dx=dy=0;}

    boolean down(MotionEvent ev,Map<Character,RectF> keys,float density) {
        if(!measuring || density<=0)return false;
        RectF q=keys.get('q');
        if(q==null || at>=spelling().length())return true;
        int w=Math.round(q.width()/density),h=Math.round(q.height()/density);
        if(!Profile.validSize(w,h)){layoutHelp();return false;}
        if(width==0){width=w;height=h;}
        if(Math.abs(width-w)>width*.12f || Math.abs(height-h)>height*.14f){
            stop();home("キーの大きさが変わりました。もう一度測ってください。");
            return true;
        }
        if(ev.getActionMasked()==MotionEvent.ACTION_DOWN)clearPoint();
        if(pointer>=0){accept();if(!measuring)return true;}
        int i=ev.getActionIndex();
        RectF r=keys.get(spelling().charAt(at));
        if(r==null || r.isEmpty()){layoutHelp();return false;}
        box=new RectF(r);
        dx=(ev.getX(i)-r.centerX())/r.width();
        dy=(ev.getY(i)-r.centerY())/r.height();
        pointer=ev.getPointerId(i);
        return true;
    }

    void finishContact(MotionEvent ev) {
        if(!measuring || pointer<0)return;
        int a=ev.getActionMasked(),i=ev.findPointerIndex(pointer);
        if(i<0 || a==MotionEvent.ACTION_CANCEL){clearPoint();return;}
        float x=(ev.getX(i)-box.centerX())/box.width()-dx;
        float y=(ev.getY(i)-box.centerY())/box.height()-dy;
        if(x*x+y*y>.25f){clearPoint();feedback.setText("指を滑らせず、もう一度タップしてください。");return;}
        if((a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_POINTER_UP) && i==ev.getActionIndex())accept();
    }

    private void accept(){
        float x=dx,y=dy;clearPoint();
        if(!measuring)return;
        if(!word.add(spelling().charAt(at),x,y)){
            feedback.setText("次は「"+spelling().charAt(at)+"」　もう一度タップしてください。");
            return;
        }
        target.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if(++at==spelling().length()){
            done.merge(word);
            if(++step==drills.length){
                Profile choice=done.fit(width,height);
                if(choice==null){stop();home("測定できませんでした。もう一度お試しください。");}
                else results(choice);
                return;
            }
            at=0;word=new Sample();
        }
        showWord();
    }
}
