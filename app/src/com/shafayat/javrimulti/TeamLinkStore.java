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

    /** Null = file exists but is unreadable/corrupt. Callers that
     *  mutate must refuse to overwrite it with a partial list
     *  (v30, same rule Downloads metadata got in v27). */
    private static JSONObject load(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.exists() || f.length() == 0) return new JSONObject();
            String t = TeamStore.readFile(f);
            if (t == null || t.trim().isEmpty()) return null;
            return new JSONObject(t);
        } catch (Throwable ignored) { }
        return null;
    }

    private interface Mutator {
        void apply(JSONArray kept) throws Exception;
    }

    /** v30: load-modify-save under a cross-process file lock (same
     *  pattern as Downloads/UsageStore). Two slot processes linking
     *  at once used to race and silently drop one link. */
    private static synchronized void mutate(Context ctx, Mutator m) {
        File lockFile = new File(file(ctx).getParentFile(), "links.lock");
        try (java.io.FileOutputStream fos =
                 new java.io.FileOutputStream(lockFile, true);
             java.nio.channels.FileChannel ch = fos.getChannel();
             java.nio.channels.FileLock lock = ch.lock()) {
            JSONObject root = load(ctx);
            if (root == null) {
                Diagnostics.log("team links unreadable; mutation skipped");
                return;
            }
            JSONArray kept = new JSONArray();
            JSONArray a = root.optJSONArray("links");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject l = a.optJSONObject(i);
                    if (l != null) kept.put(l);
                }
            }
            m.apply(kept);
            root.put("links", kept);
            TeamStore.writeFile(file(ctx), root.toString());
        } catch (Throwable t) {
            Diagnostics.log("team links mutate failed: " + t);
        }
    }

    /** Link for team+slot, or null. Falls back to a probe-created
     *  session whose probe name matches the team name (adopted). */
    public static JSONObject get(Context ctx, String teamId, int slot,
                                 String teamName) {
        JSONObject root = load(ctx);
        JSONArray a = root == null ? null : root.optJSONArray("links");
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

    public static void put(Context ctx, JSONObject link) {
        mutate(ctx, kept -> {
            for (int i = kept.length() - 1; i >= 0; i--) {
                JSONObject l = kept.optJSONObject(i);
                if (l != null
                        && link.optString("teamId")
                            .equals(l.optString("teamId"))
                        && link.optInt("slot") == l.optInt("slot")) {
                    kept.remove(i);
                }
            }
            kept.put(link);
        });
    }

    public static void remove(Context ctx, String teamId, int slot) {
        mutate(ctx, kept -> {
            for (int i = kept.length() - 1; i >= 0; i--) {
                JSONObject l = kept.optJSONObject(i);
                if (l != null && teamId != null
                        && teamId.equals(l.optString("teamId"))
                        && l.optInt("slot") == slot) {
                    kept.remove(i);
                }
            }
        });
    }

    /** v30: team deleted — drop all of its links. */
    public static void removeTeam(Context ctx, String teamId) {
        if (teamId == null) return;
        mutate(ctx, kept -> {
            for (int i = kept.length() - 1; i >= 0; i--) {
                JSONObject l = kept.optJSONObject(i);
                if (l != null && teamId.equals(l.optString("teamId"))) {
                    kept.remove(i);
                }
            }
        });
    }

    /** v30: slot reset — drop every link that pointed into the
     *  wiped login, so team messages cannot land in a different
     *  account that later logs into this slot. */
    public static void removeSlot(Context ctx, int slot) {
        mutate(ctx, kept -> {
            for (int i = kept.length() - 1; i >= 0; i--) {
                JSONObject l = kept.optJSONObject(i);
                if (l != null && l.optInt("slot") == slot) {
                    kept.remove(i);
                }
            }
        });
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
        if (!isSessionUrl(url)) return false;
        try {
            String path = Uri.parse(url).getPath();
            return "/thread/new".equalsIgnoreCase(
                path == null ? "" : path);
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

    /** A linkable dedicated session: strict muse.ai
     *  /thread/<id|new> only (v37). Main (muse.ai/), /chat/*,
     *  /thread with no id, and every non-thread path are NOT
     *  team sessions — a stored link like that is invalid and
     *  must be cleared/repaired via auto-setup, never loaded,
     *  sent into, or extracted from. */
    public static boolean isSessionUrl(String url) {
        return ReplyExtractor.isTeamSessionUrl(url);
    }

    /** Clear a stored link whose URL is not a real /thread/*
     *  session (main/non-thread). Returns true when one was
     *  cleared, so the caller repairs via auto-setup fresh
     *  side chat and saves the real thread id on success. */
    public static boolean clearInvalid(Context ctx, String teamId,
                                       int slot) {
        JSONObject root = load(ctx);
        JSONArray a = root == null ? null : root.optJSONArray("links");
        if (a == null) return false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject l = a.optJSONObject(i);
            if (l != null && teamId != null
                    && teamId.equals(l.optString("teamId"))
                    && l.optInt("slot") == slot
                    && !isSessionUrl(l.optString("url"))) {
                remove(ctx, teamId, slot);
                Diagnostics.log("team-link cleared-invalid slot"
                    + slot + " code=link-not-thread");
                return true;
            }
        }
        return false;
    }

    /** v40 upgrade cleanup: drop every stored link that is not
     *  a real /thread/* session (main/non-thread). Such links
     *  can never be used; the next round repairs via fresh
     *  side chat. Returns how many were cleared. */
    public static int purgeInvalid(Context ctx) {
        final int[] cleared = {0};
        mutate(ctx, kept -> {
            for (int i = kept.length() - 1; i >= 0; i--) {
                JSONObject l = kept.optJSONObject(i);
                if (l != null && !isSessionUrl(l.optString("url"))) {
                    kept.remove(i);
                    cleared[0]++;
                }
            }
        });
        if (cleared[0] > 0) {
            Diagnostics.log("team-link purge-invalid count="
                + cleared[0] + " code=link-not-thread");
        }
        return cleared[0];
    }

    /** v57: team that owns this exact thread URL for this slot,
     *  or "" — notification tap routing (exact team session). */
    public static String teamIdForUrl(Context ctx, int slot,
                                      String url) {
        if (ctx == null || url == null || !isSessionUrl(url))
            return "";
        JSONObject root = load(ctx);
        JSONArray a = root == null ? null : root.optJSONArray("links");
        if (a == null) return "";
        String want = normalize(url);
        for (int i = 0; i < a.length(); i++) {
            JSONObject l = a.optJSONObject(i);
            if (l != null && l.optInt("slot") == slot
                    && want.equals(normalize(l.optString("url"))))
                return l.optString("teamId", "");
        }
        return "";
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
