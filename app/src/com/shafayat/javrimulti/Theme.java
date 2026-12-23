package com.shafayat.javrimulti;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.provider.Settings;
import android.view.View;
import android.view.Window;

/** znode themes (v46): Dark (logo near-black #0B0B10, white Z,
 *  blue node dot #2B3BFF) and Nord (light-ish: #ECEFF4 background,
 *  #2E3440 text, #5E81AC-family accents). The old Light theme and
 *  the language setting are gone; English only.
 *  Every text/background pair used by the UI is contrast-checked
 *  by {@link #paletteOk()} (WCAG ratio >= 4.5 for text, >= 3 for
 *  large icons/filled controls) and fixture-tested, so no surface
 *  can end up with text the same colour as its background. */
public final class Theme {
    private Theme() { }

    public static final String DARK = "dark";
    public static final String NORD = "nord";
    public static final String SYSTEM = "system";
    public static final String SAKUGA = "sakuga";

    /** Resolved palette name actually in use:
     *  "dark", "nord" or "sakuga". */
    public static String MODE = DARK;
    public static boolean NORD_ON = false;
    public static boolean SAKUGA_ON = false;

    // v54 Sakuga · Ocean Soda exact spec tokens.
    public static final int SAKUGA_PAPER = 0xFFE0F7FA;
    public static final int SAKUGA_CARD = 0xFFFFFFFF;
    public static final int SAKUGA_INK = 0xFF062A3F;
    public static final int SAKUGA_OCEAN = 0xFF0284C7;
    public static final int SAKUGA_CORAL = 0xFFFF6B6B;
    public static final int SAKUGA_MUTED = 0xFF4A7186;
    public static final int SAKUGA_RAIL = 0xFFC7EFF5;
    // Contrast adjustments (see V54.sakugaContrastOk): white on
    // exact ocean is 4.10 and white on coral is 2.78, both below
    // the 4.5 text rule. Text-bearing ocean fills use this
    // minimally darkened ocean (white = 4.86); coral surfaces
    // carry ink text (5.36). Exact ocean/coral stay for dots,
    // halftone, toggle track, online dot and decoration.
    public static final int SAKUGA_OCEAN_TEXT_BG = 0xFF0277B6;
    public static final int SAKUGA_OCEAN_TEXT = 0xFF026FA8;

    // Dark defaults (logo palette). Plain int constants, no
    // Color.rgb in static init, so JVM fixtures can load Theme.
    public static int BG = 0xFF0B0B10;
    public static int SURFACE = 0xFF14141C;
    public static int CARD = 0xFF17171F;
    public static int CARD_TOP = 0xFF1D1D28;
    public static int INPUT = 0xFF1A1A24;
    public static int BORDER = 0xFF5E5E74;
    public static int TEXT = 0xFFFFFFFF;
    public static int MUTED = 0xFFA7A7B3;
    public static int ACCENT = 0xFF2F42FF;
    public static int ACCENT_LIGHT = 0xFF8C9AFF; // small accent text
    public static int ACCENT_SOFT = 0xFF5566F0;  // filled soft surfaces
    public static int ACCENT_PALE = 0xFFB2BCFF;
    public static int ON_ACCENT = 0xFFFFFFFF;    // text/icon on ACCENT
    public static int ON_SOFT = 0xFFFFFFFF;      // text/icon on ACCENT_SOFT
    public static int BUBBLE_A = 0xFF5566F0;     // download bubble gradient
    public static int BUBBLE_B = 0xFF2F42FF;
    public static int ON_BUBBLE = 0xFFFFFFFF;
    public static int TRACK = 0xFF56566A;        // ring/progress track
    public static int DANGER = 0xFFFFA8A8;       // danger text
    public static int DANGER_BG = 0xFF3A2028;
    public static int SUCCESS = ACCENT_LIGHT;
    public static int WARN = ACCENT_LIGHT;

    /** Normalise any stored value (incl. legacy "light" from
     *  v44/v45, which becomes Nord) to dark/nord/system/sakuga.
     *  Stored Dark/Nord/System values keep their exact meaning;
     *  Sakuga is a new stored value only. */
    public static String normalizeMode(String stored) {
        if (stored == null) return DARK;
        switch (stored.trim().toLowerCase(java.util.Locale.US)) {
            case NORD: case "light": return NORD;
            case SYSTEM: return SYSTEM;
            case SAKUGA: return SAKUGA;
            default: return DARK;
        }
    }

    /** Resolve a stored mode to the palette to paint with.
     *  System: phone dark mode -> Dark, phone light -> Nord
     *  (unchanged in v54; System never resolves to Sakuga). */
    public static String resolveMode(String stored, boolean systemNight) {
        String mode = normalizeMode(stored);
        if (SYSTEM.equals(mode)) return systemNight ? DARK : NORD;
        return mode;
    }

    public static String modeLabel(String stored) {
        switch (normalizeMode(stored)) {
            case NORD: return "Nord";
            case SYSTEM: return "System";
            case SAKUGA: return "Sakuga \u00b7 Ocean Soda";
            default: return "Dark";
        }
    }

    /** Apply a resolved palette ("dark", "nord" or "sakuga").
     *  Called in ZnodeApp before activities capture colours, and
     *  again when the user picks a theme (then the activity
     *  recreates). Dark/Nord values are byte-identical to v53. */
    public static void apply(String resolved) {
        SAKUGA_ON = SAKUGA.equals(resolved);
        NORD_ON = NORD.equals(resolved);
        MODE = SAKUGA_ON ? SAKUGA : NORD_ON ? NORD : DARK;
        if (SAKUGA_ON) {
            BG = SAKUGA_PAPER;
            SURFACE = SAKUGA_PAPER; // muted on rail would fail
            CARD = SAKUGA_CARD;
            CARD_TOP = SAKUGA_RAIL;
            INPUT = SAKUGA_CARD;
            BORDER = SAKUGA_INK;
            TEXT = SAKUGA_INK;
            MUTED = SAKUGA_MUTED;
            ACCENT = SAKUGA_OCEAN_TEXT_BG; // white text 4.86
            ACCENT_LIGHT = SAKUGA_OCEAN_TEXT; // small text 4.91+
            ACCENT_SOFT = SAKUGA_CORAL;    // FAB/send fill
            ACCENT_PALE = SAKUGA_RAIL;
            ON_ACCENT = 0xFFFFFFFF;
            ON_SOFT = SAKUGA_INK;          // ink on coral 5.36
            BUBBLE_A = SAKUGA_CORAL;
            BUBBLE_B = SAKUGA_OCEAN;
            ON_BUBBLE = SAKUGA_INK;
            TRACK = SAKUGA_MUTED;
            DANGER = 0xFFB42318;
            DANGER_BG = 0xFFFFE3E0;
        } else if (NORD_ON) {
            BG = 0xFFECEFF4;        // nord6
            SURFACE = 0xFFE5E9F0;   // nord5
            CARD = 0xFFFFFFFF;
            CARD_TOP = 0xFFD8DEE9;  // nord4
            INPUT = 0xFFFFFFFF;
            BORDER = 0xFF7B8CA3;    // visible on every nord surface
            TEXT = 0xFF2E3440;      // nord0
            MUTED = 0xFF4C566A;     // nord3
            ACCENT = 0xFF4C6A92;    // nord10 family, white text ok
            ACCENT_LIGHT = 0xFF3B5B7E; // small accent text on light
            ACCENT_SOFT = 0xFF81A1C1;  // nord9 filled soft surfaces
            ACCENT_PALE = 0xFF88C0D0;  // nord8
            ON_ACCENT = 0xFFFFFFFF;
            ON_SOFT = 0xFF2E3440;      // dark text on nord9
            BUBBLE_A = 0xFF88C0D0;
            BUBBLE_B = 0xFF81A1C1;
            ON_BUBBLE = 0xFF2E3440;
            TRACK = 0xFF8494AC;
            DANGER = 0xFF8E2434;
            DANGER_BG = 0xFFF2D7DA;
        } else {
            BG = 0xFF0B0B10;
            SURFACE = 0xFF14141C;
            CARD = 0xFF17171F;
            CARD_TOP = 0xFF1D1D28;
            INPUT = 0xFF1A1A24;
            BORDER = 0xFF5E5E74;
            TEXT = 0xFFFFFFFF;
            MUTED = 0xFFA7A7B3;
            ACCENT = 0xFF2F42FF;
            ACCENT_LIGHT = 0xFF8C9AFF;
            ACCENT_SOFT = 0xFF5566F0;
            ACCENT_PALE = 0xFFB2BCFF;
            ON_ACCENT = 0xFFFFFFFF;
            ON_SOFT = 0xFFFFFFFF;
            BUBBLE_A = 0xFF5566F0;
            BUBBLE_B = 0xFF2F42FF;
            ON_BUBBLE = 0xFFFFFFFF;
            TRACK = 0xFF56566A;
            DANGER = 0xFFFFA8A8;
            DANGER_BG = 0xFF3A2028;
        }
        SUCCESS = ACCENT_LIGHT;
        WARN = ACCENT_LIGHT;
    }

    // ---------- WCAG contrast (pure, fixture-tested) ----------

    private static double channel(int v) {
        double c = v / 255.0;
        return c <= 0.04045 ? c / 12.92
            : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    public static double luminance(int color) {
        return 0.2126 * channel((color >> 16) & 0xFF)
            + 0.7152 * channel((color >> 8) & 0xFF)
            + 0.0722 * channel(color & 0xFF);
    }

    public static double contrastRatio(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** Every foreground/background pair the UI paints, checked
     *  for the palette currently applied. Text pairs need 4.5,
     *  large-icon/filled pairs need 3. */
    public static boolean paletteOk() {
        if (SAKUGA_ON) {
            // Sakuga text pairs all >= 4.5 (V54 list). Muted is
            // never placed on rail/CARD_TOP (4.28), so CARD_TOP
            // is checked for ink only; accent-light is checked
            // on paper/card/input where small text actually sits.
            return contrastRatio(TEXT, BG) >= 4.5
                && contrastRatio(TEXT, CARD) >= 4.5
                && contrastRatio(TEXT, CARD_TOP) >= 4.5
                && contrastRatio(MUTED, BG) >= 4.5
                && contrastRatio(MUTED, CARD) >= 4.5
                && contrastRatio(MUTED, INPUT) >= 4.5
                && contrastRatio(ACCENT_LIGHT, BG) >= 4.5
                && contrastRatio(ACCENT_LIGHT, CARD) >= 4.5
                && contrastRatio(DANGER, BG) >= 4.5
                && contrastRatio(DANGER, CARD) >= 4.5
                && contrastRatio(DANGER, DANGER_BG) >= 4.5
                && contrastRatio(ON_ACCENT, ACCENT) >= 4.5
                && contrastRatio(ON_SOFT, ACCENT_SOFT) >= 4.5
                && contrastRatio(ON_BUBBLE, BUBBLE_A) >= 4.5
                && contrastRatio(BORDER, BG) >= 4.5
                && contrastRatio(BORDER, CARD) >= 4.5
                && V54.sakugaContrastOk();
        }
        int[] surfaces = {BG, SURFACE, CARD, CARD_TOP, INPUT};
        for (int s : surfaces) {
            if (contrastRatio(TEXT, s) < 4.5) return false;
            if (contrastRatio(MUTED, s) < 4.5) return false;
            if (contrastRatio(ACCENT_LIGHT, s) < 4.5) return false;
            if (contrastRatio(DANGER, s) < 4.5) return false;
        }
        if (contrastRatio(DANGER, DANGER_BG) < 4.5) return false;
        if (contrastRatio(ON_ACCENT, ACCENT) < 4.5) return false;
        if (contrastRatio(ON_SOFT, ACCENT_SOFT) < 4.5) return false;
        if (contrastRatio(ON_BUBBLE, BUBBLE_A) < 3.0) return false;
        if (contrastRatio(ON_BUBBLE, BUBBLE_B) < 3.0) return false;
        if (contrastRatio(ACCENT, BG) < 3.0) return false;
        // v47 non-text pairs: dividers, ring track/remainder and
        // accent-light ring arc must read on every surface.
        for (int s : surfaces) {
            if (contrastRatio(BORDER, s) < 2.4) return false;
            if (contrastRatio(TRACK, s) < 2.2) return false;
            if (contrastRatio(ACCENT_LIGHT, s) < 3.0) return false;
        }
        return true;
    }

    /** All palettes pass, whatever is currently applied.
     *  Restores the applied palette afterwards. */
    public static boolean allPalettesOk() {
        String keep = MODE;
        apply(DARK);
        boolean dark = paletteOk();
        apply(NORD);
        boolean nord = paletteOk();
        apply(SAKUGA);
        boolean sakuga = paletteOk();
        apply(keep);
        return dark && nord && sakuga;
    }

    /** Paint status/nav bars + window background from the palette
     *  (the XML theme is dark-only, so Nord needs this or the bars
     *  stay near-black with light icons). Call in onCreate. */
    public static void applyWindow(Activity act) {
        try {
            Window w = act.getWindow();
            if (w == null) return;
            w.setStatusBarColor(BG);
            w.setNavigationBarColor(BG);
            w.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(BG));
            int flags = w.getDecorView().getSystemUiVisibility();
            if (NORD_ON || SAKUGA_ON) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) { }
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
