package com.shafayat.javrimulti;

import android.app.Application;
import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Bounded on-phone diagnostics log (app-private file, shared by all
 * processes of this app). Records crashes, renderer-gone events,
 * avatar/name grab results and team-job failures — never chat content.
 * The user can view/copy/share/clear it from About > Diagnostics.
 */
public final class Diagnostics {
    private Diagnostics() { }

    private static final int MAX_BYTES = 200 * 1024;
    private static Context appCtx;
    private static boolean handlerInstalled = false;

    public static synchronized void init(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (handlerInstalled) return;
        handlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous =
            Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                log("CRASH thread=" + thread.getName() + "\n" + sw.toString());
            } catch (Throwable ignored) { }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    private static File logFile() {
        if (appCtx == null) return null;
        return new File(appCtx.getFilesDir(), "diagnostics.log");
    }

    private static String processName() {
        try {
            String p = Application.getProcessName();
            return p == null ? "?" : p;
        } catch (Throwable e) {
            return "?";
        }
    }

    // v8 dedupe: identical events repeated within 30s (identity retries
    // flooded the log every 1-2s on the phone) are suppressed and counted;
    // the count is flushed when a different event arrives.
    private static String lastEvent = null;
    private static long lastEventAt = 0L;
    private static int suppressed = 0;

    // v47: writes on one background thread so logging never blocks
    // the UI thread (back-arrow path). Crashes stay synchronous.
    private static final java.util.concurrent.ExecutorService WRITER =
        java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread th = new Thread(r, "znode-diagnostics");
            th.setDaemon(true);
            return th;
        });
    public static void log(String event) {
        if (event != null && event.startsWith("CRASH")) {
            logSync(event);
            return;
        }
        final String ev = event;
        try { WRITER.execute(() -> logSync(ev)); }
        catch (Throwable ignored) { logSync(ev); }
    }
    private static void logSync(String event) {
        try {
            if (event != null && event.length() > 4000
                    && !event.startsWith("CRASH")) {
                event = event.substring(0, 4000) + "…[truncated]";
            }
            File f = logFile();
            if (f == null || event == null) return;
            synchronized (Diagnostics.class) {
                long now = System.currentTimeMillis();
                if (event.equals(lastEvent) && now - lastEventAt < 30000L
                        && !event.startsWith("CRASH")) {
                    suppressed++;
                    lastEventAt = now;
                    return;
                }
                if (suppressed > 0) {
                    writeLine(f, "(previous line repeated " + suppressed
                        + " more times, suppressed)");
                    suppressed = 0;
                }
                lastEvent = event;
                lastEventAt = now;
                writeLine(f, event);
            }
        } catch (Throwable ignored) {
            // Diagnostics must never crash the app.
        }
    }

    private static void writeLine(File f, String event) {
        try {
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                .format(new Date());
            String line = stamp + " [" + processName() + "] " + event + "\n";
            synchronized (Diagnostics.class) {
                // Bound the log: if it grows past the cap, keep the newest half.
                if (f.exists() && f.length() > MAX_BYTES
                        && !processName().contains(":")) {
                    String old = readAll(f);
                    if (old.length() > MAX_BYTES / 2) {
                        old = old.substring(old.length() - MAX_BYTES / 2);
                        int nl = old.indexOf('\n');
                        if (nl >= 0) old = old.substring(nl + 1);
                    }
                    try (FileOutputStream out = new FileOutputStream(f, false)) {
                        out.write(("[log trimmed]\n" + old).getBytes(StandardCharsets.UTF_8));
                    }
                }
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
        } catch (Throwable ignored) {
            // Diagnostics must never crash the app.
        }
    }

    private static String readAll(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                bos.write(chunk, 0, n);
                if (bos.size() > MAX_BYTES * 2) break;
            }
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable e) {
            return "";
        }
    }

    public static String read() {
        File f = logFile();
        if (f == null || !f.exists() || f.length() == 0) {
            return "(no diagnostics recorded yet)";
        }
        String text = readAll(f);
        return text.trim().isEmpty() ? "(no diagnostics recorded yet)" : text;
    }

    public static void clear() {
        try {
            File f = logFile();
            if (f != null) f.delete();
        } catch (Throwable ignored) { }
        log("diagnostics cleared by user");
    }
}
