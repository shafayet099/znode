package com.shafayat.javrimulti;

import android.content.Context;
import android.graphics.Color;
import android.provider.Settings;

/** znode theme, sampled from the znode logo: near-black tile #0B0B10,
 *  white Z, blue node dot #2B3BFF. */
public final class Theme {
    private Theme() { }

    public static int BG = Color.rgb(11, 11, 16);          // #0B0B10 logo tile
    public static int SURFACE = Color.rgb(20, 20, 28);     // #14141C bars/nav
    public static int CARD = Color.rgb(23, 23, 31);        // #17171F cards
    public static int CARD_TOP = Color.rgb(29, 29, 40);    // #1D1D28 card gradient top
    public static int INPUT = Color.rgb(26, 26, 36);       // #1A1A24 composer/inputs
    public static int BORDER = Color.rgb(38, 38, 51);      // #262633 subtle borders
    public static int TEXT = Color.WHITE;
    public static int ON_ACCENT = Color.WHITE;
    public static boolean LIGHT = false;
    public static int MUTED = Color.rgb(167, 167, 179);    // #A7A7B3 secondary text
    public static int ACCENT = Color.rgb(43, 59, 255);     // #2B3BFF logo node dot
    public static int ACCENT_LIGHT = Color.rgb(140, 154, 255); // small accent text on black
    public static int ACCENT_SOFT = Color.rgb(110, 124, 255); // #6E7CFF lighter bubble/FAB blue
    public static int ACCENT_PALE = Color.rgb(178, 188, 255); // pale ring/track on soft blue
    // Status colors stay inside the logo palette (blue/white/gray only).
    public static int SUCCESS = ACCENT_LIGHT;
    public static int WARN = ACCENT_LIGHT;
    public static int DANGER_BG = Color.rgb(38, 38, 51); // #262633


    /** v44 Phase 6: dark (logo) / light palette. Applied in
     *  ZnodeApp before activities capture colours. */
    public static void apply(boolean light) {
        LIGHT = light;
        if (light) {
            BG = Color.rgb(246, 247, 251);
            SURFACE = Color.rgb(255, 255, 255);
            CARD = Color.rgb(255, 255, 255);
            CARD_TOP = Color.rgb(238, 240, 248);
            INPUT = Color.rgb(238, 240, 248);
            BORDER = Color.rgb(214, 218, 232);
            TEXT = Color.rgb(17, 18, 28);
            MUTED = Color.rgb(92, 96, 112);
            ACCENT = Color.rgb(43, 59, 255);
            ACCENT_LIGHT = Color.rgb(43, 59, 255);
            ACCENT_SOFT = Color.rgb(86, 102, 255);
            ACCENT_PALE = Color.rgb(178, 188, 255);
            DANGER_BG = Color.rgb(238, 240, 248);
        } else {
            BG = Color.rgb(11, 11, 16);
            SURFACE = Color.rgb(20, 20, 28);
            CARD = Color.rgb(23, 23, 31);
            CARD_TOP = Color.rgb(29, 29, 40);
            INPUT = Color.rgb(26, 26, 36);
            BORDER = Color.rgb(38, 38, 51);
            TEXT = Color.WHITE;
            MUTED = Color.rgb(167, 167, 179);
            ACCENT = Color.rgb(43, 59, 255);
            ACCENT_LIGHT = Color.rgb(140, 154, 255);
            ACCENT_SOFT = Color.rgb(110, 124, 255);
            ACCENT_PALE = Color.rgb(178, 188, 255);
            DANGER_BG = Color.rgb(38, 38, 51);
        }
        SUCCESS = ACCENT_LIGHT;
        WARN = ACCENT_LIGHT;
        ON_ACCENT = Color.WHITE;
    }

    /** v27 audit: respect system animator-off (reduced motion). */
    public static boolean reducedMotion(Context ctx) {
        try {
            return Settings.Global.getFloat(ctx.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Throwable e) { return false; }
    }

    /** Lighten an accent so small text stays readable on near-black. */
    public static int lighten(int c) {
        return Color.rgb(
            Math.min(255, (int) (Color.red(c) * 0.55f) + 115),
            Math.min(255, (int) (Color.green(c) * 0.55f) + 115),
            Math.min(255, (int) (Color.blue(c) * 0.55f) + 115));
    }

    public static int darken(int c) {
        return Color.rgb((int) (Color.red(c) * 0.55f),
            (int) (Color.green(c) * 0.55f), (int) (Color.blue(c) * 0.75f));
    }
}

