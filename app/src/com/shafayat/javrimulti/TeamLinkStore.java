package com.shafayat.javrimulti;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * v21 dedicated team-session links, shared across processes by file
 * (team/links.json): {links:[{teamId,slot,url,name,source,ts,
 * charterSent}]}. A team message is only ever delivered into the
 * linked session for that team+agent, verified by URL match before
 * sending — never into whatever 1-1 chat happens to be open.
 * Full URLs live only in this app-private file; diagnostics get the
 * redacted path shape.
 */
public final class TeamLinkStore {
    private TeamLinkStore() { }

    public static File file(Context ctx) {
        File d = new File(ctx.getFilesDir(), "team");
        if (!d.exists()) d.mkdirs();
        return new File(d, "links.json");
    }

    private static JSONObject load(Context ctx) {
        try {
            String t = TeamStore.readFile(file(ctx));
            if (t != null && !t.trim().isEmpty()) return new JSONObject(t);
        } catch (Throwable ignored) { }
        return new JSONObject();
    }

    private static synchronized void save(Context ctx, JSONObject root) {
        TeamStore.writeFile(file(ctx), root.toString());
    }

    /** Link for team+slot, or null. Falls back to a probe-created
     *  session whose probe name matches the team name (adopted). */
    public static JSONObject get(Context ctx, String teamId, int slot,
                                 String teamName) {
        JSONArray a = load(ctx).optJSONArray("links");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject l = a.optJSONObject(i);
                if (l != null && teamId != null
                        && teamId.equals(l.optString("teamId"))
                        && l.optInt("slot") == slot
                        && isSessionUrl(l.optString("url"))) return l;
            }
        }
        // Probe adoption: probe saved linkN.json with the test name;
        // if a team now exists with that exact name, it is theirs.
        try {
            JSONObject p = ProbeStore.readJson(ProbeStore.linkFile(ctx, slot));
            if (p != null && teamName != null
                    && teamName.trim().equalsIgnoreCase(
                        p.optString("name", "").trim())
                    && isSessionUrl(p.optString("url"))) {
                JSONObject l = new JSONObject();
                l.put("teamId", teamId);
                l.put("slot", slot);
                l.put("url", p.optString("url"));
                l.put("name", teamName);
                l.put("source", "probe");
                l.put("ts", p.optLong("ts", System.currentTimeMillis()));
                // Probe charter was a test line, not the team charter.
                l.put("charterSent", false);
                put(ctx, l);
                return l;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    public static synchronized void put(Context ctx, JSONObject link) {
        try {
            JSONObject root = load(ctx);
            JSONArray a = root.optJSONArray("links");
            if (a == null) a = new JSONArray();
            JSONArray kept = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject l = a.optJSONObject(i);
                if (l == null) continue;
                if (link.optString("teamId").equals(l.optString("teamId"))
                        && link.optInt("slot") == l.optInt("slot")) continue;
                kept.put(l);
            }
            kept.put(link);
            root.put("links", kept);
            save(ctx, root);
        } catch (Throwable ignored) { }
    }

    public static synchronized void remove(Context ctx, String teamId, int slot) {
        try {
            JSONObject root = load(ctx);
            JSONArray a = root.optJSONArray("links");
            JSONArray kept = new JSONArray();
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject l = a.optJSONObject(i);
                    if (l == null) continue;
                    if (teamId != null && teamId.equals(l.optString("teamId"))
                            && l.optInt("slot") == slot) continue;
                    kept.put(l);
                }
            }
            root.put("links", kept);
            save(ctx, root);
        } catch (Throwable ignored) { }
    }

    public static void setCharterSent(Context ctx, String teamId, int slot,
                                      String teamName) {
        JSONObject l = get(ctx, teamId, slot, teamName);
        if (l == null) return;
        try { l.put("charterSent", true); } catch (Throwable ignored) { }
        put(ctx, l);
    }

    /** Fresh side chat before its first message: /thread/new.
     *  Identity is provisional until the URL matures to /thread/{id}. */
    public static boolean isNewSessionUrl(String url) {
        if (url == null) return false;
        try {
            List<String> segs = Uri.parse(url).getPathSegments();
            return segs != null && segs.size() >= 2
                && "new".equalsIgnoreCase(segs.get(segs.size() - 1));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Concrete session URL (real id, not /thread/new). */
    public static boolean isConcreteSessionUrl(String url) {
        return isSessionUrl(url) && !isNewSessionUrl(url);
    }

    /**
     * v25 link maturation: a link saved as /thread/new becomes the
     * real /thread/{id} after the first message lands. Updates the
     * stored link in place (charter flag preserved). Returns true
     * when the stored URL actually changed. Caller logs
     * "team-link matured" with redacted path shapes only.
     */
    public static synchronized boolean mature(Context ctx, String teamId,
                                              int slot, String teamName,
                                              String newUrl) {
        if (!isConcreteSessionUrl(newUrl)) return false;
        JSONObject l = get(ctx, teamId, slot, teamName);
        if (l == null) return false;
        String old = l.optString("url", "");
        if (normalize(old).equals(normalize(newUrl))) return false;
        try {
            l.put("url", newUrl);
            l.put("maturedTs", System.currentTimeMillis());
        } catch (Throwable ignored) { }
        put(ctx, l);
        return true;
    }

    /** A linkable dedicated session: real muse.ai page with a
     *  session identity in the path — never home/login/generic. */
    public static boolean isSessionUrl(String url) {
        if (!SlotStore.isRestorableUrl(url)) return false;
        try {
            List<String> segs = Uri.parse(url).getPathSegments();
            if (segs == null || segs.isEmpty()) return false;
            if (segs.size() == 1) {
                String s = segs.get(0).toLowerCase(Locale.ROOT);
                return !(s.equals("chat") || s.equals("chats")
                    || s.equals("new") || s.equals("home")
                    || s.equals("session") || s.equals("sessions")
                    || s.equals("settings") || s.equals("feed")
                    || s.equals("goals") || s.equals("ideas")
                    || s.equals("library") || s.equals("tasks"));
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String normalize(String url) {
        if (url == null) return "";
        try {
            Uri u = Uri.parse(url);
            String path = u.getPath() == null ? "" : u.getPath();
            while (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return (u.getScheme() == null ? "https" : u.getScheme())
                + "://" + (u.getHost() == null ? "" : u.getHost()) + path;
        } catch (Throwable t) {
            return url;
        }
    }
}
