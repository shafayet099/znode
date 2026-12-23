package com.shafayat.javrimulti;

import java.util.List;
import java.util.Set;

/** v50 pure decisions (no Android imports, fixture-tested):
 *  keep-warm trim severity, immediate sequential preload choice,
 *  switch outcome/overlay, renderer-gone recovery budget, and
 *  usage stale-trigger with foreground backoff bypass.
 *
 *  Phone roots (v49): parked=2 hits=0 misses=3 preloads=0;
 *  switching fast after a few minutes, then loading again, then
 *  fast. Simulated causes fixed here + in callers:
 *  - preload was a 4s idle timer that every content check /
 *    switch reset, so it starved (preloads=0);
 *  - trimMemory treated level>=RUNNING_LOW(10) as severe, but
 *    UI_HIDDEN=20 and BACKGROUND=40 are larger numbers, so
 *    merely leaving the agent screen dropped every non-visible
 *    warm page (fast -> loads -> fast again);
 *  - in-activity warm hits were never counted, so hits=0 lied;
 *  - a parked page whose renderer died kept a dead entry whose
 *    old activity client could not recover it;
 *  - usage backoff (30m) could block the first stale refresh
 *    after returning to Main, leaving a 10h-old ring stale. */
public final class V50 {
    private V50() { }

    // ComponentCallbacks2 trim levels (values matter: the
    // background levels are numerically LARGER than the running
    // levels, so "level >= X" is not a severity test).
    public static final int TRIM_RUNNING_MODERATE = 5;
    public static final int TRIM_RUNNING_LOW = 10;
    public static final int TRIM_RUNNING_CRITICAL = 15;
    public static final int TRIM_UI_HIDDEN = 20;
    public static final int TRIM_BACKGROUND = 40;
    public static final int TRIM_MODERATE = 60;
    public static final int TRIM_COMPLETE = 80;

    /** Drop non-visible warm pages only on severe pressure:
     *  running-critical, background-moderate/complete, or an
     *  explicit low-memory callback. Moderate/low/UI-hidden/
     *  background keep the warm pages (that is the whole point
     *  of keep-warm); the cap still bounds memory. */
    public static boolean trimDropsWarm(int level, boolean lowMemory) {
        if (lowMemory) return true;
        return level == TRIM_RUNNING_CRITICAL
            || level >= TRIM_MODERATE;
    }

    // ---------- preload ----------
    /** Preload starts right after first content proof (small
     *  settle delay so the visible page paints first), never a
     *  multi-second idle timer that activity keeps resetting. */
    public static final long PRELOAD_DELAY_MS = 250L;

    /** Next slot to preload, or 0. Sequential (one in flight),
     *  cap-bounded counting visible + warm + parked, never the
     *  visible slot, only named migrated agents not already
     *  warm/parked. Candidates are scanned in slot order. */
    public static int preloadNext(int visibleSlot, int cap,
            int warmCount, int inFlightSlot,
            List<Integer> candidates, Set<Integer> alreadyWarm) {
        if (inFlightSlot > 0) return 0;
        if (warmCount >= Math.max(1, cap)) return 0;
        if (candidates == null) return 0;
        for (Integer s : candidates) {
            if (s == null || s < 1) continue;
            if (s == visibleSlot) continue;
            if (alreadyWarm != null && alreadyWarm.contains(s))
                continue;
            return s;
        }
        return 0;
    }

    // ---------- switch outcome ----------
    public static final String SWITCH_HIT = "hit";
    public static final String SWITCH_WARMING = "warming";
    public static final String SWITCH_MISS = "miss";

    /** hit = adopted page with content proven (instant, no
     *  overlay); warming = adopted page still loading (poster /
     *  static placeholder, no spinner overlay); miss = fresh
     *  load (loading overlay, over poster when one exists). */
    public static String switchOutcome(boolean adopted,
            boolean contentSeen) {
        if (adopted && contentSeen) return SWITCH_HIT;
        if (adopted) return SWITCH_WARMING;
        return SWITCH_MISS;
    }

    public static boolean switchShowsOverlay(String outcome) {
        return SWITCH_MISS.equals(outcome);
    }

    public static boolean switchShowsPoster(String outcome,
            boolean hasPoster) {
        return hasPoster && !SWITCH_HIT.equals(outcome);
    }

    // ---------- renderer-gone recovery ----------
    /** Reload once per slot per minute; a second renderer death
     *  inside the window stops (plain error / evict only) so a
     *  memory-starved phone cannot crash-loop reloading Muse. */
    public static final long RENDERER_RECOVERY_WINDOW_MS = 60_000L;

    public static boolean rendererReloadAllowed(
            long lastRecoveryAt, long now) {
        if (lastRecoveryAt <= 0) return true;
        return now - lastRecoveryAt >= RENDERER_RECOVERY_WINDOW_MS;
    }

    // ---------- usage stale trigger ----------
    /** Queue a stale agent on Main foreground. Failure backoff
     *  still stops resume-spam inside one foreground session,
     *  but the FIRST stale trigger of a new foreground session
     *  bypasses backoff (a 10h-stale ring must refresh when the
     *  owner returns, even if an attempt failed 5m ago in the
     *  background). Manual refresh always bypasses (existing). */
    public static boolean usageStaleTrigger(int percent,
            long updated, long lastAttempt, long now,
            boolean firstForegroundTrigger) {
        if (!V47.usageStale(percent, updated, now)) return false;
        if (firstForegroundTrigger) return true;
        return !V47.usageBackoff(lastAttempt, now, false);
    }
}
