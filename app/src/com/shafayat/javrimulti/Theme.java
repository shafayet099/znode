package com.shafayat.javrimulti;

import android.content.Context;
import android.graphics.Color;
import android.provider.Settings;

/** znode theme, sampled from Shafayat's logo: near-black tile #0B0B10,
 *  white Z, blue node dot #2B3BFF. */
public final class Theme {
    private Theme() { }

    public static final int BG = Color.rgb(11, 11, 16);          // #0B0B10 logo tile
    public static final int SURFACE = Color.rgb(20, 20, 28);     // #14141C bars/nav
    public static final int CARD = Color.rgb(23, 23, 31);        // #17171F cards
    public static final int CARD_TOP = Color.rgb(29, 29, 40);    // #1D1D28 card gradient top
    public static final int INPUT = Color.rgb(26, 26, 36);       // #1A1A24 composer/inputs
    public static final int BORDER = Color.rgb(38, 38, 51);      // #262633 subtle borders
    public static final int TEXT = Color.WHITE;
    public static final int MUTED = Color.rgb(167, 167, 179);    // #A7A7B3 secondary text
    public static final int ACCENT = Color.rgb(43, 59, 255);     // #2B3BFF logo node dot
    public static final int ACCENT_LIGHT = Color.rgb(140, 154, 255); // small accent text on black
    public static final int ACCENT_SOFT = Color.rgb(110, 124, 255); // #6E7CFF lighter bubble/FAB blue
    public static final int ACCENT_PALE = Color.rgb(178, 188, 255); // pale ring/track on soft blue
    // Status colors stay inside the logo palette (blue/white/gray only).
    public static final int SUCCESS = ACCENT_LIGHT;
    public static final int WARN = ACCENT_LIGHT;
    public static final int DANGER_BG = Color.rgb(38, 38, 51); // #262633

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
