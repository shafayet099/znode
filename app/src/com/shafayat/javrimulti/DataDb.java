package com.shafayat.javrimulti;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v42 Phase 4 data layer: minimal SQLite mirror of the JSON stores.
 *
 * Dual-read contract: team.json / usage.json / downloads.json stay the
 * source of truth for every existing flow. This DB is a searchable,
 * countable mirror (agents, teams, messages, tasks, files, usage
 * snapshots, activity events). If SQLite fails for any reason the app
 * keeps working from JSON — nothing is ever wiped to make the DB fit.
 * First sync keeps a one-time backup copy of team.json beside it.
 */
public final class DataDb extends SQLiteOpenHelper {
    private static DataDb instance;
    private boolean ftsOk = false;
    // v47: skip full mirror rebuild when sources unchanged.
    private String lastFingerprint = "";
    private int syncCount = 0;
    public int syncCount() { return syncCount; }
    private String fingerprint(Context ctx) {
        StringBuilder sb = new StringBuilder();
        File[] files = {
            new File(new File(ctx.getFilesDir(), "team"), "team.json"),
            new File(ctx.getFilesDir(), "usage.json"),
            new File(ctx.getFilesDir(), "downloads.json"),
        };
        for (File f : files)
            sb.append(f.lastModified()).append(':').append(f.length())
              .append(';');
        SlotStore slots = new SlotStore(ctx);
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++)
            sb.append(slots.name(s)).append('|')
              .append(slots.role(s)).append('|')
              .append(slots.lastOpened(s)).append(';');
        return sb.toString();
    }

    public static synchronized DataDb get(Context ctx) {
        if (instance == null) {
            instance = new DataDb(ctx.getApplicationContext());
        }
        return instance;
    }

    private DataDb(Context ctx) {
        super(ctx, "znode.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE agents(slot INTEGER PRIMARY KEY,"
            + "name TEXT,role TEXT,last_opened INTEGER)");
        db.execSQL("CREATE TABLE teams(id TEXT PRIMARY KEY,name TEXT,"
            + "members TEXT,created_at INTEGER,last_ts INTEGER)");
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT,"
            + "team_id TEXT,from_slot INTEGER,ts INTEGER,text TEXT)");
        db.execSQL("CREATE INDEX idx_msg_team ON messages(team_id,ts)");
        db.execSQL("CREATE TABLE tasks(id INTEGER PRIMARY KEY,team_id TEXT,"
            + "title TEXT,details TEXT,owner INTEGER,status TEXT,ts INTEGER)");
        db.execSQL("CREATE TABLE files(id TEXT PRIMARY KEY,name TEXT,"
            + "size INTEGER,status TEXT,ts INTEGER,slot INTEGER)");
        db.execSQL("CREATE TABLE usage_snapshots(slot INTEGER,day TEXT,"
            + "percent INTEGER,reset TEXT,PRIMARY KEY(slot,day))");
        db.execSQL("CREATE TABLE activity_events(id INTEGER PRIMARY KEY"
            + " AUTOINCREMENT,ts INTEGER,kind TEXT,detail TEXT)");
        db.execSQL("CREATE INDEX idx_act_ts ON activity_events(ts)");
        db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY,value TEXT)");
        try {
            db.execSQL("CREATE VIRTUAL TABLE search_fts USING fts4("
                + "kind,ref,title,body)");
            ftsOk = true;
        } catch (Throwable t) {
            ftsOk = false; // LIKE fallback in search()
        }
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {
        // Mirror only: safe to rebuild from JSON on schema change.
        for (String t : new String[]{"agents","teams","messages","tasks",
                "files","usage_snapshots","activity_events","meta"}) {
            db.execSQL("DROP TABLE IF EXISTS " + t);
        }
        try { db.execSQL("DROP TABLE IF EXISTS search_fts"); }
        catch (Throwable ignored) { }
        onCreate(db);
    }

    private SQLiteDatabase db() {
        try { return getWritableDatabase(); }
        catch (Throwable t) {
            Diagnostics.log("datadb open failed: " + t);
            return null;
        }
    }

    private boolean hasFts(SQLiteDatabase db) {
        if (ftsOk) return true;
        try (Cursor c = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE name='search_fts'",
                null)) {
            ftsOk = c.moveToFirst();
        } catch (Throwable ignored) { }
        return ftsOk;
    }

    /** One-time backup of team.json before first DB sync. Never deletes. */
    private void backupJsonOnce(Context ctx) {
        try {
            File src = new File(new File(ctx.getFilesDir(), "team"),
                "team.json");
            File bak = new File(src.getParentFile(),
                "team.json.pre-sqlite.bak");
            if (!src.exists() || bak.exists()) return;
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(bak)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Diagnostics.log("datadb migration backup team.json kept");
        } catch (Throwable ignored) { }
    }

    /** Mirror JSON stores into SQLite. Safe to call often; small data. */
    public synchronized boolean syncAll(Context ctx) {
        String fp = fingerprint(ctx);
        if (fp.equals(lastFingerprint) && syncCount > 0) return true;
        SQLiteDatabase db = db();
        if (db == null) return false;
        backupJsonOnce(ctx);
        try {
            SlotStore slots = new SlotStore(ctx);
            TeamStore teams = new TeamStore(ctx);
            db.beginTransaction();
            try {
                db.delete("agents", null, null);
                db.delete("teams", null, null);
                db.delete("messages", null, null);
                db.delete("tasks", null, null);
                db.delete("files", null, null);
                if (hasFts(db)) db.delete("search_fts", null, null);

                for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                    if (!slots.isNamedAgent(s)) continue;
                    ContentValues v = new ContentValues();
                    v.put("slot", s);
                    v.put("name", slots.name(s));
                    v.put("role", slots.role(s));
                    v.put("last_opened", slots.lastOpened(s));
                    db.insert("agents", null, v);
                    index(db, "agent", String.valueOf(s), slots.name(s),
                        slots.name(s) + " " + slots.role(s));
                    UsageStore.Entry e = UsageStore.get(ctx, s);
                    java.util.Iterator<String> days = e.snapshots.keys();
                    while (days.hasNext()) {
                        String day = days.next();
                        ContentValues u = new ContentValues();
                        u.put("slot", s);
                        u.put("day", day);
                        u.put("percent", e.snapshots.optInt(day, -1));
                        u.put("reset", e.reset);
                        db.insertWithOnConflict("usage_snapshots", null, u,
                            SQLiteDatabase.CONFLICT_REPLACE);
                    }
                }

                JSONArray teamArr = teams.teams();
                for (int i = 0; i < teamArr.length(); i++) {
                    JSONObject t = teamArr.optJSONObject(i);
                    if (t == null) continue;
                    String id = t.optString("id");
                    ContentValues v = new ContentValues();
                    v.put("id", id);
                    v.put("name", t.optString("name"));
                    v.put("members", String.valueOf(t.optJSONArray("members")));
                    v.put("created_at", t.optLong("createdAt"));
                    v.put("last_ts", t.optLong("lastTs"));
                    db.insertWithOnConflict("teams", null, v,
                        SQLiteDatabase.CONFLICT_REPLACE);
                    index(db, "team", id, t.optString("name"),
                        t.optString("name"));
                    JSONArray tl = t.optJSONArray("timeline");
                    if (tl != null) for (int j = 0; j < tl.length(); j++) {
                        JSONObject m = tl.optJSONObject(j);
                        if (m == null) continue;
                        ContentValues mv = new ContentValues();
                        mv.put("team_id", id);
                        mv.put("from_slot", m.optInt("from", -1));
                        mv.put("ts", m.optLong("ts"));
                        mv.put("text", m.optString("text"));
                        db.insert("messages", null, mv);
                        index(db, "message", id, t.optString("name"),
                            m.optString("text"));
                    }
                    JSONArray tk = t.optJSONArray("tasks");
                    if (tk != null) for (int j = 0; j < tk.length(); j++) {
                        JSONObject k = tk.optJSONObject(j);
                        if (k == null) continue;
                        ContentValues kv = new ContentValues();
                        kv.put("id", k.optLong("id"));
                        kv.put("team_id", id);
                        kv.put("title", k.optString("title"));
                        kv.put("details", k.optString("details"));
                        kv.put("owner", k.optInt("owner"));
                        kv.put("status", k.optString("status"));
                        kv.put("ts", k.optLong("ts"));
                        db.insertWithOnConflict("tasks", null, kv,
                            SQLiteDatabase.CONFLICT_REPLACE);
                        index(db, "task", id, k.optString("title"),
                            k.optString("title") + " "
                                + k.optString("details"));
                    }
                }

                for (Downloads.Entry d : Downloads.list(ctx)) {
                    ContentValues v = new ContentValues();
                    v.put("id", d.id);
                    v.put("name", d.name);
                    v.put("size", d.downloaded);
                    v.put("status", d.status);
                    v.put("ts", d.created);
                    v.put("slot", d.slot);
                    db.insertWithOnConflict("files", null, v,
                        SQLiteDatabase.CONFLICT_REPLACE);
                    index(db, "file", d.id, d.name, d.name);
                }

                ContentValues meta = new ContentValues();
                meta.put("key", "last_sync");
                meta.put("value", String.valueOf(System.currentTimeMillis()));
                db.insertWithOnConflict("meta", null, meta,
                    SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
                lastFingerprint = fp;
                syncCount++;
            } finally {
                db.endTransaction();
            }
            return true;
        } catch (Throwable t) {
            Diagnostics.log("datadb sync failed (JSON kept): " + t);
            return false;
        }
    }

    private void index(SQLiteDatabase db, String kind, String ref,
                       String title, String body) {
        if (!hasFts(db) || body == null || body.trim().isEmpty()) return;
        try {
            ContentValues v = new ContentValues();
            v.put("kind", kind);
            v.put("ref", ref);
            v.put("title", title == null ? "" : title);
            v.put("body", body);
            db.insert("search_fts", null, v);
        } catch (Throwable ignored) { }
    }

    public static final class Hit {
        public String kind = "", ref = "", title = "", snippet = "";
    }

    /** Pure: FTS4 MATCH expression from raw user text (quoted terms). */
    public static String ftsQuery(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String term : raw.toLowerCase(Locale.ROOT)
                .split("[^\\p{L}\\p{N}]+")) {
            if (term.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append('"').append(term.replace("\"", "")).append("\"*");
        }
        return sb.toString();
    }

    /** Pure: LIKE pattern with %, _ and \ escaped, so searching
     *  "%" cannot match everything (v46 audit). */
    public static String likePattern(String raw) {
        String q = raw == null ? "" : raw.trim()
            .toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder("%");
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c == '%' || c == '_' || c == '\\') sb.append('\\');
            sb.append(c);
        }
        return sb.append('%').toString();
    }

    /** Global search: agents, teams, messages, tasks, files. */
    public synchronized List<Hit> search(Context ctx, String query, int limit) {
        List<Hit> out = new ArrayList<>();
        if (query == null || query.trim().isEmpty()) return out;
        syncAll(ctx);
        SQLiteDatabase db = db();
        if (db == null) return out;
        String q = query.trim();
        try {
            if (hasFts(db) && !ftsQuery(q).isEmpty()) {
                try (Cursor c = db.rawQuery(
                        "SELECT kind,ref,title,body FROM search_fts"
                        + " WHERE search_fts MATCH ? LIMIT ?",
                        new String[]{ftsQuery(q), String.valueOf(limit)})) {
                    while (c.moveToNext()) out.add(hit(c, q));
                }
            }
            if (out.isEmpty()) { // LIKE fallback / FTS miss
                String like = likePattern(q);
                String[][] tables = {
                    {"agent", "SELECT slot,name,name FROM agents"
                        + " WHERE lower(name||' '||role) LIKE ? ESCAPE '\\'"},
                    {"team", "SELECT id,name,name FROM teams"
                        + " WHERE lower(name) LIKE ? ESCAPE '\\'"},
                    {"message", "SELECT team_id,'Message',text FROM messages"
                        + " WHERE lower(text) LIKE ? ESCAPE '\\' ORDER BY ts DESC"},
                    {"task", "SELECT team_id,title,title||' '||details"
                        + " FROM tasks WHERE lower(title||' '||details) LIKE ? ESCAPE '\\'"},
                    {"file", "SELECT id,name,name FROM files"
                        + " WHERE lower(name) LIKE ? ESCAPE '\\'"},
                };
                for (String[] t : tables) {
                    if (out.size() >= limit) break;
                    try (Cursor c = db.rawQuery(t[1] + " LIMIT ?",
                            new String[]{like,
                                String.valueOf(limit - out.size())})) {
                        while (c.moveToNext()) {
                            Hit h = new Hit();
                            h.kind = t[0];
                            h.ref = c.getString(0);
                            h.title = c.getString(1);
                            h.snippet = snippet(c.getString(2), q);
                            out.add(h);
                        }
                    } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable t) {
            Diagnostics.log("datadb search failed: " + t);
        }
        return out;
    }

    private Hit hit(Cursor c, String q) {
        Hit h = new Hit();
        h.kind = c.getString(0);
        h.ref = c.getString(1);
        h.title = c.getString(2);
        h.snippet = snippet(c.getString(3), q);
        return h;
    }

    public static String snippet(String body, String q) {
        if (body == null) return "";
        String flat = body.replaceAll("\\s+", " ").trim();
        int at = flat.toLowerCase(Locale.ROOT)
            .indexOf(q.trim().toLowerCase(Locale.ROOT));
        if (at < 0) at = 0;
        int from = Math.max(0, at - 40);
        int to = Math.min(flat.length(), at + 90);
        return (from > 0 ? "…" : "") + flat.substring(from, to)
            + (to < flat.length() ? "…" : "");
    }

    public synchronized void logActivity(String kind, String detail) {
        SQLiteDatabase db = db();
        if (db == null) return;
        try {
            ContentValues v = new ContentValues();
            v.put("ts", System.currentTimeMillis());
            v.put("kind", kind);
            v.put("detail", detail == null ? "" : detail);
            db.insert("activity_events", null, v);
            db.delete("activity_events", "ts < ?",
                new String[]{String.valueOf(System.currentTimeMillis()
                    - 90L * 24 * 3600 * 1000)});
        } catch (Throwable ignored) { }
    }

    /** Counts per day for last 7 days (oldest first), one kind or all. */
    public synchronized int[] activityLast7(String kind) {
        int[] out = new int[7];
        SQLiteDatabase db = db();
        if (db == null) return out;
        long dayMs = 24L * 3600 * 1000;
        long start = System.currentTimeMillis() - 6 * dayMs;
        try (Cursor c = db.rawQuery(
                "SELECT ts FROM activity_events WHERE ts>=?"
                + (kind == null ? "" : " AND kind=?"),
                kind == null ? new String[]{String.valueOf(start - dayMs)}
                    : new String[]{String.valueOf(start - dayMs), kind})) {
            while (c.moveToNext()) {
                int idx = (int) ((c.getLong(0) - start) / dayMs) + 0;
                // bucket by calendar-ish 24h windows ending today
                long age = System.currentTimeMillis() - c.getLong(0);
                idx = 6 - (int) (age / dayMs);
                if (idx >= 0 && idx < 7) out[idx]++;
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public synchronized int count(String table) {
        SQLiteDatabase db = db();
        if (db == null) return -1;
        try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + table, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Throwable t) { return -1; }
    }

    public synchronized String countsLine(Context ctx) {
        syncAll(ctx);
        return "agents " + count("agents") + " · teams " + count("teams")
            + " · messages " + count("messages") + " · tasks "
            + count("tasks") + " · files " + count("files");
    }
}
