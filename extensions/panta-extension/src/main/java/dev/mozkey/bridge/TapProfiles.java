// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import android.content.Context;
import android.content.res.Configuration;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;
import dev.mozkey.bridge.TapCalibration.Profile;

/** Per Android user and orientation. Reads, saves and erasure use one worker. */
final class TapProfiles {
    private TapProfiles() {}
    private static final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> new Thread(r, "panta-tap-calibration"));
    private static volatile long epoch;
    static long generation() { return epoch; }
    static synchronized void invalidate() {
        epoch++;
        portrait=landscape=null;
        loaded=false;
    }
    private static volatile Profile portrait,landscape;
    private static volatile boolean loaded;
    private static boolean queued;
    private static final int MAGIC=0x54415001;
    interface Done { void complete(boolean saved); }

    static boolean wide(Context c) {
        return c.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
    }
    static Profile current(boolean wide){return wide?landscape:portrait;}
    static int payloadBytes(){return (portrait==null?0:62)+(landscape==null?0:62);}
    private static void publish(boolean wide,Profile value) {
        if(wide)landscape=value;else portrait=value;
    }
    static boolean allowed(Context c) {
        return !InputMode.simple() && "DEFAULT_HISTORY".equals(Settings.string(c, "history_learning_level", "DEFAULT_HISTORY"))
                && Settings.bool(c, "use_history_suggest", true);
    }

    static Profile active(InputMethodService ime) {
        if(ime==null || portrait==null && landscape==null)return null;
        Profile profile=current(wide(ime));
        if(profile==null || QwertyInput.predictor(ime)==null ||
                !Settings.bool(ime,Settings.QWERTY_TOUCH,true) ||
                !Settings.bool(ime,Settings.QWERTY_FIT,true) || !allowed(ime))return null;
        return profile;
    }

    static AtomicFile file(Context app,boolean wide) {
        File dir=app.getNoBackupFilesDir();
        if(dir==null)throw new IllegalStateException();
        return new AtomicFile(new File(dir,wide?"panta-taps-landscape":"panta-taps-portrait"));
    }

    // Fixed-size records, no timestamps, editor information, text or tap paths.
    private static Profile read(Context app,boolean wide) {
        try(DataInputStream in=new DataInputStream(file(app,wide).openRead())){
            if(in.readInt()!=MAGIC)return null;
            int w=in.readUnsignedByte(),h=in.readUnsignedByte();
            byte[] deltas=new byte[52];
            in.readFully(deltas);
            CRC32 crc=new CRC32();crc.update(w);crc.update(h);crc.update(deltas);
            if(in.readInt()!=(int)crc.getValue() || in.read()!=-1)return null;
            return new Profile(w,h,deltas);
        }catch(IOException|RuntimeException unavailable){return null;}
    }
    private static void write(Context app,boolean wide,Profile model) throws IOException {
        AtomicFile to=file(app,wide);
        if(model==null) {
            to.delete();
            if(to.getBaseFile().exists() || new File(to.getBaseFile()+".bak").exists() ||
                    new File(to.getBaseFile()+".new").exists())throw new IOException();
            return;
        }
        FileOutputStream stream=to.startWrite();
        try{
            DataOutputStream out=new DataOutputStream(stream);
            byte[] bytes=model.encoded();
            CRC32 crc=new CRC32();crc.update(model.width);crc.update(model.height);crc.update(bytes);
            out.writeInt(MAGIC);out.writeByte(model.width);out.writeByte(model.height);
            out.write(bytes);out.writeInt((int)crc.getValue());out.flush();
            to.finishWrite(stream);
        }catch(IOException|RuntimeException failure) {
            to.failWrite(stream);throw failure;
        }
        Profile check=read(app,wide);
        if(check==null || check.width!=model.width || check.height!=model.height ||
                !java.util.Arrays.equals(check.encoded(),model.encoded()))throw new IOException();
    }

    static synchronized void warm(Context context) {
        if(loaded || queued)return;
        Context app=context.getApplicationContext();
        if(app==null)return;
        queued=true;
        long token=generation();
        worker.execute(()->{
            Profile p=read(app,false),l=read(app,true);
            synchronized(TapProfiles.class) {
                queued=false;
                if(token!=generation())return;
                portrait=p;landscape=l;loaded=true;
            }
        });
    }

    static void whenReady(Context context,Runnable callback) {
        warm(context);
        if(loaded)callback.run();
        else worker.execute(()->new Handler(Looper.getMainLooper()).post(callback));
    }

    static void save(Context c,boolean wide,Profile profile,long token,Done done) {
        Context app=c.getApplicationContext();
        worker.execute(()->{
            boolean ok=false;
            if(token==generation() && (profile==null || allowed(app))) {
                try {
                    write(app,wide,profile);
                    synchronized(TapProfiles.class){
                        if(token==generation()){
                            publish(wide,profile);
                            ok=true;
                        }
                    }
                }catch(IOException|RuntimeException unavailable){ /* retain the previous fit */ }
            }
            boolean success=ok;
            new Handler(Looper.getMainLooper()).post(()->{
                if(success)SoftCommit.qwertyKey(null,false);
                done.complete(success && token==generation());
            });
        });
    }
}
