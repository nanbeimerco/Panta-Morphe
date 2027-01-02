/**
 * PixelBoard - Gboard Enhancement Mod
 *
 * Maintained and customized by Akshay Kadam (@Akshayykadam)
 * Repository: https://github.com/Akshayykadam/PixelBoard
 * Licensed under the GNU General Public License v3.0 (GPLv3)
 */
package com.akshaykadam.pixelboard.extension.settings;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Settings helper for the Material 3 Expressive keyboard look (issue #133).
 *
 * <p>When enabled, the {@code GboardAiWritingToolsRuntime} flag override hook
 * turns on Gboard's native top-rounded keyboard module
 * ({@code top_rounded_keyboard}, {@code always_top_rounded_keyboard_for_debug},
 * {@code top_rounded_keyboard_radius}). That module's per-view callback is also
 * where {@code GboardExpressiveLookRuntime} applies the sunburst toolbar
 * buttons and hides the hairline above the rounded top.</p>
 */
public final class GboardExpressiveLookSettings {
    public static final String PREF_KEY_ENABLED = "expressive_look_enabled";
    public static final boolean DEFAULT_ENABLED = false;
    private static final String PREF_KEY_JP_DEFAULT_MIGRATED = "expressive_look_jp_default_v133";
    public static final String PREF_KEY_KEY_BOUNCE_ENABLED = "expressive_key_bounce_enabled";
    public static final boolean DEFAULT_KEY_BOUNCE_ENABLED = true;
    public static final String PREF_KEY_INVERT_TOP_CORNERS = "invert_top_corners";
    /** The rounded top without the rest of the look, which has it anyway. */
    public static final String PREF_KEY_ROUNDED_TOP_ONLY = "rounded_top_only";

    public static final String FLAG_TOP_ROUNDED_KEYBOARD = "top_rounded_keyboard";
    public static final String FLAG_ALWAYS_TOP_ROUNDED_KEYBOARD =
            "always_top_rounded_keyboard_for_debug";
    public static final String FLAG_TOP_ROUNDED_KEYBOARD_RADIUS = "top_rounded_keyboard_radius";

    /** Material 3 extra-large corner, in dp. Gboard's own default is 20. */
    public static final double TOP_CORNER_RADIUS_DP = 28.0d;

    private static volatile Boolean cachedEnabled;
    private static volatile Boolean cachedKeyBounceEnabled;
    private static volatile Boolean cachedRoundedTopOnly;

    private GboardExpressiveLookSettings() {
    }

    public static SharedPreferences preferences(Context context) {
        return GboardPatchesSettings.preferences(context);
    }

    private static void migrateDefaultIfNeeded(SharedPreferences preferences) {
        if (preferences == null || preferences.getBoolean(PREF_KEY_JP_DEFAULT_MIGRATED, false)) {
            return;
        }
        preferences.edit()
                .putBoolean(PREF_KEY_ENABLED, DEFAULT_ENABLED)
                .putBoolean(PREF_KEY_JP_DEFAULT_MIGRATED, true)
                .apply();
    }

    public static boolean readEnabled(SharedPreferences preferences) {
        if (preferences == null) {
            return DEFAULT_ENABLED;
        }
        migrateDefaultIfNeeded(preferences);
        return preferences.getBoolean(PREF_KEY_ENABLED, DEFAULT_ENABLED);
    }

    public static boolean readKeyBounceEnabled(SharedPreferences preferences) {
        if (preferences == null) {
            return DEFAULT_KEY_BOUNCE_ENABLED;
        }
        return preferences.getBoolean(PREF_KEY_KEY_BOUNCE_ENABLED, DEFAULT_KEY_BOUNCE_ENABLED);
    }

    public static void ensureDefaults(SharedPreferences preferences) {
        if (preferences == null) {
            return;
        }
        migrateDefaultIfNeeded(preferences);
        SharedPreferences.Editor editor = null;
        if (!preferences.contains(PREF_KEY_ENABLED)) {
            editor = preferences.edit().putBoolean(PREF_KEY_ENABLED, DEFAULT_ENABLED);
        }
        if (!preferences.contains(PREF_KEY_KEY_BOUNCE_ENABLED)) {
            if (editor == null) {
                editor = preferences.edit();
            }
            editor.putBoolean(PREF_KEY_KEY_BOUNCE_ENABLED, DEFAULT_KEY_BOUNCE_ENABLED);
        }
        if (editor != null) {
            editor.apply();
        }
    }

    public static boolean isEnabled(Context context) {
        Boolean cached = cachedEnabled;
        if (cached != null) {
            return cached.booleanValue();
        }
        if (context == null) {
            return DEFAULT_ENABLED;
        }
        try {
            SharedPreferences prefs = preferences(context);
            boolean enabled = readEnabled(prefs);
            if (prefs != null) {
                GboardRoundedKeysSettings.applyToGboardPreferences(context, enabled);
                cachedEnabled = Boolean.valueOf(enabled);
            }
            return enabled;
        } catch (Throwable throwable) {
            return DEFAULT_ENABLED;
        }
    }

    public static boolean isKeyBounceEnabled(Context context) {
        Boolean cached = cachedKeyBounceEnabled;
        if (cached != null) {
            return cached.booleanValue();
        }
        if (context == null) {
            return DEFAULT_KEY_BOUNCE_ENABLED;
        }
        try {
            SharedPreferences prefs = preferences(context);
            boolean enabled = readKeyBounceEnabled(prefs);
            if (prefs != null) {
                cachedKeyBounceEnabled = Boolean.valueOf(enabled);
            }
            return enabled;
        } catch (Throwable throwable) {
            return DEFAULT_KEY_BOUNCE_ENABLED;
        }
    }

    public static boolean readRoundedTopOnly(SharedPreferences preferences) {
        return preferences != null && preferences.getBoolean(PREF_KEY_ROUNDED_TOP_ONLY, false);
    }

    /** Whether the keyboard's top is rounded, with the look or by itself. */
    public static boolean isTopRounded(Context context) {
        if (isEnabled(context)) {
            return true;
        }
        Boolean cached = cachedRoundedTopOnly;
        if (cached != null) {
            return cached.booleanValue();
        }
        if (context == null) {
            return false;
        }
        try {
            SharedPreferences prefs = preferences(context);
            boolean rounded = readRoundedTopOnly(prefs);
            if (prefs != null) {
                cachedRoundedTopOnly = Boolean.valueOf(rounded);
            }
            return rounded;
        } catch (Throwable throwable) {
            return false;
        }
    }

    public static boolean writeRoundedTopOnly(SharedPreferences preferences, boolean rounded) {
        if (preferences == null) {
            return false;
        }
        boolean saved = preferences.edit().putBoolean(PREF_KEY_ROUNDED_TOP_ONLY, rounded).commit();
        invalidateCache();
        return saved;
    }

    public static void invalidateCache() {
        cachedEnabled = null;
        cachedKeyBounceEnabled = null;
        cachedRoundedTopOnly = null;
    }

    public static boolean writeEnabled(SharedPreferences preferences, boolean enabled) {
        if (preferences == null) {
            return false;
        }
        boolean saved = preferences.edit()
                .putBoolean(PREF_KEY_ENABLED, enabled)
                .putBoolean(PREF_KEY_JP_DEFAULT_MIGRATED, true)
                .commit();
        invalidateCache();
        return saved;
    }

    public static boolean writeKeyBounceEnabled(SharedPreferences preferences, boolean enabled) {
        if (preferences == null) {
            return false;
        }
        boolean saved = preferences.edit().putBoolean(PREF_KEY_KEY_BOUNCE_ENABLED, enabled).commit();
        invalidateCache();
        return saved;
    }

    /**
     * Returns {@code true} if the given flag name is a rounded keyboard or keycap flag.
     */
    public static boolean isExpressiveLookPhenotypeFlag(String flagName) {
        return GboardRoundedKeysSettings.isRoundedKeyPhenotypeFlag(flagName) || isRoundedTopFlag(flagName);
    }

    private static boolean isRoundedTopFlag(String flagName) {
        return FLAG_TOP_ROUNDED_KEYBOARD.equals(flagName)
                || FLAG_ALWAYS_TOP_ROUNDED_KEYBOARD.equals(flagName)
                || FLAG_TOP_ROUNDED_KEYBOARD_RADIUS.equals(flagName);
    }

    /** As the settings have it now: the top may be rounded without the keys. */
    public static Object computeOverrideValue(Context context, String flagName, Object originalResult) {
        return computeOverrideValue(flagName, originalResult,
                isRoundedTopFlag(flagName) ? isTopRounded(context) : isEnabled(context));
    }

    public static Object computeOverrideValue(String flagName, Object originalResult, boolean enabled) {
        if ((GboardRoundedKeysSettings.isRoundedKeyPhenotypeFlag(flagName)
                || FLAG_TOP_ROUNDED_KEYBOARD.equals(flagName)
                || FLAG_ALWAYS_TOP_ROUNDED_KEYBOARD.equals(flagName))
                && originalResult instanceof Boolean) {
            return Boolean.valueOf(enabled);
        }
        if (enabled && FLAG_TOP_ROUNDED_KEYBOARD_RADIUS.equals(flagName) && originalResult instanceof Double) {
            return Double.valueOf(TOP_CORNER_RADIUS_DP);
        }
        return originalResult;
    }
}
