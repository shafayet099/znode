package com.shafayat.javrimulti;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

/** v34 Phase 2: multi-profile engine state.
 *
 *  Honest migration rule: AndroidX WebKit profiles live in the main
 *  process WebView storage; legacy slot logins live in per-process
 *  data-directory suffixes (slot1..slot6). Profiles CANNOT read the
 *  legacy cookies, so each slot needs a one-time sign-in inside its
 *  profile ("migrate"). Legacy slots are never wiped or touched by
 *  migration — 1-1 chat, downloads and usage keep using them in v34.
 *  Team delivery uses headless profiles only when every member of the
 *  round is migrated; otherwise the whole round uses the legacy
 *  slot-screen path with a plain status line. */
public final class EngineProfiles {
    private EngineProfiles() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("znode_engine", Context.MODE_PRIVATE);
    }

    public static boolean supported() {
        try {
            return WebViewFeature.isFeatureSupported(
                WebViewFeature.MULTI_PROFILE);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Engine on/off (dev toggle). Default ON for team delivery when
     *  migrated; turning off forces the legacy path everywhere. */
    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("enabled", true);
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("enabled", on).apply();
        Diagnostics.log("engine headless " + (on ? "enabled" : "disabled"));
    }

    /** v37 fail-closed profile gate. Returns null on success, else a
     *  plain-words reason. NEVER leaves the WebView on the shared/
     *  default profile: unsupported WebView, a setProfile throw, or a
     *  readback that does not match the expected profile all abort,
     *  so a sign-in or team send can never land in the wrong (shared)
     *  account storage. Caller must not load any page on failure.
     *  Diagnostics carry a code only, never page/account data. */
    public static String applyProfile(android.webkit.WebView web,
                                      Context ctx, int slot) {
        String want = profileName(ctx, slot);
        if (!supported()) {
            Diagnostics.log("engine profile slot" + slot
                + " code=multi-profile-unsupported");
            return "This phone's WebView does not support separate "
                + "profiles, so znode will not sign in or send here "
                + "(it would mix accounts). Team chat keeps using "
                + "the old slot screens.";
        }
        try {
            WebViewCompat.setProfile(web, want);
            Profile got = WebViewCompat.getProfile(web);
            String readback = got == null ? null : got.getName();
            if (!want.equals(readback)) {
                Diagnostics.log("engine profile slot" + slot
                    + " code=profile-readback-mismatch");
                return "znode could not confirm this agent's separate "
                    + "profile, so nothing was loaded or sent. "
                    + "Try again; if it keeps happening, restart "
                    + "the app.";
            }
            return null;
        } catch (Throwable t) {
            Diagnostics.log("engine profile slot" + slot
                + " code=profile-apply-failed");
            return "znode could not open this agent's separate "
                + "profile, so nothing was loaded or sent.";
        }
    }

    /** Readback-only re-check (e.g. before marking migrated). */
    public static boolean profileReadbackOk(android.webkit.WebView web,
                                            Context ctx, int slot) {
        try {
            if (!supported() || web == null) return false;
            Profile got = WebViewCompat.getProfile(web);
            return got != null
                && profileName(ctx, slot).equals(got.getName());
        } catch (Throwable t) { return false; }
    }

    // ---- v37 navigation allowlist (shared by slot/popup/profile/
    // headless). Only muse.ai (+subdomains) and the known Google
    // sign-in host stay inside a znode WebView; everything else is
    // handed to the system browser by visible screens, or blocked
    // outright in the headless engine. Dangerous schemes never load.
    public enum Nav { ALLOW, EXTERNAL, BLOCK }
    public static Nav navDecision(String url, boolean mainFrame) {
        if (url == null || url.isEmpty()) return Nav.BLOCK;
        java.net.URI u;
        try { u = new java.net.URI(url.trim()); }
        catch (Throwable e) { return Nav.BLOCK; }
        String scheme = u.getScheme() == null ? ""
            : u.getScheme().toLowerCase(java.util.Locale.ROOT);
        String host = u.getHost() == null ? ""
            : u.getHost().toLowerCase(java.util.Locale.ROOT);
        if (!mainFrame) {
            // Subframes: web content only, never local/intent schemes.
            return (scheme.equals("https") || scheme.equals("http")
                    || scheme.equals("about") || scheme.equals("blob")
                    || scheme.equals("data"))
                ? Nav.ALLOW : Nav.BLOCK;
        }
        if (scheme.equals("about")) return Nav.ALLOW; // about:blank
        if (scheme.equals("mailto") || scheme.equals("tel")
                || scheme.equals("sms")) return Nav.EXTERNAL;
        if (scheme.equals("https")) {
            if (host.equals("muse.ai") || host.endsWith(".muse.ai")
                    || host.equals("accounts.google.com"))
                return Nav.ALLOW;
            return Nav.EXTERNAL;
        }
        if (scheme.equals("http")) {
            // Never cleartext inside znode (usesCleartextTraffic=
            // false too); visible screens hand it to the browser.
            return Nav.EXTERNAL;
        }
        // intent:, file:, data:, javascript:, blob:, content:, ...
        return Nav.BLOCK;
    }
    public static boolean isMuseHttps(String url) {
        try {
            java.net.URI u = new java.net.URI(url.trim());
            String host = u.getHost() == null ? ""
                : u.getHost().toLowerCase(java.util.Locale.ROOT);
            return "https".equalsIgnoreCase(u.getScheme())
                && (host.equals("muse.ai")
                    || host.endsWith(".muse.ai"));
        } catch (Throwable e) { return false; }
    }

    /** Cookies for an https download from this slot's profile
     *  (never the shared/default profile). "" when unavailable. */
    public static String cookieFor(Context ctx, int slot, String url) {
        try {
            if (!supported() || url == null) return "";
            Profile prof = ProfileStore.getInstance()
                .getProfile(profileName(ctx, slot));
            if (prof == null) return "";
            String c = prof.getCookieManager().getCookie(url);
            return c == null ? "" : c;
        } catch (Throwable t) { return ""; }
    }

    public static String profileName(int slot) { return "slot" + slot; }

    /** v35 identity guard: slot -> profile mapping is swappable, so a
     *  javri/furi login swap is fixed by exchanging assignments —
     *  no re-login, no data moved. Default slotN. */
    public static String profileName(Context ctx, int slot) {
        return prefs(ctx).getString("profileFor" + slot, "slot" + slot);
    }

    // ---- detected identity (name scraped at migration Done) ----
    public static String detectedName(Context ctx, int slot) {
        return prefs(ctx).getString("detected" + slot, "");
    }
    public static void setDetectedName(Context ctx, int slot, String name) {
        prefs(ctx).edit().putString("detected" + slot,
            name == null ? "" : name.trim()).apply();
        Diagnostics.log("engine identity slot" + slot + " detected="
            + (name == null || name.trim().isEmpty() ? "unknown"
               : name.trim()));
    }
    /** User explicitly chose "Use anyway" for a known mismatch. */
    public static boolean mismatchOverridden(Context ctx, int slot) {
        return prefs(ctx).getBoolean("override" + slot, false);
    }
    public static void setMismatchOverridden(Context ctx, int slot,
                                             boolean on) {
        prefs(ctx).edit().putBoolean("override" + slot, on).apply();
    }

    public static String normalizeName(String n) {
        if (n == null) return "";
        return n.trim().toLowerCase(java.util.Locale.ROOT)
            .replaceAll("\\s+", " ")
            .replaceAll("[.!?,;:]+$", "").trim();
    }
    public static boolean namesMatch(String a, String b) {
        String x = normalizeName(a), y = normalizeName(b);
        return !x.isEmpty() && x.equals(y);
    }
    public enum Identity { UNKNOWN, MATCH, MISMATCH }
    public static Identity identityState(String expected, String detected) {
        if (normalizeName(detected).isEmpty()
                || normalizeName(expected).isEmpty())
            return Identity.UNKNOWN;
        return namesMatch(expected, detected)
            ? Identity.MATCH : Identity.MISMATCH;
    }
    /** Known, non-overridden mismatch for a migrated slot. */
    public static boolean identityMismatch(Context ctx, int slot,
                                           String expected) {
        return migrated(ctx, slot) && !mismatchOverridden(ctx, slot)
            && identityState(expected, detectedName(ctx, slot))
                == Identity.MISMATCH;
    }

    /** Exchange two slots' profile assignments + migrated/detected
     *  state. Logins themselves stay where they are. */
    public static void swapProfiles(Context ctx, int a, int b) {
        if (a == b) return;
        SharedPreferences p = prefs(ctx);
        String pa = profileName(ctx, a), pb = profileName(ctx, b);
        boolean ma = migrated(ctx, a), mb = migrated(ctx, b);
        String da = detectedName(ctx, a), db = detectedName(ctx, b);
        p.edit()
            .putString("profileFor" + a, pb)
            .putString("profileFor" + b, pa)
            .putBoolean("migrated" + a, mb)
            .putBoolean("migrated" + b, ma)
            .putString("detected" + a, db)
            .putString("detected" + b, da)
            .putBoolean("override" + a, false)
            .putBoolean("override" + b, false)
            .apply();
        // v47 account generation: dependents of the old assignment
        // (team links, usage, restore URL) must not describe the
        // swapped account. Links cleared (auto-setup recreates),
        // usage swapped with the accounts, generation bumped.
        bumpGeneration(ctx, a); bumpGeneration(ctx, b);
        try { TeamLinkStore.removeSlot(ctx, a); } catch (Throwable ignored) { }
        try { TeamLinkStore.removeSlot(ctx, b); } catch (Throwable ignored) { }
        try { UsageStore.swapSlots(ctx, a, b); } catch (Throwable ignored) { }
        clearAgentUrl(ctx, a); clearAgentUrl(ctx, b);
        Diagnostics.log("engine profiles swapped slot" + a
            + " <-> slot" + b);
    }

    /** Clear one profile's cookies/storage (ProfileStore delete).
     *  Legacy slot login untouched. Returns delete result; state is
     *  cleared either way so the user can sign in fresh. */
    public static boolean resetProfile(Context ctx, int slot) {
        boolean deleted = false;
        String profile = profileName(ctx, slot);
        try {
            if (supported())
                deleted = ProfileStore.getInstance()
                    .deleteProfile(profile);
        } catch (Throwable t) {
            Diagnostics.log("engine profile reset slot" + slot
                + " failed: " + t);
        }
        prefs(ctx).edit()
            .putBoolean("migrated" + slot, false)
            .putString("detected" + slot, "")
            .putBoolean("override" + slot, false)
            .apply();
        bumpGeneration(ctx, slot);
        try { TeamLinkStore.removeSlot(ctx, slot); } catch (Throwable ignored) { }
        try { UsageStore.clearSlot(ctx, slot); } catch (Throwable ignored) { }
        clearAgentUrl(ctx, slot);
        Diagnostics.log("engine profile reset slot" + slot
            + " profile=" + profile + " deleted=" + deleted);
        return deleted;
    }

    /** Name scrape for migration Done: same top-center avatar/name
     *  geometry as the slot identity grab, name only. Returns
     *  {"name":"..."} or empty name when not found (unknown). */
    public static final String NAME_SCRAPE_JS =
        "(function(){try{"
        + "var W=window.innerWidth;"
        + "var BAD={'idle':1,'working':1,'thinking':1,'warming up':1,'online':1,'offline':1,'muse':1,'message':1,'send':1,'stop':1,'home':1,'goals':1,'feed':1,'settings':1,'log in':1,'sign in':1,'login':1,'sign up':1,'loading':1,'typing':1,'active':1,'away':1,'busy':1,'ready':1,'connected':1,'new chat':1,'chats':1,'spaces':1,'library':1,'tasks':1,'ideas':1,'search':1,'profile':1,'account':1,'menu':1,'close':1,'back':1,'cancel':1,'save':1,'edit':1,'share':1,'copy':1,'retry':1,'error':1,'unknown':1,'agent':1,'assistant':1,'you':1,'me':1,'user':1,'owner':1};"
        + "function reject(t){var low=t.toLowerCase();"
        + "if(BAD[low])return true;"
        + "if(low.indexOf('warming up')>=0||low.indexOf('is working')>=0||low.indexOf('is thinking')>=0||low.indexOf('is typing')>=0)return true;"
        + "if(t.length>30||/[.!?;:,]/.test(t)||/^\\d+$/.test(t))return true;"
        + "if(t.split(/\\s+/).length>4)return true;return false;}"
        + "function nameNear(r){var best='',bestScore=-1e9;"
        + "var els=document.querySelectorAll('div,span,p,h1,h2,h3');"
        + "for(var i=0;i<els.length;i++){var e=els[i];"
        + "if(e.children.length>0)continue;"
        + "var t=(e.innerText||e.textContent||'').trim();"
        + "if(t.length<1||t.length>40||reject(t))continue;"
        + "var er=e.getBoundingClientRect();"
        + "if(er.width<8||er.height<8||er.height>48)continue;"
        + "var cx=er.left+er.width/2,acx=r.left+r.width/2;"
        + "var dy=er.top-r.bottom;"
        + "if(dy<-28||dy>84)continue;"
        + "if(Math.abs(cx-acx)>Math.max(100,r.width*1.2))continue;"
        + "var d=Math.abs(dy)+Math.abs(cx-acx);"
        + "var fs=14;try{fs=parseFloat(getComputedStyle(e).fontSize)||14;}catch(x){}"
        + "var sc=60-d/3+(t.split(/\\s+/).length===1?10:0)+(fs>=12&&fs<=24?8:0);"
        + "if(sc>bestScore){bestScore=sc;best=t;}}"
        + "return best;}"
        + "var best=null,bestScore=-1;"
        + "var list=document.querySelectorAll('video,canvas,img');"
        + "for(var i=0;i<list.length;i++){var el=list[i];"
        + "var r=el.getBoundingClientRect();"
        + "if(r.width<32||r.height<32||r.width>190||r.height>190)continue;"
        + "if(Math.abs(r.width-r.height)>r.width*0.35)continue;"
        + "var cx=r.left+r.width/2;"
        + "if(cx<W*0.3||cx>W*0.7||r.top>230||r.bottom<0)continue;"
        + "var sc=30-Math.abs(cx-W/2)/8+Math.max(0,20-r.top/11);"
        + "if(sc>bestScore){bestScore=sc;best=r;}}"
        + "var name=best?nameNear(best):'';"
        + "if(!name)name=nameNear({left:W/2-40,top:36,width:80,height:80,bottom:116});"
        + "return JSON.stringify({name:name||''});"
        + "}catch(e){return JSON.stringify({name:''});}})()";

    public static boolean migrated(Context ctx, int slot) {
        return prefs(ctx).getBoolean("migrated" + slot, false);
    }

    public static void setMigrated(Context ctx, int slot, boolean done) {
        prefs(ctx).edit().putBoolean("migrated" + slot, done).apply();
        Diagnostics.log("engine slot" + slot + " migrated=" + done);
    }

    public static int migratedCount(Context ctx) {
        int n = 0;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++)
            if (migrated(ctx, s)) n++;
        return n;
    }

    /** Headless may run a round only if supported, enabled, and every
     *  member in the round is migrated. Mixed rounds stay legacy so a
     *  round never half-jumps screens. */
    /** v47 single-agent headless (usage coordinator / agent screen). */
    public static boolean canRunHeadlessSlot(Context ctx, int slot) {
        return enabled(ctx) && supported() && migrated(ctx, slot);
    }

    public static boolean canRunHeadless(Context ctx,
                                         java.util.List<Integer> queue) {
        if (!enabled(ctx) || !supported() || queue == null
                || queue.isEmpty()) return false;
        for (int s : queue) if (!migrated(ctx, s)) return false;
        return true;
    }


    // ---- v47 account generation + per-agent restore URL ----
    public static long generation(Context ctx, int slot) {
        return prefs(ctx).getLong("gen" + slot, 0L);
    }
    public static void bumpGeneration(Context ctx, int slot) {
        prefs(ctx).edit().putLong("gen" + slot,
            generation(ctx, slot) + 1).apply();
    }
    /** Last manual URL in the profile agent screen (separate from
     *  the legacy slot restore file: different login, different
     *  session). Only restorable Muse URLs are kept. */
    public static String agentUrl(Context ctx, int slot) {
        String u = prefs(ctx).getString("agentUrl" + slot, "");
        return SlotStore.isRestorableUrl(u) ? u : "";
    }
    public static void setAgentUrl(Context ctx, int slot, String url) {
        if (!SlotStore.isRestorableUrl(url)) return;
        prefs(ctx).edit().putString("agentUrl" + slot, url).apply();
    }
    public static void clearAgentUrl(Context ctx, int slot) {
        prefs(ctx).edit().remove("agentUrl" + slot).apply();
    }

    public static String statusLine(Context ctx) {
        if (!supported()) {
            return "This phone's WebView does not support separate "
                + "profiles, so team chat keeps using the old slot "
                + "screens. Nothing is broken — it just jumps screens.";
        }
        int n = migratedCount(ctx);
        return n + " of " + SlotStore.SLOT_COUNT + " agents migrated. "
            + "Migrated agents reply inside the team room without "
            + "screen jumping (parallel, max 2 at once). Each agent "
            + "signs in once here; old slot logins, teams and settings "
            + "are kept untouched.";
    }
}
