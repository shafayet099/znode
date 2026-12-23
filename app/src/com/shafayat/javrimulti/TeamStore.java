package com.shafayat.javrimulti;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Multi-team local storage (v9): several named teams, each with its own
 * members, timeline and task board, in one JSON file in app-private
 * storage. Main process only. No server, survives updates.
 *
 * Schema v2: {schema:2, teams:[{id,name,members:[slots],timeline,tasks,
 * createdAt,lastTs}], pendingJob:{teamId,...}}
 * Migration: a v8 file ({timeline,tasks}) becomes a default "Team Room"
 * team containing the currently identified agents, so nothing is lost.
 * Also owns the file-based IPC paths used to talk to slot processes.
 */
public class TeamStore {
    public static final String DEFAULT_TEAM_ID = "default";

    private final Context ctx;
    private final File file;
    private final File teamDir;
    private JSONObject root;

    public TeamStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        File base = ctx.getFilesDir();
        teamDir = new File(base, "team");
        if (!teamDir.exists()) teamDir.mkdirs();
        file = new File(teamDir, "team.json");
        root = load();
        migrateIfNeeded();
    }

    /** v21: slot processes may make a team while linking a
     *  session; main reloads from disk instead of overwriting with
     *  a stale in-memory root. All mutations save immediately, so
     *  reloading is safe. */
    public synchronized void reload() {
        JSONObject loaded = tryLoad(file);
        if (loaded == null || loaded.optJSONArray("teams") == null) {
            loaded = tryLoad(new File(teamDir, "team.json.bak"));
        }
        if (loaded != null && loaded.optJSONArray("teams") != null) {
            root = loaded;
        }
    }

    private JSONObject load() {
        JSONObject loaded = tryLoad(file);
        if (loaded != null) return loaded;
        loaded = tryLoad(new File(teamDir, "team.json.bak"));
        if (loaded != null) return loaded;
        return new JSONObject();
    }

    private JSONObject tryLoad(File f) {
        try {
            String text = readFile(f);
            if (text != null && !text.trim().isEmpty()) return new JSONObject(text);
        } catch (Exception ignored) { }
        return null;
    }

    private void migrateIfNeeded() {
        try {
            if (root.optJSONArray("teams") != null) return; // already v2 (even if empty)
            JSONArray oldTimeline = root.optJSONArray("timeline");
            JSONArray oldTasks = root.optJSONArray("tasks");
            if (oldTimeline == null && oldTasks == null) {
                // v30 tester audit: fresh install (or unreadable store
                // with no legacy data) must NOT invent a default
                // "Team Room" — it hid the home empty-state guidance
                // and confused first-run testers. Start with no teams;
                // the FAB / Make team flow makes the first one.
                root.put("schema", 2);
                root.put("teams", new JSONArray());
                save();
                return;
            }
            JSONObject team = new JSONObject();
            team.put("id", DEFAULT_TEAM_ID);
            team.put("name", "Team Room");
            JSONArray members = new JSONArray();
            try {
                SlotStore slots = new SlotStore(ctx);
                for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                    if (slots.isNamedAgent(s)) members.put(s);
                }
            } catch (Throwable ignored) { }
            team.put("members", members);
            team.put("timeline", oldTimeline == null ? new JSONArray() : oldTimeline);
            team.put("tasks", oldTasks == null ? new JSONArray() : oldTasks);
            team.put("createdAt", System.currentTimeMillis());
            team.put("lastTs", lastTimelineTs(team));
            JSONArray teams = new JSONArray();
            teams.put(team);
            root.remove("timeline");
            root.remove("tasks");
            root.put("schema", 2);
            root.put("teams", teams);
            save();
            Diagnostics.log("team store migrated to multi-team (default Team Room, "
                + members.length() + " members)");
        } catch (Throwable e) {
            Diagnostics.log("team store migration failed: " + e);
        }
    }

    private long lastTimelineTs(JSONObject team) {
        JSONArray a = team.optJSONArray("timeline");
        if (a == null || a.length() == 0) return team.optLong("createdAt", 0L);
        JSONObject last = a.optJSONObject(a.length() - 1);
        return last == null ? 0L : last.optLong("ts", 0L);
    }

    public synchronized void save() {
        try {
            File tmp = new File(teamDir, "team.json." + android.os.Process.myPid() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            File bak = new File(teamDir, "team.json.bak");
            if (file.exists()) {
                bak.delete();
                file.renameTo(bak);
            }
            if (!tmp.renameTo(file)) {
                String text = readFile(tmp);
                if (text != null) writeFile(file, text);
                tmp.delete();
            }
        } catch (Exception ignored) { }
        // v42: keep SQLite mirror fresh (JSON remains source of
        // truth; mirror failure never blocks a save).
        if ("com.shafayat.javrimulti".equals(
                android.app.Application.getProcessName())) {
            scheduleMirrorSync();
        }
    }

    // v47 save batching for the mirror: one background executor,
    // coalesced — a burst of saves queues at most one extra sync.
    private static final java.util.concurrent.ExecutorService MIRROR =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread th = new Thread(r, "znode-mirror");
            th.setDaemon(true);
            return th;
        });
    private static final java.util.concurrent.atomic.AtomicBoolean
        MIRROR_QUEUED = new java.util.concurrent.atomic.AtomicBoolean();
    private void scheduleMirrorSync() {
        if (!MIRROR_QUEUED.compareAndSet(false, true)) return;
        try {
            MIRROR.execute(() -> {
                MIRROR_QUEUED.set(false);
                try { DataDb.get(ctx).syncAll(ctx); }
                catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { MIRROR_QUEUED.set(false); }
    }

    // ---------- Teams ----------

    public JSONArray teams() {
        JSONArray a = root.optJSONArray("teams");
        return a == null ? new JSONArray() : a;
    }

    public JSONObject teamById(String id) {
        if (id == null) return null;
        JSONArray a = teams();
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null && id.equals(t.optString("id"))) return t;
        }
        return null;
    }

    public JSONObject firstTeam() {
        JSONArray a = teams();
        return a.length() > 0 ? a.optJSONObject(0) : null;
    }

    public String createTeam(String name, List<Integer> members) {
        try {
            // v30: millis alone collides on fast double-create.
            String id = "team" + System.currentTimeMillis() + "_"
                + Integer.toHexString(
                    new java.util.Random().nextInt(0xffffff));
            JSONObject t = new JSONObject();
            t.put("id", id);
            t.put("name", name == null || name.trim().isEmpty() ? "New Team" : name.trim());
            t.put("members", membersArray(members));
            t.put("timeline", new JSONArray());
            t.put("tasks", new JSONArray());
            t.put("createdAt", System.currentTimeMillis());
            t.put("lastTs", System.currentTimeMillis());
            JSONArray a = teams();
            a.put(t);
            root.put("teams", a);
            save();
            return id;
        } catch (Exception e) {
            return null;
        }
    }

    public void renameTeam(String id, String name) {
        JSONObject t = teamById(id);
        if (t == null || name == null || name.trim().isEmpty()) return;
        try { t.put("name", name.trim()); save(); } catch (Exception ignored) { }
    }

    public void setTeamMembers(String id, List<Integer> members) {
        JSONObject t = teamById(id);
        if (t == null) return;
        try { t.put("members", membersArray(members)); save(); }
        catch (Exception ignored) { }
    }

    public void deleteTeam(String id) {
        JSONArray a = teams();
        JSONArray kept = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null && !id.equals(t.optString("id"))) kept.put(t);
        }
        try { root.put("teams", kept); } catch (Exception ignored) { }
        JSONObject job = pendingJob();
        if (job != null && Phase7.deleteTeamDropsJob(
                id, job.optString("teamId"))) {
            // v30: deleting a team mid-round must stop the waiting
            // slot, not leave it working on a deleted team's
            // message. v45: decision extracted to Phase7.
            int waiting = Phase7.deleteTeamCancelSlot(id,
                job.optString("teamId"), job.optInt("waitingSlot", 0),
                SlotStore.SLOT_COUNT);
            if (waiting >= 1) {
                writeFile(cancelFile(waiting), "cancel");
                try { requestFile(waiting).delete(); }
                catch (Throwable ignored) { }
            }
            root.remove("pendingJob");
        }
        save();
        // v30: drop this team's session links too, so a later team
        // can never inherit a deleted team's linked sessions.
        try { TeamLinkStore.removeTeam(ctx, id); }
        catch (Throwable ignored) { }
    }

    private JSONArray membersArray(List<Integer> members) {
        JSONArray a = new JSONArray();
        if (members != null) {
            for (int s : members) {
                if (s >= 1 && s <= SlotStore.SLOT_COUNT
                        && !membersOfList(a, s)) a.put(s);
            }
        }
        return a;
    }

    private boolean membersOfList(JSONArray a, int slot) {
        for (int i = 0; i < a.length(); i++) {
            if (a.optInt(i, 0) == slot) return true;
        }
        return false;
    }

    public List<Integer> membersOf(String id) {
        List<Integer> out = new ArrayList<>();
        JSONObject t = teamById(id);
        if (t == null) return out;
        JSONArray a = t.optJSONArray("members");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                int s = a.optInt(i, 0);
                if (s >= 1 && s <= SlotStore.SLOT_COUNT && !out.contains(s)) out.add(s);
            }
        }
        return out;
    }

    public String teamName(String id) {
        JSONObject t = teamById(id);
        return t == null ? "Team Room" : t.optString("name", "Team Room");
    }

    /** True only for a team that really exists (deep-link guard). */
    public boolean teamExists(String teamId) {
        if (teamId == null || teamId.isEmpty()) return false;
        org.json.JSONArray arr = teams();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject t = arr.optJSONObject(i);
            if (t != null && teamId.equals(t.optString("id", "")))
                return true;
        }
        return false;
    }

    public long teamLastTs(String id) {
        JSONObject t = teamById(id);
        return t == null ? 0L : t.optLong("lastTs", t.optLong("createdAt", 0L));
    }

    public String teamPreview(String id) {
        JSONObject t = teamById(id);
        if (t == null) return "";
        JSONArray a = t.optJSONArray("timeline");
        if (a != null && a.length() > 0) {
            JSONObject last = a.optJSONObject(a.length() - 1);
            if (last != null) {
                String text = last.optString("text", "").replace('\n', ' ').trim();
                if (text.length() > 60) text = text.substring(0, 60) + "…";
                return text;
            }
        }
        return "No messages yet";
    }

    // ---------- Timeline (per team) ----------

    public JSONArray timeline(String teamId) {
        JSONObject t = teamById(teamId);
        if (t == null) return new JSONArray();
        JSONArray a = t.optJSONArray("timeline");
        return a == null ? new JSONArray() : a;
    }

    public void addTimeline(String teamId, int from, String text) {
        JSONObject t = teamById(teamId);
        if (t == null) return;
        try {
            JSONObject e = new JSONObject();
            e.put("ts", System.currentTimeMillis());
            e.put("from", from);
            e.put("text", text);
            JSONArray a = timeline(teamId);
            a.put(e);
            while (a.length() > 200) a.remove(0);
            t.put("timeline", a);
            t.put("lastTs", System.currentTimeMillis());
            save();
        } catch (Exception ignored) { }
    }

    /** v10: delete one timeline entry by index (long-press delete). */
    public void deleteTimelineAt(String teamId, int index) {
        JSONObject t = teamById(teamId);
        if (t == null) return;
        JSONArray a = timeline(teamId);
        if (index < 0 || index >= a.length()) return;
        a.remove(index);
        try { t.put("timeline", a); save(); } catch (Exception ignored) { }
    }

    /** v10: set a field on one timeline entry (e.g. reaction). */
    public void setTimelineField(String teamId, int index, String key,
                                 String value) {
        JSONObject t = teamById(teamId);
        if (t == null) return;
        JSONArray a = timeline(teamId);
        if (index < 0 || index >= a.length()) return;
        JSONObject e = a.optJSONObject(index);
        if (e == null) return;
        try {
            e.put(key, value);
            t.put("timeline", a);
            save();
        } catch (Exception ignored) { }
    }

    public void clearTimeline(String teamId) {
        JSONObject t = teamById(teamId);
        if (t == null) return;
        try { t.put("timeline", new JSONArray()); save(); }
        catch (Exception ignored) { }
    }

    // ---------- Tasks (per team) ----------

    public JSONArray tasks(String teamId) {
        JSONObject t = teamById(teamId);
        if (t == null) return new JSONArray();
        JSONArray a = t.optJSONArray("tasks");
        return a == null ? new JSONArray() : a;
    }

    public JSONObject addTask(String teamId, String title, String details, int owner) {
        JSONObject team = teamById(teamId);
        if (team == null) return null;
        try {
            JSONObject t = new JSONObject();
            // v30: millis alone collides on fast double-add.
            t.put("id", System.currentTimeMillis() * 1000L
                + new java.util.Random().nextInt(1000));
            t.put("title", title);
            t.put("details", details);
            t.put("owner", owner);
            t.put("status", "queued");
            t.put("verifyBy", 0);
            t.put("history", new JSONArray());
            t.put("reply", "");
            t.put("ts", System.currentTimeMillis());
            JSONArray a = tasks(teamId);
            a.put(t);
            team.put("tasks", a);
            save();
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    public JSONObject taskById(String teamId, long id) {
        JSONArray a = tasks(teamId);
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null && t.optLong("id") == id) return t;
        }
        return null;
    }

    public void updateTask(String teamId, long id, String key, Object value) {
        JSONObject t = taskById(teamId, id);
        if (t == null) return;
        try { t.put(key, value); save(); } catch (Exception ignored) { }
    }

    public void deleteTask(String teamId, long id) {
        JSONObject team = teamById(teamId);
        if (team == null) return;
        JSONArray a = tasks(teamId);
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (t != null && t.optLong("id") == id) { a.remove(i); break; }
        }
        try { team.put("tasks", a); } catch (Exception ignored) { }
        save();
    }


    // ---------- v43 Phase 5: roles / manager / files / schedule ----------

    public JSONObject teamField(String teamId, String key) {
        JSONObject t = teamById(teamId);
        return t == null ? null : t.optJSONObject(key);
    }

    public void setTeamField(String teamId, String key, Object value) {
        JSONObject t = teamById(teamId);
        if (t == null) return;
        try {
            if (value == null) t.remove(key); else t.put(key, value);
            save();
        } catch (Exception ignored) { }
    }

    /** Team-specific role/division, e.g. "builder · app". */
    public String teamRole(String teamId, int slot) {
        JSONObject roles = teamField(teamId, "roles");
        return roles == null ? "" : roles.optString(String.valueOf(slot), "");
    }

    public void setTeamRole(String teamId, int slot, String role) {
        JSONObject roles = teamField(teamId, "roles");
        if (roles == null) roles = new JSONObject();
        try {
            if (role == null || role.trim().isEmpty())
                roles.remove(String.valueOf(slot));
            else roles.put(String.valueOf(slot), role.trim());
        } catch (Exception ignored) { }
        setTeamField(teamId, "roles", roles);
    }

    public int managerSlot(String teamId) {
        JSONObject t = teamById(teamId);
        return t == null ? 0 : t.optInt("managerSlot", 0);
    }

    public void setManagerSlot(String teamId, int slot) {
        setTeamField(teamId, "managerSlot", slot);
    }

    public boolean autoForwardFiles(String teamId) {
        JSONObject t = teamById(teamId);
        return t != null && t.optBoolean("autoForwardFiles", false);
    }

    public boolean summaryAfterAsk(String teamId) {
        JSONObject t = teamById(teamId);
        return t != null && t.optBoolean("summaryAfterAsk", false);
    }

    public JSONArray sharedFiles(String teamId) {
        JSONObject t = teamById(teamId);
        JSONArray a = t == null ? null : t.optJSONArray("sharedFiles");
        return a == null ? new JSONArray() : a;
    }

    public JSONObject addSharedFile(String teamId, String name,
                                    int fromSlot, String downloadId) {
        JSONObject t = teamById(teamId);
        if (t == null) return null;
        try {
            JSONObject f = new JSONObject();
            f.put("id", System.currentTimeMillis() * 1000L
                + new java.util.Random().nextInt(1000));
            f.put("name", name == null ? "file" : name);
            f.put("from", fromSlot);
            f.put("downloadId", downloadId == null ? "" : downloadId);
            f.put("ts", System.currentTimeMillis());
            f.put("forwardedTo", new JSONArray());
            JSONArray a = sharedFiles(teamId);
            a.put(f);
            while (a.length() > 100) a.remove(0);
            t.put("sharedFiles", a);
            save();
            return f;
        } catch (Exception e) { return null; }
    }

    public void markFileForwarded(String teamId, long fileId,
                                  List<Integer> slots) {
        JSONArray a = sharedFiles(teamId);
        for (int i = 0; i < a.length(); i++) {
            JSONObject f = a.optJSONObject(i);
            if (f == null || f.optLong("id") != fileId) continue;
            try {
                JSONArray done = f.optJSONArray("forwardedTo");
                if (done == null) done = new JSONArray();
                for (int s : slots) {
                    boolean has = false;
                    for (int j = 0; j < done.length(); j++)
                        if (done.optInt(j) == s) has = true;
                    if (!has) done.put(s);
                }
                f.put("forwardedTo", done);
            } catch (Exception ignored) { }
        }
        setTeamField(teamId, "sharedFiles", a);
    }

    public JSONArray scheduled(String teamId) {
        JSONObject t = teamById(teamId);
        JSONArray a = t == null ? null : t.optJSONArray("scheduled");
        return a == null ? new JSONArray() : a;
    }

    public JSONObject addScheduled(String teamId, String text,
                                   String mode, long atMs) {
        JSONObject t = teamById(teamId);
        if (t == null) return null;
        try {
            JSONObject j = new JSONObject();
            j.put("id", System.currentTimeMillis() * 1000L
                + new java.util.Random().nextInt(1000));
            j.put("text", text);
            j.put("mode", mode == null ? "ask" : mode);
            j.put("at", atMs);
            j.put("status", "queued");
            JSONArray a = scheduled(teamId);
            a.put(j);
            t.put("scheduled", a);
            save();
            return j;
        } catch (Exception e) { return null; }
    }

    public void updateScheduled(String teamId, long id, String status) {
        JSONArray a = scheduled(teamId);
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j != null && j.optLong("id") == id) {
                try { j.put("status", status); }
                catch (Exception ignored) { }
            }
        }
        setTeamField(teamId, "scheduled", a);
    }

    /** Import Phase 5 fields from a stripped backup team object. */
    public void importPowerFields(String teamId, JSONObject from) {
        if (from == null) return;
        try {
            JSONObject t = teamById(teamId);
            if (t == null) return;
            if (from.optJSONObject("roles") != null)
                t.put("roles", from.optJSONObject("roles"));
            if (from.optInt("managerSlot", 0) >= 1)
                t.put("managerSlot", from.optInt("managerSlot"));
            t.put("autoForwardFiles",
                from.optBoolean("autoForwardFiles", false));
            t.put("summaryAfterAsk",
                from.optBoolean("summaryAfterAsk", false));
            if (from.optJSONArray("sharedFiles") != null)
                t.put("sharedFiles", from.optJSONArray("sharedFiles"));
            save();
        } catch (Exception ignored) { }
    }

    // ---------- Pending team job ----------

    public JSONObject pendingJob() {
        return root.optJSONObject("pendingJob");
    }

    public void setPendingJob(JSONObject job) {
        try {
            if (job == null) root.remove("pendingJob");
            else root.put("pendingJob", job);
            save();
        } catch (Exception ignored) { }
    }

    // ---------- IPC files with slot processes ----------

    public File requestFile(int slot) { return new File(teamDir, "req" + slot + ".txt"); }
    public File resultFile(int slot) { return new File(teamDir, "res" + slot + ".json"); }
    public File cancelFile(int slot) { return new File(teamDir, "cancel" + slot); }
    // v33: slot-reported team phase (setting-up/opening/sending/waiting)
    public File progressFile(int slot) { return new File(teamDir, "progress" + slot + ".txt"); }

    // v30: 2 MB was reachable by a busy team's timeline (200 entries
    // of long replies); past it load() failed and the store looked
    // empty. 8 MB keeps IPC files bounded without losing teams.
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;

    public static String readFile(File f) {
        try {
            if (!f.exists() || f.length() == 0 || f.length() > MAX_FILE_BYTES) return null;
            try (FileInputStream in = new FileInputStream(f)) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    bos.write(chunk, 0, n);
                    if (bos.size() > MAX_FILE_BYTES) return null;
                }
                if (bos.size() == 0) return null;
                return bos.toString(StandardCharsets.UTF_8.name());
            }
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean writeFile(File f, String text) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            // v27 audit: unique tmp per process (shared tmp raced
            // across main/slot processes); never delete destination
            // on rename failure (could delete the only good copy).
            File tmp = new File(parent, f.getName() + "."
                + android.os.Process.myPid() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) { }
            }
            if (tmp.renameTo(f)) return true;
            // Fallback: direct overwrite only if rename impossible.
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            tmp.delete();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
