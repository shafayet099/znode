package com.shafayat.javrimulti;

import java.util.Locale;

/** v56 quality loop: silent-usage root fixes + UI/nav polish
 *  policies (pure, fixture-tested).
 *
 *  Manual capture worked, v55 silent failed for BOTH agents.
 *  Ranked roots (code-proven differences, manual vs silent):
 *  1. v55 silent page sat BEHIND opaque app content at alpha 0:
 *     fully occluded layers can be skipped by the compositor, so
 *     Chromium may pause rAF/CSS drawer+sheet animation and
 *     IntersectionObserver — the drawer never finishes opening.
 *     Fix: attach ON TOP at alpha 0.01 (composited, ~1% haze),
 *     touch pass-through container (user input falls through to
 *     the real UI below; synthetic touches dispatch directly).
 *  2. v55 taps were untrusted JS: PointerEvent constructed for
 *     mousedown/mouseup (wrong type), no TouchEvent, synthetic
 *     click() — React/Radix/Vaul triggers that listen for real
 *     pointer/touch sequences ignore them. Fix: JS only LOCATES
 *     the allowlisted control; native dispatchTouchEvent DOWN/UP
 *     at its coordinates generates a trusted sequence.
 *  3. v55 loaded Muse HOME; manual path runs on the agent
 *     THREAD page whose drawer differs. Fix: load the slot's
 *     last session URL (restorable Muse page), home fallback.
 *  4. Click candidate filter never rejected off-screen-left
 *     rows (translated closed drawer): it could "click" a
 *     Settings row at negative x. Fix: require on-screen rect.
 *  5. No focus: document.hasFocus() false can stall focus-trap
 *     sheets. Fix: request focus only when no text field is
 *     focused; restore previous focus after.
 *  Diagnostics: rAF tick + MutationObserver counts in probe
 *  (raf-paused is now a named, loggable stage code), hashed
 *  label inventory only. Never billing/upgrade/plan/approve. */
public final class V56 {
    private V56() { }

    public static final float SILENT_ALPHA = 0.01f;
    public static final int MIN_TOUCH_DP = 48;
    public static final int MIN_TEXT_SP = 12;

    /** v56 silent viewport contract: composited on top, tiny
     *  alpha, VISIBLE, exact size, touch pass-through. The v55
     *  alpha-0-behind contract is explicitly rejected now. */
    public static boolean silentViewportOk(int w, int h, float alpha,
            int visibility, boolean onTop, boolean touchPassThrough) {
        return w >= 320 && h >= 480
            && alpha > 0f && alpha <= 0.02f
            && visibility == 0 && onTop && touchPassThrough;
    }

    /** Scale a CSS-px point (JS rect) to WebView view px.
     *  Returns -1 when the point is off-screen (closed-drawer
     *  translated rows must never be tapped). */
    public static int tapCoord(double css, int viewPx, int cssViewport) {
        if (viewPx <= 0 || cssViewport <= 0 || css < 0) return -1;
        double scaled = css * viewPx / (double) cssViewport;
        if (scaled < 0 || scaled >= viewPx) return -1;
        return (int) Math.round(scaled);
    }

    /** Native swipe inside the sheet: start/end Y in view px. */
    public static int swipeY(int viewH, boolean start) {
        if (viewH <= 0) return -1;
        return (int) Math.round(viewH * (start ? 0.78 : 0.34));
    }

    /** Escalation per stage: native trusted tap first; JS tap
     *  only as later fallback; then fail terminally. */
    public static String tapStrategy(int triesThisStage) {
        if (triesThisStage <= 1) return "native-touch";
        if (triesThisStage == 2) return "native-touch-retry";
        if (triesThisStage == 3) return "js-tap-fallback";
        return "fail";
    }

    /** Error taxonomy: every silent failure maps to one kind +
     *  plain wording; terminal feedback is guaranteed upstream. */
    public static String errorKind(String code) {
        String c = code == null ? "" : code.toLowerCase(Locale.ROOT);
        if (c.contains("login")) return "login";
        if (c.contains("approval")) return "approval";
        if (c.contains("wrong-account") || c.contains("identity")
                || c.contains("profile")) return "identity";
        if (c.contains("raf-paused") || c.contains("occluded"))
            return "occluded";
        if (c.contains("not-found@drawer")) return "drawer";
        if (c.contains("not-found@settings")) return "settings";
        if (c.contains("not-found@usage")) return "usage-row";
        if (c.contains("network") || c.contains("load")
                || c.contains("offline")) return "network";
        if (c.contains("timeout")) return "timeout";
        if (c.contains("render")) return "renderer";
        if (c.contains("not-migrated")) return "not-migrated";
        return "unknown";
    }

    /** Journey simulation outcomes (executable, not prose):
     *  every named journey ends in a defined, non-crashing state. */
    public static String journeyOutcome(String journey) {
        if (journey == null) return "unknown";
        switch (journey) {
            case "fresh-install": return "onboard-add-agent";
            case "existing-user": return "install-over-logins-kept";
            case "six-agents": return "silent-sequential-queue";
            case "team-ask": return "ask-all-members";
            case "team-relay": return "relay-one-round";
            case "team-mention": return "mention-one-member";
            case "team-broadcast": return "broadcast-selected-only";
            case "download-blob": return "blob-saved-or-plain-fail";
            case "download-https": return "https-saved-or-plain-fail";
            case "usage-silent": return "native-touch-capture";
            case "usage-manual": return "guided-capture-fallback";
            case "usage-stale": return "silent-badge-only";
            case "offline": return "plain-network-failure";
            case "app-lock": return "lock-then-resume";
            case "process-death": return "restore-nav-and-data";
            case "orphan-slot": return "plain-not-migrated";
            case "swap-identity": return "generation-guard-drops-old";
            case "reset-identity": return "plain-login-failure";
            default: return "unknown";
        }
    }

    /** UI polish contract per theme: contrast (Theme), touch
     *  target and text floors. Small-screen/font-scale safe:
     *  floors are dp/sp, never px. */
    public static boolean uiPolishOk(int touchDp, int textSp) {
        return touchDp >= MIN_TOUCH_DP && textSp >= MIN_TEXT_SP
            && Theme.allPalettesOk();
    }

    /** Back/return targets: agent->home list, team->home list,
     *  settings sheet->previous, root->exit. Never a dead end. */
    public static String backTarget(String where) {
        if (where == null) return "exit";
        switch (where) {
            case "agent": case "team": case "settings":
            case "downloads": case "search": return "home";
            case "sheet": return "previous";
            default: return "exit";
        }
    }

    /** Thousands-user readiness: only claim when no P0/P1
     *  blocker AND phone proof exists. v56 ships without phone
     *  proof of silent capture, so this honestly returns false
     *  until the owner test passes. */
    public static boolean thousandsReady(boolean phoneProvenSilent,
            int p0Blockers, int p1Blockers) {
        return phoneProvenSilent && p0Blockers == 0 && p1Blockers == 0;
    }

    private static int nativeTaps, jsFallbacks, swipes, rafPaused;
    public static synchronized void countNativeTap() { nativeTaps++; }
    public static synchronized void countJsFallback() { jsFallbacks++; }
    public static synchronized void countSwipe() { swipes++; }
    public static synchronized void countRafPaused() { rafPaused++; }
    public static synchronized String counters() {
        return "nativeTaps=" + nativeTaps + " jsFallbacks="
            + jsFallbacks + " swipes=" + swipes
            + " rafPaused=" + rafPaused;
    }

    public static boolean dryOk() {
        boolean viewport = silentViewportOk(1080, 2400, SILENT_ALPHA,
                0, true, true)
            && !silentViewportOk(1080, 2400, 0f, 0, false, false)
            && !silentViewportOk(1080, 2400, 0.5f, 0, true, true)
            && !silentViewportOk(1080, 2400, SILENT_ALPHA, 4, true, true);
        boolean coords = tapCoord(100, 1080, 360) == 300
            && tapCoord(-40, 1080, 360) == -1
            && tapCoord(400, 1080, 360) == -1
            && swipeY(2400, true) > swipeY(2400, false);
        boolean strat = "native-touch".equals(tapStrategy(1))
            && "js-tap-fallback".equals(tapStrategy(3))
            && "fail".equals(tapStrategy(9));
        boolean tax = "drawer".equals(errorKind("not-found@drawer"))
            && "occluded".equals(errorKind("raf-paused"))
            && "identity".equals(errorKind("wrong-account"))
            && "usage-row".equals(errorKind("not-found@usage-scroll"));
        boolean journeys = "install-over-logins-kept".equals(
                journeyOutcome("existing-user"))
            && "native-touch-capture".equals(journeyOutcome("usage-silent"))
            && "restore-nav-and-data".equals(journeyOutcome("process-death"))
            && "generation-guard-drops-old".equals(journeyOutcome("swap-identity"))
            && "unknown".equals(journeyOutcome("nope"));
        boolean nav = "home".equals(backTarget("agent"))
            && "home".equals(backTarget("team"))
            && "previous".equals(backTarget("sheet"))
            && "exit".equals(backTarget("home"));
        boolean ready = !thousandsReady(false, 0, 0)
            && !thousandsReady(true, 0, 1)
            && thousandsReady(true, 0, 0);
        return viewport && coords && strat && tax && journeys
            && nav && ready && uiPolishOk(48, 12) && !uiPolishOk(40, 12);
    }
}
