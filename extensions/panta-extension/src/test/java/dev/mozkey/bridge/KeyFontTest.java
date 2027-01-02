package dev.mozkey.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.View;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class KeyFontTest {
    private Context ctx;

    @Before public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        KeyFont.forget();
        KeyFont.drop(ctx);
    }

    @After public void tearDown() {
        KeyFont.drop(ctx);
        KeyFont.forget();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test public void fontsAreToldByHowTheyBegin() {
        assertEquals("ttf", KeyFont.kind(new byte[] {0, 1, 0, 0}));
        assertEquals("ttf", KeyFont.kind(bytes("true")));
        assertEquals("otf", KeyFont.kind(bytes("OTTO")));
        assertEquals("ttc", KeyFont.kind(bytes("ttcf")));
        assertNull(KeyFont.kind(bytes("wOFF")));
        assertNull(KeyFont.kind(bytes("PK\3\4")));
        assertNull(KeyFont.kind(new byte[0]));
        assertNull(KeyFont.kind(null));
    }

    @Test public void whatIsNoFontIsNotTaken() throws Exception {
        File f = new File(ctx.getCacheDir(), "picture.ttf");
        Files.write(f.toPath(), bytes("PNG, not a font"));
        assertNotNull(KeyFont.take(ctx, Uri.fromFile(f)));
        assertNull(KeyFont.name(ctx));
        assertFalse(KeyFont.file(ctx).exists());
        assertFalse(new File(KeyFont.file(ctx).getPath() + ".tmp").exists());
    }

    @Test public void withoutAFontGboardsStays() {
        Typeface given = Typeface.SERIF;
        assertSame(given, KeyFont.pick(new View(ctx), given));
        assertNull(KeyFont.pick(new View(ctx), null));
    }

    /** Before the first unlock neither the setting nor the file can be read: asked again after it. */
    @Test public void lockedItIsAskedForLater() throws Exception {
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.os.UserManager.class)).setUserUnlocked(false);
        Files.write(KeyFont.file(ctx).toPath(), new byte[] {0, 1, 0, 0, 9});
        Settings.prefs(ctx).edit().putString(KeyFont.NAME, "bad.ttf").putBoolean(KeyFont.TRYING, true).commit();
        assertNull(KeyFont.get(ctx));
        assertFalse(KeyFont.broken(ctx));
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        assertNull(KeyFont.get(ctx));
        assertTrue(KeyFont.broken(ctx));
    }

    /** The letters of a key, however deep, get the font once; without one they keep theirs. */
    @Test public void lettersInAKeyTakeTheFont() {
        android.widget.FrameLayout key = new android.widget.FrameLayout(ctx), in = new android.widget.FrameLayout(ctx);
        android.widget.TextView big = new android.widget.TextView(ctx), hint = new android.widget.TextView(ctx);
        key.addView(big);
        key.addView(in);
        key.addView(new View(ctx));
        in.addView(hint);
        big.setTypeface(Typeface.SERIF);
        hint.setTypeface(Typeface.SERIF);
        KeyFont.onKey(key);
        assertSame(Typeface.SERIF, hint.getTypeface());
        KeyFont.use(Typeface.MONOSPACE);
        KeyFont.onKey(key);
        assertSame(Typeface.MONOSPACE, big.getTypeface());
        assertSame(Typeface.MONOSPACE, hint.getTypeface());
        assertSame(Typeface.MONOSPACE, KeyFont.pick(key, Typeface.SERIF));
        KeyFont.onKey(new View(ctx));
    }

    /** A font that asks for more room moves no letter: their line stays where it was with the font before. */
    @Test public void lettersStayOnTheirLine() {
        android.widget.FrameLayout key = new android.widget.FrameLayout(ctx);
        android.widget.TextView hint = new android.widget.TextView(ctx);
        hint.setTypeface(Typeface.SERIF);
        hint.setText("1");
        key.addView(hint, new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.TOP));
        measure(key);
        float before = hint.getBaseline();
        KeyFont.use(Typeface.MONOSPACE);
        for (int i = 0; i < 2; i++) {  // measured again and again, it does not wander
            KeyFont.onKey(key);
            measure(key);
            assertEquals(before, hint.getTop() + hint.getTranslationY() + hint.getBaseline(), 1.01f);
        }
        // Gboard's theme gives it another font once more.
        hint.setTypeface(Typeface.SERIF);
        KeyFont.onKey(key);
        measure(key);
        assertSame(Typeface.MONOSPACE, hint.getTypeface());
        assertEquals(before, hint.getTop() + hint.getTranslationY() + hint.getBaseline(), 1.01f);
    }

    private static void measure(View v) {
        v.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, 200, 200);
    }

    @Test public void aFontThatEndedTheProcessIsLeftAlone() throws Exception {
        Files.write(KeyFont.file(ctx).toPath(), new byte[] {0, 1, 0, 0, 9});
        Settings.prefs(ctx).edit().putString(KeyFont.NAME, "bad.ttf").putBoolean(KeyFont.TRYING, true).commit();
        assertSame(Typeface.SERIF, KeyFont.pick(new View(ctx), Typeface.SERIF));
        assertTrue(KeyFont.broken(ctx));
        assertFalse(Settings.prefs(ctx).getBoolean(KeyFont.TRYING, false));
        assertEquals("bad.ttf", KeyFont.name(ctx));
    }
}
