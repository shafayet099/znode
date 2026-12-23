package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.List;

/** v47 pure decisions (no Android imports, fixture-tested):
 *  navigation stack/return targets, job generation tokens, usage
 *  staleness/age labels, bubble width, shared lock session,
 *  download retry target, scheduled due, notification foreground
 *  suppression, search debounce/budget, dirty-version rebuilds. */
public final class V47 {
    private V47() { }

    // ---------- navigation stack ----------
    // A destination is "tab" or "tab:teamId" (team) — e.g. "slots",
    // "about", "downloads", "team:default". The stack is the back
    // history inside Main; rail taps reset to a root destination.
    public static String dest(String tab, String teamId) {
        if (tab == null || tab.isEmpty()) tab = "slots";
        if ("team".equals(tab) && teamId != null && !teamId.isEmpty())
            return "team:" + teamId;
        return tab;
    }
    public static String destTab(String dest) {
        if (dest == null) return "slots";
        int c = dest.indexOf(':');
        return c > 0 ? dest.substring(0, c) : dest;
    }
    public static String destTeam(String dest) {
        if (dest == null) return "";
        int c = dest.indexOf(':');
        return c > 0 ? dest.substring(c + 1) : "";
    }
    /** Push unless already on top; cap depth so back never loops. */
    public static List<String> navPush(List<String> stack, String dest) {
        List<String> out = new ArrayList<>();
        if (stack != null) out.addAll(stack);
        if (dest == null || dest.isEmpty()) dest = "slots";
        if (!out.isEmpty() && out.get(out.size() - 1).equals(dest))
            return out;
        // Revisiting a destination already in the stack pops back
        // to it instead of growing a loop (settings->downloads->
        // settings must not stack forever).
        int at = out.lastIndexOf(dest);
        if (at >= 0) return new ArrayList<>(out.subList(0, at + 1));
        out.add(dest);
        while (out.size() > 12) out.remove(1); // keep root
        return out;
    }
    /** Back: pop current, return new top; null = exit app. */
    public static String navBack(List<String> stack) {
        if (stack == null || stack.size() <= 1) return null;
        return stack.get(stack.size() - 2);
    }
    public static List<String> navPopped(List<String> stack) {
        List<String> out = new ArrayList<>();
        if (stack != null) out.addAll(stack);
        if (out.size() > 1) out.remove(out.size() - 1);
        if (out.isEmpty()) out.add("slots");
        return out;
    }
    public static String navEncode(List<String> stack) {
        if (stack == null || stack.isEmpty()) return "slots";
        return String.join("\n", stack);
    }
    public static List<String> navDecode(String encoded) {
        List<String> out = new ArrayList<>();
        if (encoded != null) {
            for (String d : encoded.split("\n")) {
                d = d.trim();
                if (!d.isEmpty()) out.add(d);
            }
        }
        if (out.isEmpty()) out.add("slots");
        return out;
    }
    /** Explicit returnTo for agent/team/search/approval launches:
     *  the destination Back must land on, never implicit tab state. */
    public static String resolveReturn(String returnTo, String currentTab,
                                       String currentTeamId) {
        if (returnTo != null && !returnTo.trim().isEmpty()) {
            String tab = destTab(returnTo.trim());
            if (tab.equals("slots") || tab.equals("team")
                    || tab.equals("downloads") || tab.equals("about"))
                return returnTo.trim();
        }
        return dest(currentTab, currentTeamId);
    }

    // ---------- generation tokens ----------
    /** A callback is live only for the exact generation + member
     *  object it was issued to. Stale callbacks are no-ops. */
    public static boolean generationLive(long issued, long current,
                                         boolean sameMember,
                                         boolean finished) {
        return issued == current && sameMember && !finished;
    }

    // ---------- usage staleness / age ----------
    public static final long USAGE_STALE_MS = 60L * 60 * 1000;
    public static boolean usageStale(int percent, long updated, long now) {
        if (percent < 0 || percent > 100 || updated <= 0) return true;
        return now - updated >= USAGE_STALE_MS;
    }
    /** v48: deterministic agent load target. Empty/invalid saved
     *  URL (agentUrl() returns "" when none) must fall back to
     *  Muse home — loadUrl("") was the blank white screen. */
    public static String restoreTarget(String saved, boolean restoreOn) {
        if (restoreOn && saved != null && !saved.trim().isEmpty()
                && SlotStore.isRestorableUrl(saved.trim()))
            return saved.trim();
        return "https://muse.ai";
    }
    /** v48 usage backoff: auto refresh skips a slot whose last
     *  attempt failed <30m ago; manual always allowed. */
    public static boolean usageBackoff(long lastAttempt, long now,
                                       boolean manual) {
        if (manual || lastAttempt <= 0) return false;
        return now - lastAttempt < 30L * 60000L;
    }
    public static String usageAgeLabel(int percent, long updated,
                                       long now, boolean updating,
                                       boolean failed) {
        if (updating) return percent >= 0
            ? percent + "% · updating…" : "updating…";
        if (percent < 0 || percent > 100 || updated <= 0)
            return failed ? "--% · failed, tap retry" : "--% · not checked";
        long age = Math.max(0, now - updated);
        String a;
        if (age < 60_000L) a = "now";
        else if (age < 3600_000L) a = (age / 60_000L) + "m";
        else if (age < 24L * 3600_000) a = (age / 3600_000L) + "h";
        else a = (age / (24L * 3600_000)) + "d";
        return percent + "% · " + a + (failed ? " · retry failed" : "");
    }
    /** Deterministic usage navigation allowlist: exact labels only.
     *  Billing/upgrade/manage/subscription/plan are NEVER clicked. */
    public static boolean usageClickAllowed(String stage, String label) {
        if (label == null) return false;
        String l = label.trim().toLowerCase(java.util.Locale.ROOT);
        if (l.contains("billing") || l.contains("upgrade")
                || l.contains("manage") || l.contains("subscription")
                || l.contains("plan") || l.contains("pay")
                || l.contains("approve") || l.contains("allow")
                || l.contains("log out") || l.contains("sign out")
                || l.contains("delete")) return false;
        if ("more".equals(stage)) return l.equals("more");
        if ("settings".equals(stage)) return l.equals("settings");
        if ("usage".equals(stage))
            return l.equals("usage") || l.equals("weekly usage")
                || l.equals("weekly limit") || l.equals("usage limit");
        return false;
    }

    // ---------- bubble width ----------
    /** Max bubble = 78% of the timeline container (not the screen),
     *  capped for landscape readability. */
    public static int bubbleMaxWidth(int containerPx, int capPx) {
        if (containerPx <= 0) return capPx;
        int w = (int) (containerPx * 0.78f);
        return capPx > 0 ? Math.min(w, capPx) : w;
    }

    // ---------- shared lock session ----------
    /** One lock authority across processes: persisted backgroundAt +
     *  lastUnlockAt. Internal navigation (Main<->Agent) inside a
     *  short window never re-locks; cold start (no unlock after the
     *  background stamp) always locks when enabled. */
    public static boolean lockDue(boolean enabled, long backgroundAt,
                                  long lastUnlockAt, long now,
                                  long timeoutMs, long internalNavAt) {
        if (!enabled) return false;
        if (internalNavAt > 0 && now - internalNavAt < 2500L
                && lastUnlockAt > 0) return false;
        if (backgroundAt <= 0) return lastUnlockAt <= 0
            || now - lastUnlockAt >= Math.max(0, timeoutMs);
        if (lastUnlockAt >= backgroundAt) return false;
        return now - backgroundAt >= Math.max(0, timeoutMs);
    }

    // ---------- download retry target ----------
    /** Retry goes to the entry's own slot; update downloads (slot 0)
     *  and unknown slots never retry into a random slot (the old
     *  slot-6-for-update bug). Returns 0 = cannot retry in a slot. */
    public static int downloadRetrySlot(int entrySlot, boolean isUpdate,
                                        int slotCount) {
        if (isUpdate) return 0;
        if (entrySlot < 1 || entrySlot > slotCount) return 0;
        return entrySlot;
    }

    // ---------- scheduled tasks ----------
    public static boolean scheduledDue(long at, long now, String status) {
        return at > 0 && now >= at
            && (status == null || status.isEmpty()
                || "queued".equals(status));
    }
    /** Next timer wake: soonest future due, capped so the timer
     *  also re-checks periodically while the app is open. */
    public static long scheduledWakeMs(long nextAt, long now) {
        if (nextAt <= 0) return 60_000L;
        long d = nextAt - now;
        if (d <= 0) return 0L;
        return Math.min(d, 60_000L);
    }

    // ---------- notification foreground suppression ----------
    /** Same team in foreground = no notification (user is watching).
     *  Finished while foreground elsewhere = suppressed too (the
     *  room/badge shows it); blocked elsewhere still notifies once. */
    public static boolean notifySuppress(boolean appForeground,
                                         boolean sameTeamForeground,
                                         boolean blocked) {
        if (sameTeamForeground) return true;
        return appForeground && !blocked;
    }

    // ---------- search debounce / budget ----------
    public static boolean searchShouldRun(String query, long lastRunAt,
                                          long now, long debounceMs) {
        if (query == null || query.trim().length() < 2) return false;
        return now - lastRunAt >= Math.max(0, debounceMs);
    }
    public static boolean searchWithinBudget(long tookMs, long budgetMs) {
        return tookMs >= 0 && tookMs <= budgetMs;
    }

    // ---------- dirty-version rebuild control ----------
    /** Rebuild only when the signature actually changed. */
    public static boolean shouldRebuild(String lastSignature,
                                        String newSignature,
                                        boolean forced) {
        if (forced) return true;
        if (newSignature == null) return true;
        return !newSignature.equals(lastSignature);
    }
}
