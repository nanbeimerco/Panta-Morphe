package com.akshaykadam.pixelboard.extension.keyboard;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.widget.FrameLayout;

import dev.mozkey.bridge.GlassThemes;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class GboardExpressiveLookColorsTest {
    private static final int BLUE = 0xFF2F78D8, BLACK = 0xFF14130F;
    private static final int PURPLE = 0xFF7B3FE0, WHITE = 0xFFFFFFFF;

    @After
    public void noGlass() {
        GlassThemes.enter = null;
    }

    /** A toolbar button on a keyboard whose ground is [ground]. */
    private static View button(int ground) {
        Context context = RuntimeEnvironment.getApplication();
        FrameLayout keyboard = new FrameLayout(context);
        keyboard.setBackground(new ColorDrawable(ground));
        View button = new View(context);
        keyboard.addView(button);
        return button;
    }

    @Test
    public void theFlowerFollowsTheGlassTheme() {
        View button = button(0xFF000000);  // what any glass theme's views read as
        GlassThemes.enter = new int[] {BLUE, BLACK};
        Assert.assertArrayEquals(new int[] {BLUE, BLACK},
                GboardExpressiveLookRuntime.sunburstColors(button, false));
        GlassThemes.enter = new int[] {PURPLE, WHITE};
        Assert.assertArrayEquals("not the last theme's", new int[] {PURPLE, WHITE},
                GboardExpressiveLookRuntime.sunburstColors(button, false));
        Assert.assertArrayEquals("the voice toolbar too", new int[] {PURPLE, WHITE},
                GboardExpressiveLookRuntime.sunburstColors(button, true));
    }

    @Test
    public void otherThemesAreAsBefore() {
        View button = button(0xFF202124);
        int[] before = GboardExpressiveLookRuntime.sunburstColors(button, false);
        GlassThemes.enter = new int[] {BLUE, BLACK};
        GboardExpressiveLookRuntime.sunburstColors(button, false);
        GlassThemes.enter = null;
        Assert.assertArrayEquals("nothing of the glass is left", before,
                GboardExpressiveLookRuntime.sunburstColors(button, false));
    }
}
