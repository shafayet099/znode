package com.shafayat.javrimulti;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.webkit.WebView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v57 Muse Web Interaction Engine.
 *
 * One structured interaction layer for every Muse page znode owns:
 * visible agent pages, warm parked pages, headless team pages and
 * the silent-usage page. A DOM MutationObserver (debounced) plus a
 * slow polling fallback produces a CONTENT-FREE snapshot: booleans,
 * counts, percentages and structural hashes only. Message text is
 * never sent to native, never logged and never put in a
 * notification by default.
 *
 * Native side is a per-slot state machine with generation guard +
 * dedupe: identical snapshots emit nothing, stale-generation
 * snapshots (profile swap/reset) are dropped, and only real edges
 * become events on the bus:
 *   reply-streaming, reply-done, question, approval, login,
 *   usage, download, identity, offline, error.
 * Question/approval/finished (and login) can notify with quiet-
 * hours + foreground suppression; tap opens the exact agent (and
 * exact thread / team return) that raised it.
 *
 * NEVER auto-approves, never clicks question options, never sends.
 * Observation only.
 */
public final class MuseWebEngine {
    private MuseWebEngine() { }

    public static final String EV_STREAMING = "reply-streaming";
    public static final String EV_DONE = "reply-done";
    public static final String EV_QUESTION = "question";
    public static final String EV_APPROVAL = "approval";
    public static final String EV_LOGIN = "login";
    public static final String EV_USAGE = "usage";
    public static final String EV_DOWNLOAD = "download";
    public static final String EV_IDENTITY = "identity";
    public static final String EV_OFFLINE = "offline";
    public static final String EV_ERROR = "error";

    /** Content-free page snapshot (counts/booleans/hashes only). */
    public static final class Snapshot {
        public boolean streaming, question, approval, login;
        public boolean offline, error, composer;
        public int assistantCount = -1, usagePercent = -1;
        public int downloadCount = -1, questionOptions = 0;
        public String assistantHash = "", identityHash = "";
        public String threadHash = "", source = "";

        public static Snapshot fromJson(JSONObject o) {
            Snapshot s = new Snapshot();
            if (o == null) return s;
            s.streaming = o.optBoolean("streaming", false);
            s.question = o.optBoolean("question", false);
            s.approval = o.optBoolean("approval", false);
            s.login = o.optBoolean("login", false);
            s.offline = o.optBoolean("offline", false);
            s.error = o.optBoolean("error", false);
            s.composer = o.optBoolean("composer", false);
            s.assistantCount = o.optInt("assistantCount", -1);
            s.usagePercent = o.optInt("usagePercent", -1);
            s.downloadCount = o.optInt("downloadCount", -1);
            s.questionOptions = o.optInt("questionOptions", 0);
            s.assistantHash = safeHash(o.optString("assistantHash", ""));
            s.identityHash = safeHash(o.optString("identityHash", ""));
            s.threadHash = safeHash(o.optString("threadHash", ""));
            s.source = o.optString("source", "");
            return s;
        }
        /** Hashes are short hex from JS; anything else is dropped
         *  so page text can never ride in through a hash field. */
        static String safeHash(String h) {
            if (h == null) return "";
            h = h.trim().toLowerCase(Locale.ROOT);
            if (h.length() < 4 || h.length() > 16) return "";
            for (int i = 0; i < h.length(); i++) {
                char c = h.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')))
                    return "";
            }
            return h;
        }
        boolean sameAs(Snapshot o) {
            return o != null && streaming == o.streaming
                && question == o.question && approval == o.approval
                && login == o.login && offline == o.offline
                && error == o.error && composer == o.composer
                && assistantCount == o.assistantCount
                && usagePercent == o.usagePercent
                && downloadCount == o.downloadCount
                && questionOptions == o.questionOptions
                && assistantHash.equals(o.assistantHash)
                && identityHash.equals(o.identityHash)
                && threadHash.equals(o.threadHash);
        }
    }

    public static final class Event {
        public final String type;
        public final int slot;
        public final long generation;
        public final String threadHash;
        public final int usagePercent;
        public final String source;
        public final long at;
        Event(String type, int slot, long generation,
              Snapshot s, long at) {
            this.type = type; this.slot = slot;
            this.generation = generation;
            this.threadHash = s == null ? "" : s.threadHash;
            this.usagePercent = s == null ? -1 : s.usagePercent;
            this.source = s == null ? "" : s.source;
            this.at = at;
        }
        /** Diagnostics line: codes + hashes only, no content. */
        public String diag() {
            return "muse-web event=" + type + " slot" + slot
                + " gen=" + generation
                + " threadHash=" + (threadHash.isEmpty()
                    ? "none" : threadHash)
                + " source=" + (source.isEmpty() ? "page" : source);
        }
    }

    public interface Listener { void onEvent(Event e); }

    // ---------- per-slot state machine + event bus ----------
    private static final class SlotState {
        long generation = Long.MIN_VALUE;
        Snapshot last;
        boolean baselineDone;
        long lastEventAt;
        String lastEventKey = "";
    }
    private static final Map<Integer, SlotState> STATES =
        new HashMap<>();
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static int snapshots, deduped, staleDropped, emitted;
    private static int notified, suppressed;

    public static synchronized void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }
    public static synchronized void removeListener(Listener l) {
        LISTENERS.remove(l);
    }
    /** Profile swap/reset: forget the slot so the next snapshot is
     *  a fresh baseline, never a cross-account edge. */
    public static synchronized void invalidate(int slot) {
        STATES.remove(slot);
    }
    public static synchronized String counters() {
        return "snapshots=" + snapshots + " deduped=" + deduped
            + " staleDropped=" + staleDropped + " emitted=" + emitted
            + " notified=" + notified + " suppressed=" + suppressed
            + " slots=" + STATES.size();
    }

    /**
     * Feed one snapshot. Returns the events it produced (possibly
     * empty). Pure state machine — fixture-tested with simulated
     * DOM snapshot sequences.
     */
    public static List<Event> feed(int slot, long generation,
                                   Snapshot snap, long now) {
        List<Event> out = new ArrayList<>();
        if (snap == null || slot < 1) return out;
        List<Listener> listeners;
        synchronized (MuseWebEngine.class) {
            snapshots++;
            SlotState st = STATES.get(slot);
            if (st == null) {
                st = new SlotState();
                STATES.put(slot, st);
            }
            if (st.generation == Long.MIN_VALUE) {
                st.generation = generation;
            } else if (generation < st.generation) {
                // Snapshot from before a swap/reset: drop it, it
                // describes a different account.
                staleDropped++;
                return out;
            } else if (generation > st.generation) {
                st.generation = generation;
                st.last = null;
                st.baselineDone = false;
                st.lastEventKey = "";
            }
            Snapshot prev = st.last;
            if (prev != null && prev.sameAs(snap)) {
                deduped++;
                return out;
            }
            boolean baseline = !st.baselineDone;
            st.last = snap;
            st.baselineDone = true;
            if (baseline) {
                // First look at a page is not news — except a card
                // already waiting for the user, which is exactly
                // what notifications exist for.
                if (snap.approval) out.add(new Event(EV_APPROVAL,
                    slot, generation, snap, now));
                else if (snap.question) out.add(new Event(EV_QUESTION,
                    slot, generation, snap, now));
                else if (snap.login) out.add(new Event(EV_LOGIN,
                    slot, generation, snap, now));
            } else {
                if (!prev.streaming && snap.streaming)
                    out.add(new Event(EV_STREAMING, slot, generation,
                        snap, now));
                if (prev.streaming && !snap.streaming
                        && (snap.assistantCount > prev.assistantCount
                            || (!snap.assistantHash.isEmpty()
                                && !snap.assistantHash.equals(
                                    prev.assistantHash))))
                    out.add(new Event(EV_DONE, slot, generation,
                        snap, now));
                if (!prev.question && snap.question)
                    out.add(new Event(EV_QUESTION, slot, generation,
                        snap, now));
                if (!prev.approval && snap.approval)
                    out.add(new Event(EV_APPROVAL, slot, generation,
                        snap, now));
                if (!prev.login && snap.login)
                    out.add(new Event(EV_LOGIN, slot, generation,
                        snap, now));
                if (snap.usagePercent >= 0
                        && snap.usagePercent != prev.usagePercent)
                    out.add(new Event(EV_USAGE, slot, generation,
                        snap, now));
                if (snap.downloadCount > prev.downloadCount
                        && prev.downloadCount >= 0)
                    out.add(new Event(EV_DOWNLOAD, slot, generation,
                        snap, now));
                if (!snap.identityHash.isEmpty()
                        && !prev.identityHash.isEmpty()
                        && !snap.identityHash.equals(prev.identityHash))
                    out.add(new Event(EV_IDENTITY, slot, generation,
                        snap, now));
                if (!prev.offline && snap.offline)
                    out.add(new Event(EV_OFFLINE, slot, generation,
                        snap, now));
                else if (!prev.error && snap.error)
                    out.add(new Event(EV_ERROR, slot, generation,
                        snap, now));
            }
            // Same edge re-fired inside 20s (observer + poll both
            // reporting) is one event, not two notifications.
            List<Event> kept = new ArrayList<>();
            for (Event e : out) {
                String key = e.type + "|" + e.threadHash;
                if (key.equals(st.lastEventKey)
                        && now - st.lastEventAt < 20_000L) {
                    deduped++;
                    continue;
                }
                st.lastEventKey = key;
                st.lastEventAt = now;
                kept.add(e);
            }
            out = kept;
            emitted += out.size();
            listeners = new ArrayList<>(LISTENERS);
        }
        for (Event e : out) {
            Diagnostics.log(e.diag());
            for (Listener l : listeners) {
                try { l.onEvent(e); } catch (Throwable ignored) { }
            }
        }
        return out;
    }

    // ---------- notification policy (pure) ----------
    /** Events that may notify at all. Streaming/usage/download/
     *  identity/offline/error are bus-only (badge/log), never a
     *  buzz in the user's pocket. */
    public static boolean notifiable(String type) {
        return EV_QUESTION.equals(type) || EV_APPROVAL.equals(type)
            || EV_DONE.equals(type) || EV_LOGIN.equals(type);
    }
    /**
     * Foreground suppression: looking at that exact agent/team =
     * never notify. App foreground elsewhere: only needs-you cards
     * (question/approval) notify; finished/login wait quietly.
     * Background: all notifiable events notify. Quiet hours are
     * handled by channel choice, not by dropping needs-you cards.
     */
    public static boolean shouldNotify(String type,
            boolean appForeground, boolean sameSurface) {
        if (!notifiable(type) || sameSurface) return false;
        if (!appForeground) return true;
        return EV_QUESTION.equals(type) || EV_APPROVAL.equals(type);
    }
    public static String notifyTitle(String type, String agentName) {
        String who = agentName == null || agentName.trim().isEmpty()
            ? "Your agent" : agentName.trim();
        switch (type == null ? "" : type) {
            case EV_QUESTION: return who + " is asking you something";
            case EV_APPROVAL: return who + " needs your approval";
            case EV_DONE: return who + " finished replying";
            case EV_LOGIN: return who + " needs sign-in again";
            default: return who + " update";
        }
    }
    /** Generic body — message text is never included. */
    public static String notifyBody(String type) {
        switch (type == null ? "" : type) {
            case EV_QUESTION:
                return "Tap to open the exact chat and answer. "
                    + "znode never answers for you.";
            case EV_APPROVAL:
                return "Tap to open the exact chat and decide. "
                    + "znode never approves for you.";
            case EV_DONE:
                return "Tap to open the exact chat.";
            case EV_LOGIN:
                return "Tap to open the agent and sign in with "
                    + "email + code.";
            default: return "Tap to open znode.";
        }
    }

    /**
     * Post (or suppress) a notification for an event. Tap opens
     * Main with openSlot + exact thread URL (+ team return when the
     * thread is a linked team session). Quiet hours = low channel.
     */
    public static void notifyEvent(Context ctx, Event e,
            String agentName, String threadUrl, String teamId,
            boolean appForeground, boolean sameSurface) {
        if (ctx == null || e == null) return;
        if (!shouldNotify(e.type, appForeground, sameSurface)
                || !Phase6.notificationsEnabled(ctx)) {
            synchronized (MuseWebEngine.class) { suppressed++; }
            Diagnostics.log("muse-web notify suppressed event="
                + e.type + " slot" + e.slot + " fg=" + appForeground
                + " same=" + sameSurface);
            return;
        }
        try {
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager
                            .PERMISSION_GRANTED) {
                Diagnostics.log("muse-web notify blocked "
                    + "code=permission");
                return;
            }
            boolean quiet = Phase6.inQuietNow(ctx);
            String channel = quiet ? "znode_agent_quiet"
                : "znode_agent";
            nm.createNotificationChannel(new NotificationChannel(
                "znode_agent", "Agent needs you",
                NotificationManager.IMPORTANCE_DEFAULT));
            nm.createNotificationChannel(new NotificationChannel(
                "znode_agent_quiet", "Agent needs you (quiet)",
                NotificationManager.IMPORTANCE_LOW));
            int badge = Phase6.badgeCount(ctx) + 1;
            ctx.getSharedPreferences("znode_phase6",
                    Context.MODE_PRIVATE)
                .edit().putInt("badgeCount", badge).apply();
            Intent open = new Intent(ctx, MainActivity.class);
            open.putExtra("openSlot", e.slot);
            open.putExtra("openEvent", e.type);
            if (threadUrl != null && !threadUrl.isEmpty())
                open.putExtra("openUrl", threadUrl);
            if (teamId != null && !teamId.isEmpty())
                open.putExtra("openTeamId", teamId);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx,
                ("agent" + e.slot + e.type + e.threadHash).hashCode(),
                open, PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(ctx, channel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(notifyTitle(e.type, agentName))
                .setContentText(notifyBody(e.type))
                .setStyle(new Notification.BigTextStyle()
                    .bigText(notifyBody(e.type)))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setGroup("znode_agents")
                .setNumber(badge)
                .build();
            nm.notify(("agent" + e.slot + e.type).hashCode(), n);
            synchronized (MuseWebEngine.class) { notified++; }
            Diagnostics.log("muse-web notify event=" + e.type
                + " slot" + e.slot + " quiet=" + quiet);
        } catch (Throwable t) {
            Diagnostics.log("muse-web notify failed code=notify");
        }
    }

    // ---------- page observer JS ----------
    /**
     * Install the observer on a Muse page (idempotent per document)
     * and return the current snapshot JSON. MutationObserver
     * debounced 350ms + 4s polling fallback + online/offline
     * listeners. Sends through window.ZnodeBridge.onMuseWebEvent
     * when the bridge shim exists; native poll() covers pages
     * without a bridge (headless/silent) by reading the return
     * value. Snapshot = booleans/counts/hashes only.
     */
    public static final String OBSERVER_JS =
        "(function(){try{"
        + "if(location.protocol!=='https:'"
        + "||location.hostname!=='muse.ai')return '{}';"
        + "function cleanT(t){return String(t||'')"
        + ".replace(/\\s+/g,' ').trim();}"
        + "function hash(s){var h=2166136261;"
        + "for(var i=0;i<s.length;i++){h^=s.charCodeAt(i);"
        + "h=Math.imul(h,16777619);}"
        + "return ('0000000'+(h>>>0).toString(16)).slice(-8);}"
        + "function vis(e){if(!e)return false;"
        + "var r=e.getBoundingClientRect();"
        + "if(r.width<8||r.height<8)return false;"
        + "if(r.bottom<=0||r.top>=window.innerHeight)return false;"
        + "var st='';try{st=getComputedStyle(e).visibility;}"
        + "catch(x){}return st!=='hidden';}"
        + "function label(e){return cleanT("
        + "(e.getAttribute&&e.getAttribute('aria-label'))"
        + "||e.innerText||e.textContent||'').toLowerCase();}"
        + "function snapshot(){"
        + "var body=document.body?document.body.innerText:'';"
        + "var low=body.toLowerCase();"
        + "var composer=!!document.querySelector("
        + "'textarea,[contenteditable=\"true\"]');"
        + "var btns=document.querySelectorAll("
        + "'button,a,[role=\"button\"],[role=\"radio\"],"
        + "[role=\"option\"]');"
        + "var streaming=false,approval=false,downloads=0;"
        + "var optionBtns=0;"
        + "for(var i=0;i<btns.length&&i<900;i++){var b=btns[i];"
        + "if(!vis(b))continue;var lb=label(b);"
        + "if(lb==='stop'||lb==='stop generating'"
        + "||lb.indexOf('stop response')===0)streaming=true;"
        + "if(lb==='approve'||lb==='allow'||lb==='confirm'"
        + "||lb==='allow once'||lb==='approve once')approval=true;"
        + "if(/\\.(apk|pdf|zip|png|jpg|jpeg|txt|md|docx?|xlsx?)\\b/"
        + ".test(lb)||lb.indexOf('download')===0)downloads++;"
        + "if(b.getAttribute&&(b.getAttribute('role')==='radio'"
        + "||b.getAttribute('role')==='option'))optionBtns++;}"
        + "if(document.querySelector('[aria-busy=\"true\"]'))"
        + "streaming=true;"
        + "var approvalCtx=/permission|approval|approve|allow access/"
        + ".test(low);"
        + "approval=approval&&approvalCtx;"
        // Question card: dialog/alertdialog or a card asking with
        // >=2 visible option controls. Composer area excluded by
        // requiring the '?' inside the card, not the whole page.
        + "var question=false,qOpts=0;"
        + "var cards=document.querySelectorAll("
        + "'[role=\"dialog\"],[role=\"alertdialog\"],"
        + "[aria-modal=\"true\"]');"
        + "for(var c=0;c<cards.length;c++){var card=cards[c];"
        + "if(!vis(card))continue;"
        + "var ct=cleanT(card.innerText||'');"
        + "if(ct.length<8||ct.length>2400)continue;"
        + "var opts=card.querySelectorAll("
        + "'button,[role=\"radio\"],[role=\"option\"],label');"
        + "var visOpts=0;"
        + "for(var q=0;q<opts.length;q++)if(vis(opts[q]))visOpts++;"
        + "var asks=ct.indexOf('?')>=0"
        + "||/which|choose|select|prefer/i.test(ct);"
        + "if(asks&&visOpts>=2&&!approval){question=true;"
        + "qOpts=visOpts;break;}}"
        + "if(!question&&optionBtns>=2&&composer"
        + "&&/\\?\\s*$/.test(cleanT(body).slice(-400)))"
        + "{question=true;qOpts=optionBtns;}"
        + "var login=!composer&&(/log in|sign in|enter.*code|"
        + "verification code/.test(low));"
        + "var offline=(navigator&&navigator.onLine===false)"
        + "||/you are offline|no internet|connection lost/"
        + ".test(low);"
        + "var error=/something went wrong|failed to load|"
        + "server error/.test(low)&&!composer;"
        // Assistant structure: count + length/child signature hash.
        + "var asst=document.querySelectorAll("
        + "'[data-role=\"assistant\"],[aria-label*=\"Assistant\"],"
        + "[class*=\"assistant\"]');"
        + "var aCount=asst.length,aSig='';"
        + "if(aCount>0){var last=asst[aCount-1];"
        + "aSig=hash(aCount+'|'+cleanT(last.innerText||'').length"
        + "+'|'+(last.children?last.children.length:0));}"
        // Usage percent only when a weekly/usage context is shown.
        + "var usage=-1;"
        + "var um=low.match(/weekly[^%]{0,80}?(\\d{1,3})\\s*%/);"
        + "if(um)usage=parseInt(um[1],10);"
        + "if(usage<0||usage>100)usage=-1;"
        // Identity: top-center avatar/name structural hash.
        + "var idHash='';"
        + "var heads=document.querySelectorAll('header img,"
        + "header [role=\"img\"],[class*=\"avatar\"] img');"
        + "if(heads.length)idHash=hash('id|'+heads.length+'|'"
        + "+cleanT(document.title).length);"
        + "var path=location.pathname||'';"
        + "return {streaming:streaming,question:question,"
        + "questionOptions:qOpts,approval:approval,login:login,"
        + "offline:offline,error:error,composer:composer,"
        + "assistantCount:aCount,assistantHash:aSig,"
        + "usagePercent:usage,downloadCount:downloads,"
        + "identityHash:idHash,threadHash:hash(path),"
        + "source:'observer'};}"
        + "function send(){try{var s=snapshot();"
        + "window.__znodeMuseSnap=s;"
        + "if(window.ZnodeBridge"
        + "&&window.ZnodeBridge.onMuseWebEvent)"
        + "window.ZnodeBridge.onMuseWebEvent(JSON.stringify(s));"
        + "}catch(x){}}"
        + "if(!window.__znodeMuseEngine){"
        + "window.__znodeMuseEngine=1;"
        + "var pending=null;"
        + "var kick=function(){if(pending)return;"
        + "pending=setTimeout(function(){pending=null;send();},350);};"
        + "try{new MutationObserver(kick).observe("
        + "document.documentElement,"
        + "{childList:true,subtree:true,attributes:true,"
        + "attributeFilter:['aria-busy','aria-label','class']});}"
        + "catch(x){}"
        + "setInterval(send,4000);"
        + "window.addEventListener('online',send);"
        + "window.addEventListener('offline',send);"
        + "document.addEventListener('visibilitychange',send);"
        + "}"
        + "send();"
        + "return JSON.stringify(window.__znodeMuseSnap||{});"
        + "}catch(e){return '{}';}})()";

    /** Inject observer into a WebView (muse.ai pages only; the
     *  JS re-checks origin). Safe to call on every page finish /
     *  resume / warm adopt — idempotent per document. */
    public static void attach(WebView web) {
        if (web == null) return;
        try { web.evaluateJavascript(OBSERVER_JS, null); }
        catch (Throwable ignored) { }
    }

    /**
     * Polling fallback for bridge-less pages (headless team,
     * silent usage): evaluate the observer, parse the returned
     * snapshot, feed the state machine, notify on needs-you
     * edges. threadUrl is used only for tap routing, never logged.
     */
    public static void poll(WebView web, Context ctx, int slot,
            long generation, String agentName, String threadUrl,
            String source) {
        if (web == null || ctx == null) return;
        final Context app = ctx.getApplicationContext();
        try {
            web.evaluateJavascript(OBSERVER_JS, value -> {
                Snapshot s = parseSnapshot(value);
                if (s == null) return;
                if (source != null && !source.isEmpty())
                    s.source = source;
                List<Event> events = feed(slot, generation, s,
                    System.currentTimeMillis());
                for (Event e : events) {
                    if (!notifiable(e.type)) continue;
                    String teamId = TeamLinkStore.teamIdForUrl(
                        app, slot, threadUrl);
                    boolean same = Phase6.appForeground()
                        && Phase6.foregroundSlot() == slot;
                    notifyEvent(app, e, agentName, threadUrl,
                        teamId, Phase6.appForeground(), same);
                }
            });
        } catch (Throwable ignored) { }
    }

    public static Snapshot parseSnapshot(String jsValue) {
        try {
            if (jsValue == null || "null".equals(jsValue))
                return null;
            String s = jsValue;
            if (s.startsWith("\""))
                s = new JSONObject("{\"x\":" + s + "}").optString("x");
            if (s == null || s.isEmpty() || "{}".equals(s))
                return null;
            return Snapshot.fromJson(new JSONObject(s));
        } catch (Throwable t) { return null; }
    }

    /** Bridge entry (visible pages): JSON snapshot string in,
     *  events + notifications out. Caller supplies routing. */
    public static List<Event> onBridgeSnapshot(Context ctx, int slot,
            long generation, String json, String agentName,
            String threadUrl) {
        Snapshot s = null;
        try {
            if (json != null && !json.isEmpty())
                s = Snapshot.fromJson(new JSONObject(json));
        } catch (Throwable ignored) { }
        if (s == null) return new ArrayList<>();
        List<Event> events = feed(slot, generation, s,
            System.currentTimeMillis());
        if (ctx != null) {
            for (Event e : events) {
                if (!notifiable(e.type)) continue;
                String teamId = TeamLinkStore.teamIdForUrl(
                    ctx, slot, threadUrl);
                boolean same = Phase6.appForeground()
                    && Phase6.foregroundSlot() == slot;
                notifyEvent(ctx, e, agentName, threadUrl, teamId,
                    Phase6.appForeground(), same);
            }
        }
        return events;
    }

    // ---------- v57 silent-usage retry ladder (pure) ----------
    /**
     * Furi silent usage kept failing while javri captured. Ladder
     * per stage, by attempt number within that stage:
     *  1 native tap at located coords
     *  2 native tap offset (drawer/sheet animation may have moved
     *    the control; tap slightly inside the row)
     *  3 native swipe then re-locate (scroll proof first)
     *  4 JS tap fallback
     *  5 fail terminally (manual capture offered)
     * Drawer state must be PROVEN (drawer/sheet observed) before
     * Settings is tapped; sheet scroll must move scrollTop or the
     * swipe escalates instead of repeating a no-op.
     */
    public static String usageLadder(int attemptInStage) {
        switch (attemptInStage) {
            case 1: return "native-tap";
            case 2: return "native-tap-offset";
            case 3: return "swipe-relocate";
            case 4: return "js-tap";
            default: return "fail";
        }
    }
    /** Offset tap point: pull 12% toward viewport centre so an
     *  animating drawer row is still hit inside its bounds. */
    public static int offsetCoord(int coord, int viewPx) {
        if (coord < 0 || viewPx <= 0) return coord;
        int centre = viewPx / 2;
        return coord + (centre - coord) / 8;
    }
    /** Scroll proof: did the sheet/drawer actually move? */
    public static boolean scrollMoved(int beforeTop, int afterTop,
            int scrollHeight, int clientHeight) {
        if (afterTop > beforeTop) return true;
        // Already at the bottom counts as proven-scrollable.
        return scrollHeight > 0 && clientHeight > 0
            && afterTop + clientHeight >= scrollHeight - 16;
    }
    /** Settings may only be tapped when drawer or sheet state is
     *  observed — never blind into the chat behind. */
    public static boolean mayTapSettings(boolean drawer,
            boolean sheet) {
        return drawer || sheet;
    }

    /** Dry self-check: simulated DOM snapshot sequences. */
    public static boolean dryOk() {
        synchronized (MuseWebEngine.class) {
            STATES.clear();
            snapshots = deduped = staleDropped = emitted = 0;
        }
        long now = 1_000_000L;
        Snapshot base = new Snapshot();
        base.composer = true; base.assistantCount = 1;
        base.assistantHash = "aaaa1111"; base.threadHash = "bbbb2222";
        // Baseline: no events.
        if (!feed(91, 1, base, now).isEmpty()) return false;
        // Identical snapshot deduped.
        Snapshot same = new Snapshot();
        same.composer = true; same.assistantCount = 1;
        same.assistantHash = "aaaa1111"; same.threadHash = "bbbb2222";
        if (!feed(91, 1, same, now + 1000).isEmpty()) return false;
        // Streaming edge, then done edge.
        Snapshot stream = copy(base); stream.streaming = true;
        List<Event> e1 = feed(91, 1, stream, now + 2000);
        if (e1.size() != 1 || !EV_STREAMING.equals(e1.get(0).type))
            return false;
        Snapshot done = copy(base);
        done.assistantCount = 2; done.assistantHash = "cccc3333";
        List<Event> e2 = feed(91, 1, done, now + 3000);
        if (e2.size() != 1 || !EV_DONE.equals(e2.get(0).type))
            return false;
        // Question + approval edges (approval wins baseline rule
        // only at baseline; here both edges fire, deduped on repeat).
        Snapshot q = copy(done); q.question = true;
        q.questionOptions = 3;
        List<Event> e3 = feed(91, 1, q, now + 4000);
        if (e3.size() != 1 || !EV_QUESTION.equals(e3.get(0).type))
            return false;
        Snapshot qa = copy(q); qa.approval = true;
        List<Event> e4 = feed(91, 1, qa, now + 5000);
        if (e4.size() != 1 || !EV_APPROVAL.equals(e4.get(0).type))
            return false;
        // Stale generation dropped (swap safety).
        Snapshot stale = copy(qa); stale.login = true;
        if (!feed(91, 0, stale, now + 6000).isEmpty()) return false;
        // New generation = fresh baseline, waiting card surfaces.
        Snapshot fresh = copy(base); fresh.approval = true;
        List<Event> e5 = feed(91, 2, fresh, now + 7000);
        if (e5.size() != 1 || !EV_APPROVAL.equals(e5.get(0).type))
            return false;
        // Usage/download/identity/offline edges.
        Snapshot u = copy(fresh); u.approval = false;
        u.usagePercent = 42; u.downloadCount = 1;
        u.identityHash = "dddd4444";
        List<Event> e6 = feed(91, 2, u, now + 8000);
        boolean sawUsage = false;
        for (Event e : e6) if (EV_USAGE.equals(e.type)) sawUsage = true;
        if (!sawUsage) return false;
        Snapshot off = copy(u); off.offline = true;
        List<Event> e7 = feed(91, 2, off, now + 9000);
        if (e7.size() != 1 || !EV_OFFLINE.equals(e7.get(0).type))
            return false;
        // Notification policy.
        boolean policy = shouldNotify(EV_APPROVAL, false, false)
            && shouldNotify(EV_QUESTION, true, false)
            && !shouldNotify(EV_APPROVAL, true, true)
            && !shouldNotify(EV_DONE, true, false)
            && shouldNotify(EV_DONE, false, false)
            && !shouldNotify(EV_STREAMING, false, false)
            && !shouldNotify(EV_USAGE, false, false);
        // Ladder.
        boolean ladder = "native-tap".equals(usageLadder(1))
            && "native-tap-offset".equals(usageLadder(2))
            && "swipe-relocate".equals(usageLadder(3))
            && "js-tap".equals(usageLadder(4))
            && "fail".equals(usageLadder(9))
            && offsetCoord(100, 1080) > 100
            && scrollMoved(0, 300, 2000, 800)
            && scrollMoved(1200, 1200, 2000, 800)
            && !scrollMoved(0, 0, 2000, 800)
            && mayTapSettings(true, false)
            && !mayTapSettings(false, false);
        // Hash guard: page text cannot ride in.
        boolean hashGuard = Snapshot.safeHash("hello world!").isEmpty()
            && "abcd1234".equals(Snapshot.safeHash("ABCD1234"));
        boolean js = OBSERVER_JS.contains("MutationObserver")
            && OBSERVER_JS.contains("onMuseWebEvent")
            && OBSERVER_JS.contains("setInterval(send,4000)")
            && !OBSERVER_JS.contains("innerText.slice");
        synchronized (MuseWebEngine.class) {
            STATES.remove(91);
        }
        return policy && ladder && hashGuard && js;
    }
    private static Snapshot copy(Snapshot s) {
        Snapshot c = new Snapshot();
        c.streaming = s.streaming; c.question = s.question;
        c.approval = s.approval; c.login = s.login;
        c.offline = s.offline; c.error = s.error;
        c.composer = s.composer;
        c.assistantCount = s.assistantCount;
        c.usagePercent = s.usagePercent;
        c.downloadCount = s.downloadCount;
        c.questionOptions = s.questionOptions;
        c.assistantHash = s.assistantHash;
        c.identityHash = s.identityHash;
        c.threadHash = s.threadHash;
        c.source = s.source;
        return c;
    }
}
