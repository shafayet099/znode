package com.shafayat.javrimulti;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * v18 weekly-usage cache, shared by main + slot processes (same
 * file-lock + atomic-rename pattern as Downloads metadata).
 *
 * Honesty rules: percent is -1 (unknown, shown as "--%") until a real
 * value is scraped from the Muse page. A failed scrape never erases a
 * known value and never invents one; it only records the attempt.
 * Daily snapshots are znode's own record of what it saw each day, so
 * the 7-day chart shows honest empty days before v18 / on no-scrape
 * days.
 *
 * File: filesDir/usage.json
 * {showRings:true, slots:{"1":{percent,reset,updated,source,
 *   lastAttempt,lastReject,snapshots:{"2026-12-21":42}}}}
 */
public final class UsageStore {
    private UsageStore() { }

    public static final class Entry {
        public int percent = -1;          // 0..100 used, -1 = unknown
        public String reset = "";         // reset text as shown by Muse
        public long updated = 0L;         // when percent was scraped
        public String source = "";        // how it was parsed
        public long lastAttempt = 0L;
        public String lastReject = "";    // why last scrape found nothing
        public JSONObject snapshots = new JSONObject();

        public boolean known() { return percent >= 0 && percent <= 100; }
        public String percentLabel() { return known() ? percent + "%" : "--%"; }
        public String remainingLabel() {
            return known() ? (100 - percent) + "%" : "--%";
        }
    }

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), "usage.json");
    }

    // v47 cache: rail/home read usage per agent per rebuild; the
    // file only changes on record/attempt. Keyed by mtime+length.
    private static JSONObject cachedRoot;
    private static String cachedKey = "";
    private static JSONObject readRoot(Context ctx) {
        try {
            File cf = file(ctx);
            String key = cf.lastModified() + "|" + cf.length();
            synchronized (UsageStore.class) {
                if (cachedRoot != null && key.equals(cachedKey))
                    return cachedRoot;
            }
            JSONObject fresh = readRootUncached(ctx);
            synchronized (UsageStore.class) {
                cachedRoot = fresh; cachedKey = key;
            }
            return fresh;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }
    private static JSONObject readRootUncached(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.exists() || f.length() == 0 || f.length() > 512 * 1024) {
                return new JSONObject();
            }
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < bytes.length
                        && (n = in.read(bytes, off, bytes.length - off)) > 0) {
                    off += n;
                }
            }
            return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** Null = file exists but unreadable/corrupt; a mutation must
     *  never overwrite it with a partial root (v30). */
    private static JSONObject readRootForMutate(Context ctx) {
        File f = file(ctx);
        if (!f.exists() || f.length() == 0) return new JSONObject();
        try {
            if (f.length() > 512 * 1024) return null;
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < bytes.length
                        && (n = in.read(bytes, off, bytes.length - off)) > 0) {
                    off += n;
                }
            }
            return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return null;
        }
    }

    private interface Mutator { void apply(JSONObject root) throws Exception; }

    private static synchronized void mutate(Context ctx, Mutator m) {
        File lockFile = new File(ctx.getFilesDir(), "usage.lock");
        try (FileOutputStream fos = new FileOutputStream(lockFile, true);
             FileChannel ch = fos.getChannel();
             FileLock lock = ch.lock()) {
            JSONObject root = readRootForMutate(ctx);
            if (root == null) {
                Diagnostics.log("usage store unreadable; mutation skipped");
                return;
            }
            m.apply(root);
            synchronized (UsageStore.class) {
                cachedRoot = null; cachedKey = "";
            }
            File tmp = new File(ctx.getFilesDir(),
                "usage.json." + android.os.Process.myPid() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (!tmp.renameTo(file(ctx))) {
                // Never delete the only good copy on rename failure.
                try (FileOutputStream out = new FileOutputStream(file(ctx))) {
                    out.write(root.toString()
                        .getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            Diagnostics.log("usage store failed: " + t);
        }
    }

    /** v30: slot reset — forget that slot's usage (it belonged to
     *  the wiped login, not whoever logs in next). */
    public static void clearSlot(Context ctx, int slot) {
        mutate(ctx, root -> {
            JSONObject slots = root.optJSONObject("slots");
            if (slots != null) slots.remove(String.valueOf(slot));
        });
    }

    /** v47: usage belongs to the account; profile swap swaps it. */
    public static void swapSlots(Context ctx, int a, int b) {
        if (a == b) return;
        mutate(ctx, root -> {
            JSONObject slots = root.optJSONObject("slots");
            if (slots == null) return;
            JSONObject sa = slots.optJSONObject(String.valueOf(a));
            JSONObject sb = slots.optJSONObject(String.valueOf(b));
            if (sb == null) slots.remove(String.valueOf(a));
            else slots.put(String.valueOf(a), sb);
            if (sa == null) slots.remove(String.valueOf(b));
            else slots.put(String.valueOf(b), sa);
        });
    }

    private static JSONObject slotJson(JSONObject root, int slot,
                                       boolean create) throws Exception {
        JSONObject slots = root.optJSONObject("slots");
        if (slots == null) {
            if (!create) return null;
            slots = new JSONObject();
            root.put("slots", slots);
        }
        JSONObject s = slots.optJSONObject(String.valueOf(slot));
        if (s == null && create) {
            s = new JSONObject();
            slots.put(String.valueOf(slot), s);
        }
        return s;
    }

    /** Settings toggle, default ON. Stored in the shared file (not
     *  SharedPreferences) so slot processes read the same value. */
    public static boolean showRings(Context ctx) {
        try { return readRoot(ctx).optBoolean("showRings", true); }
        catch (Throwable t) { return true; }
    }

    public static void setShowRings(Context ctx, boolean show) {
        mutate(ctx, root -> root.put("showRings", show));
        Diagnostics.log("usage rings toggle=" + (show ? "on" : "off"));
    }

    public static Entry get(Context ctx, int slot) {
        Entry e = new Entry();
        try {
            JSONObject s = slotJson(readRoot(ctx), slot, false);
            if (s == null) return e;
            e.percent = s.optInt("percent", -1);
            if (e.percent < 0 || e.percent > 100) e.percent = -1;
            e.reset = s.optString("reset", "");
            e.updated = s.optLong("updated", 0L);
            e.source = s.optString("source", "");
            e.lastAttempt = s.optLong("lastAttempt", 0L);
            e.lastReject = s.optString("lastReject", "");
            JSONObject snap = s.optJSONObject("snapshots");
            if (snap != null) e.snapshots = snap;
        } catch (Throwable ignored) { }
        return e;
    }

    /** Record a real scraped value + today's snapshot. */
    public static void record(Context ctx, int slot, int percent,
                              String reset, String source) {
        if (percent < 0 || percent > 100) return;
        long now = System.currentTimeMillis();
        String today = dayKey(now);
        mutate(ctx, root -> {
            JSONObject s = slotJson(root, slot, true);
            s.put("percent", percent);
            if (reset != null && !reset.trim().isEmpty()) {
                s.put("reset", reset.trim());
            }
            s.put("updated", now);
            s.put("source", source == null ? "" : source);
            s.put("lastAttempt", now);
            s.put("lastReject", "");
            JSONObject snap = s.optJSONObject("snapshots");
            if (snap == null) { snap = new JSONObject(); s.put("snapshots", snap); }
            snap.put(today, percent);
            pruneSnapshots(snap, now);
        });
    }

    /** Record a scrape that found nothing. Keeps any known value. */
    public static void recordAttempt(Context ctx, int slot, String reject) {
        long now = System.currentTimeMillis();
        mutate(ctx, root -> {
            JSONObject s = slotJson(root, slot, true);
            s.put("lastAttempt", now);
            s.put("lastReject", reject == null ? "" : reject);
        });
    }

    private static void pruneSnapshots(JSONObject snap, long now) {
        // Keep ~35 days so the 7-day chart always has its window.
        String cutoff = dayKey(now - 35L * 24 * 3600 * 1000);
        List<String> drop = new ArrayList<>();
        Iterator<String> it = snap.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.compareTo(cutoff) < 0) drop.add(k);
        }
        for (String k : drop) snap.remove(k);
    }

    public static String dayKey(long ts) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            .format(new Date(ts));
    }

    /** Last 7 days (oldest first, today last): {dayKey, percent|-1}. */
    public static List<Object[]> last7Days(Entry e) {
        List<Object[]> out = new ArrayList<>();
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -6);
        for (int i = 0; i < 7; i++) {
            String key = dayKey(cal.getTimeInMillis());
            int p = e.snapshots.optInt(key, -1);
            if (p < 0 || p > 100) p = -1;
            out.add(new Object[]{key, p, cal.getTimeInMillis()});
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return out;
    }
}
