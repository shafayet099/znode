package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.CheckBox;
import android.view.Window;
import android.view.WindowManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * znode v7 shell — layout ideas from Telegram + Discord mobile, original code:
 *  - Discord-style slim left rail: circular agent avatars, blue pill indicator
 *    on the active agent, Team node button, About/settings at the bottom.
 *  - Home = Telegram-style chat list: header + search, folder tabs
 *    (All / Agents / Team), chat rows with avatar, name, status subtitle,
 *    time + blue badge, dividers, "Add agent" rows, floating action button.
 *  - Team = normal-chat team room (see TeamPage).
 *  - About = settings-style list with profile header.
 * Main process only. All v6 identity/avatar/diagnostics behavior preserved.
 */
public class MainActivity extends Activity implements TeamPage.Host {
    // NOT final (v46): refreshed in onCreate so a theme change +
    // recreate in the same process never paints stale colours.
    static int BG = Theme.BG;
    static int CARD = Theme.CARD;
    static int MUTED = Theme.MUTED;

    private SlotStore store;
    private TeamStore teamStore;
    private TeamPage teamPage;

    private LinearLayout railAgents;
    private FrameLayout railAbout;
    private FrameLayout railDownloads;
    private ScrollView downloadsPage;
    private LinearLayout downloadsList;
    private final android.os.Handler downloadsHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable downloadsPoll = new Runnable() {
        @Override public void run() {
            if ("downloads".equals(currentTab)) {
                refreshDownloads();
                downloadsHandler.postDelayed(this, 700);
            }
        }
    };
    private String currentTeamId = TeamStore.DEFAULT_TEAM_ID;
    private android.app.Dialog editorDialog;
    private AvatarView editorAvatar;
    private int editorSlot = 0;
    private View rootView;
    private FrameLayout pagesFrame;
    private View homePage;
    private View homeHeader;
    private View homeFolders;
    private ScrollView homeScroll;
    private View fabView;
    private String lastLayoutLog = "";
    private View teamView;
    private ScrollView aboutPage;
    private LinearLayout chatList;
    private EditText searchInput;
    private final TextView[] folderTabs = new TextView[3];
    private String folder = "all"; // all | agents | team
    private String searchQuery = "";
    private String currentTab = "slots";
    // v47 navigation stack (destinations "tab" / "team:<id>") +
    // explicit return target for agent launches + dirty-version
    // rebuild control + search debounce state.
    private NavigationStack navStack = new NavigationStack();
    private String pendingReturnDest = "";
    private String homeSignature = "";
    private String railSignature = "";
    private boolean homeDirty = true;
    private long lastNavMs = -1;
    private final android.os.Handler searchHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingSearch;
    private long lastSearchRunAt = 0;
    private long lastSearchTookMs = -1;
    long lastNavMs() { return lastNavMs; }
    long lastSearchTookMs() { return lastSearchTookMs; }
    String navStackEncoded() { return navStack.encode(); }
    private int gallerySlot = 0;
    private TextView diagnosticsView;
    private android.widget.Switch usageToggle;
    private DownloadBubble downloadBubble;
    private TextView probeStatusView;
    private boolean usageToggleSyncing = false;
    // v29 update check state (manual only).
    private TextView updateDetailView;
    private View updateRowView;
    private boolean updateChecking = false;
    private String updateWatchId = "";
    // v33 developer mode: hidden until version/logo tapped 7x.
    private LinearLayout devSection;
    private android.widget.Switch devToggle;
    private boolean devToggleSyncing = false;
    private int devTapCount = 0;
    private TextView engineDetailView;
    private long devTapLastAt = 0L;

    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Phase6.wrap(base));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Phase6.applyTheme(this);
        Theme.applyWindow(this);
        BG = Theme.BG; CARD = Theme.CARD; MUTED = Theme.MUTED;
        if (savedInstanceState != null) {
            String tab = savedInstanceState.getString("tab");
            if (tab != null) currentTab = tab;
            String tid = savedInstanceState.getString("teamId");
            if (tid != null && !tid.isEmpty()) currentTeamId = tid;
            String f = savedInstanceState.getString("folder");
            if (f != null) folder = f;
            navStack = NavigationStack.decode(
                savedInstanceState.getString("navStack"));
        }
        store = new SlotStore(this);
        teamStore = new TeamStore(this);
        teamPage = new TeamPage(this, store, teamStore, this);
        // v42 Phase 4: SQLite mirror + activity (JSON stays truth).
        new Thread(() -> {
            try {
                DataDb.get(this).syncAll(this);
                DataDb.get(this).logActivity("app_open", "");
            } catch (Throwable ignored) { }
        }).start();

        // v15 shell (home collapse forensic rewrite, see BUILD-LOG):
        // root horizontal [rail fixed | pages weight 1]; each page is a
        // plain vertical LinearLayout (or ScrollView for About) added to
        // the pages FrameLayout with explicit MATCH_PARENT params.
        // No nested frame>column wrappers, no ambiguous params.
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.TOP | Gravity.START);
        if (SakugaUi.on()) root.setBackground(
            new SakugaUi.GridDrawable(this));
        else root.setBackgroundColor(BG);
        rootView = root;

        root.addView(buildRail());

        pagesFrame = new FrameLayout(this);
        pagesFrame.setLayoutParams(new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // v15: pages are NOT all kept in the frame (v12-v14 home
        // collapsed to a centered header on the user's phone while
        // team/about looked fine). showPage() swaps exactly ONE page
        // child into the frame; the FAB overlay stays on top.
        homePage = buildHomePage();
        teamView = teamPage.build();
        aboutPage = buildAboutPage();
        downloadsPage = buildDownloadsPage();

        // FAB overlays the pages frame; visible only on home.
        fabView = buildFab();
        FrameLayout.LayoutParams fabLp =
            new FrameLayout.LayoutParams(dp(56), dp(56));
        fabLp.gravity = Gravity.END | Gravity.BOTTOM;
        fabLp.setMargins(0, 0, dp(16), dp(18));
        pagesFrame.addView(fabView, fabLp);

        root.addView(pagesFrame);
        // v20 floating download bubble over home/team/downloads,
        // above FAB/composer (bottom margin clears both).
        downloadBubble = DownloadBubble.attach(this, pagesFrame, 88,
            new DownloadBubble.Host() {
                @Override public void openDownloadsScreen() {
                    showPage("downloads");
                }
                @Override public void retryDownload(Downloads.Entry e) {
                    MainActivity.this.retryDownload(e);
                }
            });
        setContentView(root, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT));
        // On recreate (theme/font) keep the restored place; the
        // stale intent extra must not yank the user elsewhere.
        if (savedInstanceState == null) handleOpenTab(getIntent());
        else if (teamPage != null) teamPage.setTeam(currentTeamId);
        showPage(currentTab);
        Phase6.refreshShortcuts(this, store, teamStore);
        new android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()
                        && !Phase6.lockDue(this))
                    Phase6.maybeOnboard(this, store, this::addAgent);
            }, 600);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("tab", currentTab);
        outState.putString("teamId", currentTeamId);
        outState.putString("folder", folder);
        outState.putString("navStack", navStack.encode());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOpenTab(intent);
        showPage(currentTab); // v27: actually navigate
    }

    // v57 notification route queued while app lock is due,
    // replayed after unlock instead of dropped.
    private int pendingRouteSlot = 0;
    private String pendingRouteUrl = "";
    private String pendingRouteTeam = "";

    private void handleOpenTab(Intent intent) {
        if (intent == null) return;
        Phase6.clearBadge(this);
        int openSlot = intent.getIntExtra("openSlot", 0);
        String openUrl = intent.getStringExtra("openUrl");
        if (openSlot >= 1 && openSlot <= SlotStore.SLOT_COUNT) {
            intent.removeExtra("openSlot");
            intent.removeExtra("openUrl");
            if (Phase6.lockDue(this)) {
                pendingRouteSlot = openSlot;
                pendingRouteUrl = openUrl == null ? "" : openUrl;
                String t = intent.getStringExtra("openTeamId");
                pendingRouteTeam = t == null ? "" : t;
                Diagnostics.log("muse-web route queued code=lock");
            } else {
                final int os = openSlot;
                final String ou = openUrl;
                final String ot = intent.getStringExtra("openTeamId");
                new android.os.Handler(
                        android.os.Looper.getMainLooper())
                    .postDelayed(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (ou != null
                                && TeamLinkStore.isSessionUrl(ou)) {
                            if (ot != null && !ot.isEmpty()
                                    && teamStore.teamExists(ot)) {
                                currentTeamId = ot;
                                currentTab = "team";
                                teamPage.setTeam(ot);
                            }
                            openLinkedSession(os, ou);
                        } else openSlot(os, null);
                    }, 350);
            }
        }
        String openTeamId = intent.getStringExtra("openTeamId");
        if (openTeamId != null && !openTeamId.isEmpty()
                && teamStore != null && teamStore.teamExists(openTeamId)) {
            intent.removeExtra("openTeamId");
            currentTeamId = openTeamId;
            currentTab = "team";
            if (teamPage != null) teamPage.setTeam(currentTeamId);
        }
        int profileSlot = intent.getIntExtra("openProfile", 0);
        if (profileSlot >= 1 && profileSlot <= SlotStore.SLOT_COUNT
                && !Phase6.lockDue(this)) {
            intent.removeExtra("openProfile");
            final int ps = profileSlot;
            new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showProfileEditor(ps);
                    }
                }, 350);
        }
        String tab = intent.getStringExtra("openTab");
        if (tab != null && (tab.equals("slots") || tab.equals("team")
                || tab.equals("downloads") || tab.equals("about"))) {
            currentTab = tab;
        }
        if ("team".equals(tab)) {
            // Returning from a slot during a team job: reopen THAT team.
            try {
                JSONObject job = teamStore.pendingJob();
                if (job != null && job.optString("teamId", "").length() > 0) {
                    currentTeamId = job.optString("teamId");
                }
            } catch (Throwable ignored) { }
            if (teamPage != null) teamPage.setTeam(currentTeamId);
        }
    }

    private FrameLayout.LayoutParams pageParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private View buildFab() {
        FrameLayout fab = new FrameLayout(this);
        ImageView fabIcon = Icons.view(this, R.drawable.ic_plus,
            SakugaUi.on() ? Theme.SAKUGA_INK : Theme.ON_SOFT, 26);
        FrameLayout.LayoutParams filp = new FrameLayout.LayoutParams(dp(26), dp(26));
        filp.gravity = Gravity.CENTER;
        fabIcon.setLayoutParams(filp);
        fab.addView(fabIcon);
        fab.setContentDescription("Add agent or make team");
        if (SakugaUi.on()) {
            // Coral FAB, ink border, hard shadow, -3deg tilt.
            fab.setBackground(SakugaUi.buttonPanel(this,
                Theme.SAKUGA_CORAL));
            fab.setRotation(-3f);
            fab.setElevation(0);
            SakugaUi.attachPrimary(fab, "\u30dd\u30f3!");
        } else {
            GradientDrawable fabBg = new GradientDrawable();
            fabBg.setShape(GradientDrawable.OVAL);
            fabBg.setColor(Theme.ACCENT_SOFT);
            fab.setBackground(ripple(fabBg));
            fab.setElevation(dp(6));
        }
        fab.setOnClickListener(v -> showNewSheet());
        return fab;
    }

    // v32: FAB "+" opens a rounded bottom sheet with icon tiles
    // (was a plain AlertDialog list titled "znode").
    private void showNewSheet() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_user_plus, "Add agent",
            "Connect another Muse account in its own slot",
            () -> addAgent()));
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Make team",
            "Group agents so they can work together",
            false, stackedTeamLeading(), () -> createTeamDialog()));
        Ui.menuSheet(this, "New", null, items);
    }

    /** Two overlapping agent avatars (real pics when set up),
     *  falling back to the Lucide users icon tile. */
    private View stackedTeamLeading() {
        java.util.List<Integer> named = namedSlots();
        if (named.size() < 2) return null; // icon tile fallback
        FrameLayout stack = new FrameLayout(this);
        stack.setLayoutParams(new LinearLayout.LayoutParams(dp(52), dp(48)));
        for (int i = 0; i < 2; i++) {
            int slot = named.get(i);
            AvatarView av = new AvatarView(this);
            av.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), false);
            FrameLayout.LayoutParams lp =
                new FrameLayout.LayoutParams(dp(34), dp(34));
            lp.gravity = Gravity.CENTER_VERTICAL
                | (i == 0 ? Gravity.START : Gravity.END);
            av.setLayoutParams(lp);
            av.setElevation(dp(i == 0 ? 2 : 1));
            stack.addView(av);
        }
        return stack;
    }

    // ---------- Discord-style left rail ----------

    private View buildRail() {
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        if (SakugaUi.on()) rail.setBackground(
            new SakugaUi.RailDrawable(this));
        else rail.setBackgroundColor(Theme.SURFACE);
        rail.setPadding(0, dp(14), 0, dp(12));
        // v58: 72dp rail (was 64). The content-sized % badge
        // below each 48dp avatar needs up to 64dp; at 64dp rail
        // it touched/clipped at both edges.
        rail.setLayoutParams(new LinearLayout.LayoutParams(
            dp(V58.RAIL_W_DP), LinearLayout.LayoutParams.MATCH_PARENT));

        // znode home mark: EXACT tile asset from the supplied logo
        // (v11 — v10 hand-drew "Z●" text and the dot sat in the wrong place).
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.znode_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (SakugaUi.on()) {
            // Black Z tile unchanged on the soda rail.
            logo.setBackground(null);
            logo.setPadding(0, 0, 0, 0);
        } else {
            GradientDrawable logoBg = new GradientDrawable();
            logoBg.setCornerRadius(dp(14));
            logoBg.setColor(Theme.CARD_TOP);
            logoBg.setStroke(dp(1), Theme.BORDER);
            logo.setBackground(ripple(logoBg));
            logo.setPadding(dp(3), dp(3), dp(3), dp(3));
        }
        logo.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        logo.setContentDescription("znode home");
        logo.setOnClickListener(v -> showRoot("slots"));
        rail.addView(logo);

        rail.addView(railDivider());

        ScrollView railScroll = new ScrollView(this);
        railScroll.setVerticalScrollBarEnabled(false);
        railScroll.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        railAgents = new LinearLayout(this);
        railAgents.setOrientation(LinearLayout.VERTICAL);
        railAgents.setGravity(Gravity.CENTER_HORIZONTAL);
        railAgents.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT));
        railScroll.addView(railAgents);
        rail.addView(railScroll);

        rail.addView(railDivider());

        railDownloads = railButton(R.drawable.ic_download_bold, "Downloads");
        railDownloads.setOnClickListener(v -> showRoot("downloads"));
        rail.addView(railDownloads);
        railAbout = railButton(R.drawable.ic_settings, "About and settings");
        railAbout.setOnClickListener(v -> showRoot("about"));
        rail.addView(railAbout);
        return rail;
    }

    private View railDivider() {
        View d = new View(this);
        d.setBackgroundColor(SakugaUi.on()
            ? Theme.SAKUGA_INK : Theme.BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            dp(30), dp(SakugaUi.on() ? 2 : 1));
        lp.setMargins(0, dp(12), 0, dp(12));
        d.setLayoutParams(lp);
        return d;
    }

    private FrameLayout railButton(int iconRes, String desc) {
        FrameLayout t = new FrameLayout(this);
        ImageView iv = Icons.view(this, iconRes,
            SakugaUi.on() ? Theme.SAKUGA_INK : MUTED, 22);
        iv.setTag("icon");
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(22), dp(22));
        ilp.gravity = Gravity.CENTER;
        iv.setLayoutParams(ilp);
        t.addView(iv);
        t.setContentDescription(desc);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
        lp.setMargins(0, dp(4), 0, dp(4));
        t.setLayoutParams(lp);
        return t;
    }

    private void styleRailButton(FrameLayout t, boolean active) {
        View iv = t.findViewWithTag("icon");
        if (SakugaUi.on()) {
            // White square + ink border + shadow; active = ocean.
            if (iv instanceof ImageView) Icons.tint((ImageView) iv,
                active ? 0xFFFFFFFF : Theme.SAKUGA_INK);
            t.setBackground(SakugaUi.squareButton(this));
            ((SakugaUi.PanelDrawable) t.getBackground()).setFill(
                active ? Theme.SAKUGA_OCEAN_TEXT_BG
                    : Theme.SAKUGA_CARD);
            SakugaUi.attachPressOnly(t);
            return;
        }
        if (iv instanceof ImageView) Icons.tint((ImageView) iv,
            active ? Theme.ON_SOFT : MUTED);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(active ? Theme.ACCENT_SOFT : Theme.CARD);
        if (!active) bg.setStroke(dp(1), Theme.BORDER);
        t.setBackground(ripple(bg));
    }

    /** Most recently opened slot = "active agent" for the rail pill. */
    private int activeSlot() {
        int best = 0;
        long bestTs = 0;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            long ts = store.lastOpened(s);
            if (ts > bestTs) { bestTs = ts; best = s; }
        }
        return best;
    }

    private void buildRailAgents() {
        if (railAgents == null) return;
        String sig = homeSig();
        if (!V47.shouldRebuild(railSignature, sig, false)
                && railAgents.getChildCount() > 0) {
            if (railAbout != null)
                styleRailButton(railAbout, "about".equals(currentTab));
            if (railDownloads != null)
                styleRailButton(railDownloads,
                    "downloads".equals(currentTab));
            return;
        }
        railSignature = sig;
        railAgents.removeAllViews();
        int active = activeSlot();
        int connected = 0;
        // v9 rail: ONLY connected agents, growing as agents connect
        // (2 agents + add = 3 circles; a third agent makes 4), plus
        // an add-slot + button while a free slot remains (max 6 total).
        // No numbered empty-slot circles.
        float fs = getResources().getConfiguration().fontScale;
        boolean showUsage = UsageStore.showRings(this);
        int cellH = dp(V58.railCellHeightDp(fs, showUsage));
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (!store.isNamedAgent(slot)) continue;
            connected++;
            final int s = slot;
            // v58 cell: [pill | avatar over badge]. The badge is
            // a sibling BELOW the avatar in its own row, never a
            // child of the 48dp avatar (that capped its width and
            // wrapped "49%" over the face) and never straddling
            // the avatar edge (that clipped the Dark % pill).
            FrameLayout cell = new FrameLayout(this);
            cell.setLayoutParams(new LinearLayout.LayoutParams(
                dp(V58.RAIL_W_DP), cellH));
            cell.setClickable(true);
            cell.setFocusable(true);
            cell.setContentDescription(store.name(s));
            cell.setOnClickListener(v -> openSlot(s, null));
            cell.setOnLongClickListener(v -> {
                showProfileEditor(s); return true; });
            View pill = new View(this);
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setCornerRadius(dp(3));
            pillBg.setColor(SakugaUi.on()
                ? Theme.SAKUGA_CORAL : Theme.TEXT);
            pill.setBackground(pillBg);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                dp(V58.PILL_W_DP), dp(s == active ? 34 : 10));
            plp.gravity = Gravity.START;
            plp.topMargin = dp(V58.CELL_TOP_DP
                + (V58.AVATAR_DP - (s == active ? 34 : 10)) / 2);
            pill.setLayoutParams(plp);
            cell.addView(pill);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.setPadding(0, dp(V58.CELL_TOP_DP), 0,
                dp(V58.CELL_BOTTOM_DP));
            col.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
            AvatarView avatar = new AvatarView(this);
            avatar.setAnimatedEnabled(true); // rail = primary
            avatar.setAgent(store.avatarBitmap(s), store.name(s), s,
                store.color(s), isRecent(s));
            // v18 usage ring (Dark/Nord); Sakuga badge only.
            UsageStore.Entry usage = UsageStore.get(this, s);
            avatar.setUsage(usage.percent, showUsage);
            avatar.setLayoutParams(new LinearLayout.LayoutParams(
                dp(V58.AVATAR_DP), dp(V58.AVATAR_DP)));
            avatar.setClickable(true);
            if (!SakugaUi.on()) avatar.setBackground(ripple(ovalMask()));
            else SakugaUi.attachPressOnly(avatar);
            avatar.setOnClickListener(v -> openSlot(s, null));
            avatar.setOnLongClickListener(v -> {
                showProfileEditor(s); return true; });
            col.addView(avatar);
            if (showUsage) {
                boolean stale = V47.usageStale(usage.percent,
                    usage.updated, System.currentTimeMillis());
                TextView badge = AvatarView.usageBadge(this,
                    usage.percent, stale);
                LinearLayout.LayoutParams blp =
                    new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                blp.gravity = Gravity.CENTER_HORIZONTAL;
                blp.setMargins(dp(4), dp(V58.CELL_GAP_DP), dp(4), 0);
                badge.setLayoutParams(blp);
                col.addView(badge);
            }
            cell.addView(col);
            railAgents.addView(cell);
        }
        if (connected < SlotStore.SLOT_COUNT) {
            FrameLayout cell = new FrameLayout(this);
            cell.setLayoutParams(new LinearLayout.LayoutParams(
                dp(V58.RAIL_W_DP), cellH));
            cell.setClickable(true);
            cell.setContentDescription("Add agent slot");
            cell.setOnClickListener(v -> addAgent());
            FrameLayout add = new FrameLayout(this);
            ImageView addIcon = Icons.view(this, R.drawable.ic_plus,
                SakugaUi.on() ? Theme.SAKUGA_INK
                    : Theme.ACCENT_LIGHT, 22);
            FrameLayout.LayoutParams ailp = new FrameLayout.LayoutParams(dp(22), dp(22));
            ailp.gravity = Gravity.CENTER;
            addIcon.setLayoutParams(ailp);
            add.addView(addIcon);
            add.setContentDescription("Add agent slot");
            if (SakugaUi.on()) {
                add.setBackground(SakugaUi.squareButton(this));
                SakugaUi.attachPressOnly(add);
            } else {
                GradientDrawable abg = new GradientDrawable();
                abg.setShape(GradientDrawable.OVAL);
                abg.setColor(Theme.CARD);
                abg.setStroke(dp(1), Theme.BORDER);
                add.setBackground(ripple(abg));
            }
            FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(dp(48), dp(48));
            alp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
            alp.topMargin = dp(V58.CELL_TOP_DP);
            add.setLayoutParams(alp);
            add.setOnClickListener(v -> addAgent());
            cell.addView(add);
            railAgents.addView(cell);
        }
        if (railAbout != null) styleRailButton(railAbout, "about".equals(currentTab));
        if (railDownloads != null) {
            styleRailButton(railDownloads, "downloads".equals(currentTab));
        }
    }

    private GradientDrawable ovalMask() {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.TRANSPARENT);
        return d;
    }

    private void addAgent() {
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (isEmptySlot(s)) { openSlot(s, null); return; }
        }
        TopToast.show(this, "All 6 slots already have an agent \u2014 "
                + "reset a slot to reuse it", true);
    }

    private boolean isRecent(int slot) {
        // "online" only for identified agents (v8): a slot merely opened
        // onto the login page must not show online.
        long opened = store.lastOpened(slot);
        return store.isNamedAgent(slot) && opened > 0
            && System.currentTimeMillis() - opened < 30L * 60 * 1000;
    }

    private boolean isEmptySlot(int slot) {
        // Empty = no identified agent yet, even if the slot was opened
        // before (login page). Such rows stay "Add agent".
        return !store.isNamedAgent(slot);
    }

    // ---------- Telegram-style home (chat list) ----------

    private View buildHomePage() {
        // v15 simplest possible home: ONE full-screen ScrollView whose
        // single column stacks header -> search -> folders -> chatList,
        // all WRAP_CONTENT, NO weights and NO inner ScrollView anywhere.
        // Nothing can collapse or center: the column starts at the top
        // of the scroll viewport and grows downward.
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.TOP | Gravity.START);
        if (SakugaUi.on()) col.setBackground(
            new SakugaUi.GridDrawable(this));
        else col.setBackgroundColor(BG);
        col.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT));

        // Header: wordmark only + search toggle (v12 — the user liked the
        // old header here; the tile logo lives in the rail, not repeated
        // beside the name).
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(10), dp(8), dp(6));
        // v16: explicit fixed header height (belt-and-braces). The
        // full-height bug was the plain-View spacer below: a bare
        // View with WRAP_CONTENT height measures to the full
        // AT_MOST spec size (View.getDefaultSize), i.e. 2293px.
        // v58: WRAP + min height (was fixed 64dp: the 48dp
        // search button + 22dp padding needed 70dp and cropped,
        // worse at 130% font). Spacer below stays 1dp (v16).
        header.setMinimumHeight(dp(64));
        header.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView title = new TextView(this);
        title.setText(SakugaUi.on() ? "ZNODE" : "znode");
        title.setTextColor(Theme.TEXT);
        title.setTextSize(SakugaUi.on() ? 26 : 22);
        title.setTypeface(SakugaUi.on()
            ? SakugaUi.heavyCondensed() : Typeface.DEFAULT_BOLD);
        if (SakugaUi.on()) title.setLetterSpacing(0.02f);
        title.setSingleLine(true);
        title.setContentDescription("znode");
        title.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        header.addView(title);
        View titleDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(SakugaUi.on()
            ? Theme.SAKUGA_CORAL : Theme.ACCENT);
        titleDot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp =
            new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.setMargins(dp(7), dp(2), 0, 0);
        titleDot.setLayoutParams(dotLp);
        header.addView(titleDot);
        // Tiny version label so a screenshot proves the installed build.
        TextView verLabel = new TextView(this);
        // v31: derived from the installed versionName, never a
        // hardcoded label that can claim the wrong build.
        String installed = UpdateCheck.currentVersion(this);
        int dot = installed.indexOf('.');
        verLabel.setText("v" + (dot > 0
            ? installed.substring(0, dot) : installed));
        if (SakugaUi.on()) {
            // Mono version chip, ink border, white fill.
            verLabel.setTextColor(Theme.SAKUGA_INK);
            verLabel.setTextSize(12);
            verLabel.setTypeface(SakugaUi.monoBold());
            SakugaUi.PanelDrawable chipBg =
                SakugaUi.chipPanel(this, Theme.SAKUGA_CARD);
            chipBg.setShadowDp(0f);
            verLabel.setBackground(chipBg);
            verLabel.setPadding(dp(7), dp(2), dp(7), dp(2));
        } else {
            verLabel.setTextColor(MUTED);
            verLabel.setTextSize(12);
        }
        verLabel.setSingleLine(true);
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        verLp.setMargins(dp(6), dp(4), 0, 0);
        verLabel.setLayoutParams(verLp);
        header.addView(verLabel);
        View headerSpacer = new View(this);
        // v16 FIX (exact offending line): height was WRAP_CONTENT on a
        // bare View, which measures to the full available height and
        // stretched the header to 2293px, crushing folders/list to 0.
        // Fixed 1dp height, like TeamPage's spacer.
        headerSpacer.setLayoutParams(new LinearLayout.LayoutParams(0,
            dp(1), 1f));
        header.addView(headerSpacer);
        FrameLayout searchBtn = new FrameLayout(this);
        ImageView searchIcon = Icons.view(this, R.drawable.ic_search,
            SakugaUi.on() ? Theme.SAKUGA_INK : MUTED, 22);
        FrameLayout.LayoutParams silp = new FrameLayout.LayoutParams(dp(22), dp(22));
        silp.gravity = Gravity.CENTER;
        searchIcon.setLayoutParams(silp);
        searchBtn.addView(searchIcon);
        searchBtn.setContentDescription("Search agents");
        if (SakugaUi.on()) {
            searchBtn.setBackground(SakugaUi.squareButton(this));
            SakugaUi.attachPressOnly(searchBtn);
        }
        searchBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        searchBtn.setOnClickListener(v -> {
            boolean show = searchInput.getVisibility() != View.VISIBLE;
            searchInput.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) searchInput.requestFocus();
            else { searchInput.setText(""); searchQuery = ""; buildChatList(); }
        });
        header.addView(searchBtn);
        homeHeader = header;
        col.addView(header);

        searchInput = new EditText(this);
        searchInput.setHint("Search agents and teams…");
        searchInput.setSingleLine(true);
        searchInput.setTextColor(Theme.TEXT);
        searchInput.setHintTextColor(MUTED);
        searchInput.setTextSize(15);
        if (SakugaUi.on()) {
            final SakugaUi.PanelDrawable sbg =
                SakugaUi.panel(this, Theme.SAKUGA_CARD);
            searchInput.setBackground(sbg);
            searchInput.setPadding(dp(16), dp(10), dp(21), dp(15));
            searchInput.setOnFocusChangeListener((v, hasFocus) ->
                sbg.setBorderColor(hasFocus
                    ? Theme.SAKUGA_OCEAN : Theme.SAKUGA_INK));
        } else {
            GradientDrawable sbg = new GradientDrawable();
            sbg.setCornerRadius(dp(22));
            sbg.setColor(Theme.INPUT);
            sbg.setStroke(dp(1), Theme.BORDER);
            searchInput.setBackground(sbg);
            searchInput.setPadding(dp(16), dp(10), dp(16), dp(10));
        }
        searchInput.setMinHeight(dp(52));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(dp(16), dp(4), dp(16), dp(8));
        searchInput.setLayoutParams(slp);
        searchInput.setVisibility(View.GONE);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s.toString().trim().toLowerCase(Locale.ROOT);
                buildChatList();
            }
        });
        col.addView(searchInput);

        // First-run guidance (kept from earlier versions).
        boolean anyOpened = false;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (store.lastOpened(s) > 0) anyOpened = true;
        }
        if (!anyOpened) {
            TextView guide = new TextView(this);
            guide.setText("Start: tap the + in the left rail and log in with "
                + "email + code. Your agent appears here automatically. "
                + "Everything is free.");
            guide.setTextColor(MUTED);
            guide.setTextSize(13);
            guide.setLineSpacing(0, 1.3f);
            guide.setPadding(dp(16), dp(2), dp(16), dp(8));
            col.addView(guide);
        }

        // Telegram folder-style tabs.
        LinearLayout folders = new LinearLayout(this);
        folders.setOrientation(LinearLayout.HORIZONTAL);
        folders.setPadding(dp(12), dp(2), dp(12), dp(6));
        folders.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        String[] labels = {"All", "Agents", "Teams"};
        String[] keys = {"all", "agents", "team"};
        for (int i = 0; i < 3; i++) {
            final String key = keys[i];
            TextView tab = SakugaUi.on()
                ? new SakugaUi.SkewChip(this, Theme.SAKUGA_CARD, true)
                : new TextView(this);
            tab.setText(labels[i]);
            tab.setTextSize(14);
            tab.setGravity(Gravity.CENTER);
            tab.setMinHeight(dp(48));
            tab.setMinWidth(dp(48));
            tab.setSingleLine(true);
            tab.setPadding(dp(SakugaUi.on() ? 14 : 14), dp(7),
                dp(SakugaUi.on() ? 19 : 14),
                dp(SakugaUi.on() ? 12 : 7));
            if (SakugaUi.on()) {
                tab.setTypeface(SakugaUi.heavyCondensed());
                tab.setLetterSpacing(0.02f);
                SakugaUi.attachPrimary(tab,
                    "\u30b7\u30e3\u30c3");
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), 0, dp(3), 0);
            tab.setLayoutParams(lp);
            tab.setOnClickListener(v -> {
                folder = key;
                styleFolders();
                buildChatList();
            });
            folderTabs[i] = tab;
            folders.addView(tab);
        }
        homeFolders = folders;
        // v58: tabs scroll sideways instead of overflowing on
        // small screens / 130% font (rail now takes 72dp).
        android.widget.HorizontalScrollView folderScroll =
            new android.widget.HorizontalScrollView(this);
        folderScroll.setHorizontalScrollBarEnabled(false);
        folderScroll.addView(folders);
        col.addView(folderScroll);
        styleFolders();

        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setGravity(Gravity.TOP | Gravity.START);
        chatList.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        chatList.setPadding(SakugaUi.on() ? dp(12) : 0, dp(2),
            SakugaUi.on() ? dp(12) : 0, dp(88)); // room for FAB
        col.addView(chatList);

        ScrollView scroll = new ScrollView(this);
        homeScroll = scroll;
        scroll.setFillViewport(true);
        if (SakugaUi.on()) scroll.setBackground(
            new SakugaUi.GridDrawable(this));
        else scroll.setBackgroundColor(BG);
        scroll.addView(col);
        return scroll;
    }

    private void styleFolders() {
        String[] keys = {"all", "agents", "team"};
        for (int i = 0; i < 3; i++) {
            if (folderTabs[i] == null) continue;
            boolean active = keys[i].equals(folder);
            if (SakugaUi.on()
                    && folderTabs[i] instanceof SakugaUi.SkewChip) {
                // Selected = ocean fill, white text, hard shadow.
                ((SakugaUi.SkewChip) folderTabs[i]).setFill(active
                    ? Theme.SAKUGA_OCEAN_TEXT_BG : Theme.SAKUGA_CARD);
                folderTabs[i].setTextColor(active
                    ? 0xFFFFFFFF : Theme.SAKUGA_INK);
                folderTabs[i].setTypeface(SakugaUi.heavyCondensed());
                continue;
            }
            folderTabs[i].setTextColor(active ? Theme.ON_ACCENT : MUTED);
            folderTabs[i].setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(16));
            bg.setColor(active ? Theme.ACCENT : Color.TRANSPARENT);
            folderTabs[i].setBackground(ripple(bg));
        }
    }

    private String homeSig() {
        StringBuilder sb = new StringBuilder();
        sb.append(folder).append('|').append(searchQuery).append('|')
          .append(currentTab).append('|');
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (!store.isNamedAgent(s)) continue;
            UsageStore.Entry u = UsageStore.get(this, s);
            sb.append(s).append(':').append(store.name(s)).append(':')
              .append(store.role(s)).append(':').append(store.color(s))
              .append(':').append(store.lastOpened(s)).append(':')
              .append(u.percent).append(':').append(u.updated)
              .append(':').append(SilentUsage.isUpdating(s))
              .append(':').append(SilentUsage.lastFailed(s))
              .append(';');
        }
        try {
            org.json.JSONArray teams = teamStore.teams();
            for (int i = 0; i < teams.length(); i++) {
                org.json.JSONObject tm = teams.optJSONObject(i);
                if (tm == null) continue;
                String id = tm.optString("id");
                sb.append(id).append(':').append(teamStore.teamName(id))
                  .append(':').append(teamStore.teamLastTs(id)).append(':')
                  .append(teamStore.teamPreview(id)).append(';');
            }
        } catch (Throwable ignored) { }
        return sb.toString();
    }

    private void buildGrid() { // kept name: home rebuild entry point
        String sig = homeSig();
        if (!V47.shouldRebuild(homeSignature, sig, homeDirty)) {
            // Unchanged: no row/rail churn (back-arrow hang root).
            try { buildRailAgents(); } catch (Throwable ignored) { }
            return;
        }
        homeSignature = sig;
        homeDirty = false;
        try { buildChatList(); } catch (Throwable e) {
            Diagnostics.log("home buildChatList failed: " + e);
        }
        try { buildRailAgents(); } catch (Throwable e) {
            Diagnostics.log("rail build failed: " + e);
        }
    }

    void markHomeDirty() { homeDirty = true; }

    private void buildChatList() {
        if (chatList == null) return;
        chatList.removeAllViews();
        // v9: ONLY connected agents + team rows, mixed Telegram-group
        // style, most recent activity first. No "Add agent" rows.
        List<Object[]> rows = new ArrayList<>(); // {ts, kind, slotOrTeamId}
        if (!"team".equals(folder)) {
            for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
                if (!store.isNamedAgent(slot)) continue;
                if (!searchQuery.isEmpty()
                        && !store.name(slot).toLowerCase(Locale.ROOT).contains(searchQuery)
                        && !store.role(slot).toLowerCase(Locale.ROOT).contains(searchQuery)) {
                    continue;
                }
                rows.add(new Object[]{store.lastOpened(slot), "agent", slot});
            }
        }
        if (!"agents".equals(folder)) {
            JSONArray teams = teamStore.teams();
            for (int i = 0; i < teams.length(); i++) {
                JSONObject t = teams.optJSONObject(i);
                if (t == null) continue;
                String id = t.optString("id");
                String name = t.optString("name", "Team");
                if (!searchQuery.isEmpty()
                        && !name.toLowerCase(Locale.ROOT).contains(searchQuery)) continue;
                rows.add(new Object[]{teamStore.teamLastTs(id), "team", id});
            }
        }
        rows.sort((a, b) -> Long.compare((Long) b[0], (Long) a[0]));
        int shown = 0;
        for (Object[] r : rows) {
            if (shown > 0) chatList.addView(rowDivider());
            if ("agent".equals(r[1])) chatList.addView(chatRow((Integer) r[2]));
            else chatList.addView(teamRow((String) r[2]));
            shown++;
        }
        if (shown == 0) {
            ImageView emptyLogo = new ImageView(this);
            emptyLogo.setImageResource(R.drawable.znode_logo);
            emptyLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            emptyLogo.setContentDescription("znode logo");
            LinearLayout.LayoutParams elLp =
                new LinearLayout.LayoutParams(dp(72), dp(72));
            elLp.gravity = Gravity.CENTER_HORIZONTAL;
            elLp.setMargins(0, dp(28), 0, dp(4));
            emptyLogo.setLayoutParams(elLp);
            chatList.addView(emptyLogo);
            TextView empty = new TextView(this);
            boolean anyAgent = false;
            for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
                if (store.isNamedAgent(slot)) anyAgent = true;
            }
            empty.setText(anyAgent
                ? "Nothing matches. Clear the search or pick another folder."
                : "No agents yet. Tap the + in the left rail (or the blue + "
                    + "button) and log in with email + code.");
            empty.setTextColor(MUTED);
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(8), dp(16), dp(20));
            chatList.addView(empty);
        }
    }

    private View teamRow(String teamId) {
        String name = teamStore.teamName(teamId);
        List<Integer> members = teamStore.membersOf(teamId);
        int named = 0;
        for (int m : members) if (store.isNamedAgent(m)) named++;
        long ts = teamStore.teamLastTs(teamId);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(SakugaUi.on() ? 12 : 9),
            dp(SakugaUi.on() ? 19 : 14),
            dp(SakugaUi.on() ? 17 : 9));
        row.setClickable(true);
        row.setFocusable(true);
        row.setMinimumHeight(dp(48));
        if (SakugaUi.on()) {
            row.setBackground(SakugaUi.panelCard(this));
            SakugaUi.attachPressOnly(row);
        } else row.setBackground(ripple(null));
        row.setOnClickListener(v -> openTeam(teamId));
        row.setOnLongClickListener(v -> { teamMenu(teamId); return true; });

        // Stacked member pics avatar.
        FrameLayout stack = new FrameLayout(this);
        stack.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
        int shownPics = 0;
        for (int m : members) {
            if (!store.isNamedAgent(m) || shownPics >= 3) continue;
            AvatarView av = new AvatarView(this);
            av.setAgent(store.avatarBitmap(m), store.name(m), m,
                store.color(m), isRecent(m));
            int size = members.size() <= 1 ? 56 : 38;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(size), dp(size));
            if (shownPics == 0) lp.gravity = Gravity.START | Gravity.TOP;
            else if (shownPics == 1) lp.gravity = Gravity.END | Gravity.BOTTOM;
            else { lp.gravity = Gravity.END | Gravity.TOP; }
            av.setLayoutParams(lp);
            stack.addView(av);
            shownPics++;
        }
        if (shownPics == 0) {
            TextView init = new TextView(this);
            init.setText(name.isEmpty() ? "T"
                : name.substring(0, 1).toUpperCase(Locale.ROOT));
            init.setTextColor(Theme.ON_ACCENT);
            init.setTextSize(22);
            init.setTypeface(Typeface.DEFAULT_BOLD);
            init.setGravity(Gravity.CENTER);
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor(Theme.ACCENT);
            init.setBackground(ibg);
            init.setLayoutParams(new FrameLayout.LayoutParams(dp(56), dp(56)));
            stack.addView(init);
        }
        row.addView(stack);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, dp(8), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView nameView = new TextView(this);
        nameView.setText(name);
        nameView.setTextColor(Theme.TEXT);
        nameView.setTextSize(16);
        nameView.setTypeface(Typeface.DEFAULT_BOLD);
        nameView.setMaxLines(1);
        nameView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (SakugaUi.on()) {
            LinearLayout nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            nameView.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            nameRow.addView(nameView);
            TextView teamTag = SakugaUi.badge(this, "TEAM", true);
            nameRow.addView(teamTag);
            texts.addView(nameRow);
        } else {
            texts.addView(nameView);
        }
        TextView sub = new TextView(this);
        sub.setText(named + (named == 1 ? " member" : " members")
            + "  •  " + teamStore.teamPreview(teamId));
        sub.setTextColor(MUTED);
        sub.setTextSize(14);
        sub.setMaxLines(1);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(2), 0, 0);
        texts.addView(sub);
        row.addView(texts);

        if (ts > 0) {
            TextView time = new TextView(this);
            time.setText(chatTime(ts));
            time.setTextColor(MUTED);
            time.setTextSize(12);
            if (SakugaUi.on()) time.setTypeface(SakugaUi.mono());
            time.setSingleLine(true);
            time.setGravity(Gravity.END);
            time.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
            row.addView(time);
        }
        return row;
    }

    void openTeam(String teamId) {
        currentTeamId = teamId;
        teamPage.setTeam(teamId);
        showPage("team");
    }

    private View rowDivider() {
        View d = new View(this);
        if (SakugaUi.on()) {
            // Panel cards carry their own borders; just space.
            d.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(10)));
            return d;
        }
        d.setBackgroundColor(Theme.BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(dp(84), 0, 0, 0); // Telegram-style inset divider
        d.setLayoutParams(lp);
        return d;
    }

    private View chatRow(int slot) {
        final int s = slot;
        boolean empty = isEmptySlot(slot);
        boolean recent = isRecent(slot);
        long opened = store.lastOpened(slot);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(SakugaUi.on() ? 12 : 9),
            dp(SakugaUi.on() ? 19 : 14),
            dp(SakugaUi.on() ? 17 : 9));
        row.setClickable(true);
        row.setFocusable(true);
        row.setMinimumHeight(dp(48));
        if (SakugaUi.on()) {
            row.setBackground(SakugaUi.panelCard(this));
            SakugaUi.attachPressOnly(row);
        } else row.setBackground(ripple(null));
        row.setOnClickListener(v -> openSlot(s, null));
        row.setOnLongClickListener(v -> { showProfileEditor(s); return true; });

        if (empty) {
            FrameLayout plus = new FrameLayout(this);
            ImageView plusIcon = Icons.view(this, R.drawable.ic_plus,
                Theme.ACCENT_LIGHT, 24);
            FrameLayout.LayoutParams pilp = new FrameLayout.LayoutParams(dp(24), dp(24));
            pilp.gravity = Gravity.CENTER;
            plusIcon.setLayoutParams(pilp);
            plus.addView(plusIcon);
            if (SakugaUi.on()) {
                plus.setBackground(SakugaUi.squareButton(this));
            } else {
                GradientDrawable pbg = new GradientDrawable();
                pbg.setShape(GradientDrawable.OVAL);
                pbg.setColor(Theme.CARD);
                pbg.setStroke(dp(1), Theme.BORDER);
                plus.setBackground(pbg);
            }
            plus.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
            row.addView(plus);
        } else {
            AvatarView avatar = new AvatarView(this);
            avatar.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), recent);
            avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(56)));
            row.addView(avatar);
        }

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, dp(8), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setText(empty ? "Add agent" : store.name(slot));
        name.setTextColor(Theme.TEXT);
        name.setTextSize(16);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);

        TextView sub = new TextView(this);
        String role = store.role(slot).trim();
        String status;
        if (empty) status = "Slot " + slot + " is empty — tap to log in";
        else if (recent) status = "opened recently";
        else if (opened > 0) status = "last opened " + DateUtils
            .getRelativeTimeSpanString(opened, System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS);
        else status = "tap to open";
        String usageTxt = "";
        if (!empty && UsageStore.showRings(this)) {
            UsageStore.Entry ue = UsageStore.get(this, slot);
            // Usage+age FIRST so ellipsize on small screens /
            // 130% font can never hide the age.
            usageTxt = V47.usageAgeLabel(ue.percent,
                ue.updated, System.currentTimeMillis(),
                SilentUsage.isUpdating(slot),
                SilentUsage.lastFailed(slot)) + "  •  ";
        }
        sub.setText(usageTxt + (role.isEmpty() || empty ? status
            : role + "  •  " + status));
        sub.setTextColor(recent && !empty ? Theme.ACCENT_LIGHT : MUTED);
        sub.setTextSize(14);
        sub.setMaxLines(1);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(2), 0, 0);
        texts.addView(sub);
        row.addView(texts);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        // Fixed-width time column (v8): "5:13 PM" was truncated to "5"
        // at the right edge because the column wrapped to content.
        // v58: wrap-content time column (fixed 68dp clipped
        // mono "12:45 PM" at 130% font); name/sub ellipsize.
        right.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        if (opened > 0 && !empty) {
            TextView time = new TextView(this);
            time.setText(chatTime(opened));
            time.setTextColor(recent ? Theme.ACCENT_LIGHT : MUTED);
            time.setTextSize(12);
            if (SakugaUi.on()) time.setTypeface(SakugaUi.mono());
            time.setSingleLine(true);
            time.setGravity(Gravity.END);
            time.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
            right.addView(time);
        }
        if (recent) {
            TextView badge;
            if (SakugaUi.on()) {
                // Coral starburst unread/recent marker.
                badge = new SakugaUi.Starburst(this);
                badge.setText("!");
                badge.setContentDescription("Recently active");
            } else {
                badge = new TextView(this);
                badge.setText("");
                badge.setTextColor(Theme.ON_ACCENT);
                badge.setTextSize(12);
                badge.setGravity(Gravity.CENTER);
                GradientDrawable bbg = new GradientDrawable();
                bbg.setShape(GradientDrawable.OVAL);
                bbg.setColor(Theme.ACCENT);
                badge.setBackground(bbg);
            }
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                dp(SakugaUi.on() ? 30 : 18),
                dp(SakugaUi.on() ? 30 : 18));
            blp.gravity = Gravity.END;
            blp.setMargins(0, dp(5), 0, 0);
            badge.setLayoutParams(blp);
            right.addView(badge);
        }
        row.addView(right);
        return row;
    }

    private String chatTime(long ts) {
        long now = System.currentTimeMillis();
        if (DateUtils.isToday(ts)) {
            return new SimpleDateFormat("h:mm a", Locale.getDefault())
                .format(new Date(ts));
        }
        if (now - ts < 7L * 24 * 3600 * 1000) {
            return new SimpleDateFormat("EEE", Locale.getDefault())
                .format(new Date(ts));
        }
        return new SimpleDateFormat("d MMM", Locale.getDefault())
            .format(new Date(ts));
    }

    // ---------- Page switching ----------

    /** Rail tap: reset back history to this root destination. */
    private void showRoot(String tab) {
        navStack.resetRoot(tab);
        applyPage(tab);
    }

    private void navigateDest(String dest) {
        String tab = V47.destTab(dest);
        if ("team".equals(tab)) {
            String tid = V47.destTeam(dest);
            if (!tid.isEmpty() && teamStore.teamExists(tid)) {
                currentTeamId = tid;
                teamPage.setTeam(tid);
            }
        }
        applyPage(tab);
    }

    private void showPage(String tab) {
        String dest = V47.dest(tab,
            "team".equals(tab) ? currentTeamId : "");
        navStack.push(dest);
        applyPage(tab);
    }

    private void applyPage(String tab) {
        long navStart = System.currentTimeMillis();
        currentTab = tab;
        Phase6.setForeground(true,
            "team".equals(tab) ? currentTeamId : "");
        // v15: exactly one page in the frame at a time.
        View page = "team".equals(tab) ? teamView
            : "about".equals(tab) ? aboutPage
            : "downloads".equals(tab) ? downloadsPage : homePage;
        for (View p : new View[]{homePage, teamView, aboutPage, downloadsPage}) {
            if (p != null && p != page && p.getParent() == pagesFrame) {
                pagesFrame.removeView(p);
            }
        }
        if (page.getParent() != pagesFrame) {
            page.setVisibility(View.VISIBLE);
            page.setAlpha(1f);
            page.setTranslationX(0f);
            pagesFrame.addView(page, 0, pageParams());
        } else {
            page.setVisibility(View.VISIBLE);
        }
        if (fabView != null) fabView.bringToFront();
        if ("team".equals(tab)) {
            try { teamPage.refreshAll(); } catch (Throwable e) {
                Diagnostics.log("team refreshAll failed: " + e);
            }
        }
        if (fabView != null) {
            fabView.setVisibility("slots".equals(tab) ? View.VISIBLE : View.GONE);
        }
        if ("slots".equals(tab)) { buildGrid(); logHomeLayout(); }
        if ("about".equals(tab)) refreshDiagnostics();
        downloadsHandler.removeCallbacks(downloadsPoll);
        if ("downloads".equals(tab)) {
            refreshDownloads();
            downloadsHandler.postDelayed(downloadsPoll, 700);
        }
        if (!"slots".equals(tab)) {
            try { buildRailAgents(); } catch (Throwable ignored) { }
        }
        lastNavMs = System.currentTimeMillis() - navStart;
    }

    /** v18: one bounded diagnostics line per home show, after layout,
     *  so a still-broken screenshot + log names the exact geometry. */
    private void logHomeLayout() {
        if (homePage == null) return;
        homePage.post(() -> {
            try {
                String line = "home-layout version="
                    + UpdateCheck.currentVersion(this) + " root="
                    + sizeOf(rootView) + " pages=" + sizeOf(pagesFrame)
                    + " home=" + sizeOf(homePage)
                    + " homeTop=" + (homePage == null ? -1 : homePage.getTop())
                    + " homeVis=" + visOf(homePage)
                    + " header=" + boundsOf(homeHeader)
                    + " folders=" + boundsOf(homeFolders)
                    + " list=" + boundsOf(chatList)
                    + " rows=" + (chatList == null ? -1 : chatList.getChildCount())
                    + " pageKids=" + (pagesFrame == null ? -1
                        : pagesFrame.getChildCount());
                if (!line.equals(lastLayoutLog)) {
                    lastLayoutLog = line;
                    Diagnostics.log(line);
                }
            } catch (Throwable ignored) { }
        });
    }

    private String boundsOf(View v) {
        return v == null ? "null"
            : v.getLeft() + "," + v.getTop() + " " + v.getWidth() + "x"
                + v.getHeight() + "/" + visOf(v);
    }

    private String sizeOf(View v) {
        return v == null ? "null" : v.getWidth() + "x" + v.getHeight();
    }

    private String visOf(View v) {
        if (v == null) return "null";
        return v.getVisibility() == View.VISIBLE ? "VISIBLE"
            : v.getVisibility() == View.GONE ? "GONE" : "INVISIBLE";
    }

    private void setPageVisible(View page, boolean visible) {
        if (page == null) return;
        if (visible && page.getVisibility() != View.VISIBLE) {
            page.setVisibility(View.VISIBLE);
            page.setAlpha(0f);
            page.setTranslationX(dp(14));
            page.animate().alpha(1f).translationX(0f).setDuration(180).start();
        } else if (!visible) {
            page.setVisibility(View.GONE);
        }
    }


    // ---------- Downloads (v17) ----------

    private ScrollView buildDownloadsPage() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        if (SakugaUi.on()) sv.setBackground(
            new SakugaUi.GridDrawable(this));
        LinearLayout col = new LinearLayout(this);
        if (SakugaUi.on()) col.setBackground(
            new SakugaUi.GridDrawable(this));
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.TOP);
        col.setPadding(0, dp(10), 0, dp(28));
        col.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT));
        TextView title = new TextView(this);
        title.setText(SakugaUi.on() ? "DOWNLOADS" : "Downloads");
        title.setTextColor(Theme.TEXT);
        title.setTextSize(22);
        title.setTypeface(SakugaUi.on()
            ? SakugaUi.heavyCondensed() : Typeface.DEFAULT_BOLD);
        if (SakugaUi.on()) title.setLetterSpacing(0.02f);
        title.setPadding(dp(16), dp(8), dp(16), dp(2));
        col.addView(title);
        TextView sub = new TextView(this);
        sub.setText("Files from your agents save to Downloads/znode. "
            + "Tap a finished file to open it; tap an APK to install "
            + "(Android will ask you to confirm).");
        sub.setTextColor(MUTED);
        sub.setTextSize(13);
        sub.setLineSpacing(0, 1.3f);
        sub.setPadding(dp(16), 0, dp(16), dp(10));
        col.addView(sub);
        downloadsList = new LinearLayout(this);
        downloadsList.setOrientation(LinearLayout.VERTICAL);
        col.addView(downloadsList);
        sv.addView(col);
        return sv;
    }

    private String downloadKindLabel(Downloads.Entry e) {
        String n = e.name.toLowerCase(Locale.ROOT);
        if (e.isApk()) return "APK";
        if (n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z")) return "ZIP";
        if (n.endsWith(".pdf")) return "PDF";
        if (e.mime.startsWith("image/")) return "IMG";
        if (e.mime.startsWith("video/")) return "VID";
        if (e.mime.startsWith("audio/")) return "AUD";
        if (n.endsWith(".doc") || n.endsWith(".docx")) return "DOC";
        if (n.endsWith(".xls") || n.endsWith(".xlsx") || n.endsWith(".csv")) return "XLS";
        if (n.endsWith(".ppt") || n.endsWith(".pptx")) return "PPT";
        if (n.endsWith(".txt") || n.endsWith(".md")) return "TXT";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "HTML";
        int dot = n.lastIndexOf('.');
        if (dot > 0 && n.length() - dot <= 5) {
            return n.substring(dot + 1).toUpperCase(Locale.ROOT);
        }
        return "FILE";
    }

    private void refreshDownloads() {
        if (downloadsList == null) return;
        try {
            downloadsList.removeAllViews();
            java.util.List<Downloads.Entry> entries = DownloadsFacade.list(this);
            if (entries.isEmpty()) {
                LinearLayout emptyCol = new LinearLayout(this);
                emptyCol.setOrientation(LinearLayout.VERTICAL);
                emptyCol.setGravity(Gravity.CENTER_HORIZONTAL);
                emptyCol.setPadding(dp(24), dp(40), dp(24), dp(24));
                emptyCol.addView(Ui.iconTile(this,
                    R.drawable.ic_download_bold, false));
                TextView emptyTitle = new TextView(this);
                emptyTitle.setText("No downloads yet");
                emptyTitle.setTextColor(Theme.TEXT);
                emptyTitle.setTextSize(16);
                emptyTitle.setTypeface(Typeface.DEFAULT_BOLD);
                emptyTitle.setGravity(Gravity.CENTER);
                emptyTitle.setPadding(0, dp(14), 0, 0);
                emptyCol.addView(emptyTitle);
                TextView empty = new TextView(this);
                empty.setText("Open an agent and tap a file they sent — "
                    + "for example a znode APK version — and it will "
                    + "download here.");
                empty.setTextColor(MUTED);
                empty.setTextSize(14);
                empty.setLineSpacing(0, 1.35f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, dp(6), 0, 0);
                emptyCol.addView(empty);
                downloadsList.addView(emptyCol);
                return;
            }
            for (Downloads.Entry e : entries) {
                downloadsList.addView(downloadRow(e));
            }
        } catch (Throwable t) {
            Diagnostics.log("downloads refresh failed: " + t);
        }
    }

    private View downloadRow(Downloads.Entry e) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(12), dp(10));
        row.setClickable(true);
        row.setBackground(ripple(null));

        TextView icon = new TextView(this);
        icon.setText(downloadKindLabel(e));
        icon.setTextColor(SakugaUi.on()
            ? (e.isApk() ? 0xFFFFFFFF : Theme.SAKUGA_INK)
            : (e.isApk() ? Theme.ON_ACCENT : Theme.ACCENT_LIGHT));
        icon.setTextSize(12); // v58: 12sp floor all themes
        icon.setSingleLine(true);
        icon.setTypeface(SakugaUi.on()
            ? SakugaUi.monoBold() : Typeface.DEFAULT_BOLD);
        icon.setGravity(Gravity.CENTER);
        if (SakugaUi.on()) {
            SakugaUi.PanelDrawable ibg = SakugaUi.panel(this,
                e.isApk() ? Theme.SAKUGA_OCEAN_TEXT_BG
                    : Theme.SAKUGA_RAIL);
            ibg.setShadowDp(0f);
            icon.setBackground(ibg);
        } else {
            GradientDrawable ibg = new GradientDrawable();
            ibg.setCornerRadius(dp(12));
            ibg.setColor(e.isApk() ? Theme.ACCENT : Theme.CARD);
            ibg.setStroke(dp(1), Theme.BORDER);
            icon.setBackground(ibg);
        }
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        row.addView(icon);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(6), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView name = new TextView(this);
        name.setText(e.name);
        name.setTextColor(Theme.TEXT);
        name.setTextSize(15);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(name);
        TextView status = new TextView(this);
        status.setTextSize(12);
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setPadding(0, dp(2), 0, 0);
        String when = chatTime(e.created);
        switch (e.status) {
            case "downloading":
                status.setTextColor(Theme.ACCENT_LIGHT);
                status.setText(e.total > 0
                    ? Downloads.formatSize(e.downloaded) + " / "
                        + Downloads.formatSize(e.total) + " • downloading…"
                    : Downloads.formatSize(e.downloaded) + " • downloading…");
                break;
            case "done":
                status.setTextColor(MUTED);
                status.setText(Downloads.formatSize(e.downloaded)
                    + " • " + when + (e.isApk() ? " • tap to install"
                        : " • tap to open"));
                break;
            case "cancelled":
                status.setTextColor(MUTED);
                status.setText("Cancelled • " + when);
                break;
            default:
                // v51 polish: failed is the state that needs the
                // eye — danger colour (contrast-checked both
                // themes), not muted grey like done/cancelled.
                status.setTextColor(Theme.DANGER);
                status.setText("Failed"
                    + (e.error.isEmpty() ? "" : ": " + e.error)
                    + " • " + when + " • tap Retry");
                break;
        }
        texts.addView(status);
        if ("downloading".equals(e.status)) {
            android.widget.ProgressBar bar =
                new android.widget.ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            bar.setIndeterminate(e.total <= 0);
            if (e.total > 0) {
                bar.setProgress((int) Math.min(100,
                    e.downloaded * 100 / e.total));
            }
            bar.setProgressTintList(
                ColorStateList.valueOf(Theme.ACCENT));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
            blp.setMargins(0, dp(6), 0, dp(2));
            bar.setLayoutParams(blp);
            texts.addView(bar);
        }
        row.addView(texts);

        if ("downloading".equals(e.status)) {
            FrameLayout cancel = new FrameLayout(this);
            ImageView cancelIcon = Icons.view(this, R.drawable.ic_x, MUTED, 20);
            FrameLayout.LayoutParams cilp = new FrameLayout.LayoutParams(dp(20), dp(20));
            cilp.gravity = Gravity.CENTER;
            cancelIcon.setLayoutParams(cilp);
            cancel.addView(cancelIcon);
            cancel.setContentDescription("Cancel download");
            cancel.setLayoutParams(
                new LinearLayout.LayoutParams(dp(48), dp(48)));
            cancel.setOnClickListener(v -> {
                DownloadsFacade.cancel(this, e.id);
                refreshDownloads();
            });
            row.addView(cancel);
        } else if ("failed".equals(e.status)
                || "cancelled".equals(e.status)) {
            TextView retry = new TextView(this);
            retry.setText("Retry");
            retry.setTextColor(Theme.ON_ACCENT);
            retry.setTextSize(13);
            retry.setTypeface(Typeface.DEFAULT_BOLD);
            retry.setGravity(Gravity.CENTER);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(dp(16));
            rbg.setColor(Theme.ACCENT);
            retry.setBackground(rbg);
            retry.setPadding(dp(12), dp(8), dp(12), dp(8));
            retry.setMinHeight(dp(48));
            retry.setMinWidth(dp(48));
            retry.setOnClickListener(v -> retryDownload(e));
            row.addView(retry);
        } else {
            ImageView chevron = Icons.view(this, R.drawable.ic_chevron_right,
                MUTED, 20);
            chevron.setLayoutParams(
                new LinearLayout.LayoutParams(dp(28), dp(48)));
            row.addView(chevron);
        }

        row.setOnClickListener(v -> {
            if ("done".equals(e.status)) openDownload(e);
            else if ("failed".equals(e.status)
                    || "cancelled".equals(e.status)) {
                downloadMenu(e);
            }
        });
        row.setOnLongClickListener(v -> { downloadMenu(e); return true; });
        return row;
    }

    private Uri downloadUri(Downloads.Entry e) {
        if (e.uri != null && !e.uri.isEmpty()) return Uri.parse(e.uri);
        if (e.path != null && !e.path.isEmpty()) {
            return ZnodeFileProvider.uriFor(this, new File(e.path));
        }
        return null;
    }

    private void openDownload(Downloads.Entry e) {
        // v47 unified: Downloads page verifies znode APKs exactly
        // like the bubble (Downloads.openEntry) before install.
        DownloadsFacade.open(this, e);
    }

    private void retryDownload(Downloads.Entry e) {
        boolean isUpdate = e.updateSha256 != null
            && !e.updateSha256.isEmpty();
        int target = V47.downloadRetrySlot(e.slot, isUpdate,
            SlotStore.SLOT_COUNT);
        if (target == 0) {
            TopToast.show(this, isUpdate
                ? "Update download — check for updates again in Settings"
                : "Link expired — tap the file in chat again", true);
            return;
        }
        openSlot(target, "download-retry", e.id);
    }

    private void downloadMenu(Downloads.Entry e) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        if ("failed".equals(e.status) || "cancelled".equals(e.status)) {
            items.add(new Ui.MenuItem(R.drawable.ic_rotate_cw, "Retry",
                "Try this download again", () -> retryDownload(e)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_external_link, "Open",
            "done".equals(e.status) ? "Open the downloaded file"
                : "Download is " + e.status,
            () -> {
                if ("done".equals(e.status)) openDownload(e);
                else TopToast.show(this, "Download is " + e.status, false);
            }));
        items.add(new Ui.MenuItem(R.drawable.ic_share_2, "Share",
            "Send this file to another app", () -> shareDownload(e)));
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "Copy name",
            e.name, () -> {
                try {
                    android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("file name", e.name));
                    TopToast.show(this, "Name copied", false);
                } catch (Throwable ignored) { }
            }));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Delete",
            "Remove the file from this phone", true, null,
            () -> deleteDownload(e)));
        Ui.menuSheet(this, e.name, null, items);
    }

    private void shareDownload(Downloads.Entry e) {
        Uri uri = downloadUri(e);
        if (uri == null || !"done".equals(e.status)) {
            TopToast.show(this, "File is not downloaded yet", false);
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(e.mime);
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Share " + e.name));
        } catch (Throwable t) {
            TopToast.show(this, "No app available to share with", true);
        }
    }

    private void deleteDownload(Downloads.Entry e) {
        Ui.builder(this)
            .setTitle("Delete " + e.name + "?")
            .setMessage("The downloaded file is removed from this phone.")
            .setPositiveButton("Delete", (d, w) -> {
                try {
                    Uri uri = downloadUri(e);
                    if (uri != null) {
                        getContentResolver().delete(uri, null, null);
                    }
                    if (e.path != null && !e.path.isEmpty()) {
                        new File(e.path).delete();
                    }
                } catch (Throwable ignored) { }
                DownloadsFacade.remove(this, e.id);
                Diagnostics.log("download deleted name=" + e.name);
                refreshDownloads();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** v54 Sakuga: turn a settings row into a manga panel card
     *  with side margins. No-op in Dark/Nord. */
    private void sakugaSettingsPanel(View row) {
        if (!SakugaUi.on()) return;
        row.setBackground(SakugaUi.panelCard(this));
        row.setPadding(row.getPaddingLeft(), row.getPaddingTop(),
            row.getPaddingRight() + dp(5),
            row.getPaddingBottom() + dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), 0, dp(16), dp(10));
        row.setLayoutParams(lp);
    }

    private View settingsActionRow(int icon, String title, String detail,
                                   View.OnClickListener action) {
        return settingsActionRow(icon, title, detail, action, null);
    }

    private View settingsActionRow(int icon, String title, String detail,
                                   View.OnClickListener action,
                                   TextView[] detailOut) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12),
            dp(SakugaUi.on() ? 21 : 16),
            dp(SakugaUi.on() ? 17 : 12));
        row.setClickable(true);
        row.setFocusable(true);
        row.setMinimumHeight(dp(56));
        row.setContentDescription(title);
        if (SakugaUi.on()) {
            // Setting row = manga panel card.
            row.setBackground(SakugaUi.panelCard(this));
            SakugaUi.attachPressOnly(row);
            LinearLayout.LayoutParams rlp =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(dp(16), 0, dp(16), dp(10));
            row.setLayoutParams(rlp);
        } else row.setBackground(ripple(null));
        FrameLayout iconView = new FrameLayout(this);
        ImageView iconImg = Icons.view(this, icon,
            SakugaUi.on() ? Theme.SAKUGA_INK
                : Theme.ACCENT_LIGHT, 20);
        FrameLayout.LayoutParams iilp = new FrameLayout.LayoutParams(dp(20), dp(20));
        iilp.gravity = Gravity.CENTER;
        iconImg.setLayoutParams(iilp);
        iconView.addView(iconImg);
        if (SakugaUi.on()) {
            SakugaUi.PanelDrawable ibg = new SakugaUi.PanelDrawable(
                this, Theme.SAKUGA_RAIL, 8f, false);
            ibg.setShadowDp(0f);
            iconView.setBackground(ibg);
        } else {
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor(Theme.CARD);
            ibg.setStroke(dp(1), Theme.BORDER);
            iconView.setBackground(ibg);
        }
        iconView.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(iconView);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(Theme.TEXT);
        titleView.setTextSize(16);
        if (SakugaUi.on())
            titleView.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(titleView);
        TextView detailView = new TextView(this);
        detailView.setText(detail);
        detailView.setTextColor(MUTED);
        detailView.setTextSize(13);
        detailView.setLineSpacing(0, 1.3f);
        texts.addView(detailView);
        if (detailOut != null && detailOut.length > 0) {
            detailOut[0] = detailView;
        }
        row.addView(texts);
        ImageView chevron = Icons.view(this, R.drawable.ic_chevron_right,
            SakugaUi.on() ? Theme.SAKUGA_INK : MUTED, 20);
        row.addView(chevron);
        row.setOnClickListener(action);
        return row;
    }

    // ---------- About = settings-style list ----------

    private ScrollView buildAboutPage() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        if (SakugaUi.on()) sv.setBackground(
            new SakugaUi.GridDrawable(this));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.TOP);
        if (SakugaUi.on()) col.setBackground(
            new SakugaUi.GridDrawable(this));
        col.setPadding(0, dp(10), 0, dp(28));
        col.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT));

        // Profile header with znode logo tile.
        LinearLayout profile = new LinearLayout(this);
        profile.setOrientation(LinearLayout.HORIZONTAL);
        profile.setGravity(Gravity.CENTER_VERTICAL);
        profile.setPadding(dp(16), dp(12), dp(16), dp(16));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.znode_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("znode logo");
        if (SakugaUi.on()) {
            logo.setBackground(null);
            logo.setPadding(0, 0, 0, 0);
        } else {
            GradientDrawable logoBg = new GradientDrawable();
            logoBg.setCornerRadius(dp(18));
            logoBg.setColor(Theme.CARD_TOP);
            logoBg.setStroke(dp(1), Theme.BORDER);
            logo.setBackground(logoBg);
            logo.setPadding(dp(4), dp(4), dp(4), dp(4));
        }
        logo.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(64)));
        profile.addView(logo);
        LinearLayout ptexts = new LinearLayout(this);
        ptexts.setOrientation(LinearLayout.VERTICAL);
        ptexts.setPadding(dp(14), 0, 0, 0);
        ptexts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        // Tile logo only here too (v12) — no wordmark repeated beside it.
        TextView psub = new TextView(this);
        psub.setText("Installed version " + UpdateCheck.currentVersion(this)
            + " \u2022 free & open source\nAll features free, no plans, no paywall\nIcons: Lucide (ISC License, lucide.dev)");
        psub.setTextColor(MUTED);
        psub.setTextSize(13);
        psub.setLineSpacing(0, 1.3f);
        ptexts.addView(psub);
        profile.addView(ptexts);
        // v33 secret move: tap logo/version header 7 times.
        profile.setClickable(true);
        profile.setOnClickListener(v -> onDevTap());
        col.addView(profile);

        // v32: user controls first, manuals tucked into Guides.
        col.addView(Ui.sectionHeader(this, "You & updates"));
        col.addView(buildOwnerNameRow());

        // v29: manual update check against public GitHub releases.
        TextView[] updateDetailOut = new TextView[1];
        updateRowView = settingsActionRow(R.drawable.ic_rotate_cw,
            "Check for updates",
            "Installed version " + UpdateCheck.currentVersion(this)
            + ". Tap to check GitHub for the latest public release.",
            v -> checkForUpdates(), updateDetailOut);
        updateDetailView = updateDetailOut[0];
        col.addView(updateRowView);

        col.addView(Ui.sectionHeader(this, "App"));
        col.addView(settingsActionRow(R.drawable.ic_download_bold, "Downloads",
            "Files agents give you download to Downloads/znode. "
            + "Tap an APK there to install it (Android asks first).",
            v -> showPage("downloads")));

        // v18 usage rings toggle (default on).
        col.addView(buildUsageToggleRow());

        // v34 Phase 2: headless team engine migration.
        TextView[] engineDetailOut = new TextView[1];
        View engineRow = settingsActionRow(R.drawable.ic_zap, "Team engine",
            EngineProfiles.statusLine(this),
            v -> showTeamEngineSheet(), engineDetailOut);
        engineDetailView = engineDetailOut[0];
        col.addView(engineRow);

        // v44 Phase 6: polish/security/reach (opt-in defaults).
        col.addView(Ui.sectionHeader(this, "Polish & security"));
        col.addView(settingsActionRow(R.drawable.ic_settings,
            "App lock",
            Phase6.lockEnabled(this)
                ? "On — PIN"
                    + (Phase6.biometricEnabled(this)
                        ? " + fingerprint/face when available" : "")
                : "Off — set a PIN, optional fingerprint/face",
            v -> Phase6.showLockSheet(this, this::recreate)));
        col.addView(settingsActionRow(R.drawable.ic_layers,
            "Appearance",
            "Theme " + Theme.modeLabel(Phase6.themeMode(this))
                + " · font " + Math.round(Phase6.fontScale(this) * 100)
                + "%",
            v -> Phase6.showAppearanceSheet(this)));
        col.addView(settingsActionRow(R.drawable.ic_bell,
            "Notifications",
            Phase6.notificationsEnabled(this)
                ? "Team finished/blocked, grouped"
                    + (Phase6.quietEnabled(this)
                        ? ", quiet hours on" : "")
                : "Off",
            v -> Phase6.showNotificationsSheet(this)));
        col.addView(settingsActionRow(R.drawable.ic_pin,
            "Shortcuts",
            "Long-press the znode icon, or pin an agent/team here",
            v -> Phase6.showShortcutsSheet(this, store, teamStore)));
        col.addView(settingsActionRow(R.drawable.ic_activity,
            "Login health & storage",
            "Per-agent profile/legacy state, storage, clear caches "
                + "(logins kept)",
            v -> Phase6.showHealthSheet(this, store)));
        col.addView(settingsActionRow(R.drawable.ic_book_open,
            "Welcome guide",
            "Replay the first-run guide",
            v -> Phase6.showOnboarding(this, this::addAgent)));

        // v42 Phase 4: data layer, user-facing.
        col.addView(Ui.sectionHeader(this, "Data"));
        col.addView(settingsActionRow(R.drawable.ic_search,
            "Search everything",
            "Agents, teams, team messages, tasks and downloaded "
            + "files — one search, on this phone only.",
            v -> showGlobalSearch()));
        col.addView(settingsActionRow(R.drawable.ic_activity,
            "Monitor",
            "Sessions, opens and team rounds for the last 7 days, "
            + "plus usage history. Local only, no analytics server.",
            v -> showMonitor()));
        col.addView(settingsActionRow(R.drawable.ic_share_2,
            "Export backup",
            "Teams, tasks and settings to a file you choose. "
            + "Never passwords, logins or cookies.",
            v -> exportBackup()));
        col.addView(settingsActionRow(R.drawable.ic_folder,
            "Import backup",
            "Merge a znode backup file. Existing teams are kept, "
            + "sign-ins are never touched.",
            v -> importBackup()));

        // v32: all manuals live in one Guides folder.
        col.addView(settingsActionRow(R.drawable.ic_book_open, "Guides",
            "How slots, logins, teams and profiles work — "
            + "open only when you need them.",
            v -> showGuidesSheet()));

        // v33: Advanced = Developer section, hidden by default.
        devSection = new LinearLayout(this);
        devSection.setOrientation(LinearLayout.VERTICAL);
        devSection.addView(Ui.sectionHeader(this, "Developer"));
        devSection.addView(buildDevToggleRow());
        devSection.addView(buildSigningFingerprintRow());
        devSection.addView(buildEngineToggleRow());
        // v38: one-tap self-test so the owner stops hand-testing
        // every build (Ask/repeat/@Mention/Relay/download/update).
        devSection.addView(settingsActionRow(R.drawable.ic_list_checks,
            "Run self-test",
            "One tap checks environment, team Ask twice, @Mention, "
            + "Relay, a tiny download and updates, then shows a "
            + "pass/fail report to screenshot or share. Sends 4 "
            + "short test messages to your team agents.",
            v -> SelfTest.confirmAndRun(this, store, teamStore)));
        devSection.addView(settingsActionRow(R.drawable.ic_rotate_cw,
            "Re-fetch names & pics",
            "Clear fetched identity pics so each slot re-grabs its "
            + "agent name and avatar next time it opens. Logins and "
            + "manual names/pics are kept.",
            v -> refetchIdentities()));
        // v18 session probe (diagnostics-first, manual; dev only
        // until team chat is phone-proven, then remove).
        devSection.addView(settingsActionRow(R.drawable.ic_activity, "Probe: team session",
            "Test whether znode can create, rename, save and reopen a "
            + "dedicated team session in one agent's account — with a "
            + "live checklist. The probe message is sent only into a "
            + "verified session. Run one agent first, then another.",
            v -> probePickSlot()));

        // Diagnostics row (expandable, preserved behavior).
        LinearLayout diagSection = new LinearLayout(this);
        diagSection.setOrientation(LinearLayout.VERTICAL);
        diagSection.setPadding(dp(16), dp(14), dp(16), 0);
        TextView diagTitle = new TextView(this);
        diagTitle.setText("Diagnostics");
        diagTitle.setTextColor(Theme.TEXT);
        diagTitle.setTextSize(16);
        diagTitle.setTypeface(Typeface.DEFAULT_BOLD);
        diagSection.addView(diagTitle);
        TextView diagHint = new TextView(this);
        diagHint.setText("If znode crashes or a name/pic grab fails, the reason is "
            + "recorded here (no chat content). Copy or share this log "
            + "so the exact cause can be fixed.");
        diagHint.setTextColor(MUTED);
        diagHint.setTextSize(13);
        diagHint.setLineSpacing(0, 1.3f);
        diagHint.setPadding(0, dp(3), 0, 0);
        diagSection.addView(diagHint);
        diagnosticsView = new TextView(this);
        diagnosticsView.setTextSize(SakugaUi.on() ? 12 : 11);
        diagnosticsView.setTextColor(MUTED);
        diagnosticsView.setTypeface(Typeface.MONOSPACE);
        diagnosticsView.setTextIsSelectable(true);
        if (SakugaUi.on()) {
            diagnosticsView.setBackground(SakugaUi.panelCard(this));
        } else {
            GradientDrawable diagBg = new GradientDrawable();
            diagBg.setCornerRadius(dp(12));
            diagBg.setColor(CARD);
            diagBg.setStroke(dp(1), Theme.BORDER);
            diagnosticsView.setBackground(diagBg);
        }
        diagnosticsView.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams diagLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        diagLp.setMargins(0, dp(10), 0, 0);
        diagnosticsView.setLayoutParams(diagLp);
        diagSection.addView(diagnosticsView);
        LinearLayout diagRow = new LinearLayout(this);
        diagRow.setOrientation(LinearLayout.HORIZONTAL);
        diagRow.setPadding(0, dp(10), 0, 0);
        diagRow.addView(diagButton("Copy log", v -> copyDiagnostics()));
        diagRow.addView(diagButton("Share log", v -> shareDiagnostics()));
        diagRow.addView(diagButton("Clear", v -> {
            Diagnostics.clear();
            refreshDiagnostics();
        }));
        diagSection.addView(diagRow);
        TextView probeTitle = new TextView(this);
        probeTitle.setText("Last probe checklist");
        probeTitle.setTextColor(Theme.TEXT);
        probeTitle.setTextSize(14);
        probeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        probeTitle.setPadding(0, dp(16), 0, dp(6));
        diagSection.addView(probeTitle);
        probeStatusView = new TextView(this);
        probeStatusView.setTextSize(12);
        probeStatusView.setTextColor(MUTED);
        probeStatusView.setLineSpacing(0, 1.35f);
        probeStatusView.setTextIsSelectable(true);
        GradientDrawable probeBg = new GradientDrawable();
        probeBg.setCornerRadius(dp(12));
        probeBg.setColor(CARD);
        probeBg.setStroke(dp(1), Theme.BORDER);
        probeStatusView.setBackground(probeBg);
        probeStatusView.setPadding(dp(12), dp(10), dp(12), dp(10));
        diagSection.addView(probeStatusView);
        devSection.addView(diagSection);
        devSection.setVisibility(Phase7.devDiagnosticsVisible(
            devModeEnabled()) ? View.VISIBLE : View.GONE);
        col.addView(devSection);

        sv.addView(col);
        return sv;
    }



    // ---------- v42 Phase 4: search / monitor / backup ----------

    private void showGlobalSearch() {
        LinearLayout col = Ui.sheetColumn(this, "Search everything",
            "Agents, teams, messages, tasks and files");
        EditText input = new EditText(this);
        input.setHint("Type to search…");
        input.setSingleLine(true);
        Ui.styleInput(input);
        col.addView(input);
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        col.addView(results);
        android.app.Dialog dialog = Ui.showSheet(this, col);
        final int[] searchGen = {0};
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c,
                    int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c,
                    int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) {
                String q = e.toString().trim();
                final int gen = ++searchGen[0];
                if (pendingSearch != null)
                    searchHandler.removeCallbacks(pendingSearch);
                if (q.length() < 2) {
                    results.removeAllViews();
                    return;
                }
                // v47 debounce: one search per pause, not per key.
                pendingSearch = () -> {
                lastSearchRunAt = System.currentTimeMillis();
                new Thread(() -> {
                    long t0 = System.currentTimeMillis();
                    java.util.List<DataDb.Hit> hits =
                        DataDb.get(MainActivity.this)
                            .search(MainActivity.this, q, 40);
                    lastSearchTookMs =
                        System.currentTimeMillis() - t0;
                    runOnUiThread(() -> {
                        if (gen != searchGen[0] || isFinishing()
                                || isDestroyed()
                                || !dialog.isShowing()) return;
                        results.removeAllViews();
                        if (hits.isEmpty()) {
                            TextView none = new TextView(MainActivity.this);
                            none.setText("No matches for \u201c" + q + "\u201d");
                            none.setTextColor(MUTED);
                            none.setPadding(dp(4), dp(12), dp(4), dp(12));
                            results.addView(none);
                            return;
                        }
                        for (DataDb.Hit h : hits) {
                            TextView row = new TextView(MainActivity.this);
                            row.setText(h.kind + " · " + h.title + "\n"
                                + h.snippet);
                            row.setTextColor(Theme.TEXT);
                            row.setTextSize(14);
                            row.setLineSpacing(0, 1.3f);
                            row.setMinHeight(dp(48));
                            row.setPadding(dp(10), dp(10), dp(10), dp(10));
                            row.setOnClickListener(v -> {
                                dialog.dismiss();
                                openSearchHit(h, q);
                            });
                            results.addView(row);
                        }
                    });
                }).start();
                };
                searchHandler.postDelayed(pendingSearch, 250);
            }
        });
        input.requestFocus();
    }

    private void openSearchHit(DataDb.Hit h, String query) {
        try {
            DataDb.get(this).logActivity("search_open", h.kind);
            if ("agent".equals(h.kind)) {
                openSlotNormal(Integer.parseInt(h.ref));
            } else if ("file".equals(h.kind)) {
                showPage("downloads");
                TopToast.show(this, "File: " + h.title, false);
            } else if (teamStore.teamById(h.ref) != null) {
                openTeam(h.ref);
                if (query != null && !query.isEmpty())
                    teamPage.highlightSearch(query);
            } else {
                showPage("slots");
            }
        } catch (Throwable ignored) { showPage("slots"); }
    }

    private void showMonitor() {
        new Thread(() -> {
            DataDb db = DataDb.get(this);
            String counts = db.countsLine(this);
            int[] opens = db.activityLast7("app_open");
            int[] slots = db.activityLast7("slot_open");
            int[] rounds = db.activityLast7("team_round");
            StringBuilder usage = new StringBuilder();
            for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                if (!store.isNamedAgent(s)) continue;
                UsageStore.Entry e = UsageStore.get(this, s);
                usage.append(store.name(s)).append(": ")
                    .append(V47.usageAgeLabel(e.percent, e.updated,
                        System.currentTimeMillis(),
                        SilentUsage.isUpdating(s),
                        SilentUsage.lastFailed(s)))
                    .append(" used, resets ")
                    .append(e.reset.isEmpty() ? "unknown" : e.reset)
                    .append(" · last 7 days ");
                for (Object[] d : UsageStore.last7Days(e)) {
                    int p = (Integer) d[1];
                    usage.append(p < 0 ? "-- " : p + "% ");
                }
                usage.append("\n");
            }
            String body = counts + "\n\nLast 7 days (oldest → today)\n"
                + "App opens:  " + barLine(opens) + "\n"
                + "Agent opens: " + barLine(slots) + "\n"
                + "Team rounds: " + barLine(rounds) + "\n\n"
                + "Usage history\n" + usage;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                Ui.builder(this)
                .setTitle("Monitor")
                .setMessage(body)
                .setPositiveButton("Close", null).show();
            });
        }).start();
    }

    private static String barLine(int[] days) {
        StringBuilder sb = new StringBuilder();
        for (int n : days) {
            sb.append(n == 0 ? "· " : "▮".repeat(Math.min(8, n)) + n + " ");
        }
        return sb.toString().trim();
    }

    private void exportBackup() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "znode-backup.json");
        try { startActivityForResult(i, 2002); }
        catch (Exception e) {
            shareBackupText();
        }
    }

    private void shareBackupText() {
        try {
            String json = BackupData.buildExport(this).toString(2);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("application/json");
            send.putExtra(Intent.EXTRA_SUBJECT, "znode backup");
            send.putExtra(Intent.EXTRA_TEXT, json);
            startActivity(Intent.createChooser(send, "Export backup"));
        } catch (Throwable t) {
            TopToast.show(this, "Export failed safely", true);
        }
    }

    private void importBackup() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try { startActivityForResult(i, 2003); }
        catch (Exception e) {
            TopToast.show(this, "No file picker available", true);
        }
    }

    private void handleBackupResult(int requestCode, Uri uri) {
        new Thread(() -> {
            String message;
            try {
                if (requestCode == 2002) {
                    String json = BackupData.buildExport(this).toString(2);
                    try (java.io.OutputStream out =
                            getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new IllegalStateException(
                            "could not open export file");
                        out.write(json.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                    }
                    DataDb.get(this).logActivity("export", "");
                    message = "Backup exported — teams, tasks and "
                        + "settings only, no logins.";
                } else {
                    // Decode once at the end: decoding per chunk
                    // corrupted multi-byte characters split across
                    // the 8 KB boundary (v46 audit).
                    java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                    try (InputStream in =
                            getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IllegalStateException(
                            "could not open backup file");
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            bos.write(buf, 0, n);
                            if (bos.size() > 8 * 1024 * 1024) {
                                throw new IllegalStateException(
                                    "backup file too large");
                            }
                        }
                    }
                    BackupData.ImportResult r = BackupData.importMerge(
                        this, new JSONObject(bos.toString(
                            java.nio.charset.StandardCharsets.UTF_8
                                .name())));
                    message = r.summary();
                }
            } catch (Throwable t) {
                message = "Backup step failed safely: " + t.getMessage();
            }
            String msg = message;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                TopToast.show(this, msg, false);
                try { teamStore.reload(); buildGrid(); }
                catch (Throwable ignored) { }
            });
        }).start();
    }

    // ---------- v33 developer mode ----------
    private boolean devModeEnabled() {
        return getSharedPreferences("znode_dev", MODE_PRIVATE)
            .getBoolean("enabled", false);
    }
    private void setDevMode(boolean on) {
        getSharedPreferences("znode_dev", MODE_PRIVATE).edit()
            .putBoolean("enabled", on).apply();
        if (devSection != null) devSection.setVisibility(
            Phase7.devDiagnosticsVisible(on)
                ? View.VISIBLE : View.GONE);
        if (devToggle != null && devToggle.isChecked() != on) {
            devToggleSyncing = true; devToggle.setChecked(on);
            devToggleSyncing = false;
        }
        Diagnostics.log("dev-mode " + (on ? "enabled" : "disabled"));
    }
    private void onDevTap() {
        if (devModeEnabled()) {
            TopToast.show(this, "Developer mode is already on", false);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - devTapLastAt > 3000) devTapCount = 0;
        devTapLastAt = now;
        devTapCount++;
        int left = 7 - devTapCount;
        if (left <= 0) {
            devTapCount = 0;
            setDevMode(true);
            TopToast.show(this, "Developer mode on — probe & diagnostics "
                + "are at the bottom of Settings", false);
            refreshDiagnostics();
        } else if (left <= 4) {
            TopToast.show(this, left + (left == 1 ? " step" : " steps")
                + " away from developer mode", false);
        }
    }
    private View buildDevToggleRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(this);
        t.setText("Developer mode"); t.setTextColor(Theme.TEXT);
        t.setTextSize(16); texts.addView(t);
        TextView d = new TextView(this);
        d.setText("Probe, diagnostics and re-fetch tools. Turn off "
            + "for the clean normal Settings.");
        d.setTextColor(MUTED); d.setTextSize(13);
        d.setLineSpacing(0, 1.3f); texts.addView(d);
        row.addView(texts);
        devToggle = new android.widget.Switch(this);
        Ui.styleSwitch(devToggle);
        devToggle.setChecked(devModeEnabled());
        devToggle.setOnCheckedChangeListener((b, on) -> {
            if (devToggleSyncing) return;
            setDevMode(on);
            TopToast.show(this, on ? "Developer mode on"
                : "Developer mode off — Settings is clean again", false);
        });
        row.addView(devToggle);
        sakugaSettingsPanel(row);
        return row;
    }
    // v37 dev only: signer cert SHA-256 fingerprint (read from
    // PackageManager at runtime, no keystore access) so a release
    // APK's signer can be compared by eye, plus the backup rule.
    private View buildSigningFingerprintRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView t = new TextView(this);
        t.setText("Signing cert SHA-256");
        t.setTextColor(Theme.TEXT);
        t.setTextSize(16);
        row.addView(t);
        String fp = UpdateCheck.ownSignerFingerprint(this);
        TextView d = new TextView(this);
        d.setText((fp.isEmpty() ? "Could not read signing info." : fp)
            + "\nBack up signing keystore in 2+ places \u2014 loss "
            + "ends install-over updates.");
        d.setTextColor(MUTED);
        d.setTextSize(12);
        d.setTypeface(Typeface.MONOSPACE);
        d.setTextIsSelectable(true);
        d.setLineSpacing(0, 1.35f);
        d.setPadding(0, dp(3), 0, 0);
        row.addView(d);
        sakugaSettingsPanel(row);
        return row;
    }
    private void refetchIdentities() {
        int cleared = 0;
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            try {
                if (store.identityFile(slot).delete()) cleared++;
            } catch (Throwable ignored) { }
        }
        Diagnostics.log("dev identity refetch cleared=" + cleared);
        TopToast.show(this, "Fetched names/pics cleared for " + cleared
            + " slot(s) — open each agent to re-fetch", false);
        buildGrid();
    }

    // ---------- v34 team engine ----------
    private void refreshEngineRow() {
        if (engineDetailView != null)
            engineDetailView.setText(EngineProfiles.statusLine(this));
    }

    private void showTeamEngineSheet() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        int migratedNamed = 0;
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (!store.isNamedAgent(slot)) continue;
            final int s2 = slot;
            boolean done = EngineProfiles.migrated(this, slot);
            if (done) migratedNamed++;
            String detected = EngineProfiles.detectedName(this, slot);
            boolean mismatch = EngineProfiles.identityMismatch(
                this, slot, store.name(slot));
            AvatarView av = new AvatarView(this);
            av.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), false);
            av.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
            String sub;
            if (!done) {
                sub = "Migrate: sign in once, teams/settings kept.";
            } else if (mismatch) {
                sub = "⚠️ Signed in as " + detected + " — wrong account? "
                    + "Tap to swap or reset.";
            } else if (!detected.isEmpty()) {
                sub = "✓ migrated · signed in as " + detected
                    + ". Tap for options.";
            } else {
                sub = "✓ migrated · identity not verified. "
                    + "Tap for options.";
            }
            items.add(new Ui.MenuItem(0,
                store.name(slot) + (done ? "  ✓ migrated" : ""),
                sub, mismatch, av, () -> {
                    if (EngineProfiles.migrated(this, s2))
                        showProfileOptions(s2);
                    else openProfileLogin(s2);
                }));
        }
        if (items.isEmpty()) {
            TopToast.show(this, "Add an agent first, then migrate it here.",
                false);
            return;
        }
        if (migratedNamed >= 2) {
            items.add(new Ui.MenuItem(R.drawable.ic_users,
                "Swap two profiles",
                "Logged into each other's sections? Exchange profile "
                + "assignments — no re-login needed.",
                () -> pickSwapFirst()));
        }
        Ui.menuSheet(this, "Team engine",
            EngineProfiles.statusLine(this), items);
    }

    private void openProfileLogin(int slot) {
        Intent i = new Intent(this, ProfileLoginActivity.class);
        i.putExtra("slot", slot);
        i.putExtra("name", store.name(slot));
        startActivity(i);
    }

    // v35: per-agent profile options (identity guard fixes).
    private void showProfileOptions(int slot) {
        String detected = EngineProfiles.detectedName(this, slot);
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_rotate_cw,
            "Sign in again",
            "Re-check who is signed into " + store.name(slot)
            + "'s section.", () -> openProfileLogin(slot)));
        items.add(new Ui.MenuItem(R.drawable.ic_users,
            "Swap with another agent",
            "Exchange this profile with another migrated agent.",
            () -> pickSwapPartner(slot)));
        items.add(new Ui.MenuItem(R.drawable.ic_trash,
            "Reset profile login",
            "Clear this profile's sign-in only. Old slot login, teams "
            + "and settings are untouched.",
            true, null, () -> Ui.builder(this)
                .setTitle("Reset " + store.name(slot)
                    + "'s profile login?")
                .setMessage("This clears the team-engine sign-in for "
                    + store.name(slot) + " so you can sign in with the "
                    + "right account. The old slot login and everything "
                    + "else stay untouched.")
                .setPositiveButton("Reset", (d, w) -> {
                    EngineProfiles.resetProfile(this, slot);
                    refreshEngineRow();
                    TopToast.show(this, store.name(slot)
                        + " profile reset — tap the agent to sign in "
                        + "with the right account", false);
                    showTeamEngineSheet();
                })
                .setNegativeButton("Cancel", null).show()));
        Ui.menuSheet(this, store.name(slot) + " profile",
            detected.isEmpty() ? "Identity not verified yet."
                : "Signed in as " + detected + ".", items);
    }

    private void pickSwapFirst() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (!store.isNamedAgent(slot)
                    || !EngineProfiles.migrated(this, slot)) continue;
            final int s2 = slot;
            items.add(new Ui.MenuItem(R.drawable.ic_users,
                store.name(slot), swapSubtitle(slot),
                () -> pickSwapPartner(s2)));
        }
        Ui.menuSheet(this, "Swap profiles",
            "Pick the first agent.", items);
    }

    private String swapSubtitle(int slot) {
        String detected = EngineProfiles.detectedName(this, slot);
        return detected.isEmpty() ? "Identity not verified"
            : "Signed in as " + detected;
    }

    private void pickSwapPartner(int first) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int slot = 1; slot <= SlotStore.SLOT_COUNT; slot++) {
            if (slot == first || !store.isNamedAgent(slot)
                    || !EngineProfiles.migrated(this, slot)) continue;
            final int s2 = slot;
            items.add(new Ui.MenuItem(R.drawable.ic_users,
                "Swap " + store.name(first) + " ↔ " + store.name(slot),
                swapSubtitle(slot), () -> Ui.builder(this)
                    .setTitle("Swap profiles?")
                    .setMessage(store.name(first) + " and "
                        + store.name(s2) + " exchange team-engine "
                        + "profiles. No re-login; old slot logins, "
                        + "teams and settings are untouched.")
                    .setPositiveButton("Swap", (d, w) -> {
                        EngineProfiles.swapProfiles(this, first, s2);
                        MuseWebEngine.invalidate(first);
                        MuseWebEngine.invalidate(s2);
                        // v53 arch audit: swap must evict warm
                        // pages + posters, else other account's
                        // snapshot can flash as poster.
                        WarmAgentCache.evict(first);
                        WarmAgentCache.evict(s2);
                        refreshEngineRow();
                        TopToast.show(this, "Profiles swapped: "
                            + store.name(first) + " ↔ "
                            + store.name(s2) + " ✓", false);
                        showTeamEngineSheet();
                    })
                    .setNegativeButton("Cancel", null).show()));
        }
        if (items.isEmpty()) {
            TopToast.show(this, "Migrate another agent first, then swap.",
                false);
            return;
        }
        Ui.menuSheet(this, "Swap " + store.name(first) + " with…",
            swapSubtitle(first), items);
    }

    private View buildEngineToggleRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(this);
        t.setText("Headless team engine"); t.setTextColor(Theme.TEXT);
        t.setTextSize(16); texts.addView(t);
        TextView d = new TextView(this);
        d.setText("On: migrated agents reply in the team room (parallel, "
            + "max 2). Off: old slot-screen path for every round.");
        d.setTextColor(MUTED); d.setTextSize(13);
        d.setLineSpacing(0, 1.3f); texts.addView(d);
        row.addView(texts);
        android.widget.Switch sw = new android.widget.Switch(this);
        Ui.styleSwitch(sw);
        sw.setChecked(EngineProfiles.enabled(this));
        sw.setOnCheckedChangeListener((b, on) -> {
            EngineProfiles.setEnabled(this, on);
            refreshEngineRow();
            TopToast.show(this, on ? "Headless team engine on"
                : "Headless off — team rounds use old slot screens", false);
        });
        row.addView(sw);
        sakugaSettingsPanel(row);
        return row;
    }

    // v32: Guides folder — manuals as expandable sub-sections in
    // their own sheet, out of the main settings list.
    private void showGuidesSheet() {
        LinearLayout col = Ui.sheetColumn(this, "Guides",
            "Tap a topic to expand it.");
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, 0);
        list.addView(settingsRow(R.drawable.ic_layers, "How slots work",
            "Each slot is a separate Muse login kept apart by Android itself "
            + "(own process + own browser storage), so agents stay signed into "
            + "different accounts at the same time."));
        list.addView(settingsRow(R.drawable.ic_mail, "Login tip",
            "Use email + code to log in. Google sign-in is blocked inside "
            + "in-app browsers by Google's own policy, so the Google button may fail."));
        list.addView(settingsRow(R.drawable.ic_users, "Agents, names & pics",
            "Long-press a chat row or rail avatar to open the profile editor: "
            + "name, role, accent shade and pic. The app fetches the real "
            + "avatar from the Muse page — including its movement when the "
            + "video source is reachable; your gallery pic always wins."));
        list.addView(settingsRow(R.drawable.ic_message_circle, "Teams",
            "Make as many named teams as you like (blue + button); an agent "
            + "can be in several teams. Each team has its own chat, task board "
            + "and roster intro, so members know each other. Ask team, Relay, "
            + "@Mention, or dedicate tasks to an owner. Long-press a team row "
            + "to rename, change members or delete. Stored only on this phone."));
        list.addView(settingsRow(R.drawable.ic_settings, "App lock & theme",
            "Settings \u2192 Polish & security: optional PIN + "
            + "fingerprint/face lock, Dark / Nord / Sakuga \u00b7 Ocean Soda / System theme "
            + "and font size. Theme applies right away."));
        list.addView(settingsRow(R.drawable.ic_bell, "Notifications & shortcuts",
            "Team finished/blocked notifications are grouped and "
            + "quiet-hours aware. Long-press the znode home-screen "
            + "icon for agent/team shortcuts, or pin them from "
            + "Settings \u2192 Shortcuts."));
        list.addView(settingsRow(R.drawable.ic_activity, "Login health & storage",
            "Settings \u2192 Login health & storage shows profile "
            + "vs legacy state per agent. Clear caches keeps "
            + "cookies and logins. Legacy slot screens stay as "
            + "fallback until every agent is migrated."));
        list.addView(settingsRow(R.drawable.ic_users, "Muse Network",
            "If Muse Network is enabled on an account, it appears "
            + "as its own tab inside that agent (Library moves to "
            + "the spaces section; tabs can be reordered, so znode "
            + "never assumes a tab position). Open the agent and "
            + "tap Network there yourself — connections, invites "
            + "and sharing stay in Muse's own approval flow. "
            + "znode teams are a separate local relay on this "
            + "phone; znode never auto-connects, auto-accepts or "
            + "auto-approves anything on Muse Network."));
        list.addView(settingsRow(R.drawable.ic_rotate_cw,
            "Updates & rollback", Phase7.rollbackNote()));
        list.addView(settingsRow(R.drawable.ic_rotate_cw, "If a slot feels stuck",
            "Use \u22ee menu \u2192 Reload page. If Muse still misbehaves, \u22ee \u2192 Close slot "
            + "frees its memory without deleting the login, then open it again."));
        scroll.addView(list);
        col.addView(scroll);
        Ui.showSheet(this, col);
    }

    private View settingsRow(int icon, String title, String detail) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setClickable(true);
        row.setBackground(ripple(null));
        FrameLayout iconView = new FrameLayout(this);
        ImageView iconImg = Icons.view(this, icon, Theme.ACCENT_LIGHT, 20);
        FrameLayout.LayoutParams iilp = new FrameLayout.LayoutParams(dp(20), dp(20));
        iilp.gravity = Gravity.CENTER;
        iconImg.setLayoutParams(iilp);
        iconView.addView(iconImg);
        if (SakugaUi.on()) {
            SakugaUi.PanelDrawable ibg = new SakugaUi.PanelDrawable(
                this, Theme.SAKUGA_RAIL, 8f, false);
            ibg.setShadowDp(0f);
            iconView.setBackground(ibg);
        } else {
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor(Theme.CARD);
            ibg.setStroke(dp(1), Theme.BORDER);
            iconView.setBackground(ibg);
        }
        iconView.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(iconView);
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(Theme.TEXT);
        titleView.setTextSize(16);
        titleView.setPadding(dp(14), 0, 0, 0);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(titleView);
        ImageView chevron = Icons.view(this, R.drawable.ic_chevron_right,
            MUTED, 20);
        row.addView(chevron);
        wrap.addView(row);
        TextView detailView = new TextView(this);
        detailView.setText(detail);
        detailView.setTextColor(MUTED);
        detailView.setTextSize(14);
        detailView.setLineSpacing(0, 1.3f);
        detailView.setPadding(dp(70), 0, dp(16), dp(12));
        detailView.setVisibility(View.GONE);
        wrap.addView(detailView);
        row.setOnClickListener(v -> {
            boolean open = detailView.getVisibility() != View.VISIBLE;
            detailView.setVisibility(open ? View.VISIBLE : View.GONE);
            chevron.animate().rotation(open ? 90f : 0f).setDuration(160).start();
        });
        return wrap;
    }

    private Button diagButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Theme.TEXT);
        b.setTextSize(13);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(11));
        bg.setColor(Theme.INPUT);
        bg.setStroke(dp(1), Theme.BORDER);
        b.setBackground(ripple(bg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void refreshDiagnostics() {
        refreshProbeStatus();
        if (usageToggle != null) {
            boolean show = UsageStore.showRings(this);
            if (usageToggle.isChecked() != show) {
                usageToggleSyncing = true;
                usageToggle.setChecked(show);
                usageToggleSyncing = false;
            }
        }
        if (diagnosticsView == null) return;
        try {
            String log = Diagnostics.read();
            if (log.length() > 6000) log = "…\n" + log.substring(log.length() - 6000);
            diagnosticsView.setText(log);
        } catch (Throwable e) {
            diagnosticsView.setText("(diagnostics unavailable: " + e + ")");
        }
    }

    private void copyDiagnostics() {
        try {
            android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                "znode diagnostics", Diagnostics.read()));
            TopToast.show(this, "Diagnostics log copied", false);
        } catch (Throwable e) {
            TopToast.show(this, "Copy failed", false);
        }
    }

    private void shareDiagnostics() {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "znode diagnostics");
            i.putExtra(Intent.EXTRA_TEXT, Diagnostics.read());
            startActivity(Intent.createChooser(i, "Share diagnostics log"));
        } catch (Throwable e) {
            TopToast.show(this, "No app available to share with", false);
        }
    }

    @Override public void onBackPressed() {
        if (downloadBubble != null && downloadBubble.handleBack()) return;
        if ("team".equals(currentTab) && teamPage != null
                && teamPage.handleBack()) return;
        if ("slots".equals(currentTab) && searchInput != null
                && searchInput.getVisibility() == View.VISIBLE) {
            searchInput.setVisibility(View.GONE);
            searchInput.setText("");
            searchQuery = "";
            homeDirty = true;
            buildGrid();
            return;
        }
        String back = navStack.back();
        if (back != null) {
            navigateDest(back);
            return;
        }
        if (!"slots".equals(currentTab)) { showRoot("slots"); return; }
        super.onBackPressed();
    }

    @Override protected void onPause() {
        SilentUsage.clearForeground(this);
        Phase6.setForeground(false, "");
        Phase6.noteBackground(this);
        super.onPause();
        if (teamPage != null) teamPage.onHostPause();
        if (downloadBubble != null) downloadBubble.stop();
        downloadsHandler.removeCallbacks(downloadsPoll);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // v50: moderate/UI-hidden/background keep warm pages;
        // only severe pressure drops parked non-visible pages.
        WarmAgentCache.trimForLevel(level, false, -1);
        SilentUsage.trim();
    }

    @Override public void onLowMemory() {
        super.onLowMemory();
        WarmAgentCache.trimForLevel(V50.TRIM_COMPLETE, true, -1);
        SilentUsage.trim();
    }

    @Override protected void onDestroy() {
        // v51 arch audit: Main had no onDestroy; static usage
        // listener + handlers retained dead activity.
        SilentUsage.clearListener(this);
        SilentUsage.clearForeground(this);
        downloadsHandler.removeCallbacksAndMessages(null);
        searchHandler.removeCallbacksAndMessages(null);
        if (downloadBubble != null) downloadBubble.stop();
        if (teamPage != null) teamPage.onHostDestroy();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        Phase6.setForeground(true,
            "team".equals(currentTab) ? currentTeamId : "");
        Phase6.maybeLock(this);
        if (pendingRouteSlot > 0 && !Phase6.lockDue(this)) {
            final int os = pendingRouteSlot;
            final String ou = pendingRouteUrl;
            final String ot = pendingRouteTeam;
            pendingRouteSlot = 0; pendingRouteUrl = "";
            pendingRouteTeam = "";
            new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (ou != null && TeamLinkStore.isSessionUrl(ou)) {
                        if (!ot.isEmpty() && teamStore.teamExists(ot)) {
                            currentTeamId = ot;
                            currentTab = "team";
                            teamPage.setTeam(ot);
                        }
                        openLinkedSession(os, ou);
                    } else openSlot(os, null);
                }, 350);
        }
        if (!pendingReturnDest.isEmpty()) {
            String dest = pendingReturnDest;
            pendingReturnDest = "";
            if (!dest.equals(V47.dest(currentTab, currentTeamId)))
                navigateDest(dest);
        }
        SilentUsage.setForeground(this);
        SilentUsage.setListener(this, slot -> {
            homeDirty = true;
            if ("slots".equals(currentTab)) buildGrid();
            else buildRailAgents();
        });
        // v50 Main foreground: stale (>60m) usage for ALL
        // migrated agents sequentially (backoff cannot block
        // the first trigger), then sequentially re-warm any
        // migrated agent not parked (trim/process-death
        // recovery) without hijacking the home UI.
        SilentUsage.refreshStale(this);
        WarmAgentCache.rewarm(this);
        Diagnostics.log("warm-cache main-resume "
            + WarmAgentCache.stats());
        Phase6.refreshShortcuts(this, store, teamStore);
        if (downloadBubble != null) downloadBubble.start();
        try { teamStore.reload(); } catch (Throwable ignored) { }
        if ("slots".equals(currentTab)) {
            try { buildGrid(); } catch (Throwable e) {
                Diagnostics.log("home buildGrid failed: " + e);
            }
        } else {
            try { buildRailAgents(); } catch (Throwable ignored) { }
        }
        try { teamPage.onResumeCheck(); } catch (Throwable e) {
            Diagnostics.log("team onResumeCheck failed: " + e);
        }
        refreshEngineRow();
        if ("about".equals(currentTab)) refreshDiagnostics();
        if ("downloads".equals(currentTab)) {
            refreshDownloads();
            downloadsHandler.removeCallbacks(downloadsPoll);
            downloadsHandler.postDelayed(downloadsPoll, 700);
        }
    }

    // ---------- Slot launching (TeamPage.Host) ----------

    @Override public void openSlotNormal(int slot) {
        openSlot(slot, null);
    }

    @Override public void launchSlotForTeam(int slot) {
        openSlot(slot, "team");
    }

    @Override public void openLinkedSession(int slot, String url) {
        store.markOpened(slot);
        Phase6.noteInternalNav();
        pendingReturnDest = V47.dest(currentTab, currentTeamId);
        Intent i = new Intent(this, EngineProfiles.migrated(this, slot)
            ? AgentActivity.class : SlotStore.slotClass(slot));
        i.putExtra("returnTo", pendingReturnDest);
        i.putExtra("slot", slot);
        i.putExtra("mode", "open-url");
        i.putExtra("openUrl", url);
        String[] names = new String[SlotStore.SLOT_COUNT];
        String[] roles = new String[SlotStore.SLOT_COUNT];
        int[] colors = new int[SlotStore.SLOT_COUNT];
        boolean[] manualNames = new boolean[SlotStore.SLOT_COUNT];
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            names[s - 1] = store.name(s);
            roles[s - 1] = store.role(s);
            colors[s - 1] = store.color(s);
            manualNames[s - 1] = store.nameIsManual(s);
        }
        i.putExtra("names", names);
        i.putExtra("manualNames", manualNames);
        i.putExtra("roles", roles);
        i.putExtra("colors", colors);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    void openSlot(int slot, String mode) { openSlot(slot, mode, null); }

    void openSlot(int slot, String mode, String downloadId) {
        store.markOpened(slot);
        Phase6.noteInternalNav();
        pendingReturnDest = V47.dest(currentTab, currentTeamId);
        try { DataDb.get(this).logActivity("slot_open",
            store.name(slot)); } catch (Throwable ignored) { }
        // v47: migrated agents open in the one main-task
        // AgentActivity (one Recents card); unmigrated keep the
        // legacy slot process (excluded from Recents).
        Intent i = new Intent(this, EngineProfiles.migrated(this, slot)
            ? AgentActivity.class : SlotStore.slotClass(slot));
        i.putExtra("returnTo", pendingReturnDest);
        i.putExtra("slot", slot);
        if (mode != null) i.putExtra("mode", mode);
        if (downloadId != null) i.putExtra("downloadId", downloadId);
        String[] names = new String[SlotStore.SLOT_COUNT];
        String[] roles = new String[SlotStore.SLOT_COUNT];
        int[] colors = new int[SlotStore.SLOT_COUNT];
        boolean[] manualNames = new boolean[SlotStore.SLOT_COUNT];
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            names[s - 1] = store.name(s);
            roles[s - 1] = store.role(s);
            colors[s - 1] = store.color(s);
            manualNames[s - 1] = store.nameIsManual(s);
        }
        i.putExtra("names", names);
        i.putExtra("manualNames", manualNames);
        i.putExtra("roles", roles);
        i.putExtra("colors", colors);
        startActivity(i);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    // ---------- TeamPage.Host callbacks ----------

    @Override public void editAgentProfile(int slot) { showProfileEditor(slot); }

    @Override public void onTeamDataChanged() {
        homeDirty = true;
        if ("slots".equals(currentTab)) {
            try { buildGrid(); } catch (Throwable ignored) { }
        }
    }

    @Override public void teamMenu(String teamId) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_message_circle, "Open team",
            "Go to the team room", () -> openTeam(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_file_text, "Rename team",
            teamStore.teamName(teamId), () -> renameTeamDialog(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Edit members",
            "Choose which agents are in this team",
            () -> editTeamMembersDialog(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Delete team",
            "Chat history and tasks on this phone are deleted",
            true, null, () -> deleteTeam(teamId)));
        Ui.menuSheet(this, teamStore.teamName(teamId), null, items);
    }

    // v10 TeamPage.Host: normal-chat header back + info-sheet actions.
    @Override public void goBack() { onBackPressed(); }

    @Override public void openTeamEngineSettings() {
        showPage("about");
        showTeamEngineSheet();
    }

    @Override public void renameTeam(String teamId) { renameTeamDialog(teamId); }

    @Override public void editTeamMembers(String teamId) {
        editTeamMembersDialog(teamId);
    }

    @Override public void deleteTeam(String teamId) {
        String name = teamStore.teamName(teamId);
        Ui.builder(this)
            .setTitle("Delete " + name + "?")
            .setMessage("This team's chat history and tasks on this "
                + "phone are deleted. Agents and their logins are "
                + "not touched.")
            .setPositiveButton("Delete", (dd, w) -> {
                teamStore.deleteTeam(teamId);
                JSONObject first = teamStore.firstTeam();
                currentTeamId = first == null
                    ? TeamStore.DEFAULT_TEAM_ID
                    : first.optString("id", TeamStore.DEFAULT_TEAM_ID);
                teamPage.setTeam(currentTeamId);
                showPage("slots");
                buildGrid();
                TopToast.show(this, "Team deleted", false);
            })
            .setNegativeButton("Cancel", null).show();
    }

    private List<Integer> namedSlots() {
        List<Integer> out = new ArrayList<>();
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (store.isNamedAgent(s)) out.add(s);
        }
        return out;
    }

    private void createTeamDialog() {
        List<Integer> slots = namedSlots();
        if (slots.isEmpty()) {
            TopToast.show(this, "Connect an agent first, then make a team", false);
            return;
        }
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        EditText nameInput = new EditText(this);
        nameInput.setHint("Team name (e.g. Agency Team)");
        nameInput.setSingleLine(true);
        Ui.styleInput(nameInput);
        col.addView(nameInput);
        TextView label = new TextView(this);
        label.setText("Members");
        label.setTextColor(MUTED);
        label.setTextSize(13);
        label.setPadding(0, dp(12), 0, dp(4));
        col.addView(label);
        List<CheckBox> boxes = new ArrayList<>();
        for (int slot : slots) {
            CheckBox cb = new CheckBox(this);
            String role = store.role(slot).trim();
            cb.setText(store.name(slot) + (role.isEmpty() ? "" : "  •  " + role));
            Ui.styleCheckBox(cb);
            cb.setChecked(true);
            col.addView(cb);
            boxes.add(cb);
        }
        AlertDialog dlg = Ui.builder(this)
            .setTitle("Make team")
            .setView(col)
            .setPositiveButton("Make", null)
            .setNegativeButton("Cancel", null)
            .create();
        dlg.show();
        // v30 tester-sim: validate without dismissing, so a
        // 0-member tap does not lose the typed team name.
        dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                String name = nameInput.getText().toString().trim();
                if (name.isEmpty()) name = "New Team";
                List<Integer> members = new ArrayList<>();
                for (int i = 0; i < slots.size(); i++) {
                    if (boxes.get(i).isChecked()) members.add(slots.get(i));
                }
                if (members.isEmpty()) {
                    // Inline: TopToast hides behind the dialog.
                    nameInput.setError("Pick at least one member");
                    return;
                }
                String id = teamStore.createTeam(name, members);
                dlg.dismiss();
                buildGrid();
                if (id != null) openTeam(id);
            });
    }

    private void renameTeamDialog(String teamId) {
        EditText input = new EditText(this);
        input.setText(teamStore.teamName(teamId));
        input.setSelection(input.getText().length());
        input.setSingleLine(true);
        Ui.styleInput(input);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        col.addView(input);
        AlertDialog renameDlg = Ui.builder(this)
            .setTitle("Rename team")
            .setView(col)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create();
        renameDlg.show();
        renameDlg.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                if (input.getText().toString().trim().isEmpty()) {
                    input.setError("Team name can't be empty");
                    return;
                }
                teamStore.renameTeam(teamId, input.getText().toString());
                renameDlg.dismiss();
                teamPage.refreshAll();
                buildGrid();
            });
    }

    private void editTeamMembersDialog(String teamId) {
        List<Integer> slots = namedSlots();
        List<Integer> current = teamStore.membersOf(teamId);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        List<CheckBox> boxes = new ArrayList<>();
        for (int slot : slots) {
            CheckBox cb = new CheckBox(this);
            String role = store.role(slot).trim();
            cb.setText(store.name(slot) + (role.isEmpty() ? "" : "  •  " + role));
            Ui.styleCheckBox(cb);
            cb.setChecked(current.contains(slot));
            col.addView(cb);
            boxes.add(cb);
        }
        if (slots.isEmpty()) {
            TextView none = new TextView(this);
            none.setText("No agents set up yet.");
            none.setTextColor(MUTED);
            col.addView(none);
        }
        Ui.builder(this)
            .setTitle("Members of " + teamStore.teamName(teamId))
            .setView(col)
            .setPositiveButton("Save", (d, w) -> {
                List<Integer> members = new ArrayList<>();
                for (int i = 0; i < slots.size(); i++) {
                    if (boxes.get(i).isChecked()) members.add(slots.get(i));
                }
                teamStore.setTeamMembers(teamId, members);
                teamPage.setTeam(teamId);
                teamPage.refreshAll();
                buildGrid();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ---------- Profile editor (bottom sheet, Muse-style) ----------

    void showProfileEditor(int slot) {
        editorSlot = slot;
        android.app.Dialog dialog = new android.app.Dialog(this);
        editorDialog = dialog;
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(22), dp(14), dp(22), dp(22));
        if (SakugaUi.on()) {
            col.setBackground(new SakugaUi.GridDrawable(this));
        } else {
            GradientDrawable sheetBg = new GradientDrawable();
            sheetBg.setColor(Theme.SURFACE);
            sheetBg.setCornerRadii(new float[]{
                dp(24), dp(24), dp(24), dp(24), 0, 0, 0, 0});
            col.setBackground(sheetBg);
        }

        // Drag handle.
        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setCornerRadius(dp(3));
        handleBg.setColor(Theme.BORDER);
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(44), dp(5));
        hlp.setMargins(0, 0, 0, dp(16));
        handle.setLayoutParams(hlp);
        col.addView(handle);

        // Big avatar preview (animated when a fetched animation exists).
        editorAvatar = new AvatarView(this);
        editorAvatar.setAnimatedEnabled(true); // primary preview
        editorAvatar.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
            store.color(slot), isRecent(slot));
        editorAvatar.setLayoutParams(new LinearLayout.LayoutParams(dp(104), dp(104)));
        col.addView(editorAvatar);

        TextView slotLabel = new TextView(this);
        slotLabel.setText("Slot " + slot + (store.isNamedAgent(slot)
            ? "  \u2022  agent set up" : "  \u2022  no agent yet"));
        slotLabel.setTextColor(MUTED);
        slotLabel.setTextSize(12);
        slotLabel.setPadding(0, dp(8), 0, dp(12));
        col.addView(slotLabel);

        // v18 weekly usage: big ring + stats + 7-day chart + Refresh.
        col.addView(buildUsageSection(slot, dialog));

        EditText nameInput = editorField("Agent name",
            store.isNamedAgent(slot) ? store.name(slot) : "");
        col.addView(nameInput);
        EditText roleInput = editorField("Role / title (e.g. Manager, Researcher)",
            store.role(slot));
        col.addView(roleInput);

        // Color shade picker (blue/white/gray only).
        TextView colorLabel = new TextView(this);
        colorLabel.setText("Accent shade");
        colorLabel.setTextColor(MUTED);
        colorLabel.setTextSize(13);
        colorLabel.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        colorLabel.setPadding(0, dp(12), 0, dp(6));
        col.addView(colorLabel);
        LinearLayout shades = new LinearLayout(this);
        shades.setOrientation(LinearLayout.HORIZONTAL);
        shades.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        final int[] pickedColor = {Math.floorMod(store.colorIndex(slot),
            SlotStore.palette().length)};
        List<TextView> shadeViews = new ArrayList<>();
        for (int i = 0; i < SlotStore.palette().length; i++) {
            final int idx = i;
            TextView dot = new TextView(this);
            dot.setGravity(Gravity.CENTER);
            dot.setContentDescription(SlotStore.PALETTE_NAMES[i]);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(48), dp(48));
            dlp.setMargins(dp(4), 0, dp(4), 0);
            dot.setLayoutParams(dlp);
            dot.setOnClickListener(v -> {
                pickedColor[0] = idx;
                styleShades(shadeViews, pickedColor[0]);
                editorAvatar.setAgent(store.avatarBitmap(slot),
                    nameInput.getText().toString(), slot,
                    SlotStore.palette()[idx], isRecent(slot));
            });
            shadeViews.add(dot);
            shades.addView(dot);
        }
        styleShades(shadeViews, pickedColor[0]);
        col.addView(shades);

        // Pic actions.
        col.addView(editorButton("Change pic from gallery", false, v -> {
            pickGalleryPic(slot);
        }));
        col.addView(editorButton("Use fetched pic (animated if available)", false, v -> {
            try { store.customAvatarFile(slot).delete(); } catch (Throwable ignored) { }
            refreshEditorAvatar(slot, nameInput.getText().toString());
            buildGrid();
            teamPage.refreshAll();
            boolean hasFetched = store.avatarFile(slot) != null
                || store.animatedAvatarFile(slot) != null
                || store.animatedFramesFile(slot) != null;
            TopToast.show(this, hasFetched
                ? "Using fetched pic for " + store.name(slot)
                : "No fetched pic yet for " + store.name(slot)
                    + " \u2014 open the slot so znode can grab one",
                false);
        }));
        col.addView(editorButton("Remove profile pic", false, v -> {
            try { store.customAvatarFile(slot).delete(); } catch (Throwable ignored) { }
            try { store.autoAvatarFile(slot).delete(); } catch (Throwable ignored) { }
            store.deleteAnimatedAvatar(slot);
            refreshEditorAvatar(slot, nameInput.getText().toString());
            buildGrid();
            teamPage.refreshAll();
        }));

        // Save.
        col.addView(editorButton("Save profile", true, v -> {
            String n = nameInput.getText().toString().trim();
            if (n.isEmpty()) store.clearManualName(slot);
            else store.setName(slot, n);
            store.setRole(slot, roleInput.getText().toString().trim());
            store.setColorIndex(slot, pickedColor[0]);
            buildGrid();
            teamPage.refreshAll();
            dialog.dismiss();
            TopToast.show(this, "Profile saved", false);
        }));

        // Secondary actions.
        col.addView(editorButton("Open slot", false, v -> {
            dialog.dismiss();
            openSlot(slot, null);
        }));
        col.addView(editorButton("Close slot (free RAM)", false, v -> {
            dialog.dismiss();
            openSlot(slot, "close");
            TopToast.show(this, "Closing " + store.name(slot), false);
        }));
        col.addView(editorButton("Reset slot (wipe login + site data)", false, v -> {
            dialog.dismiss();
            confirmReset(slot);
        }));

        scroll.addView(col);
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        dialog.setOnDismissListener(d -> {
            if (editorDialog == dialog) { editorDialog = null; editorAvatar = null; }
        });
        dialog.show();
    }

    private void styleShades(List<TextView> dots, int picked) {
        for (int i = 0; i < dots.size(); i++) {
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(SlotStore.palette()[i]);
            bg.setStroke(dp(i == picked ? 3 : 1),
                i == picked ? Theme.TEXT : Theme.BORDER);
            dots.get(i).setBackground(ripple(bg));
            dots.get(i).setText(i == picked ? "✓" : "");
            double lum = 0.299 * Color.red(SlotStore.palette()[i])
                + 0.587 * Color.green(SlotStore.palette()[i])
                + 0.114 * Color.blue(SlotStore.palette()[i]);
            dots.get(i).setTextColor(lum > 150 ? Color.rgb(11, 11, 16) : Color.WHITE);
        }
    }

    private EditText editorField(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value);
        input.setSingleLine(true);
        input.setTextColor(Theme.TEXT);
        input.setHintTextColor(MUTED);
        input.setTextSize(16);
        if (SakugaUi.on()) {
            final SakugaUi.PanelDrawable bg =
                SakugaUi.panel(this, Theme.SAKUGA_CARD);
            input.setBackground(bg);
            input.setPadding(dp(16), dp(13), dp(21), dp(18));
            input.setOnFocusChangeListener((v, hasFocus) ->
                bg.setBorderColor(hasFocus
                    ? Theme.SAKUGA_OCEAN : Theme.SAKUGA_INK));
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(14));
            bg.setColor(Theme.INPUT);
            bg.setStroke(dp(1), Theme.BORDER);
            input.setBackground(bg);
            input.setPadding(dp(16), dp(13), dp(16), dp(13));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        input.setLayoutParams(lp);
        return input;
    }

    private Button editorButton(String label, boolean primary,
                                View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? Theme.ON_ACCENT : Theme.TEXT);
        if (primary) b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(dp(48));
        if (SakugaUi.on()) {
            b.setBackground(SakugaUi.buttonPanel(this, primary
                ? Theme.SAKUGA_OCEAN_TEXT_BG : Theme.SAKUGA_CARD));
            b.setPadding(dp(16), dp(12), dp(21), dp(17));
            if (primary && label.toLowerCase(Locale.ROOT)
                    .startsWith("save"))
                SakugaUi.attachPrimary(b, "\u30ab\u30c1\u30c3");
            else SakugaUi.attachPressOnly(b);
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(14));
            bg.setColor(primary ? Theme.ACCENT : Theme.CARD);
            if (!primary) bg.setStroke(dp(1), Theme.BORDER);
            b.setBackground(ripple(bg));
            b.setPadding(dp(16), dp(12), dp(16), dp(12));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void refreshEditorAvatar(int slot, String name) {
        if (editorAvatar != null && editorSlot == slot) {
            editorAvatar.setAgent(store.avatarBitmap(slot),
                name == null || name.trim().isEmpty() ? store.name(slot) : name,
                slot, store.color(slot), isRecent(slot));
        }
    }

    private void pickGalleryPic(int slot) {
        gallerySlot = slot;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("image/*");
        try {
            startActivityForResult(i, 2001);
        } catch (Exception e) {
            TopToast.show(this, "No gallery/file picker available", false);
        }
    }

    private void removePic(int slot) {
        boolean removed = false;
        try { removed = store.customAvatarFile(slot).delete(); }
        catch (Exception ignored) { }
        TopToast.show(this, removed
            ? "Gallery pic removed. Auto-grabbed pic (if any) will show."
            : "No gallery pic set for " + store.name(slot), false);
        buildGrid();
        teamPage.refreshAll();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode == 2002 || requestCode == 2003)
                && resultCode == RESULT_OK && data != null
                && data.getData() != null) {
            handleBackupResult(requestCode, data.getData());
            return;
        }
        if (requestCode != 2001 || resultCode != RESULT_OK || data == null
                || data.getData() == null || gallerySlot < 1) return;
        Uri uri = data.getData();
        new Thread(() -> {
            boolean ok = false;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, bounds);
                }
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    int sample = 1;
                    while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) {
                        sample *= 2;
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    Bitmap bmp;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        bmp = BitmapFactory.decodeStream(in, null, o);
                    }
                    if (bmp != null) {
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            android.media.ExifInterface exif =
                                new android.media.ExifInterface(in);
                            int orient = exif.getAttributeInt(
                                android.media.ExifInterface.TAG_ORIENTATION,
                                android.media.ExifInterface.ORIENTATION_NORMAL);
                            int degrees = orient == android.media.ExifInterface.ORIENTATION_ROTATE_90 ? 90
                                : orient == android.media.ExifInterface.ORIENTATION_ROTATE_180 ? 180
                                : orient == android.media.ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
                            if (degrees != 0) {
                                android.graphics.Matrix m = new android.graphics.Matrix();
                                m.postRotate(degrees);
                                bmp = Bitmap.createBitmap(bmp, 0, 0,
                                    bmp.getWidth(), bmp.getHeight(), m, true);
                            }
                        } catch (Throwable ignored) { }
                        File out = store.customAvatarFile(gallerySlot);
                        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
                        try (FileOutputStream fos = new FileOutputStream(tmp)) {
                            bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos);
                        }
                        boolean moved = tmp.renameTo(out);
                        if (!moved) { out.delete(); moved = tmp.renameTo(out); }
                        ok = moved && out.exists() && out.length() > 0;
                    }
                }
            } catch (Throwable ignored) { }
            final boolean success = ok;
            runOnUiThread(() -> {
                TopToast.show(this, success
                    ? "Profile pic set for " + store.name(gallerySlot)
                    : "Could not read that image", false);
                buildGrid();
                teamPage.refreshAll();
                refreshEditorAvatar(gallerySlot, store.name(gallerySlot));
            });
        }).start();
    }

    private void changeColor(int slot) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int i = 0; i < SlotStore.PALETTE_NAMES.length; i++) {
            final int idx = i;
            View swatch = new View(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(SlotStore.palette()[i]);
            bg.setStroke(dp(1), Theme.BORDER);
            swatch.setBackground(bg);
            LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(48), dp(48));
            swatch.setLayoutParams(lp);
            items.add(new Ui.MenuItem(0, SlotStore.PALETTE_NAMES[i],
                idx == Math.floorMod(store.colorIndex(slot),
                    SlotStore.palette().length) ? "Current shade" : null,
                false, swatch, () -> {
                    store.setColorIndex(slot, idx);
                    buildGrid();
                    teamPage.refreshAll();
                }));
        }
        Ui.menuSheet(this, "Color for " + store.name(slot), null, items);
    }

    private void confirmReset(int slot) {
        Ui.builder(this)
            .setTitle("Reset " + store.name(slot) + "?")
            .setMessage("This wipes this slot's Muse login, cookies and site data. "
                + "Other slots are not touched. You will need to log in again in this slot.")
            .setPositiveButton("Reset", (d, w) -> {
                // v30 tester-sim: slot-side reset clears identity/
                // links/usage; main-process manual name/role and
                // team memberships must go too, or the wiped slot
                // still shows as a connected agent.
                try {
                    store.clearManualName(slot);
                    store.setRole(slot, "");
                    org.json.JSONArray ts = teamStore.teams();
                    for (int i = 0; i < ts.length(); i++) {
                        org.json.JSONObject tm = ts.optJSONObject(i);
                        if (tm == null) continue;
                        String tid = tm.optString("id");
                        java.util.List<Integer> ms =
                            teamStore.membersOf(tid);
                        if (ms.contains(slot)) {
                            ms.remove(Integer.valueOf(slot));
                            teamStore.setTeamMembers(tid, ms);
                        }
                    }
                } catch (Throwable ignored) { }
                openSlot(slot, "reset");
                buildGrid();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Subtle touch feedback BOUNDED to the view shape (v9): the old
     *  unbounded ripple drew a big circle around long-presses. Mask =
     *  the background shape itself, or a plain rectangle for rows. */
    static RippleDrawable ripple(android.graphics.drawable.Drawable bg) {
        android.graphics.drawable.Drawable mask;
        if (bg != null && bg.getConstantState() != null) {
            mask = bg.getConstantState().newDrawable().mutate();
        } else {
            mask = new android.graphics.drawable.ColorDrawable(Color.WHITE);
        }
        return new RippleDrawable(
            ColorStateList.valueOf(
                (Theme.ACCENT_LIGHT & 0x00FFFFFF) | 0x40000000), bg, mask);
    }

    // ---------- v18 weekly usage: toggle, profile section, chart ----------

    /** v28: the human's own name, shown to their agents in team
     *  charters/envelopes/tasks. Defaults to "Owner" (prefilled);
     *  clearing the field and saving resets to "Owner". */
    private View buildOwnerNameRow() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(12), dp(16), dp(12));
        sakugaSettingsPanel(wrap);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout iconView = new FrameLayout(this);
        ImageView iconImg = Icons.view(this, R.drawable.ic_users,
            SakugaUi.on() ? Theme.SAKUGA_INK
                : Theme.ACCENT_LIGHT, 20);
        FrameLayout.LayoutParams iilp =
            new FrameLayout.LayoutParams(dp(20), dp(20));
        iilp.gravity = Gravity.CENTER;
        iconImg.setLayoutParams(iilp);
        iconView.addView(iconImg);
        if (SakugaUi.on()) {
            SakugaUi.PanelDrawable ibg = new SakugaUi.PanelDrawable(
                this, Theme.SAKUGA_RAIL, 8f, false);
            ibg.setShadowDp(0f);
            iconView.setBackground(ibg);
        } else {
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor(Theme.CARD);
            ibg.setStroke(dp(1), Theme.BORDER);
            iconView.setBackground(ibg);
        }
        iconView.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(iconView);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView titleView = new TextView(this);
        titleView.setText("Your name (shown to your agents)");
        titleView.setTextColor(Theme.TEXT);
        titleView.setTextSize(16);
        texts.addView(titleView);
        TextView detailView = new TextView(this);
        detailView.setText("Used in team messages, e.g. \"Owner says: …\". "
            + "Change it to your name if you like; clearing it resets "
            + "to \"Owner\". Stored only on this phone.");
        detailView.setTextColor(MUTED);
        detailView.setTextSize(13);
        detailView.setLineSpacing(0, 1.3f);
        texts.addView(detailView);
        head.addView(texts);
        wrap.addView(head);
        LinearLayout editRow = new LinearLayout(this);
        editRow.setOrientation(LinearLayout.HORIZONTAL);
        editRow.setGravity(Gravity.CENTER_VERTICAL);
        editRow.setPadding(dp(54), dp(8), 0, 0);
        EditText input = editorField("Your name", store.ownerName());
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ilp.setMargins(0, 0, dp(8), 0);
        input.setLayoutParams(ilp);
        input.setContentDescription("Your name, shown to your agents");
        editRow.addView(input);
        Button save = editorButton("Save", true, v -> {
            boolean saved = store.setOwnerName(
                input.getText().toString());
            input.setText(store.ownerName());
            input.setSelection(input.getText().length());
            TopToast.show(this, saved
                ? "Saved \u2014 agents will see \""
                    + store.ownerName() + "\""
                : "Could not save \u2014 agents still see \""
                    + store.ownerName() + "\"",
                false);
        });
        save.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        editRow.addView(save);
        wrap.addView(editRow);
        return wrap;
    }

    // ---------- v29: check for updates (manual, GitHub releases) ----------

    private void setUpdateDetail(String text) {
        if (updateDetailView != null) updateDetailView.setText(text);
    }

    private void checkForUpdates() {
        if (updateChecking) return;
        updateChecking = true;
        if (updateRowView != null) updateRowView.setAlpha(0.6f);
        setUpdateDetail("Checking GitHub for the latest public release\u2026");
        UpdateCheck.check(this, result -> {
            updateChecking = false;
            if (updateRowView != null) updateRowView.setAlpha(1f);
            if (isFinishing() || isDestroyed()) return;
            String current = UpdateCheck.currentVersion(this);
            String when = new SimpleDateFormat("h:mm a", Locale.US)
                .format(new Date());
            switch (result.kind) {
                case UP_TO_DATE:
                case AHEAD:
                    // result.message is state-precise (equal vs
                    // ahead/dev build); never reword it here into
                    // a blanket "latest version (installed)".
                    setUpdateDetail(result.message
                        + " \u2022 checked " + when
                        + ". Tap to check again.");
                    TopToast.show(this, result.message,
                        result.kind == UpdateCheck.Kind.AHEAD);
                    break;
                case UPDATE_AVAILABLE:
                    setUpdateDetail("Update available: v"
                        + result.release.version
                        + " (installed v" + current + ")"
                        + " \u2022 checked " + when + ".");
                    showUpdateAvailable(result.release);
                    break;
                default:
                    setUpdateDetail(result.message + " Tap to retry.");
                    Ui.builder(this)
                        .setTitle("Update check failed")
                        .setMessage(result.message)
                        .setPositiveButton("Retry",
                            (d, w) -> checkForUpdates())
                        .setNegativeButton("Later", null)
                        .show();
                    break;
            }
        });
    }

    private void showUpdateAvailable(UpdateCheck.Release rel) {
        StringBuilder msg = new StringBuilder();
        msg.append("znode v").append(rel.version)
            .append(" is available (you have v")
            .append(UpdateCheck.currentVersion(this)).append(").");
        if (rel.apkSize > 0) {
            // Scraped release-page sizes are rounded; say so.
            msg.append(rel.apkSizeExact
                    ? "\nDownload size: " : "\nDownload size: about ")
                .append(Downloads.formatSize(rel.apkSize)).append(".");
        }
        String notes = UpdateCheck.notesExcerpt(rel.notes, 600);
        if (!notes.isEmpty()) msg.append("\n\n").append(notes);
        msg.append("\n\nThe APK downloads inside znode (watch the "
            + "bubble), then Android asks before installing. "
            + "Your logins and teams stay.");
        Ui.builder(this)
            .setTitle("Update available")
            .setMessage(msg.toString())
            .setPositiveButton("Download & install",
                (d, w) -> startUpdateDownload(rel))
            .setNegativeButton("Later", null)
            .show();
    }

    private void startUpdateDownload(UpdateCheck.Release rel) {
        // Existing engine: bubble animation + Downloads entry.
        // No cookies: public GitHub asset, main process.
        // An approximate (scraped, rounded) size must not go to the
        // Downloads engine as the expected total: with no
        // Content-Length it would fail a good download as
        // "incomplete". -1 = unknown; the engine adopts the real
        // Content-Length when the server sends one.
        Downloads.Entry e = Downloads.startHttp(this, 0, rel.apkUrl,
            "znode/" + UpdateCheck.currentVersion(this), null,
            "application/vnd.android.package-archive",
            rel.apkSizeExact ? rel.apkSize : -1, rel.apkName, false);
        // v37: verify the release-note SHA-256 (when promised) in
        // Downloads.openEntry before any install prompt.
        Downloads.expectUpdate(this, e.id,
            UpdateCheck.expectedSha256(rel.notes));
        updateWatchId = e.id;
        if (downloadBubble != null) downloadBubble.poke("update-start");
        setUpdateDetail("Downloading znode v" + rel.version
            + "… watch the bubble, or open Downloads.");
        Diagnostics.log("update-download start version=" + rel.version
            + " size=" + rel.apkSize
            + " sizeExact=" + rel.apkSizeExact);
        watchUpdateDownload(rel);
    }

    /** Poll the download entry; prompt install only on verified done. */
    private void watchUpdateDownload(UpdateCheck.Release rel) {
        downloadsHandler.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            Downloads.Entry e = Downloads.get(this, updateWatchId);
            if (e == null) return;
            if ("downloading".equals(e.status)) {
                watchUpdateDownload(rel);
                return;
            }
            updateWatchId = "";
            if ("done".equals(e.status)) {
                // Strict equality only for exact (API) sizes; a
                // rounded scraped size would false-fail good APKs.
                if (rel.apkSizeExact && rel.apkSize > 0
                        && e.downloaded != rel.apkSize) {
                    Diagnostics.log("update-download size-mismatch got="
                        + e.downloaded + " want=" + rel.apkSize);
                    setUpdateDetail("Downloaded file size did not match "
                        + "the release. Not installing — tap to retry.");
                    Ui.builder(this)
                        .setTitle("Download did not verify")
                        .setMessage("The downloaded APK is "
                            + Downloads.formatSize(e.downloaded)
                            + " but the release says "
                            + Downloads.formatSize(rel.apkSize)
                            + ". It was kept in Downloads but will not "
                            + "be installed. Try checking again.")
                        .setPositiveButton("Check again",
                            (d, w) -> checkForUpdates())
                        .setNegativeButton("Later", null)
                        .show();
                    return;
                }
                Diagnostics.log("update-download done version="
                    + rel.version + " size=" + e.downloaded);
                setUpdateDetail("znode v" + rel.version
                    + " downloaded. Tap Install, or find it in Downloads.");
                Ui.builder(this)
                    .setTitle("Update downloaded")
                    .setMessage("znode v" + rel.version
                        + " downloaded. Android will check it and ask "
                        + "before installing; install over the current "
                        + "app (do not uninstall) to keep your logins "
                        + "and teams.")
                    .setPositiveButton("Install now",
                        (d, w) -> Downloads.openEntry(this, e))
                    .setNegativeButton("Later", null)
                    .show();
            } else {
                Diagnostics.log("update-download " + e.status
                    + " version=" + rel.version);
                setUpdateDetail("Update download " + e.status
                    + (e.error.isEmpty() ? "" : ": " + e.error)
                    + ". Tap to check again.");
                TopToast.show(this, "Update download " + e.status, true);
            }
        }, 700);
    }

    private View buildUsageToggleRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setClickable(true);
        row.setBackground(ripple(null));
        sakugaSettingsPanel(row);
        FrameLayout iconView = new FrameLayout(this);
        ImageView iconImg = Icons.view(this, R.drawable.ic_zap,
            SakugaUi.on() ? Theme.SAKUGA_INK
                : Theme.ACCENT_LIGHT, 20);
        FrameLayout.LayoutParams iilp = new FrameLayout.LayoutParams(dp(20), dp(20));
        iilp.gravity = Gravity.CENTER;
        iconImg.setLayoutParams(iilp);
        iconView.addView(iconImg);
        if (SakugaUi.on()) {
            SakugaUi.PanelDrawable ibg = new SakugaUi.PanelDrawable(
                this, Theme.SAKUGA_RAIL, 8f, false);
            ibg.setShadowDp(0f);
            iconView.setBackground(ibg);
        } else {
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor(Theme.CARD);
            ibg.setStroke(dp(1), Theme.BORDER);
            iconView.setBackground(ibg);
        }
        iconView.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(iconView);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, dp(8), 0);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView titleView = new TextView(this);
        titleView.setText("Show weekly usage rings");
        titleView.setTextColor(Theme.TEXT);
        titleView.setTextSize(16);
        texts.addView(titleView);
        TextView detailView = new TextView(this);
        detailView.setText(SakugaUi.on()
            ? "Coral % badge under each rail avatar, learned from "
                + "the Muse page when usage is visible. Unknown "
                + "shows no badge, never a made-up number. "
                + "Long-press an agent for the 7-day chart."
            : "Blue ring + % on each rail avatar, scraped "
            + "from the Muse page when a slot opens. Unknown shows --%, "
            + "never a made-up number. Long-press an agent for the "
            + "7-day chart.");
        detailView.setTextColor(MUTED);
        detailView.setTextSize(13);
        detailView.setLineSpacing(0, 1.3f);
        texts.addView(detailView);
        row.addView(texts);
        usageToggle = new android.widget.Switch(this);
        usageToggle.setChecked(UsageStore.showRings(this));
        Ui.styleSwitch(usageToggle);
        usageToggle.setContentDescription("Show weekly usage rings");
        usageToggle.setOnCheckedChangeListener((button, checked) -> {
            if (usageToggleSyncing) return;
            UsageStore.setShowRings(this, checked);
            buildGrid();
            TopToast.show(this, checked
                ? "Weekly usage rings on"
                : "Weekly usage rings off — plain avatars", false);
        });
        row.addView(usageToggle);
        row.setOnClickListener(v -> usageToggle.setChecked(
            !usageToggle.isChecked()));
        return row;
    }


    /** v55: manual usage refresh = SILENT capture. No agent
     *  screen opens, no overlay, no drawer hijack: a separate
     *  hidden profile page behind home taps menu -> Settings
     *  -> Weekly limit, closes, parks. User keeps working.
     *  Small checking toast, then result toast, or failure
     *  dialog (Retry silently / Open agent & capture manually
     *  / Later). Manual capture is fallback only, recommended
     *  after repeated silent failures. Stale checks are fully
     *  silent (badge update only). */
    void refreshUsageTerminal(int slot) {
        Diagnostics.log("usage manual slot" + slot
            + " route=silent");
        TopToast.show(this, "Checking " + store.name(slot)
            + " weekly usage silently…", false);
        SilentUsage.refreshManual(this, slot, true,
            store.name(slot), store.nameIsManual(slot),
            (s2, ok, percent, reset, code, streak) -> {
                if (isFinishing() || isDestroyed()) return;
                homeDirty = true;
                if ("slots".equals(currentTab)) buildGrid();
                else buildRailAgents();
                if (ok) {
                    TopToast.show(this, V53.plainUsageSuccess(
                        store.name(s2), percent, reset), true);
                } else {
                    String msg = V55.plainAutoFailure(
                        store.name(s2), code);
                    if ("not-migrated".equals(code))
                        msg = store.name(s2) + " is not migrated "
                            + "to the team engine yet, so silent "
                            + "capture cannot read its login. "
                            + "Open the agent and capture "
                            + "manually, or migrate it in "
                            + "Settings \u2192 Team engine.";
                    else if (V55.manualFallbackOffered(streak))
                        msg += "\n\nSilent check has failed "
                            + streak + " times — manual capture "
                            + "is recommended this time.";
                    Ui.builder(this)
                        .setTitle("Weekly usage not updated")
                        .setMessage(msg)
                        .setPositiveButton("Retry silently",
                            (d, w) -> refreshUsageTerminal(s2))
                        .setNeutralButton(
                            "Open agent & capture manually",
                            (d, w) -> openSlot(s2, "usage-guided"))
                        .setNegativeButton("Later", null)
                        .show();
                }
            });
    }

    /** Long-press profile sheet usage section: big ring, used/remaining,
     *  reset, 7-day snapshot chart, updated-ago, Refresh. */
    private View buildUsageSection(int slot,
                                   android.app.Dialog dialog) {
        UsageStore.Entry e = UsageStore.get(this, slot);
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(dp(14), dp(12),
            dp(SakugaUi.on() ? 19 : 14),
            dp(SakugaUi.on() ? 17 : 12));
        if (SakugaUi.on()) {
            section.setBackground(SakugaUi.panelCard(this));
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(16));
            bg.setColor(Theme.CARD);
            bg.setStroke(dp(1), Theme.BORDER);
            section.setBackground(bg);
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(6), 0, dp(6));
        section.setLayoutParams(slp);

        TextView title = new TextView(this);
        title.setText("Weekly usage");
        title.setTextColor(Theme.TEXT);
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        section.addView(title);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, dp(8), 0, dp(4));
        UsageRingView ring = new UsageRingView(this);
        ring.setPercent(e.percent);
        ring.setLayoutParams(new LinearLayout.LayoutParams(dp(92), dp(92)));
        top.addView(ring);

        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.VERTICAL);
        stats.setPadding(dp(14), 0, 0, 0);
        stats.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        stats.addView(usageStatLine("Used", e.percentLabel()));
        stats.addView(usageStatLine("Remaining", e.remainingLabel()));
        stats.addView(usageStatLine("Resets",
            e.reset.isEmpty() ? "unknown" : e.reset));
        boolean migrated = EngineProfiles.canRunHeadlessSlot(this, slot);
        String updated = V47.usageAgeLabel(e.percent, e.updated,
                System.currentTimeMillis(),
                SilentUsage.isUpdating(slot),
                SilentUsage.lastFailed(slot))
            + (e.source.isEmpty() ? "" : " · " + e.source)
            + (migrated
                ? " · checked silently in the background"
                : " · legacy slot (manual capture)")
            + " · screen never changes";
        TextView upd = new TextView(this);
        upd.setText(updated);
        upd.setTextColor(MUTED);
        upd.setTextSize(12);
        upd.setPadding(0, dp(4), 0, 0);
        stats.addView(upd);
        top.addView(stats);
        section.addView(top);

        section.addView(buildUsageChart(e));

        Button refresh = editorButton(
            "Refresh usage (silent)",
            false, v -> {
                dialog.dismiss();
                refreshUsageTerminal(slot);
            });
        section.addView(refresh);
        return section;
    }

    private View usageStatLine(String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(MUTED);
        l.setTextSize(13);
        l.setLayoutParams(new LinearLayout.LayoutParams(dp(86),
            LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(l);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(Theme.TEXT);
        v.setTextSize(13);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(v);
        return row;
    }

    /** 7-day bars from znode's own daily snapshots. Empty days are
     *  honest: gray stub + "--", never interpolated. */
    private View buildUsageChart(UsageStore.Entry e) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(8), 0, dp(2));
        TextView label = new TextView(this);
        label.setText("Last 7 days (znode snapshots)");
        label.setTextColor(MUTED);
        label.setTextSize(12);
        wrap.addView(label);

        LinearLayout bars = new LinearLayout(this);
        bars.setOrientation(LinearLayout.HORIZONTAL);
        bars.setGravity(Gravity.BOTTOM);
        bars.setPadding(0, dp(8), 0, 0);
        java.util.List<Object[]> days = UsageStore.last7Days(e);
        for (Object[] day : days) {
            int p = (Integer) day[1];
            long ts = (Long) day[2];
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
            col.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView val = new TextView(this);
            val.setText(p >= 0 ? p + "%" : "--");
            val.setTextColor(p >= 0 ? Theme.TEXT : MUTED);
            val.setTextSize(12);
            val.setGravity(Gravity.CENTER);
            col.addView(val);

            View bar = new View(this);
            GradientDrawable bbg = new GradientDrawable();
            bbg.setCornerRadius(dp(4));
            if (p >= 0) {
                bbg.setColor(SakugaUi.on()
                    ? Theme.SAKUGA_OCEAN : Theme.ACCENT);
                if (SakugaUi.on()) bbg.setStroke(dp(1),
                    Theme.SAKUGA_INK);
            } else {
                bbg.setColor(Color.TRANSPARENT);
                bbg.setStroke(dp(1), Theme.BORDER);
            }
            bar.setBackground(bbg);
            int barH = p >= 0 ? Math.max(dp(6), dp(56) * p / 100) : dp(6);
            LinearLayout.LayoutParams blp =
                new LinearLayout.LayoutParams(dp(20), barH);
            blp.setMargins(0, dp(4), 0, dp(4));
            bar.setLayoutParams(blp);
            bar.setContentDescription(p >= 0
                ? p + " percent used" : "no snapshot");
            col.addView(bar);

            TextView dow = new TextView(this);
            dow.setText(new SimpleDateFormat("EEE", Locale.getDefault())
                .format(new Date(ts)));
            dow.setTextColor(MUTED);
            dow.setTextSize(SakugaUi.on() ? 12 : 10);
            dow.setGravity(Gravity.CENTER);
            col.addView(dow);
            bars.addView(col);
        }
        wrap.addView(bars);
        return wrap;
    }

    // ---------- v18 session probe (About entry) ----------

    private void probePickSlot() {
        List<Integer> slots = namedSlots();
        if (slots.isEmpty()) {
            TopToast.show(this, "Connect an agent first (tap + in the "
                + "rail and log in), then run the probe.", true);
            return;
        }
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int s : slots) {
            final int slot = s;
            AvatarView av = new AvatarView(this);
            av.setAgent(store.avatarBitmap(s), store.name(s), s,
                store.color(s), false);
            av.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
            items.add(new Ui.MenuItem(0, store.name(s),
                "Slot " + s, false, av, () -> probeNameDialog(slot)));
        }
        Ui.menuSheet(this, "Probe: team session",
            "Pick the agent to test on.", items);
    }

    private void probeNameDialog(int slot) {
        EditText input = new EditText(this);
        input.setText("znodeTest");
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setHint("Test session name");
        Ui.styleInput(input);
        Ui.builder(this)
            .setTitle("Probe on " + store.name(slot))
            .setMessage("znode will, inside this slot's Muse page:\n"
                + "1. Find the new-session control\n"
                + "2. Create a session and try to rename it\n"
                + "3. Save its link, leave, reopen and verify it\n"
                + "4. Only if verified, send one probe message:\n"
                + "   \"[znode probe] Reply with one line: probe ok\"\n"
                + "5. Create a same-name twin and check the saved "
                + "link still opens the first session\n\n"
                + "A live checklist shows in the slot. Nothing is sent "
                + "into an unverified session. This uses a little of "
                + store.name(slot) + "'s usage for the probe reply.")
            .setView(input)
            .setPositiveButton("Run probe", (d, w) -> {
                String name = input.getText().toString().trim();
                if (name.isEmpty()) name = "znodeTest";
                if (name.length() > 40) name = name.substring(0, 40);
                startProbe(slot, name);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void startProbe(int slot, String name) {
        JSONObject existing = ProbeStore.readJson(
            ProbeStore.stateFile(this, slot));
        if (existing != null
                && "running".equals(existing.optString("summary"))
                && System.currentTimeMillis()
                    - existing.optLong("started", 0L) < 10L * 60 * 1000) {
            TopToast.show(this, "A probe is already running for "
                + store.name(slot) + " — opening its checklist.", true);
            openSlot(slot, "probe");
            return;
        }
        try {
            long runId = System.currentTimeMillis();
            JSONObject req = new JSONObject();
            req.put("slot", slot);
            req.put("name", name);
            req.put("runId", runId);
            req.put("ts", runId);
            ProbeStore.writeJson(ProbeStore.requestFile(this, slot), req);
            ProbeStore.writeJson(ProbeStore.stateFile(this, slot),
                ProbeStore.newState(slot, name, runId));
            Diagnostics.log("probe requested slot" + slot
                + " name='" + name + "'");
        } catch (Throwable e) {
            Diagnostics.log("probe request failed: " + e);
            TopToast.show(this, "Could not start probe", true);
            return;
        }
        openSlot(slot, "probe");
    }

    /** Last probe checklist (any slot, newest) for About. */
    private void refreshProbeStatus() {
        if (probeStatusView == null) return;
        try {
            JSONObject best = null;
            long bestTs = -1;
            for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
                JSONObject st = ProbeStore.readJson(
                    ProbeStore.stateFile(this, s));
                if (st == null) continue;
                long ts = Math.max(st.optLong("started", 0L),
                    st.optLong("finished", 0L));
                if (ts > bestTs) { bestTs = ts; best = st; }
            }
            probeStatusView.setText(best == null
                ? "No probe run yet. Tap \"Probe: team session\" above, "
                    + "pick an agent, and watch the checklist in the slot."
                : ProbeStore.checklistText(best));
        } catch (Throwable e) {
            probeStatusView.setText("(probe status unavailable)");
        }
    }


    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
