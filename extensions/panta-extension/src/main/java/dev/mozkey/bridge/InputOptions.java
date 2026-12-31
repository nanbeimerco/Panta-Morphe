// SPDX-License-Identifier: GPL-3.0-or-later
package dev.mozkey.bridge;

import static dev.mozkey.bridge.Settings.*;

import android.content.Context;
import android.content.SharedPreferences;

/** Presentation of the layout-specific settings. No migration or writes on open. */
final class InputOptions {
    private InputOptions() {}

    enum Page {
        MAIN("日本語入力"), CORRECTION("打ち間違い補正"), GESTURES("グライド入力と削除"),
        ROMAN("QWERTYの詳細");

        final String title;
        Page(String title) { this.title = title; }

        static Page from(String name) {
            for (Page p : values()) if (p.name().equals(name)) return p;
            return MAIN;
        }
    }

    private static final String DELETE_HELP = "削除キーを左にスワイプすると、日本語は1文節、英語は1単語ずつすぐに消えます。"
            + "指を離さず右に戻すと、戻した分だけ復元します。指を離すと確定します。1回分の距離を選んでください。";

    private static Item swipe(String key, String layout) {
        return new Item(key, layout + "のスワイプ距離", DELETE_HELP, Kind.CHOICE, "off",
                new String[]{"off", "short", "normal", "wide"},
                new String[]{"オフ", "短め", "標準", "長め"});
    }

    private static final Item SWIPE = swipe(SWIPE_STEP, "QWERTY");
    private static final Item SIZE = new Item(QWERTY_DEEP, "補正の処理量",
            "「超軽量」は負荷を抑え、グライド入力の追加候補も止めます。「標準」は処理量と精度のバランスを取り、"
            + "「フル」は必要なときに大型モデルも使います。「端末に合わせる」ではメモリに応じて大型モデルを追加します。",
            Kind.CHOICE, "auto", new String[]{"auto", "lite", "off", "on"},
            new String[]{"端末に合わせる", "超軽量", "標準", "フル"});

    static Item item(String key) {
        if (SWIPE_STEP.equals(key)) return SWIPE;
        if (QWERTY_DEEP.equals(key)) return SIZE;
        for (Section s : SECTIONS) if (s.input)
            for (Item i : s.items) if (key.equals(i.key)) return i;
        throw new IllegalArgumentException(key);
    }

    static String value(SharedPreferences prefs, Item item) {
        if (item == SWIPE) {
            if (!on(prefs, SWIPE_DELETE)) return "off";
        } else if (item == SIZE) {
            if (on(prefs, QWERTY_LITE)) return "lite";
        }
        return get(prefs, item);
    }

    /** One edit per user choice. Turning deletion off retains the previous distance. */
    static void select(SharedPreferences prefs, Item item, String value) {
        SharedPreferences.Editor edit = prefs.edit();
        if (item == SWIPE) {
            boolean enabled = !"off".equals(value);
            edit.putBoolean(SWIPE_DELETE, enabled);
            if (enabled) edit.putString(item.key, value);
        } else if (item == SIZE) {
            boolean lite = "lite".equals(value);
            edit.putBoolean(QWERTY_LITE, lite);
            if (!lite) edit.putString(QWERTY_DEEP, value);
        } else edit.putString(item.key, value);
        edit.apply();
    }

    static boolean hidden(Context c, String key) {
        return QWERTY_GLIDE_REVIEW.equals(key)
                && "off".equals(string(c, GLIDE_MODE, "follow"));
    }

    static String describe(Context c, Item item, String value, String label) {
        if (item == SWIPE)
            return "off".equals(value) ? label : label + "・右に戻すと復元";
        if (item == SIZE && (!bool(c, QWERTY_NET, true) || !bool(c, QWERTY_STRONG, true)
                || "off".equals(string(c, QWERTY_JA, "off"))))
            return label + "（文字の推定はオフ）";
        return label;
    }

    static String unavailable(Context c, String key) {
        if (QWERTY_KEEP_READING.equals(key) && LiveTyping.millis(c) == 0)
            return "待ち時間を設定すると使えます";
        boolean slide = QWERTY_GLIDE_REVIEW.equals(key);
        if (slide || QWERTY_FIT.equals(key) || QWERTY_NET.equals(key)) {
            if ("off".equals(string(c, QWERTY_JA, "off"))) return "QWERTYの日本語の補正がオフです";
            if (!bool(c, QWERTY_STRONG, true)) return "「日本語の補正を強化」がオフです";
        }
        if (slide && bool(c, QWERTY_LITE, false)) return "補正の処理量が「超軽量」のため使えません";
        if (QWERTY_FIT.equals(key) && !bool(c, QWERTY_TOUCH, true)) return "「隣の文字も候補に出す」がオフです";
        return null;
    }
}
