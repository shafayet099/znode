package com.shafayat.javrimulti;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;


import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** v34 Phase 2 engine core: headless multi-profile team delivery.
 *
 *  Proven in znodelab v1 on OPPO CPH2481 / Android 15 / WebView 159
 *  (2026-12-22): MULTI_PROFILE=true, isolated profiles, never-attached
 *  WebViews with manual 1080x1920 layout, parallel send into a NEW
 *  side chat, both replies read without the screen jumping.
 *
 *  Safety rules kept from the legacy engine:
 *  - deliver only into the dedicated linked team session, or a fresh
 *    side chat created by auto-setup; never the open 1-1/main chat;
 *  - composer must be present and empty before injecting;
 *  - no auto-approve: an approval/login wall fails that member with a
 *    plain reason, the round continues for others;
 *  - unknown sends are never auto-resent;
 *  - WebViews are lazy-woken per member and destroyed when the member
 *    finishes (idle = no alive member WebViews).
 *  Parallel cap 2 for Ask/@Mention/task; Relay is sequential (cap 1)
 *  because each member must see earlier replies. */
public final class HeadlessTeamEngine {
    public interface Callback {
        void onPhase(int slot, String phase);
        /** status: done | failed. url = session URL after send (may
         *  have matured /thread/new -> /thread/<id>), or "". */
        void onResult(int slot, String status, String reply,
                      String reason, String url);
    }

    public static final class Task {
        public final int slot;
        public final String message;
        public final String linkUrl; // "" = auto-setup fresh side chat
        /** v37 identity canary: agent name this slot must be signed
         *  in as ("" = unknown, canary then only logs unknown). */
        public final String expectedName;
        /** Team identity for link repair (clear a main/non-thread
         *  or main-resolving link, auto-setup, save real id). */
        public final String teamId;
        public final String teamName;
        /** v40: charter+message for a repaired fresh session
         *  (saved link resolved to main). "" = reuse message. */
        public final String repairMessage;
        public Task(int slot, String message, String linkUrl) {
            this(slot, message, linkUrl, "", "", "");
        }
        public Task(int slot, String message, String linkUrl,
                    String expectedName) {
            this(slot, message, linkUrl, expectedName, "", "");
        }
        public Task(int slot, String message, String linkUrl,
                    String expectedName, String teamId,
                    String teamName) {
            this(slot, message, linkUrl, expectedName, teamId,
                teamName, "");
        }
        public Task(int slot, String message, String linkUrl,
                    String expectedName, String teamId,
                    String teamName, String repairMessage) {
            this.slot = slot; this.message = message;
            this.linkUrl = linkUrl == null ? "" : linkUrl;
            this.expectedName = expectedName == null ? ""
                : expectedName.trim();
            this.teamId = teamId == null ? "" : teamId;
            this.teamName = teamName == null ? "" : teamName;
            this.repairMessage = repairMessage == null ? ""
                : repairMessage;
        }
    }

    private static final String HOME = "https://muse.ai/";
    private static final long LOAD_TIMEOUT_MS = 60_000;
    private static final long REPLY_TIMEOUT_MS = 5L * 60_000;

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Deque<Task> queue = new ArrayDeque<>();
    private final Map<Integer, Member> active = new HashMap<>();
    private Callback callback;
    private String jobId = "";
    private int cap = 2;
    private boolean cancelled = false;
    // v47 job generation: every start/cancel invalidates callbacks
    // issued to the previous round, so a stale member can never
    // complete (or remove) a member of the new round.
    private long generation = 0;

    public HeadlessTeamEngine(Activity act) { this.act = act; }

    public boolean isRunning() { return !active.isEmpty() || !queue.isEmpty(); }
    public String jobId() { return jobId; }

    public void start(String jobId, List<Task> tasks, boolean relay,
                      Callback cb) {
        // Team round outranks any headless usage refresh.
        SilentUsage.cancelQueuedForTeam();
        UsageCoordinator.cancelForTeam();
        cancelAll("replaced");
        generation++;
        this.jobId = jobId == null ? "" : jobId;
        this.callback = cb;
        this.cancelled = false;
        this.cap = relay ? 1 : 2;
        queue.addAll(tasks);
        Diagnostics.log("engine headless start job=" + shortId()
            + " members=" + tasks.size() + " cap=" + cap);
        pump();
    }

    /** Add one task mid-round (Relay builds each message after the
     *  previous reply, so TeamPage feeds members one at a time). */
    public void enqueue(Task t) {
        if (cancelled) return;
        queue.addLast(t);
        pump();
    }

    public void cancelAll(String why) {
        generation++;
        if (active.isEmpty() && queue.isEmpty()) return;
        cancelled = true;
        queue.clear();
        for (Member m : new ArrayList<>(active.values())) m.destroy();
        active.clear();
        Diagnostics.log("engine headless cancelled " + why);
    }

    private String shortId() {
        return jobId.length() > 8 ? jobId.substring(0, 8) : jobId;
    }

    private void pump() {
        while (!cancelled && active.size() < cap && !queue.isEmpty()) {
            Task t = queue.pollFirst();
            Member m = new Member(t, generation);
            active.put(t.slot, m);
            m.begin();
        }
    }

    private void memberDone(Member m, String status, String reply,
                            String reason, String url) {
        if (!V47.generationLive(m.gen, generation,
                active.get(m.task.slot) == m, m.finished)) {
            Diagnostics.log("engine stale callback ignored slot"
                + m.task.slot + " code=stale-generation");
            return;
        }
        m.finished = true;
        active.remove(m.task.slot, m);
        m.destroy();
        Diagnostics.log("engine headless slot" + m.task.slot + " "
            + status + (reason.isEmpty() ? "" : " " + reason)
            + " replyChars=" + (reply == null ? 0 : reply.length()));
        Callback cb = callback;
        // Pump first so the next member wakes even if UI work is slow.
        pump();
        if (cb != null && !cancelled) {
            cb.onResult(m.task.slot, status,
                reply == null ? "" : reply, reason, url == null ? "" : url);
        }
    }

    private void phase(int slot, String phase) {
        Callback cb = callback;
        if (cb != null && !cancelled) cb.onPhase(slot, phase);
    }
    private void phase(Member m, String phase) {
        if (!V47.generationLive(m.gen, generation,
                active.get(m.task.slot) == m, m.finished)) return;
        phase(m.task.slot, phase);
    }

    // ---------------- One member ----------------

    private final class Member {
        final Task task;
        final long gen;
        WebView web;
        boolean finished = false;
        boolean loaded = false;
        boolean sent = false;
        long tStart = System.currentTimeMillis();
        long tSent = 0;
        String baseline = "";
        ReplyExtractor.Snapshot baseSnap = new ReplyExtractor.Snapshot();
        String lastReject = "";
        int mainPolls = 0;
        String lastText = "";
        // v37: completion = streaming gone + composer back +
        // same clean text stable 3 polls (ReplyExtractor).
        final ReplyExtractor.CompletionTracker completion =
            new ReplyExtractor.CompletionTracker(3);
        String lastState = "";
        int statePolls = 0;
        int step = 0; // 0 check, 1 drawer, 2 new-side-chat, 3 send
        String linkUrl; // mutable: repair clears it to auto-setup
        boolean repairTried = false;
        boolean repairUsed = false; // fresh session via repair
        String sentMessage = ""; // effective text (charter on repair)
        String lastControls = ""; // inventory codes, counts only
        int drawerRetries = 0;

        Member(Task t, long gen) {
            task = t; this.gen = gen; linkUrl = t.linkUrl;
        }

        /** Clear the stored link and restart as auto-setup fresh
         *  side chat. Real thread id is saved by the caller from
         *  the result URL on success. Once only. */
        void repairLink(String code) {
            repairTried = true;
            repairUsed = true;
            Diagnostics.log("engine headless slot" + task.slot
                + " code=" + code);
            if (!task.teamId.isEmpty()) {
                TeamLinkStore.remove(act, task.teamId, task.slot);
            }
            linkUrl = "";
            step = 0;
            drawerRetries = 0;
            sending = false;
            mainPolls = 0;
            lastReject = "";
            lastState = "";
            statePolls = 0;
            baseline = "";
            baseSnap = new ReplyExtractor.Snapshot();
            completion.reset();
            tStart = System.currentTimeMillis();
            phase(this, "setting-up");
            if (web == null) return;
            String url = web.getUrl();
            if (url != null && EngineProfiles.isMuseHttps(url)
                    && !ReplyExtractor.isTeamSessionUrl(url)) {
                // Already on main (the v39 abort): run the proven
                // chats-open -> New side chat flow right here,
                // no reload needed.
                loaded = true;
                ui.postDelayed(this::step, 600);
            } else {
                loaded = false;
                web.loadUrl(HOME);
            }
        }

        /** v40: pre-send main-URL abort -> repair once via
         *  fresh side chat instead of failing the member.
         *  Returns true when repair started. */
        boolean tryRepairMainAbort(String code) {
            String url = web == null ? "" : web.getUrl();
            if (!ReplyExtractor.shouldRepairMainAbort(sent,
                    repairTried, !task.teamId.isEmpty(), url)) {
                return false;
            }
            repairLink(code);
            return true;
        }

        void begin() {
            // v37 validate before load: main/non-thread stored
            // link is invalid -> clear + repair via auto-setup
            // fresh side chat, never load/send/extract main.
            if (ReplyExtractor.linkDecision(linkUrl,
                    !task.teamId.isEmpty())
                    == ReplyExtractor.LinkDecision.REPAIR_AUTO_SETUP) {
                repairTried = true;
                repairUsed = true;
                Diagnostics.log("engine headless slot" + task.slot
                    + " code=link-repair-invalid");
                TeamLinkStore.remove(act, task.teamId, task.slot);
                linkUrl = "";
            }
            phase(this,
                linkUrl.isEmpty() ? "setting-up" : "opening");
            try {
                web = makeWebView(task.slot);
            } catch (ProfileGateException e) {
                // Plain-words profile gate reason, fail closed.
                memberDone(this, "failed", "", e.getMessage(), "");
                return;
            } catch (Throwable e) {
                Diagnostics.log("engine headless slot" + task.slot
                    + " code=engine-start-failed");
                memberDone(this, "failed", "",
                    "could not start the team engine for this agent",
                    "");
                return;
            }
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(
                        WebView v, WebResourceRequest req) {
                    // v37 headless allowlist: muse.ai only, ever.
                    // External/auth/dangerous navigation is blocked
                    // (never handed to a browser from the engine);
                    // the canary then fails this member plainly if
                    // we are not in the team session.
                    String u = req.getUrl() == null ? ""
                        : req.getUrl().toString();
                    if (EngineProfiles.isMuseHttps(u)
                            || "about:blank".equals(u)) return false;
                    if (!req.isForMainFrame()
                            && EngineProfiles.navDecision(u, false)
                                == EngineProfiles.Nav.ALLOW)
                        return false;
                    Diagnostics.log("engine headless slot" + task.slot
                        + " code=nav-blocked");
                    return true;
                }
                @Override public void onPageFinished(WebView v, String url) {
                    if (finished || loaded) return;
                    loaded = true;
                    MuseWebEngine.attach(v);
                    ui.postDelayed(() -> step(), 2500);
                    // v56 opportunistic usage: if this team page
                    // happens to show a usage progressbar/sheet,
                    // capture it (never clicks, never navigates).
                    ui.postDelayed(() -> {
                        if (finished || web != v) return;
                        try {
                            v.evaluateJavascript(UsageNav.VISIBLE_JS,
                                value -> {
                                JSONObject o = parseJson(value);
                                int pct = o.optInt("percent", -1);
                                if (!V54.visibleAccepted(pct,
                                        o.optBoolean("inSheet", false),
                                        o.optBoolean("weeklyContext",
                                            false), false)) return;
                                SlotStore st = new SlotStore(act);
                                if (V55.usageIdentityBlocked(
                                        EngineProfiles.migrated(act,
                                            task.slot),
                                        EngineProfiles
                                            .mismatchOverridden(act,
                                                task.slot),
                                        st.nameIsManual(task.slot),
                                        st.name(task.slot),
                                        EngineProfiles.detectedName(
                                            act, task.slot))) return;
                                UsageStore.record(act, task.slot, pct,
                                    o.optString("reset", ""),
                                    "team-opportunistic");
                                Diagnostics.log("usage team slot"
                                    + task.slot + " percent=" + pct
                                    + " inv " + o.optString(
                                        "inventory", ""));
                            });
                        } catch (Throwable ignored) { }
                    }, 3500);
                }
                @Override public void onReceivedSslError(WebView v,
                        SslErrorHandler h, android.net.http.SslError e) {
                    h.cancel();
                    memberDone(Member.this, "failed", "",
                        "secure connection error — nothing was sent", "");
                }
                @Override public boolean onRenderProcessGone(WebView v,
                        RenderProcessGoneDetail d) {
                    // v37: return true, fail this member cleanly,
                    // destroy via memberDone; never resend. If the
                    // send already happened the reply may still be
                    // in the team session — say so plainly.
                    Diagnostics.log("engine headless slot" + task.slot
                        + " code=render-process-gone sent=" + sent);
                    memberDone(Member.this, "failed", "",
                        sent ? "the page crashed while waiting — "
                                + "the reply may still appear in "
                                + "the agent's team session; nothing "
                                + "more was sent"
                             : "the page crashed — nothing was sent",
                        "");
                    return true;
                }
                @Override public void onReceivedError(WebView v,
                        WebResourceRequest req, WebResourceError err) {
                    if (req.isForMainFrame() && !sent) {
                        memberDone(Member.this, "failed", "",
                            "page did not load (" + err.getDescription()
                            + ") — check connection and retry", "");
                    }
                }
            });
            String url = linkUrl.isEmpty() ? HOME : linkUrl;
            web.loadUrl(url);
            ui.postDelayed(() -> {
                if (!finished && !loaded
                        && System.currentTimeMillis() - tStart
                            > LOAD_TIMEOUT_MS - 1000) {
                    memberDone(this, "failed", "",
                        "page took too long to load — nothing was sent", "");
                }
            }, LOAD_TIMEOUT_MS);
            // v47 watchdog: deadlines enforced even if every JS
            // callback is lost (poll chain dead). Never resends.
            Runnable watchdog = new Runnable() {
                @Override public void run() {
                    if (finished || gen != generation) return;
                    long now = System.currentTimeMillis();
                    if (!sent && now - tStart > LOAD_TIMEOUT_MS + 30000) {
                        memberDone(Member.this, "failed", "",
                            "setup took too long — nothing was sent", "");
                        return;
                    }
                    if (sent && tSent > 0
                            && now - tSent > REPLY_TIMEOUT_MS + 30000) {
                        memberDone(Member.this, "failed", "",
                            "no reply in time — nothing more was sent",
                            web == null ? "" : web.getUrl());
                        return;
                    }
                    ui.postDelayed(this, 15000);
                }
            };
            ui.postDelayed(watchdog, 15000);
        }

        void destroy() {
            if (web != null) {
                try { web.stopLoading(); web.onPause(); web.destroy(); }
                catch (Throwable ignored) { }
                web = null;
            }
        }

        void step() {
            if (finished || web == null) return;
            if (System.currentTimeMillis() - tStart > LOAD_TIMEOUT_MS
                    && !sent) {
                memberDone(this, "failed", "",
                    "setup took too long — nothing was sent", "");
                return;
            }
            MuseWebEngine.poll(web, act, task.slot,
                EngineProfiles.generation(act, task.slot),
                new SlotStore(act).name(task.slot),
                web.getUrl(), "headless");
            eval(POLL_JS, value -> {
                JSONObject o = parseJson(value);
                if (o == null) {
                    ui.postDelayed(this::step, 2000);
                    return;
                }
                boolean composer = o.optBoolean("composer", false);
                boolean login = o.optBoolean("login", false);
                int compLen = o.optInt("composerLen", -1);
                String text = o.optString("text", "");
                String url = web == null ? "" : web.getUrl();
                if (login) {
                    memberDone(this, "failed", "",
                        "not signed in in the team engine — open "
                        + "Settings → Team engine and sign in once", "");
                    return;
                }
                if (!linkUrl.isEmpty()) {
                    // Linked session: verify we are really there.
                    // Resolved to main/non-thread past grace =
                    // dead link (root cause 2026-12-22): clear +
                    // repair via auto-setup, never extract main.
                    if (step == 0 && !urlMatches(url, linkUrl)) {
                        if (!repairTried
                                && ReplyExtractor.landedDecision(
                                        linkUrl, url,
                                        System.currentTimeMillis()
                                            - tStart)
                                    == ReplyExtractor.LinkDecision
                                        .REPAIR_AUTO_SETUP) {
                            repairLink("link-repair-main");
                            return;
                        }
                        if (System.currentTimeMillis() - tStart > 20000) {
                            memberDone(this, "failed", "",
                                "could not open the saved team session "
                                + "— nothing was sent", "");
                            return;
                        }
                        ui.postDelayed(this::step, 2000);
                        return;
                    }
                    if (!composer) { ui.postDelayed(this::step, 2000); return; }
                    send(text, compLen, o);
                    return;
                }
                // Auto-setup: fresh side chat or stop (never main
                // chat). Proven lab flow: chats-open drawer ->
                // New side chat -> /thread/new (znodelab v1).
                switch (step) {
                    case 0:
                        if (!composer) { ui.postDelayed(this::step, 2000); return; }
                        eval(NEW_SIDE_CHAT_JS, v -> {
                            String r = unquote(v);
                            Diagnostics.log("engine headless slot"
                                + task.slot + " code=" + r);
                            if ("clicked-new-direct".equals(r)) {
                                step = 2;
                            } else if ("clicked-chats-open".equals(r)) {
                                step = 1;
                            } else if (drawerRetries < 2) {
                                // Drawer button may render late.
                                drawerRetries++;
                                step = 0;
                            } else {
                                failNoSession("chats-open-not-found");
                                return;
                            }
                            ui.postDelayed(this::step, 2500);
                        });
                        break;
                    case 1:
                        eval(CLICK_NEW_SIDE_CHAT_JS, v -> {
                            String r = unquote(v);
                            Diagnostics.log("engine headless slot"
                                + task.slot + " code=" + r);
                            if ("clicked-new-side-chat".equals(r)) {
                                step = 2;
                                ui.postDelayed(this::step, 2500);
                            } else if (drawerRetries < 2) {
                                // Drawer slow/closed: reopen once.
                                drawerRetries++;
                                step = 0;
                                ui.postDelayed(this::step, 1500);
                            } else {
                                failNoSession(
                                    "new-side-chat-not-found");
                            }
                        });
                        break;
                    default:
                        if (url == null || !url.contains("/thread/new")) {
                            if (System.currentTimeMillis() - tStart > 30000) {
                                failNoSession("thread-new-timeout");
                                return;
                            }
                            ui.postDelayed(this::step, 2000);
                            return;
                        }
                        if (!composer) { ui.postDelayed(this::step, 2000); return; }
                        send(text, compLen, o);
                }
            });
        }

        boolean sending = false;

        /** Auto-setup could not create a session: inventory the
         *  controls (counts only) for diagnostics + self-test
         *  report, then fail plainly. Nothing was sent. */
        void failNoSession(String code) {
            eval(CONTROLS_JS, v -> {
                JSONObject o = parseJson(v);
                lastControls = o == null
                    ? ReplyExtractor.controlsInventory(-1, -1, -1)
                    : ReplyExtractor.controlsInventory(
                        o.optInt("controls", -1),
                        o.optInt("chatsOpen", -1),
                        o.optInt("newSideChat", -1));
                Diagnostics.log("engine headless slot" + task.slot
                    + " code=" + code + " " + lastControls);
                memberDone(this, "failed", "",
                    "could not create a team session — nothing was "
                    + "sent into the main chat (" + lastControls
                    + ")", "");
            });
        }

        /** Identity canary, run immediately before injecting.
         *  v39: <main>/jmMsgs are diagnostics only — the real
         *  Muse thread page has no <main> (v38 self-test 4/8,
         *  code=no-main on every team step), so requiring them
         *  blocked every send. Fail closed unless: URL+path are
         *  muse.ai /thread/*, no login markers, composer
         *  present + empty, detected identity (live scrape, else
         *  migration record) matches the expected agent or is
         *  honestly unknown. A known mismatch (not overridden)
         *  never sends. Extraction ladder stays fail-closed. */
        void send(String pageText, int compLen, JSONObject state) {
            if (sent || sending) return;
            sending = true;
            eval(CANARY_JS, value -> {
                JSONObject o = parseJson(value);
                String code = canaryFailure(o);
                Diagnostics.log("engine canary slot" + task.slot
                    + " " + domInventoryOf(o));
                if (code != null) {
                    Diagnostics.log("engine canary slot" + task.slot
                        + " code=" + code);
                    // v40: saved session resolved to main ->
                    // repair via fresh side chat, don't fail.
                    if (("not-team-session-url".equals(code)
                            || "not-thread-path".equals(code))
                            && tryRepairMainAbort(
                                "link-repair-canary-main")) {
                        return;
                    }
                    memberDone(this, "failed", "",
                        canaryPlainReason(code), "");
                    return;
                }
                Diagnostics.log("engine canary slot" + task.slot
                    + " code=ok identity="
                    + (o.optString("detectedName", "").isEmpty()
                        ? "unknown" : "match"));
                quietThenSend(o.optString("text", pageText),
                    o.optInt("composerLen", compLen), o,
                    new ReplyExtractor.QuietBaseline(), 0);
            });
        }

        /** DOM inventory codes from a canary read (counts only). */
        private String domInventoryOf(JSONObject o) {
            if (o == null) return "dom mainCount=-1 ariaAssistant=-1"
                + " ariaUser=-1 ariaMessage=-1 composer=-1";
            JSONObject inv = o.optJSONObject("inv");
            if (inv == null) {
                JSONObject msgs = o.optJSONObject("msgs");
                if (msgs != null) inv = msgs.optJSONObject("inv");
            }
            return ReplyExtractor.domInventory(
                o.optInt("mainCount",
                    o.optBoolean("main", false) ? 1 : 0),
                inv == null ? -1 : inv.optInt("ariaAssistant", -1),
                inv == null ? -1 : inv.optInt("ariaUser", -1),
                inv == null ? -1 : inv.optInt("ariaMessage", -1),
                o.has("composer")
                    ? (o.optBoolean("composer", false) ? 1 : 0) : -1);
        }

        private String canaryFailure(JSONObject o) {
            if (finished || web == null) return "page-gone";
            if (o == null || o.has("error")) return "canary-unreadable";
            // v39: main/jmMsgs shape deliberately NOT checked
            // here (diagnostics only, see domInventoryOf).
            // Identity: live scrape first, migration record second.
            String detected = o.optString("detectedName", "").trim();
            if (!SlotStore.isPlausibleAgentName(detected, task.slot))
                detected = "";
            if (detected.isEmpty())
                detected = EngineProfiles.detectedName(act, task.slot);
            try {
                o.put("detectedName",
                    EngineProfiles.identityState(task.expectedName,
                            detected)
                        == EngineProfiles.Identity.MATCH
                        ? detected : "");
            } catch (Exception ignored) { }
            boolean mismatch =
                !EngineProfiles.mismatchOverridden(act, task.slot)
                && EngineProfiles.identityState(task.expectedName,
                        detected)
                    == EngineProfiles.Identity.MISMATCH;
            return ReplyExtractor.canaryFailure(web.getUrl(),
                o.optString("path", ""),
                o.optBoolean("composer", false),
                o.optInt("composerLen", -1),
                o.optBoolean("login", false), mismatch);
        }

        private String canaryPlainReason(String code) {
            switch (code) {
                case "identity-mismatch":
                    return "this agent's team-engine profile looks "
                        + "signed in as a different account, so "
                        + "nothing was sent — check Settings → "
                        + "Team engine (swap or reset)";
                case "login-marker":
                    return "not signed in in the team engine — open "
                        + "Settings → Team engine and sign in once";
                case "composer-not-empty":
                    return "the message box was not empty, so znode "
                        + "did not send (your draft is safe)";
                case "not-team-session-url":
                case "not-thread-path":
                    return "not in a team session, so nothing was "
                        + "sent into the main chat";
                default:
                    return "znode could not verify the team session "
                        + "page, so nothing was sent — try again";
            }
        }

        /** v37 DOM-quiet baseline: bounded extra POLL_JS reads
         *  after the canary, before injecting. Sends with the
         *  first snapshot that repeats identically; if the page
         *  never settles within 5 reads, sends anyway with the
         *  latest snapshot (never blocks the round). Guards are
         *  re-checked on every read; identity was canary-verified
         *  seconds earlier and the URL must stay in-session. */
        void quietThenSend(String fbText, int fbCompLen,
                           JSONObject fbState,
                           ReplyExtractor.QuietBaseline qb, int polls) {
            if (finished || web == null || sent) return;
            eval(POLL_JS, value -> {
                if (finished || web == null || sent) return;
                JSONObject o = parseJson(value);
                if (o == null) {
                    if (polls < 4) {
                        ui.postDelayed(() -> quietThenSend(fbText,
                            fbCompLen, fbState, qb, polls + 1), 700);
                    } else {
                        Diagnostics.log("engine baseline slot"
                            + task.slot + " code=baseline-unreadable");
                        doSend(fbText, fbCompLen, fbState);
                    }
                    return;
                }
                if (!ReplyExtractor.isTeamSessionUrl(web.getUrl())) {
                    Diagnostics.log("engine extract slot" + task.slot
                        + " rejectReason=main-url-abort");
                    // v40: thread redirected to main after the
                    // canary passed (v39 self-test) -> repair.
                    if (tryRepairMainAbort("link-repair-quiet-main")) {
                        return;
                    }
                    memberDone(this, "failed", "",
                        "not in a team session, so nothing was sent "
                        + "into the main chat", "");
                    return;
                }
                if (o.optBoolean("login", false)) {
                    memberDone(this, "failed", "",
                        "not signed in in the team engine — open "
                        + "Settings → Team engine and sign in once", "");
                    return;
                }
                int compLen = o.optInt("composerLen", -1);
                if (!o.optBoolean("composer", false) && polls < 4) {
                    // Transient re-render: bounded retry, then the
                    // send itself fails plainly if still missing.
                    ui.postDelayed(() -> quietThenSend(fbText,
                        fbCompLen, fbState, qb, polls + 1), 700);
                    return;
                }
                if (compLen > 0) {
                    memberDone(this, "failed", "",
                        "the message box was not empty, so znode did "
                        + "not send (your draft is safe)", "");
                    return;
                }
                String text = o.optString("text", "");
                ReplyExtractor.Snapshot quiet =
                    qb.feed(snapshotOf(o, text));
                if (quiet != null) {
                    Diagnostics.log("engine baseline slot" + task.slot
                        + " code=baseline-quiet polls=" + (polls + 1));
                    doSend(text, compLen, o);
                } else if (polls < 4) {
                    ui.postDelayed(() -> quietThenSend(text, compLen,
                        o, qb, polls + 1), 700);
                } else {
                    Diagnostics.log("engine baseline slot" + task.slot
                        + " code=baseline-not-quiet polls=" + (polls + 1));
                    doSend(text, compLen, o);
                }
            });
        }

        void doSend(String pageText, int compLen, JSONObject state) {
            if (sent) return;
            // v36: never send/extract outside a dedicated team
            // session. Main chat (muse.ai/) aborts this member.
            String urlNow = web == null ? "" : web.getUrl();
            if (!ReplyExtractor.isTeamSessionUrl(urlNow)) {
                Diagnostics.log("engine extract slot" + task.slot
                    + " rejectReason=main-url-abort");
                if (tryRepairMainAbort("link-repair-send-main")) {
                    return;
                }
                memberDone(this, "failed", "",
                    "not in a team session, so nothing was sent "
                    + "into the main chat", "");
                return;
            }
            if (compLen > 0) {
                memberDone(this, "failed", "",
                    "the message box was not empty, so znode did not "
                    + "send (your draft is safe)", "");
                return;
            }
            phase(this, "sending");
            baseline = pageText == null ? "" : pageText;
            baseSnap = snapshotOf(state, baseline);
            Diagnostics.log("engine extract slot" + task.slot
                + " baselineCount=" + baseSnap.msgCount
                + " baselineAssistant=" + baseSnap.assistant.size()
                + " baselineAlt=" + baseSnap.altAssistant.size()
                + " baselineBlocks=" + baseSnap.blocks.size()
                + " cand=" + baseSnap.candCount
                + " unknown=" + baseSnap.unknownCount
                + " main=" + baseSnap.mainFound);
            lastText = baseline;
            // v40: repaired fresh session gets charter+message.
            sentMessage = repairUsed
                ? ReplyExtractor.repairMessage(task.message,
                    task.repairMessage)
                : task.message;
            String js = SEND_JS.replace("__MSG__",
                JSONObject.quote(sentMessage));
            eval(js, v -> {
                String r = unquote(v);
                if ("OK".equals(r)) {
                    sent = true;
                    tSent = System.currentTimeMillis();
                    phase(this, "waiting");
                    ui.postDelayed(this::poll, 2000);
                } else {
                    memberDone(this, "failed", "",
                        "send did not go through (" + r + ")", "");
                }
            });
        }

        void poll() {
            if (finished || web == null) return;
            if (System.currentTimeMillis() - tSent > REPLY_TIMEOUT_MS) {
                boolean unreadable = lastReject.startsWith("history-")
                    || lastReject.equals("baseline-mismatch")
                    || lastReject.equals("echo-missing")
                    || lastReject.equals("suffix-too-long");
                memberDone(this, "failed", "",
                    unreadable
                        ? "reply could not be read cleanly — tap the "
                            + "agent to view its team session"
                        : "no reply after 5 minutes — it may still "
                            + "appear in the agent's team session; "
                            + "nothing more was sent",
                    web.getUrl());
                return;
            }
            eval(POLL_JS, value -> {
                JSONObject o = parseJson(value);
                if (o == null) { ui.postDelayed(this::poll, 2000); return; }
                String text = o.optString("text", "");
                // v36: extraction only inside the team session.
                // Landing on main chat = history page; never post it.
                if (!ReplyExtractor.isTeamSessionUrl(web.getUrl())) {
                    if (++mainPolls >= 3) {
                        Diagnostics.log("engine extract slot" + task.slot
                            + " rejectReason=main-url-poll");
                        memberDone(this, "failed", "",
                            "reply could not be read cleanly — tap "
                            + "the agent to view its team session",
                            web.getUrl());
                        return;
                    }
                    ui.postDelayed(this::poll, 2000);
                    return;
                }
                mainPolls = 0;
                ReplyExtractor.Snapshot snap = snapshotOf(o, text);
                ReplyExtractor.Result ex = ReplyExtractor.extract(
                    baseSnap, snap,
                    sentMessage.isEmpty() ? task.message
                        : sentMessage);
                String clean = ex.clean;
                if (!ex.rejectReason.equals(lastReject)
                        && !ex.rejectReason.isEmpty()) {
                    lastReject = ex.rejectReason;
                    Diagnostics.log("engine extract slot" + task.slot
                        + " " + ex.diag());
                    devExtractLog(ex);
                }
                lastText = text;
                // v37 fail-closed states: approval / logged-out /
                // limit are plain member failures, never a reply.
                // Two consecutive polls debounce a transient card;
                // a limit notice seen mid-stream does not count.
                // HISTORY stays rejected by extract() and falls
                // through to the unreadable-timeout reason.
                ReplyExtractor.PageState state =
                    ReplyExtractor.classify(snap, ex);
                String failReason = stateFailReason(state);
                if (failReason != null
                        && !(state == ReplyExtractor.PageState.LIMIT
                            && snap.streaming == 1)) {
                    if (state.name().equals(lastState)) statePolls++;
                    else { lastState = state.name(); statePolls = 1; }
                    if (statePolls >= 2) {
                        Diagnostics.log("engine extract slot"
                            + task.slot + " code=page-state-"
                            + state.name().toLowerCase(
                                java.util.Locale.ROOT));
                        memberDone(this, "failed", "", failReason,
                            web.getUrl());
                        return;
                    }
                } else {
                    lastState = "";
                    statePolls = 0;
                }
                if (completion.feed(snap, ex)) {
                    Diagnostics.log("engine extract slot" + task.slot
                        + " done " + ex.diag());
                    devExtractLog(ex);
                    // v40: repaired session — save the matured
                    // thread id + charter flag here, since the
                    // caller built this round for the old link.
                    if (repairUsed && !task.teamId.isEmpty()
                            && TeamLinkStore.isSessionUrl(
                                web.getUrl())) {
                        try {
                            JSONObject l = new JSONObject();
                            l.put("teamId", task.teamId);
                            l.put("slot", task.slot);
                            l.put("url", web.getUrl());
                            l.put("name", task.teamName);
                            l.put("source", "headless-repair");
                            l.put("ts",
                                System.currentTimeMillis());
                            l.put("charterSent", true);
                            TeamLinkStore.put(act, l);
                            Diagnostics.log("team-link repaired slot"
                                + task.slot
                                + " code=link-saved-matured");
                        } catch (Throwable ignored) { }
                    }
                    memberDone(this, "done", clean, "", web.getUrl());
                    return;
                }
                ui.postDelayed(this::poll, 2000);
            });
        }

        /** Dev mode only: raw extract metadata (counts/method/
         *  reject codes, never content). Normal diag is codes. */
        private void devExtractLog(ReplyExtractor.Result ex) {
            try {
                if (act.getSharedPreferences("znode_dev",
                        android.content.Context.MODE_PRIVATE)
                        .getBoolean("enabled", false)) {
                    Diagnostics.log("dev extract slot" + task.slot
                        + " " + ex.devDiag());
                }
            } catch (Throwable ignored) { }
        }

        private String stateFailReason(ReplyExtractor.PageState state) {
            switch (state) {
                case APPROVAL:
                    return "needs approval — tap agent to approve it "
                        + "there; znode never approves for you";
                case LOGGED_OUT:
                    return "logged out — open Settings → Team engine "
                        + "and sign in again; nothing more was sent";
                case LIMIT:
                    return "hit a usage/rate limit — tap agent to "
                        + "check, then try again later";
                default:
                    return null;
            }
        }

        void eval(String js, java.util.function.Consumer<String> cb) {
            if (web == null) { cb.accept(null); return; }
            try {
                web.evaluateJavascript(js, cb::accept);
            } catch (Throwable t) {
                cb.accept(null);
            }
        }
    }

    /** Plain-words profile-gate failure (unsupported/mismatch). */
    static final class ProfileGateException extends RuntimeException {
        ProfileGateException(String msg) { super(msg); }
    }

    private WebView makeWebView(int slot) {
        try { WebView.setWebContentsDebuggingEnabled(false); }
        catch (Throwable ignored) { }
        WebView web = new WebView(act);
        // Profile must be set before any navigation (lab-proven),
        // and v37-verified by readback: unsupported or mismatched
        // profile destroys the WebView and fails this member —
        // never a silent shared/default profile.
        String profileError = EngineProfiles.applyProfile(web, act, slot);
        if (profileError != null) {
            try { web.destroy(); } catch (Throwable ignored) { }
            throw new ProfileGateException(profileError);
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        try {
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        } catch (Throwable ignored) { }
        web.setWebChromeClient(new WebChromeClient());
        // Never attached to the window: team room stays on screen.
        // Manual measure/layout gives the page a real viewport.
        int w = 1080, h = 1920;
        web.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        web.layout(0, 0, w, h);
        web.onResume();
        return web;
    }

    static boolean urlMatches(String url, String link) {
        if (url == null || link == null) return false;
        String a = pathOf(url), b = pathOf(link);
        if (b.equals("/thread/new")) return a.startsWith("/thread/");
        return a.equals(b);
    }

    private static String pathOf(String url) {
        try {
            String p = new java.net.URI(url).getPath();
            return p == null ? "" : p;
        } catch (Exception e) { return ""; }
    }

    static ReplyExtractor.Snapshot snapshotOf(JSONObject o, String text) {
        ReplyExtractor.Snapshot snap = new ReplyExtractor.Snapshot();
        snap.pageText = text == null ? "" : text;
        if (o != null) {
            JSONObject msgs = o.optJSONObject("msgs");
            if (msgs != null) {
                snap.msgCount = msgs.optInt("count", 0);
                addTexts(snap.assistant,
                    msgs.optJSONArray("assistant"));
                addTexts(snap.altAssistant, msgs.optJSONArray("alt"));
                addTexts(snap.blocks, msgs.optJSONArray("blocks"));
                snap.candCount = msgs.optInt("cand", -1);
                snap.unknownCount = msgs.optInt("unknown", -1);
                snap.usersCount = msgs.optInt("users", -1);
                snap.mainFound = msgs.optInt("main", -1);
                JSONObject inv = msgs.optJSONObject("inv");
                if (inv != null) {
                    snap.invAriaAssistant =
                        inv.optInt("ariaAssistant", -1);
                    snap.invAriaUser = inv.optInt("ariaUser", -1);
                    snap.invAriaMessage =
                        inv.optInt("ariaMessage", -1);
                    snap.invRoleLog = inv.optInt("roleLog", -1);
                    snap.invRoleArticle =
                        inv.optInt("roleArticle", -1);
                    snap.invTestIdMessage =
                        inv.optInt("testIdMessage", -1);
                    snap.invMessageClass =
                        inv.optInt("messageClass", -1);
                    snap.invMainTextLen =
                        inv.optInt("mainTextLen", -1);
                }
            }
            // v37 completion signals (tri-state -1/0/1).
            snap.streaming = o.optInt("streaming", -1);
            snap.composerEnabled = o.optInt("composerEnabled", -1);
            snap.sendEnabled = o.optInt("sendEnabled", -1);
            snap.approval = boolField(o, "approval");
            snap.login = boolField(o, "login");
            snap.composerPresent = o.has("composer")
                ? (o.optBoolean("composer", false) ? 1 : 0) : -1;
        }
        return snap;
    }

    private static void addTexts(java.util.List<String> dst,
                                 JSONArray a) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            String t = a.optString(i, "");
            if (!t.trim().isEmpty()) dst.add(t);
        }
    }

    private static boolean boolField(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        return "true".equalsIgnoreCase(String.valueOf(v));
    }

    static JSONObject parseJson(String value) {
        try {
            String un = unquote(value);
            if (un == null || un.isEmpty() || "null".equals(un)) return null;
            return new JSONObject(un);
        } catch (Exception e) { return null; }
    }

    static String unquote(String value) {
        if (value == null) return null;
        try {
            Object o = new org.json.JSONTokener(value).nextValue();
            return o == null ? null : String.valueOf(o);
        } catch (Exception e) { return value; }
    }

    // ---- JS: same proven patterns as lab / legacy team engine ----
    private static final String COMPOSER_JS =
        "function jmComposer(){"
        + "var els=document.querySelectorAll('textarea,[contenteditable=\"true\"],div[role=\"textbox\"]');"
        + "for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();"
        + "if(r.width>80&&r.height>18&&r.bottom>0)return e;}"
        + "return null;}";

    static final String POLL_JS =
        "(function(){try{" + COMPOSER_JS + ReplyExtractor.MSGS_JS
        + ReplyExtractor.COMPLETION_JS
        + "var comp=jmComposer();"
        + "var c=jmCompletion(comp);"
        + "var main=document.querySelector('main')||document.body;"
        + "var text=main?(main.innerText||''):'';"
        + "var compLen=-1;if(comp){compLen=comp.isContentEditable"
        + "?String(comp.innerText||'').trim().length"
        + ":String(comp.value||'').trim().length;}"
        + "return JSON.stringify({composer:!!comp,composerLen:compLen,"
        + "login:c.login===1,stop:c.streaming===1,approval:c.approval===1,"
        + "streaming:c.streaming,composerEnabled:c.composerEnabled,"
        + "sendEnabled:c.sendEnabled,"
        + "path:location.pathname,msgs:jmMsgs(),"
        + "text:text.slice(-14000)});"
        + "}catch(e){return JSON.stringify({error:String(e)});}})()";

    /** Canary read: composer/login + DOM inventory (main count,
     *  aria counts — diagnostics only since v39) + live identity
     *  scrape + fresh baseline text/msgs for extraction. Text
     *  falls back to body: the real page has no <main>. */
    static final String CANARY_JS =
        "(function(){try{" + COMPOSER_JS + ReplyExtractor.MSGS_JS
        + "var comp=jmComposer();"
        + "var main=document.querySelector('main');"
        + "var mainCount=document.querySelectorAll('main').length;"
        + "var root=main||document.body;"
        + "var text=root?(root.innerText||''):'';"
        + "var head=text.slice(0,2500).toLowerCase();"
        + "var login=!comp&&/(log in|sign in|create account|continue with)/.test(head);"
        + "if(/\\/(login|auth|sign-in)(\\/|$)/.test(location.pathname))login=true;"
        + "var compLen=-1;if(comp){compLen=comp.isContentEditable"
        + "?String(comp.innerText||'').trim().length"
        + ":String(comp.value||'').trim().length;}"
        + "var msgs=null,msgsFn=(typeof jmMsgs==='function');"
        + "if(msgsFn){try{msgs=jmMsgs();}catch(e){msgs=null;}}"
        + "var detected='';try{var idn=JSON.parse("
        + EngineProfiles.NAME_SCRAPE_JS + ");"
        + "detected=(idn&&idn.name)||'';}catch(e){}"
        + "return JSON.stringify({composer:!!comp,composerLen:compLen,"
        + "login:login,main:!!main,mainCount:mainCount,msgsFn:msgsFn,"
        + "msgs:msgs,inv:(msgs&&msgs.inv)||null,"
        + "detectedName:detected,path:location.pathname,"
        + "text:text.slice(-14000)});"
        + "}catch(e){return JSON.stringify({error:String(e)});}})()";

    private static final String SEND_JS =
        "(function(){try{" + COMPOSER_JS
        + "var comp=jmComposer();"
        + "if(!comp)return 'NOCOMPOSER';"
        + "var msg=__MSG__;"
        + "comp.focus();"
        + "if(comp.isContentEditable){"
        + "document.execCommand('selectAll',false,null);"
        + "document.execCommand('insertText',false,msg);"
        + "}else{"
        + "var proto=comp.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
        + "var setter=Object.getOwnPropertyDescriptor(proto,'value').set;"
        + "setter.call(comp,msg);"
        + "comp.dispatchEvent(new Event('input',{bubbles:true}));"
        + "comp.dispatchEvent(new Event('change',{bubbles:true}));"
        + "}"
        + "var btns=document.querySelectorAll('button');var sendBtn=null;"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.title||'')+' '+(b.innerText||'')).toLowerCase();"
        + "var r=b.getBoundingClientRect();"
        + "if(r.width>0&&!b.disabled&&/send/.test(label)){sendBtn=b;break;}}"
        + "if(sendBtn){sendBtn.click();return 'OK';}"
        + "comp.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
        + "comp.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
        + "return 'OK';"
        + "}catch(e){return 'ERR:'+e;}})()";

    private static final String NEW_SIDE_CHAT_JS =
        "(function(){try{"
        + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')).trim();"
        + "var r=b.getBoundingClientRect();"
        + "if(r.width>0&&/^chats\\b/i.test(label)&&/open/i.test(label)){b.click();return 'clicked-chats-open';}}"
        + "for(var j=0;j<btns.length;j++){var c=btns[j];"
        + "var l2=((c.getAttribute('aria-label')||'')+' '+(c.innerText||'')).trim();"
        + "if(/new side chat/i.test(l2)){c.click();return 'clicked-new-direct';}}"
        + "return 'chats-open-not-found';"
        + "}catch(e){return 'ERR:'+e;}})()";

    private static final String CLICK_NEW_SIDE_CHAT_JS =
        "(function(){try{"
        + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')).trim();"
        + "var r=b.getBoundingClientRect();"
        + "if(r.width>0&&/new side chat/i.test(label)){b.click();return 'clicked-new-side-chat';}}"
        + "return 'new-side-chat-not-found';"
        + "}catch(e){return 'ERR:'+e;}})()";

    /** Controls inventory: counts only, never labels/content. */
    private static final String CONTROLS_JS =
        "(function(){try{"
        + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
        + "var controls=0,chatsOpen=0,newSideChat=0;"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')).trim();"
        + "var r=b.getBoundingClientRect();"
        + "if(r.width>0)controls++;"
        + "if(r.width>0&&/^chats\\b/i.test(label)&&/open/i.test(label))chatsOpen++;"
        + "if(r.width>0&&/new side chat/i.test(label))newSideChat++;}"
        + "return JSON.stringify({controls:controls,"
        + "chatsOpen:chatsOpen,newSideChat:newSideChat});"
        + "}catch(e){return JSON.stringify({error:String(e)});}})()";
}
