package com.shafayat.javrimulti;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Notification "Cancel" action for an in-progress download. */
public class DownloadCancelReceiver extends BroadcastReceiver {
    public static final String ACTION =
        "com.shafayat.javrimulti.DOWNLOAD_CANCEL";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        String id = intent.getStringExtra("id");
        if (id != null) Downloads.requestCancel(context, id);
    }
}
