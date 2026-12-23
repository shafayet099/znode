package com.shafayat.javrimulti;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * v42 backup / export / import. Exports teams, tasks, timelines and
 * plain settings ONLY — never passwords, logins, cookies, session
 * links, tokens or keystore material. Import merges: existing teams
 * are kept, imported teams get fresh ids on conflict, nothing is
 * overwritten or wiped.
 */
public final class BackupData {
    private BackupData() { }

    public static final String FORMAT = "znode-backup";
    public static final int FORMAT_VERSION = 1;

    // v43: tokenised key matching. The v42 substring scan flagged
    // ordinary words ("password" in the backup note / timeline
    // text) as secrets, so the dry check failed on a clean export.
    // Keys are matched by word tokens; values are redacted only
    // when they actually look like a secret (assignment, bearer,
    // thread/session link, secret query param).
    private static final java.util.Set<String> SECRET_TOKENS =
        new java.util.HashSet<>(java.util.Arrays.asList(
            "password", "passwd", "pwd", "cookie", "cookies", "token",
            "secret", "session", "keystore", "authorization", "auth",
            "credential", "credentials", "pendingjob", "uri", "path",
            "bearer", "otp", "apikey", "privatekey", "threadid",
            "chatid", "verificationcode", "refreshtoken",
            "accesstoken", "setcookie"));
    private static final java.util.Set<String> SECRET_COMPOUNDS =
        new java.util.HashSet<>(java.util.Arrays.asList(
            "sessionurl", "sessionlink", "threadurl", "chaturl",
            "loginurl", "authheader", "cookieheader"));

    /** Pure: true if a JSON key looks secret-bearing (never exported). */
    private static final java.util.Set<String> SAFE_KEYS =
        new java.util.HashSet<>(java.util.Arrays.asList(
            "restorelastsession", "author", "authority"));

    public static boolean isSecretKey(String key) {
        if (key == null) return true;
        if (SAFE_KEYS.contains(key.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]", ""))) return false;
        String spaced = key.replaceAll("([a-z0-9])([A-Z])", "$1 $2")
            .toLowerCase(java.util.Locale.ROOT);
        String joined = spaced.replaceAll("[^a-z0-9]", "");
        if (SECRET_COMPOUNDS.contains(joined)
                || SECRET_TOKENS.contains(joined)) return true;
        for (String tok : spaced.split("[^a-z0-9]+")) {
            if (SECRET_TOKENS.contains(tok)) return true;
        }
        // "url"/"link" alone or as a suffix token carry session
        // links in this app (team link store); drop them.
        return joined.equals("url") || joined.equals("link")
            || joined.endsWith("url") || joined.endsWith("link");
    }

    private static final java.util.regex.Pattern SECRET_VALUE =
        java.util.regex.Pattern.compile(
            "(?i)(bearer\\s+[A-Za-z0-9._~+/=-]{8,}"
            + "|(?:password|passwd|cookie|token|secret|api[_-]?key"
            + "|authorization|otp|verification code)\\s*[:=]\\s*\\S+"
            + "|muse\\.ai/thread/[A-Za-z0-9-]+"
            + "|[?&](?:token|auth|key|secret|code)=[^&\\s]+)");

    /** Pure: redact secret-looking values inside free text. Ordinary
     *  mentions ("no passwords in this backup") stay untouched. */
    public static String redactSecretValues(String text) {
        if (text == null) return null;
        return SECRET_VALUE.matcher(text)
            .replaceAll("[removed from backup]");
    }

    /** Pure: structured secret scan — secret key anywhere, or a
     *  secret-looking value. Word mentions alone do not count. */
    public static boolean containsSecrets(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (isSecretKey(k)) return true;
                if (containsSecrets(o.opt(k))) return true;
            }
            return false;
        }
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                if (containsSecrets(a.opt(i))) return true;
            }
            return false;
        }
        if (node instanceof String) {
            return SECRET_VALUE.matcher((String) node).find();
        }
        return false;
    }

    /** Pure: deep-copy JSON dropping secret keys, redacting
     *  secret-looking string values at any depth. */
    public static Object stripSecrets(Object node) {
        try {
            if (node instanceof JSONObject) {
                JSONObject in = (JSONObject) node;
                JSONObject out = new JSONObject();
                java.util.Iterator<String> it = in.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (isSecretKey(k)) continue;
                    out.put(k, stripSecrets(in.opt(k)));
                }
                return out;
            }
            if (node instanceof JSONArray) {
                JSONArray in = (JSONArray) node;
                JSONArray out = new JSONArray();
                for (int i = 0; i < in.length(); i++) {
                    out.put(stripSecrets(in.opt(i)));
                }
                return out;
            }
            if (node instanceof String) {
                return redactSecretValues((String) node);
            }
        } catch (Throwable ignored) { }
        return node;
    }

    public static JSONObject buildExport(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            TeamStore teams = new TeamStore(ctx);
            SlotStore slots = new SlotStore(ctx);
            out.put("format", FORMAT);
            out.put("formatVersion", FORMAT_VERSION);
            out.put("exportedAt", System.currentTimeMillis());
            out.put("appVersion", UpdateCheck.currentVersion(ctx));
            JSONObject settings = new JSONObject();
            settings.put("ownerName", slots.ownerName());
            settings.put("showUsageRings", UsageStore.showRings(ctx));
            settings.put("restoreLastSession", slots.restoreLastSession());
            out.put("settings", settings);
            JSONArray agents = new JSONArray();
            for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                if (!slots.isNamedAgent(s)) continue;
                JSONObject a = new JSONObject();
                a.put("slot", s);
                a.put("name", slots.name(s));
                a.put("role", slots.role(s));
                agents.put(a);
            }
            out.put("agents", agents);
            out.put("teams", stripSecrets(teams.teams()));
            out.put("note", "znode backup: teams, tasks and settings only."
                + " No passwords, logins or cookies — sign in again on"
                + " a new phone.");
            // Final belt: strip/redact the whole document, not
            // just teams (settings/agents/timeline text included).
            Object clean = stripSecrets(out);
            if (clean instanceof JSONObject) out = (JSONObject) clean;
        } catch (Throwable t) {
            Diagnostics.log("backup export failed: " + t);
        }
        return out;
    }

    /** Pure validation: "" when importable, else plain reason. */
    public static String validate(JSONObject root) {
        if (root == null) return "file is not readable JSON";
        if (!FORMAT.equals(root.optString("format"))) {
            return "not a znode backup file";
        }
        int fv = root.optInt("formatVersion", 0);
        if (fv < 1) return "backup version is missing or invalid";
        if (fv > FORMAT_VERSION) {
            return "backup is from a newer znode version";
        }
        if (root.optJSONArray("teams") == null) return "backup has no teams";
        if (root.optJSONArray("teams").length()
                > V55.MAX_IMPORT_TEAMS)
            return "backup has too many teams (max "
                + V55.MAX_IMPORT_TEAMS + ")";
        return "";
    }

    public static final class ImportResult {
        public int teamsAdded = 0, tasksAdded = 0, messagesAdded = 0;
        public String error = "";
        public String summary() {
            if (!error.isEmpty()) {
                // v55 sweep: partial import must say so, never
                // claim nothing happened after adding teams.
                if (teamsAdded > 0 || messagesAdded > 0
                        || tasksAdded > 0)
                    return error + " Imported before the error: "
                        + teamsAdded + " team(s), "
                        + messagesAdded + " message(s), "
                        + tasksAdded + " task(s). Existing teams "
                        + "kept; sign-ins unchanged.";
                return error;
            }
            return "Imported " + teamsAdded + " team(s), "
                + messagesAdded + " message(s), " + tasksAdded
                + " task(s). Existing teams kept; sign-ins unchanged.";
        }
    }

    /** Merge-import. Never overwrites an existing team. */
    public static ImportResult importMerge(Context ctx, JSONObject root) {
        ImportResult r = new ImportResult();
        r.error = validate(root);
        if (!r.error.isEmpty()) return r;
        try {
            TeamStore store = new TeamStore(ctx);
            Set<String> existing = new HashSet<>();
            JSONArray cur = store.teams();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject t = cur.optJSONObject(i);
                if (t != null) existing.add(t.optString("id"));
            }
            JSONArray incoming = root.optJSONArray("teams");
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject t = incoming.optJSONObject(i);
                if (t == null) continue;
                // v55 sweep: cap + redact on IMPORT too (export
                // stripping does not sanitise a hostile file).
                String name = V55.capText(redactSecretValues(
                    t.optString("name", "Imported team")),
                    V55.MAX_IMPORT_NAME);
                if (name.trim().isEmpty()) name = "Imported team";
                java.util.List<Integer> members = new java.util.ArrayList<>();
                JSONArray mem = t.optJSONArray("members");
                if (mem != null) for (int j = 0; j < mem.length(); j++) {
                    int s = mem.optInt(j, 0);
                    if (s >= 1 && s <= SlotStore.SLOT_COUNT
                            && !members.contains(s)) members.add(s);
                }
                String newId = store.createTeam(
                    existing.contains(t.optString("id"))
                        ? name + " (imported)" : name, members);
                if (newId == null) continue;
                r.teamsAdded++;
                // v43 Phase 5 fields survive import (roles/manager/
                // toggles/shared-file metadata; no links/uris —
                // those were stripped at export).
                store.importPowerFields(newId, t);
                JSONArray tl = t.optJSONArray("timeline");
                if (tl != null) for (int j = 0; j < Math.min(
                        tl.length(),
                        V55.MAX_IMPORT_MESSAGES_PER_TEAM); j++) {
                    JSONObject m = tl.optJSONObject(j);
                    if (m == null) continue;
                    store.addTimeline(newId, m.optInt("from", -1),
                        V55.capText(redactSecretValues(
                            m.optString("text", "")),
                            V55.MAX_IMPORT_TEXT));
                    r.messagesAdded++;
                }
                JSONArray tk = t.optJSONArray("tasks");
                if (tk != null) for (int j = 0; j < Math.min(
                        tk.length(),
                        V55.MAX_IMPORT_TASKS_PER_TEAM); j++) {
                    JSONObject k = tk.optJSONObject(j);
                    if (k == null) continue;
                    JSONObject added = store.addTask(newId,
                        V55.capText(redactSecretValues(
                            k.optString("title", "Task")),
                            V55.MAX_IMPORT_NAME),
                        V55.capText(redactSecretValues(
                            k.optString("details", "")),
                            V55.MAX_IMPORT_TEXT),
                        k.optInt("owner", 0));
                    if (added != null) {
                        r.tasksAdded++;
                        String st = TeamPower.normalizeTaskStatus(
                            k.optString("status", "queued"));
                        store.updateTask(newId, added.optLong("id"),
                            "status", st);
                        if (k.optInt("verifyBy", 0) >= 1) {
                            store.updateTask(newId, added.optLong("id"),
                                "verifyBy", k.optInt("verifyBy"));
                        }
                    }
                }
            }
            JSONObject settings = root.optJSONObject("settings");
            if (settings != null) {
                // Only plain, safe settings; owner name only if the
                // current one is still the default.
                SlotStore slots = new SlotStore(ctx);
                String importedOwner = V55.capText(
                    redactSecretValues(
                        settings.optString("ownerName").trim()),
                    V55.MAX_IMPORT_NAME);
                if (SlotStore.DEFAULT_OWNER_NAME.equals(slots.ownerName())
                        && !importedOwner.isEmpty()) {
                    slots.setOwnerName(importedOwner);
                }
                if (settings.has("showUsageRings")) {
                    UsageStore.setShowRings(ctx,
                        settings.optBoolean("showUsageRings", true));
                }
            }
            DataDb.get(ctx).syncAll(ctx);
            DataDb.get(ctx).logActivity("import", r.summary());
        } catch (Throwable t) {
            r.error = "import stopped safely (nothing "
                + "overwritten): " + t;
            Diagnostics.log("backup import failed: " + t);
        }
        return r;
    }
}
