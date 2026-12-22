package com.shafayat.javrimulti;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v38 in-app self-test (developer mode only).
 *
 * One tap runs the phone checks the owner used to do by hand:
 * environment, team Ask, repeat Ask (history-dump trigger),
 * @Mention one member, Relay one round, a tiny download through
 * the real download engine/bubble, a dry update check (never
 * installs), and a diagnostics extract-code summary.
 *
 * Safety rules are the app's normal rules, not test shortcuts:
 * headless engine only (never legacy screen-jumping), dedicated
 * team session only, identity canary/fail-closed extraction inside
 * the engine, no auto-approve, unknown sends never resent. Each
 * step has a timeout and the run continues after a failure so one
 * screenshot shows the whole picture. The report is redacted:
 * reply excerpts are short, no URLs/tokens/cookies, diagnostics
 * contribute codes only.
 */
public final class SelfTest {
    private SelfTest() { }

    // ---------- pure helpers (fixture-tested on the JVM) ----------

    /** History/page junk that must never pass as a clean reply. */
    public static boolean looksLikeHistory(String reply) {
        if (reply == null) return true;
        String r = reply.trim();
        if (r.isEmpty()) return true;
        String low = r.toLowerCase(Locale.ROOT);
        return low.contains("user message:")
            || low.contains("unread chats")
            || low.contains("open chat and side chats")
            || countOccurrences(low, "assistant message:") >= 2;
    }

    static int countOccurrences(String hay, String needle) {
        int n = 0, i = 0;
        while ((i = hay.indexOf(needle, i)) >= 0) { n++; i += needle.length(); }
        return n;
    }

    /**
     * Identity check for an "introduce yourself" reply. Passes when
     * the reply is clean and does not claim to be a different named
     * teammate ("I'm furi" under javri's bubble = swapped profile).
     * Not mentioning its own name is not a failure by itself — the
     * engine canary already verified the signed-in identity.
     */
    public static String identityProblem(String expected,
                                         List<String> teammates,
                                         String reply) {
        if (looksLikeHistory(reply)) return "reply looks like page history";
        if (reply.trim().length() > 4000)
            return "reply suspiciously long (" + reply.trim().length()
                + " chars)";
        String low = " " + reply.toLowerCase(Locale.ROOT)
            .replace('\u2019', '\'') + " ";
        for (String mate : teammates) {
            if (mate == null || mate.trim().isEmpty()) continue;
            if (mate.equalsIgnoreCase(expected)) continue;
            String m = mate.trim().toLowerCase(Locale.ROOT);
            if (low.contains("i'm " + m) || low.contains("i am " + m)
                    || low.contains("this is " + m)) {
                return "reply says it is " + mate + ", expected "
                    + expected + " (swapped profile?)";
            }
        }
        return "";
    }

    /** Short, single-line, redacted excerpt for the report. */
    public static String excerpt(String text, int max) {
        if (text == null) return "";
        String t = text.replaceAll("https?://\\S+", "[link]")
            .replaceAll("\\s+", " ").trim();
        if (t.length() > max) t = t.substring(0, max - 1).trim() + "…";
        return t;
    }

    /** Extract diagnostics codes only (no chat content, no URLs). */
    public static List<String> extractCodes(String log, int max) {
        List<String> out = new ArrayList<>();
        if (log == null) return out;
        Pattern p = Pattern.compile(
            "(extractMethod|rejectReason|code|result|engine|ladder"
            + "|mainCount|ariaAssistant|ariaUser|ariaMessage"
            + "|controls|chatsOpen|newSideChat"
            + "|composer|main)"
            + "=([A-Za-z0-9_\\-./]+)");
        for (String line : log.split("\n")) {
            if (!line.contains("extract") && !line.contains("canary")
                    && !line.contains("dom ")
                    && !line.contains("controls=")
                    && !line.contains("self-test")) continue;
            Matcher m = p.matcher(line);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(m.group(1)).append('=').append(m.group(2));
            }
            if (sb.length() > 0 && !out.contains(sb.toString()))
                out.add(sb.toString());
            if (out.size() >= max) break;
        }
        return out;
    }

    public static String summaryLine(int pass, int total) {
        return pass + "/" + total + " passed";
    }

    // ---------- runner ----------

    private static final long TEAM_TIMEOUT_MS = 7L * 60_000;
    private static final long DOWNLOAD_TIMEOUT_MS = 60_000;
    private static final long UPDATE_TIMEOUT_MS = 60_000;

    private static final String[] STEP_TITLES = {
        "Environment",
        "Team Ask — introduce yourselves",
        "Repeat Ask — history-dump trigger",
        "@Mention first member only",
        "Relay — one round",
        "Download tiny test file",
        "Update check (dry, no install)",
        "Diagnostics extract codes",
    };

    public static void confirmAndRun(Activity act, SlotStore store,
                                     TeamStore teamStore) {
        Ui.builder(act)
            .setTitle("Run self-test?")
            .setMessage("One tap runs " + STEP_TITLES.length
                + " checks in order: environment, team Ask twice, "
                + "@Mention, Relay, a tiny download, a dry update "
                + "check and diagnostics codes.\n\n"
                + "It sends 4 short test messages to your team "
                + "agents, so it uses a little of their weekly "
                + "usage. Nothing is approved automatically and "
                + "nothing is installed. Keep znode open until the "
                + "report finishes — then screenshot or share it.")
            .setPositiveButton("Run self-test",
                (d, w) -> new Runner(act, store, teamStore).start())
            .setNegativeButton("Cancel", null)
            .show();
    }

    private static final class Step {
        final String title;
        String state = "waiting"; // waiting|running|pass|fail
        String detail = "";
        long startedAt = 0;
        long tookMs = -1;
        Step(String title) { this.title = title; }
    }

    private static final class Runner {
        private final Activity act;
        private final SlotStore store;
        private final TeamStore teamStore;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final List<Step> steps = new ArrayList<>();
        private final long runStartedAt = System.currentTimeMillis();
        private AlertDialog dialog;
        private LinearLayout rowsBox;
        private TextView summaryView;
        private Button stopButton;
        private boolean stopped = false;
        private boolean finished = false;
        private HeadlessTeamEngine engine;
        private Runnable stepTimeout;
        private String teamId = "";
        private String teamName = "";
        private final List<Integer> members = new ArrayList<>();

        Runner(Activity act, SlotStore store, TeamStore teamStore) {
            this.act = act;
            this.store = store;
            this.teamStore = teamStore;
            for (String t : STEP_TITLES) steps.add(new Step(t));
        }

        void start() {
            Diagnostics.log("self-test start version="
                + UpdateCheck.currentVersion(act));
            pickTeam();
            showReport();
            runStep(0);
        }

        // ----- team selection: znodeTest first, else first team
        // with a named member, else first team at all.
        private void pickTeam() {
            JSONObject chosen = null;
            JSONArray teams = teamStore.teams();
            for (int i = 0; i < teams.length(); i++) {
                JSONObject t = teams.optJSONObject(i);
                if (t != null && "znodeTest".equalsIgnoreCase(
                        t.optString("name"))) { chosen = t; break; }
            }
            if (chosen == null) {
                for (int i = 0; i < teams.length(); i++) {
                    JSONObject t = teams.optJSONObject(i);
                    if (t == null) continue;
                    if (!namedMembers(t.optString("id")).isEmpty()) {
                        chosen = t; break;
                    }
                }
            }
            if (chosen == null) chosen = teamStore.firstTeam();
            if (chosen != null) {
                teamId = chosen.optString("id");
                teamName = teamStore.teamName(teamId);
                members.addAll(namedMembers(teamId));
            }
        }

        private List<Integer> namedMembers(String id) {
            List<Integer> out = new ArrayList<>();
            for (int s : teamStore.membersOf(id))
                if (store.isNamedAgent(s)) out.add(s);
            return out;
        }

        private List<String> memberNames() {
            List<String> out = new ArrayList<>();
            for (int s : members) out.add(store.name(s));
            return out;
        }

        // ----- report UI (screenshot-friendly, one screen) -----
        private void showReport() {
            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(dp(18), dp(16), dp(18), dp(8));
            TextView title = new TextView(act);
            title.setText("znode self-test");
            title.setTextColor(Color.WHITE);
            title.setTextSize(19);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(title);
            summaryView = new TextView(act);
            summaryView.setTextColor(Theme.MUTED);
            summaryView.setTextSize(13);
            summaryView.setPadding(0, dp(3), 0, dp(10));
            col.addView(summaryView);
            rowsBox = new LinearLayout(act);
            rowsBox.setOrientation(LinearLayout.VERTICAL);
            col.addView(rowsBox);
            ScrollView sv = new ScrollView(act);
            sv.addView(col);
            dialog = Ui.builder(act)
                .setView(sv)
                .setPositiveButton("Copy report",
                    (d, w) -> copyReport())
                .setNeutralButton("Share report",
                    (d, w) -> shareReport())
                .setNegativeButton("Stop", null)
                .create();
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnShowListener(d -> {
                stopButton = dialog.getButton(
                    AlertDialog.BUTTON_NEGATIVE);
                if (stopButton != null) {
                    stopButton.setOnClickListener(v -> {
                        if (finished) dialog.dismiss();
                        else stopRun("stopped by you");
                    });
                }
                refreshUi();
            });
            dialog.show();
            refreshUi();
        }

        private int dp(int v) { return Ui.dp(act, v); }

        private void refreshUi() {
            if (rowsBox == null) return;
            rowsBox.removeAllViews();
            int pass = 0, done = 0;
            for (Step s : steps) {
                if ("pass".equals(s.state)) { pass++; done++; }
                else if ("fail".equals(s.state)) done++;
                rowsBox.addView(stepRow(s));
            }
            String head = finished
                ? summaryLine(pass, steps.size()) + " · "
                    + Math.max(1, (System.currentTimeMillis()
                        - runStartedAt) / 1000) + "s"
                : "Running… " + done + "/" + steps.size() + " done";
            summaryView.setText(head + " · team "
                + (teamName.isEmpty() ? "(none)" : teamName)
                + " · v" + UpdateCheck.currentVersion(act));
            if (finished && stopButton != null)
                stopButton.setText("Close");
        }

        private View stepRow(Step s) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, dp(8));
            row.setLayoutParams(lp);
            row.setBackground(Ui.rounded(act, Theme.CARD, 14,
                Theme.BORDER));
            String mark;
            int markColor;
            switch (s.state) {
                case "pass": mark = "✓ PASS"; markColor = Theme.ACCENT_LIGHT; break;
                case "fail": mark = "✕ FAIL"; markColor = Color.rgb(255, 150, 150); break;
                case "running": mark = "… RUNNING"; markColor = Color.WHITE; break;
                default: mark = "· WAITING"; markColor = Theme.MUTED; break;
            }
            TextView t = new TextView(act);
            t.setText(mark + "  " + s.title
                + (s.tookMs >= 0 ? "  (" + (s.tookMs / 1000) + "s)" : ""));
            t.setTextColor(markColor);
            t.setTextSize(14);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(t);
            if (!s.detail.isEmpty()) {
                TextView d = new TextView(act);
                d.setText(s.detail);
                d.setTextColor(Theme.MUTED);
                d.setTextSize(12);
                d.setLineSpacing(0, 1.3f);
                d.setPadding(0, dp(3), 0, 0);
                row.addView(d);
            }
            return row;
        }

        private String reportText() {
            StringBuilder sb = new StringBuilder();
            int pass = 0;
            for (Step s : steps) if ("pass".equals(s.state)) pass++;
            sb.append("znode self-test report\n");
            sb.append(new SimpleDateFormat("yyyy-MM-dd HH:mm",
                Locale.ROOT).format(new Date(runStartedAt)));
            sb.append(" · v").append(UpdateCheck.currentVersion(act));
            sb.append(" · Android ").append(Build.VERSION.RELEASE);
            sb.append(" · team ")
                .append(teamName.isEmpty() ? "(none)" : teamName);
            sb.append("\n").append(summaryLine(pass, steps.size()))
                .append("\n");
            for (Step s : steps) {
                sb.append("\n[").append(s.state.toUpperCase(Locale.ROOT))
                    .append("] ").append(s.title);
                if (s.tookMs >= 0)
                    sb.append(" (").append(s.tookMs / 1000).append("s)");
                if (!s.detail.isEmpty())
                    sb.append("\n  ").append(s.detail.replace("\n", "\n  "));
            }
            sb.append("\n\nRedacted: short excerpts only, no links, "
                + "tokens or cookies.");
            return sb.toString();
        }

        private void copyReport() {
            try {
                ClipboardManager cm = (ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(
                    ClipData.newPlainText("znode self-test", reportText()));
                TopToast.show(act, "Self-test report copied", false);
            } catch (Throwable ignored) { }
        }

        private void shareReport() {
            try {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "znode self-test report");
                i.putExtra(Intent.EXTRA_TEXT, reportText());
                act.startActivity(Intent.createChooser(i,
                    "Share self-test report"));
            } catch (Throwable ignored) { }
        }

        // ----- step machinery: timeout, continue on fail -----
        private void runStep(int index) {
            if (stopped || finished) return;
            if (index >= steps.size()) { finishRun(); return; }
            Step s = steps.get(index);
            s.state = "running";
            s.startedAt = System.currentTimeMillis();
            refreshUi();
            Diagnostics.log("self-test step=" + index + " start");
            switch (index) {
                case 0: stepEnvironment(index); break;
                case 1: stepTeam(index, "ask", members,
                    "introduce yourselves in one line"); break;
                case 2: stepTeam(index, "ask", members,
                    "again introduce urself"); break;
                case 3: stepTeam(index, "mention",
                    members.isEmpty() ? members
                        : members.subList(0, 1),
                    "self-test mention: reply with one short line "
                        + "saying you got this."); break;
                case 4: stepTeam(index, "relay", members,
                    "self-test relay: add one short line building on "
                        + "your teammates."); break;
                case 5: stepDownload(index); break;
                case 6: stepUpdate(index); break;
                case 7: stepDiagnostics(index); break;
                default: complete(index, false, "unknown step"); break;
            }
        }

        private void armTimeout(int index, long ms, Runnable onTimeout) {
            cancelTimeout();
            stepTimeout = () -> {
                if (stopped || finished) return;
                if (!"running".equals(steps.get(index).state)) return;
                onTimeout.run();
            };
            ui.postDelayed(stepTimeout, ms);
        }

        private void cancelTimeout() {
            if (stepTimeout != null) ui.removeCallbacks(stepTimeout);
            stepTimeout = null;
        }

        private void complete(int index, boolean pass, String detail) {
            if (stopped || finished) return;
            Step s = steps.get(index);
            if (!"running".equals(s.state)) return; // late callback
            cancelTimeout();
            s.state = pass ? "pass" : "fail";
            s.detail = detail == null ? "" : detail;
            s.tookMs = System.currentTimeMillis() - s.startedAt;
            Diagnostics.log("self-test step=" + index + " "
                + s.state + " tookMs=" + s.tookMs);
            refreshUi();
            ui.postDelayed(() -> runStep(index + 1), 350);
        }

        private void stopRun(String why) {
            stopped = true;
            cancelTimeout();
            if (engine != null) engine.cancelAll("self-test " + why);
            clearPendingIfOurs();
            for (Step s : steps) {
                if ("running".equals(s.state)
                        || "waiting".equals(s.state)) {
                    s.state = "fail";
                    s.detail = "Not finished — " + why + ".";
                }
            }
            finished = true;
            Diagnostics.log("self-test stopped " + why);
            refreshUi();
        }

        private void finishRun() {
            finished = true;
            int pass = 0;
            for (Step s : steps) if ("pass".equals(s.state)) pass++;
            Diagnostics.log("self-test done "
                + summaryLine(pass, steps.size()));
            refreshUi();
        }

        // ----- step 0: environment -----
        private void stepEnvironment(int index) {
            StringBuilder d = new StringBuilder();
            d.append("v").append(UpdateCheck.currentVersion(act))
                .append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" · ").append(Build.MODEL);
            boolean supported = EngineProfiles.supported();
            d.append("\nMULTI_PROFILE ").append(supported ? "✓" : "✕");
            int migrated = 0;
            for (int s : members) {
                boolean mig = EngineProfiles.migrated(act, s);
                if (mig) migrated++;
                String detected = EngineProfiles.detectedName(act, s);
                UsageStore.Entry u = UsageStore.get(act, s);
                d.append("\n").append(store.name(s)).append(": ")
                    .append(mig ? "migrated" : "not migrated");
                if (!detected.isEmpty())
                    d.append(", signed in as ").append(detected);
                if (EngineProfiles.identityMismatch(act, s,
                        store.name(s)))
                    d.append(" ⚠️ identity mismatch");
                d.append(", usage ").append(u.percentLabel());
            }
            if (members.isEmpty())
                d.append("\nNo named team members found.");
            boolean pass = supported && !members.isEmpty()
                && migrated == members.size();
            if (!supported)
                d.append("\nWebView has no separate profiles — "
                    + "team steps cannot run headless.");
            else if (migrated < members.size())
                d.append("\nMigrate every member in Settings → "
                    + "Team engine first.");
            complete(index, pass, d.toString());
        }

        // ----- steps 1-4: team rounds via headless engine -----
        private void stepTeam(int index, String mode,
                              List<Integer> queue, String userText) {
            if (teamId.isEmpty() || queue.isEmpty()) {
                complete(index, false,
                    "No team with named members to test.");
                return;
            }
            if (teamStore.pendingJob() != null) {
                complete(index, false,
                    "A team round is already running — wait for it "
                        + "or cancel it in the team room first.");
                return;
            }
            if (!EngineProfiles.canRunHeadless(act, queue)) {
                complete(index, false,
                    "Headless engine cannot run for "
                        + namesOf(queue) + " (unsupported WebView, "
                        + "engine off, or not migrated). Self-test "
                        + "never falls back to screen-jumping.");
                return;
            }
            for (int s : queue) {
                if (EngineProfiles.identityMismatch(act, s,
                        store.name(s))) {
                    complete(index, false, store.name(s)
                        + "'s profile is signed in as "
                        + EngineProfiles.detectedName(act, s)
                        + " — fix the swap in Settings → Team "
                        + "engine. Nothing was sent.");
                    return;
                }
            }
            String jobId = UUID.randomUUID().toString();
            try {
                JSONObject job = new JSONObject();
                job.put("teamId", teamId);
                job.put("mode", mode);
                JSONArray q = new JSONArray();
                for (int s : queue) q.put(s);
                job.put("queue", q);
                job.put("index", 0);
                job.put("userText", userText);
                job.put("jobId", jobId);
                job.put("startedAt", System.currentTimeMillis());
                job.put("engine", "headless");
                job.put("selfTest", true);
                teamStore.setPendingJob(job);
            } catch (Throwable ignored) { }
            teamStore.addTimeline(teamId, 0, userText);

            Map<Integer, String> replies = new LinkedHashMap<>();
            Map<Integer, String> failures = new LinkedHashMap<>();
            List<Integer> order = new ArrayList<>(queue);
            int[] relayAt = {0};
            StringBuilder relayContext = new StringBuilder();
            if (engine == null) engine = new HeadlessTeamEngine(act);
            HeadlessTeamEngine.Callback cb =
                new HeadlessTeamEngine.Callback() {
                @Override public void onPhase(int slot, String phase) {
                    Step s = steps.get(index);
                    if ("running".equals(s.state)) {
                        s.detail = store.name(slot) + ": " + phase;
                        refreshUi();
                    }
                }
                @Override public void onResult(int slot, String status,
                        String reply, String reason, String url) {
                    if (stopped || finished) return;
                    if ("done".equals(status) && reply != null
                            && !reply.trim().isEmpty()) {
                        replies.put(slot, reply.trim());
                        saveLink(slot, url);
                        teamStore.addTimeline(teamId, slot,
                            reply.trim());
                        if ("relay".equals(mode)) {
                            relayContext.append(store.name(slot))
                                .append(": ").append(reply.trim())
                                .append("\n\n");
                        }
                    } else {
                        failures.put(slot, reason == null
                            || reason.isEmpty() ? "no reply" : reason);
                        teamStore.addTimeline(teamId, -1, "⚠️ "
                            + store.name(slot) + " did not reply: "
                            + failures.get(slot));
                    }
                    if ("relay".equals(mode)
                            && relayAt[0] < order.size()) {
                        int next = order.get(relayAt[0]++);
                        engine.enqueue(taskFor(next, userText, mode,
                            relayContext.toString()));
                        return;
                    }
                    if (replies.size() + failures.size()
                            >= order.size()) {
                        clearPendingIfOurs();
                        judgeTeamStep(index, mode, order, replies,
                            failures);
                    }
                }
            };
            armTimeout(index, TEAM_TIMEOUT_MS, () -> {
                if (engine != null)
                    engine.cancelAll("self-test timeout");
                clearPendingIfOurs();
                complete(index, false, "Timed out after "
                    + (TEAM_TIMEOUT_MS / 60000) + " min. Replies so "
                    + "far: " + replies.size() + "/" + order.size()
                    + ". Nothing was resent.");
            });
            if ("relay".equals(mode)) {
                engine.start(jobId, new ArrayList<>(), true, cb);
                int first = order.get(relayAt[0]++);
                engine.enqueue(taskFor(first, userText, mode, ""));
            } else {
                List<HeadlessTeamEngine.Task> tasks = new ArrayList<>();
                for (int slot : order)
                    tasks.add(taskFor(slot, userText, mode, ""));
                engine.start(jobId, tasks, false, cb);
            }
        }

        private String namesOf(List<Integer> slots) {
            List<String> names = new ArrayList<>();
            for (int s : slots) names.add(store.name(s));
            return String.join(", ", names);
        }

        private HeadlessTeamEngine.Task taskFor(int slot,
                String userText, String mode, String relayContext) {
            TeamLinkStore.clearInvalid(act, teamId, slot);
            JSONObject link = TeamLinkStore.get(act, teamId, slot,
                teamName);
            boolean intro = link == null
                || !link.optBoolean("charterSent", false)
                || !store.teamIntroSent(teamId, slot);
            return new HeadlessTeamEngine.Task(slot,
                taskMessage(slot, userText, mode, relayContext, intro),
                link == null ? "" : link.optString("url", ""),
                store.name(slot), teamId, teamName,
                // v40: charter+message if the link repairs.
                taskMessage(slot, userText, mode, relayContext, true));
        }

        private String taskMessage(int slot, String userText,
                String mode, String relayContext, boolean intro) {
            StringBuilder sb = new StringBuilder();
            if (intro) {
                sb.append("[Team \"").append(teamName)
                    .append("\" via znode] You are ")
                    .append(store.name(slot)).append(". ");
                List<String> mates = new ArrayList<>();
                for (int s : members)
                    if (s != slot) mates.add(store.name(s));
                sb.append(mates.isEmpty()
                    ? "You are currently the only member. "
                    : "Your teammates: "
                        + String.join(", ", mates) + ". ");
                sb.append(store.ownerName())
                    .append(" talks to this team in its own room; "
                        + "messages from teammates are relayed by "
                        + "the app. Reply as yourself.\n\n");
            }
            if ("relay".equals(mode) && !relayContext.isEmpty())
                sb.append("Teammates already replied:\n")
                    .append(relayContext).append("\n");
            sb.append(store.ownerLabel()).append(" says: ")
                .append(userText);
            if ("relay".equals(mode))
                sb.append("\nBuild on your teammates' replies; "
                    + "don't repeat them.");
            return sb.toString();
        }

        private void saveLink(int slot, String url) {
            try {
                if (url == null || !TeamLinkStore.isSessionUrl(url))
                    return;
                JSONObject link = TeamLinkStore.get(act, teamId, slot,
                    teamName);
                if (link == null) {
                    JSONObject l = new JSONObject();
                    l.put("teamId", teamId);
                    l.put("slot", slot);
                    l.put("url", url);
                    l.put("name", teamName);
                    l.put("source", "self-test");
                    l.put("ts", System.currentTimeMillis());
                    l.put("charterSent", true);
                    TeamLinkStore.put(act, l);
                } else {
                    TeamLinkStore.mature(act, teamId, slot, teamName,
                        url);
                }
                store.markTeamIntroSent(teamId, slot);
                TeamLinkStore.setCharterSent(act, teamId, slot,
                    teamName);
            } catch (Throwable ignored) { }
        }

        private void judgeTeamStep(int index, String mode,
                List<Integer> order, Map<Integer, String> replies,
                Map<Integer, String> failures) {
            StringBuilder d = new StringBuilder();
            boolean pass = failures.isEmpty()
                && replies.size() == order.size();
            for (int slot : order) {
                if (d.length() > 0) d.append("\n");
                String reply = replies.get(slot);
                if (reply == null) {
                    d.append(store.name(slot)).append(": ✕ ")
                        .append(excerpt(failures.get(slot), 140));
                    continue;
                }
                String problem = identityProblem(store.name(slot),
                    memberNames(), reply);
                if (!problem.isEmpty()) pass = false;
                d.append(store.name(slot)).append(": ")
                    .append(problem.isEmpty() ? "✓ " : "✕ " + problem
                        + " — ")
                    .append(excerpt(reply, 110));
            }
            if ("mention".equals(mode) && order.size() == 1 && pass)
                d.append("\nOnly ").append(store.name(order.get(0)))
                    .append(" was asked.");
            complete(index, pass, d.toString());
        }

        private void clearPendingIfOurs() {
            try {
                JSONObject job = teamStore.pendingJob();
                if (job != null && job.optBoolean("selfTest", false))
                    teamStore.setPendingJob(null);
            } catch (Throwable ignored) { }
        }

        // ----- step 5: tiny download via real engine/bubble -----
        private void stepDownload(int index) {
            String body = "znode self-test download\n"
                + "If you can read this, the download engine works.\n";
            String b64 = android.util.Base64.encodeToString(
                body.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.NO_WRAP);
            Downloads.Entry e = Downloads.startData(act, 0,
                "data:text/plain;base64," + b64,
                "znode-selftest.txt", "text/plain");
            if (e == null || e.id.isEmpty()) {
                complete(index, false, "Download could not start.");
                return;
            }
            long deadline = System.currentTimeMillis()
                + DOWNLOAD_TIMEOUT_MS;
            Runnable[] poll = new Runnable[1];
            poll[0] = () -> {
                if (stopped || finished) return;
                Downloads.Entry cur = Downloads.get(act, e.id);
                if (cur != null && "done".equals(cur.status)) {
                    complete(index, cur.downloaded > 0,
                        "Downloaded " + cur.name + " ("
                            + Downloads.formatSize(cur.downloaded)
                            + ") to Downloads/znode — bubble should "
                            + "have popped.");
                    return;
                }
                if (cur != null && ("failed".equals(cur.status)
                        || "cancelled".equals(cur.status))) {
                    complete(index, false, "Download " + cur.status
                        + (cur.error.isEmpty() ? "."
                            : ": " + excerpt(cur.error, 120)));
                    return;
                }
                if (System.currentTimeMillis() > deadline) {
                    Downloads.requestCancel(act, e.id);
                    complete(index, false,
                        "Download timed out after 60s.");
                    return;
                }
                ui.postDelayed(poll[0], 500);
            };
            armTimeout(index, DOWNLOAD_TIMEOUT_MS + 5000, () ->
                complete(index, false, "Download timed out."));
            ui.postDelayed(poll[0], 400);
        }

        // ----- step 6: dry update check, never installs -----
        private void stepUpdate(int index) {
            boolean[] answered = {false};
            armTimeout(index, UPDATE_TIMEOUT_MS, () -> {
                if (!answered[0]) {
                    answered[0] = true;
                    complete(index, false,
                        "Update check timed out after 60s "
                            + "(offline or GitHub slow).");
                }
            });
            UpdateCheck.check(act, result -> {
                if (answered[0] || stopped || finished) return;
                answered[0] = true;
                boolean pass = result.kind != UpdateCheck.Kind.ERROR;
                complete(index, pass, excerpt(result.message, 180)
                    + "\nDry check only — nothing downloaded or "
                    + "installed.");
            });
        }

        // ----- step 7: diagnostics extract codes -----
        private void stepDiagnostics(int index) {
            List<String> codes = extractCodes(Diagnostics.read(), 8);
            if (codes.isEmpty()) {
                complete(index, true,
                    "No extract/canary codes in diagnostics yet "
                        + "(nothing to report).");
            } else {
                complete(index, true, String.join("\n", codes));
            }
        }
    }
}
