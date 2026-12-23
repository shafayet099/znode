package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Team chat v10 — a normal friendly chat (Telegram/WhatsApp-like, original
 * code): header with stacked member avatars + live "thinking" subtitle,
 * message bubbles (mine right/blue, agents left with avatar+name), date
 * separators, typing bubble, slim composer with a mode chip (Ask team /
 * Relay / @Mention bottom sheet), @-autocomplete, starter prompts, pinned
 * open-tasks bar, team info + tasks sheets, per-team drafts, in-team
 * search, long-press copy/react/retry/delete.
 * Orchestration unchanged from v3-v9: one member at a time is launched in
 * its slot with a team message file; the slot injects it into Muse,
 * collects the reply, writes a result file and returns here. Honest
 * statuses; never invents a reply.
 */
public class TeamPage {
    public interface Host {
        void launchSlotForTeam(int slot);
        void openSlotNormal(int slot);
        void openLinkedSession(int slot, String url);
        void editAgentProfile(int slot);
        void teamMenu(String teamId);
        void renameTeam(String teamId);
        void editTeamMembers(String teamId);
        void deleteTeam(String teamId);
        void goBack();
        void openTeamEngineSettings();
        void onTeamDataChanged();
    }

    private final Activity act;
    private final SlotStore store;
    private final TeamStore team;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout headerAvatars;
    private TextView titleView;
    private TextView subView;
    private TextView tasksBar;
    private LinearLayout searchBanner;
    private LinearLayout timelineBox;
    private ScrollView timelineScroll;
    private LinearLayout typingBar;
    private TextView typingText;
    private LinearLayout mentionScrollWrap;
    private LinearLayout mentionRow;
    private LinearLayout autoRow;
    private LinearLayout suggestRow;
    private final java.util.Map<Integer,String> headlessReplies =
        new java.util.HashMap<>();
    private int headlessFailures = 0;
    private TextView modeChip;
    private EditText composer;
    private FrameLayout sendButton;
    private LinearLayout tasksSheetBox;

    private String teamId = TeamStore.DEFAULT_TEAM_ID;
    private String mode = "ask"; // ask | relay | mention | broadcast
    private final boolean[] selected = new boolean[SlotStore.SLOT_COUNT + 1];
    private int mentionTarget = 1;
    private String searchQuery = "";
    private String draftLoadedFor = null;
    private int typingDots = 1;
    private boolean typingAnimating = false;
    // v34 Phase 2 headless engine state (in-memory; pendingJob persists
    // engine=headless so process death is reported, never resent).
    private HeadlessTeamEngine headless;
    private final java.util.Map<Integer,String> headlessPhases =
        new java.util.HashMap<>();
    private final java.util.Set<Integer> headlessIntro =
        new java.util.HashSet<>();
    private int headlessDone = 0;
    private int headlessTotal = 0;
    // v47 timeline append state + header/chip signatures +
    // scheduled timer + precomputed tick state.
    private String renderedTeam = "";
    private int renderedCount = -1;
    private long renderedPrefixHash = 0;
    private String renderedSearch = null;
    private View lastFooterView;
    private int lastRenderedFrom = Integer.MIN_VALUE;
    private long lastRenderedTs = 0;
    private String lastRenderedDay = "";
    private View typingRowView;
    private long lastReplyTs = 0;
    private String headerSig = "";
    private String chipsSig = "";
    private boolean scheduledTimerOn = false;
    private final Runnable scheduledTick = new Runnable() {
        @Override public void run() {
            if (!scheduledTimerOn) return;
            checkScheduled();
            handler.postDelayed(this, 30000);
        }
    };
    public void startScheduledTimer() {
        if (scheduledTimerOn) return;
        scheduledTimerOn = true;
        handler.postDelayed(scheduledTick, 30000);
    }
    public boolean handleBack() {
        if (!searchQuery.isEmpty()) {
            searchQuery = "";
            refreshSearchBanner();
            refreshTimeline();
            return true;
        }
        return false;
    }
    public void highlightSearch(String query) {
        searchQuery = query == null ? "" : query.trim();
        refreshSearchBanner();
        refreshTimeline();
    }

    // v30: unicode letters + hyphen so Bangla / hyphenated agent
    // names get @-autocomplete too (was ASCII-only).
    private static final Pattern MENTION_TAIL =
        Pattern.compile("(?:^|\\s)@([\\p{L}\\p{N}_-]*)$");

    public TeamPage(Activity act, SlotStore store, TeamStore team, Host host) {
        this.act = act;
        this.store = store;
        this.team = team;
        this.host = host;
        JSONObject first = team.firstTeam();
        if (first != null) teamId = first.optString("id", TeamStore.DEFAULT_TEAM_ID);
        resetSelection();
    }

    public String currentTeamId() { return teamId; }

    public void setTeam(String id) {
        saveDraft();
        if (id != null && team.teamById(id) != null) teamId = id;
        resetSelection();
        searchQuery = "";
        draftLoadedFor = null;
        if (titleView != null) refreshAll();
    }

    private void resetSelection() {
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) selected[s] = false;
        for (int s : team.membersOf(teamId)) {
            if (store.isNamedAgent(s)) selected[s] = true;
        }
        mentionTarget = 1;
        for (int s = 1; s <= SlotStore.SLOT_COUNT; s++) {
            if (selected[s]) { mentionTarget = s; break; }
        }
    }

    private int memberCount() {
        int n = 0;
        for (int s : team.membersOf(teamId)) if (store.isNamedAgent(s)) n++;
        return n;
    }

    private List<Integer> namedMembers() {
        List<Integer> out = new ArrayList<>();
        for (int s : team.membersOf(teamId)) if (store.isNamedAgent(s)) out.add(s);
        return out;
    }

    private boolean isMember(int slot) {
        return team.membersOf(teamId).contains(slot) && store.isNamedAgent(slot);
    }

    /** v30: same account in two slots (or same manual name) made
     *  identical chips/labels; disambiguate duplicates by slot. */
    private String memberLabel(int slot) {
        String name = store.name(slot);
        for (int s : namedMembers()) {
            if (s != slot && name.equalsIgnoreCase(store.name(s))) {
                return name + " (slot " + slot + ")";
            }
        }
        return name;
    }

    /** Title that never invents a ghost team after the last team
     *  is deleted (teamName() falls back to "Team Room"). */
    private String displayTeamName() {
        return team.teamById(teamId) == null
            ? "No team yet" : team.teamName(teamId);
    }

    private boolean isRecent(int slot) {
        long opened = store.lastOpened(slot);
        return store.isNamedAgent(slot) && opened > 0
            && System.currentTimeMillis() - opened < 30L * 60 * 1000;
    }

    // ---------- Build UI ----------

    public View build() {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.TOP);
        if (SakugaUi.on()) root.setBackground(
            new SakugaUi.GridDrawable(act));
        else root.setBackgroundColor(Theme.BG);
        // v47 IME insets: keyboard must not hide composer/last msg.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int ime;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                ime = insets.getInsets(
                    android.view.WindowInsets.Type.ime()).bottom;
            } else {
                ime = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, 0, 0, ime);
            if (ime > 0) scrollToBottom();
            return insets;
        });

        // Normal-chat header: back | stacked avatars | name+subtitle | ⋮
        LinearLayout header = new LinearLayout(act);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(SakugaUi.on()
            ? Theme.SAKUGA_RAIL : Theme.SURFACE);
        header.setPadding(dp(4), dp(6), dp(4), dp(6));
        header.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout back = new FrameLayout(act);
        ImageView backIcon = Icons.view(act, R.drawable.ic_arrow_left, Theme.TEXT, 22);
        FrameLayout.LayoutParams bilp = new FrameLayout.LayoutParams(dp(22), dp(22));
        bilp.gravity = Gravity.CENTER;
        backIcon.setLayoutParams(bilp);
        back.addView(backIcon);
        back.setContentDescription("Back to chats");
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        if (SakugaUi.on()) {
            back.setBackground(SakugaUi.squareButton(act));
            SakugaUi.attachPressOnly(back);
        } else back.setBackground(MainActivity.ripple(null));
        back.setOnClickListener(v -> host.goBack());
        header.addView(back);

        LinearLayout headTap = new LinearLayout(act);
        headTap.setOrientation(LinearLayout.HORIZONTAL);
        headTap.setGravity(Gravity.CENTER_VERTICAL);
        headTap.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headTap.setBackground(MainActivity.ripple(null));
        headTap.setOnClickListener(v -> showTeamInfo());
        // v20: long-press team header = team options (search/tasks/
        // info/clear); tap stays team info.
        headTap.setOnLongClickListener(v -> { overflowMenu(); return true; });
        headerAvatars = new FrameLayout(act);
        headTap.addView(headerAvatars);
        LinearLayout headTexts = new LinearLayout(act);
        headTexts.setOrientation(LinearLayout.VERTICAL);
        headTexts.setPadding(dp(10), 0, dp(6), 0);
        headTexts.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        titleView = text("Team Room", 17, true, Theme.TEXT);
        if (SakugaUi.on()) {
            titleView.setTypeface(SakugaUi.heavyCondensed());
            titleView.setLetterSpacing(0.02f);
        }
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headTexts.addView(titleView);
        subView = text("", 12, false,
            SakugaUi.on() ? Theme.SAKUGA_INK : Theme.MUTED);
        subView.setMaxLines(1);
        subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        headTexts.addView(subView);
        headTap.addView(headTexts);
        header.addView(headTap);

        FrameLayout menu = new FrameLayout(act);
        ImageView menuIcon = Icons.view(act, R.drawable.ic_ellipsis_vertical,
            Theme.MUTED, 22);
        FrameLayout.LayoutParams milp = new FrameLayout.LayoutParams(dp(22), dp(22));
        milp.gravity = Gravity.CENTER;
        menuIcon.setLayoutParams(milp);
        menu.addView(menuIcon);
        menu.setContentDescription("Team options");
        menu.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        if (SakugaUi.on()) {
            menu.setBackground(SakugaUi.squareButton(act));
            SakugaUi.attachPressOnly(menu);
        } else menu.setBackground(MainActivity.ripple(null));
        menu.setOnClickListener(v -> overflowMenu());
        header.addView(menu);
        root.addView(header);

        // Pinned open-tasks bar (only when open tasks exist).
        tasksBar = text("", 13, true, Theme.ACCENT_LIGHT);
        tasksBar.setGravity(Gravity.CENTER);
        tasksBar.setMinHeight(dp(48));
        tasksBar.setPadding(dp(12), dp(8), dp(12), dp(8));
        tasksBar.setBackgroundColor(Theme.CARD);
        tasksBar.setOnClickListener(v -> showTasksSheet());
        tasksBar.setVisibility(View.GONE);
        root.addView(tasksBar);

        // Search banner (visible while filtering).
        searchBanner = new LinearLayout(act);
        searchBanner.setOrientation(LinearLayout.HORIZONTAL);
        searchBanner.setGravity(Gravity.CENTER_VERTICAL);
        searchBanner.setBackgroundColor(Theme.CARD);
        searchBanner.setPadding(dp(14), dp(6), dp(8), dp(6));
        searchBanner.setVisibility(View.GONE);
        root.addView(searchBanner);

        timelineScroll = new ScrollView(act);
        timelineScroll.setFillViewport(true);
        timelineScroll.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        timelineBox = new LinearLayout(act);
        timelineBox.setOrientation(LinearLayout.VERTICAL);
        timelineBox.setPadding(dp(12), dp(10), dp(12), dp(12));
        timelineBox.setLayoutParams(new android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        timelineScroll.addView(timelineBox);
        root.addView(timelineScroll);

        root.addView(buildComposer());
        refreshAll();
        return root;
    }

    private View buildComposer() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        if (SakugaUi.on()) col.setBackground(
            new SakugaUi.GridDrawable(act));
        else col.setBackgroundColor(Theme.SURFACE);
        col.setPadding(dp(10), dp(6), dp(10), dp(9));

        // Typing bar: "agent is thinking…" + small cancel.
        typingBar = new LinearLayout(act);
        typingBar.setOrientation(LinearLayout.HORIZONTAL);
        typingBar.setGravity(Gravity.CENTER_VERTICAL);
        typingBar.setPadding(dp(6), dp(2), dp(2), dp(6));
        typingBar.setVisibility(View.GONE);
        typingText = text("", 13, true, Theme.ACCENT_LIGHT);
        typingText.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        typingBar.addView(typingText);
        TextView cancel = text("Cancel", 13, true, Theme.MUTED);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinHeight(dp(48));
        cancel.setMinWidth(dp(48));
        cancel.setPadding(dp(10), dp(4), dp(6), dp(4));
        cancel.setBackground(MainActivity.ripple(null));
        cancel.setOnClickListener(v -> cancelJob());
        typingBar.addView(cancel);
        col.addView(typingBar);

        // @-autocomplete row (while typing @name). v30: horizontally
        // scrollable — 6 member chips overflowed small screens.
        HorizontalScrollView autoScroll = new HorizontalScrollView(act);
        autoScroll.setHorizontalScrollBarEnabled(false);
        autoRow = new LinearLayout(act);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoScroll.addView(autoRow);
        autoScroll.setVisibility(View.GONE);
        autoRow.setTag(autoScroll);
        col.addView(autoScroll);

        // v43 role-suggestion chips: relevant members for the draft.
        HorizontalScrollView suggestScroll = new HorizontalScrollView(act);
        suggestScroll.setHorizontalScrollBarEnabled(false);
        suggestRow = new LinearLayout(act);
        suggestRow.setOrientation(LinearLayout.HORIZONTAL);
        suggestRow.setPadding(0, dp(2), dp(16), dp(6));
        suggestScroll.addView(suggestRow);
        suggestScroll.setVisibility(View.GONE);
        suggestRow.setTag(suggestScroll);
        col.addView(suggestScroll);

        // Member chips: @Mention pick / Broadcast multi-select.
        HorizontalScrollView hscroll = new HorizontalScrollView(act);
        hscroll.setHorizontalScrollBarEnabled(false);
        mentionRow = new LinearLayout(act);
        mentionRow.setOrientation(LinearLayout.HORIZONTAL);
        mentionRow.setPadding(0, dp(2), dp(16), dp(6));
        hscroll.addView(mentionRow);
        mentionScrollWrap = new LinearLayout(act);
        mentionScrollWrap.setOrientation(LinearLayout.VERTICAL);
        mentionScrollWrap.addView(hscroll);
        mentionScrollWrap.setVisibility(View.GONE);
        col.addView(mentionScrollWrap);

        // Composer row: mode chip | rounded input | round send.
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);

        if (SakugaUi.on()) {
            modeChip = new SakugaUi.SkewChip(act,
                Theme.SAKUGA_CARD, true);
            modeChip.setText("Ask team");
            modeChip.setTextSize(13);
            modeChip.setTextColor(Theme.SAKUGA_INK);
            modeChip.setTypeface(SakugaUi.heavyCondensed());
            SakugaUi.attachPressOnly(modeChip);
        } else {
            modeChip = text("Ask team", 12, true, Theme.ACCENT_LIGHT);
        }
        modeChip.setGravity(Gravity.CENTER);
        modeChip.setMinHeight(dp(48));
        modeChip.setMinWidth(dp(48));
        modeChip.setPadding(dp(14), dp(9),
            dp(SakugaUi.on() ? 19 : 10),
            dp(SakugaUi.on() ? 14 : 9));
        if (!SakugaUi.on()) {
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setCornerRadius(dp(18));
            chipBg.setColor(Theme.INPUT);
            chipBg.setStroke(dp(1), Theme.BORDER);
            modeChip.setBackground(MainActivity.ripple(chipBg));
        }
        modeChip.setSingleLine(true);
        modeChip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mclp = new LinearLayout.LayoutParams(
            dp(92), dp(48));
        mclp.setMargins(0, 0, dp(7), dp(3));
        modeChip.setLayoutParams(mclp);
        modeChip.setOnClickListener(v -> showModeSheet());
        row.addView(modeChip);

        composer = new EditText(act);
        composer.setHint("Message team…");
        composer.setTextColor(Theme.TEXT);
        composer.setHintTextColor(Theme.MUTED);
        composer.setTextSize(15);
        composer.setMinLines(1);
        composer.setMaxLines(4);
        if (SakugaUi.on()) {
            final SakugaUi.PanelDrawable bg =
                SakugaUi.panel(act, Theme.SAKUGA_CARD);
            composer.setBackground(bg);
            composer.setPadding(dp(16), dp(11), dp(21), dp(16));
            composer.setOnFocusChangeListener((v, hasFocus) -> {
                bg.setBorderColor(hasFocus
                    ? Theme.SAKUGA_OCEAN : Theme.SAKUGA_INK);
                if (hasFocus) scrollToBottom();
            });
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(22));
            bg.setColor(Theme.INPUT);
            bg.setStroke(dp(1), Theme.BORDER);
            composer.setBackground(bg);
            composer.setPadding(dp(16), dp(11), dp(16), dp(11));
        }
        composer.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        composer.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                saveDraft();
                refreshSendState();
                refreshAutocomplete();
                refreshSuggestions();
            }
        });
        if (!SakugaUi.on()) composer.setOnFocusChangeListener(
            (v, hasFocus) -> {
                if (hasFocus) scrollToBottom();
            });
        row.addView(composer);

        sendButton = new FrameLayout(act);
        ImageView sendIcon = Icons.view(act, R.drawable.ic_arrow_up,
            SakugaUi.on() ? Theme.SAKUGA_INK : Theme.ON_SOFT, 22);
        sendIcon.setTag("icon");
        FrameLayout.LayoutParams siilp = new FrameLayout.LayoutParams(dp(22), dp(22));
        siilp.gravity = Gravity.CENTER;
        sendIcon.setLayoutParams(siilp);
        sendButton.addView(sendIcon);
        sendButton.setContentDescription("Send to team");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(48), dp(48));
        slp.setMargins(dp(8), 0, 0, 0);
        sendButton.setLayoutParams(slp);
        if (SakugaUi.on())
            SakugaUi.attachPrimary(sendButton, "\u30c9\u30f3!");
        sendButton.setOnClickListener(v -> startChatJob());
        row.addView(sendButton);
        col.addView(row);
        return col;
    }

    private void refreshSendState() {
        if (sendButton == null || composer == null) return;
        boolean hasText = composer.getText().toString().trim().length() > 0;
        boolean jobRunning = team.pendingJob() != null;
        // v30: keep the button tappable while a job runs (possibly
        // in another team) so the tap explains itself via toast
        // instead of a silently greyed-out send.
        boolean enabled = hasText;
        boolean lit = hasText && !jobRunning;
        if (SakugaUi.on()) {
            // Coral Send panel when lit, white when empty.
            sendButton.setBackground(SakugaUi.buttonPanel(act,
                lit ? Theme.SAKUGA_CORAL : Theme.SAKUGA_CARD));
            View sIcon2 = sendButton.findViewWithTag("icon");
            if (sIcon2 instanceof ImageView)
                Icons.tint((ImageView) sIcon2, lit
                    ? Theme.SAKUGA_INK : Theme.SAKUGA_MUTED);
            sendButton.setEnabled(enabled);
            return;
        }
        GradientDrawable sbg = new GradientDrawable();
        sbg.setShape(GradientDrawable.OVAL);
        sbg.setColor(lit ? Theme.ACCENT_SOFT : Theme.INPUT);
        if (!lit) sbg.setStroke(dp(1), Theme.BORDER);
        sendButton.setBackground(MainActivity.ripple(sbg));
        View sIcon = sendButton.findViewWithTag("icon");
        if (sIcon instanceof ImageView) Icons.tint((ImageView) sIcon,
            lit ? Theme.ON_SOFT : Theme.MUTED);
        sendButton.setEnabled(enabled);
    }

    private void scrollToBottom() {
        if (timelineScroll != null) {
            timelineScroll.post(() -> timelineScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    // ---------- Drafts (per team) ----------

    private SharedPreferences drafts() {
        return act.getSharedPreferences("znode_team_drafts", Context.MODE_PRIVATE);
    }

    private void saveDraft() {
        if (composer == null || draftLoadedFor == null) return;
        try {
            drafts().edit().putString("draft_" + teamId,
                composer.getText().toString()).apply();
        } catch (Throwable ignored) { }
    }

    private void loadDraftIfNeeded() {
        if (composer == null || teamId.equals(draftLoadedFor)) return;
        draftLoadedFor = teamId;
        String draft = "";
        try { draft = drafts().getString("draft_" + teamId, ""); }
        catch (Throwable ignored) { }
        composer.setText(draft == null ? "" : draft);
        composer.setSelection(composer.getText().length());
    }

    private void clearDraft() {
        try { drafts().edit().remove("draft_" + teamId).apply(); }
        catch (Throwable ignored) { }
    }

    // ---------- Header / overflow / sheets ----------

    private void overflowMenu() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_search, "Search in this team",
            "Find a message in this room", () -> searchDialog()));
        items.add(new Ui.MenuItem(R.drawable.ic_list_checks, "Tasks",
            "Team task board", () -> showTasksSheet()));
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Roles & manager",
            "Team roles, divisions and manager", () -> showRolesSheet()));
        items.add(new Ui.MenuItem(R.drawable.ic_folder, "Team files",
            "Shared files, manual or auto-forward", () -> showFilesSheet()));
        items.add(new Ui.MenuItem(R.drawable.ic_clock, "Scheduled tasks",
            "Local reminders; run when znode is open",
            () -> showScheduledSheet()));
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Team info",
            "Members and their team sessions", () -> showTeamInfo()));
        items.add(new Ui.MenuItem(R.drawable.ic_file_text, "Rename team",
            team.teamName(teamId), () -> host.renameTeam(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_user_plus, "Edit members",
            "Choose which agents are in this team",
            () -> host.editTeamMembers(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Delete team",
            "Chat history and tasks on this phone are deleted",
            true, null, () -> host.deleteTeam(teamId)));
        items.add(new Ui.MenuItem(R.drawable.ic_x, "Clear chat history",
            "Messages on this phone are deleted. Tasks stay.",
            true, null, () -> Ui.builder(act)
                .setTitle("Clear " + team.teamName(teamId) + " history?")
                .setMessage("This team's messages on this phone are "
                    + "deleted. Tasks stay.")
                .setPositiveButton("Clear", (dd, w) -> {
                    team.clearTimeline(teamId);
                    refreshTimeline();
                    host.onTeamDataChanged();
                })
                .setNegativeButton("Cancel", null).show()));
        Ui.menuSheet(act, team.teamName(teamId), null, items);
    }

    private void searchDialog() {
        EditText input = new EditText(act);
        input.setHint("Search messages…");
        input.setSingleLine(true);
        input.setText(searchQuery);
        Ui.styleInput(input);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        col.addView(input);
        Ui.builder(act)
            .setTitle("Search in " + team.teamName(teamId))
            .setView(col)
            .setPositiveButton("Search", (d, w) -> {
                searchQuery = input.getText().toString().trim();
                refreshSearchBanner();
                refreshTimeline();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void refreshSearchBanner() {
        if (searchBanner == null) return;
        searchBanner.removeAllViews();
        if (searchQuery.isEmpty()) {
            searchBanner.setVisibility(View.GONE);
            return;
        }
        searchBanner.setVisibility(View.VISIBLE);
        ImageView searchIcon = Icons.view(act, R.drawable.ic_search,
            Theme.ACCENT_LIGHT, 18);
        LinearLayout.LayoutParams scilp = new LinearLayout.LayoutParams(dp(18), dp(18));
        scilp.setMargins(0, 0, dp(8), 0);
        searchIcon.setLayoutParams(scilp);
        searchBanner.addView(searchIcon);
        TextView label = text("“" + searchQuery + "”", 13, true,
            Theme.ACCENT_LIGHT);
        label.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        searchBanner.addView(label);
        TextView clear = text("Clear", 13, true, Theme.MUTED);
        clear.setPadding(dp(10), dp(4), dp(6), dp(4));
        clear.setBackground(MainActivity.ripple(null));
        clear.setOnClickListener(v -> {
            searchQuery = "";
            refreshSearchBanner();
            refreshTimeline();
        });
        searchBanner.addView(clear);
    }

    private void showTeamInfo() {
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(14), dp(20), dp(8));

        FrameLayout stack = stackedAvatars(52, 20);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(52));
        stlp.gravity = Gravity.CENTER_HORIZONTAL;
        stack.setLayoutParams(stlp);
        col.addView(stack);

        TextView name = text(team.teamName(teamId), 19, true, Theme.TEXT);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(10), 0, 0);
        col.addView(name);
        int n = memberCount();
        TextView sub = text(n + (n == 1 ? " member" : " members")
            + "  •  " + openTaskCount() + " open tasks",
            13, false, Theme.MUTED);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(2), 0, dp(10));
        col.addView(sub);

        for (int s : namedMembers()) {
            final int slot = s;
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(6), dp(7), dp(6), dp(7));
            row.setBackground(MainActivity.ripple(null));
            AvatarView avatar = new AvatarView(act);
            avatar.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), isRecent(slot));
            avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
            row.addView(avatar);
            LinearLayout texts = new LinearLayout(act);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(12), 0, dp(8), 0);
            texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            texts.addView(text(store.name(slot), 15, true, Theme.TEXT));
            String role = team.teamRole(teamId, slot).trim();
            if (role.isEmpty()) role = store.role(slot).trim();
            if (team.managerSlot(teamId) == slot)
                role = (role.isEmpty() ? "manager" : role + " · manager");
            long opened = store.lastOpened(slot);
            String status = isRecent(slot) ? "opened recently"
                : opened > 0 ? "last opened " + DateUtils.getRelativeTimeSpanString(
                    opened, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                : "not opened yet";
            JSONObject link = TeamLinkStore.get(act, teamId, slot,
                team.teamName(teamId));
            String sessionStatus = link == null
                ? "session auto-setup on first message"
                : "session linked (" + link.optString("source", "manual") + ")";
            texts.addView(text((role.isEmpty() ? "" : role + "  •  ") + status,
                12, false, isRecent(slot) ? Theme.ACCENT_LIGHT : Theme.MUTED));
            texts.addView(text(sessionStatus, 12, true,
                link == null ? Theme.MUTED : Theme.ACCENT_LIGHT));
            row.addView(texts);
            row.setOnClickListener(v -> host.openSlotNormal(slot));
            row.setOnLongClickListener(v -> {
                host.editAgentProfile(slot);
                return true;
            });
            col.addView(row);
            // v30: three buttons overflowed small screens / large
            // font scale; scroll horizontally instead of clipping.
            HorizontalScrollView linkScroll =
                new HorizontalScrollView(act);
            linkScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout linkRow = new LinearLayout(act);
            linkRow.setOrientation(LinearLayout.HORIZONTAL);
            linkRow.setPadding(dp(54), 0, dp(6), dp(8));
            linkScroll.addView(linkRow);
            if (link != null) {
                final String linkUrl = link.optString("url");
                Button open = smallButton("Open session");
                open.setOnClickListener(v -> host.openLinkedSession(slot, linkUrl));
                linkRow.addView(open);
                Button unlink = smallButton("Unlink");
                unlink.setOnClickListener(v -> {
                    TeamLinkStore.remove(act, teamId, slot);
                    Diagnostics.log("team-link removed team="
                        + team.teamName(teamId) + " slot" + slot);
                    TopToast.show(act, store.name(slot)
                        + " unlinked from " + team.teamName(teamId), false);
                    if (holder[0] != null) holder[0].dismiss();
                    showTeamInfo();
                });
                linkRow.addView(unlink);
                Button reset = smallButton("Reset session");
                reset.setOnClickListener(v -> Ui.builder(act)
                    .setTitle("Reset " + store.name(slot) + "'s team session?")
                    .setMessage("znode forgets the linked session and the "
                        + "charter flag. The session itself stays in "
                        + store.name(slot) + "'s account. Link a fresh "
                        + "session from their slot menu, or just send a team message and znode auto-creates one.")
                    .setPositiveButton("Reset", (dd, w) -> {
                        TeamLinkStore.remove(act, teamId, slot);
                        Diagnostics.log("team-link reset team="
                            + team.teamName(teamId) + " slot" + slot);
                        if (holder[0] != null) holder[0].dismiss();
                        showTeamInfo();
                    })
                    .setNegativeButton("Cancel", null).show());
                linkRow.addView(reset);
            } else {
                Button how = smallButton("Auto-setup / link");
                how.setOnClickListener(v -> Ui.builder(act)
                    .setTitle("Link " + store.name(slot) + "'s session")
                    .setMessage("Nothing to do: on the first team "
                        + "message znode creates the dedicated session "
                        + "in " + store.name(slot) + "'s account "
                        + "automatically. Manual option: open their "
                        + "slot, open a side chat, then ⋮ menu > Link "
                        + "this session to a team…")
                    .setPositiveButton("Open slot",
                        (dd, w) -> host.openSlotNormal(slot))
                    .setNegativeButton("Later", null).show());
                linkRow.addView(how);
            }
            Button roleBtn = smallButton("Role");
            roleBtn.setOnClickListener(v -> editTeamRole(slot, holder));
            linkRow.addView(roleBtn);
            Button mgrBtn = smallButton(
                team.managerSlot(teamId) == slot ? "Manager ✓" : "Make manager");
            mgrBtn.setOnClickListener(v -> {
                team.setManagerSlot(teamId,
                    team.managerSlot(teamId) == slot ? 0 : slot);
                if (holder[0] != null) holder[0].dismiss();
                showTeamInfo();
            });
            linkRow.addView(mgrBtn);
            col.addView(linkScroll);
        }
        if (memberCount() == 0) {
            col.addView(text("No members yet — edit members to add agents.",
                13, false, Theme.MUTED));
        }

        ScrollView scroll = new ScrollView(act);
        scroll.addView(col);
        AlertDialog dialog = Ui.builder(act)
            .setView(scroll)
            .setPositiveButton("Done", null)
            .setNeutralButton("Edit members",
                (d, w) -> host.editTeamMembers(teamId))
            .setNegativeButton("More…", (d, w) -> host.teamMenu(teamId))
            .create();
        holder[0] = dialog;
        dialog.show();
    }

    private FrameLayout stackedAvatars(int sizeDp, int overlapDp) {
        FrameLayout stack = new FrameLayout(act);
        List<Integer> members = namedMembers();
        int shown = Math.min(3, members.size());
        int step = sizeDp - overlapDp;
        int width = shown == 0 ? sizeDp : sizeDp + (shown - 1) * step;
        stack.setLayoutParams(new LinearLayout.LayoutParams(dp(width), dp(sizeDp)));
        if (shown == 0) {
            FrameLayout none = new FrameLayout(act);
            ImageView noneIcon = Icons.view(act, R.drawable.ic_plus,
                Theme.ACCENT_LIGHT, 20);
            FrameLayout.LayoutParams nilp = new FrameLayout.LayoutParams(dp(20), dp(20));
            nilp.gravity = Gravity.CENTER;
            noneIcon.setLayoutParams(nilp);
            none.addView(noneIcon);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(Theme.CARD);
            bg.setStroke(dp(1), Theme.BORDER);
            none.setBackground(bg);
            none.setLayoutParams(new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
            stack.addView(none);
            return stack;
        }
        for (int i = 0; i < shown; i++) {
            int slot = members.get(i);
            AvatarView avatar = new AvatarView(act);
            avatar.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), isRecent(slot));
            FrameLayout.LayoutParams lp =
                new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
            lp.leftMargin = dp(i * step);
            avatar.setLayoutParams(lp);
            stack.addView(avatar);
        }
        return stack;
    }

    // ---------- Refresh ----------

    public void refreshAll() {
        if (team.teamById(teamId) == null) {
            JSONObject first = team.firstTeam();
            if (first != null) teamId = first.optString("id", teamId);
        }
        loadDraftIfNeeded();
        if (titleView != null) titleView.setText(displayTeamName());
        if (headerAvatars != null) {
            StringBuilder hs = new StringBuilder(teamId);
            for (int s : namedMembers())
                hs.append('|').append(s).append(':').append(store.name(s));
            if (!hs.toString().equals(headerSig)
                    || headerAvatars.getChildCount() == 0) {
                headerSig = hs.toString();
                headerAvatars.removeAllViews();
                FrameLayout stack = stackedAvatars(40, 15);
                headerAvatars.setLayoutParams(
                    new LinearLayout.LayoutParams(
                        stack.getLayoutParams().width, dp(40)));
                headerAvatars.addView(stack);
            }
        }
        if (composer != null) {
            composer.setHint(team.teamById(teamId) == null
                ? "Make a team first…"
                : "Message " + team.teamName(teamId) + "…");
        }
        refreshSubtitle();
        refreshTasksBar();
        refreshSearchBanner();
        refreshModeChip();
        refreshMentionChips();
        refreshTimeline();
        refreshTasks();
        refreshStatus();
        refreshSendState();
        checkScheduled();
        startScheduledTimer();
    }

    private JSONObject jobForThisTeam() {
        JSONObject job = team.pendingJob();
        if (job != null && teamId.equals(job.optString("teamId", teamId))) return job;
        return null;
    }

    // v33 plain per-member phase: setting up / opening / sending /
    // waiting for reply — from slot progress file, job phase fallback.
    private String phaseText(JSONObject job, int slot) {
        String phase = headlessPhases.get(slot);
        if (phase == null || phase.isEmpty())
            phase = TeamStore.readFile(team.progressFile(slot));
        if (phase == null || phase.trim().isEmpty())
            phase = job == null ? "" : job.optString("phase", "");
        String name = store.name(slot);
        switch (phase == null ? "" : phase.trim()) {
            case "setting-up": return "Setting up " + name + "'s team session…";
            case "opening": return "Opening " + name + "'s team session…";
            case "sending": return "Sending to " + name + "…";
            case "waiting": return "Waiting for " + name + " to reply…";
            default: return name + " is thinking…";
        }
    }

    private void refreshSubtitle() {
        if (subView == null) return;
        JSONObject job = jobForThisTeam();
        if (job != null) {
            int waiting = job.optInt("waitingSlot", 0);
            if ("headless".equals(job.optString("engine")) && headless != null
                    && headless.isRunning() && !headlessPhases.isEmpty()) {
                int first = headlessPhases.keySet().iterator().next();
                subView.setText(phaseText(job, first) + "  (" + headlessDone
                    + "/" + headlessTotal + " done)");
                subView.setTextColor(Theme.ACCENT_LIGHT);
                return;
            }
            if (waiting >= 1) {
                subView.setText(phaseText(job, waiting));
                subView.setTextColor(Theme.ACCENT_LIGHT);
                return;
            }
        }
        subView.setTextColor(SakugaUi.on()
            ? Theme.SAKUGA_INK : Theme.MUTED);
        List<Integer> members = namedMembers();
        if (members.isEmpty()) {
            subView.setText("no members yet — tap to add agents");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < members.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(store.name(members.get(i)));
        }
        sb.append("  •  ").append(members.size())
            .append(members.size() == 1 ? " member" : " members");
        subView.setText(sb.toString());
    }

    private int openTaskCount() {
        int n = 0;
        JSONArray tasks = team.tasks(teamId);
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t != null && TeamPower.taskOpen(t.optString("status", "queued"))) n++;
        }
        return n;
    }

    private void refreshTasksBar() {
        if (tasksBar == null) return;
        int open = openTaskCount();
        if (open > 0) {
            tasksBar.setText(open + " open task" + (open == 1 ? "" : "s")
                + "  —  tap to view");
            tasksBar.setVisibility(View.VISIBLE);
        } else {
            tasksBar.setVisibility(View.GONE);
        }
    }

    private String modeLabel() {
        if ("relay".equals(mode)) return "Relay";
        if ("mention".equals(mode)) return "@Mention";
        if ("broadcast".equals(mode)) return "Broadcast";
        return "Ask team";
    }

    private void refreshModeChip() {
        if (modeChip != null) modeChip.setText(modeLabel());
        if (mentionScrollWrap != null) {
            mentionScrollWrap.setVisibility(
                ("mention".equals(mode) || "broadcast".equals(mode))
                    ? View.VISIBLE : View.GONE);
        }
    }

    private void showModeSheet() {
        // v32: rounded sheet, icon tiles, check on current mode.
        String[][] options = {
            {"ask", "Ask team", "Asks every member, one by one."},
            {"relay", "Relay", "Asks members in order, each shown "
                + "the previous replies."},
            {"mention", "@Mention", "Only the member you pick is asked. "
                + "Tip: type @ in the message too."},
            {"broadcast", "Broadcast", "Pick agents below; each gets "
                + "the same message, results shown per agent."},
        };
        int[] icons = {R.drawable.ic_users, R.drawable.ic_rotate_cw,
            R.drawable.ic_at_sign, R.drawable.ic_send};
        LinearLayout col = Ui.sheetColumn(act, "How should the team reply?",
            null);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(14), 0, 0);
        col.addView(list);
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        for (int i = 0; i < options.length; i++) {
            final String key = options[i][0];
            boolean current = key.equals(mode);
            Ui.MenuItem item = new Ui.MenuItem(icons[i], options[i][1],
                options[i][2] + (current ? "  \u2022  current" : ""),
                () -> {
                    mode = key;
                    refreshModeChip();
                    refreshMentionChips();
                });
            View row = Ui.menuRow(act, item, () -> {
                if (holder[0] != null) holder[0].dismiss();
                item.action.run();
            });
            if (current) {
                row.setBackground(Ui.ripple(act,
                    Ui.rounded(act, Theme.CARD_TOP, 18, Theme.ACCENT)));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(10));
            row.setLayoutParams(lp);
            list.addView(row);
        }
        // v43 toggles: manager summary + auto-forward files.
        list.addView(toggleRow("Manager summary after Ask",
            team.summaryAfterAsk(teamId), on -> {
                team.setTeamField(teamId, "summaryAfterAsk", on);
                TopToast.show(act, on
                    ? "Manager will summarise Ask/Broadcast rounds"
                    : "Manager summary off", false);
            }));
        list.addView(toggleRow("Auto-forward shared files",
            team.autoForwardFiles(teamId), on -> {
                team.setTeamField(teamId, "autoForwardFiles", on);
                TopToast.show(act, on
                    ? "Shared files auto-forward (announced in room)"
                    : "Shared files forward only when you tap", false);
            }));
        holder[0] = Ui.showSheet(act, col);
    }

    private interface TogglePick { void picked(boolean on); }

    private View toggleRow(String label, boolean on, TogglePick cb) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12),
            dp(SakugaUi.on() ? 19 : 14),
            dp(SakugaUi.on() ? 17 : 12));
        row.setMinimumHeight(dp(48));
        row.setBackground(SakugaUi.on()
            ? SakugaUi.panelCard(act)
            : Ui.rounded(act, Theme.CARD, 18, Theme.BORDER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        row.setLayoutParams(lp);
        TextView t = text(label, 14, true, Theme.TEXT);
        t.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(t);
        android.widget.Switch sw = new android.widget.Switch(act);
        Ui.styleSwitch(sw);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((v, checked) -> cb.picked(checked));
        row.addView(sw);
        return row;
    }


    // ---------- v43 Phase 5: suggestions / roles / files / schedule ----------

    private java.util.Map<Integer,String> roleMap() {
        java.util.Map<Integer,String> out = new java.util.LinkedHashMap<>();
        for (int s : namedMembers()) {
            String r = team.teamRole(teamId, s).trim();
            if (r.isEmpty()) r = store.role(s).trim();
            out.put(s, r);
        }
        return out;
    }

    private void refreshSuggestions() {
        if (suggestRow == null || composer == null) return;
        suggestRow.removeAllViews();
        List<Integer> hits = TeamPower.suggestSlots(
            composer.getText().toString(), roleMap());
        Object wrap = suggestRow.getTag();
        if (wrap instanceof View)
            ((View) wrap).setVisibility(
                hits.isEmpty() ? View.GONE : View.VISIBLE);
        for (int slot : hits) {
            final int s = slot;
            TextView chip = text("Suggested: @" + memberLabel(s)
                + " (" + roleMap().get(s) + ")", 12, true,
                Theme.ACCENT_LIGHT);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(18));
            bg.setColor(Theme.CARD);
            bg.setStroke(dp(1), Theme.ACCENT);
            chip.setBackground(MainActivity.ripple(bg));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), 0, dp(3), 0);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                mentionTarget = s;
                mode = "mention";
                refreshModeChip();
                refreshMentionChips();
                TopToast.show(act, "Only " + store.name(s)
                    + " will be asked", false);
            });
            suggestRow.addView(chip);
        }
    }

    private void editTeamRole(int slot, AlertDialog[] holder) {
        EditText input = new EditText(act);
        input.setHint("Role / division, e.g. builder · app");
        input.setSingleLine(true);
        input.setText(team.teamRole(teamId, slot));
        Ui.styleInput(input);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        col.addView(input);
        Ui.builder(act)
            .setTitle(store.name(slot) + "'s team role")
            .setMessage("Used in the team charter and role "
                + "suggestions. Empty clears it.")
            .setView(col)
            .setPositiveButton("Save", (d, w) -> {
                team.setTeamRole(teamId, slot,
                    input.getText().toString());
                if (holder != null && holder[0] != null)
                    holder[0].dismiss();
                showTeamInfo();
            })
            .setNegativeButton("Cancel", null).show();
    }

    private void showRolesSheet() {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int s : namedMembers()) {
            final int slot = s;
            String role = roleMap().get(s);
            items.add(new Ui.MenuItem(R.drawable.ic_users,
                store.name(s) + (team.managerSlot(teamId) == s
                    ? " · manager" : ""),
                role == null || role.isEmpty() ? "No team role — tap to set"
                    : role,
                () -> editTeamRole(slot, null)));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_check,
            "Manager summary after Ask: "
                + (team.summaryAfterAsk(teamId) ? "on" : "off"),
            "Manager compares replies and summarises", () -> {
                team.setTeamField(teamId, "summaryAfterAsk",
                    !team.summaryAfterAsk(teamId));
                showRolesSheet();
            }));
        Ui.menuSheet(act, "Roles & manager",
            "Tap a member to set role/division. Make manager in "
                + "Team info.", items);
    }

    private void showFilesSheet() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(16));
        col.addView(text("Shared team files live in Downloads/znode. "
            + "Forward tells teammates about a file; auto-forward is "
            + (team.autoForwardFiles(teamId) ? "ON (announced)."
                : "off — you tap Forward."),
            13, false, Theme.MUTED));
        JSONArray files = team.sharedFiles(teamId);
        if (files.length() == 0) {
            col.addView(text("\nNo shared files yet. Add a recent "
                + "download below.", 13, false, Theme.MUTED));
        }
        for (int i = files.length() - 1; i >= 0; i--) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            final long fid = f.optLong("id");
            final String fname = f.optString("name", "file");
            final int from = f.optInt("from", 0);
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView label = text("📎 " + fname + "\nfrom "
                + (from >= 1 ? store.name(from) : store.ownerLabel())
                + " · forwarded to "
                + (f.optJSONArray("forwardedTo") == null ? 0
                    : f.optJSONArray("forwardedTo").length()),
                13, false, Theme.TEXT);
            label.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(label);
            Button fwd = smallButton("Forward");
            fwd.setOnClickListener(v -> forwardFile(fid, fname, from, false));
            row.addView(fwd);
            col.addView(row);
        }
        col.addView(text("\nAdd a recent download:", 13, true, Theme.TEXT));
        int shown = 0;
        for (Downloads.Entry e : Downloads.list(act)) {
            if (!"done".equals(e.status) || shown >= 8) continue;
            shown++;
            final Downloads.Entry entry = e;
            Button add = smallButton("Share " + e.name);
            add.setOnClickListener(v -> {
                JSONObject f = team.addSharedFile(teamId, entry.name,
                    entry.slot, entry.id);
                team.addTimeline(teamId, -1, "📎 Shared file: "
                    + entry.name);
                if (f != null && team.autoForwardFiles(teamId)) {
                    forwardFile(f.optLong("id"), entry.name,
                        entry.slot, true);
                } else {
                    TopToast.show(act, "Shared. Tap Forward in "
                        + "Team files to tell teammates.", false);
                    refreshAll();
                }
            });
            col.addView(add);
        }
        if (shown == 0) col.addView(text("No finished downloads yet.",
            13, false, Theme.MUTED));
        ScrollView scroll = new ScrollView(act);
        scroll.addView(col);
        Ui.builder(act).setTitle("Team files — " + team.teamName(teamId))
            .setView(scroll).setPositiveButton("Done", null).show();
    }

    private void forwardFile(long fileId, String fileName, int from,
                             boolean auto) {
        if (team.pendingJob() != null) {
            TopToast.show(act, "A team job is already running.", false);
            return;
        }
        List<Integer> targets = TeamPower.forwardTargets(
            namedMembers(), from);
        if (targets.isEmpty()) {
            TopToast.show(act, "No teammates to forward to.", false);
            return;
        }
        String msg = TeamPower.fileForwardMessage(team.teamName(teamId),
            fileName, from >= 1 ? store.name(from) : "", auto);
        team.addTimeline(teamId, -1, (auto ? "📎 Auto-forwarded: "
            : "📎 Forwarded: ") + fileName + " to "
            + targets.size() + " teammate(s)");
        team.markFileForwarded(teamId, fileId, targets);
        startJob("broadcast", targets, msg, -1L);
    }

    private void showScheduledSheet() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(16));
        col.addView(text("Scheduled team tasks are local to this "
            + "phone. They run when znode is open — if the phone is "
            + "off or Android kills znode, they wait and say so.",
            13, false, Theme.MUTED));
        JSONArray jobs = team.scheduled(teamId);
        if (jobs.length() == 0)
            col.addView(text("\nNone scheduled.", 13, false, Theme.MUTED));
        for (int i = jobs.length() - 1; i >= 0; i--) {
            JSONObject j = jobs.optJSONObject(i);
            if (j == null) continue;
            final long jid = j.optLong("id");
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView label = text("⏰ " + j.optString("text") + "\n"
                + j.optString("status", "queued") + " · "
                + TeamPower.scheduledLabel(j.optLong("at"),
                    System.currentTimeMillis()),
                13, false, Theme.TEXT);
            label.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(label);
            Button cancel = smallButton("Cancel");
            cancel.setOnClickListener(v -> {
                team.updateScheduled(teamId, jid, "cancelled");
                TopToast.show(act, "Scheduled task cancelled", false);
            });
            row.addView(cancel);
            col.addView(row);
        }
        Button add = bigButton("Schedule a task", Theme.ACCENT_SOFT);
        add.setOnClickListener(v -> newScheduledDialog());
        col.addView(add);
        ScrollView scroll = new ScrollView(act);
        scroll.addView(col);
        Ui.builder(act)
            .setTitle("Scheduled — " + team.teamName(teamId))
            .setView(scroll).setPositiveButton("Done", null).show();
    }

    private void newScheduledDialog() {
        EditText input = new EditText(act);
        input.setHint("Message for the team…");
        Ui.styleInput(input);
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        col.addView(input);
        String[] delays = {"In 10 minutes", "In 1 hour", "Tomorrow"};
        long[] delayMs = {10 * 60000L, 3600000L, 24 * 3600000L};
        Ui.builder(act).setTitle("Schedule team task")
            .setMessage("Runs when znode is open at/after that time.")
            .setView(col)
            .setPositiveButton("Choose time", (d, w) -> {
                String textNow = input.getText().toString().trim();
                if (textNow.isEmpty()) {
                    TopToast.show(act, "Write the task first", false);
                    return;
                }
                java.util.List<Ui.MenuItem> items =
                    new java.util.ArrayList<>();
                for (int i = 0; i < delays.length; i++) {
                    final long at = System.currentTimeMillis() + delayMs[i];
                    items.add(new Ui.MenuItem(R.drawable.ic_clock,
                        delays[i], null, () -> {
                            team.addScheduled(teamId, textNow, mode, at);
                            TopToast.show(act, "Scheduled — runs "
                                + "when znode is open", false);
                        }));
                }
                Ui.menuSheet(act, "When?", null, items);
            })
            .setNegativeButton("Cancel", null).show();
    }

    /** Due scheduled tasks run once, only while the room is open. */
    private void checkScheduled() {
        if (team.pendingJob() != null) return;
        JSONArray jobs = team.scheduled(teamId);
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject j = jobs.optJSONObject(i);
            if (j == null) continue;
            if (!TeamPower.scheduledDue(j.optLong("at"),
                    System.currentTimeMillis(),
                    j.optString("status", "queued"))) continue;
            List<Integer> queue = namedMembers();
            if (queue.isEmpty()) return; // stays queued, honest
            team.updateScheduled(teamId, j.optLong("id"), "done");
            String textNow = j.optString("text", "");
            team.addTimeline(teamId, 0, "⏰ " + textNow);
            startJob(j.optString("mode", "ask"), queue, textNow, -1L);
            return;
        }
    }

    private void refreshMentionChips() {
        if (mentionRow == null) return;
        // v30: mention target removed from the team (edit members
        // mid-session) — fall back to the first member instead of
        // a stale slot no chip shows as selected.
        if (!isMember(mentionTarget) && !namedMembers().isEmpty()) {
            mentionTarget = namedMembers().get(0);
        }
        StringBuilder cs = new StringBuilder(mode)
            .append('|').append(mentionTarget);
        for (int s : namedMembers())
            cs.append('|').append(s).append(':').append(store.name(s))
              .append(':').append(selected[s]);
        if (cs.toString().equals(chipsSig)
                && mentionRow.getChildCount() > 0) return;
        chipsSig = cs.toString();
        mentionRow.removeAllViews();
        for (int s : namedMembers()) {
            final int slot = s;
            boolean on = "broadcast".equals(mode)
                ? selected[slot] : mentionTarget == slot;
            LinearLayout chip = new LinearLayout(act);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setMinimumHeight(dp(48));
            chip.setPadding(dp(5), dp(4), dp(12), dp(4));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            bg.setColor(on ? Theme.CARD_TOP : Theme.CARD);
            bg.setStroke(dp(on ? 2 : 1), on ? Theme.ACCENT : Theme.BORDER);
            chip.setBackground(MainActivity.ripple(bg));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), 0, dp(3), 0);
            chip.setLayoutParams(lp);
            AvatarView avatar = new AvatarView(act);
            avatar.setAgent(store.avatarBitmap(slot), store.name(slot), slot,
                store.color(slot), isRecent(slot));
            avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(30)));
            chip.addView(avatar);
            TextView name = text("@" + memberLabel(slot), 13, on,
                on ? Theme.TEXT : Theme.MUTED);
            name.setMaxLines(1);
            name.setPadding(dp(7), 0, 0, 0);
            chip.addView(name);
            chip.setOnClickListener(v -> {
                if ("broadcast".equals(mode)) selected[slot] = !selected[slot];
                else mentionTarget = slot;
                refreshMentionChips();
            });
            chip.setOnLongClickListener(v -> {
                host.editAgentProfile(slot);
                return true;
            });
            mentionRow.addView(chip);
        }
        if (namedMembers().isEmpty()) {
            TextView none = text("No members in this team yet — tap the "
                + "header to add agents.", 13, false, Theme.MUTED);
            none.setPadding(dp(4), dp(6), dp(4), dp(6));
            mentionRow.addView(none);
        }
    }

    private void setAutoVisible(boolean visible) {
        if (autoRow == null) return;
        autoRow.setVisibility(visible ? View.VISIBLE : View.GONE);
        Object wrap = autoRow.getTag();
        if (wrap instanceof View) {
            ((View) wrap).setVisibility(
                visible ? View.VISIBLE : View.GONE);
        }
    }

    private void refreshAutocomplete() {
        if (autoRow == null || composer == null) return;
        autoRow.removeAllViews();
        String textNow = composer.getText().toString();
        int cursor = Math.min(composer.getSelectionStart(), textNow.length());
        if (cursor < 0) cursor = textNow.length();
        Matcher m = MENTION_TAIL.matcher(textNow.substring(0, cursor));
        if (!m.find()) {
            setAutoVisible(false);
            return;
        }
        String partial = m.group(1).toLowerCase(Locale.ROOT);
        int shown = 0;
        for (int s : namedMembers()) {
            final int slot = s;
            String name = store.name(slot);
            if (!partial.isEmpty()
                    && !name.toLowerCase(Locale.ROOT).startsWith(partial)) continue;
            LinearLayout chip = new LinearLayout(act);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setMinimumHeight(dp(48));
            chip.setPadding(dp(5), dp(4), dp(12), dp(4));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20));
            bg.setColor(Theme.CARD_TOP);
            bg.setStroke(dp(1), Theme.ACCENT);
            chip.setBackground(MainActivity.ripple(bg));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(3), dp(2), dp(3), dp(6));
            chip.setLayoutParams(lp);
            AvatarView avatar = new AvatarView(act);
            avatar.setAgent(store.avatarBitmap(slot), name, slot,
                store.color(slot), isRecent(slot));
            avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
            chip.addView(avatar);
            TextView label = text("@" + memberLabel(slot), 13, true,
                Theme.TEXT);
            label.setPadding(dp(7), 0, 0, 0);
            chip.addView(label);
            chip.setOnClickListener(v -> {
                String cur = composer.getText().toString();
                int curPos = Math.min(composer.getSelectionStart(), cur.length());
                Matcher mm = MENTION_TAIL.matcher(cur.substring(0, curPos));
                if (mm.find()) {
                    String replaced = cur.substring(0, mm.start())
                        + (mm.start() > 0 ? " " : "") + "@" + name + " "
                        + cur.substring(curPos);
                    composer.setText(replaced);
                    int pos = mm.start() + (mm.start() > 0 ? 1 : 0)
                        + name.length() + 2;
                    composer.setSelection(Math.min(pos, replaced.length()));
                }
                mentionTarget = slot;
                mode = "mention";
                refreshModeChip();
                refreshMentionChips();
                composer.requestFocus();
            });
            autoRow.addView(chip);
            shown++;
        }
        setAutoVisible(shown > 0);
    }

    // ---------- Timeline (chat bubbles) ----------

    private long timelineHash(JSONArray timeline, int count) {
        long h = 1469598103934665603L;
        for (int i = 0; i < Math.min(count, timeline.length()); i++) {
            JSONObject e = timeline.optJSONObject(i);
            if (e == null) continue;
            String s = e.optInt("from", -1) + "|" + e.optLong("ts", 0)
                + "|" + e.optString("text", "")
                + "|" + e.optString("reaction", "");
            for (int c = 0; c < s.length(); c++) {
                h ^= s.charAt(c);
                h *= 1099511628211L;
            }
        }
        return h;
    }

    private void refreshTimeline() {
        if (timelineBox == null) return;
        JSONArray timeline = team.timeline(teamId);
        String q = searchQuery.toLowerCase(Locale.ROOT);
        lastReplyTs = 0;
        for (int i = 0; i < timeline.length(); i++) {
            JSONObject e = timeline.optJSONObject(i);
            if (e != null && e.optInt("from", -1) >= 1)
                lastReplyTs = Math.max(lastReplyTs, e.optLong("ts", 0));
        }
        // v47 append path: unchanged prefix + new tail = add rows
        // only (no whole-timeline recreation per reply).
        boolean canAppend = q.isEmpty() && teamId.equals(renderedTeam)
            && renderedCount > 0 && timeline.length() >= renderedCount
            && timelineHash(timeline, renderedCount)
                == renderedPrefixHash;
        if (canAppend) {
            if (typingRowView != null
                    && typingRowView.getParent() == timelineBox)
                timelineBox.removeView(typingRowView);
            typingRowView = null;
            for (int idx = renderedCount; idx < timeline.length();
                    idx++) {
                JSONObject e = timeline.optJSONObject(idx);
                if (e == null) continue;
                int from = e.optInt("from", -1);
                long ts = e.optLong("ts", 0);
                String day = dayLabel(ts);
                if (!day.equals(lastRenderedDay)) {
                    timelineBox.addView(centerPill(day));
                    lastRenderedDay = day;
                    lastRenderedFrom = Integer.MIN_VALUE;
                }
                boolean grouped = from == lastRenderedFrom && from != -1
                    && ts - lastRenderedTs < 5L * 60 * 1000;
                if (grouped && lastFooterView != null)
                    lastFooterView.setVisibility(View.GONE);
                timelineBox.addView(messageRow(idx, e, grouped, true));
                lastRenderedFrom = from;
                lastRenderedTs = ts;
            }
            renderedCount = timeline.length();
            renderedPrefixHash = timelineHash(timeline, renderedCount);
            if (jobForThisTeam() != null) {
                typingRowView = typingBubble();
                timelineBox.addView(typingRowView);
            }
            scrollToBottom();
            return;
        }
        timelineBox.removeAllViews();
        typingRowView = null;
        lastFooterView = null;
        List<Integer> visible = new ArrayList<>();
        for (int i = 0; i < timeline.length(); i++) {
            JSONObject e = timeline.optJSONObject(i);
            if (e == null) continue;
            if (!q.isEmpty() && !e.optString("text", "")
                    .toLowerCase(Locale.ROOT).contains(q)) continue;
            visible.add(i);
        }
        renderedTeam = teamId;
        renderedSearch = q;
        renderedCount = q.isEmpty() ? timeline.length() : -1;
        renderedPrefixHash = timelineHash(timeline, timeline.length());
        if (visible.isEmpty()) {
            if (q.isEmpty()) timelineBox.addView(emptyState());
            else timelineBox.addView(centerPill(
                "No messages match \u201c" + searchQuery + "\u201d"));
            lastRenderedFrom = Integer.MIN_VALUE;
            lastRenderedDay = "";
            return;
        }
        int prevFrom = Integer.MIN_VALUE;
        long prevTs = 0;
        String prevDay = "";
        for (int vi = 0; vi < visible.size(); vi++) {
            int idx = visible.get(vi);
            JSONObject e = timeline.optJSONObject(idx);
            int from = e.optInt("from", -1);
            long ts = e.optLong("ts", 0);
            String day = dayLabel(ts);
            if (!day.equals(prevDay)) {
                timelineBox.addView(centerPill(day));
                prevDay = day;
                prevFrom = Integer.MIN_VALUE;
            }
            boolean grouped = from == prevFrom && from != -1
                && ts - prevTs < 5L * 60 * 1000 && q.isEmpty();
            // Footer (time/ticks) on group-last only.
            boolean groupLast = true;
            if (vi + 1 < visible.size() && q.isEmpty()) {
                JSONObject n = timeline.optJSONObject(visible.get(vi + 1));
                if (n != null && n.optInt("from", -2) == from
                        && from != -1
                        && n.optLong("ts", 0) - ts < 5L * 60 * 1000
                        && day.equals(dayLabel(n.optLong("ts", 0))))
                    groupLast = false;
            }
            timelineBox.addView(messageRow(idx, e, grouped, groupLast));
            prevFrom = from;
            prevTs = ts;
            lastRenderedFrom = from;
            lastRenderedTs = ts;
            lastRenderedDay = day;
        }
        if (jobForThisTeam() != null) {
            typingRowView = typingBubble();
            timelineBox.addView(typingRowView);
        }
        scrollToBottom();
    }

    private String dayLabel(long ts) {
        if (ts <= 0) return "";
        if (DateUtils.isToday(ts)) return "Today";
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -1);
        Calendar when = Calendar.getInstance();
        when.setTimeInMillis(ts);
        if (cal.get(Calendar.YEAR) == when.get(Calendar.YEAR)
                && cal.get(Calendar.DAY_OF_YEAR) == when.get(Calendar.DAY_OF_YEAR)) {
            return "Yesterday";
        }
        return new SimpleDateFormat("EEE, d MMM yyyy", Locale.getDefault())
            .format(new Date(ts));
    }

    private View centerPill(String label) {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(0, dp(10), 0, dp(6));
        TextView pill = text(label, 11, true, Theme.MUTED);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(12), dp(4), dp(12), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(Theme.CARD);
        bg.setStroke(dp(1), Theme.BORDER);
        pill.setBackground(bg);
        wrap.addView(pill);
        return wrap;
    }

    private View emptyState() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(16), dp(36), dp(16), dp(16));

        ImageView logo = new ImageView(act);
        logo.setImageResource(R.drawable.znode_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("znode logo");
        GradientDrawable logoBg = new GradientDrawable();
        logoBg.setCornerRadius(dp(20));
        logoBg.setColor(Theme.CARD_TOP);
        logoBg.setStroke(dp(1), Theme.BORDER);
        logo.setBackground(logoBg);
        logo.setPadding(dp(5), dp(5), dp(5), dp(5));
        logo.setLayoutParams(new LinearLayout.LayoutParams(dp(72), dp(72)));
        col.addView(logo);

        TextView title = text(displayTeamName(), 18, true, Theme.TEXT);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(14), 0, 0);
        col.addView(title);

        List<Integer> members = namedMembers();
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < members.size(); i++) {
            if (i > 0) names.append("  •  ");
            names.append(store.name(members.get(i)));
        }
        TextView sub = text(members.isEmpty()
                ? "Add agents from the header, then say hello."
                : names + "\nThey know each other here — first message "
                    + "introduces the team.",
            13, false, Theme.MUTED);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(4), 0, dp(6));
        col.addView(sub);

        FrameLayout stack = stackedAvatars(46, 16);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(48));
        stlp.gravity = Gravity.CENTER_HORIZONTAL;
        stlp.setMargins(0, dp(6), 0, dp(14));
        stack.setLayoutParams(stlp);
        col.addView(stack);

        if (!members.isEmpty()) {
            String[] starters = {
                "Introduce yourselves in one line",
                "Plan something together",
                "Review my idea: ",
                "Divide a task between you",
            };
            for (String starter : starters) {
                final String prompt = starter;
                TextView chip = text(prompt.trim(), 14, true,
                    Theme.ACCENT_LIGHT);
                chip.setGravity(Gravity.CENTER);
                chip.setMinHeight(dp(48));
                chip.setPadding(dp(16), dp(10), dp(16), dp(10));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(20));
                bg.setColor(Theme.CARD);
                bg.setStroke(dp(1), Theme.ACCENT);
                chip.setBackground(MainActivity.ripple(bg));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                lp.setMargins(0, dp(4), 0, dp(4));
                chip.setLayoutParams(lp);
                chip.setOnClickListener(v -> {
                    composer.setText(prompt);
                    composer.setSelection(prompt.length());
                    if (prompt.endsWith(": ")) {
                        composer.requestFocus();
                        refreshSendState();
                    } else {
                        startChatJob();
                    }
                });
                col.addView(chip);
            }
        }
        return col;
    }

    private int bubbleMaxWidth() {
        int container = timelineBox == null ? 0 : timelineBox.getWidth();
        if (container <= 0)
            container = act.getResources().getDisplayMetrics()
                .widthPixels - dp(64);
        return V47.bubbleMaxWidth(container - dp(24), dp(560));
    }

    private View messageRow(int index, JSONObject e, boolean grouped,
                            boolean showFooter) {
        int from = e.optInt("from", -1);
        String body = e.optString("text", "");
        long ts = e.optLong("ts", 0);
        String reaction = e.optString("reaction", "");
        if (from == -1) {
            View pill = centerPill(body);
            // v42 approval tap-through: a blocked/failed member card
            // opens that agent (approve there; Back returns here).
            // Long-press still gives retry-one / retry-team.
            int blockedSlot = failedSlotFromBody(body);
            boolean blocked = blockedSlot >= 1
                && (body.contains("did not reply")
                    || body.contains("needs approval")
                    || body.contains("waiting approval"));
            if (blocked) {
                pill.setOnClickListener(v -> {
                    try { DataDb.get(act).logActivity(
                        "approval_open", store.name(blockedSlot)); }
                    catch (Throwable ignored) { }
                    // v47: approval tap opens the linked team
                    // session in AgentActivity when migrated.
                    JSONObject link = TeamLinkStore.get(act, teamId,
                        blockedSlot, team.teamName(teamId));
                    String url = link == null ? ""
                        : link.optString("url", "");
                    if (!url.isEmpty())
                        host.openLinkedSession(blockedSlot, url);
                    else host.openSlotNormal(blockedSlot);
                });
            }
            pill.setOnLongClickListener(v -> {
                messageMenu(index, e);
                return true;
            });
            return pill;
        }
        boolean mine = from == 0;
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(mine ? Gravity.END : Gravity.START);
        row.setPadding(0, grouped ? dp(1) : dp(8), 0, dp(1));

        if (!mine) {
            if (grouped) {
                View spacer = new View(act);
                LinearLayout.LayoutParams slp =
                    new LinearLayout.LayoutParams(dp(32), dp(1));
                slp.setMargins(0, 0, dp(7), 0);
                spacer.setLayoutParams(slp);
                row.addView(spacer);
            } else {
                AvatarView avatar = new AvatarView(act);
                avatar.setAgent(store.avatarBitmap(from), store.name(from), from,
                    store.color(from), isRecent(from));
                LinearLayout.LayoutParams alp =
                    new LinearLayout.LayoutParams(dp(32), dp(32));
                alp.setMargins(0, dp(2), dp(7), 0);
                avatar.setLayoutParams(alp);
                avatar.setOnClickListener(v -> host.openSlotNormal(from));
                row.addView(avatar);
            }
        }

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(mine ? Gravity.END : Gravity.START);

        if (!mine && !grouped) {
            String role = store.role(from).trim();
            TextView who = text(store.name(from)
                + (role.isEmpty() ? "" : "  •  " + role),
                12, true, Theme.ACCENT_LIGHT);
            who.setPadding(dp(4), 0, 0, dp(2));
            col.addView(who);
        }

        TextView bubble = text(body, 14, false, mine ? Theme.ON_ACCENT : Theme.TEXT);
        if (!searchQuery.isEmpty()) {
            try {
                android.text.SpannableString sp =
                    new android.text.SpannableString(body);
                String low = body.toLowerCase(Locale.ROOT);
                String needle = searchQuery.toLowerCase(Locale.ROOT);
                int at = 0;
                while ((at = low.indexOf(needle, at)) >= 0) {
                    sp.setSpan(new android.text.style.BackgroundColorSpan(
                        SakugaUi.on() ? Theme.SAKUGA_RAIL
                            : Theme.ACCENT_SOFT),
                        at, at + needle.length(),
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    at += needle.length();
                }
                bubble.setText(sp);
            } catch (Throwable ignored) { }
        }
        bubble.setMaxWidth(bubbleMaxWidth());
        if (SakugaUi.on()) {
            // Manga panel bubbles: mine ocean/white text,
            // agents white/ink with halftone corner.
            bubble.setPadding(dp(13), dp(9), dp(18), dp(14));
            bubble.setBackground(new SakugaUi.PanelDrawable(act,
                mine ? Theme.SAKUGA_OCEAN_TEXT_BG
                    : Theme.SAKUGA_CARD, 8f, !mine));
        } else {
            bubble.setPadding(dp(13), dp(9), dp(13), dp(9));
            GradientDrawable bg = new GradientDrawable();
            // Chat-bubble corners: small corner on sender side.
            float r = dp(17);
            float s = dp(5);
            bg.setCornerRadii(mine
                ? new float[]{r, r, s, s, r, r, r, r}
                : new float[]{s, s, r, r, r, r, r, r});
            bg.setColor(mine ? Theme.ACCENT : Theme.CARD_TOP);
            if (!mine) bg.setStroke(dp(1), Theme.BORDER);
            bubble.setBackground(MainActivity.ripple(bg));
        }
        bubble.setOnLongClickListener(v -> {
            messageMenu(index, e);
            return true;
        });
        col.addView(bubble);

        StringBuilder foot = new StringBuilder();
        if (ts > 0) {
            foot.append(new SimpleDateFormat("h:mm a", Locale.getDefault())
                .format(new Date(ts)));
        }
        if (mine) {
            String ticks = tickLabel(ts);
            if (!ticks.isEmpty()) foot.append("  ").append(ticks);
        }
        if (!reaction.isEmpty()) foot.append("  ").append(reaction);
        if (foot.length() > 0 && (showFooter || !reaction.isEmpty())) {
            TextView footView = text(foot.toString(), 10, false, Theme.MUTED);
            footView.setPadding(dp(4), dp(2), dp(4), 0);
            col.addView(footView);
            lastFooterView = footView;
        } else {
            lastFooterView = null;
        }
        row.addView(col);
        return row;
    }

    /** Delivery ticks for my message while a job is running / after replies. */
    private String tickLabel(long ts) {
        JSONObject job = jobForThisTeam();
        if (job != null && ts >= job.optLong("userMsgTs", 0L) - 2000) {
            JSONArray queue = job.optJSONArray("queue");
            int total = queue == null ? 0 : queue.length();
            int done = job.optInt("index", 0);
            // v31: index counts finished turns, including failed/
            // skipped ones \u2014 it is not a reply count, and the
            // first turn may still be setting up, not sent yet.
            if (done <= 0) return "\u2713 sending\u2026";
            return "\u2713\u2713 " + done + "/" + total
                + " turns finished";
        }
        return lastReplyTs > ts ? "✓✓" : "✓";
    }

    private View typingBubble() {
        JSONObject job = jobForThisTeam();
        int waiting = job == null ? 0 : job.optInt("waitingSlot", 0);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.START);
        row.setPadding(0, dp(8), 0, dp(2));
        if (waiting >= 1) {
            AvatarView avatar = new AvatarView(act);
            avatar.setAgent(store.avatarBitmap(waiting), store.name(waiting),
                waiting, store.color(waiting), true);
            LinearLayout.LayoutParams alp =
                new LinearLayout.LayoutParams(dp(32), dp(32));
            alp.setMargins(0, dp(2), dp(7), 0);
            avatar.setLayoutParams(alp);
            row.addView(avatar);
        }
        TextView dots = text("● ● ●", 13, true, Theme.MUTED);
        dots.setTag("typingDots");
        if (SakugaUi.on()) {
            dots.setPadding(dp(14), dp(10), dp(19), dp(15));
            dots.setBackground(SakugaUi.panelCard(act));
        } else {
            dots.setPadding(dp(14), dp(10), dp(14), dp(10));
            GradientDrawable bg = new GradientDrawable();
            float r = dp(17);
            float s = dp(5);
            bg.setCornerRadii(new float[]{s, s, r, r, r, r, r, r});
            bg.setColor(Theme.CARD_TOP);
            bg.setStroke(dp(1), Theme.BORDER);
            dots.setBackground(bg);
        }
        row.addView(dots);
        return row;
    }

    private void messageMenu(int index, JSONObject e) {
        int from = e.optInt("from", -1);
        String body = e.optString("text", "");
        boolean failed = from == -1 && body.contains("did not reply");
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_copy, "Copy", null, () -> {
            ClipboardManager cm = (ClipboardManager)
                act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("znode", body));
                TopToast.show(act, "Copied", false);
            }
        }));
        if (from >= 1) {
            boolean reacted = !e.optString("reaction", "").isEmpty();
            items.add(new Ui.MenuItem(R.drawable.ic_message_circle,
                reacted ? "Remove reaction" : "\uD83D\uDC4D React", null, () -> {
                    team.setTimelineField(teamId, index, "reaction",
                        reacted ? "" : "\uD83D\uDC4D");
                    refreshTimeline();
                }));
        }
        if (failed) {
            int failedSlot = failedSlotFromBody(body);
            if (failedSlot >= 1) {
                items.add(new Ui.MenuItem(R.drawable.ic_message_circle,
                    "Open " + store.name(failedSlot)
                        + " (approve / check)", null,
                    () -> host.openSlotNormal(failedSlot)));
                items.add(new Ui.MenuItem(R.drawable.ic_rotate_cw,
                    "Retry " + store.name(failedSlot) + " only", null,
                    () -> retryMember(failedSlot)));
            }
            items.add(new Ui.MenuItem(R.drawable.ic_rotate_cw,
                "Retry last message (whole team)", null,
                () -> retryLast()));
        }
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Delete message",
            null, true, null, () -> {
                team.deleteTimelineAt(teamId, index);
                refreshTimeline();
                host.onTeamDataChanged();
            }));
        Ui.menuSheet(act, "Message", null, items);
    }

    private int failedSlotFromBody(String body) {
        // Failure system text starts "⚠️ <name> did not reply…"
        for (int slot : namedMembers()) {
            if (body.contains(store.name(slot) + " did not reply"))
                return slot;
        }
        return 0;
    }
    private void retryMember(int slot) {
        if (team.pendingJob() != null) {
            TopToast.show(act, "A team job is already running.", false);
            return;
        }
        if (!isMember(slot)) {
            TopToast.show(act, store.name(slot)
                + " is no longer a member with an agent set up.", true);
            return;
        }
        JSONArray timeline = team.timeline(teamId);
        String lastUser = "";
        for (int i = timeline.length() - 1; i >= 0; i--) {
            JSONObject e = timeline.optJSONObject(i);
            if (e != null && e.optInt("from", -1) == 0) {
                lastUser = e.optString("text", "");
                break;
            }
        }
        if (lastUser.isEmpty()) {
            TopToast.show(act, "No message to retry", false);
            return;
        }
        team.addTimeline(teamId, -1, "↻ Retrying " + store.name(slot)
            + " only…");
        List<Integer> queue = new ArrayList<>();
        queue.add(slot);
        startJob("mention", queue, lastUser, -1L);
    }

    private void retryLast() {
        if (team.pendingJob() != null) {
            TopToast.show(act, "A team job is already running.", false);
            return;
        }
        JSONArray timeline = team.timeline(teamId);
        String lastUser = "";
        for (int i = timeline.length() - 1; i >= 0; i--) {
            JSONObject e = timeline.optJSONObject(i);
            if (e != null && e.optInt("from", -1) == 0) {
                lastUser = e.optString("text", "");
                break;
            }
        }
        if (lastUser.isEmpty()) {
            TopToast.show(act, "No message to retry", false);
            return;
        }
        List<Integer> queue = new ArrayList<>();
        if ("mention".equals(mode) && isMember(mentionTarget)) {
            queue.add(mentionTarget);
        } else {
            for (int s : namedMembers()) if (selected[s]) queue.add(s);
            if (queue.isEmpty()) queue.addAll(namedMembers());
        }
        if (queue.isEmpty()) {
            TopToast.show(act, "No members in this team yet", false);
            return;
        }
        startJob(mode, queue, lastUser, -1L);
    }

    // ---------- Tasks (sheet) ----------

    private void showTasksSheet() {
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(12), dp(16), dp(16));
        col.addView(text("Dedicate a task to one agent. “Send to owner” "
            + "delivers it into their linked team session and attaches their reply "
            + "here.", 13, false, Theme.MUTED));
        Button add = bigButton("New task", Theme.ACCENT_SOFT);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, dp(10), 0, dp(6));
        add.setLayoutParams(alp);
        add.setOnClickListener(v -> newTaskDialog());
        col.addView(add);
        tasksSheetBox = new LinearLayout(act);
        tasksSheetBox.setOrientation(LinearLayout.VERTICAL);
        col.addView(tasksSheetBox);
        ScrollView scroll = new ScrollView(act);
        scroll.addView(col);
        refreshTasks();
        Ui.builder(act)
            .setTitle("Tasks — " + team.teamName(teamId))
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show();
    }

    private void refreshTasks() {
        refreshTasksBar();
        if (tasksSheetBox == null) return;
        tasksSheetBox.removeAllViews();
        JSONArray tasks = team.tasks(teamId);
        if (tasks.length() == 0) {
            tasksSheetBox.addView(text(
                "●  No tasks yet. Create one and dedicate it to an agent.",
                13, false, Theme.MUTED));
            return;
        }
        for (int i = tasks.length() - 1; i >= 0; i--) {
            JSONObject t = tasks.optJSONObject(i);
            if (t != null) tasksSheetBox.addView(taskCard(t));
        }
    }

    private View taskCard(JSONObject t) {
        long id = t.optLong("id");
        int owner = t.optInt("owner", 0);
        String status = TeamPower.normalizeTaskStatus(t.optString("status", "queued"));

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(Theme.CARD);
        bg.setStroke(dp(1), Theme.BORDER);
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        card.setLayoutParams(lp);

        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        AvatarView avatar = new AvatarView(act);
        avatar.setAgent(store.avatarBitmap(owner), store.name(owner), owner,
            store.color(owner), isRecent(owner));
        avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        head.addView(avatar);
        LinearLayout titles = new LinearLayout(act);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, dp(8), 0);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        titles.addView(text(t.optString("title", "Task"), 15, true, Theme.TEXT));
        // v30: owner removed/reset since the task was created.
        titles.addView(text("Owner: " + store.name(owner)
            + (isMember(owner) ? ""
                : " (no longer in this team — reassign via More)"),
            12, false, Theme.MUTED));
        int verifyBy = t.optInt("verifyBy", 0);
        if (verifyBy >= 1) titles.addView(text("Verify by: "
            + store.name(verifyBy), 12, false, Theme.ACCENT_LIGHT));
        head.addView(titles);
        TextView pillView = text(statusLabel(status), 11, true,
            "done".equals(status) ? Theme.ON_ACCENT
            : "blocked".equals(status) ? Theme.DANGER
            : "queued".equals(status) ? Theme.MUTED : Theme.TEXT);
        pillView.setGravity(Gravity.CENTER);
        pillView.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pbg = new GradientDrawable();
        pbg.setCornerRadius(dp(12));
        pbg.setColor("done".equals(status) ? Theme.ACCENT
            : "blocked".equals(status) ? Theme.DANGER_BG
            : Theme.CARD_TOP);
        if (!"done".equals(status)) pbg.setStroke(dp(1),
            "working".equals(status) ? Theme.ACCENT : Theme.BORDER);
        pillView.setBackground(pbg);
        head.addView(pillView);
        card.addView(head);

        String details = t.optString("details", "");
        if (!details.isEmpty()) {
            TextView d = text(details, 13, false, Theme.MUTED);
            d.setPadding(0, dp(8), 0, 0);
            card.addView(d);
        }
        String reply = t.optString("reply", "");
        if (!reply.isEmpty()) {
            TextView r = text("Reply from " + store.name(owner) + ":\n" + reply,
                13, false, Theme.TEXT);
            r.setPadding(0, dp(8), 0, 0);
            card.addView(r);
        }

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(10), 0, 0);
        Button send = smallButton("Send to owner");
        send.setOnClickListener(v -> sendTaskToOwner(id));
        actions.addView(send);
        Button cycle = smallButton(status.equals("done") ? "Reopen"
            : status.equals("working") ? "Mark done"
            : status.equals("blocked") ? "Resume"
            : status.equals("verify") ? "Verified ✓" : "Start working");
        cycle.setOnClickListener(v -> {
            team.updateTask(teamId, id, "status",
                TeamPower.nextTaskStatus(status));
            refreshTasks();
        });
        actions.addView(cycle);
        Button more = smallButton("More");
        more.setOnClickListener(v -> taskMenu(id, owner));
        actions.addView(more);
        card.addView(actions);
        return card;
    }

    private String statusLabel(String status) {
        return TeamPower.taskStatusLabel(status);
    }

    private void taskMenu(long id, int owner) {
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        items.add(new Ui.MenuItem(R.drawable.ic_users, "Transfer owner",
            "Give this task to another member (history kept)",
            () -> pickOwner(slot -> {
                JSONObject t = team.taskById(teamId, id);
                team.updateTask(teamId, id, "owner", slot);
                team.addTimeline(teamId, -1, "Task transferred: "
                    + (t == null ? "" : t.optString("title"))
                    + " → " + store.name(slot));
                refreshTasks();
            })));
        items.add(new Ui.MenuItem(R.drawable.ic_check, "Verify by…",
            "Another member checks the result",
            () -> pickOwner(slot -> {
                team.updateTask(teamId, id, "verifyBy", slot);
                team.updateTask(teamId, id, "status", "verify");
                refreshTasks();
            })));
        items.add(new Ui.MenuItem(R.drawable.ic_clock, "Mark blocked",
            "Waiting on something; resume from the card", () -> {
                team.updateTask(teamId, id, "status", "blocked");
                refreshTasks();
            }));
        items.add(new Ui.MenuItem(R.drawable.ic_external_link,
            "Open owner's slot", store.name(owner),
            () -> host.openSlotNormal(owner)));
        items.add(new Ui.MenuItem(R.drawable.ic_trash, "Delete task",
            null, true, null, () -> Ui.builder(act)
                .setTitle("Delete this task?")
                .setPositiveButton("Delete", (dd, w) -> {
                    team.deleteTask(teamId, id);
                    refreshTasks();
                })
                .setNegativeButton("Cancel", null).show()));
        Ui.menuSheet(act, "Task options", null, items);
    }

    private interface OwnerPick { void picked(int slot); }

    private void pickOwner(OwnerPick callback) {
        List<Integer> slots = namedMembers();
        if (slots.isEmpty()) {
            TopToast.show(act, "No members in this team yet — tap the "
                + "header to add agents.", false);
            return;
        }
        java.util.List<Ui.MenuItem> items = new java.util.ArrayList<>();
        for (int s : slots) {
            final int slot = s;
            String role = store.role(s).trim();
            AvatarView av = new AvatarView(act);
            av.setAgent(store.avatarBitmap(s), store.name(s), s,
                store.color(s), false);
            av.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
            items.add(new Ui.MenuItem(0, memberLabel(s),
                role.isEmpty() ? "Team member" : role,
                false, av, () -> callback.picked(slot)));
        }
        Ui.menuSheet(act, "Dedicate to\u2026",
            "The owner agent gets this task in its team session.", items);
    }

    private void newTaskDialog() {
        // v30: check before typing — previously the dialog closed,
        // the typed task was lost, and only then "no members".
        if (namedMembers().isEmpty()) {
            TopToast.show(act, "No members in this team yet — tap the "
                + "header to add agents first.", true);
            return;
        }
        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(20), dp(8), dp(20), 0);
        EditText title = new EditText(act);
        title.setHint("Task title");
        title.setSingleLine(true);
        Ui.styleInput(title);
        col.addView(title);
        EditText details = new EditText(act);
        details.setHint("Details for the owner agent…");
        details.setMinLines(3);
        Ui.styleInput(details);
        col.addView(details);
        Ui.builder(act)
            .setTitle("New task")
            .setView(col)
            .setPositiveButton("Choose owner", (d, w) -> {
                String t = title.getText().toString().trim();
                if (t.isEmpty()) {
                    TopToast.show(act, "Give the task a title first", false);
                    return;
                }
                pickOwner(owner -> {
                    team.addTask(teamId, t, details.getText().toString().trim(),
                        owner);
                    refreshTasks();
                    TopToast.show(act, "Task dedicated to " + store.name(owner), false);
                });
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ---------- Job orchestration (unchanged engine) ----------

    private void startChatJob() {
        if (team.pendingJob() != null) {
            TopToast.show(act, "A team job is already running — cancel "
                + "it first.", false);
            return;
        }
        String userText = composer.getText().toString().trim();
        if (userText.isEmpty()) return;
        // Typed @name wins: mention that member only.
        String jobMode = mode;
        List<Integer> queue = new ArrayList<>();
        Integer mentioned = mentionedSlot(userText);
        if (mentioned != null) {
            jobMode = "mention";
            mentionTarget = mentioned;
            queue.add(mentioned);
        } else if ("mention".equals(mode)) {
            if (isMember(mentionTarget)) queue.add(mentionTarget);
        } else if ("broadcast".equals(mode)) {
            java.util.Set<Integer> picked = new java.util.HashSet<>();
            for (int s : namedMembers()) if (selected[s]) picked.add(s);
            queue.addAll(TeamPower.broadcastQueue(namedMembers(), picked));
            if (queue.isEmpty()) {
                TopToast.show(act, "Pick at least one agent for "
                    + "Broadcast (chips above).", true);
                return;
            }
        } else {
            // Ask/Relay: all members (selection kept for retry paths).
            for (int s : namedMembers()) queue.add(s);
        }
        if (queue.isEmpty()) {
            TopToast.show(act, namedMembers().isEmpty()
                    ? "No members in this team yet — tap the header to add agents."
                    : "Pick a member to mention first.", true);
            return;
        }
        // v55 sweep: wrong-account preflight BEFORE clearing
        // the draft / adding the user timeline row. Previously
        // startJob rejected after both, losing the draft and
        // showing a "sent" message that never sent.
        if (wrongAccountSlot(queue) > 0) {
            showWrongAccount(queue);
            return;
        }
        composer.setText("");
        clearDraft();
        refreshSendState();
        team.addTimeline(teamId, 0, userText);
        startJob(jobMode, queue, userText, -1L);
    }

    private Integer mentionedSlot(String textNow) {
        // v27 audit: match longest known member name after @ with a
        // word boundary before it (mail@name must not hijack Ask;
        // names with spaces/hyphens/Bangla must work).
        String lower = textNow.toLowerCase(java.util.Locale.ROOT);
        Integer best = null;
        int bestLen = -1;
        for (int s : namedMembers()) {
            String name = store.name(s);
            if (name == null || name.isEmpty()) continue;
            String needle = "@" + name.toLowerCase(java.util.Locale.ROOT);
            int at = lower.indexOf(needle);
            while (at >= 0) {
                boolean boundary = at == 0
                    || Character.isWhitespace(lower.charAt(at - 1));
                int end = at + needle.length();
                boolean endOk = end >= lower.length()
                    || !Character.isLetterOrDigit(lower.charAt(end));
                if (boundary && endOk && name.length() > bestLen) {
                    best = s;
                    bestLen = name.length();
                    break;
                }
                at = lower.indexOf(needle, at + 1);
            }
        }
        return best;
    }

    private void sendTaskToOwner(long taskId) {
        if (team.pendingJob() != null) {
            TopToast.show(act, "A team job is already running — cancel "
                + "it first.", false);
            return;
        }
        JSONObject t = team.taskById(teamId, taskId);
        if (t == null) return;
        int owner = t.optInt("owner", 0);
        if (!isMember(owner)) {
            TopToast.show(act, "Task owner is no longer a member "
                + "of this team with an agent set up.", true);
            return;
        }
        String ownerName = store.ownerName();
        String text = "📌 Task dedicated to you by "
            + (ownerName.isEmpty() ? "the team owner" : ownerName) + ": "
            + t.optString("title")
            + (t.optString("details").isEmpty() ? "" : "\n" + t.optString("details"))
            + "\nPlease do this task (or report your plan/progress) and reply "
            + "here with the result. Your reply will be attached to the task "
            + "in znode.";
        List<Integer> preQueue = new ArrayList<>();
        preQueue.add(owner);
        if (wrongAccountSlot(preQueue) > 0) {
            showWrongAccount(preQueue);
            return;
        }
        team.updateTask(teamId, taskId, "status", "working");
        team.addTimeline(teamId, -1, "Task sent to " + store.name(owner)
            + ": " + t.optString("title"));
        List<Integer> queue = new ArrayList<>();
        queue.add(owner);
        startJob("mention", queue, text, taskId);
    }

    /** First queue slot with a known wrong-account profile,
     *  or 0. Dev mode overrides (existing rule). */
    private int wrongAccountSlot(List<Integer> queue) {
        boolean devOverride = act.getSharedPreferences("znode_dev",
            android.content.Context.MODE_PRIVATE)
            .getBoolean("enabled", false);
        if (devOverride) return 0;
        for (int s2 : queue) {
            if (EngineProfiles.identityMismatch(act, s2,
                    store.name(s2)))
                return s2;
        }
        return 0;
    }

    private void showWrongAccount(List<Integer> queue) {
        int s2 = wrongAccountSlot(queue);
        if (s2 <= 0) return;
        String detected = EngineProfiles.detectedName(act, s2);
        V55.countSweepFix();
        Ui.builder(act)
            .setTitle("Wrong account signed in")
            .setMessage(store.name(s2) + "'s section is "
                + "signed in as " + detected + ", so replies "
                + "would be labelled " + store.name(s2)
                + " while " + detected + " answers. "
                + "Nothing was sent; your draft is kept.")
            .setPositiveButton("Fix in Team engine",
                (d, w) -> host.openTeamEngineSettings())
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void startJob(String jobMode, List<Integer> queue, String userText,
                          long taskId) {
        try { DataDb.get(act).logActivity("team_round", jobMode); }
        catch (Throwable ignored) { }
        // v35 identity guard preflight (defense in depth;
        // callers preflight before mutating draft/task).
        if (wrongAccountSlot(queue) > 0) {
            showWrongAccount(queue);
            return;
        }
        try {
            JSONObject job = new JSONObject();
            job.put("teamId", teamId);
            job.put("mode", jobMode);
            JSONArray q = new JSONArray();
            for (int s : queue) q.put(s);
            job.put("queue", q);
            job.put("index", 0);
            job.put("userText", userText);
            job.put("userMsgTs", System.currentTimeMillis());
            job.put("relayContext", "");
            job.put("taskId", taskId);
            job.put("waitingSlot", 0);
            job.put("jobId", java.util.UUID.randomUUID().toString());
            job.put("startedAt", System.currentTimeMillis());
            job.put("introSlot", 0);
            boolean useHeadless = EngineProfiles.canRunHeadless(act, queue);
            job.put("engine", useHeadless ? "headless" : "legacy");
            team.setPendingJob(job);
            if (!useHeadless && EngineProfiles.supported()
                    && EngineProfiles.enabled(act)) {
                // Plain status, once per round: why screens will jump.
                java.util.List<String> missing = new java.util.ArrayList<>();
                for (int s2 : queue)
                    if (!EngineProfiles.migrated(act, s2))
                        missing.add(store.name(s2));
                if (!missing.isEmpty()) {
                    team.addTimeline(teamId, -1, "ℹ️ Using old slot "
                        + "screens for this round — migrate "
                        + String.join(", ", missing)
                        + " in Settings → Team engine for replies "
                        + "without screen jumping.");
                }
            }
            refreshAll();
            if (useHeadless) { startHeadlessJob(job, queue); return; }
        } catch (Exception e) {
            Diagnostics.log("team startJob failed: " + e);
        }
        refreshAll();
        advanceJob();
    }

    /** Send to next member in queue, or finish. */
    private void advanceJob() {
        JSONObject job = team.pendingJob();
        if (job == null) { refreshStatus(); return; }
        JSONArray queue = job.optJSONArray("queue");
        int index = job.optInt("index", 0);
        String jobTeam = job.optString("teamId", teamId);
        if (queue == null || index >= queue.length()) {
            team.setPendingJob(null);
            finishRound(jobTeam, job);
            // No "round finished" system spam in a normal chat; the
            // replies + ticks already show completion.
            refreshAll();
            host.onTeamDataChanged();
            return;
        }
        int slot = queue.optInt(index, 1);
        // v27 audit: revalidate recipient each turn (member removed /
        // slot reset / different login since queueing must not receive).
        if (!team.membersOf(jobTeam).contains(slot)
                || !store.isNamedAgent(slot)) {
            team.addTimeline(jobTeam, -1, "⚠️ Skipped slot " + slot
                + ": no longer a member of this team with an agent set up.");
            jobNext(job, "");
            return;
        }
        // v21: deliver ONLY into the dedicated linked session.
        // v25: no link yet = lazy auto-setup in the slot (probe
        // create flow proven v24), never the open 1-1 chat.
        // v37: main/non-thread stored link is invalid — clear
        // it so this round repairs via auto-setup fresh side
        // chat (charter included, real thread id saved after).
        TeamLinkStore.clearInvalid(act, jobTeam, slot);
        JSONObject link = TeamLinkStore.get(act, jobTeam, slot,
            team.teamName(jobTeam));
        boolean autoSetup = link == null;
        if (autoSetup) {
            Diagnostics.log("team job slot" + slot
                + " auto-setup session team=" + team.teamName(jobTeam));
            team.addTimeline(jobTeam, -1, "⚙️ Setting up "
                + store.name(slot) + "'s \"" + team.teamName(jobTeam)
                + "\" session…");
        }
        boolean introIncluded = link == null
            || !link.optBoolean("charterSent", false)
            || !store.teamIntroSent(jobTeam, slot);
        String message = buildMessage(job, slot);
        try {
            job.put("introSlot", introIncluded ? slot : 0);
            team.setPendingJob(job);
        } catch (Exception ignored) { }
        team.resultFile(slot).delete();
        team.cancelFile(slot).delete();
        team.progressFile(slot).delete();
        try { job.put("phase", autoSetup ? "setting-up" : "opening");
            team.setPendingJob(job); } catch (Exception ignored) { }
        try {
            JSONObject meta = new JSONObject();
            meta.put("teamId", jobTeam);
            meta.put("teamName", team.teamName(jobTeam));
            meta.put("url", link == null ? "" : link.optString("url"));
            meta.put("autoSetup", autoSetup);
            meta.put("jobId", job.optString("jobId", ""));
            meta.put("turnIndex", index);
            TeamStore.writeFile(new java.io.File(teamDirForMeta(),
                "reqmeta" + slot + ".json"), meta.toString());
        } catch (Exception ignored) { }
        boolean ok = TeamStore.writeFile(team.requestFile(slot), message);
        if (!ok) {
            team.addTimeline(jobTeam, -1, "⚠️ Could not prepare message for "
                + store.name(slot) + ".");
            jobNext(job, "");
            return;
        }
        try {
            job.put("waitingSlot", slot);
            job.put("startedAt", System.currentTimeMillis());
            team.setPendingJob(job);
        } catch (Exception ignored) { }
        refreshAll();
        host.launchSlotForTeam(slot);
    }

    private java.io.File teamDirForMeta() {
        java.io.File d = new java.io.File(act.getFilesDir(), "team");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    // ---------- v34 headless round ----------
    private void startHeadlessJob(JSONObject job, List<Integer> queue) {
        String jobTeam = job.optString("teamId", teamId);
        boolean relay = "relay".equals(job.optString("mode"));
        headlessPhases.clear(); headlessIntro.clear();
        headlessReplies.clear(); headlessFailures = 0;
        headlessDone = 0; headlessTotal = queue.size();
        if (headless == null) headless = new HeadlessTeamEngine(act);
        final List<Integer> order = new ArrayList<>(queue);
        final int[] relayAt = {0};
        HeadlessTeamEngine.Callback cb = new HeadlessTeamEngine.Callback() {
            @Override public void onPhase(int slot, String phase) {
                headlessPhases.put(slot, phase);
                TeamStore.writeFile(team.progressFile(slot), phase);
                refreshStatus(); refreshSubtitle();
            }
            @Override public void onResult(int slot, String status,
                    String reply, String reason, String url) {
                headlessPhases.remove(slot);
                try { team.progressFile(slot).delete(); }
                catch (Throwable ignored) { }
                headlessDone++;
                JSONObject cur = team.pendingJob();
                if (cur == null || !job.optString("jobId")
                        .equals(cur.optString("jobId"))) return; // cancelled
                long taskId = cur.optLong("taskId", -1L);
                if ("done".equals(status) && reply != null
                        && !reply.trim().isEmpty()) {
                    // Save/mature dedicated session link.
                    if (url != null && TeamLinkStore.isSessionUrl(url)) {
                        JSONObject link = TeamLinkStore.get(act, jobTeam,
                            slot, team.teamName(jobTeam));
                        if (link == null) {
                            try {
                                JSONObject l = new JSONObject();
                                l.put("teamId", jobTeam); l.put("slot", slot);
                                l.put("url", url);
                                l.put("name", team.teamName(jobTeam));
                                l.put("source", "headless");
                                l.put("ts", System.currentTimeMillis());
                                // Charter only counts if this
                                // round actually carried it (an
                                // in-engine link repair may not).
                                l.put("charterSent",
                                    headlessIntro.contains(slot));
                                TeamLinkStore.put(act, l);
                            } catch (Throwable ignored) { }
                        } else if (TeamLinkStore.mature(act, jobTeam, slot,
                                team.teamName(jobTeam), url)) {
                            Diagnostics.log("team-link matured slot" + slot
                                + " headless");
                        }
                    }
                    if (headlessIntro.contains(slot)) {
                        store.markTeamIntroSent(jobTeam, slot);
                        TeamLinkStore.setCharterSent(act, jobTeam, slot,
                            team.teamName(jobTeam));
                    }
                    headlessReplies.put(slot, reply.trim());
                    team.addTimeline(jobTeam, slot, reply.trim());
                    if (taskId > 0) team.updateTask(jobTeam, taskId,
                        "reply", reply.trim());
                    if (relay) {
                        try {
                            String ctx = cur.optString("relayContext", "");
                            ctx += store.name(slot) + ": " + reply.trim()
                                + "\n\n";
                            if (ctx.length() > 6000)
                                ctx = ctx.substring(ctx.length() - 6000);
                            cur.put("relayContext", ctx);
                            team.setPendingJob(cur);
                        } catch (Throwable ignored) { }
                    }
                } else {
                    headlessFailures++;
                    Diagnostics.log("team headless slot" + slot
                        + " failed: " + reason);
                    Phase6.notifyTeam(act, jobTeam,
                        team.teamName(jobTeam),
                        store.name(slot) + " needs you — open znode.",
                        true);
                    team.addTimeline(jobTeam, -1, "⚠️ " + store.name(slot)
                        + " did not reply"
                        + (reason == null || reason.isEmpty() ? "."
                            : ": " + reason)
                        + " Long-press this message to retry just "
                        + store.name(slot) + ".");
                }
                refreshAll(); host.onTeamDataChanged();
                if (relay && relayAt[0] < order.size()) {
                    int next = order.get(relayAt[0]++);
                    headless.enqueue(headlessTask(cur, next));
                } else if (headlessDone >= headlessTotal) {
                    team.setPendingJob(null);
                    headlessPhases.clear();
                    finishRound(jobTeam, job);
                    refreshAll(); host.onTeamDataChanged();
                }
            }
        };
        if (relay) {
            // Sequential: each message built after previous reply.
            headless.start(job.optString("jobId"),
                new ArrayList<>(), true, cb);
            int first = order.get(relayAt[0]++);
            headless.enqueue(headlessTask(job, first));
        } else {
            List<HeadlessTeamEngine.Task> tasks = new ArrayList<>();
            for (int slot : order) tasks.add(headlessTask(job, slot));
            headless.start(job.optString("jobId"), tasks, false, cb);
        }
        refreshAll();
    }

    private HeadlessTeamEngine.Task headlessTask(JSONObject job, int slot) {
        String jobTeam = job.optString("teamId", teamId);
        TeamLinkStore.clearInvalid(act, jobTeam, slot);
        JSONObject link = TeamLinkStore.get(act, jobTeam, slot,
            team.teamName(jobTeam));
        boolean intro = link == null
            || !link.optBoolean("charterSent", false)
            || !store.teamIntroSent(jobTeam, slot);
        if (intro) headlessIntro.add(slot);
        if (link == null) {
            team.addTimeline(jobTeam, -1, "⚙️ Setting up "
                + store.name(slot) + "'s \"" + team.teamName(jobTeam)
                + "\" session…");
        }
        // v37: expected agent name for the engine identity canary.
        // v40: repair message carries the charter, for when the
        // saved link resolves to main and the engine creates a
        // fresh side chat instead.
        return new HeadlessTeamEngine.Task(slot, buildMessage(job, slot),
            link == null ? "" : link.optString("url", ""),
            store.name(slot), jobTeam, team.teamName(jobTeam),
            buildMessage(job, slot, true));
    }

    private String buildMessage(JSONObject job, int slot) {
        return buildMessage(job, slot, false);
    }

    private String buildMessage(JSONObject job, int slot,
                                boolean forceCharter) {
        String jobTeam = job.optString("teamId", teamId);
        StringBuilder sb = new StringBuilder();
        JSONObject link = TeamLinkStore.get(act, jobTeam, slot,
            team.teamName(jobTeam));
        boolean charterNeeded = forceCharter || (link == null
            ? !store.teamIntroSent(jobTeam, slot)
            : !link.optBoolean("charterSent", false)
                || !store.teamIntroSent(jobTeam, slot));
        if (charterNeeded) {
            sb.append("[Team \"").append(team.teamName(jobTeam))
                .append("\" via znode] You are ")
                .append(store.name(slot));
            String role = store.role(slot).trim();
            if (!role.isEmpty()) sb.append(" (").append(role).append(")");
            // v30: 1-member team read "Your teammates: . The team
            // owner..." — say so plainly instead.
            StringBuilder mates = new StringBuilder();
            for (int s : team.membersOf(jobTeam)) {
                if (s == slot || !store.isNamedAgent(s)) continue;
                if (mates.length() > 0) mates.append(", ");
                mates.append(store.name(s));
                String r = store.role(s).trim();
                if (!r.isEmpty()) mates.append(" (").append(r).append(")");
            }
            if (mates.length() == 0) {
                sb.append(". You are currently the only member");
            } else {
                sb.append(". Your teammates: ").append(mates);
            }
            java.util.Map<Integer,String> names =
                new java.util.LinkedHashMap<>();
            java.util.Map<Integer,String> roles =
                new java.util.LinkedHashMap<>();
            for (int s : team.membersOf(jobTeam)) {
                if (!store.isNamedAgent(s)) continue;
                names.put(s, store.name(s));
                String r = team.teamRole(jobTeam, s).trim();
                roles.put(s, r.isEmpty() ? store.role(s).trim() : r);
            }
            sb.append(". ").append(TeamPower.charterRoles(names, roles,
                team.managerSlot(jobTeam)));
            String owner = store.ownerName();
            sb.append(owner.isEmpty()
                ? ". The team owner talks to this team in its own room; "
                : ". " + owner + " talks to this team in its own room; ");
            sb.append("messages from teammates are relayed by the app. Reply as "
                + "yourself, keep it focused and useful.\n\n");
            // Intro marked sent only after a successful reply
            // (see onResumeCheck).
        }
        String relay = job.optString("relayContext", "");
        if ("relay".equals(job.optString("mode")) && !relay.isEmpty()) {
            sb.append("Teammates already replied:\n").append(relay).append("\n");
        }
        sb.append(store.ownerLabel()).append(" says: ")
            .append(job.optString("userText"));
        if ("relay".equals(job.optString("mode"))) {
            sb.append("\nBuild on your teammates' replies; don't repeat them.");
        }
        return sb.toString();
    }


    /** v43: broadcast per-agent result line + optional manager
     *  summary/compare after Ask/Broadcast (never loops). */
    private void finishRound(String jobTeam, JSONObject job) {
        try {
            JSONArray q0 = job.optJSONArray("queue");
            if (q0 != null) {
                List<Integer> slots = new ArrayList<>();
                for (int i = 0; i < q0.length(); i++)
                    slots.add(q0.optInt(i));
                SilentUsage.afterTeamRound(act, slots);
            }
        } catch (Throwable ignored) { }
        try {
            // v44: grouped notification (quiet-hours aware).
            if (!job.optBoolean("summaryJob", false)) {
                Phase6.notifyTeam(act, jobTeam, team.teamName(jobTeam),
                    "Team round finished — open znode to read replies.",
                    false);
            }
            String modeNow = job.optString("mode", "");
            if ("broadcast".equals(modeNow)) {
                JSONArray q = job.optJSONArray("queue");
                int total = q == null ? 0 : q.length();
                int got = headlessReplies.size();
                JSONObject reps = job.optJSONObject("replies");
                if (reps != null) got = Math.max(got, reps.length());
                team.addTimeline(jobTeam, -1, "Broadcast finished: "
                    + got + "/" + total + " replied.");
            }
            if (job.optBoolean("summaryJob", false)) return;
            if (!("ask".equals(modeNow) || "broadcast".equals(modeNow)))
                return;
            if (!team.summaryAfterAsk(jobTeam)) return;
            int manager = team.managerSlot(jobTeam);
            if (manager < 1 || !team.membersOf(jobTeam).contains(manager)
                    || !store.isNamedAgent(manager)) return;
            java.util.Map<String,String> byName =
                new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<Integer,String> e
                    : headlessReplies.entrySet()) {
                byName.put(store.name(e.getKey()), e.getValue());
            }
            JSONObject reps = job.optJSONObject("replies");
            if (reps != null) {
                java.util.Iterator<String> it = reps.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    try {
                        byName.put(store.name(Integer.parseInt(k)),
                            reps.optString(k));
                    } catch (Throwable ignored) { }
                }
            }
            if (byName.size() < 2) return;
            String prompt = TeamPower.summaryPrompt(
                team.teamName(jobTeam), job.optString("userText"), byName);
            team.addTimeline(jobTeam, -1, "Manager summary requested from "
                + store.name(manager) + "…");
            List<Integer> queue = new ArrayList<>();
            queue.add(manager);
            // startJob is for current team; summary only in-room.
            if (jobTeam.equals(teamId)) {
                startSummaryJob(queue, prompt);
            }
        } catch (Throwable t) {
            Diagnostics.log("finishRound failed: " + t);
        }
    }

    private void startSummaryJob(List<Integer> queue, String prompt) {
        // Reuse startJob but flag the job so it cannot summarise itself.
        startJob("mention", queue, prompt, -1L);
        JSONObject job = team.pendingJob();
        if (job != null) {
            try { job.put("summaryJob", true); team.setPendingJob(job); }
            catch (Throwable ignored) { }
        }
    }

    private void jobNext(JSONObject job, String replyForRelay) {
        try {
            int index = job.optInt("index", 0);
            JSONArray queue = job.optJSONArray("queue");
            int slot = queue == null ? 0 : queue.optInt(index, 0);
            if ("relay".equals(job.optString("mode")) && replyForRelay != null
                    && !replyForRelay.isEmpty() && slot >= 1) {
                String relay = job.optString("relayContext", "");
                relay += store.name(slot) + ": " + replyForRelay + "\n\n";
                if (relay.length() > 6000) {
                    relay = relay.substring(relay.length() - 6000);
                }
                job.put("relayContext", relay);
            }
            job.put("index", index + 1);
            job.put("waitingSlot", 0);
            team.setPendingJob(job);
        } catch (Exception ignored) { }
        advanceJob();
    }

    /** Called when main activity resumes (returning from a slot). */
    public void onResumeCheck() {
        JSONObject job = team.pendingJob();
        if (job == null) {
            // v27: drop stale results from cancelled rounds.
            for (int s2 = 1; s2 <= SlotStore.SLOT_COUNT; s2++) {
                try { team.resultFile(s2).delete(); }
                catch (Throwable ignored) { }
            }
            refreshAll();
            return;
        }
        String jobTeam = job.optString("teamId", teamId);
        // v45: live vs orphaned-after-process-death decision in
        // Phase7 (fixture-tested); orphan is never resent.
        if ("live".equals(Phase7.processDeathAction(
                job.optString("engine"),
                headless != null && headless.isRunning(),
                headless != null && job.optString("jobId")
                    .equals(headless.jobId())))) {
            refreshAll(); return; // live round, callbacks drive it
        }
        if ("headless".equals(job.optString("engine"))
                && "report-interrupted".equals(
                    TeamJobCoordinator.orphanAction(true, false))) {
            // Process died / app restarted mid-round: honest, no resend.
            Diagnostics.log("team headless job orphaned; cleared");
            team.addTimeline(jobTeam, -1, "⚠️ The team round was "
                + "interrupted (app closed). Nothing was resent — "
                + "send again when ready.");
            team.setPendingJob(null);
            refreshAll(); host.onTeamDataChanged();
            return;
        }
        int waiting = job.optInt("waitingSlot", 0);
        // v27 audit P1: repair orphaned/malformed pendingJob instead
        // of permanently disabling team sending.
        JSONArray q = job.optJSONArray("queue");
        int idx = job.optInt("index", 0);
        if (team.teamById(jobTeam) == null || q == null
                || q.length() == 0 || idx < 0 || idx > q.length()) {
            Diagnostics.log("team pendingJob invalid; cleared team="
                + jobTeam);
            team.setPendingJob(null);
            refreshAll();
            host.onTeamDataChanged();
            return;
        }
        if (waiting < 1) {
            if (idx < q.length()) { advanceJob(); }
            else { team.setPendingJob(null); refreshAll(); }
            return;
        }
        String resultText = TeamStore.readFile(team.resultFile(waiting));
        if (resultText == null) {
            long started = job.optLong("startedAt", 0L);
            if (started > 0
                    && System.currentTimeMillis() - started > 7L * 60 * 1000) {
                team.addTimeline(jobTeam, -1, "⚠️ " + store.name(waiting)
                    + " did not reply: no result after 7 minutes — "
                    + "the slot may have been closed or stopped by "
                    + "Android. Nothing more was sent. Open the slot "
                    + "to check, or long-press this message to retry "
                    + "just " + store.name(waiting) + ".");
                refreshAll();
                jobNext(job, "");
                return;
            }
            refreshAll();
            return;
        }
        // v27: parse BEFORE deleting; verify jobId (late reply from
        // a cancelled round must not answer the next question).
        String status = "failed";
        String reply = "";
        String reason = "";
        try {
            JSONObject res = new JSONObject(resultText);
            String resJob = res.optString("jobId", "");
            String curJob = job.optString("jobId", "");
            if (!resJob.isEmpty() && !curJob.isEmpty()
                    && !resJob.equals(curJob)) {
                Diagnostics.log("team stale result ignored slot"
                    + waiting);
                team.resultFile(waiting).delete();
                refreshAll();
                return;
            }
            status = res.optString("status", "failed");
            reply = res.optString("reply", "");
            reason = res.optString("reason", "");
        } catch (Exception e) {
            reason = "unreadable reply from slot";
        }
        team.resultFile(waiting).delete();

        long taskId = job.optLong("taskId", -1L);
        if ("done".equals(status) && !reply.trim().isEmpty()) {
            if (job.optInt("introSlot", 0) == waiting) {
                store.markTeamIntroSent(jobTeam, waiting);
                TeamLinkStore.setCharterSent(act, jobTeam, waiting,
                    team.teamName(jobTeam));
            }
            team.addTimeline(jobTeam, waiting, reply.trim());
            try {
                JSONObject reps = job.optJSONObject("replies");
                if (reps == null) reps = new JSONObject();
                reps.put(String.valueOf(waiting), reply.trim());
                job.put("replies", reps);
                team.setPendingJob(job);
            } catch (Throwable ignored) { }
            if (taskId > 0) team.updateTask(jobTeam, taskId, "reply", reply.trim());
            if (!reason.isEmpty()) team.addTimeline(jobTeam, -1, "ℹ️ " + reason);
        } else {
            Diagnostics.log("team job slot" + waiting + " failed: " + reason);
            Phase6.notifyTeam(act, jobTeam, team.teamName(jobTeam),
                store.name(waiting) + " needs you — open znode.", true);
            team.addTimeline(jobTeam, -1, "⚠️ " + store.name(waiting)
                + " did not reply"
                + (reason.isEmpty() ? "." : ": " + reason)
                + " Long-press this message to retry just "
                + store.name(waiting) + ", or open their slot to "
                + "check manually.");
        }
        refreshAll();
        host.onTeamDataChanged();
        jobNext(job, reply);
    }

    private void cancelJob() {
        JSONObject job = team.pendingJob();
        if (job != null && "headless".equals(job.optString("engine"))) {
            if (headless != null) headless.cancelAll("user");
            headlessPhases.clear();
            JSONArray q = job.optJSONArray("queue");
            if (q != null) for (int i = 0; i < q.length(); i++) {
                try { team.progressFile(q.optInt(i)).delete(); }
                catch (Throwable ignored) { }
            }
            String jobTeam = job.optString("teamId", teamId);
            team.setPendingJob(null);
            String owner = store.ownerName();
            team.addTimeline(jobTeam, -1, owner.isEmpty()
                ? "Team job cancelled."
                : "Team job cancelled by " + owner + ".");
            refreshAll(); host.onTeamDataChanged();
            return;
        }
        if (job != null) {
            int waiting = job.optInt("waitingSlot", 0);
            if (waiting >= 1) {
                TeamStore.writeFile(team.cancelFile(waiting), "cancel");
                try { team.requestFile(waiting).delete(); }
                catch (Throwable ignored) { }
                try { team.resultFile(waiting).delete(); }
                catch (Throwable ignored) { }
                try { team.progressFile(waiting).delete(); }
                catch (Throwable ignored) { }
            }
            String jobTeam = job.optString("teamId", teamId);
            team.setPendingJob(null);
            String owner = store.ownerName();
            team.addTimeline(jobTeam, -1, owner.isEmpty()
                ? "Team job cancelled."
                : "Team job cancelled by " + owner + ".");
        }
        refreshAll();
        host.onTeamDataChanged();
    }

    private void refreshStatus() {
        refreshSubtitle();
        if (typingBar == null) return;
        JSONObject job = jobForThisTeam();
        if (job == null) {
            typingBar.setVisibility(View.GONE);
            stopTypingAnimation();
            refreshSendState();
            return;
        }
        int waiting = job.optInt("waitingSlot", 0);
        JSONArray queue = job.optJSONArray("queue");
        int index = job.optInt("index", 0);
        int total = queue == null ? 0 : queue.length();
        typingBar.setVisibility(View.VISIBLE);
        long started = job.optLong("startedAt", 0L);
        long secs = started > 0
            ? Math.max(0, (System.currentTimeMillis() - started) / 1000) : 0;
        if ("headless".equals(job.optString("engine"))
                && !headlessPhases.isEmpty()) {
            int first = headlessPhases.keySet().iterator().next();
            typingText.setText(phaseText(job, first) + "  (" + headlessDone
                + "/" + headlessTotal + " done"
                + (secs >= 10 ? " • " + secs + "s" : "") + ")");
        } else {
            typingText.setText(waiting >= 1
                ? phaseText(job, waiting) + "  (" + (index + 1) + "/"
                    + total + (secs >= 10 ? " • " + secs + "s" : "") + ")"
                : "Team is thinking…");
        }
        startTypingAnimation();
        refreshSendState();
    }

    private final Runnable typingTick = new Runnable() {
        @Override public void run() {
            if (!typingAnimating) return;
            typingDots = typingDots % 3 + 1;
            if (timelineBox != null) {
                View dots = timelineBox.findViewWithTag("typingDots");
                if (dots instanceof TextView) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < 3; i++) {
                        if (i > 0) sb.append(' ');
                        sb.append(i < typingDots ? "●" : "○");
                    }
                    ((TextView) dots).setText(sb.toString());
                }
            }
            handler.postDelayed(this, 450);
        }
    };

    private void startTypingAnimation() {
        if (typingAnimating) return;
        typingAnimating = true;
        handler.postDelayed(typingTick, 450);
    }

    /** v53: host destroy cancels headless + timers so a dead
     *  activity is not retained by engine callbacks. */
    public void onHostDestroy() {
        onHostPause();
        if (headless != null) headless.cancelAll("host-destroy");
        handler.removeCallbacksAndMessages(null);
    }

    public void onHostPause() {
        stopTypingAnimation();
        scheduledTimerOn = false;
        handler.removeCallbacks(scheduledTick);
    }

    private void stopTypingAnimation() {
        typingAnimating = false;
        handler.removeCallbacks(typingTick);
    }

    // ---------- Small UI helpers ----------

    private TextView text(String s, int size, boolean bold, int color) {
        TextView t = new TextView(act);
        t.setText(s);
        // v58: 12sp floor in EVERY theme (was Sakuga-muted
        // only; Dark/Nord had 10/11sp pills + message footer).
        t.setTextSize(Math.max(12, size));
        t.setTextColor(color);
        t.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    private Button bigButton(String label, int color) {
        Button b = new Button(act);
        b.setText(label);
        b.setAllCaps(false);
        // Callers pass ACCENT_SOFT; text must contrast with it
        // in both themes (white on dark soft, dark on nord9).
        b.setTextColor(Theme.ON_SOFT);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinHeight(dp(48));
        if (SakugaUi.on()) {
            b.setBackground(SakugaUi.buttonPanel(act,
                Theme.SAKUGA_OCEAN_TEXT_BG));
            b.setTextColor(0xFFFFFFFF);
            b.setPadding(dp(18), dp(10), dp(23), dp(15));
            SakugaUi.attachPressOnly(b);
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(14));
            bg.setColor(color);
            b.setBackground(bg);
            b.setPadding(dp(18), dp(10), dp(18), dp(10));
        }
        return b;
    }

    private Button smallButton(String label) {
        Button b = new Button(act);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Theme.TEXT);
        b.setTextSize(13);
        b.setMinHeight(dp(48));
        if (SakugaUi.on()) {
            b.setBackground(SakugaUi.buttonPanel(act,
                Theme.SAKUGA_CARD));
            b.setPadding(dp(14), dp(8), dp(19), dp(13));
            SakugaUi.attachPressOnly(b);
        } else {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(11));
            bg.setColor(Theme.INPUT);
            b.setBackground(bg);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private int dp(int v) {
        return (int) (v * act.getResources().getDisplayMetrics().density + 0.5f);
    }
}
