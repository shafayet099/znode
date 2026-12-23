package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Warm profile-WebView cache (main process only). v49 introduced
 * it; v50 keep-warm fixes the phone evidence (parked=2 hits=0
 * misses=3 preloads=0, fast -> loads -> fast):
 *
 * - Trim severity (V50): UI-hidden/background/moderate pressure
 *   no longer drops non-visible warm pages; only running-
 *   critical, background-moderate/complete, or low-memory does.
 *   (v49 compared level>=RUNNING_LOW, but UI_HIDDEN=20 and
 *   BACKGROUND=40 are larger, so leaving the screen trimmed.)
 * - Metrics count every switch outcome (hit/warming/miss),
 *   preloads + preload content proofs, renderer deaths and
 *   trim keep/drop, so diagnostics stop lying (in-activity hits
 *   were invisible in v49).
 * - Parked / non-visible pages get a guard client bound to
 *   THEIR slot: renderer death evicts + destroys that entry
 *   (never recreates the visible page, never leaves a dead
 *   entry to adopt), external navigation is blocked.
 * - A still-loading (warming) page is adoptable instead of
 *   destroyed: switching to it shows its poster/placeholder
 *   while content proof finishes.
 * - Posters: a downscaled snapshot per slot survives eviction
 *   so a miss/warming switch feels instant; cleared on
 *   reset/close/swap (evict), never on trim.
 * - rewarm(): on Main foreground, sequentially re-preload
 *   migrated agents that are not parked (process death / trim
 *   recovery) without touching the visible UI. One at a time,
 *   cap-bounded, generation-guarded, parked immediately as
 *   warming so opening the agent adopts the loading page.
 *
 * Reuse is only ever same slot + same account generation
 * (swap/reset bumps generation -> stale entry destroyed).
 * Parked WebViews keep their creating Activity context until
 * evicted/acquired — bounded by the cap, clients/bridge are
 * rebound to the adopting activity on acquire.
 */
public final class WarmAgentCache {
    private WarmAgentCache() { }

    public static final class Entry {
        public final int slot;
        public final WebView web;
        public final long generation;
        public boolean contentSeen;
        public boolean preloaded;
        public boolean dead;
        public long lastUsedAt;
        public int identityAttempts;
        public long lastIdentityAttemptAt;

        public Entry(int slot, WebView web, long generation,
                boolean contentSeen) {
            this.slot = slot;
            this.web = web;
            this.generation = generation;
            this.contentSeen = contentSeen;
            this.lastUsedAt = System.currentTimeMillis();
        }
    }

    private static final LinkedHashMap<Integer, Entry> PARKED =
        new LinkedHashMap<>(8, 0.75f, true);
    private static final Map<Integer, Bitmap> POSTERS =
        new HashMap<>();
    private static int cap = 3;
    private static long hits = 0, misses = 0, parks = 0,
        evictions = 0, preloads = 0, preloadContent = 0,
        switchHits = 0, switchWarming = 0, switchMisses = 0,
        rendererGone = 0, trimKept = 0, trimDropped = 0,
        rewarms = 0;

    public static synchronized int cap(Context ctx) {
        try {
            ActivityManager am = (ActivityManager)
                ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi =
                    new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                cap = V49.warmCap(mi.totalMem / (1024L * 1024L),
                    am.isLowRamDevice());
            }
        } catch (Throwable ignored) { }
        return cap;
    }

    public static synchronized void notePreload() { preloads++; }
    public static synchronized void notePreloadContent() {
        preloadContent++;
    }
    public static synchronized void noteSwitch(String outcome) {
        if (V50.SWITCH_HIT.equals(outcome)) switchHits++;
        else if (V50.SWITCH_WARMING.equals(outcome)) switchWarming++;
        else switchMisses++;
    }
    public static synchronized void noteRendererGone(int slot) {
        rendererGone++;
        Diagnostics.log("warm-cache renderer-gone slot" + slot
            + " total=" + rendererGone);
    }

    // ---------- posters (snapshot placeholder) ----------
    /** Snapshot the visible page (downscaled, bounded) so the
     *  next switch to this slot can show it while warming. */
    public static synchronized void capturePoster(int slot,
            WebView web) {
        if (web == null) return;
        try {
            int w = web.getWidth(), h = web.getHeight();
            if (w <= 0 || h <= 0) return;
            float scale = Math.min(0.5f, 540f / w);
            int bw = Math.max(1, Math.round(w * scale));
            int bh = Math.max(1, Math.round(h * scale));
            Bitmap bmp = Bitmap.createBitmap(bw, bh,
                Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.scale(scale, scale);
            web.draw(canvas);
            Bitmap old = POSTERS.put(slot, bmp);
            if (old != null && old != bmp && !old.isRecycled())
                old.recycle();
        } catch (Throwable ignored) { }
    }

    public static synchronized Bitmap poster(int slot) {
        Bitmap b = POSTERS.get(slot);
        return b != null && !b.isRecycled() ? b : null;
    }

    public static synchronized void clearPoster(int slot) {
        Bitmap b = POSTERS.remove(slot);
        if (b != null && !b.isRecycled()) b.recycle();
    }

    // ---------- guard client for non-visible pages ----------
    /** Client for a parked / switched-away page, bound to its
     *  own slot. Renderer death evicts exactly this entry;
     *  onGone (in-activity entries) removes it from the owner's
     *  map. External navigation from a hidden page is blocked. */
    public static WebViewClient guardClient(final Entry e,
            final Runnable onGone) {
        return new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(
                    WebView v, WebResourceRequest req) {
                String url = req.getUrl() == null ? ""
                    : req.getUrl().toString();
                return EngineProfiles.navDecision(url,
                    req.isForMainFrame())
                    != EngineProfiles.Nav.ALLOW;
            }
            @Override public boolean onRenderProcessGone(
                    WebView v, RenderProcessGoneDetail d) {
                e.dead = true;
                e.contentSeen = false;
                noteRendererGone(e.slot);
                synchronized (WarmAgentCache.class) {
                    if (PARKED.get(e.slot) == e)
                        PARKED.remove(e.slot);
                }
                if (onGone != null) {
                    try { onGone.run(); } catch (Throwable ignored) { }
                }
                destroy(e);
                return true;
            }
        };
    }

    /** Park a detached WebView for instant reopen. Evicts LRU
     *  beyond cap (never the just-parked slot). */
    public static synchronized void park(Context ctx, Entry e) {
        parkInternal(ctx, e, true);
    }

    /** Park a still-loading rewarm page, keeping its client so
     *  content proof still lands; opening the agent adopts it. */
    static synchronized void parkWarming(Context ctx, Entry e) {
        parkInternal(ctx, e, false);
    }

    private static void parkInternal(Context ctx, Entry e,
            boolean installGuard) {
        if (e == null || e.web == null || e.dead) return;
        detach(e.web);
        if (installGuard) {
            try { e.web.onPause(); } catch (Throwable ignored) { }
            try { e.web.setWebChromeClient(null); }
            catch (Throwable ignored) { }
            try { e.web.setDownloadListener(null); }
            catch (Throwable ignored) { }
            try { e.web.setWebViewClient(guardClient(e, null)); }
            catch (Throwable ignored) { }
        }
        Entry old = PARKED.remove(e.slot);
        if (old != null && old.web != e.web) destroy(old);
        e.lastUsedAt = System.currentTimeMillis();
        PARKED.put(e.slot, e);
        parks++;
        trimLocked(cap(ctx), e.slot);
        Diagnostics.log("warm-cache park slot" + e.slot
            + " size=" + PARKED.size() + " cap=" + cap
            + " content=" + e.contentSeen);
    }

    /** Take a parked WebView out for adoption, or null. Same
     *  slot + generation only; a warming (unproven) page is
     *  adopted and proven by the caller, a stale/dead entry is
     *  destroyed, never shown. */
    public static synchronized Entry acquire(int slot,
            long generation) {
        Entry e = PARKED.remove(slot);
        if (e == null) { misses++; return null; }
        if (e.dead || e.slot != slot || e.generation != generation) {
            Diagnostics.log("warm-cache stale slot" + slot
                + " genMatch=" + (e.generation == generation)
                + " dead=" + e.dead + " destroyed");
            destroy(e);
            misses++;
            return null;
        }
        if (e.contentSeen) hits++;
        e.lastUsedAt = System.currentTimeMillis();
        Diagnostics.log("warm-cache acquire slot" + slot
            + " content=" + e.contentSeen
            + " size=" + PARKED.size());
        return e;
    }

    /** Content-proven parked page exists (instant hit). */
    public static synchronized boolean has(int slot,
            long generation) {
        Entry e = PARKED.get(slot);
        return e != null && !e.dead && V49.warmReusable(e.slot,
            e.generation, e.contentSeen, slot, generation);
    }

    /** Adoptable parked page exists (hit or still warming). */
    public static synchronized boolean hasWarm(int slot,
            long generation) {
        Entry e = PARKED.get(slot);
        return e != null && !e.dead && e.slot == slot
            && e.generation == generation;
    }

    /** Destroy one parked entry + poster (reset/close/swap). */
    public static synchronized void evict(int slot) {
        Entry e = PARKED.remove(slot);
        if (e != null) { destroy(e); evictions++; }
        clearPoster(slot);
    }

    /** Memory pressure by level: keep warm pages unless severe
     *  (V50.trimDropsWarm). Returns true when it dropped. */
    public static synchronized boolean trimForLevel(int level,
            boolean lowMemory, int keepSlot) {
        if (!V50.trimDropsWarm(level, lowMemory)) {
            trimKept++;
            Diagnostics.log("warm-cache trim level=" + level
                + " kept parked=" + PARKED.size());
            return false;
        }
        trimDropped++;
        trimLocked(keepSlot > 0 ? 1 : 0, keepSlot);
        Diagnostics.log("warm-cache trim level=" + level
            + " dropped parked=" + PARKED.size());
        return true;
    }

    /** Severe trim: keep only the protected slot parked. */
    public static synchronized void trim(int keepSlot) {
        trimLocked(keepSlot > 0 ? 1 : 0, keepSlot);
    }

    private static void trimLocked(int keep, int protectedSlot) {
        List<Integer> order = new ArrayList<>(PARKED.keySet());
        for (int slot : V49.warmEvictions(order, Math.max(keep, 0),
                protectedSlot)) {
            Entry e = PARKED.remove(slot);
            if (e != null) {
                destroy(e);
                evictions++;
                Diagnostics.log("warm-cache evict slot" + slot
                    + " size=" + PARKED.size());
            }
        }
        // keep==0 (trim with no protected): evictions() keeps >=1,
        // so clear the rest explicitly. Posters survive trim.
        if (keep == 0) {
            for (Map.Entry<Integer, Entry> en
                    : new ArrayList<>(PARKED.entrySet())) {
                if (en.getKey() == protectedSlot) continue;
                PARKED.remove(en.getKey());
                destroy(en.getValue());
                evictions++;
            }
        }
    }

    public static synchronized String stats() {
        return "parked=" + PARKED.size() + " cap=" + cap
            + " hits=" + hits + " misses=" + misses
            + " switchHit=" + switchHits
            + " switchWarming=" + switchWarming
            + " switchMiss=" + switchMisses
            + " parks=" + parks + " evictions=" + evictions
            + " preloads=" + preloads
            + " preloadContent=" + preloadContent
            + " rewarms=" + rewarms
            + " rendererGone=" + rendererGone
            + " trimKept=" + trimKept
            + " trimDropped=" + trimDropped
            + " posters=" + POSTERS.size()
            + " slots=" + new ArrayList<>(PARKED.keySet());
    }

    public static synchronized int size() { return PARKED.size(); }

    static void detach(WebView web) {
        try {
            ViewGroup p = (ViewGroup) web.getParent();
            if (p != null) p.removeView(web);
        } catch (Throwable ignored) { }
    }

    static void destroy(Entry e) {
        if (e == null || e.web == null) return;
        detach(e.web);
        try { e.web.stopLoading(); } catch (Throwable ignored) { }
        try { e.web.setWebChromeClient(null); }
        catch (Throwable ignored) { }
        try { e.web.setWebViewClient(null); }
        catch (Throwable ignored) { }
        try { e.web.removeAllViews(); } catch (Throwable ignored) { }
        try { e.web.destroy(); } catch (Throwable ignored) { }
    }

    // ---------- Main-foreground rewarm ----------
    private static final Handler UI =
        new Handler(Looper.getMainLooper());
    private static int rewarmInFlight = 0;
    private static final List<Integer> REWARM_QUEUE =
        new ArrayList<>();

    /** Re-preload migrated agents that are not parked, one at a
     *  time, cap-bounded, without hijacking the visible UI.
     *  Called on Main resume (also covers process death: the
     *  cache is static, so a fresh process starts empty). */
    public static void rewarm(final Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed())
            return;
        SlotStore store = new SlotStore(act);
        synchronized (WarmAgentCache.class) {
            for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                if (!store.isNamedAgent(s)) continue;
                if (!EngineProfiles.canRunHeadlessSlot(act, s))
                    continue;
                long gen = EngineProfiles.generation(act, s);
                Entry parked = PARKED.get(s);
                if (parked != null && (parked.dead
                        || parked.generation != gen)) {
                    PARKED.remove(s);
                    destroy(parked);
                    parked = null;
                }
                if (parked != null) continue;
                if (s == rewarmInFlight
                        || REWARM_QUEUE.contains(s)) continue;
                REWARM_QUEUE.add(s);
            }
        }
        pumpRewarm(act);
    }

    private static void pumpRewarm(final Activity act) {
        final int slot;
        synchronized (WarmAgentCache.class) {
            if (rewarmInFlight > 0) return;
            if (PARKED.size() >= cap(act)) {
                REWARM_QUEUE.clear();
                return;
            }
            if (REWARM_QUEUE.isEmpty()) return;
            slot = REWARM_QUEUE.remove(0);
            rewarmInFlight = slot;
        }
        if (act.isFinishing() || act.isDestroyed()) {
            synchronized (WarmAgentCache.class) {
                rewarmInFlight = 0;
                REWARM_QUEUE.clear();
            }
            return;
        }
        try {
            final WebView pw = new WebView(act);
            String err = EngineProfiles.applyProfile(pw, act, slot);
            if (err != null) {
                try { pw.destroy(); } catch (Throwable ignored) { }
                Diagnostics.log("warm-rewarm slot" + slot
                    + " code=profile-gate");
                finishRewarm(act, slot);
                return;
            }
            WebSettings st = pw.getSettings();
            st.setJavaScriptEnabled(true);
            st.setDomStorageEnabled(true);
            st.setAllowFileAccess(false);
            st.setAllowContentAccess(false);
            st.setMixedContentMode(
                WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            st.setUseWideViewPort(true);
            st.setLoadWithOverviewMode(true);
            final Entry e = new Entry(slot, pw,
                EngineProfiles.generation(act, slot), false);
            e.preloaded = true;
            final boolean[] settled = {false};
            pw.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(
                        WebView v, WebResourceRequest req) {
                    String url = req.getUrl() == null ? ""
                        : req.getUrl().toString();
                    return EngineProfiles.navDecision(url,
                        req.isForMainFrame())
                        != EngineProfiles.Nav.ALLOW;
                }
                @Override public void onPageFinished(WebView v,
                        String url) {
                    v.evaluateJavascript(
                        "(function(){try{var t=document.body?"
                        + "document.body.innerText.trim():'';"
                        + "return JSON.stringify({composer:"
                        + "!!document.querySelector('textarea'),"
                        + "textLen:t.length});}"
                        + "catch(e){return '{}';}})()",
                        val -> {
                            boolean composer = val != null
                                && val.contains("composer")
                                && val.contains("true");
                            int textLen = 0;
                            try {
                                java.util.regex.Matcher m =
                                    java.util.regex.Pattern.compile(
                                        "textLen[^0-9]*([0-9]+)")
                                        .matcher(val == null ? "" : val);
                                if (m.find()) textLen =
                                    Integer.parseInt(m.group(1));
                            } catch (Throwable ignored) { }
                            if ((composer || textLen >= 20)
                                    && !e.contentSeen) {
                                e.contentSeen = true;
                                notePreloadContent();
                                Diagnostics.log("warm-rewarm slot"
                                    + slot + " content=true");
                            }
                            if (!settled[0]) {
                                settled[0] = true;
                                finishRewarm(act, slot);
                            }
                        });
                }
                @Override public boolean onRenderProcessGone(
                        WebView v, RenderProcessGoneDetail d) {
                    e.dead = true;
                    e.contentSeen = false;
                    noteRendererGone(slot);
                    synchronized (WarmAgentCache.class) {
                        if (PARKED.get(slot) == e)
                            PARKED.remove(slot);
                    }
                    destroy(e);
                    if (!settled[0]) {
                        settled[0] = true;
                        finishRewarm(act, slot);
                    }
                    return true;
                }
            });
            int w = act.getResources().getDisplayMetrics().widthPixels;
            int h = act.getResources().getDisplayMetrics().heightPixels;
            if (w <= 0) w = 1080;
            if (h <= 0) h = 1920;
            pw.measure(android.view.View.MeasureSpec.makeMeasureSpec(
                    w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(
                    h, android.view.View.MeasureSpec.EXACTLY));
            pw.layout(0, 0, w, h);
            synchronized (WarmAgentCache.class) { rewarms++; }
            notePreload();
            // Park immediately as warming: opening this agent now
            // adopts the loading page instead of starting over.
            // v52: bridge native object must exist before load
            // or the adopted document can never call native.
            BaseSlotActivity.preRegisterBridge(pw, slot);
            parkWarming(act, e);
            String saved = EngineProfiles.agentUrl(act, slot);
            boolean restoreOn = new SlotStore(act)
                .restoreLastSession();
            pw.loadUrl(V47.restoreTarget(saved, restoreOn));
            Diagnostics.log("warm-rewarm slot" + slot + " start");
            UI.postDelayed(() -> {
                if (!settled[0]) {
                    settled[0] = true;
                    Diagnostics.log("warm-rewarm slot" + slot
                        + " timeout content=" + e.contentSeen);
                    finishRewarm(act, slot);
                }
            }, 30000);
        } catch (Throwable t) {
            Diagnostics.log("warm-rewarm slot" + slot
                + " failed: " + t);
            finishRewarm(act, slot);
        }
    }

    private static void finishRewarm(Activity act, int slot) {
        synchronized (WarmAgentCache.class) {
            if (rewarmInFlight == slot) rewarmInFlight = 0;
        }
        // Sequential: next candidate only after this one settled.
        UI.postDelayed(() -> pumpRewarm(act), V50.PRELOAD_DELAY_MS);
    }
}
