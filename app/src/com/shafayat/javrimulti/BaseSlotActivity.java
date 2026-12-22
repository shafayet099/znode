package com.shafayat.javrimulti;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.view.Gravity;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Locale;

import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

/**
 * One Muse account slot. Each subclass runs in its own Android process
 * (android:process=":slotN") and calls WebView.setDataDirectorySuffix("slotN")
 * before any WebView exists in that process, so cookies/logins stay separate.
 * Same suffixes as v1: updating the app keeps existing slot logins.
 *
 * v2 stability focus: renderer-crash recovery, load/SSL error UI with retry,
 * pause/resume timers, trim-memory handling, proper WebView teardown,
 * progress indicator, back = page history then home. No broadcast.
 */
public abstract class BaseSlotActivity extends Activity {
    protected abstract int slotNumber();

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Phase6.wrap(base));
    }

    private static final String HOME = "https://muse.ai";
    private static final String DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
        + "Chrome/126.0.0.0 Safari/537.36";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout webHolder;
    private WebView web;
    private ProgressBar progress;
    private LinearLayout errorPanel;
    private TextView errorText;
    private TextView titleView;
    private AvatarView topAvatar;
    private boolean desktopUa = false;
    private String defaultUa;
    private ValueCallback<Uri[]> fileCallback;
    private boolean destroyed = false;
    private boolean googleHintShown = false;
    private volatile long lastTouchAt = 0L;
    // v37 bridge guard: per-slot-process random token, only ever
    // injected into muse.ai pages (inside the ZnodeBridge shim
    // closure, never on window). See installBridge().
    private final String bridgeToken =
        java.util.UUID.randomUUID().toString();
    private boolean bridgeListenerMode = false;
    // v19 blob downloads: entryId -> {blobUrl,name,mime,altUrl}
    private final java.util.Map<String, String[]> blobDownloads =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> redispatchTried =
        java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile String pendingRedispatchId = null;
    private volatile long pendingRedispatchUntil = 0L;
    private String lastDownloadKey = "";
    private long lastDownloadAt = 0L;
    // v20: floating download bubble + last-session restore.
    private DownloadBubble downloadBubble;
    private String lastSavedRestoreUrl = "";
    private long suppressRestoreSaveUntil = 0L;
    private final Runnable restorePoll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            if (web != null) saveRestorePoint(web.getUrl());
            handler.postDelayed(this, 3000);
        }
    };
    private String[] slotNames;
    private boolean[] slotManualNames;
    private int[] slotColors;
    private String[] slotRoles;

    // Team Room flow state (mode=team intents from the main process)
    private boolean teamActive = false;
    private String teamMessage = null;
    private String teamBaseline = "";
    private String teamLastSuffix = "";
    // v36 clean extraction state
    private ReplyExtractor.Snapshot teamBaseSnap =
        new ReplyExtractor.Snapshot();
    private String teamLastClean = "";
    private String teamLastReject = "";
    private int teamMainPolls = 0;
    // v37 completion/baseline/state wiring (ReplyExtractor).
    private final ReplyExtractor.CompletionTracker teamCompletion =
        new ReplyExtractor.CompletionTracker(3);
    private final ReplyExtractor.QuietBaseline teamQuietBaseline =
        new ReplyExtractor.QuietBaseline();
    private int teamQuietPolls = 0;
    private String teamLastState = "";
    private int teamStatePolls = 0;
    private boolean teamRepairTried = false;
    private final java.util.List<WebView> popupWebViews =
        new java.util.ArrayList<>();
    private long teamPhaseStartedAt = 0L;
    private long teamSentAt = 0L;
    private int teamPhase = 0; // 0 wait-composer, 1 snapshot, 2 sent/poll-reply
    private String teamTargetUrl = "";
    private String teamTargetName = "";
    private String teamTargetId = "";
    private boolean teamAutoSetup = false;
    private String teamJobId = "";
    private String teamLastText = "";
    private static final long TEAM_COMPOSER_TIMEOUT_MS = 45000L;
    private static final long TEAM_REPLY_TIMEOUT_MS = 300000L;

    @Override protected void onCreate(Bundle savedInstanceState) {
        // v8: data-directory suffix is set exactly once per process in
        // ZnodeApp.onCreate(). Calling it here again crashed relaunched
        // slot activities ("WebView already initialized"). Do NOT re-add.
        super.onCreate(savedInstanceState);

        readSlotExtras(getIntent());
        String mode = getIntent().getStringExtra("mode");
        if ("close".equals(mode)) { closeSlotProcess(); return; }

        buildUi();
        createWebView();

        if ("reset".equals(mode)) { resetSlotData(); return; }

        boolean restored = false;
        if (savedInstanceState != null) {
            try { restored = web.restoreState(savedInstanceState) != null; }
            catch (Exception ignored) { restored = false; }
        }
        if (!restored) web.loadUrl(restoreUrl());
        if ("open-url".equals(mode)) openLinkedUrl(getIntent());
        if ("team".equals(mode)) startTeamFlow();
        if ("probe".equals(mode)) startProbeFlow();
        if ("usage".equals(mode)) {
            handler.postDelayed(this::startUsageDiscovery, 2500);
        }
        if ("download-retry".equals(mode)) {
            String did = getIntent().getStringExtra("downloadId");
            handler.postDelayed(() -> retryBlobDownload(did), 900);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readSlotExtras(intent);
        refreshTitle();
        String mode = intent.getStringExtra("mode");
        if ("close".equals(mode)) { closeSlotProcess(); return; }
        if ("reset".equals(mode)) { resetSlotData(); return; }
        if (web != null && web.getUrl() == null) web.loadUrl(restoreUrl());
        if ("open-url".equals(mode)) openLinkedUrl(intent);
        if ("team".equals(mode)) startTeamFlow();
        if ("probe".equals(mode)) startProbeFlow();
        if ("usage".equals(mode)) {
            handler.postDelayed(this::startUsageDiscovery, 1500);
        }
        if ("download-retry".equals(mode)) {
            String did = intent.getStringExtra("downloadId");
            handler.postDelayed(() -> retryBlobDownload(did), 600);
        }
    }

    private void readSlotExtras(Intent intent) {
        String[] names = intent.getStringArrayExtra("names");
        boolean[] manual = intent.getBooleanArrayExtra("manualNames");
        int[] colors = intent.getIntArrayExtra("colors");
        String[] roles = intent.getStringArrayExtra("roles");
        if (roles != null && roles.length == SlotStore.SLOT_COUNT) slotRoles = roles;
        if (names != null && names.length == SlotStore.SLOT_COUNT) slotNames = names;
        if (manual != null && manual.length == SlotStore.SLOT_COUNT) slotManualNames = manual;
        if (colors != null && colors.length == SlotStore.SLOT_COUNT) slotColors = colors;
        if (slotManualNames == null) slotManualNames = new boolean[SlotStore.SLOT_COUNT];
        if (slotNames == null) {
            slotNames = new String[SlotStore.SLOT_COUNT];
            for (int i = 0; i < slotNames.length; i++) slotNames[i] = "Slot " + (i + 1);
        }
        // Single source of truth with home: manual > fetched identity file
        // > "Slot N". Sanitize anything implausible (e.g. a stale "Idle"
        // status word passed in extras) and prefer the identity file.
        try {
            SlotStore store = new SlotStore(this);
            for (int i = 0; i < slotNames.length; i++) {
                int slot = i + 1;
                if (slotManualNames[i]) continue;
                String fetched = store.fetchedName(slot);
                if (fetched != null) slotNames[i] = fetched;
                else if (!SlotStore.isPlausibleAgentName(slotNames[i], slot)
                        && !(slotNames[i] != null
                             && slotNames[i].trim().equalsIgnoreCase("Slot " + slot))) {
                    slotNames[i] = "Slot " + slot;
                }
            }
        } catch (Throwable e) {
            Diagnostics.log("slot name sanitize failed: " + e);
        }
        if (slotColors == null) {
            slotColors = new int[SlotStore.SLOT_COUNT];
            for (int i = 0; i < slotColors.length; i++) slotColors[i] = SlotStore.PALETTE[i];
        }
        if (slotRoles == null) {
            slotRoles = new String[SlotStore.SLOT_COUNT];
            for (int i = 0; i < slotRoles.length; i++) slotRoles[i] = "";
        }
    }

    private String myName() { return slotNames[slotNumber() - 1]; }
    private int myColor() { return slotColors[slotNumber() - 1]; }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG);

        // Slim top bar: home | avatar+name | reload | menu
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Theme.SURFACE);
        bar.setPadding(dp(6), dp(5), dp(6), dp(5));

        bar.addView(barButton(R.drawable.ic_house, "Home", v -> goHome()));

        // v20: long-press agent pic/name/slot = profile sheet.
        LinearLayout headTap = new LinearLayout(this);
        headTap.setOrientation(LinearLayout.HORIZONTAL);
        headTap.setGravity(Gravity.CENTER_VERTICAL);
        headTap.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headTap.setContentDescription("Agent profile, long press");
        headTap.setOnLongClickListener(v -> {
            showSlotProfileSheet();
            return true;
        });

        AvatarView avatar = new AvatarView(this);
        topAvatar = avatar;
        SlotStore picStore = new SlotStore(this);
        avatar.setAgent(picStore.avatarBitmap(slotNumber()), myName(), slotNumber(),
            Theme.ACCENT, true);
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        avLp.setMargins(dp(6), 0, dp(2), 0);
        avatar.setLayoutParams(avLp);
        headTap.addView(avatar);

        titleView = new TextView(this);
        titleView.setTextSize(16);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setMaxLines(1);
        titleView.setPadding(dp(6), 0, dp(4), 0);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        refreshTitle();
        headTap.addView(titleView);
        bar.addView(headTap);

        bar.addView(barButton(R.drawable.ic_rotate_cw, "Reload page", v -> reloadPage()));
        bar.addView(barButton(R.drawable.ic_ellipsis_vertical, "Slot menu", this::showMenu));
        root.addView(bar);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(
            android.content.res.ColorStateList.valueOf(Theme.ACCENT_LIGHT));
        progress.setVisibility(View.GONE);
        root.addView(progress);

        // WebView + error overlay
        webHolder = new FrameLayout(this);
        webHolder.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(webHolder);

        errorPanel = buildErrorPanel();
        errorPanel.setVisibility(View.GONE);
        webHolder.addView(errorPanel);

        // Bottom quick slot switcher (v10): ⌂ + connected agents only
        // + add chip — same rule as the rail, no numbered empty slots.
        LinearLayout switcher = new LinearLayout(this);
        switcher.setOrientation(LinearLayout.HORIZONTAL);
        switcher.setGravity(Gravity.CENTER);
        switcher.setBackgroundColor(Theme.SURFACE);
        switcher.setPadding(dp(8), dp(7), dp(8), dp(9));

        FrameLayout homeChip = iconChip(R.drawable.ic_house, "Home");
        homeChip.setOnClickListener(v -> goHome());
        switcher.addView(homeChip);

        int connected = 0;
        int firstEmpty = 0;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            String nm = slotNames[s - 1];
            boolean named = nm != null && !nm.trim().isEmpty()
                && !nm.trim().equalsIgnoreCase("Slot " + s)
                && SlotStore.isPlausibleAgentName(nm, s);
            // Always show the slot we're in (it may be mid-login).
            if (!named && s != slotNumber()) {
                if (firstEmpty == 0) firstEmpty = s;
                continue;
            }
            connected++;
            final int target = s;
            boolean active = target == slotNumber();
            String chipLabel = named
                ? nm.trim().substring(0, 1).toUpperCase(Locale.ROOT) + target
                : String.valueOf(target);
            TextView c = chip(chipLabel, active, Theme.ACCENT);
            c.setContentDescription(slotNames[target - 1]);
            if (!active) c.setOnClickListener(v -> switchToSlot(target));
            switcher.addView(c);
        }
        if (firstEmpty > 0 && connected < SlotStore.SLOT_COUNT) {
            final int target = firstEmpty;
            FrameLayout add = iconChip(R.drawable.ic_plus, "Add agent slot");
            add.setContentDescription("Add agent slot");
            add.setOnClickListener(v -> switchToSlot(target));
            switcher.addView(add);
        }
        root.addView(switcher);

        // v20 overlay so the download bubble floats above the page,
        // composer and bottom chips without covering send (bottom
        // margin clears switcher + Muse composer).
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Theme.BG);
        overlay.addView(root, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(overlay);
        downloadBubble = DownloadBubble.attach(this, overlay, 190,
            new DownloadBubble.Host() {
                @Override public void openDownloadsScreen() {
                    openDownloads();
                }
                @Override public void retryDownload(Downloads.Entry e) {
                    if (e.slot == slotNumber()) retryBlobDownload(e.id);
                    else switchToSlot(e.slot);
                }
            });
    }

    private void refreshTitle() {
        if (titleView == null) return;
        String role = slotRoles[slotNumber() - 1] == null
            ? "" : slotRoles[slotNumber() - 1].trim();
        String name = myName();
        String sub;
        if (!role.isEmpty() && !role.equalsIgnoreCase(name)
                && !role.equalsIgnoreCase("Slot " + slotNumber())) sub = role;
        else sub = name.equalsIgnoreCase("Slot " + slotNumber())
            ? "" : "Slot " + slotNumber();
        titleView.setText(sub.isEmpty() ? name : name + "  •  " + sub);
        titleView.setTextColor(Theme.TEXT);
    }

    /** After a successful identity grab, reflect name/pic in the top bar. */
    private void refreshIdentityUi(String fetchedName) {
        handler.post(() -> {
            try {
                if (fetchedName != null
                        && SlotStore.isPlausibleAgentName(fetchedName, slotNumber())
                        && !slotManualNames[slotNumber() - 1]) {
                    slotNames[slotNumber() - 1] = fetchedName;
                }
                refreshTitle();
                if (topAvatar != null) {
                    SlotStore store = new SlotStore(this);
                    topAvatar.setAgent(store.avatarBitmap(slotNumber()), myName(),
                        slotNumber(), Theme.ACCENT, true);
                }
            } catch (Throwable e) {
                Diagnostics.log("identity UI refresh failed slot" + slotNumber() + ": " + e);
            }
        });
    }

    private TextView chip(String label, boolean active, int accent) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setTextColor(active ? Theme.TEXT : Theme.MUTED);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(13));
        if (active) {
            bg.setColor(Theme.ACCENT_SOFT);
        } else {
            bg.setColor(Theme.INPUT);
            bg.setStroke(dp(1), Theme.BORDER);
        }
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        t.setLayoutParams(lp);
        t.setClickable(!active);
        return t;
    }

    private FrameLayout barButton(int iconRes, String desc,
            View.OnClickListener listener) {
        FrameLayout b = new FrameLayout(this);
        ImageView iv = Icons.view(this, iconRes, Theme.TEXT, 21);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(21), dp(21));
        ilp.gravity = Gravity.CENTER;
        iv.setLayoutParams(ilp);
        b.addView(iv);
        b.setContentDescription(desc);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(Theme.INPUT);
        bg.setStroke(dp(1), Theme.BORDER);
        b.setBackground(MainActivity.ripple(bg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(46), dp(42));
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setClickable(true);
        b.setOnClickListener(listener);
        return b;
    }

    private FrameLayout iconChip(int iconRes, String desc) {
        FrameLayout t = new FrameLayout(this);
        ImageView iv = Icons.view(this, iconRes, Theme.MUTED, 20);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(20), dp(20));
        ilp.gravity = Gravity.CENTER;
        iv.setLayoutParams(ilp);
        t.addView(iv);
        t.setContentDescription(desc);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(13));
        bg.setColor(Theme.INPUT);
        bg.setStroke(dp(1), Theme.BORDER);
        t.setBackground(MainActivity.ripple(bg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        t.setLayoutParams(lp);
        t.setClickable(true);
        return t;
    }

    private LinearLayout buildErrorPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Theme.BG);
        panel.setPadding(dp(28), dp(28), dp(28), dp(28));
        panel.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ImageView icon = Icons.view(this, R.drawable.ic_info,
            Theme.ACCENT_LIGHT, 44);
        LinearLayout.LayoutParams ielp = new LinearLayout.LayoutParams(dp(44), dp(44));
        ielp.gravity = Gravity.CENTER_HORIZONTAL;
        icon.setLayoutParams(ielp);
        panel.addView(icon);

        errorText = new TextView(this);
        errorText.setTextColor(Theme.TEXT);
        errorText.setTextSize(16);
        errorText.setGravity(Gravity.CENTER);
        errorText.setLineSpacing(0, 1.3f);
        errorText.setPadding(0, dp(12), 0, dp(18));
        panel.addView(errorText);

        Button retry = new Button(this);
        retry.setText("Try again");
        retry.setAllCaps(false);
        retry.setTextColor(Theme.TEXT);
        GradientDrawable retryBg = new GradientDrawable();
        retryBg.setCornerRadius(dp(12));
        retryBg.setColor(Theme.ACCENT);
        retry.setBackground(retryBg);
        retry.setOnClickListener(v -> {
            hideError();
            if (web != null) {
                String url = web.getUrl();
                if (url == null || url.startsWith("about:")) web.loadUrl(HOME);
                else web.reload();
            }
        });
        panel.addView(retry);

        Button home = new Button(this);
        home.setText("Back to slots");
        home.setAllCaps(false);
        home.setTextColor(Theme.TEXT);
        GradientDrawable homeBg = new GradientDrawable();
        homeBg.setCornerRadius(dp(12));
        homeBg.setColor(Theme.INPUT);
        homeBg.setStroke(dp(1), Theme.BORDER);
        home.setBackground(homeBg);
        LinearLayout.LayoutParams homeLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        homeLp.setMargins(0, dp(10), 0, 0);
        home.setLayoutParams(homeLp);
        home.setOnClickListener(v -> goHome());
        panel.addView(home);
        return panel;
    }

    private void showError(String message) {
        if (destroyed) return;
        errorText.setText(message);
        errorPanel.setVisibility(View.VISIBLE);
        errorPanel.bringToFront();
        progress.setVisibility(View.GONE);
    }

    private void hideError() {
        if (errorPanel != null) errorPanel.setVisibility(View.GONE);
    }

    private void showMenu(View anchor) {
        // v32: rounded icon sheet instead of plain PopupMenu.
        SlotStore restoreStore = new SlotStore(this);
        boolean restore = restoreStore.restoreLastSession();
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_rotate_cw, "Reload page",
            null, () -> reloadPage()));
        items.add(new Ui.MenuItem(R.drawable.ic_house, "Open Muse home",
            "Main chat for " + myName(),
            () -> { hideError(); openMainChat(); }));
        items.add(new Ui.MenuItem(R.drawable.ic_smartphone,
            desktopUa ? "Use mobile view" : "Use desktop view",
            null, () -> toggleUa()));
        items.add(new Ui.MenuItem(R.drawable.ic_download_bold, "Downloads",
            "Files downloaded in znode", () -> openDownloads()));
        items.add(new Ui.MenuItem(R.drawable.ic_zap, "Refresh weekly usage",
            "Check " + myName() + "'s usage ring",
            () -> startUsageDiscovery()));
        items.add(new Ui.MenuItem(R.drawable.ic_activity, "Probe checklist",
            "Team-session probe status", () -> showProbeOverlay()));
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Profile",
            "Name, pic and usage for " + myName(),
            () -> showSlotProfileSheet()));
        items.add(new Ui.MenuItem(R.drawable.ic_clock,
            "Restore last session: " + (restore ? "ON" : "OFF"),
            restore ? "Reopens the session you left in this slot"
                : "Opens Muse main chat for this slot",
            () -> {
                SlotStore st = new SlotStore(this);
                boolean on = !st.restoreLastSession();
                st.setRestoreLastSession(on);
                TopToast.show(this, on
                    ? "Will reopen the session you left in this slot"
                    : "Will open Muse main chat for this slot", true);
            }));
        items.add(new Ui.MenuItem(R.drawable.ic_message_circle,
            "Link this session to a team\u2026",
            "Deliver team messages into this session only",
            () -> showLinkSessionDialog()));
        items.add(new Ui.MenuItem(R.drawable.ic_x,
            "Close slot (free RAM, keep login)", null,
            () -> closeSlotProcess()));
        items.add(new Ui.MenuItem(R.drawable.ic_trash,
            "Reset slot (wipe login)", "Login and site data are wiped",
            true, null, () -> confirmReset()));
        Ui.menuSheet(this, myName(), "Slot options", items);
    }

    private void confirmReset() {
        if (busyGuard()) return;
        Ui.builder(this)
            .setTitle("Reset " + myName() + "?")
            .setMessage("This wipes this slot's Muse login, cookies and site data. "
                + "Other slots are not touched.")
            .setPositiveButton("Reset", (d, w) -> resetSlotData())
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ---------- Navigation ----------

    /** v30: one guard for every action that would strand or
     *  hijack a running automation. Home/switch/back already had
     *  it; Downloads, profile Edit, menu Close/Reset/usage/link
     *  did not — tapping them mid-round silently cancelled the
     *  team message or navigated the page away under the probe. */
    private boolean busyGuard() {
        if (probeActive) {
            TopToast.show(this, "Probe in progress for " + myName()
                + " — cancel it from the checklist first.", true);
            showProbeOverlay();
            return true;
        }
        if (teamActive) {
            TopToast.show(this, "Team message in progress for " + myName()
                + " — wait for the reply or cancel from the Team tab.", true);
            return true;
        }
        return false;
    }

    private void goHome() {
        if (busyGuard()) return;
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void openDownloads() {
        if (busyGuard()) return;
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("openTab", "downloads");
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void switchToSlot(int target) {
        if (busyGuard()) return;
        Intent i = new Intent(this, SlotStore.slotClass(target));
        i.putExtra("slot", target);
        i.putExtra("names", slotNames);
        i.putExtra("manualNames", slotManualNames);
        i.putExtra("colors", slotColors);
        i.putExtra("roles", slotRoles);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        // Keep this slot's activity/process warm in its own task so switching
        // back is instant and its Muse page state survives.
    }

    @Override public void onBackPressed() {
        if (downloadBubble != null && downloadBubble.handleBack()) return;
        if (probeActive) {
            Ui.builder(this)
                .setTitle("Probe in progress")
                .setMessage("Cancel the session probe for " + myName()
                    + " and go back?")
                .setPositiveButton("Cancel probe", (d, w) -> {
                    cancelProbe();
                    openAbout();
                })
                .setNegativeButton("Keep probing", null)
                .show();
            return;
        }
        if (teamActive) {
            // Leaving now would strand the team job waiting forever.
            Ui.builder(this)
                .setTitle("Team message in progress")
                .setMessage(myName() + " is working on a team message. "
                    + "Cancel it and go back to the Team Room?")
                .setPositiveButton("Cancel message", (d, w) ->
                    finishTeam("failed", "", cancelledByOwner()))
                .setNegativeButton("Keep waiting", null)
                .show();
            return;
        }
        if (errorPanel != null && errorPanel.getVisibility() == View.VISIBLE) {
            hideError();
            return;
        }
        if (web != null && web.canGoBack()) web.goBack();
        else goHome();
    }

    // ---------- WebView ----------

    private void createWebView() {
        web = new WebView(this);
        web.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        webHolder.addView(web, 0);
        setupWebView();
    }

    private void setupWebView() {
        try { WebView.setWebContentsDebuggingEnabled(false); }
        catch (Throwable ignored) { }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setSafeBrowsingEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (desktopUa) s.setUserAgentString(DESKTOP_UA);
        defaultUa = s.getUserAgentString();
        if (desktopUa) { /* defaultUa captured after override is wrong; fix below */ }
        // Capture the real default UA once, before any desktop override sticks.
        if (defaultUa != null && defaultUa.contains("X11; Linux")) {
            defaultUa = WebSettings.getDefaultUserAgent(this);
        }

        installBridge();
        // v17: remember real touches so the download bridge only acts
        // on user-initiated file taps, not arbitrary page scripts.
        web.setOnTouchListener((v, ev) -> {
            lastTouchAt = System.currentTimeMillis();
            return false;
        });

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(
                    WebView v, WebResourceRequest req) {
                // v37 allowlist: muse.ai + Google sign-in stay in
                // the slot; other web/mail/tel links open in the
                // system browser/app; intent:/file:/data:/etc are
                // blocked. Subframes keep web content only.
                String url = req.getUrl() == null ? ""
                    : req.getUrl().toString();
                switch (EngineProfiles.navDecision(url,
                        req.isForMainFrame())) {
                    case ALLOW: return false;
                    case EXTERNAL:
                        try {
                            startActivity(new Intent(
                                Intent.ACTION_VIEW, Uri.parse(url)));
                        } catch (Throwable ignored) { }
                        return true;
                    default:
                        Diagnostics.log("slot nav-blocked slot"
                            + slotNumber() + " code=nav-blocked");
                        return true;
                }
            }

            @Override public void onPageStarted(WebView v, String url,
                    android.graphics.Bitmap favicon) {
                hideError();
                progress.setVisibility(View.VISIBLE);
            }

            @Override public void doUpdateVisitedHistory(
                    WebView v, String url, boolean isReload) {
                saveRestorePoint(url);
            }

            @Override public void onPageFinished(WebView v, String url) {
                progress.setVisibility(View.GONE);
                saveRestorePoint(url);
                CookieManager.getInstance().flush();
                // v37: bridge shim first (muse.ai only), then the
                // download hook that calls through it.
                if (url != null && isMuseUrl(url)) injectBridgeShim();
                injectDownloadHook();
                // v30 login guidance: Google blocks sign-in inside
                // embedded WebViews ("disallowed_useragent"), which
                // stranded fresh testers on an unexplained error
                // page. Name the working path: email + code.
                if (url != null && url.contains("accounts.google.com")) {
                    if (!googleHintShown) {
                        googleHintShown = true;
                        TopToast.show(BaseSlotActivity.this,
                            "Google sign-in is blocked inside apps like "
                            + "znode. Press Back and log in with "
                            + "email + code instead — that works here.",
                            true);
                        Diagnostics.log("login google-blocked hint slot"
                            + slotNumber());
                    }
                } else if (url != null && isMuseUrl(url)) {
                    googleHintShown = false;
                }
                if (url != null && isMuseUrl(url)) {
                    // Identity (avatar+name) may render late: retry a few times.
                    handler.postDelayed(() -> grabIdentityFromPage(), 2000);
                    handler.postDelayed(() -> grabIdentityFromPage(), 6000);
                    handler.postDelayed(() -> grabIdentityFromPage(), 12000);
                    // v18: bounded weekly-usage scrape on slot open.
                    scheduleUsageScrape(3500, false);
                }
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest req,
                    WebResourceError error) {
                if (req.isForMainFrame()) {
                    showError("This slot couldn't load Muse.\n"
                        + error.getDescription()
                        + "\n\nCheck your internet, then try again. Your login in this slot is safe.");
                }
            }

            @Override public void onReceivedHttpError(WebView v, WebResourceRequest req,
                    WebResourceResponse response) {
                // 4xx/5xx on the main page: let Muse's own page show if it rendered;
                // only surface a hard server failure with no content.
                if (req.isForMainFrame() && response.getStatusCode() >= 500) {
                    showError("Muse's server returned an error ("
                        + response.getStatusCode() + ").\nWait a moment and try again.");
                }
            }

            @Override public void onReceivedSslError(WebView v,
                    SslErrorHandler handler, SslError error) {
                handler.cancel(); // never proceed past a bad certificate silently
                showError("Secure connection to Muse failed, so the page was not opened "
                    + "to protect your login.\nCheck your phone's date/time and internet, "
                    + "then try again.");
            }

            @Override public boolean onRenderProcessGone(WebView v,
                    RenderProcessGoneDetail detail) {
                Diagnostics.log("renderer gone slot" + slotNumber()
                    + " crashed=" + (detail != null && detail.didCrash())
                    + " teamActive=" + teamActive);
                // Renderer crashed (often low memory): recreate instead of dying.
                recreateWebViewAfterCrash(detail != null && detail.didCrash());
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                progress.setProgress(p);
                progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override public boolean onCreateWindow(WebView v, boolean isDialog,
                    boolean isUserGesture, android.os.Message resultMsg) {
                // Auth/popup windows: load them in this same slot instead of dropping them.
                try { WebView.setWebContentsDebuggingEnabled(false); }
                catch (Throwable ignored) { }
                WebView popup = new WebView(BaseSlotActivity.this);
                popupWebViews.add(popup);
                // No bridge on popups, ever (v37): they only route
                // muse/auth URLs into the slot, external links to
                // the system browser, dangerous schemes nowhere.
                popup.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(
                            WebView pv, WebResourceRequest req) {
                        String url = req.getUrl() == null ? ""
                            : req.getUrl().toString();
                        switch (EngineProfiles.navDecision(url,
                                req.isForMainFrame())) {
                            case ALLOW:
                                if (web != null
                                        && req.isForMainFrame())
                                    web.loadUrl(url);
                                return true;
                            case EXTERNAL:
                                try {
                                    startActivity(new Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(url)));
                                } catch (Throwable ignored) { }
                                return true;
                            default:
                                Diagnostics.log("slot popup "
                                    + "nav-blocked slot"
                                    + slotNumber()
                                    + " code=nav-blocked");
                                return true;
                        }
                    }
                    @Override public boolean onRenderProcessGone(
                            WebView pv, RenderProcessGoneDetail d) {
                        // v37: true + safe destroy + plain status;
                        // main slot renderer callback recovers the
                        // visible page separately.
                        Diagnostics.log("slot popup renderer-gone "
                            + "slot" + slotNumber()
                            + " code=render-process-gone");
                        popupWebViews.remove(pv);
                        try { pv.stopLoading(); pv.destroy(); }
                        catch (Throwable ignored) { }
                        TopToast.show(BaseSlotActivity.this,
                            "A popup page crashed and was closed. "
                            + "Your slot login is safe.", true);
                        return true;
                    }
                });
                WebView.WebViewTransport transport =
                    (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }

            @Override public void onCloseWindow(WebView window) {
                popupWebViews.remove(window);
                try { window.stopLoading(); window.destroy(); }
                catch (Throwable ignored) { }
            }

            @Override public boolean onShowFileChooser(WebView v,
                    ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), 1001);
                } catch (Exception e) {
                    fileCallback = null;
                    TopToast.show(BaseSlotActivity.this, "No file picker available", false);
                    return false;
                }
                return true;
            }
        });

        // v17 downloads: https (slot cookies), blob: (in-page fetch),
        // data: — the old DownloadManager path silently failed on
        // blob:/data: Muse attachments. See Downloads.java.
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, len) -> {
            String pid = pendingRedispatchId;
            if (pid != null && System.currentTimeMillis()
                    < pendingRedispatchUntil && url != null) {
                // v19 layer (d): page re-created the download after our
                // re-click; route into the SAME entry, no duplicate.
                pendingRedispatchId = null;
                Diagnostics.log("download layer slot" + slotNumber()
                    + " redispatch-listener scheme="
                    + (url.contains(":") ? url.substring(0, url.indexOf(':')) : "?"));
                String[] info = blobDownloads.get(pid);
                if (url.startsWith("blob:")) {
                    if (Downloads.resetBlob(this, pid)) {
                        if (info != null) info[0] = url;
                        fetchBlobInPage(pid, url);
                    }
                    return;
                }
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    Downloads.convertToHttp(this, pid, url, userAgent);
                    return;
                }
            }
            startDownload(url, userAgent, contentDisposition, mimeType, len, null);
        });
    }


    // ---------- v17/v19 in-app downloads ----------
    // v19 phone evidence: v17 captured blob: href+name but JS
    // fetch(blobUrl) failed instantly ("Failed to fetch") — the blob
    // was revoked / created elsewhere before fetch. Fix: early hook
    // wraps URL.createObjectURL and keeps the Blob object itself
    // (bounded map), revoke is delayed, then layered attempts:
    // stored Blob -> fetch -> XHR -> re-click original anchor ->
    // alt https link. Every layer logs; URLs/tokens never logged.

    private void startDownload(String url, String userAgent,
                               String contentDisposition, String mimeType,
                               long len, String nameHint) {
        startDownload(url, userAgent, contentDisposition, mimeType, len,
            nameHint, null);
    }

    private void startDownload(String url, String userAgent,
                               String contentDisposition, String mimeType,
                               long len, String nameHint, String altUrl) {
        if (url == null || url.isEmpty()) return;
        // Dedupe: anchor.click wrapper + click listener + DownloadListener
        // can all fire for one tap.
        String key = url.hashCode() + "|" + nameHint;
        long now = System.currentTimeMillis();
        if (key.equals(lastDownloadKey) && now - lastDownloadAt < 2500) {
            Diagnostics.log("download duplicate ignored slot" + slotNumber());
            return;
        }
        lastDownloadKey = key; lastDownloadAt = now;
        try {
            Downloads.Entry e;
            if (url.startsWith("https://") || url.startsWith("http://")) {
                e = Downloads.startHttp(this, slotNumber(), url, userAgent,
                    contentDisposition, mimeType, len, nameHint);
            } else if (url.startsWith("blob:")) {
                e = Downloads.startBlob(this, slotNumber(), nameHint, mimeType);
                blobDownloads.put(e.id, new String[]{url,
                    nameHint == null ? "" : nameHint,
                    mimeType == null ? "" : mimeType,
                    altUrl == null ? "" : altUrl});
                fetchBlobInPage(e.id, url);
            } else if (url.startsWith("data:")) {
                e = Downloads.startData(this, slotNumber(), url, nameHint,
                    mimeType);
            } else {
                String scheme = url.contains(":")
                    ? url.substring(0, url.indexOf(':')) : "unknown";
                e = Downloads.failNow(this, slotNumber(), scheme, nameHint,
                    "unsupported link type");
                // v24: no download toast — bubble shows the failure.
                if (downloadBubble != null) downloadBubble.poke("failed-start");
                return;
            }
            if (downloadBubble != null) downloadBubble.poke("start");
            // v24: no download toast — floating bubble covers it.
        } catch (Throwable t) {
            Diagnostics.log("download start failed slot" + slotNumber()
                + ": " + t);
            if (downloadBubble != null) downloadBubble.poke("failed-start");
        }
    }

    /** v19 retry from Downloads screen (same entry, layers re-run). */
    private void retryBlobDownload(String id) {
        if (id == null) return;
        String[] info = blobDownloads.get(id);
        if (info == null || web == null) {
            // Slot process/page restarted: blob object is gone.
            Downloads.markFailed(this, id,
                "link expired — tap the file in chat again");
            TopToast.show(this, "Link expired — tap the file in chat again", true);
            Diagnostics.log("download retry expired slot" + slotNumber());
            return;
        }
        redispatchTried.remove(id);
        if (Downloads.resetBlob(this, id)) {
            if (downloadBubble != null) downloadBubble.poke("retry");
            fetchBlobInPage(id, info[0]);
        }
    }

    /** Layers (a)-(c) in page; (d) re-click + (e) alt https in Java. */
    private void fetchBlobInPage(String id, String blobUrl) {
        if (web == null) {
            Downloads.blobFail(this, id, "page closed");
            return;
        }
        String js = "(function(){"
            + "var id=" + JSONObject.quote(id) + ";"
            + "var url=" + JSONObject.quote(blobUrl) + ";"
            + "var H=window.__znodeDlHook;"
            + "function layer(n,info){try{ZnodeBridge.onDownloadLayer(id,n,String(info));}catch(e){}}"
            + "function stream(b,n){"
            + " if(!b){throw new Error('empty blob');}"
            + " if(b.size>" + Downloads.MAX_BYTES + "){"
            + "  ZnodeBridge.onDownloadFail(id,'file larger than 100 MB limit');return;}"
            + " layer(n,'ok size='+b.size+' type='+(b.type||'?'));"
            + " b.arrayBuffer().then(function(buf){"
            + "  var bytes=new Uint8Array(buf);var CH=196608;var seq=0;"
            + "  function send(off){"
            + "   if(off>=bytes.length){ZnodeBridge.onDownloadDone(id);return;}"
            + "   var end=Math.min(off+CH,bytes.length);var bin='';"
            + "   for(var i=off;i<end;i+=32768){"
            + "    bin+=String.fromCharCode.apply(null,"
            + "     bytes.subarray(i,Math.min(i+32768,end)));}"
            + "   ZnodeBridge.onDownloadChunk(id,seq++,bytes.length,"
            + "    b.type||'',btoa(bin));"
            + "   setTimeout(function(){send(end);},0);}"
            + "  if(bytes.length===0){"
            + "   ZnodeBridge.onDownloadChunk(id,0,0,b.type||'','');"
            + "   ZnodeBridge.onDownloadDone(id);}"
            + "  else send(0);"
            + " }).catch(function(err){layer(n,'stream-fail '"
            + "   +(err&&err.name||'')+':'+(err&&err.message||err));"
            + "   ZnodeBridge.onDownloadLayersFailed(id);});}"
            + "function tryXhr(){"
            + " try{var x=new XMLHttpRequest();x.open('GET',url,true);"
            + "  x.responseType='blob';"
            + "  x.onload=function(){if(x.response)stream(x.response,'xhr');"
            + "   else{layer('xhr','fail empty');"
            + "    ZnodeBridge.onDownloadLayersFailed(id);}};"
            + "  x.onerror=function(){layer('xhr','fail network');"
            + "   ZnodeBridge.onDownloadLayersFailed(id);};"
            + "  x.send();}"
            + " catch(err){layer('xhr','fail '+(err&&err.name||'')+':'"
            + "  +(err&&err.message||err));"
            + "  ZnodeBridge.onDownloadLayersFailed(id);}}"
            + "function tryFetch(){"
            + " fetch(url).then(function(r){return r.blob();})"
            + " .then(function(b){stream(b,'fetch');})"
            + " .catch(function(err){layer('fetch','fail '"
            + "   +(err&&err.name||'')+':'+(err&&err.message||err));"
            + "   tryXhr();});}"
            // (a) stored Blob object captured at createObjectURL time
            + "var rec=H&&H.store?H.store.get(url):null;"
            + "if(rec&&rec.blob){"
            + " layer('stored-blob','hit size='+rec.blob.size"
            + "  +' ageMs='+(Date.now()-rec.t)+' revoked='+!!rec.revoked);"
            + " try{stream(rec.blob,'stored-blob');}"
            + " catch(err){layer('stored-blob','fail '"
            + "  +(err&&err.name||'')+':'+(err&&err.message||err));tryFetch();}"
            + "}else{layer('stored-blob','miss stored='"
            + "  +(H&&H.store?H.store.size:-1));tryFetch();}"
            + "})();";
        try { web.evaluateJavascript(js, null); }
        catch (Exception ex) {
            Downloads.blobFail(this, id, "page fetch inject failed");
        }
    }

    /** Layers (a)-(c) failed: (d) re-click original anchor once so the
     *  page recreates the blob (hook captures it this time), then
     *  (e) alt https link, else honest failure. */
    private void onBlobLayersFailed(String id) {
        String[] info = blobDownloads.get(id);
        String alt = info != null && info.length > 3 ? info[3] : "";
        if (!redispatchTried.contains(id) && web != null) {
            redispatchTried.add(id);
            pendingRedispatchId = id;
            pendingRedispatchUntil = System.currentTimeMillis() + 6000;
            Diagnostics.log("download layer slot" + slotNumber()
                + " redispatch reclick");
            String js = "(function(){var H=window.__znodeDlHook;"
                + "var last=H&&H.last;"
                + "if(last&&last.a&&document.contains(last.a)){"
                + " H.bypassUntil=Date.now()+3000;"
                + " try{last.a.click();"
                + "  ZnodeBridge.onDownloadLayer(" + JSONObject.quote(id)
                + ",'redispatch','clicked');}"
                + " catch(e){ZnodeBridge.onDownloadLayer("
                + JSONObject.quote(id) + ",'redispatch','fail '"
                + "+(e&&e.name||'')+':'+(e&&e.message||e));}"
                + "}else{ZnodeBridge.onDownloadLayer("
                + JSONObject.quote(id)
                + ",'redispatch','no-anchor');}})();";
            try { web.evaluateJavascript(js, null); }
            catch (Exception ignored) { }
            handler.postDelayed(() -> {
                if (id.equals(pendingRedispatchId)) {
                    pendingRedispatchId = null;
                    Diagnostics.log("download layer slot" + slotNumber()
                        + " redispatch no-listener");
                    blobAltOrFail(id, alt);
                }
            }, 6500);
            return;
        }
        blobAltOrFail(id, alt);
    }

    private void blobAltOrFail(String id, String alt) {
        if (alt != null && (alt.startsWith("https://")
                || alt.startsWith("http://"))) {
            String ua = web == null ? null
                : web.getSettings().getUserAgentString();
            if (Downloads.convertToHttp(this, id, alt, ua)) return;
        }
        Downloads.blobFail(this, id,
            "Failed to fetch — tap the file in chat again");
    }

    /** v19 early hook: capture Blobs at createObjectURL, delay revoke,
     *  capture file-link taps (incl. programmatic anchor clicks and
     *  same-origin iframes). Idempotent; safe to inject repeatedly. */
    private void injectDownloadHook() {
        if (web == null || destroyed) return;
        // v37: only muse.ai pages get the hook (and bridge shim);
        // external/auth pages must not capture blobs or call in.
        if (!isMuseUrl(web.getUrl())) return;
        injectBridgeShim();
        String js = "(function(){"
            + "if(window.__znodeDlHook){try{window.__znodeDlHook.frames();}catch(e){}return;}"
            + "var store=new Map();"
            + "var H={store:store,last:null,bypassUntil:0};"
            + "window.__znodeDlHook=H;"
            + "function log(m){try{ZnodeBridge.onDownloadLog(String(m));}catch(e){}}"
            + "function altOf(a){"
            + " var attrs=['data-download-url','data-url','data-href','data-file-url','data-src'];"
            + " for(var i=0;i<attrs.length;i++){var v=a.getAttribute&&a.getAttribute(attrs[i]);"
            + "  if(v&&/^https?:/.test(v))return v;}"
            + " var p=a.closest?a.closest('[data-download-url]'):null;"
            + " if(p){var v2=p.getAttribute('data-download-url');"
            + "  if(v2&&/^https?:/.test(v2))return v2;}"
            + " return '';}"
            + "function isDl(a){"
            + " if(!a||!a.href)return false;"
            + " var href=a.href;"
            + " return a.hasAttribute('download')"
            + "  ||href.indexOf('blob:')===0||href.indexOf('data:')===0"
            + "  ||/\\.(apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|docx?|xlsx?|pptx?|txt|md|csv|json|html?)(\\?|#|$)/i.test(href);}"
            + "function request(a,via){"
            + " var href=a.href;"
            + " var rec=store.get(href);"
            + " H.last={a:a,href:href,t:Date.now()};"
            + " log('tap via='+via+' scheme='+(href.split(':')[0]||'?')"
            + "  +' stored='+(rec?('size='+rec.blob.size+' ageMs='"
            + "   +(Date.now()-rec.t)):'miss')"
            + "  +' alt='+(altOf(a)?'https':'none'));"
            + " ZnodeBridge.requestDownload2(href,"
            + "  a.getAttribute('download')||'',a.type||'',altOf(a));}"
            + "function install(win,label){"
            + " try{"
            + "  if(win.__znodeDlInstalled)return;"
            + "  win.__znodeDlInstalled=1;"
            + "  var U=win.URL;"
            + "  var origCreate=U.createObjectURL.bind(U);"
            + "  var origRevoke=U.revokeObjectURL.bind(U);"
            + "  U.createObjectURL=function(obj){"
            + "   var u=origCreate(obj);"
            + "   try{if(obj&&typeof obj.size==='number'){"
            + "    store.set(u,{blob:obj,t:Date.now(),revoked:false});"
            + "    while(store.size>20){var k=store.keys().next().value;"
            + "     var old=store.get(k);store.delete(k);"
            + "     if(old&&old.revoked){try{origRevoke(k);}catch(e){}}}"
            + "   }}catch(e){}"
            + "   return u;};"
            + "  U.revokeObjectURL=function(u){"
            + "   var rec=store.get(u);"
            + "   if(rec){rec.revoked=true;"
            + "    setTimeout(function(){"
            + "     if(store.get(u)===rec){store.delete(u);"
            + "      try{origRevoke(u);}catch(e){}}},600000);"
            + "    return;}"
            + "   return origRevoke(u);};"
            + "  var doc=win.document;"
            + "  doc.addEventListener('click',function(ev){"
            + "   if(Date.now()<H.bypassUntil)return;"
            + "   var a=ev.target&&ev.target.closest"
            + "    ?ev.target.closest('a'):null;"
            + "   if(!isDl(a))return;"
            + "   ev.preventDefault();ev.stopPropagation();"
            + "   request(a,'click-'+label);"
            + "  },true);"
            + "  var proto=win.HTMLAnchorElement&&win.HTMLAnchorElement.prototype;"
            + "  if(proto&&proto.click&&!proto.__znodeWrapped){"
            + "   var origClick=proto.click;"
            + "   proto.click=function(){"
            + "    try{if(isDl(this)&&!doc.contains(this)"
            + "      &&Date.now()>=H.bypassUntil){request(this,'prog-click');}}"
            + "    catch(e){}"
            + "    return origClick.apply(this,arguments);};"
            + "   proto.__znodeWrapped=1;}"
            + "  log('hook installed '+label+' origin='"
            + "   +((win.location&&win.location.origin)||'?'));"
            + " }catch(e){log('hook fail '+label+' '"
            + "  +(e&&e.name||'')+':'+(e&&e.message||e));}}"
            + "H.frames=function(){"
            + " var fs=document.querySelectorAll('iframe');"
            + " for(var i=0;i<fs.length;i++){"
            + "  try{var w=fs[i].contentWindow;"
            + "   if(w&&w.document)install(w,'frame'+i);}"
            + "  catch(e){log('frame'+i+' cross-origin skip');}}};"
            + "install(window,'main');"
            + "H.frames();"
            + "setInterval(function(){H.frames();},4000);"
            + "})();";
        try { web.evaluateJavascript(js, null); }
        catch (Exception ignored) { }
    }

    private void recreateWebViewAfterCrash(boolean crashed) {
        if (destroyed) return;
        if (teamActive) {
            // Reply state is lost with the renderer; report honestly and
            // return to Team instead of polling a freshly loaded home page.
            finishTeam("failed", "", "Slot page crashed while replying. "
                + "Open the slot to read manually.");
            return;
        }
        // v27 audit: renderer loss must fail probe/usage automation
        // and open blob downloads, not let them run against the
        // freshly loaded restore page.
        if (probeActive) {
            probeActive = false;
            setupForTeam = false;
            try { updateProbeUi(); } catch (Throwable ignored) { }
            Diagnostics.log("probe aborted: renderer gone slot"
                + slotNumber());
        }
        if (usageNavActive) {
            try { finishUsageDiscovery(false); }
            catch (Throwable ignored) { usageNavActive = false; }
        }
        try { Downloads.sweepStaleBlobs(this); }
        catch (Throwable ignored) { }
        if (fileCallback != null) {
            try { fileCallback.onReceiveValue(null); }
            catch (Throwable ignored) { }
            fileCallback = null;
        }
        try {
            if (web != null) {
                webHolder.removeView(web);
                web.destroy();
            }
        } catch (Exception ignored) { }
        web = null;
        createWebView();
        web.loadUrl(restoreUrl());
        TopToast.show(this, crashed
            ? "This slot recovered from a crash and reloaded Muse. Login kept."
            : "This slot was restarted by Android to free memory. Reloading Muse…", true);
    }

    private void reloadPage() {
        hideError();
        if (web == null) { createWebView(); web.loadUrl(HOME); return; }
        if (web.getUrl() == null) web.loadUrl(HOME);
        else web.reload();
    }

    private void toggleUa() {
        if (web == null || busyGuard()) return;
        desktopUa = !desktopUa;
        web.getSettings().setUserAgentString(desktopUa ? DESKTOP_UA : defaultUa);
        web.reload();
        TopToast.show(this, desktopUa
            ? "Desktop view on (can help if the page looks broken)"
            : "Mobile view on", false);
    }

    private void resetSlotData() {
        if (busyGuard()) return;
        String oldName = myName();
        // v30: reset used to wipe only cookies/site data. The
        // fetched identity, avatar, team links, usage and probe
        // link survived, so home kept showing the wiped agent as
        // connected and teams kept sending into this slot — into
        // a logged-out page, or worse, a different account that
        // logged in next. Clear all of it; cancel this slot's
        // in-flight downloads too.
        try {
            for (Downloads.Entry e : Downloads.list(this)) {
                if (e.slot == slotNumber()
                        && "downloading".equals(e.status)) {
                    Downloads.requestCancel(this, e.id);
                }
            }
        } catch (Throwable ignored) { }
        try { new SlotStore(this).clearSlotFiles(slotNumber()); }
        catch (Throwable ignored) { }
        try { TeamLinkStore.removeSlot(this, slotNumber()); }
        catch (Throwable ignored) { }
        try { UsageStore.clearSlot(this, slotNumber()); }
        catch (Throwable ignored) { }
        try {
            ProbeStore.linkFile(this, slotNumber()).delete();
            ProbeStore.requestFile(this, slotNumber()).delete();
        } catch (Throwable ignored) { }
        try {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            WebStorage.getInstance().deleteAllData();
            if (web != null) {
                web.clearCache(true);
                web.clearHistory();
                web.clearFormData();
            }
        } catch (Exception ignored) { }
        Diagnostics.log("slot reset slot" + slotNumber()
            + " identity/links/usage cleared");
        TopToast.show(this, oldName + " reset. Log in again in this slot.", true);
        handler.postDelayed(() -> closeSlotProcess(true), 1500);
    }

    private void closeSlotProcess() { closeSlotProcess(false); }

    private void closeSlotProcess(boolean force) {
        if (!force) {
            if (busyGuard()) return;
            if (usageNavActive) {
                TopToast.show(this, "Still looking for weekly usage — "
                    + "wait a few seconds, then close.", true);
                return;
            }
            // v30: closing kills this process; an in-flight
            // download from this slot dies with it. Warn first
            // (only when UI exists to show the dialog).
            if (webHolder != null) {
                boolean downloading = false;
                try {
                    for (Downloads.Entry e : Downloads.list(this)) {
                        if (e.slot == slotNumber()
                                && "downloading".equals(e.status)) {
                            downloading = true;
                            break;
                        }
                    }
                } catch (Throwable ignored) { }
                if (downloading) {
                    Ui.builder(this)
                        .setTitle("Download in progress")
                        .setMessage("Closing this slot stops its "
                            + "download. Close anyway?")
                        .setPositiveButton("Close slot",
                            (d, w) -> closeSlotProcess(true))
                        .setNegativeButton("Keep downloading", null)
                        .show();
                    return;
                }
            }
        }
        // Free this slot's RAM/process. Login data on disk is untouched.
        try { finishAndRemoveTask(); } catch (Exception ignored) { finish(); }
        handler.postDelayed(() -> Process.killProcess(Process.myPid()), 300);
    }

    // ---------- Lifecycle / memory ----------

    @Override protected void onPause() {
        Phase6.noteBackground();
        super.onPause();
        if (web != null) saveRestorePoint(web.getUrl());
        handler.removeCallbacks(restorePoll);
        if (downloadBubble != null) downloadBubble.stop();
        CookieManager.getInstance().flush();
        if (web != null) {
            web.onPause();
            web.pauseTimers();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Phase6.maybeLock(this);
        if (downloadBubble != null) downloadBubble.start();
        handler.removeCallbacks(restorePoll);
        handler.postDelayed(restorePoll, 3000);
        if (web != null) {
            web.resumeTimers();
            web.onResume();
            // Re-grab identity when returning to the slot. v27:
            // reset attempt budget after 10 min away (login may have
            // completed since attempts were spent on a login page).
            if (System.currentTimeMillis() - lastIdentityAttemptAt
                    > 600000L) {
                identityAttempts = 0;
            }
            handler.postDelayed(() -> grabIdentityFromPage(), 1500);
            scheduleUsageScrape(2500, false);
        }
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (web == null) return;
        // v45: thresholds extracted to Phase7.lowRamAction
        // (fixture-tested); cache clear keeps logins.
        int action = Phase7.lowRamAction(level);
        if ((action & 1) != 0) web.clearCache(false);
        if ((action & 2) != 0) web.freeMemory();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) {
            try { web.saveState(outState); } catch (Exception ignored) { }
        }
    }

    @Override protected void onDestroy() {
        if (probeActive) {
            probeActive = false;
            try {
                for (String k : ProbeStore.STEP_KEYS) {
                    String st = ProbeStore.stepStatus(probeState, k);
                    if ("running".equals(st)) {
                        ProbeStore.setStep(probeState, k, "failed",
                            "slot closed during probe");
                    } else if ("pending".equals(st)) {
                        ProbeStore.setStep(probeState, k, "skipped",
                            "slot closed");
                    }
                }
                if (probeState != null) {
                    probeState.put("finished", System.currentTimeMillis());
                    probeState.put("summary", "slot closed during probe");
                    ProbeStore.writeJson(
                        ProbeStore.stateFile(this, slotNumber()), probeState);
                }
                Diagnostics.log("probe slot" + slotNumber()
                    + " aborted: slot closed");
            } catch (Throwable ignored) { }
        }
        if (teamActive) {
            teamActive = false;
            try {
                JSONObject res = new JSONObject();
                res.put("slot", slotNumber());
                res.put("status", "failed");
                res.put("reply", "");
                res.put("reason", "Slot was closed before replying.");
                res.put("ts", System.currentTimeMillis());
            res.put("jobId", teamJobId == null ? "" : teamJobId);
                TeamStore.writeFile(new File(teamDir(), "res" + slotNumber() + ".json"),
                    res.toString());
            } catch (Exception ignored) { }
        }
        destroyed = true;
        if (downloadBubble != null) downloadBubble.stop();
        handler.removeCallbacksAndMessages(null);
        for (WebView pv : popupWebViews) {
            try { pv.stopLoading(); pv.destroy(); }
            catch (Throwable ignored) { }
        }
        popupWebViews.clear();
        if (fileCallback != null) {
            try { fileCallback.onReceiveValue(null); }
            catch (Throwable ignored) { }
            fileCallback = null;
        }
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        if (web != null) {
            try {
                ViewGroup parent = (ViewGroup) web.getParent();
                if (parent != null) parent.removeView(web);
                web.stopLoading();
                web.setWebChromeClient(null);
                web.setWebViewClient(null);
                web.removeAllViews();
                web.destroy();
            } catch (Exception ignored) { }
            web = null;
        }
        super.onDestroy();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001 && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }


    // ---------- Identity auto-grab: real agent name + profile pic ----------
    // Muse's animated agent avatar at top-center of the chat page is very
    // likely a <canvas>/<video> (v5 img-only scraping found only the default
    // Muse blob elsewhere in the DOM, and once an HTML file icon). v6 tries,
    // in order: canvas capture -> video frame -> identity <img> -> native
    // region capture (PixelCopy of the avatar rect). Default-blob and
    // document-icon images are rejected natively. Name comes from the label
    // adjacent to the identity block; status words ("Idle", "warming up"…)
    // are blacklisted in JS and again natively. Bridge is armed only briefly
    // after WE inject on a muse.ai page. No chat text is sent to native.

    private volatile long avatarGrabArmedUntil = 0L;
    private static final Object IDENTITY_LOCK = new Object();
    // v8 identity discipline: phone log showed attempts every 1-2s for
    // minutes. Budget per activity instance + minimum interval + stop
    // once identity is complete (name + strong pic, refreshed <=6h).
    private int identityAttempts = 0;
    private long lastIdentityAttemptAt = 0L;
    private int regionFailures = 0;
    private static final int MAX_IDENTITY_ATTEMPTS = 8;
    private static final long MIN_IDENTITY_INTERVAL_MS = 4000L;

    /** Name fetched + a strong (video/canvas) pic captured within 6h:
     *  nothing more to grab. A region pic does NOT complete identity —
     *  we still want to upgrade it to a clean video frame. */
    private boolean identityComplete() {
        try {
            SlotStore store = new SlotStore(this);
            if (store.fetchedName(slotNumber()) == null
                    && !store.nameIsManual(slotNumber())) return false;
            File custom = store.customAvatarFile(slotNumber());
            if (custom.exists() && custom.length() > 0) return true;
            JSONObject id = readIdentity();
            String picMethod = id.optString("picMethod", "");
            long picAge = System.currentTimeMillis() - id.optLong("picTs", 0L);
            boolean strong = "video".equals(picMethod) || "canvas".equals(picMethod);
            if (!(strong && picAge >= 0 && picAge < 6L * 3600 * 1000
                && store.avatarBitmap(slotNumber()) != null)) return false;
            // v9: also want the real avatar MOVEMENT. Complete only when
            // an animated file exists, or a fetch attempt was recorded
            // within 6h (blob src / download failed — don't spam retries).
            if (store.animatedAvatarFile(slotNumber()) != null) return true;
            if (store.animatedFramesFile(slotNumber()) != null) return true;
            long animAge = System.currentTimeMillis() - id.optLong("animTs", 0L);
            // v11: only a v11 failure blocks retry for 6h. A v9/v10
            // "blob-src" record must NOT block the new blob/frame capture.
            return animAge >= 0 && animAge < 6L * 3600 * 1000
                && id.optString("animResult", "").startsWith("v11-");
        } catch (Throwable e) {
            return false;
        }
    }

    // v11 animated-avatar session: token-armed chunked transfer from the
    // page (blob/https file bytes, or captured frames). Bounded + deduped.
    private volatile String animToken = "";
    private volatile long animArmedUntil = 0L;
    private final Object ANIM_LOCK = new Object();
    private java.io.ByteArrayOutputStream animBytes;
    private String animSrcKind = "";
    private int animExpectedSeq = 0;
    private final java.util.List<Bitmap> animFrames = new java.util.ArrayList<>();
    private JSONObject lastAnimRect;
    private boolean animSessionDone = false;

    /** v37 bridge guard (audit: onAnimChunk, onIdentity/onAvatar,
     *  requestDownload[2], onDownloadLayer/Log/LayersFailed/Chunk/
     *  Done/Fail — avatar + download blob flows only, all call
     *  sites in this file, all fire-and-forget).
     *
     *  Preferred: WebViewCompat.addWebMessageListener named
     *  "ZnodeBridgeNative", allowed origin https://muse.ai ONLY
     *  — the WebView itself refuses other origins (incl. subframes
     *  and any external page navigated into the slot), and we
     *  re-check sourceOrigin in code. Fallback (feature missing):
     *  addJavascriptInterface with a single postMessage(String)
     *  method that requires the per-process bridgeToken.
     *
     *  Either way page JS only ever sees window.ZnodeBridge, a shim
     *  injected by evaluateJavascript ONLY on muse.ai pages; the
     *  token lives in its closure, never on window, so an external
     *  page cannot learn it and cannot call the bridge. Existing
     *  ZnodeBridge.method(...) call sites are unchanged: the shim
     *  serialises {t,m,a} JSON to ZnodeBridgeNative.postMessage.
     *  Residual: script already running on muse.ai can call the
     *  shim methods (same trust as before); touch-arming (3s) and
     *  one-shot identity arming still gate the sensitive ones. */
    private void installBridge() {
        AvatarBridge bridge = new AvatarBridge();
        try {
            if (WebViewFeature.isFeatureSupported(
                    WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.addWebMessageListener(web,
                    "ZnodeBridgeNative",
                    java.util.Collections.singleton(
                        "https://muse.ai"),
                    (view, message, sourceOrigin, isMainFrame,
                            replyProxy) -> {
                        String origin = sourceOrigin == null ? ""
                            : sourceOrigin.toString();
                        if (!"https://muse.ai".equals(origin)) {
                            Diagnostics.log("bridge rejected slot"
                                + slotNumber()
                                + " code=bridge-origin");
                            return;
                        }
                        bridge.dispatch(message.getData());
                    });
                bridgeListenerMode = true;
                Diagnostics.log("bridge mode=web-message-listener slot"
                    + slotNumber());
                return;
            }
        } catch (Throwable t) {
            Diagnostics.log("bridge listener failed slot"
                + slotNumber() + " code=bridge-listener-failed");
        }
        // Token-guarded fallback: single entry point, token checked
        // inside dispatch before any method runs.
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void postMessage(String json) {
                bridge.dispatch(json);
            }
        }, "ZnodeBridgeNative");
        bridgeListenerMode = false;
        Diagnostics.log("bridge mode=token-fallback slot"
            + slotNumber());
    }

    /** Inject window.ZnodeBridge shim. Call ONLY on muse.ai pages;
     *  re-checks host in JS too, so a raced navigation cannot plant
     *  the token on another origin. Idempotent per page. */
    private void injectBridgeShim() {
        if (web == null || destroyed) return;
        if (!isMuseUrl(web.getUrl())) return;
        String js = "(function(){"
            + "if(location.protocol!=='https:'"
            + "||location.hostname!=='muse.ai')return;"
            + "if(window.ZnodeBridge&&window.ZnodeBridge.__znode)return;"
            + "var T=" + JSONObject.quote(bridgeToken) + ";"
            + "function send(m,args){try{"
            + "window.ZnodeBridgeNative.postMessage("
            + "JSON.stringify({t:T,m:m,a:args}));}catch(e){}}"
            + "var B={__znode:1};"
            + "['onAnimChunk','onIdentity','onAvatar','requestDownload',"
            + "'requestDownload2','onDownloadLayer','onDownloadLog',"
            + "'onDownloadLayersFailed','onDownloadChunk',"
            + "'onDownloadDone','onDownloadFail'].forEach(function(m){"
            + "B[m]=function(){send(m,[].slice.call(arguments));};});"
            + "window.ZnodeBridge=B;"
            + "})();";
        try { web.evaluateJavascript(js, null); }
        catch (Throwable ignored) { }
    }

    public class AvatarBridge {
        /** Single guarded entry: token must match (both modes;
         *  listener mode additionally origin-checked by WebView
         *  and above), method must be allowlisted. */
        void dispatch(String json) {
            try {
                if (json == null || json.length() > 4_000_000) return;
                JSONObject o = new JSONObject(json);
                if (!bridgeToken.equals(o.optString("t", ""))) {
                    Diagnostics.log("bridge rejected slot"
                        + slotNumber() + " code=bridge-token");
                    return;
                }
                String m = o.optString("m", "");
                JSONArray a = o.optJSONArray("a");
                if (a == null) a = new JSONArray();
                switch (m) {
                    case "onAnimChunk": onAnimChunk(a.optString(0)); break;
                    case "onIdentity": onIdentity(a.optString(0)); break;
                    case "onAvatar": onAvatar(a.optString(0)); break;
                    case "requestDownload":
                        requestDownload(a.optString(0),
                            a.optString(1), a.optString(2)); break;
                    case "requestDownload2":
                        requestDownload2(a.optString(0),
                            a.optString(1), a.optString(2),
                            a.optString(3)); break;
                    case "onDownloadLayer":
                        onDownloadLayer(a.optString(0),
                            a.optString(1), a.optString(2)); break;
                    case "onDownloadLog":
                        onDownloadLog(a.optString(0)); break;
                    case "onDownloadLayersFailed":
                        onDownloadLayersFailed(a.optString(0)); break;
                    case "onDownloadChunk":
                        onDownloadChunk(a.optString(0), a.optInt(1),
                            a.optLong(2), a.optString(3),
                            a.optString(4)); break;
                    case "onDownloadDone":
                        onDownloadDone(a.optString(0)); break;
                    case "onDownloadFail":
                        onDownloadFail(a.optString(0),
                            a.optString(1)); break;
                    default:
                        Diagnostics.log("bridge rejected slot"
                            + slotNumber() + " code=bridge-method");
                }
            } catch (Throwable t) {
                Diagnostics.log("bridge dispatch failed slot"
                    + slotNumber() + " code=bridge-dispatch");
            }
        }

        public void onAnimChunk(String json) {
            // Inline (not a new thread) so chunk order is preserved.
            try { handleAnimChunk(json); }
            catch (Throwable e) {
                Diagnostics.log("identity-anim slot" + slotNumber()
                    + " chunk failed: " + e);
            }
        }

        public void onIdentity(String json) {
            if (System.currentTimeMillis() > avatarGrabArmedUntil) return;
            avatarGrabArmedUntil = 0L; // one-shot per arming
            new Thread(() -> saveIdentity(json)).start();
        }

        // v17 download bridge. requestDownload only honours taps
        // within 3s of a real touch on the WebView.
        public void requestDownload(String url, String name, String mime) {
            if (System.currentTimeMillis() - lastTouchAt > 3000) {
                Diagnostics.log("download request ignored (no recent touch) slot"
                    + slotNumber());
                return;
            }
            handler.post(() -> startDownload(url,
                web == null ? null : web.getSettings().getUserAgentString(),
                null, mime, -1, name));
        }

        public void requestDownload2(String url, String name,
                                     String mime, String alt) {
            if (System.currentTimeMillis() - lastTouchAt > 3000) {
                Diagnostics.log("download request ignored (no recent touch) slot"
                    + slotNumber());
                return;
            }
            handler.post(() -> startDownload(url,
                web == null ? null : web.getSettings().getUserAgentString(),
                null, mime, -1, name, alt));
        }

        public void onDownloadLayer(String id, String layer, String info) {
            Diagnostics.log("download layer slot" + slotNumber()
                + " " + layer + " " + info);
        }

        public void onDownloadLog(String msg) {
            Diagnostics.log("download hook slot" + slotNumber() + " " + msg);
        }

        public void onDownloadLayersFailed(String id) {
            handler.post(() -> onBlobLayersFailed(id));
        }

        public void onDownloadChunk(String id, int seq, long total,
                                    String mime, String b64) {
            Downloads.blobChunk(BaseSlotActivity.this, id, seq, total,
                mime, b64 == null ? "" : b64);
        }

        public void onDownloadDone(String id) {
            Downloads.blobDone(BaseSlotActivity.this, id);
            handler.post(() -> {
                if (downloadBubble != null) downloadBubble.poke("done");
            });
        }

        public void onDownloadFail(String id, String reason) {
            Downloads.blobFail(BaseSlotActivity.this, id,
                reason == null ? "page fetch failed" : reason);
            handler.post(() -> {
                if (downloadBubble != null) downloadBubble.poke("failed");
            });
        }

        // Back-compat name; new JS uses onIdentity.
        public void onAvatar(String dataUrl) {
            try {
                JSONObject o = new JSONObject();
                o.put("dataUrl", dataUrl == null ? "" : dataUrl);
                o.put("method", "img");
                onIdentity(o.toString());
            } catch (Exception ignored) { }
        }
    }

    private void grabIdentityFromPage() {
        if (destroyed || web == null) return;
        // v30: identity capture (region screenshot / anim fetch)
        // must not run over a team/probe/usage automation page.
        if (teamActive || probeActive || usageNavActive) return;
        String url = web.getUrl();
        if (url == null || !isMuseUrl(url)) return;
        long now = System.currentTimeMillis();
        if (identityAttempts >= MAX_IDENTITY_ATTEMPTS) return;
        if (now - lastIdentityAttemptAt < MIN_IDENTITY_INTERVAL_MS) return;
        if (identityComplete()) return;
        identityAttempts++;
        lastIdentityAttemptAt = now;
        avatarGrabArmedUntil = System.currentTimeMillis() + 25000L;
        animToken = java.util.UUID.randomUUID().toString();
        animArmedUntil = System.currentTimeMillis() + 90000L;
        animSessionDone = false;
        try {
            web.evaluateJavascript(
                IDENTITY_JS.replace("__ZNODE_TOKEN__", animToken), null);
        }
        catch (Exception e) {
            Diagnostics.log("identity grab inject failed slot" + slotNumber() + ": " + e);
        }
    }

    private void saveIdentity(String json) {
        try {
            if (json == null || json.length() > 1600000) return;
            JSONObject o = new JSONObject(json);
            String candidate = o.optString("nameCandidate", o.optString("name", "")).trim();
            String jsNameReject = o.optString("nameReject", "");
            int score = o.optInt("score", 0);
            String method = o.optString("method", "none");
            String rejected = o.optString("rejected", "");
            String diag = o.optString("diag", "");
            String dataUrl = o.optString("dataUrl", "");
            boolean needRegion = o.optBoolean("needRegion", false);
            JSONObject rect = o.optJSONObject("rect");

            String nativeReject = SlotStore.nameRejectReason(candidate, slotNumber());
            boolean nameOk = nativeReject == null;
            String nameReject = nameOk ? "" :
                (!jsNameReject.isEmpty() ? jsNameReject : nativeReject);

            String picResult = "no-image";
            if (!dataUrl.isEmpty()) {
                picResult = saveAutoAvatar(dataUrl, score, method);
            }
            // v11 animated avatar: JS fetches the video source INSIDE the
            // page (blob: works there) and streams it via onAnimChunk, or
            // captures frames. Native https download is only a fallback
            // when JS reports failure. Static pic above is untouched.
            String animSrc = o.optString("animSrc", "");
            String animResult = "";
            lastAnimRect = rect;

            boolean picDone = "saved".equals(picResult)
                || picResult.startsWith("kept-") || "gallery-kept".equals(picResult);
            boolean regionWanted = !picDone && (needRegion || rect != null)
                && !"rejected-default-blob".equals(picResult)
                && !"rejected-document-icon".equals(picResult);
            // A blob/document img means the region holds the same wrong
            // image; only canvas/video/none failures benefit from region.
            if (regionWanted && "img".equals(method)
                    && picResult.startsWith("rejected-")) regionWanted = false;

            writeIdentity(nameOk ? candidate : null, score, method, picResult,
                animResult);

            Diagnostics.log("identity slot" + slotNumber()
                + " method=" + method
                + " nameCandidate=" + (candidate.isEmpty() ? "(none)" : candidate)
                + (nameOk ? " name=accepted"
                          : " nameReject=" + nameReject)
                + " score=" + score + " pic=" + picResult
                + (animSrc.isEmpty() ? "" : " anim=pending")
                + (regionWanted ? " region=pending" : "")
                + (diag.isEmpty() ? "" : " " + diag)
                + (rejected.isEmpty() ? "" : " rejected[" + rejected + "]"));

            if (nameOk || "saved".equals(picResult)
                    || animResult.startsWith("saved")) {
                refreshIdentityUi(nameOk ? candidate : null);
            }
            if (regionWanted) {
                final JSONObject rectCopy = rect;
                final int scoreCopy = score;
                final String nameCopy = nameOk ? candidate : null;
                handler.postDelayed(
                    () -> captureAvatarRegion(rectCopy, scoreCopy, nameCopy), 700);
            }
        } catch (Throwable e) {
            Diagnostics.log("identity save failed slot" + slotNumber() + ": " + e);
        }
    }

    /** Merge-write identity/slotN.json. A valid new name replaces the old;
     *  an invalid/absent one never erases a previously fetched good name. */
    private void writeIdentity(String validName, int score, String method,
                               String picResult) {
        writeIdentity(validName, score, method, picResult, "");
    }

    private void writeIdentity(String validName, int score, String method,
                               String picResult, String animResult) {
        synchronized (IDENTITY_LOCK) {
            try {
                SlotStore store = new SlotStore(this);
                JSONObject id = new JSONObject();
                String existing = TeamStore.readFile(store.identityFile(slotNumber()));
                if (existing != null) {
                    try { id = new JSONObject(existing); } catch (Exception ignored) { }
                }
                if (validName != null && !validName.isEmpty()) id.put("name", validName);
                id.put("ts", System.currentTimeMillis());
                id.put("score", score);
                id.put("method", method);
                id.put("picResult", picResult);
                if ("saved".equals(picResult)) {
                    id.put("picMethod", method);
                    id.put("picTs", System.currentTimeMillis());
                }
                if (animResult != null && !animResult.isEmpty()) {
                    id.put("animResult", animResult);
                    id.put("animTs", System.currentTimeMillis());
                }
                TeamStore.writeFile(store.identityFile(slotNumber()), id.toString());
            } catch (Throwable e) {
                Diagnostics.log("identity write failed slot" + slotNumber() + ": " + e);
            }
        }
    }

    private JSONObject readIdentity() {
        try {
            String text = TeamStore.readFile(
                new SlotStore(this).identityFile(slotNumber()));
            return text == null ? new JSONObject() : new JSONObject(text);
        } catch (Throwable e) {
            return new JSONObject();
        }
    }

    /** Validate + store auto pic from a data URL. Returns diagnostics result. */
    private String saveAutoAvatar(String dataUrl, int score, String method) {
        try {
            if (dataUrl == null || !dataUrl.startsWith("data:image")
                    || dataUrl.length() > 1200000) return "bad-dataurl";
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return "bad-dataurl";
            byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            return saveAutoAvatarBytes(bytes, score, method);
        } catch (Throwable e) {
            return "error-" + e.getClass().getSimpleName();
        }
    }

    private String saveAutoAvatarBytes(byte[] bytes, int score, String method) {
        try {
            if (bytes == null || bytes.length == 0) return "empty";
            if (bytes.length > 900000) return "too-big";
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth < 40 || bounds.outHeight < 40
                    || bounds.outWidth > 2048 || bounds.outHeight > 2048) {
                return "bad-dims-" + bounds.outWidth + "x" + bounds.outHeight;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null) return "decode-failed";
            String reject = SlotStore.avatarRejectReason(bmp);
            if (reject != null) return "rejected-" + reject;

            SlotStore store = new SlotStore(this);
            // Gallery pic is the user's choice and always wins.
            File custom = store.customAvatarFile(slotNumber());
            if (custom.exists() && custom.length() > 0) return "gallery-kept";

            File auto = store.autoAvatarFile(slotNumber());
            if (auto.exists() && auto.length() > 0
                    && store.avatarBitmap(slotNumber()) != null) {
                // Existing pic is valid (a stored blob/icon would have been
                // deleted by avatarBitmap above, so replacement proceeds).
                JSONObject id = readIdentity();
                String existingMethod = id.optString("picMethod", "");
                long picAge = System.currentTimeMillis() - id.optLong("picTs", 0L);
                // v8 method priority: video/canvas frame (clean portrait)
                // > identity img > region capture (portrait + dark page
                // background; rendered as black circles on home rows).
                // Phone evidence: region pic saved first, then the good
                // video frame was blocked by "kept-existing-recent" for
                // 6h. A higher-priority capture now ALWAYS replaces a
                // lower one; equal priority keeps the recent one (no
                // animation-frame churn); lower never replaces higher.
                int existingRank = picMethodRank(existingMethod);
                int newRank = picMethodRank(method);
                if (newRank < existingRank) return "kept-existing-better";
                if (newRank == existingRank && picAge >= 0
                        && picAge < 6L * 3600 * 1000) return "kept-existing-recent";
                if (newRank == 0 && score < 80) return "kept-existing";
            }
            File tmp = new File(auto.getParentFile(), auto.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
            }
            if (!tmp.renameTo(auto)) { auto.delete(); tmp.renameTo(auto); }
            return "saved";
        } catch (Throwable e) {
            return "error-" + e.getClass().getSimpleName();
        }
    }

    private static int picMethodRank(String method) {
        if ("video".equals(method) || "canvas".equals(method)) return 3;
        if ("img".equals(method)) return 2;
        if ("region".equals(method)) return 1;
        return 0;
    }

    // ---------- v11 animated avatar: chunked blob/https + frames ----------
    // Layer 1: JS fetches avatar video currentSrc inside the page (blob:
    // URLs only exist there) and streams bytes in base64 chunks.
    // Layer 2: JS captures 12 frames over ~2.4s (video/canvas drawImage).
    // Layer 3: native PixelCopy frame sequence if drawImage is tainted.
    // Static pic is never touched unless a valid animation replaces it.

    private void handleAnimChunk(String json) throws Exception {
        if (json == null || json.length() > 400000) return;
        JSONObject o = new JSONObject(json);
        if (!animToken.equals(o.optString("token", ""))
                || System.currentTimeMillis() > animArmedUntil) return;
        String kind = o.optString("kind", "");
        SlotStore store = new SlotStore(this);
        File custom = store.customAvatarFile(slotNumber());
        if (custom.exists() && custom.length() > 0) return; // gallery wins
        synchronized (ANIM_LOCK) {
            if (animSessionDone) return;
            switch (kind) {
                case "file-start": {
                    animBytes = new java.io.ByteArrayOutputStream();
                    animSrcKind = o.optString("srcKind", "blob");
                    animExpectedSeq = 0;
                    long total = o.optLong("totalBytes", 0);
                    if (total <= 0 || total > 3L * 1024 * 1024) {
                        animBytes = null;
                        finishAnim("v11-failed-too-big-" + total);
                    }
                    break;
                }
                case "file-chunk": {
                    if (animBytes == null) return;
                    int seq = o.optInt("seq", -1);
                    if (seq != animExpectedSeq) {
                        animBytes = null;
                        finishAnim("v11-failed-chunk-order");
                        return;
                    }
                    animExpectedSeq++;
                    byte[] part = Base64.decode(o.optString("data", ""), Base64.DEFAULT);
                    animBytes.write(part, 0, part.length);
                    if (animBytes.size() > 3 * 1024 * 1024) {
                        animBytes = null;
                        finishAnim("v11-failed-too-big");
                    }
                    break;
                }
                case "file-end": {
                    if (animBytes == null) return;
                    byte[] bytes = animBytes.toByteArray();
                    animBytes = null;
                    saveAnimFile(bytes, animSrcKind);
                    break;
                }
                case "frame": {
                    String dataUrl = o.optString("data", "");
                    int comma = dataUrl.indexOf(',');
                    if (comma < 0 || dataUrl.length() > 300000) return;
                    byte[] bytes = Base64.decode(
                        dataUrl.substring(comma + 1), Base64.DEFAULT);
                    Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bmp == null) return;
                    if (SlotStore.avatarRejectReason(bmp) != null) return;
                    if (animFrames.size() < 16) {
                        animFrames.add(Bitmap.createScaledBitmap(bmp, 160, 160, true));
                    }
                    break;
                }
                case "frames-end": {
                    java.util.List<Bitmap> frames =
                        new java.util.ArrayList<>(animFrames);
                    animFrames.clear();
                    saveFrameStrip(frames, "frames");
                    break;
                }
                case "anim-failed": {
                    String reason = o.optString("reason", "unknown");
                    String src = o.optString("src", "");
                    animFrames.clear();
                    if (reason.startsWith("frames") && lastAnimRect != null) {
                        // Layer 3: PixelCopy sequence on the UI thread.
                        handler.post(() -> captureFrameSequence(0,
                            new java.util.ArrayList<>()));
                    } else if (src.startsWith("https://")) {
                        new Thread(() -> {
                            String r = fetchAnimatedAvatar(src);
                            synchronized (ANIM_LOCK) {
                                if (!animSessionDone) finishAnim(r);
                            }
                        }).start();
                    } else {
                        finishAnim("v11-failed-" + reason);
                    }
                    break;
                }
                default:
                    break;
            }
        }
    }

    private void saveAnimFile(byte[] bytes, String srcKind) {
        try {
            if (bytes.length < 4096) {
                finishAnim("v11-failed-too-small-" + bytes.length);
                return;
            }
            String ext = animExtension(bytes);
            if (ext == null) {
                finishAnim("v11-failed-unknown-format");
                return;
            }
            String hash = sha256Hex(bytes);
            SlotStore store = new SlotStore(this);
            JSONObject id = readIdentity();
            if (hash.equals(id.optString("animHash", ""))
                    && store.animatedAvatarFile(slotNumber()) != null) {
                finishAnim(srcKind + "-" + ext + "-kept-same-hash");
                return;
            }
            store.deleteAnimatedAvatar(slotNumber());
            store.deleteAnimatedFrames(slotNumber());
            File out = new File(store.avatarDir(),
                "slot" + slotNumber() + "_anim." + ext);
            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
            }
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out); }
            writeAnimIdentity(srcKind + "-" + ext + "-" + bytes.length, hash);
            finishAnim(srcKind + "-" + ext + "-" + bytes.length, true);
        } catch (Throwable e) {
            finishAnim("v11-failed-save-" + e.getClass().getSimpleName());
        }
    }

    private void saveFrameStrip(java.util.List<Bitmap> frames, String label) {
        try {
            SlotStore store = new SlotStore(this);
            if (store.animatedAvatarFile(slotNumber()) != null) {
                finishAnim("kept-existing-anim-file");
                return;
            }
            if (frames.size() < 6) {
                finishAnim("v11-failed-" + label + "-only-" + frames.size());
                return;
            }
            int side = 160;
            Bitmap strip = Bitmap.createBitmap(side, side * frames.size(),
                Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(strip);
            for (int i = 0; i < frames.size(); i++) {
                Bitmap f = frames.get(i);
                if (f.getWidth() != side || f.getHeight() != side) {
                    f = Bitmap.createScaledBitmap(f, side, side, true);
                }
                canvas.drawBitmap(f, 0, i * side, null);
            }
            File out = new File(store.avatarDir(),
                "slot" + slotNumber() + "_frames.png");
            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                strip.compress(Bitmap.CompressFormat.PNG, 100, fos);
            }
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out); }
            finishAnim(label + "-" + frames.size(), true);
        } catch (Throwable e) {
            finishAnim("v11-failed-" + label + "-" + e.getClass().getSimpleName());
        }
    }

    /** Layer 3: 12 PixelCopy frames, 200ms apart, of the avatar rect. */
    private void captureFrameSequence(int index, java.util.List<Bitmap> frames) {
        if (animSessionDone) return;
        if (index >= 12 || destroyed || web == null || !web.isShown()
                || !getWindow().getDecorView().isAttachedToWindow()) {
            synchronized (ANIM_LOCK) {
                if (!animSessionDone) saveFrameStrip(frames, "frames-pixelcopy");
            }
            return;
        }
        try {
            int webW = web.getWidth(), webH = web.getHeight();
            JSONObject rect = lastAnimRect;
            if (rect == null || rect.optDouble("vw", 0) <= 0 || webW < 100) {
                synchronized (ANIM_LOCK) { finishAnim("v11-failed-pixelcopy-norect"); }
                return;
            }
            double scaleX = webW / rect.optDouble("vw");
            double scaleY = webH / rect.optDouble("vh", rect.optDouble("vw"));
            double rw = rect.optDouble("w") * scaleX;
            double rh = rect.optDouble("h") * scaleY;
            double cx = rect.optDouble("x") * scaleX + rw / 2.0;
            double cy = rect.optDouble("y") * scaleY + rh / 2.0;
            int size = (int) Math.max(64, Math.min(Math.max(rw, rh) * 1.04,
                Math.min(webW, webH)));
            int left = (int) Math.max(0, Math.min(webW - size, cx - size / 2.0));
            int top = (int) Math.max(0, Math.min(webH - size, cy - size / 2.0));
            int[] loc = new int[2];
            web.getLocationInWindow(loc);
            android.graphics.Rect src = new android.graphics.Rect(
                loc[0] + left, loc[1] + top, loc[0] + left + size, loc[1] + top + size);
            Bitmap dest = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(getWindow(), src, dest, result -> {
                if (result == android.view.PixelCopy.SUCCESS) {
                    try {
                        int inset = Math.max(1, size / 10);
                        Bitmap cropped = Bitmap.createBitmap(dest, inset, inset,
                            size - inset * 2, size - inset * 2);
                        if (SlotStore.avatarRejectReason(cropped) == null) {
                            frames.add(Bitmap.createScaledBitmap(
                                cropped, 160, 160, true));
                        }
                    } catch (Throwable ignored) { }
                }
                handler.postDelayed(
                    () -> captureFrameSequence(index + 1, frames), 200);
            }, handler);
        } catch (Throwable e) {
            synchronized (ANIM_LOCK) {
                if (!animSessionDone) saveFrameStrip(frames, "frames-pixelcopy");
            }
        }
    }

    private void finishAnim(String result) { finishAnim(result, false); }

    private void finishAnim(String result, boolean saved) {
        animSessionDone = true;
        writeAnimIdentity(result, null);
        Diagnostics.log("identity-anim slot" + slotNumber() + " anim=" + result);
        if (saved) refreshIdentityUi(null);
    }

    private void writeAnimIdentity(String result, String hash) {
        synchronized (IDENTITY_LOCK) {
            try {
                SlotStore store = new SlotStore(this);
                JSONObject id = readIdentity();
                id.put("animResult", result);
                id.put("animTs", System.currentTimeMillis());
                if (hash != null) id.put("animHash", hash);
                TeamStore.writeFile(store.identityFile(slotNumber()), id.toString());
            } catch (Throwable e) {
                Diagnostics.log("identity-anim write failed slot"
                    + slotNumber() + ": " + e);
            }
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** Download the avatar animation (mp4/webm/gif/webp) from the video
     *  element source JS found. Validates magic bytes + size; stores as
     *  avatars/slotN_anim.<ext>. Returns a diagnostics result string.
     *  blob:/data: sources cannot be fetched outside the page. */
    private String fetchAnimatedAvatar(String src) {
        try {
            SlotStore store = new SlotStore(this);
            File custom = store.customAvatarFile(slotNumber());
            if (custom.exists() && custom.length() > 0) return "gallery-kept";
            if (src.startsWith("blob:")) return "blob-src";
            if (src.startsWith("data:")) return "data-src";
            if (!src.startsWith("https://")) return "not-https";
            File existing = store.animatedAvatarFile(slotNumber());
            JSONObject id = readIdentity();
            long animAge = System.currentTimeMillis() - id.optLong("animTs", 0L);
            if (existing != null && animAge >= 0 && animAge < 6L * 3600 * 1000) {
                return "kept-existing-recent";
            }
            java.net.HttpURLConnection conn =
                (java.net.HttpURLConnection) new java.net.URL(src).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) znode");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) return "v11-failed-http-" + code;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream in = conn.getInputStream()) {
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    bos.write(chunk, 0, n);
                    if (bos.size() > 8 * 1024 * 1024) return "too-big";
                }
            } finally {
                conn.disconnect();
            }
            byte[] bytes = bos.toByteArray();
            if (bytes.length < 4096) return "too-small-" + bytes.length;
            String ext = animExtension(bytes);
            if (ext == null) return "unknown-format";
            store.deleteAnimatedAvatar(slotNumber());
            File out = new File(store.avatarDir(),
                "slot" + slotNumber() + "_anim." + ext);
            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(bytes);
            }
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out); }
            return "https-" + ext + "-" + bytes.length;
        } catch (Throwable e) {
            return "v11-failed-download-" + e.getClass().getSimpleName();
        }
    }

    private static String animExtension(byte[] b) {
        if (b.length >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y'
                && b[7] == 'p') return "mp4";
        if (b.length >= 4 && (b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45
                && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) return "webm";
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "gif";
        if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F'
                && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B'
                && b[11] == 'P') return "webp";
        return null;
    }

    /** Native fallback: PixelCopy the identity avatar rect from the window
     *  (captures composited canvas/video), square-crop, validate, store.
     *  Rect is in CSS pixels with viewport size; null = estimate top-center. */
    private void captureAvatarRegion(JSONObject rect, int score, String validName) {
        try {
            // v8: PixelCopy on a window without a backing surface threw
            // repeatedly in the phone log. Back off after 3 failures and
            // never attempt on a detached/hidden window.
            if (regionFailures >= 3) return;
            if (destroyed || web == null
                    || !getWindow().getDecorView().isAttachedToWindow()
                    || !web.isShown()) {
                regionFailures++;
                return;
            }
            String url = web.getUrl();
            if (url == null || !isMuseUrl(url)) {
                Diagnostics.log("identity-region slot" + slotNumber() + " skipped: not muse.ai");
                return;
            }
            int webW = web.getWidth(), webH = web.getHeight();
            if (webW < 100 || webH < 100) return;

            double cx, cy, side;
            if (rect != null && rect.optDouble("vw", 0) > 0) {
                double scaleX = webW / rect.optDouble("vw");
                double scaleY = webH / rect.optDouble("vh", rect.optDouble("vw"));
                double rx = rect.optDouble("x") * scaleX;
                double ry = rect.optDouble("y") * scaleY;
                double rw = rect.optDouble("w") * scaleX;
                double rh = rect.optDouble("h") * scaleY;
                cx = rx + rw / 2.0;
                cy = ry + rh / 2.0;
                side = Math.max(rw, rh) * 1.04;
            } else {
                // Estimated identity block: top-center of the chat page.
                cx = webW / 2.0;
                cy = webH * 0.10;
                side = Math.min(webW * 0.24, webH * 0.16);
            }
            side = Math.max(64, Math.min(side, Math.min(webW, webH)));
            int left = (int) Math.max(0, Math.min(webW - side, cx - side / 2.0));
            int top = (int) Math.max(0, Math.min(webH - side, cy - side / 2.0));
            int size = (int) side;

            int[] loc = new int[2];
            web.getLocationInWindow(loc);
            android.graphics.Rect src = new android.graphics.Rect(
                loc[0] + left, loc[1] + top, loc[0] + left + size, loc[1] + top + size);
            Bitmap dest = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            android.view.PixelCopy.request(getWindow(), src, dest, result -> {
                String picResult;
                if (result == android.view.PixelCopy.SUCCESS) {
                    try {
                        // Tighten: keep inner 80% so dark page background
                        // corners don't dominate the stored portrait.
                        int inset = Math.max(1, size / 10);
                        Bitmap cropped = Bitmap.createBitmap(dest, inset, inset,
                            size - inset * 2, size - inset * 2);
                        java.io.ByteArrayOutputStream baos =
                            new java.io.ByteArrayOutputStream();
                        cropped.compress(Bitmap.CompressFormat.PNG, 100, baos);
                        picResult = saveAutoAvatarBytes(baos.toByteArray(), score, "region");
                        if ("saved".equals(picResult)) regionFailures = 0;
                    } catch (Throwable e) {
                        regionFailures++;
                        picResult = "error-" + e.getClass().getSimpleName();
                    }
                } else {
                    regionFailures++;
                    picResult = "pixelcopy-failed-" + result;
                }
                Diagnostics.log("identity-region slot" + slotNumber()
                    + " rect=" + left + "," + top + " " + size + "x" + size
                    + " pic=" + picResult);
                writeIdentity(validName, score, "region", picResult);
                if ("saved".equals(picResult)) refreshIdentityUi(validName);
            }, handler);
        } catch (Throwable e) {
            // Quiet + counted (dedupe in Diagnostics also applies); the
            // backing-surface error must never spam or crash.
            regionFailures++;
            Diagnostics.log("identity-region slot" + slotNumber() + " failed: " + e);
        }
    }

    // Identity-block scraper v6: canvas/video/img candidates near top-center,
    // name label adjacent (status words blacklisted), capture attempted in
    // JS; tainted/failed capture asks native for a region capture instead.
    private static final String IDENTITY_JS =
        "(function(){try{"
        + "var TOKEN='__ZNODE_TOKEN__';"
        + "var W=window.innerWidth,H=window.innerHeight;"
        + "function sendAnim(o){o.token=TOKEN;try{ZnodeBridge.onAnimChunk(JSON.stringify(o));}catch(e){}}"
        + "function captureFrames(el){var n=0;function step(){"
        + "try{var sw=el.videoWidth||el.width||0,sh=el.videoHeight||el.height||0;"
        + "if(sw<32||sh<32)throw new Error('no-size');"
        + "var side=Math.min(sw,sh),sx=(sw-side)/2,sy=(sh-side)/2;"
        + "var tc=document.createElement('canvas');tc.width=160;tc.height=160;"
        + "tc.getContext('2d').drawImage(el,sx,sy,side,side,0,0,160,160);"
        + "sendAnim({kind:'frame',index:n,count:12,data:tc.toDataURL('image/jpeg',0.85)});}"
        + "catch(e){sendAnim({kind:'anim-failed',reason:'frames-tainted'});return;}"
        + "n++;if(n<12)setTimeout(step,200);else sendAnim({kind:'frames-end'});}"
        + "step();}"
        + "function captureAnim(el,src){"
        + "if(!src){captureFrames(el);return;}"
        + "var srcKind=src.indexOf('blob:')===0?'blob':'https';"
        + "fetch(src,{credentials:'include'}).then(function(r){"
        + "if(!r.ok)throw new Error('http'+r.status);return r.arrayBuffer();})"
        + ".then(function(buf){"
        + "if(!buf||buf.byteLength<4096||buf.byteLength>3145728)"
        + "throw new Error('size'+(buf?buf.byteLength:0));"
        + "var bytes=new Uint8Array(buf);"
        + "sendAnim({kind:'file-start',srcKind:srcKind,totalBytes:bytes.length});"
        + "var seq=0;for(var off=0;off<bytes.length;off+=49152){"
        + "var part=bytes.subarray(off,Math.min(off+49152,bytes.length));"
        + "var bin='';for(var i=0;i<part.length;i+=8192){"
        + "bin+=String.fromCharCode.apply(null,part.subarray(i,Math.min(i+8192,part.length)));}"
        + "sendAnim({kind:'file-chunk',seq:seq++,data:btoa(bin)});}"
        + "sendAnim({kind:'file-end',chunks:seq});})"
        + ".catch(function(e){"
        + "if(el&&(el.tagName==='VIDEO'||el.tagName==='CANVAS'))captureFrames(el);"
        + "else sendAnim({kind:'anim-failed',reason:'fetch-'+String(e&&e.message||e),src:src});});}"

        + "var rejected={};function rej(r){rejected[r]=(rejected[r]||0)+1;}"
        + "var BADNAME={'idle':1,'working':1,'thinking':1,'warming up':1,'online':1,'offline':1,'muse':1,'message':1,'send':1,'stop':1,'home':1,'goals':1,'feed':1,'settings':1,'log in':1,'sign in':1,'login':1,'sign up':1,'signup':1,'loading':1,'typing':1,'active':1,'away':1,'busy':1,'available':1,'ready':1,'connected':1,'disconnected':1,'new chat':1,'chats':1,'spaces':1,'library':1,'tasks':1,'ideas':1,'search':1,'profile':1,'account':1,'menu':1,'close':1,'back':1,'cancel':1,'save':1,'edit':1,'share':1,'copy':1,'retry':1,'error':1,'unknown':1,'agent':1,'assistant':1,'you':1,'me':1,'user':1,'owner':1,'active recently':1};"
        + "function nameReject(t){var low=t.toLowerCase();"
        + "if(BADNAME[low])return 'blacklist:'+low;"
        + "if(low.indexOf('warming up')>=0||low.indexOf('is working')>=0||low.indexOf('is thinking')>=0||low.indexOf('is typing')>=0||low.indexOf('please wait')>=0)return 'status-phrase';"
        + "if(t.length>30)return 'too-long';"
        + "if(/[.!?;:,]/.test(t))return 'punctuation';"
        + "if(/^tip \\d/.test(low))return 'status-phrase';"
        + "if(/^\\d+$/.test(t))return 'digits-only';"
        + "if(t.split(/\\s+/).length>4)return 'too-many-words';"
        + "return '';}"
        + "function hintOf(el){return ((el.alt||'')+' '+(el.id||'')+' '"
        + "+(el.getAttribute&&el.getAttribute('aria-label')||'')"
        + "+' '+(el.className&&el.className.baseVal!==undefined?el.className.baseVal:el.className||'')"
        + "+' '+(el.src||'')).toLowerCase();}"
        + "function badHint(h){return /html|document|\\.pdf|file|artifact|attachment|download|gift|menu|icon[-_]|favicon|logo|banner|thumbnail|preview|goals|feed|composer|editor|chart|graph/.test(h);}"
        + "function inMessage(el){var n=el;for(var i=0;i<7&&n;i++){"
        + "var c=((n.className&&n.className.baseVal!==undefined?n.className.baseVal:n.className||'')+' '+(n.getAttribute?n.getAttribute('data-testid')||'':'')).toLowerCase();"
        + "if(/message|bubble|artifact|attachment|card|markdown|prose/.test(c))return true;"
        + "n=n.parentElement;}return false;}"
        + "function nameNear(r){var best='',bestScore=-1e9,rejName='',rejReason='',rejD=1e9;"
        + "var els=document.querySelectorAll('div,span,p,h1,h2,h3');"
        + "for(var i=0;i<els.length;i++){var e=els[i];"
        + "if(e.children.length>0)continue;"
        + "var t=(e.innerText||e.textContent||'').trim();"
        + "if(t.length<1||t.length>40)continue;"
        + "var er=e.getBoundingClientRect();"
        + "if(er.width<8||er.height<8||er.height>48)continue;"
        + "var cx=er.left+er.width/2, acx=r.left+r.width/2;"
        + "var dy=er.top-r.bottom;"
        + "if(dy<-28||dy>84)continue;"
        + "if(Math.abs(cx-acx)>Math.max(100,r.width*1.2))continue;"
        + "var d=Math.abs(dy)+Math.abs(cx-acx);"
        + "var reason=nameReject(t);"
        + "if(reason){if(d<rejD){rejD=d;rejName=t;rejReason=reason;}continue;}"
        + "var fs=14;try{fs=parseFloat(getComputedStyle(e).fontSize)||14;}catch(x){}"
        + "var sc=60-d/3+(t.split(/\\s+/).length===1?10:0)+(fs>=12&&fs<=24?8:0);"
        + "if(sc>bestScore){bestScore=sc;best=t;}}"
        + "return {name:best,rejectedName:rejName,reason:rejReason};}"
        + "var counts={canvas:0,video:0,img:0};"
        + "var best=null,bestType='',bestScore=-1,bestRect=null,bestNameInfo=null;"
        + "function consider(el,type){counts[type]++;"
        + "var r=el.getBoundingClientRect();"
        + "if(r.width<32||r.height<32){rej(type+'-tiny');return;}"
        + "if(r.width>190||r.height>190){rej(type+'-large');return;}"
        + "if(Math.abs(r.width-r.height)>r.width*0.35){rej(type+'-not-square');return;}"
        + "var cx=r.left+r.width/2;"
        + "if(cx<W*0.3||cx>W*0.7){rej(type+'-not-center');return;}"
        + "if(r.top>230||r.bottom<0){rej(type+'-not-top');return;}"
        + "var h=hintOf(el);"
        + "if(badHint(h)){rej(type+'-bad-hint');return;}"
        + "if(inMessage(el)){rej(type+'-in-message');return;}"
        + "if(type==='img'&&el.naturalWidth&&el.naturalWidth<48){rej('img-small-natural');return;}"
        + "var score=(type==='canvas'?45:(type==='video'?40:0));"
        + "score+=Math.max(0,30-Math.abs(cx-W/2)/8);"
        + "score+=Math.max(0,20-r.top/11);"
        + "if(/avatar|profile|agent/.test(h))score+=25;"
        + "if(r.width>=40&&r.width<=120)score+=15;"
        + "var ni=nameNear(r);"
        + "if(ni.name)score+=30;"
        + "if(score>bestScore){bestScore=score;best=el;bestType=type;bestRect=r;bestNameInfo=ni;}}"
        + "var list=document.querySelectorAll('canvas');for(var i=0;i<list.length;i++)consider(list[i],'canvas');"
        + "list=document.querySelectorAll('video');for(var i=0;i<list.length;i++)consider(list[i],'video');"
        + "list=document.querySelectorAll('img');for(var i=0;i<list.length;i++)consider(list[i],'img');"
        + "var rejStr=Object.keys(rejected).map(function(k){return k+':'+rejected[k];}).join(',');"
        + "var diag='candidates canvas:'+counts.canvas+' video:'+counts.video+' img:'+counts.img;"
        + "function send(p){p.token=TOKEN;p.rejected=rejStr;p.diag=diag;"
        + "ZnodeBridge.onIdentity(JSON.stringify(p));}"
        + "if(!best||bestScore<45){"
        + "var est={left:W/2-40,top:36,width:80,height:80,bottom:116};"
        + "var ni2=nameNear(est);"
        + "send({nameCandidate:ni2.name||ni2.rejectedName,nameReject:ni2.name?'':ni2.reason,"
        + "method:'none',score:Math.round(Math.max(bestScore,0)),needRegion:!!ni2.name,"
        + "rect:{x:est.left,y:est.top,w:80,h:80,vw:W,vh:H}});return 'none';}"
        + "diag+=' best:'+bestType+' '+Math.round(bestRect.width)+'x'+Math.round(bestRect.height)"
        + "+'@'+Math.round(bestRect.left)+','+Math.round(bestRect.top);"
        + "var payload={nameCandidate:bestNameInfo.name||bestNameInfo.rejectedName,"
        + "nameReject:bestNameInfo.name?'':bestNameInfo.reason,"
        + "method:bestType,score:Math.round(bestScore),"
        + "rect:{x:bestRect.left,y:bestRect.top,w:bestRect.width,h:bestRect.height,vw:W,vh:H}};"
        + "if(bestType==='canvas'){"
        + "try{var du=best.toDataURL('image/png');"
        + "if(du&&du.length>2000){payload.dataUrl=du;send(payload);captureAnim(best,'');}"
        + "else{payload.method='canvas-blank';payload.needRegion=true;send(payload);}}"
        + "catch(e){payload.method='canvas-tainted';payload.needRegion=true;send(payload);}"
        + "return 'canvas';}"
        + "if(bestType==='video'){"
        + "try{payload.animSrc=best.currentSrc||best.src||'';"
        + "if(!payload.animSrc){var se=best.querySelector('source');"
        + "if(se)payload.animSrc=se.src||'';}"
        + "payload.poster=best.poster||'';}catch(x){}"
        + "try{var tc=document.createElement('canvas');"
        + "tc.width=best.videoWidth||Math.round(bestRect.width*2);"
        + "tc.height=best.videoHeight||Math.round(bestRect.height*2);"
        + "tc.getContext('2d').drawImage(best,0,0,tc.width,tc.height);"
        + "payload.dataUrl=tc.toDataURL('image/png');send(payload);"
        + "captureAnim(best,payload.animSrc||'');}"
        + "catch(e){payload.method='video-tainted';payload.needRegion=true;send(payload);"
        + "captureAnim(best,payload.animSrc||'');}"
        + "return 'video';}"
        + "if(/\\.(gif|webp|mp4|webm)(\\?|$)/i.test(best.src||''))"
        + "{payload.animSrc=best.src;captureAnim(best,best.src);}"
        + "fetch(best.src).then(function(resp){return resp.blob();})"
        + ".then(function(blob){"
        + "if(!blob||blob.size>700000||(blob.type&&blob.type.indexOf('image')!==0)){"
        + "payload.method='img-fetch-failed';payload.needRegion=true;send(payload);return;}"
        + "var fr=new FileReader();"
        + "fr.onload=function(){payload.dataUrl=String(fr.result);send(payload);};"
        + "fr.onerror=function(){payload.method='img-fetch-failed';payload.needRegion=true;send(payload);};"
        + "fr.readAsDataURL(blob);})"
        + ".catch(function(){payload.method='img-fetch-failed';payload.needRegion=true;send(payload);});"
        + "return 'img';}catch(e){try{ZnodeBridge.onIdentity(JSON.stringify({nameCandidate:'',nameReject:'',method:'js-error',score:0,rejected:'js-error'}));}catch(x){}return 'err';}})()";


    // ---------- Team Room: deliver message + collect reply ----------
    // File IPC with main process: team/reqN.txt in, team/resN.json out,
    // team/cancelN aborts. Always returns to Team screen; never blocks UI.

    private File teamDir() {
        File d = new File(getFilesDir(), "team");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private void startTeamFlow() {
        if (teamActive) return;
        // v30 automation conflicts: a manual probe owns the page;
        // fail this turn honestly instead of hijacking it. A
        // usage-nav in flight is cancelled silently (its return
        // navigation would otherwise yank the page mid-round).
        if (probeActive) {
            // Write the failure result directly: finishTeam()
            // would finish() this activity and kill the probe.
            try {
                String jobId = "";
                String metaText = TeamStore.readFile(new File(teamDir(),
                    "reqmeta" + slotNumber() + ".json"));
                if (metaText != null) {
                    jobId = new JSONObject(metaText)
                        .optString("jobId", "");
                }
                JSONObject res = new JSONObject();
                res.put("slot", slotNumber());
                res.put("status", "failed");
                res.put("reply", "");
                res.put("reason", "slot was busy with a probe — "
                    + "resend the team message.");
                res.put("ts", System.currentTimeMillis());
                res.put("jobId", jobId);
                TeamStore.writeFile(new File(teamDir(),
                    "res" + slotNumber() + ".json"), res.toString());
                new File(teamDir(), "req" + slotNumber() + ".txt").delete();
                new File(teamDir(),
                    "reqmeta" + slotNumber() + ".json").delete();
            } catch (Throwable ignored) { }
            Diagnostics.log("team slot" + slotNumber()
                + " skipped: probe in progress");
            return;
        }
        if (usageNavActive) {
            usageNavActive = false;
            usageForceToast = false;
            usageNavReturnUrl = "";
            Diagnostics.log("usage-nav slot" + slotNumber()
                + " cancelled by team job");
        }
        teamRunFinished = false;
        String msg = TeamStore.readFile(new File(teamDir(), "req" + slotNumber() + ".txt"));
        if (msg == null || msg.trim().isEmpty()) {
            finishTeam("failed", "", "No team message found for this slot.");
            return;
        }
        // v21: dedicated linked session only — never the open 1-1 chat.
        teamTargetUrl = "";
        teamTargetName = "";
        teamTargetId = "";
        teamAutoSetup = false;
        teamRepairTried = false;
        try {
            String metaText = TeamStore.readFile(
                new File(teamDir(), "reqmeta" + slotNumber() + ".json"));
            if (metaText != null) {
                JSONObject meta = new JSONObject(metaText);
                teamTargetUrl = meta.optString("url", "");
                teamTargetName = meta.optString("teamName", "");
                teamTargetId = meta.optString("teamId", "");
                teamAutoSetup = meta.optBoolean("autoSetup", false);
                teamJobId = meta.optString("jobId", "");
            }
        } catch (Throwable ignored) { }
        // v37 validate before load: main/non-thread stored link
        // is invalid -> clear it and repair via auto-setup fresh
        // side chat (real thread id saved by setup), never load,
        // send into, or extract from main.
        ReplyExtractor.LinkDecision linkDecision =
            ReplyExtractor.linkDecision(teamTargetUrl,
                !teamTargetId.isEmpty() && !teamTargetName.isEmpty());
        if (linkDecision
                == ReplyExtractor.LinkDecision.REPAIR_AUTO_SETUP) {
            Diagnostics.log("team slot" + slotNumber()
                + " code=link-repair-invalid");
            TeamLinkStore.remove(this, teamTargetId, slotNumber());
            teamTargetUrl = "";
            teamAutoSetup = true;
            teamRepairTried = true;
        }
        if (!TeamLinkStore.isSessionUrl(teamTargetUrl)) {
            // v25 lazy auto-setup: create the dedicated session with
            // the probe-proven flow, then deliver charter+message.
            if ((teamAutoSetup || linkDecision
                    != ReplyExtractor.LinkDecision.BLOCKED)
                    && !teamTargetId.isEmpty()
                    && !teamTargetName.isEmpty()) {
                teamMessage = msg;
                teamActive = true;
                teamPhase = 0;
                teamBaseline = "";
                teamLastSuffix = "";
                teamLastText = "";
                resetTeamCompletion();
                teamPhaseStartedAt = System.currentTimeMillis();
                suppressRestoreSaveUntil =
                    System.currentTimeMillis() + 240000;
                teamProgress("setting-up");
                startTeamAutoSetup();
                return;
            }
            Diagnostics.log("team slot" + slotNumber()
                + " blocked: session not linked (no target in request)");
            finishTeam("failed", "", "blocked: session not linked — "
                + "open this slot, go to the team session, then "
                + "⋮ Link this session to a team…");
            return;
        }
        teamMessage = msg;
        teamActive = true;
        teamPhase = 0;
        teamBaseline = "";
        teamLastSuffix = "";
        teamLastText = "";
        resetTeamCompletion();
        teamPhaseStartedAt = System.currentTimeMillis();
        teamProgress("opening");
        TopToast.show(this, "Team message for " + myName() + "…", false);
        String current = web == null ? "" : web.getUrl();
        if (web != null && !TeamLinkStore.normalize(current)
                .equals(TeamLinkStore.normalize(teamTargetUrl))) {
            Diagnostics.log("team slot" + slotNumber()
                + " opening linked session team=" + teamTargetName
                + " path=" + pathShape(teamTargetUrl));
            suppressRestoreSaveUntil = System.currentTimeMillis() + 120000;
            web.loadUrl(teamTargetUrl);
            scheduleTeamPoll(3500);
        } else {
            scheduleTeamPoll(1200);
        }
    }

    /** Charter/envelope marker proving this concrete session is
     *  the one our /thread/new link matured into. */
    private boolean hasTeamMarker(String text) {
        if (text == null) return false;
        if (text.contains("[Team \"" + teamTargetName + "\" via znode]"))
            return true;
        if (text.contains("[znode probe]")) return true;
        String m = teamMessage == null ? "" : teamMessage.trim();
        return m.length() >= 24
            && text.contains(m.substring(0, Math.min(80, m.length())));
    }

    private void matureTeamLinkTo(String newUrl) {
        String old = teamTargetUrl;
        if (TeamLinkStore.mature(this, teamTargetId, slotNumber(),
                teamTargetName, newUrl)) {
            Diagnostics.log("team-link matured team=" + teamTargetName
                + " slot" + slotNumber() + " " + pathShape(old)
                + " -> " + pathShape(newUrl));
        }
        teamTargetUrl = newUrl;
    }

    /** After a send from /thread/new the URL becomes /thread/{id};
     *  capture it so the next team message reopens the real session
     *  instead of a blank new one. Marker-gated: never adopt a
     *  concrete URL that does not carry our envelope. */
    private void maybeMatureTeamLink(String text) {
        try {
            if (web == null || teamTargetId.isEmpty()) return;
            if (!TeamLinkStore.isNewSessionUrl(teamTargetUrl)) return;
            String current = web.getUrl();
            if (TeamLinkStore.isConcreteSessionUrl(current)
                    && hasTeamMarker(text)) {
                matureTeamLinkTo(current);
            }
        } catch (Throwable ignored) { }
    }

    /** v25 lazy auto-setup: reuse the probe create machinery
     *  (discover -> chats-open -> New side chat -> rename attempt)
     *  to create this agent's dedicated team session, save the
     *  link, then deliver the pending charter+message into it.
     *  Honest checklist overlay; failure = honest team failure,
     *  never a send into the open 1-1 chat. */
    private void startTeamAutoSetup() {
        setupForTeam = true;
        probeName = teamTargetName.length() > 40
            ? teamTargetName.substring(0, 40) : teamTargetName;
        probeRunId = System.currentTimeMillis();
        probeState = ProbeStore.newState(slotNumber(), probeName,
            probeRunId);
        probeActive = true;
        probeVerified = false;
        probeRenameOk = false;
        probeSavedUrl = "";
        probeSecondUrl = "";
        probeCollisionNote = "";
        probeDiscoverWaits = 0;
        probeOriginalUrl = "";
        probeExploreStage = 0;
        probeExplorePhase = 0;
        probeTriedMenus.clear();
        probeCreateTarget = 1;
        Diagnostics.log("team auto-setup start slot" + slotNumber()
            + " team=" + teamTargetName);
        TopToast.show(this, "Setting up " + myName() + "'s \""
            + teamTargetName + "\" session…", false);
        showProbeOverlay();
        handler.postDelayed(this::probeDiscover, 1800);
    }

    private void finishTeamSetupFailed(String reason) {
        setupForTeam = false;
        probeActive = false;
        Diagnostics.log("team auto-setup failed slot" + slotNumber()
            + " team=" + teamTargetName + ": " + reason);
        updateProbeUi();
        finishTeam("failed", "", "auto-setup failed: " + reason
            + " — open this slot and link a session manually "
            + "(⋮ Link this session to a team…), then resend.");
    }

    /** Created + rename attempted: save link, close any drawer,
     *  then normal verified team delivery into the fresh session. */
    private void setupProceedToSend() {
        if (!setupForTeam || destroyed) return;
        if (!TeamLinkStore.isSessionUrl(probeSavedUrl)) {
            // Created page is not a /thread/* session (main?):
            // do not save it as the team link, do not send.
            Diagnostics.log("team auto-setup slot" + slotNumber()
                + " code=setup-not-thread");
            finishTeamSetupFailed(
                "created page was not a team session");
            return;
        }
        setupForTeam = false;
        probeActive = false;
        probeVerified = true;
        probeSkipFrom(new String[]{"verify", "charter", "collision"},
            "team charter+message is the first send");
        try {
            JSONObject link = new JSONObject();
            link.put("teamId", teamTargetId);
            link.put("slot", slotNumber());
            link.put("url", probeSavedUrl);
            link.put("name", teamTargetName);
            link.put("source", "auto");
            link.put("ts", System.currentTimeMillis());
            link.put("charterSent", false);
            TeamLinkStore.put(this, link);
            JSONObject plink = new JSONObject();
            plink.put("slot", slotNumber());
            plink.put("name", probeName);
            plink.put("url", probeSavedUrl);
            plink.put("renameOk", probeRenameOk);
            plink.put("runId", probeRunId);
            plink.put("ts", System.currentTimeMillis());
            ProbeStore.writeJson(ProbeStore.linkFile(this, slotNumber()),
                plink);
        } catch (Throwable ignored) { }
        Diagnostics.log("team-link auto team=" + teamTargetName
            + " slot" + slotNumber() + " path="
            + pathShape(probeSavedUrl) + " renameOk=" + probeRenameOk);
        teamTargetUrl = probeSavedUrl;
        updateProbeUi();
        if (probeOverlay != null) probeOverlay.setVisibility(View.GONE);
        evalJson(probeCloseDrawerJs(), closed -> {
            if (destroyed || !teamActive) return;
            teamPhase = 0;
            teamPhaseStartedAt = System.currentTimeMillis();
            String current = web == null ? "" : web.getUrl();
            if (web != null && !TeamLinkStore.normalize(current)
                    .equals(TeamLinkStore.normalize(teamTargetUrl))
                    && !TeamLinkStore.isConcreteSessionUrl(current)) {
                suppressRestoreSaveUntil =
                    System.currentTimeMillis() + 120000;
                web.loadUrl(teamTargetUrl);
                scheduleTeamPoll(3500);
            } else {
                if (TeamLinkStore.isConcreteSessionUrl(current)) {
                    // Creation already landed on the concrete id.
                    matureTeamLinkTo(current);
                }
                scheduleTeamPoll(1200);
            }
        });
    }

    /** v21 manual fallback: link the session currently open in this
     *  slot as this agent's dedicated session for a team. */
    private void showLinkSessionDialog() {
        if (probeActive || teamActive) {
            TopToast.show(this, "Wait for the current job to finish first", true);
            return;
        }
        final String url = web == null ? "" : web.getUrl();
        if (!TeamLinkStore.isSessionUrl(url)) {
            Ui.builder(this)
                .setTitle("Link this session to a team")
                .setMessage("This page is not a session yet ("
                    + pathShape(url) + "). First create or open the "
                    + "side chat for the team — e.g. named znodeTest — "
                    + "then use ⋮ Link this session to a team… again.")
                .setPositiveButton("OK", null).show();
            return;
        }
        final TeamStore teams = new TeamStore(this);
        org.json.JSONArray arr = teams.teams();
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject t = arr.optJSONObject(i);
            if (t == null) continue;
            String id = t.optString("id");
            String name = t.optString("name", "Team");
            JSONObject existing = TeamLinkStore.get(this, id,
                slotNumber(), name);
            labels.add(name + (existing != null
                ? (TeamLinkStore.normalize(existing.optString("url"))
                    .equals(TeamLinkStore.normalize(url))
                    ? "  ✓ linked here" : "  (linked elsewhere)")
                : ""));
            ids.add(id);
        }
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            final String id = ids.get(i);
            items.add(new Ui.MenuItem(R.drawable.ic_users, labels.get(i),
                "Team messages go into this session only",
                () -> linkSessionToTeam(id, teams.teamName(id), url)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_plus, "New team\u2026",
            "Make a team and link this session to it",
            () -> promptNewTeamForLink(url)));
        Ui.menuSheet(this, "Link this session to a team",
            myName() + " \u2022 " + pathShape(url), items);
    }

    private void promptNewTeamForLink(final String url) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("Team name, e.g. znodeTest");
        input.setSingleLine(true);
        Ui.styleInput(input);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        col.addView(input);
        Ui.builder(this)
            .setTitle("New team")
            .setView(col)
            .setPositiveButton("Make + link", (d, w) -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) {
                    TopToast.show(this, "Give the team a name first", false);
                    return;
                }
                TeamStore teams = new TeamStore(this);
                // Reuse a same-name team if one already exists.
                String id = null;
                org.json.JSONArray arr = teams.teams();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null && name.equalsIgnoreCase(
                            t.optString("name", "").trim())) {
                        id = t.optString("id");
                        break;
                    }
                }
                if (id == null) {
                    java.util.List<Integer> members =
                        new java.util.ArrayList<>();
                    members.add(slotNumber());
                    id = teams.createTeam(name, members);
                } else if (!teams.membersOf(id).contains(slotNumber())) {
                    java.util.List<Integer> members =
                        new java.util.ArrayList<>(teams.membersOf(id));
                    members.add(slotNumber());
                    teams.setTeamMembers(id, members);
                }
                if (id == null) {
                    TopToast.show(this, "Could not make team", false);
                    return;
                }
                linkSessionToTeam(id, name, url);
            })
            .setNegativeButton("Cancel", null).show();
    }

    private void linkSessionToTeam(String teamId, String teamName,
                                   String url) {
        try {
            JSONObject existing = TeamLinkStore.get(this, teamId,
                slotNumber(), teamName);
            boolean same = existing != null
                && TeamLinkStore.normalize(existing.optString("url"))
                    .equals(TeamLinkStore.normalize(url));
            JSONObject link = new JSONObject();
            link.put("teamId", teamId);
            link.put("slot", slotNumber());
            link.put("url", url);
            link.put("name", teamName);
            link.put("source", "manual");
            link.put("ts", System.currentTimeMillis());
            link.put("charterSent", same
                && existing.optBoolean("charterSent", false));
            TeamLinkStore.put(this, link);
            Diagnostics.log("team-link manual team=" + teamName
                + " slot" + slotNumber() + " path=" + pathShape(url));
            TopToast.show(this, "Linked: " + myName() + "'s session "
                + "is now the \"" + teamName + "\" team session", true);
        } catch (Throwable t) {
            TopToast.show(this, "Link failed: " + t, true);
        }
    }

    private void openLinkedUrl(Intent intent) {
        String url = intent == null ? null
            : intent.getStringExtra("openUrl");
        if (web != null && TeamLinkStore.isSessionUrl(url)) {
            Diagnostics.log("team-link open slot" + slotNumber()
                + " path=" + pathShape(url));
            web.loadUrl(url);
        }
    }

    /** v27 audit: exact host check (contains("muse.ai") matched
     *  hostile URLs with that substring in path/query). */
    static boolean isMuseUrl(String url) {
        if (url == null) return false;
        try {
            java.net.URI u = new java.net.URI(url);
            String host = u.getHost();
            return "https".equalsIgnoreCase(u.getScheme())
                && host != null
                && (host.equals("muse.ai")
                    || host.endsWith(".muse.ai"));
        } catch (Throwable e) { return false; }
    }

    // v33: report plain phase to team room via progress file.
    private void teamProgress(String phase) {
        try { TeamStore.writeFile(new File(teamDir(),
            "progress" + slotNumber() + ".txt"), phase); }
        catch (Throwable ignored) { }
    }

    private boolean teamCancelled() {
        return new File(teamDir(), "cancel" + slotNumber()).exists();
    }

    /** Cancel reason naming the owner only if they set a name
     *  in About (v28); neutral otherwise. */
    private String cancelledByOwner() {
        try {
            String owner = new SlotStore(this).ownerName();
            return owner.isEmpty() ? "Cancelled."
                : "Cancelled by " + owner + ".";
        } catch (Throwable e) {
            return "Cancelled.";
        }
    }

    private boolean teamPollQueued = false;
    private boolean teamRunFinished = false;

    /** v27 audit: single poll chain (watchdog + send callback used
     *  to spawn parallel chains, inflating stable-poll counts). */
    private void scheduleTeamPoll(long delayMs) {
        if (teamPollQueued || destroyed) return;
        teamPollQueued = true;
        handler.postDelayed(() -> {
            teamPollQueued = false;
            teamPoll();
        }, delayMs);
    }

    private void resetTeamCompletion() {
        teamCompletion.reset();
        teamQuietBaseline.reset();
        teamQuietPolls = 0;
        teamLastState = "";
        teamStatePolls = 0;
    }

    /** v37 plain fail reason for a classify() state, or null. */
    private static String teamStateFailReason(
            ReplyExtractor.PageState state) {
        switch (state) {
            case APPROVAL:
                return "needs approval — tap agent to approve it "
                    + "there; znode never approves for you";
            case LOGGED_OUT:
                return "logged out — tap agent and sign in again; "
                    + "nothing more was sent";
            case LIMIT:
                return "hit a usage/rate limit — tap agent to "
                    + "check, then try again later";
            default:
                return null;
        }
    }

    private void teamPoll() {
        if (!teamActive || destroyed) return;
        if (teamCancelled()) {
            finishTeam("failed", "", cancelledByOwner());
            return;
        }
        if (web == null) {
            finishTeam("failed", "", "Slot page was closed.");
            return;
        }
        long now = System.currentTimeMillis();
        if (teamPhase == 1 && now - teamPhaseStartedAt > TEAM_COMPOSER_TIMEOUT_MS) {
            finishTeam("failed", "", "Sending timed out after " + (TEAM_COMPOSER_TIMEOUT_MS/1000) + "s — the message may not have been sent. Open the slot to check before resending.");
            return;
        }
        if (teamPhase == 0 && now - teamPhaseStartedAt > TEAM_COMPOSER_TIMEOUT_MS) {
            finishTeam("failed", "", "Linked session did not load in time — is this slot logged in?");
            return;
        }
        if (teamPhase == 2 && now - teamSentAt > TEAM_REPLY_TIMEOUT_MS) {
            // v36: partial only if extraction validated it clean;
            // history dumps are never posted, even at timeout.
            String partial = teamLastClean;
            if (partial.length() > 40) {
                finishTeam("done", partial, "Reply collected after " + (TEAM_REPLY_TIMEOUT_MS/60000) + " min timeout (may be partial).");
            } else if (teamLastReject.startsWith("history-")
                    || teamLastReject.equals("baseline-mismatch")
                    || teamLastReject.equals("echo-missing")) {
                finishTeam("failed", "", "Reply could not be read cleanly — tap the agent to view its team session.");
            } else {
                finishTeam("failed", "", "Timed out waiting for reply after " + (TEAM_REPLY_TIMEOUT_MS/60000) + " min — the reply may still appear in the slot. Open it to read manually.");
            }
            return;
        }
        web.evaluateJavascript(POLL_JS, value -> {
            if (!teamActive || destroyed) return;
            JSONObject state = parseJsJson(value);
            if (state == null) {
                scheduleTeamPoll(2000);
                return;
            }
            boolean composer = state.optBoolean("composer", false);
            boolean login = state.optBoolean("login", false);
            String text = state.optString("text", "");
            teamLastText = text;
            maybeMatureTeamLink(text);

            if (teamPhase == 0) {
                if (login && !composer) {
                    finishTeam("failed", "", "Login needed in this slot.");
                    return;
                }
                // Verify identity before sending: URL must match the
                // linked session exactly. Wrong-session send is the
                // one unforgivable error.
                String current = web == null ? "" : web.getUrl();
                // v25: /thread/new target that already matured to a
                // concrete id carrying our charter/envelope marker
                // is the same session — accept + store matured link.
                if (TeamLinkStore.isNewSessionUrl(teamTargetUrl)
                        && TeamLinkStore.isConcreteSessionUrl(current)
                        && hasTeamMarker(text)) {
                    matureTeamLinkTo(current);
                }
                if (!TeamLinkStore.normalize(current)
                        .equals(TeamLinkStore.normalize(teamTargetUrl))) {
                    // /thread/new matured to concrete id with our
                    // marker: accept it as the target session.
                    if (TeamLinkStore.isNewSessionUrl(teamTargetUrl)
                            && TeamLinkStore
                                .isConcreteSessionUrl(current)
                            && hasTeamMarker(text)) {
                        teamTargetUrl = current;
                        scheduleTeamPoll(700);
                        return;
                    }
                    // Resolved to main/non-thread past grace =
                    // dead link: clear + repair via auto-setup
                    // once, never extract main.
                    if (!teamRepairTried
                            && !teamTargetId.isEmpty()
                            && !teamTargetName.isEmpty()
                            && ReplyExtractor.landedDecision(
                                    teamTargetUrl, current,
                                    System.currentTimeMillis()
                                        - teamPhaseStartedAt)
                                == ReplyExtractor.LinkDecision
                                    .REPAIR_AUTO_SETUP) {
                        teamRepairTried = true;
                        Diagnostics.log("team slot" + slotNumber()
                            + " code=link-repair-main");
                        TeamLinkStore.remove(this, teamTargetId,
                            slotNumber());
                        teamTargetUrl = "";
                        teamAutoSetup = true;
                        teamProgress("setting-up");
                        startTeamAutoSetup();
                        return;
                    }
                    if (System.currentTimeMillis() - teamPhaseStartedAt
                            > TEAM_COMPOSER_TIMEOUT_MS) {
                        finishTeam("failed", "", "blocked: session not "
                            + "verified (landed on " + pathShape(current)
                            + ") — nothing was sent.");
                    } else {
                        scheduleTeamPoll(2000);
                    }
                    return;
                }
                if (!composer) {
                    scheduleTeamPoll(2000);
                    return;
                }
                if (state.optInt("composerLen", 0) > 0) {
                    finishTeam("failed", "", "blocked: the linked team "
                        + "session composer already has unsent text — "
                        + "clear it in the slot, then resend.");
                    return;
                }
                if (!ReplyExtractor.isTeamSessionUrl(current)) {
                    finishTeam("failed", "", "blocked: not in a team "
                        + "session — nothing was sent into the main chat.");
                    return;
                }
                // v37 DOM-quiet baseline: bounded extra polls
                // (phase-0 checks re-run each time) until two
                // snapshots repeat identically; after 4 reads
                // send anyway with the latest, never block.
                ReplyExtractor.Snapshot baseSnap =
                    snapshotOf(state, text);
                if (teamQuietBaseline.feed(baseSnap) == null
                        && ++teamQuietPolls < 4) {
                    scheduleTeamPoll(700);
                    return;
                }
                Diagnostics.log("team baseline slot" + slotNumber()
                    + " code=" + (teamQuietPolls < 4
                        ? "baseline-quiet" : "baseline-not-quiet")
                    + " polls=" + (teamQuietPolls < 4
                        ? teamQuietPolls + 1 : teamQuietPolls));
                teamQuietBaseline.reset();
                teamQuietPolls = 0;
                teamBaseline = text;
                teamBaseSnap = baseSnap;
                teamLastClean = "";
                teamLastReject = "";
                teamMainPolls = 0;
                teamCompletion.reset();
                teamLastState = "";
                teamStatePolls = 0;
                Diagnostics.log("team extract slot" + slotNumber()
                    + " baselineCount=" + teamBaseSnap.msgCount
                    + " baselineAssistant="
                    + teamBaseSnap.assistant.size()
                    + " baselineAlt="
                    + teamBaseSnap.altAssistant.size()
                    + " baselineBlocks=" + teamBaseSnap.blocks.size()
                    + " cand=" + teamBaseSnap.candCount
                    + " unknown=" + teamBaseSnap.unknownCount
                    + " main=" + teamBaseSnap.mainFound);
                teamProgress("sending");
                teamPhase = 1;
                teamPhaseStartedAt = System.currentTimeMillis();
                scheduleTeamPoll(3000); // watchdog if JS callback is lost
                sendTeamMessage();
                return;
            }
            if (teamPhase == 2) {
                // v36: never extract from main chat/history page.
                String current = web == null ? "" : web.getUrl();
                if (!ReplyExtractor.isTeamSessionUrl(current)) {
                    if (++teamMainPolls >= 3) {
                        Diagnostics.log("team extract slot"
                            + slotNumber()
                            + " rejectReason=main-url-poll");
                        finishTeam("failed", "", "Reply could not be "
                            + "read cleanly — tap the agent to view "
                            + "its team session.");
                        return;
                    }
                    scheduleTeamPoll(2000);
                    return;
                }
                teamMainPolls = 0;
                ReplyExtractor.Snapshot snap = snapshotOf(state, text);
                ReplyExtractor.Result ex = ReplyExtractor.extract(
                    teamBaseSnap, snap, teamMessage);
                if (!ex.rejectReason.isEmpty()
                        && !ex.rejectReason.equals(teamLastReject)) {
                    teamLastReject = ex.rejectReason;
                    Diagnostics.log("team extract slot" + slotNumber()
                        + " " + ex.diag());
                    devExtractLog(ex);
                }
                String cleaned = ex.clean;
                // v37 fail-closed states: approval / logged-out /
                // limit are plain member failures, never a reply
                // (and never the timeout partial). Two consecutive
                // polls debounce a transient card; a limit notice
                // seen mid-stream does not count. HISTORY stays
                // rejected by extract() -> unreadable timeout.
                ReplyExtractor.PageState pageState =
                    ReplyExtractor.classify(snap, ex);
                String failReason = teamStateFailReason(pageState);
                if (failReason != null
                        && !(pageState
                                == ReplyExtractor.PageState.LIMIT
                            && snap.streaming == 1)) {
                    if (pageState.name().equals(teamLastState)) {
                        teamStatePolls++;
                    } else {
                        teamLastState = pageState.name();
                        teamStatePolls = 1;
                    }
                    if (teamStatePolls >= 2) {
                        Diagnostics.log("team extract slot"
                            + slotNumber() + " code=page-state-"
                            + pageState.name().toLowerCase(
                                Locale.ROOT));
                        finishTeam("failed", "", failReason);
                        return;
                    }
                } else {
                    teamLastState = "";
                    teamStatePolls = 0;
                    teamLastClean = cleaned;
                }
                long elapsed = System.currentTimeMillis() - teamSentAt;
                boolean looksDone = teamCompletion.feed(snap, ex)
                    && elapsed > 9000 && cleaned.length() > 2;
                if (looksDone) {
                    Diagnostics.log("team extract slot" + slotNumber()
                        + " done " + ex.diag());
                    devExtractLog(ex);
                    finishTeam("done", cleaned, "");
                    return;
                }
                scheduleTeamPoll(2000);
            }
        });
    }

    private void sendTeamMessage() {
        String js = SEND_JS.replace("__MSG__", JSONObject.quote(teamMessage));
        web.evaluateJavascript(js, value -> {
            if (!teamActive || destroyed) return;
            String result = unquoteJs(value);
            if ("OK".equals(result)) {
                teamProgress("waiting");
                teamPhase = 2;
                teamSentAt = System.currentTimeMillis();
                teamCompletion.reset();
                teamLastState = "";
                teamStatePolls = 0;
                scheduleTeamPoll(2500);
            } else if ("LOGIN".equals(result)) {
                finishTeam("failed", "", "Login needed in this slot.");
            } else {
                finishTeam("failed", "", "Could not send: composer not found on Muse page.");
            }
        });
    }

    private void finishTeam(String status, String reply, String reason) {
        if (teamRunFinished) return; // v27: idempotent, no double nav/delete
        teamRunFinished = true;
        maybeMatureTeamLink(teamLastText);
        if (!"done".equals(status)) {
            Diagnostics.log("team slot" + slotNumber() + " " + status + ": " + reason);
        }
        teamActive = false;
        try {
            JSONObject res = new JSONObject();
            res.put("slot", slotNumber());
            res.put("status", status);
            res.put("reply", reply == null ? "" : reply);
            res.put("reason", reason == null ? "" : reason);
            res.put("ts", System.currentTimeMillis());
            res.put("jobId", teamJobId == null ? "" : teamJobId);
            TeamStore.writeFile(new File(teamDir(), "res" + slotNumber() + ".json"),
                res.toString());
        } catch (Exception ignored) { }
        try { new File(teamDir(), "req" + slotNumber() + ".txt").delete(); }
        catch (Exception ignored) { }
        try { new File(teamDir(), "cancel" + slotNumber()).delete(); }
        catch (Exception ignored) { }
        try { new File(teamDir(), "reqmeta" + slotNumber() + ".json").delete(); }
        catch (Exception ignored) { }
        try { new File(teamDir(), "progress" + slotNumber() + ".txt").delete(); }
        catch (Exception ignored) { }
        // Always return to the Team screen — never leave user stuck in slot.
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra("openTab", "team");
        i.putExtra("teamDoneSlot", slotNumber());
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private JSONObject parseJsJson(String value) {
        try {
            String un = unquoteJs(value);
            if (un == null || un.isEmpty() || "null".equals(un)) return null;
            return new JSONObject(un);
        } catch (Exception e) {
            return null;
        }
    }

    private String unquoteJs(String value) {
        if (value == null) return null;
        try {
            Object o = new org.json.JSONTokener(value).nextValue();
            return o == null ? null : String.valueOf(o);
        } catch (Exception e) {
            return value;
        }
    }

    /** v36: structured snapshot from POLL_JS state. */
    private ReplyExtractor.Snapshot snapshotOf(JSONObject state,
                                              String text) {
        ReplyExtractor.Snapshot snap = new ReplyExtractor.Snapshot();
        snap.pageText = text == null ? "" : text;
        if (state != null) {
            JSONObject msgs = state.optJSONObject("msgs");
            if (msgs != null) {
                snap.msgCount = msgs.optInt("count", 0);
                addTexts(snap.assistant,
                    msgs.optJSONArray("assistant"));
                addTexts(snap.altAssistant, msgs.optJSONArray("alt"));
                addTexts(snap.blocks, msgs.optJSONArray("blocks"));
                snap.candCount = msgs.optInt("cand", -1);
                snap.unknownCount = msgs.optInt("unknown", -1);
                snap.usersCount = msgs.optInt("users", -1);
                snap.mainFound = msgs.optInt("main", -1);
                JSONObject inv = msgs.optJSONObject("inv");
                if (inv != null) {
                    snap.invAriaAssistant =
                        inv.optInt("ariaAssistant", -1);
                    snap.invAriaUser = inv.optInt("ariaUser", -1);
                    snap.invAriaMessage =
                        inv.optInt("ariaMessage", -1);
                    snap.invRoleLog = inv.optInt("roleLog", -1);
                    snap.invRoleArticle =
                        inv.optInt("roleArticle", -1);
                    snap.invTestIdMessage =
                        inv.optInt("testIdMessage", -1);
                    snap.invMessageClass =
                        inv.optInt("messageClass", -1);
                    snap.invMainTextLen =
                        inv.optInt("mainTextLen", -1);
                }
            }
            // v37 completion signals (tri-state -1/0/1).
            snap.streaming = state.optInt("streaming", -1);
            snap.composerEnabled =
                state.optInt("composerEnabled", -1);
            snap.sendEnabled = state.optInt("sendEnabled", -1);
            snap.approval = boolField(state, "approval");
            snap.login = boolField(state, "login");
            snap.composerPresent = state.has("composer")
                ? (state.optBoolean("composer", false) ? 1 : 0) : -1;
        }
        return snap;
    }

    private static void addTexts(java.util.List<String> dst,
                                 JSONArray a) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            String t = a.optString(i, "");
            if (!t.trim().isEmpty()) dst.add(t);
        }
    }

    /** Dev mode only: raw extract metadata (counts/method/
     *  reject codes, never content). Normal diag is codes. */
    private void devExtractLog(ReplyExtractor.Result ex) {
        try {
            if (getSharedPreferences("znode_dev", MODE_PRIVATE)
                    .getBoolean("enabled", false)) {
                Diagnostics.log("dev extract slot" + slotNumber()
                    + " " + ex.devDiag());
            }
        } catch (Throwable ignored) { }
    }

    private static boolean boolField(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        return "true".equalsIgnoreCase(String.valueOf(v));
    }

    private static final String COMPOSER_JS =
        "function jmComposer(){"
        + "var els=document.querySelectorAll('textarea,[contenteditable=\"true\"],div[role=\"textbox\"]');"
        + "for(var i=0;i<els.length;i++){var e=els[i];var r=e.getBoundingClientRect();"
        + "if(r.width>80&&r.height>18&&r.bottom>0)return e;}"
        + "return null;}";

    private static final String POLL_JS =
        "(function(){try{" + COMPOSER_JS + ReplyExtractor.MSGS_JS
        + ReplyExtractor.COMPLETION_JS
        + "var comp=jmComposer();"
        + "var c=jmCompletion(comp);"
        + "var main=document.querySelector('main')||document.body;"
        + "var text=main?(main.innerText||''):'';"
        + "var compLen=-1;if(comp){compLen=comp.isContentEditable"
        + "?String(comp.innerText||'').trim().length"
        + ":String(comp.value||'').trim().length;}"
        + "return JSON.stringify({composer:!!comp,composerLen:compLen,"
        + "login:c.login===1,stop:c.streaming===1,approval:c.approval===1,"
        + "streaming:c.streaming,composerEnabled:c.composerEnabled,"
        + "sendEnabled:c.sendEnabled,"
        + "path:location.pathname,msgs:jmMsgs(),"
        + "text:text.slice(-14000)});"
        + "}catch(e){return JSON.stringify({error:String(e)});}})()";

    private static final String SEND_JS =
        "(function(){try{" + COMPOSER_JS
        + "var comp=jmComposer();"
        + "var bodyText=(document.body?document.body.innerText:'').slice(0,2500).toLowerCase();"
        + "if(!comp){return /(log in|sign in|create account)/.test(bodyText)?'LOGIN':'NOCOMPOSER';}"
        + "var msg=__MSG__;"
        + "comp.focus();"
        + "if(comp.isContentEditable){"
        + "document.execCommand('selectAll',false,null);"
        + "document.execCommand('insertText',false,msg);"
        + "}else{"
        + "var proto=comp.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
        + "var setter=Object.getOwnPropertyDescriptor(proto,'value').set;"
        + "setter.call(comp,msg);"
        + "comp.dispatchEvent(new Event('input',{bubbles:true}));"
        + "comp.dispatchEvent(new Event('change',{bubbles:true}));"
        + "}"
        + "var btns=document.querySelectorAll('button');var sendBtn=null;"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.title||'')+' '+(b.innerText||'')).toLowerCase();"
        + "var r=b.getBoundingClientRect();"
        + "if(r.width>0&&!b.disabled&&/send/.test(label)){sendBtn=b;break;}}"
        + "if(sendBtn){sendBtn.click();return 'OK';}"
        + "comp.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
        + "comp.dispatchEvent(new KeyboardEvent('keyup',{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
        + "return 'OK';"
        + "}catch(e){return 'ERR';}})()";

    // ---------- v20 last-session restore + slot profile sheet ----------

    /** Where this slot opens: session the user left (default), else
     *  Muse main chat. Invalid/login URLs fall back to main. */
    private String restoreUrl() {
        try {
            SlotStore store = new SlotStore(this);
            if (store.restoreLastSession()) {
                String u = store.lastSessionUrl(slotNumber());
                if (u != null) {
                    lastSavedRestoreUrl = u;
                    Diagnostics.log("session-restore slot" + slotNumber()
                        + " open path=" + pathShape(u));
                    return u;
                }
            }
        } catch (Throwable ignored) { }
        return HOME;
    }

    /** Save manual navigation only. Probe/team/usage automated
     *  navigation must never overwrite where the user left off. */
    private void saveRestorePoint(String url) {
        if (destroyed || url == null) return;
        if (probeActive || teamActive || usageNavActive) return;
        if (System.currentTimeMillis() < suppressRestoreSaveUntil) return;
        if (!SlotStore.isRestorableUrl(url)) return;
        if (url.equals(lastSavedRestoreUrl)) return;
        lastSavedRestoreUrl = url;
        try {
            new SlotStore(this).saveLastSessionUrl(slotNumber(), url);
            Diagnostics.log("session-restore slot" + slotNumber()
                + " saved path=" + pathShape(url));
        } catch (Throwable ignored) { }
    }

    private void openMainChat() {
        if (busyGuard()) return;
        hideError();
        if (web == null) return;
        // Explicit choice: main chat becomes the restore point.
        lastSavedRestoreUrl = "";
        web.loadUrl(HOME);
        saveRestorePoint(HOME + "/");
    }

    /** v20 long-press top bar: profile sheet for this agent. */
    private void showSlotProfileSheet() {
        try {
            final android.app.Dialog dialog = new android.app.Dialog(this);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setBackgroundColor(Theme.CARD);
            col.setPadding(dp(20), dp(18), dp(20), dp(14));

            AvatarView av = new AvatarView(this);
            SlotStore store = new SlotStore(this);
            av.setAgent(store.avatarBitmap(slotNumber()), myName(),
                slotNumber(), Theme.ACCENT, true);
            UsageStore.Entry usage = UsageStore.get(this, slotNumber());
            av.setUsage(usage.percent, UsageStore.showRings(this));
            LinearLayout.LayoutParams avLp =
                new LinearLayout.LayoutParams(dp(84), dp(84));
            avLp.gravity = Gravity.CENTER_HORIZONTAL;
            av.setLayoutParams(avLp);
            col.addView(av);

            TextView name = new TextView(this);
            name.setText(myName());
            name.setTextSize(19);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            name.setTextColor(Theme.TEXT);
            name.setGravity(Gravity.CENTER);
            name.setPadding(0, dp(10), 0, 0);
            col.addView(name);

            String role = slotRoles[slotNumber() - 1] == null
                ? "" : slotRoles[slotNumber() - 1].trim();
            TextView sub = new TextView(this);
            sub.setText("Slot " + slotNumber()
                + (role.isEmpty() ? "" : " • " + role)
                + "\nWeekly usage: "
                + (usage.known() ? usage.percent + "% used"
                    + (usage.reset == null || usage.reset.isEmpty()
                        ? "" : " • " + usage.reset)
                    : "--% (not found yet)"));
            sub.setTextSize(13);
            sub.setTextColor(Theme.MUTED);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(4), 0, dp(12));
            col.addView(sub);

            String[] labels = {
                "Edit profile",
                "Refresh weekly usage",
                "Open main chat",
                "Link this session to a team…",
                "Downloads",
                "Close slot (free RAM, keep login)",
                "Reset slot (wipe login)"};
            for (int i = 0; i < labels.length; i++) {
                final int which = i;
                Button b = new Button(this);
                b.setText(labels[i]);
                b.setAllCaps(false);
                b.setTextColor(Theme.TEXT);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(12));
                bg.setColor(i == 0 ? Theme.ACCENT : Theme.INPUT);
                if (i != 0) bg.setStroke(dp(1), Theme.BORDER);
                b.setBackground(bg);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
                blp.setMargins(0, dp(4), 0, dp(4));
                b.setLayoutParams(blp);
                b.setOnClickListener(v -> {
                    dialog.dismiss();
                    switch (which) {
                        case 0: {
                            if (busyGuard()) break;
                            Intent intent = new Intent(this,
                                MainActivity.class);
                            intent.putExtra("openProfile", slotNumber());
                            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                            startActivity(intent);
                            finish();
                            break;
                        }
                        case 1: startUsageDiscovery(); break;
                        case 2: openMainChat(); break;
                        case 3: showLinkSessionDialog(); break;
                        case 4: openDownloads(); break;
                        case 5: closeSlotProcess(); break;
                        case 6: confirmReset(); break;
                    }
                });
                col.addView(b);
            }

            android.widget.ScrollView scroll =
                new android.widget.ScrollView(this);
            scroll.addView(col);
            dialog.setContentView(scroll);
            android.view.Window win = dialog.getWindow();
            if (win != null) {
                win.setGravity(Gravity.BOTTOM);
                win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
                win.setBackgroundDrawableResource(
                    android.R.color.transparent);
            }
            dialog.show();
        } catch (Throwable t) {
            Diagnostics.log("slot profile sheet failed: " + t);
        }
    }


    // ---------- v18 weekly usage scrape ----------
    // Discovers usage UI/text on the current Muse page only. It never
    // clicks around the page, never fakes a percentage: no parse means
    // unknown ("--%") plus a bounded diagnostics line with the top
    // candidates and reject reasons so the real DOM can be learned.
    private int usageAttempts = 0;
    private long lastUsageAttemptAt = 0L;
    private boolean usageForceToast = false;
    private String lastUsageLogSig = "";
    private long lastUsageLogAt = 0L;
    private static final int MAX_USAGE_ATTEMPTS = 3;
    // v20 usage discovery: v19 proved usage % is NOT on the chat page
    // (candidates=0; only our own messages matched). Manual Refresh
    // now hunts the settings/subscription surface: scrape -> find a
    // confident settings/profile/usage control -> click (max 2) ->
    // scrape again -> return to the session the user was in. Auto
    // scrape on slot open never navigates.
    private boolean usageNavActive = false;
    private int usageNavStep = 0;
    private String usageNavReturnUrl = "";

    private void scheduleUsageScrape(long delayMs, boolean force) {
        handler.postDelayed(() -> scrapeUsage(force), delayMs);
    }

    private void scrapeUsage(boolean force) {
        if (destroyed || web == null) return;
        // v30: auto scrape never runs over team/probe automation
        // (usage-nav's own forced scrape is the exception).
        if ((teamActive || probeActive) && !usageNavActive) return;
        String url = web.getUrl();
        if (url == null || !isMuseUrl(url)) {
            if (force && usageAttempts < MAX_USAGE_ATTEMPTS + 1) {
                usageAttempts++;
                scheduleUsageScrape(3000, true);
            }
            return;
        }
        if (!force && !UsageStore.showRings(this)) return;
        long now = System.currentTimeMillis();
        if (now - lastUsageAttemptAt < (force ? 4000L : 15000L)) return;
        if (!force) {
            // A warm slot process lives for days: budget resets after
            // 30 quiet minutes so reopening the slot rescrapes.
            if (now - lastUsageAttemptAt > 30L * 60 * 1000) usageAttempts = 0;
            if (usageAttempts >= MAX_USAGE_ATTEMPTS) return;
            UsageStore.Entry cached = UsageStore.get(this, slotNumber());
            // Bounded like identity grab: a fresh cache needs no rescrape
            // on every slot open. Manual Refresh always forces.
            if (cached.known() && now - cached.updated < 15L * 60 * 1000) return;
        }
        usageAttempts++;
        lastUsageAttemptAt = now;
        final boolean forceCopy = force;
        try {
            web.evaluateJavascript(USAGE_JS, value -> {
                if (destroyed) return;
                JSONObject o = parseJsJson(value);
                if (o == null) {
                    usageScrapeFailed(forceCopy, "no-result");
                    return;
                }
                int percent = o.optInt("percent", -1);
                String reset = o.optString("reset", "").trim();
                String source = o.optString("source", "");
                String reject = o.optString("reject", "");
                logUsageCandidates(o, percent, source, reject, forceCopy);
                if (percent >= 0 && percent <= 100) {
                    UsageStore.record(this, slotNumber(), percent, reset, source);
                    if (usageNavActive) finishUsageDiscovery(true);
                    if (forceCopy || usageForceToast) {
                        usageForceToast = false;
                        TopToast.show(this, "Weekly usage: " + percent
                            + "% used" + (reset.isEmpty() ? "" : " • " + reset), true);
                    }
                } else {
                    usageScrapeFailed(forceCopy,
                        reject.isEmpty() ? "no-usage-parse" : reject);
                }
            });
        } catch (Throwable e) {
            Diagnostics.log("usage scrape inject failed slot" + slotNumber()
                + ": " + e);
        }
    }

    private void usageScrapeFailed(boolean force, String reject) {
        UsageStore.recordAttempt(this, slotNumber(), reject);
        if (usageNavActive) {
            if (usageNavStep < 6) {
                handler.postDelayed(this::usageDiscoveryClick, 600);
            } else {
                finishUsageDiscovery(false);
            }
            return;
        }
        if (force || usageForceToast) {
            // One retry: usage UI may render late. Then honest toast.
            if (usageAttempts < MAX_USAGE_ATTEMPTS + 1) {
                scheduleUsageScrape(6000, true);
                return;
            }
            usageForceToast = false;
            TopToast.show(this, "Weekly usage not found on this page yet "
                + "(ring stays --%). Details in About > Diagnostics.", true);
        } else if (usageAttempts < MAX_USAGE_ATTEMPTS) {
            scheduleUsageScrape(16000, false); // > min auto interval
        }
    }

    private void logUsageCandidates(JSONObject o, int percent, String source,
                                    String reject, boolean force) {
        try {
            org.json.JSONArray cands = o.optJSONArray("candidates");
            int n = cands == null ? 0 : cands.length();
            StringBuilder top = new StringBuilder();
            for (int i = 0; i < Math.min(n, 5); i++) {
                JSONObject c = cands.optJSONObject(i);
                if (c == null) continue;
                if (top.length() > 0) top.append("; ");
                top.append(c.optString("tag")).append(":'")
                    .append(truncate(c.optString("text"), 56)).append("'")
                    .append(" s=").append(c.optInt("score"))
                    .append(c.optBoolean("visible") ? " vis" : " hid");
                String parse = c.optString("parse", "");
                String rej = c.optString("reject", "");
                if (!parse.isEmpty()) top.append(" parse=").append(parse);
                else if (!rej.isEmpty()) top.append(" reject=").append(rej);
            }
            String line = "usage slot" + slotNumber()
                + " candidates=" + n
                + (percent >= 0
                    ? " parse=" + percent + "% source=" + source
                        + (o.optString("reset", "").isEmpty() ? ""
                            : " reset='" + truncate(o.optString("reset"), 48) + "'")
                    : " parse=none reject=" + reject)
                + " top=[" + top + "]";
            if (line.length() > 700) line = line.substring(0, 700) + "…";
            long now = System.currentTimeMillis();
            // Dedupe identical candidate sets (page retries) for 10 min,
            // except a manual Refresh which always logs its evidence.
            if (!force && line.equals(lastUsageLogSig)
                    && now - lastUsageLogAt < 10L * 60 * 1000) return;
            lastUsageLogSig = line;
            lastUsageLogAt = now;
            Diagnostics.log(line);
        } catch (Throwable ignored) { }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static final String USAGE_JS =
        "(function(){try{"
        + "function clean(t){return String(t||'').replace(/\\s+/g,' ').trim();}"
        + "function inChat(el){var n=el;for(var i=0;i<6&&n;i++){"
        + "var c=String((n.className&&n.className.baseVal!==undefined?n.className.baseVal:n.className)||'').toLowerCase();"
        + "if(/message|bubble|markdown|prose|composer|editor/.test(c))return true;"
        + "n=n.parentElement;}return false;}"
        + "function parsePct(text){var t=text.toLowerCase();var m;"
        + "m=t.match(/(\\d{1,3})\\s*%\\s*(remaining|left|available)/);"
        + "if(m)return {p:100-parseInt(m[1],10),src:'remaining'};"
        + "m=t.match(/(remaining|left|available)[^%]{0,30}?(\\d{1,3})\\s*%/);"
        + "if(m)return {p:100-parseInt(m[2],10),src:'remaining'};"
        + "m=t.match(/(\\d{1,3})\\s*%\\s*(used|of\\s+(your\\s+)?(weekly|usage|limit|allowance))/);"
        + "if(m)return {p:parseInt(m[1],10),src:'used'};"
        + "m=t.match(/(weekly|usage|used|limit)[^%]{0,48}?(\\d{1,3})\\s*%/);"
        + "if(m)return {p:parseInt(m[2],10),src:'keyword-percent'};"
        + "if(/weekly|usage/.test(t)){m=t.match(/(\\d{1,3})\\s*%/);"
        + "if(m)return {p:parseInt(m[1],10),src:'usage-percent'};}"
        + "if(/weekly|usage|limit|allowance|tokens/.test(t)){"
        + "m=t.match(/([\\d.]+)\\s*([km])?\\s*(?:of|\\/)\\s*([\\d.]+)\\s*([km])?/);"
        + "if(m){function v(n,u){var x=parseFloat(n);"
        + "if(u==='k')x*=1e3;if(u==='m')x*=1e6;return x;}"
        + "var a=v(m[1],m[2]),b=v(m[3],m[4]||m[2]);"
        + "if(b>0&&a>=0&&a<=b*1.05)"
        + "return {p:Math.round(a/b*100),src:'fraction'};}}"
        + "return null;}"
        + "var els=document.querySelectorAll('div,span,p,li,button,a,[role=\"progressbar\"],progress');"
        + "var cands=[];var scanned=0;var seenText={};"
        + "for(var i=0;i<els.length&&scanned<4000;i++){var e=els[i];scanned++;"
        + "var role=e.getAttribute&&e.getAttribute('role')||'';"
        + "var isBar=role==='progressbar'||e.tagName==='PROGRESS';"
        + "if(!isBar&&e.children&&e.children.length>6)continue;"
        + "var aria=clean(e.getAttribute&&e.getAttribute('aria-label')||'');"
        + "var text=clean(e.innerText||e.textContent||'');"
        + "if(isBar){var anc=e;for(var a=0;a<3&&anc;a++){"
        + "var at=clean(anc.innerText||'');"
        + "if(at.length>=3&&at.length<=220){text=at;break;}anc=anc.parentElement;}}"
        + "var combined=clean(text+' '+aria);var low=combined.toLowerCase();"
        + "if(combined.length<3||combined.length>220)continue;"
        + "if(seenText[combined])continue;seenText[combined]=1;"
        + "if(!/%|weekly|usage|reset|limit|remaining|allowance|tokens/.test(low))continue;"
        + "if(inChat(e))continue;"
        + "var r=e.getBoundingClientRect();var vis=r.width>0&&r.height>0;"
        + "if(vis&&r.height>150)continue;"
        + "var score=0;"
        + "if(/weekly/.test(low))score+=40;"
        + "if(/usage/.test(low))score+=30;"
        + "if(/%/.test(low))score+=25;"
        + "if(/used|remaining|left/.test(low))score+=15;"
        + "if(/reset|renew/.test(low))score+=15;"
        + "if(/limit|allowance/.test(low))score+=10;"
        + "if(isBar)score+=20;"
        + "if(vis)score+=10;"
        + "if(combined.length<=90)score+=8;"
        + "var parse='',reject='',p=-1,src='';"
        + "if(isBar){var nowV=parseFloat(e.getAttribute('aria-valuenow')||e.value);"
        + "var maxV=parseFloat(e.getAttribute('aria-valuemax')||e.max||100);"
        + "if(/weekly|usage/.test(low)&&isFinite(nowV)&&isFinite(maxV)&&maxV>0){"
        + "p=Math.round(nowV/maxV*100);src='progressbar';parse=p+'%';}"
        + "else reject='progressbar-no-usage-label';}"
        + "if(p<0){var pp=parsePct(combined);"
        + "if(pp){if(pp.p>=0&&pp.p<=100){p=pp.p;src=pp.src;parse=p+'%';}"
        + "else reject='percent-out-of-range';}"
        + "else reject=/%/.test(low)?'percent-no-usage-context':'keyword-no-percent';}"
        + "cands.push({tag:e.tagName.toLowerCase(),text:combined.slice(0,90),"
        + "score:score,visible:vis,parse:parse,reject:reject,p:p,src:src,low:low});}"
        + "cands.sort(function(a,b){return b.score-a.score;});"
        + "var bestP=-1,bestSrc='',reset='';"
        + "for(var j=0;j<cands.length;j++){"
        + "if(cands[j].p>=0&&cands[j].score>=45){bestP=cands[j].p;bestSrc=cands[j].src;break;}}"
        + "for(var k=0;k<Math.min(cands.length,10);k++){"
        + "var m2=cands[k].text.match(/(resets?|renews?|refreshes?)([^.;]{0,64})/i);"
        + "if(m2&&/(\\d|monday|tuesday|wednesday|thursday|friday|saturday|sunday|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|tomorrow|today)/.test(m2[2].toLowerCase())){"
        + "reset=clean(m2[1]+m2[2]).slice(0,64);break;}}"
        + "var out=cands.slice(0,8).map(function(c){return {tag:c.tag,text:c.text,"
        + "score:c.score,visible:c.visible,parse:c.parse,reject:c.reject};});"
        + "var rejectAll=bestP>=0?'':(cands.length===0?'no-usage-candidates':"
        + "(cands[0].reject||'below-confidence'));"
        + "return JSON.stringify({percent:bestP,source:bestSrc,reset:reset,"
        + "reject:rejectAll,candidates:out});"
        + "}catch(e){return JSON.stringify({percent:-1,reject:'js-error',candidates:[]});}})()";


    /** v20 manual Refresh: find usage wherever Muse hides it. */
    private void startUsageDiscovery() {
        if (destroyed || web == null) return;
        if (usageNavActive) {
            TopToast.show(this, "Already looking for weekly usage…", false);
            return;
        }
        if (probeActive || teamActive) {
            TopToast.show(this, "Wait for the current job to finish first", true);
            return;
        }
        usageNavActive = true;
        usageNavStep = 0;
        usageNavReturnUrl = web.getUrl() == null ? "" : web.getUrl();
        usageForceToast = true;
        usageAttempts = 0;
        lastUsageAttemptAt = 0L;
        Diagnostics.log("usage-nav slot" + slotNumber()
            + " start path=" + pathShape(usageNavReturnUrl));
        TopToast.show(this, "Looking for weekly usage…", false);
        handler.postDelayed(() -> {
            if (usageNavActive) finishUsageDiscovery(false);
        }, 60000);
        scrapeUsage(true);
    }

    private void usageDiscoveryClick() {
        if (destroyed || web == null || !usageNavActive) return;
        usageNavStep++;
        final int step = usageNavStep;
        try {
            web.evaluateJavascript(usageNavJs(step), value -> {
                if (destroyed || !usageNavActive) return;
                JSONObject o = parseJsJson(value);
                if (o == null) {
                    Diagnostics.log("usage-nav slot" + slotNumber()
                        + " step=" + step + " no-result");
                    finishUsageDiscovery(false);
                    return;
                }
                StringBuilder cands = new StringBuilder();
                org.json.JSONArray arr = o.optJSONArray("candidates");
                if (arr != null) {
                    for (int i = 0; i < Math.min(arr.length(), 6); i++) {
                        JSONObject c = arr.optJSONObject(i);
                        if (c == null) continue;
                        if (cands.length() > 0) cands.append("; ");
                        cands.append(c.optString("tag")).append(":'")
                            .append(truncate(c.optString("label"), 40))
                            .append("' href=").append(c.optString("href"))
                            .append(" s=").append(c.optInt("score"));
                    }
                }
                org.json.JSONArray inv = o.optJSONArray("inventory");
                if (inv != null && inv.length() > 0) {
                    StringBuilder ib = new StringBuilder();
                    for (int i = 0; i < inv.length(); i++) {
                        JSONObject c = inv.optJSONObject(i);
                        if (c == null) continue;
                        if (ib.length() > 0) ib.append("; ");
                        ib.append(c.optString("tag"));
                        if (!c.optString("text").isEmpty()) {
                            ib.append(":'").append(truncate(
                                c.optString("text"), 24)).append("'");
                        }
                        if (!c.optString("aria").isEmpty()) {
                            ib.append(" aria:'").append(truncate(
                                c.optString("aria"), 24)).append("'");
                        }
                        ib.append(" ").append(c.optInt("w")).append("x")
                          .append(c.optInt("h")).append("@")
                          .append(c.optInt("x")).append(",")
                          .append(c.optInt("y"));
                        if (c.optBoolean("svg")) ib.append(" svg");
                        if (!c.optString("role").isEmpty()) {
                            ib.append(" role=").append(c.optString("role"));
                        }
                        if (c.optBoolean("bottomNav")) ib.append(" bottomNav");
                    }
                    String invLine = "usage-nav slot" + slotNumber()
                        + " inventory step=" + step + " [" + ib + "]";
                    for (int i = 0; i < invLine.length(); i += 900) {
                        Diagnostics.log(invLine.substring(i,
                            Math.min(invLine.length(), i + 900))
                            + (i + 900 < invLine.length() ? " …" : ""));
                    }
                }
                org.json.JSONArray mt = o.optJSONArray("menuTexts");
                if (mt != null && mt.length() > 0) {
                    StringBuilder mb = new StringBuilder();
                    for (int i = 0; i < mt.length(); i++) {
                        if (mb.length() > 0) mb.append(" | ");
                        mb.append(truncate(mt.optString(i), 40));
                    }
                    String mline = "usage-nav slot" + slotNumber()
                        + " menuTexts step=" + step + " [" + mb + "]";
                    for (int i = 0; i < mline.length(); i += 900) {
                        Diagnostics.log(mline.substring(i,
                            Math.min(mline.length(), i + 900))
                            + (i + 900 < mline.length() ? " …" : ""));
                    }
                }
                org.json.JSONArray st = o.optJSONArray("settingsTexts");
                if (st != null && st.length() > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < st.length(); i++) {
                        if (sb.length() > 0) sb.append(" | ");
                        sb.append(truncate(st.optString(i), 40));
                    }
                    String sline = "usage-nav slot" + slotNumber()
                        + " settingsTexts step=" + step + " [" + sb + "]";
                    for (int i = 0; i < sline.length(); i += 900) {
                        Diagnostics.log(sline.substring(i,
                            Math.min(sline.length(), i + 900))
                            + (i + 900 < sline.length() ? " …" : ""));
                    }
                }
                boolean clicked = o.optBoolean("clicked", false);
                String line = "usage-nav slot" + slotNumber()
                    + " step=" + step + " clicked=" + clicked
                    + (clicked ? " stage=" + o.optString("stage")
                        + " control='" + truncate(
                        o.optString("label"), 48) + "' href="
                        + o.optString("href") + " score="
                        + o.optInt("score") : "")
                    + " candidates=[" + cands + "]";
                if (line.length() > 700) line = line.substring(0, 700) + "…";
                Diagnostics.log(line);
                if (!clicked) {
                    finishUsageDiscovery(false);
                    return;
                }
                handler.postDelayed(() -> {
                    if (!usageNavActive || destroyed) return;
                    usageAttempts = 0;
                    lastUsageAttemptAt = 0L;
                    scrapeUsage(true);
                }, 3000);
            });
        } catch (Throwable e) {
            Diagnostics.log("usage-nav inject failed slot" + slotNumber()
                + ": " + e);
            finishUsageDiscovery(false);
        }
    }

    private void finishUsageDiscovery(boolean found) {
        if (!usageNavActive) return;
        usageNavActive = false;
        usageForceToast = false;
        Diagnostics.log("usage-nav slot" + slotNumber()
            + " finish found=" + found + " steps=" + usageNavStep);
        if (!found) {
            TopToast.show(this, "Weekly usage not found yet (ring stays --%). "
                + "Diagnostics now list the settings controls znode saw.", true);
        }
        // Return to the session the user was in; automated navigation
        // must not become the restore point.
        String back = usageNavReturnUrl;
        usageNavReturnUrl = "";
        if (web != null && back.equals(web.getUrl())) {
            // Same page: a sheet/menu may still be open over it
            // (v25 left the More sheet up). Escape + backdrop tap
            // in the dimmed area above the sheet; never a control.
            try {
                web.evaluateJavascript(
                    "(function(){try{"
                    + "document.dispatchEvent(new KeyboardEvent('keydown',"
                    + "{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));"
                    + "var el=document.elementFromPoint("
                    + "Math.round(window.innerWidth/2),"
                    + "Math.round(window.innerHeight*0.18));"
                    + "if(el&&!/BUTTON|A|TEXTAREA|INPUT/.test(el.tagName))"
                    + "el.click();"
                    + "return 'closed';}catch(e){return 'err';}})()",
                    v -> Diagnostics.log("usage-nav slot" + slotNumber()
                        + " close-sheet " + v));
            } catch (Throwable ignored) { }
        }
        if (web != null && SlotStore.isRestorableUrl(back)
                && !back.equals(web.getUrl())) {
            suppressRestoreSaveUntil = System.currentTimeMillis() + 10000;
            lastSavedRestoreUrl = back;
            try {
                new SlotStore(this).saveLastSessionUrl(slotNumber(), back);
            } catch (Throwable ignored) { }
            web.loadUrl(back);
        }
    }

    // v26 usage navigation (screenshot-proven More sheet: Tabs /
    // Spaces / Report an issue / Settings exact row at bottom):
    // More -> tap exact 'Settings' text row (climb to wide row
    // container) -> inventory settings page rows (settingsTexts)
    // -> tap subscription/usage/plan/billing/account subrow, or
    // scroll settings page if below fold -> scrape %/fraction/
    // reset -> return to original session (sheet closed if same
    // URL). Bottom-nav tabs and logout/delete/report never clicked.
    private String usageNavJs(int step) {
        return "(function(){try{"
        + "var STEP=" + step + ";"
        + "function clean(t){return String(t||'').replace(/\\s+/g,' ').trim();}"
        + "function shape(h){try{var u=new URL(h,location.href);return u.pathname.split('/').map(function(seg){return seg.length>14||/^[0-9a-f-]{16,}$/i.test(seg)?':id':seg;}).join('/');}catch(e){return '';}}"
        + "function path(e){try{return e.href?new URL(e.href,location.href).pathname:'';}catch(x){return '';}}"
        + "function bottomNav(e,text,aria,r){var p=path(e).toLowerCase();"
        + "if(p==='/'||p==='/feed'||p==='/ideas'||p==='/goals'||p.indexOf('/library')===0)return true;"
        + "if(/^(chat|chat, new messages|feed|ideas|goals|library|more)$/.test(aria.toLowerCase()))return true;"
        + "if(r.top>window.innerHeight*0.82&&e.closest&&e.closest('nav,footer'))return true;"
        + "return false;}"
        + "function role(e,text,aria,r){"
        + "if(aria.toLowerCase()==='back to main chat')return 'back-main';"
        + "var lab2=(text+' '+aria).toLowerCase();"
        + "if(r.top<70&&r.left<90&&/\\bchats\\b/.test(lab2)&&/(open|unread)/.test(lab2))return 'chats-open';"
        + "if((aria.toLowerCase()==='more'||text.toLowerCase()==='more')&&r.top>window.innerHeight*0.82)return 'more';"
        + "if(e.tagName==='BUTTON'&&r.top<70&&r.left>40&&r.width>120&&r.height>=24&&r.height<=64&&text.length>2)return 'title-pill';"
        + "if(bottomNav(e,text,aria,r))return 'bottom-nav';return '';}"
        + "function black(lab){return /log ?out|sign ?out|delete|remove|deactivate|\\breact\\b|\\breply\\b|more options|share|download|attach|upload|voice|microphone|dictate|gift|invite|send message|report an issue|create a space/.test(lab);}"
        + "function inChat(el){var n=el;for(var i=0;i<6&&n;i++){var c=String((n.className&&n.className.baseVal!==undefined?n.className.baseVal:n.className)||'').toLowerCase();"
        + "if(/message|bubble|markdown|prose|composer|editor/.test(c))return true;n=n.parentElement;}return false;}"
        + "var els=document.querySelectorAll('button,a,[role=\"button\"],[role=\"menuitem\"],[role=\"tab\"],[aria-label]');"
        + "var inv=[],cands=[],seen={},morePick=null,titlePick=null,avatarPick=null;"
        + "for(var i=0;i<els.length;i++){var e=els[i];"
        + "var r=e.getBoundingClientRect();"
        + "if(r.width<8||r.height<8||r.width>460||r.height>110)continue;"
        + "var text=clean(e.innerText||e.textContent||'');"
        + "var aria=clean(e.getAttribute&&e.getAttribute('aria-label')||'');"
        + "var label=clean(text+' '+aria);var low=label.toLowerCase();"
        + "var href=e.href?shape(e.href):'';"
        + "var ro=role(e,text,aria,r);var bn=bottomNav(e,text,aria,r);"
        + "var key=e.tagName+'|'+aria+'|'+text.slice(0,24)+'|'+Math.round(r.left)+','+Math.round(r.top);"
        + "if(!seen[key]&&inv.length<60){seen[key]=1;"
        + "inv.push({tag:e.tagName.toLowerCase(),text:text.slice(0,24),aria:aria.slice(0,32),w:Math.round(r.width),h:Math.round(r.height),x:Math.round(r.left),y:Math.round(r.top),svg:!!(e.querySelector&&e.querySelector('svg,img')),href:href,role:ro,bottomNav:bn});}"
        + "if(ro==='more'&&!morePick)morePick={el:e,label:label||'More'};"
        + "if(ro==='title-pill'&&!titlePick)titlePick={el:e,label:label};"
        + "if(bn||black(low)||inChat(e))continue;"
        + "if(!/settings|profile|account|subscription|billing|plan|usage|weekly|upgrade|manage/.test(low+' '+href))continue;"
        + "if(label.length>90)continue;"
        + "var score=0;"
        + "if(/usage|weekly/.test(href))score+=100;"
        + "if(/subscription|billing|plan/.test(href))score+=90;"
        + "if(/settings/.test(href))score+=70;"
        + "if(/^(usage|weekly usage|subscription|billing|plan)$/.test(label.toLowerCase()))score+=95;"
        + "else if(/usage|weekly|subscription|billing/.test(low))score+=60;"
        + "if(/^(settings|profile|account|manage account)$/.test(label.toLowerCase()))score+=75;"
        + "else if(/settings|profile|account/.test(low))score+=40;"
        + "cands.push({el:e,tag:e.tagName.toLowerCase(),label:label.slice(0,60),href:href,score:score,role:ro});}"
        + "/* v26: text rows. Screenshot evidence: More sheet rows are"
        + "   Chat/Feed/Ideas/Goals/Library, Spaces, Report an issue,"
        + "   Settings (exact, bottom). v25 missed Settings: text span is"
        + "   narrow (<70px) and sheet may not be fixed/dialog. Now: narrow"
        + "   text allowed, exact-label rows in lower sheet area or overlay"
        + "   count, click climbs to the wide row container. */"
        + "var menuTexts=[],rowSeen={},settingsTexts=[];"
        + "var rows=document.querySelectorAll('div,span,li,p,a,button');"
        + "var rowList=[];"
        + "for(var i=0;i<rows.length;i++){var e=rows[i];"
        + "if(e.children&&e.children.length>6)continue;"
        + "var r=e.getBoundingClientRect();"
        + "if(r.width<30||r.height<13||r.height>96)continue;"
        + "if(r.top<0||r.top>window.innerHeight)continue;"
        + "if(e.closest&&e.closest('article,[data-message],textarea'))continue;"
        + "if(inChat(e))continue;"
        + "var text=clean(e.innerText||e.textContent||'');"
        + "if(text.length<2||text.length>70)continue;"
        + "var key=text+'@'+Math.round(r.top);"
        + "if(rowSeen[key])continue;rowSeen[key]=1;"
        + "rowList.push({el:e,text:text,r:r});"
        + "if(menuTexts.length<48)menuTexts.push(text+'@'+Math.round(r.left)+','+Math.round(r.top));}"
        + "var settingsPage=/settings|subscription|billing|account/.test(location.pathname.toLowerCase());"
        + "var hints=0;"
        + "for(var i=0;i<rowList.length;i++){var t=rowList[i].text.toLowerCase();"
        + "if(/^(settings|notifications|appearance|privacy|subscription|billing|account|profile|usage|weekly usage|plan|language|theme|data|security)$/.test(t))hints++;"
        + "if(t==='settings'&&rowList[i].r.top<150)settingsPage=true;}"
        + "if(hints>=4)settingsPage=true;"
        + "if(settingsPage){for(var i=0;i<rowList.length&&settingsTexts.length<48;i++)"
        + "settingsTexts.push(rowList[i].text+'@'+Math.round(rowList[i].r.left)+','+Math.round(rowList[i].r.top));}"
        + "function inOverlay(e,r){"
        + "if(e.closest&&e.closest('[role=menu],[role=dialog],dialog,nav'))return true;"
        + "var n=e;for(var a=0;a<8&&n;a++){try{var pos=getComputedStyle(n).position;"
        + "if(pos==='fixed')return true;"
        + "if(pos==='absolute'){var nr=n.getBoundingClientRect();"
        + "if(nr.width>window.innerWidth*0.7&&nr.top>window.innerHeight*0.2)return true;}}catch(x){}"
        + "n=n.parentElement;}"
        + "/* bottom sheet area: exact menu labels live in lower half */"
        + "return r.top>window.innerHeight*0.3;}"
        + "for(var i=0;i<rowList.length;i++){var e=rowList[i].el,text=rowList[i].text,r=rowList[i].r;"
        + "var low=text.toLowerCase();"
        + "if(black(low))continue;"
        + "if(!/subscription|usage|weekly|billing|\\bplan\\b|settings|account|profile|upgrade/.test(low))continue;"
        + "if(!settingsPage&&!inOverlay(e,r))continue;"
        + "var score=0;"
        + "if(/^(usage|weekly usage)$/.test(low))score+=120;"
        + "else if(/usage|weekly/.test(low))score+=95;"
        + "if(/^subscription$/.test(low))score+=115;"
        + "else if(/subscription|billing/.test(low))score+=90;"
        + "if(/^\\bplan\\b|upgrade/.test(low))score+=80;"
        + "if(low==='settings')score+=settingsPage?-50:110;"
        + "else if(/settings/.test(low))score+=45;"
        + "if(/^(account|profile)$/.test(low))score+=80;"
        + "else if(/account|profile/.test(low))score+=45;"
        + "if(text.length<=28)score+=10;"
        + "cands.push({el:e,tag:'row:'+e.tagName.toLowerCase(),label:text.slice(0,60),href:'',score:score,role:settingsPage?'settings-row':'menu-row'});}"
        + "var pics=document.querySelectorAll('video,canvas,img,[aria-label]');"
        + "for(var i=0;i<pics.length&&!avatarPick;i++){var e=pics[i];"
        + "var r=e.getBoundingClientRect();"
        + "if(r.top<70&&r.left>80&&r.left<window.innerWidth-80&&r.width>=36&&r.width<=90&&r.height>=36&&r.height<=90){"
        + "var aria=clean(e.getAttribute&&e.getAttribute('aria-label')||'');"
        + "if(/back|chats|invite|more|share|react|reply/i.test(aria))continue;"
        + "avatarPick={el:e.parentElement||e,label:'avatar '+(aria||e.tagName.toLowerCase())};}}"
        + "cands.sort(function(a,b){return b.score-a.score;});"
        + "var out=cands.slice(0,8).map(function(c){return {tag:c.tag,label:c.label,href:c.href,score:c.score,role:c.role};});"
        + "function click(pick,stage){var el=pick.el;"
        + "/* climb to the wide row container so the tap lands on the row,"
        + "   not just its narrow text span */"
        + "try{var n=el,bestEl=el;"
        + "for(var a=0;a<6&&n;a++){var nr=n.getBoundingClientRect();"
        + "if(nr.width>=180&&nr.height>=30&&nr.height<=96)bestEl=n;"
        + "if(n.closest&&n.closest('button,a,[role=button],[role=menuitem],li')){bestEl=n.closest('button,a,[role=button],[role=menuitem],li');break;}"
        + "n=n.parentElement;}"
        + "el=bestEl;}catch(x){}"
        + "try{el.scrollIntoView({block:'center'});}catch(x){}"
        + "el.click();"
        + "return JSON.stringify({clicked:true,stage:stage,label:pick.label.slice(0,48),href:pick.href||'',score:pick.score||0,candidates:out,inventory:inv,menuTexts:menuTexts,settingsTexts:settingsTexts});}"
        + "var best=cands.length?cands[0]:null;"
        + "var settingsPick=null;"
        + "for(var i=0;i<cands.length;i++){if(cands[i].label.toLowerCase()==='settings'&&cands[i].score>=100){settingsPick=cands[i];break;}}"
        + "if(settingsPage&&best&&best.score>=80)return click(best,'settings-subrow');"
        + "if(!settingsPage&&settingsPick)return click(settingsPick,'settings-row');"
        + "if(best&&best.score>=100)return click(best,'direct');"
        + "if(STEP<=1&&morePick)return click(morePick,'more-menu');"
        + "if(best&&best.score>=70)return click(best,'menu-row');"
        + "if(settingsPage&&STEP<=4){"
        + "/* usage row may be below the fold on the settings page */"
        + "var sc=null,all=document.querySelectorAll('div,main,section');"
        + "for(var i=0;i<all.length;i++){var e=all[i];"
        + "if(e.scrollHeight>e.clientHeight+120&&e.clientHeight>200){"
        + "if(!sc||e.scrollHeight>sc.scrollHeight)sc=e;}}"
        + "if(sc){sc.scrollTop+=Math.round(sc.clientHeight*0.7);"
        + "return JSON.stringify({clicked:true,stage:'settings-scroll',label:'scroll settings',href:'',score:0,candidates:out,inventory:inv,menuTexts:menuTexts,settingsTexts:settingsTexts});}"
        + "window.scrollBy(0,Math.round(window.innerHeight*0.7));"
        + "return JSON.stringify({clicked:true,stage:'settings-scroll',label:'scroll window',href:'',score:0,candidates:out,inventory:inv,menuTexts:menuTexts,settingsTexts:settingsTexts});}"
        + "if(STEP===3&&morePick)return click(morePick,'more-menu-retry');"
        + "if(STEP>=4&&avatarPick)return click(avatarPick,'avatar');"
        + "if(best&&best.score>=45)return click(best,'menu-candidate');"
        + "if(STEP>=5&&titlePick)return click(titlePick,'title-pill');"
        + "return JSON.stringify({clicked:false,candidates:out,inventory:inv,menuTexts:menuTexts,settingsTexts:settingsTexts});"
        + "}catch(e){return JSON.stringify({clicked:false,candidates:[],inventory:[],error:String(e&&e.message||e)});}})()";
    }

    // ---------- v18 session probe ----------
    // Diagnostics-first manual probe (TEAM-CHAT-DESIGN §1): discover ->
    // create -> rename -> save/leave/reopen/verify -> charter (only
    // into a verified session) -> same-name collision. Live checklist
    // overlay in this slot + persisted state for About. Diagnostics
    // get candidate controls + redacted URL path shapes only — never
    // chat content, never full session URLs.
    private boolean probeActive = false;
    private boolean setupForTeam = false; // v25 lazy auto-setup mode
    private String probeName = "znodeTest";
    private long probeRunId = 0L;
    private JSONObject probeState = null;
    private LinearLayout probeOverlay;
    private LinearLayout probeStepsBox;
    private TextView probeTitleView;
    private Button probeCancelBtn;
    private Button probeBackBtn;
    private String probeBeforeUrl = "";
    private java.util.Set<String> probeBeforeHrefs = new java.util.HashSet<>();
    private int probeBeforeMainLen = 0;
    private String probeSavedUrl = "";
    private String probeSecondUrl = "";
    private boolean probeVerified = false;
    private boolean probeRenameOk = false;
    private int probeDiscoverWaits = 0;
    // v22 staged probe exploration, ordered from the real v21
    // inventory: session title pill -> bottom More -> Back to main.
    private String probeOriginalUrl = "";
    private int probeExploreStage = 0;
    private int probeExplorePhase = 0; // 0 title, 1 More, 2 back-main, 3 chats-open
    private final java.util.Set<String> probeTriedMenus =
        new java.util.HashSet<>();
    private Runnable probeEnsureCallback = null;
    private boolean probeEnsureForCreate = false;
    private int probeCreateTarget = 1; // 1 = first session, 2 = collision twin
    private String probeCollisionNote = "";
    private String probeBaseline = "";
    private String probeLastSuffix = "";
    private ReplyExtractor.Snapshot probeBaseSnap =
        new ReplyExtractor.Snapshot();
    private String probeLastClean = "";
    private final ReplyExtractor.CompletionTracker probeCompletion =
        new ReplyExtractor.CompletionTracker(3);
    private long probeSentAt = 0L;
    private static final String PROBE_MESSAGE =
        "[znode probe] Reply with one line: probe ok";

    private interface ProbeCallback { void run(JSONObject o); }

    private void evalJson(String js, ProbeCallback cb) {
        if (web == null) { cb.run(null); return; }
        try {
            web.evaluateJavascript(js, value -> {
                if (destroyed) return;
                cb.run(parseJsJson(value));
            });
        } catch (Throwable e) {
            cb.run(null);
        }
    }

    private void startProbeFlow() {
        if (probeActive) { showProbeOverlay(); return; }
        // v30: probe must not hijack a team round / usage-nav.
        // Write an honest not-started state so About does not sit
        // on "running" and block reruns for 10 minutes.
        if (teamActive || usageNavActive) {
            try {
                JSONObject req0 = ProbeStore.readJson(
                    ProbeStore.requestFile(this, slotNumber()));
                String name0 = req0 == null ? "znodeTest"
                    : req0.optString("name", "znodeTest");
                long run0 = req0 == null
                    ? System.currentTimeMillis()
                    : req0.optLong("runId", System.currentTimeMillis());
                JSONObject st = ProbeStore.newState(
                    slotNumber(), name0, run0);
                st.put("finished", System.currentTimeMillis());
                st.put("summary", teamActive
                    ? "not started: team message in progress"
                    : "not started: usage check in progress");
                ProbeStore.writeJson(
                    ProbeStore.stateFile(this, slotNumber()), st);
                ProbeStore.requestFile(this, slotNumber()).delete();
            } catch (Throwable ignored) { }
            TopToast.show(this, "Slot is busy — probe not started. "
                + "Rerun it from About when this finishes.", true);
            return;
        }
        JSONObject req = ProbeStore.readJson(
            ProbeStore.requestFile(this, slotNumber()));
        if (req == null) {
            TopToast.show(this, "No probe request found. Start it from "
                + "About > Probe: team session.", true);
            return;
        }
        probeName = req.optString("name", "znodeTest").trim();
        if (probeName.isEmpty()) probeName = "znodeTest";
        if (probeName.length() > 40) probeName = probeName.substring(0, 40);
        probeRunId = req.optLong("runId", System.currentTimeMillis());
        probeState = ProbeStore.newState(slotNumber(), probeName, probeRunId);
        probeActive = true;
        probeVerified = false;
        probeRenameOk = false;
        probeSavedUrl = "";
        probeSecondUrl = "";
        probeCollisionNote = "";
        probeDiscoverWaits = 0;
        probeOriginalUrl = "";
        probeExploreStage = 0;
        probeExplorePhase = 0;
        probeTriedMenus.clear();
        probeCreateTarget = 1;
        Diagnostics.log("probe start slot" + slotNumber()
            + " name='" + probeName + "'");
        buildProbeOverlay();
        updateProbeUi();
        TopToast.show(this, "Probe running for " + myName()
            + " — please don't tap the page.", true);
        handler.postDelayed(this::probeDiscover, 1800);
    }

    private void buildProbeOverlay() {
        if (probeOverlay != null && probeOverlay.getParent() == webHolder) {
            probeOverlay.setVisibility(View.VISIBLE);
            probeOverlay.bringToFront();
            return;
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(Theme.SURFACE);
        bg.setStroke(dp(1), Theme.ACCENT);
        card.setBackground(bg);
        card.setElevation(dp(8));

        probeTitleView = new TextView(this);
        probeTitleView.setTextColor(Theme.TEXT);
        probeTitleView.setTextSize(16);
        probeTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(probeTitleView);

        TextView note = new TextView(this);
        note.setText("Diagnostics-first test. It creates a test session; "
            + "the probe message is sent only after the saved link is "
            + "verified. Don't tap the page while it runs.");
        note.setTextColor(Theme.MUTED);
        note.setTextSize(12);
        note.setLineSpacing(0, 1.25f);
        note.setPadding(0, dp(3), 0, dp(8));
        card.addView(note);

        probeStepsBox = new LinearLayout(this);
        probeStepsBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(probeStepsBox);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(10), 0, 0);
        probeCancelBtn = probeButton("Cancel probe", v -> cancelProbe());
        buttons.addView(probeCancelBtn);
        buttons.addView(probeButton("Hide", v -> {
            if (probeOverlay != null) probeOverlay.setVisibility(View.GONE);
            TopToast.show(this, "Probe checklist hidden — ⋮ menu > "
                + "Probe checklist brings it back.", true);
        }));
        probeBackBtn = probeButton("Back to About", v -> {
            if (probeActive) cancelProbe();
            openAbout();
        });
        buttons.addView(probeBackBtn);
        card.addView(buttons);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        lp.setMargins(dp(10), dp(10), dp(10), dp(10));
        probeOverlay = card;
        webHolder.addView(card, lp);
        card.bringToFront();
    }

    private Button probeButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Theme.TEXT);
        b.setTextSize(13);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(11));
        bg.setColor(Theme.INPUT);
        bg.setStroke(dp(1), Theme.BORDER);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void showProbeOverlay() {
        if (probeState == null) {
            probeState = ProbeStore.readJson(
                ProbeStore.stateFile(this, slotNumber()));
        }
        if (probeState == null) {
            TopToast.show(this, "No probe run yet for this slot. Start "
                + "one from About > Probe: team session.", true);
            return;
        }
        buildProbeOverlay();
        updateProbeUi();
    }

    private void updateProbeUi() {
        if (probeState == null) return;
        ProbeStore.writeJson(ProbeStore.stateFile(this, slotNumber()), probeState);
        if (probeOverlay == null || probeStepsBox == null) return;
        probeTitleView.setText((setupForTeam
            ? "Setting up team session — \"" : "Probe: team session — \"")
            + probeName
            + "\" (slot " + slotNumber() + ")");
        probeStepsBox.removeAllViews();
        org.json.JSONArray steps = probeState.optJSONArray("steps");
        if (steps != null) {
            for (int i = 0; i < steps.length(); i++) {
                JSONObject s = steps.optJSONObject(i);
                if (s == null) continue;
                String status = s.optString("status", "pending");
                TextView row = new TextView(this);
                String detail = s.optString("detail", "");
                row.setText(ProbeStore.icon(status) + "  "
                    + s.optString("label")
                    + ("running".equals(status) ? "  …" : "")
                    + (detail.isEmpty() ? "" : "\n     " + detail));
                row.setTextSize(13);
                row.setLineSpacing(0, 1.25f);
                row.setPadding(0, dp(3), 0, dp(3));
                row.setTextColor("ok".equals(status) ? Theme.TEXT
                    : "running".equals(status) ? Theme.ACCENT_LIGHT
                    : "failed".equals(status) ? Theme.TEXT
                    : "partial".equals(status) ? Theme.TEXT
                    : Theme.MUTED);
                if ("running".equals(status) || "failed".equals(status)
                        || "partial".equals(status)) {
                    row.setTypeface(Typeface.DEFAULT_BOLD);
                }
                probeStepsBox.addView(row);
            }
        }
        if (probeCancelBtn != null) {
            probeCancelBtn.setVisibility(probeActive ? View.VISIBLE : View.GONE);
        }
        probeOverlay.bringToFront();
    }

    private void probeStep(String key, String status, String detail) {
        if (probeState == null) return;
        ProbeStore.setStep(probeState, key, status, detail);
        Diagnostics.log("probe slot" + slotNumber() + " step=" + key
            + " status=" + status
            + (detail == null || detail.isEmpty() ? "" : " " + detail));
        updateProbeUi();
    }

    private void probeSkipFrom(String[] keys, String reason) {
        for (String k : keys) {
            if ("pending".equals(ProbeStore.stepStatus(probeState, k))) {
                probeStep(k, "skipped", reason);
            }
        }
    }

    private void finishProbe(String summary) {
        probeActive = false;
        try {
            if (probeState != null) {
                probeState.put("finished", System.currentTimeMillis());
                probeState.put("summary", summary);
            }
        } catch (Throwable ignored) { }
        try {
            ProbeStore.requestFile(this, slotNumber()).delete();
        } catch (Throwable ignored) { }
        Diagnostics.log("probe slot" + slotNumber() + " finished: " + summary);
        updateProbeUi();
        TopToast.show(this, "Probe finished: " + summary
            + " — copy the log from About > Diagnostics.", true);
    }

    private void cancelProbe() {
        if (!probeActive) return;
        String[] keys = ProbeStore.STEP_KEYS;
        for (String k : keys) {
            String st = ProbeStore.stepStatus(probeState, k);
            if ("running".equals(st)) probeStep(k, "failed", "cancelled by you");
            else if ("pending".equals(st)) probeStep(k, "skipped", "cancelled");
        }
        if (setupForTeam) {
            finishTeamSetupFailed("cancelled by you");
            return;
        }
        finishProbe("cancelled");
    }

    private void openAbout() {
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("openTab", "about");
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    /** Redacted URL shape for diagnostics: ids become {id}, query
     *  values are dropped. Full URLs stay in app-private files only. */
    static String pathShape(String url) {
        if (url == null || url.isEmpty()) return "(none)";
        try {
            Uri u = Uri.parse(url);
            StringBuilder sb = new StringBuilder();
            sb.append(u.getHost() == null ? "?" : u.getHost());
            java.util.List<String> segs = u.getPathSegments();
            if (segs == null || segs.isEmpty()) sb.append("/");
            else {
                for (String seg : segs) {
                    sb.append("/");
                    boolean idLike = seg.matches("[0-9]+")
                        || seg.matches("[0-9a-fA-F-]{16,}")
                        || (seg.length() >= 12
                            && seg.matches(".*[0-9].*")
                            && seg.matches("[A-Za-z0-9_-]+"));
                    sb.append(idLike ? "{id}" : seg);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "(unparseable)";
        }
    }

    private static String normalizeUrl(String url) {
        if (url == null) return "";
        try {
            Uri u = Uri.parse(url);
            String path = u.getPath() == null ? "" : u.getPath();
            while (path.length() > 1 && path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            return (u.getScheme() == null ? "https" : u.getScheme())
                + "://" + (u.getHost() == null ? "" : u.getHost()) + path;
        } catch (Throwable t) {
            return url;
        }
    }

    private static boolean isGenericUrl(String url) {
        try {
            java.util.List<String> segs = Uri.parse(url).getPathSegments();
            if (segs == null || segs.isEmpty()) return true;
            if (segs.size() == 1) {
                String s = segs.get(0).toLowerCase(Locale.ROOT);
                return s.equals("chat") || s.equals("chats")
                    || s.equals("new") || s.equals("home")
                    || s.equals("session") || s.equals("sessions");
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private java.util.Set<String> hrefSet(JSONObject snap) {
        java.util.Set<String> out = new java.util.HashSet<>();
        org.json.JSONArray links = snap == null ? null
            : snap.optJSONArray("links");
        if (links != null) {
            for (int i = 0; i < links.length(); i++) {
                String h = links.optString(i, "");
                if (!h.isEmpty()) out.add(normalizeUrl(h));
            }
        }
        return out;
    }

    // ---- probe step 1: deep discover (v21) ----
    // v20 evidence: candidates=0 on the thread page — the create
    // control is icon-only / inside the hamburger drawer. v21 logs a
    // bounded inventory of ALL clickable controls, then staged
    // exploration: click likely menu/hamburger candidates one at a
    // time, rescan after each for create controls + session links.
    // Blacklist: never logout/delete/send/share/settings.

    private void probeDiscover() {
        if (!probeActive || destroyed) return;
        probeStep("discover", "running", "scanning page controls");
        evalJson(probeInventoryJs(), o -> {
            if (!probeActive) return;
            if (o == null) {
                probeDiscoverFailed("no result from page");
                return;
            }
            boolean composer = o.optBoolean("composer", false);
            boolean login = o.optBoolean("login", false);
            if (login && !composer) {
                probeStep("discover", "failed",
                    "login needed in this slot — log in, then rerun probe");
                probeSkipFrom(new String[]{"create", "rename", "verify",
                    "charter", "collision"}, "login needed");
                if (setupForTeam) {
                    finishTeamSetupFailed("login needed in this slot");
                } else {
                    finishProbe("login needed");
                }
                return;
            }
            if (!composer && probeDiscoverWaits < 12) {
                probeDiscoverWaits++;
                probeStep("discover", "running",
                    "waiting for chat page (" + probeDiscoverWaits + ")");
                handler.postDelayed(this::probeDiscover, 2500);
                return;
            }
            probeBeforeUrl = o.optString("url", "");
            probeOriginalUrl = probeBeforeUrl;
            probeBeforeHrefs = hrefSet(o);
            probeBeforeMainLen = o.optInt("mainLen", 0);
            logProbeInventory("initial", o);
            logProbeCandidates("initial", o);
            int best = o.optInt("bestScore", 0);
            Diagnostics.log("probe slot" + slotNumber() + " discover url="
                + pathShape(probeBeforeUrl)
                + " composer=" + composer
                + " composerLen=" + o.optInt("composerLen", 0)
                + " mainLen=" + probeBeforeMainLen
                + " sessionLinks=" + probeBeforeHrefs.size()
                + " bestScore=" + best);
            if (best >= 55) {
                probeStep("discover", "ok",
                    "create control visible, best score " + best
                    + ", url " + pathShape(probeBeforeUrl));
                probeCreate(1);
                return;
            }
            probeStep("discover", "running",
                "no create control on page — trying title pill, More, "
                + "Back to main chat, then Chats list");
            probeExploreStage = 0;
            probeExplorePhase = 0;
            probeTriedMenus.clear();
            probeEnsureForCreate = false;
            probeEnsureCallback = null;
            probeExploreNext(o);
        });
    }

    private void probeDiscoverFailed(String reason) {
        probeStep("discover", "failed", reason
            + " — fallback: create the session manually once, open it, "
            + "then ⋮ Link this session to a team…");
        probeSkipFrom(new String[]{"create", "rename", "verify",
            "charter", "collision"}, "no create control");
        restoreProbeOriginal();
        if (setupForTeam) {
            finishTeamSetupFailed(reason);
        } else {
            finishProbe("no create control found");
        }
    }

    private void restoreProbeOriginal() {
        try {
            if (web != null && !probeOriginalUrl.isEmpty()
                    && !TeamLinkStore.normalize(web.getUrl())
                        .equals(TeamLinkStore.normalize(probeOriginalUrl))
                    && TeamLinkStore.isSessionUrl(probeOriginalUrl)) {
                Diagnostics.log("probe slot" + slotNumber()
                    + " restoring original session path="
                    + pathShape(probeOriginalUrl));
                suppressRestoreSaveUntil =
                    System.currentTimeMillis() + 10000;
                web.loadUrl(probeOriginalUrl);
            }
        } catch (Throwable ignored) { }
    }

    /** Bounded inventory log: tag/text/aria/rect/svg per control.
     *  Control labels only (<=24 chars, chat bubbles excluded) —
     *  never chat content. */
    private void logProbeInventory(String stage, JSONObject o) {
        org.json.JSONArray controls = o == null ? null
            : o.optJSONArray("controls");
        int n = controls == null ? 0 : controls.length();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            JSONObject c = controls.optJSONObject(i);
            if (c == null) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(c.optString("tag"));
            String text = c.optString("text");
            String aria = c.optString("aria");
            if (!text.isEmpty()) sb.append(":'").append(truncate(text, 24)).append("'");
            if (!aria.isEmpty()) sb.append(" aria:'").append(truncate(aria, 24)).append("'");
            sb.append(" ").append(c.optInt("w")).append("x").append(c.optInt("h"))
              .append("@").append(c.optInt("x")).append(",").append(c.optInt("y"));
            if (c.optBoolean("svg")) sb.append(" svg");
            String href = c.optString("href");
            if (!href.isEmpty()) sb.append(" href=").append(href);
            if (c.optInt("menuScore") > 0) {
                sb.append(" menu=").append(c.optInt("menuScore"));
            }
            if (!c.optString("role").isEmpty()) {
                sb.append(" role=").append(c.optString("role"));
            }
            if (c.optBoolean("bottomNav")) sb.append(" bottomNav");
        }
        String line = "probe slot" + slotNumber() + " inventory stage="
            + stage + " controls=" + n + " [" + sb + "]";
        // Split long inventories so no evidence is truncated away.
        int chunk = 900;
        for (int i = 0; i < line.length(); i += chunk) {
            Diagnostics.log(line.substring(i,
                Math.min(line.length(), i + chunk))
                + (i + chunk < line.length() ? " …" : ""));
        }
    }

    private void logProbeCandidates(String stage, JSONObject o) {
        org.json.JSONArray cands = o == null ? null
            : o.optJSONArray("candidates");
        StringBuilder sb = new StringBuilder();
        if (cands != null) {
            for (int i = 0; i < cands.length(); i++) {
                JSONObject c = cands.optJSONObject(i);
                if (c == null) continue;
                if (sb.length() > 0) sb.append("; ");
                sb.append(c.optString("tag")).append(":'")
                  .append(truncate(c.optString("text").isEmpty()
                      ? c.optString("aria") : c.optString("text"), 32))
                  .append("' score=").append(c.optInt("score"))
                  .append(" @").append(c.optInt("x")).append(",")
                  .append(c.optInt("y"));
                if (c.optBoolean("bottomNav")) sb.append(" bottomNav");
            }
        }
        Diagnostics.log("probe slot" + slotNumber()
            + " candidates stage=" + stage + " bestScore="
            + (o == null ? 0 : o.optInt("bestScore", 0))
            + " [" + sb + "]");
    }

    private String menuKey(JSONObject c) {
        return c.optString("tag") + "|" + c.optString("aria") + "|"
            + c.optString("text") + "|" + c.optInt("x") + ","
            + c.optInt("y");
    }

    /** v22 deterministic staged exploration from the real inventory:
     *  0 session title pill, 1 bottom More, 2 Back to main chat,
     *  3 main-page "Chats … Open" chat-list button (v24, from the
     *  v23 after-back-main inventory). Starting on main skips
     *  missing phases and lands on chats-open.
     *  Bottom-nav Chat/Feed/Ideas/Goals/Library are never targets;
     *  More is the sole bottom-nav exception, matched exactly. */
    private void probeExploreNext(JSONObject inventory) {
        if (!probeActive || destroyed) return;
        String[] phaseNames = {"title-pill", "more-menu", "back-main",
            "chats-open"};
        String[] phaseRoles = {"title-pill", "more", "back-main",
            "chats-open"};
        if (probeExplorePhase >= phaseNames.length) {
            if (probeEnsureForCreate && probeEnsureCallback != null) {
                Runnable cb = probeEnsureCallback;
                probeEnsureCallback = null;
                probeEnsureForCreate = false;
                cb.run();
                return;
            }
            probeDiscoverFailed("title-pill/More/Back-to-main/Chats-list "
                + "exploration found no create control (stages="
                + probeExploreStage + ")");
            return;
        }
        final int phase = probeExplorePhase;
        final String stageName = phaseNames[phase];
        org.json.JSONArray controls = inventory == null ? null
            : inventory.optJSONArray("controls");
        JSONObject pick = null;
        if (controls != null) {
            for (int i = 0; i < controls.length(); i++) {
                JSONObject c = controls.optJSONObject(i);
                if (c != null && phaseRoles[phase].equals(c.optString("role"))
                        && !probeTriedMenus.contains(menuKey(c))) {
                    pick = c;
                    break;
                }
            }
        }
        if (pick == null) {
            Diagnostics.log("probe slot" + slotNumber()
                + " explore stage=" + stageName
                + " target=missing candidatesBest="
                + (inventory == null ? 0
                    : inventory.optInt("bestScore", 0)));
            probeExplorePhase++;
            probeExploreNext(inventory);
            return;
        }
        probeExploreStage++;
        probeTriedMenus.add(menuKey(pick));
        String pickLabel = pick.optString("aria").isEmpty()
            ? pick.optString("text") : pick.optString("aria");
        probeStep("discover", "running",
            "exploring " + stageName + ": "
            + truncate(pickLabel, 28)
            + " @" + pick.optInt("x") + "," + pick.optInt("y"));
        Diagnostics.log("probe slot" + slotNumber()
            + " explore stage=" + stageName + " target='"
            + truncate(pickLabel, 40) + "' role="
            + pick.optString("role") + " menuScore="
            + pick.optInt("menuScore") + " @"
            + pick.optInt("x") + "," + pick.optInt("y"));
        evalJson(probeClickControlJs(pick), clicked -> {
            if (!probeActive) return;
            String action = clicked == null ? "none"
                : clicked.optString("action", "none");
            Diagnostics.log("probe slot" + slotNumber()
                + " explore stage=" + stageName + " click=" + action
                + " label='" + truncate(clicked == null ? ""
                    : clicked.optString("label", ""), 40)
                + "' score=" + (clicked == null ? 0
                    : clicked.optInt("score", 0))
                + " role=" + (clicked == null ? ""
                    : clicked.optString("role", "")));
            handler.postDelayed(() -> evalJson(probeInventoryJs(), o -> {
                if (!probeActive) return;
                if (o == null) {
                    probeExplorePhase++;
                    probeExploreNext(null);
                    return;
                }
                logProbeInventory("after-" + stageName, o);
                logProbeCandidates("after-" + stageName, o);
                int best = o.optInt("bestScore", 0);
                int links = hrefSet(o).size();
                Diagnostics.log("probe slot" + slotNumber()
                    + " explore stage=" + stageName
                    + " rescan bestScore=" + best
                    + " sessionLinks=" + links
                    + " url=" + pathShape(o.optString("url", "")));
                if (best >= 55) {
                    if (probeEnsureForCreate
                            && probeEnsureCallback != null) {
                        Runnable cb = probeEnsureCallback;
                        probeEnsureCallback = null;
                        probeEnsureForCreate = false;
                        cb.run();
                        return;
                    }
                    probeStep("discover", "ok",
                        "create control found after " + stageName
                        + " (score " + best + ")");
                    probeCreate(1);
                    return;
                }
                if (phase < 2) {
                    // Close this drawer/menu before the next stage so
                    // targets are matched on the restored page.
                    evalJson(probeCloseDrawerJs(), closed -> {
                        if (!probeActive) return;
                        Diagnostics.log("probe slot" + slotNumber()
                            + " explore stage=" + stageName
                            + " close=" + (closed == null ? "none"
                                : closed.optString("action", "none"))
                            + " label='" + truncate(closed == null ? ""
                                : closed.optString("label", ""), 32)
                            + "'");
                        handler.postDelayed(
                            () -> evalJson(probeInventoryJs(), o2 -> {
                                if (!probeActive) return;
                                logProbeInventory(
                                    "after-close-" + stageName, o2);
                                logProbeCandidates(
                                    "after-close-" + stageName, o2);
                                probeExplorePhase++;
                                probeExploreNext(o2);
                            }), 900);
                    });
                } else {
                    probeExplorePhase++;
                    probeExploreNext(o);
                }
            }), 1800);
        });
    }

    /** Make the create control visible (reopen drawer if needed),
     *  then run cb. Used for the collision twin, where the drawer
     *  has closed again after the first creation. */
    private void probeEnsureCreateVisible(Runnable cb) {
        evalJson(probeInventoryJs(), o -> {
            if (!probeActive) return;
            if (o != null && o.optInt("bestScore", 0) >= 55) {
                cb.run();
                return;
            }
            logProbeInventory("ensure-create", o);
            logProbeCandidates("ensure-create", o);
            probeExploreStage = 0;
            probeExplorePhase = 0;
            probeTriedMenus.clear();
            probeEnsureForCreate = true;
            probeEnsureCallback = cb;
            probeExploreNext(o);
        });
    }

    // ---- probe step 2 (+ collision twin): create ----

    private void probeCreate(int target) {
        if (!probeActive || destroyed) return;
        probeCreateTarget = target;
        if (target == 1) probeStep("create", "running", "tapping best candidate");
        else probeStep("collision", "running", "creating second same-name session");
        // Drawer may have closed (collision twin): reopen if needed.
        probeEnsureCreateVisible(() -> probeCreateNow(target));
    }

    private void probeCreateNow(int target) {
        if (!probeActive || destroyed) return;
        // Snapshot the "before" state for this creation.
        evalJson(probeSnapshotJs(), before -> {
            if (!probeActive) return;
            final String beforeUrl = before == null ? probeBeforeUrl
                : before.optString("url", probeBeforeUrl);
            final java.util.Set<String> beforeHrefs = before == null
                ? probeBeforeHrefs : hrefSet(before);
            final int beforeMain = before == null ? probeBeforeMainLen
                : before.optInt("mainLen", 0);
            evalJson(probeClickCreateJs(), clicked -> {
                if (!probeActive) return;
                String action = clicked == null ? "none"
                    : clicked.optString("action", "none");
                Diagnostics.log("probe slot" + slotNumber() + " create"
                    + target + " click=" + action
                    + " label='" + truncate(clicked == null ? ""
                        : clicked.optString("label", ""), 40) + "'"
                    + " score=" + (clicked == null ? 0
                        : clicked.optInt("score", 0)));
                if (!"clicked".equals(action)) {
                    probeCreateFailed(target,
                        "create control vanished before tap");
                    return;
                }
                handler.postDelayed(
                    () -> probePollCreated(target, beforeUrl, beforeHrefs,
                        beforeMain, 0), 1600);
            });
        });
    }

    private void probePollCreated(int target, String beforeUrl,
                                  java.util.Set<String> beforeHrefs,
                                  int beforeMain, int polls) {
        if (!probeActive || destroyed) return;
        evalJson(probeSnapshotJs(), snap -> {
            if (!probeActive) return;
            if (snap == null) {
                if (polls < 14) {
                    handler.postDelayed(() -> probePollCreated(target,
                        beforeUrl, beforeHrefs, beforeMain, polls + 1), 1600);
                } else probeCreateFailed(target, "page stopped responding");
                return;
            }
            String url = snap.optString("url", "");
            boolean urlChanged = !normalizeUrl(url)
                .equals(normalizeUrl(beforeUrl));
            java.util.Set<String> nowHrefs = hrefSet(snap);
            java.util.Set<String> newHrefs =
                new java.util.HashSet<>(nowHrefs);
            newHrefs.removeAll(beforeHrefs);
            boolean composer = snap.optBoolean("composer", false);
            int composerLen = snap.optInt("composerLen", -1);
            int mainLen = snap.optInt("mainLen", 0);
            boolean fresh = composer && composerLen == 0
                && (mainLen < 2500
                    || (beforeMain > 0 && mainLen < beforeMain * 0.6));
            boolean login = snap.optBoolean("login", false);
            if (login && !composer) {
                probeCreateFailed(target, "login needed in this slot");
                return;
            }
            boolean done = urlChanged || !newHrefs.isEmpty() || fresh;
            if (!done && polls < 14) {
                handler.postDelayed(() -> probePollCreated(target, beforeUrl,
                    beforeHrefs, beforeMain, polls + 1), 1600);
                return;
            }
            if (!done && !(composer && composerLen == 0 && mainLen < 1500)) {
                Diagnostics.log("probe slot" + slotNumber() + " create"
                    + target + " timeout url=" + pathShape(url)
                    + " urlChanged=" + urlChanged + " newLinks="
                    + newHrefs.size() + " composer=" + composer
                    + " composerLen=" + composerLen + " mainLen=" + mainLen);
                probeCreateFailed(target,
                    "tapped create but no fresh session appeared "
                    + "(url " + pathShape(url) + ")");
                return;
            }
            // Settle once, then take the final snapshot as evidence.
            handler.postDelayed(() -> evalJson(probeSnapshotJs(), fin -> {
                if (!probeActive) return;
                JSONObject s = fin == null ? snap : fin;
                String fUrl = s.optString("url", url);
                java.util.Set<String> fNew = hrefSet(s);
                fNew.removeAll(beforeHrefs);
                String newLink = fNew.isEmpty() ? ""
                    : fNew.iterator().next();
                Diagnostics.log("probe slot" + slotNumber() + " create"
                    + target + " ok url=" + pathShape(fUrl)
                    + " urlChanged=" + !normalizeUrl(fUrl)
                        .equals(normalizeUrl(beforeUrl))
                    + " newLinks=" + fNew.size()
                    + (newLink.isEmpty() ? ""
                        : " newLink=" + pathShape(newLink))
                    + " composer=" + s.optBoolean("composer", false)
                    + " composerLen=" + s.optInt("composerLen", -1)
                    + " mainLen=" + s.optInt("mainLen", 0)
                    + " nameLinks=" + s.optInt("nameCount", 0));
                String candidate = pickSavedCandidate(fUrl, beforeUrl,
                    newLink, s);
                if (target == 1) {
                    probeSavedUrl = candidate;
                    probeStep("create", "ok",
                        "fresh session, url " + pathShape(fUrl)
                        + (newLink.isEmpty() ? ""
                            : ", new list entry " + pathShape(newLink)));
                    if (setupForTeam) {
                        // Rename best-effort, then charter+message.
                        probeRename(true, result -> setupProceedToSend());
                    } else {
                        probeRename(true, result -> probeVerify());
                    }
                } else {
                    probeSecondUrl = candidate;
                    probeCollisionNote = "second session created ("
                        + pathShape(fUrl) + ")";
                    probeRename(false, result -> {
                        probeCollisionNote += "; twin rename: " + result;
                        probeCollisionReopen();
                    });
                }
            }), 1500);
        });
    }

    private String pickSavedCandidate(String currentUrl, String beforeUrl,
                                      String newLink, JSONObject snap) {
        if (!normalizeUrl(currentUrl).equals(normalizeUrl(beforeUrl))
                && !isGenericUrl(currentUrl)) {
            return currentUrl;
        }
        if (newLink != null && !newLink.isEmpty()) return newLink;
        org.json.JSONArray nameLinks = snap == null ? null
            : snap.optJSONArray("nameLinks");
        if (nameLinks != null && nameLinks.length() > 0) {
            String h = nameLinks.optString(0, "");
            if (!h.isEmpty()) return h;
        }
        return currentUrl;
    }

    private void probeCreateFailed(int target, String reason) {
        if (target == 1 && setupForTeam) {
            probeStep("create", "failed", reason);
            probeSkipFrom(new String[]{"rename", "verify", "charter",
                "collision"}, "create failed");
            finishTeamSetupFailed(reason);
            return;
        }
        if (target == 1) {
            probeStep("create", "failed", reason
                + " — fallback: manual session + link flow");
            probeSkipFrom(new String[]{"rename", "verify", "charter",
                "collision"}, "create failed");
            finishProbe("create failed");
        } else {
            probeStep("collision", "skipped",
                "second session could not be created: " + reason
                + " (first link still rechecked)");
            probeCollisionReopen();
        }
    }

    // ---- probe step 3: rename (best effort, fallback = saved link) ----

    private interface RenameCallback { void run(String result); }

    private void probeRename(boolean updateStep, RenameCallback cb) {
        if (!probeActive) return;
        if (updateStep) {
            probeStep("rename", "running", "looking for rename UI");
        }
        probeRenameAttempt(0, updateStep, cb);
    }

    private void probeRenameAttempt(int stage, boolean updateStep,
                                    RenameCallback cb) {
        if (!probeActive || destroyed) return;
        // v25 stages 4-6: chat-list drawer -> first (newest) row's
        // 'More thread actions' -> rename/edit menu row. Best
        // effort only; failure keeps link identity, never blocks.
        String js = stage == 0 ? probeRenameDirectJs()
            : stage == 1 ? probeOpenMenuJs()
            : stage == 2 ? probeRenameDirectJs()
            : stage == 3 ? probeTitleClickJs()
            : stage == 4 ? probeOpenChatsDrawerJs()
            : stage == 5 ? probeRowActionsJs()
            : probeRenameDirectJs();
        evalJson(js, o -> {
            if (!probeActive) return;
            String action = o == null ? "none" : o.optString("action", "none");
            Diagnostics.log("probe slot" + slotNumber() + " rename stage="
                + stage + " action=" + action
                + " label='" + truncate(o == null ? ""
                    : o.optString("label", ""), 40) + "'"
                + (o != null && !o.optString("menu", "").isEmpty()
                    ? " menuItems=" + truncate(o.optString("menu"), 300)
                    : ""));
            if ("none".equals(action)) {
                if (stage < 6) {
                    handler.postDelayed(
                        () -> probeRenameAttempt(stage + 1, updateStep, cb),
                        700);
                } else {
                    renameDone(updateStep, false,
                        "no rename UI found — fallback: identify by "
                        + "saved link only", cb);
                }
                return;
            }
            if (("drawer-open".equals(action)
                    || "row-menu".equals(action)) && stage < 6) {
                String menu = o == null ? "" : o.optString("menu", "");
                if (!menu.isEmpty()) {
                    Diagnostics.log("probe slot" + slotNumber()
                        + " rename menuItems=" + truncate(menu, 300));
                }
                handler.postDelayed(
                    () -> probeRenameAttempt(stage + 1, updateStep, cb),
                    1400);
                return;
            }
            // Something was clicked: give the UI a moment, then look
            // for a rename input (dialog / inline title input).
            handler.postDelayed(() -> evalJson(probeRenameInputJs(), in -> {
                if (!probeActive) return;
                String inAction = in == null ? "none"
                    : in.optString("action", "none");
                Diagnostics.log("probe slot" + slotNumber()
                    + " rename stage=" + stage + " input=" + inAction
                    + " via=" + (in == null ? "" : in.optString("via", "")));
                if (!"set".equals(inAction)) {
                    evalJson(probeEscapeJs(), esc -> {
                        if (!probeActive) return;
                        if (stage < 6) {
                            handler.postDelayed(() -> probeRenameAttempt(
                                stage + 1, updateStep, cb), 700);
                        } else {
                            renameDone(updateStep, false,
                                "rename control found but no input "
                                + "appeared — fallback: saved link only", cb);
                        }
                    });
                    return;
                }
                String via = in.optString("via", "input");
                handler.postDelayed(() -> evalJson(probeSnapshotJs(), snap -> {
                    if (!probeActive) return;
                    boolean named = snap != null
                        && (snap.optInt("nameCount", 0) > 0
                            || snap.optBoolean("titleMatch", false));
                    Diagnostics.log("probe slot" + slotNumber()
                        + " rename verify named=" + named
                        + " nameLinks=" + (snap == null ? 0
                            : snap.optInt("nameCount", 0))
                        + " titleMatch=" + (snap != null
                            && snap.optBoolean("titleMatch", false)));
                    if (named) {
                        renameDone(updateStep, true,
                            "renamed via " + via + " (stage " + stage + ")", cb);
                    } else if (stage < 6) {
                        handler.postDelayed(() -> probeRenameAttempt(
                            stage + 1, updateStep, cb), 700);
                    } else {
                        renameDone(updateStep, false,
                            "rename input set via " + via
                            + " but name not seen — fallback: saved link", cb);
                    }
                }), 1800);
            }), 1300);
        });
    }

    private void renameDone(boolean updateStep, boolean ok, String detail,
                            RenameCallback cb) {
        if (updateStep) {
            probeRenameOk = ok;
            probeStep("rename", ok ? "ok" : "failed", detail);
        }
        cb.run(detail);
    }

    // ---- probe step 4: save link, leave, reopen, verify ----

    /** If a team already exists with the probe name, adopt the
     *  probe-created session as its dedicated linked session. */
    private void linkProbeSessionToTeam() {
        try {
            if (!TeamLinkStore.isSessionUrl(probeSavedUrl)) return;
            TeamStore teams = new TeamStore(this);
            org.json.JSONArray arr = teams.teams();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.optJSONObject(i);
                if (t != null && probeName.equalsIgnoreCase(
                        t.optString("name", "").trim())) {
                    JSONObject link = new JSONObject();
                    link.put("teamId", t.optString("id"));
                    link.put("slot", slotNumber());
                    link.put("url", probeSavedUrl);
                    link.put("name", probeName);
                    link.put("source", "probe");
                    link.put("ts", System.currentTimeMillis());
                    link.put("charterSent", false);
                    TeamLinkStore.put(this, link);
                    Diagnostics.log("team-link probe team=" + probeName
                        + " slot" + slotNumber() + " path="
                        + pathShape(probeSavedUrl));
                    return;
                }
            }
        } catch (Throwable ignored) { }
    }

    private void probeVerify() {
        if (!probeActive || destroyed) return;
        probeStep("verify", "running",
            "saving link " + pathShape(probeSavedUrl) + ", leaving, reopening");
        try {
            JSONObject link = new JSONObject();
            link.put("slot", slotNumber());
            link.put("name", probeName);
            link.put("url", probeSavedUrl);
            link.put("renameOk", probeRenameOk);
            link.put("runId", probeRunId);
            link.put("ts", System.currentTimeMillis());
            ProbeStore.writeJson(ProbeStore.linkFile(this, slotNumber()), link);
            linkProbeSessionToTeam();
        } catch (Throwable ignored) { }
        if (isGenericUrl(probeSavedUrl)) {
            probeVerified = false;
            probeStep("verify", "failed",
                "saved link is generic (" + pathShape(probeSavedUrl)
                + ") — session identity cannot be proven, so nothing "
                + "will be sent into it");
            probeSkipFrom(new String[]{"charter", "collision"},
                "session not verified");
            finishProbe("session link not verifiable");
            return;
        }
        // Navigate away to Muse home, then reopen the saved link.
        web.loadUrl(HOME);
        handler.postDelayed(() -> {
            if (!probeActive || destroyed || web == null) return;
            Diagnostics.log("probe slot" + slotNumber()
                + " verify navigated-away url=" + pathShape(web.getUrl()));
            web.loadUrl(probeSavedUrl);
            handler.postDelayed(() -> probePollVerify(0), 2200);
        }, 4500);
    }

    private void probePollVerify(int polls) {
        if (!probeActive || destroyed) return;
        evalJson(probeSnapshotJs(), snap -> {
            if (!probeActive) return;
            String url = snap == null ? "" : snap.optString("url", "");
            boolean urlMatch = normalizeUrl(url)
                .equals(normalizeUrl(probeSavedUrl));
            boolean composer = snap != null
                && snap.optBoolean("composer", false);
            if ((!urlMatch || !composer) && polls < 12) {
                handler.postDelayed(() -> probePollVerify(polls + 1), 1700);
                return;
            }
            boolean named = snap != null
                && (snap.optInt("nameCount", 0) > 0
                    || snap.optBoolean("titleMatch", false));
            Diagnostics.log("probe slot" + slotNumber() + " verify reopen"
                + " url=" + pathShape(url) + " urlMatch=" + urlMatch
                + " composer=" + composer + " named=" + named
                + " renameOk=" + probeRenameOk);
            if (urlMatch && composer) {
                probeVerified = true;
                probeStep("verify", "ok",
                    "reopened saved link " + pathShape(probeSavedUrl)
                    + (probeRenameOk
                        ? (named ? ", name visible" : ", name not visible")
                        : ", identity by link (no rename)"));
                probeCharter();
            } else {
                probeVerified = false;
                probeStep("verify", "failed",
                    "reopen did not match saved link (landed on "
                    + pathShape(url) + ") — will not send");
                probeSkipFrom(new String[]{"charter", "collision"},
                    "session not verified");
                finishProbe("verify failed");
            }
        });
    }

    // ---- probe step 5: charter round-trip (verified session only) ----

    private void probeCharter() {
        if (!probeActive || destroyed) return;
        if (!probeVerified) {
            // Hard rule: never send into an unverified session.
            probeStep("charter", "skipped", "session not verified");
            probeSkipFrom(new String[]{"collision"}, "session not verified");
            finishProbe("not verified, nothing sent");
            return;
        }
        probeStep("charter", "running", "sending probe message");
        evalJson(probeSnapshotJs(), snap -> {
            if (!probeActive) return;
            int composerLen = snap == null ? -1
                : snap.optInt("composerLen", -1);
            if (composerLen > 0) {
                probeStep("charter", "failed",
                    "composer already has text — not overwriting it");
                probeSkipFrom(new String[]{"collision"}, "charter not sent");
                finishProbe("composer not empty");
                return;
            }
            web.evaluateJavascript(POLL_JS, value -> {
                if (!probeActive || destroyed) return;
                JSONObject state = parseJsJson(value);
                probeBaseline = state == null ? ""
                    : state.optString("text", "");
                probeBaseSnap = snapshotOf(state, probeBaseline);
                probeLastClean = "";
                probeCompletion.reset();
                // v36: probe reply via ReplyExtractor (new messages only).
                teamMessage = PROBE_MESSAGE;
                String js = SEND_JS.replace("__MSG__",
                    JSONObject.quote(PROBE_MESSAGE));
                web.evaluateJavascript(js, sendValue -> {
                    if (!probeActive || destroyed) return;
                    String result = unquoteJs(sendValue);
                    Diagnostics.log("probe slot" + slotNumber()
                        + " charter send=" + result);
                    if (!"OK".equals(result)) {
                        probeStep("charter", "failed",
                            "could not send (" + result + ")");
                        probeSkipFrom(new String[]{"collision"},
                            "charter not sent");
                        finishProbe("charter send failed");
                        return;
                    }
                    probeSentAt = System.currentTimeMillis();
                    probeCompletion.reset();
                    probeLastSuffix = "";
                    handler.postDelayed(this::probePollReply, 3000);
                });
            });
        });
    }

    private void probePollReply() {
        if (!probeActive || destroyed) return;
        long elapsed = System.currentTimeMillis() - probeSentAt;
        web.evaluateJavascript(POLL_JS, value -> {
            if (!probeActive || destroyed) return;
            JSONObject state = parseJsJson(value);
            if (state == null) {
                if (elapsed > 180000L) probeCharterTimeout("");
                else handler.postDelayed(this::probePollReply, 2500);
                return;
            }
            String text = state.optString("text", "");
            ReplyExtractor.Snapshot snap = snapshotOf(state, text);
            ReplyExtractor.Result ex = ReplyExtractor.extract(
                probeBaseSnap, snap, PROBE_MESSAGE);
            String cleaned = ex.clean;
            // v37: approval/logged-out/limit/history text is
            // never a probe reply (incl. timeout partial).
            if (teamStateFailReason(
                    ReplyExtractor.classify(snap, ex)) == null
                    && !ex.rejectReason.startsWith("history-")) {
                probeLastClean = cleaned;
            }
            boolean looksDone = probeCompletion.feed(snap, ex)
                && elapsed > 9000 && cleaned.length() > 2;
            if (looksDone) {
                probeCharterDone(cleaned, false);
                return;
            }
            if (elapsed > 180000L) {
                probeCharterTimeout(cleaned);
                return;
            }
            handler.postDelayed(this::probePollReply, 2200);
        });
    }

    private void probeCharterTimeout(String partial) {
        if (partial != null && partial.length() > 10) {
            probeCharterDone(partial, true);
        } else {
            probeStep("charter", "failed",
                "no reply extracted within 3 min — open the slot to "
                + "check manually");
            probeSkipFrom(new String[]{"collision"}, "charter failed");
            finishProbe("charter timeout");
        }
    }

    private void probeCharterDone(String reply, boolean partial) {
        boolean probeOk = reply.toLowerCase(Locale.ROOT).contains("probe ok");
        // Metadata only in the log — never the reply text itself.
        Diagnostics.log("probe slot" + slotNumber() + " charter reply"
            + " chars=" + reply.length() + " probeOk=" + probeOk
            + " partial=" + partial);
        // v31: a timeout-collected reply, or one without the
        // 'probe ok' marker, is partial \u2014 not a clean ok.
        probeStep("charter",
            probeOk && !partial ? "ok" : "partial",
            "reply received (" + reply.length() + " chars, 'probe ok' "
            + (probeOk ? "seen" : "not seen")
            + (partial ? ", after timeout \u2014 may be partial" : "")
            + ")");
        // The session URL may only become concrete after first message;
        // refresh the saved link if it changed to a distinct URL.
        evalJson(probeSnapshotJs(), snap -> {
            if (!probeActive) return;
            if (snap != null) {
                String url = snap.optString("url", "");
                Diagnostics.log("probe slot" + slotNumber()
                    + " charter markerPresent="
                    + snap.optBoolean("marker", false)
                    + " url=" + pathShape(url));
                if (!normalizeUrl(url).equals(normalizeUrl(probeSavedUrl))
                        && !isGenericUrl(url)) {
                    probeSavedUrl = url;
                    try {
                        JSONObject link = new JSONObject();
                        link.put("slot", slotNumber());
                        link.put("name", probeName);
                        link.put("url", probeSavedUrl);
                        link.put("renameOk", probeRenameOk);
                        link.put("runId", probeRunId);
                        link.put("ts", System.currentTimeMillis());
                        ProbeStore.writeJson(
                            ProbeStore.linkFile(this, slotNumber()), link);
                    } catch (Throwable ignored) { }
                    // v25: team link saved as /thread/new must mature
                    // to the concrete id too (was the v24 bug).
                    linkProbeSessionToTeam();
                    Diagnostics.log("team-link matured team=" + probeName
                        + " slot" + slotNumber()
                        + " -> " + pathShape(probeSavedUrl));
                }
            }
            probeCreate(2);
        });
    }

    // ---- probe step 6: collision reopen ----

    private void probeCollisionReopen() {
        if (!probeActive || destroyed || web == null) return;
        String current = ProbeStore.stepStatus(probeState, "collision");
        if (!"skipped".equals(current)) {
            probeStep("collision", "running",
                probeCollisionNote + "; reopening first saved link");
        }
        web.loadUrl(HOME);
        handler.postDelayed(() -> {
            if (!probeActive || destroyed || web == null) return;
            web.loadUrl(probeSavedUrl);
            handler.postDelayed(() -> probePollCollision(0), 2200);
        }, 4500);
    }

    private void probePollCollision(int polls) {
        if (!probeActive || destroyed) return;
        evalJson(probeSnapshotJs(), snap -> {
            if (!probeActive) return;
            String url = snap == null ? "" : snap.optString("url", "");
            boolean urlMatch = normalizeUrl(url)
                .equals(normalizeUrl(probeSavedUrl));
            boolean composer = snap != null
                && snap.optBoolean("composer", false);
            if ((!urlMatch || !composer) && polls < 12) {
                handler.postDelayed(() -> probePollCollision(polls + 1), 1700);
                return;
            }
            boolean marker = snap != null && snap.optBoolean("marker", false);
            boolean twinDistinct = probeSecondUrl.isEmpty()
                || !normalizeUrl(probeSecondUrl)
                    .equals(normalizeUrl(probeSavedUrl));
            Diagnostics.log("probe slot" + slotNumber() + " collision"
                + " reopened=" + pathShape(url) + " urlMatch=" + urlMatch
                + " markerPresent=" + marker
                + " twin=" + pathShape(probeSecondUrl)
                + " twinDistinct=" + twinDistinct);
            String current = ProbeStore.stepStatus(probeState, "collision");
            if (urlMatch && marker && twinDistinct) {
                if (!"skipped".equals(current)) {
                    probeStep("collision", "ok",
                        probeCollisionNote
                        + "; saved link reopened the first session "
                        + "(probe marker present), not the name twin");
                }
                // v31: earlier steps may have failed/been skipped
                // (e.g. rename) even when collision passes \u2014
                // only claim all-done when every step is ok.
                boolean allOk = true;
                for (String k : ProbeStore.STEP_KEYS) {
                    if (!"ok".equals(
                            ProbeStore.stepStatus(probeState, k))) {
                        allOk = false;
                        break;
                    }
                }
                finishProbe(allOk
                    ? "all steps ok \u2014 see checklist"
                    : "finished with failed/skipped/partial steps "
                        + "\u2014 see checklist");
            } else if (urlMatch && twinDistinct) {
                if (!"skipped".equals(current)) {
                    probeStep("collision", "failed",
                        probeCollisionNote
                        + "; link reopened but probe marker not seen — "
                        + "identity by URL only");
                }
                finishProbe("collision marker not seen");
            } else {
                if (!"skipped".equals(current)) {
                    probeStep("collision", "failed",
                        probeCollisionNote
                        + "; reopen landed on " + pathShape(url)
                        + " — saved-link identity NOT proven");
                }
                finishProbe("collision check failed");
            }
        });
    }

    // ---- probe JS (candidate discovery / snapshot / rename) ----

    private String probeCommonJs() {
        return "var ZNAME=" + JSONObject.quote(probeName) + ";"
            + "var ZAGENT=" + JSONObject.quote(myName()) + ";"
            + COMPOSER_JS
            + "function zClean(t){return String(t||'').replace(/\\s+/g,' ').trim();}"
            + "function zLabel(e){return zClean((e.innerText||e.textContent||'')+' '"
            + "+(e.getAttribute&&e.getAttribute('aria-label')||'')+' '"
            + "+(e.title||'')+' '+(e.getAttribute&&e.getAttribute('data-testid')||''));}"
            + "function zVis(e){var r=e.getBoundingClientRect();"
            + "return r.width>0&&r.height>0&&r.bottom>0&&r.top<window.innerHeight+400;}"
            + "function zInChat(e){var n=e;for(var i=0;i<6&&n;i++){"
            + "var c=String((n.className&&n.className.baseVal!==undefined?n.className.baseVal:n.className)||'').toLowerCase();"
            + "if(/message|bubble|markdown|prose|composer|editor/.test(c))return true;"
            + "n=n.parentElement;}return false;}"
            + "function zPath(e){try{return e.href?new URL(e.href,location.href).pathname:'';}catch(x){return '';}}"
            + "function zBottomNav(e,text,aria,r){"
            + "var path=zPath(e).toLowerCase();"
            + "var lab=(text+' '+aria).toLowerCase().trim();"
            + "if(path==='/'||path==='/feed'||path==='/ideas'||path==='/goals'"
            + "||path.indexOf('/library')===0)return true;"
            + "if(/^(chat|chat, new messages|feed|ideas|goals|library|more)$/.test(aria.toLowerCase()))return true;"
            + "if(r.top>window.innerHeight*0.82&&e.closest&&e.closest('nav,footer'))return true;"
            + "return false;}"
            + "function zBlackAction(label){return /log ?out|sign ?out|delete|remove|deactivate|\breact\b|\breply\b|more options|share|download|attach|upload|voice|microphone|dictate|gift|invite|send message/.test(label);}"
            + "function zRole(e,text,aria,r){"
            + "var lab=(text+' '+aria).toLowerCase().trim();"
            + "if(aria.toLowerCase()==='back to main chat'||text.toLowerCase()==='back to main chat')return 'back-main';"
            + "if(r.top<70&&r.left<90&&/\\bchats\\b/.test(lab)&&/(open|unread|all chats|chat list)/.test(lab))return 'chats-open';"
            + "if((aria.toLowerCase()==='more'||text.toLowerCase()==='more')"
            + "&&r.top>window.innerHeight*0.82)return 'more';"
            + "if(e.tagName==='BUTTON'&&r.top<70&&r.left>40&&r.width>120"
            + "&&r.height>=24&&r.height<=64&&text.length>2&&!zBlackAction(lab)"
            + "&&!/^(chat|feed|ideas|goals|library|more|settings)$/.test(text.toLowerCase()))return 'title-pill';"
            + "if(zBottomNav(e,text,aria,r))return 'bottom-nav';"
            + "return '';}"
            + "function zCandidates(){"
            + "var els=document.querySelectorAll('button,a,[role=\"button\"],[aria-label]');"
            + "var out=[];"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "var aria=zClean(e.getAttribute&&e.getAttribute('aria-label')||'');"
            + "if(text.length>40&&aria.length===0)continue;"
            + "var r=e.getBoundingClientRect();"
            + "if(zBottomNav(e,text,aria,r))continue;"
            + "var label=zLabel(e).toLowerCase();"
            + "if(zBlackAction(label))continue;"
            + "if(/delete|remove|settings|sign out|log out|upgrade|subscribe/.test(label))continue;"
            + "if(/^(chat|chat, new messages|feed|ideas|goals|library|more)$/.test(aria.toLowerCase()))continue;"
            + "var score=0;var exact=['new chat','new session','new conversation',"
            + "'new side chat','create side chat','start side chat','new thread',"
            + "'start new chat','start new session','create new chat','create session'];"
            + "if(exact.indexOf(text.toLowerCase())>=0||exact.indexOf(aria.toLowerCase())>=0)score=100;"
            + "else if(/new\\s+(side\\s+)?(chat|session|conversation|thread)/.test(label))score=95;"
            + "else if(/(create|start)\\s+(a\\s+)?(side\\s+)?(chat|session|conversation|thread)/.test(label))score=90;"
            + "else if(/side chat/.test(label)&&/(\\+|create|new|start)/.test(label))score=85;"
            + "else if(text==='+'||text==='\\uFF0B'||aria==='+'||aria==='\\uFF0B'){"
            + "if(r.width<=64&&r.height<=64)score=70;}"
            + "else if(/compose|new message(?!s)|start chat|create chat/.test(label))score=75;"
            + "else if(/^\\+\\s*new/.test(label))score=72;"
            + "else if(text.toLowerCase()==='new'&&r.top<window.innerHeight*0.82)score=55;"
            + "var href=e.href||'';"
            + "if(score>0&&/\\/new(\\/|$|\\?)/.test(href))score+=10;"
            + "if(score<=0)continue;"
            + "out.push({el:e,tag:e.tagName.toLowerCase(),text:text.slice(0,40),"
            + "aria:aria.slice(0,40),w:Math.round(r.width),h:Math.round(r.height),"
            + "x:Math.round(r.left),y:Math.round(r.top),score:score});}"
            + "out.sort(function(a,b){return b.score-a.score;});return out;}"
            + "function zLinks(){"
            + "var nav={'settings':1,'feed':1,'goals':1,'ideas':1,'library':1,"
            + "'tasks':1,'login':1,'signup':1,'profile':1,'account':1,'spaces':1};"
            + "var links=[],nameLinks=[],seen={};"
            + "var as=document.querySelectorAll('a[href]');"
            + "for(var i=0;i<as.length&&links.length<80;i++){var a=as[i];"
            + "var href=a.href||'';"
            + "if(href.indexOf(location.origin)!==0)continue;"
            + "var path=href.slice(location.origin.length).split('?')[0];"
            + "var segs=path.split('/').filter(function(s){return s.length>0;});"
            + "if(segs.length===0||nav[segs[0].toLowerCase()])continue;"
            + "var t=zClean(a.innerText||a.textContent||'');"
            + "if(t===ZNAME&&nameLinks.indexOf(href)<0)nameLinks.push(href);"
            + "var last=segs[segs.length-1];"
            + "var idLike=/^[0-9a-fA-F-]{16,}$/.test(last)"
            + "||(last.length>=12&&/[0-9]/.test(last)&&/^[A-Za-z0-9_-]+$/.test(last));"
            + "var chatSeg=false;"
            + "for(var q=0;q<segs.length;q++){"
            + "if(/^(chat|chats|session|sessions|c|conversation|thread)$/i.test(segs[q]))chatSeg=true;}"
            + "if(!chatSeg&&!idLike)continue;"
            + "if(seen[href])continue;seen[href]=1;links.push(href);}"
            + "return {links:links,nameLinks:nameLinks};}"
            + "function zSnapshot(){"
            + "var comp=jmComposer();"
            + "var main=document.querySelector('main')||document.body;"
            + "var mainText=main?(main.innerText||''):'';"
            + "var bodyText=document.body?(document.body.innerText||''):'';"
            + "var head=bodyText.slice(0,2500).toLowerCase();"
            + "var L=zLinks();"
            + "var compLen=-1;"
            + "if(comp){compLen=comp.isContentEditable"
            + "?zClean(comp.innerText||'').length"
            + ":String(comp.value||'').trim().length;}"
            + "return {url:location.href,composer:!!comp,composerLen:compLen,"
            + "mainLen:mainText.length,"
            + "login:!comp&&/(log in|sign in|create account|continue with)/.test(head),"
            + "links:L.links,nameLinks:L.nameLinks,nameCount:L.nameLinks.length,"
            + "titleMatch:document.title.indexOf(ZNAME)>=0,"
            + "marker:bodyText.indexOf('[znode probe]')>=0};}";
    }

    /** v21: inventory ALL clickable controls + scored menu
     *  candidates + create candidates + snapshot, in one scan. */
    private String probeInventoryJs() {
        return "(function(){try{" + probeCommonJs()
            + "function zShape(h){try{var u=new URL(h,location.href);"
            + "return u.pathname.split('/').map(function(seg){"
            + "return seg.length>14||/^[0-9a-f-]{16,}$/i.test(seg)?':id':seg;}"
            + ").join('/');}catch(e){return '';}}"
            + "function zBlack(label){return zBlackAction(label)||/settings/.test(label);}"
            + "var els=document.querySelectorAll('button,a,[role=\"button\"],[role=\"menuitem\"],[role=\"tab\"],[aria-label]');"
            + "var controls=[];var seen={};"
            + "for(var i=0;i<els.length&&controls.length<60;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "var r=e.getBoundingClientRect();"
            + "if(r.width<10||r.height<10||r.width>460||r.height>110)continue;"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "var aria=zClean(e.getAttribute&&e.getAttribute('aria-label')||'');"
            + "var title=zClean(e.title||'');"
            + "var label=(text+' '+aria+' '+title).toLowerCase();"
            + "var key=e.tagName+'|'+aria+'|'+text.slice(0,24)+'|'"
            + "+Math.round(r.left)+','+Math.round(r.top);"
            + "if(seen[key])continue;seen[key]=1;"
            + "var svg=!!(e.querySelector&&e.querySelector('svg,img'));"
            + "var role=zRole(e,text,aria,r);"
            + "var bottomNav=zBottomNav(e,text,aria,r);"
            + "var menuScore=0;"
            + "if(role==='title-pill')menuScore=100;"
            + "else if(role==='more')menuScore=90;"
            + "else if(role==='back-main')menuScore=80;"
            + "else if(role==='chats-open')menuScore=85;"
            + "else if(!zBlack(label)&&!bottomNav"
            + "&&/\\b(menu|chats|sessions|history|sidebar|navigation|all chats|chat list)\\b/.test(label))menuScore=70;"
            + "controls.push({tag:e.tagName.toLowerCase(),"
            + "text:text.slice(0,24),aria:aria.slice(0,32),"
            + "title:title.slice(0,24),"
            + "w:Math.round(r.width),h:Math.round(r.height),"
            + "x:Math.round(r.left),y:Math.round(r.top),svg:svg,"
            + "href:e.href?zShape(e.href):'',menuScore:menuScore,"
            + "role:role,bottomNav:bottomNav});}"
            + "var menus=controls.filter(function(c){return c.menuScore>0;})"
            + ".sort(function(a,b){return b.menuScore-a.menuScore;}).slice(0,8);"
            + "var cands=zCandidates();"
            + "if(cands.length>0){window.__znodeProbeCreate=cands[0].el;}"
            + "var snap=zSnapshot();"
            + "snap.controls=controls;snap.menus=menus;"
            + "snap.candidates=cands.slice(0,12).map(function(c){"
            + "return {tag:c.tag,text:c.text,aria:c.aria,w:c.w,h:c.h,"
            + "x:c.x,y:c.y,score:c.score,bottomNav:false};});"
            + "snap.bestScore=cands.length>0?cands[0].score:0;"
            + "return JSON.stringify(snap);"
            + "}catch(e){return JSON.stringify({error:String(e)});}})()";
    }

    /** Click the control matching a previously inventoried
     *  descriptor (tag + aria/text + approx position). Blacklisted
     *  labels are never clicked, whatever the descriptor says. */
    private String probeClickControlJs(JSONObject desc) {
        String descJson = desc == null ? "{}" : desc.toString();
        return "(function(){try{" + probeCommonJs()
            + "var d=" + descJson + ";"
            + "var els=document.querySelectorAll('button,a,[role=\"button\"],[role=\"menuitem\"],[role=\"tab\"],[aria-label]');"
            + "var best=null,bestScore=-1;"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "var aria=zClean(e.getAttribute&&e.getAttribute('aria-label')||'');"
            + "var label=(text+' '+aria).toLowerCase();"
            + "if(zBlackAction(label)||/settings/.test(label))continue;"
            + "var r=e.getBoundingClientRect();"
            + "var role=zRole(e,text,aria,r);"
            + "if(zBottomNav(e,text,aria,r)&&d.role!=='more')continue;"
            + "if(d.role&&role!==d.role)continue;"
            + "var score=0;"
            + "if(d.role&&role===d.role)score+=60;"
            + "if(e.tagName.toLowerCase()===d.tag)score+=10;"
            + "if(d.aria&&aria===d.aria)score+=50;"
            + "if(d.text&&text.slice(0,24)===d.text)score+=40;"
            + "if(Math.abs(r.left-d.x)<26&&Math.abs(r.top-d.y)<26)score+=40;"
            + "if(score>bestScore){bestScore=score;best=e;}}"
            + "if(!best||bestScore<40)return JSON.stringify({action:'none'});"
            + "try{best.scrollIntoView({block:'center'});}catch(x){}"
            + "best.click();"
            + "var br=best.getBoundingClientRect();"
            + "return JSON.stringify({action:'clicked',"
            + "label:zLabel(best).slice(0,40),score:bestScore,"
            + "role:zRole(best,zClean(best.innerText||best.textContent||''),"
            + "zClean(best.getAttribute&&best.getAttribute('aria-label')||''),br)});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeDiscoverJs() {
        return "(function(){try{" + probeCommonJs()
            + "var cands=zCandidates();"
            + "if(cands.length>0){window.__znodeProbeCreate=cands[0].el;}"
            + "var snap=zSnapshot();"
            + "snap.candidates=cands.slice(0,12).map(function(c){"
            + "return {tag:c.tag,text:c.text,aria:c.aria,w:c.w,h:c.h,"
            + "x:c.x,y:c.y,score:c.score};});"
            + "snap.bestScore=cands.length>0?cands[0].score:0;"
            + "return JSON.stringify(snap);"
            + "}catch(e){return JSON.stringify({error:String(e)});}})()";
    }

    private String probeSnapshotJs() {
        return "(function(){try{" + probeCommonJs()
            + "return JSON.stringify(zSnapshot());"
            + "}catch(e){return JSON.stringify({error:String(e)});}})()";
    }

    private String probeClickCreateJs() {
        return "(function(){try{" + probeCommonJs()
            + "var cands=zCandidates();"
            + "var el=window.__znodeProbeCreate;"
            + "var pick=null;"
            + "for(var i=0;i<cands.length;i++){"
            + "if(cands[i].el===el){pick=cands[i];break;}}"
            + "if(!pick&&cands.length>0&&cands[0].score>=55)pick=cands[0];"
            + "if(!pick)return JSON.stringify({action:'none'});"
            + "el=pick.el;"
            + "var r=el.getBoundingClientRect();"
            + "var text=zClean(el.innerText||el.textContent||'');"
            + "var aria=zClean(el.getAttribute&&el.getAttribute('aria-label')||'');"
            + "if(zBottomNav(el,text,aria,r)||zBlackAction((text+' '+aria).toLowerCase()))"
            + "return JSON.stringify({action:'none'});"
            + "try{el.scrollIntoView({block:'center'});}catch(x){}"
            + "el.click();"
            + "return JSON.stringify({action:'clicked',"
            + "label:(pick.text||pick.aria||zLabel(el)).slice(0,40),"
            + "score:pick.score});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    /** Close an open drawer/menu between probe stages. Escape first,
     *  then an explicit close/dismiss control or backdrop. Never
     *  Back-to-main, bottom nav, or message actions. */
    private String probeCloseDrawerJs() {
        return "(function(){try{" + probeCommonJs()
            + "document.dispatchEvent(new KeyboardEvent('keydown',"
            + "{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));"
            + "var els=document.querySelectorAll('button,a,[role=\"button\"],"
            + "[role=\"menuitem\"],[aria-label]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "var aria=zClean(e.getAttribute&&e.getAttribute('aria-label')||'');"
            + "var r=e.getBoundingClientRect();"
            + "if(zBottomNav(e,text,aria,r))continue;"
            + "var lab=(text+' '+aria).toLowerCase();"
            + "if(/^(close|dismiss|close menu|close drawer)$/.test(aria.toLowerCase())"
            + "||/^(close|dismiss)$/.test(text.toLowerCase())"
            + "||text==='\\u00D7'||text==='\\u2715'){"
            + "e.click();return JSON.stringify({action:'close-click',"
            + "label:(aria||text).slice(0,32)});}}"
            + "var backs=document.querySelectorAll('[class*=backdrop],"
            + "[class*=overlay],[class*=scrim],[data-testid*=backdrop]');"
            + "for(var j=0;j<backs.length;j++){var b=backs[j];"
            + "var br=b.getBoundingClientRect();"
            + "if(br.width>window.innerWidth*0.5"
            + "&&br.height>window.innerHeight*0.5){"
            + "b.click();return JSON.stringify({action:'backdrop-click',"
            + "label:'backdrop'});}}"
            + "return JSON.stringify({action:'escape',label:'Escape'});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeRenameDirectJs() {
        return "(function(){try{" + probeCommonJs()
            + "var els=document.querySelectorAll('button,a,[role=\"button\"],[role=\"menuitem\"],[aria-label]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "var label=zLabel(e);var low=label.toLowerCase();"
            + "if(label.length>48)continue;"
            + "if(/delete|remove|share|archive/.test(low))continue;"
            + "if(/\\brename\\b/.test(low)"
            + "||/edit\\s+(title|session|chat|name)/.test(low)){"
            + "var r=e.getBoundingClientRect();"
            + "var inMenu=e.getAttribute('role')==='menuitem'"
            + "||!!(e.closest&&e.closest('[role=\"menu\"],[role=\"dialog\"],dialog'));"
            + "var nearCurrent=false;var n=e;"
            + "for(var a=0;a<5&&n;a++){"
            + "var link=n.querySelector?n.querySelector('a[href]'):null;"
            + "if(link&&(link.href===location.href"
            + "||zClean(link.innerText||'')===ZNAME)){nearCurrent=true;break;}"
            + "n=n.parentElement;}"
            + "if(!inMenu&&!nearCurrent&&r.top>=190)continue;"
            + "try{e.scrollIntoView({block:'center'});}catch(x){}"
            + "e.click();"
            + "return JSON.stringify({action:'clicked',label:label.slice(0,40)});}}"
            // v25: menu items may be plain text rows (div/span/li),
            // not buttons — inventory them and click rename rows.
            + "var rows=document.querySelectorAll('div,span,li,[role=menuitem]');"
            + "var menu=[],seen={};"
            + "for(var i=0;i<rows.length;i++){var e=rows[i];"
            + "if(!zVis(e)||zInChat(e))continue;"
            + "if(e.children&&e.children.length>3)continue;"
            + "var t=zClean(e.innerText||e.textContent||'');"
            + "if(t.length<2||t.length>40)continue;"
            + "var r=e.getBoundingClientRect();"
            + "if(r.height<16||r.height>80||r.width<60)continue;"
            + "if(!seen[t]){seen[t]=1;if(menu.length<24)menu.push(t);}"
            + "var low=t.toLowerCase();"
            + "if(/delete|remove|share|archive|logout/.test(low))continue;"
            + "if(/\\brename\\b/.test(low)"
            + "||/edit\\s+(title|session|chat|name)/.test(low)){"
            + "var c=e.closest?e.closest('button,[role=button],"
            + "[role=menuitem],li'):null;"
            + "(c||e).click();"
            + "return JSON.stringify({action:'clicked',"
            + "label:('row:'+t).slice(0,40),menu:menu.join('|')});}}"
            + "return JSON.stringify({action:'none',"
            + "menu:menu.join('|')});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeOpenMenuJs() {
        return "(function(){try{" + probeCommonJs()
            + "function isMenu(e){var label=zLabel(e);var low=label.toLowerCase();"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "return /more options|more actions|session options|chat options|options menu|\\bmenu\\b/.test(low)"
            + "||text==='\\u22EE'||text==='\\u2026'||text==='...'||text==='\\u2022\\u2022\\u2022';}"
            + "var els=document.querySelectorAll('button,[role=\"button\"],[aria-label]');"
            + "var fallback=null;"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e)||zInChat(e)||!isMenu(e))continue;"
            + "var r=e.getBoundingClientRect();"
            + "var nearCurrent=false;var n=e;"
            + "for(var a=0;a<5&&n;a++){"
            + "var link=n.querySelector?n.querySelector('a[href]'):null;"
            + "if(link&&(link.href===location.href"
            + "||zClean(link.innerText||'')===ZNAME)){nearCurrent=true;break;}"
            + "n=n.parentElement;}"
            + "if(nearCurrent){e.click();"
            + "return JSON.stringify({action:'clicked',label:'row-menu '+zLabel(e).slice(0,32)});}"
            + "if(!fallback&&r.top<170)fallback=e;}"
            + "if(fallback){fallback.click();"
            + "return JSON.stringify({action:'clicked',label:'header-menu '+zLabel(fallback).slice(0,28)});}"
            + "return JSON.stringify({action:'none'});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeTitleClickJs() {
        return "(function(){try{" + probeCommonJs()
            + "var nav={'muse':1,'home':1,'chats':1,'goals':1,'feed':1,"
            + "'settings':1,'library':1,'tasks':1,'ideas':1,'spaces':1};"
            + "var els=document.querySelectorAll('h1,h2,[role=\"heading\"]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(!zVis(e))continue;"
            + "var r=e.getBoundingClientRect();"
            + "if(r.top>220)continue;"
            + "var text=zClean(e.innerText||e.textContent||'');"
            + "if(text.length<1||text.length>60)continue;"
            + "if(nav[text.toLowerCase()])continue;"
            + "if(text===ZAGENT||text===ZNAME)continue;"
            + "var target=e;"
            + "if(e.parentElement&&(e.parentElement.tagName==='BUTTON'"
            + "||e.parentElement.getAttribute('role')==='button'))"
            + "target=e.parentElement;"
            + "target.click();"
            + "return JSON.stringify({action:'clicked',label:'title-click'});}"
            + "return JSON.stringify({action:'none'});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeOpenChatsDrawerJs() {
        return "(function(){try{"
            + "function vis(e){var r=e.getBoundingClientRect();"
            + "return r.width>0&&r.height>0;}"
            + "var els=document.querySelectorAll('button,a,[role=button]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];if(!vis(e))continue;"
            + "var a=(e.getAttribute('aria-label')||'').toLowerCase();"
            + "var r=e.getBoundingClientRect();"
            + "if(a.indexOf('chats')>=0&&a.indexOf('open')>=0){e.click();"
            + "return JSON.stringify({action:'drawer-open',label:a});}"
            + "if(r.top<60&&r.left>=40&&r.width>120&&r.height>=28"
            + "&&r.height<=56&&(e.innerText||'').trim().length>0){"
            + "e.click();return JSON.stringify({action:'drawer-open',"
            + "label:'title-pill'});}}"
            + "return JSON.stringify({action:'none'});"
            + "}catch(e){return JSON.stringify({action:'error'});}})()";
    }

    /** First 'More thread actions' below the New side chat row =
     *  newest session row (the one just created/linked). Also
     *  inventories visible menu texts for diagnostics. */
    private String probeRowActionsJs() {
        return "(function(){try{"
            + "function vis(e){var r=e.getBoundingClientRect();"
            + "return r.width>0&&r.height>0;}"
            + "var els=document.querySelectorAll('button,a,[role=button]');"
            + "var anchorY=0,best=null,bestY=1e9;"
            + "for(var i=0;i<els.length;i++){var e=els[i];if(!vis(e))continue;"
            + "var a=(e.getAttribute('aria-label')||'').toLowerCase();"
            + "if(a.indexOf('new side chat')>=0)"
            + "anchorY=e.getBoundingClientRect().top;}"
            + "for(var i=0;i<els.length;i++){var e=els[i];if(!vis(e))continue;"
            + "var a=(e.getAttribute('aria-label')||'').toLowerCase();"
            + "if(a.indexOf('more thread actions')<0)continue;"
            + "var y=e.getBoundingClientRect().top;"
            + "if(y>anchorY&&y<bestY){bestY=y;best=e;}}"
            + "if(!best)return JSON.stringify({action:'none'});"
            + "best.click();"
            + "return JSON.stringify({action:'row-menu',"
            + "label:'more-thread-actions@'+Math.round(bestY)});"
            + "}catch(e){return JSON.stringify({action:'error'});}})()";
    }

    private String probeRenameInputJs() {
        return "(function(){try{" + probeCommonJs()
            + "var comp=jmComposer();"
            + "var els=document.querySelectorAll('input,textarea,[contenteditable=\"true\"]');"
            + "var pick=null,via='';"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + "if(e===comp||!zVis(e))continue;"
            + "var type=(e.getAttribute('type')||'text').toLowerCase();"
            + "if(type==='password'||type==='email'||type==='search'"
            + "||type==='checkbox'||type==='radio')continue;"
            + "var ph=zClean(e.getAttribute('placeholder')||'').toLowerCase();"
            + "if(/search|message|email|password/.test(ph))continue;"
            + "var r=e.getBoundingClientRect();"
            + "var inDialog=!!(e.closest&&e.closest('[role=\"dialog\"],dialog'));"
            + "var val=e.isContentEditable?zClean(e.innerText||'')"
            + ":String(e.value||'').trim();"
            + "var renamePh=/rename|title|name/.test(ph);"
            + "if(inDialog&&(renamePh||val.length<=60)){pick=e;via='dialog-input';break;}"
            + "if(renamePh){pick=e;via='placeholder-input';break;}"
            + "if(r.top<260&&val.length>0&&val.length<=60&&r.width<window.innerWidth*0.92){"
            + "pick=e;via='inline-title-input';break;}}"
            + "if(!pick)return JSON.stringify({action:'none'});"
            + "pick.focus();"
            + "if(pick.isContentEditable){"
            + "document.execCommand('selectAll',false,null);"
            + "document.execCommand('insertText',false,ZNAME);}"
            + "else{var proto=pick.tagName==='TEXTAREA'"
            + "?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
            + "var setter=Object.getOwnPropertyDescriptor(proto,'value').set;"
            + "setter.call(pick,ZNAME);"
            + "pick.dispatchEvent(new Event('input',{bubbles:true}));"
            + "pick.dispatchEvent(new Event('change',{bubbles:true}));}"
            + "var scope=(pick.closest&&pick.closest('[role=\"dialog\"],dialog'))||document;"
            + "var btns=scope.querySelectorAll('button,[role=\"button\"]');"
            + "for(var j=0;j<btns.length;j++){var b=btns[j];"
            + "if(!zVis(b)||b.disabled)continue;"
            + "var bl=zClean(b.innerText||b.textContent||b.getAttribute('aria-label')||'').toLowerCase();"
            + "if(bl==='save'||bl==='rename'||bl==='confirm'||bl==='done'||bl==='ok'){"
            + "b.click();return JSON.stringify({action:'set',via:via+'+'+bl});}}"
            + "pick.dispatchEvent(new KeyboardEvent('keydown',"
            + "{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
            + "pick.dispatchEvent(new KeyboardEvent('keyup',"
            + "{key:'Enter',code:'Enter',keyCode:13,bubbles:true}));"
            + "return JSON.stringify({action:'set',via:via+'+enter'});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }

    private String probeEscapeJs() {
        return "(function(){try{"
            + "document.dispatchEvent(new KeyboardEvent('keydown',"
            + "{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));"
            + "return JSON.stringify({action:'escape'});"
            + "}catch(e){return JSON.stringify({action:'none'});}})()";
    }


    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
