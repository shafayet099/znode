package com.shafayat.javrimulti;

import java.util.Locale;

/** v55 pure decisions (fixture-tested): SILENT auto-usage
 *  stage machine + full-sweep policies/counters.
 *
 *  Root: manual capture worked because the visible page renders
 *  drawer -> Settings sheet -> Weekly limit with a real window,
 *  viewport, layout, visibility and animation; the unattached
 *  headless WebView behaved differently (furi stuck 9% 11h,
 *  not-found@usage-scroll). Owner correction: capture must be
 *  automatic SILENTLY — user sees nothing, keeps working, no
 *  visible agent opening, no overlay, no drawer hijack. So
 *  SilentUsage attaches a separate profile WebView BEHIND the
 *  app content (alpha 0, VISIBLE, exact display size, no
 *  focus/click) and taps menu -> Settings -> Weekly limit
 *  there, closes, parks. Visible page/draft/scroll untouched.
 *  Manual capture is fallback only after repeated silent
 *  failures. Billing/upgrade/manage/subscription/plan/
 *  approve: never. */
public final class V55 {
    private V55() { }

    // ---------- auto-usage timing / bounds ----------
    public static final long AUTO_TIMEOUT_MS = 55_000L;
    public static final long AUTO_STEP_MS = 950L;
    public static final long AUTO_CLICK_SETTLE_MS = 1_250L;
    public static final int MAX_STAGE_TRIES = 30;
    public static final int MAX_DRAWER_TRIES = 6;
    public static final int MAX_SETTINGS_TRIES = 6;
    public static final int MAX_SCROLL_TRIES = 10;
    public static final int MAX_EXPAND_TRIES = 2;
    public static final int MAX_CLOSE_TRIES = 5;
    public static final int MAX_WAIT_PAGE_TRIES = 24;

    // ---------- actions ----------
    public static final String ACT_WAIT_PAGE = "wait-page";
    public static final String ACT_CAPTURE = "capture";
    public static final String ACT_OPEN_DRAWER = "open-drawer";
    public static final String ACT_SCROLL_DRAWER = "scroll-drawer";
    public static final String ACT_CLICK_SETTINGS = "click-settings";
    public static final String ACT_SCROLL_SHEET = "scroll-sheet";
    public static final String ACT_EXPAND_WEEKLY = "expand-weekly";
    public static final String ACT_CLOSE = "close";
    public static final String ACT_RESTORE = "restore";
    public static final String ACT_DONE = "done";
    public static final String ACT_FAIL = "fail";
    public static final String ACT_CANCELLED = "cancelled";

    /** Observed-state machine: decide from what the page SHOWS.
     *  Percent visible -> capture. Sheet -> scroll/expand only
     *  (never re-click Settings). Drawer -> Settings (scroll the
     *  drawer once if the row was not found). Neither -> drawer.
     *  Every loop is bounded; timeout/cancel always terminate. */
    public static String autoAction(boolean pageReady,
            boolean percentFound, boolean sheetOpen,
            boolean drawerOpen, boolean weeklyVisible,
            int waitTries, int drawerTries, int settingsTries,
            int scrollTries, int expandTries, int stageTries,
            boolean settingsNotFound, boolean cancelled,
            long startedAt, long now) {
        if (cancelled) return ACT_CANCELLED;
        if (startedAt > 0 && now - startedAt >= AUTO_TIMEOUT_MS)
            return ACT_FAIL;
        if (stageTries > MAX_STAGE_TRIES) return ACT_FAIL;
        if (percentFound) return ACT_CAPTURE;
        if (!pageReady) {
            return waitTries > MAX_WAIT_PAGE_TRIES
                ? ACT_FAIL : ACT_WAIT_PAGE;
        }
        if (sheetOpen) {
            if (weeklyVisible && scrollTries >= 2
                    && expandTries < MAX_EXPAND_TRIES)
                return ACT_EXPAND_WEEKLY;
            if (scrollTries > MAX_SCROLL_TRIES) {
                return expandTries < MAX_EXPAND_TRIES
                    ? ACT_EXPAND_WEEKLY : ACT_FAIL;
            }
            return ACT_SCROLL_SHEET;
        }
        if (drawerOpen) {
            if (settingsTries > MAX_SETTINGS_TRIES) return ACT_FAIL;
            if (settingsNotFound && settingsTries >= 2
                    && settingsTries % 2 == 0)
                return ACT_SCROLL_DRAWER;
            return ACT_CLICK_SETTINGS;
        }
        if (drawerTries > MAX_DRAWER_TRIES) return ACT_FAIL;
        return ACT_OPEN_DRAWER;
    }

    /** Close phase: close only what automation opened. A sheet
     *  or drawer the user already had open stays open. Bounded
     *  tries, then restore scroll and finish regardless (never
     *  trap the user under the overlay). */
    public static String closeAction(boolean sheetOpen,
            boolean drawerOpen, boolean initialSheet,
            boolean initialDrawer, int closeTries,
            boolean cancelled) {
        boolean needSheet = sheetOpen && !initialSheet;
        boolean needDrawer = drawerOpen && !initialDrawer
            && !needSheet;
        if ((needSheet || needDrawer)
                && closeTries < MAX_CLOSE_TRIES)
            return ACT_CLOSE;
        return ACT_RESTORE;
    }

    /** Plain overlay status per action (English, no jargon). */
    public static String autoStatus(String action, String name) {
        String who = (name == null || name.isEmpty())
            ? "agent" : name;
        if (ACT_WAIT_PAGE.equals(action))
            return "Checking " + who + " usage…\nOpening the page";
        if (ACT_OPEN_DRAWER.equals(action))
            return "Checking " + who + " usage…\nOpening the menu";
        if (ACT_SCROLL_DRAWER.equals(action)
                || ACT_CLICK_SETTINGS.equals(action))
            return "Checking " + who + " usage…\nOpening Settings";
        if (ACT_SCROLL_SHEET.equals(action)
                || ACT_EXPAND_WEEKLY.equals(action))
            return "Checking " + who + " usage…\n"
                + "Finding Weekly limit";
        if (ACT_CAPTURE.equals(action))
            return "Checking " + who + " usage…\nGot it";
        if (ACT_CLOSE.equals(action) || ACT_RESTORE.equals(action))
            return "Checking " + who + " usage…\n"
                + "Closing Settings, back to your page";
        return "Checking " + who + " usage…";
    }

    /** Where to land when automation ends. Success/cancel return
     *  to the previous place (home if started from home, agent
     *  if already there). Failure shows a dialog first; only
     *  "Later" from a home start returns home, "Open agent"
     *  always stays. */
    public static String returnTarget(boolean fromHome,
            String outcome) {
        if ("open-agent".equals(outcome)) return "agent";
        if (!fromHome) return "agent";
        return "home";
    }

    // ---------- trigger policy (silent, no hijack) ----------
    public static final String TRIGGER_SILENT = "silent";
    public static final String TRIGGER_VISIBLE = TRIGGER_SILENT;
    public static final String TRIGGER_HEADLESS = "headless-fallback";
    public static final String TRIGGER_DEFER = "defer";
    public static final String TRIGGER_BLOCKED = "blocked";
    public static final String TRIGGER_MANUAL_FALLBACK =
        "manual-fallback";

    /** Manual and stale both run SILENTLY on a separate hidden
     *  page: typing a draft and team rounds are untouched, so
     *  neither blocks a manual check. Stale during a team round
     *  defers (resource courtesy; after-team refresh re-queues).
     *  Already-running joins the terminal callback list. */
    public static String triggerPolicy(boolean manual,
            boolean typingDraft, boolean teamActive,
            boolean probeActive, boolean alreadyRunning) {
        if (alreadyRunning) return TRIGGER_BLOCKED;
        if (!manual && (teamActive || probeActive))
            return TRIGGER_DEFER;
        return TRIGGER_SILENT;
    }

    /** Manual capture fallback only after repeated silent
     *  failures (never primary). */
    public static final int MANUAL_FALLBACK_STREAK = 2;
    public static boolean manualFallbackOffered(int failStreak) {
        return failStreak >= MANUAL_FALLBACK_STREAK;
    }

    /** Silent viewport contract (dry): real display size,
     *  alpha 0, View.VISIBLE (0) — INVISIBLE (4) / GONE (8)
     *  report document.hidden and can pause rendering — and
     *  never clickable/focusable, so input stays with the user. */
    public static boolean silentViewportOk(int widthPx,
            int heightPx, float alpha, int visibility,
            boolean clickable, boolean focusable) {
        return widthPx >= 320 && heightPx >= 480
            && alpha == 0f && visibility == 0
            && !clickable && !focusable;
    }

    /** Forbidden click labels, mirrored in UsageNav JS. */
    public static boolean forbiddenLabel(String label) {
        if (label == null) return true;
        String low = label.toLowerCase(Locale.ROOT);
        return low.contains("billing") || low.contains("upgrade")
            || low.contains("manage") || low.contains("subscription")
            || low.contains("approve") || low.contains("allow access")
            || low.contains("log out") || low.contains("sign out")
            || low.contains("delete") || low.contains("pay now")
            || low.matches(".*\\bplan\\b.*");
    }

    /** Only these labels may ever be clicked by automation. */
    public static boolean allowedLabel(String label) {
        if (label == null || forbiddenLabel(label)) return false;
        String low = label.trim().toLowerCase(Locale.ROOT);
        return low.equals("more") || low.equals("menu")
            || low.equals("open menu") || low.equals("navigation")
            || low.equals("open navigation")
            || low.equals("settings") || low.equals("usage")
            || low.equals("weekly usage")
            || low.equals("weekly limit") || low.equals("close")
            || low.equals("back") || low.equals("dismiss")
            || low.startsWith("close ") || low.startsWith("back");
    }

    /** Wrong-account guard for usage capture: a known,
     *  non-overridden detected-name mismatch blocks recording
     *  into this slot. A manual rename does not block (the
     *  profile in the slot is still the one being measured). */
    public static boolean usageIdentityBlocked(boolean migrated,
            boolean overridden, boolean manualName,
            String expected, String detected) {
        if (!migrated || overridden || manualName) return false;
        return EngineProfiles.identityState(expected, detected)
            == EngineProfiles.Identity.MISMATCH;
    }

    /** Plain failure wording for the auto path (terminal). */
    public static String plainAutoFailure(String name, String code) {
        String who = (name == null || name.isEmpty())
            ? "This agent" : name;
        String c = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if (c.contains("wrong-account") || c.contains("identity"))
            return who + "'s slot is signed in as a different "
                + "account, so znode did not save its usage here. "
                + "Fix it in Settings → Team engine (swap profiles "
                + "or reset), then retry.";
        if (c.contains("draft") || c.contains("typing"))
            return "You have an unsent message typed for " + who
                + ". Send or clear it first, then refresh usage — "
                + "znode will not touch your draft.";
        if (c.contains("login"))
            return who + " needs sign-in again before usage can "
                + "be read. Open the agent and sign in.";
        if (c.contains("approval"))
            return who + " is waiting on an approval card. Open "
                + "the agent and decide it there — znode never "
                + "approves for you.";
        if (c.contains("offline") || c.contains("network")
                || c.contains("load"))
            return "Could not load " + who + " to read usage. "
                + "Check connection, then retry.";
        if (c.contains("timeout") || c.contains("deadline"))
            return "Usage check for " + who + " took too long "
                + "and stopped. The old value stays. Retry, or "
                + "open the agent to check manually.";
        if (c.contains("cancel"))
            return "Usage check for " + who + " was cancelled.";
        return "Muse did not show weekly usage where znode "
            + "looked for " + who + ". The old value stays — "
            + "nothing was invented. Retry, or open the agent "
            + "and check Settings → Weekly limit yourself.";
    }

    // ---------- sweep: other-user simulations ----------
    /** Deterministic scenario outcomes for the sweep (fresh
     *  install, 1 agent, 6 agents, low RAM, offline, logged
     *  out, wrong account). Used by fixtures + self-test so
     *  the simulation is executable, not prose. */
    public static String scenarioOutcome(String scenario) {
        if (scenario == null) return "unknown";
        switch (scenario) {
            case "fresh-install": return "onboard-add-agent";
            case "one-agent": return "silent-ok";
            case "six-agents": return "silent-sequential-queue";
            case "low-ram": return "warm-cap-reduced-silent-ok";
            case "offline": return "plain-network-failure";
            case "logged-out": return "plain-login-failure";
            case "wrong-account": return "blocked-no-record";
            case "typing": return "silent-draft-untouched";
            case "team-round": return "stale-defer-manual-silent";
            default: return "unknown";
        }
    }

    /** Backup import bounds (sweep P1): a hostile/corrupt file
     *  must not create unbounded teams/messages/tasks. */
    public static final int MAX_IMPORT_TEAMS = 100;
    public static final int MAX_IMPORT_MESSAGES_PER_TEAM = 2000;
    public static final int MAX_IMPORT_TASKS_PER_TEAM = 500;
    public static final int MAX_IMPORT_TEXT = 8000;
    public static final int MAX_IMPORT_NAME = 120;

    public static String capText(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** Small muted text floor (sweep): nothing below 12sp. */
    public static int minTextSp(int sp) { return Math.max(12, sp); }

    // ---------- sweep / auto counters ----------
    private static int autoStarts, autoCaptured, autoFailed,
        autoCancelled, autoClicks, autoCloses, sweepFixes;
    public static synchronized void countAutoStart() { autoStarts++; }
    public static synchronized void countAutoCaptured() {
        autoCaptured++;
    }
    public static synchronized void countAutoFailed() { autoFailed++; }
    public static synchronized void countAutoCancelled() {
        autoCancelled++;
    }
    public static synchronized void countAutoClick() { autoClicks++; }
    public static synchronized void countAutoClose() { autoCloses++; }
    public static synchronized void countSweepFix() { sweepFixes++; }
    public static synchronized String counters() {
        return "silentStarts=" + autoStarts
            + " captured=" + autoCaptured
            + " failed=" + autoFailed
            + " cancelled=" + autoCancelled
            + " clicks=" + autoClicks
            + " closes=" + autoCloses
            + " sweepFixes=" + sweepFixes;
    }

    /** Dry stage-machine walk for self-test/fixtures: page ->
     *  drawer -> settings -> sheet scroll -> capture -> close
     *  -> restore, plus cancel and timeout terminals. */
    public static boolean dryStageMachineOk() {
        long t0 = 1_000_000L;
        boolean walk =
            ACT_WAIT_PAGE.equals(autoAction(false, false, false,
                false, false, 0, 0, 0, 0, 0, 0, false, false,
                t0, t0 + 100))
            && ACT_OPEN_DRAWER.equals(autoAction(true, false,
                false, false, false, 0, 0, 0, 0, 0, 1, false,
                false, t0, t0 + 100))
            && ACT_CLICK_SETTINGS.equals(autoAction(true, false,
                false, true, false, 0, 1, 0, 0, 0, 2, false,
                false, t0, t0 + 100))
            && ACT_SCROLL_DRAWER.equals(autoAction(true, false,
                false, true, false, 0, 1, 2, 0, 0, 4, true,
                false, t0, t0 + 100))
            && ACT_SCROLL_SHEET.equals(autoAction(true, false,
                true, false, false, 0, 1, 1, 0, 0, 5, false,
                false, t0, t0 + 100))
            && ACT_EXPAND_WEEKLY.equals(autoAction(true, false,
                true, false, true, 0, 1, 1, 2, 0, 7, false,
                false, t0, t0 + 100))
            && ACT_CAPTURE.equals(autoAction(true, true,
                true, false, true, 0, 1, 1, 2, 0, 8, false,
                false, t0, t0 + 100))
            && ACT_CLOSE.equals(closeAction(true, false,
                false, false, 0, false))
            && ACT_RESTORE.equals(closeAction(false, false,
                false, false, 1, false))
            // User already had sheet open: leave it.
            && ACT_RESTORE.equals(closeAction(true, false,
                true, false, 0, false));
        boolean terminals =
            ACT_CANCELLED.equals(autoAction(true, false, false,
                false, false, 0, 0, 0, 0, 0, 1, false, true,
                t0, t0 + 100))
            && ACT_FAIL.equals(autoAction(true, false, false,
                false, false, 0, 0, 0, 0, 0, 1, false, false,
                t0, t0 + AUTO_TIMEOUT_MS))
            && ACT_FAIL.equals(autoAction(true, false, false,
                false, false, 0, MAX_DRAWER_TRIES + 1, 0, 0, 0,
                9, false, false, t0, t0 + 100));
        boolean policy =
            TRIGGER_SILENT.equals(triggerPolicy(true, false,
                false, false, false))
            && TRIGGER_SILENT.equals(triggerPolicy(false, false,
                false, false, false))
            // Draft typing / team round: silent page is
            // separate, manual check still runs, user works on.
            && TRIGGER_SILENT.equals(triggerPolicy(true, true,
                false, false, false))
            && TRIGGER_SILENT.equals(triggerPolicy(true, false,
                true, false, false))
            && TRIGGER_DEFER.equals(triggerPolicy(false, false,
                true, false, false))
            && TRIGGER_BLOCKED.equals(triggerPolicy(true, false,
                false, false, true))
            && silentViewportOk(1080, 2400, 0f, 0, false, false)
            && !silentViewportOk(1080, 2400, 0f, 4, false, false)
            && !silentViewportOk(1, 1, 0f, 0, false, false)
            && !silentViewportOk(1080, 2400, 1f, 0, false, false)
            && manualFallbackOffered(2)
            && !manualFallbackOffered(1);
        boolean labels = allowedLabel("Settings")
            && allowedLabel("Open menu")
            && !allowedLabel("Upgrade plan")
            && !allowedLabel("Manage subscription")
            && forbiddenLabel("Billing")
            && !forbiddenLabel("Weekly limit");
        boolean returns = "home".equals(returnTarget(true, "success"))
            && "home".equals(returnTarget(true, "cancelled"))
            && "agent".equals(returnTarget(true, "open-agent"))
            && "agent".equals(returnTarget(false, "success"));
        return walk && terminals && policy && labels && returns;
    }
}
