package com.shafayat.javrimulti;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * v17 in-app downloads.
 *
 * Why not the old DownloadManager path: Muse file attachments are
 * usually blob: URLs (only exist inside the page) or authenticated
 * https URLs needing the slot's cookies. DownloadManager cannot read
 * blob: at all and failed silently. This engine handles https (slot
 * cookies + UA, manual redirects, progress), blob: (JS fetch inside
 * the page streaming base64 chunks to the bridge) and data: URLs,
 * all writing to Downloads/znode (MediaStore on API 29+, app
 * external-files on API 28) with a metadata list the Downloads
 * screen polls. Metadata lives in a JSON file shared by the main
 * and slot processes, guarded by a file lock + atomic rename.
 * Diagnostics lines carry scheme/name/size/result only — never URLs
 * (they may contain tokens).
 */
public final class Downloads {
    private Downloads() { }

    public static final long MAX_BYTES = 100L * 1024 * 1024;
    private static final String CHANNEL = "znode_downloads";
    private static final java.util.concurrent.ExecutorService POOL =
        Executors.newFixedThreadPool(2);
    private static final Map<String, BlobSession> BLOB_SESSIONS =
        new ConcurrentHashMap<>();
    // v51 architecture counters (self-test + diagnostics):
    // starts/done/failed/cancelled this process, so a silent
    // download path shows up as starts != terminal outcomes.
    private static final java.util.concurrent.atomic.AtomicInteger
        COUNT_STARTS = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger
        COUNT_DONE = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger
        COUNT_FAILED = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger
        COUNT_CANCELLED = new java.util.concurrent.atomic.AtomicInteger();
    public static String counters() {
        return "starts=" + COUNT_STARTS.get()
            + " done=" + COUNT_DONE.get()
            + " failed=" + COUNT_FAILED.get()
            + " cancelled=" + COUNT_CANCELLED.get()
            + " activeHttp=" + ACTIVE_HTTP.size()
            + " activeBlob=" + BLOB_SESSIONS.size();
    }

    public static final class Entry {
        public String id = "";
        public String name = "download";
        public String mime = "application/octet-stream";
        public String uri = "";       // content:// (MediaStore or provider)
        public String path = "";      // file path (API 28 fallback)
        public String status = "downloading"; // downloading|done|failed|cancelled
        public String error = "";
        public String scheme = "";
        public int slot = 0;
        public long total = -1;
        public long downloaded = 0;
        public long created = 0;
        public long finished = 0;
        // v30 heartbeat: last progress write. A "downloading" entry
        // whose heartbeat stops (slot process killed / app closed)
        // is failed honestly by sweepStale instead of spinning
        // forever in the bubble and Downloads list.
        public long updated = 0;
        public boolean cancelRequested = false;
        // v37: set when this entry is the app-update APK and the
        // release notes carried a SHA-256; openEntry verifies the
        // file against it (plus package/version/signer) before any
        // install prompt. "" = no hash promised.
        public String updateSha256 = "";

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id); o.put("name", name); o.put("mime", mime);
                o.put("uri", uri); o.put("path", path);
                o.put("status", status); o.put("error", error);
                o.put("scheme", scheme); o.put("slot", slot);
                o.put("total", total); o.put("downloaded", downloaded);
                o.put("created", created); o.put("finished", finished);
                o.put("updated", updated);
                o.put("cancelRequested", cancelRequested);
                o.put("updateSha256", updateSha256);
            } catch (Exception ignored) { }
            return o;
        }

        static Entry fromJson(JSONObject o) {
            Entry e = new Entry();
            e.id = o.optString("id", "");
            e.name = o.optString("name", "download");
            e.mime = o.optString("mime", "application/octet-stream");
            e.uri = o.optString("uri", "");
            e.path = o.optString("path", "");
            e.status = o.optString("status", "failed");
            e.error = o.optString("error", "");
            e.scheme = o.optString("scheme", "");
            e.slot = o.optInt("slot", 0);
            e.total = o.optLong("total", -1);
            e.downloaded = o.optLong("downloaded", 0);
            e.created = o.optLong("created", 0);
            e.finished = o.optLong("finished", 0);
            e.updated = o.optLong("updated", e.created);
            e.cancelRequested = o.optBoolean("cancelRequested", false);
            e.updateSha256 = o.optString("updateSha256", "");
            return e;
        }

        public boolean isApk() {
            return name.toLowerCase(Locale.ROOT).endsWith(".apk")
                || "application/vnd.android.package-archive".equals(mime);
        }
    }

    // ---------- metadata store (cross-process, file-locked) ----------

    private static File metaFile(Context ctx) {
        return new File(ctx.getFilesDir(), "downloads.json");
    }

    private interface Mutator { void apply(List<Entry> list); }

    private static synchronized boolean mutate(Context ctx, Mutator m) {
        File lockFile = new File(ctx.getFilesDir(), "downloads.lock");
        try (FileOutputStream fos = new FileOutputStream(lockFile, true);
             FileChannel ch = fos.getChannel();
             FileLock lock = ch.lock()) {
            List<Entry> list = readLocked(ctx);
            if (list == null) {
                // v51: corrupt meta previously made every new
                // download invisible (mutation skipped forever).
                // Quarantine the bad file under the lock and
                // rebuild empty so entries show again.
                File bad = new File(ctx.getFilesDir(),
                    "downloads.json.corrupt-"
                    + System.currentTimeMillis());
                boolean moved = metaFile(ctx).renameTo(bad);
                Diagnostics.log("download meta corrupt quarantined="
                    + moved + " rebuilt=empty");
                list = new ArrayList<>();
            }
            m.apply(list);
            pruneLocked(list);
            JSONArray arr = new JSONArray();
            for (Entry e : list) arr.put(e.toJson());
            File tmp = new File(ctx.getFilesDir(), "downloads.json." + android.os.Process.myPid() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(metaFile(ctx))) {
                // v30: never delete the only good metadata copy on
                // rename failure; overwrite in place instead.
                try (FileOutputStream out =
                         new FileOutputStream(metaFile(ctx))) {
                    out.write(arr.toString()
                        .getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            return true;
        } catch (Throwable t) {
            Diagnostics.log("download meta failed: " + t);
            return false;
        }
    }

    private static volatile boolean lastReadFailed = false;

    /** v27: keep newest 60 terminal entries; active always kept.
     *  Prevents downloads.json growing past the read cap. */
    private static void pruneLocked(List<Entry> list) {
        list.sort((a, b) -> Long.compare(b.created, a.created));
        int terminal = 0;
        java.util.Iterator<Entry> it = list.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (!"downloading".equals(e.status) && ++terminal > 60) {
                it.remove();
            }
        }
    }

    /** Returns null on parse failure (distinct from empty store). */
    private static List<Entry> readLocked(Context ctx) {
        List<Entry> out = new ArrayList<>();
        try {
            File f = metaFile(ctx);
            if (!f.exists() || f.length() == 0) { lastReadFailed = false; return out; }
            if (f.length() > 4 * 1024 * 1024) { lastReadFailed = true; return null; }
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < bytes.length
                        && (n = in.read(bytes, off, bytes.length - off)) > 0) {
                    off += n;
                }
            }
            JSONArray arr = new JSONArray(
                new String(bytes, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(Entry.fromJson(o));
            }
            lastReadFailed = false;
        } catch (Throwable t) {
            lastReadFailed = true;
            return null;
        }
        return out;
    }

    public static List<Entry> list(Context ctx) {
        // Read-only: metadata writes are atomic renames, so a plain
        // read is safe cross-process and avoids rewriting on every poll.
        List<Entry> out;
        synchronized (Downloads.class) { out = readLocked(ctx); }
        if (out == null) out = new ArrayList<>();
        out.sort((a, b) -> Long.compare(b.created, a.created));
        return out;
    }

    public static Entry get(Context ctx, String id) {
        for (Entry e : list(ctx)) if (e.id.equals(id)) return e;
        return null;
    }

    private static void update(Context ctx, String id,
                               java.util.function.Consumer<Entry> fn) {
        mutate(ctx, list -> {
            for (Entry e : list) if (e.id.equals(id)) fn.accept(e);
        });
    }

    // v30: live http connections in THIS process, so Cancel can
    // disconnect a stalled read immediately instead of waiting for
    // the next chunk / 60s read timeout. Cross-process cancels
    // still go through the metadata flag checked per chunk.
    private static final Map<String, HttpURLConnection> ACTIVE_HTTP =
        new ConcurrentHashMap<>();

    public static void requestCancel(Context ctx, String id) {
        // v51: immediate terminal UI; engine complete() is
        // terminal-guarded so it cannot flip back.
        update(ctx, id, e -> {
            if ("downloading".equals(e.status)) {
                e.cancelRequested = true;
                e.status = "cancelled";
                e.finished = System.currentTimeMillis();
                e.updated = e.finished;
            }
        });
        Entry cur = get(ctx, id);
        if (cur != null) notifyProgress(ctx, cur);
        HttpURLConnection conn = ACTIVE_HTTP.get(id);
        if (conn != null) {
            try { conn.disconnect(); } catch (Throwable ignored) { }
        }
        BlobSession s = BLOB_SESSIONS.get(id);
        if (s != null) {
            // Same-process blob: finish now instead of waiting for
            // a chunk that may never come (page stalled).
            killBlobSession(ctx, id);
            complete(ctx, s.entry, "cancelled", "");
        }
        Diagnostics.log("download cancel requested id=" + shortId(id));
    }

    /** v30: fail "downloading" entries whose heartbeat stopped
     *  (owning process killed, app swiped away, slot closed).
     *  180s is safely above the http 60s read timeout and the
     *  blob 90s stall sweep, so a live slow download is never
     *  failed by another process polling this. */
    public static void sweepStale(Context ctx) {
        try {
            long now = System.currentTimeMillis();
            for (Entry e : list(ctx)) {
                if (!"downloading".equals(e.status)) continue;
                if (BLOB_SESSIONS.containsKey(e.id)
                        || ACTIVE_HTTP.containsKey(e.id)) continue;
                long beat = Math.max(e.updated, e.created);
                if (beat > 0 && now - beat > 180_000L) {
                    e.status = "failed";
                    e.finished = now;
                    e.updated = now;
                    e.error = "download interrupted (app or slot "
                        + "closed) — tap Retry";
                    update(ctx, e.id, cur -> {
                        if ("downloading".equals(cur.status)) {
                            cur.status = "failed";
                            cur.finished = now;
                            cur.updated = now;
                            cur.error = e.error;
                        }
                    });
                    // v51: delete orphan MediaStore pending row.
                    if (e.uri != null && e.uri.startsWith("content://")) {
                        try { ctx.getContentResolver().delete(
                            Uri.parse(e.uri), null, null); }
                        catch (Throwable ignored) { }
                    }
                    Diagnostics.log("download stale-swept name=" + e.name);
                    notifyProgress(ctx, e);
                }
            }
        } catch (Throwable ignored) { }
    }

    public static void remove(Context ctx, String id) {
        mutate(ctx, list -> list.removeIf(e -> e.id.equals(id)));
    }

    private static boolean cancelWanted(Context ctx, String id) {
        Entry e = get(ctx, id);
        if (e != null) return e.cancelRequested;
        // Missing entry = deleted/cancelled, UNLESS metadata was
        // unreadable (v27: corruption must not cancel healthy jobs).
        return !lastReadFailed;
    }

    private static String shortId(String id) {
        return id == null || id.length() <= 8 ? String.valueOf(id)
            : id.substring(0, 8);
    }

    // ---------- filename / mime helpers ----------

    public static String sanitizeName(String name) {
        if (name == null) name = "";
        // Path separators, shell/glob chars, control chars and
        // Unicode format chars (incl. bidi overrides like U+202E,
        // which can visually spoof a file extension) all go.
        name = name.trim().replaceAll(
            "[\\\\/:*?\"<>|\\p{Cntrl}\\p{Cf}]", "_");
        while (name.startsWith(".")) name = name.substring(1);
        // v30: trailing dots/spaces get stripped by MediaStore /
        // filesystems, leaving list name != real file name.
        while (name.endsWith(".") || name.endsWith(" ")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty()) name = "download";
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            if (ext.length() > 12) ext = "";
            name = name.substring(0, 120 - ext.length()) + ext;
        }
        return name;
    }

    public static String nameFromDisposition(String cd) {
        if (cd == null) return null;
        try {
            String lower = cd.toLowerCase(Locale.ROOT);
            int star = lower.indexOf("filename*=");
            if (star >= 0) {
                String v = cd.substring(star + 10).trim();
                int semi = v.indexOf(';');
                if (semi >= 0) v = v.substring(0, semi);
                v = v.replaceAll("^\"|\"$", "");
                int q1 = v.indexOf('\'');
                int q2 = q1 < 0 ? -1 : v.indexOf('\'', q1 + 1);
                if (q2 >= 0) v = v.substring(q2 + 1);
                return URLDecoder.decode(v, "UTF-8");
            }
            int idx = lower.indexOf("filename=");
            if (idx >= 0) {
                String v = cd.substring(idx + 9).trim();
                int semi = v.indexOf(';');
                if (semi >= 0) v = v.substring(0, semi);
                return v.replaceAll("^\"|\"$", "");
            }
        } catch (Throwable ignored) { }
        return null;
    }

    public static String ensureExtension(String name, String mime) {
        name = sanitizeName(name);
        if (name.contains(".")) return name;
        String ext = null;
        try {
            ext = mime == null ? null
                : MimeTypeMap.getSingleton().getExtensionFromMimeType(
                    mime.split(";")[0].trim());
        } catch (Throwable ignored) { }
        if (ext == null && "application/vnd.android.package-archive".equals(mime)) {
            ext = "apk";
        }
        if (ext == null) return name;
        // Appending must not push past the sanitize cap: re-cap
        // preserving the extension just added.
        return sanitizeName(name + "." + ext);
    }

    public static String mimeForName(String name, String fallback) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot > 0) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            if ("apk".equals(ext)) {
                return "application/vnd.android.package-archive";
            }
            String m = null;
            try {
                m = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(ext);
            } catch (Throwable ignored) { }
            if (m != null) return m;
        }
        return fallback == null || fallback.isEmpty()
            ? "application/octet-stream" : fallback.split(";")[0].trim();
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) return "?";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024f);
        }
        return String.format(Locale.ROOT, "%.1f MB",
            bytes / (1024f * 1024f));
    }

    // ---------- storage sink (MediaStore Downloads/znode) ----------

    private static final class Sink {
        Uri uri;
        File file;
        OutputStream out;
    }

    private static Sink openSink(Context ctx, Entry e) throws Exception {
        Sink s = new Sink();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, e.name);
            v.put(MediaStore.Downloads.MIME_TYPE, e.mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/znode");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            s.uri = ctx.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (s.uri == null) throw new Exception("MediaStore insert failed");
            // v30 duplicate filename: MediaStore auto-renames to
            // "name (1).ext"; read the real display name back so
            // the Downloads list matches the file on disk.
            try (android.database.Cursor c = ctx.getContentResolver()
                    .query(s.uri, new String[]{
                        MediaStore.Downloads.DISPLAY_NAME},
                        null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String real = c.getString(0);
                    if (real != null && !real.isEmpty()) e.name = real;
                }
            } catch (Throwable ignored) { }
            try {
                s.out = ctx.getContentResolver().openOutputStream(s.uri, "w");
            } catch (Exception ex) {
                try { ctx.getContentResolver().delete(s.uri, null, null); }
                catch (Throwable ignored) { }
                throw ex;
            }
            if (s.out == null) {
                try { ctx.getContentResolver().delete(s.uri, null, null); }
                catch (Throwable ignored) { }
                throw new Exception("MediaStore open failed");
            }
        } else {
            File dir = new File(ctx.getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS), "znode");
            if (!dir.exists()) dir.mkdirs();
            s.file = uniqueFile(dir, e.name);
            e.name = s.file.getName();
            s.out = new FileOutputStream(s.file);
            s.uri = ZnodeFileProvider.uriFor(ctx, s.file);
        }
        e.uri = s.uri.toString();
        e.path = s.file == null ? "" : s.file.getAbsolutePath();
        // v51: persist sink URI immediately so process-death
        // sweep can delete the pending orphan.
        progress(ctx, e, true);
        return s;
    }

    private static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return f;
    }

    private static void finishSink(Context ctx, Sink s, boolean ok) {
        try { if (s.out != null) s.out.close(); } catch (Throwable ignored) { }
        if (Build.VERSION.SDK_INT >= 29 && s.uri != null) {
            if (ok) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                try {
                    int n = ctx.getContentResolver().update(
                        s.uri, v, null, null);
                    if (n == 0) Diagnostics.log(
                        "download sink publish update=0 uri-kept");
                } catch (Throwable t) {
                    Diagnostics.log("download sink publish failed: " + t);
                }
            } else {
                try {
                    ctx.getContentResolver().delete(s.uri, null, null);
                } catch (Throwable ignored) { }
            }
        } else if (!ok && s.file != null) {
            s.file.delete();
        }
    }

    // ---------- notifications ----------

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager)
            ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL,
            "znode downloads", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
    }

    private static int notifId(String id) {
        return 7000 + (id.hashCode() & 0x3fffff); // v27: was %900, collisions cancelled wrong download
    }

    private static volatile boolean notifDeniedLogged = false;
    private static volatile boolean notifAsked = false;

    /** v30: POST_NOTIFICATIONS was declared but never requested,
     *  so on Android 13+ download notifications silently never
     *  appeared for fresh testers. Ask once, in context, at the
     *  first download start (Activity contexts only). */
    private static void maybeRequestNotifPermission(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < 33) return;
            if (!(ctx instanceof android.app.Activity)) return;
            if (ctx.checkSelfPermission(
                    "android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            if (notifAsked) return;
            notifAsked = true;
            ((android.app.Activity) ctx).requestPermissions(
                new String[]{"android.permission.POST_NOTIFICATIONS"},
                4711);
        } catch (Throwable ignored) { }
    }

    private static void notifyProgress(Context ctx, Entry e) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission(
                        "android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager
                            .PERMISSION_GRANTED) {
                // Bubble/Downloads screen still show progress; the
                // system notification is simply unavailable.
                if (!notifDeniedLogged) {
                    notifDeniedLogged = true;
                    Diagnostics.log("download notifications not "
                        + "permitted; bubble only");
                }
                return;
            }
            ensureChannel(ctx);
            NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent open = new Intent(ctx, MainActivity.class);
            open.putExtra("openTab", "downloads");
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, notifId(e.id),
                open, PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL)
                : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(e.name)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true);
            if ("downloading".equals(e.status)) {
                b.setContentText(e.total > 0
                    ? formatSize(e.downloaded) + " / " + formatSize(e.total)
                    : formatSize(e.downloaded));
                b.setProgress(e.total > 0 ? 100 : 0,
                    e.total > 0
                        ? (int) Math.min(100, e.downloaded * 100 / e.total)
                        : 0,
                    e.total <= 0);
                b.setOngoing(true);
                Intent cancel = new Intent(ctx, DownloadCancelReceiver.class);
                cancel.setAction(DownloadCancelReceiver.ACTION);
                cancel.putExtra("id", e.id);
                PendingIntent ci = PendingIntent.getBroadcast(ctx,
                    notifId(e.id) + 5000, cancel,
                    PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    "Cancel", ci);
            } else if ("done".equals(e.status)) {
                b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentText("Downloaded • " + formatSize(e.downloaded)
                        + " — tap to open Downloads")
                    .setAutoCancel(true);
            } else {
                b.setContentText("Download " + e.status
                    + (e.error.isEmpty() ? "" : ": " + e.error))
                    .setAutoCancel(true);
            }
            nm.notify(notifId(e.id), b.build());
        } catch (Throwable ignored) { }
    }

    // ---------- entry lifecycle ----------

    private static Entry newEntry(Context ctx, int slot, String scheme,
                                  String name, String mime, long total) {
        Entry e = new Entry();
        e.id = UUID.randomUUID().toString();
        e.slot = slot;
        e.scheme = scheme;
        e.mime = mimeForName(name, mime);
        e.name = ensureExtension(name, e.mime);
        e.mime = mimeForName(e.name, e.mime);
        e.total = total;
        e.created = System.currentTimeMillis();
        e.updated = e.created;
        mutate(ctx, list -> list.add(e));
        COUNT_STARTS.incrementAndGet();
        maybeRequestNotifPermission(ctx);
        Diagnostics.log(DownloadPolicy.stageLine(slot,
            DownloadPolicy.STAGE_QUEUED, scheme, e.name,
            "total=" + total));
        notifyProgress(ctx, e);
        return e;
    }

    private static void progress(Context ctx, Entry e, boolean force) {
        e.updated = System.currentTimeMillis();
        update(ctx, e.id, cur -> {
            if (!"downloading".equals(cur.status)) return;
            cur.downloaded = e.downloaded;
            cur.total = e.total;
            cur.name = e.name;
            cur.mime = e.mime;
            cur.uri = e.uri;
            cur.path = e.path;
            cur.updated = e.updated;
        });
        notifyProgress(ctx, e);
    }

    private static void complete(Context ctx, Entry e, String status,
                                 String error) {
        e.status = status;
        e.finished = System.currentTimeMillis();
        e.updated = e.finished;
        e.error = error == null ? "" : error;
        boolean[] applied = {false};
        update(ctx, e.id, cur -> {
            // v51 terminal guard: cancelled/done/failed never
            // resurrects or flips from a late engine callback.
            if (!"downloading".equals(cur.status)
                    && !cur.status.equals(e.status)) return;
            applied[0] = true;
            cur.status = e.status;
            cur.finished = e.finished;
            cur.updated = e.updated;
            cur.error = e.error;
            cur.downloaded = e.downloaded;
            cur.total = e.total;
            cur.name = e.name;
            cur.mime = e.mime;
            cur.uri = e.uri;
            cur.path = e.path;
        });
        if (!applied[0]) {
            Diagnostics.log("download complete ignored terminal name="
                + e.name + " wanted=" + status);
            return;
        }
        if ("done".equals(status)) COUNT_DONE.incrementAndGet();
        else if ("cancelled".equals(status))
            COUNT_CANCELLED.incrementAndGet();
        else COUNT_FAILED.incrementAndGet();
        Diagnostics.log(DownloadPolicy.stageLine(e.slot, status,
            e.scheme, e.name, "size=" + e.downloaded
            + (e.error.isEmpty() ? "" : " error=" + e.error)));
        notifyProgress(ctx, e);
    }

    private static void copyStream(Context ctx, Entry e, InputStream in,
                                   Sink sink) throws Exception {
        byte[] buf = new byte[65536];
        long lastProgress = 0;
        long lastCancelCheck = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            if (e.downloaded + n > MAX_BYTES) {
                throw new Exception("file larger than 100 MB limit");
            }
            sink.out.write(buf, 0, n);
            e.downloaded += n;
            long now = System.currentTimeMillis();
            if (now - lastCancelCheck > 500) {
                lastCancelCheck = now;
                if (cancelWanted(ctx, e.id)) {
                    throw new CancelledException();
                }
            }
            if (now - lastProgress > 400) {
                lastProgress = now;
                progress(ctx, e, false);
            }
        }
        sink.out.flush();
    }

    private static final class CancelledException extends Exception { }

    // ---------- https ----------

    public static Entry startHttp(Context ctx, int slot, String url,
                                  String userAgent, String contentDisposition,
                                  String mime, long len, String nameHint) {
        return startHttp(ctx, slot, url, userAgent, contentDisposition,
            mime, len, nameHint, true);
    }

    /**
     * v29: public downloads (app update APK) must not carry slot
     * cookies — and must not touch CookieManager from the main
     * process, which has no WebView data-directory suffix.
     */
    /** v47 profile download: explicit cookie header captured from
     *  the agent's own profile (sent only to muse.ai hosts). */
    public static Entry startHttpProfile(Context ctx, int slot,
            String url, String userAgent, String contentDisposition,
            String mime, long len, String nameHint, String cookie) {
        String name = nameHint;
        if (name == null || name.isEmpty())
            name = nameFromDisposition(contentDisposition);
        if (name == null || name.isEmpty())
            name = URLUtil.guessFileName(url, contentDisposition, mime);
        Entry e = newEntry(ctx, slot, "https", name, mime, len);
        POOL.execute(() -> downloadHttp(ctx, e, url, userAgent,
            true, cookie == null ? "" : cookie));
        return e;
    }

    public static Entry startHttp(Context ctx, int slot, String url,
                                  String userAgent, String contentDisposition,
                                  String mime, long len, String nameHint,
                                  boolean sendCookies) {
        String name = nameHint;
        if (name == null || name.isEmpty()) {
            name = nameFromDisposition(contentDisposition);
        }
        if (name == null || name.isEmpty()) {
            name = URLUtil.guessFileName(url, contentDisposition, mime);
        }
        Entry e = newEntry(ctx, slot, "https", name, mime, len);
        POOL.execute(() -> downloadHttp(ctx, e, url, userAgent,
            sendCookies));
        return e;
    }

    private static void downloadHttp(Context ctx, Entry e, String url,
                                     String userAgent) {
        downloadHttp(ctx, e, url, userAgent, true);
    }

    private static void downloadHttp(Context ctx, Entry e, String url,
                                     String userAgent,
                                     boolean sendCookies) {
        downloadHttp(ctx, e, url, userAgent, sendCookies, null);
    }

    private static void downloadHttp(Context ctx, Entry e, String url,
                                     String userAgent,
                                     boolean sendCookies,
                                     String cookieOverride) {
        Sink sink = null;
        try {
            String current = url;
            HttpURLConnection conn = null;
            for (int hop = 0; hop <= 5; hop++) {
                conn = (HttpURLConnection) new URL(current).openConnection();
                ACTIVE_HTTP.put(e.id, conn);
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                if (userAgent != null) {
                    conn.setRequestProperty("User-Agent", userAgent);
                }
                // Slot cookies per hop (redirects may land on a signed
                // CDN URL; only send cookies that belong to that host).
                // Public update downloads skip cookies entirely (v29).
                if (sendCookies) try {
                    String cookies = cookieOverride != null
                        ? (EngineProfiles.isMuseHttps(current)
                            ? cookieOverride : null)
                        : CookieManager.getInstance().getCookie(current);
                    if (cookies != null && !cookies.isEmpty()) {
                        conn.setRequestProperty("Cookie", cookies);
                    }
                } catch (Throwable ignored) { }
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null) throw new Exception("redirect without location");
                    String next = new URL(new URL(current), loc).toString();
                    if (current.startsWith("https://")
                            && next.startsWith("http://"))
                        throw new Exception(
                            "blocked insecure redirect");
                    current = next;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    // v51 plain code: 401/403 = wrong cookie jar /
                    // expired session, named honestly for retry.
                    throw new Exception(DownloadPolicy.plainFailure(
                        DownloadPolicy.httpFailCode(code),
                        "server returned " + code));
                }
                break;
            }
            if (conn == null) throw new Exception("no connection");
            int lastCode = conn.getResponseCode();
            if (lastCode >= 300 && lastCode < 400) {
                throw new Exception("too many redirects");
            }
            String cdName = nameFromDisposition(
                conn.getHeaderField("Content-Disposition"));
            if (cdName != null && !cdName.isEmpty()) e.name = cdName;
            String ct = conn.getContentType();
            if (ct != null) e.mime = mimeForName(e.name, ct);
            e.name = ensureExtension(e.name, e.mime);
            e.mime = mimeForName(e.name, e.mime);
            long len = conn.getContentLengthLong();
            if (len > 0) e.total = len;
            if (e.total > MAX_BYTES) {
                throw new Exception("file larger than 100 MB limit");
            }
            // v51: a 200 text/html for a non-html file is a
            // login/error page, not the file. Fail honestly
            // instead of saving it as "done".
            if (DownloadPolicy.looksLikeLoginPage(ct, e.name, null)) {
                throw new Exception(DownloadPolicy.plainFailure(
                    "auth", null));
            }
            Diagnostics.log(DownloadPolicy.stageLine(e.slot,
                DownloadPolicy.STAGE_FETCHING, e.scheme, e.name,
                "total=" + e.total));
            sink = openSink(ctx, e);
            progress(ctx, e, true);
            try (InputStream in = conn.getInputStream()) {
                copyStream(ctx, e, in, sink);
            }
            if (e.total > 0 && e.downloaded != e.total) {
                throw new Exception("incomplete download: " + e.downloaded
                    + " of " + e.total + " bytes");
            }
            finishSink(ctx, sink, true);
            sink = null;
            if (e.total < 0) e.total = e.downloaded;
            complete(ctx, e, "done", "");
        } catch (CancelledException c) {
            if (sink != null) finishSink(ctx, sink, false);
            complete(ctx, e, "cancelled", "");
        } catch (Throwable t) {
            if (sink != null) finishSink(ctx, sink, false);
            // v30: Cancel disconnects the socket, which surfaces
            // here as an IOException — report cancelled, not failed.
            if (cancelWanted(ctx, e.id)) {
                complete(ctx, e, "cancelled", "");
            } else {
                complete(ctx, e, "failed",
                    t.getMessage() == null ? t.getClass().getSimpleName()
                        : t.getMessage());
            }
        } finally {
            ACTIVE_HTTP.remove(e.id);
        }
    }

    // ---------- data: ----------

    public static Entry startData(Context ctx, int slot, String url,
                                  String nameHint, String mimeHint) {
        Entry e = newEntry(ctx, slot, "data",
            nameHint == null || nameHint.isEmpty() ? "download" : nameHint,
            mimeHint, -1);
        POOL.execute(() -> {
            Sink sink = null;
            try {
                int comma = url.indexOf(',');
                if (comma < 0) throw new Exception("bad data URL");
                String header = url.substring(5, comma);
                String data = url.substring(comma + 1);
                String mime = header.split(";")[0];
                if (!mime.isEmpty()) e.mime = mimeForName(e.name, mime);
                e.name = ensureExtension(e.name, e.mime);
                if (data.length() > MAX_BYTES * 4L / 3 + 1024) {
                    throw new Exception("file larger than 100 MB limit");
                }
                byte[] bytes = header.toLowerCase(Locale.ROOT)
                        .contains("base64")
                    ? Base64.decode(data, Base64.DEFAULT)
                    : URLDecoder.decode(data, "UTF-8")
                        .getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_BYTES) {
                    throw new Exception("file larger than 100 MB limit");
                }
                e.total = bytes.length;
                sink = openSink(ctx, e);
                copyStream(ctx, e, new ByteArrayInputStream(bytes), sink);
                finishSink(ctx, sink, true);
                sink = null;
                complete(ctx, e, "done", "");
            } catch (CancelledException c) {
                if (sink != null) finishSink(ctx, sink, false);
                complete(ctx, e, "cancelled", "");
            } catch (Throwable t) {
                if (sink != null) finishSink(ctx, sink, false);
                complete(ctx, e, "failed",
                    t.getMessage() == null ? t.getClass().getSimpleName()
                        : t.getMessage());
            }
        });
        return e;
    }

    // ---------- blob: (JS fetch inside page, chunked bridge) ----------

    private static final class BlobSession {
        Entry entry;
        Sink sink;
        int expectedSeq = 0;
        long lastProgress = 0;
        volatile long lastActivity = System.currentTimeMillis();
        volatile boolean dead = false;
    }

    public static Entry startBlob(Context ctx, int slot, String nameHint,
                                  String mimeHint) {
        Entry e = newEntry(ctx, slot, "blob",
            nameHint == null || nameHint.isEmpty() ? "download" : nameHint,
            mimeHint, -1);
        BlobSession s = new BlobSession();
        s.entry = e;
        BLOB_SESSIONS.put(e.id, s);
        return e;
    }

    public static void blobChunk(Context ctx, String id, int seq,
                                 long total, String mime, String b64) {
        BlobSession s = BLOB_SESSIONS.get(id);
        if (s == null) return;
        try {
            synchronized (s) {
                if (s.dead || BLOB_SESSIONS.get(id) != s) return;
                s.lastActivity = System.currentTimeMillis();
                if (seq != s.expectedSeq) {
                    blobFail(ctx, id, "chunk out of order");
                    return;
                }
                s.expectedSeq++;
                Entry e = s.entry;
                if (total > 0) e.total = total;
                if (e.total > MAX_BYTES) {
                    blobFail(ctx, id, "file larger than 100 MB limit");
                    return;
                }
                if (s.sink == null) {
                    if (mime != null && !mime.isEmpty()) {
                        e.mime = mimeForName(e.name, mime);
                        e.name = ensureExtension(e.name, e.mime);
                    }
                    s.sink = openSink(ctx, e);
                    progress(ctx, e, true);
                }
                byte[] part = Base64.decode(b64, Base64.DEFAULT);
                if (e.downloaded + part.length > MAX_BYTES) {
                    blobFail(ctx, id, "file larger than 100 MB limit");
                    return;
                }
                s.sink.out.write(part);
                e.downloaded += part.length;
                if (cancelWanted(ctx, id)) {
                    Sink sink = s.sink;
                    BLOB_SESSIONS.remove(id);
                    finishSink(ctx, sink, false);
                    complete(ctx, e, "cancelled", "");
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - s.lastProgress > 400) {
                    s.lastProgress = now;
                    progress(ctx, e, false);
                }
            }
        } catch (Throwable t) {
            blobFail(ctx, id,
                t.getMessage() == null ? t.getClass().getSimpleName()
                    : t.getMessage());
        }
    }

    public static void blobDone(Context ctx, String id) {
        BlobSession s = BLOB_SESSIONS.remove(id);
        if (s == null) return;
        synchronized (s) {
            if (s.dead) return;
            s.dead = true;
            try {
                if (s.entry.total > 0
                        && s.entry.downloaded != s.entry.total) {
                    throw new Exception("incomplete download: "
                        + s.entry.downloaded + " of " + s.entry.total
                        + " bytes");
                }
                if (s.sink == null) {
                    // Zero-byte blob: still create the file honestly.
                    s.sink = openSink(ctx, s.entry);
                }
                s.sink.out.flush();
                finishSink(ctx, s.sink, true);
                if (s.entry.total < 0) s.entry.total = s.entry.downloaded;
                complete(ctx, s.entry, "done", "");
            } catch (Throwable t) {
                if (s.sink != null) finishSink(ctx, s.sink, false);
                complete(ctx, s.entry, "failed",
                    t.getMessage() == null ? t.getClass().getSimpleName()
                        : t.getMessage());
            }
        }
    }

    public static void blobFail(Context ctx, String id, String reason) {
        BlobSession s = BLOB_SESSIONS.remove(id);
        if (s == null) return;
        synchronized (s) {
            if (s.dead) return;
            s.dead = true;
            if (s.sink != null) finishSink(ctx, s.sink, false);
            complete(ctx, s.entry, "failed", reason);
        }
    }

    /** v27 audit: replacing a blob session must close the old sink
     *  and mark it dead so in-flight chunks cannot publish. */
    private static void killBlobSession(Context ctx, String id) {
        BlobSession old = BLOB_SESSIONS.remove(id);
        if (old == null) return;
        synchronized (old) {
            old.dead = true;
            if (old.sink != null) finishSink(ctx, old.sink, false);
        }
    }

    /** v27: fail blob sessions with no chunk for 45s (v51:
     *  was 90s — a dead page left the bubble spinning too long;
     *  real chunk streams gap far below this). Called from
     *  bubble/main polls. */
    public static void sweepStaleBlobs(Context ctx) {
        long now = System.currentTimeMillis();
        for (java.util.Map.Entry<String, BlobSession> en
                : BLOB_SESSIONS.entrySet()) {
            if (now - en.getValue().lastActivity > 45000L) {
                blobFail(ctx, en.getKey(),
                    DownloadPolicy.plainFailure("stalled", null));
            }
        }
    }

    /** v19: reset a failed blob entry for retry in its slot page. */
    public static boolean resetBlob(Context ctx, String id) {
        Entry e = get(ctx, id);
        if (e == null) return false;
        e.status = "downloading"; e.error = ""; e.downloaded = 0;
        e.total = -1; e.finished = 0; e.cancelRequested = false; e.uri = ""; e.path = "";
        e.updated = System.currentTimeMillis();
        update(ctx, id, cur -> {
            cur.status = "downloading"; cur.error = "";
            cur.downloaded = 0; cur.total = -1;
            cur.finished = 0; cur.cancelRequested = false; cur.uri = ""; cur.path = "";
            cur.updated = e.updated;
        });
        killBlobSession(ctx, id);
        BlobSession bs = new BlobSession(); bs.entry = e;
        BLOB_SESSIONS.put(id, bs);
        Diagnostics.log("download retry slot" + e.slot
            + " scheme=blob name=" + e.name);
        notifyProgress(ctx, e);
        return true;
    }

    /** v19: same entry, https layer (alt link found beside blob). */
    public static boolean convertToHttp(Context ctx, String id,
                                        String url, String userAgent) {
        Entry e = get(ctx, id);
        if (e == null) return false;
        killBlobSession(ctx, id);
        e.scheme = "https"; e.status = "downloading"; e.error = "";
        e.downloaded = 0; e.total = -1; e.finished = 0; e.cancelRequested = false;
        e.updated = System.currentTimeMillis();
        update(ctx, id, cur -> {
            cur.scheme = "https"; cur.status = "downloading";
            cur.error = ""; cur.downloaded = 0; cur.total = -1;
            cur.finished = 0; cur.cancelRequested = false;
            cur.updated = e.updated;
        });
        Diagnostics.log("download layer slot" + e.slot
            + " scheme=https name=" + e.name + " via=alt-link");
        POOL.execute(() -> downloadHttp(ctx, e, url, userAgent));
        return true;
    }

    /** v51: alt-https layer with the agent profile's cookies
     *  (convertToHttp's shared-jar path is legacy-slot only). */
    public static boolean convertToHttpProfile(Context ctx, String id,
            String url, String userAgent, String cookie) {
        Entry e = get(ctx, id);
        if (e == null) return false;
        killBlobSession(ctx, id);
        e.scheme = "https"; e.status = "downloading"; e.error = "";
        e.downloaded = 0; e.total = -1; e.finished = 0;
        e.cancelRequested = false;
        e.updated = System.currentTimeMillis();
        update(ctx, id, cur -> {
            cur.scheme = "https"; cur.status = "downloading";
            cur.error = ""; cur.downloaded = 0; cur.total = -1;
            cur.finished = 0; cur.cancelRequested = false;
            cur.updated = e.updated;
        });
        Diagnostics.log(DownloadPolicy.stageLine(e.slot,
            DownloadPolicy.STAGE_FETCHING, "https", e.name,
            "via=alt-link-profile"));
        POOL.execute(() -> downloadHttp(ctx, e, url, userAgent,
            true, cookie == null ? "" : cookie));
        return true;
    }

    /** v19: honest final failure for an existing entry. */
    public static void markFailed(Context ctx, String id, String reason) {
        Entry e = get(ctx, id);
        if (e == null) return;
        // v30: kill (close sink + mark dead), not just remove —
        // a bare remove leaked the pending MediaStore file and
        // let in-flight chunks keep writing to it.
        killBlobSession(ctx, id);
        complete(ctx, e, "failed", reason);
    }

    /** Immediate honest failure entry (unsupported scheme etc.). */
    public static Entry failNow(Context ctx, int slot, String scheme,
                                String name, String reason) {
        Entry e = newEntry(ctx, slot, scheme,
            name == null || name.isEmpty() ? "download" : name, null, -1);
        complete(ctx, e, "failed", reason);
        return e;
    }

    /** v37: mark an entry as the update APK with the SHA-256 the
     *  release notes promised ("" when none). Call right after
     *  startHttp for an update download; openEntry then verifies
     *  package + newer versionCode + signer + this hash before
     *  showing any install prompt. */
    public static void expectUpdate(Context ctx, String entryId,
                                    String sha256) {
        if (entryId == null || entryId.isEmpty()) return;
        update(ctx, entryId, cur -> cur.updateSha256 =
            sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT));
    }

    /** v20: open/install a finished entry (shared by Downloads screen
     *  and floating bubble). Android confirms every APK install. */
    public static void openEntry(android.app.Activity act, Entry e) {
        if (act == null || e == null) return;
        android.net.Uri uri = null;
        if (e.uri != null && !e.uri.isEmpty()) uri = android.net.Uri.parse(e.uri);
        else if (e.path != null && !e.path.isEmpty())
            uri = ZnodeFileProvider.uriFor(act, new File(e.path));
        if (uri == null) {
            TopToast.show(act, "File is missing", true);
            return;
        }
        // v30: file deleted outside znode (Files app) used to fall
        // through to a misleading "No app can open" toast.
        try (android.database.Cursor c = act.getContentResolver()
                .query(uri, null, null, null, null)) {
            if (c != null && !c.moveToFirst()) {
                TopToast.show(act,
                    "File is missing (deleted outside znode?)", true);
                return;
            }
        } catch (Throwable ignored) { }
        if (e.isApk()) {
            // v37: an APK claiming to be znode itself (or carrying
            // a release-note SHA-256 expectation) must verify —
            // package, newer versionCode, signer cert, file hash —
            // before any install prompt. Other apps' APKs keep the
            // old behaviour (Android asks, user decides).
            final android.net.Uri openUri = uri;
            // v51: immediate feedback; verify hashes whole file.
            TopToast.show(act, "Checking APK\u2026");
            UpdateCheck.verifyAsync(act, openUri, e.path, null,
                e.updateSha256, v -> {
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (v.isZnode && !v.ok) {
                        Ui.builder(act)
                            .setTitle("Update did not verify")
                            .setMessage(v.reason)
                            .setPositiveButton("OK", null)
                            .show();
                        return;
                    }
                    launchOpen(act, e, openUri);
                });
            return;
        }
        launchOpen(act, e, uri);
    }

    private static void launchOpen(android.app.Activity act, Entry e,
                                   android.net.Uri uri) {
        if (e.isApk() && android.os.Build.VERSION.SDK_INT >= 26
                && !act.getPackageManager().canRequestPackageInstalls()) {
            Ui.builder(act)
                .setTitle("Allow installs from znode?")
                .setMessage("Android needs your permission before znode "
                    + "can open an APK installer. Allow it on the next "
                    + "screen, come back, and tap the APK again. "
                    + "Android still asks before every install.")
                .setPositiveButton("Open settings", (d, w) -> {
                    try {
                        Intent i = new Intent(
                            android.provider.Settings
                                .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            android.net.Uri.parse("package:"
                                + act.getPackageName()));
                        act.startActivity(i);
                    } catch (Throwable t) {
                        TopToast.show(act, "Could not open install settings", true);
                    }
                })
                .setNegativeButton("Not now", null).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, e.mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            Diagnostics.log("download open name=" + e.name
                + " apk=" + e.isApk());
        } catch (Throwable t) {
            TopToast.show(act, "No app can open " + e.name, true);
            Diagnostics.log("download open failed name=" + e.name + ": " + t);
        }
    }
}
