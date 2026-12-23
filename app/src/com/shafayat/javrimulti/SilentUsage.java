package com.shafayat.javrimulti;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v55 SILENT weekly-usage capture (owner correction: the user
 * must see nothing and keep working — no visible agent opening,
 * no overlay, no drawer hijack on screen).
 *
 * Root: manual capture worked because the visible page renders
 * drawer -> Settings sheet -> Weekly limit with a real window,
 * viewport, layout, visibility and animation. The old headless
 * WebView was never attached to a window, so Muse's drawer/
 * sheet behaved differently (furi stuck 9% 11h,
 * not-found@usage-scroll). Fix: a SEPARATE profile WebView
 * attached to the foreground activity's decor view BEHIND the
 * app content, alpha 0, View.VISIBLE (never INVISIBLE/GONE —
 * those report document.hidden and can pause rendering),
 * exact display-pixel layout, clickable/focusable false,
 * accessibility hidden, no requestFocus (input focus stays
 * with the user). It loads Muse home in the slot's own
 * profile (legacy slots: the slot process's own storage),
 * taps menu -> Settings -> scrolls the sheet -> captures
 * Weekly limit -> closes sheet/drawer -> parks the page for
 * reuse. The visible page, its scroll, drawer and draft are
 * never touched. If the user navigates Main <-> agent mid-
 * check, the hidden container reattaches behind the new
 * foreground activity and continues.
 *
 * Manual Refresh: small checking toast, then result toast or
 * failure dialog (Retry silent / Open agent & capture
 * manually / Later). Manual capture is fallback only, offered
 * after repeated silent failures. Stale/after-team checks are
 * fully silent: badge/ring updates, no toast, no screen change.
 * Never billing/upgrade/manage/subscription/plan/approve.
 * Logs: stage + counts + labelHash only.
 */
public final class SilentUsage {
    private SilentUsage() { }

    public interface Listener { void onUsageChanged(int slot); }
    public interface ResultCallback {
        void onUsageResult(int slot, boolean ok, int percent,
                           String reset, String code, int failStreak);
    }

    private static final Handler UI =
        new Handler(Looper.getMainLooper());
    private static final ArrayDeque<Request> QUEUE =
        new ArrayDeque<>();
    private static final Set<Integer> UPDATING = new HashSet<>();
    private static final Set<Integer> FAILED = new HashSet<>();
    private static Job current;
    private static Listener listener;
    private static Object listenerOwner;
    private static WeakReference<Activity> foreground;
    private static long foregroundEpoch = 0;
    private static long lastRefreshStaleAt = 0;
    private static final java.util.Map<Integer, Long>
        STALE_QUEUED_EPOCH = new java.util.HashMap<>();
    private static Runnable delayedRoundRefresh;
    private static final List<Integer> ROUND_SLOTS =
        new ArrayList<>();

    // Parked silent page (one only, low-RAM friendly): drawer
    // closed, ready to reattach behind the next foreground
    // activity. Application-context WebView: no activity leak.
    private static WebView parkedWeb;
    private static int parkedSlot = 0;
    private static boolean parkedProfile = false;
    private static long parkedGeneration = 0L;

    /** v56: composited ON TOP at alpha 0.01 (v55 alpha-0 behind
     *  opaque content could be occluded -> rAF/animation paused).
     *  User touches pass through to the real UI below; synthetic
     *  touches dispatch directly to the WebView. */
    static final class PassThrough extends FrameLayout {
        PassThrough(Context c) { super(c); }
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            return false;
        }
        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            return false;
        }
    }

    private static final class Request {
        final WeakReference<Activity> actRef;
        final int slot;
        final boolean manual;
        final boolean profileMode;
        final String name;
        final boolean manualName;
        final List<ResultCallback> callbacks = new ArrayList<>();
        Request(Activity act, int slot, boolean manual,
                boolean profileMode, String name,
                boolean manualName, ResultCallback cb) {
            this.actRef = new WeakReference<>(act);
            this.slot = slot; this.manual = manual;
            this.profileMode = profileMode;
            this.name = name == null ? "" : name;
            this.manualName = manualName;
            if (cb != null) callbacks.add(cb);
        }
        Activity act() {
            Activity a = actRef.get();
            if (a != null && !a.isFinishing() && !a.isDestroyed())
                return a;
            Activity f = foreground == null ? null
                : foreground.get();
            return (f != null && !f.isFinishing()
                && !f.isDestroyed()) ? f : a;
        }
    }

    // ---------- foreground tracking / reattach ----------
    public static void setForeground(Activity act) {
        if (act == null) return;
        foreground = new WeakReference<>(act);
        Job j = current;
        if (j != null) j.reattach(act);
    }
    public static void clearForeground(Activity act) {
        Activity f = foreground == null ? null : foreground.get();
        if (f == act) foreground = null;
    }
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
    public static String counters() {
        synchronized (QUEUE) {
            return "queued=" + QUEUE.size()
                + " running=" + (current != null
                    ? current.request.slot : 0)
                + " updating=" + UPDATING.size()
                + " failed=" + FAILED.size()
                + " parked=" + (parkedWeb != null
                    ? parkedSlot : 0)
                + " " + V55.counters();
        }
    }
    /** Low RAM: drop the parked silent page (never a running
     *  job's page, never the visible agent page). */
    public static void trim() {
        if (current == null && parkedWeb != null) {
            WebView w = parkedWeb;
            parkedWeb = null; parkedSlot = 0;
            WebViewFactory.destroyQuietly(w);
            Diagnostics.log("usage silent parked trimmed");
        }
    }

    // ---------- fail streak (manual fallback threshold) ----------
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("znode_silent_usage",
            Context.MODE_PRIVATE);
    }
    public static int failStreak(Context ctx, int slot) {
        try { return prefs(ctx).getInt("streak" + slot, 0); }
        catch (Throwable t) { return 0; }
    }
    private static int noteResult(Context ctx, int slot,
            boolean ok) {
        try {
            int streak = ok ? 0 : failStreak(ctx, slot) + 1;
            prefs(ctx).edit().putInt("streak" + slot, streak)
                .apply();
            return streak;
        } catch (Throwable t) { return ok ? 0 : 1; }
    }

    // ---------- triggers ----------
    /** Manual silent refresh. Terminal callback always. */
    public static void refreshManual(Activity act, int slot,
            boolean profileMode, String name, boolean manualName,
            ResultCallback cb) {
        if (act == null) {
            if (cb != null) UI.post(() -> cb.onUsageResult(slot,
                false, -1, "", "activity-gone", 0));
            return;
        }
        if (profileMode
                && !EngineProfiles.canRunHeadlessSlot(act, slot)) {
            // Unmigrated: silent profile page cannot see the
            // legacy login. Plain terminal failure; caller
            // offers manual capture fallback.
            if (cb != null) UI.post(() -> cb.onUsageResult(slot,
                false, -1, "", "not-migrated",
                failStreak(act, slot)));
            return;
        }
        if (V55.usageIdentityBlocked(
                EngineProfiles.migrated(act, slot),
                EngineProfiles.mismatchOverridden(act, slot),
                manualName, name,
                EngineProfiles.detectedName(act, slot))) {
            Diagnostics.log("usage silent slot" + slot
                + " stage=blocked code=wrong-account");
            if (cb != null) UI.post(() -> cb.onUsageResult(slot,
                false, -1, "", "wrong-account",
                failStreak(act, slot)));
            return;
        }
        request(new Request(act, slot, true, profileMode, name,
            manualName, cb));
    }

    /** Stale (>60m) silent refresh for migrated agents,
     *  sequential, no toast, no screen change. First trigger
     *  of a foreground epoch bypasses failure backoff (v50). */
    public static void refreshStale(Activity act) {
        if (act == null) return;
        long now = System.currentTimeMillis();
        if (now - lastRefreshStaleAt > 5L * 60 * 1000)
            foregroundEpoch++;
        lastRefreshStaleAt = now;
        long epoch = foregroundEpoch;
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (!EngineProfiles.canRunHeadlessSlot(act, slot))
                continue;
            UsageStore.Entry e = UsageStore.get(act, slot);
            if (!V47.usageStale(e.percent, e.updated, now))
                continue;
            boolean first;
            synchronized (STALE_QUEUED_EPOCH) {
                Long q = STALE_QUEUED_EPOCH.get(slot);
                first = q == null || q != epoch;
            }
            boolean trigger = V50.usageStaleTrigger(e.percent,
                e.updated, e.lastAttempt, now, first);
            if (trigger) {
                Diagnostics.log("usage silent stale slot" + slot
                    + " ageMin=" + (e.updated <= 0 ? -1
                        : (now - e.updated) / 60000L)
                    + " firstForeground=" + first);
                synchronized (STALE_QUEUED_EPOCH) {
                    STALE_QUEUED_EPOCH.put(slot, epoch);
                }
                SlotStore store = new SlotStore(act);
                request(new Request(act, slot, false, true,
                    store.name(slot), store.nameIsManual(slot),
                    null));
            }
        }
    }

    /** After a team round: coalesced silent refresh. */
    public static void afterTeamRound(Activity act,
            List<Integer> slots) {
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
            SlotStore store = new SlotStore(a);
            for (int s : copy)
                if (EngineProfiles.canRunHeadlessSlot(a, s))
                    request(new Request(a, s, false, true,
                        store.name(s), store.nameIsManual(s),
                        null));
        };
        UI.postDelayed(delayedRoundRefresh, 8000);
    }

    /** Team round lease: queued silent checks get a terminal
     *  event; a running silent page is separate from the team
     *  page, so it may finish (bounded 55s) without touching
     *  the round. Stale checks simply re-queue later. */
    public static void cancelQueuedForTeam() {
        List<Request> dropped = new ArrayList<>();
        synchronized (QUEUE) {
            java.util.Iterator<Request> it = QUEUE.iterator();
            while (it.hasNext()) {
                Request r = it.next();
                if (!r.manual) { dropped.add(r); it.remove(); }
            }
        }
        for (Request r : dropped)
            deliver(r, false, -1, "", "team-round", 0);
    }

    private static void request(Request req) {
        synchronized (QUEUE) {
            if (current != null
                    && current.request.slot == req.slot) {
                current.request.callbacks.addAll(req.callbacks);
                if (req.manual) current.requestManual = true;
                Diagnostics.log("usage silent slot" + req.slot
                    + " queue=join-terminal");
                return;
            }
            for (Request q : QUEUE) {
                if (q.slot == req.slot) {
                    q.callbacks.addAll(req.callbacks);
                    Diagnostics.log("usage silent slot" + req.slot
                        + " queue=join-terminal");
                    return;
                }
            }
            QUEUE.add(req);
        }
        pump();
    }

    private static void pump() {
        if (current != null) return;
        Request req;
        synchronized (QUEUE) { req = QUEUE.pollFirst(); }
        if (req == null) return;
        Activity act = req.act();
        if (act == null || act.isFinishing()
                || act.isDestroyed()) {
            deliver(req, false, -1, "", "activity-gone", 0);
            pump();
            return;
        }
        Job j = new Job(req);
        current = j;
        j.begin(act);
    }

    private static void deliver(Request r, boolean ok,
            int percent, String reset, String code, int streak) {
        if (r == null) return;
        for (ResultCallback cb : r.callbacks) {
            try {
                UI.post(() -> cb.onUsageResult(r.slot, ok, percent,
                    reset == null ? "" : reset, code, streak));
            } catch (Throwable ignored) { }
        }
        r.callbacks.clear();
    }

    private static void jobDone(Job j, boolean ok, int percent,
            String reset, String code, int streak) {
        synchronized (UPDATING) {
            UPDATING.remove(j.request.slot);
        }
        synchronized (FAILED) {
            if (ok) FAILED.remove(j.request.slot);
            else FAILED.add(j.request.slot);
        }
        if (current == j) current = null;
        Listener l = listener;
        if (l != null) {
            try { l.onUsageChanged(j.request.slot); }
            catch (Throwable ignored) { }
        }
        deliver(j.request, ok, percent, reset, code, streak);
        pump();
    }

    // ---------- one silent job ----------
    private static final class Job {
        final Request request;
        boolean requestManual;
        final long generation;
        WebView web;
        FrameLayout container;
        Activity attachedTo;
        View prevFocus;
        int lastRaf = -1;
        boolean done = false;
        boolean closing = false;
        boolean loaded = false;
        boolean reusedParked = false;
        long startedAt;
        int waitTries = 0, drawerTries = 0, settingsTries = 0;
        int scrollTries = 0, expandTries = 0, stageTries = 0;
        int closeTries = 0;
        boolean settingsNotFound = false;
        // v57 ladder: attempts per click stage + scroll proof.
        final java.util.Map<String, Integer> stageAttempts =
            new java.util.HashMap<>();
        int lastScrollTop = -1, lastScrollHeight = 0;
        int lastClientHeight = 0;
        boolean scrollProofPending = false;
        String outcome = "", failCode = "", reset = "";
        int percent = -1;
        final Runnable stepRunnable = () -> step();
        final Runnable closeRunnable = () -> closeStep();

        Job(Request request) {
            this.request = request;
            this.requestManual = request.manual;
            Activity act = request.act();
            this.generation = (request.profileMode && act != null)
                ? EngineProfiles.generation(act, request.slot)
                : 0L;
        }

        void begin(Activity act) {
            synchronized (UPDATING) {
                UPDATING.add(request.slot);
            }
            startedAt = System.currentTimeMillis();
            V55.countAutoStart();
            try {
                web = takeParked(act);
                if (web == null) {
                    web = createHidden(act);
                    if (web == null) {
                        finish(false, "profile");
                        return;
                    }
                } else reusedParked = true;
                installClient();
                if (!attach(act)) {
                    finish(false, "attach-failed");
                    return;
                }
                Diagnostics.log("usage silent slot" + request.slot
                    + " stage=start manual=" + requestManual
                    + " reusedParked=" + reusedParked
                    + " viewport=" + web.getWidth() + "x"
                    + web.getHeight()
                    + " alpha=" + web.getAlpha()
                    + " visibility=" + web.getVisibility());
                String url = web.getUrl();
                if (url == null
                        || !EngineProfiles.isMuseHttps(url)) {
                    loaded = false;
                    String target = null;
                    try {
                        target = new SlotStore(act)
                            .lastSessionUrl(request.slot);
                    } catch (Throwable ignored) { }
                    Diagnostics.log("usage silent slot" + request.slot
                        + " stage=load target="
                        + (target != null ? "thread" : "home"));
                    web.loadUrl(target != null ? target
                        : "https://muse.ai/");
                    UI.postDelayed(() -> {
                        if (!done && !loaded)
                            finish(false, "load-timeout");
                    }, 30000);
                } else loaded = true;
                UI.postDelayed(stepRunnable, reusedParked
                    ? 700 : 1600);
                UI.postDelayed(() -> {
                    if (!done) beginClose("failed", -1, "",
                        "timeout");
                }, V55.AUTO_TIMEOUT_MS);
            } catch (Throwable t) {
                finish(false, "start-failed");
            }
        }

        private WebView takeParked(Activity act) {
            if (parkedWeb == null) return null;
            boolean match = parkedSlot == request.slot
                && parkedProfile == request.profileMode
                && (!request.profileMode
                    || parkedGeneration == generation);
            WebView w = parkedWeb;
            parkedWeb = null; parkedSlot = 0;
            if (!match) {
                WebViewFactory.destroyQuietly(w);
                return null;
            }
            return w;
        }

        private WebView createHidden(Activity act) {
            Context app = act.getApplicationContext();
            WebView w = new WebView(app);
            if (request.profileMode) {
                String err = EngineProfiles.applyProfile(w, act,
                    request.slot);
                if (err != null) {
                    WebViewFactory.destroyQuietly(w);
                    return null;
                }
            }
            WebSettings s = w.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setMixedContentMode(
                WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            return w;
        }

        private void installClient() {
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(
                        WebView v, WebResourceRequest req) {
                    String u = req.getUrl() == null ? ""
                        : req.getUrl().toString();
                    return !(EngineProfiles.isMuseHttps(u)
                        || "about:blank".equals(u));
                }
                @Override public void onPageFinished(WebView v,
                        String url) {
                    if (done) return;
                    loaded = true;
                    MuseWebEngine.attach(v);
                    try {
                        v.evaluateJavascript(
                            UsageNav.OBSERVER_JS, null);
                    } catch (Throwable ignored) { }
                }
                @Override public void onReceivedSslError(WebView v,
                        android.webkit.SslErrorHandler h,
                        android.net.http.SslError e) { h.cancel(); }
                @Override public boolean onRenderProcessGone(
                        WebView v,
                        android.webkit.RenderProcessGoneDetail d) {
                    Diagnostics.log("usage silent slot"
                        + request.slot
                        + " code=render-process-gone");
                    WebView dead = web;
                    web = null;
                    detachContainer();
                    WebViewFactory.destroyQuietly(dead);
                    finish(false, "render-process-gone");
                    return true;
                }
            });
        }

        /** Attach BEHIND app content: alpha 0, VISIBLE, exact
         *  display size, no focus/click/accessibility. The
         *  user sees and touches only the real UI above it. */
        boolean attach(Activity act) {
            try {
                if (act == null || act.getWindow() == null)
                    return false;
                View decor = act.getWindow().getDecorView();
                if (!(decor instanceof ViewGroup)) return false;
                View focused = act.getCurrentFocus();
                detachContainer();
                int vw = act.getResources().getDisplayMetrics()
                    .widthPixels;
                int vh = act.getResources().getDisplayMetrics()
                    .heightPixels;
                if (vw <= 0) vw = 1080;
                if (vh <= 0) vh = 1920;
                container = new PassThrough(act);
                container.setAlpha(V56.SILENT_ALPHA);
                container.setVisibility(View.VISIBLE);
                container.setClickable(false);
                container.setFocusable(false);
                container.setFocusableInTouchMode(false);
                container.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                web.setAlpha(V56.SILENT_ALPHA);
                web.setVisibility(View.VISIBLE);
                web.setClickable(false);
                web.setFocusable(true);
                web.setFocusableInTouchMode(true);
                web.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                ViewGroup parent = (ViewGroup) web.getParent();
                if (parent != null) parent.removeView(web);
                container.addView(web, new FrameLayout.LayoutParams(
                    vw, vh));
                ((ViewGroup) decor).addView(container,
                    new FrameLayout.LayoutParams(vw, vh));
                container.measure(
                    View.MeasureSpec.makeMeasureSpec(vw,
                        View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(vh,
                        View.MeasureSpec.EXACTLY));
                container.layout(0, 0, vw, vh);
                web.measure(
                    View.MeasureSpec.makeMeasureSpec(vw,
                        View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(vh,
                        View.MeasureSpec.EXACTLY));
                web.layout(0, 0, vw, vh);
                attachedTo = act;
                try { web.onResume(); } catch (Throwable ignored) { }
                try { web.resumeTimers(); }
                catch (Throwable ignored) { }
                prevFocus = focused;
                boolean typing = focused instanceof
                    android.widget.EditText;
                if (!typing) {
                    try { web.requestFocus(); }
                    catch (Throwable ignored) { }
                } else if (focused != null
                        && act.getCurrentFocus() != focused) {
                    try { focused.requestFocus(); }
                    catch (Throwable ignored) { }
                }
                return true;
            } catch (Throwable t) {
                Diagnostics.log("usage silent slot" + request.slot
                    + " stage=attach code=failed");
                return false;
            }
        }

        void reattach(Activity act) {
            if (done || web == null || act == attachedTo) return;
            if (attach(act)) {
                Diagnostics.log("usage silent slot" + request.slot
                    + " stage=reattach");
                if (!closing) scheduleStep(500);
                else {
                    UI.removeCallbacks(closeRunnable);
                    UI.postDelayed(closeRunnable, 500);
                }
            }
        }

        private void detachContainer() {
            if (container != null) {
                try {
                    ViewGroup p = (ViewGroup) container.getParent();
                    if (p != null) p.removeView(container);
                } catch (Throwable ignored) { }
                try { container.removeAllViews(); }
                catch (Throwable ignored) { }
                container = null;
            }
            attachedTo = null;
        }

        private boolean guardOk() {
            if (done || web == null) return false;
            Activity act = request.act();
            if (request.profileMode && act != null
                    && EngineProfiles.generation(act, request.slot)
                        != generation) {
                beginClose("failed", -1, "", "identity");
                return false;
            }
            return true;
        }

        private void scheduleStep(long delayMs) {
            UI.removeCallbacks(stepRunnable);
            UI.postDelayed(stepRunnable, delayMs);
        }

        void step() {
            if (!guardOk() || closing) return;
            if (System.currentTimeMillis() - startedAt
                    >= V55.AUTO_TIMEOUT_MS) {
                beginClose("failed", -1, "", "timeout");
                return;
            }
            String url = web.getUrl();
            if (url == null
                    || !EngineProfiles.isMuseHttps(url)) {
                waitTries++;
                Diagnostics.log("usage silent slot" + request.slot
                    + " stage=wait-page tries=" + waitTries);
                if (waitTries > V55.MAX_WAIT_PAGE_TRIES)
                    beginClose("failed", -1, "", "network-load");
                else scheduleStep(V55.AUTO_STEP_MS);
                return;
            }
            final WebView captured = web;
            try {
                web.evaluateJavascript(UsageNav.PROBE_JS, pv -> {
                    if (!guardOk() || closing || web != captured)
                        return;
                    JSONObject probe = parse(pv);
                    boolean ready = probe.optBoolean("ready",
                        false);
                    Diagnostics.log("usage silent slot"
                        + request.slot + " stage=probe ready="
                        + ready + " vis="
                        + probe.optString("visState", "?")
                        + " focus=" + probe.optBoolean("hasFocus",
                            false)
                        + " vw=" + probe.optInt("vw", 0)
                        + "x" + probe.optInt("vh", 0)
                        + " raf=" + probe.optInt("raf", 0)
                        + " mut=" + probe.optInt("mut", 0));
                    int raf = probe.optInt("raf", 0);
                    if (lastRaf >= 0 && raf == lastRaf && ready) {
                        V56.countRafPaused();
                        Diagnostics.log("usage silent slot"
                            + request.slot
                            + " stage=raf-paused code=occluded");
                    }
                    lastRaf = raf;
                    if (probe.optBoolean("login", false)) {
                        beginClose("failed", -1, "", "login-wall");
                        return;
                    }
                    if (probe.optBoolean("approval", false)) {
                        beginClose("failed", -1, "",
                            "approval-wall");
                        return;
                    }
                    scrapeStep(ready);
                });
            } catch (Throwable e) {
                scheduleStep(V55.AUTO_STEP_MS);
            }
        }

        private void scrapeStep(boolean ready) {
            if (!guardOk() || closing) return;
            final WebView captured = web;
            try {
                web.evaluateJavascript(UsageNav.VISIBLE_JS,
                        value -> {
                    if (!guardOk() || closing || web != captured)
                        return;
                    JSONObject o = parse(value);
                    int pct = o.optInt("percent", -1);
                    String rst = o.optString("reset", "").trim();
                    String source = o.optString("source", "");
                    boolean sheet = o.optBoolean("sheet", false);
                    boolean inSheet = o.optBoolean("inSheet",
                        false);
                    boolean drawer = o.optBoolean("drawer",
                        false);
                    boolean weekly = o.optBoolean(
                        "weeklyVisible", false);
                    boolean weeklyCtx = o.optBoolean(
                        "weeklyContext", false);
                    boolean found = V54.visibleAccepted(pct,
                        inSheet, weeklyCtx, false);
                    // v57 interaction observer on silent page.
                    MuseWebEngine.poll(web, request.act(),
                        request.slot, generation, request.name,
                        web.getUrl(), "silent");
                    String action = V55.autoAction(ready, found,
                        sheet, drawer, weekly, waitTries,
                        drawerTries, settingsTries, scrollTries,
                        expandTries, stageTries,
                        settingsNotFound, false, startedAt,
                        System.currentTimeMillis());
                    // v57 drawer proof: never tap Settings blind.
                    if (V55.ACT_CLICK_SETTINGS.equals(action)
                            && !MuseWebEngine.mayTapSettings(
                                drawer, sheet)) {
                        Diagnostics.log("usage silent slot"
                            + request.slot
                            + " stage=drawer-proof code=drawer"
                            + " drawer=" + drawer
                            + " sheet=" + sheet);
                        action = V55.ACT_OPEN_DRAWER;
                    }
                    // v57 scroll proof from inventory scroll=a/bxc.
                    try {
                        String inv = o.optString("inventory", "");
                        java.util.regex.Matcher sm =
                            java.util.regex.Pattern.compile(
                                "scroll=(\\d+)/(\\d+)x(\\d+)")
                                .matcher(inv);
                        if (sm.find()) {
                            int top = Integer.parseInt(sm.group(1));
                            int sh = Integer.parseInt(sm.group(2));
                            int ch = Integer.parseInt(sm.group(3));
                            if (scrollProofPending
                                    && lastScrollTop >= 0) {
                                boolean moved =
                                    MuseWebEngine.scrollMoved(
                                        lastScrollTop, top, sh, ch);
                                Diagnostics.log("usage silent slot"
                                    + request.slot
                                    + " stage=scroll-proof moved="
                                    + moved + " top=" + top);
                                scrollProofPending = false;
                            }
                            lastScrollTop = top;
                            lastScrollHeight = sh;
                            lastClientHeight = ch;
                        }
                    } catch (Throwable ignored) { }
                    Diagnostics.log("usage silent slot"
                        + request.slot + " stage=" + action
                        + " sheet=" + sheet + " drawer=" + drawer
                        + " weekly=" + weekly
                        + " reject=" + o.optString("reject", "")
                        + " inv " + o.optString("inventory", ""));
                    if (V55.ACT_CAPTURE.equals(action)) {
                        Activity act = request.act();
                        if (act == null) {
                            beginClose("failed", -1, "",
                                "activity-gone");
                            return;
                        }
                        if (request.profileMode
                                && !EngineProfiles
                                    .profileReadbackOk(web, act,
                                        request.slot)) {
                            beginClose("failed", -1, "",
                                "profile-readback");
                            return;
                        }
                        if (V55.usageIdentityBlocked(
                                EngineProfiles.migrated(act,
                                    request.slot),
                                EngineProfiles
                                    .mismatchOverridden(act,
                                        request.slot),
                                request.manualName, request.name,
                                EngineProfiles.detectedName(act,
                                    request.slot))) {
                            beginClose("failed", -1, "",
                                "wrong-account");
                            return;
                        }
                        UsageStore.record(act, request.slot, pct,
                            rst, "silent-" + source);
                        Diagnostics.log("usage silent slot"
                            + request.slot
                            + " stage=capture percent=" + pct
                            + " source=silent-" + source
                            + " inv "
                            + o.optString("inventory", ""));
                        beginClose("success", pct, rst, "ok");
                        return;
                    }
                    if (V55.ACT_FAIL.equals(action)) {
                        String code = System.currentTimeMillis()
                                - startedAt >= V55.AUTO_TIMEOUT_MS
                            ? "timeout"
                            : sheet ? "not-found@usage-scroll"
                            : drawer ? "not-found@settings-sheet"
                            : ready ? "not-found@drawer"
                            : "network-load";
                        beginClose("failed", -1, "", code);
                        return;
                    }
                    if (V55.ACT_WAIT_PAGE.equals(action)) {
                        waitTries++;
                        scheduleStep(V55.AUTO_STEP_MS);
                        return;
                    }
                    clickStep(action);
                });
            } catch (Throwable e) {
                scheduleStep(V55.AUTO_STEP_MS);
            }
        }

        private void clickStep(String action) {
            if (!guardOk() || closing) return;
            String clickStage;
            if (V55.ACT_OPEN_DRAWER.equals(action)) {
                clickStage = "more"; drawerTries++;
            } else if (V55.ACT_CLICK_SETTINGS.equals(action)) {
                clickStage = "settings"; settingsTries++;
            } else if (V55.ACT_SCROLL_DRAWER.equals(action)) {
                clickStage = "drawer-scroll"; settingsTries++;
            } else if (V55.ACT_EXPAND_WEEKLY.equals(action)) {
                clickStage = "expand"; expandTries++;
            } else {
                clickStage = "usage"; scrollTries++;
            }
            stageTries++;
            final WebView captured = web;
            final int tries = stageAttempts.merge(clickStage, 1,
                Integer::sum);
            final String ladder = MuseWebEngine.usageLadder(tries);
            try {
                web.evaluateJavascript(UsageNav.locateJs(clickStage),
                        cv -> {
                    if (!guardOk() || closing || web != captured)
                        return;
                    JSONObject c = parse(cv);
                    boolean clicked = c.optBoolean("clicked", false);
                    JSONObject tap = c.optJSONObject("tap");
                    if ("settings".equals(clickStage))
                        settingsNotFound = !clicked;
                    Diagnostics.log("usage silent slot"
                        + request.slot + " stage=click action="
                        + action + " clicked=" + clicked
                        + " clickedStage=" + c.optString("stage", "")
                        + " tap=" + (tap != null)
                        + " ladder=" + ladder
                        + " attempt=" + tries
                        + " strategy=" + V56.tapStrategy(tries)
                        + " inv " + c.optString("inventory", ""));
                    if ("login".equals(c.optString("abort", ""))) {
                        beginClose("failed", -1, "", "login-wall");
                        return;
                    }
                    if ("swipe-relocate".equals(ladder)) {
                        nativeSwipe();
                        scrollProofPending = true;
                        V55.countAutoClick();
                        V56.countSwipe();
                        scheduleStep(V55.AUTO_CLICK_SETTLE_MS);
                        return;
                    }
                    if ("js-tap".equals(ladder)) {
                        V56.countJsFallback();
                        try {
                            web.evaluateJavascript(
                                UsageNav.clickJs(clickStage), null);
                        } catch (Throwable ignored) { }
                        scheduleStep(V55.AUTO_CLICK_SETTLE_MS);
                        return;
                    }
                    if (tap != null && clicked) {
                        int x = V56.tapCoord(tap.optDouble("x", -1),
                            web.getWidth(), tap.optInt("vw", 0));
                        int y = V56.tapCoord(tap.optDouble("y", -1),
                            web.getHeight(), tap.optInt("vh", 0));
                        if ("native-tap-offset".equals(ladder)) {
                            x = MuseWebEngine.offsetCoord(x,
                                web.getWidth());
                            y = MuseWebEngine.offsetCoord(y,
                                web.getHeight());
                        }
                        if (x >= 0 && y >= 0) {
                            nativeTap(x, y);
                            V55.countAutoClick();
                            V56.countNativeTap();
                            scheduleStep(V55.AUTO_CLICK_SETTLE_MS);
                            return;
                        }
                        Diagnostics.log("usage silent slot"
                            + request.slot
                            + " stage=tap-offscreen code=occluded");
                    }
                    if (clicked) {
                        nativeSwipe();
                        scrollProofPending = true;
                        V55.countAutoClick();
                        V56.countSwipe();
                        scheduleStep(V55.AUTO_CLICK_SETTLE_MS);
                        return;
                    }
                    scheduleStep(V55.AUTO_STEP_MS);
                });
            } catch (Throwable e) {
                scheduleStep(V55.AUTO_STEP_MS);
            }
        }

        /** Trusted DOWN/UP directly on the silent WebView. */
        private void nativeTap(int x, int y) {
            if (web == null) return;
            long t = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t, t,
                MotionEvent.ACTION_DOWN, x, y, 0);
            down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            web.dispatchTouchEvent(down);
            down.recycle();
            UI.postDelayed(() -> {
                if (web == null || done) return;
                long t2 = SystemClock.uptimeMillis();
                MotionEvent up = MotionEvent.obtain(t, t2,
                    MotionEvent.ACTION_UP, x, y, 0);
                up.setSource(
                    android.view.InputDevice.SOURCE_TOUCHSCREEN);
                web.dispatchTouchEvent(up);
                up.recycle();
            }, 80);
        }

        private void nativeSwipe() {
            if (web == null) return;
            int x = web.getWidth() / 2;
            int y1 = V56.swipeY(web.getHeight(), true);
            int y2 = V56.swipeY(web.getHeight(), false);
            if (x <= 0 || y1 < 0 || y2 < 0) return;
            long t = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(t, t,
                MotionEvent.ACTION_DOWN, x, y1, 0);
            down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            web.dispatchTouchEvent(down);
            down.recycle();
            for (int i = 1; i <= 4; i++) {
                final int yy = y1 + (y2 - y1) * i / 4;
                UI.postDelayed(() -> {
                    if (web == null || done) return;
                    long tm = SystemClock.uptimeMillis();
                    MotionEvent mv = MotionEvent.obtain(t, tm,
                        MotionEvent.ACTION_MOVE, x, yy, 0);
                    mv.setSource(android.view.InputDevice
                        .SOURCE_TOUCHSCREEN);
                    web.dispatchTouchEvent(mv);
                    mv.recycle();
                }, i * 60L);
            }
            UI.postDelayed(() -> {
                if (web == null || done) return;
                long t2 = SystemClock.uptimeMillis();
                MotionEvent up = MotionEvent.obtain(t, t2,
                    MotionEvent.ACTION_UP, x, y2, 0);
                up.setSource(
                    android.view.InputDevice.SOURCE_TOUCHSCREEN);
                web.dispatchTouchEvent(up);
                up.recycle();
            }, 320);
        }

        private void beginClose(String out, int pct, String rst,
                String code) {
            if (done || closing) return;
            closing = true;
            outcome = out; percent = pct;
            reset = rst == null ? "" : rst;
            failCode = code == null ? "" : code;
            closeTries = 0;
            UI.removeCallbacks(stepRunnable);
            Diagnostics.log("usage silent slot" + request.slot
                + " stage=close outcome=" + outcome
                + " code=" + failCode);
            UI.removeCallbacks(closeRunnable);
            UI.postDelayed(closeRunnable, 300);
        }

        private void closeStep() {
            if (done) return;
            if (web == null) {
                finish("success".equals(outcome), failCode);
                return;
            }
            final WebView captured = web;
            try {
                web.evaluateJavascript(UsageNav.VISIBLE_JS,
                        value -> {
                    if (done || web != captured) return;
                    JSONObject o = parse(value);
                    boolean sheet = o.optBoolean("sheet", false);
                    boolean drawer = o.optBoolean("drawer",
                        false);
                    // Silent page started clean: close whatever
                    // automation opened, restore to plain page.
                    String act = V55.closeAction(sheet, drawer,
                        false, false, closeTries, false);
                    Diagnostics.log("usage silent slot"
                        + request.slot + " stage=close-step action="
                        + act + " sheet=" + sheet
                        + " drawer=" + drawer
                        + " tries=" + closeTries
                        + " inv " + o.optString("inventory",
                            ""));
                    if (!V55.ACT_CLOSE.equals(act)) {
                        finish("success".equals(outcome),
                            failCode);
                        return;
                    }
                    closeTries++;
                    V55.countAutoClose();
                    try {
                        web.evaluateJavascript(UsageNav.closeLocateJs(),
                                cv -> {
                            if (done) return;
                            JSONObject c = parse(cv);
                            Diagnostics.log("usage silent slot"
                                + request.slot
                                + " stage=close-click strategy="
                                + c.optString("strategy", "")
                                + " inv "
                                + c.optString("inventory", ""));
                            JSONObject ctap = c.optJSONObject("tap");
                            if (ctap != null && web != null) {
                                int cx = V56.tapCoord(
                                    ctap.optDouble("x", -1),
                                    web.getWidth(),
                                    ctap.optInt("vw", 0));
                                int cy = V56.tapCoord(
                                    ctap.optDouble("y", -1),
                                    web.getHeight(),
                                    ctap.optInt("vh", 0));
                                if (cx >= 0 && cy >= 0) {
                                    nativeTap(cx, cy);
                                    V56.countNativeTap();
                                }
                            }
                            UI.removeCallbacks(closeRunnable);
                            UI.postDelayed(closeRunnable, 700);
                        });
                    } catch (Throwable e) {
                        UI.postDelayed(closeRunnable, 700);
                    }
                });
            } catch (Throwable e) {
                finish("success".equals(outcome), failCode);
            }
        }

        private void finish(boolean ok, String code) {
            if (done) return;
            done = true;
            UI.removeCallbacks(stepRunnable);
            UI.removeCallbacks(closeRunnable);
            Activity act = request.act();
            int streak = act == null ? (ok ? 0 : 1)
                : noteResult(act, request.slot, ok);
            if (!ok && act != null)
                UsageStore.recordAttempt(act, request.slot, code);
            if (ok) V55.countAutoCaptured();
            else V55.countAutoFailed();
            // Park the clean silent page for reuse; destroy on
            // login/approval/identity/renderer problems.
            boolean parkable = web != null
                && !"login-wall".equals(code)
                && !"approval-wall".equals(code)
                && !"wrong-account".equals(code)
                && !"identity".equals(code)
                && !"profile-readback".equals(code)
                && !"render-process-gone".equals(code);
            detachContainer();
            if (web != null) {
                if (parkable && parkedWeb == null) {
                    try { web.onPause(); }
                    catch (Throwable ignored) { }
                    parkedWeb = web;
                    parkedSlot = request.slot;
                    parkedProfile = request.profileMode;
                    parkedGeneration = generation;
                } else {
                    WebViewFactory.destroyQuietly(web);
                }
                web = null;
            }
            if (prevFocus != null) {
                try { prevFocus.requestFocus(); }
                catch (Throwable ignored) { }
                prevFocus = null;
            }
            Diagnostics.log("usage silent slot" + request.slot
                + " stage=terminal ok=" + ok + " code=" + code
                + " kind=" + V56.errorKind(code)
                + " streak=" + streak + " " + counters()
                + " " + V56.counters());
            jobDone(this, ok, ok ? percent : -1, reset, code,
                streak);
        }

        private JSONObject parse(String v) {
            try {
                if (v == null || "null".equals(v))
                    return new JSONObject();
                String s = v;
                if (s.startsWith("\""))
                    s = new JSONObject("{\"x\":" + s + "}")
                        .optString("x");
                return new JSONObject(s);
            } catch (Throwable t) { return new JSONObject(); }
        }
    }
}
