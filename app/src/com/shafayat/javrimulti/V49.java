package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** v49 pure decisions (no Android imports, fixture-tested):
 *  warm agent WebView cache sizing/LRU eviction, usage drawer ->
 *  settings-sheet -> usage-scroll -> parse stage machine, chat
 *  candidate rejection, download-hook frame dedupe. */
public final class V49 {
    private V49() { }

    // ---------- warm cache ----------
    /** 3 warm profile WebViews on normal phones, 2 when RAM is
     *  tight (low-RAM flag or <=4 GB total). Current + previous +
     *  one preload is enough for fast J1/F2 switching. */
    public static int warmCap(long totalMemMb, boolean lowRam) {
        if (lowRam || (totalMemMb > 0 && totalMemMb <= 4096)) return 2;
        return 3;
    }

    /** Slots to evict (LRU first) so at most cap remain, never
     *  evicting the protected (visible) slot. Input is LRU->MRU. */
    public static List<Integer> warmEvictions(List<Integer> lruToMru,
            int cap, int protectedSlot) {
        List<Integer> out = new ArrayList<>();
        if (lruToMru == null) return out;
        int keep = Math.max(1, cap);
        int remaining = lruToMru.size();
        for (Integer s : lruToMru) {
            if (remaining <= keep) break;
            if (s == null || s == protectedSlot) continue;
            out.add(s);
            remaining--;
        }
        return out;
    }

    /** A parked WebView may be reused only for the same slot and
     *  the same account generation (swap/reset bumps generation),
     *  with real content already proven — otherwise reload. */
    public static boolean warmReusable(int entrySlot, long entryGen,
            boolean contentSeen, int wantSlot, long wantGen) {
        return entrySlot == wantSlot && entryGen == wantGen
            && contentSeen;
    }

    // ---------- usage stage machine ----------
    // Stages: drawer (More/menu) -> settings-sheet (Settings row
    // in drawer, sheet opens over chat) -> usage-scroll (scroll
    // INSIDE the sheet until Weekly limit is visible) -> parse.
    public static final String STAGE_DRAWER = "drawer";
    public static final String STAGE_SETTINGS_SHEET = "settings-sheet";
    public static final String STAGE_USAGE_SCROLL = "usage-scroll";
    public static final String STAGE_PARSE = "parse";

    /** Next stage after a click result. clickedStage is what the
     *  JS reports it actually clicked: more|settings|usage|scroll|
     *  scroll-sheet|usage-scroll|none. Sheet visibility gates the
     *  move to usage-scroll: Settings clicked but no sheet yet
     *  means WAIT in settings-sheet, never scroll the chat. */
    public static String usageNextStage(String stage,
            String clickedStage, boolean sheetSeen,
            boolean scrapeFound) {
        if (scrapeFound) return STAGE_PARSE;
        if (stage == null) stage = STAGE_DRAWER;
        String c = clickedStage == null ? "" : clickedStage;
        switch (stage) {
            case STAGE_DRAWER:
                if ("settings".equals(c))
                    return sheetSeen ? STAGE_USAGE_SCROLL
                        : STAGE_SETTINGS_SHEET;
                if ("more".equals(c)) return STAGE_SETTINGS_SHEET;
                return STAGE_DRAWER;
            case STAGE_SETTINGS_SHEET:
                if (sheetSeen) return STAGE_USAGE_SCROLL;
                if ("settings".equals(c)) return STAGE_SETTINGS_SHEET;
                return STAGE_SETTINGS_SHEET;
            case STAGE_USAGE_SCROLL:
                return STAGE_USAGE_SCROLL;
            default:
                return stage;
        }
    }

    /** Click stage to request from JS for a machine stage. */
    public static String usageClickStage(String stage) {
        if (STAGE_DRAWER.equals(stage)) return "more";
        if (STAGE_SETTINGS_SHEET.equals(stage)) return "settings";
        return "usage";
    }

    /** Failure code keeps the exact stage (drawer/settings-sheet/
     *  usage-scroll/parse), never a bare not-found. */
    public static String usageFailCode(String stage) {
        return "not-found@" + (stage == null || stage.isEmpty()
            ? STAGE_DRAWER : stage);
    }

    // ---------- scrape candidate hygiene ----------
    /** Chat messages behind the settings sheet must never be
     *  usage candidates (phone log: 'Assistant message: ...usage
     *  auto...' scored 40 keyword-no-percent). */
    public static boolean isChatCandidateText(String text) {
        if (text == null) return false;
        String t = text.trim().toLowerCase(Locale.ROOT);
        return t.startsWith("assistant message:")
            || t.startsWith("user message:")
            || t.startsWith("you:")
            || t.contains("assistant message:")
            || t.contains("user message:");
    }

    /** Parse only counts inside the settings sheet when a sheet
     *  is open; with no sheet, a weekly-limit parse on the page
     *  itself is still accepted (settings as full page). */
    public static boolean usageParseAccepted(boolean sheetSeen,
            boolean inSheet, int percent) {
        if (percent < 0 || percent > 100) return false;
        return !sheetSeen || inSheet;
    }

    // ---------- download hook frames ----------
    /** Cross-origin iframes are logged once, then silently
     *  skipped (was: 2 log lines every 4s forever). */
    public static boolean hookFrameShouldLog(boolean alreadySeen) {
        return !alreadySeen;
    }
    /** Frame rescan interval backs off once frames are known. */
    public static long hookFrameIntervalMs(int scans) {
        if (scans < 3) return 4000L;
        if (scans < 8) return 15000L;
        return 30000L;
    }
}
