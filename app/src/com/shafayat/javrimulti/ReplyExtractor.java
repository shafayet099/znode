package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** v36 Phase 3 core: clean reply extraction.
 *
 *  Phone evidence 2026-12-22 20:48: Ask "again introduce urself"
 *  bubbles contained the whole old main-chat history (AI briefing,
 *  blazer/video-edit chats, "Unread chats", "User message:" lines).
 *  Root cause: common-prefix diff of page text returns the WHOLE
 *  current page whenever baseline and current text diverge early
 *  (re-render, virtual list, slice(-14000) truncation, navigation).
 *
 *  Rules now:
 *  1. Baseline snapshot before send: message count + assistant
 *     message texts (hashed for comparison). Only assistant
 *     messages that appear AFTER the baseline may become a reply.
 *  2. Structured DOM extraction first (aria-label "Assistant
 *     message" / data-role heuristics, main only, sidebar/header/
 *     composer excluded in JS). Fallback page-text suffix ONLY if
 *     the sent-message echo is found whole-line, the baseline is a
 *     real prefix of the current page, and lengths are sane.
 *  3. History markers ("User message:", "Unread chats", repeated
 *     "Assistant message:") reject the extraction — poll again or
 *     fail honestly, never post history as a reply. Long legit
 *     replies are allowed (structured cap 30000 chars).
 *  4. Caller must verify a /thread/<id> (or /thread/new) URL before
 *     send and during poll; muse.ai/ main is never extracted.
 *  Pure Java (no Android) so it is stub-testable on the JVM. */
public final class ReplyExtractor {
    private ReplyExtractor() { }

    public static final class Snapshot {
        public int msgCount = 0;
        public final List<String> assistant = new ArrayList<>();
        // v37 fallback ladder rungs (selector-miss evidence
        // 2026-12-22 21:35: both agents unreadable, retry too):
        // aria-variant assistant texts, then geometry text blocks
        // (last large blocks in main, DOM order).
        public final List<String> altAssistant = new ArrayList<>();
        public final List<String> blocks = new ArrayList<>();
        // Selector metadata for diagnostics (counts only, -1 =
        // unknown/legacy POLL_JS): candidates seen, unknown-kind
        // candidates, user messages, <main> found (0/1).
        public int candCount = -1;
        public int unknownCount = -1;
        public int usersCount = -1;
        public int mainFound = -1;
        // v37 DOM inventory (dev diagnostics, counts only):
        // aria-label variants, role=log/article, message-like
        // testid/class elements, main text length, composer.
        public int invAriaAssistant = -1, invAriaUser = -1;
        public int invAriaMessage = -1, invRoleLog = -1;
        public int invRoleArticle = -1, invTestIdMessage = -1;
        public int invMessageClass = -1, invMainTextLen = -1;
        public int composerPresent = -1;
        public String pageText = "";
        // v37 completion signals, tri-state: -1 unknown (legacy
        // POLL_JS), 0 no, 1 yes. Fill from COMPLETION_JS fields.
        public int streaming = -1;       // stop/cancel button shown
        public int composerEnabled = -1; // composer editable again
        public int sendEnabled = -1;     // send button enabled
        public boolean approval = false; // approval card shown
        public boolean login = false;    // logged-out page
    }

    /** What the page is doing, for honest fail reasons. */
    public enum PageState {
        NORMAL, STREAMING, APPROVAL, LOGGED_OUT, LIMIT, HISTORY
    }

    public static final class Result {
        public String clean = "";
        // structured | aria | geometry | suffix | none
        public String method = "none";
        public String rejectReason = "";
        public int baselineCount = 0;
        public int newCount = 0;
        public int rawLen = 0;
        public int cleanLen = 0;
        /** Rung outcomes, codes only, e.g.
         *  structured:no-new>aria:empty>geometry:ok. */
        public String ladder = "";
        // Selector/signal metadata (counts/codes, never content).
        public int candCount = -1, unknownCount = -1;
        public int usersCount = -1, mainFound = -1;
        public int altCount = 0, blockCount = 0;
        public int baseAltCount = 0, baseBlockCount = 0;
        public int pageLen = 0, basePageLen = 0;
        public int streaming = -1, composerEnabled = -1;
        public int sendEnabled = -1;
        public boolean approval = false, login = false;
        public int invAriaAssistant = -1, invAriaUser = -1;
        public int invAriaMessage = -1, invRoleLog = -1;
        public int invRoleArticle = -1, invTestIdMessage = -1;
        public int invMessageClass = -1, invMainTextLen = -1;
        public int composerPresent = -1;
        public boolean ok() { return !clean.isEmpty(); }
        public String diag() {
            return "baselineCount=" + baselineCount
                + " newCount=" + newCount
                + " extractMethod=" + method
                + " rawLen=" + rawLen + " cleanLen=" + cleanLen
                + " ladder=" + ladder
                + " cand=" + candCount + " unknown=" + unknownCount
                + " alt=" + altCount + " blocks=" + blockCount
                + " main=" + mainFound
                + (rejectReason.isEmpty() ? ""
                    : " rejectReason=" + rejectReason);
        }
        /** Dev-mode only: fuller raw metadata, still no content. */
        public String devDiag() {
            return diag()
                + " users=" + usersCount
                + " baseAlt=" + baseAltCount
                + " baseBlocks=" + baseBlockCount
                + " pageLen=" + pageLen
                + " basePageLen=" + basePageLen
                + " streaming=" + streaming
                + " composerEnabled=" + composerEnabled
                + " sendEnabled=" + sendEnabled
                + " approval=" + approval + " login=" + login
                + " invAriaAssistant=" + invAriaAssistant
                + " invAriaUser=" + invAriaUser
                + " invAriaMessage=" + invAriaMessage
                + " invRoleLog=" + invRoleLog
                + " invRoleArticle=" + invRoleArticle
                + " invTestIdMessage=" + invTestIdMessage
                + " invMessageClass=" + invMessageClass
                + " invMainTextLen=" + invMainTextLen
                + " composerPresent=" + composerPresent;
        }
    }

    /** Only a dedicated team session may be sent to / extracted:
     *  https://muse.ai/thread/new or /thread/<id>. Main chat
     *  (muse.ai/ or any other path) is rejected. */
    public static boolean isTeamSessionUrl(String url) {
        if (url == null) return false;
        try {
            java.net.URI u = new java.net.URI(url.trim());
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            String host = u.getHost();
            if (host == null || !(host.equals("muse.ai")
                    || host.endsWith(".muse.ai"))) return false;
            String p = u.getPath();
            if (p == null || !p.startsWith("/thread/")) return false;
            String id = p.substring("/thread/".length());
            return !id.isEmpty() && id.indexOf('/') < 0;
        } catch (Exception e) { return false; }
    }

    /** What to do with a stored team-session link. Phone root
     *  cause 2026-12-22: link resolved to muse.ai/ main,
     *  baseline 0, extraction deadlocked on the history page. */
    public enum LinkDecision {
        USE_LINK, AUTO_SETUP, REPAIR_AUTO_SETUP, WAIT, BLOCKED
    }

    /** Validate a stored link before loading it. Only a real
     *  /thread/<id|new> session may be used; main/non-thread
     *  links are cleared and repaired via fresh side chat. */
    public static LinkDecision linkDecision(String storedUrl,
                                            boolean hasTeam) {
        if (storedUrl == null || storedUrl.trim().isEmpty()) {
            return hasTeam ? LinkDecision.AUTO_SETUP
                : LinkDecision.BLOCKED;
        }
        if (isTeamSessionUrl(storedUrl)) return LinkDecision.USE_LINK;
        return hasTeam ? LinkDecision.REPAIR_AUTO_SETUP
            : LinkDecision.BLOCKED;
    }

    /** After loading a stored link: still routing (WAIT), really
     *  in the session (USE_LINK), or landed on main/non-thread
     *  past the grace window (REPAIR_AUTO_SETUP). Never send or
     *  extract while WAIT/REPAIR. */
    public static LinkDecision landedDecision(String storedUrl,
                                              String currentUrl,
                                              long elapsedMs) {
        if (isTeamSessionUrl(currentUrl)) {
            String cur = pathOf(currentUrl);
            String stored = pathOf(storedUrl);
            if (cur.equals(stored) || "/thread/new".equals(stored)) {
                return LinkDecision.USE_LINK;
            }
            return LinkDecision.WAIT;
        }
        if (elapsedMs < 8000) return LinkDecision.WAIT;
        return LinkDecision.REPAIR_AUTO_SETUP;
    }

    /** v40: a pre-send abort because the page resolved to
     *  muse.ai/ main (saved thread inaccessible in this
     *  profile, SPA redirect after canary code=ok — v39
     *  self-test 4/8, rejectReason=main-url-abort) is
     *  REPAIRABLE once: clear the link and run the proven
     *  chats-open -> New side chat flow headlessly. Never
     *  repair after a send (unknown-send rule), never twice,
     *  never without a team to save the new link under. */
    public static boolean shouldRepairMainAbort(boolean sent,
            boolean repairTried, boolean hasTeam, String currentUrl) {
        return !sent && !repairTried && hasTeam
            && !isTeamSessionUrl(currentUrl);
    }

    /** Message for a repaired fresh session: charter+message
     *  when the caller supplied it, else the plain message. */
    public static String repairMessage(String message,
                                       String repairMessage) {
        return repairMessage != null && !repairMessage.isEmpty()
            ? repairMessage : (message == null ? "" : message);
    }

    /** Controls inventory codes for the self-test report when
     *  chats-open / New side chat cannot be found: counts
     *  only, never labels or content. */
    public static String controlsInventory(int controls,
            int chatsOpen, int newSideChat) {
        return "controls=" + controls + " chatsOpen=" + chatsOpen
            + " newSideChat=" + newSideChat;
    }

    /** v39 pre-send canary decision (pure, fixture-tested).
     *  Phone self-test v38: 4/8, every team step failed
     *  code=no-main — the real Muse thread page has no <main>
     *  element (and jmMsgs may find no structured messages), so
     *  requiring them blocked every send before extraction.
     *  <main>/jmMsgs are diagnostics only now. Fail closed on
     *  what actually proves safety: dedicated /thread/* URL+path,
     *  no login markers, composer present and empty, and no
     *  known identity mismatch. Extraction stays fail-closed
     *  via the geometry/suffix ladder anchored on the sent echo
     *  / baseline, with history markers rejected.
     *  Returns null = pass, else a diagnostics code. */
    public static String canaryFailure(String url, String path,
                                       boolean composer,
                                       int composerLen,
                                       boolean login,
                                       boolean identityMismatch) {
        if (!isTeamSessionUrl(url)) return "not-team-session-url";
        if (path == null || !path.startsWith("/thread/"))
            return "not-thread-path";
        if (login) return "login-marker";
        if (!composer) return "no-composer";
        if (composerLen != 0) return "composer-not-empty";
        if (identityMismatch) return "identity-mismatch";
        return null;
    }

    /** DOM inventory codes for diagnostics/self-test report:
     *  counts only, never content. main=0 is expected on the
     *  real Muse page (v38 evidence) and is NOT a failure. */
    public static String domInventory(int mainCount,
                                      int ariaAssistant,
                                      int ariaUser,
                                      int ariaMessage,
                                      int composerPresent) {
        return "dom mainCount=" + mainCount
            + " ariaAssistant=" + ariaAssistant
            + " ariaUser=" + ariaUser
            + " ariaMessage=" + ariaMessage
            + " composer=" + composerPresent;
    }

    private static String pathOf(String url) {
        try {
            String p = new java.net.URI(url == null ? "" : url)
                .getPath();
            return p == null ? "" : p;
        } catch (Exception e) { return ""; }
    }

    public static String hash(String text) {
        long h = 1469598103934665603L;
        String t = text == null ? "" : text.trim();
        for (int i = 0; i < t.length(); i++) {
            h ^= t.charAt(i);
            h *= 1099511628211L;
        }
        return Long.toHexString(h) + ":" + t.length();
    }

    /**
     * Fallback ladder, fail-closed at every rung:
     * structured -> aria variants -> geometry blocks -> gated
     * suffix. A rung that positively smells history (baseline
     * lost / many unknown / history markers) stops the ladder;
     * only "nothing new here" falls through. Approval/login
     * never reach geometry/suffix (card text is not a reply).
     */
    public static Result extract(Snapshot base, Snapshot cur,
                                 String sentMessage) {
        Result r = new Result();
        if (base == null) base = new Snapshot();
        if (cur == null) cur = new Snapshot();
        r.baselineCount = base.msgCount;
        r.candCount = cur.candCount;
        r.unknownCount = cur.unknownCount;
        r.usersCount = cur.usersCount;
        r.mainFound = cur.mainFound;
        r.altCount = cur.altAssistant.size();
        r.blockCount = cur.blocks.size();
        r.baseAltCount = base.altAssistant.size();
        r.baseBlockCount = base.blocks.size();
        r.pageLen = cur.pageText == null ? 0 : cur.pageText.length();
        r.basePageLen = base.pageText == null
            ? 0 : base.pageText.length();
        r.streaming = cur.streaming;
        r.composerEnabled = cur.composerEnabled;
        r.sendEnabled = cur.sendEnabled;
        r.approval = cur.approval;
        r.login = cur.login;
        r.invAriaAssistant = cur.invAriaAssistant;
        r.invAriaUser = cur.invAriaUser;
        r.invAriaMessage = cur.invAriaMessage;
        r.invRoleLog = cur.invRoleLog;
        r.invRoleArticle = cur.invRoleArticle;
        r.invTestIdMessage = cur.invTestIdMessage;
        r.invMessageClass = cur.invMessageClass;
        r.invMainTextLen = cur.invMainTextLen;
        r.composerPresent = cur.composerPresent;
        StringBuilder ladder = new StringBuilder();

        // ---- 1+2. Structured, then aria-variant assistant ----
        Result hit = extractList(base.assistant, cur.assistant,
            "structured", sentMessage, r, ladder);
        if (hit != null) { r.ladder = ladder.toString(); return hit; }
        hit = extractList(base.altAssistant, cur.altAssistant,
            "aria", sentMessage, r, ladder);
        if (hit != null) { r.ladder = ladder.toString(); return hit; }

        if (cur.login || cur.approval) {
            ladder.append(">geometry:skipped-")
                .append(cur.login ? "login" : "approval");
            r.ladder = ladder.toString();
            r.rejectReason = cur.login
                ? "logged-out" : "approval-pending";
            return r;
        }

        // ---- 3. Geometry: baseline/echo-anchored blocks ----
        hit = extractGeometry(base, cur, sentMessage, r, ladder);
        if (hit != null) { r.ladder = ladder.toString(); return hit; }

        // ---- 4. Gated suffix after echo ----
        Result suffix = extractSuffix(base, cur, sentMessage, r);
        ladder.append(">suffix:")
            .append(suffix.ok() ? "ok" : suffix.rejectReason);
        r.ladder = ladder.toString();
        return suffix;
    }

    private static void rung(StringBuilder ladder, String name,
                             String outcome) {
        if (ladder.length() > 0) ladder.append('>');
        ladder.append(name).append(':').append(outcome);
    }

    /** One assistant-list rung. Returns the Result to stop with
     *  (hit or fail-closed reject), or null to fall through. */
    private static Result extractList(List<String> baseA,
                                      List<String> curA, String name,
                                      String sentMessage, Result r,
                                      StringBuilder ladder) {
        if (curA.isEmpty()) { rung(ladder, name, "empty"); return null; }
        String[] reason = {""};
        List<String> fresh = newAssistant(baseA, curA, name, reason);
        if (fresh == null) { rung(ladder, name, "no-new"); return null; }
        if (fresh.isEmpty()) {
            // History-suspect / baseline-lost: fail closed, the
            // lower rungs must not rescue a history dump.
            rung(ladder, name, reason[0]);
            r.rejectReason = reason[0];
            return r;
        }
        r.method = name;
        r.newCount = fresh.size();
        String raw = String.join("\n\n", fresh);
        r.rawLen = raw.length();
        String clean = ReplyCleaner.filterLines(raw);
        String bad = validate(clean, sentMessage, 30000);
        if (!bad.isEmpty()) {
            rung(ladder, name, bad);
            r.rejectReason = bad;
            return r;
        }
        rung(ladder, name, "ok");
        r.clean = clean;
        r.cleanLen = clean.length();
        r.rejectReason = "";
        return r;
    }

    /** Messages in curA after the baseline, null when none new,
     *  empty (+reason) when the list smells like history. */
    private static List<String> newAssistant(List<String> baseA,
                                             List<String> curA,
                                             String name,
                                             String[] reason) {
        if (baseA.isEmpty()) {
            // Fresh session (auto-setup): 1-2 now = the new reply.
            // Many = probably history the baseline scrape missed.
            if (curA.size() <= 2) return new ArrayList<>(curA);
            reason[0] = name + "-history-suspect";
            return new ArrayList<>();
        }
        String lastBaseHash = hash(baseA.get(baseA.size() - 1));
        int idx = -1;
        for (int i = curA.size() - 1; i >= 0; i--) {
            if (hash(curA.get(i)).equals(lastBaseHash)) { idx = i; break; }
        }
        if (idx >= 0) {
            if (idx == curA.size() - 1) return null; // nothing new
            return new ArrayList<>(curA.subList(idx + 1, curA.size()));
        }
        // Baseline tail gone: a jump to many unknown messages is
        // the history-dump signature. One extra is trusted
        // (virtual list dropped the tail as the reply arrived).
        if (curA.size() == baseA.size() + 1) {
            List<String> one = new ArrayList<>();
            one.add(curA.get(curA.size() - 1));
            return one;
        }
        if (curA.size() > baseA.size() + 1) {
            reason[0] = name + "-baseline-lost";
            return new ArrayList<>();
        }
        return null;
    }

    /** Geometry rung: text blocks after the last sent-message
     *  echo block, else trailing blocks after the last baseline
     *  block. No anchor / too many new blocks = no rescue. */
    private static Result extractGeometry(Snapshot base, Snapshot cur,
                                          String sentMessage, Result r,
                                          StringBuilder ladder) {
        if (cur.blocks.isEmpty()) {
            rung(ladder, "geometry", "empty");
            return null;
        }
        java.util.Set<String> baseHashes = new java.util.HashSet<>();
        for (String b : base.blocks) baseHashes.add(hash(b));
        int from = -1;
        String anchor = "";
        for (int i = cur.blocks.size() - 1; i >= 0; i--) {
            if (isEchoBlock(cur.blocks.get(i), sentMessage)) {
                from = i + 1; anchor = "echo"; break;
            }
        }
        if (from < 0 && !base.blocks.isEmpty()) {
            for (int i = cur.blocks.size() - 1; i >= 0; i--) {
                if (baseHashes.contains(hash(cur.blocks.get(i)))) {
                    from = i + 1; anchor = "baseline"; break;
                }
            }
        }
        if (from < 0) {
            rung(ladder, "geometry", "no-anchor");
            return null;
        }
        List<String> cand = new ArrayList<>();
        int chars = 0;
        for (int i = from; i < cur.blocks.size(); i++) {
            String b = cur.blocks.get(i).trim();
            if (b.isEmpty() || isEchoBlock(b, sentMessage)) continue;
            if (sentMessage != null && !sentMessage.trim().isEmpty()
                    && b.contains(sentMessage.trim())) {
                // Echo rendered inside a larger block: everything
                // up to here is ours, restart after it.
                cand.clear(); chars = 0; continue;
            }
            if (anchor.equals("baseline")
                    && baseHashes.contains(hash(b))) continue;
            String filtered = ReplyCleaner.filterLines(b);
            if (filtered.isEmpty()) continue; // junk/status block
            if (!cand.isEmpty()
                    && cand.get(cand.size() - 1).equals(filtered)) {
                continue;
            }
            cand.add(filtered);
            chars += filtered.length();
        }
        if (cand.isEmpty()) {
            rung(ladder, "geometry", "no-new-blocks");
            return null;
        }
        if (cand.size() > 8 || chars > 20000) {
            // Many new blocks at once = history page, not a reply.
            rung(ladder, "geometry", "too-many-new");
            r.rejectReason = "geometry-too-many-new";
            return r;
        }
        String raw = String.join("\n", cand);
        r.rawLen = raw.length();
        String bad = validate(raw, sentMessage, 16000);
        if (!bad.isEmpty()) {
            rung(ladder, "geometry", bad);
            if (bad.startsWith("history-")) {
                r.rejectReason = bad;
                return r;
            }
            return null;
        }
        rung(ladder, "geometry", "ok-" + anchor);
        r.method = "geometry";
        r.newCount = cand.size();
        r.clean = raw;
        r.cleanLen = raw.length();
        r.rejectReason = "";
        return r;
    }

    private static boolean isEchoBlock(String block, String sent) {
        if (block == null || sent == null || sent.trim().isEmpty()) {
            return false;
        }
        return block.trim().equals(sent.trim())
            || ReplyCleaner.hasWholeLineEcho(block, sent)
            || echoTail(block, sent) != null;
    }

    /** Tail after the last echo of sent in text, or null. Exact
     *  whole-line first, then trimmed-line sequence (UI may
     *  collapse blank lines / add trailing spaces). */
    static String echoTail(String text, String sent) {
        if (text == null || sent == null || sent.trim().isEmpty()) {
            return null;
        }
        String msg = sent.trim();
        for (int i = text.lastIndexOf(msg); i >= 0;
                i = i == 0 ? -1 : text.lastIndexOf(msg, i - 1)) {
            boolean leftOk = i == 0 || text.charAt(i - 1) == '\n';
            int end = i + msg.length();
            boolean rightOk = end >= text.length()
                || text.charAt(end) == '\n';
            if (leftOk && rightOk) {
                return text.substring(end).trim();
            }
        }
        List<String> sentLines = nonEmptyLines(msg);
        String[] lines = text.split("\n", -1);
        int bestEnd = -1;
        for (int i = 0; i < lines.length; i++) {
            int j = i, k = 0;
            while (j < lines.length && k < sentLines.size()) {
                String t = lines[j].trim();
                if (t.isEmpty()) { j++; continue; }
                if (!t.equals(sentLines.get(k))) break;
                j++; k++;
            }
            if (k == sentLines.size()) { bestEnd = j; i = j - 1; }
        }
        if (bestEnd < 0) return null;
        StringBuilder tail = new StringBuilder();
        for (int i = bestEnd; i < lines.length; i++) {
            if (tail.length() > 0) tail.append('\n');
            tail.append(lines[i]);
        }
        return tail.toString().trim();
    }

    /** How many times the sent echo appears (line-sequence). */
    static int echoCount(String text, String sent) {
        if (text == null || sent == null || sent.trim().isEmpty()) {
            return 0;
        }
        List<String> sentLines = nonEmptyLines(sent.trim());
        String[] lines = text.split("\n", -1);
        int count = 0;
        for (int i = 0; i < lines.length; i++) {
            int j = i, k = 0;
            while (j < lines.length && k < sentLines.size()) {
                String t = lines[j].trim();
                if (t.isEmpty()) { j++; continue; }
                if (!t.equals(sentLines.get(k))) break;
                j++; k++;
            }
            if (k == sentLines.size()) { count++; i = j - 1; }
        }
        return count;
    }

    private static List<String> nonEmptyLines(String text) {
        List<String> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static Result extractSuffix(Snapshot base, Snapshot cur,
                                        String sentMessage, Result r) {
        String baseline = base.pageText == null ? "" : base.pageText;
        String current = cur.pageText == null ? "" : cur.pageText;
        if (baseline.trim().isEmpty() && current.trim().isEmpty()) {
            r.rejectReason = "no-baseline";
            return r;
        }
        // Path A: baseline genuinely prefixes the current page.
        String suffix = null;
        if (!baseline.trim().isEmpty()) {
            int max = Math.min(baseline.length(), current.length());
            int prefix = 0;
            while (prefix < max
                    && baseline.charAt(prefix)
                        == current.charAt(prefix)) {
                prefix++;
            }
            if (!(prefix < 40 && prefix < baseline.length() / 2)) {
                int i = prefix;
                while (i > 0 && i <= current.length()
                        && current.charAt(i - 1) != '\n') i--;
                suffix = current.substring(
                    Math.min(i, current.length())).trim();
            }
        }
        // Path B: re-render diverged early (header/status/clock),
        // but the sent echo is NEW on this page (count grew vs
        // baseline — a retry of the same text counts too) and the
        // reply tail follows its last occurrence. History pages
        // do not gain our echo, so this stays fail-closed.
        boolean echoAnchored = false;
        if (suffix == null || echoTail(suffix, sentMessage) == null) {
            if (echoCount(current, sentMessage)
                    > echoCount(baseline, sentMessage)) {
                String tail = echoTail(current, sentMessage);
                if (tail != null) {
                    suffix = tail;
                    echoAnchored = true;
                }
            }
        }
        if (suffix == null) {
            r.rejectReason = baseline.trim().isEmpty()
                ? "no-baseline" : "baseline-mismatch";
            return r;
        }
        r.rawLen = suffix.length();
        if (suffix.isEmpty()) {
            r.rejectReason = "empty-suffix";
            return r;
        }
        if (suffix.length() > 20000) {
            r.rejectReason = "suffix-too-long";
            return r;
        }
        String tail = echoAnchored ? suffix
            : echoTail(suffix, sentMessage);
        if (tail == null) {
            r.rejectReason = "echo-missing";
            return r;
        }
        String clean = ReplyCleaner.filterLines(tail);
        if (clean.isEmpty()) {
            r.rejectReason = "empty-after-clean";
            return r;
        }
        String bad = validate(clean, sentMessage, 16000);
        if (!bad.isEmpty()) {
            r.rejectReason = bad;
            return r;
        }
        r.method = "suffix";
        r.newCount = 1;
        r.clean = clean;
        r.cleanLen = clean.length();
        r.rejectReason = "";
        return r;
    }

    /** History/junk markers that mean "this is page history, not a
     *  reply". Returns reject reason or "". */
    static String validate(String clean, String sentMessage, int maxLen) {
        if (clean == null || clean.trim().isEmpty()) return "empty";
        if (clean.length() > maxLen) return "too-long";
        int assistantPrefixes = 0;
        for (String raw : clean.split("\n")) {
            String t = raw.trim();
            String low = t.toLowerCase(Locale.ROOT);
            if (low.startsWith("user message:")) {
                return "history-user-marker";
            }
            if (low.equals("unread chats")
                    || low.startsWith("unread chats ")) {
                return "history-unread-marker";
            }
            if (low.startsWith("assistant message:")) {
                assistantPrefixes++;
                if (assistantPrefixes > 1) {
                    return "history-assistant-markers";
                }
            }
            if (low.startsWith("open chat and side chats")) {
                return "history-nav-marker";
            }
        }
        if (ReplyCleaner.hasWholeLineEcho(clean, sentMessage)) {
            return "echo-in-reply";
        }
        return "";
    }

    // ---- JS snapshot: message lists + geometry blocks ----
    // Ladder rungs from one DOM pass:
    //  assistant = structured (aria-label "Assistant message…",
    //    data-role/message-role=assistant, assistant class token)
    //  alt = aria variants ("message from assistant/agent",
    //    aria/testid/class mentioning assistant|agent|ai|model
    //    + message|reply|response) for selector-miss shapes
    //  blocks = geometry: leaf-ish large text blocks in main
    //    (body fallback), nav/header/footer/form/composer and
    //    buttons excluded, DOM order, last 24.
    // Nested candidates: a known-kind ancestor wins over its
    // descendants (innermost-wins used to drop the labelled
    // bubble when a markdown <article> sat inside it); unknown
    // candidates are counted, never returned as messages.
    public static final String MSGS_JS =
        "function jmMsgs(){try{"
        + "var main=document.querySelector('main');"
        + "var root=main||document.body;"
        + "if(!root)return{count:0,assistant:[],alt:[],blocks:[],"
        + "users:0,cand:0,unknown:0,main:0};"
        + "var sel='article,[role=\"article\"],[role=\"log\"]>*,"
        + "[data-message-role],[data-role],"
        + "[aria-label*=\"message\" i],[aria-label*=\"reply\" i],"
        + "[data-testid*=\"message\" i],"
        + "[data-testid*=\"assistant\" i],"
        + "[data-testid*=\"agent\" i],[class*=\"message\" i]';"
        + "var inv={ariaAssistant:0,ariaUser:0,ariaMessage:0,"
        + "roleLog:root.querySelectorAll('[role=\"log\"]').length,"
        + "roleArticle:root.querySelectorAll("
        + "'[role=\"article\"]').length,"
        + "testIdMessage:root.querySelectorAll("
        + "'[data-testid*=\"message\" i]').length,"
        + "messageClass:root.querySelectorAll("
        + "'[class*=\"message\" i]').length,"
        + "mainTextLen:String(root.innerText||'').length};"
        + "var els=root.querySelectorAll(sel);var cand=[];"
        + "for(var i=0;i<els.length;i++){var e=els[i];"
        + "if(e.closest&&e.closest('nav,aside,header,footer,form,"
        + "[role=\"navigation\"],textarea,button'))continue;"
        + "var aria=(e.getAttribute('aria-label')||'').toLowerCase();"
        + "var role=((e.getAttribute('data-message-role')"
        + "||e.getAttribute('data-role')||'')).toLowerCase();"
        + "var tid=(e.getAttribute('data-testid')||'').toLowerCase();"
        + "var cls=String(e.className||'').toLowerCase();"
        + "var kind='?';"
        + "if(/^assistant message/.test(aria)||role==='assistant'"
        + "||/(^|[-_ ])assistant([-_ ]|$)/.test(cls))kind='a';"
        + "else if(/^user message/.test(aria)||role==='user'"
        + "||role==='human'"
        + "||/(^|[-_ ])(user|human)([-_ ]|$)/.test(cls))kind='u';"
        + "else if(/message from (the )?(assistant|agent)/.test(aria)"
        + "||/(assistant|agent)'?s (message|reply|response)/.test(aria)"
        + "||((/(assistant|agent|ai|model)/.test(aria+' '+tid+' '+cls))"
        + "&&/(message|reply|response)/.test(aria+' '+tid+' '+cls)))"
        + "kind='v';"
        + "else if(/message from (you|user|human)/.test(aria)"
        + "||(/(user|human|you)/.test(aria+' '+tid+' '+cls)"
        + "&&/(message|reply)/.test(aria+' '+tid+' '+cls)))kind='u';"
        + "if(/assistant|agent/.test(aria))inv.ariaAssistant++;"
        + "if(/user|human|you/.test(aria))inv.ariaUser++;"
        + "if(/message|reply|response/.test(aria))inv.ariaMessage++;"
        + "var t=String(e.innerText||'').trim();if(!t)continue;"
        + "cand.push({e:e,kind:kind,t:t});}"
        + "var out=[],alt=[],users=0,unknown=0,lastKey='';"
        + "for(var j=0;j<cand.length;j++){var c=cand[j];var drop=false;"
        + "for(var k=0;k<cand.length;k++){if(k===j)continue;var o=cand[k];"
        + "if(o.e.contains&&o.e.contains(c.e)&&o.e!==c.e"
        + "&&o.kind!=='?'){drop=true;break;}"
        + "if(c.kind==='?'&&c.e.contains&&c.e.contains(o.e)"
        + "&&c.e!==o.e&&o.kind!=='?'){drop=true;break;}}"
        + "if(drop)continue;"
        + "var key=c.kind+'|'+c.t;if(key===lastKey)continue;lastKey=key;"
        + "if(c.kind==='a')out.push(c.t.slice(0,16000));"
        + "else if(c.kind==='v')alt.push(c.t.slice(0,16000));"
        + "else if(c.kind==='u')users++;"
        + "else unknown++;}"
        + "alt=alt.filter(function(t){return out.indexOf(t)<0;});"
        + "if(out.length>16)out=out.slice(out.length-16);"
        + "if(alt.length>16)alt=alt.slice(alt.length-16);"
        + "var blocks=jmBlocks(root);"
        + "return{count:out.length+alt.length+users,assistant:out,"
        + "alt:alt,blocks:blocks,users:users,cand:cand.length,"
        + "unknown:unknown,main:main?1:0,inv:inv};"
        + "}catch(e){return{count:0,assistant:[],alt:[],blocks:[],"
        + "users:0,cand:0,unknown:0,main:0};}}"
        + "function jmBlocks(root){try{"
        + "var els=root.querySelectorAll("
        + "'p,li,blockquote,pre,h1,h2,h3,h4,div,section,article');"
        + "if(els.length>3000)return[];"
        + "var out=[],last='';"
        + "for(var i=0;i<els.length;i++){var e=els[i];"
        + "if(e.closest&&e.closest('nav,aside,header,footer,form,"
        + "[role=\"navigation\"],textarea,button,a'))continue;"
        + "if(e.querySelector&&e.querySelector("
        + "'p,li,blockquote,pre,div,section,article,ul,ol,table'))"
        + "continue;"
        + "var r=e.getBoundingClientRect();"
        + "if(r.width<40||r.height<8)continue;"
        + "var t=String(e.innerText||'').trim();"
        + "if(t.length<2||t.length>16000||t===last)continue;"
        + "last=t;out.push(t);}"
        + "if(out.length>24)out=out.slice(out.length-24);"
        + "return out;}catch(e){return[];}}";

    // ---------- v37: completion + baseline-quiet + page state ----------

    /**
     * Classify a poll snapshot. LIMIT/LOGGED_OUT scan only the
     * page head/tail + a short clean reply, so a long legit reply
     * that merely mentions "rate limit" is not misread.
     */
    public static PageState classify(Snapshot cur, Result ex) {
        if (cur == null) cur = new Snapshot();
        if (cur.login) return PageState.LOGGED_OUT;
        if (ex != null && ex.rejectReason.startsWith("history-")) {
            return PageState.HISTORY;
        }
        String page = cur.pageText == null ? "" : cur.pageText;
        String head = page.substring(0, Math.min(2500, page.length()))
            .toLowerCase(Locale.ROOT);
        if (head.contains("log in") && head.contains("sign in")
                && cur.composerEnabled == -1 && cur.assistant.isEmpty()) {
            return PageState.LOGGED_OUT;
        }
        String clean = ex == null ? "" : ex.clean;
        String tail = page.substring(
            Math.max(0, page.length() - 1500)).toLowerCase(Locale.ROOT);
        // Judge the reply itself when there is one; page tail only
        // when no reply extracted (notice rendered outside the
        // assistant bubble). A short page tail mentioning limits
        // must not condemn a long legit reply about limits.
        if (isLimitText(clean)
                || (clean.isEmpty() && isLimitText(tail))) {
            return PageState.LIMIT;
        }
        // Approval card present = agent paused for approval; any
        // text beside it is not a finished reply.
        if (cur.approval) return PageState.APPROVAL;
        if (cur.streaming == 1) return PageState.STREAMING;
        return PageState.NORMAL;
    }

    /** Short text that is itself a usage/rate-limit notice. */
    static boolean isLimitText(String text) {
        if (text == null) return false;
        String t = text.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty() || t.length() > 300) return false;
        return t.contains("usage limit") || t.contains("rate limit")
            || t.contains("limit reached")
            || t.contains("reached your limit")
            || t.contains("too many requests")
            || t.contains("out of messages")
            || t.contains("message limit");
    }

    /**
     * Reply completion: streaming gone (stop button absent) AND
     * the same clean text stable for N consecutive polls AND the
     * composer re-enabled when detectable. Send-button state is
     * only a positive signal: send is normally disabled while the
     * composer is empty, so sendEnabled==0 must not block a reply
     * whose composer is enabled again. Unknown (-1) signals fall
     * back to stability alone (legacy POLL_JS behaviour).
     * Approval/limit/logged-out/history never count as complete.
     */
    public static final class CompletionTracker {
        private final int stableNeeded;
        private String lastHash = "";
        private int stable = 0;
        public CompletionTracker() { this(3); }
        public CompletionTracker(int stableNeeded) {
            this.stableNeeded = Math.max(1, stableNeeded);
        }
        public int stablePolls() { return stable; }
        public void reset() { lastHash = ""; stable = 0; }

        /** Feed one poll; true exactly when the reply is complete. */
        public boolean feed(Snapshot cur, Result ex) {
            if (cur == null || ex == null || ex.clean.isEmpty()) {
                reset();
                return false;
            }
            PageState state = classify(cur, ex);
            if (state == PageState.APPROVAL
                    || state == PageState.LOGGED_OUT
                    || state == PageState.LIMIT
                    || state == PageState.HISTORY) {
                reset();
                return false;
            }
            if (cur.streaming == 1 || cur.composerEnabled == 0) {
                // Still generating / composer locked: any text so
                // far is partial, however stable it looks.
                reset();
                return false;
            }
            String h = hash(ex.clean);
            if (h.equals(lastHash)) stable++;
            else { lastHash = h; stable = 1; }
            return stable >= stableNeeded;
        }
    }

    /** Two snapshots identical for baseline purposes? */
    public static boolean snapshotsEqual(Snapshot a, Snapshot b) {
        if (a == null || b == null) return false;
        if (a.msgCount != b.msgCount
                || a.assistant.size() != b.assistant.size()) {
            return false;
        }
        if (!listEqual(a.assistant, b.assistant)
                || !listEqual(a.altAssistant, b.altAssistant)
                || !listEqual(a.blocks, b.blocks)) return false;
        return hash(a.pageText).equals(hash(b.pageText));
    }

    private static boolean listEqual(List<String> a, List<String> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!hash(a.get(i)).equals(hash(b.get(i)))) return false;
        }
        return true;
    }

    /**
     * DOM-quiet baseline: feed pre-send snapshots; returns the
     * baseline only once two consecutive snapshots are identical
     * (page finished rendering/virtual-list settling), else null
     * = keep polling. A baseline taken mid-render is how suffix
     * diffs diverge and history gets posted.
     */
    public static final class QuietBaseline {
        private Snapshot prev;
        public Snapshot feed(Snapshot cur) {
            if (cur == null) { prev = null; return null; }
            if (prev != null && snapshotsEqual(prev, cur)) return cur;
            prev = cur;
            return null;
        }
        public void reset() { prev = null; }
    }

    // ---- JS completion signals: splice into POLL_JS ----
    // Usage (stream A / engine): include COMPLETION_JS next to
    // MSGS_JS, call jmCompletion(comp) and merge its fields into
    // the poll JSON as streaming/composerEnabled/sendEnabled/
    // approval/login, then copy them onto Snapshot. Visible
    // buttons only; composer disabled/readOnly/aria-disabled and
    // send-button disabled state are read, never clicked.
    public static final String COMPLETION_JS =
        "function jmCompletion(comp){try{"
        + "var streaming=0,approval=0,send=-1;"
        + "var btns=document.querySelectorAll('button,[role=\"button\"]');"
        + "for(var i=0;i<btns.length;i++){var b=btns[i];"
        + "var r=b.getBoundingClientRect();if(r.width<=0||r.height<=0)continue;"
        + "var label=((b.getAttribute('aria-label')||'')+' '+(b.title||'')"
        + "+' '+(b.innerText||'')).trim().toLowerCase();"
        + "if(/^(stop|cancel generation|stop generating)$/.test(label)"
        + "||/\\bstop generating\\b/.test(label))streaming=1;"
        + "if(/^(approve|allow|confirm)$/.test(label))approval=1;"
        + "if(/\\bsend\\b/.test(label)){"
        + "send=(b.disabled||b.getAttribute('aria-disabled')==='true')?0:1;}}"
        + "var compEn=-1;"
        + "if(comp){compEn=(comp.disabled||comp.readOnly"
        + "||comp.getAttribute('aria-disabled')==='true')?0:1;}"
        + "var head=String((document.body&&document.body.innerText)||'')"
        + ".slice(0,2500).toLowerCase();"
        + "var login=(!comp&&/(log in|sign in|create account|continue with)/"
        + ".test(head))?1:0;"
        + "return{streaming:streaming,composerEnabled:compEn,"
        + "sendEnabled:send,approval:approval,login:login};"
        + "}catch(e){return{streaming:-1,composerEnabled:-1,"
        + "sendEnabled:-1,approval:0,login:0};}}";
}
