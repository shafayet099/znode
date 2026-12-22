package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v43 Phase 5 team-power pure logic: task lifecycle, role
 * suggestions, broadcast queue, manager summary prompt, shared-file
 * forward targets and scheduled-task due checks. No Android types,
 * so the JVM fixture suite covers it directly.
 */
public final class TeamPower {
    private TeamPower() { }

    // ---------- task lifecycle: queued -> working -> blocked/done ----------
    /** Canonical status; legacy todo/doing map forward. */
    public static String normalizeTaskStatus(String status) {
        if (status == null) return "queued";
        switch (status.trim().toLowerCase(Locale.ROOT)) {
            case "doing": case "working": case "in-progress":
                return "working";
            case "blocked": return "blocked";
            case "done": case "complete": case "completed":
                return "done";
            case "verify": case "verifying": return "verify";
            default: return "queued"; // todo / queued / unknown
        }
    }

    public static String taskStatusLabel(String status) {
        switch (normalizeTaskStatus(status)) {
            case "working": return "● Working";
            case "blocked": return "⚠ Blocked";
            case "verify": return "◐ Verify";
            case "done": return "✓ Done";
            default: return "○ Queued";
        }
    }

    public static boolean taskOpen(String status) {
        return !"done".equals(normalizeTaskStatus(status));
    }

    /** Next status when the owner replies / user cycles the pill. */
    public static String nextTaskStatus(String status) {
        switch (normalizeTaskStatus(status)) {
            case "queued": return "working";
            case "working": return "done";
            case "blocked": return "working";
            case "verify": return "done";
            default: return "queued"; // done -> reopen
        }
    }

    // ---------- role suggestions ----------
    private static Set<String> words(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) return out;
        for (String w : text.toLowerCase(Locale.ROOT)
                .split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 3) out.add(w);
        }
        return out;
    }

    /**
     * Slots whose role/division words overlap the draft, best first.
     * Only relevant agents are suggested; empty draft = no chips.
     */
    public static List<Integer> suggestSlots(String draft,
            Map<Integer, String> roleBySlot) {
        List<Integer> out = new ArrayList<>();
        if (draft == null || roleBySlot == null) return out;
        Set<String> draftWords = words(draft);
        if (draftWords.isEmpty()) return out;
        Map<Integer, Integer> score = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> e : roleBySlot.entrySet()) {
            int hits = 0;
            for (String w : words(e.getValue())) {
                if (draftWords.contains(w)) hits++;
                // Prefix match: "design" draft ~ "designer" role.
                else for (String d : draftWords) {
                    if (d.length() >= 4 && w.startsWith(d)) { hits++; break; }
                }
            }
            if (hits > 0) score.put(e.getKey(), hits);
        }
        List<Map.Entry<Integer, Integer>> sorted =
            new ArrayList<>(score.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        for (Map.Entry<Integer, Integer> e : sorted) out.add(e.getKey());
        return out;
    }

    /** Charter line describing roles/divisions/manager, or "". */
    public static String charterRoles(Map<Integer, String> nameBySlot,
            Map<Integer, String> roleBySlot, int managerSlot) {
        if (nameBySlot == null || nameBySlot.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, String> e : nameBySlot.entrySet()) {
            String role = roleBySlot == null ? ""
                : roleBySlot.getOrDefault(e.getKey(), "");
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getValue());
            if (role != null && !role.trim().isEmpty())
                sb.append(" — ").append(role.trim());
            if (e.getKey() == managerSlot) sb.append(" (manager)");
        }
        return "Team roles: " + sb + ". "
            + (managerSlot >= 1
                ? "The manager summarises and assigns; others focus "
                    + "on their role. "
                : "Focus on your role when a question matches it. ");
    }

    // ---------- broadcast ----------
    /** Selected members only, member order, deduped. */
    public static List<Integer> broadcastQueue(List<Integer> members,
            Set<Integer> selected) {
        List<Integer> out = new ArrayList<>();
        if (members == null) return out;
        for (int s : members) {
            if ((selected == null || selected.contains(s))
                    && !out.contains(s)) out.add(s);
        }
        return out;
    }

    // ---------- manager summary / compare ----------
    public static String summaryPrompt(String teamName, String question,
            Map<String, String> repliesByName) {
        StringBuilder sb = new StringBuilder();
        sb.append("Manager summary for team \"").append(teamName)
            .append("\". Question: ").append(question).append("\n\n");
        if (repliesByName != null) {
            for (Map.Entry<String, String> e : repliesByName.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue())
                    .append("\n\n");
            }
        }
        sb.append("Compare the replies, note agreement/disagreement, "
            + "and give one short summary with the next step. "
            + "Do not invent replies that are not above.");
        return sb.toString();
    }

    // ---------- shared team files ----------
    /** Who a shared file goes to: everyone except its source. */
    public static List<Integer> forwardTargets(List<Integer> members,
            int fromSlot) {
        List<Integer> out = new ArrayList<>();
        if (members == null) return out;
        for (int s : members) if (s != fromSlot && !out.contains(s)) out.add(s);
        return out;
    }

    public static String fileForwardMessage(String teamName,
            String fileName, String fromName, boolean auto) {
        return "📎 Shared team file in \"" + teamName + "\": " + fileName
            + (fromName == null || fromName.isEmpty() ? ""
                : " (from " + fromName + ")")
            + (auto ? " — auto-forwarded by znode (team setting on)."
                    : " — forwarded by the team owner in znode.")
            + " The file itself is in Downloads/znode on the owner's "
            + "phone; ask if you need its contents pasted here.";
    }

    // ---------- scheduled team tasks (local, honest limits) ----------
    public static boolean scheduledDue(long atMs, long nowMs,
            String status) {
        return atMs > 0 && atMs <= nowMs
            && !"done".equals(status) && !"cancelled".equals(status);
    }

    public static String scheduledLabel(long atMs, long nowMs) {
        long mins = Math.max(0, (atMs - nowMs) / 60000L);
        if (atMs <= nowMs) return "due now (runs when znode is open)";
        if (mins < 60) return "in " + mins + " min";
        long hours = mins / 60;
        if (hours < 24) return "in " + hours + "h " + (mins % 60) + "m";
        return "in " + (hours / 24) + "d " + (hours % 24) + "h";
    }
}
