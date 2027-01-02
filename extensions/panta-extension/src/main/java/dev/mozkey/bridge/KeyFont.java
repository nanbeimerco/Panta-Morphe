package dev.mozkey.bridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.UserManager;
import android.provider.OpenableColumns;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * The user's own font for the letters on the keyboard: a .ttf, .otf or .ttc they picked in the
 * settings. What it has no glyph for (emoji; kana in a Latin font) comes from the system's fonts.
 * Gboard's text views ask for it in their setTypeface (PantaKeyFontPatch), what Panta draws itself
 * takes it with {@link #on(Context, Paint)}. Another font shows after the keyboard's process started anew.
 */
public final class KeyFont {
    private static final String TAG = "MozkeyFont";

    /** The picked file's name, as shown in the settings; none: Gboard's own fonts. */
    static final String NAME = "look.font_name";
    /** True from before the font is first loaded in a process until that went well. */
    static final String TRYING = "look.font_trying";
    /** True: the font there is ended the keyboard's process, and is left alone. */
    static final String BROKEN = "look.font_broken";

    static final long MOST_BYTES = 64L * 1024 * 1024;

    private static boolean looked;
    private static Typeface font;

    private KeyFont() {}

    static File file(Context ctx) {
        return new File(DataAssets.dataDir(ctx), "key_font");
    }

    /** From Gboard's text views, in place of the font they are given: the user's, or that one. */
    public static Typeface pick(View v, Typeface given) {
        try {
            Typeface f = get(v.getContext());
            if (f == null) return given;
            if (given != f) was(v).given = given;
            return f;
        } catch (Throwable t) {
            Log.w(TAG, "pick", t);
            return given;
        }
    }

    /**
     * A key is about to be measured: the small letters at its edge are ordinary text views, made and
     * given their font in many places; here they have all they get.
     */
    public static void onKey(View key) {
        try {
            Typeface f = get(key.getContext());
            if (f != null && key instanceof ViewGroup) inside((ViewGroup) key, f);
        } catch (Throwable t) {
            Log.w(TAG, "onKey", t);
        }
    }

    private static void inside(ViewGroup g, Typeface f) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View v = g.getChildAt(i);
            if (v instanceof TextView) {
                letters((TextView) v, f);
            } else if (v instanceof ViewGroup) {
                inside((ViewGroup) v, f);
            }
        }
    }

    /** What a text view had before: fonts ask for more or less room, and the letters are to stay where they were. */
    private static final class Was {
        Typeface given;
        boolean known, pad, fall;
    }

    private static final int WAS = 0x7e4b4601;  // the key of a view's tag; no resource has it

    private static Was was(View v) {
        Object o = v.getTag(WAS);
        if (o instanceof Was) return (Was) o;
        Was w = new Was();
        v.setTag(WAS, w);
        return w;
    }

    private static void letters(TextView t, Typeface f) {
        // The large ones centre themselves, whatever the font.
        if (t.getClass().getSimpleName().equals("AutoCenterScaleTextView")) {
            if (t.getTypeface() != f) t.setTypeface(f);
            return;
        }
        Was w = was(t);
        if (!w.known) {
            w.known = true;
            w.pad = t.getIncludeFontPadding();
            w.fall = t.isFallbackLineSpacing();
        }
        Typeface now = t.getTypeface();
        if (now != f) {
            w.given = now;
            t.setTypeface(f);
        }
        if (w.pad) t.setIncludeFontPadding(false);
        if (w.fall) t.setFallbackLineSpacing(false);
        CharSequence s = t.getText();
        if (s == null || s.length() == 0) return;
        int g = fixed(t);
        float size = t.getTextSize();
        float by = Math.round(line(s, size, w.given, w.pad, w.fall, g) - line(s, size, f, false, false, g));
        if (t.getTranslationY() != by) t.setTranslationY(by);
    }

    /** Which end of its text stays in place whatever its height: a vertical gravity. */
    private static int fixed(TextView t) {
        ViewGroup.LayoutParams p = t.getLayoutParams();
        int g = t.getGravity();
        if (p != null && p.height == ViewGroup.LayoutParams.WRAP_CONTENT) {
            g = p instanceof FrameLayout.LayoutParams ? ((FrameLayout.LayoutParams) p).gravity : Gravity.TOP;
            if (g == -1) g = Gravity.TOP;
        }
        return g & Gravity.VERTICAL_GRAVITY_MASK;
    }

    private static final Map<String, int[]> lines = new HashMap<>();

    /** The line [s] stands on, from the end that stays in place (or from the middle). */
    private static float line(CharSequence s, float size, Typeface f, boolean pad, boolean fall, int g) {
        String few = s.subSequence(0, Math.min(8, s.length())).toString();
        String key = few + '\n' + size + ' ' + System.identityHashCode(f) + pad + fall;
        int[] at;
        synchronized (lines) {
            at = lines.get(key);
        }
        if (at == null) {
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(size);
            p.setTypeface(f);
            StaticLayout l = StaticLayout.Builder.obtain(few, 0, few.length(), p, 1 << 16)
                .setIncludePad(pad).setUseLineSpacingFromFallbacks(fall).setMaxLines(1).build();
            at = new int[] {l.getLineBaseline(0), l.getHeight()};
            synchronized (lines) {
                if (lines.size() > 400) lines.clear();
                lines.put(key, at);
            }
        }
        return g == Gravity.BOTTOM ? at[0] - at[1] : g == Gravity.CENTER_VERTICAL ? at[0] - at[1] / 2f : at[0];
    }

    /** [p], to draw letters on the keyboard with, in the user's font if there is one. */
    static void on(Context ctx, Paint p) {
        Typeface f = get(ctx);
        if (f != null) p.setTypeface(f);
    }

    /** As {@link #on(Context, Paint)} for a text view of Panta's on the keyboard. */
    static void on(TextView t) {
        Typeface f = get(t.getContext());
        if (f != null) t.setTypeface(f);
    }

    static synchronized Typeface get(Context ctx) {
        if (looked || ctx == null) return font;
        UserManager um = (UserManager) ctx.getSystemService(Context.USER_SERVICE);
        if (um != null && !um.isUserUnlocked()) return null;  // neither settings nor file yet: asked again
        looked = true;
        SharedPreferences p = Settings.prefs(ctx);
        File f = file(ctx);
        if (p.getString(NAME, "").isEmpty() || !f.isFile() || p.getBoolean(BROKEN, false)) return null;
        if (p.getBoolean(TRYING, false)) {
            // The last process to load it did not get to the end of it.
            p.edit().remove(TRYING).putBoolean(BROKEN, true).commit();
            Log.w(TAG, "left alone, it ended the process before");
            return null;
        }
        p.edit().putBoolean(TRYING, true).commit();
        long t = android.os.SystemClock.elapsedRealtimeNanos();
        font = load(f);
        boolean good = font != null;
        SharedPreferences.Editor e = p.edit().remove(TRYING);
        if (!good) e.putBoolean(BROKEN, true);
        e.apply();
        Log.i(TAG, (good ? "loaded" : "not readable") + " in "
            + (android.os.SystemClock.elapsedRealtimeNanos() - t) / 1000 + " us");
        return font;
    }

    /** The font in [f] with one letter measured in it, or null. */
    static Typeface load(File f) {
        try {
            if (kind(head(f)) == null) return null;
            // createFromFile gives the system's font for a file it cannot read, the Builder null.
            Typeface t = new Typeface.Builder(f).build();
            if (t == null) return null;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(t);
            p.setTextSize(48);
            p.getFontMetrics();
            return p.measureText("Aあ1") > 0 ? t : null;
        } catch (RuntimeException | IOException e) {
            Log.w(TAG, "load", e);
            return null;
        }
    }

    private static byte[] head(File f) throws IOException {
        byte[] b = new byte[4];
        try (InputStream in = new FileInputStream(f)) {
            int n = 0;
            for (int r; n < 4 && (r = in.read(b, n, 4 - n)) > 0; n += r) { }
            return n == 4 ? b : new byte[0];
        }
    }

    /** What a file beginning with [b] is: "ttf", "otf", "ttc"; null: no font Android reads. */
    static String kind(byte[] b) {
        if (b == null || b.length < 4) return null;
        if (b[0] == 0 && b[1] == 1 && b[2] == 0 && b[3] == 0) return "ttf";
        String s = new String(b, 0, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
        switch (s) {
            case "true": return "ttf";
            case "OTTO": return "otf";
            case "ttcf": return "ttc";
            default: return null;
        }
    }

    /** What to say of the font there is; null: none. */
    static String name(Context ctx) {
        String n = Settings.prefs(ctx).getString(NAME, "");
        return n.isEmpty() || !file(ctx).isFile() ? null : n;
    }

    static boolean broken(Context ctx) {
        return Settings.prefs(ctx).getBoolean(BROKEN, false);
    }

    /** Copies the picked file in; null: done, else why not. Not on the main thread. */
    static String take(Context ctx, Uri uri) {
        File to = file(ctx), tmp = new File(to.getPath() + ".tmp");
        try {
            try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                if (in == null) return "このファイルは開けませんでした";
                byte[] b = new byte[1 << 16];
                long all = 0;
                for (int n; (n = in.read(b)) > 0; ) {
                    if ((all += n) > MOST_BYTES) return "ファイルが大きすぎます（64 MBまで）";
                    out.write(b, 0, n);
                }
            }
            if (kind(head(tmp)) == null || load(tmp) == null) {
                return "読み込めるフォントではありません\n（.ttf、.otf、.ttcを選んでください）";
            }
            if (!tmp.renameTo(to)) return "保存できませんでした";
            Settings.prefs(ctx).edit().putString(NAME, nameOf(ctx, uri)).remove(BROKEN).remove(TRYING).commit();
            return null;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "take", e);
            return "このファイルは読み込めませんでした";
        } finally {
            if (tmp.isFile() && !tmp.delete()) Log.w(TAG, "tmp not deleted");
        }
    }

    static void drop(Context ctx) {
        Settings.prefs(ctx).edit().remove(NAME).remove(BROKEN).remove(TRYING).commit();
        File f = file(ctx);
        if (f.isFile() && !f.delete()) Log.w(TAG, "not deleted");
    }

    private static String nameOf(Context ctx, Uri uri) {
        try (android.database.Cursor q = ctx.getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && !q.isNull(0) && !q.getString(0).isEmpty()) return q.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "name", e);
        }
        return "選んだフォント";
    }

    /** For the tests. */
    static synchronized void use(Typeface f) {
        looked = true;
        font = f;
    }

    /** For the tests. */
    static synchronized void forget() {
        looked = false;
        font = null;
    }
}
