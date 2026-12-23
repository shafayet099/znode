package com.shafayat.javrimulti;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * v20 floating download bubble (user request): while a file
 * downloads from chat, an animated bubble floats bottom-right above
 * the composer/chips; tapping pops a small panel with recent files
 * (tap = open/install, failed = retry, link to full Downloads).
 * v24: after a download finishes the bubble stays 10 seconds
 * (15s if failed/cancelled; panel open pauses the timer), then
 * hides. Swipe sideways or long-press dismisses it early. Polls the shared Downloads metadata, so it works in
 * slot, home and team views alike.
 * v26: ONE bubble everywhere — this single component is the only
 * floating bubble (slot chat, home/opening, team, downloads) and
 * always shows the same bold Lucide glyph family at the same size
 * on the same lighter gradient: ic_download_bold while downloading
 * (percent is a small label under it, never replacing the icon),
 * ic_check_bold done, ic_x_bold failed. No file/APK/logo variant;
 * panel rows and rail/About Downloads use ic_download_bold too.
 */
public final class DownloadBubble {
    public interface Host {
        void openDownloadsScreen();
        void retryDownload(Downloads.Entry e);
    }

    private static final long STAY_DONE_MS = 10_000L;
    private static final long STAY_FAILED_MS = 15_000L;

    private static long stayMs(String status) {
        return "done".equals(status) ? STAY_DONE_MS : STAY_FAILED_MS;
    }

    private final Activity act;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final FrameLayout bubble;
    private final TextView glyph;
    private final ImageView glyphIcon;
    private final ProgressBar ring;
    private final LinearLayout panel;
    private final LinearLayout panelList;
    private boolean panelOpen = false;
    private boolean running = false;
    private String lastSig = "";
    private final FrameLayout overlay;
    private final int bottomDp;
    private long forceShowUntil = 0L;
    // v51: pending tap feedback — bubble shows the instant a
    // download tap lands, before the entry is even created, so
    // no tap ever looks like nothing happened.
    private long pendingUntil = 0L;
    private String pendingName = "";
    private long syntheticUntil = 0L;
    private String syntheticEntryId = "";
    private boolean pulseRunning = false;
    private final java.util.Set<String> seenActiveIds =
        new java.util.HashSet<>();
    private String dismissedSig = "";
    private String dismissedActiveId = "";

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            refresh();
            // v27 audit: 250ms metadata parse on UI thread forever
            // was wasteful; fast only while bubble/panel visible.
            boolean busy = panelOpen
                || bubble.getVisibility() == View.VISIBLE;
            handler.postDelayed(this, busy ? 250 : 2000);
        }
    };

    private DownloadBubble(Activity act, FrameLayout overlay, int bottomDp,
                           Host host) {
        this.act = act;
        this.host = host;
        this.overlay = overlay;
        this.bottomDp = bottomDp;

        bubble = new FrameLayout(act);
        if (SakugaUi.on()) {
            bubble.setBackground(SakugaUi.buttonPanel(act,
                Theme.SAKUGA_CORAL));
            bubble.setElevation(0);
        } else {
            GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Theme.BUBBLE_A, Theme.BUBBLE_B});
            bg.setShape(GradientDrawable.OVAL);
            bg.setStroke(dp(1), Theme.BORDER);
            bubble.setBackground(bg);
            bubble.setElevation(dp(14));
        }
        bubble.setTranslationZ(dp(14));
        bubble.setContentDescription("Downloads");
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(54), dp(54));
        blp.gravity = Gravity.END | Gravity.BOTTOM;
        blp.setMargins(0, 0, dp(14), dp(bottomDp));
        bubble.setLayoutParams(blp);
        bubble.setVisibility(View.GONE);

        ring = new ProgressBar(act, null,
            android.R.attr.progressBarStyleHorizontal);
        // Horizontal bar clipped in the bubble bottom acts as progress
        // arc substitute; indeterminate while total unknown.
        ring.setMax(100);
        ring.setProgressTintList(
            android.content.res.ColorStateList.valueOf(Theme.ON_BUBBLE));
        ring.setProgressBackgroundTintList(
            android.content.res.ColorStateList.valueOf(
                (Theme.ON_BUBBLE & 0x00FFFFFF) | 0x46000000));
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(dp(34), dp(4));
        rlp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        rlp.setMargins(0, 0, 0, dp(9));
        ring.setLayoutParams(rlp);
        bubble.addView(ring);

        glyphIcon = Icons.view(act, R.drawable.ic_download_bold, Theme.ON_BUBBLE, 28);
        FrameLayout.LayoutParams gilp = new FrameLayout.LayoutParams(dp(28), dp(28));
        gilp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        gilp.setMargins(0, dp(5), 0, 0);
        glyphIcon.setLayoutParams(gilp);
        bubble.addView(glyphIcon);
        glyph = new TextView(act);
        glyph.setText("");
        glyph.setVisibility(View.GONE);
        glyph.setTextSize(12); // v58: 12sp floor all themes
        glyph.setSingleLine(true);
        glyph.setTypeface(Typeface.DEFAULT_BOLD);
        glyph.setTextColor(Theme.ON_BUBBLE);
        glyph.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT);
        glp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        glp.setMargins(0, 0, 0, dp(3));
        glyph.setLayoutParams(glp);
        bubble.addView(glyph);

        bubble.setOnClickListener(v -> togglePanel());
        bubble.setOnLongClickListener(v -> { dismiss(); return true; });
        final float[] downX = new float[1];
        bubble.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                downX[0] = ev.getX();
            } else if (ev.getAction()
                    == android.view.MotionEvent.ACTION_UP
                    && Math.abs(ev.getX() - downX[0]) > dp(42)) {
                dismiss();
                return true;
            }
            return false;
        });
        overlay.addView(bubble);

        panel = new LinearLayout(act);
        panel.setOrientation(LinearLayout.VERTICAL);
        if (SakugaUi.on()) {
            panel.setBackground(SakugaUi.panelCard(act));
            panel.setElevation(0);
        } else {
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(dp(18));
            pbg.setColor(Theme.CARD);
            pbg.setStroke(dp(1), Theme.BORDER);
            panel.setBackground(pbg);
            panel.setElevation(dp(26));
        }
        panel.setTranslationZ(dp(26));
        panel.setPadding(dp(12), dp(10), dp(12), dp(8));
        // v30 small screens: 290dp panel overflowed <314dp-wide
        // displays; cap to screen width minus margins.
        int screenDp = Math.round(act.getResources()
            .getDisplayMetrics().widthPixels
            / act.getResources().getDisplayMetrics().density);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
            dp(Math.max(220, Math.min(290, screenDp - 24))),
            FrameLayout.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.END | Gravity.BOTTOM;
        plp.setMargins(dp(12), 0, dp(12), dp(bottomDp + 62));
        panel.setLayoutParams(plp);
        panel.setVisibility(View.GONE);

        TextView title = new TextView(act);
        title.setText("Downloads");
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.TEXT);
        panel.addView(title);

        ScrollView scroll = new ScrollView(act);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(196)));
        panelList = new LinearLayout(act);
        panelList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(panelList);
        panel.addView(scroll);

        TextView all = new TextView(act);
        all.setText("All downloads");
        all.setTextSize(13);
        all.setTypeface(Typeface.DEFAULT_BOLD);
        all.setTextColor(Theme.ACCENT_LIGHT);
        all.setGravity(Gravity.CENTER);
        all.setMinHeight(dp(48));
        all.setPadding(0, dp(8), 0, dp(4));
        all.setOnClickListener(v -> {
            panelOpen = false;
            panel.setVisibility(View.GONE);
            if (host != null) host.openDownloadsScreen();
        });
        panel.addView(all);
        overlay.addView(panel);
    }

    /** Attach to a full-screen overlay FrameLayout. bottomDp keeps the
     *  bubble above composer/bottom chips of that screen. */
    public static DownloadBubble attach(Activity act, FrameLayout overlay,
                                        int bottomDp, Host host) {
        DownloadBubble b = new DownloadBubble(act, overlay, bottomDp, host);
        Diagnostics.log("download bubble attach activity="
            + act.getClass().getSimpleName() + " bottomDp=" + bottomDp);
        b.start();
        return b;
    }

    public void start() {
        if (running) return;
        running = true;
        handler.removeCallbacks(poll);
        handler.post(poll);
    }

    public void stop() {
        if (bubble.getVisibility() == View.VISIBLE) {
            Diagnostics.log("download bubble hide reason=stop activity="
                + act.getClass().getSimpleName());
        }
        running = false;
        handler.removeCallbacks(poll);
        bubble.animate().cancel();
        pulseRunning = false;
        bubble.setVisibility(View.GONE);
        panelOpen = false;
        panel.setVisibility(View.GONE);
    }

    public boolean handleBack() {
        if (panelOpen) { togglePanel(); return true; }
        return false;
    }

    /** Immediate event path (download start/done/fail in this
     *  process): do not wait for the poll, and keep the bubble up
     *  for the short stay even if the file finished instantly. */
    /** v51 immediate tap feedback (<=500ms rule): show the
     *  downloading bubble NOW; the real entry replaces this
     *  pending state on the next refresh. */
    /** v52: bubble must be topmost in the CURRENT activity
     *  overlay (warm switch rebuilds UI; a stale z-order could
     *  hide it under the WebView). */
    private void ensureOnTop() {
        try {
            if (bubble.getParent() == overlay) {
                bubble.bringToFront();
                panel.bringToFront();
                overlay.requestLayout();
            } else {
                Diagnostics.log("download bubble wrong-parent"
                    + " activity="
                    + act.getClass().getSimpleName());
                overlay.addView(bubble);
                overlay.addView(panel);
                bubble.bringToFront();
                panel.bringToFront();
            }
        } catch (Throwable ignored) { }
    }

    public void pokePending(String name) {
        handler.post(() -> {
            if (act.isFinishing() || act.isDestroyed()) return;
            ensureOnTop();
            dismissedSig = "";
            dismissedActiveId = "";
            pendingName = name == null ? "" : name;
            pendingUntil = System.currentTimeMillis() + 4000L;
            forceShowUntil = Math.max(forceShowUntil, pendingUntil);
            if (!running) start();
            else refresh();
        });
    }

    public void poke(String reason) {
        handler.post(() -> {
            if (act.isFinishing() || act.isDestroyed()) return;
            dismissedSig = "";
            dismissedActiveId = "";
            long stay = reason != null && reason.contains("fail")
                ? STAY_FAILED_MS : STAY_DONE_MS;
            forceShowUntil = System.currentTimeMillis() + stay;
            Diagnostics.log("download bubble poke reason=" + reason
                + " activity=" + act.getClass().getSimpleName());
            if (!running) start();
            else refresh();
        });
    }

    private void dismiss() {
        try {
            java.util.List<Downloads.Entry> entries = Downloads.list(act);
            for (Downloads.Entry e : entries) {
                if ("downloading".equals(e.status)) {
                    dismissedActiveId = e.id;
                    break;
                }
            }
            if (!entries.isEmpty()) {
                Downloads.Entry e = entries.get(0);
                dismissedSig = e.id + ":" + e.finished + ":" + e.status;
            }
        } catch (Throwable ignored) { }
        panelOpen = false;
        panel.setVisibility(View.GONE);
        forceShowUntil = 0L;
        syntheticUntil = 0L;
        bubble.setVisibility(View.GONE);
        bubble.animate().cancel();
        pulseRunning = false;
        Diagnostics.log("download bubble dismiss activity="
            + act.getClass().getSimpleName());
    }

    private void togglePanel() {
        panelOpen = !panelOpen;
        panel.setVisibility(panelOpen ? View.VISIBLE : View.GONE);
        if (!panelOpen) {
            // Timer was paused while panel open: 10s from close.
            forceShowUntil = System.currentTimeMillis() + STAY_DONE_MS;
        }
        if (panelOpen) {
            panel.setAlpha(0f);
            panel.setTranslationY(dp(12));
            panel.animate().alpha(1f).translationY(0).setDuration(180).start();
            lastSig = "";
            refresh();
        }
    }

    private long lastSweepAt = 0L;

    private void refresh() {
        try {
            // v30: throttled stale-download sweep (process-death
            // orphans) + blob stall sweep, from every bubble poll.
            long sweepNow = System.currentTimeMillis();
            if (sweepNow - lastSweepAt > 5000L) {
                lastSweepAt = sweepNow;
                Downloads.sweepStaleBlobs(act);
                Downloads.sweepStale(act);
            }
            List<Downloads.Entry> entries = Downloads.list(act);
            long now = System.currentTimeMillis();
            Downloads.Entry active = null;
            Downloads.Entry latest = null;
            long latestFinish = 0;
            String latestStatus = "";
            if (seenActiveIds.size() > 200) seenActiveIds.clear();
            for (Downloads.Entry e : entries) {
                if ("downloading".equals(e.status)) {
                    seenActiveIds.add(e.id);
                    if (active == null) active = e;
                } else {
                    long f = e.finished > 0 ? e.finished : e.created;
                    if (f > latestFinish) {
                        latestFinish = f;
                        latestStatus = e.status;
                        latest = e;
                    }
                }
            }
            // Instant download (stored-blob can finish in ~25ms):
            // if we never saw it downloading, still play a minimum
            // ~1s downloading animation before the done check.
            if (active == null && latest != null
                    && now - latestFinish < stayMs(latestStatus)
                    && !seenActiveIds.contains(latest.id)
                    && !latest.id.equals(syntheticEntryId)) {
                syntheticEntryId = latest.id;
                syntheticUntil = now + 1000L;
                Diagnostics.log("download bubble synthetic-animation name="
                    + latest.name + " status=" + latestStatus);
            }
            boolean synthetic = active == null && now < syntheticUntil;
            boolean dismissed = (active != null
                    && active.id.equals(dismissedActiveId))
                || (active == null && latest != null
                    && (latest.id.equals(dismissedActiveId)
                        || dismissedSig.equals(latest.id + ":"
                            + latest.finished + ":" + latestStatus)));
            // v30: forceShow with no entries at all (poke after the
            // entry was deleted) showed a red-X "failed" bubble.
            if (active != null) pendingUntil = 0L;
            boolean pending = active == null && now < pendingUntil;
            boolean show = !dismissed && (active != null || synthetic
                || pending
                || panelOpen
                || (latestFinish > 0
                    && now - latestFinish < stayMs(latestStatus))
                || (now < forceShowUntil && latest != null));
            if (!show && !panelOpen) {
                if (bubble.getVisibility() != View.GONE) {
                    Diagnostics.log("download bubble hide reason=stay-expired"
                        + " activity=" + act.getClass().getSimpleName());
                    bubble.setVisibility(View.GONE);
                    bubble.animate().cancel();
                    pulseRunning = false;
                    bubble.setScaleX(1f);
                    bubble.setScaleY(1f);
                }
                panel.setVisibility(View.GONE);
                return;
            }
            boolean wasHidden = bubble.getVisibility() != View.VISIBLE;
            if (wasHidden) {
                ensureOnTop();
                bubble.setVisibility(View.VISIBLE);
                bubble.post(() -> Diagnostics.log(
                    "download bubble verified activity="
                    + act.getClass().getSimpleName()
                    + " shown=" + bubble.isShown()
                    + " w=" + bubble.getWidth()
                    + " h=" + bubble.getHeight()));
                if (Theme.reducedMotion(act)) {
                    bubble.setScaleX(1f); bubble.setScaleY(1f);
                    bubble.setAlpha(1f);
                } else {
                bubble.setScaleX(0.6f);
                bubble.setScaleY(0.6f);
                bubble.setAlpha(0f);
                bubble.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(220).start();
                }
                Downloads.Entry shown = active != null ? active : latest;
                Diagnostics.log("download bubble show activity="
                    + act.getClass().getSimpleName()
                    + " bottomDp=" + bottomDp
                    + " status=" + (active != null ? "downloading"
                        : pending ? "pending-tap"
                        : synthetic ? "synthetic-downloading" : latestStatus)
                    + " name=" + (shown == null ? pendingName : shown.name)
                    + " icon=" + (active != null || synthetic || pending
                        ? "download_bold"
                        : "done".equals(latestStatus)
                            ? "check_bold" : "x_bold"));
            }
            bubble.bringToFront();
            if (panelOpen) panel.bringToFront();
            if (active != null || synthetic || pending) {
                int pct = active != null && active.total > 0
                    ? (int) Math.min(100, active.downloaded * 100 / active.total)
                    : -1;
                glyphIcon.setVisibility(View.VISIBLE);
                glyphIcon.setImageResource(R.drawable.ic_download_bold);
                setIconTopMargin(5);
                if (pct >= 0) {
                    glyph.setVisibility(View.VISIBLE);
                    glyph.setText(pct + "%");
                } else {
                    glyph.setVisibility(View.GONE);
                }
                ring.setVisibility(pct >= 0 ? View.GONE : View.VISIBLE);
                ring.setIndeterminate(pct < 0);
                if (pct >= 0) ring.setProgress(pct);
                // Gentle pulse while downloading (scale only).
                if (!pulseRunning && !Theme.reducedMotion(act)) {
                    pulseRunning = true;
                    bubble.animate().scaleX(1.07f).scaleY(1.07f)
                        .setDuration(550)
                        .withEndAction(() -> bubble.animate()
                            .scaleX(1f).scaleY(1f).setDuration(550)
                            .withEndAction(() -> pulseRunning = false)
                            .start())
                        .start();
                }
            } else {
                bubble.animate().cancel();
                pulseRunning = false;
                bubble.setScaleX(1f);
                bubble.setScaleY(1f);
                bubble.setAlpha(1f);
                ring.setVisibility(View.GONE);
                glyph.setVisibility(View.GONE);
                glyphIcon.setVisibility(View.VISIBLE);
                glyphIcon.setImageResource("done".equals(latestStatus)
                    ? R.drawable.ic_check_bold : R.drawable.ic_x_bold);
                setIconTopMargin(13);
            }
            if (panelOpen) rebuildPanel(entries);
        } catch (Throwable t) {
            Diagnostics.log("download bubble refresh failed: " + t);
            // v52: pending tap feedback must survive meta failure.
            if (System.currentTimeMillis() < pendingUntil) {
                ensureOnTop();
                bubble.setVisibility(View.VISIBLE);
            }
        }
    }

    private void rebuildPanel(List<Downloads.Entry> entries) {
        StringBuilder sig = new StringBuilder();
        int n = Math.min(entries.size(), 5);
        for (int i = 0; i < n; i++) {
            Downloads.Entry e = entries.get(i);
            sig.append(e.id).append(e.status).append(e.downloaded)
                .append(e.total).append(';');
        }
        if (sig.toString().equals(lastSig)) return;
        lastSig = sig.toString();
        panelList.removeAllViews();
        if (entries.isEmpty()) {
            TextView empty = new TextView(act);
            empty.setText("No downloads yet");
            empty.setTextColor(Theme.MUTED);
            empty.setTextSize(13);
            empty.setPadding(0, dp(10), 0, dp(10));
            panelList.addView(empty);
            return;
        }
        for (int i = 0; i < n; i++) {
            panelList.addView(panelRow(entries.get(i)));
        }
    }

    private View panelRow(final Downloads.Entry e) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));
        row.setMinimumHeight(dp(48));

        FrameLayout icon = new FrameLayout(act);
        // v26: same bold download glyph as the bubble for every
        // file — no separate APK-text / file-icon variant.
        ImageView fileIcon = Icons.view(act, R.drawable.ic_download_bold,
            Theme.ON_SOFT, 22);
        FrameLayout.LayoutParams filp = new FrameLayout.LayoutParams(dp(22), dp(22));
        filp.gravity = Gravity.CENTER;
        fileIcon.setLayoutParams(filp);
        icon.addView(fileIcon);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setCornerRadius(dp(10));
        ibg.setColor(Theme.ACCENT_SOFT);
        icon.setBackground(ibg);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(icon);

        LinearLayout texts = new LinearLayout(act);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, dp(4), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView name = new TextView(act);
        name.setText(e.name);
        name.setTextSize(13);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextColor(Theme.TEXT);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);
        TextView status = new TextView(act);
        status.setTextSize(12);
        status.setTextColor(Theme.MUTED);
        status.setMaxLines(1);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        switch (e.status) {
            case "downloading":
                status.setText(e.total > 0
                    ? Downloads.formatSize(e.downloaded) + " / "
                        + Downloads.formatSize(e.total) + " • downloading…"
                    : Downloads.formatSize(e.downloaded) + " • downloading…");
                break;
            case "done":
                status.setText(Downloads.formatSize(e.downloaded)
                    + (e.isApk() ? " • tap to install" : " • tap to open"));
                break;
            case "failed":
                status.setTextColor(Theme.DANGER);
                status.setText("Failed"
                    + (e.error.isEmpty() ? "" : ": " + e.error)
                    + " • tap to retry");
                break;
            default:
                status.setText(e.status + " • tap to retry");
        }
        texts.addView(status);
        if ("downloading".equals(e.status)) {
            ProgressBar bar = new ProgressBar(act, null,
                android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setIndeterminate(e.total <= 0);
            if (e.total > 0) bar.setProgress(
                (int) Math.min(100, e.downloaded * 100 / e.total));
            bar.setProgressTintList(
                android.content.res.ColorStateList.valueOf(Theme.ACCENT));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
            blp.setMargins(0, dp(5), 0, 0);
            bar.setLayoutParams(blp);
            texts.addView(bar);
        }
        row.addView(texts);

        row.setOnClickListener(v -> {
            if ("done".equals(e.status)) {
                Downloads.openEntry(act, e);
            } else if ("failed".equals(e.status)
                    || "cancelled".equals(e.status)) {
                if (host != null) host.retryDownload(e);
            }
        });
        return row;
    }

    private void setIconTopMargin(int topDp) {
        FrameLayout.LayoutParams lp =
            (FrameLayout.LayoutParams) glyphIcon.getLayoutParams();
        if (lp.topMargin != dp(topDp)) {
            lp.topMargin = dp(topDp);
            glyphIcon.setLayoutParams(lp);
        }
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }
}
