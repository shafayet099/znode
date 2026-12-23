package com.shafayat.javrimulti;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** v54 pure decisions (fixture-tested): Sakuga contrast pairs,
 *  visible-page weekly-usage parsing (Java mirror of the JS in
 *  UsageNav.VISIBLE_JS), toast dedupe, guided-capture state
 *  machine, and Sakuga motion gating.
 *
 *  Roots: headless drawer/sheet scraping stayed unreliable on
 *  the phone (furi stuck at old 9%), so whenever the VISIBLE
 *  agent page itself shows Weekly limit / a usage progressbar,
 *  znode learns from what the user is looking at. No clicks,
 *  no billing/upgrade/manage/subscription/plan/approve ever. */
public final class V54 {
    private V54() { }

    // ---------- Sakuga contrast (WCAG, text >= 4.5) ----------
    // Exact spec tokens live in Theme.SAKUGA_*. Two documented
    // contrast adjustments (contrast rule wins over spec text):
    //  - white on coral #FF6B6B is 2.78 -> coral badges/FAB use
    //    INK text/icons (5.36).
    //  - white on ocean #0284C7 is 4.10 -> text-bearing ocean
    //    fills (primary button, selected tab, ocean badge) use
    //    the minimally darkened OCEAN_TEXT_BG #0277B6 (4.86);
    //    exact ocean stays for dots/halftone/toggle/online.
    //  - muted #4A7186 on rail #C7EFF5 is 4.28 -> muted text is
    //    never placed on rail; rail text is ink (12.12).
    public static boolean sakugaContrastOk() {
        return Theme.contrastRatio(Theme.SAKUGA_INK,
                Theme.SAKUGA_PAPER) >= 4.5
            && Theme.contrastRatio(Theme.SAKUGA_INK,
                Theme.SAKUGA_CARD) >= 4.5
            && Theme.contrastRatio(Theme.SAKUGA_MUTED,
                Theme.SAKUGA_CARD) >= 4.5
            && Theme.contrastRatio(Theme.SAKUGA_MUTED,
                Theme.SAKUGA_PAPER) >= 4.5
            && Theme.contrastRatio(0xFFFFFFFF,
                Theme.SAKUGA_OCEAN_TEXT_BG) >= 4.5
            && Theme.contrastRatio(Theme.SAKUGA_INK,
                Theme.SAKUGA_CORAL) >= 4.5
            && Theme.contrastRatio(Theme.SAKUGA_INK,
                Theme.SAKUGA_RAIL) >= 4.5
            && Theme.contrastRatio(0xFFFFFFFF,
                Theme.SAKUGA_INK) >= 4.5;
    }

    /** Raw spec pairs, for honest reporting in self-test/log. */
    public static String sakugaContrastReport() {
        return String.format(Locale.US,
            "ink/paper %.2f ink/card %.2f muted/card %.2f "
            + "muted/paper %.2f white/ocean %.2f "
            + "white/oceanTextBg %.2f white/coral %.2f "
            + "ink/coral %.2f ink/rail %.2f",
            Theme.contrastRatio(Theme.SAKUGA_INK, Theme.SAKUGA_PAPER),
            Theme.contrastRatio(Theme.SAKUGA_INK, Theme.SAKUGA_CARD),
            Theme.contrastRatio(Theme.SAKUGA_MUTED, Theme.SAKUGA_CARD),
            Theme.contrastRatio(Theme.SAKUGA_MUTED, Theme.SAKUGA_PAPER),
            Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_OCEAN),
            Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_OCEAN_TEXT_BG),
            Theme.contrastRatio(0xFFFFFFFF, Theme.SAKUGA_CORAL),
            Theme.contrastRatio(Theme.SAKUGA_INK, Theme.SAKUGA_CORAL),
            Theme.contrastRatio(Theme.SAKUGA_INK, Theme.SAKUGA_RAIL));
    }

    public static boolean touchTargetOk(int dp) { return dp >= 48; }

    // ---------- Sakuga motion gating ----------
    public static final String MOTION_FULL = "full";
    public static final String MOTION_PRESS_ONLY = "press-only";
    public static final String MOTION_NONE = "none";

    /** Full Sakuga motion only in Sakuga theme and only when
     *  neither the system animator scale is 0 nor the in-app
     *  "Reduce effects" toggle is on. Reduced = press translate
     *  only (no squash/spring/burst/SFX/haptic). */
    public static String sakugaMotion(boolean sakugaOn,
            boolean systemReduced, boolean reduceEffects) {
        if (!sakugaOn) return MOTION_NONE;
        if (systemReduced || reduceEffects) return MOTION_PRESS_ONLY;
        return MOTION_FULL;
    }

    // ---------- visible usage parsing (mirror of JS) ----------
    private static final Pattern P_REMAINING_AFTER =
        Pattern.compile("(\\d{1,3})\\s*%\\s*(remaining|left|available)");
    private static final Pattern P_REMAINING_BEFORE =
        Pattern.compile("(remaining|left|available)[^%]{0,30}?(\\d{1,3})\\s*%");
    private static final Pattern P_USED =
        Pattern.compile("(\\d{1,3})\\s*%\\s*(used|of\\s+(your\\s+)?"
            + "(weekly|usage|limit|allowance))");
    private static final Pattern P_KEYWORD_PCT =
        Pattern.compile("(weekly|usage|used|limit)[^%]{0,64}?(\\d{1,3})\\s*%");
    private static final Pattern P_ANY_PCT =
        Pattern.compile("(\\d{1,3})\\s*%");

    private static int clampPct(int p) {
        return (p >= 0 && p <= 100) ? p : -1;
    }

    /** Parse one text blob that may describe weekly usage.
     *  Returns used-percent 0..100 or -1. A bare percent with
     *  no weekly/usage context is never accepted (chat text
     *  mentioning "50%" must not become usage). */
    public static int parseUsageText(String text) {
        if (text == null) return -1;
        String t = text.toLowerCase(Locale.ROOT)
            .replaceAll("\\s+", " ").trim();
        if (t.isEmpty() || t.length() > 600) {
            // Long blobs: only the window around "weekly" counts.
            int i = t.indexOf("weekly");
            if (i < 0) return -1;
            t = t.substring(Math.max(0, i - 40),
                Math.min(t.length(), i + 160));
        }
        Matcher m = P_REMAINING_AFTER.matcher(t);
        if (m.find()) return clampPct(100 - Integer.parseInt(m.group(1)));
        m = P_REMAINING_BEFORE.matcher(t);
        if (m.find()) return clampPct(100 - Integer.parseInt(m.group(2)));
        m = P_USED.matcher(t);
        if (m.find()) return clampPct(Integer.parseInt(m.group(1)));
        m = P_KEYWORD_PCT.matcher(t);
        if (m.find()) return clampPct(Integer.parseInt(m.group(2)));
        if (t.contains("weekly") || t.contains("usage")) {
            m = P_ANY_PCT.matcher(t);
            if (m.find()) return clampPct(Integer.parseInt(m.group(1)));
        }
        return -1;
    }

    /** Line-window parse of a sheet/page text dump: the Weekly
     *  limit row and its percent may be sibling lines. */
    public static int parseUsageLines(String text) {
        if (text == null) return -1;
        String[] lines = text.split("\\n+");
        for (int i = 0; i < lines.length; i++) {
            StringBuilder win = new StringBuilder();
            for (int j = Math.max(0, i - 1);
                    j < Math.min(lines.length, i + 3); j++) {
                if (win.length() > 0) win.append(' ');
                win.append(lines[j].trim());
            }
            String w = win.toString();
            String low = w.toLowerCase(Locale.ROOT);
            if (low.contains("weekly") || low.contains("usage")) {
                int p = parseUsageText(w);
                if (p >= 0) return p;
            }
        }
        return -1;
    }

    /** Progressbar aria anywhere: valuetext percent wins, else
     *  now/max — but only with weekly/usage context in the
     *  surrounding label/text (a random progressbar in chat is
     *  not usage). inSheet counts as context. */
    public static int parseProgressbar(String contextText,
            String ariaLabel, String valueText,
            double now, double max, boolean inSheet) {
        String ctx = ((contextText == null ? "" : contextText) + " "
            + (ariaLabel == null ? "" : ariaLabel))
            .toLowerCase(Locale.ROOT);
        boolean usageCtx = inSheet || ctx.contains("weekly")
            || ctx.contains("usage") || ctx.contains("limit");
        if (valueText != null && !valueText.trim().isEmpty()) {
            int p = parseUsageText(valueText + " weekly usage");
            if (p >= 0 && usageCtx) return p;
            if (p >= 0 && valueText.contains("%")
                    && (ctx.contains("weekly") || ctx.contains("usage")))
                return p;
        }
        if (!usageCtx) return -1;
        if (Double.isNaN(now) || Double.isNaN(max) || max <= 0)
            return -1;
        return clampPct((int) Math.round(now / max * 100.0));
    }

    /** Visible-scrape acceptance: same honesty as V53, plus a
     *  document-scoped progressbar/weekly row outside a sheet
     *  counts when it carries weekly context; chat never. */
    public static boolean visibleAccepted(int percent,
            boolean inSheet, boolean weeklyContext, boolean chatText) {
        return V53.scrapeAccepted(percent, inSheet,
            weeklyContext, chatText);
    }

    // ---------- toast dedupe ----------
    public static final long TOAST_DEDUPE_MS = 10L * 60 * 1000;
    public static final long AGE_REFRESH_MS = 15L * 60 * 1000;

    /** Toast only when the value changed, or the stored value
     *  was stale/unknown so its age genuinely refreshed — and
     *  never the same percent twice inside the dedupe window
     *  (visible polling must not spam). */
    public static boolean shouldToastUsage(int prevPercent,
            long prevUpdated, int newPercent, long now,
            int lastToastPercent, long lastToastAt) {
        if (newPercent < 0 || newPercent > 100) return false;
        if (lastToastPercent == newPercent && lastToastAt > 0
                && now - lastToastAt < TOAST_DEDUPE_MS) return false;
        if (prevPercent != newPercent) return true;
        if (prevUpdated <= 0) return true;
        return now - prevUpdated >= AGE_REFRESH_MS;
    }

    // ---------- guided capture state machine ----------
    public static final long GUIDED_POLL_MS = 1500L;
    public static final long GUIDED_TIMEOUT_MS = 90_000L;
    public static final long VISIBLE_POLL_MS = 15_000L;
    public static final long VISIBLE_CLICK_DEBOUNCE_MS = 1200L;

    public static final String GUIDED_POLL = "poll";
    public static final String GUIDED_CAPTURED = "captured";
    public static final String GUIDED_TIMEOUT = "timeout";
    public static final String GUIDED_CANCELLED = "cancelled";

    /** Dry state machine for "Open agent & capture": poll the
     *  visible page fast, stop on capture/cancel/timeout. */
    public static String guidedAction(boolean captured,
            boolean cancelled, long startedAt, long now) {
        if (captured) return GUIDED_CAPTURED;
        if (cancelled) return GUIDED_CANCELLED;
        if (startedAt > 0 && now - startedAt >= GUIDED_TIMEOUT_MS)
            return GUIDED_TIMEOUT;
        return GUIDED_POLL;
    }

    /** Identity guard for visible capture (same policy as
     *  IdentityCapture): a late callback after a warm switch
     *  must never write one agent's usage into another slot. */
    public static boolean maySaveVisible(int capturedSlot,
            int currentSlot) {
        return IdentityCapture.maySave(capturedSlot, currentSlot);
    }
}
