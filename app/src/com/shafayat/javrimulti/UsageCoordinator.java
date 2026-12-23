package com.shafayat.javrimulti;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v53 headless usage coordinator (main process).
 *
 * Refreshes weekly usage for MIGRATED agents in the background —
 * no slot screen opens, visible agent/drawer never hijacked.
 * Deterministic state machine (v49, phone-log root):
 *   load home (real viewport layout) -> scrape -> drawer
 *   (bottom-nav More) -> settings-sheet (exact Settings row,
 *   sheet opens over chat) -> usage-scroll (scroll INSIDE the
 *   sheet until Weekly limit is visible) -> parse sheet only.
 * Never billing/upgrade/manage/approve. Aborts on login wall,
 * approval wall, identity mismatch, profile readback mismatch,
 * or account-generation change (swap/reset). Team rounds
 * outrank refresh: starting a round cancels it (lease).
 *
 * Triggers: stale (>60m) on Main foreground for ALL migrated
 * agents sequentially, coalesced delay after a team round,
 * manual refresh. One WebView at a time, queue coalesced per
 * slot. Unmigrated agents are never refreshed here; the UI
 * labels the legacy fallback plainly.
 *
 * v50: failure backoff (30m) must not block the first stale
 * trigger of a new foreground session — phone evidence was a
 * 10h-old ring beside a 16m one. Each refreshStale call from
 * Main onResume is a new foreground epoch; the first stale
 * queue per slot per epoch bypasses backoff, repeats inside
 * the epoch still respect it. Every decision is logged with
 * age/backoff so the next phone log proves the trigger.
 */
public final class UsageCoordinator {
    private UsageCoordinator() { }

    public interface Listener {
        void onUsageChanged(int slot);
    }

    /** v53 terminal callback: manual refresh ALWAYS ends here
     *  exactly once — success percent or plain failure code.
     *  The v52 bug was a start toast with no terminal event. */
    public interface ResultCallback {
        void onUsageResult(int slot, boolean ok, int percent,
                           String reset, String code);
    }

    private static final class Request {
        final Activity act; final int slot; final boolean manual;
        final List<ResultCallback> callbacks = new ArrayList<>();
        Request(Activity act, int slot, boolean manual,
                ResultCallback cb) {
            this.act = act; this.slot = slot; this.manual = manual;
            if (cb != null) callbacks.add(cb);
        }
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final ArrayDeque<Request> QUEUE = new ArrayDeque<>();
    private static final Set<Integer> UPDATING = new HashSet<>();
    private static final Set<Integer> FAILED = new HashSet<>();
    private static Listener listener;
    private static Job current;
    private static long foregroundEpoch = 0;
    private static long lastRefreshStaleAt = 0;
    private static final java.util.Map<Integer, Long>
        STALE_QUEUED_EPOCH = new java.util.HashMap<>();
    private static Runnable delayedRoundRefresh;
    private static final List<Integer> ROUND_SLOTS = new ArrayList<>();

    private static Object listenerOwner;
    public static void setListener(Listener l) {
        listener = l; listenerOwner = null;
    }
    /** v53 owner token: a recreated Main's listener must not be
     *  cleared by the old instance's onDestroy. */
    public static void setListener(Object owner, Listener l) {
        listenerOwner = owner; listener = l;
    }
    public static void clearListener(Object owner) {
        if (listenerOwner == owner) {
            listener = null; listenerOwner = null;
        }
    }
    public static boolean isUpdating(int slot) {
        synchronized (UPDATING) { return UPDATING.contains(slot); }
    }
    public static boolean lastFailed(int slot) {
        synchronized (FAILED) { return FAILED.contains(slot); }
    }

    /** Main foreground: queue EVERY migrated agent whose usage
     *  is stale (>60m), sequentially. First stale trigger of
     *  this foreground epoch bypasses failure backoff (v50). */
    public static void refreshStale(Activity act) {
        if (act == null) return;
        long now = System.currentTimeMillis();
        // v51: epoch (backoff bypass) only on a real foreground
        // session gap, not every pause/resume/dialog return.
        if (now - lastRefreshStaleAt > 5L * 60 * 1000)
            foregroundEpoch++;
        lastRefreshStaleAt = now;
        long epoch = foregroundEpoch;
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (!EngineProfiles.canRunHeadlessSlot(act, slot))
                continue;
            UsageStore.Entry e = UsageStore.get(act, slot);
            boolean stale = V47.usageStale(e.percent, e.updated, now);
            if (!stale) continue;
            boolean first;
            synchronized (STALE_QUEUED_EPOCH) {
                Long queued = STALE_QUEUED_EPOCH.get(slot);
                first = queued == null || queued != epoch;
            }
            boolean trigger = V50.usageStaleTrigger(e.percent,
                e.updated, e.lastAttempt, now, first);
            long ageMin = e.updated <= 0 ? -1
                : (now - e.updated) / 60000L;
            if (trigger) Diagnostics.log("usage stale slot" + slot
                + " ageMin=" + ageMin
                + " backoff=" + V47.usageBackoff(e.lastAttempt,
                    now, false)
                + " firstForeground=" + first
                + " trigger=" + trigger);
            if (trigger) {
                synchronized (STALE_QUEUED_EPOCH) {
                    STALE_QUEUED_EPOCH.put(slot, epoch);
                }
                request(act, slot, false, null);
            }
        }
    }

    /** After a team round: coalesced delayed refresh of members. */
    public static void afterTeamRound(Activity act, List<Integer> slots) {
        if (act == null || slots == null) return;
        synchronized (ROUND_SLOTS) {
            for (int s : slots)
                if (!ROUND_SLOTS.contains(s)) ROUND_SLOTS.add(s);
        }
        if (delayedRoundRefresh != null)
            UI.removeCallbacks(delayedRoundRefresh);
        final Activity a = act;
        delayedRoundRefresh = () -> {
            List<Integer> copy;
            synchronized (ROUND_SLOTS) {
                copy = new ArrayList<>(ROUND_SLOTS);
                ROUND_SLOTS.clear();
            }
            for (int s : copy)
                if (EngineProfiles.canRunHeadlessSlot(a, s))
                    request(a, s, false, null);
        };
        UI.postDelayed(delayedRoundRefresh, 8000);
    }

    /** Manual refresh without opening the slot (migrated only). */
    public static boolean refreshNow(Activity act, int slot) {
        return refreshNow(act, slot, null);
    }

    /** v53: manual refresh with guaranteed terminal callback.
     *  Duplicate taps join the running/queued job's callback
     *  list instead of vanishing (V53.queueAction). */
    public static boolean refreshNow(Activity act, int slot,
            ResultCallback cb) {
        if (act == null || !EngineProfiles.canRunHeadlessSlot(act, slot)) {
            if (cb != null) UI.post(() -> cb.onUsageResult(slot,
                false, -1, "", "not-migrated"));
            return false;
        }
        request(act, slot, true, cb);
        return true;
    }

    public static String counters() {
        synchronized (QUEUE) {
            return "queued=" + QUEUE.size()
                + " running=" + (current != null ? current.slot : 0)
                + " updating=" + UPDATING.size()
                + " failed=" + FAILED.size();
        }
    }

    /** Team round lease: cancel current + queued refresh.
     *  v53: queued manual callbacks get a terminal event,
     *  never a silent drop. */
    public static void cancelForTeam() {
        List<Request> dropped = new ArrayList<>();
        synchronized (QUEUE) {
            dropped.addAll(QUEUE);
            QUEUE.clear();
        }
        for (Request r : dropped)
            deliver(r, false, -1, "", "team-round");
        Job j = current;
        if (j != null) j.cancel("team-round");
    }

    private static void deliver(Request r, boolean ok, int percent,
            String reset, String code) {
        if (r == null) return;
        for (ResultCallback cb : r.callbacks) {
            try {
                UI.post(() -> cb.onUsageResult(r.slot, ok, percent,
                    reset == null ? "" : reset, code));
            } catch (Throwable ignored) { }
        }
        r.callbacks.clear();
    }

    private static void request(Activity act, int slot,
            boolean manual, ResultCallback cb) {
        synchronized (QUEUE) {
            if (current != null && current.slot == slot) {
                // Join terminal list; upgrade to manual deadline.
                if (cb != null) current.request.callbacks.add(cb);
                if (manual) current.requestManual = true;
                Diagnostics.log("usage coord slot" + slot
                    + " queue=" + V53.queueAction(true, false, manual));
                return;
            }
            for (Request q : QUEUE) {
                if (q.slot == slot) {
                    if (cb != null) q.callbacks.add(cb);
                    Diagnostics.log("usage coord slot" + slot
                        + " queue=" + V53.queueAction(false, true,
                            manual));
                    return;
                }
            }
            QUEUE.add(new Request(act, slot, manual, cb));
        }
        pump(act);
    }

    private static void pump(Activity act) {
        if (current != null) return;
        Request req;
        synchronized (QUEUE) { req = QUEUE.pollFirst(); }
        if (req == null) return;
        Activity a = req.act != null ? req.act : act;
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            // v53: terminal event, not a silent queue drop.
            Diagnostics.log("usage coord slot" + req.slot
                + " failed code=activity-gone");
            if (act != null || a != null)
                UsageStore.recordAttempt(
                    act != null ? act : a, req.slot, "activity-gone");
            deliver(req, false, -1, "", "activity-gone");
            pump(act);
            return;
        }
        Job j = new Job(a, req);
        current = j;
        j.begin();
    }

    private static void jobDone(Job j, boolean ok, int percent,
            String reset, String code) {
        synchronized (UPDATING) { UPDATING.remove(j.slot); }
        synchronized (FAILED) {
            if (ok) FAILED.remove(j.slot); else FAILED.add(j.slot);
        }
        if (current == j) current = null;
        Listener l = listener;
        if (l != null) {
            try { l.onUsageChanged(j.slot); } catch (Throwable ignored) { }
        }
        deliver(j.request, ok, percent, reset, code);
        pump(j.act);
    }

    private static final class Job {
        final Activity act;
        final Request request;
        final int slot;
        boolean requestManual;
        final long generation;
        WebView web;
        boolean done = false;
        boolean loaded = false;
        String stage = V53.ACT_OPEN_DRAWER;
        int stageTries = 0;
        int scrollTries = 0;
        long startedAt;

        Job(Activity act, Request request) {
            this.act = act;
            this.request = request;
            this.slot = request.slot;
            this.requestManual = request.manual;
            this.generation = EngineProfiles.generation(act, slot);
        }

        void begin() {
            synchronized (UPDATING) { UPDATING.add(slot); }
            startedAt = System.currentTimeMillis();
            try {
                String[] err = new String[1];
                web = WebViewFactory.headlessProfile(act, slot, err);
                if (web == null) {
                    finish(false, "profile: " + err[0]);
                    return;
                }
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(
                            WebView v, WebResourceRequest req) {
                        String u = req.getUrl() == null ? ""
                            : req.getUrl().toString();
                        return !(EngineProfiles.isMuseHttps(u)
                            || "about:blank".equals(u));
                    }
                    @Override public void onPageFinished(
                            WebView v, String url) {
                        if (done || loaded) return;
                        loaded = true;
                        UI.postDelayed(Job.this::step, 2500);
                    }
                    @Override public void onReceivedSslError(WebView v,
                            android.webkit.SslErrorHandler h,
                            android.net.http.SslError e) { h.cancel(); }
                    @Override public boolean onRenderProcessGone(
                            WebView v,
                            android.webkit.RenderProcessGoneDetail d) {
                        // Renderer death must not kill the app or
                        // wedge the queue: fail this job, pump next.
                        Diagnostics.log("usage coord slot" + slot
                            + " code=render-process-gone");
                        finish(false, "render-process-gone");
                        return true;
                    }
                });
                web.loadUrl("https://muse.ai/");
                UI.postDelayed(() -> {
                    if (!done && !loaded) finish(false, "load-timeout");
                }, 30000);
                UI.postDelayed(() -> {
                    if (!done) finish(false, "deadline");
                }, V53.MANUAL_DEADLINE_MS);
            } catch (Throwable t) {
                finish(false, "start-failed");
            }
        }

        void cancel(String why) {
            if (done) return;
            Diagnostics.log("usage coord slot" + slot
                + " cancelled code=" + why);
            finish(false, why, true, -1, "");
        }

        boolean generationOk() {
            return EngineProfiles.generation(act, slot) == generation;
        }

        void step() {
            if (done || web == null) return;
            if (!generationOk()) { finish(false, "generation"); return; }
            if (V53.deadlineExceeded(startedAt,
                    System.currentTimeMillis(), requestManual)) {
                finish(false, "deadline");
                return;
            }
            // Identity + wall check first, every stage.
            web.evaluateJavascript(
                "(function(){try{"
                + "var t=document.body?document.body.innerText:'';"
                + "var composer=!!document.querySelector('textarea');"
                + "var login=/log in|sign in/.test(t)&&!composer;"
                + "var approval=/approve|allow access|permission request/i.test(t)"
                + "&&/agent|muse/i.test(t)&&!composer;"
                + "return JSON.stringify({login:login,approval:approval,"
                + "composer:composer});"
                + "}catch(e){return '{}';}})()",
                v -> {
                    if (done) return;
                    JSONObject o = parse(v);
                    if (o.optBoolean("login")) {
                        finish(false, "login-wall");
                        return;
                    }
                    if (o.optBoolean("approval")) {
                        finish(false, "approval-wall");
                        return;
                    }
                    scrapeOrClick();
                });
        }

        void scrapeOrClick() {
            if (done || web == null) return;
            web.evaluateJavascript(UsageNav.USAGE_JS, v -> {
                if (done) return;
                JSONObject o = parse(v);
                int percent = o.optInt("percent", -1);
                String identity = o.optString("identity", "");
                boolean sheet = o.optBoolean("sheet", false);
                boolean inSheet = o.optBoolean("inSheet", false);
                boolean drawer = o.optBoolean("drawer", false);
                boolean weekly = o.optBoolean("weeklyVisible", false);
                boolean weeklyCtx = o.optBoolean("weeklyContext", false);
                if (V53.scrapeAccepted(percent, inSheet, weeklyCtx,
                        false)) {
                    stage = V49.STAGE_PARSE;
                    record(percent, identity, o);
                    return;
                }
                String action = V53.usageAction(false, sheet, drawer,
                    weekly, scrollTries, stageTries);
                Diagnostics.log("usage coord slot" + slot
                    + " stage=" + stage + " action=" + action
                    + " sheet=" + sheet + " drawer=" + drawer
                    + " weekly=" + weekly
                    + " reject=" + o.optString("reject", "")
                    + " inv " + o.optString("inventory", ""));
                if (V53.ACT_GIVE_UP.equals(action)) {
                    finish(false, sheet ? "not-found@usage-scroll"
                        : drawer ? "not-found@settings-sheet"
                        : "not-found@drawer");
                    return;
                }
                String clickStage = V53.ACT_OPEN_DRAWER.equals(action)
                    ? "more" : V53.ACT_CLICK_SETTINGS.equals(action)
                    ? "settings" : V53.ACT_EXPAND_WEEKLY.equals(action)
                    ? "expand" : "usage";
                stage = action;
                web.evaluateJavascript(UsageNav.clickJs(clickStage),
                        cv -> {
                    if (done) return;
                    JSONObject c = parse(cv);
                    String abort = c.optString("abort", "");
                    if ("login".equals(abort)) {
                        finish(false, "login-wall");
                        return;
                    }
                    stageTries++;
                    boolean clicked = c.optBoolean("clicked");
                    String clickedStage = c.optString("stage", "");
                    if (clickedStage.startsWith("scroll")
                            || "usage-scroll".equals(clickedStage))
                        scrollTries++;
                    Diagnostics.log("usage coord slot" + slot
                        + " clicked=" + clicked
                        + " clickedStage=" + clickedStage
                        + " inv " + c.optString("inventory", ""));
                    // Observed state decides next step; bounded
                    // retries while drawer/sheet animates.
                    UI.postDelayed(this::step, clicked ? 1400 : 1200);
                });
            });
        }

        void record(int percent, String identity, JSONObject o) {
            if (!generationOk()) { finish(false, "generation"); return; }
            if (!EngineProfiles.profileReadbackOk(web, act, slot)) {
                finish(false, "profile-readback");
                return;
            }
            String expected = EngineProfiles.detectedName(act, slot);

            if (identity != null && !identity.isEmpty()
                    && expected != null && !expected.isEmpty()
                    && !identity.equalsIgnoreCase(expected)) {
                Diagnostics.log("usage coord slot" + slot
                    + " code=identity-mismatch");
                finish(false, "identity-mismatch");
                return;
            }
            UsageStore.record(act, slot, percent,
                o.optString("reset", ""), "profile-headless");
            Diagnostics.log("usage coord slot" + slot + " percent="
                + percent + " source=profile-headless");
            finish(true, "ok", percent,
                o.optString("reset", ""));
        }

        void finish(boolean ok, String why) {
            finish(ok, why, false, -1, "");
        }
        void finish(boolean ok, String why, int percent, String reset) {
            finish(ok, why, false, percent, reset);
        }

        void finish(boolean ok, String why, boolean cancelled,
                int percent, String reset) {
            if (done) return;
            done = true;
            if (!ok && !cancelled)
                UsageStore.recordAttempt(act, slot, why);
            if (!ok)
                Diagnostics.log("usage coord slot" + slot
                    + " failed code=" + why);
            WebView w = web;
            web = null;
            WebViewFactory.destroyQuietly(w);
            jobDone(this, ok, percent, reset, why);
        }

        JSONObject parse(String v) {
            try {
                if (v == null || "null".equals(v)) return new JSONObject();
                String s = v;
                if (s.startsWith("\""))
                    s = new JSONObject("{\"x\":" + s + "}").optString("x");
                return new JSONObject(s);
            } catch (Throwable t) { return new JSONObject(); }
        }
    }
}
