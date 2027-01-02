package dev.mozkey.bridge;

import android.content.Context;

/** Stands in for Panta's own class of this name, which the other extension brings. */
public final class GlassThemes {
    /** What {@link #enter} tells; null: no glass theme. */
    public static int[] enter;

    private GlassThemes() {
    }

    public static int[] enter(Context context) {
        return enter;
    }
}
