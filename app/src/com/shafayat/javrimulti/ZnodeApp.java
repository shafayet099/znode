package com.shafayat.javrimulti;

import android.app.Application;
import android.webkit.WebView;

/** App entry for every process (main + :slot1..:slot6).
 *
 *  v8 crash fix: WebView.setDataDirectorySuffix() must be called exactly
 *  once per process, before any WebView is initialized in that process.
 *  v7 called it in BaseSlotActivity.onCreate(), so relaunching/recreating
 *  a slot activity inside an already-running slot process crashed with
 *  "Can't set data directory suffix: WebView already initialized"
 *  ("znode keeps stopping" on the user's phone, confirmed in diagnostics).
 *  Now the suffix is set here, once, at process start: slot processes get
 *  their "slotN" suffix (same suffixes as v1-v7, logins survive), and the
 *  main process sets nothing and must never touch WebView/webkit. */
public class ZnodeApp extends Application {
    private static boolean suffixSet = false;

    @Override public void onCreate() {
        super.onCreate();
        Diagnostics.init(this);
        setSlotSuffixOnce();
    }

    private void setSlotSuffixOnce() {
        if (suffixSet) return;
        suffixSet = true;
        try {
            String proc = Application.getProcessName();
            if (proc == null) return;
            int colon = proc.lastIndexOf(':');
            if (colon < 0) return; // main process: never initialize WebView here
            String suffix = proc.substring(colon + 1); // "slot1".."slot6"
            if (suffix.matches("slot[1-6]")) {
                WebView.setDataDirectorySuffix(suffix);
            }
        } catch (Throwable e) {
            // Never crash process start over this; log for diagnostics.
            Diagnostics.log("setDataDirectorySuffix failed: " + e);
        }
    }
}
