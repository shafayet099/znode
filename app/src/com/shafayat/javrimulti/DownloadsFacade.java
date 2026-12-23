package com.shafayat.javrimulti;

import android.app.Activity;
import android.content.Context;

import java.util.List;

/** v53 architecture seam: UI-facing downloads facade. Screens
 *  (Main/Downloads/bubble) go through here instead of reaching
 *  into Downloads internals; Downloads stays the storage/engine
 *  owner. Counted so self-test proves the seam is live. */
public final class DownloadsFacade {
    private DownloadsFacade() { }

    public static List<Downloads.Entry> list(Context ctx) {
        V53.countDownloadFacade();
        return Downloads.list(ctx);
    }
    public static Downloads.Entry get(Context ctx, String id) {
        V53.countDownloadFacade();
        return Downloads.get(ctx, id);
    }
    public static void cancel(Context ctx, String id) {
        V53.countDownloadFacade();
        Downloads.requestCancel(ctx, id);
    }
    public static void remove(Context ctx, String id) {
        V53.countDownloadFacade();
        Downloads.remove(ctx, id);
    }
    public static void open(Activity act, Downloads.Entry e) {
        V53.countDownloadFacade();
        Downloads.openEntry(act, e);
    }
    public static String counters() {
        return Downloads.counters();
    }
}
