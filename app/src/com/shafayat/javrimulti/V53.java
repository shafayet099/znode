package com.shafayat.javrimulti;

import java.util.Locale;

/** v53 pure decisions (no Android imports, fixture-tested):
 *  usage terminal-feedback guarantee, error taxonomy, observed-
 *  state usage stage machine, hashed inventory, queue coalescing,
 *  and architecture counters. The phone bug: Refresh usage showed
 *  "checking in background" then NOTHING — manual jobs had no
 *  terminal callback, queue drops/cancels were log-only, and the
 *  stage machine could re-click Settings instead of scrolling. */
public final class V53 {
    private V53() { }

    // ---------- terminal feedback ----------
    public static final long MANUAL_DEADLINE_MS = 75_000L;
    public static final long AUTO_DEADLINE_MS = 90_000L;
    /** Every manual refresh ends in exactly one terminal event:
     *  success toast, or failure dialog (Retry / Open agent). */
    public static boolean terminalRequired(boolean manual) {
        return manual;
    }
    public static boolean deadlineExceeded(long startedAt, long now,
            boolean manual) {
        if (startedAt <= 0) return false;
        return now - startedAt >= (manual
            ? MANUAL_DEADLINE_MS : AUTO_DEADLINE_MS);
    }
    /** Coalescing a duplicate manual tap onto a running/queued job
     *  is fine ONLY if its callback joins the terminal list. */
    public static String queueAction(boolean runningSameSlot,
            boolean queuedSameSlot, boolean manual) {
        if (runningSameSlot || queuedSameSlot)
            return manual ? "join-terminal" : "coalesce";
        return "enqueue";
    }

    // ---------- error taxonomy ----------
    public static final String ERR_LOGIN = "login";
    public static final String ERR_APPROVAL = "approval";
    public static final String ERR_IDENTITY = "identity";
    public static final String ERR_PROFILE = "profile";
    public static final String ERR_NETWORK = "network";
    public static final String ERR_NOT_FOUND = "not-found";
    public static final String ERR_TIMEOUT = "timeout";
    public static final String ERR_CANCELLED = "cancelled";
    public static final String ERR_RENDERER = "renderer";
    public static final String ERR_UNKNOWN = "unknown";

    public static String errorKind(String code) {
        String c = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if (c.contains("login")) return ERR_LOGIN;
        if (c.contains("approval")) return ERR_APPROVAL;
        if (c.contains("identity") || c.contains("generation"))
            return ERR_IDENTITY;
        if (c.contains("profile") || c.contains("not-migrated"))
            return ERR_PROFILE;
        if (c.contains("render")) return ERR_RENDERER;
        if (c.contains("team-round") || c.contains("cancel")
                || c.contains("activity-gone")) return ERR_CANCELLED;
        if (c.contains("timeout") || c.contains("watchdog")
                || c.contains("deadline")) return ERR_TIMEOUT;
        if (c.contains("not-found") || c.contains("no-usage")
                || c.contains("below-confidence")
                || c.contains("js-error")) return ERR_NOT_FOUND;
        if (c.contains("network") || c.contains("load")
                || c.contains("offline") || c.contains("ssl"))
            return ERR_NETWORK;
        return ERR_UNKNOWN;
    }

    /** Plain words for the user; never a bare stage code. */
    public static String plainUsageFailure(String name, String code) {
        String who = (name == null || name.isEmpty()) ? "This agent" : name;
        switch (errorKind(code)) {
            case ERR_LOGIN:
                return who + " needs sign-in again before usage can "
                    + "be read. Open the agent and sign in.";
            case ERR_APPROVAL:
                return who + " is waiting on an approval card. Open "
                    + "the agent and decide it there — znode never "
                    + "approves for you.";
            case ERR_IDENTITY:
                return "The account changed while checking, so the "
                    + "old result was thrown away. Try again.";
            case ERR_PROFILE:
                return who + " is not migrated to the team engine "
                    + "yet, so background usage cannot run.";
            case ERR_RENDERER:
                return "The background page crashed while checking "
                    + who + ". Try again.";
            case ERR_CANCELLED:
                return "Usage check for " + who + " was paused "
                    + "(team round or screen change). Try again.";
            case ERR_TIMEOUT:
                return "Usage check for " + who + " took too long "
                    + "and stopped. Check connection, then retry.";
            case ERR_NETWORK:
                return "Could not load " + who + " to read usage. "
                    + "Check connection, then retry.";
            case ERR_NOT_FOUND:
                return "Muse did not show weekly usage where znode "
                    + "looked for " + who + ". Retry, or open the "
                    + "agent and check Settings → Weekly limit.";
            default:
                return "Usage check for " + who + " failed. Retry, "
                    + "or open the agent to check manually.";
        }
    }

    public static String plainUsageSuccess(String name, int percent,
            String reset) {
        String who = (name == null || name.isEmpty()) ? "Agent" : name;
        String s = who + " weekly usage: " + percent + "% used";
        if (reset != null && !reset.trim().isEmpty())
            s += " · " + reset.trim();
        return s + " · just now";
    }

    // ---------- observed-state stage machine ----------
    // Decide from what the page SHOWS, not what we last clicked.
    // Sheet open => scroll/parse only, NEVER click Settings again
    // (re-clicking the heading could close the sheet). Drawer
    // open => click Settings. Neither => open drawer.
    public static final String ACT_SCRAPE = "scrape";
    public static final String ACT_OPEN_DRAWER = "open-drawer";
    public static final String ACT_CLICK_SETTINGS = "click-settings";
    public static final String ACT_SCROLL_SHEET = "scroll-sheet";
    public static final String ACT_EXPAND_WEEKLY = "expand-weekly";
    public static final String ACT_GIVE_UP = "give-up";

    public static String usageAction(boolean percentFound,
            boolean sheetOpen, boolean drawerOpen,
            boolean weeklyVisible, int scrollTries,
            int stageTries) {
        if (percentFound) return ACT_SCRAPE;
        if (stageTries > 26) return ACT_GIVE_UP;
        if (sheetOpen) {
            if (weeklyVisible && scrollTries >= 2)
                return ACT_EXPAND_WEEKLY;
            if (scrollTries > 12) return ACT_GIVE_UP;
            return ACT_SCROLL_SHEET;
        }
        if (drawerOpen) return ACT_CLICK_SETTINGS;
        return ACT_OPEN_DRAWER;
    }

    /** Scrape acceptance: percent inside sheet always; percent on
     *  a settings page (no sheet) only with weekly context; chat
     *  text never. */
    public static boolean scrapeAccepted(int percent, boolean inSheet,
            boolean weeklyContext, boolean chatText) {
        if (percent < 0 || percent > 100 || chatText) return false;
        return inSheet || weeklyContext;
    }

    // ---------- hashed inventory ----------
    /** Diagnostics inventory without raw labels/text: counts +
     *  a stable short hash of the label set. */
    public static String inventoryHash(String labels) {
        if (labels == null) labels = "";
        long h = 1469598103934665603L;
        for (int i = 0; i < labels.length(); i++) {
            h ^= labels.charAt(i);
            h *= 1099511628211L;
        }
        return String.format(Locale.ROOT, "%08x", (int) (h & 0xffffffffL));
    }

    // ---------- architecture counters ----------
    private static int navOps, identityOps, teamJobOps,
        bridgeBuilds, downloadFacadeOps, webViewFactoryOps;
    public static synchronized void countNav() { navOps++; }
    public static synchronized void countIdentity() { identityOps++; }
    public static synchronized void countTeamJob() { teamJobOps++; }
    public static synchronized void countBridgeBuild() { bridgeBuilds++; }
    public static synchronized void countDownloadFacade() {
        downloadFacadeOps++;
    }
    public static synchronized void countWebViewFactory() {
        webViewFactoryOps++;
    }
    public static synchronized String archCounters() {
        return "nav=" + navOps + " identity=" + identityOps
            + " teamJob=" + teamJobOps + " bridgeBuilds=" + bridgeBuilds
            + " downloadsFacade=" + downloadFacadeOps
            + " webViewFactory=" + webViewFactoryOps;
    }
}
